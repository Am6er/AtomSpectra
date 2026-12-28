package org.fe57.atomspectra;

import android.util.JsonWriter;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** A frozen range, sampled in file order. Only four representatives per bucket are retained. */
final class MapArchivePayload {
    private final int buckets = SpectrogramMemory.profile() == 2 ? 512 : 2048;
    private final CancellationToken token = new CancellationToken();
    void cancel() { token.cancel(); }
    private static final int PAGE = 256;


    private static final class Point {
        final long row, counts, timestamp, run;
        final double lat, lon, duration, cps;
        Point(long row, long run, SpectrogramReader.Row r) {
            this.row = row;
            this.run = run;
            lat = r.telemetry.latitude;
            lon = r.telemetry.longitude;
            timestamp = r.millis;
            duration = SpectrogramReader.seconds(r.micros);
            long sum = 0;
            for (long n : r.counts) sum += n;
            counts = sum;
            cps = duration > 0 ? sum / duration : 0;
        }
    }

    private volatile SpectrogramArchive.Range range;
    private final SpectrogramArchive follow;
    private long bucketSize;
    private final List<Point> points = new ArrayList<>();
    private boolean ready;
    private long run, bucket = -1, previousEnd;
    private static final int MAX_POINTS = 16384;
    private Point first, last, min, max;

    MapArchivePayload(SpectrogramArchive.Range range) { this(range, null); }

    MapArchivePayload(SpectrogramArchive.Range range, SpectrogramArchive follow) {
        this.range = range;
        this.follow = follow;
    }

    private void flush() throws IOException {
        if (first == null) return;
        List<Point> picks = new ArrayList<>();
        picks.add(first); picks.add(last); picks.add(min); picks.add(max);
        Collections.sort(picks, (a, b) -> Long.compare(a.row, b.row));
        long previous = -1;
        for (Point p : picks) {
            if (p.row != previous) {
                if (points.size() >= MAX_POINTS) throw new TooManyGaps();
                points.add(p);
            }
            previous = p.row;
        }
        first = last = min = max = null;
    }

    static final class TooManyGaps extends IOException {}

    private void accept(long index, SpectrogramReader.Row row) throws IOException {
        boolean gap = row.gapAfter(previousEnd);
        previousEnd = row.millis;
        if (gap) { flush(); run++; }
        long b = (index - range.first) / bucketSize;
        if (b != bucket) { flush(); bucket = b; }
        if (row.micros == 0 || !MapHelper.isFiniteInRange(row.telemetry.latitude, row.telemetry.longitude)) {
            flush();
            run++;
            return;
        }
        Point p = new Point(index, run, row);
        if (first == null) first = min = max = p;
        last = p;
        if (p.cps < min.cps) min = p;
        if (p.cps > max.cps) max = p;
    }

    // map.js serializes refreshes. Freeze one generation for the entire page chain,
    // appending only new rows until the next power-of-two change in resolution.
    private void prepare(boolean refresh) throws IOException {
        if (follow != null && follow.failure != null) throw follow.failure;
        long from = range.first;
        if (ready) {
            if (!refresh || follow == null || follow.total <= range.last + 1) return;
            from = range.last + 1;
            range = follow.range(0, follow.total - 1);
            ready = false;
        }
        long size = 1;
        while ((range.last - range.first) / size >= buckets) size *= 2;
        if (from == range.first || size != bucketSize) {
            points.clear(); first = last = min = max = null; bucket = -1; run = previousEnd = 0;
            from = range.first;
            bucketSize = size;
        }
        long global = from;
        SpectrogramArchive.Range delta = from == range.first ? range : follow.range(from, range.last);
        for (AtomSpectraSpectrogramData.SegmentExportRange part : delta.ranges) {
            token.check();
            try (SpectrogramReader reader = new SpectrogramReader(new File(part.spectrogramFileName.getPath()), part.version)) {
                if (part.fileFromDelta == 0 && reader.gapBefore()) { flush(); run++; }
                if (reader.rows < part.minimumFileRows) throw new IOException("Map history changed");
                final long[] index = {global};
                reader.readRange(part.fileFromDelta, part.fileToDelta + 1, row -> {
                    token.check();
                    accept(index[0]++, row);
                });
                global = index[0];
            }
        }
        ready = true;
    }

    private interface Output { void write(JsonWriter w) throws IOException; }
    private static byte[] json(Output output) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (JsonWriter w = new JsonWriter(new OutputStreamWriter(bytes, StandardCharsets.UTF_8))) {
            output.write(w);
        }
        return bytes.toByteArray();
    }

    synchronized boolean isEmpty() { return ready && points.isEmpty() && first == null; }

    synchronized byte[] page(int page) throws IOException {
        prepare(page == 0);
        // Keep the open bucket for later appends, including its previous extrema.
        int closed = points.size();
        Point a = first, b = last, lo = min, hi = max;
        try {
            flush();
            return encode(page);
        } finally {
            points.subList(closed, points.size()).clear();
            first = a; last = b; min = lo; max = hi;
        }
    }

    private byte[] encode(int page) throws IOException {
        if (page < 0 || (long) page * PAGE > points.size()) throw new IOException("Invalid map page");
        return json(w -> {
            w.beginObject();
            w.name("mode").value("spectrogram");
            w.name("recordingId").value(follow == null ? range.recordingId + "/" + range.first + "/" + range.last : range.recordingId);
            w.name("rowCount").value(points.size());
            w.name("next").value((long) (page + 1) * PAGE < points.size() ? page + 1 : -1);
            w.name("tracks").beginArray();
            long previous = -1;
            int end = Math.min(points.size(), (page + 1) * PAGE);
            for (int i = page * PAGE; i < end; i++) {
                Point p = points.get(i);
                if (p.run != previous) {
                    if (previous != -1) w.endArray();
                    w.beginArray();
                    previous = p.run;
                }
                w.beginArray();
                w.value(p.lon); w.value(p.lat); w.value(p.counts); w.value(p.timestamp);
                w.value(p.duration); w.value(Long.toString(p.row)); w.value(Long.toString(p.run));
                w.endArray();
            }
            if (previous != -1) w.endArray();
            w.endArray(); w.endObject();
        });
    }

    byte[] detail(long index) throws IOException {
        SpectrogramArchive.Range range = this.range;
        if (index < range.first || index > range.last) throw new IOException("Invalid map row");
        long offset = index - range.first;
        for (AtomSpectraSpectrogramData.SegmentExportRange part : range.ranges) {
            long length = part.fileToDelta - part.fileFromDelta + 1;
            if (offset >= length) { offset -= length; continue; }
            long rowIndex = part.fileFromDelta + offset;
            return json(w -> {
                try (SpectrogramReader reader = new SpectrogramReader(new File(part.spectrogramFileName.getPath()), part.version)) {
                    // Reject a shortened part even if this particular index still exists.
                    if (reader.rows < part.minimumFileRows) throw new IOException("Map history changed");
                    reader.readRange(rowIndex, rowIndex + 1, r -> {
                        Point p = new Point(index, 0, r);
                        w.beginObject();
                        w.name("counts").value(p.counts);
                        w.name("timestamp").value(p.timestamp);
                        w.name("duration").value(p.duration);
                        w.endObject();
                    });
                }
            });
        }
        throw new IOException("Map row unavailable");
    }
}
