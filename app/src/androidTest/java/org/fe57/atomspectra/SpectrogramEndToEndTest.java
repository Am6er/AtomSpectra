package org.fe57.atomspectra;

import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.net.Uri;
import android.location.Location;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inspector.WindowInspector;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.TextView;

import androidx.documentfile.provider.DocumentFile;
import androidx.test.core.app.ActivityScenario;
import androidx.test.filters.SdkSuppress;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.io.FileInputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

import static org.fe57.atomspectra.Constants.CONFIG.*;
import static org.junit.Assert.*;

/** Exercise the real picker, loader, activity, dialogs, preview and exporter through a SAF tree. */
@SdkSuppress(minSdkVersion = 29)
public class SpectrogramEndToEndTest {
    private final Instrumentation test = InstrumentationRegistry.getInstrumentation();
    private final Context app = test.getTargetContext();
    private final SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
    private final AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
    private final SpectrogramUIViewState state = SpectrogramUIViewState.instance;
    private final String prefix = "Run" + System.nanoTime();
    private static final double[] SCALE = {0, 1.5};
    private static final int ROWS = 120;
    private Map<String, ?> before;
    private DocumentFile folder;
    private ActivityScenario<AtomSpectraSpectrogram> screen;
    private AtomSpectraSpectrogram activity;
    private long start;

    @org.junit.Rule public final org.junit.rules.TestName method = new org.junit.rules.TestName();

    @Before public void setup() throws Exception {
        before = prefs.getAll();
        assertNull("Use a dedicated emulator without a working folder", PrefHelper.getWorkingDir(app, false));
        if (method.getMethodName().equals("retryFromSettingsSeparatesDamagedBackupFromVerifiedRecording")
                || method.getMethodName().equals("retryRefusesOccupiedDestinationAndSavesToANewFile")
                || method.getMethodName().equals("delayedCleanupFailureOffersRetryInAlreadyOpenSettingsAndKeepsBothRecordings")
                || method.getMethodName().equals("settingsOfferRetryOnlyAfterInFlightVerificationFails")
                || method.getMethodName().equals("recreatingSettingsDuringSlowRetryDoesNotStartAnotherBatch")
                || method.getMethodName().startsWith("retryAfterProvider"))
            assertTrue("Use a clean emulator with no queued files",
                    app.getSharedPreferences("pending-aswf", 0).getAll().isEmpty());
        Uri tree = SpectrogramTestDocuments.grant(app);
        folder = DocumentFile.fromTreeUri(app, tree);
        assertNotNull(folder);
        assertTrue(folder.isDirectory());
        data.clear();
        prefs.edit().putString(CONF_DIRECTORY_SELECTED, tree.toString())
                .putBoolean(CONF_SPG_PREVIEW_VISIBLE, false)
                .putBoolean(CONF_SPG_BACKGROUND_VISIBLE, true)
                .putInt(SpectrogramUIViewState.CHARTS, SpectrogramChartsView.DEFAULT)
                .putInt(CONF_SPG_DELTA_DURATION, 0).apply();
        state.loadFromPreferences(prefs);
        Calendar clock = Calendar.getInstance();
        clock.clear();
        clock.set(2026, Calendar.DECEMBER, 14, 10, 0, 0);
        start = clock.getTimeInMillis();
        writeRecording("First", 0, ROWS);
        screen = ActivityScenario.launch(AtomSpectraSpectrogram.class);
        screen.onActivity(a -> activity = a);
    }

    private static long[] recordingCounts(int index, int shift) {
        long[] counts = new long[1024];
        Arrays.fill(counts, index + 1 + shift);
        counts[0] = 3;
        counts[1023] = 777;
        return counts;
    }

    private void writeRecording(String name, int shift, int rows) throws Exception {
        writeRecording(name, shift, rows, i -> 0L);
    }

    private void writeRecording(String name, int shift, int rows,
                                java.util.function.IntToLongFunction elapsedPause) throws Exception {
        writeRecording(name, shift, rows, elapsedPause, i -> SCALE);
    }

    private void writeRecording(String name, int shift, int rows, java.util.function.IntToLongFunction elapsedPause,
                                java.util.function.IntFunction<double[]> calibration) throws Exception {
        File local = new File(app.getCacheDir(), prefix + name + ".aswf");
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(local.getPath(), 1024)) {
                for (int i = 0; i < rows; i++) {
                    long[] counts = recordingCounts(i, shift);
                    Location fix = new Location("gps");
                    fix.setLatitude(51.5);
                    fix.setLongitude(12.75);
                    fix.setAccuracy(3);
                    fix.setTime(start);
                    fix.setAltitude(100);
                    fix.setSpeed(2);
                    fix.setSpeedAccuracyMetersPerSecond(0.1f);
                    double[] grid = calibration.apply(i);
                    writer.write(aswf8.Spectrum.of((start + 1000L * (i + 1) + elapsedPause.applyAsLong(i)) * 10000L,
                            1000000, 1, i, 255, counts, grid, AswfRowMapper.fields(counts, 1, grid,
                                    SensitivityProfile.NANO8, fix, 1013.25f, i % 30)));
                }
                writer.complete();
            }
            DocumentFile doc = folder.createFile("application/octet-stream", prefix + name + ".aswf");
            assertNotNull(doc);
            try (FileInputStream in = new FileInputStream(local);
                 OutputStream out = app.getContentResolver().openOutputStream(doc.getUri())) {
                byte[] bytes = new byte[16384];
                for (int n; (n = in.read(bytes)) > 0;) out.write(bytes, 0, n);
            }
            assertEquals(local.length(), doc.length());
        } finally {
            local.delete();
        }
    }

    @After public void cleanup() {
        try {
            if (screen != null) screen.close();
        } finally {
            if (folder != null) restoreFixture();
        }
    }

    private void restoreFixture() {
        data.clear();
        SharedPreferences.Editor restore = prefs.edit();
        for (String key : new String[]{CONF_DIRECTORY_SELECTED, CONF_SPG_PREVIEW_VISIBLE,
                CONF_SPG_BACKGROUND_VISIBLE, CONF_SPG_SBIN, CONF_SPG_CBIN_PORTRAIT,
                CONF_SPG_CBIN_LANDSCAPE, SpectrogramUIViewState.AUTO_RANGE,
                CONF_MAP_TILE_PROVIDER, CONF_SPG_MIDNIGHT_RESET, CONF_SPG_COMPACT_GAPS, CONF_SPG_DELTA_DURATION, SpectrogramMemory.KEY,
                SpectrogramName.PREFERENCE, SpectrogramRecorder.EARLY_SYNC, SpectrogramUIViewState.HIDE_LAST,
                "spg_group_bursts", "spg_burst_gap_seconds", "spg-preview-bars", "spg-preview-smooth",
                "spg-split", "spg-split-wide",
                SpectrogramUIViewState.CHARTS, SpectrogramUIViewState.CHARTS_FROM_ZERO,
                SpectrogramUIViewState.VISIBLE_CHANNELS, CONF_SPG_PALETTE, CONF_SPG_SCALE}) {
            Object value = before.get(key);
            if (value == null) restore.remove(key);
            else if (value instanceof Boolean) restore.putBoolean(key, (Boolean) value);
            else if (value instanceof Integer) restore.putInt(key, (Integer) value);
            else if (value instanceof Float) restore.putFloat(key, (Float) value);
            else restore.putString(key, (String) value);
        }
        assertTrue(restore.commit());
        SpectrogramMemory.configure(app);
        state.loadFromPreferences(prefs);
        for (DocumentFile item : folder.listFiles())
            if (item.getName().startsWith(prefix)) assertTrue(item.delete());
    }

    private void waitFor(String what, BooleanSupplier condition) {
        AtomicBoolean ready = new AtomicBoolean();
        waitOnWorker(what, () -> {
            test.runOnMainSync(() -> ready.set(condition.getAsBoolean()));
            return ready.get();
        });
    }

    private void waitOnWorker(String what, BooleanSupplier condition) {
        long end = SystemClock.uptimeMillis() + 12000;
        do {
            if (condition.getAsBoolean()) return;
            SystemClock.sleep(30);
        } while (SystemClock.uptimeMillis() < end);
        fail("Timeout waiting for " + what);
    }

    private AtomSpectraSpectrogramView plot() { return activity.findViewById(R.id.viewSpectrogram); }

    private void recreate() {
        screen.recreate();
        screen.onActivity(a -> activity = a);
    }

    private void rotate() {
        boolean portrait = activity.getResources().getConfiguration().orientation == Configuration.ORIENTATION_PORTRAIT;
        screen.onActivity(a -> a.setRequestedOrientation(portrait ? ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                : ActivityInfo.SCREEN_ORIENTATION_PORTRAIT));
        waitFor("orientation change", () -> activity.isDestroyed());
        screen.onActivity(a -> {
            activity = a;
            assertEquals(portrait ? Configuration.ORIENTATION_LANDSCAPE : Configuration.ORIENTATION_PORTRAIT,
                    a.getResources().getConfiguration().orientation);
        });
    }

    private static void collect(View view, List<View> out) {
        if (!view.isShown() || view.getWidth() == 0) return;
        out.add(view);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) collect(group.getChildAt(i), out);
        }
    }

    private List<View> window() {
        List<View> result = new ArrayList<>();
        for (View root : WindowInspector.getGlobalWindowViews())
            if (root.hasWindowFocus()) collect(root, result);
        return result;
    }

    private void use(String what, Predicate<View> match, java.util.function.Consumer<View> action) {
        waitFor(what, () -> {
            for (View v : window()) if (v.isEnabled() && match.test(v)) {
                action.accept(v);
                return true;
            }
            return false;
        });
    }

    private void click(View v) {
        v.requestRectangleOnScreen(new Rect(0, 0, v.getWidth(), v.getHeight()), true);
        while (!v.isClickable() && v.getParent() instanceof View) {
            if (v.getParent() instanceof ListView) {
                ListView list = (ListView) v.getParent();
                int index = list.getPositionForView(v);
                assertTrue(list.performItemClick(v, index, list.getItemIdAtPosition(index)));
                return;
            }
            v = (View) v.getParent();
        }
        assertTrue(v.getGlobalVisibleRect(new Rect()));
        if (v instanceof android.widget.CompoundButton) {
            android.widget.CompoundButton choice = (android.widget.CompoundButton) v;
            boolean previous = choice.isChecked();
            choice.performClick(); // A checked-change listener alone does not consume performClick.
            assertNotEquals(previous, choice.isChecked());
        } else assertTrue(v.performClick());
    }

    private void button(int id) {
        use(app.getResources().getResourceEntryName(id), v -> v.getId() == id, this::click);
    }

    private void label(int string) {
        text(activity.getString(string));
    }

    private void text(String text) {
        use(text, v -> v instanceof TextView && text.contentEquals(((TextView) v).getText()), this::click);
    }

    private void fields(int count, java.util.function.Consumer<List<EditText>> action) {
        waitFor(count + " editable fields", () -> {
            List<EditText> inputs = new ArrayList<>();
            for (View v : window()) if (v instanceof EditText) inputs.add((EditText) v);
            if (inputs.size() != count) return false;
            action.accept(inputs);
            return true;
        });
    }

    private void input(String first, String last) {
        fields(2, edits -> {
            edits.get(0).setText(first);
            edits.get(1).setText(last);
        });
    }

    private void open(String name) throws Exception { open(name, ROWS); }

    private void open(String name, int rows) throws Exception {
        SpectrogramArchive previous = data.archive();
        button(R.id.spgOpen);
        use("search", v -> v.getId() == R.id.pickerSearch, v -> ((EditText) v).setText(prefix + name));
        use("matching recording", v -> v.getId() == R.id.pickerTitle &&
                ((TextView) v).getText().toString().contains(prefix + name), this::click);
        button(R.id.pickerOpen);
        waitFor("rendered archive " + name, () -> {
            AtomSpectraSpectrogramData.Snapshot page = plot().getSnapshot();
            return page != null && page.source != null && page.source != previous &&
                    page.source == data.archive() && page.totalRows() == rows && page.rowCount() > 0;
        });
        waitFor("verification", () -> data.archive().progress < 0);
        data.archive().awaitVerified(new CancellationToken());
        assertTrue(data.archive().tail().owned);
    }

    private void submitInterval(boolean bg, String from, String to) {
        int control = bg ? R.id.spgBackground : R.id.spgSelect;
        use("range options", v -> v.getId() == control, v -> assertTrue(v.performLongClick()));
        label(R.string.spg_range);
        input(from, to);
        label(R.string.water_apply);
    }

    private void select(boolean bg, String from, String to, int first, int last) {
        submitInterval(bg, from, to);
        waitFor("original range " + first + ".." + last, () -> plot().regionEdge(bg, true) == first
                && plot().regionEdge(bg, false) == last && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
    }

    private void assertFile(String name, int first, int stop) throws Exception {
        assertFile(name, first, stop, 0L);
    }

    private void assertFile(String name, int first, int stop, long elapsedPause) throws Exception {
        DocumentFile file = folder.findFile(name + ".txt");
        assertNotNull(name, file);
        SpectrumFileAS reader = new SpectrumFileAS();
        reader.loadSpectrum(file.getUri(), app);
        assertEquals(1, reader.spectrumCount());
        Spectrum saved = reader.getSpectrum(0);
        long[] expected = new long[1024];
        Arrays.fill(expected, (long)(stop - first) * (first + 1 + stop) / 2);
        expected[0] = 3L * (stop - first);
        expected[1023] = 777L * (stop - first);
        assertArrayEquals(expected, saved.getDataArray());
        assertArrayEquals(SCALE, saved.getSpectrumCalibration().getCoeffArray(), 0);
        assertEquals(stop - first, saved.getSpectrumTime(), 1.e-9);
        assertEquals(start + stop * 1000L + elapsedPause, saved.getSpectrumDate());
        assertEquals(name, saved.getSuffix());
    }

    private java.util.Set<File> stagingFiles() {
        File dir = new File(app.getFilesDir(), "spectrogram-import");
        File[] files = dir.listFiles((d, n) -> n.startsWith("view-") && n.endsWith(".bin"));
        assertNotNull(files);
        return new java.util.HashSet<>(Arrays.asList(files));
    }

    private void delayedRead(boolean close, boolean cancel) throws Exception {
        open("First");
        select(false, "10:00:20", "10:00:40", 20, 39);
        SpectrogramArchive previous = data.archive();
        File original = previous.tail().file;
        writeRecording("Delayed", 500, 33);
        button(R.id.spgOpen);
        chooseFile("Delayed");
        // Listing finishes before background metadata reads. Only block the subsequent copy.
        use("finished reading SAF headers", v -> v.getId() == R.id.pickerOpen
                && !v.getRootView().findViewById(R.id.pickerLoading).isShown(), v -> {});
        java.util.Set<File> before = stagingFiles();
        assertTrue(before.contains(original));
        DocumentFile gate = folder.createFile("text/plain", prefix + "Hold.txt");
        assertNotNull(gate);
        File pending;
        try {
            button(R.id.pickerOpen);
            waitOnWorker("SAF provider blocked in openDocument", () -> gate.length() == 1);
            if (!close && !cancel) {
                Uri requested = folder.findFile(prefix + "Delayed.aswf").getUri();
                java.lang.reflect.Field picker = AtomSpectraSpectrogram.class.getDeclaredField("picker");
                java.lang.reflect.Field loader = AtomSpectraSpectrogram.class.getDeclaredField("loader");
                java.lang.reflect.Field callback = SpectrogramPicker.class.getDeclaredField("callback");
                picker.setAccessible(true);
                loader.setAccessible(true);
                callback.setAccessible(true);
                screen.onActivity(a -> {
                    try {
                        Object owner = picker.get(a), pendingCopy = loader.get(a);
                        assertNotNull(pendingCopy);
                        assertTrue(a.findViewById(R.id.spgOpen).performClick());
                        assertSame(owner, picker.get(a));
                        // Replay the original picker result while the first copy is still blocked.
                        ((SpectrogramPicker.Callback) callback.get(owner)).open(java.util.Collections.singletonList(requested));
                        assertSame(pendingCopy, loader.get(a));
                    } catch (IllegalAccessException error) { throw new AssertionError(error); }
                });
            }
            java.util.Set<File> added = stagingFiles();
            added.removeAll(before);
            assertEquals(1, added.size());
            pending = added.iterator().next();
            assertEquals(0, pending.length());
            assertSame(previous, data.archive());
            if (close) {
                screen.close();
                screen = null;
                assertTrue(activity.isDestroyed());
            } else {
                rotate();
                use("restored copy progress", v -> v instanceof TextView &&
                        activity.getString(R.string.spectrogram_loading_dialog_title)
                                .contentEquals(((TextView) v).getText()), v -> {});
                if (cancel) label(android.R.string.cancel);
                assertSame(previous, data.archive());
                assertEquals(20, plot().sliceFirst());
                assertEquals(39, plot().sliceLast());
            }
        } finally { assertTrue(gate.delete()); }
        if (close || cancel) {
            waitOnWorker("discard abandoned copy", () -> !pending.exists());
            test.waitForIdleSync();
            assertSame(previous, data.archive());
            assertEquals(before, stagingFiles());
            assertTrue(original.isFile());
            if (close) {
                screen = ActivityScenario.launch(AtomSpectraSpectrogram.class);
                screen.onActivity(a -> activity = a);
            }
            waitFor("previous selection after cancellation", () -> activity.hasWindowFocus()
                    && plot().getSnapshot().source == previous && plot().sliceFirst() == 20 && plot().sliceLast() == 39);
            open("Delayed", 33);
        } else {
            waitFor("same copy attached to new screen", () -> activity.hasWindowFocus() && data.archive() != null
                    && data.archive() != previous && plot().getSnapshot().source == data.archive()
                    && plot().getSnapshot().totalRows() == 33);
            assertEquals(pending, data.archive().tail().file);
        }
        assertFalse(state.fgSelected);
        assertEquals(501, data.takeSnapshot().averageSpectrum(0, 0, 0, 0)[1], 0);
        waitOnWorker("old copy released", () -> !original.exists());
        assertTrue(folder.findFile(prefix + "Delayed.aswf").isFile());
        assertTrue(folder.findFile(prefix + "First.aswf").isFile());
    }

    @Test public void missingSafDescriptorKeepsOpenSliceUntilTheSameDocumentCanBeRead() throws Exception {
        open("First");
        select(false, "10:00:20", "10:00:40", 20, 39);
        SpectrogramArchive previous = data.archive();
        java.util.Set<File> before = stagingFiles();
        writeRecording("NullHandle", 300, 41);
        DocumentFile target = folder.findFile(prefix + "NullHandle.aswf");
        assertNotNull(target);
        DocumentFile offline = folder.createFile("text/plain", prefix + "Offline.txt");
        assertNotNull(offline);
        try {
            button(R.id.spgOpen);
            chooseFile("NullHandle");
            expectToast(app.getString(R.string.spectrogram_load_error, target.getUri().toString()),
                    () -> button(R.id.pickerOpen));
            waitFor("original slice still exportable", () -> activity.hasWindowFocus()
                    && plot().getSnapshot().source == previous && plot().sliceFirst() == 20 && plot().sliceLast() == 39
                    && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
            assertEquals(before, stagingFiles());
            assertTrue(target.exists());
        } finally { assertTrue(offline.delete()); }
        open("NullHandle", 41);
        assertEquals(301, data.takeSnapshot().averageSpectrum(0, 0, 0, 0)[1], 0);
        assertFalse(state.fgSelected);
    }

    @Test public void multiSafReadFailureRollsBackCopiesAndReopensBothFiles() throws Exception {
        open("First");
        select(false, "10:00:20", "10:00:40", 20, 39);
        SpectrogramArchive previous = data.archive();
        File original = previous.tail().file;
        java.util.Set<File> before = stagingFiles();
        writeRecording("BatchGood", 500, 33);
        writeRecording("NullHandle", 300, 41, i -> 60_000L);
        DocumentFile bad = folder.findFile(prefix + "NullHandle.aswf");
        assertNotNull(bad);
        DocumentFile offline = folder.createFile("text/plain", prefix + "Offline.txt");
        assertNotNull(offline);
        try {
            button(R.id.spgOpen);
            use("batch filter", v -> v.getId() == R.id.pickerSearch,
                    v -> ((EditText) v).setText(prefix + "BatchGood"));
            chooseFile("BatchGood");
            use("second batch filter", v -> v.getId() == R.id.pickerSearch,
                    v -> ((EditText) v).setText(prefix + "NullHandle"));
            chooseFile("NullHandle");
            waitFor("both batch files selected", () -> window().stream().anyMatch(v ->
                    v.getId() == R.id.pickerOpen && v.isEnabled()
                            && activity.getString(R.string.spg_picker_open, 2).contentEquals(((TextView) v).getText())));
            expectToast(app.getString(R.string.spectrogram_load_error, bad.getUri().toString()),
                    () -> button(R.id.pickerOpen));
            waitFor("whole failing batch rolled back to old slice", () -> activity.hasWindowFocus()
                    && plot().getSnapshot().source == previous && plot().sliceFirst() == 20 && plot().sliceLast() == 39
                    && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
            assertSame(previous, data.archive());
            waitOnWorker("failed batch released every staged copy", () -> stagingFiles().equals(before));
            assertTrue(original.isFile());
            assertTrue(folder.findFile(prefix + "BatchGood.aswf").isFile());
            assertTrue(bad.isFile());
            button(R.id.buttonExportSpectrum);
            fields(1, edits -> edits.get(0).setText(prefix + "AfterFailure"));
            label(R.string.spg_save);
            waitFor("old window still exports", () -> activity.hasWindowFocus()
                    && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
            assertFile(prefix + "AfterFailure", 20, 40);
        } finally {
            if (offline.exists()) assertTrue(offline.delete());
        }
        assertNull(folder.findFile(prefix + "Offline.txt"));
        button(R.id.spgOpen);
        use("reopen batch filter", v -> v.getId() == R.id.pickerSearch,
                v -> ((EditText) v).setText(prefix + "BatchGood"));
        chooseFile("BatchGood");
        use("reopen second filter", v -> v.getId() == R.id.pickerSearch,
                v -> ((EditText) v).setText(prefix + "NullHandle"));
        chooseFile("NullHandle");
        button(R.id.pickerOpen);
        waitFor("both previously selected files reopened", () -> activity.hasWindowFocus()
                && data.archive() != null && data.archive() != previous && data.archive().total == 74
                && plot().getSnapshot().source == data.archive() && plot().getSnapshot().totalRows() == 74);
        List<SpectrogramArchive.Part> parts = data.archive().snapshot();
        assertEquals(2, parts.size());
        java.util.Set<File> active = new java.util.HashSet<>();
        for (int i = 0; i < 2; i++) {
            File file = parts.get(i).file;
            active.add(file);
            try (aswf8.AswfReader reader = aswf8.AswfReader.open(file.getPath())) {
                assertEquals(i == 0 ? 33 : 41, reader.rowCount());
                assertEquals(i == 0 ? 501 : 301, reader.readRow(0).counts[10]);
                assertEquals(i == 0 ? 533 : 341, reader.readRow(i == 0 ? 32 : 40).counts[10]);
            }
        }
        waitOnWorker("old copy replaced without extra staging", () -> !original.exists() && stagingFiles().equals(active));
        assertTrue(folder.findFile(prefix + "BatchGood.aswf").isFile());
        assertTrue(bad.isFile());
    }

    @Test public void delayedSafCopyContinuesAfterRotationAndUsesExactlyOneStagingFile() throws Exception {
        delayedRead(false, false);
    }

    @Test public void cancellingDelayedSafCopyAfterRotationPreservesTheSliceAndAllowsRetry() throws Exception {
        delayedRead(false, true);
    }

    @Test public void closingActivityDuringSafCopyDiscardsOnlyThePendingFileAndAllowsReopening() throws Exception {
        delayedRead(true, false);
    }

    @Test public void pickerToTwoNativeSpectraWithRotationAndInvalidName() throws Exception {
        open("First");
        select(false, "10:00:20.125", "10:00:40", 20, 39);
        select(true, "10:00:02", "10:00:07", 2, 6);
        rotate();
        waitFor("both spectra after rotation", () -> {
            AtomSpectraSpectrogramPreviewView preview = activity.findViewById(R.id.viewSpectrogramPreview);
            return preview.isShown() && preview.canCombine() && preview.getHeight() > 0;
        });
        screen.onActivity(a -> {
            AtomSpectraSpectrogramPreviewView preview = a.findViewById(R.id.viewSpectrogramPreview);
            assertTrue(preview.performClick());
            List<String> labels = new ArrayList<>();
            preview.draw(new Canvas() {
                @Override public void drawText(String value, float x, float y, Paint paint) { labels.add(value); }
            });
            String pair = a.getString(R.string.water_values, AtomSpectraSpectrogramPreviewView.formatTick(30.5),
                    AtomSpectraSpectrogramPreviewView.formatTick(5));
            assertTrue(labels.toString(), labels.stream().anyMatch(value -> value.contains(pair)));
        });
        button(R.id.buttonExportSpectrum);
        for (String invalid : new String[]{".txt", ".", ".."}) {
            fields(1, inputs -> inputs.get(0).setText(invalid));
            label(R.string.spg_save);
            fields(1, inputs -> {
                assertEquals(invalid, inputs.get(0).getText().toString());
                assertEquals(app.getString(R.string.spectrogram_spectrum_export_name_empty_error),
                        String.valueOf(inputs.get(0).getError()));
            });
        }
        fields(1, inputs -> inputs.get(0).setText(prefix + ".txt"));
        use("background checkbox", v -> v instanceof CheckBox, v -> {
            assertTrue(((CheckBox) v).isChecked());
            click(v);
        });
        rotate();
        fields(1, inputs -> assertEquals(prefix + ".txt", inputs.get(0).getText().toString()));
        use("restored checkbox", v -> v instanceof CheckBox, v -> {
            assertFalse(((CheckBox) v).isChecked());
            click(v);
        });
        label(R.string.spg_save);
        waitFor("export completion", () -> activity.hasWindowFocus()
                && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        assertFile(prefix, 20, 40);
        assertFile(prefix + "-bg", 2, 7);
    }

    @Test public void hiddenBackgroundRangeEditRestoresPairPreviewAndExactSums() throws Exception {
        open("First");
        select(false, "10:00:20", "10:00:40", 20, 39);
        select(true, "10:00:02", "10:00:07", 2, 6);
        waitFor("combined preview before hiding", () -> {
            AtomSpectraSpectrogramPreviewView preview = activity.findViewById(R.id.viewSpectrogramPreview);
            return preview.isShown() && preview.canCombine() && preview.getHeight() > 0;
        });
        option(R.id.action_spectrogram_show_background);
        waitFor("hidden background leaves only the signal preview", () -> !state.backgroundVisible
                && state.bgSelected && !prefs.getBoolean(CONF_SPG_BACKGROUND_VISIBLE, true)
                && plot().regionEdge(true, true) < 0
                && !((AtomSpectraSpectrogramPreviewView) activity.findViewById(R.id.viewSpectrogramPreview)).canCombine());
        button(R.id.spgBackground);
        label(R.string.spg_range);
        input("10:00:18", "10:00:08");
        label(R.string.water_apply);
        String orderError = activity.getString(R.string.time_order);
        use("reversed hidden edit rejected", v -> v instanceof TextView
                && orderError.contentEquals(((TextView) v).getText()), v -> {});
        screen.onActivity(a -> {
            assertFalse(state.backgroundVisible);
            assertFalse(prefs.getBoolean(CONF_SPG_BACKGROUND_VISIBLE, true));
            assertTrue(state.bgSelected && state.fgSelected);
            assertEquals(2, plot().getSnapshot().globalRow(state.bgLeftBound));
            assertEquals(6, plot().getSnapshot().globalRow(state.bgRightBound));
            assertFalse(((AtomSpectraSpectrogramPreviewView) a.findViewById(
                    R.id.viewSpectrogramPreview)).canCombine());
        });
        input("10:00:08", "10:00:18");
        label(R.string.water_apply);
        waitFor("editing hidden background restores both regions", () -> state.backgroundVisible
                && state.bgSelected && state.fgSelected
                && prefs.getBoolean(CONF_SPG_BACKGROUND_VISIBLE, false)
                && plot().regionEdge(true, true) == 8 && plot().regionEdge(true, false) == 17
                && plot().sliceFirst() == 20 && plot().sliceLast() == 39
                && ((AtomSpectraSpectrogramPreviewView) activity.findViewById(R.id.viewSpectrogramPreview)).canCombine()
                && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        rotate();
        waitFor("edited background and combined preview after rotation", () -> plot().regionEdge(true, true) == 8
                && plot().regionEdge(true, false) == 17 && plot().sliceFirst() == 20 && plot().sliceLast() == 39
                && ((AtomSpectraSpectrogramPreviewView) activity.findViewById(R.id.viewSpectrogramPreview)).canCombine()
                && ((AtomSpectraSpectrogramPreviewView) activity.findViewById(R.id.viewSpectrogramPreview)).getHeight() > 0);
        screen.onActivity(a -> {
            AtomSpectraSpectrogramPreviewView preview = a.findViewById(R.id.viewSpectrogramPreview);
            assertTrue(preview.performClick());
            List<String> labels = new ArrayList<>();
            preview.draw(new Canvas() {
                @Override public void drawText(String value, float x, float y, Paint paint) { labels.add(value); }
            });
            String pair = a.getString(R.string.water_values, AtomSpectraSpectrogramPreviewView.formatTick(30.5),
                    AtomSpectraSpectrogramPreviewView.formatTick(13.5));
            assertTrue(labels.toString(), labels.stream().anyMatch(value -> value.contains(pair)));
        });
        String name = prefix + "HiddenEdited";
        button(R.id.buttonExportSpectrum);
        fields(1, edits -> edits.get(0).setText(name));
        use("include restored background", v -> v instanceof CheckBox, v -> assertTrue(((CheckBox) v).isChecked()));
        label(R.string.spg_save);
        waitFor("restored pair exported", () -> activity.hasWindowFocus()
                && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        assertFile(name, 20, 40);
        assertFile(name + "-bg", 8, 18);
    }

    @Test public void replacingThenClosingResetsBothHandlesAndKeepsSourceFiles() throws Exception {
        writeRecording("Second", 50, ROWS);
        open("First");
        select(false, "10:00", "10:01", 0, 59);
        select(true, "10:01", "10:02", 60, 119);
        open("Second");
        screen.onActivity(a -> {
            assertFalse(state.bgSelected || state.fgSelected);
            assertEquals(-1, plot().sliceFirst());
            assertEquals(-1, plot().regionEdge(true, false));
            assertFalse(a.findViewById(R.id.buttonExportSpectrum).isShown());
        });
        button(R.id.spgMore);
        label(R.string.smenu_close);
        recreate();
        label(R.string.smenu_confirm);
        button(R.id.pickerCancel);
        assertNull(data.archive());
        assertNotNull(folder.findFile(prefix + "First.aswf"));
        assertNotNull(folder.findFile(prefix + "Second.aswf"));
    }

    @Test public void fullIntervalResolvedWhileStoppedAppliesOnReturn() throws Exception {
        open("First");
        button(R.id.spgLocation);
        input("10:00:10", "10:00:30");
        label(android.R.string.ok);
        waitFor("partial window", () -> activity.hasWindowFocus()
                && state.intervalLines == 20 && !state.fitTime);
        AtomSpectraSpectrogramData.Snapshot page = plot().getSnapshot();
        assertEquals(ROWS, page.rowCount());
        assertEquals(1, page.stride());
        button(R.id.spgLocation);
        input("10:00:00", "10:02:00");
        java.lang.reflect.Field field = SpectrogramIntervals.class.getDeclaredField("worker");
        field.setAccessible(true);
        java.util.concurrent.ExecutorService worker =
                (java.util.concurrent.ExecutorService) field.get(activity.intervals);
        CountDownLatch release = new CountDownLatch(1);
        java.util.concurrent.Future<?> gate = worker.submit(() -> {
            assertTrue(release.await(20, TimeUnit.SECONDS));
            return null;
        });
        try {
            label(android.R.string.ok);
            screen.moveToState(androidx.lifecycle.Lifecycle.State.CREATED);
            assertFalse(state.fitTime);
        } finally {
            release.countDown();
        }
        gate.get(5, TimeUnit.SECONDS);
        worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
        test.waitForIdleSync();
        assertTrue("The whole file was requested before leaving", state.fitTime);
        assertEquals(0, state.intervalLines);
        screen.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED);
        waitFor("whole file on return", () -> activity.hasWindowFocus()
                && plot().getSnapshot().source == page.source
                && page.globalRow(plot().getVisibleStartRow()) == 0
                && page.globalRow(plot().getVisibleEndRow()) == ROWS - 1);
    }


    @Test public void timeWindowAcrossCalibrationChangeDropsOldEnergyRequest() throws Exception {
        writeRecording("EnergyGrid", 0, ROWS, i -> 0L, i -> i < 60 ? SCALE : new double[]{0, 3});
        open("EnergyGrid");
        button(R.id.spgLocation);
        input("10:00:10", "10:00:30");
        label(android.R.string.ok);
        waitFor("first calibration", () -> activity.hasWindowFocus() && state.intervalLines == 20
                && Arrays.equals(SCALE, plot().visibleCalibration()));
        button(R.id.spgMore);
        label(R.string.smenu_energy);
        input("2000", "2200");
        label(android.R.string.ok);
        use("outside first calibration", v -> v instanceof TextView &&
                activity.getString(R.string.energy_outside).contentEquals(((TextView) v).getText()), v -> {});
        input("101.25", "325.75");
        label(android.R.string.ok);
        waitFor("first request", () -> activity.hasWindowFocus() && state.energyRequest != null);
        button(R.id.spgLocation);
        input("10:01:10", "10:01:30");
        label(android.R.string.ok);
        waitFor("second calibration", () -> activity.hasWindowFocus()
                && plot().getSnapshot().globalRow(plot().getVisibleEndRow()) == 89
                && Arrays.equals(new double[]{0, 3}, plot().visibleCalibration()));
        button(R.id.spgMore);
        label(R.string.smenu_energy);
        fields(2, edits -> {
            assertNull(state.energyRequest);
            java.text.DecimalFormat fmt = new java.text.DecimalFormat("0.##");
            assertEquals(fmt.format(plot().visibleEnergyMin()), edits.get(0).getText().toString());
            assertEquals(fmt.format(plot().visibleEnergyMax()), edits.get(1).getText().toString());
        });
        input("2000", "2200");
        label(android.R.string.ok);
        waitFor("accepted on second grid", () -> activity.hasWindowFocus()
                && state.energyRequest != null && state.energyRequest.low == 2000
                && state.energyRequest.high == 2200 && plot().visibleEnergyMin() <= 2000
                && plot().visibleEnergyMax() >= 2200);
    }

    // All contacts stay still. The first finger leaves while the third is down,
    // so Android renumbers the indices but preserves the two remaining IDs.
    private void replaceStationaryFinger(View target, boolean horizontal) {
        replaceStationaryFinger(target, horizontal, true);
    }

    private void replaceStationaryFinger(View target, boolean horizontal, boolean overlap) {
        long t = SystemClock.uptimeMillis();
        int[] actions = {MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN | 256,
                overlap ? MotionEvent.ACTION_POINTER_DOWN | 512 : MotionEvent.ACTION_POINTER_UP,
                overlap ? MotionEvent.ACTION_POINTER_UP : MotionEvent.ACTION_POINTER_DOWN | 256,
                MotionEvent.ACTION_MOVE, MotionEvent.ACTION_POINTER_UP | 256, MotionEvent.ACTION_UP};
        int[][] active = overlap
                ? new int[][]{{0}, {0, 1}, {0, 1, 2}, {0, 1, 2}, {1, 2}, {1, 2}, {1}}
                : new int[][]{{0}, {0, 1}, {0, 1}, {1, 2}, {1, 2}, {1, 2}, {1}};
        float[] position = {.28f, .34f, .78f};
        for (int step = 0; step < actions.length; step++) {
            int count = active[step].length;
            MotionEvent.PointerProperties[] ids = new MotionEvent.PointerProperties[count];
            MotionEvent.PointerCoords[] xy = new MotionEvent.PointerCoords[count];
            for (int i = 0; i < count; i++) {
                int finger = active[step][i];
                ids[i] = new MotionEvent.PointerProperties();
                ids[i].id = 4 + 2 * finger;
                ids[i].toolType = MotionEvent.TOOL_TYPE_FINGER;
                xy[i] = new MotionEvent.PointerCoords();
                xy[i].x = (horizontal ? position[finger] : .4f) * target.getWidth();
                xy[i].y = (horizontal ? .4f : position[finger]) * target.getHeight();
            }
            MotionEvent event = MotionEvent.obtain(t, t + step * 16L, actions[step], count, ids, xy,
                    0, 0, 1, 1, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
            try { assertTrue(target.dispatchTouchEvent(event)); } finally { event.recycle(); }
        }
    }

    private enum PinchStart { TIME_AXIS, ENERGY_AXIS, LEAVE_ENERGY_AXIS, HORIZONTAL_MOVEMENT }

    private void diagonalAxisPinch(PinchStart start) {
        boolean timeAxis = start == PinchStart.TIME_AXIS;
        boolean horizontalFirst = start == PinchStart.HORIZONTAL_MOVEMENT;
        AtomSpectraSpectrogramView view = plot();
        long down = SystemClock.uptimeMillis();
        MotionEvent.PointerProperties a = new MotionEvent.PointerProperties(), b = new MotionEvent.PointerProperties();
        a.id = 2;
        b.id = 7;
        a.toolType = b.toolType = MotionEvent.TOOL_TYPE_FINGER;
        MotionEvent.PointerCoords one = new MotionEvent.PointerCoords(), two = new MotionEvent.PointerCoords();
        int w = view.getWidth(), h = view.getHeight();
        one.x = timeAxis ? view.plotLeft() * .5f : Math.max(view.plotLeft() + 4, w * .26f);
        one.y = timeAxis ? .2f * h : horizontalFirst ? h * .72f : h - 4;
        two.x = timeAxis ? one.x : one.x + .06f * w;
        two.y = timeAxis ? .27f * h : one.y;
        int[] actions = {MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN | 256, MotionEvent.ACTION_MOVE,
                MotionEvent.ACTION_MOVE, MotionEvent.ACTION_POINTER_UP | 256, MotionEvent.ACTION_UP};
        for (int i = 0; i < actions.length; i++) {
            if (i == 1 && start == PinchStart.LEAVE_ENERGY_AXIS) one.y = two.y = h * .72f;
            if (i == 2 && horizontalFirst) two.x += w * .08f;
            if (i == 3) {
                // Deliberately move farther along the other axis. The first finger chose the scale.
                if (timeAxis) {
                    two.x = w * .85f;
                    two.y += Math.min(h * .21f, w * .35f);
                } else {
                    two.x += Math.min(w * .23f, h * .29f);
                    two.y = h * .3f;
                }
            }
            MotionEvent event = MotionEvent.obtain(down, down + 16L * i, actions[i], i == 0 || i == actions.length - 1 ? 1 : 2,
                    new MotionEvent.PointerProperties[]{a, b}, new MotionEvent.PointerCoords[]{one, two},
                    0, 0, 1, 1, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
            try { assertTrue(view.dispatchTouchEvent(event)); } finally { event.recycle(); }
        }
    }

    @Test public void diagonalPinchStartingOnAnAxisChangesOnlyThatAxisAcrossRecreation() throws Exception {
        open("First");
        waitFor("fitted plot", () -> state.fitTime && state.fitChannels && plot().getHeight() > 0);
        screen.onActivity(a -> diagonalAxisPinch(PinchStart.ENERGY_AXIS));
        waitFor("energy axis locked", () -> !state.fitChannels && !plot().snappingChannels());
        assertTrue(state.fitTime);
        int orientation = activity.getResources().getConfiguration().orientation;
        int group = state.getCbin(orientation);
        int offset = state.horizontalOffsetPx;
        screen.onActivity(a -> diagonalAxisPinch(PinchStart.TIME_AXIS));
        waitFor("time axis locked", () -> !state.fitTime && state.intervalLines > 0 && state.intervalLines < ROWS);
        int lines = state.intervalLines;
        assertFalse(state.fitChannels);
        assertEquals(group, state.getCbin(orientation));
        assertEquals(offset, state.horizontalOffsetPx);
        recreate();
        waitFor("independent zooms restored", () -> !state.fitTime && !state.fitChannels
                && plot().getSnapshot().totalRows() == ROWS && state.intervalLines == lines);
        assertEquals(group, state.getCbin(orientation));
        assertEquals(offset, state.horizontalOffsetPx);
    }

    @Test public void smallHorizontalPinchSnapsBackWithoutLosingRequestedEnergyOrSelection() throws Exception {
        open("First");
        select(false, "10:00:20", "10:00:40", 20, 39);
        button(R.id.spgMore);
        label(R.string.smenu_energy);
        input("101.25", "140.75");
        label(android.R.string.ok);
        waitFor("one channel per column", () -> state.energyRequest != null && !state.fitChannels
                && state.getCbin(activity.getResources().getConfiguration().orientation) == 1
                && plot().getVisibleStartChannel() > 0);
        int offset = state.horizontalOffsetPx;
        screen.onActivity(a -> {
            SpectrogramZoomTest.startPinch(plot(), true, false, .125f, .16f, .4f, .4f, () -> {}).run();
            plot().draw(new Canvas());
        });
        waitFor("settled channel group", () -> !plot().snappingChannels());
        awaitNavigationFrame(navigationWorker());
        screen.onActivity(a -> {
            assertNotNull(state.energyRequest);
            assertEquals(101.25, state.energyRequest.low, 0);
            assertEquals(140.75, state.energyRequest.high, 0);
            assertEquals(offset, state.horizontalOffsetPx);
            assertEquals(20, plot().sliceFirst());
            assertEquals(39, plot().sliceLast());
            SpectrogramZoomTest.startPinch(plot(), true, false, .04f, .19f, .4f, .4f, () -> {}).run();
        });
        waitFor("next pinch really changes grouping", () -> state.energyRequest == null
                && (state.fitChannels || state.getCbin(activity.getResources().getConfiguration().orientation) > 1));
        assertEquals(20, plot().sliceFirst());
        assertEquals(39, plot().sliceLast());
    }

    @Test public void stationaryFingerReplacementCannotZoomTimeOrChannelsAndNextPinchStillWorks() throws Exception {
        open("First");
        waitFor("initial fit", () -> state.fitTime && state.fitChannels
                && plot().getSnapshot().globalRow(plot().getVisibleEndRow()) == ROWS - 1);
        screen.onActivity(a -> {
            replaceStationaryFinger(plot(), false);
            assertTrue("switching stationary contacts changed time scale", state.fitTime);
            assertEquals(0, state.intervalLines);
            assertEquals(0, plot().getSnapshot().globalRow(plot().getVisibleStartRow()));
            assertEquals(ROWS - 1, plot().getSnapshot().globalRow(plot().getVisibleEndRow()));
            replaceStationaryFinger(plot(), true);
            assertFalse("switching stationary contacts started a channel animation", plot().snappingChannels());
            assertTrue(state.fitChannels);
        });
        screen.onActivity(a -> SpectrogramZoomTest.startPinch(plot(), false, true,
                .07f, .23f, .42f, .42f, () -> {}).run());
        waitFor("new gesture zooms normally", () -> !state.fitTime && state.intervalLines > 0
                && state.intervalLines < ROWS && state.fitChannels);
        int lines = state.intervalLines;
        recreate();
        waitFor("only intentional zoom survives recreation", () -> state.fitChannels && !state.fitTime
                && state.intervalLines == lines && plot().getSnapshot().totalRows() == ROWS);
    }

    private void replaceNumericFields(String low, String high) {
        fields(2, edits -> {
            // Editable.replace goes through the same Android filters as an IME commit or paste.
            for (int i = 0; i < edits.size(); i++) {
                android.text.Editable text = edits.get(i).getText();
                text.replace(0, text.length(), i == 0 ? low : high);
            }
        });
    }

    @Test public void energyNoteReportsOnlyTheDisplayedUpperBoundChangingAfterChannelRounding() throws Exception {
        writeRecording("EnergyUpper", 0, ROWS, i -> 0L, i -> new double[]{0, 1});
        open("EnergyUpper");
        button(R.id.spgMore);
        label(R.string.smenu_energy);
        input("0", "33.5");
        label(android.R.string.ok);
        waitFor("rounded upper channel", () -> activity.hasWindowFocus()
                && state.energyRequest != null && state.energyRequest.high == 33.5
                && plot().visibleEnergyMin() == 0 && plot().visibleEnergyMax() >= 34);
        button(R.id.spgMore);
        label(R.string.smenu_energy);
        fields(2, edits -> {
            assertEquals("0", edits.get(0).getText().toString());
            assertEquals("33.5", edits.get(1).getText().toString());
            java.text.DecimalFormat format = new java.text.DecimalFormat("0.##");
            String actual = activity.getString(R.string.energy_actual, format.format(0),
                    format.format(plot().visibleEnergyMax()));
            assertTrue(actual, window().stream().anyMatch(v -> v instanceof TextView
                    && actual.contentEquals(((TextView) v).getText())));
        });
        label(android.R.string.cancel);
        waitFor("unchanged energy interval", () -> activity.hasWindowFocus()
                && state.energyRequest.low == 0 && state.energyRequest.high == 33.5);
    }

    @Test public void roundedEnergyFieldsKeepUntouchedBoundsExact() throws Exception {
        double low = -5.64597364938, high = 3284.5215849853525;
        writeRecording("PreciseGrid", 0, ROWS, i -> 0L, i -> new double[]{low, (high - low) / 1023});
        open("PreciseGrid");
        button(R.id.spgMore);
        label(R.string.smenu_energy);
        fields(2, edits -> {
            assertEquals("-5.65", edits.get(0).getText().toString());
            assertEquals("3284.52", edits.get(1).getText().toString());
        });
        label(android.R.string.ok);
        waitFor("exact limits", () -> activity.hasWindowFocus() && state.energyRequest != null);
        assertEquals(low, state.energyRequest.low, 1e-10);
        assertEquals(high, state.energyRequest.high, 1e-10);
        button(R.id.spgMore);
        label(R.string.smenu_energy);
        fields(2, edits -> edits.get(0).setText("101,23456"));
        label(android.R.string.ok);
        waitFor("only lower limit changed", () -> activity.hasWindowFocus()
                && state.energyRequest != null && state.energyRequest.low == 101.23456);
        assertEquals(high, state.energyRequest.high, 1e-10);
    }

    @Test public void decimalCommaInEnergyRangeKeepsTheRequestedChannelsAfterRotation() throws Exception {
        open("First");
        button(R.id.spgMore);
        label(R.string.smenu_energy);
        replaceNumericFields("10,25", "32,75");
        label(android.R.string.ok);
        waitFor("accepted energy bounds", () -> state.energyRequest != null);
        assertEquals(10.25, state.energyRequest.low, 0);
        assertEquals(32.75, state.energyRequest.high, 0);
        rotate();
        button(R.id.spgMore);
        label(R.string.smenu_energy);
        fields(2, edits -> {
            assertEquals("10.25", edits.get(0).getText().toString());
            assertEquals("32.75", edits.get(1).getText().toString());
            assertTrue(plot().visibleEnergyMin() <= 10.25);
            assertTrue(plot().visibleEnergyMax() >= 32.75);
        });
    }

    @Test public void decimalCommaInRateAxisPersistsExactLimitsWithoutChangingTheOtherTrace() throws Exception {
        open("First");
        for (boolean peak : new boolean[]{true, false}) {
            screen.onActivity(a -> plot().editRateAxis(peak));
            replaceNumericFields("1,25", "23,5");
            recreate();
            label(android.R.string.ok);
            waitFor("user axis", () -> (peak ? state.peakAxis : state.meanAxis) != null);
            screen.onActivity(a -> {
                assertEquals(1.25, plot().rates().axis(peak).low, 0);
                assertEquals(23.5, plot().rates().axis(peak).high, 0);
                if (peak) assertNull(state.meanAxis);
                else assertEquals(1.25, state.peakAxis.low, 0);
            });
        }
    }

    @Test public void decimalCommaInBandIncludesOnlyOriginalChannelsBetweenTheEnteredEnergies() throws Exception {
        open("First");
        button(R.id.spgMore);
        label(R.string.side_title);
        String[] names = activity.getResources().getStringArray(R.array.side_names);
        text(names[SpectrogramChartsView.DOSE]);
        text(names[SpectrogramChartsView.BAND]);
        label(R.string.water_done);
        label(R.string.spg_energy);
        replaceNumericFields("-0,5", "3,25");
        recreate();
        label(R.string.spg_band_apply);
        waitFor("custom energy band", () -> state.band.energy);
        assertEquals(-.5, state.band.low, 0);
        assertEquals(3.25, state.band.high, 0);
        waitFor("channels 0, 1, 2", () ->
                plot().getSnapshot().getSegments().get(0).chart.get(20).value(state.band) == 3 + 21 + 21);
    }

    private void replaceSingleNumber(String value) {
        fields(1, edits -> {
            android.text.Editable text = edits.get(0).getText();
            text.replace(0, text.length(), value);
            assertEquals("invalid paste must not turn into a different number", value, text.toString());
        });
    }

    @Test public void invalidPastedGroupingCannotReplaceTheCommittedStrideOrItsSlice() throws Exception {
        open("First");
        select(false, "10:00:20", "10:00:40", 20, 39);
        rowsCommand(R.string.spg_custom);
        replaceSingleNumber("4");
        label(android.R.string.ok);
        waitFor("stride four", () -> state.sbin == 4 && plot().getSnapshot().stride() == 4);
        for (String value : new String[]{"-2", "0", "1,5", "1.5", "1000001", "123456789012345"}) {
            rowsCommand(R.string.spg_custom);
            replaceSingleNumber(value);
            label(android.R.string.ok);
            waitFor("invalid grouping dismissed", () -> activity.hasWindowFocus());
            awaitNavigationFrame(navigationWorker());
            screen.onActivity(a -> {
                assertEquals(value, 4, state.sbin);
                assertEquals(value, 4, plot().getSnapshot().stride());
                assertEquals(20, plot().sliceFirst());
                assertEquals(39, plot().sliceLast());
            });
        }
        recreate();
        waitFor("committed stride after reopen", () -> state.sbin == 4 && plot().getSnapshot().stride() == 4);
    }

    @Test public void pastedNegativeRowsAndFractionsNeverSelectAChangedRange() throws Exception {
        untimed(folder, "Numbers", 301, 5, true);
        open("Numbers", 5);
        button(R.id.buttonPreviewToggle);
        replaceNumericFields("-2", "0,4");
        fields(2, edits -> {
            assertEquals("-2", edits.get(0).getText().toString());
            assertEquals("0,4", edits.get(1).getText().toString());
        });
        label(R.string.water_apply);
        fields(2, edits -> {
            for (EditText e : edits) assertEquals(activity.getString(R.string.spg_bad_range), e.getError());
            assertFalse(state.fgSelected);
        });
        replaceNumericFields("2", "4");
        label(R.string.water_apply);
        waitFor("exact corrected rows", () -> state.fgSelected && plot().sliceFirst() == 1 && plot().sliceLast() == 3);
    }

    @Test public void pastedInvalidBurstGapCannotBecomeAPositiveIntervalOrChangeSearchPreferences() throws Exception {
        prefs.edit().putBoolean("spg_group_bursts", true).putInt("spg_burst_gap_seconds", 120).apply();
        open("First");
        button(R.id.spgSearch);
        button(R.id.searchGap);
        label(R.string.search_gap_custom);
        for (String value : new String[]{"-7", "1,5", "2.5"}) {
            replaceSingleNumber(value);
            label(android.R.string.ok);
            fields(1, edits -> assertEquals(activity.getString(R.string.search_gap_invalid), edits.get(0).getError()));
            assertEquals(120, prefs.getInt("spg_burst_gap_seconds", 0));
        }
        replaceSingleNumber("17");
        label(android.R.string.ok);
        label(R.string.search_start);
        expectSearchAction(R.string.search_edit);
        assertEquals(17, prefs.getInt("spg_burst_gap_seconds", 0));
    }

    @Test public void reopeningAnEnergyBandWithoutEditsCannotIncludeTheAdjacentChannel() throws Exception {
        open("First");
        button(R.id.spgMore);
        label(R.string.side_title);
        String[] names = activity.getResources().getStringArray(R.array.side_names);
        text(names[SpectrogramChartsView.DOSE]);
        text(names[SpectrogramChartsView.BAND]);
        label(R.string.water_done);
        label(R.string.spg_energy);
        // Channels 2, 3 and 4 have energies 3, 4.5 and 6 keV. Only channel 3 is in this band.
        replaceNumericFields("3.000000001", "5.999999999");
        label(R.string.spg_band_apply);
        waitFor("one channel before reopening", () -> state.band.energy
                && plot().getSnapshot().getSegments().get(0).chart.get(20).value(state.band) == 21);
        button(R.id.spgMore);
        label(R.string.side_title);
        label(R.string.spg_band_edit_action);
        rotate();
        label(R.string.spg_band_apply);
        waitFor("unchanged band accepted", () -> activity.hasWindowFocus());
        assertEquals(3.000000001, state.band.low, 0);
        assertEquals(5.999999999, state.band.high, 0);
        waitFor("still channel 3 only", () ->
                plot().getSnapshot().getSegments().get(0).chart.get(20).value(state.band) == 21);
    }

    @Test public void malformedDecimalPasteNeverAppliesAPartialEnergyOrAxisValue() throws Exception {
        open("First");
        button(R.id.spgMore);
        label(R.string.smenu_energy);
        replaceNumericFields("1,2.3", "100keV");
        label(android.R.string.ok);
        fields(2, edits -> {
            for (EditText field : edits) assertNotNull(field.getError());
            assertNull(state.energyRequest);
        });
        replaceNumericFields(",75", "10.");
        label(android.R.string.ok);
        waitFor("corrected energy range", () -> state.energyRequest != null
                && state.energyRequest.low == .75 && state.energyRequest.high == 10);
        screen.onActivity(a -> plot().editRateAxis(false));
        for (String invalid : new String[]{"-2", "0x1.0p0", "1.5f", "1,2,3", "NaN", "1e400", "-1e-400"}) {
            replaceNumericFields(invalid, "100");
            label(android.R.string.ok);
            fields(2, edits -> {
                assertNotNull(invalid, edits.get(0).getError());
                assertNull(state.meanAxis);
            });
        }
        replaceNumericFields("0,25", "3,5.0");
        label(android.R.string.ok);
        fields(2, edits -> {
            assertNull(edits.get(0).getError());
            assertNotNull(edits.get(1).getError());
            assertNull(state.meanAxis);
        });
        label(android.R.string.cancel);
    }

    private static void commitBandInput(EditText field, boolean energy, String value) {
        assertTrue(field.requestFocus());
        android.view.inputmethod.EditorInfo info = new android.view.inputmethod.EditorInfo();
        android.view.inputmethod.InputConnection keyboard = field.onCreateInputConnection(info);
        assertNotNull(keyboard);
        assertEquals(android.text.InputType.TYPE_CLASS_NUMBER, info.inputType & android.text.InputType.TYPE_MASK_CLASS);
        int flags = android.text.InputType.TYPE_NUMBER_FLAG_SIGNED | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL;
        assertEquals(energy ? flags : 0, info.inputType & flags);
        field.selectAll();
        assertTrue(keyboard.commitText(value, 1));
        assertEquals(value, field.getText().toString());
    }

    @Test public void bandKeyboardFollowsUnitSwitchAndAcceptsLocalizedDigitsWithoutDroppingTheSign() throws Exception {
        open("First");
        button(R.id.spgMore);
        label(R.string.side_title);
        String[] names = activity.getResources().getStringArray(R.array.side_names);
        text(names[SpectrogramChartsView.DOSE]);
        text(names[SpectrogramChartsView.BAND]);
        label(R.string.water_done);
        fields(2, edits -> commitBandInput(edits.get(0), false, "-2"));
        label(R.string.spg_band_apply);
        fields(2, edits -> assertNotNull(edits.get(0).getError()));
        label(R.string.spg_energy);
        fields(2, edits -> {
            commitBandInput(edits.get(0), true, "-0,25");
            commitBandInput(edits.get(1), true, "3,25");
        });
        text(activity.getString(R.string.spg_band_channels, 1023));
        fields(2, edits -> {
            commitBandInput(edits.get(1), false, "1,5");
            assertEquals("0", edits.get(0).getText().toString());
        });
        label(R.string.spg_band_apply);
        fields(2, edits -> assertNotNull(edits.get(1).getError()));
        label(R.string.spg_energy);
        fields(2, edits -> {
            commitBandInput(edits.get(0), true, "-\u0660\u066b\u0665");
            commitBandInput(edits.get(1), true, "\u0663\u066b\u0662\u0665");
        });
        label(R.string.spg_band_apply);
        waitFor("localized band", () -> state.band.energy && state.band.low == -.5 && state.band.high == 3.25);
        button(R.id.spgMore);
        label(R.string.side_title);
        label(R.string.spg_band_edit_action);
        fields(2, edits -> {
            assertEquals("-0.5", edits.get(0).getText().toString());
            assertEquals("3.25", edits.get(1).getText().toString());
        });
        label(R.string.spg_band_apply);
        waitFor("same channels", () -> plot().getSnapshot().getSegments().get(0).chart.get(20).value(state.band) == 45);
    }

    @Test public void pastedFractionalChannelsCannotRoundToIntegersBeforeValidation() throws Exception {
        open("First");
        button(R.id.spgMore);
        label(R.string.side_title);
        String[] names = activity.getResources().getStringArray(R.array.side_names);
        text(names[SpectrogramChartsView.DOSE]);
        text(names[SpectrogramChartsView.BAND]);
        label(R.string.water_done);
        replaceNumericFields("-1e-400", "1.00000000000000001");
        label(R.string.spg_band_apply);
        waitFor("band response", () -> state.band != SpectrogramBand.FULL ||
                window().stream().anyMatch(v -> v instanceof EditText && ((EditText) v).getError() != null));
        assertSame("a fractional channel was rounded into the selected band", SpectrogramBand.FULL, state.band);
        fields(2, edits -> {
            for (EditText field : edits)
                assertEquals(activity.getString(R.string.spg_band_invalid_channels, 1023), field.getError());
        });
        replaceNumericFields("1", "2");
        label(R.string.spg_band_apply);
        waitFor("two corrected channels", () -> !state.band.energy && state.band.low == 1 && state.band.high == 2
                && plot().getSnapshot().getSegments().get(0).chart.get(20).value(state.band) == 42);
    }

    @Test public void invalidEnergyThenPreciseBoundsAndResetAcrossRecreation() throws Exception {
        open("First");
        button(R.id.spgMore);
        label(R.string.smenu_energy);
        input("200", "100");
        label(android.R.string.ok);
        use("reversed energy range", v -> v instanceof TextView &&
                activity.getString(R.string.energy_order).contentEquals(((TextView) v).getText()), v -> {});
        input("101.25", "325.75");
        recreate();
        fields(2, inputs -> {
            assertEquals("101.25", inputs.get(0).getText().toString());
            assertEquals("325.75", inputs.get(1).getText().toString());
        });
        label(android.R.string.ok);
        waitFor("energy range", () -> state.energyRequest != null && !state.fitChannels);
        button(R.id.spgMore);
        label(R.string.smenu_energy);
        fields(2, inputs -> {
            assertEquals("101.25", inputs.get(0).getText().toString());
            assertEquals("325.75", inputs.get(1).getText().toString());
            assertTrue(plot().visibleEnergyMin() <= 101.25);
            assertTrue(plot().visibleEnergyMax() >= 325.75);
        });
        label(R.string.water_all_energy);
        waitFor("all channels", () -> state.energyRequest == null && state.fitChannels);
    }

    @Test public void bandEditorMarksEachInvalidChannelAndAppliesOnlyCorrectedLimits() throws Exception {
        open("First");
        button(R.id.spgMore);
        label(R.string.side_title);
        String[] names = activity.getResources().getStringArray(R.array.side_names);
        text(names[SpectrogramChartsView.DOSE]);
        text(names[SpectrogramChartsView.BAND]);
        label(R.string.water_done);
        String message = activity.getString(R.string.spg_band_invalid_channels, 1023);
        input("1024", "1025");
        label(R.string.spg_band_apply);
        fields(2, edits -> {
            assertEquals(message, edits.get(0).getError());
            assertEquals(message, edits.get(1).getError());
            assertSame(SpectrogramBand.FULL, state.band);
        });
        input("1024", "10");
        label(R.string.spg_band_apply);
        fields(2, edits -> {
            assertEquals(message, edits.get(0).getError());
            assertNull(edits.get(1).getError());
            assertSame(SpectrogramBand.FULL, state.band);
        });
        input("8", "10");
        label(R.string.spg_band_apply);
        waitFor("corrected band", () -> activity.hasWindowFocus() && state.band.low == 8
                && state.band.high == 10 && !state.band.energy
                && plot().getSnapshot().getSegments().get(0).chart.get(20).value(state.band) == 63);
        button(R.id.spgMore);
        label(R.string.side_title);
        label(R.string.spg_band_edit_action);
        input("0", "1023");
        label(R.string.spg_band_apply);
        waitFor("all channels by manual entry", () -> state.band == SpectrogramBand.FULL);
    }

    @Test public void chartsEnforceTwoTracesAndRecomputeBandInOriginalChannels() throws Exception {
        open("First");
        button(R.id.spgMore);
        label(R.string.side_title);
        String[] names = activity.getResources().getStringArray(R.array.side_names);
        String band = names[SpectrogramChartsView.BAND];
        waitFor("third chart disabled", () -> window().stream().anyMatch(v -> v instanceof CheckBox
                && band.contentEquals(((CheckBox) v).getText()) && !v.isEnabled()));
        text(names[SpectrogramChartsView.DOSE]);
        text(band);
        label(R.string.side_visible_range);
        recreate();
        label(R.string.water_done);
        input("", "12");
        label(R.string.spg_band_apply);
        String missing = activity.getString(R.string.spg_band_invalid_number);
        fields(2, edits -> assertEquals(missing, edits.get(0).getError().toString()));
        input("0", "");
        label(R.string.spg_band_apply);
        fields(2, edits -> assertEquals(missing, edits.get(1).getError().toString()));
        input("0", "1024");
        label(R.string.spg_band_apply);
        fields(2, edits -> assertNotNull(edits.get(1).getError()));
        label(R.string.spg_energy);
        fields(2, edits -> {
            assertNull(edits.get(0).getError());
            assertNull(edits.get(1).getError());
        });
        input("-", "3");
        label(R.string.spg_band_apply);
        fields(2, edits -> assertEquals(missing, edits.get(0).getError().toString()));
        input("6", "3");
        label(R.string.spg_band_apply);
        fields(2, edits -> assertNotNull(edits.get(1).getError()));
        input("3", "6");
        recreate();
        label(R.string.spg_band_apply);
        waitFor("rate for channels 2 through 4", () -> state.band.energy
                && plot().getSnapshot().getSegments().get(0).chart.get(20).value(state.band) == 63);
        assertFalse(state.chartsFromZero);
        assertEquals(3, state.chartMask);
        button(R.id.spgMore);
        label(R.string.side_title);
        label(R.string.spg_band_edit_action);
        text(activity.getString(R.string.spg_band_all_channels, 1023));
        waitFor("full range", () -> state.band == SpectrogramBand.FULL);
        button(R.id.spgMore);
        label(R.string.side_title);
        label(R.string.side_hide);
        waitFor("no side charts", () -> state.chartMask == 0);
    }

    private void inspectPause(int row, String expected) throws Exception {
        screen.onActivity(a -> {
            java.util.List<Float> marks = new java.util.ArrayList<>();
            plot().draw(new Canvas() {
                @Override public void drawLine(float x, float y, float x2, float y2, Paint paint) {
                    if (x2 < plot().plotLeft() && x2 > x && y2 < y && paint.getColor() == 0xffc7d7dc)
                        marks.add((y + y2) / 2);
                }
            });
            assertEquals("two strokes for the time-axis break", 2, marks.size());
            for (float mark : marks) assertEquals(plot().probeY(row), mark, 1f);
        });
        expectToast(expected, () -> screen.onActivity(a -> {
            float x = plot().plotLeft() - 5 * a.getResources().getDisplayMetrics().density;
            gesture(plot(), x, x, plot().probeY(row), false);
        }));
    }

    private void expectToast(String expected, Runnable action) throws Exception {
        // Android drops new toasts when five are queued by the same app.
        long deadline = SystemClock.uptimeMillis() + 15000;
        while (true) {
            String command = "dumpsys notification --package " + app.getPackageName();
            try (java.io.BufferedReader queue = new java.io.BufferedReader(new java.io.InputStreamReader(
                    new android.os.ParcelFileDescriptor.AutoCloseInputStream(test.getUiAutomation().executeShellCommand(command))))) {
                int queued = 0;
                for (String line; (line = queue.readLine()) != null; )
                    if (line.contains("ToastRecord{") && line.contains(app.getPackageName() + "/")) queued++;
                if (queued < 3) break;
            }
            assertTrue("Toast queue did not drain", SystemClock.uptimeMillis() < deadline);
            SystemClock.sleep(250);
        }
        test.getUiAutomation().executeAndWaitForEvent(action, event ->
                event.getEventType() == android.view.accessibility.AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED
                && app.getPackageName().equals(event.getPackageName())
                && event.getText().contains(expected), 12000);
    }

    @Test public void pauseOnTimeAxisPreservesLiveTimeAndExportTimestamp() throws Exception {
        writeRecording("Paused", 0, ROWS, i -> i >= 40 ? 60000L : 0L);
        open("Paused");
        rowsCommand(R.string.spg_view_all);
        waitFor("raw rows", () -> state.fitTime && plot().probeY(40) > 0 && plot().getSnapshot().stride() == 1);
        inspectPause(40, activity.getString(R.string.event_gap_time,
                activity.getString(R.string.spectrogram_gap_duration_minutes, 1L)));
        select(false, "10:00:35", "10:01:45", 35, 44);
        rotate();
        waitFor("restored paused interval", () -> plot().sliceFirst() == 35 && plot().sliceLast() == 44);
        button(R.id.buttonExportSpectrum);
        fields(1, edits -> edits.get(0).setText(prefix + "Pause"));
        label(R.string.spg_save);
        waitFor("saved slice", () -> activity.hasWindowFocus()
                && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        assertFile(prefix + "Pause", 35, 45, 60000L);
    }

    @Test public void intervalEditorRejectsGapOnlyAndReversedTimesThenRotatesAndExportsExactSlice() throws Exception {
        writeRecording("GapEditor", 0, ROWS, i -> i >= 40 ? 60000L : 0L);
        open("GapEditor");
        use("range options", v -> v.getId() == R.id.spgSelect, v -> assertTrue(v.performLongClick()));
        label(R.string.spg_range);
        // Frame 39 ends at 10:00:40 and frame 40 starts at 10:01:40 after a one-minute pause.
        input("10:00:45", "10:01:00");
        label(R.string.water_apply);
        String gapError = activity.getString(R.string.water_interval_error);
        use("gap-only interval rejected", v -> v instanceof TextView && gapError.contentEquals(((TextView) v).getText()), v -> {});
        assertFalse(state.fgSelected);
        assertFalse(state.bgSelected);
        assertEquals(-1, plot().sliceFirst());
        assertEquals(-1, plot().regionEdge(false, true));
        fields(2, edits -> {
            assertEquals("10:00:45", edits.get(0).getText().toString());
            assertEquals("10:01:00", edits.get(1).getText().toString());
        });
        input("10:01:00", "10:00:45");
        label(R.string.water_apply);
        String orderError = activity.getString(R.string.time_order);
        use("reversed interval rejected", v -> v instanceof TextView && orderError.contentEquals(((TextView) v).getText()), v -> {});
        assertFalse(state.fgSelected);
        assertFalse(state.bgSelected);
        assertEquals(-1, plot().sliceFirst());
        assertEquals(-1, plot().regionEdge(false, true));
        rotate();
        fields(2, edits -> {
            assertEquals("10:01:00", edits.get(0).getText().toString());
            assertEquals("10:00:45", edits.get(1).getText().toString());
            assertNull(edits.get(0).getError());
            assertNull(edits.get(1).getError());
        });
        input("10:00:33.750", "10:01:48.625");
        String length = activity.getString(R.string.time_length, "00:01:14.875");
        use("cross-gap interval length", v -> v instanceof TextView && length.contentEquals(((TextView) v).getText()), v -> {});
        label(R.string.water_apply);
        waitFor("cross-gap rows 33 through 48", () -> activity.hasWindowFocus() && state.fgSelected
                && plot().sliceFirst() == 33 && plot().sliceLast() == 48
                && plot().regionEdge(false, true) == 33 && plot().regionEdge(false, false) == 48
                && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        button(R.id.buttonExportSpectrum);
        fields(1, edits -> edits.get(0).setText(prefix + "GapEditor"));
        label(R.string.spg_save);
        waitFor("saved cross-gap slice", () -> activity.hasWindowFocus()
                && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        assertFile(prefix + "GapEditor", 33, 49, 60000L);
    }

    @Test public void groupedTimeAxisSumsAdjacentPauses() throws Exception {
        writeRecording("TwoPauses", 0, ROWS, i -> i < 40 ? 0L : i == 40 ? 60000L : 90000L);
        open("TwoPauses");
        option(R.id.action_spectrogram_spectrum_bin);
        fields(1, edits -> edits.get(0).setText("2"));
        label(android.R.string.ok);
        waitFor("two pauses in one group", () -> state.sbin == 2 && plot().probeY(40) > 0
                && plot().probeY(40) == plot().probeY(41) && activity.hasWindowFocus());
        inspectPause(40, activity.getString(R.string.event_gap_time,
                activity.getString(R.string.spectrogram_gap_duration_minutes_seconds, 1L, 30L)));
    }

    private void drawRows(int from, int to, boolean cancel) {
        screen.onActivity(a -> {
            long down = SystemClock.uptimeMillis();
            float x = plot().getWidth() * .45f, first = plot().probeY(from), last = plot().probeY(to);
            assertTrue(first > 0 && last > 0);
            int i = 0;
            for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE,
                    cancel ? MotionEvent.ACTION_CANCEL : MotionEvent.ACTION_UP}) {
                MotionEvent event = MotionEvent.obtain(down, down + 16 * i++, action, x,
                        action == MotionEvent.ACTION_DOWN ? first : last, 0);
                try { assertTrue(plot().dispatchTouchEvent(event)); } finally { event.recycle(); }
                if (action == MotionEvent.ACTION_MOVE) assertTrue(plot().drawingSlice());
            }
        });
    }

    @Test public void cancelledBackgroundDrawingPreservesHiddenSelectionUntilRedraw() throws Exception {
        open("First");
        select(false, "10:00:20", "10:00:33", 20, 32);
        select(true, "10:00:02", "10:00:07", 2, 6);
        option(R.id.action_spectrogram_show_background);
        waitFor("hidden background", () -> !state.backgroundVisible && state.bgSelected
                && plot().regionEdge(true, true) < 0);
        for (boolean cancel : new boolean[]{true, false}) {
            button(R.id.spgBackground);
            label(R.string.event_bg_draw);
            waitFor("draw background", () -> plot().sliceArmed() && plot().pickingBackground()
                    && activity.hasWindowFocus() && plot().probeY(50) > 0);
            drawRows(50, 42, cancel);
            waitFor("drawing ended", () -> !plot().drawingSlice() && !plot().sliceArmed()
                    && !plot().pickingBackground());
            screen.onActivity(a -> {
                assertTrue(state.bgSelected);
                assertEquals(!cancel, state.backgroundVisible);
                assertEquals(!cancel, prefs.getBoolean(CONF_SPG_BACKGROUND_VISIBLE, true));
                assertEquals(cancel ? 2 : 42, plot().getSnapshot().globalRow(state.bgLeftBound));
                assertEquals(cancel ? 6 : 50, plot().getSnapshot().globalRow(state.bgRightBound));
                assertEquals(20, plot().sliceFirst());
                assertEquals(32, plot().sliceLast());
            });
        }
        rotate();
        waitFor("replacement background", () -> plot().regionEdge(true, true) == 42
                && plot().regionEdge(true, false) == 50 && plot().sliceFirst() == 20 && plot().sliceLast() == 32);
    }

    @Test public void sliceAfterPinchReleaseInCollapsedPlotSurvivesRotation() throws Exception {
        open("First");
        waitFor("initial page", () -> state.fitTime && plot().probeY(32) > 0 && activity.hasWindowFocus());
        screen.onActivity(a -> {
            AtomSpectraSpectrogramView chart = plot();
            int left = chart.getLeft(), top = chart.getTop(), right = chart.getRight(), bottom = chart.getBottom();
            long down = SystemClock.uptimeMillis();
            SpectrogramZoomTest.sendContacts(chart, down, 0, MotionEvent.ACTION_DOWN, 1);
            SpectrogramZoomTest.sendContacts(chart, down, 1, MotionEvent.ACTION_POINTER_DOWN | (1 << 8), 2);
            try {
                chart.layout(left, top, right, top + 1);
                SpectrogramZoomTest.sendContacts(chart, down, 2, MotionEvent.ACTION_POINTER_UP | (1 << 8), 2);
            } finally {
                chart.layout(left, top, right, bottom);
            }
            SpectrogramZoomTest.sendContacts(chart, down, 3, MotionEvent.ACTION_UP, 1);
            assertTrue(state.fitTime);
            assertFalse(state.fgSelected);
        });
        button(R.id.spgSelect);
        waitFor("draw mode after resize", () -> plot().sliceArmed() && plot().probeY(32) > 0);
        drawRows(32, 20, false);
        waitFor("new selection", () -> state.fgSelected && plot().sliceFirst() == 20 && plot().sliceLast() == 32);
        button(R.id.buttonPreviewToggle);
        waitFor("preview of new selection", () -> state.previewVisible
                && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        rotate();
        waitFor("retained selection", () -> plot().sliceFirst() == 20 && plot().sliceLast() == 32
                && state.previewVisible && activity.hasWindowFocus());
    }

    @Test public void backClearsTheProbeThenCancelsAnInProgressSliceWithoutClosingTheRecording() throws Exception {
        open("First");
        SpectrogramArchive archive = data.archive();
        waitFor("rows available for probe", () -> plot().probeY(32) > 0 && activity.hasWindowFocus());
        screen.onActivity(a -> {
            float x = plot().getWidth() * .45f;
            gesture(plot(), x, x, plot().probeY(32), false);
        });
        waitFor("probe visible", () -> activity.findViewById(R.id.probeBar).isShown() && plot().rates().inspecting());
        test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
        waitFor("back removes only the probe", () -> !plot().rates().inspecting()
                && !activity.findViewById(R.id.probeBar).isShown() && activity.hasWindowFocus());
        assertSame(archive, data.archive());
        button(R.id.spgSelect);
        waitFor("select rows", () -> plot().sliceArmed() && plot().probeY(32) > 0);
        screen.onActivity(a -> {
            long down = SystemClock.uptimeMillis();
            float x = plot().getWidth() * .45f;
            int index = 0;
            for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP}) {
                MotionEvent event = MotionEvent.obtain(down, down + 16 * index++, action, x,
                        plot().probeY(action == MotionEvent.ACTION_DOWN ? 20 : 32), 0);
                try { plot().dispatchTouchEvent(event); } finally { event.recycle(); }
                if (action == MotionEvent.ACTION_MOVE) {
                    assertTrue(plot().drawingSlice());
                    assertFalse(plot().sliceArmed());
                    a.onBackPressed();
                    assertFalse(a.isFinishing());
                    assertFalse(plot().drawingSlice());
                }
            }
        });
        waitFor("release leaves selection empty", () -> !plot().drawingSlice() && !plot().sliceArmed()
                && !state.fgSelected && activity.hasWindowFocus());
        assertSame(archive, data.archive());
        button(R.id.spgSelect);
        waitFor("can select again", () -> plot().sliceArmed());
        drawRows(20, 32, false);
        waitFor("next selection keeps both endpoints", () -> plot().sliceFirst() == 20 && plot().sliceLast() == 32);
    }

    @Test public void drawnSliceComparesToFixedBackgroundAndSurvivesRotation() throws Exception {
        open("First");
        select(true, "10:00:02", "10:00:07", 2, 6);
        button(R.id.spgSelect);
        waitFor("draw mode", () -> plot().sliceArmed() && plot().probeY(32) > 0);
        button(R.id.spgSelect);
        waitFor("draw cancelled", () -> !plot().sliceArmed() && !state.fgSelected);
        use("draw options", v -> v.getId() == R.id.spgSelect, v -> assertTrue(v.performLongClick()));
        label(R.string.spg_range);
        label(R.string.water_draw);
        waitFor("draw from dialog", () -> plot().sliceArmed() && activity.hasWindowFocus());
        drawRows(32, 20, false);
        waitFor("exact reverse slice", () -> plot().regionEdge(false, true) == 20
                && plot().regionEdge(false, false) == 32 && !plot().sliceArmed());
        rotate();
        waitFor("both intervals", () -> plot().regionEdge(true, true) == 2 && plot().regionEdge(true, false) == 6
                && plot().regionEdge(false, true) == 20 && plot().regionEdge(false, false) == 32
                && ((AtomSpectraSpectrogramPreviewView) activity.findViewById(R.id.viewSpectrogramPreview)).canCombine());
    }

    @Test public void zeroArchiveEndOpensRowEditorAndAppliesAnInnerSelection() throws Exception {
        writeRecording("EpochEnd", 0, 3, i -> -start - 3000L);
        open("EpochEnd", 3);
        use("signal options", v -> v.getId() == R.id.spgSelect, v -> assertTrue(v.performLongClick()));
        label(R.string.spg_range);
        fields(2, edits -> {
            for (EditText field : edits) {
                assertEquals(android.text.InputType.TYPE_CLASS_NUMBER,
                        field.getInputType() & android.text.InputType.TYPE_MASK_CLASS);
            }
            edits.get(0).setText("2");
            edits.get(1).setText("2");
        });
        label(R.string.water_apply);
        waitFor("middle row selected", () -> plot().sliceFirst() == 1 && plot().sliceLast() == 1
                && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        rotate();
        waitFor("row restored", () -> plot().sliceFirst() == 1 && plot().sliceLast() == 1);
    }

    @Test public void clockSelectionCanCrossAnInteriorEpochTimestamp() throws Exception {
        writeRecording("AcrossEpoch", 0, 3, i -> -start - 2000L);
        open("AcrossEpoch", 3);
        SpectrogramArchive archive = data.archive();
        assertTrue(SpectrogramIntervals.hasOrderedTimes(archive));
        select(false, SpectrogramTime.clock(-500), SpectrogramTime.clock(500), 1, 2);
        assertEquals(1, SpectrogramIntervals.find(archive, -500, true));
        assertEquals(2, SpectrogramIntervals.find(archive, 500, false));
    }

    @Test public void armedSignalSwitchesToBackgroundAndBackWithoutExtraIntervalAndOpensSelectedMenu() throws Exception {
        open("First");
        button(R.id.spgSelect);
        waitFor("signal drawing armed", () -> activity.hasWindowFocus() && plot().sliceArmed()
                && !plot().pickingBackground() && plot().probeY(32) > 0);
        button(R.id.spgBackground);
        waitFor("background drawing armed", () -> plot().sliceArmed() && plot().pickingBackground());
        screen.onActivity(a -> {
            assertFalse(state.fgSelected || state.bgSelected);
            assertEquals(-1, plot().sliceFirst());
            assertEquals(-1, plot().regionEdge(true, true));
            assertFalse(plot().drawingSlice());
        });
        button(R.id.spgSelect);
        waitFor("signal drawing armed again", () -> plot().sliceArmed() && !plot().pickingBackground());
        screen.onActivity(a -> {
            assertFalse(state.fgSelected || state.bgSelected);
            assertEquals(-1, plot().sliceFirst());
            assertEquals(-1, plot().regionEdge(true, true));
        });
        drawRows(32, 20, false);
        waitFor("drawn signal", () -> activity.hasWindowFocus() && state.fgSelected && !state.bgSelected
                && plot().sliceFirst() == 20 && plot().sliceLast() == 32 && !plot().sliceArmed());
        button(R.id.spgBackground);
        waitFor("background armed over drawn signal", () -> plot().sliceArmed() && plot().pickingBackground()
                && state.fgSelected && !state.bgSelected && plot().sliceFirst() == 20 && plot().sliceLast() == 32);
        button(R.id.spgSelect);
        String selectedMenu = activity.getString(R.string.event_interval, activity.getString(R.string.spg_slice),
                activity.getString(R.string.event_rows, 21L, 33L));
        use("selected signal menu", v -> v instanceof TextView
                && selectedMenu.contentEquals(((TextView) v).getText()), v -> {});
        use("clear selected signal option", v -> v instanceof TextView
                && activity.getString(R.string.spg_slice_clear).contentEquals(((TextView) v).getText()), v -> {});
        label(android.R.string.cancel);
        waitFor("signal selection preserved", () -> activity.hasWindowFocus() && state.fgSelected && !state.bgSelected
                && plot().sliceFirst() == 20 && plot().sliceLast() == 32
                && plot().regionEdge(true, true) == -1);
    }

    private void option(int id) {
        screen.onActivity(a -> {
            android.view.Menu menu = new android.widget.PopupMenu(a, a.findViewById(R.id.spgMore)).getMenu();
            assertTrue(a.onCreateOptionsMenu(menu));
            a.onPrepareOptionsMenu(menu);
            android.view.MenuItem item = menu.findItem(id);
            assertTrue(item.isEnabled());
            assertTrue(a.onOptionsItemSelected(item));
        });
    }

    @Test public void optionsBinEditorRetainsInputAndClosingArchivePreservesFile() throws Exception {
        open("First");
        option(R.id.action_spectrogram_spectrum_bin);
        fields(1, edits -> edits.get(0).setText("3"));
        rotate();
        fields(1, edits -> assertEquals("3", edits.get(0).getText().toString()));
        label(android.R.string.ok);
        waitFor("group by three rows", () -> state.sbin == 3 && activity.hasWindowFocus());
        option(R.id.action_spectrogram_spectrum_bin);
        fields(1, edits -> edits.get(0).setText(""));
        label(android.R.string.ok);
        waitFor("empty value ignored", () -> state.sbin == 3 && activity.hasWindowFocus());
        button(R.id.buttonPreviewToggle);
        input("10:00:15", "10:00:45");
        label(R.string.water_apply);
        waitFor("preview of interval", () -> state.previewVisible && state.fgSelected
                && plot().regionEdge(false, true) == 15 && plot().regionEdge(false, false) == 44);
        button(R.id.buttonPreviewToggle);
        waitFor("collapsed", () -> !state.previewVisible && state.fgSelected);
        option(R.id.action_spectrogram_clear);
        waitFor("closed viewer", () -> activity.isDestroyed() && data.archive() == null && !state.fgSelected);
        assertNotNull(folder.findFile(prefix + "First.aswf"));
        screen.close();
        screen = ActivityScenario.launch(AtomSpectraSpectrogram.class);
        screen.onActivity(a -> activity = a);
        open("First");
        assertFalse(state.fgSelected);
        assertEquals(ROWS, data.archive().total);
    }

    private void style(String stage, boolean smooth, boolean bars) {
        use("smooth action", v -> v.getId() == R.id.spvSmooth, v -> {
            assertEquals(stage + " persisted=" + prefs.getBoolean("spg-preview-smooth", false) + " action=" + v.getContentDescription(), smooth, v.isSelected());
            assertEquals(activity.getString(smooth ? R.string.spv_unsmooth : R.string.spv_smooth),
                    v.getContentDescription());
        });
        use("drawing style", v -> v.getId() == R.id.spvBars, v -> assertEquals(
                activity.getString(bars ? R.string.spv_show_line : R.string.spv_show_bars), v.getContentDescription()));
    }

    @Test public void expandedStyleUpdatesInlinePreviewAndPersistsAcrossRotation() throws Exception {
        open("First");
        select(false, "10:00:15", "10:00:45", 15, 44);
        boolean smooth = prefs.getBoolean("spg-preview-smooth", false);
        boolean bars = prefs.getBoolean("spg-preview-bars", false);
        style("inline", smooth, bars);
        button(R.id.spvExpand);
        waitFor("expanded comparison", () -> !activity.hasWindowFocus() && window().stream().anyMatch(v -> v.getId() == R.id.spvBars));
        button(R.id.spvSmooth);
        button(R.id.spvBars);
        style("expanded", !smooth, !bars);
        test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
        waitFor("inline after dismiss", () -> activity.hasWindowFocus());
        style("dismissed", !smooth, !bars);
        rotate();
        style("rotated", !smooth, !bars);
        button(R.id.spvSmooth);
        button(R.id.spvBars);
        button(R.id.spvExpand);
        waitFor("expanded comparison", () -> !activity.hasWindowFocus() && window().stream().anyMatch(v -> v.getId() == R.id.spvBars));
        style("reopened", smooth, bars);
    }

    @Test public void pressedDisplayChoicesDoNotFlashYellowBehindText() throws Exception {
        open("First");
        button(R.id.spgScaleInfo);
        List<String> flashes = new ArrayList<>();
        for (int id : new int[]{R.string.spectrogram_palette, R.string.smenu_scale,
                R.string.display_values, R.string.water_once}) {
            String title = activity.getString(id);
            use(title, v -> v instanceof TextView && title.contentEquals(((TextView) v).getText()), label -> {
                View button = label;
                while (!button.isClickable() && button.getParent() instanceof View)
                    button = (View) button.getParent();
                assertTrue(title, button.isClickable());
                Bitmap bitmap = Bitmap.createBitmap(button.getWidth(), button.getHeight(), Bitmap.Config.ARGB_8888);
                try {
                    button.setPressed(true);
                    button.jumpDrawablesToCurrentState();
                    button.draw(new Canvas(bitmap));
                    // Ignore the text, icons and thin borders. The defect fills the control.
                    int yellow = 0, samples = 0;
                    for (int y = 2; y < bitmap.getHeight(); y += 4) {
                        for (int x = 2; x < bitmap.getWidth(); x += 4) {
                            int color = bitmap.getPixel(x, y);
                            if (android.graphics.Color.alpha(color) > 160 && android.graphics.Color.red(color) > 210
                                    && android.graphics.Color.green(color) > 150 && android.graphics.Color.blue(color) < 100)
                                yellow++;
                            samples++;
                        }
                    }
                    assertTrue(title, samples > 0);
                    if (yellow * 2 >= samples) flashes.add(title + " " + yellow + "/" + samples);
                } finally {
                    button.setPressed(false);
                    bitmap.recycle();
                }
            });
        }
        label(R.string.spectrogram_palette);
        label(R.string.smenu_lime);
        label(R.string.water_done);
        waitFor("palette applied", () -> activity.hasWindowFocus() && "lime".equals(state.palette));
        assertTrue("Yellow background when pressed: " + flashes, flashes.isEmpty());
    }

    @Test public void paletteAndScaleCommandsCheckAndPersistExactlyOneChoice() throws Exception {
        open("First");
        screen.onActivity(a -> {
            android.view.Menu menu = new android.widget.PopupMenu(a, a.findViewById(R.id.spgMore)).getMenu();
            assertTrue(a.onCreateOptionsMenu(menu));
            a.onPrepareOptionsMenu(menu);
            for (String language : new String[]{"en", "ru"}) {
                android.content.res.Configuration config =
                        new android.content.res.Configuration(a.getResources().getConfiguration());
                config.setLocale(new java.util.Locale(language));
                assertEquals(language.equals("ru") ? "Океан" : "Ocean",
                        a.createConfigurationContext(config).getString(R.string.spectrogram_palette_ocean));
            }
            assertEquals(a.getString(R.string.spectrogram_palette_ocean),
                    menu.findItem(R.id.action_palette_ocean).getTitle().toString());
            int[] items = {R.id.action_palette_lime, R.id.action_palette_yellow, R.id.action_palette_gray,
                    R.id.action_palette_glow, R.id.action_palette_iron, R.id.action_palette_ocean,
                    R.id.action_scale_log, R.id.action_scale_sqrt, R.id.action_scale_lin};
            String[] values = {"lime", "yellow", "gray", "glow", "iron", "ocean", "log", "sqrt", "lin"};
            for (int i = 0; i < items.length; i++) {
                boolean palette = i < 6;
                android.view.MenuItem item = menu.findItem(items[i]);
                assertTrue(a.onOptionsItemSelected(item));
                assertTrue(a.onOptionsItemSelected(item));
                assertEquals(values[i], palette ? state.palette : state.scale);
                assertEquals(values[i], prefs.getString(palette ? CONF_SPG_PALETTE : CONF_SPG_SCALE, null));
                for (int k = palette ? 0 : 6; k < (palette ? 6 : items.length); k++)
                    assertEquals(values[k], k == i, menu.findItem(items[k]).isChecked());
            }
        });
        recreate();
        assertEquals("ocean", state.palette);
        assertEquals("lin", state.scale);
    }

    private SpectrogramWindowLoader navigationWorker() throws ReflectiveOperationException {
        java.lang.reflect.Field navigator = AtomSpectraSpectrogram.class.getDeclaredField("navigator");
        navigator.setAccessible(true);
        java.lang.reflect.Field worker = SpectrogramNavigator.class.getDeclaredField("worker");
        worker.setAccessible(true);
        return (SpectrogramWindowLoader) worker.get(navigator.get(activity));
    }

    private void awaitNavigationFrame(SpectrogramWindowLoader worker) throws InterruptedException {
        // Queue the observation after preparation and the corresponding UI frame callback.
        CountDownLatch displayed = new CountDownLatch(1);
        screen.onActivity(a -> {
            View view = plot();
            worker.execute(() -> view.postOnAnimation(displayed::countDown));
        });
        assertTrue("navigation frame", displayed.await(10, TimeUnit.SECONDS));
        test.waitForIdleSync();
    }

    @Test public void reselectingCurrentChannelGroupSupersedesPendingChange() throws Exception {
        open("First");
        SpectrogramWindowLoader worker = navigationWorker();
        int orientation = activity.getResources().getConfiguration().orientation;
        String key = orientation == Configuration.ORIENTATION_PORTRAIT
                ? CONF_SPG_CBIN_PORTRAIT : CONF_SPG_CBIN_LANDSCAPE;
        int[] values = SpectrogramUIViewState.cbinValues();
        android.view.SubMenu[] bins = new android.view.SubMenu[1];
        screen.onActivity(a -> {
            android.view.Menu menu = new android.widget.PopupMenu(a, a.findViewById(R.id.spgMore)).getMenu();
            assertTrue(a.onCreateOptionsMenu(menu));
            a.onPrepareOptionsMenu(menu);
            bins[0] = menu.findItem(R.id.action_spectrogram_channel_bin).getSubMenu();
            assertTrue(a.onOptionsItemSelected(bins[0].getItem(2)));
        });
        waitFor("initial grouping", () -> !state.fitChannels && state.getCbin(orientation) == values[1]);
        screen.onActivity(a -> {
            assertTrue(a.onOptionsItemSelected(bins[0].getItem(3)));
            // A second menu selection arrives before the pending frame can commit.
            assertTrue(a.onOptionsItemSelected(bins[0].getItem(2)));
        });
        awaitNavigationFrame(worker);
        screen.onActivity(a -> {
            assertFalse(state.fitChannels);
            assertEquals("latest channel selection", values[1], state.getCbin(orientation));
            assertEquals(values[1], prefs.getInt(key, -1));
            assertTrue(bins[0].getItem(2).isChecked());
            assertFalse(bins[0].getItem(3).isChecked());
            assertEquals(ROWS, plot().getSnapshot().totalRows());
        });
        recreate();
        waitFor("original group restored", () -> !state.fitChannels && state.getCbin(orientation) == values[1]);
    }

    @Test public void failedOverviewKeepsTheLastPageAndRetryRestoresRawRows() throws Exception {
        open("First");
        select(false, "10:00:20", "10:00:40", 20, 39);
        rowsCommand(R.string.spg_custom);
        fields(1, edits -> edits.get(0).setText("4"));
        label(android.R.string.ok);
        waitFor("grouped page", () -> !state.fitTime && plot().getSnapshot().stride() == 4);
        SpectrogramArchive archive = data.archive();
        SpectrogramArchive.Part part = archive.tail();
        assertTrue(part.owned);
        SpectrogramWindowLoader worker = navigationWorker();
        File offline = new File(part.file.getParentFile(), prefix + "offline");
        assertFalse(offline.exists());
        archive.clearLevels();
        assertTrue(part.file.renameTo(offline));
        try {
            rowsCommand(R.string.spg_view_all);
            awaitNavigationFrame(worker);
            screen.onActivity(a -> {
                assertSame(archive, plot().getSnapshot().source);
                assertEquals(4, plot().getSnapshot().stride());
                assertEquals(4, state.sbin);
                assertFalse(state.fitTime);
                assertEquals(View.GONE, a.findViewById(R.id.spgOverviewStatus).getVisibility());
                assertEquals(View.GONE, a.findViewById(R.id.spgReading).getVisibility());
                assertEquals(20, plot().sliceFirst());
                assertEquals(39, plot().sliceLast());
            });
        } finally {
            assertTrue(offline.renameTo(part.file));
        }
        rowsCommand(R.string.spg_view_all);
        waitFor("overview retry", () -> state.fitTime && plot().getSnapshot().stride() == 1
                && plot().getSnapshot().source == archive && plot().getSnapshot().totalRows() == ROWS
                && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        button(R.id.buttonExportSpectrum);
        fields(1, edits -> edits.get(0).setText(prefix + "Restored"));
        label(R.string.spg_save);
        waitFor("retry export", () -> activity.hasWindowFocus()
                && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        assertFile(prefix + "Restored", 20, 40);
    }

    private void pickIntervalTime(int field, int hour, int minute) {
        String clock = activity.getString(R.string.time_pick, activity.getString(field));
        use(clock, v -> clock.contentEquals(String.valueOf(v.getContentDescription())), this::click);
        use("time picker", v -> v instanceof android.widget.TimePicker, v -> {
            android.widget.TimePicker picker = (android.widget.TimePicker) v;
            picker.setHour(hour);
            picker.setMinute(minute);
        });
        button(android.R.id.button1);
    }

    @Test public void timePickerRevalidatesOnlyTheEditedBoundaryBeforeApply() throws Exception {
        open("First");
        button(R.id.spgLocation);
        pickIntervalTime(R.string.water_from, 12, 5);
        pickIntervalTime(R.string.water_to, 12, 6);
        label(android.R.string.ok);
        String bounds = activity.getString(R.string.time_bounds, "10:00", "10:02");
        fields(2, edits -> {
            assertEquals(bounds, edits.get(0).getError().toString());
            assertEquals(bounds, edits.get(1).getError().toString());
        });
        pickIntervalTime(R.string.water_from, 10, 1);
        fields(2, edits -> {
            assertEquals("10:01", edits.get(0).getText().toString());
            assertNull(edits.get(0).getError());
            assertEquals(bounds, edits.get(1).getError().toString());
        });
        pickIntervalTime(R.string.water_to, 10, 3);
        fields(2, edits -> assertEquals(bounds, edits.get(1).getError().toString()));
        pickIntervalTime(R.string.water_to, 10, 2);
        fields(2, edits -> {
            assertNull(edits.get(0).getError());
            assertNull(edits.get(1).getError());
            assertEquals(0, state.intervalLines);
        });
        label(android.R.string.ok);
        waitFor("corrected last minute", () -> activity.hasWindowFocus() && state.intervalLines == 60
                && plot().getSnapshot().globalRow(plot().getVisibleStartRow()) == 60
                && plot().getSnapshot().globalRow(plot().getVisibleEndRow()) == 119);
    }

    @Test public void closingPreviewKeepsNewViewIntervalOutsideSlice() throws Exception {
        open("First");
        select(false, "10:00:25", "10:00:35", 25, 34);
        checkPreviewInterval(37);
        button(R.id.buttonPreviewToggle);
        checkPreviewInterval(36);
    }

    private void checkPreviewInterval(int rows) {
        waitFor("preview open", () -> state.previewVisible && plot().getHeight() > 0);
        int height = plot().getHeight();
        button(R.id.spgLocation);
        input("10:01:10", "10:01:" + (10 + rows));
        label(android.R.string.ok);
        waitFor("new interval with preview", () -> activity.hasWindowFocus() && state.intervalLines == rows
                && plot().getSnapshot().globalRow(plot().getVisibleStartRow()) == 70
                && plot().getSnapshot().globalRow(plot().getVisibleEndRow()) == 69 + rows);
        button(R.id.buttonPreviewToggle);
        waitFor("plot expanded", () -> !state.previewVisible && plot().getHeight() > height);
        screen.onActivity(a -> {
            assertEquals(70, plot().getSnapshot().globalRow(plot().getVisibleStartRow()));
            assertEquals(69 + rows, plot().getSnapshot().globalRow(plot().getVisibleEndRow()));
            assertEquals(25, plot().regionEdge(false, true));
            assertEquals(34, plot().regionEdge(false, false));
        });
    }

    @Test public void visibleIntervalRetriesReadFailureAndDragsByExactRows() throws Exception {
        open("First");
        select(false, "10:00:25", "10:00:35", 25, 34);
        button(R.id.spgLocation);
        input("10:00:50", "10:00:20");
        label(android.R.string.ok);
        use("reversed time", v -> v instanceof TextView &&
                activity.getString(R.string.time_order).contentEquals(((TextView) v).getText()), v -> {});
        input("10:00:20", "10:00:57");
        SpectrogramArchive.Part part = data.archive().tail();
        assertTrue(part.owned);
        File offline = new File(part.file.getParentFile(), prefix + "offline");
        assertFalse(offline.exists());
        assertTrue(part.file.renameTo(offline));
        try {
            label(android.R.string.ok);
            use("read failed", v -> v instanceof TextView &&
                    activity.getString(R.string.time_read).contentEquals(((TextView) v).getText()), v -> {});
            fields(2, edits -> {
                assertEquals("10:00:20", edits.get(0).getText().toString());
                assertEquals("10:00:57", edits.get(1).getText().toString());
            });
        } finally {
            assertTrue(offline.renameTo(part.file));
        }
        label(android.R.string.ok);
        waitFor("37 rows after retry", () -> activity.hasWindowFocus() && state.intervalLines == 37
                && plot().getSnapshot().globalRow(plot().getVisibleStartRow()) == 20
                && plot().getSnapshot().globalRow(plot().getVisibleEndRow()) == 56);
        screen.onActivity(a -> {
            int height = plot().spectrogramPlotHeightPx(plot().getHeight());
            float x = .5f * plot().getWidth(), y = height * .6f;
            int shift = Math.round(height * 7f / 37);
            for (int direction : new int[]{1, -1}) {
                long t = SystemClock.uptimeMillis();
                int[] actions = {MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_MOVE,
                        MotionEvent.ACTION_CANCEL};
                for (int i = 0; i < actions.length; i++) {
                    float move = i == 0 ? 0 : i == 1 ? shift * .5f : shift;
                    MotionEvent e = MotionEvent.obtain(t, t + i * 50, actions[i], x, y - move * direction, 0);
                    try { plot().dispatchTouchEvent(e); }
                    finally { e.recycle(); }
                }
                int first = direction == 1 ? 27 : 20;
                assertEquals(first, plot().getSnapshot().globalRow(plot().getVisibleStartRow()));
                assertEquals(first + 36, plot().getSnapshot().globalRow(plot().getVisibleEndRow()));
                assertEquals(25, plot().sliceFirst());
                assertEquals(34, plot().sliceLast());
            }
        });
        button(R.id.spgLocation);
        label(R.string.water_all);
        waitFor("reset viewport", () -> activity.hasWindowFocus() && state.fitTime && state.intervalLines == 0
                && plot().getSnapshot().globalRow(plot().getVisibleEndRow()) == ROWS - 1);
    }

    @Test public void partialGroupDetailOpensTheFirstRawRowWithoutLosingSelection() throws Exception {
        open("First");
        select(false, "10:00:15", "10:00:25", 15, 24);
        rowsCommand(R.string.spg_custom);
        fields(1, edits -> edits.get(0).setText("9"));
        label(android.R.string.ok);
        waitFor("partial final group", () -> plot().getSnapshot().stride() == 9 && plot().probeY(117) > 0);
        screen.onActivity(a -> {
            float x = plot().getWidth() * .45f;
            gesture(plot(), x, x, plot().probeY(117), false);
        });
        button(R.id.spgProbe);
        String rows = activity.getString(R.string.spg_window_rows, 118L, 120L, 120L);
        use(rows, v -> v instanceof TextView && rows.contentEquals(((TextView) v).getText()), v -> {});
        text(activity.getString(R.string.spg_at_row, 118L));
        waitFor("raw page at group start", () -> state.sbin == 1 && !state.fitTime
                && plot().getSnapshot().stride() == 1 && plot().probeY(117) > 0);
        screen.onActivity(a -> {
            assertEquals(15, plot().sliceFirst());
            assertEquals(24, plot().sliceLast());
            assertTrue(plot().probeY(118) > plot().probeY(117));
        });
    }

    @Test public void optionsMenuEnablesRangeAndMapOnlyAfterOpeningLocatedRows() throws Exception {
        screen.onActivity(a -> {
            android.view.Menu menu = new android.widget.PopupMenu(a, a.findViewById(R.id.spgMore)).getMenu();
            a.onCreateOptionsMenu(menu);
            a.onPrepareOptionsMenu(menu);
            for (int id : new int[]{R.id.action_spg_range, R.id.action_spg_follow, R.id.action_spectrogram_view_map})
                assertFalse(menu.findItem(id).isEnabled());
        });
        prefs.edit().putString(CONF_MAP_TILE_PROVIDER, MapTileProviders.ID_NONE).commit();
        open("First");
        option(R.id.action_spg_range);
        input("10:00:31", "10:00:34");
        label(R.string.water_apply);
        waitFor("selected three rows", () -> plot().sliceFirst() == 31 && plot().sliceLast() == 33);
        option(R.id.action_spg_charts);
        label(R.string.side_hide);
        waitFor("charts hidden", () -> state.chartMask == 0 && activity.hasWindowFocus());
        option(R.id.action_spectrogram_settings);
        use("recording settings", v -> v.getId() == R.id.spgRecordingName, v -> assertTrue(v.isShown()));
        test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
        waitFor("return from settings", () -> activity.hasWindowFocus());
        option(R.id.action_spectrogram_settings);
        use("compact settings header", v -> v.getId() == R.id.spgSettingsUp && v.getWidth() > 0, up -> {
            View icon = up.findViewById(R.id.spgSettingsIcon);
            TextView title = up.getRootView().findViewById(R.id.spgSettingsTitle);
            assertEquals(activity.getString(R.string.spectrogram_settings_title), title.getText().toString());
            float density = up.getResources().getDisplayMetrics().density;
            int[] position = new int[2];
            icon.getLocationInWindow(position);
            assertEquals(Math.round(32 * density), icon.getWidth());
            assertTrue(position[0] <= 24 * density);
            assertTrue(up.getHeight() >= Math.round(48 * density));
            assertTrue(up.performClick());
        });
        waitFor("return by header", () -> activity.hasWindowFocus());
        option(R.id.action_spectrogram_view_map);
        waitFor("map for selected range", () -> window().stream().anyMatch(v ->
                v instanceof android.webkit.WebView && ((android.webkit.WebView) v).getProgress() == 100
                        && String.valueOf(((android.webkit.WebView) v).getUrl()).contains("mode=spectrogram")));
        test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
        waitFor("same slice after map", () -> activity.hasWindowFocus()
                && plot().sliceFirst() == 31 && plot().sliceLast() == 33);
        screen.onActivity(a -> {
            android.view.Menu menu = new android.widget.PopupMenu(a, a.findViewById(R.id.spgMore)).getMenu();
            assertTrue(a.onOptionsItemSelected(menu.add(0, android.R.id.home, 0, "Up")));
            assertTrue(a.isFinishing());
        });
        assertNotNull(folder.findFile(prefix + "First.aswf"));
    }

    @Test public void shortPickerPreservesScrolledRowAndCheckedFileWhenANewNameSortsAboveIt() throws Exception {
        for (int i = 10; i < 22; i++) untimed("Item" + i, i);
        button(R.id.spgOpen);
        use("test documents", v -> v.getId() == R.id.pickerSearch, v -> ((EditText) v).setText(prefix + "Item"));
        button(R.id.pickerSort);
        label(R.string.spg_ui_name_asc);
        chooseFile("Item10");
        AtomicReference<View> container = new AtomicReference<>();
        use("short picker", v -> v.getId() == R.id.pickerContainer, v -> {
            container.set(v);
            ViewGroup.LayoutParams params = v.getLayoutParams();
            params.height = Math.round(215 * v.getResources().getDisplayMetrics().density);
            v.setLayoutParams(params);
        });
        ListView list = container.get().findViewById(R.id.pickerList);
        waitFor("short picker with selectable rows", () -> list.getCount() == 12 && list.getHeight() > 0
                && !container.get().findViewById(R.id.pickerHeader).isShown()
                && !container.get().findViewById(R.id.pickerPreview).isShown()
                && !container.get().findViewById(R.id.pickerLoading).isShown());
        screen.onActivity(a -> {
            long down = SystemClock.uptimeMillis();
            for (int i = 0; i <= 5; i++) {
                int action = i == 0 ? MotionEvent.ACTION_DOWN : i == 5 ? MotionEvent.ACTION_CANCEL : MotionEvent.ACTION_MOVE;
                MotionEvent event = MotionEvent.obtain(down, down + 20L * i, action,
                        list.getWidth() * .5f, list.getHeight() * (.95f - i * .18f), 0);
                try { list.dispatchTouchEvent(event); } finally { event.recycle(); }
            }
        });
        waitFor("scrolled beyond first row", () -> list.getFirstVisiblePosition() > 0);
        AtomicReference<String> anchor = new AtomicReference<>();
        int[] before = new int[2];
        screen.onActivity(a -> {
            before[0] = list.getFirstVisiblePosition();
            before[1] = list.getChildAt(0).getTop();
            anchor.set(((TextView) list.getChildAt(0).findViewById(R.id.pickerTitle)).getText().toString());
        });
        untimed("Item01", 1);
        app.getContentResolver().notifyChange(android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(
                SpectrogramTestDocuments.TREE, "fixtures"), null, 0);
        waitFor("new document after scroll", () -> list.getCount() == 13
                && !container.get().findViewById(R.id.pickerLoading).isShown());
        test.waitForIdleSync();
        screen.onActivity(a -> {
            assertEquals(anchor.get(), ((TextView) list.getChildAt(0).findViewById(R.id.pickerTitle)).getText().toString());
            assertEquals(before[0] + 1, list.getFirstVisiblePosition());
            assertEquals(before[1], list.getChildAt(0).getTop());
        });
        screen.onActivity(a -> {
            ViewGroup.LayoutParams params = container.get().getLayoutParams();
            params.height = ViewGroup.LayoutParams.MATCH_PARENT;
            container.get().setLayoutParams(params);
        });
        waitFor("header and preview restored", () -> container.get().findViewById(R.id.pickerHeader).isShown()
                && container.get().findViewById(R.id.pickerPreview).isShown());
        button(R.id.pickerOpen);
        waitFor("checked file opened", () -> data.archive() != null && data.archive().total == 1);
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(data.archive().tail().file.getPath())) {
            assertEquals(10, reader.readRow(0).counts[10]);
        }
    }

    @Test public void reopeningAfterPeakSearchIgnoresTheOldResultAndUsesNewRows() throws Exception {
        open("First");
        rowsCommand(R.string.spg_view_all);
        waitFor("first peak", () -> plot().visiblePeak() == ROWS - 1);
        button(R.id.spgSearch);
        AtomicReference<View> stale = new AtomicReference<>();
        use("first peak action", v -> v.getId() == R.id.searchPeakRate, stale::set);
        test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
        waitFor("search closed", () -> activity.hasWindowFocus() && !stale.get().isAttachedToWindow());
        writeRecording("Short", 10, 12);
        open("Short", 12);
        SpectrogramArchive current = data.archive();
        waitFor("second peak", () -> plot().visiblePeak() == 11);
        test.runOnMainSync(() -> assertTrue(stale.get().performClick()));
        test.waitForIdleSync();
        test.runOnMainSync(() -> {
            assertSame(current, plot().getSnapshot().source);
            assertFalse(state.fgSelected);
            assertEquals(11, plot().visiblePeak());
        });
        button(R.id.spgSearch);
        button(R.id.searchPeakRate);
        waitFor("new selection", () -> plot().sliceFirst() == 11 && plot().sliceLast() == 11);
        assertSame(current, data.archive());
    }


    @Test public void visiblePeakCanBeRetriedAfterReadFailureAndReportsTheOriginalRow() throws Exception {
        open("First");
        rowsCommand(R.string.spg_view_all);
        waitFor("peak at the end of the recording", () -> plot().visiblePeak() == ROWS - 1
                && plot().getSnapshot().stride() == 1);
        SpectrogramArchive archive = data.archive();
        SpectrogramArchive.Part part = archive.tail();
        assertTrue(part.owned);
        SpectrogramWindowLoader worker = navigationWorker();
        button(R.id.spgSearch);
        File offline = new File(part.file.getParentFile(), prefix + "peak-offline");
        assertFalse(offline.exists());
        assertTrue(part.file.renameTo(offline));
        try {
            button(R.id.searchPeakRate);
            awaitNavigationFrame(worker);
            waitFor("peak remains selected without the source", () -> activity.hasWindowFocus()
                    && plot().sliceFirst() == ROWS - 1 && plot().sliceLast() == ROWS - 1);
            assertSame(archive, data.archive());
        } finally {
            assertTrue(offline.renameTo(part.file));
        }
        button(R.id.spgSearch);
        String time = java.text.DateFormat.getDateTimeInstance().format(new java.util.Date(start + ROWS * 1000L));
        String message = activity.getString(R.string.spg_peak_row, ROWS, time, 3 + ROWS * 1022 + 777, 1023, 777);
        expectToast(message, () -> button(R.id.searchPeakRate));
        button(R.id.buttonPreviewToggle);
        waitFor("same peak ready to export", () -> plot().sliceFirst() == ROWS - 1
                && plot().sliceLast() == ROWS - 1 && activity.findViewById(R.id.buttonExportSpectrum).isShown()
                && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        button(R.id.buttonExportSpectrum);
        fields(1, edits -> edits.get(0).setText(prefix + "Peak"));
        label(R.string.spg_save);
        waitFor("saved peak", () -> activity.hasWindowFocus()
                && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        assertFile(prefix + "Peak", ROWS - 1, ROWS);
    }

    @Test public void memoryPressureTrimsTheLiveTailButKeepsEarlierRowsSelectableAndExportable() throws Exception {
        livePressure(false);
    }

    @Test public void returningFromHistoryAfterMemoryPressureHonorsTheNewLimitWithoutAnotherFrame() throws Exception {
        livePressure(true);
    }

    private void livePressure(boolean history) throws Exception {
        File file = new File(app.getCacheDir(), prefix + "Trim.aswf");
        SpectrogramMemory.reset();
        prefs.edit().putInt(SpectrogramMemory.KEY, 1).apply();
        SpectrogramMemory.configure(app);
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 1024)) {
            int rows = 740;
            for (int i = 0; i < rows; i++) writeLiveRow(writer, i);
            writer.syncCheckpoint();
            CancellationToken token = new CancellationToken();
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.live = true;
            archive.append(new SpectrogramArchive.Part(file, "trim", 1024, rows));
            data.replace(archive.window(0, rows, token, ignored -> {}), archive, 0);
            AtomSpectraSpectrogramData.notifyUpdated(app);
            waitFor("live window", () -> plot().getSnapshot().source == archive
                    && plot().getSnapshot().rowCount() == rows);
            screen.onActivity(a -> {
                assertTrue(a.findViewById(R.id.spgNext).performLongClick());
                assertEquals(rows - 1, plot().getSnapshot().globalRow(plot().getVisibleEndRow()));
                assertFalse(a.findViewById(R.id.spgNext).isEnabled());
                assertTrue(data.followsTail());
                a.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN);
                assertEquals(rows, plot().getSnapshot().rowCount());
                if (history) {
                    assertTrue(a.findViewById(R.id.spgPrevious).performLongClick());
                    assertFalse(data.followsTail());
                    assertEquals(0, plot().getSnapshot().globalRow(plot().getVisibleStartRow()));
                }
                a.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW);
            });
            if (history) {
                waitFor("trimmed page still at first row", () -> plot().getSnapshot().rowCount() == 512
                        && plot().getSnapshot().globalRow(plot().getVisibleStartRow()) == 0);
                screen.onActivity(a -> assertTrue(a.findViewById(R.id.spgNext).performLongClick()));
            }
            screen.onActivity(a -> {
                AtomSpectraSpectrogramData.Snapshot page = plot().getSnapshot();
                assertEquals(512, page.rowCount());
                assertEquals(rows - 512, page.firstRow());
                assertEquals(rows, page.totalRows());
                assertEquals(rows - 1, page.globalRow(plot().getVisibleEndRow()));
                if (!history) {
                    long down = SystemClock.uptimeMillis() - 48;
                    for (int i = 0; i <= 6; i++) {
                        int action = i == 0 ? MotionEvent.ACTION_DOWN :
                                i == 6 ? MotionEvent.ACTION_UP : MotionEvent.ACTION_MOVE;
                        MotionEvent e = MotionEvent.obtain(down, down + 8L * i, action, 1,
                                plot().getHeight() * (.25f + .07f * i), 0);
                        try { plot().dispatchTouchEvent(e); } finally { e.recycle(); }
                    }
                    assertTrue("fling towards history", plot().scrollingTime());
                    assertTrue(a.findViewById(R.id.spgNext).performLongClick());
                    assertFalse("follow stops the fling", plot().scrollingTime());
                    assertTrue(data.followsTail());
                }
                assertTrue(a.findViewById(R.id.spgPrevious).performLongClick());
            });
            waitFor("earliest page reloaded", () -> plot().getSnapshot().firstRow() == 0
                    && plot().getSnapshot().globalRow(plot().getVisibleStartRow()) == 0);
            select(false, "10:03:45", "10:03:50", 225, 229);
            long[] next = writeLiveRow(writer, rows);
            data.addDelta(next, 1, start + (rows + 1) * 1000L, SCALE, RowTelemetry.EMPTY, start + rows * 1000L);
            AtomSpectraSpectrogramData.notifyUpdated(app);
            waitFor("held page while writing", () -> plot().getSnapshot().totalRows() == rows + 1
                    && plot().getSnapshot().firstRow() == 0 && plot().sliceFirst() == 225 && plot().sliceLast() == 229);
            screen.onActivity(a -> assertTrue(a.findViewById(R.id.spgNext).performLongClick()));
            waitFor("follow latest after eviction", () -> data.followsTail()
                    && plot().getSnapshot().globalRow(plot().getVisibleEndRow()) == rows
                    && plot().getSnapshot().firstRow() == rows + 1 - 512
                    && plot().sliceFirst() == 225 && plot().sliceLast() == 229);
            button(R.id.buttonExportSpectrum);
            fields(1, edits -> edits.get(0).setText(prefix + "Trimmed"));
            label(R.string.spg_save);
            waitFor("saved across eviction boundary", () -> activity.hasWindowFocus()
                    && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
            assertFile(prefix + "Trimmed", 225, 230);
            writer.complete();
        } finally {
            screen.close();
            screen = null;
            data.clear();
            SpectrogramMemory.reset();
            if (file.exists()) assertTrue(file.delete());
        }
    }

    private long[] writeLiveRow(aswf8.AswfWriter.WriterSession writer, int row) throws Exception {
        long[] counts = new long[1024];
        Arrays.fill(counts, row + 1);
        counts[0] = 3;
        counts[1023] = 777;
        writer.write(aswf8.Spectrum.of((start + (row + 1) * 1000L) * 10000L,
                1000000, 1, row, 255, counts, SCALE, java.util.Collections.emptyMap()));
        return counts;
    }

    @Test public void successivePinchesKeepTheFocusedRowThroughPrefetchAndReturnToTheFullArchive() throws Exception {
        int count = 64003;
        File file = new File(app.getCacheDir(), prefix + "Zoom.aswf");
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 5)) {
                for (int i = 0; i < count; i++) writer.write(new long[]{i, 1, 0, 0, 0}, 1000000);
                writer.complete();
            }
            DocumentFile doc = folder.createFile("application/octet-stream", file.getName());
            assertNotNull(doc);
            try (OutputStream out = app.getContentResolver().openOutputStream(doc.getUri(), "w")) {
                java.nio.file.Files.copy(file.toPath(), out);
            }
            assertEquals(file.length(), doc.length());
        } finally { assertTrue(file.delete()); }
        open("Zoom", count);
        waitFor("fitted non-divisible archive", () -> state.fitTime && plot().getSnapshot().rowCount() == count
                && plot().getSnapshot().stride() > 1 && plot().probeY(count / 2) > 0);
        SpectrogramArchive source = data.archive();
        long[] anchor = new long[1];
        float[] focus = new float[1];
        screen.onActivity(a -> {
            focus[0] = plot().probeY(count / 2) / plot().getHeight();
            anchor[0] = plot().getSnapshot().globalRow(plot().rowAt(focus[0] * plot().getHeight()));
            assertTrue(Math.abs(anchor[0] - count / 2) < state.sbin);
        });
        int initial = state.sbin;
        for (int i = 0; i < 3; i++) {
            int beforeBin = state.sbin;
            screen.onActivity(a -> SpectrogramZoomTest.startPinch(plot(), false, true, .07f, .29f,
                    focus[0], focus[0], () -> {}).run());
            waitFor("zoom from " + beforeBin, () -> !state.fitTime && state.sbin < beforeBin
                    && plot().getSnapshot().stride() == state.sbin && plot().getSnapshot().source == source);
            // Give the idle prefetch a turn before the next gesture. The displayed window must stay put.
            AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
            SystemClock.sleep(300);
            screen.onActivity(a -> {
                assertSame(page, plot().getSnapshot());
                long atFinger = page.globalRow(plot().rowAt(focus[0] * plot().getHeight()));
                assertTrue("lost focus " + atFinger + " vs " + anchor[0],
                        Math.abs(atFinger - anchor[0]) <= 2L * initial);
                assertTrue(page.globalRow(plot().getVisibleStartRow()) <= anchor[0]);
                assertTrue(page.globalRow(plot().getVisibleEndRow()) >= anchor[0]);
            });
        }
        assertTrue(data.takeSnapshot().rowCount() < count);
        rowsCommand(R.string.spg_view_all);
        waitFor("return to fitted overview", () -> state.fitTime && plot().getSnapshot().rowCount() == count
                && plot().getSnapshot().globalRow(plot().getVisibleStartRow()) == 0
                && plot().getSnapshot().globalRow(plot().getVisibleEndRow()) == count - 1);
        assertSame(source, data.archive());
        assertEquals(initial, state.sbin);
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(source.tail().file.getPath())) {
            assertEquals(count, reader.rowCount());
            assertEquals(count - 1, reader.readRow(count - 1).counts[0]);
        }
    }

    private void openPanPage(boolean fromEnd) throws Exception {
        open("Pan", 2400);
        waitFor("overview before manual zoom", () -> plot().getSnapshot().rowCount() == 2400);
        resizeToNativeLines(400);
        rowsCommand(R.string.spg_detail);
        waitFor("raw page", () -> state.sbin == 1 && plot().getSnapshot().stride() == 1
                && plot().getSnapshot().rowCount() == 512);
        screen.onActivity(a -> assertTrue(a.findViewById(fromEnd ? R.id.spgNext : R.id.spgPrevious)
                .performLongClick()));
        waitFor("raw page at requested edge", () -> plot().getSnapshot().firstRow() == (fromEnd ? 1888 : 0)
                && plot().getSnapshot().globalRow(plot().getVisibleStartRow()) == (fromEnd ? 2000 : 0));
    }

    @Test public void catchingForwardFlingKeepsVisibleRowsAndAllowsImmediateReversal() throws Exception {
        catchFling(false);
    }

    @Test public void catchingBackwardFlingKeepsVisibleRowsAndAllowsImmediateReversal() throws Exception {
        catchFling(true);
    }

    private void catchFling(boolean fromEnd) throws Exception {
        untimed(folder, "Pan", 100, 2400, true);
        SpectrogramMemory.trim();
        try {
            openPanPage(fromEnd);
            int direction = fromEnd ? -1 : 1;
            int edge = fromEnd ? 1888 : 112;
            // Keep the worker's page queued until the user has stopped the inertial scroll.
            screen.onActivity(a -> {
                AtomSpectraSpectrogramView v = plot();
                int pitch = v.linePixels();
                long down = SystemClock.uptimeMillis() - 48;
                for (int i = 0; i <= 6; i++) {
                    int action = i == 0 ? MotionEvent.ACTION_DOWN :
                            i == 6 ? MotionEvent.ACTION_UP : MotionEvent.ACTION_MOVE;
                    MotionEvent e = MotionEvent.obtain(down, down + 8L * i, action, 1,
                            (200 - direction * (i - 3) * 50) * pitch, 0);
                    try { assertTrue(v.dispatchTouchEvent(e)); } finally { e.recycle(); }
                }
                assertTrue(v.scrollingTime());
                assertEquals(edge, v.getSnapshot().globalRow(v.getVisibleStartRow()));
                int row = edge + 180;
                float y = v.probeY(row);
                long press = SystemClock.uptimeMillis();
                for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL}) {
                    MotionEvent e = MotionEvent.obtain(press, press, action, v.getWidth() * .5f, y, 0);
                    try { assertTrue(v.dispatchTouchEvent(e)); } finally { e.recycle(); }
                    assertFalse(v.scrollingTime());
                    assertEquals(row, v.getSnapshot().globalRow(v.rowAt(y)));
                }
            });
            test.waitForIdleSync();
            screen.onActivity(a -> {
                assertEquals(edge, plot().getSnapshot().globalRow(plot().getVisibleStartRow()));
                axisStroke(true, -direction * 36 * plot().linePixels(), true, false);
            });
            int first = edge - direction * 36;
            waitFor("reversed without residual fling", () -> !plot().scrollingTime()
                    && plot().getSnapshot().globalRow(plot().getVisibleStartRow()) == first
                    && plot().getSnapshot().globalRow(plot().getVisibleEndRow()) == first + 399);
            screen.onActivity(a -> assertTrue(a.findViewById(fromEnd ? R.id.spgPrevious : R.id.spgNext)
                    .performLongClick()));
            waitFor("opposite end available after interrupt", () ->
                    plot().getSnapshot().globalRow(plot().getVisibleStartRow()) == (fromEnd ? 0 : 2000));
        } finally {
            SpectrogramMemory.reset();
        }
    }

    @Test public void delayedPageReadKeepsTheWholeDragAndReverseReachesTheFirstRow() throws Exception {
        untimed(folder, "Pan", 100, 2400, true);
        SpectrogramMemory.trim();
        try {
            openPanPage(false);
            // Dispatch the whole drag before the worker can publish the first overlapping page.
            for (int direction : new int[]{1, -1}) {
                screen.onActivity(a -> {
                    int pitch = plot().linePixels();
                    float x = .5f * plot().getWidth(), y = (direction > 0 ? 380 : 20) * pitch;
                    long down = SystemClock.uptimeMillis();
                    int[] moves = {0, 100, 215, 360, 360};
                    for (int i = 0; i < moves.length; i++) {
                        int action = i == 0 ? MotionEvent.ACTION_DOWN :
                                i == moves.length - 1 ? MotionEvent.ACTION_UP : MotionEvent.ACTION_MOVE;
                        long time = down + 60L * i + (action == MotionEvent.ACTION_UP ? 200 : 0);
                        MotionEvent e = MotionEvent.obtain(down, time, action,
                                x, y - direction * moves[i] * pitch, 0);
                        try { plot().dispatchTouchEvent(e); } finally { e.recycle(); }
                    }
                });
                int first = direction == 1 ? 360 : 0;
                waitFor("exact position after drag to " + first, () ->
                        plot().getSnapshot().globalRow(plot().getVisibleStartRow()) == first
                                && plot().getSnapshot().globalRow(plot().getVisibleEndRow()) == first + 399);
                screen.onActivity(a -> {
                    assertEquals(1, plot().getSnapshot().stride());
                    assertEquals(2400, plot().getSnapshot().totalRows());
                    assertEquals(first + 100, plot().getSnapshot().globalRow(plot().rowAt(plot().probeY(first + 100))));
                });
            }
            // The second drag starts at the requested page, even if a cancelled
            // gesture intervenes before that page can be shown.
            screen.onActivity(a -> {
                View position = a.findViewById(R.id.spgLocation);
                float from = position.getWidth() * .25f, to = position.getWidth() * .35f;
                float y = position.getHeight() * .4f;
                gesture(position, from, to, y, false);
                gesture(position, from, to, y, true);
                gesture(position, from, to, y, false);
            });
            waitFor("two successive timeline seeks", () ->
                    plot().getSnapshot().globalRow(plot().getVisibleStartRow()) == 480
                            && plot().getSnapshot().globalRow(plot().getVisibleEndRow()) == 879);
            resizeToNativeLines(512);
            screen.onActivity(a -> assertTrue(a.findViewById(R.id.spgPrevious).performLongClick()));
            waitFor("512 lines at start", () -> plot().getSnapshot().firstRow() == 0
                    && plot().getSnapshot().globalRow(plot().getVisibleEndRow()) == 511);
            screen.onActivity(a -> dragTimeline(.25f, .45f));
            waitFor("new page with no pan margin", () -> plot().getSnapshot().firstRow() > 0);
            screen.onActivity(a -> {
                assertEquals(480, plot().getSnapshot().globalRow(plot().getVisibleStartRow()));
                assertEquals(991, plot().getSnapshot().globalRow(plot().getVisibleEndRow()));
            });
        } finally {
            SpectrogramMemory.reset();
        }
    }

    @Test public void altitudeAndSpeedChartsKeepUnitsAndValuesThroughGroupingAndRotation() throws Exception {
        open("First");
        button(R.id.spgMore);
        label(R.string.side_title);
        String[] names = activity.getResources().getStringArray(R.array.side_names);
        text(names[SpectrogramChartsView.ALL]);
        text(names[SpectrogramChartsView.DOSE]);
        text(names[SpectrogramChartsView.ALT]);
        text(names[SpectrogramChartsView.SPEED]);
        label(R.string.water_done);
        int mask = (1 << SpectrogramChartsView.ALT) | (1 << SpectrogramChartsView.SPEED);
        waitFor("height and speed", () -> state.chartMask == mask && plot().rates().width > 0);
        checkLocationCharts(24);
        rowsCommand(R.string.spg_custom);
        fields(1, edits -> edits.get(0).setText("3"));
        label(android.R.string.ok);
        waitFor("three rows per group", () -> plot().getSnapshot().stride() == 3);
        rotate();
        waitFor("location charts restored", () -> state.chartMask == mask
                && plot().rates().width > 0 && plot().getSnapshot().stride() == 3);
        checkLocationCharts(24);
    }

    private void checkLocationCharts(int row) {
        waitFor("location row visible", () -> plot().probeY(row) > 0);
        screen.onActivity(a -> {
            float x = plot().getWidth() - plot().rates().width * .25f;
            gesture(plot(), x, x, plot().probeY(row), false);
            List<String> values = new ArrayList<>();
            plot().rates().drawProbe(new Canvas() {
                @Override public void drawText(String value, float left, float top, Paint paint) {
                    values.add(value);
                }
            });
            String[] units = a.getResources().getStringArray(R.array.side_units);
            java.text.DecimalFormat format = new java.text.DecimalFormat("0.###");
            assertTrue(values.toString(), values.contains(format.format(100) + " " + units[SpectrogramChartsView.ALT]));
            assertTrue(values.toString(), values.contains(format.format(7.2) + " " + units[SpectrogramChartsView.SPEED]));
        });
    }

    @Test public void uncalibratedBandRejectsShortenedSourceThenRecomputesTheSameChannels() throws Exception {
        checkBandAfterTruncation(1);
    }

    @Test public void groupedBandRejectsMissingLastRawRowAndRebuildsThePartialGroup() throws Exception {
        checkBandAfterTruncation(4);
    }

    private void checkBandAfterTruncation(int stride) throws Exception {
        untimed(folder, "Channels", 300, 30, false);
        open("Channels", 30);
        if (stride > 1) {
            rowsCommand(R.string.spg_custom);
            fields(1, edits -> edits.get(0).setText(Integer.toString(stride)));
            label(android.R.string.ok);
            waitFor("grouped uncalibrated page", () -> plot().getSnapshot().stride() == stride);
        }
        button(R.id.spgMore);
        label(R.string.side_title);
        String[] names = activity.getResources().getStringArray(R.array.side_names);
        text(names[SpectrogramChartsView.DOSE]);
        text(names[SpectrogramChartsView.BAND]);
        label(R.string.water_done);
        use("no calibration hint", v -> v instanceof TextView && activity.getString(R.string.spg_band_no_calibration)
                .contentEquals(((TextView) v).getText()), v -> assertTrue(v.isShown()));
        screen.onActivity(a -> assertTrue(window().stream().anyMatch(v -> v instanceof android.widget.RadioButton
                && a.getString(R.string.spg_energy).contentEquals(((TextView) v).getText()) && !v.isEnabled())));
        input("10", "10");
        SpectrogramArchive.Part part = data.archive().tail();
        assertTrue(part.owned);
        File original = new File(part.file.getParentFile(), prefix + "band-original");
        assertFalse(original.exists());
        assertTrue(part.file.renameTo(original));
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(part.file.getPath(), 1024)) {
                // With four rows per group, 29 rows cover all eight group indices
                // but the last group still lacks the final original measurement.
                int remaining = stride == 1 ? 1 : 29;
                for (int i = 0; i < remaining; i++) writer.write(new long[1024], 1000000);
                writer.complete();
            }
            String error = activity.getString(R.string.spectrogram_load_error, "ASWF history changed");
            expectToast(error, () -> label(R.string.spg_band_apply));
            screen.onActivity(a -> {
                assertFalse(state.band.energy);
                assertEquals(10, state.band.low, 0);
                assertEquals(10, state.band.high, 0);
                // Old full-range values must not be presented as a successful band update.
                for (SpectrogramBand.Rates row : plot().getSnapshot().getSegments().get(0).chart)
                    assertTrue(Double.isNaN(row.value(state.band)));
            });
        } finally {
            if (part.file.exists()) assertTrue(part.file.delete());
            assertTrue(original.renameTo(part.file));
        }
        button(R.id.spgMore);
        label(R.string.side_title);
        label(R.string.spg_band_edit_action);
        fields(2, edits -> {
            assertEquals("10", edits.get(0).getText().toString());
            assertEquals("10", edits.get(1).getText().toString());
        });
        label(R.string.spg_band_apply);
        // The worker publishes rows one by one. A ready middle row says nothing
        // about the tail. Wait for this request, then check every numerical result.
        waitFor("all corrected band rows", () -> {
            List<SpectrogramBand.Rates> chart = plot().getSnapshot().getSegments().get(0).chart;
            return !chart.isEmpty() && chart.stream().allMatch(row -> row.matches(state.band));
        });
        screen.onActivity(a -> {
            List<SpectrogramBand.Rates> chart = plot().getSnapshot().getSegments().get(0).chart;
            assertEquals((30 + stride - 1) / stride, chart.size());
            for (int i = 0; i < chart.size(); i++) {
                int first = i * stride, last = Math.min(29, first + stride - 1);
                assertEquals("group " + i, 300 + (first + last) / 2.0, chart.get(i).value(state.band), 0);
            }
        });
    }

    private boolean timelineShows(String startTime, String endTime) {
        View position = activity.findViewById(R.id.spgLocation);
        if (!position.isShown() || position.getWidth() == 0) return false;
        List<String> labels = new ArrayList<>();
        position.draw(new Canvas() {
            @Override public void drawText(String value, float x, float y, Paint paint) {
                labels.add(value);
            }
        });
        return labels.contains(startTime) && labels.contains(endTime);
    }

    @Test public void liveTimelineAdvancesAcrossMinuteAndCancelledSeekDoesNotMoveThePlot() throws Exception {
        File file = new File(app.getCacheDir(), prefix + "Timeline.aswf");
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 1024)) {
            for (int i = 0; i < 299; i++) writeLiveRow(writer, i);
            writer.syncCheckpoint();
            CancellationToken token = new CancellationToken();
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.live = true;
            archive.append(new SpectrogramArchive.Part(file, "timeline", 1024, 299));
            data.replace(archive.window(0, 299, token, ignored -> {}), archive, 0);
            AtomSpectraSpectrogramData.notifyUpdated(app);
            waitFor("timeline before the next minute", () -> plot().getSnapshot().source == archive
                    && timelineShows("10:00", "10:04"));
            assertEquals(256, archive.tail().cachePrefix);
            resizeToNativeLines(150);
            screen.onActivity(a -> assertTrue(a.findViewById(R.id.spgNext).performLongClick()));
            long[] next = writeLiveRow(writer, 299);
            data.addDelta(next, 1, start + 300000L, SCALE, RowTelemetry.EMPTY, start + 299000L);
            AtomSpectraSpectrogramData.notifyUpdated(app);
            waitFor("updated timeline using confirmed prefix", () -> plot().getSnapshot().totalRows() == 300
                    && timelineShows("10:00", "10:05"));
            screen.onActivity(a -> {
                View position = a.findViewById(R.id.spgLocation);
                float from = position.getWidth() * .75f, to = position.getWidth() * .5f;
                assertEquals(150, plot().getSnapshot().globalRow(plot().getVisibleStartRow()));
                gesture(position, from, to, position.getHeight() * .4f, true);
                assertEquals(150, plot().getSnapshot().globalRow(plot().getVisibleStartRow()));
                assertTrue(data.followsTail());
                gesture(position, from, to, position.getHeight() * .4f, false);
                assertEquals(75, plot().getSnapshot().globalRow(plot().getVisibleStartRow()));
                assertEquals(224, plot().getSnapshot().globalRow(plot().getVisibleEndRow()));
                assertFalse(data.followsTail());
                for (int extra : new int[]{0, 1}) {
                    int chrome = plot().getHeight() - plot().spectrogramPlotHeightPx(plot().getHeight());
                    int height = chrome + 149 * plot().linePixels() + extra;
                    plot().layout(0, 0, plot().getWidth(), height);
                    long first = plot().getSnapshot().globalRow(plot().getVisibleStartRow());
                    long last = plot().getSnapshot().globalRow(plot().getVisibleEndRow());
                    assertEquals(149 + extra, last - first + 1);
                    float dx = position.getWidth() * .1f;
                    gesture(position, to, to + dx, position.getHeight() * .4f, false);
                    assertEquals(first + 30, plot().getSnapshot().globalRow(plot().getVisibleStartRow()));
                    assertEquals(last + 30, plot().getSnapshot().globalRow(plot().getVisibleEndRow()));
                    gesture(position, to + dx, to, position.getHeight() * .4f, false);
                    assertEquals(first, plot().getSnapshot().globalRow(plot().getVisibleStartRow()));
                }
            });
            writer.complete();
        } finally {
            screen.close();
            screen = null;
            data.clear();
            if (file.exists()) assertTrue(file.delete());
        }
    }

    private void resizeToNativeLines(int lines) {
        screen.onActivity(a -> {
            int height = plot().getHeight();
            int graph = plot().spectrogramPlotHeightPx(height);
            // linePixels() can be stretched by "Show all" or an interval. Capacity
            // always counts native rows, even during the last frame of an auto-fit.
            int pitch = graph / plot().linesPerScreen();
            assertTrue("native pitch", pitch > 0 && graph % plot().linesPerScreen() < pitch);
            ViewGroup.LayoutParams params = plot().getLayoutParams();
            params.height = height - graph + lines * pitch;
            plot().setLayoutParams(params);
        });
        waitFor(lines + " native lines", () -> plot().linesPerScreen() == lines && !plot().partialLastLine());
    }

    private void dragTimeline(float from, float to) {
        View position = activity.findViewById(R.id.spgLocation);
        gesture(position, from * position.getWidth(), to * position.getWidth(),
                position.getHeight() * .4f, false);
    }

    private void replaceTimelineFinger(boolean beginDrag, boolean liftFirst) {
        View view = activity.findViewById(R.id.spgLocation);
        replaceFinger(view, .1f * view.getWidth(), (beginDrag ? .4f : .1f) * view.getWidth(),
                .9f * view.getWidth(), liftFirst);
    }

    private void replaceFinger(View view, float from, float to, float other, boolean liftFirst) {
        long down = SystemClock.uptimeMillis();
        int[] actions = {MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_POINTER_DOWN | 256,
                MotionEvent.ACTION_POINTER_UP | (liftFirst ? 0 : 256), MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP};
        for (int step = 0; step < actions.length; step++) {
            int count = step == 2 || step == 3 ? 2 : 1;
            MotionEvent.PointerProperties[] pointers = new MotionEvent.PointerProperties[count];
            MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[count];
            for (int i = 0; i < count; i++) {
                int id = step >= 4 && liftFirst ? 1 : i;
                pointers[i] = new MotionEvent.PointerProperties();
                pointers[i].id = id;
                pointers[i].toolType = MotionEvent.TOOL_TYPE_FINGER;
                coords[i] = new MotionEvent.PointerCoords();
                coords[i].x = id == 1 ? other : step > 0 ? to : from;
                coords[i].y = view.getHeight() * .4f;
            }
            MotionEvent event = MotionEvent.obtain(down, down + step * 20L, actions[step],
                    count, pointers, coords, 0, 0, 1, 1, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
            try { assertTrue(view.dispatchTouchEvent(event)); } finally { event.recycle(); }
        }
    }

    @Test public void secondTouchOnTimelineCancelsDragAndDoesNotSeekWhenTheFirstFingerLifts() throws Exception {
        untimed(folder, "Contacts", 200, 301, true);
        open("Contacts", 301);
        waitFor("loaded timeline", () -> plot().getSnapshot().rowCount() == 301);
        resizeToNativeLines(100);
        rowsCommand(R.string.spg_custom);
        replaceSingleNumber("2");
        label(android.R.string.ok);
        waitFor("manual scale", () -> !state.fitTime && plot().getSnapshot().stride() == 2);
        screen.onActivity(a -> {
            assertTrue(a.findViewById(R.id.spgPrevious).performLongClick());
            for (boolean drag : new boolean[]{false, true}) {
                for (boolean first : new boolean[]{true, false}) {
                    replaceTimelineFinger(drag, first);
                    assertEquals("two-finger contact moved the timeline", 0,
                            plot().getSnapshot().globalRow(plot().getVisibleStartRow()));
                    assertEquals(199, plot().getSnapshot().globalRow(plot().getVisibleEndRow()));
                }
            }
        });
        test.waitForIdleSync();
        assertTrue("gesture opened the time-range editor", activity.hasWindowFocus());
        screen.onActivity(a -> {
            dragTimeline(.1f, .95f);
            assertEquals(300, plot().getSnapshot().globalRow(plot().getVisibleEndRow()));
            dragTimeline(.95f, .1f);
            assertEquals(0, plot().getSnapshot().globalRow(plot().getVisibleStartRow()));
        });
    }

    @Test public void timelineReachesTheLastPartialGroupAndReturnsToTheStart() throws Exception {
        untimed(folder, "Tail", 100, 301, true);
        open("Tail", 301);
        waitFor("complete recording", () -> plot().getSnapshot().rowCount() == 301);
        resizeToNativeLines(100);
        rowsCommand(R.string.spg_custom);
        fields(1, edits -> edits.get(0).setText("2"));
        label(android.R.string.ok);
        waitFor("two rows per group", () -> !state.fitTime && plot().getSnapshot().stride() == 2);
        screen.onActivity(a -> {
            assertTrue(a.findViewById(R.id.spgPrevious).performLongClick());
            assertEquals(0, plot().getSnapshot().globalRow(plot().getVisibleStartRow()));
            assertEquals(199, plot().getSnapshot().globalRow(plot().getVisibleEndRow()));
            dragTimeline(.1f, .95f);
            assertEquals(300, plot().getSnapshot().globalRow(plot().getVisibleEndRow()));
            assertFalse(a.findViewById(R.id.spgNext).isEnabled());
            dragTimeline(.95f, .1f);
            assertEquals(0, plot().getSnapshot().globalRow(plot().getVisibleStartRow()));
        });
    }

    @Test public void twoPinchesCenteredOnThePauseKeepBothPartsAndExportOnlyTheSelectedRows() throws Exception {
        withPausedArchive(() -> {
            rowsCommand(R.string.spg_view_all);
            waitFor("both parts fitted with a gap", () -> state.fitTime && state.sbin >= 4
                    && plot().probeY(199) > 0 && plot().probeY(200) > 0);
            select(false, "10:03:15", "10:04:25", 195, 204);
            int before = state.sbin;
            SpectrogramWindowLoader worker = navigationWorker();
            CountDownLatch blocked = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            worker.execute(() -> {
                blocked.countDown();
                try { release.await(10, TimeUnit.SECONDS); }
                catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
            });
            try {
                assertTrue(blocked.await(5, TimeUnit.SECONDS));
                screen.onActivity(a -> {
                    float left = plot().probeY(199), right = plot().probeY(200);
                    assertTrue("pause band", right - left >= 1.9f * plot().linePixels());
                    float focus = (left + right) / (2 * plot().getHeight());
                    SpectrogramZoomTest.startPinch(plot(), false, true, .10f, .22f, focus, focus, () -> {}).run();
                    Runnable finish = SpectrogramZoomTest.startPinch(plot(), false, true, .055f, .28f,
                            focus, focus, () -> {});
                    plot().draw(new Canvas());
                    assertEquals(195, plot().sliceFirst());
                    assertEquals(204, plot().sliceLast());
                    finish.run();
                });
            } finally { release.countDown(); }
            awaitNavigationFrame(worker);
            waitFor("second gesture reaches raw rows from " + before, () -> !state.fitTime && state.sbin == 1
                    && plot().getSnapshot().stride() == 1 && plot().probeY(199) > 0 && plot().probeY(200) > 0);
            screen.onActivity(a -> {
                assertEquals(195, plot().sliceFirst());
                assertEquals(204, plot().sliceLast());
                assertEquals(2 * plot().linePixels(), plot().probeY(200) - plot().probeY(199), 1f);
            });
            button(R.id.buttonExportSpectrum);
            fields(1, edits -> edits.get(0).setText(prefix + "BothParts"));
            label(R.string.spg_save);
            waitFor("export from both parts", () -> activity.hasWindowFocus()
                    && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
            DocumentFile file = folder.findFile(prefix + "BothParts.txt");
            assertNotNull(file);
            SpectrumFileAS saved = new SpectrumFileAS();
            saved.loadSpectrum(file.getUri(), app);
            assertEquals(1, saved.spectrumCount());
            Spectrum sum = saved.getSpectrum(0);
            long[] expected = new long[1024];
            Arrays.fill(expected, 5L * (198 + 263)); // 196..200 and 261..265
            expected[0] = 30;
            expected[1023] = 7770;
            assertArrayEquals(expected, sum.getDataArray());
            assertEquals(10, sum.getSpectrumTime(), 1.e-9);
            assertEquals(start + 265000L, sum.getSpectrumDate());
            assertArrayEquals(SCALE, sum.getSpectrumCalibration().getCoeffArray(), 0);
        });
    }

    @Test public void timelineCrossesAPauseWithoutShiftingTheRequestedFirstRow() throws Exception {
        withPausedArchive(() -> {
            screen.onActivity(a -> {
                assertTrue(a.findViewById(R.id.spgPrevious).performLongClick());
                assertEquals(0, plot().getSnapshot().globalRow(plot().getVisibleStartRow()));
                assertEquals(99, plot().getSnapshot().globalRow(plot().getVisibleEndRow()));
                dragTimeline(.1f, .5f);
                assertEquals(160, plot().getSnapshot().globalRow(plot().getVisibleStartRow()));
                assertEquals(258, plot().getSnapshot().globalRow(plot().getVisibleEndRow()));
                dragTimeline(.5f, .7f);
                assertEquals(240, plot().getSnapshot().globalRow(plot().getVisibleStartRow()));
                assertEquals(339, plot().getSnapshot().globalRow(plot().getVisibleEndRow()));
            });
        });
    }

    @Test public void backgroundBeforePauseAndSignalAfterItSurviveTimelineRoundTrip() throws Exception {
        withPausedArchive(() -> {
            // The second file starts 260 seconds after the first, at global row 200.
            select(false, "10:05:10", "10:05:20", 250, 259);
            select(true, "10:00:20", "10:00:25", 20, 24);
            screen.onActivity(a -> {
                assertTrue(a.findViewById(R.id.spgPrevious).performLongClick());
                assertEquals(0, plot().getSnapshot().globalRow(plot().getVisibleStartRow()));
                dragTimeline(.1f, .7f);
                assertEquals(240, plot().getSnapshot().globalRow(plot().getVisibleStartRow()));
                assertEquals(250, plot().sliceFirst());
                assertEquals(259, plot().sliceLast());
                assertEquals(20, plot().regionEdge(true, true));
                assertEquals(24, plot().regionEdge(true, false));
                dragTimeline(.7f, .1f);
                assertEquals(0, plot().getSnapshot().globalRow(plot().getVisibleStartRow()));
                assertEquals(250, plot().sliceFirst());
                assertEquals(259, plot().sliceLast());
                assertEquals(20, plot().regionEdge(true, true));
                assertEquals(24, plot().regionEdge(true, false));
            });
            button(R.id.buttonExportSpectrum);
            String name = prefix + "RoundTrip";
            fields(1, edits -> edits.get(0).setText(name));
            label(R.string.spg_save);
            waitFor("signal and background exported", () -> activity.hasWindowFocus()
                    && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
            assertFile(name, 310, 320);
            assertFile(name + "-bg", 20, 25);
        });
    }

    private interface PausedAction { void run() throws Exception; }

    private void withPausedArchive(PausedAction action) throws Exception {
        SpectrogramArchive source = new SpectrogramArchive();
        CancellationToken token = new CancellationToken();
        File[] files = { new File(app.getCacheDir(), prefix + "Before.aswf"),
                new File(app.getCacheDir(), prefix + "After.aswf") };
        try {
            for (int part = 0; part < files.length; part++) {
                File file = files[part];
                try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 1024)) {
                    for (int i = 0; i < 200; i++) writeLiveRow(writer, part * 260 + i);
                    writer.complete();
                }
                source.append(new SpectrogramArchive.Part(file, 8, token));
            }
            data.replace(source.window(0, 400, token, ignored -> {}), source, 0);
            screen.onActivity(a -> {
                state.onNewRecording(source.id);
                state.autoScroll = state.fitTime = false;
                state.compactGaps = true;
            });
            AtomSpectraSpectrogramData.notifyUpdated(app);
            waitFor("two parts", () -> plot().getSnapshot().source == source);
            resizeToNativeLines(100);
            action.run();
        } finally {
            screen.close();
            screen = null;
            data.clear();
            for (File file : files) if (file.exists()) assertTrue(file.delete());
        }
    }

    @Test public void recordingSettingsClampIntervalAndCloseTogetherAfterTheFolderIsLost() throws Exception {
        open("First");
        File local = app.getCacheDir();
        int max = Constants.SPG_DELTA_DURATION_MAX;
        prefs.edit().putString(CONF_DIRECTORY_SELECTED, Uri.fromFile(local).toString())
                .putInt(CONF_SPG_DELTA_DURATION, max).apply();
        button(R.id.spgMore);
        label(R.string.spectrogram_settings);
        use("local folder", v -> v.getId() == R.id.spgRecordLocation,
                v -> assertEquals(app.getString(R.string.spg_record_location, local.getPath()),
                        ((TextView) v).getText().toString()));
        button(R.id.incAutosaveNameButton);
        assertEquals(max, SpectrogramIntervalSetting.read(prefs));
        button(R.id.decAutosaveNameButton);
        int next = max - Constants.SPG_DELTA_DURATION_MIN;
        assertEquals(next, SpectrogramIntervalSetting.read(prefs));
        use("reduced interval", v -> v.getId() == R.id.spgDeltaDurationText,
                v -> assertEquals(app.getString(R.string.settings_spg_delta_duration, next),
                        ((TextView) v).getText().toString()));
        test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
        waitFor("after file location", () -> activity.hasWindowFocus());
        prefs.edit().putString(CONF_DIRECTORY_SELECTED, "content://invalid/document/removed").apply();
        button(R.id.spgMore);
        label(R.string.spectrogram_settings);
        use("missing location", v -> v.getId() == R.id.spgRecordLocation, v ->
                assertEquals(app.getString(R.string.spg_record_location, app.getString(R.string.error_working_dir_not_set)),
                        ((TextView) v).getText().toString()));
        use("draft name", v -> v.getId() == R.id.spgRecordingName,
                v -> ((EditText) v).setText("  Interval run  "));
        app.sendBroadcast(new Intent(Constants.ACTION.ACTION_CLOSE_SPECTROGRAM).setPackage(app.getPackageName()));
        waitFor("archive and settings closed", () -> activity.isDestroyed()
                && window().stream().noneMatch(v -> v.getId() == R.id.spgRecordingName));
        assertEquals("Interval run", prefs.getString(SpectrogramName.PREFERENCE, null));
        assertEquals(next, SpectrogramIntervalSetting.read(prefs));
        assertNotNull(folder.findFile(prefix + "First.aswf"));
    }

    private boolean expandedStatus(int message) {
        for (View v : window()) if (v instanceof AtomSpectraSpectrogramPreviewView
                && v.getId() != R.id.viewSpectrogramPreview && v.getHeight() > 0) {
            List<String> labels = new ArrayList<>();
            v.draw(new Canvas() {
                @Override public void drawText(String value, float x, float y, Paint paint) { labels.add(value); }
            });
            return labels.contains(app.getString(message));
        }
        return false;
    }

    @Test public void expandedComparisonRejectsLostInputAndRetriesWithTheVisibleChannelRange() throws Exception {
        open("First");
        select(false, "10:00:20", "10:00:40", 20, 39);
        select(true, "10:00:02", "10:00:07", 2, 6);
        curves(view -> assertTrue(view.canCombine()));
        button(R.id.spgMore);
        label(R.string.smenu_energy);
        input("101.25", "325.75");
        label(android.R.string.ok);
        waitFor("cropped heat map", () -> activity.hasWindowFocus() && state.energyRequest != null
                && plot().getVisibleStartChannel() > 0 && plot().getVisibleEndChannel() < 1023);
        int[] bounds = new int[2];
        screen.onActivity(a -> {
            bounds[0] = plot().getVisibleStartChannel();
            bounds[1] = plot().getVisibleEndChannel();
        });
        SpectrogramArchive.Part part = data.archive().tail();
        assertTrue(part.owned);
        File offline = new File(part.file.getParentFile(), prefix + "Compare.offline");
        assertTrue(part.file.renameTo(offline));
        try {
            button(R.id.spvExpand);
            waitFor("read failure in expanded view", () -> expandedStatus(R.string.event_no_data));
            waitFor("export blocked on failure", () -> window().stream().anyMatch(v ->
                    app.getString(R.string.spg_save_title).contentEquals(String.valueOf(v.getContentDescription()))
                            && !v.isEnabled()));
            button(R.id.buttonPreviewToggle);
            waitFor("inline view after failure", () -> activity.hasWindowFocus());
        } finally {
            assertTrue(offline.renameTo(part.file));
        }
        button(R.id.spvExpand);
        waitFor("expanded curves instead of inline preview", () -> !activity.hasWindowFocus());
        curves(view -> {
            assertNotEquals(R.id.viewSpectrogramPreview, view.getId());
            assertEquals(bounds[0], view.zoomFirst());
            assertEquals(bounds[1] - bounds[0] + 1, view.zoomWidth());
        });
        use("save enabled after retry", v -> app.getString(R.string.spg_save_title)
                .contentEquals(String.valueOf(v.getContentDescription())), v -> assertTrue(v.isEnabled()));
        inspectCurve(SpectrogramComparison.Mode.DIFFERENCE, 25.5);
        button(R.id.buttonPreviewToggle);
        waitFor("same slice after retry", () -> activity.hasWindowFocus()
                && plot().sliceFirst() == 20 && plot().sliceLast() == 39);
    }

    @Test public void emptyPlotOffersPaletteAndScaleWithoutRateControlsBeforeFirstOpen() throws Exception {
        waitFor("empty plot", () -> plot().getSnapshot() != null && plot().getSnapshot().rowCount() == 0);
        button(R.id.spgMore);
        label(R.string.display_group);
        use("display preferences", v -> v instanceof TextView
                && app.getString(R.string.smenu_scale).contentEquals(((TextView) v).getText()), v -> {
            for (View control : window()) {
                assertFalse(control instanceof EditText);
                assertFalse(control instanceof CheckBox);
                assertNotEquals("RangeBar", control.getClass().getSimpleName());
            }
            click(v);
        });
        label(R.string.smenu_sqrt);
        label(R.string.spectrogram_palette);
        label(R.string.smenu_lime);
        label(R.string.water_done);
        waitFor("choice saved", () -> activity.hasWindowFocus() && "sqrt".equals(prefs.getString(CONF_SPG_SCALE, ""))
                && "lime".equals(prefs.getString(CONF_SPG_PALETTE, "")));
        open("First");
        assertEquals("sqrt", state.scale);
        assertEquals("lime", state.palette);
        button(R.id.spgScaleInfo);
        fields(2, edits -> assertEquals(2, edits.size()));
        label(R.string.water_done);
    }

    private void narrowComparisonPanel() {
        int width = Math.round(320 * activity.getResources().getDisplayMetrics().density);
        use("comparison panel", v -> v.getId() == R.id.spgControlPanel, v -> {
            ViewGroup.LayoutParams params = v.getLayoutParams();
            params.width = width;
            v.setLayoutParams(params);
        });
        waitFor("comparison at 320 dp", () -> window().stream().anyMatch(v ->
                v.getId() == R.id.spgControlPanel && v.getWidth() == width && !v.isLayoutRequested()));
    }

    private void assertPeriodFits(TextView label) {
        android.text.Layout layout = label.getLayout();
        assertNotNull(layout);
        assertEquals(label.length(), layout.getLineEnd(layout.getLineCount() - 1));
        assertEquals(label.getText().toString(), 0, layout.getEllipsisCount(layout.getLineCount() - 1));
        assertTrue("period height", layout.getHeight() <= label.getHeight()
                - label.getCompoundPaddingTop() - label.getCompoundPaddingBottom());
    }

    @Test public void overnightComparisonShowsBothDatesAndRefusesSubtractionAcrossCalibrations() throws Exception {
        start += (14 * 60 - 1) * 60000L;
        writeRecording("Overnight", 0, ROWS, i -> 0L, i -> i < 20 ? new double[]{0, 2} : SCALE);
        open("Overnight");
        button(R.id.spgSelect);
        waitFor("draw across midnight", () -> plot().sliceArmed() && plot().probeY(80) > 0);
        drawRows(30, 80, false);
        waitFor("overnight signal", () -> plot().sliceFirst() == 30 && plot().sliceLast() == 80);
        button(R.id.spgBackground);
        waitFor("draw on a different grid", () -> plot().sliceArmed() && plot().pickingBackground());
        drawRows(2, 12, false);
        waitFor("earlier background", () -> plot().regionEdge(true, true) == 2 && plot().regionEdge(true, false) == 12);
        button(R.id.buttonPreviewToggle);
        button(R.id.spvExpand);
        for (int pass = 0; pass < 2; pass++) {
            use("both dates in comparison", v -> v.getId() == R.id.spgSelect && v instanceof TextView
                    && ((TextView) v).getText().toString().contains("14.12 23:59 – 15.12 00:00"), v -> {});
            narrowComparisonPanel();
            use("overnight signal", v -> v.getId() == R.id.spgSelect, v -> assertPeriodFits((TextView) v));
            chooseCurve(SpectrogramComparison.Mode.DIFFERENCE);
            waitFor("grid mismatch", () -> expandedStatus(R.string.event_no_data)
                    && window().stream().anyMatch(v -> v instanceof TextView
                    && app.getString(R.string.event_bad_grid).contentEquals(((TextView) v).getText())));
            chooseCurve(SpectrogramComparison.Mode.SLICE);
            waitFor("signal can still be read", () -> window().stream().anyMatch(v ->
                    v instanceof AtomSpectraSpectrogramPreviewView && v.getId() != R.id.viewSpectrogramPreview
                            && ((AtomSpectraSpectrogramPreviewView) v).zoomWidth() == 1024)
                    && !expandedStatus(R.string.event_no_data));
            if (pass == 0) rotate();
        }
        button(R.id.buttonPreviewToggle);
        waitFor("both selections retained", () -> activity.hasWindowFocus() && plot().sliceFirst() == 30
                && plot().sliceLast() == 80 && plot().regionEdge(true, false) == 12);
    }

    @Test public void displayDraftCannotCommitAfterTheRecordingHasBeenReplaced() throws Exception {
        open("First");
        String initial = state.palette;
        String oldPreference = prefs.getString(CONF_SPG_PALETTE, null);
        button(R.id.spgScaleInfo);
        label(R.string.spectrogram_palette);
        label("lime".equals(initial) ? R.string.smenu_gray : R.string.smenu_lime);
        waitFor("uncommitted palette", () -> !initial.equals(state.palette));
        use("commit after closing the recording", v -> v instanceof TextView
                && app.getString(R.string.water_done).contentEquals(((TextView) v).getText()), v -> {
            data.clear();
            click(v);
            AtomSpectraSpectrogramData.notifyUpdated(app);
        });
        waitFor("stale editor closed", () -> activity.hasWindowFocus() && plot().getSnapshot().source == null);
        assertEquals(oldPreference, prefs.getString(CONF_SPG_PALETTE, null));
        assertEquals(initial, state.palette);
        open("First");
        assertEquals(initial, state.palette);
        assertEquals(ROWS, data.archive().total);
    }

    @Test public void paletteDraftCannotCommitAgainstNonEmptyReplacementAndKeepsVisibleScale() throws Exception {
        open("First");
        String palette = state.palette;
        String scale = state.scale;
        boolean autoRange = state.autoRange;
        boolean visibleChannels = state.visibleChannelsOnly;
        boolean backgroundVisible = state.backgroundVisible;
        Map<String, ?> savedPreferences = prefs.getAll();
        int[] ramp = plot().paletteColors().clone();
        double colorLow = plot().colorLow(), colorHigh = plot().colorHigh();
        String draftPalette = "ocean".equals(palette) ? "lime" : "ocean";
        int draftPaletteName = "ocean".equals(palette) ? R.string.smenu_lime : R.string.spectrogram_palette_ocean;
        File file = new File(app.getCacheDir(), prefix + "PaletteReplacement.aswf");
        try {
            int rows = 12;
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 1024)) {
                for (int i = 0; i < rows; i++) writeLiveRow(writer, ROWS - rows + i);
                writer.complete();
            }
            CancellationToken token = new CancellationToken();
            SpectrogramArchive replacement = new SpectrogramArchive();
            replacement.append(new SpectrogramArchive.Part(file, 8, token));
            assertEquals(rows, replacement.total);
            AtomSpectraSpectrogramData loaded = replacement.window(0, rows, token, ignored -> {});
            button(R.id.spgScaleInfo);
            label(R.string.spectrogram_palette);
            label(draftPaletteName);
            waitFor("uncommitted palette preview", () -> draftPalette.equals(state.palette)
                    && !Arrays.equals(ramp, plot().paletteColors()));
            int[] preview = plot().paletteColors().clone();
            use("stale palette commit after non-empty replacement", v -> v instanceof TextView
                    && app.getString(R.string.water_done).contentEquals(((TextView) v).getText()), v -> {
                data.replace(loaded, replacement, 0);
                assertSame(replacement, data.archive());
                assertEquals(rows, data.archive().total);
                click(v);
                AtomSpectraSpectrogramData.notifyUpdated(app);
            });
            waitFor("non-empty replacement shown with original palette", () -> activity.hasWindowFocus()
                    && plot().getSnapshot().source == replacement
                    && plot().getSnapshot().totalRows() == rows
                    && Arrays.equals(ramp, plot().paletteColors()));
            screen.onActivity(a -> {
                assertSame(replacement, data.archive());
                assertSame(replacement, plot().getSnapshot().source);
                assertEquals(rows, plot().getSnapshot().totalRows());
                assertEquals(rows, data.archive().total);
                assertArrayEquals(ramp, plot().paletteColors());
                assertFalse("draft ramp must not remain visible", Arrays.equals(preview, plot().paletteColors()));
                assertEquals(colorLow, plot().colorLow(), 0);
                assertEquals(colorHigh, plot().colorHigh(), 0);
            });
            assertEquals(palette, state.palette);
            assertEquals(scale, state.scale);
            assertEquals(autoRange, state.autoRange);
            assertEquals(visibleChannels, state.visibleChannelsOnly);
            assertEquals(backgroundVisible, state.backgroundVisible);
            Map<String, ?> after = prefs.getAll();
            for (String key : new String[]{CONF_SPG_PALETTE, CONF_SPG_SCALE, SpectrogramUIViewState.AUTO_RANGE,
                    SpectrogramUIViewState.VISIBLE_CHANNELS, CONF_SPG_BACKGROUND_VISIBLE})
                assertEquals("preference " + key, savedPreferences.get(key), after.get(key));
        } finally {
            screen.close();
            screen = null;
            data.clear();
            if (file.exists()) assertTrue(file.delete());
        }
    }

    private void zoomIntoArchive() throws Exception {
        int count = 2400;
        writeRecording("OverviewGestures", 0, count);
        open("OverviewGestures", count);
        rowsCommand(R.string.spg_view_all);
        waitFor("initial overview", () -> state.fitTime && plot().getSnapshot().rowCount() == count
                && plot().getSnapshot().stride() >= 3);
        int original = state.sbin;
        screen.onActivity(a -> SpectrogramZoomTest.startPinch(plot(), false, true,
                .12f, .22f, .48f, .48f, () -> {}).run());
        waitFor("zoomed page", () -> !state.fitTime && state.sbin > 1 && state.sbin < original
                && plot().getSnapshot().stride() == state.sbin);
    }

    private void startOverviewPinch() {
        SpectrogramZoomTest.startPinch(plot(), false, false, .045f, .28f, .48f, .48f, () -> {}).run();
        assertTrue("overview pending", activity.findViewById(R.id.spgOverviewStatus).isShown());
    }

    @Test public void replacingALiftedFingerDuringOverviewCannotInventAnotherTimeZoom() throws Exception {
        zoomIntoArchive();
        screen.onActivity(a -> {
            // Both gestures finish in one UI turn, before the loader can publish the overview.
            startOverviewPinch();
            replaceStationaryFinger(plot(), false, false);
        });
        awaitNavigationFrame(navigationWorker());
        screen.onActivity(a -> {
            assertTrue("motionless replacement changed the overview", state.fitTime);
            assertEquals(0, plot().getSnapshot().globalRow(plot().getVisibleStartRow()));
            assertEquals(2399, plot().getSnapshot().globalRow(plot().getVisibleEndRow()));
            SpectrogramZoomTest.startPinch(plot(), false, true, .08f, .24f, .5f, .5f, () -> {}).run();
        });
        waitFor("fresh pinch after lifting all fingers", () -> !state.fitTime && state.fitChannels);
    }

    @Test public void dragFirstDetectedOnReleaseInterruptsPendingPinchOverview() throws Exception {
        zoomIntoArchive();
        button(R.id.spgScaleInfo);
        if (!state.autoRange) label(R.string.water_auto);
        label(R.string.water_done);
        waitFor("initial automatic range", () -> state.autoRange && activity.hasWindowFocus()
                && state.colorFirst == plot().getSnapshot().globalRow(plot().getVisibleStartRow()));
        int bin = state.sbin;
        long first = plot().getSnapshot().globalRow(plot().getVisibleStartRow());
        screen.onActivity(a -> {
            startOverviewPinch();
            releaseInsidePlot(SystemClock.uptimeMillis(), 0, plot().getHeight() / 8);
            assertFalse("drag did not cancel fit", a.findViewById(R.id.spgOverviewStatus).isShown());
        });
        awaitNavigationFrame(navigationWorker());
        screen.onActivity(a -> {
            assertFalse(state.fitTime);
            assertEquals(bin, state.sbin);
            assertTrue("visible interval did not move", plot().getSnapshot().globalRow(plot().getVisibleStartRow()) > first);
            assertFalse(a.findViewById(R.id.probeBar).isShown());
        });
        waitFor("automatic color scale after releasing the drag", () -> state.autoRange
                && state.colorFirst == plot().getSnapshot().globalRow(plot().getVisibleStartRow())
                && state.colorLast == plot().getSnapshot().globalRow(plot().getVisibleEndRow())
                && plot().colorHigh() == plot().visibleMaximum());
    }

    @Test public void energyAxisChosenAtDownSurvivesMovingOntoPendingOverview() throws Exception {
        zoomIntoArchive();
        screen.onActivity(a -> {
            startOverviewPinch();
            diagonalAxisPinch(PinchStart.LEAVE_ENERGY_AXIS);
        });
        assertOverviewWithChannelZoom();
    }

    @Test public void horizontalPinchOnPendingOverviewStaysHorizontalAfterLargerVerticalMotion() throws Exception {
        zoomIntoArchive();
        screen.onActivity(a -> {
            startOverviewPinch();
            diagonalAxisPinch(PinchStart.HORIZONTAL_MOVEMENT);
        });
        assertOverviewWithChannelZoom();
    }

    private void assertOverviewWithChannelZoom() throws Exception {
        awaitNavigationFrame(navigationWorker());
        assertTrue("energy gesture changed time scale", state.fitTime);
        waitFor("zoomed channels", () -> !state.fitChannels && !plot().snappingChannels());
        screen.onActivity(a -> {
            assertEquals(0, plot().getSnapshot().globalRow(plot().getVisibleStartRow()));
            assertEquals(2399, plot().getSnapshot().globalRow(plot().getVisibleEndRow()));
        });
    }

    @Test public void thirdContactCancelsTheSecondPinchWhileTheOverviewLoads() throws Exception {
        zoomIntoArchive();
        screen.onActivity(a -> {
            startOverviewPinch();
            replaceStationaryFinger(plot(), true);
        });
        awaitNavigationFrame(navigationWorker());
        screen.onActivity(a -> {
            assertTrue(state.fitChannels);
            assertTrue(state.fitTime);
            assertFalse(plot().snappingChannels());
            assertFalse(a.findViewById(R.id.probeBar).isShown());
            diagonalAxisPinch(PinchStart.ENERGY_AXIS);
        });
        assertOverviewWithChannelZoom();
    }

    @Test public void diagonalDragCancelsOverviewAtTouchSlopAndKeepsTheTimeBin() throws Exception {
        zoomIntoArchive();
        int bin = state.sbin;
        long first = plot().getSnapshot().globalRow(plot().getVisibleStartRow());
        int offset = state.verticalOffsetPx;
        int pitch = state.pinchBin;
        screen.onActivity(a -> {
            startOverviewPinch();
            int slop = android.view.ViewConfiguration.get(a).getScaledTouchSlop();
            int dx = Math.round(slop * .75f), dy = Math.round(slop * .85f);
            assertTrue(Math.hypot(dx, dy) > slop && dx < dy && dy < slop);
            float x = .46f * plot().getWidth(), y = .45f * plot().getHeight();
            long down = SystemClock.uptimeMillis();
            int[] actions = {MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_MOVE,
                    MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP};
            for (int i = 0; i < actions.length; i++) {
                float distance = i < 3 ? i * .2f : 1;
                MotionEvent event = MotionEvent.obtain(down, down + i * 40L, actions[i],
                        x - dx * distance, y - dy * distance, 0);
                try { assertTrue(plot().dispatchTouchEvent(event)); } finally { event.recycle(); }
                assertEquals("overview at sample " + i, i < 3, a.findViewById(R.id.spgOverviewStatus).isShown());
            }
            assertEquals("cancelled overview lost the displayed pitch", pitch, state.pinchBin);
            assertTrue(state.verticalOffsetPx > offset);
        });
        awaitNavigationFrame(navigationWorker());
        screen.onActivity(a -> {
            assertFalse(state.fitTime);
            assertTrue(state.fitChannels);
            assertEquals(bin, state.sbin);
            long now = plot().getSnapshot().globalRow(plot().getVisibleStartRow());
            assertTrue("time moved backwards from " + first + " to " + now, now > first);
        });
    }

    @Test public void timeAxisPinchCanReplacePendingOverviewDespiteLargerHorizontalMotion() throws Exception {
        zoomIntoArchive();
        screen.onActivity(a -> {
            startOverviewPinch();
            diagonalAxisPinch(PinchStart.TIME_AXIS);
            assertFalse("second pinch superseded the overview", a.findViewById(R.id.spgOverviewStatus).isShown());
        });
        awaitNavigationFrame(navigationWorker());
        screen.onActivity(a -> {
            assertFalse(state.fitTime);
            assertTrue(state.fitChannels);
            assertFalse(plot().snappingChannels());
            assertTrue(plot().getSnapshot().globalRow(plot().getVisibleEndRow()) < 2399);
        });
    }

    @Test public void cancelledSecondPinchAcrossPauseKeepsFirstZoomAndExactSliceWhenReaderCatchesUp() throws Exception {
        int count = 2400;
        writeRecording("TwoGestures", 0, count, i -> i >= 1200 ? 60000L : 0L);
        open("TwoGestures", count);
        rowsCommand(R.string.spg_view_all);
        waitFor("fitted archive with pause", () -> state.fitTime && plot().getSnapshot().rowCount() == count
                && plot().getSnapshot().stride() >= 3);
        select(false, "10:19:55", "10:21:05", 1195, 1204);
        int original = state.sbin;
        SpectrogramWindowLoader worker = navigationWorker();
        CountDownLatch hold = new CountDownLatch(1);
        CountDownLatch started = new CountDownLatch(1);
        worker.execute(() -> {
            started.countDown();
            try { hold.await(10, TimeUnit.SECONDS); }
            catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
        });
        try {
            assertTrue(started.await(5, TimeUnit.SECONDS));
            screen.onActivity(a -> {
                AtomSpectraSpectrogramData.Snapshot page = plot().getSnapshot();
                SpectrogramZoomTest.startPinch(plot(), false, true, .12f, .22f, .48f, .48f, () -> {}).run();
                SpectrogramZoomTest.startPinch(plot(), false, true, .06f, .26f, .48f, .48f, () -> {});
                plot().draw(new Canvas());
                long now = SystemClock.uptimeMillis();
                MotionEvent cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0, 0, 0);
                try { assertTrue(plot().dispatchTouchEvent(cancel)); } finally { cancel.recycle(); }
                assertSame(page, plot().getSnapshot());
                assertEquals(original, state.sbin);
                assertEquals(1195, plot().sliceFirst());
                assertEquals(1204, plot().sliceLast());
            });
        } finally { hold.countDown(); }
        awaitNavigationFrame(worker);
        waitFor("only the first pinch committed", () -> state.sbin > 1 && state.sbin < original
                && plot().getSnapshot().stride() == state.sbin && !state.fitTime);
        int firstZoom = state.sbin;
        screen.onActivity(a -> {
            assertEquals(1195, plot().sliceFirst());
            assertEquals(1204, plot().sliceLast());
            assertTrue(plot().probeY(1200) > 0);
            SpectrogramZoomTest.startPinch(plot(), false, true, .08f, .24f, .5f, .5f, () -> {}).run();
        });
        waitFor("new gesture accepted after cancel", () -> state.sbin < firstZoom
                && plot().getSnapshot().stride() == state.sbin
                && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        button(R.id.buttonExportSpectrum);
        fields(1, edits -> edits.get(0).setText(prefix + "Gestures"));
        label(R.string.spg_save);
        waitFor("exact paused selection saved", () -> activity.hasWindowFocus()
                && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        assertFile(prefix + "Gestures", 1195, 1205, 60000L);
    }

    @Test public void fullRangePreviewAfterCacheEvictionExportsEveryRowAndClearsProgress() throws Exception {
        int rows = 24000;
        untimed(folder, "FullRange", 300, rows, true);
        open("FullRange", rows);
        waitFor("fitted before cache eviction", () -> state.fitTime && plot().getSnapshot().rowCount() == rows);
        button(R.id.buttonPreviewToggle);
        input("1", Integer.toString(rows));
        data.archive().clearLevels();
        label(R.string.water_apply);
        java.util.Set<String> progress = new java.util.HashSet<>();
        for (int i = 1; i < 100; i++) progress.add(app.getString(R.string.spg_preview_progress, i));
        waitFor("exact whole-file sum", () -> {
            if (!state.fgSelected || plot().sliceFirst() != 0 || plot().sliceLast() != rows - 1) return false;
            boolean ready = activity.findViewById(R.id.buttonExportSpectrum).isEnabled();
            List<String> labels = previewLabels();
            boolean updating = labels.contains(activity.getString(R.string.spv_updating))
                    || labels.stream().anyMatch(progress::contains);
            if (updating) assertFalse("partial sum must not be exportable", ready);
            return ready && !updating && !labels.contains(app.getString(R.string.spg_preview_unavailable));
        });
        String name = prefix + "Complete";
        button(R.id.buttonExportSpectrum);
        fields(1, edits -> edits.get(0).setText(name));
        label(R.string.spg_save);
        waitFor("full range written", () -> activity.hasWindowFocus()
                && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        DocumentFile file = folder.findFile(name + ".txt");
        assertNotNull(file);
        SpectrumFileAS saved = new SpectrumFileAS();
        saved.loadSpectrum(file.getUri(), app);
        long[] counts = new long[1024];
        counts[10] = rows * (600L + rows - 1) / 2;
        assertArrayEquals(counts, saved.getSpectrum(0).getDataArray());
        assertEquals(rows, saved.getSpectrum(0).getSpectrumTime(), 0);
        assertArrayEquals(SCALE, saved.getSpectrum(0).getSpectrumCalibration().getCoeffArray(), 0);
    }

    @Test public void rotatingAndCancellingLegacyConversionKeepsThePreviousArchiveAndSource() throws Exception {
        open("First");
        select(false, "10:00:20", "10:00:40", 20, 39);
        SpectrogramArchive previous = data.archive();
        String name = prefix + "BigLegacy";
        DocumentFile text = folder.createFile("text/plain", name + ".txt");
        assertNotNull(text);
        java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
        try (java.io.BufferedWriter out = new java.io.BufferedWriter(new java.io.OutputStreamWriter(
                new java.security.DigestOutputStream(app.getContentResolver().openOutputStream(text.getUri(), "w"),
                        digest), java.nio.charset.StandardCharsets.UTF_8))) {
            out.write("FORMAT: 3\ncomment\n0\n0\n0\n0\n" + name + "\ndevice\n1\n5\n1\n0\n3\n0\n0\n0\n0\n0\n");
            for (int i = 1; i <= 100000; i++) out.write(i * 1000 + "\n0\n30\n1\n1\t2\t0\t0\t5\n");
        }
        byte[] expected = digest.digest();
        File dir = new File(app.getFilesDir(), "spectrograms");
        String[] before = dir.list((d, n) -> n.endsWith(".aswf.converting"));
        assertNotNull(before);
        button(R.id.spgOpen);
        use("long recording", v -> v.getId() == R.id.pickerSearch, v -> ((EditText) v).setText(name));
        chooseFile("BigLegacy");
        AtomicReference<String> target = new AtomicReference<>();
        use("conversion name", v -> v.getId() == R.id.pickerName &&
                ((TextView) v).getText().toString().endsWith(".aswf"),
                v -> target.set(((TextView) v).getText().toString()));
        button(R.id.pickerOpen);
        String title = app.getString(R.string.water_convert, 0).split("\n")[0];
        waitFor("converting source rows", () -> window().stream().anyMatch(v -> v instanceof TextView
                && ((TextView) v).getText().toString().startsWith(title)
                && !app.getString(R.string.water_convert, 0).contentEquals(((TextView) v).getText())));
        rotate();
        waitFor("import progress after rotation", () -> window().stream().anyMatch(v ->
                v instanceof android.widget.ProgressBar && v.isShown()));
        label(android.R.string.cancel);
        waitFor("original range still selected", () -> activity.hasWindowFocus()
                && plot().getSnapshot().source == previous && plot().sliceFirst() == 20 && plot().sliceLast() == 39
                && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        waitOnWorker("cancelled staging file released", () -> {
            String[] after = dir.list((d, n) -> n.endsWith(".aswf.converting"));
            return after != null && Arrays.equals(before, after);
        });
        assertSame(previous, data.archive());
        assertNull(folder.findFile(target.get()));
        assertFalse(new File(dir, target.get()).exists());
        try (java.io.InputStream in = app.getContentResolver().openInputStream(text.getUri())) {
            byte[] buffer = new byte[16384];
            for (int n; (n = in.read(buffer)) != -1;) digest.update(buffer, 0, n);
        }
        assertArrayEquals(expected, digest.digest());
        button(R.id.buttonExportSpectrum);
        fields(1, edits -> edits.get(0).setText(prefix + "Original"));
        label(R.string.spg_save);
        waitFor("previous spectrum exported", () -> activity.hasWindowFocus()
                && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        assertFile(prefix + "Original", 20, 40);
    }

    @Test public void brokenFolderAndMissingSystemPickerPreserveTheCheckedLocalRecording() throws Exception {
        withLocalRecording((local, missing) -> {
            String invalid = "content://invalid/document/unknown";
            assertTrue(prefs.edit().putString(CONF_DIRECTORY_SELECTED, invalid).commit());
            button(R.id.spgOpen);
            chooseFile("Local");
            AtomicBoolean attempted = new AtomicBoolean();
            Instrumentation.ActivityMonitor unavailable = new Instrumentation.ActivityMonitor() {
                @Override public Instrumentation.ActivityResult onStartActivity(Intent intent) {
                    if (!Intent.ACTION_OPEN_DOCUMENT_TREE.equals(intent.getAction())) return null;
                    attempted.set(true);
                    throw new android.content.ActivityNotFoundException("No document picker installed");
                }
            };
            test.addMonitor(unavailable);
            try {
                button(R.id.pickerFolder);
                waitFor("local list after missing system picker", () -> attempted.get()
                        && window().stream().anyMatch(v -> v.getId() == R.id.pickerOpen && v.isEnabled()));
            } finally { test.removeMonitor(unavailable); }
            rotate();
            button(R.id.pickerPreview);
            use("checked local file after rotation", v -> v.getId() == android.R.id.message
                    && ((TextView) v).getText().toString().contains(local.getName()), v -> {});
            label(android.R.string.ok);
            button(R.id.pickerOpen);
            waitFor("local archive loaded", () -> data.archive() != null
                    && plot().getSnapshot().source == data.archive() && data.archive().total == 1);
            assertEquals(local, data.archive().tail().file);
            assertFalse(data.archive().tail().owned);
            assertEquals(invalid, prefs.getString(CONF_DIRECTORY_SELECTED, null));
            try (aswf8.AswfReader reader = aswf8.AswfReader.open(local.getPath())) {
                assertArrayEquals(new long[]{3, 5, 7}, reader.readRow(0).counts);
            }
        });
    }

    @Test public void twoChannelComparisonPansOneChannelAtMaximumZoomBeforeAndAfterRotation() throws Exception {
        checkTwoChannelComparison(false);
    }

    @Test public void twoChannelComparisonNeverZoomsIntoOnlyTheHiddenOverflowChannel() throws Exception {
        checkTwoChannelComparison(true);
    }

    private void checkTwoChannelComparison(boolean hide) throws Exception {
        assertTrue(prefs.edit().putBoolean(SpectrogramUIViewState.HIDE_LAST, hide).commit());
        state.loadFromPreferences(prefs);
        File file = new File(app.getCacheDir(), prefix + "TwoChannel.aswf");
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 2)) {
                writer.write(new long[]{9, 400}, 1000000);
                writer.write(new long[]{15, 600}, 1000000);
                writer.complete();
            }
            DocumentFile doc = folder.createFile("application/octet-stream", file.getName());
            assertNotNull(doc);
            try (OutputStream out = app.getContentResolver().openOutputStream(doc.getUri(), "w")) {
                java.nio.file.Files.copy(file.toPath(), out);
            }
        } finally { assertTrue(file.delete()); }
        open("TwoChannel", 2);
        button(R.id.buttonPreviewToggle);
        input("1", "2");
        label(R.string.water_apply);
        waitFor("two-channel slice", () -> plot().sliceFirst() == 0 && plot().sliceLast() == 1
                && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        button(R.id.spvExpand);
        for (boolean restored : new boolean[]{false, true}) {
            if (restored) rotate();
            use("two-channel comparison", v -> v instanceof AtomSpectraSpectrogramPreviewView
                    && v.getId() != R.id.viewSpectrogramPreview && v.getHeight() > 0
                    && ((AtomSpectraSpectrogramPreviewView) v).zoomWidth() > 0, v -> {
                AtomSpectraSpectrogramPreviewView view = (AtomSpectraSpectrogramPreviewView) v;
                if (!restored) {
                    for (int i = 0; i < 6; i++)
                        SpectrogramZoomTest.pinch(view, true, true, () -> {}, () -> {});
                }
                assertEquals(1, view.zoomWidth());
                assertEquals(0, view.zoomFirst());
                assertTrue(edgeReading(view, true).endsWith(" · 12 " + app.getString(R.string.water_cps)));
                gesture(view, view.getWidth() - 1, 1, view.getHeight() / 2f, false);
                assertEquals(hide ? 0 : 1, view.zoomFirst());
                String rate = hide ? "12" : "500";
                assertTrue(edgeReading(view, false).endsWith(" · " + rate + " " + app.getString(R.string.water_cps)));
                gesture(view, 1, view.getWidth() - 1, view.getHeight() / 2f, false);
                assertEquals(0, view.zoomFirst());
                assertTrue(edgeReading(view, true).endsWith(" · 12 " + app.getString(R.string.water_cps)));
            });
        }
    }

    @Test public void rareRatesInComparisonHeadersMatchProbesInAllFourModes() throws Exception {
        File file = new File(app.getCacheDir(), prefix + "Weak.aswf");
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 2)) {
                writer.write(new long[]{1, 0}, 10000000000L);
                writer.write(new long[]{3, 0}, 10000000000L);
                writer.complete();
            }
            DocumentFile doc = folder.createFile("application/octet-stream", file.getName());
            assertNotNull(doc);
            try (OutputStream out = app.getContentResolver().openOutputStream(doc.getUri(), "w")) {
                java.nio.file.Files.copy(file.toPath(), out);
            }
        } finally { assertTrue(file.delete()); }
        open("Weak", 2);
        select(false, "1", "1", 0, 0);
        select(true, "2", "2", 1, 1);
        button(R.id.spvExpand);
        curves(view -> assertEquals(2, view.zoomWidth()));
        String cps = app.getString(R.string.spg_cps);
        java.text.DecimalFormat small = new java.text.DecimalFormat("0.##E0");
        String signal = small.format(.0001), bg = small.format(.0003), diff = small.format(-.0002);
        List<String> problems = new ArrayList<>();
        for (SpectrogramComparison.Mode mode : SpectrogramComparison.Mode.values()) {
            chooseCurve(mode);
            curves(view -> {
                String value = mode == SpectrogramComparison.Mode.SLICE ? signal
                        : mode == SpectrogramComparison.Mode.BACKGROUND ? bg
                        : mode == SpectrogramComparison.Mode.DIFFERENCE ? diff : bg + " → " + signal;
                List<String> labels = new ArrayList<>();
                for (View child : window()) if (child instanceof TextView) {
                    String line = ((TextView) child).getText().toString();
                    if (line.endsWith(" " + cps)) labels.add(line);
                }
                String expected;
                if (mode == SpectrogramComparison.Mode.SLICE)
                    expected = app.getString(R.string.spg_slice_rate, signal, cps);
                else if (mode == SpectrogramComparison.Mode.BACKGROUND)
                    expected = app.getString(R.string.event_interval, app.getString(R.string.event_bg),
                            app.getString(R.string.spg_rate_value, bg));
                else if (mode == SpectrogramComparison.Mode.DIFFERENCE)
                    expected = app.getString(R.string.spg_net_rate, diff, cps);
                else expected = app.getString(R.string.event_rates,
                            app.getString(R.string.event_rate_total), bg, signal, cps);
                if (!labels.contains(expected)) problems.add(mode + " expected " + expected + " but saw " + labels);
                String probe = edgeReading(view, true);
                if (mode == SpectrogramComparison.Mode.OVERLAY) {
                    assertTrue(probe, probe.contains(bg) && probe.contains(signal));
                } else assertTrue(probe, probe.contains(value));
            });
        }
        assertTrue(problems.toString(), problems.isEmpty());
    }

    @Test public void singleChannelPreviewAndExpandedProbeAgreeWhenOverflowIsHidden() throws Exception {
        checkSingleChannelProbe(1000000, "12");
    }

    @Test public void rareCountsRemainVisibleInBothPreviewAndExpandedProbe() throws Exception {
        // 24 counts over 48,000 seconds is 0.0005 cps.
        checkSingleChannelProbe(24000000000L, new java.text.DecimalFormat("0.##E0").format(.0005));
    }

    private void checkSingleChannelProbe(long durationUs, String expected) throws Exception {
        assertTrue(prefs.edit().putBoolean(SpectrogramUIViewState.HIDE_LAST, true)
                .putBoolean("spg-preview-bars", false).commit());
        state.loadFromPreferences(prefs);
        File file = new File(app.getCacheDir(), prefix + "OnlyChannel.aswf");
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 1)) {
                writer.write(new long[]{9}, durationUs);
                writer.write(new long[]{15}, durationUs);
                writer.complete();
            }
            DocumentFile doc = folder.createFile("application/octet-stream", file.getName());
            assertNotNull(doc);
            try (OutputStream out = app.getContentResolver().openOutputStream(doc.getUri(), "w")) {
                java.nio.file.Files.copy(file.toPath(), out);
            }
        } finally { assertTrue(file.delete()); }
        open("OnlyChannel", 2);
        button(R.id.buttonPreviewToggle);
        input("1", "2");
        label(R.string.water_apply);
        waitFor("two rows of a single channel", () -> plot().sliceFirst() == 0 && plot().sliceLast() == 1
                && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        String rate = expected + " " + app.getString(R.string.water_cps);
        for (boolean expanded : new boolean[]{false, true}) {
            if (expanded) button(R.id.spvExpand);
            use("one-channel " + (expanded ? "comparison" : "preview"),
                    v -> v instanceof AtomSpectraSpectrogramPreviewView && v.getHeight() > 0
                            && (v.getId() != R.id.viewSpectrogramPreview) == expanded
                            && ((AtomSpectraSpectrogramPreviewView) v).zoomWidth() == 1, v -> {
                assertTrue(state.hideLast);
                assertTrue(v.performClick());
                List<String> labels = new ArrayList<>();
                v.draw(new Canvas() {
                    @Override public void drawText(String value, float x, float y, Paint paint) { labels.add(value); }
                });
                assertTrue("expanded=" + expanded + " " + labels,
                        labels.stream().anyMatch(t -> t.endsWith(" · " + rate)));
            });
        }
        button(R.id.buttonPreviewToggle);
        waitFor("same slice after closing comparison", () -> activity.hasWindowFocus()
                && plot().sliceFirst() == 0 && plot().sliceLast() == 1);
    }

    @Test public void searchDistinguishesInsufficientSliceFromNoEventsInTheWholeRecording() throws Exception {
        untimed(folder, "Quiet", 50000, 120, true);
        open("Quiet", 120);
        select(false, "11", "15", 10, 14);
        button(R.id.spgSearch);
        use("burst search", v -> v.getId() == R.id.searchBursts, v -> {
            if (!((CheckBox) v).isChecked()) click(v);
        });
        use("disable growth", v -> v.getId() == R.id.searchGrowth, v -> {
            if (((CheckBox) v).isChecked()) click(v);
        });
        use("five-row slice", v -> v.getId() == R.id.searchSlice, v -> {
            if (!((android.widget.RadioButton) v).isChecked()) click(v);
        });
        label(R.string.search_start);
        String shortRange = app.getString(R.string.search_no_burst);
        String empty = app.getString(R.string.search_empty);
        use("too short to test", v -> v instanceof TextView && shortRange.contentEquals(((TextView) v).getText()),
                v -> assertFalse(window().stream().anyMatch(x -> x instanceof TextView &&
                        empty.contentEquals(((TextView) x).getText()))));
        label(R.string.search_edit);
        button(R.id.searchWhole);
        label(R.string.search_start);
        for (int pass = 0; pass < 2; pass++) {
            if (pass == 1) rotate();
            use("tested with no events", v -> v instanceof TextView && empty.contentEquals(((TextView) v).getText()),
                    v -> assertFalse(window().stream().anyMatch(x -> x instanceof TextView &&
                            shortRange.contentEquals(((TextView) x).getText()))));
        }
        closeSearchHeader();
        waitFor("slice unchanged by whole recording search", () -> activity.hasWindowFocus()
                && plot().sliceFirst() == 10 && plot().sliceLast() == 14);
    }

    @Test public void liveAppendDuringPinchKeepsThePivotAndCanReturnToTheNewTail() throws Exception {
        File file = new File(app.getCacheDir(), prefix + "MidPinch.aswf");
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 1024)) {
            for (int i = 0; i < 299; i++) writeLiveRow(writer, i);
            writer.syncCheckpoint();
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.live = true;
            archive.append(new SpectrogramArchive.Part(file, "pinch", 1024, 299));
            data.replace(archive.window(0, 299, new CancellationToken(), ignored -> {}), archive, 0);
            AtomSpectraSpectrogramData.notifyUpdated(app);
            waitFor("live partial group", () -> plot().getSnapshot().source == archive);
            resizeToNativeLines(100);
            rowsCommand(R.string.spg_custom);
            fields(1, edits -> edits.get(0).setText("3"));
            label(android.R.string.ok);
            waitFor("partial three-row group", () -> state.sbin == 3 && plot().probeY(298) > 0);
            long[] next = writeLiveRow(writer, 299);
            float[] pivot = new float[1];
            screen.onActivity(a -> {
                AtomSpectraSpectrogramView view = plot();
                float y = pivot[0] = view.probeY(136);
                assertTrue(y > 0);
                assertEquals(view.probeY(297), view.probeY(298), 0);
                float focus = y / view.getHeight();
                Runnable finish = SpectrogramZoomTest.startPinch(view, false, true, .045f, .29f,
                        focus, focus, () -> {});
                assertEquals(y, SpectrogramZoomTest.projectedY(view, 136), view.linePixels());
                data.addDelta(next, 1, start + 300000L, SCALE, RowTelemetry.EMPTY, start + 299000L);
                a.publishPage(-1, 0);
                assertEquals(300, view.getSnapshot().totalRows());
                assertEquals(view.probeY(297), view.probeY(299), 0);
                assertEquals(y, SpectrogramZoomTest.projectedY(view, 136), view.linePixels());
                finish.run();
            });
            waitFor("raw page keeps the pinch anchor", () -> state.sbin == 1 && plot().probeY(136) > 0);
            screen.onActivity(a -> {
                assertEquals(pivot[0], plot().probeY(136), plot().linePixels());
                assertTrue(a.findViewById(R.id.spgNext).performLongClick());
            });
            waitFor("return to new end", () -> data.followsTail() && plot().probeY(299) > 0);
            screen.onActivity(a -> {
                assertEquals(299, plot().getSnapshot().globalRow(plot().getVisibleEndRow()));
                assertEquals(plot().linePixels(), plot().probeY(299) - plot().probeY(298), 1f);
            });
            waitFor("live timeline reaches the new minute", () -> timelineShows("10:00", "10:05"));
            writer.complete();
            try (aswf8.AswfReader reader = aswf8.AswfReader.open(file.getPath())) {
                assertEquals(300, reader.rowCount());
                assertArrayEquals(next, reader.readRow(299).counts);
            }
        } finally {
            screen.close();
            screen = null;
            data.clear();
            if (file.exists()) assertTrue(file.delete());
        }
    }

    @Test public void evictingPinchPivotFromLiveTailKeepsScaleAndRemainingRows() throws Exception {
        File file = new File(app.getCacheDir(), prefix + "EvictedPinch.aswf");
        SpectrogramMemory.trim();
        int pivotRow = 136;
        // The low-memory profile retains at most 512 rows; cross that boundary.
        int endRow = 512 + pivotRow + 12;
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 1024)) {
            for (int i = 0; i < 299; i++) writeLiveRow(writer, i);
            writer.syncCheckpoint();
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.live = true;
            archive.append(new SpectrogramArchive.Part(file, "pinch", 1024, 299));
            data.replace(archive.window(0, 299, new CancellationToken(), ignored -> {}), archive, 0);
            AtomSpectraSpectrogramData.notifyUpdated(app);
            waitFor("live partial group", () -> plot().getSnapshot().source == archive);
            resizeToNativeLines(100);
            rowsCommand(R.string.spg_custom);
            fields(1, edits -> edits.get(0).setText("3"));
            label(android.R.string.ok);
            waitFor("partial three-row group", () -> state.sbin == 3 && plot().probeY(298) > 0);
            Runnable[] release = new Runnable[1];
            screen.onActivity(a -> {
                AtomSpectraSpectrogramView view = plot();
                float y = view.probeY(pivotRow);
                assertTrue(y > 0);
                float focus = y / view.getHeight();
                release[0] = SpectrogramZoomTest.startPinch(view, false, true, .045f, .29f,
                        focus, focus, () -> {});
                assertEquals(y, SpectrogramZoomTest.projectedY(view, pivotRow), view.linePixels());
            });
            for (int row = 299; row < endRow; row++) {
                long[] next = writeLiveRow(writer, row);
                data.addDelta(next, 1, start + (row + 1) * 1000L, SCALE, RowTelemetry.EMPTY,
                        start + row * 1000L);
            }
            writer.syncCheckpoint();
            screen.onActivity(a -> {
                AtomSpectraSpectrogramView view = plot();
                a.publishPage(-1, 0);
                AtomSpectraSpectrogramData.Snapshot page = view.getSnapshot();
                assertSame(archive, page.source);
                assertNull(page.atRow(pivotRow));
                assertTrue(view.probeY(pivotRow) < 0);
                release[0].run();
                page = view.getSnapshot();
                assertSame(archive, page.source);
                assertEquals(3, state.sbin);
                assertEquals(1, page.stride());
                assertTrue(page.firstRow() > pivotRow);
                assertNull(page.atRow(pivotRow));
                assertTrue(view.probeY(pivotRow) < 0);
                int retained = page.rowCount();
                assertEquals(page.firstRow(), endRow - retained);
                AtomSpectraSpectrogramData.SegmentData segment = page.getSegments().get(0);
                assertEquals(page.firstRow() + 1, segment.getSpectrogram().get(0)[1], 0);
                assertEquals(endRow, segment.getSpectrogram().get(retained - 1)[1], 0);
                long shownFirst = page.globalRow(view.getVisibleStartRow());
                long shownLast = page.globalRow(view.getVisibleEndRow());
                assertTrue(shownFirst >= page.firstRow() && shownLast < endRow);
                assertTrue(view.probeY(shownFirst) >= 0);
                assertTrue(view.probeY(shownLast) >= 0);
            });
            waitFor("scale retained after old pinch release", () -> state.sbin == 3
                    && plot().getSnapshot().totalRows() == endRow && plot().probeY(pivotRow) < 0);
            writer.complete();
            try (aswf8.AswfReader reader = aswf8.AswfReader.open(file.getPath())) {
                assertEquals(endRow, reader.rowCount());
                long[] expected = new long[1024];
                Arrays.fill(expected, endRow);
                expected[0] = 3;
                expected[1023] = 777;
                assertArrayEquals(expected, reader.readRow(endRow - 1).counts);
            }
        } finally {
            screen.close();
            screen = null;
            data.clear();
            SpectrogramMemory.reset();
            if (file.exists()) assertTrue(file.delete());
        }
    }

    @Test public void confirmingCloseAfterRotationCannotClearAReplacementArchive() throws Exception {
        checkReplacementBeforeAction(OldAction.CLOSE);
    }

    @Test public void obsoleteSearchCannotApplyItsGroupingOrResultsToAReplacementArchive() throws Exception {
        checkReplacementBeforeAction(OldAction.SEARCH);
    }

    @Test public void releasingAPinchAfterSourceChangeDoesNotRescaleTheReplacement() throws Exception {
        checkReplacementBeforeAction(OldAction.PINCH);
    }

    @Test public void releasingAPinchOverUnloadedRowsCannotZoomTheNextRecording() throws Exception {
        checkReplacementBeforeAction(OldAction.UNLOADED_PINCH);
    }

    @Test public void standaloneWindowExportsOriginalRowsAndRejectsAnObsoleteNameDialog() throws Exception {
        File local = new File(app.getCacheDir(), prefix + "Window.aswf");
        DocumentFile original = folder.findFile(prefix + "First.aswf");
        assertNotNull(original);
        SpectrogramArchive source = new SpectrogramArchive();
        try {
            try (java.io.InputStream input = app.getContentResolver().openInputStream(original.getUri())) {
                assertNotNull(input);
                java.nio.file.Files.copy(input, local.toPath());
            }
            CancellationToken token = new CancellationToken();
            source.append(new SpectrogramArchive.Part(local, 8, token));
            AtomSpectraSpectrogramData window = source.window(5, 10, token, ignored -> {});
            data.clear();
            data.replace(window, null, 0);
            state.setPreviewVisible(true, prefs);
            recreate();
            screen.onActivity(a -> {
                AtomSpectraSpectrogramData.Snapshot page = plot().getSnapshot();
                assertNull(page.source);
                assertEquals(10, page.rowCount());
                assertEquals("", page.firstSuffix());
                state.selectRegion(false);
                state.fgLeftBound = page.atRow(1);
                state.fgRightBound = page.atRow(4);
                a.publishPage(-1, 0);
            });
            String name = prefix + "Standalone";
            button(R.id.buttonExportSpectrum);
            fields(1, edits -> {
                String proposed = edits.get(0).getText().toString();
                assertTrue(proposed, proposed.contains(activity.getString(R.string.spg_slice)));
                edits.get(0).setText(name);
            });
            label(R.string.spg_save);
            waitOnWorker("saved window", () -> {
                DocumentFile file = folder.findFile(name + ".txt");
                return file != null && file.length() > 0;
            });
            waitFor("window export complete", () -> activity.hasWindowFocus()
                    && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
            assertFile(name, 6, 10);

            button(R.id.buttonExportSpectrum);
            fields(1, edits -> edits.get(0).setText(name + "Stale"));
            String previous = data.getRecordingId();
            data.clear();
            assertNotEquals(previous, data.getRecordingId());
            assertNull(data.archive());
            label(R.string.spg_save);
            fields(1, edits -> assertEquals(name + "Stale", edits.get(0).getText().toString()));
            recreate();
            waitFor("stale name dialog not restored", () -> activity.hasWindowFocus()
                    && plot().getSnapshot().rowCount() == 0);
            assertNull(folder.findFile(name + "Stale.txt"));
            assertFile(name, 6, 10);
        } finally {
            data.clear();
            source.lifetime.cancel();
            source.clearLevels();
            if (local.exists()) assertTrue(local.delete());
        }
    }

    @Test public void savingFromAnObsoleteDialogCannotExportThePreviousArchive() throws Exception {
        checkReplacementBeforeAction(OldAction.SAVE);
    }

    @Test public void obsoleteProbeCannotSelectTheSameRowInAnotherArchive() throws Exception {
        checkReplacementBeforeAction(OldAction.PROBE);
    }

    private enum OldAction { CLOSE, SEARCH, PINCH, UNLOADED_PINCH, SAVE, PROBE }

    private void checkReplacementBeforeAction(OldAction oldAction) throws Exception {
        prefs.edit().putBoolean("spg_group_bursts", true).putInt("spg_burst_gap_seconds", 120).apply();
        open("First");
        select(false, "10:00:15", "10:01:45", 15, 104);
        if (oldAction == OldAction.CLOSE) {
            button(R.id.spgMore);
            label(R.string.smenu_close);
            use("close confirmation", v -> v instanceof TextView
                    && activity.getString(R.string.smenu_confirm).contentEquals(((TextView) v).getText()), v -> {});
            rotate();
        } else if (oldAction == OldAction.SEARCH) {
            button(R.id.spgSearch);
            use("burst search enabled", v -> v.getId() == R.id.searchBursts, v -> {
                if (!((android.widget.CheckBox) v).isChecked()) click(v);
            });
            button(R.id.searchGap);
            text(activity.getString(R.string.search_gap_seconds, 30));
        } else if (oldAction == OldAction.SAVE) {
            button(R.id.buttonExportSpectrum);
            fields(1, edits -> edits.get(0).setText(prefix + "Obsolete"));
        } else if (oldAction == OldAction.PROBE) {
            // Row 5 exists in both archives, so the guard must check the source as well.
            waitFor("common row visible", () -> plot().probeY(5) > 0);
            screen.onActivity(a -> {
                float x = plot().getWidth() * .45f;
                gesture(plot(), x, x, plot().probeY(5), false);
            });
            button(R.id.spgProbe);
        } else {
            // Exercise the resize while the first recording is still stretched to fit.
            resizeToNativeLines(100);
        }
        File file = new File(app.getCacheDir(), prefix + "Replacement.aswf");
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 1024)) {
                for (int i = 0; i < 12; i++) writeLiveRow(writer, i);
                writer.complete();
            }
            CancellationToken token = new CancellationToken();
            SpectrogramArchive replacement = new SpectrogramArchive();
            replacement.append(new SpectrogramArchive.Part(file, 8, token));
            AtomSpectraSpectrogramData loaded = replacement.window(0, 12, token, ignored -> {});
            if (oldAction == OldAction.PINCH || oldAction == OldAction.UNLOADED_PINCH) {
                SpectrogramArchive previous = data.archive();
                java.lang.reflect.Field navigator = AtomSpectraSpectrogram.class.getDeclaredField("navigator");
                navigator.setAccessible(true);
                java.lang.reflect.Field job = SpectrogramNavigator.class.getDeclaredField("channelJob");
                job.setAccessible(true);
                int[] initialGroup = new int[1];
                AtomSpectraSpectrogramData partial = oldAction == OldAction.UNLOADED_PINCH
                        ? previous.window(0, 4, token, ignored -> {}) : null;
                screen.onActivity(a -> {
                    float focus;
                    if (partial != null) {
                        // A partial window is visible while the rest of the file is loading.
                        assertTrue(data.moveWindow(partial, previous, 0));
                        state.fitTime = false;
                        state.clearIntervalZoom();
                        a.publishPage(0, 0);
                        focus = .45f;
                        assertEquals(4, plot().getSnapshot().rowCount());
                        assertTrue(plot().getSnapshot().totalRows() > 4);
                        assertNull(plot().rowAt(focus * plot().getHeight()));
                    } else {
                        float y = plot().probeY(55);
                        assertTrue(y > 0);
                        focus = y / plot().getHeight();
                    }
                    Runnable finish = SpectrogramZoomTest.startPinch(plot(), true, true, .07f, .29f,
                            focus, focus, () -> {});
                    plot().draw(new Canvas());
                    data.replace(loaded, replacement, 0);
                    a.publishPage(0, 0);
                    assertSame(replacement, plot().getSnapshot().source);
                    int orientation = a.getResources().getConfiguration().orientation;
                    int group = initialGroup[0] = state.getCbin(orientation);
                    boolean fit = state.fitChannels;
                    assertTrue(fit);
                    finish.run();
                    assertEquals(group, state.getCbin(orientation));
                    assertEquals(fit, state.fitChannels);
                    try {
                        assertNull("Gesture from previous file scheduled a channel change", job.get(navigator.get(a)));
                    } catch (IllegalAccessException e) { throw new AssertionError(e); }
                    assertFalse(plot().snappingChannels());
                });
                awaitNavigationFrame(navigationWorker());
                screen.onActivity(a -> {
                    assertSame(replacement, plot().getSnapshot().source);
                    assertTrue(state.fitChannels);
                    assertEquals(initialGroup[0], state.getCbin(a.getResources().getConfiguration().orientation));
                });
            } else if (oldAction == OldAction.PROBE) {
                screen.onActivity(a -> {
                    data.replace(loaded, replacement, 0);
                    a.publishPage(-1, 0);
                    assertSame(replacement, plot().getSnapshot().source);
                });
                label(R.string.probe_select);
            } else {
                int command = oldAction == OldAction.SAVE ? R.string.spg_save
                        : oldAction == OldAction.CLOSE ? R.string.smenu_confirm : R.string.search_start;
                String action = activity.getString(command);
                use("old dialog before the new archive notification", v -> v instanceof TextView
                        && action.contentEquals(((TextView) v).getText()), v -> {
                    // Model publication can race the UI broadcast. Deliver the click in this interval.
                    data.replace(loaded, replacement, 0);
                    click(v);
                    assertSame(replacement, data.archive());
                    assertEquals(120, prefs.getInt("spg_burst_gap_seconds", -1));
                });
            }
            if (oldAction == OldAction.SAVE) {
                fields(1, edits -> assertEquals(prefix + "Obsolete", edits.get(0).getText().toString()));
                label(android.R.string.cancel);
                assertNull(folder.findFile(prefix + "Obsolete.txt"));
            }
            if (oldAction == OldAction.CLOSE) {
                waitFor("old screen dismissed", () -> activity.isDestroyed());
                screen.close();
                screen = ActivityScenario.launch(AtomSpectraSpectrogram.class);
                screen.onActivity(a -> activity = a);
            } else AtomSpectraSpectrogramData.notifyUpdated(app);
            waitFor("replacement archive displayed without stale results", () -> activity.hasWindowFocus()
                    && plot().getSnapshot().source == replacement && plot().getSnapshot().totalRows() == 12);
            screen.onActivity(a -> {
                assertEquals(-1, plot().sliceFirst());
                assertEquals(-1, plot().sliceLast());
                assertEquals(11, plot().getSnapshot().globalRow(plot().getVisibleEndRow()));
            });
            select(false, "10:00:02", "10:00:07", 2, 6);
            button(R.id.buttonExportSpectrum);
            fields(1, edits -> edits.get(0).setText(prefix + "NewSelection"));
            label(R.string.spg_save);
            waitFor("selection from the new archive saved", () -> activity.hasWindowFocus()
                    && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
            assertFile(prefix + "NewSelection", 2, 7);
            if (oldAction == OldAction.SAVE) assertNull(folder.findFile(prefix + "Obsolete.txt"));
            assertSame(replacement, data.archive());
        } finally {
            screen.close();
            screen = null;
            data.clear();
            if (file.exists()) assertTrue(file.delete());
        }
    }

    @Test public void stoppedViewerReleasesCacheAndRestoresExactSelectionUnderMemoryPressure() throws Exception {
        try {
            writeRecording("Stopped", 0, 2400);
            open("Stopped", 2400);
            select(false, "10:08:28", "10:08:37", 508, 516);
            SpectrogramArchive original = data.archive();
            screen.moveToState(androidx.lifecycle.Lifecycle.State.CREATED);
            screen.onActivity(a -> {
                a.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN);
                assertSame(original, data.archive());
                a.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND);
                assertEquals(0, SpectrogramMemory.levelRows());
                assertEquals(0, SpectrogramMemory.cacheBytes());
                assertSame(original, data.archive());
            });
            screen.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED);
            waitFor("selected interval after returning", () -> activity.hasWindowFocus()
                    && plot().getSnapshot().source == original && plot().getSnapshot().totalRows() == 2400
                    && plot().sliceFirst() == 508 && plot().sliceLast() == 516
                    && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
            button(R.id.buttonExportSpectrum);
            fields(1, edits -> edits.get(0).setText(prefix + "TrimmedSelection"));
            label(R.string.spg_save);
            waitFor("cross-block export from resumed viewer", () -> activity.hasWindowFocus()
                    && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
            assertFile(prefix + "TrimmedSelection", 508, 517);
        } finally { SpectrogramMemory.reset(); }
    }

    @Test public void menuSwitchesBackgroundGapsAndGroupingWithoutChangingTheFile() throws Exception {
        open("First");
        SpectrogramArchive source = data.archive();
        java.util.concurrent.atomic.AtomicReference<android.view.Menu> commands = new java.util.concurrent.atomic.AtomicReference<>();
        screen.onActivity(a -> {
            android.view.Menu menu = new android.widget.PopupMenu(a, a.findViewById(R.id.spgMore)).getMenu();
            commands.set(menu);
            assertTrue(a.onCreateOptionsMenu(menu));
            a.onPrepareOptionsMenu(menu);
            for (int id : new int[]{R.id.action_spectrogram_show_background, R.id.action_spectrogram_compact_gaps}) {
                android.view.MenuItem item = menu.findItem(id);
                boolean initial = id == R.id.action_spectrogram_show_background ? state.backgroundVisible : state.compactGaps;
                for (boolean value : new boolean[]{!initial, initial}) {
                    assertTrue(a.onOptionsItemSelected(item));
                    assertEquals(value, item.isChecked());
                    String key = id == R.id.action_spectrogram_show_background ? CONF_SPG_BACKGROUND_VISIBLE : CONF_SPG_COMPACT_GAPS;
                    assertEquals(value, prefs.getBoolean(key, !value));
                }
            }
        });
        // The new channel scale commits only after the navigator has prepared its page.
        int[] values = SpectrogramUIViewState.cbinValues();
        for (int i = 0; i <= values.length; i++) {
            int index = i == values.length ? 0 : i + 1;
            int group = index == 0 ? 0 : values[index - 1];
            screen.onActivity(a -> {
                android.view.SubMenu bins = commands.get().findItem(R.id.action_spectrogram_channel_bin).getSubMenu();
                assertNotNull(bins);
                assertTrue(a.onOptionsItemSelected(bins.getItem(index)));
            });
            waitFor("committed channel group " + group, () -> {
                android.view.SubMenu bins = commands.get().findItem(R.id.action_spectrogram_channel_bin).getSubMenu();
                int orientation = activity.getResources().getConfiguration().orientation;
                return bins.getItem(index).isChecked() && state.fitChannels == (group == 0)
                        && (group == 0 || state.getCbin(orientation) == group);
            });
        }
        screen.onActivity(a -> assertTrue(a.onOptionsItemSelected(commands.get().findItem(R.id.action_spg_follow))));
        waitFor("fitted archive", () -> plot().getSnapshot().source == source && state.fitChannels);
        assertNotNull(folder.findFile(prefix + "First.aswf"));
    }

    @Test public void groupedProbeMovesOneGroupAndSelectsExactRowsAfterRotation() throws Exception {
        open("First");
        button(R.id.spgMore);
        label(R.string.smenu_rows);
        label(R.string.spg_custom);
        fields(1, edits -> edits.get(0).setText("3"));
        recreate();
        fields(1, edits -> assertEquals("3", edits.get(0).getText().toString()));
        label(android.R.string.ok);
        waitFor("manual grouping", () -> state.sbin == 3 && !state.fitTime
                && plot().probeY(21) > 0 && plot().getSnapshot().stride() == 3);
        screen.onActivity(a -> {
            float x = plot().getWidth() * .45f, y = plot().probeY(21);
            long now = SystemClock.uptimeMillis();
            for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
                MotionEvent tap = MotionEvent.obtain(now, now, action, x, y, 0);
                try { plot().dispatchTouchEvent(tap); } finally { tap.recycle(); }
            }
        });
        button(R.id.probeDown);
        use("probe on next group", v -> v.getId() == R.id.spgProbe, v -> {
            String caption = ((TextView) v).getText().toString();
            assertTrue(caption, caption.contains("10:00:24") && caption.contains("10:00:27"));
            assertTrue(caption, caption.contains(activity.getString(R.string.spg_kev)));
            assertTrue(caption, caption.contains(Integer.toString(3 + 26 * 1022 + 777)));
            click(v);
        });
        recreate();
        String rows = activity.getString(R.string.spg_window_rows, 25L, 27L, 120L);
        waitFor(rows, () -> window().stream().anyMatch(v -> v instanceof TextView
                && rows.contentEquals(((TextView) v).getText())));
        use("telemetry of last row in group", v -> v instanceof TextView &&
                ((TextView) v).getText().toString().startsWith(activity.getString(R.string.spg_temperature) + " · 26"),
                v -> assertTrue(v.isShown()));
        label(R.string.probe_select);
        waitFor("selected probe group", () -> plot().sliceFirst() == 24 && plot().sliceLast() == 26);
    }

    private void checkMenu(boolean loaded) {
        use("spectrogram commands", v -> v instanceof TextView &&
                activity.getString(R.string.smenu_search).contentEquals(((TextView) v).getText()), v -> {
            ViewGroup group = (ViewGroup) v.getParent().getParent();
            int commands = 0;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (!(group.getChildAt(i) instanceof ViewGroup)) continue;
                ViewGroup row = (ViewGroup) group.getChildAt(i);
                assertTrue(row.getChildAt(0) instanceof ImageView);
                ImageView icon = (ImageView) row.getChildAt(0);
                assertTrue(icon.isShown() && icon.getWidth() > 0 && icon.getHeight() > 0);
                assertNotNull(icon.getDrawable());
                if (row.getChildAt(row.getChildCount() - 1) instanceof CheckBox) {
                    CheckBox box = (CheckBox) row.getChildAt(row.getChildCount() - 1);
                    android.view.accessibility.AccessibilityNodeInfo node = row.createAccessibilityNodeInfo();
                    assertEquals("android.widget.CheckBox", node.getClassName().toString());
                    assertTrue(node.isCheckable());
                    assertEquals(box.isChecked(), node.isChecked());
                    assertEquals(((TextView) row.getChildAt(1)).getText(), node.getContentDescription());
                    assertFalse(box.isImportantForAccessibility());
                }
                commands++;
            }
            assertTrue(commands >= 10);
            assertEquals(loaded, ((View) v.getParent()).isEnabled());
        });
    }

    @Test public void midnightSelectionRetainsDateAndTimePickersAcrossRotation() throws Exception {
        Calendar clock = Calendar.getInstance();
        clock.clear();
        clock.set(2026, Calendar.DECEMBER, 31, 23, 59, 0);
        start = clock.getTimeInMillis();
        writeRecording("Midnight", 0, 180);
        open("Midnight", 180);
        screen.onActivity(a -> a.editRegion(false));
        String firstDay = new java.text.SimpleDateFormat("dd.MM.yyyy", java.util.Locale.getDefault())
                .format(new java.util.Date(start));
        use("first date", v -> v instanceof TextView && v.isClickable()
                && ((TextView) v).getText().toString().startsWith(firstDay), this::click);
        use("date picker", v -> v instanceof android.widget.DatePicker,
                v -> ((android.widget.DatePicker) v).updateDate(2027, Calendar.JANUARY, 1));
        rotate();
        use("retained date", v -> v instanceof android.widget.DatePicker, v -> {
            android.widget.DatePicker picker = (android.widget.DatePicker) v;
            assertEquals(2027, picker.getYear());
            assertEquals(Calendar.JANUARY, picker.getMonth());
            assertEquals(1, picker.getDayOfMonth());
        });
        button(android.R.id.button1);
        // The original 23:59 is outside the recording on the newly selected day.
        fields(2, edits -> {
            assertNotNull(edits.get(0).getError());
            assertNull(edits.get(1).getError());
        });
        String from = activity.getString(R.string.time_pick, activity.getString(R.string.water_from));
        use("start clock", v -> from.contentEquals(String.valueOf(v.getContentDescription())), this::click);
        use("time picker", v -> v instanceof android.widget.TimePicker, v -> {
            android.widget.TimePicker picker = (android.widget.TimePicker) v;
            picker.setHour(0);
            picker.setMinute(1);
        });
        rotate();
        use("retained time", v -> v instanceof android.widget.TimePicker, v -> {
            android.widget.TimePicker picker = (android.widget.TimePicker) v;
            assertEquals(0, picker.getHour());
            assertEquals(1, picker.getMinute());
        });
        button(android.R.id.button1);
        use("start field", v -> v instanceof EditText && "00:01".contentEquals(((EditText) v).getText()),
                v -> assertNull(((EditText) v).getError()));
        label(R.string.water_apply);
        waitFor("last minute of recording", () -> state.fgSelected &&
                plot().sliceFirst() == 120 && plot().sliceLast() == 179);
        assertEquals(180, data.archive().total);
    }

    private void rowsCommand(int action) {
        button(R.id.spgMore);
        label(R.string.smenu_rows);
        label(action);
    }

    @Test public void revealCentersShortSelectionAndFitsFullBackgroundWithoutChangingEither() throws Exception {
        open("First");
        select(false, "10:00:25", "10:00:35", 25, 34);
        select(true, "10:00:00", "10:02:00", 0, ROWS - 1);
        rowsCommand(R.string.spg_view_all);
        waitFor("complete recording", () -> state.fitTime && plot().getSnapshot().stride() == 1
                && plot().probeY(100) > 0);
        use("slice actions", v -> v.getId() == R.id.spgSelect, v -> assertTrue(v.performLongClick()));
        label(R.string.spg_range);
        label(R.string.water_show);
        waitFor("short selection visible", () -> activity.hasWindowFocus() && !state.fitTime
                && plot().getSnapshot().globalRow(plot().getVisibleStartRow()) <= 25
                && plot().getSnapshot().globalRow(plot().getVisibleEndRow()) >= 34);
        use("background actions", v -> v.getId() == R.id.spgBackground, v -> assertTrue(v.performLongClick()));
        label(R.string.spg_range);
        label(R.string.water_show);
        waitFor("entire background fits", () -> activity.hasWindowFocus() && state.fitTime
                && plot().getSnapshot().globalRow(plot().getVisibleStartRow()) == 0
                && plot().getSnapshot().globalRow(plot().getVisibleEndRow()) == ROWS - 1);
        rotate();
        waitFor("both selections retained", () -> plot().sliceFirst() == 25 && plot().sliceLast() == 34
                && plot().regionEdge(true, true) == 0 && plot().regionEdge(true, false) == ROWS - 1);
    }

    private void openTimeGrid(int bin) throws Exception {
        writeRecording("TimeGrid", 0, 1200);
        open("TimeGrid", 1200);
        waitFor("initial overview", () -> state.fitTime && plot().getSnapshot().rowCount() == 1200);
        resizeToNativeLines(300);
        rowsCommand(R.string.spg_custom);
        replaceSingleNumber(Integer.toString(bin));
        label(android.R.string.ok);
        waitFor("manual time grouping " + bin, () -> activity.hasWindowFocus() && !state.fitTime
                && state.sbin == bin && plot().getSnapshot().stride() == bin && plot().rowAt(1) != null);
    }

    // Half-spans are fractions of the view. Include the same touch padding in both
    // directions so the reverse gesture requests the original integer grouping.
    private Runnable timePinch(boolean spread, float from, float to, float narrow, float ratio) {
        float pad = 14 * activity.getResources().getDisplayMetrics().density / plot().getHeight();
        return SpectrogramZoomTest.startPinch(plot(), false, spread, narrow, (narrow + pad) * ratio - pad,
                from, to, () -> {});
    }

    private void assertRawRowsStretch() {
        screen.onActivity(a -> {
            AtomSpectraSpectrogramView view = plot();
            assertEquals(1, state.sbin);
            assertEquals(1, view.getSnapshot().stride());
            float y = .4f * view.getHeight();
            long pivot = view.getSnapshot().globalRow(view.rowAt(y));
            float before = view.probeY(pivot + 10) - view.probeY(pivot);
            assertTrue(before > 0);
            Runnable release = timePinch(true, .4f, .4f, .09f, 2);
            float preview = SpectrogramZoomTest.projectedY(view, pivot + 10)
                    - SpectrogramZoomTest.projectedY(view, pivot);
            release.run();
            float after = view.probeY(pivot + 10) - view.probeY(pivot);
            assertTrue("Ten rows in pixels, before=" + before + ", preview=" + preview + ", after=" + after,
                    preview > before * 1.5f && after > before * 1.5f);
            assertEquals(1, state.sbin);
            assertEquals(1, view.getSnapshot().stride());
            assertEquals(pivot, view.getSnapshot().globalRow(view.rowAt(y)));
        });
    }

    @Test public void shortFileStretchesWithoutRegroupingRawRows() throws Exception {
        open("First");
        resizeToNativeLines(180);
        rowsCommand(R.string.spg_detail);
        waitFor("native short file", () -> !state.fitTime && plot().getSnapshot().stride() == 1);
        assertRawRowsStretch();
        assertEquals(ROWS, data.archive().total);
    }

    @Test public void longFileStretchesBeyondDetailAndExportsOriginalRows() throws Exception {
        openTimeGrid(1);
        select(false, "10:00:20", "10:00:40", 20, 39);
        assertRawRowsStretch();
        button(R.id.buttonExportSpectrum);
        fields(1, edits -> edits.get(0).setText(prefix + "RawZoom"));
        label(R.string.spg_save);
        waitFor("export from enlarged rows", () -> activity.hasWindowFocus()
                && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        assertFile(prefix + "RawZoom", 20, 40);
    }

    @Test public void longFileCanStretchAgainAfterIntervalReturnsToNativePitch() throws Exception {
        openTimeGrid(1);
        button(R.id.spgLocation);
        input("10:07:00", "10:11:10");
        label(android.R.string.ok);
        waitFor("250 rows in the interval", () -> activity.hasWindowFocus() && state.intervalLines == 250
                && plot().getSnapshot().globalRow(plot().getVisibleStartRow()) == 420
                && plot().getSnapshot().globalRow(plot().getVisibleEndRow()) == 669);
        screen.onActivity(a -> timePinch(false, .4f, .4f, .17f, 1.3f).run());
        waitFor("native pitch again", () -> state.intervalLines == 0 && state.sbin == 1
                && plot().getSnapshot().stride() == 1);
        assertRawRowsStretch();
    }

    @Test public void pendingRawSpreadInSecondPartSkipsPauseBand() throws Exception {
        withPausedArchive(() -> {
            screen.onActivity(a -> a.applySpectrumBin(2));
            waitFor("pairs in both parts", () -> plot().getSnapshot().stride() == 2);
            float[] y = new float[1];
            int[] nativePitch = new int[1];
            screen.onActivity(a -> {
                AtomSpectraSpectrogramView view = plot();
                nativePitch[0] = view.linePixels();
                view.centerOn(view.getSnapshot().atRow(216));
                assertTrue(view.probeY(199) > 0);
                y[0] = view.probeY(216) - .25f * view.linePixels();
                float focus = y[0] / view.getHeight();
                timePinch(true, focus, focus, .09f, 2).run();
                timePinch(true, focus, focus, .09f, 2).run();
                assertEquals(2, view.getSnapshot().stride());
            });
            waitFor("enlarged second part", () -> state.intervalLines == 50 && plot().getSnapshot().stride() == 1);
            screen.onActivity(a -> {
                assertEquals(216, plot().getSnapshot().globalRow(plot().rowAt(y[0])));
                assertEquals(plot().linePixels() + nativePitch[0], plot().probeY(200) - plot().probeY(199), 1);
            });
        });
    }

    @Test public void rawPageArrivingDuringSpreadKeepsThePivotAndRowHeight() throws Exception {
        openTimeGrid(2);
        Runnable[] release = new Runnable[1];
        long[] row = new long[1];
        float[] y = new float[1];
        screen.onActivity(a -> {
            AtomSpectraSpectrogramView view = plot();
            int height = view.spectrogramPlotHeightPx(view.getHeight());
            int pitch = view.linePixels();
            y[0] = 120.25f * pitch;
            assertEquals(300 * pitch, height);
            row[0] = view.getSnapshot().globalRow(view.rowAt(y[0]));
            float focus = y[0] / view.getHeight();
            timePinch(true, focus, focus, .09f, 2).run();
            release[0] = timePinch(true, focus, focus, .09f, 2);
            assertEquals(2, view.getSnapshot().stride());
            float gap = SpectrogramZoomTest.projectedY(view, row[0] + 10)
                    - SpectrogramZoomTest.projectedY(view, row[0]);
            assertEquals(20 * pitch, gap, 2);
        });
        waitFor("raw page under two fingers", () -> plot().getSnapshot().stride() == 1);
        screen.onActivity(a -> {
            AtomSpectraSpectrogramView view = plot();
            assertEquals(y[0], SpectrogramZoomTest.projectedY(view, row[0]), 2);
            assertEquals(20 * view.linePixels(), SpectrogramZoomTest.projectedY(view, row[0] + 10)
                    - SpectrogramZoomTest.projectedY(view, row[0]), 2);
            release[0].run();
        });
        waitFor("enlarged raw pitch after release", () -> state.intervalLines == 150 && state.sbin == 1);
        screen.onActivity(a -> {
            assertEquals(row[0], plot().getSnapshot().globalRow(plot().rowAt(y[0])));
            assertEquals(y[0], plot().probeY(row[0]), 2);
        });
    }

    @Test public void reverseAfterPendingSpreadRestoresEvenAPartialBottomLine() throws Exception {
        openTimeGrid(2);
        screen.onActivity(a -> {
            ViewGroup.LayoutParams params = plot().getLayoutParams();
            params.height += plot().linePixels() - 1;
            plot().setLayoutParams(params);
        });
        waitFor("fractional bottom line", () -> plot().linesPerScreen() == 300 && plot().partialLastLine());
        // 300 / 2.49 rounds down to 120. The raw page arrives between gestures.
        float[] spans = new float[2];
        screen.onActivity(a -> {
            float pad = (int) (28 * a.getResources().getDisplayMetrics().density) * .5f / plot().getHeight();
            spans[0] = .07f;
            spans[1] = (spans[0] + pad) * 2.49f - pad;
            timePinch(true, .4f, .4f, .09f, 2).run();
            SpectrogramZoomTest.startPinch(plot(), false, true, spans[0], spans[1], .4f, .4f, () -> {}).run();
            assertEquals(2, plot().getSnapshot().stride());
        });
        waitFor("rounded stretch on raw page", () -> state.intervalLines == 120 && plot().getSnapshot().stride() == 1);
        screen.onActivity(a -> {
            SpectrogramZoomTest.startPinch(plot(), false, false, spans[0], spans[1], .4f, .4f, () -> {}).run();
            assertEquals(0, state.intervalLines);
            timePinch(false, .4f, .4f, .09f, 2).run();
        });
        waitFor("next contraction groups pairs", () -> state.sbin == 2 && plot().getSnapshot().stride() == 2);
    }

    @Test public void fullOverviewCanBeCompressedBeyondFitByPinch() throws Exception {
        openTimeGrid(4);
        rowsCommand(R.string.spg_view_all);
        waitFor("all 1200 rows in 300 groups", () -> state.fitTime && state.sbin == 4
                && plot().probeY(0) > 0 && plot().probeY(1199) > 0);
        screen.onActivity(a -> timePinch(false, .4f, .4f, .09f, 2).run());
        waitFor("pinch beyond fit to eight rows per group", () -> state.sbin == 8
                && plot().getSnapshot().stride() == 8 && plot().probeY(0) > 0 && plot().probeY(1199) > 0);
    }

    @Test public void manualCoarseGroupingIsReachableAgainWithFingers() throws Exception {
        openTimeGrid(16);
        screen.onActivity(a -> timePinch(true, .4f, .4f, .09f, 2).run());
        waitFor("spread to eight rows per group", () -> state.sbin == 8 && plot().getSnapshot().stride() == 8);
        screen.onActivity(a -> timePinch(false, .4f, .4f, .09f, 2).run());
        waitFor("return to manual grouping of sixteen", () -> state.sbin == 16 && plot().getSnapshot().stride() == 16);
        assertEquals(1200, data.archive().total);
    }

    @Test public void pinchAndMenuShareTheMillionRowLimit() throws Exception {
        openTimeGrid(750000);
        screen.onActivity(a -> timePinch(false, .4f, .4f, .09f, 2).run());
        waitFor("pinch capped at the menu maximum", () -> state.sbin == 1000000
                && plot().getSnapshot().stride() == 1000000);
        rowsCommand(R.string.spg_custom);
        fields(1, edits -> assertEquals("1000000", edits.get(0).getText().toString()));
        label(android.R.string.ok);
        assertEquals(1200, data.archive().total);
    }

    @Test public void pinchAboveRecordingKeepsNearestEdgeThroughPreviewAndRelease() throws Exception {
        openTimeGrid(2);
        // Move the pivot down while shrinking, leaving empty space above the first row.
        screen.onActivity(a -> timePinch(false, .40f, .68f, .09f, 2).run());
        waitFor("first group below the empty margin", () -> plot().getSnapshot().stride() == 4
                && plot().probeY(0) > .3f * plot().getHeight());
        float[] edge = new float[1];
        screen.onActivity(a -> {
            AtomSpectraSpectrogramView view = plot();
            assertNull(view.rowAt(.15f * view.getHeight()));
            float top = edge[0] = view.probeY(0);
            Runnable release = timePinch(false, .15f, .15f, .035f, 2);
            float moving = SpectrogramZoomTest.projectedY(view, 0);
            release.run();
            assertEquals("first row jumped during pinch in the empty margin", top, moving, view.linePixels() + 1);
        });
        waitFor("coarser page still anchored below the margin", () -> plot().getSnapshot().stride() == 8
                && Math.abs(plot().probeY(0) - edge[0]) <= plot().linePixels() + 1);
    }

    @Test public void timeMenuZoomDetailAndResetPreserveExactExportAcrossRotation() throws Exception {
        open("First");
        select(false, "10:00:20", "10:00:40", 20, 39);
        rowsCommand(R.string.spg_custom);
        fields(1, edits -> edits.get(0).setText("4"));
        label(android.R.string.ok);
        waitFor("four rows", () -> !state.fitTime && plot().getSnapshot().stride() == 4);
        rowsCommand(R.string.spg_zoom_in);
        waitFor("two rows", () -> plot().getSnapshot().stride() == 2 && state.sbin == 2);
        rowsCommand(R.string.spg_zoom_out);
        waitFor("four rows again", () -> plot().getSnapshot().stride() == 4 && state.sbin == 4);
        rowsCommand(R.string.spg_custom);
        fields(1, edits -> edits.get(0).setText(""));
        label(android.R.string.ok);
        waitFor("empty grouping ignored", () -> activity.hasWindowFocus() && state.sbin == 4);
        rowsCommand(R.string.spg_detail);
        waitFor("raw page", () -> state.sbin == 1 && plot().getSnapshot().stride() == 1);
        rowsCommand(R.string.spg_view_all);
        waitFor("full range", () -> state.fitTime && plot().getSnapshot().totalRows() == ROWS);
        button(R.id.spgMore);
        label(R.string.smenu_energy);
        input("90", "240");
        label(android.R.string.ok);
        waitFor("limited energy", () -> state.energyRequest != null && !state.fitChannels);
        button(R.id.spgMore);
        label(R.string.water_reset);
        waitFor("full plot", () -> state.energyRequest == null && state.fitChannels &&
                state.fitTime && state.horizontalOffsetPx == 0);
        rotate();
        waitFor("exact slice", () -> plot().sliceFirst() == 20 && plot().sliceLast() == 39);
        button(R.id.buttonExportSpectrum);
        fields(1, edits -> edits.get(0).setText(prefix + "AfterZoom"));
        label(R.string.spg_save);
        waitFor("saved slice", () -> activity.hasWindowFocus()
                && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        assertFile(prefix + "AfterZoom", 20, 40);
    }

    @Test public void interruptedPinchRestoresBothAxesAndDoesNotCommitDraftSlice() throws Exception {
        open("First");
        select(false, "10:00:20", "10:00:40", 20, 39);
        button(R.id.spgMore);
        label(R.string.smenu_energy);
        input("101.25", "325.75");
        label(android.R.string.ok);
        waitFor("zoomed channels", () -> state.energyRequest != null && !state.fitChannels
                && plot().getVisibleStartChannel() > 0 && activity.hasWindowFocus());
        button(R.id.spgBackground);
        waitFor("drawing armed", () -> plot().sliceArmed() && plot().pickingBackground());
        screen.onActivity(a -> {
            int left = plot().getVisibleStartChannel(), right = plot().getVisibleEndChannel();
            long first = plot().getSnapshot().globalRow(plot().getVisibleStartRow());
            long last = plot().getSnapshot().globalRow(plot().getVisibleEndRow());
            for (boolean horizontal : new boolean[]{true, false}) {
                // A second finger cancels drawing even when neither finger moves.
                SpectrogramZoomTest.startPinch(plot(), horizontal, true, .12f, .12f, .35f, .35f, () -> {}).run();
                assertFalse(plot().sliceArmed() || plot().drawingSlice() || state.bgSelected);
                SpectrogramZoomTest.startPinch(plot(), horizontal, true, .08f, .22f, .35f, .35f, () -> {});
                plot().draw(new Canvas());
                long now = SystemClock.uptimeMillis();
                MotionEvent cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0, 0, 0);
                try { assertTrue(plot().dispatchTouchEvent(cancel)); } finally { cancel.recycle(); }
                plot().draw(new Canvas());
                assertFalse(plot().snappingChannels());
                assertEquals(left, plot().getVisibleStartChannel());
                assertEquals(right, plot().getVisibleEndChannel());
                assertEquals(first, plot().getSnapshot().globalRow(plot().getVisibleStartRow()));
                assertEquals(last, plot().getSnapshot().globalRow(plot().getVisibleEndRow()));
                assertEquals(20, plot().sliceFirst());
                assertEquals(39, plot().sliceLast());
            }
        });
        button(R.id.spgMore);
        label(R.string.smenu_energy);
        fields(2, edits -> {
            assertEquals("101.25", edits.get(0).getText().toString());
            assertEquals("325.75", edits.get(1).getText().toString());
        });
    }

    @Test public void legacyRecordingIntervalStaysUnselectedUntilAnExplicitQuickChoice() throws Exception {
        open("First");
        int step = Constants.SPG_DELTA_DURATION_MIN;
        int legacy = step * 3 + 1;
        prefs.edit().putInt(CONF_SPG_DELTA_DURATION, legacy).apply();
        button(R.id.spgMore);
        label(R.string.delta_title);
        use("no rounded interval selected", v -> v instanceof ListView,
                v -> assertEquals(ListView.INVALID_POSITION, ((ListView) v).getCheckedItemPosition()));
        recreate();
        use("no rounded interval after recreation", v -> v instanceof ListView,
                v -> assertEquals(ListView.INVALID_POSITION, ((ListView) v).getCheckedItemPosition()));
        label(android.R.string.cancel);
        waitFor("legacy interval retained", () -> activity.hasWindowFocus()
                && SpectrogramIntervalSetting.read(prefs) == legacy);
        button(R.id.spgMore);
        label(R.string.delta_title);
        text(activity.getString(R.string.delta_sec, step * 3));
        waitFor("explicit interval", () -> activity.hasWindowFocus()
                && SpectrogramIntervalSetting.read(prefs) == step * 3);
        button(R.id.spgMore);
        label(R.string.delta_title);
        use("exact interval selected", v -> v instanceof ListView,
                v -> assertEquals(3, ((ListView) v).getCheckedItemPosition()));
        label(android.R.string.cancel);
        assertEquals(step * 3, SpectrogramIntervalSetting.read(prefs));
        assertEquals(ROWS, data.archive().total);
    }

    @Test public void previewToggleDistinguishesVisibleAndHiddenBackgroundWithoutSignal() throws Exception {
        open("First");
        select(true, "10:00:05", "10:00:15", 5, 14);
        waitFor("background only", () -> state.previewVisible && state.bgSelected && !state.fgSelected);
        button(R.id.buttonPreviewToggle);
        waitFor("collapsed background", () -> !state.previewVisible && state.backgroundVisible);
        button(R.id.buttonPreviewToggle);
        waitFor("reopened background", () -> activity.hasWindowFocus() && state.previewVisible
                && !state.fgSelected && plot().regionEdge(true, true) == 5 && plot().regionEdge(true, false) == 14);
        button(R.id.buttonPreviewToggle);
        waitFor("collapsed again", () -> !state.previewVisible);
        button(R.id.spgMore);
        label(R.string.smenu_background);
        waitFor("background retained but hidden", () -> state.bgSelected && !state.backgroundVisible);
        test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
        waitFor("back to plot", () -> activity.hasWindowFocus());
        button(R.id.buttonPreviewToggle);
        input("10:00:20", "10:00:30");
        label(R.string.water_apply);
        waitFor("new signal instead of hidden background", () -> state.previewVisible
                && state.fgSelected && state.bgSelected && !state.backgroundVisible
                && plot().regionEdge(false, true) == 20 && plot().regionEdge(false, false) == 29);
        button(R.id.spgMore);
        label(R.string.smenu_background);
        waitFor("same background restored", () -> state.backgroundVisible
                && plot().regionEdge(true, true) == 5 && plot().regionEdge(true, false) == 14);
        test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
        waitFor("signal retained", () -> activity.hasWindowFocus()
                && plot().regionEdge(false, true) == 20 && plot().regionEdge(false, false) == 29);
    }

    @Test public void quickRecordingIntervalAndBackgroundToggleSurviveRecreation() throws Exception {
        open("First");
        select(true, "10:00:05", "10:00:15", 5, 14);
        button(R.id.spgMore);
        label(R.string.smenu_background);
        waitFor("hidden background", () -> !state.backgroundVisible && state.bgSelected);
        label(R.string.delta_title);
        rotate();
        int seconds = Constants.SPG_DELTA_DURATION_MIN * 2;
        text(activity.getString(R.string.delta_sec, seconds));
        waitFor("interval committed", () -> SpectrogramIntervalSetting.read(prefs) == seconds);
        recreate();
        assertFalse(prefs.getBoolean(CONF_SPG_BACKGROUND_VISIBLE, true));
        assertEquals(seconds, SpectrogramIntervalSetting.read(prefs));
        button(R.id.spgMore);
        label(R.string.smenu_background);
        waitFor("restored background", () -> state.backgroundVisible && state.bgSelected
                && plot().regionEdge(true, true) == 5 && plot().regionEdge(true, false) == 14);
        label(R.string.delta_title);
        label(R.string.delta_off);
        waitFor("recording disabled", () -> SpectrogramIntervalSetting.read(prefs) == 0);
        assertEquals(ROWS, data.archive().total);
    }

    @Test public void expandedBackgroundOnlyExportsTheOriginalIntervalOnce() throws Exception {
        exportSingleExpandedSelection(true);
    }

    @Test public void expandedSignalOnlyExportsTheOriginalIntervalOnce() throws Exception {
        exportSingleExpandedSelection(false);
    }

    private void saveFromExpandedComparison() {
        // The inline button has the same accessibility label until the dialog owns focus.
        waitFor("expanded comparison owns focus", () -> !activity.hasWindowFocus()
                && window().stream().anyMatch(v -> v.getId() == R.id.spvBars));
        use("save expanded interval", v -> v.getId() != R.id.buttonExportSpectrum
                && activity.getString(R.string.spg_save_title)
                .contentEquals(String.valueOf(v.getContentDescription())) && v.isEnabled(), this::click);
    }

    private void exportSingleExpandedSelection(boolean background) throws Exception {
        open("First");
        select(background, "10:00:05", "10:00:15", 5, 14);
        button(R.id.spvExpand);
        String name = prefix + (background ? "ReferenceAlone" : "SignalAlone");
        saveFromExpandedComparison();
        fields(1, edits -> {
            assertFalse(window().stream().anyMatch(v -> v instanceof CheckBox));
            edits.get(0).setText(name);
        });
        label(R.string.spg_save);
        waitOnWorker("single expanded export", () -> {
            DocumentFile saved = folder.findFile(name + ".txt");
            return saved != null && saved.length() > 0;
        });
        waitFor("export finished", () -> activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        waitFor("return to expanded comparison", () -> !activity.hasWindowFocus()
                && window().stream().anyMatch(v -> v.getId() == R.id.spvBars));
        assertFile(name, 5, 15);
        assertNull(folder.findFile(name + "-bg.txt"));
        assertEquals(background, state.bgSelected);
        assertEquals(!background, state.fgSelected);
    }

    @Test public void backgroundOnlyExportRejectsIllegalNamesThenSavesExactlyOnce() throws Exception {
        open("First");
        select(true, "10:00:05", "10:00:15", 5, 14);
        button(R.id.buttonExportSpectrum);
        fields(1, edits -> {
            EditText name = edits.get(0);
            name.setText(prefix);
            for (String invalid : new String[]{"/bad", "bad\u007f"}) {
                name.setError(null);
                name.append(invalid);
                assertEquals(prefix, name.getText().toString());
                assertEquals(app.getString(R.string.spectrogram_spectrum_export_name_invalid_char),
                        String.valueOf(name.getError()));
            }
            name.setText(prefix + "Only");
        });
        rotate();
        fields(1, edits -> assertEquals(prefix + "Only", edits.get(0).getText().toString()));
        label(R.string.spg_save);
        waitFor("background exported", () -> activity.hasWindowFocus()
                && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        assertFile(prefix + "Only", 5, 15);
        assertNull(folder.findFile(prefix + "Only-bg.txt"));
        assertFalse(state.fgSelected);
        assertTrue(state.bgSelected);
    }

    @Test public void metadataRetryUpdatesTheVisibleDateAndSortBeforeOpeningTheSelectedRecording() throws Exception {
        writeRecording("Retimed", 300, 33);
        DocumentFile file = folder.findFile(prefix + "Retimed.aswf");
        assertNotNull(file);
        assertTrue(file.lastModified() > 946684800000L);
        button(R.id.spgOpen);
        use("only this pair", v -> v.getId() == R.id.pickerSearch, v -> ((EditText) v).setText(prefix));
        String actual = new java.text.SimpleDateFormat("dd.MM.yyyy  HH:mm:ss", java.util.Locale.US)
                .format(new java.util.Date(946684800000L));
        for (int pass = 0; pass < 2; pass++) {
            if (pass == 1) rotate();
            boolean checked = pass == 1;
            use("both files after metadata retry", v -> v.getId() == R.id.pickerList
                    && !v.getRootView().findViewById(R.id.pickerLoading).isShown()
                    && ((ListView) v).getChildCount() == 2 && !v.isLayoutRequested(), v -> {
                ListView list = (ListView) v;
                for (int i = 0; i < 2; i++) {
                    View row = list.getChildAt(i);
                    String name = ((TextView) row.findViewById(R.id.pickerTitle)).getText().toString();
                    boolean changed = name.contains(prefix + "Retimed");
                    assertEquals("older file must follow First", i == 1, changed);
                    if (changed) {
                        String date = ((TextView) row.findViewById(R.id.pickerDate)).getText().toString();
                        assertTrue(date, date.endsWith(actual));
                        assertTrue(row.getContentDescription().toString().contains(actual));
                    } else assertTrue(name, name.contains(prefix + "First"));
                    assertEquals(checked && changed, ((CheckBox) row.findViewById(R.id.pickerChecked)).isChecked());
                }
            });
            assertEquals(946684800000L, file.lastModified());
            if (!checked) chooseFile("Retimed");
        }
        button(R.id.pickerOpen);
        waitFor("correct file after re-sort", () -> data.archive() != null && data.archive().total == 33
                && plot().getSnapshot().source == data.archive());
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(data.archive().tail().file.getPath())) {
            assertEquals(301, reader.readRow(0).counts[10]);
        }
    }

    @Test public void safFolderWithoutDisplayNameRemainsAccessibleAndSkipsMissingIds() throws Exception {
        DocumentFile child = folder.createDirectory(prefix + "Folder");
        assertNotNull(child);
        try {
            untimed(child, "NamelessChild", 311);
            button(R.id.spgOpen);
            String title = "▸ " + activity.getString(R.string.spg_ui_untitled);
            use("folder row", v -> v.getId() == R.id.pickerTitle
                    && title.contentEquals(((TextView) v).getText()), v -> {
                assertEquals(title, ((TextView) v).getText().toString());
                View row = v;
                while (row.getParent() instanceof View && !(row.getParent() instanceof android.widget.ListView))
                    row = (View) row.getParent();
                assertEquals(title, row.getContentDescription().toString());
            });
            use("filter to missing ID", v -> v.getId() == R.id.pickerSearch,
                    v -> ((EditText) v).setText("MissingId"));
            use("missing ID ignored", v -> v instanceof TextView
                    && activity.getString(R.string.spg_no_matches).contentEquals(((TextView) v).getText()), v -> {});
            use("reset query", v -> v.getId() == R.id.pickerSearch, v -> ((EditText) v).setText(""));
            use("unnamed folder", v -> v.getId() == R.id.pickerTitle
                    && title.contentEquals(((TextView) v).getText()),
                    this::click);
            chooseFile("NamelessChild");
            button(R.id.pickerOpen);
            waitFor("correct nested file", () -> data.archive() != null && data.archive().total == 1
                    && plot().getSnapshot().source == data.archive());
            try (aswf8.AswfReader reader = aswf8.AswfReader.open(data.archive().tail().file.getPath())) {
                assertEquals(311L, reader.readRow(0).counts[10]);
            }
        } finally {
            for (DocumentFile item : child.listFiles()) assertTrue(item.delete());
            assertTrue(child.delete());
        }
    }

    @Test public void nestedPickerKeepsBothFilesAndManualOrderAfterRefreshAndRotation() throws Exception {
        DocumentFile child = folder.createDirectory(prefix + "Folder");
        assertNotNull(child);
        try {
            untimed(child, "Nested", 301);
            untimed("Root", 701);
            button(R.id.spgOpen);
            use("filter to folder", v -> v.getId() == R.id.pickerSearch,
                    v -> ((EditText) v).setText(prefix + "Folder"));
            chooseFile("Folder");
            use("cleared filter", v -> v.getId() == R.id.pickerSearch &&
                    ((EditText) v).getText().length() == 0, v -> {});
            chooseFile("Nested");
            recreate();
            use("up one level", v -> v.getId() == R.id.pickerTitle &&
                    ((TextView) v).getText().toString().contains(activity.getString(R.string.spg_picker_up)), this::click);
            use("root query", v -> v.getId() == R.id.pickerSearch,
                    v -> ((EditText) v).setText(prefix + "Root"));
            chooseFile("Root");
            button(R.id.pickerRefresh);
            rotate();
            button(R.id.pickerPreview);
            use("both paths", v -> v.getId() == android.R.id.message, v -> {
                String list = ((TextView) v).getText().toString();
                assertTrue(list, list.contains(prefix + "Nested.aswf") && list.contains(prefix + "Root.aswf"));
                assertTrue(list, list.indexOf(prefix + "Nested") < list.indexOf(prefix + "Root"));
            });
            label(android.R.string.ok);
            button(R.id.pickerOpen);
            label(android.R.string.ok);
            waitFor("two selected recordings", () -> data.archive() != null && data.archive().total == 2);
            List<SpectrogramArchive.Part> parts = data.archive().snapshot();
            assertEquals(2, parts.size());
            for (int i = 0; i < 2; i++) {
                try (aswf8.AswfReader reader = aswf8.AswfReader.open(parts.get(i).file.getPath())) {
                    assertEquals(i == 0 ? 301 : 701, reader.readRow(0).counts[10]);
                }
            }
        } finally {
            for (DocumentFile item : child.listFiles()) assertTrue(item.delete());
            assertTrue(child.delete());
        }
    }

    private void notifyFixtureChange() {
        app.getContentResolver().notifyChange(android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(
                SpectrogramTestDocuments.TREE, "fixtures"), null, 0);
    }

    @Test public void providerRenameUpdatesOpenDetailsAndPreservesCheckedDocumentAcrossRotation() throws Exception {
        writeRecording("BeforeRename", 340, 11);
        String oldName = prefix + "BeforeRename.aswf";
        String newName = prefix + "AfterRename.aswf";
        DocumentFile source = folder.findFile(oldName);
        assertNotNull(source);
        button(R.id.spgOpen);
        use("filter to recording", v -> v.getId() == R.id.pickerSearch,
                v -> ((EditText) v).setText(prefix + "BeforeRename"));
        chooseFile("BeforeRename");
        button(R.id.pickerPreview);
        use("original details", v -> v.getId() == android.R.id.message
                && ((TextView) v).getText().toString().contains(oldName), v -> {});
        untimed("Arrived", 135);
        assertEquals(newName, source.getName());
        notifyFixtureChange();
        for (int pass = 0; pass < 3; pass++) {
            if (pass > 0) rotate();
            use("details after provider rename", v -> v.getId() == android.R.id.message
                    && ((TextView) v).getText().toString().contains(newName),
                    v -> assertFalse(((TextView) v).getText().toString().contains(oldName)));
        }
        label(android.R.string.ok);
        use("preview after rename", v -> v.getId() == R.id.pickerName
                && newName.contentEquals(((TextView) v).getText()), v -> {});
        use("find new name", v -> v.getId() == R.id.pickerSearch,
                v -> ((EditText) v).setText(prefix + "AfterRename"));
        use("same selection", v -> v.getId() == R.id.pickerList
                && ((ListView) v).getChildCount() == 1 && !v.isLayoutRequested(), v -> {
            View row = ((ListView) v).getChildAt(0);
            assertTrue(((TextView) row.findViewById(R.id.pickerTitle)).getText().toString().contains("AfterRename"));
            assertTrue(((CheckBox) row.findViewById(R.id.pickerChecked)).isChecked());
        });
        button(R.id.pickerOpen);
        waitFor("original content", () -> data.archive() != null && data.archive().total == 11
                && plot().getSnapshot().source == data.archive());
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(data.archive().tail().file.getPath())) {
            assertEquals(341, reader.readRow(0).counts[10]);
        }
    }

    @Test public void pickerRecalculatesTxtDestinationWhenAnotherFileClaimsThePreviewedName() throws Exception {
        String stem = prefix + "City-2026-11-14_15-13-07";
        DocumentFile text = folder.createFile("text/plain", stem + ".txt");
        assertNotNull(text);
        String input = "FORMAT: 3\ncomment\n0\n0\n0\n0\n" + prefix + "City\ndevice\n1.000123\n5\n1\n0\n3\n"
                + "0\n0\n0\n0\n0\n1000\n0\n30\n1\n1\t2\t0\t0\t5\n";
        try (OutputStream out = app.getContentResolver().openOutputStream(text.getUri(), "w")) {
            out.write(input.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        button(R.id.spgOpen);
        use("filter to TXT", v -> v.getId() == R.id.pickerSearch, v -> ((EditText) v).setText(stem));
        chooseFile("City");
        use("initial destination", v -> v.getId() == R.id.pickerName &&
                (stem + ".aswf").contentEquals(((TextView) v).getText()), v -> {});
        DocumentFile claimed = folder.createFile("application/octet-stream", stem + ".aswf");
        assertNotNull(claimed);
        try (OutputStream out = app.getContentResolver().openOutputStream(claimed.getUri(), "w")) {
            out.write(42);
        }
        notifyFixtureChange();
        use("second file listed", v -> v.getId() == R.id.pickerList &&
                ((ListView) v).getCount() == 2, v -> {});
        String copy = stem + " (2).aswf";
        use("unoccupied destination", v -> v.getId() == R.id.pickerName &&
                copy.contentEquals(((TextView) v).getText()), v -> {});
        button(R.id.pickerPreview);
        use("resolved copy name", v -> v.getId() == android.R.id.message, v -> {
            String preview = ((TextView) v).getText().toString();
            assertTrue(preview, preview.contains(stem + ".txt") && preview.contains(copy));
        });
        DocumentFile second = folder.createFile("application/octet-stream", copy);
        assertNotNull(second);
        notifyFixtureChange();
        String finalName = stem + " (3).aswf";
        use("open details reflect the new conflict", v -> v.getId() == android.R.id.message
                && ((TextView) v).getText().toString().contains(finalName),
                v -> assertFalse(((TextView) v).getText().toString().contains(copy)));
        label(android.R.string.ok);
        use("copy name agrees with details", v -> v.getId() == R.id.pickerName &&
                finalName.contentEquals(((TextView) v).getText()), v -> {});
        button(R.id.pickerOpen);
        waitFor("converted one row", () -> data.archive() != null && plot().getSnapshot().totalRows() == 1);
        File converted = data.archive().tail().file;
        waitOnWorker("published under previewed name", () -> SpectrogramStorage.hasReceipt(app, converted));
        assertEquals(finalName, converted.getName());
        assertNotNull(folder.findFile(finalName));
        assertEquals(0, second.length());
        try (java.io.InputStream in = app.getContentResolver().openInputStream(claimed.getUri())) {
            assertEquals(42, in.read());
            assertEquals(-1, in.read());
        }
    }

    @Test public void pickerDefersReorderingUntilTouchUpAndOpensTheOriginalRow() throws Exception {
        selectWhileFolderChanges("First", "First");
    }

    @Test public void providerRenamesDocumentUnderFingerBeforeSelectionIsCommitted() throws Exception {
        DocumentFile first = folder.findFile(prefix + "First.aswf");
        assertNotNull(first);
        assertTrue(first.delete());
        writeRecording("BeforeRename", 0, ROWS);
        selectWhileFolderChanges("BeforeRename", "AfterRename");
    }

    private void selectWhileFolderChanges(String originalName, String currentName) throws Exception {
        button(R.id.spgOpen);
        use("test documents", v -> v.getId() == R.id.pickerSearch, v -> ((EditText) v).setText(prefix));
        button(R.id.pickerSort);
        label(R.string.spg_ui_name_asc);
        AtomicReference<ListView> list = new AtomicReference<>();
        use("original row ready", v -> v.getId() == R.id.pickerList &&
                ((ListView) v).getCount() == 1 && ((ListView) v).getChildCount() == 1,
                v -> list.set((ListView) v));
        waitFor("headers read", () -> !list.get().getRootView().findViewById(R.id.pickerLoading).isShown());
        long[] down = new long[1];
        float[] point = new float[2];
        screen.onActivity(a -> {
            ListView view = list.get();
            View first = view.getChildAt(0);
            point[0] = view.getWidth() / 2f;
            point[1] = (first.getTop() + first.getBottom()) / 2f;
            down[0] = SystemClock.uptimeMillis();
            MotionEvent press = MotionEvent.obtain(down[0], down[0], MotionEvent.ACTION_DOWN, point[0], point[1], 0);
            try { assertTrue(view.dispatchTouchEvent(press)); } finally { press.recycle(); }
        });
        try {
            untimed("Arrived", 135);
            notifyFixtureChange();
            // Header reads start only after the new directory snapshot reaches the UI thread.
            // A loading indicator alone would also be visible before the provider returned.
            DocumentFile added = folder.findFile(prefix + "Arrived.aswf");
            assertNotNull(added);
            SpectrogramMetadataCache.Document fresh = SpectrogramMetadataCache.stat(app, added.getUri(), null);
            assertNotNull(fresh);
            waitOnWorker("new entry processed during touch", () -> SpectrogramMetadataCache.lookup(app,
                    java.util.Collections.singletonList(fresh), false).containsKey(fresh.key));
            screen.onActivity(a -> {
                assertEquals(1, list.get().getCount());
                TextView title = list.get().getChildAt(0).findViewById(R.id.pickerTitle);
                assertTrue(title.getText().toString().contains(prefix + originalName));
            });
        } finally {
            screen.onActivity(a -> {
                MotionEvent up = MotionEvent.obtain(down[0], SystemClock.uptimeMillis(),
                        MotionEvent.ACTION_UP, point[0], point[1], 0);
                try { list.get().dispatchTouchEvent(up); } finally { up.recycle(); }
            });
        }
        waitFor("new sorted list", () -> list.get().getChildCount() == 2
                && !list.get().getRootView().findViewById(R.id.pickerLoading).isShown());
        use("selected original recording", v -> v.getId() == R.id.pickerName &&
                (prefix + currentName + ".aswf").contentEquals(((TextView) v).getText()), v -> {});
        button(R.id.pickerOpen);
        waitFor("original file opened", () -> data.archive() != null && data.archive().total == ROWS);
        assertEquals(1, data.archive().snapshot().size());
    }

    @Test public void providerNotificationDuringTouchRefreshesWithoutLosingCheckedFile() throws Exception {
        button(R.id.spgOpen);
        use("test documents", v -> v.getId() == R.id.pickerSearch, v -> ((EditText) v).setText(prefix));
        chooseFile("First");
        AtomicReference<ListView> list = new AtomicReference<>();
        long down = SystemClock.uptimeMillis();
        use("hold file list", v -> v.getId() == R.id.pickerList, v -> {
            list.set((ListView) v);
            MotionEvent event = MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, 10, 10, 0);
            try { v.dispatchTouchEvent(event); } finally { event.recycle(); }
        });
        try {
            untimed("Arrived", 135);
            android.net.Uri children = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(
                    SpectrogramTestDocuments.TREE, "fixtures");
            app.getContentResolver().notifyChange(children, null, 0);
        } finally {
            screen.onActivity(a -> {
                MotionEvent event = MotionEvent.obtain(down, SystemClock.uptimeMillis(),
                        MotionEvent.ACTION_CANCEL, 10, 10, 0);
                try { list.get().dispatchTouchEvent(event); } finally { event.recycle(); }
            });
        }
        use("file appeared without manual reload", v -> v.getId() == R.id.pickerTitle &&
                ((TextView) v).getText().toString().contains(prefix + "Arrived"), v -> {});
        button(R.id.pickerOpen);
        waitFor("only originally checked file", () -> data.archive() != null && data.archive().total == ROWS);
        assertEquals(1, data.archive().snapshot().size());
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(data.archive().tail().file.getPath())) {
            assertEquals(777, reader.readRow(0).counts[1023]);
        }
    }

    @Test public void pickerShowsFirstVerifiedTextBeforeSlowNextDocument() throws Exception {
        DocumentFile child = folder.createDirectory(prefix + "Folder");
        assertNotNull(child);
        DocumentFile gate = folder.createFile("text/plain", prefix + "Hold.txt");
        assertNotNull(gate);
        try {
            for (String name : new String[]{"Available", "AvailableB", "Delayed"}) {
                DocumentFile file = child.createFile("text/plain", name + ".txt");
                assertNotNull(file);
                try (OutputStream out = app.getContentResolver().openOutputStream(file.getUri(), "w")) {
                    out.write(SpectrogramTestDocuments.legacyRecording(prefix + name, start));
                }
            }
            button(R.id.spgOpen);
            chooseFile("Folder");
            waitOnWorker("delayed TXT read", () -> gate.length() == 1);
            use("first verified TXT while another is pending", v -> v.getId() == R.id.pickerTitle
                    && ((TextView) v).getText().toString().equals(prefix + "Available"),
                    v -> assertTrue(v.getRootView().findViewById(R.id.pickerLoading).isShown()));
            use("filter while reading", v -> v.getId() == R.id.pickerSearch,
                    v -> ((EditText) v).setText(prefix + "AvailableB"));
            use("matching TXT from incomplete batch", v -> v.getId() == R.id.pickerTitle
                    && ((TextView) v).getText().toString().equals(prefix + "AvailableB"),
                    v -> assertTrue(v.getRootView().findViewById(R.id.pickerLoading).isShown()));
            use("clear filter", v -> v.getId() == R.id.pickerSearch, v -> ((EditText) v).setText(""));
            assertTrue(gate.delete());
            use("all TXT rows and parent", v -> v.getId() == R.id.pickerList && ((ListView) v).getCount() == 4,
                    v -> {});
            button(R.id.pickerCancel);
        } finally {
            if (gate.exists()) gate.delete();
            for (DocumentFile item : child.listFiles()) assertTrue(item.delete());
            assertTrue(child.delete());
        }
    }

    @Test public void pickerHidesNativeSpectrumButKeepsLegacyRecordingWithSameHeader() throws Exception {
        String stem = prefix + "Mixed";
        Spectrum signal = new Spectrum(1024).setSpectrum(recordingCounts(0, 0)).setSpectrumTime(1)
                .setSpectrumDate(start).setDeviceInfo("meter").updateComments().setSuffix(stem);
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        new SpectrumFileAS().addSpectrum(signal).saveSpectrumAndCloseStream(
                new java.io.OutputStreamWriter(bytes, java.nio.charset.StandardCharsets.UTF_8), app);
        // Both are FORMAT: 3. Only the time series continues after the baseline.
        for (String suffix : new String[]{"Single", "Series"}) {
            DocumentFile file = folder.createFile("text/plain", stem + suffix + ".txt");
            assertNotNull(file);
            try (OutputStream out = app.getContentResolver().openOutputStream(file.getUri(), "w")) {
                bytes.writeTo(out);
                if (suffix.equals("Series")) {
                    String row = (start + 1000) + "\n0\n0\n1\n" + android.text.TextUtils.join("", java.util.Collections.nCopies(1023, "0\t")) + "7\n";
                    out.write(row.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                }
            }
        }
        button(R.id.spgOpen);
        use("mixed folder", v -> v.getId() == R.id.pickerSearch, v -> ((EditText) v).setText(stem));
        use("finished listing the time series", v -> v.getId() == R.id.pickerList
                && ((ListView) v).getCount() > 0 && !v.getRootView().findViewById(R.id.pickerLoading).isShown(),
                v -> assertEquals("Standalone spectrum listed alongside the time series", 1, ((ListView) v).getCount()));
        use("only the legacy recording", v -> v.getId() == R.id.pickerTitle, this::click);
        button(R.id.pickerOpen);
        waitFor("legacy row", () -> data.archive() != null && plot().getSnapshot().totalRows() == 1);
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(data.archive().tail().file.getPath())) {
            assertEquals(7, reader.readRow(0).counts[1023]);
        }
    }

    @Test public void pickerConvertsLegacyTextToPreviewedNameAndReopensPublishedBytes() throws Exception {
        String name = prefix + "Legacy";
        DocumentFile text = folder.createFile("text/plain", name + ".txt");
        assertNotNull(text);
        StringBuilder input = new StringBuilder("FORMAT: 3\ncomment\n0\n0\n0\n0\n")
                .append(name).append("\ndevice\n1.000123\n5\n1\n0\n3\n0\n0\n0\n0\n0\n");
        String[] locations = {"0\n30", "-42.5\n0", "0\n0"};
        for (int i = 0; i < 3; i++)
            input.append((i + 1) * 1000).append('\n').append(locations[i]).append("\n1\n1\t2\t0\t0\t5\n");
        byte[] source = input.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
        try (OutputStream out = app.getContentResolver().openOutputStream(text.getUri(), "w")) {
            out.write(source);
        }
        button(R.id.spgOpen);
        use("legacy filter", v -> v.getId() == R.id.pickerSearch, v -> ((EditText) v).setText(name));
        chooseFile("Legacy");
        AtomicReference<String> expected = new AtomicReference<>();
        use("proposed ASWF name", v -> v.getId() == R.id.pickerName &&
                ((TextView) v).getText().toString().endsWith(".aswf"),
                v -> expected.set(((TextView) v).getText().toString()));
        assertTrue(expected.get(), expected.get().startsWith(prefix));
        button(R.id.pickerPreview);
        use("source and copy", v -> v.getId() == android.R.id.message, v -> {
            String preview = ((TextView) v).getText().toString();
            assertTrue(preview, preview.contains(name + ".txt") && preview.contains(expected.get()));
        });
        label(android.R.string.ok);
        button(R.id.pickerOpen);
        waitFor("converted rows", () -> data.archive() != null && plot().getSnapshot().totalRows() == 3);
        File converted = data.archive().tail().file;
        assertEquals(8, SpectrogramReader.version(converted));
        waitOnWorker("verified publication", () -> SpectrogramStorage.hasReceipt(app, converted));
        DocumentFile published = folder.findFile(expected.get());
        assertNotNull(expected.get(), published);
        assertTrue(published.length() > 0);
        try (android.os.ParcelFileDescriptor in = app.getContentResolver().openFileDescriptor(text.getUri(), "r");
             FileInputStream stream = new FileInputStream(in.getFileDescriptor())) {
            byte[] unchanged = new byte[source.length];
            new java.io.DataInputStream(stream).readFully(unchanged);
            assertArrayEquals(source, unchanged);
            assertEquals(-1, stream.read());
        }
        rotate();
        SpectrogramArchive previous = data.archive();
        button(R.id.spgOpen);
        use("published name", v -> v.getId() == R.id.pickerSearch,
                v -> ((EditText) v).setText(expected.get()));
        chooseFile("Legacy");
        button(R.id.pickerOpen);
        waitFor("published SAF copy", () -> data.archive() != null && data.archive() != previous
                && data.archive().tail().owned && plot().getSnapshot().source == data.archive()
                && plot().getSnapshot().totalRows() == 3);
        data.archive().awaitVerified(new CancellationToken());
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(data.archive().tail().file.getPath())) {
            assertEquals(3, reader.readAll().size());
            org.json.JSONObject metadata = reader.metadata();
            assertEquals("1000123", metadata.getString("base_us"));
            org.json.JSONArray lines = metadata.getJSONObject("original").getJSONArray("lines");
            assertEquals(11, lines.length());
            String[] original = input.toString().split("\n", 12);
            for (int i = 0; i < 11; i++) assertEquals(original[i], lines.getString(i));
            for (int i = 0; i < 3; i++) {
                assertEquals(i != 2, reader.readRow(i).fields.containsKey(1));
                assertArrayEquals(new double[]{0, 3}, reader.readRow(i).calibration, 0);
                assertArrayEquals(new long[]{1, 2, 0, 0, 5}, reader.readRow(i).counts);
                assertEquals(1000000, reader.readRow(i).durationUs);
            }
        }
    }

    private void writeLegacyText(DocumentFile file, String title, long recordingStart) throws Exception {
        try (OutputStream out = app.getContentResolver().openOutputStream(file.getUri(), "w")) {
            out.write(SpectrogramTestDocuments.legacyRecording(title, recordingStart));
        }
    }

    @Test public void changedLegacyTxtUnderFilterUpdatesPreviewAndOpensReplacementAfterRotation() throws Exception {
        String stem = prefix + "Mutable";
        String oldTitle = stem + "Old";
        String newTitle = stem + "NewTitle";
        DocumentFile text = null;
        try {
            text = folder.createFile("text/plain", stem + ".txt");
            assertNotNull(text);
            writeLegacyText(text, oldTitle, start);
            button(R.id.spgOpen);
            use("filter to mutable text", v -> v.getId() == R.id.pickerSearch,
                    v -> ((EditText) v).setText(stem));
            use("original legacy title", v -> v.getId() == R.id.pickerTitle &&
                    oldTitle.equals(((TextView) v).getText().toString()), v -> {});
            chooseFile("MutableOld");
            AtomicReference<String> original = new AtomicReference<>();
            use("original destination", v -> v.getId() == R.id.pickerName &&
                    ((TextView) v).getText().toString().endsWith(".aswf"),
                    v -> original.set(((TextView) v).getText().toString()));
            use("original metadata finished", v -> v.getId() == R.id.pickerSearch &&
                    !v.getRootView().findViewById(R.id.pickerLoading).isShown(), v -> {});
            writeLegacyText(text, newTitle, start + 4000L);
            notifyFixtureChange();
            use("replacement title under filter", v -> v.getId() == R.id.pickerTitle &&
                    newTitle.equals(((TextView) v).getText().toString()), v -> {});
            AtomicReference<String> replacement = new AtomicReference<>();
            use("replacement copy destination", v -> {
                if (v.getId() != R.id.pickerName) return false;
                String name = ((TextView) v).getText().toString();
                return name.endsWith(".aswf") && !name.equals(original.get());
            }, v -> replacement.set(((TextView) v).getText().toString()));
            assertNotNull(replacement.get());
            rotate();
            use("replacement retained after rotation", v -> {
                if (v.getId() != R.id.pickerList) return false;
                ListView list = (ListView) v;
                View root = v.getRootView();
                if (root.findViewById(R.id.pickerLoading).isShown() || list.getChildCount() != 1) return false;
                View row = list.getChildAt(0);
                return newTitle.equals(((TextView) row.findViewById(R.id.pickerTitle)).getText().toString())
                        && ((CheckBox) row.findViewById(R.id.pickerChecked)).isChecked()
                        && root.findViewById(R.id.pickerOpen).isEnabled();
            }, v -> {});
            button(R.id.pickerOpen);
            waitFor("replacement legacy rows opened", () -> {
                AtomSpectraSpectrogramData.Snapshot page = plot().getSnapshot();
                return page != null && data.archive() != null && page.source == data.archive()
                        && page.totalRows() == 1;
            });
            data.archive().awaitVerified(new CancellationToken());
            try (aswf8.AswfReader reader = aswf8.AswfReader.open(data.archive().tail().file.getPath())) {
                assertEquals(1, reader.rowCount());
                assertArrayEquals(new long[]{1, 2, 0, 0, 5}, reader.readRow(0).counts);
                org.json.JSONArray lines = reader.metadata().getJSONObject("original").getJSONArray("lines");
                StringBuilder source = new StringBuilder();
                for (int i = 0; i < lines.length(); i++) source.append(lines.getString(i)).append('\n');
                String originalText = source.toString();
                assertTrue(originalText, originalText.contains(newTitle));
                assertFalse(originalText, originalText.contains(oldTitle));
            }
        } finally {
            if (text != null && text.exists()) assertTrue(text.delete());
        }
    }

    @Test public void legacyTxtBecomingStandaloneDropsSelectionDuringFilterAndOpensAnotherAfterRotation()
            throws Exception {
        String stem = prefix + "Mutable";
        DocumentFile text = null;
        try {
            text = folder.createFile("text/plain", stem + ".txt");
            assertNotNull(text);
            writeLegacyText(text, stem, start);
            button(R.id.spgOpen);
            use("filter to selected legacy text", v -> v.getId() == R.id.pickerSearch,
                    v -> ((EditText) v).setText(stem));
            use("legacy text row", v -> v.getId() == R.id.pickerTitle &&
                    stem.equals(((TextView) v).getText().toString()), v -> {});
            chooseFile("Mutable");
            use("selected legacy text ready", v -> {
                if (v.getId() != R.id.pickerName) return false;
                return !v.getRootView().findViewById(R.id.pickerLoading).isShown()
                        && ((TextView) v).getText().toString().endsWith(".aswf");
            }, v -> {});
            Spectrum signal = new Spectrum(1024).setSpectrum(recordingCounts(0, 0)).setSpectrumTime(1)
                    .setSpectrumDate(start).setDeviceInfo("meter").updateComments().setSuffix(stem);
            java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
            new SpectrumFileAS().addSpectrum(signal).saveSpectrumAndCloseStream(
                    new java.io.OutputStreamWriter(bytes, java.nio.charset.StandardCharsets.UTF_8), app);
            try (OutputStream out = app.getContentResolver().openOutputStream(text.getUri(), "w")) {
                bytes.writeTo(out);
            }
            notifyFixtureChange();
            use("unlisted replacement drops checked legacy text", v -> {
                if (v.getId() != R.id.pickerCancel) return false;
                View root = v.getRootView();
                ListView list = root.findViewById(R.id.pickerList);
                return !root.findViewById(R.id.pickerLoading).isShown() && list.getCount() == 0
                        && !root.findViewById(R.id.pickerOpen).isEnabled();
            }, v -> assertFalse(v.getRootView().findViewById(R.id.pickerPreview).isShown()));
            use("clear filter after dropped selection", v -> v.getId() == R.id.pickerSearch,
                    v -> ((EditText) v).setText(""));
            use("unmodified recording available without selection", v -> {
                if (v.getId() != R.id.pickerList) return false;
                ListView list = (ListView) v;
                View root = v.getRootView();
                if (root.findViewById(R.id.pickerLoading).isShown() || list.getChildCount() != 1) return false;
                View row = list.getChildAt(0);
                return ((TextView) row.findViewById(R.id.pickerTitle)).getText().toString().contains(prefix + "First")
                        && !((CheckBox) row.findViewById(R.id.pickerChecked)).isChecked()
                        && !root.findViewById(R.id.pickerOpen).isEnabled();
            }, v -> {});
            rotate();
            use("dropped selection stays absent after rotation", v -> {
                if (v.getId() != R.id.pickerList) return false;
                ListView list = (ListView) v;
                View root = v.getRootView();
                if (root.findViewById(R.id.pickerLoading).isShown() || list.getChildCount() != 1) return false;
                View row = list.getChildAt(0);
                return ((TextView) row.findViewById(R.id.pickerTitle)).getText().toString().contains(prefix + "First")
                        && !((CheckBox) row.findViewById(R.id.pickerChecked)).isChecked()
                        && !root.findViewById(R.id.pickerOpen).isEnabled();
            }, v -> {});
            chooseFile("First");
            button(R.id.pickerOpen);
            waitFor("intact recording opened after dropped selection", () -> {
                AtomSpectraSpectrogramData.Snapshot page = plot().getSnapshot();
                return page != null && data.archive() != null && page.source == data.archive()
                        && page.totalRows() == ROWS;
            });
            data.archive().awaitVerified(new CancellationToken());
            try (aswf8.AswfReader reader = aswf8.AswfReader.open(data.archive().tail().file.getPath())) {
                assertEquals(ROWS, reader.rowCount());
                assertEquals(777, reader.readRow(0).counts[1023]);
                assertEquals(ROWS, reader.readRow(ROWS - 1).counts[10]);
            }
        } finally {
            if (text != null && text.exists()) assertTrue(text.delete());
        }
    }

    @Test public void changingSafStampKeepsSelectedNativeReplacementThroughFilterAndRotation() throws Exception {
        DocumentFile target = null, donor = null;
        try {
            writeRecording("ChangingStamp", 5, 7);
            target = folder.findFile(prefix + "ChangingStamp.aswf");
            assertNotNull(target);
            writeRecording("Donor", 900, 13);
            donor = folder.findFile(prefix + "Donor.aswf");
            assertNotNull(donor);
            button(R.id.spgOpen);
            use("filter changing recording", v -> v.getId() == R.id.pickerSearch,
                    v -> ((EditText) v).setText(prefix + "ChangingStamp"));
            use("changing row ready", v -> v.getId() == R.id.pickerList && !v.isLayoutRequested()
                    && !v.getRootView().findViewById(R.id.pickerLoading).isShown()
                    && ((ListView) v).getChildCount() == 1, v -> {});
            chooseFile("ChangingStamp");
            use("native selection before replacement", v -> v.getId() == R.id.pickerName &&
                    (prefix + "ChangingStamp.aswf").contentEquals(((TextView) v).getText()), v -> {});
            try (java.io.InputStream in = app.getContentResolver().openInputStream(donor.getUri());
                 OutputStream out = app.getContentResolver().openOutputStream(target.getUri(), "w")) {
                assertNotNull(in);
                assertNotNull(out);
                byte[] buffer = new byte[4096];
                for (int n; (n = in.read(buffer)) != -1;) out.write(buffer, 0, n);
            }
            DocumentFile replaced = target;
            long written = replaced.lastModified();
            assertTrue(written > 0);
            notifyFixtureChange();
            waitOnWorker("provider timestamp changes while refreshing", () -> replaced.lastModified() != written);
            use("replaced native selection remains ready", v -> {
                if (v.getId() != R.id.pickerCancel) return false;
                View root = v.getRootView();
                ListView list = root.findViewById(R.id.pickerList);
                if (root.findViewById(R.id.pickerLoading).isShown() || list.getChildCount() != 1
                        || !root.findViewById(R.id.pickerOpen).isEnabled()) return false;
                View row = list.getChildAt(0);
                return ((TextView) row.findViewById(R.id.pickerTitle)).getText().toString()
                        .contains(prefix + "ChangingStamp")
                        && ((CheckBox) row.findViewById(R.id.pickerChecked)).isChecked();
            }, v -> {});
            rotate();
            use("replaced native selection preserved after rotation", v -> {
                if (v.getId() != R.id.pickerCancel) return false;
                View root = v.getRootView();
                ListView list = root.findViewById(R.id.pickerList);
                if (root.findViewById(R.id.pickerLoading).isShown() || list.getChildCount() != 1
                        || !root.findViewById(R.id.pickerOpen).isEnabled()) return false;
                View row = list.getChildAt(0);
                return ((TextView) row.findViewById(R.id.pickerTitle)).getText().toString()
                        .contains(prefix + "ChangingStamp")
                        && ((CheckBox) row.findViewById(R.id.pickerChecked)).isChecked();
            }, v -> {});
            button(R.id.pickerOpen);
            waitFor("replaced native rows opened", () -> {
                AtomSpectraSpectrogramData.Snapshot page = plot().getSnapshot();
                return page != null && data.archive() != null && page.source == data.archive()
                        && page.totalRows() == 13;
            });
            data.archive().awaitVerified(new CancellationToken());
            try (aswf8.AswfReader reader = aswf8.AswfReader.open(data.archive().tail().file.getPath())) {
                assertEquals(13, reader.rowCount());
                assertEquals(901, reader.readRow(0).counts[10]);
                assertEquals(913, reader.readRow(12).counts[10]);
                assertEquals(777, reader.readRow(0).counts[1023]);
            }
        } finally {
            if (target != null && target.exists()) assertTrue(target.delete());
            if (donor != null && donor.exists()) assertTrue(donor.delete());
        }
    }

    @Test public void inaccessibleWorkingTreeFallsBackToLocalRecordingWithoutChangingFolder() throws Exception {
        withLocalRecording((local, missing) -> verifyLocalFallback(local, missing));
    }

    @Test public void fileUriWithHostCannotRedirectPickerToALocalPath() throws Exception {
        withLocalRecording((local, missing) -> {
            File folder = new File(app.getCacheDir(), prefix + "Folder");
            assertTrue(folder.mkdir());
            File decoy = new File(folder, prefix + "Decoy.aswf");
            try {
                java.nio.file.Files.copy(local.toPath(), decoy.toPath());
                String remote = Uri.fromFile(folder).buildUpon().authority("remote").build().toString();
                prefs.edit().putString(CONF_DIRECTORY_SELECTED, remote).apply();
                button(R.id.spgOpen);
                use("filter to the two recordings", v -> v.getId() == R.id.pickerSearch,
                        v -> ((EditText) v).setText(prefix));
                chooseFile("Local");
                use("only the on-device entry", v -> v.getId() == R.id.pickerList,
                        v -> assertEquals(1, ((ListView) v).getCount()));
                button(R.id.pickerOpen);
                waitFor("device recording opened", () -> data.archive() != null && data.archive().total == 1);
                assertEquals(local, data.archive().tail().file);
                assertEquals(remote, PrefHelper.getWorkingDir(app, false));
            } finally {
                if (decoy.exists()) assertTrue(decoy.delete());
                assertTrue(folder.delete());
            }
        });
    }

    private void verifyLocalFallback(File local, String missing) throws Exception {
        for (String setting : new String[]{missing, null}) {
            prefs.edit().putString(CONF_DIRECTORY_SELECTED, setting).apply();
            button(R.id.spgOpen);
            use("local filter", v -> v.getId() == R.id.pickerSearch,
                    v -> ((EditText) v).setText(prefix + "Local"));
            chooseFile("Local");
            button(R.id.pickerOpen);
            waitFor("local rows", () -> data.archive() != null && data.archive().total == 1
                    && plot().getSnapshot().source == data.archive() && activity.hasWindowFocus());
            assertEquals(setting, PrefHelper.getWorkingDir(app, false));
            assertEquals(local, data.archive().tail().file);
            assertFalse(data.archive().tail().owned);
            assertArrayEquals(new double[]{3, 5, 7}, data.takeSnapshot().averageSpectrum(0, 0, 0, 0), 0);
            button(R.id.spgMore);
            label(R.string.smenu_close);
            label(R.string.smenu_confirm);
            button(R.id.pickerCancel);
            waitFor("local file closed", () -> data.archive() == null);
            assertTrue(local.isFile());
        }
    }

    private interface LocalScenario {
        void run(File local, String missing) throws Exception;
    }

    private void withLocalRecording(LocalScenario scenario) throws Exception {
        File local = new File(new File(app.getFilesDir(), "spectrograms"), prefix + "Local.aswf");
        String series = java.util.UUID.randomUUID().toString();
        SpectrogramCatalog.initialize(app);
        assertTrue(local.getParentFile().isDirectory() || local.getParentFile().mkdirs());
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(local.getPath(), 3)) {
                writer.write(new long[]{3, 5, 7}, 1000000);
                writer.complete();
            }
            SpectrogramCatalog.register(app, local, series);
            String missing = android.provider.DocumentsContract.buildTreeDocumentUri(
                    SpectrogramTestDocuments.AUTHORITY, "not-granted").toString();
            scenario.run(local, missing);
        } finally {
            data.clear();
            app.getSharedPreferences("aswf-series", 0).edit().remove(series).commit();
            if (local.exists()) assertTrue(local.delete());
        }
    }

    private void closeSearchHeader() {
        use("close search header", v -> v instanceof TextView && "×".contentEquals(((TextView) v).getText())
                && activity.getString(android.R.string.cancel).contentEquals(String.valueOf(v.getContentDescription())),
                this::click);
    }

    @Test public void sixQuietHoursGiveAnEmptyGrowthResultWithoutInsufficientDataWarning() throws Exception {
        openSearchSeries("QuietGrowth", start, 6, 3600, 128, index -> {
            long[] counts = new long[128];
            java.util.Arrays.fill(counts, 20L);
            return counts;
        });
        button(R.id.spgSearch);
        use("enable growth", v -> v.getId() == R.id.searchGrowth, v -> {
            if (!((CheckBox) v).isChecked()) click(v);
        });
        use("disable bursts", v -> v.getId() == R.id.searchBursts, v -> {
            if (((CheckBox) v).isChecked()) click(v);
        });
        label(R.string.search_start);
        String empty = app.getString(R.string.search_empty);
        String insufficient = app.getString(R.string.search_no_growth);
        for (int pass = 0; pass < 2; pass++) {
            if (pass == 1) rotate();
            use("growth tested with no significant trend",
                    v -> v instanceof TextView && empty.contentEquals(((TextView) v).getText()), v -> {
                        assertFalse(window().stream().anyMatch(x -> x instanceof TextView
                                && insufficient.contentEquals(((TextView) x).getText())));
                        assertFalse(window().stream().anyMatch(x -> x.getId() == R.id.hitOpen));
                    });
        }
        closeSearchHeader();
        waitFor("quiet archive remains open", () -> activity.hasWindowFocus()
                && plot().getSnapshot().source == data.archive() && data.archive().total == 6);
    }

    @Test public void driftGraphPreservesOneCountPerHourThroughRotationAndComparison() throws Exception {
        openSearchSeries("Drift", start, 6, 3600, 128, index -> {
            long[] counts = new long[128];
            counts[40] = 1 + index * 1000L;
            counts[42] = 30000 - counts[40];
            return counts;
        });
        button(R.id.spgSearch);
        label(R.string.search_start);
        label(R.string.search_drift);
        button(R.id.hitGraph);
        use("drift warning", v -> v instanceof TextView &&
                activity.getString(R.string.search_drift_help).contentEquals(((TextView) v).getText()), v -> {});
        String weak = new java.text.DecimalFormat("0.##E0").format(1.0 / 3600);
        String expected = "14.12 10:00 – 11:00 · " + weak + " " + activity.getString(R.string.spg_cps);
        for (int turn = 0; turn < 2; turn++) {
            if (turn == 1) rotate();
            boolean first = turn == 0;
            use("hourly trend", v -> v instanceof SpectrogramTrendView && v.getWidth() > 0, v -> {
                SpectrogramTrendView trend = (SpectrogramTrendView) v;
                if (first) {
                    assertTrue(trend.selected() > 0);
                    long t = SystemClock.uptimeMillis();
                    for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
                        MotionEvent e = MotionEvent.obtain(t, t + (action == MotionEvent.ACTION_UP ? 40 : 0),
                                action, 1, v.getHeight() / 2f, 0);
                        try { assertTrue(trend.dispatchTouchEvent(e)); } finally { e.recycle(); }
                    }
                }
                assertEquals(0, trend.selected());
                assertEquals(expected, trend.getContentDescription().toString());
                assertTrue(window().stream().anyMatch(w -> w instanceof TextView
                        && expected.contentEquals(((TextView) w).getText())));
            });
        }
        label(R.string.search_trend_tip);
        curves(view -> assertTrue(view.zoomWidth() > 0));
        checkEventPeriod(R.id.spgBackground, R.string.search_early, "10:00 – 12:00");
        checkEventPeriod(R.id.spgSelect, R.string.search_late, "14:00 – 16:00");
        test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
        use("original point after comparison", v -> v instanceof SpectrogramTrendView
                && expected.contentEquals(v.getContentDescription()), v -> {});
    }

    @Test public void searchLimitIsVisibleAndStrongestLateBurstCanStillBeOpened() throws Exception {
        prefs.edit().putBoolean("spg_group_bursts", false).apply();
        openSearchSeries("Many", start, 502 * 11, 1, 1, index -> {
            int block = index / 11;
            int peak = block == 500 ? 10000 : block == 501 ? 150 : 500;
            return new long[]{index % 11 == 10 ? peak : 1};
        });
        button(R.id.spgSearch);
        label(R.string.search_start);
        for (int turn = 0; turn < 2; turn++) {
            if (turn == 1) rotate();
            use("truncated results", v -> v instanceof TextView &&
                    activity.getString(R.string.search_limit).contentEquals(((TextView) v).getText()), v -> {});
            use("strongest event", v -> v.getId() == R.id.hitRows, v -> assertEquals(
                    activity.getString(R.string.event_single_row, 5511), ((TextView) v).getText().toString()));
        }
        button(R.id.hitOpen);
        waitFor("strongest burst selected", () -> activity.hasWindowFocus()
                && plot().sliceFirst() == 5510 && plot().sliceLast() == 5510);
    }

    private void openSearchSeries(String name, long origin, int rows, int seconds, int channels,
                                  java.util.function.IntFunction<long[]> counts) throws Exception {
        File file = new File(app.getCacheDir(), prefix + name + ".aswf");
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(
                    file.getPath(), channels)) {
                for (int i = 0; i < rows; i++) {
                    long end = origin + (i + 1) * seconds * 1000L;
                    writer.write(aswf8.Spectrum.of(end * 10000L, seconds * 1000000L, 1, i, 0,
                            counts.apply(i), null, null));
                }
                writer.complete();
            }
            DocumentFile doc = folder.createFile("application/octet-stream", file.getName());
            assertNotNull(doc);
            try (OutputStream out = app.getContentResolver().openOutputStream(doc.getUri(), "w")) {
                java.nio.file.Files.copy(file.toPath(), out);
            }
        } finally { assertTrue(file.delete()); }
        open(name, rows);
    }

    @Test public void burstAcrossMidnightKeepsBothDatesAndReferenceThroughRotation() throws Exception {
        compareTimedBurst(80);
    }

    @Test public void burstAtFirstRowUsesLaterReferenceWithItsRealTimes() throws Exception {
        compareTimedBurst(0);
    }

    private void compareTimedBurst(int spike) throws Exception {
        Calendar clock = Calendar.getInstance();
        clock.clear();
        clock.set(2026, Calendar.DECEMBER, 31, 23, 59, 0);
        long origin = clock.getTimeInMillis() - spike * 60000L;
        openSearchSeries("Midnight", origin, 128, 60, 128, index -> {
            long[] counts = new long[128];
            counts[1] = index == spike ? 800 : 10;
            return counts;
        });
        button(R.id.spgSearch);
        label(R.string.search_start);
        String event = activity.getString(R.string.event_single_row, spike + 1);
        use("single one-minute burst", v -> v.getId() == R.id.hitRows
                && event.contentEquals(((TextView) v).getText()), v -> {});
        button(R.id.hitCompare);
        SpectrogramArchive archive = data.archive();
        for (int turn = 0; turn < 2; turn++) {
            if (turn == 1) rotate();
            curves(view -> assertTrue(view.zoomWidth() > 0));
            narrowComparisonPanel();
            checkEventPeriod(R.id.spgSelect, R.string.event_sliced, "31.12 23:59 – 01.01 00:00");
            checkEventPeriod(R.id.spgBackground, R.string.event_bg,
                    spike == 0 ? "00:02 – 00:10" : "22:53 – 23:57");
            assertSame(archive, data.archive());
        }
        test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
        button(R.id.hitOpen);
        waitFor("opening the same burst", () -> activity.hasWindowFocus()
                && plot().sliceFirst() == spike && plot().sliceLast() == spike);
    }

    private void checkEventPeriod(int id, int title, String value) {
        use("event period " + value, v -> v.getId() == id, v -> {
            TextView label = (TextView) v;
            assertEquals(activity.getString(title) + " " + value, label.getContentDescription().toString());
            assertTrue(label.getText().toString(), label.getText().toString().endsWith("\n" + value));
            assertFalse("a search result is read-only", label.hasOnClickListeners());
            assertPeriodFits(label);
        });
    }

    @Test public void searchReadErrorSurvivesRotationAndRetryKeepsSlice() throws Exception {
        open("First");
        select(false, "10:00:15", "10:01:45", 15, 104);
        button(R.id.spgSearch);
        SpectrogramArchive.Part part = data.archive().tail();
        assertTrue(part.owned);
        File offline = new File(part.file.getParentFile(), prefix + "offline");
        assertFalse(offline.exists());
        String error = activity.getString(R.string.spectrogram_load_error, "");
        assertTrue(part.file.renameTo(offline));
        try {
            label(R.string.search_start);
            use("search read error", v -> v instanceof TextView &&
                    ((TextView) v).getText().toString().startsWith(error), v -> {});
        } finally {
            assertTrue(offline.renameTo(part.file));
        }
        rotate();
        use("error after rotation", v -> v instanceof TextView &&
                ((TextView) v).getText().toString().startsWith(error), v -> {});
        label(R.string.search_start);
        label(R.string.search_edit);
        use("editing after retry", v -> v.getId() == R.id.searchSensitivity, form -> {
            for (View v : window()) if (v instanceof TextView)
                assertFalse(((TextView) v).getText().toString().startsWith(error));
        });
        closeSearchHeader(); // Return from editing to results.
        closeSearchHeader();
        waitFor("search retried with original slice", () -> activity.hasWindowFocus()
                && plot().sliceFirst() == 15 && plot().sliceLast() == 104);
    }

    private void expectSearchAction(int resource) {
        String title = activity.getString(resource);
        use(title, v -> v instanceof TextView && title.contentEquals(((TextView) v).getText()),
                v -> assertTrue(v.isEnabled()));
    }

    private void editGroupingForCurrentSlice() {
        button(R.id.spgSearch);
        label(R.string.search_edit);
        button(R.id.searchGroupBursts);
    }

    @Test public void regroupRequiresTheSameSliceSensitivityAndSearchModes() throws Exception {
        prefs.edit().putBoolean("spg_group_bursts", true).putInt("spg_burst_gap_seconds", 120).apply();
        open("First");
        select(false, "10:00:15", "10:01:45", 15, 104);
        button(R.id.spgSearch);
        button(R.id.searchSlice);
        label(R.string.search_start);
        label(R.string.search_edit);
        button(R.id.searchGroupBursts);
        expectSearchAction(R.string.search_regroup);
        for (int[] pair : new int[][]{{R.id.searchHigh, R.id.searchMedium},
                {R.id.searchGrowth, R.id.searchGrowth}, {R.id.searchWhole, R.id.searchSlice}}) {
            button(pair[0]);
            expectSearchAction(R.string.search_start);
            button(pair[1]);
            expectSearchAction(R.string.search_regroup);
        }
        // Regrouping must use the committed hits without reading the archive again.
        SpectrogramArchive.Part part = data.archive().tail();
        assertTrue(part.owned);
        File offline = new File(part.file.getParentFile(), prefix + "regroup");
        assertTrue(part.file.renameTo(offline));
        try {
            label(R.string.search_regroup);
            expectSearchAction(R.string.search_edit);
            assertFalse(prefs.getBoolean("spg_group_bursts", true));
        } finally { assertTrue(offline.renameTo(part.file)); }
        closeSearchHeader();
        for (int[] bounds : new int[][]{{16, 104}, {15, 103}}) {
            select(false, bounds[0] == 16 ? "10:00:16" : "10:00:15",
                    bounds[1] == 104 ? "10:01:45" : "10:01:44", bounds[0], bounds[1]);
            editGroupingForCurrentSlice();
            expectSearchAction(R.string.search_start);
            closeSearchHeader();
            closeSearchHeader();
            assertFalse(prefs.getBoolean("spg_group_bursts", true));
        }
    }

    @Test public void growthOnlySearchLeavesBurstPreferencesAndRerunsItsOriginalSlice() throws Exception {
        prefs.edit().putBoolean("spg_group_bursts", true).putInt("spg_burst_gap_seconds", 120).apply();
        open("First");
        select(false, "10:00:10", "10:00:50", 10, 49);
        button(R.id.spgSearch);
        button(R.id.searchSlice);
        button(R.id.searchGap);
        text(activity.getString(R.string.search_gap_seconds, 30));
        button(R.id.searchBursts);
        use("growth only", v -> v.getId() == R.id.searchGrowth, v -> {
            assertTrue(((CheckBox) v).isChecked());
            assertFalse(v.getRootView().findViewById(R.id.searchGroupOptions).isShown());
        });
        label(R.string.search_start);
        expectSearchAction(R.string.search_edit);
        assertEquals(120, prefs.getInt("spg_burst_gap_seconds", 0));
        closeSearchHeader();
        select(false, "10:00:30", "10:01:10", 30, 69);
        button(R.id.spgSearch);
        label(R.string.search_new);
        String original = activity.getString(R.string.search_slice, 11, 50);
        use("original range on repeat", v -> v instanceof TextView
                && ((TextView) v).getText().toString().contains(original), v -> {});
        label(R.string.search_edit);
        button(R.id.searchBursts);
        button(R.id.searchGroupBursts);
        expectSearchAction(R.string.search_start);
        closeSearchHeader();
        closeSearchHeader();
        waitFor("current selection retained", () -> activity.hasWindowFocus()
                && plot().sliceFirst() == 30 && plot().sliceLast() == 69);
        assertTrue(prefs.getBoolean("spg_group_bursts", false));
        assertEquals(120, prefs.getInt("spg_burst_gap_seconds", 0));
    }

    @Test public void searchCancellationRetryAndEditingKeepCommittedOptionsAndSelection() throws Exception {
        prefs.edit().putBoolean("spg_group_bursts", true).putInt("spg_burst_gap_seconds", 120).apply();
        open("First");
        select(false, "10:00:15", "10:01:45", 15, 104);
        button(R.id.spgSearch);
        use("change sensitivity", v -> v.getId() == R.id.searchSensitivity, v -> {
            android.widget.RadioGroup group = (android.widget.RadioGroup) v;
            click(group.getChildAt(2));
            assertEquals(group.getChildAt(2).getId(), group.getCheckedRadioButtonId());
        });
        button(R.id.searchGap);
        text(activity.getString(R.string.search_gap_seconds, 30));
        use("cancel before worker delivery", v -> v instanceof TextView &&
                activity.getString(R.string.search_start).contentEquals(((TextView) v).getText()), v -> {
            View root = v.getRootView();
            click(v);
            // Do both actions in one main-thread turn so even a short search is still pending.
            ArrayList<View> controls = new ArrayList<>();
            root.findViewsWithText(controls, "×", View.FIND_VIEWS_WITH_TEXT);
            assertEquals(1, controls.size());
            assertTrue(controls.get(0).performClick());
        });
        rotate();
        use("option retained after cancellation", v -> v.getId() == R.id.searchSensitivity, v -> {
            android.widget.RadioGroup group = (android.widget.RadioGroup) v;
            assertEquals(group.getChildAt(2).getId(), group.getCheckedRadioButtonId());
        });
        assertEquals(30, prefs.getInt("spg_burst_gap_seconds", 0));
        label(R.string.search_start);
        label(R.string.search_edit);
        closeSearchHeader();
        label(R.string.search_new);
        label(R.string.search_edit);
        button(R.id.searchGap);
        text(activity.getString(R.string.search_gap_minutes, 1));
        label(R.string.search_regroup);
        assertEquals(60, prefs.getInt("spg_burst_gap_seconds", 0));
        closeSearchHeader();
        waitFor("search closed with original slice", () -> activity.hasWindowFocus()
                && plot().sliceFirst() == 15 && plot().sliceLast() == 104);
    }

    private void curves(java.util.function.Consumer<AtomSpectraSpectrogramPreviewView> action) {
        use("loaded comparison", v -> v instanceof AtomSpectraSpectrogramPreviewView && v.getHeight() > 0
                        && ((AtomSpectraSpectrogramPreviewView) v).canCombine(),
                v -> action.accept((AtomSpectraSpectrogramPreviewView) v));
    }

    private void chooseCurve(SpectrogramComparison.Mode mode) {
        AtomicBoolean compact = new AtomicBoolean();
        use("comparison controls", v -> v instanceof SpectrogramComparison, v -> {
            SpectrogramComparison group = (SpectrogramComparison) v;
            View option = group.button(mode);
            compact.set(!option.isShown());
            click(compact.get() ? group.getChildAt(group.getChildCount() - 1) : option);
        });
        if (compact.get()) label(mode.label);
    }

    private void inspectCurve(SpectrogramComparison.Mode mode, double expected) {
        chooseCurve(mode);
        curves(view -> {
            float center = view.getWidth() * .5f;
            gesture(view, center, center, view.getHeight() * .5f, false);
            List<String> labels = new ArrayList<>();
            view.draw(new Canvas() {
                @Override public void drawText(String value, float x, float y, Paint paint) { labels.add(value); }
            });
            String value = AtomSpectraSpectrogramPreviewView.formatTick(expected);
            String units = activity.getString(R.string.water_cps);
            assertTrue(mode + " " + labels, labels.stream().anyMatch(t -> t.endsWith(" · " + value + " " + units)));
        });
    }

    private List<String> previewLabels() {
        AtomSpectraSpectrogramPreviewView view = activity.findViewById(R.id.viewSpectrogramPreview);
        List<String> labels = new ArrayList<>();
        view.draw(new Canvas() {
            @Override public void drawText(String value, float x, float y, Paint paint) { labels.add(value); }
        });
        return labels;
    }

    private void checkOverlay(double signal, double reference) {
        chooseCurve(SpectrogramComparison.Mode.OVERLAY);
        curves(view -> assertTrue(view.performClick()));
        String wanted = activity.getString(R.string.water_values, AtomSpectraSpectrogramPreviewView.formatTick(signal),
                AtomSpectraSpectrogramPreviewView.formatTick(reference));
        waitFor("exact overlay " + wanted, () -> previewLabels().stream().anyMatch(text -> text.contains(wanted)));
    }

    @Test public void reopenedExactSliceDoesNotQueueBehindAnotherRead() throws Exception {
        open("First");
        option(R.id.action_spectrogram_spectrum_bin);
        fields(1, edits -> edits.get(0).setText("3"));
        label(android.R.string.ok);
        waitFor("grouped page", () -> plot().getSnapshot().stride() == 3 && activity.hasWindowFocus());
        select(true, "10:00:02", "10:00:07", 2, 6);
        select(false, "10:00:20", "10:00:40", 20, 39);
        checkOverlay(30.5, 5);
        java.lang.reflect.Field field = AtomSpectraSpectrogram.class.getDeclaredField("rangePreview");
        field.setAccessible(true);
        SpectrogramSelectionPreview preview = (SpectrogramSelectionPreview) field.get(activity);
        button(R.id.buttonPreviewToggle);
        waitFor("preview hidden", () -> !state.previewVisible);
        CountDownLatch release = new CountDownLatch(1);
        java.util.concurrent.Future<?> gate = preview.worker.submit(() -> release.await(30, TimeUnit.SECONDS));
        try {
            button(R.id.buttonPreviewToggle);
            screen.onActivity(a -> {
                assertTrue(state.previewVisible);
                assertFalse("identical slice waited for the worker", preview.loading());
                assertTrue(a.findViewById(R.id.buttonExportSpectrum).isEnabled());
            });
            checkOverlay(30.5, 5);
            submitInterval(false, "10:00:40", "10:00:50");
            waitFor("changed bounds require fresh data", () -> preview.loading()
                    && !activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        } finally { release.countDown(); }
        gate.get(5, TimeUnit.SECONDS);
        waitFor("new slice", () -> !preview.loading() && plot().sliceFirst() == 40);
        checkOverlay(45.5, 5);
    }

    @Test public void delayedPreviewKeepsLastCurvesAndExportsOnlyLatestInterval() throws Exception {
        open("First");
        option(R.id.action_spectrogram_spectrum_bin);
        fields(1, edits -> edits.get(0).setText("3"));
        label(android.R.string.ok);
        waitFor("grouped page", () -> plot().getSnapshot().stride() == 3 && activity.hasWindowFocus());
        select(true, "10:00:02", "10:00:07", 2, 6);
        select(false, "10:00:20", "10:00:40", 20, 39);
        chooseCurve(SpectrogramComparison.Mode.OVERLAY);
        curves(view -> assertTrue(view.performClick()));
        String previous = activity.getString(R.string.water_values, AtomSpectraSpectrogramPreviewView.formatTick(30.5),
                AtomSpectraSpectrogramPreviewView.formatTick(5));
        waitFor("initial values", () -> previewLabels().stream().anyMatch(text -> text.contains(previous)));

        // Hold the real reader queue, leaving the UI free to replace a pending request.
        java.lang.reflect.Field field = AtomSpectraSpectrogram.class.getDeclaredField("rangePreview");
        field.setAccessible(true);
        SpectrogramSelectionPreview preview = (SpectrogramSelectionPreview) field.get(activity);
        CountDownLatch release = new CountDownLatch(1);
        java.util.concurrent.Future<?> gate = preview.worker.submit(() -> {
            assertTrue(release.await(30, TimeUnit.SECONDS));
            return null;
        });
        try {
            submitInterval(false, "10:00:40", "10:00:50");
            waitFor("pending exact sum", () -> plot().sliceFirst() == 40 && plot().sliceLast() == 49
                    && !activity.findViewById(R.id.buttonExportSpectrum).isEnabled()
                    && previewLabels().contains(activity.getString(R.string.spv_updating)));
            screen.onActivity(a -> assertTrue(previewLabels().stream().anyMatch(text -> text.contains(previous))));
            submitInterval(false, "10:00:50", "10:01:00");
            waitFor("replacement pending", () -> plot().sliceFirst() == 50 && plot().sliceLast() == 59
                    && !activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        } finally { release.countDown(); }
        gate.get(5, TimeUnit.SECONDS);
        waitFor("latest preview", () -> activity.findViewById(R.id.buttonExportSpectrum).isEnabled()
                && !previewLabels().contains(activity.getString(R.string.spv_updating)));
        button(R.id.buttonExportSpectrum);
        fields(1, edits -> edits.get(0).setText(prefix + "Latest"));
        label(R.string.spg_save);
        waitFor("latest saved", () -> activity.hasWindowFocus()
                && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        assertFile(prefix + "Latest", 50, 60);
        assertFile(prefix + "Latest-bg", 2, 7);
    }

    @Test public void draggingFromLeftInDifferenceModeChangesTheSingleSymmetricLimit() throws Exception {
        open("First");
        select(true, "10:00:02", "10:00:07", 2, 6);
        button(R.id.spgScaleInfo);
        label(R.string.display_values);
        label(R.string.display_diff);
        waitFor("difference ready", () -> state.projection.difference() && !plot().holdingDifference());
        fields(1, edits -> edits.get(0).setText("22.75"));
        waitFor("manual difference limit", () -> plot().colorHigh() == 22.75);
        double[] limit = {0};
        use("signed color handle", v -> v.getClass().getSimpleName().equals("RangeBar") && v.isEnabled(), v -> {
            assertTrue(v.getWidth() > 0);
            float y = v.getHeight() / 2f;
            gesture(v, 0, v.getWidth() * .25f, y, false);
            double quarter = plot().colorHigh();
            assertTrue(quarter > 0);
            assertEquals(-quarter, plot().colorLow(), 0);
            gesture(v, 0, v.getWidth() * .75f, y, false);
            limit[0] = plot().colorHigh();
            assertTrue(limit[0] > quarter);
            assertEquals(-limit[0], plot().colorLow(), 0);
            assertEquals(0f, state.colorBarMinFraction, 0f);
            assertFalse(state.autoRange);
        });
        label(R.string.water_done);
        waitFor("difference limits saved", () -> activity.hasWindowFocus()
                && plot().colorHigh() == limit[0] && plot().colorLow() == -limit[0]);
        button(R.id.spgScaleInfo);
        fields(1, edits -> {
            assertNull(edits.get(0).getError());
            assertEquals(limit[0], Double.parseDouble(edits.get(0).getText().toString().replace(',', '.')), .0051);
        });
        label(R.string.water_done);
    }

    @Test public void signedColorScaleKeepsOnlyUpperErrorAndRestoresManualSignalRange() throws Exception {
        open("First");
        select(true, "10:00:02", "10:00:07", 2, 6);
        button(R.id.spgScaleInfo);
        input("10", "90");
        label(R.string.water_done);
        waitFor("manual signal scale", () -> activity.hasWindowFocus() && !state.autoRange);
        button(R.id.spgScaleInfo);
        label(R.string.display_values);
        label(R.string.display_diff);
        waitFor("difference preview", () -> state.projection.difference());
        fields(1, edits -> edits.get(0).setText(""));
        label(R.string.water_done);
        fields(1, edits -> assertEquals(activity.getString(R.string.spg_invalid), edits.get(0).getError()));
        fields(1, edits -> edits.get(0).setText("22.75"));
        waitFor("symmetric limits", () -> plot().colorLow() == -22.75 && plot().colorHigh() == 22.75);
        recreate();
        fields(1, edits -> {
            assertEquals("22.75", edits.get(0).getText().toString());
            assertNull(edits.get(0).getError());
        });
        label(R.string.display_values);
        label(R.string.event_signal);
        fields(2, edits -> {
            assertNull(edits.get(0).getError());
            assertNull(edits.get(1).getError());
            assertEquals("10", edits.get(0).getText().toString());
            assertEquals("90", edits.get(1).getText().toString());
        });
        label(R.string.water_done);
        waitFor("signal mode committed", () -> activity.hasWindowFocus() && !state.wantDifference
                && state.projection == SpectrogramProjection.ORIGINAL && state.bgSelected
                && Math.abs(plot().colorLow() - 10) < .001 && Math.abs(plot().colorHigh() - 90) < .001);
    }

    private int referencePixel() {
        AtomSpectraSpectrogramView view = plot();
        Bitmap bitmap = Bitmap.createBitmap(view.getWidth(), view.getHeight(), Bitmap.Config.ARGB_8888);
        try {
            view.draw(new Canvas(bitmap));
            return bitmap.getPixel(view.getWidth() / 3, (int) view.probeY(40));
        } finally {
            bitmap.recycle();
        }
    }

    @Test public void pendingDifferenceFollowsReplacedBackgroundAndNeverRevivesAfterHide() throws Exception {
        open("First");
        select(false, "10:01:00", "10:01:10", 60, 69);
        select(true, "10:00:02", "10:00:07", 2, 6);
        button(R.id.spgScaleInfo);
        label(R.string.display_values);
        label(R.string.display_diff);
        waitFor("first reference", () -> state.projection.difference() && state.projection.first == 2);
        if (!state.autoRange) label(R.string.water_auto);
        label(R.string.water_done);
        waitFor("difference applied", () -> activity.hasWindowFocus() && state.wantDifference);
        assertEquals(5, state.projection.rates[10], 0);
        java.lang.reflect.Field field = AtomSpectraSpectrogram.class.getDeclaredField("rangePreview");
        field.setAccessible(true);
        SpectrogramSelectionPreview preview = (SpectrogramSelectionPreview) field.get(activity);
        for (boolean hide : new boolean[]{false, true}) {
            int[] previous = new int[1];
            screen.onActivity(a -> previous[0] = referencePixel());
            CountDownLatch release = new CountDownLatch(1);
            java.util.concurrent.Future<?> gate = preview.worker.submit(() -> {
                assertTrue(release.await(30, TimeUnit.SECONDS));
                return null;
            });
            try {
                submitInterval(true, "10:00:15", "10:00:20");
                waitFor("old reference removed while replacement loads", () -> state.wantDifference
                        && !state.projection.difference() && plot().regionEdge(true, true) == 15);
                screen.onActivity(a -> {
                    assertTrue(plot().holdingDifference());
                    assertTrue(state.autoRange);
                    double ceiling = state.colorCeiling;
                    long first = state.colorFirst, last = state.colorLast;
                    a.pageColorsReady();
                    assertEquals(ceiling, state.colorCeiling, 0);
                    assertEquals(first, state.colorFirst);
                    assertEquals(last, state.colorLast);
                    long now = android.os.SystemClock.uptimeMillis();
                    MotionEvent tap = MotionEvent.obtain(now, now, MotionEvent.ACTION_UP,
                            plot().getWidth() / 3f, plot().probeY(40), 0);
                    try {
                        assertTrue(a.onSingleTapConfirmed(tap));
                        assertNotEquals(View.VISIBLE, a.findViewById(R.id.probeBar).getVisibility());
                    } finally { tap.recycle(); }
                    assertEquals("no flash of original values", previous[0], referencePixel());
                    assertTrue(((TextView) a.findViewById(R.id.spgLow)).getText().toString().contains("−"));
                });
                if (hide) {
                    button(R.id.spgMore);
                    label(R.string.smenu_energy);
                    input("101.25", "140.75");
                    label(android.R.string.ok);
                    waitFor("regrouped columns use their own scale", () -> state.energyRequest != null
                            && !state.fitChannels && !plot().holdingDifference()
                            && !((TextView) activity.findViewById(R.id.spgLow)).getText().toString().contains("−"));
                    option(R.id.action_spectrogram_show_background);
                    waitFor("pending subtraction cancelled", () -> !state.backgroundVisible && !state.wantDifference);
                } else {
                    submitInterval(true, "10:00:15", "10:00:25");
                    waitFor("same first row with new end", () -> plot().regionEdge(true, false) == 24);
                    submitInterval(true, "10:00:20", "10:00:25");
                    waitFor("new first row with same end", () -> plot().regionEdge(true, true) == 20);
                }
            } finally { release.countDown(); }
            gate.get(5, TimeUnit.SECONDS);
            preview.worker.submit(() -> {}).get(10, TimeUnit.SECONDS);
            test.waitForIdleSync();
            if (hide) {
                screen.onActivity(a -> {
                    assertFalse(state.wantDifference);
                    assertSame(SpectrogramProjection.ORIGINAL, state.projection);
                    assertTrue(state.bgSelected);
                    assertFalse(state.backgroundVisible);
                });
            } else {
                waitFor("only latest reference is used", () -> state.projection.difference()
                        && state.projection.first == 20 && state.projection.last == 24);
                assertEquals(23, state.projection.rates[10], 0);
                screen.onActivity(a -> assertNotEquals("updated map", previous[0], referencePixel()));
            }
        }
        waitFor("signal still exportable", () -> activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        button(R.id.buttonExportSpectrum);
        fields(1, edits -> edits.get(0).setText(prefix + "OriginalSignal"));
        label(R.string.spg_save);
        waitFor("saved without hidden reference", () -> activity.hasWindowFocus()
                && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        assertFile(prefix + "OriginalSignal", 60, 70);
        assertNull(folder.findFile(prefix + "OriginalSignal-bg.txt"));
    }

    @Test public void mixedCalibrationRejectsDifferenceAndRecoversAfterReselection() throws Exception {
        writeRecording("MixedGrid", 0, ROWS, i -> 0L, i -> i < 40 ? SCALE : new double[]{0, 2});
        open("MixedGrid");
        option(R.id.action_spectrogram_spectrum_bin);
        fields(1, edits -> edits.get(0).setText("3"));
        label(android.R.string.ok);
        waitFor("grouped page", () -> plot().getSnapshot().stride() == 3 && activity.hasWindowFocus());
        select(false, "10:00:35", "10:00:45", 35, 44);
        waitFor("mixed signal unavailable", () -> previewLabels().contains(activity.getString(R.string.spg_preview_unavailable)));
        select(false, "10:00:20", "10:00:30", 20, 29);
        select(true, "10:00:35", "10:00:45", 35, 44);
        chooseCurve(SpectrogramComparison.Mode.DIFFERENCE);
        waitFor("no subtraction across grids", () -> previewLabels().contains(activity.getString(R.string.event_no_data)));
        chooseCurve(SpectrogramComparison.Mode.SLICE);
        waitFor("signal remains available", () -> {
            List<String> labels = previewLabels();
            return !labels.isEmpty() && !labels.contains(activity.getString(R.string.event_no_data))
                    && !labels.contains(activity.getString(R.string.spg_preview_unavailable));
        });
        button(R.id.spgScaleInfo);
        label(R.string.display_values);
        label(R.string.display_diff);
        waitFor("original heat map retained", () -> !state.wantDifference && !state.projection.difference());
        label(R.string.water_done);
        select(true, "10:00:02", "10:00:07", 2, 6);
        curves(view -> assertTrue(view.canCombine()));
        button(R.id.spgScaleInfo);
        label(R.string.display_values);
        label(R.string.display_diff);
        waitFor("compatible subtraction", () -> state.wantDifference && state.projection.difference()
                && state.projection.first == 2 && state.projection.last == 6);
        label(R.string.water_done);
        waitFor("restored signal", () -> plot().sliceFirst() == 20 && plot().sliceLast() == 29);
    }

    private void expandSelectedPair() throws Exception {
        open("First");
        select(false, "10:00:20", "10:00:40", 20, 39);
        select(true, "10:00:02", "10:00:07", 2, 6);
        button(R.id.spvExpand);
        curves(view -> assertTrue(view.zoomWidth() > 0));
        label(R.string.spv_fit);
    }

    @Test public void stationaryFingerReplacementKeepsComparisonChannelsAndNextPinchWorks() throws Exception {
        checkComparisonReplacement(true);
    }

    @Test public void stationaryFingerReplacementKeepsComparisonRateScaleAndNextPinchWorks() throws Exception {
        checkComparisonReplacement(false);
    }

    private void checkComparisonReplacement(boolean horizontal) throws Exception {
        expandSelectedPair();
        curves(view -> {
            replaceStationaryFinger(view, horizontal);
            assertEquals(-1, view.zoomFirst());
            assertEquals(1024, view.zoomWidth());
            assertEquals(1f, view.zoomVertical(), 0f);
            SpectrogramZoomTest.pinch(view, horizontal, true, () -> {}, () -> {});
            if (horizontal) {
                assertTrue(view.zoomFirst() > 0 && view.zoomWidth() < 1024);
                assertEquals(1f, view.zoomVertical(), 0);
            } else {
                assertTrue(view.zoomVertical() > 1);
                assertEquals(1024, view.zoomWidth());
            }
        });
        inspectCurve(SpectrogramComparison.Mode.DIFFERENCE, 25.5);
    }

    @Test public void comparisonPinchUsesFinalHorizontalDistanceWhenFirstFingerLifts() throws Exception {
        checkComparisonRelease(true);
    }

    @Test public void comparisonPinchUsesFinalVerticalDistanceWhenSecondFingerLifts() throws Exception {
        checkComparisonRelease(false);
    }

    private void checkComparisonRelease(boolean horizontal) throws Exception {
        expandSelectedPair();
        int[] range = new int[2];
        float[] gain = new float[1];
        curves(view -> {
            SpectrogramZoomTest.pinch(view, horizontal, true, () -> {}, () -> {});
            range[0] = view.zoomFirst();
            range[1] = view.zoomWidth();
            gain[0] = view.zoomVertical();
            if (horizontal) assertTrue(range[1] < 1024);
            else assertTrue(gain[0] > 1);
        });
        label(R.string.spv_fit);
        curves(view -> {
            assertEquals(1024, view.zoomWidth());
            assertEquals(1f, view.zoomVertical(), 0);
            SpectrogramZoomTest.pinchAtRelease(view, horizontal, horizontal);
            assertEquals(range[0], view.zoomFirst());
            assertEquals(range[1], view.zoomWidth());
            assertEquals(gain[0], view.zoomVertical(), .0001f);
        });
        rotate();
        curves(view -> {
            assertEquals(range[0], view.zoomFirst());
            assertEquals(range[1], view.zoomWidth());
            assertEquals(gain[0], view.zoomVertical(), .0001f);
        });
        inspectCurve(SpectrogramComparison.Mode.DIFFERENCE, 25.5);
    }

    private String edgeReading(AtomSpectraSpectrogramPreviewView view, boolean left) {
        float x = left ? 1 : view.getWidth() - 1;
        gesture(view, x, x, view.getHeight() / 2f, false);
        List<String> readings = new ArrayList<>();
        view.draw(new Canvas() {
            @Override public void drawText(String value, float x, float y, Paint paint) {
                if (value.endsWith(" " + app.getString(R.string.water_cps))) readings.add(value);
            }
        });
        assertEquals(readings.toString(), 1, readings.size());
        return readings.get(0);
    }

    @Test public void comparisonKeepsBothProbedEdgeChannelsAfterZoomPanAndRotation() throws Exception {
        expandSelectedPair();
        chooseCurve(SpectrogramComparison.Mode.SLICE);
        String[] edges = new String[2];
        curves(view -> {
            SpectrogramZoomTest.pinch(view, true, true, () -> {}, () -> {});
            gesture(view, view.getWidth() * .70f, view.getWidth() * .47f, view.getHeight() / 2f, false);
            edges[0] = edgeReading(view, true);
            edges[1] = edgeReading(view, false);
            assertNotEquals(edges[0], edges[1]);
        });
        rotate();
        curves(view -> {
            assertEquals(edges[0], edgeReading(view, true));
            assertEquals(edges[1], edgeReading(view, false));
        });
        button(R.id.buttonPreviewToggle);
        waitFor("same slice after zoom", () -> activity.hasWindowFocus()
                && plot().sliceFirst() == 20 && plot().sliceLast() == 39);
    }

    @Test public void comparisonGesturesKeepBothScalesAcrossRotationAndReadEachCurve() throws Exception {
        expandSelectedPair();
        int[] zoom = new int[2];
        float[] gain = new float[1];
        curves(view -> {
            assertEquals(1024, view.zoomWidth());
            assertEquals(-1, view.zoomFirst());
            SpectrogramZoomTest.pinch(view, true, true, () -> {}, () -> {});
            int first = view.zoomFirst();
            zoom[1] = view.zoomWidth();
            assertTrue(first > 0 && zoom[1] > 0 && zoom[1] < 1024);
            assertEquals(1f, view.zoomVertical(), 0f);
            gesture(view, view.getWidth() * .7f, view.getWidth() * .3f, view.getHeight() * .5f, false);
            zoom[0] = view.zoomFirst();
            assertTrue(zoom[0] > first);
            SpectrogramZoomTest.pinch(view, false, true, () -> {}, () -> {});
            gain[0] = view.zoomVertical();
            assertTrue(gain[0] > 1f);
            assertEquals(zoom[0], view.zoomFirst());
            assertEquals(zoom[1], view.zoomWidth());
        });
        rotate();
        curves(view -> {
            assertEquals(zoom[0], view.zoomFirst());
            assertEquals(zoom[1], view.zoomWidth());
            assertEquals(gain[0], view.zoomVertical(), .001f);
        });
        label(R.string.spv_fit);
        curves(view -> {
            assertEquals(1024, view.zoomWidth());
            assertEquals(-1, view.zoomFirst());
            assertEquals(1f, view.zoomVertical(), 0f);
        });
        inspectCurve(SpectrogramComparison.Mode.SLICE, 30.5);
        inspectCurve(SpectrogramComparison.Mode.BACKGROUND, 5);
        inspectCurve(SpectrogramComparison.Mode.DIFFERENCE, 25.5);
    }

    @Test public void fullScreenBackgroundOnlyExportAfterRotationWritesOneVerifiedRange() throws Exception {
        open("First");
        select(true, "10:00:05", "10:00:15", 5, 14);
        button(R.id.spvExpand);
        rotate();
        use("background interval survived rotation", v -> v.getId() == R.id.spgSelect
                && String.valueOf(v.getContentDescription()).startsWith(activity.getString(R.string.event_bg)),
                v -> assertTrue(((TextView) v).getText().toString().contains("10:00")));
        saveFromExpandedComparison();
        String name = prefix + "OnlyCompared";
        fields(1, edits -> {
            assertFalse(edits.get(0).getText().toString().isEmpty());
            assertFalse(window().stream().anyMatch(v -> v instanceof android.widget.CheckBox
                    && activity.getString(R.string.spg_save_background).contentEquals(((TextView) v).getText())));
            edits.get(0).setText(name);
        });
        label(R.string.spg_save);
        waitOnWorker("background-only export", () -> {
            DocumentFile output = folder.findFile(name + ".txt");
            return output != null && output.length() > 0;
        });
        waitFor("export complete", () -> activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        assertFile(name, 5, 15);
        assertNull(folder.findFile(name + "-bg.txt"));
        assertTrue(state.bgSelected);
        assertFalse(state.fgSelected);
        assertEquals(5, plot().regionEdge(true, true));
        assertEquals(14, plot().regionEdge(true, false));
    }

    @Test public void fullScreenComparisonReopensPeriodEditorAndExportsUpdatedRange() throws Exception {
        open("First");
        select(true, "10:00:05", "10:00:15", 5, 14);
        button(R.id.spvExpand);
        use("background-only time", v -> v.getId() == R.id.spgSelect &&
                ((TextView) v).getText().toString().contains("10:00"), v -> {
            assertTrue(v.getContentDescription().toString().startsWith(activity.getString(R.string.event_bg)));
            click(v);
        });
        input("10:00:10", "10:00:30");
        label(R.string.water_apply);
        waitFor("updated reference", () -> plot().regionEdge(true, true) == 10 && plot().regionEdge(true, false) == 29);
        select(false, "10:00:35", "10:01:40", 35, 99);
        button(R.id.spvExpand);
        use("signal minutes", v -> v.getId() == R.id.spgSelect &&
                ((TextView) v).getText().toString().contains("10:00 – 10:01"), v -> {
            assertTrue(v.getContentDescription().toString().startsWith(activity.getString(R.string.event_sliced)));
        });
        rotate();
        saveFromExpandedComparison();
        fields(1, edits -> edits.get(0).setText(prefix + "Compared"));
        label(R.string.spg_save);
        waitOnWorker("paired export", () -> folder.findFile(prefix + "Compared-bg.txt") != null
                && folder.findFile(prefix + "Compared-bg.txt").length() > 0);
        assertFile(prefix + "Compared", 35, 100);
        assertFile(prefix + "Compared-bg", 10, 30);
    }

    @Test public void failedSecondExportKeepsSignalAndAllowsRetryOfBothFiles() throws Exception {
        open("First");
        select(false, "10:00:15", "10:00:45", 15, 44);
        select(true, "10:00:02", "10:00:07", 2, 6);
        for (String suffix : new String[]{"Refused", "Retried"}) {
            button(R.id.buttonExportSpectrum);
            fields(1, edits -> edits.get(0).setText(prefix + suffix));
            use("include reference", v -> v instanceof CheckBox, v -> {
                if (!((CheckBox) v).isChecked()) click(v);
            });
            label(R.string.spg_save);
            waitFor("export worker finished", () -> activity.hasWindowFocus()
                    && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
            assertFile(prefix + suffix, 15, 45);
            assertNull(folder.findFile(prefix + "Refused-bg.txt"));
            if (suffix.equals("Refused")) {
                assertNotNull("Provider did not refuse the background", folder.findFile(prefix + "Refused-attempt.txt"));
                rotate();
            }
            waitFor("both selections retained", () -> plot().sliceFirst() == 15 && plot().sliceLast() == 44
                    && plot().regionEdge(true, true) == 2 && plot().regionEdge(true, false) == 6);
        }
        assertFile(prefix + "Retried-bg", 2, 7);
        assertFile(prefix + "Refused", 15, 45);
    }

    private void assertDocumentContents(String name, byte[] expected) throws Exception {
        DocumentFile file = folder.findFile(name);
        assertNotNull(name, file);
        try (java.io.DataInputStream in = new java.io.DataInputStream(
                app.getContentResolver().openInputStream(file.getUri()))) {
            byte[] bytes = new byte[expected.length];
            in.readFully(bytes);
            assertArrayEquals(name, expected, bytes);
            assertEquals(-1, in.read());
        }
    }

    private View openPublicationSettings() throws Exception {
        button(R.id.spgMore);
        label(R.string.spectrogram_settings);
        AtomicReference<View> retry = new AtomicReference<>();
        use("settings while provider verifies the old copy", v -> v.getId() == R.id.spgRecordLocation,
                v -> retry.set(v.getRootView().findViewById(R.id.spgRetryPublish)));
        CountDownLatch listed = new CountDownLatch(1);
        SpectrogramStorage.checkPending(app, listed::countDown);
        assertTrue(listed.await(5, TimeUnit.SECONDS));
        test.waitForIdleSync();
        return retry.get();
    }

    @Test public void recreatingSettingsDuringSlowRetryDoesNotStartAnotherBatch() throws Exception {
        SpectrogramStorage.interrupted(app);
        withLocalRecording((local, missing) -> {
            String name = local.getName();
            File later = SpectrogramStorage.newRecording(app, prefix + "Later", start);
            try (SlowPublication copy = new SlowPublication(app, local, null)) {
                assertTrue(copy.saved.edit().remove(name).commit());
                SpectrogramStorage.bind(app, local, copy.document.getUri());
                assertTrue(copy.pending.edit().putLong(name, 1).commit());
                try (ActivityScenario<AtomSpectraSpectrogramSettings> settings =
                             ActivityScenario.launch(AtomSpectraSpectrogramSettings.class)) {
                    button(R.id.spgRetryPublish);
                    copy.awaitRead();
                    // A second file becomes retryable after the worker took its queue snapshot.
                    java.nio.file.Files.write(later.toPath(), copy.original);
                    assertTrue(copy.pending.edit().putLong(later.getName(), 1).commit());
                    settings.recreate();
                    CountDownLatch listed = new CountDownLatch(1);
                    SpectrogramStorage.checkPending(app, listed::countDown);
                    assertTrue(listed.await(5, TimeUnit.SECONDS));
                    test.waitForIdleSync();
                    AtomicBoolean premature = new AtomicBoolean();
                    settings.onActivity(a -> {
                        View retry = a.findViewById(R.id.spgRetryPublish);
                        premature.set(retry.isShown() && retry.isEnabled());
                    });
                    copy.resume();
                    waitOnWorker("first batch finished", () -> !copy.pending.contains(name) && !local.exists());
                    assertFalse("a second batch was offered during retry", premature.get());
                    assertTrue(copy.pending.contains(later.getName()));
                    assertNull(folder.findFile(later.getName()));
                    button(R.id.spgRetryPublish);
                    waitOnWorker("remaining recording published", () -> !copy.pending.contains(later.getName()));
                    assertTrue(SpectrogramStorage.hasReceipt(app, later));
                    assertNotNull(folder.findFile(later.getName()));
                    copy.assertOriginal();
                }
            } finally {
                for (String store : new String[]{"pending-aswf", "published-aswf", "live-aswf-documents", "aswf-native"})
                    assertTrue(app.getSharedPreferences(store, 0).edit().remove(name).remove(later.getName()).commit());
                if (later.exists()) assertTrue(later.delete());
            }
        });
    }

    @Test public void settingsOfferRetryOnlyAfterInFlightVerificationFails() throws Exception {
        SpectrogramStorage.interrupted(app);
        withLocalRecording((local, missing) -> {
            String name = local.getName();
            try (SlowPublication copy = new SlowPublication(app, local, null)) {
                assertTrue(copy.saved.edit().remove(name).commit());
                SpectrogramStorage.bind(app, local, copy.document.getUri());
                SpectrogramStorage.publishLater(app, local, 1);
                copy.awaitRead();
                View retry = openPublicationSettings();
                boolean premature = retry.isShown();
                // A new document has appeared at the bound URI. Initial verification
                // must finish before the user can request a separate destination.
                try (OutputStream out = app.getContentResolver().openOutputStream(copy.document.getUri(), "wt")) {
                    assertNotNull(out);
                    out.write(42);
                }
                copy.resume();
                assertFalse("retry offered during active publication", premature);
                use("retry after failed verification", v -> v == retry, this::click);
                waitFor("retry published a separate document", () -> retry.isEnabled()
                        && retry.getVisibility() == View.GONE && !copy.pending.contains(name));
                waitOnWorker("verified private copy released", () -> !local.exists());
                assertNotNull(folder.findFile("Retry-" + name));
                try (java.io.InputStream in = app.getContentResolver().openInputStream(copy.document.getUri())) {
                    assertNotNull(in);
                    assertEquals(42, in.read());
                    assertEquals(-1, in.read());
                }
            } finally {
                DocumentFile backup = folder.findFile("Retry-" + name);
                if (backup != null) assertTrue(backup.delete());
                for (String store : new String[]{"pending-aswf", "published-aswf", "live-aswf-documents"})
                    assertTrue(app.getSharedPreferences(store, 0).edit().remove(name).commit());
            }
        });
    }

    @Test public void delayedCleanupFailureOffersRetryInAlreadyOpenSettingsAndKeepsBothRecordings() throws Exception {
        SpectrogramStorage.interrupted(app);
        withLocalRecording((local, missing) -> {
            String name = local.getName();
            File newer = new File(app.getCacheDir(), prefix + "newer.aswf");
            try (SlowPublication copy = new SlowPublication(app, local, null)) {
                SpectrogramStorage.release(local);
                copy.awaitRead();
                View retry = openPublicationSettings();
                assertEquals(View.GONE, retry.getVisibility());

                try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(newer.getPath(), 3)) {
                    writer.write(new long[]{11, 13, 17}, 1500000);
                    writer.complete();
                }
                assertTrue(newer.renameTo(local));
                copy.resume();
                waitOnWorker("changed private recording queued", () -> copy.pending.contains(name));
                assertEquals(java.util.Collections.singleton(name), copy.pending.getAll().keySet());
                use("retry appears without leaving settings", v -> v == retry, this::click);
                waitFor("publication complete", () -> retry.isEnabled()
                        && retry.getVisibility() == View.GONE && !copy.pending.contains(name));
                waitOnWorker("only the verified private copy released", () -> !local.exists());
                copy.assertOriginal();
                test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
                waitFor("back to viewer", () -> activity.hasWindowFocus());
                open("Local", 1);
                try (aswf8.AswfReader reader = aswf8.AswfReader.open(data.archive().tail().file.getPath())) {
                    assertArrayEquals(new long[]{11, 13, 17}, reader.readRow(0).counts);
                    assertEquals(1500000, reader.readRow(0).durationUs);
                }
            } finally {
                if (newer.exists()) assertTrue(newer.delete());
                for (String store : new String[]{"pending-aswf", "published-aswf", "live-aswf-documents"})
                    assertTrue(app.getSharedPreferences(store, 0).edit().remove(name).commit());
            }
        });
    }

    @Test public void retryAfterProviderReturnsNoWriterLeavesPlaceholderUntouched() throws Exception {
        retryAfterProviderFailure("NoWriter");
    }

    @Test public void retryAfterProviderCannotReadStreamDoesNotAppendWithoutVerification() throws Exception {
        retryAfterProviderFailure("BlindStream");
    }

    @Test public void retryAfterProviderCannotReadBackWrittenBytesVerifiesWithoutDuplicate() throws Exception {
        retryAfterProviderFailure("NoReadback");
    }

    @Test public void retryRefusesOccupiedDestinationAndSavesToANewFile() throws Exception {
        retryAfterProviderFailure("Occupied");
    }

    private void retryAfterProviderFailure(String mode) throws Exception {
        File source = SpectrogramStorage.newRecording(app, prefix + mode, start);
        String name = source.getName();
        SharedPreferences pending = app.getSharedPreferences("pending-aswf", 0);
        SpectrogramStorage.beginExport();
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(source.getPath(), 3)) {
                writer.write(new long[]{9, 3, 5}, 1500000);
                writer.complete();
            }
            byte[] original = java.nio.file.Files.readAllBytes(source.toPath());
            assertTrue(pending.edit().putLong(name, 1).commit());
            button(R.id.spgMore);
            label(R.string.spectrogram_settings);
            AtomicReference<View> retry = new AtomicReference<>();
            DocumentFile offline = folder.createFile("text/plain", prefix + "Offline.txt");
            assertNotNull(offline);
            try {
                use("publish local file", v -> v.getId() == R.id.spgRetryPublish, v -> {
                    assertEquals(java.util.Collections.singleton(name), pending.getAll().keySet());
                    retry.set(v);
                    click(v);
                    assertFalse(v.isEnabled());
                });
                waitFor("publication returned", () -> retry.get().isEnabled());
            } finally { assertTrue(offline.delete()); }
            boolean written = mode.equals("NoReadback");
            byte[] first = written ? original : mode.equals("Occupied") ? new byte[]{42} : new byte[0];
            assertDocumentContents(name, first);
            assertArrayEquals(original, java.nio.file.Files.readAllBytes(source.toPath()));
            assertFalse(SpectrogramStorage.hasReceipt(app, source));
            assertEquals(1, pending.getLong(name, -1));
            button(R.id.spgRetryPublish);
            waitFor("publication verified", () -> retry.get().isEnabled()
                    && retry.get().getVisibility() == View.GONE && !pending.contains(name));
            assertDocumentContents(name, first);
            String next = SpectrogramName.available(name, java.util.Collections.singleton(name));
            if (written) {
                assertNull(folder.findFile(next));
                assertNull(folder.findFile("Retry-" + name));
            } else assertDocumentContents(next, original);
            assertTrue(SpectrogramStorage.hasReceipt(app, source));
            test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
            waitFor("back to viewer", () -> activity.hasWindowFocus());
        } finally {
            for (String store : new String[]{"pending-aswf", "aswf-native", "published-aswf", "live-aswf-documents"})
                app.getSharedPreferences(store, 0).edit().remove(name).commit();
            SpectrogramStorage.endExport();
            if (source.exists()) assertTrue(source.delete());
        }
    }

    @Test public void absoluteWorkingDirectorySurvivesUpgradeAndRetriesPublicationFromSettings() throws Exception {
        retryInLocalFolder(false);
    }

    @Test public void directDocumentSurvivesLiveReadersResumeAndPickerReopen() throws Exception {
        String title = prefix + "Direct";
        assertTrue(prefs.edit().putString(SpectrogramName.PREFERENCE, title).commit());
        java.util.concurrent.BlockingQueue<String> events = new java.util.concurrent.LinkedBlockingQueue<>();
        AtomicReference<Exception> failure = new AtomicReference<>();
        SpectrogramRecorder recorder = new SpectrogramRecorder(app, new SpectrogramRecorder.Listener() {
            public void opened() { events.add("opened"); }
            public void updated() { events.add("updated"); }
            public void closed() { events.add("closed"); }
            public void failed(Exception error) { failure.set(error); events.add("failed"); }
        }, f -> Long.MAX_VALUE, aswf8.AswfWriter.WriterSession::write, SpectrogramTestDocuments.TREE::equals);
        File key = null;
        try {
            for (int i = 0; i <= 257; i++) {
                Spectrum sample = directSample(i);
                recorder.frame(sample, "direct", 1, false, null, 0, null, SensitivityProfile.NANO8);
                String event = events.poll(10, TimeUnit.SECONDS);
                if (failure.get() != null) throw failure.get();
                assertEquals(i == 0 ? "opened" : "updated", event);
                if (i == 0) key = data.archive().tail().file;
            }
            assertTrue(SpectrogramDirect.document(key));
            Uri target = SpectrogramDirect.target(app, key);
            assertNotNull(target);
            assertFalse(key.exists());
            assertFalse(new File(new File(app.getFilesDir(), "spectrograms"), key.getName()).exists());
            assertFalse(SpectrogramCatalog.localFiles(app).contains(key));
            Uri probe = android.provider.DocumentsContract.buildDocumentUriUsingTree(target, key.getName() + ".probe");
            try (android.os.ParcelFileDescriptor locked = app.getContentResolver().openFileDescriptor(probe, "r")) {
                assertNotNull(locked);
            }
            try (SpectrogramReader reader = new SpectrogramReader(key, SpectrogramReader.version(key))) {
                assertEquals(257, reader.rows);
                assertFalse(reader.complete);
                reader.scanRange(256, 257, row -> assertEquals(3, row.counts[5]));
            }
            SpectrogramMetadataCache.Document doc = SpectrogramMetadataCache.stat(app, target, null);
            assertEquals(title, SpectrogramMetadataCache.read(app, doc, null).header.title);
            Uri parent = android.provider.DocumentsContract.buildTreeDocumentUri(target.getAuthority(), "parent");
            Uri alias = android.provider.DocumentsContract.buildDocumentUriUsingTree(parent,
                    android.provider.DocumentsContract.getDocumentId(target));
            assertNotEquals(target, alias);
            assertEquals(key, SpectrogramDirect.selected(app, alias));
            assertSame(SpectrogramDirect.active(target), SpectrogramDirect.active(alias));
            assertThrows(java.io.IOException.class, () -> SpectrogramDirect.reserveRead(alias));
            SpectrogramMetadataCache.Document other = new SpectrogramMetadataCache.Document(alias, doc.size, doc.modified);
            assertEquals(title, SpectrogramMetadataCache.read(app, other, null).header.title);
            File active = key;
            java.util.concurrent.FutureTask<Long> cancelled = new java.util.concurrent.FutureTask<>(() -> {
                Thread.currentThread().interrupt();
                try (aswf8.AswfReader snapshot = SpectrogramDirect.read(active, true, false)) {
                    return snapshot.readRow(255).counts[5];
                }
            });
            new Thread(cancelled).start();
            assertEquals(3L, (long) cancelled.get(10, TimeUnit.SECONDS));
            // The provider runs in a different process, so this checks the actual kernel lock.
            try (android.os.ParcelFileDescriptor locked = app.getContentResolver().openFileDescriptor(probe, "r")) {
                assertNotNull(locked);
            }
            recorder.boundary(false, true);
            assertEquals("closed", events.poll(10, TimeUnit.SECONDS));
            assertTrue(SpectrogramCatalog.resumable(app, "direct").contains(key));
            try (aswf8.AswfReader previous = SpectrogramDirect.read(key, false, false)) {
                assertEquals(257, previous.rowCount());
                assertThrows(java.io.IOException.class,
                        () -> SpectrogramDirect.acquire(app, active, target, false));
            }
            recorder.requestResume(key);
            for (int i = 257; i <= 258; i++) {
                recorder.frame(directSample(i), "direct", 1, false, null, 0, null, SensitivityProfile.NANO8);
                String event = events.poll(10, TimeUnit.SECONDS);
                if (failure.get() != null) throw failure.get();
                assertEquals(i == 257 ? "opened" : "updated", event);
            }
            recorder.boundary(false, true);
            assertEquals("closed", events.poll(10, TimeUnit.SECONDS));
            assertNull(failure.get());
            assertEquals(target, SpectrogramDirect.target(app, data.archive().tail().file));
            assertFalse(SpectrogramDirect.interrupted(app, key));
            data.clear();
            button(R.id.spgOpen);
            chooseFile("Direct");
            button(R.id.pickerOpen);
            waitFor("reopened same direct recording", () -> data.archive() != null
                    && plot().getSnapshot().totalRows() == 258);
            assertEquals(key, data.archive().tail().file);
            assertFalse(data.archive().tail().owned);
            try (aswf8.AswfReader reader = SpectrogramDirect.read(key, false, false)) {
                assertTrue(reader.isComplete());
                assertEquals(3, reader.readRow(257).counts[5]);
            }
        } finally {
            CountDownLatch stopped = new CountDownLatch(1);
            recorder.shutdown(stopped::countDown);
            assertTrue(stopped.await(10, TimeUnit.SECONDS));
            if (key != null && key.getName().startsWith(title)) {
                String name = key.getName(), series = SpectrogramCatalog.id(app, key);
                if (series != null) app.getSharedPreferences("aswf-series", 0).edit().remove(series).commit();
                app.getSharedPreferences("aswf-direct", 0).edit().remove(name).remove("id/" + name)
                        .remove("writing/" + name).commit();
                app.getSharedPreferences("aswf-native", 0).edit().remove(name).commit();
            }
        }
    }

    private Spectrum directSample(int i) {
        long[] counts = new long[1024];
        counts[5] = 100 + 3L * i;
        return new Spectrum(1024).setSpectrum(counts).setSpectrumTime(i)
                .setSpectrumDate(start + 1000L * i).setDeviceInfo("Direct");
    }

    @Test public void fileUriWorkingDirectoryKeepsTheOccupiedRecordingAndReopensTheRetriedCopy() throws Exception {
        retryInLocalFolder(true);
    }

    private void retryInLocalFolder(boolean fileUri) throws Exception {
        SharedPreferences pending = app.getSharedPreferences("pending-aswf", 0);
        assertTrue("Use an isolated emulator without queued publications", pending.getAll().isEmpty());
        File local = new File(app.getCacheDir(), prefix + " working folder");
        assertTrue(local.mkdir());
        File source = SpectrogramStorage.newRecording(app, prefix + "Local", start);
        String name = source.getName();
        File occupied = new File(local, name);
        File published = new File(local, name.substring(0, name.length() - 5) + " (2).aswf");
        SpectrogramStorage.beginExport();
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(source.getPath(), 3)) {
                writer.write(new long[]{9, 3, 5}, 1500000);
                writer.complete();
            }
            byte[] expected = java.nio.file.Files.readAllBytes(source.toPath());
            java.nio.file.Files.write(occupied.toPath(), new byte[]{42});
            String dir = fileUri ? Uri.fromFile(local).toString() : local.getAbsolutePath();
            assertTrue(prefs.edit().putString(CONF_DIRECTORY_SELECTED, dir).commit());
            assertTrue(pending.edit().putLong(name, 1).commit());
            button(R.id.spgMore);
            label(R.string.spectrogram_settings);
            use("actual local folder", v -> v.getId() == R.id.spgRecordLocation, v ->
                    assertEquals(app.getString(R.string.spg_record_location, local.getAbsolutePath()),
                            ((TextView) v).getText().toString()));
            AtomicReference<View> retry = new AtomicReference<>();
            use("publish to local folder", v -> v.getId() == R.id.spgRetryPublish, v -> {
                assertEquals(java.util.Collections.singleton(name), pending.getAll().keySet());
                retry.set(v);
                click(v);
            });
            waitFor("publication finished", () -> retry.get().isEnabled());
            assertFalse("retry left a local recording pending", pending.contains(name));
            assertTrue(SpectrogramStorage.hasReceipt(app, source));
            assertArrayEquals(new byte[]{42}, java.nio.file.Files.readAllBytes(occupied.toPath()));
            assertArrayEquals(expected, java.nio.file.Files.readAllBytes(published.toPath()));
            test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
            waitFor("back to viewer", () -> activity.hasWindowFocus());
            button(R.id.spgOpen);
            use("published copy only", v -> v.getId() == R.id.pickerSearch,
                    v -> ((EditText) v).setText(published.getName()));
            chooseFile("Local");
            button(R.id.pickerOpen);
            waitFor("direct local view", () -> data.archive() != null && plot().getSnapshot().totalRows() == 1);
            assertEquals(published.getCanonicalFile(), data.archive().tail().file.getCanonicalFile());
            assertFalse(data.archive().tail().owned);
            try (aswf8.AswfReader reader = aswf8.AswfReader.open(published.getPath())) {
                assertArrayEquals(new long[]{9, 3, 5}, reader.readRow(0).counts);
                assertEquals(1500000, reader.readRow(0).durationUs);
            }
        } finally {
            if (screen != null) {
                screen.close();
                screen = null;
            }
            data.clear();
            for (String store : new String[]{"pending-aswf", "aswf-native", "published-aswf", "live-aswf-documents"})
                app.getSharedPreferences(store, 0).edit().remove(name).commit();
            SpectrogramStorage.endExport();
            for (File file : new File[]{source, occupied, published}) if (file.exists()) assertTrue(file.delete());
            assertTrue(local.delete());
        }
    }

    @Test public void retryFromSettingsSeparatesDamagedBackupFromVerifiedRecording() throws Exception {
        File good = SpectrogramStorage.newRecording(app, prefix + "Complete", start);
        File bad = SpectrogramStorage.newRecording(app, prefix + "Damaged", start);
        String unknown = prefix + "Unknown.aswf";
        SharedPreferences pending = app.getSharedPreferences("pending-aswf", 0);
        SpectrogramStorage.beginExport();
        try {
            for (File file : new File[]{good, bad}) {
                try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 3)) {
                    writer.write(new long[]{9, 3, 5}, 1500000);
                    writer.complete();
                }
            }
            try (RandomAccessFile broken = new RandomAccessFile(bad, "rw")) {
                broken.writeByte(0);
            }
            byte[] original = java.nio.file.Files.readAllBytes(bad.toPath());
            // Simulate process death after locally committing two files and queueing their publication.
            assertTrue(pending.edit().putLong(good.getName(), 1).putLong(bad.getName(), 1)
                    .putBoolean(unknown, true).commit());
            button(R.id.spgMore);
            label(R.string.spectrogram_settings);
            AtomicReference<View> retry = new AtomicReference<>();
            use("retry own two files", v -> v.getId() == R.id.spgRetryPublish, v -> {
                assertEquals(new java.util.HashSet<>(Arrays.asList(good.getName(), bad.getName(), unknown)),
                        pending.getAll().keySet());
                retry.set(v);
                click(v);
            });
            waitFor("publication finished", () -> retry.get().isEnabled() && retry.get().getVisibility() == View.GONE);
            waitOnWorker("receipts", () -> !pending.contains(good.getName()) && !pending.contains(bad.getName()));
            assertTrue(SpectrogramStorage.hasReceipt(app, good));
            assertFalse(SpectrogramStorage.hasReceipt(app, bad));
            assertTrue(pending.getBoolean(unknown, false));
            assertNull(folder.findFile(unknown));
            DocumentFile raw = folder.findFile(bad.getName() + ".damaged");
            assertNotNull(raw);
            assertNull(folder.findFile(bad.getName()));
            assertArrayEquals(original, java.nio.file.Files.readAllBytes(bad.toPath()));
            try (java.io.DataInputStream input = new java.io.DataInputStream(
                    app.getContentResolver().openInputStream(raw.getUri()))) {
                byte[] copy = new byte[original.length];
                input.readFully(copy);
                assertEquals(-1, input.read());
                assertArrayEquals(original, copy);
            }
            assertNotNull(folder.findFile(good.getName()));
            test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
            waitFor("back to viewer", () -> activity.hasWindowFocus());
            open("Complete", 1);
            try (aswf8.AswfReader reader = aswf8.AswfReader.open(data.archive().tail().file.getPath())) {
                assertArrayEquals(new long[]{9, 3, 5}, reader.readRow(0).counts);
                assertEquals(1500000, reader.readRow(0).durationUs);
            }
        } finally {
            pending.edit().remove(good.getName()).remove(bad.getName()).remove(unknown).commit();
            for (String name : new String[]{"aswf-native", "published-aswf", "live-aswf-documents"})
                app.getSharedPreferences(name, 0).edit().remove(good.getName()).remove(bad.getName()).commit();
            SpectrogramStorage.endExport();
            for (File f : new File[]{good, bad}) if (f.exists()) assertTrue(f.delete());
        }
    }

    @Test public void heldPlotSelectsRowsAndQuickHandleReleasesReachTheExportedSpectrum() throws Exception {
        open("First");
        rowsCommand(R.string.spg_view_all);
        waitFor("hold target", () -> state.fitTime && plot().getSnapshot().stride() == 1
                && plot().probeY(80) > 0 && !plot().sliceArmed() && activity.hasWindowFocus());
        long down = SystemClock.uptimeMillis();
        screen.onActivity(a -> {
            MotionEvent press = MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN,
                    plot().getWidth() * .45f, plot().probeY(30), 0);
            try { assertTrue(plot().dispatchTouchEvent(press)); } finally { press.recycle(); }
            assertFalse(plot().drawingSlice());
        });
        waitFor("stationary finger starts selection", () -> plot().drawingSlice()
                && plot().sliceFirst() == 30 && plot().sliceLast() == 30);
        // Keep holding through Android's own long press. It must not restart the plot's selection.
        waitFor("selection survives platform long press", () -> SystemClock.uptimeMillis() - down
                > android.view.ViewConfiguration.getLongPressTimeout() + 50L);
        screen.onActivity(a -> {
            assertTrue(plot().drawingSlice());
            assertEquals(30, plot().sliceFirst());
            assertEquals(30, plot().sliceLast());
        });
        screen.onActivity(a -> {
            MotionEvent up = MotionEvent.obtain(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP,
                    plot().getWidth() * .45f, plot().probeY(59), 0);
            try { assertTrue(plot().dispatchTouchEvent(up)); } finally { up.recycle(); }
            assertFalse(plot().drawingSlice());
            assertFalse(a.findViewById(R.id.probeBar).isShown());
        });
        waitFor("completed held selection", () -> state.fgSelected
                && plot().sliceFirst() == 30 && plot().sliceLast() == 59);
        moveGrip(false, true, 30, 20, true, false);
        moveGrip(false, true, 30, 20, false, false);
        moveGrip(false, false, 59, 79, false, false);
        button(R.id.buttonPreviewToggle);
        waitFor("preview of both released endpoints", () -> state.previewVisible
                && plot().sliceFirst() == 20 && plot().sliceLast() == 79
                && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        button(R.id.buttonExportSpectrum);
        fields(1, edits -> edits.get(0).setText(prefix + "Held"));
        label(R.string.spg_save);
        waitFor("held selection export complete", () -> activity.hasWindowFocus()
                && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        assertFile(prefix + "Held", 20, 80);
    }

    private void moveGrip(boolean background, boolean first, int from, int to, boolean cancel) {
        moveGrip(background, first, from, to, cancel, true);
    }

    private void moveGrip(boolean background, boolean first, int from, int to, boolean cancel, boolean withMove) {
        waitFor("visible grip " + from, () -> plot().regionEdge(background, first) == from &&
                plot().probeY(from) > 0 && plot().probeY(to) > 0);
        screen.onActivity(a -> {
            float pitch = plot().probeY(from + 1) - plot().probeY(from);
            assertTrue(pitch > 0);
            float inset = (background ? 28 : 16) * a.getResources().getDisplayMetrics().density;
            float x = first ? plot().plotLeft() + inset :
                    plot().getWidth() - plot().rates().measure(state.chartMask) - inset;
            float start = plot().probeY(from) + (first ? -.5f : .5f) * pitch;
            float end = plot().probeY(to);
            long time = SystemClock.uptimeMillis();
            int finish = cancel ? MotionEvent.ACTION_CANCEL : MotionEvent.ACTION_UP;
            int[] actions = withMove ? new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, finish}
                    : new int[]{MotionEvent.ACTION_DOWN, finish};
            for (int i = 0; i < actions.length; i++) {
                MotionEvent event = MotionEvent.obtain(time, time + i * 32, actions[i], x, i == 0 ? start : end, 0);
                try { assertTrue(plot().dispatchTouchEvent(event)); } finally { event.recycle(); }
            }
            assertEquals("grip moved to the wrong original row", cancel ? from : to,
                    plot().regionEdge(background, first));
        });
    }

    @Test public void fourFileGripsMoveIndependentlyAndCancelledDragDoesNotAffectExport() throws Exception {
        open("First");
        select(false, "10:00:20", "10:00:50", 20, 49);
        select(true, "10:01:00", "10:01:40", 60, 99);
        rowsCommand(R.string.spg_view_all);
        waitFor("all raw rows visible", () -> state.fitTime && plot().getSnapshot().stride() == 1
                && plot().probeY(100) > 0);
        moveGrip(false, true, 20, 30, true);
        moveGrip(false, true, 20, 10, false);
        moveGrip(false, false, 49, 39, false);
        moveGrip(true, true, 60, 70, false);
        moveGrip(true, false, 99, 89, false);
        rotate();
        waitFor("all four handles after rotation", () -> plot().sliceFirst() == 10 && plot().sliceLast() == 39
                && plot().regionEdge(true, true) == 70 && plot().regionEdge(true, false) == 89);
        button(R.id.buttonExportSpectrum);
        fields(1, edits -> edits.get(0).setText(prefix + "Grips"));
        label(R.string.spg_save);
        waitFor("grip export complete", () -> activity.hasWindowFocus()
                && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        assertFile(prefix + "Grips", 10, 40);
        assertFile(prefix + "Grips-bg", 70, 90);
    }

    private void axisStroke(boolean time, int delta, boolean move, boolean cancel) {
        AtomSpectraSpectrogramView v = plot();
        float x = time ? v.plotLeft() / 2f : v.getWidth() * .6f;
        float y = time ? v.getHeight() * .52f : v.getHeight() - 3;
        long down = SystemClock.uptimeMillis() - 500;
        for (int step = 0; step < 3; step++) {
            if (step == 1 && !move) continue;
            int action = step == 0 ? MotionEvent.ACTION_DOWN : step == 1 ? MotionEvent.ACTION_MOVE :
                    cancel ? MotionEvent.ACTION_CANCEL : MotionEvent.ACTION_UP;
            MotionEvent event = MotionEvent.obtain(down, down + step * 250L, action,
                    x - (!time && step != 0 ? delta : 0), y - (time && step != 0 ? delta : 0), 0);
            try { assertTrue(v.dispatchTouchEvent(event)); } finally { event.recycle(); }
        }
    }

    @Test public void energyAxisTapWithJitterKeepsTheExactRequestUntilARealDrag() throws Exception {
        open("First");
        button(R.id.spgMore);
        label(R.string.smenu_energy);
        input("101.25", "140.75");
        label(android.R.string.ok);
        waitFor("zoomed energy", () -> activity.hasWindowFocus() && state.energyRequest != null
                && plot().getVisibleStartChannel() > 0);
        int start = state.horizontalOffsetPx;
        int slop = android.view.ViewConfiguration.get(activity).getScaledTouchSlop();
        screen.onActivity(a -> axisStroke(false, slop - 1, true, true));
        assertEquals(start, state.horizontalOffsetPx);
        assertNotNull(state.energyRequest);
        screen.onActivity(a -> axisStroke(false, slop - 1, true, false));
        fields(2, edits -> {
            assertEquals(101.25, SpectrogramDialogs.decimal(edits.get(0)), 0);
            assertEquals(140.75, SpectrogramDialogs.decimal(edits.get(1)), 0);
        });
        label(android.R.string.cancel);
        waitFor("cancel axis editor", () -> activity.hasWindowFocus());
        assertEquals(start, state.horizontalOffsetPx);
        assertNotNull(state.energyRequest);
        screen.onActivity(a -> axisStroke(false, slop * 3, true, false));
        assertNull(state.energyRequest);
        assertTrue(state.horizontalOffsetPx > start);
    }

    @Test public void timeAxisTapAndCancellationStayStillBelowTouchSlop() throws Exception {
        open("First");
        button(R.id.spgLocation);
        input("10:00:20", "10:00:57");
        label(android.R.string.ok);
        waitFor("time window", () -> activity.hasWindowFocus() && state.intervalLines == 37
                && plot().getSnapshot().globalRow(plot().getVisibleStartRow()) == 20);
        screen.onActivity(a -> {
            int before = state.verticalOffsetPx;
            int slop = android.view.ViewConfiguration.get(a).getScaledTouchSlop();
            for (boolean move : new boolean[]{true, false}) {
                for (boolean cancel : new boolean[]{true, false}) {
                    axisStroke(true, slop - 1, move, cancel);
                    assertEquals("move=" + move + " cancel=" + cancel, before, state.verticalOffsetPx);
                    assertFalse(plot().scrollingTime());
                    assertEquals(20, plot().getSnapshot().globalRow(plot().getVisibleStartRow()));
                    assertEquals(56, plot().getSnapshot().globalRow(plot().getVisibleEndRow()));
                }
            }
            int dy = Math.round(plot().spectrogramPlotHeightPx(plot().getHeight()) * 7f / 37);
            axisStroke(true, dy, true, false);
            assertEquals(27, plot().getSnapshot().globalRow(plot().getVisibleStartRow()));
            axisStroke(true, -dy, true, false);
            assertEquals(20, plot().getSnapshot().globalRow(plot().getVisibleStartRow()));
        });
    }

    @Test public void energyDragUsesTheReleasePositionEvenWhenAndroidCoalescesMoves() throws Exception {
        open("First");
        button(R.id.spgMore);
        label(R.string.smenu_energy);
        input("450", "650");
        label(android.R.string.ok);
        waitFor("zoomed energy", () -> activity.hasWindowFocus() && state.energyRequest != null
                && plot().getVisibleStartChannel() > 0);
        screen.onActivity(a -> {
            int dx = 3 * android.view.ViewConfiguration.get(a).getScaledTouchSlop();
            int start = state.horizontalOffsetPx;
            double first = plot().visibleEnergyMin();
            axisStroke(false, dx, false, false);
            assertEquals(start + dx, state.horizontalOffsetPx);
            assertTrue(plot().visibleEnergyMin() > first);
            assertNull(state.energyRequest);
            axisStroke(false, -dx, true, false);
            assertEquals(start, state.horizontalOffsetPx);
            assertEquals(first, plot().visibleEnergyMin(), 1.e-6);
            float x = plot().getWidth() * .6f;
            gesture(plot(), x, x - dx, plot().getHeight() - 3, false);
            assertEquals(start + dx, state.horizontalOffsetPx);
            axisStroke(false, -dx, false, true);
            assertEquals("cancel must not add movement", start + dx, state.horizontalOffsetPx);
        });
    }

    @Test public void secondTouchOnChartDividerCancelsAnUncommittedResize() throws Exception {
        open("First");
        waitFor("rate lanes", () -> plot().rates().width > 0);
        screen.onActivity(a -> {
            AtomSpectraSpectrogramView v = plot();
            prefs.edit().remove("spg-split").remove("spg-split-wide").apply();
            v.rates().resetWidth();
            int original = v.rates().width;
            float grip = v.getWidth() - original + 3.5f * a.getResources().getDisplayMetrics().density;
            float end = grip - v.getWidth() * .1f;
            for (boolean drag : new boolean[]{false, true}) {
                for (boolean first : new boolean[]{true, false}) {
                    replaceFinger(v, grip, drag ? end : grip, .25f * v.getWidth(), first);
                    assertFalse(v.rates().resizing());
                    assertEquals(original, v.rates().width);
                    assertFalse(prefs.contains("spg-split"));
                    assertFalse(prefs.contains("spg-split-wide"));
                    assertFalse(v.scrollingTime());
                }
            }
            gesture(v, grip, end, .4f * v.getHeight(), false);
            assertTrue(v.rates().width > original);
        });
        int resized = plot().rates().width;
        recreate();
        waitFor("only the single touch persisted", () -> plot().rates().width == resized);
    }

    private void releaseInsidePlot(long down, int dx, int dy) {
        AtomSpectraSpectrogramView v = plot();
        float x = .46f * v.getWidth(), y = .45f * v.getHeight();
        for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            boolean up = action == MotionEvent.ACTION_UP;
            MotionEvent event = MotionEvent.obtain(down, up ? down + 70 : down, action,
                    up ? x - dx : x, up ? y - dy : y, 0);
            try { assertTrue(v.dispatchTouchEvent(event)); } finally { event.recycle(); }
        }
    }

    @Test public void releaseInsideThePlotCanPanWithoutOpeningAProbeOrStartingADoubleTap() throws Exception {
        open("First");
        button(R.id.spgLocation);
        input("10:00:20", "10:00:57");
        label(android.R.string.ok);
        waitFor("manual time scale", () -> state.intervalLines == 37 && activity.hasWindowFocus()
                && plot().getSnapshot().globalRow(plot().getVisibleStartRow()) == 20);
        screen.onActivity(a -> {
            int dy = Math.round(plot().spectrogramPlotHeightPx(plot().getHeight()) * 7f / 37);
            releaseInsidePlot(SystemClock.uptimeMillis(), 0, dy);
            assertEquals(27, plot().getSnapshot().globalRow(plot().getVisibleStartRow()));
        });
        // Wait beyond the detector's delayed single-tap callback.
        SystemClock.sleep(android.view.ViewConfiguration.getDoubleTapTimeout() + 100);
        screen.onActivity(a -> {
            assertFalse(plot().rates().inspecting());
            assertFalse(a.findViewById(R.id.probeBar).isShown());
        });
        button(R.id.spgMore);
        label(R.string.smenu_energy);
        input("450", "650");
        label(android.R.string.ok);
        waitFor("manual energy scale", () -> state.energyRequest != null && activity.hasWindowFocus());
        String scale = state.scale;
        screen.onActivity(a -> {
            int dx = 3 * android.view.ViewConfiguration.get(a).getScaledTouchSlop();
            int start = state.horizontalOffsetPx;
            long down = SystemClock.uptimeMillis();
            releaseInsidePlot(down, dx, 0);
            assertEquals(start + dx, state.horizontalOffsetPx);
            assertNull(state.energyRequest);
            releaseInsidePlot(down + 160, 0, 0);
        });
        waitFor("single tap after drag", () -> plot().rates().inspecting());
        assertEquals(scale, state.scale);
    }

    @Test public void diagonalReleaseBeyondTouchSlopScrollsAlongTheDominantAxis() throws Exception {
        open("First");
        button(R.id.spgMore);
        label(R.string.smenu_energy);
        input("450", "650");
        label(android.R.string.ok);
        waitFor("energy scale", () -> state.energyRequest != null && activity.hasWindowFocus());
        screen.onActivity(a -> {
            int slop = android.view.ViewConfiguration.get(a).getScaledTouchSlop();
            int dx = Math.round(slop * .85f), dy = Math.round(slop * .75f);
            assertTrue(Math.hypot(dx, dy) > slop && dy < dx && dx < slop);
            int start = state.horizontalOffsetPx;
            int vertical = state.verticalOffsetPx;
            releaseInsidePlot(SystemClock.uptimeMillis(), dx, dy);
            assertEquals(start + dx, state.horizontalOffsetPx);
            assertEquals(vertical, state.verticalOffsetPx);
            assertNull(state.energyRequest);
        });
    }

    @Test public void energyAxisTapValidatesEachFieldAndHorizontalPanDropsThePreviousRequest() throws Exception {
        open("First");
        waitFor("valid energy scale", () -> plot().visibleEnergyMax() > 0);
        screen.onActivity(a -> {
            float x = plot().getWidth() * .5f;
            float y = plot().getHeight() - 3;
            gesture(plot(), x, x, y, false);
        });
        input("", "500");
        label(android.R.string.ok);
        fields(2, edits -> {
            assertNotNull(edits.get(0).getError());
            assertNull(edits.get(1).getError());
        });
        input("450", "");
        label(android.R.string.ok);
        fields(2, edits -> {
            assertNull(edits.get(0).getError());
            assertNotNull(edits.get(1).getError());
        });
        input("450", "650");
        label(android.R.string.ok);
        waitFor("manual scale", () -> !state.fitChannels && state.energyRequest != null);
        screen.onActivity(a -> {
            double before = plot().visibleEnergyMin();
            float left = plot().getWidth() * .42f, right = plot().getWidth() * .60f;
            gesture(plot(), right, left, plot().getHeight() - 3, false);
            assertNull(state.energyRequest);
            assertTrue(plot().visibleEnergyMin() > before);
            gesture(plot(), left, right, plot().getHeight() - 3, false);
            assertEquals(before, plot().visibleEnergyMin(), 1.e-6);
            assertEquals(ROWS, plot().getSnapshot().totalRows());
        });
    }

    @Test public void menuIconsAvailabilityAndCompactGapsSurviveRotation() throws Exception {
        button(R.id.spgMore);
        checkMenu(false);
        test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
        waitFor("closed menu", () -> activity.hasWindowFocus());
        open("First");
        button(R.id.spgMore);
        checkMenu(true);
        boolean initial = state.compactGaps;
        label(R.string.smenu_gaps);
        assertEquals(!initial, prefs.getBoolean(CONF_SPG_COMPACT_GAPS, initial));
        rotate();
        checkMenu(true);
        assertEquals(!initial, state.compactGaps);
        label(R.string.smenu_gaps);
        assertEquals(initial, state.compactGaps);
    }

    @Test public void corruptChannelPreferencesRecoverInBothOrientations() throws Exception {
        open("First");
        button(R.id.spgMore);
        label(R.string.spectrogram_channel_bin);
        text(activity.getString(R.string.spectrogram_channel_bin_value, 3));
        waitFor("manual grouping", () -> !state.fitChannels && activity.hasWindowFocus());
        assertTrue(prefs.edit().putInt(CONF_SPG_CBIN_PORTRAIT, Integer.MIN_VALUE)
                .putInt(CONF_SPG_CBIN_LANDSCAPE, Integer.MIN_VALUE + 5)
                .putString(CONF_SPG_PALETTE, "obsolete")
                .putString(CONF_SPG_SCALE, "obsolete").commit());
        recreate();
        for (int pass = 0; pass < 2; pass++) {
            if (pass == 1) rotate();
            waitFor("recording restored", () -> activity.hasWindowFocus() && plot().getSnapshot() != null
                    && plot().getSnapshot().totalRows() == ROWS);
            int orientation = activity.getResources().getConfiguration().orientation;
            assertEquals(1, state.getCbin(orientation));
            assertEquals(AtomSpectraSpectrogramView.PALETTE_IRON, state.palette);
            assertEquals(AtomSpectraSpectrogramView.SCALE_SQRT, state.scale);
            button(R.id.spgMore);
            label(R.string.spectrogram_channel_bin);
            use("nearest valid group checked", v -> v instanceof ListView,
                    v -> assertEquals(1, ((ListView) v).getCheckedItemPosition()));
            text(activity.getString(R.string.spectrogram_channel_bin_value, 2));
            waitFor("new grouping", () -> state.getCbin(orientation) == 2 && activity.hasWindowFocus());
        }
        assertEquals(2, prefs.getInt(CONF_SPG_CBIN_PORTRAIT, -1));
        assertEquals(2, prefs.getInt(CONF_SPG_CBIN_LANDSCAPE, -1));
    }

    @Test public void manualChannelGroupingThenFitKeepsTheOpenedRecording() throws Exception {
        open("First");
        button(R.id.spgMore);
        label(R.string.spectrogram_channel_bin);
        rotate();
        text(activity.getString(R.string.spectrogram_channel_bin_value, 3));
        waitFor("manual three-channel groups", () -> !state.fitChannels &&
                state.getCbin(activity.getResources().getConfiguration().orientation) == 3);
        button(R.id.spgMore);
        label(R.string.spectrogram_channel_bin);
        // The selected item can scroll the first choice out of view in landscape.
        use("channel choices", v -> v instanceof ListView, v -> ((ListView) v).setSelection(0));
        label(R.string.spg_fit_channels);
        waitFor("fit all channels", () -> state.fitChannels && state.horizontalOffsetPx == 0);
        button(R.id.spgMore);
        label(R.string.water_info);
        rotate();
        use("original source name", v -> v instanceof TextView &&
                (prefix + "First.aswf").contentEquals(((TextView) v).getText()), v -> {
            assertTrue(v.getGlobalVisibleRect(new Rect()));
        });
        label(android.R.string.ok);
        waitFor("same archive", () -> activity.hasWindowFocus() && plot().getSnapshot().totalRows() == ROWS);
    }

    @Test public void clearingMetadataWhileAHeaderIsPendingKeepsDatabaseDeletedUntilNextOpen() throws Exception {
        open("First");
        File db = new File(app.getCacheDir(), "spectrogram-metadata.db");
        DocumentFile file = folder.findFile(prefix + "First.aswf");
        assertNotNull(file);
        Uri uri = file.getUri();
        SpectrogramMetadataCache.Document initial = SpectrogramMetadataCache.stat(app, uri, null);
        assertNotNull(initial);
        SpectrogramMetadataCache.Update pending = SpectrogramMetadataCache.read(app, initial, null);
        assertNotNull(pending);
        assertTrue(initial.known());
        SpectrogramMetadataCache.refresh(app, uri);
        assertTrue(db.isFile());
        button(R.id.spgMore);
        label(R.string.spectrogram_settings);
        button(R.id.spgRemoveCache);
        use("cache removal completed", v -> v.getId() == R.id.spgRemoveCache, v -> assertFalse(db.exists()));
        // Deliver a header obtained before Clear, as with a delayed picker batch.
        SpectrogramMetadataCache.store(app, java.util.Collections.singletonList(pending), null);
        assertFalse("a stale batch recreated the deleted cache", db.exists());
        test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
        waitFor("intact current archive", () -> activity.hasWindowFocus()
                && plot().getSnapshot().totalRows() == ROWS);
        open("First");
        SpectrogramMetadataCache.Document current = SpectrogramMetadataCache.stat(app, uri, null);
        assertNotNull(current);
        waitOnWorker("fresh metadata after reopening", () -> SpectrogramMetadataCache.lookup(app,
                java.util.Collections.singletonList(current), false).containsKey(current.key));
        assertEquals(initial.size, file.length());
        assertEquals(initial.modified, file.lastModified());
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(data.archive().tail().file.getPath())) {
            assertEquals(ROWS, reader.rowCount());
            assertEquals(ROWS, reader.readRow(ROWS - 1).counts[10]);
        }
    }

    @Test public void recordingSettingsRoundTripThroughTheMenuAndKeepTheArchive() throws Exception {
        open("First");
        button(R.id.spgMore);
        label(R.string.spectrogram_settings);
        use("recording name", v -> v.getId() == R.id.spgRecordingName,
                v -> ((EditText) v).setText("  Run name  "));
        waitFor("working folder label", () -> window().stream().anyMatch(v -> v.getId() == R.id.spgRecordLocation
                && ((TextView) v).getText().toString().contains("fixtures")));
        button(R.id.decAutosaveNameButton);
        assertEquals(0, SpectrogramIntervalSetting.read(prefs));
        button(R.id.incAutosaveNameButton);
        assertEquals(Constants.SPG_DELTA_DURATION_MIN, SpectrogramIntervalSetting.read(prefs));
        button(R.id.spgDeltaDurationText);
        text(activity.getString(R.string.delta_sec, 10));
        assertEquals(10, SpectrogramIntervalSetting.read(prefs));
        for (int id : new int[]{R.id.spgEarlySync, R.id.spgHideLast, R.id.spgMidnightReset}) button(id);
        button(R.id.spgMemory);
        String[] profiles = activity.getResources().getStringArray(R.array.spg_memory_profiles);
        text(profiles[2]);
        assertEquals(2, SpectrogramMemory.profile());
        assertEquals(0, SpectrogramMemory.cacheBytes());
        assertEquals(0, SpectrogramMemory.levelRows());
        button(R.id.spgRemoveCache);
        use("cache cleanup completed", v -> v.getId() == R.id.spgRemoveCache, v -> assertTrue(v.isEnabled()));
        waitFor("settings focused", () -> window().stream().anyMatch(v -> v.getId() == R.id.spgMemory));
        test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
        waitFor("return to spectrogram", () -> activity.hasWindowFocus());
        assertEquals("Run name", prefs.getString(SpectrogramName.PREFERENCE, ""));
        assertEquals(prefs.getBoolean(SpectrogramUIViewState.HIDE_LAST, true), state.hideLast);
        assertNotNull(folder.findFile(prefix + "First.aswf"));
        button(R.id.spgMore);
        label(R.string.spectrogram_settings);
        for (int id : new int[]{R.id.spgEarlySync, R.id.spgHideLast, R.id.spgMidnightReset}) {
            String key = id == R.id.spgEarlySync ? SpectrogramRecorder.EARLY_SYNC :
                    id == R.id.spgHideLast ? SpectrogramUIViewState.HIDE_LAST : CONF_SPG_MIDNIGHT_RESET;
            use("persisted " + key, v -> v.getId() == id, v -> {
                assertTrue(prefs.contains(key));
                assertEquals(prefs.getBoolean(key, false), ((CheckBox) v).isChecked());
            });
        }
        button(R.id.spgDeltaDurationText);
        label(R.string.delta_off);
        assertEquals(0, SpectrogramIntervalSetting.read(prefs));
        waitFor("settings focused", () -> window().stream().anyMatch(v -> v.getId() == R.id.spgMemory));
        button(R.id.spgSettingsUp);
        waitFor("view retained", () -> activity.hasWindowFocus() && plot().getSnapshot().totalRows() == ROWS);
    }

    @Test public void closingOlderViewerCannotDismissActiveExportOrStealCancel() throws Exception {
        open("First");
        select(false, "10:00:10", "10:00:30", 10, 29);
        AtomSpectraSpectrogram previous = activity;
        SpectrogramArchive archive = data.archive();
        String name = prefix + "SecondViewer";
        Instrumentation.ActivityMonitor monitor =
                test.addMonitor(AtomSpectraSpectrogram.class.getName(), null, false);
        try {
            test.runOnMainSync(() -> previous.startActivity(new Intent(previous, AtomSpectraSpectrogram.class)));
            activity = (AtomSpectraSpectrogram) monitor.waitForActivityWithTimeout(5000);
            assertNotNull(activity);
            assertNotSame(previous, activity);
            waitFor("previous viewer stopped", () -> activity.hasWindowFocus()
                    && androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                    .getLifecycleStageOf(previous) == androidx.test.runner.lifecycle.Stage.STOPPED);
            assertSame(archive, data.archive());
            archive.progress = 50;
            button(R.id.buttonExportSpectrum);
            fields(1, edits -> edits.get(0).setText(name));
            label(R.string.spg_save);
            String title = activity.getString(R.string.spectrogram_spectrum_exporting_dialog_title);
            waitFor("second viewer started export", () -> window().stream().anyMatch(v ->
                    v instanceof TextView && title.contentEquals(((TextView) v).getText())));
            test.runOnMainSync(previous::finish);
            waitFor("old viewer destroyed", previous::isDestroyed);
            test.waitForIdleSync();
            test.runOnMainSync(() -> assertTrue("Active export lost its progress dialog",
                    window().stream().anyMatch(v -> v instanceof TextView
                            && title.contentEquals(((TextView) v).getText()))));
            label(R.string.dialog_cancel_button);
            waitFor("export cancelled", () -> activity.hasWindowFocus()
                    && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
            assertNull(folder.findFile(name + ".txt"));
            assertSame(archive, data.archive());
        } finally {
            test.removeMonitor(monitor);
            synchronized (archive) {
                archive.progress = -1;
                archive.notifyAll();
            }
            if (activity != null && activity != previous) {
                waitFor("export worker finished", () -> activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
                test.runOnMainSync(activity::finish);
                waitFor("second viewer destroyed", activity::isDestroyed);
            }
            activity = previous;
        }
    }


    @Test public void exportDraftSurvivesRotationDuringAnotherViewersSave() throws Exception {
        checkExportDraft(0);
    }

    @Test public void newMenuReplacesPendingDraftWhenAnotherViewersSaveIsCancelled() throws Exception {
        checkExportDraft(R.id.spgMore);
    }

    @Test public void searchReplacesPendingDraftAfterExportCancellation() throws Exception {
        checkExportDraft(R.id.spgSearch);
    }

    @Test public void fullComparisonReplacesPendingDraftAfterExportCancellation() throws Exception {
        checkExportDraft(R.id.spvExpand);
    }

    private void checkExportDraft(int nextControl) throws Exception {
        open("First");
        select(false, "10:00:10", "10:00:30", 10, 29);
        AtomSpectraSpectrogram first = activity;
        SpectrogramArchive archive = data.archive();
        String draft = prefix + "Draft", other = prefix + "Other";
        String title = first.getString(R.string.spectrogram_spectrum_exporting_dialog_title);
        button(R.id.buttonExportSpectrum);
        fields(1, edits -> edits.get(0).setText(draft));
        Instrumentation.ActivityMonitor monitor =
                test.addMonitor(AtomSpectraSpectrogram.class.getName(), null, false);
        try {
            test.runOnMainSync(() -> first.startActivity(new Intent(first, AtomSpectraSpectrogram.class)));
            activity = (AtomSpectraSpectrogram) monitor.waitForActivityWithTimeout(5000);
            assertNotNull(activity);
            assertNotSame(first, activity);
            waitFor("second viewer ready", () -> activity.hasWindowFocus()
                    && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
            button(R.id.buttonExportSpectrum);
            fields(1, edits -> edits.get(0).setText(other));
            archive.progress = 50;
            label(R.string.spg_save);
            use("other export", v -> v instanceof TextView
                    && title.contentEquals(((TextView) v).getText()), v -> {});
            test.runOnMainSync(activity::finish);
            waitFor("second viewer closed", activity::isDestroyed);
            activity = first;
            use("first viewer regained progress", v -> v instanceof TextView
                    && title.contentEquals(((TextView) v).getText()), v -> {});
            test.removeMonitor(monitor);
            monitor = null;
            for (int i = 0; i < 2; i++) {
                rotate();
                use("progress after rotation", v -> v instanceof TextView
                        && title.contentEquals(((TextView) v).getText()), v -> {});
                test.waitForIdleSync();
                assertNull(folder.findFile(draft + ".txt"));
            }
            if (nextControl != 0) {
                use("cancel before opening controls", v -> v.getId() == android.R.id.button1, v -> {
                    click(v);
                    View next = activity.findViewById(nextControl);
                    next.post(next::performClick);
                });
                waitForExportCompletion();
                test.waitForIdleSync();
                waitFor("new controls remain on top", () -> window().stream().anyMatch(v -> {
                    if (nextControl == R.id.spgSearch) return v.getId() == R.id.searchPeakRate;
                    if (nextControl == R.id.spvExpand) return v.getId() == R.id.spvBars;
                    return v instanceof TextView
                            && activity.getString(R.string.smenu_gaps).contentEquals(((TextView) v).getText());
                }));
                assertNull(folder.findFile(other + ".txt"));
                assertNull(folder.findFile(draft + ".txt"));
                return;
            }
            screen.moveToState(androidx.lifecycle.Lifecycle.State.CREATED);
        } finally {
            if (monitor != null) test.removeMonitor(monitor);
            if (activity != null && activity != first && !activity.isDestroyed() && !first.isDestroyed())
                test.runOnMainSync(activity::finish);
            synchronized (archive) {
                archive.progress = -1;
                archive.notifyAll();
            }
        }
        waitForExportCompletion();
        test.waitForIdleSync();
        screen.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED);
        fields(1, edits -> assertEquals(draft, edits.get(0).getText().toString()));
        assertFile(other, 10, 30);
        assertNull(folder.findFile(draft + ".txt"));
        label(R.string.spg_save);
        waitFor("explicit draft export", () -> activity.hasWindowFocus()
                && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        assertFile(draft, 10, 30);
    }

    private void waitForExportCompletion() throws Exception {
        java.lang.reflect.Field exporting =
                AtomSpectraSpectrogram.class.getDeclaredField("isExportingSpectrum");
        exporting.setAccessible(true);
        waitFor("export completion", () -> {
            try { return !exporting.getBoolean(null); }
            catch (IllegalAccessException e) { throw new AssertionError(e); }
        });
    }


    @Test public void exportFinishesAfterTheLastViewerIsDestroyed() throws Exception {
        open("First");
        select(false, "10:00:10", "10:00:30", 10, 29);
        SpectrogramArchive archive = data.archive();
        String name = prefix + "AfterClose";
        String title = activity.getString(R.string.spectrogram_spectrum_exporting_dialog_title);
        AtomicReference<View> progress = new AtomicReference<>();
        archive.progress = 50;
        try {
            button(R.id.buttonExportSpectrum);
            fields(1, edits -> edits.get(0).setText(name));
            label(R.string.spg_save);
            use("pending export", v -> v instanceof TextView
                    && title.contentEquals(((TextView) v).getText()), v -> progress.set(v.getRootView()));
            screen.close();
            screen = null;
            assertTrue(activity.isDestroyed());
            assertFalse(progress.get().isAttachedToWindow());
            assertNull(folder.findFile(name + ".txt"));
        } finally {
            synchronized (archive) {
                archive.progress = -1;
                archive.notifyAll();
            }
        }
        waitForExportCompletion();
        assertFile(name, 10, 30);
        assertFalse(progress.get().isAttachedToWindow());
    }


    @Test public void exportMovesToSecondViewerAndLateCancelCannotAbortNextSave() throws Exception {
        open("First");
        select(false, "10:00:10", "10:00:30", 10, 29);
        AtomSpectraSpectrogram previous = activity;
        SpectrogramArchive archive = data.archive();
        String cancelled = prefix + "Transfer", saved = prefix + "Retry";
        String title = activity.getString(R.string.spectrogram_spectrum_exporting_dialog_title);
        AtomicReference<View> staleCancel = new AtomicReference<>();
        Instrumentation.ActivityMonitor monitor =
                test.addMonitor(AtomSpectraSpectrogram.class.getName(), null, false);
        archive.progress = 50;
        try {
            button(R.id.buttonExportSpectrum);
            fields(1, edits -> edits.get(0).setText(cancelled));
            label(R.string.spg_save);
            AtomicReference<View> firstWindow = new AtomicReference<>();
            use("first viewer started export", v -> v instanceof TextView
                    && title.contentEquals(((TextView) v).getText()), v -> firstWindow.set(v.getRootView()));
            test.runOnMainSync(() -> previous.startActivity(new Intent(previous, AtomSpectraSpectrogram.class)));
            activity = (AtomSpectraSpectrogram) monitor.waitForActivityWithTimeout(5000);
            assertNotNull(activity);
            assertNotSame(previous, activity);
            waitFor("progress belongs to second viewer", () -> window().stream().anyMatch(v ->
                    v instanceof TextView && title.contentEquals(((TextView) v).getText())
                            && v.getRootView() != firstWindow.get() && !firstWindow.get().isAttachedToWindow()));
            use("cancel from new viewer", v -> v.getId() == android.R.id.button1, v -> {
                staleCancel.set(v);
                click(v);
            });
            waitFor("second viewer restored", () -> activity.hasWindowFocus()
                    && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
            assertNull(folder.findFile(cancelled + ".txt"));
            test.runOnMainSync(activity::finish);
            waitFor("second viewer closed", activity::isDestroyed);
            activity = previous;
            waitFor("first viewer restored", () -> activity.hasWindowFocus()
                    && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
            button(R.id.buttonExportSpectrum);
            fields(1, edits -> edits.get(0).setText(saved));
            label(R.string.spg_save);
            waitFor("second export", () -> window().stream().anyMatch(v ->
                    v instanceof TextView && title.contentEquals(((TextView) v).getText())));
            test.runOnMainSync(() -> assertTrue(staleCancel.get().performClick()));
            test.waitForIdleSync();
        } finally {
            test.removeMonitor(monitor);
            synchronized (archive) {
                archive.progress = -1;
                archive.notifyAll();
            }
            if (activity != null && activity != previous) {
                test.runOnMainSync(activity::finish);
                waitFor("second viewer destroyed", activity::isDestroyed);
            }
            activity = previous;
        }
        waitFor("retry saved", () -> activity.hasWindowFocus()
                && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        assertFile(saved, 10, 30);
        assertNull(folder.findFile(cancelled + ".txt"));
    }


    @Test public void delayedExportIgnoresRepeatedSaveAndOpenAcrossStopAndResume() throws Exception {
        open("First");
        select(false, "10:00:10", "10:00:30", 10, 29);
        SpectrogramArchive archive = data.archive();
        String name = prefix + "OnlyOnce";
        SpectrogramCompareDialog.State comparison = new SpectrogramCompareDialog.State(archive, null,
                new SpectrogramEventFrame.Interval(10, 29, 0, 0), null, SpectrogramComparison.Mode.SLICE);
        archive.progress = 50;
        try {
            button(R.id.buttonExportSpectrum);
            fields(1, edits -> edits.get(0).setText(name));
            use("start and replay save", v -> v instanceof TextView
                    && activity.getString(R.string.spg_save).contentEquals(((TextView) v).getText()), v -> {
                click(v);
                assertFalse(activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
                // Deliver obsolete clicks in the same main-thread turn as the first save.
                assertTrue(v.performClick());
                assertTrue(activity.findViewById(R.id.buttonExportSpectrum).performClick());
                assertTrue(activity.findViewById(R.id.spgOpen).performClick());
                activity.saveComparison(comparison, true);
            });
            String title = activity.getString(R.string.spectrogram_spectrum_exporting_dialog_title);
            waitFor("only the progress dialog is active", () -> window().stream().anyMatch(v ->
                    v instanceof TextView && title.contentEquals(((TextView) v).getText())));
            screen.moveToState(androidx.lifecycle.Lifecycle.State.CREATED);
            screen.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED);
            waitFor("export retains the active dialog on resume", () -> window().stream().anyMatch(v ->
                    v instanceof TextView && title.contentEquals(((TextView) v).getText())));
            assertNull(folder.findFile(name + ".txt"));
            assertSame(archive, data.archive());
        } finally {
            synchronized (archive) {
                archive.progress = -1;
                archive.notifyAll();
            }
        }
        waitFor("exactly one save dismissed the progress dialog", () -> activity.hasWindowFocus()
                && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        assertFile(name, 10, 30);
        assertEquals(1, Arrays.stream(folder.listFiles()).filter(f ->
                f.getName() != null && f.getName().startsWith(name)).count());
        assertSame(archive, data.archive());
        assertEquals(10, plot().sliceFirst());
        assertEquals(29, plot().sliceLast());
    }

    @Test public void uncheckingBackgroundInExportDialogKeepsBothSelectionsButWritesOnlySignal() throws Exception {
        open("First");
        select(true, "10:00:04", "10:00:15", 4, 14);
        select(false, "10:00:21", "10:00:40", 21, 39);
        String name = prefix + "NoReference";
        button(R.id.buttonExportSpectrum);
        fields(1, edits -> edits.get(0).setText(name));
        use("exclude reference", v -> v instanceof CheckBox
                && activity.getString(R.string.spg_save_background).contentEquals(((TextView) v).getText()), v -> {
            assertTrue(((CheckBox) v).isChecked());
            click(v);
            assertFalse(((CheckBox) v).isChecked());
        });
        label(R.string.spg_save);
        waitFor("export complete", () -> activity.hasWindowFocus()
                && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        assertFile(name, 21, 40);
        assertNull(folder.findFile(name + "-bg.txt"));
        assertEquals(4, plot().regionEdge(true, true));
        assertEquals(14, plot().regionEdge(true, false));
        assertEquals(21, plot().sliceFirst());
        assertEquals(39, plot().sliceLast());
    }

    @Test public void exportFinishesWhileViewerIsStoppedAndResumesWithoutStaleProgress() throws Exception {
        open("First");
        select(false, "10:00:02", "10:01:02", 2, 61);
        SpectrogramArchive archive = data.archive();
        String name = prefix + "StoppedSave";
        archive.progress = 50;
        try {
            button(R.id.buttonExportSpectrum);
            fields(1, edits -> edits.get(0).setText(name));
            label(R.string.spg_save);
            String title = activity.getString(R.string.spectrogram_spectrum_exporting_dialog_title);
            waitFor("verification blocked", () -> window().stream().anyMatch(v ->
                    v instanceof TextView && title.contentEquals(((TextView) v).getText())));
            screen.moveToState(androidx.lifecycle.Lifecycle.State.CREATED);
            assertNull(folder.findFile(name + ".txt"));
        } finally {
            synchronized (archive) {
                archive.progress = -1;
                archive.notifyAll();
            }
        }
        try {
            waitOnWorker("stopped activity still saves its captured interval", () -> {
                DocumentFile file = folder.findFile(name + ".txt");
                return file != null && file.length() > 0;
            });
        } finally {
            screen.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED);
        }
        waitFor("no stale progress after returning", () -> activity.hasWindowFocus()
                && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        assertFile(name, 2, 62);
        assertEquals(2, plot().sliceFirst());
        assertEquals(61, plot().sliceLast());
    }

    @Test public void exportWaitsForVerificationAndCancelRestoresButtonAfterRotation() throws Exception {
        open("First");
        select(false, "10:00", "10:01", 0, 59);
        SpectrogramArchive archive = data.archive();
        // Hold the validation barrier deterministically. Even the shortest file must wait.
        archive.progress = 50;
        try {
            button(R.id.buttonExportSpectrum);
            fields(1, edits -> edits.get(0).setText(prefix + "Cancelled"));
            use("start export pending verification", v -> v instanceof TextView
                    && activity.getString(R.string.spg_save).contentEquals(((TextView) v).getText()), v -> {
                click(v);
                // No broadcast or focus change can run in the middle of this main-thread turn.
                assertFalse("Export action must be disabled synchronously",
                        activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
            });
            String title = activity.getString(R.string.spectrogram_spectrum_exporting_dialog_title);
            waitFor(title, () -> window().stream().anyMatch(v -> v instanceof TextView
                    && title.contentEquals(((TextView) v).getText())));
            rotate();
            waitFor("export blocked", () -> !activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
            assertNull(folder.findFile(prefix + "Cancelled.txt"));
            label(R.string.dialog_cancel_button);
            waitFor("export cancelled", () -> activity.hasWindowFocus()
                    && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        } finally {
            synchronized (archive) {
                archive.progress = -1;
                archive.notifyAll();
            }
        }
        button(R.id.buttonExportSpectrum);
        fields(1, edits -> edits.get(0).setText(prefix + "Retry"));
        label(R.string.spg_save);
        waitFor("retry complete", () -> activity.hasWindowFocus()
                && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        assertFile(prefix + "Retry", 0, 60);
        assertNull(folder.findFile(prefix + "Cancelled.txt"));
    }

    @Test public void changedRowCountDuringRevalidationRefusesExportUntilTheOriginalIsReopened() throws Exception {
        open("First");
        select(false, "10:00:20", "10:00:40", 20, 39);
        SpectrogramArchive original = data.archive();
        SpectrogramArchive.Part part = original.tail();
        assertTrue(part.owned && part.deferred);
        assertEquals(ROWS, part.count);
        // Replace only the private working copy with a valid shorter recording.
        // The entire selection still fits, so a bounds check alone would miss this.
        File shorter = new File(app.getCacheDir(), prefix + "Shorter.aswf");
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(shorter.getPath(), 1024)) {
                for (int i = 0; i < ROWS - 1; i++) {
                    long[] counts = new long[1024];
                    counts[1] = 9000;
                    writer.write(aswf8.Spectrum.of((start + 1000L * (i + 1)) * 10000L,
                            1000000, 1, i, 255, counts, SCALE, null));
                }
                writer.complete();
            }
            assertTrue(shorter.renameTo(part.file));
        } finally { if (shorter.exists()) assertTrue(shorter.delete()); }
        SpectrogramOverview.prepare(app, original);
        waitFor("changed length detected", () -> original.progress < 0);
        assertNotNull(original.failure);
        assertEquals("Recording changed", original.failure.getMessage());
        button(R.id.buttonExportSpectrum);
        screen.onActivity(a -> {
            assertTrue(a.hasWindowFocus());
            assertEquals(20, plot().sliceFirst());
            assertEquals(39, plot().sliceLast());
        });
        open("First");
        assertTrue(original.lifetime.isCancelled());
        assertNull(data.archive().failure);
        select(false, "10:00:20", "10:00:40", 20, 39);
        button(R.id.buttonExportSpectrum);
        fields(1, edits -> edits.get(0).setText(prefix + "Original"));
        label(R.string.spg_save);
        waitFor("export from fresh copy", () -> activity.hasWindowFocus()
                && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        assertFile(prefix + "Original", 20, 40);
    }
    @Test public void v7OpaqueExtensionsDoNotBecomeV8MeasurementsDuringSelectionAndExport() throws Exception {
        File local = new File(app.getCacheDir(), prefix + "Opaque.aswf");
        DocumentFile target = folder.createFile("application/octet-stream", local.getName());
        assertNotNull(target);
        java.util.Map<Integer, byte[]> fields = new java.util.LinkedHashMap<>();
        fields.put(2, java.nio.ByteBuffer.allocate(4).order(java.nio.ByteOrder.LITTLE_ENDIAN).putFloat(1.25f).array());
        for (int id = 11; id <= 20; id++) fields.put(id, new byte[]{(byte) id, 42});
        org.json.JSONObject metadata = new org.json.JSONObject().put("kind", "export").put("source", "native")
                .put("calibration", new org.json.JSONArray().put(SCALE[0]).put(SCALE[1]));
        try {
            try (aswf.AswfWriter.WriterSession writer = aswf.AswfWriter.createLive(
                    local.getPath(), metadata, 1024, null)) {
                for (int i = 0; i < 12; i++)
                    writer.write(aswf.Spectrum.of((start + 1000L * (i + 1)) * 10000L,
                            1000000, 1, i, 0, recordingCounts(i, 0), SCALE, fields));
                writer.complete();
            }
            try (OutputStream out = app.getContentResolver().openOutputStream(target.getUri())) {
                java.nio.file.Files.copy(local.toPath(), out);
            }
        } finally { assertTrue(local.delete()); }
        open("Opaque", 12);
        assertEquals(7, data.archive().tail().version);
        select(false, "10:00:02", "10:00:07", 2, 6);
        rotate();
        waitFor("v7 selection restored", () -> plot().getSnapshot() != null && plot().sliceFirst() == 2
                && plot().sliceLast() == 6 && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        screen.onActivity(a -> {
            RowTelemetry row = plot().getSnapshot().getSegments().get(0).getTelemetry(0);
            assertEquals(1.25, row.dose, 0);
            for (double value : new double[]{row.doseError, row.compensated, row.compensatedError,
                    row.fixMillis, row.accuracy, row.altitude, row.speed, row.pressure, row.speedAccuracy, row.provider})
                assertTrue("v7 extension interpreted as v8 telemetry", Double.isNaN(value));
        });
        String name = prefix + "LegacyRange";
        button(R.id.buttonExportSpectrum);
        fields(1, edits -> edits.get(0).setText(name));
        label(R.string.spg_save);
        waitFor("v7 export finished", () -> activity.hasWindowFocus()
                && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        assertFile(name, 2, 7);
        try (aswf.AswfReader reader = aswf.AswfReader.open(data.archive().tail().file.getPath())) {
            aswf.Spectrum original = reader.readRow(2);
            for (int id = 11; id <= 20; id++) assertArrayEquals(fields.get(id), original.fields.get(id));
        }
    }

    @Test public void tornV8DoseErrorWithoutDoseCannotReplaceTheVisibleSpectrum() throws Exception {
        File local = new File(app.getCacheDir(), prefix + "DoseTail.aswf");
        byte[] source;
        try {
            java.util.Map<Integer, byte[]> fields = new java.util.LinkedHashMap<>();
            fields.put(2, java.nio.ByteBuffer.allocate(4).order(java.nio.ByteOrder.LITTLE_ENDIAN).putFloat(1).array());
            fields.put(11, new byte[4]);
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createAppendOnly(local.getPath(), 1024)) {
                long[] counts = new long[1024];
                counts[10] = 123;
                for (int i = 0; i < 2; i++)
                    writer.write(aswf8.Spectrum.of((start + (i + 1) * 1000L) * 10000L,
                            1000000, 1, i, 0, counts, null, fields));
            }
            // Interrupt after the second tag, before its length and value.
            source = Arrays.copyOf(java.nio.file.Files.readAllBytes(local.toPath()), (int) local.length() - 10);
        } finally { assertTrue(local.delete()); }
        int tag = source.length - 2;
        assertEquals(11, source[tag]);
        assertEquals(2, source[tag - 8]);
        byte[] damaged = source.clone();
        Arrays.fill(damaged, tag - 4, tag, (byte) 0);
        DocumentFile bad = folder.createFile("application/octet-stream", prefix + "NoDose.aswf");
        DocumentFile good = folder.createFile("application/octet-stream", prefix + "WithDose.aswf");
        assertNotNull(bad);
        assertNotNull(good);
        try (OutputStream out = app.getContentResolver().openOutputStream(bad.getUri())) { out.write(damaged); }
        try (OutputStream out = app.getContentResolver().openOutputStream(good.getUri())) { out.write(source); }
        open("First");
        select(false, "10:00", "10:00:02", 0, 1);
        SpectrogramArchive previous = data.archive();
        button(R.id.spgOpen);
        chooseFile("NoDose");
        expectToast(app.getString(R.string.spectrogram_load_error, "Invalid or ambiguous ASWF tail"),
                () -> button(R.id.pickerOpen));
        waitFor("failed import retained the selection", () -> activity.hasWindowFocus()
                && plot().getSnapshot().source == previous && plot().sliceFirst() == 0 && plot().sliceLast() == 1
                && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        assertSame(previous, data.archive());
        try (java.io.DataInputStream in = new java.io.DataInputStream(
                app.getContentResolver().openInputStream(bad.getUri()))) {
            byte[] after = new byte[damaged.length];
            in.readFully(after);
            assertEquals(-1, in.read());
            assertArrayEquals(damaged, after);
        }
        open("WithDose", 1);
        assertTrue(data.archive().incomplete);
        try (aswf8.AswfReader reader = aswf8.AswfReader.openLive(data.archive().tail().file.getPath())) {
            assertEquals(123, reader.readRow(0).counts[10]);
            assertFalse(reader.ambiguousTail());
        }
    }

    @Test public void damagedInteriorRefusesExportWhileFirstPageRemainsReadable() throws Exception {
        checkDamagedInterior(false);
    }

    @Test public void failedVerificationDropsGroupedPreviewAndReopenRestoresExactValues() throws Exception {
        checkDamagedInterior(true);
    }

    private void selectGroupedInterior() throws Exception {
        option(R.id.action_spectrogram_spectrum_bin);
        fields(1, edits -> edits.get(0).setText("3"));
        label(android.R.string.ok);
        waitFor("grouped page", () -> plot().getSnapshot().stride() == 3 && activity.hasWindowFocus());
        select(true, "10:00:02", "10:00:07", 2, 6);
        select(false, "10:00:20", "10:00:40", 20, 39);
        checkOverlay(30.5, 5);
    }

    private void checkDamagedInterior(boolean grouped) throws Exception {
        // The reader checks the final 256-row block eagerly. Corrupt an earlier block.
        writeRecording("Interior", 0, 768);
        open("Interior", 768);
        if (grouped) selectGroupedInterior();
        else select(false, "10:00", "10:00:02", 0, 1);
        SpectrogramArchive archive = data.archive();
        SpectrogramArchive.Part part = archive.tail();
        assertTrue(part.owned && part.deferred);
        assertNotNull(part.verified);
        // Only damage the app-owned SAF copy. Header and boundary rows still pass.
        try (RandomAccessFile image = new RandomAccessFile(part.file, "rw")) {
            long offset = image.length() / 2;
            image.seek(offset);
            int b = image.readUnsignedByte();
            image.seek(offset);
            image.writeByte(b ^ 1);
        }
        try (SpectrogramReader reader = new SpectrogramReader(part.file, 8)) {
            reader.edges(new CancellationToken());
        }
        SpectrogramOverview.prepare(app, archive);
        waitFor("failed validation", () -> archive.progress < 0);
        assertNotNull(archive.failure);
        try {
            archive.awaitVerified(new CancellationToken());
            fail("Corrupt archive accepted");
        } catch (java.io.IOException expected) {
            assertSame(archive.failure, expected);
        }
        if (grouped) {
            waitFor("invalid visible preview clears on verification failure", () -> state.previewVisible
                    && previewLabels().contains(activity.getString(R.string.spg_preview_unavailable)));
            button(R.id.buttonPreviewToggle);
            waitFor("failed archive hidden", () -> !state.previewVisible);
            button(R.id.buttonPreviewToggle);
            waitFor("failed archive must not reuse exact spectra", () -> state.previewVisible
                    && previewLabels().contains(activity.getString(R.string.spg_preview_unavailable)));
        }
        button(R.id.buttonExportSpectrum);
        screen.onActivity(a -> {
            assertTrue(a.hasWindowFocus());
            assertEquals(grouped ? 20 : 0, plot().sliceFirst());
            assertEquals(grouped ? 39 : 1, plot().sliceLast());
            assertTrue(plot().getSnapshot().rowCount() > 0);
        });
        open("Interior", 768);
        assertNull(data.archive().failure);
        assertTrue(archive.lifetime.isCancelled());
        if (grouped) selectGroupedInterior();
    }

    @Test public void delayedAutoRangeWaitsForReleaseAndRefitsOnlyTheCurrentPage() throws Exception {
        untimed(folder, "Contrast", 100, 301, true);
        open("Contrast", 301);
        waitFor("whole file visible", () -> plot().getSnapshot().rowCount() == 301);
        resizeToNativeLines(100);
        rowsCommand(R.string.spg_custom);
        fields(1, edits -> edits.get(0).setText("2"));
        label(android.R.string.ok);
        waitFor("manual time scale", () -> !state.fitTime && plot().getSnapshot().stride() == 2);
        screen.onActivity(a -> assertTrue(a.findViewById(R.id.spgPrevious).performLongClick()));
        button(R.id.spgScaleInfo);
        if (!state.autoRange) label(R.string.water_auto);
        label(R.string.water_done);
        waitFor("first 200 rows fitted", () -> activity.hasWindowFocus() && state.autoRange
                && plot().visibleMaximum() == 298.5 && plot().colorHigh() == 298.5);

        CountDownLatch afterDelay = new CountDownLatch(1);
        long[] down = new long[1];
        screen.onActivity(a -> {
            dragTimeline(.1f, .95f);
            assertEquals(300, plot().getSnapshot().globalRow(plot().getVisibleEndRow()));
            assertEquals(400, plot().visibleMaximum(), 0);
            down[0] = SystemClock.uptimeMillis();
            MotionEvent press = MotionEvent.obtain(down[0], down[0], MotionEvent.ACTION_DOWN,
                    plot().getWidth() * .4f, plot().getHeight() * .35f, 0);
            try { assertTrue(plot().dispatchTouchEvent(press)); }
            finally { press.recycle(); }
            // Observe after the file viewport's 120 ms delay without blocking the UI loop.
            plot().postDelayed(afterDelay::countDown, 200);
        });
        assertTrue(afterDelay.await(5, TimeUnit.SECONDS));
        screen.onActivity(a -> {
            assertEquals(298.5, plot().colorHigh(), 0);
            MotionEvent cancel = MotionEvent.obtain(down[0], SystemClock.uptimeMillis(), MotionEvent.ACTION_CANCEL,
                    plot().getWidth() * .4f, plot().getHeight() * .35f, 0);
            try { plot().dispatchTouchEvent(cancel); }
            finally { cancel.recycle(); }
        });
        waitFor("deferred fit after cancel", () -> plot().colorHigh() == 400 && state.colorLast == 300);
        screen.onActivity(a -> dragTimeline(.95f, .1f));
        waitFor("recalculated after return", () -> plot().colorHigh() == 298.5
                && state.colorFirst == 0 && state.colorLast == 199);
    }

    private void checkColorErrors(boolean lower, boolean upper) {
        label(R.string.water_done);
        fields(2, edits -> {
            String error = activity.getString(R.string.spg_invalid);
            assertEquals("lower limit", lower ? error : null, edits.get(0).getError());
            assertEquals("upper limit", upper ? error : null, edits.get(1).getError());
        });
    }

    @Test public void colorLimitsMarkOnlyInvalidFieldsAndRejectValuesThatCollapseAtFloatPrecision() throws Exception {
        open("First");
        button(R.id.spgScaleInfo);
        input("", "75");
        checkColorErrors(true, false);
        input("10", "");
        checkColorErrors(false, true);
        String overflow = "9999999999999999999999999999999999999999";
        input(overflow, overflow);
        checkColorErrors(true, true);
        input(overflow, "75");
        checkColorErrors(true, false);
        input("10", overflow);
        checkColorErrors(false, true);
        input("100000000", "100000001");
        checkColorErrors(false, true);
        input("10,25", "75,50");
        fields(2, edits -> {
            assertNull(edits.get(0).getError());
            assertNull(edits.get(1).getError());
            assertEquals("10.25", edits.get(0).getText().toString());
            assertEquals("75.50", edits.get(1).getText().toString());
            edits.get(0).getText().append("1");
            assertEquals("10.25", edits.get(0).getText().toString());
        });
        label(R.string.water_done);
        waitFor("corrected color range", () -> activity.hasWindowFocus()
                && Math.abs(plot().colorLow() - 10.25) < .001 && Math.abs(plot().colorHigh() - 75.5) < .001);
    }

    @Test public void flatZeroRecordingAcceptsOriginalScaleAndRejectsAnInvertedDraft() throws Exception {
        untimed("Zero", 0);
        open("Zero", 1);
        waitFor("all-zero scale", () -> plot().colorLow() == 0 && plot().colorHigh() == 0);
        button(R.id.spgScaleInfo);
        use("zero-width color interval", v -> v.getClass().getSimpleName().equals("RangeBar") && v.isEnabled(), v -> {
            boolean automatic = state.autoRange;
            assertTrue(v.getWidth() > 0);
            gesture(v, 0, v.getWidth() * .75f, v.getHeight() / 2f, false);
            assertEquals(automatic, state.autoRange);
            assertEquals(0, plot().colorLow(), 0);
            assertEquals(0, plot().colorHigh(), 0);
        });
        fields(2, edits -> {
            for (EditText limit : edits) {
                assertNull(limit.getError());
                assertEquals(0, Double.parseDouble(limit.getText().toString().replace(',', '.')), 0);
            }
        });
        input("1", "0");
        checkColorErrors(false, true);
        input("0", "0");
        label(R.string.water_done);
        waitFor("unchanged empty range accepted", () -> activity.hasWindowFocus()
                && plot().colorLow() == 0 && plot().colorHigh() == 0);
        button(R.id.spgScaleInfo);
        input("0", "1");
        label(R.string.water_done);
        waitFor("manual scale for empty range", () -> activity.hasWindowFocus()
                && plot().colorLow() == 0 && plot().colorHigh() == 1);
        button(R.id.spgScaleInfo);
        input("0", "0");
        checkColorErrors(false, true);
        label(android.R.string.cancel);
        waitFor("nonzero manual range restored", () -> activity.hasWindowFocus() && plot().colorHigh() == 1);
    }

    @Test public void fitOnceRejectsBlankLimitsAndPreservesManualRangeOnRotation() throws Exception {
        open("First");
        button(R.id.spgScaleInfo);
        input("", "");
        label(R.string.water_done);
        fields(2, edits -> assertNotNull(edits.get(1).getError()));
        input("0", "1");
        label(R.string.water_once);
        waitFor("fit once changed limits", () -> !state.autoRange && plot().colorHigh() > 1);
        double high = plot().colorHigh(), low = plot().colorLow();
        label(R.string.water_done);
        waitFor("manual fit accepted", () -> activity.hasWindowFocus() && !state.autoRange);
        assertFalse(prefs.getBoolean(SpectrogramUIViewState.AUTO_RANGE, true));
        rotate();
        waitFor("fit retained", () -> plot().getSnapshot() != null && !state.autoRange
                && plot().colorHigh() == high && plot().colorLow() == low);
    }

    @Test public void manualColorLimitsValidateCommitAndCancelWithoutLosingPrecision() throws Exception {
        open("First");
        button(R.id.spgScaleInfo);
        input("12.34", "5");
        label(R.string.water_done);
        fields(2, edits -> assertNotNull(edits.get(1).getError()));
        input("12.34", "95.67");
        recreate();
        fields(2, edits -> {
            assertEquals("12.34", edits.get(0).getText().toString());
            assertEquals("95.67", edits.get(1).getText().toString());
        });
        label(R.string.water_done);
        waitFor("manual scale", () -> !state.autoRange && Math.abs(plot().colorHigh() - 95.67) < .001);
        assertFalse(prefs.getBoolean(SpectrogramUIViewState.AUTO_RANGE, true));
        button(R.id.spgScaleInfo);
        label(R.string.water_auto);
        label(R.string.water_visible_channels);
        label(android.R.string.cancel);
        screen.onActivity(a -> {
            assertFalse(state.autoRange);
            assertEquals(12.34, plot().colorLow(), .001);
            assertEquals(95.67, plot().colorHigh(), .001);
        });
    }

    @Test public void invalidColorLimitsDoNotApplyAndCancelRestoresVisibleChoices() throws Exception {
        open("First");
        button(R.id.spgScaleInfo);
        input("10", "100");
        label(R.string.water_done);
        waitFor("committed limits", () -> activity.hasWindowFocus() && !state.autoRange
                && Math.abs(plot().colorLow() - 10) < .001 && Math.abs(plot().colorHigh() - 100) < .001);
        String palette = state.palette;
        String scale = state.scale;
        String savedPalette = prefs.getString(CONF_SPG_PALETTE, null);
        String savedScale = prefs.getString(CONF_SPG_SCALE, null);
        int[] ramp = plot().paletteColors().clone();
        button(R.id.spgScaleInfo);
        fields(2, edits -> edits.get(1).setText("10"));
        screen.onActivity(a -> {
            assertFalse(state.autoRange);
            assertEquals(10, plot().colorLow(), .001);
            assertEquals(100, plot().colorHigh(), .001);
        });
        input("120", "110");
        screen.onActivity(a -> {
            assertFalse(state.autoRange);
            assertEquals(10, plot().colorLow(), .001);
            assertEquals(100, plot().colorHigh(), .001);
        });
        label(R.string.water_done);
        fields(2, edits -> {
            assertNotNull("invalid limits keep the editor open", edits.get(1).getError());
            assertEquals("120", edits.get(0).getText().toString());
            assertEquals("110", edits.get(1).getText().toString());
        });
        String otherPalette = "ocean".equals(palette) ? "lime" : "ocean";
        int otherPaletteName = "ocean".equals(palette) ? R.string.smenu_lime : R.string.spectrogram_palette_ocean;
        label(R.string.spectrogram_palette);
        label(otherPaletteName);
        waitFor("palette preview", () -> otherPalette.equals(state.palette));
        int otherScaleName = "sqrt".equals(scale) ? R.string.smenu_log : R.string.smenu_sqrt;
        String otherScale = "sqrt".equals(scale) ? "log" : "sqrt";
        label(R.string.smenu_scale);
        label(otherScaleName);
        waitFor("scale preview", () -> otherScale.equals(state.scale));
        assertEquals("palette is not persisted before Done", savedPalette, prefs.getString(CONF_SPG_PALETTE, null));
        assertEquals("scale is not persisted before Done", savedScale, prefs.getString(CONF_SPG_SCALE, null));
        label(android.R.string.cancel);
        waitFor("cancel restores visible choices", () -> activity.hasWindowFocus()
                && palette.equals(state.palette) && scale.equals(state.scale)
                && !state.autoRange && Arrays.equals(ramp, plot().paletteColors())
                && Math.abs(plot().colorLow() - 10) < .001 && Math.abs(plot().colorHigh() - 100) < .001);
        assertEquals(savedPalette, prefs.getString(CONF_SPG_PALETTE, null));
        assertEquals(savedScale, prefs.getString(CONF_SPG_SCALE, null));
    }

    @Test public void decimalLimitsAndOpenPaletteDraftSurviveRecreationThenCommit() throws Exception {
        open("First");
        String palette = state.palette;
        String scale = state.scale;
        String otherPalette = "ocean".equals(palette) ? "lime" : "ocean";
        int otherPaletteName = "ocean".equals(palette) ? R.string.smenu_lime : R.string.spectrogram_palette_ocean;
        String otherScale = "sqrt".equals(scale) ? "log" : "sqrt";
        int otherScaleName = "sqrt".equals(scale) ? R.string.smenu_log : R.string.smenu_sqrt;
        button(R.id.spgScaleInfo);
        input("0,25", "42,75");
        fields(2, edits -> {
            assertEquals("0.25", edits.get(0).getText().toString());
            assertEquals("42.75", edits.get(1).getText().toString());
        });
        waitFor("decimal limits preview", () -> !state.autoRange
                && Math.abs(plot().colorLow() - .25) < .001 && Math.abs(plot().colorHigh() - 42.75) < .001);
        label(R.string.spectrogram_palette);
        label(otherPaletteName);
        waitFor("palette preview", () -> otherPalette.equals(state.palette));
        label(R.string.smenu_scale);
        label(otherScaleName);
        waitFor("scale preview", () -> otherScale.equals(state.scale));
        label(R.string.spectrogram_palette);
        use("open palette picker", v -> v instanceof TextView
                && activity.getString(otherPaletteName).contentEquals(((TextView) v).getText()), v -> {});
        recreate();
        waitFor("restored color draft", () -> otherPalette.equals(state.palette) && otherScale.equals(state.scale)
                && Math.abs(plot().colorLow() - .25) < .001 && Math.abs(plot().colorHigh() - 42.75) < .001
                && window().stream().anyMatch(v -> v instanceof TextView
                && activity.getString(otherPaletteName).contentEquals(((TextView) v).getText())));
        label(otherPaletteName);
        waitFor("palette picker dismissed", () -> window().stream().noneMatch(v -> v instanceof TextView
                && activity.getString(otherPaletteName).contentEquals(((TextView) v).getText())));
        assertEquals(otherPalette, state.palette);
        fields(2, edits -> {
            assertEquals("0.25", edits.get(0).getText().toString());
            assertEquals("42.75", edits.get(1).getText().toString());
        });
        label(R.string.water_done);
        waitFor("committed decimal limits", () -> activity.hasWindowFocus() && !state.autoRange
                && otherPalette.equals(state.palette) && otherScale.equals(state.scale)
                && otherPalette.equals(prefs.getString(CONF_SPG_PALETTE, null))
                && otherScale.equals(prefs.getString(CONF_SPG_SCALE, null))
                && Math.abs(plot().colorLow() - .25) < .001 && Math.abs(plot().colorHigh() - 42.75) < .001);
        assertFalse(prefs.getBoolean(SpectrogramUIViewState.AUTO_RANGE, true));
        recreate();
        waitFor("committed colors after recreation", () -> activity.hasWindowFocus() && !state.autoRange
                && otherPalette.equals(state.palette) && otherScale.equals(state.scale)
                && Math.abs(plot().colorLow() - .25) < .001 && Math.abs(plot().colorHigh() - 42.75) < .001);
    }

    private void chooseFile(String name) {
        use("file " + name, v -> v.getId() == R.id.pickerTitle &&
                ((TextView) v).getText().toString().contains(prefix + name), this::click);
    }

    private void treeResult(int code, Uri result) {
        Instrumentation.ActivityMonitor monitor = test.addMonitor(
                new android.content.IntentFilter(Intent.ACTION_OPEN_DOCUMENT_TREE),
                new Instrumentation.ActivityResult(code, new Intent().setData(result)), true);
        try {
            button(R.id.pickerFolder);
            waitFor("tree result", () -> monitor.getHits() == 1 &&
                    window().stream().anyMatch(v -> v.getId() == R.id.pickerList));
        } finally {
            test.removeMonitor(monitor);
        }
    }

    @Test public void cancelledFirstFolderRequestWithoutPrivateFilesLeavesTheCurrentSelectionUsable() throws Exception {
        open("First");
        select(false, "10:00:20", "10:00:40", 20, 39);
        SpectrogramArchive original = data.archive();
        assertTrue(SpectrogramCatalog.localFiles(app).isEmpty());
        prefs.edit().remove(CONF_DIRECTORY_SELECTED).apply();
        for (Instrumentation.ActivityResult reply : Arrays.asList(
                new Instrumentation.ActivityResult(android.app.Activity.RESULT_CANCELED, null),
                new Instrumentation.ActivityResult(android.app.Activity.RESULT_OK, null),
                new Instrumentation.ActivityResult(android.app.Activity.RESULT_OK, new Intent()),
                new Instrumentation.ActivityResult(android.app.Activity.RESULT_OK,
                        new Intent().setData(Uri.parse("content://invalid/document/unknown"))))) {
            Instrumentation.ActivityMonitor monitor = test.addMonitor(
                    new android.content.IntentFilter(Intent.ACTION_OPEN_DOCUMENT_TREE), reply, true);
            try {
                button(R.id.spgOpen);
                waitFor("returned without a tree", () -> monitor.getHits() == 1 && activity.hasWindowFocus());
                test.waitForIdleSync();
            } finally { test.removeMonitor(monitor); }
            assertSame(original, data.archive());
            assertFalse(prefs.contains(CONF_DIRECTORY_SELECTED));
            assertEquals(20, plot().sliceFirst());
            assertEquals(39, plot().sliceLast());
        }
        AtomicBoolean attempted = new AtomicBoolean();
        Instrumentation.ActivityMonitor missing = new Instrumentation.ActivityMonitor() {
            @Override public Instrumentation.ActivityResult onStartActivity(Intent intent) {
                if (!Intent.ACTION_OPEN_DOCUMENT_TREE.equals(intent.getAction())) return null;
                attempted.set(true);
                throw new android.content.ActivityNotFoundException("No document picker installed");
            }
        };
        test.addMonitor(missing);
        try {
            button(R.id.spgOpen);
            waitFor("no system picker and no fallback", () -> attempted.get() && activity.hasWindowFocus());
        } finally { test.removeMonitor(missing); }
        assertSame(original, data.archive());
        prefs.edit().putString(CONF_DIRECTORY_SELECTED, SpectrogramTestDocuments.TREE.toString()).apply();
        button(R.id.buttonExportSpectrum);
        fields(1, edits -> edits.get(0).setText(prefix + "Kept"));
        label(R.string.spg_save);
        waitFor("export after cancelled picker", () -> activity.hasWindowFocus()
                && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        assertFile(prefix + "Kept", 20, 40);
    }

    @Test public void pickerClearAndBackDiscardChecksAndIgnoreALateTreeResult() throws Exception {
        open("First");
        SpectrogramArchive original = data.archive();
        button(R.id.spgOpen);
        chooseFile("First");
        use("filter hiding checked file", v -> v.getId() == R.id.pickerSearch,
                v -> ((EditText) v).setText(prefix + "Absent"));
        use("no matches", v -> v.getId() == R.id.pickerEmpty &&
                activity.getString(R.string.spg_no_matches).contentEquals(((TextView) v).getText()), v -> {});
        button(R.id.pickerClear);
        use("checked row after clearing filter", v -> v.getId() == R.id.pickerChecked
                && ((android.widget.CheckBox) v).isChecked(), v -> {});
        test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
        waitFor("picker dismissed by back", () -> activity.hasWindowFocus());
        screen.onActivity(a -> a.onActivityResult(SpectrogramPicker.TREE_REQUEST,
                android.app.Activity.RESULT_OK, new Intent().setData(SpectrogramTestDocuments.TREE)));
        recreate();
        waitFor("viewer after stale folder result", () -> activity.hasWindowFocus()
                && plot().getSnapshot().source == original);
        button(R.id.spgOpen);
        use("fresh file list", v -> v.getId() == R.id.pickerList && ((ListView) v).getChildCount() > 0, v -> {
            assertFalse(v.getRootView().findViewById(R.id.pickerOpen).isEnabled());
            assertEquals("", ((EditText) v.getRootView().findViewById(R.id.pickerSearch)).getText().toString());
        });
        button(R.id.pickerCancel);
        assertSame(original, data.archive());
    }

    @Test public void pickerDetailsStayOpenAcrossRotationAndTrackNewTxtNameConflicts() throws Exception {
        String stem = prefix + "City-2026-11-28_17-48-04";
        DocumentFile text = folder.createFile("text/plain", stem + ".txt");
        assertNotNull(text);
        try (OutputStream out = app.getContentResolver().openOutputStream(text.getUri(), "w")) {
            out.write(SpectrogramTestDocuments.legacyRecording(prefix + "City", start));
        }
        button(R.id.spgOpen);
        use("filter to TXT", v -> v.getId() == R.id.pickerSearch, v -> ((EditText) v).setText(stem));
        chooseFile("City");
        button(R.id.pickerPreview);
        use("source and proposed name", v -> v.getId() == android.R.id.message
                && ((TextView) v).getText().toString().contains(stem + ".aswf"), v -> {});
        rotate();
        waitFor("restored picker window", () -> window().stream().anyMatch(v ->
                v.getId() == android.R.id.message || v.getId() == R.id.pickerList));
        screen.onActivity(a -> assertTrue("rotation dismissed the file details", window().stream().anyMatch(
                v -> v.getId() == android.R.id.message && ((TextView) v).getText().toString().contains(stem + ".txt"))));
        use("restored destination", v -> v.getId() == android.R.id.message
                && ((TextView) v).getText().toString().contains(stem + ".aswf"), v -> {});
        assertNotNull(folder.createFile("application/octet-stream", stem + ".aswf"));
        notifyFixtureChange();
        String next = stem + " (2).aswf";
        use("recalculated destination in restored details", v -> v.getId() == android.R.id.message
                && ((TextView) v).getText().toString().contains(next), v -> {
            String message = ((TextView) v).getText().toString();
            assertTrue(message.contains(stem + ".txt"));
            assertFalse(message.contains(stem + ".aswf"));
        });
        label(android.R.string.ok);
        recreate();
        use("dismissed details stay closed", v -> v.getId() == R.id.pickerName &&
                next.contentEquals(((TextView) v).getText()), v -> {});
        button(R.id.pickerCancel);
    }

    @Test public void pickerSortDialogRestoresTheCheckedOrderWithoutOpeningFileDetails() throws Exception {
        untimed("Another", 809);
        button(R.id.spgOpen);
        use("filter files", v -> v.getId() == R.id.pickerSearch, v -> ((EditText) v).setText(prefix));
        chooseFile("First");
        button(R.id.pickerSort);
        label(R.string.spg_ui_name_desc);
        button(R.id.pickerSort);
        use("descending order", v -> v instanceof ListView && v.getId() != R.id.pickerList,
                v -> assertEquals(3, ((ListView) v).getCheckedItemPosition()));
        recreate();
        use("current picker window", v -> v instanceof ListView, v -> {
            assertNotEquals("lost sort dialog", R.id.pickerList, v.getId());
            assertEquals(3, ((ListView) v).getCheckedItemPosition());
        });
        label(R.string.spg_ui_name_asc);
        use("ascending order", v -> v.getId() == R.id.pickerList && ((ListView) v).getChildCount() == 2,
                v -> {
                    ListView list = (ListView) v;
                    TextView first = list.getChildAt(0).findViewById(R.id.pickerTitle);
                    assertTrue(first.getText().toString(), first.getText().toString().contains(prefix + "Another"));
                    assertTrue(((android.widget.CheckBox) list.getChildAt(1).findViewById(R.id.pickerChecked)).isChecked());
                });
        button(R.id.pickerOpen);
        waitFor("checked archive after changing sort", () -> data.archive() != null
                && data.archive().total == ROWS && plot().getSnapshot().source == data.archive());
    }

    @Test public void lostFolderDuringPickerRestoreCannotResurrectAnOldDialogOverTheNewTree() throws Exception {
        assertTrue(SpectrogramCatalog.localFiles(app).isEmpty());
        for (boolean preview : new boolean[]{false, true}) {
            File directory = new File(app.getCacheDir(), prefix + "Old");
            assertTrue(directory.mkdir());
            File source = new File(directory, prefix + "Old.aswf");
            try {
                assertTrue(source.createNewFile());
                prefs.edit().putString(CONF_DIRECTORY_SELECTED, directory.getAbsolutePath()).apply();
                button(R.id.spgOpen);
                chooseFile("Old");
                button(preview ? R.id.pickerPreview : R.id.pickerSort);
                use("visible child dialog", v -> preview ? v.getId() == android.R.id.message
                        : v instanceof ListView && v.getId() != R.id.pickerList, v -> {});
                assertTrue(source.delete());
                assertTrue(directory.delete());
                Instrumentation.ActivityMonitor monitor = test.addMonitor(
                        new android.content.IntentFilter(Intent.ACTION_OPEN_DOCUMENT_TREE),
                        new Instrumentation.ActivityResult(android.app.Activity.RESULT_OK,
                                new Intent().setData(SpectrogramTestDocuments.TREE)), true);
                try {
                    recreate();
                    waitFor("replacement folder returned", () -> monitor.getHits() == 1
                            && window().stream().anyMatch(v -> v.getId() == R.id.pickerList));
                } finally { test.removeMonitor(monitor); }
                recreate();
                waitFor("picker or stale popup", () -> window().stream().anyMatch(v ->
                        v instanceof ListView || v.getId() == android.R.id.message));
                screen.onActivity(a -> assertTrue("old dialog reopened in another tree", window().stream()
                        .anyMatch(v -> v.getId() == R.id.pickerList)));
                chooseFile("First");
                button(R.id.pickerPreview);
                use("old and new documents stay selected", v -> v.getId() == android.R.id.message, v -> {
                    String names = ((TextView) v).getText().toString();
                    assertTrue(names, names.contains(source.getName()) && names.contains(prefix + "First.aswf"));
                });
                label(android.R.string.ok);
                button(R.id.pickerCancel);
                waitFor("folders dismissed", () -> activity.hasWindowFocus());
            } finally {
                if (source.exists()) assertTrue(source.delete());
                if (directory.exists()) assertTrue(directory.delete());
            }
        }
    }

    @Test public void treeCancelInvalidGrantAndReselectionRetainCheckedFile() throws Exception {
        button(R.id.spgOpen);
        chooseFile("First");
        treeResult(android.app.Activity.RESULT_CANCELED, null);
        treeResult(android.app.Activity.RESULT_OK, Uri.parse("content://invalid/document/unknown"));
        withLocalRecording((local, missing) -> {
            Uri denied = Uri.parse(missing);
            assertEquals(android.content.pm.PackageManager.PERMISSION_DENIED,
                    app.checkUriPermission(denied, android.os.Process.myPid(), android.os.Process.myUid(),
                            Intent.FLAG_GRANT_READ_URI_PERMISSION));
            treeResult(android.app.Activity.RESULT_OK, denied);
            use("local fallback after denied tree", v -> v.getId() == R.id.pickerTitle &&
                    ((TextView) v).getText().toString().contains(prefix + "Local"), v -> {});
            treeResult(android.app.Activity.RESULT_OK, SpectrogramTestDocuments.TREE);
        });
        button(R.id.pickerPreview);
        use("retained source", v -> v.getId() == android.R.id.message &&
                ((TextView) v).getText().toString().contains(prefix + "First.aswf"), v -> {});
        label(android.R.string.ok);
        button(R.id.pickerOpen);
        waitFor("retained archive", () -> data.archive() != null && data.archive().total == ROWS);
    }

    @Test public void localFolderPickerNavigatesIntoSubdirectoryAndBackToOpenRecording() throws Exception {
        File root = new File(app.getCacheDir(), prefix + "LocalRoot");
        File child = new File(root, prefix + "LocalChild");
        File rootFile = new File(root, prefix + "RootLocal.aswf");
        File nestedFile = new File(child, prefix + "NestedLocal.aswf");
        File ignored = new File(root, prefix + "Ignored.bin");
        try {
            assertTrue(root.mkdir());
            assertTrue(child.mkdir());
            untimed(folder, "NestedSource", 141);
            untimed(folder, "RootSource", 701);
            DocumentFile nestedSource = folder.findFile(prefix + "NestedSource.aswf");
            DocumentFile rootSource = folder.findFile(prefix + "RootSource.aswf");
            assertNotNull(nestedSource);
            assertNotNull(rootSource);
            for (int i = 0; i < 2; i++) {
                DocumentFile source = i == 0 ? nestedSource : rootSource;
                File target = i == 0 ? nestedFile : rootFile;
                try (java.io.InputStream in = app.getContentResolver().openInputStream(source.getUri());
                     OutputStream out = new java.io.FileOutputStream(target)) {
                    assertNotNull(in);
                    byte[] buffer = new byte[8192];
                    for (int n; (n = in.read(buffer)) > 0;) out.write(buffer, 0, n);
                }
            }
            assertTrue(ignored.createNewFile());
            assertTrue(nestedSource.delete());
            assertTrue(rootSource.delete());
            prefs.edit().putString(CONF_DIRECTORY_SELECTED, root.getAbsolutePath()).apply();
            button(R.id.spgOpen);
            use("local folder filter", v -> v.getId() == R.id.pickerSearch,
                    v -> ((EditText) v).setText(prefix + "Local"));
            use("local child directory listed", v -> v.getId() == R.id.pickerTitle &&
                    ((TextView) v).getText().toString().contains(prefix + "LocalChild") &&
                    !v.getRootView().findViewById(R.id.pickerLoading).isShown(), v -> {});
            chooseFile("LocalChild");
            use("header shows child folder", v -> v.getId() == R.id.pickerLocation &&
                    child.getName().contentEquals(((TextView) v).getText()), v -> {});
            use("only the matching nested recording beside the parent row", v -> {
                if (v.getId() != R.id.pickerList) return false;
                ListView list = (ListView) v;
                View rootView = v.getRootView();
                if (list.getCount() != 2 || rootView.findViewById(R.id.pickerLoading).isShown()) return false;
                View row = list.getChildAt(1);
                return row != null && ((TextView) row.findViewById(R.id.pickerTitle)).getText().toString()
                        .contains(prefix + "NestedLocal");
            }, v -> {});
            chooseFile("NestedLocal");
            use("preview names the nested local file", v -> v.getId() == R.id.pickerName &&
                    nestedFile.getName().contentEquals(((TextView) v).getText()), v -> {});
            use("up row returns to local root", v -> v.getId() == R.id.pickerTitle &&
                    ((TextView) v).getText().toString().contains(activity.getString(R.string.spg_picker_up)),
                    this::click);
            use("header shows local root again", v -> v.getId() == R.id.pickerLocation &&
                    root.getName().contentEquals(((TextView) v).getText()), v -> {});
            use("local root ready with retained selection", v -> v.getId() == R.id.pickerTitle &&
                    ((TextView) v).getText().toString().contains(prefix + "RootLocal") &&
                    !v.getRootView().findViewById(R.id.pickerLoading).isShown(), v -> {});
            chooseFile("RootLocal");
            button(R.id.pickerOpen);
            label(android.R.string.ok);
            waitFor("both local recordings opened", () -> data.archive() != null && data.archive().total == 2
                    && plot().getSnapshot().source == data.archive());
            List<SpectrogramArchive.Part> parts = data.archive().snapshot();
            assertEquals(2, parts.size());
            for (int i = 0; i < 2; i++) {
                try (aswf8.AswfReader reader = aswf8.AswfReader.open(parts.get(i).file.getPath())) {
                    assertEquals(i == 0 ? 141 : 701, reader.readRow(0).counts[10]);
                }
            }
            assertEquals(nestedFile, parts.get(0).file);
            assertEquals(rootFile, parts.get(1).file);
        } finally {
            for (File file : new File[]{nestedFile, rootFile, ignored}) if (file.exists()) assertTrue(file.delete());
            if (child.exists()) assertTrue(child.delete());
            if (root.exists()) assertTrue(root.delete());
        }
    }

    @Test public void cancellingWhileProviderListsFolderCannotReopenItOrReplaceNextListing() throws Exception {
        DocumentFile child = folder.createDirectory(prefix + "Folder");
        assertNotNull(child);
        DocumentFile gate = folder.createFile("text/plain", prefix + "ListHold.txt");
        assertNotNull(gate);
        DocumentFile inside = child.createFile("text/plain", "Inside.txt");
        assertNotNull(inside);
        try {
            writeLegacyText(inside, prefix + "Inside", start);
            button(R.id.spgOpen);
            chooseFile("Folder");
            waitOnWorker("provider enumerating the child", () -> gate.length() == 1);
            java.lang.reflect.Field current = AtomSpectraSpectrogram.class.getDeclaredField("picker");
            java.lang.reflect.Field worker = SpectrogramPicker.class.getDeclaredField("executor");
            current.setAccessible(true);
            worker.setAccessible(true);
            java.util.concurrent.ExecutorService previous =
                    (java.util.concurrent.ExecutorService) worker.get(current.get(activity));
            button(R.id.pickerCancel);
            waitFor("cancel closes the picker", () -> activity.hasWindowFocus() && data.archive() == null);
            button(R.id.spgOpen);
            use("next root visible while old query is in flight", v -> v.getId() == R.id.pickerTitle &&
                    ((TextView) v).getText().toString().contains(prefix + "First") &&
                    !v.getRootView().findViewById(R.id.pickerLoading).isShown(), v -> {});
            assertFalse(previous.isTerminated());
            assertTrue(gate.delete());
            assertTrue(previous.awaitTermination(10, TimeUnit.SECONDS));
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            use("fresh root listing after stale folder result", v -> v.getId() == R.id.pickerTitle &&
                    ((TextView) v).getText().toString().contains(prefix + "First") &&
                    !v.getRootView().findViewById(R.id.pickerLoading).isShown(), v -> {});
            chooseFile("Folder");
            use("child can be listed again", v -> v.getId() == R.id.pickerTitle &&
                    ((TextView) v).getText().toString().contains(prefix + "Inside") &&
                    !v.getRootView().findViewById(R.id.pickerLoading).isShown(), v -> assertTrue(v.isShown()));
            button(R.id.pickerCancel);
            waitFor("picker closed with no imported recording", () -> activity.hasWindowFocus()
                    && data.archive() == null);
        } finally {
            if (gate.exists()) gate.delete();
            if (inside.exists()) inside.delete();
            if (child.exists()) child.delete();
        }
    }

    @Test public void leavingFolderDuringSlowTextReadCancelsHeadersAndReopensItsFiles() throws Exception {
        DocumentFile child = folder.createDirectory(prefix + "Folder");
        assertNotNull(child);
        DocumentFile gate = folder.createFile("text/plain", prefix + "Hold.txt");
        assertNotNull(gate);
        DocumentFile delayed = child.createFile("text/plain", "Delayed.txt");
        assertNotNull(delayed);
        try {
            writeLegacyText(delayed, prefix + "Delayed", start);
            button(R.id.spgOpen);
            chooseFile("Folder");
            waitOnWorker("delayed text read", () -> gate.length() == 1);
            use("parent row while the text read is pending", v -> v.getId() == R.id.pickerTitle &&
                    ((TextView) v).getText().toString().contains(activity.getString(R.string.spg_picker_up)) &&
                    v.getRootView().findViewById(R.id.pickerLoading).isShown(), this::click);
            use("root recording visible after cancelling the pending folder", v -> v.getId() == R.id.pickerTitle &&
                    ((TextView) v).getText().toString().contains(prefix + "First") &&
                    !v.getRootView().findViewById(R.id.pickerLoading).isShown(), v -> {});
            assertTrue(gate.delete());
            chooseFile("Folder");
            // Headers are published before the final metadata-cache transaction finishes.
            use("reopened folder finishes reading its text", v -> v.getId() == R.id.pickerTitle &&
                    ((TextView) v).getText().toString().contains(prefix + "Delayed") &&
                    !v.getRootView().findViewById(R.id.pickerLoading).isShown(),
                    v -> assertTrue(v.isShown()));
            button(R.id.pickerCancel);
            waitFor("picker dismissed without opening", () -> activity.hasWindowFocus() && data.archive() == null);
        } finally {
            if (gate.exists()) gate.delete();
            if (child.exists()) {
                for (DocumentFile item : child.listFiles()) assertTrue(item.delete());
                assertTrue(child.delete());
            }
        }
    }

    @Test public void dismissedSortDialogDoesNotReturnAfterPickerRecreation() throws Exception {
        untimed("SortAlpha", 25);
        untimed("SortZulu", 92);
        button(R.id.spgOpen);
        use("filter sort pair", v -> v.getId() == R.id.pickerSearch,
                v -> ((EditText) v).setText(prefix + "Sort"));
        button(R.id.pickerSort);
        label(R.string.spg_ui_name_desc);
        waitFor("descending rows after dismissed sort dialog", () -> {
            List<String> names = new ArrayList<>();
            for (View v : window()) if (v.getId() == R.id.pickerTitle)
                names.add(((TextView) v).getText().toString());
            return names.size() == 2 && names.get(0).contains(prefix + "SortZulu")
                    && names.get(1).contains(prefix + "SortAlpha");
        });
        recreate();
        use("restored descending picker without a dialog", v -> {
            if (v.getId() != R.id.pickerList) return false;
            ListView list = (ListView) v;
            View root = v.getRootView();
            if (root.findViewById(R.id.pickerLoading).isShown() || list.getChildCount() != 2) return false;
            String first = ((TextView) list.getChildAt(0).findViewById(R.id.pickerTitle)).getText().toString();
            String second = ((TextView) list.getChildAt(1).findViewById(R.id.pickerTitle)).getText().toString();
            return first.contains(prefix + "SortZulu") && second.contains(prefix + "SortAlpha");
        }, v -> {});
        screen.onActivity(a -> assertTrue("dismissed sort dialog must not reopen", window().stream()
                .noneMatch(v -> v instanceof ListView && v.getId() != R.id.pickerList)));
        button(R.id.pickerCancel);
        waitFor("picker cancelled without opening", () -> activity.hasWindowFocus() && data.archive() == null);
    }

    @Test public void staleRowsAfterProviderChangesInsideFolderCannotBeSelectedAndRootStillOpensRecording()
            throws Exception {
        DocumentFile child = folder.createDirectory(prefix + "Folder");
        assertNotNull(child);
        try {
            String legacy = prefix + "Legacy";
            DocumentFile text = child.createFile("text/plain", legacy + ".txt");
            assertNotNull(text);
            writeLegacyText(text, legacy, start);
            button(R.id.spgOpen);
            chooseFile("Folder");
            use("nested legacy row ready", v -> v.getId() == R.id.pickerList
                    && ((ListView) v).getCount() == 2
                    && !v.getRootView().findViewById(R.id.pickerLoading).isShown(), v -> {});
            AtomicReference<ListView> list = new AtomicReference<>();
            long[] down = new long[1];
            float[] point = new float[2];
            use("hold nested legacy row", v -> v.getId() == R.id.pickerList
                    && ((ListView) v).getChildCount() == 2, v -> {
                ListView view = (ListView) v;
                list.set(view);
                View row = view.getChildAt(1);
                point[0] = view.getWidth() / 2f;
                point[1] = (row.getTop() + row.getBottom()) / 2f;
                down[0] = SystemClock.uptimeMillis();
                MotionEvent press = MotionEvent.obtain(down[0], down[0], MotionEvent.ACTION_DOWN,
                        point[0], point[1], 0);
                try { assertTrue(view.dispatchTouchEvent(press)); } finally { press.recycle(); }
            });
            try {
                Spectrum signal = new Spectrum(1024).setSpectrum(recordingCounts(0, 0)).setSpectrumTime(1)
                        .setSpectrumDate(start).setDeviceInfo("meter").updateComments().setSuffix(legacy);
                java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
                new SpectrumFileAS().addSpectrum(signal).saveSpectrumAndCloseStream(
                        new java.io.OutputStreamWriter(bytes, java.nio.charset.StandardCharsets.UTF_8), app);
                try (OutputStream out = app.getContentResolver().openOutputStream(text.getUri(), "w")) {
                    bytes.writeTo(out);
                }
                untimed(child, "Arrived", 135);
                DocumentFile added = child.findFile(prefix + "Arrived.aswf");
                assertNotNull(added);
                app.getContentResolver().notifyChange(android.provider.DocumentsContract
                        .buildChildDocumentsUriUsingTree(SpectrogramTestDocuments.TREE, child.getName()), null, 0);
                SpectrogramMetadataCache.Document fresh = SpectrogramMetadataCache.stat(app, added.getUri(), null);
                assertNotNull(fresh);
                waitOnWorker("replacement processed during touch", () -> SpectrogramMetadataCache.lookup(app,
                        java.util.Collections.singletonList(fresh), false).containsKey(fresh.key));
                screen.onActivity(a -> {
                    assertEquals(2, list.get().getCount());
                    assertTrue(((TextView) list.get().getChildAt(1).findViewById(R.id.pickerTitle))
                            .getText().toString().equals(legacy));
                });
            } finally {
                screen.onActivity(a -> {
                    MotionEvent up = MotionEvent.obtain(down[0], SystemClock.uptimeMillis(),
                            MotionEvent.ACTION_UP, point[0], point[1], 0);
                    try { list.get().dispatchTouchEvent(up); } finally { up.recycle(); }
                });
            }
            use("hidden replacement row is not selected", v -> {
                if (v.getId() != R.id.pickerList) return false;
                ListView view = (ListView) v;
                View root = v.getRootView();
                if (view.getCount() != 2 || root.findViewById(R.id.pickerLoading).isShown()) return false;
                View row = view.getChildAt(1);
                return row != null && ((TextView) row.findViewById(R.id.pickerTitle)).getText().toString()
                        .contains(prefix + "Arrived") && !root.findViewById(R.id.pickerOpen).isEnabled()
                        && !root.findViewById(R.id.pickerPreview).isShown();
            }, v -> {});
            AtomicReference<ListView> second = new AtomicReference<>();
            long[] secondDown = new long[1];
            float[] secondPoint = new float[2];
            use("hold arrived row", v -> v.getId() == R.id.pickerList
                    && ((ListView) v).getChildCount() == 2, v -> {
                ListView view = (ListView) v;
                second.set(view);
                View row = view.getChildAt(1);
                secondPoint[0] = view.getWidth() / 2f;
                secondPoint[1] = (row.getTop() + row.getBottom()) / 2f;
                secondDown[0] = SystemClock.uptimeMillis();
                MotionEvent press = MotionEvent.obtain(secondDown[0], secondDown[0], MotionEvent.ACTION_DOWN,
                        secondPoint[0], secondPoint[1], 0);
                try { assertTrue(view.dispatchTouchEvent(press)); } finally { press.recycle(); }
            });
            try {
                DocumentFile arrived = child.findFile(prefix + "Arrived.aswf");
                assertNotNull(arrived);
                assertTrue(arrived.delete());
                untimed(child, "Later", 246);
                DocumentFile later = child.findFile(prefix + "Later.aswf");
                assertNotNull(later);
                app.getContentResolver().notifyChange(android.provider.DocumentsContract
                        .buildChildDocumentsUriUsingTree(SpectrogramTestDocuments.TREE, child.getName()), null, 0);
                SpectrogramMetadataCache.Document fresh = SpectrogramMetadataCache.stat(app, later.getUri(), null);
                assertNotNull(fresh);
                waitOnWorker("deletion processed during touch", () -> SpectrogramMetadataCache.lookup(app,
                        java.util.Collections.singletonList(fresh), false).containsKey(fresh.key));
                screen.onActivity(a -> assertEquals(2, second.get().getCount()));
            } finally {
                screen.onActivity(a -> {
                    MotionEvent up = MotionEvent.obtain(secondDown[0], SystemClock.uptimeMillis(),
                            MotionEvent.ACTION_UP, secondPoint[0], secondPoint[1], 0);
                    try { second.get().dispatchTouchEvent(up); } finally { up.recycle(); }
                });
            }
            use("deleted row tap is ignored", v -> {
                if (v.getId() != R.id.pickerList) return false;
                ListView view = (ListView) v;
                View root = v.getRootView();
                if (view.getCount() != 2 || root.findViewById(R.id.pickerLoading).isShown()) return false;
                View row = view.getChildAt(1);
                return row != null && ((TextView) row.findViewById(R.id.pickerTitle)).getText().toString()
                        .contains(prefix + "Later") && !root.findViewById(R.id.pickerOpen).isEnabled()
                        && !root.findViewById(R.id.pickerPreview).isShown();
            }, v -> {});
            use("up row returns to the root folder", v -> v.getId() == R.id.pickerTitle &&
                    ((TextView) v).getText().toString().contains(activity.getString(R.string.spg_picker_up)),
                    this::click);
            use("root recording visible after returning", v -> v.getId() == R.id.pickerTitle &&
                    ((TextView) v).getText().toString().contains(prefix + "First") &&
                    !v.getRootView().findViewById(R.id.pickerLoading).isShown(), v -> {});
            chooseFile("First");
            button(R.id.pickerOpen);
            waitFor("root recording opened after folder navigation", () -> data.archive() != null
                    && data.archive().total == ROWS && plot().getSnapshot().source == data.archive());
            waitFor("verification of the root recording", () -> data.archive().progress < 0);
            data.archive().awaitVerified(new CancellationToken());
            try (aswf8.AswfReader reader = aswf8.AswfReader.open(data.archive().tail().file.getPath())) {
                assertEquals(ROWS, reader.rowCount());
                assertEquals(777, reader.readRow(0).counts[1023]);
            }
        } finally {
            if (child.exists()) {
                for (DocumentFile item : child.listFiles()) assertTrue(item.delete());
                assertTrue(child.delete());
            }
        }
    }

    private void untimed(String name, long value) throws Exception {
        untimed(folder, name, value);
    }

    private void untimed(DocumentFile parent, String name, long value) throws Exception {
        untimed(parent, name, value, 1, false);
    }

    private void untimed(DocumentFile parent, String name, long value, int rows, boolean calibrated) throws Exception {
        File file = new File(app.getCacheDir(), prefix + name + ".aswf");
        org.json.JSONObject metadata = new org.json.JSONObject().put("kind", "export").put("source", "native");
        if (calibrated) metadata.put("calibration", new org.json.JSONArray(SCALE));
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(
                    file.getPath(), metadata, 1024, null)) {
                long[] row = new long[1024];
                for (int i = 0; i < rows; i++) {
                    row[10] = value + i;
                    writer.write(row, 1000000);
                }
                writer.complete();
            }
            DocumentFile doc = parent.createFile("application/octet-stream", file.getName());
            assertNotNull(doc);
            try (OutputStream out = app.getContentResolver().openOutputStream(doc.getUri(), "w")) {
                java.nio.file.Files.copy(file.toPath(), out);
            }
        } finally { assertTrue(file.delete()); }
    }

    @Test public void uncalibratedSelectionReportsTheCauseAndDoesNotCreateAnEmptyFile() throws Exception {
        untimed(folder, "Uncalibrated", 300, 5, false);
        open("Uncalibrated", 5);
        button(R.id.buttonPreviewToggle);
        input("5", "5");
        label(R.string.water_apply);
        waitFor("last row selected", () -> plot().sliceFirst() == 4 && plot().sliceLast() == 4
                && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        String name = prefix + "NoScale";
        java.io.IOException error = assertThrows(java.io.IOException.class, () -> SpectrogramRangeExporter.read(
                app, data.archive().range(4, 4).ranges, name, new CancellationToken(), message -> {}));
        assertEquals(app.getString(R.string.spg_uncalibrated), error.getMessage());
        CountDownLatch transitions = new CountDownLatch(2);
        android.content.BroadcastReceiver worker = new android.content.BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) { transitions.countDown(); }
        };
        androidx.core.content.ContextCompat.registerReceiver(app, worker,
                new android.content.IntentFilter(Constants.ACTION.ACTION_SPECTROGRAM_EXPORT_STATE_CHANGED),
                androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED);
        try {
            button(R.id.buttonExportSpectrum);
            fields(1, edits -> edits.get(0).setText(name));
            label(R.string.spg_save);
            assertTrue("Missing start or finish", transitions.await(10, TimeUnit.SECONDS));
            waitFor("retry allowed", () -> activity.hasWindowFocus()
                    && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
            assertNull(folder.findFile(name + ".txt"));
            assertNotNull(folder.findFile(prefix + "Uncalibrated.aswf"));
            screen.onActivity(a -> assertEquals(4, plot().sliceFirst()));
        } finally {
            app.unregisterReceiver(worker);
        }
    }

    @Test public void untimedArchiveValidatesRowBoundsAndExportsOneInclusiveRow() throws Exception {
        untimed(folder, "Numbers", 301, 5, true);
        open("Numbers", 5);
        button(R.id.buttonPreviewToggle);
        String bounds = activity.getString(R.string.water_date_missing) + " 1–5";
        use("row limits", v -> v instanceof TextView && bounds.contentEquals(((TextView) v).getText()), v -> {});
        input("0", "6");
        label(R.string.water_apply);
        fields(2, edits -> {
            assertEquals(activity.getString(R.string.spg_bad_range), edits.get(0).getError().toString());
            assertEquals(bounds, edits.get(1).getError().toString());
            assertTrue(edits.get(0).hasFocus());
        });
        input("4", "2");
        label(R.string.water_apply);
        use("reversed row range", v -> v instanceof TextView &&
                activity.getString(R.string.row_order).contentEquals(((TextView) v).getText()), v -> {});
        assertFalse(state.fgSelected);
        rotate();
        fields(2, edits -> {
            assertEquals("4", edits.get(0).getText().toString());
            assertEquals("2", edits.get(1).getText().toString());
        });
        input("5", "5");
        label(R.string.water_apply);
        waitFor("inclusive last row", () -> state.fgSelected && plot().sliceFirst() == 4 && plot().sliceLast() == 4
                && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        button(R.id.buttonExportSpectrum);
        fields(1, edits -> edits.get(0).setText(prefix + "Row5"));
        label(R.string.spg_save);
        waitFor("saved untimed row", () -> activity.hasWindowFocus()
                && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        DocumentFile file = folder.findFile(prefix + "Row5.txt");
        assertNotNull(file);
        SpectrumFileAS saved = new SpectrumFileAS();
        saved.loadSpectrum(file.getUri(), app);
        assertEquals(1, saved.spectrumCount());
        long[] expected = new long[1024];
        expected[10] = 305;
        assertArrayEquals(expected, saved.getSpectrum(0).getDataArray());
        assertEquals(1, saved.getSpectrum(0).getSpectrumTime(), 0);
        assertArrayEquals(SCALE, saved.getSpectrum(0).getSpectrumCalibration().getCoeffArray(), 0);
    }

    @Test public void sortAndPreviewPreserveManualOrderAcrossCancelAndRotation() throws Exception {
        untimed("Alpha", 25);
        untimed("Zulu", 92);
        for (boolean accept : new boolean[]{false, true}) {
            button(R.id.spgOpen);
            use("filter", v -> v.getId() == R.id.pickerSearch, v -> ((EditText) v).setText(prefix));
            button(R.id.pickerSort);
            label(R.string.spg_ui_name_desc);
            waitFor("descending filenames", () -> {
                List<String> names = new ArrayList<>();
                for (View v : window()) if (v.getId() == R.id.pickerTitle)
                    names.add(((TextView) v).getText().toString());
                return names.size() == 3 && names.get(0).contains("Zulu") && names.get(2).contains("Alpha");
            });
            chooseFile("Zulu");
            chooseFile("Alpha");
            button(R.id.pickerSort);
            label(R.string.spg_ui_name_asc);
            button(R.id.pickerPreview);
            use("selection order", v -> v.getId() == android.R.id.message, v -> {
                String list = ((TextView) v).getText().toString();
                assertTrue(list, list.indexOf("Zulu") >= 0 && list.indexOf("Zulu") < list.indexOf("Alpha"));
            });
            label(android.R.string.ok);
            button(R.id.pickerOpen);
            waitFor("explicit order", () -> window().stream().anyMatch(v -> v instanceof TextView &&
                    activity.getString(R.string.spg_order).contentEquals(((TextView) v).getText())));
            recreate();
            label(accept ? android.R.string.ok : android.R.string.cancel);
            waitFor("order resolved", () -> activity.hasWindowFocus());
            if (!accept) assertNull(data.archive());
        }
        waitFor("both files", () -> data.archive() != null && data.archive().total == 2);
        List<SpectrogramArchive.Part> parts = data.archive().snapshot();
        assertEquals(2, parts.size());
        for (int i = 0; i < 2; i++) {
            try (aswf8.AswfReader reader = aswf8.AswfReader.open(parts.get(i).file.getPath())) {
                assertEquals(i == 0 ? 92 : 25, reader.readRow(0).counts[10]);
            }
        }
    }

    private void gesture(View view, float from, float to, float y, boolean cancel) {
        long time = SystemClock.uptimeMillis();
        for (int i = 0; i <= 4; i++) {
            int action = i == 0 ? MotionEvent.ACTION_DOWN : i < 4 ? MotionEvent.ACTION_MOVE :
                    cancel ? MotionEvent.ACTION_CANCEL : MotionEvent.ACTION_UP;
            MotionEvent event = MotionEvent.obtain(time, time + i * 15L, action,
                    from + (to - from) * i / 4, y, 0);
            try { assertTrue(view.dispatchTouchEvent(event)); } finally { event.recycle(); }
        }
    }

    @Test public void cancellingAColorDragRestoresBothDraftFieldsAndTheLivePreview() throws Exception {
        open("First");
        button(R.id.spgScaleInfo);
        input("10.50", "70.25");
        assertFalse(state.autoRange);
        use("color handles", v -> v.getClass().getSimpleName().equals("RangeBar"), v -> {
            double low = plot().colorLow(), high = plot().colorHigh();
            float w = v.getWidth(), y = v.getHeight() / 2f;
            for (float from : new float[]{0, w}) {
                gesture(v, from, w * .32f, y, true);
                assertEquals(low, plot().colorLow(), 0);
                assertEquals(high, plot().colorHigh(), 0);
                assertFalse(state.autoRange);
            }
        });
        fields(2, edits -> {
            assertEquals("10.50", edits.get(0).getText().toString());
            assertEquals("70.25", edits.get(1).getText().toString());
        });
        label(R.string.water_done);
        waitFor("draft limits committed", () -> activity.hasWindowFocus()
                && Math.abs(10.5 - plot().colorLow()) < .001 && Math.abs(70.25 - plot().colorHigh()) < .001);
    }

    @Test public void replacingAStationaryColorHandleFingerCannotTurnOffAutomaticRange() throws Exception {
        open("First");
        button(R.id.spgScaleInfo);
        if (!state.autoRange) label(R.string.water_auto);
        waitFor("automatic color limits", () -> state.autoRange && plot().colorHigh() > 0);
        use("color handles", v -> v.getClass().getSimpleName().equals("RangeBar"), v -> {
            double low = plot().colorLow(), high = plot().colorHigh();
            float w = v.getWidth(), y = v.getHeight() / 2f;
            for (boolean first : new boolean[]{true, false}) {
                replaceFinger(v, w, .75f * w, w * .1f, first);
                assertTrue(state.autoRange);
                assertEquals(low, plot().colorLow(), 0);
                assertEquals(high, plot().colorHigh(), 0);
            }
            gesture(v, w, w * .8f, y, false);
            assertFalse(state.autoRange);
            assertTrue(plot().colorHigh() > high);
        });
        label(R.string.water_done);
        waitFor("manual color limits", () -> activity.hasWindowFocus() && !state.autoRange);
        recreate();
        waitFor("manual color limits after rotation", () -> !state.autoRange);
    }

    @Test public void colorLimitUsesTheReleasePointWithoutIntermediateMoves() throws Exception {
        open("First");
        button(R.id.spgScaleInfo);
        input("10", "70");
        double[] limits = new double[2];
        use("color handles", v -> v.getClass().getSimpleName().equals("RangeBar"), v -> {
            float w = v.getWidth(), y = v.getHeight() / 2f;
            long time = SystemClock.uptimeMillis();
            for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
                boolean press = action == MotionEvent.ACTION_DOWN;
                MotionEvent event = MotionEvent.obtain(time, press ? time : time + 60,
                        action, press ? w : w * .8f, y, 0);
                try { assertTrue(v.dispatchTouchEvent(event)); } finally { event.recycle(); }
                limits[press ? 0 : 1] = plot().colorHigh();
            }
            assertTrue(limits[1] > 70 && limits[1] < limits[0]);
            assertEquals(10, plot().colorLow(), .001);
        });
        label(R.string.water_done);
        waitFor("released upper limit", () -> activity.hasWindowFocus() && plot().colorHigh() == limits[1]);
    }

    @Test public void rotationDuringColorDragKeepsTheDraftThatPrecededTheTouch() throws Exception {
        open("First");
        button(R.id.spgScaleInfo);
        input("10.50", "70.25");
        use("color handles", v -> v.getClass().getSimpleName().equals("RangeBar"), v -> {
            long down = SystemClock.uptimeMillis();
            for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE}) {
                boolean press = action == MotionEvent.ACTION_DOWN;
                MotionEvent event = MotionEvent.obtain(down, press ? down : down + 40, action,
                        press ? 0 : v.getWidth() * .2f, v.getHeight() / 2f, 0);
                try { assertTrue(v.dispatchTouchEvent(event)); } finally { event.recycle(); }
            }
            assertTrue(plot().colorLow() > 10.5);
        });
        rotate();
        fields(2, edits -> {
            assertEquals("10.50", edits.get(0).getText().toString());
            assertEquals("70.25", edits.get(1).getText().toString());
        });
        assertEquals(10.5, plot().colorLow(), .001);
        assertEquals(70.25, plot().colorHigh(), .001);
        label(R.string.water_done);
        waitFor("manual limits after rotation", () -> activity.hasWindowFocus() && !state.autoRange);
        assertEquals(10.5, plot().colorLow(), .001);
    }

    @Test public void colorKnobsClampAndCancelRestoresCommittedValues() throws Exception {
        open("First");
        button(R.id.spgScaleInfo);
        input("1", "70");
        label(R.string.water_done);
        waitFor("initial limits", () -> !state.autoRange && plot().colorHigh() == 70);
        button(R.id.spgScaleInfo);
        double[] saved = new double[2];
        screen.onActivity(a -> {
            saved[0] = plot().colorLow();
            saved[1] = plot().colorHigh();
            assertEquals(1, saved[0], .001);
        });
        use("color handles", v -> v.getClass().getSimpleName().equals("RangeBar"), v -> {
            float w = v.getWidth(), y = v.getHeight() / 2f;
            gesture(v, 0, w * .15f, y, false);
            double low = plot().colorLow();
            assertTrue(low > 1 && low < 70);
            gesture(v, w, w * .8f, y, false);
            assertEquals(low, plot().colorLow(), .001);
            assertTrue(plot().colorHigh() > 70);
            gesture(v, 0, w + 10, y, true);
            assertTrue(plot().colorLow() < plot().colorHigh());
        });
        label(android.R.string.cancel);
        waitFor("original scale", () -> plot().colorLow() == saved[0] && plot().colorHigh() == saved[1]);
    }

    @Test public void rateAxisDraftValidationResetAndTapSelectExactPeak() throws Exception {
        open("First");
        for (boolean peak : new boolean[]{false, true}) {
            screen.onActivity(a -> plot().editRateAxis(peak));
            input("20", "10");
            label(android.R.string.ok);
            fields(2, edits -> assertNotNull(edits.get(1).getError()));
            input("10", "200");
            recreate();
            fields(2, edits -> assertEquals("200", edits.get(1).getText().toString()));
            label(android.R.string.ok);
            waitFor("manual axis", () -> (peak ? state.peakAxis : state.meanAxis) != null);
            screen.onActivity(a -> {
                assertEquals(10, plot().rates().axis(peak).low, 0);
                assertEquals(200, plot().rates().axis(peak).high, 0);
                assertNull(peak ? state.meanAxis : state.peakAxis);
                plot().editRateAxis(peak);
            });
            label(R.string.event_auto);
            label(android.R.string.ok);
            waitFor("automatic axis", () -> state.peakAxis == null && state.meanAxis == null);
            screen.onActivity(a -> {
                float y = plot().probeY(21);
                assertTrue(y > 0);
                plot().rateTap(y, peak, 0, 1000000);
                assertEquals(21, plot().sliceFirst());
                assertEquals(21, plot().sliceLast());
            });
        }
    }

    @Test public void doubleTapCyclesScaleAndPersistsIt() throws Exception {
        open("First");
        screen.onActivity(a -> {
            String initial = state.scale;
            for (int i = 0; i < 3; i++) {
                String before = state.scale;
                long t = SystemClock.uptimeMillis() + i * 1000L;
                for (int step = 0; step < 4; step++) {
                    MotionEvent event = MotionEvent.obtain(t + (step / 2) * 90L, t + step * 45L,
                            step % 2 == 0 ? MotionEvent.ACTION_DOWN : MotionEvent.ACTION_UP,
                            plot().getWidth() * .45f, plot().probeY(24), 0);
                    try { plot().dispatchTouchEvent(event); } finally { event.recycle(); }
                }
                assertNotEquals(before, state.scale);
                assertEquals(state.scale, prefs.getString(CONF_SPG_SCALE, null));
            }
            assertEquals(initial, state.scale);
        });
    }

    @Test public void clearingBothIntervalsReturnsTheEntireArchiveToTheMap() throws Exception {
        prefs.edit().putString(CONF_MAP_TILE_PROVIDER, MapTileProviders.ID_NONE).commit();
        open("First");
        select(false, "10:00:20", "10:00:40", 20, 39);
        select(true, "10:00:02", "10:00:07", 2, 6);
        button(R.id.spgSelect);
        label(R.string.spg_slice_clear);
        waitFor("only background remains", () -> activity.hasWindowFocus() && !state.fgSelected && state.bgSelected
                && state.previewVisible && plot().regionEdge(true, true) == 2);
        SpectrogramArchive.Range all = data.takeMapRange();
        assertNotNull(all);
        assertEquals(0, all.first);
        assertEquals(ROWS - 1, all.last);
        button(R.id.spgBackground);
        label(R.string.spg_clear_bg);
        waitFor("no remaining preview", () -> activity.hasWindowFocus() && !state.bgSelected && !state.previewVisible
                && !activity.findViewById(R.id.spgPreviewPanel).isShown());
        rotate();
        waitFor("both regions cleared", () -> activity.hasWindowFocus() && plot().sliceFirst() == -1
                && plot().regionEdge(true, true) == -1 && !state.previewVisible);
        verifyTrack(0, ROWS - 1);
    }

    @Test public void selectedTrackAndRowDetailReachTheMapWebView() throws Exception {
        prefs.edit().putString(CONF_MAP_TILE_PROVIDER, MapTileProviders.ID_NONE).commit();
        open("First");
        select(false, "10:00:20", "10:00:40", 20, 39);
        SpectrogramArchive.Range range = data.takeMapRange();
        assertNotNull(range);
        assertEquals(20, range.first);
        assertEquals(39, range.last);
        verifyTrack(20, 39);
    }

    private void verifyTrack(int first, int last) throws Exception {
        org.json.JSONObject snapshot = new org.json.JSONObject(new String(
                MapPayload.build(AtomSpectraMap.MODE_SPECTROGRAM), java.nio.charset.StandardCharsets.UTF_8));
        assertEquals("spectrogram", snapshot.getString("mode"));
        assertTrue(snapshot.getInt("rowCount") > 0);
        org.json.JSONArray point = snapshot.getJSONArray("tracks").getJSONArray(0).getJSONArray(0);
        assertEquals(12.75, point.getDouble(0), .00001);
        assertEquals(51.5, point.getDouble(1), .00001);
        button(R.id.spgMore);
        label(R.string.smenu_map);
        AtomicReference<android.webkit.WebView> map = new AtomicReference<>();
        AtomicReference<String> result = new AtomicReference<>();
        try {
            waitFor("map page", () -> {
                for (View v : window()) if (v instanceof android.webkit.WebView) {
                    android.webkit.WebView w = (android.webkit.WebView) v;
                    map.set(w);
                    if (w.getProgress() == 100 && w.getUrl() != null && w.getUrl().contains("mode=spectrogram"))
                        return true;
                }
                return false;
            });
            // Read the same local Android WebView endpoints used by map.js. No external tiles.
            test.runOnMainSync(() -> map.get().evaluateJavascript(
                    "Promise.all(['track','row/" + first + "'].map(p=>fetch('/map-data/'+p+'.json').then(r=>r.json())))" +
                    ".then(([t,r])=>window.testMap=[t.mode,t.recordingId,t.rowCount,t.tracks[0][0],r.counts])", null));
            waitFor("map payload", () -> {
                map.get().evaluateJavascript("window.testMap || null", value -> {
                    if (value != null && value.startsWith("[")) result.set(value);
                });
                return result.get() != null;
            });
            org.json.JSONArray json = new org.json.JSONArray(result.get());
            assertEquals("spectrogram", json.getString(0));
            assertTrue(json.getString(1).endsWith("/" + first + "/" + last));
            assertEquals(last - first + 1, json.getInt(2));
            assertEquals(Integer.toString(first), json.getJSONArray(3).getString(5));
            assertEquals(3 + (first + 1) * 1022 + 777, json.getInt(4));
            assertEquals(json.getInt(4), json.getJSONArray(3).getInt(2));
        } finally {
            if (map.get() != null) test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
        }
        waitFor("return from map", () -> activity.hasWindowFocus() && (first == 0 && last == ROWS - 1
                ? !state.fgSelected && !state.bgSelected
                : plot().sliceFirst() == first && plot().sliceLast() == last));
    }

    @Test public void closingCompletedPartsRebasesSignalDropsOldBackgroundAndKeepsWriting() throws Exception {
        closeSeries(SeriesCommand.DIRECT);
    }

    @Test public void staleCloseCannotRemoveANewerPartAndFreshCloseRebasesItsBackground() throws Exception {
        closeSeries(SeriesCommand.STALE);
    }

    @Test public void busyRecorderBlocksImportAndClearCanCloseOnlyFinishedParts() throws Exception {
        closeSeries(SeriesCommand.BUSY);
    }

    @Test public void rotatingClearAfterWriterDrainsKeepsBothFilesUntilExplicitClose() throws Exception {
        closeSeries(SeriesCommand.ROTATE_CLEAR);
    }

    private enum SeriesCommand { DIRECT, STALE, BUSY, ROTATE_CLEAR }

    private void closeSeries(SeriesCommand command) throws Exception {
        boolean stale = command == SeriesCommand.STALE;
        boolean rotateClear = command == SeriesCommand.ROTATE_CLEAR;
        boolean busy = command == SeriesCommand.BUSY || rotateClear;
        CountDownLatch release = new CountDownLatch(busy ? 1 : 0);
        prefs.edit().putString(SpectrogramName.PREFERENCE, prefix + "Series").apply();
        List<File> series = new ArrayList<>();
        java.util.concurrent.BlockingQueue<String> rows = new java.util.concurrent.LinkedBlockingQueue<>();
        CountDownLatch done = new CountDownLatch(1);
        SpectrogramRecorder recorder = new SpectrogramRecorder(app, new SpectrogramRecorder.Listener() {
            int updates;
            public void opened() { series.add(data.archive().tail().file); }
            public void closed() {}
            public void updated() {
                rows.add("row");
                // Leave the sixth notification pending while the user resolves Clear.
                if (busy && ++updates == 6) {
                    try {
                        if (!release.await(45, TimeUnit.SECONDS)) rows.add("timeout");
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        rows.add(e.toString());
                    }
                }
            }
            public void failed(Exception e) { rows.add(e.toString()); }
        });
        SpectrogramStorage.beginExport();
        try {
            for (int i : new int[]{0, 1, 2, 3, 100, 101, 102, 103}) {
                if (i == 100) recorder.boundary(false, true);
                long[] counts = new long[1024];
                counts[12] = i * 7L;
                Spectrum frame = new Spectrum(1024).setSpectrum(counts).setSpectrumDate(start + i * 1000L)
                        .setSpectrumTime(20 + i).setDeviceInfo("Test");
                recorder.frame(frame, "instrument", 1, false, null, Float.NaN, null, SensitivityProfile.NANO8);
            }
            for (int i = 0; i < 6; i++) assertEquals("row", rows.poll(10, TimeUnit.SECONDS));
            AtomSpectraSpectrogramData.notifyUpdated(app);
            waitFor("two live parts", () -> plot().getSnapshot().totalRows() == 6 && data.hasCompletedSegments());
            SpectrogramArchive original = data.archive();
            File first = original.snapshot().get(0).file;
            if (busy && !rotateClear) {
                assertTrue(SpectrogramRecorder.hasPendingWork());
                button(R.id.spgMore);
                label(R.string.smenu_close);
                waitFor("left viewer during pending write", () -> activity.isDestroyed());
                assertSame(original, data.archive());
                assertEquals(6, original.total);
                assertEquals(2, original.snapshot().size());
                assertTrue(first.isFile());
                assertTrue(original.tail().file.isFile());
                screen.close();
                screen = ActivityScenario.launch(AtomSpectraSpectrogram.class);
                screen.onActivity(a -> activity = a);
                waitFor("both live parts reopened", () -> activity.hasWindowFocus()
                        && plot().getSnapshot().source == original && plot().getSnapshot().totalRows() == 6);
            }
            if (stale) {
                button(R.id.spgMore);
                use("close available for two parts", v -> v instanceof TextView &&
                        activity.getString(R.string.close_completed).contentEquals(((TextView) v).getText()), v -> {});
                File previous = original.tail().file;
                recorder.boundary(false, true);
                for (int i = 200; i <= 203; i++) {
                    long[] counts = new long[1024];
                    counts[12] = i * 7L;
                    recorder.frame(new Spectrum(1024).setSpectrum(counts).setSpectrumDate(start + i * 1000L)
                            .setSpectrumTime(20 + i).setDeviceInfo("Test"), "instrument", 1, false,
                            null, Float.NaN, null, SensitivityProfile.NANO8);
                }
                for (int i = 0; i < 3; i++) assertEquals("row", rows.poll(10, TimeUnit.SECONDS));
                AtomSpectraSpectrogramData.notifyUpdated(app);
                waitFor("third part", () -> plot().getSnapshot().totalRows() == 9);
                label(R.string.close_completed);
                waitFor("stale command dismissed", () -> activity.hasWindowFocus());
                assertSame(original, data.archive());
                assertEquals(3, original.snapshot().size());
                assertEquals(previous, original.snapshot().get(1).file);
                assertTrue(previous.isFile());
            }
            File tail = original.tail().file;
            if (rotateClear) {
                assertTrue(SpectrogramRecorder.hasPendingWork());
                button(R.id.spgMore);
                label(R.string.spectrogram_clear);
                String close = activity.getString(R.string.close_completed);
                use("pending close confirmation", v -> v instanceof TextView
                        && close.contentEquals(((TextView) v).getText()), v -> {});
                rotate();
                use("confirmation restored while writing", v -> v instanceof TextView
                        && close.contentEquals(((TextView) v).getText()), v -> {});
                release.countDown();
                waitFor("writer drained", () -> !SpectrogramRecorder.hasPendingWork());
                rotate();
                waitFor("obsolete clear not replayed", () -> activity.hasWindowFocus()
                        && plot().getSnapshot().source == original && plot().getSnapshot().totalRows() == 6);
                assertTrue(data.hasCompletedSegments());
                assertTrue(first.isFile());
                assertTrue(tail.isFile());
                assertFalse(state.fgSelected);
                assertFalse(state.bgSelected);
                button(R.id.spgMore);
            } else {
                screen.onActivity(a -> {
                    a.applyRegion(true, stale ? 7 : 0, stale ? 8 : 1);
                    a.applyRegion(false, stale ? 5 : 4, stale ? 6 : 5);
                });
                waitFor("preview of both parts", () -> state.fgSelected && state.bgSelected);
                if (busy) {
                    assertTrue(SpectrogramRecorder.hasPendingWork());
                    expectToast(app.getString(R.string.water_busy), () -> button(R.id.spgOpen));
                    assertSame(original, data.archive());
                    button(R.id.spgMore);
                    label(R.string.spectrogram_clear);
                    label(R.string.dialog_cancel_button);
                    waitFor("clear cancelled", () -> activity.hasWindowFocus() && state.fgSelected && state.bgSelected);
                    assertEquals(6, data.archive().total);
                }
                button(R.id.spgMore);
                if (busy) label(R.string.spectrogram_clear);
            }
            label(R.string.close_completed);
            release.countDown();
            waitFor("tail only", () -> plot().getSnapshot().totalRows() == 3 && !data.hasCompletedSegments());
            if (rotateClear) {
                screen.onActivity(a -> {
                    assertFalse(state.fgSelected);
                    assertFalse(state.bgSelected);
                    assertEquals(-1, plot().regionEdge(false, true));
                    assertEquals(-1, plot().regionEdge(true, true));
                });
            } else {
                assertEquals(stale, state.bgSelected);
                assertEquals(!stale, state.fgSelected);
                screen.onActivity(a -> {
                    assertEquals(1, plot().regionEdge(stale, true));
                    assertEquals(2, plot().regionEdge(stale, false));
                    assertEquals(-1, plot().regionEdge(!stale, true));
                });
            }
            assertFalse(data.closeCompleted(original, original.tail()));
            assertTrue(first.isFile());
            assertEquals(tail, data.archive().tail().file);
            long[] next = new long[1024];
            int index = stale ? 204 : 104;
            next[12] = index * 7;
            recorder.frame(new Spectrum(1024).setSpectrum(next).setSpectrumDate(start + index * 1000L)
                    .setSpectrumTime(20 + index).setDeviceInfo("Test"), "instrument", 1, false, null, Float.NaN, null,
                    SensitivityProfile.NANO8);
            assertEquals("row", rows.poll(10, TimeUnit.SECONDS));
            assertEquals(4, data.archive().total);
            assertEquals(tail, data.archive().tail().file);
        } finally {
            release.countDown();
            try {
                recorder.shutdown(done::countDown);
                assertTrue(done.await(10, TimeUnit.SECONDS));
                // Shutdown only enqueues publication. Keep the export lease through verification.
                for (File file : series)
                    waitOnWorker("published " + file, () -> SpectrogramStorage.hasReceipt(app, file));
                screen.close();
                screen = null;
                data.clear();
            } finally {
                SpectrogramStorage.endExport();
            }
            for (File file : series)
                waitOnWorker("released " + file, () -> !file.exists());
        }
        assertEquals(stale ? 3 : 2, series.size());
        for (int i = 0; i < series.size(); i++) {
            File file = series.get(i);
            DocumentFile published = folder.findFile(file.getName());
            assertNotNull(file.getName(), published);
            File copy = File.createTempFile("published-series", ".aswf", app.getCacheDir());
            try (java.io.InputStream input = app.getContentResolver().openInputStream(published.getUri())) {
                java.nio.file.Files.copy(input, copy.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                try (aswf8.AswfReader reader = aswf8.AswfReader.open(copy.getPath())) {
                    assertTrue(reader.isComplete());
                    assertEquals(i == series.size() - 1 ? 4 : 3, reader.rowCount());
                    assertEquals(i * 700, reader.baseline()[12], 0);
                    for (aswf8.Spectrum row : reader.readAll()) assertEquals(7, row.counts[12]);
                }
            } finally {
                assertTrue(copy.delete());
            }
        }
    }

    @Test public void liveDocumentGrowsAndReopensWithExactStoppedCounts() throws Exception {
        prefs.edit().putString(SpectrogramName.PREFERENCE, prefix + "Live").apply();
        CountDownLatch first = new CountDownLatch(1), done = new CountDownLatch(1);
        AtomicReference<Exception> error = new AtomicReference<>();
        SpectrogramRecorder recorder = new SpectrogramRecorder(app, new SpectrogramRecorder.Listener() {
            public void opened() {}
            public void updated() { first.countDown(); }
            public void closed() {}
            public void failed(Exception e) { error.set(e); first.countDown(); }
        });
        File local;
        DocumentFile target;
        long initialSize;
        try {
            for (int i = 0; i <= 3; i++) {
                long[] counts = new long[1024];
                counts[12] = 100 + 7L * i;
                counts[1023] = 20 + i;
                Spectrum frame = new Spectrum(1024).setSpectrum(counts).setSpectrumDate(start + i * 1000L)
                        .setSpectrumTime(20 + i).setDeviceInfo("Test");
                recorder.frame(frame, "instrument", 2, false, null, Float.NaN, null, SensitivityProfile.NANO8);
                if (i == 2) {
                    assertTrue(first.await(10, TimeUnit.SECONDS));
                    if (error.get() != null) throw error.get();
                    File part = data.archive().tail().file;
                    waitOnWorker("live mirror", () -> {
                        DocumentFile doc = folder.findFile(part.getName());
                        return doc != null && doc.length() == part.length() && part.length() > 0;
                    });
                    AtomSpectraSpectrogramData.notifyUpdated(app);
                    waitFor("live row", () -> plot().getSnapshot().totalRows() == 1);
                }
            }
            local = data.archive().tail().file;
            target = folder.findFile(local.getName());
            assertNotNull(target);
            initialSize = target.length();
        } finally {
            recorder.shutdown(done::countDown);
            assertTrue(done.await(10, TimeUnit.SECONDS));
        }
        if (error.get() != null) throw error.get();
        waitOnWorker("verified publication", () -> SpectrogramStorage.hasReceipt(app, local));
        assertEquals(local.length(), target.length());
        assertTrue(target.length() > initialSize);
        assertEquals(target.getUri(), folder.findFile(local.getName()).getUri());
        button(R.id.spgOpen);
        use("filter live file", v -> v.getId() == R.id.pickerSearch,
                v -> ((EditText) v).setText(prefix + "Live"));
        use("published document", v -> v.getId() == R.id.pickerTitle &&
                ((TextView) v).getText().toString().contains(prefix + "Live"), this::click);
        button(R.id.pickerOpen);
        waitFor("reopened recording", () -> data.archive() != null && !data.archive().live
                && data.archive().tail().owned && plot().getSnapshot().totalRows() == 2);
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(data.archive().tail().file.getPath())) {
            assertTrue(reader.isComplete());
            assertEquals(2, reader.rowCount());
            assertEquals(100, reader.baseline()[12], 0);
            for (int i = 0; i < 2; i++) {
                aswf8.Spectrum row = reader.readRow(i);
                assertEquals((2 - i) * 1000000L, row.durationUs);
                assertEquals((2 - i) * 7, row.counts[12]);
                assertEquals(2 - i, row.counts[1023]);
            }
        }
        waitFor("private copy released after publication", () -> !local.exists());
    }

    private void chooseScaleThroughMenu(int option, String expected) {
        button(R.id.spgMore);
        label(R.string.display_group);
        label(R.string.smenu_scale);
        label(option);
        label(R.string.water_done);
        waitFor(expected + " scale committed from menu", () -> activity.hasWindowFocus()
                && expected.equals(state.scale)
                && expected.equals(prefs.getString(CONF_SPG_SCALE, null)));
    }

    private static int expectedSpectrogramColor(int[] palette, double value, double low, double high,
                                                String scale) {
        int n = palette.length;
        int index = (int)Math.max(0, Math.min(n - 1,
                Math.round((value - low) * (1.0 / (high - low)) * (n - 1))));
        if (AtomSpectraSpectrogramView.SCALE_LOG.equals(scale))
            index = (int)Math.round((Math.log(index + 1) / Math.log(n)) * (n - 1));
        else if (AtomSpectraSpectrogramView.SCALE_SQRT.equals(scale))
            index = (int)Math.round((Math.sqrt(index) / Math.sqrt(n)) * (n - 1));
        return palette[Math.max(0, Math.min(n - 1, index))];
    }

    private void assertRenderedRowColor(String what, int row, int[] palette, String scale) {
        screen.onActivity(a -> {
            AtomSpectraSpectrogramView view = plot();
            assertEquals(scale, state.scale);
            assertEquals(0, view.colorLow(), .001);
            assertEquals(100, view.colorHigh(), .001);
            // The fixture has one second per row and i + 1 counts in all interior channels.
            // Rotation can change the number of source rows represented by the same pixel.
            int first = row / state.sbin * state.sbin;
            int stop = Math.min(ROWS, first + state.sbin);
            double intensity = (first + 1 + stop) / 2.0;
            int expected = expectedSpectrogramColor(palette, intensity, 0, 100, scale);
            int width = view.getWidth(), height = view.getHeight();
            assertTrue(what + ": plot is laid out", width > 0 && height > 0);
            float center = view.probeY(row);
            assertTrue(what + ": row is visible", center > 0 && center < height);
            int left = view.plotLeft(), right = width - view.rates().width;
            assertTrue(what + ": data columns are visible", right > left + 1);
            Bitmap image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            int best = 0;
            int pixel;
            try {
                view.draw(new Canvas(image));
                int y = Math.round(center);
                pixel = image.getPixel((left + right) / 2, y);
                for (int py = Math.max(0, y - 1); py <= Math.min(height - 1, y + 1); py++) {
                    int matches = 0;
                    for (int px = left + 1; px < right; px++)
                        if (image.getPixel(px, py) == expected) matches++;
                    best = Math.max(best, matches);
                }
            } finally {
                image.recycle();
            }
            int columns = right - left - 1;
            assertTrue(what + ": expected color " + Integer.toHexString(expected)
                    + " actual=" + Integer.toHexString(pixel) + " scale=" + state.scale
                    + " bounds=" + view.colorLow() + ".." + view.colorHigh() + " y=" + center
                    + " stride=" + view.getSnapshot().stride() + " matches=" + best + " of " + columns,
                    best * 2 >= columns);
        });
    }

    private void assertSaturatedRowPixels(String what, int row, int[] palette, double low, double high,
                                           boolean lower) {
        screen.onActivity(a -> {
            AtomSpectraSpectrogramView view = plot();
            assertEquals(what + ": logarithmic scale", AtomSpectraSpectrogramView.SCALE_LOG, state.scale);
            assertEquals(what + ": lower limit", low, view.colorLow(), .001);
            assertEquals(what + ": upper limit", high, view.colorHigh(), .001);
            int first = row / state.sbin * state.sbin;
            int stop = Math.min(ROWS, first + state.sbin);
            double intensity = (first + 1 + stop) / 2.0;
            assertTrue(what + ": fixture row " + row + " has intensity " + intensity
                            + (lower ? " below " + low : " above " + high),
                    lower ? intensity < low : intensity > high);
            int expected = palette[lower ? 0 : palette.length - 1];
            int width = view.getWidth(), height = view.getHeight();
            assertTrue(what + ": plot is laid out", width > 0 && height > 0);
            float center = view.probeY(row);
            assertTrue(what + ": row is visible", center > 0 && center < height);
            int left = view.plotLeft(), right = width - view.rates().width;
            int from = left + (right - left) / 4;
            int to = right - (right - left) / 4;
            assertTrue(what + ": interior data columns are visible", to - from >= 32);
            Bitmap image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            int y = Math.round(center);
            int mismatches = 0, firstX = -1, actual = 0;
            try {
                view.draw(new Canvas(image));
                for (int px = from; px < to; px++) {
                    int pixel = image.getPixel(px, y);
                    if (pixel != expected) {
                        if (mismatches == 0) {
                            firstX = px;
                            actual = pixel;
                        }
                        mismatches++;
                    }
                }
            } finally {
                image.recycle();
            }
            assertEquals(what + ": exact saturated color " + Integer.toHexString(expected)
                            + " across interior columns; first mismatch x=" + firstX
                            + " actual=" + Integer.toHexString(actual) + " y=" + y
                            + " scale=" + state.scale + " sbin=" + state.sbin
                            + " bounds=" + view.colorLow() + ".." + view.colorHigh(),
                    0, mismatches);
        });
    }

    @Test public void logScaleSaturationColorsFromMenuMatchExactPixelsBeforeAndAfterRotation() throws Exception {
        open("First");
        chooseScaleThroughMenu(R.string.smenu_log, AtomSpectraSpectrogramView.SCALE_LOG);
        button(R.id.spgScaleInfo);
        input("65", "80");
        label(R.string.water_done);
        waitFor("fixed logarithmic saturation bounds", () -> activity.hasWindowFocus()
                && !state.autoRange
                && AtomSpectraSpectrogramView.SCALE_LOG.equals(state.scale)
                && AtomSpectraSpectrogramView.SCALE_LOG.equals(prefs.getString(CONF_SPG_SCALE, null))
                && Math.abs(plot().colorLow() - 65) < .001 && Math.abs(plot().colorHigh() - 80) < .001);

        AtomicReference<int[]> palette = new AtomicReference<>();
        screen.onActivity(a -> {
            int[] colors = plot().paletteColors().clone();
            assertTrue("palette endpoints must be distinct", colors[0] != colors[colors.length - 1]);
            palette.set(colors);
        });
        assertSaturatedRowPixels("log lower saturation before rotation", 50, palette.get(), 65, 80, true);
        assertSaturatedRowPixels("log upper saturation before rotation", 90, palette.get(), 65, 80, false);

        rotate();
        waitFor("log scale, palette and saturation bounds after rotation", () -> activity.hasWindowFocus()
                && plot().getSnapshot() != null && plot().getSnapshot().source == data.archive()
                && plot().getSnapshot().rowCount() > 90
                && plot().probeY(50) > 0 && plot().probeY(90) > 0
                && !state.autoRange
                && AtomSpectraSpectrogramView.SCALE_LOG.equals(state.scale)
                && AtomSpectraSpectrogramView.SCALE_LOG.equals(prefs.getString(CONF_SPG_SCALE, null))
                && Math.abs(plot().colorLow() - 65) < .001 && Math.abs(plot().colorHigh() - 80) < .001);
        screen.onActivity(a -> assertArrayEquals("palette retained across rotation", palette.get(),
                plot().paletteColors()));
        assertSaturatedRowPixels("log lower saturation after rotation", 50, palette.get(), 65, 80, true);
        assertSaturatedRowPixels("log upper saturation after rotation", 90, palette.get(), 65, 80, false);
    }

    @Test public void sqrtScaleFromRealMenuSurvivesRotationAndChangesRenderedRow() throws Exception {
        open("First");
        button(R.id.spgScaleInfo);
        input("0", "100");
        label(R.string.water_done);
        waitFor("fixed color range for scale comparison", () -> activity.hasWindowFocus()
                && !state.autoRange && plot().colorLow() == 0 && plot().colorHigh() == 100);

        AtomicReference<int[]> palette = new AtomicReference<>();
        screen.onActivity(a -> palette.set(plot().paletteColors().clone()));
        int linear = expectedSpectrogramColor(palette.get(), 51, 0, 100,
                AtomSpectraSpectrogramView.SCALE_LIN);
        int sqrt = expectedSpectrogramColor(palette.get(), 51, 0, 100,
                AtomSpectraSpectrogramView.SCALE_SQRT);
        assertNotEquals("sqrt and linear must differ at the sampled intensity", linear, sqrt);

        chooseScaleThroughMenu(R.string.smenu_linear, AtomSpectraSpectrogramView.SCALE_LIN);
        assertRenderedRowColor("linear scale from real menu", 50, palette.get(), AtomSpectraSpectrogramView.SCALE_LIN);
        chooseScaleThroughMenu(R.string.smenu_sqrt, AtomSpectraSpectrogramView.SCALE_SQRT);
        assertRenderedRowColor("square-root scale from real menu", 50, palette.get(), AtomSpectraSpectrogramView.SCALE_SQRT);

        rotate();
        waitFor("square-root scale and page after rotation", () -> activity.hasWindowFocus()
                && plot().getSnapshot() != null && plot().getSnapshot().source == data.archive()
                && plot().getSnapshot().rowCount() > 50 && plot().probeY(50) > 0
                && AtomSpectraSpectrogramView.SCALE_SQRT.equals(state.scale)
                && AtomSpectraSpectrogramView.SCALE_SQRT.equals(prefs.getString(CONF_SPG_SCALE, null)));
        screen.onActivity(a -> assertArrayEquals("palette retained across rotation", palette.get(),
                plot().paletteColors()));
        assertRenderedRowColor("square-root scale after rotation", 50, palette.get(), AtomSpectraSpectrogramView.SCALE_SQRT);

        int log = expectedSpectrogramColor(palette.get(), 51, 0, 100,
                AtomSpectraSpectrogramView.SCALE_LOG);
        assertNotEquals("log and sqrt must differ at the sampled intensity", sqrt, log);
        chooseScaleThroughMenu(R.string.smenu_log, AtomSpectraSpectrogramView.SCALE_LOG);
        assertRenderedRowColor("log scale from real menu after rotation", 50, palette.get(), AtomSpectraSpectrogramView.SCALE_LOG);
    }

    @Test public void unsupportedScaleDoubleTapFallsBackToSquareRootAndRepaintsRow() throws Exception {
        open("First");
        button(R.id.spgScaleInfo);
        input("0", "100");
        label(R.string.water_done);
        waitFor("fixed color range for fallback comparison", () -> activity.hasWindowFocus()
                && !state.autoRange && plot().colorLow() == 0 && plot().colorHigh() == 100);
        AtomicReference<int[]> palette = new AtomicReference<>();
        screen.onActivity(a -> palette.set(plot().paletteColors().clone()));
        int linear = expectedSpectrogramColor(palette.get(), 51, 0, 100,
                AtomSpectraSpectrogramView.SCALE_LIN);
        int sqrt = expectedSpectrogramColor(palette.get(), 51, 0, 100,
                AtomSpectraSpectrogramView.SCALE_SQRT);
        chooseScaleThroughMenu(R.string.smenu_linear, AtomSpectraSpectrogramView.SCALE_LIN);
        assertRenderedRowColor("linear before defensive fallback", 50, palette.get(), AtomSpectraSpectrogramView.SCALE_LIN);

        screen.onActivity(a -> {
            // The public in-memory field can carry a stale value outside the three menu choices.
            state.scale = "legacy-scale";
            long t = SystemClock.uptimeMillis();
            for (int step = 0; step < 4; step++) {
                MotionEvent event = MotionEvent.obtain(t + (step / 2) * 90L, t + step * 45L,
                        step % 2 == 0 ? MotionEvent.ACTION_DOWN : MotionEvent.ACTION_UP,
                        plot().getWidth() * .45f, plot().probeY(24), 0);
                try { plot().dispatchTouchEvent(event); } finally { event.recycle(); }
            }
            assertEquals(AtomSpectraSpectrogramView.SCALE_SQRT, state.scale);
            assertEquals(AtomSpectraSpectrogramView.SCALE_SQRT, prefs.getString(CONF_SPG_SCALE, null));
        });
        waitFor("fallback scale after double tap", () -> activity.hasWindowFocus()
                && AtomSpectraSpectrogramView.SCALE_SQRT.equals(state.scale)
                && AtomSpectraSpectrogramView.SCALE_SQRT.equals(prefs.getString(CONF_SPG_SCALE, null)));
        assertRenderedRowColor("defensive fallback to square-root scale", 50, palette.get(), AtomSpectraSpectrogramView.SCALE_SQRT);

        recreate();
        waitFor("fallback scale after recreation", () -> activity.hasWindowFocus()
                && plot().getSnapshot() != null && plot().probeY(50) > 0
                && AtomSpectraSpectrogramView.SCALE_SQRT.equals(state.scale)
                && AtomSpectraSpectrogramView.SCALE_SQRT.equals(prefs.getString(CONF_SPG_SCALE, null)));
        assertRenderedRowColor("defensive fallback after recreation", 50, palette.get(), AtomSpectraSpectrogramView.SCALE_SQRT);
    }


    @Test public void queuedExportClickDuringPendingPreviewIsIgnoredUntilExactSumFinishes() throws Exception {
        open("First");
        option(R.id.action_spectrogram_spectrum_bin);
        fields(1, edits -> edits.get(0).setText("3"));
        label(android.R.string.ok);
        waitFor("grouped page", () -> plot().getSnapshot().stride() == 3 && activity.hasWindowFocus());
        java.lang.reflect.Field field = AtomSpectraSpectrogram.class.getDeclaredField("rangePreview");
        field.setAccessible(true);
        SpectrogramSelectionPreview preview = (SpectrogramSelectionPreview) field.get(activity);
        CountDownLatch release = new CountDownLatch(1);
        java.util.concurrent.Future<?> gate = preview.worker.submit(() -> {
            assertTrue(release.await(30, TimeUnit.SECONDS));
            return null;
        });
        try {
            submitInterval(false, "10:00:40", "10:00:50");
            waitFor("pending exact sum", () -> state.fgSelected && state.previewVisible
                    && plot().sliceFirst() == 40 && plot().sliceLast() == 49
                    && preview.loading() && activity.hasWindowFocus()
                    && !activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
            screen.onActivity(a -> {
                View export = a.findViewById(R.id.buttonExportSpectrum);
                assertTrue(preview.loading());
                assertFalse(export.isEnabled());
                assertTrue(export.performClick());
            });
            test.waitForIdleSync();
            screen.onActivity(a -> {
                assertTrue("save dialog opened while preview was loading", a.hasWindowFocus());
                assertFalse("save dialog opened while preview was loading",
                        window().stream().anyMatch(v -> v instanceof EditText));
            });
        } finally {
            release.countDown();
        }
        gate.get(5, TimeUnit.SECONDS);
        waitFor("exact preview ready", () -> !preview.loading() && activity.hasWindowFocus()
                && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        String name = prefix + "AfterPreview";
        button(R.id.buttonExportSpectrum);
        fields(1, edits -> edits.get(0).setText(name));
        label(R.string.spg_save);
        waitFor("selection saved after preview", () -> activity.hasWindowFocus()
                && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        assertFile(name, 40, 50);
    }


    @Test public void incompatiblePairLeavesBackgroundUncheckedAndSavesSignal() throws Exception {
        writeRecording("IncompatiblePair", 0, ROWS, i -> 0L,
                i -> i < 20 ? new double[]{0, 2} : SCALE);
        open("IncompatiblePair");
        select(false, "10:00:30", "10:01:00", 30, 59);
        select(true, "10:00:02", "10:00:07", 2, 6);
        waitFor("incompatible selections cannot combine", () -> {
            AtomSpectraSpectrogramPreviewView preview =
                    activity.findViewById(R.id.viewSpectrogramPreview);
            return preview.isShown() && preview.getHeight() > 0 && !preview.canCombine()
                    && state.fgSelected && state.bgSelected && state.backgroundVisible;
        });
        String name = prefix + "SignalOnlyIncompatible";
        button(R.id.buttonExportSpectrum);
        fields(1, edits -> edits.get(0).setText(name));
        use("unchecked background export", v -> v instanceof CheckBox
                && activity.getString(R.string.spg_save_background)
                        .contentEquals(((TextView) v).getText()), v -> {
            assertFalse(((CheckBox) v).isChecked());
        });
        label(R.string.spg_save);
        waitFor("signal export complete", () -> activity.hasWindowFocus()
                && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        assertFile(name, 30, 60);
        assertNull(folder.findFile(name + "-bg.txt"));
        assertEquals(30, plot().regionEdge(false, true));
        assertEquals(59, plot().regionEdge(false, false));
        assertEquals(2, plot().regionEdge(true, true));
        assertEquals(6, plot().regionEdge(true, false));
    }

    @Test public void incompatiblePairExportsBothSeparateSpectraWhenBackgroundRechecked() throws Exception {
        writeRecording("SeparateGrids", 0, ROWS, i -> 0L,
                i -> i < 20 ? new double[]{0, 2} : SCALE);
        open("SeparateGrids");
        select(false, "10:00:30", "10:01:00", 30, 59);
        select(true, "10:00:02", "10:00:07", 2, 6);
        waitFor("differing grids cannot combine", () -> {
            AtomSpectraSpectrogramPreviewView preview =
                    activity.findViewById(R.id.viewSpectrogramPreview);
            return preview.isShown() && preview.getHeight() > 0 && !preview.canCombine()
                    && state.fgSelected && state.bgSelected && state.backgroundVisible;
        });
        String name = prefix + "SeparateGridPair";
        button(R.id.buttonExportSpectrum);
        fields(1, edits -> edits.get(0).setText(name));
        use("explicit background opt-in", v -> v instanceof CheckBox
                && activity.getString(R.string.spg_save_background)
                        .contentEquals(((TextView) v).getText()), v -> {
            assertFalse(((CheckBox) v).isChecked());
            click(v);
            assertTrue(((CheckBox) v).isChecked());
        });
        label(R.string.spg_save);
        waitFor("pair export complete", () -> activity.hasWindowFocus()
                && activity.findViewById(R.id.buttonExportSpectrum).isEnabled());
        assertFile(name, 30, 60);
        DocumentFile background = folder.findFile(name + "-bg.txt");
        assertNotNull(background);
        SpectrumFileAS reader = new SpectrumFileAS();
        reader.loadSpectrum(background.getUri(), app);
        assertEquals(1, reader.spectrumCount());
        Spectrum bg = reader.getSpectrum(0);
        long[] expected = new long[1024];
        Arrays.fill(expected, 25L);
        expected[0] = 15;
        expected[1023] = 3885;
        assertArrayEquals(expected, bg.getDataArray());
        assertArrayEquals(new double[]{0, 2}, bg.getSpectrumCalibration().getCoeffArray(), 0);
        assertEquals(5, bg.getSpectrumTime(), 1.e-9);
        assertEquals(start + 7000L, bg.getSpectrumDate());
        assertEquals(name + "-bg", bg.getSuffix());
    }
}
