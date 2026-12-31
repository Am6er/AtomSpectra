package org.fe57.atomspectra;

import android.content.Context;
import android.view.MotionEvent;
import androidx.test.core.app.ActivityScenario;
import android.os.SystemClock;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.*;

/** Drive the real recorder and codec, waiting for worker events rather than sleeping. */
public class SpectrogramRecordingRegressionTest {
    private final Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();
    private final AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
    private final BlockingQueue<String> events = new LinkedBlockingQueue<>();
    private final BlockingQueue<Long> confirmations = new LinkedBlockingQueue<>();
    private final AtomicBoolean full = new AtomicBoolean();
    private final List<File> ownedRecordings = new ArrayList<>();

    private void awaitTestRecording() throws Exception {
        await("opened");
        ownedRecordings.add(data.archive().tail().file);
    }

    private SpectrogramRecorder recorder;
    private volatile Exception failure;
    private static final long TIME = 1700000000000L;

    @Before public void setup() {
        data.clear();
        SpectrogramStorage.beginExport(); // Keep private files available while inspecting them.
        recorder = newRecorder();
    }

    private SpectrogramRecorder newRecorder() {
        return newRecorder(app);
    }

    private SpectrogramRecorder newRecorder(Context context) {
        return newRecorder(context, file -> full.get() ? 0 : Long.MAX_VALUE / 2);
    }

    private SpectrogramRecorder newRecorder(Context context, SpectrogramRecorder.FreeSpace space) {
        return new SpectrogramRecorder(context, new SpectrogramRecorder.Listener() {
            public void opened() { events.add("opened"); }
            public void confirmed(long timeMillis) { confirmations.add(timeMillis); }
            public void updated() { events.add("updated"); }
            public void closed() { events.add("closed"); }
            public void failed(Exception e) { failure = e; events.add("failed"); }
        }, space);
    }

    private void await(String expected) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + 10000;
        while (true) {
            long remaining = deadline - SystemClock.elapsedRealtime();
            assertTrue("Timed out waiting for " + expected, remaining > 0);
            String event = events.poll(remaining, TimeUnit.MILLISECONDS);
            assertNotNull("Timed out waiting for " + expected, event);
            if (expected.equals(event)) return;
            if ("failed".equals(event)) throw new AssertionError("Recorder failed", failure);
        }
    }

    private Spectrum sample(long a, long b, double seconds, long wall) {
        return new Spectrum(4).setSpectrum(new long[]{a, b, 0, 0})
                .setSpectrumTime(seconds).setSpectrumDate(wall).setDeviceInfo("test detector");
    }

    private void frame(Spectrum s) {
        recorder.frame(s, "test-detector", 2, false, null, 0, null, SensitivityProfile.NANO8);
    }

    private void stop() throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        recorder.shutdown(done::countDown);
        assertTrue(done.await(10, TimeUnit.SECONDS));
        recorder = null;
    }

    @After public void cleanup() throws Exception {
        try {
            if (recorder != null) stop();
        } finally {
            data.clear();
            SpectrogramStorage.endExport();
            SpectrogramTestRecordings.release(app, ownedRecordings);
        }
    }

    private List<SpectrogramArchive.Part> parts() {
        assertNotNull(data.archive());
        return data.archive().snapshot();
    }

    private void row(File file, long index, long[] counts, long duration, long end) throws Exception {
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(file.getPath())) {
            assertTrue(reader.isComplete());
            aswf8.Spectrum row = reader.readRow(index);
            assertArrayEquals(counts, row.counts);
            assertEquals(duration, row.durationUs);
            assertEquals(end * 10000L, row.endTicks);
            assertEquals(1, row.session);
            assertEquals(index, row.sequence);
        }
    }

    @Test public void failedDirectRegistrationLeavesNoPhantomInterruptedRecording() throws Exception {
        SpectrogramStorage.interrupted(app);
        String title = "Journal" + java.util.UUID.randomUUID();
        File folder = new File(app.getCacheDir(), title);
        assertTrue(folder.mkdir());
        String name = SpectrogramName.recording(title, TIME);
        File target = new File(folder, name);
        android.content.SharedPreferences journal = app.getSharedPreferences("aswf-direct", 0);
        android.content.SharedPreferences origins = app.getSharedPreferences("aswf-native", 0);
        try {
            Context unavailable = SpectrogramPublicationRetryTest.onCommit(app, "aswf-direct", () -> false);
            IOException refusal = assertThrows(IOException.class, () ->
                    SpectrogramStorage.directRecording(unavailable, folder.getPath(), title, TIME, false));
            assertEquals("Cannot register ASWF", refusal.getMessage());
            assertFalse("No ASWF header was written", SpectrogramStorage.interrupted(app).contains(target));
            assertNull(SpectrogramDirect.target(app, target));
            assertFalse(journal.contains("id/" + name));
            assertFalse(journal.contains("writing/" + name));
            assertFalse(origins.contains(name));
            // Only the test can remove its placeholder. The same name must be usable immediately.
            Files.deleteIfExists(target.toPath());
            try (SpectrogramDirect retry = SpectrogramStorage.directRecording(app, folder.getPath(), title, TIME, false)) {
                assertEquals(target, retry.file);
                assertTrue(SpectrogramDirect.interrupted(app, target));
            }
        } finally {
            assertTrue(journal.edit().remove(name).remove("id/" + name).remove("writing/" + name).commit());
            assertTrue(origins.edit().remove(name).commit());
            Files.deleteIfExists(target.toPath());
            Files.delete(folder.toPath());
        }
    }

    @Test public void closingJournalDuringEnumerationDoesNotOfferFinishedFileForRecovery() throws Exception {
        SpectrogramStorage.interrupted(app);
        String title = "Enumerate" + java.util.UUID.randomUUID();
        File folder = new File(app.getCacheDir(), title);
        assertTrue(folder.mkdir());
        String name = SpectrogramName.recording(title, TIME);
        File target = new File(folder, name);
        AtomicBoolean captured = new AtomicBoolean(), finished = new AtomicBoolean();
        try {
            try (SpectrogramDirect writer = SpectrogramStorage.directRecording(app, folder.getPath(), title, TIME, false)) {
                assertEquals(target, writer.file);
            }
            assertTrue(SpectrogramStorage.interrupted(app).contains(target));
            // A writer closes the journal after the key snapshot but before path resolution.
            Context closing = new android.content.ContextWrapper(app) {
                @Override public android.content.SharedPreferences getSharedPreferences(String store, int mode) {
                    if ("aswf-direct".equals(store) && captured.getAndSet(true) && finished.compareAndSet(false, true)) {
                        try { SpectrogramDirect.finished(app, target); }
                        catch (IOException e) { throw new AssertionError(e); }
                    }
                    return super.getSharedPreferences(store, mode);
                }
            };
            List<File> interrupted = new ArrayList<>();
            SpectrogramDirect.addInterrupted(closing, interrupted);
            assertTrue(finished.get());
            assertFalse(interrupted.contains(target));
            assertTrue(target.isFile());
            assertEquals(android.net.Uri.fromFile(target), SpectrogramDirect.target(app, target));
        } finally {
            app.getSharedPreferences("aswf-direct", 0).edit().remove(name)
                    .remove("id/" + name).remove("writing/" + name).apply();
            app.getSharedPreferences("aswf-native", 0).edit().remove(name).apply();
            Files.deleteIfExists(target.toPath());
            Files.delete(folder.toPath());
        }
    }

    @Test public void failedDirectNameReservationDoesNotRenamePrivateFallback() throws Exception {
        SpectrogramStorage.interrupted(app);
        String title = "Reservation" + java.util.UUID.randomUUID();
        String name = SpectrogramName.recording(title, TIME);
        android.content.SharedPreferences origins = app.getSharedPreferences("aswf-native", 0);
        File folder = new File(app.getCacheDir(), title);
        assertTrue(folder.mkdir());
        File fallback = null;
        try {
            Context unavailable = SpectrogramPublicationRetryTest.onCommit(app, "aswf-native", () -> false);
            IOException refusal = assertThrows(IOException.class, () ->
                    SpectrogramStorage.directRecording(unavailable, folder.getPath(), title, TIME, false));
            assertEquals("Cannot reserve ASWF file name", refusal.getMessage());
            assertFalse(new File(folder, name).exists());
            fallback = SpectrogramStorage.newRecording(app, title, TIME);
            assertEquals(name, fallback.getName());
        } finally {
            android.content.SharedPreferences.Editor restore = origins.edit().remove(name);
            if (fallback != null) restore.remove(fallback.getName());
            assertTrue(restore.commit());
            Files.delete(folder.toPath());
        }
    }

    @Test public void failedFirstReservationPublishesExactlyOneCompleteFallbackRecording() throws Exception {
        stop();
        SpectrogramStorage.interrupted(app);
        String title = "Fallback" + java.util.UUID.randomUUID();
        File folder = new File(app.getCacheDir(), title);
        assertTrue(folder.mkdir());
        android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String directory = Constants.CONFIG.CONF_DIRECTORY_SELECTED;
        String oldDirectory = prefs.getString(directory, null);
        String oldTitle = prefs.getString(SpectrogramName.PREFERENCE, null);
        AtomicBoolean rejected = new AtomicBoolean();
        File working = new File(folder, SpectrogramName.recording(title, TIME));
        File local = null;
        try {
            assertTrue(prefs.edit().putString(directory, folder.getPath())
                    .putString(SpectrogramName.PREFERENCE, title).commit());
            recorder = newRecorder(SpectrogramPublicationRetryTest.onCommit(app, "aswf-native",
                    () -> rejected.getAndSet(true)));
            frame(sample(10, 20, 10, TIME));
            await("opened");
            local = parts().get(0).file;
            assertTrue(rejected.get());
            assertNotEquals(working, local);
            assertEquals(working.getName(), local.getName());
            assertNull(SpectrogramDirect.target(app, local));
            frame(sample(14, 27, 12, TIME + 2000));
            await("updated");
            stop();
            assertNull(failure);
            long deadline = SystemClock.elapsedRealtime() + 10000;
            while (!SpectrogramStorage.hasReceipt(app, local) && SystemClock.elapsedRealtime() < deadline)
                SystemClock.sleep(10);
            assertTrue(SpectrogramStorage.hasReceipt(app, local));
            assertArrayEquals(new String[]{working.getName()}, folder.list());
            assertArrayEquals(Files.readAllBytes(local.toPath()), Files.readAllBytes(working.toPath()));
            row(working, 0, new long[]{4, 7, 0, 0}, 2_000_000L, TIME + 2000);
            assertEquals(Long.valueOf(TIME + 2000), confirmations.poll());
            assertTrue(confirmations.isEmpty());
        } finally {
            if (recorder != null) stop();
            data.clear();
            assertTrue(prefs.edit().putString(directory, oldDirectory)
                    .putString(SpectrogramName.PREFERENCE, oldTitle).commit());
            if (local != null) {
                String series = SpectrogramCatalog.id(app, local);
                if (series != null) app.getSharedPreferences("aswf-series", 0).edit().remove(series).apply();
                for (String store : new String[]{"pending-aswf", "published-aswf", "live-aswf-documents", "aswf-native"})
                    app.getSharedPreferences(store, 0).edit().remove(local.getName()).apply();
                Files.deleteIfExists(local.toPath());
            }
            Files.deleteIfExists(working.toPath());
            Files.delete(folder.toPath());
        }
    }

    @Test public void failedDirectCloseJournalReportsOnceWithoutLosingCompleteFile() throws Exception {
        directCloseFailure(false);
    }

    @Test public void failedDirectCloseJournalKeepsInvalidFrameAsPrimaryFailure() throws Exception {
        directCloseFailure(true);
    }

    private void directCloseFailure(boolean invalidFrame) throws Exception {
        stop();
        SpectrogramStorage.interrupted(app);
        String title = "Close" + java.util.UUID.randomUUID();
        File folder = new File(app.getCacheDir(), title);
        assertTrue(folder.mkdir());
        android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String directory = Constants.CONFIG.CONF_DIRECTORY_SELECTED;
        String oldDirectory = prefs.getString(directory, null);
        String oldTitle = prefs.getString(SpectrogramName.PREFERENCE, null);
        java.util.concurrent.atomic.AtomicInteger commits = new java.util.concurrent.atomic.AtomicInteger();
        File target = new File(folder, SpectrogramName.recording(title, TIME));
        try {
            assertTrue(prefs.edit().putString(directory, folder.getPath())
                    .putString(SpectrogramName.PREFERENCE, title).commit());
            recorder = newRecorder(SpectrogramPublicationRetryTest.onCommit(app, "aswf-direct",
                    () -> commits.incrementAndGet() != 2));
            frame(sample(10, 20, 10, TIME));
            await("opened");
            assertEquals(target, parts().get(0).file);
            frame(sample(14, 27, 12, TIME + 2000));
            await("updated");
            if (invalidFrame) frame(sample(-1, 28, 13, TIME + 3000));
            stop();
            assertEquals(2, commits.get());
            assertEquals("closed", events.poll());
            assertEquals("failed", events.poll());
            assertTrue(events.isEmpty());
            assertNotNull(failure);
            if (invalidFrame) {
                assertEquals("Negative device count", failure.getMessage());
                assertEquals(1, failure.getSuppressed().length);
                assertEquals("Cannot close recording journal", failure.getSuppressed()[0].getMessage());
            } else assertEquals("Cannot close recording journal", failure.getMessage());
            assertEquals(Long.valueOf(TIME + 2000), confirmations.poll());
            assertTrue(confirmations.isEmpty());
            row(target, 0, new long[]{4, 7, 0, 0}, 2_000_000L, TIME + 2000);
            try (SpectrogramDirect retry = SpectrogramDirect.acquire(app, target,
                    android.net.Uri.fromFile(target), false)) {
                assertEquals(target, retry.file);
            }
        } finally {
            if (recorder != null) stop();
            data.clear();
            assertTrue(prefs.edit().putString(directory, oldDirectory)
                    .putString(SpectrogramName.PREFERENCE, oldTitle).commit());
            String series = SpectrogramCatalog.id(app, target);
            if (series != null) app.getSharedPreferences("aswf-series", 0).edit().remove(series).apply();
            String name = target.getName();
            app.getSharedPreferences("aswf-direct", 0).edit().remove(name)
                    .remove("id/" + name).remove("writing/" + name).apply();
            app.getSharedPreferences("aswf-native", 0).edit().remove(name).apply();
            Files.deleteIfExists(target.toPath());
            Files.delete(folder.toPath());
        }
    }

    @Test public void pauseAndRejectedCommandKeepBothPartsInOneView() throws Exception {
        frame(sample(10, 20, 10, TIME));
        await("opened");
        frame(sample(13, 25, 12, TIME + 2000));
        await("updated");
        recorder.boundary(false, true);
        await("closed");
        recorder.commandFailed(); // No new frame was accepted after the pause.
        frame(sample(20, 30, 20, TIME + 10000));
        await("opened");
        frame(sample(24, 37, 22, TIME + 12000));
        await("updated");
        stop();
        assertNull(failure);
        List<SpectrogramArchive.Part> parts = parts();
        assertEquals(2, parts.size());
        assertEquals(2, data.archive().total);
        assertEquals(parts.get(0).file, SpectrogramCatalog.files(app,
                SpectrogramCatalog.id(app, parts.get(0).file)).get(0));
        assertNotEquals(SpectrogramCatalog.id(app, parts.get(0).file),
                SpectrogramCatalog.id(app, parts.get(1).file));
        row(parts.get(0).file, 0, new long[]{3, 5, 0, 0}, 2000000, TIME + 2000);
        row(parts.get(1).file, 0, new long[]{4, 7, 0, 0}, 2000000, TIME + 12000);
        assertEquals(2, data.archive().range(0, 1).ranges.size());
    }

    @Test public void clockRollbackPreservesDeltaAndMarksGap() throws Exception {
        frame(sample(10, 20, 10, TIME));
        await("opened");
        frame(sample(13, 25, 12, TIME + 2000));
        await("updated");
        frame(sample(17, 26, 14, TIME - 2000));
        await("opened");
        await("updated");
        stop();
        assertNull(failure);
        List<SpectrogramArchive.Part> parts = parts();
        assertEquals(2, parts.size());
        row(parts.get(0).file, 0, new long[]{3, 5, 0, 0}, 2000000, TIME + 2000);
        row(parts.get(1).file, 0, new long[]{4, 1, 0, 0}, 2000000, TIME - 2000);
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(parts.get(1).file.getPath())) {
            assertTrue(reader.metadata().getJSONObject("original").getBoolean("gap_before"));
            assertEquals("12000000", reader.metadata().getString("base_us"));
        }
    }

    @Test public void fullDiskOnFinalFlushCompletesPreviouslyWrittenPrefixOnce() throws Exception {
        frame(sample(10, 20, 10, TIME));
        await("opened");
        frame(sample(13, 25, 12, TIME + 2000));
        await("updated");
        frame(sample(14, 26, 13, TIME + 3000));
        full.set(true);
        recorder.boundary(false, true);
        await("closed");
        await("failed");
        stop();
        assertNotNull(failure);
        File file = parts().get(0).file;
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(file.getPath())) {
            assertTrue(reader.isComplete());
            assertEquals(1, reader.rowCount());
        }
        row(file, 0, new long[]{3, 5, 0, 0}, 2000000, TIME + 2000);
        assertTrue("Duplicate failure", !events.contains("failed"));
    }

    @Test public void invalidFrameFlushesOnlyLastValidSnapshot() throws Exception {
        frame(sample(10, 20, 10, TIME));
        await("opened");
        frame(sample(13, 25, 12, TIME + 2000));
        await("updated");
        frame(sample(14, 26, 13, TIME + 3000));
        frame(sample(-1, 27, 14, TIME + 4000));
        await("failed");
        stop();
        assertNotNull(failure);
        File file = parts().get(0).file;
        row(file, 1, new long[]{1, 1, 0, 0}, 1000000, TIME + 3000);
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(file.getPath())) {
            assertEquals(2, reader.rowCount());
        }
    }

    @Test public void repeatedPauseKeepsJoinWhilePlainBoundaryDropsPausedTail() throws Exception {
        frame(sample(10, 20, 10, TIME));
        await("opened");
        frame(sample(13, 25, 12, TIME + 2000));
        await("updated");
        recorder.boundary(false, true);
        await("closed");
        // A repeated pause with no queued frame must not erase the join selected by the first pause.
        recorder.boundary(false, true);
        frame(sample(20, 30, 20, TIME + 10000));
        await("opened");
        frame(sample(24, 37, 22, TIME + 12000));
        await("updated");
        recorder.boundary(false, true);
        await("closed");
        List<SpectrogramArchive.Part> joined = parts();
        assertEquals(2, joined.size());
        assertEquals(2, data.archive().total);
        assertEquals(2, data.archive().range(0, 1).ranges.size());
        row(joined.get(0).file, 0, new long[]{3, 5, 0, 0}, 2000000, TIME + 2000);
        row(joined.get(1).file, 0, new long[]{4, 7, 0, 0}, 2000000, TIME + 12000);

        // A non-pause boundary must discard the stale pause tail.
        recorder.boundary(false);
        frame(sample(30, 40, 30, TIME + 20000));
        await("opened");
        frame(sample(34, 47, 32, TIME + 22000));
        await("updated");
        stop();
        assertNull(failure);
        List<SpectrogramArchive.Part> fresh = parts();
        assertEquals(1, fresh.size());
        assertNotEquals(joined.get(1).file, fresh.get(0).file);
        assertEquals(1, data.archive().total);
        row(fresh.get(0).file, 0, new long[]{4, 7, 0, 0}, 2000000, TIME + 22000);
    }

    private void assertInvalidFrameLeavesPriorPrefixIntact(Spectrum invalid) throws Exception {
        frame(sample(10, 20, 10, TIME));
        await("opened");
        frame(sample(13, 25, 12, TIME + 2000));
        await("updated");
        frame(sample(14, 26, 13, TIME + 3000));
        frame(invalid);
        await("failed");
        assertTrue(failure instanceof IOException);
        stop();
        List<SpectrogramArchive.Part> recorded = parts();
        assertEquals(1, recorded.size());
        File file = recorded.get(0).file;
        row(file, 0, new long[]{3, 5, 0, 0}, 2000000, TIME + 2000);
        row(file, 1, new long[]{1, 1, 0, 0}, 1000000, TIME + 3000);
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(file.getPath())) {
            assertTrue(reader.isComplete());
            assertEquals(4, reader.channels());
            assertEquals(2, reader.rowCount());
        }
        data.clear();
        events.clear();
        confirmations.clear();
        failure = null;
        recorder = newRecorder();
    }

    @Test public void invalidFrameBoundsAndIntervalsPreservePriorPrefix() throws Exception {
        recorder.frame(sample(700, 700, 1, TIME - 2000), "test-detector", 0, false,
                null, 0, null, SensitivityProfile.NANO8);
        recorder.frame(sample(700, 700, 1, TIME - 2000), "test-detector", -2, false,
                null, 0, null, SensitivityProfile.NANO8);
        assertInvalidFrameLeavesPriorPrefixIntact(
                sample(20, 30, 20, TIME + 10000).setSourceChannelCount(5));
        assertInvalidFrameLeavesPriorPrefixIntact(
                sample(20, 30, 20, TIME + 10000).setSpectrumTime(-1));
        assertInvalidFrameLeavesPriorPrefixIntact(
                sample(20, 30, 20, TIME + 10000).setSpectrumTime(Double.NaN));
        assertInvalidFrameLeavesPriorPrefixIntact(
                sample(20, 30, 20, TIME + 10000).setSpectrumTime(Long.MAX_VALUE / 1000000.0));
        assertInvalidFrameLeavesPriorPrefixIntact(
                sample(20, 30, 20, Long.MAX_VALUE / 10000 + 1));
        assertInvalidFrameLeavesPriorPrefixIntact(
                sample(20, 30, 20, Long.MIN_VALUE / 10000 - 1));
    }

    @Test public void discontinuitiesBoundPreviousPartsAndKeepChannelMetadata() throws Exception {
        frame(sample(10, 20, 10, TIME));
        await("opened");
        frame(sample(13, 25, 12, TIME + 2000));
        await("updated");

        frame(sample(30, 40, 30, TIME + 20000).setDeviceInfo("replacement detector"));
        await("opened");
        frame(sample(34, 47, 32, TIME + 22000).setDeviceInfo("replacement detector"));
        await("updated");

        Spectrum recalibrated = sample(50, 60, 50, TIME + 40000).setDeviceInfo("replacement detector");
        double[] coefficients = recalibrated.getSpectrumCalibration().getCoeffArray();
        coefficients[0] += 0.125;
        recalibrated.getSpectrumCalibration().Calculate(coefficients);
        frame(recalibrated);
        await("opened");
        Spectrum recalibratedNext = sample(54, 67, 52, TIME + 42000).setDeviceInfo("replacement detector");
        double[] nextCoefficients = recalibratedNext.getSpectrumCalibration().getCoeffArray();
        nextCoefficients[0] += 0.125;
        recalibratedNext.getSpectrumCalibration().Calculate(nextCoefficients);
        frame(recalibratedNext);
        await("updated");

        frame(new Spectrum(6).setSpectrum(new long[]{70, 80, 0, 0, 0, 0})
                .setSpectrumTime(70).setSpectrumDate(TIME + 60000).setDeviceInfo("replacement detector"));
        await("opened");
        frame(new Spectrum(6).setSpectrum(new long[]{74, 87, 0, 0, 0, 0})
                .setSpectrumTime(72).setSpectrumDate(TIME + 62000).setDeviceInfo("replacement detector"));
        await("updated");

        frame(new Spectrum(6).setSpectrum(new long[]{90, 90, 0, 0, 0, 0})
                .setSpectrumTime(71).setSpectrumDate(TIME + 80000).setDeviceInfo("replacement detector"));
        await("opened");
        frame(new Spectrum(6).setSpectrum(new long[]{94, 97, 0, 0, 0, 0})
                .setSpectrumTime(73).setSpectrumDate(TIME + 82000).setDeviceInfo("replacement detector"));
        await("updated");
        stop();
        assertNull(failure);
        List<SpectrogramArchive.Part> recorded = parts();
        assertEquals(5, recorded.size());
        row(recorded.get(0).file, 0, new long[]{3, 5, 0, 0}, 2000000, TIME + 2000);
        row(recorded.get(1).file, 0, new long[]{4, 7, 0, 0}, 2000000, TIME + 22000);
        row(recorded.get(2).file, 0, new long[]{4, 7, 0, 0}, 2000000, TIME + 42000);
        row(recorded.get(3).file, 0, new long[]{4, 7, 0, 0, 0, 0}, 2000000, TIME + 62000);
        row(recorded.get(4).file, 0, new long[]{4, 7, 0, 0, 0, 0}, 2000000, TIME + 82000);
        for (int i = 0; i < recorded.size(); i++) {
            try (aswf8.AswfReader reader = aswf8.AswfReader.open(recorded.get(i).file.getPath())) {
                assertTrue(reader.isComplete());
                assertEquals(i == 3 || i == 4 ? 6 : 4, reader.channels());
                assertEquals(i > 0, reader.metadata().getJSONObject("original").getBoolean("gap_before"));
            }
        }
    }

    @Test public void diskExhaustionDuringAppendKeepsCompletedPrefixReadable() throws Exception {
        frame(sample(10, 20, 10, TIME));
        await("opened");
        frame(sample(13, 25, 12, TIME + 2000));
        await("updated");
        File file = parts().get(0).file;
        full.set(true);
        frame(sample(17, 26, 14, TIME + 4000));
        await("failed");
        assertTrue(failure instanceof IOException);
        stop();
        List<SpectrogramArchive.Part> recorded = parts();
        assertEquals(1, recorded.size());
        assertEquals(file, recorded.get(0).file);
        row(file, 0, new long[]{3, 5, 0, 0}, 2000000, TIME + 2000);
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(file.getPath())) {
            assertTrue(reader.isComplete());
            assertEquals(4, reader.channels());
            assertEquals(1, reader.rowCount());
            assertArrayEquals(new double[]{10, 20, 0, 0}, reader.baseline(), 0);
        }
        assertFalse("Duplicate failure", events.contains("failed"));
    }

    private void ageClock(String field, long millis) throws Exception {
        java.lang.reflect.Field clock = SpectrogramRecorder.class.getDeclaredField(field);
        clock.setAccessible(true);
        clock.setLong(recorder, SystemClock.elapsedRealtime() - millis);
    }

    @Test public void temporaryFileGrowthDoesNotTurnIntoANegativeWriteRate() throws Exception {
        stop();
        java.util.concurrent.atomic.AtomicLong prefix = new java.util.concurrent.atomic.AtomicLong();
        recorder = newRecorder(app, file -> {
            // The space query happens between measuring length and writing the next row.
            long length = prefix.getAndSet(0);
            if (length != 0) {
                try (java.io.RandomAccessFile handle = new java.io.RandomAccessFile(file, "rw")) {
                    handle.setLength(length);
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                }
            }
            return Long.MAX_VALUE / 2;
        });
        frame(sample(10, 20, 10, TIME));
        awaitTestRecording();
        File file = parts().get(0).file;
        prefix.set(file.length());
        try (java.io.RandomAccessFile handle = new java.io.RandomAccessFile(file, "rw")) {
            handle.setLength(prefix.get() + 65536);
        }
        ageClock("lastSizeTime", 1500);
        frame(sample(13, 25, 12, TIME + 2000));
        await("updated");
        java.lang.reflect.Field rate = SpectrogramRecorder.class.getDeclaredField("bytesPerSecond");
        rate.setAccessible(true);
        double initial = rate.getDouble(recorder);
        assertTrue(initial > 0);
        assertEquals(0, prefix.get());
        ageClock("lastSizeTime", 1500);
        frame(sample(17, 26, 14, TIME + 4000));
        await("updated");
        assertEquals(initial, rate.getDouble(recorder), 0);
        stop();
        assertNull(failure);
        row(file, 0, new long[]{3, 5, 0, 0}, 2000000, TIME + 2000);
        row(file, 1, new long[]{4, 1, 0, 0}, 2000000, TIME + 4000);
    }

    @Test public void automaticCheckpointConfirmsBoundaryOnceEvenWhenEarlySyncIsDue() throws Exception {
        frame(sample(10, 20, 10, TIME));
        awaitTestRecording();
        File file = parts().get(0).file;
        for (int i = 1; i <= 256; i++) {
            if (i == 256) ageClock("lastSyncTime", 300001);
            frame(sample(10 + i, 20 + 2 * i, 10 + 2 * i, TIME + i * 2000L));
            await("updated");
            if (i < 256) assertTrue(confirmations.isEmpty());
        }
        assertEquals(Long.valueOf(TIME + 512000), confirmations.poll());
        try (aswf8.AswfReader reader = aswf8.AswfReader.openLive(file.getPath())) {
            assertEquals(256, reader.confirmedRowCount());
            assertFalse(reader.isComplete());
        }
        stop();
        assertNull(failure);
        assertTrue(confirmations.isEmpty());
        row(file, 255, new long[]{1, 2, 0, 0}, 2000000, TIME + 512000);
    }

    @Test public void observedWriteRateStopsBeforeReserveIsExhausted() throws Exception {
        stop();
        long reserve = 8L * 1024 * 1024 + 8L * 4;
        recorder = newRecorder(app, file -> full.get() ? reserve + 1 : Long.MAX_VALUE / 2);
        frame(sample(10, 20, 10, TIME));
        awaitTestRecording();
        frame(sample(13, 25, 12, TIME + 2000));
        await("updated");
        File file = parts().get(0).file;
        ageClock("lastSizeTime", 1500);
        full.set(true);
        frame(sample(17, 26, 14, TIME + 4000));
        await("failed");
        assertTrue(failure instanceof IOException);
        stop();
        assertEquals(Long.valueOf(TIME + 2000), confirmations.poll());
        assertTrue(confirmations.isEmpty());
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(file.getPath())) {
            assertTrue(reader.isComplete());
            assertEquals(1, reader.rowCount());
        }
        row(file, 0, new long[]{3, 5, 0, 0}, 2000000, TIME + 2000);
    }

    @Test public void earlySyncConfirmsOnlyWrittenRowsAndDoesNotConfirmEveryFollowingFrame() throws Exception {
        android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String key = SpectrogramRecorder.EARLY_SYNC;
        boolean present = prefs.contains(key), prior = prefs.getBoolean(key, false);
        try {
            prefs.edit().putBoolean(key, false).apply();
            frame(sample(10, 20, 10, TIME));
            await("opened");
            // No frame is in flight. Move only the elapsed-time baselines, avoiding a five-minute sleep.
            ageClock("lastSyncTime", 300001);
            for (int i = 1; i <= 3; i++) {
                if (i == 2) prefs.edit().putBoolean(key, true).apply();
                ageClock("lastSizeTime", 1500);
                frame(sample(10 + 3 * i, 20 + 4 * i, 10 + 2 * i, TIME + i * 2000L));
                await("updated");
                if (i == 2) assertEquals(Long.valueOf(TIME + 4000), confirmations.poll());
                assertTrue(confirmations.isEmpty());
                try (aswf8.AswfReader reader = aswf8.AswfReader.openLive(parts().get(0).file.getPath())) {
                    assertEquals(i, reader.rowCount());
                    assertEquals(i < 2 ? 0 : 2, reader.confirmedRowCount());
                    assertFalse(reader.isComplete());
                    assertArrayEquals(new long[]{3, 4, 0, 0}, reader.readRow(i - 1).counts);
                }
            }
            stop();
            assertEquals(Long.valueOf(TIME + 6000), confirmations.poll());
            assertTrue(confirmations.isEmpty());
            assertNull(failure);
            row(parts().get(0).file, 2, new long[]{3, 4, 0, 0}, 2000000, TIME + 6000);
        } finally {
            if (present) prefs.edit().putBoolean(key, prior).apply();
            else prefs.edit().remove(key).apply();
        }
    }

    @Test public void counterResetAndDeviceChangeStartFreshBaselinesWithoutCrossDeviceDeltas() throws Exception {
        frame(sample(10, 20, 10, TIME));
        await("opened");
        frame(sample(13, 25, 12, TIME + 2000));
        await("updated");
        File first = parts().get(0).file;
        frame(sample(1, 2, 1, TIME + 3000));
        await("closed");
        await("opened");
        frame(sample(4, 8, 3, TIME + 5000));
        await("updated");
        assertEquals(2, parts().size());
        File second = parts().get(1).file;
        assertNotEquals(first, second);
        recorder.frame(sample(30, 50, 20, TIME + 6000), "different", 2, false,
                null, 0, null, SensitivityProfile.NANO8);
        await("closed");
        await("opened");
        recorder.frame(sample(37, 61, 22, TIME + 8000), "different", 2, false,
                null, 0, null, SensitivityProfile.NANO8);
        await("updated");
        stop();
        assertNull(failure);
        assertEquals(1, parts().size());
        File third = parts().get(0).file;
        assertNotEquals(SpectrogramCatalog.id(app, second), SpectrogramCatalog.id(app, third));
        row(first, 0, new long[]{3, 5, 0, 0}, 2000000, TIME + 2000);
        row(second, 0, new long[]{3, 6, 0, 0}, 2000000, TIME + 5000);
        row(third, 0, new long[]{7, 11, 0, 0}, 2000000, TIME + 8000);
        assertTrue(SpectrogramRecovery.sameDevice(third, "different"));
        assertFalse(SpectrogramRecovery.sameDevice(third, "test-detector"));
    }

    @Test public void wrongDeviceCannotResumeOrReplaceARecordingAndLateLeaseIsReleased() throws Exception {
        frame(sample(10, 20, 10, TIME));
        await("opened");
        Spectrum last = sample(13, 25, 12, TIME + 2000);
        frame(last);
        await("updated");
        SpectrogramRecorder stopped = recorder;
        stop();
        File original = parts().get(0).file;
        SpectrogramStorage.ReadLease lease = new SpectrogramStorage.ReadLease(
                java.util.Collections.singletonList(original));
        try {
            stopped.requestResume(original, lease);
            java.lang.reflect.Field closed = lease.getClass().getDeclaredField("closed");
            closed.setAccessible(true);
            assertTrue(closed.getBoolean(lease));
        } finally { lease.close(); }
        String id = SpectrogramCatalog.id(app, original);
        recorder = newRecorder();
        recorder.requestResume(original);
        recorder.frame(last, "foreign", 2, false, null, 0, null, SensitivityProfile.NANO8);
        await("failed");
        assertTrue(failure instanceof java.io.IOException);
        assertEquals(app.getString(R.string.spg_resume_unavailable), failure.getMessage());
        stop();
        assertEquals(id, SpectrogramCatalog.id(app, original));
        assertEquals(java.util.Collections.singletonList(original), SpectrogramCatalog.files(app, id));
        assertEquals(original, parts().get(0).file);
        row(original, 0, new long[]{3, 5, 0, 0}, 2000000, TIME + 2000);
    }

    @Test public void resumeUsesTheVerifiedCopyForConfirmationIfTheOriginalBecomesUnavailable() throws Exception {
        frame(sample(10, 20, 10, TIME));
        await("opened");
        frame(sample(13, 25, 12, TIME + 2000));
        await("updated");
        stop();
        File original = parts().get(0).file;
        String id = SpectrogramCatalog.id(app, original);
        File offline = new File(original.getParentFile(), original.getName() + ".offline");
        byte[] before = Files.readAllBytes(original.toPath());
        assertEquals(Long.valueOf(TIME + 2000), confirmations.poll());
        events.clear();
        try {
            Context racing = SpectrogramPublicationRetryTest.onCommit(app, "aswf-series", () -> {
                if (!offline.exists()) Files.move(original.toPath(), offline.toPath());
                return true;
            });
            recorder = newRecorder(racing);
            recorder.requestResume(original);
            frame(sample(13, 25, 12, TIME + 10000));
            await("opened");
            frame(sample(17, 26, 14, TIME + 12000));
            await("updated");
            stop();
            assertTrue(offline.isFile());
            assertFalse(original.exists());
            assertNull(failure);
            assertEquals(Long.valueOf(TIME + 2000), confirmations.poll());
            assertEquals(Long.valueOf(TIME + 12000), confirmations.poll());
            assertTrue(confirmations.isEmpty());
            File resumed = parts().get(0).file;
            assertNotEquals(original, resumed);
            assertEquals(java.util.Collections.singletonList(resumed), SpectrogramCatalog.files(app, id));
            row(resumed, 0, new long[]{3, 5, 0, 0}, 2000000, TIME + 2000);
            row(resumed, 1, new long[]{4, 1, 0, 0}, 2000000, TIME + 12000);
            assertArrayEquals(before, Files.readAllBytes(offline.toPath()));
        } finally {
            if (recorder != null) stop();
            if (offline.exists()) Files.move(offline.toPath(), original.toPath());
        }
    }

    @Test public void resumeWithoutNewRowsKeepsLastConfirmedRowTime() throws Exception {
        frame(sample(10, 20, 10, TIME));
        await("opened");
        frame(sample(13, 25, 12, TIME + 2000));
        await("updated");
        frame(sample(17, 26, 14, TIME + 4000));
        await("updated");
        stop();
        File original = parts().get(0).file;
        assertEquals(Long.valueOf(TIME + 4000), confirmations.poll());
        assertTrue(confirmations.isEmpty());
        assertEquals("closed", events.poll());
        assertTrue(events.isEmpty());

        recorder = newRecorder();
        recorder.requestResume(original);
        // Same accumulation, later wall clock. No measurement was added on resume.
        frame(sample(17, 26, 14, TIME + 20000));
        assertEquals("opened", events.poll(10, TimeUnit.SECONDS));
        assertEquals(Long.valueOf(TIME + 4000), confirmations.poll(10, TimeUnit.SECONDS));
        stop();
        assertEquals("closed", events.poll());
        assertTrue(events.isEmpty());
        assertNull(failure);
        File resumed = parts().get(0).file;
        assertNotEquals(original, resumed);
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(resumed.getPath())) {
            assertTrue(reader.isComplete());
            assertEquals(2, reader.rowCount());
            assertEquals((TIME + 4000) * 10000L, reader.readRow(1).endTicks);
            assertEquals((TIME + 2000) * 10000L, reader.readRow(0).endTicks);
        }
        assertNull("Close must not report the reconnect time as a new row", confirmations.poll());
    }

    @Test public void exactResumeAppendsToRecoveredCopyWithoutChangingOriginal() throws Exception {
        frame(sample(10, 20, 10, TIME));
        await("opened");
        Spectrum last = sample(13, 25, 12, TIME + 2000);
        frame(last);
        await("updated");
        stop();
        File original = parts().get(0).file;
        assertTrue(SpectrogramRecovery.matches(original, "test-detector", last));
        assertFalse(SpectrogramRecovery.matches(original, "another-detector", last));

        assertEquals(Long.valueOf(TIME + 2000), confirmations.poll());
        assertTrue(confirmations.isEmpty());
        recorder = newRecorder();
        recorder.requestResume(original);
        frame(last);
        await("opened");
        assertEquals(Long.valueOf(TIME + 2000), confirmations.poll(10, TimeUnit.SECONDS));
        frame(sample(17, 26, 14, TIME + 4000));
        await("updated");
        stop();
        assertNull(failure);
        assertEquals(Long.valueOf(TIME + 4000), confirmations.poll());
        assertTrue(confirmations.isEmpty());
        File recovered = parts().get(0).file;
        assertNotEquals(original, recovered);
        row(original, 0, new long[]{3, 5, 0, 0}, 2000000, TIME + 2000);
        row(recovered, 0, new long[]{3, 5, 0, 0}, 2000000, TIME + 2000);
        row(recovered, 1, new long[]{4, 1, 0, 0}, 2000000, TIME + 4000);
        assertTrue(SpectrogramRecovery.matches(recovered, "test-detector",
                sample(17, 26, 14, TIME + 4000)));
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(original.getPath())) {
            assertEquals(1, reader.rowCount());
        }
    }

    private File mismatchedRecording(int initialSequence, double[] inline) throws Exception {
        return identityRecording(1, initialSequence, inline);
    }

    private File identityRecording(int session, int initialSequence, double[] inline) throws Exception {
        return identityRecording(session, initialSequence, inline, false);
    }

    private File identityRecording(int session, int initialSequence, double[] inline, boolean single) throws Exception {
        return identityRecording(session, initialSequence, inline, single, true);
    }

    private File identityRecording(int session, int initialSequence, double[] inline, boolean single,
                                   boolean complete) throws Exception {
        return identityRecording(session, initialSequence, inline, single, complete, false);
    }

    private File identityRecording(int session, int initialSequence, double[] inline, boolean single,
                                   boolean complete, boolean mergeRows) throws Exception {
        Spectrum template = sample(10, 20, 10, TIME);
        JSONArray calibration = new JSONArray();
        for (double value : template.getSpectrumCalibration().getCoeffArray()) calibration.put(value);
        JSONObject metadata = new JSONObject()
                .put("kind", "segment").put("source", "native")
                .put("base_us", Long.toString(10000000L))
                .put("model", template.getDeviceInfo()).put("title", "identity fixture")
                .put("original", new JSONObject()
                        .put("device_id", "test-detector")
                        .put("dose_source", "Atom Spectra non-compensated delta")
                        .put("gap_before", false))
                .put("calibration", calibration);
        File file = SpectrogramStorage.newRecording(app, "identity", TIME);
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(
                file.getPath(), metadata, 4, new long[]{10, 20, 0, 0})) {
            long duration = mergeRows ? 3000 : 2000;
            long[] counts = mergeRows ? new long[]{4, 6, 0, 0} : new long[]{3, 5, 0, 0};
            writer.write(aswf8.Spectrum.of((TIME + duration) * 10000L, duration * 1000L, session, initialSequence,
                    inline == null ? 0 : 255, counts, inline, null));
            if (!single)
                writer.write(aswf8.Spectrum.of((TIME + 3000) * 10000L, 1000000L, session, initialSequence + 1, 0,
                        new long[]{1, 1, 0, 0}, null, null));
            if (complete) writer.complete();
        }
        SpectrogramCatalog.register(app, file, java.util.UUID.randomUUID().toString());
        return file;
    }

    @Test public void recoveryRejectsStageReplacedBetweenValidationAndWriterOpen() throws Exception {
        stop();
        checkRecoverySwap(1, 1, true);
        checkRecoverySwap(2, 0, false);
        checkRecoverySwap(1, 7, false);
    }

    @Test public void recoveryRechecksTheClosedCopyBeforeReturningIt() throws Exception {
        stop();
        checkRecoverySwap(1, 0, false, true, false);
        checkRecoverySwap(1, 1, true, true, true);
        checkRecoverySwap(2, 0, false, true, true);
        checkRecoverySwap(1, 7, false, true, true);
    }

    private void checkRecoverySwap(int session, int sequence, boolean single) throws Exception {
        checkRecoverySwap(session, sequence, single, false, true);
    }

    private void checkRecoverySwap(int session, int sequence, boolean single,
                                   boolean afterClose, boolean complete) throws Exception {
        File original = identityRecording(1, 0, null);
        File alternate = identityRecording(session, sequence, null, single, complete);
        android.content.SharedPreferences origins = app.getSharedPreferences("aswf-native", 0);
        String originalSeries = SpectrogramCatalog.id(app, original);
        String otherSeries = SpectrogramCatalog.id(app, alternate);
        Map<String, ?> before = origins.getAll();
        byte[] bytes = Files.readAllBytes(original.toPath());
        File[] swapped = {null};
        try {
            SpectrogramRecovery.Info changed = SpectrogramRecovery.inspect(alternate);
            // Change exactly one field, leaving the other checks satisfied.
            assertEquals(complete, changed.complete);
            assertEquals(1, (changed.complete ? 0 : 1) + (changed.visibleRows == 2 ? 0 : 1)
                    + (changed.session == 1 ? 0 : 1) + (changed.sequence == 1 ? 0 : 1));
            Spectrum current = new Spectrum(sample(14, 26, 13, TIME + 3000)) {
                @Override public double getSpectrumTime() {
                    // matches() has read all rows and still holds the original descriptor.
                    if (swapped[0] == null) {
                        java.util.Set<String> added = new java.util.HashSet<>(origins.getAll().keySet());
                        added.removeAll(before.keySet());
                        assertEquals(1, added.size());
                        File stage = new File(original.getParentFile(),
                                added.iterator().next() + SpectrogramCatalog.STAGING);
                        assertTrue(stage.isFile());
                        if (!afterClose) assertTrue(alternate.renameTo(stage));
                        swapped[0] = stage;
                    }
                    return super.getSpectrumTime();
                }
            };
            // The final inspect resolves the path via the direct journal after closing
            // the writer. Replace only this test's stage at that lookup, on this thread.
            Thread owner = Thread.currentThread();
            java.lang.reflect.Field field = SpectrogramDirect.class.getDeclaredField("application");
            field.setAccessible(true);
            Object previous = field.get(null);
            AtomicBoolean replaced = new AtomicBoolean();
            android.app.Application observer = new android.app.Application() {
                { attachBaseContext(app); }
                @Override public android.content.SharedPreferences getSharedPreferences(String name, int mode) {
                    if (Thread.currentThread() == owner && "aswf-direct".equals(name)
                            && swapped[0] != null && replaced.compareAndSet(false, true)) {
                        try (aswf8.AswfReader reader = aswf8.AswfReader.open(swapped[0].getPath())) {
                            assertTrue(reader.isComplete());
                            assertEquals(2, reader.rowCount());
                        } catch (IOException e) {
                            throw new AssertionError(e);
                        }
                        assertTrue(alternate.renameTo(swapped[0]));
                    }
                    return app.getSharedPreferences(name, mode);
                }
            };
            IOException failure;
            try {
                if (afterClose) field.set(null, observer);
                failure = assertThrows(IOException.class, () ->
                        SpectrogramRecovery.recoverCopy(app, original, "test-detector", current));
            } finally {
                if (afterClose) field.set(null, previous);
            }
            assertEquals(afterClose, replaced.get());
            assertEquals(afterClose ? "Recovered copy does not match" : "Recovery identity mismatch",
                    failure.getMessage());
            assertNotNull(swapped[0]);
            assertFalse(swapped[0].exists());
            assertEquals(before, origins.getAll());
            assertArrayEquals(bytes, Files.readAllBytes(original.toPath()));
            assertEquals(originalSeries, SpectrogramCatalog.id(app, original));
        } finally {
            if (swapped[0] != null) SpectrogramStorage.abandonRecovery(app, swapped[0]);
            assertTrue(app.getSharedPreferences("aswf-series", 0).edit()
                    .remove(originalSeries).remove(otherSeries).commit());
            assertTrue(origins.edit().remove(original.getName()).remove(alternate.getName()).commit());
            Files.deleteIfExists(original.toPath());
            Files.deleteIfExists(alternate.toPath());
        }
    }

    @Test public void publishedResumeCopyWithForeignSessionCannotAcceptNewRows() throws Exception {
        replaceStageAtPublication(2, 0);
    }

    @Test public void publishedResumeCopyWithShiftedSequenceCannotAcceptNewRows() throws Exception {
        replaceStageAtPublication(1, 7);
    }

    @Test public void resumeRejectsExtraRowAfterCatalogCommitEvenWhenTotalsMatch() throws Exception {
        replaceStageAtPublication(1, 0, true);
    }

    private void replaceStageAtPublication(int session, int sequence) throws Exception {
        replaceStageAtPublication(session, sequence, false);
    }

    private void replaceStageAtPublication(int session, int sequence, boolean split) throws Exception {
        stop();
        File original = identityRecording(1, 0, null, split, true, split);
        File alternate = identityRecording(session, sequence, null);
        String series = SpectrogramCatalog.id(app, original);
        byte[] before = Files.readAllBytes(original.toPath());
        byte[] changed = Files.readAllBytes(alternate.toPath());
        AtomicBoolean replaced = new AtomicBoolean();
        java.util.concurrent.atomic.AtomicReference<File> target = new java.util.concurrent.atomic.AtomicReference<>();
        try {
            Context racing = SpectrogramPublicationRetryTest.onCommit(app, "aswf-series", () -> {
                // The catalog points at the reserved name before the verified stage is renamed.
                File copy = SpectrogramCatalog.files(app, series).get(0);
                File staged = new File(copy.getPath() + SpectrogramCatalog.STAGING);
                if (!copy.equals(original) && staged.isFile() && replaced.compareAndSet(false, true)) {
                    target.set(copy);
                    Files.write(staged.toPath(), changed, java.nio.file.StandardOpenOption.TRUNCATE_EXISTING);
                }
                return true;
            });
            recorder = newRecorder(racing);
            recorder.requestResume(original);
            frame(sample(14, 26, 13, TIME + 3000));
            assertEquals("closed", events.poll(10, TimeUnit.SECONDS));
            await("failed");
            stop();
            assertTrue(replaced.get());
            assertEquals(split ? "ASWF history changed" : "Unexpected recording identity", failure.getMessage());
            assertNull(data.archive());
            assertTrue(confirmations.isEmpty());
            assertArrayEquals(before, Files.readAllBytes(original.toPath()));
            try (aswf8.AswfReader reader = aswf8.AswfReader.openLive(target.get().getPath())) {
                assertEquals(2, reader.rowCount());
                assertEquals(session, reader.readRow(1).session);
                assertEquals(sequence + 1, reader.readRow(1).sequence);
                assertArrayEquals(new long[]{1, 1, 0, 0}, reader.readRow(1).counts);
            }
        } finally {
            if (recorder != null) stop();
            for (File file : new File[]{original, alternate, target.get()}) {
                if (file == null) continue;
                String id = SpectrogramCatalog.id(app, file);
                if (id != null) assertTrue(app.getSharedPreferences("aswf-series", 0).edit().remove(id).commit());
                assertTrue(app.getSharedPreferences("aswf-native", 0).edit().remove(file.getName()).commit());
                Files.deleteIfExists(file.toPath());
            }
        }
    }

    @Test public void resumeRejectsAReplacementWithTheSameTotalsButDifferentRowCount() throws Exception {
        checkTailReplacement(0, 3, "test-detector", true, null);
    }

    @Test public void resumeRejectsReplacedTailBeforeCommittingItsSequenceToTheSeries() throws Exception {
        checkTailReplacement(7, 3, "test-detector");
    }

    @Test public void resumeRejectsChangedCountersEvenWithTheSameDeviceAndSequence() throws Exception {
        checkTailReplacement(0, 4, "test-detector");
    }

    @Test public void resumeRejectsAnotherDevicesCopyEvenWhenAllCountersMatch() throws Exception {
        checkTailReplacement(0, 3, "other-detector");
    }

    @Test public void resumeRejectsStagedRowWithDifferentCalibrationAndMatchingCounters() throws Exception {
        checkTailReplacement(0, 3, "test-detector", false, new double[]{3, 5});
    }

    private void checkTailReplacement(long sequence, long counts, String identity) throws Exception {
        checkTailReplacement(sequence, counts, identity, false, null);
    }

    private void checkTailReplacement(long sequence, long counts, String identity, boolean split,
                                      double[] alternateGrid) throws Exception {
        stop();
        Spectrum last = sample(13, 25, 12, TIME + 2000);
        JSONArray calibration = new JSONArray();
        for (double value : last.getSpectrumCalibration().getCoeffArray()) calibration.put(value);
        File original = SpectrogramStorage.newRecording(app, "preflight", TIME);
        File alternate = new File(app.getCacheDir(), java.util.UUID.randomUUID() + ".aswf");
        File saved = new File(app.getCacheDir(), java.util.UUID.randomUUID() + ".aswf");
        String series = java.util.UUID.randomUUID().toString();
        android.content.SharedPreferences catalog = app.getSharedPreferences("aswf-series", 0);
        android.content.SharedPreferences origins = app.getSharedPreferences("aswf-native", 0);
        try {
            for (File file : new File[]{original, alternate}) {
                boolean first = file == original;
                JSONObject metadata = new JSONObject().put("source", "native").put("kind", "segment")
                        .put("base_us", "10000000").put("calibration", calibration)
                        .put("original", new JSONObject().put("device_id", first ? "test-detector" : identity));
                try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(
                        file.getPath(), metadata, 4, new long[]{10, 20, 0, 0})) {
                    if (!first && split) {
                        writer.write(aswf8.Spectrum.of((TIME + 1000) * 10000L, 1000000L, 1, 0,
                                0, new long[]{1, 2, 0, 0}, null, null));
                        writer.write(aswf8.Spectrum.of((TIME + 2000) * 10000L, 1000000L, 1, 1,
                                0, new long[]{2, 3, 0, 0}, null, null));
                    } else {
                        double[] grid = first ? null : alternateGrid;
                        writer.write(aswf8.Spectrum.of((TIME + 2000) * 10000L, 2000000L, 1, first ? 0 : sequence,
                                grid == null ? 0 : 255, new long[]{first ? 3 : counts, 5, 0, 0}, grid, null));
                    }
                    writer.complete();
                }
            }
            assertTrue(SpectrogramRecovery.matches(original, "test-detector", last));
            if (alternateGrid == null) assertEquals(split, SpectrogramRecovery.matches(alternate, "test-detector", last));
            else try (aswf8.AswfReader reader = aswf8.AswfReader.open(alternate.getPath())) {
                assertArrayEquals(alternateGrid, reader.readRow(0).calibration, 0.0);
            }
            SpectrogramCatalog.register(app, original, series);
            byte[] expected = Files.readAllBytes(original.toPath());
            byte[] replacement = Files.readAllBytes(alternate.toPath());
            java.util.Set<String> names = new java.util.HashSet<>(origins.getAll().keySet());
            AtomicBoolean swapped = new AtomicBoolean();
            // The reservation is made after preflight but before the recovery copy is opened.
            Context racing = SpectrogramPublicationRetryTest.onCommit(app, "aswf-native", () -> {
                if (swapped.compareAndSet(false, true)) {
                    Files.move(original.toPath(), saved.toPath());
                    Files.move(alternate.toPath(), original.toPath());
                }
                return true;
            });
            recorder = newRecorder(racing);
            recorder.requestResume(original);
            frame(last);
            assertEquals("closed", events.poll(10, TimeUnit.SECONDS));
            await("failed");
            stop();
            assertTrue(swapped.get());
            assertTrue(failure instanceof IOException);
            assertEquals(java.util.Collections.singletonList(original), SpectrogramCatalog.files(app, series));
            assertFalse(SpectrogramCatalog.alreadyRecovered(app, original));
            assertNull(data.archive());
            assertTrue(confirmations.isEmpty());
            assertEquals(names, origins.getAll().keySet());
            assertArrayEquals(expected, Files.readAllBytes(saved.toPath()));
            assertArrayEquals(replacement, Files.readAllBytes(original.toPath()));
        } finally {
            if (recorder != null) stop();
            catalog.edit().remove(series).commit();
            origins.edit().remove(original.getName()).commit();
            for (File file : new File[]{original, alternate, saved}) Files.deleteIfExists(file.toPath());
        }
    }

    @Test public void resumeAfterMixedCalibrationShowsSeparatePartAndOnlyNewCounts() throws Exception {
        File original = mismatchedRecording(0, new double[]{3, 5});
        byte[] before = Files.readAllBytes(original.toPath());
        recorder.requestResume(original);
        frame(sample(14, 26, 13, TIME + 13000));
        await("opened");
        frame(sample(17, 30, 15, TIME + 15000));
        await("updated");
        stop();
        assertNull(failure);
        List<SpectrogramArchive.Part> series = parts();
        assertEquals(2, series.size());
        assertEquals(original, series.get(0).file);
        assertArrayEquals(before, Files.readAllBytes(original.toPath()));
        File fresh = series.get(1).file;
        row(fresh, 0, new long[]{3, 4, 0, 0}, 2000000, TIME + 15000);
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(fresh.getPath())) {
            assertTrue(reader.metadata().getJSONObject("original").getBoolean("gap_before"));
            assertArrayEquals(new double[]{14, 26, 0, 0}, reader.baseline(), 0);
        }
        assertThrows(SpectrogramRangeExporter.IncompatibleScale.class, () ->
                SpectrogramEventAnalysis.read(data.archive().range(0, 2), new CancellationToken(), () -> {}));
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        state.onNewRecording(data.archive().id);
        try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            screen.onActivity(a -> {
                AtomSpectraSpectrogramView view = a.findViewById(R.id.viewSpectrogram);
                assertEquals(3, view.getSnapshot().totalRows());
                assertTrue(view.probeY(2) - view.probeY(1) > view.linePixels());
                assertTrue(a.findViewById(R.id.spgSelect).performClick());
                assertTrue(view.sliceArmed());
                long t = SystemClock.uptimeMillis();
                float y = view.probeY(2);
                for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
                    MotionEvent event = MotionEvent.obtain(t, action == MotionEvent.ACTION_UP ? t + 30 : t,
                            action, view.getWidth() * .45f, y, 0);
                    try { assertTrue(view.dispatchTouchEvent(event)); } finally { event.recycle(); }
                }
                assertEquals(2, view.sliceFirst());
                assertEquals(2, view.sliceLast());
            });
            screen.recreate();
            screen.onActivity(a -> {
                AtomSpectraSpectrogramView view = a.findViewById(R.id.viewSpectrogram);
                assertEquals(2, view.sliceFirst());
                assertEquals(2, view.sliceLast());
            });
            SpectrogramRangeExporter.Sum selected = SpectrogramEventAnalysis.read(data.archive().range(
                    data.takeSnapshot().globalRow(state.fgLeftBound), data.takeSnapshot().globalRow(state.fgRightBound)),
                    new CancellationToken(), () -> {});
            assertArrayEquals(new long[]{3, 4, 0, 0}, selected.counts);
            assertEquals(2000000L, selected.micros);
        }
    }

    @Test public void foreignTailStartsSeparatePartWithoutChangingTheOriginal() throws Exception {
        File original = mismatchedRecording(7, null);
        byte[] before = Files.readAllBytes(original.toPath());
        Spectrum last = sample(14, 26, 13, TIME + 3000);
        assertFalse(SpectrogramRecovery.matches(original, "test-detector", last));
        recorder.requestResume(original);
        frame(last);
        await("opened");
        frame(sample(17, 30, 15, TIME + 5000));
        await("updated");
        stop();
        assertNull(failure);
        List<SpectrogramArchive.Part> series = parts();
        assertEquals(2, series.size());
        assertEquals(original, series.get(0).file);
        assertArrayEquals(before, Files.readAllBytes(original.toPath()));
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(original.getPath())) {
            assertEquals(7, reader.readRow(0).sequence);
            assertEquals(8, reader.readRow(1).sequence);
        }
        File resumed = series.get(1).file;
        assertNotEquals(original, resumed);
        row(resumed, 0, new long[]{3, 4, 0, 0}, 2000000, TIME + 5000);
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(resumed.getPath())) {
            assertTrue(reader.metadata().getJSONObject("original").getBoolean("gap_before"));
            assertArrayEquals(new double[]{14, 26, 0, 0}, reader.baseline(), 0);
        }
    }

    @Test public void failedBoundaryCallbackRejectsOldGenerationUntilReset() throws Exception {
        stop();
        AtomicBoolean failFirstClose = new AtomicBoolean(true);
        IllegalStateException signal = new IllegalStateException("Test boundary callback");
        BlockingQueue<Throwable> errors = new LinkedBlockingQueue<>();
        recorder = new SpectrogramRecorder(app, new SpectrogramRecorder.Listener() {
            public void opened() { events.add("opened"); }
            public void updated() { events.add("updated"); }
            public void confirmed(long timeMillis) { confirmations.add(timeMillis); }
            public void failed(Exception e) { failure = e; events.add("failed"); }
            public void closed() {
                if (failFirstClose.compareAndSet(true, false)) {
                    // Only the failing worker exits. Do not change the process exception handler.
                    Thread thread = Thread.currentThread();
                    Thread.UncaughtExceptionHandler original = thread.getUncaughtExceptionHandler();
                    thread.setUncaughtExceptionHandler((t, e) -> {
                        if (e == signal) errors.add(e);
                        else original.uncaughtException(t, e);
                    });
                    throw signal;
                }
                events.add("closed");
            }
        });
        frame(sample(1, 2, 1, TIME));
        awaitTestRecording();
        frame(sample(4, 6, 3, TIME + 2000));
        await("updated");
        recorder.boundary(false);
        frame(sample(40, 60, 30, TIME + 5000));
        assertSame(signal, errors.poll(10, TimeUnit.SECONDS));
        // A clearing boundary is a FIFO barrier after the discarded frame.
        recorder.boundary(true);
        assertEquals("updated", events.poll(10, TimeUnit.SECONDS));
        assertTrue(events.isEmpty());
        assertNull(data.archive());
        row(ownedRecordings.get(0), 0, new long[]{3, 4, 0, 0}, 2000000, TIME + 2000);

        frame(sample(2, 3, 4, TIME + 8000));
        awaitTestRecording();
        frame(sample(7, 9, 6, TIME + 10000));
        await("updated");
        stop();
        assertNull(failure);
        assertEquals(2, ownedRecordings.size());
        assertNotEquals(ownedRecordings.get(0), ownedRecordings.get(1));
        row(ownedRecordings.get(1), 0, new long[]{5, 6, 0, 0}, 2000000, TIME + 10000);
    }

    @Test public void resumeRejectsExactSnapshotOfSupersededPart() throws Exception {
        frame(sample(10, 20, 10, TIME));
        awaitTestRecording();
        Spectrum firstSnapshot = sample(13, 25, 12, TIME + 2000);
        frame(firstSnapshot);
        await("updated");
        stop();
        File first = parts().get(0).file;

        recorder = newRecorder();
        recorder.requestResume(first);
        frame(sample(100, 100, 30, TIME + 20000));
        awaitTestRecording();
        frame(sample(104, 107, 32, TIME + 22000));
        await("updated");
        stop();
        assertNull(failure);
        File tail = parts().get(1).file;
        List<File> series = java.util.Arrays.asList(first, tail);
        assertEquals(series, SpectrogramCatalog.lastSeries(app, tail));
        assertTrue(SpectrogramCatalog.lastSeries(app, first).isEmpty());
        assertTrue(SpectrogramRecovery.matches(first, "test-detector", firstSnapshot));
        byte[] before = java.nio.file.Files.readAllBytes(first.toPath());
        byte[] last = java.nio.file.Files.readAllBytes(tail.toPath());
        SpectrogramArchive visible = data.archive();

        recorder = newRecorder();
        recorder.requestResume(first);
        frame(firstSnapshot);
        await("failed");
        stop();
        assertEquals(app.getString(R.string.spg_resume_unavailable), failure.getMessage());
        assertSame(visible, data.archive());
        assertEquals(2, visible.total);
        assertEquals(series, SpectrogramCatalog.lastSeries(app, tail));
        assertFalse(SpectrogramCatalog.alreadyRecovered(app, first));
        assertArrayEquals(before, java.nio.file.Files.readAllBytes(first.toPath()));
        assertArrayEquals(last, java.nio.file.Files.readAllBytes(tail.toPath()));
    }

    @Test public void resumeAfterMissingEarlierPartKeepsCatalogAndRetriesWithAllRows() throws Exception {
        frame(sample(10, 20, 10, TIME));
        await("opened");
        frame(sample(13, 25, 12, TIME + 2000));
        await("updated");
        stop();
        File first = parts().get(0).file;
        recorder = newRecorder();
        recorder.requestResume(first);
        frame(sample(100, 100, 30, TIME + 20000));
        await("opened");
        Spectrum last = sample(104, 107, 32, TIME + 22000);
        frame(last);
        await("updated");
        stop();
        File tail = parts().get(1).file;
        String id = SpectrogramCatalog.id(app, tail);
        List<File> series = java.util.Arrays.asList(first, tail);
        assertEquals(series, SpectrogramCatalog.lastSeries(app, tail));
        byte[] before = java.nio.file.Files.readAllBytes(tail.toPath());
        SpectrogramArchive visible = data.archive();
        android.content.SharedPreferences origins = app.getSharedPreferences("aswf-native", 0);
        java.util.Set<String> reserved = new java.util.HashSet<>(origins.getAll().keySet());
        File missing = new File(first.getParentFile(), first.getName() + ".offline");
        assertTrue(first.renameTo(missing));
        try {
            recorder = newRecorder();
            recorder.requestResume(tail);
            frame(last);
            await("failed");
            assertNotNull(failure);
            stop();
            assertSame(visible, data.archive());
            assertEquals(2, visible.total);
            assertArrayEquals(before, java.nio.file.Files.readAllBytes(tail.toPath()));
            assertEquals(series, SpectrogramCatalog.files(app, id));
            assertFalse(SpectrogramCatalog.alreadyRecovered(app, tail));
            assertEquals(reserved, origins.getAll().keySet());
        } finally {
            assertTrue(missing.renameTo(first));
        }

        events.clear();
        failure = null;
        recorder = newRecorder();
        recorder.requestResume(tail);
        frame(last);
        await("opened");
        frame(sample(109, 115, 34, TIME + 24000));
        await("updated");
        stop();
        assertNull(failure);
        File working = data.archive().tail().file;
        assertNotEquals(tail, working);
        assertEquals(java.util.Arrays.asList(first, working), SpectrogramCatalog.files(app, id));
        assertTrue(SpectrogramCatalog.alreadyRecovered(app, tail));
        assertArrayEquals(before, java.nio.file.Files.readAllBytes(tail.toPath()));
        assertEquals(3, data.archive().total);
        assertEquals(2, parts().size());
        assertEquals(first, parts().get(0).file);
        row(first, 0, new long[]{3, 5, 0, 0}, 2000000, TIME + 2000);
        row(working, 0, new long[]{4, 7, 0, 0}, 2000000, TIME + 22000);
        row(working, 1, new long[]{5, 8, 0, 0}, 2000000, TIME + 24000);
        SpectrogramArchive.Range all = data.archive().range(0, 2);
        SpectrogramRangeExporter.Sum sum = SpectrogramEventAnalysis.read(all, new CancellationToken(), () -> {});
        assertArrayEquals(new long[]{12, 20, 0, 0}, sum.counts);
        assertEquals(6000000, sum.micros);
    }

    @Test public void changedSnapshotStartsNewPartWithGapInsteadOfInventingCounts() throws Exception {
        frame(sample(10, 20, 10, TIME));
        await("opened");
        frame(sample(13, 25, 12, TIME + 2000));
        await("updated");
        stop();
        File original = parts().get(0).file;
        recorder = newRecorder();
        recorder.requestResume(original);
        frame(sample(100, 100, 30, TIME + 20000));
        await("opened");
        frame(sample(104, 107, 32, TIME + 22000));
        await("updated");
        stop();
        assertNull(failure);
        List<SpectrogramArchive.Part> parts = parts();
        assertEquals(2, parts.size());
        assertEquals(original, parts.get(0).file);
        row(parts.get(1).file, 0, new long[]{4, 7, 0, 0}, 2000000, TIME + 22000);
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(parts.get(1).file.getPath())) {
            assertTrue(reader.metadata().getJSONObject("original").getBoolean("gap_before"));
            assertEquals(100.0, reader.baseline()[0], 0);
            assertEquals(100.0, reader.baseline()[1], 0);
        }
    }

    private static aswf8.Spectrum mapRow(long sequence, long endMillis, long durationMicros,
                                         long first, long second, Double latitude, Double longitude) {
        Map<Integer, byte[]> fields = new HashMap<>();
        if (latitude != null) {
            fields.put(1, ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
                    .putDouble(latitude).putDouble(longitude).array());
        }
        return aswf8.Spectrum.of(endMillis * 10000L, durationMicros, 1, sequence, 0,
                new long[]{first, second, 0, 0}, null, fields);
    }

    private static File mapFile(File directory, String name, boolean gapBefore,
                                List<aswf8.Spectrum> rows) throws Exception {
        File file = new File(directory, name);
        String metadata = "{\"kind\":\"export\",\"source\":\"native\""
                + (gapBefore ? ",\"original\":{\"gap_before\":true}" : "") + "}";
        aswf8.AswfWriter.writeRawHeader(file.getPath(), metadata, 4, 1, 1, 0, null, rows);
        return file;
    }

    private static SpectrogramArchive.Part mapPart(File file) throws Exception {
        return new SpectrogramArchive.Part(file, 8, new CancellationToken());
    }

    private static JSONObject mapPage(MapArchivePayload payload, int page) throws Exception {
        return new JSONObject(new String(payload.page(page), StandardCharsets.UTF_8));
    }

    private static JSONObject mapDetail(MapArchivePayload payload, long index) throws Exception {
        return new JSONObject(new String(payload.detail(index), StandardCharsets.UTF_8));
    }

    private static void assertMapPoint(JSONArray tracks, int track, int index, double longitude,
                                       double latitude, long counts, long timestamp, double duration,
                                       String row, String run) throws Exception {
        JSONArray point = tracks.getJSONArray(track).getJSONArray(index);
        assertEquals(7, point.length());
        assertEquals(longitude, point.getDouble(0), 0.0);
        assertEquals(latitude, point.getDouble(1), 0.0);
        assertEquals(counts, point.getLong(2));
        assertEquals(timestamp, point.getLong(3));
        assertEquals(duration, point.getDouble(4), 0.0);
        assertEquals(row, point.getString(5));
        assertEquals(run, point.getString(6));
    }

    private static void assertMapDetail(JSONObject detail, long counts, long timestamp, double duration)
            throws Exception {
        assertEquals(3, detail.length());
        assertEquals(counts, detail.getLong("counts"));
        assertEquals(timestamp, detail.getLong("timestamp"));
        assertEquals(duration, detail.getDouble("duration"), 0.0);
    }

    private static void deleteMapDirectory(File directory) {
        File[] files = directory.listFiles();
        if (files != null) {
            for (File file : files) assertTrue("Could not delete " + file, file.delete());
        }
        assertTrue("Could not delete " + directory, directory.delete());
    }

    @Test public void mapPayloadSkipsUnavailableGpsAndSplitsTracksAtGaps() throws Exception {
        File directory = new File(app.getCacheDir(), "map-archive-gaps-" + java.util.UUID.randomUUID());
        assertTrue(directory.mkdirs());
        try {
            List<aswf8.Spectrum> rows = new ArrayList<>();
            rows.add(mapRow(0, TIME, 1000000L, 3, 5, 10.0, 20.0));
            rows.add(mapRow(1, TIME + 1000, 1000000L, 5, 5, 11.0, 21.0));
            rows.add(mapRow(2, TIME + 5000, 1000000L, 7, 1, null, null));
            rows.add(mapRow(3, TIME + 6000, 1000000L, 1, 1, 12.0, 22.0));
            rows.add(mapRow(4, TIME + 7000, 0L, 100, 0, 13.0, 23.0));
            rows.add(mapRow(5, TIME + 9000, 2000000L, 20, 20, -45.0, -120.0));
            rows.add(mapRow(6, TIME + 10000, 1000000L, 2, 4, -46.0, -121.0));
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.id = "recording-gaps";
            archive.append(mapPart(mapFile(directory, "gaps.aswf", false, rows)));
            MapArchivePayload payload = new MapArchivePayload(archive.range(0, archive.total - 1));

            JSONObject page = mapPage(payload, 0);
            assertEquals("spectrogram", page.getString("mode"));
            assertEquals("recording-gaps/0/6", page.getString("recordingId"));
            assertEquals(5, page.getInt("rowCount"));
            assertEquals(-1, page.getInt("next"));
            JSONArray tracks = page.getJSONArray("tracks");
            assertEquals(3, tracks.length());
            assertEquals(2, tracks.getJSONArray(0).length());
            assertEquals(1, tracks.getJSONArray(1).length());
            assertEquals(2, tracks.getJSONArray(2).length());
            assertMapPoint(tracks, 0, 0, 20.0, 10.0, 8, TIME, 1.0, "0", "0");
            assertMapPoint(tracks, 0, 1, 21.0, 11.0, 10, TIME + 1000, 1.0, "1", "0");
            assertMapPoint(tracks, 1, 0, 22.0, 12.0, 2, TIME + 6000, 1.0, "3", "2");
            // Row 4 opens a time gap and its zero duration also breaks the track.
            assertMapPoint(tracks, 2, 0, -120.0, -45.0, 40, TIME + 9000, 2.0, "5", "4");
            assertMapPoint(tracks, 2, 1, -121.0, -46.0, 6, TIME + 10000, 1.0, "6", "4");
            assertFalse(payload.isEmpty());

            assertMapDetail(mapDetail(payload, 0), 8, TIME, 1.0);
            assertMapDetail(mapDetail(payload, 2), 8, TIME + 5000, 1.0);
            assertMapDetail(mapDetail(payload, 4), 100, TIME + 7000, 0.0);
            assertMapDetail(mapDetail(payload, 6), 6, TIME + 10000, 1.0);
            assertThrows(IOException.class, () -> payload.detail(-1));
            assertThrows(IOException.class, () -> payload.detail(7));
        } finally {
            deleteMapDirectory(directory);
        }
    }

    @Test public void mapPayloadMapsDetailAcrossPartsAndOffsetsSubranges() throws Exception {
        File directory = new File(app.getCacheDir(), "map-archive-parts-" + java.util.UUID.randomUUID());
        assertTrue(directory.mkdirs());
        try {
            List<aswf8.Spectrum> firstRows = new ArrayList<>();
            firstRows.add(mapRow(0, TIME, 1000000L, 3, 5, 10.0, 20.0));
            firstRows.add(mapRow(1, TIME + 1000, 1000000L, 4, 6, 11.0, 21.0));
            List<aswf8.Spectrum> secondRows = new ArrayList<>();
            secondRows.add(mapRow(0, TIME + 2000, 1000000L, 7, 3, 12.0, 22.0));
            secondRows.add(mapRow(1, TIME + 30000, 1000000L, 4, 4, 13.0, 23.0));
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.id = "recording-parts";
            archive.append(mapPart(mapFile(directory, "first.aswf", false, firstRows)));
            archive.append(mapPart(mapFile(directory, "second.aswf", true, secondRows)));

            MapArchivePayload payload = new MapArchivePayload(archive.range(0, archive.total - 1));
            JSONObject page = mapPage(payload, 0);
            assertEquals("recording-parts/0/3", page.getString("recordingId"));
            assertEquals(4, page.getInt("rowCount"));
            assertEquals(-1, page.getInt("next"));
            JSONArray tracks = page.getJSONArray("tracks");
            assertEquals(3, tracks.length());
            assertEquals(2, tracks.getJSONArray(0).length());
            assertEquals(1, tracks.getJSONArray(1).length());
            assertEquals(1, tracks.getJSONArray(2).length());
            assertMapPoint(tracks, 0, 0, 20.0, 10.0, 8, TIME, 1.0, "0", "0");
            assertMapPoint(tracks, 0, 1, 21.0, 11.0, 10, TIME + 1000, 1.0, "1", "0");
            assertMapPoint(tracks, 1, 0, 22.0, 12.0, 10, TIME + 2000, 1.0, "2", "1");
            assertMapPoint(tracks, 2, 0, 23.0, 13.0, 8, TIME + 30000, 1.0, "3", "2");
            assertMapDetail(mapDetail(payload, 2), 10, TIME + 2000, 1.0);
            assertMapDetail(mapDetail(payload, 3), 8, TIME + 30000, 1.0);

            MapArchivePayload sliced = new MapArchivePayload(archive.range(1, 3));
            JSONObject slicedPage = mapPage(sliced, 0);
            assertEquals("recording-parts/1/3", slicedPage.getString("recordingId"));
            assertEquals(3, slicedPage.getInt("rowCount"));
            JSONArray slicedTracks = slicedPage.getJSONArray("tracks");
            assertEquals(3, slicedTracks.length());
            assertMapPoint(slicedTracks, 0, 0, 21.0, 11.0, 10, TIME + 1000, 1.0, "1", "0");
            assertMapPoint(slicedTracks, 1, 0, 22.0, 12.0, 10, TIME + 2000, 1.0, "2", "1");
            assertMapPoint(slicedTracks, 2, 0, 23.0, 13.0, 8, TIME + 30000, 1.0, "3", "2");
            assertMapDetail(mapDetail(sliced, 2), 10, TIME + 2000, 1.0);
            assertMapDetail(mapDetail(sliced, 3), 8, TIME + 30000, 1.0);
            assertThrows(IOException.class, () -> sliced.detail(0));
            assertThrows(IOException.class, () -> sliced.detail(4));
        } finally {
            deleteMapDirectory(directory);
        }
    }

    @Test public void mapPayloadFollowRefreshAppendsPartsWithoutChangingFrozenTracks() throws Exception {
        File directory = new File(app.getCacheDir(), "map-archive-follow-" + java.util.UUID.randomUUID());
        assertTrue(directory.mkdirs());
        try {
            List<aswf8.Spectrum> firstRows = new ArrayList<>();
            firstRows.add(mapRow(0, TIME, 1000000L, 3, 5, 10.0, 20.0));
            firstRows.add(mapRow(1, TIME + 1000, 1000000L, 6, 4, 11.0, 21.0));
            firstRows.add(mapRow(2, TIME + 2000, 1000000L, 1, 5, 12.0, 22.0));
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.id = "recording-follow";
            archive.append(mapPart(mapFile(directory, "first.aswf", false, firstRows)));
            MapArchivePayload payload = new MapArchivePayload(archive.range(0, archive.total - 1), archive);

            JSONObject initial = mapPage(payload, 0);
            assertEquals("recording-follow", initial.getString("recordingId"));
            assertEquals(3, initial.getInt("rowCount"));
            assertEquals(-1, initial.getInt("next"));
            JSONArray initialTracks = initial.getJSONArray("tracks");
            assertEquals(1, initialTracks.length());
            assertEquals(3, initialTracks.getJSONArray(0).length());
            assertMapPoint(initialTracks, 0, 0, 20.0, 10.0, 8, TIME, 1.0, "0", "0");
            assertMapPoint(initialTracks, 0, 1, 21.0, 11.0, 10, TIME + 1000, 1.0, "1", "0");
            assertMapPoint(initialTracks, 0, 2, 22.0, 12.0, 6, TIME + 2000, 1.0, "2", "0");

            List<aswf8.Spectrum> secondRows = new ArrayList<>();
            secondRows.add(mapRow(0, TIME + 3000, 1000000L, 9, 1, 30.0, 40.0));
            secondRows.add(mapRow(1, TIME + 4000, 1000000L, 2, 3, 31.0, 41.0));
            archive.append(mapPart(mapFile(directory, "second.aswf", true, secondRows)));

            byte[] refreshedBytes = payload.page(0);
            JSONObject refreshed = new JSONObject(new String(refreshedBytes, StandardCharsets.UTF_8));
            assertEquals("recording-follow", refreshed.getString("recordingId"));
            assertEquals(5, refreshed.getInt("rowCount"));
            assertEquals(-1, refreshed.getInt("next"));
            JSONArray tracks = refreshed.getJSONArray("tracks");
            assertEquals(2, tracks.length());
            assertEquals(3, tracks.getJSONArray(0).length());
            assertEquals(2, tracks.getJSONArray(1).length());
            assertMapPoint(tracks, 0, 0, 20.0, 10.0, 8, TIME, 1.0, "0", "0");
            assertMapPoint(tracks, 0, 1, 21.0, 11.0, 10, TIME + 1000, 1.0, "1", "0");
            assertMapPoint(tracks, 0, 2, 22.0, 12.0, 6, TIME + 2000, 1.0, "2", "0");
            assertMapPoint(tracks, 1, 0, 40.0, 30.0, 10, TIME + 3000, 1.0, "3", "1");
            assertMapPoint(tracks, 1, 1, 41.0, 31.0, 5, TIME + 4000, 1.0, "4", "1");
            assertMapDetail(mapDetail(payload, 3), 10, TIME + 3000, 1.0);
            assertMapDetail(mapDetail(payload, 4), 5, TIME + 4000, 1.0);
            assertArrayEquals(refreshedBytes, payload.page(0));
        } finally {
            deleteMapDirectory(directory);
        }
    }

    @Test public void gpsSpeedAccuracyTLVIncludesOnlyFiniteNonNegativeMeasurements() throws Exception {
        File file = new File(app.getCacheDir(), "gps-speed-" + java.util.UUID.randomUUID() + ".aswf");
        long[] counts = {5, 6};
        Float[] speeds = {12.5f, 0f, 7.25f, 8.5f, 9.75f, -4.5f, Float.NaN, 0f, null, null};
        Float[] accuracies = {null, 0f, -0.125f, Float.POSITIVE_INFINITY, Float.NaN, 0.5f, 0.5f, 0.25f, 0.5f, null};
        boolean[] savedSpeed = {true, true, true, true, true, false, false, true, false, false};
        boolean[] savedAccuracy = {false, true, false, false, false, false, false, true, false, false};
        boolean supportsAccuracy = android.os.Build.VERSION.SDK_INT >= 26;
        List<aswf8.Spectrum> rows = new ArrayList<>();
        try {
            for (int i = 0; i < speeds.length; i++) {
                android.location.Location fix = new android.location.Location("gps");
                fix.setLatitude(40.0 + i * 0.001);
                fix.setLongitude(-75.0);
                fix.setTime(TIME + i * 1000L);
                if (speeds[i] != null) fix.setSpeed(speeds[i]);
                if (supportsAccuracy && accuracies[i] != null) fix.setSpeedAccuracyMetersPerSecond(accuracies[i]);
                assertEquals("hasSpeed row " + i, speeds[i] != null, fix.hasSpeed());
                if (supportsAccuracy)
                    assertEquals("hasSpeedAccuracy row " + i, accuracies[i] != null, fix.hasSpeedAccuracy());

                Map<Integer, byte[]> fields = AswfRowMapper.fields(counts, 1, null,
                        SensitivityProfile.NANO8, fix, Float.NaN, null);
                assertEquals("speed TLV row " + i, savedSpeed[i], fields.containsKey(17));
                assertEquals("speed accuracy TLV row " + i, supportsAccuracy && savedAccuracy[i], fields.containsKey(19));
                rows.add(aswf8.Spectrum.of((TIME + i * 1000L) * 10000L, 1000000L, 1, i, 0, counts, null, fields));
            }

            aswf8.AswfWriter.write(file.getPath(), 2, rows);
            try (aswf8.AswfReader reader = aswf8.AswfReader.open(file.getPath())) {
                assertTrue(reader.isComplete());
                assertEquals(rows.size(), reader.rowCount());
                for (int i = 0; i < rows.size(); i++) {
                    aswf8.Spectrum row = reader.readRow(i);
                    assertArrayEquals(counts, row.counts);
                    assertEquals(1000000L, row.durationUs);
                    assertEquals(i, row.sequence);
                    assertEquals("decoded speed TLV row " + i, savedSpeed[i], row.fields.containsKey(17));
                    assertEquals("decoded speed accuracy TLV row " + i,
                            supportsAccuracy && savedAccuracy[i], row.fields.containsKey(19));
                    RowTelemetry telemetry = RowTelemetry.decode(row.fields, true);
                    if (savedSpeed[i]) assertEquals(speeds[i].doubleValue(), telemetry.speed, 0);
                    else assertTrue("Unexpected speed row " + i, Double.isNaN(telemetry.speed));
                    if (supportsAccuracy && savedAccuracy[i])
                        assertEquals(accuracies[i].doubleValue(), telemetry.speedAccuracy, 0);
                    else assertTrue("Unexpected speed accuracy row " + i, Double.isNaN(telemetry.speedAccuracy));
                }
            }
        } finally {
            if (file.exists()) assertTrue("Could not delete " + file, file.delete());
        }
    }

    @Test public void failedCommandDrainsAcceptedTailAndLateCallbacksCannotReopenIt() throws Exception {
        frame(sample(10, 20, 10, TIME));
        await("opened");
        File file = parts().get(0).file;
        frame(sample(14, 27, 11, TIME + 1000));
        recorder.commandFailed();
        await("closed");
        SpectrogramRecorder stopped = recorder;
        stop();
        assertNull(failure);
        long bytes = file.length();
        java.util.concurrent.atomic.AtomicInteger repeats = new java.util.concurrent.atomic.AtomicInteger();
        stopped.suspended();
        stopped.forgetPause();
        stopped.requestResume(file);
        stopped.frame(sample(18, 30, 13, TIME + 3000), "test-detector", 2, false,
                null, 0, null, SensitivityProfile.NANO8);
        stopped.shutdown(repeats::incrementAndGet);
        assertEquals(0, repeats.get());
        assertTrue(events.toString(), events.isEmpty());
        assertEquals(bytes, file.length());
        assertEquals(1, parts().size());
        row(file, 0, new long[]{4, 7, 0, 0}, 1000000, TIME + 1000);
    }

    @Test public void suspensionFlushFailureRejectsQueuedResumeAndKeepsBothRecordings() throws Exception {
        File original = identityRecording(1, 0, null);
        ownedRecordings.add(original);
        String series = SpectrogramCatalog.id(app, original);
        byte[] before = Files.readAllBytes(original.toPath());
        frame(sample(1, 2, 1, TIME));
        awaitTestRecording();
        File first = data.archive().tail().file;
        frame(sample(2, 4, 2, TIME + 1000));
        recorder.suspended();
        // Queue the resume before the worker gets the final flush error for the first file.
        recorder.requestResume(original);
        full.set(true);
        frame(sample(14, 26, 13, TIME + 3000));
        await("failed");
        assertTrue(failure instanceof IOException);
        assertFalse(recorder.acceptingFrames());
        full.set(false);
        frame(sample(20, 32, 15, TIME + 5000));
        recorder.boundary(false);
        stop();
        assertFalse("Failed generation reopened the recorder: " + events, events.contains("opened"));
        assertTrue("Unexpected callbacks: " + events, events.isEmpty());
        assertEquals(java.util.Collections.singletonList(original), SpectrogramCatalog.files(app, series));
        assertEquals(first, data.archive().tail().file);
        assertArrayEquals(before, Files.readAllBytes(original.toPath()));
        try (aswf8.AswfReader a = aswf8.AswfReader.open(first.getPath());
             aswf8.AswfReader b = aswf8.AswfReader.open(original.getPath())) {
            assertEquals(0, a.rowCount());
            assertEquals(2, b.rowCount());
            assertArrayEquals(new long[]{1, 1, 0, 0}, b.readRow(1).counts);
        }
    }

    @Test public void suspensionBeforeFirstFrameAndDeviceSwitchKeepBothPhysicalTailsDistinct() throws Exception {
        recorder.suspended();
        frame(sample(10, 20, 10, TIME));
        await("opened");
        File first = parts().get(0).file;
        frame(sample(12, 24, 11, TIME + 1000));
        recorder.suspended();
        recorder.frame(sample(40, 50, 20, TIME + 10000), "other", 2, false,
                null, 0, null, SensitivityProfile.NANO8);
        await("closed");
        await("opened");
        assertEquals(1, parts().size());
        File second = parts().get(0).file;
        assertNotEquals(first, second);
        recorder.frame(sample(46, 51, 22, TIME + 12000), "other", 2, false,
                null, 0, null, SensitivityProfile.NANO8);
        await("updated");
        stop();
        assertNull(failure);
        row(first, 0, new long[]{2, 4, 0, 0}, 1000000, TIME + 1000);
        row(second, 0, new long[]{6, 1, 0, 0}, 2000000, TIME + 12000);
        assertFalse(SpectrogramCatalog.files(app, data.getRecordingId()).contains(first));
    }

    @Test public void invalidInitialFrameDoesNotCreateAnArchiveAndResetAllowsNewRecording() throws Exception {
        frame(sample(10, 20, Double.NaN, TIME));
        await("failed");
        assertEquals("Invalid device frame", failure.getMessage());
        assertNull(data.archive());
        assertTrue(confirmations.isEmpty());
        failure = null;
        recorder.boundary(true);
        await("updated");
        frame(sample(1, 2, 0, 0));
        await("opened");
        frame(sample(4, 3, 2, 2000));
        await("updated");
        stop();
        assertNull(failure);
        assertEquals(1, parts().size());
        row(parts().get(0).file, 0, new long[]{3, 1, 0, 0}, 2000000, 2000);
    }

    @Test public void clearWithoutFramesAndPausedClearLeaveNoJoinedTail() throws Exception {
        recorder.boundary(true);
        await("updated");
        assertNull(data.archive());
        assertNull(failure);
        frame(sample(10, 20, 10, TIME));
        awaitTestRecording();
        frame(sample(13, 25, 12, TIME + 2000));
        await("updated");
        File original = parts().get(0).file;
        recorder.boundary(true, true);
        await("closed");
        await("updated");
        assertNull(data.archive());
        assertTrue(events.isEmpty());
        frame(sample(20, 30, 20, TIME + 10000));
        awaitTestRecording();
        frame(sample(24, 37, 22, TIME + 12000));
        await("updated");
        stop();
        assertNull(failure);
        assertEquals(1, parts().size());
        File fresh = parts().get(0).file;
        assertNotEquals(original, fresh);
        row(original, 0, new long[]{3, 5, 0, 0}, 2000000, TIME + 2000);
        row(fresh, 0, new long[]{4, 7, 0, 0}, 2000000, TIME + 12000);
    }

    @Test public void resumeWithoutFrameBeforePauseAndEmptyResumeIdentityAreRejected() throws Exception {
        frame(sample(10, 20, 10, TIME));
        awaitTestRecording();
        frame(sample(13, 25, 12, TIME + 2000));
        await("updated");
        stop();
        File original = parts().get(0).file;
        byte[] originalBytes = Files.readAllBytes(original.toPath());
        File orphan = new File(app.getCacheDir(), "orphan-" + java.util.UUID.randomUUID() + ".aswf");
        Files.copy(original.toPath(), orphan.toPath());
        byte[] orphanBytes = Files.readAllBytes(orphan.toPath());
        try {
            recorder = newRecorder();
            recorder.requestResume(orphan);
            recorder.boundary(false, true);
            frame(sample(20, 30, 20, TIME + 10000));
            awaitTestRecording();
            assertEquals(1, parts().size());
            assertNotEquals(orphan, parts().get(0).file);
            row(orphan, 0, new long[]{3, 5, 0, 0}, 2000000, TIME + 2000);
            stop();
            assertNull(failure);
            assertArrayEquals(orphanBytes, Files.readAllBytes(orphan.toPath()));
            failure = null; events.clear();
            recorder = newRecorder();
            recorder.requestResume(orphan);
            frame(sample(10, 20, 10, TIME));
            await("failed");
            assertTrue(failure instanceof IOException); assertEquals(app.getString(R.string.spg_resume_unavailable), failure.getMessage());
            stop();
            assertArrayEquals(orphanBytes, Files.readAllBytes(orphan.toPath()));
            failure = null; events.clear();
            recorder = newRecorder();
            recorder.requestResume(original);
            recorder.frame(sample(10, 20, 10, TIME), null, 2, false,
                    null, 0, null, SensitivityProfile.NANO8);
            await("failed");
            assertTrue(failure instanceof IOException); assertEquals(app.getString(R.string.spg_resume_unavailable), failure.getMessage());
            stop();
            assertArrayEquals(originalBytes, Files.readAllBytes(original.toPath()));
        } finally {
            if (recorder != null) stop();
            Files.deleteIfExists(orphan.toPath());
        }
    }
}
