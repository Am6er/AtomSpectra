package org.fe57.atomspectra;

import org.junit.Test;
import java.util.Collections;
import org.fe57.atomspectra.SpectrogramEventFrame.Interval;
import org.fe57.atomspectra.SpectrogramEventFrame.Line;
import static org.junit.Assert.*;

public class SpectrogramOverviewTest {
    @Test public void mixedGroupsKeepTotalsAndPeakIdentityButCannotBecomeBackground() throws Exception {
        for (String mismatch : new String[]{"channels", "gain", "device"}) {
            SpectrogramOverview.Block next = new SpectrogramOverview.Block();
            next.add(0, row(100, 1, mismatch.equals("gain") ? 2 : 1));
            if (mismatch.equals("channels")) next.channels++;
            String device = mismatch.equals("device") ? "B" : "A";
            Line a = group(0, 5, 1, 1), b = new Line();
            b.merge(next, 10, device, false);
            assertFalse(mismatch, a.matches(b));
            a.merge(next, 10, device, false);
            assertTrue(mismatch, a.mixed);
            assertTrue(a.gap);
            assertEquals(150, a.counts);
            assertEquals(11, a.seconds, 0);
            assertEquals(10, a.row);
            assertEquals(11, a.stop);
            assertEquals(50, a.sums[0], 0);
            assertFalse(a.matches(b));
            assertFalse(b.matches(a));
            SpectrogramEventFrame f = new SpectrogramEventFrame(Collections.singletonList(a));
            assertNull(f.initialBackground());
            assertThrows(IllegalArgumentException.class, () -> new SpectrogramEventFrame.Reference(f, 0, 0));
        }
    }

    @Test public void peakHitRequiresExposureAndChoosesNearestBarInsideBothRanges() throws Exception {
        Line empty = group(0, 0, 0, 1);
        assertEquals(0, empty.mean(), 0);
        SpectrogramEventFrame frame = new SpectrogramEventFrame(java.util.Arrays.asList(
                empty, group(10, 5, 1, 1), group(20, 7, 1, 1), group(30, 10, 1, 1)));
        assertThrows(IllegalArgumentException.class, () -> new SpectrogramEventFrame.Reference(frame, 0, 0));
        SpectrogramEventFrame.RateAxis scale = SpectrogramEventFrame.RateAxis.fixed(6, 9);
        assertEquals(-1, frame.hit(0, 0, 1, scale, 0, 20));
        assertEquals(2, frame.hit(3, 0, 3, scale, 0, 20));
        assertEquals(3, frame.hit(3, 0, 3, frame.peakAxis, 0, 20));
        assertEquals(1, frame.hit(0, 0, 3, frame.peakAxis, 0, 20));
        assertEquals(-1, frame.hit(2, 0, 3, frame.peakAxis, 7.1, 9.9));
        assertSame(scale, scale.transform(1, .5, 1e100));
        assertSame(scale, scale.transform(0, .5, 0));
    }

    @Test public void firstTimedBlockSetsThePeakEvenAtZeroAndSeparatesTimeGaps() throws Exception {
        Line line = group(40, 4, 0, 1);
        SpectrogramOverview.Block empty = new SpectrogramOverview.Block();
        empty.add(0, row(0, 0, 1));
        line.merge(empty, 49, "A", false);
        assertEquals(40, line.row);
        SpectrogramOverview.Block timed = new SpectrogramOverview.Block();
        timed.add(0, row(0, 1, 1));
        line.merge(timed, 50, "A", false);
        assertEquals(50, line.row);
        assertEquals(0, line.mean(), 0);
        assertEquals(1, line.seconds, 0);
        Line continuous = new Line();
        timed.startTime = 100;
        timed.endTime = 1100;
        continuous.merge(timed, 1, "A", false);
        timed.startTime = 1100 + timed.startToleranceMillis;
        timed.endTime = timed.startTime + 1000;
        continuous.merge(timed, 2, "A", false);
        assertFalse(continuous.gap);
        timed.startTime = timed.endTime + timed.startToleranceMillis + 1;
        timed.endTime = timed.startTime + 1000;
        continuous.merge(timed, 3, "A", false);
        assertTrue(continuous.gap);
        continuous.counts = Long.MAX_VALUE;
        SpectrogramOverview.Block one = new SpectrogramOverview.Block();
        one.add(0, row(1, 1, 1));
        assertEquals("Count overflow", assertThrows(java.io.IOException.class,
                () -> continuous.merge(one, 4, "A", false)).getMessage());
        assertEquals(Long.MAX_VALUE, continuous.counts);
    }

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
        int max = SpectrogramUIViewState.MAX_SBIN;
        for (int needed = max - 4; needed <= max; needed++)
            assertEquals(needed, SpectrogramLevels.fitBin(needed, 1000000000L, 12000));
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

    @Test public void overviewRejectsOverflowInOneColumnAndAcrossIndependentColumns() throws Exception {
        for (boolean sameColumn : new boolean[]{true, false}) {
            SpectrogramOverview.Block block = new SpectrogramOverview.Block();
            block.add(0, row(5, 0, 1));
            assertEquals(0, block.mean(), 0);
            assertTrue(block.gap);
            assertFalse(block.compatible(new SpectrogramReader.Row(new long[]{1}, new double[]{0, 1},
                    1000000, Long.MIN_VALUE, 1, 1, Collections.emptyMap(), true)));
            // A persisted long sum can be near the limit even though each raw channel is u32.
            block.total = block.counts[0] = Long.MAX_VALUE - 1;
            block.add(1, row(1, 1, 1));
            assertEquals(Long.MAX_VALUE, block.total);
            assertEquals(Long.MAX_VALUE, block.counts[0]);
            SpectrogramReader.Row extra = new SpectrogramReader.Row(sameColumn ? new long[]{1, 0} : new long[]{0, 1},
                    new double[]{0, 1}, 1000000, Long.MIN_VALUE, 1, 2, Collections.emptyMap(), true);
            java.io.IOException error = assertThrows(java.io.IOException.class, () -> block.add(2, extra));
            assertEquals("ASWF overview overflow", error.getMessage());
            assertEquals(Long.MAX_VALUE, block.total);
            assertEquals(Long.MAX_VALUE, block.counts[0]);
        }
    }

    @Test public void overviewScaleLengthIsBoundedBeforeReadingTheCoefficients() throws Exception {
        SpectrogramOverview.Block block = new SpectrogramOverview.Block();
        block.add(0, row(17, 1, 2));
        block.calibration = new double[256];
        block.calibration[255] = 12.5;
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        try (java.io.DataOutputStream stream = new java.io.DataOutputStream(out)) { block.write(stream); }
        byte[] bytes = out.toByteArray();
        java.nio.ByteBuffer bins = java.nio.ByteBuffer.allocate(block.counts.length * 12);
        int lengthOffset = bytes.length - bins.capacity() - block.calibration.length * 8 - 4;
        for (int length : new int[]{256, -1, 257, Integer.MAX_VALUE}) {
            java.nio.ByteBuffer.wrap(bytes).putInt(lengthOffset, length);
            try (java.io.DataInputStream input = new java.io.DataInputStream(new java.io.ByteArrayInputStream(bytes))) {
                if (length == 256) {
                    SpectrogramOverview.Block copy = SpectrogramOverview.Block.read(input, bins);
                    assertArrayEquals(block.calibration, copy.calibration, 0);
                    assertEquals(17, copy.counts[0]);
                    assertEquals(17, copy.peaks[0], 0);
                    assertEquals(-1, input.read());
                } else {
                    java.io.IOException error = assertThrows(java.io.IOException.class,
                            () -> SpectrogramOverview.Block.read(input, bins));
                    assertEquals("Invalid overview scale", error.getMessage());
                    assertEquals(bytes.length - lengthOffset - 4, input.available());
                }
            }
        }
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

    @Test public void overviewReadRebuildsRequestedPrefixAndRejectsChangedRecording() throws Exception {
        java.io.File file = java.io.File.createTempFile("overview-read", ".aswf");
        try {
            assertTrue(file.delete());
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 2)) {
                writer.write(new long[]{10, 0}, 1000000);
                writer.write(new long[]{20, 0}, 1000000);
                writer.complete();
            }
            CancellationToken token = new CancellationToken();
            java.util.List<SpectrogramOverview.Block> rebuilt = new java.util.ArrayList<>();
            SpectrogramOverview.read(null, new SpectrogramArchive.Part(file, "detector", 2, 1), 1,
                    token, rebuilt::add);
            assertEquals(1, rebuilt.size());
            assertEquals(0, rebuilt.get(0).first);
            assertEquals(1, rebuilt.get(0).stop);
            assertEquals(10, rebuilt.get(0).counts[0]);
            assertEquals(10, rebuilt.get(0).total);

            java.util.List<SpectrogramOverview.Block> failed = new java.util.ArrayList<>();
            java.io.IOException error = assertThrows(java.io.IOException.class,
                    () -> SpectrogramOverview.read(null, new SpectrogramArchive.Part(file, "detector", 2, 3),
                            3, token, failed::add));
            assertEquals("Recording changed", error.getMessage());
            assertTrue(failed.isEmpty());
        } finally {
            if (file.exists()) assertTrue(file.delete());
        }
    }

    @Test public void damagedOverviewCacheIsRejectedThenRereadFromZero() throws Exception {
        String key = "overview/6/cache";
        java.io.File file = java.io.File.createTempFile("overview-cache-", ".summary");
        try {
            SpectrogramOverview.Block first = new SpectrogramOverview.Block();
            first.add(0, row(40, 1, 1));
            first.add(1, row(20, 1, 1));
            SpectrogramOverview.Block second = new SpectrogramOverview.Block();
            second.add(2, row(30, 1, 1));
            byte[] valid = cacheBytes(key, 3, first, second);
            CancellationToken token = new CancellationToken();
            java.util.List<SpectrogramOverview.Block> delivered = new java.util.ArrayList<>();

            writeBytes(file, valid);
            assertTrue(SpectrogramOverview.cached(file, key, 3, token, delivered::add));
            assertEquals(2, delivered.size());
            assertEquals(0, delivered.get(0).first);
            assertEquals(2, delivered.get(0).stop);
            assertEquals(60, delivered.get(0).counts[0]);
            assertEquals(60, delivered.get(0).total);
            assertEquals(40, delivered.get(0).max, 0);
            assertEquals(2, delivered.get(1).first);
            assertEquals(3, delivered.get(1).stop);
            assertEquals(30, delivered.get(1).counts[0]);

            byte[] badCrc = valid.clone();
            badCrc[badCrc.length - 1] ^= 1;
            writeBytes(file, badCrc);
            delivered.clear();
            assertFalse(SpectrogramOverview.cached(file, key, 3, token, delivered::add));
            assertTrue(delivered.isEmpty());

            java.io.ByteArrayOutputStream truncated = new java.io.ByteArrayOutputStream();
            try (java.io.DataOutputStream out = new java.io.DataOutputStream(truncated)) {
                out.writeUTF(key);
                out.writeLong(3);
                out.writeLong(0);
                out.writeLong(2);
            }
            writeBytes(file, checksummed(truncated.toByteArray()));
            assertFalse(SpectrogramOverview.cached(file, key, 3, token, delivered::add));
            assertTrue(delivered.isEmpty());

            writeBytes(file, valid);
            assertTrue(SpectrogramOverview.cached(file, key, 3, token, delivered::add));
            assertEquals(2, delivered.size());
            assertEquals(60, delivered.get(0).counts[0]);
            assertEquals(30, delivered.get(1).counts[0]);
        } finally {
            if (file.exists()) assertTrue(file.delete());
        }
    }

    @Test public void truncatedOverviewCacheAfterDeliveredBlockRefusesSilentRetry() throws Exception {
        String key = "overview/6/truncated";
        java.io.File file = java.io.File.createTempFile("overview-cache-", ".summary");
        try {
            SpectrogramOverview.Block first = new SpectrogramOverview.Block();
            first.add(0, row(40, 1, 1));
            first.add(1, row(20, 1, 1));
            SpectrogramOverview.Block second = new SpectrogramOverview.Block();
            second.add(2, row(30, 1, 1));
            java.io.ByteArrayOutputStream prefix = new java.io.ByteArrayOutputStream();
            try (java.io.DataOutputStream out = new java.io.DataOutputStream(prefix)) {
                out.writeUTF(key);
                out.writeLong(3);
                first.write(out);
            }
            writeBytes(file, checksummed(prefix.toByteArray()));
            CancellationToken token = new CancellationToken();
            java.util.List<SpectrogramOverview.Block> delivered = new java.util.ArrayList<>();

            assertThrows(java.io.EOFException.class,
                    () -> SpectrogramOverview.cached(file, key, 3, token, delivered::add));
            assertEquals(1, delivered.size());
            assertEquals(0, delivered.get(0).first);
            assertEquals(2, delivered.get(0).stop);
            assertEquals(60, delivered.get(0).counts[0]);

            writeBytes(file, cacheBytes(key, 3, first, second));
            java.util.List<SpectrogramOverview.Block> reread = new java.util.ArrayList<>();
            assertTrue(SpectrogramOverview.cached(file, key, 3, token, reread::add));
            assertEquals(2, reread.size());
            assertEquals(60, reread.get(0).counts[0]);
            assertEquals(30, reread.get(1).counts[0]);
        } finally {
            if (file.exists()) assertTrue(file.delete());
        }
    }

    private static byte[] cacheBytes(String key, long rows, SpectrogramOverview.Block... blocks) throws Exception {
        java.io.ByteArrayOutputStream body = new java.io.ByteArrayOutputStream();
        try (java.io.DataOutputStream out = new java.io.DataOutputStream(body)) {
            out.writeUTF(key);
            out.writeLong(rows);
            for (SpectrogramOverview.Block block : blocks) block.write(out);
        }
        return checksummed(body.toByteArray());
    }

    private static byte[] checksummed(byte[] body) throws Exception {
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(body);
        java.io.ByteArrayOutputStream file = new java.io.ByteArrayOutputStream();
        file.write(body, 0, body.length);
        try (java.io.DataOutputStream out = new java.io.DataOutputStream(file)) {
            out.writeLong(crc.getValue());
        }
        return file.toByteArray();
    }

    private static void writeBytes(java.io.File file, byte[] bytes) throws Exception {
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(file)) {
            out.write(bytes);
        }
    }

    @Test public void automaticLevelFitRoundsOnlyWhenReducedPageFitsBudget() {
        assertEquals(0, SpectrogramLevels.fitBin(0, 6600, 1_000_000));
        assertEquals(63, SpectrogramLevels.fitBin(63, 6600, 1_000_000));
        assertEquals(66, SpectrogramLevels.fitBin(64, 1, 9));
        assertEquals(66, SpectrogramLevels.fitBin(65, 6600, 900));
        assertEquals(68, SpectrogramLevels.fitBin(65, 6600, 899));
        assertEquals(68, SpectrogramLevels.fitBin(65, 6600, 686));
        assertEquals(66, SpectrogramLevels.fitBin(65, 6600, 685));
        assertEquals(66, SpectrogramLevels.fitBin(65, 6600, 300));
        assertEquals(65, SpectrogramLevels.fitBin(65, 6600, 299));
        assertEquals(72, SpectrogramLevels.fitBin(67, 1, 9));
        assertEquals(999_996, SpectrogramLevels.fitBin(999_995, 1, 9));
        assertEquals(999_997, SpectrogramLevels.fitBin(999_997, 1, 9));
    }
}
