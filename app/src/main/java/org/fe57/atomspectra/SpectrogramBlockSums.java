package org.fe57.atomspectra;

import java.io.IOException;
import org.fe57.atomspectra.SpectrogramRangeExporter.Sum;

/** Exact, file-local integer reductions for the viewer. Published only after a complete scan.
 * The export path has different identity rules and deliberately does not use this index. */
final class SpectrogramBlockSums {
    interface Progress extends Runnable {
        void advance(long rows);
        @Override default void run() { advance(1); }
    }

    private final long length, modified, rows, stride;
    private final Sum[] blocks;
    private long remaining;
    private long micros, end;
    private Long start;
    private boolean invalid;

    static SpectrogramBlockSums create(SpectrogramArchive.Part part, int bin, long budget) {
        // The primary channel count is a sizing hint only. Check actual grids on insertion.
        long capacity = budget / (512L + 8L * part.channels);
        if (capacity < 1 || part.count <= bin) return null;
        long groups = 1 + (part.count - 1) / bin;
        long stride = bin * (1 + (groups - 1) / capacity);
        return new SpectrogramBlockSums(part, stride, budget);
    }

    private SpectrogramBlockSums(SpectrogramArchive.Part part, long stride, long budget) {
        this.stride = stride;
        rows = part.count;
        blocks = new Sum[(int) (1 + (rows - 1) / stride)];
        remaining = budget - 64 - 8L * blocks.length;
        length = part.file.length();
        modified = part.file.lastModified();
    }

    boolean current(SpectrogramArchive.Part part) {
        return rows == part.count && length == part.file.length() && modified == part.file.lastModified();
    }

    // Called alongside the coarsest display accumulator. Durations must never be
    // recovered from its rounded seconds. Zero-duration rows do not set either edge.
    void time(SpectrogramReader.Row row) {
        if (row.micros == 0) return;
        if (micros == 0 && row.hasStart) start = row.startMillis;
        long next = micros + row.micros;
        if ((next ^ Long.MIN_VALUE) < (micros ^ Long.MIN_VALUE)) invalid = true;
        micros = next;
        end = row.millis;
    }

    void group(long stop, long[] counts, double[] grid, boolean mixed, String detector) {
        int index = (int) ((stop - 1) / stride);
        invalid |= mixed;
        Sum block = blocks[index];
        if (!invalid && micros != 0) {
            if (block == null) {
                long cost = 192L + 8L * (counts.length + grid.length);
                if (cost > remaining) invalid = true;
                else {
                    remaining -= cost;
                    blocks[index] = block = new Sum();
                    block.startMillis = start;
                }
            }
            if (!invalid) {
                try {
                    block.add(counts, micros, end, grid, detector);
                } catch (IOException incompatibleOrOverflow) {
                    // A narrower selection can still be valid. Read this block directly.
                    invalid = true;
                }
            }
        }
        micros = 0;
        start = null;
        if (invalid) blocks[index] = null;
        if (stop % stride == 0 || stop == rows) invalid = false;
    }

    void add(SpectrogramReader reader, long first, long stop, Sum result,
             CancellationToken token, Runnable progress) throws IOException {
        // Reject the same invalid ranges as scanRange before any cached block is delivered.
        if (first < 0 || first > stop || stop > Math.min(rows, reader.rows))
            throw new IllegalArgumentException("bad scan range");
        long cursor = first;
        // Coalesce missing blocks with the edges so each raw run needs only one seek.
        for (long i = first / stride; i < blocks.length && i * stride < stop; i++) {
            token.check();
            long from = i * stride, to = Math.min(rows, from + stride);
            Sum block = blocks[(int) i];
            if (from < first || to > stop || block == null) continue;
            if (cursor < from) raw(reader, cursor, from, result, token, progress);
            if (result.counts == null) result.startMillis = block.startMillis;
            result.add(block.counts, block.micros, block.end, block.calibration, block.device);
            if (progress instanceof Progress) ((Progress) progress).advance(to - from);
            else for (long n = from; n < to; n++) progress.run();
            cursor = to;
        }
        if (cursor < stop) raw(reader, cursor, stop, result, token, progress);
        token.check();
    }

    static void raw(SpectrogramReader reader, long first, long stop, Sum result,
                    CancellationToken token, Runnable progress) throws IOException {
        String detector = reader.detector();
        reader.scanRange(first, stop, row -> {
            token.check();
            result.add(row, detector);
            progress.run();
        });
    }
}
