package org.fe57.atomspectra;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.view.View;
import android.view.ViewGroup;
import android.net.Uri;
import androidx.test.platform.app.InstrumentationRegistry;
import org.json.JSONObject;
import org.junit.Test;
import java.io.File;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.Assert.*;

public class SpectrogramHistoryTest {
    private final Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();
    private final AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;

    // Separate instrumentation processes can exercise the exact same fixture.
    // In prepare mode the host force-stops the disposable test app after the marker.
    @Test public void processRecovery() throws Exception {
        String mode = InstrumentationRegistry.getArguments().getString("aswfCrash", "local");
        String key = "aswf-crash-test";
        android.content.SharedPreferences marker = app.getSharedPreferences(key, Context.MODE_PRIVATE);
        if (!"verify".equals(mode)) {
            model.clear();
            File file = SpectrogramStorage.newRecording(app);
            try (aswf8.AswfWriter.WriterSession w = aswf8.AswfWriter.createLive(file.getPath(), 3)) {
                model.startPart(app, frame(0), Uri.fromFile(file), "history", null);
                for (int i = 0; i < 259; i++) w.write(new long[]{1, i, 0}, 1000000);
                assertTrue(marker.edit().putString("name", file.getName()).putString("id", model.getRecordingId()).commit());
                if ("prepare".equals(mode)) {
                    assertTrue(new File(app.getFilesDir(), "aswf-crash-ready").createNewFile());
                    android.os.SystemClock.sleep(90000);
                    fail("Host did not stop the process");
                }
            }
            model.clear();
        }
        File file = new File(new File(app.getFilesDir(), "spectrograms"), marker.getString("name", ""));
        if ("verify".equals(mode)) assertTrue(SpectrogramStorage.interrupted(app).contains(file));
        assertEquals(marker.getString("id", ""), SpectrogramCatalog.id(app, file));
        SpectrogramRecovery.Info info = SpectrogramRecovery.inspect(file);
        assertEquals(256, info.confirmedRows);
        assertEquals(259, info.visibleRows);
        File repaired = SpectrogramRecovery.recoverCopy(app, file);
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(repaired.getAbsolutePath())) {
            assertEquals(259, reader.rowCount());
            assertEquals(258, reader.readRow(258).counts[1]);
        } finally {
            SpectrogramStorage.abandonRecovery(app, repaired);
            assertFalse(repaired.exists());
        }
        // The separate host check leaves the APK installed. Do not hand its interrupted
        // recording to the next instrumentation process as a genuine pending publication.
        String series = marker.getString("id", "");
        assertFalse(series.isEmpty());
        assertEquals(java.util.Collections.singletonList(file), SpectrogramCatalog.files(app, series));
        assertEquals(new File(app.getFilesDir(), "spectrograms"), file.getParentFile());
        assertTrue(file.delete());
        assertTrue(app.getSharedPreferences("aswf-series", 0).edit().remove(series).commit());
        for (String store : new String[]{"pending-aswf", "aswf-native"}) {
            android.content.SharedPreferences journal = app.getSharedPreferences(store, 0);
            assertTrue(journal.edit().remove(file.getName()).commit());
            assertFalse(journal.contains(file.getName()));
        }
        File ready = new File(app.getFilesDir(), "aswf-crash-ready");
        if ("verify".equals(mode)) assertTrue(ready.delete());
        assertTrue(marker.edit().clear().commit());
    }

    @Test public void tornRowRecoveryDoesNotChangeOriginalAndResumeDoesNotDuplicate() throws Exception {
        File original = File.createTempFile("crash-", ".aswf", app.getCacheDir());
        assertTrue(original.delete());
        try (aswf8.AswfWriter.WriterSession w = aswf8.AswfWriter.createLive(original.getPath(), 3)) {
            w.write(new long[]{1, 0, 0}, 1000000);
            w.syncCheckpoint();
            w.write(new long[]{2, 0, 0}, 1000000);
            w.write(new long[]{3, 0, 0}, 1000000);
        }
        try (RandomAccessFile broken = new RandomAccessFile(original, "rw")) {
            broken.setLength(broken.length() - 3);
        }
        long length = original.length();
        SpectrogramRecovery.Info info = SpectrogramRecovery.inspect(original);
        assertEquals(2, info.visibleRows);
        assertEquals(1, info.confirmedRows);
        assertTrue(info.incompleteBytes > 0);
        File repaired = SpectrogramRecovery.recoverCopy(app, original);
        try {
            assertEquals(length, original.length());
            try (aswf8.AswfWriter.WriterSession w = aswf8.AswfWriter.resume(repaired.getPath())) {
                w.write(new long[]{4, 0, 0}, 1000000);
                w.complete();
            }
            try (aswf8.AswfReader r = aswf8.AswfReader.open(repaired.getPath())) {
                assertEquals(3, r.rowCount());
                assertEquals(2, r.readRow(2).sequence);
                assertEquals(7, r.readRow(0).counts[0] + r.readRow(1).counts[0] + r.readRow(2).counts[0]);
            }
        } finally { repaired.delete(); original.delete(); }
    }

    private static Spectrum frame(long i) {
        long[] counts = new long[1024];
        counts[0] = i;
        return new Spectrum(1024).setSpectrum(counts).setSpectrumTime(i)
                .setSpectrumDate(1700000000000L + i * 1000).setDeviceInfo("history");
    }

    @Test public void pauseJoinsOnlyTheViewAndCloseRebasesTheWritingTail() throws Exception {
        model.clear();
        AtomicReference<Exception> error = new AtomicReference<>();
        CountDownLatch rows = new CountDownLatch(5);
        CountDownLatch done = new CountDownLatch(1);
        SpectrogramRecorder recorder = new SpectrogramRecorder(app, new SpectrogramRecorder.Listener() {
            public void opened() {}
            public void closed() {}
            public void updated() { rows.countDown(); }
            public void failed(Exception e) { error.set(e); }
        });
        try {
            for (int i : new int[]{0, 1, 2, 3, 100, 101, 102}) {
                if (i == 100) {
                    recorder.boundary(false, true);
                    recorder.commandFailed(); // Stop rejection, then a Start rejected before its first frame.
                    recorder.commandFailed();
                }
                recorder.frame(frame(i), "history", 1, false, null, Float.NaN, null, SensitivityProfile.NANO8);
            }
            assertTrue(rows.await(15, TimeUnit.SECONDS));
            if (error.get() != null) throw error.get();
            SpectrogramArchive history = model.archive();
            assertEquals(5, history.total);
            assertEquals(2, history.snapshot().size());
            File first = history.snapshot().get(0).file, second = history.tail().file;
            assertNotEquals(SpectrogramCatalog.id(app, first), SpectrogramCatalog.id(app, second));
            assertEquals(1, SpectrogramCatalog.files(app, history.id).size());
            SpectrogramArchive.Range across = history.range(2, 4);
            assertEquals(2, across.ranges.size());
            SpectrogramRangeExporter.Sum sum = new SpectrogramRangeExporter.Sum();
            for (AtomSpectraSpectrogramData.SegmentExportRange range : across.ranges) {
                try (SpectrogramReader reader = new SpectrogramReader(new File(range.spectrogramFileName.getPath()), 8)) {
                    SpectrogramRangeExporter.sumAswf(reader, range.fileFromDelta, range.fileToDelta + 1,
                            sum, new CancellationToken(), () -> {});
                }
            }
            assertEquals(3, sum.total);
            assertEquals(3000000, sum.micros);
            assertTrue(model.closeCompleted(history, history.tail()));
            assertFalse(model.closeCompleted(history, history.tail()));
            assertFalse(model.hasCompletedSegments());
            assertEquals(2, model.archive().total);
            assertEquals(0, model.archive().tail().first);
            assertEquals(3, history.tail().first);
            assertEquals(0, model.takeSnapshot().firstRow());
            assertTrue(first.exists());
            recorder.frame(frame(103), "history", 1, false, null, Float.NaN, null, SensitivityProfile.NANO8);
        } finally {
            recorder.shutdown(done::countDown);
            assertTrue(done.await(10, TimeUnit.SECONDS));
        }
        if (error.get() != null) throw error.get();
        assertEquals(3, model.archive().total);
        assertEquals(2, model.archive().range(2, 2).ranges.get(0).fileFromDelta);
        model.clear();
    }

    @Test public void intervalDefaultsOnlyOnANewProfile() {
        android.content.SharedPreferences prefs = app.getSharedPreferences("test-interval", Context.MODE_PRIVATE);
        prefs.edit().clear().apply();
        SpectrogramIntervalSetting.initialize(prefs);
        assertEquals(10, SpectrogramIntervalSetting.read(prefs));
        for (int value : new int[]{0, 5, 35, 60}) {
            prefs.edit().putInt(Constants.CONFIG.CONF_SPG_DELTA_DURATION, value).apply();
            SpectrogramIntervalSetting.initialize(prefs);
            assertEquals(value, SpectrogramIntervalSetting.read(prefs));
        }
        prefs.edit().clear().putBoolean("installed", true).apply();
        SpectrogramIntervalSetting.initialize(prefs);
        assertEquals(0, SpectrogramIntervalSetting.read(prefs));
        prefs.edit().clear().apply();
    }

    @Test public void actualSuspensionAlwaysStartsLinkedPartEvenForIdenticalCounters() throws Exception {
        model.clear();
        AtomicReference<Exception> error = new AtomicReference<>();
        SpectrogramRecorder recorder = new SpectrogramRecorder(app, new SpectrogramRecorder.Listener() {
            public void opened() {}
            public void closed() {}
            public void updated() {}
            public void failed(Exception e) { error.set(e); }
        });
        int[] frames = {10, 11, 11, 12, 20, 21};
        for (int index = 0; index < frames.length; index++) {
            int i = frames[index];
            if (index == 2 || index == 4) recorder.suspended();
            recorder.frame(frame(i), "history", 1, false, null, Float.NaN, null, SensitivityProfile.NANO8);
        }
        CountDownLatch done = new CountDownLatch(1);
        recorder.shutdown(done::countDown);
        assertTrue(done.await(10, TimeUnit.SECONDS));
        if (error.get() != null) throw error.get();
        List<File> files = SpectrogramCatalog.files(app, model.getRecordingId());
        // Even identical counters cannot make a true suspension a silent recovery.
        assertEquals(3, files.size());
        SpectrogramArchive history = model.archive();
        assertEquals(3, history.total);
        assertEquals(3, history.range(0, 2).ranges.size());
        model.clear();
        for (File file : files) assertTrue(file.exists());
        for (int i = 0; i < files.size(); i++) {
            try (aswf8.AswfReader reader = aswf8.AswfReader.open(files.get(i).getPath())) {
                assertEquals(1, reader.rowCount());
                assertEquals(1, reader.readRow(0).counts[0]);
            }
            if (i > 0) try (SpectrogramReader reader = new SpectrogramReader(files.get(i), 8)) {
                assertTrue(reader.gapBefore());
            }
        }
    }

    @Test public void shutdownAfterSuspensionFlushesAcceptedTailWithoutEmptyPart() throws Exception {
        model.clear();
        AtomicReference<Exception> error = new AtomicReference<>();
        SpectrogramRecorder recorder = new SpectrogramRecorder(app, new SpectrogramRecorder.Listener() {
            public void opened() {}
            public void closed() {}
            public void updated() {}
            public void failed(Exception e) { error.set(e); }
        });
        recorder.frame(frame(10), "history", 5, false, null, Float.NaN, null, SensitivityProfile.NANO8);
        recorder.frame(frame(11), "history", 5, false, null, Float.NaN, null, SensitivityProfile.NANO8);
        recorder.suspended();
        CountDownLatch done = new CountDownLatch(1);
        recorder.shutdown(done::countDown);
        assertTrue(done.await(10, TimeUnit.SECONDS));
        if (error.get() != null) throw error.get();
        List<File> files = SpectrogramCatalog.files(app, model.getRecordingId());
        assertEquals(1, files.size());
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(files.get(0).getPath())) {
            assertTrue(reader.isComplete());
            assertEquals(1, reader.rowCount());
            assertEquals(1, reader.readRow(0).counts[0]);
            assertEquals(1000000, reader.readRow(0).durationUs);
        }
        model.clear();
    }

    @Test public void reserveStopsBeforeUnsafeRowAndClosesVerifiedPrefix() throws Exception {
        model.clear();
        AtomicReference<Exception> error = new AtomicReference<>();
        java.util.concurrent.atomic.AtomicInteger reads = new java.util.concurrent.atomic.AtomicInteger();
        SpectrogramRecorder recorder = new SpectrogramRecorder(app, new SpectrogramRecorder.Listener() {
            public void opened() {}
            public void closed() {}
            public void updated() {}
            public void failed(Exception e) { error.set(e); }
        }, file -> reads.getAndIncrement() == 0 ? 100L << 20 : 8L << 20);
        for (int i = 1; i <= 4; i++)
            recorder.frame(frame(i), "history", 1, false, null, Float.NaN, null, SensitivityProfile.NANO8);
        CountDownLatch done = new CountDownLatch(1);
        recorder.shutdown(done::countDown);
        assertTrue(done.await(10, TimeUnit.SECONDS));
        assertTrue(error.get() instanceof java.io.IOException);
        assertEquals(2, reads.get());
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(model.getSpectrogramFileName().getPath())) {
            assertTrue(reader.isComplete());
            assertEquals(1, reader.confirmedRowCount());
            assertEquals(1, reader.readRow(0).counts[0]);
        }
    }

    @Test public void resumeOnCopyKeepsOriginalAndUsesOneBaseline() throws Exception {
        model.clear();
        AtomicReference<Exception> error = new AtomicReference<>();
        SpectrogramRecorder.Listener events = new SpectrogramRecorder.Listener() {
            public void opened() {}
            public void closed() {}
            public void updated() {}
            public void failed(Exception e) { error.set(e); }
        };
        File original = null;
        String id = null;
        for (int pass = 0; pass < 2; pass++) {
            SpectrogramRecorder recorder = new SpectrogramRecorder(app, events);
            if (pass != 0) recorder.requestResume(original);
            recorder.frame(frame(10 + pass), "history", 1, false, null, Float.NaN, null, SensitivityProfile.NANO8);
            recorder.frame(frame(11 + pass), "history", 1, false, null, Float.NaN, null, SensitivityProfile.NANO8);
            CountDownLatch stop = new CountDownLatch(1);
            recorder.shutdown(stop::countDown);
            assertTrue(stop.await(10, TimeUnit.SECONDS));
            if (error.get() != null) throw error.get();
            if (pass == 0) {
                original = new File(model.getSpectrogramFileName().getPath());
                id = model.getRecordingId();
                model.clear();
            }
        }
        assertEquals(id, model.getRecordingId());
        List<File> series = SpectrogramCatalog.files(app, id);
        assertEquals(1, series.size());
        assertNotEquals(original, series.get(0));
        try (aswf8.AswfReader before = aswf8.AswfReader.open(original.getPath());
             aswf8.AswfReader after = aswf8.AswfReader.open(series.get(0).getPath())) {
            assertEquals(1, before.rowCount());
            assertEquals(2, after.rowCount());
            assertEquals(10, after.baseline()[0], 0);
            assertEquals(1, after.readRow(0).counts[0]);
            assertEquals(1, after.readRow(1).counts[0]);
        }
        assertEquals(2, model.takeSnapshot().totalRows());
    }

    @Test public void liveSelectionRetainsFileIndicesAndFrozenEndAfterEviction() throws Exception {
        model.clear();
        SpectrogramMemory.trim();
        File file = SpectrogramStorage.newRecording(app);
        try (aswf8.AswfWriter.WriterSession w = aswf8.AswfWriter.createLive(file.getPath(), 2)) {
            model.startPart(app, frame(0), Uri.fromFile(file), "history", null);
            for (int i = 0; i < 520; i++) {
                long[] counts = {i,1};
                w.write(counts, 1000000);
                model.addDelta(counts, 1, i, new double[]{0, 1}, RowTelemetry.EMPTY);
            }
            AtomSpectraSpectrogramData.Snapshot first = model.takeSnapshot();
            assertTrue(first.firstRow() > 0);
            SpectrogramUIViewState state = SpectrogramUIViewState.instance;
            state.onNewRecording(model.getRecordingId());
            state.selectRegion(false);
            state.fgLeftBound = first.atRow(first.firstRow());
            state.fgRightBound = first.atRow(519);
            state.pin(first);
            long start = first.firstRow();
            SpectrogramArchive.Range frozen = first.range(state.fgLeftBound, state.fgRightBound);
            model.hold(first);
            w.write(new long[]{520, 1}, 1000000);
            model.addDelta(new long[]{520,1}, 1, 520, new double[]{0,1}, RowTelemetry.EMPTY);
            assertEquals(start, model.takeSnapshot().firstRow());
            model.followTail();
            AtomSpectraSpectrogramData.Snapshot next = model.takeSnapshot();
            state.project(next);
            assertEquals(start, next.globalRow(state.fgLeftBound));
            assertEquals(519, next.globalRow(state.fgRightBound));
            assertEquals(519, frozen.last);
            assertEquals(start, frozen.ranges.get(0).fileFromDelta);
            assertEquals(519, frozen.ranges.get(0).fileToDelta);
            AtomSpectraSpectrogramData old = model.archive().window(0, 3, new CancellationToken(), ignored -> {});
            assertTrue(model.moveWindow(old, model.archive(), 0));
            assertEquals(0, model.takeSnapshot().firstRow());
            assertEquals(521, model.takeSnapshot().totalRows());
            w.complete();
        } finally { model.clear(); SpectrogramMemory.reset(); }
    }

    @Test public void excessiveMapGapsFailExplicitlyAndShorterRangeRemainsReadable() throws Exception {
        File file = new File(app.getCacheDir(), "map-limit-" + System.nanoTime() + ".aswf");
        byte[] gps = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).putDouble(0).putDouble(31).array();
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 3)) {
                for (int i = 0; i <= 16384; i++)
                    writer.write(aswf8.Spectrum.of(10000000L * (1 + 3L * i), 1000000, 1, i, 0,
                            new long[]{i, 2, 0}, null, Collections.singletonMap(1, gps)));
                writer.complete();
            }
            SpectrogramArchive source = new SpectrogramArchive();
            source.append(new SpectrogramArchive.Part(file, 8, new CancellationToken()));
            MapArchivePayload overflow = new MapArchivePayload(source.range(0, 16384));
            assertThrows(MapArchivePayload.TooManyGaps.class, () -> overflow.page(0));
            MapArchivePayload slice = new MapArchivePayload(source.range(1, 16384));
            org.json.JSONObject start = new org.json.JSONObject(new String(slice.page(0), "UTF-8"));
            assertEquals(16384, start.getInt("rowCount"));
            assertEquals(256, start.getJSONArray("tracks").length());
            assertEquals(-1, new org.json.JSONObject(new String(slice.page(63), "UTF-8")).getInt("next"));
            assertThrows(java.io.IOException.class, () -> slice.page(-1));
            assertThrows(java.io.IOException.class, () -> slice.detail(0));
            assertEquals(16386, new org.json.JSONObject(new String(slice.detail(16384), "UTF-8")).getInt("counts"));
        } finally { assertTrue(file.delete()); }
    }

    @Test public void overviewFlushFailureDropsOnlyTemporarySummaryAndAllowsRetry() throws Exception {
        org.junit.rules.TemporaryFolder sandbox = new org.junit.rules.TemporaryFolder(app.getCacheDir());
        sandbox.create();
        try {
            Context local = new android.content.ContextWrapper(app) {
                @Override public File getCacheDir() { return sandbox.getRoot(); }
            };
            SpectrogramOverview.clear(local);
            Class<?> type = Class.forName(SpectrogramOverview.class.getName() + "$Cache");
            java.lang.reflect.Constructor<?> create = type.getDeclaredConstructor(
                    Context.class, String.class, long.class);
            java.lang.reflect.Method publish = type.getDeclaredMethod("publish");
            java.lang.reflect.Field out = type.getDeclaredField("out");
            java.lang.reflect.Field tmp = type.getDeclaredField("tmp");
            java.lang.reflect.Field target = type.getDeclaredField("target");
            for (java.lang.reflect.AccessibleObject member : new java.lang.reflect.AccessibleObject[]{
                    create, publish, out, tmp, target}) member.setAccessible(true);
            File summary;
            String key = "test/generation-1";
            try (java.io.Closeable cache = (java.io.Closeable) create.newInstance(local, key, 0L)) {
                summary = (File) target.get(cache);
                File staging = (File) tmp.get(cache);
                assertTrue(staging.isFile());
                byte[] previous = {4, 2};
                try (java.io.FileOutputStream saved = new java.io.FileOutputStream(summary)) {
                    saved.write(previous);
                }
                // Force the last flush to fail after the previous summary was published.
                java.io.DataOutputStream stream = (java.io.DataOutputStream) out.get(cache);
                out.set(cache, new java.io.DataOutputStream(stream) {
                    @Override public void flush() throws java.io.IOException {
                        throw new java.io.IOException("summary storage unavailable");
                    }
                });
                assertEquals(Boolean.FALSE, publish.invoke(cache));
                assertNull(out.get(cache));
                assertFalse(staging.exists());
                try (java.io.FileInputStream input = new java.io.FileInputStream(summary)) {
                    assertEquals(4, input.read());
                    assertEquals(2, input.read());
                    assertEquals(-1, input.read());
                }
            }
            try (java.io.Closeable retry = (java.io.Closeable) create.newInstance(local, key, 0L)) {
                assertEquals(Boolean.TRUE, publish.invoke(retry));
                try (java.io.DataInputStream input = new java.io.DataInputStream(
                        new java.io.FileInputStream(summary))) {
                    assertEquals(key, input.readUTF());
                    assertEquals(0, input.readLong());
                    input.readLong(); // CRC
                    assertEquals(-1, input.read());
                }
            }
        } finally {
            sandbox.delete();
        }
    }

    @Test public void unavailableAndInvalidatedOverviewCacheNeverDropsOrRepeatsARecord() throws Exception {
        org.junit.rules.TemporaryFolder sandbox = new org.junit.rules.TemporaryFolder(app.getCacheDir());
        sandbox.create();
        try {
            Context local = new android.content.ContextWrapper(app) {
                @Override public File getCacheDir() { return sandbox.getRoot(); }
            };
            File file = new File(sandbox.getRoot(), "original.aswf");
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 3)) {
                for (int i = 0; i < 10; i++) writer.write(new long[]{i, 1, 0}, 1000000);
                writer.complete();
            }
            byte[] original = java.nio.file.Files.readAllBytes(file.toPath());
            CancellationToken token = new CancellationToken();
            SpectrogramArchive.Part part = new SpectrogramArchive.Part(file, 8, token);
            File dir = new File(sandbox.getRoot(), "aswf-overview");
            assertTrue(dir.createNewFile());
            assertEquals("Recording changed", assertThrows(java.io.IOException.class,
                    () -> SpectrogramOverview.read(local, part, 11, token, b -> fail())).getMessage());
            File target = null;
            for (String phase : new String[]{"blocked", "build", "occupied", "early", "last", "rebuild", "hit"}) {
                int[] next = {0};
                SpectrogramOverview.read(local, part, 10, token, block -> {
                    int i = next[0]++;
                    assertEquals(phase, i, block.first);
                    assertEquals(phase, i + 1, block.stop);
                    assertEquals(phase, i + 1, block.total);
                    assertEquals(phase, 1, block.duration, 0);
                    if (("early".equals(phase) && i == 0) || ("last".equals(phase) && i == 9))
                        SpectrogramOverview.clear(local);
                });
                assertEquals(phase, 10, next[0]);
                if ("blocked".equals(phase)) {
                    assertTrue(dir.isFile());
                    assertTrue(dir.delete());
                } else if ("build".equals(phase)) {
                    File[] files = dir.listFiles();
                    assertNotNull(files);
                    assertEquals(1, files.length);
                    target = files[0];
                    assertTrue(target.getName().endsWith(".summary"));
                    assertTrue(target.delete());
                    assertTrue(target.mkdir());
                } else if ("occupied".equals(phase)) {
                    assertTrue(target.isDirectory());
                    assertTrue(target.delete());
                    assertEquals(0, dir.listFiles().length);
                } else if ("early".equals(phase) || "last".equals(phase)) {
                    assertEquals(0, dir.listFiles().length);
                } else {
                    assertTrue(target.isFile());
                    assertEquals(1, dir.listFiles().length);
                }
            }
            assertArrayEquals(original, java.nio.file.Files.readAllBytes(file.toPath()));
        } finally { sandbox.delete(); }
    }

    private SpectrogramArchive.Part timedPart(File folder, String name, int... endSeconds) throws Exception {
        File file = new File(folder, name + ".aswf");
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 3)) {
            for (int i = 0; i < endSeconds.length; i++) {
                writer.write(aswf8.Spectrum.of(10000000L * endSeconds[i], 1000000, 1, i, 0,
                        new long[]{i + 1, 0, 0}, null, null));
            }
            writer.complete();
        }
        SpectrogramArchive.Part part = new SpectrogramArchive.Part(
                file, 8, new CancellationToken(), ignored -> {}, null, true);
        assertTrue(part.deferred);
        return part;
    }

    @Test public void oversizedSummaryIsDiscardedWithoutRejectingTheVerifiedArchive() throws Exception {
        org.junit.rules.TemporaryFolder sandbox = new org.junit.rules.TemporaryFolder(app.getCacheDir());
        sandbox.create();
        SpectrogramArchive archive = new SpectrogramArchive();
        try {
            Context local = new android.content.ContextWrapper(app) {
                @Override public File getCacheDir() { return sandbox.getRoot(); }
            };
            File file = new File(sandbox.getRoot(), "changing-grid.aswf");
            // A stride of two would normally permit one block per pair. Alternating
            // grids force 5500 blocks, each with at least 256 long and float values.
            int rows = 5500;
            assertTrue((long) rows * 256 * (8 + 4) > 16 * SpectrogramMemory.MIB);
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 3)) {
                for (int i = 0; i < rows; i++) {
                    writer.write(aswf8.Spectrum.of(10000000L * (i + 1), 1000000, 1, i, 255,
                            new long[]{i, 1, 0}, new double[]{0, 1 + (i & 1)}, null));
                }
                writer.complete();
            }
            CancellationToken token = new CancellationToken();
            SpectrogramArchive.Part part = new SpectrogramArchive.Part(file, 8, token, ignored -> {}, null, true);
            assertTrue(part.deferred);
            archive.append(part);
            SpectrogramOverview.prepare(local, archive);
            archive.awaitVerified(token);
            assertNull(archive.failure);
            assertNotNull(part.verified);
            assertEquals(rows * 10000000L, part.verified.end);
            File folder = new File(local.getCacheDir(), "aswf-overview");
            assertArrayEquals(new String[0], folder.list());
            assertEquals(rows, archive.total);
            try (aswf8.AswfReader reader = aswf8.AswfReader.open(file.getPath())) {
                assertTrue(reader.isComplete());
                assertArrayEquals(new long[]{rows - 1, 1, 0}, reader.readRow(rows - 1).counts);
                assertArrayEquals(new double[]{0, 2}, reader.readRow(rows - 1).calibration, 0);
            }
        } finally {
            archive.releaseImports();
            sandbox.delete();
        }
    }

    @Test public void deferredValidationDetectsOverlapHiddenByOrderedBoundaryRows() throws Exception {
        org.junit.rules.TemporaryFolder sandbox = new org.junit.rules.TemporaryFolder(app.getCacheDir());
        sandbox.create();
        SpectrogramArchive archive = new SpectrogramArchive();
        try {
            Context local = new android.content.ContextWrapper(app) {
                @Override public File getCacheDir() { return sandbox.getRoot(); }
            };
            SpectrogramArchive.Part first = timedPart(sandbox.getRoot(), "first", 1, 2, 3);
            SpectrogramArchive.Part second = timedPart(sandbox.getRoot(), "second", 5, 3, 6);
            archive.append(second);
            archive.append(first);
            archive.sortAndCheck();
            assertSame(second, archive.tail());
            assertEquals(40000000L, second.bounds.start);
            SpectrogramOverview.prepare(local, archive);
            java.io.IOException failure = assertThrows(java.io.IOException.class,
                    () -> archive.awaitVerified(new CancellationToken()));
            assertSame(archive.failure, failure);
            assertEquals("Overlapping spectrograms", failure.getMessage());
            assertEquals(20000000L, second.verified.start);
            assertFalse(second.verified.orderedTimes);
            assertEquals(-1, archive.progress);
            assertEquals(6, archive.total);
            assertTrue(first.file.isFile() && second.file.isFile());
        } finally {
            archive.releaseImports();
            sandbox.delete();
        }
    }

    @Test public void closingBeforeVerificationStartsLeavesNoErrorOrPublishedSummary() throws Exception {
        SpectrogramArchive archive = new SpectrogramArchive();
        SpectrogramOverview.prepare(app, archive);
        assertEquals(-1, archive.progress);
        archive.awaitVerified(new CancellationToken());
        org.junit.rules.TemporaryFolder sandbox = new org.junit.rules.TemporaryFolder(app.getCacheDir());
        sandbox.create();
        try {
            Context local = new android.content.ContextWrapper(app) {
                @Override public File getCacheDir() { return sandbox.getRoot(); }
            };
            SpectrogramArchive.Part part = timedPart(sandbox.getRoot(), "closing", 1, 2, 3);
            archive.append(part);
            synchronized (archive) {
                // Hold the snapshot lock until the view has released the recording.
                SpectrogramOverview.prepare(local, archive);
                assertEquals(0, archive.progress);
                archive.releaseImports();
                long deadline = android.os.SystemClock.elapsedRealtime() + 10000;
                while (archive.progress >= 0 && android.os.SystemClock.elapsedRealtime() < deadline)
                    archive.wait(100);
            }
            assertEquals(-1, archive.progress);
            assertNull(archive.failure);
            assertNull(part.verified);
            assertEquals("Verification incomplete", assertThrows(java.io.IOException.class,
                    () -> archive.awaitVerified(new CancellationToken())).getMessage());
            assertFalse(new File(sandbox.getRoot(), "aswf-overview").exists());
            assertTrue(part.file.isFile());
        } finally { sandbox.delete(); }
    }

    @Test public void liveOverviewReplaysOnlyTheRequestedPrefixAcrossCheckpointChanges() throws Exception {
        org.junit.rules.TemporaryFolder sandbox = new org.junit.rules.TemporaryFolder(app.getCacheDir());
        sandbox.create();
        Context local = new android.content.ContextWrapper(app) {
            @Override public File getCacheDir() { return sandbox.getRoot(); }
        };
        File file = new File(sandbox.getRoot(), "active.aswf");
        CancellationToken token = new CancellationToken();
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 3)) {
            SpectrogramArchive.Part part = new SpectrogramArchive.Part(file, "live", 3, 0);
            for (int i = 0; i < 517; i++) {
                long millis = 1700000000000L + (i + 1) * 1000L + (i >= 256 ? 12000 : 0);
                writer.write(aswf8.Spectrum.of(millis * 10000L, 1000000, 1, i, 0,
                        new long[]{i, 1, 0}, null, null));
                if (i != 270 && i != 516) continue;
                writer.syncCheckpoint();
                part.count = i + 1;
                checkLiveOverview(local, part, part.count, token);
                assertEquals(i == 270 ? 256 : 512, part.cachePrefix);
            }
            // A held view can request fewer rows than the current checkpoint.
            checkLiveOverview(local, part, 273, token);
            assertEquals(256, part.cachePrefix);
            checkLiveOverview(local, part, 517, token);
            assertEquals(512, part.cachePrefix);
            SpectrogramOverview.clear(local);
            checkLiveOverview(local, part, 517, token);
            checkLiveOverview(local, part, 517, token);
            assertEquals(512, part.cachePrefix);
            // A shorter, non-cacheable range must not publish the writer's unconfirmed tail.
            checkLiveOverview(local, part, 17, token);
            assertEquals(0, part.cachePrefix);
            checkLiveOverview(local, part, 517, token);
            writer.complete();
        } finally { sandbox.delete(); }
    }

    private static void checkLiveOverview(Context context, SpectrogramArchive.Part part, long rows,
                                          CancellationToken token) throws Exception {
        long[] next = {0};
        SpectrogramOverview.read(context, part, rows, token, block -> {
            long i = next[0]++;
            assertEquals(i, block.first);
            assertEquals(i + 1, block.stop);
            assertEquals(i + 1, block.total);
            assertEquals(1, block.duration, 0);
            assertEquals(i == 256, block.gap);
        });
        assertEquals(rows, next[0]);
    }

    @Test public void cutWindowKeepsPeaksAndGapsThroughCacheMissCorruptionAndLiveReads() throws Exception {
        org.junit.rules.TemporaryFolder sandbox = new org.junit.rules.TemporaryFolder(app.getCacheDir());
        sandbox.create();
        Context local = new android.content.ContextWrapper(app) {
            @Override public File getCacheDir() { return sandbox.getRoot(); }
        };
        File file = new File(sandbox.getRoot(), "window.aswf");
        CancellationToken token = new CancellationToken();
        try {
            SpectrogramOverview.clear(local);
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 3)) {
                for (int i = 0; i < 8200; ++i) {
                    int pulse = i == 16 || i == 25 ? 10000 : i == 21 ? 250 : 0;
                    long millis = 1700000000000L + (i + 1) * 1000L + (i >= 20 ? 12000 : 0);
                    writer.write(aswf8.Spectrum.of(millis * 10000L, 1000000, 1, i, 0,
                            new long[]{1, pulse, 0}, null, null));
                }
                writer.syncCheckpoint();
                checkClippedWindow(local, new SpectrogramArchive.Part(file, "live", 3, 8200), token);
                writer.complete();
            }
            SpectrogramArchive.Part part = new SpectrogramArchive.Part(file, 8, token);
            checkClippedWindow(local, part, token);
            SpectrogramOverview.read(local, part, part.count, token, block -> {});
            checkClippedWindow(local, part, token);
            File[] summaries = new File(sandbox.getRoot(), "aswf-overview").listFiles();
            assertNotNull(summaries);
            assertEquals(1, summaries.length);
            try (RandomAccessFile broken = new RandomAccessFile(summaries[0], "rw")) {
                broken.setLength(broken.length() - 3);
            }
            checkClippedWindow(local, part, token);
        } finally { sandbox.delete(); }
    }

    private static void checkClippedWindow(Context context, SpectrogramArchive.Part part,
                                           CancellationToken token) throws Exception {
        List<SpectrogramOverview.Block> result = new java.util.ArrayList<>();
        SpectrogramOverview.readWindow(context, part, 17, 25, 2, token, result::add);
        long next = 17, total = 0, gaps = 0, peaks = 0;
        for (SpectrogramOverview.Block b : result) {
            assertEquals(next, b.first);
            assertEquals(b.stop - b.first, b.duration, 0);
            next = b.stop;
            total += b.total;
            if (b.gap) {
                assertEquals(20, b.first);
                gaps++;
            }
            if (b.max > 1) {
                assertEquals(21, b.peakRow);
                assertEquals(251, b.max, 0);
                peaks++;
            }
        }
        assertEquals(25, next);
        assertEquals(258, total);
        assertEquals(1, gaps);
        assertEquals(1, peaks);
    }

    @Test public void overviewCanBeRebuiltAndMapPreservesShortRuns() throws Exception {
        File file = File.createTempFile("overview-", ".aswf", app.getCacheDir());
        assertTrue(file.delete());
        byte[] gps = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).putDouble(0).putDouble(31).array();
        try (aswf8.AswfWriter.WriterSession w = aswf8.AswfWriter.createLive(file.getPath(), 3)) {
            for (int i = 0; i < 12000; i++) {
                w.write(aswf8.Spectrum.of(10000000L * (i + (i >= 8 ? 4 : 1)), 1000000, 1, i, 0,
                        new long[]{1, i == 5999 ? 500 : 0, 0}, null,
                        i < 6 && i % 2 == 0 ? Collections.singletonMap(1, gps) : Collections.emptyMap()));
            }
            w.complete();
        }
        SpectrogramArchive archive = new SpectrogramArchive();
        CancellationToken token = new CancellationToken();
        SpectrogramArchive.Part part = new SpectrogramArchive.Part(file, 8, token, ignored -> {}, null, true);
        archive.append(part);
        SpectrogramOverview.prepare(app, archive);
        archive.awaitVerified(token);
        assertNotNull(part.verified);
        for (int pass = 0; pass < 3; pass++) {
            if (pass == 2) SpectrogramOverview.clear(app);
            long[] totals = {0, 0};
            SpectrogramOverview.read(app, part, part.count, token, b -> {
                totals[0] += b.total;
                if (b.max == 501) {
                    assertEquals(5999, b.peakRow);
                    assertEquals(1, b.peakChannel);
                    totals[1]++;
                }
            });
            List<SpectrogramOverview.Block> window = new java.util.ArrayList<>();
            SpectrogramOverview.readWindow(app, part, 1, 9, 2, token, window::add);
            SpectrogramOverview.Block last = window.get(window.size() - 1);
            assertEquals(8, last.first);
            assertTrue(last.gap);
            assertEquals(12500, totals[0]);
            assertEquals(1, totals[1]);
        }
        MapArchivePayload map = new MapArchivePayload(archive.range(0, archive.total - 1));
        JSONObject page = new JSONObject(new String(map.page(0), java.nio.charset.StandardCharsets.UTF_8));
        assertEquals(3, page.getJSONArray("tracks").length());
        assertEquals(501, new JSONObject(new String(map.detail(5999), java.nio.charset.StandardCharsets.UTF_8)).getLong("counts"));
        file.delete();
    }

    @Test public void liveMapRebinsAcrossPartsOnlyWhenTheFirstPageRefreshes() throws Exception {
        org.junit.rules.TemporaryFolder sandbox = new org.junit.rules.TemporaryFolder(app.getCacheDir());
        sandbox.create();
        SpectrogramMemory.trim();
        try {
            SpectrogramArchive source = new SpectrogramArchive();
            CancellationToken token = new CancellationToken();
            byte[] gps = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).putDouble(50).putDouble(-20).array();
            File first = new File(sandbox.getRoot(), "head.aswf"), tail = new File(sandbox.getRoot(), "tail.aswf");
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(first.getPath(), 2)) {
                for (int i = 0; i < 2048; i++) {
                    int value = i == 3 ? 1 : i == 4 ? 100 : 10;
                    writer.write(aswf8.Spectrum.of(10000000L * (i + 2), 1000000, 1, i, 0,
                            new long[]{value, 0}, null, Collections.singletonMap(1, gps)));
                }
                writer.complete();
            }
            source.append(new SpectrogramArchive.Part(first, 8, token));
            MapArchivePayload map = new MapArchivePayload(source.range(0, 2047), source);
            JSONObject before = new JSONObject(new String(map.page(0), "UTF-8"));
            // Groups of four keep their two endpoints. In [4,7] the maximum is
            // the first point and the first minimum is row 5, distinct from row 7.
            assertEquals(1025, before.getInt("rowCount"));
            org.json.JSONArray initial = before.getJSONArray("tracks").getJSONArray(0);
            int[] originalRows = {0, 3, 4, 5, 7};
            for (int i = 0; i < originalRows.length; i++)
                assertEquals(Integer.toString(originalRows[i]), initial.getJSONArray(i).getString(5));
            assertEquals(1, before.getInt("next"));
            byte[] frozen = map.page(1);
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(tail.getPath(), 2)) {
                writer.write(aswf8.Spectrum.of(20500000000L, 1000000, 2, 0, 0,
                        new long[]{88, 0}, null, Collections.singletonMap(1, gps)));
                writer.complete();
            }
            source.append(new SpectrogramArchive.Part(tail, 8, token));
            assertArrayEquals(frozen, map.page(1));
            assertThrows(java.io.IOException.class, () -> map.detail(2048));
            JSONObject after = new JSONObject(new String(map.page(0), "UTF-8"));
            // Under pressure, 2049 rows need groups of eight. Flat groups keep just
            // the endpoints, the first also keeps two extrema, and the last is a singleton.
            assertEquals(515, after.getInt("rowCount"));
            org.json.JSONArray points = after.getJSONArray("tracks").getJSONArray(0);
            int[] indices = {0, 3, 4, 7};
            int[] counts = {10, 1, 100, 10};
            for (int i = 0; i < indices.length; i++) {
                org.json.JSONArray point = points.getJSONArray(i);
                assertEquals(-20, point.getDouble(0), 0);
                assertEquals(50, point.getDouble(1), 0);
                assertEquals(counts[i], point.getLong(2));
                assertEquals(Integer.toString(indices[i]), point.getString(5));
            }
            assertEquals(-1, new JSONObject(new String(map.page(2), "UTF-8")).getInt("next"));
            assertThrows(java.io.IOException.class, () -> map.page(3));
            assertEquals(88, new JSONObject(new String(map.detail(2048), "UTF-8")).getLong("counts"));
            assertFalse(map.isEmpty());
            java.io.IOException failure = new java.io.IOException("bad tail");
            source.failure = failure;
            assertSame(failure, assertThrows(java.io.IOException.class, () -> map.page(0)));
        } finally {
            SpectrogramMemory.reset();
            sandbox.delete();
        }
    }

    @Test public void liveMapGrowsAndShortOverviewRetainsIndividualRows() throws Exception {
        File file = File.createTempFile("live-", ".aswf", app.getCacheDir());
        assertTrue(file.delete());
        byte[] gps = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).putDouble(0).putDouble(31).array();
        try (aswf8.AswfWriter.WriterSession w = aswf8.AswfWriter.createLive(file.getPath(), 3)) {
            SpectrogramArchive archive = new SpectrogramArchive();
            SpectrogramArchive.Part part = new SpectrogramArchive.Part(file, "device", 3, 0);
            archive.append(part);
            archive.live = true;
            MapArchivePayload map = null;
            for (int i = 0; i < 10; i++) {
                w.write(aswf8.Spectrum.of(10000000L * (i + 1), 1000000, 1, i, 0,
                        new long[]{1, i, 0}, null, Collections.singletonMap(1, gps)));
                archive.advance();
                if (map == null) map = new MapArchivePayload(archive.range(0, 0), archive);
                JSONObject page = new JSONObject(new String(map.page(0), java.nio.charset.StandardCharsets.UTF_8));
                assertEquals(i + 1, page.getInt("rowCount"));
                assertEquals(archive.id, page.getString("recordingId"));
            }
            int[] n = {0};
            SpectrogramOverview.read(app, part, 10, new CancellationToken(), b -> {
                assertEquals(n[0]++, b.first);
                assertEquals(b.first + 1, b.stop);
            });
            assertEquals(10, n[0]);
        } finally { file.delete(); }
    }

    @Test public void shortenedValidHistoryIsRejectedAndOldDetailIndexIsNotReread() throws Exception {
        File file = File.createTempFile("map-history-", ".aswf", app.getCacheDir());
        assertTrue(file.delete());
        try {
            byte[] gps = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
                    .putDouble(50).putDouble(-20).array();
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 3)) {
                for (int i = 0; i < 6; i++) {
                    writer.write(aswf8.Spectrum.of(10000000L * (i + 1), 1000000, 1, i, 0,
                            new long[]{100 + i, 10, 0}, null, Collections.singletonMap(1, gps)));
                }
                writer.complete();
            }
            byte[] original = java.nio.file.Files.readAllBytes(file.toPath());
            SpectrogramArchive source = new SpectrogramArchive();
            source.id = "map-history";
            source.append(new SpectrogramArchive.Part(file, 8, new CancellationToken()));
            long oldLastIndex = source.total - 1;
            MapArchivePayload map = new MapArchivePayload(source.range(0, oldLastIndex));
            // The replacement still contains every selected index, but is a shorter recording.
            MapArchivePayload slice = new MapArchivePayload(source.range(1, 2));
            MapArchivePayload warm = new MapArchivePayload(source.range(1, 2));
            byte[] snapshot = warm.page(0);
            assertEquals(111, new JSONObject(new String(warm.detail(1),
                    java.nio.charset.StandardCharsets.UTF_8)).getLong("counts"));

            assertTrue(file.delete());
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 3)) {
                for (int i = 0; i < 3; i++) {
                    writer.write(aswf8.Spectrum.of(10000000L * (i + 1), 1000000, 1, i, 0,
                            new long[]{900 + i, 10, 0}, null, Collections.singletonMap(1, gps)));
                }
                writer.complete();
            }
            try (aswf8.AswfReader reader = aswf8.AswfReader.open(file.getPath())) {
                assertTrue(reader.isComplete());
                assertEquals(3, reader.rowCount());
            }

            java.io.IOException pageFailure = assertThrows(java.io.IOException.class, () -> map.page(0));
            assertEquals("Map history changed", pageFailure.getMessage());
            // Even index zero still exists in the replacement, but belongs to different data.
            for (long index : new long[]{0, oldLastIndex}) {
                java.io.IOException detailFailure = assertThrows(java.io.IOException.class, () -> map.detail(index));
                assertEquals("Map history changed", detailFailure.getMessage());
            }

            // The prepared page is an immutable snapshot. Fresh reads must not mix in other data.
            assertArrayEquals(snapshot, warm.page(0));
            assertEquals("Map history changed", assertThrows(java.io.IOException.class,
                    () -> warm.detail(1)).getMessage());
            assertEquals("Map history changed", assertThrows(java.io.IOException.class,
                    () -> slice.page(0)).getMessage());
            assertEquals("Map history changed", assertThrows(java.io.IOException.class,
                    () -> slice.detail(2)).getMessage());

            java.nio.file.Files.write(file.toPath(), original);
            assertArrayEquals(snapshot, slice.page(0));
            assertEquals(112, new JSONObject(new String(slice.detail(2),
                    java.nio.charset.StandardCharsets.UTF_8)).getLong("counts"));
            JSONObject restored = new JSONObject(new String(map.page(0),
                    java.nio.charset.StandardCharsets.UTF_8));
            assertEquals(6, restored.getInt("rowCount"));
            assertEquals(110, new JSONObject(new String(map.detail(0),
                    java.nio.charset.StandardCharsets.UTF_8)).getLong("counts"));
            org.json.JSONArray points = restored.getJSONArray("tracks").getJSONArray(0);
            assertEquals(6, points.length());
            for (int i = 0; i < 6; i++) {
                org.json.JSONArray point = points.getJSONArray(i);
                assertEquals(-20, point.getDouble(0), 0);
                assertEquals(50, point.getDouble(1), 0);
                assertEquals(110 + i, point.getLong(2));
                assertEquals(Integer.toString(i), point.getString(5));
            }
        } finally {
            if (file.exists()) assertTrue(file.delete());
        }
    }

    @Test public void mapRangeWithoutGpsIsAValidEmptyPage() throws Exception {
        File file = File.createTempFile("map-no-gps-", ".aswf", app.getCacheDir());
        assertTrue(file.delete());
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 3)) {
                for (int i = 0; i < 4; i++) {
                    writer.write(aswf8.Spectrum.of(10000000L * (i + 1), 1000000, 1, i, 0,
                            new long[]{200 + i, 2, 0}, null, Collections.emptyMap()));
                }
                writer.complete();
            }
            SpectrogramArchive source = new SpectrogramArchive();
            source.id = "map-no-gps";
            source.append(new SpectrogramArchive.Part(file, 8, new CancellationToken()));
            MapArchivePayload map = new MapArchivePayload(source.range(0, source.total - 1));

            JSONObject page = new JSONObject(new String(map.page(0),
                    java.nio.charset.StandardCharsets.UTF_8));
            assertEquals("spectrogram", page.getString("mode"));
            assertEquals("map-no-gps/0/3", page.getString("recordingId"));
            assertEquals(0, page.getInt("rowCount"));
            assertEquals(-1, page.getInt("next"));
            assertEquals(0, page.getJSONArray("tracks").length());
            assertTrue(map.isEmpty());

            JSONObject detail = new JSONObject(new String(map.detail(0),
                    java.nio.charset.StandardCharsets.UTF_8));
            assertEquals(202, detail.getLong("counts"));
            assertEquals(1000, detail.getLong("timestamp"));
            assertEquals(1.0, detail.getDouble("duration"), 0);
        } finally {
            if (file.exists()) assertTrue(file.delete());
        }
    }

    @Test public void oldPageRejectsNewLiveAnchorsAndDetachedOriginCanFollowAgain() {
        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
        assertEquals("", data.takeSnapshot().firstSuffix());
        SpectrogramArchive archive = new SpectrogramArchive();
        File file = new File(app.getCacheDir(), "anchor-" + System.nanoTime() + ".aswf");
        archive.live = true;
        archive.append(new SpectrogramArchive.Part(file, "A", 2, 1));
        AtomSpectraSpectrogramData initial = new AtomSpectraSpectrogramData();
        initial.addWindowSegment(Uri.fromFile(file), 8, 0, "A");
        initial.addDelta(new long[]{1, 0}, 1, 1000, new double[]{0, 1}, RowTelemetry.EMPTY);
        data.replace(initial, archive, 0);
        AtomSpectraSpectrogramData.Snapshot first = data.takeSnapshot();
        data.addDelta(new long[]{2, 0}, 1, 2000, new double[]{0, 1}, RowTelemetry.EMPTY);
        AtomSpectraSpectrogramData.Snapshot latest = data.takeSnapshot();
        AtomSpectraSpectrogramView.SelectionBound a = first.project(0), b = latest.project(1);
        assertNotNull(a);
        assertNotNull(b);
        assertEquals(1, first.globalRow(b));
        assertNull(first.range(a, b));
        assertNull(first.range(b, a));
        assertEquals(1, latest.range(a, b).last);
        AtomSpectraSpectrogramData detached = new AtomSpectraSpectrogramData();
        detached.addWindowSegment(Uri.fromFile(file), 8, 0, "A");
        detached.addDelta(new long[]{1, 0}, 1, 1000, new double[]{0, 1}, RowTelemetry.EMPTY);
        assertTrue(data.moveWindow(detached, archive, 0));
        assertFalse(data.followsTail());
        assertEquals(1, data.takeSnapshot().rowCount());
        assertTrue(data.releaseShortPage(data.takeSnapshot()));
        assertTrue(data.followsTail());
        assertEquals(2, data.takeSnapshot().rowCount());
        data.interrupted(file);
        assertTrue(archive.incomplete);
        data.interrupted(file);
        assertFalse(archive.live);
        assertEquals(2, archive.total);
        data.clear();
    }

    @Test public void bandReloadUsesOriginalChannelsAndWindowOffset() throws Exception {
        File file = File.createTempFile("band-", ".aswf", app.getCacheDir());
        assertTrue(file.delete());
        try (aswf8.AswfWriter.WriterSession w = aswf8.AswfWriter.createLive(file.getPath(), 8192)) {
            for (int i = 0; i < 8; i++) {
                long[] counts = new long[8192];
                counts[3010] = i;
                counts[3011] = 100;
                w.write(counts, 1000000);
            }
            w.complete();
        }
        CancellationToken token = new CancellationToken();
        SpectrogramArchive archive = new SpectrogramArchive();
        archive.append(new SpectrogramArchive.Part(file, 8, token));
        AtomSpectraSpectrogramData.SegmentData s = archive.window(4, 3, token, v -> {})
                .takeSnapshot().getSegments().get(0);
        SpectrogramBand band = new SpectrogramBand(false, 3010, 3010);
        s.refreshBand(band, token);
        assertEquals(1024, s.getSpectrogram().get(0).length);
        assertEquals(104, s.chart.get(0).total, 0);
        assertEquals(4, s.chart.get(0).value(band), 0);
        assertEquals(6, s.chart.get(2).value(band), 0);
        // Only the middle row has an out-of-date band. Preserve both cached ends.
        s.chart.get(1).update(SpectrogramBand.FULL, new long[]{5, 100}, 1, new double[]{0, 1});
        assertTrue(Double.isNaN(s.chart.get(1).value(band)));
        s.refreshBand(band, token);
        assertEquals(5, s.chart.get(1).value(band), 0);
        assertTrue(file.delete());
        s.refreshBand(band, token);
        for (int i = 0; i < 3; i++) assertEquals(4 + i, s.chart.get(i).value(band), 0);

        AtomSpectraSpectrogramData memory = new AtomSpectraSpectrogramData();
        memory.addWindowSegment(null, 0, 0);
        memory.addDelta(new long[]{11, 3}, 2, 2000, new double[]{0, 1}, RowTelemetry.EMPTY);
        AtomSpectraSpectrogramData.SegmentData local = memory.takeSnapshot().getSegments().get(0);
        SpectrogramBand missing = new SpectrogramBand(false, 0, 0);
        local.refreshBand(missing, token);
        assertTrue(Double.isNaN(local.chart.get(0).value(missing)));
        assertEquals(7, local.chart.get(0).total, 0);
        memory.clear();
    }
    private static AtomSpectraSpectrogramView findSpectrogram(View view) {
        if (view instanceof AtomSpectraSpectrogramView) return (AtomSpectraSpectrogramView) view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                AtomSpectraSpectrogramView found = findSpectrogram(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    // Mirrors SpectrogramNavigator.windowSize(1) for this non-live archive.
    private static int navigationWindow(AtomSpectraSpectrogramView plot) {
        boolean restricted = SpectrogramMemory.profile() != 0;
        int screens = restricted ? 2 : 6;
        int cap = restricted ? SpectrogramMemory.window(plot.getWidth(), plot.getHeight(), 1)
                : Math.min(2048, Math.max(1, SpectrogramMemory.rows()));
        return Math.min(cap, Math.max(256, plot.linesPerScreen() * screens + 128));
    }

    private static int fitPlotToWindow(AtomSpectraSpectrogramView plot) {
        int height = plot.getHeight();
        for (int pass = 0; pass < 16; pass++) {
            int lines = plot.linesPerScreen();
            int window = navigationWindow(plot);
            if (lines == window) return window;
            int next = height + (window - lines) * plot.linePixels();
            if (next <= 0 || next == height) break;
            height = next;
            plot.layout(0, 0, plot.getWidth(), height);
        }
        return plot.linesPerScreen() == navigationWindow(plot) ? navigationWindow(plot) : -1;
    }

    private static int liveNavigationWindow(AtomSpectraSpectrogramView plot) {
        int cap = SpectrogramMemory.window(plot.getWidth(), plot.getHeight(), 1);
        return Math.min(cap, Math.max(256, plot.linesPerScreen() * 2 + 128));
    }

    private static int fitPlotToLiveWindow(AtomSpectraSpectrogramView plot) {
        int height = plot.getHeight();
        for (int pass = 0; pass < 16; pass++) {
            int lines = plot.linesPerScreen();
            int window = liveNavigationWindow(plot);
            if (lines == window) return window;
            int next = height + (window - lines) * plot.linePixels();
            if (next <= 0 || next == height) break;
            height = next;
            plot.layout(0, 0, plot.getWidth(), height);
        }
        return plot.linesPerScreen() == liveNavigationWindow(plot) ? liveNavigationWindow(plot) : -1;
    }

    private static AtomSpectraSpectrogramData.Snapshot panAndAwait(
            Instrumentation instrumentation, AtomSpectraSpectrogramView plot, SpectrogramNavigator navigator,
            AtomicReference<CountDownLatch> pending, AtomicReference<AtomSpectraSpectrogramData.Snapshot> shown,
            int dy, int overflow) throws Exception {
        final AtomSpectraSpectrogramData.Snapshot before = shown.get();
        final CountDownLatch loaded = new CountDownLatch(1);
        pending.set(loaded);
        instrumentation.runOnMainSync(() -> navigator.pan(dy, overflow));
        assertTrue("Page was not published", loaded.await(15, TimeUnit.SECONDS));
        final AtomSpectraSpectrogramData.Snapshot[] result = new AtomSpectraSpectrogramData.Snapshot[1];
        instrumentation.runOnMainSync(() -> result[0] = plot.getSnapshot());
        assertNotSame(before, result[0]);
        shown.set(result[0]);
        return result[0];
    }

    private static void assertNavigatorPage(AtomSpectraSpectrogramView plot, SpectrogramNavigator navigator,
            SpectrogramUIViewState state, AtomSpectraSpectrogramData.Snapshot page, long first,
            int rows, long total, long selectedLeft, long selectedRight) {
        assertEquals(first, page.firstRow());
        assertEquals(rows, page.rowCount());
        assertEquals(total, page.totalRows());
        assertEquals(first, navigator.visibleFirst());
        assertEquals(first + rows - 1, navigator.visibleLast());
        assertTrue(state.fgSelected);
        assertFalse(state.fgLost);
        assertEquals(selectedLeft, page.globalRow(state.fgLeftBound));
        assertEquals(selectedRight, page.globalRow(state.fgRightBound));
        assertEquals(selectedLeft, page.globalRow(plot.getFgLeftHandleRow()));
        assertEquals(selectedRight, page.globalRow(plot.getFgRightHandleRow()));
    }

    @Test public void largePageOverflowPansBothWaysAndPreservesSelection() throws Exception {
        final Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        final AtomSpectraSpectrogramView[] plotRef = new AtomSpectraSpectrogramView[1];
        final SpectrogramNavigator[] navigatorRef = new SpectrogramNavigator[1];
        final int[][] originalBounds = new int[1][];
        final int[] originalVisibility = new int[1];
        final int[] linePixels = new int[1];
        Activity started = null;
        File file = null;
        model.clear();
        SpectrogramMemory.reset();
        try {
            final AtomSpectraSpectrogram activity = (AtomSpectraSpectrogram) instrumentation.startActivitySync(
                    new Intent(app, AtomSpectraSpectrogram.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            started = activity;
            instrumentation.waitForIdleSync();

            final int[] windowRef = new int[1];
            instrumentation.runOnMainSync(() -> {
                AtomSpectraSpectrogramView plot = findSpectrogram(activity.findViewById(android.R.id.content));
                assertNotNull("Spectrogram view is missing", plot);
                plotRef[0] = plot;
                originalBounds[0] = new int[]{plot.getLeft(), plot.getTop(), plot.getRight(), plot.getBottom()};
                originalVisibility[0] = plot.getVisibility();
                plot.setVisibility(View.GONE);
                windowRef[0] = fitPlotToWindow(plot);
                linePixels[0] = plot.linePixels();
            });
            final int window = windowRef[0];
            assertTrue("Cannot align viewport with navigator window", window > 0);
            assertTrue("Sub-row overflow requires more than one pixel per row", linePixels[0] > 1);

            final int total = 4 * window;
            file = File.createTempFile("navigator-overflow-", ".aswf", app.getCacheDir());
            assertTrue(file.delete());
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 3)) {
                for (int i = 0; i < total; i++) writer.write(new long[]{i + 1, 1, 0}, 1000000);
                writer.complete();
            }
            final SpectrogramArchive archive = new SpectrogramArchive();
            archive.id = "navigator-overflow";
            archive.append(new SpectrogramArchive.Part(file, 8, new CancellationToken()));
            final long startRow = window;
            final int selectedLeft = window + window / 4;
            final int selectedRight = window + window * 3 / 4;
            final AtomicReference<AtomSpectraSpectrogramData.Snapshot> shown = new AtomicReference<>();
            final AtomicReference<CountDownLatch> pending = new AtomicReference<>();
            final AtomSpectraSpectrogramData page = archive.window(startRow, window,
                    new CancellationToken(), ignored -> {});
            final AtomSpectraSpectrogramView plot = plotRef[0];

            instrumentation.runOnMainSync(() -> {
                model.replace(page, archive, startRow);
                AtomSpectraSpectrogramData.Snapshot initial = model.takeSnapshot();
                SpectrogramUIViewState state = SpectrogramUIViewState.instance;
                state.onNewRecording(archive.id);
                state.fitTime = false;
                state.autoScroll = false;
                state.sbin = 1;
                state.selectRegion(false);
                AtomSpectraSpectrogramView.SelectionBound zero =
                        AtomSpectraSpectrogramView.SelectionBound.zeroIndex();
                state.setSelection(zero, zero, initial.atRow(selectedLeft), initial.atRow(selectedRight));
                state.pin(initial);
                plot.renderSpectrogram(initial, state, false);
                shown.set(plot.getSnapshot());
                SpectrogramNavigator navigator = new SpectrogramNavigator(activity, plot, () -> plot.invalidate());
                navigatorRef[0] = navigator;
                plot.setOnSpectrogramStateChangedListener(
                        new AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener() {
                    @Override public void onRowSelectionChanged() {}
                    @Override public void onVisibleChannelsChanged(int startChannel, int endChannel) {}
                    @Override public void onViewportChanged() {
                        CountDownLatch loaded = pending.get();
                        if (loaded != null && plot.getSnapshot() != shown.get()) loaded.countDown();
                    }
                });
                navigator.bind(initial);
            });

            assertNavigatorPage(plot, navigatorRef[0], SpectrogramUIViewState.instance, shown.get(),
                    startRow, window, total, selectedLeft, selectedRight);

            // At a page exactly fitting the plot, zero/sub-row overflow stays inside lines 507-509.
            instrumentation.runOnMainSync(() -> navigatorRef[0].pan(0, 0));
            final AtomSpectraSpectrogramData.Snapshot[] unchanged = new AtomSpectraSpectrogramData.Snapshot[1];
            instrumentation.runOnMainSync(() -> unchanged[0] = plot.getSnapshot());
            assertSame(shown.get(), unchanged[0]);

            AtomSpectraSpectrogramData.Snapshot current = panAndAwait(instrumentation, plot, navigatorRef[0],
                    pending, shown, 1, 1);
            assertNavigatorPage(plot, navigatorRef[0], SpectrogramUIViewState.instance, current,
                    startRow, window, total, selectedLeft, selectedRight);

            current = panAndAwait(instrumentation, plot, navigatorRef[0], pending, shown, -1, -1);
            assertNavigatorPage(plot, navigatorRef[0], SpectrogramUIViewState.instance, current,
                    startRow, window, total, selectedLeft, selectedRight);

            final int forwardRows = window / 4;
            current = panAndAwait(instrumentation, plot, navigatorRef[0], pending, shown,
                    1, forwardRows * linePixels[0]);
            assertNavigatorPage(plot, navigatorRef[0], SpectrogramUIViewState.instance, current,
                    startRow + forwardRows, window, total, selectedLeft, selectedRight);

            final int backRows = window / 8;
            current = panAndAwait(instrumentation, plot, navigatorRef[0], pending, shown,
                    -1, -backRows * linePixels[0]);
            assertNavigatorPage(plot, navigatorRef[0], SpectrogramUIViewState.instance, current,
                    startRow + forwardRows - backRows, window, total, selectedLeft, selectedRight);
        } finally {
            final Activity activity = started;
            if (activity != null) {
                instrumentation.runOnMainSync(() -> {
                    AtomSpectraSpectrogramView plot = plotRef[0];
                    if (plot != null) plot.setOnSpectrogramStateChangedListener(null);
                    if (navigatorRef[0] != null) navigatorRef[0].close();
                    if (plot != null) {
                        if (originalBounds[0] != null)
                            plot.layout(originalBounds[0][0], originalBounds[0][1],
                                    originalBounds[0][2], originalBounds[0][3]);
                        plot.setVisibility(originalVisibility[0]);
                    }
                    activity.finish();
                });
                instrumentation.waitForIdleSync();
            }
            model.clear();
            SpectrogramUIViewState.instance.onNewRecording("");
            SpectrogramMemory.reset();
            if (file != null && file.exists()) assertTrue(file.delete());
        }
    }
    @Test public void livePartialPanAndBinChangeKeepBoundsSelectionAndTailDetached() throws Exception {
        final Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        final AtomSpectraSpectrogramView[] plotRef = new AtomSpectraSpectrogramView[1];
        final SpectrogramNavigator[] navigatorRef = new SpectrogramNavigator[1];
        final int[][] originalBounds = new int[1][];
        final int[] originalVisibility = new int[1];
        final int[] linePixels = new int[1];
        final SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        final int savedSbin = state.sbin;
        final android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        final boolean hadSbin = prefs.contains(Constants.CONFIG.CONF_SPG_SBIN);
        final int savedSbinPref = prefs.getInt(Constants.CONFIG.CONF_SPG_SBIN, 1);
        Activity started = null;
        File file = null;
        model.clear();
        SpectrogramMemory.reset();
        try {
            final AtomSpectraSpectrogram activity = (AtomSpectraSpectrogram) instrumentation.startActivitySync(
                    new Intent(app, AtomSpectraSpectrogram.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            started = activity;
            instrumentation.waitForIdleSync();

            final int[] windowRef = new int[1];
            instrumentation.runOnMainSync(() -> {
                AtomSpectraSpectrogramView plot = findSpectrogram(activity.findViewById(android.R.id.content));
                assertNotNull("Spectrogram view is missing", plot);
                plotRef[0] = plot;
                originalBounds[0] = new int[]{plot.getLeft(), plot.getTop(), plot.getRight(), plot.getBottom()};
                originalVisibility[0] = plot.getVisibility();
                plot.setVisibility(View.GONE);
                windowRef[0] = fitPlotToLiveWindow(plot);
                linePixels[0] = plot.linePixels();
            });
            final int window = windowRef[0];
            assertTrue("Cannot align viewport with live navigator window", window > 0);
            assertTrue("Sub-row overflow requires more than one pixel per row", linePixels[0] > 1);

            final int total = 2 * window;
            file = File.createTempFile("navigator-live-", ".aswf", app.getCacheDir());
            assertTrue(file.delete());
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 3)) {
                for (int i = 0; i < total; i++) writer.write(new long[]{i + 1, 1, 0}, 1000000);
                writer.complete();
            }
            final SpectrogramArchive archive = new SpectrogramArchive();
            archive.id = "navigator-live-partial";
            archive.live = true;
            archive.append(new SpectrogramArchive.Part(file, 8, new CancellationToken()));
            final int startRow = total - window;
            final int selectedLeft = startRow + window / 4;
            final int selectedRight = startRow + window * 3 / 4;
            final AtomicReference<AtomSpectraSpectrogramData.Snapshot> shown = new AtomicReference<>();
            final AtomicReference<CountDownLatch> pending = new AtomicReference<>();
            final AtomSpectraSpectrogramData[] pageRef = {archive.window(startRow, window,
                    new CancellationToken(), ignored -> {})};
            final AtomSpectraSpectrogramView plot = plotRef[0];

            instrumentation.runOnMainSync(() -> {
                model.replace(pageRef[0], archive, startRow);
                AtomSpectraSpectrogramData.Snapshot initial = model.takeSnapshot();
                state.onNewRecording(archive.id);
                state.fitTime = false;
                state.autoScroll = false;
                state.sbin = 1;
                state.selectRegion(false);
                AtomSpectraSpectrogramView.SelectionBound zero =
                        AtomSpectraSpectrogramView.SelectionBound.zeroIndex();
                state.setSelection(zero, zero, initial.atRow(selectedLeft), initial.atRow(selectedRight));
                state.pin(initial);
                plot.renderSpectrogram(initial, state, false);
                shown.set(plot.getSnapshot());
                SpectrogramNavigator navigator = new SpectrogramNavigator(activity, plot, () -> plot.invalidate());
                navigatorRef[0] = navigator;
                plot.setOnSpectrogramStateChangedListener(
                        new AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener() {
                    @Override public void onRowSelectionChanged() {}
                    @Override public void onVisibleChannelsChanged(int startChannel, int endChannel) {}
                    @Override public void onViewportChanged() {
                        CountDownLatch loaded = pending.get();
                        if (loaded != null && plot.getSnapshot() != shown.get()) loaded.countDown();
                    }
                });
                navigator.bind(initial);
            });
            pageRef[0] = null;
            final SpectrogramNavigator navigator = navigatorRef[0];
            assertNotNull(navigator);
            AtomSpectraSpectrogramData.Snapshot current = shown.get();
            assertTrue(model.followsTail());
            assertNavigatorPage(plot, navigator, state, current,
                    startRow, window, total, selectedLeft, selectedRight);

            final AtomSpectraSpectrogramData.Snapshot[] result = new AtomSpectraSpectrogramData.Snapshot[1];
            final boolean[] binAccepted = new boolean[1];
            instrumentation.runOnMainSync(() -> binAccepted[0] = navigator.changeBin(2, -1, null));
            assertFalse(binAccepted[0]);
            instrumentation.runOnMainSync(() -> result[0] = plot.getSnapshot());
            assertSame(current, result[0]);
            assertTrue(model.followsTail());

            pending.set(null);
            instrumentation.runOnMainSync(() -> navigator.pan(1, linePixels[0]));
            instrumentation.runOnMainSync(() -> result[0] = plot.getSnapshot());
            assertSame(current, result[0]);
            assertTrue(model.followsTail());

            AtomSpectraSpectrogramData.Snapshot previous = current;
            final CountDownLatch reversed = new CountDownLatch(1);
            pending.set(reversed);
            instrumentation.runOnMainSync(() -> {
                navigator.pan(-1, -total * linePixels[0]);
                navigator.pan(1, 1);
            });
            assertTrue("Reversed live pan was not published", reversed.await(15, TimeUnit.SECONDS));
            instrumentation.runOnMainSync(() -> result[0] = plot.getSnapshot());
            current = result[0];
            assertNotSame(previous, current);
            previous = null;
            shown.set(current);
            assertNavigatorPage(plot, navigator, state, current,
                    startRow, window, total, selectedLeft, selectedRight);
            assertFalse(model.followsTail());

            current = panAndAwait(instrumentation, plot, navigator,
                    pending, shown, -1, -total * linePixels[0]);
            assertNavigatorPage(plot, navigator, state, current, 0, window, total, selectedLeft, selectedRight);
            assertFalse(model.followsTail());

            pending.set(null);
            instrumentation.runOnMainSync(() -> navigator.pan(-1, -linePixels[0]));
            instrumentation.runOnMainSync(() -> result[0] = plot.getSnapshot());
            assertSame(current, result[0]);
            assertFalse(model.followsTail());

            previous = current;
            final CountDownLatch topReversed = new CountDownLatch(1);
            pending.set(topReversed);
            instrumentation.runOnMainSync(() -> {
                navigator.pan(1, total * linePixels[0]);
                navigator.pan(-1, -1);
            });
            assertTrue("Reversed top pan was not published", topReversed.await(15, TimeUnit.SECONDS));
            instrumentation.runOnMainSync(() -> result[0] = plot.getSnapshot());
            current = result[0];
            assertNotSame(previous, current);
            previous = null;
            shown.set(current);
            assertNavigatorPage(plot, navigator, state, current,
                    0, window, total, selectedLeft, selectedRight);
            assertFalse(model.followsTail());

            current = panAndAwait(instrumentation, plot, navigator,
                    pending, shown, 1, total * linePixels[0]);
            assertNavigatorPage(plot, navigator, state, current,
                    startRow, window, total, selectedLeft, selectedRight);
            assertFalse(model.followsTail());

            pending.set(null);
            instrumentation.runOnMainSync(() -> navigator.pan(1, linePixels[0]));
            instrumentation.runOnMainSync(() -> result[0] = plot.getSnapshot());
            assertSame(current, result[0]);
            assertFalse(model.followsTail());

            previous = current;
            final CountDownLatch binned = new CountDownLatch(1);
            pending.set(binned);
            final boolean[] changed = new boolean[1];
            instrumentation.runOnMainSync(() -> changed[0] = navigator.changeBin(2, -1, null));
            assertTrue(changed[0]);
            assertTrue("Live bin change was not published", binned.await(15, TimeUnit.SECONDS));
            instrumentation.runOnMainSync(() -> result[0] = plot.getSnapshot());
            current = result[0];
            assertNotSame(previous, current);
            previous = null;
            shown.set(current);
            assertFalse(model.followsTail());
            assertEquals(2, current.stride());
            assertEquals(total, current.totalRows());
            assertEquals(total, current.firstRow() + current.rowCount());
            assertEquals(total - 1, navigator.visibleLast());
            assertTrue(navigator.visibleFirst() >= current.firstRow());
            assertTrue(state.fgSelected);
            assertFalse(state.fgLost);
            assertEquals(selectedLeft, current.globalRow(state.fgLeftBound));
            assertEquals(selectedRight, current.globalRow(state.fgRightBound));
            assertEquals(selectedLeft, current.globalRow(plot.getFgLeftHandleRow()));
            assertEquals(selectedRight, current.globalRow(plot.getFgRightHandleRow()));

            previous = current;
            final int focus = (int) Math.max(current.firstRow(),
                    Math.min(current.firstRow() + current.rowCount() - 1, selectedRight));
            final AtomSpectraSpectrogramView.TimeAnchor point =
                    new AtomSpectraSpectrogramView.TimeAnchor(focus, .5f, .5f);
            final CountDownLatch focusedLatch = new CountDownLatch(1);
            pending.set(focusedLatch);
            final boolean[] focusedAccepted = new boolean[1];
            instrumentation.runOnMainSync(() -> focusedAccepted[0] = navigator.changeBin(4, focus, point));
            assertTrue(focusedAccepted[0]);
            assertTrue("Focused live bin change was not published",
                    focusedLatch.await(15, TimeUnit.SECONDS));
            instrumentation.runOnMainSync(() -> result[0] = plot.getSnapshot());
            current = result[0];
            assertNotSame(previous, current);
            previous = null;
            shown.set(current);
            assertFalse(model.followsTail());
            assertEquals(4, current.stride());
            assertEquals(total, current.totalRows());
            assertTrue(current.firstRow() >= 0);
            assertTrue(current.firstRow() + current.rowCount() <= total);
            assertNotNull(current.atRow(focus));
            assertTrue(navigator.visibleFirst() >= current.firstRow());
            assertTrue(navigator.visibleLast() < current.firstRow() + current.rowCount());
            assertTrue(navigator.visibleFirst() <= focus && focus <= navigator.visibleLast());
            assertTrue(state.fgSelected);
            assertFalse(state.fgLost);
            assertEquals(selectedLeft, current.globalRow(state.fgLeftBound));
            assertEquals(selectedRight, current.globalRow(state.fgRightBound));
            assertEquals(selectedLeft, current.globalRow(plot.getFgLeftHandleRow()));
            assertEquals(selectedRight, current.globalRow(plot.getFgRightHandleRow()));
        } finally {
            final Activity activity = started;
            if (activity != null) {
                instrumentation.runOnMainSync(() -> {
                    AtomSpectraSpectrogramView plot = plotRef[0];
                    if (plot != null) plot.setOnSpectrogramStateChangedListener(null);
                    if (navigatorRef[0] != null) navigatorRef[0].close();
                    if (plot != null) {
                        if (originalBounds[0] != null)
                            plot.layout(originalBounds[0][0], originalBounds[0][1],
                                    originalBounds[0][2], originalBounds[0][3]);
                        plot.setVisibility(originalVisibility[0]);
                    }
                    activity.finish();
                });
                instrumentation.waitForIdleSync();
            }
            model.clear();
            state.onNewRecording("");
            SpectrogramMemory.reset();
            android.content.SharedPreferences.Editor restore = prefs.edit();
            if (hadSbin) restore.putInt(Constants.CONFIG.CONF_SPG_SBIN, savedSbinPref);
            else restore.remove(Constants.CONFIG.CONF_SPG_SBIN);
            assertTrue(restore.commit());
            state.sbin = savedSbin;
            if (file != null && file.exists()) assertTrue(file.delete());
        }
    }
    @Test public void directRecordingRejectsPrivateSpectrogramsDirectory() throws Exception {
        File privateDir = new File(app.getFilesDir(), "spectrograms");
        boolean created = privateDir.mkdirs();
        assertTrue(created || privateDir.isDirectory());
        SpectrogramDirect opened = null;
        try {
            opened = SpectrogramStorage.directRecording(app, privateDir.getAbsolutePath(),
                    "history", 1700000000000L, false);
            assertNull(opened);
        } finally {
            if (opened != null) {
                try { opened.close(); }
                finally { opened.file.delete(); }
            }
            if (created) privateDir.delete();
        }
    }

}
