package org.fe57.atomspectra;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;

/** The overview uses row coordinates throughout; tapping a band returns to its exact peak. */
final class SpectrogramOverviewDialog {
    private final CancellationToken token = new CancellationToken();
    private final Activity activity;
    private final SpectrogramArchive archive;
    private final SpectrogramNavigator navigator;
    private final long total;
    private AlertDialog dialog;
    private TextView status;

    SpectrogramOverviewDialog(Activity a, SpectrogramArchive archive, SpectrogramNavigator navigator) {
        this.activity = a;
        this.archive = archive;
        this.navigator = navigator;
        total = archive.total;
    }

    static final class Line {
        long counts, row, endTime;
        double seconds, max;
        final float[] peaks = new float[256];
        boolean gap;
        double[] calibration;
        int channels;

        double mean() { return seconds == 0 ? 0 : counts / seconds; }

        void merge(SpectrogramOverview.Block block, long offset) {
            boolean compatible = channels == 0 || (channels == block.channels && Arrays.equals(calibration, block.calibration));
            if (!compatible || (endTime != 0 && block.startTime > endTime + block.startToleranceMillis) || block.gap) gap = true;
            if (block.max > max || channels == 0) {
                max = block.max;
                row = offset + block.peakRow;
                if (!compatible) {
                    Arrays.fill(peaks, 0);
                    compatible = true;
                }
            }
            endTime = block.endTime;
            counts += block.total;
            seconds += block.duration;
            if (!compatible) return;
            channels = block.channels;
            calibration = block.calibration;
            for (int i = 0; i < peaks.length; i++) peaks[i] = Math.max(peaks[i], block.peaks[i]);
        }
    }

    void show() {
        LinearLayout layout = new LinearLayout(activity);
        layout.setOrientation(LinearLayout.VERTICAL);
        int padding = (int) (activity.getResources().getDisplayMetrics().density * 16);
        layout.setPadding(padding, 0, padding, 0);
        status = new TextView(activity);
        status.setText(activity.getString(R.string.spg_overview_progress, 0));
        layout.addView(status);
        Chart chart = new Chart(activity);
        int height = activity.getResources().getDisplayMetrics().heightPixels * 45 / 100;
        layout.addView(chart, new LinearLayout.LayoutParams(-1, height));
        TextView hint = new TextView(activity);
        hint.setText(R.string.spg_overview_hint);
        layout.addView(hint);
        dialog = new AlertDialog.Builder(activity).setTitle(R.string.spg_overview).setView(layout)
                .setNegativeButton(android.R.string.cancel, null).setOnDismissListener(d -> token.cancel()).show();
        SpectrogramOverview.worker.execute(() -> {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
            try {
                token.check();
                if (archive.failure != null) throw archive.failure;
                Line[] lines = new Line[(int) Math.min(total, Math.min(1024, height))];
                int[] last = {-1};
                AtomicBoolean frameQueued = new AtomicBoolean();
                long[] end = {0}, lastFrame = {android.os.SystemClock.elapsedRealtime()};
                for (SpectrogramArchive.Part part : archive.snapshot()) {
                    long count = Math.min(part.count, total - part.first);
                    if (count < 1) continue;
                    SpectrogramOverview.read(activity, part, count, token, b -> {
                        token.check();
                        int y = Math.min(lines.length - 1, (int) ((part.first + b.first) * (double) lines.length / total));
                        if (lines[y] == null) lines[y] = new Line();
                        lines[y].merge(b, part.first);
                        if (end[0] != 0 && b.startTime > end[0] + b.startToleranceMillis) lines[y].gap = true;
                        end[0] = b.endTime;
                        int progress = (int) ((part.first + b.stop) * 100.0 / total);
                        if (progress != last[0]) {
                            last[0] = progress;
                            long now = android.os.SystemClock.elapsedRealtime();
                            if (now - lastFrame[0] < 350 || !frameQueued.compareAndSet(false, true)) return;
                            lastFrame[0] = now;
                            // All lines strictly before y are now immutable.
                            Line[] partial = Arrays.copyOf(lines, lines.length);
                            partial[y] = null;
                            Frame frame = new Frame(partial);
                            activity.runOnUiThread(() -> {
                                frameQueued.set(false);
                                if (token.isCancelled()) return;
                                chart.display(frame);
                                status.setText(activity.getString(R.string.spg_overview_progress, progress));
                            });
                        }
                    });
                }
                token.check();
                Frame frame = new Frame(lines);
                activity.runOnUiThread(() -> {
                    if (token.isCancelled()) return;
                    if (archive.failure == null) chart.display(frame);
                    else status.setText(activity.getString(R.string.spectrogram_load_error, archive.failure.getMessage()));
                });
            } catch (IOException | RuntimeException e) {
                activity.runOnUiThread(() -> {
                    if (!token.isCancelled()) status.setText(activity.getString(R.string.spectrogram_load_error, e.getMessage()));
                });
            }
        });
    }

    void close() { if (dialog != null) dialog.dismiss(); token.cancel(); }

    // Rasterize the heatmap off the UI thread. A frame is at most 256 x 1024 pixels.
    private static final class Frame {
        final Line[] lines;
        final Bitmap heatmap;
        double peak;
        long row;

        Frame(Line[] lines) {
            this.lines = lines;
            double intensity = 0;
            for (Line l : lines) if (l != null) {
                if (l.max > peak) { peak = l.max; row = l.row; }
                for (float v : l.peaks) intensity = Math.max(intensity, v);
            }
            heatmap = Bitmap.createBitmap(256, lines.length, Bitmap.Config.ARGB_8888);
            int[] pixels = new int[256];
            for (int i = 0; i < lines.length; i++) {
                Line l = lines[i];
                if (l == null) continue;
                for (int x = 0; x < pixels.length; x++) {
                    if (l.peaks[x] == 0) { pixels[x] = 0; continue; }
                    float ratio = (float) Math.sqrt(l.peaks[x] / intensity);
                    pixels[x] = Color.rgb((int) (255 * ratio), (int) (224 * ratio), (int) (92 * ratio));
                }
                heatmap.setPixels(pixels, 0, 256, 0, i, 256, 1);
            }
        }
    }

    private final class Chart extends View {
        private final Paint paint = new Paint();
        private final RectF area = new RectF();
        private Frame frame;

        Chart(Activity a) { super(a); paint.setFilterBitmap(false); }

        void display(Frame frame) {
            this.frame = frame;
            status.setText(activity.getString(R.string.spg_overview_axis, total, frame.peak, frame.row + 1));
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            canvas.drawColor(0xff081422);
            if (frame == null) return;
            Line[] lines = frame.lines;
            float w = getWidth() * .70f, h = (float) getHeight() / lines.length;
            area.set(0, 0, w, getHeight());
            canvas.drawBitmap(frame.heatmap, null, area, paint);
            double scale = (getWidth() - w - 4) / Math.max(frame.peak, 1e-20);
            for (int i = 0; i < lines.length; i++) {
                Line l = lines[i];
                if (l == null) continue;
                float y = i * h;
                paint.setColor(0xffff9933);
                canvas.drawRect(w + 4, y, w + 4 + (float) (l.max * scale), y + h, paint);
                paint.setColor(0xff409bff);
                canvas.drawRect(w + 4, y, w + 4 + (float) (l.mean() * scale), y + h, paint);
                if (l.gap) {
                    paint.setColor(Color.WHITE);
                    canvas.drawLine(0, y, w, y, paint);
                }
            }
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            if (event.getActionMasked() == MotionEvent.ACTION_UP && frame != null && getHeight() > 0) {
                Line[] lines = frame.lines;
                int i = Math.max(0, Math.min(lines.length - 1, (int) (event.getY() * lines.length / getHeight())));
                if (lines[i] == null) return true;
                if (lines[i] != null && AtomSpectraSpectrogramData.instance.archive() == archive) {
                    dialog.dismiss();
                    SpectrogramUIViewState.instance.setSbin(1, PrefHelper.getASSharedPreferences(activity));
                    navigator.inspectPeak(lines[i].row);
                }
                performClick();
            }
            return true;
        }

        @Override public boolean performClick() { super.performClick(); return true; }
    }
}
