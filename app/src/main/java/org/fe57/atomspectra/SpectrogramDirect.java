package org.fe57.atomspectra;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import android.system.StructStatVfs;

import java.io.Closeable;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.channels.FileLock;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** An ASWF owned by the working folder. Its catalog entry is never a disposable copy. */
final class SpectrogramDirect implements Closeable {
    private static final String STORE = "aswf-direct";
    private static final String ACTIVE = "writing/";
    private static final String ID = "id/";
    private static final String DOCUMENTS = "aswf-documents";
    private static final Map<File, SpectrogramDirect> writers = new HashMap<>();
    private static final Map<Uri, Integer> independent = new HashMap<>();
    private static final java.util.Set<Uri> locked = new java.util.HashSet<>();
    private static volatile android.app.Application application;
    private static volatile File documentFolder;

    private static SharedPreferences store(Context c) {
        if (application == null) {
            documentFolder = new File(c.getFilesDir(), DOCUMENTS);
            application = (android.app.Application) c.getApplicationContext();
        }
        return c.getSharedPreferences(STORE, Context.MODE_PRIVATE);
    }

    // Only the system's primary local volume. A seekable descriptor from a cloud
    // provider can be a temporary upload buffer, not the actual recording.
    static boolean localTree(Uri tree) {
        if (!"content".equals(tree.getScheme())
                || !"com.android.externalstorage.documents".equals(tree.getAuthority())) return false;
        try { return android.provider.DocumentsContract.getTreeDocumentId(tree).startsWith("primary:"); }
        catch (IllegalArgumentException invalid) { return false; }
    }

    static File resolve(Context c, File local) {
        String saved = store(c).getString(local.getName(), null);
        if (saved == null) return local;
        Uri uri = Uri.parse(saved);
        // A document key is only used for archive identity. No file or link is
        // created at this path, and access always uses the persisted grant.
        return "file".equals(uri.getScheme()) ? new File(uri.getPath())
                : new File(new File(c.getFilesDir(), DOCUMENTS), local.getName());
    }

    static boolean document(File file) {
        return documentFolder != null && documentFolder.equals(file.getParentFile());
    }

    static Uri target(Context c, File file) {
        String saved = store(c).getString(file.getName(), null);
        return saved != null && file.equals(resolve(c, file)) ? Uri.parse(saved) : null;
    }

    static File selected(Context c, Uri uri) {
        if (!"content".equals(uri.getScheme())) return null;
        SpectrogramDirect writer = active(uri);
        if (writer != null) return writer.file;
        for (Map.Entry<String, ?> item : store(c).getAll().entrySet()) {
            String name = item.getKey();
            if (name.endsWith(".aswf") && !name.contains("/") && uri.toString().equals(item.getValue()))
                return resolve(c, new File(name));
        }
        return null;
    }

    static boolean interrupted(Context c, File file) {
        return store(c).contains(ACTIVE + file.getName()) && target(c, file) != null;
    }

    static void finished(Context c, File file) throws IOException {
        if (!store(c).edit().remove(ACTIVE + file.getName()).commit())
            throw new IOException("Cannot close recording journal");
    }

    static void addInterrupted(Context c, java.util.List<File> result) {
        SharedPreferences journal = store(c);
        Map<String, ?> snapshot = journal.getAll();
        for (String key : snapshot.keySet()) {
            if (!key.startsWith(ACTIVE)) continue;
            String name = key.substring(ACTIVE.length());
            File file = resolve(c, new File(name));
            if (!document(file) && !file.isFile()) continue;
            // The writer may have finished, rolled back or replaced this registration
            // while we were resolving a name from the snapshot.
            synchronized (writers) {
                if (writers.containsKey(file) || !interrupted(c, file)
                        || !java.util.Objects.equals(snapshot.get(ID + name), journal.getString(ID + name, null)))
                    continue;
            }
            if (!SpectrogramCatalog.alreadyRecovered(c, file)) result.add(file);
        }
    }

    private static ParcelFileDescriptor descriptor(Context c, Uri uri, boolean create) throws IOException {
        if ("file".equals(uri.getScheme())) {
            try {
                int flags = OsConstants.O_RDWR | OsConstants.O_NOFOLLOW;
                if (create) flags |= OsConstants.O_CREAT | OsConstants.O_EXCL;
                FileDescriptor fd = Os.open(uri.getPath(), flags, 0600);
                try { return ParcelFileDescriptor.dup(fd); }
                finally { Os.close(fd); }
            } catch (ErrnoException e) { throw new IOException(e); }
        }
        ParcelFileDescriptor fd = c.getContentResolver().openFileDescriptor(uri, "rw");
        if (fd == null) throw new IOException("No ASWF descriptor");
        return fd;
    }

    final File file;
    final String id;
    final Uri uri;
    private final Uri key;
    volatile SpectrogramMetadata header;
    private final String descriptor, descriptorPath;
    final FileInputStream input;
    final FileOutputStream output;
    private final FileLock lock;
    private int readers;
    private boolean closed;
    private boolean inputClosed, outputClosed;
    // A failed first length check must never validate an empty file.
    private long expectedSize = -1;
    private final StructStat identity;

    private SpectrogramDirect(File file, Uri uri, String id, ParcelFileDescriptor fd, boolean create) throws IOException {
        this.file = file;
        this.uri = uri;
        this.key = documentKey(uri);
        this.id = id;
        output = new ParcelFileDescriptor.AutoCloseOutputStream(fd);
        try {
            identity = Os.fstat(fd.getFileDescriptor());
            descriptor = "/proc/self/fd/" + fd.getFd();
            descriptorPath = document(file) ? Os.readlink(descriptor) : null;
            if (!OsConstants.S_ISREG(identity.st_mode) || create && identity.st_size != 0)
                throw new IOException("Not an empty regular ASWF destination");
            output.getChannel().position(0);
            input = new ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(fd.getFileDescriptor()));
            try {
                lock = output.getChannel().tryLock(1L << 62, 1, false);
                if (lock == null) throw new IOException("ASWF file is in use");
                if (create) output.getChannel().force(true);
                checkPath();
            } catch (IOException | RuntimeException e) {
                input.close();
                throw e;
            }
        } catch (ErrnoException e) { throw new IOException(e); }
    }

    static SpectrogramDirect create(Context c, String directory, String name) throws IOException {
        File folder = SpectrogramStorage.localDirectory(directory);
        Uri uri = folder == null ? SpectrogramStorage.createTarget(c, directory, name)
                : Uri.fromFile(new File(folder, name));
        File file = folder == null ? new File(new File(c.getFilesDir(), DOCUMENTS), name) : new File(uri.getPath());
        return acquire(c, file, uri, true);
    }

    static SpectrogramDirect acquire(Context c, File file, Uri uri, boolean create) throws IOException {
        SharedPreferences records = store(c);
        String name = file.getName();
        String id = create ? UUID.randomUUID().toString() : records.getString(ID + name, null);
        if (id == null) throw new IOException("Missing ASWF identity");
        Uri key = documentKey(uri);
        synchronized (writers) {
            if (writers.containsKey(file) || independent.containsKey(key) || !locked.add(key))
                throw new IOException("ASWF busy");
            writers.put(file, null);
        }
        ParcelFileDescriptor fd = null;
        SpectrogramDirect direct = null;
        try {
            fd = descriptor(c, uri, create);
            direct = new SpectrogramDirect(file, uri, id, fd, create);
            if (create && !records.edit().putString(name, uri.toString()).putString(ID + name, id)
                    .putBoolean(ACTIVE + name, true).commit()) {
                // commit() can publish all three keys in memory even on disk failure.
                // No header exists yet. Undo this registration before releasing the writer.
                if (id.equals(records.getString(ID + name, null)))
                    records.edit().remove(name).remove(ID + name).remove(ACTIVE + name).apply();
                throw new IOException("Cannot register ASWF");
            }
            synchronized (writers) { writers.put(file, direct); }
            return direct;
        } catch (IOException | RuntimeException failure) {
            if (direct != null) direct.close();
            else {
                synchronized (writers) { writers.remove(file); locked.remove(key); }
                if (fd != null) fd.close();
            }
            throw failure;
        }
    }

    void markResuming(Context c) throws IOException {
        SharedPreferences records = store(c);
        String key = ACTIVE + file.getName();
        boolean alreadyActive = records.contains(key);
        if (!records.edit().putBoolean(key, true).commit()) {
            // resumeDocument has only positioned the writer. No new row was written.
            if (!alreadyActive) records.edit().remove(key).apply();
            throw new IOException("Cannot register ASWF continuation");
        }
    }

    void wrote() throws IOException {
        java.nio.channels.FileChannel channel = output.getChannel();
        long length = channel.size();
        // Another descriptor can truncate the file without moving our cursor.
        // On resume the cursor may still precede a valid, existing trailer.
        if (length < Math.max(1L, channel.position())) throw new IOException("ASWF length changed");
        expectedSize = length;
    }

    void checkUnchanged() throws IOException {
        checkPath();
        if (expectedSize != output.getChannel().size()) throw new IOException("ASWF length changed");
    }

    private void checkPath() throws IOException {
        try {
            StructStat current = document(file) ? Os.fstat(output.getFD()) : Os.lstat(file.getPath());
            if (current.st_dev != identity.st_dev || current.st_ino != identity.st_ino || current.st_nlink == 0
                    || descriptorPath != null && !descriptorPath.equals(Os.readlink(descriptor)))
                throw new IOException("ASWF was moved or replaced");
        } catch (ErrnoException e) { throw new IOException(e); }
    }

    // The grant may come from a parent or a nested tree. Locks belong to the document.
    private static Uri documentKey(Uri uri) {
        try { return SpectrogramPicker.key(uri); }
        catch (IllegalArgumentException e) { return uri; } // Non-document content URI.
    }

    static SpectrogramDirect active(Uri uri) {
        Uri key = documentKey(uri);
        synchronized (writers) {
            for (SpectrogramDirect writer : writers.values())
                if (writer != null && writer.key.equals(key)) return writer;
            return null;
        }
    }

    static boolean registered(File file) {
        return application != null && target(application, file) != null;
    }

    // Reserve before opening the descriptor. A writer must not start while a
    // previous independent reader could still close the inode and unlock it.
    static Closeable reserveRead(Uri uri) throws IOException {
        Uri key = documentKey(uri);
        synchronized (writers) {
            if (locked.contains(key)) throw new IOException("ASWF busy");
            Integer count = independent.get(key);
            independent.put(key, count == null ? 1 : count + 1);
        }
        return () -> {
            synchronized (writers) {
                int count = independent.get(key);
                if (count == 1) independent.remove(key);
                else independent.put(key, count - 1);
            }
        };
    }

    static void verifyIdentity(Context c, File file, aswf8.AswfReader reader) throws IOException {
        if (target(c, file) == null) return;
        String id = store(c).getString(ID + file.getName(), null);
        if (id == null || !id.equals(reader.metadata().optString("recording_id")))
            throw new IOException("ASWF recording was replaced");
    }

    long available() throws IOException {
        try {
            StructStatVfs fs = Os.fstatvfs(output.getFD());
            return fs.f_bavail * fs.f_frsize;
        } catch (ErrnoException e) { throw new IOException(e); }
    }

    // Even opening a second descriptor via Binder may close an intermediate
    // duplicate, dropping the writer's POSIX lock. Share the original instead.
    static aswf8.AswfReader read(File file, boolean live, boolean recovery) throws IOException {
        SpectrogramDirect writer;
        synchronized (writers) {
            writer = writers.get(file);
            if (writer != null) writer.readers++;
            else if (writers.containsKey(file)) throw new IOException("ASWF busy");
        }
        Uri uri = writer != null ? writer.uri : application == null ? null : target(application, file);
        if (uri == null) {
            if (document(file)) throw new IOException("Missing ASWF document");
            return recovery ? aswf8.AswfReader.inspectRecovery(file.getPath())
                    : live ? aswf8.AswfReader.openLive(file.getPath()) : aswf8.AswfReader.open(file.getPath());
        }
        aswf8.AswfReader reader;
        if (writer == null) {
            Closeable reservation = reserveRead(uri);
            FileInputStream input;
            try {
                ParcelFileDescriptor fd = application.getContentResolver().openFileDescriptor(uri, "r");
                if (fd == null) throw new IOException("Unreadable ASWF document");
                input = new ParcelFileDescriptor.AutoCloseInputStream(fd);
            } catch (IOException | RuntimeException failure) {
                reservation.close();
                throw failure;
            }
            reader = aswf8.AswfReader.openDocument(input.getChannel(), () -> {
                try { input.close(); } finally { reservation.close(); }
            }, live, recovery);
        } else {
            // shutdownNow on a preview thread can close an InterruptibleChannel.
            // pread leaves the recorder's descriptor and its position intact.
            reader = aswf8.AswfReader.openDocument(new aswf8.AswfReader.Document() {
                @Override public long size() throws IOException {
                    try { return Os.fstat(writer.input.getFD()).st_size; }
                    catch (ErrnoException e) { throw new IOException(e); }
                }
                @Override public int read(long position, byte[] data, int offset, int count) throws IOException {
                    try {
                        int read = Os.pread(writer.input.getFD(), data, offset, count, position);
                        return read == 0 && count > 0 ? -1 : read;
                    }
                    catch (ErrnoException e) { throw new IOException(e); }
                }
            }, writer::releaseReader, live, recovery);
        }
        try {
            verifyIdentity(application, file, reader);
            return reader;
        } catch (IOException | RuntimeException e) {
            reader.close();
            throw e;
        }
    }

    private void releaseReader() throws IOException {
        synchronized (writers) {
            if (--readers != 0 || !closed) return;
        }
        closeInput();
    }

    // A snapshot may outlive Stop. Do not grant another writer a lock that
    // closing the last reader from this session could inadvertently release.
    private void closeInput() throws IOException {
        try { input.close(); }
        finally {
            synchronized (writers) {
                inputClosed = true;
                if (outputClosed) { writers.remove(file); locked.remove(key); }
            }
        }
    }

    @Override public void close() throws IOException {
        boolean release;
        synchronized (writers) {
            if (closed) return;
            closed = true;
            release = readers == 0;
            writers.put(file, null);
        }
        try (FileOutputStream out = output; FileLock held = lock) {
            if (release) closeInput();
        } finally {
            synchronized (writers) {
                outputClosed = true;
                if (inputClosed) { writers.remove(file); locked.remove(key); }
            }
        }
    }
}
