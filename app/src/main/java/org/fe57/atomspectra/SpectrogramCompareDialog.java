package org.fe57.atomspectra;

import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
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
    private static final int CYAN = 0xff68e0ea, MUTED = 0xffb5c3c9, PANEL = 0xff1a1f22;
    private static final int SIGNAL = 0xffffcc66, BACKGROUND = 0xff70baff;
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static final int MATCH = android.view.ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP = android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

    /** Retain this object over a rotation. It owns data only, no Activity or View. */
    static final class State {
        final SpectrogramArchive archive;
        final Interval background, foreground;
        final SpectrogramEventSearch.Hit hit;
        SpectrogramComparison.Mode mode;
        boolean backgroundOnly;
        int zoomFirst = -1;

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
    private TextView rates, hint;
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
        boolean wide = activity.getResources().getConfiguration().screenWidthDp >= 540;
        LinearLayout body = layout(true);
        body.setBackgroundColor(PANEL);

        LinearLayout header = layout(false);
        AppCompatImageButton back = new AppCompatImageButton(activity);
        back.setImageResource(R.drawable.ic_menu_arrow_forward);
        back.setScaleType(android.widget.ImageView.ScaleType.CENTER);
        back.setRotation(180);
        back.setBackgroundColor(PANEL);
        back.setContentDescription(activity.getString(R.string.event_back));
        back.setOnClickListener(v -> dialog.dismiss());
        header.addView(back, dp(48), dp(48));
        LinearLayout periods = layout(!wide);
        periods.setPadding(0, 0, dp(6), 0);
        if (state.background != null) {
            TextView baseline = text(14, BACKGROUND, Gravity.START);
            baseline.setText(activity.getString(R.string.event_interval, activity.getString(backgroundTitle()), times(state.background)));
            backgroundLabel = baseline;
            periods.addView(baseline, wide ? new LinearLayout.LayoutParams(0, dp(48), 1)
                    : new LinearLayout.LayoutParams(MATCH, dp(24)));
        }
        TextView signal = text(14, state.backgroundOnly ? BACKGROUND : SIGNAL, Gravity.START);
        signal.setText(activity.getString(R.string.event_interval, activity.getString(signalTitle()), times(state.foreground)));
        foregroundLabel = signal;
        periods.addView(signal, wide ? new LinearLayout.LayoutParams(0, dp(48), 1)
                : new LinearLayout.LayoutParams(MATCH, dp(24)));
        header.addView(periods, new LinearLayout.LayoutParams(0, WRAP, 1));
        AppCompatImageButton save = new AppCompatImageButton(activity);
        save.setImageResource(R.drawable.ic_menu_save);
        save.setScaleType(android.widget.ImageView.ScaleType.CENTER);
        save.setBackgroundColor(PANEL);
        save.setColorFilter(CYAN);
        save.setContentDescription(activity.getString(R.string.spg_save_title));
        save.setOnClickListener(v -> activity.saveComparison(state, referenceAvailable));
        save.setEnabled(false);
        save.setAlpha(.4f);
        header.addView(save, dp(48), dp(48));
        body.addView(header, MATCH, dp(48));

        modes = new SpectrogramComparison(activity, null);
        if (state.background == null) modes.setVisibility(View.GONE);
        body.addView(modes, MATCH, WRAP);
        curves = new AtomSpectraSpectrogramPreviewView(activity);
        curves.setCurveColors(BACKGROUND, state.backgroundOnly ? BACKGROUND : SIGNAL);
        curves.hideLastRawChannel(SpectrogramUIViewState.instance.hideLast);
        if (state.hit != null && state.hit.high - state.hit.low + 1 < state.hit.channels)
            curves.highlightBand(state.hit.low, state.hit.high);
        curves.showStatus(activity.getString(R.string.spg_preparing));
        body.addView(curves, new LinearLayout.LayoutParams(MATCH, 0, 1));

        LinearLayout footer = layout(!wide);
        footer.setPadding(dp(4), 0, dp(4), 0);
        rates = text(13, Color.WHITE, Gravity.CENTER);
        hint = text(13, MUTED, Gravity.CENTER);
        for (TextView label : new TextView[]{rates, hint})
            footer.addView(label, wide ? new LinearLayout.LayoutParams(0, dp(32), 1)
                    : new LinearLayout.LayoutParams(MATCH, dp(24)));
        body.addView(footer, MATCH, WRAP);

        modes.bind(state.mode, this::selectMode);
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
                double bgRate = background == null ? 0
                        : data.background.total / SpectrogramReader.seconds(data.background.micros);
                double fgRate = data.signal.total / SpectrogramReader.seconds(data.signal.micros);
                activity.runOnUiThread(() -> {
                    if (!current(request)) return;
                    updateTimes(data);
                    save.setEnabled(true);
                    save.setAlpha(1f);
                    referenceAvailable = state.background == null || data.compatible();
                    curves.setSpectra(background, foreground, null, null);
                    if (state.background != null && background == null) curves.setReferenceUnavailable();
                    curves.setMode(state.mode);
                    int count = foreground.length;
                    int width = Math.min(count, Math.max(32, count / 8));
                    Runnable update = () -> {
                        int end = state.zoomFirst < 0 ? -1 : state.zoomFirst + width - 1;
                        curves.setVisibleChannelRange(state.zoomFirst, end);
                        hint.setText(state.zoomFirst < 0 ? activity.getString(R.string.event_compare_help)
                                : activity.getString(R.string.event_compare_reset, state.zoomFirst, end));
                    };
                    update.run();
                    curves.setOnClickListener(v -> {
                        int center = curves.tappedChannel(count);
                        state.zoomFirst = state.zoomFirst >= 0 ? -1
                                : Math.max(0, Math.min(count - width, center - width / 2));
                        update.run();
                    });
                    if (width == count) hint.setText(activity.getString(R.string.event_band, 0, count - 1));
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
        if (values == null) { rates.setText(R.string.spg_preparing); return; }
        if (state.backgroundOnly) {
            rates.setText(activity.getString(R.string.event_interval, activity.getString(R.string.event_bg),
                    activity.getString(R.string.spg_rate_value, values[1])));
        } else if (state.background != null && !referenceAvailable && mode != SpectrogramComparison.Mode.SLICE) {
            rates.setText(R.string.event_bad_grid);
        } else if (mode == SpectrogramComparison.Mode.DIFFERENCE) {
            rates.setText(activity.getString(R.string.spg_net_rate, values[1] - values[0], activity.getString(R.string.spg_cps)));
        } else if (mode == SpectrogramComparison.Mode.SLICE) {
            rates.setText(activity.getString(R.string.spg_slice_rate, values[1], activity.getString(R.string.spg_cps)));
        } else if (state.hit != null) rates.setText(SpectrogramSearchDialog.rates(activity, state.hit));
        else rates.setText(activity.getString(R.string.event_rates, activity.getString(R.string.event_rate_total), values[0], values[1], activity.getString(R.string.spg_cps)));
    }

    private boolean current(CancellationToken request) {
        return token == request && !request.isCancelled() && dialog.isShowing()
                && state.archive == AtomSpectraSpectrogramData.instance.archive();
    }

    boolean visible() { return dialog.isShowing(); }

    void close() { dialog.dismiss(); }

    private void updateTimes(SpectrogramEventAnalysis data) {
        if (backgroundLabel != null && data.background.startMillis != null) {
            String range = times(state.background, data.background.startMillis, data.background.end);
            backgroundLabel.setText(activity.getString(R.string.event_interval, activity.getString(backgroundTitle()), range));
        }
        if (data.signal.startMillis != null) {
            String range = times(state.foreground, data.signal.startMillis, data.signal.end);
            foregroundLabel.setText(activity.getString(R.string.event_interval, activity.getString(signalTitle()), range));
        }
    }

    private String times(Interval range) {
        if (range.start <= 0 || range.end <= 0) return range.size() == 1
                ? activity.getString(R.string.event_single_row, range.first + 1)
                : activity.getString(R.string.event_rows, range.first + 1, range.last + 1);
        SimpleDateFormat date = new SimpleDateFormat("dd.MM HH:mm:ss", Locale.getDefault());
        String first = date.format(new Date(range.start)), last = date.format(new Date(range.end));
        if (range.start == range.end) return first;
        return first + " – " + (first.regionMatches(0, last, 0, 5) ? last.substring(6) : last);
    }

    private String times(Interval range, long estimatedStart, long estimatedEnd) {
        long start = range.start > 0 ? range.start : estimatedStart;
        long end = range.end > 0 ? range.end : estimatedEnd;
        if (start <= 0 || end <= 0) return times(range);
        SimpleDateFormat date = new SimpleDateFormat("dd.MM HH:mm:ss", Locale.getDefault());
        String first = date.format(new Date(start)), last = date.format(new Date(end));
        if (start == end) return first;
        return first + " – " + (first.substring(0, 5).equals(last.substring(0, 5))
                ? last.substring(6) : last);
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
