package org.fe57.atomspectra;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.appcompat.widget.AppCompatTextView;
import androidx.core.widget.TextViewCompat;

/** Same modes for the full-screen comparison and the inline slice preview. */
public final class SpectrogramComparison extends LinearLayout {
    enum Mode {
        OVERLAY(R.string.spg_overlay), DIFFERENCE(R.string.spg_difference), SLICE(R.string.event_sliced);
        final int label;
        Mode(int label) { this.label = label; }
    }

    private final float density = getResources().getDisplayMetrics().density;
    private Mode selected;

    public SpectrogramComparison(Context context, AttributeSet attrs) {
        super(context, attrs);
        setOrientation(HORIZONTAL);
        setBaselineAligned(false);
        for (Mode mode : Mode.values()) {
            AppCompatTextView button = new AppCompatTextView(context);
            button.setText(mode.label);
            button.setGravity(Gravity.CENTER);
            button.setFocusable(true);
            // In landscape the preview shares the width with both the chart and the waterfall.
            button.setMaxLines(getResources().getConfiguration().orientation
                    == android.content.res.Configuration.ORIENTATION_LANDSCAPE ? 2 : 1);
            button.setIncludeFontPadding(false);
            TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(button, 10, 14, 1, TypedValue.COMPLEX_UNIT_SP);
            LayoutParams params = new LayoutParams(0, Math.round(44 * density), mode == Mode.SLICE ? .72f : 1);
            int gap = Math.round(2 * density);
            params.setMargins(gap, gap, gap, gap);
            addView(button, params);
        }
    }

    void bind(Mode initial, ProgressCallback<Mode> listener) {
        for (Mode mode : Mode.values()) {
            getChildAt(mode.ordinal()).setOnClickListener(v -> {
                select(mode);
                listener.accept(mode);
            });
        }
        select(initial);
    }

    void select(Mode mode) {
        if (selected == mode) return;
        selected = mode;
        for (int i = 0; i < getChildCount(); i++) {
            TextView button = (TextView) getChildAt(i);
            boolean active = i == mode.ordinal();
            button.setSelected(active);
            GradientDrawable shape = new GradientDrawable();
            shape.setCornerRadius(9 * density);
            shape.setColor(active ? 0xff195157 : 0xff22292c);
            button.setBackground(shape);
            button.setTextColor(active ? 0xff68e0ea : 0xffb5c3c9);
        }
    }
}
