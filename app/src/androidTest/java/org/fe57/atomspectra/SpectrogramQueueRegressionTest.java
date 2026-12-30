package org.fe57.atomspectra;

import android.content.Context;
import android.location.Location;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/** Hold the writer at its space check to exercise a genuinely full queue. */
public class SpectrogramQueueRegressionTest {
    private static final long START = 1700000000000L;
    private final Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();
    private final AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
    private final CountDownLatch blocked = new CountDownLatch(1), release = new CountDownLatch(1);
    private volatile CountDownLatch opened = new CountDownLatch(1), updated = new CountDownLatch(1);
    private final CountDownLatch failed = new CountDownLatch(1);
    private final AtomicInteger failures = new AtomicInteger(), opens = new AtomicInteger(), closes = new AtomicInteger();
    private final AtomicInteger rowWrites = new AtomicInteger();
    private final AtomicReference<Exception> failure = new AtomicReference<>();
    private final List<Long> confirmations = new CopyOnWriteArrayList<>();
    private final List<File> owned = new ArrayList<>();
    // Test-controlled writer outcomes. Negative values leave the real row writer unchanged.
    private volatile int failBeforeWrite = -1, failAfterWrite = -1, syncThrough = -1;
    private SpectrogramRecorder recorder;

    @Before public void setup() {
        data.clear();
        SpectrogramStorage.beginExport();
        recorder = new SpectrogramRecorder(app, new SpectrogramRecorder.Listener() {
            public void opened() {
                track(data.archive().tail().file);
                opens.incrementAndGet();
                opened.countDown();
            }
            public void updated() { updated.countDown(); }
            public void closed() { closes.incrementAndGet(); }
            public void confirmed(long timeMillis) { confirmations.add(timeMillis); }
            public void failed(Exception e) { failures.incrementAndGet(); failure.set(e); failed.countDown(); }
        }, file -> {
            blocked.countDown();
            try {
                if (!release.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Writer gate timed out");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
            return Long.MAX_VALUE / 2;
        }, (writer, row) -> {
            int call = rowWrites.incrementAndGet();
            if (call == failBeforeWrite) throw new IOException("Simulated write failure at start of the next part");
            writer.write(row);
            if (call <= syncThrough) writer.syncCheckpoint();
            if (call == failAfterWrite) throw new IOException("Simulated uncertain queued write");
        });
    }

    private long date(int i) { return START + 1000L * i; }

    private Spectrum sample(int i, long date, boolean resetCounters) {
        long[] counts = resetCounters ? new long[]{1 + i, 2 + 2 * i, 0, 0}
                : new long[]{10 + i, 20 + 2 * i, 0, 0};
        return new Spectrum(4).setSpectrum(counts).setSpectrumTime(10 + i).setSpectrumDate(date)
                .setDeviceInfo("detector");
    }

    private void send(int i, String device, int interval, boolean midnight, long date, boolean resetCounters) {
        recorder.frame(sample(i, date, resetCounters), device, interval, midnight, null, 0, null,
                SensitivityProfile.NANO8);
    }

    private void frame(int i, String device) {
        send(i, device, 1, false, date(i), false);
    }

    private void fill() throws Exception {
        fill(1, false);
    }

    private void fill(int interval, boolean midnight) throws Exception {
        send(0, "A", interval, midnight, date(0), false);
        assertTrue(opened.await(10, TimeUnit.SECONDS));
        send(1, "A", interval, midnight, date(1), false);
        assertTrue(blocked.await(10, TimeUnit.SECONDS));
        for (int i = 2; i <= 8; i++) send(i, "A", interval, midnight, date(i), false);
    }

    private void stop() throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        recorder.shutdown(done::countDown);
        assertTrue(done.await(10, TimeUnit.SECONDS));
        recorder = null;
    }

    private void rejectedRun() throws Exception {
        assertFalse(recorder.acceptingFrames());
        release.countDown();
        assertTrue(failed.await(10, TimeUnit.SECONDS));
        stop();
        assertEquals("Exactly one failure notification", 1, failures.get());
        verify(8);
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(data.archive().tail().file.getPath())) {
            assertEquals("Only the continuous prefix is committed", 8, reader.rowCount());
        }
    }

    @After public void cleanup() throws Exception {
        release.countDown();
        try {
            if (recorder != null) stop();
        } finally {
            try {
                data.clear();
                discardOwned();
            } finally {
                SpectrogramStorage.endExport();
            }
        }
    }

    private File track(File file) {
        if (!owned.contains(file)) owned.add(file);
        return file;
    }

    // These tests run in one instrumentation process; do not leave their reservation or retention records behind.
    private void discardOwned() {
        for (File file : owned) {
            String name = file.getName();
            for (String prefs : new String[]{"pending-aswf", "published-aswf", "aswf-native", "live-aswf-documents"}) {
                app.getSharedPreferences(prefs, Context.MODE_PRIVATE).edit().remove(name).commit();
            }
            String id = SpectrogramCatalog.id(app, file);
            if (id != null && owned.containsAll(SpectrogramCatalog.files(app, id))) {
                app.getSharedPreferences("aswf-series", Context.MODE_PRIVATE).edit().remove(id).commit();
            }
            SpectrogramStorage.discard(file);
        }
        owned.clear();
    }

    private void verify(int last) throws Exception {
        File file = data.archive().tail().file;
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(file.getPath())) {
            assertTrue(reader.isComplete());
            long first = 0, second = 0, micros = 0;
            for (long i = 0; i < reader.rowCount(); i++) {
                aswf8.Spectrum row = reader.readRow(i);
                assertEquals(i, row.sequence);
                first += row.counts[0];
                second += row.counts[1];
                micros += row.durationUs;
            }
            assertEquals(last, first);
            assertEquals(2 * last, second);
            assertEquals(last * 1000000L, micros);
        }
    }

    private void assertComplete(File file, int rows, long first, long second, long micros) throws Exception {
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(file.getPath())) {
            assertTrue(reader.isComplete());
            assertEquals(rows, reader.rowCount());
            long totalFirst = 0, totalSecond = 0, totalMicros = 0;
            for (long i = 0; i < reader.rowCount(); i++) {
                aswf8.Spectrum row = reader.readRow(i);
                assertEquals(1, row.session);
                assertEquals(i, row.sequence);
                totalFirst += row.counts[0];
                totalSecond += row.counts[1];
                totalMicros += row.durationUs;
            }
            assertEquals(first, totalFirst);
            assertEquals(second, totalSecond);
            assertEquals(micros, totalMicros);
        }
    }

    @Test public void fullQueueMergesOnlyContinuousFramesWithoutLosingCounts() throws Exception {
        fill();
        frame(9, "A");
        release.countDown();
        stop();
        assertEquals(0, failures.get());
        verify(9);
    }

    @Test public void fullQueuePreservesLastRepresentableMergedDeltaOnOverflow() throws Exception {
        fill();
        File file = track(data.archive().tail().file);
        // Frame 7 ends at 17. Replacing frame 8 by frame 9 fills, but does not exceed, a u32.
        long limit = 17 + 0xffffffffL;
        recorder.frame(sample(9, date(9), false).setSpectrumOnly(new long[]{limit, 38, 0, 0}),
                "A", 1, false, null, 0, null, SensitivityProfile.NANO8);
        assertTrue(recorder.acceptingFrames());
        recorder.frame(sample(10, date(10), false).setSpectrumOnly(new long[]{limit + 1, 40, 0, 0}),
                "A", 1, false, null, 0, null, SensitivityProfile.NANO8);
        release.countDown();
        assertTrue(failed.await(10, TimeUnit.SECONDS));
        stop();
        assertEquals(1, failures.get());
        assertEquals(1, closes.get());
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(file.getPath())) {
            assertTrue(reader.isComplete());
            assertEquals(8, reader.rowCount());
            aswf8.Spectrum last = reader.readRow(7);
            assertArrayEquals(new long[]{0xffffffffL, 4, 0, 0}, last.counts);
            assertEquals(2_000_000L, last.durationUs);
            assertEquals(date(9) * 10000L, last.endTicks);
        }
        assertEquals(Collections.singletonList(date(9)), confirmations);
    }

    @Test public void fullQueueChecksMergedCountsFromStartOfUnfinishedInterval() throws Exception {
        send(0, "A", 4, false, date(0), false);
        assertTrue(opened.await(10, TimeUnit.SECONDS));
        File file = track(data.archive().tail().file);
        send(4, "A", 4, false, date(4), false);
        assertTrue(blocked.await(10, TimeUnit.SECONDS));
        for (int i = 5; i <= 11; i++) send(i, "A", 4, false, date(i), false);
        // Fits relative to frame 10, but not relative to the last row boundary at 8.
        recorder.frame(sample(12, date(12), false).setSpectrumOnly(new long[]{18 + 0x100000000L, 44, 0, 0}),
                "A", 4, false, null, 0, null, SensitivityProfile.NANO8);
        release.countDown();
        assertTrue(failed.await(10, TimeUnit.SECONDS));
        stop();
        assertEquals(1, failures.get());
        assertEquals(1, closes.get());
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(file.getPath())) {
            assertTrue(reader.isComplete());
            assertEquals(3, reader.rowCount());
            aswf8.Spectrum last = reader.readRow(2);
            assertArrayEquals(new long[]{3, 6, 0, 0}, last.counts);
            assertEquals(3_000_000L, last.durationUs);
            assertEquals(date(11) * 10000L, last.endTicks);
        }
        assertEquals(Collections.singletonList(date(11)), confirmations);
    }

    @Test public void enablingMidnightSplitAfterDayChangePreservesLastQueuedInterval() throws Exception {
        long tomorrow = 86_400_000L;
        send(0, "A", 4, false, date(0), false);
        assertTrue(opened.await(10, TimeUnit.SECONDS));
        File first = track(data.archive().tail().file);
        send(4, "A", 4, false, date(4), false);
        assertTrue(blocked.await(10, TimeUnit.SECONDS));
        for (int i = 5; i <= 11; i++) send(i, "A", 4, i >= 7, date(i) + tomorrow, false);
        // The new part begins at 7, when splitting was enabled, not at frame 8.
        recorder.frame(sample(12, date(12) + tomorrow, false)
                        .setSpectrumOnly(new long[]{18 + 0xffffffffL, 44, 0, 0}),
                "A", 4, true, null, 0, null, SensitivityProfile.NANO8);
        release.countDown();
        assertTrue(failed.await(10, TimeUnit.SECONDS));
        stop();
        assertEquals(1, failures.get());
        assertEquals(2, closes.get());
        assertComplete(first, 2, 7, 14, 7_000_000L);
        assertComplete(track(data.archive().tail().file), 1, 4, 8, 4_000_000L);
        assertEquals(date(11) + tomorrow, (long) confirmations.get(confirmations.size() - 1));
    }

    @Test public void fullQueueRejectsDifferentDeviceAndClosesValidPrefixOnce() throws Exception {
        fill();
        frame(9, "B");
        assertFalse(recorder.acceptingFrames());
        release.countDown();
        assertTrue(failed.await(10, TimeUnit.SECONDS));
        stop();
        assertEquals(1, failures.get());
        assertEquals(1, closes.get());
        verify(8);
    }

    @Test public void fullQueueMustNotMergeAwayTheFirstFrameOfAnotherDetector() throws Exception {
        frame(0, "A");
        assertTrue(opened.await(10, TimeUnit.SECONDS));
        File first = track(data.archive().tail().file);
        frame(1, "A");
        assertTrue(blocked.await(10, TimeUnit.SECONDS));
        for (int i = 2; i <= 7; i++) frame(i, "A");
        frame(8, "B");
        assertTrue(recorder.acceptingFrames());
        frame(9, "B");
        assertFalse("The first B sample is its baseline, not a mergeable delta", recorder.acceptingFrames());
        release.countDown();
        assertTrue(failed.await(10, TimeUnit.SECONDS));
        stop();
        assertEquals(1, failures.get());
        assertEquals(app.getString(R.string.spg_queue_full), failure.get().getMessage());
        assertEquals(2, opens.get());
        assertEquals(2, closes.get());
        assertEquals(7, rowWrites.get());
        assertComplete(first, 7, 7, 14, 7000000L);
        File second = track(data.archive().tail().file);
        assertNotEquals(first, second);
        assertComplete(second, 0, 0, 0, 0);
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(second.getPath())) {
            assertArrayEquals(new double[]{18, 36, 0, 0}, reader.baseline(), 0);
        }
    }

    @Test public void fullQueueRejectsNewDetectorIdentityEvenOnTheSameSource() throws Exception {
        fill();
        recorder.frame(sample(9, date(9), false).setDeviceInfo("replacement detector"),
                "A", 1, false, null, 0, null, SensitivityProfile.NANO8);
        rejectedRun();
        assertEquals(1, closes.get());
    }

    @Test public void fullQueueRejectsDifferentSourceChannelCountEvenWithEqualArrayLengths() throws Exception {
        fill();
        recorder.frame(sample(9, date(9), false).setSourceChannelCount(8),
                "A", 1, false, null, 0, null, SensitivityProfile.NANO8);
        rejectedRun();
        assertEquals(1, closes.get());
    }

    @Test public void fullQueueRejectsIntervalChange() throws Exception {
        fill();
        send(9, "A", 2, false, date(9), false);
        rejectedRun();
    }

    @Test public void fullQueueRejectsClockRollback() throws Exception {
        fill();
        send(9, "A", 1, false, date(7) + 500L, false);
        rejectedRun();
    }

    @Test public void fullQueueRejectsCounterReset() throws Exception {
        fill();
        send(9, "A", 1, false, date(9), true);
        rejectedRun();
    }

    @Test public void fullQueueRejectsMidnightSettingChange() throws Exception {
        fill();
        send(9, "A", 1, true, date(9), false);
        rejectedRun();
    }

    @Test public void fullQueueRejectsDayChange() throws Exception {
        fill(1, true);
        send(9, "A", 1, true, date(9) + 2L * 24 * 60 * 60 * 1000, false);
        rejectedRun();
    }

    @Test public void fullQueueRejectsDateOutsideTickRangeAndKeepsLastGoodFrame() throws Exception {
        fill();
        // process rejects dates above Long.MAX_VALUE / 10000; follows must not merge one into the tail.
        recorder.frame(sample(9, Long.MAX_VALUE / 10000 + 1, false),
                "A", 1, false, null, 0, null, SensitivityProfile.NANO8);
        rejectedRun();
        assertEquals(app.getString(R.string.spg_queue_full), failure.get().getMessage());
        assertEquals(Collections.singletonList(date(8)), confirmations);
    }

    @Test public void fullQueueRejectsDeviceTimeOutsideMicrosecondRangeAndKeepsLastGoodFrame() throws Exception {
        fill();
        // Keep the upper bound identical to process: an integral time at the limit cannot be stored as microseconds.
        double limit = Long.MAX_VALUE / 1000000.0;
        recorder.frame(sample(9, date(9), false).setSpectrumTime(limit),
                "A", 1, false, null, 0, null, SensitivityProfile.NANO8);
        rejectedRun();
        assertEquals(app.getString(R.string.spg_queue_full), failure.get().getMessage());
        assertEquals(Collections.singletonList(date(8)), confirmations);
    }

    @Test public void fullQueueRejectsRecalibration() throws Exception {
        fill();
        Spectrum recalibrated = sample(9, date(9), false);
        double[] coefficients = recalibrated.getSpectrumCalibration().getCoeffArray();
        assertTrue(coefficients.length > 0);
        double original = coefficients[0];
        coefficients[0] = original + 0.125;
        recalibrated.getSpectrumCalibration().Calculate(coefficients);
        assertEquals(original + 0.125, recalibrated.getSpectrumCalibration().getCoeffArray()[0], 0.0);
        recorder.frame(recalibrated, "A", 1, false, null, 0, null, SensitivityProfile.NANO8);
        rejectedRun();
    }

    @Test public void fullQueueMergesMidnightFramesWithinTheSameDay() throws Exception {
        fill(1, true);
        send(9, "A", 1, true, date(9), false);
        release.countDown();
        stop();
        assertEquals(0, failures.get());
        verify(9);
    }

    @Test public void queuedDetectorSwitchFailureAtStartOfNextPartPreservesClosedPrefix() throws Exception {
        send(0, "A", 1, false, date(0), false);
        assertTrue(opened.await(10, TimeUnit.SECONDS));
        File first = track(data.archive().tail().file);
        String firstSeries = SpectrogramCatalog.id(app, first);
        assertNotNull(firstSeries);
        send(1, "A", 1, false, date(1), false);
        assertTrue(blocked.await(10, TimeUnit.SECONDS));
        for (int i = 2; i <= 8; i++) send(i, "B", 1, false, date(i), false);
        failBeforeWrite = 2;
        release.countDown();
        assertTrue(failed.await(10, TimeUnit.SECONDS));
        assertFalse(recorder.acceptingFrames());
        Exception error = failure.get();
        assertNotNull(error);
        assertTrue(error instanceof IOException);
        assertEquals("Simulated write failure at start of the next part", error.getMessage());
        stop();

        assertEquals(1, failures.get());
        assertEquals(2, opens.get());
        assertEquals(2, closes.get());
        assertEquals("No row of the failed part reached the sink", 2, rowWrites.get());
        assertComplete(first, 1, 1, 2, 1000000L);
        File second = track(data.archive().tail().file);
        assertNotEquals(first, second);
        String secondSeries = SpectrogramCatalog.id(app, second);
        assertNotNull(secondSeries);
        assertNotEquals(firstSeries, secondSeries);
        assertEquals(Collections.singletonList(first), SpectrogramCatalog.files(app, firstSeries));
        assertEquals(Collections.singletonList(second), SpectrogramCatalog.files(app, secondSeries));
        assertTrue(data.archive().incomplete);
        assertEquals(0, data.archive().total);
        assertEquals(second, data.archive().tail().file);
        assertFalse(SpectrogramStorage.hasReceipt(app, second));
        assertTrue(app.getSharedPreferences("pending-aswf", Context.MODE_PRIVATE).contains(second.getName()));
        try (aswf8.AswfReader reader = aswf8.AswfReader.openLive(second.getPath())) {
            assertFalse(reader.isComplete());
            assertEquals(0, reader.rowCount());
        }
        assertEquals("The completed prefix is confirmed once; the failed part is never confirmed",
                Collections.singletonList(date(1)), confirmations);
    }

    @Test public void queuedUncertainWriteKeepsRecoverableRowsAndBoundaryRestartsQueue() throws Exception {
        syncThrough = 1;
        failAfterWrite = 2;
        fill();
        release.countDown();
        assertTrue(failed.await(10, TimeUnit.SECONDS));
        assertFalse(recorder.acceptingFrames());
        Exception error = failure.get();
        assertNotNull(error);
        assertTrue(error instanceof IOException);
        assertEquals("Simulated uncertain queued write", error.getMessage());
        File interrupted = track(data.archive().tail().file);

        assertEquals(1, failures.get());
        assertEquals(1, opens.get());
        assertEquals(1, closes.get());
        assertEquals("Queued frames after the uncertain write are not replayed", 2, rowWrites.get());
        assertEquals(Collections.singletonList(date(1)), confirmations);
        assertTrue(data.archive().incomplete);
        assertEquals(2, data.archive().total);
        assertFalse(SpectrogramStorage.hasReceipt(app, interrupted));
        assertTrue(app.getSharedPreferences("pending-aswf", Context.MODE_PRIVATE).contains(interrupted.getName()));
        try (aswf8.AswfReader reader = aswf8.AswfReader.openLive(interrupted.getPath())) {
            assertFalse(reader.isComplete());
            assertEquals(2, reader.rowCount());
            for (int i = 0; i < 2; i++) {
                aswf8.Spectrum row = reader.readRow(i);
                assertEquals(1, row.session);
                assertEquals(i, row.sequence);
                assertArrayEquals(new long[]{1, 2, 0, 0}, row.counts);
                assertEquals(1000000L, row.durationUs);
                assertEquals(date(i + 1) * 10000L, row.endTicks);
            }
        }

        failBeforeWrite = failAfterWrite = syncThrough = -1;
        updated = new CountDownLatch(1);
        recorder.boundary(true);
        assertTrue("Boundary must drain the skipped backlog and clear the view", updated.await(10, TimeUnit.SECONDS));
        opened = new CountDownLatch(1);
        send(20, "A", 1, false, date(20), false);
        assertTrue("A fresh part must be accepted after the failed generation is reset", opened.await(10, TimeUnit.SECONDS));
        File fresh = track(data.archive().tail().file);
        assertNotEquals(interrupted, fresh);
        updated = new CountDownLatch(1);
        send(21, "A", 1, false, date(21), false);
        assertTrue(updated.await(10, TimeUnit.SECONDS));
        stop();

        assertEquals(1, failures.get());
        assertEquals(2, opens.get());
        assertEquals(2, closes.get());
        assertEquals(3, rowWrites.get());
        assertEquals("Only the durable prefix and the completed fresh part are confirmed",
                Arrays.asList(date(1), date(21)), confirmations);
        assertComplete(fresh, 1, 1, 2, 1000000L);
        assertEquals(1, data.archive().total);
        assertFalse(data.archive().incomplete);
        assertNotEquals(SpectrogramCatalog.id(app, interrupted), SpectrogramCatalog.id(app, fresh));
        try (aswf8.AswfReader reader = aswf8.AswfReader.openLive(interrupted.getPath())) {
            assertFalse(reader.isComplete());
            assertEquals(2, reader.rowCount());
        }
    }

    @Test public void queuedDetectorSwitchWithFullBacklogKeepsBothSeriesAndMergesTrailingFrames() throws Exception {
        syncThrough = 1;
        send(0, "A", 1, false, date(0), false);
        assertTrue(opened.await(10, TimeUnit.SECONDS));
        File first = track(data.archive().tail().file);
        String firstSeries = SpectrogramCatalog.id(app, first);
        assertNotNull(firstSeries);
        send(1, "A", 1, false, date(1), false);
        assertTrue(blocked.await(10, TimeUnit.SECONDS));
        for (int i = 2; i <= 8; i++) send(i, "B", 1, false, date(i), false);
        frame(9, "B");
        assertTrue(recorder.acceptingFrames());
        release.countDown();
        stop();

        assertEquals(0, failures.get());
        assertEquals(2, opens.get());
        assertEquals(2, closes.get());
        assertEquals(7, rowWrites.get());
        assertComplete(first, 1, 1, 2, 1000000L);
        File second = track(data.archive().tail().file);
        assertNotEquals(first, second);
        String secondSeries = SpectrogramCatalog.id(app, second);
        assertNotNull(secondSeries);
        assertNotEquals(firstSeries, secondSeries);
        assertEquals(Collections.singletonList(first), SpectrogramCatalog.files(app, firstSeries));
        assertEquals(Collections.singletonList(second), SpectrogramCatalog.files(app, secondSeries));
        assertEquals(6, data.archive().total);
        assertFalse(data.archive().incomplete);
        assertEquals(second, data.archive().tail().file);
        assertComplete(second, 6, 7, 14, 7000000L);
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(second.getPath())) {
            aswf8.Spectrum tail = reader.readRow(5);
            assertArrayEquals(new long[]{2, 4, 0, 0}, tail.counts);
            assertEquals(2000000L, tail.durationUs);
            assertEquals(date(9) * 10000L, tail.endTicks);
        }
        assertEquals("Completion must not repeat the checkpoint already sent for the old part",
                Arrays.asList(date(1), date(9)), confirmations);
    }

    @Test public void fullQueueRejectsDetectorTimeRollbackEvenWhenWallClockAdvances() throws Exception {
        fill();
        track(data.archive().tail().file);
        Spectrum stale = sample(9, date(9), false).setSpectrumTime(17.5);
        recorder.frame(stale, "A", 1, false, null, 0, null, SensitivityProfile.NANO8);
        rejectedRun();
        assertEquals(app.getString(R.string.spg_queue_full), failure.get().getMessage());
        assertEquals(1, closes.get());
        assertEquals(Collections.singletonList(date(8)), confirmations);
    }

    @Test public void fullQueueCoalescesDuplicateSnapshotsAndFlushesSameTimeGrowthAtZeroDuration() throws Exception {
        send(0, "A", 1, false, date(0), false);
        assertTrue(opened.await(10, TimeUnit.SECONDS));
        File file = track(data.archive().tail().file);
        send(1, "A", 1, false, date(1), false);
        assertTrue(blocked.await(10, TimeUnit.SECONDS));
        for (int i = 2; i <= 8; i++) frame(1, "A");
        Spectrum sameTimeGrowth = sample(2, date(1), false).setSpectrumTime(11);
        recorder.frame(sameTimeGrowth, "A", 1, false, null, 0, null, SensitivityProfile.NANO8);
        assertTrue("Duplicate backlog is coalesced instead of rejecting the writer", recorder.acceptingFrames());
        release.countDown();
        stop();

        assertEquals(0, failures.get());
        assertEquals(1, opens.get());
        assertEquals(1, closes.get());
        assertEquals(2, rowWrites.get());
        assertEquals(2, data.archive().total);
        assertFalse(data.archive().incomplete);
        assertEquals(Collections.singletonList(date(1)), confirmations);
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(file.getPath())) {
            assertTrue(reader.isComplete());
            assertEquals(2, reader.rowCount());
            assertArrayEquals(new double[]{10, 20, 0, 0}, reader.baseline(), 0);
            aswf8.Spectrum first = reader.readRow(0);
            assertEquals(0, first.sequence);
            assertEquals(1000000L, first.durationUs);
            assertEquals(date(1) * 10000L, first.endTicks);
            assertArrayEquals(new long[]{1, 2, 0, 0}, first.counts);
            aswf8.Spectrum extra = reader.readRow(1);
            assertEquals(1, extra.sequence);
            assertEquals(0L, extra.durationUs);
            assertEquals(date(1) * 10000L, extra.endTicks);
            assertArrayEquals(new long[]{1, 2, 0, 0}, extra.counts);
        }
    }

    @Test public void fullQueueMergedRowKeepsNonZeroLocationAndDataSnapshotAfterSourceMutation() throws Exception {
        fill();
        Spectrum source = sample(9, date(9), false);
        Location fix = new Location("gps");
        fix.setLatitude(56.5);
        fix.setLongitude(37.25);
        fix.setTime(date(9));
        recorder.frame(source, "A", 1, false, fix, 0, null, SensitivityProfile.NANO8);
        assertTrue("The continuous tail frame must coalesce", recorder.acceptingFrames());
        fix.setLatitude(-12.5);
        fix.setLongitude(-77.25);
        fix.setTime(date(50));
        source.setSpectrumOnly(new long[]{900, 800, 0, 0});
        source.setSpectrumTime(59);
        source.setSpectrumDate(date(50));
        source.setDeviceInfo("mutated source");
        release.countDown();
        stop();

        assertEquals(0, failures.get());
        verify(9);
        File file = data.archive().tail().file;
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(file.getPath())) {
            assertTrue(reader.isComplete());
            assertEquals(8, reader.rowCount());
            aswf8.Spectrum last = reader.readRow(7);
            assertArrayEquals(new long[]{2, 4, 0, 0}, last.counts);
            assertEquals(2_000_000L, last.durationUs);
            assertEquals(date(9) * 10000L, last.endTicks);
            RowTelemetry telemetry = RowTelemetry.decode(last.fields, true);
            assertEquals(56.5, telemetry.latitude, 0.0);
            assertEquals(37.25, telemetry.longitude, 0.0);
            assertEquals(date(9), telemetry.fixMillis, 0.001);
        }
    }

    @Test public void fullQueueWithoutCoalescibleTailAfterSuspensionRejectsAndKeepsQueuedRows() throws Exception {
        fill();
        recorder.suspended();
        send(9, "A", 1, false, date(9), false);
        rejectedRun();
        assertEquals(app.getString(R.string.spg_queue_full), failure.get().getMessage());
    }

    @Test public void queuedWriteFailureBeforeFullQueueRejectionDoesNotCloseOrConfirmAgain() throws Exception {
        syncThrough = 1;
        failBeforeWrite = 2;
        fill();
        frame(9, "B");
        assertFalse(recorder.acceptingFrames());
        File file = track(data.archive().tail().file);
        release.countDown();
        assertTrue(failed.await(10, TimeUnit.SECONDS));
        assertFalse(recorder.acceptingFrames());
        Exception error = failure.get();
        assertNotNull(error);
        assertTrue(error instanceof IOException);
        assertEquals("Simulated write failure at start of the next part", error.getMessage());
        stop();

        assertEquals(1, failures.get());
        assertEquals(1, opens.get());
        assertEquals(1, closes.get());
        assertEquals("Backlog after the failed write and the queue rejection are not replayed", 2, rowWrites.get());
        assertEquals(Collections.singletonList(date(1)), confirmations);
        assertTrue(data.archive().incomplete);
        assertEquals(1, data.archive().total);
        assertEquals(file, data.archive().tail().file);
        assertFalse(SpectrogramStorage.hasReceipt(app, file));
        assertTrue(app.getSharedPreferences("pending-aswf", Context.MODE_PRIVATE).contains(file.getName()));
        try (aswf8.AswfReader reader = aswf8.AswfReader.openLive(file.getPath())) {
            assertFalse(reader.isComplete());
            assertEquals(1, reader.rowCount());
            aswf8.Spectrum row = reader.readRow(0);
            assertEquals(1, row.session);
            assertEquals(0, row.sequence);
            assertArrayEquals(new long[]{1, 2, 0, 0}, row.counts);
            assertEquals(1000000L, row.durationUs);
            assertEquals(date(1) * 10000L, row.endTicks);
        }
    }

    @Test public void fullQueueKeepsSnapshotWithoutPredecessorAsFreshBaseline() throws Exception {
        frame(0, "A");
        assertTrue(opened.await(10, TimeUnit.SECONDS));
        File first = track(data.archive().tail().file);
        frame(1, "A");
        assertTrue(blocked.await(10, TimeUnit.SECONDS));
        for (int i = 2; i <= 7; i++) frame(i, "A");
        recorder.suspended();
        frame(10, "A");
        assertTrue(recorder.acceptingFrames());
        frame(11, "A");
        assertFalse(recorder.acceptingFrames());
        release.countDown();
        assertTrue(failed.await(10, TimeUnit.SECONDS));
        stop();

        assertEquals(1, failures.get());
        assertEquals(2, opens.get());
        assertEquals(2, closes.get());
        assertEquals(app.getString(R.string.spg_queue_full), failure.get().getMessage());
        assertComplete(first, 7, 7, 14, 7_000_000L);
        File second = track(data.archive().tail().file);
        assertNotEquals(first, second);
        assertComplete(second, 0, 0, 0, 0);
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(second.getPath())) {
            assertArrayEquals(new double[]{20, 40, 0, 0}, reader.baseline(), 0);
        }
    }

    @Test public void fullQueueRejectsNonFiniteDeviceTimeAndKeepsLastGoodFrame() throws Exception {
        fill();
        recorder.frame(sample(9, date(9), false).setSpectrumTime(Double.POSITIVE_INFINITY),
                "A", 1, false, null, 0, null, SensitivityProfile.NANO8);
        rejectedRun();
        assertEquals(app.getString(R.string.spg_queue_full), failure.get().getMessage());
        assertEquals(Collections.singletonList(date(8)), confirmations);
    }

    @Test public void fullQueueControlsRemappedLengthChangeWithinSameSourceChannelCountAndDevice() throws Exception {
        fill();
        frame(9, "A");
        assertTrue("Equal-length continuation still coalesces", recorder.acceptingFrames());
        Spectrum remapped = sample(10, date(10), false)
                .setSpectrumOnly(new long[]{20, 40, 0, 0, 0});
        assertEquals(4, remapped.getSourceChannelCount());
        assertEquals(5, remapped.getDataArray().length);
        recorder.frame(remapped, "A", 1, false, null, 0, null, SensitivityProfile.NANO8);
        assertFalse("Array length mismatch must not inherit the mergeable tail", recorder.acceptingFrames());
        release.countDown();
        assertTrue(failed.await(10, TimeUnit.SECONDS));
        stop();
        assertEquals(1, failures.get());
        assertEquals(1, closes.get());
        assertEquals(app.getString(R.string.spg_queue_full), failure.get().getMessage());
        verify(9);
    }
}
