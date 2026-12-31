package org.fe57.atomspectra;

import android.net.Uri;

import java.io.IOException;
import java.util.Arrays;

/** File-aligned time bins. Retain one spectrum per displayed line, independent of the raw span. */
final class SpectrogramBins {
    static final class Incompatible extends IOException {}

    interface Sink {
        void add(long[] counts, double seconds, double[] calibration, long start, long end,
                 RowTelemetry last, double dose, double compensated, boolean gap, int rows, float[] peaks,
                 float lastPeakWithoutTail, double peakCps, int peakOffset);
    }

    private long[] sums;
    private long[] rowGroups;
    private int[] touchedGroups, groupMarks;
    private int touchedCount, rowGeneration;
    private boolean retainPeaks;
    private float[] peaks;
    private float lastPeakWithoutTail;
    private double peakCps;
    private int peakOffset;
    private double[] grid;
    private double duration;
    private final SpectrogramDose doses = new SpectrogramDose();
    private int size;
    private long start, previous;
    private boolean gap, mixed;

    static void scan(SpectrogramReader reader, long from, long to, int bin, CancellationToken token,
                     Sink sink) throws IOException {
        scanLevels(reader, from, to, new int[]{bin}, token, new Sink[]{sink}, true, null);
    }

    static void scanBand(SpectrogramReader reader, long from, long to, int bin, CancellationToken token,
                         Sink sink) throws IOException {
        scanLevels(reader, from, to, new int[]{bin}, token, new Sink[]{sink}, false, null);
    }

    // Coarsest first. Every finer level divides its parent exactly. Merge integer
    // counts before display compression, including a partial final group.
    static void scanLevels(SpectrogramReader reader, long from, long to, int[] bins,
                           CancellationToken token, Sink[] sinks) throws IOException {
        scanLevels(reader, from, to, bins, token, sinks, true, null);
    }

    static void scanLevels(SpectrogramReader reader, long from, long to, int[] bins,
                           CancellationToken token, Sink[] sinks, boolean collectPeaks,
                           SpectrogramBlockSums blocks) throws IOException {
        String detector = blocks == null ? null : reader.detector();
        SpectrogramBins[] levels = new SpectrogramBins[bins.length];
        for (int i = 0; i < bins.length; i++) {
            if (bins[i] <= 0 || i > 0 && bins[i - 1] % bins[i] != 0)
                throw new IllegalArgumentException("Unaligned levels");
            levels[i] = new SpectrogramBins();
        }
        boolean retainChannelPeaks = collectPeaks && (bins.length > 1 || bins[0] > 1);
        if (retainChannelPeaks) for (SpectrogramBins level : levels) level.preparePeaks();
        long[] index = {from};
        SpectrogramBins fine = levels[levels.length - 1];
        // Include one preceding timestamp so a gap on a cache seam has exactly
        // the same meaning as in a full, uninterrupted scan.
        boolean[] previousRow = {from > 0};
        reader.scanRange(Math.max(0, from - 1), to, row -> {
            token.check();
            if (previousRow[0]) {
                fine.previous = row.millis;
                previousRow[0] = false;
                return;
            }
            if (blocks != null) blocks.time(row);
            fine.begin(row.counts.length, row.calibration, row.startMillis);
            if (retainChannelPeaks && !fine.mixed) fine.addRawPeaks(row, fine.size);
            fine.size++;
            double seconds = SpectrogramReader.seconds(row.micros);
            fine.duration += seconds;
            if (collectPeaks) fine.doses.add(row.telemetry, seconds);
            fine.gap |= row.gapAfter(fine.previous);
            fine.previous = row.millis;
            double singleCounts = 0;
            for (int i = 0; !fine.mixed && row.micros != 0 && i < row.size; i++) {
                int k = row.nonzero == null ? i : row.nonzero[i];
                fine.add(k, row.counts[k]);
                if (!retainChannelPeaks && collectPeaks) singleCounts += row.counts[k];
            }
            if (!retainChannelPeaks && collectPeaks) fine.peakCps = singleCounts / fine.duration;
            long next = ++index[0];
            for (int i = levels.length - 1; i >= 0; i--) {
                if (next != to && next % bins[i] != 0) break;
                SpectrogramBins b = levels[i];
                if (i > 0) {
                    SpectrogramBins parent = levels[i - 1];
                    parent.begin(b.sums.length, b.grid, b.start);
                    int parentOffset = parent.size;
                    parent.duration += b.duration;
                    parent.doses.merge(b.doses);
                    parent.size += b.size;
                    parent.gap |= b.gap;
                    parent.mixed |= b.mixed;
                    if (!parent.mixed) {
                        for (int k = 0; k < b.sums.length; k++) parent.add(k, b.sums[k]);
                        if (retainChannelPeaks) parent.addPeaks(b, parentOffset);
                    }
                }
                // Preserve time coordinates without adding counts across incompatible grids.
                // Zooming in re-reads the original rows on either side of the change.
                if (i == 0 && blocks != null) blocks.group(next, b.sums, b.grid, b.mixed, detector);
                if (b.mixed) Arrays.fill(b.sums, 0);
                sinks[i].add(b.sums, b.mixed ? 0 : b.duration, b.grid, b.start, row.millis, row.telemetry,
                        b.doses.dose(), b.doses.compensated(), b.gap || b.mixed, b.size,
                        i == levels.length - 1 && bins[i] == 1 ? null : b.peaks,
                        b.lastPeakWithoutTail, b.peakCps, b.peakOffset);
                b.size = 0;
            }
        });
        if (index[0] != to) throw new IOException("ASWF history changed");
    }

    private void preparePeaks() {
        retainPeaks = true;
    }

    private void addRawPeaks(SpectrogramReader.Row row, int offset) {
        double seconds = SpectrogramReader.seconds(row.micros);
        if (seconds <= 0) return;
        int channels = row.counts.length;
        int width = peaks.length;
        touchedCount = 0;
        rowGeneration++;
        if (rowGeneration == 0) {
            Arrays.fill(groupMarks, 0);
            rowGeneration = 1;
        }
        double totalCounts = 0;
        for (int i = 0; i < row.size; i++) {
            int channel = row.nonzero == null ? i : row.nonzero[i];
            long value = row.counts[channel];
            if (value == 0) continue;
            totalCounts += value;
            int group = (int) (((channel + 1L) * width - 1) / channels);
            if (groupMarks[group] != rowGeneration) {
                groupMarks[group] = rowGeneration;
                touchedGroups[touchedCount++] = group;
                rowGroups[group] = 0;
            }
            rowGroups[group] += value;
        }
        for (int i = 0; i < touchedCount; i++) {
            int group = touchedGroups[i];
            float cps = (float) (rowGroups[group] / seconds);
            if (cps > peaks[group]) peaks[group] = cps;
            if (group == width - 1) {
                long withoutTail = rowGroups[group] - (channels > 1 ? row.counts[channels - 1] : 0);
                float tailless = (float) (withoutTail / seconds);
                if (tailless > lastPeakWithoutTail) lastPeakWithoutTail = tailless;
            }
        }
        double cps = totalCounts / seconds;
        if (cps > peakCps) {
            peakCps = cps;
            peakOffset = offset;
        }
    }

    private void addPeaks(SpectrogramBins child, int rowOffset) {
        if (child.peakCps > peakCps) {
            peakCps = child.peakCps;
            peakOffset = rowOffset + child.peakOffset;
        }
        if (child.lastPeakWithoutTail > lastPeakWithoutTail)
            lastPeakWithoutTail = child.lastPeakWithoutTail;
        for (int group = 0; group < peaks.length; group++)
            if (child.peaks[group] > peaks[group]) peaks[group] = child.peaks[group];
    }

    private void begin(int length, double[] calibration, long first) throws Incompatible {
        if (size == 0) {
            if (sums == null || sums.length != length) sums = new long[length];
            else Arrays.fill(sums, 0);
            grid = calibration.clone();
            start = first;
            duration = 0;
            doses.clear();
            gap = false;
            mixed = false;
            peakCps = 0;
            peakOffset = 0;
            lastPeakWithoutTail = 0;
            if (retainPeaks) {
                int width = Math.min(AtomSpectraSpectrogramData.CHANNEL_COUNT, length);
                if (peaks == null || peaks.length != width) {
                    peaks = new float[width];
                    rowGroups = new long[width];
                    touchedGroups = new int[width];
                    groupMarks = new int[width];
                } else Arrays.fill(peaks, 0);
            } else peaks = null;
        } else if (length != sums.length || !Arrays.equals(grid, calibration)) mixed = true;
    }

    private void add(int k, long value) throws Incompatible {
        if (Long.MAX_VALUE - sums[k] < value) throw new Incompatible();
        sums[k] += value;
    }

    static AtomSpectraSpectrogramData window(SpectrogramArchive source, long start, int span,
                                             int bin, CancellationToken token, ProgressCallback<Integer> progress) throws IOException {
        return window(source, start, span, bin, token, progress, null);
    }

    static AtomSpectraSpectrogramData window(SpectrogramArchive source, long start, int span,
                                             int bin, CancellationToken token, ProgressCallback<Integer> progress,
                                             AtomSpectraSpectrogramData previousPage) throws IOException {
        AtomSpectraSpectrogramData page = new AtomSpectraSpectrogramData();
        long stop = start + Math.min(source.total - start, span);
        long[] processed = {0};
        int[] previous = {-1};
        for (SpectrogramArchive.Part part : source.snapshot()) {
            token.check();
            long from = Math.max(0, start - part.first);
            long to = Math.min(part.count, stop - part.first);
            if (from >= to) continue;
            // Each part starts a fresh grid. Do not silently truncate the last group of a page.
            to += Math.min(part.count - to, (bin - to % bin) % bin);
            page.addWindowSegment(Uri.fromFile(part.file), part.version, from, part.detector);
            long resume = page.reuseGroups(previousPage, from, to, bin);
            processed[0] += resume - from;
            if (resume == to) continue;
            try (SpectrogramReader reader = new SpectrogramReader(part.file, part.version)) {
                if (reader.rows < to) throw new IOException("ASWF history changed");
                scan(reader, resume, to, bin, token, (counts, seconds, grid, first, last, telemetry,
                        dose, compensated, gap, n, peaks, lastPeakWithoutTail, peakCps, peakOffset) -> {
                    page.addBin(bin, counts, seconds, grid, first, last, telemetry, dose, compensated, gap, n,
                            peaks, lastPeakWithoutTail, peakCps, peakOffset);
                    processed[0] += n;
                    int percent = (int) Math.min(100, processed[0] * 100 / (stop - start));
                    if (percent != previous[0]) progress.accept(previous[0] = percent);
                });
            }
        }
        return page;
    }
}
