package org.fe57.atomspectra;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import java.util.concurrent.atomic.AtomicReference;
import android.view.View;
import android.view.MotionEvent;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.RadioButton;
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

    @Test public void previewSmoothingReusesStorageAndExcludesHiddenTail() {
        double[] input = new double[128];
        input[64] = 100;
        input[127] = 1e9;
        double[] original = input.clone();
        double[] weights = AtomSpectraFindIsotope.calcSavitzkyGolayWeight(0, 3, 7);
        double[] filtered = AtomSpectraSpectrogramPreviewView.filter(input, null, weights, true);
        assertTrue(filtered[64] > filtered[63] && filtered[63] > 0 && filtered[64] < 100);
        for (int i = 0; i < 127; i++) {
            assertTrue(filtered[i] >= 0);
            if (i > 71) assertEquals(0, filtered[i], 0);
        }
        assertArrayEquals(original, input, 0);
        assertSame(filtered, AtomSpectraSpectrogramPreviewView.filter(new double[128], filtered, weights, false));
        assertArrayEquals(new double[128], filtered, 0);
    }

    @Test public void previewLogScaleUsesMeasuredMinimumAfterSmoothing() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            class Labels extends android.graphics.Canvas {
                final ArrayList<String> labels = new ArrayList<>();
                @Override public void drawText(String text, float x, float y, android.graphics.Paint paint) {
                    if (paint.getTextAlign() == android.graphics.Paint.Align.RIGHT) labels.add(text);
                }
            }
            AtomSpectraSpectrogramPreviewView view = new AtomSpectraSpectrogramPreviewView(app);
            view.layout(0, 0, 640, 480);
            double[] signal = new double[256];
            signal[0] = 100;
            signal[128] = 1;
            view.setScale(AtomSpectraSpectrogramView.SCALE_LOG);
            view.setSpectra(null, signal, null, null);
            Labels raw = new Labels(), smoothed = new Labels();
            view.draw(raw);
            view.setStyle(true, false);
            view.draw(smoothed);
            assertTrue(raw.labels.size() >= 3);
            assertEquals(raw.labels, smoothed.labels);
        });
    }

    @Test public void previewBarsKeepPositiveAndNegativePeaksInOnePixel() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            class Bars extends android.graphics.Canvas {
                int calls;
                float high, low;
                @Override public void drawLines(float[] pts, int offset, int count, android.graphics.Paint paint) {
                    calls++;
                    assertEquals(4, count);
                    high = pts[offset + 1];
                    low = pts[offset + 3];
                }
            }
            AtomSpectraSpectrogramPreviewView view = new AtomSpectraSpectrogramPreviewView(app);
            view.layout(0, 0, 640, 480);
            double[] signal = new double[8192], bg = new double[8192];
            signal[0] = 100;
            bg[1] = 100;
            view.setSpectra(bg, signal, null, null);
            view.setMode(SpectrogramComparison.Mode.DIFFERENCE);
            view.setStyle(false, true);
            Bars bars = new Bars();
            view.draw(bars);
            assertEquals(1, bars.calls);
            assertTrue(bars.high < 100 && bars.low > 300);
            view.setStyle(false, false);
            view.draw(bars);
            assertEquals(1, bars.calls);
        });
    }

    @Test public void timeAxisShowsVisibleDayBeforeAcrossAndAfterMidnight() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            class Axis extends android.graphics.Canvas {
                final ArrayList<String> dates = new ArrayList<>();
                final ArrayList<android.graphics.Rect> labels = new ArrayList<>();
                @Override public void drawText(String text, float x, float y, android.graphics.Paint paint) {
                    if (paint.getTextAlign() != android.graphics.Paint.Align.RIGHT
                            || (!text.contains(":") && paint.getColor() != 0xff70deec)) return;
                    android.graphics.Rect bounds = new android.graphics.Rect();
                    paint.getTextBounds(text, 0, text.length(), bounds);
                    bounds.offset(Math.round(x - paint.measureText(text)), Math.round(y));
                    assertTrue(text + " clipped " + bounds, bounds.left >= 0 && bounds.top >= 0 && bounds.bottom <= 480);
                    for (android.graphics.Rect other : labels)
                        assertFalse(text + " overlaps " + other, android.graphics.Rect.intersects(bounds, other));
                    labels.add(bounds);
                    if (paint.getColor() == 0xff70deec) dates.add(text);
                }
            }
            SpectrogramUIViewState state = SpectrogramUIViewState.instance;
            int bin = state.sbin, offset = state.verticalOffsetPx;
            boolean follow = state.autoScroll;
            try {
                java.util.Calendar date = java.util.Calendar.getInstance();
                date.clear();
                date.set(2026, java.util.Calendar.JUNE, 29, 0, 0);
                long midnight = date.getTimeInMillis();
                AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
                data.addWindowSegment(android.net.Uri.EMPTY, 8, 0);
                for (int i = -600; i < 600; i++)
                    data.addDelta(new long[]{1,2,3}, 1, midnight + i * 1000L,
                            new double[]{0,1}, RowTelemetry.EMPTY);
                state.sbin = 1;
                state.resetVerticalScroll(false);
                AtomSpectraSpectrogramView.SelectionBound zero = AtomSpectraSpectrogramView.SelectionBound.zeroIndex();
                state.setSelection(zero, zero, zero, zero);
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                plot.layout(0, 0, 800, 480);
                AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
                plot.renderSpectrogram(page, state, false);
                java.text.SimpleDateFormat format = new java.text.SimpleDateFormat("dd.MM", java.util.Locale.getDefault());
                String before = format.format(new java.util.Date(midnight - 1000));
                String after = format.format(new java.util.Date(midnight));
                for (int center : new int[]{300, 600, 900}) {
                    plot.centerOn(page.atRow(center));
                    Axis canvas = new Axis();
                    plot.draw(canvas);
                    assertEquals(center == 600 ? java.util.Arrays.asList(before, after)
                            : java.util.Collections.singletonList(center < 600 ? before : after), canvas.dates);
                }
            } finally {
                state.clearSelection();
                state.sbin = bin;
                state.verticalOffsetPx = offset;
                state.autoScroll = follow;
            }
        });
    }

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
                screen.onActivity(a -> {
                    View filter = a.findViewById(R.id.spvSmooth), bars = a.findViewById(R.id.spvBars);
                    assertTrue(filter.isShown() && bars.isShown());
                    boolean smooth = filter.isSelected();
                    CharSequence style = bars.getContentDescription();
                    filter.performClick();
                    bars.performClick();
                    assertNotEquals(smooth, filter.isSelected());
                    assertNotEquals(style, bars.getContentDescription());
                    filter.performClick();
                    bars.performClick();
                    assertEquals(smooth, filter.isSelected());
                    assertEquals(style, bars.getContentDescription());
                    assertEquals(304, ((AtomSpectraSpectrogramView)a.findViewById(R.id.viewSpectrogram)).sliceFirst());
                });
                checkIntervalRotation(screen);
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

    private void checkIntervalRotation(ActivityScenario<AtomSpectraSpectrogram> screen) {
        screen.onActivity(a -> a.editRegion(false));
        for (int pass = 0; pass <= 1; pass++) {
            boolean restored = pass == 1;
            if (restored) screen.recreate();
            AtomicBoolean found = new AtomicBoolean();
            long deadline = SystemClock.elapsedRealtime() + 5000;
            while (!found.get() && SystemClock.elapsedRealtime() < deadline) {
                screen.onActivity(a -> {
                    for (View root : WindowInspector.getGlobalWindowViews()) {
                        ArrayList<View> fields = new ArrayList<>();
                        root.findViewsWithText(fields, a.getString(R.string.water_from),
                                View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
                        for (View view : fields) if (view instanceof EditText) {
                            EditText from = (EditText) view;
                            if (restored) {
                                assertEquals("5", from.getText().toString());
                                find(a.getString(android.R.string.cancel)).performClick();
                            } else from.setText("5");
                            found.set(true);
                            return;
                        }
                    }
                });
                if (!found.get()) SystemClock.sleep(30);
            }
            assertTrue(found.get());
        }
    }

    private void checkExportOptions(ActivityScenario<AtomSpectraSpectrogram> screen, SpectrogramArchive archive) {
        for (SpectrogramComparison.Mode mode : SpectrogramComparison.Mode.values())
            checkExportOption(screen, archive, mode, true);
        checkExportOption(screen, archive, SpectrogramComparison.Mode.OVERLAY, false);
    }

    private void checkExportOption(ActivityScenario<AtomSpectraSpectrogram> screen, SpectrogramArchive archive,
                                   SpectrogramComparison.Mode mode, boolean compatible) {
        screen.onActivity(a -> a.saveComparison(new SpectrogramCompareDialog.State(archive,
                new SpectrogramEventFrame.Interval(464, 531, 0, 0),
                new SpectrogramEventFrame.Interval(304, 371, 0, 0), null, mode), compatible));
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        screen.onActivity(a -> {
            View cancel = find(a.getString(android.R.string.cancel));
            ArrayList<View> options = new ArrayList<>();
            cancel.getRootView().findViewsWithText(options, a.getString(R.string.spg_save_background),
                    View.FIND_VIEWS_WITH_TEXT);
            assertEquals(mode == SpectrogramComparison.Mode.BACKGROUND ? 0 : 1, options.size());
            if (!options.isEmpty()) {
                android.widget.CheckBox box = (android.widget.CheckBox) options.get(0);
                boolean include = compatible && mode != SpectrogramComparison.Mode.SLICE;
                assertEquals(include, box.isChecked());
                box.performClick();
                assertEquals(!include, box.isChecked());
            }
            cancel.performClick();
        });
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
        screen.onActivity(a -> colorHigh(a).setText("123.45"));
        screen.recreate();
        inst.waitForIdleSync();
        screen.onActivity(a -> {
            assertEquals("123.45", colorHigh(a).getText().toString());
            assertNotEquals(before, SpectrogramUIViewState.instance.visibleChannelsOnly);
            find(a.getString(android.R.string.cancel)).performClick();
        });
        // Dialog.cancel dispatches its listener through the main looper.
        inst.waitForIdleSync();
        screen.onActivity(a -> assertEquals(before, SpectrogramUIViewState.instance.visibleChannelsOnly));
    }

    // Locate the editor by its localized accessibility label.
    private static EditText colorHigh(AtomSpectraSpectrogram screen) {
        ArrayList<View> fields = new ArrayList<>();
        find(screen.getString(R.string.water_auto)).getRootView().findViewsWithText(fields,
                screen.getString(R.string.water_high), View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
        return (EditText) fields.get(0);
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

    @Test public void meanAxisDialogAttributesInvalidBoundsAndAppliesRange() throws Exception {
        verifyAxisDialog(false);
    }

    @Test public void peakAxisDialogAttributesInvalidBoundsAndAppliesRange() throws Exception {
        verifyAxisDialog(true);
    }

    private void verifyAxisDialog(boolean peak) throws Exception {
        File file = new File(app.getCacheDir(), "axis-" + (peak ? "peak-" : "mean-")
                + System.nanoTime() + ".aswf");
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        SpectrogramEventFrame.RateAxis savedMean = state.meanAxis;
        SpectrogramEventFrame.RateAxis savedPeak = state.peakAxis;
        String savedRecording = state.recordingId;
        int savedSbin = state.sbin;
        ActivityScenario<AtomSpectraSpectrogram> screen = null;
        final String axis = peak ? "peak" : "mean";
        try {
            state.meanAxis = null;
            state.peakAxis = null;
            writeBandArchive(file, true);
            screen = launchBandScreen(file);
            screen.onActivity(a -> a.display.editAxis(peak));
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            screen.onActivity(a -> {
                AxisEditor d = axisEditor(a);
                SpectrogramEventFrame.RateAxis shown = displayedAxis(a, peak);
                assertEquals(axis + " initial lower field", shown.low, axisNumber(d.lower), 0d);
                assertEquals(axis + " initial upper field", shown.high, axisNumber(d.upper), 0d);

                SpectrogramEventFrame.RateAxis before = displayedAxis(a, peak);
                d.lower.setText("");
                d.upper.setText("100");
                d.ok.performClick();
                assertNotNull(axis + " invalid lower must be marked", d.lower.getError());
                assertNull(axis + " valid upper must stay unmarked", d.upper.getError());
                SpectrogramEventFrame.RateAxis after = displayedAxis(a, peak);
                assertEquals(axis + " lower failure must not change low bound", before.low, after.low, 0d);
                assertEquals(axis + " lower failure must not change high bound", before.high, after.high, 0d);
                assertNotNull(axis + " dialog must remain open after lower failure", findAxisEditor(a));
            });
            screen.onActivity(a -> {
                AxisEditor d = axisEditor(a);
                SpectrogramEventFrame.RateAxis before = displayedAxis(a, peak);
                d.lower.setText("10");
                d.upper.setText("5");
                d.ok.performClick();
                assertNull(axis + " corrected lower must clear its error", d.lower.getError());
                assertNotNull(axis + " invalid upper must be marked", d.upper.getError());
                SpectrogramEventFrame.RateAxis after = displayedAxis(a, peak);
                assertEquals(axis + " upper failure must not change low bound", before.low, after.low, 0d);
                assertEquals(axis + " upper failure must not change high bound", before.high, after.high, 0d);
                assertNotNull(axis + " dialog must remain open after upper failure", findAxisEditor(a));
            });
            screen.onActivity(a -> {
                AxisEditor d = axisEditor(a);
                // Leave the upper text untouched so setText cannot hide a stale error there.
                d.lower.setText("");
                d.ok.performClick();
                assertEquals(a.getString(R.string.event_invalid_limits), d.lower.getError().toString());
                assertNull(d.upper.getError());
            });
            screen.onActivity(a -> {
                AxisEditor d = axisEditor(a);
                d.lower.setText("12.5");
                d.upper.setText("42.5");
                d.ok.performClick();
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            screen.onActivity(a -> {
                assertNull(axis + " valid range must close dialog", findAxisEditor(a));
                SpectrogramEventFrame.RateAxis applied = displayedAxis(a, peak);
                assertEquals(axis + " applied low bound", 12.5d, applied.low, 0d);
                assertEquals(axis + " applied high bound", 42.5d, applied.high, 0d);
                a.display.editAxis(peak);
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            screen.onActivity(a -> {
                AxisEditor d = axisEditor(a);
                assertEquals(axis + " stored low field", 12.5d, axisNumber(d.lower), 0d);
                assertEquals(axis + " stored high field", 42.5d, axisNumber(d.upper), 0d);
                assertNull(axis + " stored lower error", d.lower.getError());
                assertNull(axis + " stored upper error", d.upper.getError());
                d.upper.setText("");
                d.ok.performClick();
                assertNotNull(d.upper.getError());
                d.auto.performClick();
                assertTrue(d.auto.isChecked());
                d.ok.performClick();
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            screen.onActivity(a -> {
                assertNull(findAxisEditor(a));
                assertNull(peak ? state.peakAxis : state.meanAxis);
            });
        } finally {
            if (screen != null) screen.close();
            AtomSpectraSpectrogramData.instance.clear();
            file.delete();
            state.meanAxis = savedMean;
            state.peakAxis = savedPeak;
            state.recordingId = savedRecording;
            state.sbin = savedSbin;
            state.clearSelection();
        }
    }

    @Test public void bandDialogValidatesEnergyAndKeepsAppliedRangeAcrossReopen() throws Exception {
        int channels = 1024;
        File file = new File(app.getCacheDir(), "band-energy-" + System.nanoTime() + ".aswf");
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        SpectrogramBand savedBand = state.band;
        String savedRecording = state.recordingId;
        int savedSbin = state.sbin;
        ActivityScenario<AtomSpectraSpectrogram> screen = null;
        try {
            writeBandArchive(file, true);
            screen = launchBandScreen(file);
            screen.onActivity(a -> a.chooseBand());
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            screen.onActivity(a -> {
                BandEditor d = bandEditor(a);
                assertTrue(d.channels.isChecked());
                assertFalse(d.energy.isChecked());
                assertTrue(d.channels.isEnabled());
                assertTrue(d.energy.isEnabled());
                assertNull(d.lower.getError());
                assertNull(d.upper.getError());
                assertEquals(0d, bandNumber(d.lower), 0d);
                assertEquals(channels - 1d, bandNumber(d.upper), 0d);
                assertSame(SpectrogramBand.FULL, state.band);

                d.energy.performClick();
                assertTrue(d.energy.isChecked());
                assertFalse(d.channels.isChecked());
                assertEquals(0d, bandNumber(d.lower), 0d);
                assertEquals(1801d, bandNumber(d.upper), 0d);

                d.lower.setText("not-a-number");
                d.upper.setText("1500");
                d.apply.performClick();
                assertEquals(a.getString(R.string.spg_band_invalid_number), bandError(d.lower));
                assertNull(d.upper.getError());
                assertSame(SpectrogramBand.FULL, state.band);
                assertTrue(d.apply.isShown());

                d.channels.performClick();
                assertTrue(d.channels.isChecked());
                assertFalse(d.energy.isChecked());
                assertEquals(0d, bandNumber(d.lower), 0d);
                assertEquals(channels - 1d, bandNumber(d.upper), 0d);
                assertNull(d.lower.getError());
                assertNull(d.upper.getError());
                d.energy.performClick();
                assertTrue(d.energy.isChecked());
                assertEquals(0d, bandNumber(d.lower), 0d);
                assertEquals(1801d, bandNumber(d.upper), 0d);
            });
            screen.onActivity(a -> {
                BandEditor d = bandEditor(a);
                d.lower.setText("100");
                d.upper.setText("Infinity");
                d.apply.performClick();
                assertNull(d.lower.getError());
                assertEquals(a.getString(R.string.spg_band_invalid_number), bandError(d.upper));
                assertSame(SpectrogramBand.FULL, state.band);
                assertTrue(d.apply.isShown());

                d.channels.performClick();
                d.energy.performClick();
                d.lower.setText("1500");
                d.upper.setText("100");
                d.apply.performClick();
                assertNull(d.lower.getError());
                assertEquals(a.getString(R.string.spg_band_invalid_order), bandError(d.upper));
                assertSame(SpectrogramBand.FULL, state.band);
                assertTrue(d.apply.isShown());

                d.channels.performClick();
                d.energy.performClick();
                d.lower.setText("10.5");
                d.upper.setText("10.5");
                d.apply.performClick();
                assertNotSame(SpectrogramBand.FULL, state.band);
                assertTrue(state.band.energy);
                assertEquals(10.5d, state.band.low, 0d);
                assertEquals(10.5d, state.band.high, 0d);
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            SpectrogramBand applied = state.band;

            screen.onActivity(a -> {
                assertNull(findBandEditor(a));
                a.chooseBand();
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            screen.onActivity(a -> {
                BandEditor d = bandEditor(a);
                assertTrue(d.energy.isChecked());
                assertFalse(d.channels.isChecked());
                assertEquals(10.5d, bandNumber(d.lower), 0d);
                assertEquals(10.5d, bandNumber(d.upper), 0d);
                assertNull(d.lower.getError());
                assertNull(d.upper.getError());
                d.lower.setText("0");
                d.upper.setText("0.0001");
                d.cancel.performClick();
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            screen.onActivity(a -> {
                assertSame(applied, state.band);
                assertNull(findBandEditor(a));
                a.chooseBand();
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            screen.onActivity(a -> {
                BandEditor d = bandEditor(a);
                assertTrue(d.energy.isChecked());
                assertFalse(d.channels.isChecked());
                assertEquals(10.5d, bandNumber(d.lower), 0d);
                assertEquals(10.5d, bandNumber(d.upper), 0d);
                d.channels.performClick();
                assertTrue(d.channels.isChecked());
                assertFalse(d.energy.isChecked());
                assertEquals(0d, bandNumber(d.lower), 0d);
                assertEquals(channels - 1d, bandNumber(d.upper), 0d);
                assertNull(d.lower.getError());
                assertNull(d.upper.getError());
                d.apply.performClick();
                assertSame(SpectrogramBand.FULL, state.band);
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            screen.onActivity(a -> {
                assertNull(findBandEditor(a));
                a.chooseBand();
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            screen.onActivity(a -> {
                BandEditor d = bandEditor(a);
                assertTrue(d.channels.isChecked());
                assertFalse(d.energy.isChecked());
                assertEquals(0d, bandNumber(d.lower), 0d);
                assertEquals(channels - 1d, bandNumber(d.upper), 0d);
                d.cancel.performClick();
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            screen.onActivity(a -> {
                assertNull(findBandEditor(a));
                assertSame(SpectrogramBand.FULL, state.band);
            });
        } finally {
            if (screen != null) screen.close();
            AtomSpectraSpectrogramData.instance.clear();
            file.delete();
            state.band = savedBand;
            state.recordingId = savedRecording;
            state.sbin = savedSbin;
            state.clearSelection();
        }
    }

    @Test public void bandDialogDisablesEnergyWhenCalibrationIsUnavailable() throws Exception {
        File file = new File(app.getCacheDir(), "band-channels-" + System.nanoTime() + ".aswf");
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        SpectrogramBand savedBand = state.band;
        String savedRecording = state.recordingId;
        int savedSbin = state.sbin;
        ActivityScenario<AtomSpectraSpectrogram> screen = null;
        try {
            writeBandArchive(file, false);
            screen = launchBandScreen(file);
            screen.onActivity(a -> a.chooseBand());
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            screen.onActivity(a -> {
                BandEditor d = bandEditor(a);
                assertTrue(d.channels.isChecked());
                assertFalse(d.energy.isChecked());
                assertFalse(d.energy.isEnabled());
                assertTrue(d.channels.isEnabled());
                assertTrue(find(a.getString(R.string.spg_band_no_calibration)).isShown());
                assertEquals(0d, bandNumber(d.lower), 0d);
                assertEquals(1023d, bandNumber(d.upper), 0d);
                d.lower.setText("-1");
                d.upper.setText("1023");
                d.apply.performClick();
                assertEquals(a.getString(R.string.spg_band_invalid_channels, 1023), bandError(d.lower));
                assertNull(d.upper.getError());
                assertSame(SpectrogramBand.FULL, state.band);
                assertTrue(d.apply.isShown());
                d.lower.setText("0");
                d.upper.setText("1024");
                d.apply.performClick();
                assertEquals(a.getString(R.string.spg_band_invalid_channels, 1023), bandError(d.upper));
                assertNull(d.lower.getError());
                d.lower.setText("0.5");
                d.upper.setText("1023");
                d.apply.performClick();
                assertEquals(a.getString(R.string.spg_band_invalid_channels, 1023), bandError(d.lower));
                assertNull(d.upper.getError());
                d.lower.setText("0");
                d.upper.setText("8.5");
                d.apply.performClick();
                assertNull(d.lower.getError());
                assertEquals(a.getString(R.string.spg_band_invalid_channels, 1023), bandError(d.upper));
                assertSame(SpectrogramBand.FULL, state.band);
                d.cancel.performClick();
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            screen.onActivity(a -> {
                assertNull(findBandEditor(a));
                assertSame(SpectrogramBand.FULL, state.band);
            });
        } finally {
            if (screen != null) screen.close();
            AtomSpectraSpectrogramData.instance.clear();
            file.delete();
            state.band = savedBand;
            state.recordingId = savedRecording;
            state.sbin = savedSbin;
            state.clearSelection();
        }
    }

    @Test public void bandRotationNeverReinterpretsAnEnergyDraftAsChannelsOnTheNextPage() throws Exception {
        rotateBandDraft(true, false);
    }

    @Test public void bandRotationKeepsChannelDraftWhenTheNextPageLosesCalibration() throws Exception {
        rotateBandDraft(false, false);
    }

    @Test public void bandRotationDropsOldDraftWhenAnotherArchiveReplacesThePage() throws Exception {
        rotateBandDraft(true, true);
    }

    @Test public void bandRotationReturnsToAppliedChannelsWhenEnergyDraftLosesCalibration() throws Exception {
        rotateBandDraft(true, false, new SpectrogramBand(false, 10, 20));
    }

    private void rotateBandDraft(boolean energy, boolean replaceArchive) throws Exception {
        rotateBandDraft(energy, replaceArchive, new SpectrogramBand(true, 5, 65));
    }

    private void rotateBandDraft(boolean energy, boolean replaceArchive, SpectrogramBand applied)
            throws Exception {
        File file = new File(app.getCacheDir(), "band-transition-" + System.nanoTime() + ".aswf");
        File other = new File(app.getCacheDir(), "band-other-" + System.nanoTime() + ".aswf");
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean savedFit = state.fitTime;
        SpectrogramBand savedBand = state.band;
        String savedRecording = state.recordingId;
        int savedSbin = state.sbin;
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        ActivityScenario<AtomSpectraSpectrogram> screen = null;
        try {
            writeBandArchive(file, 64, 32);
            screen = launchBandScreen(file);
            SpectrogramArchive archive = replaceArchive ? new SpectrogramArchive() : model.archive();
            if (replaceArchive) {
                writeBandArchive(other, false);
                archive.append(new SpectrogramArchive.Part(other, 8, new CancellationToken()));
            }
            int start = replaceArchive ? 0 : 32;
            AtomSpectraSpectrogramData next = archive.window(start, 32, new CancellationToken(), n -> {});
            screen.onActivity(a -> {
                state.fitTime = false;
                state.band = applied;
                a.chooseBand();
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            screen.onActivity(a -> {
                BandEditor editor = bandEditor(a);
                assertEquals(applied.energy, editor.energy.isChecked());
                if (energy) editor.energy.performClick();
                else editor.channels.performClick();
                assertEquals(energy, editor.energy.isChecked());
                editor.lower.setText("100");
                editor.upper.setText("200");
                // An in-flight page load completes before the dialog is recreated.
                model.replace(next, archive, start);
                if (replaceArchive) state.onNewRecording(archive.id);
            });
            screen.recreate();
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            screen.onActivity(a -> {
                if (replaceArchive) {
                    assertNull(findBandEditor(a));
                    assertSame(SpectrogramBand.FULL, state.band);
                    return;
                }
                BandEditor editor = bandEditor(a);
                assertFalse(editor.energy.isEnabled());
                assertTrue(editor.channels.isChecked());
                assertFalse(editor.energy.isChecked());
                double low = applied.energy ? 0 : applied.low;
                double high = applied.energy ? 1023 : applied.high;
                assertEquals(energy ? low : 100, bandNumber(editor.lower), 0);
                assertEquals(energy ? high : 200, bandNumber(editor.upper), 0);
                assertSame(applied, state.band);
                editor.cancel.performClick();
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            assertSame(replaceArchive ? SpectrogramBand.FULL : applied, state.band);
        } finally {
            if (screen != null) screen.close();
            model.clear();
            file.delete();
            other.delete();
            state.fitTime = savedFit;
            state.band = savedBand;
            state.recordingId = savedRecording;
            state.sbin = savedSbin;
            state.clearSelection();
        }
    }

    @Test public void bandDialogClearsErrorAfterInvalidFieldIsCorrected() throws Exception {
        File file = new File(app.getCacheDir(), "band-errors-" + System.nanoTime() + ".aswf");
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        SpectrogramBand savedBand = state.band;
        String savedRecording = state.recordingId;
        int savedSbin = state.sbin;
        ActivityScenario<AtomSpectraSpectrogram> screen = null;
        try {
            writeBandArchive(file, true);
            screen = launchBandScreen(file);
            screen.onActivity(a -> a.chooseBand());
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            screen.onActivity(a -> {
                BandEditor d = bandEditor(a);
                d.energy.performClick();
                d.lower.setText("invalid");
                d.upper.setText("1500");
                d.apply.performClick();
                assertEquals(a.getString(R.string.spg_band_invalid_number), bandError(d.lower));

                d.lower.setText("100");
                d.upper.setText("invalid");
                d.apply.performClick();
                assertEquals(a.getString(R.string.spg_band_invalid_number), bandError(d.upper));
                assertNull("valid lower field retains stale error", d.lower.getError());
                assertSame(SpectrogramBand.FULL, state.band);
                assertTrue(d.apply.isShown());
                d.cancel.performClick();
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        } finally {
            if (screen != null) screen.close();
            AtomSpectraSpectrogramData.instance.clear();
            file.delete();
            state.band = savedBand;
            state.recordingId = savedRecording;
            state.sbin = savedSbin;
            state.clearSelection();
        }
    }

    private static final String SEARCH_GROUPING = "spg_group_bursts";
    private static final String SEARCH_GAP = "spg_burst_gap_seconds";

    @Test public void searchDialogEditsResetFiltersAndRangeAcrossReopen() throws Exception {
        File file = new File(app.getCacheDir(), "search-options-" + System.nanoTime() + ".aswf");
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        boolean groupingPresent = prefs.contains(SEARCH_GROUPING);
        boolean groupingSaved = prefs.getBoolean(SEARCH_GROUPING, true);
        boolean gapPresent = prefs.contains(SEARCH_GAP);
        int gapSaved = prefs.getInt(SEARCH_GAP, SpectrogramEvents.DEFAULT_GAP_SECONDS);
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        SpectrogramBand savedBand = state.band;
        boolean savedFit = state.fitTime;
        String savedRecording = state.recordingId;
        int savedSbin = state.sbin;
        ActivityScenario<AtomSpectraSpectrogram> screen = null;
        try {
            writeBandArchive(file, 32, 32);
            prefs.edit().putBoolean(SEARCH_GROUPING, true)
                    .putInt(SEARCH_GAP, SpectrogramEvents.DEFAULT_GAP_SECONDS).apply();
            screen = launchBandScreen(file);
            screen.onActivity(a -> {
                AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                AtomSpectraSpectrogramData.Snapshot page = plot.getSnapshot();
                assertNotNull(page);
                state.selectRegion(false);
                state.fgLeftBound = page.project(4);
                state.fgRightBound = page.project(12);
                plot.renderSpectrogram(page, state, false);
                assertEquals(4, plot.sliceFirst());
                assertEquals(12, plot.sliceLast());
            });
            openSearch(screen);
            screen.onActivity(a -> {
                SearchOptions d = searchOptions(a);
                assertTrue(d.fast.isChecked());
                assertTrue(d.slow.isChecked());
                assertTrue(d.grouping.isChecked());
                assertTrue(checkedSensitivity(d.sensitivity, 1));
                assertTrue(d.groupOptions.isShown());
                assertTrue(d.gap.isShown());
                assertEquals(searchGapLabel(a, SpectrogramEvents.DEFAULT_GAP_SECONDS),
                        d.gap.getText().toString());
                assertTrue(d.whole.isChecked());
                assertFalse(d.slice.isChecked());
                assertTrue(d.slice.isShown());
                assertFalse(d.sliceHint.isShown());
                assertEquals(a.getString(R.string.search_slice, 5, 13), d.slice.getText().toString());
                assertTrue(d.start.isEnabled());
                assertEquals(a.getString(R.string.search_start), d.start.getText().toString());

                d.grouping.performClick();
                assertFalse(d.grouping.isChecked());
                assertFalse(d.gap.isShown());
                d.fast.performClick();
                assertFalse(d.fast.isChecked());
                assertFalse(d.groupOptions.isShown());
                assertTrue(d.start.isEnabled());
                d.slow.performClick();
                assertFalse(d.slow.isChecked());
                assertFalse(d.start.isEnabled());
                d.slow.performClick();
                assertTrue(d.slow.isChecked());
                assertTrue(d.start.isEnabled());
                d.sensitivity.getChildAt(2).performClick();
                assertTrue(checkedSensitivity(d.sensitivity, 2));
                d.slice.performClick();
                assertTrue(d.slice.isChecked());
                assertFalse(d.whole.isChecked());
            });
            closeSearch(screen);
            screen.onActivity(a -> assertNull(findSearchOptions(a)));
            openSearch(screen);
            screen.onActivity(a -> {
                SearchOptions d = searchOptions(a);
                assertFalse(d.fast.isChecked());
                assertTrue(d.slow.isChecked());
                assertFalse(d.groupOptions.isShown());
                assertTrue(checkedSensitivity(d.sensitivity, 2));
                assertFalse(d.grouping.isChecked());
                assertFalse(d.gap.isShown());
                assertTrue(d.slice.isChecked());
                assertFalse(d.whole.isChecked());
                assertTrue(d.start.isEnabled());

                d.fast.performClick();
                assertTrue(d.fast.isChecked());
                assertTrue(d.groupOptions.isShown());
                d.sensitivity.getChildAt(1).performClick();
                assertTrue(checkedSensitivity(d.sensitivity, 1));
                d.grouping.performClick();
                assertTrue(d.grouping.isChecked());
                assertTrue(d.gap.isShown());
                d.whole.performClick();
                assertTrue(d.whole.isChecked());
                assertFalse(d.slice.isChecked());
            });
            closeSearch(screen);
            openSearch(screen);
            screen.onActivity(a -> {
                SearchOptions d = searchOptions(a);
                assertTrue(d.fast.isChecked());
                assertTrue(d.slow.isChecked());
                assertTrue(d.grouping.isChecked());
                assertTrue(checkedSensitivity(d.sensitivity, 1));
                assertTrue(d.groupOptions.isShown());
                assertTrue(d.gap.isShown());
                assertEquals(searchGapLabel(a, SpectrogramEvents.DEFAULT_GAP_SECONDS),
                        d.gap.getText().toString());
                assertTrue(d.whole.isChecked());
                assertFalse(d.slice.isChecked());
                assertTrue(d.slice.isShown());
                assertTrue(d.start.isEnabled());
                assertEquals(a.getString(R.string.search_start), d.start.getText().toString());
            });
        } finally {
            if (screen != null) screen.close();
            AtomSpectraSpectrogramData.instance.clear();
            file.delete();
            state.fitTime = savedFit;
            state.band = savedBand;
            state.recordingId = savedRecording;
            state.sbin = savedSbin;
            state.clearSelection();
            restoreSearchPreferences(prefs, groupingPresent, groupingSaved, gapPresent, gapSaved);
        }
    }

    @Test public void searchDialogValidatesCancelsAndResetsCustomGapAcrossReopen() throws Exception {
        File file = new File(app.getCacheDir(), "search-gap-" + System.nanoTime() + ".aswf");
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        boolean groupingPresent = prefs.contains(SEARCH_GROUPING);
        boolean groupingSaved = prefs.getBoolean(SEARCH_GROUPING, true);
        boolean gapPresent = prefs.contains(SEARCH_GAP);
        int gapSaved = prefs.getInt(SEARCH_GAP, SpectrogramEvents.DEFAULT_GAP_SECONDS);
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        SpectrogramBand savedBand = state.band;
        boolean savedFit = state.fitTime;
        String savedRecording = state.recordingId;
        int savedSbin = state.sbin;
        ActivityScenario<AtomSpectraSpectrogram> screen = null;
        try {
            writeBandArchive(file, 32, 32);
            prefs.edit().putBoolean(SEARCH_GROUPING, true)
                    .putInt(SEARCH_GAP, SpectrogramEvents.DEFAULT_GAP_SECONDS).apply();
            screen = launchBandScreen(file);
            openSearch(screen);
            assertSearchGapLabel(screen, SpectrogramEvents.DEFAULT_GAP_SECONDS);
            chooseSearchGap(screen, app.getString(R.string.search_gap_custom));
            screen.onActivity(a -> {
                SearchGapEditor editor = searchGapEditor(a);
                assertEquals(Integer.toString(SpectrogramEvents.DEFAULT_GAP_SECONDS),
                        editor.input.getText().toString());
                editor.input.setText("0");
                assertTrue(editor.ok.performClick());
                assertEquals(a.getString(R.string.search_gap_invalid), fieldError(editor.input));
                assertTrue(editor.input.isShown());
                editor.input.setText("1.5");
                assertTrue(editor.ok.performClick());
                assertEquals(a.getString(R.string.search_gap_invalid), fieldError(editor.input));
                assertTrue(editor.input.isShown());
                editor.cancel.performClick();
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            screen.onActivity(a -> assertNull(findSearchGapEditor(a)));
            assertSearchGapLabel(screen, SpectrogramEvents.DEFAULT_GAP_SECONDS);
            closeSearch(screen);
            openSearch(screen);
            assertSearchGapLabel(screen, SpectrogramEvents.DEFAULT_GAP_SECONDS);

            chooseSearchGap(screen, app.getString(R.string.search_gap_custom));
            screen.onActivity(a -> {
                SearchGapEditor editor = searchGapEditor(a);
                editor.input.setText("45");
                assertTrue(editor.ok.performClick());
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            screen.onActivity(a -> assertNull(findSearchGapEditor(a)));
            assertSearchGapLabel(screen, 45);
            closeSearch(screen);
            openSearch(screen);
            assertSearchGapLabel(screen, 45);

            chooseSearchGap(screen, app.getString(R.string.search_gap_custom));
            screen.onActivity(a -> {
                SearchGapEditor editor = searchGapEditor(a);
                assertEquals("45", editor.input.getText().toString());
                editor.input.setText("90");
                editor.cancel.performClick();
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            screen.onActivity(a -> assertNull(findSearchGapEditor(a)));
            assertSearchGapLabel(screen, 45);
            closeSearch(screen);
            openSearch(screen);
            assertSearchGapLabel(screen, 45);

            chooseSearchGap(screen, searchGapDuration(app, 30));
            assertSearchGapLabel(screen, 30);
            closeSearch(screen);
            openSearch(screen);
            assertSearchGapLabel(screen, 30);
        } finally {
            if (screen != null) screen.close();
            AtomSpectraSpectrogramData.instance.clear();
            file.delete();
            state.fitTime = savedFit;
            state.band = savedBand;
            state.recordingId = savedRecording;
            state.sbin = savedSbin;
            state.clearSelection();
            restoreSearchPreferences(prefs, groupingPresent, groupingSaved, gapPresent, gapSaved);
        }
    }

    private static final class SearchOptions {
        final android.widget.CheckBox fast, slow, grouping;
        final android.widget.RadioGroup sensitivity;
        final android.widget.RadioButton whole, slice;
        final android.widget.TextView gap, start;
        final View groupOptions, sliceHint, close;

        SearchOptions(android.widget.CheckBox fast, android.widget.CheckBox slow,
                      android.widget.CheckBox grouping, android.widget.RadioGroup sensitivity,
                      android.widget.RadioButton whole, android.widget.RadioButton slice,
                      android.widget.TextView gap, android.widget.TextView start,
                      View groupOptions, View sliceHint, View close) {
            this.fast = fast;
            this.slow = slow;
            this.grouping = grouping;
            this.sensitivity = sensitivity;
            this.whole = whole;
            this.slice = slice;
            this.gap = gap;
            this.start = start;
            this.groupOptions = groupOptions;
            this.sliceHint = sliceHint;
            this.close = close;
        }
    }

    private static SearchOptions findSearchOptions(AtomSpectraSpectrogram screen) {
        String startText = screen.getString(R.string.search_start);
        String closeText = screen.getString(android.R.string.cancel);
        for (View root : WindowInspector.getGlobalWindowViews()) {
            View fast = root.findViewById(R.id.searchBursts);
            if (!(fast instanceof android.widget.CheckBox) || !fast.isShown()) continue;
            View slow = root.findViewById(R.id.searchGrowth);
            View grouping = root.findViewById(R.id.searchGroupBursts);
            View sensitivity = root.findViewById(R.id.searchSensitivity);
            View whole = root.findViewById(R.id.searchWhole);
            View slice = root.findViewById(R.id.searchSlice);
            View hint = root.findViewById(R.id.searchSliceHint);
            View groupOptions = root.findViewById(R.id.searchGroupOptions);
            View gap = root.findViewById(R.id.searchGap);
            android.widget.TextView start = shownTextInRoot(root, startText);
            View close = shownContentDescriptionInRoot(root, closeText);
            if (slow instanceof android.widget.CheckBox && grouping instanceof android.widget.CheckBox
                    && sensitivity instanceof android.widget.RadioGroup
                    && whole instanceof android.widget.RadioButton && slice instanceof android.widget.RadioButton
                    && hint != null && groupOptions != null && gap instanceof android.widget.TextView
                    && start != null && close != null) {
                return new SearchOptions((android.widget.CheckBox) fast, (android.widget.CheckBox) slow,
                        (android.widget.CheckBox) grouping, (android.widget.RadioGroup) sensitivity,
                        (android.widget.RadioButton) whole, (android.widget.RadioButton) slice,
                        (android.widget.TextView) gap, start, groupOptions, hint, close);
            }
        }
        return null;
    }

    private static SearchOptions searchOptions(AtomSpectraSpectrogram screen) {
        SearchOptions options = findSearchOptions(screen);
        if (options == null) throw new AssertionError("Search options are not shown");
        return options;
    }

    private static boolean checkedSensitivity(android.widget.RadioGroup group, int index) {
        return group.getCheckedRadioButtonId() == group.getChildAt(index).getId();
    }

    private static android.widget.TextView shownTextInRoot(View root, String text) {
        ArrayList<View> views = new ArrayList<>();
        root.findViewsWithText(views, text, View.FIND_VIEWS_WITH_TEXT);
        for (View view : views) {
            if (view instanceof android.widget.TextView && view.isShown()
                    && text.contentEquals(((android.widget.TextView) view).getText())) {
                return (android.widget.TextView) view;
            }
        }
        return null;
    }

    private static View shownContentDescriptionInRoot(View root, String description) {
        ArrayList<View> views = new ArrayList<>();
        root.findViewsWithText(views, description, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
        for (View view : views) {
            CharSequence value = view.getContentDescription();
            if (view.isShown() && value != null && description.contentEquals(value)) return view;
        }
        return null;
    }

    private static void openSearch(ActivityScenario<AtomSpectraSpectrogram> screen) {
        screen.onActivity(a -> assertTrue(a.findViewById(R.id.spgSearch).performClick()));
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
    }

    private static void closeSearch(ActivityScenario<AtomSpectraSpectrogram> screen) {
        screen.onActivity(a -> assertTrue(searchOptions(a).close.performClick()));
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
    }

    private static String searchGapDuration(Context context, int seconds) {
        return seconds % 60 == 0 ? context.getString(R.string.search_gap_minutes, seconds / 60)
                : context.getString(R.string.search_gap_seconds, seconds);
    }

    private static String searchGapLabel(Context context, int seconds) {
        return context.getString(R.string.search_gap_label, searchGapDuration(context, seconds));
    }

    private static void assertSearchGapLabel(ActivityScenario<AtomSpectraSpectrogram> screen, int seconds) {
        screen.onActivity(a -> {
            SearchOptions d = searchOptions(a);
            assertTrue(d.grouping.isChecked());
            assertTrue(d.gap.isShown());
            assertEquals(searchGapLabel(a, seconds), d.gap.getText().toString());
        });
    }

    private static void chooseSearchGap(ActivityScenario<AtomSpectraSpectrogram> screen, String label) {
        screen.onActivity(a -> assertTrue(searchOptions(a).gap.performClick()));
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        assertTrue("Gap option not found: " + label, chooseShownListItem(screen, label));
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
    }

    private static boolean chooseShownListItem(ActivityScenario<AtomSpectraSpectrogram> screen, String expected) {
        AtomicBoolean clicked = new AtomicBoolean();
        screen.onActivity(a -> {
            for (View root : WindowInspector.getGlobalWindowViews()) {
                ArrayList<View> lists = new ArrayList<>();
                collectShown(root, android.widget.ListView.class, lists);
                for (View value : lists) {
                    android.widget.ListView list = (android.widget.ListView) value;
                    for (int i = 0; i < list.getCount(); i++) {
                        if (!expected.equals(String.valueOf(list.getItemAtPosition(i)))) continue;
                        View row = list.getChildAt(i - list.getFirstVisiblePosition());
                        clicked.set(list.performItemClick(row, i, list.getItemIdAtPosition(i)));
                        return;
                    }
                }
            }
        });
        return clicked.get();
    }

    private static final class SearchGapEditor {
        final EditText input;
        final Button ok, cancel;

        SearchGapEditor(EditText input, Button ok, Button cancel) {
            this.input = input;
            this.ok = ok;
            this.cancel = cancel;
        }
    }

    private static SearchGapEditor findSearchGapEditor(AtomSpectraSpectrogram screen) {
        String okText = screen.getString(android.R.string.ok);
        String cancelText = screen.getString(android.R.string.cancel);
        for (View root : WindowInspector.getGlobalWindowViews()) {
            ArrayList<View> fields = new ArrayList<>();
            collectShown(root, EditText.class, fields);
            if (fields.size() != 1) continue;
            ArrayList<View> buttons = new ArrayList<>();
            collectShown(root, Button.class, buttons);
            Button ok = null, cancel = null;
            for (View view : buttons) {
                Button button = (Button) view;
                if (okText.contentEquals(button.getText())) ok = button;
                if (cancelText.contentEquals(button.getText())) cancel = button;
            }
            if (ok != null && cancel != null) return new SearchGapEditor((EditText) fields.get(0), ok, cancel);
        }
        return null;
    }

    private static SearchGapEditor searchGapEditor(AtomSpectraSpectrogram screen) {
        SearchGapEditor editor = findSearchGapEditor(screen);
        if (editor == null) throw new AssertionError("Custom gap editor is not shown");
        return editor;
    }

    private static String fieldError(EditText field) {
        return field.getError() == null ? null : field.getError().toString();
    }

    private static void restoreSearchPreferences(SharedPreferences prefs,
            boolean groupingPresent, boolean grouping, boolean gapPresent, int gap) {
        SharedPreferences.Editor editor = prefs.edit();
        if (groupingPresent) editor.putBoolean(SEARCH_GROUPING, grouping);
        else editor.remove(SEARCH_GROUPING);
        if (gapPresent) editor.putInt(SEARCH_GAP, gap);
        else editor.remove(SEARCH_GAP);
        editor.apply();
    }
    private static void writeBandArchive(File file, boolean calibrated) throws Exception {
        writeBandArchive(file, 32, calibrated ? 32 : 0);
    }

    private static void writeBandArchive(File file, int rows, int calibratedRows) throws Exception {
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 1024)) {
            for (int i = 0; i < rows; i++) {
                boolean calibrated = i < calibratedRows;
                long[] counts = new long[1024];
                counts[(i * 37 + 11) % counts.length] = i + 1;
                java.util.Map<Integer, byte[]> fields = new java.util.LinkedHashMap<>();
                writer.write(aswf8.Spectrum.of((1700000000000L + 15000L * (i + 1)) * 10000L,
                        15000000, 1, i, calibrated ? 255 : 0, counts,
                        calibrated ? new double[]{0, 1.76} : null, fields));
            }
            writer.complete();
        }
    }

    private ActivityScenario<AtomSpectraSpectrogram> launchBandScreen(File file) throws Exception {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        SpectrogramArchive archive = new SpectrogramArchive();
        SpectrogramArchive.Part part = new SpectrogramArchive.Part(file, 8, new CancellationToken());
        part.displayName = "band-dialog.aswf";
        archive.append(part);
        model.clear();
        model.replace(archive.window(0, 32, new CancellationToken(), n -> {}), archive, 0);
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        state.onNewRecording(archive.id);
        state.resetVerticalScroll(false);
        ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        return screen;
    }

    private static final class BandEditor {
        final RadioButton channels;
        final RadioButton energy;
        final EditText lower;
        final EditText upper;
        final Button apply;
        final Button cancel;

        BandEditor(RadioButton channels, RadioButton energy, EditText lower, EditText upper,
                   Button apply, Button cancel) {
            this.channels = channels;
            this.energy = energy;
            this.lower = lower;
            this.upper = upper;
            this.apply = apply;
            this.cancel = cancel;
        }
    }

    private static BandEditor findBandEditor(AtomSpectraSpectrogram screen) {
        String energyText = screen.getString(R.string.spg_energy);
        String applyText = screen.getString(R.string.spg_band_apply);
        String cancelText = screen.getString(android.R.string.cancel);
        for (View root : WindowInspector.getGlobalWindowViews()) {
            ArrayList<View> radios = new ArrayList<>();
            collectShown(root, RadioButton.class, radios);
            RadioButton energy = null;
            for (View view : radios) {
                RadioButton radio = (RadioButton) view;
                if (energyText.contentEquals(radio.getText())) {
                    energy = radio;
                    break;
                }
            }
            if (energy == null || !(energy.getParent() instanceof ViewGroup)) continue;
            ViewGroup group = (ViewGroup) energy.getParent();
            RadioButton channels = null;
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = group.getChildAt(i);
                if (child instanceof RadioButton && child != energy) {
                    channels = (RadioButton) child;
                    break;
                }
            }
            ArrayList<View> fields = new ArrayList<>();
            collectShown(root, EditText.class, fields);
            ArrayList<View> buttons = new ArrayList<>();
            collectShown(root, Button.class, buttons);
            Button apply = null, cancel = null;
            for (View view : buttons) {
                Button button = (Button) view;
                if (applyText.contentEquals(button.getText())) apply = button;
                if (cancelText.contentEquals(button.getText())) cancel = button;
            }
            if (channels != null && fields.size() == 2 && apply != null && cancel != null) {
                return new BandEditor(channels, energy, (EditText) fields.get(0), (EditText) fields.get(1),
                        apply, cancel);
            }
        }
        return null;
    }

    private static BandEditor bandEditor(AtomSpectraSpectrogram screen) {
        BandEditor editor = findBandEditor(screen);
        if (editor == null) throw new AssertionError("Band dialog is not shown");
        return editor;
    }

    private static void collectShown(View view, Class<?> type, ArrayList<View> out) {
        if (view == null || !view.isShown()) return;
        if (type.isInstance(view)) out.add(view);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) collectShown(group.getChildAt(i), type, out);
        }
    }

    private static double bandNumber(EditText field) {
        return Double.parseDouble(field.getText().toString().trim().replace(',', '.'));
    }

    private static final class AxisEditor {
        final android.widget.CheckBox auto;
        final EditText lower;
        final EditText upper;
        final Button ok;
        final Button cancel;

        AxisEditor(android.widget.CheckBox auto, EditText lower, EditText upper, Button ok, Button cancel) {
            this.auto = auto;
            this.lower = lower;
            this.upper = upper;
            this.ok = ok;
            this.cancel = cancel;
        }
    }

    private static AxisEditor findAxisEditor(AtomSpectraSpectrogram screen) {
        String autoText = screen.getString(R.string.event_auto);
        String okText = screen.getString(android.R.string.ok);
        String cancelText = screen.getString(android.R.string.cancel);
        for (View root : WindowInspector.getGlobalWindowViews()) {
            ArrayList<View> checks = new ArrayList<>();
            collectShown(root, android.widget.CheckBox.class, checks);
            android.widget.CheckBox auto = null;
            for (View view : checks) {
                android.widget.CheckBox box = (android.widget.CheckBox) view;
                if (autoText.contentEquals(box.getText())) {
                    auto = box;
                    break;
                }
            }
            if (auto == null) continue;
            ArrayList<View> fields = new ArrayList<>();
            collectShown(root, EditText.class, fields);
            ArrayList<View> buttons = new ArrayList<>();
            collectShown(root, Button.class, buttons);
            Button ok = null, cancel = null;
            for (View view : buttons) {
                Button button = (Button) view;
                if (okText.contentEquals(button.getText())) ok = button;
                if (cancelText.contentEquals(button.getText())) cancel = button;
            }
            if (fields.size() == 2 && ok != null && cancel != null) {
                return new AxisEditor(auto, (EditText) fields.get(0), (EditText) fields.get(1), ok, cancel);
            }
        }
        return null;
    }

    private static AxisEditor axisEditor(AtomSpectraSpectrogram screen) {
        AxisEditor editor = findAxisEditor(screen);
        if (editor == null) throw new AssertionError("Axis dialog is not shown");
        return editor;
    }

    private static double axisNumber(EditText field) {
        return Double.parseDouble(field.getText().toString().trim().replace(',', '.'));
    }

    private static SpectrogramEventFrame.RateAxis displayedAxis(AtomSpectraSpectrogram screen, boolean peak) {
        AtomSpectraSpectrogramView plot = screen.findViewById(R.id.viewSpectrogram);
        return plot.rates().axis(peak);
    }

    private static String bandError(EditText field) {
        return field.getError() == null ? null : field.getError().toString();
    }
    private static double peak(double x, double width) { return Math.exp(-.5*x*x/(width*width)); }

    private static void chooseComparison(ActivityScenario<AtomSpectraSpectrogram> screen,
                                         SpectrogramComparison.Mode target, String expected, String... absent) {
        AtomicBoolean compact = new AtomicBoolean();
        screen.onActivity(a -> {
            SpectrogramComparison modes = comparisonModes(comparisonWindow(a));
            assertNotNull(modes);
            View item = modes.button(target);
            compact.set(!item.isShown());
            if (compact.get()) item = modes.getChildAt(modes.getChildCount() - 1);
            assertTrue(item.isShown());
            assertTrue(item.performClick());
        });
        if (compact.get()) {
            // Idle can precede both focus transfer and layout of the new dialog.
            AtomicBoolean clicked = new AtomicBoolean();
            long until = android.os.SystemClock.uptimeMillis() + 5000;
            while (!clicked.get() && android.os.SystemClock.uptimeMillis() < until) {
                screen.onActivity(a -> {
                    for (View root : WindowInspector.getGlobalWindowViews()) {
                        if (!root.hasWindowFocus()) continue;
                        ArrayList<View> lists = new ArrayList<>();
                        collectShown(root, android.widget.ListView.class, lists);
                        for (View list : lists) {
                            android.widget.ListView choices = (android.widget.ListView) list;
                            for (int i = 0; i < choices.getCount(); i++) {
                                if (!a.getString(target.label).equals(choices.getItemAtPosition(i))) continue;
                                View option = choices.getChildAt(i - choices.getFirstVisiblePosition());
                                if (option == null || !option.isShown()) continue;
                                assertTrue(choices.performItemClick(option, i, choices.getItemIdAtPosition(i)));
                                clicked.set(true);
                                return;
                            }
                        }
                    }
                });
                if (!clicked.get()) android.os.SystemClock.sleep(16);
            }
            assertTrue("No visible option for " + target, clicked.get());
        }
        awaitComparisonText(screen, expected);
        screen.onActivity(a -> {
            assertEquals(target, SpectrogramUIViewState.instance.comparison);
            View root = comparisonWindow(a);
            for (String text : absent) assertFalse(text, hasShownText(root, text));
        });
    }

    private static SpectrogramComparison comparisonModes(View root) {
        ArrayList<View> modes = new ArrayList<>();
        collectShown(root, SpectrogramComparison.class, modes);
        if (modes.isEmpty()) return null;
        assertEquals(1, modes.size());
        return (SpectrogramComparison) modes.get(0);
    }

    private static void assertFirstMinute(String caption) {
        java.text.SimpleDateFormat clock = new java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault());
        assertTrue(caption, caption.contains(clock.format(new java.util.Date(1700000000000L))));
        assertTrue(caption, caption.contains(clock.format(new java.util.Date(1700000060000L))));
    }

    @Test public void comparisonWithoutReferenceLabelsSingleSelectionAndFollowsSelectionChange() throws Exception {
        File file = new File(app.getCacheDir(), "compare-single-" + System.nanoTime() + ".aswf");
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        SpectrogramComparison.Mode savedComparison = state.comparison;
        SpectrogramBand savedBand = state.band;
        String savedRecording = state.recordingId;
        int savedSbin = state.sbin;
        boolean savedPreview = prefs.getBoolean(Constants.CONFIG.CONF_SPG_PREVIEW_VISIBLE, false);
        boolean savedBackground = prefs.getBoolean(Constants.CONFIG.CONF_SPG_BACKGROUND_VISIBLE, true);
        ActivityScenario<AtomSpectraSpectrogram> screen = null;
        try {
            writeComparisonArchive(file);
            screen = launchBandScreen(file);
            final String[] rates = new String[2];
            screen.onActivity(a -> {
                String cps = a.getString(R.string.spg_cps);
                String ten = String.format(java.util.Locale.getDefault(), "%.2f", 10d);
                rates[0] = a.getString(R.string.spg_slice_rate, ten, cps);
                rates[1] = a.getString(R.string.event_interval,
                        a.getString(R.string.event_bg), a.getString(R.string.spg_rate_value, ten));
            });
            String sliceRate = rates[0], backgroundRate = rates[1];
            screen.onActivity(a -> {
                state.clearSelection();
                state.comparison = SpectrogramComparison.Mode.OVERLAY;
                a.applyRegion(false, 0, 3);
                assertTrue(a.findViewById(R.id.spvExpand).performClick());
            });
            awaitComparisonText(screen, sliceRate);
            screen.onActivity(a -> {
                View root = comparisonWindow(a);
                assertNull(comparisonModes(root));
                View background = root.findViewById(R.id.spgBackground);
                assertNotNull(background);
                assertFalse(background.isShown());
                android.widget.TextView selected = root.findViewById(R.id.spgSelect);
                String caption = selected.getText().toString();
                assertTrue(caption, caption.contains(a.getString(R.string.event_sliced)));
                assertFirstMinute(caption);
                assertFalse(caption, caption.contains(a.getString(R.string.event_bg)));
            });
            screen.onActivity(a -> {
                View root = comparisonWindow(a);
                assertTrue(hasShownText(root, sliceRate));
                assertFalse(hasShownText(root, a.getString(R.string.event_bad_grid)));
                assertNull(comparisonModes(root));
                assertFalse(root.findViewById(R.id.spgBackground).isShown());
                android.widget.TextView selected = root.findViewById(R.id.spgSelect);
                assertTrue(selected.getText().toString().contains(a.getString(R.string.event_sliced)));
                root.findViewById(R.id.buttonPreviewToggle).performClick();
            });
            awaitComparisonClosed(screen);
            screen.onActivity(a -> {
                state.clearSelection();
                state.setBackgroundVisible(true, prefs);
                a.applyRegion(true, 0, 3);
                assertTrue(a.findViewById(R.id.spvExpand).performClick());
            });
            awaitComparisonText(screen, backgroundRate);
            screen.onActivity(a -> {
                View root = comparisonWindow(a);
                assertNull(comparisonModes(root));
                View background = root.findViewById(R.id.spgBackground);
                assertNotNull(background);
                assertFalse(background.isShown());
                android.widget.TextView selected = root.findViewById(R.id.spgSelect);
                String caption = selected.getText().toString();
                assertTrue(caption, caption.contains(a.getString(R.string.event_bg)));
                assertFalse(caption, caption.contains(a.getString(R.string.event_sliced)));
                assertFirstMinute(caption);
            });
            screen.onActivity(a -> {
                View root = comparisonWindow(a);
                assertTrue(hasShownText(root, backgroundRate));
                assertFalse(hasShownText(root, a.getString(R.string.event_bad_grid)));
                assertFalse(hasShownText(root, sliceRate));
                assertNull(comparisonModes(root));
                root.findViewById(R.id.buttonPreviewToggle).performClick();
            });
        } finally {
            if (screen != null) screen.close();
            AtomSpectraSpectrogramData.instance.clear();
            file.delete();
            state.clearSelection();
            state.band = savedBand;
            state.recordingId = savedRecording;
            state.sbin = savedSbin;
            state.comparison = savedComparison;
            state.setPreviewVisible(savedPreview, prefs);
            state.setBackgroundVisible(savedBackground, prefs);
        }
    }

    @Test public void comparisonWithDifferentGridsRejectsReferenceModesUntilSelectionMatchesAgain() throws Exception {
        File file = new File(app.getCacheDir(), "compare-grids-" + System.nanoTime() + ".aswf");
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        SpectrogramComparison.Mode savedComparison = state.comparison;
        SpectrogramBand savedBand = state.band;
        String savedRecording = state.recordingId;
        int savedSbin = state.sbin;
        boolean savedPreview = prefs.getBoolean(Constants.CONFIG.CONF_SPG_PREVIEW_VISIBLE, false);
        boolean savedBackground = prefs.getBoolean(Constants.CONFIG.CONF_SPG_BACKGROUND_VISIBLE, true);
        ActivityScenario<AtomSpectraSpectrogram> screen = null;
        try {
            writeComparisonArchive(file);
            screen = launchBandScreen(file);
            final String[] rates = new String[5];
            screen.onActivity(a -> {
                String cps = a.getString(R.string.spg_cps);
                String ten = String.format(java.util.Locale.getDefault(), "%.2f", 10d);
                rates[0] = a.getString(R.string.spg_slice_rate, ten, cps);
                rates[1] = a.getString(R.string.event_interval,
                        a.getString(R.string.event_bg), a.getString(R.string.spg_rate_value, ten));
                rates[2] = a.getString(R.string.spg_net_rate, String.format(java.util.Locale.getDefault(), "%+.3f", 0d), cps);
                rates[3] = a.getString(R.string.event_rates,
                        a.getString(R.string.event_rate_total), ten, ten, cps);
                rates[4] = a.getString(R.string.event_bad_grid);
            });
            String sliceRate = rates[0], backgroundRate = rates[1], differenceRate = rates[2];
            String overlayRate = rates[3], badGrid = rates[4];
            screen.onActivity(a -> {
                state.clearSelection();
                state.setBackgroundVisible(true, prefs);
                state.comparison = SpectrogramComparison.Mode.OVERLAY;
                a.applyRegion(false, 0, 3);
                a.applyRegion(true, 8, 11);
                assertTrue(a.findViewById(R.id.spvExpand).performClick());
            });
            awaitComparisonText(screen, overlayRate);
            chooseComparison(screen, SpectrogramComparison.Mode.DIFFERENCE, differenceRate, overlayRate, badGrid);
            screen.onActivity(a -> comparisonWindow(a).findViewById(R.id.buttonPreviewToggle).performClick());
            awaitComparisonClosed(screen);
            screen.onActivity(a -> {
                assertEquals(SpectrogramComparison.Mode.DIFFERENCE, state.comparison);
                a.applyRegion(true, 16, 19);
                assertTrue(a.findViewById(R.id.spvExpand).performClick());
            });
            awaitComparisonText(screen, badGrid);
            for (SpectrogramComparison.Mode mode : new SpectrogramComparison.Mode[]{
                    SpectrogramComparison.Mode.OVERLAY, SpectrogramComparison.Mode.DIFFERENCE,
                    SpectrogramComparison.Mode.BACKGROUND})
                chooseComparison(screen, mode, badGrid, overlayRate, differenceRate, backgroundRate, sliceRate);
            chooseComparison(screen, SpectrogramComparison.Mode.SLICE, sliceRate, badGrid);
            screen.onActivity(a -> comparisonWindow(a).findViewById(R.id.buttonPreviewToggle).performClick());
            awaitComparisonClosed(screen);
            screen.onActivity(a -> {
                assertEquals(SpectrogramComparison.Mode.SLICE, state.comparison);
                a.applyRegion(true, 8, 11);
                assertTrue(a.findViewById(R.id.spvExpand).performClick());
            });
            awaitComparisonText(screen, sliceRate);
            chooseComparison(screen, SpectrogramComparison.Mode.DIFFERENCE, differenceRate, badGrid);
            chooseComparison(screen, SpectrogramComparison.Mode.BACKGROUND, backgroundRate, differenceRate, badGrid);
            chooseComparison(screen, SpectrogramComparison.Mode.OVERLAY, overlayRate, backgroundRate, badGrid);
            screen.onActivity(a -> comparisonWindow(a).findViewById(R.id.buttonPreviewToggle).performClick());
            awaitComparisonClosed(screen);
        } finally {
            if (screen != null) screen.close();
            AtomSpectraSpectrogramData.instance.clear();
            file.delete();
            state.clearSelection();
            state.band = savedBand;
            state.recordingId = savedRecording;
            state.sbin = savedSbin;
            state.comparison = savedComparison;
            state.setPreviewVisible(savedPreview, prefs);
            state.setBackgroundVisible(savedBackground, prefs);
        }
    }

    @Test public void fullComparisonRestoresZoomModeAndSelectionAcrossRecreate() throws Exception {
        File file = new File(app.getCacheDir(), "compare-recreate-" + System.nanoTime() + ".aswf");
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        SpectrogramComparison.Mode savedComparison = state.comparison;
        SpectrogramBand savedBand = state.band;
        String savedRecording = state.recordingId;
        int savedSbin = state.sbin;
        boolean savedPreview = prefs.getBoolean(Constants.CONFIG.CONF_SPG_PREVIEW_VISIBLE, false);
        boolean savedBackground = prefs.getBoolean(Constants.CONFIG.CONF_SPG_BACKGROUND_VISIBLE, true);
        ActivityScenario<AtomSpectraSpectrogram> screen = null;
        try {
            writeComparisonArchive(file);
            screen = launchBandScreen(file);
            final String[] rates = new String[3];
            screen.onActivity(a -> {
                String cps = a.getString(R.string.spg_cps);
                String ten = String.format(java.util.Locale.getDefault(), "%.2f", 10d);
                rates[0] = a.getString(R.string.event_rates, a.getString(R.string.event_rate_total),
                        ten, ten, cps);
                rates[1] = a.getString(R.string.spg_net_rate, String.format(java.util.Locale.getDefault(), "%+.3f", 0d), cps);
                rates[2] = a.getString(R.string.event_bad_grid);
            });
            String overlayRate = rates[0], differenceRate = rates[1], badGrid = rates[2];
            screen.onActivity(a -> {
                state.clearSelection();
                state.setBackgroundVisible(true, prefs);
                state.comparison = SpectrogramComparison.Mode.OVERLAY;
                a.applyRegion(false, 0, 3);
                a.applyRegion(true, 8, 11);
                assertTrue(a.findViewById(R.id.spvExpand).performClick());
            });
            awaitComparisonText(screen, overlayRate);
            chooseComparison(screen, SpectrogramComparison.Mode.DIFFERENCE, differenceRate,
                    overlayRate, badGrid);
            AtomSpectraSpectrogramPreviewView curves = awaitComparisonPreview(screen, differenceRate);

            final View[] originalWindow = new View[1];
            final String[] periods = new String[2];
            final long[] selectedRows = new long[4];
            final int[] zoom = new int[2];
            final float[] verticalZoom = new float[1];
            screen.onActivity(a -> {
                View root = comparisonWindow(a);
                originalWindow[0] = root;
                assertSame(curves, comparisonPreview(root));
                android.widget.TextView foreground = root.findViewById(R.id.spgSelect);
                android.widget.TextView background = root.findViewById(R.id.spgBackground);
                periods[0] = background.getText().toString();
                periods[1] = foreground.getText().toString();
                assertFalse(periods[0].isEmpty());
                assertFalse(periods[1].isEmpty());
                assertNotEquals(periods[0], periods[1]);

                AtomSpectraSpectrogramData.Snapshot page =
                        ((AtomSpectraSpectrogramView) a.findViewById(R.id.viewSpectrogram)).getSnapshot();
                assertTrue(state.fgSelected);
                assertTrue(state.bgSelected);
                assertTrue(state.backgroundVisible);
                selectedRows[0] = page.globalRow(state.fgLeftBound);
                selectedRows[1] = page.globalRow(state.fgRightBound);
                selectedRows[2] = page.globalRow(state.bgLeftBound);
                selectedRows[3] = page.globalRow(state.bgRightBound);
                assertArrayEquals(new long[]{0, 3, 8, 11}, selectedRows);
                SpectrogramComparison modes = comparisonModes(root);
                assertNotNull(modes);
                assertTrue(modes.button(SpectrogramComparison.Mode.DIFFERENCE).isSelected());
                assertFalse(modes.button(SpectrogramComparison.Mode.OVERLAY).isSelected());

                int beforeFirst = curves.zoomFirst();
                int beforeWidth = curves.zoomWidth();
                float beforeVertical = curves.zoomVertical();
                int left = Math.max(0, beforeFirst);
                int right = left + beforeWidth;
                assertTrue("preview must start with a visible channel range", beforeWidth > 0);
                pinchPreview(curves, true);
                pinchPreview(curves, false);
                zoom[0] = curves.zoomFirst();
                zoom[1] = curves.zoomWidth();
                verticalZoom[0] = curves.zoomVertical();
                assertTrue("horizontal pinch must narrow the channel range",
                        zoom[1] > 0 && zoom[1] < beforeWidth);
                assertTrue("horizontal pinch must move the left bound inside the original range",
                        zoom[0] >= left && zoom[0] < right);
                assertTrue("horizontal pinch must keep the right bound inside the original range",
                        zoom[0] + zoom[1] <= right + 1);
                assertTrue("vertical pinch must increase vertical magnification",
                        verticalZoom[0] > beforeVertical);
            });

            screen.recreate();
            AtomSpectraSpectrogramPreviewView restored = awaitComparisonPreview(screen, differenceRate);
            screen.onActivity(a -> {
                View root = comparisonWindow(a);
                assertNotSame(originalWindow[0], root);
                assertSame(restored, comparisonPreview(root));
                assertEquals("background range must survive recreate", periods[0],
                        ((android.widget.TextView) root.findViewById(R.id.spgBackground)).getText().toString());
                assertEquals("foreground range must survive recreate", periods[1],
                        ((android.widget.TextView) root.findViewById(R.id.spgSelect)).getText().toString());
                assertTrue(hasShownText(root, differenceRate));
                assertFalse(hasShownText(root, overlayRate));
                assertFalse(hasShownText(root, badGrid));
                assertEquals(SpectrogramComparison.Mode.DIFFERENCE, state.comparison);
                SpectrogramComparison modes = comparisonModes(root);
                assertNotNull(modes);
                assertTrue(modes.button(SpectrogramComparison.Mode.DIFFERENCE).isSelected());
                assertFalse(modes.button(SpectrogramComparison.Mode.OVERLAY).isSelected());
                assertEquals("left zoom bound must survive recreate", zoom[0], restored.zoomFirst());
                assertEquals("zoom width must survive recreate", zoom[1], restored.zoomWidth());
                assertEquals("vertical zoom must survive recreate", verticalZoom[0],
                        restored.zoomVertical(), 0f);

                assertTrue(state.fgSelected);
                assertTrue(state.bgSelected);
                assertTrue(state.backgroundVisible);
                AtomSpectraSpectrogramData.Snapshot page =
                        ((AtomSpectraSpectrogramView) a.findViewById(R.id.viewSpectrogram)).getSnapshot();
                assertArrayEquals("selected bounds must survive recreate", selectedRows, new long[]{
                        page.globalRow(state.fgLeftBound), page.globalRow(state.fgRightBound),
                        page.globalRow(state.bgLeftBound), page.globalRow(state.bgRightBound)});
            });
            screen.onActivity(a -> comparisonWindow(a).findViewById(R.id.buttonPreviewToggle).performClick());
            awaitComparisonClosed(screen);
        } finally {
            if (screen != null) screen.close();
            AtomSpectraSpectrogramData.instance.clear();
            file.delete();
            state.clearSelection();
            state.band = savedBand;
            state.recordingId = savedRecording;
            state.sbin = savedSbin;
            state.comparison = savedComparison;
            state.setPreviewVisible(savedPreview, prefs);
            state.setBackgroundVisible(savedBackground, prefs);
        }
    }

    private static AtomSpectraSpectrogramPreviewView awaitComparisonPreview(
            ActivityScenario<AtomSpectraSpectrogram> screen, String expected) {
        long deadline = SystemClock.uptimeMillis() + 5000;
        while (SystemClock.uptimeMillis() < deadline) {
            java.util.concurrent.atomic.AtomicReference<AtomSpectraSpectrogramPreviewView> ready =
                    new java.util.concurrent.atomic.AtomicReference<>();
            screen.onActivity(a -> {
                View root = findComparisonWindow(a);
                if (root == null || !hasShownText(root, expected)) return;
                AtomSpectraSpectrogramPreviewView preview = findComparisonPreview(root);
                if (preview != null && preview.getWidth() > 0 && preview.getHeight() > 0) ready.set(preview);
            });
            if (ready.get() != null) return ready.get();
            Thread.yield();
        }
        throw new AssertionError("Comparison preview did not lay out: " + expected);
    }

    private static AtomSpectraSpectrogramPreviewView findComparisonPreview(View root) {
        ArrayList<View> previews = new ArrayList<>();
        collectShown(root, AtomSpectraSpectrogramPreviewView.class, previews);
        return previews.size() == 1 ? (AtomSpectraSpectrogramPreviewView) previews.get(0) : null;
    }

    private static AtomSpectraSpectrogramPreviewView comparisonPreview(View root) {
        AtomSpectraSpectrogramPreviewView preview = findComparisonPreview(root);
        if (preview == null) throw new AssertionError("Comparison preview is not shown uniquely");
        return preview;
    }

    @Test public void previewCancelledAndInterruptedPinchesCannotPanOrClick() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            AtomSpectraSpectrogramPreviewView view = new AtomSpectraSpectrogramPreviewView(app);
            view.layout(0, 0, 840, 420);
            view.setSpectra(null, new double[128], null, null);
            view.setInteractive(true);
            int[] taps = {0};
            view.setOnClickListener(v -> taps[0]++);
            view.restoreZoom(32, 128, 64, 2);
            long now = SystemClock.uptimeMillis();
            // Cancel during a two-finger gesture, then deliver a late move and release.
            previewEvent(view, now, MotionEvent.ACTION_DOWN, 300);
            previewEvent(view, now, MotionEvent.ACTION_POINTER_DOWN | 256, 300, 450);
            previewEvent(view, now, MotionEvent.ACTION_CANCEL, 300, 450);
            previewEvent(view, now, MotionEvent.ACTION_MOVE, 150, 750);
            previewEvent(view, now, MotionEvent.ACTION_UP, 300);
            assertEquals(32, view.zoomFirst());
            assertEquals(64, view.zoomWidth());
            assertEquals(0, taps[0]);

            // A split stream can lose one pointer without delivering its release.
            previewEvent(view, now, MotionEvent.ACTION_DOWN, 300);
            previewEvent(view, now, MotionEvent.ACTION_POINTER_DOWN | 256, 300, 450);
            previewEvent(view, now, MotionEvent.ACTION_MOVE, 100);
            previewEvent(view, now, MotionEvent.ACTION_UP, 300);
            assertEquals(32, view.zoomFirst());
            assertEquals(0, taps[0]);
            // Outside events are not clicks. A pair without an initial span cannot zoom.
            previewEvent(view, now, MotionEvent.ACTION_DOWN, 300);
            previewEvent(view, now, MotionEvent.ACTION_OUTSIDE, 100);
            previewEvent(view, now, MotionEvent.ACTION_MOVE, 300, 730);
            assertEquals(64, view.zoomWidth());
            assertEquals(2f, view.zoomVertical(), 0f);
            previewEvent(view, now, MotionEvent.ACTION_UP, 300);
            assertEquals(1, taps[0]);
            pinchPreview(view, true);
            assertTrue(view.zoomWidth() < 64);
            assertEquals(1, taps[0]);
        });
    }

    private static void previewEvent(View view, long down, int action, int... positions) {
        MotionEvent.PointerProperties[] props = new MotionEvent.PointerProperties[positions.length];
        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[positions.length];
        for (int i = 0; i < positions.length; i++) {
            props[i] = new MotionEvent.PointerProperties();
            props[i].id = i;
            coords[i] = new MotionEvent.PointerCoords();
            coords[i].x = positions[i];
            coords[i].y = 190;
        }
        MotionEvent event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, positions.length,
                props, coords, 0, 0, 1, 1, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
        try {
            assertTrue(view.onTouchEvent(event));
        } finally {
            event.recycle();
        }
    }

    @Test public void previewOnlyDrawsTheProbeInsideItsCurrentChannelWindow() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            class ProbeCanvas extends android.graphics.Canvas {
                int labels;
                @Override public void drawRect(float l, float t, float r, float b, android.graphics.Paint p) {
                    if (p.getColor() == 0xf020272a) labels++;
                }
            }
            AtomSpectraSpectrogramPreviewView view = new AtomSpectraSpectrogramPreviewView(app);
            view.layout(0, 0, 840, 420);
            view.setInteractive(true);
            view.setSpectra(null, new double[128], null, null);
            view.inspectPoint();
            ProbeCanvas canvas = new ProbeCanvas();
            view.draw(canvas);
            assertEquals(1, canvas.labels);
            view.restoreZoom(0, 128, 16, 1);
            view.draw(canvas);
            assertEquals(1, canvas.labels);
            view.restoreZoom(48, 128, 32, 1);
            view.draw(canvas);
            assertEquals(2, canvas.labels);
            view.resetZoom();
        });
    }

    private static void pinchPreview(View view, boolean horizontal) {
        float width = view.getWidth(), height = view.getHeight();
        assertTrue("preview has no layout", width > 0 && height > 0);
        long now = SystemClock.uptimeMillis();
        int[] actions = {MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN | 256,
                MotionEvent.ACTION_MOVE, MotionEvent.ACTION_POINTER_UP | 256, MotionEvent.ACTION_UP};
        MotionEvent.PointerProperties firstPointer = new MotionEvent.PointerProperties();
        MotionEvent.PointerProperties secondPointer = new MotionEvent.PointerProperties();
        firstPointer.id = 0;
        secondPointer.id = 1;
        for (int i = 0; i < actions.length; i++) {
            MotionEvent.PointerCoords first = new MotionEvent.PointerCoords();
            MotionEvent.PointerCoords second = new MotionEvent.PointerCoords();
            if (horizontal) {
                first.x = width * (i == 0 ? .5f : i == 1 ? .4f : .1f);
                first.y = height * .5f;
                second.x = width * (i == 1 ? .6f : .9f);
                second.y = height * .5f;
            } else {
                first.x = width * .5f;
                first.y = height * (i == 0 ? .5f : i == 1 ? .4f : .1f);
                second.x = width * .5f;
                second.y = height * (i == 1 ? .6f : .9f);
            }
            int pointers = i == 0 || i == actions.length - 1 ? 1 : 2;
            MotionEvent event = MotionEvent.obtain(now, now + i * 16L, actions[i], pointers,
                    new MotionEvent.PointerProperties[]{firstPointer, secondPointer},
                    new MotionEvent.PointerCoords[]{first, second}, 0, 0, 1, 1, 0, 0,
                    android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
            boolean handled = view.dispatchTouchEvent(event);
            event.recycle();
            assertTrue("preview did not handle pinch", handled);
        }
    }

    private static View comparisonWindow(AtomSpectraSpectrogram activity) {
        View root = findComparisonWindow(activity);
        if (root == null) throw new AssertionError("Comparison dialog is not shown");
        return root;
    }

    private static View findComparisonWindow(AtomSpectraSpectrogram activity) {
        String back = activity.getString(R.string.event_back);
        for (View root : WindowInspector.getGlobalWindowViews()) {
            View close = root.findViewById(R.id.buttonPreviewToggle);
            if (close != null && close.getWindowToken() != null && close.isShown()
                    && back.contentEquals(close.getContentDescription())) return root;
        }
        return null;
    }

    private static boolean hasShownText(View root, String expected) {
        ArrayList<View> views = new ArrayList<>();
        collectShown(root, android.widget.TextView.class, views);
        for (View view : views) {
            if (expected.contentEquals(((android.widget.TextView) view).getText())) return true;
        }
        return false;
    }

    private static View awaitComparisonText(ActivityScenario<AtomSpectraSpectrogram> screen, String expected) {
        long deadline = SystemClock.uptimeMillis() + 5000;
        while (SystemClock.uptimeMillis() < deadline) {
            java.util.concurrent.atomic.AtomicReference<View> ready =
                    new java.util.concurrent.atomic.AtomicReference<>();
            screen.onActivity(a -> {
                View root = findComparisonWindow(a);
                if (root != null && hasShownText(root, expected)) ready.set(root);
            });
            if (ready.get() != null) return ready.get();
            Thread.yield();
        }
        throw new AssertionError("Comparison did not show: " + expected);
    }

    private static void awaitComparisonClosed(ActivityScenario<AtomSpectraSpectrogram> screen) {
        long deadline = SystemClock.uptimeMillis() + 5000;
        while (SystemClock.uptimeMillis() < deadline) {
            AtomicBoolean shown = new AtomicBoolean(true);
            screen.onActivity(a -> shown.set(findComparisonWindow(a) != null));
            if (!shown.get()) return;
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            Thread.yield();
        }
        throw new AssertionError("Comparison dialog remained open");
    }

    @Test public void unavailableHistoryReportsBothDetailFailuresAndAllowsExactRetry() throws Exception {
        File file = new File(app.getCacheDir(), "missing-band-" + System.nanoTime() + ".aswf");
        File held = new File(file.getPath() + ".held");
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean visible = state.backgroundVisible;
        SpectrogramSelectionPreview preview = new SpectrogramSelectionPreview();
        SpectrogramDisplay[] display = new SpectrogramDisplay[1];
        try {
            writeComparisonArchive(file);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = launchBandScreen(file)) {
                SpectrogramArchive archive = data.archive();
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    AtomSpectraSpectrogramData.Snapshot page = plot.getSnapshot();
                    state.clearSelection();
                    state.backgroundVisible = true;
                    state.selectRegion(false);
                    state.fgLeftBound = page.project(0);
                    state.fgRightBound = page.project(3);
                    state.selectRegion(true);
                    state.bgLeftBound = page.project(8);
                    state.bgRightBound = page.project(11);
                    display[0] = new SpectrogramDisplay(a, plot, preview, () -> {});
                    display[0].sync(page);
                });
                try {
                    assertTrue(file.renameTo(held));
                    screen.onActivity(a -> display[0].describeBand(87, 89));
                    preview.worker.submit(() -> {}).get(5, java.util.concurrent.TimeUnit.SECONDS);
                    assertLoggedReadFailure("Band comparison failed", file);
                    screen.onActivity(a -> display[0].gap(1, 2));
                    assertLoggedReadFailure("Gap read failed", file);
                    assertTrue(held.renameTo(file));

                    screen.onActivity(a -> display[0].describeBand(87, 89));
                    preview.worker.submit(() -> {
                        SpectrogramArchive.Range signal = archive.range(0, 3);
                        SpectrogramArchive.Range reference = archive.range(8, 11);
                        assertEquals(0, preview.sums.prepare(archive, signal, reference));
                        for (boolean background : new boolean[]{false, true}) {
                            SpectrogramRangeExporter.Sum sum = preview.sums.read(archive,
                                    background ? reference : signal, background,
                                    new CancellationToken(), () -> fail("unexpected cache miss"));
                            assertEquals(600, sum.counts[88]);
                            assertEquals(60000000L, sum.micros);
                        }
                        return null;
                    }).get(5, java.util.concurrent.TimeUnit.SECONDS);
                    screen.onActivity(a -> {
                        AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                        assertSame(archive, plot.getSnapshot().source);
                        assertTrue(state.fgSelected && state.bgSelected);
                        assertEquals(3, plot.getSnapshot().globalRow(state.fgRightBound));
                        assertEquals(8, plot.getSnapshot().globalRow(state.bgLeftBound));
                    });
                } finally {
                    screen.onActivity(a -> display[0].close());
                }
            }
        } finally {
            preview.close();
            state.clearSelection();
            state.backgroundVisible = visible;
            data.clear();
            if (held.exists()) assertTrue(held.delete());
            if (file.exists()) assertTrue(file.delete());
        }
    }

    private static void assertLoggedReadFailure(String operation, File file) {
        long deadline = SystemClock.uptimeMillis() + 5000;
        do {
            String log = AtomSpectraLog.getText();
            int start = log.lastIndexOf(operation);
            if (start >= 0 && log.substring(start).contains(file.getName())) return;
            SystemClock.sleep(20);
        } while (SystemClock.uptimeMillis() < deadline);
        fail("No read failure for " + operation + " and " + file.getName());
    }

    private static void writeComparisonArchive(File file) throws Exception {
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 1024)) {
            for (int i = 0; i < 32; i++) {
                long[] counts = new long[1024];
                counts[88] = 150;
                java.util.Map<Integer, byte[]> fields = new java.util.LinkedHashMap<>();
                writer.write(aswf8.Spectrum.of((1700000000000L + 15000L * (i + 1)) * 10000L,
                        15000000, 1, i, 255, counts,
                        new double[]{0, i < 16 ? 1.76 : 1.50}, fields));
            }
            writer.complete();
        }
    }

    @Test public void liveLostSelectionKeepsValidBackgroundAndRejectsEmptyComparisonPreview() throws Exception {
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        SpectrogramComparison.Mode savedComparison = state.comparison;
        SpectrogramBand savedBand = state.band;
        String savedRecording = state.recordingId;
        int savedSbin = state.sbin;
        boolean savedPreview = prefs.getBoolean(Constants.CONFIG.CONF_SPG_PREVIEW_VISIBLE, false);
        boolean savedBackground = prefs.getBoolean(Constants.CONFIG.CONF_SPG_BACKGROUND_VISIBLE, true);
        ActivityScenario<AtomSpectraSpectrogram> screen = null;
        try {
            data.clear();
            data.addWindowSegment(android.net.Uri.EMPTY, 8, 0);
            data.setLimit(4);
            for (int i = 0; i < 4; i++)
                data.addDelta(new long[]{1, 2, 3}, 1, 1000 + i * 1000L, new double[]{0, 1}, RowTelemetry.EMPTY);
            state.setPreviewVisible(true, prefs);
            state.setBackgroundVisible(true, prefs);
            screen = ActivityScenario.launch(AtomSpectraSpectrogram.class);
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            screen.onActivity(a -> {
                AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                AtomSpectraSpectrogramData.Snapshot page = plot.getSnapshot();
                assertEquals(data.getRecordingId(), state.recordingId);
                assertEquals(0, page.firstRow());
                assertEquals(4, page.rowCount());
                // First live rows replace missing bounds without claiming a selection.
                assertFalse(state.fgSelected || state.bgSelected);
                assertNotNull(state.fgLeftBound);
                assertNotNull(state.fgRightBound);
                assertNotNull(state.bgLeftBound);
                assertNotNull(state.bgRightBound);
                assertEquals(0, state.fgLeftBound.rowIndex);
                assertEquals(0, state.bgRightBound.rowIndex);
                // An incomplete selection cannot be applied to the first live rows.
                // Keep all non-missing handles away from zero so that a partial reset is visible.
                for (int missing = 0; missing < 4; missing++) {
                    state.setSelection(missing == 0 ? null : page.atRow(1), missing == 1 ? null : page.atRow(2),
                            missing == 2 ? null : page.atRow(1), missing == 3 ? null : page.atRow(3));
                    a.publishPage(-1, 0);
                    assertEquals(0, state.bgLeftBound.rowIndex);
                    assertEquals(0, state.bgRightBound.rowIndex);
                    assertEquals(0, state.fgLeftBound.rowIndex);
                    assertEquals(0, state.fgRightBound.rowIndex);
                    assertFalse(state.bgSelected || state.fgSelected);
                    assertEquals(4, plot.getSnapshot().rowCount());
                }
                state.selectRegion(false);
                state.fgLeftBound = page.atRow(0);
                state.fgRightBound = page.atRow(1);
                state.selectRegion(true);
                state.bgLeftBound = page.atRow(2);
                state.bgRightBound = page.atRow(3);
                a.publishPage(-1, 0);
                assertTrue(state.fgSelected && state.bgSelected && !state.fgLost && !state.bgLost);
                assertEquals(0, plot.regionEdge(false, true));
                assertEquals(1, plot.regionEdge(false, false));
                assertEquals(2, plot.regionEdge(true, true));
                assertEquals(3, plot.regionEdge(true, false));
                assertEquals(View.VISIBLE, a.findViewById(R.id.spgComparison).getVisibility());
                assertEquals(View.VISIBLE, a.findViewById(R.id.spgPreviewActions).getVisibility());
                assertEquals(View.GONE, a.findViewById(R.id.spgPreviewName).getVisibility());
            });
            screen.onActivity(a -> {
                data.setLimit(4);
                for (int i = 4; i < 6; i++)
                    data.addDelta(new long[]{1, 2, 3}, 1, 1000 + i * 1000L, new double[]{0, 1}, RowTelemetry.EMPTY);
                a.publishPage(-1, 0);
                AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                AtomSpectraSpectrogramData.Snapshot page = plot.getSnapshot();
                assertEquals(2, page.firstRow());
                assertEquals(4, page.rowCount());
                // Removed foreground bounds are lost; the surviving background is shifted and kept.
                assertFalse(state.fgSelected);
                assertTrue(state.fgLost);
                assertTrue(state.bgSelected);
                assertFalse(state.bgLost);
                assertEquals(0, state.bgLeftBound.rowIndex);
                assertEquals(1, state.bgRightBound.rowIndex);
                assertEquals(2, plot.regionEdge(true, true));
                assertEquals(3, plot.regionEdge(true, false));
                assertEquals(-1, plot.regionEdge(false, true));
                assertEquals(View.GONE, a.findViewById(R.id.spgComparison).getVisibility());
                assertEquals(View.VISIBLE, a.findViewById(R.id.spgPreviewActions).getVisibility());
                android.widget.TextView name = a.findViewById(R.id.spgPreviewName);
                assertEquals(View.VISIBLE, name.getVisibility());
                assertEquals(a.getString(R.string.event_bg), name.getText().toString());
                View expand = a.findViewById(R.id.spvExpand);
                assertTrue(expand.isShown());
                assertTrue(expand.performClick());
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            screen.onActivity(a -> {
                assertNull("lost foreground must not open comparison preview", findComparisonWindow(a));
                assertFalse(state.fgSelected);
                assertTrue(state.fgLost);
                assertTrue(state.bgSelected);
                assertFalse(state.bgLost);
                assertEquals(View.GONE, a.findViewById(R.id.spgComparison).getVisibility());
            });
            screen.onActivity(a -> {
                data.setLimit(4);
                for (int i = 6; i < 8; i++)
                    data.addDelta(new long[]{1, 2, 3}, 1, 1000 + i * 1000L, new double[]{0, 1}, RowTelemetry.EMPTY);
                a.publishPage(-1, 0);
                AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                AtomSpectraSpectrogramData.Snapshot page = plot.getSnapshot();
                assertEquals(4, page.firstRow());
                assertEquals(4, page.rowCount());
                // The second removal leaves no selection and no preview controls.
                assertFalse(state.fgSelected);
                assertTrue(state.fgLost);
                assertFalse(state.bgSelected);
                assertTrue(state.bgLost);
                assertEquals(-1, plot.regionEdge(false, true));
                assertEquals(-1, plot.regionEdge(true, true));
                assertEquals(View.GONE, a.findViewById(R.id.spgComparison).getVisibility());
                assertEquals(View.GONE, a.findViewById(R.id.spgPreviewActions).getVisibility());
                assertNull(findComparisonWindow(a));
            });
            screen.onActivity(a -> {
                AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                AtomSpectraSpectrogramData.Snapshot page = plot.getSnapshot();
                state.selectRegion(false);
                state.fgLeftBound = page.atRow(4);
                state.fgRightBound = page.atRow(5);
                state.selectRegion(true);
                state.bgLeftBound = page.atRow(6);
                state.bgRightBound = page.atRow(7);
                a.publishPage(-1, 0);
                assertTrue(state.fgSelected && !state.fgLost);
                assertTrue(state.bgSelected && !state.bgLost);
                assertEquals(4, plot.regionEdge(false, true));
                assertEquals(5, plot.regionEdge(false, false));
                assertEquals(6, plot.regionEdge(true, true));
                assertEquals(7, plot.regionEdge(true, false));
                assertEquals(View.VISIBLE, a.findViewById(R.id.spgComparison).getVisibility());
                assertEquals(View.VISIBLE, a.findViewById(R.id.spgPreviewActions).getVisibility());
                assertEquals(View.GONE, a.findViewById(R.id.spgPreviewName).getVisibility());
                assertEquals(SpectrogramComparison.Mode.OVERLAY, state.comparison);
                assertNull(findComparisonWindow(a));
            });
        } finally {
            if (screen != null) screen.close();
            AtomSpectraSpectrogramData.instance.clear();
            data.setLimit(AtomSpectraSpectrogramData.MAX_ROWS);
            state.clearSelection();
            state.band = savedBand;
            state.recordingId = savedRecording;
            state.sbin = savedSbin;
            state.comparison = savedComparison;
            state.setPreviewVisible(savedPreview, prefs);
            state.setBackgroundVisible(savedBackground, prefs);
        }
    }

    @Test public void staleComparisonExportRangeReportsOutsideAndAllowsFreshExport() throws Exception {
        File file = new File(app.getCacheDir(), "compare-stale-" + System.nanoTime() + ".aswf");
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        SpectrogramComparison.Mode savedComparison = state.comparison;
        SpectrogramBand savedBand = state.band;
        String savedRecording = state.recordingId;
        int savedSbin = state.sbin;
        boolean savedPreview = prefs.getBoolean(Constants.CONFIG.CONF_SPG_PREVIEW_VISIBLE, false);
        boolean savedBackground = prefs.getBoolean(Constants.CONFIG.CONF_SPG_BACKGROUND_VISIBLE, true);
        ActivityScenario<AtomSpectraSpectrogram> screen = null;
        try {
            writeComparisonArchive(file);
            screen = launchBandScreen(file);
            screen.onActivity(a -> {
                SpectrogramArchive archive = AtomSpectraSpectrogramData.instance.archive();
                AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                assertSame(archive, plot.getSnapshot().source);
                state.clearSelection();
                state.selectRegion(false);
                state.fgLeftBound = new AtomSpectraSpectrogramView.SelectionBound(0, 0,
                        "lost-" + archive.id, null, -1, -1);
                state.fgRightBound = new AtomSpectraSpectrogramView.SelectionBound(0, 1,
                        "lost-" + archive.id, null, -1, -1);
                assertTrue(a.findViewById(R.id.buttonExportSpectrum).performClick());
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            screen.onActivity(a -> {
                // The stale selection is still marked valid, so only empty frozen ranges reject export.
                assertTrue(state.fgSelected);
                assertFalse(state.fgLost);
                assertFalse(state.bgSelected);
                assertFalse("stale interval must not open the export name dialog", hasShownEditText());
            });
            screen.onActivity(a -> {
                a.display.select(0, 3);
                assertTrue(state.fgSelected);
                assertFalse(state.fgLost);
                AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                assertEquals(0, plot.regionEdge(false, true));
                assertEquals(3, plot.regionEdge(false, false));
                assertTrue(a.findViewById(R.id.buttonExportSpectrum).performClick());
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            screen.onActivity(a -> {
                assertTrue("fresh selection must open the export name dialog", hasShownEditText());
                find(a.getString(android.R.string.cancel)).performClick();
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            screen.onActivity(a -> assertFalse(hasShownEditText()));
        } finally {
            if (screen != null) screen.close();
            AtomSpectraSpectrogramData.instance.clear();
            file.delete();
            state.clearSelection();
            state.band = savedBand;
            state.recordingId = savedRecording;
            state.sbin = savedSbin;
            state.comparison = savedComparison;
            state.setPreviewVisible(savedPreview, prefs);
            state.setBackgroundVisible(savedBackground, prefs);
        }
    }

    private static boolean hasShownEditText() {
        for (View root : WindowInspector.getGlobalWindowViews()) {
            ArrayList<View> fields = new ArrayList<>();
            collectShown(root, EditText.class, fields);
            if (!fields.isEmpty()) return true;
        }
        return false;
    }

    @Test public void replacementWithSameSeriesIdRecomputesDifferenceFromNewBackground() throws Exception {
        File first = new File(app.getCacheDir(), "projection-a-" + System.nanoTime() + ".aswf");
        File second = new File(app.getCacheDir(), "projection-b-" + System.nanoTime() + ".aswf");
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean previous = state.backgroundVisible;
        try {
            writeBandArchive(first, 32, 32);
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(second.getPath(), 1024)) {
                for (int i = 0; i < 32; i++) {
                    long[] counts = new long[1024];
                    counts[11] = 100;
                    writer.write(aswf8.Spectrum.of((1700000000000L + 15000L * (i + 1)) * 10000L,
                            15000000, 1, i, 255, counts, new double[]{0, 1.76}, null));
                }
                writer.complete();
            }
            SpectrogramArchive replacement = new SpectrogramArchive();
            replacement.append(new SpectrogramArchive.Part(second, 8, new CancellationToken()));
            try (ActivityScenario<AtomSpectraSpectrogram> screen = launchBandScreen(first)) {
                replacement.id = data.archive().id;
                AtomSpectraSpectrogramData page = replacement.window(0, 32, new CancellationToken(), n -> {});
                screen.onActivity(a -> {
                    state.backgroundVisible = true;
                    selectRegion(a, true, 0, 3);
                    state.wantDifference = true;
                    a.publishPage(-1, 0);
                });
                SpectrogramProjection original = awaitDifference();
                assertEquals(1, original.reference.counts[11]);
                screen.onActivity(a -> {
                    assertEquals(state.recordingId, replacement.id);
                    assertTrue(state.bgSelected);
                    data.replace(page, replacement, 0);
                    a.publishPage(-1, 0);
                    assertEquals(replacement.id, state.recordingId);
                    selectRegion(a, true, 0, 3);
                    state.wantDifference = true;
                    a.publishPage(-1, 0);
                    assertTrue(state.bgSelected);
                    assertNotSame("Old reference must not be shown for a new file", original, state.projection);
                });
                SpectrogramProjection updated = awaitDifference();
                assertEquals(400, updated.reference.counts[11]);
                assertEquals(60000000L, updated.reference.micros);
                screen.recreate();
                assertEquals(400, awaitDifference().reference.counts[11]);
                screen.onActivity(a -> {
                    assertTrue(state.bgSelected);
                    selectRegion(a, true, 0, 7);
                    assertSame(SpectrogramProjection.ORIGINAL, state.projection);
                });
                SpectrogramProjection expanded = awaitDifference();
                assertEquals(0, expanded.first);
                assertEquals(7, expanded.last);
                assertEquals(800, expanded.reference.counts[11]);
                assertEquals(120000000L, expanded.reference.micros);
                assertSame(replacement.lifetime, expanded.lifetime);
                screen.onActivity(a -> {
                    assertSame(expanded, state.projection);
                    state.backgroundVisible = false;
                    a.publishPage(-1, 0);
                    assertFalse(state.wantDifference);
                    assertSame(SpectrogramProjection.ORIGINAL, state.projection);
                    assertTrue(state.bgSelected);
                    state.backgroundVisible = true;
                    state.wantDifference = true;
                    a.publishPage(-1, 0);
                    assertSame(expanded, state.projection);
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertRegion(plot, true, 0, 7);
                });
            }
        } finally {
            data.clear();
            state.onNewRecording("");
            state.backgroundVisible = previous;
            first.delete();
            second.delete();
        }
    }

    private static SpectrogramProjection awaitDifference() {
        long until = SystemClock.uptimeMillis() + 5000;
        do {
            SpectrogramProjection result = SpectrogramUIViewState.instance.projection;
            if (result.difference()) return result;
            SystemClock.sleep(10);
        } while (SystemClock.uptimeMillis() < until);
        throw new AssertionError("Background was not applied");
    }

    @Test public void staleIntervalActionsLeaveReplacementSelectionIntact() throws Exception {
        for (int action : new int[]{R.string.spg_slice_clear, R.string.water_draw, R.string.water_show,
                R.string.water_apply, R.string.water_all}) staleArchiveAction(action);
    }

    private void staleArchiveAction(int action) throws Exception {
        File first = new File(app.getCacheDir(), "first-" + System.nanoTime() + ".aswf");
        File second = new File(app.getCacheDir(), "next-" + System.nanoTime() + ".aswf");
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        try {
            writeBandArchive(first, true);
            writeBandArchive(second, 32, 32);
            SpectrogramArchive replacement = new SpectrogramArchive();
            replacement.append(new SpectrogramArchive.Part(second, 8, new CancellationToken()));
            AtomSpectraSpectrogramData page = replacement.window(0, 32, new CancellationToken(), n -> {});
            try (ActivityScenario<AtomSpectraSpectrogram> screen = launchBandScreen(first)) {
                screen.onActivity(a -> {
                    selectRegion(a, false, 1, 4);
                    a.intervals.show(action == R.string.water_all, false);
                });
                AtomicReference<View> option = new AtomicReference<>();
                long until = SystemClock.uptimeMillis() + 5000;
                do {
                    InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                    screen.onActivity(a -> {
                        for (View root : WindowInspector.getGlobalWindowViews()) {
                            View found = shownTextInRoot(root, a.getString(action));
                            if (found != null) option.set(found);
                        }
                    });
                } while (option.get() == null && SystemClock.uptimeMillis() < until);
                assertNotNull("Stale action must be visible", option.get());
                screen.onActivity(a -> {
                    data.replace(page, replacement, 0);
                    a.publishPage(-1, 0);
                    selectRegion(a, false, 8, 13);
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    SpectrogramUIViewState state = SpectrogramUIViewState.instance;
                    state.fitTime = state.autoScroll = false;
                    state.intervalBin = state.sbin;
                    state.intervalLines = 7;
                    plot.centerOn(plot.getSnapshot().atRow(21));
                    long top = plot.getSnapshot().globalRow(plot.getVisibleStartRow());
                    long bottom = plot.getSnapshot().globalRow(plot.getVisibleEndRow());
                    assertTrue("Previous selection must be outside the viewport", top > 4);
                    assertTrue("Viewport must not include the entire file", bottom < 31);
                    assertRegion(plot, false, 8, 13);
                    assertTrue(option.get().performClick());
                    assertFalse(state.fitTime);
                    assertEquals(7, state.intervalLines);
                    assertEquals(top, plot.getSnapshot().globalRow(plot.getVisibleStartRow()));
                    assertEquals(bottom, plot.getSnapshot().globalRow(plot.getVisibleEndRow()));
                    assertFalse(plot.sliceArmed());
                    assertFalse("Replacement must remain visible", a.isFinishing());
                    assertSame(replacement, data.archive());
                    assertRegion(plot, false, 8, 13);
                });
            }
        } finally {
            data.clear();
            SpectrogramUIViewState.instance.onNewRecording("");
            first.delete();
            second.delete();
        }
    }

    @Test public void regionOptionsIgnoreChangedSourceOrSelectionAndAllowRetry() throws Exception {
        File file = new File(app.getCacheDir(), "region-options-" + System.nanoTime() + ".aswf");
        File other = new File(app.getCacheDir(), "region-other-" + System.nanoTime() + ".aswf");
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        SpectrogramBand savedBand = state.band;
        boolean savedFit = state.fitTime, savedBackground = state.backgroundVisible, savedPreview = state.previewVisible;
        String savedRecording = state.recordingId;
        int savedSbin = state.sbin, savedPrefSbin = prefs.getInt(Constants.CONFIG.CONF_SPG_SBIN, 1);
        ActivityScenario<AtomSpectraSpectrogram> screen = null;
        try {
            writeBandArchive(file, true);
            writeBandArchive(other, 32, 32);
            SpectrogramArchive replacement = new SpectrogramArchive();
            replacement.append(new SpectrogramArchive.Part(other, 8, new CancellationToken()));
            AtomSpectraSpectrogramData page = replacement.window(0, 32, new CancellationToken(), n -> {});
            screen = launchBandScreen(file);
            screen.onActivity(a -> {
                state.backgroundVisible = true; state.previewVisible = false;
                selectRegion(a, false, 4, 12);
                selectRegion(a, true, 20, 28);
                assertTrue(a.findViewById(R.id.spgBackground).performLongClick());
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            screen.onActivity(a -> {
                model.replace(page, replacement, 0);
                a.publishPage(-1, 0);
                AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                assertSame(replacement, plot.getSnapshot().source);
                state.clearSelection();
                selectRegion(a, false, 2, 4);
                selectRegion(a, true, 10, 20);
            });
            // The open dialog belongs to the old archive: clearing must not touch the new selection.
            assertTrue(chooseShownListItem(screen, app.getString(R.string.spg_clear_bg)));
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            screen.onActivity(a -> {
                AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                assertSame(model.archive(), plot.getSnapshot().source);
                assertTrue(state.fgSelected && state.bgSelected);
                assertRegion(plot, false, 2, 4);
                assertRegion(plot, true, 10, 20);
                assertTrue(a.findViewById(R.id.spgBackground).performLongClick());
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            assertTrue(chooseShownListItem(screen, app.getString(R.string.spg_clear_bg)));
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            screen.onActivity(a -> {
                AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                assertTrue(state.fgSelected); assertFalse(state.bgSelected);
                assertEquals(-1, plot.regionEdge(true, true));
                assertRegion(plot, false, 2, 4);
                selectRegion(a, true, 20, 28);
                assertTrue(a.findViewById(R.id.spgBackground).performLongClick());
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            screen.onActivity(a -> {
                a.clearRegion(false);
                AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                assertFalse(state.fgSelected); assertTrue(state.bgSelected);
                assertRegion(plot, true, 20, 28);
            });
            // The foreground vanished after opening: "use as background" must keep the background.
            assertTrue(chooseShownListItem(screen, app.getString(R.string.event_bg_use)));
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            screen.onActivity(a -> {
                AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                assertFalse(state.fgSelected); assertTrue(state.bgSelected);
                assertRegion(plot, true, 20, 28);
                selectRegion(a, false, 6, 10);
                assertTrue(a.findViewById(R.id.spgBackground).performLongClick());
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            assertTrue(chooseShownListItem(screen, app.getString(R.string.event_bg_use)));
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            screen.onActivity(a -> {
                AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                assertTrue(state.fgSelected && state.bgSelected);
                assertRegion(plot, false, 6, 10);
                assertRegion(plot, true, 6, 10);
                assertTrue(a.findViewById(R.id.spgSelect).performLongClick());
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            assertTrue(chooseShownListItem(screen, app.getString(R.string.spg_slice_clear)));
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            screen.onActivity(a -> {
                AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                assertFalse(state.fgSelected);
                assertEquals(-1, plot.regionEdge(false, true));
                assertTrue(state.bgSelected);
                assertRegion(plot, true, 6, 10);
            });
        } finally {
            if (screen != null) screen.close();
            model.clear();
            file.delete(); other.delete();
            state.clearSelection();
            state.band = savedBand; state.fitTime = savedFit; state.recordingId = savedRecording;
            state.sbin = savedSbin; state.backgroundVisible = savedBackground; state.previewVisible = savedPreview;
            prefs.edit().putInt(Constants.CONFIG.CONF_SPG_SBIN, savedPrefSbin).apply();
        }
    }

    private static void selectRegion(AtomSpectraSpectrogram a, boolean bg, int first, int last) {
        AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
        AtomSpectraSpectrogramData.Snapshot page = plot.getSnapshot();
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        state.selectRegion(bg);
        if (bg) { state.bgLeftBound = page.project(first); state.bgRightBound = page.project(last); }
        else { state.fgLeftBound = page.project(first); state.fgRightBound = page.project(last); }
        a.publishPage(-1, 0);
    }

    private static void assertRegion(AtomSpectraSpectrogramView plot, boolean bg, int first, int last) {
        assertEquals(first, plot.regionEdge(bg, true));
        assertEquals(last, plot.regionEdge(bg, false));
    }

    @Test public void previewToggleAndClearingLastVisibleSelectionControlPanelAndPrefs() throws Exception {
        File file = new File(app.getCacheDir(), "preview-visibility-" + System.nanoTime() + ".aswf");
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app); SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean previewPresent = prefs.contains(Constants.CONFIG.CONF_SPG_PREVIEW_VISIBLE), preview = prefs.getBoolean(Constants.CONFIG.CONF_SPG_PREVIEW_VISIBLE, false);
        boolean bgPresent = prefs.contains(Constants.CONFIG.CONF_SPG_BACKGROUND_VISIBLE), bg = prefs.getBoolean(Constants.CONFIG.CONF_SPG_BACKGROUND_VISIBLE, true);
        SpectrogramBand savedBand = state.band; String savedRecording = state.recordingId; int savedSbin = state.sbin;
        ActivityScenario<AtomSpectraSpectrogram> screen = null;
        try {
            writeBandArchive(file, true);
            state.setPreviewVisible(false, prefs); state.setBackgroundVisible(false, prefs);
            screen = launchBandScreen(file);
            screen.onActivity(a -> {
                View panel = a.findViewById(R.id.spgPreviewPanel);
                assertEquals(View.GONE, panel.getVisibility());
                assertTrue(a.findViewById(R.id.buttonPreviewToggle).performClick());
                assertFalse(state.previewVisible);
                assertFalse(prefs.getBoolean(Constants.CONFIG.CONF_SPG_PREVIEW_VISIBLE, true));
                assertFalse(state.fgSelected || state.bgSelected);
            });
            // The interval dialog reads the archive on a worker before posting the form.
            boolean[] shown = {false};
            long deadline = android.os.SystemClock.elapsedRealtime() + 5000;
            do {
                idle();
                screen.onActivity(a -> shown[0] = hasShownEditText());
            } while (!shown[0] && android.os.SystemClock.elapsedRealtime() < deadline);
            assertTrue("Interval form did not open", shown[0]);
            screen.onActivity(a -> {
                assertTrue(find(a.getString(android.R.string.cancel)).performClick());
            });
            idle();
            screen.onActivity(a -> {
                assertFalse(hasShownEditText()); View panel = a.findViewById(R.id.spgPreviewPanel);
                a.applyRegion(false, 4, 12);
                assertTrue(state.previewVisible && state.fgSelected); assertEquals(View.VISIBLE, panel.getVisibility());
                assertTrue(prefs.getBoolean(Constants.CONFIG.CONF_SPG_PREVIEW_VISIBLE, false));
                assertEquals(a.getString(R.string.water_preview_hide), a.findViewById(R.id.buttonPreviewToggle).getContentDescription());
                a.applyRegion(true, 20, 24);
                assertTrue(state.backgroundVisible && state.bgSelected);
                assertTrue(prefs.getBoolean(Constants.CONFIG.CONF_SPG_BACKGROUND_VISIBLE, false));
                state.setBackgroundVisible(false, prefs); a.publishPage(-1, 0); a.clearRegion(false);
                assertTrue(state.bgSelected); assertFalse(state.fgSelected || state.previewVisible || state.backgroundVisible);
                assertEquals(View.GONE, panel.getVisibility());
                assertFalse(prefs.getBoolean(Constants.CONFIG.CONF_SPG_PREVIEW_VISIBLE, true));
                a.clearRegion(true); assertFalse(state.bgSelected);
            });
        } finally {
            if (screen != null) screen.close();
            AtomSpectraSpectrogramData.instance.clear(); file.delete(); state.clearSelection();
            state.band = savedBand; state.recordingId = savedRecording; state.sbin = savedSbin;
            state.previewVisible = preview; state.backgroundVisible = bg;
            restoreBoolean(prefs, Constants.CONFIG.CONF_SPG_PREVIEW_VISIBLE, previewPresent, preview);
            restoreBoolean(prefs, Constants.CONFIG.CONF_SPG_BACKGROUND_VISIBLE, bgPresent, bg);
        }
    }

    @Test public void previewModeStagesTemporaryBackgroundAndRestoresOriginalSettings() throws Exception {
        File file = new File(app.getCacheDir(), "preview-modes-" + System.nanoTime() + ".aswf"); SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean previewPresent = prefs.contains(Constants.CONFIG.CONF_SPG_PREVIEW_VISIBLE), preview = prefs.getBoolean(Constants.CONFIG.CONF_SPG_PREVIEW_VISIBLE, false);
        boolean bgPresent = prefs.contains(Constants.CONFIG.CONF_SPG_BACKGROUND_VISIBLE), bg = prefs.getBoolean(Constants.CONFIG.CONF_SPG_BACKGROUND_VISIBLE, true);
        SpectrogramBand savedBand = state.band; SpectrogramEventFrame.RateAxis savedMean = state.meanAxis, savedPeak = state.peakAxis;
        SpectrogramComparison.Mode savedComparison = state.comparison; String savedRecording = state.recordingId; int savedSbin = state.sbin;
        boolean savedFit = state.fitTime, savedFitChannels = state.fitChannels; ActivityScenario<AtomSpectraSpectrogram> screen = null;
        try {
            writeBandArchive(file, true); state.setPreviewVisible(false, prefs); state.setBackgroundVisible(false, prefs);
            screen = launchBandScreen(file);
            final SpectrogramUIViewState.ColorSettings[] original = new SpectrogramUIViewState.ColorSettings[1];
            screen.onActivity(a -> {
                AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram); selectRegion(a, true, 20, 24);
                assertTrue(state.bgSelected && !state.backgroundVisible && !state.previewVisible); original[0] = state.new ColorSettings();
                a.display.previewMode(2, original[0]); assertSame(SpectrogramProjection.PEAKS, state.projection); assertFalse(state.wantDifference);
                assertEquals(a.getString(R.string.event_maxima), a.getString(a.display.modeLabel())); assertTrue(state.bgSelected && !state.backgroundVisible);
                a.display.previewMode(1, original[0]); assertTrue(state.backgroundVisible && state.wantDifference);
                assertEquals(20, plot.getSnapshot().globalRow(state.bgLeftBound)); assertEquals(24, plot.getSnapshot().globalRow(state.bgRightBound));
                assertFalse(prefs.getBoolean(Constants.CONFIG.CONF_SPG_BACKGROUND_VISIBLE, true));
            });
            SpectrogramProjection staged = awaitDifference();
            screen.onActivity(a -> {
                AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram); assertSame(staged, state.projection);
                assertEquals(a.getString(R.string.display_diff), a.getString(a.display.modeLabel()));
                a.display.restoreColors(original[0]); assertSame(SpectrogramProjection.ORIGINAL, state.projection);
                assertTrue(state.bgSelected && !state.backgroundVisible && !state.wantDifference); assertEquals(20, plot.getSnapshot().globalRow(state.bgLeftBound));
                assertEquals(24, plot.getSnapshot().globalRow(state.bgRightBound)); assertFalse(prefs.getBoolean(Constants.CONFIG.CONF_SPG_BACKGROUND_VISIBLE, true));
                a.clearRegion(true); original[0] = state.new ColorSettings(); a.display.previewMode(1, original[0]);
                assertTrue(state.backgroundVisible && state.bgSelected && state.wantDifference); assertEquals(0, plot.getSnapshot().globalRow(state.bgLeftBound));
                assertEquals(2, plot.getSnapshot().globalRow(state.bgRightBound)); assertFalse(prefs.getBoolean(Constants.CONFIG.CONF_SPG_BACKGROUND_VISIBLE, true));
            });
            SpectrogramProjection defaulted = awaitDifference();
            screen.onActivity(a -> {
                AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram); assertSame(defaulted, state.projection);
                assertEquals(0, plot.getSnapshot().globalRow(state.bgLeftBound)); assertEquals(2, plot.getSnapshot().globalRow(state.bgRightBound));
                a.display.restoreColors(original[0]); assertFalse(state.fgSelected || state.bgSelected || state.backgroundVisible || state.wantDifference);
                assertSame(SpectrogramProjection.ORIGINAL, state.projection); assertFalse(prefs.getBoolean(Constants.CONFIG.CONF_SPG_BACKGROUND_VISIBLE, true));
            });
        } finally {
            if (screen != null) screen.close(); AtomSpectraSpectrogramData.instance.clear(); file.delete(); state.onNewRecording(savedRecording);
            state.band = savedBand; state.meanAxis = savedMean; state.peakAxis = savedPeak; state.comparison = savedComparison;
            state.fitTime = savedFit; state.fitChannels = savedFitChannels; state.sbin = savedSbin; state.previewVisible = preview; state.backgroundVisible = bg;
            restoreBoolean(prefs, Constants.CONFIG.CONF_SPG_PREVIEW_VISIBLE, previewPresent, preview); restoreBoolean(prefs, Constants.CONFIG.CONF_SPG_BACKGROUND_VISIBLE, bgPresent, bg);
        }
    }

    @Test public void recreateRestoresPlainViewportAndPersistedPreviewSelection() throws Exception {
        File file = new File(app.getCacheDir(), "recreate-preview-" + System.nanoTime() + ".aswf"); SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean previewPresent = prefs.contains(Constants.CONFIG.CONF_SPG_PREVIEW_VISIBLE), preview = prefs.getBoolean(Constants.CONFIG.CONF_SPG_PREVIEW_VISIBLE, false);
        boolean bgPresent = prefs.contains(Constants.CONFIG.CONF_SPG_BACKGROUND_VISIBLE), bg = prefs.getBoolean(Constants.CONFIG.CONF_SPG_BACKGROUND_VISIBLE, true);
        SpectrogramBand savedBand = state.band; String savedRecording = state.recordingId; int savedSbin = state.sbin, savedVertical = state.verticalOffsetPx;
        boolean savedFit = state.fitTime, savedFitChannels = state.fitChannels, savedAuto = state.autoScroll; ActivityScenario<AtomSpectraSpectrogram> screen = null;
        final long[] viewport = new long[3];
        try {
            writeBandArchive(file, true); state.setPreviewVisible(false, prefs); state.setBackgroundVisible(false, prefs);
            screen = launchBandScreen(file);
            screen.onActivity(a -> {
                AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram); AtomSpectraSpectrogramData.Snapshot page = plot.getSnapshot();
                state.previewVisible = false; state.clearSelection(); state.fitTime = false; state.autoScroll = false; state.intervalBin = state.sbin; state.intervalLines = 6;
                plot.centerOn(page.atRow(20)); viewport[0] = page.globalRow(plot.getVisibleStartRow()); viewport[1] = page.globalRow(plot.getVisibleEndRow());
                viewport[2] = page.globalRow(plot.captureViewportCenterAnchor()); assertTrue(viewport[0] > 0 && viewport[1] < 31);
            });
            screen.recreate(); idle();
            screen.onActivity(a -> {
                AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram); AtomSpectraSpectrogramData.Snapshot page = plot.getSnapshot();
                assertEquals(viewport[0], page.globalRow(plot.getVisibleStartRow())); assertEquals(viewport[1], page.globalRow(plot.getVisibleEndRow()));
                assertEquals(viewport[2], page.globalRow(plot.captureViewportCenterAnchor()));
                assertFalse(state.fgSelected || state.bgSelected || state.previewVisible); assertEquals(View.GONE, a.findViewById(R.id.spgPreviewPanel).getVisibility());
                a.applyRegion(true, viewport[0], viewport[1]); assertTrue(state.previewVisible && state.backgroundVisible && state.bgSelected);
                assertEquals(View.VISIBLE, a.findViewById(R.id.spgPreviewPanel).getVisibility()); assertEquals(viewport[0], plot.regionEdge(true, true));
                assertEquals(viewport[1], plot.regionEdge(true, false)); assertTrue(prefs.getBoolean(Constants.CONFIG.CONF_SPG_PREVIEW_VISIBLE, false));
                assertTrue(prefs.getBoolean(Constants.CONFIG.CONF_SPG_BACKGROUND_VISIBLE, false));
            });
            screen.recreate(); idle();
            screen.onActivity(a -> {
                AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                assertTrue(state.previewVisible && state.backgroundVisible && state.bgSelected); assertTrue(a.findViewById(R.id.spgPreviewPanel).isShown());
                assertEquals(viewport[0], plot.regionEdge(true, true)); assertEquals(viewport[1], plot.regionEdge(true, false));
            });
        } finally {
            if (screen != null) screen.close(); AtomSpectraSpectrogramData.instance.clear(); file.delete(); state.clearSelection(); state.clearIntervalZoom();
            state.band = savedBand; state.recordingId = savedRecording; state.sbin = savedSbin; state.fitTime = savedFit; state.fitChannels = savedFitChannels;
            state.autoScroll = savedAuto; state.verticalOffsetPx = savedVertical; state.previewVisible = preview; state.backgroundVisible = bg;
            restoreBoolean(prefs, Constants.CONFIG.CONF_SPG_PREVIEW_VISIBLE, previewPresent, preview); restoreBoolean(prefs, Constants.CONFIG.CONF_SPG_BACKGROUND_VISIBLE, bgPresent, bg);
        }
    }
    @Test public void latePreparedPageCannotReplaceArchiveOrItsVisiblePage() throws Exception {
        File first = new File(app.getCacheDir(), "late-page-old-" + System.nanoTime() + ".aswf");
        File second = new File(app.getCacheDir(), "late-page-new-" + System.nanoTime() + ".aswf");
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean fit = state.fitTime, auto = state.autoScroll;
        try {
            writeBandArchive(first, 96, 96);
            writeBandArchive(second, 48, 48);
            SpectrogramArchive replacement = new SpectrogramArchive();
            replacement.append(new SpectrogramArchive.Part(second, 8, new CancellationToken()));
            AtomSpectraSpectrogramData page = replacement.window(0, 48, new CancellationToken(), n -> {});
            try (ActivityScenario<AtomSpectraSpectrogram> screen = launchBandScreen(first)) {
                screen.onActivity(a -> {
                    state.fitTime = state.autoScroll = false;
                    prepareDeferredPage(a, 80);
                    data.replace(page, replacement, 0);
                    state.onNewRecording(replacement.id);
                    state.fitTime = state.autoScroll = false;
                    state.selectRegion(false);
                    state.fgLeftBound = data.takeSnapshot().project(5);
                    state.fgRightBound = data.takeSnapshot().project(11);
                });
                idle();
                screen.onActivity(a -> {
                    assertSame(replacement, data.archive());
                    assertEquals(48, data.takeSnapshot().rowCount());
                    assertTrue(state.fgSelected);
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertNotSame(replacement, plot.getSnapshot().source);
                    a.publishPage(-1, 0);
                    assertSame(replacement, plot.getSnapshot().source);
                    assertEquals(48, plot.getSnapshot().rowCount());
                    assertRegion(plot, false, 5, 11);
                });
            }
        } finally {
            data.clear();
            state.onNewRecording("");
            state.fitTime = fit;
            state.autoScroll = auto;
            assertTrue(first.delete() || !first.exists());
            assertTrue(second.delete() || !second.exists());
        }
    }
    @Test public void latePreparedPageCannotPublishAfterActivityFinishes() throws Exception {
        File file = new File(app.getCacheDir(), "late-page-finish-" + System.nanoTime() + ".aswf");
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean fit = state.fitTime, auto = state.autoScroll;
        try {
            writeBandArchive(file, 96, 96);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = launchBandScreen(file)) {
                SpectrogramArchive source = data.archive();
                AtomicReference<AtomSpectraSpectrogramData.Snapshot> before = new AtomicReference<>();
                screen.onActivity(a -> {
                    state.fitTime = state.autoScroll = false;
                    prepareDeferredPage(a, 80);
                    before.set(data.takeSnapshot());
                    a.finish();
                    assertTrue(a.isFinishing());
                    assertFalse(a.isDestroyed());
                });
                idle();
                AtomSpectraSpectrogramData.Snapshot after = data.takeSnapshot();
                assertSame(source, data.archive());
                assertEquals(before.get().firstRow(), after.firstRow());
                assertEquals(before.get().rowCount(), after.rowCount());
                assertEquals(before.get().stride(), after.stride());
            }
        } finally {
            data.clear();
            state.onNewRecording("");
            state.fitTime = fit;
            state.autoScroll = auto;
            assertTrue(file.delete() || !file.exists());
        }
    }
    private static void prepareDeferredPage(AtomSpectraSpectrogram activity, long focus) {
        try {
            java.lang.reflect.Field navigator = AtomSpectraSpectrogram.class.getDeclaredField("navigator"), worker = SpectrogramNavigator.class.getDeclaredField("worker");
            navigator.setAccessible(true);
            worker.setAccessible(true);
            SpectrogramNavigator nav = (SpectrogramNavigator) navigator.get(activity);
            assertTrue("Deferred page load did not start", nav.changeBin(2, focus, null));
            java.util.concurrent.CountDownLatch prepared = new java.util.concurrent.CountDownLatch(1);
            ((SpectrogramWindowLoader) worker.get(nav)).execute(prepared::countDown);
            assertTrue("Prepared page did not finish", prepared.await(3, java.util.concurrent.TimeUnit.SECONDS));
        } catch (Exception e) { throw new AssertionError(e); }
    }

    private static void idle() { InstrumentationRegistry.getInstrumentation().waitForIdleSync(); }
    private static void restoreBoolean(SharedPreferences prefs, String key, boolean present, boolean value) {
        SharedPreferences.Editor editor = prefs.edit(); if (present) editor.putBoolean(key, value); else editor.remove(key); editor.apply();
    }
    @Test @SuppressWarnings("deprecation")
    public void completedBandReadRequiresBothOriginalIntervalsAndVisibleBackground() throws Exception {
        File file = new File(app.getCacheDir(), "late-band-" + System.nanoTime() + ".aswf");
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean visible = state.backgroundVisible;
        SpectrogramSelectionPreview preview = new SpectrogramSelectionPreview();
        AtomicReference<SpectrogramDisplay> controller = new AtomicReference<>();
        ArrayList<String> summaries = new ArrayList<>();
        androidx.test.runner.MonitoringInstrumentation runner =
                (androidx.test.runner.MonitoringInstrumentation) InstrumentationRegistry.getInstrumentation();
        // Observe the actual localized message at the point where it is formatted for the Toast.
        androidx.test.runner.intercepting.SingleActivityFactory<AtomSpectraSpectrogram> factory =
                new androidx.test.runner.intercepting.SingleActivityFactory<AtomSpectraSpectrogram>(
                        AtomSpectraSpectrogram.class) {
                    @Override protected AtomSpectraSpectrogram create(android.content.Intent intent) {
                        return new AtomSpectraSpectrogram() {
                            private android.content.res.Resources messages;
                            @Override public android.content.res.Resources getResources() {
                                android.content.res.Resources base = super.getResources();
                                if (messages == null) {
                                    messages = new android.content.res.Resources(base.getAssets(),
                                            base.getDisplayMetrics(), base.getConfiguration()) {
                                        @Override public String getString(int id, Object... args) {
                                            String text = super.getString(id, args);
                                            if (id == R.string.event_rates) summaries.add(text);
                                            return text;
                                        }
                                    };
                                }
                                return messages;
                            }
                        };
                    }
                };
        try {
            writeComparisonArchive(file);
            runner.interceptActivityUsing(factory);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = launchBandScreen(file)) {
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    SpectrogramDisplay display = new SpectrogramDisplay(a, plot, preview, () -> {});
                    display.sync(plot.getSnapshot());
                    controller.set(display);
                });
                try {
                    for (String change : new String[]{"background only", "incompatible", "outside",
                            "cancel", "clear signal", "clear background", "hide", "move background start",
                            "move background end", "move signal start", "move signal end", "unchanged"}) {
                        screen.onActivity(a -> {
                            AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                            AtomSpectraSpectrogramData.Snapshot page = plot.getSnapshot();
                            state.clearSelection();
                            state.backgroundVisible = true;
                            state.selectRegion(true);
                            state.bgLeftBound = page.project(change.equals("incompatible") ? 16 : 8);
                            state.bgRightBound = page.project(change.equals("incompatible") ? 19 : 11);
                            if (!change.equals("background only")) {
                                state.selectRegion(false);
                                state.fgLeftBound = page.project(0);
                                state.fgRightBound = page.project(3);
                            }
                            SpectrogramDisplay display = controller.get();
                            display.describeBand(87, change.equals("outside") ? 1024 : 89);
                            // The reader can post its answer, but the main thread has not delivered it yet.
                            try { preview.worker.submit(() -> {}).get(3, java.util.concurrent.TimeUnit.SECONDS); }
                            catch (Exception e) { throw new AssertionError(e); }
                            switch (change) {
                                case "cancel": display.selectionChanged(); break;
                                case "clear signal": a.clearRegion(false); break;
                                case "clear background": a.clearRegion(true); break;
                                case "hide": state.backgroundVisible = false; break;
                                case "move background start": state.bgLeftBound = page.project(9); break;
                                case "move background end": state.bgRightBound = page.project(10); break;
                                case "move signal start": state.fgLeftBound = page.project(1); break;
                                case "move signal end": state.fgRightBound = page.project(2); break;
                            }
                        });
                        idle();
                        screen.onActivity(a -> {
                            if (!change.equals("unchanged")) {
                                assertTrue(change + " published " + summaries, summaries.isEmpty());
                            } else {
                                String rate = SpectrogramProbe.rate(10);
                                String expected = app.getString(R.string.event_rates,
                                        app.getString(R.string.event_band, 87, 89), rate, rate,
                                        app.getString(R.string.spg_cps));
                                assertEquals(java.util.Collections.singletonList(expected), summaries);
                            }
                        });
                    }
                } finally {
                    screen.onActivity(a -> controller.get().close());
                }
            }
        } finally {
            runner.useDefaultInterceptingActivityFactory();
            preview.close();
            AtomSpectraSpectrogramData.instance.clear();
            state.clearSelection();
            state.backgroundVisible = visible;
            if (file.exists()) assertTrue(file.delete());
        }
    }

    @Test public void gapReadDiscardsQueuedWorkAndUsesTheReplacementRecording() throws Exception {
        File first = new File(app.getCacheDir(), "gap-old-" + System.nanoTime() + ".aswf");
        File second = new File(app.getCacheDir(), "gap-new-" + System.nanoTime() + ".aswf");
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        java.lang.reflect.Field readerField = SpectrogramDisplay.class.getDeclaredField("reader");
        java.lang.reflect.Field detail = SpectrogramDisplay.class.getDeclaredField("detail");
        readerField.setAccessible(true);
        detail.setAccessible(true);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        try {
            writeBandArchive(first, true);
            writeBandArchive(second, true);
            SpectrogramArchive replacement = new SpectrogramArchive();
            replacement.append(new SpectrogramArchive.Part(second, 8, new CancellationToken()));
            AtomSpectraSpectrogramData page = replacement.window(0, 32, new CancellationToken(), n -> {});
            try (ActivityScenario<AtomSpectraSpectrogram> screen = launchBandScreen(first)) {
                AtomicReference<SpectrogramDisplay> display = new AtomicReference<>();
                screen.onActivity(a -> display.set(a.display));
                java.util.concurrent.ExecutorService reader =
                        (java.util.concurrent.ExecutorService) readerField.get(display.get());
                assertEquals(0, SpectrogramEventAnalysis.gapDuration(model.archive(),
                        new SpectrogramEventFrame.Interval(1, 2, 0, 0), new CancellationToken()));
                screen.onActivity(a -> a.display.gap(1, 2));
                reader.submit(() -> {}).get(5, java.util.concurrent.TimeUnit.SECONDS);
                idle();
                assertFalse(((CancellationToken) detail.get(display.get())).isCancelled());
                assertFalse(AtomSpectraLog.getText().contains(first.getName()));

                // Invalidate a successful read while its result still waits in the UI queue.
                screen.onActivity(a -> {
                    a.display.gap(1, 2);
                    try {
                        reader.submit(() -> {}).get(3, java.util.concurrent.TimeUnit.SECONDS);
                        CancellationToken queued = (CancellationToken) detail.get(display.get());
                        assertFalse(queued.isCancelled());
                        a.display.selectionChanged();
                        assertTrue(queued.isCancelled());
                    } catch (Exception e) { throw new AssertionError(e); }
                });
                idle();
                // This read is queued before the source changes, but cannot open the stale file.
                reader.execute(() -> {
                    try { release.await(); }
                    catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
                });
                try {
                    screen.onActivity(a -> a.display.gap(1, 2));
                    CancellationToken stale = (CancellationToken) detail.get(display.get());
                    assertFalse(stale.isCancelled());
                    screen.onActivity(a -> {
                        model.replace(page, replacement, 0);
                        state.onNewRecording(replacement.id);
                        AtomSpectraSpectrogramData.Snapshot snapshot = model.takeSnapshot();
                        state.project(snapshot);
                        AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                        plot.renderSpectrogram(snapshot, state, false);
                        a.display.sync(snapshot);
                    });
                    assertTrue(stale.isCancelled());
                } finally {
                    release.countDown();
                }
                reader.submit(() -> {}).get(5, java.util.concurrent.TimeUnit.SECONDS);
                idle();
                assertFalse(AtomSpectraLog.getText().contains(first.getName()));

                // Removing only the new input makes the source used by the next request observable.
                assertTrue(second.delete());
                screen.onActivity(a -> a.display.gap(1, 2));
                reader.submit(() -> {}).get(5, java.util.concurrent.TimeUnit.SECONDS);
                assertTrue(AtomSpectraLog.getText().contains(second.getName()));
                assertSame(replacement, model.archive());
                assertEquals(32, model.takeSnapshot().rowCount());
            }
        } finally {
            release.countDown();
            model.clear();
            state.onNewRecording("");
            if (first.exists()) assertTrue(first.delete());
            if (second.exists()) assertTrue(second.delete());
        }
    }

    @Test public void settingsRetryTracksPendingPublicationBroadcastsAndRetry() throws Exception {
        String pendingName = "settings-pending-" + System.nanoTime() + ".aswf";
        // Keep the real screen, receiver and publisher. Only this activity and its
        // publication worker see the fixture queue, even when other recordings await retry.
        java.util.concurrent.CountDownLatch ready = new java.util.concurrent.CountDownLatch(1);
        SpectrogramStorage.checkPending(app, ready::countDown);
        assertTrue(ready.await(5, java.util.concurrent.TimeUnit.SECONDS));
        SharedPreferences pending = app.getSharedPreferences("settings-retry-fixture", Context.MODE_PRIVATE);
        String otherName = "another-" + pendingName;
        java.util.concurrent.CountDownLatch retried = new java.util.concurrent.CountDownLatch(1);
        AtomicBoolean clickedRetry = new AtomicBoolean();
        Context worker = new android.content.ContextWrapper(app) {
            @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                if (!"pending-aswf".equals(name)) return super.getSharedPreferences(name, mode);
                if (clickedRetry.get()) retried.countDown();
                return pending;
            }
        };
        androidx.test.runner.MonitoringInstrumentation runner =
                (androidx.test.runner.MonitoringInstrumentation) InstrumentationRegistry.getInstrumentation();
        androidx.test.runner.intercepting.SingleActivityFactory<AtomSpectraSpectrogramSettings> factory =
                new androidx.test.runner.intercepting.SingleActivityFactory<AtomSpectraSpectrogramSettings>(
                        AtomSpectraSpectrogramSettings.class) {
                    @Override protected AtomSpectraSpectrogramSettings create(android.content.Intent intent) {
                        return new AtomSpectraSpectrogramSettings() {
                            @Override public Context getApplicationContext() { return worker; }
                            @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                                return "pending-aswf".equals(name) ? pending : super.getSharedPreferences(name, mode);
                            }
                        };
                    }
                };
        SharedPreferences settings = PrefHelper.getASSharedPreferences(app);
        boolean nameWasPresent = settings.contains(SpectrogramName.PREFERENCE);
        String oldName = settings.getString(SpectrogramName.PREFERENCE, "");
        ActivityScenario<AtomSpectraSpectrogramSettings> screen = null;
        try {
            runner.interceptActivityUsing(factory);
            assertTrue(pending.edit().clear().putLong(pendingName, -1L).putLong(otherName, 2L).commit());
            screen = ActivityScenario.launch(AtomSpectraSpectrogramSettings.class);
            awaitRetryButton(screen, View.VISIBLE);

            assertTrue(pending.edit().remove(pendingName).commit());
            app.sendBroadcast(new android.content.Intent(Constants.ACTION.ACTION_UPDATE_MENU)
                    .setPackage(Constants.PACKAGE_NAME));
            // Recreate to force a new read: the previous button may still be visible.
            screen.recreate();
            awaitRetryButton(screen, View.VISIBLE);
            assertEquals(2L, pending.getLong(otherName, 0L));
            assertTrue(pending.edit().remove(otherName).commit());
            app.sendBroadcast(new android.content.Intent(Constants.ACTION.ACTION_UPDATE_MENU)
                    .setPackage(Constants.PACKAGE_NAME));
            awaitRetryButton(screen, View.GONE);

            assertTrue(pending.edit().putLong(pendingName, -1L).commit());
            app.sendBroadcast(new android.content.Intent(Constants.ACTION.ACTION_UPDATE_MENU)
                    .setPackage(Constants.PACKAGE_NAME));
            Button clicked = awaitRetryButton(screen, View.VISIBLE);
            screen.onActivity(a -> {
                assertFalse(SpectrogramStorage.retrying());
                clickedRetry.set(true);
                assertTrue(clicked.performClick());
                assertFalse(clicked.isEnabled());
                assertEquals(View.VISIBLE, clicked.getVisibility());
            });
            assertTrue(retried.await(5, java.util.concurrent.TimeUnit.SECONDS));
            awaitRetryButton(screen, View.VISIBLE);

            assertTrue(pending.edit().remove(pendingName).commit());
            app.sendBroadcast(new android.content.Intent(Constants.ACTION.ACTION_UPDATE_MENU)
                    .setPackage(Constants.PACKAGE_NAME));
            awaitRetryButton(screen, View.GONE);
        } finally {
            try {
                if (screen != null) screen.close();
                long deadline = SystemClock.uptimeMillis() + 5000;
                while (SpectrogramStorage.retrying() && SystemClock.uptimeMillis() < deadline) {
                    idle();
                    Thread.yield();
                }
                assertFalse(SpectrogramStorage.retrying());
            } finally {
                runner.useDefaultInterceptingActivityFactory();
                SharedPreferences.Editor restoreSettings = settings.edit();
                if (nameWasPresent) restoreSettings.putString(SpectrogramName.PREFERENCE, oldName);
                else restoreSettings.remove(SpectrogramName.PREFERENCE);
                assertTrue(restoreSettings.commit());
                assertTrue(pending.edit().clear().commit());
            }
        }
    }

    private static Button awaitRetryButton(
            ActivityScenario<AtomSpectraSpectrogramSettings> screen, int visibility) {
        long deadline = SystemClock.uptimeMillis() + 5000;
        while (SystemClock.uptimeMillis() < deadline) {
            AtomicReference<Button> found = new AtomicReference<>();
            screen.onActivity(a -> {
                Button retry = a.findViewById(R.id.spgRetryPublish);
                if (retry.getVisibility() == visibility && retry.isEnabled()) found.set(retry);
            });
            if (found.get() != null) return found.get();
            idle();
            Thread.yield();
        }
        throw new AssertionError("Retry button did not become "
                + (visibility == View.VISIBLE ? "visible" : "hidden") + " and enabled");
    }

    @Test @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    public void displayActionsWaitForAnArchiveWithRows() {
        AtomSpectraSpectrogramData.instance.clear();
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        state.onNewRecording("");
        try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            screen.onActivity(a -> {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(a);
                SpectrogramSelectionPreview preview = new SpectrogramSelectionPreview();
                SpectrogramDisplay display = new SpectrogramDisplay(a, plot, preview,
                        () -> fail("An empty plot cannot apply a projection"));
                try {
                    assertNull(plot.getSnapshot());
                    int windows = WindowInspector.getGlobalWindowViews().size();
                    display.previewMode(2, state.new ColorSettings());
                    display.regionOptions(false);
                    display.compare(null);
                    assertNull(display.retain());
                    assertSame(SpectrogramProjection.ORIGINAL, state.projection);
                    AtomSpectraSpectrogramData empty = new AtomSpectraSpectrogramData();
                    empty.replace(new AtomSpectraSpectrogramData(), new SpectrogramArchive(), 0);
                    plot.renderSpectrogram(empty.takeSnapshot(), state, false);
                    assertNotNull(plot.getSnapshot().source);
                    assertEquals(0, plot.getSnapshot().totalRows());
                    display.previewMode(2, state.new ColorSettings());
                    display.regionOptions(true);
                    assertEquals(windows, WindowInspector.getGlobalWindowViews().size());
                    assertFalse(state.bgSelected);
                    assertSame(SpectrogramProjection.ORIGINAL, state.projection);
                } finally {
                    display.close();
                    preview.close();
                }
            });
        } finally {
            state.onNewRecording("");
        }
    }

    @Test public void hiddenBackgroundCannotBeComparedAloneOrWithTheSignal() throws Exception {
        File file = new File(app.getCacheDir(), "hidden-band-" + System.nanoTime() + ".aswf");
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean visible = state.backgroundVisible;
        try {
            writeBandArchive(file, true);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = launchBandScreen(file)) {
                screen.onActivity(a -> {
                    selectRegion(a, true, 1, 3);
                    state.backgroundVisible = false;
                    a.display.compare(null);
                    assertNull(a.display.retain());
                    selectRegion(a, false, 8, 11);
                    a.display.compare(null);
                    SpectrogramCompareDialog.State comparison = a.display.retain();
                    assertNotNull(comparison);
                    assertFalse(comparison.backgroundOnly);
                    assertNull(comparison.background);
                    assertEquals(8, comparison.foreground.first);
                    assertEquals(11, comparison.foreground.last);
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertEquals(1, plot.getSnapshot().globalRow(state.bgLeftBound));
                    assertEquals(3, plot.getSnapshot().globalRow(state.bgRightBound));
                    plot.renderSpectrogram(new AtomSpectraSpectrogramData().takeSnapshot(), state, false);
                    assertNull(plot.getSnapshot().source);
                    assertTrue(state.bgSelected && state.fgSelected);
                    a.display.describeBand(1, 3);
                    assertSame(comparison, a.display.retain());
                });
            }
        } finally {
            AtomSpectraSpectrogramData.instance.clear();
            state.onNewRecording("");
            state.backgroundVisible = visible;
            if (file.exists()) assertTrue(file.delete());
        }
    }

    @Test public void archiveReplacementAndClearDiscardBackgroundEvenInOriginalMode() throws Exception {
        File file = new File(app.getCacheDir(), "projection-reset-" + System.nanoTime() + ".aswf");
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean visible = state.backgroundVisible;
        try {
            writeBandArchive(file, true);
            SpectrogramArchive reopened = new SpectrogramArchive();
            reopened.append(new SpectrogramArchive.Part(file, 8, new CancellationToken()));
            AtomSpectraSpectrogramData page = reopened.window(0, 32, new CancellationToken(), n -> {});
            try (ActivityScenario<AtomSpectraSpectrogram> screen = launchBandScreen(file)) {
                reopened.id = data.archive().id;
                screen.onActivity(a -> {
                    state.backgroundVisible = true;
                    selectRegion(a, true, 0, 1);
                    state.wantDifference = true;
                    a.publishPage(-1, 0);
                });
                SpectrogramProjection first = awaitDifference();
                assertEquals(1, first.reference.counts[11]);
                screen.onActivity(a -> {
                    a.display.previewMode(0, state.new ColorSettings());
                    assertSame(SpectrogramProjection.ORIGINAL, state.projection);
                    assertSame(first, state.lastDifference);
                    data.replace(page, reopened, 0);
                    a.publishPage(-1, 0);
                    assertNull(state.lastDifference);
                    assertSame(SpectrogramProjection.ORIGINAL, state.projection);
                    selectRegion(a, true, 0, 1);
                    state.wantDifference = true;
                    a.publishPage(-1, 0);
                });
                assertSame(reopened.lifetime, awaitDifference().lifetime);
                screen.onActivity(a -> {
                    data.clear();
                    a.display.sync(data.takeSnapshot());
                    assertNull(data.archive());
                    assertSame(SpectrogramProjection.ORIGINAL, state.projection);
                    assertNull(state.lastDifference);
                    assertFalse(state.wantDifference);
                });
            }
        } finally {
            data.clear();
            state.onNewRecording("");
            state.backgroundVisible = visible;
            if (file.exists()) assertTrue(file.delete());
        }
    }

    @Test public void backgroundReferenceLifecycleDropsStaleReadsAndHandlesEmptySource() throws Exception {
        File normal = new File(app.getCacheDir(), "late-ref-" + System.nanoTime() + ".aswf");
        File empty = new File(app.getCacheDir(), "empty-ref-" + System.nanoTime() + ".aswf");
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean visible = state.backgroundVisible;
        SpectrogramSelectionPreview preview = new SpectrogramSelectionPreview();
        java.util.concurrent.atomic.AtomicInteger refreshes = new java.util.concurrent.atomic.AtomicInteger();
        try {
            writeBandArchive(normal, true);
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(empty.getPath(), 1024)) {
                long[] counts = new long[1024];
                counts[11] = 7;
                for (int i = 0; i < 8; i++) {
                    writer.write(aswf8.Spectrum.of((1700000000000L + 15000L * (i + 1)) * 10000L,
                            0, 1, i, 255, counts, new double[]{0, 1.76}, null));
                }
                writer.complete();
            }
            try (ActivityScenario<AtomSpectraSpectrogram> screen = launchBandScreen(normal)) {
                SpectrogramDisplay[] display = new SpectrogramDisplay[1];
                screen.onActivity(a -> {
                    state.backgroundVisible = true;
                    display[0] = new SpectrogramDisplay(a, a.findViewById(R.id.viewSpectrogram),
                            preview, refreshes::incrementAndGet);
                });
                try {
                    // Cancel a successful result already posted to the UI without changing archive.
                    // Then replace the archive after both a successful and a failed read.
                    for (int pass = 0; pass < 4; pass++) {
                        boolean cancelled = pass == 0;
                        boolean stale = pass == 1 || pass == 2;
                        SpectrogramArchive original = data.archive();
                        SpectrogramArchive next = new SpectrogramArchive();
                        next.append(new SpectrogramArchive.Part(empty, 8, new CancellationToken()));
                        AtomSpectraSpectrogramData page = next.window(0, 8, new CancellationToken(), n -> {});
                        screen.onActivity(a -> {
                            AtomSpectraSpectrogramData.Snapshot snapshot = data.takeSnapshot();
                            state.selectRegion(true);
                            state.bgLeftBound = snapshot.atRow(0);
                            state.bgRightBound = snapshot.atRow(1);
                            state.wantDifference = true;
                            display[0].sync(snapshot);
                            // The worker posts its answer to this same UI queue before the barrier.
                            try {
                                preview.worker.submit(() -> {}).get(5, java.util.concurrent.TimeUnit.SECONDS);
                            } catch (Exception e) {
                                throw new AssertionError(e);
                            }
                            if (cancelled) {
                                state.wantDifference = false;
                                display[0].sync(snapshot);
                            } else if (stale) data.replace(page, next, 0);
                        });
                        idle();
                        screen.onActivity(a -> {
                            assertSame(SpectrogramProjection.ORIGINAL, state.projection);
                            if (cancelled) {
                                assertSame(original, data.archive());
                                assertFalse(state.wantDifference);
                                assertEquals(0, refreshes.get());
                            } else if (stale) {
                                assertEquals(0, refreshes.get());
                                assertSame(next, data.archive());
                                assertEquals(next.total, data.takeSnapshot().rowCount());
                            } else {
                                assertEquals(1, refreshes.get());
                                assertFalse(state.wantDifference);
                            }
                        });
                    }
                } finally {
                    screen.onActivity(a -> display[0].close());
                }
            }
        } finally {
            preview.close();
            data.clear();
            state.onNewRecording("");
            state.backgroundVisible = visible;
            if (normal.exists()) assertTrue(normal.delete());
            if (empty.exists()) assertTrue(empty.delete());
        }
    }

    @Test public void comparisonModeAndCancelledBandReadRespectActiveDisplay() throws Exception {
        File file = new File(app.getCacheDir(), "display-guards-" + System.nanoTime() + ".aswf");
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        SpectrogramComparison.Mode savedComparison = state.comparison;
        boolean savedVisible = state.backgroundVisible;
        AtomicReference<AtomSpectraSpectrogram> active = new AtomicReference<>();
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        java.lang.reflect.Field rangePreview = AtomSpectraSpectrogram.class.getDeclaredField("rangePreview");
        rangePreview.setAccessible(true);
        try {
            writeComparisonArchive(file);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = launchBandScreen(file)) {
                screen.onActivity(a -> {
                    active.set(a);
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    AtomSpectraSpectrogramData.Snapshot page = plot.getSnapshot();
                    state.clearSelection();
                    state.backgroundVisible = true;
                    state.comparison = SpectrogramComparison.Mode.SLICE;
                    state.selectRegion(false);
                    state.fgLeftBound = page.project(0);
                    state.fgRightBound = page.project(3);
                    state.selectRegion(true);
                    state.bgLeftBound = page.project(8);
                    state.bgRightBound = page.project(11);
                    a.display.compare(null);
                });
                idle();
                SpectrogramSelectionPreview preview = (SpectrogramSelectionPreview) rangePreview.get(active.get());
                AtomicReference<SpectrogramComparison> modes = new AtomicReference<>();
                screen.onActivity(a -> {
                    modes.set(comparisonModes(comparisonWindow(a)));
                    assertNotNull(modes.get());
                    assertTrue(modes.get().button(SpectrogramComparison.Mode.OVERLAY).performClick());
                    assertEquals(SpectrogramComparison.Mode.OVERLAY, state.comparison);
                });

                java.lang.reflect.Field detail = SpectrogramDisplay.class.getDeclaredField("detail");
                detail.setAccessible(true);
                int errors = AtomSpectraLog.getText().split("Band comparison failed", -1).length;
                preview.worker.execute(() -> {
                    try { release.await(10, java.util.concurrent.TimeUnit.SECONDS);
                    }
                    catch (InterruptedException e) { Thread.currentThread().interrupt();
                    }
                });
                try {
                    screen.onActivity(a -> {
                        a.display.describeBand(87, 89);
                        a.display.selectionChanged();
                    });
                    assertTrue(((CancellationToken) detail.get(active.get().display)).isCancelled());
                } finally {
                    release.countDown();
                }
                preview.worker.submit(() -> {}).get(5, java.util.concurrent.TimeUnit.SECONDS);
                idle();
                assertEquals(errors, AtomSpectraLog.getText().split("Band comparison failed", -1).length);

                // Deliver an old control's callback after the system marks the outgoing Activity.
                AtomicBoolean clicked = new AtomicBoolean();
                AtomicReference<SpectrogramComparison.Mode> after = new AtomicReference<>();
                androidx.test.runner.lifecycle.ActivityLifecycleMonitor monitor =
                        androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance();
                androidx.test.runner.lifecycle.ActivityLifecycleCallback callback = (activity, stage) -> {
                    if (activity == active.get() && stage == androidx.test.runner.lifecycle.Stage.STOPPED
                            && activity.isChangingConfigurations() && !activity.isDestroyed()) {
                        clicked.set(modes.get().button(SpectrogramComparison.Mode.DIFFERENCE).performClick());
                        after.set(state.comparison);
                    }
                };
                monitor.addLifecycleCallback(callback);
                try { screen.recreate();
                }
                finally { monitor.removeLifecycleCallback(callback);
                }
                assertTrue(clicked.get());
                assertEquals(SpectrogramComparison.Mode.OVERLAY, after.get());
                assertEquals(SpectrogramComparison.Mode.OVERLAY, state.comparison);
            }
        } finally {
            release.countDown();
            data.clear();
            state.onNewRecording("");
            state.comparison = savedComparison;
            state.backgroundVisible = savedVisible;
            if (file.exists()) assertTrue(file.delete());
        }
    }

    @Test public void axisDialogRejectsMaximumLowerBoundWithoutChangingAxis() throws Exception {
        File file = new File(app.getCacheDir(), "axis-maximum-" + System.nanoTime() + ".aswf");
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        SpectrogramEventFrame.RateAxis savedMean = state.meanAxis, savedPeak = state.peakAxis;
        String savedRecording = state.recordingId;
        int savedSbin = state.sbin;
        try {
            state.meanAxis = state.peakAxis = null;
            writeBandArchive(file, true);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = launchBandScreen(file)) {
                screen.onActivity(a -> a.display.editAxis(false));
                idle();
                screen.onActivity(a -> {
                    AxisEditor d = axisEditor(a);
                    SpectrogramEventFrame.RateAxis before = displayedAxis(a, false);
                    d.lower.setText(Double.toString(Double.MAX_VALUE));
                    d.upper.setText("42.5");
                    d.ok.performClick();
                    assertEquals(a.getString(R.string.event_invalid_limits), d.lower.getError().toString());
                    assertNull(d.upper.getError());
                    assertNotNull(findAxisEditor(a));
                    SpectrogramEventFrame.RateAxis after = displayedAxis(a, false);
                    assertEquals(before.low, after.low, 0d);
                    assertEquals(before.high, after.high, 0d);
                    d.cancel.performClick();
                });
                idle();
                screen.onActivity(a -> assertNull(findAxisEditor(a)));
            }
        } finally {
            AtomSpectraSpectrogramData.instance.clear();
            file.delete();
            state.meanAxis = savedMean;
            state.peakAxis = savedPeak;
            state.recordingId = savedRecording;
            state.sbin = savedSbin;
            state.clearSelection();
        }
    }

    @Test public void searchRestoreRequiresCurrentArchiveForRecreate() throws Exception {
        File first = new File(app.getCacheDir(), "search-restore-" + System.nanoTime() + ".aswf");
        File second = new File(app.getCacheDir(), "search-replaced-" + System.nanoTime() + ".aswf");
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        SpectrogramBand savedBand = state.band;
        String savedRecording = state.recordingId;
        int savedSbin = state.sbin, savedVertical = state.verticalOffsetPx;
        boolean savedFit = state.fitTime, savedAuto = state.autoScroll;
        try {
            writeBandArchive(first, 32, 32);
            writeBandArchive(second, 32, 32);
            SpectrogramArchive replacement = new SpectrogramArchive();
            replacement.append(new SpectrogramArchive.Part(second, 8, new CancellationToken()));
            AtomSpectraSpectrogramData page = replacement.window(0, 32, new CancellationToken(), n -> {});
            try (ActivityScenario<AtomSpectraSpectrogram> screen = launchBandScreen(first)) {
                openSearch(screen);
                screen.recreate();
                idle();
                screen.onActivity(a -> assertNotNull(findSearchOptions(a)));
                closeSearch(screen);
                screen.recreate();
                idle();
                screen.onActivity(a -> assertNull(findSearchOptions(a)));
                openSearch(screen);
                screen.onActivity(a -> data.replace(page, replacement, 0));
                screen.recreate();
                idle();
                screen.onActivity(a -> {
                    assertSame(replacement, data.archive());
                    assertNull(findSearchOptions(a));
                });
            }
            try (ActivityScenario<AtomSpectraSpectrogram> screen = launchBandScreen(first)) {
                openSearch(screen);
                screen.onActivity(a -> data.clear());
                screen.recreate();
                idle();
                screen.onActivity(a -> {
                    assertNull(data.archive());
                    assertNull(findSearchOptions(a));
                });
            }
        } finally {
            data.clear();
            state.onNewRecording(savedRecording);
            state.band = savedBand;
            state.fitTime = savedFit;
            state.sbin = savedSbin;
            state.autoScroll = savedAuto;
            state.verticalOffsetPx = savedVertical;
            assertTrue(first.delete() || !first.exists());
            assertTrue(second.delete() || !second.exists());
        }
    }

    @Test @SdkSuppress(minSdkVersion = 29)
    public void finishingRecreationDropsFormAndColorRestores() throws Exception {
        File file = new File(app.getCacheDir(), "restore-finish-" + System.nanoTime() + ".aswf");
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        SpectrogramBand savedBand = state.band;
        String savedRecording = state.recordingId;
        int savedSbin = state.sbin, savedVertical = state.verticalOffsetPx;
        boolean savedFit = state.fitTime, savedAuto = state.autoScroll;
        try {
            writeBandArchive(file, 32, 32);
            for (boolean color : new boolean[]{false, true}) {
                try (ActivityScenario<AtomSpectraSpectrogram> screen = launchBandScreen(file)) {
                    AtomicReference<AtomSpectraSpectrogram> previous = new AtomicReference<>();
                    screen.onActivity(a -> {
                        previous.set(a);
                        if (color) a.showDisplayOptions();
                        else a.chooseBand();
                    });
                    idle();
                    screen.onActivity(a -> assertTrue(hasShownEditText()));
                    java.util.concurrent.CountDownLatch checked = new java.util.concurrent.CountDownLatch(1);
                    AtomicBoolean restored = new AtomicBoolean(), draft = new AtomicBoolean();
                    androidx.test.runner.lifecycle.ActivityLifecycleMonitor monitor =
                            androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance();
                    androidx.test.runner.lifecycle.ActivityLifecycleCallback callback = (activity, stage) -> {
                        if (activity == previous.get() || !(activity instanceof AtomSpectraSpectrogram)) return;
                        if (stage == androidx.test.runner.lifecycle.Stage.CREATED) {
                            Object saved = activity.getLastNonConfigurationInstance();
                            draft.set(color ? saved instanceof SpectrogramColors.Draft : saved instanceof SpectrogramDialogs.State);
                        }
                        if (stage != androidx.test.runner.lifecycle.Stage.RESUMED) return;
                        activity.finish();
                        activity.findViewById(R.id.viewSpectrogram).post(() -> {
                            restored.set(hasShownEditText());
                            checked.countDown();
                        });
                    };
                    monitor.addLifecycleCallback(callback);
                    try {
                        screen.onActivity(AtomSpectraSpectrogram::recreate);
                        assertTrue(checked.await(10, java.util.concurrent.TimeUnit.SECONDS));
                        assertTrue("No saved draft for color=" + color, draft.get());
                        assertFalse("Dialog restored after finish", restored.get());
                    } finally {
                        monitor.removeLifecycleCallback(callback);
                    }
                }
            }
        } finally {
            AtomSpectraSpectrogramData.instance.clear();
            state.onNewRecording(savedRecording);
            state.band = savedBand;
            state.fitTime = savedFit;
            state.sbin = savedSbin;
            state.autoScroll = savedAuto;
            state.verticalOffsetPx = savedVertical;
            assertTrue(file.delete() || !file.exists());
        }
    }

    @Test public void peakAxisRejectsOverflowingLowerBoundThenAppliesCorrectedRange() throws Exception {
        File file = new File(app.getCacheDir(), "axis-overflow-" + System.nanoTime() + ".aswf");
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        SpectrogramEventFrame.RateAxis savedMean = state.meanAxis, savedPeak = state.peakAxis;
        String savedRecording = state.recordingId; int savedSbin = state.sbin;
        try {
            state.meanAxis = state.peakAxis = null;
            writeBandArchive(file, true);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = launchBandScreen(file)) {
                screen.onActivity(a -> a.display.editAxis(true)); idle();
                screen.onActivity(a -> {
                    AxisEditor d = axisEditor(a);
                    SpectrogramEventFrame.RateAxis before = displayedAxis(a, true);
                    d.lower.setText("1e309");
                    d.upper.setText("42.5");
                    assertEquals("1e309", d.lower.getText().toString());
                    d.ok.performClick();
                    assertEquals(a.getString(R.string.event_invalid_limits), d.lower.getError().toString());
                    assertNull(d.upper.getError()); assertNotNull(findAxisEditor(a));
                    SpectrogramEventFrame.RateAxis after = displayedAxis(a, true);
                    assertEquals(before.low, after.low, 0d); assertEquals(before.high, after.high, 0d);
                    d.lower.setText("12.5"); d.ok.performClick();
                });
                idle();
                screen.onActivity(a -> {
                    assertNull(findAxisEditor(a));
                    SpectrogramEventFrame.RateAxis applied = displayedAxis(a, true);
                    assertEquals(12.5d, applied.low, 0d); assertEquals(42.5d, applied.high, 0d);
                });
            }
        } finally {
            AtomSpectraSpectrogramData.instance.clear(); file.delete();
            state.meanAxis = savedMean; state.peakAxis = savedPeak;
            state.recordingId = savedRecording; state.sbin = savedSbin; state.clearSelection();
        }
    }

    @Test public void comparisonModeCallbackIsIgnoredAfterActivityDestruction() throws Exception {
        File file = new File(app.getCacheDir(), "display-destroyed-" + System.nanoTime() + ".aswf");
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        SpectrogramComparison.Mode saved = state.comparison; boolean visible = state.backgroundVisible;
        AtomicReference<SpectrogramComparison> modes = new AtomicReference<>();
        AtomicBoolean clicked = new AtomicBoolean();
        AtomicReference<SpectrogramComparison.Mode> after = new AtomicReference<>();
        AtomicReference<AtomSpectraSpectrogram> owner = new AtomicReference<>();
        try {
            writeComparisonArchive(file);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = launchBandScreen(file)) {
                screen.onActivity(a -> {
                    state.clearSelection();
                    state.comparison = SpectrogramComparison.Mode.SLICE;
                    selectRegion(a, false, 0, 3);
                    selectRegion(a, true, 8, 11);
                    state.backgroundVisible = true;
                    a.display.compare(null);
                });
                idle();
                screen.onActivity(a -> {
                    owner.set(a);
                    modes.set(comparisonModes(comparisonWindow(a)));
                });
                assertNotNull(modes.get());
                androidx.test.runner.lifecycle.ActivityLifecycleMonitor monitor = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance();
                androidx.test.runner.lifecycle.ActivityLifecycleCallback callback = (activity, stage) -> {
                    if (stage == androidx.test.runner.lifecycle.Stage.DESTROYED && activity == owner.get()
                            && activity.isDestroyed()) {
                        clicked.set(modes.get().button(SpectrogramComparison.Mode.DIFFERENCE).performClick());
                        after.set(state.comparison);
                    }
                };
                monitor.addLifecycleCallback(callback);
                try { screen.close(); } finally { monitor.removeLifecycleCallback(callback); }
                assertTrue(clicked.get());
                assertEquals(SpectrogramComparison.Mode.SLICE, after.get());
                assertEquals(SpectrogramComparison.Mode.SLICE, state.comparison);
            }
        } finally {
            data.clear();
            state.onNewRecording(""); state.comparison = saved; state.backgroundVisible = visible;
            if (file.exists()) assertTrue(file.delete());
        }
    }


    @Test @SdkSuppress(minSdkVersion = 29)
    public void destroyedRecreationDropsFormAndColorRestores() throws Exception {
        File file = new File(app.getCacheDir(), "restore-destroyed-" + System.nanoTime() + ".aswf");
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        SpectrogramBand savedBand = state.band;
        String savedRecording = state.recordingId;
        int savedSbin = state.sbin, savedVertical = state.verticalOffsetPx;
        boolean savedFit = state.fitTime, savedAuto = state.autoScroll;
        try {
            writeBandArchive(file, 32, 32);
            for (boolean color : new boolean[]{false, true}) {
                try (ActivityScenario<AtomSpectraSpectrogram> screen = launchBandScreen(file)) {
                    AtomicReference<AtomSpectraSpectrogram> previous = new AtomicReference<>();
                    screen.onActivity(a -> {
                        previous.set(a);
                        if (color) a.showDisplayOptions();
                        else a.chooseBand();
                    });
                    idle();
                    screen.onActivity(a -> assertTrue(hasShownEditText()));
                    ArrayList<Runnable> pending = new ArrayList<>();
                    AtomicReference<AtomSpectraSpectrogram> recreated = new AtomicReference<>();
                    androidx.test.runner.lifecycle.ActivityLifecycleMonitor monitor =
                            androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance();
                    androidx.test.runner.lifecycle.ActivityLifecycleCallback callback = (activity, stage) -> {
                        if (!(activity instanceof AtomSpectraSpectrogram)
                                || activity == previous.get()
                                || stage != androidx.test.runner.lifecycle.Stage.PRE_ON_CREATE) return;
                        AtomSpectraSpectrogram owner = (AtomSpectraSpectrogram) activity;
                        recreated.set(owner);
                        owner.getLayoutInflater().setFactory2(new android.view.LayoutInflater.Factory2() {
                            @Override public View onCreateView(String name, Context context,
                                    android.util.AttributeSet attrs) {
                                return null;
                            }
                            @Override public View onCreateView(View parent, String name, Context context,
                                    android.util.AttributeSet attrs) {
                                int id = attrs == null ? 0 : attrs.getAttributeResourceValue(
                                        "http://schemas.android.com/apk/res/android", "id", 0);
                                if (id != R.id.viewSpectrogram) return null;
                                return new AtomSpectraSpectrogramView(context, attrs) {
                                    @Override public boolean post(Runnable action) {
                                        pending.add(action);
                                        return true;
                                    }
                                };
                            }
                        });
                    };
                    monitor.addLifecycleCallback(callback);
                    try {
                        screen.recreate();
                        idle();
                        assertEquals(1, pending.size());
                        screen.close();
                    } finally {
                        monitor.removeLifecycleCallback(callback);
                    }
                    AtomSpectraSpectrogram destroyed = recreated.get();
                    assertNotNull(destroyed);
                    assertTrue(destroyed.isDestroyed());
                    InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                        for (Runnable action : pending) action.run();
                    });
                    assertFalse("Dialog restored after destruction", hasShownEditText());
                }
            }
        } finally {
            AtomSpectraSpectrogramData.instance.clear();
            state.onNewRecording(savedRecording);
            state.band = savedBand;
            state.fitTime = savedFit;
            state.sbin = savedSbin;
            state.autoScroll = savedAuto;
            state.verticalOffsetPx = savedVertical;
            assertTrue(file.delete() || !file.exists());
        }
    }
}
