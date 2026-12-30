package aswf;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.ReadableByteChannel;
import java.nio.channels.WritableByteChannel;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.CRC32;
import org.json.JSONException;
import org.json.JSONObject;

import static org.junit.Assert.*;

public class CodecGapTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    private static Method method(Class<?> type, String name, Class<?>... args) throws Exception {
        Method result = type.getDeclaredMethod(name, args);
        result.setAccessible(true);
        return result;
    }

    private static Object invoke(Method method, Object target, Object... args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException error) {
            throw error.getCause();
        }
    }

    private File liveFile(String name) throws Exception {
        File file = new File(tmp.getRoot(), name);
        try (AswfWriter.WriterSession writer = AswfWriter.createLive(file.getPath(), 2)) {
            writer.write(new long[]{1, 2}, 1000000);
            writer.complete();
        }
        return file;
    }

    // Enumerate physical encodings independently of the reader's arithmetic shortcut.
    private static BitSet sparseSizes(int channels, int pending) {
        BitSet sizes = new BitSet();
        for (int entries = 0; entries <= channels; entries++)
            for (int wide = 0; wide <= entries + pending; wide++)
                sizes.set(entries + 4 * wide);
        return sizes;
    }

    private static BitSet groupSizes(int channels, int pending) {
        BitSet sizes = new BitSet();
        for (int wide = 0; wide <= pending; wide++) sizes.set(pending + 4 * wide);
        for (int left = channels; left > 0; left -= 64) {
            int count = Math.min(64, left);
            BitSet payloads = sparseSizes(count, 0);
            for (int bits : new int[]{1, 2, 4, 8, 16, 32}) payloads.set((count * bits + 7) / 8);
            BitSet next = new BitSet();
            for (int n = sizes.nextSetBit(0); n >= 0; n = sizes.nextSetBit(n + 1))
                for (int p = payloads.nextSetBit(0); p >= 0; p = payloads.nextSetBit(p + 1))
                    next.set(n + 1 + p); // one descriptor per group
            sizes = next;
        }
        return sizes;
    }

    @Test public void directUtilityMethodsAndChannelAccessAreCovered() throws Throwable {
        new Codec();
        Method possible = method(Codec.Reader.class, "possibleFieldLength", int.class, int.class);
        Method sparse = method(Codec.Reader.class, "sparseLength", int.class, int.class, int.class);
        Method groupSuffix = method(Codec.Reader.class, "possibleGroupSuffix", int.class, int.class, int.class);
        for (int required : new int[]{0, 4, 20, 36}) {
            for (int bytes = -4; bytes <= 140; bytes++)
                assertEquals(bytes == required || bytes - required >= 4, invoke(possible, null, bytes, required));
        }
        for (int channels : new int[]{1, 2, 16, 63, 64, 65, 128, 129, 300}) {
            for (int pending : new int[]{0, 1, 2}) {
                BitSet groups = groupSizes(channels, pending);
                BitSet entries = sparseSizes(channels, pending);
                for (int bytes = -4; bytes <= 400; bytes++) {
                    String input = bytes + " bytes, " + channels + " channels, " + pending + " pending";
                    assertEquals(input, bytes >= 0 && groups.get(bytes),
                            invoke(groupSuffix, null, bytes, channels, pending));
                    assertEquals(input, bytes >= 0 && entries.get(bytes),
                            invoke(sparse, null, bytes, channels, pending));
                }
            }
        }
        assertTrue((Boolean) invoke(possible, null, 4, 4));
        assertFalse((Boolean) invoke(possible, null, 5, 4));
        assertTrue((Boolean) invoke(possible, null, 8, 4));
        assertFalse((Boolean) invoke(possible, null, 65536, 4));

        File raw = new File(tmp.getRoot(), "channel.bin");
        Files.write(raw.toPath(), new byte[]{1, 7, 42});
        try (FileChannel channel = FileChannel.open(raw.toPath(), StandardOpenOption.READ)) {
            Class<?> access = Class.forName(Codec.class.getName() + "$ChannelAccess");
            Constructor<?> constructor = access.getDeclaredConstructor(FileChannel.class);
            constructor.setAccessible(true);
            Object wrapped = constructor.newInstance(channel);
            Method close = access.getDeclaredMethod("close");
            close.setAccessible(true);
            close.invoke(wrapped);
            Method length = access.getDeclaredMethod("length");
            length.setAccessible(true);
            assertEquals(3L, length.invoke(wrapped));
        }

        // DocumentAccess keeps its own cursor and validates negative seeks.
        Class<?> documentAccess = Class.forName(Codec.class.getName() + "$DocumentAccess");
        Constructor<?> documentCtor = documentAccess.getDeclaredConstructor(AswfReader.Document.class);
        documentCtor.setAccessible(true);
        final int[] reads = {0};
        AswfReader.Document document = new AswfReader.Document() {
            @Override public long size() { return 5; }
            @Override public int read(long position, byte[] bytes, int offset, int count) {
                if (reads[0]++ == 0) return 0;
                bytes[offset] = (byte) position;
                return 1;
            }
        };
        Object access = documentCtor.newInstance(document);
        Method seek = documentAccess.getDeclaredMethod("seek", long.class);
        seek.setAccessible(true);
        Method pointer = documentAccess.getDeclaredMethod("getFilePointer");
        pointer.setAccessible(true);
        Method read = documentAccess.getDeclaredMethod("read", byte[].class, int.class, int.class);
        read.setAccessible(true);
        seek.invoke(access, 2L);
        assertEquals(2L, pointer.invoke(access));
        byte[] one = new byte[1];
        assertEquals(0, read.invoke(access, one, 0, 1));
        assertEquals(2L, pointer.invoke(access));
        assertEquals(1, read.invoke(access, one, 0, 1));
        assertEquals(3L, pointer.invoke(access));
        assertEquals(2, one[0]);
        try {
            seek.invoke(access, -1L);
            fail("negative document position accepted");
        } catch (InvocationTargetException expected) {
            assertTrue(expected.getCause() instanceof IOException);
        }
        Method documentClose = documentAccess.getDeclaredMethod("close");
        documentClose.setAccessible(true);
        documentClose.invoke(access);
    }

    @Test public void lowLevelIoAndCrcHelpersRejectOutOfBoundsValues() throws Throwable {
        File file = liveFile("io.aswf");
        try (Codec.Reader reader = new Codec.Reader(file.getPath())) {
            Field accessField = Codec.Reader.class.getDeclaredField("file");
            accessField.setAccessible(true);
            Object access = accessField.get(reader);
            Class<?> accessType = accessField.getType();
            Method readBytes = method(Codec.class, "readBytes", accessType, int.class);
            Method crc = method(Codec.class, "crc", accessType, long.class, long.class);
            long length = file.length();
            assertTrue(length > 40);
            byte[] four = (byte[]) invoke(readBytes, null, access, 4);
            assertEquals(4, four.length);
            IOException negative = assertThrows(IOException.class, () -> invoke(readBytes, null, access, -1));
            assertTrue(negative.getMessage().contains("negative"));
            assertThrows(IOException.class, () -> invoke(crc, null, access, -1L, 1L));
            assertThrows(IOException.class, () -> invoke(crc, null, access, 0L, -1L));
            assertThrows(IOException.class, () -> invoke(crc, null, access, 0L, length + 1));
            CRC32 expected = new CRC32();
            expected.update(Files.readAllBytes(file.toPath()), 0, 4);
            assertEquals(expected.getValue(), ((CRC32) invoke(crc, null, access, 0L, 4L)).getValue());
        }
    }

    @Test public void strictJsonHelperEdgeCasesDoNotEscape() throws Throwable {
        Method jsonString = method(Codec.class, "jsonString", String.class, int.class, StringBuilder.class);
        Method jsonScalar = method(Codec.class, "jsonScalar", String.class, int.class);
        Method objectView = method(Codec.class, "objectView", String.class);
        Method parseObject = method(Codec.class, "parseObject", byte[].class);

        String[][] validStrings = {
                {"\"\"", ""}, {"\"plain\"", "plain"},
                {"\"\\\"\\\\\\/\\b\\f\\n\\r\\t\"", "\"\\/\b\f\n\r\t"},
                {"\"\\u0041\\u00ef\\uD83D\\uDE00\"", "\u0041\u00ef\uD83D\uDE00"},
                {"\"a\uD83D\uDE00b\"", "a\uD83D\uDE00b"}
        };
        for (String[] valid : validStrings) {
            String text = valid[0];
            StringBuilder key = new StringBuilder();
            int end = (Integer) invoke(jsonString, null, text, 0, key);
            assertEquals(text.length(), end);
            assertEquals(valid[1], key.toString());
        }
        String[] badStrings = {
                "", "x", "\"", "\"abc", "\"\\\"", "\"\\q\"", "\"\\u\"", "\"\\u12",
                "\"\\u12xz\"", "\"\\uD800\"", "\"\\uD800\\u0041\"", "\"\\uDC00\"",
                "\"\uD800\"", "\"\uDC00\"", "\"a\uD800x\"", "\"a\uDC00\""
        };
        for (String text : badStrings) {
            try {
                invoke(jsonString, null, text, 0, null);
                fail("accepted " + text);
            } catch (IOException expected) {
                // expected
            }
        }

        String[] validNumbers = {"0", "-0", "1", "123", "-123", "1.5", "0.0", "1e3", "1E+3", "1e-3", "-2.5E+10"};
        for (String number : validNumbers) assertEquals(number.length(), (int) invoke(jsonScalar, null, number, 0));
        String[] badNumbers = {"", "-", "-x", "1.", "1e", "1e+", "x", "t", "tru", "fals", "nul"};
        for (String value : badNumbers) {
            try {
                invoke(jsonScalar, null, value, 0);
                fail("accepted number " + value);
            } catch (IOException expected) {
                // expected
            }
        }
        assertEquals(4, (int) invoke(jsonScalar, null, "true", 0));
        assertEquals(5, (int) invoke(jsonScalar, null, "false", 0));
        assertEquals(4, (int) invoke(jsonScalar, null, "null", 0));

        assertNotNull(invoke(objectView, null, "{\"a\":1}"));
        for (String bad : new String[]{"[]", "{}", "null", "{\"a\":1} x", "{\"a\":1"}) {
            try {
                invoke(objectView, null, bad);
                fail("accepted view " + bad);
            } catch (IOException | JSONException expected) {
                // expected
            }
        }

        assertNotNull(invoke(parseObject, null, "{\"a\":1}".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        assertNotNull(invoke(parseObject, null,
                "{\"a\":1e9999,\"b\":[-1e9999]}".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        for (String bad : new String[]{"{}", "[]", "{\"a\":1}x", "{\"a\":"}) {
            try {
                invoke(parseObject, null, bad.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                fail("accepted object " + bad);
            } catch (IOException | JSONException expected) {
                // expected
            }
        }
    }

    @Test public void metadataPreservesParserFailureWhenThereIsNoOverflowToAdapt() throws Throwable {
        Method parse = method(Codec.class, "parseObject", byte[].class);
        String json = "{\"title\":\"1e9999\",\"series\":[-1.25e2,0,42]}";
        Codec.checkStrictJson(json);
        byte[] source = json.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        JSONException failure = new JSONException("metadata rejected by platform JSON parser");
        try (org.mockito.MockedConstruction<org.json.JSONTokener> parsers =
                     org.mockito.Mockito.mockConstruction(org.json.JSONTokener.class, (tokenizer, context) -> {
                         assertEquals(json, context.arguments().get(0));
                         org.mockito.Mockito.when(tokenizer.nextValue()).thenThrow(failure);
                     })) {
            assertSame(failure, assertThrows(JSONException.class, () -> invoke(parse, null, source)));
            assertEquals("Finite numbers must not trigger a retry", 1, parsers.constructed().size());
        }
        org.json.JSONObject result = (org.json.JSONObject) invoke(parse, null, source);
        assertEquals("1e9999", result.getString("title"));
        assertEquals(-125.0, result.getJSONArray("series").getDouble(0), 0.0);
    }

    @Test public void decodeRejectsUnknownCodesAndExercisesSparseGroups() throws Throwable {
        assertThrows(IOException.class, () -> Codec.decode(0, new byte[0], 0, 0, 0));
        assertArrayEquals(new long[]{0}, Codec.decode(0, new byte[1], 0, 0, 1));
        assertThrows(IOException.class, () -> Codec.decode(0, new byte[1], 0, 1, 1));
        assertThrows(IOException.class, () -> Codec.decode(1, new byte[1], 0, 1, 2));
        assertThrows(IOException.class, () -> Codec.decode(2, new byte[1], 0, 1, 1));
        assertThrows(IOException.class, () -> Codec.decode(4, new byte[1], 0, 1, 1));
        for (int code : new int[]{3, 5, 8, 16, 32, 63, 65, 127, 255})
            assertThrows("code " + code, IOException.class, () -> Codec.decode(code, new byte[0], 0, 0, 1));
        assertArrayEquals(new long[]{0, 0, 0}, Codec.decode(0, new byte[]{0}, 0, 0, 3));

        Method buffered = method(Codec.class, "decode", int.class, byte[].class, int.class, int.class,
                int.class, Codec.CountBuffer.class);
        Codec.CountBuffer buffer = new Codec.CountBuffer();
        // One full 64-channel group with every bit descriptor family, then a partial group.
        for (int descriptor : new int[]{0, 1, 2, 4, 8, 16, 32}) {
            // A 32-bit group plus its descriptor exceeds 4*n for 64 channels.
            // A second, empty group keeps the whole payload within the wire limit.
            int n = descriptor == 32 ? 128 : 64;
            byte[] payload = new byte[1 + 8 * descriptor + (n == 128 ? 1 : 0)];
            payload[0] = (byte) descriptor;
            long[] expected = new long[n];
            if (descriptor != 0) {
                payload[1] = 1;
                payload[8 * descriptor] = (byte) 0x80;
                expected[0] = 1;
                expected[63] = 1L << (descriptor - 1);
            }
            assertArrayEquals(expected, (long[]) invoke(buffered, null, 64, payload, 0,
                    payload.length, n, buffer));
        }
        // Partial groups and sparse entries.
        byte[] partial = {2, (byte) 0x55, 0x03};
        long[] values = (long[]) invoke(buffered, null, 64, partial, 0, partial.length, 5, buffer);
        assertArrayEquals(new long[]{1, 1, 1, 1, 3}, values);
        // Nonzero padding must not create an out-of-range channel or poison the next scan.
        byte[] padded = {2, 0x55, 0x07};
        assertEquals("nonzero G64 padding", assertThrows(IOException.class,
                () -> invoke(buffered, null, 64, padded, 0, padded.length, 5, buffer)).getMessage());
        assertArrayEquals(new long[]{1, 1, 1, 1, 3}, (long[]) invoke(buffered, null,
                64, partial, 0, partial.length, 5, buffer));

        long[] sparseValid = (long[]) invoke(buffered, null, 64, new byte[]{(byte) 129, 3}, 0, 2, 64, buffer);
        assertEquals(1, sparseValid[3]);
        long[] sparseWide = (long[]) invoke(buffered, null, 64,
                new byte[]{(byte) 129, (byte) (3 | 0xc0), 4, 0, 0, 0}, 0, 6, 64, buffer);
        assertEquals(4, sparseWide[3]);
        assertArrayEquals(new long[5], (long[]) invoke(buffered, null, 0, new byte[0], 0, 0, 5, buffer));
        assertThrows(IOException.class, () -> invoke(buffered, null, 64, new byte[]{2}, 0, 1, 65, buffer));
        assertThrows(IOException.class, () -> invoke(buffered, null, 64, new byte[]{1}, 0, 1, 64, buffer));
        assertThrows(IOException.class, () -> invoke(buffered, null, 64, new byte[]{(byte) 129, 0, 0, 0, 0}, 0, 5, 1, buffer));
        assertThrows(IOException.class, () -> invoke(buffered, null, 64, new byte[]{(byte) 128}, 0, 1, 1, buffer));
        byte[] sparse = {(byte) 129, 3, 0, 0, 0, 0};
        assertThrows(IOException.class, () -> invoke(buffered, null, 64, sparse, 0, sparse.length, 64, buffer));
    }

    @Test public void partialRowValidatorsHandleCraftedTails() throws Throwable {
        File file = liveFile("partial.aswf");
        try (Codec.Reader reader = new Codec.Reader(file.getPath())) {
            Field stateField = Codec.Reader.class.getDeclaredField("recoveredState");
            stateField.setAccessible(true);
            stateField.set(reader, new WriterState());
            Method groups = method(Codec.Reader.class, "checkPartialGroups", byte[].class, int.class, int.class);
            Method fields = method(Codec.Reader.class, "checkPartialFields", byte[].class, int.class, int.class,
                    boolean.class, int.class);
            Method inlineChannels = method(Codec.Reader.class, "partialInlineChannels", byte[].class, int.class,
                    int.class, int.class);
            Method inlineGrid = method(Codec.Reader.class, "checkPartialInlineGrid", int.class, int.class,
                    int.class, int.class, int.class);
            Method groupedFields = method(Codec.Reader.class, "possibleGroupedFields", int.class, int.class,
                    int.class, int.class, int.class);
            Method partialRow = method(Codec.Reader.class, "checkPartialRow", long.class, long.class,
                    boolean.class);
            Random random = new Random(4107);

            // Deterministic boundary cases first.
            assertThrows(IOException.class, () -> invoke(groups, reader, new byte[44], 0, 128));
            for (int channels : new int[]{0, 1, 2, 3, 16, 63, 64, 65, 128, 129, 256}) {
                for (int payload = 0; payload <= 64; payload += 7) {
                    for (int extra = 0; extra < 3; extra++) {
                        byte[] tail = new byte[44 + payload + extra];
                        random.nextBytes(tail);
                        try {
                            invoke(groups, reader, tail, payload, channels);
                        } catch (IOException expected) {
                            // expected for crafted groups
                        }
                    }
                }
            }
            for (int i = 0; i < 4000; i++) {
                byte[] tail = new byte[random.nextInt(80)];
                random.nextBytes(tail);
                boolean segment = random.nextBoolean();
                int channels = new int[]{0, 1, 2, 16, 64, 65, 65536}[random.nextInt(7)];
                try {
                    invoke(fields, reader, tail, 0, tail.length, segment, channels);
                } catch (IOException | JSONException expected) {
                    // expected for crafted partial fields
                }
            }
            // Inline grid header and raw/grouped payload prefixes.
            for (int i = 0; i < 4000; i++) {
                byte[] tail = new byte[44 + random.nextInt(80)];
                random.nextBytes(tail);
                int tag = random.nextInt(Math.max(1, tail.length - 8));
                int payloadEnd = 44 + random.nextInt(Math.max(1, tail.length - 43));
                try {
                    invoke(inlineChannels, null, tail, payloadEnd, tag, tail.length - tag);
                } catch (IOException expected) {
                    // expected for crafted inline grids
                }
            }
            for (int code : new int[]{0, 1, 2, 4, 64, 3}) {
                for (int low : new int[]{-1, 0, 5, 255}) {
                    for (int exact : new int[]{-1, 5, 44, 1000}) {
                        for (int total : new int[]{-10, 0, 9, 43, 44, 48, 80, 120, 65535, 65536}) {
                            try {
                                invoke(inlineGrid, null, total, code, low, exact, 0);
                            } catch (IOException expected) {
                                // expected for crafted grid sizes
                            }
                        }
                    }
                }
            }
            for (int channels : new int[]{1, 2, 64, 65}) {
                BitSet sizes = groupSizes(channels, 0);
                for (int exact : new int[]{-1, 0, 4, 200}) {
                    for (int total : new int[]{-1, 0, 4, 5, 20, 80, 300, 65535, 65536}) {
                        for (int low : new int[]{-1, 0, 4, 255}) {
                            boolean possible = false;
                            for (int bytes = 1; bytes < 4 * channels; bytes++) {
                                int tlv = total - bytes;
                                if (!sizes.get(bytes) || bytes <= (channels + 63) / 64) continue;
                                if (tlv != 4 && (tlv < 8 || tlv > 65535)) continue;
                                if (exact >= 0 ? tlv == exact : low < 0 || (tlv & 255) == low) {
                                    possible = true;
                                    break;
                                }
                            }
                            assertEquals(possible, invoke(groupedFields, reader, total, channels, low, exact, 4));
                        }
                    }
                }
            }
            // With two channels eight bytes cannot be one group. Four TLV bytes
            // leave an impossible 4-byte payload, five leave a valid 3-byte payload.
            assertEquals(true, invoke(groupedFields, reader, 8, 2, -1, -1, 0));
            assertEquals(false, invoke(groupedFields, reader, 8, 2, 4, -1, 0));
            assertEquals(true, invoke(groupedFields, reader, 8, 2, 5, -1, 0));
            JSONObject saved = reader.h.metadata;
            reader.h.metadata = new JSONObject().put("source", "native")
                    .put("fields", new JSONObject().put("16384", "temperature"));
            byte[] declared = new byte[46];
            declared[45] = 0x40;
            invoke(fields, reader, declared, 44, 56, false, 2);
            byte[] undeclared = declared.clone();
            undeclared[44] = 1;
            assertEquals("invalid partial TLV tag", assertThrows(IOException.class,
                    () -> invoke(fields, reader, undeclared, 44, 56, false, 2)).getMessage());
            byte[] conflicting = new byte[58];
            conflicting[44] = 4;
            conflicting[46] = 8;
            conflicting[56] = 10;
            conflicting[57] = (byte) 0x80;
            assertEquals("invalid partial TLV tag", assertThrows(IOException.class,
                    () -> invoke(fields, reader, conflicting, 44, 70, false, 65536)).getMessage());
            reader.h.metadata = saved;
            // Four field bytes and one sparse count in a full group.
            assertEquals(true, invoke(groupedFields, reader, 6, 64, 4, 4, 4));
            assertEquals(false, invoke(groupedFields, reader, 6, 64, 5, -1, 4));
            assertThrows(IOException.class, () -> invoke(partialRow, reader, 0L, 400000L, false));
            // The file header at offset zero cannot stand in for the row header.
            assertThrows(IOException.class, () -> invoke(partialRow, reader, 0L, 40L, false));
            // Exercise partial-field parsing for native declarations, ASWF6, and odd minor/mask combinations.
            org.json.JSONObject nativeMeta = new org.json.JSONObject(reader.h.metadata.toString());
            org.json.JSONObject legacyMeta = new org.json.JSONObject()
                    .put("kind", "export").put("source", "aswf6")
                    .put("fields", new org.json.JSONObject().put("16384", "org.example.humidity.v1"));
            org.json.JSONObject declaredMeta = new org.json.JSONObject()
                    .put("kind", "export").put("source", "native")
                    .put("fields", new org.json.JSONObject().put("16384", "org.example.humidity.v1"));
            for (int variant = 0; variant < 6; variant++) {
                reader.h.metadata = variant < 2 ? nativeMeta : variant < 4 ? legacyMeta : declaredMeta;
                reader.h.minor = new int[]{0, 1, 4, 4, 2, 4}[variant];
                reader.h.mask = new int[]{0, 1, 15, 31, 1, 15}[variant];
                for (int i = 0; i < 500; i++) {
                    byte[] tail = new byte[random.nextInt(90)];
                    random.nextBytes(tail);
                    boolean segment = random.nextBoolean();
                    int channels = new int[]{0, 1, 2, 16, 64, 65, 65536}[random.nextInt(7)];
                    try {
                        invoke(fields, reader, tail, 0, tail.length, segment, channels);
                    } catch (IOException | JSONException expected) {
                        // expected for crafted partial fields
                    }
                }
            }
            // Deterministic partial rows with each special tag and truncated lengths.
            byte[] tlv = new byte[120];
            for (int length = 0; length <= 60; length += 3) {
                for (int tag : new int[]{0, 1, 4, 0x800a, 9, 0x8009, 6, 8, 16384 | 0x8000}) {
                    java.util.Arrays.fill(tlv, (byte) 0);
                    tlv[0] = (byte) tag;
                    tlv[1] = (byte) (tag >>> 8);
                    tlv[2] = (byte) length;
                    tlv[3] = 0;
                    for (int channels : new int[]{0, 1, 65536}) {
                        try {
                            invoke(fields, reader, tlv, 0, Math.min(tlv.length, 4 + length), false, channels);
                        } catch (IOException | JSONException expected) {
                            // expected for crafted partial fields
                        }
                    }
                }
            }
        }
    }

    private static class TestChannel extends FileChannel {
        private final FileChannel out;
        private int zeroWrites;
        TestChannel(FileChannel out) { this.out = out; }
        TestChannel(FileChannel out, int zeroWrites) { this.out = out; this.zeroWrites = zeroWrites; }
        @Override public int write(ByteBuffer data) throws IOException {
            if (zeroWrites > 0) { zeroWrites--; return 0; }
            return out.write(data);
        }
        @Override public long position() throws IOException { return out.position(); }
        @Override public FileChannel position(long p) throws IOException { out.position(p); return this; }
        @Override public FileChannel truncate(long n) throws IOException { out.truncate(n); return this; }
        @Override public void force(boolean metadata) throws IOException { out.force(metadata); }
        @Override protected void implCloseChannel() throws IOException { out.close(); }
        @Override public long size() throws IOException { return out.size(); }
        @Override public int read(ByteBuffer b) throws IOException { return out.read(b); }
        @Override public int read(ByteBuffer b, long p) throws IOException { return out.read(b, p); }
        @Override public int write(ByteBuffer b, long p) throws IOException { return out.write(b, p); }
        @Override public long read(ByteBuffer[] b, int i, int n) { throw new AssertionError(); }
        @Override public long write(ByteBuffer[] b, int i, int n) { throw new AssertionError(); }
        @Override public long transferTo(long p, long n, WritableByteChannel c) { throw new AssertionError(); }
        @Override public long transferFrom(ReadableByteChannel c, long p, long n) { throw new AssertionError(); }
        @Override public MappedByteBuffer map(MapMode m, long p, long n) { throw new AssertionError(); }
        @Override public FileLock lock(long p, long n, boolean shared) { throw new AssertionError(); }
        @Override public FileLock tryLock(long p, long n, boolean shared) { throw new AssertionError(); }
    }

    @Test public void writerHelpersAndReaderEntryPointsCoverDefensiveBranches() throws Throwable {
        Method encodeFields = method(AswfWriter.class, "encodeFields", Map.class);
        Method same = method(AswfWriter.class, "same", double[].class, double[].class);
        Method writeFully = method(AswfWriter.WriterSession.class, "writeFully", FileChannel.class, ByteBuffer.class);
        Method u16 = method(AswfWriter.class, "u16", byte[].class, int.class);

        try {
            invoke(encodeFields, null, (Object) null);
            fail("null field map accepted");
        } catch (IllegalArgumentException expected) {
            // expected
        }
        assertEquals(0, ((byte[]) invoke(encodeFields, null, new LinkedHashMap<Integer, byte[]>())).length);
        Map<Integer, byte[]> fields = new LinkedHashMap<>();
        fields.put(20, new byte[]{1, 2});
        fields.put(2, new byte[]{3});
        byte[] encoded = (byte[]) invoke(encodeFields, null, fields);
        assertEquals(4 + 1 + 4 + 2, encoded.length);
        assertArrayEquals(new byte[]{2, 0, 1, 0, 3, 20, 0, 2, 0, 1, 2}, encoded);
        for (Object bad : new Object[]{badField(-1, new byte[1]), badField(65536, new byte[1]),
                badMap(1, new byte[]{1}, 0x8001, new byte[]{2}),
                badField(1, null), badField(1, new byte[65536])}) {
            try {
                invoke(encodeFields, null, bad);
                fail("invalid fields accepted: " + bad);
            } catch (IOException expected) {
                // expected
            }
        }

        assertTrue((Boolean) invoke(same, null, null, null));
        assertFalse((Boolean) invoke(same, null, new double[1], null));
        assertFalse((Boolean) invoke(same, null, null, new double[1]));
        assertFalse((Boolean) invoke(same, null, new double[1], new double[2]));
        assertTrue((Boolean) invoke(same, null, new double[]{0d, -0d}, new double[]{-0d, 0d}));
        assertFalse((Boolean) invoke(same, null, new double[]{1}, new double[]{2}));
        assertTrue((Boolean) invoke(same, null, new double[]{Double.NaN}, new double[]{Double.NaN}));

        assertEquals(0x1234, (int) invoke(u16, null, new byte[]{0x34, 0x12, 0}, 0));
        File channelFile = new File(tmp.getRoot(), "write-progress.bin");
        try (FileChannel real = new RandomAccessFile(channelFile, "rw").getChannel()) {
            invoke(writeFully, null, real, ByteBuffer.allocate(0));
            invoke(writeFully, null, real, ByteBuffer.wrap(new byte[]{1, 2, 3}));
            assertEquals(3, channelFile.length());
            try {
                invoke(writeFully, null, new TestChannel(real, 1), ByteBuffer.wrap(new byte[]{4}));
                fail("zero progress accepted");
            } catch (IOException expected) {
                // expected
            }
        }

        String meta = "{\"kind\":\"export\",\"source\":\"native\"}";
        File none = new File(tmp.getRoot(), "base0.aswf");
        File u32 = new File(tmp.getRoot(), "base1.aswf");
        File f64 = new File(tmp.getRoot(), "base2.aswf");
        try (AswfWriter.WriterSession ignored = AswfWriter.openRawHeader(
                none.getPath(), meta, 2, 1, 1, 0, null)) { ignored.complete(); }
        try (AswfWriter.WriterSession ignored = AswfWriter.openRawHeader(
                u32.getPath(), meta, 2, 1, 1, 1, new double[]{1, 2})) { ignored.complete(); }
        try (AswfWriter.WriterSession ignored = AswfWriter.openRawHeader(
                f64.getPath(), meta, 2, 1, 1, 2, new double[]{1.5, 2.5})) { ignored.complete(); }
        try (AswfReader reader = AswfReader.open(none.getPath())) {
            assertEquals(0, reader.baselineType());
            assertNull(reader.baseline());
        }
        try (AswfReader reader = AswfReader.open(u32.getPath())) {
            assertEquals(1, reader.baselineType());
            assertArrayEquals(new double[]{1, 2}, reader.baseline(), 0);
        }
        try (AswfReader reader = AswfReader.open(f64.getPath())) {
            assertEquals(2, reader.baselineType());
            assertArrayEquals(new double[]{1.5, 2.5}, reader.baseline(), 0);
        }

        // Keep the same file position, but write a complete closed export.
        File closed = new File(tmp.getRoot(), "closed.aswf");
        try (AswfWriter.WriterSession writer = AswfWriter.open(closed.getPath(), 2)) {
            writer.write(new long[]{1, 2}, 1000000);
            writer.complete();
        }
        byte[] closedBytes = Files.readAllBytes(closed.toPath());
        AtomicBoolean released = new AtomicBoolean();
        AswfReader.Document good = new AswfReader.Document() {
            @Override public long size() { return closedBytes.length; }
            @Override public int read(long position, byte[] bytes, int offset, int count) {
                int n = (int) Math.min(count, closedBytes.length - position);
                System.arraycopy(closedBytes, (int) position, bytes, offset, n);
                return n;
            }
        };
        try (AswfReader reader = AswfReader.openDocument(good, () -> released.set(true), false, false)) {
            assertEquals(1, reader.rowCount());
        }
        assertTrue(released.get());
        IOException io = assertThrows(IOException.class, () -> AswfReader.openDocument(
                new AswfReader.Document() {
                    @Override public long size() throws IOException { throw new IOException("broken"); }
                    @Override public int read(long position, byte[] bytes, int offset, int count) throws IOException {
                        throw new IOException("broken");
                    }
                }, () -> { throw new IOException("close failed"); }, false, false));
        assertEquals("broken", io.getMessage());
        assertEquals(1, io.getSuppressed().length);
        assertEquals("close failed", io.getSuppressed()[0].getMessage());
        released.set(false);
        IOException noInfo = assertThrows(IOException.class, () -> AswfReader.openDocument(
                new AswfReader.Document() {
                    @Override public long size() throws IOException { throw new IOException("broken"); }
                    @Override public int read(long position, byte[] bytes, int offset, int count) throws IOException {
                        throw new IOException("broken");
                    }
                }, () -> released.set(true), false, false));
        assertEquals("broken", noInfo.getMessage());
        assertTrue(released.get());
        assertNotNull(AswfReader.readMetadata(new ByteArrayInputStream(closedBytes)));
        assertThrows(IOException.class, () -> AswfReader.readMetadata(new ByteArrayInputStream(new byte[10])));
    }

    private static Map<Integer, byte[]> badField(int tag, byte[] value) {
        Map<Integer, byte[]> map = new LinkedHashMap<>();
        map.put(tag, value);
        return map;
    }

    private static Map<Integer, byte[]> badMap(int firstTag, byte[] first, int secondTag, byte[] second) {
        Map<Integer, byte[]> map = new LinkedHashMap<>();
        map.put(firstTag, first);
        map.put(secondTag, second);
        return map;
    }

    @Test public void brokenDocumentResumeKeepsCallerChannelsAndLastPublishedRow() throws Exception {
        File file = liveFile("borrowed-resume.aswf");
        try (FileChannel input = FileChannel.open(file.toPath(), StandardOpenOption.READ);
             FileChannel output = FileChannel.open(file.toPath(), StandardOpenOption.WRITE)) {
            TestChannel failing = new TestChannel(output) {
                @Override public int write(ByteBuffer data) throws IOException {
                    if (data.get(data.position()) == 'R') {
                        // Only the first byte of the next row reaches the document.
                        super.write(ByteBuffer.wrap(new byte[]{data.get()}));
                        throw new IOException("interrupted row");
                    }
                    return super.write(data);
                }
            };
            long start;
            try (AswfWriter.WriterSession writer = AswfWriter.resumeDocument(input, failing)) {
                start = output.position();
                assertEquals("interrupted row", assertThrows(IOException.class,
                        () -> writer.write(new long[]{9, 8}, 1000000)).getMessage());
                assertEquals(1, writer.rowCount());
                assertEquals(1, writer.confirmedRowCount());
                assertThrows(IOException.class, writer::complete);
            }
            assertEquals(start + 1, output.size());
            assertThrows(IOException.class, () -> AswfWriter.resumeDocument(input, failing));
            assertTrue(input.isOpen());
            assertTrue(output.isOpen());
            assertTrue(failing.isOpen());
            assertEquals(start + 1, output.size());
        }
        try (AswfWriter.WriterSession recovery = AswfWriter.recover(file.getPath())) {
            assertEquals(1, recovery.rowCount());
            recovery.complete();
        }
        try (AswfReader reader = AswfReader.open(file.getPath())) {
            assertEquals(1, reader.rowCount());
            assertArrayEquals(new long[]{1, 2}, reader.readRow(0).counts);
        }
    }

    @Test public void rejectImpossibleDocumentAndIndexLengthsBeforeReadingRows() throws Exception {
        byte[] live = Files.readAllBytes(liveFile("too-large.aswf").toPath());
        int[] releases = {0};
        AswfReader.Document huge = new AswfReader.Document() {
            @Override public long size() { return 1L << 62; }
            @Override public int read(long position, byte[] dest, int offset, int count) {
                int start = Math.toIntExact(position);
                System.arraycopy(live, start, dest, offset, count);
                return count;
            }
        };
        assertEquals("newest live checkpoint exceeds file bounds", assertThrows(IOException.class,
                () -> AswfReader.openDocument(huge, () -> releases[0]++, true, false)).getMessage());
        assertEquals(1, releases[0]);

        File export = new File(tmp.getRoot(), "too-many-rows.aswf");
        try (AswfWriter.WriterSession writer = AswfWriter.open(export.getPath(), 2)) {
            writer.write(new long[]{1, 2}, 1000000);
            writer.complete();
        }
        byte[] raw = Files.readAllBytes(export.toPath());
        int footer = raw.length - 40;
        ByteBuffer b = ByteBuffer.wrap(raw).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        // A consistent table length and footer CRC cannot fit two rows in one row's space.
        b.putLong(footer + 8, 2L);
        b.putLong(footer + 16, footer - 16L);
        CRC32 crc = new CRC32();
        crc.update(raw, footer - 16, 16);
        b.putInt(footer + 24, (int) crc.getValue());
        crc.reset();
        crc.update(raw, footer, 36);
        b.putInt(footer + 36, (int) crc.getValue());
        Files.write(export.toPath(), raw);
        assertEquals("invalid footer or index size", assertThrows(IOException.class,
                () -> AswfReader.open(export.getPath())).getMessage());
        assertArrayEquals(raw, Files.readAllBytes(export.toPath()));
    }

    @Test public void pendingCheckpointAtBlockBoundaryKeepsEveryRowThroughRepair() throws Exception {
        File file = new File(tmp.getRoot(), "pending-block.aswf");
        try (AswfWriter.WriterSession writer = AswfWriter.createAppendOnly(file.getPath(), 2)) {
            for (int i = 0; i < 256; i++) writer.write(new long[]{i, 1}, i + 1);
            assertEquals(256, writer.confirmedRowCount());
        }
        try (RandomAccessFile raf = new RandomAccessFile(file, "rw")) {
            raf.seek(raf.length() - 48);
            assertEquals('C', raf.read());
            raf.setLength(raf.length() - 48);
        }
        try (AswfReader reader = AswfReader.openLive(file.getPath())) {
            assertFalse(reader.isComplete());
            assertFalse(reader.ambiguousTail());
            assertTrue(reader.needsCheckpoint());
            assertEquals(0, reader.confirmedRowCount());
            assertEquals(256, reader.rowCount());
            assertArrayEquals(new long[]{255, 1}, reader.readRow(255).counts);
        }
        try (AswfWriter.WriterSession writer = AswfWriter.recover(file.getPath())) {
            writer.complete();
        }
        try (AswfReader reader = AswfReader.open(file.getPath())) {
            assertEquals(256, reader.confirmedRowCount());
            assertFalse(reader.needsCheckpoint());
            java.util.List<Spectrum> rows = reader.readAll();
            assertEquals(256, rows.size());
            for (int i = 0; i < rows.size(); i++) {
                assertArrayEquals(new long[]{i, 1}, rows.get(i).counts);
                assertEquals(i + 1, rows.get(i).durationUs);
            }
        }
    }

    @Test public void accountingAllowsExistingSensorAtLimitButRejectsANewName() throws Throwable {
        Method account = method(Codec.Reader.class, "account", WriterState.class, Codec.Row.class, boolean.class);
        WriterState state = new WriterState();
        for (int i = 0; i < 65536; i++) state.units.put("sensor" + i, "K");
        state.checkBudget();
        Codec.Row row = new Codec.Row();
        row.telemetry = new JSONObject("{\"sensor65535\":{\"value\":280,\"unit\":\"K\"}}");
        invoke(account, null, state, row, false);
        assertEquals(65536, state.units.size());
        assertTrue(state.contains(0, 0));
        row.index = row.sequence = 1;
        row.telemetry = new JSONObject("{\"sensor65536\":{\"value\":281,\"unit\":\"K\"}}");
        assertEquals("live sensor-name limit exceeded", assertThrows(IOException.class,
                () -> invoke(account, null, state, row, false)).getMessage());
    }

    @Test public void shortSnapshotBaseKeepsFullStateAndRejectsTruncatedLastBlock() throws Exception {
        File file = new File(tmp.getRoot(), "small-base.aswf");
        try (AswfWriter.WriterSession writer = AswfWriter.openRawHeader(file.getPath(),
                "{\"kind\":\"export\",\"source\":\"native\"}", 2, 4, 15, 0, null)) {
            for (int i = 0; i < 513; i++) {
                int session = i < 256 ? 1 : 2;
                writer.write(Spectrum.of(10000L * i, 100, session, i, 0, new long[]{i, 1},
                        null, java.util.Collections.emptyMap()));
            }
            writer.complete();
        }
        byte[] raw = Files.readAllBytes(file.toPath());
        ByteBuffer b = ByteBuffer.wrap(raw).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        int slots = 32 + b.getInt(8);
        int slot = b.getLong(slots + 8) > b.getLong(slots + 56) ? slots : slots + 48;
        int block = Math.toIntExact(b.getLong(slot + 32));
        int prior = Math.toIntExact(b.getLong(block + 12));
        assertEquals(76, b.getInt(prior + 36));
        // A 12-byte common region cannot offset the 20-byte delta overhead.
        assertEquals('S', b.get(block + 32));
        assertEquals(88, b.getInt(block + 36));
        try (AswfReader reader = AswfReader.open(file.getPath())) {
            assertEquals(513, reader.readAll().size());
            assertArrayEquals(new long[]{512, 1}, reader.readRow(512).counts);
        }
        for (int remaining : new int[]{7, 88 + 47}) {
            int end = block + 32 + remaining;
            byte[] broken = Arrays.copyOf(raw, end);
            ByteBuffer damaged = ByteBuffer.wrap(broken).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            damaged.putInt(slot + 4, 0);
            damaged.putLong(slot + 24, end);
            CRC32 crc = new CRC32();
            crc.update(broken, slot, 44);
            damaged.putInt(slot + 44, (int) crc.getValue());
            Files.write(file.toPath(), broken);
            assertEquals(remaining == 7 ? "short block state" : "short live row header",
                    assertThrows(IOException.class, () -> AswfWriter.recover(file.getPath())).getMessage());
            assertArrayEquals(broken, Files.readAllBytes(file.toPath()));
        }
    }

    @Test public void changedDeltaBaseCannotRedirectNextBlockOrPublishAnotherRow() throws Exception {
        File file = new File(tmp.getRoot(), "redirected-base.aswf");
        try (AswfWriter.WriterSession writer = AswfWriter.openRawHeader(file.getPath(),
                "{\"kind\":\"export\",\"source\":\"native\"}", 2, 4, 15, 0, null)) {
            for (int i = 0; i < 768; i++) {
                writer.write(Spectrum.of(i * 10000L, 100, i + 1, 0, 0, new long[]{i, 1},
                        null, java.util.Collections.emptyMap()));
            }
            byte[] original = Files.readAllBytes(file.toPath());
            ByteBuffer b = ByteBuffer.wrap(original).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            int slots = 32 + b.getInt(8);
            int slot = b.getLong(slots + 8) > b.getLong(slots + 56) ? slots : slots + 48;
            int block = Math.toIntExact(b.getLong(slot + 32));
            int image = block + 32;
            assertEquals('D', b.get(image));
            int length = b.getInt(image + 4);
            Spectrum next = Spectrum.of(7680000, 100, 769, 0, 0, new long[]{768, 1},
                    null, java.util.Collections.emptyMap());
            try (RandomAccessFile other = new RandomAccessFile(file, "rw")) {
                for (int ref : new int[]{block, block + 1}) {
                    byte[] changed = original.clone();
                    ByteBuffer damaged = ByteBuffer.wrap(changed).order(java.nio.ByteOrder.LITTLE_ENDIAN);
                    damaged.putLong(image + 60, ref);
                    CRC32 crc = new CRC32();
                    crc.update(changed, image, length - 4);
                    damaged.putInt(image + length - 4, (int) crc.getValue());
                    other.seek(image);
                    other.write(changed, image, length);
                    assertEquals(ref == block ? "chained state reference" : "invalid base address",
                            assertThrows(IOException.class, () -> writer.write(next)).getMessage());
                    assertEquals(768, writer.rowCount());
                    assertEquals(768, writer.confirmedRowCount());
                    assertArrayEquals(changed, Files.readAllBytes(file.toPath()));
                }
                other.seek(image);
                other.write(original, image, length);
            }
            writer.write(next);
            writer.complete();
        }
        try (AswfReader reader = AswfReader.open(file.getPath())) {
            assertEquals(769, reader.readAll().size());
            assertArrayEquals(new long[]{768, 1}, reader.readRow(768).counts);
        }
        // The encoded delta still fits the limit, but reattaching 21 base bytes
        // in place of the 20-byte delta overhead would exceed it by one byte.
        byte[] valid = Files.readAllBytes(file.toPath());
        ByteBuffer data = ByteBuffer.wrap(valid).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        int slots = 32 + data.getInt(8);
        int slot = data.getLong(slots + 8) > data.getLong(slots + 56) ? slots : slots + 48;
        int image = Math.toIntExact(data.getLong(slot + 32)) + 32;
        assertEquals('D', data.get(image));
        int end = image + WriterState.MAX_BYTES;
        byte[] expanded = Arrays.copyOf(valid, end);
        ByteBuffer bad = ByteBuffer.wrap(expanded).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        bad.putInt(image + 4, WriterState.MAX_BYTES);
        bad.putInt(image + 68, 21).putInt(image + 72, 0);
        bad.putInt(slot + 4, 0).putLong(slot + 24, end);
        CRC32 crc = new CRC32();
        crc.update(expanded, image, WriterState.MAX_BYTES - 4);
        bad.putInt(end - 4, (int) crc.getValue());
        crc.reset();
        crc.update(expanded, slot, 44);
        bad.putInt(slot + 44, (int) crc.getValue());
        Files.write(file.toPath(), expanded);
        assertEquals("invalid snapshot spans", assertThrows(IOException.class,
                () -> AswfReader.openLive(file.getPath())).getMessage());
        assertEquals("invalid snapshot spans", assertThrows(IOException.class,
                () -> AswfWriter.recover(file.getPath())).getMessage());
        assertArrayEquals(expanded, Files.readAllBytes(file.toPath()));
    }

    @Test public void sameLengthReplacementCannotMoveTheFinalBlockOfAnOpenSlice() throws Exception {
        byte[][] versions = new byte[2][];
        int first = 0;
        byte[] empty = null;
        long[] lastBlock = new long[2];
        for (int version = 0; version < 2; version++) {
            File file = new File(tmp.getRoot(), "moved-block-" + version);
            try (AswfWriter.WriterSession writer = AswfWriter.openRawHeader(file.getPath(),
                    "{\"kind\":\"export\",\"source\":\"native\"}", 2, 4, 3, 0, null)) {
                if (version == 0) empty = Files.readAllBytes(file.toPath());
                for (int i = 0; i < 257; i++) {
                    int value = i == 255 + version ? 100000 : 1;
                    writer.write(new long[]{value, value}, 10000);
                }
                writer.complete();
            }
            versions[version] = Files.readAllBytes(file.toPath());
            ByteBuffer data = ByteBuffer.wrap(versions[version]).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            int slots = 32 + data.getInt(8);
            first = slots + 96;
            int slot = data.getLong(slots + 8) > data.getLong(slots + 56) ? slots : slots + 48;
            lastBlock[version] = data.getLong(slot + 32);
            try (AswfReader check = AswfReader.open(file.getPath())) {
                assertEquals(257, check.readAll().size());
                assertEquals(100000, check.readRow(255 + version).counts[0]);
            }
        }
        assertEquals(versions[0].length, versions[1].length);
        assertTrue(lastBlock[0] > lastBlock[1]);
        assertEquals(first, empty.length);
        for (boolean published : new boolean[]{true, false}) {
            if (!published) System.arraycopy(empty, 0, versions[0], 0, empty.length);
            final int start = first;
            class Replaced implements AswfReader.Document {
                boolean armed, changed;
                @Override public long size() { return versions[0].length; }
                @Override public int read(long position, byte[] dest, int offset, int count) {
                    // After following the original back-link, the provider switches to
                    // a valid file in which the wide row is on the other side of it.
                    if (armed && position == start) changed = true;
                    System.arraycopy(versions[changed ? 1 : 0], Math.toIntExact(position), dest, offset, count);
                    return count;
                }
            }
            Replaced doc = new Replaced();
            try (AswfReader reader = AswfReader.openDocument(doc, () -> {}, true, false)) {
                assertEquals(257, reader.rowCount());
                assertEquals(published ? 257 : 0, reader.confirmedRowCount());
                assertEquals(1, reader.readRow(256).counts[0]);
                doc.armed = true;
                int[] delivered = {0};
                IOException failure = assertThrows(IOException.class,
                        () -> reader.readSlice(0, 257, row -> delivered[0]++));
                assertTrue(doc.changed);
                assertEquals(published ? "checkpoint does not match row chain" : "live end mismatch",
                        failure.getMessage());
                assertEquals(256, delivered[0]);
            }
        }
    }

    @Test public void appendOnlyReaderRestoresCursorAfterOtherChannelUserSeeks() throws Exception {
        File file = new File(tmp.getRoot(), "shared-cursor.aswf");
        try (AswfWriter.WriterSession writer = AswfWriter.createAppendOnly(file.getPath(), 2)) {
            writer.write(new long[]{11, 12}, 1000);
            writer.complete();
        }
        byte[] original = Files.readAllBytes(file.toPath());
        int rows = 32 + ByteBuffer.wrap(original).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(8) + 96;
        AtomicBoolean moved = new AtomicBoolean();
        try (FileChannel input = FileChannel.open(file.toPath(), StandardOpenOption.READ);
             FileChannel output = FileChannel.open(file.toPath(), StandardOpenOption.WRITE)) {
            TestChannel shared = new TestChannel(input) {
                @Override public int read(ByteBuffer b) throws IOException {
                    int n = super.read(b);
                    if (input.position() == rows && moved.compareAndSet(false, true)) input.position(0);
                    return n;
                }
            };
            try (AswfWriter.WriterSession writer = AswfWriter.resumeDocument(shared, output)) {
                assertTrue(moved.get());
                assertEquals(1, writer.rowCount());
                writer.complete();
            }
        }
        assertArrayEquals(original, Files.readAllBytes(file.toPath()));
    }

    @Test public void publisherReplacingClosedStateWithRowCannotLeaveSnapshotComplete() throws Exception {
        File file = new File(tmp.getRoot(), "reopened-state.aswf");
        try (AswfWriter.WriterSession writer = AswfWriter.openRawHeader(file.getPath(),
                "{\"kind\":\"export\",\"source\":\"native\"}", 2, 4, 7, 0, null)) {
            writer.write(new long[]{1, 2}, 10000);
            writer.complete();
        }
        byte[] before = Files.readAllBytes(file.toPath());
        ByteBuffer b = ByteBuffer.wrap(before).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        int slots = 32 + b.getInt(8);
        int slot = b.getLong(slots + 8) > b.getLong(slots + 56) ? slots : slots + 48;
        int state = Math.toIntExact(b.getLong(slot + 24));
        assertEquals('S', before[state]);
        try (AswfWriter.WriterSession writer = AswfWriter.resume(file.getPath())) {
            writer.write(new long[]{3, 4}, 20000);
            writer.complete();
        }
        byte[] after = Files.readAllBytes(file.toPath());
        assertEquals('R', after[state]);
        AswfReader.Document growing = new AswfReader.Document() {
            boolean replaced;
            @Override public long size() { return before.length; }
            @Override public int read(long position, byte[] dest, int offset, int count) {
                if (position == state && count == 4) replaced = true;
                System.arraycopy(replaced ? after : before, Math.toIntExact(position), dest, offset, count);
                return count;
            }
        };
        try (AswfReader reader = AswfReader.openDocument(growing, () -> {}, true, false)) {
            assertFalse(reader.isComplete());
            assertEquals(1, reader.confirmedRowCount());
            assertEquals(2, reader.rowCount());
            assertArrayEquals(new long[]{3, 4}, reader.readRow(1).counts);
        }
    }

    @Test public void unstableClosedStateLengthMustNotBecomeAnInterruptedOpenCheckpoint() throws Exception {
        File file = liveFile("changed-trailer.aswf");
        byte[] bytes = Files.readAllBytes(file.toPath());
        ByteBuffer b = ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        int slots = 32 + b.getInt(8);
        int slot = b.getLong(slots + 8) > b.getLong(slots + 56) ? slots : slots + 48;
        int trailer = Math.toIntExact(b.getLong(slot + 24));
        assertEquals('S', bytes[trailer]);
        int[] releases = {0};
        AswfReader.Document unstable = new AswfReader.Document() {
            @Override public long size() { return bytes.length; }
            @Override public int read(long position, byte[] dest, int offset, int count) {
                System.arraycopy(bytes, Math.toIntExact(position), dest, offset, count);
                // The provider returns a different length on the final confirmation.
                if (position == trailer + 4 && count == 4) dest[offset] ^= 1;
                return count;
            }
        };
        assertEquals("live recording changed during open", assertThrows(IOException.class,
                () -> AswfReader.openDocument(unstable, () -> releases[0]++, false, false)).getMessage());
        assertEquals(1, releases[0]);
        try (AswfReader reader = AswfReader.openDocument(unstable, () -> releases[0]++, true, true)) {
            assertFalse(reader.isComplete());
            assertEquals(1, reader.confirmedRowCount());
            assertEquals(bytes.length - trailer, reader.incompleteTailBytes());
            assertEquals("unrecognized interrupted STA" + Codec.MAJOR + " trailer",
                    assertThrows(IOException.class, reader::validateRecoveryTail).getMessage());
        }
        assertEquals(2, releases[0]);
        try (AswfReader stable = AswfReader.open(file.getPath())) {
            assertTrue(stable.isComplete());
            assertArrayEquals(new long[]{1, 2}, stable.readRow(0).counts);
        }
    }

    @Test public void initialGenerationCanRepairInterruptedFirstClose() throws Exception {
        for (int mask : new int[]{7, 15}) {
            File file = new File(tmp.getRoot(), "initial-" + mask + ".aswf");
            try (AswfWriter.WriterSession writer = AswfWriter.openRawHeader(file.getPath(),
                    "{\"kind\":\"export\",\"source\":\"native\"}", 2, 4, mask, 0, null)) {
                writer.complete();
            }
            byte[] raw = Files.readAllBytes(file.toPath());
            ByteBuffer b = ByteBuffer.wrap(raw).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            int slots = 32 + b.getInt(8);
            assertEquals(0, b.getLong(slots + 8));
            assertEquals(1, b.getLong(slots + 56));
            Arrays.fill(raw, slots + 48, slots + 96, (byte) 0);
            Files.write(file.toPath(), Arrays.copyOf(raw, slots + 96 + 18));
            try (AswfWriter.WriterSession writer = AswfWriter.recover(file.getPath())) {
                assertEquals(0, writer.rowCount());
                assertEquals(18, writer.incompleteTailBytes());
                writer.complete();
            }
            try (AswfReader reader = AswfReader.open(file.getPath())) {
                assertTrue(reader.isComplete());
                assertTrue(reader.readAll().isEmpty());
            }
        }
    }

    @Test public void indexedFilesCannotResumeEvenWithRecentMinorVersions() throws Exception {
        for (int minor : new int[]{1, 2, 4}) {
            for (int mask : new int[]{0, 1}) {
                File file = new File(tmp.getRoot(), "index-" + minor + "-" + mask + ".aswf");
                try (AswfWriter.WriterSession writer = AswfWriter.openRawHeader(file.getPath(),
                        "{\"kind\":\"export\",\"source\":\"native\"}", 2, minor, mask, 0, null)) {
                    writer.write(new long[]{11, 12}, 1000000);
                    writer.complete();
                }
                byte[] original = Files.readAllBytes(file.toPath());
                assertEquals("not a live ASWF file",
                        assertThrows(IOException.class, () -> AswfWriter.resume(file.getPath())).getMessage());
                assertEquals("not a supported live ASWF file",
                        assertThrows(IOException.class, () -> AswfWriter.recover(file.getPath())).getMessage());
                try (AswfReader reader = AswfReader.open(file.getPath())) {
                    assertTrue(reader.isComplete());
                    assertEquals(1, reader.rowCount());
                    assertArrayEquals(new long[]{11, 12}, reader.readRow(0).counts);
                }
                assertArrayEquals(original, Files.readAllBytes(file.toPath()));
            }
        }
    }

    @Test public void writerReaderFailureAndRecoveryTailBranches() throws Throwable {
        JSONObject metadata = new JSONObject("{\"kind\":\"export\",\"source\":\"native\"}");
        String root = tmp.getRoot().toPath().toAbsolutePath().getRoot().toString();
        assertEquals("parent directory does not exist",
                assertThrows(IOException.class, () -> AswfWriter.open(root, 2)).getMessage());
        File nonempty = new File(tmp.getRoot(), "nonempty.bin");
        Files.write(nonempty.toPath(), new byte[]{1, 2, 3});
        try (FileChannel input = FileChannel.open(nonempty.toPath(), StandardOpenOption.READ);
             FileChannel output = FileChannel.open(nonempty.toPath(), StandardOpenOption.WRITE)) {
            assertThrows(IOException.class, () -> AswfWriter.createDocument(input, output, metadata, 2, null));
        }
        File positioned = new File(tmp.getRoot(), "positioned.bin");
        assertTrue(positioned.createNewFile());
        try (FileChannel input = FileChannel.open(positioned.toPath(), StandardOpenOption.READ);
             FileChannel output = FileChannel.open(nonempty.toPath(), StandardOpenOption.WRITE)) {
            assertThrows(IOException.class, () -> AswfWriter.createDocument(input, output, metadata, 2, null));
            assertTrue(input.isOpen() && output.isOpen());
            assertEquals(0, output.position());
            assertArrayEquals(new byte[]{1, 2, 3}, Files.readAllBytes(nonempty.toPath()));
        }
        try (FileChannel input = FileChannel.open(positioned.toPath(), StandardOpenOption.READ);
             FileChannel output = FileChannel.open(positioned.toPath(), StandardOpenOption.WRITE)) {
            output.position(1);
            assertThrows(IOException.class, () -> AswfWriter.createDocument(input, output, metadata, 2, null));
        }
        assertThrows(IOException.class, () -> AswfWriter.openRawHeader(
                new File(tmp.getRoot(), "missing-folder/out.aswf").getPath(),
                metadata.toString(), 2, 1, 1, 0, null));

        File incompleteLive = new File(tmp.getRoot(), "resume-incomplete.aswf");
        try (AswfWriter.WriterSession writer = AswfWriter.createLive(incompleteLive.getPath(), 2)) {
            writer.write(new long[]{1, 2}, 1000);
        }
        assertThrows(IOException.class, () -> AswfWriter.resume(incompleteLive.getPath()));

        File metaFile = liveFile("metadata-error.aswf");
        try (AswfReader reader = AswfReader.open(metaFile.getPath())) {
            Field readerField = AswfReader.class.getDeclaredField("reader");
            readerField.setAccessible(true);
            Codec.Reader inner = (Codec.Reader) readerField.get(reader);
            inner.h.metadata = new JSONObject() {
                @Override public String toString() { return "{"; }
            };
            assertThrows(IllegalStateException.class, reader::metadata);
        }

        File export = new File(tmp.getRoot(), "export-tail.aswf");
        try (AswfWriter.WriterSession writer = AswfWriter.open(export.getPath(), 2)) {
            writer.write(new long[]{1, 2}, 1000);
            writer.complete();
        }
        try (Codec.Reader reader = new Codec.Reader(export.getPath())) {
            reader.validateRecoveryTail();
        }
        File append = new File(tmp.getRoot(), "append-tail.aswf");
        try (AswfWriter.WriterSession writer = AswfWriter.createAppendOnly(append.getPath(), 2)) {
            writer.write(new long[]{1, 2}, 1000);
            writer.complete();
        }
        try (Codec.Reader reader = new Codec.Reader(append.getPath(), true)) {
            reader.validateRecoveryTail();
        }
        File closedLive = liveFile("closed-live-tail.aswf");
        try (Codec.Reader reader = new Codec.Reader(closedLive.getPath(), true)) {
            reader.validateRecoveryTail();
        }
        for (int mask : new int[]{7, 15}) {
            File partial = new File(tmp.getRoot(), "partial-tail-" + mask + ".aswf");
            try (AswfWriter.WriterSession writer = AswfWriter.openRawHeader(
                    partial.getPath(), metadata.toString(), 2, 4, mask, 0, null)) {
                writer.write(new long[]{7, 8}, 1000);
            }
            try (RandomAccessFile raf = new RandomAccessFile(partial, "rw")) {
                raf.setLength(Math.max(0, raf.length() - 5));
            }
            try (Codec.Reader reader = new Codec.Reader(partial.getPath(), true)) {
                reader.validateRecoveryTail();
            }
        }
        // Validation of an append-only snapshot with a damaged tail and explicit fast resume.
        File appendIncomplete = new File(tmp.getRoot(), "append-incomplete.aswf");
        try (AswfWriter.WriterSession writer = AswfWriter.createAppendOnly(appendIncomplete.getPath(), 2)) {
            writer.write(new long[]{1, 2}, 1000);
        }
        try (RandomAccessFile raf = new RandomAccessFile(appendIncomplete, "rw")) {
            raf.setLength(Math.max(0, raf.length() - 4));
        }
        try (Codec.Reader reader = new Codec.Reader(appendIncomplete.getPath(), true)) {
            reader.validateRecoveryTail();
            assertThrows(IOException.class, reader::validateFastResumeTail);
        }
    }

    @Test public void writerStateDecodeCoversLastIdentityAndLimitBranches() throws Throwable {
        WriterState empty = new WriterState();
        byte[] header = empty.encode(33, 4, 0, 128, 0);
        for (int offset : new int[]{44, 48}) {
            byte[] changed = header.clone();
            ByteBuffer.wrap(changed).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(offset, 1);
            reCrc(changed);
            assertThrows(IOException.class, () -> WriterState.decode(changed, 33, 4, 0, 128, 0));
        }
        for (int count : new int[]{0, 1}) {
            final int rows = count;
            final byte[] intervals = header.clone();
            ByteBuffer.wrap(intervals).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(52, 1);
            reCrc(intervals);
            assertThrows(IOException.class, () -> WriterState.decode(intervals, 33, 4, rows, 128, 0));
            final byte[] units = header.clone();
            ByteBuffer.wrap(units).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(56, 1);
            reCrc(units);
            assertThrows(IOException.class, () -> WriterState.decode(units, 33, 4, rows, 128, 0));
        }
        WriterState one = new WriterState();
        one.add(7, 3);
        byte[] valid = one.encode(33, 4, 1, 128, 0);
        WriterState decoded = WriterState.decode(valid, 33, 4, 1, 128, 0);
        assertTrue(decoded.contains(7, 3));
        byte[] missing = valid.clone();
        ByteBuffer.wrap(missing).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(44, 9);
        reCrc(missing);
        assertThrows(IOException.class, () -> WriterState.decode(missing, 33, 4, 1, 128, 0));
        byte[] wrongSequence = valid.clone();
        ByteBuffer.wrap(wrongSequence).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(48, 9);
        reCrc(wrongSequence);
        assertThrows(IOException.class, () -> WriterState.decode(wrongSequence, 33, 4, 1, 128, 0));
        // Invalid UTF-8 sensor bytes and oversized unit names are rejected before publication.
        assertThrows(IOException.class, () -> WriterState.unitBytes(
                new LinkedHashMap<String, String>() {{ put("", "x"); }}));
        java.util.Map<String, String> invalidUtf8 = new LinkedHashMap<>();
        invalidUtf8.put("\uD800", "x");
        assertThrows(IOException.class, () -> WriterState.unitBytes(invalidUtf8));
        java.util.Map<String, String> oversized = new LinkedHashMap<>();
        oversized.put(new String(new char[65537]).replace('\0', 'x'), "m");
        assertThrows(IOException.class, () -> WriterState.unitBytes(oversized));
        java.util.Map<String, String> oversizedUnit = new LinkedHashMap<>();
        oversizedUnit.put("a", new String(new char[65537]).replace('\0', 'm'));
        assertThrows(IOException.class, () -> WriterState.unitBytes(oversizedUnit));
        assertEquals(10, WriterState.unitBytes(
                new LinkedHashMap<String, String>() {{ put("a", "m"); }}));
    }

    @Test public void evenMaskExportEnforcesBasicRowLimit() throws Exception {
        File file = new File(tmp.getRoot(), "basic-profile.aswf");
        try (AswfWriter.WriterSession writer = AswfWriter.openRawHeader(
                file.getPath(), "{\"kind\":\"export\",\"source\":\"native\"}", 2, 0, 0, 0, null)) {
            writer.write(new long[]{7, 9}, 1000);
            writer.complete();
        }
        try (AswfReader reader = AswfReader.open(file.getPath())) {
            assertEquals(0, reader.mask());
            assertEquals(1, reader.rowCount());
            assertArrayEquals(new long[]{7, 9}, reader.readRow(0).counts);
            assertEquals(1, reader.readAll().size());
        }

        byte[] bytes = Files.readAllBytes(file.toPath());
        ByteBuffer original = ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        int footer = bytes.length - 40;
        int index = Math.toIntExact(original.getLong(footer + 16));
        int padding = 100000;
        byte[] padded = new byte[bytes.length + padding];
        System.arraycopy(bytes, 0, padded, 0, index);
        System.arraycopy(bytes, index, padded, index + padding, bytes.length - index);
        int movedFooter = footer + padding;
        ByteBuffer damaged = ByteBuffer.wrap(padded).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        damaged.putLong(movedFooter + 16, index + (long) padding);
        CRC32 crc = new CRC32();
        crc.update(padded, movedFooter, 36);
        damaged.putInt(movedFooter + 36, (int) crc.getValue());
        Files.write(file.toPath(), padded);
        try (AswfReader reader = AswfReader.open(file.getPath())) {
            assertEquals("bad row offsets",
                    assertThrows(IOException.class, () -> reader.readRow(0)).getMessage());
        }
    }

    @Test public void strictJsonRejectsSignBeforeNonDigitInNumber() throws Exception {
        IOException error = assertThrows(IOException.class,
                () -> Codec.assignRecordId("{\"record_id\":-.5}"));
        assertEquals("invalid JSON: bad number", error.getMessage());
    }

    private static void reCrc(byte[] bytes) {
        CRC32 crc = new CRC32();
        crc.update(bytes, 0, bytes.length - 4);
        ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                .putInt(bytes.length - 4, (int) crc.getValue());
    }
}
