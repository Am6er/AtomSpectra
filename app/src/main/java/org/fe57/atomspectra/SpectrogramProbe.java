package org.fe57.atomspectra;

import android.content.Context;
import android.widget.TextView;

import java.text.DecimalFormat;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

import org.fe57.atomspectra.AtomSpectraSpectrogramData.SegmentData;
import org.fe57.atomspectra.AtomSpectraSpectrogramData.Snapshot;
import org.fe57.atomspectra.AtomSpectraSpectrogramView.SelectionBound;

/** An immutable reading of the displayed group, with bounds in original file coordinates. */
final class SpectrogramProbe {
    final long first, last;
    final String stamp, band, rates, rows;
    private final String dated;
    private final double seconds;
    private final RowTelemetry sample;
    private final Context context;

    SpectrogramProbe(Context c, Snapshot page, SelectionBound bound, int column, int channels, int time,
                      SpectrogramProjection mode, float cell, double total) {
        context = c;
        int s = bound.segmentIndex, r = bound.rowIndex;
        SegmentData seg = page.getSegments().get(s);
        int end = seg.binEnd(seg.timeBin(r, time), time);
        first = page.globalRow(bound);
        last = first + end - r;
        rows = first == last ? c.getString(R.string.probe_one, first + 1, page.totalRows())
                : c.getString(R.string.spg_window_rows, first + 1, last + 1, page.totalRows());
        int stored = seg.stored(end);
        sample = seg.getTelemetry(stored);
        double exposure = 0;
        for (int i = seg.stored(r); i <= stored; i++) exposure += seg.getDurations().get(i);
        seconds = exposure;
        long from = seg.boundaryTime(r, true), to = seg.boundaryTime(end, false);
        stamp = from > 0 && to > 0 ? interval(from, to, false) : rows;
        dated = from > 0 && to > 0 ? interval(from, to, true)
                : to > 0 ? java.text.DateFormat.getDateTimeInstance().format(new Date(to)) : "";
        int low = column == 0 ? 0 : page.originalChannel(s, r, column * channels - 1) + 1;
        int high = page.originalChannel(s, r, (column + 1) * channels - 1);
        if (SpectrogramUIViewState.instance.hideLast
                && high > 0 && high == page.originalChannel(s, r, page.channelCount() - 1)) high--;
        boolean calibrated = page.hasCalibration(s, r);
        band = high < low ? "—" : number(page.energy(s, r, low), "0.##")
                + (high == low ? "" : "–" + number(page.energy(s, r, high), "0.##"))
                + " " + c.getString(calibrated ? R.string.spg_kev : R.string.spg_channel);
        int label = mode.difference() ? R.string.probe_diff : mode == SpectrogramProjection.PEAKS
                ? R.string.probe_max : R.string.probe_cell;
        rates = c.getString(R.string.probe_pair, c.getString(label), number(cell, "0.###"),
                c.getString(R.string.probe_all), number(total, "0.###"), c.getString(R.string.water_cps));
    }

    private static String interval(long start, long stop, boolean date) {
        Date a = new Date(start), b = new Date(stop);
        SimpleDateFormat day = new SimpleDateFormat("dd.MM.yyyy", Locale.getDefault());
        boolean crosses = !day.format(a).equals(day.format(b));
        String clock = stop - start < 1000 || date && (start % 1000 != 0 || stop % 1000 != 0)
                ? "HH:mm:ss.SSS" : "HH:mm:ss";
        SimpleDateFormat f = new SimpleDateFormat((crosses ? "dd.MM " : "") + clock, Locale.getDefault());
        return (date && !crosses ? day.format(a) + " · " : "") + f.format(a) + "–" + f.format(b);
    }

    static String number(double value, String pattern) {
        if (Double.isNaN(value) || Double.isInfinite(value)) return "—";
        DecimalFormat format = new DecimalFormat(pattern);
        if (value != 0 && format.format(Math.abs(value)).equals(format.format(0)))
            return new DecimalFormat("0.##E0").format(value);
        return format.format(value);
    }

    // Summary labels keep their usual precision, including trailing zeros.
    // Avoid reporting a weak measured signal as exactly zero.
    static String rate(double value) { return rate(value, false); }

    static String rate(double value, boolean precise) {
        if (Double.isNaN(value) || Double.isInfinite(value)) return "—";
        if (value != 0 && Math.abs(value) < (precise ? .0005 : .005))
            return new DecimalFormat("0.##E0").format(value);
        return String.format(Locale.getDefault(), precise ? "%.3f" : "%.2f", value);
    }

    static String netRate(double value) {
        String text = rate(value == 0 ? 0 : value, true);
        return value >= 0 && value <= Double.MAX_VALUE ? "+" + text : text;
    }

    private void heading(SpectrogramSheet sheet, int id) {
        TextView title = sheet.note(context.getString(id));
        title.setTextColor(0xff68e0ea);
        title.setPadding(0, sheet.dp(12), 0, sheet.dp(4));
    }

    private void metric(SpectrogramSheet sheet, int id, double value, String pattern, String suffix) {
        if (Double.isNaN(value)) return;
        TextView line = sheet.text(context.getString(id) + " · " + number(value, pattern) + suffix, 14);
        line.setPadding(0, sheet.dp(3), 0, sheet.dp(3));
        sheet.add(line);
    }

    private void dose(SpectrogramSheet sheet, int id, double value, double error, int errorLabel) {
        if (Double.isNaN(value)) metric(sheet, errorLabel, error, "0.0", "");
        else metric(sheet, id, value, "0.000", " " + context.getString(R.string.probe_unit)
                + (Double.isNaN(error) ? "" : "  ±" + number(error, "0.0") + " %"));
    }

    void describe(SpectrogramSheet sheet) {
        sheet.add(sheet.text(rows, 16));
        if (!dated.isEmpty()) sheet.note(dated);
        sheet.note(context.getString(R.string.probe_seconds, number(seconds, "0.###")));
        sheet.add(sheet.text(band, 14));
        sheet.add(sheet.text(rates, 14));
        RowTelemetry t = sample;
        if (t == null || t == RowTelemetry.EMPTY) return;
        if (first != last) sheet.note(context.getString(R.string.spg_end_sample));
        if (!Double.isNaN(t.dose) || !Double.isNaN(t.compensated)
                || !Double.isNaN(t.doseError) || !Double.isNaN(t.compensatedError)) {
            heading(sheet, R.string.probe_dose);
            dose(sheet, R.string.probe_dose, t.dose, t.doseError, R.string.spg_dose_error);
            dose(sheet, R.string.probe_comp, t.compensated, t.compensatedError, R.string.spg_comp_error);
        }
        if (!Double.isNaN(t.latitude) || !Double.isNaN(t.accuracy) || !Double.isNaN(t.altitude)
                || !Double.isNaN(t.speed) || !Double.isNaN(t.speedAccuracy)
                || !Double.isNaN(t.provider) || !Double.isNaN(t.fixMillis)) {
            heading(sheet, R.string.probe_location);
            metric(sheet, R.string.spg_lat, t.latitude, "0.00000", "°");
            metric(sheet, R.string.spg_lon, t.longitude, "0.00000", "°");
            metric(sheet, R.string.spg_accuracy, t.accuracy, "0.0", "");
            metric(sheet, R.string.spg_alt, t.altitude, "0.0", "");
            metric(sheet, R.string.spg_speed, t.speed, "0.0", Double.isNaN(t.speedAccuracy)
                    ? "" : " ± " + number(t.speedAccuracy, "0.0"));
            if (Double.isNaN(t.speed)) metric(sheet, R.string.spg_speed_accuracy, t.speedAccuracy, "0.0", "");
            if (!Double.isNaN(t.provider)) sheet.note(context.getString(R.string.spg_provider)
                    + " · " + SpectrogramChartsView.provider(context, t.provider));
            if (!Double.isNaN(t.fixMillis)) sheet.note(context.getString(R.string.spg_fix)
                    + " · " + java.text.DateFormat.getDateTimeInstance().format(new Date((long)t.fixMillis)));
        }
        if (!Double.isNaN(t.temperature) || !Double.isNaN(t.pressure)) {
            heading(sheet, R.string.probe_environment);
            metric(sheet, R.string.spg_temperature, t.temperature, "0.0", "");
            metric(sheet, R.string.spg_pressure, t.pressure, "0.0", "");
        }
    }
}
