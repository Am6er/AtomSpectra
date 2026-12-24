package org.fe57.atomspectra;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;

/** Read-only marker for the visible interval in the whole recording. */
public final class SpectrogramPositionView extends View {
    private final Paint paint = new Paint();
    private float from, to;

    public SpectrogramPositionView(Context context, AttributeSet attrs) {
        super(context, attrs);
        paint.setColor(0xff00bcd4);
    }

    void setRange(long first, long last, long total) {
        int left = leftEdge(), right = rightEdge(left);
        from = (float) first / total;
        to = (float) (last + 1) / total;
        if (left != leftEdge() || right != rightEdge(left)) invalidate();
    }

    // Non-antialiased rectangle. Keep the exact fractions for the next resize.
    private int leftEdge() {
        return Math.min(getWidth() - getHeight(), Math.round(getWidth() * from));
    }

    private int rightEdge(int left) {
        return Math.max(left + getHeight(), Math.round(getWidth() * to));
    }

    @Override protected void onDraw(Canvas canvas) {
        canvas.drawColor(0xff41494a);
        int left = leftEdge();
        canvas.drawRect(left, 0, rightEdge(left), getHeight(), paint);
    }
}
