package org.fe57.atomspectra;

import org.junit.Test;
import java.util.Collections;
import static org.junit.Assert.*;

public class SpectrogramOverviewTest {
    private static SpectrogramReader.Row row(long counts, long seconds, double gain) throws Exception {
        return new SpectrogramReader.Row(new long[]{counts, 0}, new double[]{0, gain}, seconds * 1000000,
                Long.MIN_VALUE, 1, 0, Collections.emptyMap(), true);
    }

    @Test public void exposureWeightedMeanAndPeakAreIndependent() throws Exception {
        SpectrogramOverview.Block block = new SpectrogramOverview.Block();
        block.add(0, row(10, 1, 1));
        block.add(1, row(90, 3, 1));
        block.add(2, row(1000, 0, 1));
        assertEquals(25, block.mean(), 0);
        assertEquals(30, block.max, 0);
        assertEquals(1, block.peakRow);
        assertTrue(block.gap);
        SpectrogramOverview.Block other = new SpectrogramOverview.Block();
        other.add(0, row(8, 2, 2));
        SpectrogramOverviewDialog.Line line = new SpectrogramOverviewDialog.Line();
        line.merge(block, 20);
        line.merge(other, 23);
        assertTrue(line.gap);
        assertEquals(21, line.row);
        assertEquals(18, line.mean(), 0);
        assertEquals(30, line.max, 0);
        assertEquals(30, line.peaks[0], 0);
    }

    @Test public void earlyPublicationWorksWithinBlockAndAfterResume() throws Exception {
        java.io.File file = java.io.File.createTempFile("early", ".aswf");
        assertTrue(file.delete());
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 2)) {
                writer.write(new long[]{1,2}, 1000000);
                writer.syncCheckpoint();
                assertEquals(1, writer.confirmedRowCount());
                writer.write(new long[]{3,4}, 1000000);
                try (aswf8.AswfReader snap = aswf8.AswfReader.openLive(file.getPath())) {
                    assertEquals(1, snap.confirmedRowCount());
                    assertEquals(2, snap.rowCount());
                }
                writer.complete();
            }
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.resume(file.getPath())) {
                for (int i = 2; i < 513; i++) {
                    writer.write(new long[]{i,0}, 1000000);
                    if (i % 5 == 0) writer.syncCheckpoint();
                }
                writer.complete();
            }
            try (aswf8.AswfReader snap = aswf8.AswfReader.open(file.getPath())) {
                assertEquals(513, snap.confirmedRowCount());
                snap.readAll(s -> assertEquals(s.index, s.sequence));
            }
        } finally { file.delete(); }
    }

    @Test public void gapDetectionDistinguishesEstimatedAndExplicitStarts() throws Exception {
        SpectrogramReader.Row estimated = new SpectrogramReader.Row(new long[]{1}, new double[]{0, 1},
                5000000, 160400000L, 1, 0, Collections.emptyMap(), true);
        assertFalse(estimated.gapAfter(11000));
        assertTrue(estimated.gapAfter(10000));
        byte[] start = java.nio.ByteBuffer.allocate(8).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                .putLong(110400000L).array();
        SpectrogramReader.Row known = new SpectrogramReader.Row(new long[]{1}, new double[]{0, 1},
                5000000, 160400000L, 1, 0, Collections.singletonMap(5, start), true);
        assertTrue(known.gapAfter(11000));
    }
}
