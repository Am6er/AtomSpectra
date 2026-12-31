package org.fe57.atomspectra;

import android.net.Uri;

import org.fe57.atomspectra.AtomSpectraSpectrogramData.SegmentExportRange;
import org.fe57.atomspectra.AtomSpectraSpectrogramView.SelectionBound;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** File order and global coordinates outlive the displayed window. Only the live tail can grow. */
final class SpectrogramArchive {
    static final class Part {
        final File file;
        String displayName;
        final int version;
        volatile long count;
        long first;
        final int channels;
        final boolean deferred;
        final String activeKey;
        // Never reuse a recovered, unsealed tail across separate opens or repairs.
        final String snapshotKey = java.util.UUID.randomUUID().toString();
        long cachePrefix, cacheStride;
        boolean owned;
        volatile SpectrogramReader.Bounds verified;
        final SpectrogramReader.Bounds bounds;
        final boolean complete;
        final String detector;
        final SpectrogramMetadata header;
        volatile SpectrogramBlockSums blocks;

        Part(File file, int version, CancellationToken token) throws IOException {
            this(file, version, token, ignored -> {}, null);
        }

        // A converted TXT has already passed readAll and a row-by-row comparison.
        Part(File file, int version, CancellationToken token, ProgressCallback<Long> verify,
             SpectrogramReader.Bounds converted) throws IOException {
            this(file, version, token, verify, converted, false);
        }

        Part(File file, int version, CancellationToken token, ProgressCallback<Long> verify,
             SpectrogramReader.Bounds converted, boolean fast) throws IOException {
            this(file, version, token, verify, converted, fast, null);
        }

        Part(File file, int version, CancellationToken token, ProgressCallback<Long> verify,
             SpectrogramReader.Bounds converted, boolean fast, String resumeDevice) throws IOException {
            this.file = file;
            this.version = version;
            activeKey = null;
            try (SpectrogramReader reader = new SpectrogramReader(file, version)) {
                if (resumeDevice != null && !resumeDevice.equals(reader.nativeIdentity()))
                    throw new IOException("ASWF history changed");
                detector = reader.detector();
                header = SpectrogramMetadata.aswfHeader(version, reader.metadata);
                count = reader.rows;
                complete = reader.complete;
                channels = reader.channels;
                deferred = fast && converted == null && reader.mask == 15;
                Runtime rt = Runtime.getRuntime();
                bounds = converted != null ? converted : deferred ? reader.edges(token) : reader.validate(token,
                        (rt.maxMemory() - rt.totalMemory() + rt.freeMemory()) / 3, verify);
            }
        }
        Part(File file, String detector, int channels, long count) {
            this.file = file;
            this.detector = detector;
            header = null;
            this.channels = channels;
            this.count = count;
            version = 8;
            activeKey = java.util.UUID.randomUUID().toString();
            complete = deferred = false;
            bounds = new SpectrogramReader.Bounds();
        }
    }

    static final class Range {
        final String recordingId;
        final long first, last;
        final List<SegmentExportRange> ranges;
        Range(String id, long first, long last, List<SegmentExportRange> ranges) {
            this.recordingId = id;
            this.first = first;
            this.last = last;
            this.ranges = Collections.unmodifiableList(ranges);
        }
    }

    String id = java.util.UUID.randomUUID().toString();
    volatile boolean live;
    // The catalog tracks physical series separately from a view spanning several pauses.
    String tailSeries;
    synchronized Part tail() { return parts.isEmpty() ? null : parts.get(parts.size() - 1); }
    // UI-thread only, scoped to this open recording. Never persisted with the measurement.
    SpectrogramSearchDialog.State search;
    volatile IOException failure;
    volatile int progress = -1;
    void awaitVerified(CancellationToken token) throws IOException {
        synchronized (this) {
            while (progress >= 0) {
                token.check();
                lifetime.check();
                try { wait(100); }
                catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Verification interrupted", e);
                }
            }
            if (failure != null) throw failure;
            for (Part part : parts)
                if (part.deferred && part.verified == null) throw new IOException("Verification incomplete");
        }
    }

    final CancellationToken lifetime = new CancellationToken();
    // Keep fitted scales across a return from the main screen. No Activity or View references.
    final SpectrogramLevels levels = new SpectrogramLevels();

    void clearLevels() {
        levels.clear();
        for (Part part : snapshot()) part.blocks = null;
    }

    synchronized SelectionBound anchor(long row, SelectionBound local) {
        for (Part p : parts) {
            if (row >= p.first && row - p.first < p.count)
                return new SelectionBound(local.segmentIndex, local.rowIndex, id, p.file, row - p.first, row);
        }
        return null;
    }

    synchronized boolean contains(SelectionBound b) {
        for (Part part : parts)
            if (part.file.equals(b.file) && b.fileRow >= 0 && b.fileRow < part.count)
                return part.first + b.fileRow == b.global;
        return false;
    }

    synchronized Range range(long a, long b) {
        long first = Math.min(a, b), last = Math.max(a, b);
        if (first < 0 || last >= total) throw new IllegalArgumentException("Invalid range");
        List<SegmentExportRange> files = new ArrayList<>();
        for (Part p : parts) {
            long start = Math.max(0, first - p.first);
            long stop = Math.min(p.count - 1, last - p.first);
            if (start <= stop) files.add(new SegmentExportRange(Uri.fromFile(p.file), p.version, start, stop, p.count));
        }
        return new Range(id, first, last, files);
    }

    synchronized List<Part> snapshot() { return new ArrayList<>(parts); }

    synchronized void append(Part part) {
        part.first = total;
        parts.add(part);
        total += part.count;
    }

    synchronized void advance() {
        parts.get(parts.size() - 1).count++;
        total++;
    }

    final List<Part> parts = new ArrayList<>();
    volatile long total;
    boolean incomplete;

    void releaseImports() { releaseExcept(null); }

    void releaseExcept(File keep) {
        lifetime.cancel();
        clearLevels();
        for (Part part : parts) {
            if (!part.file.equals(keep) && (part.owned || SpectrogramCatalog.retained(part.file)))
                SpectrogramStorage.release(part.file);
        }
    }

    void sortAndCheck() throws IOException {
        arrange(false);
    }

    boolean needsOrder() {
        if (parts.size() < 2) return false;
        for (Part p : parts) if (p.count > 0 && (!p.bounds.hasStart || !p.bounds.hasEnd)) return true;
        return false;
    }

    void arrange(boolean keepOrder) throws IOException {
        if (!keepOrder && !needsOrder())
            Collections.sort(parts, (a, b) -> Long.compare(a.bounds.start, b.bounds.start));
        total = 0;
        long end = Long.MIN_VALUE;
        for (Part part : parts) {
            part.first = total;
            incomplete |= !part.complete;
            if (part.count == 0) continue;
            if (part.bounds.hasStart && end > part.bounds.start)
                throw new IOException("Overlapping spectrograms");
            if (Long.MAX_VALUE - total < part.count) throw new IOException("Row count overflow");
            total += part.count;
            if (part.bounds.hasEnd) end = Math.max(end, part.bounds.end);
        }
    }

    AtomSpectraSpectrogramData window(long start, int limit, CancellationToken token,
                                      ProgressCallback<Long> progress) throws IOException {
        return window(start, limit, token, progress, null);
    }

    AtomSpectraSpectrogramData window(long start, int limit, CancellationToken token,
                                      ProgressCallback<Long> progress, SpectrogramWindowLoader cache) throws IOException {
        return window(start, limit, token, progress, cache, null, null);
    }

    // During recovery, read the staged copy but bind each segment to its final file.
    AtomSpectraSpectrogramData window(long start, int limit, CancellationToken token,
                                      ProgressCallback<Long> progress, SpectrogramWindowLoader cache,
                                      File stagedTail, String resumeDevice) throws IOException {
        if (start < 0 || start > total || limit < 1) throw new IllegalArgumentException("Invalid window");
        long stop = start + Math.min(total - start, limit);
        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
        data.setLimit(limit);
        long offset = 0;
        for (Part part : snapshot()) {
            token.check();
            long from = Math.max(0, start - offset);
            long to = Math.min(part.count, stop - offset);
            if (from < to) {
                data.addWindowSegment(Uri.fromFile(part.file), part.version, from, part.detector);
                File input = stagedTail != null && part == tail() ? stagedTail : part.file;
                try (SpectrogramReader reader = new SpectrogramReader(input, part.version)) {
                    if (reader.rows < to) throw new IOException("ASWF history changed");
                    // The initial resume page reopens the file after the header check.
                    // Ordinary live windows are allowed to grow between reads.
                    if (resumeDevice != null && (reader.rows != part.count
                            || !resumeDevice.equals(reader.nativeIdentity())))
                        throw new IOException("ASWF history changed");
                    // A long live pan would evict its own raw blocks before they
                    // could be reused. Stream directly into the reduced history page.
                    boolean stream = live && to - from > SpectrogramMemory.cacheBytes() / (512L + 8L * reader.channels);
                    if (cache != null && !stream) cache.read(part, reader, from, to, data, token);
                    // addRow reduces counts immediately and clones calibration. A streaming
                    // scan can therefore reuse its channel buffer even on the first page.
                    else reader.scanRange(from, to, row -> {
                        token.check();
                        data.addRow(row, reader.indexed);
                        int count = data.rowCount();
                        if (count % 100 == 0) progress.accept((long) count);
                    });
                }
            }
            offset += part.count;
            if (offset >= stop) break;
        }
        return data;
    }
}
