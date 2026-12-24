package org.fe57.atomspectra;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Full-window list of spectrogram commands and immediate switches. */
final class SpectrogramMenu extends Dialog {
    private final Activity owner;
    private final LinearLayout rows;

    SpectrogramMenu(Activity owner) {
        super(owner);
        this.owner = owner;
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout shell = column();
        shell.setBackgroundColor(0xff272727);
        LinearLayout header = new LinearLayout(owner);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(12), 0, 0, 0);
        TextView title = text(owner.getString(R.string.spectrogram_menu), 18, 0xfff1f3f4);
        header.addView(title, new LinearLayout.LayoutParams(0, -1, 1));
        ImageView close = icon(R.drawable.ic_smenu_close);
        close.setContentDescription(owner.getString(android.R.string.cancel));
        close.setPadding(dp(10), dp(10), dp(10), dp(10));
        close.setOnClickListener(v -> dismiss());
        header.addView(close, dp(48), dp(48));
        shell.addView(header, -1, dp(44));
        View accent = new View(owner);
        accent.setBackgroundColor(0xff33b5e5);
        shell.addView(accent, -1, dp(2));
        ScrollView scroll = new ScrollView(owner);
        scroll.setScrollbarFadingEnabled(false);
        rows = column();
        scroll.addView(rows);
        shell.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(shell);
        getWindow().setBackgroundDrawable(new ColorDrawable(Color.rgb(39, 39, 39)));
    }

    @Override public void show() {
        super.show();
        getWindow().setLayout(-1, -1);
    }

    private int dp(int n) { return Math.round(n * owner.getResources().getDisplayMetrics().density); }
    private LinearLayout column() {
        LinearLayout v = new LinearLayout(owner);
        v.setOrientation(LinearLayout.VERTICAL);
        return v;
    }
    private TextView text(CharSequence label, int size, int color) {
        TextView v = new TextView(owner);
        v.setText(label);
        v.setTextSize(size);
        v.setTextColor(color);
        v.setGravity(Gravity.CENTER_VERTICAL);
        return v;
    }
    private ImageView icon(int resource) {
        ImageView v = new ImageView(owner);
        v.setImageResource(resource);
        v.setColorFilter(0xffd5e0e5);
        v.setScaleType(ImageView.ScaleType.FIT_CENTER);
        return v;
    }

    void action(int icon, int title, CharSequence value, Runnable run) {
        row(icon, title, value, null, true, run);
    }

    void toggle(int icon, int title, boolean checked, Runnable run) {
        row(icon, title, null, checked, true, run);
    }

    void row(int icon, int title, CharSequence value, Boolean checked, boolean enabled, Runnable run) {
        LinearLayout line = new LinearLayout(owner);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setPadding(dp(12), 0, dp(12), 0);
        TypedValue attr = new TypedValue();
        if (owner.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, attr, true))
            line.setBackgroundResource(attr.resourceId);
        line.addView(icon(icon), dp(19), dp(19));
        TextView label = text(owner.getString(title), 14, 0xffe6e8e9);
        label.setPadding(dp(12), 0, dp(6), 0);
        line.addView(label, new LinearLayout.LayoutParams(0, -1, 1));
        if (checked != null) {
            android.widget.CheckBox box = new android.widget.CheckBox(owner);
            box.setClickable(false);
            box.setFocusable(false);
            box.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            box.setChecked(checked);
            box.setButtonTintList(android.content.res.ColorStateList.valueOf(0xff68e0ea));
            line.addView(box, dp(32), -2);
            line.setContentDescription(owner.getString(title));
            line.setAccessibilityDelegate(new View.AccessibilityDelegate() {
                @Override public void onInitializeAccessibilityNodeInfo(View host, android.view.accessibility.AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(host, info);
                    info.setClassName("android.widget.CheckBox");
                    info.setCheckable(true);
                    info.setChecked(box.isChecked());
                }
            });
            line.setOnClickListener(v -> {
                run.run();
                box.setChecked(!box.isChecked());
            });
        } else {
            if (value != null && value.length() > 0) {
                TextView detail = text(value, 12, 0xff68e0ea);
                detail.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
                detail.setMaxLines(2);
                line.addView(detail, -2, -1);
            }
            line.setOnClickListener(v -> { dismiss(); run.run(); });
        }
        line.setEnabled(enabled);
        if (!enabled) line.setAlpha(.45f);
        rows.addView(line, -1, dp(46));
        View divider = new View(owner);
        divider.setBackgroundColor(0xff505050);
        rows.addView(divider, -1, Math.max(1, dp(1)));
    }
}
