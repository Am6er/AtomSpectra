package org.fe57.atomspectra;

import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.Arrays;
import java.util.Locale;

/** Color limits and the temporary color editor. All limits are in count-rate units. */
final class SpectrogramColors {
    private static final String[] PALETTES = {AtomSpectraSpectrogramView.PALETTE_IRON,
            AtomSpectraSpectrogramView.PALETTE_LIME, AtomSpectraSpectrogramView.PALETTE_YELLOW,
            AtomSpectraSpectrogramView.PALETTE_GLOW, AtomSpectraSpectrogramView.PALETTE_GRAY,
            AtomSpectraSpectrogramView.PALETTE_OCEAN};
    private static final int[] PALETTE_NAMES = {R.string.smenu_iron, R.string.smenu_lime,
            R.string.smenu_yellow, R.string.smenu_glow, R.string.smenu_gray, R.string.spectrogram_palette_ocean};
    private static final String[] SCALES = {AtomSpectraSpectrogramView.SCALE_LIN,
            AtomSpectraSpectrogramView.SCALE_SQRT, AtomSpectraSpectrogramView.SCALE_LOG};
    private static final int[] SCALE_NAMES = {R.string.smenu_linear, R.string.smenu_sqrt, R.string.smenu_log};
    private final AtomSpectraSpectrogram activity;
    private final AtomSpectraSpectrogramView plot;
    private final SpectrogramNavigator navigator;
    private final SpectrogramUIViewState state = SpectrogramUIViewState.instance;
    private final SharedPreferences preferences;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean touching, editing, closed, fitPending;
    private final Runnable fit = () -> {
        fitPending = false;
        if (!closed && !touching && !editing && state.autoRange) fitVisible();
    };
    private SpectrogramSheet sheet;

    SpectrogramColors(AtomSpectraSpectrogram activity, AtomSpectraSpectrogramView plot, SpectrogramNavigator navigator) {
        this.activity = activity;
        this.plot = plot;
        this.navigator = navigator;
        preferences = PrefHelper.getASSharedPreferences(activity);
    }

    private int dp(int n) { return Math.round(n * activity.getResources().getDisplayMetrics().density); }

    static String number(double value) {
        DecimalFormat format = new DecimalFormat("0.##", DecimalFormatSymbols.getInstance(Locale.US));
        format.setGroupingUsed(false);
        return format.format(value);
    }

    static boolean validInput(String value) {
        return value.matches("[0-9]*(?:[.,][0-9]{0,2})?");
    }

    private static double parse(EditText field) {
        try { return Double.parseDouble(field.getText().toString().trim().replace(',', '.')); }
        catch (NumberFormatException e) { return Double.NaN; }
    }

    private int[] shownPalette;
    private boolean shownDifference;
    private double shownLow = Double.NaN, shownHigh = Double.NaN;
    private boolean shownAuto, shownAvailable;

    void showScale() {
        if (editor != null && !closed && sheet.isShowing()) {
            if (plot.getSnapshot() == null || editor.archive != plot.getSnapshot().source) sheet.cancel();
            else editor.updateMode();
        }
        if (plot.holdingDifference()) return;
        TextView low = activity.findViewById(R.id.spgLow), high = activity.findViewById(R.id.spgHigh);
        View ramp = activity.findViewById(R.id.spgRamp);
        View control = activity.findViewById(R.id.spgScaleInfo);
        if (low == null || high == null || ramp == null || control == null || closed) return;
        AtomSpectraSpectrogramPreviewView preview = activity.findViewById(R.id.viewSpectrogramPreview);
        if (preview != null) preview.setScale(state.scale);
        boolean available = plot.getSnapshot() != null && plot.getSnapshot().rowCount() > 0;
        boolean difference = state.projection.difference();
        int[] palette = plot.paletteColors();
        boolean newRamp = palette != shownPalette || difference != shownDifference;
        if (!newRamp && shownLow == plot.colorLow() && shownHigh == plot.colorHigh()
                && shownAuto == state.autoRange && shownAvailable == available) return;
        shownPalette = palette;
        shownDifference = difference;
        shownLow = plot.colorLow();
        shownHigh = plot.colorHigh();
        shownAvailable = available;
        shownAuto = state.autoRange;
        control.setEnabled(available);
        String lower = difference ? "−" + number(shownHigh) : number(shownLow);
        if (state.autoRange) lower = activity.getString(R.string.water_auto_prefix, lower);
        String upper = available ? number(shownHigh) + " " + activity.getString(R.string.water_cps) : "—";
        if (!available) lower = "—";
        if (!lower.contentEquals(low.getText())) low.setText(lower);
        if (!upper.contentEquals(high.getText())) high.setText(upper);
        if (newRamp) ramp.setBackground(gradient());
    }

    private GradientDrawable gradient() {
        int[] colors = state.projection.difference()
                ? new int[]{0xff4cb8ff, 0xff000000, 0xffffd746} : plot.paletteColors();
        return new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, colors);
    }

    // Validate the worker's prediction before the first draw. POINTER_UP may
    // commit a zoom while the other finger is still resting on the screen.
    void pageReady() {
        if (closed) return;
        if (!plot.scrollingTime()) zoomReady();
        else viewportChanged();
        showScale();
    }

    void zoomReady() {
        if (closed || editing || !state.autoRange) return;
        handler.removeCallbacks(fit);
        fitPending = false;
        fitVisible();
    }

    /** Debounce during motion and wait until the finger is released. */
    void viewportChanged() {
        if (closed) return;
        handler.removeCallbacks(fit);
        fitPending = state.autoRange && !editing;
        if (fitPending && !touching) handler.postDelayed(fit, plot.fileGestures() ? 120 : 280);
    }

    void touch(boolean touching) {
        this.touching = touching;
        handler.removeCallbacks(fit);
        // A selection alone does not change the viewport. Preserve a delayed fit
        // interrupted by DOWN, including the last movement of a preceding pan.
        if (!touching && fitPending) viewportChanged();
    }

    private boolean fitVisible() {
        if (plot.holdingDifference()) return false;
        double maximum = plot.visibleMaximum();
        if (!(maximum > 0) || Double.isInfinite(maximum)) return false;
        state.colorFirst = navigator.visibleFirst();
        state.colorLast = navigator.visibleLast();
        if (state.colorCeiling == maximum && state.colorBarMinFraction == 0
                && state.colorBarMaxFraction == 1) return true;
        state.colorCeiling = maximum;
        state.colorBarMinFraction = 0;
        state.colorBarMaxFraction = 1;
        plot.refreshColors();
        showScale();
        return true;
    }

    private Editor editor;

    static final class Draft {
        final SpectrogramArchive archive;
        final SpectrogramUIViewState.ColorSettings settings;
        final double lower, upper;
        final String low, high;
        final int picker;

        Draft(Editor e, SpectrogramUIViewState state) {
            archive = e.archive;
            settings = state.new ColorSettings();
            lower = e.lowerValue;
            upper = e.upperValue;
            low = e.low.getText().toString();
            high = e.high.getText().toString();
            picker = e.openPicker;
        }
    }

    Draft retain() {
        if (sheet == null || !sheet.isShowing()) return null;
        editor.bar.cancelDrag();
        return new Draft(editor, state);
    }

    void colorOptions() { colorOptions(null); }

    void colorOptions(Draft draft) {
        if (draft != null && draft.archive != AtomSpectraSpectrogramData.instance.archive()) return;
        if (closed || editing || plot.getSnapshot() == null) return;
        editing = true;
        handler.removeCallbacks(fit);
        plot.stopMotion();
        plot.cancelSlice();
        sheet = new SpectrogramSheet(activity, R.string.display_group, true);
        editor = new Editor(sheet);
        Editor opened = editor;
        sheet.setOnCancelListener(d -> opened.restore());
        sheet.setOnDismissListener(d -> {
            if (opened.picker != null) opened.picker.dismiss();
            editing = false;
            editor = null;
            sheet = null;
            showScale();
            viewportChanged();
        });
        sheet.show();
        if (draft != null) editor.resume(draft);
    }

    private final class Editor {
        final SpectrogramSheet dialog;
        final SpectrogramArchive archive = plot.getSnapshot().source;
        final SpectrogramUIViewState.ColorSettings original = state.new ColorSettings();
        SpectrogramProjection projection;
        boolean signed, waiting;
        final EditText low, high;
        final CheckBox auto, visible;
        final TextView lowLabel, mode, palette, scale, fitOnce;
        final RangeBar bar;
        final TextView done;
        AlertDialog picker;
        int openPicker;
        // Keep the original precision of each limit until that field is edited.
        double lowerValue, upperValue;
        boolean syncing, committed;

        Editor(SpectrogramSheet dialog) {
            this.dialog = dialog;
            boolean available = plot.getSnapshot().rowCount() > 0;
            LinearLayout modeRow = dialog.row();
            mode = choice(modeRow, R.string.display_values);
            if (archive == null || !available) modeRow.setVisibility(View.GONE);
            LinearLayout row = dialog.row();
            lowLabel = dialog.text(activity.getString(R.string.water_low), 14);
            row.addView(lowLabel, -2, -2);
            low = field(row, R.string.water_low);
            row.addView(dialog.text(activity.getString(R.string.water_high), 14), -2, -2);
            high = field(row, R.string.water_high);
            row.addView(dialog.text(activity.getString(R.string.water_cps), 14), -2, -2);
            bar = new RangeBar();
            dialog.add(bar);
            auto = new CheckBox(activity);
            auto.setText(R.string.water_auto);
            auto.setTextSize(14);
            auto.setTextColor(0xffebedef);
            auto.setMinHeight(dp(44));
            dialog.add(auto);
            visible = new CheckBox(activity);
            visible.setText(R.string.water_visible_channels);
            visible.setTextSize(14);
            visible.setTextColor(0xffebedef);
            visible.setMinHeight(dp(42));
            LinearLayout fitRow = dialog.row();
            fitRow.addView(visible, new LinearLayout.LayoutParams(0, -2, 1));
            visible.setChecked(state.visibleChannelsOnly);
            visible.setOnCheckedChangeListener((v, checked) -> {
                if (syncing) return;
                state.visibleChannelsOnly = checked;
                if (state.autoRange) fitVisible();
                sync();
            });
            fitOnce = dialog.text(activity.getString(R.string.water_once), 14);
            fitOnce.setTextColor(0xff68e0ea);
            fitOnce.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            fitOnce.setMinHeight(dp(44));
            fitOnce.setFocusable(true);
            fitOnce.setBackgroundResource(R.drawable.spectrogram_choice_background);
            fitRow.addView(fitOnce, -2, -2);
            if (!available) {
                row.setVisibility(View.GONE);
                bar.setVisibility(View.GONE);
                auto.setVisibility(View.GONE);
                fitRow.setVisibility(View.GONE);
            }
            LinearLayout options = dialog.row();
            palette = choice(options, R.string.spectrogram_palette);
            scale = choice(options, R.string.smenu_scale);
            TextWatcher watcher = new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
                @Override public void afterTextChanged(Editable s) {
                    if (syncing) return;
                    if (s == low.getText()) lowerValue = parse(low);
                    else upperValue = parse(high);
                    if (valid(lowerValue, upperValue)) {
                        low.setError(null);
                        high.setError(null);
                        setLimits(lowerValue, upperValue);
                        state.autoRange = false;
                        auto.setChecked(false);
                        updateVisible();
                        bar.invalidate();
                    }
                }
            };
            low.addTextChangedListener(watcher);
            high.addTextChangedListener(watcher);
            auto.setOnCheckedChangeListener((v, checked) -> {
                if (syncing) return;
                state.autoRange = checked;
                if (checked) fitVisible();
                sync();
            });
            fitOnce.setOnClickListener(v -> {
                state.autoRange = false;
                fitVisible();
                sync();
            });
            dialog.cancelButton();
            done = dialog.action(R.string.water_done, () -> {
                if (archive != AtomSpectraSpectrogramData.instance.archive()) {
                    dialog.cancel();
                    return;
                }
                if (available && !valid(lowerValue, upperValue)
                        && !(lowerValue == 0 && upperValue == 0 && plot.colorHigh() == 0)) {
                    String error = activity.getString(R.string.spg_invalid);
                    boolean badLow = !validLimit(lowerValue);
                    boolean badHigh = !validLimit(upperValue);
                    low.setError(badLow ? error : null);
                    // If both numbers are representable, the upper limit must
                    // exceed the lower one even after rounding their ratio.
                    high.setError(badHigh || !badLow ? error : null);
                    return;
                }
                // The watcher already applied edits. Preserve full precision for untouched limits.
                committed = true;
                preferences.edit().putBoolean(SpectrogramUIViewState.AUTO_RANGE, state.autoRange)
                        .putBoolean(SpectrogramUIViewState.VISIBLE_CHANNELS, state.visibleChannelsOnly)
                        .putBoolean(Constants.CONFIG.CONF_SPG_BACKGROUND_VISIBLE, state.backgroundVisible)
                        .putString(Constants.CONFIG.CONF_SPG_PALETTE, state.palette)
                        .putString(Constants.CONFIG.CONF_SPG_SCALE, state.scale).apply();
                dialog.dismiss();
            });
            done.setTextColor(0xff68e0ea);
            updateMode();
        }

        TextView choice(LinearLayout row, int title) {
            LinearLayout button = new LinearLayout(activity);
            button.setOrientation(LinearLayout.VERTICAL);
            button.setGravity(Gravity.CENTER_VERTICAL);
            button.setMinimumHeight(dp(48));
            button.setFocusable(true);
            button.setBackgroundResource(R.drawable.spectrogram_choice_background);
            button.setOnClickListener(v -> choose(title));
            TextView label = dialog.text(activity.getString(title), 12);
            label.setTextColor(0xffc1cacd);
            button.addView(label);
            TextView value = dialog.text("", 15);
            value.setTextColor(0xff68e0ea);
            button.addView(value);
            row.addView(button, new LinearLayout.LayoutParams(0, -2, 1));
            return value;
        }

        void choose(int title) {
            boolean cells = title == R.string.display_values, colors = title == R.string.spectrogram_palette;
            int[] names = cells ? SpectrogramDisplay.MODES : colors ? PALETTE_NAMES : SCALE_NAMES;
            int selected = cells ? (state.wantDifference ? 1 : state.projection.mode)
                    : colors ? Arrays.asList(PALETTES).indexOf(state.palette) : Arrays.asList(SCALES).indexOf(state.scale);
            String[] labels = new String[names.length];
            for (int i = 0; i < names.length; i++) labels[i] = activity.getString(names[i]);
            openPicker = title;
            picker = new AlertDialog.Builder(activity).setTitle(title)
                    .setSingleChoiceItems(labels, selected, (d, i) -> {
                        d.dismiss();
                        if (selected == i || archive != AtomSpectraSpectrogramData.instance.archive()) return;
                        if (cells) {
                            activity.display.previewMode(i, original);
                        } else {
                            if (colors) state.palette = PALETTES[i];
                            else state.scale = SCALES[i];
                            plot.refreshColors();
                            bar.invalidate();
                            updateChoices();
                            showScale();
                        }
                    }).setNegativeButton(android.R.string.cancel, null).show();
            picker.setOnDismissListener(d -> {
                if (picker == d) {
                    picker = null;
                    openPicker = 0;
                }
            });
        }

        String dropdown(int value) {
            return activity.getString(R.string.spg_dropdown, activity.getString(value));
        }

        void updateChoices() {
            mode.setText(dropdown(activity.display.modeLabel()));
            palette.setText(signed || waiting ? activity.getString(R.string.display_diverging)
                    : dropdown(PALETTE_NAMES[Arrays.asList(PALETTES).indexOf(state.palette)]));
            View button = (View) palette.getParent();
            button.setEnabled(!signed && !waiting);
            button.setAlpha(signed || waiting ? .6f : 1f);
            scale.setText(dropdown(SCALE_NAMES[Arrays.asList(SCALES).indexOf(state.scale)]));
        }

        void updateMode() {
            boolean pending = state.wantDifference && !state.projection.difference();
            if (projection == state.projection && waiting == pending) return;
            boolean changed = projection != null && projection != state.projection;
            projection = state.projection;
            signed = projection.difference();
            waiting = pending;
            // Until the reference arrives the plot still contains the previous mode's rates.
            for (View control : new View[]{low, high, auto, bar, fitOnce, done}) {
                control.setEnabled(!waiting);
                control.setAlpha(waiting ? .45f : 1);
            }
            done.setText(waiting ? R.string.display_loading : R.string.water_done);
            updateChoices();
            lowLabel.setVisibility(signed ? View.GONE : View.VISIBLE);
            low.setVisibility(signed ? View.GONE : View.VISIBLE);
            if (changed && state.autoRange) fitVisible();
            double max = Math.max(plot.colorHigh(), plot.visibleMaximum());
            bar.max = Math.max(1, Math.min(Float.MAX_VALUE, max * 1.5));
            sync();
        }

        EditText field(LinearLayout row, int label) {
            EditText field = new EditText(activity);
            field.setSingleLine(true);
            field.setTextSize(16);
            field.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
            field.setFilters(new InputFilter[]{(source, start, end, dest, from, to) -> {
                String original = source.subSequence(start, end).toString();
                String inserted = original.replace(',', '.');
                String next = dest.subSequence(0, from) + inserted + dest.subSequence(to, dest.length());
                if (!validInput(next)) return dest.subSequence(from, to);
                return inserted.equals(original) ? null : inserted;
            }});
            field.setContentDescription(activity.getString(label));
            row.addView(field, new LinearLayout.LayoutParams(0, -2, 1));
            return field;
        }

        boolean validLimit(double value) {
            return value >= 0 && value <= Float.MAX_VALUE;
        }

        boolean valid(double a, double b) {
            return validLimit(a) && validLimit(b) && b > a && (float)(a / b) < 1;
        }

        void setLimits(double a, double b) {
            state.colorCeiling = b;
            state.colorBarMinFraction = signed ? 0 : (float)(a / b);
            state.colorBarMaxFraction = 1;
            state.colorFirst = state.colorLast = -1;
            plot.refreshColors();
            showScale();
        }

        void sync() {
            syncing = true;
            lowerValue = signed ? 0 : Math.max(0, plot.colorLow());
            upperValue = Math.max(0, plot.colorHigh());
            low.setError(null);
            high.setError(null);
            low.setText(number(lowerValue));
            high.setText(number(upperValue));
            auto.setChecked(state.autoRange);
            visible.setChecked(state.visibleChannelsOnly);
            updateVisible();
            bar.invalidate();
            syncing = false;
            showScale();
        }

        void updateVisible() {
            visible.setEnabled(state.autoRange && !waiting);
            visible.setAlpha(visible.isEnabled() ? 1f : .45f);
        }

        void resume(Draft draft) {
            activity.display.restoreColors(draft.settings);
            if (state.autoRange) fitVisible();
            updateChoices();
            sync();
            restoreInputs(draft.lower, draft.upper, draft.low, draft.high);
            if (draft.picker != 0) choose(draft.picker);
        }

        void restoreInputs(double lower, double upper, String lowText, String highText) {
            syncing = true;
            lowerValue = lower;
            upperValue = upper;
            low.setText(lowText);
            high.setText(highText);
            syncing = false;
        }

        void restore() {
            if (committed) return;
            if (archive == AtomSpectraSpectrogramData.instance.archive()) activity.display.restoreColors(original);
            else original.restorePreferences();
        }

        final class RangeBar extends View {
            double max;
            final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            final RectF rect = new RectF();
            int handle;
            private Start start;
            private float lastX;

            // Roll back only the current drag. Other edits in the sheet are still pending.
            private final class Start {
                final SpectrogramProjection mode = projection;
                final boolean automatic = state.autoRange;
                final double ceiling = state.colorCeiling;
                final float min = state.colorBarMinFraction, max = state.colorBarMaxFraction;
                final long first = state.colorFirst, last = state.colorLast;
                final double lower = lowerValue, upper = upperValue;
                final String lowText = low.getText().toString(), highText = high.getText().toString();

                void restore() {
                    state.autoRange = automatic;
                    state.colorCeiling = ceiling;
                    state.colorBarMinFraction = min;
                    state.colorBarMaxFraction = max;
                    state.colorFirst = first;
                    state.colorLast = last;
                    plot.refreshColors();
                    sync();
                    restoreInputs(lower, upper, lowText, highText);
                }
            }

            RangeBar() {
                super(SpectrogramColors.this.activity);
                setMinimumHeight(dp(45));
                setContentDescription(activity.getString(R.string.spg_ui_color));
            }

            float left() { return dp(11); }
            float right() { return Math.max(left() + 1, getWidth() - dp(11)); }
            float x(double value) {
                return left() + (right() - left()) * (float)Math.max(0, Math.min(1, value / max));
            }

            @Override protected void onDraw(Canvas c) {
                float y = getHeight() / 2f;
                rect.set(left(), y - dp(4), right(), y + dp(4));
                GradientDrawable drawable = gradient();
                drawable.setBounds((int)rect.left, (int)rect.top, (int)rect.right, (int)rect.bottom);
                drawable.draw(c);
                if (!signed) knob(c, x(Math.max(0, plot.colorLow())), y);
                knob(c, x(plot.colorHigh()), y);
            }

            void knob(Canvas c, float x, float y) {
                rect.set(x - dp(10), y - dp(11), x + dp(10), y + dp(11));
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0xff24343c);
                c.drawRoundRect(rect, dp(2), dp(2), paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(dp(2));
                paint.setColor(0xfff5f6f7);
                c.drawRoundRect(rect, dp(2), dp(2), paint);
            }

            @Override public boolean onTouchEvent(MotionEvent e) {
                int action = e.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    if (!isEnabled()) return false;
                    start = new Start();
                    getParent().requestDisallowInterceptTouchEvent(true);
                    handle = signed || Math.abs(e.getX() - x(plot.colorHigh()))
                            < Math.abs(e.getX() - x(plot.colorLow())) ? 1 : 0;
                    lowFocus();
                }
                if (start == null) return true;
                if (action == MotionEvent.ACTION_CANCEL || e.getPointerCount() > 1 || !isEnabled()
                        || start.mode != projection || archive != AtomSpectraSpectrogramData.instance.archive()) {
                    cancelDrag();
                    return true;
                }
                if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE
                        || action == MotionEvent.ACTION_UP && e.getX() != lastX) {
                    lastX = e.getX();
                    float at = Math.max(0, Math.min(1, (lastX - left()) / (right() - left())));
                    double a = Math.max(0, plot.colorLow()), b = plot.colorHigh();
                    double v = Math.max(max / 1000, Math.round(at * 1000) * max / 1000);
                    if (handle == 0) a = Math.min(v, b * .999);
                    else b = Math.max(a + max / 1000, v);
                    if (valid(a, b)) {
                        state.autoRange = false;
                        setLimits(a, b);
                        sync();
                    }
                }
                if (action == MotionEvent.ACTION_UP) {
                    start = null;
                    getParent().requestDisallowInterceptTouchEvent(false);
                    performClick();
                }
                return true;
            }

            void cancelDrag() {
                if (start == null) return;
                Start previous = start;
                start = null;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                if (previous.mode == state.projection && archive == AtomSpectraSpectrogramData.instance.archive())
                    previous.restore();
            }

            void lowFocus() {
                low.clearFocus();
                high.clearFocus();
            }

            @Override public boolean performClick() { super.performClick(); return true; }
        }
    }

    void close() {
        closed = true;
        handler.removeCallbacksAndMessages(null);
        if (sheet != null && sheet.isShowing()) {
            if (editor.picker != null) editor.picker.dismiss();
            editor.restore();
            sheet.dismiss();
        }
    }
}
