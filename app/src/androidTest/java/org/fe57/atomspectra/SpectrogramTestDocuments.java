package org.fe57.atomspectra;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.DocumentsProvider;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;

import static android.provider.DocumentsContract.Document.*;

/** A private SAF tree served by the test APK, separate from the target UID. */
public class SpectrogramTestDocuments extends DocumentsProvider {
    static final String AUTHORITY = "org.fe57.atomspectra.test.documents";
    static final Uri TREE = DocumentsContract.buildTreeDocumentUri(AUTHORITY, "fixtures");

    /** A complete FORMAT 3 baseline and one timed row, suitable for picker tests. */
    static byte[] legacyRecording(String title, long start) {
        return ("FORMAT: 3\ncomment\n" + start + "\n0\n0\n0\n" + title + "\nB3\n1\n5\n1\n0\n3\n"
                + "0\n0\n0\n0\n0\n" + (start + 1000) + "\n0\n0\n1\n1\t2\t0\t0\t5\n")
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }
    private static final String[] COLUMNS = {COLUMN_DOCUMENT_ID, COLUMN_DISPLAY_NAME,
            COLUMN_MIME_TYPE, COLUMN_FLAGS, COLUMN_LAST_MODIFIED, COLUMN_SIZE};

    // Closing a descriptor in the provider can release that process's POSIX locks.
    // Keep the competing writer in a separate test-only process.
    public static final class Writer extends BroadcastReceiver {
        @Override public void onReceive(Context context, Intent intent) {
            String name = intent.getStringExtra("file");
            android.os.ResultReceiver result = intent.getParcelableExtra("result");
            if (result == null || name == null || !name.matches("Run[0-9]+ForeignLock[.]aswf")) return;
            File file = new File(new File(context.getFilesDir(), "fixtures"), name);
            if (!file.isFile()) { result.send(-1, null); return; }
            PendingResult pending = goAsync();
            new Thread(() -> {
                try {
                    // No MODE_CREATE. A late broadcast cannot recreate a cleaned-up fixture.
                    try (ParcelFileDescriptor.AutoCloseOutputStream handle =
                                 new ParcelFileDescriptor.AutoCloseOutputStream(
                                         ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_WRITE));
                         java.nio.channels.FileLock lock = handle.getChannel().tryLock(1L << 62, 1, false)) {
                        if (lock == null) throw new IOException("Busy fixture");
                        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
                        android.os.Bundle control = new android.os.Bundle();
                        control.putParcelable("release", new android.os.ResultReceiver(null) {
                            @Override protected void onReceiveResult(int code, android.os.Bundle data) {
                                release.countDown();
                            }
                        });
                        result.send(1, control);
                        if (!release.await(7, java.util.concurrent.TimeUnit.SECONDS))
                            throw new IOException("Writer release timed out");
                    }
                    result.send(2, null);
                } catch (Exception failure) {
                    android.util.Log.e("SpgWriter", "Lock failure", failure);
                    result.send(-1, null);
                } finally {
                    pending.finish();
                }
            }, "test-ASWF-writer").start();
        }
    }

    public static class Grant extends BroadcastReceiver {
        @Override public void onReceive(Context context, Intent intent) {
            context.grantUriPermission("org.fe57.atomspectra", TREE, Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        }
    }

    static Uri grant(Context app) {
        Context host = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().getContext();
        app.sendBroadcast(new Intent().setClassName(host.getPackageName(), Grant.class.getName())
                .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES));
        long limit = android.os.SystemClock.uptimeMillis() + 10000;
        while (app.checkUriPermission(TREE, android.os.Process.myPid(), android.os.Process.myUid(),
                Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION) != 0) {
            if (android.os.SystemClock.uptimeMillis() >= limit) throw new AssertionError("Missing test SAF grant");
            android.os.SystemClock.sleep(20);
        }
        return TREE;
    }

    private File directory;

    @Override public boolean onCreate() {
        directory = new File(getContext().getFilesDir(), "fixtures");
        return directory.isDirectory() || directory.mkdir();
    }

    @Override public Cursor queryRoots(String[] projection) {
        // Do not list the test tree in the system file picker.
        return new MatrixCursor(projection != null ? projection : new String[]{DocumentsContract.Root.COLUMN_ROOT_ID});
    }

    private static boolean validId(String id) {
        return id.matches("Run[0-9]+Folder|(?:Run[0-9]+Folder/)?[a-zA-Z0-9_ ()-]+[.](aswf|aswf[.]damaged|txt)"
                + "|Run[0-9]+Direct-[0-9_-]+[.]aswf[.]probe");
    }

    @Override public boolean isChildDocument(String parent, String id) {
        return validId(id) && ("fixtures".equals(parent) || id.startsWith(parent + "/"));
    }

    private File file(String id) throws FileNotFoundException {
        if ("fixtures".equals(id)) return directory;
        if (!isChildDocument("fixtures", id)) throw new FileNotFoundException(id);
        return new File(directory, id);
    }

    private void add(MatrixCursor cursor, File item) {
        add(cursor, item, false);
    }

    private void add(MatrixCursor cursor, File item, boolean listing) {
        boolean dir = item.isDirectory();
        String id = item.equals(directory) || item.getParentFile().equals(directory)
                ? item.getName() : item.getParentFile().getName() + "/" + item.getName();
        // A provider can change the display name while the document ID and grants stay valid.
        String display = item.getName();
        // Simulate incomplete SAF rows only for a directory containing this fixture.
        if (listing && dir && id.matches("Run[0-9]+Folder")
                && new File(item, id.replace("Folder", "NamelessChild.aswf")).isFile()
                && cursor.getColumnIndex(COLUMN_MIME_TYPE) >= 0
                && cursor.getColumnIndex(COLUMN_DISPLAY_NAME) >= 0) {
            display = null;
            MatrixCursor.RowBuilder invalid = cursor.newRow();
            for (String column : cursor.getColumnNames()) {
                if (COLUMN_DISPLAY_NAME.equals(column)) invalid.add("MissingId.aswf");
                else if (COLUMN_MIME_TYPE.equals(column)) invalid.add("application/octet-stream");
                else invalid.add(null);
            }
        }

        if (id.matches("Run[0-9]+BeforeRename[.]aswf")
                && new File(directory, id.replace("BeforeRename.aswf", "Arrived.aswf")).isFile())
            display = display.replace("BeforeRename", "AfterRename");
        MatrixCursor.RowBuilder row = cursor.newRow();
        for (String column : cursor.getColumnNames()) {
            switch (column) {
                case COLUMN_DOCUMENT_ID: row.add(id); break;
                case COLUMN_DISPLAY_NAME: row.add(display); break;
                case COLUMN_MIME_TYPE: row.add(dir ? MIME_TYPE_DIR :
                        item.getName().endsWith(".txt") ? "text/plain" : "application/octet-stream"); break;
                case COLUMN_FLAGS: row.add(dir ? FLAG_DIR_SUPPORTS_CREATE :
                        FLAG_SUPPORTS_WRITE | FLAG_SUPPORTS_DELETE); break;
                case COLUMN_SIZE:
                    // Report an oversized remote document without allocating corresponding storage.
                    row.add(id.matches("Run[0-9]+OversizedReserve[.]aswf") ? 1L << 60 : item.length());
                    break;
                case COLUMN_LAST_MODIFIED: row.add(item.lastModified()); break;
                default: row.add(null);
            }
        }
    }

    @Override public Cursor queryDocument(String id, String[] projection) throws FileNotFoundException {
        // Emulate document providers whose direct query exposes fewer attributes than a listing.
        if (projection != null && file(id).exists()
                && java.util.Arrays.asList(projection).containsAll(java.util.Arrays.asList(
                        COLUMN_SIZE, COLUMN_LAST_MODIFIED, COLUMN_DISPLAY_NAME))) {
            if (id.matches("Run[0-9]+NullStat[.](txt|aswf)")) {
                MatrixCursor empty = new MatrixCursor(projection);
                empty.addRow(new Object[projection.length]);
                return empty;
            }
            if (id.matches("Run[0-9]+(StampOnly|LengthOnly)[.](txt|aswf)"))
                projection = new String[]{id.contains("StampOnly") ? COLUMN_LAST_MODIFIED : COLUMN_SIZE};
        }
        MatrixCursor cursor = new MatrixCursor(projection == null ? COLUMNS : projection);
        // Only the root name lookup by DocumentFile is affected. Listings and file names stay intact.
        if ("fixtures".equals(id) && projection != null && projection.length == 1
                && COLUMN_DISPLAY_NAME.equals(projection[0])) {
            boolean missing = new File(directory, "SettingsNullName.txt").isFile();
            if (missing || new File(directory, "SettingsEmptyName.txt").isFile()) {
                cursor.addRow(new Object[]{missing ? null : ""});
                return cursor;
            }
        }
        // Some providers omit the display name for a combined query but report it on its own.
        if (id.matches("Run[0-9]+SeparateName[.]aswf") && projection != null
                && java.util.Arrays.asList(projection).contains(COLUMN_LAST_MODIFIED) && file(id).isFile()) {
            MatrixCursor.RowBuilder row = cursor.newRow();
            for (String column : projection) {
                if (COLUMN_SIZE.equals(column)) row.add(file(id).length());
                else if (COLUMN_LAST_MODIFIED.equals(column)) row.add(file(id).lastModified());
                else row.add(null);
            }
            return cursor;
        }
        // Some providers supply size and timestamp only while listing the directory.
        if (id.matches("Run[0-9]+(ListingOnly[.]txt|StreamPipeUnknown-[0-9_-]+[.]aswf)") && projection != null
                && java.util.Arrays.asList(projection).contains(COLUMN_LAST_MODIFIED)) return cursor;
        if (file(id).exists()) add(cursor, file(id));
        return cursor;
    }

    @Override public Cursor queryChildDocuments(String parent, String[] projection, String sort)
            throws FileNotFoundException {
        MatrixCursor cursor = new MatrixCursor(projection == null ? COLUMNS : projection);
        if (parent.matches("Run[0-9]+Folder")) {
            // Simulate a provider that completes enumeration even after the caller cancelled.
            File wait = file(parent.replace("Folder", "ListHold.txt"));
            if (wait.exists()) {
                try (java.io.FileOutputStream signal = new java.io.FileOutputStream(wait)) {
                    signal.write(1);
                } catch (IOException e) {
                    throw new FileNotFoundException(e.toString());
                }
                long deadline = android.os.SystemClock.elapsedRealtime() + 20000;
                while (wait.exists()) {
                    if (android.os.SystemClock.elapsedRealtime() >= deadline)
                        throw new FileNotFoundException("Listing deadline: " + parent);
                    android.os.SystemClock.sleep(20);
                }
            }
        }
        File[] children = file(parent).listFiles();
        if (children == null) throw new FileNotFoundException(parent);
        // The slow TXT fixture must be read after the first complete recording.
        if (parent.endsWith("Folder")) java.util.Arrays.sort(children);
        for (File child : children) add(cursor, child, true);
        return cursor;
    }

    @Override public String createDocument(String parent, String type, String name) throws FileNotFoundException {
        if (name.contains("/") || name.contains("\\")) throw new FileNotFoundException(name);
        String leaf = "text/plain".equals(type) && !name.endsWith(".txt") ? name + ".txt" : name;
        // A provider can refuse the second file of an export even if the first succeeded.
        if (leaf.matches("Run[0-9]+Refused-bg[.]txt")) {
            // The provider runs in another process. Leave a per-run witness for the assertion.
            try {
                new File(directory, leaf.replace("-bg.txt", "-attempt.txt")).createNewFile();
            } catch (IOException e) {
                throw new FileNotFoundException(e.toString());
            }
            throw new FileNotFoundException(leaf);
        }
        String id = "fixtures".equals(parent) ? leaf : parent + "/" + leaf;
        if (!isChildDocument(parent, id)) throw new FileNotFoundException(name);
        if (MIME_TYPE_DIR.equals(type)) {
            if (id.matches("Run[0-9]+Folder") && file(id).mkdir()) return id;
            throw new FileNotFoundException(name);
        }
        try {
            if (file(id).createNewFile()) {
                if (leaf.matches("Run[0-9]+LockedEmpty(Sequential|Snapshot)?-[0-9_-]+[.]aswf")) {
                    // Let the other client acquire its lock before returning the new URI.
                    long deadline = android.os.SystemClock.elapsedRealtime() + 10000;
                    while (!file(id.replace(".aswf", ".txt")).exists()) {
                        if (android.os.SystemClock.elapsedRealtime() >= deadline)
                            throw new FileNotFoundException("Missing lock witness");
                        android.os.SystemClock.sleep(10);
                    }
                }
                // A concurrent client filled the new document before the app opened it.
                if (leaf.matches("Run[0-9]+(Stream)?Occupied-[0-9_-]+[.]aswf")) {
                    try (java.io.FileOutputStream out = new java.io.FileOutputStream(file(id))) { out.write(42); }
                }
                return id;
            }
        } catch (IOException e) {
            throw new FileNotFoundException(e.toString());
        }
        throw new FileNotFoundException("Already exists " + id);
    }

    private final java.util.concurrent.ConcurrentMap<String, java.util.concurrent.CountDownLatch> draining =
            new java.util.concurrent.ConcurrentHashMap<>();

    private ParcelFileDescriptor appendPipe(String id) throws FileNotFoundException {
        File target = file(id);
        try {
            ParcelFileDescriptor[] ends = ParcelFileDescriptor.createPipe();
            java.util.concurrent.CountDownLatch finished = new java.util.concurrent.CountDownLatch(1);
            draining.put(id, finished);
            new Thread(() -> {
                try (java.io.InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(ends[0]);
                     java.io.OutputStream out = new java.io.FileOutputStream(target, true)) {
                    byte[] buffer = new byte[4096];
                    int n;
                    while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
                } catch (IOException e) {
                    throw new AssertionError(e);
                } finally {
                    finished.countDown();
                }
            }, "ASWF test provider").start();
            return ends[1];
        } catch (IOException e) {
            throw new FileNotFoundException(e.toString());
        }
    }

    private void awaitWrite(String id) throws FileNotFoundException {
        java.util.concurrent.CountDownLatch finished = draining.get(id);
        if (finished == null) return;
        try {
            if (!finished.await(5, java.util.concurrent.TimeUnit.SECONDS)) throw new FileNotFoundException(id);
            draining.remove(id, finished);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new FileNotFoundException(id);
        }
    }

    @Override public ParcelFileDescriptor openDocument(String id, String mode, CancellationSignal cancellation)
            throws FileNotFoundException {
        if ("rw".equals(mode) && id.matches("Run[0-9]+LockedEmpty(Sequential|Snapshot)-[0-9_-]+[.]aswf"))
            throw new FileNotFoundException("Sequential access only");
        if ("r".equals(mode) && id.matches("Run[0-9]+LockedEmptySnapshot-[0-9_-]+[.]aswf")
                && file(id).length() == 0) {
            try {
                File snapshot = File.createTempFile("snapshot", ".tmp", getContext().getCacheDir());
                try { return ParcelFileDescriptor.open(snapshot, ParcelFileDescriptor.MODE_READ_ONLY); }
                finally { snapshot.delete(); }
            } catch (IOException e) { throw new FileNotFoundException(e.toString()); }
        }
        if (id.matches("Run[0-9]+Direct-[0-9_-]+[.]aswf[.]probe")) {
            File original = file(id.substring(0, id.length() - 6));
            if (!original.isFile()) throw new FileNotFoundException(id);
            try (java.io.RandomAccessFile source = new java.io.RandomAccessFile(original, "rw");
                 java.nio.channels.FileLock lock = source.getChannel().tryLock(1L << 62, 1, false)) {
                if (lock != null) throw new FileNotFoundException("Writer lock missing");
                return ParcelFileDescriptor.open(new File("/dev/null"), ParcelFileDescriptor.MODE_READ_ONLY);
            } catch (IOException e) { throw new FileNotFoundException(e.toString()); }
        }
        // A provider can return no descriptor even though the directory entry
        // is still present. A separate marker allows a retry on the same URI.
        if (id.matches("Run[0-9]+(NullHandle|NoWriter|BlindStream|NoReadback|NonRegular)(-[0-9_-]+)?[.](aswf|txt)")
                && file(id.replaceFirst("([A-Za-z]+[0-9]+).*", "$1Offline.txt")).exists()) {
            if (id.contains("NonRegular") && "rw".equals(mode))
                return ParcelFileDescriptor.open(new File("/dev/null"), ParcelFileDescriptor.MODE_READ_WRITE);
            if (id.contains("BlindStream") && "rw".equals(mode))
                throw new FileNotFoundException("Sequential access only");
            if (id.contains("NullHandle") || id.contains("NoWriter") || "r".equals(mode)) return null;
        }
        if ("r".equals(mode) && id.matches("Run[0-9]+(Retimed|ChangingStamp)[.](aswf|txt)")) {
            // A stable second read and a perpetually changing document exercise the retry limit.
            File document = file(id);
            long time = id.contains("Retimed") ? 946684800000L : document.lastModified() + 60000L;
            if (!document.setLastModified(time)) throw new FileNotFoundException(id);
        }
        // A per-fixture document lets the test release a slow read across process boundaries.
        // Block either the ASWF copy after enumeration, or a second TXT header.
        if ("r".equals(mode) && id.matches("Run[0-9]+(Delayed[.]aswf|Folder/Delayed[.]txt)")) {
            File hold = file(id.replace("Delayed.aswf", "Hold.txt").replace("Folder/Delayed.txt", "Hold.txt"));
            long deadline = android.os.SystemClock.elapsedRealtime() + 25000;
            if (hold.exists()) {
                // Acknowledge entry to the blocked read across the test APK's process boundary.
                try (ParcelFileDescriptor.AutoCloseOutputStream signal =
                             new ParcelFileDescriptor.AutoCloseOutputStream(ParcelFileDescriptor.open(
                                     hold, ParcelFileDescriptor.MODE_WRITE_ONLY))) {
                    signal.write(1);
                } catch (IOException e) {
                    throw new FileNotFoundException(e.toString());
                }
            }
            while (hold.exists()) {
                if (cancellation != null) cancellation.throwIfCanceled();
                if (android.os.SystemClock.elapsedRealtime() >= deadline)
                    throw new FileNotFoundException("Timed out reading " + id);
                android.os.SystemClock.sleep(20);
            }
        }
        if (id.matches("Run[0-9]+Stream(Only|Race|Occupied|Pipe|PipeRace|Denied|PipeUnknown|Cleanup)-[0-9_-]+[.]aswf")) {
            if ("rw".equals(mode)) throw new FileNotFoundException("Sequential access only");
            if ("r".equals(mode)) awaitWrite(id);
            if ("r".equals(mode) && id.contains("StreamCleanup") && file(id).length() == 0) {
                // Serve the empty snapshot while a second client fills the actual document.
                try (java.io.FileOutputStream out = new java.io.FileOutputStream(file(id))) {
                    out.write(42);
                    ParcelFileDescriptor[] snapshot = ParcelFileDescriptor.createPipe();
                    snapshot[1].close();
                    return snapshot[0];
                } catch (IOException e) { throw new FileNotFoundException(e.toString()); }
            }
            if (mode.startsWith("w") && id.contains("StreamDenied")) throw new FileNotFoundException(id);
            if (mode.startsWith("w") && id.contains("Race")) {
                // Populate after the reader checked EOF but before the writer has opened its descriptor.
                try (java.io.FileOutputStream out = new java.io.FileOutputStream(file(id))) { out.write(42); }
                catch (IOException e) { throw new FileNotFoundException(e.toString()); }
            }
            if (mode.startsWith("w") && id.contains("StreamPipe")) return appendPipe(id);
        }
        if ("r".equals(mode) && id.matches("Run[0-9]+UnlockedRead[.]aswf")) {
            // A provider can refuse readers while an exclusive append lock is held.
            try (java.io.RandomAccessFile source = new java.io.RandomAccessFile(file(id), "rw");
                 java.nio.channels.FileLock lock = source.getChannel().tryLock(1L << 62, 1, false)) {
                if (lock == null) throw new FileNotFoundException("Writer lock held");
            } catch (IOException e) { throw new FileNotFoundException(e.toString()); }
        }
        if ("wa".equals(mode) && id.matches("Run[0-9]+SwapDuringCleanup[.]aswf")) {
            // Both descriptors passed to the app point to the old, still linked file.
            File old = file(id);
            ParcelFileDescriptor fd = ParcelFileDescriptor.open(old, ParcelFileDescriptor.parseMode(mode));
            try {
                if (!old.renameTo(file(id.replace(".aswf", ".txt"))))
                    throw new IOException("Cannot move original");
                try (java.io.FileOutputStream replacement = new java.io.FileOutputStream(old)) {
                    replacement.write(42);
                }
                return fd;
            } catch (IOException e) {
                try { fd.close(); } catch (IOException ignored) {}
                throw new FileNotFoundException(e.toString());
            }
        }
        return ParcelFileDescriptor.open(file(id), ParcelFileDescriptor.parseMode(mode));
    }

    @Override public String renameDocument(String id, String displayName) throws FileNotFoundException {
        if (!id.matches("Run[0-9]+Moving[.]aswf")
                || !id.replace("Moving", "Moved").equals(displayName)
                || file(displayName).exists() || !file(id).renameTo(file(displayName)))
            throw new FileNotFoundException(id);
        return displayName;
    }

    @Override public void deleteDocument(String id) throws FileNotFoundException {
        if (id.matches("Run[0-9]+RetryDelete[.]aswf")) {
            try {
                if (file(id.replace(".aswf", ".txt")).createNewFile())
                    throw new FileNotFoundException("First deletion refused");
            } catch (IOException e) {
                throw new FileNotFoundException(e.toString());
            }
        }
        if (!isChildDocument("fixtures", id) || !file(id).delete()) throw new FileNotFoundException(id);
    }
}
