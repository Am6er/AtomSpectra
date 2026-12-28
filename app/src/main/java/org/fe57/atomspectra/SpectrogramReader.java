package org.fe57.atomspectra;

import org.json.JSONObject;

import java.io.Closeable;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.Map;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

final class SpectrogramReader implements Closeable {
    interface Consumer {
        void accept(Row row) throws IOException;
    }

    static final class Row {
        final long[] counts;
        final int[] nonzero;
        final int size;
        final double[] calibration;
        final long micros, millis, identity, startMillis, startTicks, endTicks;
        final boolean hasStart;
        final int startToleranceMillis;

        boolean gapAfter(long previousEnd) {
            return previousEnd != 0 && hasStart && startMillis > previousEnd + startToleranceMillis;
        }
        final RowTelemetry telemetry;

        Row(long[] counts, double[] calibration, long micros, long ticks, long session,
            long sequence, Map<Integer, byte[]> fields, boolean v8) throws IOException {
            this(counts, calibration, micros, ticks, session, sequence, fields, v8, null, counts.length);
        }

        private Row(long[] counts, double[] calibration, long micros, long ticks, long session,
                    long sequence, Map<Integer, byte[]> fields, boolean v8, int[] nonzero, int size) {
            this.counts = counts;
            this.nonzero = nonzero;
            this.size = size;
            this.calibration = calibration;
            this.micros = micros;
            this.millis = ticks == Long.MIN_VALUE ? 0 : ticks / 10000;
            long start = Bounds.begin(ticks, micros, fields);
            startTicks = start;
            endTicks = ticks;
            this.hasStart = start != Long.MIN_VALUE && (ticks == Long.MIN_VALUE || start <= ticks);
            this.startMillis = hasStart ? start / 10000 : 0;
            // Live acquisition time alone is only an estimate of wall time. Small
            // scheduling offsets between consecutive frames are not lost measurements.
            startToleranceMillis = fields.containsKey(5) || fields.containsKey(7) ? 1
                    : (int) Math.max(1, Math.min(250, seconds(micros) * 100));
            this.identity = session << 32 | sequence;
            this.telemetry = RowTelemetry.decode(fields, v8);
        }
    }

    // ASWF durations are unsigned. Keep the bit pattern until conversion to display units.
    static double seconds(long micros) {
        return (micros >= 0 ? (double) micros : (micros & Long.MAX_VALUE) + 0x1.0p63) / 1e6;
    }

    static final class Bounds {
        long start = Long.MAX_VALUE, end = Long.MIN_VALUE;
        boolean hasStart, hasEnd, inconsistent, duplicates, gaps, rounded;
        private long previousStart = Long.MIN_VALUE, previousEnd = Long.MIN_VALUE;
        boolean orderedTimes = true;

        void include(long ticks, long micros, Map<Integer, byte[]> fields) {
            if (ticks != Long.MIN_VALUE) {
                end = Math.max(end, ticks);
                hasEnd = true;
            }
            long begin = begin(ticks, micros, fields);
            if (begin == Long.MIN_VALUE || ticks == Long.MIN_VALUE || begin > ticks
                    || begin < previousStart || ticks < previousEnd) orderedTimes = false;
            previousStart = begin;
            previousEnd = ticks;
            if (begin == Long.MIN_VALUE && ticks == Long.MIN_VALUE) return;
            if (begin == Long.MIN_VALUE || (ticks != Long.MIN_VALUE && begin > ticks)) {
                inconsistent = true;
                begin = ticks;
            }
            start = Math.min(start, begin);
            hasStart = true;
        }

        static long begin(long ticks, long micros, Map<Integer, byte[]> fields) {
            byte[] explicit = fields.get(5);
            if (explicit != null) return number(explicit);
            if (ticks == Long.MIN_VALUE) return Long.MIN_VALUE;
            byte[] elapsed = fields.get(7);
            long us = elapsed == null ? micros : number(elapsed);
            if (us < 0 || us > Long.MAX_VALUE / 10 || ticks <= Long.MIN_VALUE + us * 10)
                return Long.MIN_VALUE;
            return ticks - us * 10;
        }

        private static long number(byte[] bytes) {
            return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getLong();
        }
    }

    private final aswf.AswfReader seven;
    private final aswf8.AswfReader eight;
    final long rows;
    final JSONObject metadata;
    final boolean complete, indexed;
    final int mask, channels;
    final long generation, confirmed;

    static int version(File file) throws IOException {
        if (SpectrogramDirect.registered(file)) return 8;
        byte[] b = new byte[6];
        try (DataInputStream in = new DataInputStream(new FileInputStream(file))) {
            in.readFully(b);
        }
        if (b[0] != 'A' || b[1] != 'S' || b[2] != 'W') {
            String prefix = new String(b, java.nio.charset.StandardCharsets.UTF_8);
            if ("FORMAT".equals(prefix) || "\ufeffFOR".equals(prefix)) return 0;
            throw new IOException("Expected FORMAT: 3 / ASWF");
        }
        int major = (b[4] & 255) | ((b[5] & 255) << 8);
        if ((major != 7 && major != 8) || b[3] != '0' + major)
            throw new IOException("ASW" + (char)b[3] + " / major " + major);
        return major;
    }

    SpectrogramReader(File file, int version) throws IOException {
        if (version != 7 && version != 8) throw new IOException("Expected ASWF v7/v8");
        String path = file.getAbsolutePath();
        seven = version == 7 ? openSeven(path) : null;
        eight = version == 8 ? openEight(file) : null;
        try {
            rows = seven != null ? seven.rowCount() : eight.rowCount();
            metadata = seven != null ? seven.metadata() : eight.metadata();
            complete = seven != null ? seven.isComplete() : eight.isComplete();
            mask = seven != null ? seven.mask() : eight.mask();
            indexed = mask <= 1;
            channels = seven != null ? seven.channels() : eight.channels();
            confirmed = seven != null ? seven.confirmedRowCount() : eight.confirmedRowCount();
            generation = seven != null ? seven.liveGeneration() : eight.liveGeneration();
        } catch (RuntimeException e) {
            close();
            throw e;
        }
    }

    private static aswf.AswfReader openSeven(String path) throws IOException {
        try {
            return aswf.AswfReader.open(path);
        } catch (IOException closedError) {
            try {
                return aswf.AswfReader.openLive(path);
            } catch (IOException liveError) {
                closedError.addSuppressed(liveError);
                throw closedError;
            }
        }
    }

    private static aswf8.AswfReader openEight(File file) throws IOException {
        try {
            return SpectrogramDirect.read(file, false, false);
        } catch (IOException closedError) {
            try {
                return SpectrogramDirect.read(file, true, false);
            } catch (IOException liveError) {
                closedError.addSuppressed(liveError);
                throw closedError;
            }
        }
    }

    boolean gapBefore() {
        JSONObject original = metadata.optJSONObject("original");
        return original != null && original.optBoolean("gap_before", false);
    }

    String nativeIdentity() throws IOException {
        return eight != null && complete ? SpectrogramRecovery.nativeIdentity(eight) : null;
    }

    String detector() {
        String detector = metadata.optString("serial", metadata.optString("model", ""));
        JSONObject original = metadata.optJSONObject("original");
        if (original != null) {
            if (original.has("device_id")) return original.optString("device_id", detector);
            if (detector.isEmpty() && original.optJSONArray("lines") != null)
                return original.optJSONArray("lines").optString(7, "");
        }
        return detector;
    }

    private Row row(aswf.Spectrum r) throws IOException {
        return new Row(r.counts, r.calibration, r.durationUs, r.endTicks, r.session, r.sequence, r.fields, false);
    }

    private Row row(aswf8.Spectrum r) throws IOException {
        return new Row(r.counts, r.calibration, r.durationUs, r.endTicks, r.session, r.sequence, r.fields, true);
    }

    void readRange(long from, long to, Consumer sink) throws IOException {
        if (seven != null) seven.readSlice(from, to, r -> sink.accept(row(r)));
        else eight.readSlice(from, to, r -> sink.accept(row(r)));
    }

    /** Reduction only. The channel and index arrays are borrowed until the callback returns. */
    void scanRange(long from, long to, Consumer sink) throws IOException {
        if (seven != null) seven.scan(from, to, false, (r, indices, size) ->
                sink.accept(new Row(r.counts, r.calibration, r.durationUs, r.endTicks, r.session, r.sequence,
                        r.fields, false, indices, size)));
        else eight.scan(from, to, false, (r, indices, size) ->
                sink.accept(new Row(r.counts, r.calibration, r.durationUs, r.endTicks, r.session, r.sequence,
                        r.fields, true, indices, size)));
    }

    Bounds edges(CancellationToken token) throws IOException {
        Bounds bounds = new Bounds();
        if (rows > 0) {
            Consumer edge = row -> {
                token.check();
                if (row.hasStart && !bounds.hasStart) {
                    bounds.start = row.startTicks;
                    bounds.hasStart = true;
                }
                bounds.hasEnd = row.endTicks != Long.MIN_VALUE;
                bounds.end = row.endTicks;
            };
            readRange(0, 1, edge);
            if (rows > 1) {
                boolean known = bounds.hasStart;
                readRange(rows - 1, rows, edge);
                bounds.hasStart = known;
            }
        }
        return bounds;
    }

    // Only the indexed export profile needs a per-identity table in the SDK.
    void validate(CancellationToken token, long available) throws IOException {
        validate(token, available, ignored -> {});
    }

    Bounds validate(CancellationToken token, long available, ProgressCallback<Long> progress) throws IOException {
        return validate(token, available, progress, null);
    }

    Bounds validate(CancellationToken token, long available, ProgressCallback<Long> progress,
                    Consumer visitor) throws IOException {
        // openLive can expose the prefix of a mask-31 stream stopped by an
        // invalid complete row. A truncated row is different and is viewable.
        if (seven != null ? seven.ambiguousTail() : eight.ambiguousTail())
            throw new IOException("Invalid or ambiguous ASWF tail");
        if (indexed && rows > available / 160)
            throw new IOException("Insufficient memory for the ASWF identity table");
        Bounds bounds = new Bounds();
        if (seven != null) {
            seven.scan(0, rows, true, (r, indices, size) -> {
                checked(r.index, token, progress);
                if (visitor != null) visitor.accept(new Row(r.counts, r.calibration, r.durationUs, r.endTicks,
                        r.session, r.sequence, r.fields, false, indices, size));
                bounds.include(r.endTicks, r.durationUs, r.fields);
            });
            bounds.duplicates = seven.hasDuplicates();
            bounds.gaps = seven.hasSequenceGaps();
        } else {
            eight.scan(0, rows, true, (r, indices, size) -> {
                checked(r.index, token, progress);
                if (visitor != null) visitor.accept(new Row(r.counts, r.calibration, r.durationUs, r.endTicks,
                        r.session, r.sequence, r.fields, true, indices, size));
                bounds.include(r.endTicks, r.durationUs, r.fields);
            });
            bounds.duplicates = eight.hasDuplicates();
            bounds.gaps = eight.hasSequenceGaps();
        }
        return bounds;
    }

    private static void checked(long index, CancellationToken token, ProgressCallback<Long> progress)
            throws IOException {
        token.check();
        if ((index + 1) % 256 == 0) progress.accept(index + 1);
    }

    @Override public void close() throws IOException {
        if (seven != null) seven.close();
        else eight.close();
    }
}
