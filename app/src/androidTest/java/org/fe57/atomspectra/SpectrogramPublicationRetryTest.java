package org.fe57.atomspectra;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.SystemClock;
import androidx.documentfile.provider.DocumentFile;
import androidx.test.platform.app.InstrumentationRegistry;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import java.io.File;
import java.io.RandomAccessFile;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.fe57.atomspectra.Constants.CONFIG.CONF_DIRECTORY_SELECTED;
import static org.junit.Assert.*;

/** Publication failure must retain the private file and never overwrite a replaced document. */
public class SpectrogramPublicationRetryTest {
    private final Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();

    private final String prefix = "aswf-retry-" + UUID.randomUUID() + "-";
    private final java.util.List<String> stores = Arrays.asList("pending-aswf", "published-aswf",
            "live-aswf-documents", "aswf-series", "aswf-native", Constants.ATOMSPECTRA_PREFERENCES);
    // Keep retry and its receipts separate from the global queue used by background cleanup.
    private final Context isolated = new android.content.ContextWrapper(app) {
        @Override public Context getApplicationContext() { return this; }
        @Override public SharedPreferences getSharedPreferences(String name, int mode) {
            if (stores.contains(name))
                name = prefix + name;
            return super.getSharedPreferences(name, mode);
        }
    };

    @org.junit.After public void releaseQueue() {
        for (String key : stores) {
            if (android.os.Build.VERSION.SDK_INT >= 24) app.deleteSharedPreferences(prefix + key);
            else assertTrue(isolated.getSharedPreferences(key, 0).edit().clear().commit());
        }
    }

    private void retry() throws Exception { retry(isolated); }

    // Android can apply a commit in memory before reporting a disk error. Preserve that order.
    static Context onCommit(Context base, String store, java.util.concurrent.Callable<Boolean> result) {
        return new android.content.ContextWrapper(base) {
            @Override public Context getApplicationContext() { return this; }
            @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                SharedPreferences preferences = super.getSharedPreferences(name, mode);
                if (!name.equals(store)) return preferences;
                return (SharedPreferences) java.lang.reflect.Proxy.newProxyInstance(
                        getClassLoader(), new Class<?>[]{SharedPreferences.class}, (proxy, method, args) -> {
                            if (!"edit".equals(method.getName())) return method.invoke(preferences, args);
                            SharedPreferences.Editor editor = preferences.edit();
                            return java.lang.reflect.Proxy.newProxyInstance(getClassLoader(),
                                    new Class<?>[]{SharedPreferences.Editor.class}, (wrapper, call, values) -> {
                                        Object actual = call.invoke(editor, values);
                                        if ("commit".equals(call.getName())) return result.call();
                                        return actual == editor ? wrapper : actual;
                                    });
                        });
            }
        };
    }

    private void retry(Context context) throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        SpectrogramStorage.retry(context, done::countDown);
        assertTrue(done.await(15, TimeUnit.SECONDS));
    }

    @Test public void withdrawnRetryCannotPublishAndRegisteringAgainStillWorks() throws Exception {
        SpectrogramStorage.interrupted(app);
        org.junit.rules.TemporaryFolder sandbox = new org.junit.rules.TemporaryFolder(app.getCacheDir());
        sandbox.create();
        try {
            File directory = sandbox.newFolder("spectrograms");
            File destination = sandbox.newFolder("output");
            File source = new File(directory, prefix + "withdrawn.aswf");
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(source.getPath(), 3)) {
                writer.write(new long[]{9, 3, 5}, 1500000);
                writer.complete();
            }
            byte[] expected = java.nio.file.Files.readAllBytes(source.toPath());
            SharedPreferences pending = isolated.getSharedPreferences("pending-aswf", 0);
            assertTrue(PrefHelper.getASSharedPreferences(isolated).edit()
                    .putString(CONF_DIRECTORY_SELECTED, android.net.Uri.fromFile(destination).toString()).commit());
            assertTrue(pending.edit().putLong(source.getName(), 1L).commit());
            java.util.concurrent.atomic.AtomicBoolean removed = new java.util.concurrent.atomic.AtomicBoolean();
            Context withdrawing = new android.content.ContextWrapper(isolated) {
                @Override public Context getApplicationContext() { return this; }
                @Override public File getFilesDir() { return sandbox.getRoot(); }
                @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                    if (!"pending-aswf".equals(name)) return super.getSharedPreferences(name, mode);
                    return (SharedPreferences) java.lang.reflect.Proxy.newProxyInstance(getClassLoader(),
                            new Class<?>[]{SharedPreferences.class}, (proxy, method, args) -> {
                                Object result = method.invoke(pending, args);
                                // The retry already picked this entry. Withdraw it before publishActive rereads it.
                                if ("getLong".equals(method.getName()) && source.getName().equals(args[0])
                                        && removed.compareAndSet(false, true))
                                    assertTrue(pending.edit().remove(source.getName()).commit());
                                return result;
                            });
                }
            };
            retry(withdrawing);
            assertTrue(removed.get());
            assertFalse(pending.contains(source.getName()));
            assertFalse(SpectrogramStorage.hasReceipt(isolated, source));
            assertArrayEquals(new String[0], destination.list());
            assertArrayEquals(expected, java.nio.file.Files.readAllBytes(source.toPath()));
            assertTrue(pending.edit().putLong(source.getName(), 1L).commit());
            retry(withdrawing);
            assertFalse(pending.contains(source.getName()));
            assertEquals(1, destination.listFiles().length);
            assertArrayEquals(expected, java.nio.file.Files.readAllBytes(destination.listFiles()[0].toPath()));
        } finally {
            sandbox.delete();
        }
    }

    @Test public void exhaustedPrivateVolumeRejectsRecordingBeforeReservingAName() throws Exception {
        SpectrogramStorage.interrupted(app);
        // procfs exposes no allocatable blocks. Only StatFs should be reached.
        Context noSpace = new android.content.ContextWrapper(isolated) {
            @Override public File getFilesDir() { return new File("/proc/self"); }
        };
        assertEquals(0, new android.os.StatFs(noSpace.getFilesDir().getPath()).getAvailableBytes());
        try {
            SpectrogramStorage.newRecording(noSpace, prefix, 1700000000000L);
            fail("Recording without the safety reserve");
        } catch (java.io.IOException expected) {
            assertEquals(app.getString(R.string.spg_disk), expected.getMessage());
        }
        assertTrue(isolated.getSharedPreferences("aswf-native", 0).getAll().isEmpty());
        assertTrue(isolated.getSharedPreferences("pending-aswf", 0).getAll().isEmpty());
    }

    @Test public void invalidWorkingTreeStillPreviewsAndReservesDistinctPrivateConversions() throws Exception {
        SpectrogramStorage.interrupted(app);
        String invalidTree = "content://" + SpectrogramTestDocuments.AUTHORITY + "/document/noTree";
        assertTrue(PrefHelper.getASSharedPreferences(isolated).edit()
                .putString(CONF_DIRECTORY_SELECTED, invalidTree).commit());
        String stem = prefix + "river-2026-11-28_17-48-04";
        String raw = "Spectrogram-" + stem + ".txt";
        org.junit.rules.TemporaryFolder sandbox = new org.junit.rules.TemporaryFolder(app.getCacheDir());
        sandbox.create();
        try {
            File txt = sandbox.newFile(raw);
            Uri uri = Uri.fromFile(txt);
            Context local = new android.content.ContextWrapper(isolated) {
                @Override public File getFilesDir() { return sandbox.getRoot(); }
            };
            assertEquals(Arrays.asList(stem + ".aswf", stem + " (2).aswf"),
                    SpectrogramStorage.preview(local, Arrays.asList(uri, uri), Arrays.asList(raw, raw)));
            File first = SpectrogramStorage.newConversion(local, uri, raw, txt, txt);
            File second = SpectrogramStorage.newConversion(local, uri, raw, txt, txt);
            File dir = new File(sandbox.getRoot(), "spectrograms");
            assertEquals(new File(dir, stem + ".aswf"), first);
            assertEquals(new File(dir, stem + " (2).aswf"), second);
            assertFalse(SpectrogramStorage.nativeRecording(local, first.getName()));
            assertFalse(SpectrogramStorage.hasReceipt(local, second));
            assertEquals(invalidTree, SpectrogramStorage.workingDirectory(local));
        } finally { sandbox.delete(); }
    }

    @Test public void failedRollbackDoesNotQueueForeignConversionAfterRestart() throws Exception {
        SpectrogramStorage.interrupted(app);
        java.lang.reflect.Field initialized = SpectrogramStorage.class.getDeclaredField("initialized");
        initialized.setAccessible(true);
        org.junit.rules.TemporaryFolder sandbox = new org.junit.rules.TemporaryFolder(app.getCacheDir());
        sandbox.create();
        try {
            Context local = new android.content.ContextWrapper(isolated) {
                @Override public File getFilesDir() { return sandbox.getRoot(); }
                @Override public Context getApplicationContext() { return app.getApplicationContext(); }
            };
            File original = sandbox.newFile(prefix + "river-2026-11-28_17-48-04.txt");
            Uri uri = Uri.fromFile(original);
            SharedPreferences origins = local.getSharedPreferences("aswf-native", 0);
            SharedPreferences pending = local.getSharedPreferences("pending-aswf", 0);
            File stage = SpectrogramStorage.conversionStage(local);
            byte[] data = {3, 5, 7};
            java.nio.file.Files.write(stage.toPath(), data);
            File foreign = SpectrogramStorage.newConversion(local, uri, original.getName(), original, stage);
            String persisted = origins.getString(foreign.getName(), null);
            assertNotNull(persisted);
            byte[] other = {8, 5, 2};
            java.nio.file.Files.write(foreign.toPath(), other);
            for (boolean throwing : new boolean[]{false, true}) {
                Context fail = onCommit(local, "aswf-native", () -> {
                    if (throwing) throw new IllegalStateException("Reservation write failed");
                    return false;
                });
                java.io.IOException error = assertThrows(java.io.IOException.class, () ->
                        SpectrogramStorage.publishConversion(fail, stage, foreign));
                assertTrue(error.getCause() instanceof android.system.ErrnoException);
                assertEquals(android.system.OsConstants.EEXIST, ((android.system.ErrnoException) error.getCause()).errno);
                assertEquals(1, error.getSuppressed().length);
                // Emulate reloading the last durable state after a failed commit.
                assertTrue(origins.edit().putString(foreign.getName(), persisted).commit());
                assertArrayEquals(data, java.nio.file.Files.readAllBytes(stage.toPath()));
                assertArrayEquals(other, java.nio.file.Files.readAllBytes(foreign.toPath()));
            }
            File interrupted = SpectrogramStorage.newConversion(local, uri, original.getName(), original, stage);
            String marker = origins.getString(interrupted.getName(), null);
            assertNotNull(marker);
            android.system.Os.symlink(marker, interrupted.getPath());
            File contested = SpectrogramStorage.newConversion(local, uri, original.getName(), original, stage);
            android.system.Os.symlink("different-reservation", contested.getPath());
            File published = SpectrogramStorage.newConversion(local, uri, original.getName(), original, stage);
            assertNotEquals(foreign, published);
            android.system.Os.rename(stage.getPath(), published.getPath());
            // Process death after rename but before consolidating the reservation.
            synchronized (SpectrogramStorage.class) {
                try {
                    initialized.setBoolean(null, false);
                    assertTrue(SpectrogramStorage.interrupted(local).isEmpty());
                } finally { initialized.setBoolean(null, true); }
            }
            assertFalse(stage.exists());
            assertFalse(origins.contains(interrupted.getName()));
            android.system.ErrnoException missing = assertThrows(android.system.ErrnoException.class,
                    () -> android.system.Os.lstat(interrupted.getPath()));
            assertEquals(android.system.OsConstants.ENOENT, missing.errno);
            assertEquals("different-reservation", android.system.Os.readlink(contested.getPath()));
            assertFalse(pending.contains(foreign.getName()));
            assertEquals(-1L, pending.getLong(published.getName(), 0));
            assertArrayEquals(other, java.nio.file.Files.readAllBytes(foreign.toPath()));
            assertArrayEquals(data, java.nio.file.Files.readAllBytes(published.toPath()));
            // Once the first free name is reused, the dangling foreign link still
            // occupies the next one even though File.exists() reports false.
            File fresh = SpectrogramStorage.conversionStage(local);
            java.nio.file.Files.write(fresh.toPath(), data);
            File reused = SpectrogramStorage.newConversion(local, uri, original.getName(), original, fresh);
            assertEquals(interrupted, reused);
            SpectrogramStorage.publishConversion(local, fresh, reused);
            File another = SpectrogramStorage.conversionStage(local);
            java.nio.file.Files.write(another.toPath(), other);
            File unique = SpectrogramStorage.newConversion(local, uri, original.getName(), original, another);
            assertNotEquals(contested, unique);
            SpectrogramStorage.publishConversion(local, another, unique);
            assertArrayEquals(data, java.nio.file.Files.readAllBytes(reused.toPath()));
            assertArrayEquals(other, java.nio.file.Files.readAllBytes(unique.toPath()));
            assertEquals("different-reservation", android.system.Os.readlink(contested.getPath()));
            assertThrows(java.io.IOException.class, () -> SpectrogramStorage.newConversion(
                    local, uri, original.getName(), original, stage));
        } finally { sandbox.delete(); }
    }

    @Test public void unsearchablePrivateDirectoryCannotReserveAnUncheckedRecordingName() throws Exception {
        SpectrogramStorage.interrupted(app);
        org.junit.rules.TemporaryFolder sandbox = new org.junit.rules.TemporaryFolder(app.getCacheDir());
        sandbox.create();
        try {
            Context local = new android.content.ContextWrapper(isolated) {
                @Override public File getFilesDir() { return sandbox.getRoot(); }
                @Override public Context getApplicationContext() { return app.getApplicationContext(); }
            };
            File directory = sandbox.newFolder("spectrograms");
            long started = 1700000000000L;
            String name = SpectrogramName.recording(prefix, started);
            File existing = new File(directory, name);
            try (RandomAccessFile output = new RandomAccessFile(existing, "rw")) { output.writeInt(123456); }
            SharedPreferences origins = local.getSharedPreferences("aswf-native", 0);
            try {
                android.system.Os.chmod(directory.getPath(), 0600);
                java.io.IOException failed = assertThrows(java.io.IOException.class,
                        () -> SpectrogramStorage.newRecording(local, prefix, started));
                assertTrue(failed.getCause() instanceof android.system.ErrnoException);
                assertEquals(android.system.OsConstants.EACCES,
                        ((android.system.ErrnoException) failed.getCause()).errno);
                assertTrue(origins.getAll().isEmpty());
            } finally {
                android.system.Os.chmod(directory.getPath(), 0700);
            }
            File reserved = SpectrogramStorage.newRecording(local, prefix, started);
            assertNotEquals(existing, reserved);
            assertFalse(origins.contains(existing.getName()));
            assertTrue(origins.getBoolean(reserved.getName(), false));
            try (RandomAccessFile input = new RandomAccessFile(existing, "r")) {
                assertEquals(123456, input.readInt());
                assertEquals(-1, input.read());
            }
        } finally {
            sandbox.delete();
        }
    }

    @Test public void newRecordingSkipsDanglingLinkWhileRecoveryKeepsConflictName() throws Exception {
        SpectrogramStorage.interrupted(app);
        org.junit.rules.TemporaryFolder sandbox = new org.junit.rules.TemporaryFolder(app.getCacheDir());
        sandbox.create();
        try {
            Context local = new android.content.ContextWrapper(isolated) {
                @Override public File getFilesDir() { return sandbox.getRoot(); }
                @Override public Context getApplicationContext() { return app.getApplicationContext(); }
            };
            File directory = sandbox.newFolder("spectrograms");
            long started = 1700000000000L;
            File link = new File(directory, SpectrogramName.recording(prefix, started));
            File original = sandbox.newFile(prefix + "source.aswf");
            File recovery = new File(directory, SpectrogramName.recovery(original.getName(), original.lastModified()));
            assertNotEquals(link, recovery);
            SharedPreferences origins = local.getSharedPreferences("aswf-native", 0);
            android.system.Os.symlink("missing-original", link.getPath());
            android.system.Os.symlink("missing-recovery", recovery.getPath());
            File fresh = SpectrogramStorage.newRecording(local, prefix, started);
            assertNotEquals(link, fresh);
            assertFalse(origins.contains(link.getName()));
            assertTrue(origins.getBoolean(fresh.getName(), false));
            File stage = SpectrogramStorage.createRecoveryStage(local, original);
            assertEquals(recovery.getPath() + SpectrogramCatalog.STAGING, stage.getPath());
            assertTrue(origins.getBoolean(recovery.getName(), false));
            SpectrogramStorage.abandonRecovery(local, stage);
            assertFalse(stage.exists());
            assertFalse(origins.contains(recovery.getName()));
            assertEquals("missing-original", android.system.Os.readlink(link.getPath()));
            assertEquals("missing-recovery", android.system.Os.readlink(recovery.getPath()));
        } finally {
            sandbox.delete();
        }
    }

    @Test public void conversionCollisionPreservesForeignBytesAndDropsReservation() throws Exception {
        failConversionAtPublication(true);
    }

    @Test public void missingConversionStageReleasesTheReservedName() throws Exception {
        failConversionAtPublication(false);
    }

    private void failConversionAtPublication(boolean collision) throws Exception {
        SpectrogramStorage.interrupted(app);
        org.junit.rules.TemporaryFolder sandbox = new org.junit.rules.TemporaryFolder(app.getCacheDir());
        sandbox.create();
        androidx.test.runner.MonitoringInstrumentation runner =
                (androidx.test.runner.MonitoringInstrumentation) InstrumentationRegistry.getInstrumentation();
        try {
            String stem = prefix + "river-2026-11-28_17-48-04";
            File txt = sandbox.newFile("Spectrogram-" + stem + ".txt");
            byte[] original = ("FORMAT: 3\ncomment\n0\n0\n0\n0\nname\ndevice\n1\n5\n1\n0\n3\n0\n0\n0\n0\n0\n"
                    + "1000\n0\n30\n1\n1\t2\t0\t0\t5\n").getBytes(java.nio.charset.StandardCharsets.UTF_8);
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(txt)) { out.write(original); }
            File directory = sandbox.newFolder("spectrograms");
            File dest = new File(directory, stem + ".aswf");
            File witness = new File(sandbox.getRoot(), "witness.aswf");
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(witness.getPath(), 3)) {
                writer.write(new long[]{9, 3, 5}, 1500000);
                writer.complete();
            }
            byte[] foreign = java.nio.file.Files.readAllBytes(witness.toPath());
            SharedPreferences origins = isolated.getSharedPreferences("aswf-native", 0);
            java.util.concurrent.atomic.AtomicBoolean injected = new java.util.concurrent.atomic.AtomicBoolean();
            Context local = onCommit(isolated, "aswf-native", () -> {
                if (!origins.contains(dest.getName()) || injected.get()) return true;
                File[] stages = directory.listFiles((dir, name) -> name.endsWith(".aswf.converting"));
                if (stages == null || stages.length != 1) return false;
                if (collision) {
                    if (!witness.renameTo(dest)) return false;
                } else if (!stages[0].delete()) return false;
                injected.set(true);
                return true;
            });
            runner.interceptActivityUsing(new androidx.test.runner.intercepting.SingleActivityFactory<AtomSpectraSpectrogram>(
                    AtomSpectraSpectrogram.class) {
                @Override protected AtomSpectraSpectrogram create(android.content.Intent intent) {
                    return new AtomSpectraSpectrogram() {
                        @Override public File getFilesDir() { return sandbox.getRoot(); }
                        @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                            return stores.contains(name) ? local.getSharedPreferences(name, mode)
                                    : super.getSharedPreferences(name, mode);
                        }
                    };
                }
            });
            java.util.concurrent.atomic.AtomicInteger accepted = new java.util.concurrent.atomic.AtomicInteger();
            java.util.concurrent.atomic.AtomicInteger completed = new java.util.concurrent.atomic.AtomicInteger();
            CountDownLatch done = new CountDownLatch(1);
            try (androidx.test.core.app.ActivityScenario<AtomSpectraSpectrogram> screen =
                         androidx.test.core.app.ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> new SpectrogramLoader(a).open(Collections.singletonList(Uri.fromFile(txt)),
                        accepted::incrementAndGet, () -> { completed.incrementAndGet(); done.countDown(); }));
                assertTrue(done.await(15, TimeUnit.SECONDS));
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                assertTrue("Conversion never reached the reservation", injected.get());
                assertEquals(0, accepted.get());
                assertEquals(1, completed.get());
                assertArrayEquals(original, java.nio.file.Files.readAllBytes(txt.toPath()));
                if (collision) assertArrayEquals(foreign, java.nio.file.Files.readAllBytes(dest.toPath()));
                else assertFalse(dest.exists());
                assertEquals(collision ? 1 : 0, directory.list().length);
                assertFalse(isolated.getSharedPreferences("pending-aswf", 0).contains(dest.getName()));
                assertFalse("Failed conversion left an origin for " + dest, origins.contains(dest.getName()));
            }
        } finally {
            runner.useDefaultInterceptingActivityFactory();
            sandbox.delete();
        }
    }

    @Test public void closingDestinationFailureStillReleasesTheLockAndFinishesExactlyOnce() throws Exception {
        org.junit.rules.TemporaryFolder sandbox = new org.junit.rules.TemporaryFolder(app.getCacheDir());
        sandbox.create();
        try {
            File source = new File(sandbox.getRoot(), prefix + "original.aswf");
            File copy = sandbox.newFile("destination.aswf");
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(source.getPath(), 3)) {
                writer.write(new long[]{9, 3, 5}, 1500000);
                writer.complete();
            }
            byte[] image = java.nio.file.Files.readAllBytes(source.toPath());
            SpectrogramPublication publication = new SpectrogramPublication(isolated, source);
            java.lang.reflect.Field stream = SpectrogramPublication.class.getDeclaredField("stream");
            java.lang.reflect.Field lock = SpectrogramPublication.class.getDeclaredField("lock");
            stream.setAccessible(true);
            lock.setAccessible(true);
            java.util.concurrent.atomic.AtomicInteger closes = new java.util.concurrent.atomic.AtomicInteger();
            java.io.FileOutputStream destination = new java.io.FileOutputStream(copy) {
                @Override public void close() throws java.io.IOException {
                    super.close();
                    closes.incrementAndGet();
                    throw new java.io.IOException("Injected destination close failure");
                }
            };
            try {
                destination.write(image);
                java.nio.channels.FileLock held = destination.getChannel().lock(1L << 62, 1, false);
                stream.set(publication, destination);
                lock.set(publication, held);
                CountDownLatch finished = new CountDownLatch(1);
                java.util.concurrent.atomic.AtomicInteger callbacks = new java.util.concurrent.atomic.AtomicInteger();
                publication.finish(() -> { callbacks.incrementAndGet(); finished.countDown(); });
                assertTrue(finished.await(10, TimeUnit.SECONDS));
                assertEquals(1, callbacks.get());
                assertEquals(1, closes.get());
                assertFalse(held.isValid());
                assertNull(stream.get(publication));
                assertNull(lock.get(publication));
                assertArrayEquals(image, java.nio.file.Files.readAllBytes(source.toPath()));
                assertArrayEquals(image, java.nio.file.Files.readAllBytes(copy.toPath()));
                assertFalse(SpectrogramStorage.hasReceipt(isolated, source));
            } finally {
                if (destination.getChannel().isOpen()) destination.getChannel().close();
            }
        } finally { sandbox.delete(); }
    }

    @Test public void unregisteredLocalFilesStillReserveTheirNamesBeforeRecording() throws Exception {
        SpectrogramStorage.interrupted(app);
        org.junit.rules.TemporaryFolder sandbox = new org.junit.rules.TemporaryFolder(app.getCacheDir());
        sandbox.create();
        try {
            Context local = new android.content.ContextWrapper(isolated) {
                @Override public File getFilesDir() { return sandbox.getRoot(); }
            };
            File dir = sandbox.newFolder("spectrograms");
            long start = 1700000000000L;
            String name = SpectrogramName.recording(prefix, start);
            String base = name.substring(0, name.lastIndexOf('.'));
            File first = new File(dir, name);
            File second = new File(dir, base + " (2).aswf");
            java.nio.file.Files.write(first.toPath(), new byte[]{17});
            java.nio.file.Files.write(second.toPath(), new byte[]{23});
            File reserved = SpectrogramStorage.newRecording(local, prefix, start);
            assertEquals(new File(dir, base + " (3).aswf"), reserved);
            assertFalse(reserved.exists());
            assertEquals(Collections.singleton(reserved.getName()),
                    local.getSharedPreferences("aswf-native", 0).getAll().keySet());
            assertArrayEquals(new byte[]{17}, java.nio.file.Files.readAllBytes(first.toPath()));
            assertArrayEquals(new byte[]{23}, java.nio.file.Files.readAllBytes(second.toPath()));
        } finally { sandbox.delete(); }
    }

    @Test public void retryWithWrongRowCountCanOnlyBackUpNativeBytesAsDamaged() throws Exception {
        Uri tree = SpectrogramTestDocuments.grant(app);
        DocumentFile folder = DocumentFile.fromTreeUri(app, tree);
        assertNotNull(folder);
        assertTrue(PrefHelper.getASSharedPreferences(isolated).edit()
                .putString(CONF_DIRECTORY_SELECTED, tree.toString()).commit());
        SpectrogramStorage.interrupted(app); // Initialize shared storage with the application first.
        File source = SpectrogramStorage.newRecording(isolated, prefix, 1700000000000L);
        String name = source.getName();
        SharedPreferences pending = isolated.getSharedPreferences("pending-aswf", 0);
        SharedPreferences origins = isolated.getSharedPreferences("aswf-native", 0);
        DocumentFile backup = null;
        SpectrogramStorage.beginExport();
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(source.getPath(), 3)) {
                writer.write(new long[]{9, 3, 5}, 1500000);
                writer.complete();
            }
            byte[] original = java.nio.file.Files.readAllBytes(source.toPath());
            assertTrue(pending.edit().putLong(name, 2).commit());
            assertTrue(origins.edit().putBoolean(name, false).commit());
            retry();
            assertEquals(2, pending.getLong(name, -1));
            assertNull(folder.findFile(name));
            assertNull(folder.findFile(name + ".damaged"));
            assertFalse(SpectrogramStorage.hasReceipt(isolated, source));
            assertTrue(origins.edit().putBoolean(name, true).commit());
            retry();
            backup = folder.findFile(name + ".damaged");
            assertNotNull(backup);
            assertNull(folder.findFile(name));
            assertFalse(pending.contains(name));
            assertFalse(SpectrogramStorage.hasReceipt(isolated, source));
            assertArrayEquals(original, java.nio.file.Files.readAllBytes(source.toPath()));
            try (java.io.DataInputStream input = new java.io.DataInputStream(
                    app.getContentResolver().openInputStream(backup.getUri()))) {
                byte[] bytes = new byte[original.length];
                input.readFully(bytes);
                assertArrayEquals(original, bytes);
                assertEquals(-1, input.read());
            }
        } finally {
            SpectrogramStorage.endExport();
            if (backup != null && backup.exists()) assertTrue(backup.delete());
            if (source.exists()) assertTrue(source.delete());
        }
    }

    @Test public void oversizedRecoveryReleasesTheStageAndCanRetryWithoutDamagingTheSource() throws Exception {
        SpectrogramStorage.interrupted(app);
        org.junit.rules.TemporaryFolder sandbox = new org.junit.rules.TemporaryFolder(app.getCacheDir());
        sandbox.create();
        try {
            Context local = new android.content.ContextWrapper(isolated) {
                @Override public File getFilesDir() { return sandbox.getRoot(); }
            };
            File original = new File(sandbox.getRoot(), prefix + "interrupted.aswf");
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(original.getPath(), 3)) {
                writer.write(new long[]{9, 3, 5}, 1500000);
            }
            byte[] data = java.nio.file.Files.readAllBytes(original.toPath());
            SharedPreferences origins = local.getSharedPreferences("aswf-native", 0);
            // Extend only the logical length on the emulator's private filesystem.
            long size = new android.os.StatFs(sandbox.getRoot().getPath()).getTotalBytes() + 1;
            try (RandomAccessFile file = new RandomAccessFile(original, "rw")) {
                android.system.Os.ftruncate(file.getFD(), size);
                assertEquals(size, file.length());
                assertTrue(android.system.Os.fstat(file.getFD()).st_blocks * 512L < 1024 * 1024);
            }
            java.io.IOException refused = assertThrows(java.io.IOException.class,
                    () -> SpectrogramRecovery.recoverCopy(local, original));
            assertEquals(app.getString(R.string.spg_disk), refused.getMessage());
            assertTrue(origins.getAll().isEmpty());
            assertArrayEquals(new String[0], new File(sandbox.getRoot(), "spectrograms").list());
            try (RandomAccessFile file = new RandomAccessFile(original, "rw")) {
                assertEquals(size, file.length());
                file.setLength(data.length);
            }
            assertArrayEquals(data, java.nio.file.Files.readAllBytes(original.toPath()));
            File stage = SpectrogramRecovery.recoverCopy(local, original);
            try (aswf8.AswfReader reader = aswf8.AswfReader.open(stage.getPath())) {
                assertTrue(reader.isComplete());
                assertEquals(1, reader.rowCount());
                assertArrayEquals(new long[]{9, 3, 5}, reader.readRow(0).counts);
                assertEquals(1500000, reader.readRow(0).durationUs);
            } finally { SpectrogramStorage.abandonRecovery(local, stage); }
            assertTrue(origins.getAll().isEmpty());
            assertArrayEquals(data, java.nio.file.Files.readAllBytes(original.toPath()));
        } finally { sandbox.delete(); }
    }

    @Test public void failedStageCreationReleasesOnlyUnusedNamesAndNeverDeletesAnOccupiedStage() throws Exception {
        SpectrogramStorage.interrupted(app);
        org.junit.rules.TemporaryFolder sandbox = new org.junit.rules.TemporaryFolder(app.getCacheDir());
        sandbox.create();
        try {
            Context local = new android.content.ContextWrapper(isolated) {
                @Override public File getFilesDir() { return sandbox.getRoot(); }
            };
            File original = sandbox.newFile(prefix + "source.aswf");
            File dir = new File(sandbox.getRoot(), "spectrograms");
            SharedPreferences origins = local.getSharedPreferences("aswf-native", 0);
            assertTrue(origins.getAll().isEmpty());
            Context unavailable = onCommit(local, "aswf-native", () -> {
                assertTrue(dir.delete()); // Between name reservation and exclusive create.
                return true;
            });
            assertThrows(java.io.IOException.class, () -> SpectrogramRecovery.recoverCopy(unavailable, original));
            assertTrue(origins.getAll().isEmpty());
            assertTrue(dir.mkdirs());
            String name = SpectrogramName.recovery(original.getName(), original.lastModified());
            File occupied = new File(dir, name + ".recovering");
            byte[] bytes = {1, 3, 5, 7};
            java.nio.file.Files.write(occupied.toPath(), bytes);
            assertThrows(java.io.IOException.class, () -> SpectrogramRecovery.recoverCopy(local, original));
            assertArrayEquals(bytes, java.nio.file.Files.readAllBytes(occupied.toPath()));
            assertTrue(original.isFile());
        } finally { sandbox.delete(); }
    }

    @Test public void failedSeriesUpdateRestoresExistingOrderAndDoesNotAdvertiseANewSeries() throws Exception {
        File dir = new File(app.getFilesDir(), "spectrograms");
        String id = prefix + "initial", other = prefix + "other";
        File first = new File(dir, prefix + "first.aswf"), next = new File(dir, prefix + "next.aswf");
        SpectrogramCatalog.register(isolated, first, id);
        SharedPreferences prefs = isolated.getSharedPreferences("aswf-series", 0);
        java.util.Map<String, ?> before = prefs.getAll();
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        Context failure = onCommit(isolated, "aswf-series", () -> calls.incrementAndGet() == 2);
        assertEquals("ASWF catalog", assertThrows(java.io.IOException.class,
                () -> SpectrogramCatalog.register(failure, next, id)).getMessage());
        assertEquals(2, calls.get());
        assertEquals(before, prefs.getAll());
        assertEquals(Collections.singletonList(first), SpectrogramCatalog.lastSeries(isolated, first));
        assertEquals("ASWF catalog rollback failed", assertThrows(java.io.IOException.class,
                () -> SpectrogramCatalog.register(failure, next, other)).getMessage());
        assertEquals(4, calls.get());
        assertEquals(before, prefs.getAll());
        assertNull(SpectrogramCatalog.id(isolated, next));
        SpectrogramCatalog.register(isolated, next, id);
        assertEquals(Arrays.asList(first, next), SpectrogramCatalog.lastSeries(isolated, next));
    }

    @Test public void failedCommitAndRollbackPreserveStagedBytesForStartupReconciliation() throws Exception {
        File dir = new File(app.getFilesDir(), "spectrograms");
        assertTrue(dir.isDirectory() || dir.mkdirs());
        File file = new File(dir, prefix + "unlisted.aswf");
        File staged = new File(dir, prefix + "copy.aswf.recovering");
        File copy = SpectrogramCatalog.recoveryTarget(isolated, staged);
        try {
            SpectrogramCatalog.initialize(app);
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 2)) {
                writer.write(new long[]{2, 5}, 20000);
                writer.complete();
            }
            java.nio.file.Files.copy(file.toPath(), staged.toPath());
            SharedPreferences prefs = isolated.getSharedPreferences("aswf-series", 0);
            java.util.Map<String, ?> before = prefs.getAll();
            java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
            Context failure = onCommit(isolated, "aswf-series", () -> { calls.incrementAndGet(); return false; });
            assertThrows(java.io.IOException.class, () -> SpectrogramCatalog.replace(failure, file, staged));
            assertEquals(2, calls.get());
            assertEquals(before, prefs.getAll());
            assertTrue(SpectrogramCatalog.retained(staged));
            SpectrogramStorage.abandonRecovery(isolated, staged);
            assertFalse(copy.exists());
            assertArrayEquals(java.nio.file.Files.readAllBytes(file.toPath()), java.nio.file.Files.readAllBytes(staged.toPath()));
        } finally {
            for (File f : new File[]{staged, copy, file}) if (f.exists()) assertTrue(f.delete());
        }
    }

    @Test public void invalidCatalogPathsAndAmbiguousTailLeaveUnrelatedFilesUntouched() throws Exception {
        SpectrogramCatalog.initialize(app);
        File dir = new File(app.getFilesDir(), "spectrograms");
        assertTrue(dir.isDirectory() || dir.mkdirs());
        File file = new File(dir, prefix + "history.aswf");
        File outside = new File(app.getCacheDir(), prefix + "copy.aswf.recovering");
        File stage = new File(dir, prefix + "copy.aswf.recovering");
        SharedPreferences catalog = isolated.getSharedPreferences("aswf-series", 0);
        try {
            for (File f : new File[]{file, outside, stage})
                java.nio.file.Files.write(f.toPath(), new byte[]{1, 2, 3});
            for (File f : new File[]{outside, file}) {
                assertThrows(java.io.IOException.class, () -> SpectrogramCatalog.recoveryTarget(isolated, f));
                SpectrogramStorage.abandonRecovery(isolated, f);
                assertArrayEquals(new byte[]{1, 2, 3}, java.nio.file.Files.readAllBytes(f.toPath()));
            }
            for (File invalid : new File[]{new File(app.getCacheDir(), file.getName()), stage,
                    new File(dir, prefix + "history.aswf.damaged"), new File(dir, prefix + "history.ASWF"),
                    new File(dir, prefix + "one.aswf\ntwo.aswf")}) {
                assertThrows(java.io.IOException.class, () ->
                        SpectrogramCatalog.save(isolated, "series", Arrays.asList(file, invalid)));
                assertTrue(catalog.getAll().isEmpty());
            }
            assertTrue(catalog.edit().putString("a", file.getName()).putString("b", file.getName()).commit());
            java.util.Map<String, ?> before = catalog.getAll();
            assertThrows(java.io.IOException.class, () ->
                    SpectrogramCatalog.replaceTail(isolated, "a", Collections.emptyList(), stage));
            for (String id : new String[]{"a", "b"}) {
                assertEquals("ASWF history changed", assertThrows(java.io.IOException.class, () ->
                        SpectrogramCatalog.replaceTail(isolated, id, Collections.singletonList(file), stage)).getMessage());
            }
            assertEquals(before, catalog.getAll());
            assertThrows(java.io.IOException.class, () -> SpectrogramCatalog.replace(isolated, file, stage));
            assertTrue(catalog.edit().remove("b").putString("a", file.getName() + "\n" + file.getName()).commit());
            assertThrows(java.io.IOException.class, () ->
                    SpectrogramCatalog.replaceTail(isolated, "a", Arrays.asList(file, file), stage));
            assertEquals(Arrays.asList(file, file), SpectrogramCatalog.files(isolated, "a"));
            assertArrayEquals(new byte[]{1, 2, 3}, java.nio.file.Files.readAllBytes(stage.toPath()));
            assertFalse(SpectrogramCatalog.recoveryTarget(isolated, stage).exists());
        } finally {
            for (File f : new File[]{stage, outside, file, SpectrogramCatalog.recoveryTarget(isolated, stage)})
                if (f.exists()) assertTrue(f.delete());
        }
    }

    @Test public void renameFailureAfterCatalogCommitKeepsBothFilesForStartup() throws Exception {
        File dir = new File(app.getFilesDir(), "spectrograms");
        assertTrue(dir.isDirectory() || dir.mkdirs());
        String id = prefix + "history";
        File file = new File(dir, prefix + "tail.aswf");
        File staged = new File(dir, prefix + "copy.aswf.recovering");
        File copy = SpectrogramCatalog.recoveryTarget(isolated, staged);
        try {
            SpectrogramCatalog.initialize(app);
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 2)) {
                writer.write(new long[]{2, 7}, 10000);
                writer.complete();
            }
            SpectrogramCatalog.register(isolated, file, id);
            java.nio.file.Files.copy(file.toPath(), staged.toPath());
            byte[] expected = java.nio.file.Files.readAllBytes(file.toPath());
            // Occupy the destination after the catalog update, just before renameTo().
            Context occupied = onCommit(isolated, "aswf-series", () -> {
                assertTrue(copy.mkdir());
                return true;
            });
            assertEquals("Cannot publish recovered ASWF", assertThrows(java.io.IOException.class,
                    () -> SpectrogramCatalog.replaceTail(occupied, id, Collections.singletonList(file), staged))
                    .getMessage());
            SpectrogramStorage.abandonRecovery(isolated, staged);
            assertTrue(copy.isDirectory());
            assertTrue(SpectrogramCatalog.retained(staged));
            assertTrue(SpectrogramCatalog.alreadyRecovered(isolated, file));
            assertTrue(SpectrogramCatalog.lastSeries(isolated, file).isEmpty());
            assertEquals(Collections.singletonList(copy), SpectrogramCatalog.files(isolated, id));
            assertArrayEquals(expected, java.nio.file.Files.readAllBytes(file.toPath()));
            assertArrayEquals(expected, java.nio.file.Files.readAllBytes(staged.toPath()));
        } finally {
            for (File f : new File[]{staged, copy, file}) if (f.exists()) assertTrue(f.delete());
        }
    }

    @Test public void restoreRenameFailureAfterVerifiedCopyKeepsPublishedOriginalAndReceipt() throws Exception {
        SpectrogramStorage.interrupted(app);
        Uri tree = SpectrogramTestDocuments.grant(app);
        DocumentFile folder = DocumentFile.fromTreeUri(app, tree);
        assertNotNull(folder);
        File dir = new File(app.getFilesDir(), "spectrograms");
        assertTrue(dir.isDirectory() || dir.mkdirs());
        String title = "Run" + System.nanoTime() + "RestoreRename";
        File file = SpectrogramStorage.newRecording(isolated, title, 1700000000000L);
        File obstacle = new File(file, "occupied");
        DocumentFile published = null;
        try {
            assertTrue(file.mkdir());
            java.nio.file.Files.write(obstacle.toPath(), new byte[]{7, 9, 11});
            published = folder.createFile("application/octet-stream", title + "-original.aswf");
            assertNotNull(published);
            byte[] original = {42, 17, 91, -1, 0, 23};
            try (java.io.OutputStream out = app.getContentResolver().openOutputStream(published.getUri(), "w")) {
                assertNotNull(out);
                out.write(original);
            }
            String proof = new JSONObject().put("uri", published.getUri().toString())
                    .put("size", (long) original.length)
                    .put("sha256", android.util.Base64.encodeToString(
                            java.security.MessageDigest.getInstance("SHA-256").digest(original),
                            android.util.Base64.NO_WRAP)).toString();
            SharedPreferences receipts = isolated.getSharedPreferences("published-aswf", 0);
            assertTrue(receipts.edit().putString(file.getName(), proof).commit());
            SpectrogramCatalog.save(isolated, prefix + "restore", Collections.singletonList(file));
            assertEquals("Cannot restore " + file.getName(), assertThrows(java.io.IOException.class,
                    () -> SpectrogramStorage.materialize(isolated, file, new CancellationToken())).getMessage());
            assertTrue(file.isDirectory());
            assertFalse(file.isFile());
            assertArrayEquals(new byte[]{7, 9, 11}, java.nio.file.Files.readAllBytes(obstacle.toPath()));
            assertArrayEquals(original, documentBytes(app, published.getUri()));
            assertEquals(proof, receipts.getString(file.getName(), null));
            assertTrue(SpectrogramStorage.hasReceipt(isolated, file));
            assertTrue(SpectrogramCatalog.retained(file));
            assertTrue(obstacle.delete());
            assertTrue(file.delete());
            SpectrogramStorage.materialize(isolated, file, new CancellationToken());
            assertArrayEquals(original, java.nio.file.Files.readAllBytes(file.toPath()));
            assertArrayEquals(original, documentBytes(app, published.getUri()));
        } finally {
            if (obstacle.exists()) assertTrue(obstacle.delete());
            if (file.exists()) assertTrue(file.delete());
            if (published != null && published.exists()) assertTrue(published.delete());
        }
    }

    @Test public void resumeListOrdersSeriesByTailTimeAndRejectsBrokenOrForeignHistory() throws Exception {
        SpectrogramCatalog.initialize(app);
        File dir = new File(app.getFilesDir(), "spectrograms");
        assertTrue(dir.isDirectory() || dir.mkdirs());
        String identity = UUID.randomUUID().toString();
        File older = new File(dir, "Spectrogram-" + prefix + "2026-12-10_10-20-30.aswf");
        File newer = new File(dir, "Spectrogram-" + prefix + "2026-12-11_10-20-30.aswf");
        File first = new File(dir, "Spectrogram-" + prefix + "2026-12-09_10-20-30.aswf");
        try {
            JSONObject meta = new JSONObject().put("source", "native").put("kind", "segment")
                    .put("base_us", "0").put("calibration", new JSONArray().put(0).put(1))
                    .put("original", new JSONObject().put("device_id", identity));
            for (File f : Arrays.asList(first, newer, older)) {
                try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(
                        f.getPath(), meta, 3, new long[]{0, 0, 0})) {
                    writer.write(new long[]{1, 2, 3}, 1000000);
                    writer.complete();
                }
            }
            assertTrue(older.setLastModified(newer.lastModified() + 60000));
            SpectrogramCatalog.save(isolated, "one", Collections.singletonList(older));
            SpectrogramCatalog.save(isolated, "two", Arrays.asList(first, newer));
            assertTrue(isolated.getSharedPreferences("aswf-series", 0).edit()
                    .putString("invalid", "../outside.aswf\nwrong.txt").commit());
            assertTrue(SpectrogramCatalog.resumable(isolated, null).isEmpty());
            assertTrue(SpectrogramCatalog.resumable(isolated, identity + "-other").isEmpty());
            assertEquals(Arrays.asList(newer, older), SpectrogramCatalog.resumable(isolated, identity));
            assertTrue(SpectrogramCatalog.lastSeries(isolated, first).isEmpty());
            assertFalse(SpectrogramStorage.canResume(isolated, Collections.emptyList(), identity));
            assertFalse(SpectrogramStorage.canResume(isolated, Arrays.asList(first, newer), null));
            SharedPreferences pending = isolated.getSharedPreferences("pending-aswf", 0);
            assertTrue(pending.edit().putLong(first.getName(), -2).commit());
            assertEquals(Collections.singletonList(older), SpectrogramCatalog.resumable(isolated, identity));
            assertTrue(pending.edit().remove(first.getName()).commit());
            SharedPreferences catalog = isolated.getSharedPreferences("aswf-series", 0);
            String key = "pending-recovery/" + newer.getName();
            assertTrue(catalog.edit().putString(key, "occupied").commit());
            assertEquals(Collections.singletonList(older), SpectrogramCatalog.resumable(isolated, identity));
            assertTrue(catalog.edit().remove(key).commit());
            SharedPreferences origins = isolated.getSharedPreferences("aswf-native", 0);
            assertTrue(origins.edit().putBoolean(newer.getName(), false).commit());
            assertEquals(Collections.singletonList(older), SpectrogramCatalog.resumable(isolated, identity));
            assertTrue(origins.edit().putBoolean(newer.getName(), true).commit());
            assertEquals(Arrays.asList(newer, older), SpectrogramCatalog.resumable(isolated, identity));
            assertTrue(first.delete());
            assertEquals(Collections.singletonList(older), SpectrogramCatalog.resumable(isolated, identity));
        } finally {
            for (File f : new File[]{first, older, newer}) if (f.exists()) assertTrue(f.delete());
        }
    }

    @Test public void failedRecoveryCatalogCommitKeepsTheOriginalSeriesAndItsResumeChoice() throws Exception {
        File dir = new File(app.getFilesDir(), "spectrograms");
        assertTrue(dir.isDirectory() || dir.mkdirs());
        String id = prefix + "history";
        File file = new File(dir, prefix + "tail.aswf");
        File staged = new File(dir, prefix + "copy.aswf.recovering");
        File copy = SpectrogramCatalog.recoveryTarget(isolated, staged);
        try {
            SpectrogramCatalog.initialize(app);
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 2)) {
                writer.write(new long[]{1, 7}, 10000);
                writer.complete();
            }
            SpectrogramCatalog.register(isolated, file, id);
            java.nio.file.Files.copy(file.toPath(), staged.toPath());
            SharedPreferences prefs = isolated.getSharedPreferences("aswf-series", 0);
            java.util.Map<String, ?> before = prefs.getAll();
            java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
            Context failOnce = onCommit(isolated, "aswf-series", () -> calls.incrementAndGet() != 1);
            assertThrows(java.io.IOException.class, () -> SpectrogramCatalog.replaceTail(failOnce, id,
                    Collections.singletonList(file), staged));
            assertEquals(before, prefs.getAll());
            assertEquals(2, calls.get());
            assertFalse(SpectrogramCatalog.alreadyRecovered(isolated, file));
            assertEquals(Collections.singletonList(file), SpectrogramCatalog.lastSeries(isolated, file));
            assertFalse(copy.exists());
            assertTrue(staged.isFile());
            assertFalse(SpectrogramCatalog.retained(staged));
            assertEquals(copy, SpectrogramCatalog.replaceTail(isolated, id, Collections.singletonList(file), staged));
            assertArrayEquals(java.nio.file.Files.readAllBytes(file.toPath()), java.nio.file.Files.readAllBytes(copy.toPath()));
        } finally {
            for (File f : new File[]{staged, copy, file}) if (f.exists()) assertTrue(f.delete());
        }
    }

    @Test public void failedPreferenceWritesKeepTheSourceAndAllowVerifiedRetry() throws Exception {
        Uri tree = SpectrogramTestDocuments.grant(app);
        DocumentFile folder = DocumentFile.fromTreeUri(app, tree);
        assertNotNull(folder);
        assertTrue(PrefHelper.getASSharedPreferences(isolated).edit()
                .putString(CONF_DIRECTORY_SELECTED, tree.toString()).commit());
        SharedPreferences pending = isolated.getSharedPreferences("pending-aswf", 0);
        SharedPreferences destinations = isolated.getSharedPreferences("live-aswf-documents", 0);
        String title = "Run" + System.nanoTime() + "Commit";
        long start = 1700000000000L;
        SpectrogramStorage.interrupted(app);
        Context noOrigin = onCommit(isolated, "aswf-native", () -> false);
        assertThrows(java.io.IOException.class, () -> SpectrogramStorage.newRecording(noOrigin, title, start));
        assertFalse(isolated.getSharedPreferences("aswf-native", 0).contains(SpectrogramName.recording(title, start)));
        for (String store : new String[]{"live-aswf-documents", "pending-aswf", "published-aswf", "changed"}) {
            File source = SpectrogramStorage.newRecording(app, title + store, start);
            String name = source.getName();
            boolean changed = "changed".equals(store);
            java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
            try {
                try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(source.getPath(), 3)) {
                    writer.write(new long[]{9, 3, 5}, 1500000);
                    writer.complete();
                }
                byte[] original = java.nio.file.Files.readAllBytes(source.toPath());
                assertTrue(pending.edit().putLong(name, 1).commit());
                retry(onCommit(isolated, changed ? "live-aswf-documents" : store, () -> {
                    calls.incrementAndGet();
                    if (changed) {
                        Uri bound = Uri.parse(destinations.getString(name, null));
                        try (java.io.OutputStream out = app.getContentResolver().openOutputStream(bound)) {
                            out.write(42);
                        }
                    }
                    return changed;
                }));
                assertEquals(store, 1, calls.get());
                assertTrue(store, pending.contains(name));
                assertFalse(SpectrogramStorage.hasReceipt(isolated, source));
                assertArrayEquals(original, java.nio.file.Files.readAllBytes(source.toPath()));
                if ("live-aswf-documents".equals(store)) assertFalse(destinations.contains(name));
                if ("pending-aswf".equals(store)) assertEquals(-1, pending.getLong(name, 0));
                retry();
                assertFalse(pending.contains(name));
                assertTrue(SpectrogramStorage.hasReceipt(isolated, source));
                JSONObject proof = new JSONObject(isolated.getSharedPreferences("published-aswf", 0).getString(name, ""));
                try (java.io.DataInputStream in = new java.io.DataInputStream(
                        app.getContentResolver().openInputStream(Uri.parse(proof.getString("uri"))))) {
                    byte[] copy = new byte[original.length];
                    in.readFully(copy);
                    assertArrayEquals(original, copy);
                    assertEquals(-1, in.read());
                }
                if (changed) {
                    try (InputStream input = app.getContentResolver().openInputStream(folder.findFile(name).getUri())) {
                        assertEquals(42, input.read());
                        assertEquals(-1, input.read());
                    }
                }
            } finally {
                pending.edit().remove(name).commit();
                app.getSharedPreferences("aswf-native", 0).edit().remove(name).commit();
                if (source.exists()) assertTrue(source.delete());
                for (DocumentFile f : folder.listFiles())
                    if (f.getName().startsWith(title) || f.getName().startsWith("Retry-" + title)) assertTrue(f.delete());
            }
        }
    }

    @Test public void livePublicationLeavesLockedEmptyDocumentWithItsOwner() throws Exception {
        verifyLockedDestination("LockedEmpty");
    }

    @Test public void refusedReadWriteDoesNotDeleteLockedSequentialDestination() throws Exception {
        verifyLockedDestination("LockedEmptySequential");
        verifyLockedDestination("LockedEmptySnapshot");
    }

    private void verifyLockedDestination(String suffix) throws Exception {
        Uri tree = SpectrogramTestDocuments.grant(app);
        DocumentFile folder = DocumentFile.fromTreeUri(app, tree);
        assertNotNull(folder);
        SharedPreferences settings = PrefHelper.getASSharedPreferences(isolated);
        String title = "Run" + System.nanoTime() + suffix;
        File source = SpectrogramStorage.newRecording(app, title, 1700000000000L);
        String name = source.getName();
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(source.getPath(), 3)) {
            assertTrue(settings.edit().putString(CONF_DIRECTORY_SELECTED, tree.toString()).commit());
            SpectrogramPublication publication = new SpectrogramPublication(isolated, source);
            writer.write(new long[]{9, 3, 5}, 1500000);
            writer.complete();
            publication.update(writer);
            CountDownLatch finished = new CountDownLatch(1);
            publication.finish(finished::countDown);
            long deadline = SystemClock.elapsedRealtime() + 8000;
            DocumentFile target;
            while ((target = folder.findFile(name)) == null && SystemClock.elapsedRealtime() < deadline)
                SystemClock.sleep(10);
            assertNotNull(target);
            try (android.os.ParcelFileDescriptor.AutoCloseOutputStream owner =
                         new android.os.ParcelFileDescriptor.AutoCloseOutputStream(
                                 app.getContentResolver().openFileDescriptor(target.getUri(), "wa"));
                 java.nio.channels.FileLock held = owner.getChannel().tryLock(1L << 62, 1, false)) {
                assertNotNull(held);
                assertNotNull(folder.createFile("text/plain", name.replace(".aswf", ".txt")));
                assertTrue(finished.await(10, TimeUnit.SECONDS));
                assertFalse(isolated.getSharedPreferences("live-aswf-documents", 0).contains(name));
                assertTrue("Another writer owns the empty destination", target.exists());
                owner.write(42);
            }
            try (InputStream input = app.getContentResolver().openInputStream(target.getUri())) {
                assertEquals(42, input.read());
                assertEquals(-1, input.read());
            }
        } finally {
            settings.edit().remove(CONF_DIRECTORY_SELECTED).commit();
            app.getSharedPreferences("aswf-native", 0).edit().remove(name).commit();
            if (source.exists()) assertTrue(source.delete());
            for (DocumentFile f : folder.listFiles()) if (f.getName().startsWith(title)) assertTrue(f.delete());
        }
    }

    @Test public void livePublicationRejectsBusyTargetsAndClosesAfterCaptureFailure() throws Exception {
        Uri tree = SpectrogramTestDocuments.grant(app);
        DocumentFile folder = DocumentFile.fromTreeUri(app, tree);
        assertNotNull(folder);
        SharedPreferences settings = PrefHelper.getASSharedPreferences(isolated);
        for (String scenario : new String[]{"Occupied", "StreamOnly", "StreamCleanup", "ClosedWriter", "InvalidFolder"}) {
            String title = "Run" + System.nanoTime() + scenario;
            File source = SpectrogramStorage.newRecording(app, title, 1700000000000L);
            String name = source.getName();
            if ("InvalidFolder".equals(scenario)) assertTrue(settings.edit().putBoolean(CONF_DIRECTORY_SELECTED, true).commit());
            else assertTrue(settings.edit().putString(CONF_DIRECTORY_SELECTED, tree.toString()).commit());
            try {
                SpectrogramPublication publication = new SpectrogramPublication(isolated, source);
                aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(source.getPath(), 3);
                try {
                    writer.write(new long[]{9, 3, 5}, 1500000);
                    writer.complete();
                    if ("ClosedWriter".equals(scenario)) writer.close();
                    publication.update(writer);
                    CountDownLatch finished = new CountDownLatch(1);
                    java.util.concurrent.atomic.AtomicInteger callbacks = new java.util.concurrent.atomic.AtomicInteger();
                    publication.finish(() -> { callbacks.incrementAndGet(); finished.countDown(); });
                    assertTrue(scenario, finished.await(10, TimeUnit.SECONDS));
                    assertEquals(1, callbacks.get());
                } finally { writer.close(); }
                try (aswf8.AswfReader reader = aswf8.AswfReader.open(source.getPath())) {
                    assertEquals(1, reader.rowCount());
                    assertArrayEquals(new long[]{9, 3, 5}, reader.readRow(0).counts);
                }
                assertFalse(isolated.getSharedPreferences("live-aswf-documents", 0).contains(name));
                DocumentFile target = folder.findFile(name);
                if ("Occupied".equals(scenario) || "StreamCleanup".equals(scenario)) {
                    assertNotNull(scenario, target);
                    try (InputStream input = app.getContentResolver().openInputStream(target.getUri())) {
                        assertEquals(42, input.read());
                        assertEquals(-1, input.read());
                    }
                } else assertNull(scenario, target);
            } finally {
                settings.edit().remove(CONF_DIRECTORY_SELECTED).commit();
                app.getSharedPreferences("aswf-native", 0).edit().remove(name).commit();
                if (source.exists()) assertTrue(source.delete());
                for (DocumentFile f : folder.listFiles()) if (f.getName().startsWith(title)) assertTrue(f.delete());
            }
        }
    }

    @Test public void sequentialProviderPreservesOccupiedFilesAndAcceptsEmptyOnes() throws Exception {
        Uri tree = SpectrogramTestDocuments.grant(app);
        DocumentFile folder = DocumentFile.fromTreeUri(app, tree);
        assertNotNull(folder);
        assertTrue(PrefHelper.getASSharedPreferences(isolated).edit()
                .putString(CONF_DIRECTORY_SELECTED, tree.toString()).commit());
        SharedPreferences pending = isolated.getSharedPreferences("pending-aswf", 0);
        for (String scenario : new String[]{"StreamOnly", "StreamOccupied", "StreamRace",
                "StreamPipe", "StreamPipeRace", "StreamPipeUnknown", "StreamDenied"}) {
            String title = "Run" + System.nanoTime() + scenario;
            File source = SpectrogramStorage.newRecording(app, title, 1700000000000L);
            String name = source.getName();
            try {
                try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(source.getPath(), 3)) {
                    writer.write(new long[]{9, 3, 5}, 1500000);
                    writer.complete();
                }
                boolean success = scenario.equals("StreamOnly") || scenario.equals("StreamPipe");
                byte[] original = java.nio.file.Files.readAllBytes(source.toPath());
                assertTrue(pending.edit().putLong(name, 1).commit());
                retry();
                DocumentFile target = folder.findFile(name);
                assertNotNull(target);
                try (java.io.DataInputStream in = new java.io.DataInputStream(
                        app.getContentResolver().openInputStream(target.getUri()))) {
                    byte[] expected = success ? original :
                            scenario.equals("StreamDenied") || scenario.equals("StreamPipeUnknown")
                                    ? new byte[0] : new byte[]{42};
                    byte[] actual = new byte[expected.length];
                    in.readFully(actual);
                    assertArrayEquals(scenario, expected, actual);
                    assertEquals(scenario, -1, in.read());
                }
                assertArrayEquals(original, java.nio.file.Files.readAllBytes(source.toPath()));
                assertEquals(scenario, success, SpectrogramStorage.hasReceipt(isolated, source));
                assertEquals(scenario, !success, pending.contains(name));
            } finally {
                pending.edit().remove(name).commit();
                app.getSharedPreferences("aswf-native", 0).edit().remove(name).commit();
                if (source.exists()) assertTrue(source.delete());
                for (DocumentFile f : folder.listFiles()) if (f.getName().startsWith(title)) assertTrue(f.delete());
            }
        }
    }

    @Test public void unexpectedQueueValueDoesNotBlockInspectionOrRetryOfOtherRecordings() throws Exception {
        File source = SpectrogramStorage.newRecording(app);
        SharedPreferences pending = isolated.getSharedPreferences("pending-aswf", 0);
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(source.getPath(), 3)) {
                writer.write(new long[]{9, 3, 5}, 1500000);
            }
            assertTrue(pending.edit().putBoolean("unknown.aswf", true).putLong(source.getName(), -2).commit());
            assertEquals(Collections.singletonList(source), SpectrogramStorage.interrupted(isolated));
            assertFalse(SpectrogramStorage.hasPending(isolated));
            retry();
            assertTrue(source.isFile());
            assertTrue(pending.getBoolean("unknown.aswf", false));
            assertEquals(-2, pending.getLong(source.getName(), 0));
        } finally {
            app.getSharedPreferences("aswf-native", 0).edit().remove(source.getName()).commit();
            if (source.exists()) assertTrue(source.delete());
        }
    }

    @Test public void retryCreatesNewVerifiedCopyAfterDestinationWasReplaced() throws Exception {
        String identity = UUID.randomUUID().toString();
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(isolated);
        File replaced = File.createTempFile("replaced-", ".aswf", app.getCacheDir());
        File source = SpectrogramStorage.newRecording(app);
        DocumentFile copy = null;
        SpectrogramStorage.beginExport();
        try {
            JSONObject meta = new JSONObject().put("source", "native").put("kind", "segment")
                    .put("base_us", "0").put("calibration", new JSONArray().put(0).put(1))
                    .put("original", new JSONObject().put("device_id", identity));
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(
                    source.getPath(), meta, 3, new long[]{0, 0, 0})) {
                writer.write(new long[]{1, 2, 3}, 1000000);
                writer.complete();
            }
            SpectrogramCatalog.register(isolated, source, identity);
            try (RandomAccessFile f = new RandomAccessFile(replaced, "rw")) { f.writeByte(42); }
            SpectrogramStorage.bind(isolated, source, Uri.fromFile(replaced));
            SpectrogramStorage.publishLater(isolated, source, 1);
            long deadline = SystemClock.elapsedRealtime() + 15000;
            while (!SpectrogramStorage.canResume(isolated, Collections.singletonList(source), identity)
                    && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(25);
            assertTrue(SpectrogramStorage.canResume(isolated, Collections.singletonList(source), identity));
            assertFalse(SpectrogramStorage.hasReceipt(isolated, source));
            // A damaged entry must not prevent the valid file from being retried.
            SharedPreferences pending = isolated.getSharedPreferences("pending-aswf", 0);
            assertTrue(pending.edit().putBoolean("unknown.aswf", true).commit());
            assertTrue(SpectrogramStorage.hasPending(isolated));
            // An unavailable working folder must leave the local recording retryable.
            assertTrue(prefs.edit().remove(CONF_DIRECTORY_SELECTED).commit());
            retry();
            assertTrue(source.isFile());
            assertFalse(SpectrogramStorage.hasReceipt(isolated, source));
            assertTrue(isolated.getSharedPreferences("pending-aswf", 0).contains(source.getName()));

            Uri tree = SpectrogramTestDocuments.grant(app);
            DocumentFile folder = DocumentFile.fromTreeUri(app, tree);
            assertNotNull(folder);
            assertTrue(prefs.edit().putString(CONF_DIRECTORY_SELECTED, tree.toString()).commit());
            retry();
            assertTrue(SpectrogramStorage.hasReceipt(isolated, source));
            assertTrue(pending.getBoolean("unknown.aswf", false));
            assertFalse(SpectrogramStorage.hasPending(isolated));
            copy = folder.findFile("Retry-" + source.getName());
            assertNotNull(copy);
            assertEquals(source.length(), copy.length());
            try (InputStream input = app.getContentResolver().openInputStream(copy.getUri());
                 java.io.FileInputStream original = new java.io.FileInputStream(source)) {
                assertNotNull(input);
                byte[] a = new byte[8192], b = new byte[8192];
                int n;
                while ((n = original.read(a)) != -1) {
                    new java.io.DataInputStream(input).readFully(b, 0, n);
                    assertArrayEquals(Arrays.copyOf(a, n), Arrays.copyOf(b, n));
                }
                assertEquals(-1, input.read());
            }
            try (RandomAccessFile f = new RandomAccessFile(replaced, "r")) {
                assertEquals(1, f.length());
                assertEquals(42, f.readByte());
            }
            assertFalse(app.getSharedPreferences("published-aswf", 0).contains(source.getName()));
        } finally {
            SpectrogramStorage.endExport();
            if (copy != null && copy.exists()) assertTrue(copy.delete());
            assertTrue(app.getSharedPreferences("aswf-native", 0).edit().remove(source.getName()).commit());
            if (source.exists()) assertTrue(source.delete());
            assertTrue(replaced.delete());
            assertFalse(app.getSharedPreferences("pending-aswf", 0).contains(source.getName()));
        }
    }

    @Test public void existingRecoveredTargetRefusesReplacementAndPreservesDiskFiles() throws Exception {
        SpectrogramCatalog.initialize(app);
        File dir = new File(app.getFilesDir(), "spectrograms");
        assertTrue(dir.isDirectory() || dir.mkdirs());
        String id = prefix + "series";
        File original = new File(dir, prefix + "original.aswf");
        File staged = new File(dir, prefix + "replacement.aswf.recovering");
        File occupied = SpectrogramCatalog.recoveryTarget(isolated, staged);
        SharedPreferences catalog = isolated.getSharedPreferences("aswf-series", 0);
        byte[] originalBytes = {1, 3, 5};
        byte[] stagedBytes = {7, 9, 11, 13};
        byte[] occupiedBytes = {17, 19};
        try {
            java.nio.file.Files.write(original.toPath(), originalBytes);
            java.nio.file.Files.write(staged.toPath(), stagedBytes);
            java.nio.file.Files.write(occupied.toPath(), occupiedBytes);
            SpectrogramCatalog.save(isolated, id, Collections.singletonList(original));
            java.util.Map<String, ?> before = catalog.getAll();
            assertEquals("Recovery target unavailable", assertThrows(java.io.IOException.class,
                    () -> SpectrogramCatalog.replaceTail(isolated, id, Collections.singletonList(original), staged))
                    .getMessage());
            assertEquals(before, catalog.getAll());
            assertEquals(Collections.singletonList(original), SpectrogramCatalog.files(isolated, id));
            assertArrayEquals(originalBytes, java.nio.file.Files.readAllBytes(original.toPath()));
            assertArrayEquals(stagedBytes, java.nio.file.Files.readAllBytes(staged.toPath()));
            assertArrayEquals(occupiedBytes, java.nio.file.Files.readAllBytes(occupied.toPath()));
        } finally {
            for (File f : new File[]{original, staged, occupied}) if (f.exists()) assertTrue(f.delete());
        }
    }

    private static Context reportingContext(Context base, final java.util.concurrent.atomic.AtomicInteger notices,
                                              final CountDownLatch reported) {
        return new android.content.ContextWrapper(base) {
            private android.content.res.Resources capturing;

            @Override public Context getApplicationContext() { return this; }

            @Override public android.content.res.Resources getResources() {
                final android.content.res.Resources actual = super.getResources();
                if (capturing == null) {
                    capturing = new android.content.res.Resources(actual.getAssets(), actual.getDisplayMetrics(),
                            actual.getConfiguration()) {
                        @Override public String getString(int id) {
                            String text = super.getString(id);
                            if (id == R.string.spg_live_copy_failed) {
                                notices.incrementAndGet();
                                reported.countDown();
                            }
                            return text;
                        }
                    };
                }
                return capturing;
            }
        };
    }

    private static byte[] documentBytes(Context context, Uri uri) throws java.io.IOException {
        try (InputStream input = context.getContentResolver().openInputStream(uri);
             java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream()) {
            assertNotNull(input);
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) != -1) output.write(buffer, 0, read);
            return output.toByteArray();
        }
    }

    private static void deleteDocuments(DocumentFile folder, String title) {
        if (folder == null) return;
        for (DocumentFile file : folder.listFiles()) {
            String candidate = file.getName();
            if (candidate.startsWith(title) || candidate.startsWith("Retry-" + title)) assertTrue(file.delete());
        }
    }

    @Test public void livePublicationCaptureFailureIsReportedOnceAndIgnoresFurtherUpdates() throws Exception {
        SpectrogramStorage.interrupted(app);
        Uri tree = SpectrogramTestDocuments.grant(app);
        DocumentFile folder = DocumentFile.fromTreeUri(app, tree);
        assertNotNull(folder);
        SharedPreferences settings = PrefHelper.getASSharedPreferences(isolated);
        assertTrue(settings.edit().putString(CONF_DIRECTORY_SELECTED, tree.toString()).commit());
        String title = "Run" + System.nanoTime() + "LateCaptureFailure";
        File source = SpectrogramStorage.newRecording(app, title, 1700000000000L);
        String name = source.getName();
        SharedPreferences pending = isolated.getSharedPreferences("pending-aswf", 0);
        java.util.concurrent.atomic.AtomicInteger notices = new java.util.concurrent.atomic.AtomicInteger();
        CountDownLatch reported = new CountDownLatch(1);
        Context observed = reportingContext(isolated, notices, reported);
        aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(source.getPath(), 3);
        try {
            writer.write(new long[]{7, 4, 9}, 1250000);
            writer.complete();
            byte[] original = java.nio.file.Files.readAllBytes(source.toPath());
            writer.close(); // The live snapshot is now refused by the writer.
            SpectrogramPublication publication = new SpectrogramPublication(observed, source);
            publication.update(writer);
            assertTrue("Live copy failure was not reported", reported.await(10, TimeUnit.SECONDS));
            assertEquals(1, notices.get());
            assertNull(folder.findFile(name));
            assertFalse(isolated.getSharedPreferences("live-aswf-documents", 0).contains(name));

            // The failure is terminal: later updates must not reopen or write any destination.
            publication.update(writer);
            assertEquals(1, notices.get());
            assertNull(folder.findFile(name));

            CountDownLatch finished = new CountDownLatch(1);
            java.util.concurrent.atomic.AtomicInteger callbacks = new java.util.concurrent.atomic.AtomicInteger();
            publication.finish(() -> { callbacks.incrementAndGet(); finished.countDown(); });
            assertTrue("Live publication did not finish", finished.await(10, TimeUnit.SECONDS));
            assertEquals(1, callbacks.get());
            assertEquals("Terminal failure must be reported only once", 1, notices.get());
            assertNull(folder.findFile(name));
            assertFalse(isolated.getSharedPreferences("live-aswf-documents", 0).contains(name));

            assertArrayEquals(original, java.nio.file.Files.readAllBytes(source.toPath()));
            try (aswf8.AswfReader reader = aswf8.AswfReader.open(source.getPath())) {
                assertTrue(reader.isComplete());
                assertEquals(1, reader.rowCount());
                assertArrayEquals(new long[]{7, 4, 9}, reader.readRow(0).counts);
            }
            assertFalse(SpectrogramStorage.hasReceipt(isolated, source));

            // The retained local original remains publishable by an explicit retry.
            assertTrue(pending.edit().putLong(name, 1).commit());
            retry();
            assertTrue(SpectrogramStorage.hasReceipt(isolated, source));
            assertFalse(pending.contains(name));
            DocumentFile published = folder.findFile(name);
            assertNotNull(published);
            assertArrayEquals(original, documentBytes(app, published.getUri()));
            assertArrayEquals(original, java.nio.file.Files.readAllBytes(source.toPath()));
            JSONObject proof = new JSONObject(isolated.getSharedPreferences("published-aswf", 0).getString(name, ""));
            assertEquals(published.getUri().toString(), proof.getString("uri"));
        } finally {
            try { writer.close(); } catch (java.io.IOException ignored) {}
            settings.edit().remove(CONF_DIRECTORY_SELECTED).commit();
            pending.edit().remove(name).commit();
            app.getSharedPreferences("aswf-native", 0).edit().remove(name).commit();
            if (source.exists()) assertTrue(source.delete());
            deleteDocuments(folder, title);
        }
    }

    @Test public void liveTargetFilledDuringBindingSurvivesFirstCopyAndRetry() throws Exception {
        Uri tree = SpectrogramTestDocuments.grant(app);
        DocumentFile folder = DocumentFile.fromTreeUri(app, tree);
        assertNotNull(folder);
        assertTrue(PrefHelper.getASSharedPreferences(isolated).edit()
                .putString(CONF_DIRECTORY_SELECTED, tree.toString()).commit());
        String title = "Run" + System.nanoTime() + "LiveBind";
        File source = SpectrogramStorage.newRecording(app, title, 1700000000000L);
        String name = source.getName();
        SharedPreferences destinations = isolated.getSharedPreferences("live-aswf-documents", 0);
        byte[] external = {42, 17, 91};
        java.util.concurrent.atomic.AtomicReference<Uri> occupied = new java.util.concurrent.atomic.AtomicReference<>();
        Context racing = onCommit(isolated, "live-aswf-documents", () -> {
            Uri target = Uri.parse(destinations.getString(name, null));
            try (java.io.OutputStream out = app.getContentResolver().openOutputStream(target, "w")) {
                if (out == null) throw new java.io.IOException("No provider stream");
                out.write(external);
            }
            occupied.set(target);
            return true;
        });
        SpectrogramStorage.beginExport();
        try {
            byte[] original;
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(source.getPath(), 3)) {
                writer.write(new long[]{11, 12, 13}, 1000000);
                writer.complete();
                original = java.nio.file.Files.readAllBytes(source.toPath());
                SpectrogramPublication publication = new SpectrogramPublication(racing, source);
                publication.update(writer);
                CountDownLatch finished = new CountDownLatch(1);
                publication.finish(finished::countDown);
                assertTrue(finished.await(10, TimeUnit.SECONDS));
            }
            assertNotNull(occupied.get());
            assertArrayEquals(external, documentBytes(app, occupied.get()));
            assertFalse(SpectrogramStorage.hasReceipt(isolated, source));
            assertArrayEquals(original, java.nio.file.Files.readAllBytes(source.toPath()));
            assertTrue(isolated.getSharedPreferences("pending-aswf", 0).edit().putLong(name, 1).commit());
            retry();
            assertTrue(SpectrogramStorage.hasReceipt(isolated, source));
            JSONObject proof = new JSONObject(isolated.getSharedPreferences("published-aswf", 0)
                    .getString(name, ""));
            Uri copy = Uri.parse(proof.getString("uri"));
            assertNotEquals(occupied.get(), copy);
            assertArrayEquals(original, documentBytes(app, copy));
            assertArrayEquals(external, documentBytes(app, occupied.get()));
        } finally {
            SpectrogramStorage.endExport();
            app.getSharedPreferences("aswf-native", 0).edit().remove(name).commit();
            if (source.exists()) assertTrue(source.delete());
            deleteDocuments(folder, title);
        }
    }

    @Test public void livePublicationSecondPassConflictKeepsCompletedBytesAndRetriesVerifiedCopy() throws Exception {
        SpectrogramStorage.interrupted(app);
        Uri tree = SpectrogramTestDocuments.grant(app);
        DocumentFile folder = DocumentFile.fromTreeUri(app, tree);
        assertNotNull(folder);
        SharedPreferences settings = PrefHelper.getASSharedPreferences(isolated);
        assertTrue(settings.edit().putString(CONF_DIRECTORY_SELECTED, tree.toString()).commit());
        String title = "Run" + System.nanoTime() + "LiveSecondPass";
        File source = SpectrogramStorage.newRecording(app, title, 1700000000000L);
        String name = source.getName();
        SharedPreferences destinations = isolated.getSharedPreferences("live-aswf-documents", 0);
        SharedPreferences pending = isolated.getSharedPreferences("pending-aswf", 0);
        java.util.concurrent.atomic.AtomicInteger notices = new java.util.concurrent.atomic.AtomicInteger();
        CountDownLatch reported = new CountDownLatch(1);
        Context observed = reportingContext(isolated, notices, reported);
        SpectrogramPublication publication = new SpectrogramPublication(observed, source);
        aswf8.AswfWriter.WriterSession first = aswf8.AswfWriter.createLive(source.getPath(), 3);
        aswf8.AswfWriter.WriterSession resumed = null;
        try {
            first.write(new long[]{9, 3, 5}, 1500000);
            first.complete();
            byte[] firstPass = java.nio.file.Files.readAllBytes(source.toPath());
            publication.update(first);
            first.close();

            long deadline = SystemClock.elapsedRealtime() + 10000;
            while (!destinations.contains(name) && SystemClock.elapsedRealtime() < deadline) Thread.yield();
            assertTrue("Live publication did not open its destination", destinations.contains(name));
            Uri targetUri = Uri.parse(destinations.getString(name, null));
            byte[] copied = documentBytes(app, targetUri);
            while (!Arrays.equals(firstPass, copied) && SystemClock.elapsedRealtime() < deadline) {
                Thread.yield();
                copied = documentBytes(app, targetUri);
            }
            assertArrayEquals("First live pass did not finish", firstPass, copied);

            // Reopening the completed recording exposes a second image whose end precedes the closed
            // trailer already published by the first pass, so this destination cannot be continued.
            resumed = aswf8.AswfWriter.resume(source.getPath());
            publication.update(resumed);
            resumed.write(new long[]{15, 18, 21}, 2500000);
            resumed.complete();
            resumed.close();
            resumed = null;
            byte[] original = java.nio.file.Files.readAllBytes(source.toPath());
            assertFalse(Arrays.equals(firstPass, original));

            CountDownLatch finished = new CountDownLatch(1);
            java.util.concurrent.atomic.AtomicInteger callbacks = new java.util.concurrent.atomic.AtomicInteger();
            publication.finish(() -> { callbacks.incrementAndGet(); finished.countDown(); });
            assertTrue("Second live pass conflict was not reported", reported.await(10, TimeUnit.SECONDS));
            assertTrue("Live publication did not finish", finished.await(10, TimeUnit.SECONDS));
            assertEquals(1, callbacks.get());
            assertEquals(1, notices.get());

            // The external document still holds exactly the completed first-pass bytes.
            DocumentFile external = folder.findFile(name);
            assertNotNull(external);
            assertEquals(firstPass.length, external.length());
            assertArrayEquals(firstPass, documentBytes(app, targetUri));
            assertEquals(targetUri.toString(), destinations.getString(name, null));
            assertFalse(SpectrogramStorage.hasReceipt(isolated, source));

            // The local original is complete, carries both rows and was never rolled back.
            assertArrayEquals(original, java.nio.file.Files.readAllBytes(source.toPath()));
            try (aswf8.AswfReader reader = aswf8.AswfReader.open(source.getPath())) {
                assertTrue(reader.isComplete());
                assertEquals(2, reader.rowCount());
                assertArrayEquals(new long[]{9, 3, 5}, reader.readRow(0).counts);
                assertArrayEquals(new long[]{15, 18, 21}, reader.readRow(1).counts);
            }

            // Retry verifies a new document instead of overwriting the bytes already visible externally.
            assertTrue(pending.edit().putLong(name, 2).commit());
            retry();
            assertTrue(SpectrogramStorage.hasReceipt(isolated, source));
            assertFalse(pending.contains(name));
            assertFalse(destinations.contains(name));
            DocumentFile retryCopy = folder.findFile("Retry-" + name);
            assertNotNull(retryCopy);
            assertNotEquals(targetUri, retryCopy.getUri());
            assertArrayEquals(original, documentBytes(app, retryCopy.getUri()));
            assertArrayEquals(firstPass, documentBytes(app, targetUri));
            assertArrayEquals(original, java.nio.file.Files.readAllBytes(source.toPath()));
            JSONObject proof = new JSONObject(isolated.getSharedPreferences("published-aswf", 0).getString(name, ""));
            assertEquals(retryCopy.getUri().toString(), proof.getString("uri"));
        } finally {
            try { if (resumed != null) resumed.close(); } catch (java.io.IOException ignored) {}
            try { first.close(); } catch (java.io.IOException ignored) {}
            settings.edit().remove(CONF_DIRECTORY_SELECTED).commit();
            pending.edit().remove(name).commit();
            app.getSharedPreferences("aswf-native", 0).edit().remove(name).commit();
            if (source.exists()) assertTrue(source.delete());
            deleteDocuments(folder, title);
        }
    }

    @Test public void replacedLiveDocumentKeepsNewOwnersBytesAndRetryCreatesSeparateCopy() throws Exception {
        SpectrogramStorage.interrupted(app);
        Uri tree = SpectrogramTestDocuments.grant(app);
        DocumentFile folder = DocumentFile.fromTreeUri(app, tree);
        assertNotNull(folder);
        SharedPreferences settings = PrefHelper.getASSharedPreferences(isolated);
        assertTrue(settings.edit().putString(CONF_DIRECTORY_SELECTED, tree.toString()).commit());
        String title = "Run" + System.nanoTime() + "LiveReplace";
        File source = SpectrogramStorage.newRecording(app, title, 1700000000000L);
        String name = source.getName();
        SharedPreferences destinations = isolated.getSharedPreferences("live-aswf-documents", 0);
        SharedPreferences pending = isolated.getSharedPreferences("pending-aswf", 0);
        java.util.concurrent.atomic.AtomicInteger notices = new java.util.concurrent.atomic.AtomicInteger();
        Context observed = reportingContext(isolated, notices, new CountDownLatch(1));
        SpectrogramPublication publication = new SpectrogramPublication(observed, source);
        aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(source.getPath(), 3);
        try {
            writer.write(new long[]{11, 12, 13}, 1000000);
            byte[] firstPrefix = java.nio.file.Files.readAllBytes(source.toPath());
            publication.update(writer);
            long deadline = SystemClock.elapsedRealtime() + 10000;
            while (!destinations.contains(name) && SystemClock.elapsedRealtime() < deadline) Thread.yield();
            assertTrue("Live publication did not open its destination", destinations.contains(name));
            Uri targetUri = Uri.parse(destinations.getString(name, null));
            DocumentFile opened = folder.findFile(name);
            assertNotNull(opened);
            while (opened.length() != firstPrefix.length && SystemClock.elapsedRealtime() < deadline) Thread.yield();
            assertEquals(firstPrefix.length, opened.length());

            // The first document is withdrawn from the folder and another client takes its name.
            assertTrue(opened.delete());
            assertNull(folder.findFile(name));
            DocumentFile replacement = folder.createFile("application/octet-stream", name);
            assertNotNull(replacement);
            byte[] external = {42, 7, 19, 23, 5, 11};
            try (java.io.OutputStream out = app.getContentResolver().openOutputStream(replacement.getUri(), "w")) {
                assertNotNull(out);
                out.write(external);
            }
            assertEquals(external.length, replacement.length());

            // The active session keeps its original descriptor and completes without touching the replacement.
            writer.write(new long[]{21, 22, 23}, 2000000);
            writer.complete();
            byte[] original = java.nio.file.Files.readAllBytes(source.toPath());
            publication.update(writer);
            CountDownLatch finished = new CountDownLatch(1);
            java.util.concurrent.atomic.AtomicInteger callbacks = new java.util.concurrent.atomic.AtomicInteger();
            publication.finish(() -> { callbacks.incrementAndGet(); finished.countDown(); });
            assertTrue("Live publication did not close", finished.await(10, TimeUnit.SECONDS));
            assertEquals(1, callbacks.get());
            assertEquals(0, notices.get());

            DocumentFile current = folder.findFile(name);
            assertNotNull(current);
            assertEquals(targetUri, current.getUri());
            assertEquals(external.length, current.length());
            assertArrayEquals(external, documentBytes(app, current.getUri()));
            assertEquals(targetUri.toString(), destinations.getString(name, null));
            assertArrayEquals(original, java.nio.file.Files.readAllBytes(source.toPath()));
            try (aswf8.AswfReader reader = aswf8.AswfReader.open(source.getPath())) {
                assertTrue(reader.isComplete());
                assertEquals(2, reader.rowCount());
                assertArrayEquals(new long[]{11, 12, 13}, reader.readRow(0).counts);
                assertArrayEquals(new long[]{21, 22, 23}, reader.readRow(1).counts);
            }
            assertFalse(SpectrogramStorage.hasReceipt(isolated, source));

            // Retry sees that the bound URI belongs to another document and publishes a separate copy.
            assertTrue(pending.edit().putLong(name, 2).commit());
            retry();
            assertTrue(SpectrogramStorage.hasReceipt(isolated, source));
            assertFalse(pending.contains(name));
            assertFalse(destinations.contains(name));
            DocumentFile retryCopy = folder.findFile("Retry-" + name);
            assertNotNull(retryCopy);
            assertNotEquals(targetUri, retryCopy.getUri());
            assertArrayEquals(original, documentBytes(app, retryCopy.getUri()));
            DocumentFile remained = folder.findFile(name);
            assertNotNull(remained);
            assertArrayEquals(external, documentBytes(app, remained.getUri()));
            assertArrayEquals(original, java.nio.file.Files.readAllBytes(source.toPath()));
            JSONObject proof = new JSONObject(isolated.getSharedPreferences("published-aswf", 0).getString(name, ""));
            assertEquals(retryCopy.getUri().toString(), proof.getString("uri"));
        } finally {
            try { writer.close(); } catch (java.io.IOException ignored) {}
            settings.edit().remove(CONF_DIRECTORY_SELECTED).commit();
            pending.edit().remove(name).commit();
            app.getSharedPreferences("aswf-native", 0).edit().remove(name).commit();
            if (source.exists()) assertTrue(source.delete());
            deleteDocuments(folder, title);
        }
    }

    @Test public void retrySkipsRecoveryConflictAndInitialVerificationKeepsNativeSource() throws Exception {
        SpectrogramStorage.interrupted(app);
        File source = SpectrogramStorage.newRecording(isolated, prefix, 1700000000000L);
        String name = source.getName();
        SharedPreferences pending = isolated.getSharedPreferences("pending-aswf", 0);
        SharedPreferences catalog = isolated.getSharedPreferences("aswf-series", 0);
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(source.getPath(), 3)) {
                writer.write(new long[]{9, 3, 5}, 1500000);
                writer.complete();
            }
            byte[] original = java.nio.file.Files.readAllBytes(source.toPath());
            assertTrue(pending.edit().putLong(name, 1).commit());
            assertTrue(catalog.edit().putString("pending-recovery/" + name, "occupied").commit());
            retry();
            assertEquals(1, pending.getLong(name, 0));
            assertFalse(SpectrogramStorage.hasReceipt(isolated, source));
            assertArrayEquals(original, java.nio.file.Files.readAllBytes(source.toPath()));
            assertTrue(catalog.edit().remove("pending-recovery/" + name).commit());
            SpectrogramStorage.publishLater(isolated, source, 2);
            long deadline = SystemClock.elapsedRealtime() + 10000;
            while (!SpectrogramStorage.hasPending(isolated) && SystemClock.elapsedRealtime() < deadline)
                SystemClock.sleep(25);
            assertTrue(SpectrogramStorage.hasPending(isolated));
            assertEquals(2, pending.getLong(name, -1));
            assertFalse(SpectrogramStorage.hasReceipt(isolated, source));
            assertArrayEquals(original, java.nio.file.Files.readAllBytes(source.toPath()));
        } finally {
            pending.edit().remove(name).commit();
            catalog.edit().remove("pending-recovery/" + name).commit();
            if (source.exists()) assertTrue(source.delete());
        }
    }

    @Test public void livePublicationNullDescriptorKeepsUnknownEmptyTarget() throws Exception {
        SpectrogramStorage.interrupted(app);
        Uri tree = SpectrogramTestDocuments.grant(app);
        DocumentFile folder = DocumentFile.fromTreeUri(app, tree);
        assertNotNull(folder);
        SharedPreferences settings = PrefHelper.getASSharedPreferences(isolated);
        assertTrue(settings.edit().putString(CONF_DIRECTORY_SELECTED, tree.toString()).commit());
        String id = "Run" + System.nanoTime(), title = id + "NoWriter";
        DocumentFile offline = folder.createFile("text/plain", id + "Offline.txt");
        assertNotNull(offline);
        File source = SpectrogramStorage.newRecording(isolated, title, 1700000000000L);
        String name = source.getName();
        java.util.concurrent.atomic.AtomicInteger notices = new java.util.concurrent.atomic.AtomicInteger();
        CountDownLatch reported = new CountDownLatch(1), finished = new CountDownLatch(1);
        Context observed = reportingContext(isolated, notices, reported);
        aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(source.getPath(), 3);
        try {
            writer.write(new long[]{9, 3, 5}, 1500000);
            writer.complete();
            byte[] original = java.nio.file.Files.readAllBytes(source.toPath());
            SpectrogramPublication publication = new SpectrogramPublication(observed, source);
            publication.update(writer);
            java.util.concurrent.atomic.AtomicInteger callbacks = new java.util.concurrent.atomic.AtomicInteger();
            publication.finish(() -> { callbacks.incrementAndGet(); finished.countDown(); });
            assertTrue(reported.await(10, TimeUnit.SECONDS)); assertTrue(finished.await(10, TimeUnit.SECONDS));
            assertEquals(1, callbacks.get()); assertEquals(1, notices.get());
            DocumentFile target = folder.findFile(name);
            assertNotNull(target); assertEquals(0L, target.length());
            assertFalse(isolated.getSharedPreferences("live-aswf-documents", 0).contains(name));
            assertArrayEquals(original, java.nio.file.Files.readAllBytes(source.toPath()));
            assertFalse(SpectrogramStorage.hasReceipt(isolated, source)); assertTrue(offline.exists());
        } finally {
            try { writer.close(); } catch (java.io.IOException ignored) {}
            settings.edit().remove(CONF_DIRECTORY_SELECTED).commit();
            if (source.exists()) assertTrue(source.delete()); if (offline.exists()) assertTrue(offline.delete());
            deleteDocuments(folder, title);
        }
    }
}
