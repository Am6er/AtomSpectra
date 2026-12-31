package org.fe57.atomspectra;

import aswf.AswfWriter;
import aswf.Spectrum;
import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

import static org.junit.Assert.*;

public class SpectrogramRangeTest {
    @Test public void channelGroupingStepsClampCorruptValuesAndPreferSmallerOnTies() {
        int[] values = {1, 2, 3, 4, 5, 6, 8, 10};
        assertArrayEquals(values, SpectrogramUIViewState.cbinValues());
        for (int i = 0; i < values.length; i++) {
            int value = values[i];
            assertEquals(i > 0, SpectrogramUIViewState.canDecreaseCbin(value));
            assertEquals(i < values.length - 1, SpectrogramUIViewState.canIncreaseCbin(value));
            assertEquals(values[Math.max(0, i - 1)], SpectrogramUIViewState.previousCbin(value));
            assertEquals(values[Math.min(values.length - 1, i + 1)], SpectrogramUIViewState.nextCbin(value));
        }
        for (int value : new int[]{0, -1, Integer.MIN_VALUE, Integer.MIN_VALUE + 5}) {
            assertEquals("invalid persisted group " + value, 1, SpectrogramUIViewState.previousCbin(value));
            assertEquals(2, SpectrogramUIViewState.nextCbin(value));
            assertFalse(SpectrogramUIViewState.canDecreaseCbin(value));
        }
        assertEquals(10, SpectrogramUIViewState.nextCbin(Integer.MAX_VALUE));
        assertEquals(8, SpectrogramUIViewState.previousCbin(Integer.MAX_VALUE));
        assertEquals(8, SpectrogramUIViewState.nextCbin(7));
        assertEquals(6, SpectrogramUIViewState.previousCbin(9));
    }

    @Test public void comparisonUsesAllVisibleRowsAndChecksDetectorIdentity() throws Exception {
        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
        data.addWindowSegment(null, 8, 0, "A");
        for (int count : new int[]{10, 10, 40}) {
            data.addRow(new SpectrogramReader.Row(new long[]{count,0}, new double[]{0,1},
                    1000000, 10000000, 1, count, java.util.Collections.emptyMap(), true), true);
        }
        data.addWindowSegment(null, 8, 0, "B");
        data.addDelta(new long[]{100,0}, 1, 0, new double[]{0,1}, RowTelemetry.EMPTY);
        AtomSpectraSpectrogramData.Snapshot snapshot = data.takeSnapshot();
        assertEquals(20, snapshot.average(0,0,0,2).rates[0], 0);
        assertFalse(snapshot.comparable(snapshot.average(0,0,0,2), snapshot.average(1,0,1,0)));
        assertTrue(snapshot.comparable(snapshot.average(0,0,0,1), snapshot.average(0,2,0,2)));
    }

    @Test public void signedDifferenceUsesExposureAndDoesNotMutateSpectra() throws Exception {
        SpectrogramRangeExporter.Sum fg = new SpectrogramRangeExporter.Sum();
        SpectrogramRangeExporter.Sum bg = new SpectrogramRangeExporter.Sum();
        fg.add(new long[]{10, 4, 2}, 2000000, 0, new double[]{0, 1}, "A");
        bg.add(new long[]{10, 40, 10}, 10000000, 0, new double[]{0, 1}, "A");
        double[] a = SpectrogramEventAnalysis.rates(fg), b = SpectrogramEventAnalysis.rates(bg);
        assertArrayEquals(new double[]{4, -2, 0}, AtomSpectraSpectrogramPreviewView.subtract(a, b), 0);
        assertArrayEquals(new double[]{5, 2, 1}, a, 0);
        assertArrayEquals(new double[]{1, 4, 1}, b, 0);
    }

    @Test public void hidingOverflowPreservesNeighboursRawCountsAndCalibration() throws Exception {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean previous = state.hideLast;
        try {
            long[] row = new long[8192];
            row[8190] = 8;
            row[8191] = 1000000000;
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.addWindowSegment(null, 8, 0);
            data.addDelta(row, 2, 1, new double[]{1, 3}, RowTelemetry.EMPTY);
            data.addDelta(row, 2, 2, new double[]{1, 3}, RowTelemetry.EMPTY);
            AtomSpectraSpectrogramData.Snapshot snapshot = data.takeSnapshot();
            state.hideLast = true;
            assertEquals(4, snapshot.frame(1,1).segments.get(0).get(0)[1023], 0);
            assertEquals(4, snapshot.frame(4,2).segments.get(0).get(0)[255], 0);
            assertEquals(4, snapshot.average(0,0,0,1).rates[1023], 0);
            assertEquals(1 + 3 * 8191, snapshot.channelToEnergy(0,0,1023), 0);
            SpectrogramRangeExporter.Sum sum = new SpectrogramRangeExporter.Sum();
            sum.add(row, 2000000, 1, new double[]{1,3}, "A");
            assertEquals(4, SpectrogramSelectionPreview.rates(sum, true)[8190], 0);
            assertEquals(0, SpectrogramSelectionPreview.rates(sum, true)[8191], 0);
            assertEquals(4, SpectrogramSelectionPreview.rates(sum, false)[8190], 0);
            assertEquals(500000000, SpectrogramSelectionPreview.rates(sum, false)[8191], 0);
            assertEquals(1000000008, sum.total);
            state.hideLast = false;
            assertEquals(500000004, snapshot.frame(4,2).segments.get(0).get(0)[255], 8);
        } finally { state.hideLast = previous; }
    }

    @Test public void allBinsUseSameBoundaries() {
        for (int n : new int[]{5,1024,1033,8192,65536}) {
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.addWindowSegment(null, 8, 0);
            long[] counts = new long[n];
            counts[n-1] = 100;
            data.addDelta(counts, 2, 1, new double[]{1,3}, RowTelemetry.EMPTY);
            AtomSpectraSpectrogramData.Snapshot snapshot = data.takeSnapshot();
            int last = snapshot.channelCount()-1;
            assertEquals(Math.min(n,1024)-1, last);
            assertEquals(50, snapshot.averageSpectrum(0,0,0,0)[last], 0);
            assertEquals(1 + 3*(n-1), snapshot.channelToEnergy(0,0,last), 0);
            for (int i = 0; i <= last; i++)
                assertEquals(i, snapshot.binForChannel(0,0,snapshot.originalChannel(0,0,i)));
        }
    }

    @Test public void evictionsOffsetsZeroDurationsAndMapGaps() {
        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
        data.setLimit(3);
        data.addWindowSegment(null, 7, 35000);
        for (int i = 0; i < 13; i++)
            data.addDelta(new long[]{10}, 2, 1, new double[0], RowTelemetry.position(0,30));
        data.addWindowSegment(null, 8, 20);
        data.addDelta(new long[]{300}, 0, 2, new double[0], RowTelemetry.EMPTY);
        data.addDelta(new long[]{20}, 1, 3, new double[0], RowTelemetry.position(55,0));
        AtomSpectraSpectrogramData.Snapshot snap = data.takeSnapshot();
        assertEquals(10, snap.averageSpectrum(0,0,1,1)[0], 0);
        assertNull(snap.averageSpectrum(1,0,1,0));
        java.util.List<AtomSpectraSpectrogramData.SegmentExportRange> ranges =
                snap.resolveExportRanges(0, 0, 1, 1);
        assertEquals(2, ranges.size());
        assertEquals(35012, ranges.get(0).fileFromDelta);
        assertEquals(35012, ranges.get(0).fileToDelta);
        assertEquals(20, ranges.get(1).fileFromDelta);
        assertEquals(21, ranges.get(1).fileToDelta);
        assertEquals(2, data.getMapSnapshot().tracks.size());
    }
    @Test public void zeroDurationDoesNotChooseCalibrationAndChangedScaleIsNotSummed() {
        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
        data.addWindowSegment(null, 8, 0);
        data.addDelta(new long[]{10}, 0, 0, new double[0], RowTelemetry.EMPTY);
        data.addDelta(new long[]{15}, 3, 3000, new double[]{0, 1}, RowTelemetry.EMPTY);
        data.addDelta(new long[]{20}, 1, 4000, new double[]{0, 2}, RowTelemetry.EMPTY);
        AtomSpectraSpectrogramData.Snapshot snapshot = data.takeSnapshot();
        assertEquals(1, snapshot.average(0, 0, 0, 1).row);
        assertEquals(5, snapshot.averageSpectrum(0, 0, 0, 1)[0], 0);
        assertNull(snapshot.averageSpectrum(0, 0, 0, 2));
    }

    @Test public void liveWindowEvictsOnlyItsFirstRowAt35001() {
        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
        data.setLimit(35000);
        data.addWindowSegment(null, 8, 0);
        for (int i = 0; i < 35001; i++)
            data.addDelta(new long[]{i}, 1, i, new double[0], RowTelemetry.EMPTY);
        AtomSpectraSpectrogramData.Snapshot snapshot = data.takeSnapshot();
        assertEquals(1, snapshot.firstRow());
        assertEquals(35000, snapshot.rowCount());
        assertEquals(35001, snapshot.totalRows());
        java.util.List<AtomSpectraSpectrogramData.SegmentExportRange> ranges =
                snapshot.resolveExportRanges(0, 0, 0, 34999);
        assertEquals(1, ranges.size());
        assertEquals(1, ranges.get(0).fileFromDelta);
        assertEquals(35000, ranges.get(0).fileToDelta);
    }

    @Test public void liveEvictionInvalidatesOnlyTheSelectionItTouches() {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        state.clearSelection();
        assertFalse(state.applySelectionShifts(java.util.Collections.singletonList(1)));
        boolean wasVisible = state.backgroundVisible;
        state.backgroundVisible = true;
        try {
            AtomSpectraSpectrogramView.SelectionBound first = AtomSpectraSpectrogramView.SelectionBound.zeroIndex();
            AtomSpectraSpectrogramView.SelectionBound second = new AtomSpectraSpectrogramView.SelectionBound(1, 3);
            state.setSelection(second, second, first, first);
            state.selectRegion(false);
            state.selectRegion(true);
            assertTrue(state.applySelectionShifts(java.util.Arrays.asList(1, -1)));
            assertTrue(state.fgLost);
            assertFalse(state.bgLost);
            assertEquals(0, state.bgLeftBound.segmentIndex);
            assertEquals(3, state.bgLeftBound.rowIndex);
            assertFalse(state.applySelectionShifts(java.util.Collections.singletonList(3)));
            assertTrue(state.applySelectionShifts(java.util.Collections.singletonList(-1)));
            assertTrue(state.bgLost);
            state.selectRegion(false);
            assertFalse(state.fgLost);

            state.selectRegion(true);
            state.setSelection(first, first, second, second);
            assertTrue(state.applySelectionShifts(java.util.Collections.singletonList(1)));
            assertTrue(state.bgLost);
            assertTrue(state.fgSelected);
            assertFalse(state.fgLost);
            assertSame(second, state.fgLeftBound);
            assertSame(second, state.fgRightBound);

            // A reversed drag can put the oldest row under either right handle.
            state.selectRegion(true);
            state.setSelection(second, first, second, first);
            assertTrue(state.applySelectionShifts(java.util.Collections.singletonList(1)));
            assertTrue(state.bgLost && state.fgLost);
            assertFalse(state.bgSelected || state.fgSelected);
            for (int missing = 0; missing < 4; missing++) {
                state.selectRegion(true);
                state.selectRegion(false);
                state.setSelection(missing == 0 ? null : first, missing == 1 ? null : first,
                        missing == 2 ? null : first, missing == 3 ? null : first);
                assertFalse(state.applySelectionShifts(java.util.Arrays.asList(1, -1)));
                assertTrue(state.bgSelected && state.fgSelected);
                assertFalse(state.bgLost || state.fgLost);
                assertSame(first, missing == 0 ? state.fgLeftBound : state.bgLeftBound);
            }
        } finally {
            state.backgroundVisible = wasVisible;
            state.clearSelection();
        }
    }

    @Test public void findUsesTruncatedMillisecondBoundariesAcrossPartsAndSkipsEmptyOnes() throws Exception {
        File directory = Files.createTempDirectory("atomspectra-intervals-find-").toFile();
        try {
            SpectrogramArchive.Part partA = writeArchivePart(directory, "a.aswf",
                    timedRow(100_000_000L, 200_009_990L, 0),
                    timedRow(200_009_990L, 300_009_990L, 1));
            SpectrogramArchive.Part partB = writeArchivePart(directory, "b.aswf",
                    timedRow(300_010_000L, 400_009_990L, 0),
                    timedRow(400_009_990L, 500_000_000L, 1));
            SpectrogramArchive.Part partC = writeArchivePart(directory, "c.aswf",
                    timedRow(550_000_000L, 600_000_000L, 0));

            SpectrogramArchive archive = new SpectrogramArchive();
            // An empty catalog part must not be opened, so its placeholder path need not exist.
            archive.append(new SpectrogramArchive.Part(new File(directory, "empty.aswf"), "empty", 2, 0));
            archive.append(partA);
            archive.append(partB);
            archive.append(partC);

            // end 20,000.999 ms is stored as 20,000 ms, so equality excludes the first row.
            assertEquals(1L, SpectrogramIntervals.find(archive, 20_000L, true));
            assertEquals(2L, SpectrogramIntervals.find(archive, 30_000L, true));
            assertEquals(4L, SpectrogramIntervals.find(archive, 59_999L, true));
            assertEquals(-1L, SpectrogramIntervals.find(archive, 60_000L, true));

            // start 20,000.999 ms is stored as 20,000 ms: it is not before 20,000 ms,
            // but it is before 20,001 ms. Equal starts in the next part keep the previous row.
            assertEquals(0L, SpectrogramIntervals.find(archive, 20_000L, false));
            assertEquals(1L, SpectrogramIntervals.find(archive, 20_001L, false));
            assertEquals(1L, SpectrogramIntervals.find(archive, 30_001L, false));
            assertEquals(2L, SpectrogramIntervals.find(archive, 30_002L, false));
            assertEquals(2L, SpectrogramIntervals.find(archive, 40_000L, false));
            assertEquals(3L, SpectrogramIntervals.find(archive, 40_001L, false));
            assertEquals(4L, SpectrogramIntervals.find(archive, 60_000L, false));
            assertEquals(-1L, SpectrogramIntervals.find(archive, 0L, false));
        } finally {
            deleteTree(directory);
        }
    }

    @Test public void orderedTimesUsesRawTicksAtPartSeamsAndRequiresDeferredVerification() throws Exception {
        File directory = Files.createTempDirectory("atomspectra-intervals-order-").toFile();
        try {
            SpectrogramArchive.Part empty = syntheticPart(directory, "empty", 0);
            empty.bounds.orderedTimes = false;
            assertTrue(SpectrogramIntervals.hasOrderedTimes(archiveOf(empty)));

            File live = new File(directory, "deferred.aswf");
            try (AswfWriter.WriterSession writer = AswfWriter.createLive(live.getPath(), 2)) {
                writer.write(timedRow(100_000_000L, 200_000_000L, 0));
                writer.complete();
            }
            SpectrogramArchive.Part deferred = new SpectrogramArchive.Part(live, SpectrogramReader.version(live),
                    new CancellationToken(), ignored -> { }, null, true);
            assertTrue(deferred.deferred);
            assertNull(deferred.verified);
            assertFalse(SpectrogramIntervals.hasOrderedTimes(archiveOf(deferred)));
            deferred.verified = deferred.bounds;
            assertTrue(SpectrogramIntervals.hasOrderedTimes(archiveOf(deferred)));

            SpectrogramArchive.Part unordered = syntheticPart(directory, "unordered", 1);
            unordered.bounds.orderedTimes = false;
            assertFalse(SpectrogramIntervals.hasOrderedTimes(archiveOf(unordered)));

            SpectrogramArchive.Part inconsistent = syntheticPart(directory, "inconsistent", 1);
            inconsistent.bounds.inconsistent = true;
            assertFalse(SpectrogramIntervals.hasOrderedTimes(archiveOf(inconsistent)));

            long seam = 200_000_000L + 9_990L;
            SpectrogramArchive.Part left = syntheticPart(directory, "left", 1);
            setBounds(left, 100_000_000L, seam);
            SpectrogramArchive.Part touching = syntheticPart(directory, "touching", 1);
            setBounds(touching, seam, 300_000_000L);
            assertTrue(SpectrogramIntervals.hasOrderedTimes(archiveOf(left, touching)));

            SpectrogramArchive.Part overlapping = syntheticPart(directory, "overlapping", 1);
            setBounds(overlapping, seam - 1L, 300_000_000L);
            assertFalse(SpectrogramIntervals.hasOrderedTimes(archiveOf(left, overlapping)));

            SpectrogramArchive.Part unknownStart = syntheticPart(directory, "unknown-start", 1);
            setBounds(unknownStart, Long.MAX_VALUE, 300_000_000L);
            unknownStart.bounds.hasStart = false;
            SpectrogramArchive.Part afterUnknown = syntheticPart(directory, "after-unknown", 1);
            setBounds(afterUnknown, 299_999_999L, 400_000_000L);
            assertFalse(SpectrogramIntervals.hasOrderedTimes(archiveOf(left, unknownStart, afterUnknown)));
        } finally {
            deleteTree(directory);
        }
    }

    @Test public void formatUsesSecondsForShortIntervalsAndMinutesFromSixtySecondsExactly() {
        Locale locale = Locale.getDefault();
        TimeZone zone = TimeZone.getDefault();
        try {
            Locale.setDefault(Locale.US);
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
            long start = 1_704_164_645_000L; // 2024-01-02 03:04:05.000 UTC
            String dash = "\u2014";
            assertEquals(dash, SpectrogramIntervals.format(0L, 0L));
            assertEquals(dash, SpectrogramIntervals.format(0L, start));
            assertEquals(dash, SpectrogramIntervals.format(start, 0L));
            assertEquals("03:04:05 \u2013 03:05:04", SpectrogramIntervals.format(start, start + 59_999L));
            assertEquals("03:04:05 \u2013 03:04:06", SpectrogramIntervals.format(start + 999L, start + 1_000L));
            assertEquals("03:04 \u2013 03:06", SpectrogramIntervals.format(start, start + 119_999L));
            assertEquals("03:04 \u2013 03:05", SpectrogramIntervals.format(start, start + 60_000L));
        } finally {
            TimeZone.setDefault(zone);
            Locale.setDefault(locale);
        }
    }

    @Test public void orderedTimesPreservesKnownEndAcrossPartialBoundsAndGaps() throws Exception {
        File directory = Files.createTempDirectory("atomspectra-intervals-partial-").toFile();
        try {
            SpectrogramArchive.Part before = syntheticPart(directory, "before", 1);
            setBounds(before, 100_000_000L, 200_000_000L);

            SpectrogramArchive.Part startOnly = syntheticPart(directory, "start-only", 1);
            startOnly.bounds.hasStart = true;
            startOnly.bounds.start = 200_000_000L;
            assertTrue(SpectrogramIntervals.hasOrderedTimes(archiveOf(before, startOnly)));

            SpectrogramArchive.Part tooEarly = syntheticPart(directory, "too-early", 1);
            setBounds(tooEarly, 199_999_999L, 300_000_000L);
            assertFalse(SpectrogramIntervals.hasOrderedTimes(archiveOf(before, startOnly, tooEarly)));

            SpectrogramArchive.Part unknown = syntheticPart(directory, "unknown", 1);
            assertTrue(SpectrogramIntervals.hasOrderedTimes(archiveOf(unknown)));

            SpectrogramArchive.Part afterGap = syntheticPart(directory, "after-gap", 1);
            setBounds(afterGap, 500_000_000L, 600_000_000L);
            assertTrue(SpectrogramIntervals.hasOrderedTimes(archiveOf(before, unknown, afterGap)));

            SpectrogramArchive.Part touching = syntheticPart(directory, "touching", 1);
            setBounds(touching, 600_000_000L, 700_000_000L);
            assertTrue(SpectrogramIntervals.hasOrderedTimes(archiveOf(before, unknown, afterGap, touching)));

            SpectrogramArchive.Part overlapsGapEnd = syntheticPart(directory, "overlaps-gap-end", 1);
            setBounds(overlapsGapEnd, 599_999_999L, 700_000_000L);
            assertFalse(SpectrogramIntervals.hasOrderedTimes(
                    archiveOf(before, unknown, afterGap, overlapsGapEnd)));
        } finally {
            deleteTree(directory);
        }
    }

    @Test public void findResolvesDuplicateOverlappingAndPostGapRowsByStrictBoundaries() throws Exception {
        File directory = Files.createTempDirectory("atomspectra-intervals-ties-").toFile();
        try {
            SpectrogramArchive.Part ties = writeArchivePart(directory, "ties.aswf",
                    timedRow(100_000_000L, 120_000_000L, 0),
                    timedRow(100_000_000L, 120_000_000L, 1),
                    timedRow(110_000_000L, 130_000_000L, 2));
            SpectrogramArchive.Part afterGap = writeArchivePart(directory, "after-gap.aswf",
                    timedRow(500_000_000L, 600_000_000L, 0));
            SpectrogramArchive archive = archiveOf(ties, afterGap);
            assertTrue(SpectrogramIntervals.hasOrderedTimes(archive));

            assertEquals(0L, SpectrogramIntervals.find(archive, 11_000L, true));
            assertEquals(2L, SpectrogramIntervals.find(archive, 12_000L, true));
            assertEquals(3L, SpectrogramIntervals.find(archive, 13_000L, true));
            assertEquals(3L, SpectrogramIntervals.find(archive, 50_000L, true));
            assertEquals(-1L, SpectrogramIntervals.find(archive, 60_000L, true));

            assertEquals(-1L, SpectrogramIntervals.find(archive, 10_000L, false));
            assertEquals(1L, SpectrogramIntervals.find(archive, 11_000L, false));
            assertEquals(2L, SpectrogramIntervals.find(archive, 12_000L, false));
            assertEquals(2L, SpectrogramIntervals.find(archive, 13_000L, false));
            assertEquals(2L, SpectrogramIntervals.find(archive, 50_000L, false));
            assertEquals(3L, SpectrogramIntervals.find(archive, 50_001L, false));
            assertEquals(3L, SpectrogramIntervals.find(archive, 70_000L, false));
        } finally {
            deleteTree(directory);
        }
    }

    @Test public void findUsesKnownStartWithMissingEndAndRejectsUnknownRowTimestamps() throws Exception {
        File directory = Files.createTempDirectory("atomspectra-intervals-partial-row-").toFile();
        try {
            SpectrogramArchive partial = archiveOf(writeArchivePart(directory, "start-only.aswf",
                    rowWithExplicitStartOnly(100_000_000L, 0L)));
            IOException missingEnd = assertThrows(IOException.class,
                    () -> SpectrogramIntervals.find(partial, 10_000L, true));
            assertEquals("Missing timestamp", missingEnd.getMessage());
            assertEquals(0L, SpectrogramIntervals.find(partial, 10_001L, false));
            assertEquals(-1L, SpectrogramIntervals.find(partial, 10_000L, false));

            SpectrogramArchive unknown = archiveOf(writeArchivePart(directory, "untimed.aswf",
                    Spectrum.of(new long[]{1L, 2L}, 10_000L, 0L)));
            IOException missingForFirst = assertThrows(IOException.class,
                    () -> SpectrogramIntervals.find(unknown, 10_000L, true));
            assertEquals("Missing timestamp", missingForFirst.getMessage());
            IOException missingForLast = assertThrows(IOException.class,
                    () -> SpectrogramIntervals.find(unknown, 10_000L, false));
            assertEquals("Missing timestamp", missingForLast.getMessage());
        } finally {
            deleteTree(directory);
        }
    }

    private static Spectrum rowWithExplicitStartOnly(long startTicks, long sequence) {
        byte[] start = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(startTicks).array();
        Map<Integer, byte[]> fields = new HashMap<>();
        fields.put(5, start);
        return Spectrum.of(Long.MIN_VALUE, 10_000L, 1L, sequence, 0,
                new long[]{1L, 2L}, null, fields);
    }
    private static Spectrum timedRow(long startTicks, long endTicks, long sequence) {
        return Spectrum.of(endTicks, (endTicks - startTicks) / 10L, 1L, sequence, 0,
                new long[]{1L, 2L}, null, null);
    }

    private static SpectrogramArchive.Part writeArchivePart(File directory, String name, Spectrum... rows) throws IOException {
        File file = new File(directory, name);
        AswfWriter.write(file.getPath(), 2, Arrays.asList(rows));
        return new SpectrogramArchive.Part(file, SpectrogramReader.version(file), new CancellationToken());
    }

    private static SpectrogramArchive.Part syntheticPart(File directory, String name, long count) {
        return new SpectrogramArchive.Part(new File(directory, name + ".aswf"), name, 2, count);
    }

    private static SpectrogramArchive archiveOf(SpectrogramArchive.Part... parts) {
        SpectrogramArchive archive = new SpectrogramArchive();
        for (SpectrogramArchive.Part part : parts) archive.append(part);
        return archive;
    }

    private static void setBounds(SpectrogramArchive.Part part, long start, long end) {
        part.bounds.hasStart = true;
        part.bounds.start = start;
        part.bounds.hasEnd = true;
        part.bounds.end = end;
    }

    private static void deleteTree(File file) {
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteTree(child);
        if (!file.delete() && file.exists()) file.deleteOnExit();
    }
}
