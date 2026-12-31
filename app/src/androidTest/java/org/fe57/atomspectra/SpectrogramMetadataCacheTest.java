package org.fe57.atomspectra;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.os.CancellationSignal;
import android.os.SystemClock;
import android.view.View;
import android.view.inspector.WindowInspector;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.TextView;

import androidx.test.core.app.ActivityScenario;
import androidx.test.filters.SdkSuppress;
import androidx.test.platform.app.InstrumentationRegistry;

import org.fe57.atomspectra.SpectrogramMetadataCache.Document;
import org.fe57.atomspectra.SpectrogramMetadataCache.Update;
import org.junit.Test;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.*;

public class SpectrogramMetadataCacheTest {
    private final Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();

    private void write(File file, String title) throws Exception {
        try (FileOutputStream stream = new FileOutputStream(file)) {
            stream.write(SpectrogramTestDocuments.legacyRecording(title, 1470000000000L));
        }
    }

    @Test public void cachePreservesWhetherTextContainsTimeRows() throws Exception {
        File single = File.createTempFile("single", ".txt", app.getCacheDir());
        File series = File.createTempFile("series", ".txt", app.getCacheDir());
        List<Document> files = new ArrayList<>();
        try {
            byte[] recording = SpectrogramTestDocuments.legacyRecording("Lake", 1470000000000L);
            try (FileOutputStream out = new FileOutputStream(single)) {
                String text = new String(recording, StandardCharsets.UTF_8);
                out.write(text.substring(0, text.indexOf("1470000001000\n")).getBytes(StandardCharsets.UTF_8));
            }
            try (FileOutputStream out = new FileOutputStream(series)) { out.write(recording); }
            for (File file : new File[]{single, series}) {
                Document doc = SpectrogramMetadataCache.stat(app, Uri.fromFile(file), null);
                assertNotNull(doc);
                files.add(doc);
                Update update = SpectrogramMetadataCache.read(app, doc, null);
                assertNotNull(update);
                SpectrogramMetadataCache.store(app, Collections.singletonList(update), null);
            }
            assertFalse(cached(files.get(0)).timedRows);
            assertTrue(cached(files.get(1)).timedRows);
        } finally {
            SpectrogramMetadataCache.lookup(app, files, true);
            assertTrue(single.delete());
            assertTrue(series.delete());
        }
    }

    private SpectrogramMetadata cached(Document doc) {
        return SpectrogramMetadataCache.lookup(app, Collections.singletonList(doc), false).get(doc.key);
    }

    @Test public void schemaChangesEvictionAndUnavailableCacheNeverLoseRecordings() throws Exception {
        File file = File.createTempFile("station", ".txt", app.getCacheDir());
        File cache = new File(app.getCacheDir(), "spectrogram-metadata.db");
        try {
            write(file, "Lake");
            Uri uri = Uri.fromFile(file);
            for (int version : new int[]{1, 2, 4}) {
                assertTrue(SpectrogramMetadataCache.clear(app));
                try (android.database.sqlite.SQLiteDatabase old =
                             android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(cache, null)) {
                    old.execSQL("CREATE TABLE headers (obsolete INTEGER)");
                    old.setVersion(version);
                }
                Document doc = SpectrogramMetadataCache.stat(app, uri, null);
                assertNull(cached(doc));
                SpectrogramMetadataCache.refresh(app, uri);
                assertEquals("Lake", cached(doc).title);
                assertTrue(cache.delete()); // Simulate eviction between two picker openings.
                assertNull(cached(doc));
                SpectrogramMetadataCache.refresh(app, uri);
                assertEquals("Lake", cached(doc).title);
            }
            Context unavailable = new android.content.ContextWrapper(app) {
                @Override public File getCacheDir() { throw new SecurityException("cache unavailable"); }
                @Override public android.content.ContentResolver getContentResolver() {
                    throw new SecurityException("provider unavailable");
                }
            };
            assertFalse(SpectrogramMetadataCache.clear(unavailable));
            assertNotNull(SpectrogramMetadataCache.stat(app, uri, null));
            assertNull(SpectrogramMetadataCache.stat(unavailable, SpectrogramTestDocuments.TREE, null));
            SpectrogramMetadataCache.refresh(app, uri);
            assertEquals("Lake", cached(SpectrogramMetadataCache.stat(app, uri, null)).title);
        } finally {
            assertTrue(SpectrogramMetadataCache.clear(app));
            assertTrue(file.delete());
        }
    }

    @Test public void safMissingOrNullAttributesDisplayWithoutPersistingAHeader() throws Exception {
        Uri tree = SpectrogramTestDocuments.grant(app);
        Uri parent = DocumentsContract.buildDocumentUriUsingTree(tree, "fixtures");
        for (String mode : new String[]{"NullStat", "StampOnly", "LengthOnly"}) {
            String name = "Run" + System.nanoTime() + mode + ".txt";
            Uri uri = createSafSpectrum(parent, name, "Lake");
            try {
                Document direct = SpectrogramMetadataCache.stat(app, uri, null);
                assertNotNull(mode, direct);
                assertNull(mode, direct.name);
                assertFalse(mode, direct.known());
                if (mode.equals("LengthOnly")) assertTrue(direct.size > 0);
                else assertEquals(-1, direct.size);
                if (mode.equals("StampOnly")) assertTrue(direct.modified > 0);
                else assertEquals(0, direct.modified);
                Document listed = listedDocument(tree, uri, name);
                assertTrue(listed.known());
                Update update = SpectrogramMetadataCache.read(app, listed, null);
                assertNotNull(mode, update);
                assertEquals("Lake", update.header.title);
                assertFalse(update.file.known());
                SpectrogramMetadataCache.store(app, Collections.singletonList(update), null);
                SpectrogramMetadataCache.refresh(app, uri);
                SpectrogramMetadataCache.opened(app, direct, update.header);
                assertNull(mode, cached(listed));
            } finally { deleteSaf(uri); }
        }
    }

    private Document listedDocument(Uri tree, Uri uri, String name) {
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, "fixtures");
        try (android.database.Cursor cursor = app.getContentResolver().query(children,
                new String[]{"document_id", "_size", "last_modified"}, null, null, null)) {
            assertNotNull(cursor);
            while (cursor.moveToNext()) {
                if (name.equals(cursor.getString(0))) return new Document(uri, cursor.getLong(1), cursor.getLong(2));
            }
        }
        throw new AssertionError("Not listed: " + name);
    }

    @Test public void repeatedSafChangesStopAfterOneRetryWithoutCachingTheUnstableTitle() throws Exception {
        Uri tree = SpectrogramTestDocuments.grant(app);
        Uri parent = DocumentsContract.buildDocumentUriUsingTree(tree, "fixtures");
        Uri uri = createSafSpectrum(parent, "Run" + System.nanoTime() + "ChangingStamp.txt", "Changing");
        try {
            Document initial = SpectrogramMetadataCache.stat(app, uri, null);
            assertNotNull(initial);
            assertTrue(initial.known());
            assertNull(SpectrogramMetadataCache.read(app, initial, new CancellationSignal()));
            Document after = SpectrogramMetadataCache.stat(app, uri, null);
            assertNotNull(after);
            assertEquals(initial.modified + 120000, after.modified);
            assertNull(cached(initial));
            assertNull(cached(after));
        } finally { deleteSaf(uri); }
    }

    @Test public void listingOnlyMetadataIsDisplayedOnceWithoutCaching() throws Exception {
        Uri tree = SpectrogramTestDocuments.grant(app);
        android.content.ContentResolver resolver = app.getContentResolver();
        Uri parent = android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, "fixtures");
        String name = "Run" + System.nanoTime() + "ListingOnly.txt";
        Uri uri = android.provider.DocumentsContract.createDocument(resolver, parent, "text/plain", name);
        assertNotNull(uri);
        try {
            byte[] bytes = "FORMAT: 3\ncomment\n1470000000000\n0\n0\n0\nLake\nB3\n".getBytes(StandardCharsets.UTF_8);
            try (java.io.OutputStream out = resolver.openOutputStream(uri)) {
                assertNotNull(out);
                out.write(bytes);
            }
            Document listed = listedDocument(tree, uri, name);
            assertTrue(listed.known());
            assertEquals(bytes.length, listed.size);
            Document direct = SpectrogramMetadataCache.stat(app, uri, null);
            assertNull(direct);
            Update update = SpectrogramMetadataCache.read(app, listed, new CancellationSignal());
            assertNotNull(update);
            assertEquals("Lake", update.header.title);
            assertFalse(update.file.known());
            SpectrogramMetadataCache.store(app, Collections.singletonList(update), null);
            SpectrogramMetadataCache.opened(app, direct, update.header);
            assertNull(cached(listed));
        } finally { assertTrue(android.provider.DocumentsContract.deleteDocument(resolver, uri)); }
    }

    @Test public void cancellingDuringBatchRollsBackBothReplacementAndInsertion() throws Exception {
        File existing = File.createTempFile("existing", ".txt", app.getCacheDir());
        File added = File.createTempFile("added", ".txt", app.getCacheDir());
        try {
            write(existing, "Old");
            write(added, "New");
            Document first = SpectrogramMetadataCache.stat(app, Uri.fromFile(existing), null);
            Document second = SpectrogramMetadataCache.stat(app, Uri.fromFile(added), null);
            SpectrogramMetadataCache.refresh(app, first.uri);
            assertEquals("Old", cached(first).title);
            Update replacement = new Update(first, new SpectrogramMetadata(3, "Replacement", 123));
            Update insertion = SpectrogramMetadataCache.read(app, second, null);
            assertNotNull(insertion);
            CancellationSignal signal = new CancellationSignal();
            // Cancel between rows of a real SQLite transaction without a timing race.
            List<Update> batch = new java.util.AbstractList<Update>() {
                @Override public int size() { return 2; }
                @Override public Update get(int index) {
                    if (index == 0) return replacement;
                    if (index != 1) throw new IndexOutOfBoundsException();
                    signal.cancel();
                    return insertion;
                }
            };
            SpectrogramMetadataCache.store(app, batch, signal);
            assertTrue(signal.isCanceled());
            assertEquals("Old", cached(first).title);
            assertNull(cached(second));
            SpectrogramMetadataCache.store(app, Arrays.asList(replacement, insertion), new CancellationSignal());
            assertEquals("Replacement", cached(first).title);
            assertEquals("New", cached(second).title);
        } finally {
            assertTrue(existing.delete());
            assertTrue(added.delete());
        }
    }

    @Test public void stampCancellationForcedReadAndClear() throws Exception {
        File file = File.createTempFile("station", ".txt", app.getCacheDir());
        try {
            write(file, "Town");
            Uri uri = Uri.fromFile(file);
            Document doc = SpectrogramMetadataCache.stat(app, uri, null);
            assertTrue(doc.known());
            Update update = SpectrogramMetadataCache.read(app, doc, null);
            assertNotNull(update);
            CancellationSignal cancelled = new CancellationSignal();
            cancelled.cancel();
            SpectrogramMetadataCache.store(app, Collections.singletonList(update), cancelled);
            assertNull(cached(doc));
            SpectrogramMetadataCache.store(app, Collections.singletonList(update), null);
            assertEquals("Town", cached(doc).title);
            assertNull(cached(new Document(uri, doc.size + 1, doc.modified)));
            assertNull(cached(new Document(uri, doc.size, doc.modified + 1)));
            assertNull(cached(new Document(uri, -1, doc.modified)));
            assertNull(cached(new Document(uri, doc.size, 0)));
            write(file, "Station");
            Update retried = SpectrogramMetadataCache.read(app, doc, null);
            assertNotNull(retried);
            assertEquals(file.length(), retried.file.size);
            assertEquals("Station", retried.header.title);
            Document changed = SpectrogramMetadataCache.stat(app, uri, null);
            assertNull(cached(changed));
            SpectrogramMetadataCache.refresh(app, uri);
            assertEquals("Station", cached(changed).title);
            SpectrogramMetadataCache.lookup(app, Collections.singletonList(changed), true);
            assertNull(cached(changed));
            assertTrue(SpectrogramMetadataCache.clear(app));
            SpectrogramMetadataCache.store(app, Collections.singletonList(update), null);
            assertNull(cached(SpectrogramMetadataCache.stat(app, uri, null)));
            assertTrue(file.exists());
        } finally { assertTrue(file.delete()); }
    }

    @Test public void replacementWithSameSizeAndDateIsReconciledOnOpen() throws Exception {
        File file = File.createTempFile("same", ".txt", app.getCacheDir());
        try {
            write(file, "Town");
            Uri uri = Uri.fromFile(file);
            Document doc = SpectrogramMetadataCache.stat(app, uri, null);
            SpectrogramMetadataCache.refresh(app, uri);
            write(file, "Lake");
            assertTrue(file.setLastModified(doc.modified));
            Document now = SpectrogramMetadataCache.stat(app, uri, null);
            assertEquals("Town", cached(now).title);
            SpectrogramMetadataCache.opened(app, now, new SpectrogramMetadata(3, "Lake", 1470000000000L));
            awaitCache(now, "Lake");
        } finally { assertTrue(file.delete()); }
    }

    @Test public void openedRejectsInvalidatedChangedAndDeniedSafDocuments() throws Exception {
        Uri tree = SpectrogramTestDocuments.grant(app);
        ContentResolver resolver = app.getContentResolver();
        Uri parent = DocumentsContract.buildDocumentUriUsingTree(tree, "fixtures");
        long run = System.nanoTime() & Long.MAX_VALUE;
        String refusedName = "Run" + run + "ListingOnly.txt";
        Uri staleUri = null, changedUri = null, refusedUri = null, barrierUri = null;
        List<Document> owned = new ArrayList<>();
        try {
            staleUri = createSafSpectrum(parent, "Run" + run + "OpenedStale.txt", "Stale");
            changedUri = createSafSpectrum(parent, "Run" + run + "OpenedChanged.txt", "Before");
            refusedUri = createSafSpectrum(parent, refusedName, "Refused");
            barrierUri = createSafSpectrum(parent, "Run" + run + "OpenedBarrier.txt", "Barrier");
            Document staleBefore = SpectrogramMetadataCache.stat(app, staleUri, null);
            assertNotNull(staleBefore);
            owned.add(staleBefore);
            SpectrogramMetadataCache.refresh(app, staleUri);
            SpectrogramMetadataCache.refresh(app, changedUri);
            assertEquals("Stale", cached(staleBefore).title);

            // A failed clear bumps the epoch while preserving the table on disk.
            Context noCache = new android.content.ContextWrapper(app) {
                @Override public File getCacheDir() { throw new SecurityException("cache unavailable"); }
            };
            assertFalse(SpectrogramMetadataCache.clear(noCache));
            Document stale = SpectrogramMetadataCache.stat(app, staleUri, null);
            Document changed = SpectrogramMetadataCache.stat(app, changedUri, null);
            Document refused = listedDocument(tree, refusedUri, refusedName);
            Document barrier = SpectrogramMetadataCache.stat(app, barrierUri, null);
            assertNotNull(stale); assertNotNull(changed); assertNotNull(refused); assertNotNull(barrier);
            owned.addAll(Arrays.asList(stale, changed, refused, barrier));
            assertEquals("Before", cached(changed).title);

            SpectrogramMetadataCache.opened(app, staleBefore, new SpectrogramMetadata(3, "Stale ignored", 1470000000000L));
            SpectrogramMetadataCache.opened(app, refused, new SpectrogramMetadata(3, "Refused ignored", 1470000000000L));
            try (OutputStream out = resolver.openOutputStream(changedUri)) {
                assertNotNull(out);
                out.write(SpectrogramTestDocuments.legacyRecording("Changed content", 1470000000000L));
            }
            SpectrogramMetadataCache.opened(app, changed, new SpectrogramMetadata(3, "Changed ignored", 1470000000000L));
            SpectrogramMetadataCache.opened(app, barrier, new SpectrogramMetadata(3, "Barrier", 1470000000000L));
            awaitCache(barrier, "Barrier");

            assertEquals("Stale", cached(stale).title);
            assertEquals("Before", cached(changed).title);
            assertNull(cached(refused));
            Document changedAfter = SpectrogramMetadataCache.stat(app, changedUri, null);
            assertNotNull(changedAfter);
            owned.add(changedAfter);
            assertTrue(changedAfter.known());
            assertNull(cached(changedAfter));
        } finally {
            deleteSaf(staleUri); deleteSaf(changedUri); deleteSaf(refusedUri); deleteSaf(barrierUri);
            SpectrogramMetadataCache.lookup(app, owned, true);
        }
    }

    @Test public void publishedRequestInvalidatedBeforeExecutionSkipsRefresh() throws Exception {
        Uri tree = SpectrogramTestDocuments.grant(app);
        ContentResolver resolver = app.getContentResolver();
        Uri parent = DocumentsContract.buildDocumentUriUsingTree(tree, "fixtures");
        long run = System.nanoTime() & Long.MAX_VALUE;
        Uri delayed = null, hold = null, target = null, barrier = null;
        List<Document> owned = new ArrayList<>();
        try {
            delayed = DocumentsContract.createDocument(resolver, parent,
                    "application/octet-stream", "Run" + run + "Delayed.aswf");
            hold = DocumentsContract.createDocument(resolver, parent,
                    "text/plain", "Run" + run + "Hold.txt");
            assertNotNull(delayed); assertNotNull(hold);
            target = createSafSpectrum(parent, "Run" + run + "PublishedTarget.txt", "Ignored");
            barrier = createSafSpectrum(parent, "Run" + run + "PublishedBarrier.txt", "Barrier");

            SpectrogramMetadataCache.published(app, delayed);
            long limit = SystemClock.uptimeMillis() + 5000, held = 0;
            while (SystemClock.uptimeMillis() < limit) {
                Document signal = SpectrogramMetadataCache.stat(app, hold, null);
                if (signal != null) held = signal.size;
                if (held > 0) break;
                Thread.yield();
            }
            assertTrue("Delayed refresh did not reach provider", held > 0);

            SpectrogramMetadataCache.published(app, target);
            Context noCache = new android.content.ContextWrapper(app) {
                @Override public File getCacheDir() { throw new SecurityException("cache unavailable"); }
            };
            assertFalse(SpectrogramMetadataCache.clear(noCache));
            Document targetDoc = SpectrogramMetadataCache.stat(app, target, null);
            Document barrierDoc = SpectrogramMetadataCache.stat(app, barrier, null);
            assertNotNull(targetDoc); assertNotNull(barrierDoc);
            owned.add(targetDoc); owned.add(barrierDoc);
            SpectrogramMetadataCache.published(app, barrier);
            deleteSaf(hold);
            awaitCache(barrierDoc, "Barrier");
            assertNull(cached(targetDoc));
        } finally {
            deleteSaf(hold); deleteSaf(delayed); deleteSaf(target); deleteSaf(barrier);
            SpectrogramMetadataCache.lookup(app, owned, true);
        }
    }

    private void awaitCache(Document doc, String title) throws Exception {
        long limit = SystemClock.uptimeMillis() + 5000;
        do {
            SpectrogramMetadata result = cached(doc);
            if (result != null && result.title.equals(title)) return;
            Thread.sleep(25);
        } while (SystemClock.uptimeMillis() < limit);
        fail("Missing metadata: " + title);
    }

    @Test public void actualOpenRepairsStaleAswfTitle() throws Exception {
        File file = File.createTempFile("stale", ".aswf", app.getCacheDir());
        try {
            try (InputStream source = InstrumentationRegistry.getInstrumentation().getContext()
                    .getAssets().open("aswf/v8/demo.aswf"); FileOutputStream out = new FileOutputStream(file)) {
                byte[] buffer = new byte[4096];
                int n;
                while ((n = source.read(buffer)) != -1) out.write(buffer, 0, n);
            }
            Document doc = SpectrogramMetadataCache.stat(app, Uri.fromFile(file), null);
            SpectrogramMetadataCache.store(app, Collections.singletonList(
                    new Update(doc, new SpectrogramMetadata(8, "stale", 0))), null);
            assertEquals("stale", cached(doc).title);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                CountDownLatch opened = new CountDownLatch(1);
                screen.onActivity(a -> new SpectrogramLoader(a).open(Collections.singletonList(doc.uri),
                        opened::countDown, () -> {}));
                assertTrue(opened.await(10, TimeUnit.SECONDS));
                awaitCache(doc, "ASWF 8 demo");
            }
        } finally {
            AtomSpectraSpectrogramData.instance.clear();
            assertTrue(file.delete());
        }
    }

    @Test public void cancellationClosesBlockedPipe() throws Exception {
        android.os.ParcelFileDescriptor[] ends = android.os.ParcelFileDescriptor.createPipe();
        CancellationSignal signal = new CancellationSignal();
        CountDownLatch started = new CountDownLatch(1), done = new CountDownLatch(1);
        Thread reader = new Thread(() -> {
            try (InputStream stream = new android.os.ParcelFileDescriptor.AutoCloseInputStream(ends[0])) {
                started.countDown();
                SpectrogramMetadataCache.readStream(stream, signal);
            } catch (IOException | android.os.OperationCanceledException expected) {
                // Closing an Android pipe wakes the blocked read with an error.
            } finally { done.countDown(); }
        });
        reader.start();
        try {
            assertTrue(started.await(2, TimeUnit.SECONDS));
            assertFalse(done.await(150, TimeUnit.MILLISECONDS));
            signal.cancel();
            assertTrue(done.await(3, TimeUnit.SECONDS));
        } finally { ends[1].close(); }
    }

    @Test public void descriptorlessSafReadDisplaysNothingAndCachesNothing() throws Exception {
        Uri tree = SpectrogramTestDocuments.grant(app);
        ContentResolver resolver = app.getContentResolver();
        Uri parent = DocumentsContract.buildDocumentUriUsingTree(tree, "fixtures");
        long run = System.nanoTime() & Long.MAX_VALUE;
        Uri target = null, offline = null;
        List<Document> owned = new ArrayList<>();
        try {
            target = createSafSpectrum(parent, "Run" + run + "NullHandle.txt", "Unavailable");
            Document doc = SpectrogramMetadataCache.stat(app, target, null);
            assertNotNull(doc);
            assertTrue(doc.known());
            owned.add(doc);
            offline = DocumentsContract.createDocument(resolver, parent, "text/plain",
                    "Run" + run + "Offline.txt");
            assertNotNull(offline);

            assertNull(SpectrogramMetadataCache.read(app, doc, new CancellationSignal()));
            assertNull(cached(doc));
        } finally {
            deleteSaf(target);
            deleteSaf(offline);
            SpectrogramMetadataCache.lookup(app, owned, true);
        }
    }

    @Test public void cancellationDuringVerifiedStatRejectsReadResult() throws Exception {
        Uri tree = SpectrogramTestDocuments.grant(app);
        Uri parent = DocumentsContract.buildDocumentUriUsingTree(tree, "fixtures");
        long run = System.nanoTime() & Long.MAX_VALUE;
        Uri uri = null;
        List<Document> owned = new ArrayList<>();
        try {
            uri = createSafSpectrum(parent, "Run" + run + "CancelAfterRead.txt", "Cancelled");
            Document doc = SpectrogramMetadataCache.stat(app, uri, null);
            assertNotNull(doc);
            assertTrue(doc.known());
            owned.add(doc);
            final CancellationSignal signal = new CancellationSignal();
            final ContentResolver resolver = app.getContentResolver();
            final int[] lookups = {0};
            Context cancelOnStat = new android.content.ContextWrapper(app) {
                @Override public ContentResolver getContentResolver() {
                    if (++lookups[0] == 2) signal.cancel();
                    return resolver;
                }
            };
            assertNull(SpectrogramMetadataCache.read(cancelOnStat, doc, signal));
            assertTrue(signal.isCanceled());
            assertEquals(2, lookups[0]);
            assertNull(cached(doc));
        } finally {
            deleteSaf(uri);
            SpectrogramMetadataCache.lookup(app, owned, true);
        }
    }

    @Test @SdkSuppress(minSdkVersion = 29)
    public void nativeSelectionWaitsForRefreshAndRejectsChangedFolderTap() throws Exception {
        File root = new File(app.getCacheDir(), UUID.randomUUID().toString());
        File folder = new File(root, "Archive" + UUID.randomUUID());
        File nativeFile = new File(folder, "Item.aswf");
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String key = Constants.CONFIG.CONF_DIRECTORY_SELECTED, old = prefs.getString(key, null);
        String up = "↑ " + app.getString(R.string.spg_picker_up);
        try {
            assertTrue(nativeFile.mkdirs());
            assertTrue(prefs.edit().putString(key, root.getAbsolutePath()).commit());
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> a.findViewById(R.id.spgOpen).performClick());
                awaitLoaded();
                setQuery(folder.getName());
                awaitRows("▸ " + folder.getName());
                clickFile("▸ " + folder.getName());
                awaitRows(up, "▸ Item.aswf");
                View[] stale = new View[1];
                screen.onActivity(a -> {
                    ListView list = picker().findViewById(R.id.pickerList);
                    stale[0] = list.getAdapter().getView(1, null, list);
                });
                assertTrue(nativeFile.delete());
                try (OutputStream out = new java.io.FileOutputStream(nativeFile)) { copyDemoAswf(out); }
                screen.onActivity(a -> assertTrue(picker().findViewById(R.id.pickerRefresh).performClick()));
                awaitRows(up, "ASWF 8 demo");
                screen.onActivity(a -> {
                    ListView list = picker().findViewById(R.id.pickerList);
                    assertTrue(list.performItemClick(stale[0], 1, 1));
                    assertFalse(picker().findViewById(R.id.pickerOpen).isEnabled());
                    assertEquals(folder.getName(), ((TextView) picker().findViewById(R.id.pickerLocation)).getText().toString());
                });
                clickFile("ASWF 8 demo");
                awaitTitle("ASWF 8 demo", true);
                assertOpen(true);
                File nested = new File(folder, "More");
                try {
                    assertTrue(nested.mkdir());
                    screen.onActivity(a -> assertTrue(picker().findViewById(R.id.pickerRefresh).performClick()));
                    awaitRows(up, "▸ More", "ASWF 8 demo");
                    screen.onActivity(a -> {
                        ListView list = picker().findViewById(R.id.pickerList);
                        assertTrue(list.performItemClick(list.getChildAt(1), 1, 1));
                        assertTrue("Another folder must not block opening the original selection",
                                picker().findViewById(R.id.pickerOpen).isEnabled());
                    });
                    awaitRows(up);
                    clickFile(up);
                    awaitRows(up, "▸ More", "ASWF 8 demo");
                    awaitTitle("ASWF 8 demo", true);
                } finally { assertTrue(nested.delete()); }
                assertTrue(nativeFile.delete());
                assertTrue(nativeFile.mkdir());
                screen.onActivity(a -> {
                    View rootView = picker();
                    // The new directory result cannot be delivered inside this UI callback.
                    assertTrue(rootView.findViewById(R.id.pickerRefresh).performClick());
                    assertFalse(rootView.findViewById(R.id.pickerOpen).isEnabled());
                    assertTrue(rootView.findViewById(R.id.pickerOpen).performClick());
                    assertSame(rootView, picker());
                });
                awaitRows(up, "▸ Item.aswf");
                assertOpen(false);
                screen.onActivity(a -> assertEquals(a.getString(R.string.spg_picker_open, 0),
                        ((TextView) picker().findViewById(R.id.pickerOpen)).getText().toString()));
            }
        } finally {
            assertTrue(prefs.edit().putString(key, old).commit());
            for (File f : Arrays.asList(nativeFile, folder, root))
                if (f.exists()) assertTrue(f.delete());
        }
    }

    @Test @SdkSuppress(minSdkVersion = 29)
    public void pickerPreservesColonsInLocalFolderNamesAndIgnoresDanglingLinks() throws Exception {
        File root = new File(app.getCacheDir(), "Run-" + UUID.randomUUID() + ":");
        File folder = new File(root, "Station:42");
        File broken = new File(folder, "Missing.aswf");
        File good = new File(folder, "visible-2026-01-03_12-00-00.txt");
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String key = Constants.CONFIG.CONF_DIRECTORY_SELECTED, old = prefs.getString(key, null);
        String up = "↑ " + app.getString(R.string.spg_picker_up);
        boolean linked = false;
        try {
            assertTrue(folder.mkdirs());
            write(good, "Verified");
            android.system.Os.symlink("does-not-exist", broken.getPath());
            linked = true;
            assertTrue(prefs.edit().putString(key, root.getAbsolutePath()).commit());
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> a.findViewById(R.id.spgOpen).performClick());
                awaitLoaded();
                setQuery(folder.getName());
                awaitRows("▸ " + folder.getName());
                clickFile("▸ " + folder.getName());
                awaitRows(up, "Verified");
                screen.onActivity(a -> assertEquals(folder.getName(),
                        ((TextView) picker().findViewById(R.id.pickerLocation)).getText().toString()));
                clickFile(up);
                awaitLoaded();
                screen.onActivity(a -> assertEquals(root.getName(),
                        ((TextView) picker().findViewById(R.id.pickerLocation)).getText().toString()));
            }
        } finally {
            assertTrue(prefs.edit().putString(key, old).commit());
            if (linked) android.system.Os.remove(broken.getPath());
            for (File file : Arrays.asList(good, folder, root))
                if (file.exists()) assertTrue(file.delete());
        }
    }

    @Test @SdkSuppress(minSdkVersion = 29)
    public void repeatedParentRowCannotSkipFoldersOrRemoveRoot() throws Exception {
        File root = new File(app.getCacheDir(), UUID.randomUUID().toString());
        File folder = new File(root, "Archive" + UUID.randomUUID());
        File child = new File(folder, "Nested");
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String key = Constants.CONFIG.CONF_DIRECTORY_SELECTED, old = prefs.getString(key, null);
        String up = "↑ " + app.getString(R.string.spg_picker_up);
        try {
            assertTrue(child.mkdirs());
            assertTrue(prefs.edit().putString(key, root.getAbsolutePath()).commit());
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> a.findViewById(R.id.spgOpen).performClick());
                awaitLoaded();
                setQuery(folder.getName());
                awaitRows("▸ " + folder.getName());
                clickFile("▸ " + folder.getName());
                awaitRows(up, "▸ Nested");
                clickFile("▸ Nested");
                awaitRows(up);
                for (String parent : Arrays.asList(folder.getName(), root.getName())) {
                    screen.onActivity(a -> {
                        ListView list = picker().findViewById(R.id.pickerList);
                        View row = list.getAdapter().getView(0, null, list);
                        assertEquals(up, ((TextView) row.findViewById(R.id.pickerTitle)).getText().toString());
                        assertTrue(list.performItemClick(row, 0, 0));
                        // Deliver the previous click again before Android rebinds the recycled views.
                        assertTrue(list.performItemClick(row, 0, 0));
                    });
                    awaitLoaded();
                    screen.onActivity(a -> assertEquals(parent,
                            ((TextView) picker().findViewById(R.id.pickerLocation)).getText().toString()));
                    if (parent.equals(folder.getName())) awaitRows(up, "▸ Nested");
                }
                setQuery(folder.getName());
                awaitRows("▸ " + folder.getName());
                clickFile("▸ " + folder.getName());
                awaitRows(up, "▸ Nested");
            }
        } finally {
            assertTrue(prefs.edit().putString(key, old).commit());
            for (File f : Arrays.asList(child, folder, root))
                if (f.exists()) assertTrue(f.delete());
        }
    }
    @SdkSuppress(minSdkVersion = 29)
    private View picker() {
        for (View root : WindowInspector.getGlobalWindowViews())
            if (root.findViewById(R.id.pickerList) != null && root.isShown()) return root;
        return null;
    }

    @SdkSuppress(minSdkVersion = 29)
    private void awaitTitle(String title, boolean selected) throws Exception {
        AtomicBoolean found = new AtomicBoolean();
        long limit = SystemClock.uptimeMillis() + 10000;
        while (!found.get() && SystemClock.uptimeMillis() < limit) {
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                View root = picker();
                if (root == null || root.findViewById(R.id.pickerLoading).isShown()) return;
                ListView list = root.findViewById(R.id.pickerList);
                for (int i = 0; i < list.getChildCount(); i++) {
                    View row = list.getChildAt(i);
                    if (title.contentEquals(((TextView) row.findViewById(R.id.pickerTitle)).getText())
                            && selected == ((CheckBox) row.findViewById(R.id.pickerChecked)).isChecked()) found.set(true);
                }
            });
            if (!found.get()) Thread.sleep(25);
        }
        assertTrue(title, found.get());
    }

    @Test @SdkSuppress(minSdkVersion = 29)
    public void searchRefreshAndRecreationPreserveSelection() throws Exception {
        File folder = new File(app.getCacheDir(), UUID.randomUUID().toString());
        assertTrue(folder.mkdir());
        File file = new File(folder, "file-2026-01-03_12-00-00.txt");
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String key = Constants.CONFIG.CONF_DIRECTORY_SELECTED;
        String old = prefs.getString(key, null);
        try {
            write(file, "River A");
            long modified = file.lastModified();
            prefs.edit().putString(key, folder.getAbsolutePath()).commit();
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> a.findViewById(R.id.spgOpen).performClick());
                awaitTitle("River A", false);
                screen.onActivity(a -> ((EditText) picker().findViewById(R.id.pickerSearch)).setText("river"));
                awaitTitle("River A", false);
                screen.onActivity(a -> {
                    ListView list = picker().findViewById(R.id.pickerList);
                    assertEquals(1, list.getCount());
                    list.performItemClick(list.getChildAt(0), 0, 0);
                });
                awaitTitle("River A", true);
                screen.recreate();
                awaitTitle("River A", true);
                write(file, "River B");
                assertTrue(file.setLastModified(modified));
                screen.onActivity(a -> picker().findViewById(R.id.pickerRefresh).performClick());
                awaitTitle("River B", true);
                screen.onActivity(a -> assertEquals("river", ((EditText) picker()
                        .findViewById(R.id.pickerSearch)).getText().toString()));
            }
        } finally {
            prefs.edit().putString(key, old).commit();
            assertTrue(file.delete());
            assertTrue(folder.delete());
        }
    }

    @SdkSuppress(minSdkVersion = 29)
    private void awaitLoaded() throws Exception {
        long limit = SystemClock.uptimeMillis() + 10000;
        while (SystemClock.uptimeMillis() < limit) {
            AtomicBoolean loaded = new AtomicBoolean();
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                View root = picker();
                loaded.set(root != null && !root.findViewById(R.id.pickerLoading).isShown());
            });
            if (loaded.get()) return;
            Thread.sleep(25);
        }
        fail("Picker did not finish loading");
    }

    @SdkSuppress(minSdkVersion = 29)
    private void awaitRows(String... expected) throws Exception {
        List<String> wanted = Arrays.asList(expected);
        List<String> seen = new ArrayList<>();
        AtomicBoolean ready = new AtomicBoolean();
        long limit = SystemClock.uptimeMillis() + 10000;
        while (SystemClock.uptimeMillis() < limit) {
            seen.clear();
            ready.set(false);
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                View root = picker();
                if (root == null || root.findViewById(R.id.pickerLoading).isShown()) return;
                ListView list = root.findViewById(R.id.pickerList);
                for (int i = 0; i < list.getChildCount(); i++) {
                    View row = list.getChildAt(i);
                    seen.add(((TextView) row.findViewById(R.id.pickerTitle)).getText().toString());
                }
                ready.set(true);
            });
            if (ready.get() && wanted.equals(seen)) return;
            Thread.sleep(25);
        }
        assertTrue("Picker did not become ready", ready.get());
        assertEquals(wanted, seen);
    }

    @SdkSuppress(minSdkVersion = 29)
    private void assertOpen(boolean enabled) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            View root = picker();
            assertNotNull(root);
            View open = root.findViewById(R.id.pickerOpen);
            assertTrue(open.isShown());
            assertEquals(enabled, open.isEnabled());
        });
    }

    @SdkSuppress(minSdkVersion = 29)
    private void setQuery(String query) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            View root = picker();
            assertNotNull(root);
            ((EditText) root.findViewById(R.id.pickerSearch)).setText(query);
        });
    }

    @SdkSuppress(minSdkVersion = 29)
    private void clickFile(String title) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            View root = picker();
            assertNotNull(root);
            ListView list = root.findViewById(R.id.pickerList);
            for (int i = 0; i < list.getChildCount(); i++) {
                View row = list.getChildAt(i);
                if (title.contentEquals(((TextView) row.findViewById(R.id.pickerTitle)).getText())) {
                    assertTrue(list.performItemClick(row, i, list.getItemIdAtPosition(i)));
                    return;
                }
            }
            fail("Missing picker row: " + title);
        });
    }

    private static ListView choiceList(View view) {
        if (view == null || !view.isShown()) return null;
        if (view instanceof ListView) {
            ListView list = (ListView) view;
            if (list.getAdapter() != null && list.getAdapter().getCount() == 4) return list;
        }
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                ListView found = choiceList(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    @SdkSuppress(minSdkVersion = 29)
    private void chooseSort(int which) throws Exception {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            View root = picker();
            assertNotNull(root);
            assertTrue(root.findViewById(R.id.pickerSort).performClick());
        });
        final ListView[] choices = new ListView[1];
        long limit = SystemClock.uptimeMillis() + 5000;
        while (SystemClock.uptimeMillis() < limit) {
            choices[0] = null;
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                for (View root : WindowInspector.getGlobalWindowViews()) {
                    if (!root.isShown() || root.findViewById(R.id.pickerList) != null) continue;
                    choices[0] = choiceList(root);
                    if (choices[0] != null) return;
                }
            });
            if (choices[0] != null) break;
            Thread.sleep(25);
        }
        assertNotNull("Sort choices not shown", choices[0]);
        final ListView list = choices[0];
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                assertTrue(list.performItemClick(list.getChildAt(which), which,
                        list.getAdapter().getItemId(which))));
    }

    @Test @SdkSuppress(minSdkVersion = 29)
    public void unreadableCheckedTextDoesNotBlockTheRemainingSelection() throws Exception {
        Uri tree = SpectrogramTestDocuments.grant(app);
        Uri parent = DocumentsContract.buildDocumentUriUsingTree(tree, "fixtures");
        String prefix = "Run" + System.nanoTime();
        String key = Constants.CONFIG.CONF_DIRECTORY_SELECTED;
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String old = prefs.getString(key, null);
        ContentResolver resolver = app.getContentResolver();
        List<Uri> owned = new ArrayList<>();
        try {
            owned.add(createSafSpectrumAt(parent, prefix + "NullHandle.txt", "Lake", 1470000002000L));
            owned.add(createSafSpectrumAt(parent, prefix + "NoReadback.txt", "River", 1470000001000L));
            Uri other = DocumentsContract.createDocument(resolver, parent, "application/octet-stream", prefix + "Good.aswf");
            owned.add(other);
            try (OutputStream out = resolver.openOutputStream(other)) { copyDemoAswf(out); }
            prefs.edit().putString(key, tree.toString()).commit();
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> a.findViewById(R.id.spgOpen).performClick());
                awaitLoaded();
                setQuery(prefix + "Good");
                screen.onActivity(a -> {
                    ListView list = picker().findViewById(R.id.pickerList);
                    assertEquals(1, list.getCount());
                    assertTrue(list.performItemClick(list.getChildAt(0), 0, list.getItemIdAtPosition(0)));
                });
                setQuery(prefix + "NoReadback");
                awaitTitle("River", false);
                setQuery(prefix + "NullHandle");
                awaitTitle("Lake", false);
                clickFile("Lake");
                awaitTitle("Lake", true);
                owned.add(DocumentsContract.createDocument(resolver, parent, "text/plain", prefix + "Offline.txt"));
                screen.onActivity(a -> picker().findViewById(R.id.pickerRefresh).performClick());
                awaitRows();
                setQuery(prefix + "NoReadback");
                awaitRows();
                assertOpen(true);
                screen.onActivity(a -> assertEquals(a.getString(R.string.spg_picker_open, 1),
                        ((TextView) picker().findViewById(R.id.pickerOpen)).getText().toString()));
            }
        } finally {
            prefs.edit().putString(key, old).commit();
            for (Uri uri : owned) if (uri != null) DocumentsContract.deleteDocument(resolver, uri);
        }
    }

    @Test @SdkSuppress(minSdkVersion = 29)
    public void pickerRetainsTextSelectionAfterDestinationPreferenceBecomesUnreadable() throws Exception {
        File folder = new File(app.getCacheDir(), UUID.randomUUID().toString());
        File first = new File(folder, "Bravo-2026-01-02_12-00-00.txt");
        File second = new File(folder, "Charlie-2026-01-01_12-00-00.txt");
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String key = Constants.CONFIG.CONF_DIRECTORY_SELECTED, old = prefs.getString(key, null);
        try {
            assertTrue(folder.mkdir());
            write(first, "Bravo");
            write(second, "Charlie");
            assertTrue(prefs.edit().putString(key, folder.getAbsolutePath()).commit());
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> a.findViewById(R.id.spgOpen).performClick());
                awaitLoaded();
                setQuery(".txt");
                awaitRows("Bravo", "Charlie");
                // Destination is read again on the preview thread, independently of the source list.
                assertTrue(prefs.edit().putInt(key, 123).commit());
                try {
                    int count = 0;
                    for (String title : Arrays.asList("Bravo", "Charlie")) {
                        clickFile(title);
                        awaitTitle(title, true);
                        awaitPreview();
                        assertOpen(true);
                        int selected = ++count;
                        screen.onActivity(a -> {
                            assertEquals(a.getString(R.string.spg_ui_preview_error),
                                    ((TextView) picker().findViewById(R.id.pickerName)).getText().toString());
                            assertEquals(a.getString(R.string.spg_picker_open, selected),
                                    ((TextView) picker().findViewById(R.id.pickerOpen)).getText().toString());
                        });
                    }
                } finally {
                    assertTrue(prefs.edit().putString(key, folder.getAbsolutePath()).commit());
                }
                screen.onActivity(a -> assertTrue(picker().findViewById(R.id.pickerRefresh).performClick()));
                awaitLoaded();
                awaitTitle("Bravo", true);
                awaitTitle("Charlie", true);
                awaitPreview();
                screen.onActivity(a -> assertEquals(a.getString(R.string.spg_ui_details),
                        ((TextView) picker().findViewById(R.id.pickerName)).getText().toString()));
            }
        } finally {
            assertTrue(prefs.edit().putString(key, old).commit());
            for (File file : Arrays.asList(first, second, folder)) if (file.exists()) assertTrue(file.delete());
        }
    }

    private Uri createSafSpectrumAt(Uri parent, String name, String title, long time) throws Exception {
        ContentResolver resolver = app.getContentResolver();
        Uri uri = DocumentsContract.createDocument(resolver, parent, "text/plain", name);
        assertNotNull(uri);
        try (OutputStream out = resolver.openOutputStream(uri)) {
            assertNotNull(out);
            out.write(SpectrogramTestDocuments.legacyRecording(title, time));
        }
        return uri;
    }

    @Test @SdkSuppress(minSdkVersion = 29)
    public void pickerSortFilterAndSelectionAfterFolderChoiceReturn() throws Exception {
        File seedFolder = new File(app.getCacheDir(), UUID.randomUUID().toString());
        String seedName = "Seed" + UUID.randomUUID();
        File seed = new File(seedFolder, seedName + ".txt");
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String key = Constants.CONFIG.CONF_DIRECTORY_SELECTED;
        String old = prefs.getString(key, null);
        final Uri tree = SpectrogramTestDocuments.grant(app);
        Uri alpha = null, bravo = null, charlie = null;
        List<Document> owned = new ArrayList<>();
        try {
            assertTrue(seedFolder.mkdir());
            write(seed, "Seed");
            prefs.edit().putString(key, seedFolder.getAbsolutePath()).commit();
            Uri parent = DocumentsContract.buildDocumentUriUsingTree(tree, "fixtures");
            long run = System.nanoTime() & Long.MAX_VALUE;
            String prefix = "Run" + run + "Sort";
            alpha = createSafSpectrumAt(parent, prefix + "Alpha.txt", "Alpha", 1470000002000L);
            bravo = createSafSpectrumAt(parent, prefix + "Bravo.txt", "Bravo", 1470000000000L);
            charlie = createSafSpectrumAt(parent, prefix + "Charlie.txt", "Charlie", 1470000001000L);
            for (Uri uri : Arrays.asList(alpha, bravo, charlie)) {
                Document doc = SpectrogramMetadataCache.stat(app, uri, null);
                assertNotNull(doc);
                owned.add(doc);
            }
            try (ActivityScenario<AtomSpectraSpectrogram> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> a.findViewById(R.id.spgOpen).performClick());
                awaitLoaded();
                setQuery(seedName);
                awaitTitle("Seed", false);
                assertOpen(false);
                setQuery("Seed");
                awaitRows("Seed");
                chooseSort(3);
                awaitRows("Seed");
                Intent picked = new Intent().setData(tree)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                                | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
                android.app.Instrumentation test = InstrumentationRegistry.getInstrumentation();
                android.app.Instrumentation.ActivityMonitor monitor = test.addMonitor(
                        new android.content.IntentFilter(Intent.ACTION_OPEN_DOCUMENT_TREE),
                        new android.app.Instrumentation.ActivityResult(android.app.Activity.RESULT_OK, picked), true);
                try {
                    screen.onActivity(a -> assertTrue(picker().findViewById(R.id.pickerFolder).performClick()));
                    test.waitForIdleSync();
                    assertEquals(1, monitor.getHits());
                } finally {
                    test.removeMonitor(monitor);
                }
                awaitLoaded();
                InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                        assertEquals("", ((EditText) picker().findViewById(R.id.pickerSearch)).getText().toString()));
                setQuery(prefix);
                String[][] orders = {
                        {"Alpha", "Charlie", "Bravo"},
                        {"Bravo", "Charlie", "Alpha"},
                        {"Alpha", "Bravo", "Charlie"},
                        {"Charlie", "Bravo", "Alpha"}
                };
                for (int option = 0; option < orders.length; option++) {
                    chooseSort(option);
                    awaitRows(orders[option]);
                    assertOpen(false);
                }
                clickFile("Bravo");
                awaitTitle("Bravo", true);
                assertOpen(true);
                chooseSort(2);
                awaitRows("Alpha", "Bravo", "Charlie");
                awaitTitle("Bravo", true);
                assertOpen(true);
                setQuery(prefix + "Alpha");
                awaitRows("Alpha");
                assertOpen(true);
                setQuery(prefix);
                awaitRows("Alpha", "Bravo", "Charlie");
                awaitTitle("Bravo", true);
                assertOpen(true);
                clickFile("Bravo");
                awaitTitle("Bravo", false);
                assertOpen(false);
            }
        } finally {
            prefs.edit().putString(key, old).commit();
            deleteSaf(alpha);
            deleteSaf(bravo);
            deleteSaf(charlie);
            SpectrogramMetadataCache.lookup(app, owned, true);
            if (seed.exists()) assertTrue(seed.delete());
            if (seedFolder.exists()) assertTrue(seedFolder.delete());
        }
    }

    @Test @SdkSuppress(minSdkVersion = 29)
    public void pickerSelectionSurvivesFilterRefreshWhileOpen() throws Exception {
        File folder = new File(app.getCacheDir(), UUID.randomUUID().toString());
        String prefix = "Refresh" + UUID.randomUUID();
        File alpha = new File(folder, prefix + "first.txt");
        File bravo = new File(folder, prefix + "Bravo.txt");
        File charlie = new File(folder, prefix + "Charlie.txt");
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String key = Constants.CONFIG.CONF_DIRECTORY_SELECTED;
        String old = prefs.getString(key, null);
        try {
            assertTrue(folder.mkdir());
            write(alpha, "Alpha");
            write(bravo, "Bravo");
            write(charlie, "Charlie");
            long modified = 1700000000000L;
            assertTrue(alpha.setLastModified(modified));
            assertTrue(bravo.setLastModified(modified));
            assertTrue(charlie.setLastModified(modified));
            prefs.edit().putString(key, folder.getAbsolutePath()).commit();
            try (ActivityScenario<AtomSpectraSpectrogram> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> a.findViewById(R.id.spgOpen).performClick());
                awaitLoaded();
                setQuery(prefix);
                awaitRows("Alpha", "Bravo", "Charlie");
                assertOpen(false);
                clickFile("Alpha");
                awaitTitle("Alpha", true);
                assertOpen(true);
                setQuery("Bravo");
                awaitRows("Bravo");
                assertOpen(true);
                screen.onActivity(a -> picker().findViewById(R.id.pickerRefresh).performClick());
                awaitLoaded();
                awaitRows("Bravo");
                assertOpen(true);
                setQuery(prefix);
                awaitRows("Alpha", "Bravo", "Charlie");
                awaitTitle("Alpha", true);
                assertOpen(true);
                write(alpha, "Omega");
                assertTrue(alpha.setLastModified(modified));
                setQuery("Alpha");
                awaitRows("Alpha");
                screen.onActivity(a -> picker().findViewById(R.id.pickerRefresh).performClick());
                awaitRows();
                assertOpen(true);
                setQuery(prefix);
                awaitRows("Bravo", "Charlie", "Omega");
                awaitTitle("Omega", true);
                assertOpen(true);
                clickFile("Omega");
                awaitTitle("Omega", false);
                assertOpen(false);
            }
        } finally {
            prefs.edit().putString(key, old).commit();
            if (alpha.exists()) assertTrue(alpha.delete());
            if (bravo.exists()) assertTrue(bravo.delete());
            if (charlie.exists()) assertTrue(charlie.delete());
            if (folder.exists()) assertTrue(folder.delete());
        }
    }

    private Uri createSafSpectrum(Uri parent, String name, String title) throws Exception {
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
            // Cleanup also runs when the test has already deleted or replaced the document.
        }
    }

    @Test public void safTemporaryAbsenceAndLostGrantKeepCachedNeighbors() throws Exception {
        Uri tree = SpectrogramTestDocuments.grant(app);
        ContentResolver resolver = app.getContentResolver();
        Uri parent = DocumentsContract.buildDocumentUriUsingTree(tree, "fixtures");
        long run = System.nanoTime() & Long.MAX_VALUE;
        String absentName = "Run" + run + "Absent.txt";
        String neighborName = "Run" + run + "Neighbor.txt";
        String privateName = "Run" + run + "Private.txt";
        Uri absent = null, neighbor = null, restricted = null;
        List<Document> owned = new ArrayList<>();
        try {
            absent = createSafSpectrum(parent, absentName, "Temporary");
            neighbor = createSafSpectrum(parent, neighborName, "Neighbor");
            restricted = createSafSpectrum(parent, privateName, "Private");
            Document absentDoc = SpectrogramMetadataCache.stat(app, absent, null);
            Document neighborDoc = SpectrogramMetadataCache.stat(app, neighbor, null);
            Document restrictedDoc = SpectrogramMetadataCache.stat(app, restricted, null);
            assertNotNull(absentDoc);
            assertNotNull(neighborDoc);
            assertNotNull(restrictedDoc);
            owned.addAll(Arrays.asList(absentDoc, neighborDoc, restrictedDoc));
            SpectrogramMetadataCache.refresh(app, absent);
            SpectrogramMetadataCache.refresh(app, neighbor);
            SpectrogramMetadataCache.refresh(app, restricted);
            assertEquals("Temporary", cached(absentDoc).title);
            assertEquals("Neighbor", cached(neighborDoc).title);
            assertEquals("Private", cached(restrictedDoc).title);

            // The listed document vanishes and returns with different bytes under the same URI.
            assertTrue(DocumentsContract.deleteDocument(resolver, absent));
            assertNull(SpectrogramMetadataCache.stat(app, absent, null));
            assertNull(SpectrogramMetadataCache.read(app, absentDoc, null));
            SpectrogramMetadataCache.refresh(app, absent);
            assertEquals("Temporary", cached(absentDoc).title);
            assertEquals("Neighbor", cached(neighborDoc).title);
            assertEquals("Private", cached(restrictedDoc).title);

            absent = createSafSpectrum(parent, absentName, "Temporary returned");
            Document returnedDoc = SpectrogramMetadataCache.stat(app, absent, null);
            assertNotNull(returnedDoc);
            owned.add(returnedDoc);
            assertNotEquals(absentDoc.size, returnedDoc.size);
            assertNull(cached(returnedDoc));
            Update reread = SpectrogramMetadataCache.read(app, returnedDoc, null);
            assertNotNull(reread);
            assertEquals("Temporary returned", reread.header.title);
            SpectrogramMetadataCache.store(app, Collections.singletonList(reread), null);
            assertEquals("Temporary returned", cached(returnedDoc).title);
            assertNull(cached(absentDoc));
            assertEquals("Neighbor", cached(neighborDoc).title);

            // Revoking the tree grant makes the provider unreadable without touching other entries.
            app.revokeUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            assertNull(SpectrogramMetadataCache.stat(app, restricted, null));
            assertNull(SpectrogramMetadataCache.read(app, restrictedDoc, null));
            SpectrogramMetadataCache.refresh(app, restricted);
            assertNull(SpectrogramMetadataCache.stat(app, restricted, null));
            assertEquals("Private", cached(restrictedDoc).title);
            assertEquals("Temporary returned", cached(returnedDoc).title);
            assertEquals("Neighbor", cached(neighborDoc).title);

            SpectrogramTestDocuments.grant(app);
            Document restoredDoc = SpectrogramMetadataCache.stat(app, restricted, null);
            assertNotNull(restoredDoc);
            assertEquals("Private", cached(restoredDoc).title);
            SpectrogramMetadataCache.refresh(app, restricted);
            assertEquals("Private", cached(restoredDoc).title);
            assertEquals("Neighbor", cached(neighborDoc).title);
        } finally {
            SpectrogramTestDocuments.grant(app);
            deleteSaf(absent);
            deleteSaf(neighbor);
            deleteSaf(restricted);
            SpectrogramMetadataCache.lookup(app, owned, true);
        }
    }

    @Test public void refusedBatchEntriesDoNotReplaceNeighborMetadata() throws Exception {
        File acceptedFile = File.createTempFile("accepted", ".txt", app.getCacheDir());
        File staleFile = File.createTempFile("stale", ".txt", app.getCacheDir());
        File unknownFile = File.createTempFile("unknown", ".txt", app.getCacheDir());
        File neighborFile = File.createTempFile("neighbor", ".txt", app.getCacheDir());
        List<File> files = Arrays.asList(acceptedFile, staleFile, unknownFile, neighborFile);
        List<Document> owned = new ArrayList<>();
        try {
            write(acceptedFile, "Alpha");
            write(staleFile, "Bravo");
            write(unknownFile, "Charlie");
            write(neighborFile, "Delta");
            Document accepted = SpectrogramMetadataCache.stat(app, Uri.fromFile(acceptedFile), null);
            Document stale = SpectrogramMetadataCache.stat(app, Uri.fromFile(staleFile), null);
            Document unknown = SpectrogramMetadataCache.stat(app, Uri.fromFile(unknownFile), null);
            Document neighbor = SpectrogramMetadataCache.stat(app, Uri.fromFile(neighborFile), null);
            assertNotNull(accepted);
            assertNotNull(stale);
            assertNotNull(unknown);
            assertNotNull(neighbor);
            owned.addAll(Arrays.asList(accepted, stale, unknown, neighbor));
            SpectrogramMetadataCache.refresh(app, accepted.uri);
            SpectrogramMetadataCache.refresh(app, stale.uri);
            SpectrogramMetadataCache.refresh(app, neighbor.uri);
            assertEquals("Alpha", cached(accepted).title);
            assertEquals("Bravo", cached(stale).title);
            assertNull(cached(unknown));
            assertEquals("Delta", cached(neighbor).title);

            // A failed clear leaves the table on disk but invalidates Documents from the old epoch.
            Context noCache = new android.content.ContextWrapper(app) {
                @Override public File getCacheDir() {
                    throw new SecurityException("cache directory unavailable during clear");
                }
            };
            assertFalse(SpectrogramMetadataCache.clear(noCache));
            assertNull(cached(accepted));
            assertNull(cached(stale));
            assertNull(cached(neighbor));
            Document currentAccepted = SpectrogramMetadataCache.stat(app, accepted.uri, null);
            Document currentStale = SpectrogramMetadataCache.stat(app, stale.uri, null);
            Document currentUnknown = SpectrogramMetadataCache.stat(app, unknown.uri, null);
            Document currentNeighbor = SpectrogramMetadataCache.stat(app, neighbor.uri, null);
            assertNotNull(currentAccepted);
            assertNotNull(currentStale);
            assertNotNull(currentUnknown);
            assertNotNull(currentNeighbor);
            owned.addAll(Arrays.asList(currentAccepted, currentStale, currentUnknown, currentNeighbor));
            assertEquals("Alpha", cached(currentAccepted).title);
            assertNull(cached(currentUnknown));
            Update currentRead = SpectrogramMetadataCache.read(app, currentAccepted, null);
            assertNotNull(currentRead);
            assertEquals("Alpha", currentRead.header.title);
            assertNull(SpectrogramMetadataCache.read(app, accepted, null));

            Document refusedUnknown = new Document(unknown.uri, -1, currentUnknown.modified);
            SpectrogramMetadataCache.store(app, Arrays.asList(
                    new Update(currentAccepted, new SpectrogramMetadata(3, "Alpha accepted", 1470000000000L)),
                    new Update(stale, new SpectrogramMetadata(3, "Bravo refused", 1470000000000L)),
                    new Update(refusedUnknown, new SpectrogramMetadata(3, "Charlie refused", 1470000000000L)),
                    new Update(currentNeighbor, new SpectrogramMetadata(3, "Delta current", 1470000000000L))
            ), null);
            assertEquals("Alpha accepted", cached(currentAccepted).title);
            assertEquals(1470000000000L, cached(currentAccepted).time);
            assertEquals("Delta current", cached(currentNeighbor).title);
            assertEquals("Bravo", cached(currentStale).title);
            assertNull(cached(stale));
            assertNull(cached(currentUnknown));

            CancellationSignal cancelled = new CancellationSignal();
            cancelled.cancel();
            SpectrogramMetadataCache.store(app, Collections.singletonList(
                    new Update(currentStale, new SpectrogramMetadata(3, "Bravo cancelled", 1470000000000L))),
                    cancelled);
            SpectrogramMetadataCache.store(app, Collections.emptyList(), null);
            assertEquals("Alpha accepted", cached(currentAccepted).title);
            assertEquals("Delta current", cached(currentNeighbor).title);
            assertEquals("Bravo", cached(currentStale).title);
        } finally {
            for (File file : files) if (file.exists()) assertTrue(file.delete());
            SpectrogramMetadataCache.lookup(app, owned, true);
        }
    }

    @Test public void staleCleanupAndFailedRefreshPreserveNeighbor() throws Exception {
        File staleFile = File.createTempFile("stale-entry", ".txt", app.getCacheDir());
        File neighborFile = File.createTempFile("neighbor-entry", ".txt", app.getCacheDir());
        Uri staleUri = Uri.fromFile(staleFile);
        List<Document> owned = new ArrayList<>();
        try {
            write(staleFile, "Old title");
            write(neighborFile, "Neighbor");
            Document stale = SpectrogramMetadataCache.stat(app, staleUri, null);
            Document neighbor = SpectrogramMetadataCache.stat(app, Uri.fromFile(neighborFile), null);
            assertNotNull(stale);
            assertNotNull(neighbor);
            owned.addAll(Arrays.asList(stale, neighbor));
            SpectrogramMetadataCache.refresh(app, staleUri);
            SpectrogramMetadataCache.refresh(app, neighbor.uri);
            assertEquals("Old title", cached(stale).title);
            assertEquals("Neighbor", cached(neighbor).title);

            // Same byte count, changed timestamp: read must retry once and return only the new header.
            write(staleFile, "New title");
            assertTrue(staleFile.setLastModified(stale.modified + 2000L));
            Document changed = SpectrogramMetadataCache.stat(app, staleUri, null);
            assertNotNull(changed);
            owned.add(changed);
            assertEquals(stale.size, changed.size);
            assertNotEquals(stale.modified, changed.modified);
            assertEquals("Old title", cached(stale).title);
            assertNull(cached(changed));
            Update reread = SpectrogramMetadataCache.read(app, stale, null);
            assertNotNull(reread);
            assertEquals("New title", reread.header.title);
            assertEquals(changed.size, reread.file.size);
            assertEquals(changed.modified, reread.file.modified);
            assertEquals("Neighbor", cached(neighbor).title);

            // Forced cleanup removes only the stale key; its neighbor remains available.
            SpectrogramMetadataCache.lookup(app, Collections.singletonList(stale), true);
            assertNull(cached(stale));
            assertNull(cached(changed));
            assertEquals("Neighbor", cached(neighbor).title);

            // An unreadable replacement and a missing file must not poison or evict the neighbor.
            try (FileOutputStream out = new FileOutputStream(staleFile)) {
                out.write("ASWF9not-a-header".getBytes(StandardCharsets.UTF_8));
            }
            Document corrupt = SpectrogramMetadataCache.stat(app, staleUri, null);
            assertNotNull(corrupt);
            owned.add(corrupt);
            assertTrue(corrupt.known());
            assertNull(SpectrogramMetadataCache.read(app, corrupt, null));
            SpectrogramMetadataCache.refresh(app, staleUri);
            assertNull(cached(corrupt));
            assertEquals("Neighbor", cached(neighbor).title);

            assertTrue(staleFile.delete());
            assertNull(SpectrogramMetadataCache.stat(app, staleUri, null));
            SpectrogramMetadataCache.refresh(app, staleUri);
            assertEquals("Neighbor", cached(neighbor).title);
        } finally {
            if (staleFile.exists()) assertTrue(staleFile.delete());
            if (neighborFile.exists()) assertTrue(neighborFile.delete());
            SpectrogramMetadataCache.lookup(app, owned, true);
        }
    }

    private void seedLocalRecording(File file, String id) throws Exception {
        assertTrue(file.getParentFile().isDirectory() || file.getParentFile().mkdirs());
        try (InputStream source = InstrumentationRegistry.getInstrumentation().getContext()
                .getAssets().open("aswf/v8/demo.aswf"); OutputStream out = new FileOutputStream(file)) {
            byte[] buffer = new byte[4096];
            int n;
            while ((n = source.read(buffer)) != -1) out.write(buffer, 0, n);
        }
        SpectrogramCatalog.register(app, file, id);
    }

    private void removeLocalRecording(File file, String id) throws Exception {
        Document doc = SpectrogramMetadataCache.stat(app, Uri.fromFile(file), null);
        if (doc != null) SpectrogramMetadataCache.lookup(app, Collections.singletonList(doc), true);
        assertTrue(app.getSharedPreferences("aswf-series", Context.MODE_PRIVATE).edit().remove(id).commit());
        if (file.exists()) assertTrue(file.delete());
    }

    @SdkSuppress(minSdkVersion = 29)
    private void selectFolderWithResult(ActivityScenario<AtomSpectraSpectrogram> screen,
                                        int resultCode, Intent data) throws Exception {
        android.app.Instrumentation test = InstrumentationRegistry.getInstrumentation();
        android.app.Instrumentation.ActivityMonitor monitor = test.addMonitor(
                new android.content.IntentFilter(Intent.ACTION_OPEN_DOCUMENT_TREE),
                new android.app.Instrumentation.ActivityResult(resultCode, data), true);
        try {
            screen.onActivity(a -> assertTrue(picker().findViewById(R.id.pickerFolder).performClick()));
            test.waitForIdleSync();
            assertEquals(1, monitor.getHits());
        } finally {
            test.removeMonitor(monitor);
        }
    }

    @Test @SdkSuppress(minSdkVersion = 29)
    public void pickerRecoversFromVanishedSubfolderAndReopensWithCleanSelection() throws Exception {
        String token = UUID.randomUUID().toString();
        String group = "Group" + token;
        String localPrefix = "Local" + token;
        long modified = 1700000000000L;
        File working = new File(app.getCacheDir(), "working-" + token);
        File vanished = new File(working, group + "Folder");
        File alpha = new File(working, group + "Alpha.txt");
        File bravo = new File(working, group + "Bravo.txt");
        File local = new File(new File(app.getFilesDir(), "spectrograms"), localPrefix + ".aswf");
        String localId = "test-" + token;
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String key = Constants.CONFIG.CONF_DIRECTORY_SELECTED;
        String old = prefs.getString(key, null);
        try {
            assertTrue(working.mkdir());
            write(alpha, "Alpha");
            write(bravo, "Bravo");
            assertTrue(alpha.setLastModified(modified));
            assertTrue(bravo.setLastModified(modified));
            assertTrue(vanished.mkdir());
            seedLocalRecording(local, localId);
            assertTrue(prefs.edit().putString(key, working.getAbsolutePath()).commit());
            try (ActivityScenario<AtomSpectraSpectrogram> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> a.findViewById(R.id.spgOpen).performClick());
                awaitLoaded();
                setQuery(group);
                awaitRows("▸ " + vanished.getName(), "Alpha", "Bravo");
                assertOpen(false);
                clickFile("Alpha");
                awaitTitle("Alpha", true);
                assertOpen(true);

                // The listed subfolder disappears before the working-folder transition.
                assertTrue(vanished.delete());
                clickFile("▸ " + vanished.getName());
                awaitLoaded();
                setQuery(localPrefix);
                awaitTitle("ASWF 8 demo", false);
                assertOpen(true);

                // Cancelling the replacement folder chooser returns to the device fallback.
                selectFolderWithResult(screen, android.app.Activity.RESULT_CANCELED, null);
                awaitLoaded();
                awaitTitle("ASWF 8 demo", false);
                assertOpen(true);

                Intent picked = new Intent().setData(Uri.fromFile(working))
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                                | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
                selectFolderWithResult(screen, android.app.Activity.RESULT_OK, picked);
                awaitLoaded();
                setQuery(group);
                awaitRows("Alpha", "Bravo");
                awaitTitle("Alpha", true);
                awaitTitle("Bravo", false);
                assertOpen(true);
                clickFile("Alpha");
                awaitTitle("Alpha", false);
                assertOpen(false);
                clickFile("Bravo");
                awaitTitle("Bravo", true);
                assertOpen(true);

                // Cancelling and opening the picker again starts without the abandoned selection.
                screen.onActivity(a -> {
                    assertNotNull(picker());
                    assertTrue(picker().findViewById(R.id.pickerCancel).performClick());
                });
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> assertNull(picker()));
                screen.onActivity(a -> assertTrue(a.findViewById(R.id.spgOpen).performClick()));
                awaitLoaded();
                setQuery(group);
                awaitRows("Alpha", "Bravo");
                awaitTitle("Alpha", false);
                awaitTitle("Bravo", false);
                assertOpen(false);
            }
        } finally {
            prefs.edit().putString(key, old).commit();
            removeLocalRecording(local, localId);
            for (File leftover : Arrays.asList(alpha, bravo, vanished, working))
                if (leftover.exists()) assertTrue(leftover.delete());
        }
    }

    @Test @SdkSuppress(minSdkVersion = 29)
    public void pickerRecoversFromDeletedSafSubfolderAndRestoresSelectionOnReselection() throws Exception {
        long run = System.nanoTime() & Long.MAX_VALUE;
        String rootPrefix = "Run" + run;
        String group = rootPrefix + "Keep";
        String folderName = rootPrefix + "Folder";
        String localPrefix = "Local" + UUID.randomUUID();
        File local = new File(new File(app.getFilesDir(), "spectrograms"), localPrefix + ".aswf");
        String localId = "test-" + UUID.randomUUID();
        Uri tree = SpectrogramTestDocuments.grant(app);
        ContentResolver resolver = app.getContentResolver();
        Uri fixtures = DocumentsContract.buildDocumentUriUsingTree(tree, "fixtures");
        List<Document> owned = new ArrayList<>();
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String key = Constants.CONFIG.CONF_DIRECTORY_SELECTED;
        String old = prefs.getString(key, null);
        Uri folder = null, alpha = null, bravo = null, child = null;
        try {
            seedLocalRecording(local, localId);
            assertTrue(prefs.edit().putString(key, tree.toString()).commit());
            folder = DocumentsContract.createDocument(resolver, fixtures,
                    DocumentsContract.Document.MIME_TYPE_DIR, folderName);
            assertNotNull(folder);
            alpha = createSafSpectrumAt(fixtures, group + "Alpha.txt", "Alpha", 1470000000000L);
            bravo = createSafSpectrumAt(fixtures, group + "Bravo.txt", "Bravo", 1470000000000L);
            child = createSafSpectrumAt(folder, rootPrefix + "Inside.txt", "Inside", 1470000001000L);
            for (Uri uri : Arrays.asList(alpha, bravo, child)) {
                Document doc = SpectrogramMetadataCache.stat(app, uri, null);
                assertNotNull(doc);
                owned.add(doc);
            }
            try (ActivityScenario<AtomSpectraSpectrogram> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> a.findViewById(R.id.spgOpen).performClick());
                awaitLoaded();
                setQuery(rootPrefix);
                awaitRows("▸ " + folderName, "Alpha", "Bravo");
                clickFile("Alpha");
                awaitTitle("Alpha", true);
                assertOpen(true);
                clickFile("▸ " + folderName);
                awaitLoaded();
                awaitRows("↑ " + app.getString(R.string.spg_picker_up), "Inside");
                assertOpen(true);

                // The subfolder currently shown by the picker is removed.
                assertTrue(DocumentsContract.deleteDocument(resolver, child));
                assertTrue(DocumentsContract.deleteDocument(resolver, folder));
                screen.onActivity(a -> assertTrue(picker().findViewById(R.id.pickerRefresh).performClick()));
                awaitLoaded();
                setQuery(localPrefix);
                awaitTitle("ASWF 8 demo", false);
                assertOpen(true);

                selectFolderWithResult(screen, android.app.Activity.RESULT_CANCELED, null);
                awaitLoaded();
                awaitTitle("ASWF 8 demo", false);
                assertOpen(true);

                Intent picked = new Intent().setData(tree)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                                | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
                selectFolderWithResult(screen, android.app.Activity.RESULT_OK, picked);
                awaitLoaded();
                setQuery(rootPrefix);
                awaitRows("Alpha", "Bravo");
                awaitTitle("Alpha", true);
                awaitTitle("Bravo", false);
                assertOpen(true);
                clickFile("Bravo");
                awaitTitle("Bravo", true);
                assertOpen(true);
                clickFile("Alpha");
                awaitTitle("Alpha", false);
                assertOpen(true);
                clickFile("Bravo");
                awaitTitle("Bravo", false);
                assertOpen(false);
            }
        } finally {
            prefs.edit().putString(key, old).commit();
            removeLocalRecording(local, localId);
            deleteSaf(child);
            deleteSaf(folder);
            deleteSaf(alpha);
            deleteSaf(bravo);
            SpectrogramMetadataCache.lookup(app, owned, true);
        }
    }

    @Test @SdkSuppress(minSdkVersion = 29)
    public void pickerRejectsMalformedFolderResultAndKeepsWorkingSelection() throws Exception {
        String token = UUID.randomUUID().toString();
        String group = "Keep" + token;
        long modified = 1700000000000L;
        File working = new File(app.getCacheDir(), "malformed-" + token);
        File alpha = new File(working, group + "Alpha.txt");
        File bravo = new File(working, group + "Bravo.txt");
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String key = Constants.CONFIG.CONF_DIRECTORY_SELECTED;
        String old = prefs.getString(key, null);
        try {
            assertTrue(working.mkdir());
            write(alpha, "Alpha");
            write(bravo, "Bravo");
            assertTrue(alpha.setLastModified(modified));
            assertTrue(bravo.setLastModified(modified));
            assertTrue(prefs.edit().putString(key, working.getAbsolutePath()).commit());
            try (ActivityScenario<AtomSpectraSpectrogram> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> a.findViewById(R.id.spgOpen).performClick());
                awaitLoaded();
                setQuery(group);
                awaitRows("Alpha", "Bravo");
                clickFile("Alpha");
                awaitTitle("Alpha", true);
                assertOpen(true);

                Intent malformed = new Intent().setData(Uri.parse(
                        "content://org.fe57.atomspectra.test.documents/document/fixtures"));
                selectFolderWithResult(screen, android.app.Activity.RESULT_OK, malformed);
                awaitLoaded();
                awaitRows("Alpha", "Bravo");
                awaitTitle("Alpha", true);
                awaitTitle("Bravo", false);
                assertOpen(true);

                selectFolderWithResult(screen, android.app.Activity.RESULT_CANCELED, null);
                awaitLoaded();
                awaitRows("Alpha", "Bravo");
                awaitTitle("Alpha", true);
                assertOpen(true);

                Intent picked = new Intent().setData(Uri.fromFile(working))
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                                | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
                selectFolderWithResult(screen, android.app.Activity.RESULT_OK, picked);
                awaitLoaded();
                setQuery(group);
                awaitRows("Alpha", "Bravo");
                awaitTitle("Alpha", true);
                awaitTitle("Bravo", false);
                assertOpen(true);
                clickFile("Bravo");
                awaitTitle("Bravo", true);
                assertOpen(true);
                clickFile("Alpha");
                awaitTitle("Alpha", false);
                assertOpen(true);
                clickFile("Bravo");
                awaitTitle("Bravo", false);
                assertOpen(false);
            }
        } finally {
            prefs.edit().putString(key, old).commit();
            for (File leftover : Arrays.asList(alpha, bravo, working))
                if (leftover.exists()) assertTrue(leftover.delete());
        }
    }

    private static android.app.Instrumentation.ActivityMonitor monitorFolderChoice(
            android.app.Instrumentation test, int resultCode, Intent data) {
        return test.addMonitor(new android.content.IntentFilter(Intent.ACTION_OPEN_DOCUMENT_TREE),
                new android.app.Instrumentation.ActivityResult(resultCode, data), true);
    }

    private static void awaitFolderRequest(android.app.Instrumentation test,
                                           android.app.Instrumentation.ActivityMonitor monitor) {
        long limit = SystemClock.uptimeMillis() + 10000;
        while (monitor.getHits() == 0 && SystemClock.uptimeMillis() < limit) {
            test.waitForIdleSync();
            Thread.yield();
        }
        assertEquals("Folder chooser was not requested", 1, monitor.getHits());
    }

    @SuppressWarnings("unchecked")
    private static void restorePreference(SharedPreferences.Editor editor, String key, Object value) {
        if (value instanceof String) editor.putString(key, (String) value);
        else if (value instanceof Boolean) editor.putBoolean(key, (Boolean) value);
        else if (value instanceof Integer) editor.putInt(key, (Integer) value);
        else if (value instanceof Long) editor.putLong(key, (Long) value);
        else if (value instanceof Float) editor.putFloat(key, (Float) value);
        else if (value instanceof Set) editor.putStringSet(key, (Set<String>) value);
        else throw new AssertionError("Unsupported catalog preference: " + key);
    }

    @Test @SdkSuppress(minSdkVersion = 29)
    public void emptyDeviceListOpensFolderChooserAndRetriesIntoPickedSafTree() throws Exception {
        long run = System.nanoTime() & Long.MAX_VALUE;
        String prefix = "Run" + run + "DeviceFallback";
        String title = "SafRetry" + run;
        Uri tree = SpectrogramTestDocuments.grant(app);
        Uri parent = DocumentsContract.buildDocumentUriUsingTree(tree, "fixtures");
        Uri document = null;
        List<Document> owned = new ArrayList<>();
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String key = Constants.CONFIG.CONF_DIRECTORY_SELECTED;
        String oldWorkingDir = prefs.getString(key, null);
        SharedPreferences catalog = app.getSharedPreferences("aswf-series", Context.MODE_PRIVATE);
        Map<String, ?> oldCatalog = null;
        android.app.Instrumentation test = InstrumentationRegistry.getInstrumentation();
        android.app.Instrumentation.ActivityMonitor cancelMonitor = null, successMonitor = null;
        try {
            document = createSafSpectrumAt(parent, prefix + ".txt", title, 1470000000000L);
            Document doc = SpectrogramMetadataCache.stat(app, document, null);
            assertNotNull(doc);
            owned.add(doc);

            // Complete the one-time catalog recovery before isolating its preferences.
            SpectrogramCatalog.localFiles(app);
            oldCatalog = catalog.getAll();
            if (!oldCatalog.isEmpty()) {
                // Never delete foreign catalog entries or files: hide them for this test only.
                SharedPreferences.Editor hide = catalog.edit();
                for (String id : oldCatalog.keySet()) hide.putString(id, "");
                assertTrue(hide.commit());
            }
            assertTrue(prefs.edit().remove(key).commit());

            try (ActivityScenario<AtomSpectraSpectrogram> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                // A non-string catalog entry prevents local enumeration. The empty-device
                // fallback must still open SAF once and let the user cancel.
                String invalid = prefix + "-invalid";
                assertFalse(catalog.contains(invalid));
                cancelMonitor = monitorFolderChoice(test, android.app.Activity.RESULT_CANCELED, null);
                assertTrue(catalog.edit().putBoolean(invalid, true).commit());
                try {
                    screen.onActivity(a -> a.findViewById(R.id.spgOpen).performClick());
                    awaitFolderRequest(test, cancelMonitor);
                    test.waitForIdleSync();
                    test.runOnMainSync(() -> assertNull(picker()));
                } finally {
                    test.removeMonitor(cancelMonitor);
                    cancelMonitor = null;
                    assertTrue(catalog.edit().remove(invalid).commit());
                }

                Intent picked = new Intent().setData(tree)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                                | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
                successMonitor = monitorFolderChoice(test, android.app.Activity.RESULT_OK, picked);
                try {
                    screen.onActivity(a -> a.findViewById(R.id.spgOpen).performClick());
                    awaitFolderRequest(test, successMonitor);
                    test.waitForIdleSync();

                    awaitLoaded();
                    setQuery(prefix);
                    awaitTitle(title, false);
                    assertOpen(false);
                    clickFile(title);
                    awaitTitle(title, true);
                    assertOpen(true);
                } finally {
                    test.removeMonitor(successMonitor);
                    successMonitor = null;
                }
            }
        } finally {
            if (cancelMonitor != null) test.removeMonitor(cancelMonitor);
            if (successMonitor != null) test.removeMonitor(successMonitor);
            if (oldCatalog != null && !oldCatalog.isEmpty()) {
                SharedPreferences.Editor restore = catalog.edit();
                for (Map.Entry<String, ?> entry : oldCatalog.entrySet())
                    restorePreference(restore, entry.getKey(), entry.getValue());
                assertTrue(restore.commit());
            }
            assertTrue(prefs.edit().putString(key, oldWorkingDir).commit());
            deleteSaf(document);
            SpectrogramMetadataCache.lookup(app, owned, true);
        }
    }

    // Inspect the entire adapter without a search filter. Other tests may own local recordings.
    private void checkPickerEntries(String folder, boolean present, boolean selected, boolean select) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            View root = picker();
            assertNotNull(root);
            assertEquals("", ((EditText) root.findViewById(R.id.pickerSearch)).getText().toString());
            ListView list = root.findViewById(R.id.pickerList);
            boolean foundFolder = false, foundDemo = false;
            for (int i = 0; i < list.getAdapter().getCount(); i++) {
                View row = list.getAdapter().getView(i, null, list);
                String title = ((TextView) row.findViewById(R.id.pickerTitle)).getText().toString();
                if (title.equals("▸ " + folder)) foundFolder = true;
                if (!title.equals("ASWF 8 demo")) continue;
                assertFalse("Ambiguous demo recording", foundDemo);
                foundDemo = true;
                assertEquals(selected, ((android.widget.CheckBox) row.findViewById(R.id.pickerChecked)).isChecked());
                if (select) assertTrue(list.performItemClick(row, i, list.getItemIdAtPosition(i)));
            }
            assertEquals("Unexpected folder after refresh", present, foundFolder);
            assertTrue("The demo recording must remain visible", foundDemo);
        });
    }

    @SdkSuppress(minSdkVersion = 29)
    private void awaitRowWhileLoading(String title) throws Exception {
        AtomicBoolean found = new AtomicBoolean();
        long limit = SystemClock.uptimeMillis() + 10000;
        while (!found.get() && SystemClock.uptimeMillis() < limit) {
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                View root = picker();
                if (root == null || !root.findViewById(R.id.pickerLoading).isShown()) return;
                ListView list = root.findViewById(R.id.pickerList);
                for (int i = 0; i < list.getChildCount(); i++) {
                    View row = list.getChildAt(i);
                    if (title.contentEquals(((TextView) row.findViewById(R.id.pickerTitle)).getText())) {
                        found.set(true);
                        return;
                    }
                }
            });
            if (!found.get()) InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        }
        assertTrue(title, found.get());
    }

    @Test @SdkSuppress(minSdkVersion = 29)
    public void pickerRefreshCancelsAlreadyPostedHeadersAndCompletion() throws Exception {
        exercisePendingHeaders(false);
    }

    @Test @SdkSuppress(minSdkVersion = 29)
    public void pickerRefreshInterruptsCacheBatchBeforeReadingNextText() throws Exception {
        exercisePendingHeaders(true);
    }

    @SdkSuppress(minSdkVersion = 29)
    private void exercisePendingHeaders(boolean duringStore) throws Exception {
        long run = System.nanoTime() & Long.MAX_VALUE;
        String prefix = "Run" + run;
        String folderName = prefix + "Folder";
        Uri tree = SpectrogramTestDocuments.grant(app);
        ContentResolver resolver = app.getContentResolver();
        Uri fixtures = DocumentsContract.buildDocumentUriUsingTree(tree, "fixtures");
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String key = Constants.CONFIG.CONF_DIRECTORY_SELECTED, old = prefs.getString(key, null);
        Uri folder = null, stream = null, text = null;
        List<Document> owned = new ArrayList<>();
        try {
            assertTrue(prefs.edit().putString(key, tree.toString()).commit());
            folder = DocumentsContract.createDocument(resolver, fixtures,
                    DocumentsContract.Document.MIME_TYPE_DIR, folderName);
            stream = DocumentsContract.createDocument(resolver, fixtures,
                    "application/octet-stream", prefix + "StreamPipe-" + run + ".aswf");
            assertNotNull(folder);
            assertNotNull(stream);
            text = createSafSpectrumAt(fixtures, prefix + "Other.txt", "Remaining", 1470000002000L);
            owned.add(SpectrogramMetadataCache.stat(app, text, null));
            try (OutputStream writer = resolver.openOutputStream(stream);
                 ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                assertNotNull(writer);
                copyDemoAswf(writer);
                writer.flush();
                owned.add(SpectrogramMetadataCache.stat(app, stream, null));
                screen.onActivity(a -> a.findViewById(R.id.spgOpen).performClick());
                awaitRowWhileLoading("▸ " + folderName);
                assertTrue(DocumentsContract.deleteDocument(resolver, folder));
                if (duringStore) {
                    // The native entry is listed immediately. The TXT entry still awaits validation.
                    // Exceed the 120 ms batch deadline, then keep the transaction from starting.
                    Thread.sleep(160);
                    synchronized (SpectrogramMetadataCache.class) {
                        writer.close();
                        awaitBlockedHeaderStore();
                        screen.onActivity(a -> assertTrue(picker().findViewById(R.id.pickerRefresh).performClick()));
                    }
                } else {
                    java.lang.reflect.Field owner = AtomSpectraSpectrogram.class.getDeclaredField("picker");
                    java.lang.reflect.Field task = SpectrogramPicker.class.getDeclaredField("task");
                    owner.setAccessible(true);
                    task.setAccessible(true);
                    AtomicBoolean loading = new AtomicBoolean();
                    screen.onActivity(a -> {
                        try {
                            java.util.concurrent.Future<?> headers = (java.util.concurrent.Future<?>) task.get(owner.get(a));
                            assertFalse(headers.isDone());
                            writer.close();
                            headers.get(2, java.util.concurrent.TimeUnit.SECONDS);
                        } catch (Exception e) {
                            throw new AssertionError(e);
                        }
                        // Both old messages must run before the next directory response.
                        androidx.core.os.HandlerCompat.createAsync(android.os.Looper.getMainLooper())
                                .post(() -> loading.set(picker().findViewById(R.id.pickerLoading).isShown()));
                        assertTrue(picker().findViewById(R.id.pickerRefresh).performClick());
                    });
                    InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                    assertTrue("Old completion hid the next request's spinner", loading.get());
                }
                awaitLoaded();
                setQuery(prefix);
                awaitTitle("Remaining", false);
                screen.onActivity(a -> assertEquals(2, ((ListView) picker()
                        .findViewById(R.id.pickerList)).getCount()));
                clickFile("Remaining");
                awaitTitle("Remaining", true);
                assertOpen(true);
            }
        } finally {
            deleteSaf(text);
            deleteSaf(stream);
            deleteSaf(folder);
            assertTrue(prefs.edit().putString(key, old).commit());
            SpectrogramMetadataCache.lookup(app, owned, true);
        }
    }

    private static void awaitBlockedHeaderStore() throws Exception {
        long limit = SystemClock.uptimeMillis() + 2500;
        while (SystemClock.uptimeMillis() < limit) {
            for (Map.Entry<Thread, StackTraceElement[]> stack : Thread.getAllStackTraces().entrySet()) {
                if (stack.getKey().getState() != Thread.State.BLOCKED) continue;
                boolean store = false;
                for (StackTraceElement frame : stack.getValue()) {
                    if (SpectrogramMetadataCache.class.getName().equals(frame.getClassName())
                            && "store".equals(frame.getMethodName())) store = true;
                    if (store && SpectrogramPicker.class.getName().equals(frame.getClassName())
                            && "fill".equals(frame.getMethodName())) return;
                }
            }
            Thread.sleep(10);
        }
        fail("No pending picker header batch");
    }

    @Test @SdkSuppress(minSdkVersion = 29)
    public void pickerRefreshHandlesClippedParentAndDeletedAnchorDuringFling() throws Exception {
        File root = new File(app.getCacheDir(), UUID.randomUUID().toString());
        File folder = new File(root, "Archive" + UUID.randomUUID());
        List<File> entries = new ArrayList<>();
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String key = Constants.CONFIG.CONF_DIRECTORY_SELECTED, old = prefs.getString(key, null);
        String up = "↑ " + app.getString(R.string.spg_picker_up);
        try {
            assertTrue(folder.mkdirs());
            for (int i = 100; i < 180; i++) {
                File dir = new File(folder, "Station" + i);
                assertTrue(dir.mkdir());
                entries.add(dir);
            }
            assertTrue(prefs.edit().putString(key, root.getAbsolutePath()).commit());
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> a.findViewById(R.id.spgOpen).performClick());
                awaitLoaded();
                setQuery(folder.getName());
                awaitRows("▸ " + folder.getName());
                clickFile("▸ " + folder.getName());
                awaitLoaded();
                screen.onActivity(a -> {
                    ListView list = picker().findViewById(R.id.pickerList);
                    assertEquals(81, list.getCount());
                    list.setSelectionFromTop(0, -5);
                });
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                screen.onActivity(a -> {
                    ListView list = picker().findViewById(R.id.pickerList);
                    View top = list.getChildAt(0);
                    assertEquals(up, ((TextView) top.findViewById(R.id.pickerTitle)).getText().toString());
                    assertTrue(top.getTop() < list.getPaddingTop());
                    assertTrue(picker().findViewById(R.id.pickerRefresh).performClick());
                });
                awaitLoaded();
                screen.onActivity(a -> {
                    ListView list = picker().findViewById(R.id.pickerList);
                    assertEquals(81, list.getCount());
                    list.setSelectionFromTop(6, -5);
                });
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                screen.onActivity(a -> {
                    ListView list = picker().findViewById(R.id.pickerList);
                    assertEquals("▸ Station105", ((TextView) list.getChildAt(0)
                            .findViewById(R.id.pickerTitle)).getText().toString());
                    assertTrue(entries.get(5).delete());
                    assertTrue(picker().findViewById(R.id.pickerRefresh).performClick());
                });
                awaitLoaded();
                screen.onActivity(a -> {
                    ListView list = picker().findViewById(R.id.pickerList);
                    assertEquals(80, list.getCount());
                    assertTrue(entries.get(79).delete());
                    list.fling(4200);
                    assertTrue(picker().findViewById(R.id.pickerRefresh).performClick());
                });
                awaitLoaded();
                screen.onActivity(a -> {
                    ListView list = picker().findViewById(R.id.pickerList);
                    assertEquals(79, list.getCount());
                    assertTrue(list.getFirstVisiblePosition() > 0);
                    assertEquals(folder.getName(), ((TextView) picker()
                            .findViewById(R.id.pickerLocation)).getText().toString());
                });
                setQuery("Station105");
                awaitRows(up);
                setQuery("Station179");
                awaitRows(up);
                setQuery("Station106");
                awaitRows(up, "▸ Station106");
                clickFile(up);
                awaitLoaded();
                assertOpen(false);
            }
        } finally {
            assertTrue(prefs.edit().putString(key, old).commit());
            for (File file : entries) if (file.exists()) assertTrue(file.delete());
            for (File dir : Arrays.asList(folder, root)) if (dir.exists()) assertTrue(dir.delete());
        }
    }

    private static void copyDemoAswf(OutputStream out) throws IOException {
        try (InputStream source = InstrumentationRegistry.getInstrumentation().getContext()
                .getAssets().open("aswf/v8/demo.aswf")) {
            byte[] buffer = new byte[4096];
            int n;
            while ((n = source.read(buffer)) != -1) out.write(buffer, 0, n);
        }
    }


    @Test @SdkSuppress(minSdkVersion = 29)
    public void pickerFallsBackWhenAswfSubfolderVanishesDuringLoading() throws Exception {
        long run = System.nanoTime() & Long.MAX_VALUE;
        String folderName = "Run" + run + "Folder";
        String childName = "Run" + run + "Inside.aswf";
        String localPrefix = "Local" + UUID.randomUUID();
        File local = new File(new File(app.getFilesDir(), "spectrograms"), localPrefix + ".aswf");
        String localId = "test-" + UUID.randomUUID();
        Uri tree = SpectrogramTestDocuments.grant(app);
        ContentResolver resolver = app.getContentResolver();
        Uri fixtures = DocumentsContract.buildDocumentUriUsingTree(tree, "fixtures");
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String key = Constants.CONFIG.CONF_DIRECTORY_SELECTED;
        String old = prefs.getString(key, null);
        Uri folder = null, child = null;
        List<Document> owned = new ArrayList<>();
        try {
            seedLocalRecording(local, localId);
            assertTrue(prefs.edit().putString(key, tree.toString()).commit());
            folder = DocumentsContract.createDocument(resolver, fixtures,
                    DocumentsContract.Document.MIME_TYPE_DIR, folderName);
            assertNotNull(folder);
            child = DocumentsContract.createDocument(resolver, folder,
                    "application/octet-stream", childName);
            assertNotNull(child);
            try (OutputStream out = resolver.openOutputStream(child)) {
                assertNotNull(out);
                copyDemoAswf(out);
            }
            Document doc = SpectrogramMetadataCache.stat(app, child, null);
            assertNotNull(doc);
            assertTrue(doc.known());
            owned.add(doc);
            final Uri loadingFolder = folder, loadingChild = child;
            try (ActivityScenario<AtomSpectraSpectrogram> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> a.findViewById(R.id.spgOpen).performClick());
                awaitLoaded();
                checkPickerEntries(folderName, true, false, true);
                checkPickerEntries(folderName, true, true, false);
                assertOpen(true);

                // Remove the folder and its real ASWF before the opened listener can finish.
                screen.onActivity(a -> {
                    View root = picker();
                    assertNotNull(root);
                    ListView list = root.findViewById(R.id.pickerList);
                    boolean entered = false;
                    for (int i = 0; i < list.getChildCount(); i++) {
                        View row = list.getChildAt(i);
                        if (("▸ " + folderName).contentEquals(
                                ((TextView) row.findViewById(R.id.pickerTitle)).getText())) {
                            entered = list.performItemClick(row, i, list.getItemIdAtPosition(i));
                            break;
                        }
                    }
                    assertTrue(entered);
                    assertTrue(root.findViewById(R.id.pickerLoading).isShown());
                    try {
                        assertTrue(DocumentsContract.deleteDocument(resolver, loadingChild));
                        assertTrue(DocumentsContract.deleteDocument(resolver, loadingFolder));
                    } catch (FileNotFoundException e) {
                        throw new AssertionError(e);
                    }
                    assertTrue(root.findViewById(R.id.pickerRefresh).performClick());
                });
                awaitLoaded();
                checkPickerEntries(folderName, false, true, false);
                assertOpen(true);

                screen.onActivity(a -> assertTrue(picker().findViewById(R.id.pickerCancel).performClick()));
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> assertNull(picker()));
                screen.onActivity(a -> assertTrue(a.findViewById(R.id.spgOpen).performClick()));
                awaitLoaded();
                checkPickerEntries(folderName, false, false, false);
                assertOpen(false);
            }
        } finally {
            prefs.edit().putString(key, old).commit();
            removeLocalRecording(local, localId);
            deleteSaf(child);
            deleteSaf(folder);
            SpectrogramMetadataCache.lookup(app, owned, true);
        }
    }

    @Test @SdkSuppress(minSdkVersion = 29)
    public void pickerDropsVanishedSubfolderWhileStreamingAswfIsStillLoading() throws Exception {
        long run = System.nanoTime() & Long.MAX_VALUE;
        String folderName = "Run" + run + "Folder";
        String streamName = "Run" + run + "StreamPipe-" + run + ".aswf";
        Uri tree = SpectrogramTestDocuments.grant(app);
        ContentResolver resolver = app.getContentResolver();
        Uri fixtures = DocumentsContract.buildDocumentUriUsingTree(tree, "fixtures");
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String key = Constants.CONFIG.CONF_DIRECTORY_SELECTED;
        String old = prefs.getString(key, null);
        Uri folder = null, stream = null;
        OutputStream writer = null;
        List<Document> owned = new ArrayList<>();
        try {
            assertTrue(prefs.edit().putString(key, tree.toString()).commit());
            folder = DocumentsContract.createDocument(resolver, fixtures,
                    DocumentsContract.Document.MIME_TYPE_DIR, folderName);
            assertNotNull(folder);
            stream = DocumentsContract.createDocument(resolver, fixtures,
                    "application/octet-stream", streamName);
            assertNotNull(stream);
            writer = resolver.openOutputStream(stream);
            assertNotNull(writer);
            copyDemoAswf(writer);
            writer.flush();
            Document doc = SpectrogramMetadataCache.stat(app, stream, null);
            assertNotNull(doc);
            assertTrue(doc.known());
            owned.add(doc);
            try (ActivityScenario<AtomSpectraSpectrogram> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> a.findViewById(R.id.spgOpen).performClick());
                awaitRowWhileLoading("▸ " + folderName);
                InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                    assertEquals("", ((EditText) picker().findViewById(R.id.pickerSearch)).getText().toString());
                    assertTrue(picker().findViewById(R.id.pickerLoading).isShown());
                });

                // The provider's pipe keeps the real ASWF header read unfinished until the writer closes.
                assertTrue(DocumentsContract.deleteDocument(resolver, folder));
                screen.onActivity(a -> assertTrue(picker().findViewById(R.id.pickerRefresh).performClick()));
                writer.close();
                writer = null;
                awaitLoaded();
                checkPickerEntries(folderName, false, false, true);
                checkPickerEntries(folderName, false, true, false);
                assertOpen(true);

                screen.onActivity(a -> assertTrue(picker().findViewById(R.id.pickerCancel).performClick()));
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> assertNull(picker()));
                screen.onActivity(a -> assertTrue(a.findViewById(R.id.spgOpen).performClick()));
                awaitLoaded();
                checkPickerEntries(folderName, false, false, false);
                assertOpen(false);
            }
        } finally {
            if (writer != null) writer.close();
            deleteSaf(stream);
            deleteSaf(folder);
            SpectrogramMetadataCache.lookup(app, owned, true);
            prefs.edit().putString(key, old).commit();
        }
    }
    @SdkSuppress(minSdkVersion = 29)
    private void awaitPreview() throws Exception {
        long limit = SystemClock.uptimeMillis() + 10000;
        while (SystemClock.uptimeMillis() < limit) {
            AtomicBoolean ready = new AtomicBoolean();
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> ready.set(
                    picker() != null && picker().findViewById(R.id.pickerPreview).isEnabled()));
            if (ready.get()) return;
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        }
        fail("Preview did not finish");
    }

    @Test @SdkSuppress(minSdkVersion = 29)
    public void pickerIncompleteRowsAndEmptyOrUnreadySelection() throws Exception {
        File folder = new File(app.getCacheDir(), UUID.randomUUID().toString());
        File untitled = new File(folder, "2026-01-03_12-00-00.txt"), zero = new File(folder, "ZeroDate.txt");
        File bravo = new File(folder, "Bravo-2026-01-02_12-00-00.txt"), charlie = new File(folder, "Charlie-2026-01-01_12-00-00.txt");
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String key = Constants.CONFIG.CONF_DIRECTORY_SELECTED, old = prefs.getString(key, null);
        try {
            assertTrue(folder.mkdir()); write(untitled, ""); write(bravo, "Bravo"); write(charlie, "Charlie");
            try (FileOutputStream out = new FileOutputStream(zero)) { out.write(SpectrogramTestDocuments.legacyRecording("ZeroDate", 0L)); }
            assertTrue(zero.setLastModified(0)); assertTrue(prefs.edit().putString(key, folder.getAbsolutePath()).commit());
            String label = app.getString(R.string.spg_ui_untitled);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> a.findViewById(R.id.spgOpen).performClick());
                awaitLoaded();
                // Interrupted ASWF recordings from an earlier session can also be listed.
                setQuery(".txt");
                awaitRows(label, "Bravo", "Charlie", "ZeroDate");
                InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                    View root = picker(); assertNotNull(root);
                    ListView list = root.findViewById(R.id.pickerList);
                    assertEquals(label, ((TextView) list.getAdapter().getView(0, null, list).findViewById(R.id.pickerTitle)).getText().toString());
                    assertTrue(((TextView) list.getAdapter().getView(3, null, list).findViewById(R.id.pickerDate)).getText().toString().contains(app.getString(R.string.spg_ui_unknown_date)));
                    View open = root.findViewById(R.id.pickerOpen); assertFalse(open.isEnabled());
                    assertEquals(app.getString(R.string.spg_picker_open, 0), ((TextView) open).getText().toString());
                    assertTrue(open.performClick()); assertTrue(root.findViewById(R.id.pickerPreview).performClick()); assertNotNull(picker());
                });
                clickFile("Bravo"); awaitTitle("Bravo", true); clickFile("Charlie"); awaitTitle("Charlie", true);
                awaitPreview(); assertOpen(true);
                screen.onActivity(a -> {
                    View root = picker(); assertNotNull(root);
                    assertEquals(app.getString(R.string.spg_ui_details), ((TextView) root.findViewById(R.id.pickerName)).getText().toString());
                    assertTrue(root.findViewById(R.id.pickerPreview).performClick());
                    View details = null;
                    for (View w : WindowInspector.getGlobalWindowViews())
                        if (w.isShown() && w.findViewById(R.id.pickerList) == null && w.findViewById(android.R.id.message) != null) details = w;
                    assertNotNull("Selection details not shown", details);
                    String message = ((TextView) details.findViewById(android.R.id.message)).getText().toString();
                    assertTrue(message, message.contains(bravo.getName()) && message.contains(charlie.getName()));
                    assertTrue(details.findViewById(android.R.id.button1).performClick());
                    assertTrue(root.findViewById(R.id.pickerRefresh).performClick()); assertFalse(root.findViewById(R.id.pickerOpen).isEnabled());
                    assertEquals(app.getString(R.string.spg_ui_preview_loading), ((TextView) root.findViewById(R.id.pickerName)).getText().toString());
                    assertTrue(root.findViewById(R.id.pickerOpen).performClick()); assertNotNull(picker());
                });
                awaitLoaded(); awaitPreview(); assertOpen(true); awaitTitle("Bravo", true); awaitTitle("Charlie", true);
                InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> assertEquals(app.getString(R.string.spg_ui_details),
                        ((TextView) picker().findViewById(R.id.pickerName)).getText().toString()));
            }
        } finally {
            assertTrue(prefs.edit().putString(key, old).commit());
            for (File file : Arrays.asList(untitled, bravo, charlie, zero)) if (file.exists()) assertTrue(file.delete());
            if (folder.exists()) assertTrue(folder.delete());
        }
    }

    @Test @SdkSuppress(minSdkVersion = 29)
    public void pickerDropsSelectedFileReplacedByDirectory() throws Exception {
        File root = new File(app.getCacheDir(), UUID.randomUUID().toString());
        File folder = new File(root, "Archive" + UUID.randomUUID());
        File first = new File(folder, "Bravo.txt"), second = new File(folder, "Charlie.txt");
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String key = Constants.CONFIG.CONF_DIRECTORY_SELECTED, old = prefs.getString(key, null);
        try {
            assertTrue(folder.mkdirs());
            write(first, "Bravo");
            write(second, "Charlie");
            assertTrue(prefs.edit().putString(key, root.getAbsolutePath()).commit());
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> a.findViewById(R.id.spgOpen).performClick());
                awaitLoaded();
                setQuery(folder.getName());
                awaitRows("▸ " + folder.getName());
                clickFile("▸ " + folder.getName());
                awaitLoaded();
                clickFile("Charlie");
                awaitTitle("Charlie", true);
                awaitPreview();
                java.util.concurrent.atomic.AtomicReference<String> remaining = new java.util.concurrent.atomic.AtomicReference<>();
                screen.onActivity(a -> remaining.set(((TextView) picker()
                        .findViewById(R.id.pickerName)).getText().toString()));
                clickFile("Bravo");
                awaitTitle("Bravo", true);
                awaitPreview();
                assertOpen(true);

                View[] stale = new View[1];
                View[] details = new View[1];
                screen.onActivity(a -> {
                    ListView list = picker().findViewById(R.id.pickerList);
                    for (int i = 0; i < list.getCount(); i++) {
                        View row = list.getAdapter().getView(i, null, list);
                        if ("Bravo".contentEquals(((TextView) row.findViewById(R.id.pickerTitle)).getText()))
                            stale[0] = row;
                    }
                    assertNotNull(stale[0]);
                    assertTrue(picker().findViewById(R.id.pickerPreview).performClick());
                    for (View w : WindowInspector.getGlobalWindowViews())
                        if (w.isShown() && w.findViewById(R.id.pickerList) == null
                                && w.findViewById(android.R.id.message) != null) details[0] = w;
                    assertNotNull(details[0]);
                    String message = ((TextView) details[0].findViewById(android.R.id.message)).getText().toString();
                    assertTrue(message, message.contains(first.getName()) && message.contains(second.getName()));
                });

                assertTrue(first.delete());
                assertTrue(first.mkdir());
                screen.onActivity(a -> assertTrue(picker().findViewById(R.id.pickerRefresh).performClick()));
                awaitLoaded();
                awaitTitle("Charlie", true);
                screen.onActivity(a -> assertEquals(a.getString(R.string.spg_picker_open, 1),
                        ((TextView) picker().findViewById(R.id.pickerOpen)).getText().toString()));
                awaitPreview();
                assertOpen(true);
                screen.onActivity(a -> assertEquals(remaining.get(), ((TextView) picker()
                        .findViewById(R.id.pickerName)).getText().toString()));

                screen.onActivity(a -> {
                    assertTrue(details[0].isShown());
                    java.util.ArrayList<View> titles = new java.util.ArrayList<>();
                    details[0].findViewsWithText(titles, a.getString(R.string.spg_ui_selected, 1), View.FIND_VIEWS_WITH_TEXT);
                    assertFalse("Selection count in details", titles.isEmpty());
                    String message = ((TextView) details[0].findViewById(android.R.id.message)).getText().toString();
                    assertTrue(message, message.contains(second.getName()) && message.contains(remaining.get()));
                    assertFalse(message, message.contains(first.getName()));
                    // Deliver the old file row after the list has changed under the gesture.
                    ListView list = picker().findViewById(R.id.pickerList);
                    assertTrue(list.performItemClick(stale[0], 1, list.getItemIdAtPosition(1)));
                    assertTrue(picker().findViewById(R.id.pickerOpen).isEnabled());
                });
                awaitLoaded();
                awaitTitle("Charlie", true);

                assertTrue(second.delete());
                assertTrue(second.mkdir());
                screen.onActivity(a -> assertTrue(picker().findViewById(R.id.pickerRefresh).performClick()));
                awaitLoaded();
                assertOpen(false);
                screen.onActivity(a -> {
                    assertEquals(a.getString(R.string.spg_picker_open, 0),
                            ((TextView) picker().findViewById(R.id.pickerOpen)).getText().toString());
                    assertFalse("Empty details still visible", details[0].isShown());
                    assertEquals(View.GONE, picker().findViewById(R.id.pickerPreview).getVisibility());
                    assertTrue(picker().findViewById(R.id.pickerOpen).performClick());
                    assertNotNull(picker());
                });
            }
        } finally {
            assertTrue(prefs.edit().putString(key, old).commit());
            for (File f : Arrays.asList(first, second, folder, root))
                if (f.exists()) assertTrue(f.delete());
        }
    }
}
