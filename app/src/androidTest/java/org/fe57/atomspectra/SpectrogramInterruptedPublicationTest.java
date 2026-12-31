package org.fe57.atomspectra;

import android.content.Context;
import android.net.Uri;
import android.os.SystemClock;
import androidx.test.platform.app.InstrumentationRegistry;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import android.content.SharedPreferences;
import androidx.documentfile.provider.DocumentFile;
import android.util.Base64;
import java.io.FileOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

/** Recovered copies retain the original and publish independently. */
public class SpectrogramInterruptedPublicationTest {
    private final Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();

    @org.junit.Before public void bindDirectDocumentsToApplicationDirectory() {
        // A sandbox Application must never become the process-wide owner of direct SAF documents.
        SpectrogramDirect.resolve(app, new File(app.getFilesDir(), "spectrograms"));
    }

    private byte[] bytes(File file) throws Exception {
        try (FileInputStream in = new FileInputStream(file); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }

    @org.junit.Rule public org.junit.rules.TemporaryFolder sandbox =
            new org.junit.rules.TemporaryFolder(app.getCacheDir());

    @Test public void coldStartRecoversRegisteredStageFindsOrphansAndRemovesOnlyDisposableCopies() throws Exception {
        String prefix = "aswf-scan-" + UUID.randomUUID() + "-";
        Set<String> preferences = Collections.synchronizedSet(new HashSet<>());
        Context isolated = isolatedContext(prefix, preferences);
        File dir = sandbox.newFolder("spectrograms");
        File imports = sandbox.newFolder("spectrogram-import");
        File recovered = new File(dir, "Recovered-existing.aswf");
        File staged = new File(dir, recovered.getName() + ".recovering");
        File orphan = new File(dir, "Spectrogram-orphan.aswf");
        File converted = new File(dir, "Converted-orphan.aswf");
        File foreign = new File(dir, "unknown.aswf");
        File unrelated = new File(imports, "unrelated.bin");
        File transientCopy = new File(imports, "view-transient.bin");
        File incomplete = new File(dir, "tmp.aswf.converting");
        File unregistered = new File(dir, "tmp.aswf.recovering");
        for (File f : new File[]{staged, orphan, converted, foreign}) {
            try (aswf8.AswfWriter.WriterSession w = aswf8.AswfWriter.createLive(f.getPath(), 3)) {
                w.write(new long[]{1, 2, 3}, 1000000);
                if (f != orphan) w.complete();
            }
        }
        byte[] expected = bytes(staged), original = bytes(orphan);
        for (File f : new File[]{unrelated, transientCopy, incomplete, unregistered}) assertTrue(f.createNewFile());
        assertTrue(isolated.getSharedPreferences("aswf-series", 0).edit()
                .putString("existing", recovered.getName()).commit());
        android.content.SharedPreferences origins = isolated.getSharedPreferences("aswf-native", 0);
        assertTrue(origins.edit().putBoolean("unused.aswf", true).putBoolean("reserved.aswf", true).commit());
        assertTrue(isolated.getSharedPreferences("live-aswf-documents", 0).edit()
                .putString("reserved.aswf", "content://test/reserved").commit());

        // The two process-wide initialization flags and retained names are protected by
        // their respective class monitors. Restore the running application's exact state.
        synchronized (SpectrogramStorage.class) {
            synchronized (SpectrogramCatalog.class) {
                try (ColdState cold = ColdState.reset()) {
                    java.util.List<File> interrupted = SpectrogramStorage.interrupted(isolated);
                    assertEquals(2, interrupted.size());
                    assertTrue(interrupted.contains(orphan));
                    assertTrue(interrupted.contains(recovered));
                    assertArrayEquals(expected, bytes(recovered));
                    assertArrayEquals(original, bytes(orphan));
                    assertEquals("existing", SpectrogramCatalog.id(isolated, recovered));
                    assertNotNull(SpectrogramCatalog.id(isolated, orphan));
                    assertNotNull(SpectrogramCatalog.id(isolated, converted));
                    assertTrue(SpectrogramStorage.hasPending(isolated));
                    assertEquals(-1L, isolated.getSharedPreferences("pending-aswf", 0)
                            .getLong(converted.getName(), 0));
                    assertFalse(origins.contains("unused.aswf"));
                    assertTrue(origins.contains("reserved.aswf"));
                    assertTrue(unrelated.isFile() && foreign.isFile());
                    for (File f : new File[]{staged, transientCopy, incomplete, unregistered})
                        assertFalse(f.getName(), f.exists());
                    assertEquals(interrupted, SpectrogramStorage.interrupted(isolated));
                } finally {
                    forgetPreferences(preferences);
                }
            }
        }
    }

    @Test public void recoveredCopyPublishesWithoutChangingInterruptedOriginal() throws Exception {
        String identity = UUID.randomUUID().toString();
        File original = SpectrogramStorage.newRecording(app);
        File destination = File.createTempFile("verified-", ".aswf", app.getCacheDir());
        File copy = null;
        SpectrogramStorage.beginExport();
        try {
            JSONObject meta = new JSONObject().put("source", "native").put("kind", "segment")
                    .put("base_us", "0").put("calibration", new JSONArray().put(0).put(1))
                    .put("original", new JSONObject().put("device_id", identity));
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(
                    original.getPath(), meta, 3, new long[]{0, 0, 0})) {
                writer.write(new long[]{1, 2, 3}, 1000000);
                writer.syncCheckpoint();
                writer.write(new long[]{4, 5, 6}, 2000000);
            }
            SpectrogramCatalog.register(app, original, identity);
            SpectrogramStorage.retainInterrupted(app, original, null);
            assertTrue(SpectrogramStorage.interrupted(app).contains(original));
            byte[] before = bytes(original);
            File stage = SpectrogramRecovery.recoverCopy(app, original);
            copy = SpectrogramCatalog.replace(app, original, stage);
            // Bind an independent test destination before the asynchronous publication.
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(destination)) {
                out.write(bytes(copy));
            }
            SpectrogramStorage.bind(app, copy, Uri.fromFile(destination));
            SpectrogramStorage.recovered(app, original, copy);
            long end = SystemClock.elapsedRealtime() + 15000;
            while (!SpectrogramStorage.hasReceipt(app, copy) && SystemClock.elapsedRealtime() < end)
                SystemClock.sleep(25);
            assertTrue(SpectrogramStorage.hasReceipt(app, copy));
            assertFalse(SpectrogramStorage.interrupted(app).contains(original));
            assertArrayEquals(before, bytes(original));
            assertArrayEquals(bytes(copy), bytes(destination));
            try (aswf8.AswfReader reader = aswf8.AswfReader.open(copy.getPath())) {
                assertTrue(reader.isComplete());
                assertEquals(2, reader.rowCount());
                assertArrayEquals(new long[]{1, 2, 3}, reader.readRow(0).counts);
                assertArrayEquals(new long[]{4, 5, 6}, reader.readRow(1).counts);
            }
        } finally {
            SpectrogramStorage.endExport();
            assertTrue(destination.delete());
        }
    }

    /** A test Application keeps the process-wide storage context isolated during async retries. */
    private static final class IsolatedApplication extends android.app.Application {
        private final File root;
        private final String prefix;
        private final Set<String> accounts;

        IsolatedApplication(Context base, File root, String prefix, Set<String> accounts) {
            attachBaseContext(base);
            this.root = root;
            this.prefix = prefix;
            this.accounts = accounts;
        }

        @Override public File getFilesDir() { return root; }
        @Override public Context getApplicationContext() { return this; }

        @Override public SharedPreferences getSharedPreferences(String name, int mode) {
            String scoped = prefix + name;
            accounts.add(scoped);
            return getBaseContext().getSharedPreferences(scoped, mode);
        }
    }

    private Context isolatedContext(String prefix, Set<String> accounts) {
        return new IsolatedApplication(app, sandbox.getRoot(), prefix, accounts);
    }

    private void forgetPreferences(Set<String> accounts) {
        for (String name : accounts) {
            if (android.os.Build.VERSION.SDK_INT >= 24) app.deleteSharedPreferences(name);
            else app.getSharedPreferences(name, 0).edit().clear().commit();
        }
    }

    private static void write(File file, byte[] data) throws IOException {
        try (FileOutputStream out = new FileOutputStream(file)) { out.write(data); }
    }

    /** Reset only process-wide discovery state, then restore the exact prior state after each scenario. */
    private static final class ColdState implements AutoCloseable {
        private final java.lang.reflect.Field storageInitialized;
        private final java.lang.reflect.Field catalogInitialized;
        private final java.lang.reflect.Field context;
        private final boolean wasStorage, wasCatalog;
        private final Object previousContext;
        private final Set<File> retained;
        private final Set<File> saved;

        @SuppressWarnings("unchecked")
        ColdState() throws Exception {
            storageInitialized = SpectrogramStorage.class.getDeclaredField("initialized");
            catalogInitialized = SpectrogramCatalog.class.getDeclaredField("initialized");
            java.lang.reflect.Field names = SpectrogramCatalog.class.getDeclaredField("retained");
            context = SpectrogramStorage.class.getDeclaredField("app");
            for (java.lang.reflect.Field f : new java.lang.reflect.Field[]{
                    storageInitialized, catalogInitialized, names, context}) f.setAccessible(true);
            synchronized (SpectrogramStorage.class) {
                synchronized (SpectrogramCatalog.class) {
                    wasStorage = storageInitialized.getBoolean(null);
                    wasCatalog = catalogInitialized.getBoolean(null);
                    previousContext = context.get(null);
                    retained = (Set<File>) names.get(null);
                    saved = new HashSet<>(retained);
                    retained.clear();
                    storageInitialized.setBoolean(null, false);
                    catalogInitialized.setBoolean(null, false);
                }
            }
        }

        static ColdState reset() throws Exception { return new ColdState(); }

        @Override public void close() throws Exception {
            synchronized (SpectrogramStorage.class) {
                synchronized (SpectrogramCatalog.class) {
                    retained.clear();
                    retained.addAll(saved);
                    storageInitialized.setBoolean(null, wasStorage);
                    catalogInitialized.setBoolean(null, wasCatalog);
                    context.set(null, previousContext);
                }
            }
        }
    }

    private static JSONObject nativeMetadata(String identity) throws Exception {
        return new JSONObject().put("source", "native").put("kind", "segment")
                .put("base_us", "0").put("calibration", new JSONArray().put(0).put(1))
                .put("original", new JSONObject().put("device_id", identity));
    }

    // published() removes the queue marker before clearing the live binding.
    // The main thread can receive the first callback between those two writes.
    private static void awaitPublicationCleanup(Context context, File file, Runnable publish) throws Exception {
        SharedPreferences pending = context.getSharedPreferences("pending-aswf", 0);
        SharedPreferences destinations = context.getSharedPreferences("live-aswf-documents", 0);
        CountDownLatch pendingCleared = new CountDownLatch(1);
        CountDownLatch bindingCleared = new CountDownLatch(1);
        SharedPreferences.OnSharedPreferenceChangeListener watchPending = (prefs, key) -> {
            if (file.getName().equals(key) && !prefs.contains(key)) pendingCleared.countDown();
        };
        SharedPreferences.OnSharedPreferenceChangeListener watchBinding = (prefs, key) -> {
            if (file.getName().equals(key) && !prefs.contains(key)) bindingCleared.countDown();
        };
        pending.registerOnSharedPreferenceChangeListener(watchPending);
        destinations.registerOnSharedPreferenceChangeListener(watchBinding);
        try {
            publish.run();
            assertTrue("Publication did not clear its pending marker", pendingCleared.await(20, TimeUnit.SECONDS));
            assertTrue("Publication did not clear its live binding", bindingCleared.await(20, TimeUnit.SECONDS));
        } finally {
            pending.unregisterOnSharedPreferenceChangeListener(watchPending);
            destinations.unregisterOnSharedPreferenceChangeListener(watchBinding);
        }
    }

    @Test public void interruptedVerificationPublishesCompletedRecordingAndRetryKeepsUnfinishedTail() throws Exception {
        String prefix = "aswf-retry-" + UUID.randomUUID() + "-";
        Set<String> accounts = Collections.synchronizedSet(new HashSet<>());
        Context isolated = isolatedContext(prefix, accounts);
        SpectrogramStorage.beginExport();
        try (ColdState cold = ColdState.reset()) {
            File destination = new File(sandbox.getRoot(), "published-copy.aswf");
            String identity = UUID.randomUUID().toString();
            String series = "retry-series-" + UUID.randomUUID();
            File complete = SpectrogramStorage.newRecording(isolated, "complete", 1700000000000L);
            File interrupted = SpectrogramStorage.newRecording(isolated, "interrupted", 1700000000000L);
            JSONObject metadata = nativeMetadata(identity);
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(
                    complete.getPath(), metadata, 3, new long[]{0, 0, 0})) {
                writer.write(new long[]{11, 12, 13}, 1000000);
                writer.complete();
            }
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(
                    interrupted.getPath(), metadata, 3, new long[]{0, 0, 0})) {
                writer.write(new long[]{1, 2, 3}, 1000000);
                writer.syncCheckpoint();
                writer.write(new long[]{4, 5, 6}, 2000000);
            }
            byte[] completeBefore = bytes(complete), tailBefore = bytes(interrupted);
            write(destination, completeBefore);
            SpectrogramStorage.bind(isolated, complete, Uri.fromFile(destination));
            SpectrogramCatalog.register(isolated, interrupted, series);
            SpectrogramStorage.retainInterrupted(isolated, complete, null);
            SpectrogramStorage.retainInterrupted(isolated, interrupted, null);
            SharedPreferences pending = isolated.getSharedPreferences("pending-aswf", 0);
            assertEquals(-2L, pending.getLong(complete.getName(), 0));
            assertEquals(-2L, pending.getLong(interrupted.getName(), 0));

            // Publishing with the interrupted-row marker still verifies a closed native recording.
            awaitPublicationCleanup(isolated, complete, () -> SpectrogramStorage.publishLater(isolated, complete, -2));

            // A closed native recording with a bound matching copy is verified and published.
            assertArrayEquals(completeBefore, bytes(complete));
            assertArrayEquals(completeBefore, bytes(destination));
            assertTrue(SpectrogramStorage.hasReceipt(isolated, complete));
            assertEquals(-1L, pending.getLong(complete.getName(), -1));
            assertFalse(isolated.getSharedPreferences("live-aswf-documents", 0).contains(complete.getName()));
            String proof = isolated.getSharedPreferences("published-aswf", 0).getString(complete.getName(), null);
            assertNotNull(proof);
            JSONObject record = new JSONObject(proof);
            assertEquals(Uri.fromFile(destination).toString(), record.getString("uri"));
            assertEquals(completeBefore.length, record.getLong("size"));
            assertEquals(identity, record.getString("device"));
            assertEquals(Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(completeBefore),
                    Base64.NO_WRAP), record.getString("sha256"));

            // An unfinished live tail is skipped by an explicit retry, not published or deleted.
            CountDownLatch retried = new CountDownLatch(1);
            SpectrogramStorage.retry(isolated, retried::countDown);
            assertTrue("Retry did not finish", retried.await(20, TimeUnit.SECONDS));
            assertArrayEquals(tailBefore, bytes(interrupted));
            assertFalse(SpectrogramStorage.hasReceipt(isolated, interrupted));
            assertNull(isolated.getSharedPreferences("published-aswf", 0)
                    .getString(interrupted.getName(), null));
            assertEquals(-2L, pending.getLong(interrupted.getName(), 0));
            assertEquals(series, SpectrogramCatalog.id(isolated, interrupted));
            assertEquals(Collections.singletonList(interrupted), SpectrogramStorage.interrupted(isolated));
            assertFalse(SpectrogramStorage.hasPending(isolated));
        } finally {
            // Release retired files only after restoring discovery state, so no unrelated cleanup runs.
            SpectrogramStorage.endExport();
            forgetPreferences(accounts);
        }
    }

    @Test public void reservationReplacedFilledOrRemovedBeforeStatNeverConsumesTheStage() throws Exception {
        // Stop exactly between O_EXCL and lstat without racing a second thread.
        // Only the path lookup is intercepted. Both stat calls and the files are real.
        java.lang.reflect.Method publish = SpectrogramCatalog.class.getDeclaredMethod(
                "publish", File.class, File.class);
        publish.setAccessible(true);
        File staged = sandbox.newFile("original.aswf.recovering");
        byte[] source = {7, 8, 9}, other = {42};
        write(staged, source);
        for (String action : Arrays.asList("move", "fill", "remove")) {
            File path = new File(sandbox.getRoot(), action + ".aswf");
            File backup = new File(sandbox.getRoot(), action + ".old");
            File target = new File(path.getPath()) {
                boolean changed;
                @Override public String getPath() {
                    if (!changed && path.isFile()) {
                        changed = true;
                        assertEquals(0, path.length());
                        if ("move".equals(action)) assertTrue(path.renameTo(backup));
                        if ("remove".equals(action)) assertTrue(path.delete());
                        else try { write(path, other); }
                        catch (IOException e) { throw new AssertionError(e); }
                    }
                    return super.getPath();
                }
            };
            if ("remove".equals(action)) {
                Throwable cause = assertThrows(java.lang.reflect.InvocationTargetException.class,
                        () -> publish.invoke(null, staged, target)).getCause();
                assertTrue(cause instanceof IOException);
                assertEquals("Cannot check recovery reservation", cause.getMessage());
                assertTrue(cause.getCause() instanceof android.system.ErrnoException);
                assertFalse(path.exists());
            } else {
                assertEquals(Boolean.FALSE, publish.invoke(null, staged, target));
                assertArrayEquals(other, bytes(path));
                if ("move".equals(action)) assertArrayEquals(new byte[0], bytes(backup));
            }
            assertArrayEquals(source, bytes(staged));
        }
        File retry = new File(sandbox.getRoot(), "retry.aswf");
        assertEquals(Boolean.TRUE, publish.invoke(null, staged, retry));
        assertFalse(staged.exists());
        assertArrayEquals(source, bytes(retry));
    }

    @Test public void renameFailureCannotDiscardReplacedOrFilledReservation() throws Exception {
        java.lang.reflect.Method publish = SpectrogramCatalog.class.getDeclaredMethod(
                "publish", File.class, File.class);
        publish.setAccessible(true);
        for (boolean move : new boolean[]{true, false}) {
            File target = new File(sandbox.getRoot(), "target-" + move);
            File backup = new File(sandbox.getRoot(), "backup-" + move);
            File staged = new File(sandbox.getRoot(), "stage-" + move) {
                @Override public boolean renameTo(File destination) {
                    assertEquals(target, destination);
                    assertTrue(target.isFile());
                    assertEquals(0, target.length());
                    if (move) assertTrue(target.renameTo(backup));
                    try { write(target, new byte[]{31}); }
                    catch (IOException e) { throw new AssertionError(e); }
                    return false;
                }
            };
            write(staged, new byte[]{1, 2});
            Throwable failure = assertThrows(java.lang.reflect.InvocationTargetException.class,
                    () -> publish.invoke(null, staged, target)).getCause();
            assertTrue(failure instanceof IOException);
            assertEquals("Cannot publish recovered ASWF", failure.getMessage());
            assertArrayEquals(new byte[]{31}, bytes(target));
            assertArrayEquals(new byte[]{1, 2}, bytes(staged));
            if (move) assertArrayEquals(new byte[0], bytes(backup));
        }
    }

    @Test public void failedRenameThenLostStageRestoresOriginalOrderAtRestart() throws Exception {
        Set<String> accounts = Collections.synchronizedSet(new HashSet<>());
        Context isolated = isolatedContext("lost-stage-" + UUID.randomUUID() + "-", accounts);
        File dir = sandbox.newFolder("spectrograms");
        File first = new File(dir, "Spectrogram-first.aswf");
        File original = new File(dir, "Spectrogram-last.aswf");
        File target = new File(dir, "Recovered-tail.aswf");
        File staged = new File(target.getPath() + SpectrogramCatalog.STAGING) {
            @Override public boolean renameTo(File destination) {
                assertEquals(target, destination);
                assertTrue(destination.isFile());
                assertEquals(0, destination.length());
                return false;
            }
        };
        List<File> series = Arrays.asList(first, original);
        SharedPreferences catalog = isolated.getSharedPreferences("aswf-series", 0);
        try {
            write(first, new byte[]{1, 2});
            write(original, new byte[]{7, 8});
            assertTrue(catalog.edit().putString("run", first.getName() + "\n" + original.getName()).commit());
            try (ColdState cold = ColdState.reset()) {
                SpectrogramCatalog.initialize(isolated);
                write(staged, new byte[]{7, 8, 9});
                IOException failure = assertThrows(IOException.class,
                        () -> SpectrogramCatalog.replaceTail(isolated, "run", series, staged));
                assertEquals("Cannot publish recovered ASWF", failure.getMessage());
                assertFalse("Release only our own empty reservation", target.exists());
                SpectrogramStorage.abandonRecovery(isolated, staged);
                assertArrayEquals(new byte[]{7, 8, 9}, bytes(staged));
                assertFalse(SpectrogramStorage.interrupted(isolated).contains(original));
                assertEquals(-3L, isolated.getSharedPreferences("pending-aswf", 0).getLong(original.getName(), 0));
                assertTrue(staged.delete());
            }
            try (ColdState restart = ColdState.reset()) {
                assertTrue(SpectrogramStorage.interrupted(isolated).contains(original));
                assertEquals(series, SpectrogramCatalog.lastSeries(isolated, original));
                assertFalse(SpectrogramCatalog.alreadyRecovered(isolated, original));
                assertFalse(SpectrogramCatalog.retained(target));
                assertFalse(SpectrogramCatalog.recoveryConflict(isolated, target));
                assertEquals(1, catalog.getAll().size());
                assertArrayEquals(new byte[]{1, 2}, bytes(first));
                assertArrayEquals(new byte[]{7, 8}, bytes(original));
            }
        } finally { forgetPreferences(accounts); }
    }

    @Test public void restartKeepsCompletedRecoveryWhenPrivateCacheWasEvictedAfterPublication() throws Exception {
        Set<String> accounts = Collections.synchronizedSet(new HashSet<>());
        Context isolated = isolatedContext("evicted-recovery-" + UUID.randomUUID() + "-", accounts);
        File dir = sandbox.newFolder("spectrograms");
        File original = new File(dir, "Spectrogram-last.aswf");
        File target = new File(dir, "Recovered-tail.aswf");
        String detached = "recovered-original-" + UUID.randomUUID();
        String key = "pending-recovery/" + target.getName();
        SharedPreferences catalog = isolated.getSharedPreferences("aswf-series", 0);
        try (ColdState restart = ColdState.reset()) {
            write(original, new byte[]{4, 5});
            assertTrue(catalog.edit().putString("run", target.getName()).putString(key, detached)
                    .putString(detached, original.getName()).commit());
            File published = sandbox.newFile("published.aswf");
            byte[] copy = {4, 5, 6};
            write(published, copy);
            String proof = new JSONObject().put("uri", Uri.fromFile(published).toString())
                    .put("size", copy.length).put("sha256", Base64.encodeToString(
                            MessageDigest.getInstance("SHA-256").digest(copy), Base64.NO_WRAP)).toString();
            assertTrue(isolated.getSharedPreferences("published-aswf", 0).edit()
                    .putString(target.getName(), proof).commit());
            assertFalse(SpectrogramStorage.interrupted(isolated).contains(original));
            assertEquals(Collections.singletonList(target), SpectrogramCatalog.files(isolated, "run"));
            assertTrue(SpectrogramCatalog.alreadyRecovered(isolated, original));
            assertFalse(catalog.contains(key));
            assertFalse(target.exists());
            SpectrogramStorage.materialize(isolated, target, new CancellationToken());
            assertArrayEquals(copy, bytes(target));
            assertArrayEquals(copy, bytes(published));
            assertArrayEquals(new byte[]{4, 5}, bytes(original));
        } finally { forgetPreferences(accounts); }
    }

    @Test public void restartDoesNotQuarantineAReusedNameAfterTheConflictingFileWasRemoved() throws Exception {
        Set<String> accounts = Collections.synchronizedSet(new HashSet<>());
        Context isolated = isolatedContext("old-collision-" + UUID.randomUUID() + "-", accounts);
        File dir = sandbox.newFolder("spectrograms");
        File target = new File(dir, "Recovered-tail.aswf");
        SharedPreferences catalog = isolated.getSharedPreferences("aswf-series", 0);
        try {
            // The other file disappeared before it could be discovered as an independent series.
            assertTrue(catalog.edit().putString("pending-recovery/" + target.getName(), "occupied").commit());
            try (ColdState restart = ColdState.reset()) {
                SpectrogramCatalog.initialize(isolated);
                assertFalse(SpectrogramCatalog.recoveryConflict(isolated, target));
                assertTrue(catalog.getAll().isEmpty());
            }
            write(target, new byte[]{5, 7});
            try (ColdState restart = ColdState.reset()) {
                assertTrue(SpectrogramStorage.interrupted(isolated).contains(target));
                assertEquals(Collections.singletonList(target), SpectrogramCatalog.lastSeries(isolated, target));
            }
        } finally { forgetPreferences(accounts); }
    }


    @Test public void failedPromptRestoreKeepsTheRecoveryJournalAndAllBytesForRetry() throws Exception {
        checkFailedReconciliation("pending-aswf");
    }

    @Test public void failedCatalogUndoKeepsTheStagedCopyUntilTheNextColdStart() throws Exception {
        checkFailedReconciliation("aswf-series");
    }

    private void checkFailedReconciliation(String store) throws Exception {
        Set<String> accounts = Collections.synchronizedSet(new HashSet<>());
        Context isolated = isolatedContext("undo-" + UUID.randomUUID() + "-", accounts);
        File dir = sandbox.newFolder("spectrograms");
        File original = new File(dir, "Spectrogram-old.aswf");
        File target = new File(dir, "Recovered-reservation.aswf");
        File staged = new File(dir, target.getName() + SpectrogramCatalog.STAGING);
        String detached = "recovered-original-" + UUID.randomUUID();
        String key = "pending-recovery/" + target.getName();
        SharedPreferences catalog = isolated.getSharedPreferences("aswf-series", 0);
        SharedPreferences queue = isolated.getSharedPreferences("pending-aswf", 0);
        byte[] source = {8, 9}, copy = {8, 9, 10}, other = {42};
        try {
            write(original, source);
            write(target, other);
            write(staged, copy);
            assertTrue(queue.edit().putLong(original.getName(), -3).commit());
            assertTrue(catalog.edit().putString("run", target.getName()).putString(detached, original.getName())
                    .putString(key, detached).commit());
            java.util.concurrent.atomic.AtomicInteger failures = new java.util.concurrent.atomic.AtomicInteger();
            Context full = SpectrogramPublicationRetryTest.onCommit(isolated, store, () -> {
                failures.incrementAndGet();
                return false;
            });
            try (ColdState cold = ColdState.reset()) {
                SpectrogramCatalog.initialize(full);
                assertEquals(1, failures.get());
                assertTrue(SpectrogramCatalog.retained(staged));
                assertTrue(SpectrogramCatalog.recoveryConflict(isolated, target));
                assertEquals(-2, queue.getLong(original.getName(), 0));
                if (store.equals("pending-aswf")) {
                    assertEquals(detached, catalog.getString(key, null));
                    assertEquals(target.getName(), catalog.getString("run", null));
                    assertEquals(new HashSet<>(Arrays.asList("run", detached, key)), catalog.getAll().keySet());
                } else {
                    assertEquals(original.getName(), catalog.getString("run", null));
                    assertEquals(new HashSet<>(Arrays.asList("run", key)), catalog.getAll().keySet());
                }
                assertArrayEquals(source, bytes(original));
                assertArrayEquals(copy, bytes(staged));
                assertArrayEquals(other, bytes(target));
            }
            // Android changed its memory cache before reporting failure. Recreate the last
            // durable version of the failed store, preserving the other store's commit.
            if (store.equals("pending-aswf"))
                assertTrue(queue.edit().putLong(original.getName(), -3).commit());
            else
                assertTrue(catalog.edit().clear().putString("run", target.getName())
                        .putString(detached, original.getName()).putString(key, detached).commit());
            try (ColdState restart = ColdState.reset()) {
                assertEquals(Collections.singletonList(original), SpectrogramStorage.interrupted(isolated));
                assertEquals(Collections.singletonList(original), SpectrogramCatalog.files(isolated, "run"));
                assertEquals("run", SpectrogramCatalog.id(isolated, original));
                assertNotNull(SpectrogramCatalog.id(isolated, target));
                assertNotEquals("run", SpectrogramCatalog.id(isolated, target));
                assertFalse(catalog.contains(detached));
                assertTrue(SpectrogramCatalog.recoveryConflict(isolated, target));
                assertFalse(staged.exists());
                assertArrayEquals(source, bytes(original));
                assertArrayEquals(other, bytes(target));
            }
        } finally { forgetPreferences(accounts); }
    }

    @Test public void restartNeverPromotesAnEmptyTargetWhenStageDisappeared() throws Exception {
        Set<String> accounts = Collections.synchronizedSet(new HashSet<>());
        Context isolated = isolatedContext("lost-after-reserve-" + UUID.randomUUID() + "-", accounts);
        File dir = sandbox.newFolder("spectrograms");
        File original = new File(dir, "Spectrogram-old.aswf");
        File target = new File(dir, "Recovered-reservation.aswf");
        String detached = "recovered-original-" + UUID.randomUUID();
        SharedPreferences catalog = isolated.getSharedPreferences("aswf-series", 0);
        try {
            write(original, new byte[]{8, 9});
            assertTrue(target.createNewFile());
            assertTrue(catalog.edit().putString("run", target.getName()).putString(detached, original.getName())
                    .putString("pending-recovery/" + target.getName(), detached).commit());
            for (int attempt = 0; attempt < 2; attempt++) {
                try (ColdState cold = ColdState.reset()) {
                    assertEquals(Collections.singletonList(original), SpectrogramStorage.interrupted(isolated));
                    assertEquals(Collections.singletonList(original), SpectrogramCatalog.lastSeries(isolated, original));
                    assertTrue(SpectrogramCatalog.recoveryConflict(isolated, target));
                    assertFalse(SpectrogramCatalog.localFiles(isolated).contains(target));
                    assertTrue(target.isFile());
                    assertEquals(0, target.length());
                    assertArrayEquals(new byte[]{8, 9}, bytes(original));
                }
            }
        } finally { forgetPreferences(accounts); }
    }

    @Test public void restartDiscardsOnlyProvisionalSeriesWhenUnregisteredCopyCollides() throws Exception {
        Set<String> accounts = Collections.synchronizedSet(new HashSet<>());
        Context isolated = isolatedContext("no-owner-" + UUID.randomUUID() + "-", accounts);
        File dir = sandbox.newFolder("spectrograms");
        File original = new File(dir, "Spectrogram-unlisted.aswf");
        File target = new File(dir, "Recovered-unlisted.aswf");
        File stage = new File(target.getPath() + SpectrogramCatalog.STAGING);
        SharedPreferences catalog = isolated.getSharedPreferences("aswf-series", 0);
        try (ColdState cold = ColdState.reset()) {
            write(original, new byte[]{1, 2});
            write(stage, new byte[]{1, 2, 3});
            write(target, new byte[]{9});
            assertTrue(catalog.edit().putString("provisional", target.getName())
                    .putString("pending-recovery/" + target.getName(), "").commit());
            assertEquals(Collections.singletonList(original), SpectrogramStorage.interrupted(isolated));
            assertFalse(catalog.contains("provisional"));
            assertNotNull(SpectrogramCatalog.id(isolated, original));
            assertTrue(SpectrogramCatalog.recoveryConflict(isolated, target));
            assertFalse(stage.exists());
            assertArrayEquals(new byte[]{9}, bytes(target));
            assertArrayEquals(new byte[]{1, 2}, bytes(original));
        } finally { forgetPreferences(accounts); }
    }

    @Test public void missingDetachedEntryCannotCauseAConflictingCopyToBePublished() throws Exception {
        Set<String> accounts = Collections.synchronizedSet(new HashSet<>());
        Context isolated = isolatedContext("no-detached-" + UUID.randomUUID() + "-", accounts);
        File dir = sandbox.newFolder("spectrograms");
        File target = new File(dir, "Recovered-unresolved.aswf");
        File stage = new File(target.getPath() + SpectrogramCatalog.STAGING);
        String detached = "recovered-original-" + UUID.randomUUID();
        SharedPreferences catalog = isolated.getSharedPreferences("aswf-series", 0);
        try (ColdState cold = ColdState.reset()) {
            write(stage, new byte[]{3, 5, 7});
            write(target, new byte[]{2, 4});
            assertTrue(catalog.edit().putString("run", target.getName())
                    .putString("pending-recovery/" + target.getName(), detached).commit());
            assertTrue(SpectrogramStorage.interrupted(isolated).isEmpty());
            assertTrue(SpectrogramCatalog.files(isolated, "run").isEmpty());
            assertTrue(SpectrogramCatalog.localFiles(isolated).isEmpty());
            assertTrue(SpectrogramCatalog.retained(stage));
            SpectrogramStorage.abandonRecovery(isolated, stage);
            assertArrayEquals(new byte[]{3, 5, 7}, bytes(stage));
            assertArrayEquals(new byte[]{2, 4}, bytes(target));
            assertEquals(detached, catalog.getString("pending-recovery/" + target.getName(), null));
        } finally { forgetPreferences(accounts); }
    }

    @Test public void fileArrivingDuringRecoveryCommitCannotReplaceOrJoinTheSeries() throws Exception {
        checkCollision(new byte[]{7, 8, 9}, false);
    }

    @Test public void emptyReservationLeftBeforePublicationCannotBecomeTheRecoveredRecording() throws Exception {
        checkCollision(new byte[0], false);
    }

    @Test public void failedCollisionRollbackKeepsTheRecoveryStageForAColdStart() throws Exception {
        checkCollision(new byte[]{42, 17}, true);
    }

    private void checkCollision(byte[] neighbour, boolean failRollback) throws Exception {
        Set<String> accounts = Collections.synchronizedSet(new HashSet<>());
        Context isolated = isolatedContext("collision-" + UUID.randomUUID() + "-", accounts);
        File dir = sandbox.newFolder("spectrograms");
        File original = new File(dir, "Spectrogram-original.aswf");
        File target = new File(dir, "Recovered-tail.aswf");
        File staged = new File(target.getPath() + SpectrogramCatalog.STAGING);
        byte[] source = {1, 2, 3}, recovered = {1, 2, 3, 4};
        String series = "measurement";
        SharedPreferences catalog = isolated.getSharedPreferences("aswf-series", 0);
        java.util.concurrent.atomic.AtomicBoolean occupied = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.Map<String, String> atCommit = new java.util.HashMap<>();
        SharedPreferences.OnSharedPreferenceChangeListener listener = (prefs, key) -> {
            if (series.equals(key) && target.getName().equals(prefs.getString(key, null))
                    && occupied.compareAndSet(false, true)) {
                try {
                    for (String id : prefs.getAll().keySet()) atCommit.put(id, prefs.getString(id, null));
                    assertTrue(target.createNewFile());
                    write(target, neighbour);
                } catch (IOException e) { throw new AssertionError(e); }
            }
        };
        try {
            write(original, source);
            assertTrue(catalog.edit().putString(series, original.getName()).commit());
            try (ColdState cold = ColdState.reset()) {
                SpectrogramCatalog.initialize(isolated);
                write(staged, recovered);
                // On the main thread the preference listener runs inside commit(), before publication.
                java.util.concurrent.atomic.AtomicInteger commits = new java.util.concurrent.atomic.AtomicInteger();
                Context writing = failRollback ? SpectrogramPublicationRetryTest.onCommit(isolated, "aswf-series",
                        () -> commits.incrementAndGet() != 2) : isolated;
                catalog.registerOnSharedPreferenceChangeListener(listener);
                try {
                    InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                            assertThrows(IOException.class, () -> SpectrogramCatalog.replaceTail(
                                    writing, series, Collections.singletonList(original), staged)));
                    if (failRollback) assertEquals(2, commits.get());
                } finally {
                    catalog.unregisterOnSharedPreferenceChangeListener(listener);
                }
                assertTrue("The collision must occur after the catalog update", occupied.get());
                assertArrayEquals(neighbour, bytes(target));
                assertArrayEquals(source, bytes(original));
                assertArrayEquals(recovered, bytes(staged));
                assertEquals(Collections.singletonList(original), SpectrogramCatalog.files(isolated, series));
                assertFalse(SpectrogramCatalog.alreadyRecovered(isolated, original));
                assertFalse(SpectrogramCatalog.retained(target));
                assertEquals(failRollback, SpectrogramCatalog.retained(staged));
                SpectrogramStorage.abandonRecovery(isolated, staged);
                if (failRollback) assertArrayEquals(recovered, bytes(staged));
                else assertFalse(staged.exists());
            }
            // Recreate the last durable state if rollback failed or the process died before rollback.
            SharedPreferences.Editor restore = catalog.edit().clear();
            for (String key : atCommit.keySet()) restore.putString(key, atCommit.get(key));
            assertTrue(restore.commit());
            if (!failRollback) write(staged, recovered);
            try (ColdState restart = ColdState.reset()) {
                assertFalse(SpectrogramStorage.interrupted(isolated).contains(target));
                assertEquals(Collections.singletonList(original), SpectrogramCatalog.lastSeries(isolated, original));
                assertNotNull(SpectrogramCatalog.id(isolated, target));
                assertNotEquals(series, SpectrogramCatalog.id(isolated, target));
                assertFalse(SpectrogramCatalog.alreadyRecovered(isolated, original));
                assertFalse(staged.exists());
                assertArrayEquals(neighbour, bytes(target));
                assertArrayEquals(source, bytes(original));
            }
            try (ColdState secondRestart = ColdState.reset()) {
                assertFalse(SpectrogramStorage.interrupted(isolated).contains(target));
                assertFalse(isolated.getSharedPreferences("pending-aswf", 0).contains(target.getName()));
                assertArrayEquals(neighbour, bytes(target));
            }
        } finally { forgetPreferences(accounts); }
    }

    @Test public void legacyRecoveryWithTwoDifferentFilesKeepsBothAndBlocksTheAmbiguousSeries() throws Exception {
        Set<String> accounts = Collections.synchronizedSet(new HashSet<>());
        Context isolated = isolatedContext("legacy-" + UUID.randomUUID() + "-", accounts);
        File dir = sandbox.newFolder("spectrograms");
        File target = new File(dir, "Recovered-tail.aswf");
        File staged = new File(target.getPath() + SpectrogramCatalog.STAGING);
        byte[] neighbour = {7, 8}, recovered = {1, 2, 3};
        try (ColdState restart = ColdState.reset()) {
            write(target, neighbour);
            write(staged, recovered);
            assertTrue(isolated.getSharedPreferences("aswf-series", 0).edit()
                    .putString("legacy", target.getName()).commit());
            assertFalse(SpectrogramStorage.interrupted(isolated).contains(target));
            assertFalse(isolated.getSharedPreferences("pending-aswf", 0).contains(target.getName()));
            assertArrayEquals(neighbour, bytes(target));
            assertArrayEquals(recovered, bytes(staged));
            assertTrue(SpectrogramCatalog.files(isolated, "legacy").isEmpty());
            assertThrows(IOException.class, () -> SpectrogramCatalog.register(isolated, target, "legacy"));
            assertFalse(SpectrogramCatalog.localFiles(isolated).contains(target));
            assertTrue(SpectrogramCatalog.retained(staged));
            assertTrue(SpectrogramCatalog.retained(target));
        } finally { forgetPreferences(accounts); }
    }

    @Test public void coldStartCompletesPendingRenameKeepsDetachedOriginalAndPrunesOnlyStaleKeys() throws Exception {
        String tag = UUID.randomUUID().toString();
        String prefix = "aswf-cold-" + tag + "-";
        Set<String> accounts = Collections.synchronizedSet(new HashSet<>());
        Context isolated = isolatedContext(prefix, accounts);
        File dir = sandbox.newFolder("spectrograms");
        String series = "series-" + tag;
        String detached = "recovered-original-" + UUID.randomUUID();
        File original = new File(dir, "Spectrogram-original-" + tag + ".aswf");
        File replacement = new File(dir, "Recovered-tail-" + tag + ".aswf");
        File staged = new File(replacement.getPath() + SpectrogramCatalog.STAGING);
        File foreign = new File(dir, "Foreign-" + tag + ".aswf");
        File unrelated = new File(dir, "notes.bin");
        File directoryEntry = new File(dir, "folder.aswf");
        byte[] stagedBytes = {10, 20, 30, 40, 50};
        byte[] originalBytes = {1, 2, 3, 4};
        byte[] foreignBytes = {9, 8, 7};
        byte[] unrelatedBytes = {6, 5};
        write(staged, stagedBytes);
        write(original, originalBytes);
        write(foreign, foreignBytes);
        write(unrelated, unrelatedBytes);
        assertTrue(directoryEntry.mkdir());

        SharedPreferences catalog = isolated.getSharedPreferences("aswf-series", 0);
        assertTrue(catalog.edit().putString(series, replacement.getName())
                .putString(detached, original.getName()).commit());
        String ghost = "Ghost-" + tag + ".aswf";
        String pendingName = "Awaiting-pending-" + tag + ".aswf";
        String savedName = "Awaiting-saved-" + tag + ".aswf";
        String liveName = "Awaiting-live-" + tag + ".aswf";
        SharedPreferences origins = isolated.getSharedPreferences("aswf-native", 0);
        assertTrue(origins.edit().putBoolean(original.getName(), true).putBoolean(ghost, true)
                .putBoolean(pendingName, true).putBoolean(savedName, true)
                .putBoolean(liveName, true).commit());
        SharedPreferences pending = isolated.getSharedPreferences("pending-aswf", 0);
        assertTrue(pending.edit().putLong(original.getName(), -2).putLong(pendingName, 3).commit());
        String staleReceipt = "{\"uri\":\"content://outside/" + tag + "\",\"size\":1}";
        assertTrue(isolated.getSharedPreferences("published-aswf", 0).edit()
                .putString(savedName, staleReceipt).commit());
        String bound = "content://outside/live-" + tag;
        assertTrue(isolated.getSharedPreferences("live-aswf-documents", 0).edit()
                .putString(liveName, bound).commit());

        try (ColdState cold = ColdState.reset()) {
            List<File> interrupted = SpectrogramStorage.interrupted(isolated);

            // The catalog target was committed before the rename; startup finishes it.
            assertFalse(staged.exists());
            assertArrayEquals(stagedBytes, bytes(replacement));
            assertEquals(series, SpectrogramCatalog.id(isolated, replacement));
            assertEquals(Collections.singletonList(replacement), SpectrogramCatalog.lastSeries(isolated, replacement));
            // The replaced original stays preserved under the detached key and is not offered twice.
            assertEquals(detached, SpectrogramCatalog.id(isolated, original));
            assertTrue(SpectrogramCatalog.alreadyRecovered(isolated, original));
            assertTrue(SpectrogramCatalog.lastSeries(isolated, original).isEmpty());
            assertArrayEquals(originalBytes, bytes(original));
            assertEquals(-3L, pending.getLong(original.getName(), -1));
            assertFalse(interrupted.contains(original));
            assertEquals(Collections.singletonList(replacement), interrupted);
            assertEquals(-2L, pending.getLong(replacement.getName(), -1));

            // A foreign ASWF is adopted independently, never merged into the existing series.
            String foreignId = SpectrogramCatalog.id(isolated, foreign);
            assertNotNull(foreignId);
            assertNotEquals(series, foreignId);
            assertNotEquals(detached, foreignId);
            assertEquals(Collections.singletonList(foreign), SpectrogramCatalog.lastSeries(isolated, foreign));
            assertArrayEquals(foreignBytes, bytes(foreign));
            assertTrue(unrelated.isFile());
            assertArrayEquals(unrelatedBytes, bytes(unrelated));
            assertTrue(directoryEntry.isDirectory());

            // Missing origins are pruned only without any catalog, pending, saved or live claim.
            assertFalse(origins.contains(ghost));
            assertFalse(new File(dir, ghost).exists());
            assertTrue(origins.contains(original.getName()));
            assertTrue(origins.contains(pendingName));
            assertEquals(3L, pending.getLong(pendingName, 0));
            assertTrue(origins.contains(savedName));
            assertEquals(staleReceipt, isolated.getSharedPreferences("published-aswf", 0)
                    .getString(savedName, null));
            assertTrue(origins.contains(liveName));
            assertEquals(bound, isolated.getSharedPreferences("live-aswf-documents", 0)
                    .getString(liveName, null));
            assertFalse(new File(dir, pendingName).exists());
            assertFalse(new File(dir, savedName).exists());
            assertFalse(new File(dir, liveName).exists());
            assertTrue(SpectrogramStorage.hasPending(isolated));
        } finally {
            forgetPreferences(accounts);
        }
    }

    @Test public void replaceTailRefusesForeignOrAmbiguousSeriesAndCommitsOnlyUnchangedHistory() throws Exception {
        String tag = UUID.randomUUID().toString();
        String prefix = "aswf-catalog-" + tag + "-";
        Set<String> accounts = Collections.synchronizedSet(new HashSet<>());
        Context isolated = isolatedContext(prefix, accounts);
        File dir = sandbox.newFolder("spectrograms");
        File first = new File(dir, "Spectrogram-first-" + tag + ".aswf");
        File tail = new File(dir, "Spectrogram-tail-" + tag + ".aswf");
        File foreign = new File(dir, "Foreign-" + tag + ".aswf");
        byte[] firstBytes = {1, 1, 1};
        byte[] tailBytes = {2, 2, 2};
        byte[] foreignBytes = {3, 3, 3};
        byte[] stagedBytes = {4, 4, 4, 4};
        write(first, firstBytes);
        write(tail, tailBytes);
        String series = "series-" + tag;
        SharedPreferences catalog = isolated.getSharedPreferences("aswf-series", 0);
        assertTrue(catalog.edit().putString(series, first.getName() + "\n" + tail.getName()).commit());
        File staged = new File(dir, "Recovered-tail-" + tag + ".aswf" + SpectrogramCatalog.STAGING);
        File replacement = SpectrogramCatalog.recoveryTarget(isolated, staged);
        List<File> expected = Arrays.asList(first, tail);

        try (ColdState cold = ColdState.reset()) {
            SpectrogramCatalog.initialize(isolated);
            // Prepare the replacement after discovery has removed abandoned staging files.
            write(staged, stagedBytes);
            assertEquals(expected, SpectrogramCatalog.files(isolated, series));
            assertEquals(expected, SpectrogramCatalog.lastSeries(isolated, tail));
            assertTrue(SpectrogramCatalog.lastSeries(isolated, first).isEmpty());
            // Created after discovery, this file belongs to no series yet.
            write(foreign, foreignBytes);
            assertTrue(SpectrogramCatalog.lastSeries(isolated, foreign).isEmpty());

            String mismatch = "ASWF history changed";
            try {
                SpectrogramCatalog.replaceTail(isolated, series, Arrays.asList(first, foreign), staged);
                fail("A member outside the series must not be accepted as its tail");
            } catch (IOException e) {
                assertEquals(mismatch, e.getMessage());
            }
            assertEquals(expected, SpectrogramCatalog.files(isolated, series));
            assertTrue(staged.isFile());
            assertArrayEquals(stagedBytes, bytes(staged));
            assertFalse(replacement.exists());
            assertArrayEquals(firstBytes, bytes(first));
            assertArrayEquals(tailBytes, bytes(tail));
            assertArrayEquals(foreignBytes, bytes(foreign));
            assertEquals(1, catalog.getAll().size());

            // The same tail listed by another series makes its ownership ambiguous.
            String alias = "alias-" + tag;
            assertTrue(catalog.edit().putString(alias, tail.getName()).commit());
            try {
                SpectrogramCatalog.replaceTail(isolated, series, expected, staged);
                fail("A tail shared with another series must not be replaced");
            } catch (IOException e) {
                assertEquals(mismatch, e.getMessage());
            }
            assertEquals(tail.getName(), catalog.getString(alias, null));
            assertEquals(expected, SpectrogramCatalog.files(isolated, series));
            assertTrue(staged.isFile());
            assertFalse(replacement.exists());
            assertEquals(2, catalog.getAll().size());

            // Repeating the tail inside one series is equally ambiguous.
            String duplicated = tail.getName() + "\n" + tail.getName();
            assertTrue(catalog.edit().remove(alias).putString(series, duplicated).commit());
            try {
                SpectrogramCatalog.replaceTail(isolated, series, Arrays.asList(tail, tail), staged);
                fail("A duplicated tail must not be replaced");
            } catch (IOException e) {
                assertEquals(mismatch, e.getMessage());
            }
            assertEquals(duplicated, catalog.getString(series, null));
            assertTrue(staged.isFile());
            assertFalse(replacement.exists());
            for (String key : catalog.getAll().keySet()) assertFalse(key.startsWith("recovered-original-"));

            // With the original history restored, replacement succeeds and retains the old tail.
            assertTrue(catalog.edit().putString(series, first.getName() + "\n" + tail.getName()).commit());
            File published = SpectrogramCatalog.replaceTail(isolated, series, expected, staged);
            assertEquals(replacement, published);
            assertFalse(staged.exists());
            assertArrayEquals(stagedBytes, bytes(published));
            assertArrayEquals(firstBytes, bytes(first));
            assertArrayEquals(tailBytes, bytes(tail));
            assertArrayEquals(foreignBytes, bytes(foreign));
            assertEquals(Arrays.asList(first, published), SpectrogramCatalog.files(isolated, series));
            assertEquals(Arrays.asList(first, published), SpectrogramCatalog.lastSeries(isolated, published));
            assertTrue(SpectrogramCatalog.lastSeries(isolated, tail).isEmpty());
            boolean detachedFound = false;
            for (String key : catalog.getAll().keySet()) {
                if (key.startsWith("recovered-original-")) {
                    detachedFound = true;
                    assertEquals(tail.getName(), catalog.getString(key, null));
                }
            }
            assertTrue(detachedFound);
            assertEquals(2, catalog.getAll().size());
        } finally {
            forgetPreferences(accounts);
        }
    }

    private void retryPublication(Context context) throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        SpectrogramStorage.retry(context, done::countDown);
        assertTrue("Retry did not finish", done.await(20, TimeUnit.SECONDS));
    }

    private byte[] providerBytes(Uri uri) throws Exception {
        try (java.io.InputStream input = app.getContentResolver().openInputStream(uri);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            assertNotNull(input);
            byte[] buffer = new byte[4096];
            int n;
            while ((n = input.read(buffer)) != -1) output.write(buffer, 0, n);
            return output.toByteArray();
        }
    }

    private static int matchingDocuments(DocumentFile folder, String namePrefix) {
        int count = 0;
        for (DocumentFile file : folder.listFiles()) if (file.getName().startsWith(namePrefix)) count++;
        return count;
    }

    private void assertPublishedReceipt(Context isolated, File source, String identity, byte[] expected,
                                        String authority) throws Exception {
        assertTrue(SpectrogramStorage.hasReceipt(isolated, source));
        SharedPreferences pending = isolated.getSharedPreferences("pending-aswf", 0);
        assertFalse(pending.contains(source.getName()));
        assertFalse(SpectrogramStorage.hasPending(isolated));
        assertTrue(SpectrogramStorage.interrupted(isolated).isEmpty());
        assertFalse(isolated.getSharedPreferences("live-aswf-documents", 0).contains(source.getName()));
        String raw = isolated.getSharedPreferences("published-aswf", 0).getString(source.getName(), null);
        assertNotNull(raw);
        JSONObject record = new JSONObject(raw);
        Uri uri = Uri.parse(record.getString("uri"));
        assertEquals("content", uri.getScheme());
        assertEquals(authority, uri.getAuthority());
        DocumentFile document = DocumentFile.fromSingleUri(app, uri);
        assertNotNull(document);
        assertTrue(document.isFile());
        assertTrue(document.getName().endsWith(".aswf"));
        assertEquals(expected.length, record.getLong("size"));
        assertEquals(identity, record.getString("device"));
        assertEquals(Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(expected),
                Base64.NO_WRAP), record.getString("sha256"));
        assertArrayEquals(expected, providerBytes(uri));
        assertArrayEquals(expected, bytes(source));
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 26)
    @Test public void concurrentRetryJoinsTheBatchAndDuplicatePublicationCannotReplaceItsRowCount() throws Exception {
        Set<String> accounts = Collections.synchronizedSet(new HashSet<>());
        Context isolated = isolatedContext("concurrent-retry-" + UUID.randomUUID() + "-", accounts);
        String device = UUID.randomUUID().toString();
        try (ColdState cold = ColdState.reset()) {
            File source = SpectrogramStorage.newRecording(isolated);
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(
                    source.getPath(), nativeMetadata(device), 3, new long[3])) {
                writer.write(new long[]{1, 2, 3}, 1000000);
                writer.complete();
            }
            SpectrogramCatalog.register(isolated, source, UUID.randomUUID().toString());
            try (SlowPublication copy = new SlowPublication(isolated, source, device)) {
                String name = copy.source.getName();
                assertTrue("Expected a fresh isolated queue", copy.pending.getAll().isEmpty());
                assertTrue(copy.saved.edit().remove(name).commit());
                assertTrue(copy.pending.edit().putLong(name, 1).commit());
                SpectrogramStorage.bind(isolated, copy.source, copy.document.getUri());
                java.util.concurrent.LinkedBlockingQueue<String> callbacks = new java.util.concurrent.LinkedBlockingQueue<>();
                SpectrogramStorage.retry(isolated, () -> callbacks.add("first"));
                copy.awaitRead();
                assertTrue(SpectrogramStorage.retrying());
                assertFalse(SpectrogramStorage.hasPending(isolated));
                SpectrogramStorage.publishLater(isolated, copy.source, 5);
                assertEquals(1, copy.pending.getLong(name, 0));
                SpectrogramStorage.retry(isolated, () -> callbacks.add("second"));
                assertTrue(callbacks.isEmpty());
                copy.resume();
                assertEquals("first", callbacks.poll(10, java.util.concurrent.TimeUnit.SECONDS));
                assertEquals("second", callbacks.poll(10, java.util.concurrent.TimeUnit.SECONDS));
                assertTrue(callbacks.isEmpty());
                assertFalse(SpectrogramStorage.retrying());
                assertTrue(SpectrogramStorage.hasReceipt(isolated, copy.source));
                long deadline = SystemClock.elapsedRealtime() + 10000;
                while (source.exists() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(25);
                assertFalse("verified private copy was not released", source.exists());
                copy.assertOriginal();
            }
        } finally { forgetPreferences(accounts); }
    }

    @Test public void interruptedAndAmbiguousBackupsKeepThePrivateSourceAndNeverCertifyTheLiveTarget() throws Exception {
        String title = "Run" + System.nanoTime() + "Raw";
        Set<String> accounts = Collections.synchronizedSet(new HashSet<>());
        Context isolated = isolatedContext("raw-" + UUID.randomUUID() + "-", accounts);
        Uri tree = SpectrogramTestDocuments.grant(app);
        DocumentFile folder = DocumentFile.fromTreeUri(app, tree);
        assertNotNull(folder);
        try (ColdState cold = ColdState.reset()) {
            assertTrue(PrefHelper.getASSharedPreferences(isolated).edit()
                    .putString(Constants.CONFIG.CONF_DIRECTORY_SELECTED, tree.toString()).commit());
            for (boolean ambiguous : new boolean[]{false, true}) {
                String label = title + (ambiguous ? "Bad" : "Open");
                File source = SpectrogramStorage.newRecording(isolated, label, 1700000000000L);
                String name = source.getName();
                try (aswf8.AswfWriter.WriterSession writer = ambiguous
                        ? aswf8.AswfWriter.createAppendOnly(source.getPath(), 3)
                        : aswf8.AswfWriter.createLive(source.getPath(), 3)) {
                    writer.write(new long[]{11, 12, 13}, 1000000);
                }
                if (ambiguous) {
                    try (FileOutputStream tail = new FileOutputStream(source, true)) {
                        tail.write(new byte[]{-1, -1, -1, -1});
                    }
                }
                try (aswf8.AswfReader reader = aswf8.AswfReader.openLive(source.getPath())) {
                    assertFalse(reader.isComplete());
                    assertEquals(ambiguous, reader.ambiguousTail());
                    assertArrayEquals(new long[]{11, 12, 13}, reader.readRow(0).counts);
                }
                byte[] original = bytes(source);
                File occupied = new File(sandbox.getRoot(), label + ".aswf");
                write(occupied, new byte[]{42});
                SpectrogramCatalog.register(isolated, source, UUID.randomUUID().toString());
                SpectrogramStorage.bind(isolated, source, Uri.fromFile(occupied));
                SpectrogramStorage.retainInterrupted(isolated, source, null);
                SharedPreferences pending = isolated.getSharedPreferences("pending-aswf", 0);
                CountDownLatch cleared = new CountDownLatch(1);
                SharedPreferences.OnSharedPreferenceChangeListener listener = (prefs, key) -> {
                    if (name.equals(key) && !prefs.contains(key)) cleared.countDown();
                };
                pending.registerOnSharedPreferenceChangeListener(listener);
                try {
                    SpectrogramStorage.publishLater(isolated, source, -2);
                    assertTrue(cleared.await(15, TimeUnit.SECONDS));
                } finally { pending.unregisterOnSharedPreferenceChangeListener(listener); }
                DocumentFile backup = folder.findFile(name + (ambiguous ? ".damaged" : ""));
                assertNotNull(backup);
                assertArrayEquals(original, providerBytes(backup.getUri()));
                assertArrayEquals(original, bytes(source));
                assertArrayEquals(new byte[]{42}, bytes(occupied));
                assertFalse(SpectrogramStorage.hasReceipt(isolated, source));
                assertTrue(SpectrogramCatalog.localFiles(isolated).contains(source));
                retryPublication(isolated);
                assertEquals(1, matchingDocuments(folder, label));
            }
        } finally {
            forgetPreferences(accounts);
            for (DocumentFile file : folder.listFiles()) if (file.getName().startsWith(title)) assertTrue(file.delete());
        }
    }

    @Test public void interruptedRecordingRepublishesVerifiedBytesToProviderOnce() throws Exception {
        String tag = Long.toString(System.nanoTime());
        String title = "Run" + tag + "RetryAfterInterruption";
        String prefix = "aswf-provider-retry-" + UUID.randomUUID() + "-";
        Set<String> accounts = Collections.synchronizedSet(new HashSet<>());
        Context isolated = isolatedContext(prefix, accounts);
        DocumentFile folder = null;
        SpectrogramStorage.beginExport();
        try (ColdState cold = ColdState.reset()) {
            Uri tree = SpectrogramTestDocuments.grant(app);
            folder = DocumentFile.fromTreeUri(app, tree);
            assertNotNull(folder);
            assertTrue(PrefHelper.getASSharedPreferences(isolated).edit()
                    .putString(Constants.CONFIG.CONF_DIRECTORY_SELECTED, tree.toString()).commit());
            String identity = UUID.randomUUID().toString();
            String series = "retry-series-" + tag;
            File source = SpectrogramStorage.newRecording(isolated, title, 1700000000000L);
            JSONObject metadata = nativeMetadata(identity);
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(
                    source.getPath(), metadata, 3, new long[]{0, 0, 0})) {
                writer.write(new long[]{11, 12, 13}, 1000000);
                writer.write(new long[]{21, 22, 23}, 2000000);
                writer.complete();
            }
            byte[] expected = bytes(source);
            SpectrogramCatalog.register(isolated, source, series);
            SpectrogramStorage.retainInterrupted(isolated, source, null);
            SharedPreferences pending = isolated.getSharedPreferences("pending-aswf", 0);
            assertEquals(-2L, pending.getLong(source.getName(), 0));
            assertEquals(Collections.singletonList(source), SpectrogramStorage.interrupted(isolated));
            assertFalse(SpectrogramStorage.hasReceipt(isolated, source));
            assertFalse(SpectrogramStorage.hasPending(isolated));
            assertNull(folder.findFile(source.getName()));

            // Re-enter verification/publication of the interrupted recording after its -2 marker.
            awaitPublicationCleanup(isolated, source, () -> SpectrogramStorage.publishLater(isolated, source, -2));

            assertPublishedReceipt(isolated, source, identity, expected, tree.getAuthority());
            assertEquals(source.getName(), folder.findFile(source.getName()).getName());
            assertTrue(pending.getAll().isEmpty());
            assertEquals(Collections.singletonList(source), SpectrogramCatalog.files(isolated, series));
            assertTrue(SpectrogramCatalog.localFiles(isolated).isEmpty());
            try (aswf8.AswfReader reader = aswf8.AswfReader.open(source.getPath())) {
                assertTrue(reader.isComplete());
                assertEquals(2, reader.rowCount());
                assertArrayEquals(new long[]{11, 12, 13}, reader.readRow(0).counts);
                assertArrayEquals(new long[]{21, 22, 23}, reader.readRow(1).counts);
            }
            String receipt = isolated.getSharedPreferences("published-aswf", 0)
                    .getString(source.getName(), null);
            assertEquals(1, matchingDocuments(folder, title));

            // A repeated request is a no-op: the verified receipt, bytes and document set stay unchanged.
            retryPublication(isolated);
            assertEquals(receipt, isolated.getSharedPreferences("published-aswf", 0)
                    .getString(source.getName(), null));
            assertFalse(pending.contains(source.getName()));
            assertTrue(SpectrogramStorage.hasReceipt(isolated, source));
            assertArrayEquals(expected, providerBytes(Uri.parse(new JSONObject(receipt).getString("uri"))));
            assertArrayEquals(expected, bytes(source));
            assertEquals(1, matchingDocuments(folder, title));
        } finally {
            SpectrogramStorage.endExport();
            forgetPreferences(accounts);
            if (folder != null) for (DocumentFile file : folder.listFiles())
                if (file.getName().startsWith(title)) assertTrue(file.delete());
        }
    }

    @Test public void deniedProviderWriteKeepsRetryAtomicUntilTheNextAttemptSucceeds() throws Exception {
        String tag = Long.toString(System.nanoTime());
        String title = "Run" + tag + "StreamDenied";
        String prefix = "aswf-provider-denied-" + UUID.randomUUID() + "-";
        Set<String> accounts = Collections.synchronizedSet(new HashSet<>());
        Context isolated = isolatedContext(prefix, accounts);
        DocumentFile folder = null;
        SpectrogramStorage.beginExport();
        try (ColdState cold = ColdState.reset()) {
            Uri tree = SpectrogramTestDocuments.grant(app);
            folder = DocumentFile.fromTreeUri(app, tree);
            assertNotNull(folder);
            assertTrue(PrefHelper.getASSharedPreferences(isolated).edit()
                    .putString(Constants.CONFIG.CONF_DIRECTORY_SELECTED, tree.toString()).commit());
            String identity = UUID.randomUUID().toString();
            File source = SpectrogramStorage.newRecording(isolated, title, 1700000000000L);
            String name = source.getName();
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(
                    source.getPath(), nativeMetadata(identity), 3, new long[]{0, 0, 0})) {
                writer.write(new long[]{7, 8, 9}, 1000000);
                writer.complete();
            }
            byte[] expected = bytes(source);
            SharedPreferences pending = isolated.getSharedPreferences("pending-aswf", 0);
            // A process may die after publishLater saved the expected rows but before writing the copy.
            assertTrue(pending.edit().putLong(name, 1).commit());
            assertFalse(SpectrogramStorage.hasReceipt(isolated, source));
            assertTrue(SpectrogramStorage.hasPending(isolated));

            // The provider refuses the write after the new placeholder was created.
            retryPublication(isolated);

            DocumentFile rejected = folder.findFile(name);
            assertNotNull(rejected);
            assertTrue(rejected.isFile());
            assertEquals(0L, rejected.length());
            assertEquals(1L, pending.getLong(name, 0));
            assertTrue(SpectrogramStorage.hasPending(isolated));
            assertFalse(SpectrogramStorage.hasReceipt(isolated, source));
            assertNull(isolated.getSharedPreferences("published-aswf", 0).getString(name, null));
            assertFalse(isolated.getSharedPreferences("live-aswf-documents", 0).contains(name));
            assertArrayEquals(expected, bytes(source));
            assertTrue(SpectrogramStorage.interrupted(isolated).isEmpty());
            assertEquals(1, matchingDocuments(folder, title));

            // A later attempt uses an unused document name and commits the complete verified copy.
            retryPublication(isolated);

            assertPublishedReceipt(isolated, source, identity, expected, tree.getAuthority());
            assertEquals(2, matchingDocuments(folder, title));
            assertTrue(rejected.exists());
            assertEquals(0L, rejected.length());
            String receipt = isolated.getSharedPreferences("published-aswf", 0).getString(name, null);
            assertNotEquals(rejected.getUri(), Uri.parse(new JSONObject(receipt).getString("uri")));
            assertTrue(SpectrogramCatalog.localFiles(isolated).isEmpty());

            // Re-entry must not recycle either the empty placeholder or the published receipt.
            retryPublication(isolated);
            assertEquals(receipt, isolated.getSharedPreferences("published-aswf", 0).getString(name, null));
            assertFalse(pending.contains(name));
            assertTrue(rejected.exists());
            assertEquals(0L, rejected.length());
            assertEquals(2, matchingDocuments(folder, title));
            assertArrayEquals(expected, providerBytes(Uri.parse(new JSONObject(receipt).getString("uri"))));
            assertArrayEquals(expected, bytes(source));
        } finally {
            SpectrogramStorage.endExport();
            forgetPreferences(accounts);
            if (folder != null) for (DocumentFile file : folder.listFiles())
                if (file.getName().startsWith(title)) assertTrue(file.delete());
        }
    }

    @Test public void coldResumePublishesCompletedOriginalSeparatelyFromInterruptedCopy() throws Exception {
        Set<String> accounts = Collections.synchronizedSet(new HashSet<>());
        Context isolated = isolatedContext("resume-original-" + UUID.randomUUID() + "-", accounts);
        Uri tree = SpectrogramTestDocuments.grant(app);
        DocumentFile folder = DocumentFile.fromTreeUri(app, tree);
        assertNotNull(folder);
        String title = "Run" + System.nanoTime() + "ResumeOriginal";
        String identity = UUID.randomUUID().toString();
        String series = "completed-" + identity;
        String detached = "recovered-original-" + identity;
        SharedPreferences pending = isolated.getSharedPreferences("pending-aswf", 0);
        SharedPreferences catalog = isolated.getSharedPreferences("aswf-series", 0);
        SpectrogramStorage.beginExport();
        try {
            File original, target;
            byte[] expected;
            try (ColdState first = ColdState.reset()) {
                assertTrue(PrefHelper.getASSharedPreferences(isolated).edit()
                        .putString(Constants.CONFIG.CONF_DIRECTORY_SELECTED, tree.toString()).commit());
                original = SpectrogramStorage.newRecording(isolated, title, 1700000000000L);
                try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(
                        original.getPath(), nativeMetadata(identity), 3, new long[]{0, 0, 0})) {
                    writer.write(new long[]{1, 2, 3}, 1000000);
                    writer.complete();
                }
                expected = bytes(original);
                assertTrue(pending.edit().putLong(original.getName(), 1L).commit());
                File staged = SpectrogramRecovery.recoverCopy(isolated, original);
                target = SpectrogramCatalog.recoveryTarget(isolated, staged);
                // Process stopped after replaceTail committed the journal, before the rename.
                assertTrue(catalog.edit().putString(series, target.getName())
                        .putString(detached, original.getName())
                        .putString("pending-recovery/" + target.getName(), detached).commit());
                assertTrue(staged.isFile());
                assertFalse(target.exists());
            }
            try (ColdState restart = ColdState.reset()) {
                assertEquals(Collections.singletonList(target), SpectrogramStorage.interrupted(isolated));
                assertFalse(catalog.contains("pending-recovery/" + target.getName()));
                assertEquals(Collections.singletonList(target), SpectrogramCatalog.lastSeries(isolated, target));
                assertEquals(1L, pending.getLong(original.getName(), 0));
                assertTrue(SpectrogramStorage.hasPending(isolated));
                byte[] resumed = bytes(target);
                retryPublication(isolated);
                assertFalse(SpectrogramStorage.hasPending(isolated));
                assertTrue(SpectrogramStorage.hasReceipt(isolated, original));
                assertFalse(SpectrogramStorage.hasReceipt(isolated, target));
                assertEquals(Collections.singletonList(target), SpectrogramStorage.interrupted(isolated));
                assertArrayEquals(expected, bytes(original));
                assertArrayEquals(resumed, bytes(target));
                DocumentFile document = folder.findFile(original.getName());
                assertNotNull(document);
                assertArrayEquals(expected, providerBytes(document.getUri()));
                assertNull(folder.findFile(target.getName()));
                retryPublication(isolated);
                assertEquals(1, matchingDocuments(folder, title));
            }
        } finally {
            SpectrogramStorage.endExport();
            forgetPreferences(accounts);
            for (DocumentFile doc : folder.listFiles())
                if (doc.getName() != null && doc.getName().startsWith(title)) assertTrue(doc.delete());
        }
    }

    @Test public void recoveredCopyPublishesThroughProviderWhileOriginalKeepsMinusThreeTombstone() throws Exception {
        String tag = Long.toString(System.nanoTime());
        String title = "Run" + tag + "Recovered";
        String prefix = "aswf-provider-recovered-" + UUID.randomUUID() + "-";
        Set<String> accounts = Collections.synchronizedSet(new HashSet<>());
        Context isolated = isolatedContext(prefix, accounts);
        DocumentFile folder = null;
        File copy = null;
        SpectrogramStorage.beginExport();
        try (ColdState cold = ColdState.reset()) {
            Uri tree = SpectrogramTestDocuments.grant(app);
            folder = DocumentFile.fromTreeUri(app, tree);
            assertNotNull(folder);
            assertTrue(PrefHelper.getASSharedPreferences(isolated).edit()
                    .putString(Constants.CONFIG.CONF_DIRECTORY_SELECTED, tree.toString()).commit());
            String identity = UUID.randomUUID().toString();
            String series = "recovered-series-" + tag;
            File original = SpectrogramStorage.newRecording(isolated, title, 1700000000000L);
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(
                    original.getPath(), nativeMetadata(identity), 3, new long[]{0, 0, 0})) {
                writer.write(new long[]{1, 2, 3}, 1000000);
                writer.syncCheckpoint();
                writer.write(new long[]{4, 5, 6}, 2000000);
            }
            byte[] interruptedBytes = bytes(original);
            SpectrogramCatalog.register(isolated, original, series);
            SpectrogramStorage.retainInterrupted(isolated, original, null);
            SharedPreferences pending = isolated.getSharedPreferences("pending-aswf", 0);
            assertEquals(-2L, pending.getLong(original.getName(), 0));

            File staged = SpectrogramRecovery.recoverCopy(isolated, original);
            copy = SpectrogramCatalog.replace(isolated, original, staged);
            assertEquals(series, SpectrogramCatalog.id(isolated, copy));
            assertTrue(SpectrogramCatalog.id(isolated, original).startsWith("recovered-original-"));
            assertFalse(staged.exists());
            assertEquals(-2L, pending.getLong(original.getName(), 0));
            byte[] expected = bytes(copy);
            try (aswf8.AswfReader reader = aswf8.AswfReader.open(copy.getPath())) {
                assertTrue(reader.isComplete());
                assertEquals(2, reader.rowCount());
                assertArrayEquals(new long[]{1, 2, 3}, reader.readRow(0).counts);
                assertArrayEquals(new long[]{4, 5, 6}, reader.readRow(1).counts);
            }

            // Register before recovery so the callback cannot be missed if publication is fast.
            SharedPreferences publishedPrefs = isolated.getSharedPreferences("published-aswf", 0);
            File recovered = copy;
            awaitPublicationCleanup(isolated, recovered, () -> SpectrogramStorage.recovered(isolated, original, recovered));

            // -3 retires the interrupted original only; the recovered copy owns the provider receipt.
            assertEquals(-3L, pending.getLong(original.getName(), 0));
            assertFalse(SpectrogramStorage.hasReceipt(isolated, original));
            assertPublishedReceipt(isolated, copy, identity, expected, tree.getAuthority());
            assertEquals(copy.getName(), folder.findFile(copy.getName()).getName());
            assertArrayEquals(interruptedBytes, bytes(original));
            assertArrayEquals(expected, bytes(copy));
            assertEquals(Collections.singletonList(copy), SpectrogramCatalog.lastSeries(isolated, copy));
            assertTrue(SpectrogramCatalog.lastSeries(isolated, original).isEmpty());
            String receipt = publishedPrefs.getString(copy.getName(), null);
            assertEquals(1, matchingDocuments(folder, copy.getName()));

            // Retry skips the -3 marker and the already published copy without changing either receipt.
            retryPublication(isolated);
            assertEquals(-3L, pending.getLong(original.getName(), 0));
            assertFalse(pending.contains(copy.getName()));
            assertEquals(receipt, publishedPrefs.getString(copy.getName(), null));
            assertTrue(SpectrogramStorage.interrupted(isolated).isEmpty());
            assertArrayEquals(interruptedBytes, bytes(original));
            assertArrayEquals(expected, providerBytes(Uri.parse(new JSONObject(receipt).getString("uri"))));
            assertEquals(1, matchingDocuments(folder, copy.getName()));
        } finally {
            SpectrogramStorage.endExport();
            forgetPreferences(accounts);
            if (folder != null && copy != null) {
                DocumentFile published = folder.findFile(copy.getName());
                if (published != null && published.exists()) assertTrue(published.delete());
            }
        }
    }

    @Test public void retryWhilePublicationFinishingSkipsQueueAndKeepsOriginalIntact() throws Exception {
        String tag = Long.toString(System.nanoTime());
        String title = "Run" + tag + "Delayed";
        String holdName = "Run" + tag + "Hold.txt";
        Set<String> accounts = Collections.synchronizedSet(new HashSet<>());
        Context isolated = isolatedContext("finishing-retry-" + UUID.randomUUID() + "-", accounts);
        DocumentFile folder = null;
        DocumentFile hold = null;
        // The original is read after the receipt is committed. A verified working
        // copy without an active reader is eligible for asynchronous eviction.
        SpectrogramStorage.beginExport();
        try (ColdState cold = ColdState.reset()) {
            Uri tree = SpectrogramTestDocuments.grant(app);
            folder = DocumentFile.fromTreeUri(app, tree);
            assertNotNull(folder);
            assertTrue(PrefHelper.getASSharedPreferences(isolated).edit()
                    .putString(Constants.CONFIG.CONF_DIRECTORY_SELECTED, tree.toString()).commit());
            File directory = new File(isolated.getFilesDir(), "spectrograms");
            assertTrue(directory.isDirectory() || directory.mkdirs());
            File source = new File(directory, title + ".aswf");
            String identity = UUID.randomUUID().toString();
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(
                    source.getPath(), nativeMetadata(identity), 3, new long[]{0, 0, 0})) {
                writer.write(new long[]{7, 8, 9}, 1000000);
                writer.complete();
            }
            byte[] original = bytes(source);
            hold = folder.createFile("text/plain", holdName);
            assertNotNull(hold);
            SharedPreferences pending = isolated.getSharedPreferences("pending-aswf", 0);
            SharedPreferences destinations = isolated.getSharedPreferences("live-aswf-documents", 0);
            CountDownLatch pendingCleared = new CountDownLatch(1);
            CountDownLatch bindingCleared = new CountDownLatch(1);
            SharedPreferences.OnSharedPreferenceChangeListener watchPending = (prefs, key) -> {
                if (source.getName().equals(key) && !prefs.contains(key)) pendingCleared.countDown();
            };
            SharedPreferences.OnSharedPreferenceChangeListener watchBinding = (prefs, key) -> {
                if (source.getName().equals(key) && !prefs.contains(key)) bindingCleared.countDown();
            };
            pending.registerOnSharedPreferenceChangeListener(watchPending);
            destinations.registerOnSharedPreferenceChangeListener(watchBinding);
            try {
                SpectrogramStorage.publishLater(isolated, source, 1);
                long deadline = SystemClock.elapsedRealtime() + 10000;
                while (hold.length() == 0 && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(10);
                assertEquals("Publication did not reach the delayed destination read", 1L, hold.length());
                String name = source.getName();
                DocumentFile first = folder.findFile(name);
                assertNotNull(first);
                assertEquals(1L, pending.getLong(name, -1));
                assertEquals(first.getUri().toString(), destinations.getString(name, null));
                assertFalse(SpectrogramStorage.hasReceipt(isolated, source));

                // Explicit retries must skip the record while its first publication is still finishing.
                retryPublication(isolated);
                retryPublication(isolated);
                assertArrayEquals(original, bytes(source));
                assertEquals(1L, pending.getLong(name, -1));
                assertEquals(first.getUri().toString(), destinations.getString(name, null));
                assertFalse(SpectrogramStorage.hasReceipt(isolated, source));
                assertNull(folder.findFile("Retry-" + name));

                assertTrue(hold.delete());
                hold = null;
                assertTrue("Publication did not clear its pending marker",
                        pendingCleared.await(20, TimeUnit.SECONDS));
                assertTrue("Publication did not clear its live binding",
                        bindingCleared.await(20, TimeUnit.SECONDS));
            } finally {
                pending.unregisterOnSharedPreferenceChangeListener(watchPending);
                destinations.unregisterOnSharedPreferenceChangeListener(watchBinding);
            }
            assertPublishedReceipt(isolated, source, identity, original, tree.getAuthority());
            assertArrayEquals(original, bytes(source));
            try (aswf8.AswfReader reader = aswf8.AswfReader.open(source.getPath())) {
                assertTrue(reader.isComplete());
                assertEquals(1, reader.rowCount());
                assertArrayEquals(new long[]{7, 8, 9}, reader.readRow(0).counts);
            }
            assertEquals(1, matchingDocuments(folder, title));
        } finally {
            SpectrogramStorage.endExport();
            if (hold != null && hold.exists()) assertTrue(hold.delete());
            if (folder != null) {
                for (DocumentFile file : folder.listFiles()) {
                    String name = file.getName();
                    if (name.startsWith(title) || name.startsWith("Retry-" + title))
                        assertTrue(file.delete());
                }
            }
            forgetPreferences(accounts);
        }
    }

    @Test public void publishRejectsNonFileReservationsAndForeignDeviceRaces() throws Exception {
        java.lang.reflect.Method publish = SpectrogramCatalog.class.getDeclaredMethod(
                "publish", File.class, File.class);
        publish.setAccessible(true);
        File staged = sandbox.newFile("boundary.aswf.recovering");
        byte[] content = {5, 6, 7};
        write(staged, content);
        File[] blocked = {sandbox.newFolder("occupied.aswf"),
                new File(new File(sandbox.getRoot(), "missing"), "unreachable.aswf")};
        for (File target : blocked) {
            Throwable failure = assertThrows(java.lang.reflect.InvocationTargetException.class,
                    () -> publish.invoke(null, staged, target)).getCause();
            assertTrue(failure instanceof IOException);
            assertEquals("Cannot publish recovered ASWF", failure.getMessage());
            assertTrue(failure.getCause() instanceof android.system.ErrnoException);
            assertTrue(target == blocked[0] ? target.isDirectory() : !target.exists());
            assertArrayEquals(content, bytes(staged));
        }
        File external = app.getExternalFilesDir(null);
        assertNotNull(external);
        // Only lstat sees the second volume. Creation and cleanup stay in the test directory.
        String elsewhere = external.getPath();
        assertTrue(android.system.Os.lstat(sandbox.getRoot().getPath()).st_dev
                != android.system.Os.lstat(elsewhere).st_dev);
        File replaced = new File(sandbox.getRoot(), "device-race.aswf");
        File changedPath = new File(replaced.getPath()) {
            private int reads;
            @Override public String getPath() { return ++reads == 2 ? elsewhere : super.getPath(); }
        };
        assertEquals(Boolean.FALSE, publish.invoke(null, staged, changedPath));
        assertTrue(replaced.isFile());
        assertEquals(0, replaced.length());
        assertArrayEquals(content, bytes(staged));
        assertTrue(replaced.delete());
        File kept = new File(sandbox.getRoot(), "lost-rename.aswf");
        File foreignPath = new File(kept.getPath()) {
            private int reads;
            @Override public String getPath() { return ++reads == 3 ? elsewhere : super.getPath(); }
        };
        File refusing = new File(sandbox.getRoot(), "refusing.aswf.recovering") {
            @Override public boolean renameTo(File destination) {
                assertSame(foreignPath, destination);
                return false;
            }
        };
        write(refusing, content);
        Throwable failure = assertThrows(java.lang.reflect.InvocationTargetException.class,
                () -> publish.invoke(null, refusing, foreignPath)).getCause();
        assertTrue(failure instanceof IOException);
        assertEquals("Cannot publish recovered ASWF", failure.getMessage());
        assertTrue(kept.isFile());
        assertEquals(0, kept.length());
        assertArrayEquals(content, bytes(refusing));
        assertTrue(kept.delete());
    }

    @Test public void coldReconcilePreservesUnsafeJournalAndResolvesBoundOrPresentTargets() throws Exception {
        Set<String> accounts = Collections.synchronizedSet(new HashSet<>());
        Context isolated = isolatedContext("catalog-journal-" + UUID.randomUUID() + "-", accounts);
        File dir = sandbox.newFolder("spectrograms");
        File outside = sandbox.newFile("bound.aswf");
        File plain = new File(dir, "Legacy-local.aswf");
        File replaced = new File(dir, "Recovered-present.aswf");
        File original = new File(dir, "Spectrogram-old.aswf");
        String detached = "recovered-original-" + UUID.randomUUID();
        String journal = "pending-recovery/" + replaced.getName();
        String unsafe = "pending-recovery/nested/" + replaced.getName();
        SharedPreferences catalog = isolated.getSharedPreferences("aswf-series", 0);
        byte[] localBytes = {1, 2}, restoredBytes = {4, 5, 6}, outsideBytes = {7, 8};
        try {
            write(plain, localBytes);
            write(replaced, restoredBytes);
            write(original, new byte[]{9});
            write(outside, outsideBytes);
            assertTrue(catalog.edit().putString("legacy", plain.getName())
                    .putString("bound", outside.getName())
                    .putString("run", replaced.getName())
                    .putString(detached, original.getName())
                    .putString(journal, detached)
                    .putString(unsafe, "occupied").commit());
            assertTrue(isolated.getSharedPreferences("aswf-direct", 0).edit()
                    .putString(outside.getName(), Uri.fromFile(outside).toString()).commit());
            try (ColdState cold = ColdState.reset()) {
                SpectrogramCatalog.initialize(isolated);
                assertEquals(Collections.singletonList(outside), SpectrogramCatalog.files(isolated, "bound"));
                assertTrue(SpectrogramCatalog.localFiles(isolated).contains(plain));
                assertFalse(SpectrogramCatalog.localFiles(isolated).contains(outside));
                assertEquals(Collections.singletonList(replaced), SpectrogramCatalog.files(isolated, "run"));
                assertEquals(Collections.singletonList(original), SpectrogramCatalog.files(isolated, detached));
                assertFalse(catalog.contains(journal));
                assertEquals("occupied", catalog.getString(unsafe, null));
                assertTrue(SpectrogramCatalog.files(isolated, null).isEmpty());
                assertTrue(SpectrogramCatalog.files(isolated, journal).isEmpty());
                assertArrayEquals(localBytes, bytes(plain));
                assertArrayEquals(restoredBytes, bytes(replaced));
                assertArrayEquals(outsideBytes, bytes(outside));
            }
        } finally { forgetPreferences(accounts); }
    }

    @Test public void replaceTailRefusesOccupiedTargetOrAbsentStageWithoutTouchingHistory() throws Exception {
        Set<String> accounts = Collections.synchronizedSet(new HashSet<>());
        Context isolated = isolatedContext("replace-unavailable-" + UUID.randomUUID() + "-", accounts);
        File dir = sandbox.newFolder("spectrograms");
        String series = "run-" + UUID.randomUUID();
        File original = new File(dir, "Spectrogram-original.aswf");
        File target = new File(dir, "Recovered-tail.aswf");
        File staged = new File(target.getPath() + SpectrogramCatalog.STAGING);
        SharedPreferences catalog = isolated.getSharedPreferences("aswf-series", 0);
        List<File> history = Collections.singletonList(original);
        byte[] originalBytes = {3, 4}, neighbour = {7, 8};
        try {
            write(original, originalBytes);
            assertTrue(catalog.edit().putString(series, original.getName()).commit());
            try (ColdState cold = ColdState.reset()) {
                SpectrogramCatalog.initialize(isolated);
                write(target, neighbour);
                IOException occupied = assertThrows(IOException.class,
                        () -> SpectrogramCatalog.replaceTail(isolated, series, history, staged));
                assertEquals("Recovery target unavailable", occupied.getMessage());
                assertArrayEquals(neighbour, bytes(target));
                assertEquals(history, SpectrogramCatalog.files(isolated, series));
                assertFalse(SpectrogramCatalog.retained(target));
                assertEquals(1, catalog.getAll().size());
                assertTrue(target.delete());
                IOException absent = assertThrows(IOException.class,
                        () -> SpectrogramCatalog.replaceTail(isolated, series, history, staged));
                assertEquals("Recovery target unavailable", absent.getMessage());
                assertFalse(target.exists());
                assertFalse(staged.exists());
                assertEquals(history, SpectrogramCatalog.files(isolated, series));
                assertEquals(history, SpectrogramCatalog.lastSeries(isolated, original));
                assertEquals(series, SpectrogramCatalog.id(isolated, original));
                assertArrayEquals(originalBytes, bytes(original));
                assertEquals(1, catalog.getAll().size());
            }
        } finally { forgetPreferences(accounts); }
    }

    @Test public void materializeReturnsForDirectDocumentAndRejectsMissingReceiptOrMembership() throws Exception {
        Set<String> accounts = Collections.synchronizedSet(new HashSet<>());
        Context isolated = isolatedContext("materialize-" + UUID.randomUUID() + "-", accounts);
        File dir = sandbox.newFolder("spectrograms"), direct = new File(dir, "Direct.aswf");
        File unverified = new File(dir, "NoReceipt.aswf"), unretained = new File(dir, "NotRetained.aswf");
        assertTrue(isolated.getSharedPreferences("aswf-direct", 0).edit()
                .putString(direct.getName(), Uri.fromFile(direct).toString()).commit());
        String proof = new JSONObject().put("uri", Uri.fromFile(new File(sandbox.getRoot(), "copy.aswf")).toString())
                .put("size", 0).put("sha256", "").toString();
        assertTrue(isolated.getSharedPreferences("published-aswf", 0).edit().putString(unretained.getName(), proof).commit());
        try {
            SpectrogramStorage.materialize(isolated, direct, new CancellationToken());
            assertFalse(direct.exists());
            for (File missing : new File[]{unverified, unretained}) {
                IOException failure = assertThrows(IOException.class, () -> SpectrogramStorage.materialize(isolated, missing, new CancellationToken()));
                assertEquals("Missing " + missing.getName(), failure.getMessage());
                assertFalse(missing.exists());
            }
        } finally { forgetPreferences(accounts); }
    }
    @Test public void discardVerifiedDefersFinishingOrExportAndRejectsReplacedPrivateCopy() throws Exception {
        Set<String> accounts = Collections.synchronizedSet(new HashSet<>());
        Context isolated = isolatedContext("discard-verified-" + UUID.randomUUID() + "-", accounts);
        try (ColdState cold = ColdState.reset()) {
            File dir = sandbox.newFolder("spectrograms"), dest = sandbox.newFolder("dest");
            SpectrogramStorage.interrupted(isolated);
            assertTrue(PrefHelper.getASSharedPreferences(isolated).edit().putString(
                    Constants.CONFIG.CONF_DIRECTORY_SELECTED, dest.getPath()).commit());
            File finishing = new File(dir, "Finishing.aswf");
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(finishing.getPath(),
                    nativeMetadata(UUID.randomUUID().toString()), 3, new long[]{0, 0, 0})) {
                writer.write(new long[]{1, 2, 3}, 1000000); writer.complete();
            }
            byte[] raw = bytes(finishing);
            File destination = new File(dest, finishing.getName());
            write(destination, raw);
            SpectrogramStorage.bind(isolated, finishing, Uri.fromFile(destination));
            awaitPublicationCleanup(isolated, finishing, () -> {
                synchronized (SpectrogramStorage.class) {
                    SpectrogramStorage.publishLater(isolated, finishing, 1);
                    try { SpectrogramStorage.discardVerified(finishing, "proof",
                            android.system.Os.lstat(finishing.getPath())); }
                    catch (Exception e) { throw new RuntimeException(e); }
                }
            });
            assertTrue(SpectrogramStorage.hasReceipt(isolated, finishing));
            assertArrayEquals(raw, bytes(finishing));
            assertArrayEquals(raw, bytes(destination));
            File changed = new File(dir, "changed.aswf"); String proof = "receipt";
            SharedPreferences saved = isolated.getSharedPreferences("published-aswf", 0); byte[] original = {1, 2, 3}, fresh = {4, 5, 6};
            write(changed, original); assertTrue(saved.edit().putString(changed.getName(), proof).commit());
            android.system.StructStat snapshot = android.system.Os.lstat(changed.getPath());
            SpectrogramStorage.beginExport();
            try {
                SpectrogramStorage.discardVerified(changed, proof, snapshot);
                assertArrayEquals(original, bytes(changed));
            } finally { SpectrogramStorage.endExport(); }
            File replacement = new File(dir, "replacement.tmp");
            write(replacement, fresh);
            assertTrue(changed.delete());
            assertTrue(replacement.renameTo(changed));
            assertEquals("Private ASWF changed during verification", assertThrows(IOException.class,
                    () -> SpectrogramStorage.discardVerified(changed, proof, snapshot)).getMessage());
            assertArrayEquals(fresh, bytes(changed));
            android.system.StructStat retimed = android.system.Os.lstat(changed.getPath());
            assertTrue(changed.setLastModified(946684800000L));
            if (android.os.Build.VERSION.SDK_INT >= 27)
                assertEquals("Private ASWF changed during verification", assertThrows(IOException.class,
                        () -> SpectrogramStorage.discardVerified(changed, proof, retimed)).getMessage());
            android.system.StructStat grown = android.system.Os.lstat(changed.getPath());
            try (FileOutputStream out = new FileOutputStream(changed, true)) { out.write(7); }
            assertEquals("Private ASWF changed during verification", assertThrows(IOException.class,
                    () -> SpectrogramStorage.discardVerified(changed, proof, grown)).getMessage());
            // A procfs inode is on a different device, independent of external storage.
            android.system.StructStat foreign = android.system.Os.lstat("/proc/self");
            assertNotEquals(grown.st_dev, foreign.st_dev);
            assertEquals("Private ASWF changed during verification", assertThrows(IOException.class,
                    () -> SpectrogramStorage.discardVerified(changed, proof, foreign)).getMessage());
            assertArrayEquals(new byte[]{4, 5, 6, 7}, bytes(changed));
            assertEquals(proof, saved.getString(changed.getName(), null));
        } finally { forgetPreferences(accounts); }
    }

    @Test @androidx.test.filters.SdkSuppress(minSdkVersion = 27)
    public void verifiedCopyCannotBeDiscardedAfterOnlyItsPermissionsChanged() throws Exception {
        Set<String> accounts = Collections.synchronizedSet(new HashSet<>());
        Context isolated = isolatedContext("ctime-" + UUID.randomUUID() + "-", accounts);
        try (ColdState cold = ColdState.reset()) {
            File directory = sandbox.newFolder("spectrograms");
            SpectrogramStorage.interrupted(isolated);
            File file = new File(directory, "permission-change.aswf");
            byte[] original = {3, 5, 8};
            write(file, original);
            SharedPreferences saved = isolated.getSharedPreferences("published-aswf", 0);
            String proof = "original receipt";
            assertTrue(saved.edit().putString(file.getName(), proof).commit());
            android.system.StructStat verified = android.system.Os.lstat(file.getPath());
            // Only metadata changes. Wait for the filesystem clock tick, not a fixed delay.
            long deadline = android.os.SystemClock.elapsedRealtime() + 2000;
            android.system.StructStat current;
            int mode = 0400;
            do {
                android.system.Os.chmod(file.getPath(), mode);
                current = android.system.Os.lstat(file.getPath());
                mode = mode == 0400 ? 0600 : 0400;
            } while (verified.st_ctim.equals(current.st_ctim) && android.os.SystemClock.elapsedRealtime() < deadline);
            assertEquals(verified.st_ino, current.st_ino);
            assertEquals(verified.st_size, current.st_size);
            assertEquals(verified.st_mtim, current.st_mtim);
            assertNotEquals(verified.st_ctim, current.st_ctim);
            IOException conflict = assertThrows(IOException.class,
                    () -> SpectrogramStorage.discardVerified(file, proof, verified));
            assertEquals("Private ASWF changed during verification", conflict.getMessage());
            assertArrayEquals(original, bytes(file));
            assertEquals(proof, saved.getString(file.getName(), null));
        } finally {
            forgetPreferences(accounts);
        }
    }

    private static void awaitCleanup(java.util.concurrent.ExecutorService cleanup) throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        cleanup.execute(done::countDown);
        assertTrue("Reclaim did not finish", done.await(20, TimeUnit.SECONDS));
    }

    @Test public void reclaimRacesKeepFailedCopiesAndSeeCurrentPublicationState() throws Exception {
        String tag = Long.toString(System.nanoTime());
        Set<String> accounts = Collections.synchronizedSet(new HashSet<>());
        Context isolated = isolatedContext("reclaim-races-" + UUID.randomUUID() + "-", accounts);
        DocumentFile folder = null, rejected = null, offline = null;
        java.lang.reflect.Field cleanupField = SpectrogramStorage.class.getDeclaredField("cleanup");
        java.lang.reflect.Field publisherField = SpectrogramStorage.class.getDeclaredField("publisher");
        cleanupField.setAccessible(true); publisherField.setAccessible(true);
        java.util.concurrent.ExecutorService cleanup = (java.util.concurrent.ExecutorService) cleanupField.get(null);
        java.util.concurrent.ExecutorService publisher = (java.util.concurrent.ExecutorService) publisherField.get(null);
        try (ColdState cold = ColdState.reset()) {
            File source = SpectrogramStorage.newRecording(isolated, "ReclaimRace", 1700000000000L);
            byte[] raw = {1, 2, 3}; write(source, raw);
            SpectrogramCatalog.register(isolated, source, UUID.randomUUID().toString());
            String name = source.getName(); File destination = new File(sandbox.getRoot(), "copy-" + name); write(destination, raw);
            SharedPreferences saved = isolated.getSharedPreferences("published-aswf", 0), pending = isolated.getSharedPreferences("pending-aswf", 0);
            String proof = new JSONObject().put("uri", Uri.fromFile(destination).toString()).put("size", raw.length)
                    .put("sha256", Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(raw), Base64.NO_WRAP)).toString();
            assertTrue(saved.edit().putString(name, proof).commit());
            // A second release before reclaim starts must not enqueue another reclaim.
            synchronized (SpectrogramStorage.class) { SpectrogramStorage.release(source); SpectrogramStorage.release(source); }
            awaitCleanup(cleanup); assertFalse(source.exists()); assertArrayEquals(raw, bytes(destination));
            // A receipt lost before reclaim starts keeps the private file.
            write(source, raw);
            synchronized (SpectrogramStorage.class) { SpectrogramStorage.release(source); assertTrue(saved.edit().remove(name).commit()); }
            awaitCleanup(cleanup); assertTrue(source.isFile()); assertNull(saved.getString(name, null));
            // A pending marker already present keeps the private file and its receipt.
            assertTrue(saved.edit().putString(name, proof).commit()); assertTrue(pending.edit().putLong(name, 17).commit());
            SpectrogramStorage.release(source); awaitCleanup(cleanup);
            assertTrue(source.isFile()); assertEquals(17L, pending.getLong(name, 0)); assertEquals(proof, saved.getString(name, null));
            assertTrue(pending.edit().remove(name).commit()); assertTrue(saved.edit().remove(name).commit());
            folder = DocumentFile.fromTreeUri(app, SpectrogramTestDocuments.grant(app)); assertNotNull(folder);
            rejected = folder.createFile("application/octet-stream", "Run" + tag + "NullHandle.aswf");
            offline = folder.createFile("text/plain", "Run" + tag + "Offline.txt"); assertNotNull(rejected); assertNotNull(offline);
            String rejectedProof = new JSONObject().put("uri", rejected.getUri().toString()).put("size", raw.length)
                    .put("sha256", Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(raw), Base64.NO_WRAP)).toString();
            assertTrue(saved.edit().putString(name, rejectedProof).commit());
            // Hold the publisher so reclaim observes an absent pending marker while publication still finishes.
            CountDownLatch held = new CountDownLatch(2), release = new CountDownLatch(1), failedAgain = new CountDownLatch(1);
            for (int i = 0; i < 2; i++) publisher.execute(() -> {
                held.countDown(); try { release.await(20, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } });
            assertTrue(held.await(20, TimeUnit.SECONDS));
            SharedPreferences.OnSharedPreferenceChangeListener watch = (prefs, key) -> {
                if (name.equals(key) && Long.valueOf(-1).equals(prefs.getAll().get(key))) failedAgain.countDown();
            };
            pending.registerOnSharedPreferenceChangeListener(watch);
            try {
                synchronized (SpectrogramStorage.class) {
                    SpectrogramStorage.release(source); SpectrogramStorage.publishLater(isolated, source, 1);
                    assertTrue(pending.edit().remove(name).commit()); SpectrogramStorage.release(source);
                }
                awaitCleanup(cleanup);
                assertTrue(source.isFile()); assertFalse(pending.contains(name)); assertEquals(rejectedProof, saved.getString(name, null));
                release.countDown();
                assertTrue("Final reclaim did not report provider failure", failedAgain.await(20, TimeUnit.SECONDS));
                awaitCleanup(cleanup);
                assertTrue(source.isFile()); assertEquals(-1L, pending.getLong(name, -1)); assertEquals(rejectedProof, saved.getString(name, null));
            } finally { release.countDown(); pending.unregisterOnSharedPreferenceChangeListener(watch); }
        } finally {
            forgetPreferences(accounts);
            for (DocumentFile document : new DocumentFile[]{rejected, offline}) if (document != null && document.exists()) document.delete();
        }
    }
}
