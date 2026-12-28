package org.fe57.atomspectra;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Small, title-divided dialogs in the same style as the recording picker. */
final class SpectrogramSheet extends Dialog {
    private final LinearLayout body, actions;
    private final Activity owner;
    private final boolean bottom;

    SpectrogramSheet(Activity owner, int title) { this(owner, title, false); }

    SpectrogramSheet(Activity owner, int title, boolean bottom) {
        super(owner);
        this.owner = owner;
        this.bottom = bottom;
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        setCanceledOnTouchOutside(true);
        LinearLayout shell = column();
        shell.setBackgroundColor(0xff272727);
        TextView header = text(owner.getString(title), 18);
        header.setPadding(dp(14),dp(14),dp(14),dp(12));
        shell.addView(header, -1, -2);
        View divider = new View(owner);
        divider.setBackgroundColor(0xff33b5e5);
        shell.addView(divider,-1,dp(2));
        ScrollView scroll = new ScrollView(owner);
        body = column();
        body.setPadding(dp(14),dp(10),dp(14),dp(10));
        scroll.addView(body);
        shell.addView(scroll, new LinearLayout.LayoutParams(-1,-2,1));
        actions = new LinearLayout(owner);
        actions.setBackgroundColor(0xff505050);
        actions.setPadding(0,1,0,0);
        shell.addView(actions,-1,-2);
        setContentView(shell);
        Window window = getWindow();
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        if (bottom) {
            window.setGravity(Gravity.BOTTOM);
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        } else window.setDimAmount(.53f);
    }

    @Override public void show() {
        super.show();
        int width = owner.getWindow().getDecorView().getWidth();
        getWindow().setLayout(width > 0 ? Math.min(dp(480),width-(bottom ? 0 : dp(24))) : -1,-2);
    }

    int dp(int value) { return Math.round(value * owner.getResources().getDisplayMetrics().density); }

    private LinearLayout column() {
        LinearLayout v = new LinearLayout(owner);
        v.setOrientation(LinearLayout.VERTICAL);
        return v;
    }

    TextView text(CharSequence label, int size) {
        TextView t = new TextView(owner);
        t.setTextSize(size);
        t.setTextColor(0xffebedef);
        t.setText(label);
        t.setGravity(Gravity.CENTER_VERTICAL);
        return t;
    }

    void add(View v) { body.addView(v,-1,-2); }

    TextView note(CharSequence message) {
        TextView t = text(message,12);
        t.setPadding(0,dp(4),0,dp(4));
        t.setTextColor(0xffc1cacd);
        add(t);
        return t;
    }

    LinearLayout row() {
        LinearLayout r = new LinearLayout(owner);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setMinimumHeight(dp(46));
        add(r);
        return r;
    }

    EditText field(int title, String value, int type) {
        LinearLayout r = row();
        String label = owner.getString(title);
        r.addView(text(label,14),new LinearLayout.LayoutParams(0,-2,1));
        EditText e = new EditText(owner);
        e.setSingleLine();
        e.setTextSize(16);
        if ((type & InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_NUMBER)
            SpectrogramDialogs.numberInput(e, type);
        else e.setInputType(type);
        e.setText(value);
        e.setContentDescription(label);
        e.setSelectAllOnFocus(true);
        e.setMinWidth(dp(132));
        e.setMaxWidth(dp(206));
        r.addView(e,-2,-2);
        return e;
    }

    TextView action(int id, Runnable run) {
        TextView t = text(owner.getString(id),14);
        t.setGravity(Gravity.CENTER);
        t.setBackgroundColor(0xff272727);
        t.setFocusable(true);
        t.setOnClickListener(v -> run.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,dp(46),1);
        if (actions.getChildCount()>0) lp.leftMargin = 1;
        actions.addView(t,lp);
        return t;
    }

    void cancelButton() { action(android.R.string.cancel,this::cancel); }

    void accept(int id, Runnable run) { action(id,run).setTextColor(0xff68e0ea); }

    TextView option(int id, Runnable run) {
        TextView v = text(owner.getString(id),14);
        v.setMinimumHeight(dp(44));
        v.setBackgroundResource(android.R.drawable.list_selector_background);
        v.setPadding(dp(5),0,dp(5),0);
        v.setFocusable(true);
        v.setOnClickListener(b -> { dismiss(); run.run(); });
        add(v);
        View rule = new View(owner);
        rule.setBackgroundColor(0xff464646);
        body.addView(rule,-1,1);
        return v;
    }
}
