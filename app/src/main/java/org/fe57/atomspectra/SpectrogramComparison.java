package org.fe57.atomspectra;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.appcompat.widget.AppCompatTextView;

/** Same modes for the full-screen comparison and the inline slice preview. */
public final class SpectrogramComparison extends LinearLayout {
    enum Mode {
        OVERLAY(R.string.spv_both), DIFFERENCE(R.string.spv_difference),
        SLICE(R.string.event_sliced), BACKGROUND(R.string.event_bg);
        final int label;
        Mode(int label) { this.label = label; }
    }

    private final float density = getResources().getDisplayMetrics().density;
    private Mode selected;
    private final TextView picker;
    private android.app.AlertDialog choices;
    private static final Mode[] ORDER = {Mode.OVERLAY, Mode.SLICE, Mode.BACKGROUND, Mode.DIFFERENCE};

    View button(Mode mode) {
        for (int i = 0; i < ORDER.length; i++) if (ORDER[i] == mode) return getChildAt(i);
        throw new IllegalArgumentException("Unknown comparison mode");
    }

    public SpectrogramComparison(Context context, AttributeSet attrs) {
        super(context, attrs);
        setOrientation(HORIZONTAL);
        setBaselineAligned(false);
        for (Mode mode : ORDER) {
            AppCompatTextView button = new AppCompatTextView(context);
            button.setText(mode.label);
            button.setGravity(Gravity.CENTER);
            button.setFocusable(true);
            button.setMaxLines(1);
            button.setEllipsize(android.text.TextUtils.TruncateAt.END);
            button.setIncludeFontPadding(false);
            button.setTextSize(13);
            LayoutParams params = new LayoutParams(0, Math.round(48 * density), 1);
            addView(button, params);
        }
        picker = new AppCompatTextView(context);
        picker.setTextSize(14);
        picker.setTextColor(0xff68e0ea);
        picker.setBackgroundColor(0xff19262c);
        picker.setGravity(Gravity.CENTER);
        picker.setMaxLines(2);
        picker.setFocusable(true);
        picker.setOnClickListener(v -> showChoices());
        addView(picker, new LayoutParams(0, Math.round(48 * density), 1));
    }

    private void showChoices() {
        String[] names = new String[ORDER.length];
        int current = 0;
        for (int i = 0; i < ORDER.length; i++) {
            names[i] = getContext().getString(ORDER[i].label);
            if (ORDER[i] == selected) current = i;
        }
        choices = new android.app.AlertDialog.Builder(getContext()).setTitle(R.string.comparison_title)
                .setSingleChoiceItems(names, current, (dialog, index) -> {
                    dialog.dismiss();
                    button(ORDER[index]).performClick();
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    @Override protected void onDetachedFromWindow() {
        if (choices != null) choices.dismiss();
        choices = null;
        super.onDetachedFromWindow();
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        float needed = 48 * density;
        for (int i = 0; i < ORDER.length; i++) {
            TextView label = (TextView) getChildAt(i);
            needed = Math.max(needed, label.getPaint().measureText(label.getText().toString()) + 16 * density);
        }
        boolean compact = MeasureSpec.getMode(widthSpec) != MeasureSpec.UNSPECIFIED
                && MeasureSpec.getSize(widthSpec) < needed * ORDER.length;
        for (int i = 0; i < ORDER.length; i++) getChildAt(i).setVisibility(compact ? GONE : VISIBLE);
        picker.setVisibility(compact ? VISIBLE : GONE);
        super.onMeasure(widthSpec, heightSpec);
    }

    void bind(Mode initial, ProgressCallback<Mode> listener) {
        for (int i = 0; i < ORDER.length; i++) {
            Mode mode = ORDER[i];
            getChildAt(i).setOnClickListener(v -> {
                select(mode);
                listener.accept(mode);
            });
        }
        select(initial);
    }

    void select(Mode mode) {
        if (selected == mode) return;
        selected = mode;
        picker.setText(getContext().getString(R.string.spg_dropdown, getContext().getString(mode.label)));
        picker.setContentDescription(getContext().getString(R.string.comparison_title) + " · "
                + getContext().getString(mode.label));
        for (int i = 0; i < ORDER.length; i++) {
            TextView button = (TextView) getChildAt(i);
            boolean active = ORDER[i] == mode;
            button.setSelected(active);
            GradientDrawable shape = new GradientDrawable();
            shape.setColor(active ? 0xff19262c : 0xff101416);
            button.setBackground(shape);
            if (active && android.os.Build.VERSION.SDK_INT >= 23) {
                android.graphics.drawable.LayerDrawable underline = new android.graphics.drawable.LayerDrawable(
                        new android.graphics.drawable.Drawable[]{shape, new android.graphics.drawable.ColorDrawable(0xff33b5e5)});
                underline.setLayerHeight(1, Math.max(1, Math.round(2 * density)));
                underline.setLayerGravity(1, Gravity.BOTTOM | Gravity.FILL_HORIZONTAL);
                button.setBackground(underline);
            }
            button.setTextColor(active ? 0xff68e0ea : 0xffb5c3c9);
        }
    }
}
