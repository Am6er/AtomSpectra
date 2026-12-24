package org.fe57.atomspectra;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.view.View;
import android.view.MotionEvent;
import android.view.inspector.WindowInspector;
import android.widget.EditText;

import androidx.test.core.app.ActivityScenario;
import androidx.test.filters.SdkSuppress;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.*;

public class SpectrogramScreenTest {
    private final Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();

    @Test public void recordingFooterSeparatesRowsIntervalAndMarker() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            SpectrogramUIViewState state = SpectrogramUIViewState.instance;
            int previous = state.chartMask;
            try {
                for (String language : new String[]{"en", "ru"}) {
                    android.content.res.Configuration config =
                            new android.content.res.Configuration(app.getResources().getConfiguration());
                    config.setLocale(new java.util.Locale(language));
                    Context context = app.createConfigurationContext(config);
                    for (int mask : new int[]{0, SpectrogramChartsView.DEFAULT}) {
                        state.chartMask = mask;
                        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
                        data.addWindowSegment(android.net.Uri.EMPTY, 8, 0);
                        AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(context);
                        plot.layout(0, 0, 640, 480);
                        for (int rows = 0; rows <= 1; rows++) {
                            if (rows > 0) {
                                data.addDelta(new long[]{1,2,3}, 1, 1000, new double[]{0,1}, RowTelemetry.EMPTY);
                                AtomSpectraSpectrogramView.SelectionBound zero =
                                        AtomSpectraSpectrogramView.SelectionBound.zeroIndex();
                                state.setSelection(zero,zero,zero,zero);
                            }
                            plot.renderSpectrogram(data.takeSnapshot(),state,false);
                            for (int interval : new int[]{5, -120, 0}) {
                                plot.setRecordingState(interval > 0, Math.abs(interval));
                                FooterCanvas canvas = new FooterCanvas(context, rows, Math.abs(interval));
                                plot.draw(canvas);
                                assertFalse(canvas.rows.isEmpty());
                                assertFalse(canvas.interval.isEmpty());
                                assertTrue(canvas.rows + " overlaps " + canvas.interval,
                                        canvas.rows.bottom < canvas.interval.top);
                                assertTrue(canvas.interval.bottom <= plot.getHeight());
                                if (interval > 0) {
                                    assertFalse(canvas.marker.isEmpty());
                                    assertTrue(canvas.marker.top > canvas.rows.bottom);
                                    assertTrue(canvas.marker.right < canvas.interval.left);
                                }
                            }
                        }
                    }
                }
            } finally {
                state.chartMask = previous;
                state.clearSelection();
            }
        });
    }

    private static final class FooterCanvas extends android.graphics.Canvas {
        final android.graphics.Rect rows = new android.graphics.Rect();
        final android.graphics.Rect interval = new android.graphics.Rect();
        final android.graphics.RectF marker = new android.graphics.RectF();
        final String count, status;

        FooterCanvas(Context context, int n, int seconds) {
            super(android.graphics.Bitmap.createBitmap(640, 480, android.graphics.Bitmap.Config.ARGB_8888));
            count = context.getString(R.string.spectrogram_row_count, (long)n);
            status = seconds == 0 ? context.getString(R.string.spectrogram_delta_off)
                    : context.getString(R.string.spectrogram_delta_interval, seconds);
        }

        @Override public void drawText(String text, float x, float y, android.graphics.Paint paint) {
            if (count.equals(text) || status.equals(text)) {
                android.graphics.Rect bounds = count.equals(text) ? rows : interval;
                paint.getTextBounds(text,0,text.length(),bounds);
                bounds.offset(Math.round(x),Math.round(y));
            }
            super.drawText(text,x,y,paint);
        }

        @Override public void drawCircle(float x, float y, float radius, android.graphics.Paint paint) {
            if (paint.getColor() == android.graphics.Color.RED) marker.set(x-radius,y-radius,x+radius,y+radius);
            super.drawCircle(x,y,radius,paint);
        }
    }

    @Test public void sliceAndBackgroundRoundTripAsIndependentNativeSpectra() throws Exception {
        for (boolean background : new boolean[]{false, true}) {
            long[] counts = new long[1024];
            counts[88] = background ? 342 : 125;
            double[] coefficients = {0, background ? 1.23456789012345 : 1.76543210987654};
            SpectrogramRangeExporter.Sum sum = new SpectrogramRangeExporter.Sum();
            sum.add(counts, background ? 20000000 : 5500123, 1700000000000L, coefficients, "Meter");
            Spectrum original = sum.spectrum(app, background ? "A & B-bg" : "A & B");
            File file = File.createTempFile("slice", ".txt", app.getCacheDir());
            try {
                SpectrogramRangeExporter.writeNative(app, new OutputStreamWriter(
                        new FileOutputStream(file), StandardCharsets.UTF_8), original);
                SpectrumFileAS reader = new SpectrumFileAS();
                reader.loadSpectrum(android.net.Uri.fromFile(file), app);
                assertEquals(1, reader.spectrumCount());
                Spectrum loaded = reader.getSpectrum(0);
                assertArrayEquals(counts, loaded.getDataArray());
                assertEquals(original.getSpectrumTime(), loaded.getSpectrumTime(), 1e-9);
                assertEquals(original.getSpectrumDate(), loaded.getSpectrumDate());
                assertEquals(original.getSuffix(), loaded.getSuffix());
                assertArrayEquals(coefficients, loaded.getSpectrumCalibration().getCoeffArray(), 0);
            } finally { file.delete(); }
        }
    }

    @SdkSuppress(minSdkVersion = 29)
    @Test public void timelineAndSelectionsUseOriginalTimes() throws Exception {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        model.clear();
        File file = new File(app.getCacheDir(), "sample-" + System.nanoTime()+".aswf");
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        int previous = prefs.getInt(Constants.CONFIG.CONF_LOCALE_ID,0);
        int charts = prefs.getInt(SpectrogramUIViewState.CHARTS, SpectrogramChartsView.DEFAULT);
        boolean fromZero = prefs.getBoolean(SpectrogramUIViewState.CHARTS_FROM_ZERO, true);
        float portrait = prefs.getFloat("spg-split", 1f/3), landscape = prefs.getFloat("spg-split-wide", 1f/3);
        boolean preview = prefs.getBoolean(Constants.CONFIG.CONF_SPG_PREVIEW_VISIBLE,false);
        boolean bg = prefs.getBoolean(Constants.CONFIG.CONF_SPG_BACKGROUND_VISIBLE,true);
        int bin = prefs.getInt(Constants.CONFIG.CONF_SPG_SBIN,1);
        try {
            long base = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm",java.util.Locale.US)
                    .parse("2026-11-14 15:13").getTime();
            Random random = new Random(11);
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(),1024)) {
                for (int i=0; i<960; i++) {
                    long[] counts = new long[1024];
                    double t = i*.25;
                    double source = peak(t-83,5) + peak(t-30,1) + peak(t-101,.6) + peak(t-171,6);
                    for (int k=0;k<counts.length;k++) {
                        double e = k*1.76;
                        double rate = Math.exp(-e/330) * (1-Math.exp(-e/34))
                                + peak(e-1461,24) * (1+.3*Math.sin(t/4)) + .5*peak(e-238,13)
                                + source * (4*peak(e-662,17) + .5*peak(e-425,60));
                        counts[k] = Math.max(0, Math.round(15*rate + random.nextGaussian()*Math.sqrt(15*rate)));
                    }
                    java.util.Map<Integer, byte[]> fields = new java.util.LinkedHashMap<>();
                    fields.put(2, AswfRowMapper.number((float)(.09 + .08*source + .006*Math.sin(t*.6)
                            + .003*random.nextGaussian())));
                    fields.put(18, AswfRowMapper.number(760));
                    writer.write(aswf8.Spectrum.of((base+15000*(i+1))*10000L,15000000,1,i,255,
                            counts,new double[]{0,1.76},fields));
                }
                writer.complete();
            }
            SpectrogramArchive archive = new SpectrogramArchive();
            CancellationToken token = new CancellationToken();
            SpectrogramArchive.Part part = new SpectrogramArchive.Part(file,8,token);
            part.displayName = "b3-city-2026-11-14_15-13-00.aswf";
            archive.append(part);
            assertTrue(SpectrogramIntervals.hasOrderedTimes(archive));
            assertEquals(304,SpectrogramIntervals.find(archive,base+76*60000,true));
            assertEquals(371,SpectrogramIntervals.find(archive,base+93*60000,false));
            model.replace(archive.window(0,960,token,n -> {}),archive,0);
            prefs.edit().putInt(Constants.CONFIG.CONF_LOCALE_ID,1)
                    .putInt(SpectrogramUIViewState.CHARTS, SpectrogramChartsView.DEFAULT)
                    .remove(SpectrogramUIViewState.CHARTS_FROM_ZERO)
                    .remove("spg-split").remove("spg-split-wide").apply();
            state.onNewRecording(archive.id);
            state.fitTime=false;
            state.resetVerticalScroll(false);
            state.setSbin(2,prefs);
            state.setPreviewVisible(true,prefs);
            state.setBackgroundVisible(true,prefs);
            AtomSpectraSpectrogramData.Snapshot page = model.takeSnapshot();
            state.setSelection(page.project(464),page.project(531),page.project(304),page.project(371));
            state.selectRegion(false);
            state.selectRegion(true);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    plot.centerOn(plot.getSnapshot().atRow(420));
                    assertTrue(a.findViewById(R.id.spgLocation).isShown());
                    assertTrue(a.findViewById(R.id.spgPreviewPanel).isShown());
                    assertEquals(304,plot.sliceFirst());
                    assertEquals(531,plot.regionEdge(true,false));
                });
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                checkExportOptions(screen, archive);
                checkSidePanel(screen);
                screen.onActivity(a -> a.findViewById(R.id.spgLocation).performClick());
                AtomicBoolean submitted = new AtomicBoolean();
                long deadline = SystemClock.elapsedRealtime() + 5000;
                while (!submitted.get() && SystemClock.elapsedRealtime() < deadline) {
                    screen.onActivity(a -> {
                        for (View root : WindowInspector.getGlobalWindowViews()) {
                            ArrayList<View> fields = new ArrayList<>();
                            root.findViewsWithText(fields, a.getString(R.string.water_from), View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
                            root.findViewsWithText(fields, a.getString(R.string.water_to), View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
                            fields.removeIf(v -> !(v instanceof EditText));
                            if (fields.size() != 2) continue;
                            EditText from = (EditText)fields.get(0), to = (EditText)fields.get(1);
                            boolean seconds = from.getText().length() > 5;
                            from.setText(seconds ? "16:29:00" : "16:29");
                            to.setText(seconds ? "16:32:00" : "16:32");
                            ArrayList<View> actions = new ArrayList<>();
                            root.findViewsWithText(actions, a.getString(android.R.string.ok), View.FIND_VIEWS_WITH_TEXT);
                            assertEquals(1, actions.size());
                            submitted.set(actions.get(0).performClick());
                            return;
                        }
                    });
                    if (!submitted.get()) SystemClock.sleep(50);
                }
                assertTrue(submitted.get());
                while (state.sbin != 1 && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(50);
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertEquals(304, plot.getSnapshot().globalRow(plot.getVisibleStartRow()));
                    assertEquals(315, plot.getSnapshot().globalRow(plot.getVisibleEndRow()));
                    int channel = plot.getVisibleEndChannel();
                    zoomTimeThenSpreadHorizontally(plot);
                    assertTrue(state.intervalLines > 0 && state.intervalLines < 12);
                    assertEquals(channel, plot.getVisibleEndChannel());
                    assertTrue(state.fitChannels);
                    a.findViewById(R.id.spgNext).performLongClick();
                    assertEquals(304,plot.sliceFirst());
                    assertEquals(531,plot.regionEdge(true,false));
                    SpectrogramComparison modes = a.findViewById(R.id.spgComparison);
                    modes.button(SpectrogramComparison.Mode.BACKGROUND).performClick();
                    assertEquals(SpectrogramComparison.Mode.BACKGROUND,state.comparison);
                });
            }
        } finally {
            model.clear();
            file.delete();
            state.clearIntervalZoom();
            state.setPreviewVisible(preview,prefs);
            state.setBackgroundVisible(bg,prefs);
            state.setSbin(bin,prefs);
            state.chartMask = charts;
            state.chartsFromZero = fromZero;
            prefs.edit().putInt(Constants.CONFIG.CONF_LOCALE_ID,previous)
                    .putInt(SpectrogramUIViewState.CHARTS, charts)
                    .putBoolean(SpectrogramUIViewState.CHARTS_FROM_ZERO, fromZero)
                    .putFloat("spg-split", portrait).putFloat("spg-split-wide", landscape).apply();
        }
    }

    private void checkExportOptions(ActivityScenario<AtomSpectraSpectrogram> screen, SpectrogramArchive archive) {
        for (SpectrogramComparison.Mode mode : SpectrogramComparison.Mode.values()) {
            screen.onActivity(a -> a.saveComparison(new SpectrogramCompareDialog.State(archive,
                    new SpectrogramEventFrame.Interval(464, 531, 0, 0),
                    new SpectrogramEventFrame.Interval(304, 371, 0, 0), null, mode), true));
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            screen.onActivity(a -> {
                View cancel = find(a.getString(android.R.string.cancel));
                ArrayList<View> options = new ArrayList<>();
                cancel.getRootView().findViewsWithText(options, a.getString(R.string.spg_save_background),
                        View.FIND_VIEWS_WITH_TEXT);
                assertEquals(mode == SpectrogramComparison.Mode.BACKGROUND ? 0 : 1, options.size());
                if (!options.isEmpty()) {
                    android.widget.CheckBox box = (android.widget.CheckBox) options.get(0);
                    assertEquals(mode != SpectrogramComparison.Mode.SLICE, box.isChecked());
                    box.performClick();
                    assertEquals(mode == SpectrogramComparison.Mode.SLICE, box.isChecked());
                }
                cancel.performClick();
            });
        }
    }

    private void capture(String name) throws Exception {
        if (!"1".equals(InstrumentationRegistry.getArguments().getString("screens"))) return;
        SystemClock.sleep(650);
        android.graphics.Bitmap image = InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(new File(app.getCacheDir(), name+".png"))) {
            assertTrue(image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out));
        } finally { image.recycle(); }
    }

    private static void drag(View v, float x, float y, float dx) {
        long now = SystemClock.uptimeMillis();
        int step = 0;
        for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP}) {
            MotionEvent e = MotionEvent.obtain(now,now+step++*40,action,action==0 ? x : x+dx,y,0);
            v.dispatchTouchEvent(e);
            e.recycle();
        }
    }

    private static View find(String text) {
        for (View root : WindowInspector.getGlobalWindowViews()) {
            ArrayList<View> views = new ArrayList<>();
            root.findViewsWithText(views,text, View.FIND_VIEWS_WITH_TEXT);
            for (View v : views) if (v instanceof android.widget.TextView
                    && text.contentEquals(((android.widget.TextView)v).getText()) && v.isShown()) return v;
        }
        throw new AssertionError(text);
    }

    private void checkSidePanel(ActivityScenario<AtomSpectraSpectrogram> screen) throws Exception {
        android.app.Instrumentation inst = InstrumentationRegistry.getInstrumentation();
        capture("01-Spectrogram");
        screen.onActivity(a -> {
            AtomSpectraSpectrogramView p = a.findViewById(R.id.viewSpectrogram);
            p.rates().charts.select((1 << SpectrogramChartsView.ALL) | (1 << SpectrogramChartsView.PRESS));
        });
        inst.waitForIdleSync();
        screen.onActivity(a -> {
            AtomSpectraSpectrogramView p = a.findViewById(R.id.viewSpectrogram);
            drag(p,p.getWidth()*.92f,p.getHeight()*.6f,0);
            ArrayList<String> labels = new ArrayList<>();
            p.rates().drawProbe(new android.graphics.Canvas() {
                @Override public void drawText(String text, float x, float y, android.graphics.Paint paint) {
                    labels.add(text);
                }
            });
            assertTrue(labels.toString(), labels.contains("760 мм рт. ст."));
        });
        capture("07-Pressure");
        screen.onActivity(a -> {
            AtomSpectraSpectrogramView p = a.findViewById(R.id.viewSpectrogram);
            p.rates().charts.select(SpectrogramChartsView.DEFAULT);
        });
        screen.onActivity(a -> {
            AtomSpectraSpectrogramView p = a.findViewById(R.id.viewSpectrogram);
            int w = p.getWidth(), initial = p.rates().width;
            float dp = a.getResources().getDisplayMetrics().density;
            assertTrue(initial > w*.32 && initial < w*.55);
            drag(p,w-initial+3*dp,p.getHeight()*.5f,-w*.12f);
            assertTrue(p.rates().width > initial);
            drag(p,8*dp,p.getHeight()*.5f,0);
        });
        inst.waitForIdleSync();
        screen.onActivity(a -> {
            AtomSpectraSpectrogramView p = a.findViewById(R.id.viewSpectrogram);
            drag(p,p.getWidth()*.90f,p.getHeight()*.6f,0);
        });
        capture("04-Wide");
        screen.onActivity(a -> a.findViewById(R.id.spgMore).performClick());
        inst.waitForIdleSync();
        capture("02-Menu");
        screen.onActivity(a -> assertTrue(((View)find(a.getString(R.string.side_title)).getParent()).performClick()));
        inst.waitForIdleSync();
        capture("03-Charts");
        screen.onActivity(a -> {
            assertTrue(((android.widget.RadioButton)find(a.getString(R.string.side_from_zero))).isChecked());
            find(a.getString(R.string.side_visible_range)).performClick();
            assertTrue(SpectrogramUIViewState.instance.chartsFromZero);
            String[] names = a.getResources().getStringArray(R.array.side_names);
            View peak = find(names[SpectrogramChartsView.PEAK]);
            assertFalse(peak.isEnabled());
            find(names[SpectrogramChartsView.DOSE]).performClick();
            assertTrue(peak.isEnabled());
            peak.performClick();
            assertFalse(find(names[SpectrogramChartsView.DOSE]).isEnabled());
            find(a.getString(R.string.water_done)).performClick();
            assertEquals(SpectrogramChartsView.RATES, SpectrogramUIViewState.instance.chartMask);
            assertFalse(SpectrogramUIViewState.instance.chartsFromZero);
            assertFalse(PrefHelper.getASSharedPreferences(a).getBoolean(SpectrogramUIViewState.CHARTS_FROM_ZERO, true));
            // Compare the same two traces as in 04-Wide after changing the range.
            AtomSpectraSpectrogramView p = a.findViewById(R.id.viewSpectrogram);
            p.rates().charts.select(SpectrogramChartsView.DEFAULT);
            assertFalse(SpectrogramUIViewState.instance.chartsFromZero);
        });
        inst.waitForIdleSync();
        capture("06-Range");
        screen.onActivity(a -> {
            AtomSpectraSpectrogramView p = a.findViewById(R.id.viewSpectrogram);
            drag(p,p.getWidth()*.87f,p.getHeight()-10,0);
        });
        inst.waitForIdleSync();
        screen.onActivity(a -> {
            assertTrue(((android.widget.RadioButton)find(a.getString(R.string.side_visible_range))).isChecked());
            find(a.getString(R.string.side_from_zero)).performClick();
            find(a.getString(android.R.string.cancel)).performClick();
            assertFalse(SpectrogramUIViewState.instance.chartsFromZero);
        });
        inst.waitForIdleSync();
        screen.onActivity(a -> {
            AtomSpectraSpectrogramView p = a.findViewById(R.id.viewSpectrogram);
            drag(p,p.getWidth()*.87f,p.getHeight()-10,0);
        });
        inst.waitForIdleSync();
        screen.onActivity(a -> {
            find(a.getString(R.string.side_hide)).performClick();
            AtomSpectraSpectrogramView p = a.findViewById(R.id.viewSpectrogram);
            assertEquals(0, p.rates().width);
            p.rates().charts.select(1 << SpectrogramChartsView.ALL);
            assertTrue(p.rates().width > 0);
            assertEquals(1, Integer.bitCount(SpectrogramUIViewState.instance.chartMask));
            p.rates().charts.select(SpectrogramChartsView.DEFAULT);
            float grip = p.getWidth()-p.rates().width+3*a.getResources().getDisplayMetrics().density;
            drag(p,grip,p.getHeight()*.5f,0);
            drag(p,grip,p.getHeight()*.5f,0);
            assertEquals(p.getWidth()/3f + 7*a.getResources().getDisplayMetrics().density, p.rates().width, 2f);
            View overview = a.findViewById(R.id.spgLocation);
            long start = p.getSnapshot().globalRow(p.getVisibleStartRow());
            drag(overview, overview.getWidth()*.45f, overview.getHeight()*.4f, overview.getWidth()*.1f);
            assertTrue(p.getSnapshot().globalRow(p.getVisibleStartRow()) > start);
            a.findViewById(R.id.spgScaleInfo).performClick();
        });
        inst.waitForIdleSync();
        boolean before = SpectrogramUIViewState.instance.visibleChannelsOnly;
        screen.onActivity(a -> {
            android.widget.CheckBox auto = (android.widget.CheckBox)find(a.getString(R.string.water_auto));
            View visible = find(a.getString(R.string.water_visible_channels));
            assertEquals(auto.isChecked(),visible.isEnabled());
            if (!auto.isChecked()) auto.performClick();
            assertTrue(visible.isEnabled());
            visible.performClick();
            assertNotEquals(before,SpectrogramUIViewState.instance.visibleChannelsOnly);
        });
        capture("05-Colors");
        screen.onActivity(a -> find(a.getString(android.R.string.cancel)).performClick());
        // Dialog.cancel dispatches its listener through the main looper.
        inst.waitForIdleSync();
        screen.onActivity(a -> assertEquals(before, SpectrogramUIViewState.instance.visibleChannelsOnly));
    }

    // Change direction mid-gesture. The first movement must lock the time axis.
    private static void zoomTimeThenSpreadHorizontally(View plot) {
        long time = SystemClock.uptimeMillis();
        int[] actions = {MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN | 256, MotionEvent.ACTION_MOVE,
                MotionEvent.ACTION_MOVE, MotionEvent.ACTION_POINTER_UP | 256, MotionEvent.ACTION_UP};
        MotionEvent.PointerProperties a = new MotionEvent.PointerProperties(), b = new MotionEvent.PointerProperties();
        a.id = 0;
        b.id = 1;
        for (int i = 0; i < actions.length; i++) {
            MotionEvent.PointerCoords x = new MotionEvent.PointerCoords(), y = new MotionEvent.PointerCoords();
            x.x = plot.getWidth() * (i < 3 ? .49f : .19f);
            y.x = plot.getWidth() * (i < 3 ? .51f : .81f);
            x.y = plot.getHeight() * (i < 2 ? .38f : .22f);
            y.y = plot.getHeight() * (i < 2 ? .52f : .68f);
            MotionEvent event = MotionEvent.obtain(time, time + i * 16, actions[i], i == 0 || i == 5 ? 1 : 2,
                    new MotionEvent.PointerProperties[]{a, b}, new MotionEvent.PointerCoords[]{x, y},
                    0, 0, 1, 1, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
            plot.dispatchTouchEvent(event);
            event.recycle();
        }
    }

    private static double peak(double x, double width) { return Math.exp(-.5*x*x/(width*width)); }
}
