package org.fe57.atomspectra;

import android.content.Context;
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
            repaired.delete();
            new File(app.getFilesDir(), "aswf-crash-ready").delete();
            marker.edit().clear().apply();
        }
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

    @Test public void lossBreaksContinuityButNotSeriesAndIdenticalCountersResume() throws Exception {
        model.clear();
        AtomicReference<Exception> error = new AtomicReference<>();
        SpectrogramRecorder recorder = new SpectrogramRecorder(app, new SpectrogramRecorder.Listener() {
            public void opened() {}
            public void closed() {}
            public void updated() {}
            public void failed(Exception e) { error.set(e); }
        });
        for (int i : new int[]{10, 11, 11, 12, 20, 21}) {
            if (i == 20) recorder.suspended();
            recorder.frame(frame(i), "history", 1, false, null, Float.NaN, null, SensitivityProfile.NANO8);
            if (i == 11) recorder.suspended();
        }
        CountDownLatch done = new CountDownLatch(1);
        recorder.shutdown(done::countDown);
        assertTrue(done.await(10, TimeUnit.SECONDS));
        if (error.get() != null) throw error.get();
        List<File> files = SpectrogramCatalog.files(app, model.getRecordingId());
        // Changed counters after a suspension require a fresh baseline.
        assertEquals(3, files.size());
        SpectrogramArchive history = model.archive();
        assertEquals(2, history.total);
        assertEquals(2, history.range(0, 1).ranges.size());
        model.clear();
        for (File file : files) assertTrue(file.exists());
        try (SpectrogramReader reader = new SpectrogramReader(files.get(2), 8)) {
            assertTrue(reader.gapBefore());
        }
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
        file.delete();
    }
}
