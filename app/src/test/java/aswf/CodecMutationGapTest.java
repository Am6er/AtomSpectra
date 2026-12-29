package aswf;

import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.CRC32;

import static org.junit.Assert.*;

public class CodecMutationGapTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();
    private static final String META = "{\"kind\":\"export\",\"source\":\"native\"}";

    private static void put32(byte[] b, int p, long x) {
        ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).putInt(p, (int) x);
    }

    private static long get32(byte[] b, int p) {
        return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).getInt(p) & 0xffffffffL;
    }

    private static int get16(byte[] b, int p) {
        return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).getShort(p) & 0xffff;
    }

    private static void deleteOwn(File... files) {
        for (File file : files) {
            try {
                Files.deleteIfExists(file.toPath());
            } catch (IOException ignored) {
                // Best-effort cleanup of only the files created by these tests.
            }
        }
    }

    private static void rejectRecoveryTail(File file, String reason) throws Exception {
        try (AswfReader reader = AswfReader.openLive(file.getPath())) {
            assertEquals(reason, assertThrows(reason, IOException.class,
                    () -> reader.validateRecoveryTail()).getMessage());
        }
        assertEquals(reason, assertThrows(reason, IOException.class, () -> {
            try (AswfWriter.WriterSession ignored = AswfWriter.recover(file.getPath())) {
                fail("recovered damaged tail: " + reason);
            }
        }).getMessage());
    }

    private static void put64(byte[] b, int p, long x) {
        ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).putLong(p, x);
    }

    private static void fixHeaderCrc(byte[] b) {
        int json = (int) get32(b, 8);
        CRC32 crc = new CRC32();
        crc.update(b, 0, 28);
        if (json > 0 && 32 + json <= b.length) crc.update(b, 32, json);
        put32(b, 28, crc.getValue());
    }

    private static void fixFooterCrc(byte[] b) {
        int at = b.length - 40;
        CRC32 crc = new CRC32();
        crc.update(b, at, 36);
        put32(b, at + 36, crc.getValue());
    }

    private static void fixSlotCrc(byte[] b, int at) {
        CRC32 crc = new CRC32();
        crc.update(b, at, 44);
        put32(b, at + 44, crc.getValue());
    }

    private static void readClosed(File file, int rows) throws IOException {
        try (AswfReader reader = AswfReader.open(file.getPath())) {
            assertTrue(reader.isComplete());
            assertEquals(rows, reader.rowCount());
            checkRows(reader.readAll(), rows);
        }
    }

    private static void checkRows(java.util.List<Spectrum> spectra, int expected) {
        assertEquals(expected, spectra.size());
        for (int i = 0; i < expected; i++) {
            assertArrayEquals(new long[]{i + 3, 1, 0, 0, 0, 0, 0, 0}, spectra.get(i).counts);
        }
    }

    private static void rejectClosed(File file, String reason) {
        assertThrows(reason, IOException.class, () -> {
            try (AswfReader reader = AswfReader.open(file.getPath())) {
                reader.readAll();
            }
        });
    }

    // A live/recovery reader may reject a damaged file or expose a valid prefix.
    // Neither outcome substitutes for the strict closed-file check.
    private static void checkLivePrefix(File file) {
        for (boolean recovery : new boolean[]{false, true}) {
            try (AswfReader reader = recovery ? AswfReader.inspectRecovery(file.getPath())
                    : AswfReader.openLive(file.getPath())) {
                assertTrue(reader.rowCount() >= 0 && reader.rowCount() <= 2);
                checkRows(reader.readAll(), (int) reader.rowCount());
            } catch (IOException damaged) {
                // Incomplete checkpoints and invalid payloads can prevent opening or reading.
            }
        }
    }

    private static void updateExportChecksums(byte[] data) {
        fixHeaderCrc(data);
        put32(data, data.length - 40 + 28, get32(data, 28));
        fixFooterCrc(data);
    }

    private File writeRows(String name, int minor, int mask, int rows) throws Exception {
        File file = new File(tmp.getRoot(), name);
        try (AswfWriter.WriterSession writer = AswfWriter.openRawHeader(
                file.getPath(), META, 8, minor, mask, 0, null)) {
            for (int i = 0; i < rows; i++) {
                long[] counts = new long[8];
                counts[0] = i + 3;
                counts[1] = 1;
                writer.write(counts, 1000 + i);
            }
            writer.complete();
        }
        return file;
    }

    private File writeSpecialLive(String name, boolean legacy, boolean segment, int rows) throws Exception {
        File file = new File(tmp.getRoot(), name);
        JSONObject meta = legacy
                ? new JSONObject().put("kind", "export").put("source", "aswf6")
                .put("recovered", true).put("recovery_reason", "truncated original")
                : new JSONObject().put("kind", segment ? "segment" : "export").put("source", "native")
                .put("fields", new JSONObject().put("16384", "org.example.humidity.v1"));
        try (AswfWriter.WriterSession writer = AswfWriter.createLive(file.getPath(), meta, 8, null)) {
            for (int i = 0; i < rows; i++) {
                Map<Integer, byte[]> fields = new LinkedHashMap<>();
                if (legacy) {
                    fields.put(4, new byte[8]);
                    fields.put(6, new byte[20]);
                } else {
                    ByteBuffer gps = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
                            .putDouble(51.5).putDouble(12.75);
                    ByteBuffer sat = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
                    sat.putShort(2, (short) 1);
                    ByteBuffer ticks = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
                            .putLong(17000000000000000L + i);
                    fields.put(1, gps.array());
                    fields.put(2, ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(1.5f).array());
                    fields.put(3, ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(21f).array());
                    fields.put(4, sat.array());
                    fields.put(5, ticks.array());
                    fields.put(8, "{\"temp\":{\"value\":21,\"unit\":\"C\"}}".getBytes(StandardCharsets.UTF_8));
                    fields.put(16384, ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN)
                            .putShort((short) 5000).array());
                }
                double[] calibration = legacy ? null : new double[]{0, 1};
                long[] counts = new long[8];
                counts[0] = i + 3;
                counts[1] = 1;
                writer.write(Spectrum.of(17000000000000000L + i * 10000L, 1000000, 1, i,
                        legacy ? 0 : 255, counts, calibration, fields));
            }
            writer.complete();
        }
        return file;
    }

    @Test public void headerFooterAndCheckpointMutationsWithValidChecksums() throws Exception {
        File export = writeRows("mutate-export.aswf", 1, 1, 2);
        byte[] original = Files.readAllBytes(export.toPath());
        readClosed(export, 2);
        for (String kind : new String[]{"magic", "major", "minor", "grid", "kind", "reserved",
                "mask2", "mask4", "mask8", "mask16", "maskMinor", "size0", "sizeHuge",
                "n0", "n1", "headerCrc", "baselineCrc", "footerMagic", "footerReserved",
                "footerCrcField", "footerHeaderCrc", "footerTail", "footerIndexStart",
                "footerIndexSize", "footerRowCount", "footerCrc"}) {
            byte[] data = original.clone();
            int footer = data.length - 40;
            switch (kind) {
                case "magic": data[0] = 'X'; break;
                case "major": data[4] = 9; break;
                case "minor": data[6] = 0; break;
                case "grid": put32(data, 12, 0); break;
                case "kind": data[14] = 3; break;
                case "reserved": data[15] = 1; break;
                case "mask2": put32(data, 16, 2); break;
                case "mask4": put32(data, 16, 4); break;
                case "mask8": put32(data, 16, 8); break;
                case "mask16": put32(data, 16, 16); break;
                case "maskMinor": put32(data, 16, 3); data[6] = 1; break;
                case "size0": put32(data, 8, 0); break;
                case "sizeHuge": put32(data, 8, 2000000); break;
                case "n0": put32(data, 12, 1); break;
                case "n1": put32(data, 12, 0); data[6] = 0; break;
                case "headerCrc": data[28] ^= 1; break;
                case "baselineCrc": put32(data, 24, get32(data, 24) ^ 1); break;
                case "footerMagic": data[footer] = 'X'; break;
                case "footerReserved": put32(data, footer + 4, 1); break;
                case "footerCrcField": put32(data, footer + 24, get32(data, footer + 24) ^ 1); break;
                case "footerHeaderCrc": put32(data, footer + 28, get32(data, footer + 28) ^ 1); break;
                case "footerTail": put32(data, footer + 32, 1); break;
                case "footerIndexStart": put32(data, footer + 16, 0); break;
                case "footerIndexSize": put32(data, footer + 16, get32(data, footer + 16) + 1); break;
                case "footerRowCount": put64(data, footer + 8, 200); break;
                case "footerCrc": data[footer + 36] ^= 1; break;
            }
            if (kind.startsWith("footer")) {
                if (!kind.equals("footerCrc")) fixFooterCrc(data);
            } else if (!kind.equals("headerCrc")) {
                updateExportChecksums(data);
            }
            Files.write(export.toPath(), data);
            rejectClosed(export, kind);
        }
        Files.write(export.toPath(), original);
        readClosed(export, 2);

        File live = writeRows("mutate-live.aswf", 4, 15, 2);
        byte[] liveBytes = Files.readAllBytes(live.toPath());
        int json = (int) get32(liveBytes, 8);
        int slots = 32 + json;
        readClosed(live, 2);
        int newest = get32(liveBytes, slots + 8) > get32(liveBytes, slots + 56) ? 0 : 1;
        for (int slot = 0; slot < 2; slot++) {
            for (String kind : new String[]{"magic", "state", "generation", "count", "end",
                    "lastBlock", "headerCrc", "crc", "closed", "negative"}) {
                byte[] data = liveBytes.clone();
                int at = slots + slot * 48;
                switch (kind) {
                    case "magic": data[at] = 'X'; break;
                    case "state": put32(data, at + 4, 2); break;
                    case "generation": put64(data, at + 8, slot == 0 ? 3 : 4); break;
                    case "count": put64(data, at + 16, 99); break;
                    case "end": put64(data, at + 24, data.length + 5); break;
                    case "lastBlock": put64(data, at + 32, 7); break;
                    case "headerCrc": put32(data, at + 40, get32(data, at + 40) ^ 1); break;
                    case "crc": data[at + 44] ^= 1; break;
                    case "closed": put32(data, at + 4, 1 - get32(data, at + 4)); break;
                    case "negative": put64(data, at + 8, -2); break;
                }
                if (!kind.equals("crc")) fixSlotCrc(data, at);
                Files.write(live.toPath(), data);
                // The newest slot owns the bounds. A stale slot still needs a valid
                // header when its CRC checks out. A bad CRC discards that slot.
                if (kind.equals("magic") || kind.equals("state") || kind.equals("headerCrc")
                        || kind.equals("negative") || kind.equals("generation")
                        || (slot == newest && (kind.equals("count") || kind.equals("end")
                        || kind.equals("lastBlock") || kind.equals("closed") || kind.equals("crc")))) {
                    rejectClosed(live, "slot " + slot + " " + kind);
                } else {
                    readClosed(live, 2);
                }
                if (kind.equals("crc")) {
                    // Both rows are intact, even when only the older checkpoint survives.
                    try (AswfReader snapshot = AswfReader.openLive(live.getPath());
                         AswfReader repair = AswfReader.inspectRecovery(live.getPath())) {
                        checkRows(snapshot.readAll(), 2);
                        checkRows(repair.readAll(), 2);
                    }
                } else {
                    checkLivePrefix(live);
                }
            }
        }
        // No truncated prefix of this recording is a closed snapshot.
        for (int length = 0; length < liveBytes.length; length++) {
            Files.write(live.toPath(), java.util.Arrays.copyOf(liveBytes, length));
            rejectClosed(live, "truncated live file " + length);
            checkLivePrefix(live);
        }
        Files.write(live.toPath(), liveBytes);
    }

    @Test public void truncatedSpecialRowsExercisePartialValidation() throws Exception {
        for (String variant : new String[]{"native", "legacy", "segment"}) {
            boolean legacy = variant.equals("legacy");
            File file = writeSpecialLive("special-" + variant + ".aswf", legacy,
                    variant.equals("segment"), 2);
            byte[] original = Files.readAllBytes(file.toPath());
            readClosed(file, 2);
            int step = original.length > 700 ? 3 : 1;
            for (int length = 0; length < original.length; length += step) {
                Files.write(file.toPath(), java.util.Arrays.copyOf(original, length));
                rejectClosed(file, variant + " truncated at " + length);
                checkLivePrefix(file);
            }
            for (int length = Math.max(0, original.length - 140); length < original.length; length++) {
                Files.write(file.toPath(), java.util.Arrays.copyOf(original, length));
                rejectClosed(file, variant + " truncated at " + length);
                checkLivePrefix(file);
            }
            // Corrupt records and the trailer while keeping the earlier prefix intact.
            for (int at = Math.max(0, original.length - 160); at < original.length; at += 2) {
                for (int value : new int[]{0, 0x7f, 0xff}) {
                    byte[] data = original.clone();
                    data[at] = (byte) value;
                    if (original[at] == data[at]) continue;
                    Files.write(file.toPath(), data);
                    rejectClosed(file, variant + " changed at " + at);
                    checkLivePrefix(file);
                }
            }
            Files.write(file.toPath(), original);
        }
    }

    @Test public void exportMutationsRecalculateHeaderCrcForDeepPaths() throws Exception {
        File export = writeRows("mutate-export-deep.aswf", 1, 1, 3);
        byte[] original = Files.readAllBytes(export.toPath());
        int json = (int) get32(original, 8);
        int headerEnd = 32 + json;
        int footer = original.length - 40;
        readClosed(export, 3);
        for (int field = 0; field < 8; field++) {
            int at = field == 0 ? 0 : field == 1 ? 4 : field == 2 ? 6 : field == 3 ? 8
                    : field == 4 ? 12 : field == 5 ? 14 : field == 6 ? 16 : 20;
            long[] values = {0, 1, 3, 7, 15, 31, 65535, 0xffffffffL};
            for (long value : values) {
                byte[] data = original.clone();
                if (field == 0) {
                    data[at] = (byte) value;
                } else if (field == 1 || field == 2 || field == 4 || field == 5) {
                    data[at] = (byte) value;
                    if (at + 1 < 28) data[at + 1] = (byte) (value >>> 8);
                } else {
                    put32(data, at, value);
                }
                if (java.util.Arrays.equals(original, data)) continue;
                updateExportChecksums(data);
                Files.write(export.toPath(), data);
                // Known capabilities remain readable at later minor versions. These
                // rows use only the default grid and do not require capability bit 0.
                if ((field == 2 && value > 0) || (field == 6 && value == 0)) readClosed(export, 3);
                else if (field == 4 && value == 7) {
                    // The last channel is zero. Its bits are legal padding for a 7-channel grid.
                    try (AswfReader reader = AswfReader.open(export.getPath())) {
                        assertEquals(7, reader.channels());
                        java.util.List<Spectrum> rows = reader.readAll();
                        assertEquals(3, rows.size());
                        for (int i = 0; i < rows.size(); i++)
                            assertArrayEquals(new long[]{i + 3, 1, 0, 0, 0, 0, 0}, rows.get(i).counts);
                    }
                } else rejectClosed(export, "header field " + field + " " + value);
            }
        }
        for (int at = headerEnd; at < footer; at++) {
            byte[] data = original.clone();
            data[at] ^= (byte) 0x5a;
            Files.write(export.toPath(), data);
            rejectClosed(export, "payload byte " + at);
        }
        Files.write(export.toPath(), original);
    }

    @Test public void tornGroupedTailRejectsUnfundedSparseEntries() throws Exception {
        File file = new File(tmp.getRoot(), "partial-group-unfunded.aswf");
        try {
            int second;
            try (AswfWriter.WriterSession writer = AswfWriter.createLive(file.getPath(), 65)) {
                writer.write(new long[65], 100);
                second = Math.toIntExact(file.length());
                long[] counts = new long[65];
                counts[0] = 1;
                writer.write(counts, 200);
            }
            byte[] source = Files.readAllBytes(file.toPath());
            assertEquals(64, source[second + 40] & 255);
            assertEquals(129, source[second + 44] & 255);
            assertEquals(51L, get32(source, second + 4));

            // The declared payload fits one sparse entry and an empty second group.
            // Keeping only the first descriptor and promising two entries leaves no
            // room for the second group's descriptor once this entry is funded.
            byte[] partial = java.util.Arrays.copyOf(source, second + 45);
            partial[second + 44] = (byte) 130;
            Files.write(file.toPath(), partial);
            rejectRecoveryTail(file, "invalid partial G64 sparse length");
            assertArrayEquals(partial, Files.readAllBytes(file.toPath()));
        } finally {
            deleteOwn(file);
        }
    }

    @Test public void tornLegacyFieldsContinuePastMandatoryPairAndRejectWrongLengths() throws Exception {
        File file = new File(tmp.getRoot(), "partial-legacy-long.aswf");
        try {
            JSONObject meta = new JSONObject().put("kind", "export").put("source", "aswf6")
                    .put("recovered", true).put("recovery_reason", "truncated original");
            StringBuilder sensorName = new StringBuilder("sensor_");
            for (int i = 0; i < 300; i++) sensorName.append('a');
            String sensor = "{\"" + sensorName + "\":{\"value\":21,\"unit\":\"C\"}}";
            Map<Integer, byte[]> fields = new LinkedHashMap<>();
            fields.put(4, new byte[8]);
            fields.put(5, ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
                    .putLong(123456L).array());
            fields.put(6, new byte[20]);
            fields.put(8, sensor.getBytes(StandardCharsets.UTF_8));

            int second;
            try (AswfWriter.WriterSession writer = AswfWriter.createLive(file.getPath(), meta, 2, null)) {
                writer.write(Spectrum.of(10000, 100, 1, 0, 0, new long[]{9, 3}, null, fields));
                second = Math.toIntExact(file.length());
                writer.write(Spectrum.of(20000, 100, 1, 1, 0, new long[]{2, 1}, null, fields));
            }
            byte[] source = Files.readAllBytes(file.toPath());
            int length = (int) get32(source, second + 4);
            int fieldsStart = second + 44 + length - 48 - get16(source, second + 42);
            assertEquals(4, source[fieldsStart] & 255);
            assertEquals(5, source[fieldsStart + 12] & 255);
            assertEquals(6, source[fieldsStart + 24] & 255);
            assertEquals(8, source[fieldsStart + 48] & 255);
            assertTrue(get16(source, fieldsStart + 50) > 264);

            // Completing 4, 5 and 6 moves the legacy prefix past its ordered pair;
            // the next header may still be truncated before its telemetry value.
            byte[] accepted = java.util.Arrays.copyOf(source, fieldsStart + 52);
            Files.write(file.toPath(), accepted);
            try (AswfReader reader = AswfReader.openLive(file.getPath())) {
                assertEquals(1, reader.rowCount());
                assertFalse(reader.ambiguousTail());
                reader.validateRecoveryTail();
            }
            try (AswfWriter.WriterSession recovered = AswfWriter.recover(file.getPath())) {
                assertEquals(1, recovered.rowCount());
                assertEquals(accepted.length - second, recovered.incompleteTailBytes());
                recovered.complete();
            }
            try (AswfReader reader = AswfReader.open(file.getPath())) {
                assertEquals(1, reader.rowCount());
                assertArrayEquals(new long[]{9, 3}, reader.readRow(0).counts);
            }

            // The first legacy tag must be 4 even when only its low byte is on disk.
            byte[] wrongFirst = java.util.Arrays.copyOf(source, fieldsStart + 1);
            wrongFirst[fieldsStart] = 8;
            Files.write(file.toPath(), wrongFirst);
            rejectRecoveryTail(file, "invalid ASWF6 fields");
            assertArrayEquals(wrongFirst, Files.readAllBytes(file.toPath()));

            // A complete fixed-field length with the same low byte still cannot
            // disagree with the legacy flags width.
            byte[] wrongLength = java.util.Arrays.copyOf(source, fieldsStart + 4);
            wrongLength[fieldsStart + 3] = 1;
            Files.write(file.toPath(), wrongLength);
            rejectRecoveryTail(file, "invalid partial TLV length");
            assertArrayEquals(wrongLength, Files.readAllBytes(file.toPath()));
        } finally {
            deleteOwn(file);
        }
    }

    @Test public void appendOnlyPartialHeadersCheckRawFallbacksAndAmbiguity() throws Exception {
        File wide = new File(tmp.getRoot(), "append-partial-wide.aswf");
        File ambiguous = new File(tmp.getRoot(), "append-ambiguous.aswf");
        try {
            int second;
            try (AswfWriter.WriterSession writer = AswfWriter.createAppendOnly(wide.getPath(), 65536)) {
                writer.write(new long[65536], 100);
                second = Math.toIntExact(wide.length());
                writer.write(new long[65536], 200);
            }
            byte[] source = Files.readAllBytes(wide.toPath());
            for (long payload : new long[]{2L * 65536, 4L * 65536}) {
                // Only the magnitude survives before byte 40. These sizes can still
                // be raw 2- or 4-byte counts after subtracting the declared grid.
                byte[] partial = java.util.Arrays.copyOf(source, second + 10);
                put32(partial, second + 4, payload + 48);
                Files.write(wide.toPath(), partial);
                try (AswfReader reader = AswfReader.openLive(wide.getPath())) {
                    assertEquals(1, reader.rowCount());
                    assertFalse(reader.ambiguousTail());
                    assertEquals(10, reader.incompleteTailBytes());
                    assertEquals(65536, reader.channels());
                    Spectrum row = reader.readRow(0);
                    assertEquals(65536, row.counts.length);
                    assertEquals(0L, row.counts[0]);
                }
                assertArrayEquals(partial, Files.readAllBytes(wide.toPath()));
            }

            byte[] complete;
            try (AswfWriter.WriterSession writer = AswfWriter.createAppendOnly(ambiguous.getPath(), 2)) {
                writer.write(new long[]{1, 2}, 100);
            }
            complete = Files.readAllBytes(ambiguous.toPath());
            byte[] magic = ("ROW" + Codec.MAJOR).getBytes(StandardCharsets.US_ASCII);
            byte[] dangling = java.util.Arrays.copyOf(complete, complete.length + 7);
            System.arraycopy(magic, 0, dangling, complete.length, magic.length);
            dangling[complete.length + 4] = 1;
            Files.write(ambiguous.toPath(), dangling);
            try (AswfReader reader = AswfReader.openLive(ambiguous.getPath())) {
                assertEquals(1, reader.rowCount());
                assertTrue(reader.ambiguousTail());
                assertEquals(7, reader.incompleteTailBytes());
                assertEquals("ambiguous tail", assertThrows(IOException.class,
                        () -> reader.validateRecoveryTail()).getMessage());
                assertArrayEquals(new long[]{1, 2}, reader.readRow(0).counts);
            }
            assertEquals("impossible partial row length", assertThrows(IOException.class, () -> {
                try (AswfWriter.WriterSession ignored = AswfWriter.recover(ambiguous.getPath())) {
                    fail("recovered an ambiguous append-only tail");
                }
            }).getMessage());
            assertArrayEquals(dangling, Files.readAllBytes(ambiguous.toPath()));
        } finally {
            deleteOwn(wide, ambiguous);
        }
    }

    @Test public void interruptedMaskSevenStateWithoutTelemetryValidatesAndRejectsChangedPrefix() throws Exception {
        File file = new File(tmp.getRoot(), "mask7-open-state.aswf");
        try {
            byte[] open;
            byte[] complete;
            try (AswfWriter.WriterSession writer = AswfWriter.openRawHeader(
                    file.getPath(), META, 2, 4, 7, 0, null)) {
                writer.write(new long[]{11, 23}, 100);
                open = Files.readAllBytes(file.toPath());
                writer.complete();
                complete = Files.readAllBytes(file.toPath());
            }
            int state = open.length;
            assertTrue(complete.length > state);
            assertEquals('S', complete[state]);
            for (int cut : new int[]{1, 8, 32}) {
                byte[] partial = java.util.Arrays.copyOf(open, state + cut);
                System.arraycopy(complete, state, partial, state, cut);
                Files.write(file.toPath(), partial);
                try (AswfReader reader = AswfReader.openLive(file.getPath())) {
                    assertEquals(1, reader.rowCount());
                    assertFalse(reader.ambiguousTail());
                    assertEquals(cut, reader.incompleteTailBytes());
                    reader.validateRecoveryTail();
                    assertArrayEquals(new long[]{11, 23}, reader.readRow(0).counts);
                }
                assertArrayEquals(partial, Files.readAllBytes(file.toPath()));
            }

            byte[] damaged = java.util.Arrays.copyOf(open, state + 32);
            System.arraycopy(complete, state, damaged, state, 32);
            damaged[state + 12] ^= 1;
            Files.write(file.toPath(), damaged);
            String reason = "unrecognized interrupted STA" + Codec.MAJOR + " trailer";
            try (AswfReader reader = AswfReader.openLive(file.getPath())) {
                assertEquals(reason, assertThrows(IOException.class,
                        () -> reader.validateRecoveryTail()).getMessage());
            }
            assertEquals(reason, assertThrows(IOException.class, () -> {
                try (AswfWriter.WriterSession ignored = AswfWriter.recover(file.getPath())) {
                    fail("recovered a changed interrupted state");
                }
            }).getMessage());
            assertArrayEquals(damaged, Files.readAllBytes(file.toPath()));
        } finally {
            deleteOwn(file);
        }
    }
}