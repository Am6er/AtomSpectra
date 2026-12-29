package org.fe57.atomspectra;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** One reader per request. Never share a cursor with the recorder or a map/export task. */
final class SpectrogramWindowLoader {
    interface CacheBudget {
        long bytes();
        default boolean readAhead() { return SpectrogramMemory.profile() == 0; }
    }

    private final CacheBudget cacheBudget;

    SpectrogramWindowLoader() {
        this(SpectrogramMemory::cacheBytes);
    }

    SpectrogramWindowLoader(CacheBudget cacheBudget) {
        this.cacheBudget = cacheBudget;
    }

    // A block of 256 raw 8192-channel rows cannot fit in a 12 MiB cache.
    private static final int BLOCK = 64;
    private static final class Block {
        final List<SpectrogramReader.Row> rows = new ArrayList<>();
        long bytes = 128;
    }

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final LinkedHashMap<String, Block> lru = new LinkedHashMap<>(16, .75f, true);
    private long bytes;
    private long epoch;

    void execute(Runnable job) { worker.execute(job); }
    void close() { worker.shutdownNow(); clear(); }

    synchronized void clear() { epoch++; lru.clear(); bytes = 0; }

    private synchronized Block cached(long request, String key) {
        return request == epoch ? lru.get(key) : null;
    }

    private synchronized void put(long request, String key, Block block) {
        if (request != epoch) return;
        long budget = cacheBudget.bytes();
        if (block.bytes > budget) return;
        Block previous = lru.put(key, block);
        bytes += block.bytes - (previous == null ? 0 : previous.bytes);
        while (bytes > budget) bytes -= lru.remove(lru.keySet().iterator().next()).bytes;
    }

    private void block(long request, String prefix, SpectrogramReader reader, long first, CancellationToken token,
                       long from, long to, AtomSpectraSpectrogramData data)
            throws IOException {
        String key = prefix + first;
        Block hit = cached(request, key);
        if (hit != null) {
            if (data != null) {
                int stop = (int) Math.min(hit.rows.size(), to - first);
                for (int i = (int) Math.max(0, from - first); i < stop; i++)
                    data.addRow(hit.rows.get(i), false);
            }
            return;
        }
        Block block = new Block();
        long budget = cacheBudget.bytes();
        long[] index = {first};
        reader.readRange(first, first + Math.min(BLOCK, reader.rows - first), row -> {
            token.check();
            // The primary grid does not bound the size of other grids in the same file.
            long i = index[0]++;
            if (data != null && i >= from && i < to) data.addRow(row, false);
            if (block.bytes <= budget) {
                block.bytes += 384L + 8L * (row.counts.length + row.calibration.length);
                if (block.bytes <= budget) block.rows.add(row);
                else block.rows.clear();
            }
        });
        if (block.bytes <= budget) put(request, key, block);
    }

    void read(SpectrogramArchive.Part part, SpectrogramReader reader, long from, long to,
              AtomSpectraSpectrogramData data, CancellationToken token) throws IOException {
        long budget = cacheBudget.bytes();
        if (budget < BLOCK * (512L + 8L * reader.channels) || reader.mask != 15) {
            if (budget == 0) clear();
            reader.readRange(from, to, row -> { token.check(); data.addRow(row, reader.indexed); });
            return;
        }
        // clear() can run on the UI thread during decoding. Keep one epoch for
        // the whole read, including adjacent blocks fetched after the clear.
        final long request;
        synchronized (this) { request = epoch; }
        String prefix = part.snapshotKey + "/" + reader.generation + "/" + reader.rows + "/"
                + part.file.length() + "/" + part.file.lastModified() + "/";
        for (long first = from - from % BLOCK; first < to; first += BLOCK) {
            token.check();
            block(request, prefix, reader, first, token, from, to, data);
        }
        if (cacheBudget.readAhead()) {
            long left = from - from % BLOCK - BLOCK;
            long right = to + (BLOCK - to % BLOCK) % BLOCK;
            if (left >= 0) block(request, prefix, reader, left, token, 0, 0, null);
            if (right < reader.rows) block(request, prefix, reader, right, token, 0, 0, null);
        }
    }
}
