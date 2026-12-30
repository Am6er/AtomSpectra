package org.fe57.atomspectra;

import android.text.InputType;
import android.widget.EditText;
import android.widget.TextView;

import java.io.File;
import java.io.IOException;
import android.app.DatePickerDialog;
import android.app.TimePickerDialog;
import android.view.View;
import android.widget.LinearLayout;
import java.util.Calendar;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Time fields are wall-clock boundaries. Selections remain inclusive original file rows. */
final class SpectrogramIntervals {
    private static final class Draft {
        final long[] days;
        final boolean clock;
        int pickerIndex;
        android.os.Bundle pickerState;

        Draft(long[] times, boolean clock) {
            days = new long[]{times[2], times[3]};
            this.clock = clock;
        }
    }

    private android.app.Dialog picker;
    private Draft editing;

    private void pick(android.app.Dialog dialog, int index) {
        picker = dialog;
        editing.pickerIndex = index;
        dialog.show();
    }

    void savePicker() {
        if (editing != null)
            editing.pickerState = picker != null && picker.isShowing() ? picker.onSaveInstanceState() : null;
    }

    private final AtomSpectraSpectrogram activity;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final AtomSpectraSpectrogramView plot;
    private final SpectrogramNavigator navigator;
    private final SimpleDateFormat minutes = new SimpleDateFormat("HH:mm", Locale.getDefault());
    private final SimpleDateFormat seconds = new SimpleDateFormat("HH:mm:ss", Locale.getDefault());
    private int generation;

    SpectrogramIntervals(AtomSpectraSpectrogram activity, SpectrogramNavigator navigator) {
        this.activity = activity;
        this.navigator = navigator;
        plot = activity.findViewById(R.id.viewSpectrogram);
    }

    private static long time(SpectrogramArchive source, long row, boolean start) throws IOException {
        AtomSpectraSpectrogramData.SegmentExportRange range = source.range(row,row).ranges.get(0);
        try (SpectrogramReader reader = new SpectrogramReader(new File(range.spectrogramFileName.getPath()),range.version)) {
            return edge(reader,range.fileFromDelta,start);
        }
    }

    private static long edge(SpectrogramReader reader, long row, boolean start) throws IOException {
        long value = edgeOrMissing(reader, row, start);
        return value == Long.MIN_VALUE ? 0 : value;
    }

    // Labels use zero for an unavailable time. During a search, a real timestamp can
    // also round to zero milliseconds, so keep the missing-value marker until comparison.
    private static long edgeOrMissing(SpectrogramReader reader, long row, boolean start) throws IOException {
        long[] result = {Long.MIN_VALUE};
        reader.readRange(row, row + 1, r -> {
            if (start) {
                if (r.hasStart) result[0] = r.startMillis;
            } else if (r.endTicks != Long.MIN_VALUE) result[0] = r.millis;
        });
        return result[0];
    }

    // Strict inequalities exclude an adjacent frame that only touches the requested interval.
    static long find(SpectrogramArchive source, long target, boolean first) throws IOException {
        long found = -1;
        for (SpectrogramArchive.Part part : source.snapshot()) {
            long count = part.count;
            if (count == 0) continue;
            try (SpectrogramReader reader = new SpectrogramReader(part.file,part.version)) {
                long lo = 0, hi = count;
                while (lo < hi) {
                    long mid = lo + (hi-lo)/2;
                    long value = edgeOrMissing(reader, mid, !first);
                    if (value == Long.MIN_VALUE) throw new IOException("Missing timestamp");
                    if (first ? value <= target : value < target) lo = mid+1;
                    else hi = mid;
                }
                if (first && lo < count) return part.first+lo;
                if (!first && lo > 0) found = part.first+lo-1;
            }
        }
        return found;
    }

    static String format(long start, long end) {
        if (start == 0 || end == 0) return "—";
        SimpleDateFormat fmt = new SimpleDateFormat(end-start < 60000 ? "HH:mm:ss" : "HH:mm", Locale.getDefault());
        return fmt.format(new Date(start)) + " – " + fmt.format(new Date(end));
    }

    private static final class Label {
        final long first, last;
        final SpectrogramArchive source;
        final boolean armed;
        Label(SpectrogramArchive source, long first, long last, boolean armed) {
            this.source=source; this.first=first; this.last=last; this.armed=armed;
        }
    }

    void label(TextView view, boolean bg, long first, long last, boolean armed) {
        SpectrogramArchive source = plot.getSnapshot() == null ? null : plot.getSnapshot().source;
        Label old = (Label)view.getTag();
        if (old != null && old.source == source && old.first == first && old.last == last && old.armed == armed) return;
        Label label = new Label(source,first,last,armed);
        view.setTag(label);
        if (armed || first < 0 || last < first || source == null) {
            caption(view,bg,activity.getString(armed ? android.R.string.cancel : R.string.water_empty));
            return;
        }
        long a = plot.sliceTime(first,true), b = plot.sliceTime(last,false);
        caption(view,bg,labelTime(a,b));
        if (a != 0 && b != 0 || worker.isShutdown()) return;
        worker.execute(() -> {
            try {
                long start = a != 0 ? a : time(source, first,true);
                long end = b != 0 ? b : time(source,last,false);
                activity.runOnUiThread(() -> {
                    if (view.getTag() == label && !activity.isDestroyed()) caption(view, bg,
                            start == 0 || end == 0 ? "#" + (first+1) + " – #" + (last+1) : labelTime(start,end));
                });
            } catch (IOException | IllegalArgumentException ignored) {
                // A just-evicted live row may no longer be readable.
            }
        });
    }

    // Called only on the UI thread, including results of off-window time reads.
    private String labelTime(long start, long end) {
        if (start == 0 || end == 0) return "—";
        SimpleDateFormat fmt = end-start < 60000 ? seconds : minutes;
        return fmt.format(new Date(start)) + " – " + fmt.format(new Date(end));
    }

    private void caption(TextView view, boolean bg, String value) {
        String title = activity.getString(bg ? R.string.event_bg : R.string.spg_slice);
        if ((title + " " + value).equals(view.getContentDescription())) return;
        caption(view, title, value, bg ? 0xff70baff : 0xffffcc66, view.getCompoundDrawablesRelative()[2] == null);
    }

    static void caption(TextView view, String title, String value, int color, boolean editable) {
        view.setTextColor(color);
        android.text.SpannableString text = new android.text.SpannableString("━  " + title + "\n" + value);
        int i = text.length()-value.length();
        text.setSpan(new android.text.style.ForegroundColorSpan(0xffeeeeee),i,text.length(),0);
        text.setSpan(new android.text.style.RelativeSizeSpan(.92f),i,text.length(),0);
        view.setText(text);
        view.setContentDescription(title + " " + value);
        if (!editable) return;
        android.graphics.drawable.Drawable arrow = androidx.appcompat.content.res.AppCompatResources
                .getDrawable(view.getContext(), R.drawable.ic_water_right).mutate();
        arrow.setTint(color);
        int px = Math.round(14 * view.getResources().getDisplayMetrics().density);
        arrow.setBounds(0,0,px,px);
        view.setCompoundDrawablesRelative(null,null,arrow,null);
    }

    void show(boolean viewport, boolean bg) {
        if (plot.getSnapshot()==null || worker.isShutdown()) return;
        SpectrogramArchive source = plot.getSnapshot().source;
        if (source == null || source.total <= 0) return;
        plot.stopMotion();
        plot.cancelSlice();
        boolean selected = !viewport && plot.regionEdge(bg,true) >= 0;
        long from = Math.max(0,selected ? plot.regionEdge(bg,true) : navigator.visibleFirst());
        long to = Math.max(from,selected ? plot.regionEdge(bg,false) : navigator.visibleLast());
        int serial = ++generation;
        long last = source.total-1;
        worker.execute(() -> {
            long[] times = new long[4];
            try {
                times[0] = time(source,0,true);
                times[1] = time(source,last,false);
                times[2] = time(source,from,true);
                times[3] = time(source,to,false);
            } catch (IOException | IllegalArgumentException ignored) { times[0] = 0; }
            activity.runOnUiThread(() -> {
                if (!valid(source, serial)) return;
                boolean clock = hasOrderedTimes(source) && times[0] != 0 && times[1] != 0 && times[1] > times[0]
                        && times[2] != 0 && times[3] != 0 && times[3] >= times[2];
                dialog(source, viewport, bg, selected, from, to, times, new Draft(times, clock));
            });
        });
    }

    private boolean valid(SpectrogramArchive source, int serial) {
        return generation == serial && !activity.isDestroyed() && !activity.isFinishing()
                && source == AtomSpectraSpectrogramData.instance.archive();
    }

    static boolean hasOrderedTimes(SpectrogramArchive source) {
        long end = Long.MIN_VALUE;
        for (SpectrogramArchive.Part part : source.snapshot()) {
            if (part.count == 0) continue;
            SpectrogramReader.Bounds b = part.deferred ? part.verified : part.bounds;
            if (b == null || !b.orderedTimes || b.inconsistent || b.hasStart && b.start < end) return false;
            if (b.hasEnd) end = b.end;
        }
        return true;
    }

    private final class Boundary {
        final EditText input;
        final boolean clock;
        final long initial;
        final String original;
        long day;
        TextView time, pickDate;
        Runnable changed;

        Boundary(SpectrogramSheet sheet, int title, boolean clock, boolean dates, long[] times, String bounds, long row) {
            this.clock = clock;
            int side = title == R.string.water_from ? 0 : 1;
            initial = times[2 + side];
            this.day = editing.days[side];
            original = clock ? SpectrogramTime.clock(initial) : Long.toString(row + 1);
            input = sheet.field(title, original, clock ? InputType.TYPE_CLASS_TEXT
                    | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS : InputType.TYPE_CLASS_NUMBER);
            if (!clock) return;
            LinearLayout container = (LinearLayout) input.getParent();
            time = sheet.text("◷", 25);
            time.setContentDescription(activity.getString(R.string.time_pick, activity.getString(title)));
            time.setTextColor(0xff68e0ea);
            time.setGravity(android.view.Gravity.CENTER);
            time.setFocusable(true);
            container.addView(time, sheet.dp(48), sheet.dp(48));
            time.setOnClickListener(v -> {
                Calendar date = Calendar.getInstance();
                try { date.setTimeInMillis(value()); }
                catch (IllegalArgumentException ex) { date.setTimeInMillis(day); }
                pick(new TimePickerDialog(activity, (picker, h, m) -> {
                    input.setText(String.format(Locale.US, "%02d:%02d", h, m));
                    checked(times[0], times[1], bounds);
                }, date.get(Calendar.HOUR_OF_DAY), date.get(Calendar.MINUTE), true), side * 2);
            });
            if (dates) {
                SimpleDateFormat fmt = new SimpleDateFormat("dd.MM.yyyy", Locale.getDefault());
                TextView pick = pickDate = sheet.note(fmt.format(new Date(day)) + "  ▾");
                pick.setTextColor(0xff68e0ea);
                pick.setMinimumHeight(sheet.dp(44));
                pick.setFocusable(true);
                pick.setOnClickListener(v -> {
                    Calendar date = Calendar.getInstance();
                    date.setTimeInMillis(day);
                    pick(new DatePickerDialog(activity, (picker, year, month, d) -> {
                        date.set(year, month, d, 12, 0, 0);
                        editing.days[side] = day = date.getTimeInMillis();
                        pick.setText(activity.getString(R.string.spg_dropdown, fmt.format(new Date(day))));
                        checked(times[0], times[1], bounds);
                        if (changed != null) changed.run();
                    }, date.get(Calendar.YEAR), date.get(Calendar.MONTH), date.get(Calendar.DAY_OF_MONTH)), side * 2 + 1);
                });
            }
        }

        long value() {
            String text = input.getText().toString().trim();
            if (clock) return day == initial && original.equals(text) ? initial : SpectrogramTime.parse(day, text);
            long row = Long.parseLong(text);
            if (row <= 0) throw new IllegalArgumentException();
            return row - 1;
        }

        Long checked(long min, long max, String bounds) {
            input.setError(null);
            try {
                long n = value();
                if (n >= min && n <= max) return n;
                input.setError(bounds);
            } catch (IllegalArgumentException e) {
                input.setError(activity.getString(clock ? R.string.time_bad : R.string.spg_bad_range));
            }
            return null;
        }
    }

    private void dialog(SpectrogramArchive source, boolean viewport, boolean bg,
                        boolean selected, long from, long to, long[] t, Draft draft) {
        int serial = ++generation;
        editing = draft;
        SpectrogramSheet sheet = new SpectrogramSheet(activity,viewport ? R.string.water_time
                : bg ? R.string.water_background_title : R.string.water_signal_title);
        SimpleDateFormat day = new SimpleDateFormat("dd.MM.yyyy",Locale.getDefault());
        String date = day.format(new Date(t[0]));
        boolean sameDay = date.equals(day.format(new Date(t[1])));
        boolean clock = draft.clock;
        String prefix = sameDay ? "" : date + " ";
        String suffix = sameDay ? "" : day.format(new Date(t[1])) + " ";
        String bounds = clock ? activity.getString(R.string.time_bounds,
                prefix + SpectrogramTime.clock(t[0]), suffix + SpectrogramTime.clock(t[1]))
                : activity.getString(R.string.water_date_missing) + " 1–" + source.total;
        sheet.note((clock && sameDay ? date + " · " : "") + bounds);
        Boundary lo = new Boundary(sheet, R.string.water_from, clock, !sameDay, t, bounds, from);
        Boundary hi = new Boundary(sheet, R.string.water_to, clock, !sameDay, t, bounds, to);
        TextView status = sheet.note("");
        Runnable refresh = () -> {
            status.setText("");
            if (clock) try {
                long length = hi.value() - lo.value();
                if (length > 0) status.setText(activity.getString(R.string.time_length, SpectrogramTime.length(length)));
            } catch (IllegalArgumentException ignored) { /* Validate on Apply. */ }
            status.setTextColor(0xffc1cacd);
        };
        lo.changed = hi.changed = refresh;
        android.text.TextWatcher watch = new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) { refresh.run(); }
            public void afterTextChanged(android.text.Editable s) {}
        };
        lo.input.addTextChangedListener(watch);
        hi.input.addTextChangedListener(watch);
        refresh.run();
        if (!viewport) {
            if (selected) sheet.option(R.string.water_show,() -> {
                if (valid(source, serial)) navigator.reveal(from,to);
            });
            sheet.option(R.string.water_draw,() -> {
                if (!valid(source, serial)) return;
                plot.armSlice(bg);
                ToastHelper.showToastOnly(activity,activity.getString(R.string.water_draw_hint));
            });
            if (selected) sheet.option(bg ? R.string.spg_clear_bg : R.string.spg_slice_clear,() -> {
                if (valid(source, serial)) activity.clearRegion(bg);
            });
        }
        sheet.cancelButton();
        if (viewport) sheet.action(R.string.water_all,() -> {
            sheet.dismiss();
            if (valid(source, serial)) navigator.fitRecording();
        });
        sheet.accept(viewport ? android.R.string.ok : R.string.water_apply,() -> {
            if (!valid(source, serial)) {
                sheet.dismiss();
                return;
            }
            long min = clock ? t[0] : 0, max = clock ? t[1] : source.total - 1;
            Long x = lo.checked(min, max, bounds), y = hi.checked(min, max, bounds);
            status.setTextColor(0xffff9a90);
            if (x == null || y == null) {
                status.setText("");
                (x == null ? lo : hi).input.requestFocus();
                return;
            }
            if (clock ? x >= y : x > y) {
                status.setText(clock ? R.string.time_order : R.string.row_order);
                return;
            }
            worker.execute(() -> {
                long first = -1, last = -1;
                boolean failed = false;
                try {
                    first = !clock ? x : x == t[2] ? from : find(source, x, true);
                    last = !clock ? y : y == t[3] ? to : find(source, y, false);
                } catch (IOException e) { failed = true; }
                final long a = first, b = last;
                final boolean error = failed;
                activity.runOnUiThread(() -> {
                    if (!valid(source, serial) || !sheet.isShowing()) return;
                    try { if (x != lo.value() || y != hi.value()) return; }
                    catch (IllegalArgumentException ignored) { return; }
                    if (error || a < 0 || b < a || b >= source.total) {
                        status.setText(error ? R.string.time_read : R.string.water_interval_error);
                        return;
                    }
                    sheet.dismiss();
                    if (viewport) navigator.showInterval(a, b);
                    else activity.applyRegion(bg, a, b);
                });
            });
        });
        sheet.show();
        activity.dialogs.track(sheet, a -> a.intervals.dialog(source, viewport, bg, selected, from, to, t, draft),
                lo.input, hi.input);
        if (draft.pickerState != null) {
            View button = new View[]{lo.time, lo.pickDate, hi.time, hi.pickDate}[draft.pickerIndex];
            if (button != null && button.performClick()) picker.onRestoreInstanceState(draft.pickerState);
            draft.pickerState = null;
        }
    }

    android.view.View describe(SpectrogramSheet sheet, java.util.List<AtomSpectraSpectrogramData.SegmentExportRange> ranges,
                  boolean bg, EditText fileName, String label) {
        android.widget.LinearLayout row = sheet.row();
        int color = bg ? 0xff70baff : 0xffffcc66;
        TextView title = sheet.text(activity.getString(bg ? R.string.event_bg : R.string.spg_slice),14);
        title.setTextColor(color);
        row.addView(title,new android.widget.LinearLayout.LayoutParams(0,-2,1));
        TextView value = sheet.text("—",14);
        value.setTextColor(color);
        row.addView(value);
        AtomSpectraSpectrogramData.SegmentExportRange first = ranges.get(0), last = ranges.get(ranges.size()-1);
        worker.execute(() -> {
            try {
                long start, end;
                try (SpectrogramReader reader = new SpectrogramReader(new File(first.spectrogramFileName.getPath()),first.version)) {
                    start = edge(reader, first.fileFromDelta, true);
                }
                try (SpectrogramReader reader = new SpectrogramReader(new File(last.spectrogramFileName.getPath()),last.version)) {
                    end = edge(reader, last.fileToDelta, false);
                }
                activity.runOnUiThread(() -> {
                    if (activity.isDestroyed() || !sheet.isShowing()) return;
                    value.setText(format(start,end));
                    if (fileName != null && start != 0 && fileName.getText().toString().equals(activity.getString(R.string.water_txt, label))) {
                        String stamp = new SimpleDateFormat("HH-mm", Locale.US).format(new Date(start));
                        fileName.setText(activity.getString(R.string.water_txt_timed, label, stamp));
                    }
                });
            } catch (IOException ignored) { /* The exporter reports unreadable source files. */ }
        });
        return row;
    }

    void close() {
        ++generation;
        if (picker != null) picker.dismiss();
        worker.shutdownNow();
    }
}
