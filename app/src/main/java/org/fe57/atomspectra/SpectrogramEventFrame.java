package org.fe57.atomspectra;

import android.content.Context;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** A display line always covers whole source blocks. Coordinates stay in original rows. */
final class SpectrogramEventFrame {
    static final int COLUMNS = 256, MAX_LINES = 768;

    /** A linear rate scale for the displayed interval, independent of the heatmap colour limits. */
    static final class RateAxis {
        final double low, high;
        final String left, right;

        RateAxis(double min, double max) {
            double pad = max > min ? (max - min) * .06 : max * .05;
            double floor = Math.max(0, min - pad);
            double ceiling = max > 0 ? max + pad : 1;
            // Round outward and use the exact same bounds for the labels, drawing and hit testing.
            int decimals = Math.max(0, Math.min(12, 1 - (int) Math.floor(Math.log10(ceiling - floor))));
            double factor = Math.pow(10, decimals);
            low = Math.floor(floor * factor) / factor;
            high = Math.max(low + 1 / factor, Math.ceil(ceiling * factor) / factor);
            String format = "%." + decimals + "f";
            left = String.format(java.util.Locale.getDefault(), format, low);
            right = String.format(java.util.Locale.getDefault(), format, high);
        }

        /** Exact user bounds, without the padding used in automatic mode. */
        static RateAxis fixed(double low, double high) {
            if (!(low >= 0 && high > low && high <= Double.MAX_VALUE))
                throw new IllegalArgumentException("Invalid rate limits");
            int digits = Math.max(0, Math.min(12, 1 - (int)Math.floor(Math.log10(high - low))));
            java.text.DecimalFormat fmt = new java.text.DecimalFormat("0");
            fmt.setMaximumFractionDigits(digits);
            String a = fmt.format(low), b = fmt.format(high);
            if (a.equals(b)) { a = Double.toString(low); b = Double.toString(high); }
            return new RateAxis(low, high, a, b);
        }

        private RateAxis(double low, double high, String left, String right) {
            this.low = low;
            this.high = high;
            this.left = left;
            this.right = right;
        }

        RateAxis rounded() {
            int decimals = Math.max(0, Math.min(12, 2 - (int)Math.floor(Math.log10(high-low))));
            double factor = Math.pow(10, decimals);
            double a = Math.rint(low*factor)/factor, b = Math.rint(high*factor)/factor;
            return b > a && b <= Double.MAX_VALUE ? fixed(a, b) : this;
        }

        RateAxis transform(double factor, double focus, double shift) {
            double span = high - low;
            double length = Math.max(Math.ulp(high) * 8, Math.max(1e-12, span / factor));
            double first = Math.max(0, low + (span - length) * focus + shift * span);
            if (!(first + length <= Double.MAX_VALUE && first + length > first)) return this;
            return fixed(first, first + length);
        }

        float fraction(double rate) {
            return (float) Math.max(0, Math.min(1, (rate - low) / (high - low)));
        }

        double value(double fraction) { return low + (high - low) * Math.max(0, Math.min(1, fraction)); }
    }

    static final class Line {
        long first, stop, row, startTime, endTime, peakTime, counts;
        double seconds, max;
        final double[] sums = new double[COLUMNS];
        final float[] peaks = new float[COLUMNS];
        boolean gap, mixed;
        double[] calibration;
        int channels;
        String detector;

        double mean() { return seconds > 0 ? counts / seconds : 0; }

        boolean matches(Line b) {
            return !mixed && !b.mixed && channels == b.channels &&
                    java.util.Objects.equals(detector, b.detector) && Arrays.equals(calibration, b.calibration);
        }

        void merge(SpectrogramOverview.Block block, long offset, String device, boolean hideLast) throws IOException {
            boolean empty = channels == 0;
            if (empty) {
                first = offset + block.first;
                startTime = block.startTime;
                detector = device;
            }
            if (!empty && (channels != block.channels || !Arrays.equals(calibration, block.calibration)
                    || !java.util.Objects.equals(detector, device))) mixed = true;
            gap |= mixed || block.gap || endTime != 0 && block.startTime > endTime + block.startToleranceMillis;
            if (empty || block.max > max || seconds == 0 && block.duration > 0) {
                max = block.max;
                row = offset + block.peakRow;
                peakTime = block.peakTime;
            }
            if (block.total > Long.MAX_VALUE - counts) throw new IOException("Count overflow");
            stop = offset + block.stop;
            endTime = block.endTime;
            counts += block.total;
            seconds += block.duration;
            if (mixed) return;
            channels = block.channels;
            calibration = block.calibration;
            int width = Math.min(channels, COLUMNS);
            int last = hideLast ? (width - 1) * COLUMNS / width : -1;
            for (int i = 0; i < COLUMNS; i++) {
                sums[i] += i == last ? block.lastGroupWithoutTail : block.counts[i];
                peaks[i] = Math.max(peaks[i], i == last ? block.lastPeakWithoutTail : block.peaks[i]);
            }
        }
    }

    /** Includes both endpoints. A graph tap can select a single original peak row. */
    static final class Interval {
        final long first, last, start, end;
        Interval(long first, long last, long start, long end) {
            this.first = first;
            this.last = last;
            this.start = start;
            this.end = end;
        }
        long size() { return last - first + 1; }
    }

    static final class Reference {
        final Interval range;
        final Line grid;
        final double[] rate = new double[COLUMNS];

        Reference(SpectrogramEventFrame frame, int from, int to) {
            range = frame.interval(from, to);
            grid = frame.lines[from];
            double duration = 0;
            for (int j = from; j <= to; j++) {
                Line line = frame.lines[j];
                if (!grid.matches(line)) throw new IllegalArgumentException();
                duration += line.seconds;
                for (int i = 0; i < COLUMNS; i++) rate[i] += line.sums[i];
            }
            if (duration <= 0) throw new IllegalArgumentException();
            for (int i = 0; i < COLUMNS; i++) rate[i] /= duration;
        }
    }

    final Line[] lines;
    final RateAxis meanAxis, peakAxis;
    final int peakIndex;
    final int channels;
    final long first, stop;

    SpectrogramEventFrame(List<Line> data) {
        lines = data.toArray(new Line[0]);
        first = lines[0].first;
        stop = lines[lines.length - 1].stop;
        int best = -1, width = 0;
        double min = Double.POSITIVE_INFINITY, max = 0;
        for (int i = 0; i < lines.length; i++) {
            Line line = lines[i];
            width = Math.max(width, line.channels);
            if (line.seconds <= 0) continue;
            if (best < 0 || line.max > lines[best].max) best = i;
            min = Math.min(min, line.mean());
            max = Math.max(max, line.mean());
        }
        meanAxis = new RateAxis(best < 0 ? 0 : min, max);
        peakAxis = new RateAxis(best < 0 ? 0 : min, best < 0 ? 0 : lines[best].max);
        peakIndex = best;
        channels = width;
    }

    int rasterEdge(long row, int height) {
        return (int)Math.round((row - first) * (double)height / (stop - first));
    }

    int index(long row) {
        int lo = 0, hi = lines.length - 1;
        while (lo < hi) {
            int m = (lo + hi) >>> 1;
            if (row < lines[m].stop) hi = m;
            else lo = m + 1;
        }
        return lo;
    }

    Interval interval(int i, int j) {
        Line a = lines[Math.min(i, j)], b = lines[Math.max(i, j)];
        return new Interval(a.first, b.stop - 1, a.startTime, b.endTime);
    }

    Interval drag(int from, int to, Interval original, int handle) {
        if (handle < 0 && from == index(original.first) || handle > 0 && to == index(original.last))
            return original;
        Interval next = interval(from, to);
        if (handle < 0) return new Interval(next.first, original.last, next.start, original.end);
        if (handle > 0) return new Interval(original.first, next.last, original.start, next.end);
        return next;
    }

    // Thin spikes are easy to miss. Prefer the nearest bar that actually reaches the finger.
    int hit(int target, int from, int to, RateAxis scale, double low, double high) {
        int best = -1;
        for (int i = from; i <= to; i++) {
            Line line = lines[i];
            if (line.seconds <= 0 || line.max < scale.low || line.mean() > scale.high
                    || line.max < low || line.mean() > high) continue;
            if (best < 0 || Math.abs(i-target) < Math.abs(best-target)) best = i;
        }
        return best;
    }

    Reference initialBackground() {
        int end = index(first + (stop - first - 1) / 10);
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].mixed || lines[i].seconds == 0) continue;
            int last = i;
            while (last < end && lines[i].matches(lines[last + 1])) last++;
            return new Reference(this, i, last);
        }
        return null;
    }

    // Only measured rates are differenced. A different calibration is never used as a background.
    double value(int y, int x, Reference background) {
        Line line = lines[y];
        if (line.seconds <= 0 || line.mixed) return Double.NaN;
        double rate = line.sums[x] / line.seconds;
        if (background == null) return rate;
        return line.matches(background.grid) ? rate - background.rate[x] : Double.NaN;
    }

    static SpectrogramEventFrame load(Context context, SpectrogramArchive source, long first, long stop,
                                      int height, boolean full, CancellationToken token,
                                      ProgressCallback<Integer> progress) throws IOException {
        if (source.failure != null) throw source.failure;
        int resolution = (int) Math.min(stop - first, Math.max(1, Math.min(MAX_LINES, height)));
        List<Line> data = new ArrayList<>();
        boolean hideLast = SpectrogramUIViewState.instance.hideLast;
        long[] previous = {0};
        int[] last = {-1}, percent = {-1};
        for (SpectrogramArchive.Part part : source.snapshot()) {
            long from = Math.max(0, first - part.first), to = Math.min(part.count, stop - part.first);
            if (from >= to) continue;
            SpectrogramOverview.Sink append = block -> {
                token.check();
                long offset = part.first + block.first - first;
                int bin = (int) (offset * (double) resolution / (stop - first));
                if (bin != last[0]) {
                    data.add(new Line());
                    last[0] = bin;
                }
                Line line = data.get(data.size() - 1);
                line.merge(block, part.first, part.detector, hideLast);
                if (previous[0] != 0 && block.startTime > previous[0] + block.startToleranceMillis) line.gap = true;
                previous[0] = block.endTime;
                int value = (int) ((part.first + block.stop - first) * 100.0 / (stop - first));
                if (percent[0] != value) {
                    percent[0] = value;
                    progress.accept(value);
                }
            };
            if (full && from == 0) {
                SpectrogramOverview.read(context, part, to, token, append);
            } else {
                SpectrogramOverview.readWindow(context, part, from, to, resolution, token, append);
            }
        }
        token.check();
        if (source.failure != null) throw source.failure;
        if (data.isEmpty() || data.get(0).first != first || data.get(data.size() - 1).stop != stop)
            throw new IOException("Recording changed");
        return new SpectrogramEventFrame(data);
    }
}
