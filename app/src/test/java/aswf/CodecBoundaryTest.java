package aswf;

import org.junit.Test;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Random;

import static org.junit.Assert.*;

/** Exercise wire-level rejection independently of the writer and Android UI. */
public class CodecBoundaryTest {
    private static void strict(int version, String json) throws Exception {
        if (version == 7) {
            Codec.checkStrictJson(json);
            return;
        }
        Method m = Class.forName("aswf8.Codec").getDeclaredMethod("checkStrictJson", String.class);
        m.setAccessible(true);
        try {
            m.invoke(null, json);
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof IOException) throw (IOException) e.getCause();
            throw e;
        }
    }

    private static void assertStrictJsonValid(String json) throws Exception {
        for (int version : new int[]{7, 8}) strict(version, json);
    }

    private static void assertStrictJsonInvalid(String json, String reason) throws Exception {
        for (int version : new int[]{7, 8}) {
            IOException error = assertThrows("v" + version + ": " + json, IOException.class,
                    () -> strict(version, json));
            assertEquals("v" + version + ": " + json, reason, error.getMessage());
        }
    }

    @Test public void strictJsonAcceptsNestedValuesEscapesAndNumericExtremes() throws Exception {
        String[] valid = {
            "{}", " \r\n { \"a\" : [true,false,null,{},[],0,-0,1.25e+30,-1E-7] } \t",
            "{\"\\u0072ecord_id\":{\"nested\":\"value\"},\"other\":1e9999}",
            "{\"\\\"\\\\\\/\\b\\f\\n\\r\\t\":\"\\u0041\\u00eF\\uD83D\\uDE00\"}",
            "{\"\\uE000\":\"\\uFFFF\"}", "{\"😀\":\"é😀\"}"
        };
        for (int version : new int[]{7, 8}) for (String json : valid) strict(version, json);
    }

    @Test public void strictJsonRejectsAmbiguousAndMalformedValues() throws Exception {
        String[] invalid = {
            "", "[]", "{", "{}x", "{a:1}", "{\"a\"}", "{\"a\":}", "{\"a\":1,}",
            "{\"a\":1,\"\\u0061\":2}", "{\"a\":{\"b\":1,\"b\":2}}",
            "{\"a\":[1,]}", "{\"a\":[1 2]}", "{\"a\":truex}", "{\"a\":tru}",
            "{\"a\":fals}", "{\"a\":nul}", "{\"a\":-}", "{\"a\":01}",
            "{\"a\":1.}", "{\"a\":1e}", "{\"a\":1e+}", "{\"a\":+1}",
            "{\"a\":-x}", "{\"a\":1./}", "{\"a\":1e/}", "{\"a\":1e+/}",
            "{\"a\":\"\\u/000\"}", "{\"a\":\"\\u:000\"}", "{\"a\":\"\\uG000\"}",
            "{\"a\":\"" + (char) 0xd800,
            "{\"a\":\"\\q\"}", "{\"a\":\"\\u00xz\"}", "{\"a\":\"\\u12",
            "{\"a\":\"\\uD800\"}", "{\"a\":\"\\uD800\\u0041\"}",
            "{\"a\":\"\\uDC00\"}", "{\"a\":\"\n\"}",
            "{\"a\":\"" + (char) 0xd800 + "\"}", "{\"a\":\"" + (char) 0xdc00 + "\"}"
        };
        for (int version : new int[]{7, 8}) for (String json : invalid) {
            try {
                strict(version, json);
                fail("accepted v" + version + ": " + json);
            } catch (IOException expected) {
                assertTrue(expected.getMessage().contains("JSON"));
            }
        }
    }

    @Test public void rowEncoderRoundTripsEveryWidthAndPartialGroup() throws Exception {
        Codec.RowEncoder encoder = new Codec.RowEncoder();
        Class<?> encoder8 = Class.forName("aswf8.Codec$RowEncoder");
        java.lang.reflect.Constructor<?> ctor = encoder8.getDeclaredConstructor();
        ctor.setAccessible(true);
        Object other = ctor.newInstance();
        Method encode8 = encoder8.getDeclaredMethod("encode", long[].class, int.class, int.class);
        encode8.setAccessible(true);
        java.lang.reflect.Field code8 = encoder8.getDeclaredField("code");
        java.lang.reflect.Field buffer8 = encoder8.getDeclaredField("buffer");
        code8.setAccessible(true);
        buffer8.setAccessible(true);
        Method decode8 = Class.forName("aswf8.Codec").getDeclaredMethod("decode",
                int.class, byte[].class, int.class, int.class, int.class);
        decode8.setAccessible(true);
        Random random = new Random(5317);
        long[] limits = {0, 1, 3, 15, 255, 65535, 0xffffffffL};
        for (int n : new int[]{1, 7, 63, 64, 65, 127, 128, 129, 513}) {
            for (long limit : limits) for (int density : new int[]{1, 4, 17}) {
                long[] counts = new long[n];
                for (int i = 0; i < n; i++)
                    if (random.nextInt(density) == 0) counts[i] = random.nextLong() & limit;
                int stop = encoder.encode(counts, 5, 4);
                assertArrayEquals("length=" + n + " limit=" + limit, counts,
                        Codec.decode(encoder.code, encoder.buffer, 5, stop, n));
                int stop8 = (Integer) encode8.invoke(other, counts, 5, 4);
                assertEquals(encoder.code, code8.getInt(other));
                assertArrayEquals(counts, (long[]) decode8.invoke(null, code8.getInt(other),
                        buffer8.get(other), 5, stop8, n));
            }
        }
        assertThrows(IOException.class, () -> encoder.encode(new long[]{-1}, 0, 0));
        assertThrows(IOException.class, () -> encoder.encode(new long[]{0x100000000L}, 0, 0));
    }

    @Test public void decoderRejectsMalformedRawAndGroupedPayloads() throws Exception {
        assertArrayEquals(new long[]{255, 65535}, Codec.decode(2,
                new byte[]{(byte) 255, 0, (byte) 255, (byte) 255}, 0, 4, 2));
        assertThrows(IOException.class, () -> Codec.decode(0, new byte[1], 0, 1, 1));
        assertThrows(IOException.class, () -> Codec.decode(2, new byte[1], 0, 1, 1));
        assertThrows(IOException.class, () -> Codec.decode(3, new byte[0], 0, 0, 1));
        assertThrows(IOException.class, () -> Codec.decode(64, new byte[0], 0, 0, 1));
        for (byte[] bytes : new byte[][] {
                {1}, {1, (byte) 0x80}, {(byte) 128}, {(byte) 129},
                {(byte) 130, 0, 0}, {(byte) 129, (byte) 0xc0},
                {(byte) 129, (byte) 0xc0, 1, 0, 0, 0}, {0, 0}
        }) assertThrows(Arrays.toString(bytes), IOException.class,
                () -> Codec.decode(64, bytes, 0, bytes.length, 1));
    }

    @Test public void strictJsonRejectsDamagedPartialSurrogatePairsWithExactReasons() throws Exception {
        String rawMin = new String(new char[]{0xd800, 0xdc00});
        String rawMax = new String(new char[]{0xdbff, 0xdfff});
        assertStrictJsonValid("{\"edges\":[\"\\uD7FF\",\"\\uD800\\uDC00\",\"\\uDBFF\\uDFFF\",\"\\uE000\"],"
                + "\"raw\":\"" + rawMin + "\"}");
        assertStrictJsonValid("{\"rawMax\":\"" + rawMax + "\"}");
        String[][] cases = {
            {"\\uD800" + (char) 0xdc00, "\\uD800\\uDC00", "invalid JSON: bad surrogate pair"},
            {(char) 0xd800 + "\\uDC00", "\\uD800\\uDC00", "invalid JSON: bad surrogate pair"},
            {"" + (char) 0xd800 + (char) 0xd800, rawMin, "invalid JSON: bad surrogate pair"},
            {"\\uD800X", "\\uD800\\uDC00", "invalid JSON: bad surrogate pair"},
            {"\\uD800\\uD800", "\\uDBFF\\uDFFF", "invalid JSON: bad surrogate pair"},
            {"\\uD800\\uE001", "\\uDBFF\\uDFFF", "invalid JSON: bad surrogate pair"},
            {"\\uDFFF", "\\uDBFF\\uDFFF", "invalid JSON: lone low surrogate"},
            {"\\uD800\\u12", "\\uD800\\uDC00", "invalid JSON: bad hex digit"}
        };
        String prefix = "{\"before\":\"\\uD7FF\",\"value\":\"";
        String suffix = "\",\"after\":\"\\uE000\"}";
        for (String[] c : cases) {
            assertStrictJsonInvalid(prefix + c[0] + suffix, c[2]);
            assertStrictJsonValid(prefix + c[1] + suffix);
        }
        assertStrictJsonInvalid("{\"before\":\"\\uD7FF\",\"value\":\"\\uD800\\u12",
                "invalid JSON: bad surrogate pair");
    }

    @Test public void strictJsonRejectsTruncatedLiteralsWithExactReasonsAndAcceptsNeighbors() throws Exception {
        String prefix = "{\"before\":null,\"value\":";
        String suffix = ",\"after\":false}";
        assertStrictJsonValid(prefix + "[true,false,null,0,-0,0.0,0e-0,0E+0]" + suffix);
        String[][] words = {
            {"t", "true"}, {"tr", "true"},
            {"f", "false"}, {"fa", "false"}, {"fal", "false"},
            {"n", "null"}, {"nu", "null"}
        };
        for (String[] c : words) {
            assertStrictJsonInvalid(prefix + c[0] + suffix, "invalid JSON: bad literal");
            assertStrictJsonValid(prefix + c[1] + suffix);
            assertStrictJsonInvalid("{\"before\":null,\"value\":" + c[0], "invalid JSON: bad literal");
        }
        String[][] numbers = {
            {"0.", "0.0"}, {"0e", "0e0"}, {"0e-", "0e-0"},
            {"-0.", "-0.0"}, {"0E+", "0E+0"}, {"0.0e", "0.0e0"}
        };
        for (String[] c : numbers) {
            assertStrictJsonInvalid(prefix + c[0] + suffix, "invalid JSON: bad number");
            assertStrictJsonValid(prefix + c[1] + suffix);
        }
    }

    @Test public void strictJsonRejectsMalformedNestedArraysWithExactReasonsAndAcceptsNeighbors() throws Exception {
        assertStrictJsonValid("{\"empty\":[[],[[]]],\"mixed\":[{\"b\":[1,[2,[3]]]},"
                + "[true,false,null,[0,-0,0.0e+0]]],\"after\":[]}");
        String[][] cases = {
            {"{\"a\":[[1],]}", "{\"a\":[[1]]}", "invalid JSON: unexpected token"},
            {"{\"a\":[[1,,2]]}", "{\"a\":[[1,2]]}", "invalid JSON: unexpected token"},
            {"{\"a\":[,[1]]}", "{\"a\":[[1]]}", "invalid JSON: unexpected token"},
            {"{\"a\":[[1] [2]]}", "{\"a\":[[1],[2]]}", "invalid JSON: expected , or ]"},
            {"{\"a\":[[1]}", "{\"a\":[[1]]}", "invalid JSON: expected , or ]"},
            {"{\"a\":[{\"b\":[1,2]}}", "{\"a\":[{\"b\":[1,2]}]}", "invalid JSON: expected , or ]"},
            {"{\"a\":[[1]]]}}", "{\"a\":[[1]]}", "invalid JSON: expected , or }"},
            {"{\"a\":[[", "{\"a\":[[]]}", "invalid JSON: unterminated"},
            {"{\"a\":[[1],[2]]", "{\"a\":[[1],[2]]}", "invalid JSON: unexpected end"},
            {"{\"a\":[[1]]}]", "{\"a\":[[1]]}", "invalid JSON: trailing content"}
        };
        for (String[] c : cases) {
            assertStrictJsonInvalid(c[0], c[2]);
            assertStrictJsonValid(c[1]);
        }
    }
}
