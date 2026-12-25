package org.fe57.atomspectra;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;

import java.util.ArrayList;

/** Reuse the last pinch projection while the new, already scaled cells fade in.
 * Only bitmap draws are retained. Axes, cursors and hit testing use the new page. */
final class SpectrogramZoomFade {
    private static final int DURATION_MS = 160;
    private static final class Strip {
        Bitmap image;
        final Rect source = new Rect(), target = new Rect();
    }

    private final ArrayList<Strip> strips = new ArrayList<>();
    private final Paint paint = new Paint();
    private final Rect bounds = new Rect();
    private Bitmap reduced;
    private Canvas buffer;
    private int count, limit;
    private long started;
    private boolean capturing;

    void clear() {
        reduced = null;
        reset();
    }

    private void reset() {
        buffer = null;
        for (int i = 0; i < count; i++) strips.get(i).image = null;
        count = 0;
        capturing = false;
        started = 0;
    }

    void capture(int budget, int left, int top, int width, int height) {
        reset();
        bounds.set(left, top, left + width, top + height);
        capturing = true;
        limit = budget;
    }

    void remember(Bitmap bitmap, Rect source, Rect target) {
        if (!capturing) return;
        // If a projection exceeds the tile cache, flatten it once into a
        // bounded preview. Reuse its storage throughout the gesture.
        if (buffer != null) {
            buffer.drawBitmap(bitmap, source, target, null);
            return;
        }
        if (count >= limit) {
            if (reduced == null) reduced = Bitmap.createBitmap(Math.min(512, bounds.width()),
                    Math.min(768, bounds.height()), Bitmap.Config.ARGB_8888);
            reduced.eraseColor(0);
            buffer = new Canvas(reduced);
            buffer.scale(reduced.getWidth() / (float) bounds.width(), reduced.getHeight() / (float) bounds.height());
            buffer.translate(-bounds.left, -bounds.top);
            for (int i = 0; i < count; i++) {
                Strip strip = strips.get(i);
                buffer.drawBitmap(strip.image, strip.source, strip.target, null);
                strip.image = null;
            }
            count = 0;
            buffer.drawBitmap(bitmap, source, target, null);
            return;
        }
        if (count == strips.size()) strips.add(new Strip());
        Strip strip = strips.get(count++);
        strip.image = bitmap;
        strip.source.set(source);
        strip.target.set(target);
    }

    void commit() {
        if (capturing && (count > 0 || buffer != null)) {
            capturing = false;
            started = -1;
        }
    }

    boolean draw(Canvas canvas, long now) {
        // A cancelled gesture or a snap back to the same group has no replacement.
        if (capturing) clear();
        if (started == 0) return false;
        if (started < 0) started = now;
        float progress = (now - started) / (float) DURATION_MS;
        if (progress >= 1) {
            clear();
            return false;
        }
        paint.setAlpha(Math.round(255 * (1 - progress)));
        if (buffer != null) canvas.drawBitmap(reduced, null, bounds, paint);
        for (int i = 0; i < count; i++) {
            Strip strip = strips.get(i);
            canvas.drawBitmap(strip.image, strip.source, strip.target, paint);
        }
        return true;
    }
}
