package org.fe57.atomspectra;

import android.net.Uri;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** A sorted list of immutable local documents shared by all windows of this selection. */
final class SpectrogramArchive {
    static final class Part {
        final File file;
        final int version;
        final long count;
        final SpectrogramReader.Bounds bounds;
        final boolean complete;
        final String detector;

        Part(File file, int version, CancellationToken token) throws IOException {
            this(file, version, token, ignored -> {}, null);
        }

        // A converted TXT has already passed readAll and a row-by-row comparison.
        Part(File file, int version, CancellationToken token, ProgressCallback<Long> verify,
             SpectrogramReader.Bounds converted) throws IOException {
            this.file = file;
            this.version = version;
            try (SpectrogramReader reader = new SpectrogramReader(file, version)) {
                detector = reader.detector();
                count = reader.rows;
                complete = reader.complete;
                Runtime rt = Runtime.getRuntime();
                bounds = converted != null ? converted : reader.validate(token,
                        (rt.maxMemory() - rt.totalMemory() + rt.freeMemory()) / 3, verify);
            }
        }
    }

    final List<Part> parts = new ArrayList<>();
    long total;
    boolean incomplete;

    void releaseImports() {
        for (Part part : parts) {
            SpectrogramStorage.release(part.file);
        }
    }

    void sortAndCheck() throws IOException {
        Collections.sort(parts, (a, b) -> Long.compare(a.bounds.start, b.bounds.start));
        total = 0;
        long end = Long.MIN_VALUE;
        for (Part part : parts) {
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
        if (start < 0 || start > total || limit < 1) throw new IllegalArgumentException("Invalid window");
        long stop = start + Math.min(total - start, limit);
        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
        data.setLimit(limit);
        long offset = 0;
        for (Part part : parts) {
            token.check();
            long from = Math.max(0, start - offset);
            long to = Math.min(part.count, stop - offset);
            if (from < to) {
                data.addWindowSegment(Uri.fromFile(part.file), part.version, from, part.detector);
                try (SpectrogramReader reader = new SpectrogramReader(part.file, part.version)) {
                    reader.readRange(from, to, row -> {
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
