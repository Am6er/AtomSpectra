package org.fe57.atomspectra;

import android.app.Instrumentation;
import android.content.Context;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inspector.WindowInspector;
import android.widget.TextView;

import androidx.test.core.app.ActivityScenario;
import androidx.test.filters.SdkSuppress;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import java.io.File;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

public class SpectrogramEventsTest {
    private final Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
    private final Context app = instrumentation.getTargetContext();

    private SpectrogramArchive recording(File file, CancellationToken token) throws Exception {
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 5)) {
            for (int i = 0; i < 6400; i++)
                writer.write(new long[]{10, i == 3333 ? 524 : 0, i / 400, 0, 0}, 1000000);
            writer.complete();
        }
        SpectrogramArchive source = new SpectrogramArchive();
        source.append(new SpectrogramArchive.Part(file, 8, token));
        return source;
    }

    @Test @SdkSuppress(minSdkVersion = 29)
    public void backgroundMenuKeepsSliceOnCancelAndClear() throws Exception {
        File file = new File(app.getCacheDir(), "selection-" + System.nanoTime() + ".aswf");
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        CancellationToken token = new CancellationToken();
        model.clear();
        try {
            SpectrogramArchive source = recording(file, token);
            model.replace(source.window(0, 1000, token, p -> {}), source, 0);
            SpectrogramUIViewState s = SpectrogramUIViewState.instance;
            s.onNewRecording(source.id);
            s.fitTime = false;
            s.setSbin(1, PrefHelper.getASSharedPreferences(app));
            s.setBackgroundVisible(true, PrefHelper.getASSharedPreferences(app));
            AtomSpectraSpectrogramData.Snapshot page = model.takeSnapshot();
            s.setSelection(page.project(20), page.project(40), page.project(100), page.project(125));
            s.selectRegion(true);
            s.selectRegion(false);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                AtomicReference<Context> ui = new AtomicReference<>();
                screen.onActivity(a -> {
                    ui.set(a);
                    a.findViewById(R.id.spgBackground).performClick();
                });
                click(ui.get().getString(R.string.water_draw));
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertTrue(plot.sliceArmed() && plot.pickingBackground());
                    a.findViewById(R.id.spgBackground).performClick();
                    assertFalse(plot.sliceArmed());
                    assertEquals(20, page.globalRow(s.bgLeftBound));
                    assertEquals(40, page.globalRow(s.bgRightBound));
                    a.findViewById(R.id.spgBackground).performClick();
                });
                click(ui.get().getString(R.string.spg_clear_bg));
                screen.onActivity(a -> {
                    assertFalse(s.bgSelected);
                    assertTrue(s.fgSelected);
                    assertEquals(100, page.globalRow(s.fgLeftBound));
                    assertEquals(125, page.globalRow(s.fgRightBound));
                });
            }
        } finally {
            model.clear();
            file.delete();
        }
    }

    @Test @SdkSuppress(minSdkVersion = 29)
    public void backgroundMenuRestoresHiddenRegionCopiesSignalAndLimitsDefaultToFirstPart() throws Exception {
        File[] files = new File[2];
        CancellationToken token = new CancellationToken();
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState s = SpectrogramUIViewState.instance;
        android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        boolean previous = s.backgroundVisible;
        model.clear();
        try {
            SpectrogramArchive archive = new SpectrogramArchive();
            for (int i = 0; i < 2; i++) {
                files[i] = new File(app.getCacheDir(), "bg-menu-" + System.nanoTime() + ".aswf");
                try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(files[i].getPath(), 3)) {
                    for (int j = 0; j < (i == 0 ? 6 : 194); j++) writer.write(new long[]{j, 1, 2}, 1000000);
                    writer.complete();
                }
                archive.append(new SpectrogramArchive.Part(files[i], 8, token));
            }
            model.replace(archive.window(0, 200, token, p -> {}), archive, 0);
            s.onNewRecording(archive.id);
            s.fitTime = false;
            s.setSbin(1, prefs);
            s.setBackgroundVisible(false, prefs);
            AtomSpectraSpectrogramData.Snapshot page = model.takeSnapshot();
            s.setSelection(page.project(2), page.project(4), page.project(50), page.project(75));
            s.selectRegion(true);
            s.selectRegion(false);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                AtomicReference<Context> ui = new AtomicReference<>();
                screen.onActivity(a -> {
                    ui.set(a);
                    assertFalse(s.backgroundVisible);
                    a.display.regionOptions(true);
                });
                click(ui.get().getString(R.string.background_show));
                screen.onActivity(a -> {
                    assertTrue(s.backgroundVisible);
                    assertEquals(2, page.globalRow(s.bgLeftBound));
                    assertEquals(4, page.globalRow(s.bgRightBound));
                    a.display.regionOptions(true);
                });
                click(ui.get().getString(R.string.event_bg_use));
                screen.onActivity(a -> {
                    assertEquals(50, page.globalRow(s.bgLeftBound));
                    assertEquals(75, page.globalRow(s.bgRightBound));
                    a.display.regionOptions(true);
                });
                screen.recreate();
                click(ui.get().getString(R.string.event_bg_default));
                screen.onActivity(a -> {
                    assertEquals(0, page.globalRow(s.bgLeftBound));
                    assertEquals(5, page.globalRow(s.bgRightBound));
                    assertEquals(50, page.globalRow(s.fgLeftBound));
                    assertEquals(75, page.globalRow(s.fgRightBound));
                    a.display.regionOptions(false);
                });
                click(ui.get().getString(R.string.spg_slice_clear));
                screen.onActivity(a -> {
                    assertFalse(s.fgSelected);
                    assertTrue(s.bgSelected && s.backgroundVisible);
                    assertEquals(5, page.globalRow(s.bgRightBound));
                });
            }
        } finally {
            token.cancel();
            s.setBackgroundVisible(previous, prefs);
            model.clear();
            for (File file : files) if (file != null) file.delete();
        }
    }

    @SdkSuppress(minSdkVersion = 29)
    @Test public void searchSensitivityReflowsAndKeepsTheSelectionWhenSpaceChanges() throws Exception {
        File file = new File(app.getCacheDir(), "search-width-" + System.nanoTime() + ".aswf");
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        model.clear();
        try {
            CancellationToken token = new CancellationToken();
            SpectrogramArchive source = recording(file, token);
            model.replace(source.window(0, 100, token, p -> {}), source, 0);
            SpectrogramUIViewState.instance.onNewRecording(source.id);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                for (int pass = 0; pass < 3; pass++) {
                    int index = pass;
                    AtomicReference<SpectrogramSearchDialog> dialog = new AtomicReference<>();
                    screen.onActivity(a -> {
                        SpectrogramSearchDialog options = new SpectrogramSearchDialog(a, source, null);
                        dialog.set(options);
                        // Vary the two inputs to the synchronous layout decision only.
                        // Restore the activity configuration before yielding the main thread.
                        android.content.res.Configuration config = a.getResources().getConfiguration();
                        int width = config.screenWidthDp;
                        float font = config.fontScale;
                        try {
                            config.screenWidthDp = index == 0 ? 359 : 360;
                            config.fontScale = index == 1 ? 1.2f : 1.1f;
                            options.show();
                        } finally {
                            config.screenWidthDp = width;
                            config.fontScale = font;
                        }
                    });
                    instrumentation.waitForIdleSync();
                    screen.onActivity(a -> {
                        try {
                            for (View root : WindowInspector.getGlobalWindowViews()) {
                                android.widget.RadioGroup group = root.findViewById(R.id.searchSensitivity);
                                if (group == null) continue;
                                assertEquals(3, group.getChildCount());
                                assertEquals(index == 2 ? android.widget.LinearLayout.HORIZONTAL
                                        : android.widget.LinearLayout.VERTICAL, group.getOrientation());
                                assertEquals(index == 0 ? R.id.searchMedium : R.id.searchHigh,
                                        group.getCheckedRadioButtonId());
                                if (index != 2) {
                                    for (int i = 0; i < 3; i++) {
                                        View choice = group.getChildAt(i);
                                        assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, choice.getLayoutParams().width);
                                        assertTrue(choice.getHeight() > 0);
                                        if (i > 0) assertTrue(choice.getTop() >= group.getChildAt(i - 1).getBottom());
                                    }
                                }
                                group.findViewById(R.id.searchHigh).performClick();
                                assertEquals(R.id.searchHigh, group.getCheckedRadioButtonId());
                                if (index == 2) {
                                    android.widget.CheckBox bursts = root.findViewById(R.id.searchBursts);
                                    android.widget.CheckBox growth = root.findViewById(R.id.searchGrowth);
                                    View run = find(root, a.getString(R.string.search_start));
                                    assertNotNull(run);
                                    bursts.setChecked(false);
                                    growth.setChecked(false);
                                    assertFalse(run.isEnabled());
                                    assertEquals(.4f, run.getAlpha(), .001f);
                                    bursts.performClick();
                                    assertTrue(run.isEnabled());
                                    assertEquals(1, run.getAlpha(), .001f);
                                }
                                return;
                            }
                            fail("Missing sensitivity options");
                        } finally { dialog.get().close(false); }
                    });
                }
            }
        } finally {
            model.clear();
            if (file.exists()) assertTrue(file.delete());
        }
    }

    @Test public void gapAtStartOfRangeUsesPrecedingFileAndMixedReferenceIsDiscarded() throws Exception {
        File[] files = new File[2];
        CancellationToken token = new CancellationToken();
        try {
            SpectrogramArchive archive = new SpectrogramArchive();
            for (int i = 0; i < 2; i++) {
                files[i] = new File(app.getCacheDir(), "gap-analysis-" + System.nanoTime() + ".aswf");
                try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(files[i].getPath(), 3 + i)) {
                    for (int j = 0; j < 5; j++) {
                        long millis = 1700000000000L + (i * 65L + j) * 1000;
                        writer.write(aswf8.Spectrum.of(millis * 10000, 1000000, i + 1, j, 0,
                                i == 0 ? new long[]{1, 2, 3} : new long[]{1, 2, 3, 4}, null, null));
                    }
                    writer.complete();
                }
                archive.append(new SpectrogramArchive.Part(files[i], 8, token));
            }
            SpectrogramEventFrame.Interval first = new SpectrogramEventFrame.Interval(5, 5, 0, 0);
            SpectrogramEventFrame.Interval both = new SpectrogramEventFrame.Interval(0, 9, 0, 0);
            assertEquals(60000, SpectrogramEventAnalysis.gapDuration(archive, first, token));
            assertEquals(60000, SpectrogramEventAnalysis.gapDuration(archive, both, token));
            assertEquals(0, SpectrogramEventAnalysis.gapDuration(archive,
                    new SpectrogramEventFrame.Interval(6, 9, 0, 0), token));
            SpectrogramEventAnalysis result = new SpectrogramEventAnalysis(archive, both, first, token);
            assertFalse(result.compatible());
            assertNull(result.background.counts);
            assertArrayEquals(new long[]{1, 2, 3, 4}, result.signal.counts);
            assertThrows(SpectrogramRangeExporter.IncompatibleScale.class,
                    () -> new SpectrogramEventAnalysis(archive, null, both, token));
            token.cancel();
            assertThrows(java.io.InterruptedIOException.class,
                    () -> SpectrogramEventAnalysis.gapDuration(archive, both, token));
        } finally {
            for (File file : files) if (file != null) file.delete();
        }
    }

    @Test public void singleRowSpikeAndGradualGrowthSurviveAggregation() throws Exception {
        File file = new File(app.getCacheDir(), "events-" + System.nanoTime() + ".aswf");
        CancellationToken token = new CancellationToken();
        try {
            SpectrogramArchive source = recording(file, token);
            SpectrogramEventFrame f = SpectrogramEventFrame.load(app, source, 0, 6400, 160, true, token, p -> {});
            assertEquals(3333, f.lines[f.peakIndex].row);
            assertEquals(542, f.lines[f.peakIndex].max, 0);
            assertEquals(524, f.lines[f.peakIndex].peaks[51], 0);
            assertEquals(6399, f.interval(0, f.lines.length-1).last);
            SpectrogramEventFrame.Reference ref = new SpectrogramEventFrame.Reference(f, 0, 9);
            assertEquals(15, f.value(f.lines.length-1, 102, ref), 0);
            SpectrogramEventFrame zoom = SpectrogramEventFrame.load(app, source, 3301, 3366, 160, false, token, p -> {});
            assertEquals(65, zoom.lines.length);
            assertEquals(32, zoom.peakIndex);
            // Both bounds split cached blocks. Exclude the spike just past the right edge.
            SpectrogramEventFrame cut = SpectrogramEventFrame.load(app, source, 2901, 3333, 160, false, token, p -> {});
            assertEquals(2901, cut.first);
            assertEquals(3333, cut.stop);
            assertEquals(18, cut.lines[cut.peakIndex].max, 0);
            double duration = 0;
            for (SpectrogramEventFrame.Line line : cut.lines) duration += line.seconds;
            assertEquals(432, duration, 0);
            SpectrogramEventAnalysis detail = new SpectrogramEventAnalysis(source, ref.range, zoom.interval(32,32), token);
            assertTrue(detail.compatible());
            assertEquals(400, detail.background.micros/1000000);
            assertEquals(524, SpectrogramEventAnalysis.rates(detail.signal)[1], 0);
            assertEquals(0, SpectrogramEventAnalysis.rates(detail.background)[1], 0);
            token.cancel();
            try { SpectrogramEventFrame.load(app, source, 0, 6400, 160, true, token, p -> {}); fail(); }
            catch (java.io.InterruptedIOException expected) { }
        } finally { file.delete(); }
    }

    @Test public void peakAndSignedDifferenceOnMainGrid() throws Exception {
        File file = new File(app.getCacheDir(), "main-max-" + System.nanoTime() + ".aswf");
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        try {
            CancellationToken token = new CancellationToken();
            SpectrogramArchive source = recording(file, token);
            AtomSpectraSpectrogramData.Snapshot page = SpectrogramBins.window(source, 0, 6400, 16, token, p -> {}).takeSnapshot();
            state.switchProjection(SpectrogramProjection.PEAKS);
            SpectrogramFrame peaks = page.frame(1, 16);
            assertEquals(524, peaks.segments.get(0).get(3333/16)[1], 0);
            assertEquals(3333, peaks.traces.get(0).get(3333/16).peakRow);
            assertEquals(542, peaks.traces.get(0).get(3333/16).peak, 0);
            SpectrogramRangeExporter.Sum reference = SpectrogramEventAnalysis.read(source.range(3200, 3215), token, () -> {});
            state.switchProjection(new SpectrogramProjection(1, reference, 3200, 3215));
            SpectrogramFrame diff = page.frame(1, 16);
            assertEquals(-8, diff.segments.get(0).get(0)[2], 0);
            assertEquals(7, diff.segments.get(0).get(399)[2], 0);
            assertEquals(-8, AtomSpectraSpectrogramView.pixelPeak(new float[]{-8, 2}, 0, 1, true), 0);
            state.switchProjection(SpectrogramProjection.ORIGINAL);
            assertEquals(15, page.frame(1, 16).segments.get(0).get(399)[2], 0);
        } finally {
            state.switchProjection(SpectrogramProjection.ORIGINAL);
            file.delete();
        }
    }

    private void fields(View root, java.util.List<android.widget.EditText> result) {
        if (root instanceof android.widget.EditText) result.add((android.widget.EditText) root);
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) fields(group.getChildAt(i), result);
        }
    }

    @Test @SdkSuppress(minSdkVersion = 29)
    public void timeDialogChecksTheActualFieldAndAcceptsMinutes() throws Exception {
        File file = new File(app.getCacheDir(), "clock-" + System.nanoTime() + ".aswf");
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        model.clear();
        try {
            java.util.Calendar day = java.util.Calendar.getInstance();
            day.clear();
            day.set(2026, 11, 25, 22, 39, 0);
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 3)) {
                for (int i = 0; i < 180; i++) {
                    long end = day.getTimeInMillis() + 1000L * (i + 1);
                    writer.write(aswf8.Spectrum.of(end * 10000L, 1000000, 1, i, 0,
                            new long[]{1, 2, 0}, null, java.util.Collections.emptyMap()));
                }
                writer.complete();
            }
            CancellationToken token = new CancellationToken();
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(file, 8, token));
            model.replace(archive.window(0, 180, token, p -> {}), archive, 0);
            SpectrogramUIViewState state = SpectrogramUIViewState.instance;
            state.onNewRecording(archive.id);
            state.fitTime = false;
            state.setSbin(1, PrefHelper.getASSharedPreferences(app));
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                AtomicReference<String> apply = new AtomicReference<>();
                screen.onActivity(a -> {
                    apply.set(a.getString(R.string.water_apply));
                    a.editRegion(false);
                });
                java.util.List<android.widget.EditText> inputs = new java.util.ArrayList<>();
                long deadline = SystemClock.elapsedRealtime() + 5000;
                do {
                    instrumentation.runOnMainSync(() -> {
                        inputs.clear();
                        for (View root : WindowInspector.getGlobalWindowViews()) fields(root, inputs);
                    });
                    if (inputs.size() == 2) break;
                    SystemClock.sleep(30);
                } while (SystemClock.elapsedRealtime() < deadline);
                assertEquals(2, inputs.size());
                instrumentation.runOnMainSync(() -> {
                    inputs.get(0).setText("22:99");
                    inputs.get(1).setText("22:41:15");
                });
                click(apply.get());
                instrumentation.runOnMainSync(() -> {
                    assertNotNull(inputs.get(0).getError());
                    assertNull(inputs.get(1).getError());
                    inputs.get(0).setText("22:40");
                });
                click(apply.get());
                deadline = SystemClock.elapsedRealtime() + 5000;
                do {
                    instrumentation.waitForIdleSync();
                    if (state.fgSelected) break;
                    SystemClock.sleep(30);
                } while (SystemClock.elapsedRealtime() < deadline);
                screen.onActivity(a -> {
                    assertTrue(state.fgSelected);
                    assertEquals(60, model.takeSnapshot().globalRow(state.fgLeftBound));
                    assertEquals(134, model.takeSnapshot().globalRow(state.fgRightBound));
                });
            }
        } finally {
            model.clear();
            file.delete();
        }
    }

    @Test @SdkSuppress(minSdkVersion = 29)
    public void unsupportedHistoricalWindowExplainsRowFallbackAndKeepsSelections() throws Exception {
        File file = new File(app.getCacheDir(), "history-fallback-" + System.nanoTime() + ".aswf");
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String sbinKey = Constants.CONFIG.CONF_SPG_SBIN;
        int previousSbin = state.sbin;
        int storedSbin = prefs.getInt(sbinKey, Integer.MIN_VALUE);
        boolean previousBackground = state.backgroundVisible;
        model.clear();
        try {
            CancellationToken token = new CancellationToken();
            long base = 1700000000000L;
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 3)) {
                for (int i = 0; i < 90; i++) {
                    long millis = base + (90 - i) * 1000L;
                    writer.write(aswf8.Spectrum.of(millis * 10000L, 1000000, 1, i, 0,
                            new long[]{1, 2, 3}, null, null));
                }
                writer.complete();
            }
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(file, 8, token));
            assertFalse(SpectrogramIntervals.hasOrderedTimes(archive));
            model.replace(archive.window(10, 60, token, p -> {}), archive, 10);
            state.onNewRecording(archive.id);
            state.fitTime = false;
            state.setSbin(1, prefs);
            state.setBackgroundVisible(true, prefs);
            AtomSpectraSpectrogramData.Snapshot page = model.takeSnapshot();
            state.setSelection(page.project(20), page.project(30), page.project(40), page.project(50));
            state.selectRegion(true);
            state.selectRegion(false);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                AtomicReference<Context> localized = new AtomicReference<>();
                screen.onActivity(a -> {
                    localized.set(a);
                    a.viewTime();
                });
                Context ui = localized.get();
                String fallback = ui.getString(R.string.water_date_missing) + " 1\u2013" + archive.total;
                click(fallback);
                java.util.List<android.widget.EditText> inputs = new java.util.ArrayList<>();
                screen.onActivity(a -> {
                    View root = topWindow();
                    View note = findText(root, fallback);
                    assertNotNull(note);
                    assertEquals(fallback, ((TextView) note).getText().toString());
                    fields(root, inputs);
                    assertEquals(2, inputs.size());
                    for (android.widget.EditText input : inputs) {
                        String text = input.getText().toString();
                        assertTrue(text, text.matches("[1-9]\\d*"));
                        long row = Long.parseLong(text);
                        assertTrue(text, row >= page.firstRow() + 1 && row <= page.firstRow() + page.rowCount());
                    }
                });
                click(ui.getString(android.R.string.cancel));
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    assertTrue(state.fgSelected && state.bgSelected);
                    assertEquals(20, page.globalRow(state.bgLeftBound));
                    assertEquals(30, page.globalRow(state.bgRightBound));
                    assertEquals(40, page.globalRow(state.fgLeftBound));
                    assertEquals(50, page.globalRow(state.fgRightBound));
                    a.editRegion(true);
                });
                click(fallback);
                inputs.clear();
                screen.onActivity(a -> {
                    View root = topWindow();
                    View note = findText(root, fallback);
                    assertNotNull(note);
                    assertEquals(fallback, ((TextView) note).getText().toString());
                    fields(root, inputs);
                    assertEquals(2, inputs.size());
                    assertEquals("21", inputs.get(0).getText().toString());
                    assertEquals("31", inputs.get(1).getText().toString());
                    inputs.get(1).setText("100");
                });
                click(ui.getString(R.string.water_apply));
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    assertNull(inputs.get(0).getError());
                    assertNotNull(inputs.get(1).getError());
                    assertEquals(fallback, inputs.get(1).getError().toString());
                    assertTrue(state.fgSelected && state.bgSelected);
                    assertEquals(20, page.globalRow(state.bgLeftBound));
                    assertEquals(30, page.globalRow(state.bgRightBound));
                    assertEquals(40, page.globalRow(state.fgLeftBound));
                    assertEquals(50, page.globalRow(state.fgRightBound));
                });
                click(ui.getString(android.R.string.cancel));
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    assertTrue(state.fgSelected && state.bgSelected);
                    assertEquals(20, page.globalRow(state.bgLeftBound));
                    assertEquals(30, page.globalRow(state.bgRightBound));
                    assertEquals(40, page.globalRow(state.fgLeftBound));
                    assertEquals(50, page.globalRow(state.fgRightBound));
                });
            }
        } finally {
            state.sbin = previousSbin;
            if (storedSbin == Integer.MIN_VALUE) prefs.edit().remove(sbinKey).apply();
            else prefs.edit().putInt(sbinKey, storedSbin).apply();
            state.setBackgroundVisible(previousBackground, prefs);
            state.clearSelection();
            model.clear();
            if (file.exists()) assertTrue(file.delete());
        }
    }
    private View find(View view, String label) {
        if (view instanceof TextView && ((TextView) view).getText().toString().startsWith(label)
                && view.isEnabled() && view.isShown() && view.getWidth() > 0) return view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View result = find(group.getChildAt(i), label);
                if (result != null) return result;
            }
            // In landscape the last palette entries are outside the dialog's visible list.
            if (group instanceof android.widget.ListView) {
                android.widget.ListView list = (android.widget.ListView) group;
                for (int i = 0; i < list.getCount(); i++) {
                    if (label.equals(list.getItemAtPosition(i))) {
                        list.setSelection(i);
                        break;
                    }
                }
            }
        }
        return null;
    }

    @android.annotation.TargetApi(29)
    private void click(String label) {
        AtomicReference<View> button = new AtomicReference<>();
        long end = SystemClock.elapsedRealtime() + 10000;
        while (button.get() == null && SystemClock.elapsedRealtime() < end) {
            instrumentation.runOnMainSync(() -> {
                java.util.List<View> windows = WindowInspector.getGlobalWindowViews();
                for (int i = windows.size()-1; i >= 0; i--) {
                    View v = find(windows.get(i), label);
                    if (v != null) {
                        button.set(v);
                        while (!v.isClickable() && v.getParent() instanceof View) {
                            if (v.getParent() instanceof android.widget.ListView) {
                                android.widget.ListView list = (android.widget.ListView) v.getParent();
                                int position = list.getPositionForView(v);
                                list.performItemClick(v, position, list.getItemIdAtPosition(position));
                                return;
                            }
                            v = (View) v.getParent();
                        }
                        v.performClick();
                        break;
                    }
                }
            });
            instrumentation.waitForIdleSync();
            if (button.get() == null) SystemClock.sleep(50);
        }
        assertNotNull(label, button.get());
    }

    private SpectrogramTrendView trend(View view) {
        if (view instanceof SpectrogramTrendView) return (SpectrogramTrendView) view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                SpectrogramTrendView chart = trend(group.getChildAt(i));
                if (chart != null) return chart;
            }
        }
        return null;
    }

    @android.annotation.TargetApi(29)
    private void selectTrendPoint(boolean restored) {
        instrumentation.waitForIdleSync();
        instrumentation.runOnMainSync(() -> {
            for (View root : WindowInspector.getGlobalWindowViews()) {
                SpectrogramTrendView chart = trend(root);
                if (chart == null || !chart.isShown()) continue;
                if (restored) {
                    assertEquals(1, chart.selected());
                    return;
                }
                long t = SystemClock.uptimeMillis();
                for (int i = 0; i < 3; i++) {
                    int action = i == 0 ? MotionEvent.ACTION_DOWN :
                            i == 1 ? MotionEvent.ACTION_MOVE : MotionEvent.ACTION_UP;
                    MotionEvent e = MotionEvent.obtain(t, t + 25 * i, action,
                            i == 0 ? chart.getWidth() - 1 : 0, chart.getHeight() / 2f, 0);
                    try { assertTrue(chart.dispatchTouchEvent(e)); } finally { e.recycle(); }
                    if (i == 0) assertTrue(chart.selected() > 0);
                }
                assertEquals(0, chart.selected());
                CharSequence first = chart.getContentDescription();
                int key = android.view.KeyEvent.KEYCODE_DPAD_RIGHT;
                assertTrue(chart.onKeyDown(key, new android.view.KeyEvent(0, key)));
                assertEquals(1, chart.selected());
                assertNotEquals(first, chart.getContentDescription());
                return;
            }
            fail("Missing event trend");
        });
    }

    private View findPlot(View view) {
        if (view instanceof AtomSpectraSpectrogramPreviewView && view.isShown()) return view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View result = findPlot(group.getChildAt(i));
                if (result != null) return result;
            }
        }
        return null;
    }

    static void pinchHorizontally(View plot) {
        long time = SystemClock.uptimeMillis();
        int[] actions = {MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN | 256, MotionEvent.ACTION_MOVE,
                MotionEvent.ACTION_MOVE, MotionEvent.ACTION_POINTER_UP | 256, MotionEvent.ACTION_UP};
        for (int i=0; i<actions.length; i++) {
            MotionEvent.PointerCoords a = new MotionEvent.PointerCoords(), b = new MotionEvent.PointerCoords();
            a.x = plot.getWidth() * (i<2 ? .4f : i==2 ? .3f : .15f);
            b.x = plot.getWidth()-a.x;
            a.y = b.y = plot.getHeight()*.5f;
            MotionEvent.PointerProperties p = new MotionEvent.PointerProperties(), q = new MotionEvent.PointerProperties();
            p.id=0; q.id=1;
            MotionEvent event = MotionEvent.obtain(time,time+i*16,actions[i],i==0 || i==5 ? 1 : 2,
                    new MotionEvent.PointerProperties[]{p,q},new MotionEvent.PointerCoords[]{a,b},
                    0,0,1,1,0,0,android.view.InputDevice.SOURCE_TOUCHSCREEN,0);
            plot.dispatchTouchEvent(event);
            event.recycle();
        }
    }

    @android.annotation.TargetApi(29)
    private void checkComparison(String hint, boolean zoomed, boolean pinch) {
        long end = SystemClock.elapsedRealtime() + 10000;
        AtomicReference<View> plot = new AtomicReference<>();
        while (plot.get() == null && SystemClock.elapsedRealtime() < end) {
            instrumentation.waitForIdleSync();
            instrumentation.runOnMainSync(() -> {
                for (View root : WindowInspector.getGlobalWindowViews()) {
                    if (find(root, hint) == null) continue;
                    View graph = findPlot(root);
                    assertNotNull(graph);
                    AtomSpectraSpectrogramPreviewView curve = (AtomSpectraSpectrogramPreviewView) graph;
                    if (curve.zoomWidth() == 0 || (curve.zoomFirst() >= 0) != zoomed) continue;
                    android.util.DisplayMetrics metrics = graph.getResources().getDisplayMetrics();
                    assertTrue(graph.getWidth() >= metrics.widthPixels * .94f);
                    assertTrue(graph.getHeight() >= metrics.heightPixels * .55f);
                    View panel = root.findViewById(R.id.spgControlPanel);
                    assertTrue(panel.getHeight() <= ((View) panel.getParent()).getHeight());
                    ViewGroup toolbar = (ViewGroup) find(root, hint).getParent();
                    TextView rates = (TextView) toolbar.getChildAt(0);
                    assertTrue(rates.isShown());
                    assertTrue(rates.getText().toString(), rates.getText().toString().matches("(?s).*\\d.*"));
                    assertTrue(rates.getLayout().getLineEnd(rates.getLineCount() - 1) >= rates.length());
                    plot.set(graph);
                    if (pinch) {
                        pinchHorizontally(curve);
                        assertTrue(curve.zoomFirst() > 0);
                        assertTrue(curve.zoomWidth() < 1024);
                    }
                    break;
                }
            });
            if (plot.get() == null) SystemClock.sleep(50);
        }
        assertNotNull(hint, plot.get());
    }

    @SdkSuppress(minSdkVersion = 29)
    @Test public void comparisonFillsScreenAndRetainsZoom() throws Exception {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String previewKey = Constants.CONFIG.CONF_SPG_PREVIEW_VISIBLE;
        String backgroundKey = Constants.CONFIG.CONF_SPG_BACKGROUND_VISIBLE;
        boolean hadPreview = prefs.contains(previewKey), hadBackground = prefs.contains(backgroundKey);
        boolean oldPreview = prefs.getBoolean(previewKey, SpectrogramUIViewState.instance.previewVisible);
        boolean oldBackground = prefs.getBoolean(backgroundKey, SpectrogramUIViewState.instance.backgroundVisible);
        model.clear();
        File file = new File(app.getCacheDir(), "comparison-" + System.nanoTime() + ".aswf");
        try {
            CancellationToken token = new CancellationToken();
            long peakCounts = 0;
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 1024)) {
                long[] counts = new long[1024];
                for (int ch = 0; ch < counts.length; ch++) {
                    counts[ch] = Math.round(120 * Math.exp(-ch / 110.0)
                            + 45 * Math.exp(-Math.pow((ch - 240) / 17., 2))
                            + 20 * Math.exp(-Math.pow((ch - 505) / 12., 2)));
                }
                for (int i = 0; i < 200; i++) writer.write(counts, 100000000);
                for (int ch = 0; ch < counts.length; ch++)
                    counts[ch] += Math.round(62 * Math.exp(-Math.pow((ch - 523) / 13., 2)));
                writer.write(counts, 100000000);
                for (long value : counts) peakCounts += value;
                writer.complete();
            }
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(file, 8, token));
            model.replace(SpectrogramBins.window(archive, 0, 201, 1, token, p -> {}), archive, 0);
            SpectrogramUIViewState state = SpectrogramUIViewState.instance;
            state.onNewRecording(archive.id);
            state.fitTime = false;
            state.setSbin(1, PrefHelper.getASSharedPreferences(app));
            state.setPreviewVisible(true, PrefHelper.getASSharedPreferences(app));
            state.setBackgroundVisible(true, PrefHelper.getASSharedPreferences(app));
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                AtomicReference<Context> localized = new AtomicReference<>();
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    localized.set(a);
                    assertFalse(state.fgSelected || state.bgSelected);
                    View expand = a.findViewById(R.id.spvExpand);
                    assertFalse(expand.isShown());
                    View preview = a.findViewById(R.id.viewSpectrogramPreview);
                    assertTrue(preview.isShown());
                    java.util.List<String> labels = new java.util.ArrayList<>();
                    preview.draw(new android.graphics.Canvas() {
                        @Override public void drawText(String value, float x, float y, android.graphics.Paint paint) {
                            labels.add(value);
                        }
                    });
                    assertTrue(labels.toString(), labels.contains(a.getString(R.string.spg_select_prompt)));
                    a.applyRegion(false, 200, 200);
                    a.applyRegion(true, 0, 100);
                    assertTrue(expand.isShown());
                    assertTrue(expand.performClick());
                });
                Context ui = localized.get();
                String fit = ui.getString(R.string.spv_fit);
                checkComparison(fit, false, true);
                instrumentation.runOnMainSync(() -> {
                    java.util.List<View> windows = WindowInspector.getGlobalWindowViews();
                    View both = find(windows.get(windows.size() - 1), ui.getString(R.string.spv_both));
                    assertNotNull(both);
                    if (((TextView) both).getText().toString().contains("▾")) both.performClick();
                });
                click(ui.getString(R.string.spv_difference));
                checkComparison(fit, true, false);
                screen.recreate();
                checkComparison(fit, true, false);
                click(fit);
                checkComparison(fit, false, false);
                instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertEquals(200, plot.sliceFirst());
                    assertEquals(200, plot.sliceLast());
                    assertTrue(state.bgSelected && state.backgroundVisible && state.previewVisible);
                    assertEquals(0, plot.getSnapshot().globalRow(state.bgLeftBound));
                    assertTrue(plot.getSnapshot().globalRow(state.bgRightBound) < 200);
                    SpectrogramComparison modes = a.findViewById(R.id.spgComparison);
                    assertTrue(modes.isShown());
                    assertTrue(modes.button(SpectrogramComparison.Mode.DIFFERENCE).isSelected());
                    modes.button(SpectrogramComparison.Mode.SLICE).performClick();
                    assertEquals(SpectrogramComparison.Mode.SLICE, state.comparison);
                    modes.button(SpectrogramComparison.Mode.OVERLAY).performClick();
                    assertEquals(SpectrogramComparison.Mode.OVERLAY, state.comparison);
                });
            }
        } finally {
            SpectrogramUIViewState.instance.setPreviewVisible(oldPreview, prefs);
            SpectrogramUIViewState.instance.setBackgroundVisible(oldBackground, prefs);
            if (!hadPreview) prefs.edit().remove(previewKey).commit();
            if (!hadBackground) prefs.edit().remove(backgroundKey).commit();
            model.clear();
            file.delete();
        }
    }

    @SdkSuppress(minSdkVersion = 29)
    @Test public void searchOnlyOnCommandAndKeepSelectedScopeAcrossRotation() throws Exception {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        model.clear();
        File file = new File(app.getCacheDir(), "search-ui-" + System.nanoTime() + ".aswf");
        try {
            CancellationToken token = new CancellationToken();
            SpectrogramArchive archive = recording(file, token);
            model.replace(SpectrogramBins.window(archive, 0, 6400, 16, token, p -> {}), archive, 0);
            SpectrogramUIViewState state = SpectrogramUIViewState.instance;
            state.onNewRecording(archive.id);
            state.setSbin(16, PrefHelper.getASSharedPreferences(app));
            state.selectRegion(false);
            state.fgLeftBound = model.takeSnapshot().project(3300);
            state.fgRightBound = model.takeSnapshot().project(3399);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                AtomicReference<Context> localized = new AtomicReference<>();
                screen.onActivity(a -> {
                    localized.set(a);
                    assertNull(archive.search);
                    a.findViewById(R.id.spgSearch).performClick();
                });
                Context ui = localized.get();
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    for (View root : WindowInspector.getGlobalWindowViews()) {
                        View gap = root.findViewById(R.id.searchGap);
                        if (gap != null) {
                            gap.performClick();
                            return;
                        }
                    }
                    fail("Missing event grouping controls");
                });
                click(ui.getString(R.string.search_gap_custom));
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    for (View root : WindowInspector.getGlobalWindowViews()) {
                        View input = find(root, "120");
                        if (input instanceof android.widget.EditText) {
                            ((android.widget.EditText) input).setText("127");
                            return;
                        }
                    }
                    fail("Missing custom interval");
                });
                screen.recreate();
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    for (View root : WindowInspector.getGlobalWindowViews())
                        if (find(root, "127") instanceof android.widget.EditText) return;
                    fail("Lost custom interval");
                });
                screen.onActivity(a -> {
                    for (View root : WindowInspector.getGlobalWindowViews()) {
                        View v = find(root, "127");
                        if (v instanceof android.widget.EditText) ((android.widget.EditText) v).setText("0");
                    }
                });
                click(ui.getString(android.R.string.ok));
                screen.onActivity(a -> {
                    for (View root : WindowInspector.getGlobalWindowViews()) {
                        View v = find(root, "0");
                        if (v instanceof android.widget.EditText) {
                            assertNotNull(((android.widget.EditText) v).getError());
                            ((android.widget.EditText) v).setText("127");
                            return;
                        }
                    }
                    fail("Missing error for zero interval");
                });
                click(ui.getString(android.R.string.ok));
                String scope = ui.getString(R.string.search_slice, 3301, 3400);
                click(scope);
                screen.recreate();
                click(ui.getString(R.string.search_start));
                click(ui.getString(R.string.event_open));
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertEquals(3333, plot.sliceFirst());
                    assertEquals(3333, plot.sliceLast());
                    a.findViewById(R.id.spgSearch).performClick();
                });
                click(scope);
                click(ui.getString(R.string.search_edit));
            }
        } finally {
            model.clear();
            file.delete();
        }
    }

    @SdkSuppress(minSdkVersion = 29)
    @Test public void positiveSearchNavigatesBetweenDataEdgesAndSurvivesRotation() throws Exception {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String binKey = Constants.CONFIG.CONF_SPG_SBIN;
        int previous = state.sbin;
        int stored = prefs.getInt(binKey, -1);
        File file = new File(app.getCacheDir(), "search-edges-" + System.nanoTime() + ".aswf");
        model.clear();
        try {
            final int rows = 600;
            final long lastRow = rows - 1;
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 1)) {
                for (int i = 0; i < rows; i++) {
                    writer.write(new long[]{i == 0 ? 900 : i == lastRow ? 400 : 10}, 1000000);
                }
                writer.complete();
            }
            CancellationToken token = new CancellationToken();
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(file, 8, token));
            assertEquals(rows, archive.total);
            model.replace(SpectrogramBins.window(archive, 0, rows, 1, token, p -> {}), archive, 0);
            state.onNewRecording(archive.id);
            state.setSbin(1, prefs);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                AtomicReference<Context> localized = new AtomicReference<>();
                screen.onActivity(a -> {
                    localized.set(a);
                    a.findViewById(R.id.spgSearch).performClick();
                });
                Context ui = localized.get();
                click(ui.getString(R.string.search_start));
                click(ui.getString(R.string.event_open));
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> assertEventNavigation(ui, a, 0, 1, 2, false, true));
                screen.onActivity(a -> a.findViewById(R.id.eventNext).performClick());
                screen.onActivity(a -> assertEventNavigation(ui, a, lastRow, 2, 2, true, false));
                screen.recreate();
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> assertEventNavigation(ui, a, lastRow, 2, 2, true, false));
                screen.onActivity(a -> a.findViewById(R.id.eventPrevious).performClick());
                screen.onActivity(a -> assertEventNavigation(ui, a, 0, 1, 2, false, true));
            }
        } finally {
            state.sbin = previous;
            if (stored < 0) prefs.edit().remove(binKey).apply();
            else prefs.edit().putInt(binKey, stored).apply();
            model.clear();
            if (file.exists()) assertTrue(file.delete());
        }
    }

    private void assertEventNavigation(Context ui, AtomSpectraSpectrogram screen, long row,
                                       int index, int count, boolean hasPrevious, boolean hasNext) {
        AtomSpectraSpectrogramView plot = screen.findViewById(R.id.viewSpectrogram);
        assertSame(AtomSpectraSpectrogramData.instance.archive(), plot.getSnapshot().source);
        assertEquals(row, plot.sliceFirst());
        assertEquals(row, plot.sliceLast());
        assertTrue(plot.sliceFirst() >= 0);
        assertTrue(plot.sliceLast() < plot.getSnapshot().source.total);
        View navigator = screen.findViewById(R.id.eventNav);
        assertEquals(View.VISIBLE, navigator.getVisibility());
        assertTrue(navigator.isShown());
        View current = screen.findViewById(R.id.eventCurrent);
        assertEquals(View.VISIBLE, current.getVisibility());
        assertTrue(current.isShown());
        String label = ui.getString(R.string.search_index, ui.getString(R.string.search_burst), index, count);
        String band = ui.getString(R.string.event_rate_total);
        assertEquals(ui.getString(R.string.spg_event_navigation, label, band,
                ui.getString(R.string.search_time_order)), ((TextView) current).getText().toString());
        assertEquals(ui.getString(R.string.spg_event_description, label, band,
                ui.getString(R.string.search_return)), current.getContentDescription().toString());
        View previous = screen.findViewById(R.id.eventPrevious);
        View next = screen.findViewById(R.id.eventNext);
        assertEquals(hasPrevious, previous.isEnabled());
        assertEquals(hasNext, next.isEnabled());
        assertEquals(hasPrevious ? 1f : .3f, previous.getAlpha(), .001f);
        assertEquals(hasNext ? 1f : .3f, next.getAlpha(), .001f);
    }

    @SdkSuppress(minSdkVersion = 29)
    @Test public void burstSeriesNavigationAndTrendSurviveRecreation() throws Exception {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        model.clear();
        File file = new File(app.getCacheDir(), "series-ui-" + System.nanoTime() + ".aswf");
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 128)) {
                for (int i = 0; i < 360; i++) {
                    long[] counts = new long[128];
                    counts[1] = i == 230 || i == 232 ? 800 : 10;
                    counts[32] = 100 + i;
                    counts[39] = 500 - i;
                    writer.write(counts, 60000000);
                }
                writer.complete();
            }
            CancellationToken token = new CancellationToken();
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(file, 8, token));
            model.replace(SpectrogramBins.window(archive, 0, 360, 1, token, p -> {}), archive, 0);
            SpectrogramUIViewState state = SpectrogramUIViewState.instance;
            state.onNewRecording(archive.id);
            state.setSbin(1, PrefHelper.getASSharedPreferences(app));
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                AtomicReference<Context> localized = new AtomicReference<>();
                screen.onActivity(a -> {
                    localized.set(a);
                    a.findViewById(R.id.spgSearch).performClick();
                });
                Context ui = localized.get();
                click(ui.getString(R.string.search_start));
                click(ui.getString(R.string.search_spikes));
                click(ui.getString(R.string.search_edit));
                click(ui.getString(R.string.search_group_bursts));
                screen.recreate();
                click(ui.getString(R.string.search_regroup));
                screen.onActivity(a -> {
                    for (View root : WindowInspector.getGlobalWindowViews())
                        if (find(root, ui.getString(R.string.search_compare_tip)) != null &&
                                find(root, ui.getString(R.string.search_expand, 2)) == null) return;
                    fail("Expected separate bursts after turning grouping off");
                });
                click(ui.getString(R.string.search_edit));
                click(ui.getString(R.string.search_group_bursts));
                click(ui.getString(R.string.search_regroup));
                click(ui.getString(R.string.search_expand, 2));
                click(ui.getString(R.string.search_member, 1, 2));
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertEquals(230, plot.sliceFirst());
                    assertFalse(a.findViewById(R.id.eventPrevious).isEnabled());
                    a.findViewById(R.id.eventNext).performClick();
                    assertEquals(232, plot.sliceFirst());
                    assertFalse(a.findViewById(R.id.eventNext).isEnabled());
                });
                screen.recreate();
                screen.onActivity(a -> {
                    assertEquals(View.VISIBLE, a.findViewById(R.id.eventNav).getVisibility());
                    a.findViewById(R.id.eventCurrent).performClick();
                });
                click(ui.getString(R.string.search_lines));
                click(ui.getString(R.string.search_graph));
                selectTrendPoint(false);
                screen.recreate();
                selectTrendPoint(true);
                click(ui.getString(R.string.search_trend_tip));
                checkComparison(ui.getString(R.string.spv_fit), true, false);
                screen.recreate();
                checkComparison(ui.getString(R.string.spv_fit), true, false);
                instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
                instrumentation.waitForIdleSync();
                selectTrendPoint(true);
                click("‹");
                click(ui.getString(R.string.event_compare));
                checkComparison(ui.getString(R.string.spv_fit), true, false);
                instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
                instrumentation.waitForIdleSync();
                click(ui.getString(R.string.search_graph));
                screen.onActivity(a -> {
                    for (View root : WindowInspector.getGlobalWindowViews()) {
                        SpectrogramTrendView reopened = trend(root);
                        if (reopened != null && reopened.isShown()) {
                            assertTrue("A new graph starts at the latest point", reopened.selected() > 1);
                            return;
                        }
                    }
                    fail("Missing reopened trend");
                });
                click(ui.getString(R.string.event_open));
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertEquals(0, plot.sliceFirst());
                    assertEquals(359, plot.sliceLast());
                    assertFalse(a.findViewById(R.id.eventPrevious).isEnabled());
                    assertFalse(a.findViewById(R.id.eventNext).isEnabled());
                });
            }
        } finally {
            model.clear();
            file.delete();
        }
    }

    @SdkSuppress(minSdkVersion = 29)
    @Test public void displayPreviewSurvivesRotationAndCancelsAllModes() throws Exception {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String oldPalette = prefs.getString(Constants.CONFIG.CONF_SPG_PALETTE, null);
        String oldScale = prefs.getString(Constants.CONFIG.CONF_SPG_SCALE, null);
        boolean oldBg = prefs.getBoolean(Constants.CONFIG.CONF_SPG_BACKGROUND_VISIBLE, true);
        File file = new File(app.getCacheDir(), "display-" + System.nanoTime() + ".aswf");
        model.clear();
        try {
            CancellationToken token = new CancellationToken();
            SpectrogramArchive archive = recording(file, token);
            model.replace(archive.window(0, 1000, token, p -> {}), archive, 0);
            state.onNewRecording(archive.id);
            state.fitTime = false;
            state.setPalette(AtomSpectraSpectrogramView.PALETTE_IRON, prefs);
            state.setScale(AtomSpectraSpectrogramView.SCALE_SQRT, prefs);
            state.setBackgroundVisible(false, prefs);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                AtomicReference<Context> localized = new AtomicReference<>();
                screen.onActivity(a -> {
                    localized.set(a);
                    a.findViewById(R.id.spgScaleInfo).performClick();
                });
                Context ui = localized.get();
                click(ui.getString(R.string.spectrogram_palette));
                click(ui.getString(R.string.smenu_lime));
                click(ui.getString(R.string.smenu_scale));
                click(ui.getString(R.string.smenu_log));
                click(ui.getString(R.string.display_values));
                click(ui.getString(R.string.display_diff));
                long end = SystemClock.elapsedRealtime() + 5000;
                while (!state.projection.difference() && SystemClock.elapsedRealtime() < end) SystemClock.sleep(20);
                assertTrue(state.projection.difference());
                screen.recreate();
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    assertTrue(state.projection.difference());
                    assertTrue(state.bgSelected && state.backgroundVisible);
                    assertFalse(prefs.getBoolean(Constants.CONFIG.CONF_SPG_BACKGROUND_VISIBLE, true));
                    assertEquals(AtomSpectraSpectrogramView.PALETTE_LIME, state.palette);
                    assertEquals(AtomSpectraSpectrogramView.SCALE_LOG, state.scale);
                });
                click(ui.getString(android.R.string.cancel));
                screen.onActivity(a -> {
                    assertSame(SpectrogramProjection.ORIGINAL, state.projection);
                    assertFalse(state.bgSelected || state.backgroundVisible);
                    assertEquals(AtomSpectraSpectrogramView.PALETTE_IRON, state.palette);
                    assertEquals(AtomSpectraSpectrogramView.SCALE_SQRT, state.scale);
                    a.showDisplayOptions();
                });
                click(ui.getString(R.string.spectrogram_palette));
                click(ui.getString(R.string.smenu_gray));
                click(ui.getString(R.string.smenu_scale));
                click(ui.getString(R.string.smenu_linear));
                click(ui.getString(R.string.water_done));
                assertEquals(AtomSpectraSpectrogramView.PALETTE_GRAY, prefs.getString(Constants.CONFIG.CONF_SPG_PALETTE, null));
                assertEquals(AtomSpectraSpectrogramView.SCALE_LIN, prefs.getString(Constants.CONFIG.CONF_SPG_SCALE, null));
            }
        } finally {
            model.clear();
            file.delete();
            assertTrue(prefs.edit().putString(Constants.CONFIG.CONF_SPG_PALETTE, oldPalette)
                    .putString(Constants.CONFIG.CONF_SPG_SCALE, oldScale)
                    .putBoolean(Constants.CONFIG.CONF_SPG_BACKGROUND_VISIBLE, oldBg).commit());
            state.loadFromPreferences(prefs);
        }
    }

    @SdkSuppress(minSdkVersion = 29)
    @Test public void openPeakAfterModeSwitchAndRotation() throws Exception {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        model.clear();
        File file = new File(app.getCacheDir(), "event-ui-" + System.nanoTime() + ".aswf");
        int oldCharts = SpectrogramUIViewState.instance.chartMask;
        PrefHelper.getASSharedPreferences(app).edit().putInt(SpectrogramUIViewState.CHARTS, 0).apply();
        try {
            CancellationToken token = new CancellationToken();
            SpectrogramArchive archive = recording(file, token);
            model.replace(SpectrogramBins.window(archive, 0, 6400, 16, token, p -> {}), archive, 0);
            SpectrogramUIViewState state = SpectrogramUIViewState.instance;
            state.onNewRecording(archive.id);
            state.fitTime = false;
            state.setSbin(16, PrefHelper.getASSharedPreferences(app));
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                AtomicReference<Context> localized = new AtomicReference<>();
                screen.onActivity(a -> {
                    localized.set(a);
                    a.showDisplayOptions();
                });
                Context ui = localized.get();
                click(ui.getString(R.string.display_values));
                click(ui.getString(R.string.event_maxima));
                click(ui.getString(R.string.water_done));
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertSame(SpectrogramProjection.PEAKS, state.projection);
                    plot.centerOn(plot.getSnapshot().atRow(3333));
                    plot.rates().charts.choose(a, () -> fail("band editor"));
                });
                String[] labels = ui.getResources().getStringArray(R.array.side_names);
                click(labels[SpectrogramChartsView.ALL]);
                click(labels[SpectrogramChartsView.PEAK]);
                click(ui.getString(R.string.water_done));
                screen.recreate();
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertEquals(SpectrogramChartsView.RATES, state.chartMask);
                    assertEquals(3333, plot.visiblePeak());
                    a.findViewById(R.id.spgSearch).performClick();
                });
                click(ui.getString(R.string.search_peak_rate, ""));
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    assertTrue(state.fgSelected);
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertEquals(3333, plot.sliceFirst());
                    assertEquals(3333, plot.sliceLast());
                });
            }
        } finally {
            model.clear();
            file.delete();
            SpectrogramUIViewState.instance.chartMask = oldCharts;
            PrefHelper.getASSharedPreferences(app).edit().putInt(SpectrogramUIViewState.CHARTS,oldCharts).apply();
        }
    }
    private View findText(View view, String label) {
        if (view instanceof TextView && ((TextView) view).getText().toString().startsWith(label)) return view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View result = findText(group.getChildAt(i), label);
                if (result != null) return result;
            }
        }
        return null;
    }

    @android.annotation.TargetApi(29)
    private View topWindow() {
        java.util.List<View> windows = WindowInspector.getGlobalWindowViews();
        assertFalse("Missing window", windows.isEmpty());
        return windows.get(windows.size() - 1);
    }

    @SdkSuppress(minSdkVersion = 29)
    @Test public void searchCancelRetryAndNarrowResultsSurviveRecreation() throws Exception {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String binKey = Constants.CONFIG.CONF_SPG_SBIN;
        int previous = SpectrogramUIViewState.instance.sbin;
        int stored = prefs.getInt(binKey, -1);
        File file = new File(app.getCacheDir(), "search-retry-" + System.nanoTime() + ".aswf");
        model.clear();
        try {
            CancellationToken token = new CancellationToken();
            SpectrogramArchive archive = recording(file, token);
            model.replace(SpectrogramBins.window(archive, 0, 6400, 16, token, p -> {}), archive, 0);
            SpectrogramUIViewState state = SpectrogramUIViewState.instance;
            state.onNewRecording(archive.id);
            state.setSbin(16, PrefHelper.getASSharedPreferences(app));
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                AtomicReference<Context> localized = new AtomicReference<>();
                screen.onActivity(a -> {
                    localized.set(a);
                    a.findViewById(R.id.spgSearch).performClick();
                });
                instrumentation.waitForIdleSync();
                Context ui = localized.get();
                // Cancel synchronously before the worker's posted completion can be delivered.
                screen.onActivity(a -> {
                    View root = topWindow();
                    View start = findText(root, ui.getString(R.string.search_start));
                    assertNotNull(start);
                    start.performClick();
                    View cancel = findText(root, ui.getString(android.R.string.cancel));
                    assertNotNull(cancel);
                    cancel.performClick();
                    assertNotNull(findText(root, ui.getString(R.string.search_start)));
                    assertNotNull(root.findViewById(R.id.searchBursts));
                    assertNull(findText(root, ui.getString(R.string.search_edit)));
                });
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    View root = topWindow();
                    assertNotNull(root.findViewById(R.id.searchBursts));
                    assertNull(findText(root, ui.getString(R.string.search_edit)));
                });
                click(ui.getString(R.string.search_start));
                click(ui.getString(R.string.search_edit));
                click("×");
                screen.recreate();
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    View root = topWindow();
                    assertNotNull(find(root, ui.getString(R.string.search_edit)));
                    assertNotNull(find(root, ui.getString(R.string.search_new)));
                    assertNull(find(root, ui.getString(R.string.search_running)));
                });
                screen.onActivity(a -> {
                    android.content.res.Configuration config = a.getResources().getConfiguration();
                    int width = config.screenWidthDp, height = config.screenHeightDp;
                    try {
                        config.screenWidthDp = 359;
                        config.screenHeightDp = 700;
                        a.findViewById(R.id.spgSearch).performClick();
                    } finally {
                        config.screenWidthDp = width;
                        config.screenHeightDp = height;
                    }
                });
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    View root = topWindow();
                    View edit = find(root, ui.getString(R.string.search_edit));
                    View retry = find(root, ui.getString(R.string.search_new));
                    assertNotNull(edit);
                    assertNotNull(retry);
                    assertSame(edit.getParent(), retry.getParent());
                    assertEquals(android.widget.LinearLayout.HORIZONTAL,
                            ((android.widget.LinearLayout) edit.getParent()).getOrientation());
                    assertNull(root.findViewById(R.id.searchBursts));
                });
                click(ui.getString(R.string.search_new));
                click(ui.getString(R.string.search_edit));
                screen.onActivity(a -> {
                    View root = topWindow();
                    assertNotNull(root.findViewById(R.id.searchBursts));
                    assertNotNull(find(root, ui.getString(R.string.search_start)));
                });
            }
        } finally {
            SpectrogramUIViewState.instance.sbin = previous;
            if (stored < 0) prefs.edit().remove(binKey).apply();
            else prefs.edit().putInt(binKey, stored).apply();
            model.clear();
            if (file.exists()) assertTrue(file.delete());
        }
    }

    @SdkSuppress(minSdkVersion = 29)
    @Test public void rejectedStaleRetryAfterArchiveReplacementStartsNoSearch() throws Exception {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String binKey = Constants.CONFIG.CONF_SPG_SBIN;
        int previousSbin = state.sbin;
        int storedSbin = prefs.getInt(binKey, Integer.MIN_VALUE);
        File oldFile = new File(app.getCacheDir(), "swap-old-" + System.nanoTime() + ".aswf");
        File newFile = new File(app.getCacheDir(), "swap-new-" + System.nanoTime() + ".aswf");
        model.clear();
        try {
            CancellationToken token = new CancellationToken();
            SpectrogramArchive oldArchive = recording(oldFile, token);
            SpectrogramArchive newArchive = recording(newFile, token);
            AtomSpectraSpectrogramData newPage = SpectrogramBins.window(newArchive, 0, 6400, 16, token, p -> {});
            model.replace(SpectrogramBins.window(oldArchive, 0, 6400, 16, token, p -> {}), oldArchive, 0);
            state.onNewRecording(oldArchive.id);
            state.setSbin(16, prefs);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                AtomicReference<Context> localized = new AtomicReference<>();
                AtomicReference<View> staleDialog = new AtomicReference<>();
                screen.onActivity(a -> {
                    localized.set(a);
                    a.findViewById(R.id.spgSearch).performClick();
                });
                Context ui = localized.get();
                click(ui.getString(R.string.search_start));
                click(ui.getString(R.string.search_edit));
                click("×");
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    View stale = topWindow();
                    staleDialog.set(stale);
                    assertNotNull(find(stale, ui.getString(R.string.search_edit)));
                    assertNotNull(find(stale, ui.getString(R.string.search_new)));
                    assertNull(stale.findViewById(R.id.searchBursts));
                    // Replace the source and refresh the visible plot in the same UI runnable
                    // that activates the retry captured with the previous archive.
                    model.replace(newPage, newArchive, 0);
                    a.showLiveTail();
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertSame(newArchive, plot.getSnapshot().source);
                    assertNull(newArchive.search);
                    View retry = find(stale, ui.getString(R.string.search_new));
                    assertNotNull(retry);
                    retry.performClick();
                });
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    assertFalse(staleDialog.get().isAttachedToWindow());
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertSame(newArchive, plot.getSnapshot().source);
                    assertTrue(plot.getSnapshot().rowCount() > 0);
                    assertNull(newArchive.search);
                    a.findViewById(R.id.spgSearch).performClick();
                });
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    assertNotNull(newArchive.search);
                    View fresh = topWindow();
                    assertNotNull(fresh.findViewById(R.id.searchBursts));
                    assertNotNull(find(fresh, ui.getString(R.string.search_start)));
                    assertNull(find(fresh, ui.getString(R.string.search_new)));
                    assertNull(find(fresh, ui.getString(R.string.search_running)));
                });
            }
        } finally {
            state.sbin = previousSbin;
            if (storedSbin == Integer.MIN_VALUE) prefs.edit().remove(binKey).apply();
            else prefs.edit().putInt(binKey, storedSbin).apply();
            model.clear();
            if (oldFile.exists()) assertTrue(oldFile.delete());
            if (newFile.exists()) assertTrue(newFile.delete());
        }
    }

    @SdkSuppress(minSdkVersion = 29)
    @Test public void trendViewUsesElapsedHoursAndRejectsUnrelatedInput() throws Exception {
        try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            screen.onActivity(a -> {
                SpectrogramEventSearch.Trend data = new SpectrogramEventSearch.Trend(48);
                for (int i = 0; i < 48; i++) {
                    long start = i == 0 ? 1000 : i == 3 ? 20000 : i == 4 ? 25000 : i == 2 ? 5000 : 0;
                    long end = i == 0 ? 2000 : i == 3 ? 30000 : i == 4 ? 26000 : i == 2 ? 5000 : 0;
                    data.append(36 + i * 900, 3600, start, end);
                }
                TextView readout = new TextView(a);
                SpectrogramTrendView chart = new SpectrogramTrendView(a, data, readout, Integer.MAX_VALUE);
                assertEquals(47, chart.selected());
                double lastRate = (36 + 47 * 900) / 3600.0;
                String lastDescription = a.getString(R.string.search_graph_value,
                        a.getString(R.string.search_elapsed, 47.0) + " – "
                                + a.getString(R.string.search_elapsed, 48.0),
                        String.format(java.util.Locale.getDefault(), "%.3f", lastRate), a.getString(R.string.spg_cps));
                assertEquals(lastDescription, readout.getText().toString());
                assertEquals(lastDescription, chart.getContentDescription().toString());
                int key = android.view.KeyEvent.KEYCODE_DPAD_LEFT;
                assertTrue(chart.onKeyDown(key, new android.view.KeyEvent(0, key)));
                assertEquals(46, chart.selected());
                assertNotEquals(lastDescription, readout.getText().toString());
                key = android.view.KeyEvent.KEYCODE_DPAD_RIGHT;
                assertTrue(chart.onKeyDown(key, new android.view.KeyEvent(0, key)));
                assertEquals(47, chart.selected());
                assertEquals(lastDescription, readout.getText().toString());
                key = android.view.KeyEvent.KEYCODE_A;
                assertFalse(chart.onKeyDown(key, new android.view.KeyEvent(0, key)));
                assertEquals(lastDescription, chart.getContentDescription().toString());
                long time = SystemClock.uptimeMillis();
                MotionEvent cancel = MotionEvent.obtain(time, time, MotionEvent.ACTION_CANCEL, 1, 1, 0);
                try {
                    chart.onTouchEvent(cancel);
                } finally {
                    cancel.recycle();
                }
                assertEquals(lastDescription, chart.getContentDescription().toString());
                TextView otherReadout = new TextView(a);
                SpectrogramTrendView latest = new SpectrogramTrendView(a, data, otherReadout, -5);
                assertEquals(47, latest.selected());
                assertEquals(lastDescription, latest.getContentDescription().toString());
                android.graphics.Bitmap bitmap = android.graphics.Bitmap.createBitmap(
                        600, 400, android.graphics.Bitmap.Config.ARGB_8888);
                try {
                    java.util.List<String> labels = new java.util.ArrayList<>();
                    android.graphics.Canvas canvas = new android.graphics.Canvas(bitmap) {
                        @Override public void drawText(String text, float x, float y, android.graphics.Paint paint) {
                            labels.add(text);
                        }
                    };
                    chart.measure(View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY));
                    chart.layout(0, 0, 600, 400);
                    chart.draw(canvas);
                    double high = lastRate + (lastRate - 36 / 3600.0) * .14;
                    String highLabel = String.format(java.util.Locale.getDefault(), "%.1f", high);
                    assertTrue(labels.toString(), labels.contains(highLabel));
                    assertTrue(labels.toString(), labels.contains(
                            String.format(java.util.Locale.getDefault(), "%.1f", 0.0)));
                    assertFalse(labels.toString(), labels.contains(
                            String.format(java.util.Locale.getDefault(), "%.2f", high)));
                    labels.clear();
                    chart.layout(0, 0, 0, 0);
                    chart.draw(canvas);
                    assertTrue(labels.isEmpty());
                } finally {
                    bitmap.recycle();
                }
            });
        }
    }

    @SdkSuppress(minSdkVersion = 29)
    @Test public void eventNoDataRejectsStalePreviewAndRecoversWhenRowsReturn() throws Exception {
        final int rows = 600, channels = 64, peak = 32;
        File file = new File(app.getCacheDir(), "event-no-data-" + System.nanoTime() + ".aswf");
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String binKey = Constants.CONFIG.CONF_SPG_SBIN;
        String previewKey = Constants.CONFIG.CONF_SPG_PREVIEW_VISIBLE;
        int previousSbin = state.sbin;
        int storedSbin = prefs.getInt(binKey, Integer.MIN_VALUE);
        boolean hadPreview = prefs.contains(previewKey);
        boolean previousPreview = prefs.getBoolean(previewKey, state.previewVisible);
        model.clear();
        try {
            writeEventRecording(file, rows, channels, peak, 0L);
            CancellationToken token = new CancellationToken();
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(file, 8, token));
            model.replace(SpectrogramBins.window(archive, 0, rows, 1, token, p -> {}), archive, 0);
            state.onNewRecording(archive.id);
            state.fitTime = false;
            state.setSbin(1, prefs);
            state.setPreviewVisible(false, prefs);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                AtomicReference<Context> localized = new AtomicReference<>();
                screen.onActivity(a -> {
                    localized.set(a);
                    a.findViewById(R.id.spgSearch).performClick();
                });
                Context ui = localized.get();
                click(ui.getString(R.string.search_start));
                String noData = ui.getString(R.string.event_no_data);
                click(ui.getString(R.string.event_open));
                instrumentation.waitForIdleSync();
                AtomicReference<int[]> eventData = new AtomicReference<>();
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertSame(archive, plot.getSnapshot().source);
                    assertEquals(rows - 1, plot.sliceFirst());
                    assertEquals(rows - 1, plot.sliceLast());
                    assertEquals(0f, plot.getSnapshot().getSegments().get(0).getDurations().get(0), 0f);
                    if (!state.previewVisible) a.findViewById(R.id.buttonPreviewToggle).performClick();
                });
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    View preview = a.findViewById(R.id.viewSpectrogramPreview);
                    assertTrue(preview.isShown());
                    assertFalse(drawPreviewText(preview).contains(noData));
                    eventData.set(previewPixels(preview));
                    a.applyRegion(false, 0, 0);
                });
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertEquals(0, plot.sliceFirst());
                    assertEquals(0, plot.sliceLast());
                    assertTrue(state.fgSelected && !state.fgLost);
                    View preview = a.findViewById(R.id.viewSpectrogramPreview);
                    java.util.List<String> labels = drawPreviewText(preview);
                    assertTrue(labels.toString(), labels.contains(noData));
                    assertFalse("Zero exposure must replace the event spectrum",
                            java.util.Arrays.equals(eventData.get(), previewPixels(preview)));
                    a.applyRegion(false, rows - 1, rows - 1);
                });
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertEquals(rows - 1, plot.sliceFirst());
                    assertEquals(rows - 1, plot.sliceLast());
                    View preview = a.findViewById(R.id.viewSpectrogramPreview);
                    assertFalse(drawPreviewText(preview).contains(noData));
                    assertArrayEquals("The same event must restore the original preview",
                            eventData.get(), previewPixels(preview));
                });
            }
        } finally {
            state.sbin = previousSbin;
            if (storedSbin == Integer.MIN_VALUE) prefs.edit().remove(binKey).apply();
            else prefs.edit().putInt(binKey, storedSbin).apply();
            state.setPreviewVisible(previousPreview, prefs);
            if (!hadPreview) prefs.edit().remove(previewKey).commit();
            state.clearSelection();
            model.clear();
            if (file.exists()) assertTrue(file.delete());
        }
    }

    private java.util.List<String> drawPreviewText(View view) {
        java.util.List<String> labels = new java.util.ArrayList<>();
        view.draw(new android.graphics.Canvas() {
            @Override public void drawText(String value, float x, float y, android.graphics.Paint paint) {
                labels.add(value);
            }
        });
        return labels;
    }

    private int[] previewPixels(View view) {
        int width = view.getWidth(), height = view.getHeight();
        assertTrue("Preview is not laid out", width > 0 && height > 0);
        android.graphics.Bitmap bitmap = android.graphics.Bitmap.createBitmap(width, height,
                android.graphics.Bitmap.Config.ARGB_8888);
        try {
            view.draw(new android.graphics.Canvas(bitmap));
            int[] pixels = new int[width * height];
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height);
            return pixels;
        } finally {
            bitmap.recycle();
        }
    }

    private void writeEventRecording(File file, int rows, int channels, int peak, long firstDurationUs) throws Exception {
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), channels)) {
            for (int i = 0; i < rows; i++) {
                long[] counts = new long[channels];
                for (int ch = 0; ch < channels; ch++) counts[ch] = 10;
                if (i == 0) counts[peak] = 900;
                else if (i == rows - 1) counts[peak] = 400;
                writer.write(counts, i == 0 ? firstDurationUs : 1000000L);
            }
            writer.complete();
        }
    }

    @SdkSuppress(minSdkVersion = 29)
    @Test public void searchHeaderCancelDuringRetryRestoresVisibleResults() throws Exception {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        File file = new File(app.getCacheDir(), "search-cancel-" + System.nanoTime() + ".aswf");
        model.clear();
        try {
            CancellationToken token = new CancellationToken();
            SpectrogramArchive archive = recording(file, token);
            model.replace(archive.window(0, 6400, token, p -> {}), archive, 0);
            SpectrogramUIViewState.instance.onNewRecording(archive.id);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                AtomicReference<Context> localized = new AtomicReference<>();
                screen.onActivity(a -> {
                    localized.set(a);
                    a.findViewById(R.id.spgSearch).performClick();
                });
                Context ui = localized.get();
                click(ui.getString(R.string.search_start));
                click(ui.getString(R.string.search_edit));
                click("×");
                screen.onActivity(a -> {
                    View root = topWindow();
                    View retry = find(root, ui.getString(R.string.search_new));
                    assertNotNull(retry);
                    retry.performClick();
                    assertNotNull(findText(root, ui.getString(R.string.search_running)));
                    View close = findText(root, "×");
                    assertNotNull(close);
                    close.performClick();
                    assertNotNull(findText(root, ui.getString(R.string.search_edit)));
                    assertNotNull(findText(root, ui.getString(R.string.search_new)));
                    assertNull(findText(root, ui.getString(R.string.search_running)));
                });
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    View root = topWindow();
                    assertNotNull(find(root, ui.getString(R.string.search_edit)));
                    assertNotNull(find(root, ui.getString(R.string.search_new)));
                    assertNull(findText(root, ui.getString(R.string.search_running)));
                });
                click("×");
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> assertNull(findText(topWindow(), ui.getString(R.string.search_edit))));
            }
        } finally {
            model.clear();
            if (file.exists()) assertTrue(file.delete());
        }
    }

    @SdkSuppress(minSdkVersion = 29)
    @Test public void staleSearchResultAfterArchiveReplacementCannotOpenOldEvent() throws Exception {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        File oldFile = new File(app.getCacheDir(), "stale-open-old-" + System.nanoTime() + ".aswf");
        File newFile = new File(app.getCacheDir(), "stale-open-new-" + System.nanoTime() + ".aswf");
        model.clear();
        try {
            CancellationToken token = new CancellationToken();
            SpectrogramArchive oldArchive = recording(oldFile, token), newArchive = recording(newFile, token);
            AtomSpectraSpectrogramData newPage = newArchive.window(0, 6400, token, p -> {});
            model.replace(oldArchive.window(0, 6400, token, p -> {}), oldArchive, 0);
            SpectrogramUIViewState.instance.onNewRecording(oldArchive.id);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                AtomicReference<Context> localized = new AtomicReference<>();
                AtomicReference<View> staleDialog = new AtomicReference<>();
                screen.onActivity(a -> {
                    localized.set(a);
                    a.findViewById(R.id.spgSearch).performClick();
                });
                Context ui = localized.get();
                click(ui.getString(R.string.search_start));
                click(ui.getString(R.string.search_edit));
                click("×");
                screen.onActivity(a -> {
                    View stale = topWindow();
                    staleDialog.set(stale);
                    View open = find(stale, ui.getString(R.string.event_open));
                    assertNotNull(open);
                    model.replace(newPage, newArchive, 0);
                    a.showLiveTail();
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertSame(newArchive, plot.getSnapshot().source);
                    open.performClick();
                });
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    assertFalse(staleDialog.get().isAttachedToWindow());
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertSame(newArchive, plot.getSnapshot().source);
                    assertTrue(plot.getSnapshot().rowCount() > 0);
                    assertFalse(plot.sliceFirst() == 3333 && plot.sliceLast() == 3333);
                    assertNotEquals(View.VISIBLE, a.findViewById(R.id.eventNav).getVisibility());
                    assertNull(newArchive.search);
                    a.findViewById(R.id.spgSearch).performClick();
                });
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    assertNotNull(newArchive.search);
                    View fresh = topWindow();
                    assertNotNull(fresh.findViewById(R.id.searchBursts));
                    assertNotNull(find(fresh, ui.getString(R.string.search_start)));
                    assertNull(findText(fresh, ui.getString(R.string.search_edit)));
                });
            }
        } finally {
            model.clear();
            if (oldFile.exists()) assertTrue(oldFile.delete());
            if (newFile.exists()) assertTrue(newFile.delete());
        }
    }
}
