package org.fe57.atomspectra;

import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.Window;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.widget.AppCompatImageButton;
import androidx.appcompat.widget.AppCompatTextView;
import androidx.core.widget.TextViewCompat;

import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.fe57.atomspectra.SpectrogramEventFrame.Interval;

/** Full-screen comparison shared by the main spectrogram and event search. */
final class SpectrogramCompareDialog {
    private static final int CYAN = 0xff68e0ea, MUTED = 0xffb5c3c9;
    private static final int SIGNAL = 0xffffcc66, BACKGROUND = 0xff70baff;
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static final int MATCH = android.view.ViewGroup.LayoutParams.MATCH_PARENT;

    /** Retain this object over a rotation. It owns data only, no Activity or View. */
    static final class State {
        final SpectrogramArchive archive;
        final Interval background, foreground;
        final SpectrogramEventSearch.Hit hit;
        SpectrogramComparison.Mode mode;
        boolean backgroundOnly;
        int zoomFirst = -1;
        int zoomWidth;
        float zoomVertical = 1f;

        State(SpectrogramArchive archive, Interval background, Interval foreground,
              SpectrogramEventSearch.Hit hit, SpectrogramComparison.Mode mode) {
            this.archive = archive;
            this.background = background;
            this.foreground = foreground;
            this.hit = hit;
            this.mode = background == null ? SpectrogramComparison.Mode.SLICE
                    : mode == null ? SpectrogramComparison.Mode.OVERLAY : mode;
        }
    }

    private final AtomSpectraSpectrogram activity;
    final State state;
    private final ProgressCallback<SpectrogramComparison.Mode> onModeChanged;
    private final Runnable onDismiss;
    private final Dialog dialog;
    private CancellationToken token;
    private AtomSpectraSpectrogramPreviewView curves;
    private SpectrogramComparison modes;
    private TextView rates;
    private TextView backgroundLabel, foregroundLabel;
    private boolean referenceAvailable;
    private int backgroundTitle() { return state.hit != null && state.hit.growth ? R.string.search_early : R.string.event_bg; }
    private int signalTitle() {
        if (state.backgroundOnly) return R.string.event_bg;
        return state.hit != null && state.hit.growth ? R.string.search_late : R.string.event_sliced;
    }
    private double[] totals;

    SpectrogramCompareDialog(AtomSpectraSpectrogram activity, SpectrogramArchive archive,
                             State retained,
                             ProgressCallback<SpectrogramComparison.Mode> onModeChanged) {
        this(activity, archive, retained, onModeChanged, null);
    }

    SpectrogramCompareDialog(AtomSpectraSpectrogram activity, SpectrogramArchive archive,
                             State retained,
                             ProgressCallback<SpectrogramComparison.Mode> onModeChanged,
                             Runnable onDismiss) {
        this.activity = activity;
        this.state = retained != null && retained.archive == archive ? retained
                : new State(archive, null, null, null, SpectrogramUIViewState.instance.comparison);
        this.onModeChanged = onModeChanged;
        this.onDismiss = onDismiss;
        this.dialog = new Dialog(activity);
    }

    void show() {
        if (state.archive != AtomSpectraSpectrogramData.instance.archive() || state.foreground == null) return;
        LinearLayout body = layout(true);
        body.setBackgroundColor(0xff101416);
        View header = LayoutInflater.from(activity).inflate(R.layout.spectrogram_top, body, false);
        activity.bindHeader(header, dialog::dismiss);
        if (state.hit != null) {
            header.findViewById(R.id.spgOpen).setEnabled(false);
            header.findViewById(R.id.spgSearch).setEnabled(false);
            header.findViewById(R.id.spgTitle).setEnabled(false);
        }
        body.addView(header, MATCH, dp(46));
        View periods = LayoutInflater.from(activity).inflate(R.layout.spectrogram_tools, body, false);
        foregroundLabel = periods.findViewById(R.id.spgSelect);
        period(foregroundLabel, signalTitle(), state.backgroundOnly ? BACKGROUND : SIGNAL,
                state.foreground, state.backgroundOnly);
        TextView background = periods.findViewById(R.id.spgBackground);
        if (state.background != null) {
            backgroundLabel = background;
            period(background, backgroundTitle(), BACKGROUND, state.background, true);
        } else background.setVisibility(View.GONE);
        android.widget.ImageButton close = periods.findViewById(R.id.buttonPreviewToggle);
        close.setImageResource(R.drawable.ic_water_close);
        close.setContentDescription(activity.getString(R.string.event_back));
        close.setOnClickListener(v -> dialog.dismiss());
        body.addView(periods);
        LinearLayout actions = layout(false);
        AppCompatImageButton save = new AppCompatImageButton(activity);
        save.setImageResource(R.drawable.spv_save);
        save.setScaleType(android.widget.ImageView.ScaleType.CENTER);
        save.setBackgroundColor(0xff101416);
        save.setContentDescription(activity.getString(R.string.spg_save_title));
        save.setOnClickListener(v -> activity.saveComparison(state, referenceAvailable));
        save.setEnabled(false);
        save.setAlpha(.4f);
        AppCompatImageButton collapse = new AppCompatImageButton(activity);
        collapse.setImageResource(R.drawable.spv_collapse);
        collapse.setScaleType(android.widget.ImageView.ScaleType.CENTER);
        collapse.setBackgroundColor(0xff101416);
        collapse.setContentDescription(activity.getString(R.string.event_back));
        collapse.setOnClickListener(v -> dialog.dismiss());
        if (state.background != null) {
            modes = new SpectrogramComparison(activity, null);
            actions.addView(modes, new LinearLayout.LayoutParams(0, MATCH, 1));
        } else {
            TextView label = text(14, CYAN, Gravity.START);
            label.setText(signalTitle());
            actions.addView(label, new LinearLayout.LayoutParams(0, MATCH, 1));
        }
        LayoutInflater.from(activity).inflate(R.layout.spectrogram_preview_style, actions, true);
        actions.addView(collapse, dp(48), dp(48));
        actions.addView(save, dp(48), dp(48));
        body.addView(actions, MATCH, dp(48));

        LinearLayout toolbar = layout(false);
        toolbar.setPadding(dp(10), 0, dp(10), 0);
        TextView unit = text(12, MUTED, Gravity.START);
        unit.setMaxLines(3);
        unit.setText(activity.getString(R.string.spv_rate_unit, activity.getString(R.string.spg_cps)));
        toolbar.addView(unit, new LinearLayout.LayoutParams(0, MATCH, 1));
        TextView fit = text(13, CYAN, Gravity.END);
        fit.setText(R.string.spv_fit);
        toolbar.addView(fit, dp(82), MATCH);
        body.addView(toolbar, MATCH, dp(48));
        curves = new AtomSpectraSpectrogramPreviewView(activity);
        activity.bindPreviewStyle(actions, curves);
        curves.setInteractive(true);
        curves.setScale(SpectrogramUIViewState.instance.scale);
        curves.setOnClickListener(v -> curves.inspectPoint());
        fit.setOnClickListener(v -> curves.resetZoom());
        curves.setCurveColors(BACKGROUND, state.backgroundOnly ? BACKGROUND : SIGNAL);
        curves.hideLastRawChannel(SpectrogramUIViewState.instance.hideLast);
        if (state.hit != null && state.hit.high - state.hit.low + 1 < state.hit.channels)
            curves.highlightBand(state.hit.low, state.hit.high);
        curves.showStatus(activity.getString(R.string.spg_preparing));
        body.addView(curves, new LinearLayout.LayoutParams(MATCH, 0, 1));

        rates = unit;
        if (modes != null) modes.bind(state.mode, this::selectMode);
        dialog.setOnDismissListener(d -> {
            if (token != null) token.cancel();
            if (onModeChanged != null) onModeChanged.accept(state.mode);
            if (onDismiss != null) onDismiss.run();
        });
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(body);
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new ColorDrawable(0xff101010));
            dialog.getWindow().setLayout(MATCH, MATCH);
        }
        load(save);
    }

    private void selectMode(SpectrogramComparison.Mode mode) {
        state.mode = mode;
        if (curves != null) curves.setMode(mode);
        if (onModeChanged != null) onModeChanged.accept(mode);
        updateRates(totals);
    }

    private void load(View save) {
        token = new CancellationToken();
        CancellationToken request = token;
        WORKER.execute(() -> {
            try {
                SpectrogramEventAnalysis data = new SpectrogramEventAnalysis(state.archive,
                        state.background, state.foreground, request);
                if (data.signal.counts == null) throw new IOException("No spectrum data");
                double[] background = state.background != null && data.compatible()
                        ? SpectrogramEventAnalysis.rates(data.background) : null;
                double[] foreground = SpectrogramEventAnalysis.rates(data.signal);
                double[] energy = data.signal.calibration.length >= 2 ? new double[foreground.length] : null;
                if (energy != null) {
                    for (int i = 0; i < energy.length; i++) {
                        for (int j = data.signal.calibration.length - 1; j >= 0; j--)
                            energy[i] = energy[i] * i + data.signal.calibration[j];
                    }
                }
                double bgRate = background == null ? 0
                        : data.background.total / SpectrogramReader.seconds(data.background.micros);
                double fgRate = data.signal.total / SpectrogramReader.seconds(data.signal.micros);
                activity.runOnUiThread(() -> {
                    if (!current(request)) return;
                    updateTimes(data);
                    save.setEnabled(true);
                    save.setAlpha(1f);
                    referenceAvailable = state.background == null || data.compatible();
                    curves.setSpectra(background, foreground, energy, null);
                    if (state.background != null && background == null) curves.setReferenceUnavailable();
                    curves.setMode(state.mode);
                    int count = foreground.length;
                    if (state.zoomWidth == 0 && state.hit == null) {
                        AtomSpectraSpectrogramView plot = activity.findViewById(R.id.viewSpectrogram);
                        int bins = Math.min(count, AtomSpectraSpectrogramData.CHANNEL_COUNT);
                        int first = Math.max(0, plot.getVisibleStartChannel());
                        int end = Math.min(bins, plot.getVisibleEndChannel() + 1);
                        if (end > first && (first > 0 || end < bins)) {
                            state.zoomFirst = (int) ((long) first * count / bins);
                            state.zoomWidth = (int) ((long) end * count / bins) - state.zoomFirst;
                        }
                    }
                    curves.restoreZoom(state.zoomFirst, count, state.zoomWidth, state.zoomVertical);
                    totals = new double[]{bgRate, fgRate};
                    updateRates(totals);
                });
            } catch (IOException | RuntimeException e) {
                activity.runOnUiThread(() -> {
                    if (current(request)) curves.showStatus(activity.getString(R.string.event_no_data));
                });
            }
        });
    }

    private void updateRates(double[] values) {
        if (rates == null) return;
        SpectrogramComparison.Mode mode = state.mode;
        if (values == null) return;
        String description;
        if (state.background != null && !referenceAvailable && mode != SpectrogramComparison.Mode.SLICE) {
            description = activity.getString(R.string.event_bad_grid);
        } else if (state.backgroundOnly || mode == SpectrogramComparison.Mode.BACKGROUND) {
            String baseline = SpectrogramProbe.rate(state.backgroundOnly ? values[1] : values[0]);
            description = activity.getString(R.string.event_interval, activity.getString(R.string.event_bg),
                    activity.getString(R.string.spg_rate_value, baseline));
        } else if (mode == SpectrogramComparison.Mode.DIFFERENCE) {
            description = activity.getString(R.string.spg_net_rate,
                    SpectrogramProbe.netRate(values[1] - values[0]), activity.getString(R.string.spg_cps));
        } else if (mode == SpectrogramComparison.Mode.SLICE) {
            description = activity.getString(R.string.spg_slice_rate,
                    SpectrogramProbe.rate(values[1]), activity.getString(R.string.spg_cps));
        } else if (state.hit != null) description = SpectrogramSearchDialog.rates(activity, state.hit);
        else description = activity.getString(R.string.event_rates, activity.getString(R.string.event_rate_total),
                SpectrogramProbe.rate(values[0]), SpectrogramProbe.rate(values[1]), activity.getString(R.string.spg_cps));
        rates.setText(description);
    }

    private boolean current(CancellationToken request) {
        return token == request && !request.isCancelled() && dialog.isShowing()
                && state.archive == AtomSpectraSpectrogramData.instance.archive();
    }

    State retain() {
        if (curves != null && curves.zoomWidth() > 0) {
            state.zoomFirst = curves.zoomFirst();
            state.zoomWidth = curves.zoomWidth();
            state.zoomVertical = curves.zoomVertical();
        }
        return state;
    }

    boolean visible() { return dialog.isShowing(); }

    void close() { dialog.dismiss(); }

    private void updateTimes(SpectrogramEventAnalysis data) {
        if (backgroundLabel != null && data.background.startMillis != null) {
            String range = times(state.background, data.background.startMillis, data.background.end);
            setPeriod(backgroundLabel, backgroundTitle(), range, BACKGROUND);
        }
        if (data.signal.startMillis != null) {
            String range = times(state.foreground, data.signal.startMillis, data.signal.end);
            setPeriod(foregroundLabel, signalTitle(), range, state.backgroundOnly ? BACKGROUND : SIGNAL);
        }
    }

    private void period(TextView label, int title, int color, Interval range, boolean background) {
        setPeriod(label, title, times(range), color);
        if (state.hit == null) {
            label.setBackgroundResource(android.R.drawable.list_selector_background);
            label.setOnClickListener(v -> {
                dialog.dismiss();
                activity.editRegion(background);
            });
        }
    }

    private void setPeriod(TextView label, int title, String range, int color) {
        SpectrogramIntervals.caption(label, activity.getString(title), range, color, state.hit == null);
    }

    private String times(Interval range) {
        if (range.start <= 0 || range.end <= 0) return range.size() == 1
                ? activity.getString(R.string.event_single_row, range.first + 1)
                : activity.getString(R.string.event_rows, range.first + 1, range.last + 1);
        return times(range, range.start, range.end);
    }

    private String times(Interval range, long estimatedStart, long estimatedEnd) {
        long start = range.start > 0 ? range.start : estimatedStart;
        long end = range.end > 0 ? range.end : estimatedEnd;
        if (start <= 0 || end <= 0) return times(range);
        SimpleDateFormat date = new SimpleDateFormat("dd.MM HH:mm", Locale.getDefault());
        String first = date.format(new Date(start)), last = date.format(new Date(end));
        if (first.equals(last)) return first.substring(6);
        if (first.regionMatches(0, last, 0, 5)) return first.substring(6) + " – " + last.substring(6);
        return first + " – " + last;
    }

    private int dp(int value) { return Math.round(value * activity.getResources().getDisplayMetrics().density); }

    private LinearLayout layout(boolean vertical) {
        LinearLayout result = new LinearLayout(activity);
        result.setOrientation(vertical ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        result.setGravity(Gravity.CENTER_VERTICAL);
        return result;
    }

    private TextView text(int size, int color, int gravity) {
        AppCompatTextView result = new AppCompatTextView(activity);
        result.setTextColor(color);
        result.setGravity(gravity | Gravity.CENTER_VERTICAL);
        result.setIncludeFontPadding(false);
        result.setMaxLines(1);
        TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(result, 10, size, 1,
                android.util.TypedValue.COMPLEX_UNIT_SP);
        return result;
    }
}
