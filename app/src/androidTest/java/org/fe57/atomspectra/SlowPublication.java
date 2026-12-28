package org.fe57.atomspectra;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import androidx.documentfile.provider.DocumentFile;
import org.json.JSONObject;

import java.io.File;
import java.io.OutputStream;

import static org.junit.Assert.*;

// Pause the provider in openDocument, after cleanup has checked the private
// file, or after a restorer has read the receipt it intends to materialize.
final class SlowPublication implements AutoCloseable {
    private final Context app;
    private final String device;
    final File source;
    final byte[] original;
    final DocumentFile document, gate;
    final SharedPreferences saved, pending;

    SlowPublication(Context app, File source, String device) throws Exception {
        this.app = app;
        this.source = source;
        this.device = device;
        saved = app.getSharedPreferences("published-aswf", 0);
        pending = app.getSharedPreferences("pending-aswf", 0);
        original = java.nio.file.Files.readAllBytes(source.toPath());
        String prefix = "Run" + System.nanoTime();
        DocumentFile tree = DocumentFile.fromTreeUri(app, SpectrogramTestDocuments.grant(app));
        assertNotNull(tree);
        document = tree.createFile("application/octet-stream", prefix + "Delayed.aswf");
        assertNotNull(document);
        try (OutputStream out = app.getContentResolver().openOutputStream(document.getUri())) {
            assertNotNull(out);
            out.write(original);
        }
        record(document.getUri(), original);
        gate = tree.createFile("text/plain", prefix + "Hold.txt");
        assertNotNull(gate);
    }

    void record(Uri uri, byte[] bytes) throws Exception {
        byte[] digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes);
        JSONObject proof = new JSONObject().put("uri", uri.toString()).put("device", device)
                .put("size", bytes.length).put("sha256",
                        android.util.Base64.encodeToString(digest, android.util.Base64.NO_WRAP));
        assertTrue(saved.edit().putString(source.getName(), proof.toString()).commit());
    }

    void awaitRead() throws InterruptedException {
        long end = android.os.SystemClock.elapsedRealtime() + 10000;
        while (gate.length() != 1 && android.os.SystemClock.elapsedRealtime() < end) Thread.sleep(25);
        assertEquals("waiting for provider to start the read", 1, gate.length());
    }

    void resume() { assertTrue(gate.delete()); }

    void assertOriginal() throws Exception {
        try (java.io.InputStream in = app.getContentResolver().openInputStream(document.getUri())) {
            assertNotNull(in);
            java.io.DataInputStream data = new java.io.DataInputStream(in);
            byte[] actual = new byte[original.length];
            data.readFully(actual);
            assertEquals(-1, data.read());
            assertArrayEquals(original, actual);
        }
    }

    @Override public void close() {
        if (gate.exists()) resume();
        assertTrue(document.delete());
    }
}
