package org.fe57.atomspectra;

import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.ViewConfiguration;

import org.fe57.atomspectra.AtomSpectraSpectrogramView.VirtualRowMeta;
import org.fe57.atomspectra.SpectrogramEventFrame.RateAxis;
import org.fe57.atomspectra.SpectrogramFrame.Rate;

import static org.fe57.atomspectra.SpectrogramChartsView.*;

/** Right-hand lanes use the waterfall's projected rows, including during pinch. */
final class SpectrogramRatePlot {
    private final AtomSpectraSpectrogramView plot;
    private final SpectrogramUIViewState state = SpectrogramUIViewState.instance;
    final SpectrogramChartsView charts;
    private final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path line = new Path(), fill = new Path();
    private final RectF strokeBounds = new RectF();
    private final StrokeStrip[] strips = new StrokeStrip[2];
    private final DashPathEffect dash;
    private final float d;
    private final String[] titles, units;
    private final int[] lanes = new int[2];
    private int count, bottom, top, left, slop;
    private float laneWidth, grip, fraction, down, start, downY;
    private String preference;
    int width;
    private boolean resizing, footer, moved, ignoreUntilDown;
    private long previousTap;
    private Runnable choose, band;
    private double[] values = new double[0];
    private final double[] autoLow = {0, 0}, autoHigh = {1, 1};
    private long probeRow = -1;
    private Runnable dismiss;
    private int probeColumn = -1;

    boolean matches(long row, int column) {
        return row == probeRow && column == probeColumn;
    }

    boolean inspecting() { return probeColumn >= 0; }

    interface Refresh { void show(AtomSpectraSpectrogramView.SelectionBound row); }
    private Refresh refresh;

    void refreshCell() {
        if (refresh == null) return;
        AtomSpectraSpectrogramView.SelectionBound row = plot.getSnapshot().atRow(probeRow);
        if (row == null || plot.probeY(probeRow) < 0) clearPoint();
        else refresh.show(row);
    }

    void markCell(AtomSpectraSpectrogramView.SelectionBound row, int column, Refresh refresh, Runnable onDismiss) {
        mark(row, onDismiss);
        probeColumn = column;
        this.refresh = refresh;
    }
    private String stamp;
    private final String[] samples = new String[2];
    private final Runnable clear = this::clearPoint;

    SpectrogramRatePlot(AtomSpectraSpectrogramView plot) {
        this.plot = plot;
        charts = new SpectrogramChartsView(plot);
        d = plot.getResources().getDisplayMetrics().density;
        dash = new DashPathEffect(new float[]{3*d,3*d},0);
        titles = plot.getResources().getStringArray(R.array.side_keys);
        units = plot.getResources().getStringArray(R.array.side_units);
        slop = ViewConfiguration.get(plot.getContext()).getScaledTouchSlop();
        preference = plot.getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE
                ? "spg-split-wide" : "spg-split";
        fraction = PrefHelper.getASSharedPreferences(plot.getContext()).getFloat(preference, 1f/3);
    }

    void bind(Runnable choose, Runnable band) {
        this.choose = choose;
        this.band = band;
        androidx.core.view.ViewCompat.addAccessibilityAction(plot,
                plot.getContext().getString(R.string.side_title), (v, args) -> { choose.run(); return true; });
    }

    private float clamp(float value) {
        return Math.min(.51f, Math.max((count == 2 ? 96 : 62)*d / plot.getWidth(), value));
    }

    int measure(int mask) {
        count = 0;
        for (int type : ORDER) if ((mask & (1 << type)) != 0 && count < 2) lanes[count++] = type;
        if (count == 0) return width = 0;
        int span = Math.round(plot.getWidth() * clamp(fraction));
        left = plot.getWidth() - span;
        laneWidth = (float) span / count;
        grip = left - 3.5f*d;
        return width = span + Math.round(7*d);
    }

    void resetWidth() {
        fraction = 1f/3;
        PrefHelper.getASSharedPreferences(plot.getContext()).edit().remove(preference).apply();
        plot.chartsChanged();
    }

    boolean resizing() { return resizing; }

    boolean contains(float x, float y) {
        return width > 0 && x >= grip - 11*d;
    }

    // Only the divider and the footer consume gestures. The plot pans and zooms both lanes.
    boolean touch(MotionEvent e) {
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            ignoreUntilDown = false;
            clearPoint();
            down = e.getX();
            downY = e.getY();
            resizing = contains(down, downY) && down <= grip + 11*d;
            footer = !resizing && width > 0 && down >= left && downY >= bottom;
            if (!resizing && !footer) return false;
            moved = false;
            start = clamp(fraction);
            plot.stopMotion();
        }
        if (ignoreUntilDown) return true;
        if (!resizing && !footer) return false;
        float dx = e.getX() - down;
        moved |= Math.hypot(dx, e.getY()-downY) >= slop;
        if (action == MotionEvent.ACTION_CANCEL || e.getPointerCount() > 1) {
            // A replacement pointer must not resize the divider or tap the footer.
            ignoreUntilDown = true;
            previousTap = 0;
            if (resizing) { fraction = start; plot.chartsChanged(); }
            resizing = footer = false;
        } else if (resizing && (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP)) {
            if (moved) {
                fraction = clamp(start - dx / Math.max(1, plot.getWidth()));
                previousTap = 0;
                plot.chartsChanged();
            } else if (action == MotionEvent.ACTION_UP) {
                if (previousTap > 0 && e.getEventTime() - previousTap < ViewConfiguration.getDoubleTapTimeout()) {
                    previousTap = 0;
                    resetWidth();
                } else previousTap = e.getEventTime();
            }
            if (action == MotionEvent.ACTION_UP) {
                resizing = false;
                if (moved) PrefHelper.getASSharedPreferences(plot.getContext()).edit()
                        .putFloat(preference, fraction).apply();
            }
        } else if (footer && action == MotionEvent.ACTION_UP) {
            footer = false;
            if (!moved && count > 0 && choose != null) {
                int type = typeAt(down);
                boolean hold = e.getEventTime() - e.getDownTime() >= ViewConfiguration.getLongPressTimeout();
                if (hold && (type == ALL || type == PEAK)) plot.editRateAxis(type == PEAK);
                else if (hold && type == BAND) band.run();
                else choose.run();
            }
        }
        return true;
    }

    private int typeAt(float x) {
        return lanes[Math.max(0, Math.min(count-1, (int)((x-left)/laneWidth)))];
    }

    void clearPoint() {
        if (probeRow < 0) return;
        plot.removeCallbacks(clear);
        probeRow = -1;
        probeColumn = -1;
        refresh = null;
        if (dismiss != null) dismiss.run();
        dismiss = null;
        plot.invalidate();
    }

    void mark(AtomSpectraSpectrogramView.SelectionBound row, Runnable onDismiss) {
        clearPoint();
        probeRow = plot.getSnapshot().globalRow(row);
        dismiss = onDismiss;
        if (onDismiss == null) plot.postDelayed(clear, 4000);
        plot.invalidate();
    }

    void checkPoint() {
        if (probeRow >= 0 && plot.probeY(probeRow) < 0) clearPoint();
    }

    void inspect(float x, float y, boolean hold, SpectrogramFrame frame, VirtualRowMeta meta,
                 AtomSpectraSpectrogramView.SelectionBound row, long time) {
        if (count == 0 || meta.segmentIndex < 0) return;
        int type = typeAt(x);
        if (hold && (type == ALL || type == PEAK)) {
            plot.rateTap(y, type == PEAK, 0, Double.MAX_VALUE);
            return;
        }
        mark(row, null);
        stamp = time > 0 ? android.text.format.DateFormat.format("HH:mm:ss", time).toString() : "—";
        for (int i=0; i<count; i++) {
            double v = charts.value(lanes[i], frame, meta);
            samples[i] = (Double.isFinite(v) ? new java.text.DecimalFormat("0.###").format(v) : "—")
                    + " " + units[lanes[i]];
        }
    }

    RateAxis axis(boolean maxima) {
        RateAxis fixed = maxima ? state.peakAxis : state.meanAxis;
        if (fixed != null) return fixed;
        int i = maxima ? 1 : 0;
        // A flat trace still needs distinct limits in the manual range editor.
        return autoHigh[i] > autoLow[i] ? RateAxis.fixed(autoLow[i], autoHigh[i])
                : new RateAxis(autoLow[i], autoHigh[i]);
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
        this.top = top;
        bottom = top + height;
        if (values.length < to-from) values = new double[to-from+32];
        pen.setStyle(Paint.Style.FILL);
        pen.setColor(0xff0c1318);
        c.drawRect(left, top, plot.getWidth(), bottom, pen);
        pen.setColor(0xff121b20);
        c.drawRect(left, bottom, plot.getWidth(), bottom+footer, pen);
        for (int j=0; j<count; j++) {
            int type = lanes[j];
            float a = left + j*laneWidth, mid = a + laneWidth/2;
            pen.setStrokeWidth(d);
            pen.setColor(0xff202d35);
            c.drawLine(mid, top, mid, bottom, pen);
            pen.setColor(0xff46525b);
            c.drawLine(a, top, a, bottom+footer, pen);
            c.drawLine(a, bottom, a+laneWidth, bottom, pen);
            pen.setTextAlign(Paint.Align.CENTER);
            pen.setColor(COLORS[type]);
            pen.setTextSize(12*d);
            pen.setUnderlineText(type == ALL && state.meanAxis != null || type == PEAK && state.peakAxis != null);
            c.drawText(titles[type], mid, bottom + footer*.38f, pen);
            pen.setUnderlineText(false);
            pen.setColor(0xffc2cdd2);
            pen.setTextSize(Math.min(10.5f*d, laneWidth*.21f));
            float unitWidth = pen.measureText(units[type]);
            if (unitWidth > laneWidth - 4*d)
                pen.setTextSize(pen.getTextSize() * (laneWidth - 4*d) / unitWidth);
            c.drawText(units[type], mid, bottom + footer*.87f, pen);
            double low = Double.POSITIVE_INFINITY;
            double high = Double.NEGATIVE_INFINITY;
            for (int i=from; i<to; i++) {
                double value = values[i-from] = charts.value(type, frame, rows[i]);
                if (!Double.isFinite(value)) continue;
                low = Math.min(low, value);
                high = Math.max(high, value);
            }
            if (!Double.isFinite(high)) {
                c.drawText("—", mid, top+height/2f, pen);
                continue;
            }
            if (state.chartsFromZero) {
                low = Math.min(0, low);
                high = Math.max(0, high);
                // The same relative headroom keeps proportional rates aligned in every unit.
                if (isRate(type)) high = high > 0 ? high * 1.06 : 1;
            }
            if (type == ALL || type == PEAK) {
                int index = type == PEAK ? 1 : 0;
                autoLow[index] = low;
                autoHigh[index] = high;
                RateAxis fixed = type == PEAK ? state.peakAxis : state.meanAxis;
                if (fixed != null) {
                    low = fixed.low;
                    high = fixed.high;
                }
            }
            line.rewind();
            fill.rewind();
            float lastY = 0, lastX = 0;
            int previous = -1;
            for (int i=from; i<=to; i++) {
                double v = i == to ? Double.NaN : values[i-from];
                boolean valid = Double.isFinite(v);
                float y = top + plot.timeY(i + .5f) - offset;
                if (previous >= 0 && (!valid || rows[i].segmentIndex != previous || at(frame,rows[i]).gap)) {
                    line.lineTo(lastX, lastY+step/2);
                    fill.lineTo(lastX, lastY+step/2);
                    fill.lineTo(a, lastY+step/2);
                    fill.close();
                    previous = -1;
                }
                if (!valid) continue;
                float norm = (float) fraction(type, v, low, high, state.scale);
                float x = a + 3*d + (laneWidth-7*d) * Math.max(-1, Math.min(2, norm));
                if (previous < 0) {
                    line.moveTo(x, y-step/2);
                    fill.moveTo(a, y-step/2);
                    fill.lineTo(x, y-step/2);
                }
                line.lineTo(x,y);
                fill.lineTo(x,y);
                previous = rows[i].segmentIndex;
                lastX = x;
                lastY = y;
            }
            c.save();
            c.clipRect(a, top, a+laneWidth, bottom);
            pen.setColor(COLORS[type]);
            pen.setAlpha(36);
            c.drawPath(fill, pen);
            pen.setAlpha(255);
            pen.setStyle(Paint.Style.STROKE);
            pen.setStrokeWidth(1.35f*d);
            pen.setStrokeJoin(Paint.Join.ROUND);
            drawStroke(c, j, height, step, to - from);
            pen.setStyle(Paint.Style.FILL);
            c.restore();
        }
        pen.setColor(0xff263137);
        c.drawRect(plot.getWidth()-width, top, left, bottom+footer, pen);
        float y = top + height/2f;
        pen.setColor(0xff101619);
        c.drawRoundRect(grip-6*d,y-21*d,grip+6*d,y+21*d,5*d,5*d,pen);
        pen.setColor(0xff30424a);
        c.drawRoundRect(grip-5*d,y-20*d,grip+5*d,y+20*d,4*d,4*d,pen);
        pen.setColor(0xffcee0e6);
        for (int k=-2; k<=2; k++) c.drawCircle(grip,y+k*8*d,1.4f*d,pen);
    }

    void guide(Canvas c, float y, int color) {
        if (width <= 0 || y < top || y > bottom) return;
        pen.setColor(color);
        pen.setStrokeWidth(d);
        if (color != 0) pen.setPathEffect(dash);
        else pen.setColor(0x352f5967);
        c.drawLine(left,y,plot.getWidth(),y,pen);
        pen.setPathEffect(null);
    }

    // A dense, almost vertical path can be much more expensive to stroke on
    // the GPU than the entire heatmap. Rasterize only its narrow footprint
    // during compression. Keep the original subpaths, joins and antialiasing.
    private void drawStroke(Canvas canvas, int lane, int height, float step, int rows) {
        if (step < plot.linePixels() && rows >= 64 && canvas.isHardwareAccelerated()
                && height > 0 && height <= 4096 && SpectrogramMemory.profile() != 2) {
            line.computeBounds(strokeBounds, true);
            float margin = pen.getStrokeWidth() / 2 + 1;
            int x = (int) Math.floor(strokeBounds.left - margin);
            if (strokeBounds.right + margin <= x + StrokeStrip.WIDTH) {
                // Both bitmaps can be referenced by the same hardware display list.
                StrokeStrip strip = strips[lane];
                if (strip == null || strip.bitmap.getHeight() < height)
                    strips[lane] = strip = new StrokeStrip(height);
                strip.bitmap.eraseColor(0);
                strip.canvas.save();
                strip.canvas.translate(-x, -top);
                strip.canvas.drawPath(line, pen);
                strip.canvas.restore();
                canvas.drawBitmap(strip.bitmap, x, top, null);
                return;
            }
        }
        canvas.drawPath(line, pen);
    }

    private static final class StrokeStrip {
        static final int WIDTH = 64;
        final Bitmap bitmap;
        final Canvas canvas;

        StrokeStrip(int height) {
            bitmap = Bitmap.createBitmap(WIDTH, height, Bitmap.Config.ARGB_8888);
            bitmap.setDensity(Bitmap.DENSITY_NONE);
            canvas = new Canvas(bitmap);
        }
    }

    void drawProbe(Canvas c) {
        if (probeRow < 0) return;
        float probeY = plot.probeY(probeRow);
        if (probeY < 0) return;
        pen.setColor(0xb0000000);
        pen.setStrokeWidth(2.5f*d);
        c.drawLine(plot.plotLeft(),probeY,plot.getWidth(),probeY,pen);
        pen.setColor(0xefffffff);
        pen.setStrokeWidth(d);
        c.drawLine(plot.plotLeft(),probeY,plot.getWidth(),probeY,pen);
        if (probeColumn >= 0) plot.drawProbeColumn(c, pen, probeColumn, probeY);
        if (dismiss != null || width == 0) return;
        float y = probeY > (bottom+top)/2f ? top+6*d : bottom-36*d;
        pen.setTextSize(12*d);
        float size = pen.measureText(stamp) + 18*d;
        for (int i=0;i<count;i++) size += pen.measureText(samples[i]) + 12*d;
        float factor = Math.min(1, (plot.getWidth()-8*d)/size);
        c.save();
        c.translate((plot.getWidth()-size*factor)/2,y);
        c.scale(factor,factor);
        pen.setColor(0xf020272a);
        c.drawRect(0,0,size,30*d,pen);
        pen.setColor(0xffffffff);
        pen.setTextAlign(Paint.Align.LEFT);
        float x = 9*d;
        c.drawText(stamp,x,20*d,pen);
        x += pen.measureText(stamp);
        for (int i=0;i<count;i++) {
            pen.setColor(COLORS[lanes[i]]);
            c.drawText(samples[i], x+12*d,20*d,pen);
            x += pen.measureText(samples[i]) + 12*d;
        }
        c.restore();
    }
}
