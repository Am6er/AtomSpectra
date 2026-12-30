package org.fe57.atomspectra;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PathMeasure;
import android.net.Uri;
import android.view.MotionEvent;
import android.view.ViewConfiguration;

import androidx.test.platform.app.InstrumentationRegistry;

import android.app.Activity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import org.junit.Test;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

import static org.fe57.atomspectra.SpectrogramChartsView.*;
import static org.junit.Assert.*;

public class SpectrogramDoseTest {
    private final Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();

    private static Map<Integer,byte[]> fields(float dose, float comp) {
        Map<Integer,byte[]> result = new HashMap<>();
        if (Float.isFinite(dose)) result.put(2, AswfRowMapper.number(dose));
        if (Float.isFinite(comp)) result.put(12, AswfRowMapper.number(comp));
        return result;
    }

    @Test public void exposureSurvivesArchiveReductionCacheAndPartialBins() throws Exception {
        File file = new File(app.getCacheDir(), "dose-" + System.nanoTime() + ".aswf");
        float missing = Float.NaN;
        float[] dose = {0, 4, missing, 2, missing};
        float[] comp = {.5f, missing, 4, 0, missing};
        int[] seconds = {1, 3, 2, 4, 1};
        CancellationToken token = new CancellationToken();
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 4)) {
                long time = 0;
                for (int i = 0; i < seconds.length; i++) {
                    // Wall-clock pauses must not add exposure.
                    time += (seconds[i] + 30L) * 10000000;
                    writer.write(aswf8.Spectrum.of(time, seconds[i]*1000000L, 1, i, 255,
                            new long[]{1,2,3,0}, new double[]{0,1}, fields(dose[i], comp[i])));
                }
                writer.complete();
            }
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(file, 8, token));
            SpectrogramLevels levels = new SpectrogramLevels();
            AtomSpectraSpectrogramData raw = archive.window(0, 5, token, ignored -> {});
            for (AtomSpectraSpectrogramData page : new AtomSpectraSpectrogramData[]{raw,
                    SpectrogramBins.window(archive, 0, 5, 4, token, ignored -> {}),
                    levels.window(archive, 0, 5, 4, token, ignored -> {}, true),
                    levels.window(archive, 0, 5, 4, token, ignored -> {}, false)}) {
                AtomSpectraSpectrogramData.Snapshot snapshot = page.takeSnapshot();
                List<SpectrogramFrame.Rate> rates = snapshot.frame(1, 4).traces.get(0);
                assertEquals(2, rates.size());
                assertEquals(20.0/8, rates.get(0).dose, 1e-10);
                assertEquals(8.5/7, rates.get(0).compensated, 1e-10);
                assertTrue(Double.isNaN(rates.get(1).dose));
                assertTrue(Double.isNaN(rates.get(1).compensated));
                AtomSpectraSpectrogramData.SegmentData s = snapshot.getSegments().get(0);
                assertEquals(2, s.getTelemetry(s.stored(3)).dose, 0);
            }
            List<SpectrogramFrame.Rate> fine = levels.window(archive, 0, 5, 2, token, ignored -> {}, false)
                    .takeSnapshot().frame(1,2).traces.get(0);
            assertEquals(3, fine.get(0).dose, 0);
            assertEquals(.5, fine.get(0).compensated, 0);
            assertEquals(2, fine.get(1).dose, 0);
            assertEquals(8.0/6, fine.get(1).compensated, 1e-10);
        } finally { file.delete(); }
    }

    @Test public void zeroLiveTimeDoesNotDiluteOrCreateMeasurements() {
        SpectrogramDose average = new SpectrogramDose();
        average.add(null, 8);
        for (double seconds : new double[]{0, -8, Double.NaN, Double.POSITIVE_INFINITY})
            average.add(RowTelemetry.decode(fields(10, 4), true), seconds);
        average.add(RowTelemetry.EMPTY, 8);
        assertTrue(Double.isNaN(average.dose()));
        assertTrue(Double.isNaN(average.compensated()));
        average.add(RowTelemetry.decode(fields(0, 1), true), .125);
        average.add(RowTelemetry.decode(fields(2, 0), true), .375);
        assertEquals(1.5, average.dose(), 0);
        assertEquals(.25, average.compensated(), 0);
    }

    private static void dividerTouch(AtomSpectraSpectrogramView plot, int action, float x) {
        MotionEvent event = MotionEvent.obtain(100, 100 + action, action, x, 100, 0);
        try {
            assertTrue(plot.onTouchEvent(event));
        } finally {
            event.recycle();
        }
    }

    @Test public void cancellingDoseDividerRestoresWidthWithoutPersistingTheDrag() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            int mask = (1 << ALL) | (1 << DOSE);
            int width = Math.round(600 * app.getResources().getDisplayMetrics().density);
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            plot.layout(0, 0, width, 640);
            SpectrogramRatePlot rates = plot.rates();
            int original = rates.measure(mask);
            float grip = width - original + 3.5f * app.getResources().getDisplayMetrics().density;
            float moved = grip + (original < width * .35f ? -.12f : .12f) * width;
            dividerTouch(plot, MotionEvent.ACTION_DOWN, grip);
            dividerTouch(plot, MotionEvent.ACTION_MOVE, moved);
            assertTrue(rates.resizing());
            assertNotEquals(original, rates.measure(mask));
            dividerTouch(plot, MotionEvent.ACTION_CANCEL, moved);
            assertFalse(rates.resizing());
            assertEquals(original, rates.measure(mask));

            AtomSpectraSpectrogramView reopened = new AtomSpectraSpectrogramView(app);
            reopened.layout(0, 0, width, 640);
            assertEquals(original, reopened.rates().measure(mask));
        });
    }

    @Test public void bothDoseLanesMoveWhenScaleChangesWithoutChangingTheReadings() {
        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
        data.addWindowSegment(Uri.EMPTY, 8, 0);
        float[] doses = {.03125f, .15625f, .5f, .5f, .0625f, .0625f};
        for (int i = 0; i < doses.length; i++) {
            float dose = doses[i];
            int seconds = i == 1 ? 3 : 1;
            data.addDelta(new long[]{(long)(dose * 256 * seconds),0,0,0}, seconds, 1000L*(i+1),
                    new double[]{0,1}, RowTelemetry.decode(fields(dose, dose/2), true));
        }
        AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            SpectrogramUIViewState state = SpectrogramUIViewState.instance;
            int mask = state.chartMask, bin = state.sbin;
            String scale = state.scale;
            boolean previousRange = state.chartsFromZero;
            try {
                state.onNewRecording("");
                state.sbin = 2;
                AtomSpectraSpectrogramView.SelectionBound zero = AtomSpectraSpectrogramView.SelectionBound.zeroIndex();
                state.setSelection(zero, zero, zero, zero);
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                plot.layout(0,0,640,640);
                DoseCanvas canvas = new DoseCanvas();
                for (int measure : new int[]{DOSE, COMP}) {
                    state.chartMask = (1 << ALL) | (1 << measure);
                    plot.renderSpectrogram(page, state, false);
                    for (boolean fromZero : new boolean[]{true, false}) {
                        state.chartsFromZero = fromZero;
                        for (String mode : new String[]{"lin","sqrt","log"}) {
                            state.scale = mode;
                            plot.refreshColors();
                            canvas.rateX = canvas.doseX = Float.NaN;
                            plot.draw(canvas);
                            float d = app.getResources().getDisplayMetrics().density;
                            float lane = (plot.rates().width - Math.round(7*d))/2f;
                            double ratio = fromZero ? .25 / 1.06 : 1.0 / 7;
                            double f = mode.equals("lin") ? ratio : mode.equals("sqrt") ? Math.sqrt(ratio)
                                    : Math.log1p(255 * ratio) / Math.log(256);
                            double first = 640 - 2*lane + 3*d + (lane-7*d)*f;
                            assertEquals(mode, first, canvas.rateX, .1);
                            assertEquals(mode, first + lane, canvas.doseX, .1);
                            SpectrogramFrame.Rate sample = page.frame(1,2).traces.get(0).get(0);
                            assertEquals(.125, sample.dose, 0);
                            assertEquals(.0625, sample.compensated, 0);
                        }
                        assertEquals(fromZero ? 0 : 16, plot.rates().axis(false).low, .0001);
                        assertEquals(fromZero ? 128 * 1.06 : 128, plot.rates().axis(false).high, .0001);
                        plot.rates().setAxis(false, SpectrogramEventFrame.RateAxis.fixed(0, 64));
                        plot.draw(canvas);
                        assertEquals(64, plot.rates().axis(false).high, 0);
                        plot.rates().setAxis(false, null);
                    }
                }
            } finally {
                state.onNewRecording("");
                state.sbin = bin;
                state.chartMask = mask;
                state.scale = scale;
                state.chartsFromZero = previousRange;
            }
        });
    }

    private static void rateTouch(AtomSpectraSpectrogramView plot, long downTime, long eventTime,
                                  int action, float x, float y) {
        MotionEvent event = MotionEvent.obtain(downTime, eventTime, action, x, y, 0);
        try {
            assertTrue(plot.onTouchEvent(event));
        } finally {
            event.recycle();
        }
    }

    private static void hold(AtomSpectraSpectrogramView plot, long downTime, float x, float y) {
        long upTime = downTime + ViewConfiguration.getLongPressTimeout() + 1;
        rateTouch(plot, downTime, downTime, MotionEvent.ACTION_DOWN, x, y);
        rateTouch(plot, downTime, upTime, MotionEvent.ACTION_UP, x, y);
    }

    private static AtomSpectraSpectrogramData flatRateData() {
        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
        data.addWindowSegment(Uri.EMPTY, 8, 0);
        for (int i = 0; i < 6; i++) {
            data.addBin(1, new long[]{2, 0, 0, 0}, 1, new double[]{0, 1},
                    1000L * i, 1000L * (i + 1),
                    RowTelemetry.decode(fields(.25f, .125f), true),
                    .25, .125, false, 1, new float[]{5f, 0, 0, 0}, 5f, 5, 0);
        }
        return data;
    }

    @Test public void holdingRateFooterOpensTheMatchingAxisEditorOnlyOnALongPress() {
        AtomSpectraSpectrogramData.Snapshot page = flatRateData().takeSnapshot();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            SpectrogramUIViewState state = SpectrogramUIViewState.instance;
            int mask = state.chartMask, bin = state.sbin;
            String scale = state.scale;
            boolean previousRange = state.chartsFromZero;
            SpectrogramEventFrame.RateAxis previousMean = state.meanAxis, previousPeak = state.peakAxis;
            try {
                state.onNewRecording("");
                state.sbin = 2;
                state.chartMask = (1 << ALL) | (1 << PEAK);
                state.scale = AtomSpectraSpectrogramView.SCALE_LIN;
                state.chartsFromZero = false;
                AtomSpectraSpectrogramView.SelectionBound zero = AtomSpectraSpectrogramView.SelectionBound.zeroIndex();
                state.setSelection(zero, zero, zero, zero);
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                plot.layout(0, 0, 640, 640);
                plot.renderSpectrogram(page, state, false);
                plot.refreshColors();
                plot.draw(new DoseCanvas());
                int[] chooseCalls = {0}, bandCalls = {0};
                plot.rates().bind(() -> chooseCalls[0]++, () -> bandCalls[0]++);
                RecordingListener listener = new RecordingListener();
                plot.setOnSpectrogramStateChangedListener(listener);

                int rateWidth = plot.rates().width;
                assertTrue(rateWidth > 0);
                float d = app.getResources().getDisplayMetrics().density;
                float span = rateWidth - Math.round(7 * d);
                float left = plot.getWidth() - span;
                float lane = span / 2f;
                float y = plot.getHeight() - 1f;
                float allX = left + lane * .5f;
                float peakX = left + lane * 1.5f;

                hold(plot, 1000, allX, y);
                assertEquals(1, listener.axis.size());
                assertEquals(Boolean.FALSE, listener.axis.get(0));
                assertEquals(0, chooseCalls[0]);
                assertEquals(0, bandCalls[0]);

                hold(plot, 20000, peakX, y);
                assertEquals(2, listener.axis.size());
                assertEquals(Boolean.TRUE, listener.axis.get(1));
                assertEquals(0, chooseCalls[0]);
                assertEquals(0, bandCalls[0]);
                assertTrue(listener.first.isEmpty());

                long shortDown = 40000;
                rateTouch(plot, shortDown, shortDown, MotionEvent.ACTION_DOWN, peakX, y);
                rateTouch(plot, shortDown, shortDown + Math.max(1, ViewConfiguration.getLongPressTimeout() / 2),
                        MotionEvent.ACTION_UP, peakX, y);
                assertEquals(1, chooseCalls[0]);
                assertEquals(0, bandCalls[0]);
                assertEquals(2, listener.axis.size());
            } finally {
                state.onNewRecording("");
                state.sbin = bin;
                state.chartMask = mask;
                state.scale = scale;
                state.chartsFromZero = previousRange;
                state.meanAxis = previousMean;
                state.peakAxis = previousPeak;
            }
        });
    }

    @Test public void holdingRateLaneSelectsTheWholeBinForAllAndTheMeasuredPeakRowForPeak() {
        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
        data.addWindowSegment(Uri.EMPTY, 8, 0);
        float[] peaks = {10f, 40f, 20f, 30f, 60f, 50f};
        for (int i = 0; i < peaks.length; i++) {
            float dose = .25f * (i + 1), comp = .125f * (i + 1);
            data.addBin(1, new long[]{i + 1, 0, 0, 0}, 1, new double[]{0, 1},
                    1000L * i, 1000L * (i + 1),
                    RowTelemetry.decode(fields(dose, comp), true),
                    dose, comp, false, 1, new float[]{peaks[i], 0, 0, 0}, peaks[i], peaks[i], 0);
        }
        AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
        List<SpectrogramFrame.Rate> rates = page.frame(1, 2).traces.get(0);
        assertEquals(3, rates.size());
        SpectrogramFrame.Rate measured = rates.get(1);
        assertEquals(3.5, measured.mean, 1e-6);
        assertEquals(30, measured.peak, 0);
        assertEquals(3, measured.peakRow);
        assertEquals(.875, measured.dose, 1e-9);
        assertEquals(.4375, measured.compensated, 1e-9);

        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            SpectrogramUIViewState state = SpectrogramUIViewState.instance;
            int mask = state.chartMask, bin = state.sbin;
            String scale = state.scale;
            boolean previousRange = state.chartsFromZero;
            SpectrogramEventFrame.RateAxis previousMean = state.meanAxis, previousPeak = state.peakAxis;
            try {
                state.onNewRecording("");
                state.sbin = 2;
                state.chartMask = (1 << ALL) | (1 << PEAK);
                state.scale = AtomSpectraSpectrogramView.SCALE_LIN;
                state.chartsFromZero = false;
                AtomSpectraSpectrogramView.SelectionBound zero = AtomSpectraSpectrogramView.SelectionBound.zeroIndex();
                state.setSelection(zero, zero, zero, zero);
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                plot.layout(0, 0, 640, 640);
                plot.renderSpectrogram(page, state, false);
                plot.refreshColors();
                plot.draw(new DoseCanvas());
                RecordingListener listener = new RecordingListener();
                plot.setOnSpectrogramStateChangedListener(listener);

                int rateWidth = plot.rates().width;
                assertTrue(rateWidth > 0);
                float d = app.getResources().getDisplayMetrics().density;
                float span = rateWidth - Math.round(7 * d);
                float left = plot.getWidth() - span;
                float lane = span / 2f;
                float y = plot.probeY(2);
                assertTrue(y > 0);
                assertTrue(y < plot.getHeight() - 32 * d - 1);

                hold(plot, 1000, left + lane * .5f, y);
                assertEquals(1, listener.first.size());
                assertEquals(2L, (long) listener.first.get(0));
                assertEquals(3L, (long) listener.last.get(0));
                assertFalse(plot.rates().inspecting());

                hold(plot, 20000, left + lane * 1.5f, y);
                assertEquals(2, listener.first.size());
                assertEquals(3L, (long) listener.first.get(1));
                assertEquals(3L, (long) listener.last.get(1));
                assertFalse(plot.rates().inspecting());
                assertTrue(listener.axis.isEmpty());
            } finally {
                state.onNewRecording("");
                state.sbin = bin;
                state.chartMask = mask;
                state.scale = scale;
                state.chartsFromZero = previousRange;
                state.meanAxis = previousMean;
                state.peakAxis = previousPeak;
            }
        });
    }

    @Test public void manualAxesKeepFlatAllAndPeakReadingsAtTheirTrueCalibratedPositions() {
        AtomSpectraSpectrogramData.Snapshot page = flatRateData().takeSnapshot();
        List<SpectrogramFrame.Rate> rates = page.frame(1, 2).traces.get(0);
        assertEquals(3, rates.size());
        for (SpectrogramFrame.Rate rate : rates) {
            assertEquals(2.0, rate.mean, 1e-9);
            assertEquals(5.0, rate.peak, 0);
            assertEquals(.25, rate.dose, 1e-9);
            assertEquals(.125, rate.compensated, 1e-9);
        }
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            SpectrogramUIViewState state = SpectrogramUIViewState.instance;
            int mask = state.chartMask, bin = state.sbin;
            String scale = state.scale;
            boolean previousRange = state.chartsFromZero;
            SpectrogramEventFrame.RateAxis previousMean = state.meanAxis, previousPeak = state.peakAxis;
            try {
                state.onNewRecording("");
                state.sbin = 2;
                state.chartMask = (1 << ALL) | (1 << PEAK);
                state.scale = AtomSpectraSpectrogramView.SCALE_LIN;
                state.chartsFromZero = false;
                AtomSpectraSpectrogramView.SelectionBound zero = AtomSpectraSpectrogramView.SelectionBound.zeroIndex();
                state.setSelection(zero, zero, zero, zero);
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                plot.layout(0, 0, 640, 640);
                plot.renderSpectrogram(page, state, false);
                plot.refreshColors();
                DoseCanvas canvas = new DoseCanvas();
                plot.draw(canvas);

                int rateWidth = plot.rates().width;
                assertTrue(rateWidth > 0);
                float d = app.getResources().getDisplayMetrics().density;
                float span = rateWidth - Math.round(7 * d);
                float left = plot.getWidth() - span;
                float lane = span / 2f;
                float allCenter = left + 3 * d + (lane - 7 * d) * .5f;
                float peakCenter = allCenter + lane;
                assertEquals(allCenter, canvas.rateX, .1f);
                assertEquals(peakCenter, canvas.peakX, .1f);

                SpectrogramEventFrame.RateAxis autoMean = plot.rates().axis(false);
                SpectrogramEventFrame.RateAxis autoPeak = plot.rates().axis(true);
                assertEquals(1.9, autoMean.low, 1e-9);
                assertEquals(2.1, autoMean.high, 1e-9);
                assertEquals(4.75, autoPeak.low, 1e-9);
                assertEquals(5.25, autoPeak.high, 1e-9);

                plot.rates().setAxis(false, SpectrogramEventFrame.RateAxis.fixed(1, 5));
                plot.rates().setAxis(true, SpectrogramEventFrame.RateAxis.fixed(0, 10));
                assertEquals(1, plot.rates().axis(false).low, 1e-9);
                assertEquals(5, plot.rates().axis(false).high, 1e-9);
                assertEquals(0, plot.rates().axis(true).low, 1e-9);
                assertEquals(10, plot.rates().axis(true).high, 1e-9);
                canvas.rateX = canvas.peakX = Float.NaN;
                plot.draw(canvas);
                float expectedAll = left + 3 * d + (lane - 7 * d) * .25f;
                float expectedPeak = left + lane + 3 * d + (lane - 7 * d) * .5f;
                assertEquals(expectedAll, canvas.rateX, .1f);
                assertEquals(expectedPeak, canvas.peakX, .1f);
            } finally {
                state.onNewRecording("");
                state.sbin = bin;
                state.chartMask = mask;
                state.scale = scale;
                state.chartsFromZero = previousRange;
                state.meanAxis = previousMean;
                state.peakAxis = previousPeak;
            }
        });
    }

    private static long utcMillis(int year, int month, int day, int hour, int minute, int second, int millis) {
        Calendar clock = Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.US);
        clock.clear();
        clock.set(year, month, day, hour, minute, second);
        clock.set(Calendar.MILLISECOND, millis);
        return clock.getTimeInMillis();
    }

    private static RowTelemetry positionedTelemetry() {
        Map<Integer, byte[]> values = fields(1.25f, .5f);
        values.put(11, AswfRowMapper.number(12.5f));
        values.put(13, AswfRowMapper.number(7.5f));
        values.put(15, AswfRowMapper.number(5.5f));
        values.put(16, AswfRowMapper.number(150.5f));
        values.put(1, ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
                .putDouble(55.75).putDouble(37.5).array());
        return RowTelemetry.decode(values, true);
    }

    private static void collectLabels(View view, List<String> labels) {
        if (view instanceof TextView) labels.add(((TextView) view).getText().toString());
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) collectLabels(group.getChildAt(i), labels);
        }
    }

    private static List<String> describe(Activity activity, SpectrogramProbe probe) {
        SpectrogramSheet sheet = new SpectrogramSheet(activity, R.string.probe_cell);
        probe.describe(sheet);
        List<String> labels = new ArrayList<>();
        collectLabels(sheet.getWindow().getDecorView(), labels);
        return labels;
    }

    @Test public void probeShowsOnlyRowsAndDatedEndWhenStartAndTelemetryAreMissing() {
        try (androidx.test.core.app.ActivityScenario<AtomSpectraSpectrogram> screen =
                     androidx.test.core.app.ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            screen.onActivity(a -> {
                Locale locale = Locale.getDefault();
                TimeZone zone = TimeZone.getDefault();
                boolean hidden = SpectrogramUIViewState.instance.hideLast;
                try {
                    Locale.setDefault(Locale.US);
                    TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
                    SpectrogramUIViewState.instance.hideLast = false;
                    long end = utcMillis(2026, Calendar.DECEMBER, 15, 12, 34, 56, 250);
                    AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
                    data.addWindowSegment(Uri.EMPTY, 8, 0, "probe");
                    data.addBin(1, new long[]{10, 20, 30, 40}, 1.25, new double[]{0, 1}, 0, end,
                            RowTelemetry.EMPTY, Double.NaN, Double.NaN, false, 1, null, 0, 0, 0);
                    data.addBin(1, new long[]{10, 20, 30, 40}, 1.25, new double[]{0, 1}, 0, end + 1000,
                            RowTelemetry.EMPTY, Double.NaN, Double.NaN, false, 1, null, 0, 0, 0);
                    AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
                    SpectrogramProbe probe = new SpectrogramProbe(a, page, page.atRow(0), 0, 4, 1,
                            SpectrogramProjection.ORIGINAL, 2.25f, 5.5);

                    assertEquals(0, probe.first);
                    assertEquals(0, probe.last);
                    String rows = a.getString(R.string.probe_one, 1, page.totalRows());
                    assertEquals(rows, probe.rows);
                    assertEquals(rows, probe.stamp);
                    assertEquals("0\u20133 " + a.getString(R.string.spg_kev), probe.band);
                    String rates = a.getString(R.string.probe_pair, a.getString(R.string.probe_cell),
                            "2.25", a.getString(R.string.probe_all), "5.5", a.getString(R.string.water_cps));
                    assertEquals(rates, probe.rates);

                    String dated = DateFormat.getDateTimeInstance().format(new Date(end));
                    List<String> labels = describe(a, probe);
                    assertTrue(labels.toString(), labels.containsAll(Arrays.asList(rows, dated,
                            a.getString(R.string.probe_seconds, "1.25"), probe.band, rates)));
                    assertFalse(labels.toString(), labels.contains(a.getString(R.string.spg_end_sample)));
                    assertFalse(labels.toString(), labels.contains(a.getString(R.string.probe_dose)));
                    assertFalse(labels.toString(), labels.contains(a.getString(R.string.probe_location)));
                } finally {
                    SpectrogramUIViewState.instance.hideLast = hidden;
                    Locale.setDefault(locale);
                    TimeZone.setDefault(zone);
                }
            });
        }
    }

    @Test public void probeKeepsRateWithoutUncertaintyAndSeparateUnpairedError() {
        try (androidx.test.core.app.ActivityScenario<AtomSpectraSpectrogram> screen =
                     androidx.test.core.app.ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            screen.onActivity(a -> {
                Locale previous = Locale.getDefault();
                try {
                    Locale.setDefault(Locale.US);
                    // Exercise the display fallback for incomplete telemetry independently of ASWF validation.
                    Map<Integer, byte[]> partial = new java.util.HashMap<>();
                    partial.put(2, AswfRowMapper.number(1.25f));
                    partial.put(13, AswfRowMapper.number(7.5f));
                    AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
                    data.addWindowSegment(Uri.EMPTY, 8, 0, "probe");
                    data.addBin(1, new long[]{10, 20, 30, 40}, 1, new double[]{0, 1}, 1000L, 2000L,
                            RowTelemetry.decode(partial, true), Double.NaN, Double.NaN, false, 1, null, 0, 0, 0);
                    AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
                    SpectrogramProbe probe = new SpectrogramProbe(a, page, page.atRow(0), 0, 4, 1,
                            SpectrogramProjection.ORIGINAL, 2.25f, 5.5);
                    List<String> labels = describe(a, probe);
                    assertTrue(labels.toString(), labels.contains(a.getString(R.string.probe_dose)
                            + " · 1.250 " + a.getString(R.string.probe_unit)));
                    assertTrue(labels.toString(), labels.contains(a.getString(R.string.spg_comp_error) + " · 7.5"));
                    for (String line : labels) {
                        assertFalse(line, line.contains("±") || line.contains("NaN"));
                        assertFalse(line, line.startsWith(a.getString(R.string.probe_comp) + " · "));
                    }
                } finally {
                    Locale.setDefault(previous);
                }
            });
        }
    }

    @Test public void probeShowsMillisecondDatedIntervalAndTelemetryUnitsForAWholeSecondStart() {
        try (androidx.test.core.app.ActivityScenario<AtomSpectraSpectrogram> screen =
                     androidx.test.core.app.ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            screen.onActivity(a -> {
                Locale locale = Locale.getDefault();
                TimeZone zone = TimeZone.getDefault();
                boolean hidden = SpectrogramUIViewState.instance.hideLast;
                try {
                    Locale.setDefault(Locale.US);
                    TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
                    SpectrogramUIViewState.instance.hideLast = false;
                    long start = utcMillis(2026, Calendar.DECEMBER, 15, 12, 34, 56, 0);
                    long middle = utcMillis(2026, Calendar.DECEMBER, 15, 12, 34, 56, 625);
                    long end = utcMillis(2026, Calendar.DECEMBER, 15, 12, 34, 57, 250);
                    AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
                    data.addWindowSegment(Uri.EMPTY, 8, 0, "probe");
                    data.addBin(1, new long[]{10, 20, 30, 40}, .625, new double[]{0, 1}, start, middle,
                            RowTelemetry.EMPTY, Double.NaN, Double.NaN, false, 1, null, 0, 0, 0);
                    data.addBin(1, new long[]{10, 20, 30, 40}, .625, new double[]{0, 1}, middle, end,
                            positionedTelemetry(), Double.NaN, Double.NaN, false, 1, null, 0, 0, 0);
                    AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
                    SpectrogramProbe probe = new SpectrogramProbe(a, page, page.atRow(0), 0, 4, 2,
                            SpectrogramProjection.ORIGINAL, 2.25f, 5.5);

                    assertEquals(0, probe.first);
                    assertEquals(1, probe.last);
                    String rows = a.getString(R.string.spg_window_rows, 1, 2, page.totalRows());
                    assertEquals(rows, probe.rows);
                    assertEquals("12:34:56\u201312:34:57", probe.stamp);
                    String band = "0\u20133 " + a.getString(R.string.spg_kev);
                    String rates = a.getString(R.string.probe_pair, a.getString(R.string.probe_cell),
                            "2.25", a.getString(R.string.probe_all), "5.5", a.getString(R.string.water_cps));
                    assertEquals(band, probe.band);
                    assertEquals(rates, probe.rates);

                    String unit = a.getString(R.string.probe_unit);
                    String dose = a.getString(R.string.probe_dose) + " \u00b7 1.250 " + unit
                            + "  \u00b112.5 %";
                    String comp = a.getString(R.string.probe_comp) + " \u00b7 0.500 " + unit
                            + "  \u00b17.5 %";
                    List<String> labels = describe(a, probe);
                    assertTrue(labels.toString(), labels.containsAll(Arrays.asList(
                            rows, "15.12.2026 \u00b7 12:34:56.000\u201312:34:57.250",
                            a.getString(R.string.probe_seconds, "1.25"), band, rates,
                            a.getString(R.string.spg_end_sample), dose, comp,
                            a.getString(R.string.spg_lat) + " \u00b7 55.75000\u00b0",
                            a.getString(R.string.spg_lon) + " \u00b7 37.50000\u00b0",
                            a.getString(R.string.spg_accuracy) + " \u00b7 5.5",
                            a.getString(R.string.spg_alt) + " \u00b7 150.5")));
                } finally {
                    SpectrogramUIViewState.instance.hideLast = hidden;
                    Locale.setDefault(locale);
                    TimeZone.setDefault(zone);
                }
            });
        }
    }

    @Test public void rateProbeCellIdentityAndOffscreenOverlayFollowTheRows() {
        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
        data.addWindowSegment(Uri.EMPTY, 8, 0);
        for (int i = 0; i < 1024; i++) data.addBin(1, new long[]{i + 1, 0, 0, 0}, 1,
                new double[]{0, 1}, 1000L * i, 1000L * (i + 1),
                RowTelemetry.decode(fields(.25f, .125f), true), .25, .125, false, 1,
                new float[]{5f, 0, 0, 0}, 5f, 5, 0);
        AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            SpectrogramUIViewState state = SpectrogramUIViewState.instance;
            int mask = state.chartMask, bin = state.sbin;
            boolean fit = state.fitTime;
            SpectrogramEventFrame.RateAxis mean = state.meanAxis, peak = state.peakAxis;
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            AtomSpectraSpectrogramView collapsed = null;
            try {
                state.onNewRecording("");
                state.sbin = 1; state.chartMask = 1 << ALL; state.fitTime = false;
                AtomSpectraSpectrogramView.SelectionBound zero = AtomSpectraSpectrogramView.SelectionBound.zeroIndex();
                state.setSelection(zero, zero, zero, zero);
                plot.layout(0, 0, 640, 640); plot.renderSpectrogram(page, state, false);
                SpectrogramRatePlot rates = plot.rates();
                AtomSpectraSpectrogramView.SelectionBound first = page.atRow(0), last = page.atRow(1023);
                int[] dismissed = {0};
                List<AtomSpectraSpectrogramView.SelectionBound> refreshed = new ArrayList<>();
                rates.markCell(first, 0, refreshed::add, () -> dismissed[0]++);
                assertTrue(rates.inspecting() && rates.matches(0, 0));
                assertFalse(rates.matches(0, 1) || rates.matches(1, 0));
                rates.refreshCell(); assertEquals(1, refreshed.size()); assertEquals(0, dismissed[0]);
                plot.alignTop(last);
                assertTrue(plot.probeY(0) < 0); assertFalse(rates.inspecting()); assertEquals(1, dismissed[0]);
                rates.markCell(first, 1, refreshed::add, () -> dismissed[0]++);
                rates.refreshCell();
                assertFalse(rates.inspecting()); assertEquals(1, refreshed.size()); assertEquals(2, dismissed[0]);
                rates.mark(first, () -> {}); TracingCanvas offscreen = new TracingCanvas();
                rates.drawProbe(offscreen); assertEquals(0, offscreen.lines + offscreen.texts.size());
                rates.clearPoint();
                // Deliver a delayed refresh after a shorter page has replaced the marked row.
                SpectrogramRatePlot delayed = new SpectrogramRatePlot(plot);
                // Before lanes have been measured a tap cannot replace an existing cell probe.
                delayed.markCell(first, 0, refreshed::add, null);
                delayed.inspect(0, 0, false, null, null, first, 0);
                assertTrue(delayed.matches(0, 0));
                assertEquals(2, dismissed[0]);
                delayed.markCell(last, 1, refreshed::add, () -> dismissed[0]++);
                plot.renderSpectrogram(flatRateData().takeSnapshot(), state, false);
                assertNull(plot.getSnapshot().atRow(1023));
                delayed.refreshCell();
                assertFalse(delayed.inspecting());
                assertEquals(1, refreshed.size());
                assertEquals(3, dismissed[0]);
                state.chartMask = 0; collapsed = new AtomSpectraSpectrogramView(app);
                collapsed.layout(0, 0, 640, 640); collapsed.renderSpectrogram(page, state, false);
                collapsed.alignTop(first);
                assertEquals(0, collapsed.rates().width);
                collapsed.rates().mark(first, null); assertTrue(collapsed.probeY(0) >= 0);
                TracingCanvas noLanes = new TracingCanvas();
                collapsed.rates().drawProbe(noLanes);
                assertEquals(2, noLanes.lines); assertTrue(noLanes.texts.isEmpty());
            } finally {
                plot.rates().clearPoint();
                if (collapsed != null) collapsed.rates().clearPoint();
                state.onNewRecording("");
                state.sbin = bin; state.chartMask = mask; state.fitTime = fit; state.meanAxis = mean; state.peakAxis = peak;
            }
        });
    }

    @Test public void rateFooterBandAndDividerGesturesRespectBoundaryConditions() {
        AtomSpectraSpectrogramData.Snapshot page = flatRateData().takeSnapshot();
        android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String preference = app.getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE ? "spg-split-wide" : "spg-split";
        boolean saved = prefs.contains(preference); float savedFraction = prefs.getFloat(preference, 1f / 3);
        prefs.edit().remove(preference).apply();
        try {
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                SpectrogramUIViewState state = SpectrogramUIViewState.instance;
                int mask = state.chartMask, bin = state.sbin; SpectrogramEventFrame.RateAxis mean = state.meanAxis, peak = state.peakAxis;
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                try {
                    state.onNewRecording(""); state.sbin = 2; state.chartMask = 1 << BAND;
                    AtomSpectraSpectrogramView.SelectionBound zero = AtomSpectraSpectrogramView.SelectionBound.zeroIndex();
                    state.setSelection(zero, zero, zero, zero);
                    float d = app.getResources().getDisplayMetrics().density;
                    plot.layout(0, 0, Math.round(600 * d), 640);
                    plot.renderSpectrogram(page, state, false); plot.refreshColors(); plot.draw(new DoseCanvas());
                    SpectrogramRatePlot rates = plot.rates(); int original = rates.width;
                    int two = rates.measure((1 << ALL) | (1 << BAND));
                    assertEquals(two, rates.measure((1 << ALL) | (1 << BAND) | (1 << PEAK) | (1 << DOSE)));
                    assertEquals(0, rates.measure(0)); assertEquals(original, rates.measure(1 << BAND));
                    float span = rates.width - Math.round(7 * d);
                    float x = plot.getWidth() - span * .5f, y = plot.getHeight() - 1f;
                    rateTouch(plot, 1000, 1000, MotionEvent.ACTION_DOWN, x, y); rateTouch(plot, 1000, 1020, MotionEvent.ACTION_UP, x, y);
                    assertFalse(rates.inspecting());
                    int[] calls = {0, 0}; rates.bind(() -> calls[0]++, () -> calls[1]++);
                    RecordingListener listener = new RecordingListener(); plot.setOnSpectrogramStateChangedListener(listener);
                    rateTouch(plot, 2000, 2000, MotionEvent.ACTION_DOWN, x, y); rateTouch(plot, 2000, 2010, MotionEvent.ACTION_CANCEL, x, y);
                    assertEquals(original, rates.measure(1 << BAND)); assertFalse(rates.resizing());
                    assertEquals(0, calls[0]); assertEquals(0, calls[1]); assertTrue(listener.axis.isEmpty());
                    rateTouch(plot, 3000, 3000, MotionEvent.ACTION_DOWN, x, y); rateTouch(plot, 3000, 3010, MotionEvent.ACTION_UP, x, y);
                    assertEquals(1, calls[0]); assertEquals(0, calls[1]);
                    hold(plot, 40000, x, y);
                    assertEquals(1, calls[0]); assertEquals(1, calls[1]); assertTrue(listener.axis.isEmpty());
                    hold(plot, 70000, x, plot.probeY(0)); assertTrue(rates.matches(0, -1)); rates.clearPoint();
                    // A release after crossing slop or losing all lanes cannot trigger a footer action.
                    rateTouch(plot, 71000, 71000, MotionEvent.ACTION_DOWN, x, y);
                    rateTouch(plot, 71000, 71025, MotionEvent.ACTION_UP, x, y - 64 * d);
                    rateTouch(plot, 72000, 72000, MotionEvent.ACTION_DOWN, x, y);
                    assertEquals(0, rates.measure(0));
                    rateTouch(plot, 72000, 72030, MotionEvent.ACTION_UP, x, y);
                    assertArrayEquals(new int[]{1, 1}, calls);
                    assertEquals(original, rates.measure(1 << DOSE));
                    hold(plot, 73000, x, y);
                    assertArrayEquals(new int[]{2, 1}, calls);
                    assertTrue(listener.axis.isEmpty());
                    assertEquals(original, rates.measure(1 << BAND));
                    float grip = plot.getWidth() - original + 3.5f * d;
                    float moved = grip + (original < plot.getWidth() * .35f ? -.12f : .12f) * plot.getWidth();
                    dividerTouch(plot, MotionEvent.ACTION_DOWN, grip); dividerTouch(plot, MotionEvent.ACTION_MOVE, moved);
                    dividerTouch(plot, MotionEvent.ACTION_UP, moved);
                    assertNotEquals(original, rates.measure(1 << BAND));
                    float grip2 = plot.getWidth() - rates.width + 3.5f * d;
                    int resized = rates.width;
                    long second = 80000L + ViewConfiguration.getDoubleTapTimeout();
                    rateTouch(plot, 80000, 80000, MotionEvent.ACTION_DOWN, grip2, 100);
                    rateTouch(plot, 80000, 80000, MotionEvent.ACTION_UP, grip2, 100);
                    rateTouch(plot, second, second, MotionEvent.ACTION_DOWN, grip2, 100);
                    rateTouch(plot, second, second, MotionEvent.ACTION_UP, grip2, 100);
                    assertEquals(resized, rates.measure(1 << BAND));
                    assertTrue(prefs.contains(preference));
                    rateTouch(plot, second + 50, second + 50, MotionEvent.ACTION_DOWN, grip2, 100);
                    rateTouch(plot, second + 50, second + 60, MotionEvent.ACTION_UP, grip2, 100);
                    assertEquals(original, rates.measure(1 << BAND)); assertFalse(prefs.contains(preference));
                } finally {
                    plot.rates().clearPoint(); state.onNewRecording("");
                    state.sbin = bin; state.chartMask = mask; state.meanAxis = mean; state.peakAxis = peak;
                }
            });
        } finally {
            if (saved) prefs.edit().putFloat(preference, savedFraction).apply(); else prefs.edit().remove(preference).apply();
        }
    }

    @Test public void trendAxisLabelsFollowRangePrecisionAndCollapsedWidthSkipsDrawing() {
        Locale locale = Locale.getDefault();
        try {
            Locale.setDefault(Locale.US);
            double[][] rates = {{.5, .503}, {1, 1.05}, {1, 2}};
            String[][] labels = {
                    {"0.4995", "0.5005", "0.5015", "0.5025", "0.5035"},
                    {"0.993", "1.009", "1.025", "1.041", "1.057"},
                    {"0.86", "1.18", "1.50", "1.82", "2.14"}};
            float d = app.getResources().getDisplayMetrics().density;
            SpectrogramTrendView view = null;
            for (int k = 0; k < rates.length; k++) {
                SpectrogramEventSearch.Trend trend = new SpectrogramEventSearch.Trend(rates[k].length);
                for (double rate : rates[k]) trend.append(rate * 1000, 1000, 0, 0);
                view = new SpectrogramTrendView(app, trend, new TextView(app), -1);
                view.layout(0, 0, Math.round(500 * d), Math.round(240 * d));
                TracingCanvas canvas = new TracingCanvas(); view.draw(canvas);
                for (String label : labels[k]) assertTrue(label, canvas.texts.contains(label));
            }
            view.layout(0, 0, 1, Math.round(240 * d));
            TracingCanvas empty = new TracingCanvas(); view.draw(empty); assertEquals(0, empty.paths); assertTrue(empty.texts.isEmpty());
        } finally {
            Locale.setDefault(locale);
        }
    }

    private static final class RecordingListener implements AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener {
        final List<Long> first = new ArrayList<>(), last = new ArrayList<>();
        final List<Boolean> axis = new ArrayList<>();

        @Override public void onRowSelectionChanged() {}

        @Override public void onVisibleChannelsChanged(int startChannel, int endChannel) {}

        @Override public void onRateSelection(long first, long last) {
            this.first.add(first);
            this.last.add(last);
        }

        @Override public void onRateAxis(boolean peak) {
            axis.add(peak);
        }
    }
    private static final class TracingCanvas extends Canvas {
        final List<String> texts = new ArrayList<>();
        int paths, lines;
        TracingCanvas() { super(Bitmap.createBitmap(640, 640, Bitmap.Config.ARGB_8888)); }
        @Override public void drawPath(Path path, Paint paint) { paths++; }
        @Override public void drawLine(float x, float y, float x2, float y2, Paint paint) { lines++; }
        @Override public void drawText(String text, float x, float y, Paint paint) { texts.add(text); }
    }

    private static final class DoseCanvas extends Canvas {
        float rateX, doseX, peakX;
        DoseCanvas() { super(Bitmap.createBitmap(640,640,Bitmap.Config.ARGB_8888)); }

        @Override public void drawPath(Path path, Paint paint) {
            if (paint.getStyle() == Paint.Style.STROKE) {
                float[] pos = new float[2];
                if (new PathMeasure(path,false).getPosTan(0,pos,null)) {
                    if (paint.getColor() == COLORS[ALL]) rateX = pos[0];
                    if (paint.getColor() == COLORS[DOSE] || paint.getColor() == COLORS[COMP]) doseX = pos[0];
                    if (paint.getColor() == COLORS[PEAK]) peakX = pos[0];
                }
            }
            super.drawPath(path,paint);
        }
    }
}
