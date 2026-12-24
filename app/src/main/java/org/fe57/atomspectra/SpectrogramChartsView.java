package org.fe57.atomspectra;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.ViewConfiguration;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.Locale;

import androidx.core.view.ViewCompat;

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
    private Runnable bandClickListener;
    private boolean bandGesture;
    private boolean bandGestureCancelled;
    private float bandDownX, bandDownY;

    void setBandClickListener(Runnable listener) {
        bandClickListener = listener;
        if (listener != null) {
            ViewCompat.addAccessibilityAction(this,
                    getContext().getString(R.string.spg_band_edit_action), (view, arguments) -> {
                        if ((SpectrogramUIViewState.instance.chartMask & 1) == 0) return false;
                        listener.run();
                        return true;
                    });
        }
    }

    private boolean bandLaneAt(float y) {
        int mask = SpectrogramUIViewState.instance.chartMask;
        int count = Integer.bitCount(mask);
        return bandClickListener != null && count > 0 && (mask & 1) != 0
                && y >= 0 && y < (float) getHeight() / count;
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN && bandLaneAt(event.getY())) {
            bandGesture = true;
            bandGestureCancelled = false;
            bandDownX = event.getX();
            bandDownY = event.getY();
            setPressed(true);
            return true;
        }
        if (bandGesture) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_MOVE: {
                    float slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
                    if (Math.abs(event.getX() - bandDownX) > slop
                            || Math.abs(event.getY() - bandDownY) > slop) bandGestureCancelled = true;
                    setPressed(!bandGestureCancelled);
                    return true;
                }
                case MotionEvent.ACTION_UP: {
                    boolean click = !bandGestureCancelled && bandLaneAt(event.getY());
                    setPressed(false);
                    if (click) performClick();
                    bandGesture = false;
                    return true;
                }
                case MotionEvent.ACTION_POINTER_DOWN:
                    bandGestureCancelled = true;
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    bandGesture = false;
                    setPressed(false);
                    return true;
                default:
                    return true;
            }
        }
        return super.onTouchEvent(event);
    }

    @Override public boolean performClick() {
        if (!bandGesture || bandClickListener == null) return super.performClick();
        playSoundEffect(android.view.SoundEffectConstants.CLICK);
        sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_CLICKED);
        bandClickListener.run();
        return true;
    }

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
        setContentDescription(null);
    }

    private void refresh(AtomSpectraSpectrogramData.Snapshot snapshot, SpectrogramBand band) {
        if (snapshot == page && requested == band) return;
        page = snapshot;
        requested = band;
        if (bandClickListener != null) {
            String description = getContext().getString(R.string.spg_band_accessibility,
                    number(band.low), number(band.upperChannel(snapshot.originalChannels())),
                    getContext().getString(band.energy ? R.string.spg_kev : R.string.spg_channel));
            if (!android.text.TextUtils.equals(description, getContentDescription())) setContentDescription(description);
        }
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
        paint.setStrokeWidth(Math.max(1f, getResources().getDisplayMetrics().density));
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
        ensureCapacity(snapshot.storedRows());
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
                int size = segment.chart.size();
                for (int r = s == first.segmentIndex ? segment.stored(first.rowIndex) : 0;
                     r < size && (s != last.segmentIndex || r <= segment.stored(last.rowIndex)); r++) {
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
            boolean compactBand = type == BAND
                    && getWidth() / getResources().getDisplayMetrics().density < 200;
            String details = "";
            if (type == BAND) {
                title += " " + number(requested.low) + "–" + number(requested.upperChannel(snapshot.originalChannels())) + " "
                        + getContext().getString(requested.energy ? R.string.spg_kev : R.string.spg_channel);
                if (pending != null) title += " …";
            }
            if (Double.isFinite(min)) {
                String range = String.format(Locale.getDefault(), "%.3g–%.3g", min, max);
                if (compactBand) {
                    details = range + " " + getContext().getString(R.string.spg_cps);
                } else {
                    title += "  " + range;
                    if (type == BAND || type == ALL) title += " " + getContext().getString(R.string.spg_cps);
                }
            } else if (type != BAND || pending == null) title += " —";
            String edit = type == BAND && bandClickListener != null
                    ? getContext().getString(R.string.spg_band_edit) : "";
            if (compactBand && !edit.isEmpty()) details += details.isEmpty() ? edit : " · " + edit;
            float titleSize = (compactBand ? 10 : 12) * getResources().getDisplayMetrics().scaledDensity;
            paint.setTextSize(titleSize);
            float width = paint.measureText(title);
            float editWidth = edit.isEmpty() || compactBand ? 0
                    : paint.measureText(edit) + 12 * getResources().getDisplayMetrics().density;
            float titleWidth = getWidth() - 8 - editWidth;
            if (width > titleWidth && titleWidth > 8)
                paint.setTextSize(titleSize * titleWidth / width);
            canvas.drawText(title, 4, top + paint.getTextSize(), paint);
            float titleLines = 1;
            if (compactBand && !details.isEmpty()) {
                paint.setTextSize(titleSize);
                float detailWidth = paint.measureText(details);
                if (detailWidth > getWidth() - 8 && getWidth() > 8)
                    paint.setTextSize(titleSize * (getWidth() - 8) / detailWidth);
                canvas.drawText(details, 4, top + titleSize * 2, paint);
                titleLines = 2;
            } else if (editWidth > 0) {
                paint.setTextSize(titleSize);
                paint.setColor(0xff68e0ea);
                canvas.drawText(edit, getWidth() - 4 - paint.measureText(edit), top + titleSize, paint);
            }
            paint.setColor(color);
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
                float y = bottom - 4 - Math.max(1, bottom - top - titleSize * titleLines - 8)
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
