package org.fe57.atomspectra;

import java.util.ArrayList;
import java.util.List;

/** A display-sized window. Binning never visits a segment outside this window. */
final class SpectrogramFrame {
    final int channelBin, timeBin;
    final boolean hideLast = SpectrogramUIViewState.instance.hideLast;
    final SpectrogramProjection projection;
    final ArrayList<List<Rate>> traces = new ArrayList<>();

    static final class Rate {
        final double mean, peak, dose, compensated;
        final int peakRow;
        final boolean gap;
        final float maximum;

        Rate(AtomSpectraSpectrogramData.SegmentData s, int start, int end, SpectrogramDose doses, float maximum) {
            this.maximum = maximum;
            doses.clear();
            double counts = 0, duration = 0, best = -1;
            int row = start * s.stride;
            boolean broken = false;
            for (int i = start; i <= end; i++) {
                SpectrogramBand.Rates sample = s.chart.get(i);
                broken |= sample.gap;
                double seconds = s.getDurations().get(i);
                if (seconds <= 0) continue;
                if (s.stride == 1) doses.add(s.getTelemetry(i), seconds);
                counts += sample.total * seconds;
                duration += seconds;
                if (sample.peakCps > best) {
                    best = sample.peakCps;
                    row = i * s.stride + sample.peakOffset;
                }
            }
            // A pre-binned row already has separate valid exposure times for both dose rates.
            dose = s.stride > 1 ? s.chart.get(start).dose : doses.dose();
            compensated = s.stride > 1 ? s.chart.get(start).compensated : doses.compensated();
            mean = duration > 0 ? counts / duration : Double.NaN;
            peak = best;
            peakRow = row;
            gap = broken;
        }
    }
    final ArrayList<List<float[]>> segments = new ArrayList<>();
    double max;
    SpectrogramRaster raster;

    static float maximum(float[] values, int first, int end) {
        float result = 0;
        for (int x = first; x < end; x++) {
            // Avoid a Math.abs call per cell while ART is still interpreting the first page.
            float value = values[x];
            float magnitude = value < 0 ? -value : value;
            if (magnitude > result && magnitude < Float.POSITIVE_INFINITY) result = magnitude;
        }
        return result;
    }

    SpectrogramFrame(AtomSpectraSpectrogramData.Snapshot snapshot, int channelBin, int timeBin) {
        this(snapshot, channelBin, timeBin, SpectrogramUIViewState.instance.projection);
    }

    SpectrogramFrame(AtomSpectraSpectrogramData.Snapshot snapshot, int channelBin, int timeBin,
                     SpectrogramProjection projection) {
        this.projection = projection;
        this.channelBin = channelBin;
        this.timeBin = timeBin;
        int width = (snapshot.channelCount() + channelBin - 1) / channelBin;
        float[] bg = projection.difference() ? projection.baseline(channelBin, hideLast) : null;
        SpectrogramDose doses = new SpectrogramDose();
        for (AtomSpectraSpectrogramData.SegmentData s : snapshot.getSegments()) {
            List<Rate> trace = new ArrayList<>();
            traces.add(trace);
            List<float[]> rows = new ArrayList<>();
            segments.add(rows);
            List<float[]> original = s.getSpectrogram();
            for (int i = 0; i < original.size();) {
                int end = s.stride > 1 ? i : s.binEnd(rows.size(), timeBin);
                int start = i;
                float[] first = original.get(i);
                float[] rates;
                boolean single = channelBin == 1 && end == i && first.length == width
                        && s.getDurations().get(i) > 0;
                if (projection == SpectrogramProjection.PEAKS && single) {
                    SpectrogramBand.Rates sample = s.chart.get(i++);
                    rates = sample.peaks == null ? first : sample.peaks;
                    if (hideLast && rates[width-1] != sample.lastPeakWithoutTail) {
                        rates = rates.clone();
                        rates[width-1] = sample.lastPeakWithoutTail;
                    }
                } else if (projection == SpectrogramProjection.PEAKS) {
                    rates = new float[width];
                    java.util.Arrays.fill(rates, Float.NaN);
                    // Max-pool cells. Never add maxima originating in different raw rows.
                    for (; i <= end; i++) {
                        if (s.getDurations().get(i) <= 0) continue;
                        SpectrogramBand.Rates data = s.chart.get(i);
                        float[] cells = data.peaks == null ? original.get(i) : data.peaks;
                        for (int x = 0; x < cells.length; x++) {
                            float value = hideLast && x == cells.length - 1
                                    ? data.lastPeakWithoutTail : cells[x];
                            int column = x / channelBin;
                            if (Float.isNaN(rates[column]) || value > rates[column]) rates[column] = value;
                        }
                    }
                } else if (single) {
                    rates = first;
                    if (hideLast && first[first.length - 1] != s.chart.get(i).lastGroupWithoutTail) {
                        rates = first.clone();
                        rates[first.length - 1] = s.chart.get(i).lastGroupWithoutTail;
                    }
                    i++;
                } else {
                    rates = new float[width];
                    int present = (first.length + channelBin - 1) / channelBin;
                    double seconds = 0;
                    for (; i <= end; i++) {
                        float duration = s.getDurations().get(i);
                        if (duration <= 0) continue;
                        seconds += duration;
                        float[] row = original.get(i);
                        int drawn = hideLast ? row.length - 1 : row.length;
                        for (int x = 0; x < drawn; x++) rates[x / channelBin] += row[x] * duration;
                        if (hideLast) rates[drawn / channelBin] += s.chart.get(i).lastGroupWithoutTail * duration;
                    }
                    // Snapshot.canBinRows guarantees one grid per time bin.
                    for (int x = 0; x < width; x++)
                        rates[x] = x < present && seconds > 0 ? (float) (rates[x] / seconds) : Float.NaN;
                }
                if (bg != null) {
                    if (rates == first) rates = first.clone();
                    if (!s.matchesReference(start, projection.reference))
                        java.util.Arrays.fill(rates, Float.NaN);
                    else for (int x = 0; x < bg.length; x++) rates[x] -= bg[x];
                }
                // Use the final displayed values, including the reference subtraction.
                float maximum = maximum(rates, 0, rates.length);
                max = Math.max(max, maximum);
                trace.add(new Rate(s, start, end, doses, maximum));
                rows.add(rates);
            }
        }
    }
}
