package org.fe57.atomspectra;

import android.net.Uri;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/** Memory-only, file-aligned groups for the current viewer. The worker owns
 * construction. The UI can discard the cache, even during an in-flight read. */
final class SpectrogramLevels {
    private static final class Entry {
        final SpectrogramArchive.Part part;
        final long from, to, length, modified;
        final int bin, rows;
        boolean overview;
        final AtomSpectraSpectrogramData data;

        Entry(SpectrogramArchive.Part part, long from, long to, int bin, AtomSpectraSpectrogramData data) {
            this.part = part;
            this.from = from;
            this.to = to;
            this.bin = bin;
            this.data = data;
            rows = (int) (1 + (to - from - 1) / bin);
            length = part.file.length();
            modified = part.file.lastModified();
        }
    }

    private final List<Entry> pages = new ArrayList<>();
    private int retained, generation;

    // Keep an overview, half-step and finer detail aligned to the same file grid.
    // Only round large automatic fits, never a requested interval or manual bin.
    static int fitBin(int needed, long total, int budget) {
        if (needed < 64 || needed > SpectrogramUIViewState.MAX_SBIN - 5) return needed;
        for (int divisor : new int[]{6, 4, 2}) {
            int fit = (needed + divisor - 1) / divisor * divisor;
            long rows = 1 + (total - 1) / fit;
            if (rows * (divisor == 2 ? 3 : 3 + divisor) <= budget) return fit;
        }
        return needed;
    }

    // Only complete levels can supply an arbitrary focus and a variable number of
    // visible groups without changing paging. File identity is rechecked by window().
    synchronized int pinchBin(SpectrogramArchive.Part part, int requested, int budget) {
        if (budget < retained || requested < 2) return requested;
        int best = requested;
        double distance = Double.POSITIVE_INFINITY;
        for (Entry entry : pages) {
            if (entry.part != part || entry.from != 0 || entry.to != part.count || entry.bin == 1) continue;
            double ratio = (double) entry.bin / requested;
            // Keep the pitch close to normal while allowing a threefold level change.
            if (ratio < .5 || ratio > 1.5) continue;
            double delta = Math.max(ratio, 1 / ratio);
            if (delta < distance) {
                best = entry.bin;
                distance = delta;
            }
        }
        return best;
    }

    synchronized void clear() {
        pages.clear();
        retained = 0;
        generation++;
    }

    synchronized void retainOverview(int budget) {
        generation++;
        for (Iterator<Entry> it = pages.iterator(); it.hasNext();) {
            Entry e = it.next();
            if (e.from != 0 || e.to != e.part.count || e.bin <= 1) {
                it.remove();
                retained -= e.rows;
            }
        }
        shrink(budget);
    }

    // Keep fitted pages ahead of speculative detail. Apply the same policy when
    // the available budget shrinks between requests, not just on insertion.
    private void shrink(int target) {
        while (retained > target) {
            int victim = 0, priority = Integer.MAX_VALUE;
            for (int i = 0; i < pages.size(); i++) {
                Entry e = pages.get(i);
                int rank = e.overview ? 2 : e.from == 0 && e.to == e.part.count
                        && e.bin > 1 && e.rows <= target / 5 ? 1 : 0;
                if (rank < priority) { victim = i; priority = rank; }
                if (priority == 0) break;
            }
            retained -= pages.remove(victim).rows;
        }
    }

    private synchronized void put(Entry entry, int epoch, int budget) {
        if (epoch != generation || entry.rows > budget) return;
        retained += entry.rows;
        pages.add(entry);
        shrink(budget);
    }

    private synchronized List<Entry> matching(SpectrogramArchive.Part part, int bin, long from, long to,
                                               int budget) {
        long length = part.file.length(), modified = part.file.lastModified();
        shrink(budget);
        List<Entry> matches = new ArrayList<>();
        for (Iterator<Entry> it = pages.iterator(); it.hasNext();) {
            Entry e = it.next();
            if (e.part == part && (e.modified != modified || e.length != length)) {
                it.remove();
                retained -= e.rows;
            } else if (e.part == part && e.bin == bin && e.to > from && e.from < to) {
                matches.add(e);
                it.remove();
            }
        }
        pages.addAll(matches);
        return matches;
    }

    AtomSpectraSpectrogramData window(SpectrogramArchive source, long start, int span, int bin,
                                      CancellationToken token, ProgressCallback<Integer> progress,
                                      boolean overview) throws IOException {
        int budget = SpectrogramMemory.levelRows();
        if (budget == 0) clear();
        if (bin == 1 && (source.live || budget == 0))
            return source.window(start, span, token, ignored -> {});
        if (source.live || budget == 0)
            return SpectrogramBins.window(source, start, span, bin, token, progress);
        int epoch;
        synchronized (this) { epoch = generation; }
        long stop = start + Math.min(source.total - start, span);
        AtomSpectraSpectrogramData result = new AtomSpectraSpectrogramData();
        int[] previous = {-1};
        for (SpectrogramArchive.Part part : source.snapshot()) {
            token.check();
            long first = Math.max(0, start - part.first);
            long last = Math.min(part.count, stop - part.first);
            if (first >= last) continue;
            if (first % bin != 0) throw new IOException("Unaligned spectrogram page");
            last += Math.min(part.count - last, (bin - last % bin) % bin);
            result.addWindowSegment(Uri.fromFile(part.file), part.version, first, part.detector);
            List<Entry> matches = matching(part, bin, first, last, budget);
            for (long cursor = first; cursor < last;) {
                token.check();
                Entry hit = null;
                long end = last;
                for (Entry e : matches) {
                    if (e.from <= cursor && e.to > cursor) { hit = e; break; }
                    if (e.from > cursor) end = Math.min(end, e.from);
                }
                if (hit != null) {
                    end = Math.min(last, hit.to);
                    result.appendBins(hit.data, (int) ((cursor - hit.from) / bin),
                            (int) (1 + (end - hit.from - 1) / bin));
                } else {
                    final long offset = part.first + cursor - start;
                    Entry built = read(part, cursor, end, bin, token, count -> {
                        int pct = (int) Math.min(100, (offset + count) * 100 / (stop - start));
                        if (pct != previous[0]) progress.accept(previous[0] = pct);
                    }, overview && cursor == 0 && end == part.count, budget, epoch, source.total);
                    result.appendBins(built.data, 0, built.rows);
                }
                cursor = end;
            }
        }
        token.check();
        return result;
    }

    private Entry read(SpectrogramArchive.Part part, long from, long to, int bin, CancellationToken token,
                       ProgressCallback<Long> progress, boolean overview, int budget, int epoch,
                       long total) throws IOException {
        if (bin == 1) {
            // Reduce borrowed SDK rows immediately. Keep original identities, zero-duration
            // rows and telemetry, which cannot be reconstructed from a grouped spectrum.
            AtomSpectraSpectrogramData raw = new AtomSpectraSpectrogramData();
            raw.addWindowSegment(Uri.fromFile(part.file), part.version, from, part.detector);
            raw.setLimit((int) (to - from));
            Entry entry = new Entry(part, from, to, 1, raw);
            long[] cursor = {Math.max(0, from - 1)}, previous = {0};
            try (SpectrogramReader reader = new SpectrogramReader(part.file, part.version)) {
                if (reader.rows < to) throw new IOException("ASWF history changed");
                reader.scanRange(cursor[0], to, row -> {
                    token.check();
                    if (cursor[0]++ >= from) raw.addRow(row, reader.indexed, previous[0]);
                    previous[0] = row.millis;
                });
            }
            if (cursor[0] != to) throw new IOException("ASWF history changed");
            token.check();
            put(entry, epoch, budget);
            return entry;
        }
        List<Entry> levels = new ArrayList<>();
        long size = 0;
        for (int step = bin; ; ) {
            long rows = 1 + (to - from - 1) / step;
            if (step != bin && (size + rows > budget || rows > SpectrogramMemory.rows())) break;
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.addWindowSegment(Uri.fromFile(part.file), part.version, from, part.detector);
            levels.add(new Entry(part, from, to, step, data));
            size += rows;
            if (!overview || levels.size() == 3 || step < 4) break;
            if (levels.size() == 2 && bin >= 64 && step % 3 == 0
                    && size + 1 + (to - from - 1) / (step / 3) <= budget
                    && 1 + (to - from - 1) / (step / 3) <= SpectrogramMemory.rows()) step /= 3;
            else if (step % 2 == 0) step /= 2;
            else break;
        }
        levels.get(0).overview = overview;
        int[] bins = new int[levels.size()];
        SpectrogramBins.Sink[] sinks = new SpectrogramBins.Sink[levels.size()];
        long[] processed = {0};
        for (int i = 0; i < levels.size(); i++) {
            Entry e = levels.get(i);
            bins[i] = e.bin;
            sinks[i] = (counts, seconds, grid, first, last, telemetry, dose, compensated, gap, n,
                        peaks, lastPeakWithoutTail, peakCps, peakOffset) -> {
                e.data.addBin(e.bin, counts, seconds, grid, first, last, telemetry, dose, compensated, gap, n,
                        peaks, lastPeakWithoutTail, peakCps, peakOffset);
                if (e.bin == bin) progress.accept(processed[0] += n);
            };
        }
        SpectrogramBlockSums cached = part.blocks;
        SpectrogramBlockSums blocks = overview && (cached == null || !cached.current(part))
                ? SpectrogramBlockSums.forFile(part, bin, SpectrogramMemory.cacheBytes() * part.count / total)
                : null;
        try (SpectrogramReader reader = new SpectrogramReader(part.file, part.version)) {
            if (reader.rows < to) throw new IOException("ASWF history changed");
            SpectrogramBins.scanLevels(reader, from, to, bins, token, sinks, true, blocks);
        }
        token.check();
        if (blocks != null && blocks.current(part)) {
            synchronized (this) {
                if (epoch == generation && !token.isCancelled()) part.blocks = blocks;
            }
        }
        for (int i = levels.size() - 1; i >= 0; i--) put(levels.get(i), epoch, budget);
        return levels.get(0);
    }
}
