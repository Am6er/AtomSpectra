package aswf;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.zip.CRC32;

import static org.junit.Assert.*;

/** Every byte boundary in a genuinely interrupted append-only row. */
public class TailBoundaryTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    private static Object invoke(String cls, String method, Class<?>[] types, Object... args) throws Exception {
        Method m = Class.forName(cls).getMethod(method, types);
        try {
            return m.invoke(null, args);
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof Exception) throw (Exception) e.getCause();
            throw e;
        }
    }

    private static long count(int version, File file, boolean inspect) throws Exception {
        String pkg = version == 7 ? "aswf" : "aswf8";
        Object reader = invoke(pkg + ".AswfReader", inspect ? "inspectRecovery" : "openLive",
                new Class<?>[]{String.class}, file.getPath());
        try {
            return (Long) reader.getClass().getMethod("rowCount").invoke(reader);
        } finally {
            ((AutoCloseable) reader).close();
        }
    }

    private static int secondRow(byte[] bytes, int version) {
        int found = 0;
        for (int i = 0; i <= bytes.length - 4; i++) {
            if (bytes[i] == 'R' && bytes[i + 1] == 'O' && bytes[i + 2] == 'W'
                    && bytes[i + 3] == '0' + version && ++found == 2) return i;
        }
        throw new AssertionError("second row not found");
    }

    private void assertRejected(int version, String name, byte[] damaged) throws Exception {
        String pkg = version == 7 ? "aswf" : "aswf8";
        File copy = new File(tmp.getRoot(), name + "-" + version);
        Files.write(copy.toPath(), damaged);
        assertThrows(IOException.class, () -> count(version, copy, true));
        assertArrayEquals(damaged, Files.readAllBytes(copy.toPath()));
        assertThrows(IOException.class, () -> invoke(pkg + ".AswfWriter", "recover",
                new Class<?>[]{String.class}, copy.getPath()));
        assertArrayEquals(damaged, Files.readAllBytes(copy.toPath()));
    }

    private static void assertReplacedTail(int version, File copy) throws Exception {
        assertEquals(2, count(version, copy, true));
        long[] first = {1, 0, 0, 0, 0}, replacement = {7, 8, 9, 10, 11};
        if (version == 7) {
            try (AswfReader reader = AswfReader.open(copy.getPath())) {
                assertEquals(2, reader.rowCount());
                assertArrayEquals(first, reader.readRow(0).counts);
                assertArrayEquals(replacement, reader.readRow(1).counts);
                assertEquals(300, reader.readRow(1).durationUs);
                assertTrue(reader.readRow(1).fields.isEmpty());
            }
        } else {
            try (aswf8.AswfReader reader = aswf8.AswfReader.open(copy.getPath())) {
                assertEquals(2, reader.rowCount());
                assertArrayEquals(first, reader.readRow(0).counts);
                assertArrayEquals(replacement, reader.readRow(1).counts);
                assertEquals(300, reader.readRow(1).durationUs);
                assertTrue(reader.readRow(1).fields.isEmpty());
            }
        }
    }

    @Test public void allInterruptedRowPrefixesRecoverWithoutInventingCounts() throws Exception {
        for (int version : new int[]{7, 8}) for (int channels : new int[]{5, 65, 130}) {
            String pkg = version == 7 ? "aswf" : "aswf8";
            File source = new File(tmp.getRoot(), "source-" + version + "-" + channels);
            long[] first = new long[channels], second = new long[channels], replacement = new long[channels];
            for (int i = 0; i < channels; i++) {
                first[i] = i % 3;
                second[i] = i % 4;
                replacement[i] = 100 + i;
            }
            Object writer = invoke(pkg + ".AswfWriter", "createAppendOnly",
                    new Class<?>[]{String.class, int.class}, source.getPath(), channels);
            try {
                Method write = writer.getClass().getMethod("write", long[].class, long.class);
                write.invoke(writer, first, 100L);
                write.invoke(writer, second, 200L);
            } finally { ((AutoCloseable) writer).close(); }
            byte[] original = Files.readAllBytes(source.toPath());
            int row = secondRow(original, version);
            for (int cut = row; cut < original.length; cut++) {
                File copy = new File(tmp.getRoot(), "cut-" + version + "-" + channels + "-" + cut);
                byte[] prefix = Arrays.copyOf(original, cut);
                Files.write(copy.toPath(), prefix);
                try {
                    assertEquals(1, count(version, copy, true));
                } catch (IOException e) {
                    throw new AssertionError("v" + version + " cut=" + (cut - row)
                            + " channels=" + channels + " rowSize=" + (original.length - row), e);
                }
                assertArrayEquals(prefix, Files.readAllBytes(copy.toPath()));
                Object recovered = invoke(pkg + ".AswfWriter", "recover", new Class<?>[]{String.class}, copy.getPath());
                try {
                    recovered.getClass().getMethod("write", long[].class, long.class)
                            .invoke(recovered, replacement, 300L);
                    recovered.getClass().getMethod("complete").invoke(recovered);
                } finally { ((AutoCloseable) recovered).close(); }
                assertEquals(2, count(version, copy, true));
                Object reader = invoke(pkg + ".AswfReader", "open", new Class<?>[]{String.class}, copy.getPath());
                try {
                    Object row0 = reader.getClass().getMethod("readRow", long.class).invoke(reader, 0L);
                    Object row1 = reader.getClass().getMethod("readRow", long.class).invoke(reader, 1L);
                    assertArrayEquals(first, (long[]) row0.getClass().getField("counts").get(row0));
                    assertArrayEquals(replacement, (long[]) row1.getClass().getField("counts").get(row1));
                } finally { ((AutoCloseable) reader).close(); }
                assertArrayEquals(original, Files.readAllBytes(source.toPath()));
            }
        }
    }

    @Test public void malformedGroupedTailIsNeverRepairedOrModified() throws Exception {
        for (int version : new int[]{7, 8}) {
            String pkg = version == 7 ? "aswf" : "aswf8";
            File source = new File(tmp.getRoot(), "grouped-" + version);
            Object writer = invoke(pkg + ".AswfWriter", "createAppendOnly",
                    new Class<?>[]{String.class, int.class}, source.getPath(), 130);
            try {
                Method write = writer.getClass().getMethod("write", long[].class, long.class);
                long[] counts = new long[130];
                counts[0] = 1;
                write.invoke(writer, counts, 100L);
                for (int i = 0; i < counts.length; i++) counts[i] = i % 4;
                write.invoke(writer, counts, 200L);
            } finally { ((AutoCloseable) writer).close(); }
            byte[] original = Files.readAllBytes(source.toPath());
            int row = secondRow(original, version);
            assertEquals(64, original[row + 40] & 255);
            int[] offsets = {0, 8, 32, 36, 40, 41, 42, 44};
            byte[] values = {'X', 99, 99, 99, 63, 1, 1, 127};
            for (int i = 0; i < offsets.length; i++) {
                byte[] damaged = Arrays.copyOf(original, row + 46);
                damaged[row + offsets[i]] = values[i];
                File copy = new File(tmp.getRoot(), "bad-" + version + "-" + i);
                Files.write(copy.toPath(), damaged);
                assertThrows("v" + version + " offset " + offsets[i], IOException.class,
                        () -> count(version, copy, true));
                assertThrows(IOException.class, () -> invoke(pkg + ".AswfWriter", "recover",
                        new Class<?>[]{String.class}, copy.getPath()));
                assertArrayEquals(damaged, Files.readAllBytes(copy.toPath()));
            }
            // A sparse descriptor cannot fit in this declared G64 payload.
            byte[] sparse = Arrays.copyOf(original, row + 46);
            sparse[row + 44] = (byte) 0xc0;
            sparse[row + 45] = 0;
            File copy = new File(tmp.getRoot(), "bad-sparse-" + version);
            Files.write(copy.toPath(), sparse);
            assertThrows(IOException.class, () -> count(version, copy, true));
            assertThrows(IOException.class, () -> invoke(pkg + ".AswfWriter", "recover",
                    new Class<?>[]{String.class}, copy.getPath()));
            assertArrayEquals(sparse, Files.readAllBytes(copy.toPath()));

            byte[] impossibleIndex = Arrays.copyOf(original, row + 46);
            impossibleIndex[row + 44] = (byte) 0x82;
            impossibleIndex[row + 45] = (byte) 0xff;
            assertRejected(version, "impossible-index", impossibleIndex);

            byte[] raw = Arrays.copyOf(original, row + 45);
            ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).putInt(row + 4, 48 + 130 + 256);
            raw[row + 40] = 1;
            raw[row + 42] = raw[row + 43] = 0; // Low byte matches 256, high byte does not.
            assertRejected(version, "bad-raw-length", raw);
        }
    }

    @Test public void interruptedGroupedRowsWithTlvRecoverAtEveryByte() throws Exception {
        checkGroupedTlv(5);
    }

    @Test public void standardFieldSevenIsAllowedOnInterruptedGroupedRows() throws Exception {
        checkGroupedTlv(7);
    }

    private void checkGroupedTlv(int tag) throws Exception {
        for (int version : new int[]{7, 8}) {
            String pkg = version == 7 ? "aswf" : "aswf8";
            File source = new File(tmp.getRoot(), "tlv-source-" + version);
            Object writer = invoke(pkg + ".AswfWriter", "createAppendOnly",
                    new Class<?>[]{String.class, int.class}, source.getPath(), 5);
            try {
                writer.getClass().getMethod("write", long[].class, long.class)
                        .invoke(writer, new long[]{1, 0, 0, 0, 0}, 100L);
                byte[] ticks = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(1234).array();
                Class<?> spectrum = Class.forName(pkg + ".Spectrum");
                Object row = invoke(pkg + ".Spectrum", "of",
                        new Class<?>[]{long.class, long.class, long.class, long.class, int.class,
                                long[].class, double[].class, Map.class},
                        1234L, 200L, 1L, 1L, 0, new long[]{0, 1, 2, 3, 1}, null,
                        Collections.singletonMap(tag, ticks));
                writer.getClass().getMethod("write", spectrum).invoke(writer, row);
            } finally { ((AutoCloseable) writer).close(); }
            byte[] bytes = Files.readAllBytes(source.toPath());
            int row = secondRow(bytes, version);
            assertEquals(64, bytes[row + 40] & 255);
            assertEquals(12, bytes[row + 42] & 255);
            for (int cut = row; cut < bytes.length; cut++) {
                File copy = new File(tmp.getRoot(), "tlv-cut-" + version + "-" + cut);
                byte[] prefix = Arrays.copyOf(bytes, cut);
                Files.write(copy.toPath(), prefix);
                try {
                    assertEquals(1, count(version, copy, true));
                } catch (IOException e) {
                    throw new AssertionError("v" + version + " TLV cut=" + (cut - row), e);
                }
                Object recovered = invoke(pkg + ".AswfWriter", "recover", new Class<?>[]{String.class}, copy.getPath());
                try {
                    recovered.getClass().getMethod("write", long[].class, long.class)
                            .invoke(recovered, new long[]{7, 8, 9, 10, 11}, 300L);
                    recovered.getClass().getMethod("complete").invoke(recovered);
                } finally { ((AutoCloseable) recovered).close(); }
                assertReplacedTail(version, copy);
            }
            int payloadEnd = row + 44 + (bytes[row + 4] & 255) - 48 - 12;
            byte[] extraGroupByte = Arrays.copyOf(bytes, row + 45);
            extraGroupByte[row + 44] = 1;
            assertRejected(version, "extra-group-byte", extraGroupByte);
            extraGroupByte[row + 44] = (byte) 0x81;
            assertRejected(version, "impossible-sparse-length", extraGroupByte);
            byte[] oversizedTag = Arrays.copyOf(bytes, payloadEnd + 2);
            oversizedTag[payloadEnd] = 1;
            assertRejected(version, "oversized-tag", oversizedTag);
            byte[] wrongLength = Arrays.copyOf(bytes, payloadEnd + 3);
            wrongLength[payloadEnd + 2] = 7;
            assertRejected(version, "wrong-length", wrongLength);
            for (int forbidden : new int[]{9, 10, 0x8009, 0x800a, 0x4000, 0x8001}) {
                byte[] damaged = Arrays.copyOf(bytes, payloadEnd + 2);
                ByteBuffer.wrap(damaged).order(ByteOrder.LITTLE_ENDIAN).putShort(payloadEnd, (short) forbidden);
                assertRejected(version, "forbidden-tag-" + forbidden, damaged);
            }
            // An unknown optional tag permits variable lengths. A prefix cannot leave
            // room for only part of the next header, overrun the row or repeat the tag.
            for (int length : new int[]{5, 6, 7, 9, 257}) {
                for (int cut : new int[]{3, 4}) {
                    if (length == 257 && cut == 3) continue; // the observed low byte is still legal
                    byte[] damaged = Arrays.copyOf(bytes, payloadEnd + 4);
                    ByteBuffer.wrap(damaged).order(ByteOrder.LITTLE_ENDIAN)
                            .putShort(payloadEnd, (short) 1001).putShort(payloadEnd + 2, (short) length);
                    assertRejected(version, "invalid-size-" + length + "-" + cut,
                            Arrays.copyOf(damaged, payloadEnd + cut));
                }
            }
            for (int next : new int[]{1000, 1001}) {
                byte[] damaged = Arrays.copyOf(bytes, payloadEnd + 10);
                ByteBuffer.wrap(damaged).order(ByteOrder.LITTLE_ENDIAN)
                        .putShort(payloadEnd, (short) 1001).putShort(payloadEnd + 2, (short) 4)
                        .putShort(payloadEnd + 8, (short) next);
                assertRejected(version, "unordered-" + next, damaged);
            }
            for (int[] mutation : new int[][]{{0, 0}, {1, 0x80}, {2, 7}, {3, 1}}) {
                byte[] damaged = Arrays.copyOf(bytes, payloadEnd + 5);
                damaged[payloadEnd + mutation[0]] = (byte) mutation[1];
                File copy = new File(tmp.getRoot(), "bad-tlv-" + version + "-" + mutation[0]);
                Files.write(copy.toPath(), damaged);
                assertThrows(IOException.class, () -> count(version, copy, true));
                assertThrows(IOException.class, () -> invoke(pkg + ".AswfWriter", "recover",
                        new Class<?>[]{String.class}, copy.getPath()));
                assertArrayEquals(damaged, Files.readAllBytes(copy.toPath()));
            }
        }
    }

    @Test public void interruptedRawRowsWithTlvRecoverAtEveryByte() throws Exception {
        for (int version : new int[]{7, 8}) {
            String pkg = version == 7 ? "aswf" : "aswf8";
            File source = new File(tmp.getRoot(), "raw-tlv-source-" + version);
            Object writer = invoke(pkg + ".AswfWriter", "createAppendOnly",
                    new Class<?>[]{String.class, int.class}, source.getPath(), 5);
            try {
                writer.getClass().getMethod("write", long[].class, long.class)
                        .invoke(writer, new long[]{1, 0, 0, 0, 0}, 100L);
                byte[] ticks = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(1234).array();
                Object row = invoke(pkg + ".Spectrum", "of",
                        new Class<?>[]{long.class, long.class, long.class, long.class, int.class,
                                long[].class, double[].class, Map.class},
                        1234L, 200L, 1L, 1L, 0, new long[]{100000, 100001, 100002, 100003, 100004}, null,
                        Collections.singletonMap(5, ticks));
                writer.getClass().getMethod("write", Class.forName(pkg + ".Spectrum")).invoke(writer, row);
            } finally { ((AutoCloseable) writer).close(); }
            byte[] bytes = Files.readAllBytes(source.toPath());
            int row = secondRow(bytes, version);
            assertEquals(4, bytes[row + 40] & 255);
            assertEquals(12, bytes[row + 42] & 255);
            // Reject each mismatched length byte as soon as it is present, even
            // when the process stopped before writing any raw channel data.
            for (int offset : new int[]{42, 43}) {
                byte[] damaged = Arrays.copyOf(bytes, row + offset + 1);
                damaged[row + offset] ^= 1;
                assertRejected(version, "raw-header-" + offset, damaged);
            }
            for (int cut = row; cut < bytes.length; cut++) {
                File copy = new File(tmp.getRoot(), "raw-tlv-cut-" + version + "-" + cut);
                byte[] prefix = Arrays.copyOf(bytes, cut);
                Files.write(copy.toPath(), prefix);
                try {
                    assertEquals(1, count(version, copy, true));
                } catch (IOException e) {
                    throw new AssertionError("v" + version + " raw TLV cut=" + (cut - row), e);
                }
                Object recovered = invoke(pkg + ".AswfWriter", "recover", new Class<?>[]{String.class}, copy.getPath());
                try {
                    recovered.getClass().getMethod("write", long[].class, long.class)
                            .invoke(recovered, new long[]{7, 8, 9, 10, 11}, 300L);
                    recovered.getClass().getMethod("complete").invoke(recovered);
                } finally { ((AutoCloseable) recovered).close(); }
                assertReplacedTail(version, copy);
            }
        }
    }

    private static final class Mask15Source {
        final byte[] bytes;
        final int fullBoundary, differentialBoundary;

        Mask15Source(byte[] bytes, int fullBoundary, int differentialBoundary) {
            this.bytes = bytes;
            this.fullBoundary = fullBoundary;
            this.differentialBoundary = differentialBoundary;
        }
    }

    /** Deterministic mask-15 recording whose first new block stores a full STA7 image
     * and whose second new block stores a DIF7 image referring to that first block. */
    private Mask15Source mask15StateSource(int version, String name, boolean differential) throws Exception {
        String pkg = version == 7 ? "aswf" : "aswf8";
        File source = new File(tmp.getRoot(), name + "-" + version);
        byte[] published = null;
        int fullBoundary = -1, differentialBoundary = -1;
        Object writer = invoke(pkg + ".AswfWriter", "createLive",
                new Class<?>[]{String.class, int.class}, source.getPath(), 2);
        try {
            Class<?> spectrum = Class.forName(pkg + ".Spectrum");
            Method write = writer.getClass().getMethod("write", spectrum);
            Class<?>[] types = {long.class, long.class, long.class, long.class, int.class,
                    long[].class, double[].class, Map.class};
            for (int i = 0; i <= 512; i++) {
                long session = 1L + i / 64;
                long sequence = i % 64;
                long[] counts = {i + 1L, (i % 7) + 1L};
                Object row = invoke(pkg + ".Spectrum", "of", types,
                        1000L + i, 100L + i, session, sequence, 0, counts, null, null);
                write.invoke(writer, row);
                if (i == 255 || i == 511) {
                    writer.getClass().getMethod("syncCheckpoint").invoke(writer);
                }
                if (i == 255) {
                    fullBoundary = (int) source.length();
                    published = Files.readAllBytes(source.toPath());
                }
                if (i == 511) differentialBoundary = (int) source.length();
            }
        } finally {
            ((AutoCloseable) writer).close();
        }
        byte[] bytes = Files.readAllBytes(source.toPath());
        Mask15Source result = new Mask15Source(bytes,
                findCheckpointBoundary(bytes, 256), findCheckpointBoundary(bytes, 512));
        assertEquals(result.fullBoundary, fullBoundary);
        assertEquals(result.differentialBoundary, differentialBoundary);
        int firstImage = result.fullBoundary + 32;
        int secondImage = result.differentialBoundary + 32;
        assertEquals('S', bytes[firstImage]);
        assertEquals('D', bytes[secondImage]);
        assertEquals(result.fullBoundary, ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                .getLong(secondImage + 60));
        assertTrue(ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getInt(secondImage + 68) > 20);
        if (!differential) System.arraycopy(published, 0, bytes, 0, published.length);
        return result;
    }

    /** Locates the publication whose row count is given through the one checkpoint layout,
     * independent of the two alternating slot addresses used by the writer. */
    private static int findCheckpointBoundary(byte[] bytes, long rows) {
        long best = -1;
        for (int slot = 0; slot < 2; slot++) {
            int at = dataStart(bytes) - 96 + 48 * slot;
            ByteBuffer b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
            if (b.getLong(at + 16) == rows) best = Math.max(best, b.getLong(at + 24));
        }
        if (best < 0 || best > Integer.MAX_VALUE) throw new AssertionError("checkpoint not found");
        return (int) best;
    }

    private static int dataStart(byte[] bytes) {
        ByteBuffer b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        int metadata = b.getInt(8);
        int channels = b.getShort(12) & 0xffff;
        if (channels == 0) channels = 65536;
        int baseKind = bytes[14] & 255;
        int baseline = baseKind == 0 ? 0 : baseKind == 1 ? channels * 4 : channels * 8;
        return 32 + metadata + baseline + 96;
    }

    private static long[] deterministicCounts(int row) {
        return new long[]{row + 1L, (row % 7) + 1L};
    }

    private static void assertRowCountsAndDuration(Object reader, long index,
                                                   long[] counts, long durationUs) throws Exception {
        Object row = reader.getClass().getMethod("readRow", long.class).invoke(reader, index);
        assertArrayEquals(counts, (long[]) row.getClass().getField("counts").get(row));
        assertEquals(durationUs, ((Long) row.getClass().getField("durationUs").get(row)).longValue());
    }

    private static void repairImageCrc(byte[] bytes, int image, int length) {
        CRC32 crc = new CRC32();
        crc.update(bytes, image, length - 4);
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(image + length - 4, (int) crc.getValue());
    }

    private void assertTornMask15StatePrefixes(int version, boolean differential) throws Exception {
        String pkg = version == 7 ? "aswf" : "aswf8";
        Mask15Source source = mask15StateSource(version, differential ? "diff-state" : "full-state", differential);
        byte[] original = source.bytes;
        int base = differential ? source.differentialBoundary : source.fullBoundary;
        int image = base + 32;
        int length = ByteBuffer.wrap(original).order(ByteOrder.LITTLE_ENDIAN).getInt(image + 4);
        int rowStart = image + length;
        int completeRows = differential ? 512 : 256;
        int lastComplete = completeRows - 1;
        int dataStart = dataStart(original);
        byte[] intactRows = Arrays.copyOfRange(original, dataStart, base);
        String kind = differential ? "DIF" : "STA";
        File copy = new File(tmp.getRoot(), "torn-" + kind + "-" + version);
        for (int cut = base; cut <= rowStart; cut++) {
            String at = "v" + version + " " + kind + " cut=" + (cut - base);
            byte[] prefix = Arrays.copyOf(original, cut);
            Files.write(copy.toPath(), prefix);
            try {
                assertEquals(at, completeRows, count(version, copy, true));
            } catch (IOException e) {
                throw new AssertionError(at, e);
            }
            assertArrayEquals(at, prefix, Files.readAllBytes(copy.toPath()));
            Object visible = invoke(pkg + ".AswfReader", "openLive", new Class<?>[]{String.class}, copy.getPath());
            try {
                assertEquals(at, (long) completeRows, visible.getClass().getMethod("rowCount").invoke(visible));
                assertRowCountsAndDuration(visible, lastComplete, deterministicCounts(lastComplete), 100L + lastComplete);
            } finally {
                ((AutoCloseable) visible).close();
            }
            Object recovered = invoke(pkg + ".AswfWriter", "recover",
                    new Class<?>[]{String.class}, copy.getPath());
            try {
                assertEquals(at, (long) completeRows, recovered.getClass().getMethod("rowCount").invoke(recovered));
                assertArrayEquals(at, prefix, Files.readAllBytes(copy.toPath()));
                recovered.getClass().getMethod("write", long[].class, long.class)
                        .invoke(recovered, new long[]{9, 10}, 300L);
                recovered.getClass().getMethod("complete").invoke(recovered);
            } finally {
                ((AutoCloseable) recovered).close();
            }
            byte[] after = Files.readAllBytes(copy.toPath());
            assertArrayEquals(at, intactRows, Arrays.copyOfRange(after, dataStart, base));
            Object reader = invoke(pkg + ".AswfReader", "open", new Class<?>[]{String.class}, copy.getPath());
            try {
                assertEquals(at, completeRows + 1L, reader.getClass().getMethod("rowCount").invoke(reader));
                assertRowCountsAndDuration(reader, lastComplete, deterministicCounts(lastComplete), 100L + lastComplete);
                assertRowCountsAndDuration(reader, completeRows, new long[]{9, 10}, 300L);
            } finally {
                ((AutoCloseable) reader).close();
            }
        }
    }

    @Test public void tornFullMask15StatePrefixesPreserveLastCompleteRowInBothVersions() throws Exception {
        for (int version : new int[]{7, 8}) assertTornMask15StatePrefixes(version, false);
    }

    @Test public void tornDifferentialMask15StateAndReferencePreserveLastCompleteRowInBothVersions() throws Exception {
        for (int version : new int[]{7, 8}) assertTornMask15StatePrefixes(version, true);
    }

    private void assertDamagedStateRejected(int version, byte[] damaged, int rows, String label) throws Exception {
        String pkg = version == 7 ? "aswf" : "aswf8";
        File copy = new File(tmp.getRoot(), "damaged-state-" + version + "-" + label.replace(' ', '-'));
        Files.write(copy.toPath(), damaged);
        int last = rows - 1;
        try {
            assertEquals(label, rows, count(version, copy, true));
            Object visible = invoke(pkg + ".AswfReader", "openLive", new Class<?>[]{String.class}, copy.getPath());
            try {
                assertEquals(label, (long) rows, visible.getClass().getMethod("rowCount").invoke(visible));
                assertRowCountsAndDuration(visible, last, deterministicCounts(last), 100L + last);
            } finally {
                ((AutoCloseable) visible).close();
            }
        } catch (IOException refused) {
            // A damaged pending header may refuse even read-only snapshots.
        }
        assertArrayEquals(label, damaged, Files.readAllBytes(copy.toPath()));
        assertThrows(label, IOException.class, () -> invoke(pkg + ".AswfWriter", "recover",
                new Class<?>[]{String.class}, copy.getPath()));
        assertArrayEquals(label, damaged, Files.readAllBytes(copy.toPath()));
    }

    private void assertMask15StateFieldsRejected(int version, boolean differential) throws Exception {
        Mask15Source source = mask15StateSource(version, differential ? "damage-diff" : "damage-full", differential);
        byte[] original = source.bytes;
        int base = differential ? source.differentialBoundary : source.fullBoundary;
        int image = base + 32;
        ByteBuffer b = ByteBuffer.wrap(original).order(ByteOrder.LITTLE_ENDIAN);
        int length = b.getInt(image + 4);
        int rowStart = image + length;
        int[] offsets = differential
                ? new int[]{0, 4, 8, 12, 20, 28, 36, 44, 48, 52, 56, 60, 68, 72, 76, length - 8, length - 4}
                : new int[]{0, 4, 8, 12, 20, 28, 36, 44, 48, 52, 56, 60, 64, 68, length - 4};
        for (int offset : offsets) {
            String field = "v" + version + " " + (differential ? "DIF " : "STA ") + "offset=" + offset;
            // A torn image exposes a prefix of the expected bytes. Every present field
            // must match; recovery may not discard or rewrite the last complete row.
            byte[] torn = Arrays.copyOf(original, rowStart - 1);
            torn[image + offset] ^= 1;
            assertDamagedStateRejected(version, torn, differential ? 512 : 256, field + " torn");

            // Even a rewritten image checksum cannot make a complete but altered
            // state image, or its DIF7 reference, authoritative for recovery.
            if (offset != 4 && offset != length - 4) {
                byte[] complete = Arrays.copyOf(original, rowStart);
                complete[image + offset] ^= 1;
                repairImageCrc(complete, image, length);
                assertDamagedStateRejected(version, complete, differential ? 512 : 256, field + " repaired");
            }
        }
    }

    @Test public void damagedMask15StateFieldsAndDifferentialReferenceAreRejectedWithoutRewritingRows() throws Exception {
        for (int version : new int[]{7, 8}) {
            assertMask15StateFieldsRejected(version, false);
            assertMask15StateFieldsRejected(version, true);
        }
    }

    private static long[] groupedFirstCounts(int channels) {
        long[] counts = new long[channels];
        for (int i = 0; i < channels; i++) counts[i] = 1 + (i % 7);
        return counts;
    }

    /** Packed one-, two- and four-bit groups, with padding in the partial last group where applicable. */
    private static long[] groupedTailCounts(int channels) {
        if (channels < 129 || channels > 192) throw new IllegalArgumentException("channels");
        long[] counts = new long[channels];
        for (int i = 0; i < channels; i++) {
            if (i < 64) counts[i] = 1;
            else if (i < 128) counts[i] = i % 4;
            else if (channels == 129) counts[i] = 1;
            else if (channels == 133) counts[i] = i == 129 ? 4 : 1;
            else counts[i] = 1 + (i % 3);
        }
        return counts;
    }

    private static void writeInterruptedGroupedTail(int version, File source, int channels,
                                                    long[] first, long[] second) throws Exception {
        String pkg = version == 7 ? "aswf" : "aswf8";
        Object writer = invoke(pkg + ".AswfWriter", "createAppendOnly",
                new Class<?>[]{String.class, int.class}, source.getPath(), channels);
        try {
            writer.getClass().getMethod("write", long[].class, long.class).invoke(writer, first, 100L);
            byte[] ticks = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(1234L).array();
            Object row = invoke(pkg + ".Spectrum", "of",
                    new Class<?>[]{long.class, long.class, long.class, long.class, int.class,
                            long[].class, double[].class, Map.class},
                    1234L, 200L, 1L, 1L, 0, second, null, Collections.singletonMap(5, ticks));
            writer.getClass().getMethod("write", Class.forName(pkg + ".Spectrum")).invoke(writer, row);
        } finally {
            ((AutoCloseable) writer).close();
        }
    }

    @Test public void interruptedMixedDescriptorGroupedRowsRecoverAtEveryByte() throws Exception {
        for (int version : new int[]{7, 8}) for (int channels : new int[]{129, 133, 143, 191}) {
            String pkg = version == 7 ? "aswf" : "aswf8";
            String at = "v" + version + " channels=" + channels;
            long[] first = groupedFirstCounts(channels);
            long[] replacement = new long[channels];
            for (int i = 0; i < channels; i++) replacement[i] = 100 + i;
            File source = new File(tmp.getRoot(), "mixed-g64-source-" + version + "-" + channels);
            writeInterruptedGroupedTail(version, source, channels, first, groupedTailCounts(channels));
            byte[] original = Files.readAllBytes(source.toPath());
            int row = secondRow(original, version);
            int rowsStart = dataStart(original);
            assertEquals(at, 64, original[row + 40] & 255);
            assertEquals(at, 1, original[row + 44] & 255);
            for (int cut = row; cut < original.length; cut++) {
                String where = at + " cut=" + (cut - row);
                File copy = new File(tmp.getRoot(), "mixed-g64-cut-" + version + "-" + channels + "-" + cut);
                byte[] prefix = Arrays.copyOf(original, cut);
                Files.write(copy.toPath(), prefix);
                try {
                    assertEquals(where, 1L, count(version, copy, true));
                } catch (IOException e) {
                    throw new AssertionError(where, e);
                }
                assertArrayEquals(where, prefix, Files.readAllBytes(copy.toPath()));
                Object recovered = invoke(pkg + ".AswfWriter", "recover",
                        new Class<?>[]{String.class}, copy.getPath());
                try {
                    assertEquals(where, 1L, ((Long) recovered.getClass().getMethod("rowCount")
                            .invoke(recovered)).longValue());
                    recovered.getClass().getMethod("write", long[].class, long.class)
                            .invoke(recovered, replacement, 300L);
                    recovered.getClass().getMethod("complete").invoke(recovered);
                } finally {
                    ((AutoCloseable) recovered).close();
                }
                assertEquals(where, 2L, count(version, copy, true));
                Object reader = invoke(pkg + ".AswfReader", "open",
                        new Class<?>[]{String.class}, copy.getPath());
                try {
                    assertEquals(where, 2L, ((Long) reader.getClass().getMethod("rowCount")
                            .invoke(reader)).longValue());
                    assertRowCountsAndDuration(reader, 0L, first, 100L);
                    assertRowCountsAndDuration(reader, 1L, replacement, 300L);
                    Object last = reader.getClass().getMethod("readRow", long.class).invoke(reader, 1L);
                    assertTrue(where, ((Map<?, ?>) last.getClass().getField("fields").get(last)).isEmpty());
                } finally {
                    ((AutoCloseable) reader).close();
                }
                byte[] after = Files.readAllBytes(copy.toPath());
                assertArrayEquals(where, Arrays.copyOfRange(original, rowsStart, row),
                        Arrays.copyOfRange(after, rowsStart, row));
                assertArrayEquals(where, original, Files.readAllBytes(source.toPath()));
            }
        }
    }

    @Test public void nonzeroGroupedPaddingBitsInPartialPrefixesAreRejectedWithoutModification() throws Exception {
        int[] channelCounts = {129, 133, 143, 191};
        int[] lastDescriptors = {1, 4, 2, 2};
        for (int version : new int[]{7, 8}) for (int choice = 0; choice < channelCounts.length; choice++) {
            int channels = channelCounts[choice];
            String at = "v" + version + " channels=" + channels;
            long[] first = groupedFirstCounts(channels);
            File source = new File(tmp.getRoot(), "padding-g64-source-" + version + "-" + channels);
            writeInterruptedGroupedTail(version, source, channels, first, groupedTailCounts(channels));
            byte[] original = Files.readAllBytes(source.toPath());
            int row = secondRow(original, version);
            ByteBuffer header = ByteBuffer.wrap(original).order(ByteOrder.LITTLE_ENDIAN);
            assertEquals(at, 64, original[row + 40] & 255);
            assertEquals(at, 0, original[row + 41] & 255);
            assertEquals(at, 12, header.getShort(row + 42) & 0xffff);
            int p = row + 44;
            assertEquals(at + " first descriptor", 1, original[p++] & 255);
            p += (64 + 7) / 8;
            assertEquals(at + " second descriptor", 2, original[p++] & 255);
            p += (64 * 2 + 7) / 8;
            int descriptor = original[p++] & 255;
            assertEquals(at + " last descriptor", lastDescriptors[choice], descriptor);
            int bits = (channels - 128) * descriptor;
            int padding = bits & 7;
            assertTrue(at + " padding bits", padding > 0);
            int lastByte = p + (bits + 7) / 8 - 1;
            assertEquals(at + " canonical padding", 0, (original[lastByte] & 255) >>> padding);
            int payloadEnd = lastByte + 1;
            int rowSize = header.getInt(row + 4);
            assertEquals(at + " row size", rowSize, payloadEnd - row + 12 + 4);
            assertEquals(at + " file size", rowSize, original.length - row);
            byte[] intact = Arrays.copyOf(original, payloadEnd);
            File intactCopy = new File(tmp.getRoot(), "padding-g64-intact-" + version + "-" + channels);
            Files.write(intactCopy.toPath(), intact);
            assertEquals(at + " intact prefix", 1L, count(version, intactCopy, true));
            assertArrayEquals(at + " intact prefix bytes", intact, Files.readAllBytes(intactCopy.toPath()));
            for (int bit = padding; bit < 8; bit++) {
                byte[] damaged = Arrays.copyOf(original, payloadEnd);
                damaged[lastByte] |= (byte) (1 << bit);
                assertRejected(version, "g64-padding-" + channels + "-bit-" + bit, damaged);
            }
        }
    }
}
