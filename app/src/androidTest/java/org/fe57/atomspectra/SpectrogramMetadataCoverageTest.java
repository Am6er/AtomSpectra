package org.fe57.atomspectra;

import android.content.Context;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.CancellationSignal;

import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.util.Collections;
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
}
