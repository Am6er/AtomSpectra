package org.fe57.atomspectra;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.fe57.atomspectra.SpectrogramRangeExporter.Sum;
import java.io.IOException;
import java.io.File;
import java.io.InterruptedIOException;
import static org.junit.Assert.*;

public class SpectrogramBlockSumsTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();
    private final CancellationToken token = new CancellationToken();

    private static final class Steps implements SpectrogramBlockSums.Progress {
        long raw, cached;
        public void advance(long rows) { cached += rows; }
        public void run() { raw++; }
    }

    private SpectrogramBlockSums build(File file, int version, int bin, long budget) throws Exception {
        SpectrogramArchive.Part part = new SpectrogramArchive.Part(file, version, token, ignored -> {}, null, true);
        SpectrogramBlockSums blocks = SpectrogramBlockSums.create(part, bin, budget);
        assertNotNull(blocks);
        SpectrogramBins.Sink sink = (a,b,c,d,e,f,g,h,i,j,k,l,m,n) -> {};
        try (SpectrogramReader reader = new SpectrogramReader(file, version)) {
            SpectrogramBins.scanLevels(reader, 0, reader.rows, new int[]{bin, bin/2}, token,
                    new SpectrogramBins.Sink[]{sink, sink}, true, blocks);
        }
        assertTrue(blocks.current(part));
        return blocks;
    }

    private Steps compare(SpectrogramBlockSums blocks, SpectrogramReader reader, long first, long stop)
            throws Exception {
        Sum expected = new Sum(), actual = new Sum();
        SpectrogramBlockSums.raw(reader, first, stop, expected, token, () -> {});
        Steps steps = new Steps();
        blocks.add(reader, first, stop, actual, token, steps);
        assertEquals(stop - first, steps.raw + steps.cached);
        assertEquals(expected.startMillis, actual.startMillis);
        assertEquals(expected.end, actual.end);
        assertEquals(expected.total, actual.total);
        assertEquals(expected.micros, actual.micros);
        assertEquals(expected.device, actual.device);
        assertArrayEquals(expected.calibration, actual.calibration, 0);
        assertArrayEquals(expected.counts, actual.counts);
        return steps;
    }

    @Test public void bandWithReversedBoundsPublishesNothingAndCanBeRetried() throws Exception {
        File file = new File(folder.getRoot(), "band.aswf");
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 3)) {
            writer.write(new long[]{9, 0, 3}, 500000);
            writer.write(new long[]{1, 2, 0}, 250000);
            writer.complete();
        }
        try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
            int[] delivered = {0};
            SpectrogramBins.Sink sink = (counts, seconds, grid, start, end, last, dose, compensated,
                                         gap, rows, peaks, tail, cps, offset) -> {
                delivered[0]++;
                assertEquals(1, rows);
                assertArrayEquals(new long[]{1, 2, 0}, counts);
                assertEquals(.25, seconds, 0);
            };
            // Reading the preceding timestamp turns [2,1) into a legal empty reader scan.
            java.io.IOException error = assertThrows(java.io.IOException.class,
                    () -> SpectrogramBins.scanBand(reader, 2, 1, 1, token, sink));
            assertEquals("ASWF history changed", error.getMessage());
            assertEquals(0, delivered[0]);
            SpectrogramBins.scanBand(reader, 1, 2, 1, token, sink);
            assertEquals(1, delivered[0]);
        }
    }

    @Test public void exactEdgesPartialTailZeroTimeAndCancellation() throws Exception {
        File file = new File(folder.getRoot(), "blocks.aswf");
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 5)) {
            for (int i = 0; i < 53; i++)
                writer.write(new long[]{i, 1, 0, 0, 100000}, i % 4 == 0 ? 0 : 100003 + i);
            writer.complete();
        }
        SpectrogramBlockSums blocks = build(file, 8, 6, 2400);
        try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
            assertEquals(53, compare(blocks, reader, 0, 53).cached);
            assertEquals(0, compare(blocks, reader, 2, 8).cached);
            assertEquals(18, compare(blocks, reader, 3, 51).cached);
            assertEquals(17, compare(blocks, reader, 36, 53).cached);
            assertThrows(InterruptedIOException.class,
                    () -> blocks.add(reader, 0, 53, new Sum(), token, token::cancel));
        }
    }

    @Test public void emptyExposureBlockAndStaleIndexFallBackToOriginalRows() throws Exception {
        File file = new File(folder.getRoot(), "empty-block.aswf");
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 1)) {
            for (int i = 0; i < 12; i++)
                writer.write(new long[]{i + 1}, i >= 4 && i < 8 ? 0 : 1000000);
            writer.complete();
        }
        SpectrogramArchive archive = new SpectrogramArchive();
        SpectrogramArchive.Part part = new SpectrogramArchive.Part(file, 8, token);
        archive.append(part);
        part.blocks = build(file, 8, 4, 4096);
        SpectrogramArchive.Range all = new SpectrogramArchive.Range(archive.id, 0, 11, java.util.Collections.emptyList());
        Steps indexed = new Steps();
        Sum result = SpectrogramSelectionSums.readBlocks(archive, all, token, indexed);
        assertEquals(4, indexed.raw);
        assertEquals(8, indexed.cached);
        assertEquals(8000000, result.micros);
        assertArrayEquals(new long[]{52}, result.counts);
        assertTrue(file.setLastModified(file.lastModified() - 60000));
        assertFalse(part.blocks.current(part));
        Steps stale = new Steps();
        Sum reread = SpectrogramSelectionSums.readBlocks(archive, all, token, stale);
        assertEquals(0, stale.cached);
        assertEquals(12, stale.raw);
        assertEquals(result.micros, reread.micros);
        assertArrayEquals(result.counts, reread.counts);
        try (java.io.FileOutputStream tail = new java.io.FileOutputStream(file, true)) { tail.write(0); }
        assertFalse(part.blocks.current(part));
    }

    @Test public void zeroDurationPrefixRetainsTimestampAndCountsOfFirstContributingRow() throws Exception {
        File file = new File(folder.getRoot(), "zero-prefix.aswf");
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 4)) {
            for (int i = 0; i < 256; i++)
                writer.write(aswf8.Spectrum.of(17000000000000000L + i * 10000000L,
                        i < 3 ? 0 : 1000000, 1, i, 0, new long[]{i, 1, 0, 0}, null, null));
            writer.complete();
        }
        SpectrogramBlockSums blocks = build(file, 8, 128, 4096);
        try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
            assertEquals(125, compare(blocks, reader, 3, 128).cached);
            assertEquals(124, compare(blocks, reader, 4, 128).cached);
            assertEquals(128, compare(blocks, reader, 0, 128).cached);
        }
    }

    @Test public void inconsistentBlockComplementsRescanTheSelectedRowsAndKeepTheIndexIntact() throws Exception {
        File initial = new File(folder.getRoot(), "original-index.aswf");
        writeConstantBlockFile(initial, 256, 4, 1, 1000000L);
        SpectrogramBlockSums blocks = build(initial, 8, 128, 4096);
        // Exercise the fallback when the open reader and the cached block disagree.
        checkReplacedBlock(blocks, "shorter", 100, 4, 1, 1000000L, 0, 99);
        checkReplacedBlock(blocks, "long-duration", 256, 4, 1, 128000000L, 1, 128);
        checkReplacedBlock(blocks, "wider", 256, 8, 1, 1000000L, 1, 128);
        checkReplacedBlock(blocks, "larger-count", 256, 4, 129, 1000000L, 1, 128);
        try (SpectrogramReader reader = new SpectrogramReader(initial, 8)) {
            assertEquals(127, compare(blocks, reader, 1, 128).cached);
        }
    }

    private void checkReplacedBlock(SpectrogramBlockSums blocks, String name, int rows, int channels,
                                    long count, long duration, int first, int stop) throws Exception {
        File replacement = new File(folder.getRoot(), name + ".aswf");
        writeConstantBlockFile(replacement, rows, channels, count, duration);
        try (SpectrogramReader reader = new SpectrogramReader(replacement, 8)) {
            assertEquals(name, stop - first, compare(blocks, reader, first, stop).raw);
        }
    }

    private static void writeConstantBlockFile(File file, int rows, int channels, long count,
                                               long duration) throws Exception {
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), channels)) {
            long[] counts = new long[channels];
            counts[0] = count;
            for (int i = 0; i < rows; i++) writer.write(counts, duration);
            writer.complete();
        }
    }

    @Test public void mostlySelectedEdgesUseExactComplementsWithoutChangingCachedBlocks() throws Exception {
        int bin = 256;
        File file = new File(folder.getRoot(), "edges.aswf");
        long[][] values = new long[3 * bin + 100][];
        long[] durations = new long[values.length];
        for (int i = 0; i < values.length; i++) {
            values[i] = sparseCounts(i, 64);
            durations[i] = i % 23 == 0 ? 0 : 1000000L + i;
        }
        durations[5] = Long.MIN_VALUE;
        writeRows(file, 64, values, durations);
        SpectrogramBlockSums blocks = build(file, 8, bin, 32 * 1024);
        try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
            // Both cuts retain most of a valid block. Include an unsigned duration
            // in the first omitted prefix and exercise the partial last block.
            assertEquals(0, compare(blocks, reader, 11, 750).raw);
            assertEquals(0, compare(blocks, reader, 3, 861).raw);
            assertEquals(0, compare(blocks, reader, 0, values.length).raw);
            // A zero-time boundary needs the next contributing timestamp.
            assertTrue(compare(blocks, reader, 23, 512).raw > 0);
            assertTrue(compare(blocks, reader, 0, 484).raw > 0);
            assertEquals(6, compare(blocks, reader, 9, 15).raw);
            compare(blocks, reader, 11, 750);
        }
    }

    @Test public void largeControlFileMatchesEveryOriginalChannel() throws Exception {
        String path = System.getenv("ATOM_ASWF_CONTROL");
        org.junit.Assume.assumeNotNull(path);
        File file = new File(path);
        SpectrogramBlockSums blocks = build(file, 7, 978, 12L << 20);
        try (SpectrogramReader reader = new SpectrogramReader(file, 7)) {
            assertTrue(compare(blocks, reader, 978, 262104).cached > 255000);
            assertTrue(compare(blocks, reader, 34791, 166821).cached > 128000);
            assertEquals(reader.rows, compare(blocks, reader, 0, reader.rows).cached);
        }
    }

    @Test public void composePinchAroundSourceRowAndClampAtBothEnds() {
        assertEquals(4750, AtomSpectraSpectrogramView.zoomCenter(10000, 5000, 100, 10, 5, 0));
        assertEquals(5125, AtomSpectraSpectrogramView.zoomCenter(10000, 5000, 100, 10, 5, .75f));
        assertEquals(500, AtomSpectraSpectrogramView.zoomCenter(10000, 0, 100, 5, 10, .75f));
        assertEquals(9500, AtomSpectraSpectrogramView.zoomCenter(10000, 9999, 100, 5, 10, .25f));
        assertEquals(5000, AtomSpectraSpectrogramView.zoomCenter(10000, 7000, 100, 5, 100, .25f));
    }

    private static long[] sparseCounts(int row, int channels) {
        long[] values = new long[channels];
        int a = row % channels;
        values[a] = 0xFFFFFFFFL - row;
        values[(a + 13) % channels] = 1000003L + row * 97L;
        values[(a + 37) % channels] = 2000000000L + row * 121L;
        return values;
    }

    private static void writeRows(File file, int channels, long[][] rows, long[] durations)
            throws Exception {
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), channels)) {
            for (int i = 0; i < rows.length; i++) writer.write(rows[i], durations[i]);
            writer.complete();
        }
    }

    @Test public void sparseUnsignedDurationsMatchRawRowsAndPublishedBlocks() throws Exception {
        final int channels = 64, rowCount = 81, bin = 4;
        long[][] values = new long[rowCount][];
        long[] durations = new long[rowCount];
        for (int i = 0; i < rowCount; i++) {
            values[i] = sparseCounts(i, channels);
            // One duration above Long.MAX_VALUE as unsigned, plus empty exposures.
            durations[i] = i == 1 ? Long.MIN_VALUE : i % 5 == 0 ? 0 : 500L + i * 37L;
        }
        File file = new File(folder.getRoot(), "sparse-unsigned.aswf");
        writeRows(file, channels, values, durations);
        // rows=81, bin=4, budget=10240 -> capacity=10, groups=21, stride=12, seven blocks.
        SpectrogramBlockSums blocks = build(file, 8, bin, 10240);

        long[] expectedCounts = new long[channels];
        long expectedMicros = 0, expectedTotal = 0;
        for (int i = 0; i < rowCount; i++) {
            if (durations[i] == 0) continue;
            expectedMicros += durations[i];
            for (int c = 0; c < channels; c++) {
                expectedCounts[c] += values[i][c];
                expectedTotal += values[i][c];
            }
        }
        assertTrue(expectedMicros < 0);
        try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
            Steps whole = compare(blocks, reader, 0, rowCount);
            assertEquals(rowCount, whole.cached);
            assertEquals(0, whole.raw);

            Sum published = new Sum();
            Steps direct = new Steps();
            blocks.add(reader, 0, rowCount, published, token, direct);
            assertEquals(rowCount, direct.cached);
            assertEquals(0, direct.raw);
            assertEquals(expectedMicros, published.micros);
            assertEquals(expectedTotal, published.total);
            assertArrayEquals(expectedCounts, published.counts);
            assertNull(published.startMillis);

            int[][] ranges = {{3, 80}, {11, rowCount}, {23, 36}, {0, 11}, {36, 48}};
            long[] cached = {60, 69, 12, 0, 12}, raw = {17, 1, 1, 11, 0};
            for (int i = 0; i < ranges.length; i++) {
                Steps steps = compare(blocks, reader, ranges[i][0], ranges[i][1]);
                assertEquals("cached " + i, cached[i], steps.cached);
                assertEquals("raw " + i, raw[i], steps.raw);
            }
        }
    }

    @Test public void durationOverflowAtPublishedBlockBoundaryIsAtomicAndKeepsNeighbors() throws Exception {
        final int channels = 19, rowCount = 15, bin = 3;
        long[] durations = {
                Long.MIN_VALUE, 0, 5,                 // block 0: 2^63 + 5
                Long.MAX_VALUE, 1, 0,                 // block 1: (2^63 - 1) + 1 = 2^63
                -1L, 1, 0,                            // block 2: unsigned max + 1 overflows within block
                1000000, 2000000, 0,                  // block 3
                3000000, 0, 4000000                   // block 4
        };
        assertEquals(rowCount, durations.length);
        long[][] values = new long[rowCount][];
        for (int i = 0; i < rowCount; i++) values[i] = sparseCounts(i, channels);
        File file = new File(folder.getRoot(), "boundary-overflow.aswf");
        writeRows(file, channels, values, durations);
        // budget=4096 -> capacity=6, groups=5, stride=3: each coarse group is one published block.
        SpectrogramBlockSums blocks = build(file, 8, bin, 4096);

        try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
            Steps first = compare(blocks, reader, 0, 3);
            assertEquals(3, first.cached);
            assertEquals(0, first.raw);
            Steps second = compare(blocks, reader, 3, 6);
            assertEquals(3, second.cached);
            assertEquals(0, second.raw);

            Sum seeded = new Sum();
            Steps seed = new Steps();
            blocks.add(reader, 0, 3, seeded, token, seed);
            assertEquals(3, seed.cached);
            assertEquals(0, seed.raw);
            long[] beforeCounts = seeded.counts.clone();
            double[] beforeGrid = seeded.calibration.clone();
            long beforeMicros = seeded.micros, beforeEnd = seeded.end, beforeTotal = seeded.total;
            Long beforeStart = seeded.startMillis;
            String beforeDevice = seeded.device;

            // Appending block 1 across the published block boundary exceeds unsigned 64 bits.
            Steps rejected = new Steps();
            IOException overflow = assertThrows(IOException.class,
                    () -> blocks.add(reader, 3, 6, seeded, token, rejected));
            assertEquals("Duration overflow", overflow.getMessage());
            assertEquals(0, rejected.cached);
            assertEquals(0, rejected.raw);
            assertArrayEquals(beforeCounts, seeded.counts);
            assertArrayEquals(beforeGrid, seeded.calibration, 0);
            assertEquals(beforeMicros, seeded.micros);
            assertEquals(beforeEnd, seeded.end);
            assertEquals(beforeTotal, seeded.total);
            assertEquals(beforeStart, seeded.startMillis);
            assertEquals(beforeDevice, seeded.device);

            // From an empty accumulator the first complete block is accepted before block 1 is rejected.
            Sum combined = new Sum();
            Steps prefix = new Steps();
            assertThrows(IOException.class, () -> blocks.add(reader, 0, 6, combined, token, prefix));
            assertEquals(3, prefix.cached);
            assertEquals(0, prefix.raw);
            assertArrayEquals(beforeCounts, combined.counts);
            assertEquals(beforeMicros, combined.micros);
            assertEquals(beforeTotal, combined.total);

            // Block 2 was never published: raw fallback rejects its second row atomically.
            Sum broken = new Sum();
            Steps fallback = new Steps();
            assertThrows(IOException.class, () -> blocks.add(reader, 6, 9, broken, token, fallback));
            assertEquals(0, fallback.cached);
            assertEquals(1, fallback.raw);
            assertArrayEquals(values[6], broken.counts);
            assertEquals(-1L, broken.micros);
            long rowTotal = 0;
            for (long value : values[6]) rowTotal += value;
            assertEquals(rowTotal, broken.total);

            // Neighboring published blocks remain exact and cached after both failures.
            Steps tail = compare(blocks, reader, 9, rowCount);
            assertEquals(6, tail.cached);
            assertEquals(0, tail.raw);
        }
    }

    @Test public void sparseUnsignedSumsStayExactAcrossPartBoundary() throws Exception {
        final int channels = 23, bin = 3;
        long[] firstDurations = {5000L, Long.MIN_VALUE, 0, 7000L, 9000L, 0, 11000L, 13000L, 0};
        long[] secondDurations = {17000L, 0, 19000L, 21000L, 0, 23000L, 25000L};
        long[][] firstValues = new long[firstDurations.length][];
        long[][] secondValues = new long[secondDurations.length][];
        for (int i = 0; i < firstValues.length; i++) firstValues[i] = sparseCounts(i, channels);
        for (int i = 0; i < secondValues.length; i++) secondValues[i] = sparseCounts(i, channels);
        File firstFile = new File(folder.getRoot(), "unsigned-part-a.aswf");
        File secondFile = new File(folder.getRoot(), "unsigned-part-b.aswf");
        writeRows(firstFile, channels, firstValues, firstDurations);
        writeRows(secondFile, channels, secondValues, secondDurations);

        SpectrogramArchive archive = new SpectrogramArchive();
        SpectrogramArchive.Part firstPart = new SpectrogramArchive.Part(firstFile, 8, token);
        archive.append(firstPart);
        firstPart.blocks = build(firstFile, 8, bin, 4096);
        SpectrogramArchive.Part secondPart = new SpectrogramArchive.Part(secondFile, 8, token);
        archive.append(secondPart);
        secondPart.blocks = build(secondFile, 8, bin, 4096);
        int totalRows = firstDurations.length + secondDurations.length;

        long[] expectedCounts = new long[channels];
        long expectedMicros = 0, expectedTotal = 0;
        for (int i = 0; i < firstDurations.length; i++) {
            if (firstDurations[i] == 0) continue;
            expectedMicros += firstDurations[i];
            for (int c = 0; c < channels; c++) {
                expectedCounts[c] += firstValues[i][c];
                expectedTotal += firstValues[i][c];
            }
        }
        for (int i = 0; i < secondDurations.length; i++) {
            if (secondDurations[i] == 0) continue;
            expectedMicros += secondDurations[i];
            for (int c = 0; c < channels; c++) {
                expectedCounts[c] += secondValues[i][c];
                expectedTotal += secondValues[i][c];
            }
        }
        assertEquals(Long.MIN_VALUE + 150000L, expectedMicros);

        SpectrogramArchive.Range all = new SpectrogramArchive.Range(
                archive.id, 0, totalRows - 1, java.util.Collections.emptyList());
        Steps allSteps = new Steps();
        Sum allSum = SpectrogramSelectionSums.readBlocks(archive, all, token, allSteps);
        assertEquals(totalRows, allSteps.cached);
        assertEquals(0, allSteps.raw);
        assertEquals(expectedMicros, allSum.micros);
        assertEquals(expectedTotal, allSum.total);
        assertArrayEquals(expectedCounts, allSum.counts);
        Sum raw = new Sum();
        try (SpectrogramReader firstReader = new SpectrogramReader(firstFile, 8);
             SpectrogramReader secondReader = new SpectrogramReader(secondFile, 8)) {
            SpectrogramBlockSums.raw(firstReader, 0, firstDurations.length, raw, token, () -> {});
            SpectrogramBlockSums.raw(secondReader, 0, secondDurations.length, raw, token, () -> {});
        }
        assertEquals(raw.startMillis, allSum.startMillis);
        assertEquals(raw.end, allSum.end);
        assertEquals(raw.micros, allSum.micros);
        assertEquals(raw.total, allSum.total);
        assertEquals(raw.device, allSum.device);
        assertArrayEquals(raw.calibration, allSum.calibration, 0);
        assertArrayEquals(raw.counts, allSum.counts);

        // Global [1, 14): reads raw edges on both sides while using complete cached blocks across the seam.
        SpectrogramArchive.Range crossing = new SpectrogramArchive.Range(
                archive.id, 1, totalRows - 3, java.util.Collections.emptyList());
        Steps crossSteps = new Steps();
        Sum crossSum = SpectrogramSelectionSums.readBlocks(archive, crossing, token, crossSteps);
        assertEquals(13, crossSteps.raw + crossSteps.cached);
        assertEquals(9, crossSteps.cached);
        assertEquals(4, crossSteps.raw);
        assertEquals(Long.MIN_VALUE + 97000L, crossSum.micros);
        Sum crossRaw = new Sum();
        try (SpectrogramReader firstReader = new SpectrogramReader(firstFile, 8);
             SpectrogramReader secondReader = new SpectrogramReader(secondFile, 8)) {
            SpectrogramBlockSums.raw(firstReader, 1, firstDurations.length, crossRaw, token, () -> {});
            SpectrogramBlockSums.raw(secondReader, 0, 5, crossRaw, token, () -> {});
        }
        assertEquals(crossRaw.startMillis, crossSum.startMillis);
        assertEquals(crossRaw.end, crossSum.end);
        assertEquals(crossRaw.micros, crossSum.micros);
        assertEquals(crossRaw.total, crossSum.total);
        assertEquals(crossRaw.device, crossSum.device);
        assertArrayEquals(crossRaw.calibration, crossSum.calibration, 0);
        assertArrayEquals(crossRaw.counts, crossSum.counts);
    }
}
