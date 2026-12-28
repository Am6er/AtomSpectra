package aswf;

import org.junit.Test;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32;

import static org.junit.Assert.*;

/** Validate the state used to resume a live recording without scanning earlier blocks. */
public class WriterStateTest {
    private static WriterState decode(byte[] bytes, long rows) throws Exception {
        return WriterState.decode(bytes, 33, 4, rows, 128, 0);
    }

    private static void invalidate(byte[] valid, int position, int value, long rows) {
        byte[] bytes = valid.clone();
        ByteBuffer view = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        view.putInt(position, value);
        CRC32 crc = new CRC32();
        crc.update(bytes, 0, bytes.length - 4);
        view.putInt(bytes.length - 4, (int) crc.getValue());
        assertThrows("offset " + position + " value " + value, IOException.class, () -> decode(bytes, rows));
    }

    @Test public void disjointIntervalsMergeFromBothSidesAndRejectRepeatedRows() throws Exception {
        WriterState state = new WriterState();
        assertEquals(1, state.intervalsAfter(12, 4));
        state.add(12, 4);
        assertEquals(1, state.intervalsAfter(12, 3));
        state.add(12, 3);
        state.add(12, 1);
        assertFalse(state.contains(12, 2));
        assertEquals(1, state.intervalsAfter(12, 2));
        state.add(12, 2);
        assertEquals(1, state.ranges.get(12L).size());
        for (long i = 1; i <= 4; ++i) assertTrue(state.contains(12, i));
        assertThrows(IOException.class, () -> state.add(12, 3));
        assertThrows(IOException.class, () -> state.checkSegment(4));
        state.add(12, 5);
        state.checkSegment(5);
        state.add(13, 0);
        assertThrows(IOException.class, () -> state.checkSegment(6));
        WriterState copy = decode(state.encode(33, 4, 6, 128, 0), 6);
        assertEquals(state.ranges, copy.ranges);
        assertEquals(13, copy.lastSession);
        assertEquals(0, copy.lastSequence);
    }

    @Test public void segmentCanCrossUnsignedWrapAndUseTheWholeSequenceSpace() throws Exception {
        WriterState state = new WriterState();
        state.checkSegment(0);
        state.add(9, 0xffffffffL);
        state.add(9, 0);
        state.checkSegment(2);
        state.add(9, 2);
        assertThrows(IOException.class, () -> state.checkSegment(3));
        state.add(9, 1);
        state.add(9, 3);
        state.checkSegment(5);
        // A single serialized range represents 2^32 rows without allocating a row per identity.
        WriterState full = new WriterState();
        full.add(9, 0);
        full.ranges.get(9L).put(0L, 0xffffffffL);
        full.lastSequence = 0xffffffffL;
        decode(full.encode(33, 4, 0x100000000L, 128, 0), 0x100000000L).checkSegment(0x100000000L);
    }

    @Test public void corruptStateIsRejectedEvenWithAnUpdatedChecksum() throws Exception {
        WriterState state = new WriterState();
        state.add(1, 0);
        state.add(1, 3);
        state.units.put("a", "m");
        state.units.put("b", "s");
        byte[] valid = state.encode(33, 4, 2, 128, 0);
        assertEquals(state.units, decode(valid, 2).units);
        for (int offset : new int[]{0, 4, 8, 12, 20, 28, 36, 44, 48, 52, 56, 84, 88})
            invalidate(valid, offset, 65537, 2);
        invalidate(valid, 64, 1, 2);    // reversed interval
        invalidate(valid, 72, 0, 2);    // decreasing session id
        invalidate(valid, 76, 0, 2);    // duplicate interval
        invalidate(valid, 76, 1, 2);    // unmerged adjacent intervals
        invalidate(valid, 56, 0, 2);    // trailing bytes
        invalidate(valid, 56, 3, 2);    // absent unit
        invalidate(valid, 84, 0, 2);    // empty name
        invalidate(valid, 88, 0, 2);    // empty unit
        invalidate(valid, 88, 32, 2);   // valid field length, beyond remaining bytes
        invalidate(valid, 80, 4, 2);    // valid intervals containing one excess row
        invalidate(valid, 92, 0x00016dff, 2); // invalid UTF-8
        invalidate(valid, 100, 0x73610000, 2); // same name as first unit
        WriterState empty = new WriterState();
        byte[] header = empty.encode(33, 4, 0, 128, 0);
        invalidate(header, 44, 1, 0);
        invalidate(header, 48, 1, 0);
        invalidate(header, 52, 1, 0);
        assertThrows(IOException.class, () -> decode(Arrays.copyOf(header, 63), 0));
        assertThrows(IOException.class, () -> decode(new byte[WriterState.MAX_BYTES + 1], 0));
        empty.units.put("temperature", "C");
        byte[] emptyWithUnits = empty.encode(33, 4, 0, 128, 0);
        assertEquals("STA" + Codec.MAJOR + " last identity", assertThrows(IOException.class,
                () -> decode(emptyWithUnits, 0)).getMessage());
        header[63] ^= 1;
        assertThrows(IOException.class, () -> decode(header, 0));
    }

    @Test public void stateBudgetAccountsForBothIntervalsAndSensorBytes() throws Exception {
        WriterState state = new WriterState();
        char[] unit = new char[65536];
        Arrays.fill(unit, 'x');
        String max = new String(unit);
        for (int i = 0; i < 63; ++i) state.units.put(String.valueOf((char) (33 + i)), max);
        state.units.put("z", max.substring(0, 65536 - 64 - 64 * 9));
        assertEquals(WriterState.MAX_BYTES - 64, WriterState.unitBytes(state.units));
        state.checkBudget();
        state.add(1, 1);
        assertThrows(IOException.class, state::checkBudget);
        state.units.clear();
        state.units.put("u", max + "x");
        assertThrows(IOException.class, () -> state.encode(33, 4, 1, 128, 0));
        state.units.clear();
        state.units.put(max + "x", "u");
        assertThrows(IOException.class, () -> state.encode(33, 4, 1, 128, 0));
        state.units.clear();
        assertFalse(state.contains(1, 0));
        assertEquals(2, state.intervalsAfter(1, 3));
        assertThrows(IOException.class, () -> state.checkSegment(0x100000001L));
        for (int i = 1; i < 65536; i++) state.add(1, 2L * i + 1);
        assertEquals(65536, state.ranges.get(1L).size());
        assertThrows(IOException.class, () -> state.add(1, 131073));
        assertThrows(IOException.class, () -> state.encode(33, 4, 65537, 128, 0));
    }

    @Test public void sensorEntryLimitIsIndependentOfTheByteBudget() throws Exception {
        WriterState state = new WriterState();
        state.add(1, 0);
        for (int i = 0; i < 65536; i++) state.units.put("T" + i, "K");
        WriterState restored = decode(state.encode(33, 4, 1, 128, 0), 1);
        assertEquals(65536, restored.units.size());
        assertEquals("K", restored.units.get("T65535"));
        restored.units.put("T65536", "K");
        assertTrue(WriterState.unitBytes(restored.units) < WriterState.MAX_BYTES - 76);
        assertEquals("STA" + Codec.MAJOR + " entry limit", assertThrows(IOException.class,
                () -> restored.encode(33, 4, 1, 128, 0)).getMessage());
    }

    @Test public void sensorLimitsCountUtf8BytesAndPreserveLexicographicOrder() throws Exception {
        char[] chars = new char[32768];
        Arrays.fill(chars, 'я');
        String max = new String(chars);
        assertEquals(65545, WriterState.unitBytes(Collections.singletonMap(max, "V")));
        for (String invalid : new String[]{"", max + "x", "\ud800"}) {
            assertThrows(IOException.class, () -> WriterState.unitBytes(Collections.singletonMap(invalid, "V")));
            assertThrows(IOException.class, () -> WriterState.unitBytes(Collections.singletonMap("V", invalid)));
        }
        WriterState state = new WriterState();
        state.add(1, 1);
        state.units.put("я", "В");
        state.units.put("a", "V");
        state.units.put("aa", "mV");
        state.checkBudget();
        WriterState copy = decode(state.encode(33, 4, 1, 128, 0), 1);
        assertEquals(Arrays.asList("a", "aa", "я"), Arrays.asList(copy.units.keySet().toArray()));
        for (int i = 0; i < 64; ++i) state.units.put("sensor" + i, max);
        assertThrows(IOException.class, state::checkBudget);
        assertThrows(IOException.class, () -> state.encode(33, 4, 1, 128, 0));
    }

    @Test public void resumeRejectsStateWhoseLastIdentityBelongsToAnEarlierRow() throws Exception {
        Path file = Files.createTempFile("writer-state-resume-", ".aswf");
        Files.delete(file);
        try {
            try (AswfWriter.WriterSession writer = AswfWriter.openRawHeader(file.toString(),
                    "{\"kind\":\"export\",\"source\":\"native\"}", 2, 4, 7, 0, null)) {
                writer.write(Spectrum.of(1000, 1000, 1, 0, 0, new long[]{1, 2}, null, null));
                writer.write(Spectrum.of(2000, 1000, 2, 9, 0, new long[]{3, 4}, null, null));
                writer.complete();
            }
            byte[] bytes = Files.readAllBytes(file);
            ByteBuffer view = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
            int trailer = -1;
            for (int p = bytes.length - 64; p >= 0; --p) {
                if (bytes[p] == 'S' && bytes[p + 1] == 'T' && bytes[p + 2] == 'A' && bytes[p + 3] == '0' + Codec.MAJOR
                        && view.getInt(p + 4) == bytes.length - p) {
                    trailer = p;
                    break;
                }
            }
            assertTrue("closed STA" + Codec.MAJOR + " trailer", trailer >= 0);
            assertEquals(2, view.getInt(trailer + 44));
            assertEquals(9, view.getInt(trailer + 48));
            // Both replacement values identify a real earlier row; only the last identity is wrong.
            view.putInt(trailer + 44, 1);
            view.putInt(trailer + 48, 0);
            CRC32 crc = new CRC32();
            crc.update(bytes, trailer, bytes.length - trailer - 4);
            view.putInt(bytes.length - 4, (int) crc.getValue());
            Files.write(file, bytes);

            try (AswfReader reader = AswfReader.openLive(file.toString())) {
                assertEquals(2, reader.rowCount());
                assertEquals("STA" + Codec.MAJOR + " last row mismatch",
                        assertThrows(IOException.class, reader::validateFastResumeTail).getMessage());
            }
            assertThrows(IOException.class, () -> AswfWriter.resume(file.toString()));
            assertArrayEquals(bytes, Files.readAllBytes(file));

            // Restore the exact valid trailer. Resume must accept the same recording now.
            view.putInt(trailer + 44, 2);
            view.putInt(trailer + 48, 9);
            crc.reset();
            crc.update(bytes, trailer, bytes.length - 4 - trailer);
            view.putInt(bytes.length - 4, (int) crc.getValue());
            Files.write(file, bytes);
            try (AswfWriter.WriterSession writer = AswfWriter.resume(file.toString())) {
                writer.write(Spectrum.of(3000, 1000, 2, 10, 0, new long[]{5, 6}, null, null));
                writer.complete();
            }
            try (AswfReader reader = AswfReader.open(file.toString())) {
                assertEquals(3, reader.rowCount());
                assertArrayEquals(new long[]{1, 2}, reader.readRow(0).counts);
                assertArrayEquals(new long[]{3, 4}, reader.readRow(1).counts);
                assertArrayEquals(new long[]{5, 6}, reader.readRow(2).counts);
                assertEquals(2, reader.readRow(2).session);
                assertEquals(10, reader.readRow(2).sequence);
            }
        } finally {
            Files.deleteIfExists(file);
        }
    }

    @Test public void mergeBoundariesRejectDuplicatesWithoutChangingState() throws Exception {
        WriterState state = new WriterState();
        state.add(5, 8);
        state.add(5, 10);
        state.add(5, 7); // Right neighbour only: [7, 8], [10, 10], with row 9 missing.
        assertEquals(2, state.ranges.get(5L).size());
        assertEquals(8L, state.ranges.get(5L).get(7L).longValue());
        assertEquals(2, state.intervalsAfter(5, 11));
        state.add(5, 11);
        assertEquals(11L, state.ranges.get(5L).get(10L).longValue());
        assertEquals(1, state.intervalsAfter(5, 9));
        state.add(5, 9); // Bridges both neighbours without counting the rows twice.
        assertEquals(1, state.ranges.get(5L).size());
        assertEquals(11L, state.ranges.get(5L).get(7L).longValue());

        state.add(6, 0xffffffffL);
        state.add(6, 0xfffffffeL); // Right neighbour only, adjacent to the unsigned limit.
        assertEquals(0xffffffffL, state.ranges.get(6L).get(0xfffffffeL).longValue());
        assertEquals(3, state.intervalsAfter(6, 0L)); // One new interval, not a merge with zero.
        state.add(6, 0L); // Zero is not numerically adjacent to the largest u32 value.
        assertEquals(2, state.ranges.get(6L).size());
        assertEquals(0L, state.ranges.get(6L).get(0L).longValue());
        assertEquals(0xffffffffL, state.ranges.get(6L).get(0xfffffffeL).longValue());

        byte[] before = state.encode(33, 4, 8, 128, 0);
        WriterState loaded = decode(before, 8);
        assertEquals(state.ranges, loaded.ranges);
        assertEquals(6, loaded.lastSession);
        assertEquals(0, loaded.lastSequence);
        long[][] duplicates = {{5, 7}, {5, 9}, {5, 11}, {6, 0}, {6, 0xfffffffeL}, {6, 0xffffffffL}};
        for (long[] duplicate : duplicates) {
            assertThrows(IOException.class, () -> state.add(duplicate[0], duplicate[1]));
            assertArrayEquals(before, state.encode(33, 4, 8, 128, 0));
            assertEquals(6, state.lastSession);
            assertEquals(0, state.lastSequence);
        }

        state.add(5, 12);
        assertEquals(12L, state.ranges.get(5L).get(7L).longValue());
        WriterState extended = decode(state.encode(33, 4, 9, 128, 0), 9);
        assertEquals(state.ranges, extended.ranges);
        assertEquals(5, extended.lastSession);
        assertEquals(12, extended.lastSequence);
    }

    @Test public void tlvAreaOverflowIsRejectedAtomicallyAndKeepsAllowedBoundary() throws Exception {
        Path file = Files.createTempFile("writer-tlv-limit-", ".aswf");
        Files.delete(file);
        try {
            byte[] tail = {9, 8, 7, 6, 5};
            byte[] first = new byte[32768];
            byte[] second = new byte[65535 - 8 - first.length];
            for (int i = 0; i < first.length; ++i) first[i] = (byte) (i * 17 + 3);
            for (int i = 0; i < second.length; ++i) second[i] = (byte) (i * 29 - 7);
            Map<Integer, byte[]> boundary = new LinkedHashMap<>();
            boundary.put(16384, first);
            boundary.put(16385, second);
            assertEquals(65535, 8 + first.length + second.length);
            String metadata = "{\"kind\":\"export\",\"source\":\"native\","
                    + "\"fields\":{\"16384\":\"private.first\",\"16385\":\"private.second\"}}";
            try (AswfWriter.WriterSession writer = AswfWriter.openRawHeader(file.toString(), metadata,
                    2, 4, 15, 0, null)) {
                writer.write(Spectrum.of(1000, 100, 11, 0, 0, new long[]{5, 0}, null, boundary));
                assertEquals(1, writer.rowCount());
                assertEquals(11, writer.lastSession());
                assertEquals(0, writer.lastSequence());
                byte[] committed = Files.readAllBytes(file);

                Map<Integer, byte[]> overLimit = new LinkedHashMap<>();
                overLimit.put(16384, first);
                overLimit.put(16385, Arrays.copyOf(second, second.length + 1));
                assertThrows(IOException.class, () -> writer.write(
                        Spectrum.of(2000, 200, 11, 1, 0, new long[]{6, 7}, null, overLimit)));
                assertArrayEquals(committed, Files.readAllBytes(file));
                assertEquals(1, writer.rowCount());
                assertEquals(11, writer.lastSession());
                assertEquals(0, writer.lastSequence());


                writer.write(Spectrum.of(3000, 300, 11, 2, 0, new long[]{8, 9}, null,
                        Collections.singletonMap(16385, tail)));
                assertEquals(2, writer.rowCount());
                writer.complete();
            }
            try (AswfReader reader = AswfReader.open(file.toString())) {
                assertEquals(2, reader.rowCount());
                List<Spectrum> rows = reader.readAll();
                assertEquals(2, rows.size());
                Spectrum bounded = rows.get(0);
                assertEquals(1000, bounded.endTicks);
                assertEquals(100, bounded.durationUs);
                assertEquals(11, bounded.session);
                assertEquals(0, bounded.sequence);
                assertArrayEquals(new long[]{5, 0}, bounded.counts);
                assertEquals(2, bounded.fields.size());
                assertArrayEquals(first, bounded.fields.get(16384));
                assertArrayEquals(second, bounded.fields.get(16385));
                Spectrum continued = rows.get(1);
                assertEquals(3000, continued.endTicks);
                assertEquals(300, continued.durationUs);
                assertEquals(11, continued.session);
                assertEquals(2, continued.sequence);
                assertArrayEquals(new long[]{8, 9}, continued.counts);
                assertEquals(1, continued.fields.size());
                assertArrayEquals(tail, continued.fields.get(16385));
            }
        } finally {
            Files.deleteIfExists(file);
        }
    }

    @Test public void emptyFieldsWriteNoTlvBytesAndDuplicateTlvIdsFailAtomically() throws Exception {
        Path file = Files.createTempFile("writer-empty-tlv-", ".aswf");
        Files.delete(file);
        try {
            byte[] temperature = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(36.5f).array();
            try (AswfWriter.WriterSession writer = AswfWriter.open(file.toString(), 2)) {
                writer.write(Spectrum.of(1111, 222, 7, 3, 0, new long[]{4, 5}, null,
                        Collections.<Integer, byte[]>emptyMap()));
                assertEquals(1, writer.rowCount());
                byte[] committed = Files.readAllBytes(file);
                ByteBuffer view = ByteBuffer.wrap(committed).order(ByteOrder.LITTLE_ENDIAN);
                int row = 32 + view.getInt(8);
                assertEquals(committed.length - row, view.getInt(row + 4));
                assertEquals(0, view.getShort(row + 42));

                byte[] telemetry = "{\"temp\":{\"unit\":\"C\",\"value\":21}}"
                        .getBytes(StandardCharsets.UTF_8);
                Map<Integer, byte[]> duplicate = new LinkedHashMap<>();
                duplicate.put(8, telemetry);
                duplicate.put(0x8008, telemetry);
                IOException failure = assertThrows(IOException.class, () -> writer.write(
                        Spectrum.of(2222, 333, 7, 4, 0, new long[]{6, 0}, null, duplicate)));
                assertEquals("duplicate or invalid TLV", failure.getMessage());
                assertArrayEquals(committed, Files.readAllBytes(file));
                assertEquals(1, writer.rowCount());
                // The indexed writer exposes identity through the saved rows.
                assertEquals(1, writer.nextPhysicalIndex());

                writer.write(Spectrum.of(3333, 444, 7, 5, 0, new long[]{8, 9}, null,
                        Collections.singletonMap(3, temperature)));
                assertEquals(2, writer.rowCount());
                writer.complete();
            }
            try (AswfReader reader = AswfReader.open(file.toString())) {
                assertEquals(2, reader.rowCount());
                List<Spectrum> rows = reader.readAll();
                assertEquals(2, rows.size());
                Spectrum empty = rows.get(0);
                assertEquals(1111, empty.endTicks);
                assertEquals(222, empty.durationUs);
                assertEquals(7, empty.session);
                assertEquals(3, empty.sequence);
                assertArrayEquals(new long[]{4, 5}, empty.counts);
                assertTrue(empty.fields.isEmpty());
                Spectrum continued = rows.get(1);
                assertEquals(3333, continued.endTicks);
                assertEquals(444, continued.durationUs);
                assertEquals(7, continued.session);
                assertEquals(5, continued.sequence);
                assertArrayEquals(new long[]{8, 9}, continued.counts);
                assertEquals(1, continued.fields.size());
                assertArrayEquals(temperature, continued.fields.get(3));
                assertNull(continued.fields.get(8));
                assertNull(continued.fields.get(0x8008));
            }
        } finally {
            Files.deleteIfExists(file);
        }
    }
}
