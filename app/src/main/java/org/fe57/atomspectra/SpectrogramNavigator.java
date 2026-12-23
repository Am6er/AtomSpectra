package org.fe57.atomspectra;

import android.app.Activity;
import android.view.View;
import android.widget.SeekBar;
import android.widget.TextView;

import org.fe57.atomspectra.AtomSpectraSpectrogramData.Snapshot;

/** Navigates an imported archive in file order. Only the UI thread swaps complete pages. */
final class SpectrogramNavigator implements SeekBar.OnSeekBarChangeListener {
    private final Activity activity;
    private final AtomSpectraSpectrogramView plot;
    private final Runnable refresh;
    private final AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
    private final View panel, progress;
    private final TextView label;
    private final SeekBar position;
    private final SpectrogramWindowLoader worker = new SpectrogramWindowLoader();
    private CancellationToken pending;
    private boolean tracking;
    private SpectrogramArchive archive;

    SpectrogramNavigator(Activity activity, AtomSpectraSpectrogramView plot, Runnable refresh) {
        this.activity = activity;
        this.plot = plot;
        this.refresh = refresh;
        panel = activity.findViewById(R.id.spgNavigation);
        progress = activity.findViewById(R.id.spgReading);
        label = activity.findViewById(R.id.spgWindowInfo);
        position = activity.findViewById(R.id.spgPosition);
        position.setOnSeekBarChangeListener(this);
    }

    void bind(Snapshot snapshot) {
        boolean partial = snapshot.totalRows() > snapshot.rowCount();
        SpectrogramArchive next = snapshot.source;
        if (archive != next) { cancel(); worker.clear(); }
        archive = next;
        panel.setVisibility(partial ? View.VISIBLE : View.GONE);
        position.setVisibility(archive != null ? View.VISIBLE : View.GONE);
        if (!partial) return;
        if (archive != null) position.setMax((int) Math.min(1_000_000L, archive.total - 1));
        if (!tracking && pending == null && plot.getSnapshot() != snapshot)
            showRows(snapshot.firstRow(), snapshot.firstRow() + snapshot.rowCount() - 1, snapshot.totalRows());
    }

    private void showRows(long first, long last, long total) {
        String text = activity.getString(R.string.spg_window_rows, first + 1, last + 1, total);
        if (archive != null && archive.progress >= 0) text += "\n" + activity.getString(R.string.spg_check_progress, archive.progress);
        label.setText(text);
    }

    void viewportChanged() {
        if (archive == null || archive.total < 2 || tracking || pending != null) return;
        Snapshot s = plot.getSnapshot();
        long first = s.globalRow(plot.getVisibleStartRow());
        long last = s.globalRow(plot.getVisibleEndRow());
        if (first < 0 || last < first) return;
        showRows(first, last, archive.total);
        long center = first == 0 ? 0 : last == archive.total - 1 ? last : first + (last - first) / 2;
        position.setProgress((int) Math.round((double) center / (archive.total - 1) * position.getMax()));
    }

    @Override public void onStartTrackingTouch(SeekBar bar) {
        cancel();
        tracking = true;
    }

    @Override public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
        if (!fromUser || archive == null) return;
        long row = target(value);
        if (tracking) showRows(row, row, archive.total);
        else seek(row);
    }

    @Override public void onStopTrackingTouch(SeekBar bar) {
        tracking = false;
        if (archive != null) seek(target(bar.getProgress()));
    }

    private long target(int value) {
        return Math.min(archive.total - 1, Math.round((double) value / position.getMax() * (archive.total - 1)));
    }

    void follow() {
        if (archive == null || archive.total == 0) return;
        cancel();
        if (!archive.live) { seek(archive.total - 1); return; }
        model.followTail();
        SpectrogramUIViewState.instance.resetVerticalScroll(true);
        refresh.run();
        plot.centerOn(plot.getSnapshot().atRow(plot.getSnapshot().totalRows() - 1));
    }

    void seek(long row) {
        if (archive == null || row < 0 || row >= archive.total) return;
        cancel();
        Snapshot s = plot.getSnapshot();
        long start = pageStart(s, row);
        SpectrogramUIViewState.instance.autoScroll = false;
        model.hold(s);
        if (start == s.firstRow() && s.atRow(row) != null) {
            refresh.run();
            plot.centerOn(plot.getSnapshot().atRow(row));
        }
        else load(s, start, row, false);
    }

    void inspectPeak(long row) {
        SpectrogramArchive source = archive;
        if (source == null || row < 0 || row >= source.total) return;
        seek(row);
        AtomSpectraSpectrogramData.SegmentExportRange range = source.range(row, row).ranges.get(0);
        worker.execute(() -> {
            try (SpectrogramReader reader = new SpectrogramReader(
                    new java.io.File(range.spectrogramFileName.getPath()), range.version)) {
                reader.readRange(range.fileFromDelta, range.fileToDelta + 1, raw -> {
                    int highest = 0;
                    long total = 0;
                    for (int i = 0; i < raw.counts.length; i++) {
                        if (raw.counts[i] > raw.counts[highest]) highest = i;
                        total += raw.counts[i];
                    }
                    String time = raw.millis == 0 ? "" : java.text.DateFormat.getDateTimeInstance()
                            .format(new java.util.Date(raw.millis));
                    String message = activity.getString(R.string.spg_peak_row, row + 1, time,
                            total, highest, raw.counts[highest]);
                    activity.runOnUiThread(() -> {
                        if (archive == source && !activity.isDestroyed() && !activity.isFinishing())
                            ToastHelper.showToastOnly(activity, message);
                    });
                });
            } catch (java.io.IOException e) {
                AtomSpectraLog.error(activity, LogTag.SPECTROGRAM_ACT, "Cannot read peak", e);
            }
        });
    }

    private long pageStart(Snapshot s, long row) {
        int size = windowSize();
        return Math.max(0, Math.min(archive.total - size, row - size / 2));
    }

    private int windowSize() {
        return SpectrogramMemory.window(plot.getWidth(), plot.getHeight(), SpectrogramUIViewState.instance.sbin);
    }

    void pan(int dy) {
        if (archive == null || pending != null || tracking) return;
        if (dy < 0) {
            SpectrogramUIViewState.instance.autoScroll = false;
            model.hold(plot.getSnapshot());
        }
        Snapshot s = plot.getSnapshot();
        long first = s.globalRow(plot.getVisibleStartRow());
        long last = s.globalRow(plot.getVisibleEndRow());
        if (first < 0 || last < first) return;
        long end = s.firstRow() + s.rowCount();
        long margin = Math.min(s.rowCount() / 6, last - first + 32);
        if (dy > 0 ? end == archive.total || last < end - 1 - margin
                   : s.firstRow() == 0 || first > s.firstRow() + margin) return;
        long center = s.globalRow(plot.captureViewportCenterAnchor());
        if (center < 0) return;
        long start = pageStart(s, center);
        // With coarse time bins a complete page can fit on screen.
        if (dy > 0 ? start <= s.firstRow() : start >= s.firstRow()) {
            center = dy > 0 ? end : s.firstRow() - 1;
            long next = pageStart(s, center);
            if (next != s.firstRow()) load(s, next, center, false);
        } else {
            load(s, start, center, true);
        }
    }

    private void load(Snapshot s, long start, long target, boolean followPan) {
        SpectrogramArchive source = archive;
        int limit = windowSize();
        int scale = SpectrogramUIViewState.instance.sbin;
        int channels = SpectrogramUIViewState.instance.getCbin(activity.getResources().getConfiguration().orientation);
        int width = plot.getWidth(), height = plot.getHeight();
        CancellationToken token = new CancellationToken();
        pending = token;
        progress.setVisibility(View.VISIBLE);
        worker.execute(() -> {
            if (token.isCancelled()) return;
            try {
                AtomSpectraSpectrogramData page = source.window(start, limit, token, ignored -> {}, worker);
                token.check();
                page.prepare(channels, scale);
                activity.runOnUiThread(() -> {
                    if (pending != token) return;
                    cancel();
                    if (activity.isFinishing() || activity.isDestroyed() || model.archive() != source) return;
                    if (scale != SpectrogramUIViewState.instance.sbin || width != plot.getWidth()
                            || height != plot.getHeight()) { seek(target); return; }
                    long row = followPan ? s.globalRow(plot.captureViewportCenterAnchor()) : target;
                    if (row < start || row - start >= page.rowCount()) {
                        if (followPan) { viewportChanged(); return; }
                        row = target;
                    }
                    if (!model.moveWindow(page, source, start)) return;
                    SpectrogramUIViewState state = SpectrogramUIViewState.instance;
                    state.pin(s);
                    state.project(model.takeSnapshot());
                    state.resetVerticalScroll(false);
                    refresh.run();
                    plot.centerOn(plot.getSnapshot().atRow(row));
                });
            } catch (Exception e) {
                activity.runOnUiThread(() -> {
                    if (pending != token) return;
                    cancel();
                    if (model.archive() != source) return;
                    viewportChanged();
                    AtomSpectraLog.error(activity, LogTag.SPECTROGRAM_ACT, "Cannot read archive", e);
                    ToastHelper.showToastOnly(activity, activity.getString(R.string.spectrogram_load_error, e.getMessage()));
                });
            }
        });
    }

    void trim() {
        cancel();
        worker.clear();
        Snapshot s = plot.getSnapshot();
        if (s == null || archive == null || s.rowCount() <= SpectrogramMemory.rows()) return;
        long center = s.globalRow(plot.captureViewportCenterAnchor());
        if (archive.live && model.followsTail()) {
            model.trimTail();
            refresh.run();
        } else if (center >= 0) load(s, pageStart(s, center), center, false);
    }

    void cancel() {
        tracking = false;
        if (pending != null) pending.cancel();
        pending = null;
        progress.setVisibility(View.GONE);
    }

    void close() {
        cancel();
        worker.close();
    }
}
