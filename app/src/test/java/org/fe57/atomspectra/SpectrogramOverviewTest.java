package org.fe57.atomspectra;

import org.junit.Test;
import java.util.Collections;
import org.fe57.atomspectra.SpectrogramEventFrame.Interval;
import org.fe57.atomspectra.SpectrogramEventFrame.Line;
import static org.junit.Assert.*;

public class SpectrogramOverviewTest {
    @Test public void gapAtBlockBoundaryBelongsToFollowingBlock() throws Exception {
        java.util.List<SpectrogramOverview.Block> blocks = new java.util.ArrayList<>();
        SpectrogramOverview.Builder builder = new SpectrogramOverview.Builder(3, blocks::add);
        for (int t : new int[]{1, 4, 5})
            builder.add(new SpectrogramReader.Row(new long[]{1}, null, 1000000, t * 10000000L,
                    1, t, Collections.emptyMap(), true));
        builder.finish();
        assertFalse(blocks.get(0).gap);
        assertTrue(blocks.get(1).gap);
        assertFalse(blocks.get(2).gap);
    }

    @Test public void automaticOverviewRespectsTheLevelBudget() {
        assertEquals(966, SpectrogramLevels.fitBin(963, 263699, 3276));
        assertEquals(964, SpectrogramLevels.fitBin(963, 263699, 2000));
        assertEquals(963, SpectrogramLevels.fitBin(963, 263699, 600));
        assertEquals(17, SpectrogramLevels.fitBin(17, 1000, 3276));
    }

    @Test public void focusSurvivesZoomAndBoundsClampToRecording() {
        SpectrogramViewport view = new SpectrogramViewport(263699, 8192);
        double focus = view.time.at(.72);
        view.time.scale(3.2, .72);
        assertEquals(focus, view.time.at(.72), .00001);
        view.time.set(Double.MAX_VALUE, view.time.span);
        assertEquals(263699, view.time.stop());
        view.time.set(-300, 1);
        assertEquals(0, view.time.first());
        assertEquals(8, view.time.stop());
        view.channels.scale(4, .5);
        assertEquals(3072, view.channels.first());
        assertEquals(5120, view.channels.stop());
        view.time.reset();
        assertEquals(263699, view.time.stop());
        assertEquals(3072, view.channels.first());
    }

    @Test public void manualRateLimitsStayExactAndIndependent() {
        SpectrogramEventFrame.RateAxis axis = SpectrogramEventFrame.RateAxis.fixed(210, 230);
        SpectrogramEventFrame.RateAxis zoom = axis.transform(2, .25, 0);
        assertEquals(215, zoom.value(.25), .0001);
        assertEquals(222.5, zoom.high, .0001);
        assertEquals(0, zoom.transform(1, 0, -100).low, 0);
        assertEquals(230, axis.high, 0);
        assertThrows(IllegalArgumentException.class, () -> SpectrogramEventFrame.RateAxis.fixed(13, 13));
        assertThrows(IllegalArgumentException.class, () -> SpectrogramEventFrame.RateAxis.fixed(-1, 2));
        assertThrows(IllegalArgumentException.class, () -> SpectrogramEventFrame.RateAxis.fixed(2, Double.NaN));
    }

    private Line group(int start, int count, int seconds, int gain) throws Exception {
        SpectrogramOverview.Block block = new SpectrogramOverview.Block();
        for (int i = 0; i < 10; i++) block.add(i, row(count, seconds, gain));
        Line line = new Line();
        line.merge(block, start, "A", false);
        return line;
    }

    @Test public void differentBlockSizesUseOriginalRowCoordinates() throws Exception {
        Line a = group(500, 60, 1, 1), b = group(501, 70, 1, 1);
        a.stop = b.first;
        SpectrogramEventFrame f = new SpectrogramEventFrame(java.util.Arrays.asList(a, b));
        assertEquals(0, f.rasterEdge(500, 110));
        assertEquals(10, f.rasterEdge(501, 110));
        assertEquals(110, f.rasterEdge(511, 110));
        assertEquals(1, f.index(501));
    }

    @Test public void signedChangesWeightExposureAndRejectIncompatibleData() throws Exception {
        SpectrogramEventFrame f = new SpectrogramEventFrame(java.util.Arrays.asList(
                group(0, 10, 1, 1), group(10, 90, 3, 1), group(20, 10, 0, 1), group(30, 8, 1, 2)));
        SpectrogramEventFrame.Reference ref = new SpectrogramEventFrame.Reference(f, 0, 1);
        assertEquals(25, ref.rate[0], 0);
        assertEquals(-15, f.value(0, 0, ref), 0);
        assertEquals(5, f.value(1, 0, ref), 0);
        assertEquals(30, f.value(1, 0, null), 0);
        assertTrue(Double.isNaN(f.value(2, 0, ref)));
        assertTrue(Double.isNaN(f.value(3, 0, ref)));
        try { new SpectrogramEventFrame.Reference(f, 0, 3); fail(); }
        catch (IllegalArgumentException expected) { }
    }

    @Test public void meanAndPeakHaveIndependentInvertibleScales() throws Exception {
        Line a = group(0, 218, 1, 1), b = group(10, 222, 1, 1);
        b.max = 534.39;
        Line invalid = group(20, 0, 0, 1);
        SpectrogramEventFrame f = new SpectrogramEventFrame(java.util.Arrays.asList(a, b, invalid));
        assertTrue(f.meanAxis.low > 210);
        assertTrue(f.meanAxis.fraction(222) - f.meanAxis.fraction(218) > .7);
        assertTrue(f.peakAxis.high >= b.max);
        assertEquals(534.39, f.peakAxis.value(f.peakAxis.fraction(534.39)), .0001);
        assertEquals(1, f.hit(0, 0, 1, f.peakAxis, f.peakAxis.value(.9), f.peakAxis.high));
        SpectrogramEventFrame zoom = new SpectrogramEventFrame(Collections.singletonList(a));
        assertTrue(zoom.peakAxis.high < f.peakAxis.high);
        assertTrue(zoom.meanAxis.low < 218 && zoom.meanAxis.high > 218);
        SpectrogramEventFrame empty = new SpectrogramEventFrame(Collections.singletonList(invalid));
        assertEquals(0, empty.meanAxis.low, 0);
        assertTrue(empty.peakAxis.high > 0);
        SpectrogramEventFrame.RateAxis fine = new SpectrogramEventFrame.RateAxis(.002, .0021);
        assertNotEquals(fine.left, fine.right);
        assertEquals(.00205, fine.value(fine.fraction(.00205)), 1.e-10);
    }

    @Test public void peakHitAndHandleDragKeepExactOppositeEndpoint() throws Exception {
        SpectrogramEventFrame f = new SpectrogramEventFrame(java.util.Arrays.asList(
                group(40, 10, 1, 1), group(50, 90, 1, 1), group(60, 10, 1, 1)));
        assertEquals(1, f.hit(0, 0, 1, f.peakAxis, 80, 90));
        assertEquals(0, f.hit(0, 0, 1, f.peakAxis, 5, 12));
        assertEquals(-1, f.hit(2, 2, 2, f.peakAxis, 80, 90));
        assertEquals(0, f.hit(1, 0, 1, SpectrogramEventFrame.RateAxis.fixed(0, 20), 8, 12));
        Interval peak = new Interval(55, 55, 123, 123);
        assertSame(peak, f.drag(1, 1, peak, -1));
        assertSame(peak, f.drag(1, 1, peak, 1));
        assertEquals(55, f.drag(0, 1, peak, -1).last);
        assertEquals(55, f.drag(1, 2, peak, 1).first);
        assertEquals(123, f.drag(0, 1, peak, -1).end);
        assertEquals(40, f.interval(2, 0).first);
        assertEquals(69, f.interval(2, 0).last);
        assertEquals(30, f.interval(2, 0).size());
        assertEquals(0, f.index(49));
        assertEquals(1, f.index(50));
    }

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
        SpectrogramEventFrame.Line line = new SpectrogramEventFrame.Line();
        line.merge(block, 20, "test", false);
        line.merge(other, 23, "test", false);
        assertTrue(line.mixed);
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

    @Test public void overviewKeepsExactTailGroupPeaksWithOverflowHidden() throws Exception {
        SpectrogramOverview.Block block = new SpectrogramOverview.Block();
        long[] row = new long[8192];
        row[8190] = 4;
        row[8191] = 5000;
        block.add(0, new SpectrogramReader.Row(row, new double[]{0,1}, 1000000, 10000000,
                1, 0, Collections.emptyMap(), true));
        row[8190] = 7;
        row[8191] = 0;
        block.add(1, new SpectrogramReader.Row(row, new double[]{0,1}, 1000000, 20000000,
                1, 1, Collections.emptyMap(), true));
        Line masked = new Line(), full = new Line();
        masked.merge(block, 0, "test", true);
        full.merge(block, 0, "test", false);
        assertEquals(11, masked.sums[255], 0);
        assertEquals(7, masked.peaks[255], 0);
        assertEquals(5011, full.sums[255], 0);
        assertEquals(5004, full.peaks[255], 0);
        assertEquals(full.mean(), masked.mean(), 0);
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
