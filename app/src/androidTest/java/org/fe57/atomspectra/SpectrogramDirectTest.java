package org.fe57.atomspectra;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.system.Os;

import androidx.documentfile.provider.DocumentFile;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.Closeable;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/** Real recorder, with a private working folder for each test. */
public class SpectrogramDirectTest {
    private final Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();
    private final AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
    private final List<SpectrogramRecorder> recorders = new ArrayList<>();
    private final Set<SpectrogramRecorder> stopped = new HashSet<>();
    private File folder;
    private String title, oldDirectory, oldTitle;
    private SharedPreferences settings;
    private boolean hadDirectory, hadTitle;
    private static final long START = 1700000000000L;

    @Before public void setup() {
        title = "Direct" + UUID.randomUUID();
        folder = new File(app.getCacheDir(), title + " % folder");
        assertTrue(folder.mkdir());
        settings = PrefHelper.getASSharedPreferences(app);
        String key = Constants.CONFIG.CONF_DIRECTORY_SELECTED;
        hadDirectory = settings.contains(key);
        hadTitle = settings.contains(SpectrogramName.PREFERENCE);
        oldDirectory = settings.getString(key, null);
        oldTitle = settings.getString(SpectrogramName.PREFERENCE, null);
        data.clear();
    }

    private void workingFolder(boolean uri) {
        assertTrue(settings.edit().putString(Constants.CONFIG.CONF_DIRECTORY_SELECTED,
                uri ? Uri.fromFile(folder).toString() : folder.getAbsolutePath())
                .putString(SpectrogramName.PREFERENCE, title).commit());
    }

    private static Spectrum frame(long count, double seconds, long date) {
        return new Spectrum(4).setSpectrum(new long[]{count, 2, 0, 0})
                .setSpectrumTime(seconds).setSpectrumDate(date).setDeviceInfo("Direct test");
    }

    private final class Session implements SpectrogramRecorder.Listener {
        final BlockingQueue<String> events = new LinkedBlockingQueue<>();
        final AtomicReference<Exception> error = new AtomicReference<>();
        final SpectrogramRecorder recorder = new SpectrogramRecorder(app, this);
        Session() { recorders.add(recorder); }
        public void opened() { events.add("opened"); }
        public void updated() { events.add("updated"); }
        public void closed() { events.add("closed"); }
        public void failed(Exception e) { error.set(e); events.add("failed"); }
        void expect(String event) throws Exception {
            String actual = events.poll(15, TimeUnit.SECONDS);
            assertEquals("Recorder error: " + error.get(), event, actual);
        }
        void send(long count, double seconds, long date) {
            recorder.frame(frame(count, seconds, date), "direct-test-device", 5, false,
                    null, Float.NaN, null, SensitivityProfile.NANO8);
        }
        File start() throws Exception {
            send(10, 0, START);
            expect("opened");
            File file = data.archive().tail().file;
            send(15, 5, START + 5000);
            expect("updated");
            return file;
        }
        void stop() throws Exception {
            CountDownLatch done = new CountDownLatch(1);
            recorder.shutdown(done::countDown);
            stopped.add(recorder);
            assertTrue(done.await(15, TimeUnit.SECONDS));
        }
    }

    @Test public void absolutePathRecordsDirectlyAndResumesSameFile() throws Exception {
        exerciseDirect(false);
    }

    @Test public void fileUriRecordsDirectlyAndResumesSameFile() throws Exception {
        exerciseDirect(true);
    }

    private void exerciseDirect(boolean uri) throws Exception {
        workingFolder(uri);
        String requested = SpectrogramName.recording(title, START);
        File collision = new File(folder, requested);
        byte[] original = "existing file".getBytes(StandardCharsets.UTF_8);
        try (FileOutputStream out = new FileOutputStream(collision)) { out.write(original); }
        Session session = new Session();
        File live = session.start();
        assertEquals(folder.getCanonicalFile(), live.getParentFile().getCanonicalFile());
        assertNotEquals(collision, live);
        assertTrue(live.isFile());
        assertEquals(SpectrogramName.available(requested, java.util.Collections.singleton(requested)), live.getName());
        assertArrayEquals(original, bytes(collision));
        long inode = Os.stat(live.getPath()).st_ino;
        // Use the application's live reader so closing a second descriptor
        // cannot release the recorder's process-wide file lock.
        try (aswf8.AswfReader reader = SpectrogramDirect.read(live, true, false)) {
            assertFalse(reader.isComplete());
            assertEquals(1, reader.rowCount());
            assertArrayEquals(new long[]{5, 0, 0, 0}, reader.readRow(0).counts);
        }
        session.recorder.boundary(false, true);
        session.expect("closed");
        assertEquals(inode, Os.stat(live.getPath()).st_ino);
        assertDirectOnly(live);
        session.recorder.requestResume(live);
        session.send(15, 5, START + 6000);
        session.expect("opened");
        assertEquals(live.getCanonicalFile(), data.archive().tail().file.getCanonicalFile());
        assertEquals(inode, Os.stat(live.getPath()).st_ino);
        session.send(20, 10, START + 11000);
        session.expect("updated");
        session.stop();
        assertNull(session.error.get());
        assertEquals(inode, Os.stat(live.getPath()).st_ino);
        assertDirectOnly(live);
        assertArrayEquals(original, bytes(collision));
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(live.getPath())) {
            assertTrue(reader.isComplete());
            assertEquals(2, reader.rowCount());
            assertArrayEquals(new long[]{5, 0, 0, 0}, reader.readRow(1).counts);
        }
        data.clear();
        SpectrogramArchive archive = new SpectrogramArchive();
        archive.append(new SpectrogramArchive.Part(live, 8, new CancellationToken()));
        data.replace(archive.window(0, 2, new CancellationToken(), ignored -> {}), archive, 0);
        assertEquals(2, data.rowCount());
        assertTrue(live.isFile());
        assertDirectOnly(live);
    }

    private void assertDirectOnly(File file) {
        String name = file.getName();
        assertFalse(SpectrogramCatalog.localFiles(app).contains(file));
        assertFalse(new File(new File(app.getFilesDir(), "spectrograms"), name).exists());
        for (String store : new String[]{"pending-aswf", "published-aswf", "live-aswf-documents"})
            assertFalse(store, app.getSharedPreferences(store, Context.MODE_PRIVATE).contains(name));
    }

    @Test public void truncatedFileCannotBeExtendedWithAnUnverifiedGap() throws Exception {
        workingFolder(true);
        Session session = new Session();
        File original = session.start();
        try (java.io.RandomAccessFile foreign = new java.io.RandomAccessFile(original, "rw")) {
            foreign.setLength(64);
        }
        session.send(20, 10, START + 10000);
        session.expect("closed");
        session.expect("failed");
        session.stop();
        assertEquals(64, original.length());
        assertTrue(SpectrogramStorage.interrupted(app).contains(original));
        assertDirectOnly(original);
    }

    @Test public void renamedActiveFileStopsWithoutWritingIntoReplacement() throws Exception {
        workingFolder(false);
        Session session = new Session();
        File original = session.start();
        File moved = new File(folder, title + "-moved.aswf");
        Os.rename(original.getPath(), moved.getPath());
        byte[] foreign = {12, 55};
        try (FileOutputStream stream = new FileOutputStream(original)) { stream.write(foreign); }
        session.send(20, 10, START + 10000);
        session.expect("closed");
        session.expect("failed");
        session.stop();
        assertFalse(session.recorder.acceptingFrames());
        assertArrayEquals(foreign, bytes(original));
        try (aswf8.AswfReader reader = aswf8.AswfReader.openLive(moved.getPath())) {
            assertEquals(1, reader.rowCount());
            assertArrayEquals(new long[]{5, 0, 0, 0}, reader.readRow(0).counts);
        }
        assertDirectOnly(original);
    }

    @Test public void interruptedDirectRecordingRecoversOnCopyAndPreservesSource() throws Exception {
        workingFolder(true);
        Session session = new Session();
        File original = session.start();
        assertFalse(SpectrogramStorage.interrupted(app).contains(original));
        java.lang.reflect.Field field = SpectrogramRecorder.class.getDeclaredField("writer");
        field.setAccessible(true);
        ((aswf8.AswfWriter.WriterSession) field.get(session.recorder)).close();
        session.send(20, 10, START + 10000);
        session.expect("closed");
        session.expect("failed");
        session.stop();
        assertTrue(SpectrogramStorage.interrupted(app).contains(original));
        assertFalse(SpectrogramCatalog.resumable(app, "direct-test-device").contains(original));
        byte[] before = bytes(original);
        File staged = SpectrogramRecovery.recoverCopy(app, original);
        try {
            try (aswf8.AswfReader reader = aswf8.AswfReader.open(staged.getPath())) {
                assertTrue(reader.isComplete());
                assertEquals(1, reader.rowCount());
                assertArrayEquals(new long[]{5, 0, 0, 0}, reader.readRow(0).counts);
            }
            assertArrayEquals(before, bytes(original));
        } finally { SpectrogramStorage.abandonRecovery(app, staged); }
    }

    @Test public void onlyPrimarySystemTreeIsEligibleForDirectDocuments() {
        String authority = "com.android.externalstorage.documents";
        assertTrue(SpectrogramDirect.localTree(android.provider.DocumentsContract
                .buildTreeDocumentUri(authority, "primary:Documents/AtomSpectra")));
        assertFalse(SpectrogramDirect.localTree(android.provider.DocumentsContract
                .buildTreeDocumentUri(authority, "A084-0400:Documents/AtomSpectra")));
        assertFalse(SpectrogramDirect.localTree(android.provider.DocumentsContract
                .buildTreeDocumentUri("other.provider", "primary:Documents/AtomSpectra")));
        assertFalse(SpectrogramDirect.localTree(Uri.parse("file://host/shared")));
    }

    @Test public void resumeRejectsReplacedInvalidFileWithoutChangingEitherVersion() throws Exception {
        replacement(false);
    }

    @Test public void resumeRejectsReplacedForeignRecordingWithoutChangingEitherVersion() throws Exception {
        replacement(true);
    }

    private void replacement(boolean validForeign) throws Exception {
        workingFolder(false);
        Session session = new Session();
        File live = session.start();
        session.recorder.boundary(false, true);
        session.expect("closed");
        byte[] original = bytes(live);
        File backup = new File(folder, title + "-original-backup.aswf");
        Os.rename(live.getPath(), backup.getPath());
        if (validForeign) {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(live.getPath(), 4)) {
                writer.write(new long[]{99, 0, 0, 0}, 1000000);
                writer.complete();
            }
        } else {
            try (FileOutputStream out = new FileOutputStream(live)) {
                out.write("foreign data".getBytes(StandardCharsets.UTF_8));
            }
        }
        byte[] foreign = bytes(live);
        long inode = Os.stat(live.getPath()).st_ino;
        session.recorder.requestResume(live);
        session.send(15, 5, START + 6000);
        session.expect("closed");
        session.expect("failed");
        assertNotNull(session.error.get());
        session.stop();
        assertEquals(inode, Os.stat(live.getPath()).st_ino);
        assertArrayEquals(foreign, bytes(live));
        assertArrayEquals(original, bytes(backup));
    }

    @Test public void failedDirectReservationKeepsBytesAndRetryReleasesOwnership() throws Exception {
        workingFolder(false);
        File target = new File(folder, title + "-reservation.aswf");
        Uri uri = Uri.fromFile(target);
        byte[] original = "occupied destination".getBytes(StandardCharsets.UTF_8);
        try (FileOutputStream out = new FileOutputStream(target)) { out.write(original); }
        SpectrogramDirect unexpected = null;
        try {
            unexpected = SpectrogramDirect.acquire(app, target, uri, true);
            fail("An occupied direct destination must not be opened for creation");
        } catch (IOException expected) {
            // The failed reservation has to release the path for a later direct writer.
        } finally {
            if (unexpected != null) unexpected.close();
        }
        assertArrayEquals(original, bytes(target));
        assertTrue(target.delete());
        SpectrogramDirect direct = null;
        byte[] written = {17, 34, 51, 68, (byte) 255};
        try {
            direct = SpectrogramDirect.acquire(app, target, uri, true);
            assertTrue(target.isFile());
            direct.output.write(written);
            direct.output.flush();
            direct.wrote();
            direct.checkUnchanged();
            assertEquals(written.length, direct.output.getChannel().size());
            // Opening an invalid ASWF header must release the borrowed writer descriptor.
            assertThrows(IOException.class, () -> SpectrogramDirect.read(target, true, false));
        } finally {
            if (direct != null) direct.close();
        }
        assertArrayEquals(written, bytes(target));
        // The same failure on the independent read path must release its reservation too.
        assertThrows(IOException.class, () -> SpectrogramDirect.read(target, false, false));
        try (SpectrogramDirect reopened = SpectrogramDirect.acquire(app, target, uri, false)) {
            assertDirectAcquireBusy(target, uri);
        }
        assertArrayEquals(written, bytes(target));
        try (SpectrogramDirect reopenedAgain = SpectrogramDirect.acquire(app, target, uri, false)) {
            assertTrue(reopenedAgain.file.isFile());
        }
        assertArrayEquals(written, bytes(target));
    }

    @Test public void closedDirectWriterStaysOwnedUntilLiveReaderCloses() throws Exception {
        workingFolder(false);
        Session session = new Session();
        File live = session.start();
        Uri uri = Uri.fromFile(live);
        aswf8.AswfReader snapshot = null;
        try {
            snapshot = SpectrogramDirect.read(live, true, false);
            assertFalse(snapshot.isComplete());
            assertEquals(1, snapshot.rowCount());
            session.recorder.boundary(false, true);
            session.expect("closed");
            assertNull(session.error.get());
            assertCompleteSingleRow(live);
            assertDirectAcquireBusy(live, uri);
        } finally {
            if (snapshot != null) snapshot.close();
        }
        SpectrogramDirect reopened = null;
        try {
            reopened = SpectrogramDirect.acquire(app, live, uri, false);
            assertDirectAcquireBusy(live, uri);
        } finally {
            if (reopened != null) reopened.close();
        }
        try (SpectrogramDirect reopenedAgain = SpectrogramDirect.acquire(app, live, uri, false)) {
            assertDirectCompleteSingleRow(live);
        }
        assertCompleteSingleRow(live);
    }

    @Test public void lostDescriptorFailsSharedReadsAndReleasesWriterForRetry() throws Exception {
        workingFolder(false);
        Session session = new Session();
        File file = session.start();
        session.recorder.boundary(false, true);
        session.expect("closed");
        Uri uri = Uri.fromFile(file);
        byte[] before = bytes(file);
        SpectrogramDirect owner = SpectrogramDirect.acquire(app, file, uri, false);
        try (SpectrogramDirect writer = owner;
             aswf8.AswfReader reader = SpectrogramDirect.read(file, false, false)) {
            assertSame(writer, SpectrogramDirect.active(uri));
            assertNull(SpectrogramDirect.active(Uri.fromFile(new File(folder, "elsewhere.aswf"))));
            assertTrue(writer.available() > 0);
            assertEquals(1, reader.rowCount());
            // Invalidate only the shared input. Neither failed read may take
            // ownership of the live writer or leave an extra reader behind.
            writer.input.close();
            IOException read = assertThrows(IOException.class, () -> reader.readRow(0));
            assertTrue(read.toString(), read.getCause() instanceof android.system.ErrnoException);
            IOException open = assertThrows(IOException.class, () -> SpectrogramDirect.read(file, false, false));
            assertTrue(open.toString(), open.getCause() instanceof android.system.ErrnoException);
            assertDirectAcquireBusy(file, uri);
        }
        owner.close();
        IOException space = assertThrows(IOException.class, owner::available);
        assertTrue(space.toString(), space.getCause() instanceof android.system.ErrnoException);
        assertNull(SpectrogramDirect.active(uri));
        try (SpectrogramDirect retry = SpectrogramDirect.acquire(app, file, uri, false)) {
            assertDirectCompleteSingleRow(file);
        }
        assertArrayEquals(before, bytes(file));
    }

    @Test public void sharedReadersDeferReopenAndRejectForeignResumeIdentity() throws Exception {
        workingFolder(true);
        Session session = new Session();
        File file = session.start();
        session.recorder.boundary(false, true);
        session.expect("closed");
        Uri uri = Uri.fromFile(file);
        byte[] before = bytes(file);
        List<File> series = java.util.Collections.singletonList(file);
        assertFalse(SpectrogramStorage.canResume(app, series, "foreign-device"));
        assertTrue(SpectrogramStorage.canResume(app, series, "direct-test-device"));
        try (SpectrogramDirect owner = SpectrogramDirect.acquire(app, file, uri, false);
             aswf8.AswfReader first = SpectrogramDirect.read(file, false, false);
             aswf8.AswfReader second = SpectrogramDirect.read(file, false, false)) {
            owner.close();
            first.close();
            assertNull(SpectrogramDirect.active(uri));
            assertEquals("ASWF busy", assertThrows(IOException.class,
                    () -> SpectrogramDirect.read(file, true, false)).getMessage());
            assertDirectAcquireBusy(file, uri);
            assertArrayEquals(new long[]{5, 0, 0, 0}, second.readRow(0).counts);
        }
        assertTrue(SpectrogramStorage.canResume(app, series, "direct-test-device"));
        assertArrayEquals(before, bytes(file));
    }

    @Test public void independentReadReservationsBlockWriterUntilLastRelease() throws Exception {
        workingFolder(false);
        Session session = new Session();
        File live = session.start();
        Uri uri = Uri.fromFile(live);
        Closeable rejected = null;
        try {
            rejected = SpectrogramDirect.reserveRead(uri);
            fail("An active direct writer must reject another read reservation");
        } catch (IOException expected) {
            // The writer still owns the destination until its journal is closed.
        } finally {
            if (rejected != null) rejected.close();
        }
        session.recorder.boundary(false, true);
        session.expect("closed");
        assertNull(session.error.get());
        byte[] recorded = bytes(live);
        assertCompleteSingleRow(live);
        Closeable first = null, second = null;
        SpectrogramDirect reopened = null;
        try {
            first = SpectrogramDirect.reserveRead(uri);
            second = SpectrogramDirect.reserveRead(uri);
            assertDirectAcquireBusy(live, uri);
            first.close();
            first = null;
            assertDirectAcquireBusy(live, uri);
            second.close();
            second = null;
            reopened = SpectrogramDirect.acquire(app, live, uri, false);
        } finally {
            if (first != null) first.close();
            if (second != null) second.close();
            if (reopened != null) reopened.close();
        }
        assertArrayEquals(recorded, bytes(live));
        assertCompleteSingleRow(live);
        try (SpectrogramDirect again = SpectrogramDirect.acquire(app, live, uri, false)) {
            assertDirectCompleteSingleRow(live);
        }
        assertArrayEquals(recorded, bytes(live));
        assertCompleteSingleRow(live);
    }

    @Test public void failedContinuationRegistrationDoesNotReopenCompletedJournal() throws Exception {
        workingFolder(true);
        Session session = new Session();
        File file = session.start();
        session.stop();
        assertNull(session.error.get());
        byte[] before = bytes(file);
        Uri target = SpectrogramDirect.target(app, file);
        assertNotNull(target);
        assertFalse(SpectrogramDirect.interrupted(app, file));
        Context refused = SpectrogramPublicationRetryTest.onCommit(app, "aswf-direct", () -> false);
        try (SpectrogramDirect direct = SpectrogramDirect.acquire(app, file, target, false);
             aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.resumeDocument(
                     direct.input.getChannel(), direct.output.getChannel())) {
            assertEquals(1, writer.rowCount());
            direct.wrote();
            assertThrows(IOException.class, () -> direct.markResuming(refused));
        }
        assertArrayEquals(before, bytes(file));
        assertFalse(SpectrogramDirect.interrupted(app, file));
        assertFalse(SpectrogramStorage.interrupted(app).contains(file));
        Session retry = new Session();
        retry.recorder.requestResume(file);
        retry.send(15, 5, START + 6000);
        retry.expect("opened");
        retry.send(21, 10, START + 11000);
        retry.expect("updated");
        retry.stop();
        assertNull(retry.error.get());
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(file.getPath())) {
            assertEquals(2, reader.rowCount());
            assertEquals(6, reader.readRow(1).counts[0]);
        }
    }

    @Test public void safDirectCommitFailuresReportErrorsAndUnknownUriIsUnselected() throws Exception {
        Uri tree = SpectrogramTestDocuments.grant(app);
        DocumentFile folder = DocumentFile.fromTreeUri(app, tree);
        assertNotNull(folder);
        String name = title + "-journal.aswf";
        DocumentFile document = null;
        SpectrogramDirect direct = null;
        try {
            document = folder.createFile("application/octet-stream", name);
            assertNotNull(document);
            Uri uri = document.getUri();
            File identity = new File(new File(app.getFilesDir(), "aswf-documents"), name);
            direct = SpectrogramDirect.acquire(app, identity, uri, true);
            assertNull(SpectrogramDirect.selected(app, Uri.parse("content://unknown/" + UUID.randomUUID())));
            Context refused = SpectrogramPublicationRetryTest.onCommit(app, "aswf-direct", () -> false);
            SpectrogramDirect open = direct;
            assertEquals("Cannot register ASWF continuation", assertThrows(IOException.class,
                    () -> open.markResuming(refused)).getMessage());
            assertTrue("An existing active journal must remain active", SpectrogramDirect.interrupted(app, identity));
            direct.close();
            direct = null;
            assertEquals("Cannot close recording journal", assertThrows(IOException.class,
                    () -> SpectrogramDirect.finished(refused, identity)).getMessage());
            SharedPreferences prefs = app.getSharedPreferences("aswf-direct", Context.MODE_PRIVATE);
            assertFalse(prefs.contains("writing/" + name));
            assertTrue(prefs.contains(name));
            assertTrue(prefs.contains("id/" + name));
            assertTrue(document.exists());
        } finally {
            try {
                if (direct != null) direct.close();
            } finally { cleanupDirectDocument(document, name); }
        }
    }

    @Test public void nonEmptySafDestinationIsRejectedWithoutRegistration() throws Exception {
        Uri tree = SpectrogramTestDocuments.grant(app);
        DocumentFile folder = DocumentFile.fromTreeUri(app, tree);
        assertNotNull(folder);
        String name = title + "-occupied.aswf";
        DocumentFile document = null;
        SpectrogramDirect unexpected = null;
        try {
            document = folder.createFile("application/octet-stream", name);
            assertNotNull(document);
            Uri uri = document.getUri();
            try (OutputStream out = app.getContentResolver().openOutputStream(uri)) {
                assertNotNull(out);
                out.write(new byte[]{17, 34, 51});
            }
            File identity = new File(new File(app.getFilesDir(), "aswf-documents"), name);
            try {
                unexpected = SpectrogramDirect.acquire(app, identity, uri, true);
                fail("A non-empty SAF destination must not be opened for creation");
            } catch (IOException expected) {
                assertEquals("Not an empty regular ASWF destination", expected.getMessage());
            }
            try (InputStream input = app.getContentResolver().openInputStream(uri)) {
                assertNotNull(input);
                assertEquals(17, input.read());
                assertEquals(34, input.read());
                assertEquals(51, input.read());
                assertEquals(-1, input.read());
            }
            assertFalse(app.getSharedPreferences("aswf-direct", Context.MODE_PRIVATE).contains(name));
        } finally {
            try {
                if (unexpected != null) unexpected.close();
            } finally { cleanupDirectDocument(document, name); }
        }
    }

    @Test public void competingSafLockReleasesDirectAcquisitionAndPreservesDocument() throws Exception {
        Uri tree = SpectrogramTestDocuments.grant(app);
        DocumentFile folder = DocumentFile.fromTreeUri(app, tree);
        assertNotNull(folder);
        String name = title + "-locked.aswf";
        DocumentFile document = null;
        SpectrogramDirect unexpected = null, reopened = null;
        try {
            document = folder.createFile("application/octet-stream", name);
            assertNotNull(document);
            Uri uri = document.getUri();
            File identity = new File(new File(app.getFilesDir(), "aswf-documents"), name);
            try (ParcelFileDescriptor.AutoCloseOutputStream owner = new ParcelFileDescriptor.AutoCloseOutputStream(
                         app.getContentResolver().openFileDescriptor(uri, "rw"));
                 FileLock held = owner.getChannel().tryLock(1L << 62, 1, false)) {
                assertNotNull(held);
                try {
                    unexpected = SpectrogramDirect.acquire(app, identity, uri, true);
                    fail("A competing lock must reject direct acquisition");
                } catch (IOException | java.nio.channels.OverlappingFileLockException expected) {
                    if (expected instanceof IOException)
                        assertEquals("ASWF file is in use", expected.getMessage());
                }
                assertTrue(held.isValid());
                assertFalse(app.getSharedPreferences("aswf-direct", Context.MODE_PRIVATE).contains(name));
            }
            reopened = SpectrogramDirect.acquire(app, identity, uri, true);
            assertNotNull(reopened);
            assertEquals(identity, reopened.file);
        } finally {
            try {
                if (unexpected != null) unexpected.close();
                if (reopened != null) reopened.close();
            } finally { cleanupDirectDocument(document, name); }
        }
    }

    private void cleanupDirectDocument(DocumentFile document, String name) throws Exception {
        SharedPreferences.Editor edit = app.getSharedPreferences("aswf-direct", Context.MODE_PRIVATE).edit();
        assertTrue(edit.remove(name).remove("id/" + name).remove("writing/" + name).commit());
        if (document != null && document.exists()) assertTrue(document.delete());
    }

    private void assertDirectAcquireBusy(File file, Uri uri) throws Exception {
        SpectrogramDirect acquired = null;
        try {
            acquired = SpectrogramDirect.acquire(app, file, uri, false);
            fail("Direct acquisition should remain blocked by ownership");
        } catch (IOException expected) {
            assertEquals("ASWF busy", expected.getMessage());
        } finally {
            if (acquired != null) acquired.close();
        }
    }

    private static void assertCompleteSingleRow(File file) throws Exception {
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(file.getPath())) {
            assertSingleCompleteRow(reader);
        }
    }

    private static void assertDirectCompleteSingleRow(File file) throws Exception {
        try (aswf8.AswfReader reader = SpectrogramDirect.read(file, false, false)) {
            assertSingleCompleteRow(reader);
        }
    }

    private static void assertSingleCompleteRow(aswf8.AswfReader reader) throws Exception {
        assertTrue(reader.isComplete());
        assertEquals(1, reader.rowCount());
        assertArrayEquals(new long[]{5, 0, 0, 0}, reader.readRow(0).counts);
    }

    private static byte[] bytes(File file) throws Exception {
        try (FileInputStream in = new FileInputStream(file); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int n;
            while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
            return out.toByteArray();
        }
    }

    @After public void cleanup() throws Exception {
        try {
            for (SpectrogramRecorder recorder : recorders) {
                if (stopped.contains(recorder)) continue;
                CountDownLatch done = new CountDownLatch(1);
                recorder.shutdown(done::countDown);
                assertTrue(done.await(15, TimeUnit.SECONDS));
            }
            data.clear();
        } finally {
            if (settings != null) {
                SharedPreferences.Editor edit = settings.edit();
                if (hadDirectory) edit.putString(Constants.CONFIG.CONF_DIRECTORY_SELECTED, oldDirectory);
                else edit.remove(Constants.CONFIG.CONF_DIRECTORY_SELECTED);
                if (hadTitle) edit.putString(SpectrogramName.PREFERENCE, oldTitle);
                else edit.remove(SpectrogramName.PREFERENCE);
                assertTrue(edit.commit());
            }
            if (folder != null && folder.isDirectory()) {
                File[] files = folder.listFiles();
                assertNotNull(files);
                SharedPreferences direct = app.getSharedPreferences("aswf-direct", Context.MODE_PRIVATE);
                SharedPreferences catalog = app.getSharedPreferences("aswf-series", Context.MODE_PRIVATE);
                SharedPreferences.Editor clear = direct.edit(), series = catalog.edit();
                SharedPreferences.Editor origins = app.getSharedPreferences("aswf-native", Context.MODE_PRIVATE).edit();
                for (File file : files) {
                    assertEquals(folder.getCanonicalFile(), file.getParentFile().getCanonicalFile());
                    String name = file.getName();
                    String id = SpectrogramCatalog.id(app, file);
                    if (id != null && catalog.contains(id)) {
                        String parts = catalog.getString(id, "");
                        if (!parts.isEmpty() && java.util.Arrays.stream(parts.split("\n"))
                                .allMatch(p -> p.startsWith(title))) series.remove(id);
                    }
                    clear.remove(name).remove("id/" + name).remove("writing/" + name);
                    if (name.startsWith(title)) origins.remove(name);
                    assertTrue(file.delete());
                }
                assertTrue(clear.commit());
                assertTrue(series.commit());
                assertTrue(origins.commit());
                assertTrue(folder.delete());
            }
        }
    }
}
