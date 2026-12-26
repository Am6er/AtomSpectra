package org.fe57.atomspectra;

import android.app.AlertDialog;
import android.content.Context;
import android.text.InputType;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.NumberFormat;
import java.util.Locale;

/** Makes the CPS band and its original channel or calibrated energy units explicit. */
final class SpectrogramBandDialog {
    private SpectrogramBandDialog() { }

    static void show(AtomSpectraSpectrogram activity, AtomSpectraSpectrogramData.Snapshot snapshot,
                     SpectrogramChartsView charts) {
        if (snapshot == null || charts == null) return;
        int channels = snapshot.originalChannels();
        Calibration calibration = calibration(snapshot, channels);
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        SpectrogramBand existing = state.band;
        boolean initialEnergy = existing.energy && calibration.available;
        double initialLow = existing.energy && !calibration.available ? 0 : existing.low;
        double initialHigh = existing.energy && !calibration.available
                ? Math.max(0, channels - 1) : existing.upperChannel(channels);

        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        int inset = dp(activity, 20);
        content.setPadding(inset, dp(activity, 4), inset, 0);

        TextView explanation = text(activity, R.string.spg_band_explanation);
        content.addView(explanation, matchWrap());

        RadioGroup units = new RadioGroup(activity);
        units.setOrientation(RadioGroup.VERTICAL);
        RadioButton channelsChoice = new RadioButton(activity);
        channelsChoice.setId(android.view.View.generateViewId());
        channelsChoice.setText(activity.getString(R.string.spg_band_channels, Math.max(0, channels - 1)));
        units.addView(channelsChoice, matchWrap());
        RadioButton energyChoice = new RadioButton(activity);
        energyChoice.setId(android.view.View.generateViewId());
        energyChoice.setText(R.string.spg_energy);
        energyChoice.setEnabled(calibration.available);
        units.addView(energyChoice, matchWrap());
        content.addView(units, matchWrap());

        TextView calibrationNote = text(activity, R.string.spg_band_no_calibration);
        calibrationNote.setVisibility(calibration.available ? android.view.View.GONE : android.view.View.VISIBLE);
        content.addView(calibrationNote, matchWrap());

        LinearLayout fields = new LinearLayout(activity);
        fields.setOrientation(LinearLayout.HORIZONTAL);
        fields.setGravity(Gravity.CENTER_VERTICAL);
        EditText lower = edit(activity, initialEnergy);
        EditText upper = edit(activity, initialEnergy);
        addRangeField(activity, fields, R.string.spg_band_lower, lower);
        addRangeField(activity, fields, R.string.spg_band_upper, upper);
        content.addView(fields, matchWrap());

        Button allChannels = new Button(activity);
        allChannels.setText(activity.getString(R.string.spg_band_all_channels, Math.max(0, channels - 1)));
        allChannels.setEnabled(channels > 0);
        content.addView(allChannels, matchWrap());

        ScrollView scroll = new ScrollView(activity);
        scroll.setFillViewport(false);
        scroll.addView(content, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        channelsChoice.setChecked(!initialEnergy);
        energyChoice.setChecked(initialEnergy);
        lower.setText(format(initialLow));
        upper.setText(format(initialHigh));
        final boolean[] energy = {initialEnergy};

        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle(R.string.spg_band_dialog_title)
                .setView(scroll)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.spg_band_apply, null)
                .create();

        units.setOnCheckedChangeListener((group, checkedId) -> {
            if (checkedId == energyChoice.getId() && !calibration.available) {
                channelsChoice.setChecked(true);
                return;
            }
            boolean nextEnergy = checkedId == energyChoice.getId();
            if (energy[0] == nextEnergy) return;
            energy[0] = nextEnergy;
            double[] defaults = nextEnergy ? new double[]{Math.floor(calibration.range[0]), Math.ceil(calibration.range[1])}
                    : new double[]{0, Math.max(0, channels - 1)};
            lower.setInputType(inputType(nextEnergy));
            upper.setInputType(inputType(nextEnergy));
            lower.setText(format(defaults[0]));
            upper.setText(format(defaults[1]));
            lower.setError(null);
            upper.setError(null);
        });

        dialog.setOnShowListener(ignored -> {
            dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                Double low = number(lower), high = number(upper);
                if (low == null || !Double.isFinite(low)) {
                    lower.setError(activity.getString(R.string.spg_band_invalid_number));
                    return;
                }
                if (high == null || !Double.isFinite(high)) {
                    upper.setError(activity.getString(R.string.spg_band_invalid_number));
                    return;
                }
                if (low > high) {
                    upper.setError(activity.getString(R.string.spg_band_invalid_order));
                    return;
                }
                if (!energy[0] && (channels <= 0 || low < 0 || high >= channels
                        || low != Math.rint(low) || high != Math.rint(high))) {
                    upper.setError(activity.getString(R.string.spg_band_invalid_channels,
                            Math.max(0, channels - 1)));
                    return;
                }
                state.band = !energy[0] && low == 0 && high == channels - 1
                        ? SpectrogramBand.FULL : new SpectrogramBand(energy[0], low, high);
                charts.invalidate();
                dialog.dismiss();
            });
            allChannels.setOnClickListener(v -> {
                state.band = SpectrogramBand.FULL;
                charts.invalidate();
                dialog.dismiss();
            });
        });
        dialog.show();
        activity.dialogs.track(dialog, AtomSpectraSpectrogram::chooseBand,
                channelsChoice, energyChoice, lower, upper);
    }

    private static Calibration calibration(AtomSpectraSpectrogramData.Snapshot snapshot, int channels) {
        for (int s = 0; s < snapshot.getSegments().size(); s++) {
            AtomSpectraSpectrogramData.SegmentData segment = snapshot.getSegments().get(s);
            for (int stored = 0; stored < segment.chart.size(); stored++) {
                int r = (int) Math.min(segment.getRowCount() - 1L, (long) stored * segment.stride);
                if (!snapshot.hasCalibration(s, r)) continue;
                double min = Double.POSITIVE_INFINITY, max = Double.NEGATIVE_INFINITY;
                for (int x = 0; x < channels; x++) {
                    double energy = snapshot.energy(s, r, x);
                    if (Double.isFinite(energy)) {
                        min = Math.min(min, energy);
                        max = Math.max(max, energy);
                    }
                }
                if (Double.isFinite(min) && Double.isFinite(max)) return new Calibration(true, min, max);
            }
        }
        return new Calibration(false, 0, 0);
    }

    private static EditText edit(Context context, boolean energy) {
        EditText input = new EditText(context);
        input.setInputType(inputType(energy));
        input.setSingleLine(true);
        input.setSelectAllOnFocus(true);
        input.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_NEXT);
        input.setMinHeight(dp(context, 48));
        return input;
    }

    private static int inputType(boolean energy) {
        return energy ? InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL
                | InputType.TYPE_NUMBER_FLAG_SIGNED : InputType.TYPE_CLASS_NUMBER;
    }

    private static void addRangeField(Context context, LinearLayout row, int label, EditText input) {
        LinearLayout column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        TextView title = text(context, label);
        column.addView(title, matchWrap());
        column.addView(input, matchWrap());
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        params.setMargins(0, 0, dp(context, 8), 0);
        row.addView(column, params);
    }

    private static TextView text(Context context, int resource) {
        TextView result = new TextView(context);
        result.setText(resource);
        result.setTextSize(14);
        result.setTextColor(0xffb5c3c9);
        result.setGravity(Gravity.CENTER_VERTICAL);
        return result;
    }

    private static LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private static String format(double value) {
        NumberFormat format = NumberFormat.getNumberInstance(Locale.getDefault());
        format.setGroupingUsed(false);
        format.setMaximumFractionDigits(8);
        return format.format(value);
    }

    private static Double number(EditText field) {
        try {
            String value = field.getText().toString().trim().replace(',', '.');
            return value.isEmpty() ? null : Double.parseDouble(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    private static final class Calibration {
        final boolean available;
        final double[] range;
        Calibration(boolean available, double low, double high) {
            this.available = available;
            range = new double[]{low, high};
        }
    }
}
