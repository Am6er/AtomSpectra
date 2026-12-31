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

    @Test public void pickerObserverAndZeroModifiedStampKeepCurrentState() throws Exception {
        Uri tree = SpectrogramTestDocuments.grant(app), parent = DocumentsContract.buildDocumentUriUsingTree(tree, "fixtures"), children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, "fixtures");
        long run = System.nanoTime() & Long.MAX_VALUE;
        String stampName = "Run" + run + "StampOnly.txt", stampTitle = stampName.substring(0, stampName.length() - 4);
        String one = "Watch one " + run, two = "Watch two " + run, three = "Watch three " + run; Uri[] files = new Uri[4];
        android.app.Instrumentation inst = InstrumentationRegistry.getInstrumentation();
        androidx.test.runner.MonitoringInstrumentation runner = (androidx.test.runner.MonitoringInstrumentation) inst;
        java.util.concurrent.atomic.AtomicInteger requests = new java.util.concurrent.atomic.AtomicInteger();
        runner.interceptActivityUsing(new androidx.test.runner.intercepting.SingleActivityFactory<AtomSpectraSpectrogram>(
                AtomSpectraSpectrogram.class) {
            @Override protected AtomSpectraSpectrogram create(android.content.Intent intent) {
                return new AtomSpectraSpectrogram() {
                    @Override public void startActivityForResult(android.content.Intent intent, int code) {
                        if (code != SpectrogramPicker.TREE_REQUEST) {
                            super.startActivityForResult(intent, code);
                            return;
                        }
                        assertEquals(android.content.Intent.ACTION_OPEN_DOCUMENT_TREE, intent.getAction());
                        requests.incrementAndGet();
                    }
                };
            }
        });
        SpectrogramPicker[] owner = new SpectrogramPicker[1];
        try (androidx.test.core.app.ActivityScenario<AtomSpectraSpectrogram> screen =
                     androidx.test.core.app.ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            screen.onActivity(a -> owner[0] = new SpectrogramPicker(a, ignored -> fail("unexpected file open")));
            SpectrogramPicker picker = owner[0];
            files[0] = DocumentsContract.createDocument(app.getContentResolver(), parent, "text/plain", stampName); assertNotNull(files[0]);
            try (OutputStream out = app.getContentResolver().openOutputStream(files[0])) { assertNotNull(out); out.write(SpectrogramTestDocuments.legacyRecording("", 0)); }
            SpectrogramMetadataCache.Document stamp = SpectrogramMetadataCache.stat(app, files[0], null); assertNotNull(stamp); assertTrue(stamp.modified > 0);
            String expectedDate = SpectrogramName.parse(stampName, stamp.modified).displayDate();
            files[1] = createSafRecording(parent, "Run" + run + "WatchOne.txt", one);
            inst.runOnMainSync(() -> picker.onTreeResult(android.app.Activity.RESULT_OK, new android.content.Intent().setData(tree)));
            android.app.Dialog dialog = pickerDialog(picker);
            inst.runOnMainSync(() -> ((android.widget.EditText) dialog.findViewById(R.id.pickerSearch)).setText("Run" + run));
            awaitRow(dialog, stampTitle);
            String[] meta = new String[1]; inst.runOnMainSync(() -> meta[0] = pickerRow(dialog, stampTitle));
            assertNotNull(meta[0]); assertTrue(meta[0].contains(expectedDate));
            awaitRow(dialog, one);
            inst.runOnMainSync(() -> dialog.findViewById(R.id.pickerRefresh).performClick());
            awaitRow(dialog, one);
            files[2] = createSafRecording(parent, "Run" + run + "WatchTwo.txt", two);
            app.getContentResolver().notifyChange(children, null);
            awaitRow(dialog, two);
            java.lang.reflect.Field observer = SpectrogramPicker.class.getDeclaredField("observer");
            observer.setAccessible(true);
            android.database.ContentObserver previous = (android.database.ContentObserver) observer.get(picker);
            assertNotNull(previous);
            inst.runOnMainSync(() -> {
                assertTrue(dialog.findViewById(R.id.pickerFolder).performClick());
                previous.onChange(false);
            });
            assertEquals(1, requests.get());
            awaitMain(500);
            boolean[] hidden = new boolean[1];
            inst.runOnMainSync(() -> hidden[0] = !dialog.getWindow().getDecorView().isShown());
            assertTrue("chooser must suppress stale reload", hidden[0]);
            inst.runOnMainSync(() -> { picker.onTreeResult(android.app.Activity.RESULT_CANCELED, null); });
            awaitRow(dialog, two);
            android.database.ContentObserver current = (android.database.ContentObserver) observer.get(picker);
            assertNotNull(current);
            assertNotSame(previous, current);
            inst.runOnMainSync(() -> previous.onChange(false));
            files[3] = createSafRecording(parent, "Run" + run + "WatchThree.txt", three);
            app.getContentResolver().notifyChange(children, null);
            awaitRow(dialog, three);
            // A host can show the same component while its tree request is still in flight.
            android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
            String key = Constants.CONFIG.CONF_DIRECTORY_SELECTED;
            String saved = prefs.getString(key, null);
            try {
                assertTrue(prefs.edit().putString(key, tree.toString()).commit());
                inst.runOnMainSync(() -> {
                    assertTrue(dialog.findViewById(R.id.pickerFolder).performClick());
                    picker.show();
                });
                assertEquals(2, requests.get());
                android.database.ContentObserver waiting = (android.database.ContentObserver) observer.get(picker);
                assertNotNull(waiting);
                assertNotSame(current, waiting);
                inst.runOnMainSync(() -> waiting.onChange(false));
                awaitMain(500);
                assertSame("Notification restarted enumeration before the folder result",
                        waiting, observer.get(picker));
                inst.runOnMainSync(() -> picker.onTreeResult(android.app.Activity.RESULT_CANCELED, null));
                assertNotSame(waiting, observer.get(picker));
                inst.runOnMainSync(() -> ((android.widget.EditText) dialog.findViewById(R.id.pickerSearch))
                        .setText("Run" + run));
                awaitRow(dialog, three);
            } finally {
                assertTrue(prefs.edit().putString(key, saved).commit());
            }
            inst.runOnMainSync(() -> { app.getContentResolver().notifyChange(children, null); dialog.findViewById(R.id.pickerCancel).performClick(); });
            awaitMain(500);
            inst.runOnMainSync(() -> hidden[0] = !dialog.isShowing());
            assertTrue("closed picker must stay closed", hidden[0]);
        } finally {
            runner.useDefaultInterceptingActivityFactory();
            if (owner[0] != null) inst.runOnMainSync(owner[0]::destroy);
            for (Uri file : files) deleteSaf(file);
            SpectrogramMetadataCache.clear(app);
        }
    }

    @Test @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    public void pickerHonorsProviderNotificationUriAndIgnoresRefreshAfterCancellation() throws Exception {
        Uri tree = SpectrogramTestDocuments.grant(app);
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, "fixtures");
        Uri notifications = DocumentsContract.buildDocumentUriUsingTree(tree, "Run" + System.nanoTime() + "Folder");
        java.util.concurrent.atomic.AtomicInteger reads = new java.util.concurrent.atomic.AtomicInteger();
        android.content.ContentProvider provider = new android.content.ContentProvider() {
            @Override public boolean onCreate() { return true; }
            @Override public String getType(Uri uri) { return DocumentsContract.Document.MIME_TYPE_DIR; }
            @Override public Uri insert(Uri u, android.content.ContentValues v) { throw new AssertionError(); }
            @Override public int delete(Uri u, String s, String[] a) { throw new AssertionError(); }
            @Override public int update(Uri u, android.content.ContentValues v, String s, String[] a) {
                throw new AssertionError();
            }
            @Override public android.database.Cursor query(Uri uri, String[] columns, String s, String[] args, String order) {
                assertEquals(children, uri);
                MatrixCursor result = new MatrixCursor(columns) {
                    @Override public Uri getNotificationUri() { return notifications; }
                };
                String label = reads.incrementAndGet() == 1 ? "Original" : "Updated";
                result.addRow(new Object[]{"Run1Folder", DocumentsContract.Document.MIME_TYPE_DIR, label, 0L, 0L});
                return result;
            }
        };
        ContentResolver resolver = ContentResolver.wrap(provider);
        java.util.concurrent.atomic.AtomicBoolean intercept = new java.util.concurrent.atomic.AtomicBoolean();
        androidx.test.runner.MonitoringInstrumentation runner =
                (androidx.test.runner.MonitoringInstrumentation) InstrumentationRegistry.getInstrumentation();
        runner.interceptActivityUsing(new androidx.test.runner.intercepting.SingleActivityFactory<AtomSpectraSpectrogram>(
                AtomSpectraSpectrogram.class) {
            @Override protected AtomSpectraSpectrogram create(android.content.Intent intent) {
                return new AtomSpectraSpectrogram() {
                    @Override public ContentResolver getContentResolver() {
                        return intercept.get() ? resolver : super.getContentResolver();
                    }
                };
            }
        });
        SpectrogramPicker[] owner = new SpectrogramPicker[1];
        try (androidx.test.core.app.ActivityScenario<AtomSpectraSpectrogram> screen =
                     androidx.test.core.app.ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            screen.onActivity(a -> {
                intercept.set(true);
                owner[0] = new SpectrogramPicker(a, ignored -> fail("no document selected"));
                owner[0].onTreeResult(android.app.Activity.RESULT_OK, new android.content.Intent().setData(tree));
            });
            android.app.Dialog dialog = pickerDialog(owner[0]);
            awaitRow(dialog, "▸ Original");
            app.getContentResolver().notifyChange(notifications, null);
            awaitRow(dialog, "▸ Updated");
            runner.runOnMainSync(() -> {
                assertNull(pickerRow(dialog, "▸ Original"));
                android.view.View stale = dialog.findViewById(R.id.pickerRefresh);
                assertTrue(dialog.findViewById(R.id.pickerCancel).performClick());
                assertTrue(stale.performClick());
                assertFalse(dialog.isShowing());
                intercept.set(false);
            });
            assertEquals(2, reads.get());
        } finally {
            intercept.set(false);
            if (owner[0] != null) runner.runOnMainSync(owner[0]::destroy);
            runner.useDefaultInterceptingActivityFactory();
        }
    }

    private void checkPreviewWithoutStandardMessageId(SpectrogramPicker picker, android.app.Dialog dialog) {
        // Simulate a vendor dialog layout exposing its body under a different id.
        android.view.LayoutInflater inflater = android.view.LayoutInflater.from(dialog.getContext());
        int vendorId = android.view.View.generateViewId();
        inflater.setFactory((name, context, attrs) -> {
            if (!"TextView".equals(name) && !"android.widget.TextView".equals(name)) return null;
            if (attrs.getAttributeResourceValue("http://schemas.android.com/apk/res/android", "id", 0)
                    != android.R.id.message) return null;
            android.widget.TextView body = new android.widget.TextView(context, attrs);
            body.setId(vendorId);
            return body;
        });
        assertTrue(dialog.findViewById(R.id.pickerPreview).performClick());
        try {
            java.lang.reflect.Field details = SpectrogramPicker.class.getDeclaredField("details");
            details.setAccessible(true);
            android.app.AlertDialog popup = (android.app.AlertDialog) details.get(picker);
            assertTrue(popup.isShowing());
            assertNotNull(popup.findViewById(vendorId));
            assertNull(popup.findViewById(android.R.id.message));
            assertTrue(popup.getButton(android.content.DialogInterface.BUTTON_POSITIVE).isEnabled());
            popup.dismiss();
            assertTrue(dialog.isShowing());
            assertTrue(dialog.findViewById(R.id.pickerOpen).isEnabled());
            android.os.Bundle state = new android.os.Bundle();
            picker.save(state);
            assertEquals(1, state.getBundle("spgPicker").getStringArrayList("files").size());
        } catch (ReflectiveOperationException error) { throw new AssertionError(error); }
    }

    @Test public void latePickerCallbacksCannotReopenHiddenOrCancelledFolderChooser() throws Exception {
        Uri tree = SpectrogramTestDocuments.grant(app);
        java.util.concurrent.atomic.AtomicInteger requests = new java.util.concurrent.atomic.AtomicInteger();
        androidx.test.runner.MonitoringInstrumentation runner =
                (androidx.test.runner.MonitoringInstrumentation) InstrumentationRegistry.getInstrumentation();
        runner.interceptActivityUsing(new androidx.test.runner.intercepting.SingleActivityFactory<AtomSpectraSpectrogram>(
                AtomSpectraSpectrogram.class) {
            @Override protected AtomSpectraSpectrogram create(android.content.Intent intent) {
                return new AtomSpectraSpectrogram() {
                    @Override public void startActivityForResult(android.content.Intent intent, int code) {
                        if (code != SpectrogramPicker.TREE_REQUEST) {
                            super.startActivityForResult(intent, code);
                            return;
                        }
                        assertEquals(android.content.Intent.ACTION_OPEN_DOCUMENT_TREE, intent.getAction());
                        requests.incrementAndGet();
                    }
                };
            }
        });
        SpectrogramPicker[] owner = new SpectrogramPicker[1];
        Uri recording = createSafRecording(DocumentsContract.buildDocumentUriUsingTree(tree, "fixtures"),
                "Run" + (System.nanoTime() & Long.MAX_VALUE) + "Pending.txt", "Pending choice");
        try (androidx.test.core.app.ActivityScenario<AtomSpectraSpectrogram> screen =
                     androidx.test.core.app.ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            screen.onActivity(a -> {
                owner[0] = new SpectrogramPicker(a, ignored -> fail("no document selected"));
                Uri volume = DocumentsContract.buildTreeDocumentUri(tree.getAuthority(), "primary:");
                owner[0].onTreeResult(android.app.Activity.RESULT_OK, new android.content.Intent().setData(volume));
                try {
                    android.widget.TextView header = pickerDialog(owner[0]).findViewById(R.id.pickerLocation);
                    assertEquals("primary:", header.getText().toString());
                } catch (Exception e) { throw new AssertionError(e); }
                owner[0].onTreeResult(android.app.Activity.RESULT_OK, new android.content.Intent().setData(tree));
            });
            android.app.Dialog dialog = pickerDialog(owner[0]);
            awaitRow(dialog, "Pending choice");
            android.view.View folderButton = dialog.findViewById(R.id.pickerFolder);
            java.lang.reflect.Field sortPopup = SpectrogramPicker.class.getDeclaredField("sortDialog");
            sortPopup.setAccessible(true);
            runner.runOnMainSync(() -> {
                android.widget.ListView list = dialog.findViewById(R.id.pickerList);
                android.view.View chosen = null;
                int position = -1;
                for (int i = 0; i < list.getAdapter().getCount(); i++) {
                    android.view.View row = list.getAdapter().getView(i, null, list);
                    android.widget.TextView title = row.findViewById(R.id.pickerTitle);
                    if ("Pending choice".contentEquals(title.getText())) {
                        chosen = row;
                        position = i;
                        break;
                    }
                }
                assertNotNull(chosen);
                android.view.View container = dialog.findViewById(R.id.pickerContainer);
                int normal = Math.round(350 * container.getResources().getDisplayMetrics().density);
                container.layout(0, 0, container.getWidth(), normal / 2);
                container.layout(0, 0, container.getWidth(), normal);
                assertEquals(android.view.View.GONE, dialog.findViewById(R.id.pickerPreview).getVisibility());
                assertTrue(list.performItemClick(chosen, position, position));
                android.view.View open = dialog.findViewById(R.id.pickerOpen);
                assertTrue(open.isEnabled());
                android.view.View folder = dialog.findViewById(R.id.pickerFolder);
                android.view.View refresh = dialog.findViewById(R.id.pickerRefresh);
                assertTrue(dialog.isShowing());
                android.view.View box = dialog.findViewById(R.id.pickerContainer);
                android.view.View preview = dialog.findViewById(R.id.pickerPreview);
                int tall = Math.round(350 * box.getResources().getDisplayMetrics().density);
                box.layout(0, 0, box.getWidth(), tall / 2);
                assertEquals(android.view.View.GONE, preview.getVisibility());
                box.layout(0, 0, box.getWidth(), tall);
                assertEquals(android.view.View.VISIBLE, preview.getVisibility());
                assertTrue(open.isEnabled());
                checkPreviewWithoutStandardMessageId(owner[0], dialog);
                assertTrue(dialog.findViewById(R.id.pickerSort).performClick());
                android.app.AlertDialog popup;
                try { popup = (android.app.AlertDialog) sortPopup.get(owner[0]); }
                catch (IllegalAccessException error) { throw new AssertionError(error); }
                assertTrue(popup.isShowing());
                android.widget.ListView choices = popup.getListView();
                android.view.View lateChoice = choices.getAdapter().getView(3, null, choices);
                assertTrue(folder.performClick());
                assertFalse(popup.isShowing());
                assertTrue(choices.performItemClick(lateChoice, 3, 3));
                assertFalse(dialog.getWindow().getDecorView().isShown());
                assertEquals(1, requests.get());
                assertTrue(list.performItemClick(chosen, position, position));
                assertTrue("Hidden click changed selection", open.isEnabled());
                assertTrue(open.performClick());
                assertTrue(dialog.findViewById(R.id.pickerSort).performClick());
                assertTrue(dialog.findViewById(R.id.pickerPreview).performClick());
                android.os.Bundle saved = new android.os.Bundle();
                owner[0].save(saved);
                android.os.Bundle picker = saved.getBundle("spgPicker");
                assertNotNull(picker);
                assertFalse(picker.getBoolean("details"));
                assertFalse(picker.getBoolean("sorting"));
                assertEquals(0, picker.getInt("sort"));
                assertEquals(1, picker.getStringArrayList("files").size());
                assertTrue(refresh.performClick());
                assertFalse("Late refresh reopened the hidden picker", dialog.getWindow().getDecorView().isShown());
                assertTrue(folder.performClick());
                assertEquals("Duplicate folder request", 1, requests.get());
                owner[0].onTreeResult(android.app.Activity.RESULT_CANCELED, null);
                assertTrue(dialog.isShowing());
                assertTrue(choices.performItemClick(lateChoice, 3, 3));
                android.os.Bundle reopened = new android.os.Bundle();
                owner[0].save(reopened);
                assertEquals("Dismissed popup changed sorting after SAF returned", 0,
                        reopened.getBundle("spgPicker").getInt("sort"));
                assertTrue(dialog.findViewById(R.id.pickerSort).performClick());
                android.app.AlertDialog next;
                try { next = (android.app.AlertDialog) sortPopup.get(owner[0]); }
                catch (IllegalAccessException error) { throw new AssertionError(error); }
                assertNotSame(popup, next);
                assertTrue(choices.performItemClick(lateChoice, 3, 3));
                assertTrue(next.isShowing());
                android.widget.ListView currentChoices = next.getListView();
                android.view.View stale = currentChoices.getAdapter().getView(2, null, currentChoices);
                next.cancel();
                assertTrue(currentChoices.performItemClick(stale, 2, 2));
                owner[0].save(reopened);
                assertEquals("Cancelled sort menu changed ordering", 0,
                        reopened.getBundle("spgPicker").getInt("sort"));
                assertTrue(dialog.findViewById(R.id.pickerSort).performClick());
                android.app.AlertDialog active;
                try { active = (android.app.AlertDialog) sortPopup.get(owner[0]); }
                catch (IllegalAccessException error) { throw new AssertionError(error); }
                android.widget.ListView live = active.getListView();
                assertTrue(live.performItemClick(live.getAdapter().getView(2, null, live), 2, 2));
                assertFalse(active.isShowing());
                owner[0].save(reopened);
                assertEquals(2, reopened.getBundle("spgPicker").getInt("sort"));
                dialog.cancel();
                // Android posts OnCancel. Input must already be ignored in this same UI turn.
                assertFalse(dialog.isShowing());
                assertTrue(open.performClick());
                assertTrue(dialog.findViewById(R.id.pickerSort).performClick());
                assertTrue(dialog.findViewById(R.id.pickerPreview).performClick());
                assertTrue(folder.performClick());
                assertTrue(refresh.performClick());
                assertEquals("Closed picker started another request", 1, requests.get());
                assertFalse(dialog.isShowing());
            });
            runner.waitForIdleSync();
            runner.runOnMainSync(() -> {
                assertTrue(folderButton.performClick());
                owner[0].showDeviceFiles();
                assertEquals("Destroyed picker started another request", 1, requests.get());
                try { assertNull(pickerDialog(owner[0])); }
                catch (Exception e) { throw new AssertionError(e); }
            });
            // A catalog read can finish after the dialog is gone. Queue the result before destroy.
            java.lang.reflect.Field listing = SpectrogramPicker.class.getDeclaredField("task");
            listing.setAccessible(true);
            android.content.SharedPreferences catalog = app.getSharedPreferences("aswf-series", Context.MODE_PRIVATE);
            String badEntry = "picker-invalid-" + java.util.UUID.randomUUID();
            for (boolean close : new boolean[]{true, false}) {
                screen.onActivity(a -> {
                    owner[0] = new SpectrogramPicker(a, ignored -> fail("unexpected document selection"));
                    try {
                        // An invalid series entry makes localFiles fail with no fallback folder.
                        catalog.edit().putInt(badEntry, 1).apply();
                        owner[0].showDeviceFiles();
                        ((java.util.concurrent.Future<?>) listing.get(owner[0])).get(2, java.util.concurrent.TimeUnit.SECONDS);
                        if (close) owner[0].destroy();
                    } catch (Exception e) {
                        throw new AssertionError(e);
                    } finally {
                        catalog.edit().remove(badEntry).apply();
                    }
                });
                runner.waitForIdleSync();
                assertEquals(close ? 1 : 2, requests.get());
                if (close) assertNull(pickerDialog(owner[0]));
                else assertFalse(pickerDialog(owner[0]).isShowing());
            }
        } finally {
            runner.useDefaultInterceptingActivityFactory();
            if (owner[0] != null) runner.runOnMainSync(owner[0]::destroy);
            deleteSaf(recording);
        }
    }

    @Test public void loaderRecoversNameFromSingleColumnWhenProviderOmitsItFromStat() throws Exception {
        Uri tree = SpectrogramTestDocuments.grant(app);
        Uri parent = DocumentsContract.buildDocumentUriUsingTree(tree, "fixtures");
        String name = "Run" + (System.nanoTime() & Long.MAX_VALUE) + "SeparateName.aswf";
        Uri uri = DocumentsContract.createDocument(app.getContentResolver(), parent, "application/octet-stream", name);
        assertNotNull(uri);
        File file = new File(app.getCacheDir(), name);
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String key = Constants.CONFIG.CONF_SPG_SBIN;
        int previous = prefs.getInt(key, -1), bin = state.sbin;
        data.clear();
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 3)) {
                writer.write(new long[]{9, 6, 3}, 3000000);
                writer.complete();
            }
            try (java.io.FileInputStream input = new java.io.FileInputStream(file);
                 OutputStream out = app.getContentResolver().openOutputStream(uri)) {
                assertNotNull(out);
                byte[] buffer = new byte[8192];
                int n;
                while ((n = input.read(buffer)) != -1) out.write(buffer, 0, n);
            }
            SpectrogramMetadataCache.Document metadata = SpectrogramMetadataCache.stat(app, uri, null);
            assertNotNull(metadata);
            assertEquals(file.length(), metadata.size);
            assertNull(metadata.name);
            java.util.concurrent.CountDownLatch loaded = new java.util.concurrent.CountDownLatch(1);
            try (androidx.test.core.app.ActivityScenario<AtomSpectraSpectrogram> screen =
                         androidx.test.core.app.ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> new SpectrogramLoader(a).open(Collections.singletonList(uri),
                        loaded::countDown, () -> {}));
                assertTrue(loaded.await(15, java.util.concurrent.TimeUnit.SECONDS));
                SpectrogramArchive.Part part = data.archive().tail();
                assertEquals(name, part.displayName);
                assertEquals(1, part.count);
                try (aswf8.AswfReader reader = aswf8.AswfReader.open(part.file.getPath())) {
                    assertArrayEquals(new long[]{9, 6, 3}, reader.readRow(0).counts);
                    assertEquals(3000000L, reader.readRow(0).durationUs);
                }
            }
        } finally {
            data.clear();
            state.onNewRecording("");
            state.sbin = bin;
            if (previous < 0) prefs.edit().remove(key).apply();
            else prefs.edit().putInt(key, previous).apply();
            deleteSaf(uri);
            if (file.exists()) assertTrue(file.delete());
        }
    }

    private static android.app.Dialog pickerDialog(SpectrogramPicker picker) throws Exception {
        java.lang.reflect.Field field = SpectrogramPicker.class.getDeclaredField("dialog"); field.setAccessible(true);
        return (android.app.Dialog) field.get(picker);
    }
    private static String pickerRow(android.app.Dialog dialog, String title) {
        android.widget.ListView list = dialog.findViewById(R.id.pickerList);
        for (int i = 0; i < list.getAdapter().getCount(); i++) {
            android.view.View row = list.getAdapter().getView(i, null, list);
            if (title.equals(((android.widget.TextView) row.findViewById(R.id.pickerTitle)).getText().toString())) return ((android.widget.TextView) row.findViewById(R.id.pickerDate)).getText().toString();
        }
        return null;
    }
    private void awaitMain(long delay) throws Exception {
        java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(done::countDown, delay);
        assertTrue(done.await(5, java.util.concurrent.TimeUnit.SECONDS));
    }
    private void awaitRow(android.app.Dialog dialog, String title) throws Exception {
        long deadline = android.os.SystemClock.uptimeMillis() + 5000;
        for (;;) {
            String[] found = new String[1];
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> found[0] = pickerRow(dialog, title));
            if (found[0] != null) return;
            if (android.os.SystemClock.uptimeMillis() >= deadline) fail("Missing picker row: " + title);
            awaitMain(30);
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
