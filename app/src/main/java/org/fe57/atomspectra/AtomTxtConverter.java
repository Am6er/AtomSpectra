package org.fe57.atomspectra;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;

/** Streaming FORMAT 3 parser for conversion and verification. */
final class AtomTxtConverter implements Closeable {
    // A malformed document with no newline must not turn a streaming
    // conversion into a single allocation the size of the whole document.
    static final int LINE_LIMIT = 2 * 1024 * 1024;
    static final class Lines implements Closeable {
        private final InputStreamReader input;
        private final char[] chars;

        Lines(InputStream stream, int bufferSize) {
            input = new InputStreamReader(stream, StandardCharsets.UTF_8.newDecoder());
            chars = new char[bufferSize];
        }

        @Override public void close() throws IOException { input.close(); }
        private int pos, len;
        private boolean skipLf;

        static final class TooLong extends IOException {
            TooLong(int limit) { super("FORMAT 3 line exceeds " + limit + " characters"); }
        }

        String required() throws IOException {
            String value = line(LINE_LIMIT);
            if (value == null) throw new IllegalArgumentException("Unexpected EOF");
            return value;
        }

        // Discovery skips thousands of baseline values. Consume complete lines
        // in the buffer without allocating a String per channel. Leave split
        // lines and CRLF across buffer boundaries to the bounded reader.
        boolean skipBaseline(int channels) throws IOException {
            for (int i = 0; i < channels; i++) {
                if (skipLf && pos < len) {
                    skipLf = false;
                    if (chars[pos] == '\n') pos++;
                }
                int end = pos;
                while (end < len && chars[end] != '\n' && chars[end] != '\r') end++;
                if (end == len) {
                    if (required().isEmpty()) return false;
                } else {
                    if (end == pos) return false;
                    skipLf = chars[end] == '\r';
                    pos = end + 1;
                }
            }
            return true;
        }

        String line(int limit) throws IOException {
            StringBuilder pending = null;
            while (true) {
                if (pos == len) {
                    int n = input.read(chars);
                    if (n < 0) return pending == null ? null : pending.toString();
                    pos = 0;
                    len = n;
                }
                if (skipLf) {
                    skipLf = false;
                    if (chars[pos] == '\n') {
                        pos++;
                        continue;
                    }
                }
                int start = pos;
                while (pos < len && chars[pos] != '\n' && chars[pos] != '\r') pos++;
                int size = pos - start;
                if ((pending == null ? 0 : pending.length()) + size > limit)
                    throw new TooLong(limit);
                if (pos < len) {
                    skipLf = chars[pos++] == '\r';
                    return pending == null ? new String(chars, start, size) : pending.append(chars, start, size).toString();
                }
                if (pending == null) pending = new StringBuilder(size);
                pending.append(chars, start, size);
            }
        }
    }

    private final Lines input;
    private final String[] header = new String[11];
    final double[] calibration, baseline;
    final String baseUs;
    private boolean rounded;
    private long index;

    AtomTxtConverter(InputStream stream) throws IOException {
        input = new Lines(stream, 32768);
        try {
            for (int i = 0; i < header.length; i++) header[i] = input.required();
            if (header[0].startsWith("\ufeff")) header[0] = header[0].substring(1);
            if (!header[0].equals("FORMAT: 3")) throw new IOException("Expected FORMAT: 3 / ASWF");
            baseUs = unsignedMicros(header[8]).toString();
            int n = Integer.parseInt(header[9]);
            int degree = Integer.parseInt(header[10]);
            if (n < 1 || n > 65536 || degree < 0 || degree > 32)
                throw new IOException("Invalid channel count or degree");
            calibration = new double[degree + 1];
            baseline = new double[n];
            for (int i = 0; i <= degree; i++) calibration[i] = decimal(input.required());
            for (int i = 0; i < n; i++) {
                BigDecimal value = new BigDecimal(input.required());
                if (value.signum() < 0) throw new IOException("Negative baseline");
                baseline[i] = value.doubleValue();
                if (Double.isInfinite(baseline[i])) throw new IOException("Baseline overflow");
                if (!rounded && value.compareTo(new BigDecimal(baseline[i])) != 0) rounded = true;
            }
        } catch (IOException | RuntimeException e) {
            input.close();
            throw new IOException("FORMAT 3 header: " + e.getMessage(), e);
        }
    }

    private static double decimal(String text) {
        double d = new BigDecimal(text).doubleValue();
        if (Double.isInfinite(d)) throw new NumberFormatException("Overflow");
        return d;
    }

    private static java.math.BigInteger unsignedMicros(String text) {
        BigDecimal value = new BigDecimal(text);
        if (value.signum() < 0) throw new NumberFormatException("Negative duration");
        if (value.signum() == 0) return java.math.BigInteger.ZERO;
        value = value.scaleByPowerOfTen(6).stripTrailingZeros();
        if (value.scale() > 0 || (long) value.precision() - value.scale() > 20)
            throw new NumberFormatException("Invalid microseconds");
        java.math.BigInteger result = value.toBigIntegerExact();
        if (result.bitLength() > 64) throw new NumberFormatException("Duration overflow");
        return result;
    }

    private static long count(String text) {
        int dot = text.indexOf('.');
        if (dot >= 0) {
            if (dot == text.length() - 1) throw new NumberFormatException("Missing fractional part");
            for (int i = dot + 1; i < text.length(); i++)
                if (text.charAt(i) != '0') throw new NumberFormatException("Expected an integral count");
            text = text.substring(0, dot);
        }
        long value = Long.parseLong(text);
        if (value < 0 || value > 0xffffffffL) throw new NumberFormatException("Expected u32");
        return value;
    }

    private static Map<Integer, byte[]> location(String a, String b) {
        if ((a.isEmpty() && b.isEmpty()) || ("NaN".equals(a) && "NaN".equals(b)))
            return Collections.emptyMap();
        if (a.isEmpty() || b.isEmpty() || "NaN".equals(a) || "NaN".equals(b))
            throw new IllegalArgumentException("Incomplete GPS pair");
        double lat = decimal(a), lon = decimal(b);
        if (!MapHelper.isFiniteInRange(lat, lon)) throw new IllegalArgumentException("Invalid GPS");
        // Spectrum.setLocation(null) in the legacy Android writer emits 0/0.
        if (lat == 0 && lon == 0) return Collections.emptyMap();
        return Collections.singletonMap(1, ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
                .putDouble(lat).putDouble(lon).array());
    }

    // The picker has already read lines 1..7. Skip the initial spectrum and
    // validate just one measurement using the same grammar as the importer.
    static boolean hasTimedRow(Lines input) throws IOException {
        try {
            input.required(); // device
            unsignedMicros(input.required());
            int channels = Integer.parseInt(input.required());
            int degree = Integer.parseInt(input.required());
            if (channels < 1 || channels > 65536 || degree < 0 || degree > 32) return false;
            for (int i = 0; i <= degree; i++) decimal(input.required());
            return input.skipBaseline(channels) && readRow(input, channels, 0) != null;
        } catch (IllegalArgumentException | ArithmeticException | java.nio.charset.CharacterCodingException
                 | Lines.TooLong invalid) {
            // Provider I/O failures must propagate so a retry remains possible.
            return false;
        }
    }

    private static aswf8.Spectrum readRow(Lines input, int channels, long seq) throws IOException {
        String date;
        do date = input.line(LINE_LIMIT); while (date != null && date.isEmpty());
        if (date == null) return null;
        long ms = Long.parseLong(date);
        if (ms > Long.MAX_VALUE / 10000 || ms < Long.MIN_VALUE / 10000)
            throw new IllegalArgumentException("Timestamp overflow");
        Map<Integer, byte[]> fields = location(input.required(), input.required());
        long duration = unsignedMicros(input.required()).longValue();
        String line = input.required();
        long[] values = new long[channels];
        int start = 0;
        for (int i = 0; i < channels; i++) {
            int end = line.indexOf('\t', start);
            if (end < 0) end = line.length();
            if (start >= end) throw new IllegalArgumentException("Missing channel " + i);
            int digit = line.charAt(start) - '0';
            values[i] = end == start + 1 && digit >= 0 && digit <= 9
                    ? digit : count(line.substring(start, end));
            start = end + 1;
        }
        if (start < line.length()) throw new IllegalArgumentException("Extra channels");
        return aswf8.Spectrum.of(ms == 0 ? Long.MIN_VALUE : ms * 10000, duration,
                1 + (seq >>> 32), seq & 0xffffffffL, 0, values, null, fields);
    }

    aswf8.Spectrum next() throws IOException {
        try {
            aswf8.Spectrum row = readRow(input, baseline.length, index);
            if (row != null) index++;
            return row;
        } catch (IOException | RuntimeException e) {
            throw new IOException("FORMAT 3 #" + (index + 1) + ": " + e.getMessage(), e);
        }
    }

    private String metadata() throws IOException {
        try {
            return new JSONObject().put("source", "atom3").put("kind", "export")
                    .put("original", new JSONObject().put("lines", new JSONArray(Arrays.asList(header))))
                    .put("base_us", baseUs).put("calibration", new JSONArray(calibration))
                    .toString();
        } catch (JSONException e) {
            throw new IOException(e);
        }
    }

    private void verifyHeader(JSONObject metadata) throws IOException {
        JSONObject original = metadata.optJSONObject("original");
        JSONArray lines = original == null ? null : original.optJSONArray("lines");
        if (!baseUs.equals(metadata.optString("base_us")) || lines == null || lines.length() != header.length)
            throw new IOException("Invalid converted header");
        for (int i = 0; i < header.length; i++)
            if (!header[i].equals(lines.opt(i))) throw new IOException("Invalid converted header");
        // An empty TXT has no rows on which to verify the energy scale.
        if (index == 0) {
            JSONArray scale = metadata.optJSONArray("calibration");
            if (scale == null || scale.length() != calibration.length)
                throw new IOException("Invalid converted calibration");
            for (int i = 0; i < calibration.length; i++)
                if (scale.optDouble(i) != calibration[i]) throw new IOException("Invalid converted calibration");
        }
    }

    /** The caller owns a fresh staging directory. Never remove an existing destination. */
    static SpectrogramReader.Bounds convert(File txt, File destination, CancellationToken token,
                        ProgressCallback<Long> progress) throws IOException {
        return convert(txt, destination, token, new ConversionProgress() {
            @Override public void converting(long rows) { progress.accept(rows); }
            @Override public void verifying(long rows, long total) { progress.accept(rows); }
        });
    }

    interface ConversionProgress {
        void converting(long rows);
        void verifying(long rows, long total);
    }

    static SpectrogramReader.Bounds convert(File txt, File destination, CancellationToken token,
                                             ConversionProgress progress) throws IOException {
        boolean created = false, verified = false;
        long total;
        SpectrogramReader.Bounds bounds = new SpectrogramReader.Bounds();
        try {
            try (AtomTxtConverter source = new AtomTxtConverter(new FileInputStream(txt));
                 aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.openRawHeader(
                         destination.getAbsolutePath(), source.metadata(), source.baseline.length,
                         4, 15, 2, source.baseline)) {
                created = true;
                aswf8.Spectrum row;
                while ((row = source.next()) != null) {
                    token.check();
                    try {
                        writer.write(row);
                    } catch (IOException | RuntimeException e) {
                        throw new IOException("FORMAT 3 #" + source.index + ": " + e.getMessage(), e);
                    }
                    if (source.index % 100 == 0) progress.converting(source.index);
                }
                token.check();
                writer.complete();
                total = source.index;
            }
            progress.verifying(0, total);
            try (AtomTxtConverter source = new AtomTxtConverter(new FileInputStream(txt));
                 aswf8.AswfReader reader = aswf8.AswfReader.open(destination.getAbsolutePath())) {
                if (!Arrays.equals(reader.baseline(), source.baseline) || !reader.isComplete())
                    throw new IOException("Invalid converted baseline");
                reader.readAll(row -> {
                    token.check();
                    bounds.include(row.endTicks, row.durationUs, row.fields);
                    aswf8.Spectrum expected = source.next();
                    if (expected == null || row.durationUs != expected.durationUs ||
                            row.endTicks != expected.endTicks || !Arrays.equals(row.counts, expected.counts)
                            || !Arrays.equals(row.calibration, source.calibration)
                            || !Arrays.equals(row.fields.get(1), expected.fields.get(1)))
                        throw new IOException("FORMAT 3 #" + (row.index + 1) + ": verification failed");
                    if (source.index % 100 == 0) progress.verifying(source.index, total);
                });
                if (source.next() != null) throw new IOException("Missing converted rows");
                source.verifyHeader(reader.metadata());
                bounds.rounded = source.rounded;
                token.check();
            }
            progress.verifying(total, total);
            verified = true;
            return bounds;
        } finally {
            if (created && !verified && !destination.delete()) destination.deleteOnExit();
        }
    }

    @Override public void close() throws IOException { input.close(); }
}
