package org.fe57.atomspectra;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Overview in file order. The viewport and both selections use original, unbinned rows. */
public final class SpectrogramPositionView extends View {
    private static final int COLUMNS = 1024;
    static final class Trace {
        final float[] peak = new float[COLUMNS];
        final double[] counts = new double[COLUMNS], seconds = new double[COLUMNS];
        final long total;
        long start, end;
        float min = Float.MAX_VALUE, max;
        Trace(long total) { this.total = total; }

        void add(long offset, SpectrogramOverview.Block block) {
            if (offset + block.first == 0) start = block.startTime;
            end = block.endTime;
            double x0 = (offset + block.first) * (double) COLUMNS / total;
            double x1 = (offset + block.stop) * (double) COLUMNS / total;
            int left = (int)x0;
            int right = (int) Math.ceil((offset + block.stop) * (double) COLUMNS / total);
            float avg = (float) block.mean(), high = (float) block.max;
            min = Math.min(min, avg);
            max = Math.max(max, high);
            for (int i = left; i < Math.min(right, COLUMNS); i++) {
                double fraction = (Math.min(i+1, x1) - Math.max(i, x0)) / (x1-x0);
                counts[i] += fraction * block.total;
                seconds[i] += fraction * block.duration;
                peak[i] = Math.max(peak[i], high);
            }
        }
    }

    interface Seek { void go(long left); }
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float dp;
    private final int slop;
    private Trace trace;
    private Bitmap overview;
    private String start = "", end = "";
    private SpectrogramArchive source;
    private CancellationToken pending;
    private long first, last, total, fg = -1, fgEnd, bg = -1, bgEnd;
    private long anchor, target;
    private float down;
    private boolean tracking, dragging, awaiting;
    private long requestedLeft;

    void waitForSeek(boolean loading) {
        awaiting = loading;
        if (loading) requestedLeft = target;
        invalidate();
    }
    private Seek seek;
    private final Runnable retry = () -> bind(source);

    public SpectrogramPositionView(Context context, AttributeSet attrs) {
        super(context, attrs);
        dp = getResources().getDisplayMetrics().density;
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        paint.setTextSize(11 * dp);
    }

    void onSeek(Seek listener) { seek = listener; }

    void bind(SpectrogramArchive archive) {
        if (archive != source) {
            close();
            source = archive;
            trace = null;
            start = end = "";
            invalidate();
        }
        if (source == null || source.total <= 0 || pending != null
                || trace != null && trace.total == source.total) return;
        if (trace != null && source.live) {
            if (!scheduled) {
                scheduled = true;
                postDelayed(retryLive, 1800);
            }
        } else load(archive);
    }

    private boolean scheduled;
    private final Runnable retryLive = () -> {
        scheduled = false;
        if (source != null && pending == null) load(source);
    };

    private void load(SpectrogramArchive archive) {
        Trace next = new Trace(archive.total);
        CancellationToken token = pending = new CancellationToken();
        Context app = getContext().getApplicationContext();
        SpectrogramOverview.worker.execute(() -> {
            try {
                if (archive.progress >= 0) archive.awaitVerified(token);
                for (SpectrogramArchive.Part part : archive.snapshot()) {
                    token.check();
                    long count = Math.min(next.total - part.first, part.count);
                    if (count > 0) SpectrogramOverview.read(app, part, count, token, b -> next.add(part.first, b));
                }
                post(() -> {
                    if (token != pending) return;
                    pending = null;
                    trace = next;
                    overview = null;
                    SimpleDateFormat day = new SimpleDateFormat("yyyyMMdd", Locale.US);
                    boolean multi = !day.format(new Date(next.start)).equals(day.format(new Date(next.end)));
                    SimpleDateFormat fmt = new SimpleDateFormat(multi ? "dd.MM HH:mm" :
                            next.end - next.start < 60000 ? "HH:mm:ss" : "HH:mm", Locale.getDefault());
                    start = next.start == 0 ? "" : fmt.format(new Date(next.start));
                    end = next.end == 0 ? "" : fmt.format(new Date(next.end));
                    invalidate();
                    bind(archive);
                });
            } catch (IOException | RuntimeException e) {
                if (token.isCancelled()) return;
                post(() -> {
                    if (pending != token) return;
                    pending = null;
                    if (archive.live) postDelayed(retry, 2000);
                    else AtomSpectraLog.error(app, LogTag.SPECTROGRAM_ACT, "Cannot read timeline", e);
                });
            }
        });
    }

    void close() {
        tracking = dragging = awaiting = false;
        if (pending != null) pending.cancel();
        pending = null;
        source = null;
        overview = null;
        scheduled = false;
        removeCallbacks(retryLive);
        removeCallbacks(retry);
    }

    void setRange(long first, long last, long total) {
        if (this.first == first && this.last == last && this.total == total) return;
        this.first = first;
        this.last = last;
        this.total = total;
        invalidate();
    }

    void selections(long fg, long fgEnd, long bg, long bgEnd) {
        if (this.fg == fg && this.fgEnd == fgEnd && this.bg == bg && this.bgEnd == bgEnd) return;
        this.fg = fg;
        this.fgEnd = fgEnd;
        this.bg = bg;
        this.bgEnd = bgEnd;
        invalidate();
    }

    @Override public boolean performClick() {
        return total > 0 && super.performClick();
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (total < 1 || getWidth() == 0) {
            tracking = dragging = false;
            return false;
        }
        // A seek belongs to one continuous single-finger gesture on the same recording.
        // After a second contact, index zero can move to another finger without a drag.
        int action = event.getActionMasked();
        if (event.getPointerCount() > 1 || action == MotionEvent.ACTION_CANCEL) {
            tracking = dragging = false;
            invalidate();
            return true;
        }
        if (!tracking && action != MotionEvent.ACTION_DOWN) return true;
        switch (action) {
            case MotionEvent.ACTION_DOWN:
                tracking = true;
                down = event.getX();
                target = anchor = awaiting ? requestedLeft : first;
                dragging = false;
                break;
            case MotionEvent.ACTION_MOVE:
            case MotionEvent.ACTION_UP:
                boolean released = action == MotionEvent.ACTION_UP;
                if (released) tracking = false;
                if (!dragging && Math.abs(event.getX() - down) < slop) {
                    if (released) return performClick();
                    break;
                }
                // The last part of the drag can arrive only with UP.
                dragging = !released;
                target = Math.max(0, Math.min(total - (last - first + 1),
                        anchor + Math.round((event.getX() - down) * (double) total / getWidth())));
                if (released && seek != null && target != anchor) seek.go(target);
                invalidate();
                break;
        }
        return true;
    }

    private float x(long row) { return (float) (row * (double) getWidth() / total); }

    private void mark(Canvas canvas, long a, long b, float y, int color) {
        if (a < 0 || b < a) return;
        paint.setColor(color);
        canvas.drawRect(Math.min(getWidth() - 2*dp, x(a)), y, Math.max(x(a)+2*dp, x(b+1)), y+3*dp, paint);
    }

    // The trace is immutable until a new overview is published. Only the viewport
    // and selection markers move during a drag.
    private void drawOverview(Canvas canvas, float top, float base) {
        float w = getWidth();
        int h = (int)Math.ceil(base);
        if (w <= 0 || h <= 0) return;
        if (trace == null) {
            paint.setColor(0xff0a1116);
            canvas.drawRect(0, top, w, base, paint);
            return;
        }
        if (overview == null || overview.getWidth() != w || overview.getHeight() != h) {
            overview = Bitmap.createBitmap(getWidth(), h, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(overview);
            paint.setColor(0xff0a1116);
            c.drawRect(0, top, w, base, paint);
            float scale = (base - top - 3*dp) / Math.max(.001f, trace.max - trace.min);
            for (int i=0; i<w; i++) {
                int a = (int) (i * COLUMNS / w), b = Math.min(COLUMNS, (int) Math.ceil((i+1)*COLUMNS/w));
                float peak = 0;
                double pulses = 0, duration = 0;
                for (int j=a; j<b; j++) {
                    double weight = Math.min(j+1,(i+1)*COLUMNS/w) - Math.max(j,i*COLUMNS/w);
                    pulses += trace.counts[j]*weight;
                    duration += trace.seconds[j]*weight;
                    peak = Math.max(peak, trace.peak[j]);
                }
                float mean = duration > 0 ? (float)(pulses/duration) : 0;
                float y = base - 2*dp - (mean - trace.min)*scale;
                paint.setColor(0xff4296b1);
                c.drawRect(i,y,i+1,base,paint);
                paint.setColor(0xff8de4ef);
                c.drawRect(i, Math.min(y-dp,base-2*dp-(peak-trace.min)*scale),i+1,y,paint);
            }
        }
        canvas.drawBitmap(overview, 0, 0, null);
    }

    @Override protected void onDraw(Canvas c) {
        if (total < 1) return;
        float w = getWidth(), top = 4*dp, base = getHeight() - 23*dp;
        paint.setStyle(Paint.Style.FILL);
        drawOverview(c, top, base);
        long left = dragging ? target : awaiting ? requestedLeft : first;
        float l = Math.min(w-3*dp, x(left)), r = Math.max(l+3*dp,x(left + last-first+1));
        paint.setColor(0x66000000);
        c.drawRect(0,top,l,base,paint);
        c.drawRect(r,top,w,base,paint);
        mark(c,fg,fgEnd,base+2*dp,0xffffcc66);
        mark(c,bg,bgEnd,base+6*dp,0xff70baff);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.5f*dp);
        paint.setColor(0xfff8fbff);
        c.drawRect(l+.75f*dp,top+.75f*dp,r-.75f*dp,base,paint);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xffc5d0d5);
        float y = getHeight()-2.5f*dp;
        c.drawText(start,0,y,paint);
        c.drawText(end,w-paint.measureText(end),y,paint);
    }
}
