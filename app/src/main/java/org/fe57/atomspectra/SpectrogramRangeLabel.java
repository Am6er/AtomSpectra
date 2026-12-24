package org.fe57.atomspectra;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.View;

/** Fixed-size jump button. Scrolling must not remeasure the plot or wrap a row number. */
public final class SpectrogramRangeLabel extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float size;
    private String range = "", total = "";

    public SpectrogramRangeLabel(Context context, AttributeSet attrs) {
        super(context, attrs);
        paint.setTextAlign(Paint.Align.CENTER);
        size = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 14,
                getResources().getDisplayMetrics());
    }

    void show(String text) {
        int split = text.indexOf('\n');
        String top = split < 0 ? text : text.substring(0, split);
        String bottom = split < 0 ? "" : text.substring(split + 1);
        if (range.equals(top) && total.equals(bottom)) return;
        range = top;
        total = bottom;
        setContentDescription(getResources().getString(R.string.spg_ui_jump) + ". " + text);
        invalidate();
    }

    @Override public CharSequence getAccessibilityClassName() {
        return android.widget.Button.class.getName();
    }

    @Override protected void onDraw(Canvas canvas) {
        float mid = getHeight() / 2f;
        if (total.isEmpty()) {
            line(canvas, range, mid, size, 0xffffffff);
        } else {
            line(canvas, range, mid * .62f, size, 0xffffffff);
            line(canvas, total, mid * 1.4f, size * .88f, 0xffb9dddd);
        }
    }

    private void line(Canvas canvas, String text, float center, float em, int color) {
        int available = getWidth() - getPaddingLeft() - getPaddingRight();
        if (available <= 0) return;
        paint.setTextSize(Math.min(em, getHeight() * .33f));
        float width = paint.measureText(text);
        if (width > available) paint.setTextSize(paint.getTextSize() * available / width);
        paint.setColor(color);
        canvas.drawText(text, getWidth() / 2f, center - (paint.ascent() + paint.descent()) / 2, paint);
    }
}
