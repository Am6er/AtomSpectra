package org.fe57.atomspectra;

import android.graphics.Canvas;
import android.graphics.Bitmap;
import android.graphics.Paint;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;

import org.fe57.atomspectra.AtomSpectraSpectrogramView.VirtualRowMeta;
import org.fe57.atomspectra.SpectrogramEventFrame.RateAxis;
import org.fe57.atomspectra.SpectrogramFrame.Rate;

/** Two narrow plots sharing the waterfall's projected row positions, including during pinch. */
final class SpectrogramRatePlot {
    static final int MEAN = 0xff70baff, PEAK = 0xffffa43a;
    private final AtomSpectraSpectrogramView plot;
    private final SpectrogramUIViewState state = SpectrogramUIViewState.instance;
    private final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float d;
    private final String meanTitle, peakTitle;
    private final GestureDetector gestures;
    private final ScaleGestureDetector scale;
    private RateAxis mean = new RateAxis(0, 1), peak = mean;
    private double minMean, maxMean, minPeak, maxPeak;
    private float[] bars = new float[0], curve = bars;
    private Bitmap layer;
    private Canvas surface;
    private int bottom, left;
    int width;
    private boolean captured, right, vertical, moving, multi;

    SpectrogramRatePlot(AtomSpectraSpectrogramView plot) {
        this.plot = plot;
        d = plot.getResources().getDisplayMetrics().density;
        meanTitle = plot.getResources().getString(R.string.spg_rate_mean);
        peakTitle = plot.getResources().getString(R.string.spg_rate_peak);
        gestures = new GestureDetector(plot.getContext(), new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }
            @Override public boolean onSingleTapConfirmed(MotionEvent e) {
                if (width <= 0 || !plot.isAttachedToWindow()) return false;
                boolean peak = e.getX() >= left + width / 2f;
                if (e.getY() >= bottom) plot.editRateAxis(peak);
                else {
                    float x = e.getX() - left - width/2f - 3*d;
                    float span = Math.max(1, width/2f - 6*d);
                    plot.rateTap(e.getY(), peak, axis(true).value((x - 4*d)/span),
                            axis(true).value((x + 4*d)/span));
                }
                return true;
            }
            @Override public boolean onDoubleTap(MotionEvent e) {
                setAxis(e.getX() >= left + width / 2f, null);
                return true;
            }
            @Override public boolean onScroll(MotionEvent a, MotionEvent b, float dx, float dy) {
                if (multi) return true;
                if (!moving) vertical = Math.abs(dy) > Math.abs(dx);
                moving = true;
                if (vertical) plot.scrollRates(Math.round(dy));
                else setAxis(right, axis(right).transform(1, .5, dx * 2 / width));
                return true;
            }
        });
        gestures.setIsLongpressEnabled(false);
        scale = new ScaleGestureDetector(plot.getContext(), new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector g) {
                double focus = (g.getFocusX() - left) * 2 / width - (right ? 1 : 0);
                setAxis(right, axis(right).transform(g.getScaleFactor(), Math.max(0, Math.min(1, focus)), 0));
                return true;
            }
        });
        scale.setQuickScaleEnabled(false);
    }

    boolean contains(float x, float y) {
        return width > 0 && x >= plot.getWidth() - width && y < plot.getHeight() - 24 * d;
    }

    boolean touch(MotionEvent e) {
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            captured = contains(e.getX(), e.getY());
            if (!captured) return false;
            right = e.getX() >= left + width / 2f;
            moving = multi = false;
            plot.stopMotion();
        }
        if (!captured || width <= 0) return false;
        if (e.getPointerCount() > 1) multi = true;
        gestures.onTouchEvent(e);
        scale.onTouchEvent(e);
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) captured = false;
        return true;
    }

    RateAxis axis(boolean maxima) {
        return maxima ? state.peakAxis == null ? peak : state.peakAxis
                : state.meanAxis == null ? mean : state.meanAxis;
    }

    void setAxis(boolean maxima, RateAxis axis) {
        if (maxima) state.peakAxis = axis;
        else state.meanAxis = axis;
        plot.invalidate();
    }

    static Rate at(SpectrogramFrame frame, VirtualRowMeta meta) {
        return meta.segmentIndex < 0 ? null : frame.traces.get(meta.segmentIndex).get(meta.segmentRowBinIndex);
    }

    void draw(Canvas c, SpectrogramFrame frame, VirtualRowMeta[] rows, int from, int to,
              int top, int height, float offset, float step, int footer) {
        left = plot.getWidth() - width;
        bottom = top + height;
        double a = Double.MAX_VALUE, b = 0, m = Double.MAX_VALUE, n = 0;
        for (int i = from; i < to; i++) {
            Rate r = at(frame, rows[i]);
            if (r == null || r.peak < 0) continue;
            a = Math.min(a, r.mean);
            b = Math.max(b, r.mean);
            m = Math.min(m, r.mean);
            n = Math.max(n, r.peak);
        }
        if (a == Double.MAX_VALUE) return;
        if (a != minMean || b != maxMean) mean = new RateAxis(minMean = a, maxMean = b);
        if (m != minPeak || n != maxPeak) peak = new RateAxis(minPeak = m, maxPeak = n);
        RateAxis avg = axis(false), max = axis(true);
        if (bars.length < 4 * (to - from)) {
            bars = new float[4 * (to - from + 128)];
            curve = new float[bars.length];
        }
        float half = width / 2f, extent = half - 6*d;
        pen.setTextAlign(Paint.Align.CENTER);
        pen.setTextSize(Math.min(10*d, half*.23f));
        pen.setColor(MEAN);
        c.drawText(meanTitle, left + half/2, top - 2*d, pen);
        pen.setColor(PEAK);
        c.drawText(peakTitle, left + 1.5f*half, top - 2*d, pen);
        int knots = 0, count = 0;
        float px = 0, py = 0;
        boolean connect = false;
        for (int i = from; i < to; i++) {
            Rate r = at(frame, rows[i]);
            if (r == null || r.peak < 0) { connect = false; continue; }
            float mid = top + (i + .5f) * step - offset;
            float x = left + 3*d + extent * (float)Math.max(-5, Math.min(6, (r.mean-avg.low)/(avg.high-avg.low)));
            boolean join = connect && !r.gap;
            curve[knots++] = join ? px : x;
            curve[knots++] = join ? py : mid - step / 2;
            curve[knots++] = px = x;
            curve[knots++] = py = mid;
            connect = true;
            if (r.peak < max.low || r.mean > max.high) continue;
            float base = left + half + 3*d;
            float end = base + extent * max.fraction(r.peak);
            bars[count++] = Math.min(end - d, base + extent * max.fraction(r.mean));
            bars[count++] = mid;
            bars[count++] = end;
            bars[count++] = mid;
        }
        // A narrow opaque strip avoids sending hundreds of tiny, overlapping strokes
        // through the GPU at each zoom step. Reuse its backing store during gestures.
        boolean buffer = c.isHardwareAccelerated() && width * (long)height <= 512 * 1024;
        if (buffer && (layer == null || layer.getWidth() != width || layer.getHeight() != height)) {
            layer = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            layer.setHasAlpha(false);
            surface = new Canvas(layer);
        }
        Canvas lines = buffer ? surface : c;
        lines.save();
        if (buffer) {
            lines.drawColor(0xff000000);
            lines.translate(-left, -top);
        }
        lines.clipRect(left, top, plot.getWidth(), bottom);
        pen.setColor(0xff303030);
        pen.setStrokeWidth(1);
        lines.drawLine(left+half, top, left+half, bottom, pen);
        pen.setColor(PEAK);
        pen.setAntiAlias(false);
        pen.setStrokeWidth(Math.max(1, Math.min(step, d)));
        lines.drawLines(bars, 0, count, pen);
        lines.clipRect(left, top, left+half, bottom);
        pen.setAntiAlias(true);
        pen.setColor(MEAN);
        pen.setStrokeWidth(1.2f*d);
        lines.drawLines(curve, 0, knots, pen);
        lines.restore();
        if (buffer) c.drawBitmap(layer, left, top, null);
        labels(c, left, half, avg, MEAN, footer, state.meanAxis != null);
        labels(c, left+half, half, max, PEAK, footer, state.peakAxis != null);
    }

    private void labels(Canvas c, float x, float w, RateAxis axis, int color, int h, boolean fixed) {
        pen.setTextAlign(Paint.Align.CENTER);
        pen.setColor(color);
        pen.setUnderlineText(fixed);
        pen.setTextSize(Math.min(11*d, h*.44f));
        float span = Math.max(pen.measureText(axis.left), pen.measureText(axis.right));
        if (span > w - 2*d) pen.setTextSize(pen.getTextSize()*(w-2*d)/span);
        c.drawText(axis.left, x+w/2, bottom + h*.42f, pen);
        c.drawText(axis.right, x+w/2, bottom + h*.89f, pen);
        pen.setUnderlineText(false);
    }
}
