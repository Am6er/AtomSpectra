package org.fe57.atomspectra;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.net.Uri;
import androidx.documentfile.provider.DocumentFile;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.After;
import org.junit.Test;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

/** Simulate an I/O failure before and after the writer has committed a row. */
public class SpectrogramWriteFailureTest {
    private final Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();
    private final AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
    private SpectrogramRecorder recorder;
    private File file;
    private boolean shutdownRequested;

    @After public void cleanup() throws Exception {
        try {
            if (recorder != null && !shutdownRequested) {
                CountDownLatch stopped = new CountDownLatch(1);
                recorder.shutdown(stopped::countDown);
                assertTrue(stopped.await(10, TimeUnit.SECONDS));
            }
        } finally {
            data.clear();
            while (activeExports > 0) endExport();
            if (file != null) {
                assertTrue(app.getSharedPreferences("pending-aswf", 0).edit().remove(file.getName()).commit());
                String id = SpectrogramCatalog.id(app, file);
                if (id != null && SpectrogramCatalog.files(app, id).equals(java.util.Collections.singletonList(file)))
                    assertTrue(app.getSharedPreferences("aswf-series", 0).edit().remove(id).commit());
                SpectrogramStorage.discard(file);
                assertFalse(file.exists());
            }
        }
    }

    @Test public void failedFinalizationRetainsTheLastWrittenRowForRecovery() throws Exception {
        failFinalization(false);
    }

    @Test public void invalidFrameRemainsThePrimaryFailureWhenFinalizationAlsoFails() throws Exception {
        failFinalization(true);
    }

    @Test public void failedCloseOnDeviceSwitchCannotOpenTheNextRecording() throws Exception {
        failFinalization(false, true);
    }

    private void failFinalization(boolean rejectFrame) throws Exception {
        failFinalization(rejectFrame, false);
    }

    private void failFinalization(boolean rejectFrame, boolean switchDevice) throws Exception {
        data.clear();
        beginExport();
        CountDownLatch opened = new CountDownLatch(1), updated = new CountDownLatch(1), failed = new CountDownLatch(1);
        AtomicInteger confirmed = new AtomicInteger(), closed = new AtomicInteger();
        java.util.concurrent.atomic.AtomicReference<Exception> problem = new java.util.concurrent.atomic.AtomicReference<>();
        aswf8.AswfWriter.WriterSession[] session = new aswf8.AswfWriter.WriterSession[1];
        recorder = new SpectrogramRecorder(app, new SpectrogramRecorder.Listener() {
            public void opened() { opened.countDown(); }
            public void updated() {
                // Invalidate the handle on the recorder thread after the row, before the final checkpoint.
                try { session[0].close(); } catch (IOException e) { throw new AssertionError(e); }
                updated.countDown();
            }
            public void confirmed(long timeMillis) { confirmed.incrementAndGet(); }
            public void closed() { closed.incrementAndGet(); }
            public void failed(Exception e) { problem.set(e); failed.countDown(); }
        }, path -> Long.MAX_VALUE / 2, (writer, row) -> {
            session[0] = writer;
            writer.write(row);
        });
        Spectrum frame = new Spectrum(4).setSpectrum(new long[]{10, 20, 0, 0})
                .setSpectrumTime(10).setSpectrumDate(1700000000000L).setDeviceInfo("detector");
        recorder.frame(frame, "A", 2, false, null, 0, null, SensitivityProfile.NANO8);
        assertTrue(opened.await(10, TimeUnit.SECONDS));
        file = data.archive().tail().file;
        frame.setSpectrum(new long[]{13, 25, 0, 0}).setSpectrumTime(12).setSpectrumDate(1700000002000L);
        recorder.frame(frame, "A", 2, false, null, 0, null, SensitivityProfile.NANO8);
        assertTrue(updated.await(10, TimeUnit.SECONDS));
        if (rejectFrame) {
            frame.setSpectrum(new long[]{-1, 25, 0, 0});
            recorder.frame(frame, "A", 2, false, null, 0, null, SensitivityProfile.NANO8);
        } else if (switchDevice) {
            recorder.frame(frame, "B", 2, false, null, 0, null, SensitivityProfile.NANO8);
        } else recorder.boundary(false);
        assertTrue(failed.await(10, TimeUnit.SECONDS));
        if (switchDevice) {
            CountDownLatch drained = new CountDownLatch(1);
            recorder.shutdown(drained::countDown);
            shutdownRequested = true;
            assertTrue(drained.await(10, TimeUnit.SECONDS));
            assertEquals(file, data.archive().tail().file);
            assertEquals(1, data.archive().total);
        }
        Throwable error = problem.get();
        if (rejectFrame) {
            assertEquals("Negative device count", error.getMessage());
            assertEquals(1, error.getSuppressed().length);
            error = error.getSuppressed()[0];
            assertFalse(recorder.acceptingFrames());
        }
        assertEquals("writer is closed", error.getMessage());
        assertEquals(0, confirmed.get());
        assertEquals(1, closed.get());
        assertFalse(SpectrogramStorage.hasReceipt(app, file));
        assertTrue(app.getSharedPreferences("pending-aswf", 0).contains(file.getName()));
        try (aswf8.AswfReader reader = aswf8.AswfReader.openLive(file.getPath())) {
            assertFalse(reader.isComplete());
            assertEquals(1, reader.rowCount());
            assertArrayEquals(new long[]{3, 5, 0, 0}, reader.readRow(0).counts);
            assertEquals(2000000, reader.readRow(0).durationUs);
        }
    }

    @Test public void incompleteCopyDeletesStagingAndReportsExactFailure() throws Exception {
        beginExport();
        File source = File.createTempFile("incomplete-", ".aswf", app.getCacheDir());
        File copied = null;
        File imports = new File(app.getFilesDir(), "spectrogram-import");
        Set<String> before = stagingFiles(imports);
        try {
            byte[] content = new byte[200000];
            for (int i = 0; i < content.length; i++) content[i] = (byte) (i * 31 + 7);
            try (RandomAccessFile writer = new RandomAccessFile(source, "rw")) { writer.write(content); }
            AtomicInteger progressCalls = new AtomicInteger();
            IOException error = null;
            try {
                copied = SpectrogramStorage.copy(app, Uri.fromFile(source), new CancellationToken(), total -> {
                    if (progressCalls.incrementAndGet() == 1) {
                        // Simulate another writer shortening the file to the prefix already read.
                        try (RandomAccessFile writer = new RandomAccessFile(source, "rw")) {
                            assertTrue(total > 0 && total < content.length);
                            writer.setLength(total);
                        } catch (IOException e) {
                            throw new AssertionError(e);
                        }
                    }
                });
            } catch (IOException expected) {
                error = expected;
            }
            assertNotNull("copy should fail when the source ends before its declared size", error);
            assertEquals("Incomplete document", error.getMessage());
            assertEquals(1, progressCalls.get());
            Set<String> createdStaging = stagingFiles(imports);
            createdStaging.removeAll(before);
            assertTrue("Incomplete copy left staging files: " + createdStaging, createdStaging.isEmpty());
        } finally {
            if (copied != null) SpectrogramStorage.discard(copied);
            source.delete();
        }
    }

    private static Set<String> stagingFiles(File directory) {
        Set<String> names = new HashSet<>();
        File[] entries = directory.listFiles();
        if (entries != null) for (File entry : entries) {
            String name = entry.getName();
            if (name.startsWith("view-") && name.endsWith(".bin")) names.add(name);
        }
        return names;
    }

    @Test public void shutdownFlushFailureReportsSecondaryFinalizationErrorWithoutReplay() throws Exception {
        data.clear();
        beginExport();
        CountDownLatch opened = new CountDownLatch(1), updated = new CountDownLatch(1), stopped = new CountDownLatch(1);
        AtomicInteger writes = new AtomicInteger(), confirmed = new AtomicInteger(), closed = new AtomicInteger();
        AtomicInteger failures = new AtomicInteger();
        AtomicBoolean failSpace = new AtomicBoolean();
        java.util.concurrent.atomic.AtomicReference<Exception> problem = new java.util.concurrent.atomic.AtomicReference<>();
        aswf8.AswfWriter.WriterSession[] session = new aswf8.AswfWriter.WriterSession[1];
        recorder = new SpectrogramRecorder(app, new SpectrogramRecorder.Listener() {
            public void opened() { opened.countDown(); }
            public void updated() {
                // Close the writer after the first append, before shutdown asks it to finalize.
                try { session[0].close(); } catch (IOException e) { throw new AssertionError(e); }
                updated.countDown();
            }
            public void confirmed(long timeMillis) { confirmed.incrementAndGet(); }
            public void closed() { closed.incrementAndGet(); }
            public void failed(Exception e) { failures.incrementAndGet(); problem.set(e); }
        }, path -> {
            if (failSpace.get()) throw new IllegalStateException("Simulated space query failure");
            return Long.MAX_VALUE / 2;
        }, (writer, row) -> {
            session[0] = writer;
            writes.incrementAndGet();
            writer.write(row);
        });
        Spectrum frame = new Spectrum(4).setSpectrum(new long[]{10, 20, 0, 0})
                .setSpectrumTime(10).setSpectrumDate(1700000000000L).setDeviceInfo("detector");
        recorder.frame(frame, "A", 2, false, null, 0, null, SensitivityProfile.NANO8);
        assertTrue(opened.await(10, TimeUnit.SECONDS));
        file = data.archive().tail().file;
        frame.setSpectrum(new long[]{13, 25, 0, 0}).setSpectrumTime(12).setSpectrumDate(1700000002000L);
        recorder.frame(frame, "A", 2, false, null, 0, null, SensitivityProfile.NANO8);
        assertTrue(updated.await(10, TimeUnit.SECONDS));
        failSpace.set(true);
        frame.setSpectrum(new long[]{14, 27, 0, 0}).setSpectrumTime(13).setSpectrumDate(1700000003000L);
        recorder.frame(frame, "A", 2, false, null, 0, null, SensitivityProfile.NANO8);
        shutdownRequested = true;
        recorder.shutdown(stopped::countDown);
        assertTrue(stopped.await(10, TimeUnit.SECONDS));
        Throwable error = problem.get();
        assertNotNull(error);
        assertTrue(error instanceof IllegalStateException);
        assertEquals("Simulated space query failure", error.getMessage());
        assertEquals(1, error.getSuppressed().length);
        assertTrue(error.getSuppressed()[0] instanceof IllegalStateException);
        assertEquals("writer is closed", error.getSuppressed()[0].getMessage());
        assertFalse(recorder.acceptingFrames());
        assertEquals(1, writes.get());
        assertEquals(0, confirmed.get());
        assertEquals(1, closed.get());
        assertEquals(1, failures.get());
        assertTrue(file.isFile());
        assertFalse(SpectrogramStorage.hasReceipt(app, file));
        assertTrue(app.getSharedPreferences("pending-aswf", 0).contains(file.getName()));
        try (aswf8.AswfReader reader = aswf8.AswfReader.openLive(file.getPath())) {
            assertFalse(reader.isComplete());
            assertEquals(1, reader.rowCount());
            assertArrayEquals(new long[]{3, 5, 0, 0}, reader.readRow(0).counts);
            assertEquals(2000000, reader.readRow(0).durationUs);
            assertTrue(data.archive().incomplete);
            assertEquals(1, data.archive().total);
        }
    }

    private enum Stored { NONE, EXACT, SESSION, SEQUENCE, TIME, DURATION, COUNTS, SHORT_TAIL, REPLACED }

    @Test public void partialSuffixAfterExactRowCannotConfirmAnUncertainWrite() throws Exception {
        runFailure(Stored.SHORT_TAIL);
    }

    @Test public void ambiguousReplacementCannotConfirmAnUncertainWrite() throws Exception {
        runFailure(Stored.REPLACED);
    }

    private void runFailure(Stored stored) throws Exception {
        data.clear();
        beginExport();
        CountDownLatch opened = new CountDownLatch(1), failed = new CountDownLatch(1);
        AtomicInteger writes = new AtomicInteger(), failures = new AtomicInteger();
        java.util.concurrent.atomic.AtomicReference<Exception> cause = new java.util.concurrent.atomic.AtomicReference<>();
        recorder = new SpectrogramRecorder(app, new SpectrogramRecorder.Listener() {
            public void opened() { opened.countDown(); }
            public void updated() {}
            public void closed() {}
            public void failed(Exception e) { cause.set(e); failures.incrementAndGet(); failed.countDown(); }
        }, file -> Long.MAX_VALUE / 2, (writer, row) -> {
            writes.incrementAndGet();
            if (stored == Stored.EXACT) writer.write(row);
            else if (stored == Stored.SHORT_TAIL) {
                writer.write(row);
                try (FileOutputStream tail = new FileOutputStream(file, true)) {
                    tail.write('S');
                }
            } else if (stored == Stored.REPLACED) {
                // Simulate another writer replacing the path before the error handler reopens it.
                File other = new File(file.getParentFile(), "replacement-" + UUID.randomUUID() + ".aswf");
                try {
                    try (aswf8.AswfWriter.WriterSession replacement =
                                 aswf8.AswfWriter.createAppendOnly(other.getPath(), 4)) {
                        replacement.write(row);
                    }
                    try (FileOutputStream tail = new FileOutputStream(other, true)) {
                        tail.write(new byte[]{-1, -1, -1, -1});
                    }
                    if (!other.renameTo(file)) throw new IOException("Cannot replace test recording");
                } finally {
                    if (other.exists()) assertTrue(other.delete());
                }
            } else if (stored != Stored.NONE) {
                long[] counts = row.counts.clone();
                if (stored == Stored.COUNTS) counts[1]++;
                writer.write(aswf8.Spectrum.of(row.endTicks + (stored == Stored.TIME ? 10000 : 0),
                        row.durationUs + (stored == Stored.DURATION ? 1 : 0),
                        stored == Stored.SESSION ? 2 : row.session, stored == Stored.SEQUENCE ? 1 : row.sequence,
                        row.grid, counts, row.calibration, row.fields));
            }
            throw new IOException("Simulated uncertain write");
        });
        Spectrum start = new Spectrum(4).setSpectrum(new long[]{10, 20, 0, 0})
                .setSpectrumTime(10).setSpectrumDate(1700000000000L).setDeviceInfo("detector");
        Spectrum end = new Spectrum(4).setSpectrum(new long[]{13, 25, 0, 0})
                .setSpectrumTime(12).setSpectrumDate(1700000002000L).setDeviceInfo("detector");
        recorder.frame(start, "A", 2, false, null, 0, null, SensitivityProfile.NANO8);
        assertTrue(opened.await(10, TimeUnit.SECONDS));
        file = data.archive().tail().file;
        recorder.frame(end, "A", 2, false, null, 0, null, SensitivityProfile.NANO8);
        assertTrue(failed.await(10, TimeUnit.SECONDS));
        assertFalse(recorder.acceptingFrames());
        assertEquals(1, writes.get());
        assertEquals(1, failures.get());
        assertEquals("Simulated uncertain write", cause.get().getMessage());
        assertTrue(file.isFile());
        assertFalse(SpectrogramStorage.hasReceipt(app, file));
        assertTrue(app.getSharedPreferences("pending-aswf", 0).contains(file.getName()));
        try (aswf8.AswfReader reader = aswf8.AswfReader.openLive(file.getPath())) {
            assertFalse(reader.isComplete());
            assertEquals(stored == Stored.NONE ? 0 : 1, reader.rowCount());
            assertEquals(stored == Stored.REPLACED, reader.ambiguousTail());
            if (stored == Stored.SHORT_TAIL) assertEquals(1, reader.incompleteTailBytes());
            if (stored == Stored.REPLACED) assertEquals(4, reader.incompleteTailBytes());
            assertTrue(data.archive().incomplete);
            assertEquals(stored == Stored.EXACT ? 1 : 0, data.archive().total);
            if (stored != Stored.NONE) {
                aswf8.Spectrum row = reader.readRow(0);
                assertArrayEquals(new long[]{3, stored == Stored.COUNTS ? 6 : 5, 0, 0}, row.counts);
                assertEquals(stored == Stored.DURATION ? 2000001 : 2000000, row.durationUs);
                assertEquals(17000000020000000L + (stored == Stored.TIME ? 10000 : 0), row.endTicks);
                assertEquals(stored == Stored.SESSION ? 2 : 1, row.session);
                assertEquals(stored == Stored.SEQUENCE ? 1 : 0, row.sequence);
            }
        }
    }

    @Test public void brokenRecoveryQueuePreservesWriteErrorAndClosesRecorderExactlyOnce() throws Exception {
        brokenQueue(true, false);
    }

    @Test public void brokenPublicationQueueReportsFailureAndKeepsCompletedRecording() throws Exception {
        brokenQueue(false, false);
    }

    @Test public void recurringPreferenceFailureCannotSuppressItselfOnClose() throws Exception {
        brokenQueue(true, true);
    }

    private void brokenQueue(boolean failWrite, boolean sameFailure) throws Exception {
        data.clear();
        beginExport();
        SpectrogramStorage.conversionStage(app); // initialize storage with the application context
        AtomicBoolean rejectQueue = new AtomicBoolean();
        IllegalStateException registryError = new IllegalStateException("Recovery preferences unavailable");
        IOException writeError = new IOException("Uncertain row");
        Context context = new android.app.Application() {
            { attachBaseContext(app); }
            @Override public Context getApplicationContext() { return this; }
            @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                if ("pending-aswf".equals(name) && rejectQueue.compareAndSet(true, false)) throw registryError;
                return super.getSharedPreferences(name, mode);
            }
        };
        CountDownLatch opened = new CountDownLatch(1), done = new CountDownLatch(1);
        AtomicInteger closed = new AtomicInteger(), failures = new AtomicInteger();
        java.util.concurrent.atomic.AtomicReference<Throwable> escaped = new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicReference<Exception> cause = new java.util.concurrent.atomic.AtomicReference<>();
        recorder = new SpectrogramRecorder(context, new SpectrogramRecorder.Listener() {
            public void opened() { opened.countDown(); }
            public void updated() {}
            public void closed() { closed.incrementAndGet(); }
            public void failed(Exception e) { cause.set(e); failures.incrementAndGet(); done.countDown(); }
        }, target -> Long.MAX_VALUE / 2, (writer, row) -> {
            // Observe an uncaught error only on this recorder's dedicated worker.
            Thread.currentThread().setUncaughtExceptionHandler((thread, error) -> {
                escaped.set(error);
                done.countDown();
            });
            rejectQueue.set(true);
            if (sameFailure) throw registryError;
            if (failWrite) throw writeError;
            writer.write(row);
        });
        Spectrum first = new Spectrum(4).setSpectrum(new long[]{10, 20, 0, 0})
                .setSpectrumTime(10).setSpectrumDate(1700000000000L).setDeviceInfo("detector");
        Spectrum second = new Spectrum(4).setSpectrum(new long[]{13, 25, 0, 0})
                .setSpectrumTime(12).setSpectrumDate(1700000002000L).setDeviceInfo("detector");
        recorder.frame(first, "A", 2, false, null, 0, null, SensitivityProfile.NANO8);
        if (!opened.await(5, TimeUnit.SECONDS)) throw new AssertionError("Failed to open", cause.get());
        file = data.archive().tail().file;
        recorder.frame(second, "A", 2, false, null, 0, null, SensitivityProfile.NANO8);
        if (!failWrite) recorder.boundary(false);
        assertTrue(done.await(10, TimeUnit.SECONDS));
        if (failWrite) assertFalse(recorder.acceptingFrames());
        shutdownRequested = true;
        CountDownLatch stopped = new CountDownLatch(1);
        recorder.shutdown(stopped::countDown);
        assertTrue(stopped.await(10, TimeUnit.SECONDS));
        assertNull("Recovery error escaped the recorder", escaped.get());
        if (sameFailure) {
            assertSame(registryError, cause.get());
            assertEquals(0, registryError.getSuppressed().length);
        } else if (failWrite) {
            assertSame(writeError, cause.get());
            assertTrue(java.util.Arrays.asList(cause.get().getSuppressed()).contains(registryError));
        } else {
            assertSame(registryError, cause.get());
        }
        assertEquals(1, failures.get());
        assertEquals(1, closed.get());
        assertEquals(failWrite, data.archive().incomplete);
        assertTrue(file.isFile());
        try (aswf8.AswfReader reader = aswf8.AswfReader.openLive(file.getPath())) {
            assertEquals(!failWrite, reader.isComplete());
            assertEquals(failWrite ? 0 : 1, reader.rowCount());
            if (!failWrite) assertArrayEquals(new long[]{3, 5, 0, 0}, reader.readRow(0).counts);
        }
        // Re-register the orphan as startup would. A leaked live claim hides it from recovery.
        SpectrogramStorage.retainInterrupted(app, file, null);
        long deadline = android.os.SystemClock.elapsedRealtime() + 5000;
        while (!SpectrogramStorage.interrupted(app).contains(file)
                && android.os.SystemClock.elapsedRealtime() < deadline) {
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        }
        assertTrue(SpectrogramStorage.interrupted(app).contains(file));
    }

    @Test public void failureBeforeWriteRetainsInterruptedFile() throws Exception { runFailure(Stored.NONE); }
    @Test public void failureAfterWriteDoesNotReplayCommittedRow() throws Exception { runFailure(Stored.EXACT); }
    @Test public void anotherSessionDoesNotConfirmAnUncertainWrite() throws Exception { runFailure(Stored.SESSION); }
    @Test public void anotherSequenceDoesNotConfirmAnUncertainWrite() throws Exception { runFailure(Stored.SEQUENCE); }
    @Test public void anotherTimestampDoesNotConfirmAnUncertainWrite() throws Exception { runFailure(Stored.TIME); }
    @Test public void anotherDurationDoesNotConfirmAnUncertainWrite() throws Exception { runFailure(Stored.DURATION); }
    @Test public void differentCountsDoesNotConfirmAnUncertainWrite() throws Exception { runFailure(Stored.COUNTS); }

    @Test public void retryDirectoryFailureCompletesCallbackAndLeavesRecordingReadyForRetry() throws Exception {
        data.clear();
        file = pendingIncompleteRecording("Spectrogram-RetryBlocked-" + UUID.randomUUID() + ".aswf");
        final byte[] original = java.nio.file.Files.readAllBytes(file.toPath());
        queueForRetry(file, 1);
        SharedPreferences pending = app.getSharedPreferences("pending-aswf", 0);
        SharedPreferences published = app.getSharedPreferences("published-aswf", 0);
        SharedPreferences destinations = app.getSharedPreferences("live-aswf-documents", 0);
        String previousDirectory = workingDirectoryPreference();
        Uri tree = SpectrogramTestDocuments.grant(app);
        File isolated = new File(app.getCacheDir(), "retry-isolated-" + UUID.randomUUID());
        try {
            setWorkingDirectoryPreference(tree.toString());
            assertTrue(isolated.mkdirs());
            File blocked = new File(isolated, "spectrograms");
            try (FileOutputStream out = new FileOutputStream(blocked)) { out.write(42); }
            Context broken = new ContextWrapper(app) {
                @Override public Context getApplicationContext() { return this; }
                @Override public File getFilesDir() { return isolated; }
            };
            CountDownLatch callback = new CountDownLatch(1);
            SpectrogramStorage.retry(broken, callback::countDown);
            assertTrue("Retry callback must complete after a directory failure", callback.await(10, TimeUnit.SECONDS));
            assertTrue(file.isFile());
            assertArrayEquals(original, java.nio.file.Files.readAllBytes(file.toPath()));
            assertEquals(1L, pending.getLong(file.getName(), Long.MIN_VALUE));
            assertFalse(published.contains(file.getName()));
            assertFalse(destinations.contains(file.getName()));
            assertFalse(SpectrogramStorage.hasReceipt(app, file));
            assertEquals(tree.toString(), workingDirectoryPreference());
            assertNull(fixtureDocument(tree, file.getName()));
            assertNull(fixtureDocument(tree, file.getName() + ".damaged"));
        } finally {
            try { deleteDirectory(isolated); }
            finally { setWorkingDirectoryPreference(previousDirectory); }
        }
    }

    @Test public void retryPublicationFailureCompletesCallbackAndNextAttemptPublishesDamagedCopy() throws Exception {
        data.clear();
        file = pendingIncompleteRecording("Spectrogram-RetryDamaged-" + UUID.randomUUID() + ".aswf");
        final byte[] original = java.nio.file.Files.readAllBytes(file.toPath());
        queueForRetry(file, 1);
        SharedPreferences pending = app.getSharedPreferences("pending-aswf", 0);
        SharedPreferences published = app.getSharedPreferences("published-aswf", 0);
        SharedPreferences destinations = app.getSharedPreferences("live-aswf-documents", 0);
        String previousDirectory = workingDirectoryPreference();
        Uri tree = SpectrogramTestDocuments.grant(app);
        try {
            setWorkingDirectoryPreference(null);
            CountDownLatch failed = new CountDownLatch(1);
            SpectrogramStorage.retry(app, failed::countDown);
            assertTrue("Retry callback must complete after publication fails", failed.await(10, TimeUnit.SECONDS));
            assertTrue(file.isFile());
            assertArrayEquals(original, java.nio.file.Files.readAllBytes(file.toPath()));
            assertEquals(1L, pending.getLong(file.getName(), Long.MIN_VALUE));
            assertFalse(published.contains(file.getName()));
            assertFalse(destinations.contains(file.getName()));
            assertFalse(SpectrogramStorage.hasReceipt(app, file));
            assertNull(workingDirectoryPreference());
            assertNull(fixtureDocument(tree, file.getName()));
            assertNull(fixtureDocument(tree, file.getName() + ".damaged"));

            setWorkingDirectoryPreference(tree.toString());
            CountDownLatch retried = new CountDownLatch(1);
            SpectrogramStorage.retry(app, retried::countDown);
            assertTrue("Next retry callback must complete", retried.await(10, TimeUnit.SECONDS));
            assertTrue(file.isFile());
            assertArrayEquals(original, java.nio.file.Files.readAllBytes(file.toPath()));
            assertFalse(pending.contains(file.getName()));
            assertEquals(Boolean.TRUE, published.getAll().get(file.getName()));
            assertFalse(destinations.contains(file.getName()));
            assertFalse(SpectrogramStorage.hasReceipt(app, file));
            assertEquals(tree.toString(), workingDirectoryPreference());
            DocumentFile damaged = fixtureDocument(tree, file.getName() + ".damaged");
            assertNotNull("Incomplete native recording must produce a damaged backup", damaged);
            assertTrue(damaged.isFile());
            assertArrayEquals(original, documentBytes(damaged.getUri()));
            assertNull("The undamaged destination name must not be used", fixtureDocument(tree, file.getName()));
            try (aswf8.AswfReader reader = aswf8.AswfReader.openLive(file.getPath())) {
                assertFalse(reader.isComplete());
                assertEquals(1, reader.rowCount());
                assertArrayEquals(new long[]{3, 5, 0, 0}, reader.readRow(0).counts);
            }

            CountDownLatch repeated = new CountDownLatch(1);
            SpectrogramStorage.retry(app, repeated::countDown);
            assertTrue("Repeated retry callback must complete", repeated.await(10, TimeUnit.SECONDS));
            assertEquals(1, fixtureMatches(tree, file.getName()));
            assertEquals(Boolean.TRUE, published.getAll().get(file.getName()));
            assertArrayEquals(original, java.nio.file.Files.readAllBytes(file.toPath()));
        } finally {
            try {
                deleteFixtureDocument(tree, file.getName() + ".damaged");
                deleteFixtureDocument(tree, file.getName());
                assertTrue(published.edit().remove(file.getName()).commit());
                assertTrue(destinations.edit().remove(file.getName()).commit());
            } finally {
                setWorkingDirectoryPreference(previousDirectory);
            }
        }
    }

    @Test public void retryRejectsIncompleteNonNativeRecordingWithoutDamagingDataOrQueue() throws Exception {
        data.clear();
        file = pendingIncompleteRecording("Converted-Retry-" + UUID.randomUUID() + ".aswf");
        final byte[] original = java.nio.file.Files.readAllBytes(file.toPath());
        queueForRetry(file, 1);
        SharedPreferences pending = app.getSharedPreferences("pending-aswf", 0);
        SharedPreferences published = app.getSharedPreferences("published-aswf", 0);
        SharedPreferences destinations = app.getSharedPreferences("live-aswf-documents", 0);
        SharedPreferences origins = app.getSharedPreferences("aswf-native", 0);
        String previousDirectory = workingDirectoryPreference();
        Uri tree = SpectrogramTestDocuments.grant(app);
        try {
            setWorkingDirectoryPreference(tree.toString());
            assertFalse(origins.contains(file.getName()));
            CountDownLatch callback = new CountDownLatch(1);
            SpectrogramStorage.retry(app, callback::countDown);
            assertTrue("Retry callback must complete after validation rejection", callback.await(10, TimeUnit.SECONDS));
            assertTrue(file.isFile());
            assertArrayEquals(original, java.nio.file.Files.readAllBytes(file.toPath()));
            assertEquals(1L, pending.getLong(file.getName(), Long.MIN_VALUE));
            assertFalse(published.contains(file.getName()));
            assertFalse(destinations.contains(file.getName()));
            assertFalse(origins.contains(file.getName()));
            assertFalse(SpectrogramStorage.hasReceipt(app, file));
            assertEquals(tree.toString(), workingDirectoryPreference());
            assertNull(fixtureDocument(tree, file.getName()));
            assertNull(fixtureDocument(tree, file.getName() + ".damaged"));
        } finally {
            try {
                deleteFixtureDocument(tree, file.getName() + ".damaged");
                deleteFixtureDocument(tree, file.getName());
            } finally {
                setWorkingDirectoryPreference(previousDirectory);
            }
        }
    }

    @Test public void occupiedDirectDestinationIsPreservedAndNextRecordingCompletes() throws Exception {
        Uri tree = SpectrogramTestDocuments.grant(app);
        String prefix = "Run" + System.nanoTime();
        String blockedName = prefix + "Occupied-1.aswf", okName = prefix + "Ready-1.aswf";
        SharedPreferences direct = app.getSharedPreferences("aswf-direct", 0);
        SpectrogramDirect created = null;
        try {
            try {
                SpectrogramDirect.create(app, tree.toString(), blockedName);
                fail("An occupied direct destination must be rejected");
            } catch (IOException expected) {
                assertEquals("Not an empty regular ASWF destination", expected.getMessage());
            }
            DocumentFile occupied = fixtureDocument(tree, blockedName);
            assertNotNull(occupied);
            assertArrayEquals(new byte[]{42}, documentBytes(occupied.getUri()));
            created = SpectrogramDirect.create(app, tree.toString(), okName);
            org.json.JSONObject meta = metadata(okName).put("recording_id", created.id);
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createDocument(
                    created.input.getChannel(), created.output.getChannel(), meta, 4, new long[]{10, 20, 0, 0})) {
                writer.write(aswf8.Spectrum.of(17000000020000000L, 2000000L, 1, 0, 0,
                        new long[]{3, 5, 0, 0}, null, null));
                writer.complete();
            }
            File written = created.file;
            created.wrote();
            created.close();
            created = null;
            SpectrogramDirect.finished(app, written);
            DocumentFile next = fixtureDocument(tree, okName);
            assertNotNull(next);
            assertCompleteDocument(next.getUri());
        } finally {
            if (created != null) try { created.close(); } catch (IOException ignored) {}
            deleteFixtureDocument(tree, blockedName);
            deleteFixtureDocument(tree, okName);
            assertTrue(direct.edit().remove(blockedName).remove(okName)
                    .remove("id/" + blockedName).remove("id/" + okName)
                    .remove("writing/" + blockedName).remove("writing/" + okName).commit());
        }
    }

    @Test public void livePublicationPreservesOccupiedDestinationAndNextPublicationCompletes() throws Exception {
        Uri tree = SpectrogramTestDocuments.grant(app);
        String previousDirectory = workingDirectoryPreference();
        String prefix = "Run" + System.nanoTime();
        String blockedName = prefix + "Occupied-1.aswf", okName = prefix + "Live-1.aswf";
        File blockedSource = new File(app.getCacheDir(), blockedName), okSource = new File(app.getCacheDir(), okName);
        SharedPreferences destinations = app.getSharedPreferences("live-aswf-documents", 0);
        try {
            setWorkingDirectoryPreference(tree.toString());
            publishLive(blockedSource, blockedName);
            DocumentFile occupied = fixtureDocument(tree, blockedName);
            assertNotNull(occupied);
            assertArrayEquals(new byte[]{42}, documentBytes(occupied.getUri()));
            try (aswf8.AswfReader reader = aswf8.AswfReader.open(blockedSource.getPath())) {
                assertTrue(reader.isComplete());
                assertEquals(1, reader.rowCount());
            }
            publishLive(okSource, okName);
            DocumentFile next = fixtureDocument(tree, okName);
            assertNotNull(next);
            assertTrue(next.isFile());
            assertCompleteDocument(next.getUri());
        } finally {
            try {
                deleteFixtureDocument(tree, blockedName);
                deleteFixtureDocument(tree, okName);
                assertTrue(destinations.edit().remove(blockedName).remove(okName).commit());
                assertTrue(blockedSource.delete() || !blockedSource.exists());
                assertTrue(okSource.delete() || !okSource.exists());
            } finally { setWorkingDirectoryPreference(previousDirectory); }
        }
    }

    @Test public void concurrentExportsRetainReleasedImportsUntilLastLeaseEnds() throws Exception {
        checkImportRetention(false);
    }

    @Test public void releaseExceptKeepsSelectedImportWhileOtherImportsAndPendingAreUntouched() throws Exception {
        checkImportRetention(true);
    }

    private int activeExports;

    private void beginExport() {
        SpectrogramStorage.beginExport();
        activeExports++;
    }

    private void endExport() {
        SpectrogramStorage.endExport();
        activeExports--;
    }

    private void checkImportRetention(boolean keepFirst) throws Exception {
        List<File> staged = new ArrayList<>();
        try {
            beginExport();
            byte[] firstBytes = {11, 12, 13, 14};
            byte[] secondBytes = {21, 22, 23, 24};
            File first = importFile(firstBytes, staged);
            File second = importFile(secondBytes, staged);
            byte[] pendingBytes = {31, 32, 33};
            file = pendingFile(pendingBytes, 17);
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(ownedImport(first));
            archive.append(ownedImport(second));

            beginExport();
            if (keepFirst) archive.releaseExcept(first);
            else archive.releaseImports();
            while (activeExports > 0) {
                assertKept(first, firstBytes);
                assertKept(second, secondBytes);
                assertPendingKept(pendingBytes, 17);
                endExport();
            }
            if (keepFirst) assertKept(first, firstBytes);
            else assertFalse("First import must be removed after the last export", first.exists());
            assertFalse("Second import must be removed after the last export", second.exists());
            assertPendingKept(pendingBytes, 17);
        } finally {
            for (File imported : staged) SpectrogramStorage.discard(imported);
        }
    }

    private File importFile(byte[] content, List<File> staged) throws Exception {
        File source = File.createTempFile("import-source-", ".bin", app.getCacheDir());
        try {
            try (FileOutputStream out = new FileOutputStream(source)) { out.write(content); }
            File copied = SpectrogramStorage.copy(app, Uri.fromFile(source), new CancellationToken(), total -> {});
            staged.add(copied);
            return copied;
        } finally {
            assertTrue(source.delete());
        }
    }

    private File pendingFile(byte[] content, long rows) throws Exception {
        File directory = new File(app.getFilesDir(), "spectrograms");
        assertTrue(directory.isDirectory() || directory.mkdirs());
        File pending = new File(directory, "Pending-" + UUID.randomUUID() + ".aswf");
        try (FileOutputStream out = new FileOutputStream(pending)) { out.write(content); }
        try {
            assertTrue(app.getSharedPreferences("pending-aswf", 0).edit()
                    .putLong(pending.getName(), rows).commit());
            return pending;
        } catch (RuntimeException | Error failure) {
            SpectrogramStorage.discard(pending);
            throw failure;
        }
    }

    private static SpectrogramArchive.Part ownedImport(File file) {
        SpectrogramArchive.Part part = new SpectrogramArchive.Part(file, "detector", 4, 2);
        part.owned = true;
        return part;
    }

    private static void assertKept(File target, byte[] expected) throws IOException {
        assertTrue("File must remain present: " + target.getName(), target.isFile());
        assertArrayEquals("File content must remain untouched: " + target.getName(), expected,
                java.nio.file.Files.readAllBytes(target.toPath()));
    }

    private void assertPendingKept(byte[] bytes, long rows) throws IOException {
        assertKept(file, bytes);
        assertEquals(rows, app.getSharedPreferences("pending-aswf", 0).getLong(file.getName(), Long.MIN_VALUE));
    }

    private File pendingIncompleteRecording(String name) throws Exception {
        File directory = new File(app.getFilesDir(), "spectrograms");
        assertTrue(directory.isDirectory() || directory.mkdirs());
        File target = new File(directory, name);
        assertFalse(target.exists());
        org.json.JSONArray calibration = new org.json.JSONArray()
                .put(1.0).put(0.0).put(0.0).put(0.0);
        org.json.JSONObject original = new org.json.JSONObject()
                .put("device_id", "detector")
                .put("dose_source", "Atom Spectra non-compensated delta")
                .put("gap_before", false);
        org.json.JSONObject metadata = new org.json.JSONObject()
                .put("kind", "segment")
                .put("source", "native")
                .put("base_us", "10000000")
                .put("model", "detector")
                .put("title", "retry")
                .put("original", original)
                .put("calibration", calibration);
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(
                target.getAbsolutePath(), metadata, 4, new long[]{10, 20, 0, 0})) {
            writer.write(aswf8.Spectrum.of(17000000020000000L, 2000000L, 1, 0, 0,
                    new long[]{3, 5, 0, 0}, null, null));
        }
        try (aswf8.AswfReader reader = aswf8.AswfReader.openLive(target.getAbsolutePath())) {
            assertFalse(reader.isComplete());
            assertEquals(1, reader.rowCount());
            assertArrayEquals(new long[]{3, 5, 0, 0}, reader.readRow(0).counts);
        }
        return target;
    }

    private void queueForRetry(File target, long expectedRows) {
        assertTrue("Cannot queue recording for retry", app.getSharedPreferences("pending-aswf", 0).edit()
                .putLong(target.getName(), expectedRows).commit());
    }

    private String workingDirectoryPreference() {
        return PrefHelper.getASSharedPreferences(app)
                .getString(Constants.CONFIG.CONF_DIRECTORY_SELECTED, null);
    }

    private void setWorkingDirectoryPreference(String directory) {
        SharedPreferences.Editor editor = PrefHelper.getASSharedPreferences(app).edit();
        if (directory == null) editor.remove(Constants.CONFIG.CONF_DIRECTORY_SELECTED);
        else editor.putString(Constants.CONFIG.CONF_DIRECTORY_SELECTED, directory);
        assertTrue("Cannot configure test working directory", editor.commit());
    }

    private DocumentFile fixtureDocument(Uri tree, String name) {
        DocumentFile root = DocumentFile.fromTreeUri(app, tree);
        if (root == null) return null;
        DocumentFile[] children = root.listFiles();
        if (children != null) for (DocumentFile child : children) {
            if (name.equals(child.getName())) return child;
        }
        return null;
    }

    private int fixtureMatches(Uri tree, String prefix) {
        DocumentFile root = DocumentFile.fromTreeUri(app, tree);
        if (root == null) return 0;
        int matches = 0;
        DocumentFile[] children = root.listFiles();
        if (children != null) for (DocumentFile child : children) {
            String name = child.getName();
            if (name != null && name.startsWith(prefix)) matches++;
        }
        return matches;
    }

    private void deleteFixtureDocument(Uri tree, String name) {
        DocumentFile document = fixtureDocument(tree, name);
        if (document != null) assertTrue("Cannot remove test document " + name, document.delete());
    }

    private byte[] documentBytes(Uri uri) throws IOException {
        try (java.io.InputStream input = app.getContentResolver().openInputStream(uri);
             java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream()) {
            if (input == null) throw new IOException("Missing test document " + uri);
            byte[] buffer = new byte[4096];
            int read;
            while ((read = input.read(buffer)) != -1) output.write(buffer, 0, read);
            return output.toByteArray();
        }
    }

    private void publishLive(File source, String title) throws Exception {
        CountDownLatch finished = new CountDownLatch(1);
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(
                source.getAbsolutePath(), metadata(title), 4, new long[]{10, 20, 0, 0})) {
            writer.write(aswf8.Spectrum.of(17000000020000000L, 2000000L, 1, 0, 0,
                    new long[]{3, 5, 0, 0}, null, null));
            writer.complete();
            SpectrogramPublication publication = new SpectrogramPublication(app, source);
            publication.update(writer);
            publication.finish(finished::countDown);
            assertTrue(finished.await(10, TimeUnit.SECONDS));
        }
    }

    private static org.json.JSONObject metadata(String title) throws Exception {
        org.json.JSONArray calibration = new org.json.JSONArray().put(1.0).put(0.0).put(0.0).put(0.0);
        org.json.JSONObject original = new org.json.JSONObject()
                .put("device_id", "detector").put("dose_source", "Atom Spectra non-compensated delta").put("gap_before", false);
        return new org.json.JSONObject().put("kind", "segment").put("source", "native").put("base_us", "10000000")
                .put("model", "detector").put("title", title).put("original", original).put("calibration", calibration);
    }

    private void assertCompleteDocument(Uri uri) throws Exception {
        File readback = File.createTempFile("write-readback-", ".aswf", app.getCacheDir());
        try {
            try (FileOutputStream out = new FileOutputStream(readback)) { out.write(documentBytes(uri)); }
            try (aswf8.AswfReader reader = aswf8.AswfReader.open(readback.getPath())) {
                assertTrue(reader.isComplete());
                assertEquals(1, reader.rowCount());
                assertArrayEquals(new long[]{3, 5, 0, 0}, reader.readRow(0).counts);
                assertEquals(2000000, reader.readRow(0).durationUs);
            }
        } finally { assertTrue(readback.delete()); }
    }

    private static void deleteDirectory(File directory) {
        File[] children = directory.listFiles();
        if (children != null) for (File child : children) deleteDirectory(child);
        assertTrue("Cannot remove test directory " + directory, directory.delete() || !directory.exists());
    }
}