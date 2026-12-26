package org.fe57.atomspectra;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.DocumentsContract;

import androidx.documentfile.provider.DocumentFile;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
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
    private static android.app.Application app;
    private static final java.util.Set<File> checking = new java.util.HashSet<>();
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
        if (file == null) return;
        if (exports > 0 || finishing.contains(file)) {
            retired.add(file);
            return;
        }
        retired.remove(file);
        if (app == null) return;
        if (file.getName().startsWith("view-") && file.getName().endsWith(".bin")
                && new File(app.getFilesDir(), "spectrogram-import").equals(file.getParentFile())) {
            discard(file);
        } else if (SpectrogramCatalog.retained(file) && receipt(app, file) != null && checking.add(file)) {
            cleanup.execute(() -> reclaim(app, file));
        }
    }

    // Keep the series index even when its private copy has been evicted. Older
    // boolean entries contain neither a URI nor a digest and cannot authorize deletion.
    private static String receipt(Context c, File file) {
        try { return saved(c).getString(file.getName(), null); }
        catch (ClassCastException legacyFlag) { return null; }
    }

    private static final java.util.concurrent.ExecutorService cleanup =
            java.util.concurrent.Executors.newSingleThreadExecutor();

    private static void reclaim(Context c, File file) {
        synchronized (SpectrogramStorage.class) { checking.remove(file); }
        String proof = receipt(c, file);
        try {
            if (proof == null || !file.isFile() || pending(c).contains(file.getName())
                    || AtomSpectraSpectrogramData.instance.usesFile(file)) return;
            org.json.JSONObject record = new org.json.JSONObject(proof);
            if (file.length() != record.getLong("size")) throw new IOException("ASWF size changed");
            Uri target = Uri.parse(record.getString("uri"));
            if ("file".equals(target.getScheme()) && file.getCanonicalFile().equals(
                    new File(target.getPath()).getCanonicalFile())) throw new IOException("No independent copy");
            byte[] digest = android.util.Base64.decode(record.getString("sha256"), android.util.Base64.DEFAULT);
            try (InputStream input = new FileInputStream(file)) {
                if (!MessageDigest.isEqual(digest, transfer(input, null))) throw new IOException("ASWF digest changed");
            }
            // The folder may have been unmounted or the document replaced since publication.
            checkCopy(c, target, digest);
            AtomSpectraSpectrogramData.instance.discardUnusedCopy(file, proof);
        } catch (Exception e) {
            synchronized (SpectrogramStorage.class) {
                if (proof != null && proof.equals(receipt(c, file)) && file.isFile()
                        && !pending(c).contains(file.getName()) && !finishing.contains(file)) {
                    // Retry creates a new document. Keep both versions when the provider changed.
                    pending(c).edit().putLong(file.getName(), -1).apply();
                }
            }
            AtomSpectraLog.error(c, TAG, "Keeping private ASWF copy: " + file.getName(), e);
        }
    }

    // Called under the model lock. All provider access happens before taking either lock.
    static synchronized void discardVerified(File file, String proof) {
        if (exports > 0 || finishing.contains(file)) { retired.add(file); return; }
        if (!pending(app).contains(file.getName()) && proof.equals(receipt(app, file))) discard(file);
    }

    static boolean hasReceipt(Context c, File file) {
        return receipt(c, file) != null && !pending(c).contains(file.getName());
    }

    // Only the private cache is reconstructed. Never open a working document for writing.
    static void materialize(Context c, File file, CancellationToken token) throws IOException {
        if (file.isFile()) return;
        String proof = receipt(c, file);
        if (proof == null || !SpectrogramCatalog.retained(file)) throw new IOException("Missing " + file.getName());
        File temp = null;
        try {
            org.json.JSONObject record = new org.json.JSONObject(proof);
            temp = copy(c, Uri.parse(record.getString("uri")), token, ignored -> {});
            try (InputStream input = new FileInputStream(temp)) {
                if (temp.length() != record.getLong("size") || !MessageDigest.isEqual(
                        android.util.Base64.decode(record.getString("sha256"), android.util.Base64.DEFAULT),
                        transfer(input, null))) throw new IOException("ASWF document changed: " + file.getName());
            }
            token.check();
            synchronized (SpectrogramStorage.class) {
                if (!file.isFile() && !temp.renameTo(file)) throw new IOException("Cannot restore " + file.getName());
            }
        } catch (org.json.JSONException | RuntimeException e) {
            throw new IOException("Cannot restore " + file.getName(), e);
        } finally { discard(temp); }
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
        app = (android.app.Application) c.getApplicationContext();
        SpectrogramCatalog.initialize(c);
        File[] copies = directory(c, "spectrogram-import").listFiles();
        if (copies != null) {
            for (File copy : copies) {
                if (copy.getName().startsWith("view-") && copy.getName().endsWith(".bin")) discard(copy);
            }
        }
        File dir = directory(c, "spectrograms");
        // The last preference update can be lost when a process dies or
        // storage fills up. Only native recordings qualify for salvage.
        File[] recordings = dir.listFiles();
        if (recordings != null) {
            // A process may have exited after reserving a name but before creating the file.
            SharedPreferences.Editor stale = origins(c).edit();
            for (String name : origins(c).getAll().keySet()) {
                File target = new File(dir, name);
                if (!target.exists() && !SpectrogramCatalog.retained(target)
                        && !pending(c).contains(name) && !saved(c).contains(name)
                        && !destinations(c).contains(name)) stale.remove(name);
            }
            stale.apply();
            for (File file : recordings) {
                String name = file.getName();
                if (name.endsWith(".aswf.converting")) discard(file);
                if (!name.endsWith(".aswf") || !file.isFile() || pending(c).contains(name)) continue;
                if (receipt(c, file) != null) release(file);
                else if (!saved(c).contains(name)) {
                    if (nativeRecording(c, name)) pending(c).edit().putLong(name, INTERRUPTED).apply();
                    else if (origins(c).contains(name) || name.startsWith("Converted-"))
                        pending(c).edit().putLong(name, -1).apply();
                }
            }
        }
        initialized = true;
    }

    // The catalog and publication receipts refer to private names even after cache eviction.
    // Never reassign one of these paths to an unrelated recording.
    private static SharedPreferences origins(Context c) {
        return c.getSharedPreferences("aswf-native", Context.MODE_PRIVATE);
    }

    static boolean nativeRecording(Context c, String name) {
        return origins(c).getBoolean(name, name.startsWith("Spectrogram-") || name.startsWith("Recovered-"));
    }

    static File conversionStage(Context c) throws IOException {
        initialize(c);
        checkSpace(c);
        return new File(directory(c, "spectrograms"), UUID.randomUUID() + ".aswf.converting");
    }

    static File newRecording(Context context) throws IOException {
        return newRecording(context, "Atom Spectra", System.currentTimeMillis());
    }

    static File newRecording(Context context, String title, long start) throws IOException {
        return reserve(context, SpectrogramName.recording(title, start), true, Collections.emptySet());
    }

    static File recoveryTarget(Context c, File original) throws IOException {
        return reserve(c, SpectrogramName.recovery(original.getName(), original.lastModified()),
                true, Collections.emptySet());
    }

    private static void checkSpace(Context context) throws IOException {
        if (new android.os.StatFs(context.getFilesDir().getPath()).getAvailableBytes() < RESERVE)
            throw new IOException(context.getString(R.string.spg_disk));
    }

    private static Set<String> privateNames(Context c) throws IOException {
        initialize(c);
        Set<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        names.addAll(origins(c).getAll().keySet());
        names.addAll(saved(c).getAll().keySet());
        names.addAll(pending(c).getAll().keySet());
        names.addAll(destinations(c).getAll().keySet());
        SpectrogramCatalog.addNames(names);
        return names;
    }

    private static synchronized File reserve(Context c, String requested, boolean recording,
                                             Set<String> external) throws IOException {
        checkSpace(c);
        Set<String> used = privateNames(c);
        used.addAll(external);
        File folder = directory(c, "spectrograms");
        String name = SpectrogramName.available(requested, used);
        // The SDK requires an absent target. Persist its origin before creating any bytes.
        while (new File(folder, name).exists()) {
            used.add(name);
            name = SpectrogramName.available(requested, used);
        }
        if (!origins(c).edit().putBoolean(name, recording).commit()) {
            origins(c).edit().remove(name).apply();
            throw new IOException("Cannot reserve ASWF file name");
        }
        return new File(folder, name);
    }

    static synchronized void abandonConversion(Context c, File file) {
        if (SpectrogramCatalog.retained(file)) return;
        discard(file);
        if (!file.exists()) origins(c).edit().remove(file.getName()).apply();
    }

    static SpectrogramName describe(Context c, Uri uri, String name, long modifiedMillis) {
        SpectrogramName parsed = SpectrogramName.parse(name, modifiedMillis);
        if ("TXT".equals(parsed.type) && (!parsed.dated || parsed.title.isEmpty())) {
            try (InputStream input = c.getContentResolver().openInputStream(uri)) {
                if (input != null) return parsed.readHeader(input);
            } catch (IOException | RuntimeException ignored) {
                // A provider may expose a name before its content becomes available.
            }
        }
        return parsed;
    }

    static String displayName(Context c, Uri uri) {
        if ("file".equals(uri.getScheme())) return new File(uri.getPath()).getName();
        DocumentFile doc = DocumentFile.fromSingleUri(c, uri);
        String name = doc == null ? null : doc.getName();
        return name != null ? name : "Atom Spectra.txt";
    }

    private static long modified(Context c, Uri uri) {
        if ("file".equals(uri.getScheme())) return new File(uri.getPath()).lastModified();
        DocumentFile doc = DocumentFile.fromSingleUri(c, uri);
        return doc == null ? 0 : doc.lastModified();
    }

    static File newConversion(Context c, Uri uri, String raw, File local) throws IOException {
        SpectrogramName name = SpectrogramName.parse(raw, 0);
        if (!name.dated || name.title.isEmpty()) {
            try (InputStream in = new FileInputStream(local)) {
                name = SpectrogramName.parse(raw, modified(c, uri)).readHeader(in);
            }
        }
        return reserve(c, name.output(), false, workingNames(c, workingDirectory(c)));
    }

    static List<String> preview(Context c, List<Uri> uris, List<String> rawNames) throws IOException {
        List<String> result = new ArrayList<>();
        Set<String> used = null;
        for (int i = 0; i < uris.size(); i++) {
            String raw = rawNames.get(i);
            SpectrogramName name = SpectrogramName.parse(raw, 0);
            if (!"TXT".equals(name.type)) {
                result.add(raw);
                continue;
            }
            if (used == null) {
                used = privateNames(c);
                used.addAll(workingNames(c, workingDirectory(c)));
            }
            if (!name.dated || name.title.isEmpty())
                name = describe(c, uris.get(i), raw, modified(c, uris.get(i)));
            String target = SpectrogramName.available(name.output(), used);
            used.add(target);
            result.add(target);
        }
        return result;
    }

    // Only query names, never file contents, and never on the recorder or under its locks.
    private static Set<String> workingNames(Context c, String dir) {
        Set<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        if (dir == null) return names;
        if (dir.startsWith("/")) {
            String[] files = new File(dir).list();
            if (files != null) Collections.addAll(names, files);
            return names;
        }
        try {
            Uri tree = Uri.parse(dir);
            Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree,
                    DocumentsContract.getTreeDocumentId(tree));
            String[] columns = {DocumentsContract.Document.COLUMN_DISPLAY_NAME};
            try (Cursor cursor = c.getContentResolver().query(children, columns, null, null, null)) {
                if (cursor != null) while (cursor.moveToNext()) {
                    if (!cursor.isNull(0)) names.add(cursor.getString(0));
                }
            }
        } catch (RuntimeException ignored) {
            // Offline provider: keep the verified private copy. Creation is exclusive.
        }
        return names;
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

    static boolean canResume(Context c, java.util.List<File> parts, String identity) {
        synchronized (SpectrogramStorage.class) {
            if (parts.isEmpty() || identity == null || !java.util.Collections.disjoint(finishing, parts)) return false;
        }
        try {
            for (File file : parts) {
                if (pending(c).getLong(file.getName(), 0) == INTERRUPTED) return false;
                if (file.isFile()) {
                    if (!SpectrogramRecovery.sameDevice(file, identity)) return false;
                } else {
                    String proof = receipt(c, file);
                    if (proof == null) return false;
                    org.json.JSONObject record = new org.json.JSONObject(proof);
                    if (!identity.equals(record.optString("device"))) return false;
                    Uri uri = Uri.parse(record.getString("uri"));
                    try (android.content.res.AssetFileDescriptor fd =
                                 c.getContentResolver().openAssetFileDescriptor(uri, "r")) {
                        if (fd == null || (fd.getLength() >= 0 && fd.getLength() != record.getLong("size"))) return false;
                    }
                }
            }
            return true;
        } catch (Exception e) { return false; }
    }

    // Pin restored files until the model takes ownership, also across the first device reply.
    static final class ReadLease implements AutoCloseable {
        private final java.util.List<File> files;
        private boolean closed;

        ReadLease(java.util.List<File> files) {
            this.files = files;
            beginExport();
        }

        void restore(Context c, CancellationToken token) throws IOException {
            for (File file : files) materialize(c, file, token);
        }

        @Override public synchronized void close() {
            if (closed) return;
            closed = true;
            for (File file : files) release(file);
            endExport();
        }
    }

    private static synchronized void finished(File file) {
        finishing.remove(file);
        if (retired.contains(file)) release(file);
        if (app != null) app.sendBroadcast(new android.content.Intent(Constants.ACTION.ACTION_UPDATE_MENU)
                .setPackage(Constants.PACKAGE_NAME));
    }

    static synchronized java.util.List<File> interrupted(Context c) throws IOException {
        initialize(c);
        java.util.List<File> result = new ArrayList<>();
        File dir = directory(c, "spectrograms");
        for (String name : pending(c).getAll().keySet()) {
            if (name.equals(new File(name).getName()) && pending(c).getLong(name, INTERRUPTED) == INTERRUPTED) {
                File file = new File(dir, name);
                if (file.isFile() && !finishing.contains(file)) {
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
        // The interrupted original has no verified receipt and is preserved.
    }

    static void checkPending(Context c, Runnable finished) {
        Context app = c.getApplicationContext();
        localChecks.execute(() -> {
            try { initialize(app); }
            catch (IOException e) { AtomSpectraLog.error(app, TAG, "Cannot list local recordings", e); }
            finished.run();
        });
    }

    static void scanForResume(Context c, String identity, ProgressCallback<java.util.List<File>> done) {
        Context context = c.getApplicationContext();
        resumeChecks.execute(() -> done.accept(SpectrogramCatalog.resumable(context, identity)));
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
    private static final java.util.concurrent.ExecutorService resumeChecks =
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
                if (!retry || !nativeRecording(c, file.getName())) throw invalid;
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
        name = SpectrogramName.available(name, workingNames(c, dir));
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
            byte[] digest = null;
            try (InputStream source = new FileInputStream(file)) {
                digest = transfer(source, null);
                checkCopy(c, document, digest);
            } catch (IOException | RuntimeException e) {
                // A user could have replaced the document after a crash. Never
                // overwrite or delete it. An explicit retry creates a new copy.
                if (!retry) throw e;
                document = null;
                outputName = "Retry-" + outputName;
            }
            if (document != null) {
                published(c, file, status, document, digest);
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
        published(c, file, status, target, digest);
    }

    private static void published(Context c, File file, Status status, Uri target, byte[] digest) throws IOException {
        SharedPreferences.Editor edit = saved(c).edit();
        if (status == Status.COMPLETE) {
            try {
                org.json.JSONObject proof = new org.json.JSONObject().put("uri", target.toString())
                        .put("size", file.length()).put("sha256",
                                android.util.Base64.encodeToString(digest, android.util.Base64.NO_WRAP))
                        .put("device", SpectrogramRecovery.nativeIdentity(file));
                edit.putString(file.getName(), proof.toString());
            } catch (org.json.JSONException e) { throw new IOException(e); }
        } else edit.putBoolean(file.getName(), true);
        if (!edit.commit()) throw new IOException("Cannot persist ASWF verification");
        if (!pending(c).edit().remove(file.getName()).commit()) {
            pending(c).edit().putLong(file.getName(), -1).apply();
            throw new IOException("Cannot persist ASWF publication");
        }
        destinations(c).edit().remove(file.getName()).apply();
        if (status == Status.COMPLETE) {
            release(file);
            SpectrogramMetadataCache.published(c, target);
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
