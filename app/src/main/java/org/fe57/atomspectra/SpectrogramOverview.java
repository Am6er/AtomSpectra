package org.fe57.atomspectra;

import android.content.Context;

import java.io.*;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.CheckedOutputStream;
import java.util.zip.CRC32;

/** Reproducible display cache. No ASWF reads for export, selection or recovery use this data. */
final class SpectrogramOverview {
    static final ExecutorService worker = Executors.newSingleThreadExecutor();
    private static final ExecutorService verification = Executors.newSingleThreadExecutor();
    private static final int COLUMNS = 256;
    private static final long QUOTA = 96 * SpectrogramMemory.MIB;
    private static volatile long epoch;

    static final class Block {
        final long[] counts = new long[COLUMNS];
        final float[] peaks = new float[COLUMNS];
        long lastGroupWithoutTail;
        float lastPeakWithoutTail;
        long first, stop, peakRow, peakTime, startTime, endTime, total;
        double duration, max;
        int channels, peakChannel, startToleranceMillis;
        double[] calibration;
        boolean gap;

        double mean() { return duration == 0 ? 0 : total / duration; }

        boolean compatible(SpectrogramReader.Row r) {
            return channels == r.counts.length && Arrays.equals(calibration, r.calibration);
        }

        void add(long index, SpectrogramReader.Row row) throws IOException {
            if (channels == 0) {
                channels = row.counts.length;
                calibration = row.calibration;
                first = peakRow = index;
                startTime = row.startMillis;
                startToleranceMillis = row.startToleranceMillis;
            }
            if (row.gapAfter(endTime)) gap = true;
            endTime = row.millis;
            stop = index + 1;
            double seconds = SpectrogramReader.seconds(row.micros);
            if (seconds == 0) { gap = true; return; }
            duration += seconds;
            long sum = 0, highest = 0, tail = 0;
            int channel = 0;
            int width = Math.min(channels, COLUMNS);
            for (int k = 0, i = 0; k < width; k++) {
                long n = 0;
                int end = (k + 1) * channels / width;
                while (i < row.size) {
                    int ch = row.nonzero == null ? i : row.nonzero[i];
                    if (ch >= end) break;
                    long value = row.counts[ch];
                    if (ch == channels - 1 && channels > 1) tail = value;
                    if (value > highest) { highest = value; channel = ch; }
                    n += value;
                    i++;
                }
                if (n == 0) continue;
                int column = k * COLUMNS / width;
                if (Long.MAX_VALUE - counts[column] < n) throw new IOException("ASWF overview overflow");
                counts[column] += n;
                peaks[column] = Math.max(peaks[column], (float) (n / seconds));
                if (k == width - 1) {
                    long visible = n - tail;
                    lastGroupWithoutTail += visible;
                    lastPeakWithoutTail = Math.max(lastPeakWithoutTail, (float) (visible / seconds));
                }
                sum += n;
            }
            if (Long.MAX_VALUE - total < sum) throw new IOException("ASWF overview overflow");
            total += sum;
            if (sum / seconds > max || index == first) {
                max = sum / seconds;
                peakRow = index;
                peakTime = row.millis;
                peakChannel = channel;
            }
        }

        void write(DataOutputStream out) throws IOException {
            out.writeLong(first); out.writeLong(stop); out.writeLong(peakRow); out.writeLong(peakTime);
            out.writeLong(startTime); out.writeLong(endTime); out.writeLong(total);
            out.writeDouble(duration); out.writeDouble(max); out.writeInt(channels);
            out.writeInt(peakChannel); out.writeBoolean(gap); out.writeInt(startToleranceMillis);
            out.writeLong(lastGroupWithoutTail); out.writeFloat(lastPeakWithoutTail);
            out.writeInt(calibration.length);
            for (double c : calibration) out.writeDouble(c);
            for (long n : counts) out.writeLong(n);
            for (float v : peaks) out.writeFloat(v);
        }

        static Block read(DataInputStream in, ByteBuffer bins) throws IOException {
            Block b = new Block();
            b.first = in.readLong(); b.stop = in.readLong(); b.peakRow = in.readLong(); b.peakTime = in.readLong();
            b.startTime = in.readLong(); b.endTime = in.readLong(); b.total = in.readLong();
            b.duration = in.readDouble(); b.max = in.readDouble(); b.channels = in.readInt();
            b.peakChannel = in.readInt(); b.gap = in.readBoolean(); b.startToleranceMillis = in.readInt();
            b.lastGroupWithoutTail = in.readLong(); b.lastPeakWithoutTail = in.readFloat();
            int length = in.readInt();
            if (length < 0 || length > 256) throw new IOException("Invalid overview scale");
            b.calibration = new double[length];
            for (int i = 0; i < length; i++) b.calibration[i] = in.readDouble();
            in.readFully(bins.array());
            bins.position(0);
            bins.asLongBuffer().get(b.counts);
            bins.position(COLUMNS * 8);
            bins.asFloatBuffer().get(b.peaks);
            return b;
        }
    }

    interface Sink { void accept(Block block) throws IOException; }

    /** Streaming reduction split on physical block boundaries and every change of grid. */
    static final class Builder {
        final Sink sink;
        long stride;
        long index;
        Block block;
        boolean gapBefore;
        long previousEnd;
        Builder(long count, Sink sink) {
            long step = 1;
            while (count / step > 4096) step *= 2;
            stride = step;
            this.sink = sink;
        }
        void add(SpectrogramReader.Row row) throws IOException {
            if (block != null && (index % stride == 0 || !block.compatible(row))) finish();
            if (block == null) {
                block = new Block();
                block.gap = index == 0 && gapBefore;
                block.endTime = previousEnd;
            }
            block.add(index++, row);
        }
        void finish() throws IOException {
            if (block != null) {
                previousEnd = block.endTime;
                sink.accept(block);
            }
            block = null;
        }
    }

    private static File dir(Context c) { return new File(c.getCacheDir(), "aswf-overview"); }

    static void clear(Context c) {
        epoch++;
        File[] entries = dir(c).listFiles();
        if (entries != null) for (File f : entries) SpectrogramStorage.discard(f);
    }

    private static void trim(File folder, long target) {
        File[] entries = folder.listFiles();
        if (entries == null) return;
        long bytes = 0;
        for (File file : entries) if (file.getName().endsWith(".summary")) bytes += file.length();
        Arrays.sort(entries, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        for (File file : entries) {
            if (bytes <= target) break;
            long size = file.length();
            if (file.getName().endsWith(".summary") && file.delete()) bytes -= size;
        }
    }

    private static String key(SpectrogramArchive.Part p, SpectrogramReader r) {
        return "6/" + p.file.getAbsolutePath() + "/" + p.file.lastModified() + "/" + p.file.length()
                + "/" + r.generation + "/" + r.rows
                + (r.complete && !SpectrogramDirect.document(p.file) ? "" : "/" + p.snapshotKey);
    }

    private static File path(Context c, String key) {
        return new File(dir(c), Integer.toHexString(key.hashCode()) + ".summary");
    }

    private static final class Cache implements Closeable {
        final long initialEpoch = epoch;
        final File target;
        File tmp;
        DataOutputStream out;
        final CRC32 crc = new CRC32();
        Cache(Context c, String key, long rows) {
            target = path(c, key);
            try {
                File folder = dir(c);
                if (!folder.isDirectory() && !folder.mkdirs()) return;
                trim(folder, QUOTA - 16 * SpectrogramMemory.MIB);
                if (new android.os.StatFs(folder.getPath()).getAvailableBytes() < 32 * SpectrogramMemory.MIB) return;
                tmp = File.createTempFile("build", ".tmp", folder);
                out = new DataOutputStream(new BufferedOutputStream(
                        new CheckedOutputStream(new FileOutputStream(tmp), crc), 65536));
                out.writeUTF(key);
                out.writeLong(rows);
            } catch (IOException e) { close(); }
        }
        void add(Block b) {
            if (out == null) return;
            try {
                if (out.size() > 16 * SpectrogramMemory.MIB || epoch != initialEpoch) { close(); return; }
                b.write(out);
            } catch (IOException e) { close(); }
        }
        boolean publish() {
            if (out == null) return false;
            try {
                out.flush();
                out.writeLong(crc.getValue());
                out.close();
                if (initialEpoch == epoch && tmp.renameTo(target)) {
                    tmp = null;
                    return true;
                }
            } catch (IOException ignored) { /* Optional cache. */ }
            finally { close(); }
            return false;
        }
        public void close() {
            if (out != null) try { out.close(); } catch (IOException ignored) {}
            out = null;
            if (tmp != null) SpectrogramStorage.discard(tmp);
            tmp = null;
        }
    }

    // Validate the CRC before passing even one summary to the display.
    static boolean cached(File file, String key, long rows, CancellationToken token, Sink sink)
            throws IOException {
        if (!file.isFile()) return false;
        boolean delivered = false;
        CRC32 crc = new CRC32();
        try (FileInputStream raw = new FileInputStream(file);
             DataInputStream in = new DataInputStream(new BufferedInputStream(raw, 65536))) {
            long size = raw.getChannel().size() - 8;
            byte[] buf = new byte[65536];
            while (size > 0) {
                token.check();
                int n = (int) Math.min(buf.length, size);
                in.readFully(buf, 0, n);
                crc.update(buf, 0, n);
                size -= n;
            }
            if (crc.getValue() != in.readLong()) return false;
            raw.getChannel().position(0);
            if (!key.equals(in.readUTF()) || rows != in.readLong()) return false;
            ByteBuffer bins = ByteBuffer.allocate(COLUMNS * (8 + 4));
            for (long first = 0; first < rows;) {
                token.check();
                Block b = Block.read(in, bins);
                if (b.first != first || b.stop <= first || b.stop > rows) throw new IOException("Invalid overview");
                delivered = true;
                sink.accept(b);
                first = b.stop;
            }
            return true;
        } catch (EOFException | FileNotFoundException e) {
            if (delivered) throw e; // A retry from zero would double-count the prefix.
            return false;
        }
    }

    // At coarse zoom reuse the validated summary. Re-read only the two cut blocks so
    // no counts or peaks from outside the requested interval can enter the graph.
    static void readWindow(Context c, SpectrogramArchive.Part part, long from, long to,
                           int resolution, CancellationToken token, Sink sink) throws IOException {
        try (SpectrogramReader reader = new SpectrogramReader(part.file, part.version)) {
            long stride = new Builder(reader.rows, sink).stride;
            if ((reader.complete || part.deferred) && stride <= (to - from) / resolution) {
                String key = key(part, reader);
                long[] end = {0};
                if (cached(path(c, key), key, reader.rows, token, block -> {
                    if (block.stop <= from || block.first >= to) return;
                    if (block.first >= from && block.stop <= to) sink.accept(block);
                    else scan(reader, Math.max(from, block.first), Math.min(to, block.stop), end[0], token, sink);
                    end[0] = block.endTime;
                })) return;
            }
            scan(reader, from, to, 0, token, sink);
        }
    }

    private static void scan(SpectrogramReader reader, long from, long to, long previousEnd,
                             CancellationToken token, Sink sink) throws IOException {
        Builder builder = new Builder(to - from, sink);
        builder.index = from;
        builder.previousEnd = previousEnd;
        builder.gapBefore = reader.gapBefore();
        reader.scanRange(from, to, row -> { token.check(); builder.add(row); });
        builder.finish();
    }

    static void prepare(Context c, SpectrogramArchive archive) {
        if (archive.total == 0) return;
        archive.progress = 0;
        verification.execute(() -> {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
            try {
                long end = Long.MIN_VALUE;
                for (SpectrogramArchive.Part part : archive.snapshot()) {
                    archive.lifetime.check();
                    SpectrogramReader.Bounds bounds = part.bounds;
                    if (part.deferred) {
                        try (SpectrogramReader reader = new SpectrogramReader(part.file, part.version)) {
                            if (reader.rows != part.count) throw new IOException("Recording changed");
                            // A deferred file needs a full validation scan. Reduce those
                            // same borrowed rows for the navigator instead of decoding
                            // the entire stream a third time in the position view.
                            String key = key(part, reader);
                            boolean build = !path(c, key).isFile();
                            try (Cache cache = build ? new Cache(c, key, reader.rows) : null) {
                                Builder builder = build ? new Builder(reader.rows, cache::add) : null;
                                if (build) builder.gapBefore = reader.gapBefore();
                                bounds = reader.validate(archive.lifetime, 0,
                                        n -> archive.progress = (int) ((part.first + n) * 100.0 / archive.total),
                                        build ? row -> {
                                            if (cache.out == null) return;
                                            try { builder.add(row); }
                                            catch (IOException overflow) {
                                                // A summary overflow must not invalidate a readable file.
                                                cache.close();
                                            }
                                        } : null);
                                if (build && cache.out != null) {
                                    builder.finish();
                                    archive.lifetime.check();
                                    cache.publish();
                                }
                            }
                            part.verified = bounds;
                            if (bounds.inconsistent)
                                ToastHelper.showToastOnly(c, c.getString(R.string.spg_bad_times));
                            if (bounds.gaps)
                                ToastHelper.showToastOnly(c, c.getString(R.string.spg_gaps));
                        }
                    }
                    if (bounds.hasStart && bounds.start < end) throw new IOException("Overlapping spectrograms");
                    if (bounds.hasEnd) end = bounds.end;
                }
            } catch (IOException | RuntimeException e) {
                if (archive.lifetime.isCancelled()) return;
                archive.failure = new IOException(e.getMessage(), e);
                AtomSpectraLog.error(c, LogTag.SPECTROGRAM_ACT, "ASWF validation", e);
                ToastHelper.showToastOnly(c, c.getString(R.string.spectrogram_load_error, e.getMessage()));
            } finally {
                synchronized (archive) {
                    archive.progress = -1;
                    archive.notifyAll();
                }
                if (!archive.lifetime.isCancelled()) AtomSpectraSpectrogramData.notifyUpdated(c);
            }
        });
    }

    // Cache only whole, confirmed blocks for this writer instance. Recovery creates a new
    // Part with a distinct key, even if a replacement file has the same length.
    private static void live(Context c, SpectrogramArchive.Part p, SpectrogramReader reader, long rows,
                             CancellationToken token, Sink sink) throws IOException {
        long stride = new Builder(rows, sink).stride;
        long checkpoint = Math.max(256, stride);
        long confirmed = Math.min(rows, reader.confirmed) / checkpoint * checkpoint;
        String key = "live/5/" + p.activeKey + "/" + stride;
        long saved = p.cacheStride == stride && p.cachePrefix <= confirmed ? p.cachePrefix : 0;
        try (Cache cache = confirmed > saved ? new Cache(c, key, confirmed) : null) {
            Sink emit = b -> {
                if (cache != null && b.stop <= confirmed) cache.add(b);
                sink.accept(b);
            };
            Builder builder = new Builder(rows, emit);
            long start = saved > 0 && cached(path(c, key), key, saved, token, b -> {
                builder.previousEnd = b.endTime;
                emit.accept(b);
            }) ? saved : 0;
            builder.stride = stride;
            builder.index = start;
            builder.gapBefore = reader.gapBefore();
            reader.scanRange(start, rows, row -> { token.check(); builder.add(row); });
            builder.finish();
            if (cache != null && cache.publish()) {
                p.cacheStride = stride;
                p.cachePrefix = confirmed;
            } else if (start == 0) p.cachePrefix = 0;
        }
    }

    static void read(Context c, SpectrogramArchive.Part p, long rows, CancellationToken token, Sink sink)
            throws IOException {
        try (SpectrogramReader reader = new SpectrogramReader(p.file, p.version)) {
            if (reader.rows < rows) throw new IOException("Recording changed");
            if (reader.mask == 15 && !reader.complete && p.activeKey != null) {
                live(c, p, reader, rows, token, sink);
                return;
            }
            String key = key(p, reader);
            boolean snapshot = rows == reader.rows && (reader.complete || p.deferred);
            if (snapshot && cached(path(c, key), key, rows, token, sink)) return;
            try (Cache cache = snapshot ? new Cache(c, key, rows) : null) {
                Builder builder = new Builder(rows, b -> {
                    if (cache != null) cache.add(b);
                    sink.accept(b);
                });
                builder.gapBefore = reader.gapBefore();
                reader.scanRange(0, rows, row -> { token.check(); builder.add(row); });
                builder.finish();
                if (cache != null) cache.publish();
            }
        }
    }
}
