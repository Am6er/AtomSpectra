package org.fe57.atomspectra;

import android.view.View;
import android.content.Context;
import android.net.Uri;
import android.os.SystemClock;
import androidx.test.platform.app.InstrumentationRegistry;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import androidx.documentfile.provider.DocumentFile;
import java.io.RandomAccessFile;
import java.util.Arrays;
import java.util.UUID;
import static org.junit.Assert.*;

public class SpectrogramStorageTest {
    private final Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();
    private final String device = UUID.randomUUID().toString();
    private final String id = UUID.randomUUID().toString();
    private final java.util.List<File> parts = new java.util.ArrayList<>();

    @org.junit.After public void releaseParts() {
        assertTrue(app.getSharedPreferences("aswf-series", 0).edit().remove(id).commit());
        for (File file : parts) {
            for (String store : new String[]{"pending-aswf", "published-aswf", "live-aswf-documents", "aswf-native"})
                assertTrue(app.getSharedPreferences(store, 0).edit().remove(file.getName()).commit());
            if (file.exists()) assertTrue(file.delete());
        }
        android.content.SharedPreferences origins = app.getSharedPreferences("aswf-native", 0);
        for (String name : origins.getAll().keySet())
            if (name.contains(id)) assertTrue(origins.edit().remove(name).commit());
    }

    @Test public void concurrentFirstConversionsShareOneDirectoryAndDistinctStagingNames() throws Exception {
        // Initialize the process-wide catalog with the actual application directories.
        SpectrogramStorage.conversionStage(app);
        File root = new File(app.getCacheDir(), id);
        assertTrue(root.mkdir());
        final int writers = 6;
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(writers);
        try {
            for (int round = 0; round < 4; round++) {
                File base = new File(root, "first-" + round);
                assertTrue(base.mkdir());
                File directory = new File(base, "spectrograms");
                java.util.concurrent.CyclicBarrier start = new java.util.concurrent.CyclicBarrier(writers);
                java.util.List<java.util.concurrent.Future<File>> names = new java.util.ArrayList<>();
                for (int i = 0; i < writers; i++) {
                    names.add(pool.submit(() -> {
                        Context context = new android.content.ContextWrapper(app) {
                            @Override public File getFilesDir() {
                                try {
                                    start.await(5, java.util.concurrent.TimeUnit.SECONDS);
                                } catch (Exception e) {
                                    throw new AssertionError(e);
                                }
                                return base;
                            }
                        };
                        return SpectrogramStorage.conversionStage(context);
                    }));
                }
                java.util.Set<File> unique = new java.util.HashSet<>();
                for (java.util.concurrent.Future<File> name : names) {
                    File file = name.get(10, java.util.concurrent.TimeUnit.SECONDS);
                    assertEquals(directory, file.getParentFile());
                    assertTrue(file.getName().endsWith(".aswf.converting"));
                    assertTrue(unique.add(file));
                    assertFalse(file.exists());
                }
                assertTrue(directory.isDirectory());
                assertTrue(directory.delete());
                assertTrue(base.delete());
            }
        } finally {
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS));
            File[] leftovers = root.listFiles();
            if (leftovers != null) for (File base : leftovers) {
                new File(base, "spectrograms").delete();
                base.delete();
            }
            assertTrue(root.delete());
        }
    }

    private java.util.Set<String> ownReservations() {
        java.util.Set<String> names = new java.util.HashSet<>();
        for (String name : app.getSharedPreferences("aswf-native", 0).getAll().keySet())
            if (name.contains(id)) names.add(name);
        return names;
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void storageReadsLegacyHeaderAndOnlyDiscardsEmptyTargets() throws Exception {
        String prefix = "Run" + System.nanoTime();
        DocumentFile folder = DocumentFile.fromTreeUri(app, SpectrogramTestDocuments.grant(app));
        try {
            verifyLegacyHeader(prefix);
        } finally {
            for (DocumentFile file : folder.listFiles())
                if (file.getName().startsWith(prefix)) assertTrue(file.delete());
        }
    }

    private void verifyLegacyHeader(String prefix) throws Exception {
        String name = prefix + ".txt";
        Uri original = SpectrogramStorage.createTarget(app, SpectrogramTestDocuments.TREE.toString(), name);
        byte[] bytes = ("\ufeffFORMAT: 3\r\ncomment\r\n1700000000000\r\n0\r\n0\r\n0\r\n"
                + "Город\r\nB3\r\n").getBytes(java.nio.charset.StandardCharsets.UTF_8);
        try (OutputStream out = app.getContentResolver().openOutputStream(original)) {
            assertNotNull(out);
            out.write(bytes);
        }
        assertEquals(name, SpectrogramStorage.displayName(app, original));
        SpectrogramName parsed = SpectrogramStorage.describe(app, original, name, 12);
        assertEquals(1700000000000L, parsed.time);
        assertEquals(prefix, parsed.title);
        Uri duplicate = SpectrogramStorage.createTarget(app, SpectrogramTestDocuments.TREE.toString(), name);
        assertNotEquals(original, duplicate);
        SpectrogramStorage.discardEmpty(app, duplicate);
        assertFalse(DocumentFile.fromSingleUri(app, duplicate).exists());
        assertEquals(12L, SpectrogramStorage.describe(app, duplicate, name, 12).time);
        SpectrogramStorage.discardEmpty(app, original);
        File local = SpectrogramStorage.copy(app, original, new CancellationToken(), progress -> {});
        try {
            SpectrogramStorage.discardEmpty(app, Uri.fromFile(local));
            assertArrayEquals(bytes, java.nio.file.Files.readAllBytes(local.toPath()));
            assertEquals(local.getName(), SpectrogramStorage.displayName(app, Uri.fromFile(local)));
            try (java.io.FileOutputStream empty = new java.io.FileOutputStream(local)) {
                empty.flush();
            }
            SpectrogramStorage.discardEmpty(app, Uri.fromFile(local));
            assertFalse(local.exists());
        } finally {
            SpectrogramStorage.discard(local);
        }
    }

    @Test public void cancelledCopyNeverPublishesAStagingFileEvenAtEndOfInput() throws Exception {
        SpectrogramStorage.interrupted(app); // Initialize process state before isolating the import directory.
        org.junit.rules.TemporaryFolder sandbox = new org.junit.rules.TemporaryFolder(app.getCacheDir());
        sandbox.create();
        try {
            Context isolated = new android.content.ContextWrapper(app) {
                @Override public File getFilesDir() { return sandbox.getRoot(); }
            };
            File imports = sandbox.newFolder("spectrogram-import");
            File source = sandbox.newFile("recording.aswf");
            Uri uri = Uri.fromFile(source);
            CancellationToken beforeOpen = new CancellationToken();
            beforeOpen.cancel();
            for (int length : new int[]{131072, 1, 0}) {
                try (RandomAccessFile writer = new RandomAccessFile(source, "rw")) { writer.setLength(length); }
                CancellationToken token = length == 0 ? beforeOpen : new CancellationToken();
                assertThrows("cancel at " + length, java.io.InterruptedIOException.class, () ->
                        SpectrogramStorage.copy(isolated, uri, token, copied -> token.cancel()));
                assertArrayEquals(new String[0], imports.list());
                assertEquals(length, source.length());
            }
            assertTrue(source.delete());
            assertThrows(IOException.class, () -> SpectrogramStorage.copy(isolated, uri, new CancellationToken(), n -> {}));
            assertArrayEquals(new String[0], imports.list());
        } finally { sandbox.delete(); }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void providerListingOnlyAndMissingDocumentsPreserveImportState() throws Exception {
        String prefix = "Run" + System.nanoTime();
        Uri tree = SpectrogramTestDocuments.grant(app);
        Uri listed = SpectrogramStorage.createTarget(app, tree.toString(), prefix + "ListingOnly.txt");
        Uri missing = android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, prefix + "Missing.txt");
        byte[] content = ("FORMAT: 3\ncomment\n1700000000000\n0\n0\n0\nCity\nB3\n")
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        try {
            try (OutputStream out = app.getContentResolver().openOutputStream(listed)) {
                assertNotNull(out);
                out.write(content);
            }
            File copy = SpectrogramStorage.copy(app, listed, new CancellationToken(), n -> {});
            try { assertArrayEquals(content, java.nio.file.Files.readAllBytes(copy.toPath())); }
            finally { SpectrogramStorage.discard(copy); }
            assertThrows(IOException.class, () -> SpectrogramStorage.copy(app, missing, new CancellationToken(), n -> {}));
            assertEquals(1234L, SpectrogramStorage.describe(app, missing, prefix + "Missing.txt", 1234).time);
            SpectrogramStorage.discardEmpty(app, listed);
            try (java.io.InputStream in = app.getContentResolver().openInputStream(listed)) {
                assertNotNull(in);
                assertEquals('F', in.read());
            }
        } finally {
            DocumentFile document = DocumentFile.fromSingleUri(app, listed);
            assertNotNull(document);
            assertTrue(document.delete());
        }
    }

    @Test public void recoveryCopiesAnUnlockedLivePrefixAndRejectsLockedOrDamagedInput() throws Exception {
        File original = SpectrogramStorage.newRecording(app, "Recovery-" + id, 1700000000000L);
        parts.add(original);
        byte[] before;
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(original.getPath(), 3)) {
            writer.write(new long[]{2, 4, 6}, 1000000);
            writer.syncCheckpoint();
            SpectrogramRecovery.Info live = SpectrogramRecovery.inspect(original);
            assertEquals(1, live.visibleRows);
            assertFalse(live.complete);
            before = java.nio.file.Files.readAllBytes(original.toPath());
            java.util.Set<String> reservations = ownReservations();
            assertThrows(IOException.class, () -> SpectrogramRecovery.recoverCopy(app, original));
            assertArrayEquals(before, java.nio.file.Files.readAllBytes(original.toPath()));
            assertEquals("Failed recovery must release its reserved name", reservations, ownReservations());
        }
        File stage = SpectrogramRecovery.recoverCopy(app, original);
        try {
            SpectrogramRecovery.Info recovered = SpectrogramRecovery.inspect(stage);
            assertTrue(recovered.complete);
            assertEquals(1, recovered.visibleRows);
            try (aswf8.AswfReader reader = aswf8.AswfReader.open(stage.getPath())) {
                assertArrayEquals(new long[]{2, 4, 6}, reader.readRow(0).counts);
            }
            assertArrayEquals(before, java.nio.file.Files.readAllBytes(original.toPath()));
        } finally { SpectrogramStorage.abandonRecovery(app, stage); }
        File damaged = SpectrogramStorage.newRecording(app, "Damaged-" + id, 1700000000000L);
        parts.add(damaged);
        byte[] garbage = {1, 2, 3, 4, 5};
        try (FileOutputStream out = new FileOutputStream(damaged)) { out.write(garbage); }
        java.util.Set<String> reservations = ownReservations();
        assertThrows(IOException.class, () -> SpectrogramRecovery.inspect(damaged));
        assertThrows(IOException.class, () -> SpectrogramRecovery.recoverCopy(app, damaged));
        assertArrayEquals(garbage, java.nio.file.Files.readAllBytes(damaged.toPath()));
        assertEquals("Damaged input must release its reserved name", reservations, ownReservations());
    }

    @Test public void recoveryMatchesOnlyExactDeviceCountsTimeAndCalibration() throws Exception {
        File file = SpectrogramStorage.newRecording(app, "Match-" + id, 1700000000000L);
        parts.add(file);
        Calibration calibration = new Calibration(3).addPoint(0, 0).addPoint(1, 1);
        calibration.Calculate();
        JSONArray coefficients = new JSONArray();
        for (double coefficient : calibration.getCoeffArray()) coefficients.put(coefficient);
        JSONObject meta = new JSONObject().put("source", "native").put("kind", "segment")
                .put("base_us", "1000000").put("calibration", coefficients)
                .put("original", new JSONObject().put("device_id", device));
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(
                file.getPath(), meta, 3, new long[]{10, 20, 30})) {
            writer.write(new long[]{1, 2, 3}, 1000000);
            writer.complete();
        }
        Spectrum current = new Spectrum(new long[]{11, 22, 33}, 2, calibration)
                .setSpectrumDate(1700000000000L);
        assertTrue(SpectrogramRecovery.matches(file, device, current));
        assertFalse(SpectrogramRecovery.matches(file, "other", current));
        current.getDataArray()[1]++;
        assertFalse(SpectrogramRecovery.matches(file, device, current));
        current.getDataArray()[1]--;
        current.setSpectrumTime(3);
        assertFalse(SpectrogramRecovery.matches(file, device, current));
        current.setSpectrumTime(2).setSpectrumCalibration(Calibration.defaultCalibration(3));
        assertFalse(SpectrogramRecovery.matches(file, device, current));
        assertEquals("USB:AB12", SpectrogramRecovery.usbIdentity("USB", "ab12"));
        for (String serial : new String[]{null, "", "  ", "0000", "FFFF"})
            assertNull(SpectrogramRecovery.usbIdentity("USB", serial));
    }

    @Test public void sameDocumentThroughParentAndChildTreesKeepsOneSelection() {
        String base = "content://com.android.externalstorage.documents/tree/primary%3ADocuments";
        String path = "/document/primary%3ADocuments%2FAtomSpectra%2Fb3-city.txt";
        Uri parent = Uri.parse(base + path);
        Uri child = Uri.parse(base + "%2FAtomSpectra" + path);
        assertEquals(SpectrogramPicker.key(parent), SpectrogramPicker.key(child));
        assertNotEquals(SpectrogramPicker.key(parent), SpectrogramPicker.key(Uri.parse(base + path + ".aswf")));
    }

    @Test public void previewAndConversionUseTheSameNamesAcrossFolders() throws Exception {
        String title = "Река-" + id;
        String stamp = "-2026-11-28_17-48-04";
        String raw = "Spectrogram-" + title + stamp + ".txt";
        String base = title + stamp + ".aswf";
        File txt = new File(app.getCacheDir(), raw);
        assertTrue(txt.createNewFile());
        Uri uri = Uri.fromFile(txt);
        try {
            assertEquals(raw, SpectrogramStorage.displayName(app, uri));
            assertEquals(Arrays.asList(base, title + stamp + " (2).aswf"),
                    SpectrogramStorage.preview(app, Arrays.asList(uri, uri), Arrays.asList(raw, raw)));
            File converted = SpectrogramStorage.newConversion(app, uri, raw, txt, txt);
            assertEquals(base, converted.getName());
            assertFalse(SpectrogramStorage.nativeRecording(app, base));
            File recording = SpectrogramStorage.newRecording(app, title,
                    SpectrogramName.parse(raw, 0).time);
            assertEquals(title + stamp + " (2).aswf", recording.getName());
            assertTrue(SpectrogramStorage.nativeRecording(app, recording.getName()));
            assertTrue(SpectrogramStorage.nativeRecording(app, "Spectrogram-2026-12-23_18-40-36-8618fd17.aswf"));
            assertFalse(SpectrogramStorage.nativeRecording(app, "Converted-2026-12-23_18-40-36-8618fd17.aswf"));
            SpectrogramStorage.abandonConversion(app, converted);
            assertEquals(base, SpectrogramStorage.preview(app,
                    Arrays.asList(uri), Arrays.asList(raw)).get(0));
        } finally { assertTrue(txt.delete()); }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void lostDescriptorBeforePreallocationFailsReadAndReleasesStagingForRetry() throws Exception {
        SpectrogramStorage.interrupted(app);
        org.junit.rules.TemporaryFolder sandbox = new org.junit.rules.TemporaryFolder(app.getCacheDir());
        sandbox.create();
        try {
            File imports = sandbox.newFolder("spectrogram-import");
            File source = sandbox.newFile("large.aswf");
            byte[] content = new byte[1024 * 1024 + 17];
            new java.util.Random(23).nextBytes(content);
            java.nio.file.Files.write(source.toPath(), content);
            Uri uri = Uri.parse("content://org.fe57.atomspectra.test.lost/" + id);
            android.os.ParcelFileDescriptor[] opened = {null};
            android.content.ContentProvider provider = new android.content.ContentProvider() {
                @Override public boolean onCreate() { return true; }
                @Override public String getType(Uri u) { return "application/octet-stream"; }
                @Override public Uri insert(Uri u, android.content.ContentValues v) { throw new AssertionError(); }
                @Override public int delete(Uri u, String s, String[] a) { throw new AssertionError(); }
                @Override public int update(Uri u, android.content.ContentValues v, String s, String[] a) {
                    throw new AssertionError();
                }
                @Override public android.database.Cursor query(Uri u, String[] p, String s, String[] a, String o) {
                    android.database.MatrixCursor cursor = new android.database.MatrixCursor(
                            new String[]{android.provider.OpenableColumns.SIZE});
                    cursor.addRow(new Object[]{source.length()});
                    return cursor;
                }
                @Override public android.os.ParcelFileDescriptor openFile(Uri u, String mode)
                        throws java.io.FileNotFoundException {
                    assertEquals("r", mode);
                    return opened[0] = android.os.ParcelFileDescriptor.open(source,
                            android.os.ParcelFileDescriptor.MODE_READ_ONLY);
                }
            };
            android.content.ContentResolver local = android.content.ContentResolver.wrap(provider);
            Context isolated = new android.content.ContextWrapper(app) {
                @Override public File getFilesDir() { return sandbox.getRoot(); }
                @Override public android.content.ContentResolver getContentResolver() { return local; }
            };
            assertEquals(content.length, DocumentFile.fromSingleUri(isolated, uri).length());
            boolean[] revoked = {false};
            CancellationToken interrupted = new CancellationToken() {
                @Override public void check() throws java.io.InterruptedIOException {
                    super.check();
                    if (opened[0] != null && !revoked[0]) {
                        try { opened[0].close(); revoked[0] = true; }
                        catch (IOException e) { throw new AssertionError(e); }
                    }
                }
            };
            assertThrows(IOException.class, () -> SpectrogramStorage.copy(isolated, uri, interrupted,
                    n -> fail("A closed descriptor cannot supply bytes")));
            assertTrue(revoked[0]);
            assertArrayEquals(new String[0], imports.list());
            assertArrayEquals(content, java.nio.file.Files.readAllBytes(source.toPath()));
            File retry = SpectrogramStorage.copy(isolated, uri, new CancellationToken(), n -> {});
            assertArrayEquals(content, java.nio.file.Files.readAllBytes(retry.toPath()));
        } finally {
            sandbox.delete();
        }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void largeDocumentReservesSpaceAndChecksActualBytesBeforePublication() throws Exception {
        SpectrogramStorage.interrupted(app);
        org.junit.rules.TemporaryFolder sandbox = new org.junit.rules.TemporaryFolder(app.getCacheDir());
        sandbox.create();
        Uri tree = SpectrogramTestDocuments.grant(app);
        Uri uri = SpectrogramStorage.createTarget(app, tree.toString(), "Run" + System.nanoTime() + "Large.aswf");
        try {
            Context isolated = new android.content.ContextWrapper(app) {
                @Override public File getFilesDir() { return sandbox.getRoot(); }
            };
            File imports = sandbox.newFolder("spectrogram-import");
            byte[] content = new byte[2 * 1024 * 1024 + 17];
            new java.util.Random(42).nextBytes(content);
            try (OutputStream out = app.getContentResolver().openOutputStream(uri)) {
                assertNotNull(out);
                out.write(content);
            }
            boolean supportsAllocation;
            try (FileOutputStream probe = new FileOutputStream(sandbox.newFile("probe"))) {
                android.system.Os.posix_fallocate(probe.getFD(), 0, content.length);
                supportsAllocation = true;
            } catch (android.system.ErrnoException unsupported) { supportsAllocation = false; }
            final boolean reserved = supportsAllocation;
            CancellationToken stop = new CancellationToken();
            assertThrows(java.io.InterruptedIOException.class, () ->
                    SpectrogramStorage.copy(isolated, uri, stop, copied -> {
                        assertTrue(copied > 0 && copied < content.length);
                        if (reserved) assertEquals(content.length, imports.listFiles()[0].length());
                        stop.cancel();
                    }));
            assertArrayEquals(new String[0], imports.list());
            File copy = SpectrogramStorage.copy(isolated, uri, new CancellationToken(), n -> {});
            try { assertArrayEquals(content, java.nio.file.Files.readAllBytes(copy.toPath())); }
            finally { SpectrogramStorage.discard(copy); }
            assertArrayEquals(new String[0], imports.list());
            // A short source must not become a valid-looking copy with a zero-filled tail.
            IOException error = assertThrows(IOException.class, () ->
                    SpectrogramStorage.copy(isolated, uri, new CancellationToken(), copied -> {
                        try (android.os.ParcelFileDescriptor fd = app.getContentResolver().openFileDescriptor(uri, "rw")) {
                            assertNotNull(fd);
                            android.system.Os.ftruncate(fd.getFileDescriptor(), copied);
                        } catch (IOException | android.system.ErrnoException e) { throw new AssertionError(e); }
                    }));
            assertEquals("Incomplete document", error.getMessage());
            assertArrayEquals(new String[0], imports.list());
        } finally {
            android.provider.DocumentsContract.deleteDocument(app.getContentResolver(), uri);
            sandbox.delete();
        }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void oversizedSafCandidateIsRejectedBeforeStagingWhenDiskReserveWouldBeCrossed() throws Exception {
        SpectrogramStorage.interrupted(app);
        org.junit.rules.TemporaryFolder sandbox = new org.junit.rules.TemporaryFolder(app.getCacheDir());
        sandbox.create();
        Uri tree = SpectrogramTestDocuments.grant(app);
        Uri target = null;
        try {
            Context isolated = new android.content.ContextWrapper(app) {
                @Override public File getFilesDir() { return sandbox.getRoot(); }
            };
            File imports = sandbox.newFolder("spectrogram-import");
            target = SpectrogramStorage.createTarget(app, tree.toString(),
                    "Run" + (System.nanoTime() & Long.MAX_VALUE) + "OversizedReserve.aswf");
            long oversized = 1L << 60;
            assertTrue(oversized > new android.os.StatFs(imports.getPath()).getAvailableBytes());
            Uri candidate = target;
            DocumentFile document = DocumentFile.fromSingleUri(app, target);
            assertNotNull(document);
            assertTrue(document.exists());
            assertEquals(oversized, document.length());
            IOException failure = assertThrows(IOException.class, () ->
                    SpectrogramStorage.copy(isolated, candidate, new CancellationToken(), copied -> {}));
            assertEquals(app.getString(R.string.spg_disk), failure.getMessage());
            assertArrayEquals("Disk-reserve rejection must not leave staging files", new String[0], imports.list());
            assertTrue(document.exists());
            assertEquals(oversized, document.length());
        } finally {
            if (target != null) {
                DocumentFile document = DocumentFile.fromSingleUri(app, target);
                if (document != null && document.exists()) assertTrue(document.delete());
            }
            sandbox.delete();
        }
    }

    @Test public void largeLocalCopyWritesAllBytesWhenPreallocationIsBestEffort() throws Exception {
        SpectrogramStorage.interrupted(app);
        File external = app.getExternalFilesDir(null);
        assertNotNull("External files directory is unavailable", external);
        org.junit.rules.TemporaryFolder sandbox = new org.junit.rules.TemporaryFolder(external);
        sandbox.create();
        File source = File.createTempFile("large-local-", ".bin", app.getCacheDir());
        File copy = null;
        try {
            Context isolated = new android.content.ContextWrapper(app) {
                @Override public File getFilesDir() { return sandbox.getRoot(); }
            };
            File imports = new File(sandbox.getRoot(), "spectrogram-import");
            byte[] content = new byte[2 * 1024 * 1024 + 17];
            new java.util.Random(37).nextBytes(content);
            try (FileOutputStream out = new FileOutputStream(source)) { out.write(content); }
            copy = SpectrogramStorage.copy(isolated, Uri.fromFile(source), new CancellationToken(), n -> {});
            assertEquals(imports, copy.getParentFile());
            assertArrayEquals(content, java.nio.file.Files.readAllBytes(copy.toPath()));
            SpectrogramStorage.discard(copy);
            assertFalse(copy.exists());
            copy = null;
        } finally {
            if (copy != null) SpectrogramStorage.discard(copy);
            if (source.exists()) assertTrue(source.delete());
            sandbox.delete();
        }
    }

    @Test public void shortenedInputCannotLeaveAPartialImport() throws Exception {
        SpectrogramStorage.interrupted(app);
        org.junit.rules.TemporaryFolder sandbox = new org.junit.rules.TemporaryFolder(app.getCacheDir());
        sandbox.create();
        try {
            Context isolated = new android.content.ContextWrapper(app) {
                @Override public File getFilesDir() { return sandbox.getRoot(); }
            };
            File imports = sandbox.newFolder("spectrogram-import");
            File source = sandbox.newFile("recording.aswf");
            try (RandomAccessFile writer = new RandomAccessFile(source, "rw")) {
                writer.setLength(131072);
                IOException failure = assertThrows(IOException.class, () ->
                        SpectrogramStorage.copy(isolated, Uri.fromFile(source), new CancellationToken(), copied -> {
                            assertTrue(copied > 0 && copied < 131072);
                            try { writer.setLength(copied); }
                            catch (IOException e) { throw new AssertionError(e); }
                        }));
                assertEquals("Incomplete document", failure.getMessage());
                assertTrue(source.length() > 0 && source.length() < 131072);
                assertArrayEquals(new String[0], imports.list());
            }
        } finally { sandbox.delete(); }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void copyRejectsReportedSizeLargerThanSourceWithoutPartialFile() throws Exception {
        SpectrogramStorage.interrupted(app);
        org.junit.rules.TemporaryFolder sandbox = new org.junit.rules.TemporaryFolder(app.getCacheDir());
        sandbox.create();
        try {
            File imports = sandbox.newFolder("spectrogram-import");
            File source = sandbox.newFile("actual.aswf");
            byte[] content = {1, 2, 3, 4, 5, 6, 7, 8};
            java.nio.file.Files.write(source.toPath(), content);
            long reported = 2L * 1024 * 1024;
            Uri uri = Uri.parse("content://org.fe57.atomspectra.test.reported/" + id);
            android.content.ContentProvider provider = new android.content.ContentProvider() {
                @Override public boolean onCreate() { return true; }
                @Override public String getType(Uri u) { return "application/octet-stream"; }
                @Override public Uri insert(Uri u, android.content.ContentValues v) { throw new AssertionError(); }
                @Override public int delete(Uri u, String s, String[] a) { throw new AssertionError(); }
                @Override public int update(Uri u, android.content.ContentValues v, String s, String[] a) { throw new AssertionError(); }
                @Override public android.database.Cursor query(Uri u, String[] p, String s, String[] a, String o) {
                    android.database.MatrixCursor cursor = new android.database.MatrixCursor(new String[]{android.provider.OpenableColumns.SIZE});
                    cursor.addRow(new Object[]{reported}); return cursor;
                }
                @Override public android.os.ParcelFileDescriptor openFile(Uri u, String mode) throws java.io.FileNotFoundException {
                    assertEquals("r", mode); return android.os.ParcelFileDescriptor.open(source, android.os.ParcelFileDescriptor.MODE_READ_ONLY);
                }
            };
            Context isolated = new android.content.ContextWrapper(app) {
                @Override public File getFilesDir() { return sandbox.getRoot(); }
                @Override public android.content.ContentResolver getContentResolver() { return android.content.ContentResolver.wrap(provider); }
            };
            assertEquals(reported, DocumentFile.fromSingleUri(isolated, uri).length());
            IOException failure = assertThrows(IOException.class, () ->
                    SpectrogramStorage.copy(isolated, uri, new CancellationToken(), copied -> {}));
            assertEquals("Incomplete document", failure.getMessage());
            assertArrayEquals(new String[0], imports.list());
            assertArrayEquals(content, java.nio.file.Files.readAllBytes(source.toPath()));
        } finally { sandbox.delete(); }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void cursorNullAndNullDisplayNamesPreserveOtherWorkingNames() throws Exception {
        SpectrogramStorage.interrupted(app);
        String title = "Cursor" + id.replace("-", "");
        String raw = "Spectrogram-" + title + "-2026-11-28_17-48-04.txt";
        String base = title + "-2026-11-28_17-48-04.aswf";
        String key = Constants.CONFIG.CONF_DIRECTORY_SELECTED;
        android.content.SharedPreferences preferences = PrefHelper.getASSharedPreferences(app);
        String previous = preferences.getString(key, null);
        int[] calls = {0};
        Uri tree = android.provider.DocumentsContract.buildTreeDocumentUri("org.fe57.atomspectra.test.cursors", "fixtures");
        android.content.ContentProvider provider = new android.content.ContentProvider() {
            @Override public boolean onCreate() { return true; }
            @Override public String getType(Uri u) { return null; }
            @Override public Uri insert(Uri u, android.content.ContentValues v) { throw new AssertionError(); }
            @Override public int delete(Uri u, String s, String[] a) { throw new AssertionError(); }
            @Override public int update(Uri u, android.content.ContentValues v, String s, String[] a) { throw new AssertionError(); }
            @Override public android.database.Cursor query(Uri u, String[] p, String s, String[] a, String o) {
                if (calls[0]++ == 0) return null;
                android.database.MatrixCursor cursor = new android.database.MatrixCursor(p);
                cursor.addRow(new Object[]{null}); cursor.addRow(new Object[]{"../unrelated.aswf"});
                cursor.addRow(new Object[]{base});
                return cursor;
            }
        };
        try {
            assertTrue(preferences.edit().putString(key, tree.toString()).commit());
            Context isolated = new android.content.ContextWrapper(app) {
                @Override public android.content.ContentResolver getContentResolver() { return android.content.ContentResolver.wrap(provider); }
            };
            Uri uri = Uri.fromFile(new File(app.getCacheDir(), raw));
            assertEquals(Arrays.asList(base), SpectrogramStorage.preview(isolated, Arrays.asList(uri), Arrays.asList(raw)));
            assertEquals(Arrays.asList(title + "-2026-11-28_17-48-04 (2).aswf"),
                    SpectrogramStorage.preview(isolated, Arrays.asList(uri), Arrays.asList(raw)));
            assertEquals(2, calls[0]);
        } finally { assertTrue(preferences.edit().putString(key, previous).commit()); }
    }

    @Test public void localTargetsDecodeOnlyUrisReserveNamesAndRejectInvalidLocations() throws Exception {
        org.junit.rules.TemporaryFolder sandbox = new org.junit.rules.TemporaryFolder(app.getCacheDir());
        sandbox.create();
        try {
            File dir = sandbox.newFolder("test %2F #");
            String path = dir.getAbsolutePath();
            String uri = Uri.fromFile(dir).toString();
            Uri first = SpectrogramStorage.createTarget(app, path, "Series.aswf");
            assertEquals(Uri.fromFile(new File(dir, "Series.aswf")), first);
            try (FileOutputStream stream = new FileOutputStream(new File(first.getPath()))) { stream.write(42); }
            Uri second = SpectrogramStorage.createTarget(app, uri, "series.ASWF");
            assertEquals(Uri.fromFile(new File(dir, "series (2).ASWF")), second);
            SpectrogramStorage.discardEmpty(app, first);
            SpectrogramStorage.discardEmpty(app, second);
            try (FileInputStream in = new FileInputStream(new File(first.getPath()))) {
                assertEquals(42, in.read());
                assertEquals(-1, in.read());
            }
            assertFalse(new File(second.getPath()).exists());
            assertThrows(IOException.class, () -> SpectrogramStorage.createTarget(app, path, "../escape.aswf"));
            assertFalse(new File(sandbox.getRoot(), "escape.aswf").exists());
            for (String invalid : new String[]{null, "relative", "file:relative", "file://",
                    Uri.fromFile(dir).buildUpon().authority("remote").build().toString(), path + "/missing"}) {
                assertThrows(IOException.class, () -> SpectrogramStorage.createTarget(app, invalid, "bad.aswf"));
            }
            assertArrayEquals(new String[]{"Series.aswf"}, dir.list());
        } finally { sandbox.delete(); }
    }

    private void changedDuringCleanup(boolean replacement) throws Exception {
        try (SlowPublication copy = new SlowPublication(app, part(), device)) {
            File source = copy.source;
            long modified = source.lastModified();
            SpectrogramStorage.release(source);
            copy.awaitRead();
            byte[] changed = copy.original.clone();
            changed[changed.length - 1] ^= 1;
            if (replacement) {
                File next = File.createTempFile("replacement-", ".aswf", source.getParentFile());
                try {
                    java.nio.file.Files.write(next.toPath(), changed);
                    assertTrue(next.setLastModified(modified));
                    assertTrue(next.renameTo(source));
                } finally { if (next.exists()) assertTrue(next.delete()); }
            } else {
                java.nio.file.Files.write(source.toPath(), changed);
                assertTrue(source.setLastModified(modified));
            }
            copy.resume();
            await(() -> !source.exists() || copy.pending.contains(source.getName()));
            assertTrue("slow verification deleted different private bytes", source.isFile());
            assertArrayEquals(changed, java.nio.file.Files.readAllBytes(source.toPath()));
            assertEquals(-1L, copy.pending.getLong(source.getName(), 0));
            assertTrue(SpectrogramCatalog.localFiles(app).contains(source));
            copy.assertOriginal();
        }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 26)
    @Test public void sameSizeReplacementDuringSafVerificationCannotBeDeletedByOldReceipt() throws Exception {
        changedDuringCleanup(true);
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 26)
    @Test public void privateWriteDuringSafVerificationPreservesBothVersionsForRetry() throws Exception {
        changedDuringCleanup(false);
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 26)
    @Test public void replacedReceiptDuringSafRestoreRejectsStaleBytesAndLoadsCurrentCopy() throws Exception {
        try (SlowPublication copy = new SlowPublication(app, part(), device)) {
            File source = copy.source;
            assertTrue(source.delete());
            File newer = part(device, 7);
            byte[] current = java.nio.file.Files.readAllBytes(newer.toPath());
            java.util.concurrent.FutureTask<Void> restore = new java.util.concurrent.FutureTask<>(() -> {
                SpectrogramStorage.materialize(app, source, new CancellationToken());
                return null;
            });
            new Thread(restore, "Restore old receipt").start();
            try {
                copy.awaitRead();
                copy.record(Uri.fromFile(newer), current);
            } finally { copy.resume(); }
            java.util.concurrent.ExecutionException failure = assertThrows(java.util.concurrent.ExecutionException.class,
                    () -> restore.get(10, java.util.concurrent.TimeUnit.SECONDS));
            assertTrue(failure.getCause() instanceof IOException);
            assertFalse("obsolete document became the private copy", source.exists());
            assertTrue(SpectrogramStorage.hasReceipt(app, source));
            SpectrogramStorage.materialize(app, source, new CancellationToken());
            assertArrayEquals(current, java.nio.file.Files.readAllBytes(source.toPath()));
            copy.assertOriginal();
        }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 26)
    @Test public void readerArrivingDuringSafVerificationDefersCleanupUntilItsLeaseCloses() throws Exception {
        try (SlowPublication copy = new SlowPublication(app, part(), device);
             SlowPublication next = new SlowPublication(app, part(), device)) {
            SpectrogramStorage.release(copy.source);
            copy.awaitRead();
            // The serial cleanup queue cannot reach the second provider until it has decided
            // whether the first file can be deleted.
            SpectrogramStorage.release(next.source);
            try (SpectrogramStorage.ReadLease lease = new SpectrogramStorage.ReadLease(Arrays.asList(copy.source))) {
                copy.resume();
                next.awaitRead();
                assertArrayEquals(copy.original, java.nio.file.Files.readAllBytes(copy.source.toPath()));
                assertTrue(SpectrogramStorage.hasReceipt(app, copy.source));
                lease.restore(app, new CancellationToken());
                assertTrue(SpectrogramRecovery.sameDevice(copy.source, device));
            }
            next.resume();
            await(() -> !next.source.exists() && !copy.source.exists());
            assertTrue(SpectrogramStorage.hasReceipt(app, copy.source));
            copy.assertOriginal();
            next.assertOriginal();
        }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 26)
    @Test public void missingPrivateFileDuringVerificationDoesNotQueueAPhantomRetry() throws Exception {
        try (SlowPublication copy = new SlowPublication(app, part(), device);
             SlowPublication next = new SlowPublication(app, part(), device)) {
            SpectrogramStorage.release(copy.source);
            copy.awaitRead();
            SpectrogramStorage.release(next.source);
            assertTrue(copy.source.delete());
            copy.resume();
            next.awaitRead();
            next.resume();
            await(() -> !next.source.exists());
            assertFalse(copy.pending.contains(copy.source.getName()));
            assertTrue(SpectrogramStorage.hasReceipt(app, copy.source));
            SpectrogramStorage.materialize(app, copy.source, new CancellationToken());
            assertArrayEquals(copy.original, java.nio.file.Files.readAllBytes(copy.source.toPath()));
            copy.assertOriginal();
        }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 26)
    @Test public void failedOldVerificationCannotReplaceNewReceiptOrInterruptedStatus() throws Exception {
        for (boolean queued : new boolean[]{true, false}) {
            try (SlowPublication copy = new SlowPublication(app, part(), device);
                 SlowPublication next = new SlowPublication(app, part(), device)) {
                File source = copy.source;
                String name = source.getName();
                SpectrogramStorage.release(source);
                copy.awaitRead();
                SpectrogramStorage.release(next.source);
                try (OutputStream out = app.getContentResolver().openOutputStream(copy.document.getUri(), "wt")) {
                    assertNotNull(out);
                    out.write(42);
                }
                if (queued) {
                    SpectrogramStorage.retainInterrupted(app, source, null);
                } else {
                    copy.record(next.document.getUri(), next.original);
                }
                String expected = copy.saved.getString(name, null);
                copy.resume();
                next.awaitRead();
                assertEquals(expected, copy.saved.getString(name, null));
                assertEquals(queued ? -2L : 0L, copy.pending.getLong(name, 0));
                assertArrayEquals(copy.original, java.nio.file.Files.readAllBytes(source.toPath()));
                if (queued) assertTrue(SpectrogramStorage.interrupted(app).contains(source));
                next.resume();
                await(() -> !next.source.exists());
                next.assertOriginal();
            }
        }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 26)
    @Test public void simultaneousRestoresUseOnePrivateCopyAndLeaveNoStagingFiles() throws Exception {
        try (SlowPublication copy = new SlowPublication(app, part(), device)) {
            File dir = new File(app.getFilesDir(), "spectrogram-import");
            java.util.Set<String> before = new java.util.HashSet<>(Arrays.asList(dir.list()));
            assertTrue(copy.source.delete());
            java.util.concurrent.Callable<Void> load = () -> {
                SpectrogramStorage.materialize(app, copy.source, new CancellationToken());
                return null;
            };
            java.util.concurrent.FutureTask<Void> first = new java.util.concurrent.FutureTask<>(load);
            java.util.concurrent.FutureTask<Void> second = new java.util.concurrent.FutureTask<>(load);
            new Thread(first, "First ASWF restore").start();
            copy.awaitRead();
            new Thread(second, "Second ASWF restore").start();
            try {
                await(() -> dir.list().length == before.size() + 2);
            } finally { copy.resume(); }
            first.get(10, java.util.concurrent.TimeUnit.SECONDS);
            second.get(10, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(before, new java.util.HashSet<>(Arrays.asList(dir.list())));
            assertArrayEquals(copy.original, java.nio.file.Files.readAllBytes(copy.source.toPath()));
            assertTrue(SpectrogramStorage.hasReceipt(app, copy.source));
            copy.assertOriginal();
        }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 26)
    @Test public void unavailableSafDescriptorNeverBecomesAnEmptyFileOrACachedHeader() throws Exception {
        String prefix = "Run" + System.nanoTime();
        String name = prefix + "NullHandle.txt";
        DocumentFile tree = DocumentFile.fromTreeUri(app, SpectrogramTestDocuments.grant(app));
        assertNotNull(tree);
        DocumentFile file = tree.createFile("text/plain", name);
        assertNotNull(file);
        Uri uri = file.getUri();
        byte[] content = "FORMAT: 3\ncomment\n1700000000000\n0\n0\n0\nCity\nB3\n"
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        try {
            try (OutputStream out = app.getContentResolver().openOutputStream(uri)) {
                assertNotNull(out);
                out.write(content);
            }
            SpectrogramMetadataCache.Document entry = SpectrogramMetadataCache.stat(app, uri, null);
            assertNotNull(entry);
            assertTrue(entry.known());
            DocumentFile offline = tree.createFile("text/plain", prefix + "Offline.txt");
            assertNotNull(offline);
            try {
                assertNull(app.getContentResolver().openInputStream(uri));
                assertNull(SpectrogramMetadataCache.read(app, entry, null));
                SpectrogramMetadataCache.refresh(app, uri);
                assertTrue(SpectrogramMetadataCache.lookup(app, Arrays.asList(entry), false).isEmpty());
                assertEquals(1234L, SpectrogramStorage.describe(app, uri, name, 1234).time);
                assertThrows(IOException.class, () -> SpectrogramStorage.copy(app, uri, new CancellationToken(), n -> {}));
                SpectrogramStorage.discardEmpty(app, uri);
                assertTrue(file.exists());
            } finally { assertTrue(offline.delete()); }
            assertEquals(1700000000000L, SpectrogramStorage.describe(app, uri, name, 1234).time);
            SpectrogramMetadataCache.refresh(app, uri);
            assertEquals("City", SpectrogramMetadataCache.lookup(app, Arrays.asList(entry), false).get(entry.key).title);
            File restored = SpectrogramStorage.copy(app, uri, new CancellationToken(), n -> {});
            try { assertArrayEquals(content, java.nio.file.Files.readAllBytes(restored.toPath())); }
            finally { SpectrogramStorage.discard(restored); }
        } finally { assertTrue(file.delete()); }
    }

    @Test public void datedTxtWithoutATitleUsesHeaderNameButKeepsOriginalClockInPreviewAndConversion() throws Exception {
        String title = "Река-" + id;
        String raw = "Spectrogram-2026-11-28_17-48-04.txt";
        String output = title + "-2026-11-28_17-48-04.aswf";
        File file = File.createTempFile("title-", ".txt", app.getCacheDir());
        try {
            try (OutputStream out = new FileOutputStream(file)) {
                out.write(("FORMAT: 3\ncomment\n1700000000000\n0\n0\n0\n" + title + "\nB3\n")
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            Uri uri = Uri.fromFile(file);
            SpectrogramName described = SpectrogramStorage.describe(app, uri, raw, 1234L);
            assertEquals(title, described.title);
            assertEquals(SpectrogramName.parse(raw, 0).time, described.time);
            assertEquals(output, described.output());
            String named = "Named-2026-11-28_17-48-04.txt";
            assertEquals("Named", SpectrogramStorage.describe(app, uri, named, 1234L).title);
            assertEquals("ASWF", SpectrogramStorage.describe(app, uri, output, 0).type);
            assertEquals(Arrays.asList("Other.aswf", output), SpectrogramStorage.preview(app,
                    Arrays.asList(Uri.fromFile(new File(app.getCacheDir(), "Other.aswf")), uri),
                    Arrays.asList("Other.aswf", raw)));
            File target = SpectrogramStorage.newConversion(app, uri, raw, file, file);
            try {
                assertEquals(output, target.getName());
                assertFalse(SpectrogramStorage.nativeRecording(app, output));
            } finally { SpectrogramStorage.abandonConversion(app, target); }
        } finally { assertTrue(file.delete()); }
    }

    @Test public void changedPrivateRecordingOrSelfReferencingReceiptCannotAuthorizeCleanup() throws Exception {
        for (String reason : new String[]{"size", "contents", "self"}) {
            File source = part();
            String key = source.getName();
            android.content.SharedPreferences records = app.getSharedPreferences("published-aswf", 0);
            android.content.SharedPreferences pending = app.getSharedPreferences("pending-aswf", 0);
            File target = null;
            try {
                SpectrogramStorage.beginExport();
                long size = source.length();
                try {
                    target = publish(source, true);
                    await(() -> SpectrogramStorage.hasReceipt(app, source));
                    if (reason.equals("self")) {
                        JSONObject record = new JSONObject(records.getString(key, null));
                        record.put("uri", Uri.fromFile(source).toString());
                        assertTrue(records.edit().putString(key, record.toString()).commit());
                    } else try (RandomAccessFile update = new RandomAccessFile(source, "rw")) {
                        if (reason.equals("size")) update.setLength(size + 1);
                        else {
                            int first = update.readUnsignedByte();
                            update.seek(0);
                            update.writeByte(first ^ 1);
                        }
                    }
                } finally { SpectrogramStorage.endExport(); }
                await(() -> pending.contains(key));
                assertEquals(reason, -1, pending.getLong(key, 0));
                assertFalse(SpectrogramStorage.hasReceipt(app, source));
                assertEquals(reason, reason.equals("size") ? size + 1 : size, source.length());
                assertEquals(size, target.length());
                try (aswf8.AswfReader reader = aswf8.AswfReader.open(target.getPath())) {
                    assertArrayEquals(new long[]{1, 2, 3}, reader.readRow(0).counts);
                }
            } finally { if (target != null) assertTrue(target.delete()); }
        }
    }

    @Test public void outdatedCleanupRequestCannotDeleteANewPublicationOrPendingRetry() throws Exception {
        File source = part();
        String key = source.getName();
        android.content.SharedPreferences saved = app.getSharedPreferences("published-aswf", 0);
        android.content.SharedPreferences pending = app.getSharedPreferences("pending-aswf", 0);
        File document = publish(source, true);
        try {
            await(() -> !source.exists() && SpectrogramStorage.hasReceipt(app, source));
            SpectrogramStorage.materialize(app, source, new CancellationToken());
            String current = saved.getString(key, null);
            assertNotNull(current);
            String old = new JSONObject(current).put("uri", "content://test/old").toString();
            android.system.StructStat verified = android.system.Os.stat(source.getPath());
            AtomSpectraSpectrogramData.instance.discardUnusedCopy(source, old, verified);
            assertTrue(source.isFile());
            assertTrue(pending.edit().putLong(key, 1).commit());
            AtomSpectraSpectrogramData.instance.discardUnusedCopy(source, current, verified);
            assertTrue(source.isFile());
            assertEquals(1, pending.getLong(key, 0));
            assertEquals(current, saved.getString(key, null));
            assertTrue(pending.edit().remove(key).commit());
            AtomSpectraSpectrogramData showing = new AtomSpectraSpectrogramData();
            showing.addWindowSegment(null, 0, 0);
            showing.addWindowSegment(Uri.fromFile(source), 8, 0);
            assertTrue(showing.usesFile(source));
            showing.discardUnusedCopy(source, current, verified);
            assertTrue(source.isFile());
            assertEquals(verified.st_ino, android.system.Os.stat(source.getPath()).st_ino);
            showing.clear();
            assertFalse(showing.usesFile(source));
            AtomSpectraSpectrogramData.instance.discardUnusedCopy(source, current, verified);
            assertFalse(source.exists());
            assertTrue(document.isFile());
            assertEquals(current, saved.getString(key, null));
        } finally { assertTrue(document.delete()); }
    }

    private File part() throws Exception { return part(device); }

    private File part(String detector) throws Exception {
        return part(detector, 3);
    }

    private File part(String detector, int third) throws Exception {
        File file = SpectrogramStorage.newRecording(app);
        parts.add(file);
        JSONObject meta = new JSONObject().put("source", "native").put("kind", "segment")
                .put("base_us", "0").put("calibration", new JSONArray().put(0).put(1))
                .put("original", new JSONObject().put("device_id", detector));
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(
                file.getPath(), meta, 3, new long[]{0, 0, 0})) {
            writer.write(new long[]{1, 2, third}, 1000000);
            writer.complete();
        }
        SpectrogramCatalog.register(app, file, id);
        return file;
    }

    private File publish(File source, boolean intact) throws Exception {
        File target = File.createTempFile("published-", ".aswf", app.getCacheDir());
        if (intact) {
            try (FileInputStream in = new FileInputStream(source);
                 FileOutputStream out = new FileOutputStream(target)) {
                byte[] buffer = new byte[8192];
                int n;
                while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
            }
        }
        SpectrogramStorage.bind(app, source, Uri.fromFile(target));
        SpectrogramStorage.publishLater(app, source, 1);
        return target;
    }

    private interface Condition { boolean ready(); }
    private static void await(Condition condition) throws Exception {
        long end = SystemClock.elapsedRealtime() + 10000;
        while (!condition.ready() && SystemClock.elapsedRealtime() < end) Thread.sleep(25);
        assertTrue(condition.ready());
    }

    @Test public void resumeRestoresEveryPartButNeverReplacesChangedDocument() throws Exception {
        File first = part(), last = part();
        File document, tail;
        SpectrogramStorage.beginExport();
        try {
            document = publish(first, true);
            tail = publish(last, true);
            await(() -> SpectrogramCatalog.resumable(app, device).contains(last));
            assertTrue(first.isFile() && last.isFile());
            assertTrue(SpectrogramCatalog.lastSeries(app, first).isEmpty());
            assertFalse(SpectrogramCatalog.resumable(app, "another").contains(last));
        } finally { SpectrogramStorage.endExport(); }
        await(() -> !first.exists() && !last.exists());
        java.util.concurrent.LinkedBlockingQueue<java.util.List<File>> scans = new java.util.concurrent.LinkedBlockingQueue<>();
        SpectrogramStorage.scanForResume(app, device, scans::add);
        assertEquals(Arrays.asList(last), scans.poll(10, java.util.concurrent.TimeUnit.SECONDS));
        SpectrogramStorage.scanForResume(app, null, scans::add);
        assertTrue(scans.poll(10, java.util.concurrent.TimeUnit.SECONDS).isEmpty());
        assertEquals(Arrays.asList(last), SpectrogramCatalog.resumable(app, device));
        assertFalse(SpectrogramCatalog.localFiles(app).contains(last));
        android.content.SharedPreferences records = app.getSharedPreferences("published-aswf", 0);
        String proof = records.getString(last.getName(), null);
        assertNotNull(proof);
        try {
            for (String damaged : new String[]{"{", "{}", new JSONObject(proof).put("size", -1).toString()}) {
                assertTrue(records.edit().putString(last.getName(), damaged).commit());
                assertFalse(SpectrogramStorage.canResume(app, Arrays.asList(first, last), device));
                assertThrows(IOException.class, () -> SpectrogramStorage.materialize(app, last, new CancellationToken()));
                assertFalse(last.exists());
            }
        } finally { assertTrue(records.edit().putString(last.getName(), proof).commit()); }
        try (SpectrogramStorage.ReadLease lease = new SpectrogramStorage.ReadLease(
                SpectrogramCatalog.lastSeries(app, last))) {
            lease.restore(app, new CancellationToken());
            assertTrue(first.isFile() && last.isFile());
            assertTrue(SpectrogramRecovery.sameDevice(last, device));
        }
        await(() -> !first.exists() && !last.exists());
        try (RandomAccessFile changed = new RandomAccessFile(tail, "rw")) {
            changed.writeByte(0);
        }
        try {
            SpectrogramStorage.materialize(app, last, new CancellationToken());
            fail("Changed document was accepted");
        } catch (IOException expected) {
            assertFalse(last.exists());
            try (FileInputStream in = new FileInputStream(tail)) { assertEquals(0, in.read()); }
        }
        assertTrue(document.delete());
        assertTrue(SpectrogramCatalog.resumable(app, device).isEmpty());
        assertTrue(tail.delete());
    }

    @Test public void failedVerificationAndLegacyFlagNeverAuthorizeDeletion() throws Exception {
        File source = part();
        File target = publish(source, false);
        await(() -> SpectrogramCatalog.resumable(app, device).contains(source));
        assertFalse(SpectrogramStorage.hasReceipt(app, source));
        assertTrue(app.getSharedPreferences("pending-aswf", 0).contains(source.getName()));
        SpectrogramStorage.release(source);
        assertTrue(SpectrogramCatalog.localFiles(app).contains(source));
        assertTrue(target.delete());
        File old = part();
        assertTrue(app.getSharedPreferences("published-aswf", 0).edit().putBoolean(old.getName(), true).commit());
        SpectrogramStorage.release(old);
        assertFalse(SpectrogramStorage.hasReceipt(app, old));
        assertTrue(SpectrogramCatalog.localFiles(app).contains(old));
    }

    @Test public void initialResumeWindowRejectsAReplacedPartEvenAtTheSameLengthInRows() throws Exception {
        checkChangedResumeWindow(false);
    }

    @Test public void initialResumeWindowRefusesAddedRowsAfterPreflightOnTheSameDevice() throws Exception {
        checkChangedResumeWindow(true);
    }

    private void checkChangedResumeWindow(boolean grow) throws Exception {
        File first = part();
        File tail = part();
        File other = part(grow ? device : device + "-other");
        if (grow) {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.resume(other.getPath())) {
                writer.write(new long[]{9, 3, 5}, 1500000);
                writer.complete();
            }
        }
        byte[] replacement = java.nio.file.Files.readAllBytes(other.toPath());
        java.util.concurrent.atomic.AtomicBoolean changed = new java.util.concurrent.atomic.AtomicBoolean();
        // Loading the tail happens after the earlier header was checked and before
        // the initial page reopens the earlier file to read its actual rows.
        java.util.List<File> ordered = new java.util.ArrayList<File>(Arrays.asList(first, tail)) {
            @Override public File get(int i) {
                if (i == 1 && changed.compareAndSet(false, true)) {
                    try { java.nio.file.Files.write(first.toPath(), replacement); }
                    catch (IOException e) { throw new AssertionError(e); }
                }
                return super.get(i);
            }
        };
        assertThrows(IOException.class, () -> AtomSpectraSpectrogramData.prepareResume(
                app, ordered, id, device, null));
        assertTrue(changed.get());
        assertArrayEquals(replacement, java.nio.file.Files.readAllBytes(first.toPath()));
        assertTrue(SpectrogramRecovery.sameDevice(tail, device));
    }

    @Test public void preparingAGapRefusesAForeignTailBeforeReplacingTheView() throws Exception {
        File first = part();
        File tail = part(device + "-other");
        AtomSpectraSpectrogramData model = new AtomSpectraSpectrogramData();
        assertThrows(IOException.class, () -> model.resumePart(app, tail, device, 1, id));
        assertNull(model.archive());
        assertEquals(Arrays.asList(first, tail), SpectrogramCatalog.files(app, id));
    }

    @Test public void preparingAResumeRefusesAForeignEarlierPartAndPreservesTheStage() throws Exception {
        File first = part(device + "-other");
        File tail = part();
        File stage = SpectrogramRecovery.recoverCopy(app, tail);
        try {
            byte[] before = java.nio.file.Files.readAllBytes(stage.toPath());
            assertThrows(IOException.class, () -> AtomSpectraSpectrogramData.prepareResume(
                    app, Arrays.asList(first, tail), id, device, stage));
            assertEquals(Arrays.asList(first, tail), SpectrogramCatalog.files(app, id));
            assertArrayEquals(before, java.nio.file.Files.readAllBytes(stage.toPath()));
        } finally { SpectrogramStorage.abandonRecovery(app, stage); }
    }

    @Test public void disappearedSeriesAfterListingCannotPublishAnOrphanedTail() throws Exception {
        File original = part();
        File stage = SpectrogramRecovery.recoverCopy(app, original);
        File destination = SpectrogramCatalog.recoveryTarget(app, stage);
        byte[] before = java.nio.file.Files.readAllBytes(stage.toPath());
        byte[] originalBytes = java.nio.file.Files.readAllBytes(original.toPath());
        android.content.SharedPreferences records = app.getSharedPreferences("aswf-series", 0);
        String entry = records.getString(id, null);
        assertNotNull(entry);
        java.util.concurrent.atomic.AtomicBoolean remove = new java.util.concurrent.atomic.AtomicBoolean(true);
        Context racing = new android.content.ContextWrapper(app) {
            @Override public android.content.SharedPreferences getSharedPreferences(String name, int mode) {
                if (!"aswf-series".equals(name)) return super.getSharedPreferences(name, mode);
                return (android.content.SharedPreferences) java.lang.reflect.Proxy.newProxyInstance(getClassLoader(),
                        new Class<?>[]{android.content.SharedPreferences.class}, (proxy, method, args) -> {
                            Object result = method.invoke(records, args);
                            if ("getString".equals(method.getName()) && id.equals(args[0])
                                    && remove.compareAndSet(true, false))
                                assertTrue(records.edit().remove(id).commit());
                            return result;
                        });
            }
        };
        try {
            assertTrue(SpectrogramCatalog.lastSeries(racing, original).isEmpty());
            assertFalse(remove.get());
            assertTrue(records.edit().putString(id, entry).commit());
            remove.set(true);
            IOException mismatch = assertThrows(IOException.class, () -> SpectrogramCatalog.replaceTail(
                    racing, id, java.util.Collections.singletonList(original), stage));
            assertEquals("ASWF history changed", mismatch.getMessage());
            assertFalse(remove.get());
            assertFalse(records.contains(id));
            assertFalse(destination.exists());
            assertArrayEquals(before, java.nio.file.Files.readAllBytes(stage.toPath()));
            assertArrayEquals(originalBytes, java.nio.file.Files.readAllBytes(original.toPath()));
        } finally {
            SpectrogramStorage.abandonRecovery(app, stage);
        }
    }

    @Test public void resumeRejectsStaleOrderOrChangedRowsWithoutPublishingTheStagedTail() throws Exception {
        File first = part();
        File tail = part();
        java.util.List<File> order = Arrays.asList(first, tail);
        File stage = SpectrogramRecovery.recoverCopy(app, tail);
        File destination = SpectrogramCatalog.recoveryTarget(app, stage);
        byte[] before = java.nio.file.Files.readAllBytes(stage.toPath());
        try {
            AtomSpectraSpectrogramData.ResumePage prepared = AtomSpectraSpectrogramData.prepareResume(
                    app, order, id, device, stage);
            assertEquals(2, prepared.history.total);
            assertEquals(destination, prepared.history.tail().file);
            assertEquals(Uri.fromFile(destination), prepared.page.takeSnapshot()
                    .resolveExportRanges(1, 0, 1, 0).get(0).spectrogramFileName);
            assertFalse(destination.exists());
            AtomSpectraSpectrogramData model = new AtomSpectraSpectrogramData();
            assertThrows(IOException.class, () -> model.resumePart(app, first, device, 1, id));
            assertThrows(IOException.class, () -> model.resumePart(app, tail, device, 2, id));
            assertNull(model.archive());
            assertEquals(order, SpectrogramCatalog.files(app, id));
            File newest = part();
            assertThrows(IOException.class, () -> SpectrogramCatalog.replaceTail(app, id, order, stage));
            assertTrue(SpectrogramCatalog.lastSeries(app, tail).isEmpty());
            assertEquals(Arrays.asList(first, tail, newest), SpectrogramCatalog.lastSeries(app, newest));
            assertArrayEquals(before, java.nio.file.Files.readAllBytes(stage.toPath()));
            assertFalse(destination.exists());
            assertFalse(SpectrogramCatalog.alreadyRecovered(app, tail));
        } finally {
            if (stage.exists()) assertTrue(stage.delete());
        }
    }

    @Test public void activeModelKeepsVerifiedFileUntilClosed() throws Exception {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        model.clear();
        File file = part();
        model.resumePart(app, file, device, 1, id);
        File target = publish(file, true);
        try {
            await(() -> SpectrogramCatalog.resumable(app, device).contains(file));
            assertTrue(model.usesFile(file));
            assertTrue(file.isFile());
        } finally { model.clear(); }
        await(() -> !file.exists());
        assertTrue(target.delete());
    }

    @Test public void replacedDocumentBeforeReleaseMakesLocalFileVisibleAndRetryable() throws Exception {
        File file = part();
        File target;
        SpectrogramStorage.beginExport();
        try {
            target = publish(file, true);
            await(() -> SpectrogramCatalog.resumable(app, device).contains(file));
            assertTrue(SpectrogramStorage.hasReceipt(app, file));
            try (RandomAccessFile changed = new RandomAccessFile(target, "rw")) { changed.writeByte(0); }
        } finally { SpectrogramStorage.endExport(); }
        await(() -> SpectrogramCatalog.localFiles(app).contains(file));
        assertTrue(app.getSharedPreferences("pending-aswf", 0).contains(file.getName()));
        assertTrue(SpectrogramRecovery.sameDevice(file, device));
        try (FileInputStream in = new FileInputStream(target)) { assertEquals(0, in.read()); }
        assertTrue(target.delete());
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void releasingImportCopyRemovesOnlyItsOwnStagingFile() throws Exception {
        String prefix = "Run" + (System.nanoTime() & Long.MAX_VALUE);
        Uri tree = SpectrogramTestDocuments.grant(app);
        Uri source = SpectrogramStorage.createTarget(app, tree.toString(), prefix + "Import.txt");
        byte[] content = ("FORMAT: 3\ncomment\n1700000000000\n0\n0\n0\nCity\nB3\n")
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        File foreign = new File(app.getCacheDir(), "view-foreign-" + id + ".bin");
        File local = new File(app.getFilesDir(), "spectrogram-import/keep-" + id + ".bin");
        File staged = null;
        try {
            try (OutputStream out = app.getContentResolver().openOutputStream(source)) {
                assertNotNull(out);
                out.write(content);
            }
            staged = SpectrogramStorage.copy(app, source, new CancellationToken(), n -> {});
            assertEquals("spectrogram-import", staged.getParentFile().getName());
            assertArrayEquals(content, java.nio.file.Files.readAllBytes(staged.toPath()));
            byte[] kept = {7, 8, 9};
            try (FileOutputStream out = new FileOutputStream(foreign)) { out.write(kept); }
            assertTrue(local.createNewFile());
            try (FileOutputStream out = new FileOutputStream(local)) { out.write(kept); }
            SpectrogramStorage.release(staged);
            assertFalse("Released import staging file must be removed", staged.exists());
            SpectrogramStorage.release(foreign);
            assertArrayEquals("Cleanup must not remove a same-named file outside the import directory",
                    kept, java.nio.file.Files.readAllBytes(foreign.toPath()));
            SpectrogramStorage.release(local);
            assertArrayEquals("Cleanup must not remove a non-staging file from the import directory",
                    kept, java.nio.file.Files.readAllBytes(local.toPath()));
            try (java.io.InputStream in = app.getContentResolver().openInputStream(source)) {
                assertNotNull(in);
                java.io.ByteArrayOutputStream after = new java.io.ByteArrayOutputStream();
                byte[] buffer = new byte[256];
                int n;
                while ((n = in.read(buffer)) != -1) after.write(buffer, 0, n);
                assertArrayEquals("Import cleanup must keep the SAF source intact", content, after.toByteArray());
            }
        } finally {
            if (staged != null) SpectrogramStorage.discard(staged);
            if (foreign.exists()) assertTrue(foreign.delete());
            if (local.exists()) assertTrue(local.delete());
            DocumentFile document = DocumentFile.fromSingleUri(app, source);
            if (document != null && document.exists()) assertTrue(document.delete());
        }
    }

    @Test public void twoConcurrentExportsRetainPublishedCopyUntilLastLeaseEnds() throws Exception {
        File source = part();
        File target = null;
        SpectrogramStorage.ReadLease lease = null;
        boolean exportActive = true;
        SpectrogramStorage.beginExport();
        try {
            lease = new SpectrogramStorage.ReadLease(Arrays.asList(source));
            target = publish(source, true);
            await(() -> SpectrogramCatalog.resumable(app, device).contains(source));
            assertTrue(SpectrogramStorage.hasReceipt(app, source));
            byte[] publishedBytes = java.nio.file.Files.readAllBytes(source.toPath());
            lease.close();
            assertTrue("The file must stay while the second export is active", source.isFile());
            assertArrayEquals(publishedBytes, java.nio.file.Files.readAllBytes(source.toPath()));
            assertTrue("Receipt must stay while a retired copy is still pinned",
                    SpectrogramStorage.hasReceipt(app, source));
            exportActive = false;
            SpectrogramStorage.endExport();
            await(() -> !source.exists());
            assertArrayEquals("Published copy must remain intact after local cleanup",
                    publishedBytes, java.nio.file.Files.readAllBytes(target.toPath()));
        } finally {
            if (lease != null) lease.close();
            if (exportActive) SpectrogramStorage.endExport();
            if (target != null && target.exists()) assertTrue(target.delete());
        }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void cleanupOfMovedPlaceholderPreservesNewDocumentAtSameUri() throws Exception {
        Uri tree = SpectrogramTestDocuments.grant(app);
        String base = "Run" + System.nanoTime() + "SwapDuringCleanup";
        Uri target = SpectrogramStorage.createTarget(app, tree.toString(), base + ".aswf");
        DocumentFile original = DocumentFile.fromSingleUri(app,
                android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, base + ".txt"));
        DocumentFile replacement = DocumentFile.fromSingleUri(app, target);
        try {
            SpectrogramStorage.discardEmpty(app, target);
            assertTrue("The provider moved the open placeholder", original.exists());
            assertEquals(0, original.length());
            assertTrue("The new owner must keep the original URI", replacement.exists());
            try (java.io.InputStream in = app.getContentResolver().openInputStream(target)) {
                assertEquals(42, in.read());
                assertEquals(-1, in.read());
            }
        } finally {
            if (replacement.exists()) assertTrue(replacement.delete());
            if (original.exists()) assertTrue(original.delete());
        }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void refusedPlaceholderDeletionReleasesLockAndRetriesExactlyOnce() throws Exception {
        Uri tree = SpectrogramTestDocuments.grant(app);
        String base = "Run" + System.nanoTime() + "RetryDelete";
        Uri target = SpectrogramStorage.createTarget(app, tree.toString(), base + ".aswf");
        DocumentFile placeholder = DocumentFile.fromSingleUri(app, target);
        DocumentFile witness = DocumentFile.fromSingleUri(app,
                android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, base + ".txt"));
        try {
            assertFalse(witness.exists());
            SpectrogramStorage.discardEmpty(app, target);
            assertTrue(witness.exists());
            assertTrue(placeholder.exists());
            assertEquals(0, placeholder.length());
            SpectrogramStorage.discardEmpty(app, target);
            assertFalse(placeholder.exists());
            assertTrue(witness.exists());
        } finally {
            if (placeholder.exists()) placeholder.delete();
            if (witness.exists()) assertTrue(witness.delete());
        }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void cleanupOpensProviderReadersBeforeTakingExclusiveLock() throws Exception {
        Uri tree = SpectrogramTestDocuments.grant(app);
        Uri target = SpectrogramStorage.createTarget(app, tree.toString(),
                "Run" + System.nanoTime() + "UnlockedRead.aswf");
        DocumentFile placeholder = DocumentFile.fromSingleUri(app, target);
        try {
            assertTrue(placeholder.exists());
            SpectrogramStorage.discardEmpty(app, target);
            assertFalse(placeholder.exists());
        } finally {
            if (placeholder.exists()) assertTrue(placeholder.delete());
        }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void discardEmptyKeepsSafDocumentFilledAfterEmptySnapshotAndIgnoresMissingDocument() throws Exception {
        long stamp = System.nanoTime() & Long.MAX_VALUE;
        Uri tree = SpectrogramTestDocuments.grant(app);
        Uri target = SpectrogramStorage.createTarget(app, tree.toString(),
                "Run" + stamp + "StreamCleanup-" + stamp + ".aswf");
        Uri missing = android.provider.DocumentsContract.buildDocumentUriUsingTree(
                tree, "Run" + stamp + "Missing-" + stamp + ".aswf");
        try {
            DocumentFile created = DocumentFile.fromSingleUri(app, target);
            assertNotNull(created);
            assertEquals(0L, created.length());
            SpectrogramStorage.discardEmpty(app, target);
            assertEquals("A document filled after the empty snapshot must survive cleanup", 1L, created.length());
            try (java.io.InputStream in = app.getContentResolver().openInputStream(target)) {
                assertNotNull(in);
                assertEquals(42, in.read());
            }
            SpectrogramStorage.discardEmpty(app, missing);
            assertFalse(DocumentFile.fromSingleUri(app, missing).exists());
            assertEquals(1L, created.length());
        } finally {
            DocumentFile document = DocumentFile.fromSingleUri(app, target);
            if (document != null && document.exists()) assertTrue(document.delete());
        }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void lockedEmptySafCandidateIsPreservedAndDeletesOnlyAfterRetry() throws Exception {
        Uri tree = SpectrogramTestDocuments.grant(app);
        long stamp = System.nanoTime() & Long.MAX_VALUE;
        String base = "Run" + stamp + "LockedEmptySequential-" + stamp;
        Uri witness = SpectrogramStorage.createTarget(app, tree.toString(), base + ".txt");
        Uri target = null;
        try {
            target = SpectrogramStorage.createTarget(app, tree.toString(), base + ".aswf");
            DocumentFile placeholder = DocumentFile.fromSingleUri(app, target);
            assertNotNull(placeholder);
            assertTrue(placeholder.exists());
            assertEquals(0L, placeholder.length());
            android.os.ParcelFileDescriptor fd = app.getContentResolver().openFileDescriptor(target, "wa");
            assertNotNull(fd);
            try (android.os.ParcelFileDescriptor.AutoCloseOutputStream holder =
                         new android.os.ParcelFileDescriptor.AutoCloseOutputStream(fd);
                 java.nio.channels.FileLock lock = holder.getChannel().tryLock(1L << 62, 1, false)) {
                assertNotNull("The fixture must allow an independent writer lock", lock);
                SpectrogramStorage.discardEmpty(app, target);
                assertTrue("A locked empty candidate must survive rejected cleanup", placeholder.exists());
                assertEquals(0L, placeholder.length());
            }
            SpectrogramStorage.discardEmpty(app, target);
            assertFalse("Retry after lock release must remove the unchanged empty document", placeholder.exists());
        } finally {
            for (Uri uri : new Uri[]{target, witness}) {
                if (uri == null) continue;
                DocumentFile document = DocumentFile.fromSingleUri(app, uri);
                if (document != null && document.exists()) assertTrue(document.delete());
            }
        }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void safCleanupRejectsUnverifiableOrChangedCandidatesAndRetryKeepsData() throws Exception {
        Uri tree = SpectrogramTestDocuments.grant(app);
        long stamp = System.nanoTime() & Long.MAX_VALUE;
        String snapshotBase = "Run" + stamp + "LockedEmptySnapshot-" + stamp;
        Uri witness = null;
        Uri snapshot = null;
        Uri unknown = null;
        Uri race = null;
        try {
            witness = SpectrogramStorage.createTarget(app, tree.toString(), snapshotBase + ".txt");
            snapshot = SpectrogramStorage.createTarget(app, tree.toString(), snapshotBase + ".aswf");
            DocumentFile snapshotDocument = DocumentFile.fromSingleUri(app, snapshot);
            assertNotNull(snapshotDocument);
            assertTrue(snapshotDocument.exists());
            SpectrogramStorage.discardEmpty(app, snapshot);
            assertTrue("A reader snapshot with a different inode must not authorize deletion", snapshotDocument.exists());
            assertEquals(0L, snapshotDocument.length());

            unknown = SpectrogramStorage.createTarget(app, tree.toString(),
                    "Run" + stamp + "StreamPipeUnknown-" + stamp + ".aswf");
            DocumentFile unknownDocument = DocumentFile.fromSingleUri(app, unknown);
            assertNotNull(unknownDocument);
            assertTrue(unknownDocument.exists());
            SpectrogramStorage.discardEmpty(app, unknown);
            try (java.io.InputStream cleanup = app.getContentResolver().openInputStream(unknown)) {
                assertNotNull(cleanup);
                assertEquals(-1, cleanup.read());
            }
            assertTrue("Unknown provider metadata must not classify a candidate as empty", unknownDocument.exists());
            assertEquals(0L, unknownDocument.length());

            race = SpectrogramStorage.createTarget(app, tree.toString(),
                    "Run" + stamp + "StreamRace-" + stamp + ".aswf");
            DocumentFile raceDocument = DocumentFile.fromSingleUri(app, race);
            assertNotNull(raceDocument);
            assertEquals(0L, raceDocument.length());
            SpectrogramStorage.discardEmpty(app, race);
            assertTrue("A candidate filled before the writer lock must be preserved", raceDocument.exists());
            assertEquals(1L, raceDocument.length());
            SpectrogramStorage.discardEmpty(app, race);
            assertTrue("Retry must not delete a document that is no longer empty", raceDocument.exists());
            try (java.io.InputStream in = app.getContentResolver().openInputStream(race)) {
                assertNotNull(in);
                assertEquals(42, in.read());
                assertEquals(-1, in.read());
            }
        } finally {
            for (Uri uri : new Uri[]{race, unknown, snapshot, witness}) {
                if (uri == null) continue;
                DocumentFile document = DocumentFile.fromSingleUri(app, uri);
                if (document != null && document.exists()) assertTrue(document.delete());
            }
        }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void nonRegularWriterDescriptorPreservesEmptySafDocument() throws Exception {
        assertEmptySafPreserved("StreamPipe-");
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void refusedWriterDescriptorPreservesEmptySafDocument() throws Exception {
        assertEmptySafPreserved("StreamDenied-");
    }

    private void assertEmptySafPreserved(String fixture) throws Exception {
        Uri tree = SpectrogramTestDocuments.grant(app);
        long stamp = System.nanoTime() & Long.MAX_VALUE;
        Uri target = SpectrogramStorage.createTarget(app, tree.toString(),
                "Run" + stamp + fixture + stamp + ".aswf");
        DocumentFile candidate = DocumentFile.fromSingleUri(app, target);
        try {
            assertNotNull(candidate);
            assertTrue(candidate.exists());
            assertEquals(0L, candidate.length());
            SpectrogramStorage.discardEmpty(app, target);
            assertTrue(fixture + " cleanup must preserve the empty document", candidate.exists());
            assertEquals(0L, candidate.length());
            try (java.io.InputStream in = app.getContentResolver().openInputStream(target)) {
                assertNotNull(in);
                assertEquals(-1, in.read());
            }
        } finally {
            if (candidate != null && candidate.exists()) assertTrue(candidate.delete());
        }
    }

    @Test public void copyReadFailureDeletesOnlyItsOwnStagingAndPreservesForeignFiles() throws Exception {
        SpectrogramStorage.interrupted(app); // Keep startup cleanup away from the seeded staging files.
        org.junit.rules.TemporaryFolder sandbox = new org.junit.rules.TemporaryFolder(app.getCacheDir());
        sandbox.create();
        try {
            Context isolated = new android.content.ContextWrapper(app) {
                @Override public File getFilesDir() { return sandbox.getRoot(); }
            };
            File imports = sandbox.newFolder("spectrogram-import");
            File source = sandbox.newFolder("read-failure");
            File foreign = new File(imports, "view-foreign-" + id + ".bin");
            byte[] foreignBytes = new byte[70000];
            for (int i = 0; i < foreignBytes.length; i++) foreignBytes[i] = (byte) (i * 31 + 7);
            try (FileOutputStream out = new FileOutputStream(foreign)) { out.write(foreignBytes); }
            File unrelated = new File(imports, "keep-" + id + ".bin");
            byte[] unrelatedBytes = {11, 13, 17, 19};
            try (FileOutputStream out = new FileOutputStream(unrelated)) { out.write(unrelatedBytes); }
            String[] before = imports.list();
            assertNotNull(before);
            Arrays.sort(before);
            java.util.concurrent.atomic.AtomicInteger progressCalls = new java.util.concurrent.atomic.AtomicInteger();
            IOException failure = assertThrows(IOException.class, () -> SpectrogramStorage.copy(isolated, Uri.fromFile(source),
                    new CancellationToken(), total -> progressCalls.incrementAndGet()));
            assertTrue("Opening the directory as a source for reading must fail", failure instanceof java.io.FileNotFoundException);
            assertEquals("An unreadable source must not report progress", 0, progressCalls.get());
            String[] after = imports.list();
            assertNotNull(after);
            Arrays.sort(after);
            assertArrayEquals("Failed copy must delete only its own staging file", before, after);
            assertArrayEquals("Foreign staging must stay intact after a failed copy",
                    foreignBytes, java.nio.file.Files.readAllBytes(foreign.toPath()));
            assertArrayEquals("Unrelated import files must stay intact after a failed copy",
                    unrelatedBytes, java.nio.file.Files.readAllBytes(unrelated.toPath()));
            assertTrue("The unreadable source must not be removed", source.isDirectory());
            assertEquals(0, source.list().length);
        } finally { sandbox.delete(); }
    }

    @Test public void indexedDuplicatesAndSequenceGapsWarnAndPreserveSourceAndExport() throws Exception {
        File source = indexedFixture("warn-" + id, true);
        byte[] original = java.nio.file.Files.readAllBytes(source.toPath());
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        android.app.Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        try (androidx.test.core.app.ActivityScenario<AtomSpectraSpectrogram> screen =
                     androidx.test.core.app.ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            java.util.concurrent.atomic.AtomicReference<AtomSpectraSpectrogram> owner =
                    new java.util.concurrent.atomic.AtomicReference<>();
            screen.onActivity(owner::set);
            AtomSpectraSpectrogram host = owner.get();
            instrumentation.runOnMainSync(model::clear);
            final SpectrogramLoader loader = new SpectrogramLoader(host);
            final java.util.concurrent.CountDownLatch finished = new java.util.concurrent.CountDownLatch(1);
            final java.util.concurrent.atomic.AtomicBoolean succeeded =
                    new java.util.concurrent.atomic.AtomicBoolean();
            final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
            final Runnable done = () -> main.post(finished::countDown);
            boolean loaderFinished = false;
            try {
                instrumentation.runOnMainSync(() -> loader.openLocal(Arrays.asList(source),
                        () -> succeeded.set(true), done));
                assertTrue("Indexed import must finish", finished.await(30, java.util.concurrent.TimeUnit.SECONDS));
                loaderFinished = true;
                assertTrue("A file with duplicate identifiers and sequence gaps must load with warnings",
                        succeeded.get());
                SpectrogramArchive archive = model.archive();
                assertNotNull(archive);
                SpectrogramArchive.Part part = archive.tail();
                assertNotNull(part);
                assertEquals(source, part.file);
                assertTrue("Duplicate identifiers must trigger the duplicates warning", part.bounds.duplicates);
                assertTrue("Sequence gaps must trigger the gaps warning", part.bounds.gaps);
                assertTrue("Invalid row timing must trigger the bad-times warning", part.bounds.inconsistent);
                assertArrayEquals("Loading must leave the indexed source intact",
                        original, java.nio.file.Files.readAllBytes(source.toPath()));

                AtomSpectraSpectrogramData.Snapshot snapshot = model.takeSnapshot();
                assertEquals(3, snapshot.rowCount());
                assertEquals(Arrays.asList(1000L, 1000L, 3000L),
                        snapshot.getSegments().get(0).getTimestamps());
                java.util.List<AtomSpectraSpectrogramData.SegmentExportRange> ranges =
                        snapshot.resolveExportRanges(0, 0, 0, 2);
                assertEquals("All indexed rows must remain reachable for export", 1, ranges.size());
                AtomSpectraSpectrogramData.SegmentExportRange range = ranges.get(0);
                assertEquals(Uri.fromFile(source), range.spectrogramFileName);
                assertEquals(0L, range.fileFromDelta);
                assertEquals(2L, range.fileToDelta);
                java.util.List<long[]> exported = readExport(range);
                assertEquals(3, exported.size());
                assertArrayEquals(new long[]{1, 2, 3}, exported.get(0));
                assertArrayEquals(new long[]{1, 2, 3}, exported.get(1));
                assertArrayEquals(new long[]{7, 8, 9}, exported.get(2));
                SpectrogramRangeExporter.Sum sum = new SpectrogramRangeExporter.Sum();
                try (SpectrogramReader reader = new SpectrogramReader(source, range.version)) {
                    SpectrogramRangeExporter.sumAswf(reader, range.fileFromDelta, range.fileToDelta + 1,
                            sum, new CancellationToken(), () -> {});
                }
                assertArrayEquals("Retransmission contributes only once", new long[]{8, 10, 12}, sum.counts);
                assertEquals(2_000_000L, sum.micros);
                assertArrayEquals("Export reads must not rewrite the source",
                        original, java.nio.file.Files.readAllBytes(source.toPath()));

                instrumentation.runOnMainSync(model::clear);
                assertTrue("Releasing the model must keep the external source", source.isFile());
                assertArrayEquals(original, java.nio.file.Files.readAllBytes(source.toPath()));
            } finally {
                if (!loaderFinished) {
                    instrumentation.runOnMainSync(loader::cancel);
                    try {
                        finished.await(10, java.util.concurrent.TimeUnit.SECONDS);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                }
                instrumentation.runOnMainSync(model::clear);
                instrumentation.waitForIdleSync();
            }
        } finally {
            assertTrue("Temporary indexed source must be removed", !source.exists() || source.delete());
        }
    }

    @Test public void overlappingRecordingsPreserveCurrentModelAndExport() throws Exception {
        rejectedIndexedImport(false);
    }

    @Test public void conflictingDuplicateImportFailsWithoutChangingCurrentModelOrExport() throws Exception {
        rejectedIndexedImport(true);
    }

    private void rejectedIndexedImport(boolean conflictingIdentity) throws Exception {
        File current = indexedFixture("current-" + id, false);
        File duplicate = File.createTempFile("duplicate-" + id + "-", ".aswf", app.getCacheDir());
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        android.app.Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        try (androidx.test.core.app.ActivityScenario<AtomSpectraSpectrogram> screen =
                     androidx.test.core.app.ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            java.util.concurrent.atomic.AtomicReference<AtomSpectraSpectrogram> owner =
                    new java.util.concurrent.atomic.AtomicReference<>();
            screen.onActivity(owner::set);
            AtomSpectraSpectrogram host = owner.get();
            java.nio.file.Files.copy(current.toPath(), duplicate.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            if (conflictingIdentity) replaceRowSequence(duplicate, 1, 1);
            byte[] currentBytes = java.nio.file.Files.readAllBytes(current.toPath());
            byte[] duplicateBytes = java.nio.file.Files.readAllBytes(duplicate.toPath());
            SpectrogramLoader loader = null;
            boolean loaderFinished = true;
            final java.util.concurrent.CountDownLatch finished = new java.util.concurrent.CountDownLatch(1);
            final java.util.concurrent.atomic.AtomicBoolean succeeded =
                    new java.util.concurrent.atomic.AtomicBoolean();
            final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
            final Runnable done = () -> main.post(finished::countDown);
            try {
                SpectrogramArchive previousArchive = loadIndexedModel(current);
                String previousId = model.getRecordingId();
                AtomSpectraSpectrogramData.Snapshot before = model.takeSnapshot();
                java.util.List<AtomSpectraSpectrogramData.SegmentExportRange> previousExport =
                        before.resolveExportRanges(0, 0, 0, 2);
                assertEquals(1, previousExport.size());
                java.util.List<long[]> previousRows = readExport(previousExport.get(0));

                final SpectrogramLoader pending = new SpectrogramLoader(host);
                loader = pending;
                loaderFinished = false;
                instrumentation.runOnMainSync(() -> pending.openLocal(
                        conflictingIdentity ? Arrays.asList(duplicate) : Arrays.asList(current, duplicate),
                        () -> succeeded.set(true), done));
                assertTrue("Conflicting import must finish", finished.await(30, java.util.concurrent.TimeUnit.SECONDS));
                loaderFinished = true;
                assertFalse("A conflicting recording must be rejected", succeeded.get());
                assertEquals("Failed import must keep the current recording id",
                        previousId, model.getRecordingId());
                assertSame("Failed import must keep the current archive", previousArchive, model.archive());
                assertEquals(3, model.rowCount());
                assertTrue(model.usesFile(current));
                assertFalse(model.usesFile(duplicate));

                AtomSpectraSpectrogramData.Snapshot after = model.takeSnapshot();
                assertSame("Failed import must not invalidate the current snapshot", before, after);
                assertEquals(Arrays.asList(1000L, 2000L, 3000L),
                        after.getSegments().get(0).getTimestamps());
                java.util.List<AtomSpectraSpectrogramData.SegmentExportRange> currentExport =
                        after.resolveExportRanges(0, 0, 0, 2);
                assertEquals(1, currentExport.size());
                AtomSpectraSpectrogramData.SegmentExportRange exported = currentExport.get(0);
                assertEquals(Uri.fromFile(current), exported.spectrogramFileName);
                assertEquals(0L, exported.fileFromDelta);
                assertEquals(2L, exported.fileToDelta);
                java.util.List<long[]> currentRows = readExport(exported);
                assertEquals(previousRows.size(), currentRows.size());
                for (int i = 0; i < previousRows.size(); i++)
                    assertArrayEquals(previousRows.get(i), currentRows.get(i));
                assertArrayEquals("The current source must stay intact after the failed import",
                        currentBytes, java.nio.file.Files.readAllBytes(current.toPath()));
                assertArrayEquals("The rejected duplicate must stay intact",
                        duplicateBytes, java.nio.file.Files.readAllBytes(duplicate.toPath()));
            } finally {
                if (!loaderFinished) {
                    final SpectrogramLoader pending = loader;
                    instrumentation.runOnMainSync(pending::cancel);
                    try {
                        finished.await(10, java.util.concurrent.TimeUnit.SECONDS);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                }
                instrumentation.runOnMainSync(model::clear);
                instrumentation.waitForIdleSync();
            }
        } finally {
            boolean currentDeleted = !current.exists() || current.delete();
            boolean duplicateDeleted = !duplicate.exists() || duplicate.delete();
            assertTrue("Temporary indexed files must be removed", currentDeleted && duplicateDeleted);
        }
    }

    private SpectrogramArchive loadIndexedModel(File file) throws IOException {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        model.clear();
        SpectrogramArchive archive = new SpectrogramArchive();
        archive.append(new SpectrogramArchive.Part(file, SpectrogramReader.version(file), new CancellationToken()));
        AtomSpectraSpectrogramData page = archive.window(0, 3, new CancellationToken(), ignored -> {});
        model.replace(page, archive, 0);
        return archive;
    }

    private static java.util.List<long[]> readExport(AtomSpectraSpectrogramData.SegmentExportRange range)
            throws IOException {
        java.util.List<long[]> rows = new java.util.ArrayList<>();
        File file = new File(range.spectrogramFileName.getPath());
        try (SpectrogramReader reader = new SpectrogramReader(file, range.version)) {
            reader.readRange(range.fileFromDelta, range.fileToDelta + 1, row -> rows.add(row.counts));
        }
        return rows;
    }

    private File indexedFixture(String label, boolean damaged) throws Exception {
        File file = File.createTempFile("indexed-" + label + "-", ".aswf", app.getCacheDir());
        if (!file.delete()) throw new IOException("Cannot prepare indexed fixture name");
        boolean written = false;
        try {
            java.util.List<aswf8.Spectrum> rows = new java.util.ArrayList<>();
            rows.add(aswf8.Spectrum.of(10_000_000L, 1_000_000L, 7, 1, 0,
                    new long[]{1, 2, 3}, null, null));
            rows.add(aswf8.Spectrum.of(damaged ? 10_000_000L : 20_000_000L, 1_000_000L, 7, 2, 0,
                    damaged ? new long[]{1, 2, 3} : new long[]{4, 5, 6}, null, null));
            java.util.Map<Integer, byte[]> timing = new java.util.HashMap<>();
            if (damaged) timing.put(5, java.nio.ByteBuffer.allocate(8)
                    .order(java.nio.ByteOrder.LITTLE_ENDIAN).putLong(40_000_000L).array());
            rows.add(aswf8.Spectrum.of(30_000_000L, 1_000_000L, 7,
                    damaged ? 5 : 3, 0, new long[]{7, 8, 9}, null, timing));
            aswf8.AswfWriter.write(file.getPath(), 3, rows);
            if (damaged) replaceRowSequence(file, 1, 1);
            written = true;
            return file;
        } finally {
            if (!written && file.exists()) file.delete();
        }
    }

    private static void replaceRowSequence(File file, int row, long sequence) throws Exception {
        byte[] bytes = java.nio.file.Files.readAllBytes(file.toPath());
        java.nio.ByteBuffer data = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        int footer = bytes.length - 40;
        if (data.get(footer + 8) != 3L) throw new IOException("Unexpected ASWF fixture row count");
        int index = (int) data.getLong(footer + 16);
        int offset = (int) data.getLong(index + row * 8);
        int size = data.getInt(offset + 4);
        if (offset < 0 || size < 48 || offset + size > index)
            throw new IOException("Invalid ASWF fixture row index");
        data.putInt(offset + 36, (int) sequence);
        java.util.zip.CRC32 checksum = new java.util.zip.CRC32();
        checksum.update(bytes, offset, size - 4);
        data.putInt(offset + size - 4, (int) checksum.getValue());
        java.nio.file.Files.write(file.toPath(), bytes);
    }

    @Test
    public void startupCleanupRemovesOnlyOwnedCopiesAndRestoresPendingSources() throws Exception {
        SpectrogramStorage.interrupted(app);
        java.lang.reflect.Field initialized = SpectrogramStorage.class.getDeclaredField("initialized");
        initialized.setAccessible(true);
        java.lang.reflect.Field storageApp = SpectrogramStorage.class.getDeclaredField("app");
        storageApp.setAccessible(true);
        boolean wasInitialized = initialized.getBoolean(null);
        Object previousApp = storageApp.get(null);
        org.junit.rules.TemporaryFolder sandbox = new org.junit.rules.TemporaryFolder(app.getCacheDir());
        sandbox.create();
        String prefix = "startup-copies-" + id + "-";
        try {
            Context isolated = new android.content.ContextWrapper(app) {
                @Override public File getFilesDir() { return sandbox.getRoot(); }
                @Override public android.content.SharedPreferences getSharedPreferences(String name, int mode) {
                    return app.getSharedPreferences(prefix + name, mode);
                }
            };
            File imports = sandbox.newFolder("spectrogram-import");
            File recordings = sandbox.newFolder("spectrograms");
            File staleCopy = new File(imports, "view-" + id + "-old.bin");
            File wrongSuffix = new File(imports, "view-" + id + "-keep.BIN");
            File otherImport = new File(imports, "keep-" + id + ".bin");
            byte[] staleCopyBytes = ("old-copy-" + id).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            byte[] wrongSuffixBytes = ("wrong-suffix-" + id).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            byte[] otherImportBytes = ("other-import-" + id).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            writeAndReadBack(staleCopy, staleCopyBytes);
            writeAndReadBack(wrongSuffix, wrongSuffixBytes);
            writeAndReadBack(otherImport, otherImportBytes);

            File stage = new File(recordings, "stage-" + id + ".aswf.converting");
            File pendingFile = new File(recordings, "Spectrogram-" + id + "-pending.aswf");
            File nativeFile = new File(recordings, "Spectrogram-" + id + "-native.aswf");
            File originFalseFile = new File(recordings, "Imported-" + id + "-origin.aswf");
            File convertedFile = new File(recordings, "Converted-" + id + "-implicit.aswf");
            File foreignFile = new File(recordings, "Foreign-" + id + ".aswf");
            File receiptFile = new File(recordings, "Published-" + id + ".aswf");
            File legacyFile = new File(recordings, "Legacy-" + id + ".aswf");
            File directoryNamedAsRecording = new File(recordings, "Folder-" + id + ".aswf");
            File nested = new File(directoryNamedAsRecording, "keep-" + id + ".txt");
            assertTrue(directoryNamedAsRecording.mkdir());
            byte[] stageBytes = ("stage-" + id).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            byte[] pendingBytes = ("pending-" + id).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            byte[] nativeBytes = ("native-" + id).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            byte[] originFalseBytes = ("origin-false-" + id).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            byte[] convertedBytes = ("converted-" + id).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            byte[] foreignBytes = ("foreign-" + id).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            byte[] receiptBytes = ("receipt-" + id).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            byte[] legacyBytes = ("legacy-" + id).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            byte[] nestedBytes = ("nested-" + id).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            writeAndReadBack(stage, stageBytes);
            writeAndReadBack(pendingFile, pendingBytes);
            writeAndReadBack(nativeFile, nativeBytes);
            writeAndReadBack(originFalseFile, originFalseBytes);
            writeAndReadBack(convertedFile, convertedBytes);
            writeAndReadBack(foreignFile, foreignBytes);
            writeAndReadBack(receiptFile, receiptBytes);
            writeAndReadBack(legacyFile, legacyBytes);
            writeAndReadBack(nested, nestedBytes);

            android.content.SharedPreferences pending = isolated.getSharedPreferences("pending-aswf", 0);
            android.content.SharedPreferences origins = isolated.getSharedPreferences("aswf-native", 0);
            android.content.SharedPreferences saved = isolated.getSharedPreferences("published-aswf", 0);
            String pendingName = pendingFile.getName();
            String originFalseName = originFalseFile.getName();
            String receiptName = receiptFile.getName();
            String legacyName = legacyFile.getName();
            String receipt = new JSONObject()
                    .put("uri", Uri.fromFile(new File(sandbox.getRoot(), "unused-" + id)).toString())
                    .put("size", 1L).put("sha256", "unused").put("device", device).toString();
            assertTrue(pending.edit().putLong(pendingName, 7L).commit());
            assertTrue(origins.edit().putBoolean(originFalseName, false).commit());
            assertTrue(saved.edit().putString(receiptName, receipt).putBoolean(legacyName, true).commit());
            assertEquals(7L, pending.getLong(pendingName, 0));
            assertFalse(origins.getBoolean(originFalseName, true));
            assertEquals(receipt, saved.getString(receiptName, null));
            assertTrue(saved.getBoolean(legacyName, false));

            synchronized (SpectrogramStorage.class) {
                // The user may restore access between cold starts. Failed directory
                // listings must not be interpreted as proof that any file is absent.
                String reserved = "unlisted-" + id + ".aswf";
                assertTrue(origins.edit().putBoolean(reserved, true).commit());
                try {
                    android.system.Os.chmod(imports.getPath(), 0300);
                    android.system.Os.chmod(recordings.getPath(), 0300);
                    assertNull(imports.listFiles());
                    assertNull(recordings.listFiles());
                    initialized.setBoolean(null, false);
                    assertTrue(SpectrogramStorage.interrupted(isolated).isEmpty());
                    assertTrue(origins.contains(reserved));
                    assertEquals(7L, pending.getLong(pendingName, 0));
                    assertTrue(staleCopy.isFile());
                    assertTrue(stage.isFile());
                } finally {
                    android.system.Os.chmod(imports.getPath(), 0700);
                    android.system.Os.chmod(recordings.getPath(), 0700);
                }
                initialized.setBoolean(null, false);
                assertFalse(initialized.getBoolean(null));
                java.util.List<File> interrupted = SpectrogramStorage.interrupted(isolated);
                assertFalse(origins.contains(reserved));
                assertEquals(1, interrupted.size());
                assertEquals(nativeFile, interrupted.get(0));
            }

            assertFalse("Only matching import copies are stale", staleCopy.exists());
            assertArrayEquals(wrongSuffixBytes, java.nio.file.Files.readAllBytes(wrongSuffix.toPath()));
            assertArrayEquals(otherImportBytes, java.nio.file.Files.readAllBytes(otherImport.toPath()));
            assertFalse("Interrupted conversion stage is stale", stage.exists());
            assertArrayEquals(pendingBytes, java.nio.file.Files.readAllBytes(pendingFile.toPath()));
            assertEquals(7L, pending.getLong(pendingName, 0));
            assertArrayEquals(nativeBytes, java.nio.file.Files.readAllBytes(nativeFile.toPath()));
            assertEquals(-2L, pending.getLong(nativeFile.getName(), 0));
            assertArrayEquals(originFalseBytes, java.nio.file.Files.readAllBytes(originFalseFile.toPath()));
            assertEquals(-1L, pending.getLong(originFalseName, 0));
            assertTrue("Source record must survive queue restoration", origins.contains(originFalseName));
            assertArrayEquals(convertedBytes, java.nio.file.Files.readAllBytes(convertedFile.toPath()));
            assertEquals(-1L, pending.getLong(convertedFile.getName(), 0));
            assertArrayEquals(foreignBytes, java.nio.file.Files.readAllBytes(foreignFile.toPath()));
            assertFalse(pending.contains(foreignFile.getName()));
            assertArrayEquals(receiptBytes, java.nio.file.Files.readAllBytes(receiptFile.toPath()));
            assertFalse(pending.contains(receiptName));
            assertEquals(receipt, saved.getString(receiptName, null));
            assertArrayEquals(legacyBytes, java.nio.file.Files.readAllBytes(legacyFile.toPath()));
            assertFalse(pending.contains(legacyName));
            assertTrue(saved.getBoolean(legacyName, false));
            assertTrue(directoryNamedAsRecording.isDirectory());
            assertArrayEquals(nestedBytes, java.nio.file.Files.readAllBytes(nested.toPath()));
            assertFalse(pending.contains(directoryNamedAsRecording.getName()));
        } finally {
            synchronized (SpectrogramStorage.class) {
                initialized.setBoolean(null, wasInitialized);
                storageApp.set(null, previousApp);
            }
            sandbox.delete();
            discardIsolatedPreferences(prefix);
        }
    }

    @Test
    public void startupOriginCleanupPreservesActiveRetainedPendingSavedAndBoundSources() throws Exception {
        SpectrogramStorage.interrupted(app);
        java.lang.reflect.Field initialized = SpectrogramStorage.class.getDeclaredField("initialized");
        initialized.setAccessible(true);
        java.lang.reflect.Field storageApp = SpectrogramStorage.class.getDeclaredField("app");
        storageApp.setAccessible(true);
        boolean wasInitialized = initialized.getBoolean(null);
        Object previousApp = storageApp.get(null);
        org.junit.rules.TemporaryFolder sandbox = new org.junit.rules.TemporaryFolder(app.getCacheDir());
        sandbox.create();
        String prefix = "startup-origins-" + id + "-";
        try {
            Context isolated = new android.content.ContextWrapper(app) {
                @Override public File getFilesDir() { return sandbox.getRoot(); }
                @Override public android.content.SharedPreferences getSharedPreferences(String name, int mode) {
                    return app.getSharedPreferences(prefix + name, mode);
                }
            };
            File recordings = sandbox.newFolder("spectrograms");
            File existing = new File(recordings, "Existing-" + id + ".keep");
            byte[] existingBytes = ("existing-" + id).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            writeAndReadBack(existing, existingBytes);
            File retainedFile = part();
            byte[] retainedBytes = java.nio.file.Files.readAllBytes(retainedFile.toPath());

            android.content.SharedPreferences origins = isolated.getSharedPreferences("aswf-native", 0);
            android.content.SharedPreferences pending = isolated.getSharedPreferences("pending-aswf", 0);
            android.content.SharedPreferences saved = isolated.getSharedPreferences("published-aswf", 0);
            android.content.SharedPreferences destinations = isolated.getSharedPreferences("live-aswf-documents", 0);
            android.content.SharedPreferences direct = isolated.getSharedPreferences("aswf-direct", 0);
            String existingName = existing.getName();
            String staleName = "StaleSource-" + id + ".aswf";
            String pendingName = "PendingSource-" + id + ".aswf";
            String savedName = "SavedSource-" + id + ".aswf";
            String destinationName = "DestinationSource-" + id + ".aswf";
            String unrelatedName = "UnrelatedSource-" + id + ".aswf";
            String retainedName = retainedFile.getName();
            String proof = new JSONObject().put("uri", Uri.fromFile(retainedFile).toString())
                    .put("size", retainedBytes.length).put("sha256", "unused").put("device", device).toString();
            String destination = Uri.fromFile(new File(sandbox.getRoot(), "outside-target-" + id + ".aswf")).toString();
            assertTrue(origins.edit().putBoolean(existingName, true).putBoolean(staleName, true)
                    .putBoolean(pendingName, true).putBoolean(savedName, true)
                    .putBoolean(destinationName, true).putBoolean(retainedName, true).commit());
            assertTrue(pending.edit().putLong(pendingName, 5L).putLong(unrelatedName, 9L).commit());
            assertTrue(saved.edit().putString(savedName, proof).commit());
            assertTrue(destinations.edit().putString(destinationName, destination).commit());
            assertTrue(direct.edit().putString(retainedName, Uri.fromFile(retainedFile).toString()).commit());
            assertTrue(origins.getBoolean(staleName, false));
            assertEquals(5L, pending.getLong(pendingName, 0));
            assertEquals(9L, pending.getLong(unrelatedName, 0));
            assertEquals(proof, saved.getString(savedName, null));
            assertEquals(destination, destinations.getString(destinationName, null));
            assertEquals(Uri.fromFile(retainedFile).toString(), direct.getString(retainedName, null));

            synchronized (SpectrogramStorage.class) {
                initialized.setBoolean(null, false);
                assertFalse(initialized.getBoolean(null));
                assertTrue(SpectrogramStorage.interrupted(isolated).isEmpty());
            }

            assertFalse("Only an unprotected missing origin is stale", origins.contains(staleName));
            assertTrue(origins.contains(existingName));
            assertTrue(origins.contains(pendingName));
            assertTrue(origins.contains(savedName));
            assertTrue(origins.contains(destinationName));
            assertTrue(origins.contains(retainedName));
            assertEquals(5L, pending.getLong(pendingName, 0));
            assertEquals(9L, pending.getLong(unrelatedName, 0));
            assertEquals(proof, saved.getString(savedName, null));
            assertEquals(destination, destinations.getString(destinationName, null));
            assertEquals(Uri.fromFile(retainedFile).toString(), direct.getString(retainedName, null));
            assertArrayEquals(existingBytes, java.nio.file.Files.readAllBytes(existing.toPath()));
            assertArrayEquals(retainedBytes, java.nio.file.Files.readAllBytes(retainedFile.toPath()));
        } finally {
            synchronized (SpectrogramStorage.class) {
                initialized.setBoolean(null, wasInitialized);
                storageApp.set(null, previousApp);
            }
            sandbox.delete();
            discardIsolatedPreferences(prefix);
        }
    }

    private static void writeAndReadBack(File file, byte[] bytes) throws IOException {
        try (FileOutputStream out = new FileOutputStream(file)) { out.write(bytes); }
        assertArrayEquals("Recorded file must read back unchanged",
                bytes, java.nio.file.Files.readAllBytes(file.toPath()));
    }

    private void discardIsolatedPreferences(String prefix) {
        for (String store : new String[]{"aswf-series", "aswf-direct", "pending-aswf",
                "published-aswf", "live-aswf-documents", "aswf-native"}) {
            String name = prefix + store;
            app.getSharedPreferences(name, 0).edit().clear().commit();
            if (android.os.Build.VERSION.SDK_INT >= 24) app.deleteSharedPreferences(name);
        }
    }

    @Test public void scrolledPickerPreservesFirstVisibleFileAndSelectionAcrossAsyncResort() throws Exception {
        checkPickerResort(false);
    }

    @Test public void userChosenNameSortAndPartialScrollSurviveAsyncHeaderUpdate() throws Exception {
        checkPickerResort(true);
    }

    @Test public void pickerRestoresMissingNamesAndIgnoresResultAfterDestruction() {
        try (androidx.test.core.app.ActivityScenario<AtomSpectraSpectrogram> screen =
                     androidx.test.core.app.ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            screen.onActivity(host -> {
                java.util.List<Uri> opened = new java.util.ArrayList<>();
                String first = Uri.fromFile(new File(app.getCacheDir(), "first.aswf")).toString();
                String second = Uri.fromFile(new File(app.getCacheDir(), "second file.txt")).toString();
                for (boolean hasName : new boolean[]{true, false}) {
                    android.os.Bundle saved = new android.os.Bundle(), state = new android.os.Bundle();
                    saved.putBundle("spgPicker", state);
                    state.putStringArrayList("files", new java.util.ArrayList<>(java.util.Arrays.asList(first, second)));
                    if (hasName) state.putStringArrayList("names",
                            new java.util.ArrayList<>(java.util.Collections.singletonList("known title")));
                    state.putBoolean("choosing", hasName);
                    SpectrogramPicker picker = SpectrogramPicker.restore(host, saved, opened::addAll);
                    assertNotNull(picker);
                    try {
                        android.os.Bundle out = new android.os.Bundle();
                        picker.save(out);
                        android.os.Bundle restored = out.getBundle("spgPicker");
                        assertNotNull(restored);
                        assertEquals(java.util.Arrays.asList(first, second), restored.getStringArrayList("files"));
                        assertEquals(java.util.Arrays.asList(hasName ? "known title" : "first.aswf", "second file.txt"),
                                restored.getStringArrayList("names"));
                        assertEquals(hasName, restored.getBoolean("choosing"));
                        assertFalse(restored.containsKey("tree"));
                        assertNull(pickerField(picker, "dialog"));
                    } finally {
                        picker.destroy();
                    }
                    picker.onTreeResult(android.app.Activity.RESULT_OK,
                            new android.content.Intent().setData(Uri.fromFile(app.getCacheDir())));
                    assertNull(pickerField(picker, "tree"));
                    assertNull(pickerField(picker, "dialog"));
                    assertTrue(opened.isEmpty());
                }
            });
        }
    }

    @Test public void emptyPickerBundleDoesNotOpenAnyRecordingOrInventAPath() {
        try (androidx.test.core.app.ActivityScenario<AtomSpectraSpectrogram> screen =
                     androidx.test.core.app.ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            screen.onActivity(host -> {
                android.os.Bundle saved = new android.os.Bundle();
                saved.putBundle("spgPicker", null);
                assertNull(SpectrogramPicker.restore(host, saved, files -> fail("null state")));
                android.os.Bundle folderOnly = new android.os.Bundle();
                String folder = Uri.fromFile(app.getCacheDir()).toString();
                folderOnly.putString("tree", folder);
                saved.putBundle("spgPicker", folderOnly);
                SpectrogramPicker picker = SpectrogramPicker.restore(host, saved, files -> fail("no files"));
                assertNotNull(picker);
                try {
                    assertNull(pickerField(picker, "dialog"));
                    android.os.Bundle out = new android.os.Bundle();
                    picker.save(out);
                    android.os.Bundle restored = out.getBundle("spgPicker");
                    assertNotNull(restored);
                    assertEquals(folder, restored.getString("tree"));
                    assertEquals(java.util.Collections.emptyList(), restored.getStringArrayList("path"));
                    assertEquals(java.util.Collections.emptyList(), restored.getStringArrayList("files"));
                    assertEquals(java.util.Collections.emptyList(), restored.getStringArrayList("names"));
                } finally {
                    picker.destroy();
                }
            });
        }
    }

    private void checkPickerResort(boolean byName) throws Exception {
        android.app.Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        org.junit.rules.TemporaryFolder sandbox = new org.junit.rules.TemporaryFolder(app.getCacheDir());
        sandbox.create();
        java.util.concurrent.atomic.AtomicReference<SpectrogramPicker> handle =
                new java.util.concurrent.atomic.AtomicReference<>();
        java.util.List<Uri> opened = new java.util.concurrent.CopyOnWriteArrayList<>();
        try {
            File retained = part(device);
            assertTrue(SpectrogramCatalog.localFiles(app).contains(retained));
            File root = sandbox.newFolder("picker-" + id);
            File folder = byName ? root : new File(root, "Folder A");
            if (!byName) {
                assertTrue(folder.mkdir());
                assertTrue(new File(root, "Folder B").mkdir());
                assertTrue(new File(folder, "Folder D1").mkdir());
            }
            int count = 20, first = byName ? 0 : 2;
            long start = 1700000000000L;
            for (int i = 0; i < count; i++) {
                File file = new File(folder, String.format(java.util.Locale.US, "Recording-%02d.txt", i));
                writePickerRecording(file, "Name-" + (char) ('A' + i),
                        start + (byName ? count - 1 - i : i) * 1000L);
            }
            try (androidx.test.core.app.ActivityScenario<AtomSpectraSpectrogram> screen =
                         androidx.test.core.app.ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(host -> {
                    SpectrogramPicker picker = new SpectrogramPicker(host, opened::addAll);
                    handle.set(picker);
                    picker.onTreeResult(android.app.Activity.RESULT_OK,
                            new android.content.Intent().setData(Uri.fromFile(root)));
                });
                SpectrogramPicker picker = handle.get();
                try {
                    // The root also lists recordings retained by the app outside this folder.
                    if (byName) {
                        instrumentation.runOnMainSync(() -> {
                            android.app.Dialog dialog = (android.app.Dialog) pickerField(picker, "dialog");
                            ((android.widget.EditText) dialog.findViewById(R.id.pickerSearch)).setText("Recording-");
                        });
                    } else {
                        awaitPickerState("root folders", () -> pickerList(picker).getCount() >= 2
                                && pickerReady(picker, pickerList(picker).getCount()));
                        instrumentation.runOnMainSync(() -> {
                            android.widget.ListView list = pickerList(picker);
                            assertEquals("Folder A", entryName(list.getItemAtPosition(0)));
                            assertEquals("Folder B", entryName(list.getItemAtPosition(1)));
                            clickFirstPickerRow(list);
                        });
                    }
                    awaitPickerState("recording headers", () -> pickerReady(picker, first + count)
                            && pickerEntriesResolved(picker));
                    if (byName) {
                        instrumentation.runOnMainSync(() -> assertEquals("Name-A",
                                entryTitle(pickerList(picker).getItemAtPosition(0))));
                        assertTrue(clickPickerView(picker, R.id.pickerSort));
                        awaitPickerState("sort menu", () -> {
                            android.app.AlertDialog menu = (android.app.AlertDialog) pickerField(picker, "sortDialog");
                            return menu != null && menu.isShowing() && menu.getListView().getChildCount() >= 4;
                        });
                        instrumentation.runOnMainSync(() -> {
                            android.widget.ListView choices =
                                    ((android.app.AlertDialog) pickerField(picker, "sortDialog")).getListView();
                            assertTrue(choices.performItemClick(choices.getChildAt(3), 3, choices.getItemIdAtPosition(3)));
                        });
                        awaitPickerState("descending names", () -> "Name-T".equals(
                                entryTitle(pickerList(picker).getChildAt(0).getTag())));
                    }
                    instrumentation.runOnMainSync(() -> {
                        android.widget.ListView list = pickerList(picker);
                        if (!byName) {
                            assertNull(list.getItemAtPosition(0));
                            assertEquals("Folder D1", entryName(list.getItemAtPosition(1)));
                        }
                        for (int i = 0; i < count; i++)
                            assertEquals("Name-" + (char) ('T' - i), entryTitle(list.getItemAtPosition(first + i)));
                        if (byName) clickFirstPickerRow(list);
                    });
                    int[] viewport = pickerListViewport(picker);
                    int distance = byName ? viewport[1] * 7 / 8 : viewport[1] * 7 / 2;
                    assertTrue(distance > 0 && distance < viewport[2]);
                    long[] gesture = holdPickerDrag(picker, viewport[0] / 2, viewport[2], distance, 6);
                    assertEquals(1L, gesture[3]);
                    awaitPickerState("drag started", () -> pickerFlag(picker, "touching") && pickerFlag(picker, "scrolling"));
                    java.util.concurrent.atomic.AtomicReference<PickerAnchor> anchor =
                            new java.util.concurrent.atomic.AtomicReference<>();
                    instrumentation.runOnMainSync(() -> {
                        android.widget.ListView list = pickerList(picker);
                        PickerAnchor current = new PickerAnchor(list);
                        anchor.set(current);
                        if (byName) {
                            assertEquals(0, current.position);
                            assertTrue(current.offset < 0);
                            assertEquals(Uri.fromFile(new File(folder, "Recording-19.txt")), current.uri);
                        } else {
                            assertTrue(current.position >= first);
                            clickFirstPickerRow(list);
                        }
                    });
                    awaitPickerState("check mark", () -> topChecked(pickerList(picker)));
                    writePickerRecording(new File(folder, "Recording-00.txt"), "Zulu-Updated", start + 30000L);
                    assertTrue(clickPickerView(picker, R.id.pickerRefresh));
                    awaitPickerState("refresh deferred until drag ends", () -> pickerFlag(picker, "pendingFilter")
                            && pickerFlag(picker, "touching") && pickerFlag(picker, "scrolling")
                            && pickerFlag(picker, "finishedReading") && pickerEntriesResolved(picker));
                    instrumentation.runOnMainSync(() -> anchor.get().verify(pickerList(picker), 0));
                    assertTrue(releasePickerDrag(picker, gesture));
                    awaitPickerState("resorted list", () -> !pickerFlag(picker, "pendingFilter")
                            && !pickerFlag(picker, "touching") && !pickerFlag(picker, "scrolling")
                            && !pickerList(picker).isLayoutRequested());
                    instrumentation.runOnMainSync(() -> {
                        android.widget.ListView list = pickerList(picker);
                        assertEquals("Zulu-Updated", entryTitle(list.getItemAtPosition(first)));
                        anchor.get().verify(list, 1);
                        android.app.Dialog dialog = (android.app.Dialog) pickerField(picker, "dialog");
                        assertTrue(dialog.findViewById(R.id.pickerOpen).isEnabled());
                    });
                    assertTrue(clickPickerView(picker, R.id.pickerOpen));
                    assertEquals(java.util.Collections.singletonList(anchor.get().uri), opened);
                } finally {
                    releasePicker(instrumentation, picker);
                }
            }
        } finally {
            instrumentation.runOnMainSync(AtomSpectraSpectrogramData.instance::clear);
            instrumentation.waitForIdleSync();
            SpectrogramMetadataCache.clear(app);
            sandbox.delete();
        }
    }

    private static boolean pickerFlag(SpectrogramPicker picker, String name) {
        return Boolean.TRUE.equals(pickerField(picker, name));
    }

    private static boolean pickerReady(SpectrogramPicker picker, int count) {
        android.widget.ListView list = pickerList(picker);
        return list != null && list.getCount() == count && list.getChildCount() > 0
                && pickerFlag(picker, "finishedReading") && !list.isLayoutRequested();
    }

    private static void clickFirstPickerRow(android.widget.ListView list) {
        int position = list.getFirstVisiblePosition();
        assertTrue(list.performItemClick(list.getChildAt(0), position, list.getItemIdAtPosition(position)));
    }

    private static boolean topChecked(android.widget.ListView list) {
        android.widget.CheckBox checked = list.getChildAt(0).findViewById(R.id.pickerChecked);
        return checked != null && checked.isChecked();
    }

    private static final class PickerAnchor {
        final int position, offset;
        final Uri uri;

        PickerAnchor(android.widget.ListView list) {
            position = list.getFirstVisiblePosition();
            View top = list.getChildAt(0);
            offset = top.getTop() - list.getPaddingTop();
            uri = (Uri) pickerField(top.getTag(), "key");
        }

        void verify(android.widget.ListView list, int shift) {
            PickerAnchor current = new PickerAnchor(list);
            assertEquals(position + shift, current.position);
            assertEquals(offset, current.offset);
            assertEquals(uri, current.uri);
            assertTrue(topChecked(list));
        }
    }

    private interface PickerState { boolean ready(); }

    private static Object pickerField(Object target, String name) {
        try {
            java.lang.reflect.Field field = target.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return field.get(target);
        } catch (ReflectiveOperationException | RuntimeException e) {
            throw new AssertionError("Cannot read picker field " + name, e);
        }
    }

    private static android.widget.ListView pickerList(SpectrogramPicker picker) {
        return (android.widget.ListView) pickerField(picker, "list");
    }

    private static boolean pickerEntriesResolved(SpectrogramPicker picker) {
        java.util.List<?> entries = (java.util.List<?>) pickerField(picker, "entries");
        if (entries == null || entries.isEmpty()) return false;
        for (Object entry : entries)
            if (!Boolean.TRUE.equals(pickerField(entry, "resolved"))) return false;
        return true;
    }

    private static String entryName(Object entry) {
        return (String) pickerField(entry, "name");
    }

    private static String entryTitle(Object entry) {
        return (String) pickerField(pickerField(entry, "parsed"), "title");
    }

    private static void awaitPickerState(String message, PickerState state) throws Exception {
        long deadline = SystemClock.uptimeMillis() + 20000;
        while (true) {
            final boolean[] ready = new boolean[1];
            final Throwable[] failure = new Throwable[1];
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                try {
                    ready[0] = state.ready();
                } catch (Throwable e) {
                    failure[0] = e;
                }
            });
            if (failure[0] instanceof RuntimeException) throw (RuntimeException) failure[0];
            if (failure[0] instanceof Error) throw (Error) failure[0];
            if (failure[0] != null) throw new AssertionError(failure[0]);
            if (ready[0]) return;
            if (SystemClock.uptimeMillis() >= deadline) fail(message);
            java.util.concurrent.CountDownLatch tick = new java.util.concurrent.CountDownLatch(1);
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(tick::countDown, 10);
            assertTrue(message + ": main looper stalled", tick.await(1L, java.util.concurrent.TimeUnit.SECONDS));
        }
    }

    private static int[] pickerListViewport(SpectrogramPicker picker) {
        final int[] viewport = new int[3];
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            android.widget.ListView list = pickerList(picker);
            View first = list == null ? null : list.getChildAt(0);
            viewport[0] = list == null ? 0 : list.getWidth();
            viewport[1] = first == null ? 0 : first.getHeight();
            viewport[2] = list == null ? 0 : Math.max(0, list.getHeight() - list.getPaddingBottom() - 1);
        });
        return viewport;
    }

    private static long[] holdPickerDrag(SpectrogramPicker picker, int x, int yStart, int distance, int steps) {
        final long[] gesture = new long[4];
        gesture[1] = x;
        gesture[2] = yStart - distance;
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            android.widget.ListView list = pickerList(picker);
            long base = SystemClock.uptimeMillis() - (steps + 3L) * 20L;
            gesture[0] = base;
            android.view.MotionEvent down = android.view.MotionEvent.obtain(
                    base, base, android.view.MotionEvent.ACTION_DOWN, (float) x, (float) yStart, 0);
            gesture[3] = list.dispatchTouchEvent(down) ? 1L : 0L;
            down.recycle();
            for (int step = 1; step <= steps; step++) {
                int y = yStart - (int) Math.round((double) distance * step / steps);
                android.view.MotionEvent move = android.view.MotionEvent.obtain(
                        base, base + step * 20L, android.view.MotionEvent.ACTION_MOVE, (float) x, (float) y, 0);
                list.dispatchTouchEvent(move);
                move.recycle();
            }
        });
        return gesture;
    }

    private static boolean releasePickerDrag(SpectrogramPicker picker, long[] gesture) {
        final boolean[] handled = new boolean[1];
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            android.widget.ListView list = pickerList(picker);
            // A stationary finger before ACTION_UP prevents a fling from moving the anchor.
            long now = SystemClock.uptimeMillis();
            for (int delta = 80; delta > 0; delta -= 20) {
                android.view.MotionEvent still = android.view.MotionEvent.obtain(
                        gesture[0], now - delta, android.view.MotionEvent.ACTION_MOVE,
                        (float) gesture[1], (float) gesture[2], 0);
                list.dispatchTouchEvent(still);
                still.recycle();
            }
            android.view.MotionEvent up = android.view.MotionEvent.obtain(
                    gesture[0], now, android.view.MotionEvent.ACTION_UP,
                    (float) gesture[1], (float) gesture[2], 0);
            handled[0] = list.dispatchTouchEvent(up);
            up.recycle();
        });
        return handled[0];
    }

    private static boolean clickPickerView(SpectrogramPicker picker, int id) {
        final boolean[] clicked = new boolean[1];
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            android.app.Dialog dialog = (android.app.Dialog) pickerField(picker, "dialog");
            View view = dialog == null ? null : dialog.findViewById(id);
            clicked[0] = view != null && view.performClick();
        });
        return clicked[0];
    }

    private static void writePickerRecording(File file, String title, long start) throws IOException {
        writeAndReadBack(file, SpectrogramTestDocuments.legacyRecording(title, start));
    }

    private static void releasePicker(android.app.Instrumentation instrumentation, SpectrogramPicker picker)
            throws Exception {
        if (picker == null) return;
        instrumentation.runOnMainSync(picker::destroy);
        for (String name : new String[]{"executor", "headers", "previews"}) {
            java.util.concurrent.ExecutorService pool =
                    (java.util.concurrent.ExecutorService) pickerField(picker, name);
            if (!pool.awaitTermination(10, java.util.concurrent.TimeUnit.SECONDS))
                fail("Picker worker pool must stop: " + name);
        }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 26)
    @Test public void unlistableFolderCannotOverwriteAnExistingRecording() throws Exception {
        org.junit.rules.TemporaryFolder sandbox = new org.junit.rules.TemporaryFolder(app.getCacheDir());
        sandbox.create();
        File dir = sandbox.getRoot();
        File existing = new File(dir, "occupied.aswf");
        byte[] before = {8, 1, 2, 3};
        try {
            try (FileOutputStream stream = new FileOutputStream(existing)) { stream.write(before); }
            assertNull(SpectrogramStorage.directRecording(app, existing.getPath(), "detector", 1, false));
            android.system.Os.chmod(dir.getPath(), 0500);
            assertFalse(dir.canWrite());
            assertNull(SpectrogramStorage.directRecording(app, dir.getPath(), "detector", 1, false));

            // Search and write are allowed but listing is not. The exclusive create is authoritative.
            android.system.Os.chmod(dir.getPath(), 0300);
            assertNull(dir.list());
            assertTrue(dir.canWrite());
            IOException conflict = assertThrows(IOException.class, () ->
                    SpectrogramStorage.createTarget(app, dir.getPath(), existing.getName()));
            assertEquals("File already exists", conflict.getMessage());
            assertEquals(before.length, existing.length());
            Uri created = SpectrogramStorage.createTarget(app, dir.getPath(), "fresh.aswf");
            assertEquals(Uri.fromFile(new File(dir, "fresh.aswf")), created);
            try (RandomAccessFile saved = new RandomAccessFile(existing, "r")) {
                assertEquals(before.length, saved.length());
                byte[] after = new byte[before.length];
                saved.readFully(after);
                assertArrayEquals(before, after);
            }
        } finally {
            android.system.Os.chmod(dir.getPath(), 0700);
            sandbox.delete();
        }
    }

    @Test public void emptyImportAndNonImportNamesKeepSeparateOwnership() throws Exception {
        File original = File.createTempFile("empty-", ".txt", app.getCacheDir());
        File copy = null;
        File other = null;
        try {
            copy = SpectrogramStorage.copy(app, Uri.fromFile(original), new CancellationToken(),
                    size -> fail("No bytes were copied"));
            assertTrue(copy.isFile());
            assertEquals(0, copy.length());
            assertNotEquals(original, copy);
            other = File.createTempFile("view-", ".aswf", copy.getParentFile());
            SpectrogramStorage.release(other);
            assertTrue(other.isFile());
            SpectrogramStorage.release(copy);
            assertFalse(copy.exists());
            assertTrue(original.isFile());
            assertEquals(0, original.length());
        } finally {
            if (other != null && other.exists()) assertTrue(other.delete());
            if (copy != null && copy.exists()) assertTrue(copy.delete());
            assertTrue(original.delete());
        }
    }

    @Test public void interruptedFiltersUnsafeQueueEntriesAndWrongTypedValueStillPublishesVerifiedCopy() throws Exception {
        File valid = part();
        byte[] validBytes = java.nio.file.Files.readAllBytes(valid.toPath());
        java.lang.reflect.Field finishingField = SpectrogramStorage.class.getDeclaredField("finishing");
        finishingField.setAccessible(true);
        org.junit.rules.TemporaryFolder sandbox = new org.junit.rules.TemporaryFolder(app.getCacheDir()); sandbox.create();
        String prefix = "interrupted-filter-" + id + "-";
        File finishingFile = new File(sandbox.getRoot(), "spectrograms/Spectrogram-" + id + "-finishing.aswf");
        try {
            Context isolated = new android.content.ContextWrapper(app) {
                @Override public File getFilesDir() { return sandbox.getRoot(); }
                @Override public android.content.SharedPreferences getSharedPreferences(String name, int mode) {
                    return app.getSharedPreferences(prefix + name, mode);
                }
            };
            File recordings = sandbox.newFolder("spectrograms");
            android.content.SharedPreferences pending = isolated.getSharedPreferences("pending-aswf", 0);
            android.content.SharedPreferences catalog = isolated.getSharedPreferences("aswf-series", 0);
            byte[] bytes = ("interrupted-" + id).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            File regular = new File(recordings, "Spectrogram-" + id + "-regular.aswf");
            File missing = new File(recordings, "Spectrogram-" + id + "-missing.aswf");
            File conflict = new File(recordings, "Spectrogram-" + id + "-conflict.aswf");
            File wrongType = new File(recordings, "Spectrogram-" + id + "-typed.aswf");
            for (File file : new File[]{regular, finishingFile, conflict}) writeAndReadBack(file, bytes);
            writeAndReadBack(wrongType, validBytes);
            File outside = new File(sandbox.getRoot(), "outside-" + id + ".aswf");
            writeAndReadBack(outside, bytes);
            assertTrue(pending.edit().putLong(regular.getName(), -2L).putLong(missing.getName(), -2L)
                    .putLong(finishingFile.getName(), -2L).putLong(conflict.getName(), -2L)
                    .putString(wrongType.getName(), "not-a-number").putLong("../" + outside.getName(), -2L).commit());
            assertTrue(catalog.edit().putString("pending-recovery/" + conflict.getName(), "occupied").commit());
            synchronized (SpectrogramStorage.class) { ((java.util.Set) finishingField.get(null)).add(finishingFile); }
            java.util.Set<File> expected = new java.util.HashSet<>(Arrays.asList(regular));
            assertEquals(expected, new java.util.HashSet<>(SpectrogramStorage.interrupted(isolated)));
            writeAndReadBack(missing, bytes);
            expected.add(missing);
            assertEquals(expected, new java.util.HashSet<>(SpectrogramStorage.interrupted(isolated)));
            synchronized (SpectrogramStorage.class) { ((java.util.Set) finishingField.get(null)).remove(finishingFile); }
            expected.add(finishingFile);
            assertEquals(expected, new java.util.HashSet<>(SpectrogramStorage.interrupted(isolated)));
            assertTrue(catalog.edit().remove("pending-recovery/" + conflict.getName()).commit());
            expected.add(conflict);
            assertEquals(expected, new java.util.HashSet<>(SpectrogramStorage.interrupted(isolated)));
            assertEquals(-2L, pending.getLong("../" + outside.getName(), 0));
            File destination = new File(sandbox.getRoot(), "typed-destination-" + id + ".aswf");
            writeAndReadBack(destination, validBytes);
            SpectrogramStorage.bind(isolated, wrongType, Uri.fromFile(destination));
            Thread caller = Thread.currentThread();
            java.util.concurrent.atomic.AtomicBoolean corrupted = new java.util.concurrent.atomic.AtomicBoolean();
            Context damagedQueue = new android.content.ContextWrapper(isolated) {
                @Override public android.content.SharedPreferences getSharedPreferences(String name, int mode) {
                    android.content.SharedPreferences prefs = super.getSharedPreferences(name, mode);
                    if ("pending-aswf".equals(name) && Thread.currentThread() != caller
                            && corrupted.compareAndSet(false, true)) {
                        // Lose the row count after registration but before the publisher reads its queue entry.
                        assertEquals(1L, prefs.getLong(wrongType.getName(), -1));
                        assertTrue(prefs.edit().putString(wrongType.getName(), "lost-count").commit());
                    }
                    return prefs;
                }
            };
            SpectrogramStorage.publishLater(damagedQueue, wrongType, 1L);
            long deadline = android.os.SystemClock.elapsedRealtime() + 10000;
            for (;;) {
                synchronized (SpectrogramStorage.class) {
                    if (!((java.util.Set<?>) finishingField.get(null)).contains(wrongType)) break;
                }
                assertTrue("publisher is still running", android.os.SystemClock.elapsedRealtime() < deadline);
                android.os.SystemClock.sleep(10);
            }
            assertTrue(corrupted.get());
            String proof = isolated.getSharedPreferences("published-aswf", 0).getString(wrongType.getName(), null);
            assertNotNull(proof);
            assertEquals(Uri.fromFile(destination).toString(), new JSONObject(proof).getString("uri"));
            assertFalse(pending.contains(wrongType.getName()));
            assertEquals(-2L, pending.getLong(regular.getName(), 0)); assertEquals(-2L, pending.getLong(conflict.getName(), 0));
            for (File kept : new File[]{regular, missing, finishingFile, conflict, wrongType, outside, destination})
                assertArrayEquals(kept == wrongType || kept == destination ? validBytes : bytes, java.nio.file.Files.readAllBytes(kept.toPath()));
        } finally {
            synchronized (SpectrogramStorage.class) { ((java.util.Set) finishingField.get(null)).remove(finishingFile); }
            sandbox.delete();
            discardIsolatedPreferences(prefix);
        }
    }
}
