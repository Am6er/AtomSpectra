package org.fe57.atomspectra;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.Locale;

public class SpectrogramChartsView extends android.view.View {
    public static final int BAND = 0, ALL = 1, DOSE = 2, COMP = 3;
    public static final int ALT = 4, SPEED = 5, PRESS = 6;
    public static final int[] LABELS = {
            R.string.spg_band, R.string.spg_all, R.string.spg_dose,
            R.string.spg_comp, R.string.spg_alt,
            R.string.spg_speed, R.string.spg_pressure
    };
    private static final int[] COLORS = {0xff66ccff, 0xffffcc66, 0xff88dd88, 0xffff88cc};
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private AtomSpectraSpectrogramView plot;
    private static final ExecutorService worker = Executors.newSingleThreadExecutor();
    private CancellationToken pending;
    private SpectrogramBand requested;
    private AtomSpectraSpectrogramData.Snapshot page;
    private float[] lines = new float[0];

    private double[] values = new double[0];
    private int[] segmentIds = new int[0];

    private void ensureCapacity(int size) {
        if (values.length < size) {
            values = new double[size];
            lines = new float[size * 4];
            segmentIds = new int[size];
        }
    }

    @Override protected void onDetachedFromWindow() {
        releasePage();
        super.onDetachedFromWindow();
    }

    void releasePage() {
        if (pending != null) pending.cancel();
        page = null;
        pending = null;
    }

    private void refresh(AtomSpectraSpectrogramData.Snapshot snapshot, SpectrogramBand band) {
        if (snapshot == page && requested == band) return;
        page = snapshot;
        requested = band;
        if (pending != null) pending.cancel();
        boolean stale = false;
        for (AtomSpectraSpectrogramData.SegmentData s : snapshot.getSegments()) {
            for (SpectrogramBand.Rates v : s.chart) if (!v.matches(band)) { stale = true; break; }
            if (stale) break;
        }
        pending = null;
        if (!stale) return;
        CancellationToken token = new CancellationToken();
        pending = token;
        worker.execute(() -> {
            try {
                for (AtomSpectraSpectrogramData.SegmentData s : snapshot.getSegments()) {
                    token.check();
                    s.refreshBand(band, token);
                }
            } catch (Exception e) {
                if (!token.isCancelled()) post(() -> {
                    if (pending == token) ToastHelper.showToastAndLog(getContext(), LogTag.SPECTROGRAM_ACT,
                            getContext().getString(R.string.spectrogram_load_error, e.getMessage()));
                });
            } finally {
                post(() -> {
                    if (pending == token) { pending = null; invalidate(); }
                });
            }
        });
    }

    static double scaled(int type, double value, String scale) {
        if (type > COMP || value < 0) return value;
        if (AtomSpectraSpectrogramView.SCALE_LOG.equals(scale)) return Math.log1p(value);
        if (AtomSpectraSpectrogramView.SCALE_SQRT.equals(scale)) return Math.sqrt(value);
        return value;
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
        if (type == ALL) return data.chart.get(row).total;
        if (type == BAND) return data.chart.get(row).value(requested);
        RowTelemetry telemetry = data.getTelemetry(row);
        if (telemetry == null) return Double.NaN;
        switch (type) {
            case DOSE: return telemetry.dose;
            case COMP: return telemetry.compensated;
            case ALT: return telemetry.altitude;
            case SPEED: return telemetry.speed;
            case PRESS: return telemetry.pressure;
            default: return Double.NaN;
        }
    }

    private static String number(double value) {
        return value == (long) value ? Long.toString((long) value) : Double.toString(value);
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
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        if ((mask & (1 << BAND)) != 0) refresh(snapshot, state.band);
        int lane = 0;
        for (int type = 0; type < LABELS.length; type++) {
            if ((mask & (1 << type)) == 0) continue;
            float top = (float) getHeight() * lane / count;
            float bottom = (float) getHeight() * (lane + 1) / count;
            int color = COLORS[lane++ % COLORS.length];
            paint.setColor(0xff333333);
            canvas.drawLine(0, bottom, getWidth(), bottom, paint);

            double min = Double.POSITIVE_INFINITY, max = Double.NEGATIVE_INFINITY;
            int rowCount = 0, run = 0;
            for (int s = Math.max(0, first.segmentIndex);
                 s <= last.segmentIndex && s < snapshot.getSegments().size(); s++) {
                run++;
                AtomSpectraSpectrogramData.SegmentData segment = snapshot.getSegments().get(s);
                int size = segment.getRowCount();
                for (int r = s == first.segmentIndex ? first.rowIndex : 0;
                     r < size && (s != last.segmentIndex || r <= last.rowIndex); r++) {
                    double v = value(type, snapshot, s, r);
                    if (segment.chart.get(r).gap) run++;
                    segmentIds[rowCount] = run;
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
                title += " " + number(requested.low) + "–" + number(requested.high) + " "
                        + getContext().getString(requested.energy ? R.string.spg_kev : R.string.spg_channel);
                if (pending != null) title += " …";
            }
            if (Double.isFinite(min)) {
                title += String.format(Locale.getDefault(), "  %.3g–%.3g", min, max);
                if (type == BAND || type == ALL) title += " " + getContext().getString(R.string.spg_cps);
            } else if (type != BAND || pending == null) title += " —";
            float width = paint.measureText(title);
            if (width > getWidth() - 8 && getWidth() > 8)
                paint.setTextSize(paint.getTextSize() * (getWidth() - 8) / width);
            canvas.drawText(title, 4, top + paint.getTextSize(), paint);
            if (!Double.isFinite(min)) continue;
            double base = scaled(type, min, state.scale);
            double span = Math.max(1e-12, scaled(type, max, state.scale) - base);
            float previousX = 0, previousY = 0;
            int n = 0;
            int previousSegment = -1;
            for (int i = 0; i < rowCount; i++) {
                double v = values[i];
                if (!Double.isFinite(v)) {
                    previousSegment = -1;
                    continue;
                }
                float x = 4 + (getWidth() - 8) * (float) i / Math.max(1, rowCount - 1);
                float y = bottom - 4 - Math.max(1, bottom - top - paint.getTextSize() - 8)
                        * (float) ((scaled(type, v, state.scale) - base) / span);
                if (previousSegment == segmentIds[i]) {
                    lines[n++] = previousX;
                    lines[n++] = previousY;
                    lines[n++] = x;
                    lines[n++] = y;
                } else {
                    canvas.drawCircle(x, y, 2, paint);
                }
                previousSegment = segmentIds[i];
                previousX = x;
                previousY = y;
            }
            if (n > 0) canvas.drawLines(lines, 0, n, paint);
        }
    }
}
