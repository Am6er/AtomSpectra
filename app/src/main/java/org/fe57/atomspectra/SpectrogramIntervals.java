package org.fe57.atomspectra;

import android.text.InputType;
import android.widget.EditText;
import android.widget.TextView;

import java.io.File;
import java.io.IOException;
import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Time fields are wall-clock boundaries. Selections remain inclusive original file rows. */
final class SpectrogramIntervals {
    interface Apply { void run(long first, long last); }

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
        long[] result = {0};
        reader.readRange(row,row+1,r -> result[0] = start ? r.startMillis : r.millis);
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
                    long value = edge(reader,mid,!first);
                    if (value == 0) throw new IOException("Missing timestamp");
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

    void show(boolean viewport, boolean bg, Apply apply) {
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
                if (valid(source,serial)) dialog(source,serial,viewport,bg,selected,from,to,times,apply);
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

    private static long parse(String value, SimpleDateFormat format) {
        ParsePosition pos = new ParsePosition(0);
        Date d = format.parse(value,pos);
        if (d == null || pos.getIndex()!=value.length()) throw new IllegalArgumentException();
        return d.getTime();
    }

    private void dialog(SpectrogramArchive source, int serial, boolean viewport, boolean bg,
                        boolean selected, long from, long to, long[] t, Apply apply) {
        SpectrogramSheet sheet = new SpectrogramSheet(activity,viewport ? R.string.water_time
                : bg ? R.string.water_background_title : R.string.water_signal_title);
        SimpleDateFormat day = new SimpleDateFormat("dd.MM.yyyy",Locale.getDefault());
        String date = day.format(new Date(t[0]));
        boolean sameDay = date.equals(day.format(new Date(t[1])));
        boolean clock = hasOrderedTimes(source) && t[0]!=0 && t[1]>t[0] && t[2]!=0 && t[3]>=t[2];
        String precision = t[0]%1000 != 0 || t[1]%1000 != 0 || t[2]%1000 != 0 || t[3]%1000 != 0 ? "HH:mm:ss.SSS"
                : t[0]%60000 != 0 || t[1]%60000 != 0 || t[2]%60000 != 0 || t[3]%60000 != 0 ? "HH:mm:ss" : "HH:mm";
        SimpleDateFormat fmt = new SimpleDateFormat((sameDay ? "" : "dd.MM.yyyy ") + precision,Locale.getDefault());
        SimpleDateFormat full = new SimpleDateFormat("dd.MM.yyyy " + precision,Locale.getDefault());
        full.setLenient(false);
        String prefix = sameDay ? date + " " : "";
        sheet.note(clock ? (sameDay ? date+" · " : "") + fmt.format(new Date(t[0])) + " – " + fmt.format(new Date(t[1]))
                : activity.getString(R.string.water_date_missing) + " 1–" + source.total);
        int type = clock ? (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) : InputType.TYPE_CLASS_NUMBER;
        String start = clock ? fmt.format(new Date(t[2])) : Long.toString(from+1);
        String end = clock ? fmt.format(new Date(t[3])) : Long.toString(to+1);
        EditText lo = sheet.field(R.string.water_from,start,type);
        EditText hi = sheet.field(R.string.water_to,end,type);
        if (!viewport) {
            if (selected) sheet.option(R.string.water_show,() -> navigator.reveal(from,to));
            sheet.option(R.string.water_draw,() -> {
                plot.armSlice(bg);
                ToastHelper.showToastOnly(activity,activity.getString(R.string.water_draw_hint));
            });
            if (selected) sheet.option(bg ? R.string.spg_clear_bg : R.string.spg_slice_clear,() -> activity.clearRegion(bg));
        }
        sheet.cancelButton();
        if (viewport) sheet.action(R.string.water_all,() -> { sheet.dismiss(); navigator.fitRecording(); });
        sheet.accept(viewport ? android.R.string.ok : R.string.water_apply,() -> {
            String left = lo.getText().toString().trim(), right = hi.getText().toString().trim();
            try {
                long x = clock ? parse(prefix+left,full) : Long.parseLong(left)-1;
                long y = clock ? parse(prefix+right,full) : Long.parseLong(right)-1;
                if (clock ? x<t[0] || y>t[1] || x>=y : x<0 || y>=source.total || x>y)
                    throw new IllegalArgumentException();
                worker.execute(() -> {
                    long first=-1,last=-1;
                    try {
                        first = !clock ? x : left.equals(start) ? from : find(source,x,true);
                        last = !clock ? y : right.equals(end) ? to : find(source,y,false);
                    } catch (IOException ignored) { first=-1; }
                    final long a=first,b=last;
                    activity.runOnUiThread(() -> {
                        if (!valid(source,serial) || !sheet.isShowing()) return;
                        if (a<0 || b<a || b>=source.total) {
                            hi.setError(activity.getString(R.string.water_interval_error));
                            return;
                        }
                        sheet.dismiss();
                        apply.run(a,b);
                    });
                });
            } catch (IllegalArgumentException ex) { hi.setError(activity.getString(R.string.spg_bad_range)); }
        });
        sheet.show();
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

    void close() { ++generation; worker.shutdownNow(); }
}
