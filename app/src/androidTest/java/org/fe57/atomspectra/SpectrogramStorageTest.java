package org.fe57.atomspectra;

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
            File converted = SpectrogramStorage.newConversion(app, uri, raw, txt);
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
            File target = SpectrogramStorage.newConversion(app, uri, raw, file);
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
}
