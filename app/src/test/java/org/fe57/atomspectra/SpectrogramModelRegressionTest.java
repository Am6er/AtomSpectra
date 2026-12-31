package org.fe57.atomspectra;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.CheckedOutputStream;

import static org.junit.Assert.*;

public class SpectrogramModelRegressionTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();
    private final CancellationToken token = new CancellationToken();

    private static SpectrogramReader.Row row(long[] counts, double[] grid, long micros, int seq)
            throws IOException {
        return new SpectrogramReader.Row(counts, grid, micros, Long.MIN_VALUE, 1, seq,
                Collections.emptyMap(), true);
    }

    private static SpectrogramRangeExporter.Sum rangeSum(long[] counts, long micros, double[] calibration) throws Exception {
        SpectrogramRangeExporter.Sum sum = new SpectrogramRangeExporter.Sum();
        sum.add(counts, micros, 0, calibration, "A");
        return sum;
    }

    @Test public void mixedGridBlockFallsBackToOriginalRows() throws Exception {
        File file = new File(tmp.getRoot(), "mixed.aswf");
        try (aswf8.AswfWriter.WriterSession w = aswf8.AswfWriter.createLive(file.getPath(), 3)) {
            for (int i = 0; i < 16; i++) {
                double[] grid = {0, i == 5 ? 2 : 1};
                w.write(aswf8.Spectrum.of(Long.MIN_VALUE, 1000000, 1, i, 255,
                        new long[]{i, 1, 0}, grid, null));
            }
            w.complete();
        }
        SpectrogramArchive.Part part = new SpectrogramArchive.Part(file, 8, token, ignored -> {}, null, true);
        assertNull(SpectrogramBlockSums.create(part, 4, 0));
        assertNull(SpectrogramBlockSums.create(part, 16, 1 << 20));
        SpectrogramBlockSums blocks = SpectrogramBlockSums.create(part, 4, 1 << 20);
        assertNotNull(blocks);
        try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
            SpectrogramBins.Sink sink = (a,b,c,d,e,f,g,h,i,j,k,l,m,n) -> {};
            SpectrogramBins.scanLevels(reader, 0, 16, new int[]{4}, token,
                    new SpectrogramBins.Sink[]{sink}, true, blocks);
            long[] progress = {0, 0};
            SpectrogramBlockSums.Progress steps = new SpectrogramBlockSums.Progress() {
                public void advance(long n) { progress[1] += n; }
                public void run() { progress[0]++; }
            };
            SpectrogramRangeExporter.Sum sum = new SpectrogramRangeExporter.Sum();
            blocks.add(reader, 4, 5, sum, token, steps);
            assertArrayEquals(new long[]{4,1,0}, sum.counts);
            assertArrayEquals(new long[]{1,0}, progress);
            sum = new SpectrogramRangeExporter.Sum();
            blocks.add(reader, 8, 16, sum, token, steps);
            assertArrayEquals(new long[]{92,8,0}, sum.counts);
            assertArrayEquals(new long[]{1,8}, progress);
            assertThrows(SpectrogramRangeExporter.IncompatibleScale.class,
                    () -> blocks.add(reader, 0, 16, new SpectrogramRangeExporter.Sum(), token, () -> {}));
            assertTrue(blocks.current(part));
            part.count++;
            assertFalse(blocks.current(part));
        }
    }

    @Test public void overviewSplitsAtGridChangeAndCarriesGapAcrossBlocks() throws Exception {
        List<SpectrogramOverview.Block> result = new ArrayList<>();
        SpectrogramOverview.Builder builder = new SpectrogramOverview.Builder(8194, result::add);
        assertEquals(4, builder.stride);
        builder.gapBefore = true;
        for (int i = 0; i < 9; i++) {
            builder.add(new SpectrogramReader.Row(new long[]{i, 1}, new double[]{0, i == 2 ? 2 : 1},
                    1000000, (i + 1L) * 10000000, 1, i, Collections.emptyMap(), true));
        }
        builder.finish();
        builder.finish();
        assertEquals(5, result.size());
        assertEquals(0, result.get(0).first);
        assertEquals(2, result.get(0).stop);
        assertTrue(result.get(0).gap);
        assertEquals(2, result.get(1).first);
        assertEquals(3, result.get(1).stop);
        assertEquals(4, result.get(2).stop);
        assertEquals(8, result.get(3).stop);
        assertEquals(9, result.get(4).stop);
        assertEquals(6.5, result.get(3).mean(), 0); // (4+1 + 5+1 + 6+1 + 7+1) / 4
        assertEquals(7, result.get(3).peakRow);
    }

    @Test public void summaryRejectsWrongIdentityAndCancellationBeforeDelivery() throws Exception {
        File file = tmp.newFile();
        // Build a real serialized cache with a valid CRC and one block.
        List<SpectrogramOverview.Block> blocks = new ArrayList<>();
        SpectrogramOverview.Builder builder = new SpectrogramOverview.Builder(1, blocks::add);
        builder.add(row(new long[]{1,2}, new double[]{0,1}, 1000000, 0));
        builder.finish();
        CRC32 crc = new CRC32();
        try (DataOutputStream out = new DataOutputStream(new CheckedOutputStream(new FileOutputStream(file), crc))) {
            out.writeUTF("recording");
            out.writeLong(1);
            blocks.get(0).write(out);
            out.writeLong(crc.getValue());
        }
        assertFalse(SpectrogramOverview.cached(file, "other", 1, token, b -> fail()));
        assertFalse(SpectrogramOverview.cached(file, "recording", 2, token, b -> fail()));
        assertTrue(SpectrogramOverview.cached(file, "recording", 1, token, b -> {
            assertEquals(3, b.total);
            assertEquals(3, b.mean(), 0);
        }));
        token.cancel();
        assertThrows(InterruptedIOException.class,
                () -> SpectrogramOverview.cached(file, "recording", 1, token, b -> fail()));
    }

    @Test public void peakProjectionUsesMaximumOfEachRowAndHidesOverflow() {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean hide = state.hideLast;
        try {
            state.hideLast = true;
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.addWindowSegment(null, 8, 0);
            data.addDelta(new long[]{10, 0, 0, 1000}, 1, 1000, new double[]{0,1}, RowTelemetry.EMPTY);
            data.addDelta(new long[]{0, 20, 0, 4000}, 2, 2000, new double[]{0,1}, RowTelemetry.EMPTY);
            SpectrogramFrame peaks = new SpectrogramFrame(data.takeSnapshot(), 2, 2, SpectrogramProjection.PEAKS);
            assertArrayEquals(new float[]{10, 0}, peaks.segments.get(0).get(0), 0);
            assertEquals(2010, peaks.traces.get(0).get(0).peak, 0);
            state.hideLast = false;
            peaks = new SpectrogramFrame(data.takeSnapshot(), 2, 2, SpectrogramProjection.PEAKS);
            assertArrayEquals(new float[]{10, 2000}, peaks.segments.get(0).get(0), 0);
            assertEquals(2010, peaks.traces.get(0).get(0).peak, 0);
        } finally { state.hideLast = hide; }
    }

    @Test public void searchRejectsInvalidOptionsAndDoesNotBridgeLongOrUnsignedRows() throws Exception {
        assertThrows(IllegalArgumentException.class,
                () -> new SpectrogramEventSearch.Options(false, false, 1, false, 0, 1));
        assertThrows(IllegalArgumentException.class,
                () -> new SpectrogramEventSearch.Options(true, false, 3, false, 0, 1));
        assertThrows(IllegalArgumentException.class,
                () -> new SpectrogramEventSearch.Options(true, false, 0, false, 2, 1));
        SpectrogramEventSearch search = new SpectrogramEventSearch(
                new SpectrogramEventSearch.Options(false, true, 1, false, 0, 13));
        for (int i = 0; i < 14; i++) {
            long[] c = new long[128];
            c[40] = 100000L * (i + 1);
            search.accept(row(c, new double[]{0,1}, i == 7 ? -1L : 3600000000L, i));
        }
        assertTrue(search.testedGrowth);
        for (SpectrogramEventSearch.Hit hit : search.hits) assertTrue(hit.range.last < 7 || hit.range.first > 7);
    }

    @Test public void differenceProjectionRejectsChangedGridAndLeavesSourceIntact() throws Exception {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean hide = state.hideLast;
        try {
            state.hideLast = false;
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.addWindowSegment(null, 8, 0, "A");
            data.addDelta(new long[]{2,8,4}, 1, 1000, new double[]{0,1}, RowTelemetry.EMPTY);
            data.addDelta(new long[]{1,2,3}, 1, 2000, new double[]{0,2}, RowTelemetry.EMPTY);
            SpectrogramRangeExporter.Sum reference = new SpectrogramRangeExporter.Sum();
            reference.add(new long[]{5,2,1}, 1000000, 0, new double[]{0,1}, "A");
            SpectrogramFrame frame = new SpectrogramFrame(data.takeSnapshot(), 1, 1,
                    new SpectrogramProjection(1, reference, 0, 0));
            assertArrayEquals(new float[]{-3,6,3}, frame.segments.get(0).get(0), 0);
            for (float v : frame.segments.get(0).get(1)) assertTrue(Float.isNaN(v));
            assertArrayEquals(new float[]{2,8,4}, data.takeSnapshot().getSegments().get(0).getSpectrogram().get(0), 0);
            assertArrayEquals(new long[]{5,2,1}, reference.counts);
        } finally { state.hideLast = hide; }
    }

    @Test public void preBinnedPeaksPreserveRawPeakAndHideOnlyLastChannel() {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean hide = state.hideLast;
        try {
            state.hideLast = true;
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.addWindowSegment(null, 8, 0);
            data.addBin(4, new long[]{4,8,40}, 4, new double[]{0,1}, 1000, 5000,
                    RowTelemetry.EMPTY, Double.NaN, Double.NaN, false, 4,
                    new float[]{2,5,20}, 3, 25, 2);
            SpectrogramFrame frame = new SpectrogramFrame(data.takeSnapshot(), 1, 2, SpectrogramProjection.PEAKS);
            assertArrayEquals(new float[]{2,5,3}, frame.segments.get(0).get(0), 0);
            assertEquals(25, frame.traces.get(0).get(0).peak, 0);
            assertEquals(2, frame.traces.get(0).get(0).peakRow);
            data.addBin(4, new long[]{1,2,3}, 4, new double[]{0,1}, 5000, 9000,
                    RowTelemetry.EMPTY, Double.NaN, Double.NaN, false, 4,
                    new float[]{1,2,3}, 3, 5, 0);
            data.addBin(4, new long[]{0,0,0}, 0, new double[]{0,1}, 9000, 9000,
                    RowTelemetry.EMPTY, Double.NaN, Double.NaN, false, 1,
                    new float[]{0,0,0}, 0, 0, 0);
            AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
            SpectrogramFrame peaks = new SpectrogramFrame(page, 1, 4, SpectrogramProjection.PEAKS);
            assertArrayEquals(new float[]{1,2,3}, peaks.segments.get(0).get(1), 0);
            SpectrogramFrame grouped = new SpectrogramFrame(page, 2, 4, SpectrogramProjection.PEAKS);
            assertArrayEquals(new float[]{5,3}, grouped.segments.get(0).get(0), 0);
            assertArrayEquals(new float[]{2,3}, grouped.segments.get(0).get(1), 0);
            for (float value : grouped.segments.get(0).get(2)) assertTrue(Float.isNaN(value));
            assertEquals(5, grouped.max, 0);
            assertEquals(20, page.getSegments().get(0).chart.get(0).peaks[2], 0);
            state.hideLast = false;
            SpectrogramFrame unmasked = new SpectrogramFrame(page, 1, 4, SpectrogramProjection.PEAKS);
            assertArrayEquals(new float[]{2,5,20}, unmasked.segments.get(0).get(0), 0);
            assertEquals(20, unmasked.max, 0);
            assertArrayEquals(new float[]{2,5,3}, peaks.segments.get(0).get(0), 0);
        } finally { state.hideLast = hide; }
    }

    @Test public void bandAndClockRejectInvalidBoundsWithoutRoundingIntoAdjacentChannels() {
        long[] counts = {3, 7, 11, 13};
        assertTrue(Double.isNaN(new SpectrogramBand(false, 4, 8).rate(counts, 1, null)));
        assertTrue(Double.isNaN(new SpectrogramBand(false, 0, -1).rate(counts, 1, null)));
        assertEquals(7, new SpectrogramBand(false, .1, 1.9).rate(counts, 1, null), 0);
        assertEquals(0, new SpectrogramBand(false, 1.1, 1.9).rate(counts, 1, null), 0);
        SpectrogramBand energy = new SpectrogramBand(true, 1, 1);
        assertEquals(14, energy.rate(counts, 1, new double[]{1,-2,1}), 0);
        assertEquals(7, energy.rate(counts, 1, new double[]{0,1}), 0);
        assertTrue(Double.isNaN(energy.rate(counts, 1, new double[0])));
        assertThrows(IllegalArgumentException.class,
                () -> new SpectrogramEventSearch.Options(true, false, 0, false, -1, 0));
        assertThrows(IllegalArgumentException.class,
                () -> new SpectrogramEventSearch.Options(true, false, -1, false, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> SpectrogramEventFrame.RateAxis.fixed(0, Double.POSITIVE_INFINITY));
        long minute = SpectrogramTime.parse(1700000000000L, "12:30");
        assertEquals(123, SpectrogramTime.parse(minute, "12:30:00.123") - minute);
        assertEquals(1000, SpectrogramTime.parse(minute, "12:30:01") - minute);
        assertThrows(IllegalArgumentException.class, () -> SpectrogramTime.parse(minute, "12:30:00.1234"));
        assertThrows(IllegalArgumentException.class, () -> SpectrogramTime.parse(minute, "25:00"));
    }

    @Test public void unusableBlockSummariesFallBackWithoutLosingRows() throws Exception {
        File file = new File(tmp.getRoot(), "fallback.aswf");
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 3)) {
            for (int i = 0; i < 8; i++) writer.write(new long[]{i, 1, 0}, 1000000);
            writer.complete();
        }
        SpectrogramArchive.Part part = new SpectrogramArchive.Part(file, 8, token, ignored -> {}, null, true);
        for (boolean overflow : new boolean[]{false, true}) {
            SpectrogramBlockSums blocks = SpectrogramBlockSums.create(part, 4, 536);
            assertNotNull(blocks);
            if (overflow) {
                blocks.time(row(new long[]{0}, new double[]{0,1}, -1L, 0));
                blocks.time(row(new long[]{0}, new double[]{0,1}, 1, 1));
                blocks.group(8, new long[]{1}, new double[]{0,1}, false, "");
            } else {
                blocks.time(row(new long[]{1}, new double[]{0,1}, 1000000, 0));
                // A larger secondary grid can exceed the budget estimated from the primary grid.
                blocks.group(8, new long[100], new double[33], false, "");
            }
            try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
                SpectrogramRangeExporter.Sum sum = new SpectrogramRangeExporter.Sum();
                long[] progress = {0, 0};
                blocks.add(reader, 0, 8, sum, token, new SpectrogramBlockSums.Progress() {
                    public void advance(long n) { progress[1] += n; }
                    public void run() { progress[0]++; }
                });
                assertArrayEquals(new long[]{28,8,0}, sum.counts);
                assertEquals(8000000, sum.micros);
                assertArrayEquals(new long[]{8,0}, progress);
            }
        }
    }

    @Test public void cacheEvictionKeepsUnrelatedFilesAndRemovesOnlyOldestSummaries() throws Exception {
        File folder = tmp.newFolder();
        File original = new File(folder, "recording.aswf");
        File building = new File(folder, "build.tmp");
        File oldest = new File(folder, "old.summary");
        File middle = new File(folder, "middle.summary");
        File newest = new File(folder, "new.summary");
        long modified = 1700000000000L;
        for (File file : new File[]{original, building, oldest, middle, newest}) {
            java.nio.file.Files.write(file.toPath(), new byte[]{1, 2, 3});
            assertTrue(file.setLastModified(modified));
            modified += 10000;
        }
        java.lang.reflect.Method trim = SpectrogramOverview.class.getDeclaredMethod("trim", File.class, long.class);
        trim.setAccessible(true);
        trim.invoke(null, folder, 6L);
        assertFalse(oldest.exists());
        assertTrue(middle.exists());
        assertTrue(newest.exists());
        trim.invoke(null, folder, 3L);
        assertFalse(middle.exists());
        assertTrue(newest.exists());
        trim.invoke(null, folder, 0L);
        assertFalse(newest.exists());
        for (File file : new File[]{original, building})
            assertArrayEquals(new byte[]{1, 2, 3}, java.nio.file.Files.readAllBytes(file.toPath()));
    }

    @Test public void truncatedSummaryAllowsFallbackOnlyBeforeFirstDelivery() throws Exception {
        File file = tmp.newFile();
        assertFalse(SpectrogramOverview.cached(file, "test", 2, token, block -> fail()));
        List<SpectrogramOverview.Block> blocks = new ArrayList<>();
        SpectrogramOverview.Builder builder = new SpectrogramOverview.Builder(2, blocks::add);
        builder.add(row(new long[]{1,2}, new double[]{0,1}, 1000000, 0));
        builder.add(row(new long[]{3,4}, new double[]{0,2}, 1000000, 1));
        builder.finish();
        for (int complete = 0; complete <= 1; complete++) {
            CRC32 crc = new CRC32();
            try (DataOutputStream out = new DataOutputStream(new CheckedOutputStream(new FileOutputStream(file), crc))) {
                out.writeUTF("test");
                out.writeLong(2);
                if (complete == 1) blocks.get(0).write(out);
                out.writeLong(complete);
                out.writeLong(crc.getValue());
            }
            if (complete == 0) {
                assertFalse(SpectrogramOverview.cached(file, "test", 2, token, b -> fail()));
            } else {
                List<Long> delivered = new ArrayList<>();
                assertThrows(java.io.EOFException.class, () -> SpectrogramOverview.cached(
                        file, "test", 2, token, b -> delivered.add(b.first)));
                assertEquals(Collections.singletonList(0L), delivered);
            }
        }
    }

    @Test public void corruptLaterSummaryDoesNotRetryAlreadyDeliveredPrefix() throws Exception {
        File file = tmp.newFile();
        List<SpectrogramOverview.Block> blocks = new ArrayList<>();
        SpectrogramOverview.Builder builder = new SpectrogramOverview.Builder(2, blocks::add);
        builder.add(row(new long[]{1,2}, new double[]{0,1}, 1000000, 0));
        builder.add(row(new long[]{3,4}, new double[]{0,2}, 1000000, 1));
        builder.finish();
        for (long[] bad : new long[][]{{0, 2}, {1, 1}, {1, 3}}) {
            // Valid CRC, but an overlapping, empty or out-of-range block follows the prefix.
            blocks.get(1).first = bad[0];
            blocks.get(1).stop = bad[1];
            CRC32 crc = new CRC32();
            try (DataOutputStream out = new DataOutputStream(new CheckedOutputStream(new FileOutputStream(file), crc))) {
                out.writeUTF("test");
                out.writeLong(2);
                for (SpectrogramOverview.Block b : blocks) b.write(out);
                out.writeLong(crc.getValue());
            }
            List<Long> delivered = new ArrayList<>();
            IOException error = assertThrows(IOException.class, () -> SpectrogramOverview.cached(
                    file, "test", 2, token, b -> delivered.add(b.first)));
            assertEquals("Invalid overview", error.getMessage());
            assertEquals(Collections.singletonList(0L), delivered);
        }
    }

    @Test public void comparisonProjectionTransitionsPreserveRangesAndRestoreRollback() throws Exception {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        SpectrogramUIViewState.ColorSettings guard = state.new ColorSettings();
        try {
            state.projection = SpectrogramProjection.ORIGINAL;
            state.lastDifference = null;
            state.wantDifference = false;
            state.colorCeiling = 11;
            state.colorBarMinFraction = .2f;
            state.colorBarMaxFraction = .8f;
            state.colorFirst = 3;
            state.colorLast = 9;

            state.switchProjection(SpectrogramProjection.PEAKS);
            assertSame(SpectrogramProjection.PEAKS, state.projection);
            state.colorCeiling = 22;
            state.colorBarMinFraction = .3f;
            state.colorBarMaxFraction = .7f;
            state.colorFirst = 4;
            state.colorLast = 8;

            state.switchProjection(SpectrogramProjection.ORIGINAL);
            assertEquals(11, state.colorCeiling, 0);
            assertEquals(.2f, state.colorBarMinFraction, 0);
            assertEquals(.8f, state.colorBarMaxFraction, 0);
            assertEquals(3, state.colorFirst);
            assertEquals(9, state.colorLast);

            state.switchProjection(SpectrogramProjection.PEAKS);
            assertEquals(22, state.colorCeiling, 0);
            assertEquals(.3f, state.colorBarMinFraction, 0);
            assertEquals(.7f, state.colorBarMaxFraction, 0);
            assertEquals(4, state.colorFirst);
            assertEquals(8, state.colorLast);

            state.colorCeiling = 33;
            state.switchProjection(SpectrogramProjection.PEAKS);
            assertEquals(33, state.colorCeiling, 0);
            assertEquals(8, state.colorLast);

            SpectrogramProjection first = new SpectrogramProjection(1,
                    rangeSum(new long[]{1, 2, 3}, 1000000, new double[]{0, 1}), 10, 20);
            SpectrogramProjection second = new SpectrogramProjection(1,
                    rangeSum(new long[]{4, 5, 6}, 1000000, new double[]{0, 1}), 30, 40);

            state.switchProjection(first);
            assertSame(first, state.lastDifference);
            assertEquals(0, state.colorCeiling, 0);
            assertEquals(1f, state.colorBarMaxFraction, 0);

            state.colorCeiling = 44;
            state.colorBarMinFraction = .35f;
            state.colorBarMaxFraction = .65f;
            state.colorFirst = 12;
            state.colorLast = 24;
            state.switchProjection(second);
            assertSame(second, state.lastDifference);
            assertEquals(0, state.colorCeiling, 0);
            assertEquals(.35f, state.colorBarMinFraction, 0);
            assertEquals(1f, state.colorBarMaxFraction, 0);
            assertEquals(12, state.colorFirst);
            assertEquals(24, state.colorLast);

            state.colorCeiling = 55;
            state.colorBarMinFraction = .4f;
            state.colorBarMaxFraction = .6f;
            state.colorFirst = 15;
            state.colorLast = 25;
            state.switchProjection(SpectrogramProjection.ORIGINAL);
            assertEquals(11, state.colorCeiling, 0);
            assertEquals(.2f, state.colorBarMinFraction, 0);
            assertEquals(.8f, state.colorBarMaxFraction, 0);
            assertEquals(3, state.colorFirst);
            assertEquals(9, state.colorLast);

            state.switchProjection(second);
            assertSame(second, state.lastDifference);
            assertEquals(55, state.colorCeiling, 0);
            assertEquals(.4f, state.colorBarMinFraction, 0);
            assertEquals(.6f, state.colorBarMaxFraction, 0);
            assertEquals(15, state.colorFirst);
            assertEquals(25, state.colorLast);

            state.colorCeiling = 66;
            state.colorBarMinFraction = .45f;
            state.colorBarMaxFraction = .55f;
            state.colorFirst = 16;
            state.colorLast = 26;
            state.switchProjection(first);
            assertSame(first, state.lastDifference);
            assertEquals(0, state.colorCeiling, 0);
            assertEquals(.45f, state.colorBarMinFraction, 0);
            assertEquals(1f, state.colorBarMaxFraction, 0);
            assertEquals(16, state.colorFirst);
            assertEquals(26, state.colorLast);

            state.colorCeiling = 77;
            state.switchProjection(first);
            assertEquals(77, state.colorCeiling, 0);
            assertSame(first, state.lastDifference);

            state.wantDifference = true;
            state.backgroundVisible = false;
            state.bgSelected = false;
            state.bgLost = true;
            SpectrogramUIViewState.ColorSettings edit = state.new ColorSettings();
            state.backgroundVisible = true;
            state.bgSelected = true;
            state.bgLost = false;
            edit.restoreBackground();
            assertFalse(state.backgroundVisible);
            assertFalse(state.bgSelected);
            assertTrue(state.bgLost);

            state.projection = SpectrogramProjection.ORIGINAL;
            state.lastDifference = null;
            state.wantDifference = false;
            state.colorCeiling = 999;
            state.colorBarMinFraction = .9f;
            state.colorBarMaxFraction = .1f;
            state.colorFirst = 1;
            state.colorLast = 2;
            edit.restore();
            assertSame(first, state.projection);
            assertSame(first, state.lastDifference);
            assertTrue(state.wantDifference);
            assertEquals(77, state.colorCeiling, 0);
            assertEquals(.45f, state.colorBarMinFraction, 0);
            assertEquals(1f, state.colorBarMaxFraction, 0);
            assertEquals(16, state.colorFirst);
            assertEquals(26, state.colorLast);
            assertFalse(state.backgroundVisible);
            assertFalse(state.bgSelected);
            assertTrue(state.bgLost);
        } finally {
            guard.restore();
        }
    }

    @Test public void comparisonRatesAndBaselineHandleSinglePartialAndWideGrids() throws Exception {
        assertNull(SpectrogramSelectionPreview.rates(null, false));
        assertNull(SpectrogramSelectionPreview.rates(null, true));

        SpectrogramRangeExporter.Sum single = rangeSum(new long[]{6}, 2000000, new double[]{0, 1});
        assertArrayEquals(new double[]{3}, SpectrogramSelectionPreview.rates(single, false), 0);
        assertArrayEquals(new double[]{3}, SpectrogramSelectionPreview.rates(single, true), 0);

        SpectrogramRangeExporter.Sum partial = rangeSum(new long[]{2, 4, 6}, 2000000, new double[]{0, 1});
        assertArrayEquals(new double[]{1, 2, 3}, SpectrogramSelectionPreview.rates(partial, false), 0);
        assertArrayEquals(new double[]{1, 2, 0}, SpectrogramSelectionPreview.rates(partial, true), 0);

        int channelCount = AtomSpectraSpectrogramData.CHANNEL_COUNT;
        long[] wide = new long[channelCount + 2];
        long total = 0;
        for (int i = 0; i < wide.length; i++) {
            wide[i] = i + 1;
            total += wide[i];
        }
        SpectrogramRangeExporter.Sum wideSum = rangeSum(wide, 2000000, new double[]{0, 1});
        double[] full = SpectrogramSelectionPreview.rates(wideSum, false);
        double[] hidden = SpectrogramSelectionPreview.rates(wideSum, true);
        assertEquals(wide.length, full.length);
        assertEquals(wide.length, hidden.length);
        for (int i = 0; i < wide.length - 1; i++) {
            assertEquals(wide[i] / 2.0, full[i], 0);
            assertEquals(full[i], hidden[i], 0);
        }
        assertEquals(0, hidden[wide.length - 1], 0);
        double fullRate = 0, hiddenRate = 0;
        for (double value : full) fullRate += value;
        for (double value : hidden) hiddenRate += value;
        assertEquals(total / 2.0, fullRate, 0);
        assertEquals((total - wide[wide.length - 1]) / 2.0, hiddenRate, 0);

        SpectrogramProjection projection = new SpectrogramProjection(1,
                rangeSum(new long[]{1, 2, 3, 4, 5}, 1000000, new double[]{0, 1}), 0, 0);
        assertArrayEquals(new float[]{3, 7, 5}, projection.baseline(2, false), 0);
        assertArrayEquals(new float[]{3, 7, 0}, projection.baseline(2, true), 0);
        assertArrayEquals(new float[]{15}, projection.baseline(10, false), 0);
        assertArrayEquals(new float[]{10}, projection.baseline(10, true), 0);
    }

    @Test public void comparisonRecoversAfterBackgroundDisappearsOrReturnsOnMatchingGrid() throws Exception {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean hide = state.hideLast;
        try {
            state.hideLast = false;
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.addWindowSegment(null, 8, 0, "A");
            data.addDelta(new long[]{2, 8, 4}, 1, 1000, new double[]{0, 1}, RowTelemetry.EMPTY);
            data.addDelta(new long[]{1, 2, 3}, 1, 2000, new double[]{0, 2}, RowTelemetry.EMPTY);
            data.addDelta(new long[]{4, 5, 6}, 1, 3000, new double[]{0, 1}, RowTelemetry.EMPTY);
            AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();

            SpectrogramRangeExporter.Sum matching = rangeSum(new long[]{5, 2, 1}, 1000000, new double[]{0, 1});
            SpectrogramRangeExporter.Sum wrongGrid = rangeSum(new long[]{7, 7, 7}, 1000000, new double[]{0, 3});
            SpectrogramRangeExporter.Sum shorter = rangeSum(new long[]{3, 3}, 1000000, new double[]{0, 1});
            assertTrue(SpectrogramEventAnalysis.compatible(matching,
                    rangeSum(new long[]{9, 9, 9}, 2000000, new double[]{0, 1})));
            assertFalse(SpectrogramEventAnalysis.compatible(matching, wrongGrid));
            assertFalse(SpectrogramEventAnalysis.compatible(matching, shorter));

            SpectrogramFrame noBackground = new SpectrogramFrame(page, 1, 1, SpectrogramProjection.ORIGINAL);
            assertFalse(noBackground.projection.difference());
            assertArrayEquals(new float[]{2, 8, 4}, noBackground.segments.get(0).get(0), 0);
            assertArrayEquals(new float[]{1, 2, 3}, noBackground.segments.get(0).get(1), 0);
            assertArrayEquals(new float[]{4, 5, 6}, noBackground.segments.get(0).get(2), 0);

            SpectrogramFrame wrong = new SpectrogramFrame(page, 1, 1,
                    new SpectrogramProjection(1, wrongGrid, 0, 0));
            for (int i = 0; i < 3; i++)
                for (float value : wrong.segments.get(0).get(i)) assertTrue(Float.isNaN(value));

            SpectrogramFrame returned = new SpectrogramFrame(page, 1, 1,
                    new SpectrogramProjection(1, matching, 0, 0));
            assertArrayEquals(new float[]{-3, 6, 3}, returned.segments.get(0).get(0), 0);
            for (float value : returned.segments.get(0).get(1)) assertTrue(Float.isNaN(value));
            assertArrayEquals(new float[]{-1, 3, 5}, returned.segments.get(0).get(2), 0);

            for (int i = 0; i < 3; i++)
                for (float value : wrong.segments.get(0).get(i)) assertTrue(Float.isNaN(value));
            SpectrogramFrame disappeared = new SpectrogramFrame(page, 1, 1, SpectrogramProjection.ORIGINAL);
            assertArrayEquals(new float[]{2, 8, 4}, disappeared.segments.get(0).get(0), 0);
            assertArrayEquals(new float[]{1, 2, 3}, disappeared.segments.get(0).get(1), 0);
            assertArrayEquals(new float[]{4, 5, 6}, disappeared.segments.get(0).get(2), 0);
            assertArrayEquals(new long[]{5, 2, 1}, matching.counts);
            assertArrayEquals(new long[]{7, 7, 7}, wrongGrid.counts);
            assertArrayEquals(new float[]{2, 8, 4}, page.getSegments().get(0).getSpectrogram().get(0), 0);
        } finally { state.hideLast = hide; }
    }
}
