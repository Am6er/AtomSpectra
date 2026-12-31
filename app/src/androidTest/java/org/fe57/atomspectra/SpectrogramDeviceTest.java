package org.fe57.atomspectra;

import android.content.Context;
import android.location.Location;
import android.net.Uri;

import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class SpectrogramDeviceTest {
    private final Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();
    private final AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;

    private final List<File> created = new ArrayList<>();

    private void trackRecording() {
        created.add(data.archive().tail().file);
    }

    // Retry from Settings publishes the entire queue. Never leave our fixture files for another test.
    @org.junit.After public void releaseTestRecordings() throws Exception {
        if (created.isEmpty()) return;
        data.clear();
        SpectrogramTestRecordings.release(app, created);
    }

    @Test public void emptyPublicationRetryFinishesBeforeAnyRecordingIsOpened() throws Exception {
        android.content.SharedPreferences queue = app.getSharedPreferences("retry-empty-test", Context.MODE_PRIVATE);
        Context isolated = new android.content.ContextWrapper(app) {
            @Override public Context getApplicationContext() { return this; }
            @Override public android.content.SharedPreferences getSharedPreferences(String name, int mode) {
                return "pending-aswf".equals(name) ? queue : super.getSharedPreferences(name, mode);
            }
        };
        assertTrue(queue.getAll().isEmpty());
        String recording = data.getRecordingId();
        CountDownLatch finished = new CountDownLatch(1);
        // A second callback joins the retry or follows it after the first queue was drained.
        SpectrogramStorage.retry(isolated);
        SpectrogramStorage.retry(isolated, finished::countDown);
        assertTrue("Retry did not complete", finished.await(5, TimeUnit.SECONDS));
        assertFalse(SpectrogramStorage.retrying());
        assertTrue(queue.getAll().isEmpty());
        assertEquals(recording, data.getRecordingId());
    }

    @Test public void openPickerShowsDeviceFilesWithoutAConfiguredFolder() throws Exception {
        android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String key = Constants.CONFIG.CONF_DIRECTORY_SELECTED;
        String previous = prefs.getString(key, null);
        android.app.Instrumentation test = InstrumentationRegistry.getInstrumentation();
        android.app.UiAutomation ui = test.getUiAutomation();
        android.accessibilityservice.AccessibilityServiceInfo info = ui.getServiceInfo();
        int flags = info.flags;
        try {
            info.flags |= android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
            ui.setServiceInfo(info);
            assertTrue(prefs.edit().remove(key).commit());
            File source = SpectrogramStorage.newRecording(app);
            created.add(source);
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(source.getPath(), 2)) {
                writer.write(new long[]{10, 20}, 1000000);
                writer.complete();
            }
            SpectrogramCatalog.register(app, source, java.util.UUID.randomUUID().toString());
            assertTrue(SpectrogramCatalog.localFiles(app).contains(source));
            try (ActivityScenario<AtomSpectraSpectrogram> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                AtomicReference<String> label = new AtomicReference<>();
                screen.onActivity(a -> {
                    label.set(a.getString(R.string.spg_ui_device));
                    assertTrue(a.findViewById(R.id.spgOpen).performClick());
                });
                long until = android.os.SystemClock.uptimeMillis() + 5000;
                do {
                    android.view.accessibility.AccessibilityNodeInfo root = ui.getRootInActiveWindow();
                    if (root != null) {
                        for (android.view.accessibility.AccessibilityNodeInfo node :
                                root.findAccessibilityNodeInfosByViewId(app.getResources().getResourceName(R.id.pickerLocation)))
                            if (node.isVisibleToUser() && label.get().equals(String.valueOf(node.getText()))) return;
                    }
                    android.os.SystemClock.sleep(25);
                } while (android.os.SystemClock.uptimeMillis() < until);
                fail("Device file picker was not visible");
            }
        } finally {
            info.flags = flags;
            ui.setServiceInfo(info);
            assertTrue(prefs.edit().putString(key, previous).commit());
        }
    }

    @Test public void rangeExportRejectsCalibrationAbovePolynomialLimit() throws Exception {
        int channels = 64;
        double[] coefficients = new double[Constants.MAX_POLI_SIZE + 2];
        coefficients[1] = 1;
        coefficients[coefficients.length - 1] = 1e-10;
        Calibration scale = new Calibration(channels);
        scale.Calculate(coefficients);
        assertTrue(scale.isCorrect());
        assertEquals(Constants.MAX_POLI_SIZE + 1, scale.getFactor());
        SpectrogramRangeExporter.Sum sum = new SpectrogramRangeExporter.Sum();
        sum.add(new long[channels], 1000, 2000, coefficients, "detector");
        assertEquals(app.getString(R.string.spg_uncalibrated),
                assertThrows(java.io.IOException.class, () -> sum.spectrum(app, "range")).getMessage());
    }

    @Test public void replacedRecordingCannotMixCachedBlocksAndNewEdges() throws Exception {
        verifyBlockCacheInvalidation(false);
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 27)
    @Test public void inPlaceRewriteWithRestoredMtimeInvalidatesCachedBlocks() throws Exception {
        verifyBlockCacheInvalidation(true);
    }

    // File.length() and lastModified() are separate probes from stat(). Reproduce
    // replacements between probes without racing a second writer on the device.
    private static void verifyBlockIdentity(SpectrogramArchive.Part part) throws Exception {
        android.system.StructStat s = android.system.Os.stat(part.file.getPath());
        java.lang.reflect.Method create = SpectrogramBlockSums.class.getDeclaredMethod("create",
                SpectrogramArchive.Part.class, int.class, long.class, android.system.StructStat.class);
        create.setAccessible(true);
        assertBlockIdentity(create, part, s, true);
        if (android.os.Build.VERSION.SDK_INT >= 27) {
            assertBlockIdentity(create, part, new android.system.StructStat(s.st_dev ^ 1, s.st_ino,
                    s.st_mode, s.st_nlink, s.st_uid, s.st_gid, s.st_rdev, s.st_size,
                    s.st_atim, s.st_mtim, s.st_ctim, s.st_blksize, s.st_blocks), false);
            assertBlockIdentity(create, part, new android.system.StructStat(s.st_dev, s.st_ino,
                    s.st_mode, s.st_nlink, s.st_uid, s.st_gid, s.st_rdev, s.st_size + 1,
                    s.st_atim, s.st_mtim, s.st_ctim, s.st_blksize, s.st_blocks), false);
            android.system.StructTimespec prior = new android.system.StructTimespec(
                    s.st_mtim.tv_sec, s.st_mtim.tv_nsec ^ 1);
            assertBlockIdentity(create, part, new android.system.StructStat(s.st_dev, s.st_ino,
                    s.st_mode, s.st_nlink, s.st_uid, s.st_gid, s.st_rdev, s.st_size,
                    s.st_atim, prior, s.st_ctim, s.st_blksize, s.st_blocks), false);
        } else {
            assertBlockIdentity(create, part, new android.system.StructStat(s.st_dev, s.st_ino,
                    s.st_mode, s.st_nlink, s.st_uid, s.st_gid, s.st_rdev, s.st_size,
                    s.st_atime, s.st_mtime, s.st_ctime - 1, s.st_blksize, s.st_blocks), false);
        }
    }

    private static void assertBlockIdentity(java.lang.reflect.Method create,
            SpectrogramArchive.Part part, android.system.StructStat identity, boolean expected) throws Exception {
        SpectrogramBlockSums cache = (SpectrogramBlockSums) create.invoke(null, part, 256, 1L << 20, identity);
        assertNotNull(cache);
        assertEquals(expected, cache.current(part));
    }

    @Test public void overviewTrimSkipsUnlistablePathAndKeepsGoingAfterFailedDeletion() throws Exception {
        org.junit.rules.TemporaryFolder cache = new org.junit.rules.TemporaryFolder(app.getCacheDir());
        cache.create();
        try {
            java.lang.reflect.Method trim = SpectrogramOverview.class.getDeclaredMethod("trim", File.class, long.class);
            trim.setAccessible(true);
            File unrelated = cache.newFile("unrelated.dat");
            java.nio.file.Files.write(unrelated.toPath(), new byte[]{7});
            assertNull(unrelated.listFiles());
            trim.invoke(null, unrelated, 0L);
            assertArrayEquals(new byte[]{7}, java.nio.file.Files.readAllBytes(unrelated.toPath()));

            File blocked = cache.newFolder("blocked.summary");
            File payload = new File(blocked, "keep.bin");
            java.nio.file.Files.write(payload.toPath(), new byte[]{1, 2});
            File stale = cache.newFile("stale.summary");
            java.nio.file.Files.write(stale.toPath(), new byte[]{3});
            assertTrue(blocked.setLastModified(1700000000000L));
            assertTrue(blocked.lastModified() < stale.lastModified());
            trim.invoke(null, cache.getRoot(), 0L);
            assertArrayEquals(new byte[]{1, 2}, java.nio.file.Files.readAllBytes(payload.toPath()));
            assertFalse(stale.exists());
            assertArrayEquals(new byte[]{7}, java.nio.file.Files.readAllBytes(unrelated.toPath()));
        } finally {
            cache.delete();
        }
    }

    private void verifyBlockCacheInvalidation(boolean inPlace) throws Exception {
        File original = File.createTempFile("block-old", ".aswf", app.getCacheDir());
        File next = File.createTempFile("block-new", ".aswf", app.getCacheDir());
        try {
            for (File file : new File[]{original, next}) {
                assertTrue(file.delete()); // WriterSession requires a new path.
                try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 2)) {
                    for (int i = 0; i < 512; i++) writer.write(new long[]{file == original ? 10 : 20, 1}, 1000000);
                    writer.complete();
                }
                assertTrue(file.setLastModified(1700000000000L));
            }
            assertEquals(original.length(), next.length());
            assertEquals(original.lastModified(), next.lastModified());
            CancellationToken token = new CancellationToken();
            SpectrogramArchive archive = new SpectrogramArchive();
            SpectrogramArchive.Part part = new SpectrogramArchive.Part(original, 8, token);
            archive.append(part);
            if (!inPlace) verifyBlockIdentity(part);
            part.blocks = SpectrogramBlockSums.forFile(part, 256, 1 << 20);
            assertNotNull(part.blocks);
            try (SpectrogramReader reader = new SpectrogramReader(original, 8)) {
                SpectrogramBins.Sink sink = (a,b,c,d,e,f,g,h,i,j,k,l,m,n) -> {};
                SpectrogramBins.scanLevels(reader, 0, reader.rows, new int[]{256}, token,
                        new SpectrogramBins.Sink[]{sink}, true, part.blocks);
            }
            assertTrue(part.blocks.current(part));
            SpectrogramArchive.Range range = new SpectrogramArchive.Range(archive.id, 11, 511, Collections.emptyList());
            assertEquals(5010, SpectrogramSelectionSums.readBlocks(archive, range, token, () -> {}).counts[0]);
            if (inPlace) {
                android.system.StructStat before = android.system.Os.stat(original.getPath());
                try (java.io.FileInputStream input = new java.io.FileInputStream(next);
                     FileOutputStream output = new FileOutputStream(original)) {
                    byte[] buffer = new byte[8192];
                    for (int n; (n = input.read(buffer)) != -1;) output.write(buffer, 0, n);
                }
                assertTrue(original.setLastModified(1700000000000L));
                android.system.StructStat after = android.system.Os.stat(original.getPath());
                assertEquals(before.st_ino, after.st_ino);
                assertEquals(before.st_size, after.st_size);
                assertEquals(before.st_mtim, after.st_mtim);
                assertNotEquals(before.st_ctim, after.st_ctim);
            } else {
                android.system.Os.rename(next.getPath(), original.getPath());
            }
            assertFalse(part.blocks.current(part));
            assertArrayEquals(new long[]{10020, 501},
                    SpectrogramSelectionSums.readBlocks(archive, range, token, () -> {}).counts);
        } finally {
            original.delete();
            next.delete();
        }
    }

    @Test public void recorderCommitsRemainderOnceAndRotatesAtMidnight() throws Exception {
        data.clear();
        List<String> files = new ArrayList<>();
        AtomicReference<Exception> error = new AtomicReference<>();
        SpectrogramRecorder recorder = new SpectrogramRecorder(app, new SpectrogramRecorder.Listener() {
            public void opened() { trackRecording(); files.add(data.getSpectrogramFileName().getPath()); }
            public void updated() {}
            public void closed() {}
            public void failed(Exception e) { error.set(e); }
        });
        java.util.Calendar date = java.util.Calendar.getInstance();
        date.set(2026, 0, 3, 23, 59, 52);
        long start = date.getTimeInMillis();
        for (int i = 0; i < 4; i++) {
            long[] counts = new long[1024];
            counts[5] = new long[]{100,130,170,180}[i];
            double t = new double[]{0,5,8,8.5}[i];
            Spectrum s = new Spectrum(1024).setSpectrum(counts).setSpectrumTime(t)
                    .setSpectrumDate(start + (long)(1000*t)).setDeviceInfo("Test");
            recorder.frame(s, "test-1", 5, true, null, Float.NaN, null, SensitivityProfile.NANO8);
        }
        recorder.boundary(false);
        recorder.boundary(false);
        CountDownLatch stop = new CountDownLatch(1);
        recorder.shutdown(stop::countDown);
        assertTrue(stop.await(15, TimeUnit.SECONDS));
        if (error.get() != null) throw error.get();
        assertEquals(2, files.size());
        String configured = PrefHelper.getASSharedPreferences(app).getString(SpectrogramName.PREFERENCE, "");
        String title = configured.isEmpty() ? "Test" : configured;
        assertTrue(new File(files.get(0)).getName().startsWith(title + "-2026-01-03_23-59-52"));
        assertTrue(new File(files.get(1)).getName().startsWith(title + "-2026-01-04_00-00-00"));
        try (aswf8.AswfReader first = aswf8.AswfReader.open(files.get(0));
             aswf8.AswfReader second = aswf8.AswfReader.open(files.get(1))) {
            assertEquals(15, first.mask());
            assertEquals(100, first.baseline()[5], 0);
            assertEquals(2, first.rowCount());
            assertEquals(30, first.readRow(0).counts[5]);
            assertEquals(40, first.readRow(1).counts[5]);
            assertFalse(first.readRow(0).fields.containsKey(1));
            assertEquals(1, second.rowCount());
            assertEquals(500000, second.readRow(0).durationUs);
            assertEquals(10, second.readRow(0).counts[5]);
        }
        AtomSpectraSpectrogramData.Snapshot snapshot = data.takeSnapshot();
        Spectrum all = SpectrogramRangeExporter.read(app, snapshot.resolveExportRanges(0,0,1,0),
                "sum", new CancellationToken(), s -> {});
        assertEquals(80, all.getTotalCounts());
        assertEquals(8.5, all.getSpectrumTime(), 0);

        SpectrogramArchive archive = new SpectrogramArchive();
        CancellationToken token = new CancellationToken();
        for (int i = 1; i >= 0; i--)
            archive.parts.add(new SpectrogramArchive.Part(new File(files.get(i)), 8, token));
        archive.sortAndCheck();
        assertEquals(3, archive.total);
        AtomSpectraSpectrogramData.Snapshot window = archive.window(1, 2, token, n -> {}).takeSnapshot();
        List<AtomSpectraSpectrogramData.SegmentExportRange> ranges = window.resolveExportRanges(0,0,1,0);
        assertEquals(1, ranges.get(0).fileFromDelta);
        assertEquals(0, ranges.get(1).fileFromDelta);
        Spectrum partial = SpectrogramRangeExporter.read(app, ranges, "partial", token, s -> {});
        assertEquals(50, partial.getTotalCounts());
        assertEquals(3.5, partial.getSpectrumTime(), 0);
        token.cancel();
        try {
            archive.window(0, 1, token, n -> {});
            fail("Cancelled window succeeded");
        } catch (java.io.InterruptedIOException expected) {
            assertEquals(3, data.rowCount());
        }
    }

    @Test public void slowWriterMergesOnlyContinuousFramesAndKeepsLocalFile() throws Exception {
        data.clear();
        CountDownLatch opened = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<Exception> error = new AtomicReference<>();
        SpectrogramRecorder recorder = new SpectrogramRecorder(app, new SpectrogramRecorder.Listener() {
            public void opened() {
                trackRecording();
                opened.countDown();
                try {
                    if (!resume.await(10, TimeUnit.SECONDS)) error.set(new Exception("Writer stalled"));
                } catch (InterruptedException e) { error.set(e); }
            }
            public void updated() {}
            public void closed() {}
            public void failed(Exception e) { error.set(e); }
        });
        try {
            for (int i = 0; i <= 12; i++) {
                long[] counts = new long[1024];
                counts[10] = 100 + 10 * i;
                Spectrum frame = new Spectrum(1024).setSpectrum(counts).setSpectrumTime(5 * i)
                        .setSpectrumDate(1700000000000L + 5000 * i).setDeviceInfo("Test");
                recorder.frame(frame, "test-2", 5, false, null, Float.NaN, null, SensitivityProfile.NANO8);
                if (i == 0) assertTrue(opened.await(10, TimeUnit.SECONDS));
            }
        } finally {
            resume.countDown();
            recorder.shutdown(done::countDown);
        }
        assertTrue(done.await(15, TimeUnit.SECONDS));
        if (error.get() != null) throw error.get();
        File file = new File(data.getSpectrogramFileName().getPath());
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(file.getPath())) {
            assertEquals(7, reader.rowCount());
            assertEquals(60, reader.readRow(6).counts[10]);
            assertEquals(30000000, reader.readRow(6).durationUs);
        }
        assertPublication(file, 7);
        assertTrue(file.exists());
    }

    private void assertPublication(File file, long rows) {
        long pending = app.getSharedPreferences("pending-aswf", Context.MODE_PRIVATE)
                .getLong(file.getName(), Long.MIN_VALUE);
        assertTrue(file.getName(), pending == rows || SpectrogramStorage.hasReceipt(app, file));
    }

    @Test public void rejectedTailPublishesCompletedPrefixAndReportsOnce() throws Exception {
        for (boolean invalid : new boolean[]{false, true}) {
            data.clear();
            List<String> events = new ArrayList<>();
            AtomicReference<Exception> error = new AtomicReference<>();
            CountDownLatch done = new CountDownLatch(1);
            SpectrogramRecorder recorder = new SpectrogramRecorder(app, new SpectrogramRecorder.Listener() {
                public void opened() { trackRecording(); }
                public void updated() {}
                public void closed() { events.add("closed"); }
                public void failed(Exception e) { events.add("failed"); error.set(e); }
            }, new SpectrogramRecorder.FreeSpace() {
                boolean first = true;
                public long bytes(File file) {
                    if (!first) return 0;
                    first = false;
                    return Long.MAX_VALUE;
                }
            });
            for (int i = 0; i < (invalid ? 4 : 3); i++) {
                Spectrum s = new Spectrum(2).setSpectrum(new long[]{i, 0})
                        .setSpectrumTime(new double[]{0, 5, 6, Double.NaN}[i])
                        .setSpectrumDate(1700000000000L + i * 5000L).setDeviceInfo("Test");
                recorder.frame(s, "tail", 5, false, null, Float.NaN, null, SensitivityProfile.NANO8);
            }
            recorder.boundary(false, true);
            recorder.shutdown(done::countDown);
            assertTrue(done.await(10, TimeUnit.SECONDS));
            assertEquals(java.util.Arrays.asList("closed", "failed"), events);
            assertEquals(invalid ? 1 : 0, error.get().getSuppressed().length);
            File file = data.archive().tail().file;
            assertFalse(data.archive().incomplete);
            assertPublication(file, 1);
            try (aswf8.AswfReader reader = aswf8.AswfReader.open(file.getPath())) {
                assertTrue(reader.isComplete());
                assertEquals(1, reader.rowCount());
                assertEquals(1, reader.readRow(0).counts[0]);
            }
        }
    }

    @Test public void clockRollbackSplitsWithoutDroppingCounts() throws Exception {
        data.clear();
        List<File> files = new ArrayList<>();
        AtomicReference<Exception> error = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        SpectrogramRecorder recorder = new SpectrogramRecorder(app, new SpectrogramRecorder.Listener() {
            public void opened() { trackRecording(); files.add(data.archive().tail().file); }
            public void updated() {}
            public void closed() {}
            public void failed(Exception e) { error.set(e); }
        });
        for (int i = 0; i < 4; i++) {
            Spectrum s = new Spectrum(2).setSpectrum(new long[]{10L * i, 0}).setSpectrumTime(i)
                    .setSpectrumDate(1700000000000L + i * 1000L - (i < 2 ? 0 : 86400000L)).setDeviceInfo("Test");
            recorder.frame(s, "clock", 5, true, null, Float.NaN, null, SensitivityProfile.NANO8);
        }
        recorder.shutdown(done::countDown);
        assertTrue(done.await(10, TimeUnit.SECONDS));
        if (error.get() != null) throw error.get();
        assertEquals(2, files.size());
        for (int i = 0; i < files.size(); i++) {
            try (SpectrogramReader reader = new SpectrogramReader(files.get(i), 8)) {
                assertTrue(reader.complete);
                assertEquals(i == 1, reader.gapBefore());
                assertEquals(1, reader.rows);
                int seconds = i + 1;
                reader.readRange(0, 1, row -> {
                    assertTrue(row.hasStart && row.startTicks <= row.endTicks);
                    assertEquals(10L * seconds, row.counts[0]);
                    assertEquals(1000000L * seconds, row.micros);
                });
            }
        }
    }

    @Test public void sdkExamplesOpenOnAndroidWithoutFileExtension() throws Exception {
        Context tests = InstrumentationRegistry.getInstrumentation().getContext();
        for (String name : new String[]{"demo", "v8/demo"}) {
            File sample = File.createTempFile("sdk", ".data", app.getCacheDir());
            try (java.io.InputStream input = tests.getAssets().open("aswf/" + name + ".aswf");
                 FileOutputStream output = new FileOutputStream(sample)) {
                byte[] bytes = new byte[4096];
                int n;
                while ((n = input.read(bytes)) != -1) output.write(bytes, 0, n);
            }
            try {
                CancellationToken token = new CancellationToken();
                SpectrogramArchive archive = new SpectrogramArchive();
                archive.parts.add(new SpectrogramArchive.Part(sample, SpectrogramReader.version(sample), token));
                archive.sortAndCheck();
                assertEquals(Math.min(archive.total, 3), archive.window(0, 3, token, n -> {}).rowCount());
                assertTrue(archive.total > 0);
            } finally { sample.delete(); }
        }
    }

    @Test public void invalidFixFieldsDoNotDiscardIndependentMeasurements() {
        Location invalid = new Location("gps");
        invalid.setLatitude(91);
        invalid.setLongitude(30);
        invalid.setTime(1700000000000L);
        RowTelemetry rejected = RowTelemetry.decode(AswfRowMapper.fields(new long[]{1}, 1,
                null, SensitivityProfile.NANO8, invalid, 1013.25f, 0), true);
        assertTrue(Double.isNaN(rejected.latitude) && Double.isNaN(rejected.longitude));
        assertTrue(Double.isNaN(rejected.provider) && Double.isNaN(rejected.fixMillis));
        assertTrue(Double.isNaN(rejected.dose) && Double.isNaN(rejected.compensated));
        assertEquals(760, rejected.pressure, 0.01);
        assertEquals(0, rejected.temperature, 0);

        for (String provider : new String[]{null, "", "network", "passive"}) {
            Location fix = new Location(provider);
            fix.setLongitude(-75);
            fix.setLatitude(40);
            fix.setTime(provider == null ? 0 : Long.MAX_VALUE);
            fix.setAltitude(Double.POSITIVE_INFINITY);
            fix.setAccuracy(Float.NaN);
            fix.setSpeed(-1);
            RowTelemetry t = RowTelemetry.decode(AswfRowMapper.fields(new long[]{0}, 1, new double[]{0, 1},
                    SensitivityProfile.NANO8, fix, -1, null), true);
            assertEquals(-75, t.longitude, 0);
            assertEquals(40, t.latitude, 0);
            if (provider == null || provider.isEmpty()) assertTrue(Double.isNaN(t.provider));
            else assertEquals("network".equals(provider) ? 2 : 0, t.provider, 0);
            assertTrue(Double.isNaN(t.fixMillis) && Double.isNaN(t.altitude) && Double.isNaN(t.accuracy));
            assertTrue(Double.isNaN(t.speed) && Double.isNaN(t.speedAccuracy));
            assertTrue(Double.isNaN(t.pressure) && Double.isNaN(t.temperature));
            assertEquals(0, t.dose, 0);
            assertEquals(0, t.compensated, 0);
            assertTrue(Double.isNaN(t.doseError) && Double.isNaN(t.compensatedError));
        }
    }

    @Test public void exportProgressAndErrorsUseTheExactRequestedRows() throws Exception {
        File file = new File(app.getCacheDir(), "export-" + System.nanoTime() + ".aswf");
        CancellationToken token = new CancellationToken();
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 3)) {
                for (int i = 0; i < 202; i++) {
                    double[] grid = {0, i == 201 ? 2 : 1};
                    writer.write(aswf8.Spectrum.of((1700000000000L + i * 1000L) * 10000,
                            i == 0 ? 0 : 1000000, 1, i, 255, new long[]{i, 1, 0}, grid, null));
                }
                writer.complete();
            }
            SpectrogramArchive source = new SpectrogramArchive();
            source.append(new SpectrogramArchive.Part(file, 8, token));
            List<String> progress = new ArrayList<>();
            Spectrum saved = SpectrogramRangeExporter.read(app, source.range(1, 200).ranges, "cut", token, progress::add);
            assertArrayEquals(new long[]{20100, 200, 0}, saved.getDataArray());
            assertEquals(200, saved.getSpectrumTime(), 0);
            assertEquals(1700000200000L, saved.getSpectrumDate());
            assertEquals(java.util.Arrays.asList(
                    app.getString(R.string.spectrogram_spectrum_export_progress_seeking_deltas, "cut"),
                    app.getString(R.string.spectrogram_spectrum_export_progress_combining_deltas_percent, "cut", 50),
                    app.getString(R.string.spectrogram_spectrum_export_progress_combining_deltas_percent, "cut", 100)), progress);
            java.io.IOException mixed = assertThrows(java.io.IOException.class, () ->
                    SpectrogramRangeExporter.read(app, source.range(200, 201).ranges, "mixed", token, ignored -> {}));
            assertEquals(app.getString(R.string.spg_incompatible), mixed.getMessage());
            assertTrue(mixed.getCause() instanceof SpectrogramRangeExporter.IncompatibleScale);
            java.io.IOException empty = assertThrows(java.io.IOException.class, () ->
                    SpectrogramRangeExporter.read(app, source.range(0, 0).ranges, "empty", token, ignored -> {}));
            assertEquals(app.getString(R.string.spg_no_time), empty.getMessage());
            assertThrows(java.io.InterruptedIOException.class, () ->
                    SpectrogramRangeExporter.read(app, source.range(1, 200).ranges, "cut", token, message -> {
                        if (message.equals(progress.get(1))) token.cancel();
                    }));
        } finally { assertTrue(file.delete()); }
    }

    @Test public void zeroSpeedAndItsOptionalAccuracyRoundTripWithoutInventingOtherFixFields() throws Exception {
        File file = new File(app.getCacheDir(), "gps-" + java.util.UUID.randomUUID() + ".aswf");
        long[] counts = {5, 6};
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 2)) {
                for (int i = 0; i < 4; i++) {
                    Location fix = new Location("gps");
                    fix.setLatitude(0);
                    fix.setLongitude(-75.5);
                    fix.setTime(1700000000000L + i);
                    if (i != 3) fix.setSpeed(0);
                    if (android.os.Build.VERSION.SDK_INT >= 26 && i != 0)
                        fix.setSpeedAccuracyMetersPerSecond(i == 1 ? Float.NaN : 0.125f);
                    java.util.Map<Integer, byte[]> fields = AswfRowMapper.fields(counts, 1, null,
                            SensitivityProfile.NANO8, fix, 1013.25f, -5);
                    writer.write(aswf8.Spectrum.of((1700000001000L + i * 1000L) * 10000,
                            1000000, 1, i, 0, counts, null, fields));
                }
                writer.complete();
            }
            try (aswf8.AswfReader reader = aswf8.AswfReader.open(file.getPath())) {
                assertEquals(4, reader.rowCount());
                for (int i = 0; i < 4; i++) {
                    aswf8.Spectrum row = reader.readRow(i);
                    RowTelemetry t = RowTelemetry.decode(row.fields, true);
                    assertEquals(1700000000000L + i, t.fixMillis, 0);
                    assertEquals(-75.5, t.longitude, 0);
                    assertEquals(0, t.latitude, 0);
                    assertEquals(-5, t.temperature, 0);
                    assertEquals(760, t.pressure, 0.01);
                    assertTrue(Double.isNaN(t.altitude) && Double.isNaN(t.accuracy));
                    if (i == 3) assertTrue(Double.isNaN(t.speed));
                    else assertEquals(0, t.speed, 0);
                    if (android.os.Build.VERSION.SDK_INT >= 26 && i == 2) assertEquals(.125, t.speedAccuracy, 0);
                    else assertTrue(Double.isNaN(t.speedAccuracy));
                    assertArrayEquals(counts, row.counts);
                }
            }
        } finally { if (file.exists()) assertTrue(file.delete()); }
    }

    @Test public void unavailableBarometerAndOverflowingRatesDoNotCreateSpuriousTelemetry() {
        RecordingPressure pressure = new RecordingPressure(new android.content.ContextWrapper(app) {
            @Override public Object getSystemService(String name) {
                return Context.SENSOR_SERVICE.equals(name) ? null : super.getSystemService(name);
            }
        });
        pressure.start();
        assertTrue(Float.isNaN(pressure.current()));
        pressure.stop();
        pressure.stop();
        pressure.start();
        assertTrue(Float.isNaN(pressure.current()));
        pressure.stop();
        java.util.Map<Integer, byte[]> fields = AswfRowMapper.fields(new long[]{1, 2}, Double.MIN_VALUE,
                new double[]{0, 1}, SensitivityProfile.NANO8, null, pressure.current(), 23);
        assertEquals(Collections.singleton(3), fields.keySet());
        assertEquals(23, RowTelemetry.decode(fields, true).temperature, 0);
    }

    @Test public void locationAndPressureUseIndependentFixTime() {
        Location fix = new Location("gps");
        fix.setLatitude(0);
        fix.setLongitude(30);
        fix.setAltitude(-10);
        fix.setSpeed(0);
        fix.setAccuracy(3);
        fix.setTime(1700000000000L);
        RowTelemetry t = RowTelemetry.decode(AswfRowMapper.fields(new long[]{1,2}, 1,
                new double[]{0,1}, SensitivityProfile.NANO8, fix, 1013.25f, -8), true);
        assertEquals(-8, t.temperature, 0);
        assertEquals(760, t.pressure, 0.01);
        assertEquals(1, t.provider, 0);
        assertEquals(0, t.latitude, 0);
        assertEquals(-10, t.altitude, 0);
        assertEquals(fix.getTime(), t.fixMillis, 0);
    }

    @Test public void disappearedLocalSeriesAndWrongFormatCannotReplaceOpenRows() throws Exception {
        File txt = File.createTempFile("wrong-local", ".txt", app.getCacheDir());
        try (FileOutputStream stream = new FileOutputStream(txt)) {
            stream.write(("FORMAT: 3\ncomment\n0\n0\n0\n0\nname\ndevice\n1\n5\n1\n0\n3\n0\n0\n0\n0\n0\n"
                    + "1000\n0\n30\n1\n1\t2\t0\t0\t5\n").getBytes(StandardCharsets.UTF_8));
        }
        File originalFile = new File(app.getCacheDir(), "local-" + System.nanoTime() + ".aswf");
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(originalFile.getPath(), 2)) {
            writer.write(new long[]{11, 5}, 2000000);
            writer.complete();
        }
        data.clear();
        try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            CountDownLatch opened = new CountDownLatch(1);
            screen.onActivity(a -> new SpectrogramLoader(a).openLocal(Collections.singletonList(originalFile), () -> {
                a.publishPage(0, 0);
                opened.countDown();
            }, () -> {}));
            assertTrue(opened.await(15, TimeUnit.SECONDS));
            String original = data.getRecordingId();
            SpectrogramArchive archive = data.archive();
            assertEquals(originalFile, archive.tail().file);
            screen.onActivity(a -> a.applyRegion(false, 0, 0));
            for (int attempt = 0; attempt < 3; attempt++) {
                List<File> files = attempt == 0 ? Collections.singletonList(txt) : Collections.emptyList();
                boolean local = attempt != 2;
                AtomicInteger accepted = new AtomicInteger(), completed = new AtomicInteger();
                CountDownLatch finished = new CountDownLatch(1);
                screen.onActivity(a -> {
                    SpectrogramLoader loader = new SpectrogramLoader(a);
                    Runnable done = () -> {
                        completed.incrementAndGet();
                        finished.countDown();
                    };
                    if (local) loader.openLocal(files, accepted::incrementAndGet, done);
                    else loader.open(Collections.emptyList(), accepted::incrementAndGet, done);
                });
                assertTrue(finished.await(15, TimeUnit.SECONDS));
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                assertEquals(1, completed.get());
                assertEquals(files.toString(), 0, accepted.get());
                assertEquals(original, data.getRecordingId());
                assertEquals(1, data.rowCount());
                assertArrayEquals(new double[]{5.5, 2.5}, data.takeSnapshot().averageSpectrum(0, 0, 0, 0), 0);
                assertTrue(txt.isFile());
                if (attempt == 1) screen.recreate();
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertSame(archive, plot.getSnapshot().source);
                    assertEquals(0, plot.sliceFirst());
                    assertEquals(0, plot.sliceLast());
                    assertTrue(a.findViewById(R.id.buttonExportSpectrum).isEnabled());
                });
            }
        } finally {
            data.clear();
            assertTrue(originalFile.delete());
            assertTrue(txt.delete());
        }
    }

    @Test public void directImportOfPreviouslySelectedHeaderOnlyTextKeepsRoundedBaselineAndZeroRows() throws Exception {
        // A TXT file can lose its rows between selection and opening. It still has a valid baseline.
        android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String key = Constants.CONFIG.CONF_DIRECTORY_SELECTED;
        String oldDirectory = prefs.getString(key, null);
        File txt = File.createTempFile("baseline", ".txt", app.getCacheDir());
        try (FileOutputStream stream = new FileOutputStream(txt)) {
            stream.write(("FORMAT: 3\ncomment\n0\n0\n0\n0\nname\ndevice\n1\n5\n1\n0\n3\n0.1\n0\n0\n0\n0\n")
                    .getBytes(StandardCharsets.UTF_8));
        }
        data.clear();
        try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            assertTrue(prefs.edit().remove(key).commit());
            CountDownLatch loaded = new CountDownLatch(1);
            screen.onActivity(a -> new SpectrogramLoader(a).open(Collections.singletonList(Uri.fromFile(txt)),
                    loaded::countDown, () -> {}));
            assertTrue(loaded.await(15, TimeUnit.SECONDS));
            SpectrogramArchive.Part part = data.archive().tail();
            created.add(part.file);
            assertTrue(part.bounds.rounded);
            assertEquals(0, data.rowCount());
            assertEquals(0, part.count);
            assertTrue(part.complete);
            assertTrue(txt.isFile());
            try (aswf8.AswfReader reader = aswf8.AswfReader.open(part.file.getPath())) {
                assertArrayEquals(new double[]{.1, 0, 0, 0, 0}, reader.baseline(), 0);
                assertEquals(3, reader.metadata().getJSONArray("calibration").getDouble(1), 0);
            }
        } finally {
            data.clear();
            try {
                releaseTestRecordings();
                created.clear();
            } finally {
                assertTrue(prefs.edit().putString(key, oldDirectory).commit());
                assertTrue(txt.delete());
            }
        }
    }

    @Test public void txtOpensAsV8AndWindowSurvivesRecreation() throws Exception {
        File txt = File.createTempFile("legacy", ".data", app.getCacheDir());
        StringBuilder text = new StringBuilder("FORMAT: 3\ncomment\n0\n0\n0\n0\nname\ndevice\n1\n5\n1\n0\n3\n0\n0\n0\n0\n0\n");
        for (int i = 0; i < 3; i++)
            text.append(1000 * (i+1)).append("\n0\n30\n1\n1\t2\t0\t0\t5\n");
        try (FileOutputStream stream = new FileOutputStream(txt)) {
            stream.write(text.toString().getBytes(StandardCharsets.UTF_8));
        }
        int oldCharts = SpectrogramUIViewState.instance.chartMask;
        data.clear();
        try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            CountDownLatch loaded = new CountDownLatch(1);
            screen.onActivity(a -> new SpectrogramLoader(a).open(Collections.singletonList(Uri.fromFile(txt)),
                    loaded::countDown, () -> {}));
            assertTrue(loaded.await(15, TimeUnit.SECONDS));
            File converted = data.archive().snapshot().get(0).file;
            assertTrue(converted.getName().startsWith(txt.getName().split("[.]")[0]));
            created.add(converted);
            assertEquals(3, data.rowCount());
            assertTrue(txt.exists());
            assertEquals(8, SpectrogramReader.version(new File(data.getSpectrogramFileName().getPath())));
            screen.recreate();
            screen.onActivity(a -> {
                SpectrogramUIViewState.instance.sbin = 2;
                AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                plot.rates().charts.select(SpectrogramChartsView.RATES);
                AtomSpectraSpectrogramData.notifyUpdated(a);
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            screen.recreate();
            assertEquals(SpectrogramChartsView.RATES, SpectrogramUIViewState.instance.chartMask);
            assertEquals(3, data.rowCount());
        } finally {
            SpectrogramUIViewState.instance.chartMask = oldCharts;
            PrefHelper.getASSharedPreferences(app).edit().putInt(SpectrogramUIViewState.CHARTS, oldCharts).apply();
            txt.delete();
        }
    }

    @Test public void mixedSelectionUsesContentsAndPreservesBothSources() throws Exception {
        File txt = File.createTempFile("legacy", ".aswf", app.getCacheDir());
        File binary = File.createTempFile("binary", ".txt", app.getCacheDir());
        assertTrue(binary.delete());
        try (FileOutputStream stream = new FileOutputStream(txt)) {
            stream.write(("FORMAT: 3\ncomment\n0\n0\n0\n0\nname\ndevice\n1\n5\n1\n0\n3\n0\n0\n0\n0\n0\n"
                    + "1000\n0\n30\n1\n1\t2\t0\t0\t5\n").getBytes(StandardCharsets.UTF_8));
        }
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(binary.getPath(), 5)) {
            writer.write(aswf8.Spectrum.of(30000000L, 1000000, 1, 0, 0,
                    new long[]{4, 3, 0, 0, 1}, null, Collections.emptyMap()));
            writer.complete();
        }
        data.clear();
        try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            CountDownLatch loaded = new CountDownLatch(1);
            screen.onActivity(a -> new SpectrogramLoader(a).open(java.util.Arrays.asList(
                    Uri.fromFile(binary), Uri.fromFile(txt)), loaded::countDown, () -> {}));
            assertTrue(loaded.await(15, TimeUnit.SECONDS));
            File converted = data.archive().snapshot().get(0).file;
            assertTrue(converted.getName().startsWith(txt.getName().split("[.]")[0]));
            created.add(converted);
            assertEquals(2, data.rowCount());
            assertEquals(1, SpectrogramCatalog.files(app, data.getRecordingId()).size());
            assertEquals(binary, data.archive().snapshot().get(1).file);
        } finally { data.clear(); }
        assertEquals(0, SpectrogramReader.version(txt));
        assertEquals(8, SpectrogramReader.version(binary));
        assertTrue(txt.delete());
        assertTrue(binary.delete());
    }

    private static java.util.Set<String> snapshotNames(File directory) {
        java.util.Set<String> names = new java.util.TreeSet<>();
        File[] files = directory.listFiles();
        if (files != null) for (File file : files) names.add(file.getName());
        return names;
    }

    @Test public void failedLegacyConversionLeavesArchiveAndStagingUntouched() throws Exception {
        File accepted = File.createTempFile("acceptedImport", ".txt", app.getCacheDir());
        File rejected = File.createTempFile("rejectedImport", ".txt", app.getCacheDir());
        File spectrograms = new File(app.getFilesDir(), "spectrograms");
        String header = "FORMAT: 3\ncomment\n0\n0\n0\n0\nname\ndevice\n1\n5\n1\n0\n3\n0\n0\n0\n0\n0\n";
        String valid = header + "1000\n0\n30\n1\n1\t2\t0\t0\t5\n";
        String malformed = header + "1000\n0\n30\n1\n1\t2\t0\t0\t5\n"
                + "2000\n0\n30\n1\n1\t2\t0\n";
        data.clear();
        String previous = data.getRecordingId();
        java.util.Set<String> before = snapshotNames(spectrograms);
        java.util.Set<String> beforeOrigins = new java.util.TreeSet<>(
                app.getSharedPreferences("aswf-native", Context.MODE_PRIVATE).getAll().keySet());
        try {
            try (FileOutputStream stream = new FileOutputStream(accepted)) {
                stream.write(valid.getBytes(StandardCharsets.UTF_8));
            }
            try (FileOutputStream stream = new FileOutputStream(rejected)) {
                stream.write(malformed.getBytes(StandardCharsets.UTF_8));
            }
            assertEquals(0, SpectrogramReader.version(accepted));
            assertEquals(0, SpectrogramReader.version(rejected));
            CountDownLatch done = new CountDownLatch(1);
            java.util.concurrent.atomic.AtomicInteger successes = new java.util.concurrent.atomic.AtomicInteger();
            java.util.concurrent.atomic.AtomicInteger completions = new java.util.concurrent.atomic.AtomicInteger();
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> new SpectrogramLoader(a).open(java.util.Arrays.asList(
                        Uri.fromFile(accepted), Uri.fromFile(rejected)),
                        () -> {
                            successes.incrementAndGet();
                            if (data.archive() != null)
                                for (SpectrogramArchive.Part part : data.archive().snapshot()) created.add(part.file);
                        }, () -> { completions.incrementAndGet(); done.countDown(); }));
                assertTrue(done.await(15, TimeUnit.SECONDS));
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                assertEquals("Malformed second document must fail the import even after the first converted", 0, successes.get());
                assertEquals("The import must finish exactly once", 1, completions.get());
                assertEquals(previous, data.getRecordingId());
                assertNull(data.archive());
                assertEquals(0, data.rowCount());
                assertNull(data.getSpectrogramFileName());
                assertEquals(before, snapshotNames(spectrograms));
                assertEquals(beforeOrigins, new java.util.TreeSet<String>(
                        app.getSharedPreferences("aswf-native", Context.MODE_PRIVATE).getAll().keySet()));
                assertEquals(0, SpectrogramReader.version(accepted));
                assertEquals(0, SpectrogramReader.version(rejected));
                assertArrayEquals(valid.getBytes(StandardCharsets.UTF_8), java.nio.file.Files.readAllBytes(accepted.toPath()));
                assertArrayEquals(malformed.getBytes(StandardCharsets.UTF_8), java.nio.file.Files.readAllBytes(rejected.toPath()));
            }
        } finally {
            data.clear();
            boolean cleaned = accepted.delete();
            cleaned &= rejected.delete();
            assertTrue(cleaned);
        }
    }

    @Test public void cancelledLegacyImportNeverPublishesItsStagedConversion() throws Exception {
        unfinishedLegacyImport(false, false);
    }

    @Test public void cancelAfterConversionBeforeUiDeliveryDiscardsPrivateCopy() throws Exception {
        unfinishedLegacyImport(true, false);
    }

    @Test public void zeroWindowBudgetAfterConversionReleasesPrivateCopyWithoutReplacingModel() throws Exception {
        unfinishedLegacyImport(true, true);
    }

    private void unfinishedLegacyImport(boolean waitForConversion, boolean noMemory) throws Exception {
        File txt = File.createTempFile("cancelledImport", ".txt", app.getCacheDir());
        File spectrograms = new File(app.getFilesDir(), "spectrograms");
        String content = "FORMAT: 3\ncomment\n0\n0\n0\n0\nname\ndevice\n1\n5\n1\n0\n3\n0\n0\n0\n0\n0\n"
                + "1000\n0\n30\n1\n1\t2\t0\t0\t5\n";
        data.clear();
        String previous = data.getRecordingId();
        java.util.Set<String> before = snapshotNames(spectrograms);
        java.util.Set<String> beforeOrigins = new java.util.TreeSet<>(
                app.getSharedPreferences("aswf-native", Context.MODE_PRIVATE).getAll().keySet());
        try {
            try (FileOutputStream stream = new FileOutputStream(txt)) {
                stream.write(content.getBytes(StandardCharsets.UTF_8));
            }
            assertEquals(0, SpectrogramReader.version(txt));
            CountDownLatch done = new CountDownLatch(1);
            java.util.concurrent.atomic.AtomicInteger successes = new java.util.concurrent.atomic.AtomicInteger();
            java.util.concurrent.atomic.AtomicInteger completions = new java.util.concurrent.atomic.AtomicInteger();
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> {
                    SpectrogramLoader loader = noMemory ? new SpectrogramLoader(a, () -> 0) : new SpectrogramLoader(a);
                    loader.open(Collections.singletonList(Uri.fromFile(txt)), () -> {
                        successes.incrementAndGet();
                        if (data.archive() != null)
                            for (SpectrogramArchive.Part part : data.archive().snapshot()) created.add(part.file);
                    }, () -> { completions.incrementAndGet(); done.countDown(); });
                    try {
                        if (waitForConversion) {
                            // Keep the UI queue closed until the worker has posted the converted page.
                            for (Thread worker : Thread.getAllStackTraces().keySet()) {
                                if (!"ASWF-load".equals(worker.getName())) continue;
                                worker.join(2000);
                                assertFalse("Conversion worker did not finish", worker.isAlive());
                            }
                            java.util.Set<String> added = snapshotNames(spectrograms);
                            added.removeAll(before);
                            assertEquals(1, added.size());
                            File staged = new File(spectrograms, added.iterator().next());
                            assertTrue(staged.getName().endsWith(".aswf"));
                            assertEquals(8, SpectrogramReader.version(staged));
                            assertEquals(1, done.getCount());
                            assertNull(data.archive());
                        }
                    } catch (Exception e) {
                        throw new AssertionError(e);
                    } finally {
                        if (!noMemory) loader.cancel();
                    }
                });
                assertTrue(done.await(15, TimeUnit.SECONDS));
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                assertEquals("Unfinished import must not report success", 0, successes.get());
                assertEquals("Failed or cancelled import must finish exactly once", 1, completions.get());
                assertEquals(previous, data.getRecordingId());
                assertNull(data.archive());
                assertEquals(0, data.rowCount());
                assertNull(data.getSpectrogramFileName());
                assertEquals(before, snapshotNames(spectrograms));
                assertEquals(beforeOrigins, new java.util.TreeSet<String>(
                        app.getSharedPreferences("aswf-native", Context.MODE_PRIVATE).getAll().keySet()));
                assertEquals(0, SpectrogramReader.version(txt));
                assertArrayEquals(content.getBytes(StandardCharsets.UTF_8), java.nio.file.Files.readAllBytes(txt.toPath()));
            }
        } finally {
            data.clear();
            boolean cleaned = txt.delete();
            assertTrue(cleaned);
        }
    }

    @Test public void oversizedDeltaClosesPreviousRowsAndStopsGeneration() throws Exception {
        data.clear();
        AtomicReference<Exception> error = new AtomicReference<>();
        CountDownLatch rejected = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(1);
        SpectrogramRecorder recorder = new SpectrogramRecorder(app, new SpectrogramRecorder.Listener() {
            public void opened() { trackRecording(); }
            public void updated() {}
            public void closed() {}
            public void failed(Exception e) { error.set(e); rejected.countDown(); }
        });
        try {
            for (int i = 0; i < 3; i++) {
                long[] counts = new long[1024];
                counts[2] = new long[]{100, 130, 130 + 0x100000000L}[i];
                Spectrum frame = new Spectrum(1024).setSpectrum(counts).setSpectrumTime(5 * i)
                        .setSpectrumDate(1700000000000L + 5000 * i).setDeviceInfo("Test");
                recorder.frame(frame, "test-3", 5, false, null, Float.NaN, null, SensitivityProfile.NANO8);
            }
            assertTrue(rejected.await(10, TimeUnit.SECONDS));
            assertFalse(recorder.acceptingFrames());
        } finally {
            recorder.shutdown(done::countDown);
        }
        assertTrue(done.await(10, TimeUnit.SECONDS));
        assertTrue(error.get().getMessage().contains("u32"));
        File file = new File(data.getSpectrogramFileName().getPath());
        assertTrue(app.getSharedPreferences("pending-aswf", Context.MODE_PRIVATE).contains(file.getName()));
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(file.getPath())) {
            assertTrue(reader.isComplete());
            assertEquals(1, reader.rowCount());
            assertEquals(30, reader.readRow(0).counts[2]);
            assertTrue(reader.readRow(0).fields.containsKey(5));
        }
    }

    @Test public void multilineDeviceInSelectionRoundTripsThroughNativeSpectrum() throws Exception {
        File txt = File.createTempFile("signal", ".txt", app.getCacheDir());
        try {
            long[] counts = new long[1024];
            counts[1023] = 9000000000L;
            Spectrum signal = new Spectrum(1024).setSpectrum(counts).setSpectrumTime(.5)
                    .setSpectrumDate(1700000000000L).setDeviceInfo("meter\r\n123").updateComments();
            new SpectrumFileAS().forSpectrogram().addSpectrum(signal).saveSpectrumAndCloseStream(
                    new java.io.OutputStreamWriter(new FileOutputStream(txt), StandardCharsets.UTF_8), app);
            SpectrumFileAS read = new SpectrumFileAS();
            read.loadSpectrum(Uri.fromFile(txt), app);
            Spectrum output = read.getSpectrum(0);
            assertArrayEquals(counts, output.getDataArray());
            assertEquals(.5, output.getSpectrumTime(), 0);
            assertArrayEquals(signal.getSpectrumCalibration().getCoeffArray(),
                    output.getSpectrumCalibration().getCoeffArray(), 0);
        } finally { txt.delete(); }
    }

    @Test public void invalidFrameStillFlushesLastAcceptedInterval() throws Exception {
        verifyTail(new double[]{0, 3, Double.POSITIVE_INFINITY}, new long[]{100,130,140}, true);
    }

    @Test public void additionalCountsAtSameDeviceTimeSurviveStop() throws Exception {
        verifyTail(new double[]{0, 5, 5}, new long[]{100,130,135}, false);
    }

    private void verifyTail(double[] times, long[] pulses, boolean reject) throws Exception {
        data.clear();
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<Exception> error = new AtomicReference<>();
        SpectrogramRecorder recorder = new SpectrogramRecorder(app, new SpectrogramRecorder.Listener() {
            public void opened() { trackRecording(); }
            public void updated() {}
            public void closed() {}
            public void failed(Exception e) { error.set(e); }
        });
        try {
            for (int i = 0; i < times.length; i++) {
                long[] counts = new long[1024];
                counts[12] = pulses[i];
                Spectrum frame = new Spectrum(1024).setSpectrum(counts).setSpectrumTime(times[i])
                        .setSpectrumDate(1700000000000L + i * 5000).setDeviceInfo("Test");
                recorder.frame(frame, "end", 5, false, null, Float.NaN, 20 + i, SensitivityProfile.NANO8);
            }
            recorder.boundary(false);
        } finally {
            recorder.shutdown(done::countDown);
        }
        assertTrue(done.await(15, TimeUnit.SECONDS));
        assertEquals(reject, error.get() != null);
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(data.getSpectrogramFileName().getPath())) {
            assertTrue(reader.isComplete());
            assertEquals(reject ? 1 : 2, reader.rowCount());
            assertEquals(30, reader.readRow(0).counts[12]);
            assertEquals(reject ? 3000000 : 5000000, reader.readRow(0).durationUs);
            assertEquals(21, RowTelemetry.decode(reader.readRow(0).fields, true).temperature, 0);
            if (!reject) {
                assertEquals(5, reader.readRow(1).counts[12]);
                assertEquals(0, reader.readRow(1).durationUs);
                assertFalse(reader.readRow(1).fields.containsKey(12));
                assertEquals(22, RowTelemetry.decode(reader.readRow(1).fields, true).temperature, 0);
            }
        }
        assertEquals(30, SpectrogramRangeExporter.read(app, data.takeSnapshot().resolveExportRanges(0,0,0,1),
                "sum", new CancellationToken(), ignored -> {}).getTotalCounts());
    }

    private static final long DETECTOR_TIME = 1700000000000L;

    private static void awaitDetector(CountDownLatch latch, String what) throws InterruptedException {
        assertTrue(what, latch.await(15, TimeUnit.SECONDS));
    }

    private static Spectrum detectorFrame(long first, long second, double seconds, long wallTime) {
        return new Spectrum(4).setSpectrum(new long[]{first, second, 0, 0})
                .setSpectrumTime(seconds).setSpectrumDate(wallTime).setDeviceInfo("Test");
    }

    @Test public void detectorSwitchStartsNewSourceAndPreservesOlderSnapshot() throws Exception {
        data.clear();
        AtomicReference<Exception> error = new AtomicReference<>();
        CountDownLatch openedA = new CountDownLatch(1), updatedA = new CountDownLatch(1);
        CountDownLatch openedB = new CountDownLatch(1), updatedB = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(1);
        AtomicInteger updates = new AtomicInteger();
        List<File> files = new ArrayList<>();
        SpectrogramRecorder recorder = new SpectrogramRecorder(app, new SpectrogramRecorder.Listener() {
            public void opened() {
                trackRecording();
                files.add(data.archive().tail().file);
                if (files.size() == 1) openedA.countDown(); else openedB.countDown();
            }
            public void updated() {
                int n = updates.incrementAndGet();
                if (n == 1) updatedA.countDown();
                if (n == 2) updatedB.countDown();
            }
            public void closed() {}
            public void failed(Exception e) { error.set(e); }
        });
        AtomSpectraSpectrogramData.Snapshot old;
        try {
            recorder.frame(detectorFrame(10, 20, 10, DETECTOR_TIME), "detector-A", 2, false,
                    null, Float.NaN, null, SensitivityProfile.NANO8);
            awaitDetector(openedA, "First detector did not open");
            recorder.frame(detectorFrame(13, 25, 12, DETECTOR_TIME + 2000), "detector-A", 2, false,
                    null, Float.NaN, null, SensitivityProfile.NANO8);
            awaitDetector(updatedA, "First detector row was not written");

            String firstId = data.getRecordingId();
            SpectrogramArchive firstArchive = data.archive();
            File firstFile = firstArchive.tail().file;
            old = data.takeSnapshot();
            assertEquals(1, old.rowCount());
            assertEquals("detector-A", old.getSegments().get(0).detector);
            assertSame(firstArchive, old.source);

            // B rises in both counters and clock, so only the source identity forbids joining A.
            recorder.frame(detectorFrame(100, 200, 20, DETECTOR_TIME + 10000), "detector-B", 2, false,
                    null, Float.NaN, null, SensitivityProfile.NANO8);
            awaitDetector(openedB, "Second detector did not open");
            recorder.frame(detectorFrame(104, 211, 22, DETECTOR_TIME + 12000), "detector-B", 2, false,
                    null, Float.NaN, null, SensitivityProfile.NANO8);
            awaitDetector(updatedB, "Second detector row was not written");

            String secondId = data.getRecordingId();
            SpectrogramArchive secondArchive = data.archive();
            File secondFile = secondArchive.tail().file;
            assertNotEquals(firstId, secondId);
            assertNotSame(firstArchive, secondArchive);
            assertNotEquals(firstFile, secondFile);
            assertEquals(2, files.size());
            assertEquals(firstFile, files.get(0));
            assertEquals(secondFile, files.get(1));

            assertEquals(1, old.rowCount());
            assertEquals("detector-A", old.getSegments().get(0).detector);
            assertEquals(DETECTOR_TIME + 2000, old.getSegments().get(0).getEndTime());
            AtomSpectraSpectrogramData.Snapshot fresh = data.takeSnapshot();
            assertEquals(1, fresh.rowCount());
            assertEquals("detector-B", fresh.getSegments().get(0).detector);
            assertEquals(DETECTOR_TIME + 12000, fresh.getSegments().get(0).getEndTime());
            assertEquals(1, secondArchive.total);
        } finally {
            recorder.shutdown(done::countDown);
            awaitDetector(done, "Recorder did not stop");
        }
        if (error.get() != null) throw error.get();

        File firstFile = files.get(0), secondFile = files.get(1);
        assertNotEquals(firstFile, secondFile);
        assertTrue(SpectrogramRecovery.sameDevice(firstFile, "detector-A"));
        assertFalse(SpectrogramRecovery.sameDevice(firstFile, "detector-B"));
        assertTrue(SpectrogramRecovery.sameDevice(secondFile, "detector-B"));
        assertFalse(SpectrogramRecovery.sameDevice(secondFile, "detector-A"));
        try (aswf8.AswfReader a = aswf8.AswfReader.open(firstFile.getPath());
             aswf8.AswfReader b = aswf8.AswfReader.open(secondFile.getPath())) {
            assertTrue(a.isComplete());
            assertEquals(1, a.rowCount());
            assertEquals("detector-A", a.metadata().getJSONObject("original").getString("device_id"));
            assertEquals(10, a.baseline()[0], 0);
            assertArrayEquals(new long[]{3, 5, 0, 0}, a.readRow(0).counts);
            assertEquals(2000000, a.readRow(0).durationUs);
            assertTrue(b.isComplete());
            assertEquals(1, b.rowCount());
            assertEquals("detector-B", b.metadata().getJSONObject("original").getString("device_id"));
            assertEquals(100, b.baseline()[0], 0);
            assertArrayEquals(new long[]{4, 11, 0, 0}, b.readRow(0).counts);
            assertEquals(2000000, b.readRow(0).durationUs);
        }
        assertPublication(firstFile, 1);
        assertPublication(secondFile, 1);

        AtomSpectraSpectrogramData.Snapshot fresh = data.takeSnapshot();
        CancellationToken token = new CancellationToken();
        Spectrum oldSum = SpectrogramRangeExporter.read(app, old.resolveExportRanges(0, 0, 0, 0),
                "old", token, ignored -> {});
        assertEquals(8, oldSum.getTotalCounts());
        assertEquals(2, oldSum.getSpectrumTime(), 0);
        assertEquals(DETECTOR_TIME + 2000, oldSum.getSpectrumDate());
        Spectrum newSum = SpectrogramRangeExporter.read(app, fresh.resolveExportRanges(0, 0, 0, 0),
                "new", token, ignored -> {});
        assertEquals(15, newSum.getTotalCounts());
        assertEquals(2, newSum.getSpectrumTime(), 0);
        assertEquals(DETECTOR_TIME + 12000, newSum.getSpectrumDate());
    }

    @Test public void pausedTailFromFirstDetectorIsNotRejoinedAfterSwitch() throws Exception {
        data.clear();
        AtomicReference<Exception> error = new AtomicReference<>();
        CountDownLatch openedA = new CountDownLatch(1), updatedA = new CountDownLatch(1);
        CountDownLatch paused = new CountDownLatch(1), openedB = new CountDownLatch(1), updatedB = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(1);
        AtomicInteger opens = new AtomicInteger(), updates = new AtomicInteger();
        List<File> files = new ArrayList<>();
        SpectrogramRecorder recorder = new SpectrogramRecorder(app, new SpectrogramRecorder.Listener() {
            public void opened() {
                trackRecording();
                files.add(data.archive().tail().file);
                if (opens.incrementAndGet() == 1) openedA.countDown(); else openedB.countDown();
            }
            public void updated() {
                if (updates.incrementAndGet() == 1) updatedA.countDown(); else updatedB.countDown();
            }
            public void closed() { paused.countDown(); }
            public void failed(Exception e) { error.set(e); }
        });
        AtomSpectraSpectrogramData.Snapshot beforePause;
        String firstId;
        try {
            recorder.frame(detectorFrame(10, 20, 10, DETECTOR_TIME), "detector-A", 2, false,
                    null, Float.NaN, null, SensitivityProfile.NANO8);
            awaitDetector(openedA, "First detector did not open");
            recorder.frame(detectorFrame(13, 25, 12, DETECTOR_TIME + 2000), "detector-A", 2, false,
                    null, Float.NaN, null, SensitivityProfile.NANO8);
            awaitDetector(updatedA, "First detector row was not written");
            firstId = data.getRecordingId();
            beforePause = data.takeSnapshot();
            recorder.boundary(false, true);
            awaitDetector(paused, "Paused tail was not closed");

            recorder.frame(detectorFrame(100, 200, 20, DETECTOR_TIME + 10000), "detector-B", 2, false,
                    null, Float.NaN, null, SensitivityProfile.NANO8);
            awaitDetector(openedB, "Second detector did not open");
            recorder.frame(detectorFrame(104, 211, 22, DETECTOR_TIME + 12000), "detector-B", 2, false,
                    null, Float.NaN, null, SensitivityProfile.NANO8);
            awaitDetector(updatedB, "Second detector row was not written");

            assertNotEquals(firstId, data.getRecordingId());
            assertEquals(1, data.archive().snapshot().size());
            assertEquals(1, data.archive().total);
            assertEquals(data.getSpectrogramFileName().getPath(), data.archive().tail().file.getPath());
            assertEquals(1, data.rowCount());
            assertEquals("detector-B", data.archive().tail().detector);
            AtomSpectraSpectrogramData.Snapshot live = data.takeSnapshot();
            assertEquals(1, live.getSegments().size());
            assertEquals("detector-B", live.getSegments().get(0).detector);
            assertEquals(DETECTOR_TIME + 12000, live.getSegments().get(0).getEndTime());
        } finally {
            recorder.shutdown(done::countDown);
            awaitDetector(done, "Recorder did not stop");
        }
        if (error.get() != null) throw error.get();

        assertEquals(2, files.size());
        File firstFile = files.get(0), secondFile = files.get(1);
        assertNotEquals(firstFile, secondFile);
        assertEquals(1, beforePause.rowCount());
        assertEquals("detector-A", beforePause.getSegments().get(0).detector);
        assertEquals(DETECTOR_TIME + 2000, beforePause.getSegments().get(0).getEndTime());
        try (aswf8.AswfReader a = aswf8.AswfReader.open(firstFile.getPath());
             aswf8.AswfReader b = aswf8.AswfReader.open(secondFile.getPath())) {
            assertTrue(a.isComplete());
            assertEquals(1, a.rowCount());
            assertEquals("detector-A", a.metadata().getJSONObject("original").getString("device_id"));
            assertArrayEquals(new long[]{3, 5, 0, 0}, a.readRow(0).counts);
            assertTrue(b.isComplete());
            assertEquals(1, b.rowCount());
            assertEquals("detector-B", b.metadata().getJSONObject("original").getString("device_id"));
            assertEquals(100, b.baseline()[0], 0);
            assertArrayEquals(new long[]{4, 11, 0, 0}, b.readRow(0).counts);
            assertEquals(2000000, b.readRow(0).durationUs);
        }
        assertPublication(firstFile, 1);
        assertPublication(secondFile, 1);
        Spectrum liveSum = SpectrogramRangeExporter.read(app, data.takeSnapshot().resolveExportRanges(0, 0, 0, 0),
                "paused", new CancellationToken(), ignored -> {});
        assertEquals(15, liveSum.getTotalCounts());
        assertEquals(2, liveSum.getSpectrumTime(), 0);
        assertEquals(DETECTOR_TIME + 12000, liveSum.getSpectrumDate());
    }

    @Test public void pendingLoadCannotCommitOverLiveDetectorSwitch() throws Exception {
        data.clear();
        File oldLoad = new File(app.getCacheDir(), "detector-old-load-" + System.nanoTime() + ".aswf");
        aswf8.AswfWriter.write(oldLoad.getPath(), 4,
                Collections.singletonList(aswf8.Spectrum.of(new long[]{77, 88, 0, 0}, 1000000L, 0)));
        AtomicReference<Exception> error = new AtomicReference<>();
        CountDownLatch openedA = new CountDownLatch(1), updatedA = new CountDownLatch(1);
        CountDownLatch openedB = new CountDownLatch(1), updatedB = new CountDownLatch(1);
        CountDownLatch loaded = new CountDownLatch(1), recorderDone = new CountDownLatch(1);
        AtomicInteger opens = new AtomicInteger(), updates = new AtomicInteger(), successes = new AtomicInteger(), completions = new AtomicInteger();
        List<File> files = new ArrayList<>();
        SpectrogramRecorder recorder = new SpectrogramRecorder(app, new SpectrogramRecorder.Listener() {
            public void opened() {
                trackRecording();
                files.add(data.archive().tail().file);
                if (opens.incrementAndGet() == 1) openedA.countDown(); else openedB.countDown();
            }
            public void updated() {
                if (updates.incrementAndGet() == 1) updatedA.countDown(); else updatedB.countDown();
            }
            public void closed() {}
            public void failed(Exception e) { error.set(e); }
        });
        try {
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                recorder.frame(detectorFrame(10, 20, 10, DETECTOR_TIME), "detector-A", 2, false,
                        null, Float.NaN, null, SensitivityProfile.NANO8);
                awaitDetector(openedA, "First detector did not open");
                recorder.frame(detectorFrame(13, 25, 12, DETECTOR_TIME + 2000), "detector-A", 2, false,
                        null, Float.NaN, null, SensitivityProfile.NANO8);
                awaitDetector(updatedA, "First detector row was not written");

                // The loader snapshots the recording identity when it is created, while A is live.
                SpectrogramLoader[] pending = new SpectrogramLoader[1];
                screen.onActivity(a -> pending[0] = new SpectrogramLoader(a));
                assertNotNull(pending[0]);
                String beforeLoad = data.getRecordingId();

                recorder.frame(detectorFrame(100, 200, 20, DETECTOR_TIME + 10000), "detector-B", 2, false,
                        null, Float.NaN, null, SensitivityProfile.NANO8);
                awaitDetector(openedB, "Second detector did not open");
                recorder.frame(detectorFrame(104, 211, 22, DETECTOR_TIME + 12000), "detector-B", 2, false,
                        null, Float.NaN, null, SensitivityProfile.NANO8);
                awaitDetector(updatedB, "Second detector row was not written");
                assertNotEquals(beforeLoad, data.getRecordingId());

                SpectrogramArchive liveArchive = data.archive();
                // The already-created load starts after the switch and must not commit its stale identity.
                screen.onActivity(a -> pending[0].open(Collections.singletonList(Uri.fromFile(oldLoad)), () -> {
                    successes.incrementAndGet();
                    loaded.countDown();
                }, () -> { completions.incrementAndGet(); loaded.countDown(); }));
                awaitDetector(loaded, "Load did not finish");
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                assertEquals(0, successes.get());
                assertEquals(1, completions.get());
                assertNull(error.get());
                assertEquals(2, files.size());
                assertSame(liveArchive, data.archive());
                assertEquals(files.get(1), liveArchive.tail().file);
                assertEquals("detector-B", liveArchive.tail().detector);
                assertEquals(1, liveArchive.total);
                assertEquals(1, data.rowCount());
                assertEquals(files.get(1), new File(data.getSpectrogramFileName().getPath()));
                AtomSpectraSpectrogramData.Snapshot live = data.takeSnapshot();
                assertEquals(1, live.getSegments().size());
                assertEquals("detector-B", live.getSegments().get(0).detector);
                assertEquals(DETECTOR_TIME + 12000, live.getSegments().get(0).getEndTime());
                Spectrum sum = SpectrogramRangeExporter.read(app, live.resolveExportRanges(0, 0, 0, 0),
                        "live", new CancellationToken(), ignored -> {});
                assertEquals(15, sum.getTotalCounts());
                assertEquals(2, sum.getSpectrumTime(), 0);
                assertEquals(DETECTOR_TIME + 12000, sum.getSpectrumDate());
                assertTrue(oldLoad.isFile());
                assertEquals(8, SpectrogramReader.version(oldLoad));
            }
        } finally {
            recorder.shutdown(recorderDone::countDown);
            awaitDetector(recorderDone, "Recorder did not stop");
            assertTrue(oldLoad.delete());
        }
        if (error.get() != null) throw error.get();
    }

    @Test public void recordingStartedBeforePublicationCannotReplaceArchiveAndLoaderCanReopen() throws Exception {
        data.clear();
        File currentFile = new File(app.getCacheDir(), "recording-current-" + System.nanoTime() + ".aswf"), nextFile = new File(app.getCacheDir(), "recording-next-" + System.nanoTime() + ".aswf");
        aswf8.AswfWriter.write(currentFile.getPath(), 4, Collections.singletonList(aswf8.Spectrum.of(new long[]{11, 5, 0, 0}, 1000000L, 0)));
        aswf8.AswfWriter.write(nextFile.getPath(), 4, Collections.singletonList(
                aswf8.Spectrum.of(17000000000000000L, 1000000L, 1, 0, 255,
                        new long[]{77, 88, 0, 0}, new double[]{0, 1}, Collections.emptyMap())));
        java.lang.reflect.Field recording = AtomSpectraService.class.getDeclaredField("is_recording"), active = AtomSpectraService.class.getDeclaredField("spgRecordingActive"), recorderWorker = SpectrogramRecorder.class.getDeclaredField("worker");
        recording.setAccessible(true); active.setAccessible(true); recorderWorker.setAccessible(true);
        boolean oldRecording = recording.getBoolean(null), oldActive = active.getBoolean(null);
        AtomicReference<Exception> error = new AtomicReference<>();
        CountDownLatch opened = new CountDownLatch(1), updated = new CountDownLatch(1), release = new CountDownLatch(1);
        SpectrogramRecorder recorder = null;
        boolean shutDown = false;
        try {
            setFlag(recording, false); setFlag(active, false);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                AtomicInteger accepted = new AtomicInteger(), completed = new AtomicInteger();
                loadLocal(screen, currentFile, accepted, completed, null);
                assertEquals(1, accepted.get()); assertEquals(1, completed.get());
                SpectrogramArchive current = data.archive(); assertEquals(1, data.rowCount());
                for (int mode = 0; mode < 2; mode++) {
                    accepted.set(0); completed.set(0);
                    final boolean recordingOn = mode == 0;
                    loadLocal(screen, nextFile, accepted, completed, () -> { setFlag(recording, recordingOn); setFlag(active, !recordingOn); });
                    assertEquals(1, completed.get()); assertEquals(0, accepted.get());
                    assertSame(current, data.archive()); assertEquals(1, data.rowCount());
                }
                setFlag(recording, false); setFlag(active, false);
                recorder = new SpectrogramRecorder(app, new SpectrogramRecorder.Listener() {
                    public void opened() { trackRecording(); opened.countDown(); }
                    public void updated() {
                        updated.countDown();
                        try { if (!release.await(15, TimeUnit.SECONDS)) error.set(new Exception("Writer stalled")); }
                        catch (InterruptedException e) { Thread.currentThread().interrupt(); error.set(e); }
                    }
                    public void closed() {}
                    public void failed(Exception e) { error.set(e); }
                });
                recorder.frame(detectorFrame(10, 20, 10, DETECTOR_TIME), "detector-A", 2, false, null, Float.NaN, null, SensitivityProfile.NANO8);
                awaitDetector(opened, "Recorder did not open");
                recorder.frame(detectorFrame(13, 25, 12, DETECTOR_TIME + 2000), "detector-A", 2, false, null, Float.NaN, null, SensitivityProfile.NANO8);
                awaitDetector(updated, "Second row was not written");
                SpectrogramArchive live = data.archive(); assertEquals(1, data.rowCount());
                accepted.set(0); completed.set(0);
                loadLocal(screen, nextFile, accepted, completed, () -> assertTrue(SpectrogramRecorder.hasPendingWork()));
                assertEquals(0, accepted.get()); assertEquals(1, completed.get()); assertSame(live, data.archive()); assertEquals(1, data.rowCount());
                release.countDown(); recorder.shutdown(() -> {}); shutDown = true;
                assertTrue("Recorder did not stop", ((java.util.concurrent.ExecutorService) recorderWorker.get(recorder)).awaitTermination(15, TimeUnit.SECONDS));
                assertFalse(SpectrogramRecorder.hasPendingWork()); assertNull(error.get());
                accepted.set(0); completed.set(0);
                loadLocal(screen, nextFile, accepted, completed, null);
                assertEquals(1, accepted.get()); assertEquals(1, completed.get()); assertNotSame(live, data.archive()); assertEquals(nextFile, data.archive().tail().file); assertEquals(1, data.rowCount());
                Spectrum loaded = SpectrogramRangeExporter.read(app, data.takeSnapshot().resolveExportRanges(0, 0, 0, 0), "loaded", new CancellationToken(), ignored -> {});
                assertEquals(165, loaded.getTotalCounts()); assertEquals(1, loaded.getSpectrumTime(), 0); assertArrayEquals(new long[]{77, 88, 0, 0}, loaded.getDataArray());
            }
        } finally {
            setFlag(recording, oldRecording); setFlag(active, oldActive);
            release.countDown(); if (recorder != null) { if (!shutDown) recorder.shutdown(() -> {}); assertTrue("Recorder did not stop", ((java.util.concurrent.ExecutorService) recorderWorker.get(recorder)).awaitTermination(15, TimeUnit.SECONDS)); }
            data.clear(); SpectrogramUIViewState.instance.onNewRecording(""); assertTrue(currentFile.delete()); assertTrue(nextFile.delete());
        }
    }

    private static void loadLocal(ActivityScenario<AtomSpectraSpectrogram> screen, File file, AtomicInteger accepted, AtomicInteger completed, Runnable afterOpen) throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        screen.onActivity(a -> { new SpectrogramLoader(a).openLocal(Collections.singletonList(file), accepted::incrementAndGet, () -> { completed.incrementAndGet(); done.countDown(); }); if (afterOpen != null) afterOpen.run(); });
        assertTrue("Loader did not finish", done.await(15, TimeUnit.SECONDS));
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
    }

    private static void setFlag(java.lang.reflect.Field field, boolean value) {
        try { field.setBoolean(null, value); } catch (IllegalAccessException e) { throw new AssertionError(e); }
    }

    @Test public void deferredOverviewWarnsAboutSequenceGapWithoutBlockingReadableRows() throws Exception {
        verifyDeferredOverviewWarning(true);
    }

    @Test public void deferredOverviewWarnsAboutInconsistentTimesWithoutBlockingReadableRows() throws Exception {
        verifyDeferredOverviewWarning(false);
    }

    private void verifyDeferredOverviewWarning(boolean sequenceGap) throws Exception {
        File file = new File(app.getCacheDir(), "overview-" + (sequenceGap ? "gap-" : "time-")
                + java.util.UUID.randomUUID() + ".aswf");
        File summary = null;
        CancellationToken token = new CancellationToken();
        SpectrogramArchive archive = new SpectrogramArchive();
        try {
            long firstStart = 1700000000000L * 10000L;
            long durationUs = 5000000L;
            long durationTicks = durationUs * 10;
            long[][] counts = {
                    {1, 2, 3, 4},
                    {10, 20, 30, 40},
                    {100, 200, 300, 400},
                    {1000, 2000, 3000, 4000}
            };
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 4)) {
                for (int i = 0; i < counts.length; i++) {
                    long end = firstStart + (i + 1) * durationTicks;
                    long sequence = sequenceGap && i >= 2 ? i + 1 : i;
                    Map<Integer, byte[]> fields = null;
                    if (!sequenceGap && i == 1) {
                        fields = new LinkedHashMap<>();
                        fields.put(5, ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
                                .putLong(end + 1).array());
                    }
                    writer.write(aswf8.Spectrum.of(end, durationUs, 1, sequence, 0, counts[i], null, fields));
                }
                writer.complete();
            }
            SpectrogramArchive.Part part = new SpectrogramArchive.Part(
                    file, 8, token, ignored -> {}, null, true);
            archive.append(part);
            archive.sortAndCheck();
            assertTrue("mask-15 part must defer validation", part.deferred);
            assertNull("bounds must remain unverified until prepare runs", part.verified);
            assertEquals(4, archive.total);
            summary = overviewSummary(file, part);
            assertFalse("test summary path must not exist before verification", summary.exists());

            SpectrogramOverview.prepare(app, archive);
            archive.awaitVerified(token);

            assertNull("warning must not fail deferred verification", archive.failure);
            assertNotNull("deferred verification did not publish bounds", part.verified);
            assertEquals(sequenceGap, part.verified.gaps);
            assertEquals(!sequenceGap, part.verified.inconsistent);
            assertTrue("verification must still publish the optional summary", summary.isFile());
            assertEquals(4, archive.window(0, 4, token, ignored -> {}).rowCount());

            List<SpectrogramOverview.Block> blocks = new ArrayList<>();
            SpectrogramOverview.read(app, part, part.count, token, blocks::add);
            assertEquals(counts.length, blocks.size());
            for (int i = 0; i < counts.length; i++) {
                SpectrogramOverview.Block block = blocks.get(i);
                assertEquals(i, block.first);
                assertEquals(i + 1, block.stop);
                long total = 0;
                for (int channel = 0; channel < counts[i].length; channel++) {
                    total += counts[i][channel];
                    assertEquals(counts[i][channel], block.counts[channel * 256 / counts[i].length]);
                }
                assertEquals(total, block.total);
            }
        } finally {
            if (summary != null && summary.exists())
                assertTrue("cannot remove overview summary", summary.delete());
            if (file.exists()) assertTrue("cannot remove input file", file.delete());
        }
    }

    private File overviewSummary(File source, SpectrogramArchive.Part part) throws Exception {
        try (SpectrogramReader reader = new SpectrogramReader(source, part.version)) {
            String key = "6/" + source.getAbsolutePath() + "/" + source.lastModified() + "/" + source.length()
                    + "/" + reader.generation + "/" + reader.rows
                    + (reader.complete ? "" : "/" + part.snapshotKey);
            return new File(new File(app.getCacheDir(), "aswf-overview"),
                    Integer.toHexString(key.hashCode()) + ".summary");
        }
    }

    @Test public void emptyLegacyMetadataKeepsStableResultNameAndSource() throws Exception {
        File txt = File.createTempFile("emptyMetadata", ".txt", app.getCacheDir());
        String text = "FORMAT: 3\ncomment\n0\n0\n0\n0\n\ndevice\n1\n5\n1\n0\n3\n0\n0\n0\n0\n0\n"
                + "1000\n0\n30\n1\n1\t2\t0\t0\t5\n"
                + "2000\n0\n30\n1\n2\t3\t0\t0\t5\n";
        byte[] content = text.getBytes(StandardCharsets.UTF_8);
        try (FileOutputStream stream = new FileOutputStream(txt)) { stream.write(content); }
        data.clear();
        try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            CountDownLatch loaded = new CountDownLatch(1);
            screen.onActivity(a -> new SpectrogramLoader(a).open(Collections.singletonList(Uri.fromFile(txt)),
                    loaded::countDown, () -> {}));
            assertTrue(loaded.await(15, TimeUnit.SECONDS));
            SpectrogramArchive.Part part = data.archive().tail();
            created.add(part.file);
            assertEquals(txt.getName(), part.displayName);
            assertEquals("", part.header.title);
            assertEquals(0, part.header.time);
            assertEquals(8, part.header.format);
            assertEquals(2, data.rowCount());
            String result = part.file.getName();
            assertFalse(result.isEmpty());
            assertEquals(result, new File(result).getName());
            assertTrue(result.startsWith(txt.getName().split("[.]")[0]));
            assertTrue(result.endsWith(".aswf"));
            assertTrue(result.getBytes(StandardCharsets.UTF_8).length <= 255);
            assertTrue(txt.isFile());
            assertArrayEquals(content, java.nio.file.Files.readAllBytes(txt.toPath()));
            assertEquals(8, SpectrogramReader.version(part.file));
            try (aswf8.AswfReader reader = aswf8.AswfReader.open(part.file.getPath())) {
                assertTrue(reader.isComplete());
                assertEquals(2, reader.rowCount());
                assertArrayEquals(new double[]{0, 0, 0, 0, 0}, reader.baseline(), 0);
                assertEquals("", reader.metadata().getJSONObject("original").getJSONArray("lines").getString(6));
            }
        } finally {
            data.clear();
            try {
                releaseTestRecordings();
                created.clear();
            } finally { assertTrue(txt.delete()); }
        }
    }

    @Test public void deferredTxtConversionPublishesOnceOnRestoredScreen() throws Exception {
        File txt = File.createTempFile("deferredImport", ".txt", app.getCacheDir());
        String content = "FORMAT: 3\ncomment\n0\n0\n0\n0\nname\ndevice\n1\n5\n1\n0\n3\n0\n0\n0\n0\n0\n"
                + "1000\n0\n30\n1\n1\t2\t0\t0\t5\n"
                + "2000\n0\n30\n1\n2\t3\t0\t0\t5\n";
        byte[] originalBytes = content.getBytes(StandardCharsets.UTF_8);
        try (FileOutputStream stream = new FileOutputStream(txt)) { stream.write(originalBytes); }
        data.clear();
        AtomicReference<SpectrogramLoader> loader = new AtomicReference<>();
        java.lang.reflect.Field deferred = SpectrogramLoader.class.getDeclaredField("deferred");
        deferred.setAccessible(true);
        try {
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> {
                    loader.set(new SpectrogramLoader(a));
                    loader.get().open(Collections.singletonList(Uri.fromFile(txt)), () -> {}, () -> {});
                    loader.get().detach();
                });
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
                AtomicReference<Runnable> result = new AtomicReference<>();
                while (result.get() == null) {
                    assertTrue("Conversion did not finish while the host was detached", System.nanoTime() < deadline);
                    screen.onActivity(a -> {
                        try { result.set((Runnable) deferred.get(loader.get())); }
                        catch (IllegalAccessException e) { throw new AssertionError(e); }
                    });
                }
                screen.recreate();
                AtomicInteger accepted = new AtomicInteger(), completed = new AtomicInteger();
                screen.onActivity(a -> loader.get().attach(a, accepted::incrementAndGet, completed::incrementAndGet));
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                assertEquals("Success must be delivered once after restoration", 1, accepted.get());
                assertEquals("Completion must be delivered once after restoration", 1, completed.get());
                SpectrogramArchive.Part part = data.archive().tail();
                File converted = part.file;
                created.add(converted);
                assertTrue(part.complete);
                assertEquals(2, data.rowCount());
                assertEquals(txt.getName(), part.displayName);
                assertEquals(8, SpectrogramReader.version(converted));
                try (aswf8.AswfReader reader = aswf8.AswfReader.open(converted.getPath())) {
                    assertTrue(reader.isComplete());
                    assertEquals(2, reader.rowCount());
                    assertArrayEquals(new double[]{0, 0, 0, 0, 0}, reader.baseline(), 0);
                    assertEquals("name", reader.metadata().getJSONObject("original").getJSONArray("lines").getString(6));
                }
                assertTrue(converted.isFile());
                assertArrayEquals(originalBytes, java.nio.file.Files.readAllBytes(txt.toPath()));
            }
        } finally {
            data.clear();
            assertTrue(txt.delete());
        }
    }
}
