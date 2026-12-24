package org.fe57.atomspectra;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** One reader per request. Never share a cursor with the recorder or a map/export task. */
final class SpectrogramWindowLoader {
    // A block of 256 raw 8192-channel rows cannot fit in a 12 MiB cache.
    private static final int BLOCK = 64;
    private static final class Block {
        final List<SpectrogramReader.Row> rows = new ArrayList<>();
        long bytes = 128;
    }

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final LinkedHashMap<String, Block> lru = new LinkedHashMap<>(16, .75f, true);
    private long bytes;

    void execute(Runnable job) { worker.execute(job); }
    void close() { worker.shutdownNow(); clear(); }

    synchronized void clear() { lru.clear(); bytes = 0; }

    private synchronized Block cached(String key) { return lru.get(key); }

    private synchronized void put(String key, Block block) {
        long budget = SpectrogramMemory.cacheBytes();
        if (block.bytes > budget) return;
        Block previous = lru.put(key, block);
        bytes += block.bytes - (previous == null ? 0 : previous.bytes);
        while (bytes > budget) bytes -= lru.remove(lru.keySet().iterator().next()).bytes;
    }

    private void block(String prefix, SpectrogramReader reader, long first, CancellationToken token,
                       long from, long to, AtomSpectraSpectrogramData data)
            throws IOException {
        String key = prefix + first;
        Block hit = cached(key);
        if (hit != null) {
            if (data != null) {
                int stop = (int) Math.min(hit.rows.size(), to - first);
                for (int i = (int) Math.max(0, from - first); i < stop; i++)
                    data.addRow(hit.rows.get(i), false);
            }
            return;
        }
        Block block = new Block();
        long budget = SpectrogramMemory.cacheBytes();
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
        if (block.bytes <= budget) put(key, block);
    }

    void read(SpectrogramArchive.Part part, SpectrogramReader reader, long from, long to,
              AtomSpectraSpectrogramData data, CancellationToken token) throws IOException {
        long budget = SpectrogramMemory.cacheBytes();
        if (budget < BLOCK * (512L + 8L * reader.channels) || reader.mask != 15) {
            if (budget == 0) clear();
            reader.readRange(from, to, row -> { token.check(); data.addRow(row, reader.indexed); });
            return;
        }
        String prefix = part.file.getPath() + "/" + reader.generation + "/" + reader.rows + "/"
                + part.file.length() + "/" + part.file.lastModified() + "/";
        for (long first = from - from % BLOCK; first < to; first += BLOCK) {
            token.check();
            block(prefix, reader, first, token, from, to, data);
        }
        if (SpectrogramMemory.profile() == 0) {
            long left = from - from % BLOCK - BLOCK;
            long right = to + (BLOCK - to % BLOCK) % BLOCK;
            if (left >= 0) block(prefix, reader, left, token, 0, 0, null);
            if (right < reader.rows) block(prefix, reader, right, token, 0, 0, null);
        }
    }
}
