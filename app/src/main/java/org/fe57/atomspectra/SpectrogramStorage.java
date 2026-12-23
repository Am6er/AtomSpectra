package org.fe57.atomspectra;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;

import androidx.documentfile.provider.DocumentFile;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.ArrayList;
import java.util.Locale;
import java.util.UUID;

final class SpectrogramStorage {
    private static final String TAG = LogTag.SPECTROGRAM_ACT;
    private static final long RESERVE = 8L * 1024 * 1024;

    private static File directory(Context context, String name) throws IOException {
        File dir = new File(context.getFilesDir(), name);
        if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) throw new IOException(dir.toString());
        return dir;
    }

    // A published working copy remains readable for the current model and any active export.
    private static final java.util.Set<File> published = new java.util.HashSet<>();
    private static final java.util.Set<File> retired = new java.util.HashSet<>();
    private static final java.util.Set<File> finishing = new java.util.HashSet<>();
    private static int exports;
    private static boolean initialized;

    static synchronized void beginExport() { exports++; }

    static synchronized void endExport() {
        if (--exports == 0) {
            for (File file : new ArrayList<>(retired)) release(file);
        }
    }

    static synchronized void release(File file) {
        if (file == null || SpectrogramCatalog.retained(file)) return;
        if (exports > 0 || finishing.contains(file)) {
            retired.add(file);
            return;
        }
        if (file.getName().endsWith(".bin") || published.remove(file)) {
            discard(file);
            retired.remove(file);
        } else {
            // Publication may still be in progress. Never delete an unverified recording.
            retired.add(file);
        }
    }

    private static SharedPreferences saved(Context c) {
        return c.getSharedPreferences("published-aswf", Context.MODE_PRIVATE);
    }

    private static SharedPreferences destinations(Context c) {
        return c.getSharedPreferences("live-aswf-documents", Context.MODE_PRIVATE);
    }

    static void bind(Context c, File source, Uri target) throws IOException {
        if (!destinations(c).edit().putString(source.getName(), target.toString()).commit()) {
            destinations(c).edit().remove(source.getName()).apply();
            throw new IOException("Cannot register ASWF destination");
        }
    }

    private static synchronized void initialize(Context c) throws IOException {
        if (initialized) return;
        SpectrogramCatalog.initialize(c);
        File[] copies = directory(c, "spectrogram-import").listFiles();
        if (copies != null) {
            for (File copy : copies) {
                if (copy.getName().startsWith("view-") && copy.getName().endsWith(".bin")) discard(copy);
            }
        }
        File dir = directory(c, "spectrograms");
        for (String name : saved(c).getAll().keySet()) {
            if ((name.startsWith("Spectrogram-") || name.startsWith("Converted-")) && name.endsWith(".aswf")
                    && name.equals(new File(name).getName()) && !pending(c).contains(name)) {
                if (!SpectrogramCatalog.retained(new File(dir, name))) discard(new File(dir, name));
            }
        }
        // The last preference update can be lost when a process dies or
        // storage fills up. Only native recordings qualify for salvage.
        File[] recordings = dir.listFiles();
        if (recordings != null) {
            for (File file : recordings) {
                String name = file.getName();
                if (name.startsWith("Converted-") && name.endsWith(".aswf.converting")) discard(file);
                if (name.startsWith("Spectrogram-") && name.endsWith(".aswf") && file.isFile()
                        && !pending(c).contains(name) && !saved(c).contains(name))
                    pending(c).edit().putLong(name, INTERRUPTED).apply();
            }
        }
        SharedPreferences.Editor cleanup = saved(c).edit();
        for (String name : saved(c).getAll().keySet())
            if (!SpectrogramCatalog.retained(new File(dir, name))) cleanup.remove(name);
        cleanup.apply();
        initialized = true;
    }

    static File newConversion(Context context) throws IOException {
        return newArchive(context, "Converted-");
    }

    static File newRecording(Context context) throws IOException {
        return newArchive(context, "Spectrogram-");
    }

    private static File newArchive(Context context, String prefix) throws IOException {
        initialize(context);
        if (new android.os.StatFs(context.getFilesDir().getPath()).getAvailableBytes() < RESERVE)
            throw new IOException(context.getString(R.string.spg_disk));
        String stamp = new SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(new Date());
        return new File(directory(context, "spectrograms"),
                prefix + stamp + "-" + UUID.randomUUID().toString().substring(0, 8) + ".aswf");
    }

    static File copy(Context context, Uri uri, CancellationToken token, ProgressCallback<Long> progress)
            throws IOException {
        initialize(context);
        File dir = directory(context, "spectrogram-import");
        DocumentFile doc = "file".equals(uri.getScheme()) ? DocumentFile.fromFile(new File(uri.getPath()))
                : DocumentFile.fromSingleUri(context, uri);
        long size = doc == null ? 0 : doc.length();
        android.os.StatFs space = new android.os.StatFs(dir.getPath());
        if (space.getAvailableBytes() - RESERVE < size) throw new IOException(context.getString(R.string.spg_disk));
        File file = File.createTempFile("view-", ".bin", dir);
        try (InputStream in = context.getContentResolver().openInputStream(uri);
             FileOutputStream out = new FileOutputStream(file)) {
            if (in == null) throw new IOException(uri.toString());
            byte[] buffer = new byte[65536];
            int n;
            long total = 0, update = 0;
            while ((n = in.read(buffer)) != -1) {
                token.check();
                out.write(buffer, 0, n);
                total += n;
                if (total >= update) {
                    space.restat(dir.getPath());
                    if (space.getAvailableBytes() < RESERVE) throw new IOException(context.getString(R.string.spg_disk));
                    progress.accept(total);
                    update = total + 1048576;
                }
            }
            if (size > 0 && total != size) throw new IOException("Incomplete document");
            return file;
        } catch (IOException | RuntimeException e) {
            discard(file);
            throw e;
        }
    }

    static void discard(File file) {
        if (file != null && !file.delete() && file.exists()) android.util.Log.w(TAG, "Cannot remove staging file");
    }

    private static SharedPreferences pending(Context c) {
        return c.getSharedPreferences("pending-aswf", Context.MODE_PRIVATE);
    }

    static boolean hasPending(Context c) {
        for (Object value : pending(c).getAll().values())
            if (value instanceof Long && (Long) value != INTERRUPTED && (Long) value != -3) return true;
        return false;
    }

    static synchronized boolean busy(java.util.List<File> parts) {
        return exports > 0 || !java.util.Collections.disjoint(finishing, parts);
    }

    private static synchronized void finished(File file) {
        finishing.remove(file);
        if (retired.contains(file)) release(file);
    }

    static synchronized void forget(Context c, File file) {
        destinations(c).edit().remove(file.getName()).apply();
        pending(c).edit().remove(file.getName()).apply();
        saved(c).edit().remove(file.getName()).apply();
        published.remove(file);
        retired.remove(file);
    }

    static synchronized java.util.List<File> interrupted(Context c) throws IOException {
        initialize(c);
        java.util.List<File> result = new ArrayList<>();
        File dir = directory(c, "spectrograms");
        for (String name : pending(c).getAll().keySet()) {
            if (name.equals(new File(name).getName()) && pending(c).getLong(name, INTERRUPTED) == INTERRUPTED) {
                File file = new File(dir, name);
                if (file.isFile()) {
                    if (SpectrogramCatalog.alreadyRecovered(c, file)) pending(c).edit().putLong(name, -3).apply();
                    else result.add(file);
                }
            }
        }
        return result;
    }

    static void recovered(Context c, File original, File copy) {
        pending(c).edit().putLong(original.getName(), -3).apply();
        publishLater(c, copy, -1);
        // Keep the original as evidence until the catalog explicitly removes it.
    }

    static void checkPending(Context c, Runnable finished) {
        Context app = c.getApplicationContext();
        localChecks.execute(() -> {
            try { initialize(app); }
            catch (IOException e) { AtomSpectraLog.error(app, TAG, "Cannot list local recordings", e); }
            finished.run();
        });
    }

    static void retry(Context c, Runnable finished) {
        Context app = c.getApplicationContext();
        publisher.execute(() -> {
            for (String name : pending(app).getAll().keySet()) {
                try {
                    File file = new File(directory(app, "spectrograms"), name);
                    synchronized (SpectrogramStorage.class) {
                        long state = pending(app).getLong(name, INTERRUPTED);
                        if (state == -3 || state == INTERRUPTED || !finishing.add(file)) continue;
                    }
                    try { publishActive(app, file, true); }
                    finally { finished(file); }
                } catch (IOException e) {
                    AtomSpectraLog.error(app, TAG, "Cannot retry ASWF publication", e);
                }
            }
            finished.run();
        });
    }

    // A slow provider must not prevent verification of the next recording.
    private static final java.util.concurrent.ExecutorService publisher =
            java.util.concurrent.Executors.newFixedThreadPool(2);
    private static final java.util.concurrent.ExecutorService localChecks =
            java.util.concurrent.Executors.newSingleThreadExecutor();

    private static final long INTERRUPTED = -2;

    static synchronized void retainInterrupted(Context c, File file, SpectrogramPublication live) {
        if (live != null) {
            finishing.add(file);
            live.finish(() -> finished(file));
        }
        pending(c).edit().putLong(file.getName(), INTERRUPTED).apply();
        ToastHelper.showToastOnly(c, c.getString(R.string.spg_pending, file.getPath()));
    }

    static void publishLater(Context c, File file, long expectedRows) {
        publishLater(c, file, expectedRows, null);
    }

    static synchronized void publishLater(Context c, File file, long expectedRows, SpectrogramPublication live) {
        // Register before queueing. A process exit during verification must leave a retryable file.
        if (!finishing.add(file)) return;
        pending(c).edit().putLong(file.getName(), expectedRows).apply();
        Runnable ready = () -> publisher.execute(() -> {
            try { publishActive(c, file, false); }
            finally { finished(file); }
        });
        if (live == null) ready.run();
        else live.finish(ready);
    }

    private enum Status { COMPLETE, INTERRUPTED, DAMAGED }

    private static Status verify(File file, long expected) throws IOException {
        if (expected == INTERRUPTED) {
            try (aswf8.AswfReader reader = aswf8.AswfReader.openLive(file.getAbsolutePath())) {
                reader.readAll(row -> {});
                if (reader.ambiguousTail()) return Status.DAMAGED;
                return reader.isComplete() ? Status.COMPLETE : Status.INTERRUPTED;
            }
        }
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(file.getAbsolutePath())) {
            if (!reader.isComplete() || (expected >= 0 && reader.rowCount() != expected))
                throw new IOException("Incomplete ASWF");
            reader.readAll(row -> {});
            return Status.COMPLETE;
        }
    }

    private static void publishActive(Context c, File file, boolean retry) {
        Object expected = pending(c).getAll().get(file.getName());
        if (expected == null) return;
        try {
            long rows = expected instanceof Long ? (Long) expected : INTERRUPTED;
            Status status;
            try {
                // Initial TXT conversion has just passed the full row-by-row check.
                status = !retry && rows == -1 ? Status.COMPLETE : verify(file, rows);
            } catch (IOException | RuntimeException invalid) {
                if (!retry || !file.getName().startsWith("Spectrogram-")) throw invalid;
                AtomSpectraLog.error(c, TAG, "ASWF validation failed, saving raw backup", invalid);
                status = Status.DAMAGED;
            }
            publish(c, file, status, retry);
        } catch (IOException | RuntimeException e) {
            AtomSpectraLog.error(c, TAG, "ASWF retained locally: " + file.getName(), e);
            ToastHelper.showToastOnly(c, c.getString(R.string.spg_pending, file.getPath()));
        }
    }

    static String workingDirectory(Context c) {
        return PrefHelper.getASSharedPreferences(c).getString(Constants.CONFIG.CONF_DIRECTORY_SELECTED, null);
    }

    static Uri createTarget(Context c, String dir, String name) throws IOException {
        if (dir == null) throw new IOException(c.getString(R.string.error_working_dir_not_set));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            DocumentFile folder = DocumentFile.fromTreeUri(c, Uri.parse(dir));
            DocumentFile doc = folder == null ? null : folder.createFile("application/octet-stream", name);
            if (doc == null) throw new IOException(c.getString(R.string.error_working_dir_not_valid, dir));
            return doc.getUri();
        }
        File dest = new File(dir, name);
        if (!dest.createNewFile()) throw new IOException("File already exists");
        return Uri.fromFile(dest);
    }

    static void discardEmpty(Context c, Uri target) {
        try {
            try (InputStream input = c.getContentResolver().openInputStream(target)) {
                if (input == null || input.read() != -1) return;
            }
            if ("file".equals(target.getScheme())) discard(new File(target.getPath()));
            else android.provider.DocumentsContract.deleteDocument(c.getContentResolver(), target);
        } catch (IOException | RuntimeException e) {
            AtomSpectraLog.error(c, TAG, "Cannot remove empty ASWF document", e);
        }
    }

    private static void checkCopy(Context c, Uri target, byte[] digest) throws IOException {
        try (InputStream check = c.getContentResolver().openInputStream(target)) {
            if (check == null || !MessageDigest.isEqual(digest, transfer(check, null)))
                throw new IOException("ASWF copy verification failed");
        }
    }

    private static void publish(Context c, File file, Status status, boolean retry) throws IOException {
        initialize(c);
        String outputName = file.getName() + (status == Status.DAMAGED ? ".damaged" : "");
        String bound = destinations(c).getString(file.getName(), null);
        if (bound != null && status == Status.COMPLETE) {
            Uri document = Uri.parse(bound);
            try (InputStream source = new FileInputStream(file)) {
                checkCopy(c, document, transfer(source, null));
            } catch (IOException | RuntimeException e) {
                // A user could have replaced the document after a crash. Never
                // overwrite or delete it. An explicit retry creates a new copy.
                if (!retry) throw e;
                document = null;
                outputName = "Retry-" + outputName;
            }
            if (document != null) {
                published(c, file, status, document);
                return;
            }
        }
        Uri target = createTarget(c, workingDirectory(c), outputName);
        byte[] digest;
        try (InputStream source = new FileInputStream(file);
             OutputStream out = c.getContentResolver().openOutputStream(target)) {
            if (out == null) throw new IOException("Cannot open destination");
            if (status == Status.COMPLETE) bind(c, file, target);
            digest = transfer(source, out);
        }
        // Even a freshly written path can name a different document by now.
        // Leave it untouched on failure and retain the local original for retry.
        checkCopy(c, target, digest);
        published(c, file, status, target);
    }

    private static void published(Context c, File file, Status status, Uri target) {
        saved(c).edit().putBoolean(file.getName(), true).apply();
        pending(c).edit().remove(file.getName()).apply();
        destinations(c).edit().remove(file.getName()).apply();
        synchronized (SpectrogramStorage.class) {
            published.add(file);
            if (retired.contains(file)) release(file);
        }
        int message = status == Status.DAMAGED ? R.string.spg_damaged_copy
                : status == Status.INTERRUPTED ? R.string.spg_interrupted_copy : R.string.spg_saved;
        ToastHelper.showToastAndLog(c, TAG, c.getString(message, target.getPath()));
    }

    private static byte[] transfer(InputStream source, OutputStream out) throws IOException {
        MessageDigest hash;
        try {
            hash = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) { throw new IOException(e); }
        byte[] buffer = new byte[65536];
        int n;
        while ((n = source.read(buffer)) != -1) {
            if (out != null) out.write(buffer, 0, n);
            hash.update(buffer, 0, n);
        }
        return hash.digest();
    }
}
