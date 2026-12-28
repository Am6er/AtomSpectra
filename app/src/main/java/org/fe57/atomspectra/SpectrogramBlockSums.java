package org.fe57.atomspectra;

import android.os.Build;
import android.system.ErrnoException;
import android.system.Os;
import android.system.StructStat;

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
    private final StructStat identity;
    private long remaining;
    private long micros, end;
    private Long start;
    private boolean invalid;

    static SpectrogramBlockSums create(SpectrogramArchive.Part part, int bin, long budget) {
        return create(part, bin, budget, null);
    }

    // Capture the file before the overview reader opens it. A replacement can
    // have exactly the same length and modification time as the old recording.
    static SpectrogramBlockSums forFile(SpectrogramArchive.Part part, int bin, long budget) {
        try {
            return create(part, bin, budget, Os.stat(part.file.getPath()));
        } catch (ErrnoException | SecurityException unavailable) {
            return null;
        }
    }

    private static SpectrogramBlockSums create(SpectrogramArchive.Part part, int bin, long budget,
                                               StructStat identity) {
        // The primary channel count is a sizing hint only. Check actual grids on insertion.
        long capacity = budget / (512L + 8L * part.channels);
        if (capacity < 1 || part.count <= bin) return null;
        long groups = 1 + (part.count - 1) / bin;
        long stride = bin * (1 + (groups - 1) / capacity);
        return new SpectrogramBlockSums(part, stride, budget, identity);
    }

    private SpectrogramBlockSums(SpectrogramArchive.Part part, long stride, long budget, StructStat identity) {
        this.identity = identity;
        this.stride = stride;
        rows = part.count;
        blocks = new Sum[(int) (1 + (rows - 1) / stride)];
        remaining = budget - 64 - 8L * blocks.length;
        length = part.file.length();
        modified = part.file.lastModified();
    }

    boolean current(SpectrogramArchive.Part part) {
        if (rows != part.count || length != part.file.length() || modified != part.file.lastModified()) return false;
        if (identity == null) return true;
        try {
            StructStat now = Os.stat(part.file.getPath());
            if (identity.st_dev != now.st_dev || identity.st_ino != now.st_ino || identity.st_size != now.st_size)
                return false;
            if (Build.VERSION.SDK_INT >= 27)
                return identity.st_ctim.equals(now.st_ctim) && identity.st_mtim.equals(now.st_mtim);
            return identity.st_ctime == now.st_ctime;
        } catch (ErrnoException | SecurityException unavailable) {
            return false;
        }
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
            if (block == null) continue;
            if (from < first || to > stop) {
                // Older Android exposes ctime only to the second. Keep the
                // original direct edge scan on those file systems.
                if (identity != null && Build.VERSION.SDK_INT < 27) continue;
                // A short selection is cheaper to read directly. For a long
                // one-sided cut, read the omitted end plus one boundary row.
                if (from < first && to > stop || to > reader.rows) continue;
                long keepFrom = Math.max(from, first), keepTo = Math.min(to, stop);
                long kept = keepTo - keepFrom;
                if (kept < 64 || to - from - kept + 1 >= kept) continue;
                block = trim(reader, block, from, to, keepFrom, keepTo, token);
                if (block == null) continue;
                from = keepFrom;
                to = keepTo;
            }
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

    // The complete block has already passed the grid, duration and overflow
    // checks. Only one side is clipped. Read the actual adjacent timestamp,
    // since acquisition time cannot reconstruct gaps or an explicit start.
    private static Sum trim(SpectrogramReader reader, Sum block, long from, long to,
                            long first, long stop, CancellationToken token) throws IOException {
        boolean prefix = first > from;
        long boundary = prefix ? first : stop - 1;
        long[] index = {prefix ? from : boundary};
        Sum omitted = new Sum();
        Sum kept = new Sum();
        kept.startMillis = block.startMillis;
        kept.end = block.end;
        reader.scanRange(index[0], prefix ? first + 1 : to, row -> {
            token.check();
            if (index[0]++ != boundary) {
                omitted.add(row, block.device);
            } else if (row.micros != 0) {
                if (prefix) kept.startMillis = row.hasStart ? row.startMillis : null;
                else kept.end = row.millis;
                kept.device = block.device;
            }
        });
        // A zero-duration edge needs a search for the first/last contributing
        // row. Fall back to the original scan, also on inconsistent input.
        if (kept.device == null || (omitted.micros ^ Long.MIN_VALUE) >= (block.micros ^ Long.MIN_VALUE))
            return null;
        kept.micros = block.micros - omitted.micros;
        kept.total = block.total - omitted.total;
        kept.calibration = block.calibration;
        kept.counts = block.counts;
        if (omitted.counts != null) {
            if (omitted.counts.length != block.counts.length
                    || !java.util.Arrays.equals(omitted.calibration, block.calibration)) return null;
            // Reuse only the private scratch array. Never mutate the published index.
            kept.counts = omitted.counts;
            for (int i = 0; i < kept.counts.length; i++) {
                if (omitted.counts[i] > block.counts[i]) return null;
                kept.counts[i] = block.counts[i] - omitted.counts[i];
            }
        }
        return kept;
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
