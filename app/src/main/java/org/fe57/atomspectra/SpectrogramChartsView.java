package org.fe57.atomspectra;

import android.content.Context;
import android.content.res.ColorStateList;
import android.view.View;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.fe57.atomspectra.AtomSpectraSpectrogramView.VirtualRowMeta;

/** The same display bin supplies the waterfall and each selected trace. */
final class SpectrogramChartsView {
    static final int BAND = 0, ALL = 1, DOSE = 2, COMP = 3, ALT = 4, SPEED = 5, PRESS = 6, PEAK = 7;
    static final int DEFAULT = (1 << ALL) | (1 << DOSE);
    static final int RATES = (1 << ALL) | (1 << PEAK);
    static final int[] ORDER = {ALL, PEAK, DOSE, ALT, BAND, SPEED, PRESS, COMP};
    static final int[] COLORS = {0xffffce72, 0xff68e0ea, 0xffa7df75, 0xfff5ab70,
            0xffdeabff, 0xff79baff, 0xfff6a0ad, 0xffffac54};
    private final AtomSpectraSpectrogramView plot;
    private static final ExecutorService worker = Executors.newSingleThreadExecutor();
    private CancellationToken pending;
    private SpectrogramBand requested;
    private AtomSpectraSpectrogramData.Snapshot page;

    SpectrogramChartsView(AtomSpectraSpectrogramView plot) { this.plot = plot; }
    void invalidate() { plot.invalidate(); }

    static int limit(int mask) {
        int result = 0;
        for (int type : ORDER) {
            result |= mask & (1 << type);
            if (Integer.bitCount(result) == 2) break;
        }
        return result;
    }

    static String selectionLabel(Context c) {
        String[] keys = c.getResources().getStringArray(R.array.side_keys);
        StringBuilder text = new StringBuilder();
        for (int type : ORDER) {
            if ((SpectrogramUIViewState.instance.chartMask & (1 << type)) == 0) continue;
            if (text.length() > 0) text.append(" · ");
            text.append(keys[type]);
        }
        return text.length() == 0 ? c.getString(R.string.side_hidden) : text.toString();
    }

    void select(int mask) {
        select(mask, SpectrogramUIViewState.instance.chartsFromZero);
    }

    private void select(int mask, boolean fromZero) {
        int value = limit(mask);
        SpectrogramUIViewState.instance.chartMask = value;
        SpectrogramUIViewState.instance.chartsFromZero = fromZero;
        PrefHelper.getASSharedPreferences(plot.getContext()).edit()
                .putInt(SpectrogramUIViewState.CHARTS, value)
                .putBoolean(SpectrogramUIViewState.CHARTS_FROM_ZERO, fromZero).apply();
        if ((value & 1) == 0) releasePage();
        plot.chartsChanged();
    }

    private static RadioButton rangeOption(RadioGroup group, int label, int height) {
        RadioButton button = new RadioButton(group.getContext());
        button.setId(View.generateViewId());
        button.setText(label);
        button.setTextSize(13);
        button.setTextColor(0xffebedef);
        button.setMinHeight(height);
        button.setMinimumHeight(height);
        button.setButtonTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{0xff68e0ea, 0xffaeb9bd}));
        group.addView(button, new RadioGroup.LayoutParams(-2, -2, 1));
        return button;
    }

    void choose(AtomSpectraSpectrogram activity, Runnable editBand) {
        SpectrogramSheet sheet = new SpectrogramSheet(activity, R.string.side_title);
        String[] labels = activity.getResources().getStringArray(R.array.side_names);
        String[] units = activity.getResources().getStringArray(R.array.side_units);
        int available = activity.findViewById(android.R.id.content).getHeight();
        int rowHeight = Math.max(sheet.dp(37), Math.min(sheet.dp(46), (available-sheet.dp(153))/(ORDER.length+1)));
        RadioGroup range = new RadioGroup(activity);
        range.setOrientation(RadioGroup.HORIZONTAL);
        RadioButton fromZero = rangeOption(range, R.string.side_from_zero, rowHeight);
        RadioButton visible = rangeOption(range, R.string.side_visible_range, rowHeight);
        range.check(SpectrogramUIViewState.instance.chartsFromZero ? fromZero.getId() : visible.getId());
        sheet.add(range);
        TextView hint = sheet.note("");
        hint.setPadding(0, 0, 0, sheet.dp(2));
        CheckBox[] boxes = new CheckBox[ORDER.length];
        TextView[] suffixes = new TextView[ORDER.length];
        int initial = limit(SpectrogramUIViewState.instance.chartMask);
        int[] selection = {initial};
        Runnable sync = () -> {
            int count = Integer.bitCount(selection[0]);
            hint.setText(count == 2 ? activity.getString(R.string.side_limit)
                    : activity.getString(R.string.side_count, count));
            for (int type : ORDER) {
                boolean enabled = count < 2 || boxes[type].isChecked();
                boxes[type].setEnabled(enabled);
                boxes[type].setAlpha(enabled ? 1f : .45f);
                suffixes[type].setAlpha(enabled ? 1f : .5f);
            }
        };
        for (int type : ORDER) {
            LinearLayout row = sheet.row();
            row.setMinimumHeight(rowHeight);
            CheckBox box = boxes[type] = new CheckBox(activity);
            box.setMinHeight(0);
            box.setMinimumHeight(0);
            box.setText(labels[type]);
            box.setTextSize(14);
            box.setTextColor(0xffebedef);
            box.setButtonTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}},
                    new int[]{COLORS[type], 0xffaeb9bd}));
            box.setChecked((initial & (1 << type)) != 0);
            TextView unit = suffixes[type] = sheet.text(units[type], 12);
            unit.setTextColor(0xffbdc8ce);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
            params.setMarginStart(-sheet.dp(6));
            row.addView(box, params);
            row.addView(unit);
            row.setOnClickListener(v -> { if (box.isEnabled()) box.performClick(); });
            box.setOnCheckedChangeListener((v, checked) -> {
                if (checked) selection[0] |= 1 << type;
                else selection[0] &= ~(1 << type);
                sync.run();
            });
            View rule = new View(activity);
            rule.setBackgroundColor(0xff464646);
            sheet.add(rule);
            rule.getLayoutParams().height = 1;
        }
        sync.run();
        if ((initial & 1) != 0) sheet.option(R.string.spg_band_edit_action, editBand);
        sheet.cancelButton();
        sheet.action(R.string.side_hide, () -> { sheet.dismiss(); select(0); });
        sheet.accept(R.string.water_done, () -> {
            sheet.dismiss();
            select(selection[0], fromZero.isChecked());
            if ((initial & 1) == 0 && (selection[0] & 1) != 0) editBand.run();
        });
        sheet.show();
        View[] inputs = java.util.Arrays.copyOf(boxes, boxes.length + 2, View[].class);
        inputs[boxes.length] = fromZero;
        inputs[boxes.length + 1] = visible;
        activity.dialogs.track(sheet, AtomSpectraSpectrogram::chooseCharts, inputs);
    }

    double value(int type, SpectrogramFrame frame, VirtualRowMeta meta) {
        SpectrogramFrame.Rate rate = SpectrogramRatePlot.at(frame, meta);
        if (rate == null) return Double.NaN;
        if (type == ALL) return rate.mean;
        if (type == DOSE) return rate.dose;
        if (type == COMP) return rate.compensated;
        if (type == PEAK) return rate.peak < 0 ? Double.NaN : rate.peak;
        AtomSpectraSpectrogramData.Snapshot snapshot = plot.getSnapshot();
        AtomSpectraSpectrogramData.SegmentData s = snapshot.getSegments().get(meta.segmentIndex);
        int last = s.stored(s.binEnd(meta.segmentRowBinIndex, frame.timeBin));
        if (type == BAND) {
            refresh(snapshot, SpectrogramUIViewState.instance.band);
            int first = s.stored(s.binStart(meta.segmentRowBinIndex, frame.timeBin));
            double sum = 0, seconds = 0;
            for (int i = first; i <= last; i++) {
                double dt = s.getDurations().get(i);
                if (dt <= 0) continue;
                sum += s.chart.get(i).value(requested) * dt;
                seconds += dt;
            }
            return seconds > 0 ? sum / seconds : Double.NaN;
        }
        RowTelemetry t = s.getTelemetry(last);
        if (t == null) return Double.NaN;
        switch (type) {
            case ALT: return t.altitude;
            case SPEED: return t.speed * 3.6;
            case PRESS: return t.pressure;
            default: return Double.NaN;
        }
    }

    void releasePage() {
        if (pending != null) pending.cancel();
        page = null;
        pending = null;
    }

    private void refresh(AtomSpectraSpectrogramData.Snapshot snapshot, SpectrogramBand band) {
        if (snapshot == page && requested == band) return;
        page = snapshot;
        requested = band;
        if (pending != null) pending.cancel();
        boolean stale = false;
        for (AtomSpectraSpectrogramData.SegmentData s : snapshot.getSegments()) {
            for (SpectrogramBand.Rates v : s.chart) if (!v.matches(band)) { stale = true; break; }
            if (stale) break;
        }
        pending = null;
        if (!stale) return;
        CancellationToken token = new CancellationToken();
        pending = token;
        worker.execute(() -> {
            try {
                for (AtomSpectraSpectrogramData.SegmentData s : snapshot.getSegments()) {
                    token.check();
                    s.refreshBand(band, token);
                }
            } catch (Exception e) {
                if (!token.isCancelled()) plot.post(() -> {
                    if (pending == token) ToastHelper.showToastAndLog(plot.getContext(), LogTag.SPECTROGRAM_ACT,
                            plot.getContext().getString(R.string.spectrogram_load_error, e.getMessage()));
                });
            } finally {
                plot.post(() -> {
                    if (pending == token) { pending = null; invalidate(); }
                });
            }
        });
    }

    // Use the relative position on the axis so the log curve is independent of units.
    // The 256 steps match the spectrogram palette, including an exact zero.
    private static final double LOG_RANGE = Math.log(256);

    static boolean isRate(int type) {
        return type == ALL || type == PEAK || type == BAND || type == DOSE || type == COMP;
    }

    static double fraction(int type, double value, double low, double high, String scale) {
        if (high == low) return value == 0 ? 0 : .5;
        double f = (value - low) / (high - low);
        if (f <= 0 || !isRate(type)) return f;
        if (AtomSpectraSpectrogramView.SCALE_LOG.equals(scale)) return Math.log1p(255 * f) / LOG_RANGE;
        if (AtomSpectraSpectrogramView.SCALE_SQRT.equals(scale)) return Math.sqrt(f);
        return f;
    }

    static String provider(Context c, double value) {
        if (value == 1) return "GPS";
        if (value == 2) return c.getString(R.string.spg_network);
        return c.getString(R.string.spg_other) + " (" + (int) value + ")";
    }

}
