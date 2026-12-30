package aswf;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.CRC32;

import static org.junit.Assert.*;

/** Contracts for reading and publishing snapshots across checkpoint boundaries. */
public class CodecRecoveryBoundaryTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    private static void checkpointCrc(byte[] bytes, int slot) {
        CRC32 crc = new CRC32();
        crc.update(bytes, slot, 44);
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(slot + 44, (int) crc.getValue());
    }

    @Test public void recoveredAswf6RequiresBothLegacyFieldsAndRejectsDuplicateTelemetry() throws Exception {
        File file = new File(tmp.getRoot(), "legacy.aswf");
        org.json.JSONObject meta = new org.json.JSONObject().put("kind", "export").put("source", "aswf6")
                .put("recovered", true).put("recovery_reason", "truncated original");
        long[] counts = {3, 5};
        java.util.Map<Integer, byte[]> valid = new java.util.LinkedHashMap<>();
        valid.put(4, new byte[8]);
        valid.put(6, new byte[20]);
        try (AswfWriter.WriterSession writer = AswfWriter.createLive(file.getPath(), meta, 2, null)) {
            long length = file.length();
            for (int field : new int[]{4, 6, 1, 2, 3}) {
                java.util.Map<Integer, byte[]> bad = new java.util.LinkedHashMap<>(valid);
                if (field == 4 || field == 6) bad.remove(field);
                else bad.put(field, new byte[field == 1 ? 16 : 4]);
                Spectrum row = Spectrum.of(10000000L, 1000000, 1, 0, 0, counts, null, bad);
                assertEquals("invalid ASWF6 fields", assertThrows(IOException.class,
                        () -> writer.write(row)).getMessage());
                assertEquals(0, writer.rowCount());
                assertEquals(length, file.length());
            }
            writer.write(Spectrum.of(10000000L, 1000000, 1, 0, 0, counts, null, valid));
            writer.complete();
        }
        try (AswfReader reader = AswfReader.open(file.getPath())) {
            assertEquals("aswf6", reader.metadata().getString("source"));
            assertEquals(1, reader.readAll().size());
            Spectrum row = reader.readRow(0);
            assertArrayEquals(counts, row.counts);
            assertEquals(valid.keySet(), row.fields.keySet());
            for (int tag : valid.keySet()) assertArrayEquals(valid.get(tag), row.fields.get(tag));
        }
    }

    @Test public void checkpointHeadersAndBoundsAreValidatedEvenWithCorrectCrc() throws Exception {
        for (int mask : new int[]{3, 7, 15}) {
            File source = new File(tmp.getRoot(), "checkpoint-" + mask);
            try (AswfWriter.WriterSession ignored = AswfWriter.openRawHeader(source.getPath(),
                    "{\"kind\":\"export\",\"source\":\"native\"}", 2, 4, mask, 0, null)) { }
            byte[] valid = Files.readAllBytes(source.toPath());
            ByteBuffer original = ByteBuffer.wrap(valid).order(ByteOrder.LITTLE_ENDIAN);
            int slot = 32 + original.getInt(8);
            assertEquals('C', valid[slot]);
            for (String change : new String[]{"magic", "state", "header", "negativeGeneration",
                    "parity", "negativeCount", "tooManyRows", "earlyEnd", "lateEnd", "emptyBlock", "crc"}) {
                byte[] damaged = valid.clone();
                ByteBuffer b = ByteBuffer.wrap(damaged).order(ByteOrder.LITTLE_ENDIAN);
                switch (change) {
                    case "magic": damaged[slot] = 'X'; break;
                    case "state": b.putInt(slot + 4, 2); break;
                    case "header": b.putInt(slot + 40, b.getInt(slot + 40) ^ 1); break;
                    case "negativeGeneration": b.putLong(slot + 8, -2); break;
                    case "parity": b.putLong(slot + 8, 1); break;
                    case "negativeCount": b.putLong(slot + 16, -1); break;
                    case "tooManyRows": b.putLong(slot + 16, 1); break;
                    case "earlyEnd": b.putLong(slot + 24, valid.length - 1); break;
                    case "lateEnd": b.putLong(slot + 24, valid.length + 1); break;
                    case "emptyBlock": b.putLong(slot + 32, slot); break;
                    case "crc": break;
                }
                if (!change.equals("crc")) checkpointCrc(damaged, slot);
                else damaged[slot + 44] ^= 1;
                Files.write(source.toPath(), damaged);
                assertThrows(change + " mask=" + mask, IOException.class, () -> AswfReader.openLive(source.getPath()));
                assertThrows(change + " mask=" + mask, IOException.class, () -> AswfWriter.recover(source.getPath()));
                assertArrayEquals(damaged, Files.readAllBytes(source.toPath()));
            }
            byte[] emptyWithData = Arrays.copyOf(valid, valid.length + 1);
            ByteBuffer.wrap(emptyWithData).order(ByteOrder.LITTLE_ENDIAN).putLong(slot + 24, emptyWithData.length);
            checkpointCrc(emptyWithData, slot);
            Files.write(source.toPath(), emptyWithData);
            assertEquals("invalid empty live checkpoint",
                    assertThrows(IOException.class, () -> AswfReader.openLive(source.getPath())).getMessage());
            assertArrayEquals(emptyWithData, Files.readAllBytes(source.toPath()));
            // A torn old slot must not hide a valid newer publication.
            byte[] alternate = valid.clone();
            System.arraycopy(alternate, slot, alternate, slot + 48, 48);
            ByteBuffer.wrap(alternate).order(ByteOrder.LITTLE_ENDIAN).putLong(slot + 48 + 8, 1);
            checkpointCrc(alternate, slot + 48);
            alternate[slot + 44] ^= 1;
            Files.write(source.toPath(), alternate);
            try (AswfReader reader = AswfReader.openLive(source.getPath())) {
                assertEquals(1, reader.liveGeneration());
                assertEquals(0, reader.rowCount());
            }
        }
    }

    @Test public void publishedCheckpointCannotReferenceDamagedBlockOrWrongRowBoundary() throws Exception {
        for (int mask : new int[]{3, 7, 15}) {
            File source = new File(tmp.getRoot(), "block-" + mask);
            try (AswfWriter.WriterSession writer = AswfWriter.openRawHeader(source.getPath(),
                    "{\"kind\":\"export\",\"source\":\"native\"}", 2, 4, mask, 0, null)) {
                for (int i = 0; i < 512; i++) writer.write(new long[]{i, 1}, i + 1);
            }
            byte[] valid = Files.readAllBytes(source.toPath());
            ByteBuffer original = ByteBuffer.wrap(valid).order(ByteOrder.LITTLE_ENDIAN);
            int slots = 32 + original.getInt(8);
            int slot = original.getLong(slots + 8) > original.getLong(slots + 48 + 8) ? slots : slots + 48;
            int block = Math.toIntExact(original.getLong(slot + 32));
            assertEquals('B', valid[block]);
            for (String change : new String[]{"address", "end", "missingRow", "magic", "number", "previous", "skip", "blockCrc"}) {
                byte[] damaged = valid.clone();
                ByteBuffer b = ByteBuffer.wrap(damaged).order(ByteOrder.LITTLE_ENDIAN);
                boolean blockChanged = true;
                switch (change) {
                    case "address": b.putLong(slot + 32, block + 1); blockChanged = false; break;
                    case "missingRow": b.putLong(slot + 16, 511); blockChanged = false; break;
                    case "end": b.putLong(slot + 24, b.getLong(slot + 24) - 1); blockChanged = false; break;
                    case "magic": damaged[block] = 'X'; break;
                    case "number": b.putLong(block + 4, 9); break;
                    case "previous": b.putLong(block + 12, 0); break;
                    case "skip": b.putLong(block + 20, b.getLong(block + 12) + 1); break;
                    case "blockCrc": damaged[block + 28] ^= 1; break;
                }
                if (blockChanged && !change.equals("blockCrc")) {
                    CRC32 crc = new CRC32();
                    crc.update(damaged, block, 28);
                    b.putInt(block + 28, (int) crc.getValue());
                }
                checkpointCrc(damaged, slot);
                Files.write(source.toPath(), damaged);
                assertThrows(change + " mask=" + mask, IOException.class, () -> AswfReader.openLive(source.getPath()));
                assertThrows(change + " mask=" + mask, IOException.class, () -> AswfWriter.recover(source.getPath()));
                assertArrayEquals(damaged, Files.readAllBytes(source.toPath()));
            }
        }
    }

    @Test public void fastResumeRejectsCorruptEmbeddedStateWithoutChangingTheFile() throws Exception {
        File source = new File(tmp.getRoot(), "embedded-state");
        try (AswfWriter.WriterSession writer = AswfWriter.createLive(source.getPath(), 2)) {
            for (int i = 0; i < 257; i++) writer.write(new long[]{i, 1}, i + 1);
            writer.syncCheckpoint();
        }
        byte[] valid = Files.readAllBytes(source.toPath());
        ByteBuffer original = ByteBuffer.wrap(valid).order(ByteOrder.LITTLE_ENDIAN);
        int slots = 32 + original.getInt(8);
        int slot = original.getLong(slots + 8) > original.getLong(slots + 48 + 8) ? slots : slots + 48;
        int block = Math.toIntExact(original.getLong(slot + 32)), image = block + 32;
        assertEquals('S', valid[image]);
        int length = original.getInt(image + 4);
        for (String change : new String[]{"magic", "shortLength", "longLength", "crc", "generation"}) {
            byte[] damaged = valid.clone();
            ByteBuffer b = ByteBuffer.wrap(damaged).order(ByteOrder.LITTLE_ENDIAN);
            switch (change) {
                case "magic": damaged[image] = 'X'; break;
                case "shortLength": b.putInt(image + 4, 63); break;
                case "longLength": b.putInt(image + 4, Integer.MAX_VALUE); break;
                case "crc": damaged[image + length - 1] ^= 1; break;
                case "generation": b.putLong(image + 12, 99); break;
            }
            if (change.equals("magic") || change.equals("generation")) {
                CRC32 crc = new CRC32();
                crc.update(damaged, image, length - 4);
                b.putInt(image + length - 4, (int) crc.getValue());
            }
            Files.write(source.toPath(), damaged);
            assertThrows(change, IOException.class, () -> AswfReader.openLive(source.getPath()));
            assertThrows(change, IOException.class, () -> AswfWriter.recover(source.getPath()));
            assertArrayEquals(damaged, Files.readAllBytes(source.toPath()));
        }
    }

    @Test public void validChecksumsDoNotMakeNonFiniteBaselinesOrDamagedIndexesValid() throws Exception {
        File file = new File(tmp.getRoot(), "checksums");
        try (AswfWriter.WriterSession writer = AswfWriter.openRawHeader(file.getPath(),
                "{\"kind\":\"export\",\"source\":\"native\"}", 2, 4, 1, 2, new double[]{1, 2})) {
            writer.write(new long[]{1, 2}, 10);
            writer.write(new long[]{3, 4}, 20);
            writer.write(new long[]{5, 6}, 30);
            writer.complete();
        }
        byte[] valid = Files.readAllBytes(file.toPath());
        for (double bad : new double[]{Double.NaN, Double.POSITIVE_INFINITY, -1}) {
            byte[] data = valid.clone();
            ByteBuffer b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
            int metadataLength = b.getInt(8), base = 32 + metadataLength;
            b.putDouble(base, bad);
            CRC32 crc = new CRC32();
            crc.update(data, base, 16);
            b.putInt(24, (int) crc.getValue());
            crc.reset();
            crc.update(data, 0, 28);
            crc.update(data, 32, metadataLength);
            b.putInt(28, (int) crc.getValue());
            Files.write(file.toPath(), data);
            IOException error = assertThrows(IOException.class, () -> AswfReader.open(file.getPath()));
            assertEquals("bad baseline", error.getMessage());
        }
        byte[] damaged = valid.clone();
        ByteBuffer b = ByteBuffer.wrap(damaged).order(ByteOrder.LITTLE_ENDIAN);
        int index = Math.toIntExact(b.getLong(damaged.length - 40 + 16));
        damaged[index + 16] ^= 1;
        Files.write(file.toPath(), damaged);
        try (AswfReader reader = AswfReader.open(file.getPath())) {
            assertArrayEquals(new long[]{1, 2}, reader.readRow(0).counts);
            assertEquals("index CRC mismatch", assertThrows(IOException.class, reader::readAll).getMessage());
        }
    }

    @Test public void metadataRejectsEveryTruncatedPrefixAndOnlyReplacesTopLevelIdentity() throws Exception {
        String escaped = "\\\"\\\\\\/\\b\\f\\n\\r\\t\\u00Af\\uD83D\\uDE00";
        String original = "{\"\\u0072ecord_id\":[17,{\"record_id\":false}],"
                + "\"original\":{\"record_id\":\"kept\"},\"" + escaped + "\":\"" + escaped + "\","
                + "\"scales\":[-19.045e+23,2E-3,0.07,true,false,null,{},[]]}";
        Codec.checkStrictJson(original);
        for (int n = 0; n < original.length(); n++) {
            String prefix = original.substring(0, n);
            assertThrows("prefix length " + n, IOException.class, () -> Codec.assignRecordId(prefix));
        }
        String assigned = Codec.assignRecordId(original);
        Codec.checkStrictJson(assigned);
        org.json.JSONObject fields = new org.json.JSONObject(assigned);
        String id = fields.getString("record_id");
        assertTrue(id.matches("[0-9a-f]{32}"));
        assertEquals(original.replace("[17,{\"record_id\":false}]", "\"" + id + "\""), assigned);
        assertEquals("kept", fields.getJSONObject("original").getString("record_id"));
        assertEquals(1, new org.json.JSONObject(Codec.assignRecordId(" \n{ \t} ")).length());
        for (String invalid : new String[]{"\\ud800000000", "\\ud800\\x0000", "\\ud800\\uDFFF\\udFFF",
                "\\ud800\\udbff", "\\uD800\\uE000", "\\uD800\\u!fff", "\\uD800\\uGfff"}) {
            assertThrows(IOException.class, () -> Codec.assignRecordId("{\"name\":\"" + invalid + "\"}"));
        }
    }

    @Test public void metadataDepthCountsObjectAndArrayFramesAndResetsBetweenSiblings() throws Exception {
        for (boolean array : new boolean[]{true, false}) {
            String left = array ? "[" : "{\"k\":", right = array ? "]" : "}";
            String atLimit = "0";
            for (int i = 1; i < 16; i++) atLimit = left + atLimit + right;
            Codec.checkStrictJson("{\"x\":" + atLimit + ",\"y\":" + atLimit + "}");
            String deep = "{\"x\":" + left + atLimit + right + "}";
            assertEquals("invalid JSON: depth", assertThrows(IOException.class,
                    () -> Codec.checkStrictJson(deep)).getMessage());
        }
    }

    @Test public void metadataRejectsBrokenEncodingWrongSourceAndDamagedTrailer() throws Exception {
        byte[] bad = {'{', '"', (byte) 0xc3, '(', '"', ':', '0', '}'};
        assertEquals("invalid UTF-8", assertThrows(IOException.class,
                () -> Codec.loadMetadata(new Codec.Header(), 2, bad)).getMessage());
        for (String[] pair : new String[][]{
                {"{}", "expected a non-empty JSON object"},
                {"{\"kind\":\"unknown\",\"source\":\"native\"}", "invalid kind/source"},
                {"{\"kind\":\"export\",\"source\":\"foreign\"}", "invalid kind/source"},
                {"{\"kind\":\"export\",\"source\":\"aswf6\",\"aswt_hex\":5}", "invalid ASWT hex"},
                {"{\"kind\":\"export\",\"source\":\"aswf6\",\"aswt_hex\":\"00\"}", "invalid ASWT hex"}}) {
            assertEquals(pair[1], assertThrows(IOException.class, () -> Codec.loadMetadata(
                    new Codec.Header(), 2, pair[0].getBytes(java.nio.charset.StandardCharsets.UTF_8))).getMessage());
        }
        String id = Codec.assignRecordId("{\"record_id\":null,\"original\":{\"record_id\":\"old\"}}");
        assertTrue(id, id.matches("\\{\"record_id\":\"[0-9a-f]{32}\",\"original\":\\{\"record_id\":\"old\"}}"));
        for (String invalid : new String[]{"\\u00gg", "\\ud800\\udc0x"})
            assertEquals("invalid JSON: bad hex digit", assertThrows(IOException.class,
                    () -> Codec.assignRecordId("{\"record_" + invalid + "\":0}")).getMessage());
    }

    @Test public void appendOnlyReaderRejectsChangesToEitherInitialCheckpointWithoutRepairingInput() throws Exception {
        File file = new File(tmp.getRoot(), "initial-checkpoints.aswf");
        try (AswfWriter.WriterSession writer = AswfWriter.createAppendOnly(file.getPath(), 2)) {
            writer.write(new long[]{1, 2}, 1000);
            writer.complete();
        }
        int start;
        try (Codec.Reader reader = new Codec.Reader(file.getPath())) {
            assertTrue(reader.complete);
            assertEquals(1, reader.rowCount);
            start = Math.toIntExact(reader.h.startRows);
        }
        byte[] valid = Files.readAllBytes(file.toPath());
        for (int position : new int[]{start - 96, start - 49, start - 48, start - 1}) {
            byte[] damaged = valid.clone();
            damaged[position] ^= 1;
            Files.write(file.toPath(), damaged);
            assertEquals("unexpected recording bytes at " + position, assertThrows(IOException.class,
                    () -> new Codec.Reader(file.getPath())).getMessage());
            assertThrows(IOException.class, () -> AswfWriter.recover(file.getPath()));
            assertArrayEquals(damaged, Files.readAllBytes(file.toPath()));
        }
    }

    private static void rejectPayload(String reason, int code, int channels, int... values) {
        byte[] payload = new byte[values.length];
        for (int i = 0; i < values.length; i++) payload[i] = (byte) values[i];
        IOException failure = assertThrows(IOException.class,
                () -> Codec.decode(code, payload, 0, payload.length, channels));
        assertEquals(reason, failure.getMessage());
    }

    @Test public void groupedDecoderAcceptsEveryWireWidthAndRejectsBrokenGroups() throws Exception {
        for (int width : new int[]{1, 2, 4, 8, 16, 32}) {
            long[] expected = new long[width == 32 ? 65 : 3];
            expected[0] = 1;
            expected[1] = width == 1 ? 0 : 2;
            expected[2] = width == 1 ? 1 : 3;
            int packedChannels = width == 32 ? 64 : 3;
            byte[] data = new byte[1 + (packedChannels * width + 7) / 8 + (width == 32 ? 1 : 0)];
            data[0] = (byte) width;
            for (int i = 0; i < expected.length; i++) {
                for (int bit = 0; bit < width; bit++) {
                    if ((expected[i] & (1L << bit)) != 0) {
                        int position = i * width + bit;
                        data[1 + position / 8] |= (byte) (1 << (position % 8));
                    }
                }
            }
            assertArrayEquals(expected, Codec.decode(64, data, 0, data.length, expected.length));
            assertThrows(IOException.class, () -> Codec.decode(64, data, 0, data.length - 1, expected.length));
            if (width < 8) {
                byte[] padding = data.clone();
                padding[padding.length - 1] |= (byte) 0x80;
                assertThrows(IOException.class, () -> Codec.decode(64, padding, 0, padding.length, 3));
            }
        }
        // Use enough channels for each malformed sparse entry to pass the overall size guard.
        rejectPayload("bad spectrum dimensions", 0, 0);
        rejectPayload("bad spectrum dimensions", 64, 1, 0, 0, 0, 0, 0);
        rejectPayload("code 0 must be empty", 0, 1, 0);
        for (int width : new int[]{1, 2, 4}) rejectPayload("raw spectrum length mismatch", width, 2, 0);
        rejectPayload("unknown spectrum code 3", 3, 1);
        rejectPayload("missing G64 group", 64, 65, 0);
        rejectPayload("invalid G64 descriptor", 64, 4, 128);
        rejectPayload("invalid G64 descriptor", 64, 4, 133);
        rejectPayload("short G64 sparse group", 64, 4, 130, 0);
        rejectPayload("invalid G64 sparse index", 64, 4, 129, 4);
        rejectPayload("short G64 u32", 64, 4, 129, 192, 4, 0, 0);
        for (int value = 0; value < 4; value++)
            rejectPayload("invalid sparse value", 64, 4, 129, 192, value, 0, 0, 0);
        assertArrayEquals(new long[]{4, 0, 0, 0},
                Codec.decode(64, new byte[]{(byte) 129, (byte) 192, 4, 0, 0, 0}, 0, 6, 4));
        byte[] sparse = {(byte) 0x83, 0, 0x41, (byte) 0xc3, 0x00, 0x00, 0x00, (byte) 0x80};
        assertArrayEquals(new long[]{1, 2, 0, 0x80000000L}, Codec.decode(64, sparse, 0, sparse.length, 4));
        byte[] unordered = sparse.clone();
        unordered[2] = 0;
        assertThrows(IOException.class, () -> Codec.decode(64, unordered, 0, unordered.length, 4));
        byte[] extra = Arrays.copyOf(sparse, sparse.length + 1);
        assertThrows(IOException.class, () -> Codec.decode(64, extra, 0, extra.length, 4));
    }

    @Test public void failedHeaderReadPreservesPrimaryErrorAndClosesOnlyOwnedSources() throws Exception {
        // Inject both failures at the reader's I/O boundary, independently of the host filesystem.
        Class<?> access = Class.forName(Codec.class.getName() + "$Access");
        java.lang.reflect.Constructor<Codec.Reader> open = Codec.Reader.class.getDeclaredConstructor(
                access, boolean.class, boolean.class, boolean.class);
        open.setAccessible(true);
        for (boolean owned : new boolean[]{true, false}) {
            IOException readFailure = new IOException("header read failed");
            IOException closeFailure = new IOException("release failed");
            int[] closes = {0};
            Object input = java.lang.reflect.Proxy.newProxyInstance(access.getClassLoader(),
                    new Class<?>[]{access}, (proxy, method, args) -> {
                        if ("read".equals(method.getName())) throw readFailure;
                        if ("close".equals(method.getName())) {
                            closes[0]++;
                            throw closeFailure;
                        }
                        throw new AssertionError(method);
                    });
            Throwable failure = assertThrows(java.lang.reflect.InvocationTargetException.class,
                    () -> open.newInstance(input, owned, false, false)).getCause();
            assertSame(readFailure, failure);
            assertEquals(owned ? 1 : 0, closes[0]);
            assertArrayEquals(owned ? new Throwable[]{closeFailure} : new Throwable[0], failure.getSuppressed());
        }
    }

    @Test public void validCrcWithWrongCalibrationTypeFailsForEveryReaderWithoutOwningChannel() throws Exception {
        File file = new File(tmp.getRoot(), "bad-calibration.aswf");
        String path = file.getPath();
        String header = "{\"kind\":\"export\",\"source\":\"native\",\"calibration\":[0,1]}";
        try (AswfWriter.WriterSession writer = AswfWriter.openRawHeader(path, header, 2, 4, 15, 0, null)) {
            writer.write(new long[]{11, 12}, 1000);
            writer.complete();
        }
        byte[] bytes = Files.readAllBytes(file.toPath());
        byte[] malformed = header.replace("[0,1]", "false").getBytes(java.nio.charset.StandardCharsets.UTF_8);
        System.arraycopy(malformed, 0, bytes, 32, malformed.length);
        CRC32 crc = new CRC32();
        crc.update(bytes, 0, 28);
        crc.update(malformed);
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(28, (int) crc.getValue());
        Files.write(file.toPath(), bytes);
        try (RandomAccessFile owner = new RandomAccessFile(file, "r")) {
            FileChannel shared = owner.getChannel();
            for (org.junit.function.ThrowingRunnable open : new org.junit.function.ThrowingRunnable[]{
                    () -> AswfReader.readMetadata(new ByteArrayInputStream(bytes)), () -> AswfReader.open(path),
                    () -> AswfReader.openLive(path), () -> AswfReader.inspectRecovery(path),
                    () -> AswfReader.openLive(shared), () -> AswfReader.openLive(shared, true)}) {
                shared.position(0);
                IOException failure = assertThrows(IOException.class, open);
                assertTrue(failure.toString(), failure.getCause() instanceof org.json.JSONException);
                assertTrue(shared.isOpen());
                assertEquals(bytes.length, shared.size());
            }
        }
        assertArrayEquals(bytes, Files.readAllBytes(file.toPath()));
    }

    private static void checksum(ByteBuffer bytes, int first, int checksumPosition) {
        CRC32 crc = new CRC32();
        crc.update(bytes.array(), first, checksumPosition - first);
        bytes.putInt(checksumPosition, (int) crc.getValue());
    }

    private byte[] liveBlocks(File file, int mask) throws Exception {
        try (AswfWriter.WriterSession writer = AswfWriter.openRawHeader(file.getPath(),
                "{\"kind\":\"export\",\"source\":\"native\"}", 2, 4, mask, 0, null)) {
            for (int i = 0; i < 513; i++) writer.write(new long[]{i, 1}, 1000);
            writer.complete();
        }
        try (AswfReader reader = AswfReader.open(file.getPath())) {
            assertEquals(513, reader.rowCount());
            assertArrayEquals(new long[]{512, 1}, reader.readRow(512).counts);
        }
        return Files.readAllBytes(file.toPath());
    }

    private static int newest(ByteBuffer data) {
        int first = 32 + data.getInt(8);
        return data.getLong(first + 8) > data.getLong(first + 56) ? first : first + 48;
    }

    private static void rejectLive(File file, ByteBuffer bytes, String message) throws Exception {
        Files.write(file.toPath(), bytes.array());
        IOException error = assertThrows(IOException.class, () -> {
            try (AswfReader ignored = AswfReader.open(file.getPath())) {
                fail("Opened corrupt recording: " + message);
            }
        });
        assertEquals(message, error.getMessage());
        assertArrayEquals(bytes.array(), Files.readAllBytes(file.toPath()));
    }

    @Test public void liveCheckpointsRejectImpossibleBoundsAndIdentitiesEvenWithValidCrc() throws Exception {
        File file = new File(tmp.getRoot(), "bad-ckp");
        byte[] source = liveBlocks(file, 3);
        for (String fault : new String[]{"flags", "header", "negative", "slot", "rows", "density",
                "short", "long", "empty", "outside", "overlap", "end"}) {
            ByteBuffer b = ByteBuffer.wrap(source.clone()).order(ByteOrder.LITTLE_ENDIAN);
            int cp = newest(b), start = 32 + b.getInt(8) + 96;
            String message = "newest live checkpoint exceeds file bounds";
            switch (fault) {
                case "flags": b.putInt(cp + 4, 2); break;
                case "header": b.putInt(cp + 40, ~b.getInt(cp + 40)); break;
                case "negative": b.putLong(cp + 8, b.getLong(cp + 8) | Long.MIN_VALUE); break;
                case "slot": b.putLong(cp + 8, b.getLong(cp + 8) ^ 1); break;
                case "rows": b.putLong(cp + 16, -1); break;
                case "density": b.putLong(cp + 16, source.length); break;
                case "short": b.putLong(cp + 24, start - 1); break;
                case "long": b.putLong(cp + 24, source.length + 1); break;
                case "empty":
                    b.putLong(cp + 16, 0);
                    message = "invalid empty live checkpoint";
                    break;
                case "outside": case "overlap":
                    b.putLong(cp + 32, fault.equals("outside") ? start - 1 : source.length - 31);
                    message = "block address outside live snapshot";
                    break;
                case "end":
                    b.putLong(cp + 24, source.length - 1);
                    message = "invalid live row size or magic";
                    break;
                default: fail(fault);
            }
            if (fault.equals("flags") || fault.equals("header") || fault.equals("negative") || fault.equals("slot"))
                message = "checkpoint header, state, or generation mismatch";
            checksum(b, cp, cp + 44);
            rejectLive(file, b, message);
        }
    }

    @Test public void changedMiddleBlockLinksStopStreamingAtTheLastGoodRow() throws Exception {
        for (int mask : new int[]{3, 7, 15}) {
            File file = new File(tmp.getRoot(), "changed-link-" + mask);
            byte[] valid = liveBlocks(file, mask);
            ByteBuffer data = ByteBuffer.wrap(valid.clone()).order(ByteOrder.LITTLE_ENDIAN);
            int last = Math.toIntExact(data.getLong(newest(data) + 32));
            int middle = Math.toIntExact(data.getLong(last + 12));
            long first = data.getLong(middle + 12);
            assertEquals(first, data.getLong(middle + 20));
            // The final block points straight to the first one. A backwards lookup
            // can still succeed, but forward streaming must reject the changed link.
            data.putLong(middle + 12, first + 1);
            checksum(data, middle, middle + 28);
            try (AswfReader reader = AswfReader.open(file.getPath());
                 RandomAccessFile update = new RandomAccessFile(file, "rw")) {
                update.seek(middle);
                update.write(data.array(), middle, 32);
                List<Long> seen = new ArrayList<>();
                assertEquals("invalid live block links", assertThrows(IOException.class, () ->
                        reader.readSlice(254, 259, row -> seen.add(row.counts[0]))).getMessage());
                assertEquals(Arrays.asList(254L, 255L), seen);
                seen.clear();
                assertEquals("invalid live block links", assertThrows(IOException.class, () ->
                        reader.scan(254, 259, false, (row, ix, n) -> seen.add(row.counts[0]))).getMessage());
                assertEquals(Arrays.asList(254L, 255L), seen);
                update.seek(middle);
                update.write(valid, middle, 32);
                assertEquals(5, reader.readSlice(254, 259).size());
            }
            assertArrayEquals(valid, Files.readAllBytes(file.toPath()));
        }
    }

    @Test public void damagedLiveLinksAndSnapshotsNeverExposeTheLastBlock() throws Exception {
        File file = new File(tmp.getRoot(), "bad-block");
        byte[] source = liveBlocks(file, 15);
        for (String fault : new String[]{"magic", "number", "crc", "cycle", "skip", "reverse",
                "start", "wrongSkip", "snapshot", "small", "large", "snapshotCrc", "row", "length"}) {
            ByteBuffer b = ByteBuffer.wrap(source.clone()).order(ByteOrder.LITTLE_ENDIAN);
            int block = Math.toIntExact(b.getLong(newest(b) + 32));
            int start = 32 + b.getInt(8) + 96, image = block + 32, row = image + b.getInt(image + 4);
            String message = "invalid live block links";
            switch (fault) {
                case "magic": b.put(block, (byte) 0); message = "invalid live block header"; break;
                case "number": b.putLong(block + 4, 1); message = "invalid live block header"; break;
                case "crc": b.putInt(block + 28, ~b.getInt(block + 28)); message = "invalid live block header"; break;
                case "cycle": b.putLong(block + 12, block); break;
                case "skip": b.putLong(block + 20, start - 1); break;
                case "reverse": b.putLong(block + 20, block - 1); break;
                case "start": b.putLong(start + 12, 1); checksum(b, start, start + 28); break;
                case "wrongSkip": b.putLong(block + 20, start + 1); break;
                case "snapshot": b.put(image, (byte) 0); message = "invalid block snapshot length"; break;
                case "small": b.putInt(image + 4, 63); message = "invalid block snapshot length"; break;
                case "large": b.putInt(image + 4, source.length); message = "invalid block snapshot length"; break;
                case "snapshotCrc": b.put(image + 9, (byte) ~b.get(image + 9)); message = "block snapshot CRC"; break;
                case "row": b.put(row, (byte) 0); message = "invalid live row size or magic"; break;
                case "length": b.putInt(row + 4, 47); message = "invalid live row size or magic"; break;
                default: fail(fault);
            }
            if (!fault.equals("crc")) checksum(b, block, block + 28);
            rejectLive(file, b, message);
        }
    }

    private static void sequence(ByteBuffer data, int row, int value) {
        data.putInt(row + 36, value);
        checksum(data, row, row + data.getInt(row + 4) - 4);
    }

    @Test public void verificationChecksEarlierRowsAgainstTheNextSnapshot() throws Exception {
        File file = new File(tmp.getRoot(), "bad-prefix");
        byte[] source = liveBlocks(file, 15);
        for (String fault : new String[]{"magic", "short", "long", "pastEnd", "identity", "gap"}) {
            ByteBuffer b = ByteBuffer.wrap(source.clone()).order(ByteOrder.LITTLE_ENDIAN);
            int first = 32 + b.getInt(8) + 96 + 32;
            int next = first + b.getInt(first + 4);
            String message = "invalid live row size or magic";
            switch (fault) {
                case "magic": b.put(first, (byte) 0); break;
                case "short": b.putInt(first + 4, 47); break;
                case "long": b.putInt(first + 4, -1); break;
                case "pastEnd": b.putInt(first + 4, source.length); break;
                case "identity":
                    sequence(b, first, 1000);
                    message = "block snapshot disagrees with prior rows";
                    break;
                case "gap":
                    sequence(b, first, 1);
                    sequence(b, next, 0);
                    break;
                default: fail(fault);
            }
            Files.write(file.toPath(), b.array());
            try (AswfReader reader = AswfReader.open(file.getPath())) {
                // A valid last block can be viewed before the rest is verified.
                assertArrayEquals(new long[]{512, 1}, reader.readRow(512).counts);
                if (fault.equals("gap")) {
                    assertEquals(513, reader.readAll().size());
                    assertTrue(reader.hasSequenceGaps());
                    assertFalse(reader.hasDuplicates());
                } else {
                    assertEquals(fault, message, assertThrows(IOException.class, reader::readAll).getMessage());
                }
            }
            assertArrayEquals(b.array(), Files.readAllBytes(file.toPath()));
        }
    }

    @Test public void verifiedSummaryMustMatchSensorUnitsAndFinalSessionEvenWithIdenticalRanges() throws Exception {
        for (int mask : new int[]{7, 15}) {
            File file = new File(tmp.getRoot(), "identity-" + mask);
            String path = file.getPath();
            byte[] sensor = "{\"org.example.voltage.v1\":{\"unit\":\"V\",\"value\":12}}"
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
            try (AswfWriter.WriterSession writer = AswfWriter.openRawHeader(path,
                    "{\"kind\":\"export\",\"source\":\"native\"}", 2, 4, mask, 0, null)) {
                for (int session : new int[]{11, 22})
                    writer.write(Spectrum.of(session * 10000, 100, session, 7, 0,
                            new long[]{9, 3}, null, java.util.Collections.singletonMap(8, sensor)));
                writer.complete();
            }
            byte[] valid = Files.readAllBytes(file.toPath());
            for (boolean units : new boolean[]{true, false}) {
                ByteBuffer forged = ByteBuffer.wrap(valid.clone()).order(ByteOrder.LITTLE_ENDIAN);
                int state = Math.toIntExact(forged.getLong(newest(forged) + 24));
                if (units) {
                    int unit = valid.length - 5; // Last UTF-8 byte before the state CRC.
                    assertEquals('V', forged.get(unit));
                    forged.put(unit, (byte) 'A');
                } else {
                    assertEquals(22, forged.getInt(state + 44));
                    forged.putInt(state + 44, 11); // Also present, with the same sequence number.
                }
                stateCrc(forged.array(), state);
                Files.write(file.toPath(), forged.array());
                try (AswfReader reader = AswfReader.open(path)) {
                    assertEquals(22, reader.readRow(1).session);
                    assertEquals("STA" + Codec.MAJOR + " summary disagrees with rows",
                            assertThrows(IOException.class, reader::readAll).getMessage());
                }
                assertArrayEquals(forged.array(), Files.readAllBytes(file.toPath()));
            }
            Files.write(file.toPath(), valid);
            try (AswfReader reader = AswfReader.open(path)) {
                assertEquals(2, reader.readAll().size());
            }
        }
    }

    @Test public void swappingFinalIdentitiesInvalidatesBothSummaryAndFastResume() throws Exception {
        File file = new File(tmp.getRoot(), "stale-summary");
        try (AswfWriter.WriterSession writer = AswfWriter.openRawHeader(file.getPath(),
                "{\"kind\":\"export\",\"source\":\"native\"}", 2, 4, 7, 0, null)) {
            writer.write(new long[]{1, 2}, 1000);
            writer.write(new long[]{3, 4}, 1000);
            writer.complete();
        }
        ByteBuffer data = ByteBuffer.wrap(Files.readAllBytes(file.toPath())).order(ByteOrder.LITTLE_ENDIAN);
        int first = 32 + data.getInt(8) + 96 + 32;
        sequence(data, first, 1);
        sequence(data, first + data.getInt(first + 4), 0);
        Files.write(file.toPath(), data.array());
        try (AswfReader reader = AswfReader.open(file.getPath())) {
            assertEquals(0, reader.readRow(1).sequence);
            assertEquals("STA" + Codec.MAJOR + " last row mismatch",
                    assertThrows(IOException.class, reader::validateFastResumeTail).getMessage());
            assertEquals("STA" + Codec.MAJOR + " summary disagrees with rows",
                    assertThrows(IOException.class, reader::readAll).getMessage());
        }
        assertThrows(IOException.class, () -> AswfWriter.recover(file.getPath()));
        assertArrayEquals(data.array(), Files.readAllBytes(file.toPath()));
    }

    @Test public void corruptRowsNeverReachAnyConsumerEvenWhenTheChecksumIsRepaired() throws Exception {
        File file = new File(tmp.getRoot(), "damaged-row.aswf");
        String path = file.getPath();
        try (AswfWriter.WriterSession writer = AswfWriter.open(path, 3)) {
            writer.write(Spectrum.of(10000, 1000, 1, 0, 255, new long[]{2, 4, 6}, new double[]{0, 1},
                    java.util.Collections.emptyMap()));
            writer.complete();
        }
        byte[] source = Files.readAllBytes(file.toPath());
        int start = 32 + ByteBuffer.wrap(source).order(ByteOrder.LITTLE_ENDIAN).getInt(8);
        int end = start + ByteBuffer.wrap(source).order(ByteOrder.LITTLE_ENDIAN).getInt(start + 4);
        int tag = end - 4 - 25;
        assertEquals(0x8009, ByteBuffer.wrap(source).order(ByteOrder.LITTLE_ENDIAN).getShort(tag) & 65535);
        for (String error : new String[]{"crc", "prefix", "size", "index", "undeclared", "oversize", "short",
                "zero", "length", "required", "standard", "grid", "zeroChannels", "tooManyChannels",
                "tooManyCoefficients", "wrongLength", "nan", "private", "missing"}) {
            ByteBuffer data = ByteBuffer.wrap(source.clone()).order(ByteOrder.LITTLE_ENDIAN);
            switch (error) {
                case "crc": data.putInt(end - 4, data.getInt(end - 4) ^ 1); break;
                case "prefix": data.put(start, (byte) 0); break;
                case "size": data.putInt(start + 4, end - start + 1); break;
                case "index": data.putLong(start + 8, 1); break;
                case "undeclared": data.put(start + 41, (byte) 2); break;
                case "oversize": data.putShort(start + 42, (short) 65535); break;
                case "short": data.putShort(start + 42, (short) 3); break;
                case "zero": data.putShort(tag, (short) 0); break;
                case "length": data.putShort(tag + 2, (short) 22); break;
                case "required": data.putShort(tag, (short) 9); break;
                case "standard": data.putShort(tag, (short) 1); break;
                case "grid": data.put(start + 41, (byte) 0); break;
                case "zeroChannels": data.putInt(tag + 4, 0); break;
                case "tooManyChannels": data.putInt(tag + 4, 65537); break;
                case "tooManyCoefficients": data.put(tag + 8, (byte) 34); break;
                case "wrongLength": data.put(tag + 8, (byte) 1); break;
                case "nan": data.putDouble(tag + 9, Double.NaN); break;
                case "private": data.putShort(tag, (short) 16384); break;
                case "missing": data.putShort(tag, (short) 11); break;
                default: throw new AssertionError(error);
            }
            if (!error.equals("crc")) checksum(data, start, end - 4);
            Files.write(file.toPath(), data.array());
            try (AswfReader reader = AswfReader.open(path)) {
                assertThrows(error, IOException.class, () -> reader.readRow(0));
                assertThrows(error, IOException.class, () -> reader.readSlice(0, 1, row -> fail(error)));
                assertThrows(error, IOException.class, () -> reader.readAll(row -> fail(error)));
                assertThrows(error, IOException.class, () -> reader.scan(0, 1, true, (row, ix, n) -> fail(error)));
            }
        }
        Files.write(file.toPath(), source);
        try (AswfReader reader = AswfReader.open(path)) {
            assertArrayEquals(new long[]{2, 4, 6}, reader.readAll().get(0).counts);
        }
    }

    @Test public void tornRowSizeMustFitBothTheFormatAndItsDeclaredFieldArea() throws Exception {
        File file = new File(tmp.getRoot(), "bad-tail-length");
        int start;
        try (AswfWriter.WriterSession writer = AswfWriter.createAppendOnly(file.getPath(), 3)) {
            writer.write(new long[]{9, 3, 5}, 100);
            start = Math.toIntExact(file.length());
            writer.write(new long[]{1, 2, 3}, 200);
        }
        byte[] source = Files.readAllBytes(file.toPath());
        int largest = 48 + 65535 + 4 * 65536;
        for (int[] spec : new int[][]{{7, 47, 0}, {7, largest + 1, 0},
                {8, 47, 0}, {8, largest + 1, 0}, {8, -1, 0},
                {44, 60, 13}, {44, 48 + 4 * 65536 + 1, 0}}) {
            byte[] altered = source.clone();
            ByteBuffer data = ByteBuffer.wrap(altered).order(ByteOrder.LITTLE_ENDIAN);
            data.putInt(start + 4, spec[1]);
            data.putShort(start + 42, (short) spec[2]);
            byte[] prefix = Arrays.copyOf(altered, start + spec[0]);
            Files.write(file.toPath(), prefix);
            try (AswfReader reader = AswfReader.openLive(file.getPath())) {
                assertTrue(Arrays.toString(spec), reader.ambiguousTail());
                assertEquals("ambiguous tail", assertThrows(IOException.class,
                        reader::validateRecoveryTail).getMessage());
                assertEquals(1, reader.rowCount());
                assertArrayEquals(new long[]{9, 3, 5}, reader.readRow(0).counts);
            }
            String error = spec[0] == 7 ? "impossible partial row length" : "invalid live row size";
            assertEquals(Arrays.toString(spec), error, assertThrows(IOException.class,
                    () -> AswfWriter.recover(file.getPath())).getMessage());
            assertArrayEquals(prefix, Files.readAllBytes(file.toPath()));
        }
    }

    @Test public void exportIndexCannotStartBeforeRowsOrPointToTheMiddleOfTheFirstRow() throws Exception {
        File file = new File(tmp.getRoot(), "incorrect-index");
        try (AswfWriter.WriterSession writer = AswfWriter.open(file.getPath(), 2)) {
            for (int i = 0; i < 1024; i++) writer.write(new long[]{i, 1}, 1000);
            writer.complete();
        }
        byte[] original = Files.readAllBytes(file.toPath());
        int footer = original.length - 40;
        ByteBuffer good = ByteBuffer.wrap(original).order(ByteOrder.LITTLE_ENDIAN);
        int start = 32 + good.getInt(8);
        int index = Math.toIntExact(good.getLong(footer + 16));
        assertEquals(1024 * 8, footer - index);
        assertEquals(start, good.getLong(index));
        for (long offset : new long[]{start - 1, footer + 1L, index + 1L, Long.MAX_VALUE}) {
            ByteBuffer bad = ByteBuffer.wrap(original.clone()).order(ByteOrder.LITTLE_ENDIAN);
            bad.putLong(footer + 16, offset);
            checksum(bad, footer, footer + 36);
            rejectLive(file, bad, "invalid footer or index size");
        }
        ByteBuffer bad = ByteBuffer.wrap(original.clone()).order(ByteOrder.LITTLE_ENDIAN);
        bad.putLong(index, start + 1);
        CRC32 crc = new CRC32();
        crc.update(bad.array(), index, footer - index);
        bad.putInt(footer + 24, (int) crc.getValue());
        checksum(bad, footer, footer + 36);
        rejectLive(file, bad, "bad first offset");
        Files.write(file.toPath(), original);
        try (AswfReader reader = AswfReader.open(file.getPath())) {
            assertEquals(1024, reader.readAll().size());
            assertArrayEquals(new long[]{1023, 1}, reader.readRow(1023).counts);
        }
    }

    @Test public void footerAndHeaderInvariantsAreIndependentOfChecksums() throws Exception {
        File file = new File(tmp.getRoot(), "footer.aswf");
        String path = file.getPath();
        try (AswfWriter.WriterSession writer = AswfWriter.open(path, 2)) {
            writer.write(new long[]{4, 7}, 1000);
            writer.complete();
        }
        byte[] source = Files.readAllBytes(file.toPath());
        int footer = source.length - 40;
        for (int field : new int[]{0, 4, 8, 16, 28, 32, 36}) {
            ByteBuffer b = ByteBuffer.wrap(source.clone()).order(ByteOrder.LITTLE_ENDIAN);
            b.putInt(footer + field, b.getInt(footer + field) ^ 1);
            if (field != 36) checksum(b, footer, footer + 36);
            Files.write(file.toPath(), b.array());
            assertThrows(IOException.class, () -> AswfReader.open(path));
        }
        for (int field : new int[]{0, 4, 6, 8, 14, 15, 16, 20, 24, 28}) {
            ByteBuffer b = ByteBuffer.wrap(source.clone()).order(ByteOrder.LITTLE_ENDIAN);
            b.put(field, (byte) (field == 6 ? 0 : field == 28 ? b.get(field) ^ 1 : 127));
            if (field == 8) b.putInt(8, 1);
            if (field != 28 && field != 8) {
                CRC32 crc = new CRC32();
                crc.update(b.array(), 0, 28);
                crc.update(b.array(), 32, b.getInt(8));
                b.putInt(28, (int) crc.getValue());
            }
            Files.write(file.toPath(), b.array());
            assertThrows("header " + field, IOException.class, () -> AswfReader.open(path));
        }
        Files.write(file.toPath(), source);
        assertThrows(IOException.class, () -> AswfReader.openLive(path));
        Files.write(file.toPath(), Arrays.copyOf(source, 32 + ByteBuffer.wrap(source)
                .order(ByteOrder.LITTLE_ENDIAN).getInt(8)));
        assertThrows(IOException.class, () -> AswfReader.open(path));
    }

    @Test public void interruptedCloseMustMatchSensorStateAndMayNotExceedTrailerBounds() throws Exception {
        for (int mask : new int[]{7, 15}) {
            File file = new File(tmp.getRoot(), "state-sensor-" + mask);
            String path = file.getPath();
            byte[] sensor = "{\"org.example.voltage.v1\":{\"unit\":\"V\",\"value\":4}}"
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
            byte[] checkpointed;
            try (AswfWriter.WriterSession writer = AswfWriter.openRawHeader(path,
                    "{\"kind\":\"export\",\"source\":\"native\"}", 2, 4, mask, 0, null)) {
                writer.write(Spectrum.of(10000, 100, 8, 0, 0, new long[]{9, 3}, null,
                        java.util.Collections.singletonMap(8, sensor)));
                if (mask == 15) writer.syncCheckpoint();
                checkpointed = Files.readAllBytes(file.toPath());
                writer.complete();
            }
            byte[] complete = Files.readAllBytes(file.toPath());
            int state = checkpointed.length;
            assertEquals('S', complete[state]);
            assertEquals('V', complete[complete.length - 5]);
            // Retain the open slots, as if the final checkpoint never reached disk.
            byte[] unpublished = complete.clone();
            System.arraycopy(checkpointed, 0, unpublished, 0, state);
            for (int cut : new int[]{state + 1, complete.length - 4, complete.length}) {
                Files.write(file.toPath(), Arrays.copyOf(unpublished, cut));
                try (AswfWriter.WriterSession writer = AswfWriter.recover(path)) {
                    assertEquals(1, writer.rowCount());
                    assertEquals(mask == 15 ? 1 : 0, writer.confirmedRowCount());
                    assertEquals(cut - state, writer.incompleteTailBytes());
                    writer.complete();
                }
                assertArrayEquals(complete, Files.readAllBytes(file.toPath()));
            }
            for (int size : new int[]{complete.length - 4, complete.length + 1,
                    state + WriterState.MAX_BYTES + 32 + 327727 + 1}) {
                byte[] conflict = Arrays.copyOf(unpublished, size);
                if (size < complete.length) conflict[size - 1] = 'A';
                Files.write(file.toPath(), conflict);
                String reason = size - state > WriterState.MAX_BYTES
                        ? "recovery tail exceeds STA" + Codec.MAJOR + " limit"
                        : "unrecognized interrupted STA" + Codec.MAJOR + " trailer";
                assertEquals(reason, assertThrows(IOException.class, () -> AswfWriter.recover(path)).getMessage());
                assertArrayEquals(conflict, Files.readAllBytes(file.toPath()));
            }
        }
    }

    @Test public void tornReopenCheckpointNeedsACompleteSuccessorBeforeRecoveringTheOldClose() throws Exception {
        for (int rows : new int[]{1, 256}) {
            File file = new File(tmp.getRoot(), "reopened-" + rows);
            String path = file.getPath();
            try (AswfWriter.WriterSession writer = AswfWriter.createLive(path, 3)) {
                for (int i = 0; i < rows; i++) writer.write(new long[]{1, i, 3}, 100);
                writer.complete();
            }
            ByteBuffer closed = ByteBuffer.wrap(Files.readAllBytes(file.toPath())).order(ByteOrder.LITTLE_ENDIAN);
            int slot = newest(closed);
            int other = 32 + closed.getInt(8) == slot ? slot + 48 : slot - 48;
            int end = (int) closed.getLong(slot + 24);
            try (AswfWriter.WriterSession writer = AswfWriter.resume(path)) {
                writer.write(new long[]{7, 8, 9}, 200);
            }
            byte[] reopened = Files.readAllBytes(file.toPath());
            // Only the previous closed slot survives a torn publication of the open state.
            System.arraycopy(closed.array(), slot, reopened, slot, 48);
            Arrays.fill(reopened, other, other + 48, (byte) 0);
            for (int bytes : new int[]{0, 2, 4, reopened.length - end - 1}) {
                byte[] partial = Arrays.copyOf(reopened, end + bytes);
                Files.write(file.toPath(), partial);
                assertThrows(IOException.class, () -> AswfWriter.recover(path));
                assertArrayEquals(partial, Files.readAllBytes(file.toPath()));
            }
            // The orphaned close is trustworthy only when the expected kind of successor follows.
            byte[] wrongKind = reopened.clone();
            byte[] wrongMagic = ((rows == 256 ? "ROW" : "BLK") + Codec.MAJOR)
                    .getBytes(java.nio.charset.StandardCharsets.US_ASCII);
            System.arraycopy(wrongMagic, 0, wrongKind, end, wrongMagic.length);
            Files.write(file.toPath(), wrongKind);
            assertThrows(IOException.class, () -> AswfReader.inspectRecovery(path));
            assertThrows(IOException.class, () -> AswfWriter.recover(path));
            assertArrayEquals(wrongKind, Files.readAllBytes(file.toPath()));

            byte[] strayState = Arrays.copyOf(reopened, reopened.length + 4);
            System.arraycopy(("STA" + Codec.MAJOR).getBytes(java.nio.charset.StandardCharsets.US_ASCII),
                    0, strayState, reopened.length, 4);
            Files.write(file.toPath(), strayState);
            assertEquals("unexpected state after stale checkpoint", assertThrows(IOException.class,
                    () -> AswfReader.inspectRecovery(path)).getMessage());
            assertThrows(IOException.class, () -> AswfWriter.recover(path));
            assertArrayEquals(strayState, Files.readAllBytes(file.toPath()));

            Files.write(file.toPath(), reopened);
            assertThrows(IOException.class, () -> AswfReader.openLive(path));
            try (AswfWriter.WriterSession writer = AswfWriter.recover(path)) {
                assertEquals(rows + 1, writer.rowCount());
                writer.write(new long[]{10, 11, 12}, 300);
                writer.complete();
            }
            try (AswfReader reader = AswfReader.open(path)) {
                assertEquals(rows + 2, reader.readAll().size());
                assertArrayEquals(new long[]{1, rows - 1, 3}, reader.readRow(rows - 1).counts);
                assertArrayEquals(new long[]{7, 8, 9}, reader.readRow(rows).counts);
                assertArrayEquals(new long[]{10, 11, 12}, reader.readRow(rows + 1).counts);
            }
        }
    }

    @Test public void recoveryNeverTruncatesACompleteRowHiddenByADamagedLength() throws Exception {
        File file = new File(tmp.getRoot(), "ambiguous-length");
        String path = file.getPath();
        int at, next;
        try (AswfWriter.WriterSession writer = AswfWriter.createLive(path, 4)) {
            writer.write(new long[]{4, 3, 2, 1}, 100);
            writer.syncCheckpoint();
            at = (int) file.length();
            writer.write(new long[]{1, 2, 3, 4}, 200);
            next = (int) file.length();
            writer.write(new long[]{4, 5, 6, 7}, 300);
        }
        byte[] source = Files.readAllBytes(file.toPath());
        for (String tag : new String[]{"ROW", "BLK", "STA", "CKP"}) {
            byte[] marker = (tag + Codec.MAJOR).getBytes(java.nio.charset.StandardCharsets.US_ASCII);
            for (int n = 1; n <= marker.length; n++) {
                byte[] damaged = Arrays.copyOf(source, next + n);
                System.arraycopy(marker, 0, damaged, next, n);
                ByteBuffer.wrap(damaged).order(ByteOrder.LITTLE_ENDIAN).putInt(at + 4, source.length - at + 16);
                Files.write(file.toPath(), damaged);
                assertEquals(tag + n, "ambiguous final row length",
                        assertThrows(IOException.class, () -> AswfWriter.recover(path)).getMessage());
                assertArrayEquals(damaged, Files.readAllBytes(file.toPath()));
            }
        }
        // A marker inside a torn payload is not evidence of another intact row without both length and CRC.
        for (int size : new int[]{47, source.length - next + 1, source.length - next}) {
            byte[] damaged = source.clone();
            ByteBuffer bytes = ByteBuffer.wrap(damaged).order(ByteOrder.LITTLE_ENDIAN);
            bytes.putInt(at + 4, source.length - at + 16);
            damaged[next - 1] ^= 1;
            bytes.putInt(next + 4, size);
            damaged[damaged.length - 1] ^= 1;
            // Even a false marker does not make the outer row's inconsistent length safe.
            Files.write(file.toPath(), damaged);
            assertEquals("unverified partial payload", assertThrows(IOException.class,
                    () -> AswfWriter.recover(path)).getMessage());
            assertArrayEquals(damaged, Files.readAllBytes(file.toPath()));

            // Give the outer row a legal optional field spanning the same marker.
            // Neither the missing bytes nor the embedded invalid record prove a second row.
            int field = next - 4;
            int fieldBytes = bytes.getInt(at + 4) - (field - at) - 4;
            bytes.putShort(at + 42, (short) fieldBytes);
            bytes.putShort(field, (short) 42).putShort(field + 2, (short) (fieldBytes - 4));
            Files.write(file.toPath(), damaged);
            try (AswfWriter.WriterSession writer = AswfWriter.recover(path)) {
                assertEquals(1, writer.rowCount());
                writer.write(new long[]{9, 8, 7, 6}, 250);
                writer.complete();
            }
            try (AswfReader reader = AswfReader.open(path)) {
                assertEquals(2, reader.rowCount());
                assertArrayEquals(new long[]{4, 3, 2, 1}, reader.readRow(0).counts);
                assertArrayEquals(new long[]{9, 8, 7, 6}, reader.readRow(1).counts);
            }
        }
        for (int stop : new int[]{next, next + 1, next + 4, source.length}) {
            byte[] damaged = Arrays.copyOf(source, stop);
            ByteBuffer bytes = ByteBuffer.wrap(damaged).order(ByteOrder.LITTLE_ENDIAN);
            bytes.putInt(at + 4, source.length - at + 16);
            // The final case also has a bad CRC in the first damaged row, followed by a valid row.
            if (stop == source.length) damaged[next - 1] ^= 1;
            Files.write(file.toPath(), damaged);
            IOException error = assertThrows(IOException.class, () -> AswfWriter.recover(path));
            assertEquals(stop == source.length ? "ambiguous recovery tail contains a complete row"
                    : "ambiguous final row length", error.getMessage());
            assertArrayEquals(damaged, Files.readAllBytes(file.toPath()));
        }
    }

    @Test public void exactLiveStateBudgetAcceptsContiguousRowsButRefusesAnotherInterval() throws Exception {
        File file = new File(tmp.getRoot(), "state-at-limit");
        String path = file.getPath();
        int last;
        // A 64-byte header and CRC plus one 12-byte sequence interval leave
        // exactly this many bytes for the serialized names and units.
        int remaining = WriterState.MAX_BYTES - 64 - 12;
        try (AswfWriter.WriterSession writer = AswfWriter.createAppendOnly(path,
                new org.json.JSONObject().put("kind", "export").put("source", "native"), 2, null)) {
            for (int i = 0; remaining > 0; i++) {
                String name = "s" + (100 + i);
                int bytes = Math.min(65000, remaining - 8 - name.length());
                char[] unit = new char[bytes];
                Arrays.fill(unit, 'x');
                byte[] json = ("{\"" + name + "\":{\"value\":1,\"unit\":\"" + new String(unit) + "\"}}")
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8);
                writer.write(Spectrum.of((i + 1) * 10000L, 1000, 1, i, 0, new long[]{i, 3}, null,
                        java.util.Collections.singletonMap(8, json)));
                remaining -= 8 + name.length() + bytes;
            }
            assertEquals(65, writer.rowCount());
            last = Math.toIntExact(file.length());
            Spectrum disjoint = Spectrum.of(660000, 1000, 1, 66, 0, new long[]{65, 3}, null, null);
            assertEquals("STA" + Codec.MAJOR + " size limit",
                    assertThrows(IOException.class, () -> writer.write(disjoint)).getMessage());
            assertEquals(last, file.length());
            assertEquals(65, writer.rowCount());
            writer.write(new long[]{65, 3}, 1000);
        }
        byte[] valid = Files.readAllBytes(file.toPath());
        try (AswfReader reader = AswfReader.openLive(path)) {
            assertFalse(reader.ambiguousTail());
            assertEquals(66, reader.rowCount());
            assertEquals(65, reader.readRow(65).sequence);
        }
        // Simulate a writer which ignored the budget but supplied a correct row CRC.
        ByteBuffer damaged = ByteBuffer.wrap(valid.clone()).order(ByteOrder.LITTLE_ENDIAN);
        sequence(damaged, last, 66);
        Files.write(file.toPath(), damaged.array());
        try (AswfReader reader = AswfReader.openLive(path)) {
            assertTrue(reader.ambiguousTail());
            assertEquals(65, reader.rowCount());
            assertArrayEquals(new long[]{64, 3}, reader.readRow(64).counts);
        }
        assertEquals("live state budget exceeded",
                assertThrows(IOException.class, () -> AswfWriter.recover(path)).getMessage());
        assertArrayEquals(damaged.array(), Files.readAllBytes(file.toPath()));
        Files.write(file.toPath(), valid);
        try (AswfWriter.WriterSession recovery = AswfWriter.recover(path)) {
            recovery.complete();
        }
        try (AswfReader reader = AswfReader.open(path)) {
            assertEquals(66, reader.rowCount());
            assertArrayEquals(new long[]{65, 3}, reader.readRow(65).counts);
        }
    }

    @Test public void correctChecksumDoesNotAuthorizeInvalidGpsOrSensorUnitChanges() throws Exception {
        for (boolean gps : new boolean[]{true, false}) {
            File file = new File(tmp.getRoot(), gps ? "gps.aswf" : "units.aswf");
            byte[] value = gps ? ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
                    .putDouble(90).putDouble(-180).array()
                    : new org.json.JSONObject().put("org.example.voltage.v1",
                            new org.json.JSONObject().put("value", 12).put("unit", "V"))
                            .toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
            int start, end;
            try (AswfWriter.WriterSession writer = AswfWriter.open(file.getPath(), 2)) {
                java.util.Map<Integer, byte[]> fields = java.util.Collections.singletonMap(gps ? 1 : 8, value);
                writer.write(Spectrum.of(10000, 100, 1, 0, 0, new long[]{9, 3}, null, fields));
                start = Math.toIntExact(file.length());
                writer.write(Spectrum.of(20000, 200, 1, 1, 0, new long[]{2, 1}, null, fields));
                end = Math.toIntExact(file.length());
                writer.complete();
            }
            try (AswfReader reader = AswfReader.open(file.getPath())) {
                assertEquals(2, reader.readAll().size());
            }
            byte[] bytes = Files.readAllBytes(file.toPath());
            int payload = end - 4 - value.length;
            assertArrayEquals(value, Arrays.copyOfRange(bytes, payload, end - 4));
            ByteBuffer data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
            if (gps) data.putDouble(payload, 91);
            else {
                int offset = new String(value, java.nio.charset.StandardCharsets.UTF_8).indexOf('V');
                assertTrue(offset >= 0);
                bytes[payload + offset] = 'A';
            }
            CRC32 crc = new CRC32();
            crc.update(bytes, start, end - start - 4);
            data.putInt(end - 4, (int) crc.getValue());
            Files.write(file.toPath(), bytes);
            for (boolean scan : new boolean[]{false, true}) {
                List<Long> visited = new ArrayList<>();
                try (AswfReader reader = AswfReader.open(file.getPath())) {
                    IOException error = assertThrows(IOException.class, () -> {
                        if (scan) reader.scan(0, 2, true, (r, indices, size) -> visited.add(r.sequence));
                        else reader.readAll(r -> visited.add(r.sequence));
                    });
                    assertEquals(gps ? "invalid GPS" : "sensor unit mismatch", error.getMessage());
                }
                assertEquals(java.util.Collections.singletonList(0L), visited);
                assertArrayEquals(bytes, Files.readAllBytes(file.toPath()));
            }
        }
    }

    @Test public void tornRowCannotHideInvalidCompletedTelemetryBeforeAMissingPrivateField() throws Exception {
        File file = new File(tmp.getRoot(), "torn-measurements");
        org.json.JSONObject meta = new org.json.JSONObject().put("kind", "export").put("source", "native")
                .put("fields", new org.json.JSONObject().put("16384", "org.example.custom.v1"));
        java.util.Map<Integer, byte[]> fields = new java.util.LinkedHashMap<>();
        fields.put(1, new byte[16]);
        fields.put(2, new byte[4]);
        fields.put(3, new byte[4]);
        fields.put(5, new byte[8]);
        fields.put(16384, new byte[8]);
        try (AswfWriter.WriterSession writer = AswfWriter.createAppendOnly(file.getPath(), meta, 2, null)) {
            writer.write(new long[]{9, 3}, 100);
            writer.write(Spectrum.of(20000, 200, 1, 1, 0, new long[]{2, 1}, null, fields));
        }
        byte[] source = Files.readAllBytes(file.toPath());
        int tag = source.length - 4 - 12;
        ByteBuffer bytes = ByteBuffer.wrap(source).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(1, bytes.getShort(tag - 48));
        assertEquals(2, bytes.getShort(tag - 28));
        assertEquals(3, bytes.getShort(tag - 20));
        assertEquals(5, bytes.getShort(tag - 12));
        assertEquals(16384, bytes.getShort(tag));
        // The longitude can still be missing when the latitude is already impossible.
        for (int end = tag - 36; end < tag - 28; end++) {
            ByteBuffer cut = ByteBuffer.wrap(Arrays.copyOf(source, end)).order(ByteOrder.LITTLE_ENDIAN);
            Files.write(file.toPath(), cut.putDouble(tag - 44, -90).array());
            try (AswfReader reader = AswfReader.openLive(file.getPath())) {
                assertFalse(reader.ambiguousTail());
                assertEquals(1, reader.rowCount());
            }
            rejectPartialTelemetry(file, cut.putDouble(tag - 44, -91).array(), "invalid GPS");
        }
        for (int end : new int[]{tag, tag + 5}) {
            byte[] valid = Arrays.copyOf(source, end);
            Files.write(file.toPath(), valid);
            try (AswfWriter.WriterSession recovered = AswfWriter.recover(file.getPath())) {
                assertEquals(1, recovered.rowCount());
                recovered.complete();
            }
            ByteBuffer damaged = ByteBuffer.wrap(valid.clone()).order(ByteOrder.LITTLE_ENDIAN);
            rejectPartialTelemetry(file, damaged.putDouble(tag - 44, -91).array(), "invalid GPS");
            damaged.putDouble(tag - 44, 0);
            rejectPartialTelemetry(file, damaged.putDouble(tag - 36, Double.NaN).array(), "invalid GPS");
            damaged.putDouble(tag - 36, 0);
            rejectPartialTelemetry(file, damaged.putFloat(tag - 24, -1).array(), "invalid dose rate");
            damaged.putFloat(tag - 24, 0);
            rejectPartialTelemetry(file, damaged.putFloat(tag - 16, Float.NaN).array(), "invalid temperature");
            damaged.putFloat(tag - 16, -25);
            rejectPartialTelemetry(file, damaged.putLong(tag - 8, Long.MIN_VALUE).array(), "invalid start ticks");
        }
    }

    @Test public void tornLegacyRowAllowsACompleteFlagsFieldBeforeTheRestOfTheLegacyPair() throws Exception {
        File file = new File(tmp.getRoot(), "legacy-prefix");
        org.json.JSONObject meta = new org.json.JSONObject().put("kind", "export").put("source", "aswf6")
                .put("recovered", true).put("recovery_reason", "truncated original");
        java.util.Map<Integer, byte[]> fields = new java.util.LinkedHashMap<>();
        fields.put(4, new byte[8]);
        fields.put(6, new byte[20]);
        try (AswfWriter.WriterSession writer = AswfWriter.createAppendOnly(file.getPath(), meta, 2, null)) {
            writer.write(Spectrum.of(10000, 100, 1, 0, 0, new long[]{9, 3}, null, fields));
            writer.write(Spectrum.of(20000, 100, 1, 1, 0, new long[]{2, 1}, null, fields));
        }
        byte[] source = Files.readAllBytes(file.toPath());
        int tag = source.length - 4 - 24;
        assertEquals(6, source[tag]);
        assertEquals(4, source[tag - 12]);
        // The low byte alone still names field 4 or 6. The high byte makes it a different tag.
        for (int field : new int[]{tag - 12, tag}) {
            byte[] partial = Arrays.copyOf(source, field + 2);
            partial[field + 1] = 1;
            rejectPartialTelemetry(file, partial, "invalid ASWF6 fields");
        }
        // A later field cannot be repaired by inserting the missing legacy field before it.
        for (int id : new int[]{5, 7}) {
            for (int end = tag + 1; end <= tag + 5; end++) {
                byte[] partial = Arrays.copyOf(source, end);
                partial[tag] = (byte) id;
                if (end > tag + 2) partial[tag + 2] = 8;
                rejectPartialTelemetry(file, partial, "invalid ASWF6 fields");
            }
        }
        for (int end = tag; end < source.length - 4; end++) {
            byte[] partial = Arrays.copyOf(source, end);
            Files.write(file.toPath(), partial);
            try (AswfReader reader = AswfReader.openLive(file.getPath())) {
                assertFalse("cut " + end, reader.ambiguousTail());
                assertEquals(1, reader.rowCount());
            }
            partial[tag - 12] = 5; // No field 4 can precede this completed start time any more.
            rejectPartialTelemetry(file, partial, "invalid ASWF6 fields");
        }
    }

    @Test public void tornLegacyRowCanContainAnOptionalStartTimeBetweenTheMandatoryFields() throws Exception {
        File file = new File(tmp.getRoot(), "legacy-with-time");
        org.json.JSONObject meta = new org.json.JSONObject().put("kind", "export").put("source", "aswf6")
                .put("recovered", true).put("recovery_reason", "truncated original");
        java.util.Map<Integer, byte[]> fields = new java.util.LinkedHashMap<>();
        fields.put(4, new byte[8]);
        fields.put(5, new byte[8]);
        fields.put(6, new byte[20]);
        try (AswfWriter.WriterSession writer = AswfWriter.createAppendOnly(file.getPath(), meta, 2, null)) {
            writer.write(Spectrum.of(10000, 100, 1, 0, 0, new long[]{9, 3}, null, fields));
            writer.write(Spectrum.of(20000, 100, 1, 1, 0, new long[]{2, 1}, null, fields));
        }
        byte[] source = Files.readAllBytes(file.toPath());
        int tag = source.length - 4 - 24 - 12;
        assertEquals(5, source[tag]);
        for (int end = tag; end < source.length - 4; end++) {
            Files.write(file.toPath(), Arrays.copyOf(source, end));
            try (AswfReader reader = AswfReader.openLive(file.getPath())) {
                assertFalse("cut " + end, reader.ambiguousTail());
                assertEquals(1, reader.rowCount());
            }
        }
    }

    @Test public void completedSensorUnitCannotChangeBeforeAnUnfinishedPrivateField() throws Exception {
        File file = new File(tmp.getRoot(), "torn-sensor");
        org.json.JSONObject meta = new org.json.JSONObject().put("kind", "export").put("source", "native")
                .put("fields", new org.json.JSONObject().put("16384", "org.example.custom.v1"));
        java.util.Map<Integer, byte[]> fields = new java.util.LinkedHashMap<>();
        String sensor = "{\"meter\":{\"value\":12,\"unit\":\"V\"}}";
        fields.put(8, sensor.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        fields.put(16384, new byte[8]);
        try (AswfWriter.WriterSession writer = AswfWriter.createAppendOnly(file.getPath(), meta, 2, null)) {
            writer.write(Spectrum.of(10000, 100, 1, 0, 0, new long[]{9, 3}, null, fields));
            writer.write(Spectrum.of(20000, 100, 1, 1, 0, new long[]{2, 1}, null, fields));
        }
        byte[] source = Files.readAllBytes(file.toPath());
        int tag = source.length - 4 - 12;
        byte[] partial = Arrays.copyOf(source, tag + 4);
        Files.write(file.toPath(), partial);
        try (AswfReader reader = AswfReader.openLive(file.getPath())) {
            assertFalse(reader.ambiguousTail());
            assertEquals(1, reader.rowCount());
        }
        int unit = tag - sensor.length() + sensor.indexOf('V');
        assertEquals('V', partial[unit]);
        partial[unit] = 'A';
        rejectPartialTelemetry(file, partial, "sensor unit mismatch");
    }

    private static void acceptTornField(File file, byte[] partial) throws Exception {
        Files.write(file.toPath(), partial);
        try (AswfReader reader = AswfReader.openLive(file.getPath())) {
            assertFalse("ambiguous tail at " + partial.length, reader.ambiguousTail());
            reader.validateRecoveryTail();
            assertEquals(1, reader.rowCount());
            assertArrayEquals(new long[]{9, 3}, reader.readRow(0).counts);
        }
        try (AswfWriter.WriterSession recovered = AswfWriter.recover(file.getPath())) {
            assertEquals(1, recovered.rowCount());
            recovered.complete();
        }
        try (AswfReader reader = AswfReader.open(file.getPath())) {
            assertArrayEquals(new long[]{9, 3}, reader.readRow(0).counts);
        }
    }

    @Test public void tornMeasurementTagCannotSupplyItsMissingPredecessorOrDurationLater() throws Exception {
        for (int tag : new int[]{11, 12, 13, 14, 15, 19, 20}) {
            File file = new File(tmp.getRoot(), "measurement-" + tag);
            java.util.Map<Integer, byte[]> fields = new java.util.LinkedHashMap<>();
            int prerequisite = tag == 11 ? 2 : tag == 12 ? 0 : tag == 13 ? 12 : tag == 19 ? 17 : 1;
            if (prerequisite != 0) fields.put(prerequisite, prerequisite == 1 ? new byte[16]
                    : ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(1).array());
            int length = tag == 14 ? 8 : tag == 20 ? 1 : 4;
            fields.put(tag, new byte[length]);
            int row;
            try (AswfWriter.WriterSession writer = AswfWriter.createAppendOnly(file.getPath(), 2)) {
                writer.write(new long[]{9, 3}, 100);
                row = Math.toIntExact(file.length());
                writer.write(Spectrum.of(20000, 200, 1, 1, 0, new long[]{2, 1}, null, fields));
            }
            byte[] source = Files.readAllBytes(file.toPath());
            int at = source.length - 8 - length;
            assertEquals(tag, source[at]);
            ByteBuffer invalid = ByteBuffer.wrap(source.clone()).order(ByteOrder.LITTLE_ENDIAN);
            if (tag == 12) invalid.putLong(row + 24, 0);
            else {
                int before = at - (prerequisite == 1 ? 20 : 8);
                assertEquals(prerequisite, invalid.getShort(before));
                if (prerequisite == 1) {
                    // Remove the GPS field from the row, preserving a legal field area.
                    invalid.putInt(row + 4, invalid.getInt(row + 4) - 20);
                    invalid.putShort(row + 42, (short) (4 + length));
                    System.arraycopy(source, at, invalid.array(), before, 4 + length);
                } else if (prerequisite == 17) invalid.putShort(before, (short) 16);
                else invalid.putFloat(before + 4, 0);
            }
            for (int bytes = 1; bytes < 4 + length; bytes++) {
                acceptTornField(file, Arrays.copyOf(source, at + bytes));
                int end = at + bytes - (prerequisite == 1 ? 20 : 0);
                byte[] partial = Arrays.copyOf(invalid.array(), end);
                // One byte can still be the low byte of a different tag. v7 permits opaque fields.
                if (bytes == 1 || Codec.MAJOR == 7) acceptTornField(file, partial);
                else rejectPartialTelemetry(file, partial, "invalid v8 field relationship");
            }
        }
    }

    @Test public void tornNativeRowCannotStartTheLegacyOnlyFieldEvenWithoutItsValue() throws Exception {
        File file = new File(tmp.getRoot(), "native-legacy-field");
        try (AswfWriter.WriterSession writer = AswfWriter.createAppendOnly(file.getPath(), 2)) {
            writer.write(new long[]{9, 3}, 100);
            writer.write(Spectrum.of(20000, 200, 1, 1, 0, new long[]{2, 1}, null,
                    java.util.Collections.singletonMap(262, new byte[20])));
        }
        byte[] source = Files.readAllBytes(file.toPath());
        int tag = source.length - 28;
        assertEquals(262, ByteBuffer.wrap(source).order(ByteOrder.LITTLE_ENDIAN).getShort(tag));
        acceptTornField(file, Arrays.copyOf(source, tag + 1));
        source[tag + 1] = 0;
        for (int bytes : new int[]{2, 3, 4, 23})
            rejectPartialTelemetry(file, Arrays.copyOf(source, tag + bytes), "invalid ASWF6 fields");
    }

    @Test public void tornLegacyRowMustReserveBothFieldsBeforeTheFirstTagArrives() throws Exception {
        File file = new File(tmp.getRoot(), "legacy-required-size");
        org.json.JSONObject meta = new org.json.JSONObject().put("kind", "export").put("source", "aswf6")
                .put("recovered", true).put("recovery_reason", "truncated original");
        java.util.Map<Integer, byte[]> fields = new java.util.LinkedHashMap<>();
        fields.put(4, new byte[8]);
        fields.put(6, new byte[20]);
        int row;
        try (AswfWriter.WriterSession writer = AswfWriter.createAppendOnly(file.getPath(), meta, 2, null)) {
            writer.write(Spectrum.of(10000, 100, 1, 0, 0, new long[]{9, 3}, null, fields));
            row = Math.toIntExact(file.length());
            writer.write(Spectrum.of(20000, 100, 1, 1, 0, new long[]{2, 1}, null, fields));
        }
        byte[] source = Files.readAllBytes(file.toPath());
        int tag = source.length - 40;
        assertEquals(4, source[tag]);
        for (int end : new int[]{row + 7, row + 8, row + 40, row + 41, row + 42, row + 43, row + 44, tag}) {
            acceptTornField(file, Arrays.copyOf(source, end));
            for (int size : new int[]{0, 12, 24, 35, 37, 38, 39}) {
                // Until the codec arrives the remaining bytes could be part of the channel data.
                if (end <= row + 40 && tag - row - 44 + size >= 36 || end == tag && size == 0) continue;
                ByteBuffer bad = ByteBuffer.wrap(source.clone()).order(ByteOrder.LITTLE_ENDIAN);
                bad.putInt(row + 4, tag - row + size + 4).putShort(row + 42, (short) size);
                rejectPartialTelemetry(file, Arrays.copyOf(bad.array(), end),
                        end <= row + 40 ? "unverified partial row size" : "unverified partial payload");
            }
        }
        // Code 64 needs at least two bytes for this two-channel grid, in addition to the 36 TLV bytes.
        ByteBuffer group = ByteBuffer.wrap(source.clone()).order(ByteOrder.LITTLE_ENDIAN);
        group.put(row + 40, (byte) 64).putShort(row + 42, (short) 36);
        for (int end = row + 41; end <= row + 44; end++) {
            group.putInt(row + 4, 48 + 2 + 36);
            acceptTornField(file, Arrays.copyOf(group.array(), end));
            group.putInt(row + 4, 48 + 1 + 36);
            rejectPartialTelemetry(file, Arrays.copyOf(group.array(), end), "unverified partial payload");
        }
    }

    @Test public void liveRecoveryRefusesImpossibleTornFlagsOrCrcIncludingAfterBlockState() throws Exception {
        for (int rows : new int[]{1, 256, 512}) {
            File file = new File(tmp.getRoot(), "live-saturation-" + rows);
            try (AswfWriter.WriterSession writer = AswfWriter.createLive(file.getPath(), 2)) {
                for (int i = 0; i < rows; i++) writer.write(new long[]{9, 3}, 100);
                writer.write(Spectrum.of(20000, 200, 1, rows, 0, new long[2], null,
                        java.util.Collections.singletonMap(4, new byte[8])));
            }
            byte[] source = Files.readAllBytes(file.toPath());
            int tag = source.length - 16;
            assertEquals(4, source[tag]);
            for (int cut : new int[]{tag + 7, source.length - 3, source.length - 1}) {
                byte[] partial = Arrays.copyOf(source, cut);
                Files.write(file.toPath(), partial);
                try (AswfWriter.WriterSession writer = AswfWriter.recover(file.getPath())) {
                    assertEquals(rows, writer.rowCount());
                    assertTrue(writer.incompleteTailBytes() > 0);
                    writer.complete();
                }
                try (AswfReader reader = AswfReader.open(file.getPath())) {
                    assertArrayEquals(new long[]{9, 3}, reader.readRow(rows - 1).counts);
                }
                if (cut == tag + 7) partial[tag + 6] = 3;
                else partial[cut - 1] ^= 1;
                Files.write(file.toPath(), partial);
                try (AswfReader reader = AswfReader.openLive(file.getPath())) {
                    assertEquals(rows, reader.rowCount());
                    assertArrayEquals(new long[]{9, 3}, reader.readRow(rows - 1).counts);
                }
                IOException error = assertThrows(IOException.class, () -> {
                    try (AswfWriter.WriterSession ignored = AswfWriter.recover(file.getPath())) {
                        fail("unsafe recovery after " + rows + " rows at " + cut);
                    }
                });
                assertEquals(cut == tag + 7 ? "sat_ch" : "invalid partial CRC", error.getMessage());
                assertArrayEquals(partial, Files.readAllBytes(file.toPath()));
            }
        }
    }

    @Test public void liveRecoveryPreservesValidInlineGridPrefixesWithDifferentChannelCount() throws Exception {
        File file = new File(tmp.getRoot(), "live-inline-recovery");
        int row;
        try (AswfWriter.WriterSession writer = AswfWriter.createLive(file.getPath(), 2)) {
            writer.write(new long[]{9, 3}, 100);
            row = Math.toIntExact(file.length());
            writer.write(Spectrum.of(20000, 200, 1, 1, 255, new long[]{1, 2, 3, 5, 8, 13},
                    new double[]{0, 1}, null));
        }
        byte[] source = Files.readAllBytes(file.toPath());
        assertEquals(255, source[row + 41] & 255);
        for (int cut = row + 40; cut < source.length; cut++)
            acceptTornField(file, Arrays.copyOf(source, cut));
        byte[] damaged = Arrays.copyOf(source, source.length - 1);
        damaged[damaged.length - 1] ^= 1;
        Files.write(file.toPath(), damaged);
        IOException error = assertThrows(IOException.class, () -> {
            try (AswfWriter.WriterSession ignored = AswfWriter.recover(file.getPath())) {
                fail("bad CRC accepted for an inline grid");
            }
        });
        assertEquals("invalid partial CRC", error.getMessage());
        assertArrayEquals(damaged, Files.readAllBytes(file.toPath()));
    }

    private static void refuseLiveTail(File file, byte[] partial, String reason) throws Exception {
        Files.write(file.toPath(), partial);
        try (AswfReader reader = AswfReader.openLive(file.getPath())) {
            assertEquals(1, reader.rowCount());
            assertEquals(reason, assertThrows(IOException.class, reader::validateRecoveryTail).getMessage());
            assertArrayEquals(new long[]{9, 3}, reader.readRow(0).counts);
        }
        assertEquals(reason, assertThrows(IOException.class, () -> {
            try (AswfWriter.WriterSession ignored = AswfWriter.recover(file.getPath())) {
                fail("accepted unsafe tail: " + reason);
            }
        }).getMessage());
        assertArrayEquals(partial, Files.readAllBytes(file.toPath()));
    }

    @Test public void liveRecoveryUsesTheDeclaredGridForTornPayloadAndSaturationBounds() throws Exception {
        File file = new File(tmp.getRoot(), "live-grid-id");
        org.json.JSONObject meta = new org.json.JSONObject().put("kind", "export").put("source", "native")
                .put("grids", new org.json.JSONObject().put("1", new org.json.JSONObject().put("channels", 6)));
        int row;
        byte[] flags = new byte[8];
        flags[2] = 6;
        try (AswfWriter.WriterSession writer = AswfWriter.createLive(file.getPath(), meta, 2, null)) {
            writer.write(new long[]{9, 3}, 100);
            row = Math.toIntExact(file.length());
            writer.write(Spectrum.of(20000, 200, 1, 1, 1, new long[]{123, 32, 99, 22, 111, 12}, null,
                    java.util.Collections.singletonMap(4, flags)));
        }
        byte[] source = Files.readAllBytes(file.toPath());
        int tag = source.length - 16;
        assertEquals(1, source[row + 40]);
        assertEquals(1, source[row + 41]);
        assertEquals(4, source[tag]);
        for (int end : new int[]{row + 42, row + 43, row + 44, tag + 7, tag + 9}) {
            byte[] partial = Arrays.copyOf(source, end);
            acceptTornField(file, partial);
            partial[row + 41] = 2;
            refuseLiveTail(file, partial, "undeclared grid");
            if (end >= tag + 7) {
                partial[row + 41] = 1;
                partial[tag + 6] = 7;
                refuseLiveTail(file, partial, "sat_ch");
            }
        }
        byte[] wrongGrid = Arrays.copyOf(source, row + 44);
        wrongGrid[row + 41] = 0;
        refuseLiveTail(file, wrongGrid, "unverified partial payload");
    }

    @Test public void liveInlineRowMustLeaveRoomForTheGridEvenBeforeItsValueArrives() throws Exception {
        File file = new File(tmp.getRoot(), "inline-reservation");
        int row;
        try (AswfWriter.WriterSession writer = AswfWriter.createLive(file.getPath(), 2)) {
            writer.write(new long[]{9, 3}, 100);
            row = Math.toIntExact(file.length());
            writer.write(Spectrum.of(20000, 200, 1, 1, 255, new long[]{127, 65, 98, 32, 19, 255},
                    new double[0], null));
        }
        byte[] source = Files.readAllBytes(file.toPath());
        int tag = source.length - 13;
        assertEquals(9, source[tag]);
        assertEquals(1, source[row + 40]);
        for (int end : new int[]{row + 42, row + 43, row + 44, tag, tag + 8})
            acceptTornField(file, Arrays.copyOf(source, end));
        for (int cut = tag + 5; cut <= tag + 8; cut++) {
            acceptTornField(file, Arrays.copyOf(source, cut));
            for (int channels : new int[]{0, 5, 7, 65537}) {
                ByteBuffer bad = ByteBuffer.wrap(source.clone()).order(ByteOrder.LITTLE_ENDIAN);
                bad.putInt(tag + 4, channels);
                refuseLiveTail(file, Arrays.copyOf(bad.array(), cut), "invalid partial inline grid");
            }
        }
        for (int size : new int[]{0, 4, 8, 10, 11, 12}) {
            ByteBuffer bad = ByteBuffer.wrap(Arrays.copyOf(source, row + 44)).order(ByteOrder.LITTLE_ENDIAN);
            bad.putInt(row + 4, 48 + 6 + size).putShort(row + 42, (short) size);
            refuseLiveTail(file, bad.array(), "invalid partial inline grid");
        }
        ByteBuffer bad = ByteBuffer.wrap(Arrays.copyOf(source, row + 42)).order(ByteOrder.LITTLE_ENDIAN);
        bad.putInt(row + 4, 48 + 8);
        refuseLiveTail(file, bad.array(), "invalid partial inline grid");
    }

    @Test public void liveInlineFieldChecksPrefixCalibrationAndEarlierFlagsBeforeTheLastTag() throws Exception {
        File file = new File(tmp.getRoot(), "inline-fields");
        java.util.Map<Integer, byte[]> fields = new java.util.LinkedHashMap<>();
        fields.put(4, new byte[8]);
        fields.put(42, new byte[6]);
        try (AswfWriter.WriterSession writer = AswfWriter.createLive(file.getPath(), 2)) {
            writer.write(new long[]{9, 3}, 100);
            writer.write(Spectrum.of(20000, 200, 1, 1, 255, new long[]{1, 9, 123, 32, 99, 22},
                    new double[]{0, 1}, fields));
        }
        byte[] source = Files.readAllBytes(file.toPath());
        int tag = source.length - 4 - 10 - 25;
        assertEquals(4, source[tag - 12]);
        assertEquals(9, source[tag]);
        assertEquals(42, source[tag + 25]);
        for (int cut = tag - 11; cut < source.length - 4; cut++)
            acceptTornField(file, Arrays.copyOf(source, cut));
        for (int bytes : new int[]{2, 3, 4, 9, 17, 26}) {
            byte[] bad = Arrays.copyOf(source, tag + bytes);
            if (bytes == 2) {
                bad[tag] = 42;
                bad[tag + 1] = 0;
            } else if (bytes == 3) bad[tag + 2] = 6;
            else if (bytes == 4) bad[tag + 2] = 29;
            else if (bytes == 9) bad[tag + 8] = 1;
            else ByteBuffer.wrap(bad).order(ByteOrder.LITTLE_ENDIAN).putDouble(tag + 9, Double.NaN);
            refuseLiveTail(file, bad, "invalid partial inline grid");
        }
        byte[] flags = Arrays.copyOf(source, tag + 8);
        flags[tag - 6] = 7;
        refuseLiveTail(file, flags, "sat_ch");
    }

    @Test public void liveInlineLengthMatchesZeroRawAndGroupedPayloadBeforeGridData() throws Exception {
        for (int code : new int[]{0, 2, 4, 64}) {
            File file = new File(tmp.getRoot(), "inline-width-" + code);
            int row;
            long[] counts = new long[130];
            if (code == 64) counts[65] = 1;
            else if (code != 0) Arrays.fill(counts, code == 2 ? 300 : 90000);
            try (AswfWriter.WriterSession writer = AswfWriter.createLive(file.getPath(), 2)) {
                writer.write(new long[]{9, 3}, 100);
                row = Math.toIntExact(file.length());
                writer.write(Spectrum.of(20000, 200, 1, 1, 255, counts, new double[33], null));
            }
            byte[] source = Files.readAllBytes(file.toPath());
            assertEquals(code, source[row + 40] & 255);
            int fields = 9 + 33 * 8;
            assertEquals(fields, ByteBuffer.wrap(source).order(ByteOrder.LITTLE_ENDIAN).getShort(row + 42));
            int tag = source.length - 4 - fields;
            for (int cut : new int[]{row + 42, row + 43, row + 44, tag + 3, tag + 8, tag + 9, tag + 265})
                acceptTornField(file, Arrays.copyOf(source, cut));
            if (code == 0 || code == 64) {
                for (int channels : new int[]{0, 65537}) {
                    ByteBuffer bad = ByteBuffer.wrap(Arrays.copyOf(source, tag + 8)).order(ByteOrder.LITTLE_ENDIAN);
                    bad.putInt(tag + 4, channels);
                    refuseLiveTail(file, bad.array(), "invalid partial inline grid");
                }
            }
            if (code != 64) {
                for (int cut : new int[]{43, 44}) {
                    byte[] partial = Arrays.copyOf(source, row + cut);
                    partial[row + 42]--;
                    refuseLiveTail(file, partial, "invalid partial inline grid");
                }
            } else {
                byte[] malformed = Arrays.copyOf(source, tag + 8);
                malformed[row + 44] = 3;
                refuseLiveTail(file, malformed, "invalid G64 descriptor");
                ByteBuffer bad = ByteBuffer.wrap(Arrays.copyOf(source, row + 44)).order(ByteOrder.LITTLE_ENDIAN);
                bad.putInt(row + 4, 48 + 1 + fields);
                refuseLiveTail(file, bad.array(), "invalid partial inline grid");
            }
        }
    }

    @Test public void scanSwitchesBetweenInlineAndDefaultWidthsWithoutLeakingSparseIndices() throws Exception {
        File file = new File(tmp.getRoot(), "scan-grids");
        long[] packed = new long[129];
        Arrays.fill(packed, 0, 64, 65535);
        packed[20] = 0;
        packed[128] = 1;
        long[][] spectra = {packed, new long[129], {9, 3}, {0, 0}, packed, {0, 7}};
        try (AswfWriter.WriterSession writer = AswfWriter.createLive(file.getPath(), 2)) {
            for (int i = 0; i < spectra.length; i++) {
                boolean inline = spectra[i].length != 2;
                writer.write(Spectrum.of(1000L * i, 100, 1, i, inline ? 255 : 0, spectra[i],
                        inline ? new double[]{0, 1} : null, null));
            }
            writer.complete();
        }
        try (AswfReader reader = AswfReader.open(file.getPath())) {
            assertEquals(64, reader.readRow(0).code);
            int[] seen = {0};
            reader.scan(0, spectra.length, true, (row, indices, size) -> {
                long[] expected = spectra[seen[0]++];
                assertArrayEquals(expected, row.counts);
                if (indices == null) assertEquals(expected.length, size);
                else {
                    int used = 0;
                    for (int i = 0; i < expected.length; i++)
                        if (expected[i] != 0) assertEquals(i, indices[used++]);
                    assertEquals(used, size);
                }
            });
            assertEquals(spectra.length, seen[0]);
        }
    }

    @Test public void opaqueV7FieldsRoundTripWhileV8RejectsWrongSizesWithoutConsumingASequence() throws Exception {
        File file = new File(tmp.getRoot(), "wire-measurements");
        long[] counts = {9, 3};
        try (AswfWriter.WriterSession writer = AswfWriter.createAppendOnly(file.getPath(), 2)) {
            for (int id = 11; id <= 20; id++) {
                int index = id - 11;
                byte[] opaque = {(byte) id, 42};
                Spectrum row = Spectrum.of(10000L * (index + 1), 100, 1, index, 0, counts, null,
                        java.util.Collections.singletonMap(id, opaque));
                if (Codec.MAJOR == 7) writer.write(row);
                else {
                    byte[] before = Files.readAllBytes(file.toPath());
                    assertEquals("invalid v8 field length", assertThrows(IOException.class,
                            () -> writer.write(row)).getMessage());
                    assertEquals(index, writer.rowCount());
                    assertArrayEquals(before, Files.readAllBytes(file.toPath()));
                    // Tag 21 is still an extension and can use this same identity.
                    writer.write(Spectrum.of(row.endTicks, 100, 1, index, 0, counts, null,
                            java.util.Collections.singletonMap(21, opaque)));
                }
                assertEquals(index + 1, writer.rowCount());
            }
            writer.complete();
        }
        try (AswfReader reader = AswfReader.open(file.getPath())) {
            List<Spectrum> rows = reader.readAll();
            assertEquals(10, rows.size());
            for (int i = 0; i < rows.size(); i++) {
                Spectrum row = rows.get(i);
                assertEquals(i, row.sequence);
                assertArrayEquals(counts, row.counts);
                assertEquals(1, row.fields.size());
                assertArrayEquals(new byte[]{(byte) (i + 11), 42}, row.fields.get(Codec.MAJOR == 7 ? i + 11 : 21));
            }
        }
    }

    @Test public void truncatedMeasurementLengthsAreOpaqueOnlyInV7WithRoomForAnotherField() throws Exception {
        File file = new File(tmp.getRoot(), "measurement-lengths");
        java.util.Map<Integer, byte[]> fields = new java.util.LinkedHashMap<>();
        fields.put(1, new byte[16]);
        fields.put(2, ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(1).array());
        for (int id = 11; id <= 20; id++) {
            byte[] value = new byte[id == 14 ? 8 : id == 20 ? 1 : 4];
            if (id == 12 || id == 18) ByteBuffer.wrap(value).order(ByteOrder.LITTLE_ENDIAN).putFloat(1);
            fields.put(id, value);
        }
        fields.put(21, new byte[12]);
        try (AswfWriter.WriterSession writer = AswfWriter.createAppendOnly(file.getPath(), 2)) {
            writer.write(new long[]{9, 3}, 100);
            writer.write(Spectrum.of(20000, 200, 1, 1, 0, new long[2], null, fields));
        }
        byte[] source = Files.readAllBytes(file.toPath());
        int tag = source.length - 4;
        for (byte[] bytes : fields.values()) tag -= bytes.length + 4;
        for (java.util.Map.Entry<Integer, byte[]> field : fields.entrySet()) {
            int id = field.getKey();
            assertEquals(id, source[tag] & 255);
            if (id >= 11 && id <= 20) {
                for (int cut : new int[]{tag + 3, tag + 4}) {
                    byte[] partial = Arrays.copyOf(source, cut);
                    acceptTornField(file, partial);
                    partial[tag + 2] = 2;
                    if (Codec.MAJOR == 7) acceptTornField(file, partial);
                    else rejectPartialTelemetry(file, partial, "invalid partial TLV length");
                }
            }
            tag += 4 + field.getValue().length;
        }
    }

    @Test public void tornMeasurementRespectsTheWireVersionAndEarlierDosePrerequisite() throws Exception {
        File file = new File(tmp.getRoot(), "measurement-prefix");
        org.json.JSONObject meta = new org.json.JSONObject().put("kind", "export").put("source", "native")
                .put("fields", new org.json.JSONObject().put("16384", "org.example.custom.v1"));
        java.util.Map<Integer, byte[]> fields = new java.util.LinkedHashMap<>();
        fields.put(2, ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(1).array());
        fields.put(11, new byte[4]);
        fields.put(16384, new byte[8]);
        try (AswfWriter.WriterSession writer = AswfWriter.createAppendOnly(file.getPath(), meta, 2, null)) {
            writer.write(new long[]{9, 3}, 100);
            writer.write(Spectrum.of(20000, 200, 1, 1, 0, new long[]{2, 1}, null, fields));
        }
        byte[] source = Files.readAllBytes(file.toPath());
        int tag = source.length - 4 - 12;
        assertEquals(11, source[tag - 8]);
        assertEquals(2, source[tag - 16]);
        ByteBuffer partial = ByteBuffer.wrap(Arrays.copyOf(source, tag + 3)).order(ByteOrder.LITTLE_ENDIAN);
        partial.putFloat(tag - 12, 0);
        if (Codec.MAJOR == 8) {
            rejectPartialTelemetry(file, partial.array(), "invalid v8 field relationship");
            partial.putFloat(tag - 12, 1);
            rejectPartialTelemetry(file, partial.putFloat(tag - 4, Float.NaN).array(), "invalid v8 value");
        } else {
            // In v7 the same tag is opaque.
            partial.putFloat(tag - 4, Float.NaN);
            Files.write(file.toPath(), partial.array());
            try (AswfWriter.WriterSession recovered = AswfWriter.recover(file.getPath())) {
                assertEquals(1, recovered.rowCount());
                recovered.complete();
            }
        }
    }

    @Test public void tornTelemetryMustHavePossibleLengthsAndDeclaredPrivateTagsBeforeRecovery() throws Exception {
        File file = new File(tmp.getRoot(), "partial-telemetry");
        String path = file.getPath();
        org.json.JSONObject meta = new org.json.JSONObject().put("kind", "export").put("source", "native")
                .put("fields", new org.json.JSONObject().put("16384", "org.example.custom.v1"));
        java.util.Map<Integer, byte[]> fields = new java.util.LinkedHashMap<>();
        fields.put(2, new byte[4]);
        fields.put(16384, new byte[]{1, 2, 3, 4, 5, 6});
        int start;
        try (AswfWriter.WriterSession writer = AswfWriter.createAppendOnly(path, meta, 2, null)) {
            writer.write(new long[]{9, 3}, 100);
            start = Math.toIntExact(file.length());
            writer.write(Spectrum.of(20000, 200, 1, 1, 0, new long[]{2, 1}, null, fields));
        }
        byte[] source = Files.readAllBytes(file.toPath());
        int tag = source.length - 4 - 10;
        ByteBuffer valid = ByteBuffer.wrap(source).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(2, valid.getShort(tag - 8));
        assertEquals(16384, valid.getShort(tag));
        for (int end = tag - 7; end < source.length; end++) {
            byte[] partial = Arrays.copyOf(source, end);
            Files.write(file.toPath(), partial);
            try (AswfWriter.WriterSession recovered = AswfWriter.recover(path)) {
                assertEquals(1, recovered.rowCount());
                assertEquals(end - start, recovered.incompleteTailBytes());
                recovered.complete();
            }
            try (AswfReader reader = AswfReader.open(path)) {
                assertEquals(1, reader.readAll().size());
                assertArrayEquals(new long[]{9, 3}, reader.readRow(0).counts);
            }
        }
        for (int id : new int[]{0, 2, 9, 10, 0x8002, 0x8009, 0x800a, 16385}) {
            ByteBuffer damaged = ByteBuffer.wrap(Arrays.copyOf(source, tag + 2)).order(ByteOrder.LITTLE_ENDIAN);
            damaged.putShort(tag, (short) id);
            rejectPartialTelemetry(file, damaged.array(), "invalid partial TLV tag");
        }
        for (int header : new int[]{tag - 8, tag}) {
            for (int length : new int[]{3, 7, 260}) {
                int bytes = length > 255 ? 4 : 3;
                ByteBuffer damaged = ByteBuffer.wrap(Arrays.copyOf(source, header + bytes)).order(ByteOrder.LITTLE_ENDIAN);
                damaged.put(header + 2, (byte) length);
                if (bytes == 4) damaged.put(header + 3, (byte) (length >>> 8));
                rejectPartialTelemetry(file, damaged.array(), "invalid partial TLV length");
            }
        }
    }

    private static void rejectPartialTelemetry(File file, byte[] partial, String message) throws Exception {
        Files.write(file.toPath(), partial);
        try (AswfReader reader = AswfReader.openLive(file.getPath())) {
            assertTrue(reader.ambiguousTail());
            assertEquals(1, reader.rowCount());
            assertArrayEquals(new long[]{9, 3}, reader.readRow(0).counts);
        }
        assertEquals(message, assertThrows(IOException.class, () -> AswfWriter.recover(file.getPath())).getMessage());
        assertArrayEquals(partial, Files.readAllBytes(file.toPath()));
    }

    @Test public void appendOnlyIdentityAndPartialRowsMustBeValidBeforeRecovery() throws Exception {
        File file = new File(tmp.getRoot(), "partial-row");
        String path = file.getPath();
        int at;
        try (AswfWriter.WriterSession writer = AswfWriter.createAppendOnly(path,
                new org.json.JSONObject().put("kind", "export").put("source", "native"), 67, null)) {
            writer.write(new long[67], 100);
            at = (int) file.length();
            long[] counts = new long[67];
            counts[1] = 90000;
            writer.write(counts, 200);
        }
        byte[] source = Files.readAllBytes(file.toPath());
        int metadata = ByteBuffer.wrap(source).order(ByteOrder.LITTLE_ENDIAN).getInt(8);
        String json = new String(source, 32, metadata, java.nio.charset.StandardCharsets.UTF_8);
        String id = new org.json.JSONObject(json).getString("record_id");
        for (String invalid : new String[]{json.replace(id, "Z" + id.substring(1)), json.replace("record_id", "record_ix")}) {
            byte[] data = source.clone();
            byte[] bytes = invalid.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            assertEquals(metadata, bytes.length);
            System.arraycopy(bytes, 0, data, 32, metadata);
            CRC32 crc = new CRC32();
            crc.update(data, 0, 28);
            crc.update(data, 32, metadata);
            ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).putInt(28, (int) crc.getValue());
            Files.write(file.toPath(), data);
            assertEquals("invalid record_id", assertThrows(IOException.class, () -> AswfReader.openLive(path)).getMessage());
            assertThrows(IOException.class, () -> AswfWriter.recover(path));
            assertArrayEquals(data, Files.readAllBytes(file.toPath()));
        }
        assertEquals(64, source[at + 40] & 255);
        assertEquals(129, source[at + 44] & 255);
        for (int length : new int[]{7, 40, 46}) {
            byte[] partial = Arrays.copyOf(source, at + length);
            ByteBuffer data = ByteBuffer.wrap(partial).order(ByteOrder.LITTLE_ENDIAN);
            String reason;
            if (length == 7) {
                partial[at + 4] = 49; // One byte cannot encode this grid or a TLV.
                reason = "unverified partial row size";
            } else if (length == 40) {
                data.putInt(at + 36, 0);
                reason = "duplicate partial identity";
            } else {
                data.putInt(at + 4, 48 + 3); // Sparse count requires four more bytes before the last group.
                reason = "invalid partial G64 length";
            }
            Files.write(file.toPath(), partial);
            try (AswfReader reader = AswfReader.openLive(path)) {
                assertTrue(reader.ambiguousTail());
                assertEquals(1, reader.rowCount());
                assertEquals(100, reader.readRow(0).durationUs);
            }
            assertEquals(reason, assertThrows(IOException.class, () -> AswfWriter.recover(path)).getMessage());
            assertArrayEquals(partial, Files.readAllBytes(file.toPath()));
        }
    }

    @Test public void failedTailTruncationRequiresReopenAndKeepsTheLastCompleteImage() throws Exception {
        File file = new File(tmp.getRoot(), "read-only-tail");
        String path = file.getPath();
        try (AswfWriter.WriterSession writer = AswfWriter.createAppendOnly(path, 2)) {
            writer.write(new long[]{11, 12}, 200);
            writer.complete();
        }
        byte[] closed = Files.readAllBytes(file.toPath());
        try (AswfWriter.WriterSession writer = AswfWriter.resume(path)) {
            writer.write(new long[]{13, 14}, 300);
        }
        try (RandomAccessFile tail = new RandomAccessFile(file, "rw")) {
            tail.setLength(tail.length() - 2);
        }
        byte[] interrupted = Files.readAllBytes(file.toPath());
        try (AswfWriter.WriterSession writer = AswfWriter.recover(path);
             RandomAccessFile readOnly = new RandomAccessFile(file, "r")) {
            // Simulate losing write access between verification and truncation.
            java.lang.reflect.Field out = AswfWriter.WriterSession.class.getDeclaredField("out");
            out.setAccessible(true);
            out.set(writer, readOnly.getChannel());
            assertThrows(java.nio.channels.NonWritableChannelException.class, writer::complete);
            assertThrows(IOException.class, writer::complete);
            assertThrows(IOException.class, () -> writer.write(new long[]{15, 16}, 400));
            assertEquals(1, writer.rowCount());
            assertEquals(interrupted.length - closed.length, writer.incompleteTailBytes());
        }
        assertArrayEquals(interrupted, Files.readAllBytes(file.toPath()));
        try (AswfWriter.WriterSession writer = AswfWriter.recover(path)) {
            writer.complete();
        }
        assertArrayEquals(closed, Files.readAllBytes(file.toPath()));
    }

    @Test public void differentialSnapshotMustUseItsOwnFullBaseAndCanonicalSpans() throws Exception {
        File file = new File(tmp.getRoot(), "differential-block");
        try (AswfWriter.WriterSession writer = AswfWriter.openRawHeader(file.getPath(),
                "{\"kind\":\"export\",\"source\":\"native\"}", 2, 4, 15, 0, null)) {
            for (int i = 0; i < 769; i++) {
                writer.write(Spectrum.of(10000L * i, 100, i + 1, 0, 0,
                        new long[]{i, 1}, null, java.util.Collections.emptyMap()));
            }
            writer.complete();
        }
        try (AswfReader reader = AswfReader.open(file.getPath())) {
            assertEquals(769, reader.readAll().size());
            assertEquals(768, reader.readRow(768).counts[0]);
        }
        byte[] source = Files.readAllBytes(file.toPath());
        for (String fault : new String[]{"self", "before", "zero", "future", "unlinked", "chain", "short", "large", "noncanonical"}) {
            ByteBuffer b = ByteBuffer.wrap(source.clone()).order(ByteOrder.LITTLE_ENDIAN);
            int block = Math.toIntExact(b.getLong(newest(b) + 32)), image = block + 32;
            assertEquals('D', b.get(image));
            int base = Math.toIntExact(b.getLong(image + 60));
            int prefix = b.getInt(image + 68);
            assertTrue(prefix > 21);
            String message;
            switch (fault) {
                case "self":
                    b.putLong(image + 60, block);
                    message = "invalid DIF" + Codec.MAJOR + " reference";
                    break;
                case "before":
                    b.putLong(image + 60, 0);
                    message = "invalid base address";
                    break;
                case "zero":
                    b.putLong(image + 60, 32 + b.getInt(8) + 96);
                    message = "unrelated base block";
                    break;
                case "future":
                case "unlinked":
                    // Point inside a previous row, not at a block reached through the skip links.
                    int fake = block - 40;
                    b.putLong(image + 60, fake);
                    b.putLong(fake + 4, fault.equals("future") ? 4 : 1);
                    message = "unrelated base block";
                    break;
                case "chain":
                    b.putLong(image + 60, b.getLong(block + 12));
                    message = "chained state reference";
                    break;
                case "short":
                    b.putInt(image + 68, 20).putInt(image + 72, 0);
                    message = "invalid snapshot spans";
                    break;
                case "large":
                    b.putInt(image + 72, Integer.MAX_VALUE);
                    message = "invalid snapshot spans";
                    break;
                default:
                    b.putInt(image + 68, prefix - 1);
                    b.put(image + 76, b.get(base + 32 + 60 + prefix - 1));
                    message = "noncanonical snapshot difference";
            }
            checksum(b, image, image + b.getInt(image + 4) - 4);
            rejectLive(file, b, message);
            assertThrows(IOException.class, () -> AswfWriter.recover(file.getPath()));
            assertArrayEquals(b.array(), Files.readAllBytes(file.toPath()));
        }
    }

    @Test public void validIndexChecksumCannotAuthorizeOutOfRangeRows() throws Exception {
        File file = new File(tmp.getRoot(), "bad-index");
        try (AswfWriter.WriterSession writer = AswfWriter.open(file.getPath(), 2)) {
            for (int i = 0; i < 3; i++) writer.write(new long[]{i, 1}, 100);
            writer.complete();
        }
        byte[] source = Files.readAllBytes(file.toPath());
        int footer = source.length - 40;
        ByteBuffer valid = ByteBuffer.wrap(source).order(ByteOrder.LITTLE_ENDIAN);
        int index = Math.toIntExact(valid.getLong(footer + 16));
        long first = valid.getLong(index), last = valid.getLong(index + 16);
        for (long offset : new long[]{Long.MIN_VALUE, first - 1, last - 47, last, last + 1, Long.MAX_VALUE}) {
            ByteBuffer data = ByteBuffer.wrap(source.clone()).order(ByteOrder.LITTLE_ENDIAN);
            data.putLong(index + 8, offset);
            CRC32 crc = new CRC32();
            crc.update(data.array(), index, footer - index);
            data.putInt(footer + 24, (int) crc.getValue());
            checksum(data, footer, footer + 36);
            Files.write(file.toPath(), data.array());
            try (AswfReader reader = AswfReader.open(file.getPath())) {
                int row = offset > index ? 0 : 1;
                assertEquals("bad row offsets", assertThrows(IOException.class, () -> reader.readRow(row)).getMessage());
                assertThrows(IOException.class, () -> reader.readSlice(row, row + 1, ignored -> fail()));
                assertThrows(IOException.class, reader::readAll);
                assertArrayEquals(new long[]{2, 1}, reader.readRow(2).counts);
            }
        }
    }

    @Test public void liveSnapshotCannotSilentlyShortenItsFinalRowAfterOpening() throws Exception {
        for (boolean checkpoint : new boolean[]{true, false}) {
            File file = new File(tmp.getRoot(), "changed-row-" + checkpoint);
            File shorter = new File(tmp.getRoot(), "shorter-row-" + checkpoint);
            for (File target : new File[]{file, shorter}) {
                try (AswfWriter.WriterSession writer = AswfWriter.createLive(target.getPath(), 2)) {
                    writer.write(new long[]{1, 2}, 100);
                    writer.write(target == file ? new long[]{70000, 80000} : new long[2], 200);
                    if (checkpoint) writer.syncCheckpoint();
                }
            }
            byte[] replacement = Files.readAllBytes(shorter.toPath());
            assertTrue(replacement.length < file.length());
            try (AswfReader reader = AswfReader.openLive(file.getPath());
                 RandomAccessFile changed = new RandomAccessFile(file, "rw")) {
                assertEquals(2, reader.rowCount());
                assertArrayEquals(new long[]{70000, 80000}, reader.readRow(1).counts);
                changed.write(replacement);
                assertEquals(checkpoint ? "checkpoint does not match row chain" : "live end mismatch",
                        assertThrows(IOException.class, () -> reader.readRow(1)).getMessage());
                assertArrayEquals(new long[]{1, 2}, reader.readRow(0).counts);
            }
        }
    }

    @Test public void appendOnlyTornBlockAndCloseCanRestoreExactlyThePublishedBytes() throws Exception {
        File file = new File(tmp.getRoot(), "boundary.aswf");
        String path = file.getPath();
        int block, state;
        try (AswfWriter.WriterSession writer = AswfWriter.createAppendOnly(path, 2)) {
            for (int i = 0; i < 256; i++) writer.write(new long[]{i, 1}, i + 1);
            block = Math.toIntExact(file.length());
            assertEquals(256, writer.confirmedRowCount());
            writer.write(new long[]{777, 5}, 400);
            state = Math.toIntExact(file.length());
            writer.complete();
        }
        byte[] source = Files.readAllBytes(file.toPath());
        int image = block + 32;
        int row = image + ByteBuffer.wrap(source).order(ByteOrder.LITTLE_ENDIAN).getInt(image + 4);
        assertTrue(row >= image + 64 && row + 48 <= state);
        assertTrue(state + 64 + 48 <= source.length);
        for (int cut : new int[]{block + 1, image - 1, image, image + 1, row - 1, row,
                state + 1, source.length - 49, source.length - 48, source.length - 1}) {
            byte[] partial = Arrays.copyOf(source, cut);
            Files.write(file.toPath(), partial);
            boolean needsRow = cut <= row;
            int rows = needsRow ? 256 : 257;
            int pending = cut - (needsRow ? block : state);
            assertThrows(IOException.class, () -> AswfReader.open(path));
            try (AswfReader reader = AswfReader.openLive(path)) {
                assertFalse(reader.isComplete());
                assertFalse(reader.ambiguousTail());
                assertEquals(256, reader.confirmedRowCount());
                assertEquals(rows, reader.rowCount());
                assertEquals(pending, reader.incompleteTailBytes());
                assertArrayEquals(new long[]{255, 1}, reader.readRow(255).counts);
            }
            assertArrayEquals(partial, Files.readAllBytes(file.toPath()));
            try (AswfWriter.WriterSession writer = AswfWriter.recover(path)) {
                assertEquals(rows, writer.rowCount());
                assertEquals(pending, writer.incompleteTailBytes());
                if (needsRow) writer.write(new long[]{777, 5}, 400);
                writer.complete();
                assertEquals(257, writer.confirmedRowCount());
            }
            assertArrayEquals("cut " + cut, source, Files.readAllBytes(file.toPath()));
            try (AswfReader reader = AswfReader.open(path)) {
                assertEquals(257, reader.readAll().size());
                assertArrayEquals(new long[]{777, 5}, reader.readRow(256).counts);
            }
        }
        // A conflicting prefix is not a torn write and must never be truncated.
        for (int offset : new int[]{block + 1, image + 7, row - 2, state + 9, source.length - 2}) {
            byte[] conflict = Arrays.copyOf(source, offset + 1);
            conflict[offset] ^= 1;
            Files.write(file.toPath(), conflict);
            try (AswfReader reader = AswfReader.openLive(path)) {
                assertTrue(reader.ambiguousTail());
                assertEquals(256, reader.confirmedRowCount());
                assertEquals(offset < row ? 256 : 257, reader.rowCount());
            }
            assertThrows(IOException.class, () -> AswfWriter.recover(path));
            assertArrayEquals(conflict, Files.readAllBytes(file.toPath()));
        }
    }

    @Test public void emptyAppendOnlyCloseCannotBeExtendedByAnUnverifiedTail() throws Exception {
        File file = new File(tmp.getRoot(), "empty-close.aswf");
        String path = file.getPath();
        try (AswfWriter.WriterSession writer = AswfWriter.createAppendOnly(path, 2)) {
            writer.complete();
        }
        byte[] valid = Files.readAllBytes(file.toPath());
        try (AswfReader reader = AswfReader.open(path)) {
            assertTrue(reader.isComplete());
            assertTrue(reader.readAll().isEmpty());
        }
        for (byte next : new byte[]{'B', 'S', 0}) {
            byte[] conflict = Arrays.copyOf(valid, valid.length + 1);
            conflict[valid.length] = next;
            Files.write(file.toPath(), conflict);
            assertEquals("bytes after empty close", assertThrows(IOException.class,
                    () -> AswfReader.open(path)).getMessage());
            try (AswfReader reader = AswfReader.openLive(path)) {
                assertTrue(reader.ambiguousTail());
                assertFalse(reader.isComplete());
                assertEquals(0, reader.rowCount());
                assertEquals(1, reader.incompleteTailBytes());
            }
            assertThrows(IOException.class, () -> AswfWriter.recover(path));
            assertArrayEquals(conflict, Files.readAllBytes(file.toPath()));
        }
    }

    @Test public void tornBlockStateAtRow257MustMatchThePublishedPrefix() throws Exception {
        File file = new File(tmp.getRoot(), "torn-state.aswf");
        String path = file.getPath();
        int boundary;
        try (AswfWriter.WriterSession writer = AswfWriter.createLive(path, 2)) {
            for (int i = 0; i < 256; i++) writer.write(new long[]{i, 1}, i + 1);
            writer.syncCheckpoint();
            assertEquals(256, writer.confirmedRowCount());
            boundary = (int) file.length();
            writer.write(new long[]{777, 5}, 400);
        }
        byte[] source = Files.readAllBytes(file.toPath());
        int image = boundary + 32;
        int length = ByteBuffer.wrap(source).order(ByteOrder.LITTLE_ENDIAN).getInt(image + 4);
        assertTrue(length >= 64 && image + length + 48 <= source.length);
        for (int cut : new int[]{boundary + 1, image, image + 1, image + 7, image + 8,
                image + length - 1, image + length, image + length + 4}) {
            Files.write(file.toPath(), Arrays.copyOf(source, cut));
            try (AswfReader reader = AswfReader.openLive(path)) {
                assertEquals(256, reader.rowCount());
                assertEquals(256, reader.confirmedRowCount());
                assertEquals(cut - boundary, reader.incompleteTailBytes());
                assertArrayEquals(new long[]{255, 1}, reader.readRow(255).counts);
            }
            try (AswfWriter.WriterSession writer = AswfWriter.recover(path)) {
                assertEquals(256, writer.rowCount());
                writer.write(new long[]{123, 7}, 300);
                writer.complete();
            }
            try (AswfReader reader = AswfReader.open(path)) {
                assertEquals(257, reader.readAll().size());
                assertArrayEquals(new long[]{255, 1}, reader.readRow(255).counts);
                assertArrayEquals(new long[]{123, 7}, reader.readRow(256).counts);
            }
        }
        for (boolean delta : new boolean[]{false, true}) {
            for (int size : new int[]{delta ? 83 : 63, WriterState.MAX_BYTES + 1}) {
                byte[] damaged = Arrays.copyOf(source, image + 8);
                if (delta) {
                    damaged[image] = 'D';
                    damaged[image + 1] = 'I';
                    damaged[image + 2] = 'F';
                }
                ByteBuffer.wrap(damaged).order(ByteOrder.LITTLE_ENDIAN).putInt(image + 4, size);
                Files.write(file.toPath(), damaged);
                assertEquals("invalid pending state header",
                        assertThrows(IOException.class, () -> AswfReader.openLive(path)).getMessage());
                assertThrows(IOException.class, () -> AswfWriter.recover(path));
                assertArrayEquals(damaged, Files.readAllBytes(file.toPath()));
            }
        }
        for (int offset : new int[]{boundary, boundary + 31, image, image + 4, image + 9, image + length - 2}) {
            byte[] damaged = Arrays.copyOf(source, image + length - 1);
            damaged[offset] ^= 1;
            Files.write(file.toPath(), damaged);
            assertThrows("position " + offset, IOException.class, () -> AswfWriter.recover(path));
            assertArrayEquals(damaged, Files.readAllBytes(file.toPath()));
        }
    }

    @Test public void tornMixedWidthGroupsAreRecoverableOnlyForPossiblePayloads() throws Exception {
        File file = new File(tmp.getRoot(), "packed-widths");
        int[] widths = {0, 1, 2, 4, 8, 16, 32};
        long[] counts = new long[widths.length * 64];
        for (int i = 0; i < widths.length; i++)
            Arrays.fill(counts, i * 64, (i + 1) * 64, (1L << widths[i]) - 1);
        int start;
        try (AswfWriter.WriterSession writer = AswfWriter.createAppendOnly(file.getPath(), counts.length)) {
            writer.write(new long[counts.length], 100);
            start = Math.toIntExact(file.length());
            writer.write(Spectrum.of(3000, 200, 1, 1, 0, counts, null,
                    java.util.Collections.singletonMap(5, new byte[8])));
        }
        byte[] source = Files.readAllBytes(file.toPath());
        assertEquals(64, source[start + 40] & 255);
        int at = start + 44;
        List<Integer> cuts = new ArrayList<>();
        for (int width : widths) {
            assertEquals(width, source[at] & 255);
            cuts.add(++at);
            if (width > 0) {
                at += width * 8;
                cuts.add(at - 1);
                cuts.add(at);
            }
        }
        assertEquals(source.length - 4 - 12, at);
        for (int cut : cuts) {
            Files.write(file.toPath(), Arrays.copyOf(source, cut));
            try (AswfWriter.WriterSession writer = AswfWriter.recover(file.getPath())) {
                assertEquals(1, writer.rowCount());
                assertEquals(cut - start, writer.incompleteTailBytes());
                writer.write(counts, 200);
                writer.complete();
            }
            try (AswfReader reader = AswfReader.open(file.getPath())) {
                assertEquals(2, reader.rowCount());
                assertArrayEquals(counts, reader.readRow(1).counts);
            }
        }
        for (int delta : new int[]{-1, 1}) {
            ByteBuffer bad = ByteBuffer.wrap(Arrays.copyOf(source, at)).order(ByteOrder.LITTLE_ENDIAN);
            bad.putInt(start + 4, bad.getInt(start + 4) + delta);
            Files.write(file.toPath(), bad.array());
            assertEquals("invalid partial G64 length",
                    assertThrows(IOException.class, () -> AswfWriter.recover(file.getPath())).getMessage());
            assertArrayEquals(bad.array(), Files.readAllBytes(file.toPath()));
        }
    }

    @Test public void partialRawRowsKeepTheLastGoodIdentityAndRequireAnExactCrcPrefix() throws Exception {
        for (int width : new int[]{1, 2, 4}) {
            File file = new File(tmp.getRoot(), "raw-width-" + width);
            long value = (1L << (width * 8)) - 1;
            long[] counts = {value, value, value};
            int start;
            try (AswfWriter.WriterSession writer = AswfWriter.createAppendOnly(file.getPath(), 3)) {
                writer.write(new long[]{1, 2, 3}, 100);
                start = Math.toIntExact(file.length());
                writer.write(counts, 200);
            }
            byte[] valid = Files.readAllBytes(file.toPath());
            assertEquals(width, valid[start + 40] & 255);
            for (int end : new int[]{start + 7, start + 41, start + 43, start + 44,
                    valid.length - 4, valid.length - 3, valid.length - 2, valid.length - 1}) {
                byte[] partial = Arrays.copyOf(valid, end);
                Files.write(file.toPath(), partial);
                try (AswfWriter.WriterSession writer = AswfWriter.recover(file.getPath())) {
                    assertEquals(1, writer.rowCount());
                    assertEquals(0, writer.lastSequence());
                    assertEquals(end - start, writer.incompleteTailBytes());
                }
                assertArrayEquals(partial, Files.readAllBytes(file.toPath()));
                if (end > valid.length - 4) {
                    partial[end - 1] ^= 1;
                    Files.write(file.toPath(), partial);
                    assertEquals("invalid partial CRC", assertThrows(IOException.class,
                            () -> AswfWriter.recover(file.getPath())).getMessage());
                    assertArrayEquals(partial, Files.readAllBytes(file.toPath()));
                }
            }
        }
    }

    @Test public void tornTwoChannelGroupRejectsImpossibleLengthBeforeTheTlvLengthArrives() throws Exception {
        File file = new File(tmp.getRoot(), "g64-prefix");
        int start;
        try (AswfWriter.WriterSession writer = AswfWriter.createAppendOnly(file.getPath(), 2)) {
            writer.write(new long[]{9, 3}, 100);
            start = Math.toIntExact(file.length());
            writer.write(new long[]{1, 0}, 200);
        }
        byte[] source = Files.readAllBytes(file.toPath());
        for (int cut = 41; cut <= 44; cut++) {
            for (int length : new int[]{2, 3, 4, 5}) {
                byte[] partial = Arrays.copyOf(source, start + cut);
                ByteBuffer.wrap(partial).order(ByteOrder.LITTLE_ENDIAN).putInt(start + 4, 48 + length);
                partial[start + 40] = 64;
                Files.write(file.toPath(), partial);
                try (AswfReader reader = AswfReader.openLive(file.getPath())) {
                    assertEquals(1, reader.rowCount());
                    assertEquals("cut=" + cut + " length=" + length, length == 4, reader.ambiguousTail());
                }
                if (length == 4) {
                    assertThrows(IOException.class, () -> AswfWriter.recover(file.getPath()));
                    assertArrayEquals(partial, Files.readAllBytes(file.toPath()));
                }
            }
        }
    }

    @Test public void sparseTailMustLeaveRoomForWholeCountsAndEveryRemainingGroup() throws Exception {
        for (int channels : new int[]{64, 65}) {
            File file = new File(tmp.getRoot(), "sparse-tail-" + channels);
            int start;
            try (AswfWriter.WriterSession writer = AswfWriter.createAppendOnly(file.getPath(), channels)) {
                writer.write(new long[channels], 100);
                start = Math.toIntExact(file.length());
                long[] counts = new long[channels];
                counts[0] = 0x01020304;
                counts[63] = 2;
                writer.write(counts, 200);
            }
            byte[] complete = Files.readAllBytes(file.toPath());
            assertEquals(64, complete[start + 40] & 255);
            assertEquals(130, complete[start + 44] & 255);
            for (int extra : new int[]{0, 1, 2, 3, 4, 5, 8, 9, 14, 15}) {
                // Only the descriptor survived. The missing entries can each carry zero or four extra bytes.
                byte[] partial = Arrays.copyOf(complete, start + 45);
                ByteBuffer.wrap(partial).order(ByteOrder.LITTLE_ENDIAN).putInt(start + 4, 48 + 3 + extra);
                boolean possible = channels == 64 ? extra <= 8 && extra % 4 == 0 : extra <= 14 && extra % 4 != 0;
                Files.write(file.toPath(), partial);
                try (AswfReader reader = AswfReader.openLive(file.getPath())) {
                    assertEquals(1, reader.rowCount());
                    assertEquals(channels + " channels, extra=" + extra, !possible, reader.ambiguousTail());
                    assertEquals(100, reader.readRow(0).durationUs);
                }
                if (!possible) {
                    assertThrows(IOException.class, () -> AswfWriter.recover(file.getPath()));
                    assertArrayEquals(partial, Files.readAllBytes(file.toPath()));
                }
            }
            // A G64 row must save at least one byte compared with four raw bytes per channel.
            for (int payload : new int[]{1, channels * 4}) {
                byte[] partial = Arrays.copyOf(complete, start + 44);
                ByteBuffer.wrap(partial).order(ByteOrder.LITTLE_ENDIAN).putInt(start + 4, 48 + payload);
                Files.write(file.toPath(), partial);
                try (AswfReader reader = AswfReader.openLive(file.getPath())) {
                    assertTrue(reader.ambiguousTail());
                    assertEquals(1, reader.rowCount());
                }
                assertThrows(IOException.class, () -> AswfWriter.recover(file.getPath()));
                assertArrayEquals(partial, Files.readAllBytes(file.toPath()));
            }
        }
    }

    @Test public void groupSuffixLengthsMatchAllPackedWidthsAndSparseCountCombinations() {
        // Enumerate the wire encodings independently of the constant-time recovery check.
        for (int channels = 0; channels <= 130; channels++) {
            java.util.BitSet sizes = new java.util.BitSet();
            sizes.set(0);
            for (int base = 0; base < channels; base += 64) {
                int width = Math.min(64, channels - base);
                java.util.BitSet group = new java.util.BitSet();
                for (int bits : new int[]{0, 1, 2, 4, 8, 16, 32}) group.set(1 + (width * bits + 7) / 8);
                for (int entries = 1; entries <= width; entries++)
                    for (int extended = 0; extended <= entries; extended++) group.set(1 + entries + 4 * extended);
                java.util.BitSet next = new java.util.BitSet();
                for (int i = sizes.nextSetBit(0); i >= 0; i = sizes.nextSetBit(i + 1))
                    for (int j = group.nextSetBit(0); j >= 0; j = group.nextSetBit(j + 1)) next.set(i + j);
                sizes = next;
            }
            for (int pending : new int[]{0, 1, 2, 63, 64}) {
                java.util.BitSet expected = new java.util.BitSet();
                for (int i = sizes.nextSetBit(0); i >= 0; i = sizes.nextSetBit(i + 1))
                    for (int extended = 0; extended <= pending; extended++) expected.set(i + pending + 4 * extended);
                for (int n = 0; n <= expected.length() + 4; n++)
                    if (expected.get(n) != Codec.Reader.possibleGroupSuffix(n, channels, pending))
                        fail("channels=" + channels + " pending=" + pending + " bytes=" + n);
            }
        }
    }

    @Test public void partialSparseAndPackedGroupsPreserveThePrefixButRejectImpossibleEntries() throws Exception {
        File file = new File(tmp.getRoot(), "sparse-tail.aswf");
        String path = file.getPath();
        int at;
        long[] counts = new long[67];
        counts[3] = 70000;
        counts[23] = 1;
        counts[64] = counts[65] = counts[66] = 1;
        try (AswfWriter.WriterSession writer = AswfWriter.createAppendOnly(path, counts.length)) {
            writer.write(new long[counts.length], 100);
            at = (int) file.length();
            writer.write(Spectrum.of(1200, 200, 1, 1, 0, counts, null,
                    java.util.Collections.singletonMap(5, new byte[8])));
        }
        byte[] source = Files.readAllBytes(file.toPath());
        int payload = at + 44;
        assertEquals(64, source[at + 40] & 255);
        assertEquals(130, source[payload] & 255);
        assertEquals(195, source[payload + 1] & 255);
        assertEquals(23, source[payload + 6] & 255);
        assertEquals(1, source[payload + 7]);
        assertEquals(7, source[payload + 8]);
        for (int i = 0; i <= 9; i++) {
            byte[] partial = Arrays.copyOf(source, payload + i);
            Files.write(file.toPath(), partial);
            try (AswfWriter.WriterSession recovered = AswfWriter.recover(path)) {
                assertEquals(1, recovered.rowCount());
                recovered.write(new long[counts.length], 300);
                recovered.complete();
            }
            try (AswfReader reader = AswfReader.open(path)) {
                assertEquals(2, reader.readAll().size());
                assertEquals(100, reader.readRow(0).durationUs);
                assertEquals(300, reader.readRow(1).durationUs);
            }
        }
        for (int offset : new int[]{1, 2, 6, 8}) {
            byte[] bad = Arrays.copyOf(source, payload + 9);
            if (offset == 1) bad[payload + 1] = (byte) 255;
            if (offset == 2) ByteBuffer.wrap(bad).order(ByteOrder.LITTLE_ENDIAN).putInt(payload + 2, 3);
            if (offset == 6) bad[payload + 6] = 3;
            if (offset == 8) bad[payload + 8] |= (byte) 128;
            Files.write(file.toPath(), bad);
            try (AswfReader reader = AswfReader.openLive(path)) {
                assertTrue(reader.ambiguousTail());
                assertEquals(1, reader.rowCount());
                assertEquals(100, reader.readRow(0).durationUs);
            }
            assertThrows(IOException.class, () -> AswfWriter.recover(path));
            assertArrayEquals(bad, Files.readAllBytes(file.toPath()));
        }
    }

    @Test public void rereadingChangedTelemetryNeverDeliversAnUnverifiedDuplicate() throws Exception {
        File file = new File(tmp.getRoot(), "duplicate-refresh.aswf");
        String path = file.getPath();
        byte[] sensor = "{\"volts\":{\"unit\":\"V\",\"value\":4}}"
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        try (AswfWriter.WriterSession writer = AswfWriter.open(path, 2)) {
            for (int seq = 0; seq < 2; seq++)
                writer.write(Spectrum.of(10000, 100, 8, seq, 0, new long[]{9, 3}, null,
                        java.util.Collections.singletonMap(8, sensor)));
            writer.complete();
        }
        byte[] bytes = Files.readAllBytes(file.toPath());
        ByteBuffer b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        int start = 32 + b.getInt(8);
        int crc = start + b.getInt(start + 4) - 4;
        sequence(b, crc + 4, 0); // Simulate a retransmission from another writer.
        Files.write(file.toPath(), bytes);
        try (AswfReader reader = AswfReader.open(path)) {
            assertEquals(2, reader.readAll().size());
            assertTrue(reader.hasDuplicates());
        }
        assertArrayEquals(sensor, Arrays.copyOfRange(bytes, crc - sensor.length, crc));
        Arrays.fill(bytes, crc - sensor.length, crc, (byte) ' ');
        byte[] invalid = "{\"volts\":false}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        System.arraycopy(invalid, 0, bytes, crc - sensor.length, invalid.length);
        checksum(b, start, crc);
        List<Long> accepted = new ArrayList<>();
        try (AswfReader reader = AswfReader.open(path);
             RandomAccessFile other = new RandomAccessFile(file, "rw")) {
            IOException failure = assertThrows(IOException.class, () -> reader.readAll(value -> {
                accepted.add(value.sequence);
                // Replace a previously validated reading between the initial scan and duplicate check.
                other.seek(start);
                other.write(bytes, start, crc + 4 - start);
            }));
            assertEquals("invalid fields", failure.getMessage());
            assertTrue(failure.getCause() instanceof org.json.JSONException);
            assertEquals(java.util.Collections.singletonList(0L), accepted);
            assertArrayEquals(new long[]{9, 3}, reader.readRow(1).counts);
        }
        assertArrayEquals(bytes, Files.readAllBytes(file.toPath()));
    }

    @Test public void malformedSensorObjectFailsBeforeCommitAndBeforeAllReaderCallbacks() throws Exception {
        File file = new File(tmp.getRoot(), "bad-telemetry.aswf");
        String path = file.getPath();
        byte[] valid = "{\"temp\":{\"unit\":\"C\",\"value\":21}}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] invalid = "{\"temp\":false}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        try (AswfWriter.WriterSession writer = AswfWriter.open(path, 2)) {
            long length = file.length();
            IOException failure = assertThrows(IOException.class, () -> writer.write(Spectrum.of(0, 1000, 1, 0,
                    0, new long[]{1, 2}, null, java.util.Collections.singletonMap(8, invalid))));
            assertTrue(failure.getCause() instanceof org.json.JSONException);
            assertEquals(length, file.length());
            assertEquals(0, writer.rowCount());
            writer.write(Spectrum.of(0, 1000, 1, 0, 0, new long[]{1, 2}, null,
                    java.util.Collections.singletonMap(8, valid)));
            writer.complete();
        }
        byte[] bytes = Files.readAllBytes(file.toPath());
        ByteBuffer b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        int start = 32 + b.getInt(8);
        int crc = start + b.getInt(start + 4) - 4;
        assertArrayEquals(valid, Arrays.copyOfRange(bytes, crc - valid.length, crc));
        Arrays.fill(bytes, crc - valid.length, crc, (byte) ' ');
        System.arraycopy(invalid, 0, bytes, crc - valid.length, invalid.length);
        checksum(b, start, crc);
        Files.write(file.toPath(), bytes);
        try (AswfReader reader = AswfReader.open(path)) {
            for (org.junit.function.ThrowingRunnable read : new org.junit.function.ThrowingRunnable[]{
                    () -> reader.readRow(0), () -> reader.readAll(row -> fail()),
                    () -> reader.readSlice(0, 1, row -> fail()), () -> reader.scan(0, 1, true, (row, ix, n) -> fail())}) {
                IOException failure = assertThrows(IOException.class, read);
                assertTrue(failure.toString(), failure.getCause() instanceof org.json.JSONException);
            }
        }
        assertArrayEquals(bytes, Files.readAllBytes(file.toPath()));
    }

    @Test public void tornSegmentChecksOnlyAvailableFlagBytesAndPreservesSequenceWrap() throws Exception {
        File file = new File(tmp.getRoot(), "segment-tail.aswf");
        String path = file.getPath();
        int second;
        try (AswfWriter.WriterSession writer = AswfWriter.createAppendOnly(path, 2)) {
            byte[] flags = new byte[8];
            flags[0] = 0x10;
            writer.write(Spectrum.of(10000, 100, 8, 0xffffffffL, 0, new long[]{9, 3}, null,
                    java.util.Collections.singletonMap(4, flags)));
            second = Math.toIntExact(file.length());
            writer.write(Spectrum.of(20000, 100, 8, 0, 0, new long[]{2, 1}, null,
                    java.util.Collections.singletonMap(4, new byte[8])));
        }
        byte[] source = Files.readAllBytes(file.toPath());
        int firstFlags = second - 4 - 8;
        int flags = source.length - 4 - 8;
        assertEquals(4, source[flags - 4]);
        for (int cut : new int[]{firstFlags, firstFlags + 1, second - 2, second + 37, flags,
                flags + 1, flags + 7, source.length - 4, source.length - 1}) {
            Files.write(file.toPath(), Arrays.copyOf(source, cut));
            try (AswfReader reader = AswfReader.inspectRecovery(path)) {
                assertFalse(reader.ambiguousTail());
                assertEquals(cut < second ? 0 : 1, reader.rowCount());
                if (cut > second) assertEquals(0xffffffffL, reader.readRow(0).sequence);
            }
        }
        for (int bit : new int[]{0x10, 0x20, 0x80}) {
            for (int cut : new int[]{flags + 1, flags + 7, source.length - 4}) {
                byte[] conflict = Arrays.copyOf(source, cut);
                conflict[flags] = (byte) bit;
                rejectPartialTelemetry(file, conflict, "segment flags after first row");
            }
        }
        Files.write(file.toPath(), Arrays.copyOf(source, flags + 1));
        try (AswfWriter.WriterSession writer = AswfWriter.recover(path)) {
            assertEquals(0xffffffffL, writer.lastSequence());
            writer.write(Spectrum.of(20000, 100, 8, 0, 0, new long[]{2, 1}, null,
                    java.util.Collections.singletonMap(4, new byte[8])));
            writer.complete();
        }
        assertArrayEquals(source, Arrays.copyOf(Files.readAllBytes(file.toPath()), source.length));
        try (AswfReader reader = AswfReader.open(path)) {
            assertEquals(2, reader.readAll().size());
            assertEquals(0, reader.readRow(1).sequence);
            assertFalse(reader.hasSequenceGaps());
        }
    }

    @Test public void segmentVerificationRejectsGapsChangedSessionAndLateFlagsEvenAcrossWrap() throws Exception {
        File file = new File(tmp.getRoot(), "segment-wrap");
        String path = file.getPath();
        try (AswfWriter.WriterSession writer = AswfWriter.openRawHeader(path,
                "{\"kind\":\"segment\",\"source\":\"native\"}", 2, 4, 1, 0, null)) {
            for (long sequence : new long[]{0xffffffffL, 0}) {
                byte[] flags = new byte[8];
                if (sequence != 0) flags[0] = 0x10;
                writer.write(Spectrum.of(4000, 100, 8, sequence, 0, new long[]{2, 3}, null,
                        java.util.Collections.singletonMap(4, flags)));
            }
            writer.complete();
        }
        try (AswfReader reader = AswfReader.open(path)) {
            assertEquals(2, reader.readAll().size());
            assertFalse(reader.hasSequenceGaps());
        }
        byte[] source = Files.readAllBytes(file.toPath());
        int footer = source.length - 40;
        ByteBuffer b = ByteBuffer.wrap(source).order(ByteOrder.LITTLE_ENDIAN);
        int index = (int) b.getLong(footer + 16);
        int second = (int) b.getLong(index + 8);
        for (int field : new int[]{32, 36, 16, 128}) {
            ByteBuffer bad = ByteBuffer.wrap(source.clone()).order(ByteOrder.LITTLE_ENDIAN);
            if (field == 32 || field == 36) bad.putInt(second + field, 9);
            else bad.put(index - 12, (byte) field);
            checksum(bad, second, index - 4);
            Files.write(file.toPath(), bad.array());
            try (AswfReader reader = AswfReader.open(path)) {
                List<Long> accepted = new ArrayList<>();
                IOException error = assertThrows(IOException.class, () -> reader.readAll(r -> accepted.add(r.sequence)));
                assertEquals(field == 32 || field == 36 ? "non-contiguous segment" : "segment flags after first row",
                        error.getMessage());
                assertEquals(Arrays.asList(0xffffffffL), accepted);
            }
        }
    }

    @Test public void oversizedRowsGrowAndReuseTheScanBufferAcrossNestedRandomReads() throws Exception {
        File file = new File(tmp.getRoot(), "large-scans");
        long[] dense = new long[65536];
        try (AswfWriter.WriterSession writer = AswfWriter.createLive(file.getPath(), dense.length)) {
            for (int i = 0; i < 66; i++) {
                long value = i == 1 ? 255 : i == 2 ? 65535 : i == 3 ? 0xffffffffL : i == 4 ? 254 : 0;
                Arrays.fill(dense, value);
                dense[0] = i;
                writer.write(dense, 1000);
            }
            writer.complete();
        }
        try (AswfReader reader = AswfReader.open(file.getPath())) {
            for (boolean verify : new boolean[]{true, false}) {
                int[] next = {0};
                reader.scan(0, 66, verify, (row, indices, used) -> {
                    int i = next[0]++;
                    assertEquals(i, row.index);
                    assertEquals(i, row.counts[0]);
                    long expected = i == 1 ? 255 : i == 2 ? 65535 : i == 3 ? 0xffffffffL : i == 4 ? 254 : 0;
                    if (i == 2 || i == 5) {
                        // This changes the file cursor without invalidating the borrowed scan row.
                        Spectrum other = reader.readRow(65);
                        assertEquals(65, other.counts[0]);
                        assertEquals(0, other.counts[65535]);
                    }
                    assertEquals(expected, row.counts[1]);
                    assertEquals(expected, row.counts[32768]);
                    assertEquals(expected, row.counts[65535]);
                    if (indices != null) {
                        assertEquals(expected != 0 ? 65536 : i == 0 ? 0 : 1, used);
                        if (used > 0) assertEquals(0, indices[0]);
                    }
                });
                assertEquals(66, next[0]);
            }
        }
    }

    @Test public void reservedCoordinateSourceCanBeCopiedButNotInventedOrChangedInV8() throws Exception {
        File file = new File(tmp.getRoot(), "locations");
        java.util.Map<Integer, byte[]> fields = new java.util.LinkedHashMap<>();
        fields.put(1, ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).putDouble(51).putDouble(12).array());
        fields.put(20, new byte[]{2});
        try (AswfWriter.WriterSession writer = AswfWriter.open(file.getPath(), 2)) {
            writer.write(Spectrum.of(100, 10, 1, 0, 0, new long[]{9, 3}, null, fields));
            writer.complete();
        }
        // A later producer may define a provider not known to this implementation.
        ByteBuffer data = ByteBuffer.wrap(Files.readAllBytes(file.toPath())).order(ByteOrder.LITTLE_ENDIAN);
        int start = 32 + data.getInt(8);
        int crc = start + data.getInt(start + 4) - 4;
        assertEquals(20, data.getShort(crc - 5));
        data.put(crc - 1, (byte) 254);
        checksum(data, start, crc);
        Files.write(file.toPath(), data.array());
        Spectrum decoded;
        try (AswfReader reader = AswfReader.open(file.getPath())) {
            decoded = reader.readRow(0);
            assertArrayEquals(new byte[]{(byte) 254}, decoded.fields.get(20));
        }
        File copy = new File(tmp.getRoot(), "copied-locations");
        try (AswfWriter.WriterSession writer = AswfWriter.open(copy.getPath(), 2)) {
            if (Codec.MAJOR == 8) {
                Spectrum invented = Spectrum.of(100, 10, 1, 0, 0, decoded.counts, null, decoded.fields);
                assertThrows(IllegalArgumentException.class, () -> writer.write(invented));
                decoded.fields.get(20)[0] = (byte) 255;
                assertThrows(IllegalArgumentException.class, () -> writer.write(decoded));
                decoded.fields.get(20)[0] = (byte) 254;
                fields.put(20, new byte[2]);
                assertThrows(IOException.class, () -> writer.write(Spectrum.of(
                        100, 10, 1, 0, 0, decoded.counts, null, fields)));
                assertEquals(0, writer.rowCount());
            }
            writer.write(decoded);
            writer.complete();
        }
        assertArrayEquals(data.array(), Files.readAllBytes(copy.toPath()));
    }

    @Test public void retransmissionsRespectSegmentGridAndLegacyTimeRules() throws Exception {
        for (String change : new String[]{"segment", "grid", "legacyTime", "wideFlags", "widePayload"}) {
            boolean wide = change.startsWith("wide");
            int channels = wide ? 65536 : 2;
            org.json.JSONObject meta = new org.json.JSONObject().put("kind", change.equals("segment") ? "segment" : "export")
                    .put("source", "native");
            if (change.equals("grid"))
                meta.put("grids", new org.json.JSONObject().put("1", new org.json.JSONObject().put("channels", 2)));
            if (change.equals("legacyTime"))
                meta.put("source", "aswf6").put("recovered", true).put("recovery_reason", "interrupted");
            File file = new File(tmp.getRoot(), change + ".aswf");
            try (AswfWriter.WriterSession writer = AswfWriter.openRawHeader(file.getPath(), meta.toString(),
                    channels, 4, 1, 0, null)) {
                for (int i = 0; i < 2; i++) {
                    java.util.Map<Integer, byte[]> fields = new java.util.LinkedHashMap<>();
                    if (wide) {
                        byte[] sat = ByteBuffer.allocate(10).order(ByteOrder.LITTLE_ENDIAN).putInt(2, 65536).array();
                        sat[change.equals("wideFlags") ? 0 : 6] = (byte) i;
                        fields.put(0x800a, sat);
                    }
                    if (change.equals("legacyTime")) {
                        fields.put(4, new byte[8]);
                        fields.put(6, new byte[20]);
                    }
                    long[] counts = new long[channels];
                    counts[0] = 5;
                    writer.write(Spectrum.of(10000000L + (change.equals("legacyTime") ? i : 0), 1000000, 1, i,
                            change.equals("grid") ? i : 0, counts, null, fields));
                }
                writer.complete();
            }
            ByteBuffer rows = ByteBuffer.wrap(Files.readAllBytes(file.toPath())).order(ByteOrder.LITTLE_ENDIAN);
            int index = Math.toIntExact(rows.getLong(rows.capacity() - 24));
            sequence(rows, Math.toIntExact(rows.getLong(index + 8)), 0);
            Files.write(file.toPath(), rows.array());
            try (AswfReader reader = AswfReader.open(file.getPath())) {
                List<Long> accepted = new ArrayList<>();
                if (change.equals("legacyTime") || change.equals("wideFlags")) {
                    reader.readAll(row -> accepted.add(row.counts[0]));
                    assertEquals(Arrays.asList(5L, 5L), accepted);
                    assertTrue(reader.hasDuplicates());
                } else {
                    assertEquals(change, "conflicting session and sequence", assertThrows(IOException.class,
                            () -> reader.readAll(row -> accepted.add(row.counts[0]))).getMessage());
                    assertEquals(Arrays.asList(5L), accepted);
                }
            }
        }
    }

    @Test public void rowFieldsRequireAValidChannelCountAndAnExplicitExtendedProfile() throws Exception {
        Codec.Header header = new Codec.Header();
        header.minor = 4;
        header.mask = 15;
        header.metadata = new org.json.JSONObject().put("kind", "export").put("source", "native");
        for (int count : new int[]{0, 65537, -1}) {
            Codec.Row row = new Codec.Row();
            row.channels = count;
            assertEquals("invalid row channels",
                    assertThrows(IOException.class, () -> Codec.parseTlvs(new byte[0], row, header)).getMessage());
        }
        byte[] wide = ByteBuffer.allocate(14).order(ByteOrder.LITTLE_ENDIAN)
                .putShort((short) 0x800a).putShort((short) 10).putShort((short) 0).putInt(65536).array();
        Codec.Row row = new Codec.Row();
        row.channels = 65536;
        header.mask = 0;
        assertEquals("invalid required TLV 10",
                assertThrows(IOException.class, () -> Codec.parseTlvs(wide, row, header)).getMessage());
        header.mask = 15;
        header.metadata.put("source", "aswf6");
        assertEquals("wide sat_ch", assertThrows(IOException.class, () -> Codec.parseTlvs(wide, row, header)).getMessage());
        header.metadata.put("source", "native");
        Codec.Row valid = new Codec.Row();
        valid.channels = 65536;
        Codec.parseTlvs(wide, valid, header);
        assertArrayEquals(Arrays.copyOfRange(wide, 4, 14), valid.tlvs.get(0x800a));
    }

    @Test public void tornSaturationFieldsCannotAuthorizeTruncationOfAnInvalidRow() throws Exception {
        for (int channels : new int[]{2, 65536}) {
            File file = new File(tmp.getRoot(), "torn-saturation-" + channels);
            int start;
            boolean wide = channels == 65536;
            byte[] sat = new byte[wide ? 10 : 8];
            ByteBuffer.wrap(sat).order(ByteOrder.LITTLE_ENDIAN).putInt(2, channels);
            java.util.Map<Integer, byte[]> fields = new java.util.HashMap<>();
            fields.put(wide ? 0x800a : 4, sat);
            if (!wide) fields.put(5, new byte[8]);
            long[] counts = new long[channels];
            try (AswfWriter.WriterSession writer = AswfWriter.createAppendOnly(file.getPath(), channels)) {
                writer.write(counts, 100);
                start = Math.toIntExact(file.length());
                writer.write(Spectrum.of(1200, 200, 1, 1, 0, counts, null, fields));
            }
            byte[] bytes = Files.readAllBytes(file.toPath());
            assertEquals(0, bytes[start + 40]);
            int tag = start + 44;
            assertEquals(wide ? 0x800a : 4, ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getShort(tag) & 65535);
            for (int cut : new int[]{tag + 5, tag + 7, tag + 8, tag + 9, tag + 10, tag + 12}) {
                byte[] partial = Arrays.copyOf(bytes, cut);
                for (String defect : new String[]{"range", "high", "flags", "none"}) {
                    if (cut < tag + 7 && defect.equals("range")) continue;
                    if (defect.equals("high") && cut < tag + (wide ? 10 : 8)) continue;
                    byte[] copy = partial.clone();
                    if (defect.equals("range")) copy[tag + 6]++;
                    if (defect.equals("high")) copy[tag + (wide ? 9 : 7)]++;
                    if (defect.equals("flags")) copy[tag + 4] |= 0x10;
                    Files.write(file.toPath(), copy);
                    boolean invalid = !defect.equals("none");
                    try (AswfReader reader = AswfReader.openLive(file.getPath())) {
                        assertEquals(channels + " " + defect + " at " + cut, invalid, reader.ambiguousTail());
                        assertEquals(1, reader.rowCount());
                        assertEquals(100, reader.readRow(0).durationUs);
                    }
                    if (invalid) {
                        assertThrows(IOException.class, () -> AswfWriter.recover(file.getPath()));
                        assertArrayEquals(copy, Files.readAllBytes(file.toPath()));
                    } else {
                        try (AswfWriter.WriterSession writer = AswfWriter.recover(file.getPath())) {
                            writer.write(counts, 300);
                            writer.complete();
                        }
                        try (AswfReader reader = AswfReader.open(file.getPath())) {
                            assertEquals(2, reader.rowCount());
                            assertEquals(300, reader.readRow(1).durationUs);
                        }
                    }
                }
            }
        }
    }

    @Test public void saturationCounterMustFitTheDeclaredGridAndHaveOneRepresentation() throws Exception {
        for (int channels : new int[]{2, 65536}) {
            String path = new File(tmp.getRoot(), "sat-" + channels).getPath();
            byte[] narrow = new byte[8], wide = new byte[10];
            ByteBuffer.wrap(wide).order(ByteOrder.LITTLE_ENDIAN).putInt(2, 65536);
            long[] counts = new long[channels];
            counts[channels - 1] = 3;
            try (AswfWriter.WriterSession writer = AswfWriter.open(path, channels)) {
                java.util.Map<Integer, byte[]> fields = new java.util.HashMap<>();
                fields.put(0x800a, wide);
                fields.put(4, narrow);
                assertThrows(IOException.class, () -> writer.write(Spectrum.of(400, 10, 1, 0, 0, counts, null, fields)));
                fields.remove(4);
                if (channels == 2) {
                    assertThrows(IOException.class, () -> writer.write(Spectrum.of(400, 10, 1, 0, 0, counts, null, fields)));
                    fields.clear();
                    fields.put(4, narrow);
                    narrow[2] = 3;
                    assertThrows(IOException.class, () -> writer.write(Spectrum.of(400, 10, 1, 0, 0, counts, null, fields)));
                    narrow[2] = 2;
                } else {
                    fields.put(0x800a, new byte[9]);
                    assertThrows(IOException.class, () -> writer.write(Spectrum.of(400, 10, 1, 0, 0, counts, null, fields)));
                    fields.put(0x800a, new byte[10]);
                    assertThrows(IOException.class, () -> writer.write(Spectrum.of(400, 10, 1, 0, 0, counts, null, fields)));
                    fields.put(0x800a, wide);
                }
                assertEquals(0, writer.rowCount());
                writer.write(Spectrum.of(400, 10, 1, 0, 0, counts, null, fields));
                writer.complete();
            }
            try (AswfReader reader = AswfReader.open(path)) {
                Spectrum row = reader.readAll().get(0);
                assertArrayEquals(counts, row.counts);
                assertArrayEquals(channels == 2 ? narrow : wide, row.fields.get(channels == 2 ? 4 : 0x800a));
            }
        }
    }

    @Test public void metadataStreamStopsBeforeRowsAndDoesNotOwnTheStream() throws Exception {
        File file = tmp.newFile();
        // The writer creates files exclusively.
        assertTrue(file.delete());
        try (AswfWriter.WriterSession writer = AswfWriter.open(file.getPath(), 3)) {
            writer.write(new long[]{1, 2, 3}, 50);
            writer.complete();
        }
        byte[] bytes = Files.readAllBytes(file.toPath());
        class Stream extends ByteArrayInputStream {
            boolean closed;
            Stream() { super(bytes); }
            @Override public void close() { closed = true; }
        }
        Stream input = new Stream();
        assertEquals("native", AswfReader.readMetadata(input).getString("source"));
        assertFalse(input.closed);
        assertTrue(input.available() > 0);
        int metadataEnd = bytes.length - input.available();
        for (int[] profile : new int[][]{
                {0, 0, 1}, {0, 0, 8193}, {0, 1, 3}, {1, 3, 3}, {2, 7, 3}, {3, 15, 3}, {3, 31, 3}, {4, 63, 3}
        }) {
            byte[] bad = bytes.clone();
            ByteBuffer b = ByteBuffer.wrap(bad).order(ByteOrder.LITTLE_ENDIAN);
            b.putShort(6, (short) profile[0]).putInt(16, profile[1]).putShort(12, (short) profile[2]);
            CRC32 crc = new CRC32();
            crc.update(bad, 0, 28);
            crc.update(bad, 32, metadataEnd - 32);
            b.putInt(28, (int) crc.getValue());
            ByteArrayInputStream stream = new ByteArrayInputStream(bad);
            assertEquals(Arrays.toString(profile), "invalid header or unsupported capability",
                    assertThrows(IOException.class, () -> AswfReader.readMetadata(stream)).getMessage());
            assertEquals(bad.length - 32, stream.available());
        }
        for (int cut : new int[]{0, 7, 31, 32, metadataEnd - 1}) {
            assertThrows(IOException.class, () -> AswfReader.readMetadata(
                    new ByteArrayInputStream(Arrays.copyOf(bytes, cut))));
        }
    }

    @Test public void shortSuccessorAfterMaskThreeCloseDoesNotMakeACompleteFile() throws Exception {
        File file = new File(tmp.getRoot(), "close-mask3");
        String path = file.getPath();
        try (AswfWriter.WriterSession writer = AswfWriter.openRawHeader(path,
                "{\"kind\":\"export\",\"source\":\"native\"}", 2, 2, 3, 0, null)) {
            writer.write(new long[]{11, 42}, 10000);
            writer.complete();
        }
        byte[] source = Files.readAllBytes(file.toPath());
        int header = 32 + ByteBuffer.wrap(source).order(ByteOrder.LITTLE_ENDIAN).getInt(8);
        Files.write(file.toPath(), Arrays.copyOf(source, header + 95));
        assertEquals("not a supported live ASWF file", assertThrows(IOException.class,
                () -> AswfReader.openLive(path)).getMessage());
        byte[] partial = Arrays.copyOf(source, source.length + 1);
        partial[source.length] = 'R';
        Files.write(file.toPath(), partial);
        assertEquals("live recording changed during open", assertThrows(IOException.class,
                () -> AswfReader.open(path)).getMessage());
        try (AswfReader reader = AswfReader.openLive(path)) {
            assertFalse(reader.isComplete());
            assertEquals(1, reader.confirmedRowCount());
            assertEquals(1, reader.incompleteTailBytes());
            assertArrayEquals(new long[]{11, 42}, reader.readRow(0).counts);
        }
        assertThrows(IOException.class, () -> AswfWriter.resume(path));
        assertArrayEquals(partial, Files.readAllBytes(file.toPath()));
        try (AswfWriter.WriterSession writer = AswfWriter.recover(path)) {
            assertEquals(1, writer.rowCount());
            writer.complete();
        }
        try (AswfReader reader = AswfReader.open(path)) {
            assertTrue(reader.isComplete());
            assertEquals(0, reader.incompleteTailBytes());
            assertEquals(1, reader.readAll().size());
            assertArrayEquals(new long[]{11, 42}, reader.readRow(0).counts);
        }
    }

    @Test public void closedStateMustMatchThePublishedEndAndPhysicalFileLength() throws Exception {
        for (int mask : new int[]{7, 15}) {
            File file = new File(tmp.getRoot(), "closed-state-" + mask);
            try (AswfWriter.WriterSession writer = AswfWriter.openRawHeader(file.getPath(),
                    "{\"kind\":\"export\",\"source\":\"native\"}", 2, 4, mask, 0, null)) {
                writer.write(new long[]{11, 23}, 10000);
                writer.complete();
            }
            byte[] valid = Files.readAllBytes(file.toPath());
            ByteBuffer data = ByteBuffer.wrap(valid).order(ByteOrder.LITTLE_ENDIAN);
            int end = Math.toIntExact(data.getLong(newest(data) + 24));
            assertEquals(valid.length - end, data.getInt(end + 4));
            String state = "closed STA" + Codec.MAJOR;
            rejectLive(file, ByteBuffer.wrap(Arrays.copyOf(valid, end + 7)), state + " missing");
            String mismatch = state + " boundary mismatch";
            byte[] wrongMagic = valid.clone();
            wrongMagic[end] ^= 1;
            rejectLive(file, ByteBuffer.wrap(wrongMagic), mismatch);
            for (int length : new int[]{63, WriterState.MAX_BYTES + 1, -1, valid.length - end + 1}) {
                ByteBuffer forged = ByteBuffer.wrap(valid.clone()).order(ByteOrder.LITTLE_ENDIAN);
                forged.putInt(end + 4, length);
                rejectLive(file, forged, mismatch);
            }
            rejectLive(file, ByteBuffer.wrap(Arrays.copyOf(valid, valid.length + 1)), mismatch);
            Files.write(file.toPath(), valid);
            try (AswfReader reader = AswfReader.open(file.getPath())) {
                reader.validateFastResumeTail();
                assertArrayEquals(new long[]{11, 23}, reader.readRow(0).counts);
            }
        }
    }

    private byte[] closedMask15File(File file, int rows) throws Exception {
        try (AswfWriter.WriterSession writer = AswfWriter.createLive(file.getPath(), 2)) {
            for (int i = 0; i < rows; i++) writer.write(new long[]{1000L + i, 7L}, 200L + i);
            writer.complete();
        }
        byte[] bytes = Files.readAllBytes(file.toPath());
        assertClosedMask15Closure(file, rows);
        return bytes;
    }

    private static void assertClosedMask15Closure(File file, int rows) throws Exception {
        try (AswfReader reader = AswfReader.open(file.getPath())) {
            assertTrue(reader.isComplete());
            assertEquals(rows, reader.rowCount());
            reader.validateFastResumeTail();
            assertEquals(rows, reader.readAll().size());
            assertArrayEquals(new long[]{1000L + rows - 1, 7L}, reader.readRow(rows - 1).counts);
        }
    }

    private static void rejectDamagedClosedMask15(File file, byte[] damaged, String label) throws Exception {
        Files.write(file.toPath(), damaged);
        assertThrows(label + ": strict open", IOException.class, () -> AswfReader.open(file.getPath()));
        assertThrows(label + ": live open", IOException.class, () -> AswfReader.openLive(file.getPath()));
        assertThrows(label + ": recovery", IOException.class, () -> AswfWriter.recover(file.getPath()));
        assertArrayEquals(label, damaged, Files.readAllBytes(file.toPath()));
    }

    private static void stateCrc(byte[] bytes, int state) {
        int length = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getInt(state + 4);
        CRC32 crc = new CRC32();
        crc.update(bytes, state, length - 4);
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(state + length - 4, (int) crc.getValue());
    }

    @Test public void recalculatedClosedMask15CheckpointMustBoundTheActualRowsAndState() throws Exception {
        int rows = 3;
        File file = new File(tmp.getRoot(), "recalculated-closed-mask15");
        byte[] valid = closedMask15File(file, rows);
        ByteBuffer base = ByteBuffer.wrap(valid).order(ByteOrder.LITTLE_ENDIAN);
        int slot = newest(base);
        assertEquals("closed marker", 1, base.getInt(slot + 4));
        int state = Math.toIntExact(base.getLong(slot + 24));
        int stateLength = base.getInt(state + 4);
        assertEquals("state occupies physical tail", valid.length - state, stateLength);

        for (int delta : new int[]{-1, 1}) {
            byte[] shifted = valid.clone();
            ByteBuffer.wrap(shifted).order(ByteOrder.LITTLE_ENDIAN).putLong(slot + 24, state + delta);
            checkpointCrc(shifted, slot);
            rejectDamagedClosedMask15(file, shifted, "checkpoint end offset " + delta);
        }

        byte[] atEof = valid.clone();
        ByteBuffer.wrap(atEof).order(ByteOrder.LITTLE_ENDIAN).putLong(slot + 24, valid.length);
        checkpointCrc(atEof, slot);
        rejectDamagedClosedMask15(file, atEof, "checkpoint end at physical EOF");

        int moved = valid.length;
        byte[] relocated = Arrays.copyOf(valid, valid.length + stateLength);
        System.arraycopy(valid, state, relocated, moved, stateLength);
        ByteBuffer movedBytes = ByteBuffer.wrap(relocated).order(ByteOrder.LITTLE_ENDIAN);
        movedBytes.putLong(moved + 28, moved);
        stateCrc(relocated, moved);
        movedBytes.putLong(slot + 24, moved);
        checkpointCrc(relocated, slot);
        rejectDamagedClosedMask15(file, relocated, "relocated bound STA state");

        Files.write(file.toPath(), valid);
        assertClosedMask15Closure(file, rows);
    }

    @Test public void closedMask15StateLengthAndTailCollisionCannotRedeclareTheBoundary() throws Exception {
        int rows = 3;
        File file = new File(tmp.getRoot(), "mask15-state-boundary");
        byte[] valid = closedMask15File(file, rows);
        ByteBuffer base = ByteBuffer.wrap(valid).order(ByteOrder.LITTLE_ENDIAN);
        int slot = newest(base);
        assertEquals("closed marker", 1, base.getInt(slot + 4));
        int state = Math.toIntExact(base.getLong(slot + 24));
        int stateLength = base.getInt(state + 4);
        assertEquals("state occupies physical tail", valid.length - state, stateLength);
        assertTrue("state length has room for edited bounds", stateLength >= 68);

        for (int delta : new int[]{-4, 4}) {
            byte[] wrongLength = Arrays.copyOf(valid, valid.length + Math.max(0, delta));
            ByteBuffer.wrap(wrongLength).order(ByteOrder.LITTLE_ENDIAN)
                    .putInt(state + 4, stateLength + delta);
            stateCrc(wrongLength, state);
            rejectDamagedClosedMask15(file, wrongLength, "STA length delta " + delta);
        }

        byte[] collide = Arrays.copyOf(valid, valid.length + stateLength);
        System.arraycopy(valid, state, collide, valid.length, stateLength);
        ByteBuffer.wrap(collide).order(ByteOrder.LITTLE_ENDIAN).putInt(state + 4, stateLength * 2);
        stateCrc(collide, state);
        rejectDamagedClosedMask15(file, collide, "STA tail collision");

        Files.write(file.toPath(), valid);
        assertClosedMask15Closure(file, rows);
    }

    @Test public void emptyClosedLiveStateCanResumeWithoutInventingAFirstIdentity() throws Exception {
        for (int mask : new int[]{7, 15}) {
            File file = new File(tmp.getRoot(), "empty-live-" + mask);
            String path = file.getPath();
            try (AswfWriter.WriterSession writer = AswfWriter.openRawHeader(path,
                    "{\"kind\":\"export\",\"source\":\"native\"}", 2, 4, mask, 0, null)) {
                writer.complete();
            }
            byte[] empty = Files.readAllBytes(file.toPath());
            try (AswfReader reader = AswfReader.open(path)) {
                reader.validateFastResumeTail();
                assertEquals(0, reader.confirmedRowCount());
                assertTrue(reader.readAll().isEmpty());
            }
            try (AswfWriter.WriterSession writer = AswfWriter.resume(path)) {
                assertEquals(-1, writer.lastSession());
                assertEquals(-1, writer.lastSequence());
                writer.complete();
            }
            assertArrayEquals(empty, Files.readAllBytes(file.toPath()));
            try (AswfWriter.WriterSession writer = AswfWriter.resume(path)) {
                writer.write(Spectrum.of(10000, 100, 19, 42, 0, new long[]{9, 3}, null,
                        java.util.Collections.emptyMap()));
                writer.complete();
            }
            try (AswfReader reader = AswfReader.open(path)) {
                reader.validateFastResumeTail();
                assertEquals(1, reader.readAll().size());
                assertEquals(19, reader.readRow(0).session);
                assertEquals(42, reader.readRow(0).sequence);
                assertArrayEquals(new long[]{9, 3}, reader.readRow(0).counts);
            }
        }
    }

    @Test public void fastResumeRequiresAClosedWriterStateEvenWhenAllRowsAreReadable() throws Exception {
        for (int mask : new int[]{1, 3, 7, 15, 31}) {
            File file = new File(tmp.getRoot(), "fast-" + mask);
            String metadata = "{\"kind\":\"export\",\"source\":\"native\"}";
            try (AswfWriter.WriterSession writer = AswfWriter.openRawHeader(
                    file.getPath(), metadata, 2, 4, mask, 0, null)) {
                writer.write(new long[]{1, 3}, 10000);
                if (mask == 7 || mask == 15) {
                    if (mask == 15) writer.syncCheckpoint();
                    try (AswfReader active = AswfReader.openLive(file.getPath())) {
                        assertEquals(mask == 15 ? 1 : 0, active.confirmedRowCount());
                        assertArrayEquals(new long[]{1, 3}, active.readRow(0).counts);
                        assertEquals("fast resume state unavailable",
                                assertThrows(IOException.class, active::validateFastResumeTail).getMessage());
                    }
                }
                writer.complete();
            }
            byte[] original = Files.readAllBytes(file.toPath());
            try (AswfReader reader = AswfReader.open(file.getPath())) {
                if (mask == 7 || mask == 15) reader.validateFastResumeTail();
                else assertEquals("fast resume state unavailable",
                        assertThrows(IOException.class, reader::validateFastResumeTail).getMessage());
                assertEquals(1, reader.readAll().size());
                assertArrayEquals(new long[]{1, 3}, reader.readRow(0).counts);
            }
            assertArrayEquals(original, Files.readAllBytes(file.toPath()));
        }
    }

    @Test public void scanAndSlicesRespectBoundsAndBorrowedIndices() throws Exception {
        File file = new File(tmp.getRoot(), "scan");
        try (AswfWriter.WriterSession writer = AswfWriter.open(file.getPath(), 130)) {
            for (int i = 0; i < 260; i++) {
                long[] counts = new long[130];
                counts[i % counts.length] = i + 1;
                writer.write(counts, i + 1);
            }
            writer.complete();
        }
        try (AswfReader reader = AswfReader.open(file.getPath())) {
            List<Long> visited = new ArrayList<>();
            reader.scan(254, 259, false, (row, indices, size) -> {
                visited.add(row.sequence);
                assertEquals(row.sequence + 1, row.durationUs);
                assertEquals(row.sequence + 1, row.counts[(int) row.sequence % 130]);
                if (indices != null) {
                    assertEquals(1, size);
                    assertEquals(row.sequence % 130, indices[0]);
                } else assertEquals(130, size);
            });
            assertEquals(Arrays.asList(254L, 255L, 256L, 257L, 258L), visited);
            int[] verified = {0};
            reader.scan(0, 260, true, (row, indices, size) -> verified[0]++);
            assertEquals(260, verified[0]);
            assertThrows(IllegalArgumentException.class, () -> reader.scan(254, 259, true,
                    (row, indices, size) -> fail("partial verification")));
            for (int[] range : new int[][]{{-1, 0}, {3, 2}, {0, 261}})
                assertThrows(IllegalArgumentException.class, () -> reader.scan(range[0], range[1], false,
                        (row, indices, size) -> fail("invalid range delivered a row")));
            assertThrows(IllegalArgumentException.class, () -> reader.scan(0, 259, true,
                    (row, indices, size) -> fail("missing last row of verified scan")));
            reader.scan(260, 260, false, (row, indices, size) -> fail("empty scan"));
            assertEquals(0, reader.readSlice(260, 260).size());
            assertEquals(2, reader.readSlice(255, 257).size());
            assertThrows(NullPointerException.class, () -> reader.readSlice(0, 1, null));
            assertThrows(NullPointerException.class, () -> reader.readAll(null));
            assertThrows(IllegalArgumentException.class, () -> reader.readSlice(-1, 1));
            assertThrows(IllegalArgumentException.class, () -> reader.readSlice(2, 1));
            assertThrows(IllegalArgumentException.class, () -> reader.readSlice(0, 261));
            IOException stop = new IOException("consumer stopped");
            assertSame(stop, assertThrows(IOException.class, () -> reader.readSlice(0, 1, row -> { throw stop; })));
        }
    }

    @Test public void resumedImagesPublishTheSamePrefixAndPreserveEarlierSnapshots() throws Exception {
        File source = new File(tmp.getRoot(), "live");
        File targetFile = tmp.newFile();
        byte[] buffer = new byte[17];
        try (FileChannel target = new RandomAccessFile(targetFile, "rw").getChannel()) {
            AswfWriter.LiveImage first;
            try (AswfWriter.WriterSession writer = AswfWriter.createLive(source.getPath(), 2)) {
                writer.write(new long[]{1, 2}, 10);
                writer.syncCheckpoint();
                first = writer.liveImage();
                first.copyTo(source, target, null, buffer);
                writer.complete();
            }
            try (AswfWriter.WriterSession writer = AswfWriter.resume(source.getPath())) {
                AswfWriter.LiveImage resumed = writer.liveImage();
                resumed.copyTo(source, target, first, buffer);
                try (AswfReader reader = AswfReader.openLive(targetFile.getPath())) {
                    assertFalse(reader.isComplete());
                    assertEquals(1, reader.rowCount());
                }
                writer.write(new long[]{3, 4}, 20);
                writer.syncCheckpoint();
                AswfWriter.LiveImage second = writer.liveImage();
                second.copyTo(source, target, resumed, buffer);
                try (AswfReader reader = AswfReader.openLive(targetFile.getPath())) {
                    assertEquals(2, reader.rowCount());
                    assertArrayEquals(new long[]{3, 4}, reader.readRow(1).counts);
                }
                writer.complete();
                writer.liveImage().copyTo(source, target, second, buffer);
            }
        }
        try (AswfReader reader = AswfReader.open(targetFile.getPath())) {
            assertTrue(reader.isComplete());
            assertEquals(2, reader.readAll().size());
        }
    }

    @Test public void doubleBaselineAndGridCalibrationAreIndependentOfCallerArrays() throws Exception {
        File file = new File(tmp.getRoot(), "baseline");
        String metadata = "{\"kind\":\"export\",\"source\":\"native\",\"calibration\":[0,1],"
                + "\"grids\":{\"1\":{\"channels\":3,\"calibration\":[2,3]}}}";
        double[] base = {0.5, 1.25};
        try (AswfWriter.WriterSession writer = AswfWriter.openRawHeader(
                file.getPath(), metadata, 2, 4, 1, 2, base)) {
            writer.write(Spectrum.of(10, 20, 1, 0, 1, new long[]{3, 4, 5},
                    new double[]{2, 3}, java.util.Collections.emptyMap()));
            writer.complete();
        }
        try (AswfReader reader = AswfReader.open(file.getPath())) {
            assertEquals(2, reader.baselineType());
            assertArrayEquals(base, reader.baseline(), 0);
            reader.baseline()[0] = 999;
            assertEquals(0.5, reader.baseline()[0], 0);
            Spectrum row = reader.readRow(0);
            assertArrayEquals(new long[]{3, 4, 5}, row.counts);
            assertArrayEquals(new double[]{2, 3}, row.calibration, 0);
        }
    }

    @Test public void changedSkipLinkStopsForwardReadsEvenWhenThePredecessorIsCorrect() throws Exception {
        for (int mask : new int[]{3, 7, 15}) {
            File file = new File(tmp.getRoot(), "bad-skip-" + mask);
            byte[] valid = liveBlocks(file, mask);
            ByteBuffer data = ByteBuffer.wrap(valid.clone()).order(ByteOrder.LITTLE_ENDIAN);
            int last = Math.toIntExact(data.getLong(newest(data) + 32));
            long first = data.getLong(last + 20);
            long previous = data.getLong(last + 12);
            assertTrue(first + 1 < previous);
            // Reading from block 1 does not follow block 2's skip link back to block 0.
            // Crossing to block 2 must still check that link, independently of its CRC.
            data.putLong(last + 20, first + 1);
            checksum(data, last, last + 28);
            try (AswfReader reader = AswfReader.open(file.getPath());
                 RandomAccessFile update = new RandomAccessFile(file, "rw")) {
                update.seek(last);
                update.write(data.array(), last, 32);
                List<Long> seen = new ArrayList<>();
                assertEquals("invalid live block links", assertThrows(IOException.class, () ->
                        reader.readSlice(510, 513, row -> seen.add(row.counts[0]))).getMessage());
                assertEquals(Arrays.asList(510L, 511L), seen);
                seen.clear();
                assertEquals("invalid live block links", assertThrows(IOException.class, () ->
                        reader.scan(448, 513, false, (row, ix, n) -> seen.add(row.counts[0]))).getMessage());
                assertEquals(64, seen.size());
                for (int i = 0; i < seen.size(); i++) assertEquals(448L + i, seen.get(i).longValue());
                update.seek(last);
                update.write(valid, last, 32);
                assertArrayEquals(new long[]{512, 1}, reader.readRow(512).counts);
            }
            assertArrayEquals(valid, Files.readAllBytes(file.toPath()));
        }
    }

    @Test public void reindexedLiveRowWithValidCrcStopsScansAndCannotHideBeforeTheRequestedSlice() throws Exception {
        File file = new File(tmp.getRoot(), "reindexed-live");
        byte[] valid = liveBlocks(file, 3);
        ByteBuffer data = ByteBuffer.wrap(valid.clone()).order(ByteOrder.LITTLE_ENDIAN);
        int row = 32 + data.getInt(8) + 96 + 32;
        for (int i = 0; i < 50; i++) row += data.getInt(row + 4);
        assertEquals(50, data.getLong(row + 8));
        int length = data.getInt(row + 4);
        data.putLong(row + 8, 49);
        checksum(data, row, row + length - 4);
        Files.write(file.toPath(), data.array());
        try (AswfReader reader = AswfReader.open(file.getPath())) {
            assertArrayEquals(new long[]{49, 1}, reader.readRow(49).counts);
            List<Long> seen = new ArrayList<>();
            assertEquals("invalid live row index", assertThrows(IOException.class, () ->
                    reader.readSlice(51, 52, value -> seen.add(value.counts[0]))).getMessage());
            assertTrue(seen.isEmpty());
            assertEquals("invalid live row index", assertThrows(IOException.class, () ->
                    reader.scan(49, 125, false, (value, ix, n) -> seen.add(value.counts[0]))).getMessage());
            assertEquals(Arrays.asList(49L), seen);
        }
        assertArrayEquals(data.array(), Files.readAllBytes(file.toPath()));
        Files.write(file.toPath(), valid);
        try (AswfReader reader = AswfReader.open(file.getPath())) {
            assertArrayEquals(new long[]{51, 1}, reader.readRow(51).counts);
        }
    }

    @Test public void checkpointCannotInventASecondRowFromFewerThanEightHeaderBytes() throws Exception {
        File file = new File(tmp.getRoot(), "short-live-header");
        byte[] valid = liveBlocks(file, 3);
        for (int bytes = 0; bytes < 8; bytes++) {
            ByteBuffer data = ByteBuffer.wrap(Arrays.copyOf(valid, valid.length + bytes)).order(ByteOrder.LITTLE_ENDIAN);
            int cp = newest(data);
            data.putLong(cp + 16, 514);
            data.putLong(cp + 24, data.capacity());
            checksum(data, cp, cp + 44);
            rejectLive(file, data, "short live row header");
        }
        ByteBuffer wrong = ByteBuffer.wrap(valid.clone()).order(ByteOrder.LITTLE_ENDIAN);
        int last = Math.toIntExact(wrong.getLong(newest(wrong) + 32)) + 32;
        assertEquals(512, wrong.getLong(last + 8));
        wrong.putLong(last + 8, 511);
        checksum(wrong, last, wrong.capacity() - 4);
        rejectLive(file, wrong, "invalid live row index or CRC");
    }

    @Test public void invalidWriterProfileOrNullTelemetryCannotClaimTheFileOrConsumeASequence() throws Exception {
        File file = new File(tmp.getRoot(), "bad-profile");
        String meta = "{\"kind\":\"export\",\"source\":\"native\"}";
        for (int mask : new int[]{2, 4, 8, 16, 32, 63, 255}) {
            assertThrows(IllegalArgumentException.class, () ->
                    AswfWriter.openRawHeader(file.getPath(), meta, 2, 4, mask, 0, null));
            assertFalse(file.exists());
        }
        try (AswfWriter.WriterSession writer = AswfWriter.createLive(file.getPath(), 2)) {
            Spectrum missing = new Spectrum(-1, Long.MIN_VALUE, 1000, 1, 0, 0, 0,
                    new long[]{9, 2}, null, java.util.Collections.singletonMap(2, null), "");
            assertEquals("duplicate or invalid TLV", assertThrows(IOException.class,
                    () -> writer.write(missing)).getMessage());
            assertEquals(0, writer.rowCount());
            writer.write(Spectrum.of(new long[]{11, 5}, 1000, 0));
            writer.complete();
        }
        try (AswfReader reader = AswfReader.open(file.getPath())) {
            assertEquals(1, reader.rowCount());
            assertEquals(0, reader.readRow(0).sequence);
            assertArrayEquals(new long[]{11, 5}, reader.readRow(0).counts);
        }
    }

    @Test public void writerBlockLookupRejectsFutureBlocksAndInvalidFirstBlockWithoutMovingTheSnapshot() throws Exception {
        File file = new File(tmp.getRoot(), "block-index");
        byte[] valid = liveBlocks(file, 3);
        ByteBuffer data = ByteBuffer.wrap(valid.clone()).order(ByteOrder.LITTLE_ENDIAN);
        int cp = newest(data), start = 32 + data.getInt(8) + 96;
        long last = data.getLong(cp + 32), end = data.getLong(cp + 24);
        try (RandomAccessFile access = new RandomAccessFile(file, "rw")) {
            FileChannel channel = access.getChannel();
            assertEquals("live block index out of bounds", assertThrows(IOException.class, () ->
                    Codec.findWriterBlock(channel, last, 2, 3, start, end)).getMessage());
            assertEquals(start, Codec.findWriterBlock(channel, last, 2, 0, start, end));
            for (int offset : new int[]{12, 20}) {
                data.putLong(start + offset, 1);
                checksum(data, start, start + 28);
                access.seek(start);
                access.write(data.array(), start, 32);
                assertEquals("invalid live block links", assertThrows(IOException.class, () ->
                        Codec.findWriterBlock(channel, last, 2, 0, start, end)).getMessage());
                data.putLong(start + offset, 0);
            }
            // A valid first header at another address is not the first block of this snapshot.
            access.seek(start + 32);
            access.write(valid, start, 32);
            assertEquals("invalid live block links", assertThrows(IOException.class, () ->
                    Codec.findWriterBlock(channel, start + 32, 0, 0, start, end)).getMessage());
            access.seek(start);
            access.write(valid, start, 64);
            assertEquals(start, Codec.findWriterBlock(channel, last, 2, 0, start, end));
        }
        assertArrayEquals(valid, Files.readAllBytes(file.toPath()));
    }

    @Test public void tornGroupChecksBothBytesOfLargeFieldLengthAgainstPossibleTwoChannelEncodings() throws Exception {
        File file = new File(tmp.getRoot(), "g64-large-fields");
        int start;
        try (AswfWriter.WriterSession writer = AswfWriter.createAppendOnly(file.getPath(), 2)) {
            writer.write(new long[]{9, 3}, 100);
            start = Math.toIntExact(file.length());
            writer.write(new long[]{1, 0}, 200);
        }
        byte[] source = Files.readAllBytes(file.toPath());
        // For two channels the packed sizes (including the descriptor) are 2, 3 and 5.
        // Sparse entries add 6 and 7. Eight bytes or more would not save space over raw.
        for (int total : new int[]{258, 65537, 65542, 65543}) {
            // -1 denotes a missing field length and 0..255 denote its low byte only.
            // When the high byte is present even a previously possible prefix may be invalid.
            for (int length : new int[]{-1, 0, 1, 2, 249, 250, 251, 252, 253, 254, 255,
                    256, 257, 65530, 65531, 65532, 65533, 65534, 65535}) {
                for (boolean exact : new boolean[]{false, true}) {
                    if (exact ? length < 0 : length > 255) continue;
                    boolean possible = false;
                    for (int encoded : new int[]{2, 3, 5, 6, 7}) {
                        int fields = total - encoded;
                        if (fields <= 65535 && (length == -1 || (exact ? fields : fields & 255) == length))
                            possible = true;
                    }
                    byte[] partial = Arrays.copyOf(source, start + (length < 0 ? 42 : exact ? 44 : 43));
                    ByteBuffer.wrap(partial).order(ByteOrder.LITTLE_ENDIAN).putInt(start + 4, 48 + total);
                    partial[start + 40] = 64;
                    if (length >= 0) partial[start + 42] = (byte) length;
                    if (exact) partial[start + 43] = (byte) (length >>> 8);
                    Files.write(file.toPath(), partial);
                    try (AswfReader reader = AswfReader.openLive(file.getPath())) {
                        assertEquals(1, reader.rowCount());
                        assertEquals("total=" + total + ", length=" + length + ", exact=" + exact,
                                !possible, reader.ambiguousTail());
                        assertArrayEquals(new long[]{9, 3}, reader.readRow(0).counts);
                    }
                    if (!possible) assertThrows(IOException.class, () -> AswfWriter.recover(file.getPath()));
                    assertArrayEquals(partial, Files.readAllBytes(file.toPath()));
                }
            }
        }
    }
    @Test public void tornGpsLatitudeIsNotCheckedBeforeItsFinalByteArrives() throws Exception {
        File file = new File(tmp.getRoot(), "torn-gps-prefix");
        try {
            int start;
            try (AswfWriter.WriterSession writer = AswfWriter.createAppendOnly(file.getPath(), 2)) {
                writer.write(new long[]{9, 3}, 100);
                start = Math.toIntExact(file.length());
                byte[] gps = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
                        .putDouble(90).putDouble(-180).array();
                writer.write(Spectrum.of(20000, 200, 1, 1, 0, new long[]{1, 0}, null,
                        java.util.Collections.singletonMap(1, gps)));
            }
            byte[] source = Files.readAllBytes(file.toPath());
            ByteBuffer header = ByteBuffer.wrap(source).order(ByteOrder.LITTLE_ENDIAN);
            int tag = start + header.getInt(start + 4) - 4 - (header.getShort(start + 42) & 0xffff);
            assertEquals(1, source[tag]);
            assertEquals(16, header.getShort(tag + 2) & 0xffff);
            acceptTornField(file, Arrays.copyOf(source, tag + 11));
        } finally {
            Files.deleteIfExists(file.toPath());
        }
    }

    @Test public void tornFixedFieldCannotLeaveOneToThreeUnexplainedBytes() throws Exception {
        File file = new File(tmp.getRoot(), "torn-fixed-gap");
        try {
            int start;
            try (AswfWriter.WriterSession writer = AswfWriter.createAppendOnly(file.getPath(), 2)) {
                writer.write(new long[]{9, 3}, 100);
                start = Math.toIntExact(file.length());
                byte[] gps = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
                        .putDouble(51.5).putDouble(12.75).array();
                writer.write(Spectrum.of(20000, 200, 1, 1, 0, new long[]{1, 0}, null,
                        java.util.Collections.singletonMap(1, gps)));
            }
            byte[] source = Files.readAllBytes(file.toPath());
            ByteBuffer original = ByteBuffer.wrap(source).order(ByteOrder.LITTLE_ENDIAN);
            int size = original.getInt(start + 4);
            int fields = original.getShort(start + 42) & 0xffff;
            int tag = start + size - 4 - fields;
            assertEquals(1, source[tag]);
            assertEquals(16, original.getShort(tag + 2) & 0xffff);
            for (int gap = 1; gap <= 3; gap++) {
                byte[] partial = Arrays.copyOf(source, tag + 3);
                ByteBuffer damaged = ByteBuffer.wrap(partial).order(ByteOrder.LITTLE_ENDIAN);
                damaged.putInt(start + 4, size + gap).putShort(start + 42, (short) (fields + gap));
                rejectPartialTelemetry(file, partial, "invalid partial TLV length");
            }
        } finally {
            Files.deleteIfExists(file.toPath());
        }
    }

    @Test public void tornTwoChannelGroupRejectsLowTlvByteWithOnlyImpossiblePayloads() throws Exception {
        File file = new File(tmp.getRoot(), "torn-group-low-byte");
        try {
            int start;
            try (AswfWriter.WriterSession writer = AswfWriter.createAppendOnly(file.getPath(), 2)) {
                writer.write(new long[]{9, 3}, 100);
                start = Math.toIntExact(file.length());
                writer.write(new long[]{1, 0}, 200);
            }
            byte[] source = Files.readAllBytes(file.toPath());
            byte[] partial = Arrays.copyOf(source, start + 43);
            ByteBuffer damaged = ByteBuffer.wrap(partial).order(ByteOrder.LITTLE_ENDIAN);
            damaged.putInt(start + 4, 68).put(start + 40, (byte) 64).put(start + 42, (byte) 16);
            rejectPartialTelemetry(file, partial, "unverified partial payload");
        } finally {
            Files.deleteIfExists(file.toPath());
        }
    }
}
