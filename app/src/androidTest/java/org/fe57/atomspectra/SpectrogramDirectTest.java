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
        final SpectrogramRecorder recorder;
        Session() { this(app); }
        Session(SpectrogramRecorder.RowWrite write) {
            recorder = new SpectrogramRecorder(app, this, file -> Long.MAX_VALUE, write);
            recorders.add(recorder);
        }
        Session(Context context) {
            recorder = new SpectrogramRecorder(context, this);
            recorders.add(recorder);
        }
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

    @Test public void truncatedDirectRowCannotBePublishedOrRemoveRecoveryMarker() throws Exception {
        workingFolder(false);
        for (long keep : new long[]{0, 1}) {
            Session session = new Session((writer, row) -> {
                writer.write(row);
                // Simulate an external truncate in the interval before the length is sampled.
                File file = data.archive().tail().file;
                try (java.io.RandomAccessFile external = new java.io.RandomAccessFile(file, "rw")) {
                    if (external.length() <= keep) throw new IOException("Missing test row");
                    external.setLength(keep);
                }
            });
            session.send(10, 0, START);
            session.expect("opened");
            File file = data.archive().tail().file;
            assertEquals(file, SpectrogramDirect.active(Uri.fromFile(file)).file);
            session.send(15, 5, START + 5000);
            session.stop();
            assertEquals("Closing must not append a trailer after truncation", keep, file.length());
            session.expect("closed");
            session.expect("failed");
            assertTrue(session.error.get() instanceof IOException);
            assertEquals("ASWF length changed", session.error.get().getMessage());
            assertTrue(session.events.isEmpty());
            assertTrue(SpectrogramDirect.interrupted(app, file));
            assertNull(SpectrogramDirect.active(Uri.fromFile(file)));
            assertEquals(0, data.takeSnapshot().rowCount());
            data.clear();
        }
    }

    @Test public void lostHeaderCannotPassTheInitialLengthCheck() throws Exception {
        workingFolder(false);
        SpectrogramDirect direct = SpectrogramDirect.create(app, folder.getAbsolutePath(), title + "-header.aswf");
        File file = direct.file;
        try (SpectrogramDirect held = direct) {
            held.output.write(new byte[]{1, 2, 3});
            try (java.io.RandomAccessFile external = new java.io.RandomAccessFile(file, "rw")) {
                external.setLength(0);
                assertThrows(IOException.class, held::wrote);
                assertThrows(IOException.class, held::checkUnchanged);
            }
        }
        assertEquals(0, file.length());
        assertTrue(SpectrogramDirect.interrupted(app, file));
    }

    @Test public void unreadableDirectJournalReportsCloseFailureWithoutLosingCompletedRow() throws Exception {
        workingFolder(false);
        java.util.concurrent.atomic.AtomicBoolean refuse = new java.util.concurrent.atomic.AtomicBoolean();
        IllegalStateException unavailable = new IllegalStateException("Cannot read direct recording journal");
        AtomicReference<Throwable> escaped = new AtomicReference<>();
        Context context = new android.app.Application() {
            { attachBaseContext(app); }
            @Override public Context getApplicationContext() { return this; }
            @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                if ("aswf-direct".equals(name) && refuse.compareAndSet(true, false)) {
                    Thread.currentThread().setUncaughtExceptionHandler((thread, error) -> escaped.set(error));
                    throw unavailable;
                }
                return super.getSharedPreferences(name, mode);
            }
        };
        Session session = new Session(context);
        File file = session.start();
        assertEquals(folder.getCanonicalFile(), file.getParentFile().getCanonicalFile());
        refuse.set(true);
        session.stop();
        assertFalse("Journal was never accessed", refuse.get());
        assertSame("Recorder must notify its listener of the storage failure", unavailable, session.error.get());
        assertEquals(0, unavailable.getSuppressed().length);
        assertNull(escaped.get());
        session.expect("closed");
        session.expect("failed");
        assertTrue(session.events.isEmpty());
        assertTrue(SpectrogramDirect.interrupted(app, file));
        assertNull(SpectrogramDirect.active(Uri.fromFile(file)));
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(file.getPath())) {
            assertTrue(reader.isComplete());
            assertEquals(1, reader.rowCount());
            assertArrayEquals(new long[]{5, 0, 0, 0}, reader.readRow(0).counts);
        }
        SpectrogramDirect.finished(app, file);
        assertFalse(SpectrogramDirect.interrupted(app, file));

        data.clear();
        Session invalid = new Session(context);
        File prefix = invalid.start();
        refuse.set(true);
        invalid.send(-1, 10, START + 10000);
        invalid.stop();
        invalid.expect("closed");
        invalid.expect("failed");
        assertTrue(invalid.events.isEmpty());
        assertEquals("Negative device count", invalid.error.get().getMessage());
        assertArrayEquals(new Throwable[]{unavailable}, invalid.error.get().getSuppressed());
        assertNull(escaped.get());
        assertTrue(SpectrogramDirect.interrupted(app, prefix));
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(prefix.getPath())) {
            assertTrue(reader.isComplete());
            assertEquals(1, reader.rowCount());
        }
        SpectrogramDirect.finished(app, prefix);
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

    // Keep the real document adapter, whose size callback the codec normally
    // calls only during open. Reopening a closed input would fail in pread first.
    private static aswf8.AswfReader.Document sharedDocument(aswf8.AswfReader reader) throws Exception {
        Object value = reader;
        for (String name : new String[]{"reader", "file", "channel"}) {
            java.lang.reflect.Field field = value.getClass().getDeclaredField(name);
            field.setAccessible(true);
            value = field.get(value);
        }
        return (aswf8.AswfReader.Document) value;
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
            SpectrogramMetadataCache.Document listing =
                    new SpectrogramMetadataCache.Document(uri, file.length(), file.lastModified());
            android.os.CancellationSignal signal = new android.os.CancellationSignal();
            assertNull(writer.header);
            assertNull(SpectrogramMetadataCache.read(app, listing, signal));
            writer.header = SpectrogramMetadata.aswfHeader(8, reader.metadata());
            SpectrogramMetadataCache.Update update = SpectrogramMetadataCache.read(app, listing, signal);
            assertNotNull(update);
            assertSame(writer.header, update.header);
            assertEquals(uri, update.file.uri);
            assertEquals(-1, update.file.size);
            assertEquals(0, update.file.modified);
            assertTrue(writer.available() > 0);
            assertEquals(1, reader.rowCount());
            aswf8.AswfReader.Document document = sharedDocument(reader);
            assertEquals(before.length, document.size());
            byte[] sentinel = {5, 6, 7};
            assertEquals(0, document.read(0, sentinel, 1, 0));
            assertEquals(-1, document.read(before.length, sentinel, 1, 1));
            assertArrayEquals(new byte[]{5, 6, 7}, sentinel);
            assertEquals(1, document.read(0, sentinel, 1, 1));
            assertArrayEquals(new byte[]{5, before[0], 7}, sentinel);
            // Invalidate only the shared input. No failed read may take
            // ownership of the live writer or leave an extra reader behind.
            writer.input.close();
            IOException size = assertThrows(IOException.class, document::size);
            assertTrue(size.toString(), size.getCause() instanceof android.system.ErrnoException);
            assertEquals(android.system.OsConstants.EBADF,
                    ((android.system.ErrnoException) size.getCause()).errno);
            assertSame(writer, SpectrogramDirect.active(uri));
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

    @Test public void resumeRechecksIdentitySeriesAndCountsUnderTheWriterLock() throws Exception {
        workingFolder(false);
        Session recording = new Session();
        File original = recording.start();
        recording.recorder.boundary(false, true);
        recording.expect("closed");
        recording.stop();
        Uri uri = Uri.fromFile(original);
        String identityKey = "id/" + original.getName();
        SharedPreferences records = app.getSharedPreferences("aswf-direct", Context.MODE_PRIVATE);
        SharedPreferences catalog = app.getSharedPreferences("aswf-series", Context.MODE_PRIVATE);
        String identity = records.getString(identityKey, null);
        String series = SpectrogramCatalog.id(app, original);
        assertNotNull(identity);
        assertNotNull(series);
        byte[] before = bytes(original);
        File other = new File(folder, title + "-other.aswf");
        try (aswf8.AswfReader prior = aswf8.AswfReader.open(original.getPath());
             aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(
                     other.getPath(), prior.metadata(), 4, new long[]{10, 2, 0, 0})) {
            writer.write(aswf8.Spectrum.of((START + 5000) * 10000L, 5000000L, 1, 0, 0,
                    new long[]{8, 0, 0, 0}, null, null));
            writer.complete();
        }
        byte[] replacement = bytes(other);
        for (String change : new String[]{"identity", "series", "counts"}) {
            java.util.concurrent.atomic.AtomicInteger reads = new java.util.concurrent.atomic.AtomicInteger();
            Context racing = new android.content.ContextWrapper(app) {
                @Override public Context getApplicationContext() { return this; }
                @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                    if (!"aswf-direct".equals(name)) return super.getSharedPreferences(name, mode);
                    return (SharedPreferences) java.lang.reflect.Proxy.newProxyInstance(getClassLoader(),
                            new Class<?>[]{SharedPreferences.class}, (proxy, method, args) -> {
                                // First the preflight reader validates the ID. The writer then looks
                                // it up again, leaving a deterministic window before acquiring the lock.
                                if ("getString".equals(method.getName()) && identityKey.equals(args[0])
                                        && reads.incrementAndGet() == 2) {
                                    if ("identity".equals(change))
                                        assertTrue(records.edit().putString(identityKey, "changed").commit());
                                    else if ("series".equals(change))
                                        assertTrue(catalog.edit().remove(series).commit());
                                    else Os.rename(other.getPath(), original.getPath());
                                }
                                return method.invoke(records, args);
                            });
                }
            };
            Session retry = new Session(racing);
            try {
                retry.recorder.requestResume(original);
                retry.send(15, 5, START + 6000);
                retry.expect("closed");
                retry.expect("failed");
                retry.stop();
                assertEquals(2, reads.get());
                assertEquals(change, app.getString(R.string.spg_resume_unavailable), retry.error.get().getMessage());
                assertNull(SpectrogramDirect.active(uri));
                assertFalse(SpectrogramDirect.interrupted(app, original));
                assertArrayEquals("counts".equals(change) ? replacement : before, bytes(original));
            } finally {
                assertTrue(records.edit().putString(identityKey, identity).commit());
                assertTrue(catalog.edit().putString(series, original.getName()).commit());
            }
        }
    }

    @Test public void orphanedRegistrationCannotResumeOrClaimANamesake() throws Exception {
        workingFolder(false);
        Session session = new Session();
        File file = session.start();
        session.recorder.boundary(false, true);
        session.expect("closed");
        byte[] before = bytes(file);
        Uri actual = Uri.fromFile(file);
        File namesake = new File(app.getCacheDir(), file.getName());
        SharedPreferences records = app.getSharedPreferences("aswf-direct", Context.MODE_PRIVATE);
        String identityKey = "id/" + file.getName();
        String id = records.getString(identityKey, null);
        assertNotNull(id);
        assertNull(SpectrogramDirect.selected(app, actual));
        assertNull(SpectrogramDirect.target(app, namesake));
        String key = "writing/" + file.getName();
        try {
            assertTrue(records.edit().remove(identityKey).putBoolean(key, true).commit());
            assertFalse(SpectrogramDirect.interrupted(app, namesake));
            assertTrue(SpectrogramDirect.interrupted(app, file));
            assertEquals("Missing ASWF identity", assertThrows(IOException.class,
                    () -> SpectrogramDirect.acquire(app, file, actual, false)).getMessage());
            assertEquals("ASWF recording was replaced", assertThrows(IOException.class,
                    () -> SpectrogramDirect.read(file, false, false)).getMessage());
            assertNull(SpectrogramDirect.active(actual));
        } finally {
            assertTrue(records.edit().putString(identityKey, id).remove(key).commit());
        }
        try (SpectrogramDirect retry = SpectrogramDirect.acquire(app, file, actual, false)) {
            assertEquals(id, retry.id);
            assertDirectCompleteSingleRow(file);
        }
        assertArrayEquals(before, bytes(file));
    }

    @Test public void interruptionListSkipsMissingLocalFileAndRejectsAnUnboundDocument() throws Exception {
        String name = title + "-missing.aswf";
        File missing = new File(folder, name);
        File document = new File(new File(app.getFilesDir(), "aswf-documents"), name);
        Uri uri = Uri.parse("content://unavailable/" + name);
        SharedPreferences records = app.getSharedPreferences("aswf-direct", Context.MODE_PRIVATE);
        try {
            assertTrue(records.edit().putBoolean("writing/" + name, true)
                    .putString(name, Uri.fromFile(missing).toString())
                    .putString("id/" + name, "original").commit());
            List<File> local = new ArrayList<>();
            SpectrogramDirect.addInterrupted(app, local);
            assertFalse(local.contains(missing));
            assertTrue(records.edit().putString(name, uri.toString()).commit());
            assertEquals(document, SpectrogramDirect.selected(app, uri));
            List<File> remote = new ArrayList<>();
            SpectrogramDirect.addInterrupted(app, remote);
            assertTrue(remote.contains(document));
            String recovered = "recovered-original-" + title;
            SharedPreferences catalog = app.getSharedPreferences("aswf-series", Context.MODE_PRIVATE);
            try {
                assertTrue(catalog.edit().putString(recovered, name).commit());
                assertTrue(SpectrogramCatalog.alreadyRecovered(app, document));
                remote.clear();
                SpectrogramDirect.addInterrupted(app, remote);
                assertFalse(remote.contains(document));
            } finally {
                assertTrue(catalog.edit().remove(recovered).commit());
            }
            assertTrue(records.edit().remove(name).commit());
            assertNull(SpectrogramDirect.selected(app, uri));
            assertEquals("Missing ASWF document", assertThrows(IOException.class,
                    () -> SpectrogramDirect.read(document, true, false)).getMessage());
            assertFalse(document.exists());
        } finally {
            cleanupDirectDocument(null, name);
        }
    }

    @Test public void replacedJournalEntryIsDeferredUntilTheNextScan() throws Exception {
        File file = new File(folder, title + ".aswf");
        Uri uri = Uri.fromFile(file);
        try (SpectrogramDirect writer = SpectrogramDirect.acquire(app, file, uri, true)) {
            assertEquals(uri, SpectrogramDirect.target(app, file));
        }
        String id = "id/" + file.getName();
        Context replaced = new android.content.ContextWrapper(app) {
            @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                SharedPreferences preferences = super.getSharedPreferences(name, mode);
                if (!"aswf-direct".equals(name)) return preferences;
                return (SharedPreferences) java.lang.reflect.Proxy.newProxyInstance(getClassLoader(),
                        new Class<?>[]{SharedPreferences.class}, (proxy, method, args) -> {
                            Object value = method.invoke(preferences, args);
                            if ("getAll".equals(method.getName()))
                                assertTrue(preferences.edit().putString(id, "replacement").commit());
                            return value;
                        });
            }
        };
        List<File> interrupted = new ArrayList<>();
        SpectrogramDirect.addInterrupted(replaced, interrupted);
        assertFalse(interrupted.contains(file));
        SpectrogramDirect.addInterrupted(app, interrupted);
        assertTrue(interrupted.contains(file));
    }

    @Test public void failedCommitCannotRollBackANewerWriterRegistration() throws Exception {
        File file = new File(folder, title + ".aswf");
        Uri uri = Uri.fromFile(file);
        assertNull(SpectrogramDirect.target(app, file));
        SharedPreferences records = app.getSharedPreferences("aswf-direct", Context.MODE_PRIVATE);
        String id = "id/" + file.getName();
        Context refused = SpectrogramPublicationRetryTest.onCommit(app, "aswf-direct", () -> {
            assertNotNull(records.getString(id, null));
            assertTrue(records.edit().putString(id, "replacement").commit());
            return false;
        });
        assertEquals("Cannot register ASWF", assertThrows(IOException.class,
                () -> SpectrogramDirect.acquire(refused, file, uri, true)).getMessage());
        assertNull(SpectrogramDirect.active(uri));
        assertTrue(SpectrogramDirect.interrupted(app, file));
        try (SpectrogramDirect retry = SpectrogramDirect.acquire(app, file, uri, false)) {
            assertEquals("replacement", retry.id);
            assertEquals(0, retry.output.getChannel().size());
        }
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
            File alias = new File(folder, title + "-alias.aswf");
            assertEquals("ASWF busy", assertThrows(IOException.class,
                    () -> SpectrogramDirect.acquire(app, alias, uri, true)).getMessage());
            assertSame(owner, SpectrogramDirect.active(uri));
            assertNull(SpectrogramDirect.target(app, alias));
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

    @Test public void retargetingParentToOtherStorageDoesNotRedirectAnOpenRecording() throws Exception {
        File originalDir = new File(folder, "original");
        assertTrue(originalDir.mkdir());
        File externalCache = app.getExternalCacheDir();
        assertNotNull(externalCache);
        File external = new File(externalCache, title);
        assertTrue(external.mkdir());
        String name = title + "-relocated.aswf";
        File other = new File(external, name);
        assertTrue(other.createNewFile());
        File link = new File(folder, "selected");
        File original = new File(originalDir, name);
        File selected = new File(link, name);
        Uri uri = Uri.fromFile(selected);
        try {
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(other)) { out.write(99); }
            Os.symlink(originalDir.getPath(), link.getPath());
            try (SpectrogramDirect writer = SpectrogramDirect.acquire(app, selected, uri, true)) {
                writer.output.write(37);
                writer.wrote();
                writer.checkUnchanged();
                assertTrue(link.delete());
                Os.symlink(external.getPath(), link.getPath());
                assertEquals(1, selected.length());
                assertNotEquals("Test requires separate internal and external volumes",
                        Os.stat(original.getPath()).st_dev, Os.stat(selected.getPath()).st_dev);
                assertEquals("ASWF was moved or replaced", assertThrows(IOException.class,
                        writer::checkUnchanged).getMessage());
                assertSame(writer, SpectrogramDirect.active(uri));
            }
            assertNull(SpectrogramDirect.active(uri));
            assertArrayEquals(new byte[]{37}, bytes(original));
            assertArrayEquals(new byte[]{99}, bytes(other));
        } finally {
            if (link.exists()) assertTrue(link.delete());
            cleanupDirectDocument(null, name);
            assertTrue(other.delete());
            assertTrue(external.delete());
            if (original.exists()) assertTrue(original.delete());
            assertTrue(originalDir.delete());
        }
    }

    @Test public void safWriterRejectsRenamedAndUnlinkedOpenDocument() throws Exception {
        DocumentFile tree = DocumentFile.fromTreeUri(app, SpectrogramTestDocuments.grant(app));
        assertNotNull(tree);
        String name = "Run" + android.os.SystemClock.elapsedRealtimeNanos() + "Moving.aswf";
        DocumentFile document = tree.createFile("application/octet-stream", name);
        assertNotNull(document);
        Uri original = document.getUri();
        File identity = new File(new File(app.getFilesDir(), "aswf-documents"), name);
        try (SpectrogramDirect writer = SpectrogramDirect.acquire(app, identity, original, true)) {
            writer.output.write(37);
            writer.wrote();
            writer.checkUnchanged();
            assertTrue(document.renameTo(name.replace("Moving", "Moved")));
            assertEquals("ASWF was moved or replaced", assertThrows(IOException.class,
                    writer::checkUnchanged).getMessage());
            assertEquals(1L, document.length());
            assertTrue(document.delete());
            assertEquals(0L, Os.fstat(writer.output.getFD()).st_nlink);
            assertEquals("ASWF was moved or replaced", assertThrows(IOException.class,
                    writer::checkUnchanged).getMessage());
        } finally {
            cleanupDirectDocument(document, name);
        }
        assertNull(SpectrogramDirect.active(original));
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

    @Test public void missingAndNonRegularSafDescriptorsReleaseOwnershipForRetry() throws Exception {
        DocumentFile tree = DocumentFile.fromTreeUri(app, SpectrogramTestDocuments.grant(app));
        assertNotNull(tree);
        SharedPreferences records = app.getSharedPreferences("aswf-direct", Context.MODE_PRIVATE);
        for (String mode : new String[]{"NullHandle", "NonRegular"}) {
            String base = "Run" + System.nanoTime();
            String name = base + mode + ".aswf";
            File identity = new File(new File(app.getFilesDir(), "aswf-documents"), name);
            DocumentFile document = tree.createFile("application/octet-stream", name);
            assertNotNull(document);
            DocumentFile offline = null;
            try {
                Uri uri = document.getUri();
                offline = tree.createFile("text/plain", base + "Offline.txt");
                assertNotNull(offline);
                IOException error = assertThrows(IOException.class, () -> {
                    try (SpectrogramDirect unexpected = SpectrogramDirect.acquire(app, identity, uri, true)) {
                        fail("Acquired a missing or non-regular descriptor");
                    }
                });
                assertEquals(mode.equals("NullHandle") ? "No ASWF descriptor"
                        : "Not an empty regular ASWF destination", error.getMessage());
                assertFalse(records.contains(name) || records.contains("id/" + name)
                        || records.contains("writing/" + name));
                assertTrue(document.exists());
                assertEquals(0, document.length());
                if (mode.equals("NullHandle")) {
                    String bad = name + ".tmp";
                    assertTrue(records.edit().putString(bad, uri.toString()).commit());
                    try {
                        assertNull(SpectrogramDirect.selected(app, uri));
                        assertTrue(records.edit().putString(name, uri.toString()).commit());
                        assertEquals(identity, SpectrogramDirect.selected(app, uri));
                        IOException unreadable = assertThrows(IOException.class, () ->
                                SpectrogramDirect.read(identity, false, false));
                        assertEquals("Unreadable ASWF document", unreadable.getMessage());
                        assertEquals(identity, SpectrogramDirect.selected(app, uri));
                    } finally {
                        assertTrue(records.edit().remove(bad).remove(name).commit());
                    }
                }
                assertTrue(offline.delete());
                try (SpectrogramDirect retry = SpectrogramDirect.acquire(app, identity, uri, true)) {
                    assertEquals(retry.id, records.getString("id/" + name, null));
                    assertTrue(SpectrogramDirect.interrupted(app, identity));
                }
            } finally {
                if (offline != null && offline.exists()) assertTrue(offline.delete());
                cleanupDirectDocument(document, name);
            }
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

    @Test public void otherProcessLockPreventsDirectWritingAndEmptyCleanupUntilRelease() throws Exception {
        DocumentFile tree = DocumentFile.fromTreeUri(app, SpectrogramTestDocuments.grant(app));
        assertNotNull(tree);
        String name = "Run" + System.nanoTime() + "ForeignLock.aswf";
        File identity = new File(new File(app.getFilesDir(), "aswf-documents"), name);
        DocumentFile document = tree.createFile("application/octet-stream", name);
        assertNotNull(document);
        Uri uri = document.getUri();
        BlockingQueue<Integer> messages = new LinkedBlockingQueue<>();
        AtomicReference<android.os.ResultReceiver> release = new AtomicReference<>();
        android.os.ResultReceiver result = new android.os.ResultReceiver(null) {
            @Override protected void onReceiveResult(int code, android.os.Bundle data) {
                if (code == 1) {
                    data.setClassLoader(SpectrogramTestDocuments.class.getClassLoader());
                    release.set(data.getParcelable("release"));
                }
                messages.add(code);
            }
        };
        try {
            String host = InstrumentationRegistry.getInstrumentation().getContext().getPackageName();
            app.sendBroadcast(new android.content.Intent()
                    .setClassName(host, SpectrogramTestDocuments.Writer.class.getName())
                    .putExtra("file", name).putExtra("result", result));
            assertEquals(Integer.valueOf(1), messages.poll(10, TimeUnit.SECONDS));
            try (AutoCloseable unlock = () -> {
                release.get().send(0, null);
                assertEquals(Integer.valueOf(2), messages.poll(10, TimeUnit.SECONDS));
            }) {
                IOException busy = assertThrows(IOException.class, () -> {
                    try (SpectrogramDirect unexpected = SpectrogramDirect.acquire(app, identity, uri, true)) {
                        fail("Acquired a file locked by another process");
                    }
                });
                assertEquals("ASWF file is in use", busy.getMessage());
                SpectrogramStorage.discardEmpty(app, uri);
                assertTrue(document.exists());
                assertEquals(0, document.length());
                assertFalse(app.getSharedPreferences("aswf-direct", 0).contains(name));
            }
            try (SpectrogramDirect writer = SpectrogramDirect.acquire(app, identity, uri, true)) {
                assertEquals(uri, writer.uri);
            }
            SpectrogramDirect.finished(app, identity);
            SpectrogramStorage.discardEmpty(app, uri);
            assertFalse(document.exists());
        } finally {
            cleanupDirectDocument(document, name);
        }
    }

    @Test public void emptyLocalCleanupRefusesPathWhoseInodeDiffersFromOpenedFile() throws Exception {
        File empty = new File(folder, title + "-empty.aswf");
        assertTrue(empty.createNewFile());
        File link = new File(folder, title + "-link.aswf");
        Os.symlink(empty.getPath(), link.getPath());
        try {
            long targetInode = Os.stat(empty.getPath()).st_ino;
            long linkInode = Os.lstat(link.getPath()).st_ino;
            assertTrue("Test requires a directory entry with its own inode", targetInode != linkInode);
            try (InputStream input = new FileInputStream(link)) {
                assertEquals(-1, input.read());
            }
            SpectrogramStorage.discardEmpty(app, Uri.fromFile(link));
            assertTrue("The directory entry whose inode differs from the locked file must survive",
                    link.exists());
            assertEquals(linkInode, Os.lstat(link.getPath()).st_ino);
            assertTrue("The empty target must survive rejected cleanup", empty.isFile());
            assertEquals(targetInode, Os.stat(empty.getPath()).st_ino);
            assertEquals(0L, empty.length());
            try (InputStream input = new FileInputStream(empty)) {
                assertEquals(-1, input.read());
            }
        } finally {
            if (link.exists()) assertTrue(link.delete());
            if (empty.exists()) assertTrue(empty.delete());
        }
    }

    @Test public void safNonRegularWriterDoesNotAuthorizeEmptyDocumentCleanup() throws Exception {
        Uri tree = SpectrogramTestDocuments.grant(app);
        DocumentFile folder = DocumentFile.fromTreeUri(app, tree);
        assertNotNull(folder);
        long stamp = System.nanoTime() & Long.MAX_VALUE;
        String originalName = "Run" + stamp + "Direct-" + stamp + ".aswf";
        DocumentFile original = folder.createFile("application/octet-stream", originalName);
        assertNotNull(original);
        DocumentFile probe = null;
        try {
            probe = folder.createFile("application/octet-stream", originalName + ".probe");
            assertNotNull(probe);
            Uri probeUri = probe.getUri();
            // The existing Direct probe serves /dev/null in place of the locked original.
            try (ParcelFileDescriptor.AutoCloseOutputStream owner = new ParcelFileDescriptor.AutoCloseOutputStream(
                         app.getContentResolver().openFileDescriptor(original.getUri(), "rw"));
                 FileLock held = owner.getChannel().tryLock(1L << 62, 1, false)) {
                assertNotNull("The fixture requires an active lock on the original document", held);
                assertTrue(probe.exists());
                assertEquals(0L, probe.length());
                try (InputStream input = app.getContentResolver().openInputStream(probeUri)) {
                    assertNotNull(input);
                    assertEquals(-1, input.read());
                }
                SpectrogramStorage.discardEmpty(app, probeUri);
                assertTrue("A non-regular writer must not authorize deletion of the empty document",
                        probe.exists());
                assertEquals(0L, probe.length());
                assertTrue(original.exists());
            }
            assertTrue(probe.exists());
            assertTrue(original.exists());
        } finally {
            if (probe != null && probe.exists()) assertTrue(probe.delete());
            if (original.exists()) assertTrue(original.delete());
        }
    }
}
