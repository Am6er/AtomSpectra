package org.fe57.atomspectra;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;

import java.util.LinkedHashMap;
import java.util.Locale;

public class SpectrogramChartsView extends android.view.View {
    public static final int BAND = 0, ALL = 1, DOSE = 2, COMP = 3, FIX = 4;
    public static final int ALT = 5, SPEED = 6, PRESS = 7, PROVIDER = 8;
    public static final int[] LABELS = {
            R.string.spg_band, R.string.spg_all, R.string.spg_dose,
            R.string.spg_comp, R.string.spg_fix, R.string.spg_alt,
            R.string.spg_speed, R.string.spg_pressure, R.string.spg_provider
    };
    private static final int[] COLORS = {0xff66ccff, 0xffffcc66, 0xff88dd88, 0xffff88cc};
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final LinkedHashMap<Double, Integer> providers = new LinkedHashMap<>();
    private AtomSpectraSpectrogramView plot;
    private double bandMin, bandMax;
    private boolean expanded;
    private double[] values = new double[0];
    private int[] segmentIds = new int[0];
    private final java.util.Date time = new java.util.Date();

    private void ensureCapacity(int size) {
        if (values.length < size) {
            values = new double[size];
            segmentIds = new int[size];
        }
    }

    private String clockTime(java.text.DateFormat clock, double millis) {
        time.setTime((long) millis);
        return clock.format(time);
    }

    static String provider(Context c, double value) {
        if (value == 1) return "GPS";
        if (value == 2) return c.getString(R.string.spg_network);
        return c.getString(R.string.spg_other) + " (" + (int) value + ")";
    }

    public SpectrogramChartsView(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public void bind(AtomSpectraSpectrogramView plot) {
        this.plot = plot;
        invalidate();
    }

    private double value(int type, AtomSpectraSpectrogramData.Snapshot snapshot, int segment, int row) {
        AtomSpectraSpectrogramData.SegmentData data = snapshot.getSegments().get(segment);
        if (type == BAND || type == ALL) {
            if (data.getDurations().get(row) <= 0) return Double.NaN;
            SpectrogramUIViewState state = SpectrogramUIViewState.instance;
            if (type == BAND && state.chartEnergy && !snapshot.hasCalibration(segment, row)) {
                return Double.NaN;
            }
            float[] bins = data.getSpectrogram().get(row);
            double sum = 0;
            if (type == ALL) {
                for (float v : bins) sum += v;
                return sum;
            }
            for (int bin = 0; bin < bins.length; bin++) {
                int lastChannel = snapshot.originalChannel(segment, row, bin);
                int firstChannel = bin == 0 ? 0 : snapshot.originalChannel(segment, row, bin - 1) + 1;
                double low = firstChannel;
                double high = lastChannel;
                if (state.chartEnergy) {
                    high = snapshot.channelToEnergy(segment, row, bin);
                    low = snapshot.energy(segment, row, firstChannel);
                    if (low > high) {
                        double swap = low;
                        low = high;
                        high = swap;
                    }
                }
                if (high >= state.chartMin && low <= state.chartMax) {
                    bandMin = Math.min(bandMin, low);
                    bandMax = Math.max(bandMax, high);
                    if (low < state.chartMin || high > state.chartMax) expanded = true;
                    sum += bins[bin];
                }
            }
            return sum;
        }

        RowTelemetry telemetry = data.getTelemetry(row);
        if (telemetry == null) return Double.NaN;
        switch (type) {
            case DOSE: return telemetry.dose;
            case COMP: return telemetry.compensated;
            case FIX: return telemetry.fixMillis;
            case ALT: return telemetry.altitude;
            case SPEED: return telemetry.speed;
            case PRESS: return telemetry.pressure;
            case PROVIDER:
                if (!Double.isFinite(telemetry.provider)) return Double.NaN;
                Integer index = providers.get(telemetry.provider);
                if (index == null) {
                    index = providers.size();
                    providers.put(telemetry.provider, index);
                }
                return index;
            default: return Double.NaN;
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (plot == null) return;
        AtomSpectraSpectrogramData.Snapshot snapshot = plot.getSnapshot();
        AtomSpectraSpectrogramView.SelectionBound first = plot.getVisibleStartRow();
        AtomSpectraSpectrogramView.SelectionBound last = plot.getVisibleEndRow();
        if (snapshot == null || first == null || last == null) return;

        int mask = SpectrogramUIViewState.instance.chartMask;
        int count = Integer.bitCount(mask);
        if (count == 0) return;
        ensureCapacity(snapshot.rowCount());
        providers.clear();
        bandMin = Double.POSITIVE_INFINITY;
        bandMax = Double.NEGATIVE_INFINITY;
        expanded = false;
        int lane = 0;
        for (int type = 0; type < LABELS.length; type++) {
            if ((mask & (1 << type)) == 0) continue;
            float top = (float) getHeight() * lane / count;
            float bottom = (float) getHeight() * (lane + 1) / count;
            int color = COLORS[lane++ % COLORS.length];
            paint.setColor(0xff333333);
            canvas.drawLine(0, bottom, getWidth(), bottom, paint);

            double min = Double.POSITIVE_INFINITY, max = Double.NEGATIVE_INFINITY;
            int rowCount = 0;
            for (int s = Math.max(0, first.segmentIndex);
                 s <= last.segmentIndex && s < snapshot.getSegments().size(); s++) {
                int size = snapshot.getSegments().get(s).getRowCount();
                for (int r = s == first.segmentIndex ? first.rowIndex : 0;
                     r < size && (s != last.segmentIndex || r <= last.rowIndex); r++) {
                    double v = value(type, snapshot, s, r);
                    segmentIds[rowCount] = s;
                    values[rowCount++] = v;
                    if (Double.isFinite(v)) {
                        min = Math.min(min, v);
                        max = Math.max(max, v);
                    }
                }
            }
            paint.setColor(color);
            paint.setTextSize(12 * getResources().getDisplayMetrics().scaledDensity);
            String title = getContext().getString(LABELS[type]);
            if (type == BAND) {
                SpectrogramUIViewState state = SpectrogramUIViewState.instance;
                title += String.format(Locale.getDefault(), " %.1f–%.1f %s",
                        expanded ? bandMin : state.chartMin, expanded ? bandMax : state.chartMax,
                        state.chartEnergy ? "keV" : "ch");
                if (expanded) title += " · " + getContext().getString(R.string.spg_grouped);
            }
            if (type == PROVIDER) {
                for (Double code : providers.keySet()) title += " · " + provider(getContext(), code);
            } else if (Double.isFinite(min)) {
                if (type == FIX) {
                    java.text.DateFormat clock = android.text.format.DateFormat.getTimeFormat(getContext());
                    title += " " + clockTime(clock, min) + "–"
                            + clockTime(clock, max);
                } else {
                    title += String.format(Locale.getDefault(), "  %.3g–%.3g", min, max);
                }
            }
            float width = paint.measureText(title);
            if (width > getWidth() - 8 && getWidth() > 8)
                paint.setTextSize(paint.getTextSize() * (getWidth() - 8) / width);
            canvas.drawText(title, 4, top + paint.getTextSize(), paint);
            if (!Double.isFinite(min)) continue;
            float previousX = 0, previousY = 0;
            int previousSegment = -1;
            for (int i = 0; i < rowCount; i++) {
                double v = values[i];
                if (!Double.isFinite(v)) {
                    previousSegment = -1;
                    continue;
                }
                float x = 4 + (getWidth() - 8) * (float) i / Math.max(1, rowCount - 1);
                float y = bottom - 4 - Math.max(1, bottom - top - paint.getTextSize() - 8)
                        * (float) ((v - min) / Math.max(1e-12, max - min));
                if (previousSegment == segmentIds[i]) {
                    if (type == PROVIDER) {
                        canvas.drawLine(previousX, previousY, x, previousY, paint);
                        canvas.drawLine(x, previousY, x, y, paint);
                    } else canvas.drawLine(previousX, previousY, x, y, paint);
                } else {
                    canvas.drawCircle(x, y, 2, paint);
                }
                previousSegment = segmentIds[i];
                previousX = x;
                previousY = y;
            }
        }
    }
}
