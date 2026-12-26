package org.fe57.atomspectra;

import android.content.Context;
import android.location.Location;
import android.net.Uri;

import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

public class SpectrogramDeviceTest {
    private final Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();
    private final AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;

    @Test public void recorderCommitsRemainderOnceAndRotatesAtMidnight() throws Exception {
        data.clear();
        List<String> files = new ArrayList<>();
        AtomicReference<Exception> error = new AtomicReference<>();
        SpectrogramRecorder recorder = new SpectrogramRecorder(app, new SpectrogramRecorder.Listener() {
            public void opened() { files.add(data.getSpectrogramFileName().getPath()); }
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
                public void opened() {}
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
            public void opened() { files.add(data.archive().tail().file); }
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
            assertEquals(2, data.rowCount());
            assertEquals(1, SpectrogramCatalog.files(app, data.getRecordingId()).size());
            assertEquals(binary, data.archive().snapshot().get(1).file);
        } finally { data.clear(); }
        assertEquals(0, SpectrogramReader.version(txt));
        assertEquals(8, SpectrogramReader.version(binary));
        assertTrue(txt.delete());
        assertTrue(binary.delete());
    }

    @Test public void oversizedDeltaClosesPreviousRowsAndStopsGeneration() throws Exception {
        data.clear();
        AtomicReference<Exception> error = new AtomicReference<>();
        CountDownLatch rejected = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(1);
        SpectrogramRecorder recorder = new SpectrogramRecorder(app, new SpectrogramRecorder.Listener() {
            public void opened() {}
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
            public void opened() {}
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
}
