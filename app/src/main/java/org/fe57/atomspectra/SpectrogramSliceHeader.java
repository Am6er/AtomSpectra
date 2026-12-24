package org.fe57.atomspectra;

import android.app.ActionBar;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Reuse the title area so initiating a slice never moves the row under the finger. */
final class SpectrogramSliceHeader {
    private final AtomSpectraSpectrogram activity;
    private final AtomSpectraSpectrogramView plot;
    private final View panel, details, clear;
    private final TextView time, rows;
    private final boolean compact;
    private final SimpleDateFormat clock = new SimpleDateFormat("HH:mm:ss", Locale.getDefault());
    private final SimpleDateFormat dated = new SimpleDateFormat("dd.MM HH:mm", Locale.getDefault());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private Future<?> pending;
    private int generation;
    private long first = -1, last = -1, startTime, endTime;
    private SpectrogramArchive source;
    private boolean showingBounds, background, drawing;

    boolean isBackground() { return background; }

    SpectrogramSliceHeader(AtomSpectraSpectrogram activity, boolean compact, Runnable edit, Runnable dismiss) {
        this.activity = activity;
        this.compact = compact;
        plot = activity.findViewById(R.id.viewSpectrogram);
        LinearLayout strip = new LinearLayout(activity);
        panel = activity.getLayoutInflater().inflate(R.layout.spectrogram_slice, strip, false);
        details = panel.findViewById(R.id.sliceDetails);
        clear = panel.findViewById(R.id.sliceClear);
        time = panel.findViewById(R.id.sliceTime);
        rows = panel.findViewById(R.id.sliceRows);
        details.setOnClickListener(v -> edit.run());
        clear.setOnClickListener(v -> dismiss.run());
        panel.setVisibility(View.GONE);
        ActionBar bar = activity.getActionBar();
        if (bar == null) return;
        if (compact) {
            View navigation = bar.getCustomView();
            bar.setCustomView(null);
            strip.addView(navigation, new LinearLayout.LayoutParams(0, -1, 1));
            strip.addView(panel, new LinearLayout.LayoutParams(0, -1, 1));
            bar.setCustomView(strip, new ActionBar.LayoutParams(-1, -1));
        } else {
            bar.setCustomView(panel, new ActionBar.LayoutParams(-1, -1));
        }
    }

    void update() {
        boolean armed = plot.sliceArmed();
        boolean bg = armed || plot.drawingSlice() ? plot.pickingBackground() : plot.sliceFirst() < 0;
        long from = plot.regionEdge(bg, true), to = plot.regionEdge(bg, false);
        boolean visible = armed || from >= 0;
        if (visible != (panel.getVisibility() == View.VISIBLE)) {
            panel.setVisibility(visible ? View.VISIBLE : View.GONE);
            ActionBar bar = activity.getActionBar();
            if (bar != null && !compact) {
                bar.setDisplayShowTitleEnabled(!visible);
                bar.setDisplayShowCustomEnabled(visible);
            }
            if (compact) activity.sliceHeaderVisibilityChanged(visible);
        }
        SpectrogramArchive archive = visible && !armed ? plot.getSnapshot().source : null;
        if (showingBounds && visible && !armed && drawing == plot.drawingSlice()
                && background == bg && source == archive && first == from && last == to
                && startTime > 0 && endTime > 0) return;
        background = bg;
        drawing = plot.drawingSlice();
        showingBounds = visible && !armed;
        if (pending != null) pending.cancel(false);
        int serial = ++generation;
        if (!visible) return;
        int color = bg ? 0xff70baff : 0xffffcc66;
        time.setTextColor(color);
        ((TextView) clear).setTextColor(color);
        clear.setContentDescription(activity.getString(armed || plot.drawingSlice() ? android.R.string.cancel
                : bg ? R.string.spg_clear_bg : R.string.spg_slice_clear));
        if (armed) {
            time.setText(bg ? R.string.event_bg_pick : R.string.spg_slice_draw);
            rows.setText(bg ? R.string.spg_bg_options : R.string.spg_slice_options);
            return;
        }
        if (first != from || archive != source) startTime = 0;
        if (last != to || archive != source) endTime = 0;
        source = archive;
        first = from;
        last = to;
        if (startTime == 0) startTime = plot.sliceTime(from, true);
        if (endTime == 0) endTime = plot.sliceTime(to, false);
        rows.setText(activity.getString(R.string.spg_slice_rows, from + 1, to + 1, to - from + 1));
        showTimes();
        if (archive == null || plot.drawingSlice() || startTime != 0 && endTime != 0 || worker.isShutdown()) return;
        // A precise manual selection can end inside a bin, or outside this page.
        // Read only the original boundary rows. Never block dragging on file I/O.
        long start = startTime, end = endTime;
        pending = worker.submit(() -> {
            try {
                long x = start != 0 ? start : readTime(archive, from, true);
                long y = end != 0 ? end : readTime(archive, to, false);
                activity.runOnUiThread(() -> {
                    if (generation != serial) return;
                    startTime = x;
                    endTime = y;
                    showTimes();
                });
            } catch (IOException | IllegalArgumentException ignored) {
                // The exact row numbers remain visible when timestamps are unavailable.
            }
        });
    }

    private static long readTime(SpectrogramArchive archive, long row, boolean start) throws IOException {
        AtomSpectraSpectrogramData.SegmentExportRange range = archive.range(row, row).ranges.get(0);
        try (SpectrogramReader reader = new SpectrogramReader(new File(range.spectrogramFileName.getPath()), range.version)) {
            long[] time = {0};
            reader.readRange(range.fileFromDelta, range.fileFromDelta + 1,
                    r -> time[0] = start ? r.startMillis : r.millis);
            return time[0];
        }
    }

    private void showTimes() {
        if (startTime <= 0 || endTime <= 0) {
            time.setText(background ? R.string.event_bg : R.string.spg_slice_bounds);
            return;
        }
        Date a = new Date(startTime), b = new Date(endTime);
        String dateA = dated.format(a), dateB = dated.format(b);
        String text = dateA.regionMatches(0, dateB, 0, 5)
                ? clock.format(a) + "–" + clock.format(b) : dateA + "–" + dateB;
        if (endTime > startTime) {
            long ms = endTime - startTime;
            text += "   " + (ms < 1000 ? activity.getString(R.string.event_milliseconds, ms)
                    : plot.formatGapDuration(ms + 500));
        }
        time.setText(activity.getString(R.string.event_interval,
                activity.getString(background ? R.string.event_bg : R.string.spg_slice), text));
    }

    void close() {
        generation++;
        worker.shutdownNow();
    }
}
