package org.fe57.atomspectra;

import android.content.ContentResolver;
import android.content.Context;
import android.content.ContextWrapper;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.CancellationSignal;
import android.provider.DocumentsContract;

import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

public class SpectrogramMetadataCoverageTest {
    private final Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();

    @Test public void cacheStoreLookupClearAndDocumentGuards() throws Exception {
        SpectrogramMetadataCache.clear(app);
        SpectrogramMetadataCache.clear(app);
        File file = new File(app.getCacheDir(), "metadata-cov-" + System.nanoTime() + ".aswf");
        assertTrue(file.createNewFile());
        try {
            Uri uri = Uri.fromFile(file);
            SpectrogramMetadataCache.Document doc =
                    new SpectrogramMetadataCache.Document(uri, file.length(), file.lastModified(), file.getName());
            assertTrue(doc.known());
            assertTrue(doc.matches(file.length(), file.lastModified()));
            assertFalse(doc.matches(file.length() + 1, file.lastModified()));
            assertFalse(new SpectrogramMetadataCache.Document(uri, -1, 0).known());
            assertTrue(SpectrogramMetadataCache.lookup(app,
                    Collections.singletonList(doc), false).isEmpty());

            SpectrogramMetadataCache.store(app, Collections.emptyList(), null);
            CancellationSignal cancelled = new CancellationSignal();
            cancelled.cancel();
            SpectrogramMetadataCache.store(app,
                    Collections.singletonList(new SpectrogramMetadataCache.Update(
                            doc, new SpectrogramMetadata(8, "cancelled", 1234, true))), cancelled);
            assertTrue("cancelled store must not publish metadata",
                    SpectrogramMetadataCache.lookup(app, Collections.singletonList(doc), false).isEmpty());
            SpectrogramMetadataCache.store(app,
                    Collections.singletonList(new SpectrogramMetadataCache.Update(
                            doc, new SpectrogramMetadata(8, "stored", 1234, true))), null);
            Map<String, SpectrogramMetadata> found = SpectrogramMetadataCache.lookup(app,
                    Collections.singletonList(doc), false);
            assertEquals(1, found.size());
            assertEquals("stored", found.get(doc.key).title);
            assertTrue(found.get(doc.key).timedRows);
            assertTrue(SpectrogramMetadataCache.lookup(app,
                    Collections.singletonList(doc), true).isEmpty());
            assertTrue("force refresh must invalidate the stored row for later lookups",
                    SpectrogramMetadataCache.lookup(app, Collections.singletonList(doc), false).isEmpty());
            assertTrue(SpectrogramMetadataCache.lookup(app, Collections.emptyList(), false).isEmpty());

            // Stale generation is skipped without creating a database.
            SpectrogramMetadataCache.clear(app);
            SpectrogramMetadataCache.store(app,
                    Collections.singletonList(new SpectrogramMetadataCache.Update(
                            doc, new SpectrogramMetadata(8, "stale", 1, false))), null);
            assertFalse(new File(app.getCacheDir(), "spectrogram-metadata.db").exists());

            SpectrogramMetadataCache.Document afterClear =
                    new SpectrogramMetadataCache.Document(uri, file.length(), file.lastModified(), file.getName());
            SpectrogramMetadataCache.store(app,
                    Collections.singletonList(new SpectrogramMetadataCache.Update(
                            afterClear, new SpectrogramMetadata(8, "fresh", 2, false))), null);
            assertTrue(new File(app.getCacheDir(), "spectrogram-metadata.db").exists());
            SpectrogramMetadataCache.clear(app);
            assertFalse(new File(app.getCacheDir(), "spectrogram-metadata.db").exists());
            SpectrogramMetadataCache.clear(app);

            MatrixCursor valueCursor = new MatrixCursor(new String[]{"v"});
            valueCursor.addRow(new Object[]{7});
            assertTrue(valueCursor.moveToFirst());
            assertEquals(7L, SpectrogramMetadataCache.number(valueCursor, 0, -1));
            MatrixCursor nullCursor = new MatrixCursor(new String[]{"v"});
            nullCursor.addRow(new Object[]{null});
            assertTrue(nullCursor.moveToFirst());
            assertEquals(-1L, SpectrogramMetadataCache.number(nullCursor, 0, -1));
            assertEquals(-1L, SpectrogramMetadataCache.number(
                    new MatrixCursor(new String[]{"v"}), -1, -1));

            assertNull(SpectrogramMetadataCache.stat(app, Uri.fromFile(new File(app.getCacheDir(), "missing")), null));
            assertNull(SpectrogramMetadataCache.stat(app, Uri.parse("content://invalid.invalid/none"), null));
            SpectrogramMetadataCache.refresh(app, Uri.fromFile(new File(app.getCacheDir(), "missing")));
            SpectrogramMetadataCache.refresh(app, Uri.parse("content://invalid.invalid/none"));
            SpectrogramMetadataCache.opened(app, null, new SpectrogramMetadata(8, "", 0));
            SpectrogramMetadataCache.opened(app,
                    new SpectrogramMetadataCache.Document(uri, -1, 0), new SpectrogramMetadata(8, "", 0));
            assertEquals(0, SpectrogramMetadataCache.readStream(
                    new ByteArrayInputStream(new byte[]{1, 2, 3}), null).format);
            try {
                SpectrogramMetadataCache.readStream(new ByteArrayInputStream(new byte[]{'A', 'S', 'W', '9'}),
                        new CancellationSignal());
                fail("unknown ASWF version accepted");
            } catch (java.io.IOException expected) {
                // expected
            }
        } finally {
            SpectrogramMetadataCache.clear(app);
            SpectrogramStorage.discard(file);
        }
    }

    @Test public void clearReportsMissingAndUndeletableDatabase() throws Exception {
        File root = new File(app.getCacheDir(), "metadata-cov-clear-" + System.nanoTime());
        File cache = new File(root, "cache");
        File blocker = new File(cache, "spectrogram-metadata.db");
        File payload = new File(blocker, "occupied");
        try {
            assertTrue(cache.mkdirs());
            assertTrue(blocker.mkdir());
            assertTrue(payload.createNewFile());
            Context isolated = new ContextWrapper(app) {
                @Override public File getCacheDir() { return cache; }
            };
            // Clear reports failure and leaves the occupying cache path untouched.
            assertFalse(SpectrogramMetadataCache.clear(isolated));
            assertTrue(blocker.isDirectory());
            assertTrue(payload.isFile());
            // Once the blocker is gone, clearing a missing database is a success.
            assertTrue(payload.delete());
            assertTrue(blocker.delete());
            assertTrue(SpectrogramMetadataCache.clear(isolated));
            assertFalse(blocker.exists());
        } finally {
            payload.delete();
            blocker.delete();
            cache.delete();
            root.delete();
        }
    }

    @Test public void unknownSafDocumentIsDisplayedWithoutCachingOrDisturbingNeighbor() throws Exception {
        Uri tree = SpectrogramTestDocuments.grant(app);
        Uri parent = DocumentsContract.buildDocumentUriUsingTree(tree, "fixtures");
        long run = System.nanoTime() & Long.MAX_VALUE;
        String name = "Run" + run + "UnknownCoverage.txt";
        String neighborName = "Run" + run + "KnownNeighbor.txt";
        Uri unknownUri = null;
        Uri neighborUri = null;
        List<SpectrogramMetadataCache.Document> owned = new ArrayList<>();
        try {
            unknownUri = createSafRecording(parent, name, "Displayed once");
            neighborUri = createSafRecording(parent, neighborName, "Known neighbor");
            SpectrogramMetadataCache.Document neighbor =
                    SpectrogramMetadataCache.stat(app, neighborUri, null);
            assertNotNull(neighbor);
            assertTrue(neighbor.known());
            owned.add(neighbor);
            SpectrogramMetadataCache.refresh(app, neighborUri);
            assertEquals("Known neighbor", cached(neighbor).title);

            SpectrogramMetadataCache.Document unknown =
                    new SpectrogramMetadataCache.Document(unknownUri, -1, 0, name);
            assertFalse(unknown.known());
            SpectrogramMetadataCache.Update update = SpectrogramMetadataCache.read(app, unknown, null);
            assertNotNull(update);
            assertEquals(3, update.header.format);
            assertEquals("Displayed once", update.header.title);
            assertTrue(update.header.timedRows);
            assertFalse(update.file.known());
            SpectrogramMetadataCache.store(app, Collections.singletonList(update), null);

            SpectrogramMetadataCache.Document current =
                    SpectrogramMetadataCache.stat(app, unknownUri, null);
            assertNotNull(current);
            assertTrue(current.known());
            owned.add(current);
            Map<String, SpectrogramMetadata> found = SpectrogramMetadataCache.lookup(app,
                    Arrays.asList(current, neighbor), false);
            assertEquals(1, found.size());
            assertFalse(found.containsKey(unknown.key));
            assertEquals("Known neighbor", found.get(neighbor.key).title);
            assertEquals("Known neighbor", cached(neighbor).title);

            SpectrogramMetadataCache.Update known = SpectrogramMetadataCache.read(app, current, null);
            assertNotNull(known);
            assertEquals("Displayed once", known.header.title);
            assertTrue(known.file.known());
            SpectrogramMetadataCache.store(app, Collections.singletonList(known), null);
            assertEquals("Displayed once", cached(current).title);
            assertEquals("Known neighbor", cached(neighbor).title);
        } finally {
            deleteSaf(unknownUri);
            deleteSaf(neighborUri);
            if (!owned.isEmpty()) SpectrogramMetadataCache.lookup(app, owned, true);
        }
    }

    @Test public void malformedUpdateRollsBackBatchAndKeepsNeighborMetadata() throws Exception {
        String prefix = "metadata-cov-rollback-" + System.nanoTime();
        File acceptedFile = new File(app.getCacheDir(), prefix + "-accepted.txt");
        File neighborFile = new File(app.getCacheDir(), prefix + "-neighbor.txt");
        List<SpectrogramMetadataCache.Document> owned = new ArrayList<>();
        try {
            writeRecording(acceptedFile, "Old accepted");
            writeRecording(neighborFile, "Old neighbor");
            SpectrogramMetadataCache.Document accepted =
                    SpectrogramMetadataCache.stat(app, Uri.fromFile(acceptedFile), null);
            SpectrogramMetadataCache.Document neighbor =
                    SpectrogramMetadataCache.stat(app, Uri.fromFile(neighborFile), null);
            assertNotNull(accepted);
            assertNotNull(neighbor);
            assertTrue(accepted.known());
            assertTrue(neighbor.known());
            owned.add(accepted);
            owned.add(neighbor);
            SpectrogramMetadataCache.refresh(app, accepted.uri);
            SpectrogramMetadataCache.refresh(app, neighbor.uri);
            assertEquals("Old accepted", cached(accepted).title);
            assertEquals("Old neighbor", cached(neighbor).title);

            // A malformed entry rolls back the earlier replacement and leaves the neighbor intact.
            SpectrogramMetadataCache.store(app, Arrays.asList(
                    new SpectrogramMetadataCache.Update(accepted,
                            new SpectrogramMetadata(3, "Must roll back", 123456L, true)),
                    new SpectrogramMetadataCache.Update(neighbor, null)), null);
            assertEquals("Old accepted", cached(accepted).title);
            assertEquals(1470000000000L, cached(accepted).time);
            assertTrue(cached(accepted).timedRows);
            assertEquals("Old neighbor", cached(neighbor).title);

            SpectrogramMetadataCache.store(app, Collections.singletonList(
                    new SpectrogramMetadataCache.Update(accepted,
                            new SpectrogramMetadata(3, "Recovered", 42L, true))), null);
            assertEquals("Recovered", cached(accepted).title);
            assertEquals(42L, cached(accepted).time);
            assertTrue(cached(accepted).timedRows);
            assertEquals("Old neighbor", cached(neighbor).title);
        } finally {
            if (acceptedFile.exists()) assertTrue(acceptedFile.delete());
            if (neighborFile.exists()) assertTrue(neighborFile.delete());
            if (!owned.isEmpty()) SpectrogramMetadataCache.lookup(app, owned, true);
        }
    }

    private SpectrogramMetadata cached(SpectrogramMetadataCache.Document doc) {
        return SpectrogramMetadataCache.lookup(app, Collections.singletonList(doc), false).get(doc.key);
    }

    private Uri createSafRecording(Uri parent, String name, String title) throws Exception {
        ContentResolver resolver = app.getContentResolver();
        Uri uri = DocumentsContract.createDocument(resolver, parent, "text/plain", name);
        assertNotNull(uri);
        try (OutputStream out = resolver.openOutputStream(uri)) {
            assertNotNull(out);
            out.write(SpectrogramTestDocuments.legacyRecording(title, 1470000000000L));
        }
        return uri;
    }

    private void deleteSaf(Uri uri) {
        if (uri == null) return;
        try {
            DocumentsContract.deleteDocument(app.getContentResolver(), uri);
        } catch (FileNotFoundException alreadyGone) {
            // Cleanup also runs when the test has already deleted the document.
        }
    }

    private void writeRecording(File file, String title) throws Exception {
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(SpectrogramTestDocuments.legacyRecording(title, 1470000000000L));
        }
    }
}
