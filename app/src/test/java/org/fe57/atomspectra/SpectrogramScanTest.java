package org.fe57.atomspectra;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileOutputStream;
import java.util.Arrays;
import java.util.zip.CRC32;
import java.util.zip.CheckedOutputStream;

import static org.junit.Assert.*;

public class SpectrogramScanTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    @Test public void sparseDisplayRowsMatchDenseReadIncludingOverflowAndEmptyBins() throws Exception {
        for (int n : new int[]{1033, 8192, 65536}) {
            long[] hits = new long[n];
            for (int ch = 0; ch < n; ch += 97) hits[ch] = ch + 1;
            hits[0] = 4;
            hits[7] = 8;
            hits[8] = 16;
            hits[n - 2] = 9;
            hits[n - 1] = 0xffffffffL;
            long[] dense = new long[n];
            Arrays.fill(dense, 2);
            long[][] rows = {dense, hits, new long[n], hits, new long[n]};
            File file = new File(tmp.getRoot(), "display-" + n + ".aswf");
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), n)) {
                for (int i = 0; i < rows.length; i++) writer.write(rows[i], i == 3 ? 0 : 2000000);
                writer.complete();
            }
            compareDisplayRows(file, 8, rows.length);
            File seven = new File(tmp.getRoot(), "display7-" + n + ".aswf");
            try (aswf.AswfWriter.WriterSession writer = aswf.AswfWriter.createLive(seven.getPath(), n)) {
                for (int i = 0; i < rows.length; i++) writer.write(rows[i], i == 3 ? 0 : 2000000);
                writer.complete();
            }
            compareDisplayRows(seven, 7, rows.length);
        }
    }

    private static void compareDisplayRows(File file, int version, int count) throws Exception {
        AtomSpectraSpectrogramData dense = new AtomSpectraSpectrogramData();
        AtomSpectraSpectrogramData scanned = new AtomSpectraSpectrogramData();
        dense.addWindowSegment(null, version, 0);
        scanned.addWindowSegment(null, version, 0);
        try (SpectrogramReader reader = new SpectrogramReader(file, version)) {
            reader.readRange(0, count, row -> dense.addRow(row, reader.indexed));
            int[] sparse = {0};
            reader.scanRange(0, count, row -> {
                if (row.nonzero != null && row.size > 0 && row.size < 1024) sparse[0]++;
                scanned.addRow(row, reader.indexed);
            });
            assertTrue(sparse[0] > 0);
        }
        AtomSpectraSpectrogramData.Snapshot a = dense.takeSnapshot(), b = scanned.takeSnapshot();
        AtomSpectraSpectrogramData.SegmentData left = a.getSegments().get(0), right = b.getSegments().get(0);
        assertEquals(count, right.getRowCount());
        assertEquals(left.getDurations(), right.getDurations());
        assertEquals(left.getTimestamps(), right.getTimestamps());
        for (int i = 0; i < count; i++) {
            assertArrayEquals(left.getSpectrogram().get(i), right.getSpectrogram().get(i), 0);
            assertEquals(left.chart.get(i).total, right.chart.get(i).total, 0);
            assertEquals(left.chart.get(i).lastGroupWithoutTail, right.chart.get(i).lastGroupWithoutTail, 0);
            assertArrayEquals(a.calibration(0, i), b.calibration(0, i), 0);
        }
    }

    @Test public void initialFrameUsesNewRecordingSettingsWithoutChangingCurrentProjection() {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        SpectrogramProjection saved = state.projection;
        try {
            state.projection = SpectrogramProjection.PEAKS;
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.addWindowSegment(null, 7, 0);
            data.addDelta(new long[]{9, 2, 0}, 3, 1, new double[]{0, 1}, RowTelemetry.EMPTY);
            SpectrogramFrame ready = data.prepareForOpen();
            assertSame(SpectrogramProjection.PEAKS, state.projection);
            state.projection = SpectrogramProjection.ORIGINAL;
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.total = 1;
            AtomSpectraSpectrogramData published = new AtomSpectraSpectrogramData();
            published.replace(data, archive, 0);
            assertSame(ready, published.takeSnapshot().frame(1, 1));
            assertEquals(3, ready.max, 0);
        } finally {
            state.projection = saved;
        }
    }

    @Test public void maximumIgnoresNonFiniteCellsAndUsesSignedMagnitude() {
        float[] values = {10, -5, Float.NaN, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY, 3, -20};
        assertEquals(5, SpectrogramFrame.maximum(values, 1, 6), 0);
        assertEquals(0, SpectrogramFrame.maximum(values, 2, 5), 0);
    }

    private static long[] counts(int row) {
        long[] values = new long[1033]; // A partial G64 group and nonuniform display bins.
        switch (row % 5) {
            case 0:
                Arrays.fill(values, 0xffffffffL);
                break;
            case 1:
                values[0] = 4;
                values[63] = values[64] = 0xffffffffL;
                values[1032] = 3;
                break;
            case 2:
                for (int group = 0; group < 6; group++) {
                    for (int j = 0; j < 64; j += 2)
                        values[64 * group + j] = 1L << ((1 << group) - 1);
                }
                Arrays.fill(values, 1024, 1033, 1);
                break;
            case 3:
                Arrays.fill(values, 200);
                break;
            default: // Empty row after a dense one.
        }
        return values;
    }

    @Test public void scansAcrossPagesAndCheckpointsMatchOwnedRows() throws Exception {
        File file = new File(tmp.getRoot(), "scan.aswf");
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 1033)) {
            for (int i = 0; i < 521; i++) writer.write(counts(i), 1000000 + i);
            writer.complete();
        }
        try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
            SpectrogramOverview.Block dense = new SpectrogramOverview.Block();
            SpectrogramOverview.Block sparse = new SpectrogramOverview.Block();
            int[] index = {37};
            reader.readRange(37, 519, row -> dense.add(index[0]++, row));
            index[0] = 37;
            reader.scanRange(37, 519, row -> {
                int i = index[0]++;
                if (i == 45) reader.readRange(520, 521, other -> assertArrayEquals(counts(520), other.counts));
                assertArrayEquals(counts(i), row.counts);
                if (row.nonzero != null) {
                    int k = 0;
                    for (int j = 0; j < row.counts.length; j++)
                        if (row.counts[j] != 0) assertEquals(j, row.nonzero[k++]);
                    assertEquals(k, row.size);
                }
                sparse.add(i, row);
            });
            assertEquals(519, index[0]);
            assertArrayEquals(dense.counts, sparse.counts);
            assertArrayEquals(dense.peaks, sparse.peaks, 0);
            assertEquals(dense.peakChannel, sparse.peakChannel);
            assertEquals(dense.peakRow, sparse.peakRow);
            assertEquals(dense.total, sparse.total);
            SpectrogramRangeExporter.Sum expected = new SpectrogramRangeExporter.Sum();
            reader.readRange(37, 519, r -> expected.add(r.counts, r.micros, r.millis, r.calibration, ""));
            SpectrogramRangeExporter.Sum actual = new SpectrogramRangeExporter.Sum();
            SpectrogramRangeExporter.sumAswf(reader, 37, 519, actual, new CancellationToken(), () -> {});
            assertArrayEquals(expected.counts, actual.counts);
            assertEquals(expected.micros, actual.micros);
            assertEquals(expected.total, actual.total);
        }
    }

    @Test public void stalePrefixAfterFailedCacheExtensionIsRejectedBeforeDelivery() throws Exception {
        File file = tmp.newFile();
        CRC32 crc = new CRC32();
        try (DataOutputStream out = new DataOutputStream(new CheckedOutputStream(new FileOutputStream(file), crc))) {
            out.writeUTF("test");
            out.writeLong(256);
            SpectrogramOverview.Block b = new SpectrogramOverview.Block();
            b.stop = 256;
            b.calibration = new double[]{0, 1};
            b.counts[255] = 0xffffffffL;
            b.peaks[0] = 42.5f;
            b.write(out);
            out.writeLong(crc.getValue());
        }
        CancellationToken token = new CancellationToken();
        assertFalse(SpectrogramOverview.cached(file, "test", 512, token, b -> fail("stale prefix")));
        assertTrue(SpectrogramOverview.cached(file, "test", 256, token, b -> {
            assertEquals(0xffffffffL, b.counts[255]);
            assertEquals(42.5f, b.peaks[0], 0);
        }));
        assertThrows(EOFException.class, () -> SpectrogramOverview.cached(file, "test", 256, token,
                b -> { throw new EOFException(); }));
        try (FileOutputStream stream = new FileOutputStream(file, true)) { stream.write(1); }
        assertFalse(SpectrogramOverview.cached(file, "test", 256, token, b -> fail("bad CRC")));
    }

    @Test public void frameMaximumKeepsLargestFiniteMagnitudeFromRequestedSlice() {
        float[] values = {-0f, Float.MIN_VALUE, -7.5f, -Float.MIN_VALUE, Float.NaN,
                Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 4.25f, -Float.MAX_VALUE};
        assertEquals(Float.MAX_VALUE, SpectrogramFrame.maximum(values, 0, values.length), 0f);
        assertEquals(0f, SpectrogramFrame.maximum(values, 0, 0), 0f);
        assertEquals(Float.MIN_VALUE, SpectrogramFrame.maximum(values, 1, 2), 0f);
        assertEquals(Float.MIN_VALUE, SpectrogramFrame.maximum(values, 3, 4), 0f);
        assertEquals(7.5f, SpectrogramFrame.maximum(values, 1, 5), 0f);
        assertEquals(7.5f, SpectrogramFrame.maximum(values, 2, 7), 0f);
        assertEquals(4.25f, SpectrogramFrame.maximum(values, 7, 8), 0f);
        assertEquals(0f, SpectrogramFrame.maximum(new float[]{Float.NaN,
                Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY}, 0, 3), 0f);
    }
}
