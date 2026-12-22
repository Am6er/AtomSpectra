package org.fe57.atomspectra;

import android.app.Activity;
import android.view.View;
import android.widget.SeekBar;
import android.widget.TextView;

import org.fe57.atomspectra.AtomSpectraSpectrogramData.Snapshot;
import org.fe57.atomspectra.AtomSpectraSpectrogramView.SelectionBound;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Navigates an imported archive in file order. Only the UI thread swaps complete pages. */
final class SpectrogramNavigator implements SeekBar.OnSeekBarChangeListener {
    private final Activity activity;
    private final AtomSpectraSpectrogramView plot;
    private final Runnable refresh;
    private final AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
    private final View panel, progress;
    private final TextView label;
    private final SeekBar position;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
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
        SpectrogramArchive next = partial ? model.archive() : null;
        if (archive != next) cancel();
        archive = next;
        panel.setVisibility(partial ? View.VISIBLE : View.GONE);
        position.setVisibility(archive != null ? View.VISIBLE : View.GONE);
        if (!partial) return;
        if (archive != null) position.setMax((int) Math.min(1_000_000L, archive.total - 1));
        showRows(snapshot.firstRow(), snapshot.firstRow() + snapshot.rowCount() - 1, snapshot.totalRows());
    }

    private void showRows(long first, long last, long total) {
        label.setText(activity.getString(R.string.spg_window_rows, first + 1, last + 1, total));
    }

    void viewportChanged() {
        if (archive == null || tracking || pending != null) return;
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

    private void seek(long row) {
        cancel();
        Snapshot s = plot.getSnapshot();
        long start = pageStart(s, row);
        if (start == s.firstRow()) plot.centerOn(s.atRow(row));
        else load(s, start, row, false);
    }

    private long pageStart(Snapshot s, long row) {
        return Math.max(0, Math.min(archive.total - s.rowCount(), row - s.rowCount() / 2));
    }

    void pan(int dy) {
        if (archive == null || pending != null || tracking) return;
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
            load(s, pageStart(s, center), center, false);
        } else {
            load(s, start, center, true);
        }
    }

    private void load(Snapshot s, long start, long target, boolean followPan) {
        SpectrogramArchive source = archive;
        CancellationToken token = new CancellationToken();
        pending = token;
        progress.setVisibility(View.VISIBLE);
        worker.execute(() -> {
            if (token.isCancelled()) return;
            try {
                AtomSpectraSpectrogramData page = source.window(start, s.rowCount(), token, ignored -> {});
                activity.runOnUiThread(() -> {
                    if (pending != token) return;
                    cancel();
                    if (activity.isFinishing() || activity.isDestroyed() || model.archive() != source) return;
                    long row = followPan ? s.globalRow(plot.captureViewportCenterAnchor()) : target;
                    if (row < start || row - start >= page.rowCount()) {
                        if (followPan) { viewportChanged(); return; }
                        row = target;
                    }
                    if (!model.moveWindow(page, source, start)) return;
                    SpectrogramUIViewState state = SpectrogramUIViewState.instance;
                    remap(s, model.takeSnapshot(), state, row);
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

    private void remap(Snapshot old, Snapshot next, SpectrogramUIViewState state, long row) {
        SelectionBound bgLeft = next.atRow(old.globalRow(state.bgLeftBound));
        SelectionBound bgRight = next.atRow(old.globalRow(state.bgRightBound));
        SelectionBound fgLeft = next.atRow(old.globalRow(state.fgLeftBound));
        SelectionBound fgRight = next.atRow(old.globalRow(state.fgRightBound));
        boolean lost = false;
        if (bgLeft == null || bgRight == null) {
            lost = state.loseRegion(true);
            bgLeft = bgRight = next.atRow(row);
        }
        if (fgLeft == null || fgRight == null) {
            lost |= state.loseRegion(false);
            fgLeft = fgRight = next.atRow(row);
        }
        state.setSelection(bgLeft, bgRight, fgLeft, fgRight);
        if (lost) ToastHelper.showToastOnly(activity, activity.getString(R.string.spg_selection_outside));
    }

    void cancel() {
        tracking = false;
        if (pending != null) pending.cancel();
        pending = null;
        progress.setVisibility(View.GONE);
    }

    void close() {
        cancel();
        worker.shutdownNow();
    }
}
