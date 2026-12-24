package org.fe57.atomspectra;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.fe57.atomspectra.SpectrogramEventFrame.Interval;

/** Streaming search in original row coordinates. No display bins, palette or zoom involved. */
final class SpectrogramEventSearch {
    static final class Options {
        final boolean bursts, growth, slice;
        final int sensitivity;
        final long first, last;

        Options(boolean bursts, boolean growth, int sensitivity, boolean slice, long first, long last) {
            if ((!bursts && !growth) || first < 0 || last < first || sensitivity < 0 || sensitivity > 2)
                throw new IllegalArgumentException();
            this.bursts = bursts;
            this.growth = growth;
            this.sensitivity = sensitivity;
            this.slice = slice;
            this.first = first;
            this.last = last;
        }
    }

    static final class Hit {
        final Interval range, before, after;
        final long segment;
        final double startSeconds, endSeconds;
        final Trend trend;
        final boolean growth, drift;
        final double score, fromRate, toRate;
        final int low, high, channels;

        Hit(Interval range, Interval before, Interval after, boolean growth, boolean drift,
            double score, double fromRate, double toRate, int low, int high, int channels,
            long segment, double startSeconds, double endSeconds, Trend trend) {
            this.segment = segment;
            this.startSeconds = startSeconds;
            this.endSeconds = endSeconds;
            this.trend = trend;
            this.range = range;
            this.before = before;
            this.after = after;
            this.growth = growth;
            this.drift = drift;
            this.score = score;
            this.fromRate = fromRate;
            this.toRate = toRate;
            this.low = low;
            this.high = high;
            this.channels = channels;
        }
    }

    /** A point represents an integral over measured rows, never interpolated counts. */
    static final class Trend {
        final double[] rates, exposure;
        final int hours;
        final long[] starts, ends;
        int size;

        Trend(int hours) {
            this.hours = hours;
            int capacity = hours == 6 ? 36 : hours;
            rates = new double[capacity];
            exposure = new double[capacity];
            starts = new long[capacity];
            ends = new long[capacity];
        }

        void append(double counts, double seconds, long start, long end) {
            if (seconds <= 0) return;
            rates[size] = counts / seconds;
            exposure[size] = seconds;
            starts[size] = start;
            ends[size++] = end;
        }
    }

    interface Progress { void update(int percent, int count); }

    // Retain the strongest representative of overlapping windows. Limit memory on noisy recordings.
    private static final int LIMIT = 500;
    private static final int GROUPS = 128, HOUR_RING = 73;
    private static final int[] WIDTHS = {1, 4, 16}, HOURS = {6, 24, 48, 72};
    final Options options;
    final List<Hit> hits = new ArrayList<>();
    boolean truncated, testedBurst, testedGrowth;
    private final double threshold;
    private final double[] bins = new double[GROUPS];
    private final double[][] cumulative = new double[128][18];
    private final long[] starts = new long[128], ends = new long[128];
    private final double[][] hours = new double[HOUR_RING][GROUPS + 1];
    // Six recent hours only. Save partial sums at ten-minute boundaries without rescanning the file.
    private final double[][] detail = new double[36][GROUPS + 1];
    private final long[] detailEnd = new long[36];
    private final int[] detailSize = new int[6];
    private final long[] hourRow = new long[HOUR_RING], hourStart = new long[HOUR_RING],
            hourEnd = new long[HOUR_RING];
    private final double[] slopes = new double[GROUPS - 1];
    private long index, segmentStart, previousEnd, previousId;
    private long hourMicros;
    private int channels, completed;
    private double[] calibration;
    private boolean fresh = true;

    SpectrogramEventSearch(Options options) {
        this.options = options;
        index = options.first;
        threshold = new double[]{8, 6, 5}[options.sensitivity];
    }

    void scan(SpectrogramArchive archive, CancellationToken token, Progress progress) throws IOException {
        int[] lastPercent = {-1};
        for (SpectrogramArchive.Part part : archive.snapshot()) {
            long from = Math.max(0, options.first - part.first);
            long stop = Math.min(part.count, options.last - part.first + 1);
            if (from >= stop) continue;
            token.check();
            archive.lifetime.check();
            fresh = true;
            try (SpectrogramReader reader = new SpectrogramReader(part.file, part.version)) {
                reader.scanRange(from, stop, row -> {
                    token.check();
                    archive.lifetime.check();
                    accept(row);
                    int percent = (int) (100.0 * (index - options.first) / (options.last - options.first + 1));
                    if (percent != lastPercent[0]) {
                        progress.update(percent, hits.size());
                        lastPercent[0] = percent;
                    }
                });
            }
        }
        token.check();
        if (archive.failure != null) throw archive.failure;
        if (index != options.last + 1) throw new IOException("Recording changed");
        Collections.sort(hits, (a, b) -> Double.compare(b.score, a.score));
    }

    void accept(SpectrogramReader.Row row) {
        double seconds = SpectrogramReader.seconds(row.micros);
        if (seconds <= 0) {
            index++;
            fresh = true;
            return;
        }
        boolean timed = row.millis != 0 && previousEnd != 0;
        if (fresh || row.counts.length != channels || !Arrays.equals(calibration, row.calibration)
                || (row.identity & 0xffffffffL) != ((previousId + 1) & 0xffffffffL)
                || (row.identity >>> 32) != (previousId >>> 32)
                || (timed && (row.millis <= previousEnd || row.gapAfter(previousEnd)
                    || row.hasStart && previousEnd - row.startMillis > row.startToleranceMillis))) {
            segmentStart = index;
            completed = 0;
            hourMicros = 0;
            Arrays.fill(hours[0], 0);
            Arrays.fill(cumulative[(int) index & 127], 0);
            channels = row.counts.length;
            calibration = row.calibration == null ? null : row.calibration.clone();
            fresh = false;
        }
        previousEnd = row.millis;
        previousId = row.identity;
        Arrays.fill(bins, 0);
        for (int k = 0; k < row.size; k++) {
            int channel = row.nonzero == null ? k : row.nonzero[k];
            bins[channel * GROUPS / channels] += row.counts[channel];
        }
        long start = row.hasStart ? row.startMillis : 0;
        if (options.bursts) {
            int slot = (int) index & 127;
            starts[slot] = start;
            ends[slot] = row.millis;
            double[] prev = cumulative[slot], next = cumulative[(slot + 1) & 127];
            next[0] = prev[0] + seconds;
            next[1] = prev[1];
            for (int b = 0; b < 16; b++) {
                double sum = 0;
                for (int i = b * 8; i < b * 8 + 8; i++) sum += bins[i];
                next[b + 2] = prev[b + 2] + sum;
                next[1] += sum;
            }
            burst(index + 1, false);
            // At segment start the background must come from later rows, with the same guard.
            if (index - segmentStart < 35) burst(index - 9, true);
        }
        if (options.growth && channels >= GROUPS) accumulate(start, row.millis, row.micros);
        index++;
    }

    private Interval rows(long from, long stop) {
        return new Interval(from, stop - 1, starts[(int) from & 127], ends[(int) (stop - 1) & 127]);
    }

    private void burst(long stop, boolean future) {
        double best = 0, signal = 0, background = 0;
        int band = -1;
        long first = 0, left = 0, right = 0;
        for (int width : WIDTHS) {
            long start = stop - width;
            if (start < segmentStart || future != (start < segmentStart + 10)) continue;
            long a = future ? stop + 2 : Math.max(segmentStart, start - 66);
            long b = future ? stop + 10 : start - 2;
            double[] end = cumulative[(int) stop & 127], begin = cumulative[(int) start & 127];
            double[] before = cumulative[(int) a & 127], after = cumulative[(int) b & 127];
            double t = end[0] - begin[0], u = after[0] - before[0];
            if (t <= 0 || t > 65 || u <= 0) continue;
            testedBurst = true;
            for (int k = 1; k < end.length; k++) {
                double x = end[k] - begin[k], y = after[k] - before[k];
                double diff = x * u - y * t;
                // Only upward excursions. Twice Pearson's statistic bounds the Poisson deviance.
                if (diff <= 0 || 2 * diff * diff < threshold * threshold * t * u * (x + y)) continue;
                double rate = (x + y) / (t + u);
                double score = Math.sqrt(2 * (x * Math.log(x / (t * rate))
                        + (y == 0 ? 0 : y * Math.log(y / (u * rate)))));
                if (score > best) {
                    best = score;
                    first = start;
                    left = a;
                    right = b;
                    band = k - 2;
                    signal = x / t;
                    background = y / u;
                }
            }
        }
        if (best < threshold) return;
        Interval range = rows(first, stop);
        add(new Hit(range, rows(left, right), range, false, false, best, background, signal,
                band < 0 ? 0 : boundary(band * 8), band < 0 ? channels - 1 : boundary(band * 8 + 8) - 1, channels,
                segmentStart, cumulative[(int) first & 127][0], cumulative[(int) stop & 127][0], null));
    }

    private int boundary(int group) {
        return (group * channels + GROUPS - 1) / GROUPS;
    }

    private void accumulate(long start, long end, long micros) {
        // A single row cannot provide more than one independent observation.
        if (micros > 3_600_000_000L || micros < 0) {
            completed = 0;
            hourMicros = 0;
            Arrays.fill(hours[0], 0);
            return;
        }
        int slot = completed % HOUR_RING;
        double[] current = hours[slot];
        if (current[GROUPS] == 0) {
            hourRow[slot] = index;
            hourStart[slot] = start;
            detailSize[completed % 6] = 0;
        }
        current[GROUPS] += SpectrogramReader.seconds(micros);
        for (int j = 0; j < GROUPS; j++) current[j] += bins[j];
        // Carry only the offset of the next boundary. Counts and exposure stay in the same block.
        long previous = hourMicros;
        hourMicros += micros;
        if (previous / 600_000_000L != hourMicros / 600_000_000L) {
            int hour = completed % 6;
            int point = hour * 6 + detailSize[hour]++;
            System.arraycopy(current, 0, detail[point], 0, current.length);
            detailEnd[point] = end;
        }
        if (hourMicros < 3_600_000_000L) return;
        hourMicros -= 3_600_000_000L;
        hourEnd[slot] = end;
        completed++;
        hourRow[completed % HOUR_RING] = index + 1;
        for (int width : HOURS) if (completed >= width) trend(completed - width, width);
        Arrays.fill(hours[completed % HOUR_RING], 0);
    }

    private Interval period(int first, int stop) {
        return new Interval(hourRow[first % HOUR_RING], hourRow[stop % HOUR_RING] - 1,
                hourStart[first % HOUR_RING], hourEnd[(stop - 1) % HOUR_RING]);
    }

    private double rate(int first, int stop, int j) {
        double total = 0, seconds = 0;
        for (int i = first; i < stop; i++) {
            double[] h = hours[i % HOUR_RING];
            total += h[j] + h[j + 1];
            seconds += h[GROUPS];
        }
        return total / seconds;
    }

    private Trend timeline(int first, int width, int j) {
        Trend result = new Trend(width);
        for (int i = first; i < first + width; i++) {
            int slot = i % HOUR_RING;
            long start = hourStart[slot];
            if (width != 6) {
                double[] h = hours[slot];
                result.append(h[j] + h[j + 1], h[GROUPS], start, hourEnd[slot]);
                continue;
            }
            double counts = 0, exposure = 0;
            for (int k = 0; k < detailSize[i % 6]; k++) {
                int p = i % 6 * 6 + k;
                double[] partial = detail[p];
                double total = partial[j] + partial[j + 1];
                result.append(total - counts, partial[GROUPS] - exposure, start, detailEnd[p]);
                counts = total;
                exposure = partial[GROUPS];
                start = detailEnd[p];
            }
        }
        return result;
    }

    // Exposure-weighted linear trend of a two-group peak minus the mean of both sidebands.
    private void trend(int first, int width) {
        testedGrowth = true;
        double moment = 0, exposure = 0;
        for (int i = 0; i < width; i++) {
            double t = hours[(first + i) % HOUR_RING][GROUPS];
            moment += t * i;
            exposure += t;
        }
        double mean = moment / exposure;
        for (int j = 0; j < GROUPS - 1; j++) {
            double slope = 0, variance = 0;
            for (int i = 0; i < width; i++) {
                double[] h = hours[(first + i) % HOUR_RING];
                double x = h[j] + h[j + 1], d = i - mean;
                slope += d * x;
                variance += d * d * x;
            }
            slopes[j] = slope / Math.sqrt(Math.max(1, variance));
        }
        for (int j = 2; j <= GROUPS - 4; j++) {
            double slope = 0, variance = 0;
            for (int i = 0; i < width; i++) {
                double[] h = hours[(first + i) % HOUR_RING];
                double x = h[j] + h[j + 1], d = i - mean;
                double y = h[j - 2] + h[j - 1] + h[j + 2] + h[j + 3];
                slope += d * (x - .5 * y);
                variance += d * d * (x + .25 * y);
            }
            double score = slope / Math.sqrt(Math.max(1, variance));
            if (score < threshold || slopes[j] <= 0) continue;
            boolean drift = slopes[j] < 3;
            for (int k = Math.max(0, j - 4); k <= Math.min(GROUPS - 2, j + 4); k++)
                if (slopes[k] <= -4) drift = true;
            int left = first + width / 3, right = completed - width / 3;
            double from = rate(first, left, j), to = rate(right, completed, j);
            // A falling sideband alone can make the contrast rise, even for an empty centre.
            if (to <= from) continue;
            add(new Hit(period(first, completed), period(first, left), period(right, completed),
                    true, drift, score, from, to, boundary(j), boundary(j + 2) - 1, channels,
                    segmentStart, 0, 0, timeline(first, width, j)));
        }
    }

    private void add(Hit hit) {
        int weakest = 0;
        for (int i = 0; i < hits.size(); i++) {
            Hit old = hits.get(i);
            if (old.growth == hit.growth && old.range.first <= hit.range.last && hit.range.first <= old.range.last
                    && (!hit.growth || old.low <= hit.high && hit.low <= old.high)) {
                if (hit.score > old.score) hits.set(i, hit);
                return;
            }
            if (old.score < hits.get(weakest).score) weakest = i;
        }
        if (hits.size() < LIMIT) hits.add(hit);
        else {
            truncated = true;
            if (hit.score > hits.get(weakest).score) hits.set(weakest, hit);
        }
    }
}
