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
        boolean oldPreview = PrefHelper.getASSharedPreferences(app)
                .getBoolean(Constants.CONFIG.CONF_SPG_PREVIEW_VISIBLE, false);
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
            state.selectRegion(false);
            state.selectRegion(true);
            state.fgLeftBound = state.fgRightBound = model.takeSnapshot().project(200);
            state.bgLeftBound = model.takeSnapshot().project(0);
            state.bgRightBound = model.takeSnapshot().project(100);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                AtomicReference<Context> localized = new AtomicReference<>();
                screen.onActivity(a -> {
                    localized.set(a);
                    a.findViewById(R.id.spvExpand).performClick();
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
            SpectrogramUIViewState.instance.setPreviewVisible(oldPreview, PrefHelper.getASSharedPreferences(app));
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
                click(ui.getString(android.R.string.cancel));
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
                screen.recreate();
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
}
