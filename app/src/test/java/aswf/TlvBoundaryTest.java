package aswf;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.*;

/** Validate TLVs at their wire boundary, including semantic errors with valid lengths. */
public class TlvBoundaryTest {
    private static byte[] tlv(int tag, byte[] value) {
        return ByteBuffer.allocate(4 + value.length).order(ByteOrder.LITTLE_ENDIAN)
                .putShort((short) tag).putShort((short) value.length).put(value).array();
    }

    private static byte[] join(byte[]... parts) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) out.write(part);
        return out.toByteArray();
    }

    private static byte[] f(float value) {
        return ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(value).array();
    }

    private static byte[] gps(double lat, double lon) {
        return ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).putDouble(lat).putDouble(lon).array();
    }

    private static byte[] utf(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    private static void parse(int version, int grid, byte[] bytes, boolean aswf6) throws Exception {
        parse(version, grid, bytes, aswf6, 1000000L);
    }

    private static void parse(int version, int grid, byte[] bytes, boolean aswf6, long micros) throws Exception {
        String metadata = "{\"kind\":\"export\",\"source\":\"" + (aswf6 ? "aswf6" : "native")
                + "\",\"fields\":{\"16384\":\"org.example.humidity.v1\"}}";
        if (version == 7) {
            Codec.Header h = new Codec.Header();
            h.minor = 4;
            h.mask = 15;
            h.baseKind = aswf6 ? 1 : 0;
            // Metadata loading is exercised separately. Use the same decoded
            // metadata here so the TLV parser can test ASWF6 field rules.
            h.metadata = new org.json.JSONObject(metadata);
            Codec.Row r = new Codec.Row();
            r.grid = grid;
            r.channels = grid == 255 ? 0 : 16;
            r.durationUs = micros;
            Codec.parseTlvs(bytes, r, h);
            Codec.checkUnits(new HashMap<String, String>(), r);
            return;
        }
        Class<?> hc = Class.forName("aswf8.Codec$Header"), rc = Class.forName("aswf8.Codec$Row");
        Constructor<?> ctor = hc.getDeclaredConstructor();
        ctor.setAccessible(true);
        Object h = ctor.newInstance();
        set(hc, h, "minor", 4);
        set(hc, h, "mask", 15);
        set(hc, h, "metadata", new org.json.JSONObject(metadata));
        Object row = rc.getDeclaredConstructor().newInstance();
        set(rc, row, "grid", grid);
        set(rc, row, "channels", grid == 255 ? 0 : 16);
        set(rc, row, "durationUs", micros);
        Method m = Class.forName("aswf8.Codec").getDeclaredMethod("parseTlvs", byte[].class, rc, hc);
        m.setAccessible(true);
        try {
            m.invoke(null, bytes, row, h);
            Method units = Class.forName("aswf8.Codec").getDeclaredMethod("checkUnits", Map.class, rc);
            units.setAccessible(true);
            units.invoke(null, new HashMap<String, String>(), row);
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof Exception) throw (Exception) e.getCause();
            throw e;
        }
    }

    private static void set(Class<?> type, Object target, String name, Object value) throws Exception {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }


    private static byte[] i64(long value) {
        return ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(value).array();
    }

    private static byte[] saturation(int count) {
        return ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putShort(2, (short) count).array();
    }

    private static byte[] wideSaturation(int count) {
        return ByteBuffer.allocate(10).order(ByteOrder.LITTLE_ENDIAN).putInt(2, count).array();
    }

    private static byte[] inlineAs(int channels, int declaredCalibration, double... calibration) {
        ByteBuffer buffer = ByteBuffer.allocate(5 + 8 * calibration.length).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(channels).put((byte) declaredCalibration);
        for (double value : calibration) buffer.putDouble(value);
        return buffer.array();
    }

    private static byte[] inline(int channels, double... calibration) {
        return inlineAs(channels, calibration.length, calibration);
    }

    private static Object parseRow(int version, int grid, byte[] bytes, int minor, int mask,
                                   boolean aswf6, long micros) throws Exception {
        String metadata = "{\"kind\":\"export\",\"source\":\"" + (aswf6 ? "aswf6" : "native")
                + "\",\"fields\":{\"16384\":\"org.example.humidity.v1\"}}";
        if (version == 7) {
            Codec.Header h = new Codec.Header();
            h.minor = minor;
            h.mask = mask;
            h.baseKind = aswf6 ? 1 : 0;
            h.metadata = new org.json.JSONObject(metadata);
            Codec.Row row = new Codec.Row();
            row.grid = grid;
            row.channels = grid == 255 ? 0 : 16;
            row.durationUs = micros;
            Codec.parseTlvs(bytes, row, h);
            Codec.checkUnits(new HashMap<String, String>(), row);
            return row;
        }
        Class<?> hc = Class.forName("aswf8.Codec$Header"), rc = Class.forName("aswf8.Codec$Row");
        Constructor<?> ctor = hc.getDeclaredConstructor();
        ctor.setAccessible(true);
        Object h = ctor.newInstance();
        set(hc, h, "minor", minor);
        set(hc, h, "mask", mask);
        set(hc, h, "metadata", new org.json.JSONObject(metadata));
        Object row = rc.getDeclaredConstructor().newInstance();
        set(rc, row, "grid", grid);
        set(rc, row, "channels", grid == 255 ? 0 : 16);
        set(rc, row, "durationUs", micros);
        Method m = Class.forName("aswf8.Codec").getDeclaredMethod("parseTlvs", byte[].class, rc, hc);
        m.setAccessible(true);
        try {
            m.invoke(null, bytes, row, h);
            Method units = Class.forName("aswf8.Codec").getDeclaredMethod("checkUnits", Map.class, rc);
            units.setAccessible(true);
            units.invoke(null, new HashMap<String, String>(), row);
            return row;
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof Exception) throw (Exception) e.getCause();
            throw e;
        }
    }

    private static Object parseProfile(int version, int grid, byte[] bytes, int minor, int mask) throws Exception {
        return parseRow(version, grid, bytes, minor, mask, false, 1000000L);
    }

    private static int channelsOf(Object row) throws Exception {
        return row.getClass().getField("channels").getInt(row);
    }

    private static double[] calibrationOf(Object row) throws Exception {
        return (double[]) row.getClass().getField("calibration").get(row);
    }

    @SuppressWarnings("unchecked")
    private static Map<Integer, byte[]> tlvsOf(Object row) throws Exception {
        return (Map<Integer, byte[]>) row.getClass().getField("tlvs").get(row);
    }
    @Test public void validTelemetryAndInlineGrid() throws Exception {
        byte[] inline = ByteBuffer.allocate(21).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(16).put((byte) 2).putDouble(0).putDouble(1).array();
        byte[] telemetry = utf("{\"org.example.pressure.v1\":{\"value\":101325,\"unit\":\"Pa\"}}");
        byte[] fields = join(tlv(1, gps(90, -180)), tlv(2, f(0.5f)), tlv(3, f(-12)),
                tlv(8, telemetry), tlv(0x8009, inline), tlv(16384, new byte[]{(byte) 0x88, 0x13}));
        for (int version : new int[]{7, 8}) {
            Object row = parseProfile(version, 255, fields, 4, 15);
            assertEquals(16, channelsOf(row));
            assertArrayEquals(new double[]{0, 1}, calibrationOf(row), 0);
            Map<Integer, byte[]> parsed = tlvsOf(row);
            assertEquals(6, parsed.size());
            assertArrayEquals(gps(90, -180), parsed.get(1));
            assertArrayEquals(f(.5f), parsed.get(2));
            assertArrayEquals(f(-12), parsed.get(3));
            assertArrayEquals(telemetry, parsed.get(8));
            assertArrayEquals(inline, parsed.get(0x8009));
            assertArrayEquals(new byte[]{(byte) 0x88, 0x13}, parsed.get(16384));
            assertEquals("invalid required TLV 16384", assertThrows(IOException.class,
                    () -> parse(version, 0, tlv(0xc000, new byte[]{1}), false)).getMessage());
        }
    }

    @Test public void malformedTagsValuesAndUnitsAreRejected() throws Exception {
        byte[][] bad = {
            {1}, {1, 0, 4, 0, 1}, tlv(0, new byte[0]),
            join(tlv(2, f(1)), tlv(1, gps(0, 0))),
            join(tlv(2, f(1)), tlv(2, f(1))),
            tlv(1, gps(91, 0)), tlv(1, gps(0, Double.NaN)),
            tlv(2, f(-1)), tlv(2, f(Float.POSITIVE_INFINITY)), tlv(3, f(Float.NaN)),
            tlv(5, ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(Long.MIN_VALUE).array()),
            tlv(6, new byte[20]), tlv(16385, new byte[1]),
            tlv(16384, new byte[]{1}), tlv(16384, new byte[]{(byte) 0xff, (byte) 0xff}),
            tlv(8, utf("{\"x\":{\"value\":1,\"unit\":\"\"}}")),
            tlv(8, utf("{\"\":{\"value\":1,\"unit\":\"V\"}}")),
            tlv(8, utf("{\"x\":{\"value\":\"1\",\"unit\":\"V\"}}")),
            tlv(8, utf("{\"x\":{\"value\":1e9999,\"unit\":\"V\"}}")),
            tlv(8, utf("{\"x\":{\"value\":1,\"unit\":1}}")),
            tlv(8, utf("{\"org.example.pressure.v1\":{\"value\":1,\"unit\":\"hPa\"}}")),
            tlv(8, utf("{\"org.example.humidity.v1\":{\"value\":1,\"unit\":\"%\"}}"))
        };
        for (int version : new int[]{7, 8}) {
            for (byte[] bytes : bad) {
                try {
                    parse(version, 0, bytes, false);
                    fail("accepted invalid TLV " + java.util.Arrays.toString(bytes));
                } catch (IOException | org.json.JSONException expected) { }
            }
            parse(version, 0, tlv(16384, new byte[]{0x10, 0x27}), false); // 100.00% RH
            assertThrows(IOException.class, () -> parse(version, 0, tlv(16384, new byte[]{0x11, 0x27}), false));
            assertEquals("invalid inline grid TLV", assertThrows(IOException.class,
                    () -> parse(version, 255, tlv(0x8009, new byte[4]), false)).getMessage());
            assertThrows(IOException.class, () -> parse(version, 255, new byte[0], false));
            assertThrows(IOException.class, () -> parse(version, 0, tlv(0x8009, new byte[5]), false));
        }
    }

    @Test public void v8ChecksMeasurementRelationshipsAndNumericBounds() throws Exception {
        parse(8, 0, join(tlv(1, gps(0, 0)), tlv(2, f(1)), tlv(11, f(2)), tlv(12, f(1)),
                tlv(13, f(0.1f)), tlv(14, new byte[8]), tlv(15, f(1)), tlv(16, f(-2)),
                tlv(17, f(1)), tlv(18, f(1)), tlv(19, f(1)), tlv(20, new byte[]{1})), false);
        for (byte[] bytes : new byte[][] {
                tlv(11, f(1)), tlv(13, f(1)), tlv(14, new byte[8]), tlv(15, f(1)),
                tlv(18, f(0)), tlv(19, f(1)), tlv(20, new byte[]{1}),
                tlv(12, new byte[3]), tlv(16, f(Float.NaN)), tlv(17, f(-1)), tlv(16, f(Float.POSITIVE_INFINITY)),
                join(tlv(2, f(0)), tlv(11, f(1))), join(tlv(12, f(0)), tlv(13, f(1))),
                join(tlv(1, gps(0, 0)), tlv(14, ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
                        .putLong(Long.MIN_VALUE).array()))
        }) assertThrows(IOException.class, () -> parse(8, 0, bytes, false));
        assertEquals("invalid v8 field relationship", assertThrows(IOException.class,
                () -> parse(8, 0, tlv(12, f(1)), false, 0)).getMessage());
        parse(8, 0, tlv(12, f(1)), false, 1);
    }
    @Test public void standardFieldsEnforceExactLengthsAndNumericBoundaries() throws Exception {
        byte[] lowerGps = join(tlv(1, gps(-90, -180)), tlv(2, f(-0.0f)), tlv(3, f(-Float.MAX_VALUE)),
                tlv(5, i64(Long.MIN_VALUE + 1)));
        byte[] upperGps = join(tlv(1, gps(90, 180)), tlv(2, f(Float.MIN_VALUE)), tlv(3, f(Float.MAX_VALUE)),
                tlv(5, i64(Long.MAX_VALUE)));
        for (int version : new int[]{7, 8}) {
            parse(version, 0, lowerGps, false);
            parse(version, 0, upperGps, false);
            for (float dose : new float[]{-0.0f, Float.MIN_VALUE, Float.MAX_VALUE})
                parse(version, 0, tlv(2, f(dose)), false);

            int[] sizes = {0, 16, 4, 4, 8, 8, 20, 8};
            for (int id : new int[]{1, 2, 3, 4, 5, 7})
                parse(version, 0, tlv(id, new byte[sizes[id]]), false);
            for (int id : new int[]{1, 2, 3, 4, 5, 6, 7}) {
                assertEquals("standard TLV length", assertThrows(IOException.class,
                        () -> parse(version, 0, tlv(id, new byte[sizes[id] - 1]), false)).getMessage());
                assertEquals("standard TLV length", assertThrows(IOException.class,
                        () -> parse(version, 0, tlv(id, new byte[sizes[id] + 1]), false)).getMessage());
            }

            for (double lat : new double[]{Math.nextUp(90), Math.nextDown(-90), Double.POSITIVE_INFINITY,
                    Double.NEGATIVE_INFINITY, Double.NaN, Double.longBitsToDouble(0x7ff0000000000001L)})
                assertEquals("invalid GPS", assertThrows(IOException.class,
                        () -> parse(version, 0, tlv(1, gps(lat, 0)), false)).getMessage());
            for (double lon : new double[]{Math.nextUp(180), Math.nextDown(-180), Double.POSITIVE_INFINITY,
                    Double.NEGATIVE_INFINITY, Double.NaN, Double.longBitsToDouble(0x7ff8000000000001L)})
                assertEquals("invalid GPS", assertThrows(IOException.class,
                        () -> parse(version, 0, tlv(1, gps(0, lon)), false)).getMessage());
            for (float dose : new float[]{-Float.MIN_VALUE, -Float.MAX_VALUE, Float.NEGATIVE_INFINITY,
                    Float.NaN, Float.intBitsToFloat(0x7fc00001), Float.intBitsToFloat(0x7f800001)})
                assertEquals("invalid dose rate", assertThrows(IOException.class,
                        () -> parse(version, 0, tlv(2, f(dose)), false)).getMessage());
            for (float temperature : new float[]{Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY,
                    Float.intBitsToFloat(0x7fc00001), Float.intBitsToFloat(0x7f800001), Float.intBitsToFloat(0xffc00001)})
                assertEquals("invalid temperature", assertThrows(IOException.class,
                        () -> parse(version, 0, tlv(3, f(temperature)), false)).getMessage());
        }
    }

    @Test public void v8MeasurementLimitsAndNaNsDifferFromV7Extensions() throws Exception {
        byte[] allAtBoundaries = join(
                tlv(1, gps(0, 0)), tlv(2, f(Float.MIN_VALUE)),
                tlv(11, f(0f)), tlv(12, f(Float.MIN_VALUE)), tlv(13, f(0f)),
                tlv(14, i64(Long.MIN_VALUE + 1)), tlv(15, f(0f)), tlv(16, f(-Float.MAX_VALUE)),
                tlv(17, f(0f)), tlv(18, f(Float.MIN_VALUE)), tlv(19, f(0f)),
                tlv(20, new byte[]{(byte) 0xff}));
        parse(8, 0, allAtBoundaries, false);

        // Zero is an ordinary nonnegative value for 12 and 18 differs by requiring strictly positive.
        parse(8, 0, tlv(12, f(0f)), false, 1L);
        parse(8, 0, tlv(12, f(Float.MIN_VALUE)), false, Long.MIN_VALUE);
        for (float signed : new float[]{-Float.MAX_VALUE, -Float.MIN_VALUE, -0.0f, 0f,
                Float.MIN_VALUE, Float.MAX_VALUE})
            parse(8, 0, tlv(16, f(signed)), false);
        for (long ticks : new long[]{0L, Long.MAX_VALUE})
            parse(8, 0, join(tlv(1, gps(0, 0)), tlv(14, i64(ticks))), false);

        int[] floatIds = {11, 12, 13, 15, 16, 17, 18, 19};
        float[] nonFinite = {Float.intBitsToFloat(0x7fc00001), Float.NEGATIVE_INFINITY,
                Float.intBitsToFloat(0x7f800001), Float.intBitsToFloat(0xffa00001)};
        for (int id : floatIds) {
            for (float value : nonFinite)
                assertEquals("invalid v8 value", assertThrows(IOException.class,
                        () -> parse(8, 0, tlv(id, f(value)), false)).getMessage());
            if (id == 16) continue; // Signed values are valid and tested above.
            for (float value : new float[]{-Float.MIN_VALUE, -1f, -Float.MAX_VALUE})
                assertEquals("invalid v8 value", assertThrows(IOException.class,
                        () -> parse(8, 0, tlv(id, f(value)), false)).getMessage());
        }
        assertEquals("invalid v8 value", assertThrows(IOException.class,
                () -> parse(8, 0, tlv(18, f(-0.0f)), false)).getMessage());

        for (int id : new int[]{11, 12, 13, 14, 15, 16, 17, 18, 19, 20}) {
            int expected = id == 14 ? 8 : id == 20 ? 1 : 4;
            for (int length : new int[]{0, expected + 1})
                assertEquals("invalid v8 field length", assertThrows(IOException.class,
                        () -> parse(8, 0, tlv(id, new byte[length]), false)).getMessage());
        }

        // Version 7 has no measurement tags: the same ids remain unconstrained extensions.
        parse(7, 0, join(tlv(11, new byte[0]), tlv(12, new byte[0]), tlv(14, new byte[0]),
                tlv(18, f(Float.NaN)), tlv(20, new byte[0])), false);
    }

    @Test public void extendedFlagsInlineAndWideGridsAtBoundaryValues() throws Exception {
        Object single = parseProfile(7, 255, tlv(0x8009, inline(1)), 4, 15);
        assertEquals(1, channelsOf(single));
        assertArrayEquals(new double[0], calibrationOf(single), 0.0);
        double[] edgeCalibration = new double[33];
        for (int i = 0; i < edgeCalibration.length; i++) edgeCalibration[i] = i == 0 ? Double.MAX_VALUE : i * 0.5;
        byte[] maxInline = tlv(0x8009, inline(65536, edgeCalibration));
        for (int version : new int[]{7, 8}) {
            Object row = parseProfile(version, 255, maxInline, 4, 15);
            assertEquals(65536, channelsOf(row));
            assertArrayEquals(edgeCalibration, calibrationOf(row), 0.0);
            Object small = parseProfile(version, 255, tlv(0x8009, inline(1, edgeCalibration)), 4, 15);
            assertEquals(1, channelsOf(small));
            assertArrayEquals(edgeCalibration, calibrationOf(small), 0.0);

            byte[] wide = wideSaturation(65536);
            Object wideRow = parseProfile(version, 255,
                    join(tlv(0x8009, inline(65536)), tlv(0x800a, wide)), 4, 15);
            assertEquals(65536, channelsOf(wideRow));
            assertArrayEquals(wide, tlvsOf(wideRow).get(0x800a));
        }

        byte[] validInline = inline(1);
        for (int version : new int[]{7, 8}) {
            assertEquals("invalid required TLV 9", assertThrows(IOException.class,
                    () -> parseProfile(version, 0, tlv(9, new byte[0]), 4, 15)).getMessage());
            assertEquals("invalid required TLV 10", assertThrows(IOException.class,
                    () -> parseProfile(version, 0, tlv(10, new byte[0]), 4, 15)).getMessage());
            assertEquals("invalid required TLV 9", assertThrows(IOException.class,
                    () -> parseProfile(version, 255, tlv(0x8009, validInline), 4, 0)).getMessage());
            assertEquals("invalid required TLV 10", assertThrows(IOException.class,
                    () -> parseProfile(version, 0, tlv(0x800a, wideSaturation(65536)), 4, 0)).getMessage());
            assertEquals("invalid required TLV 9", assertThrows(IOException.class,
                    () -> parseProfile(version, 255, tlv(0x8009, validInline), 0, 15)).getMessage());
            assertEquals("invalid required TLV 10", assertThrows(IOException.class,
                    () -> parseProfile(version, 0, tlv(0x800a, wideSaturation(65536)), 0, 15)).getMessage());
            parseProfile(version, 0, tlv(9, new byte[]{1, 2, 3}), 0, 0);
            parseProfile(version, 0, tlv(10, new byte[]{1, 2, 3}), 0, 0);

            for (byte[] bad : new byte[][]{
                    tlv(0x8009, inline(0)), tlv(0x8009, inline(65537)), tlv(0x8009, inline(-1)),
                    tlv(0x8009, inline(1, new double[34])), tlv(0x8009, inlineAs(1, 1)),
                    tlv(0x8009, inlineAs(1, 0, 1.0))})
                assertEquals("invalid inline grid value", assertThrows(IOException.class,
                        () -> parseProfile(version, 255, bad, 4, 15)).getMessage());
            for (double bad : new double[]{Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY,
                    Double.longBitsToDouble(0x7ff0000000000001L)})
                assertEquals("invalid inline calibration", assertThrows(IOException.class,
                        () -> parseProfile(version, 255, tlv(0x8009, inline(1, bad)), 4, 15)).getMessage());
            assertEquals("invalid TLV order/length", assertThrows(IOException.class,
                    () -> parseProfile(version, 255, join(tlv(0x8009, inline(1)), tlv(0x8009, inline(2))),
                            4, 15)).getMessage());

            for (byte[] badWide : new byte[][]{wideSaturation(0), wideSaturation(65535), wideSaturation(65537),
                    new byte[9], new byte[11]})
                assertEquals("wide sat_ch", assertThrows(IOException.class,
                        () -> parseProfile(version, 255,
                                join(tlv(0x8009, inline(65536)), tlv(0x800a, badWide)), 4, 15)).getMessage());
            assertEquals("wide sat_ch", assertThrows(IOException.class,
                    () -> parseProfile(version, 0, tlv(0x800a, wideSaturation(65536)), 4, 15)).getMessage());
            assertEquals("wide sat_ch", assertThrows(IOException.class,
                    () -> parseRow(version, 255, join(tlv(0x8009, inline(65536)),
                            tlv(0x800a, wideSaturation(65536))), 4, 15, true, 1000000L)).getMessage());
            assertEquals("wide sat_ch", assertThrows(IOException.class,
                    () -> parseProfile(version, 255, join(tlv(4, saturation(0)), tlv(0x8009, inline(65536)),
                            tlv(0x800a, wideSaturation(65536))), 4, 15)).getMessage());

            Object narrow = parseProfile(version, 0, tlv(4, saturation(16)), 4, 15);
            assertArrayEquals(saturation(16), tlvsOf(narrow).get(4));
            assertEquals("sat_ch", assertThrows(IOException.class,
                    () -> parseProfile(version, 0, tlv(4, saturation(17)), 4, 15)).getMessage());
        }

        // The narrow count is u16. The following four bytes are a separate field.
        byte[] limited = saturation(16);
        java.util.Arrays.fill(limited, 4, 8, (byte) 0xff);
        for (int version : new int[]{7, 8}) {
            Object row = parseProfile(version, 0, tlv(4, limited), 4, 15);
            assertArrayEquals(limited, tlvsOf(row).get(4));
            assertEquals("sat_ch", assertThrows(IOException.class,
                    () -> parseProfile(version, 0, tlv(4, saturation(65535)), 4, 15)).getMessage());
        }
    }
}
