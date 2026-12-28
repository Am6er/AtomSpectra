package aswf;

import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.ReadableByteChannel;
import java.nio.channels.WritableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32;

import static org.junit.Assert.*;

/** Publication, identity and calibration contracts shared by both wire versions. */
public class LiveArchiveTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();
    private static final String META = "{\"kind\":\"export\",\"source\":\"native\"}";

    @Test public void documentReadersLeaveWriterPositionAndResumeInPlace() throws Exception {
        File file = tmp.newFile();
        try (FileChannel input = FileChannel.open(file.toPath(), StandardOpenOption.READ);
             FileChannel output = FileChannel.open(file.toPath(), StandardOpenOption.WRITE);
             FileLock lock = output.tryLock(1L << 62, 1, false)) {
            assertNotNull(lock);
            int[] releases = {0};
            try (AswfWriter.WriterSession writer = AswfWriter.createDocument(input, output,
                    new JSONObject(META), 2, new long[]{2, 1})) {
                writer.write(new long[]{4, 8}, 100);
                long end = output.position();
                try (AswfReader snapshot = AswfReader.openDocument(input, () -> releases[0]++, true, false)) {
                    assertArrayEquals(new long[]{4, 8}, snapshot.readRow(0).counts);
                    assertEquals(end, output.position());
                    for (int i = 1; i <= 256; i++) writer.write(new long[]{i, 1}, 100);
                    assertEquals(1, snapshot.rowCount());
                    assertArrayEquals(new long[]{4, 8}, snapshot.readRow(0).counts);
                }
                writer.complete();
            }
            assertEquals(1, releases[0]);
            assertTrue(input.isOpen() && output.isOpen());
            assertThrows(IOException.class, () -> AswfWriter.createDocument(input, output,
                    new JSONObject(META), 2, null));
            try (AswfWriter.WriterSession writer = AswfWriter.resumeDocument(input, output)) {
                assertEquals(257, writer.rowCount());
                writer.write(new long[]{7, 5}, 500);
                writer.complete();
            }
        }
        try (AswfReader reader = AswfReader.open(file.getPath())) {
            assertEquals(258, reader.rowCount());
            assertArrayEquals(new long[]{256, 1}, reader.readRow(256).counts);
            assertArrayEquals(new long[]{7, 5}, reader.readRow(257).counts);
        }
    }

    @Test public void closedChannelNeverPublishesAnUncertainWriteOrMasksTheOriginalFailure() throws Exception {
        java.lang.reflect.Field channel = AswfWriter.WriterSession.class.getDeclaredField("out");
        channel.setAccessible(true);
        for (int mask : new int[]{1, 15, 31}) for (String op : new String[]{"write", "complete", "checkpoint"}) {
            if (op.equals("checkpoint") && mask != 15) continue;
            File file = new File(tmp.getRoot(), "fault-" + mask + "-" + op);
            AswfWriter.WriterSession writer = AswfWriter.openRawHeader(file.getPath(), META, 2, 4, mask, 0, null);
            try {
                writer.write(new long[]{1, 2}, 100);
                ((FileChannel) channel.get(writer)).close();
                byte[] original = Files.readAllBytes(file.toPath());
                java.io.IOException error = assertThrows(java.nio.channels.ClosedChannelException.class, () -> {
                    if (op.equals("write")) writer.write(new long[]{3, 5}, 200);
                    else if (op.equals("complete")) writer.complete();
                    else writer.syncCheckpoint();
                });
                if (mask == 1 || mask == 15 && op.equals("write")) {
                    assertEquals(1, error.getSuppressed().length);
                    assertTrue(error.getSuppressed()[0] instanceof java.nio.channels.ClosedChannelException);
                }
                assertEquals(1, writer.rowCount());
                assertThrows(java.io.IOException.class, writer::complete);
                assertThrows(java.io.IOException.class, () -> writer.write(new long[]{4, 6}, 300));
                assertThrows(java.io.IOException.class, writer::liveImage);
                assertArrayEquals(original, Files.readAllBytes(file.toPath()));
            } finally {
                try { writer.close(); } catch (java.nio.channels.ClosedChannelException expected) {
                    // The lock belonged to the descriptor deliberately closed above.
                }
            }
            if (mask != 1) {
                try (AswfWriter.WriterSession recovered = AswfWriter.recover(file.getPath())) {
                    assertEquals(1, recovered.rowCount());
                    recovered.complete();
                }
                try (AswfReader reader = AswfReader.open(file.getPath())) {
                    assertEquals(1, reader.rowCount());
                    assertArrayEquals(new long[]{1, 2}, reader.readRow(0).counts);
                }
            }
        }
    }

    private static Spectrum sensor(long sequence, String name, String unit) {
        String json = "{\"" + name + "\":{\"unit\":\"" + unit + "\",\"value\":5}}";
        return Spectrum.of(100, 100, 1, sequence, 0, new long[]{1, 2}, null,
                Collections.singletonMap(8, json.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }

    @Test public void interruptedStateTrailerMustMatchTheRecordedSensorsAndGeneration() throws Exception {
        for (int mask : new int[]{7, 15}) {
            File archive = new File(tmp.getRoot(), "trailer-" + mask);
            byte[] open;
            try (AswfWriter.WriterSession writer = AswfWriter.openRawHeader(
                    archive.getPath(), META, 2, 4, mask, 0, null)) {
                writer.write(sensor(0, "temp", "K"));
                if (mask == 15) writer.syncCheckpoint();
                open = Files.readAllBytes(archive.toPath());
                writer.complete();
            }
            // The state is appended before the closed checkpoint replaces its slot.
            byte[] closing = Files.readAllBytes(archive.toPath());
            System.arraycopy(open, 0, closing, 0, open.length);
            assertEquals("STA" + Codec.MAJOR, new String(closing, open.length, 4,
                    java.nio.charset.StandardCharsets.US_ASCII));
            for (int length : new int[]{1, 4, 17, closing.length - open.length - 1, closing.length - open.length}) {
                byte[] partial = Arrays.copyOf(closing, open.length + length);
                Files.write(archive.toPath(), partial);
                try (AswfWriter.WriterSession writer = AswfWriter.recover(archive.getPath())) {
                    assertEquals(mask == 15 ? 1 : 0, writer.confirmedRowCount());
                    assertEquals(1, writer.rowCount());
                    assertEquals(length, writer.incompleteTailBytes());
                    assertArrayEquals(partial, Files.readAllBytes(archive.toPath()));
                    assertThrows(java.io.IOException.class, () -> writer.write(sensor(1, "temp", "C")));
                    writer.write(sensor(1, "temp", "K"));
                    writer.complete();
                }
                try (AswfReader reader = AswfReader.open(archive.getPath())) {
                    assertEquals(2, reader.readAll().size());
                    assertArrayEquals(sensor(1, "temp", "K").fields.get(8), reader.readRow(1).fields.get(8));
                }
                if (length <= 4) continue;
                partial[partial.length - 1] ^= 1;
                Files.write(archive.toPath(), partial);
                assertThrows(java.io.IOException.class, () -> {
                    try (AswfWriter.WriterSession ignored = AswfWriter.recover(archive.getPath())) {
                        fail("damaged state accepted for mask " + mask + ", length " + length);
                    }
                });
                assertArrayEquals(partial, Files.readAllBytes(archive.toPath()));
            }
        }
    }

    @Test public void indexedVerificationDistinguishesRetransmissionFromConflictingIdentity() throws Exception {
        for (String variation : new String[]{"identical", "flags", "counts", "duration", "timestamp",
                "satChannel", "fieldValue", "fieldLength", "fieldTag"}) {
            File archive = new File(tmp.getRoot(), "repeat-" + variation);
            try (AswfWriter.WriterSession writer = AswfWriter.openRawHeader(
                    archive.getPath(), META, 2, 4, 1, 0, null)) {
                for (int i = 0; i < 3; i++) {
                    String change = i == 1 ? variation : "";
                    java.util.Map<Integer, byte[]> fields = new java.util.HashMap<>();
                    byte[] flags = new byte[8];
                    if (change.equals("flags")) flags[0] = 1;
                    if (change.equals("satChannel")) flags[2] = 1;
                    fields.put(4, flags);
                    fields.put(change.equals("fieldTag") ? 1002 : 1001, change.equals("fieldLength")
                            ? new byte[]{1, 2} : new byte[]{(byte) (change.equals("fieldValue") ? 2 : 1)});
                    writer.write(Spectrum.of(change.equals("timestamp") ? 101 : 100,
                            change.equals("duration") ? 201 : 200, 1, i == 2 ? 3 : i, 0,
                            new long[]{1, change.equals("counts") ? 7 : 2}, null, fields));
                }
                writer.complete();
            }
            // Writers refuse duplicate identities. Reproduce a retransmission from another
            // producer by changing the second sequence, retaining the physical index and CRC.
            byte[] data = Files.readAllBytes(archive.toPath());
            java.nio.ByteBuffer bytes = java.nio.ByteBuffer.wrap(data).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            int index = Math.toIntExact(bytes.getLong(data.length - 40 + 16));
            int second = Math.toIntExact(bytes.getLong(index + 8));
            int length = bytes.getInt(second + 4);
            bytes.putInt(second + 36, 0);
            java.util.zip.CRC32 crc = new java.util.zip.CRC32();
            crc.update(data, second, length - 4);
            bytes.putInt(second + length - 4, (int) crc.getValue());
            Files.write(archive.toPath(), data);
            try (AswfReader reader = AswfReader.open(archive.getPath())) {
                assertEquals(0, reader.readRow(1).sequence);
                if (variation.equals("identical") || variation.equals("flags")) {
                    assertEquals(3, reader.readAll().size());
                    assertTrue(reader.hasDuplicates());
                    assertTrue(reader.hasSequenceGaps());
                } else {
                    java.io.IOException error = assertThrows(java.io.IOException.class, reader::readAll);
                    assertEquals(variation, "conflicting session and sequence", error.getMessage());
                }
            }
            assertArrayEquals(data, Files.readAllBytes(archive.toPath()));
        }
    }

    @Test public void fastResumeChecksIdentitiesAndSensorUnitsEvenWithValidRowChecksums() throws Exception {
        File archive = new File(tmp.getRoot(), "segment-state");
        int[] positions = new int[3];
        try (AswfWriter.WriterSession writer = AswfWriter.openRawHeader(archive.getPath(),
                "{\"kind\":\"segment\",\"source\":\"native\"}", 2, 4, 7, 0, null)) {
            for (int i = 0; i < positions.length; i++) {
                java.util.Map<Integer, byte[]> fields = new java.util.HashMap<>(sensor(i, "temp", "K").fields);
                fields.put(4, new byte[8]);
                writer.write(Spectrum.of(100, 100, 1, i, 0, new long[]{1, 2}, null, fields));
                positions[i] = Math.toIntExact(archive.length());
            }
            writer.complete();
        }
        byte[] valid = Files.readAllBytes(archive.toPath());
        int start = positions[0], end = positions[1];
        for (String change : new String[]{"unknown", "duplicate", "order", "flags", "unit"}) {
            byte[] data = valid.clone();
            java.nio.ByteBuffer bytes = java.nio.ByteBuffer.wrap(data).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            assertEquals(end - start, bytes.getInt(start + 4));
            int fields = end - 4 - (bytes.getShort(start + 42) & 65535);
            assertEquals(4, bytes.getShort(fields));
            switch (change) {
                case "unknown": bytes.putInt(start + 32, 99); break;
                case "duplicate": bytes.putInt(start + 36, 0); break;
                case "order": bytes.putInt(start + 36, 2); break;
                case "flags": data[fields + 4] = 0x10; break;
                case "unit":
                    int pos = fields + 12;
                    while (pos < end - 4 && data[pos] != 'K') pos++;
                    assertTrue(pos < end - 4);
                    data[pos] = 'C';
                    break;
            }
            java.util.zip.CRC32 crc = new java.util.zip.CRC32();
            crc.update(data, start, end - start - 4);
            bytes.putInt(end - 4, (int) crc.getValue());
            Files.write(archive.toPath(), data);
            try (AswfReader reader = AswfReader.open(archive.getPath())) {
                // The individual row still passes its checksum and decodes.
                assertArrayEquals(new long[]{1, 2}, reader.readRow(1).counts);
            }
            assertThrows(java.io.IOException.class, () -> {
                try (AswfWriter.WriterSession ignored = AswfWriter.resume(archive.getPath())) {
                    fail("resumed despite conflicting " + change);
                }
            });
            assertArrayEquals(data, Files.readAllBytes(archive.toPath()));
        }
        Files.write(archive.toPath(), valid);
        try (AswfWriter.WriterSession writer = AswfWriter.resume(archive.getPath())) {
            writer.write(sensor(3, "temp", "K"));
            writer.complete();
        }
        try (AswfReader reader = AswfReader.open(archive.getPath())) {
            assertEquals(4, reader.readAll().size());
        }
    }

    @Test public void fullAndPartialIndexPagesResolveAllOffsetsAndMetadataIsDefensive() throws Exception {
        File archive = new File(tmp.getRoot(), "index-pages");
        try (AswfWriter.WriterSession writer = AswfWriter.open(archive.getPath(), 2)) {
            for (int i = 0; i < 2049; i++) writer.write(new long[]{i, 2048 - i}, i + 1);
            writer.complete();
        }
        try (AswfReader reader = AswfReader.open(archive.getPath())) {
            assertEquals(1, reader.minor());
            assertEquals(1, reader.mask());
            assertEquals(2049, reader.rowCount());
            assertEquals("native", new JSONObject(reader.metadataJson()).getString("source"));
            reader.metadata().put("source", "modified");
            assertEquals("native", reader.metadata().getString("source"));
            for (int i : new int[]{2048, 1024, 1023, 0, 2047, 1025}) {
                Spectrum row = reader.readRow(i);
                assertEquals(i, row.sequence);
                assertEquals(i + 1, row.durationUs);
                assertArrayEquals(new long[]{i, 2048 - i}, row.counts);
            }
            assertEquals(2049, reader.readAll().size());
            assertFalse(reader.hasSequenceGaps());
        }
    }

    @Test public void explicitRecoveryCanFinishWithoutAppendingAfterAnIncompleteRow() throws Exception {
        for (int mask : new int[]{3, 7, 15, 31}) {
            File archive = new File(tmp.getRoot(), "finish-only-" + mask);
            try (AswfWriter.WriterSession writer = AswfWriter.openRawHeader(
                    archive.getPath(), META, 2, 4, mask, 0, null)) {
                writer.write(new long[]{2, 3}, 50);
                writer.write(new long[]{4, 5}, 80);
            }
            try (RandomAccessFile file = new RandomAccessFile(archive, "rw")) {
                file.setLength(file.length() - 3);
                try (AswfReader shared = AswfReader.openLive(file.getChannel())) {
                    assertEquals(1, shared.rowCount());
                    assertFalse(shared.isComplete());
                    assertTrue(shared.incompleteTailBytes() > 0);
                }
                assertTrue(file.getChannel().isOpen());
            }
            try (AswfWriter.WriterSession writer = AswfWriter.recover(archive.getPath())) {
                assertEquals(1, writer.rowCount());
                writer.complete();
                assertEquals(0, writer.incompleteTailBytes());
                writer.complete();
            }
            try (AswfReader reader = AswfReader.open(archive.getPath())) {
                assertTrue(reader.isComplete());
                assertEquals(1, reader.confirmedRowCount());
                assertArrayEquals(new long[]{2, 3}, reader.readRow(0).counts);
            }
        }
    }

    @Test public void tornBlockCheckpointIsRepublishedBeforeCloseOrNextRow() throws Exception {
        File archive = new File(tmp.getRoot(), "checkpoint-torn");
        try (AswfWriter.WriterSession writer = AswfWriter.createAppendOnly(archive.getPath(), 2)) {
            for (int i = 0; i < 256; i++) writer.write(new long[]{i, 1}, i + 1);
            assertEquals(256, writer.confirmedRowCount());
        }
        byte[] published = Files.readAllBytes(archive.toPath());
        for (int cut : new int[]{1, 24, 47, 48}) for (boolean append : new boolean[]{true, false}) {
            Files.write(archive.toPath(), Arrays.copyOf(published, published.length - cut));
            try (AswfWriter.WriterSession writer = AswfWriter.recover(archive.getPath())) {
                assertEquals(256, writer.rowCount());
                assertEquals(0, writer.confirmedRowCount());
                if (append) writer.write(new long[]{256, 1}, 257);
                writer.complete();
            }
            try (AswfReader reader = AswfReader.open(archive.getPath())) {
                assertEquals(append ? 257 : 256, reader.confirmedRowCount());
                assertEquals(reader.rowCount(), reader.readAll().size());
                assertArrayEquals(new long[]{255, 1}, reader.readRow(255).counts);
                if (append) assertArrayEquals(new long[]{256, 1}, reader.readRow(256).counts);
            }
            assertArrayEquals(published, Arrays.copyOf(Files.readAllBytes(archive.toPath()), published.length));
        }
    }

    @Test public void partialSuccessorOfClosedAppendOnlyFileCanRollBackToLastClose() throws Exception {
        File archive = new File(tmp.getRoot(), "resume-torn");
        try (AswfWriter.WriterSession writer = AswfWriter.createAppendOnly(archive.getPath(), 2)) {
            writer.write(new long[]{2, 3}, 50);
            writer.complete();
        }
        byte[] closed = Files.readAllBytes(archive.toPath());
        try (AswfWriter.WriterSession writer = AswfWriter.resume(archive.getPath())) {
            writer.write(new long[]{5, 6}, 100);
        }
        try (RandomAccessFile file = new RandomAccessFile(archive, "rw")) {
            file.setLength(file.length() - 2);
        }
        try (AswfWriter.WriterSession writer = AswfWriter.recover(archive.getPath())) {
            assertEquals(1, writer.rowCount());
            assertTrue(writer.incompleteTailBytes() > 0);
            writer.complete();
            assertEquals(0, writer.incompleteTailBytes());
        }
        assertArrayEquals(closed, Files.readAllBytes(archive.toPath()));
    }

    @Test public void sensorUnitsSurviveResumeAndRejectedRowsCannotChangeThem() throws Exception {
        for (int mask : new int[]{3, 7, 15, 31}) {
            String path = new File(tmp.getRoot(), "sensors-" + mask).getPath();
            try (AswfWriter.WriterSession w = AswfWriter.openRawHeader(path, META, 2, 4, mask, 0, null)) {
                w.write(sensor(0, "temp", "K"));
                w.write(sensor(1, "temperature", "C"));
                w.write(sensor(2, "датчик", "В"));
                w.complete();
            }
            try (AswfWriter.WriterSession w = AswfWriter.resume(path)) {
                assertThrows(java.io.IOException.class, () -> w.write(sensor(3, "temp", "C")));
                assertThrows(java.io.IOException.class, () -> w.write(sensor(3, "датчик", "mV")));
                assertEquals(3, w.rowCount());
                w.write(sensor(3, "temp", "K"));
                w.complete();
            }
            try (AswfReader reader = AswfReader.open(path)) {
                assertEquals(4, reader.readAll().size());
                assertArrayEquals(sensor(3, "temp", "K").fields.get(8), reader.readRow(3).fields.get(8));
            }
        }
    }

    @Test public void createAndExportOverloadsNeverReplaceOrInventAMissingPath() throws Exception {
        File file = new File(tmp.getRoot(), "simple.aswf");
        JSONObject meta = new JSONObject(META);
        String path = file.getPath();
        java.util.List<Spectrum> rows = Collections.singletonList(Spectrum.of(new long[]{3, 4}, 100, 0));
        assertThrows(NullPointerException.class, () -> AswfWriter.open(null, 2));
        assertThrows(NullPointerException.class, () -> AswfWriter.openRawHeader(path, null, 2, 1, 1, 0, null));
        assertThrows(NullPointerException.class, () -> AswfWriter.resume(null));
        assertThrows(NullPointerException.class, () -> AswfWriter.recover(null));
        assertThrows(NullPointerException.class, () -> AswfWriter.write(path, 2, null));
        assertThrows(IllegalArgumentException.class, () -> AswfWriter.openRawHeader(path, "", 2, 1, 1, 0, null));
        assertThrows(java.io.IOException.class, () -> AswfWriter.resume(path));
        assertThrows(java.io.IOException.class, () -> AswfWriter.recover(path));
        assertThrows(java.io.IOException.class, () -> AswfWriter.createLive(new File(file, "bad").getPath(), 2));
        assertFalse(file.exists());
        AswfWriter.write(path, 2, rows);
        byte[] before = Files.readAllBytes(file.toPath());
        assertThrows(java.io.IOException.class, () -> AswfWriter.write(path, 2, rows));
        assertArrayEquals(before, Files.readAllBytes(file.toPath()));
        for (long[] baseline : new long[][]{null, {0, 0xffffffffL}}) {
            String export = new File(tmp.getRoot(), "base-" + (baseline != null)).getPath();
            AswfWriter.write(export, meta, 2, 1, baseline, rows);
            try (AswfReader reader = AswfReader.open(export)) {
                assertEquals(baseline == null ? 0 : 1, reader.baselineType());
                assertArrayEquals(new long[]{3, 4}, reader.readRow(0).counts);
                if (baseline != null) assertEquals(0xffffffffL, reader.baseline()[1], 0);
            }
            String stream = export + ".live";
            try (AswfWriter.WriterSession w = AswfWriter.createAppendOnly(stream, meta, 2, baseline)) {
                w.complete();
            }
            assertThrows(java.io.IOException.class, () -> AswfWriter.resume(stream));
        }
    }

    @Test public void incompatibleCalibrationAndMalformedFieldsDoNotAdvanceTheWriter() throws Exception {
        String path = new File(tmp.getRoot(), "fields.aswf").getPath();
        JSONObject meta = new JSONObject(META).put("calibration", new org.json.JSONArray().put(0).put(2));
        try (AswfWriter.WriterSession w = AswfWriter.createLive(path, meta, 2, null)) {
            long[] counts = {2, 7};
            for (double[] grid : new double[][]{{1}, {0, 3}}) {
                assertThrows(IllegalArgumentException.class, () -> w.write(
                        Spectrum.of(10, 10, 1, 0, 0, counts, grid, null)));
            }
            for (int tag : new int[]{0, -1, 65536, 65537}) {
                assertThrows(java.io.IOException.class, () -> w.write(
                        Spectrum.of(10, 10, 1, 0, 0, counts, null, Collections.singletonMap(tag, new byte[1]))));
            }
            assertThrows(java.io.IOException.class, () -> w.write(
                    Spectrum.of(10, 10, 1, 0, 0, counts, null, Collections.singletonMap(8, new byte[65532]))));
            assertEquals(0, w.rowCount());
            w.write(Spectrum.of(10, 10, 1, 0, 0, counts, new double[]{-0., 2}, null));
            w.complete();
        }
        try (AswfReader reader = AswfReader.open(path)) {
            assertEquals(1, reader.rowCount());
            assertArrayEquals(new double[]{0, 2}, reader.readRow(0).calibration, 0);
        }
    }

    @Test public void resumePublishesOpenImageBeforeFirstWriteAndThenClosesTheCopy() throws Exception {
        File source = new File(tmp.getRoot(), "local.aswf"), copy = tmp.newFile();
        try (AswfWriter.WriterSession writer = AswfWriter.createLive(source.getPath(), 3)) {
            assertEquals(-1, writer.lastSequence());
            assertEquals(-1, writer.lastSession());
            writer.write(new long[]{3, 5, 7}, 100);
            writer.complete();
        }
        byte[] closed = Files.readAllBytes(source.toPath());
        try (AswfWriter.WriterSession writer = AswfWriter.resume(source.getPath());
             FileChannel out = new RandomAccessFile(copy, "rw").getChannel()) {
            assertEquals(1, writer.nextPhysicalIndex());
            assertEquals(1, writer.lastSession());
            assertEquals(0, writer.lastSequence());
            assertFalse(writer.ambiguousTail());
            AswfWriter.LiveImage opened = writer.liveImage();
            opened.copyTo(source, out, null, new byte[17]);
            assertArrayEquals(closed, Files.readAllBytes(source.toPath()));
            try (AswfReader reader = AswfReader.openLive(copy.getPath())) {
                assertFalse(reader.isComplete());
                assertEquals(1, reader.confirmedRowCount());
                assertArrayEquals(new long[]{3, 5, 7}, reader.readRow(0).counts);
            }
            writer.write(new long[]{11, 13, 17}, 200);
            writer.syncCheckpoint();
            AswfWriter.LiveImage next = writer.liveImage();
            next.copyTo(source, out, opened, new byte[3]);
            try (AswfReader reader = AswfReader.openLive(copy.getPath())) {
                assertEquals(2, reader.confirmedRowCount());
                assertFalse(reader.isComplete());
            }
            writer.complete();
            writer.liveImage().copyTo(source, out, next, new byte[1]);
        }
        assertArrayEquals(Files.readAllBytes(source.toPath()), Files.readAllBytes(copy.toPath()));
        try (AswfReader reader = AswfReader.open(copy.getPath())) {
            assertTrue(reader.isComplete());
            assertEquals(2, reader.rowCount());
            assertArrayEquals(new long[]{11, 13, 17}, reader.readRow(1).counts);
        }
    }

    @Test public void invalidRowsNeverConsumeTheNextSequenceIncludingUnsignedWrap() throws Exception {
        File source = new File(tmp.getRoot(), "wrap.aswf");
        long[] counts = {2, 4};
        try (AswfWriter.WriterSession w = AswfWriter.createAppendOnly(source.getPath(), 2)) {
            assertThrows(IllegalArgumentException.class, () -> w.write((Spectrum) null));
            for (long bad : new long[]{-1, 0x100000000L}) {
                assertThrows(IllegalArgumentException.class, () -> w.write(Spectrum.of(
                        1, 100, bad, 0, 0, counts, null, null)));
                assertThrows(IllegalArgumentException.class, () -> w.write(Spectrum.of(
                        1, 100, 1, bad, 0, counts, null, null)));
            }
            for (int grid : new int[]{-1, 1, 254, 256}) {
                assertThrows(IllegalArgumentException.class, () -> w.write(Spectrum.of(
                        1, 100, 1, 0, grid, counts, null, null)));
            }
            if (Codec.MAJOR == 8) {
                assertThrows(IllegalArgumentException.class, () -> w.write(Spectrum.of(
                        1, 100, 1, 0, 0, counts, null, Collections.singletonMap(20, new byte[]{3}))));
            }
            assertEquals(0, w.rowCount());
            w.write(Spectrum.of(1, 100, 1, 0xffffffffL, 0, counts, null, null));
            for (int flag : new int[]{0x10, 0x20, 0x80}) {
                byte[] flags = new byte[8];
                flags[0] = (byte) flag;
                assertThrows(IllegalArgumentException.class, () -> w.write(Spectrum.of(
                        2, 100, 1, 0, 0, counts, null, Collections.singletonMap(4, flags))));
            }
            assertEquals(1, w.nextPhysicalIndex());
            w.write(new long[]{8, 16}, 200);
            assertEquals(0, w.lastSequence());
            w.complete();
        }
        try (AswfReader r = AswfReader.open(source.getPath())) {
            assertEquals(2, r.readAll().size());
            assertEquals(0xffffffffL, r.readRow(0).sequence);
            assertEquals(0, r.readRow(1).sequence);
            assertFalse(r.hasDuplicates());
        }
    }

    @Test public void baselineOverloadsAndInlineGridRetainPrecisionAndRejectConflicts() throws Exception {
        JSONObject meta = new JSONObject(META);
        String path = new File(tmp.getRoot(), "export.aswf").getPath();
        long[] counts = {1, 2, 3};
        double[] gain = {.5, 1.25};
        assertThrows(IllegalArgumentException.class, () -> Spectrum.of(10, 100, 1, 0, 255, counts, null, null));
        assertThrows(IllegalArgumentException.class, () -> Spectrum.of(10, 100, 1, 0, 255, counts, gain,
                Collections.singletonMap(0x8009, new byte[5])));
        assertThrows(IllegalArgumentException.class, () ->
                Spectrum.of(10, 100, 1, 0, 255, counts, new double[34], null));
        Spectrum inline = Spectrum.of(10, 100, 1, 0, 255, counts, gain, null);
        byte[] existing = inline.fields.get(0x8009).clone();
        Spectrum matching = Spectrum.of(10, 100, 1, 0, 255, counts, gain,
                Collections.singletonMap(0x8009, existing));
        existing[0] = 0;
        assertEquals(1, matching.fields.size());
        assertArrayEquals(inline.fields.get(0x8009), matching.fields.get(0x8009));
        for (long bad : new long[]{-1, 0x100000000L}) {
            long[] invalid = {0, bad};
            assertThrows(IllegalArgumentException.class, () -> AswfWriter.createLive(path, meta, 2, invalid));
            assertThrows(IllegalArgumentException.class, () -> AswfWriter.createAppendOnly(path, meta, 2, invalid));
            assertThrows(IllegalArgumentException.class, () -> AswfWriter.write(path, meta, 2, 1,
                    invalid, Collections.singletonList(inline)));
        }
        assertFalse(new File(path).exists());
        double[] baseline = {.125, 4294967295.75};
        AswfWriter.writeWithDoubleBaseline(path, meta, 2, 1, baseline, Arrays.asList(inline,
                Spectrum.of(new long[]{0, 5}, 200, 1)));
        try (AswfReader r = AswfReader.open(path)) {
            assertEquals(2, r.baselineType());
            assertArrayEquals(baseline, r.baseline(), 0);
            assertArrayEquals(gain, r.readRow(0).calibration, 0);
            assertArrayEquals(counts, r.readRow(0).counts);
            assertArrayEquals(new long[]{0, 5}, r.readRow(1).counts);
            assertThrows(NullPointerException.class, () -> r.readSlice(0, 1, null));
            assertThrows(NullPointerException.class, () -> r.readAll(null));
        }
    }
    private static Map<Integer, byte[]> sensorReadings(String... nameUnitValue) {
        if (nameUnitValue.length % 3 != 0) throw new IllegalArgumentException("name/unit/value triples");
        StringBuilder json = new StringBuilder("{");
        for (int i = 0; i < nameUnitValue.length; i += 3) {
            if (i != 0) json.append(',');
            json.append('"').append(nameUnitValue[i]).append("\":{\"unit\":\"")
                    .append(nameUnitValue[i + 1]).append("\",\"value\":").append(nameUnitValue[i + 2]).append('}');
        }
        return Collections.singletonMap(8, json.append('}').toString().getBytes(StandardCharsets.UTF_8));
    }

    private static void refreshRowChecksum(byte[] data, int start) {
        ByteBuffer bytes = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        int length = bytes.getInt(start + 4);
        CRC32 crc = new CRC32();
        crc.update(data, start, length - 4);
        bytes.putInt(start + length - 4, (int) crc.getValue());
    }

    private static void assertMask15ResumeRefuses(String path, String reason) {
        assertThrows(java.io.IOException.class, () -> {
            try (AswfWriter.WriterSession ignored = AswfWriter.resume(path)) {
                fail(reason);
            }
        });
    }

    @Test public void mask15FastResumeAcceptsMultiSessionFinalBlockAndMetadataChanges() throws Exception {
        File archive = new File(tmp.getRoot(), "mask15-multi-session");
        String path = archive.getPath();
        int total = 260;
        long[] ends = new long[total];
        try (AswfWriter.WriterSession writer = AswfWriter.openRawHeader(path, META, 2, 4, 15, 0, null)) {
            for (int i = 0; i < total; i++) {
                long session = 7, sequence = i;
                Map<Integer, byte[]> fields = sensorReadings("temp", "K", "5");
                if (i == 256) fields = sensorReadings("temp", "K", "6");
                else if (i == 257) {
                    session = 9;
                    sequence = 0xffffffffL;
                    fields = sensorReadings("temp", "K", "7", "rh", "%", "41");
                } else if (i == 258) {
                    session = 9;
                    sequence = 0;
                    fields = sensorReadings("temp", "K", "8", "rh", "%", "42");
                } else if (i == 259) {
                    session = 0xffffffffL;
                    sequence = 5;
                    fields = sensorReadings("rh", "%", "43");
                }
                writer.write(Spectrum.of(1000 + i, 100 + i, session, sequence, 0,
                        new long[]{i, 2 * i + 1}, null, fields));
                ends[i] = archive.length();
            }
            writer.complete();
        }
        byte[] closed = Files.readAllBytes(archive.toPath());
        List<Spectrum> full;
        try (AswfReader reader = AswfReader.open(path)) {
            assertTrue(reader.isComplete());
            assertEquals(total, reader.rowCount());
            assertEquals(total, reader.confirmedRowCount());
            assertEquals(0, reader.incompleteTailBytes());
            full = reader.readAll();
            reader.validateFastResumeTail();
            assertEquals(total, full.size());
            assertEquals(9, full.get(258).session);
            assertEquals(0xffffffffL, full.get(259).session);
            assertEquals(5, full.get(259).sequence);
            assertEquals("{\"temp\":{\"unit\":\"K\",\"value\":7},\"rh\":{\"unit\":\"%\",\"value\":41}}",
                    new String(full.get(257).fields.get(8), StandardCharsets.UTF_8));
        }
        assertArrayEquals(closed, Files.readAllBytes(archive.toPath()));

        byte[] unrecorded = closed.clone();
        int last = Math.toIntExact(ends[258]);
        ByteBuffer.wrap(unrecorded).order(ByteOrder.LITTLE_ENDIAN).putInt(last + 32, 12);
        refreshRowChecksum(unrecorded, last);
        Files.write(archive.toPath(), unrecorded);
        try (AswfReader reader = AswfReader.open(path)) {
            assertEquals(12, reader.readRow(259).session);
            java.io.IOException fast = assertThrows(java.io.IOException.class, reader::validateFastResumeTail);
            assertTrue(fast.getMessage(), fast.getMessage().endsWith("missing final-block identity"));
            java.io.IOException complete = assertThrows(java.io.IOException.class, reader::readAll);
            assertTrue(complete.getMessage(), complete.getMessage().endsWith("summary disagrees with rows"));
        }
        assertMask15ResumeRefuses(path, "resumed an unrecorded final-block session");
        assertArrayEquals(unrecorded, Files.readAllBytes(archive.toPath()));

        Files.write(archive.toPath(), closed);
        try (AswfWriter.WriterSession writer = AswfWriter.resume(path)) {
            assertEquals(total, writer.rowCount());
            assertEquals(total, writer.nextPhysicalIndex());
            assertEquals(0xffffffffL, writer.lastSession());
            assertEquals(5, writer.lastSequence());
            writer.write(Spectrum.of(2000, 101, 0xffffffffL, 6, 0, new long[]{500, 501}, null,
                    sensorReadings("temp", "K", "9", "rh", "%", "44")));
            writer.complete();
        }
        try (AswfReader reader = AswfReader.open(path)) {
            List<Spectrum> resumed = reader.readAll();
            reader.validateFastResumeTail();
            assertEquals(full.size() + 1, resumed.size());
            for (int i = 0; i < full.size(); i++) {
                Spectrum before = full.get(i), after = resumed.get(i);
                assertEquals(before.index, after.index);
                assertEquals(before.endTicks, after.endTicks);
                assertEquals(before.durationUs, after.durationUs);
                assertEquals(before.session, after.session);
                assertEquals(before.sequence, after.sequence);
                assertArrayEquals(before.counts, after.counts);
                assertArrayEquals(before.fields.get(8), after.fields.get(8));
            }
            assertEquals(0xffffffffL, resumed.get(total).session);
            assertEquals(6, resumed.get(total).sequence);
            assertArrayEquals(new long[]{500, 501}, resumed.get(total).counts);
            assertEquals("{\"temp\":{\"unit\":\"K\",\"value\":9},\"rh\":{\"unit\":\"%\",\"value\":44}}",
                    new String(resumed.get(total).fields.get(8), StandardCharsets.UTF_8));
        }
    }

    @Test public void mask15SegmentFastResumeRejectsReorderedFinalBlockAndLateFlags() throws Exception {
        File archive = new File(tmp.getRoot(), "mask15-segment-final");
        String path = archive.getPath();
        String segment = "{\"kind\":\"segment\",\"source\":\"native\"}";
        int total = 260;
        long[] ends = new long[total];
        try (AswfWriter.WriterSession writer = AswfWriter.openRawHeader(path, segment, 2, 4, 15, 0, null)) {
            for (int i = 0; i < total; i++) {
                Map<Integer, byte[]> fields = new HashMap<>();
                if (i == 0 || i == 257 || i == 259) {
                    byte[] flags = new byte[8];
                    if (i == 0) flags[0] = 0x10;
                    fields.put(4, flags);
                }
                writer.write(Spectrum.of(1000, 100, 8, i, 0, new long[]{i, 1}, null, fields));
                ends[i] = archive.length();
            }
            writer.complete();
        }
        byte[] valid = Files.readAllBytes(archive.toPath());
        try (AswfReader reader = AswfReader.open(path)) {
            assertEquals(total, reader.readAll().size());
            reader.validateFastResumeTail();
            assertFalse(reader.hasSequenceGaps());
        }
        try (AswfWriter.WriterSession writer = AswfWriter.resume(path)) {
            assertEquals(total, writer.rowCount());
            assertEquals(8, writer.lastSession());
            assertEquals(259, writer.lastSequence());
        }
        assertArrayEquals(valid, Files.readAllBytes(archive.toPath()));

        byte[] reordered = valid.clone();
        int secondLast = Math.toIntExact(ends[256]), last = Math.toIntExact(ends[257]);
        ByteBuffer bytes = ByteBuffer.wrap(reordered).order(ByteOrder.LITTLE_ENDIAN);
        int session = bytes.getInt(secondLast + 32), sequence = bytes.getInt(secondLast + 36);
        bytes.putInt(secondLast + 32, bytes.getInt(last + 32));
        bytes.putInt(secondLast + 36, bytes.getInt(last + 36));
        bytes.putInt(last + 32, session);
        bytes.putInt(last + 36, sequence);
        refreshRowChecksum(reordered, secondLast);
        refreshRowChecksum(reordered, last);
        Files.write(archive.toPath(), reordered);
        try (AswfReader reader = AswfReader.open(path)) {
            assertEquals(258, reader.readRow(257).sequence);
            assertEquals(257, reader.readRow(258).sequence);
            assertEquals("non-contiguous final segment block",
                    assertThrows(java.io.IOException.class, reader::validateFastResumeTail).getMessage());
            assertEquals("non-contiguous segment",
                    assertThrows(java.io.IOException.class, reader::readAll).getMessage());
        }
        assertMask15ResumeRefuses(path, "resumed a reordered segment block");
        assertArrayEquals(reordered, Files.readAllBytes(archive.toPath()));

        byte[] flagged = valid.clone();
        int row = Math.toIntExact(ends[258]);
        bytes = ByteBuffer.wrap(flagged).order(ByteOrder.LITTLE_ENDIAN);
        int fields = row + bytes.getInt(row + 4) - 4 - (bytes.getShort(row + 42) & 65535);
        assertEquals(4, bytes.getShort(fields) & 65535);
        flagged[fields + 4] = 0x10;
        refreshRowChecksum(flagged, row);
        Files.write(archive.toPath(), flagged);
        try (AswfReader reader = AswfReader.open(path)) {
            assertArrayEquals(new long[]{259, 1}, reader.readRow(259).counts);
            assertEquals("segment flags in final block",
                    assertThrows(java.io.IOException.class, reader::validateFastResumeTail).getMessage());
            assertEquals("segment flags after first row",
                    assertThrows(java.io.IOException.class, reader::readAll).getMessage());
        }
        assertMask15ResumeRefuses(path, "resumed final-block flags outside the first segment row");
        assertArrayEquals(flagged, Files.readAllBytes(archive.toPath()));
    }

    @Test public void mask15SegmentFastResumeRejectsLateWideFlagsThroughWideSatChannel() throws Exception {
        File archive = new File(tmp.getRoot(), "mask15-segment-wide");
        String path = archive.getPath();
        String segment = "{\"kind\":\"segment\",\"source\":\"native\"}";
        int channels = 65536, total = 4;
        long[] ends = new long[total];
        long[] counts = new long[channels];
        try (AswfWriter.WriterSession writer = AswfWriter.openRawHeader(path, segment, channels, 4, 15, 0, null)) {
            for (int i = 0; i < total; i++) {
                counts[0] = i + 1;
                ByteBuffer flags = ByteBuffer.allocate(10).order(ByteOrder.LITTLE_ENDIAN);
                flags.putInt(2, channels);
                if (i == 0) flags.put(0, (byte) 0x10);
                writer.write(Spectrum.of(1000, 100, 3, i, 0, counts, null,
                        Collections.singletonMap(0x800a, flags.array())));
                ends[i] = archive.length();
            }
            writer.complete();
        }
        byte[] valid = Files.readAllBytes(archive.toPath());
        try (AswfReader reader = AswfReader.open(path)) {
            assertEquals(total, reader.readAll().size());
            reader.validateFastResumeTail();
        }
        try (AswfWriter.WriterSession writer = AswfWriter.resume(path)) {
            assertEquals(total, writer.rowCount());
            assertEquals(3, writer.lastSequence());
        }
        assertArrayEquals(valid, Files.readAllBytes(archive.toPath()));

        byte[] flagged = valid.clone();
        int row = Math.toIntExact(ends[2]);
        ByteBuffer bytes = ByteBuffer.wrap(flagged).order(ByteOrder.LITTLE_ENDIAN);
        int fields = row + bytes.getInt(row + 4) - 4 - (bytes.getShort(row + 42) & 65535);
        assertEquals(0x800a, bytes.getShort(fields) & 65535);
        flagged[fields + 4] = 0x20;
        refreshRowChecksum(flagged, row);
        Files.write(archive.toPath(), flagged);
        try (AswfReader reader = AswfReader.open(path)) {
            assertEquals(4, reader.readRow(3).counts[0]);
            assertEquals("segment flags in final block",
                    assertThrows(java.io.IOException.class, reader::validateFastResumeTail).getMessage());
            assertEquals("segment flags after first row",
                    assertThrows(java.io.IOException.class, reader::readAll).getMessage());
        }
        assertMask15ResumeRefuses(path, "resumed late wide segment flags");
        assertArrayEquals(flagged, Files.readAllBytes(archive.toPath()));
    }

    @Test public void recoveryRejectsForeignBlockLinkedFromUnconfirmedTailWithoutChangingTheFile() throws Exception {
        File archive = new File(tmp.getRoot(), "foreign-recovery-block");
        String path = archive.getPath();
        File donor = new File(tmp.getRoot(), "foreign-block-donor");
        int start, block1, block2;
        try (AswfWriter.WriterSession writer = AswfWriter.openRawHeader(
                path, META, 2, 4, 15, 0, null)) {
            start = (int) archive.length();
            for (int i = 0; i < 256; i++) writer.write(new long[]{i, 1}, i + 1);
            block1 = (int) archive.length();
            writer.write(Spectrum.of(1000, 100, 1, 256, 0, new long[]{256, 1}, null,
                    Collections.singletonMap(1001, new byte[128])));
            writer.syncCheckpoint();
            for (int i = 257; i < 512; i++) writer.write(new long[]{i, 1}, i + 1);
            block2 = (int) archive.length();
            writer.write(new long[]{512, 1}, 513);
        }

        int donorStart, donorBlock1;
        try (AswfWriter.WriterSession writer = AswfWriter.openRawHeader(
                donor.getPath(), META, 2, 4, 15, 0, null)) {
            donorStart = (int) donor.length();
            for (int i = 0; i < 256; i++) writer.write(new long[]{10_000 + i, 1}, i + 1);
            donorBlock1 = (int) donor.length();
            writer.write(new long[]{10_256, 1}, 257);
            writer.complete();
        }
        byte[] donorBytes = Files.readAllBytes(donor.toPath());
        assertEquals(start, donorStart);
        assertEquals('B', donorBytes[donorBlock1]);
        ByteBuffer donorHeader = ByteBuffer.wrap(donorBytes).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals("foreign block must link to the archive's first block",
                start, donorHeader.getLong(donorBlock1 + 12));
        assertEquals("foreign block must use the same skip address",
                start, donorHeader.getLong(donorBlock1 + 20));

        byte[] source = Files.readAllBytes(archive.toPath());
        assertEquals('B', source[block1]);
        assertEquals('B', source[block2]);
        ByteBuffer bytes = ByteBuffer.wrap(source).order(ByteOrder.LITTLE_ENDIAN);
        int row512 = block2 + 32 + bytes.getInt(block2 + 32 + 4);
        assertTrue(row512 < source.length);
        int slots = start - 96;
        int newest = bytes.getLong(slots + 8) > bytes.getLong(slots + 56) ? slots : slots + 48;
        assertEquals(512, bytes.getLong(newest + 16));
        assertEquals(block1, bytes.getLong(newest + 32));

        int row256 = block1 + 32 + bytes.getInt(block1 + 32 + 4);
        int rowLength = bytes.getInt(row256 + 4);
        int fields = row256 + rowLength - 4 - (bytes.getShort(row256 + 42) & 0xffff);
        assertEquals(1001, bytes.getShort(fields) & 0xffff);
        int valueLength = bytes.getShort(fields + 2) & 0xffff;
        assertTrue(valueLength >= 32);
        int foreignAddress = fields + 4;
        assertTrue(foreignAddress + 32 <= row256 + rowLength - 4);
        assertTrue(foreignAddress != block1);

        // A fully valid BLK header from another recording, placed at a
        // different address in this file, looks structurally plausible.
        byte[] replaced = source.clone();
        System.arraycopy(donorBytes, donorBlock1, replaced, foreignAddress, 32);
        refreshRowChecksum(replaced, row256);
        bytes = ByteBuffer.wrap(replaced).order(ByteOrder.LITTLE_ENDIAN);
        bytes.putLong(block2 + 12, foreignAddress);
        CRC32 blockCrc = new CRC32();
        blockCrc.update(replaced, block2, 28);
        bytes.putInt(block2 + 28, (int) blockCrc.getValue());

        // The scanner must see the original tail. Switching the real file
        // when recovery reads the confirmed block isolates the later chain check.
        try (RestoreBoundaryRewrite channel = new RestoreBoundaryRewrite(
                FileChannel.open(archive.toPath(), StandardOpenOption.READ, StandardOpenOption.WRITE),
                row512, block1 + 32L, replaced)) {
            IOException error = assertThrows(IOException.class, () -> {
                try (AswfReader ignored = AswfReader.openLive(channel, true)) {
                    fail("accepted recovery through a foreign block");
                }
            });
            assertEquals("unrelated recovery block", error.getMessage());
            assertTrue(channel.replaced);
            assertTrue(channel.isOpen());
            assertArrayEquals(replaced, Files.readAllBytes(archive.toPath()));
        }
    }

    private static final class RestoreBoundaryRewrite extends FileChannel {
        private final FileChannel delegate;
        private final long armAt, trigger;
        private final byte[] replacement;
        private boolean armed, replaced;

        RestoreBoundaryRewrite(FileChannel delegate, long armAt, long trigger, byte[] replacement) {
            this.delegate = delegate;
            this.armAt = armAt;
            this.trigger = trigger;
            this.replacement = replacement;
        }

        private void replaceAtRecoveryRead() throws IOException {
            long at = delegate.position();
            if (at >= armAt) {
                armed = true;
                return;
            }
            if (!armed || replaced || at != trigger) return;
            ByteBuffer bytes = ByteBuffer.wrap(replacement);
            long position = 0;
            while (bytes.hasRemaining()) {
                int written = delegate.write(bytes, position);
                if (written <= 0) throw new IOException("replacement made no progress");
                position += written;
            }
            delegate.force(false);
            replaced = true;
        }

        @Override public int read(ByteBuffer dst) throws IOException {
            replaceAtRecoveryRead();
            return delegate.read(dst);
        }

        @Override public long read(ByteBuffer[] dsts, int offset, int length) throws IOException {
            replaceAtRecoveryRead();
            return delegate.read(dsts, offset, length);
        }

        @Override public int read(ByteBuffer dst, long position) throws IOException {
            return delegate.read(dst, position);
        }

        @Override public int write(ByteBuffer src) throws IOException {
            return delegate.write(src);
        }

        @Override public long write(ByteBuffer[] srcs, int offset, int length) throws IOException {
            return delegate.write(srcs, offset, length);
        }

        @Override public int write(ByteBuffer src, long position) throws IOException {
            return delegate.write(src, position);
        }

        @Override public long position() throws IOException {
            return delegate.position();
        }

        @Override public FileChannel position(long newPosition) throws IOException {
            delegate.position(newPosition);
            replaceAtRecoveryRead();
            return this;
        }

        @Override public long size() throws IOException {
            return delegate.size();
        }

        @Override public FileChannel truncate(long size) throws IOException {
            delegate.truncate(size);
            return this;
        }

        @Override public void force(boolean metaData) throws IOException {
            delegate.force(metaData);
        }

        @Override public long transferTo(long position, long count, WritableByteChannel target) throws IOException {
            return delegate.transferTo(position, count, target);
        }

        @Override public long transferFrom(ReadableByteChannel src, long position, long count) throws IOException {
            return delegate.transferFrom(src, position, count);
        }

        @Override public MappedByteBuffer map(MapMode mode, long position, long size) throws IOException {
            return delegate.map(mode, position, size);
        }

        @Override public FileLock lock(long position, long size, boolean shared) throws IOException {
            return delegate.lock(position, size, shared);
        }

        @Override public FileLock tryLock(long position, long size, boolean shared) throws IOException {
            return delegate.tryLock(position, size, shared);
        }

        @Override protected void implCloseChannel() throws IOException {
            delegate.close();
        }
    }
}
