package org.fe57.atomspectra;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32;

import org.json.JSONObject;

import static org.junit.Assert.*;

public class SpectrogramReaderTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();
    private final CancellationToken token = new CancellationToken();

    private File sample(String name) throws Exception {
        return new File(getClass().getResource("/aswf/" + name + ".aswf").toURI());
    }

    @Test public void opensAllSdkProfilesBySignature() throws Exception {
        for (String name : new String[]{"sample", "sdk", "demo", "mixed", "live", "v8/demo"}) {
            File file = sample(name);
            int version = SpectrogramReader.version(file);
            assertEquals(name.startsWith("v8") ? 8 : 7, version);
            try (SpectrogramReader r = new SpectrogramReader(file, version)) {
                r.validate(token, 16000000);
                long[] count = {0};
                r.readRange(0, r.rows, row -> {
                    assertTrue(row.counts.length > 0);
                    count[0]++;
                });
                assertTrue(r.rows > 0);
                assertEquals(r.rows, count[0]);
            }
        }
    }

    @Test public void referenceTelemetryAndBadPressureWithValidCrc() throws Exception {
        File file = sample("v8/reference");
        try (SpectrogramReader r = new SpectrogramReader(file, 8)) {
            r.readRange(0, 1, row -> {
                assertArrayEquals(new long[]{1, 2}, row.counts);
                assertEquals(760, row.telemetry.pressure, 0);
                assertEquals(500, row.millis - row.telemetry.fixMillis, 0);
                assertEquals(.25, row.telemetry.compensated, 0);
                assertEquals(4, row.telemetry.compensatedError, 0);
                assertEquals(55.75, row.telemetry.latitude, 0);
                assertEquals(.5, row.telemetry.speedAccuracy, 0);
            });
        }
        byte[] image = Files.readAllBytes(file.toPath());
        ByteBuffer b = ByteBuffer.wrap(image).order(ByteOrder.LITTLE_ENDIAN);
        int p = 67 + 44 + 2;
        while (b.getShort(p) != 18) p += 4 + b.getShort(p + 2);
        b.putFloat(p + 4, 0);
        CRC32 crc = new CRC32();
        crc.update(image, 67, 155);
        b.putInt(222, (int) crc.getValue());
        File bad = tmp.newFile("renamed.txt");
        Files.write(bad.toPath(), image);
        try (SpectrogramReader reader = new SpectrogramReader(bad, SpectrogramReader.version(bad))) {
            assertThrows(IOException.class, () -> reader.readRange(0, 1, row -> fail()));
        }
        image[3] = '7';
        Files.write(bad.toPath(), image);
        assertThrows(IOException.class, () -> SpectrogramReader.version(bad));
    }

    @Test public void exclusiveWriterAndInterruptedSnapshot() throws Exception {
        File f = new File(tmp.getRoot(), "live.aswf");
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(f.getPath(), 5)) {
            for (int i = 0; i < 513; i++) writer.write(new long[]{i, 0, 0, 0, 1}, 10000);
            byte[] before = Files.readAllBytes(f.toPath());
            assertThrows(IOException.class, () -> aswf8.AswfWriter.createLive(f.getPath(), 5));
            assertThrows(IOException.class, () -> aswf8.AswfWriter.resume(f.getPath()));
            assertArrayEquals(before, Files.readAllBytes(f.toPath()));
            try (SpectrogramReader snap = new SpectrogramReader(f, 8)) {
                assertFalse(snap.complete);
                assertEquals(513, snap.rows);
                SpectrogramRangeExporter.Sum sum = new SpectrogramRangeExporter.Sum();
                SpectrogramRangeExporter.sumAswf(snap, 255, 258, sum, token, () -> {});
                assertArrayEquals(new long[]{768,0,0,0,3}, sum.counts);
                assertEquals(30000, sum.micros);
            }
            writer.complete();
        }
    }

    @Test public void largeControlFileWhenSupplied() throws Exception {
        String path = System.getenv("ATOM_ASWF_CONTROL");
        org.junit.Assume.assumeNotNull(path);
        long[][] ranges = {
            {0,10,4298,19994164}, {255,258,1230,5998330}, {0,35000,15419034,70008050623L},
            {34999,35002,1334,5998186}, {35000,70000,15417672,70012052563L},
            {131838,131848,4390,19994038}, {228686,263686,15495656,69989946992L},
            {263676,263686,4249,18994228}, {0,263686,116179273,527320153700L}
        };
        try (SpectrogramReader r = new SpectrogramReader(new File(path), 7)) {
            // The original instrument may have resumed the file. The reference
            // intervals are fixed, including the entire original 263686-row prefix.
            assertTrue("Reference file has been truncated", r.rows >= 263686);
            for (long[] range : ranges) {
                SpectrogramRangeExporter.Sum sum = new SpectrogramRangeExporter.Sum();
                SpectrogramRangeExporter.sumAswf(r, range[0], range[1], sum, token, () -> {});
                assertEquals(range[2], Arrays.stream(sum.counts).sum());
                assertEquals(range[3], sum.micros);
                assertEquals(8192, sum.counts.length);
                assertEquals(5, sum.calibration.length);
            }
        }
    }

    private static byte[] littleEndianLong(long value) {
        return ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(value).array();
    }

    @Test public void metadataFallbacksAndExplicitStartBoundsStayBounded() throws Exception {
        File file = new File(tmp.getRoot(), "metadata-edges.aswf");
        try {
            JSONObject metadata = new JSONObject("{\"kind\":\"export\",\"source\":\"atom3\","
                    + "\"title\":\" \\t \",\"original\":{\"lines\":[\"\",\"\",\"-7\",\"\",\"\",\"\","
                    + "\"  Recovered label  \",\"DEV-77\"]}}");
            aswf.Spectrum exported = aswf.Spectrum.of(Long.MIN_VALUE, 1_000_000L, 1, 0, 0,
                    new long[]{3, 1}, null, null);
            aswf.AswfWriter.write(file.getPath(), metadata, 2, 1, null, Collections.singletonList(exported));
            try (SpectrogramReader reader = new SpectrogramReader(file, 7)) {
                assertEquals("DEV-77", reader.detector());
                SpectrogramMetadata header = SpectrogramMetadata.aswfHeader(7, reader.metadata);
                assertEquals(7, header.format);
                assertEquals("Recovered label", header.title);
                assertEquals(0, header.time);
                int[] visited = {0};
                reader.readRange(0, 1, row -> {
                    assertEquals(1_000_000L, row.micros);
                    assertArrayEquals(new long[]{3, 1}, row.counts);
                    assertFalse(row.hasStart);
                    visited[0]++;
                });
                assertEquals(1, visited[0]);
            }

            long[] counts = {5};
            double[] calibration = {1.0, 0.0};
            Map<Integer, byte[]> explicit = Collections.singletonMap(5, littleEndianLong(2_000_000L));
            SpectrogramReader.Row byExplicit = new SpectrogramReader.Row(counts, calibration,
                    9_000_000L, 10_000_000L, 1, 2, explicit, false);
            assertTrue(byExplicit.hasStart);
            assertEquals(2_000_000L, byExplicit.startTicks);
            assertEquals(200, byExplicit.startMillis);
            assertEquals(1, byExplicit.startToleranceMillis);
            assertFalse(byExplicit.gapAfter(199));
            assertTrue(byExplicit.gapAfter(198));

            Map<Integer, byte[]> elapsed = Collections.singletonMap(7, littleEndianLong(300_000L));
            SpectrogramReader.Row byElapsed = new SpectrogramReader.Row(counts, calibration,
                    9_000_000L, 10_000_000L, 1, 3, elapsed, false);
            assertTrue(byElapsed.hasStart);
            assertEquals(7_000_000L, byElapsed.startTicks);
            assertEquals(700, byElapsed.startMillis);
            assertEquals(1, byElapsed.startToleranceMillis);

            SpectrogramReader.Row slow = new SpectrogramReader.Row(counts, calibration,
                    10_000_000L, 200_000_000L, 1, 4, Collections.emptyMap(), false);
            assertTrue(slow.hasStart);
            assertEquals(100_000_000L, slow.startTicks);
            assertEquals(10_000L, slow.startMillis);
            assertEquals(250, slow.startToleranceMillis);
            assertFalse(slow.gapAfter(9750));
            assertTrue(slow.gapAfter(9749));

            SpectrogramReader.Row unsigned = new SpectrogramReader.Row(counts, calibration,
                    -1L, Long.MIN_VALUE, 1, 5, Collections.emptyMap(), false);
            assertEquals(0L, unsigned.millis);
            assertFalse(unsigned.hasStart);
            assertEquals(250, unsigned.startToleranceMillis);
            assertEquals(18446744073709.5516, SpectrogramReader.seconds(-1L), 0.01);

            Map<Integer, byte[]> futureStart = Collections.singletonMap(5, littleEndianLong(20_000_000L));
            SpectrogramReader.Row inverted = new SpectrogramReader.Row(counts, calibration,
                    1_000_000L, 10_000_000L, 1, 6, futureStart, false);
            assertEquals(20_000_000L, inverted.startTicks);
            assertFalse(inverted.hasStart);
            assertFalse(inverted.gapAfter(0));
        } finally {
            Files.deleteIfExists(file.toPath());
        }
    }

    @Test public void corruptionAfterValidationIsRejectedWithoutDeliveringRows() throws Exception {
        File file = new File(tmp.getRoot(), "damaged-export.aswf");
        try {
            try (aswf.AswfWriter.WriterSession writer = aswf.AswfWriter.open(file.getPath(), 2)) {
                for (int i = 0; i < 3; i++) writer.write(new long[]{10 + i, i}, 1_000_000L);
                writer.complete();
            }
            try (SpectrogramReader reader = new SpectrogramReader(file, 7)) {
                assertTrue(reader.complete);
                assertEquals(3, reader.rows);
                reader.validate(token, 16_000_000L);
                List<long[]> before = new ArrayList<>();
                reader.readRange(0, reader.rows, row -> before.add(row.counts.clone()));
                assertEquals(3, before.size());
                assertArrayEquals(new long[]{10, 0}, before.get(0));
                assertArrayEquals(new long[]{12, 2}, before.get(2));

                long rowStart;
                byte[] header = new byte[32];
                try (RandomAccessFile raw = new RandomAccessFile(file, "rw")) {
                    raw.readFully(header);
                    ByteBuffer b = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
                    assertEquals(7, Short.toUnsignedInt(b.getShort(4)));
                    int jsonLength = b.getInt(8);
                    int channels = Short.toUnsignedInt(b.getShort(12));
                    int baseKind = header[14] & 255;
                    rowStart = 32L + jsonLength + (long) channels * 4 * baseKind;
                    raw.seek(rowStart + 8);
                    int changed = raw.read() ^ 0x5a;
                    raw.seek(rowStart + 8);
                    raw.write(changed);
                }

                List<Long> delivered = new ArrayList<>();
                assertThrows(IOException.class, () -> reader.readRange(0, reader.rows,
                        row -> delivered.add(row.identity)));
                assertTrue(delivered.isEmpty());
                assertThrows(IOException.class, () -> reader.scanRange(0, reader.rows,
                        row -> delivered.add(row.identity)));
                assertTrue(delivered.isEmpty());
            }
            assertThrows(IOException.class, () -> {
                try (SpectrogramReader reopened = new SpectrogramReader(file, 7)) {
                    reopened.validate(token, 16_000_000L);
                }
            });
        } finally {
            Files.deleteIfExists(file.toPath());
        }
    }

    @Test public void partialIndexRangesYieldOnlyRequestedRows() throws Exception {
        File file = new File(tmp.getRoot(), "partial-ranges.aswf");
        try {
            try (aswf.AswfWriter.WriterSession writer = aswf.AswfWriter.open(file.getPath(), 2)) {
                for (int i = 0; i < 5; i++) writer.write(new long[]{100 + i, i}, (i + 1) * 1_000_000L);
                writer.complete();
            }
            try (SpectrogramReader reader = new SpectrogramReader(file, 7)) {
                assertTrue(reader.complete);
                assertTrue(reader.indexed);
                assertEquals(5, reader.rows);
                List<Long> identities = new ArrayList<>();
                List<Long> micros = new ArrayList<>();
                List<Long> firstCounts = new ArrayList<>();
                reader.readRange(1, 4, row -> {
                    identities.add(row.identity);
                    micros.add(row.micros);
                    firstCounts.add(row.counts[0]);
                });
                assertEquals(Arrays.asList((1L << 32) | 1, (1L << 32) | 2, (1L << 32) | 3), identities);
                assertEquals(Arrays.asList(2_000_000L, 3_000_000L, 4_000_000L), micros);
                assertEquals(Arrays.asList(101L, 102L, 103L), firstCounts);

                identities.clear();
                micros.clear();
                firstCounts.clear();
                reader.scanRange(2, 5, row -> {
                    identities.add(row.identity);
                    micros.add(row.micros);
                    firstCounts.add(row.counts[0]);
                });
                assertEquals(Arrays.asList((1L << 32) | 2, (1L << 32) | 3, (1L << 32) | 4), identities);
                assertEquals(Arrays.asList(3_000_000L, 4_000_000L, 5_000_000L), micros);
                assertEquals(Arrays.asList(102L, 103L, 104L), firstCounts);
            }
        } finally {
            Files.deleteIfExists(file.toPath());
        }
    }
}
