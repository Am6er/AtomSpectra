package org.fe57.atomspectra;

import android.app.AlertDialog;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.fe57.atomspectra.AtomSpectraSpectrogramData.Snapshot;
import org.fe57.atomspectra.SpectrogramEventFrame.Interval;
import org.fe57.atomspectra.SpectrogramEventFrame.RateAxis;

/** Display choices use the same timeline, gesture surface and selections as the main window. */
final class SpectrogramDisplay {
    private final AtomSpectraSpectrogram activity;
    private final AtomSpectraSpectrogramView plot;
    private final SpectrogramUIViewState state = SpectrogramUIViewState.instance;
    private final Runnable refresh;
    private final SpectrogramSelectionPreview preview;
    private final ExecutorService reader = Executors.newSingleThreadExecutor();
    private SpectrogramCompareDialog comparison;
    private CancellationToken pending, detail;
    private SpectrogramArchive source;
    private long loadingFirst, loadingLast;

    static final int[] MODES = {R.string.event_signal, R.string.display_diff, R.string.event_maxima};

    SpectrogramDisplay(AtomSpectraSpectrogram activity, AtomSpectraSpectrogramView plot,
                       SpectrogramSelectionPreview preview, Runnable refresh) {
        this.activity = activity;
        this.plot = plot;
        this.preview = preview;
        this.refresh = refresh;

    }

    private String str(int id, Object... args) {
        return args.length == 0 ? activity.getString(id) : activity.getString(id, args);
    }
    private int dp(int value) { return Math.round(value * activity.getResources().getDisplayMetrics().density); }

    int modeLabel() { return MODES[state.wantDifference ? 1 : state.projection.mode]; }

    void previewMode(int mode, SpectrogramUIViewState.ColorSettings original) {
        Snapshot page = plot.getSnapshot();
        if (page == null || page.source == null || page.totalRows() == 0) return;
        if (mode == 1) {
            state.wantDifference = true;
            // Only Done should persist a change to background visibility.
            state.backgroundVisible = true;
            if (!state.bgSelected) defaultBackground();
            else refresh.run();
        } else {
            original.restoreBackground();
            change(mode == 0 ? SpectrogramProjection.ORIGINAL : SpectrogramProjection.PEAKS);
        }
    }

    void restoreColors(SpectrogramUIViewState.ColorSettings settings) {
        cancel();
        settings.restore();
        refresh.run();
    }

    void chooseRegion(boolean bg) {
        if (plot.sliceArmed() && plot.pickingBackground() == bg) {
            plot.cancelSlice();
            return;
        }
        plot.cancelSlice();
        if (bg ? state.bgSelected : state.fgSelected) regionOptions(bg);
        else plot.armSlice(bg);
    }

    void regionOptions(boolean bg) {
        Snapshot page = plot.getSnapshot();
        if (page == null || page.source == null || page.totalRows() == 0) return;
        plot.stopMotion();
        boolean selected = bg ? state.bgSelected : state.fgSelected;
        String title = str(bg ? R.string.event_bg : R.string.spg_slice);
        if (selected) {
            Interval range = interval(page, bg);
            title = str(R.string.event_interval, title, str(R.string.event_rows, range.first+1, range.last+1));
        }
        java.util.List<Integer> items = new java.util.ArrayList<>();
        items.add(bg ? R.string.event_bg_draw : R.string.spg_new_slice);
        items.add(R.string.spg_range);
        if (bg && state.bgSelected && !state.backgroundVisible) items.add(R.string.background_show);
        if (bg && state.fgSelected) items.add(R.string.event_bg_use);
        if (bg) items.add(R.string.event_bg_default);
        if (selected) items.add(bg ? R.string.spg_clear_bg : R.string.spg_slice_clear);
        String[] labels = new String[items.size()];
        for (int i = 0; i < items.size(); i++) labels[i] = str(items.get(i));
        AlertDialog choices = new AlertDialog.Builder(activity).setTitle(title).setItems(labels, (d, i) -> {
            if (plot.getSnapshot().source != page.source) return;
            plot.cancelSlice();
            int action = items.get(i);
            if (action == R.string.spg_range) activity.editRegion(bg);
            else if (action == R.string.event_bg_default) defaultBackground();
            else if (action == R.string.background_show) { showBackground(); refresh.run(); }
            else if (action == R.string.event_bg_use) {
                if (!state.fgSelected) return;
                Interval cut = interval(plot.getSnapshot(), false);
                background(cut.first, cut.last);
            } else if (action == R.string.spg_clear_bg || action == R.string.spg_slice_clear)
                activity.clearRegion(bg);
            else plot.armSlice(bg);
        }).setNegativeButton(android.R.string.cancel, null).show();
        activity.dialogs.track(choices, a -> a.display.regionOptions(bg));
    }

    private void showBackground() {
        if (!state.backgroundVisible)
            state.setBackgroundVisible(true, PrefHelper.getASSharedPreferences(activity));
    }

    private void defaultBackground() {
        Snapshot s = plot.getSnapshot();
        long length = Math.min(s.source.snapshot().get(0).count, Math.max(1, s.totalRows()/10));
        background(0, Math.max(0, length-1));
        ToastHelper.showToastOnly(activity, str(R.string.event_bg) + " · " + str(R.string.event_rows, 1L, length));
    }

    private void background(long first, long last) {
        Snapshot page = plot.getSnapshot();
        showBackground();
        state.selectRegion(true);
        state.bgLeftBound = page.project(first);
        state.bgRightBound = page.project(last);
        refresh.run();
    }

    void select(long first, long last) {
        Snapshot page = plot.getSnapshot();
        if (first < 0 || last < first || last >= page.totalRows()) return;
        plot.cancelSlice();
        state.selectRegion(false);
        state.fgLeftBound = page.project(first);
        state.fgRightBound = page.project(last);
        refresh.run();
    }

    private Interval interval(Snapshot page, boolean bg) {
        long a = page.globalRow(bg ? state.bgLeftBound : state.fgLeftBound);
        long b = page.globalRow(bg ? state.bgRightBound : state.fgRightBound);
        return new Interval(Math.min(a,b), Math.max(a,b), 0, 0);
    }

    void selectionChanged() {
        if (detail != null) detail.cancel();
        // The layout of the background handles depends on the presence of a reference.
        if (state.bgSelected) refresh.run();
    }

    void describeBand(int first, int last) {
        Snapshot page = plot.getSnapshot();
        if (!state.bgSelected || !state.fgSelected || page.source == null) return;
        Interval bg = interval(page, true), fg = interval(page, false);
        if (detail != null) detail.cancel();
        CancellationToken token = detail = new CancellationToken();
        preview.worker.execute(() -> {
            try {
                SpectrogramRangeExporter.Sum signal = preview.sums.read(page.source,
                        page.source.range(fg.first, fg.last), false, token, () -> {});
                SpectrogramRangeExporter.Sum reference = preview.sums.read(page.source,
                        page.source.range(bg.first, bg.last), true, token, () -> {});
                if (!SpectrogramEventAnalysis.compatible(signal, reference) || last >= signal.counts.length) return;
                SpectrogramBand band = new SpectrogramBand(false, first, last);
                double a = band.rate(reference.counts, SpectrogramReader.seconds(reference.micros), reference.calibration);
                double b = band.rate(signal.counts, SpectrogramReader.seconds(signal.micros), signal.calibration);
                activity.runOnUiThread(() -> {
                    if (token.isCancelled() || source != page.source || !state.fgSelected || !state.bgSelected) return;
                    Interval current = interval(plot.getSnapshot(), false);
                    Interval referenceRange = interval(plot.getSnapshot(), true);
                    if (state.backgroundVisible && referenceRange.first == bg.first && referenceRange.last == bg.last
                            && current.first == fg.first && current.last == fg.last)
                        ToastHelper.showToastOnly(activity, str(R.string.event_rates,
                                str(R.string.event_band, first, last), SpectrogramProbe.rate(a),
                                SpectrogramProbe.rate(b), str(R.string.spg_cps)));
                });
            } catch (IOException e) {
                if (!token.isCancelled()) AtomSpectraLog.error(activity, LogTag.SPECTROGRAM_ACT, "Band comparison failed", e);
            }
        });
    }

    void gap(long first, long last) {
        SpectrogramArchive archive = source;
        if (detail != null) detail.cancel();
        CancellationToken token = detail = new CancellationToken();
        reader.execute(() -> {
            try {
                long ms = SpectrogramEventAnalysis.gapDuration(archive, new Interval(first, last, 0, 0), token);
                activity.runOnUiThread(() -> {
                    if (!token.isCancelled() && source == archive)
                        ToastHelper.showToastOnly(activity, ms > 0
                                ? str(R.string.event_gap_time, plot.formatGapDuration(ms)) : str(R.string.event_gap_info));
                });
            } catch (IOException e) {
                if (!token.isCancelled()) AtomSpectraLog.error(activity, LogTag.SPECTROGRAM_ACT, "Gap read failed", e);
            }
        });
    }

    private void cancel() {
        if (pending != null) pending.cancel();
        pending = null;
    }

    private void change(SpectrogramProjection projection) {
        cancel();
        state.wantDifference = projection.difference();
        state.switchProjection(projection);
        refresh.run();
    }

    void sync(Snapshot page) {
        if (source != page.source) {
            cancel();
            if (detail != null) detail.cancel();
            source = page.source;
        }
        // A series can reopen with the same ID and row numbers but different counts.
        // Keep the reference across rotation only while the archive itself survives.
        if (state.lastDifference != null && (source == null || state.lastDifference.lifetime != source.lifetime)) {
            if (state.projection.difference()) state.switchProjection(SpectrogramProjection.ORIGINAL);
            state.lastDifference = null;
        }
        if (!state.bgSelected || !state.backgroundVisible || source == null) state.wantDifference = false;
        if (!state.wantDifference) {
            cancel();
            if (state.projection.difference()) state.switchProjection(SpectrogramProjection.ORIGINAL);
        } else {
            Interval bg = interval(page, true);
            if (state.lastDifference != null && state.lastDifference.first == bg.first
                    && state.lastDifference.last == bg.last) {
                cancel();
                state.switchProjection(state.lastDifference);
            }
            if (state.projection.first != bg.first || state.projection.last != bg.last) {
                if (state.projection.difference()) state.switchProjection(SpectrogramProjection.ORIGINAL);
                if (pending == null || loadingFirst != bg.first || loadingLast != bg.last)
                    loadReference(page.source, bg);
            }
        }
    }

    private void loadReference(SpectrogramArchive archive, Interval range) {
        cancel();
        CancellationToken token = pending = new CancellationToken();
        loadingFirst = range.first;
        loadingLast = range.last;
        preview.worker.execute(() -> {
            try {
                SpectrogramRangeExporter.Sum reference = preview.sums.read(archive,
                        archive.range(range.first, range.last), true, token, () -> {});
                if (reference.counts == null) throw new IOException("Empty reference");
                SpectrogramProjection next = new SpectrogramProjection(1, reference, range.first, range.last,
                        archive.lifetime);
                activity.runOnUiThread(() -> {
                    if (token == pending && archive == AtomSpectraSpectrogramData.instance.archive()) change(next);
                });
            } catch (IOException | RuntimeException e) {
                activity.runOnUiThread(() -> {
                    if (token != pending || archive != AtomSpectraSpectrogramData.instance.archive()) return;
                    change(SpectrogramProjection.ORIGINAL);
                    ToastHelper.showToastOnly(activity, str(e instanceof SpectrogramRangeExporter.IncompatibleScale
                            ? R.string.event_bad_grid : R.string.spg_preview_unavailable));
                });
            }
        });
    }

    void compare(SpectrogramCompareDialog.State retained) {
        if (retained == null) {
            Snapshot page = plot.getSnapshot();
            boolean bgOnly = !state.fgSelected && state.bgSelected && state.backgroundVisible;
            if (page == null || page.source == null || (!state.fgSelected && !bgOnly)) {
                ToastHelper.showToastOnly(activity, str(R.string.spg_select_prompt));
                return;
            }
            Interval bg = !bgOnly && state.bgSelected && state.backgroundVisible ? interval(page, true) : null;
            retained = new SpectrogramCompareDialog.State(page.source, bg, interval(page, bgOnly), null, state.comparison);
            retained.backgroundOnly = bgOnly;
        }
        boolean both = retained.background != null;
        comparison = new SpectrogramCompareDialog(activity, retained.archive, retained, mode -> {
            if (!both || activity.isDestroyed() || activity.isChangingConfigurations()) return;
            state.comparison = mode;
            ((SpectrogramComparison)activity.findViewById(R.id.spgComparison)).select(mode);
            ((AtomSpectraSpectrogramPreviewView)activity.findViewById(R.id.viewSpectrogramPreview)).setMode(mode);
        });
        comparison.show();
    }

    SpectrogramCompareDialog.State retain() {
        return comparison != null && comparison.visible() ? comparison.retain() : null;
    }

    void close() {
        cancel();
        if (detail != null) detail.cancel();
        reader.shutdownNow();
        if (comparison != null) comparison.close();
    }

    private android.widget.EditText limit(LinearLayout parent, int title, double value) {
        TextView label = new TextView(activity);
        label.setText(title);
        parent.addView(label, -1, dp(24));
        android.widget.EditText field = new android.widget.EditText(activity);
        SpectrogramDialogs.numberInput(field, android.text.InputType.TYPE_CLASS_NUMBER
                | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
        field.setText(SpectrogramDialogs.editableNumber(value));
        field.setSelectAllOnFocus(true);
        parent.addView(field, -1, dp(48));
        return field;
    }

    void editAxis(boolean peak) {
        SpectrogramEventFrame.RateAxis axis = plot.rates().axis(peak);
        LinearLayout form = new LinearLayout(activity);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(20),dp(10),dp(20),dp(8));
        android.widget.CheckBox auto = new android.widget.CheckBox(activity);
        auto.setText(R.string.event_auto);
        auto.setChecked((peak ? state.peakAxis : state.meanAxis) == null);
        form.addView(auto, -1, dp(48));
        android.widget.EditText low = limit(form, R.string.event_low, axis.low);
        android.widget.EditText high = limit(form, R.string.event_high, axis.high);
        android.text.TextWatcher manual = new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) { auto.setChecked(false); }
            public void afterTextChanged(android.text.Editable s) {}
        };
        low.addTextChangedListener(manual);
        high.addTextChangedListener(manual);
        android.widget.ScrollView scroll = new android.widget.ScrollView(activity);
        scroll.addView(form);
        AlertDialog editor = new AlertDialog.Builder(activity)
                .setTitle(str(peak ? R.string.event_maximum : R.string.event_mean) + " · " + str(R.string.spg_cps))
                .setView(scroll).setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, null).create();
        editor.show();
        activity.dialogs.track(editor, a -> a.display.editAxis(peak), low, high, auto);
        editor.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            low.setError(null);
            high.setError(null);
            SpectrogramEventFrame.RateAxis updated = null;
            if (!auto.isChecked()) {
                double lower;
                try {
                    lower = SpectrogramDialogs.decimal(low);
                } catch (NumberFormatException e) {
                    lower = Double.NaN;
                }
                if (!(lower >= 0 && lower < Double.MAX_VALUE)) {
                    low.setError(str(R.string.event_invalid_limits));
                    return;
                }
                try {
                    updated = SpectrogramEventFrame.RateAxis.fixed(lower, SpectrogramDialogs.decimal(high));
                } catch (IllegalArgumentException e) {
                    high.setError(str(R.string.event_invalid_limits));
                    return;
                }
            }
            plot.rates().setAxis(peak, updated);
            editor.dismiss();
        });
    }
}
