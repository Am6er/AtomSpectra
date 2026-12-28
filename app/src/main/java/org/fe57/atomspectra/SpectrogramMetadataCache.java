package org.fe57.atomspectra;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.net.Uri;
import android.os.CancellationSignal;
import android.text.TextUtils;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static android.provider.DocumentsContract.Document.*;

/** Disposable UI metadata only. Never used for import, publication receipts or measurement data. */
final class SpectrogramMetadataCache extends SQLiteOpenHelper {
    // Bump when the interpretation of a header changes. Old rows are cheap to rebuild.
    private static final int VERSION = 3;
    private static final int BATCH = 400;
    private static final ExecutorService updates = Executors.newSingleThreadExecutor();
    private static final ExecutorService closer = Executors.newSingleThreadExecutor();
    private static SpectrogramMetadataCache instance;
    private static volatile long epoch;
    private static long nextTrim;
    private final File path;

    private SpectrogramMetadataCache(Context c, File path) {
        super(c, path.getAbsolutePath(), null, VERSION);
        this.path = path;
    }

    private static SQLiteDatabase database(Context c) {
        if (instance != null && !instance.path.exists()) {
            instance.close();
            instance = null;
        }
        if (instance == null) {
            Context app = c.getApplicationContext();
            instance = new SpectrogramMetadataCache(app, new File(app.getCacheDir(), "spectrogram-metadata.db"));
        }
        return instance.getWritableDatabase();
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE headers (id TEXT PRIMARY KEY, bytes INTEGER, modified INTEGER," +
                " format INTEGER, title TEXT, stamp INTEGER, timed_rows INTEGER, stored INTEGER)");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int from, int to) {
        db.execSQL("DROP TABLE IF EXISTS headers");
        onCreate(db);
    }

    @Override public void onDowngrade(SQLiteDatabase db, int from, int to) {
        onUpgrade(db, from, to);
    }

    static synchronized boolean clear(Context c) {
        epoch++;
        try {
            if (instance != null) instance.close();
            instance = null;
            File file = new File(c.getCacheDir(), "spectrogram-metadata.db");
            return !file.exists() || SQLiteDatabase.deleteDatabase(file);
        } catch (RuntimeException e) {
            warn(e);
            return false;
        }
    }

    private static void warn(Exception e) {
        Log.w(LogTag.SPECTROGRAM_ACT, "Picker metadata cache unavailable: " + e.getClass().getSimpleName());
    }

    static final class Document {
        final Uri uri;
        final String key, name;
        final long size, modified, generation;

        Document(Uri uri, long size, long modified) {
            this(uri, size, modified, null);
        }

        Document(Uri uri, long size, long modified, String name) {
            this.uri = uri;
            this.name = name;
            key = SpectrogramPicker.key(uri).toString();
            this.size = size;
            this.modified = modified;
            generation = epoch;
        }

        boolean known() { return size >= 0 && modified > 0; }

        boolean matches(long bytes, long time) {
            return known() && size == bytes && modified == time && generation == epoch;
        }
    }

    static Document stat(Context c, Uri uri, CancellationSignal signal) {
        try {
            if ("file".equals(uri.getScheme())) {
                File file = new File(uri.getPath());
                return file.isFile() ? new Document(uri, file.length(), file.lastModified(), file.getName()) : null;
            }
            String[] columns = {COLUMN_SIZE, COLUMN_LAST_MODIFIED, COLUMN_DISPLAY_NAME};
            try (Cursor cursor = c.getContentResolver().query(uri, columns, null, null, null, signal)) {
                if (cursor == null || !cursor.moveToFirst()) return null;
                int name = cursor.getColumnIndex(COLUMN_DISPLAY_NAME);
                return new Document(uri, number(cursor, cursor.getColumnIndex(COLUMN_SIZE), -1),
                        number(cursor, cursor.getColumnIndex(COLUMN_LAST_MODIFIED), 0),
                        name < 0 || cursor.isNull(name) ? null : cursor.getString(name));
            }
        } catch (RuntimeException ignored) { return null; }
    }

    static long number(Cursor cursor, int index, long fallback) {
        return index < 0 || cursor.isNull(index) ? fallback : cursor.getLong(index);
    }

    // Only local SQL while holding the class lock. No provider calls or file parsing here.
    static synchronized Map<String, SpectrogramMetadata> lookup(Context c, List<Document> files, boolean force) {
        Map<String, SpectrogramMetadata> found = new HashMap<>();
        if (files.isEmpty()) return found;
        try {
            if (instance == null && !new File(c.getCacheDir(), "spectrogram-metadata.db").exists()) return found;
            SQLiteDatabase db = database(c);
            for (int i = 0; i < files.size(); i += BATCH) {
                String[] ids = new String[Math.min(BATCH, files.size() - i)];
                Map<String, Document> group = new HashMap<>();
                for (int j = 0; j < ids.length; j++) {
                    Document file = files.get(i + j);
                    ids[j] = file.key;
                    group.put(file.key, file);
                }
                String where = "id IN (" + TextUtils.join(",", Collections.nCopies(ids.length, "?")) + ")";
                if (force) {
                    db.delete("headers", where, ids);
                    continue;
                }
                try (Cursor rows = db.rawQuery("SELECT id,bytes,modified,format,title,stamp,timed_rows FROM headers WHERE " + where, ids)) {
                    while (rows.moveToNext()) {
                        Document file = group.get(rows.getString(0));
                        if (file != null && file.matches(rows.getLong(1), rows.getLong(2)))
                            found.put(file.key, new SpectrogramMetadata(rows.getInt(3), rows.getString(4),
                                    rows.getLong(5), rows.getInt(6) != 0));
                    }
                }
            }
        } catch (RuntimeException e) { warn(e); }
        return found;
    }

    static final class Update {
        final Document file;
        final SpectrogramMetadata header;

        Update(Document file, SpectrogramMetadata header) {
            this.file = file;
            this.header = header;
        }
    }

    static synchronized void store(Context c, List<Update> batch, CancellationSignal signal) {
        if (batch.isEmpty() || signal != null && signal.isCanceled()) return;
        try {
            SQLiteDatabase db = null;
            try {
                for (Update update : batch) {
                    Document file = update.file;
                    if (!file.known() || file.generation != epoch) continue;
                    // A stale batch delivered after Clear must not recreate the database.
                    if (db == null) {
                        SQLiteDatabase current = database(c);
                        current.beginTransaction();
                        db = current;
                    }
                    ContentValues values = new ContentValues();
                    values.put("id", file.key);
                    values.put("bytes", file.size);
                    values.put("modified", file.modified);
                    values.put("format", update.header.format);
                    values.put("title", update.header.title);
                    values.put("stamp", update.header.time);
                    values.put("timed_rows", update.header.timedRows ? 1 : 0);
                    values.put("stored", System.currentTimeMillis());
                    db.replaceOrThrow("headers", null, values);
                }
                if (db == null) return;
                long now = System.currentTimeMillis();
                if (now >= nextTrim) {
                    db.execSQL("DELETE FROM headers WHERE rowid IN (SELECT rowid FROM headers " +
                            "ORDER BY stored DESC LIMIT -1 OFFSET 10000)");
                }
                if (signal != null && signal.isCanceled()) return;
                db.setTransactionSuccessful();
                if (now >= nextTrim) nextTrim = now + 3600000;
            } finally {
                if (db != null) db.endTransaction();
            }
        } catch (RuntimeException e) { warn(e); }
    }

    static SpectrogramMetadata readStream(InputStream input, CancellationSignal signal) throws IOException {
        if (signal == null) return SpectrogramMetadata.read(input);
        // Once openAssetFileDescriptor returns, its signal no longer covers reads from a pipe.
        signal.setOnCancelListener(() -> closer.execute(() -> {
            try { input.close(); } catch (IOException ignored) {}
        }));
        try {
            signal.throwIfCanceled();
            return SpectrogramMetadata.read(input);
        } finally { signal.setOnCancelListener(null); }
    }

    static Update read(Context c, Document before, CancellationSignal signal) {
        return read(c, before, signal, true);
    }

    private static Update read(Context c, Document before, CancellationSignal signal, boolean retry) {
        try {
            SpectrogramDirect writer = SpectrogramDirect.active(before.uri);
            if (writer != null) {
                SpectrogramMetadata current = writer.header;
                return current == null ? null : new Update(new Document(before.uri, -1, 0), current);
            }
            SpectrogramMetadata header;
            try (java.io.Closeable reservation = SpectrogramDirect.reserveRead(before.uri);
                 android.content.res.AssetFileDescriptor fd =
                         c.getContentResolver().openAssetFileDescriptor(before.uri, "r", signal)) {
                if (fd == null) return null;
                try (InputStream input = fd.createInputStream()) {
                    header = readStream(input, signal);
                }
            }
            if (signal != null) signal.throwIfCanceled();
            if (before.known()) {
                Document after = stat(c, before.uri, signal);
                if (before.generation != epoch || signal != null && signal.isCanceled()) return null;
                if (after != null && ((after.size >= 0 && before.size != after.size)
                        || (after.modified > 0 && before.modified != after.modified))) {
                    // Retry at most once. A growing recording must not keep this queue busy forever.
                    return retry ? read(c, after, signal, false) : null;
                }
                if (after == null || !after.known()) {
                    // A provider can expose attributes only in a directory listing. Display once.
                    return new Update(new Document(before.uri, -1, 0), header);
                }
            }
            return new Update(before, header);
        } catch (IOException | RuntimeException ignored) {
            // A transient failure must never become a cached "untitled" result.
            return null;
        }
    }

    static void published(Context c, Uri uri) {
        Context app = c.getApplicationContext();
        long request = epoch;
        updates.execute(() -> {
            if (request == epoch) refresh(app, uri);
        });
    }

    static void refresh(Context c, Uri uri) {
        Document file = stat(c, uri, null);
        if (file == null || !file.known()) return;
        Update update = read(c, file, null);
        if (update != null) store(c, Collections.singletonList(update), null);
    }

    // Reconcile against the bytes actually opened, even when a replacement kept both attributes.
    static void opened(Context c, Document before, SpectrogramMetadata actual) {
        if (before == null || !before.known()) return;
        Context app = c.getApplicationContext();
        updates.execute(() -> {
            if (before.generation != epoch) return;
            Document after = stat(app, before.uri, null);
            if (after != null && before.matches(after.size, after.modified))
                store(app, Collections.singletonList(new Update(before, actual)), null);
        });
    }
}
