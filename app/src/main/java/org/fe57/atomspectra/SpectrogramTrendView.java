package org.fe57.atomspectra;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

import org.fe57.atomspectra.SpectrogramEventSearch.Trend;

/** Rates in the detected band. The horizontal axis uses the actual interval midpoints. */
final class SpectrogramTrendView extends View {
    private static final int CYAN = 0xff68e0ea, GOLD = 0xffffcc66, MUTED = 0xffb5c3c9;
    private final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path curve = new Path(), fill = new Path();
    private final Trend data;
    private final TextView readout;
    private final float density;
    private final double[] edges;
    private final float[] xs, ys;
    private final String[] ticks, levels = new String[5], descriptions;
    private final double low, high;
    private float left, right, top, bottom;
    private int selected;

    SpectrogramTrendView(Context context, Trend data, TextView readout, int point) {
        super(context);
        this.data = data;
        this.readout = readout;
        density = getResources().getDisplayMetrics().density;
        setBackgroundColor(0xff10171a);
        setFocusable(true);
        setClickable(true);
        pen.setTextSize(12 * density);
        int n = data.size;
        xs = new float[n];
        ys = new float[n];
        edges = new double[n + 1];
        ticks = new String[n];
        descriptions = new String[n];
        double min = Double.POSITIVE_INFINITY, max = 0;
        boolean dated = true;
        for (int i = 0; i < n; i++) {
            min = Math.min(min, data.rates[i]);
            max = Math.max(max, data.rates[i]);
            dated &= data.starts[i] > 0 && data.ends[i] > data.starts[i]
                    && (i == 0 || data.ends[i] > data.ends[i - 1]);
        }
        double padding = Math.max(0.0005, (max - min) * .14);
        low = Math.max(0, min - padding);
        high = max + padding;
        int decimals = high - low < .01 ? 4 : high - low < .1 ? 3 : high - low < 10 ? 2 : 1;
        for (int i = 0; i < levels.length; i++)
            levels[i] = String.format(Locale.getDefault(), "%." + decimals + "f", low + (high - low) * i / 4);
        SimpleDateFormat date = new SimpleDateFormat("dd.MM HH:mm", Locale.getDefault());
        SimpleDateFormat tick = new SimpleDateFormat(n > 36 ? "dd.MM HH:mm" : "HH:mm", Locale.getDefault());
        for (int i = 0; i < n; i++) {
            edges[i + 1] = dated ? (data.ends[i] - data.starts[0]) / 3600000.0
                    : edges[i] + data.exposure[i] / 3600;
            String from = dated ? date.format(new Date(data.starts[i])) : elapsed(edges[i]);
            String to = dated ? date.format(new Date(data.ends[i])) : elapsed(edges[i + 1]);
            if (dated && from.regionMatches(0, to, 0, 5)) to = to.substring(6);
            ticks[i] = dated ? tick.format(new Date(data.starts[i] + (data.ends[i] - data.starts[i]) / 2))
                    : elapsed((edges[i] + edges[i + 1]) / 2);
            descriptions[i] = context.getString(R.string.search_graph_value, from + " – " + to,
                    SpectrogramProbe.rate(data.rates[i], true), context.getString(R.string.spg_cps));
        }
        select(point < 0 ? n - 1 : Math.min(n - 1, point));
    }

    private String elapsed(double hours) { return getContext().getString(R.string.search_elapsed, hours); }

    int selected() { return selected; }

    private void select(int point) {
        selected = point;
        readout.setText(descriptions[point]);
        setContentDescription(descriptions[point]);
        invalidate();
    }

    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        left = 0;
        for (String level : levels) left = Math.max(left, pen.measureText(level));
        left += 14 * density;
        right = w - 12 * density;
        top = 14 * density;
        bottom = h - 30 * density;
        curve.reset();
        for (int i = 0; i < data.size; i++) {
            xs[i] = left + (right - left) * (float) ((edges[i] + edges[i + 1]) / (2 * edges[data.size]));
            ys[i] = bottom - (bottom - top) * (float) ((data.rates[i] - low) / (high - low));
            if (i == 0) curve.moveTo(xs[i], ys[i]);
            else curve.lineTo(xs[i], ys[i]);
        }
        fill.set(curve);
        fill.lineTo(xs[data.size - 1], bottom);
        fill.lineTo(xs[0], bottom);
        fill.close();
    }

    @Override protected void onDraw(Canvas canvas) {
        if (bottom <= top || right <= left) return;
        pen.setStyle(Paint.Style.FILL);
        pen.setStrokeWidth(density);
        pen.setTextAlign(Paint.Align.RIGHT);
        for (int i = 0; i <= 4; i += (bottom - top < density * 100 ? 2 : 1)) {
            float y = bottom - (bottom - top) * i / 4;
            pen.setColor(0xff344348);
            canvas.drawLine(left, y, right, y, pen);
            pen.setColor(MUTED);
            canvas.drawText(levels[i], left - 6 * density, y + 4 * density, pen);
        }
        int last = data.size - 1;
        pen.setTextAlign(Paint.Align.LEFT);
        canvas.drawText(ticks[0], left, bottom + 20 * density, pen);
        pen.setTextAlign(Paint.Align.RIGHT);
        canvas.drawText(ticks[last], right, bottom + 20 * density, pen);
        pen.setTextAlign(Paint.Align.CENTER);
        if (right - left > pen.measureText(ticks[last]) * 4)
            canvas.drawText(ticks[last / 2], xs[last / 2], bottom + 20 * density, pen);
        pen.setColor(0x2168e0ea);
        canvas.drawPath(fill, pen);
        pen.setColor(CYAN);
        pen.setStrokeWidth(2 * density);
        pen.setStrokeJoin(Paint.Join.ROUND);
        pen.setStyle(Paint.Style.STROKE);
        canvas.drawPath(curve, pen);
        pen.setStyle(Paint.Style.FILL);
        if (right - left > data.size * 5 * density)
            for (int i = 0; i < data.size; i++) canvas.drawCircle(xs[i], ys[i], density * 2.5f, pen);
        pen.setColor(GOLD);
        pen.setStrokeWidth(density);
        canvas.drawLine(xs[selected], top, xs[selected], bottom, pen);
        canvas.drawCircle(xs[selected], ys[selected], density * 5, pen);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_MOVE:
            case MotionEvent.ACTION_UP:
                int nearest = 0;
                for (int i = 1; i < xs.length; i++)
                    if (Math.abs(event.getX() - xs[i]) < Math.abs(event.getX() - xs[nearest])) nearest = i;
                if (nearest != selected) select(nearest);
                if (event.getActionMasked() == MotionEvent.ACTION_UP) performClick();
                return true;
            default: return super.onTouchEvent(event);
        }
    }

    @Override public boolean performClick() {
        super.performClick();
        return true;
    }

    @Override public boolean onKeyDown(int code, KeyEvent event) {
        if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
            select(Math.min(data.size - 1, Math.max(0, selected + (code == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1))));
            return true;
        }
        return super.onKeyDown(code, event);
    }
}
