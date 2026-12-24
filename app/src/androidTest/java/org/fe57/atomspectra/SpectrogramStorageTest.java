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
import java.io.RandomAccessFile;
import java.util.Arrays;
import java.util.UUID;
import static org.junit.Assert.*;

public class SpectrogramStorageTest {
    private final Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();
    private final String device = UUID.randomUUID().toString();
    private final String id = UUID.randomUUID().toString();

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

    private File part() throws Exception {
        File file = SpectrogramStorage.newRecording(app);
        JSONObject meta = new JSONObject().put("source", "native").put("kind", "segment")
                .put("base_us", "0").put("calibration", new JSONArray().put(0).put(1))
                .put("original", new JSONObject().put("device_id", device));
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(
                file.getPath(), meta, 3, new long[]{0, 0, 0})) {
            writer.write(new long[]{1, 2, 3}, 1000000);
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
        assertEquals(Arrays.asList(last), SpectrogramCatalog.resumable(app, device));
        assertFalse(SpectrogramCatalog.localFiles(app).contains(last));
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
}
