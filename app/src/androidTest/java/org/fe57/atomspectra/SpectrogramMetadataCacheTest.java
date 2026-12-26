package org.fe57.atomspectra;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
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
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.*;

public class SpectrogramMetadataCacheTest {
    private final Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();

    private void write(File file, String title) throws Exception {
        try (FileOutputStream stream = new FileOutputStream(file)) {
            stream.write(("FORMAT: 3\ncomment\n1470000000000\n0\n0\n0\n" + title + "\nB3\n")
                    .getBytes(StandardCharsets.UTF_8));
        }
    }

    private SpectrogramMetadata cached(Document doc) {
        return SpectrogramMetadataCache.lookup(app, Collections.singletonList(doc), false).get(doc.key);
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
}
