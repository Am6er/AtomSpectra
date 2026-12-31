package org.fe57.atomspectra;

import android.app.Instrumentation;
import android.content.Context;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inspector.WindowInspector;
import android.widget.EditText;
import android.widget.TextView;

import androidx.test.core.app.ActivityScenario;
import androidx.test.filters.SdkSuppress;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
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

    private void writeClockRecording(File file) throws Exception {
        java.util.Calendar day = java.util.Calendar.getInstance();
        day.clear();
        day.set(2026, 11, 25, 22, 39, 0);
        long base = day.getTimeInMillis();
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 3)) {
            for (int i = 0; i < 180; i++) {
                // Ten seconds, a fifty-second gap, then the remaining 170 seconds.
                long end = base + 1000L * (i + 1) + (i >= 10 ? 50000L : 0L);
                writer.write(aswf8.Spectrum.of(end * 10000L, 1000000, 1, i, 0,
                        new long[]{1, 2, 0}, null, java.util.Collections.emptyMap()));
            }
            writer.complete();
        }
    }

    private ExecutorService intervalsWorker(AtomSpectraSpectrogram activity) {
        // Hold the real single-thread queue to deliver the next completion at a chosen UI state.
        try {
            java.lang.reflect.Field field = SpectrogramIntervals.class.getDeclaredField("worker");
            field.setAccessible(true);
            return (ExecutorService) field.get(activity.intervals);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private CountDownLatch holdIntervals(ExecutorService worker) throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        worker.execute(() -> {
            entered.countDown();
            try { if (!release.await(20, TimeUnit.SECONDS)) throw new AssertionError("Blocked clock lookup"); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        });
        assertTrue("Time queue did not reach the barrier", entered.await(10, TimeUnit.SECONDS));
        return release;
    }

    private void drainIntervals(ExecutorService worker) throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        worker.execute(() -> done.countDown());
        assertTrue("Time queue did not drain", done.await(10, TimeUnit.SECONDS));
        instrumentation.waitForIdleSync();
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
    public void staleChangedTimeColumnsAreIgnoredAndBoundaryErrorsAllowRetry() throws Exception {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String binKey = Constants.CONFIG.CONF_SPG_SBIN;
        String previewKey = Constants.CONFIG.CONF_SPG_PREVIEW_VISIBLE;
        int previousSbin = state.sbin;
        int storedSbin = prefs.getInt(binKey, Integer.MIN_VALUE);
        boolean hadPreview = prefs.contains(previewKey);
        boolean previousPreview = prefs.getBoolean(previewKey, state.previewVisible);
        boolean previousFitTime = state.fitTime;
        File file = new File(app.getCacheDir(), "clock-stale-fields-" + System.nanoTime() + ".aswf");
        CancellationToken token = new CancellationToken();
        model.clear();
        try {
            writeClockRecording(file);
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(file, 8, token));
            assertTrue(SpectrogramIntervals.hasOrderedTimes(archive));
            model.replace(archive.window(0, 180, token, p -> {}), archive, 0);
            state.onNewRecording(archive.id);
            state.fitTime = false;
            state.setSbin(1, prefs);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                AtomicReference<Context> localized = new AtomicReference<>();
                AtomicReference<ExecutorService> worker = new AtomicReference<>();
                screen.onActivity(a -> {
                    localized.set(a);
                    worker.set(intervalsWorker(a));
                    a.editRegion(false);
                });
                drainIntervals(worker.get());
                Context ui = localized.get();
                // Deliver a calculation after editing either input, closing the sheet,
                // or replacing it with a new one. Only the current request may apply.
                for (int step = 0; step < 5; step++) {
                    int action = step;
                    List<EditText> inputs = new ArrayList<>();
                    AtomicReference<View> apply = new AtomicReference<>();
                    CountDownLatch release = holdIntervals(worker.get());
                    try {
                        screen.onActivity(a -> {
                            View root = topWindow();
                            fields(root, inputs);
                            assertEquals(2, inputs.size());
                            apply.set(find(root, ui.getString(R.string.water_apply)));
                            assertNotNull(apply.get());
                            inputs.get(0).setText("22:39:02");
                            inputs.get(1).setText("22:39:06");
                            assertTrue(apply.get().performClick());
                            if (action == 0) inputs.get(0).setText("22:39:04");
                            if (action == 1) inputs.get(1).setText("22:39:08");
                            if (action == 2) inputs.get(0).setText("22:39:xx");
                            if (action >= 3) {
                                assertTrue(find(root, ui.getString(android.R.string.cancel)).performClick());
                                if (action == 4) a.editRegion(false);
                            }
                        });
                    } finally {
                        release.countDown();
                    }
                    drainIntervals(worker.get());
                    screen.onActivity(a -> {
                        assertFalse(state.fgSelected);
                        assertEquals(action < 3, apply.get().isAttachedToWindow());
                        if (action == 3) a.editRegion(false);
                    });
                    drainIntervals(worker.get());
                }
                List<EditText> inputs = new ArrayList<>();
                AtomicReference<View> apply = new AtomicReference<>();
                screen.onActivity(a -> {
                    View root = topWindow();
                    fields(root, inputs);
                    assertEquals(2, inputs.size());
                    apply.set(find(root, ui.getString(R.string.water_apply)));
                    assertNotNull(apply.get());
                });
                CountDownLatch release;
                // A valid ordered interval inside the recording gap contains no rows.
                instrumentation.runOnMainSync(() -> {
                    inputs.get(0).setText("22:39:20");
                    inputs.get(1).setText("22:39:50");
                    apply.get().performClick();
                });
                drainIntervals(worker.get());
                screen.onActivity(a -> {
                    assertFalse(state.fgSelected);
                    assertTrue(apply.get().isAttachedToWindow());
                    View status = findText(topWindow(), ui.getString(R.string.water_interval_error));
                    assertNotNull(status);
                    assertEquals(ui.getString(R.string.water_interval_error),
                            ((TextView) status).getText().toString());
                });

                // An unreadable source reports a read error rather than applying bounds.
                release = holdIntervals(worker.get());
                try {
                    instrumentation.runOnMainSync(() -> {
                        inputs.get(0).setText("22:39:08");
                        inputs.get(1).setText("22:40:05");
                        apply.get().performClick();
                    });
                    assertTrue(file.delete());
                } finally {
                    release.countDown();
                }
                drainIntervals(worker.get());
                screen.onActivity(a -> {
                    assertFalse(state.fgSelected);
                    assertTrue(apply.get().isAttachedToWindow());
                    View status = findText(topWindow(), ui.getString(R.string.time_read));
                    assertNotNull(status);
                    assertEquals(ui.getString(R.string.time_read), ((TextView) status).getText().toString());
                });

                writeClockRecording(file);
                instrumentation.runOnMainSync(() -> {
                    inputs.get(0).setText("22:39:08");
                    inputs.get(1).setText("22:40:05");
                    apply.get().performClick();
                });
                drainIntervals(worker.get());
                screen.onActivity(a -> {
                    assertTrue(state.fgSelected);
                    AtomSpectraSpectrogramData.Snapshot applied = model.takeSnapshot();
                    assertEquals(8, applied.globalRow(state.fgLeftBound));
                    assertEquals(14, applied.globalRow(state.fgRightBound));
                    assertFalse(apply.get().isAttachedToWindow());
                });
                drainIntervals(worker.get());
            }
        } finally {
            token.cancel();
            state.fitTime = previousFitTime;
            state.sbin = previousSbin;
            if (storedSbin == Integer.MIN_VALUE) prefs.edit().remove(binKey).commit();
            else prefs.edit().putInt(binKey, storedSbin).commit();
            state.setPreviewVisible(previousPreview, prefs);
            if (!hadPreview) prefs.edit().remove(previewKey).commit();
            state.clearSelection();
            model.clear();
            if (file.exists()) assertTrue(file.delete());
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
    @Test @SdkSuppress(minSdkVersion = 29)
    public void burstWithKnownStartAndMissingEndShowsUnknownTimeAndOpensItsRow() throws Exception {
        File file = new File(app.getCacheDir(), "partial-clock-" + System.nanoTime() + ".aswf");
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        model.clear();
        try {
            long start = 1_700_000_010_000L;
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 8)) {
                for (int i = 0; i <= 10; i++) {
                    byte[] stamp = java.nio.ByteBuffer.allocate(8).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                            .putLong((start + (i - 10) * 1000L) * 10000L).array();
                    long end = i == 10 ? Long.MIN_VALUE : (start + (i - 9) * 1000L) * 10000L;
                    writer.write(aswf8.Spectrum.of(end, 1_000_000L, 1, i, 255,
                            new long[]{i == 10 ? 1000 : 0, 0, 0, 0, 0, 0, 0, 0},
                            new double[]{0, 1}, java.util.Collections.singletonMap(5, stamp)));
                }
                writer.complete();
            }
            CancellationToken token = new CancellationToken();
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(file, 8, token));
            model.replace(archive.window(0, 11, token, ignored -> {}), archive, 0);
            state.onNewRecording(archive.id);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                AtomicReference<Context> ui = new AtomicReference<>();
                screen.onActivity(a -> {
                    ui.set(a);
                    assertTrue(a.findViewById(R.id.spgSearch).performClick());
                });
                click(ui.get().getString(R.string.search_start));
                click(ui.get().getString(R.string.search_edit));
                click("×");
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    TextView time = topWindow().findViewById(R.id.hitTime);
                    assertNotNull(time);
                    assertEquals(a.getString(R.string.event_time_unknown), time.getText().toString());
                });
                click(ui.get().getString(R.string.event_open));
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    SpectrogramEventFrame.Interval range = archive.search.current().range;
                    assertEquals(start, range.start);
                    assertEquals(0, range.end);
                    assertEquals(10, range.first);
                    assertEquals(10, range.last);
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertEquals(10, plot.sliceFirst());
                    assertEquals(10, plot.sliceLast());
                });
            }
        } finally {
            model.clear();
            state.onNewRecording("");
            if (file.exists()) assertTrue(file.delete());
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
                SpectrogramScreenTest.awaitExportReady(screen);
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
                SpectrogramScreenTest.awaitExportReady(screen);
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

    @SdkSuppress(minSdkVersion = 29)
    @Test public void searchWideResultsWithNewTailKeepUpdatedNoticeAndOfferFreshSearch() throws Exception {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String binKey = Constants.CONFIG.CONF_SPG_SBIN;
        String groupingKey = "spg_group_bursts", gapKey = "spg_burst_gap_seconds";
        int previousSbin = state.sbin;
        int storedSbin = prefs.getInt(binKey, Integer.MIN_VALUE);
        boolean hadGrouping = prefs.contains(groupingKey);
        boolean previousGrouping = prefs.getBoolean(groupingKey, true);
        boolean hadGap = prefs.contains(gapKey);
        int previousGap = prefs.getInt(gapKey, SpectrogramEvents.DEFAULT_GAP_SECONDS);
        File[] files = new File[2];
        model.clear();
        try {
            CancellationToken token = new CancellationToken();
            SpectrogramArchive archive = new SpectrogramArchive();
            for (int part = 0; part < files.length; part++) {
                files[part] = new File(app.getCacheDir(), "search-wide-" + part + "-" + System.nanoTime() + ".aswf");
                try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(files[part].getPath(), 128)) {
                    for (int row = 0; row < 360; row++) {
                        long[] counts = new long[128];
                        counts[1] = row == 230 || row == 232 ? 800 : 10;
                        counts[32] = 100 + row;
                        counts[39] = 500 - row;
                        writer.write(counts, 60000000);
                    }
                    writer.complete();
                }
            }
            archive.append(new SpectrogramArchive.Part(files[0], 8, token));
            model.replace(SpectrogramBins.window(archive, 0, 360, 1, token, p -> {}), archive, 0);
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
                click("×");
                instrumentation.waitForIdleSync();
                archive.append(new SpectrogramArchive.Part(files[1], 8, token));
                screen.onActivity(a -> {
                    android.content.res.Configuration config = a.getResources().getConfiguration();
                    int width = config.screenWidthDp, height = config.screenHeightDp;
                    try {
                        config.screenWidthDp = 600;
                        config.screenHeightDp = 400;
                        a.findViewById(R.id.spgSearch).performClick();
                    } finally {
                        config.screenWidthDp = width;
                        config.screenHeightDp = height;
                    }
                });
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    View root = topWindow();
                    assertNotNull(findText(root, ui.getString(R.string.search_updated)));
                    View edit = find(root, ui.getString(R.string.search_edit));
                    View retry = find(root, ui.getString(R.string.search_new));
                    View filter = find(root, ui.getString(R.string.search_spikes));
                    assertNotNull(edit);
                    assertNotNull(retry);
                    assertNotNull(filter);
                    android.widget.LinearLayout actions = (android.widget.LinearLayout) edit.getParent();
                    assertSame(actions, retry.getParent());
                    assertEquals(android.widget.LinearLayout.VERTICAL, actions.getOrientation());
                    android.widget.LinearLayout filters = (android.widget.LinearLayout) filter.getParent();
                    assertEquals(android.widget.LinearLayout.VERTICAL, filters.getOrientation());
                    android.widget.LinearLayout controls = (android.widget.LinearLayout) filters.getParent();
                    assertSame(controls, actions.getParent());
                    assertEquals(android.widget.LinearLayout.VERTICAL, controls.getOrientation());
                    android.widget.ScrollView scroll = (android.widget.ScrollView) controls.getParent();
                    android.widget.LinearLayout body = (android.widget.LinearLayout) scroll.getParent();
                    assertEquals(android.widget.LinearLayout.HORIZONTAL, body.getOrientation());
                    assertEquals(2, body.getChildCount());
                });
                click(ui.getString(R.string.search_edit));
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    View root = topWindow();
                    View start = find(root, ui.getString(R.string.search_start));
                    assertNotNull(start);
                    assertEquals(ui.getString(R.string.search_start), ((TextView) start).getText().toString());
                    assertNull(find(root, ui.getString(R.string.search_regroup)));
                });
            }
        } finally {
            state.sbin = previousSbin;
            android.content.SharedPreferences.Editor editor = prefs.edit();
            if (storedSbin == Integer.MIN_VALUE) editor.remove(binKey);
            else editor.putInt(binKey, storedSbin);
            if (hadGrouping) editor.putBoolean(groupingKey, previousGrouping);
            else editor.remove(groupingKey);
            if (hadGap) editor.putInt(gapKey, previousGap);
            else editor.remove(gapKey);
            editor.commit();
            state.clearSelection();
            model.clear();
            for (File file : files) if (file != null && file.exists()) assertTrue(file.delete());
        }
    }

    @SdkSuppress(minSdkVersion = 29)
    @Test public void searchGapChooserReopensAfterRotationAndAppliesInterval() throws Exception {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String groupingKey = "spg_group_bursts";
        boolean hadGrouping = prefs.contains(groupingKey);
        boolean previousGrouping = prefs.getBoolean(groupingKey, true);
        File file = new File(app.getCacheDir(), "search-gap-list-" + System.nanoTime() + ".aswf");
        model.clear();
        try {
            assertTrue(prefs.edit().putBoolean(groupingKey, true).commit());
            CancellationToken token = new CancellationToken();
            SpectrogramArchive archive = recording(file, token);
            model.replace(archive.window(0, 6400, token, p -> {}), archive, 0);
            state.onNewRecording(archive.id);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                AtomicReference<Context> localized = new AtomicReference<>();
                screen.onActivity(a -> {
                    localized.set(a);
                    a.findViewById(R.id.spgSearch).performClick();
                });
                Context ui = localized.get();
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    View gap = topWindow().findViewById(R.id.searchGap);
                    assertNotNull(gap);
                    assertTrue(gap.isShown());
                    gap.performClick();
                });
                instrumentation.waitForIdleSync();
                String preset = ui.getString(R.string.search_gap_seconds, 30);
                screen.onActivity(a -> {
                    View root = topWindow();
                    assertNotNull(findText(root, ui.getString(R.string.search_gap_title)));
                    assertNotNull(find(root, preset));
                });
                screen.recreate();
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    View root = topWindow();
                    assertNotNull(findText(root, ui.getString(R.string.search_gap_title)));
                    assertNotNull(find(root, preset));
                });
                click(preset);
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    View root = topWindow();
                    View gap = root.findViewById(R.id.searchGap);
                    assertNotNull(gap);
                    assertEquals(ui.getString(R.string.search_gap_label, preset),
                            ((TextView) gap).getText().toString());
                    assertNotNull(find(root, ui.getString(R.string.search_start)));
                });
                click("×");
            }
        } finally {
            android.content.SharedPreferences.Editor editor = prefs.edit();
            if (hadGrouping) editor.putBoolean(groupingKey, previousGrouping);
            else editor.remove(groupingKey);
            editor.commit();
            state.clearSelection();
            model.clear();
            if (file.exists()) assertTrue(file.delete());
        }
    }

    @SdkSuppress(minSdkVersion = 29)
    @Test public void searchRevealsCurrentMemberAfterSeriesEventNavigation() throws Exception {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String binKey = Constants.CONFIG.CONF_SPG_SBIN;
        String groupingKey = "spg_group_bursts", gapKey = "spg_burst_gap_seconds";
        int previousSbin = state.sbin;
        int storedSbin = prefs.getInt(binKey, Integer.MIN_VALUE);
        boolean hadGrouping = prefs.contains(groupingKey);
        boolean previousGrouping = prefs.getBoolean(groupingKey, true);
        boolean hadGap = prefs.contains(gapKey);
        int previousGap = prefs.getInt(gapKey, SpectrogramEvents.DEFAULT_GAP_SECONDS);
        File file = new File(app.getCacheDir(), "search-reveal-" + System.nanoTime() + ".aswf");
        model.clear();
        try {
            assertTrue(prefs.edit().putBoolean(groupingKey, true).putInt(gapKey, 300).commit());
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 128)) {
                for (int row = 0; row < 360; row++) {
                    long[] counts = new long[128];
                    counts[1] = row == 230 || row == 232 ? 800 : 10;
                    counts[32] = 100 + row;
                    counts[39] = 500 - row;
                    writer.write(counts, 60000000);
                }
                writer.complete();
            }
            CancellationToken token = new CancellationToken();
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(file, 8, token));
            model.replace(SpectrogramBins.window(archive, 0, 360, 1, token, p -> {}), archive, 0);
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
                click(ui.getString(R.string.search_expand, 2));
                click(ui.getString(R.string.search_collapse));
                screen.onActivity(a -> {
                    View root = topWindow();
                    assertNotNull(find(root, ui.getString(R.string.search_expand, 2)));
                    assertNull(find(root, ui.getString(R.string.search_collapse)));
                    assertNull(find(root, ui.getString(R.string.search_member, 1, 2)));
                    assertNull(find(root, ui.getString(R.string.search_member, 2, 2)));
                });
                click(ui.getString(R.string.search_expand, 2));
                click(ui.getString(R.string.search_member, 1, 2));
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertEquals(230, plot.sliceFirst());
                    assertEquals(230, plot.sliceLast());
                    a.findViewById(R.id.eventNext).performClick();
                    assertEquals(232, plot.sliceFirst());
                });
                screen.recreate();
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertEquals(232, plot.sliceFirst());
                    assertEquals(View.VISIBLE, a.findViewById(R.id.eventNav).getVisibility());
                    a.findViewById(R.id.eventCurrent).performClick();
                });
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    View root = topWindow();
                    assertNotNull(find(root, ui.getString(R.string.search_member, 1, 2)));
                    View second = find(root, ui.getString(R.string.search_member, 2, 2));
                    assertNotNull(second);
                    assertNotNull(find(root, ui.getString(R.string.search_collapse)));
                    View card = second;
                    while (card.getParent() instanceof View
                            && ((View) card.getParent()).findViewById(R.id.hitOpen) == null)
                        card = (View) card.getParent();
                    assertTrue(card.getParent() instanceof View);
                    card = (View) card.getParent();
                    assertTrue(card.getBackground() instanceof android.graphics.drawable.ColorDrawable);
                    assertEquals(0xff163339,
                            ((android.graphics.drawable.ColorDrawable) card.getBackground()).getColor());
                });
            }
        } finally {
            state.sbin = previousSbin;
            android.content.SharedPreferences.Editor editor = prefs.edit();
            if (storedSbin == Integer.MIN_VALUE) editor.remove(binKey);
            else editor.putInt(binKey, storedSbin);
            if (hadGrouping) editor.putBoolean(groupingKey, previousGrouping);
            else editor.remove(groupingKey);
            if (hadGap) editor.putInt(gapKey, previousGap);
            else editor.remove(gapKey);
            editor.commit();
            state.clearSelection();
            model.clear();
            if (file.exists()) assertTrue(file.delete());
        }
    }

    @SdkSuppress(minSdkVersion = 29)
    @Test public void staleSearchPeakAfterArchiveReplacementCannotOpenOldEvent() throws Exception {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String binKey = Constants.CONFIG.CONF_SPG_SBIN;
        int previousSbin = state.sbin;
        int storedSbin = prefs.getInt(binKey, Integer.MIN_VALUE);
        File oldFile = new File(app.getCacheDir(), "stale-peak-old-" + System.nanoTime() + ".aswf");
        File newFile = new File(app.getCacheDir(), "stale-peak-new-" + System.nanoTime() + ".aswf");
        model.clear();
        try {
            CancellationToken token = new CancellationToken();
            SpectrogramArchive oldArchive = recording(oldFile, token), newArchive = recording(newFile, token);
            AtomSpectraSpectrogramData newPage = SpectrogramBins.window(newArchive, 0, 6400, 16, token, p -> {});
            model.replace(SpectrogramBins.window(oldArchive, 0, 6400, 16, token, p -> {}), oldArchive, 0);
            state.onNewRecording(oldArchive.id);
            state.setSbin(16, prefs);
            state.clearSelection();
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                AtomicReference<Context> localized = new AtomicReference<>();
                AtomicReference<View> staleDialog = new AtomicReference<>();
                screen.onActivity(a -> {
                    localized.set(a);
                    a.findViewById(R.id.spgSearch).performClick();
                });
                Context ui = localized.get();
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    View stale = topWindow();
                    staleDialog.set(stale);
                    View peak = find(stale, ui.getString(R.string.search_peak_rate, ""));
                    assertNotNull(peak);
                    model.replace(newPage, newArchive, 0);
                    a.showLiveTail();
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertSame(newArchive, plot.getSnapshot().source);
                    peak.performClick();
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
                });
            }
        } finally {
            state.sbin = previousSbin;
            android.content.SharedPreferences.Editor editor = prefs.edit();
            if (storedSbin == Integer.MIN_VALUE) editor.remove(binKey);
            else editor.putInt(binKey, storedSbin);
            editor.commit();
            state.clearSelection();
            model.clear();
            if (oldFile.exists()) assertTrue(oldFile.delete());
            if (newFile.exists()) assertTrue(newFile.delete());
        }
    }
    @SdkSuppress(minSdkVersion = 29)
    @Test public void changedSliceInvalidatesStaleRegroupAndEventNavigation() throws Exception {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String groupingKey = "spg_group_bursts", gapKey = "spg_burst_gap_seconds";
        int previousSbin = state.sbin;
        boolean hadGrouping = prefs.contains(groupingKey), previousGrouping = prefs.getBoolean(groupingKey, true);
        boolean hadGap = prefs.contains(gapKey);
        int previousGap = prefs.getInt(gapKey, SpectrogramEvents.DEFAULT_GAP_SECONDS);
        File file = new File(app.getCacheDir(), "search-bounds-" + System.nanoTime() + ".aswf");
        model.clear();
        try {
            CancellationToken token = new CancellationToken();
            SpectrogramArchive archive = recording(file, token);
            model.replace(archive.window(0, 6400, token, p -> {}), archive, 0); state.onNewRecording(archive.id);
            AtomSpectraSpectrogramData.Snapshot page = model.takeSnapshot();
            state.setSelection(page.project(0), page.project(0), page.project(3300), page.project(3399));
            state.selectRegion(false);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                AtomicReference<Context> localized = new AtomicReference<>();
                screen.onActivity(a -> { localized.set(a); a.findViewById(R.id.spgSearch).performClick(); });
                Context ui = localized.get();
                String oldScope = ui.getString(R.string.search_slice, 3301, 3400);
                click(oldScope);
                click(ui.getString(R.string.search_start));
                click(ui.getString(R.string.event_open));
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertEquals(3333, plot.sliceFirst()); assertEquals(3333, plot.sliceLast());
                    assertEquals(View.VISIBLE, a.findViewById(R.id.eventNav).getVisibility());
                    AtomSpectraSpectrogramData.Snapshot current = model.takeSnapshot();
                    state.fgLeftBound = current.project(100); state.fgRightBound = current.project(200);
                    a.showLiveTail();
                    assertEquals(100, plot.sliceFirst()); assertEquals(200, plot.sliceLast());
                    assertNotEquals(View.VISIBLE, a.findViewById(R.id.eventNav).getVisibility());
                    a.findViewById(R.id.spgSearch).performClick();
                });
                click(ui.getString(R.string.search_edit));
                screen.onActivity(a -> {
                    View root = topWindow();
                    View start = find(root, ui.getString(R.string.search_start));
                    assertNotNull(start);
                    assertNull(find(root, ui.getString(R.string.search_regroup)));
                    start.performClick();
                    assertNotNull(findText(root, ui.getString(R.string.search_running)));
                    assertNull(findText(root, ui.getString(R.string.search_edit)));
                });
                click(ui.getString(R.string.search_edit));
                String newScope = ui.getString(R.string.search_slice, 101, 201);
                screen.onActivity(a -> {
                    View root = topWindow();
                    android.widget.RadioButton slice = root.findViewById(R.id.searchSlice);
                    assertEquals(View.VISIBLE, slice.getVisibility()); assertTrue(slice.isChecked());
                    assertEquals(newScope, slice.getText().toString());
                    assertNull(findText(root, oldScope));
                });
                click("×");
            }
        } finally {
            state.sbin = previousSbin;
            android.content.SharedPreferences.Editor editor = prefs.edit();
            if (hadGrouping) editor.putBoolean(groupingKey, previousGrouping); else editor.remove(groupingKey);
            if (hadGap) editor.putInt(gapKey, previousGap); else editor.remove(gapKey);
            editor.commit();
            state.clearSelection(); model.clear();
            if (file.exists()) assertTrue(file.delete());
        }
    }
    @SdkSuppress(minSdkVersion = 29)
    @Test public void tabletSearchResultsKeepFullWidthListDetailAndHorizontalActions() throws Exception {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String groupingKey = "spg_group_bursts", gapKey = "spg_burst_gap_seconds";
        int previousSbin = state.sbin, previousGap = prefs.getInt(gapKey, SpectrogramEvents.DEFAULT_GAP_SECONDS);
        boolean hadGrouping = prefs.contains(groupingKey), previousGrouping = prefs.getBoolean(groupingKey, true), hadGap = prefs.contains(gapKey);
        File file = new File(app.getCacheDir(), "search-tablet-" + System.nanoTime() + ".aswf");
        model.clear();
        try {
            CancellationToken token = new CancellationToken();
            SpectrogramArchive archive = recording(file, token);
            model.replace(archive.window(0, 6400, token, p -> {}), archive, 0);
            state.onNewRecording(archive.id);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                AtomicReference<Context> localized = new AtomicReference<>();
                screen.onActivity(a -> { localized.set(a); a.findViewById(R.id.spgSearch).performClick(); });
                Context ui = localized.get();
                click(ui.getString(R.string.search_start));
                click(ui.getString(R.string.search_edit));
                click("×");
                click("×");
                screen.onActivity(a -> {
                    android.content.res.Configuration config = a.getResources().getConfiguration();
                    int width = config.screenWidthDp, height = config.screenHeightDp;
                    try {
                        config.screenWidthDp = 520;
                        config.screenHeightDp = 480;
                        a.findViewById(R.id.spgSearch).performClick();
                    } finally {
                        config.screenWidthDp = width;
                        config.screenHeightDp = height;
                    }
                });
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    View window = topWindow();
                    View edit = find(window, ui.getString(R.string.search_edit));
                    View retry = find(window, ui.getString(R.string.search_new));
                    assertNotNull(edit); assertNotNull(retry);
                    android.widget.LinearLayout actions = (android.widget.LinearLayout) edit.getParent();
                    assertSame(actions, retry.getParent());
                    assertEquals(android.widget.LinearLayout.HORIZONTAL, actions.getOrientation());
                    assertTrue(edit.isClickable() && edit.isFocusable());
                    assertTrue(retry.isClickable() && retry.isFocusable());
                    assertEquals(ui.getString(R.string.search_retry), retry.getContentDescription().toString());
                    assertTrue(edit.getHeight() > 0 && retry.getHeight() > 0);
                    android.widget.LinearLayout root = (android.widget.LinearLayout) actions.getParent(); assertEquals(android.widget.LinearLayout.VERTICAL, root.getOrientation());
                    TextView detail = null; android.widget.ListView list = null;
                    for (int i = 0; i < root.getChildCount(); i++) {
                        View child = root.getChildAt(i);
                        if (child instanceof TextView) detail = (TextView) child;
                        else if (child instanceof android.widget.ListView) list = (android.widget.ListView) child;
                    }
                    assertNotNull(detail); assertNotNull(list);
                    assertTrue(detail.isShown() && detail.getWidth() > 0 && detail.getHeight() > 0);
                    assertTrue(detail.getText().toString().contains(ui.getString(R.string.spg_whole, 6400L)));
                    assertTrue(list.isShown() && list.getWidth() > 0);
                    assertTrue(list.getHeight() > 0 && list.getAdapter().getCount() > 0);
                    android.widget.LinearLayout.LayoutParams lp = (android.widget.LinearLayout.LayoutParams) list.getLayoutParams();
                    assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, lp.width);
                    assertEquals(0, lp.height);
                    assertEquals(1f, lp.weight, 0f);
                });
            }
        } finally {
            state.sbin = previousSbin; state.clearSelection();
            android.content.SharedPreferences.Editor editor = prefs.edit();
            if (hadGrouping) editor.putBoolean(groupingKey, previousGrouping); else editor.remove(groupingKey);
            if (hadGap) editor.putInt(gapKey, previousGap); else editor.remove(gapKey);
            assertTrue(editor.commit());
            model.clear();
            if (file.exists()) assertTrue(file.delete());
        }
    }

    @Test @SdkSuppress(minSdkVersion = 29)
    public void searchOpenedBeforeFirstFrameOffersOnlyTheWholeArchive() throws Exception {
        File file = new File(app.getCacheDir(), "first-frame-" + System.nanoTime() + ".aswf");
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        androidx.test.runner.lifecycle.ActivityLifecycleMonitor monitor =
                androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance();
        AtomicReference<View> opened = new AtomicReference<>();
        androidx.test.runner.lifecycle.ActivityLifecycleCallback callback = (activity, stage) -> {
            if (!(activity instanceof AtomSpectraSpectrogram)
                    || stage != androidx.test.runner.lifecycle.Stage.CREATED) return;
            AtomSpectraSpectrogram host = (AtomSpectraSpectrogram) activity;
            AtomSpectraSpectrogramView plot = host.findViewById(R.id.viewSpectrogram);
            if (plot.getSnapshot() == null && host.findViewById(R.id.spgSearch).performClick()) opened.set(topWindow());
        };
        model.clear();
        try {
            CancellationToken token = new CancellationToken();
            writeEventRecording(file, 64, 64, 32, 1000000L);
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(file, 8, token));
            model.replace(archive.window(0, 64, token, p -> {}), archive, 0);
            SpectrogramUIViewState.instance.onNewRecording(archive.id);
            monitor.addLifecycleCallback(callback);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> {
                    View root = opened.get();
                    assertNotNull(root);
                    assertTrue(root.isAttachedToWindow());
                    android.widget.RadioButton whole = root.findViewById(R.id.searchWhole);
                    assertTrue(whole.isChecked());
                    assertEquals(a.getString(R.string.spg_whole, 64L), whole.getText().toString());
                    assertEquals(View.GONE, root.findViewById(R.id.searchSlice).getVisibility());
                    assertEquals(View.VISIBLE, root.findViewById(R.id.searchSliceHint).getVisibility());
                    assertEquals(View.GONE, root.findViewById(R.id.searchPeakRate).getVisibility());
                    assertTrue(findText(root, "×").performClick());
                });
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertSame(archive, plot.getSnapshot().source);
                    assertTrue(plot.visiblePeak() >= 0);
                    a.findViewById(R.id.spgSearch).performClick();
                });
                screen.onActivity(a -> assertEquals(View.VISIBLE,
                        topWindow().findViewById(R.id.searchPeakRate).getVisibility()));
                click("×");
            }
        } finally {
            monitor.removeLifecycleCallback(callback);
            model.clear();
            if (file.exists()) assertTrue(file.delete());
        }
    }

    @SdkSuppress(minSdkVersion = 29)
    @Test public void searchOptionsOnUnrefreshedArchiveHidePeakFromPreviousSnapshot() throws Exception {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String binKey = Constants.CONFIG.CONF_SPG_SBIN;
        int previousSbin = state.sbin;
        int storedSbin = prefs.getInt(binKey, Integer.MIN_VALUE);
        File oldFile = new File(app.getCacheDir(), "search-source-old-" + System.nanoTime() + ".aswf");
        File newFile = new File(app.getCacheDir(), "search-source-new-" + System.nanoTime() + ".aswf");
        model.clear();
        try {
            CancellationToken token = new CancellationToken();
            SpectrogramArchive oldArchive = recording(oldFile, token), newArchive = new SpectrogramArchive();
            writeEventRecording(newFile, 600, 64, 32, 1000000L);
            newArchive.append(new SpectrogramArchive.Part(newFile, 8, token));
            model.replace(SpectrogramBins.window(oldArchive, 0, 6400, 16, token, p -> {}), oldArchive, 0);
            state.onNewRecording(oldArchive.id);
            state.sbin = 16;
            AtomSpectraSpectrogramData nextPage = newArchive.window(0, 600, token, p -> {});
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertEquals(3333, plot.visiblePeak());
                    model.replace(nextPage, newArchive, 0);
                    a.findViewById(R.id.spgSearch).performClick();
                });
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertSame(oldArchive, plot.getSnapshot().source);
                    assertSame(newArchive, model.archive());
                    assertNotNull(newArchive.search);
                    View root = topWindow();
                    assertEquals(View.GONE, root.findViewById(R.id.searchSlice).getVisibility());
                    assertEquals(View.VISIBLE, root.findViewById(R.id.searchSliceHint).getVisibility());
                    android.widget.RadioButton whole = root.findViewById(R.id.searchWhole);
                    assertEquals(View.VISIBLE, whole.getVisibility()); assertTrue(whole.isChecked());
                    assertEquals(View.GONE, root.findViewById(R.id.searchPeakRate).getVisibility());
                });
                click("×");
            }
        } finally {
            state.sbin = previousSbin;
            android.content.SharedPreferences.Editor editor = prefs.edit();
            if (storedSbin == Integer.MIN_VALUE) editor.remove(binKey);
            else editor.putInt(binKey, storedSbin);
            assertTrue(editor.commit());
            state.clearSelection();
            model.clear();
            if (oldFile.exists()) assertTrue(oldFile.delete());
            if (newFile.exists()) assertTrue(newFile.delete());
        }
    }

    private void graphButtons(View view, List<View> found) {
        if (view.getId() == R.id.hitGraph && view.isShown()) found.add(view);
        if (view instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++)
            graphButtons(((ViewGroup) view).getChildAt(i), found);
    }

    @SdkSuppress(minSdkVersion = 29)
    @Test public void staleTrendDismissKeepsNewGraphSelectionAndResults() throws Exception {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String binKey = Constants.CONFIG.CONF_SPG_SBIN, groupingKey = "spg_group_bursts";
        int previousSbin = state.sbin, storedSbin = prefs.getInt(binKey, Integer.MIN_VALUE);
        boolean hadGrouping = prefs.contains(groupingKey), previousGrouping = prefs.getBoolean(groupingKey, true);
        File file = new File(app.getCacheDir(), "trend-dismiss-" + System.nanoTime() + ".aswf");
        model.clear();
        try {
            assertTrue(prefs.edit().putBoolean(groupingKey, false).commit());
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 128)) {
                for (int i = 0; i < 360; i++) {
                    long[] counts = new long[128];
                    counts[1] = i == 230 || i == 232 ? 800 : 10;
                    counts[20] = 100 + i; counts[100] = 300 + 2 * i;
                    writer.write(counts, 60000000);
                }
                writer.complete();
            }
            CancellationToken token = new CancellationToken();
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(file, 8, token));
            model.replace(SpectrogramBins.window(archive, 0, 360, 1, token, p -> {}), archive, 0);
            state.onNewRecording(archive.id); state.setSbin(1, prefs);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                AtomicReference<Context> localized = new AtomicReference<>();
                screen.onActivity(a -> { localized.set(a); a.findViewById(R.id.spgSearch).performClick(); });
                Context ui = localized.get(); click(ui.getString(R.string.search_start)); click(ui.getString(R.string.search_lines));
                List<View> graphs = new ArrayList<>();
                screen.onActivity(a -> {
                    for (View root : WindowInspector.getGlobalWindowViews()) graphButtons(root, graphs);
                    assertEquals(2, graphs.size()); assertTrue(graphs.get(0).performClick());
                });
                selectTrendPoint(false);
                screen.recreate();
                selectTrendPoint(true);
                AtomicReference<String> first = new AtomicReference<String>(), second = new AtomicReference<String>(); AtomicReference<View> oldBack = new AtomicReference<>();
                graphs.clear();
                screen.onActivity(a -> {
                    first.set(trend(topWindow()).getContentDescription().toString());
                    for (View root : WindowInspector.getGlobalWindowViews()) {
                        graphButtons(root, graphs);
                        if (trend(root) != null) oldBack.set(find(root, "‹"));
                    }
                    assertEquals(2, graphs.size()); assertNotNull(oldBack.get());
                    // Android queues the dismiss listener. Open the other row in the same turn.
                    assertTrue(oldBack.get().performClick());
                    assertFalse(oldBack.get().isAttachedToWindow());
                    assertTrue(graphs.get(1).performClick());
                });
                instrumentation.waitForIdleSync();
                selectTrendPoint(true);
                screen.onActivity(a -> second.set(trend(topWindow()).getContentDescription().toString()));
                assertNotEquals(first.get(), second.get());
                screen.recreate();
                selectTrendPoint(true);
                screen.onActivity(a -> assertEquals(second.get(), trend(topWindow()).getContentDescription().toString()));
                click("‹");
                screen.onActivity(a -> { assertNull(trend(topWindow())); assertNotNull(find(topWindow(), ui.getString(R.string.search_graph))); });
            }
        } finally {
            state.sbin = previousSbin; android.content.SharedPreferences.Editor editor = prefs.edit();
            if (storedSbin == Integer.MIN_VALUE) editor.remove(binKey); else editor.putInt(binKey, storedSbin);
            if (hadGrouping) editor.putBoolean(groupingKey, previousGrouping); else editor.remove(groupingKey);
            editor.commit(); state.clearSelection(); model.clear(); if (file.exists()) assertTrue(file.delete());
        }
    }

    private void replaceSearchPage(AtomSpectraSpectrogram activity, SpectrogramArchive archive,
                                   AtomSpectraSpectrogramData window) {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        state.onNewRecording(archive.id, archive);
        AtomSpectraSpectrogramData.instance.replace(window, archive, 0);
        activity.showLiveTail();
        AtomSpectraSpectrogramData.Snapshot page = AtomSpectraSpectrogramData.instance.takeSnapshot();
        state.setSelection(page.project(10), page.project(20), page.project(100), page.project(150));
        state.selectRegion(false);
        state.selectRegion(true);
    }

    private void assertSearchPageUnchanged(AtomSpectraSpectrogram activity, SpectrogramArchive archive) {
        AtomSpectraSpectrogramView plot = activity.findViewById(R.id.viewSpectrogram);
        AtomSpectraSpectrogramData.Snapshot page = plot.getSnapshot();
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        assertSame(archive, page.source);
        assertEquals(archive.total, page.rowCount());
        assertNull(archive.search);
        assertTrue(state.fgSelected && state.bgSelected);
        assertEquals(10, page.globalRow(state.bgLeftBound));
        assertEquals(20, page.globalRow(state.bgRightBound));
        assertEquals(100, page.globalRow(state.fgLeftBound));
        assertEquals(150, page.globalRow(state.fgRightBound));
        assertNotEquals(View.VISIBLE, activity.findViewById(R.id.eventNav).getVisibility());
    }

    @Test @SdkSuppress(minSdkVersion = 29)
    public void pendingSearchAfterArchiveReplacementClosesOnCompletionAndKeepsNewSession() throws Exception {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        File oldFile = new File(app.getCacheDir(), "pending-old-" + System.nanoTime() + ".aswf");
        File newFile = new File(app.getCacheDir(), "pending-new-" + System.nanoTime() + ".aswf");
        model.clear();
        try {
            CancellationToken token = new CancellationToken();
            SpectrogramArchive oldArchive = recording(oldFile, token);
            SpectrogramArchive nextArchive = new SpectrogramArchive();
            writeEventRecording(newFile, 600, 64, 17, 1000000L);
            nextArchive.append(new SpectrogramArchive.Part(newFile, 8, token));
            AtomSpectraSpectrogramData nextPage = nextArchive.window(0, 600, token, p -> {});
            model.replace(oldArchive.window(0, 6400, token, p -> {}), oldArchive, 0);
            SpectrogramUIViewState.instance.onNewRecording(oldArchive.id);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                CountDownLatch closed = new CountDownLatch(1);
                screen.onActivity(a -> a.findViewById(R.id.spgSearch).performClick());
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    View dialog = topWindow();
                    View start = find(dialog, a.getString(R.string.search_start));
                    assertNotNull(start);
                    dialog.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                        @Override public void onViewAttachedToWindow(View v) {}
                        @Override public void onViewDetachedFromWindow(View v) { closed.countDown(); }
                    });
                    assertTrue(start.performClick());
                    assertNotNull(findText(dialog, a.getString(R.string.search_running)));
                    // No completion can be delivered until this UI callback returns.
                    replaceSearchPage(a, nextArchive, nextPage);
                });
                assertTrue("Previous search stayed open", closed.await(10, TimeUnit.SECONDS));
                screen.onActivity(a -> assertSearchPageUnchanged(a, nextArchive));
            }
        } finally {
            SpectrogramUIViewState.instance.clearSelection();
            model.clear();
            if (oldFile.exists()) assertTrue(oldFile.delete());
            if (newFile.exists()) assertTrue(newFile.delete());
        }
    }

    private View burstComparison(View root, Context ui, boolean last) {
        View header = find(root, ui.getString(R.string.search_order));
        assertNotNull(header);
        android.widget.ListView list = (android.widget.ListView) header.getParent();
        // Results can extend beyond the viewport. Bind a card with the real adapter.
        View selected = null;
        for (int i = 0; i < list.getAdapter().getCount(); i++) {
            View card = list.getAdapter().getView(i, null, list);
            TextView compare = card.findViewById(R.id.hitCompare);
            if (compare != null && ui.getString(R.string.search_compare_tip).contentEquals(compare.getText())) {
                selected = compare;
                if (!last) break;
            }
        }
        assertNotNull(selected);
        return selected;
    }

    @Test @SdkSuppress(minSdkVersion = 29)
    public void repeatedComparisonUsesAnotherEventAndStaleCompareAfterReplacementClosesSearch() throws Exception {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        File fileA = new File(app.getCacheDir(), "compare-a-" + System.nanoTime() + ".aswf");
        File fileB = new File(app.getCacheDir(), "compare-b-" + System.nanoTime() + ".aswf");
        model.clear();
        try {
            CancellationToken token = new CancellationToken();
            SpectrogramArchive one = recording(fileA, token);
            SpectrogramArchive archive = recording(fileB, token);
            archive.append(one.snapshot().get(0));
            SpectrogramArchive replacement = new SpectrogramArchive();
            replacement.append(new SpectrogramArchive.Part(fileB, 8, token));
            AtomSpectraSpectrogramData newPage = replacement.window(0, 6400, token, p -> {});
            assertEquals(12800, archive.total);
            model.replace(archive.window(0, 12800, token, p -> {}), archive, 0);
            SpectrogramUIViewState.instance.onNewRecording(archive.id);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                AtomicReference<Context> ui = new AtomicReference<>();
                screen.onActivity(a -> {
                    ui.set(a);
                    a.findViewById(R.id.spgSearch).performClick();
                });
                click(ui.get().getString(R.string.search_start));
                click(ui.get().getString(R.string.search_edit));
                click("×");
                screen.onActivity(a -> assertTrue(burstComparison(topWindow(), a, false).performClick()));
                instrumentation.waitForIdleSync();
                SpectrogramCompareDialog.State first = archive.search.comparison;
                assertNotNull(first);
                assertTrue(archive.search.comparisonShowing);
                instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
                instrumentation.waitForIdleSync();
                assertFalse(archive.search.comparisonShowing);
                screen.recreate();
                instrumentation.waitForIdleSync();
                AtomicReference<View> stale = new AtomicReference<>(), action = new AtomicReference<>();
                screen.onActivity(a -> {
                    assertFalse(archive.search.comparisonShowing);
                    stale.set(topWindow());
                    action.set(burstComparison(stale.get(), a, true));
                    assertTrue(action.get().performClick());
                });
                instrumentation.waitForIdleSync();
                SpectrogramCompareDialog.State second = archive.search.comparison;
                assertTrue(archive.search.comparisonShowing);
                assertNotSame(first, second);
                assertNotEquals(first.hit.range.first, second.hit.range.first);
                assertSame(second.hit.after, second.foreground);
                instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    assertFalse(archive.search.comparisonShowing);
                    replaceSearchPage(a, replacement, newPage);
                    assertTrue(action.get().performClick());
                });
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    assertFalse(stale.get().isAttachedToWindow());
                    assertSearchPageUnchanged(a, replacement);
                    assertNull(find(topWindow(), a.getString(R.string.spv_fit)));
                });
            }
        } finally {
            SpectrogramUIViewState.instance.clearSelection();
            model.clear();
            if (fileA.exists()) assertTrue(fileA.delete());
            if (fileB.exists()) assertTrue(fileB.delete());
        }
    }

    @Test @SdkSuppress(minSdkVersion = 29)
    public void eventNavigationGuardsMissingReplacedEmptyAndPartialSelection() throws Exception {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String binKey = Constants.CONFIG.CONF_SPG_SBIN;
        int previousSbin = state.sbin, storedSbin = prefs.getInt(binKey, Integer.MIN_VALUE);
        boolean autoScroll = state.autoScroll, fitTime = state.fitTime;
        File file = new File(app.getCacheDir(), "event-nav-" + System.nanoTime() + ".aswf"), other = new File(app.getCacheDir(), "event-nav-next-" + System.nanoTime() + ".aswf");
        model.clear();
        try {
            CancellationToken token = new CancellationToken();
            writeEventRecording(file, 600, 64, 32, 1000000L);
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(file, 8, token));
            SpectrogramEventSearch found = new SpectrogramEventSearch(new SpectrogramEventSearch.Options(true, false, 1, false, 0, 599)); found.scan(archive, token, (p, c) -> {});
            assertEquals(2, found.hits.size());
            assertEquals(0, found.hits.get(0).range.first);
            assertEquals(599, found.hits.get(1).range.first);
            SpectrogramSearchDialog.State route = new SpectrogramSearchDialog.State();
            route.setRoute(new SpectrogramEvents(found.hits, 0), 0, found.hits.get(0));
            archive.search = route;
            model.replace(SpectrogramBins.window(archive, 0, 600, 1, token, p -> {}), archive, 0);
            SpectrogramArchive nextArchive = recording(other, token); AtomSpectraSpectrogramData nextPage = nextArchive.window(0, 6400, token, p -> {}); state.onNewRecording(archive.id); state.setSbin(1, prefs);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    SpectrogramUIViewState s = SpectrogramUIViewState.instance;
                    AtomSpectraSpectrogramData.Snapshot page = plot.getSnapshot();
                    s.autoScroll = false;
                    s.selectRegion(false);
                    s.fgLeftBound = page.project(0);
                    s.fgRightBound = page.project(0);
                    a.showLiveTail();
                    View nav = a.findViewById(R.id.eventNav), prev = a.findViewById(R.id.eventPrevious), next = a.findViewById(R.id.eventNext);
                    assertEquals(View.VISIBLE, nav.getVisibility());
                    assertEquals(0, plot.sliceFirst());
                    assertEquals(0, plot.sliceLast());
                    assertTrue(prev.performClick());
                    assertEquals(0, plot.sliceFirst());
                    assertTrue(next.performClick());
                    assertEquals(599, plot.sliceFirst());
                    assertEquals(599, plot.sliceLast());
                    assertTrue(next.performClick());
                    assertEquals(599, plot.sliceFirst());
                    assertTrue(prev.performClick());
                    assertEquals(0, plot.sliceFirst());
                    assertEquals(View.VISIBLE, nav.getVisibility());
                    s.fgLeftBound = page.project(598);
                    s.fgRightBound = page.project(599);
                    a.showLiveTail();
                    assertEquals(598, plot.sliceFirst());
                    assertEquals(599, plot.sliceLast());
                    assertNotEquals(View.VISIBLE, nav.getVisibility());
                    // The cursor is still at the first event. A queued Previous must not
                    // overwrite an independently edited range when no previous hit exists.
                    assertTrue(prev.performClick());
                    assertEquals(0, route.index());
                    assertEquals(598, plot.sliceFirst());
                    assertEquals(599, plot.sliceLast());
                    assertNotEquals(View.VISIBLE, nav.getVisibility());
                    s.fgLeftBound = page.project(0);
                    s.fgRightBound = page.project(1);
                    a.showLiveTail();
                    assertEquals(1, plot.sliceLast());
                    assertNotEquals(View.VISIBLE, nav.getVisibility());
                    s.fgLeftBound = page.project(0);
                    s.fgRightBound = page.project(0);
                    a.showLiveTail();
                    assertEquals(View.VISIBLE, nav.getVisibility());
                    // Navigation alone can keep the selected event in view across rotation.
                    plot.alignTop(page.atRow(0));
                    assertTrue(nav.isShown());
                    boolean preview = s.previewVisible;
                    try {
                        s.previewVisible = false;
                        android.os.Bundle saved = new android.os.Bundle();
                        a.onSaveInstanceState(saved);
                        assertEquals(archive.id, saved.getString("viewportArchive"));
                        assertTrue(saved.getBoolean("viewportSlice"));
                    } finally { s.previewVisible = preview; }
                    archive.search = null;
                    assertTrue(next.performClick());
                    assertEquals(0, plot.sliceFirst());
                    nextArchive.search = route;
                    model.replace(nextPage, nextArchive, 0);
                    assertTrue(next.performClick());
                    assertEquals(0, plot.sliceFirst());
                    // A second viewer has already selected a row in the replacement.
                    // The old activity still shows its own archive until the broadcast.
                    AtomSpectraSpectrogramData.Snapshot newer = model.takeSnapshot();
                    s.onNewRecording(nextArchive.id);
                    s.selectRegion(false);
                    s.fgLeftBound = s.fgRightBound = newer.project(0);
                    try {
                        s.previewVisible = false;
                        android.os.Bundle stale = new android.os.Bundle();
                        a.onSaveInstanceState(stale);
                        assertEquals(archive.id, stale.getString("viewportArchive"));
                        assertFalse(stale.getBoolean("viewportSlice", true));
                        assertEquals(0, newer.globalRow(s.fgLeftBound));
                    } finally { s.previewVisible = preview; }
                    assertEquals(0, route.index());
                    model.clear();
                    assertTrue(next.performClick());
                    assertEquals(0, plot.sliceFirst());
                    a.showLiveTail();
                    assertNotEquals(View.VISIBLE, a.findViewById(R.id.eventNav).getVisibility());
                    assertTrue(a.findViewById(R.id.eventCurrent).performClick());
                    assertNull(findText(topWindow(), a.getString(R.string.search_start)));
                    SpectrogramArchive empty = new SpectrogramArchive();
                    model.replace(new AtomSpectraSpectrogramData(), empty, 0);
                    a.showLiveTail();
                    assertTrue(a.findViewById(R.id.eventCurrent).performClick());
                    assertNull(empty.search);
                    assertNull(findText(topWindow(), a.getString(R.string.search_start)));
                });
            }
        } finally {
            model.clear();
            SpectrogramUIViewState.instance.clearSelection();
            SpectrogramUIViewState.instance.sbin = previousSbin;
            SpectrogramUIViewState.instance.autoScroll = autoScroll;
            SpectrogramUIViewState.instance.fitTime = fitTime;
            if (storedSbin == Integer.MIN_VALUE) prefs.edit().remove(binKey).commit();
            else prefs.edit().putInt(binKey, storedSbin).commit();
            if (file.exists()) assertTrue(file.delete());
            if (other.exists()) assertTrue(other.delete());
        }
    }

    @Test @SdkSuppress(minSdkVersion = 29)
    public void driftRangeEventNavigationShowsBandAndAccessibleLabels() throws Exception {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String binKey = Constants.CONFIG.CONF_SPG_SBIN;
        int previousSbin = state.sbin, storedSbin = prefs.getInt(binKey, Integer.MIN_VALUE);
        boolean autoScroll = state.autoScroll, fitTime = state.fitTime;
        File file = new File(app.getCacheDir(), "event-drift-" + System.nanoTime() + ".aswf");
        model.clear();
        try {
            CancellationToken token = new CancellationToken();
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 128)) {
                for (int i = 0; i < 360; i++) {
                    long[] counts = new long[128];
                    int hour = i / 60;
                    counts[20] = counts[21] = 17 + hour;
                    counts[19] = Math.max(0, 13 - 3 * hour);
                    writer.write(counts, 60000000L);
                }
                writer.complete();
            }
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(file, 8, token));
            SpectrogramEventSearch found = new SpectrogramEventSearch(new SpectrogramEventSearch.Options(false, true, 1, false, 0, 359)); found.scan(archive, token, (p, c) -> {});
            assertEquals(1, found.hits.size());
            SpectrogramEventSearch.Hit hit = found.hits.get(0);
            assertTrue(hit.drift && hit.growth);
            assertEquals(20, hit.low);
            assertEquals(21, hit.high);
            assertEquals(128, hit.channels);
            SpectrogramSearchDialog.State route = new SpectrogramSearchDialog.State();
            route.setRoute(new SpectrogramEvents(found.hits, 0), 0, hit);
            archive.search = route;
            model.replace(SpectrogramBins.window(archive, 0, 360, 1, token, p -> {}), archive, 0); state.onNewRecording(archive.id); state.setSbin(1, prefs);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramData.Snapshot page = ((AtomSpectraSpectrogramView) a.findViewById(R.id.viewSpectrogram)).getSnapshot();
                    SpectrogramUIViewState s = SpectrogramUIViewState.instance;
                    s.autoScroll = false;
                    s.fgLeftBound = page.project(hit.range.first);
                    s.fgRightBound = page.project(hit.range.last);
                    s.selectRegion(false);
                    a.showLiveTail();
                    assertEquals(View.VISIBLE, a.findViewById(R.id.eventNav).getVisibility());
                    TextView current = a.findViewById(R.id.eventCurrent);
                    String label = a.getString(R.string.search_index, a.getString(R.string.search_drift), 1, 1);
                    String band = a.getString(R.string.event_band, hit.low, hit.high);
                    assertEquals(a.getString(R.string.spg_event_navigation, label, band, a.getString(R.string.search_time_order)), current.getText().toString());
                    assertEquals(a.getString(R.string.spg_event_description, label, band, a.getString(R.string.search_return)), current.getContentDescription().toString());
                });
            }
        } finally {
            model.clear();
            state.clearSelection();
            state.sbin = previousSbin;
            state.autoScroll = autoScroll;
            state.fitTime = fitTime;
            if (storedSbin == Integer.MIN_VALUE) prefs.edit().remove(binKey).commit();
            else prefs.edit().putInt(binKey, storedSbin).commit();
            if (file.exists()) assertTrue(file.delete());
        }
    }
    @Test @SdkSuppress(minSdkVersion = 29) public void failedSearchAndGrownArchiveWithChangedGapKeepFreshSearchState() throws Exception {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance; SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app); String groupingKey = "spg_group_bursts";
        boolean hadGrouping = prefs.contains(groupingKey), previousGrouping = prefs.getBoolean(groupingKey, true);
        File file = new File(app.getCacheDir(), "search-failed-grown-" + System.nanoTime() + ".aswf"); model.clear();
        try {
            assertTrue(prefs.edit().putBoolean(groupingKey, true).commit()); CancellationToken token = new CancellationToken();
            SpectrogramArchive archive = recording(file, token); model.replace(archive.window(0, 6400, token, p -> {}), archive, 0); state.onNewRecording(archive.id);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                AtomicReference<Context> localized = new AtomicReference<>(); screen.onActivity(a -> { localized.set(a); a.findViewById(R.id.spgSearch).performClick(); });
                Context ui = localized.get(); assertTrue(file.delete());
                click(ui.getString(R.string.search_start)); click(ui.getString(R.string.search_title));
                screen.onActivity(a -> { View root = topWindow(); assertNotNull(findText(root, ui.getString(R.string.search_start))); assertNull(findText(root, ui.getString(R.string.search_running))); View close = findText(root, "×"); assertNotNull(close); assertTrue(close.performClick()); });
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> assertNull(findText(topWindow(), ui.getString(R.string.search_start))));
                recording(file, token); screen.onActivity(a -> a.findViewById(R.id.spgSearch).performClick());
                click(ui.getString(R.string.search_start)); click(ui.getString(R.string.search_edit));
                archive.append(new SpectrogramArchive.Part(file, 8, token)); click(ui.getString(R.string.search_group_bursts));
                screen.onActivity(a -> { View root = topWindow(), start = find(root, ui.getString(R.string.search_start)); assertNotNull(start); assertNull(find(root, ui.getString(R.string.search_regroup))); start.performClick(); assertNotNull(findText(root, ui.getString(R.string.search_running))); });
                click(ui.getString(R.string.search_edit)); click("×");
                screen.onActivity(a -> { a.findViewById(R.id.spgSearch).performClick(); a.findViewById(R.id.spgSearch).performClick(); });
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> { View root = topWindow(), edit = find(root, ui.getString(R.string.search_edit)); assertNotNull(edit); assertNotNull(find(root, ui.getString(R.string.search_new))); assertTrue(root.isAttachedToWindow() && edit.isShown() && edit.getWidth() > 0); assertNull(findText(root, ui.getString(R.string.search_running))); });
            }
        } finally {
            android.content.SharedPreferences.Editor editor = prefs.edit(); if (hadGrouping) editor.putBoolean(groupingKey, previousGrouping); else editor.remove(groupingKey); editor.commit();
            state.clearSelection(); model.clear(); if (file.exists()) assertTrue(file.delete());
        }
    }
    @Test @SdkSuppress(minSdkVersion = 29) public void twoBurstSeriesRevealFilterAndRestoredGapChooserKeepResultsState() throws Exception {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance; SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app); String groupingKey = "spg_group_bursts", gapKey = "spg_burst_gap_seconds";
        boolean hadGrouping = prefs.contains(groupingKey), previousGrouping = prefs.getBoolean(groupingKey, true), hadGap = prefs.contains(gapKey);
        int previousGap = prefs.getInt(gapKey, SpectrogramEvents.DEFAULT_GAP_SECONDS), previousSbin = state.sbin;
        File file = new File(app.getCacheDir(), "search-two-series-" + System.nanoTime() + ".aswf"); model.clear();
        try {
            assertTrue(prefs.edit().putBoolean(groupingKey, true).putInt(gapKey, 300).commit());
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 128)) {
                for (int row = 0; row < 360; row++) {
                    long[] counts = new long[128]; counts[1] = row == 230 || row == 232 ? 900 : row == 30 || row == 32 ? 800 : 10; counts[32] = 100 + row; counts[39] = 500 - row; writer.write(counts, 60000000);
                }
                writer.complete();
            }
            CancellationToken token = new CancellationToken(); SpectrogramArchive archive = new SpectrogramArchive(); archive.append(new SpectrogramArchive.Part(file, 8, token));
            model.replace(SpectrogramBins.window(archive, 0, 360, 1, token, p -> {}), archive, 0); state.onNewRecording(archive.id); state.sbin = 1;
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                AtomicReference<Context> localized = new AtomicReference<>(); screen.onActivity(a -> { localized.set(a); a.findViewById(R.id.spgSearch).performClick(); });
                Context ui = localized.get();
                click(ui.getString(R.string.search_start)); click(ui.getString(R.string.search_expand, 2)); click(ui.getString(R.string.search_member, 1, 2));
                screen.onActivity(a -> a.findViewById(R.id.eventNext).performClick());
                screen.onActivity(a -> a.findViewById(R.id.eventCurrent).performClick());
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> { View root = topWindow(); assertNotNull(find(root, ui.getString(R.string.search_collapse))); assertNotNull(find(root, ui.getString(R.string.search_expand, 2))); assertNotNull(find(root, ui.getString(R.string.search_member, 2, 2))); View spikes = find(root, ui.getString(R.string.search_spikes)); assertNotNull(spikes); spikes.performClick(); a.findViewById(R.id.eventPrevious).performClick(); View lines = findText(root, ui.getString(R.string.search_lines)); assertNotNull(lines); assertTrue(lines.performClick()); assertNull(find(root, ui.getString(R.string.search_collapse))); });
                assertEquals(0, archive.search.count());
                click(ui.getString(R.string.search_edit));
                screen.onActivity(a -> { View gap = topWindow().findViewById(R.id.searchGap); assertNotNull(gap); assertTrue(gap.performClick()); });
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> { assertNotNull(findText(topWindow(), ui.getString(R.string.search_gap_title))); View close = null; for (View root : WindowInspector.getGlobalWindowViews()) { View c = findText(root, "×"); if (c != null) { close = c; break; } } assertNotNull(close); assertTrue(close.performClick()); });
                screen.recreate();
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> { View root = topWindow(); assertNotNull(find(root, ui.getString(R.string.search_edit))); assertNull(findText(root, ui.getString(R.string.search_gap_title))); assertTrue(root.isAttachedToWindow()); });
            }
        } finally {
            android.content.SharedPreferences.Editor editor = prefs.edit(); if (hadGrouping) editor.putBoolean(groupingKey, previousGrouping); else editor.remove(groupingKey); if (hadGap) editor.putInt(gapKey, previousGap); else editor.remove(gapKey); editor.commit();
            state.sbin = previousSbin; state.clearSelection(); model.clear(); if (file.exists()) assertTrue(file.delete());
        }
    }
}
