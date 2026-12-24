package org.fe57.atomspectra;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PathMeasure;
import android.net.Uri;

import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;

import java.io.File;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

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
        average.add(RowTelemetry.decode(fields(10, 4), true), 0);
        average.add(RowTelemetry.EMPTY, 8);
        assertTrue(Double.isNaN(average.dose()));
        assertTrue(Double.isNaN(average.compensated()));
        average.add(RowTelemetry.decode(fields(0, 1), true), .125);
        average.add(RowTelemetry.decode(fields(2, 0), true), .375);
        assertEquals(1.5, average.dose(), 0);
        assertEquals(.25, average.compensated(), 0);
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

    private static final class DoseCanvas extends Canvas {
        float rateX, doseX;
        DoseCanvas() { super(Bitmap.createBitmap(640,640,Bitmap.Config.ARGB_8888)); }

        @Override public void drawPath(Path path, Paint paint) {
            if (paint.getStyle() == Paint.Style.STROKE) {
                float[] pos = new float[2];
                if (new PathMeasure(path,false).getPosTan(0,pos,null)) {
                    if (paint.getColor() == COLORS[ALL]) rateX = pos[0];
                    if (paint.getColor() == COLORS[DOSE] || paint.getColor() == COLORS[COMP]) doseX = pos[0];
                }
            }
            super.drawPath(path,paint);
        }
    }
}
