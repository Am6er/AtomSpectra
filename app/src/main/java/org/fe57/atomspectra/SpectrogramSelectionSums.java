package org.fe57.atomspectra;

import java.io.IOException;

import org.fe57.atomspectra.SpectrogramArchive.Range;
import org.fe57.atomspectra.SpectrogramRangeExporter.Sum;

/** Worker-confined. Published sums contain original channels and are read-only. */
final class SpectrogramSelectionSums {
    interface Reader {
        Sum read(Range range, CancellationToken token, Runnable progress) throws IOException;
    }

    private static final class Entry {
        final CancellationToken lifetime;
        final long first, last;
        final Sum sum;

        Entry(SpectrogramArchive source, Range range, Sum sum) {
            lifetime = source.lifetime;
            first = range.first;
            last = range.last;
            this.sum = sum;
        }

        boolean matches(SpectrogramArchive source, Range range) {
            // A reopened recording may have the same catalog id but different contents.
            return lifetime == source.lifetime && first == range.first && last == range.last;
        }
    }

    private final Reader reader;
    private Entry signal, background;

    SpectrogramSelectionSums() { this(null); }

    SpectrogramSelectionSums(Reader reader) { this.reader = reader; }

    private Entry find(SpectrogramArchive source, Range range) {
        if (signal != null && signal.matches(source, range)) return signal;
        if (background != null && background.matches(source, range)) return background;
        return null;
    }

    private long remaining(SpectrogramArchive source, Range range) {
        return range == null || find(source, range) != null ? 0 : range.last - range.first + 1;
    }

    long prepare(SpectrogramArchive source, Range fg, Range bg) {
        // "Use selection as background" must not evict that sum when reading a new signal.
        if (bg != null && signal != null && signal.matches(source, bg)) {
            Entry old = background;
            background = signal;
            signal = old;
        }
        boolean same = fg != null && bg != null && fg.first == bg.first && fg.last == bg.last;
        return remaining(source, fg) + (same ? 0 : remaining(source, bg));
    }

    Sum read(SpectrogramArchive source, Range range, boolean reference,
             CancellationToken token, Runnable progress) throws IOException {
        token.check();
        source.lifetime.check();
        Entry entry = find(source, range);
        if (entry == null) {
            Sum sum = reader == null ? readBlocks(source, range, token, progress)
                    : reader.read(range, token, progress);
            token.check();
            source.lifetime.check();
            entry = new Entry(source, range, sum);
        }
        if (reference) background = entry;
        else signal = entry;
        return entry.sum;
    }

    static Sum readBlocks(SpectrogramArchive source, Range range, CancellationToken token,
                          Runnable progress) throws IOException {
        if (source.live || source.failure != null || SpectrogramMemory.profile() == 2)
            return SpectrogramEventAnalysis.read(range, token, progress);
        Sum result = new Sum();
        for (SpectrogramArchive.Part part : source.snapshot()) {
            long from = Math.max(0, range.first - part.first);
            long to = Math.min(part.count, range.last - part.first + 1);
            if (from >= to) continue;
            token.check();
            try (SpectrogramReader input = new SpectrogramReader(part.file, part.version)) {
                SpectrogramBlockSums blocks = part.blocks;
                if (blocks != null && blocks.current(part))
                    blocks.add(input, from, to, result, token, progress);
                else SpectrogramBlockSums.raw(input, from, to, result, token, progress);
            }
        }
        token.check();
        return result;
    }
}
