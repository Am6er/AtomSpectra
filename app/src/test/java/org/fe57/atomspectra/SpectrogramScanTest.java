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
}
