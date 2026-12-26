package org.fe57.atomspectra;

import android.app.Activity;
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
import java.util.Locale;

/** Color limits and the temporary color editor. All limits are in count-rate units. */
final class SpectrogramColors {
    private final Activity activity;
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

    SpectrogramColors(Activity activity, AtomSpectraSpectrogramView plot, SpectrogramNavigator navigator) {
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
        final SpectrogramArchive archive = AtomSpectraSpectrogramData.instance.archive();
        final double lower, upper;
        final String low, high, scale;
        final boolean auto, visible;

        Draft(Editor e, SpectrogramUIViewState state) {
            lower = e.lowerValue;
            upper = e.upperValue;
            low = e.low == null ? null : e.low.getText().toString();
            high = e.high.getText().toString();
            scale = state.scale;
            auto = state.autoRange;
            visible = state.visibleChannelsOnly;
        }
    }

    Draft retain() {
        return sheet != null && sheet.isShowing() ? new Draft(editor, state) : null;
    }

    void colorOptions() { colorOptions(null); }

    void colorOptions(Draft draft) {
        if (draft != null && draft.archive != AtomSpectraSpectrogramData.instance.archive()) return;
        if (closed || editing || plot.getSnapshot() == null) return;
        editing = true;
        handler.removeCallbacks(fit);
        sheet = new SpectrogramSheet(activity, R.string.spg_ui_color, true);
        editor = new Editor(sheet);
        Editor opened = editor;
        if (draft != null) editor.resume(draft);
        sheet.setOnCancelListener(d -> opened.restore());
        sheet.setOnDismissListener(d -> {
            editing = false;
            editor = null;
            sheet = null;
            showScale();
            viewportChanged();
        });
        sheet.show();
    }

    private final class Editor {
        final SpectrogramSheet dialog;
        final double oldCeiling = state.colorCeiling;
        final float oldLow = state.colorBarMinFraction, oldHigh = state.colorBarMaxFraction;
        final long oldFirst = state.colorFirst, oldLast = state.colorLast;
        final boolean oldAuto = state.autoRange, signed = state.projection.difference();
        final String oldScale = state.scale;
        final EditText low, high;
        final CheckBox auto, visible;
        final boolean oldVisible = state.visibleChannelsOnly;
        final TextView scale, fitOnce;
        final RangeBar bar;
        final double ceiling;
        // Keep the original precision of each limit until that field is edited.
        double lowerValue, upperValue;
        boolean syncing, committed;

        Editor(SpectrogramSheet dialog) {
            this.dialog = dialog;
            double max = Math.max(plot.colorHigh(), plot.visibleMaximum());
            ceiling = Math.max(1, Math.min(Float.MAX_VALUE, max * 1.5));
            LinearLayout row = dialog.row();
            low = signed ? null : field(row, R.string.water_low);
            high = field(row, R.string.water_high);
            row.addView(dialog.text(activity.getString(R.string.water_cps), 14), -2, -2);
            bar = new RangeBar(ceiling, signed);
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
            dialog.add(visible);
            ((LinearLayout.LayoutParams) visible.getLayoutParams()).setMarginStart(dp(18));
            visible.setChecked(oldVisible);
            visible.setOnCheckedChangeListener((v, checked) -> {
                if (syncing) return;
                state.visibleChannelsOnly = checked;
                if (state.autoRange) fitVisible();
                sync();
            });
            LinearLayout options = dialog.row();
            fitOnce = dialog.text(activity.getString(R.string.water_once), 14);
            scale = dialog.text("", 14);
            for (TextView button : new TextView[]{fitOnce, scale}) {
                button.setTextColor(0xff68e0ea);
                button.setGravity(button == fitOnce ? Gravity.START | Gravity.CENTER_VERTICAL : Gravity.END | Gravity.CENTER_VERTICAL);
                button.setFocusable(true);
                button.setBackgroundResource(android.R.drawable.list_selector_background);
                options.addView(button, new LinearLayout.LayoutParams(0, dp(44), 1));
            }
            sync();
            TextWatcher watcher = new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
                @Override public void afterTextChanged(Editable s) {
                    if (syncing) return;
                    if (low != null && s == low.getText()) lowerValue = parse(low);
                    else upperValue = parse(high);
                    if (valid(lowerValue, upperValue)) {
                        setLimits(lowerValue, upperValue);
                        state.autoRange = false;
                        auto.setChecked(false);
                        bar.invalidate();
                    }
                }
            };
            if (low != null) low.addTextChangedListener(watcher);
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
            scale.setOnClickListener(v -> {
                state.scale = AtomSpectraSpectrogramView.SCALE_SQRT.equals(state.scale)
                        ? AtomSpectraSpectrogramView.SCALE_LOG
                        : AtomSpectraSpectrogramView.SCALE_LOG.equals(state.scale)
                        ? AtomSpectraSpectrogramView.SCALE_LIN : AtomSpectraSpectrogramView.SCALE_SQRT;
                plot.refreshColors();
                sync();
            });
            dialog.cancelButton();
            dialog.accept(R.string.water_done, () -> {
                if (!valid(lowerValue, upperValue)) {
                    high.setError(activity.getString(R.string.spg_invalid));
                    return;
                }
                // The watcher already applied edits. Preserve full precision for untouched limits.
                committed = true;
                preferences.edit().putBoolean(SpectrogramUIViewState.AUTO_RANGE, state.autoRange)
                        .putBoolean(SpectrogramUIViewState.VISIBLE_CHANNELS, state.visibleChannelsOnly)
                        .putString(Constants.CONFIG.CONF_SPG_SCALE, state.scale).apply();
                dialog.dismiss();
            });
        }

        EditText field(LinearLayout row, int label) {
            TextView title = dialog.text(activity.getString(label), 14);
            row.addView(title, -2, -2);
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

        boolean valid(double a, double b) {
            return a >= 0 && b > a && b <= Float.MAX_VALUE && (float)(a / b) < 1;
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
            if (low != null) low.setText(number(lowerValue));
            high.setText(number(upperValue));
            auto.setChecked(state.autoRange);
            visible.setEnabled(state.autoRange);
            visible.setAlpha(state.autoRange ? 1f : .45f);
            scale.setText(AtomSpectraSpectrogramView.SCALE_SQRT.equals(state.scale) ? R.string.water_scale_sqrt
                    : AtomSpectraSpectrogramView.SCALE_LOG.equals(state.scale) ? R.string.water_scale_log : R.string.water_scale_linear);
            bar.invalidate();
            syncing = false;
            showScale();
        }

        void resume(Draft draft) {
            state.visibleChannelsOnly = draft.visible;
            state.scale = draft.scale;
            state.autoRange = draft.auto;
            if (draft.auto) fitVisible();
            else if (valid(draft.lower, draft.upper)) setLimits(draft.lower, draft.upper);
            plot.refreshColors();
            sync();
            syncing = true;
            visible.setChecked(draft.visible);
            lowerValue = draft.lower;
            upperValue = draft.upper;
            if (low != null) low.setText(draft.low);
            high.setText(draft.high);
            syncing = false;
        }

        void restore() {
            if (committed) return;
            state.colorCeiling = oldCeiling;
            state.colorBarMinFraction = oldLow;
            state.colorBarMaxFraction = oldHigh;
            state.colorFirst = oldFirst;
            state.colorLast = oldLast;
            state.autoRange = oldAuto;
            state.visibleChannelsOnly = oldVisible;
            state.scale = oldScale;
            plot.refreshColors();
        }

        final class RangeBar extends View {
            final double max;
            final boolean symmetric;
            final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            final RectF rect = new RectF();
            int handle;

            RangeBar(double max, boolean symmetric) {
                super(SpectrogramColors.this.activity);
                this.max = max;
                this.symmetric = symmetric;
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
                if (!symmetric) knob(c, x(Math.max(0, plot.colorLow())), y);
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
                float at = Math.max(0, Math.min(1, (e.getX() - left()) / (right() - left())));
                if (action == MotionEvent.ACTION_DOWN) {
                    getParent().requestDisallowInterceptTouchEvent(true);
                    handle = symmetric || Math.abs(e.getX() - x(plot.colorHigh()))
                            < Math.abs(e.getX() - x(plot.colorLow())) ? 1 : 0;
                    lowFocus();
                }
                if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
                    double a = Math.max(0, plot.colorLow()), b = plot.colorHigh();
                    double v = Math.max(max / 1000, Math.round(at * 1000) * max / 1000);
                    if (handle == 0) a = Math.min(v, b * .999);
                    else b = Math.max(a + max / 1000, v);
                    if (valid(a, b)) {
                        state.autoRange = false;
                        setLimits(a, b);
                        sync();
                    }
                    return true;
                }
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    getParent().requestDisallowInterceptTouchEvent(false);
                    if (action == MotionEvent.ACTION_UP) performClick();
                }
                return true;
            }

            void lowFocus() {
                if (low != null) low.clearFocus();
                high.clearFocus();
            }

            @Override public boolean performClick() { super.performClick(); return true; }
        }
    }

    void close() {
        closed = true;
        handler.removeCallbacksAndMessages(null);
        if (sheet != null && sheet.isShowing()) {
            editor.restore();
            sheet.dismiss();
        }
    }
}
