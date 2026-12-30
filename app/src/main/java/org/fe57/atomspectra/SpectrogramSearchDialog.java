package org.fe57.atomspectra;

import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;

import org.fe57.atomspectra.SpectrogramEventFrame.Interval;
import org.fe57.atomspectra.SpectrogramEventSearch.Hit;
import org.fe57.atomspectra.SpectrogramEventSearch.Options;
import org.fe57.atomspectra.SpectrogramEvents.Group;

import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Locale;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** A search is started only by an explicit command. State follows the archive across rotations. */
final class SpectrogramSearchDialog {
    private static final int CYAN = 0xff68e0ea, GOLD = 0xffffcc66, TEXT = 0xfff1f5f6,
            MUTED = 0xffb5c3c9, PANEL = 0xff1a2024, MATCH = -1, WRAP = -2;
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final String GROUPING = "spg_group_bursts", GAP = "spg_burst_gap_seconds";
    private static final int[] GAPS = {10, 30, 60, 120, 300, 600};

    static final class State {
        private SpectrogramSearchDialog listener;
        private CancellationToken pending;
        private SpectrogramEventSearch result;
        private boolean editing, fast = true, slow = true, slice;
        private int sensitivity = 1, percent, count, filter, position, top;
        private long elapsed;
        private String error;
        private Hit selected, graph;
        private int point = -1;
        private SpectrogramEvents events;
        private List<Hit> route;
        private int cursor;
        private boolean reveal;
        private boolean grouping = true;
        private boolean choosingGap;
        private String gapDraft;
        private int interval = SpectrogramEvents.DEFAULT_GAP_SECONDS;
        SpectrogramCompareDialog.State comparison;
        boolean comparisonShowing;

        private int gap() { return grouping ? interval : 0; }

        Hit current() { return route == null ? null : route.get(cursor); }
        int index() { return cursor; }
        int count() { return route == null ? 0 : route.size(); }

        void setRoute(SpectrogramEvents events, int filter, Hit anchor) {
            this.filter = filter;
            route = events.filtered(filter);
            cursor = route.indexOf(anchor);
            if (cursor < 0) route = null;
        }

        Hit move(int by) {
            if (route == null || cursor + by < 0 || cursor + by >= route.size()) return null;
            cursor += by;
            selected = current();
            reveal = true;
            return selected;
        }

        private void run(Context context, SpectrogramArchive source, Options options, int gap) {
            CancellationToken token = new CancellationToken();
            pending = token;
            percent = count = 0;
            error = null;
            editing = false;
            long start = SystemClock.elapsedRealtime();
            AtomSpectraLog.action(context, LogTag.SPECTROGRAM_ACT, "Search rows " + (options.first + 1)
                    + "-" + (options.last + 1) + ", bursts=" + options.bursts + ", growth=" + options.growth
                    + ", sensitivity=" + options.sensitivity + ", grouping seconds=" + gap);
            WORKER.execute(() -> {
                SpectrogramEventSearch search = new SpectrogramEventSearch(options);
                try {
                    search.scan(source, token, (progress, found) -> MAIN.post(() -> {
                        if (pending != token) return;
                        percent = progress;
                        count = found;
                        if (listener != null) listener.progress();
                    }));
                    SpectrogramEvents grouped = new SpectrogramEvents(search.hits, gap);
                    MAIN.post(() -> {
                        if (pending != token) return;
                        pending = null;
                        result = search;
                        events = grouped;
                        route = null;
                        reveal = false;
                        selected = null;
                        filter = position = top = 0;
                        elapsed = SystemClock.elapsedRealtime() - start;
                        AtomSpectraLog.event(context, LogTag.SPECTROGRAM_ACT, "Search completed in "
                                + elapsed + " ms, events=" + search.hits.size());
                        if (listener != null) listener.render();
                    });
                } catch (IOException | RuntimeException e) {
                    MAIN.post(() -> {
                        if (pending != token) return;
                        pending = null;
                        error = context.getString(R.string.spectrogram_load_error, e.getMessage());
                        editing = true;
                        AtomSpectraLog.error(context, LogTag.SPECTROGRAM_ACT, "Event search", e);
                        if (listener != null) listener.render();
                    });
                }
            });
        }
    }

    final State state;
    private final AtomSpectraSpectrogram activity;
    private final SpectrogramArchive archive;
    private final SpectrogramNavigator navigator;
    private final Dialog dialog;
    private final LinearLayout root;
    private final SimpleDateFormat date = new SimpleDateFormat("dd.MM HH:mm:ss", Locale.getDefault());
    private TextView progressLabel;
    private ProgressBar bar;
    private ListView list;
    private SpectrogramCompareDialog comparison;
    private Dialog trendDialog;
    private AlertDialog gapDialog;
    private EditText gapInput;
    private Runnable refreshGap;
    private SpectrogramTrendView trendView;
    private boolean rotating;

    SpectrogramSearchDialog(AtomSpectraSpectrogram activity, SpectrogramArchive archive, SpectrogramNavigator navigator) {
        this.activity = activity;
        this.archive = archive;
        this.navigator = navigator;
        if (archive.search == null) {
            archive.search = new State();
            android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(activity);
            archive.search.grouping = prefs.getBoolean(GROUPING, true);
            archive.search.interval = Math.max(1, prefs.getInt(GAP, SpectrogramEvents.DEFAULT_GAP_SECONDS));
        }
        state = archive.search;
        dialog = new Dialog(activity);
        root = column();
        root.setBackgroundColor(0xff0a0d10);
    }

    void show() {
        state.listener = this;
        dialog.setOnDismissListener(d -> detach());
        dialog.setOnCancelListener(d -> stop());
        render();
        showFullScreen(dialog, root);
        if (state.choosingGap && refreshGap != null) {
            if (state.gapDraft == null) chooseGap(refreshGap);
            else {
                customGap(refreshGap);
                gapInput.setText(state.gapDraft);
            }
            state.choosingGap = false;
            state.gapDraft = null;
        }
        if (state.graph != null) showTrend(state.graph);
        if (state.comparisonShowing && state.comparison != null) showComparison();
    }

    State retain() {
        state.choosingGap = gapDialog != null && gapDialog.isShowing();
        state.gapDraft = state.choosingGap && gapInput != null ? gapInput.getText().toString() : null;
        if (comparison != null && comparison.visible()) {
            state.comparison = comparison.retain();
            state.comparisonShowing = true;
        }
        return state;
    }

    boolean visible() { return dialog.isShowing(); }

    void close(boolean rotating) {
        this.rotating = rotating;
        detach();
        dialog.dismiss();
    }

    private void savePosition() {
        if (list != null && list.getChildCount() > 0) {
            state.position = list.getFirstVisiblePosition();
            state.top = list.getChildAt(0).getTop();
        }
    }

    private void detach() {
        if (gapDialog != null) gapDialog.dismiss();
        if (comparison != null) {
            state.comparisonShowing = rotating && comparison.visible();
            comparison.close();
            comparison = null;
        }
        if (trendDialog != null) {
            if (rotating) state.point = trendView.selected();
            trendDialog.setOnDismissListener(null);
            trendDialog.dismiss();
            trendDialog = null;
        }
        if (state.listener != this) return;
        savePosition();
        state.listener = null;
        if (!rotating) {
            stop();
            state.graph = null;
            state.point = -1;
            state.editing = false;
            activity.updateEventNavigation();
        }
    }

    private void stop() {
        if (state.pending == null) return;
        state.pending.cancel();
        state.pending = null;
        AtomSpectraLog.action(activity, LogTag.SPECTROGRAM_ACT, "Cancel event search");
    }

    private int dp(int size) {
        return Math.round(size * activity.getResources().getDisplayMetrics().density);
    }

    private String str(int id, Object... args) {
        return args.length == 0 ? activity.getString(id) : activity.getString(id, args);
    }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(activity);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private TextView label(String value, int size, int color) {
        TextView t = new TextView(activity);
        t.setText(value);
        t.setTextColor(color);
        t.setTextSize(size);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setPadding(dp(10), dp(4), dp(10), dp(4));
        return t;
    }

    private TextView button(LinearLayout parent, String title, boolean primary, Runnable command) {
        TextView t = label(title, 15, primary ? 0xff082125 : CYAN);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(primary ? CYAN : 0xff243036);
        bg.setCornerRadius(dp(9));
        t.setBackground(bg);
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(dp(48));
        t.setFocusable(true);
        t.setOnClickListener(v -> command.run());
        LinearLayout.LayoutParams lp = parent.getOrientation() == LinearLayout.VERTICAL
                ? new LinearLayout.LayoutParams(MATCH, WRAP) : new LinearLayout.LayoutParams(0, WRAP, 1);
        lp.setMargins(dp(3), dp(3), dp(3), dp(3));
        parent.addView(t, lp);
        return t;
    }

    private void header(String text) {
        header(text, null);
    }

    private void header(String text, String detail) {
        LinearLayout row = new LinearLayout(activity);
        row.setBackgroundColor(PANEL);
        TextView title = label(text, 20, TEXT);
        title.setMinHeight(dp(50));
        if (detail == null) row.addView(title, new LinearLayout.LayoutParams(0, WRAP, 1));
        else {
            row.addView(title, WRAP, WRAP);
            row.addView(label(detail, 14, MUTED), new LinearLayout.LayoutParams(0, WRAP, 1));
            row.setGravity(Gravity.CENTER_VERTICAL);
        }
        TextView close = label("×", 24, MUTED);
        close.setGravity(Gravity.CENTER);
        close.setContentDescription(str(android.R.string.cancel));
        close.setFocusable(true);
        close.setOnClickListener(v -> {
            if (state.pending != null) { stop(); render(); }
            else if (state.editing && state.result != null) { state.editing = false; render(); }
            else close(false);
        });
        row.addView(close, dp(48), dp(50));
        root.addView(row, MATCH, WRAP);
    }

    private void render() {
        if (AtomSpectraSpectrogramData.instance.archive() != archive) { close(false); return; }
        root.removeAllViews();
        list = null;
        if (state.pending != null) {
            header(str(R.string.search_running));
            LinearLayout body = column();
            body.setGravity(Gravity.CENTER);
            body.setPadding(dp(20), 0, dp(20), 0);
            progressLabel = label("", 18, TEXT);
            body.addView(progressLabel);
            bar = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
            body.addView(bar, MATCH, dp(40));
            root.addView(body, new LinearLayout.LayoutParams(MATCH, 0, 1));
            progress();
            LinearLayout footer = new LinearLayout(activity);
            button(footer, str(android.R.string.cancel), false, () -> { stop(); render(); });
            root.addView(footer);
        } else if (state.result == null || state.editing) options();
        else results();
    }

    private void progress() {
        bar.setProgress(state.percent);
        progressLabel.setText(str(R.string.search_progress, state.percent, state.count));
    }

    private String duration(int seconds) {
        return seconds % 60 == 0 ? str(R.string.search_gap_minutes, seconds / 60)
                : str(R.string.search_gap_seconds, seconds);
    }

    private void chooseGap(Runnable update) {
        gapInput = null;
        String[] labels = new String[GAPS.length + 1];
        int selected = GAPS.length;
        for (int i = 0; i < GAPS.length; i++) {
            labels[i] = duration(GAPS[i]);
            if (state.interval == GAPS[i]) selected = i;
        }
        labels[GAPS.length] = str(R.string.search_gap_custom);
        gapDialog = new AlertDialog.Builder(activity).setTitle(R.string.search_gap_title)
                .setSingleChoiceItems(labels, selected, (d, index) -> {
                    d.dismiss();
                    if (index == GAPS.length) customGap(update);
                    else {
                        state.interval = GAPS[index];
                        update.run();
                    }
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private void customGap(Runnable update) {
        EditText input = new EditText(activity);
        SpectrogramDialogs.numberInput(input, android.text.InputType.TYPE_CLASS_NUMBER);
        input.setText(String.format(Locale.getDefault(), "%d", state.interval));
        input.setSelectAllOnFocus(true);
        LinearLayout box = column();
        box.setPadding(dp(18), dp(8), dp(18), 0);
        box.addView(input, MATCH, WRAP);
        AlertDialog editor = new AlertDialog.Builder(activity).setTitle(R.string.search_gap_input)
                .setView(box).setPositiveButton(android.R.string.ok, null)
                .setNegativeButton(android.R.string.cancel, null).create();
        gapDialog = editor;
        gapInput = input;
        editor.setOnShowListener(d -> {
            View ok = editor.getButton(AlertDialog.BUTTON_POSITIVE);
            ok.setOnClickListener(v -> {
                try {
                    int seconds = Integer.parseInt(input.getText().toString().trim());
                    if (seconds < 1) throw new NumberFormatException();
                    state.interval = seconds;
                    editor.dismiss();
                    update.run();
                } catch (NumberFormatException invalid) {
                    input.setError(str(R.string.search_gap_invalid));
                }
            });
            input.setOnEditorActionListener((v, action, event) -> ok.performClick());
            input.requestFocus();
        });
        if (editor.getWindow() != null) editor.getWindow().setSoftInputMode(
                android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        editor.show();
    }

    private boolean regroupOnly(long first, long last) {
        if (state.result == null || !state.fast || state.events.gapSeconds == state.gap()) return false;
        Options o = state.result.options;
        return o.bursts && o.growth == state.slow && o.sensitivity == state.sensitivity
                && o.slice == state.slice && (state.slice ? o.first == first && o.last == last
                : o.last + 1 == archive.total);
    }

    private void options() {
        header(str(R.string.search_title));
        if (state.error != null) root.addView(label(state.error, 14, GOLD));
        View form = activity.getLayoutInflater().inflate(R.layout.spectrogram_search_options, root, false);
        root.addView(form, new LinearLayout.LayoutParams(MATCH, 0, 1));
        CheckBox fast = form.findViewById(R.id.searchBursts), slow = form.findViewById(R.id.searchGrowth);
        fast.setChecked(state.fast);
        slow.setChecked(state.slow);
        RadioGroup sensitivity = form.findViewById(R.id.searchSensitivity);
        if (activity.getResources().getConfiguration().screenWidthDp < 360 ||
                activity.getResources().getConfiguration().fontScale > 1.1f) {
            sensitivity.setOrientation(LinearLayout.VERTICAL);
            for (int i = 0; i < 3; i++)
                sensitivity.getChildAt(i).setLayoutParams(new RadioGroup.LayoutParams(MATCH, WRAP));
        }
        sensitivity.check(sensitivity.getChildAt(state.sensitivity).getId());
        AtomSpectraSpectrogramView plot = activity.findViewById(R.id.viewSpectrogram);
        TextView peak = form.findViewById(R.id.searchPeakRate);
        boolean sameArchive = plot.getSnapshot() != null && plot.getSnapshot().source == archive;
        long peakRow = sameArchive ? plot.visiblePeak() : -1;
        double maximum = plot.visiblePeakRate();
        if (peakRow < 0 || maximum < 0) peak.setVisibility(View.GONE);
        else {
            peak.setText(str(R.string.search_peak_rate, str(R.string.spg_rate_value, SpectrogramProbe.rate(maximum))));
            peak.setOnClickListener(v -> {
                close(false);
                if (archive == AtomSpectraSpectrogramData.instance.archive()) activity.openPeak(peakRow);
            });
        }
        long first = plot.sliceFirst(), last = plot.sliceLast();
        boolean valid = sameArchive && first >= 0 && last >= first && last < archive.total;
        RadioButton whole = form.findViewById(R.id.searchWhole), slice = form.findViewById(R.id.searchSlice);
        whole.setText(str(R.string.spg_whole, archive.total));
        slice.setVisibility(valid ? View.VISIBLE : View.GONE);
        form.findViewById(R.id.searchSliceHint).setVisibility(valid ? View.GONE : View.VISIBLE);
        if (valid) slice.setText(str(R.string.search_slice, first + 1, last + 1));
        state.slice &= valid;
        (state.slice ? slice : whole).setChecked(true);
        View groupOptions = form.findViewById(R.id.searchGroupOptions);
        CheckBox grouping = form.findViewById(R.id.searchGroupBursts);
        grouping.setChecked(state.grouping);
        TextView gap = form.findViewById(R.id.searchGap);
        LinearLayout footer = new LinearLayout(activity);
        TextView start = button(footer, str(R.string.search_start), true, () -> {
            if (archive != AtomSpectraSpectrogramData.instance.archive()) { close(false); return; }
            if (state.fast) PrefHelper.getASSharedPreferences(activity).edit()
                    .putBoolean(GROUPING, state.grouping).putInt(GAP, state.interval).apply();
            if (regroupOnly(first, last)) {
                state.events = new SpectrogramEvents(state.result.hits, state.gap());
                state.position = state.top = 0;
                state.editing = false;
                state.error = null;
                AtomSpectraLog.action(activity, LogTag.SPECTROGRAM_ACT, "Regroup bursts, seconds=" + state.gap());
                render();
            } else {
                run(new Options(state.fast, state.slow, state.sensitivity, state.slice,
                        state.slice ? first : 0, state.slice ? last : archive.total - 1));
            }
        });
        root.addView(footer);
        Runnable refresh = () -> {
            state.fast = fast.isChecked();
            state.slow = slow.isChecked();
            state.grouping = grouping.isChecked();
            state.slice = slice.isChecked();
            groupOptions.setVisibility(state.fast ? View.VISIBLE : View.GONE);
            gap.setVisibility(state.grouping ? View.VISIBLE : View.GONE);
            gap.setText(str(R.string.search_gap_label, duration(state.interval)));
            start.setText(regroupOnly(first, last) ? R.string.search_regroup : R.string.search_start);
            start.setEnabled(state.fast || state.slow);
            start.setAlpha(start.isEnabled() ? 1f : .4f);
        };
        refreshGap = refresh;
        gap.setOnClickListener(v -> chooseGap(refresh));
        sensitivity.setOnCheckedChangeListener((g, id) -> {
            state.sensitivity = g.indexOfChild(g.findViewById(id));
            refresh.run();
        });
        android.widget.CompoundButton.OnCheckedChangeListener update = (v, checked) -> refresh.run();
        fast.setOnCheckedChangeListener(update);
        slow.setOnCheckedChangeListener(update);
        slice.setOnCheckedChangeListener(update);
        grouping.setOnCheckedChangeListener(update);
        refresh.run();
    }

    private void run(Options o) {
        if (AtomSpectraSpectrogramData.instance.archive() != archive || o.last >= archive.total) {
            close(false);
            return;
        }
        state.run(activity.getApplicationContext(), archive, o, state.gap());
        render();
    }

    private void results() {
        SpectrogramEventSearch result = state.result;
        Options o = result.options;
        android.content.res.Configuration config = activity.getResources().getConfiguration();
        boolean wide = config.screenWidthDp >= 520 && config.screenHeightDp < 480;
        String range = o.slice ? str(R.string.search_slice, o.first + 1, o.last + 1)
                : str(R.string.spg_whole, o.last + 1);
        String detail = str(R.string.search_done, range, state.elapsed / 1000.);
        header(str(R.string.search_result, result.hits.size()), wide ? detail : null);
        LinearLayout controls = root, body = root;
        if (wide) {
            body = new LinearLayout(activity);
            root.addView(body, new LinearLayout.LayoutParams(MATCH, 0, 1));
            android.widget.ScrollView scroll = new android.widget.ScrollView(activity);
            controls = new LinearLayout(activity);
            controls.setOrientation(LinearLayout.VERTICAL);
            scroll.addView(controls, MATCH, WRAP);
            body.addView(scroll, dp(Math.min(204, config.screenWidthDp / 3)), MATCH);
        }
        if (!wide) controls.addView(label(detail, 14, MUTED));
        int bursts = 0;
        for (Hit h : result.hits) if (!h.growth) bursts++;
        int lines = result.hits.size() - bursts;
        if (bursts > 0 && lines > 0) {
            LinearLayout filters = new LinearLayout(activity);
            if (wide) filters.setOrientation(LinearLayout.VERTICAL);
            String[] titles = {str(R.string.search_all), str(R.string.search_spikes) + " " + bursts,
                    str(R.string.search_lines) + " " + lines};
            for (int i = 0; i < titles.length; i++) {
                int filter = i;
                button(filters, titles[i], state.filter == i, () -> {
                    state.setRoute(state.events, filter, state.current());
                    state.position = state.top = 0;
                    render();
                });
            }
            controls.addView(filters);
        }
        list = new ListView(activity);
        list.setDivider(new ColorDrawable(0xff0a0d10));
        list.setDividerHeight(dp(5));
        list.setPadding(dp(5), 0, dp(5), 0);
        if (!o.slice && o.last + 1 < archive.total) note(R.string.search_updated);
        if (o.bursts && !result.testedBurst) note(R.string.search_no_burst);
        if (o.growth && !result.testedGrowth) note(R.string.search_no_growth);
        if (result.truncated) note(R.string.search_limit);
        if (result.hits.isEmpty()) {
            if (result.testedBurst || result.testedGrowth) note(R.string.search_empty);
        } else {
            String order = str(R.string.search_order);
            if (bursts > 0 && state.filter != 2)
                order += "   ·   " + (state.events.gapSeconds == 0 ? str(R.string.search_group_off)
                        : str(R.string.search_series_count, state.events.series, duration(state.events.gapSeconds)));
            list.addHeaderView(label(order, 13, MUTED), null, false);
        }
        Cards cards = new Cards();
        list.setAdapter(cards);
        if (state.reveal) {
            int position = cards.visible.indexOf(state.selected);
            if (position >= 0) {
                state.position = position + list.getHeaderViewsCount();
                state.top = 0;
            }
            state.reveal = false;
        }
        list.setSelectionFromTop(state.position, state.top);
        body.addView(list, wide ? new LinearLayout.LayoutParams(0, MATCH, 1)
                : new LinearLayout.LayoutParams(MATCH, 0, 1));
        LinearLayout actions = new LinearLayout(activity);
        if (wide) actions.setOrientation(LinearLayout.VERTICAL);
        button(actions, str(R.string.search_edit), false, () -> {
            savePosition();
            state.editing = true;
            optionsFrom(o);
            render();
        });
        button(actions, str(R.string.search_new), true, () -> {
            savePosition();
            optionsFrom(o);
            run(o.slice ? o : new Options(o.bursts, o.growth, o.sensitivity, false, 0, archive.total - 1));
        }).setContentDescription(str(R.string.search_retry));
        controls.addView(actions);
    }

    private void optionsFrom(Options o) {
        state.grouping = state.events.gapSeconds > 0;
        state.interval = state.grouping ? state.events.gapSeconds : PrefHelper.getASSharedPreferences(activity)
                .getInt(GAP, SpectrogramEvents.DEFAULT_GAP_SECONDS);
        state.fast = o.bursts;
        state.slow = o.growth;
        state.sensitivity = o.sensitivity;
        state.slice = o.slice;
    }

    private void note(int id) {
        list.addHeaderView(label(str(id), 14, GOLD), null, false);
    }

    private String times(Interval range) {
        if (range.start <= 0 || range.end <= 0) return str(R.string.event_time_unknown);
        String a = date.format(new Date(range.start)), b = date.format(new Date(range.end));
        return a + " – " + (a.regionMatches(0, b, 0, 5) ? b.substring(6) : b);
    }

    static String rates(Context context, Hit h) {
        String band = h.high - h.low + 1 == h.channels ? context.getString(R.string.event_rate_total)
                : context.getString(R.string.event_band, h.low, h.high);
        return context.getString(h.growth ? R.string.search_band_rate : R.string.search_rates,
                band, SpectrogramProbe.rate(h.fromRate, h.growth), SpectrogramProbe.rate(h.toRate, h.growth),
                context.getString(R.string.spg_cps));
    }

    private void open(Hit hit) {
        state.selected = hit;
        state.setRoute(state.events, state.filter, hit);
        close(false);
        if (archive == AtomSpectraSpectrogramData.instance.archive())
            navigator.openEvent(archive, hit);
    }

    private void compare(Hit hit) {
        if (archive != AtomSpectraSpectrogramData.instance.archive()) { close(false); return; }
        if (comparison != null) comparison.close();
        if (state.comparison == null || state.comparison.archive != archive || state.comparison.hit != hit) {
            state.comparison = new SpectrogramCompareDialog.State(archive, hit.before, hit.after, hit,
                    SpectrogramUIViewState.instance.comparison);
            if (hit.high - hit.low + 1 < hit.channels) {
                int width = Math.min(hit.channels, Math.max(32, hit.channels / 8));
                state.comparison.zoomFirst = Math.max(0, Math.min(hit.channels - width,
                        (hit.low + hit.high - width) / 2));
            }
        }
        state.comparisonShowing = true;
        showComparison();
    }

    private void showComparison() {
        comparison = new SpectrogramCompareDialog(activity, archive, state.comparison,
                null,
                () -> { if (!rotating) state.comparisonShowing = false; });
        comparison.show();
    }

    private void showFullScreen(Dialog screen, View content) {
        screen.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        screen.setContentView(content);
        screen.show();
        android.view.Window window = screen.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0xff101010));
            window.setLayout(MATCH, MATCH);
        }
    }

    private void showTrend(Hit hit) {
        state.graph = hit;
        Dialog screen = new Dialog(activity);
        trendDialog = screen;
        LinearLayout body = column();
        body.setBackgroundColor(0xff0a0d10);
        boolean compact = activity.getResources().getConfiguration().screenHeightDp < 480;
        LinearLayout heading = new LinearLayout(activity);
        heading.setBackgroundColor(PANEL);
        TextView back = label("‹", 30, CYAN);
        back.setGravity(Gravity.CENTER);
        back.setContentDescription(str(R.string.search_return));
        back.setFocusable(true);
        back.setOnClickListener(v -> screen.dismiss());
        heading.addView(back, dp(48), dp(48));
        TextView title = label(str(R.string.search_graph_title), 18, TEXT);
        heading.addView(title, new LinearLayout.LayoutParams(0, dp(48), 1));
        TextView count = label(str(R.string.search_graph_step, hit.trend.hours, hit.trend.size), 13, MUTED);
        heading.addView(count, WRAP, dp(48));
        body.addView(heading, MATCH, WRAP);
        if (!compact) {
            body.addView(label(times(hit.range), 16, TEXT));
            body.addView(label(str(R.string.search_graph_summary), 13, MUTED));
        }
        body.addView(label(rates(activity, hit), 15, CYAN));
        if (hit.drift && !compact) body.addView(label(str(R.string.search_drift_help), 13, GOLD));
        TextView readout = label("", 15, GOLD);
        readout.setGravity(Gravity.CENTER);
        trendView = new SpectrogramTrendView(activity, hit.trend, readout, state.point);
        body.addView(trendView, new LinearLayout.LayoutParams(MATCH, 0, 1));
        body.addView(readout, MATCH, WRAP);
        if (!compact) {
            TextView hint = label(str(R.string.search_graph_hint), 13, MUTED);
            hint.setGravity(Gravity.CENTER);
            body.addView(hint, MATCH, WRAP);
        }
        LinearLayout buttons = new LinearLayout(activity);
        button(buttons, str(R.string.search_trend_tip), false, () -> compare(hit));
        button(buttons, str(R.string.event_open), true, () -> open(hit));
        body.addView(buttons, MATCH, WRAP);
        screen.setOnDismissListener(d -> {
            if (trendDialog != screen) return;
            state.graph = null;
            state.point = -1;
            trendDialog = null;
            trendView = null;
        });
        showFullScreen(screen, body);
    }

    private final class Cards extends BaseAdapter {
        // A series header and its children are distinct rows so an expanded series stays scrollable.
        private final ArrayList<Object> visible = new ArrayList<>();
        private final ArrayList<Group> parents = new ArrayList<>();

        Cards() { rebuild(); }

        private void rebuild() {
            visible.clear();
            parents.clear();
            for (Group group : state.events.groups) {
                if (state.filter != 0 && state.filter != (group.strongest.growth ? 2 : 1)) continue;
                if (group.members.size() > 1) {
                    if (state.reveal && group.members.contains(state.selected)) group.expanded = true;
                    visible.add(group);
                    parents.add(group);
                    if (!group.expanded) continue;
                }
                for (Hit member : group.members) {
                    visible.add(member);
                    parents.add(group);
                }
            }
        }
        @Override public int getCount() { return visible.size(); }
        @Override public Object getItem(int position) { return visible.get(position); }
        @Override public long getItemId(int position) { return position; }
        @Override public int getViewTypeCount() { return 2; }
        @Override public int getItemViewType(int position) { return getItem(position) instanceof Group ? 1 : 0; }

        private void toggle(Group group) {
            int position = visible.indexOf(group) + list.getHeaderViewsCount();
            group.expanded = !group.expanded;
            rebuild();
            notifyDataSetChanged();
            list.setSelectionFromTop(position, 0);
        }

        private void series(View card, Group group) {
            Hit peak = group.strongest;
            card.setBackgroundColor(group.members.contains(state.selected) ? 0xff163339 : 0xff29251e);
            TextView title = card.findViewById(R.id.hitType), rows = card.findViewById(R.id.hitRows);
            title.setTextColor(GOLD);
            title.setText(str(R.string.search_series, group.members.size()));
            rows.setText(str(R.string.event_single_row, peak.range.first + 1));
            ((TextView) card.findViewById(R.id.hitTime)).setText(times(group.range()));
            ((TextView) card.findViewById(R.id.hitRate)).setText(rates(activity, peak));
            TextView toggle = card.findViewById(R.id.hitCompare), open = card.findViewById(R.id.hitOpen);
            toggle.setText(group.expanded ? str(R.string.search_collapse) : str(R.string.search_expand, group.members.size()));
            toggle.setOnClickListener(v -> toggle(group));
            card.setOnClickListener(v -> toggle(group));
            open.setText(R.string.search_strongest);
            open.setOnClickListener(v -> open(peak));
        }

        @Override public View getView(int position, View recycled, ViewGroup parent) {
            View card = recycled == null ? activity.getLayoutInflater()
                    .inflate(R.layout.spectrogram_search_row, parent, false) : recycled;
            Group group = parents.get(position);
            if (getItem(position) instanceof Group) {
                series(card, group);
                return card;
            }
            Hit h = (Hit) getItem(position);
            card.setBackgroundColor(state.selected == h ? 0xff163339 : PANEL);
            TextView type = card.findViewById(R.id.hitType), rows = card.findViewById(R.id.hitRows);
            type.setText(h.drift ? R.string.search_drift : h.growth ? R.string.search_line : R.string.search_burst);
            if (group.members.size() > 1)
                type.setText(str(R.string.search_member, group.members.indexOf(h) + 1, group.members.size()));
            type.setTextColor(h.drift ? 0xffffa179 : h.growth ? CYAN : GOLD);
            Interval span = h.range;
            rows.setText(span.first == span.last ? str(R.string.event_single_row, span.first + 1)
                    : str(R.string.event_rows, span.first + 1, span.last + 1));
            ((TextView) card.findViewById(R.id.hitTime)).setText(times(span));
            ((TextView) card.findViewById(R.id.hitRate)).setText(rates(activity, h));
            TextView compare = card.findViewById(R.id.hitCompare);
            compare.setText(h.growth ? R.string.event_compare : R.string.search_compare_tip);
            TextView graph = card.findViewById(R.id.hitGraph);
            graph.setVisibility(h.growth ? View.VISIBLE : View.GONE);
            graph.setOnClickListener(v -> {
                state.selected = h;
                notifyDataSetChanged();
                showTrend(h);
            });
            compare.setOnClickListener(v -> {
                state.selected = h;
                notifyDataSetChanged();
                compare(h);
            });
            View.OnClickListener open = v -> open(h);
            card.setOnClickListener(open);
            card.findViewById(R.id.hitOpen).setOnClickListener(open);
            if (h.drift) type.setOnClickListener(v -> ToastHelper.showToastOnly(activity, str(R.string.search_drift_help)));
            else { type.setOnClickListener(null); type.setClickable(false); }
            return card;
        }
    }
}
