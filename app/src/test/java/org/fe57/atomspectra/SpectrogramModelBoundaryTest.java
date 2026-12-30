package org.fe57.atomspectra;

import aswf.AswfWriter;
import org.junit.Test;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.*;

public class SpectrogramModelBoundaryTest {
    @Test public void negativeLimitIsRejectedWithoutChangingTheCurrentWindow() {
        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
        data.setLimit(1);
        data.addWindowSegment(null, 8, 41, "A");
        double[] grid = {0, 1};
        data.addDelta(new long[]{10, 4}, 2, 2000, grid, RowTelemetry.EMPTY);
        assertThrows(IllegalArgumentException.class, () -> data.setLimit(-1));
        assertArrayEquals(new double[]{5, 2}, data.takeSnapshot().averageSpectrum(0, 0, 0, 0), 0);

        data.addDelta(new long[]{7, 9}, 1, 3000, grid, RowTelemetry.EMPTY);
        AtomSpectraSpectrogramData.Snapshot after = data.takeSnapshot();
        assertEquals(1, data.rowCount());
        assertEquals(1, after.firstRow());
        assertEquals(42, after.resolveExportRanges(0, 0, 0, 0).get(0).fileFromDelta);
        assertArrayEquals(new double[]{7, 9}, after.averageSpectrum(0, 0, 0, 0), 0);
    }

    @Test public void invalidSelectionsHaveNeitherAveragesNorFileRanges() {
        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
        AtomSpectraSpectrogramData.Snapshot empty = data.takeSnapshot();
        assertEquals("", empty.firstSuffix());
        assertNull(empty.averageSpectrum(0, 0, 0, 0));
        assertTrue(empty.resolveExportRanges(0, 0, 0, 0).isEmpty());

        data.addWindowSegment(null, 8, 41, "A");
        data.addDelta(new long[]{10, 4}, 2, 2000, new double[]{0, 1}, RowTelemetry.EMPTY);
        AtomSpectraSpectrogramData.Snapshot one = data.takeSnapshot();
        for (int[] b : new int[][]{{-2, 0, -1, 0}, {2, 0, 1, 0}, {0, 2, 0, 1}, {0, -2, 0, -1}}) {
            assertNull(one.averageSpectrum(b[0], b[1], b[2], b[3]));
            assertTrue(one.resolveExportRanges(b[0], b[1], b[2], b[3]).isEmpty());
        }
        assertArrayEquals(new double[]{5, 2}, one.averageSpectrum(0, 8, 0, -1), 0);
        assertEquals(41, one.resolveExportRanges(0, 8, 0, -1).get(0).fileFromDelta);
    }

    @Test public void emptyPartsContributeNoExposureAndEvictionShiftsSelectionOnlyOnce() {
        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
        data.setLimit(2);
        double[] grid = {0, 1};
        data.addWindowSegment(null, 8, 41, "A");
        data.addDelta(new long[]{10, 4}, 2, 2000, grid, RowTelemetry.EMPTY);
        data.addWindowSegment(null, 8, 0, "A");
        data.addWindowSegment(null, 8, 12, "A");
        data.addDelta(new long[]{2, 5}, 1, 5000, grid, RowTelemetry.EMPTY);
        AtomSpectraSpectrogramData.Snapshot before = data.takeSnapshot();
        assertArrayEquals(new double[]{4, 3}, before.averageSpectrum(2, 0, 0, 0), 0);
        assertEquals(2, before.resolveExportRanges(2, 0, 0, 0).size());
        assertEquals(12, before.resolveExportRanges(2, 0, 0, 0).get(1).fileFromDelta);

        data.addDelta(new long[]{7, 8}, 1, 6000, grid, RowTelemetry.EMPTY);
        data.addDelta(new long[]{9, 6}, 1, 7000, grid, RowTelemetry.EMPTY);
        AtomSpectraSpectrogramData.Snapshot after = data.takeSnapshot();
        int drop = AtomSpectraSpectrogramData.SHIFT_SEGMENT_DROPPED;
        assertEquals(Arrays.asList(1, drop, drop, 1), after.getSelectionShifts());
        assertTrue(data.takeSnapshot().getSelectionShifts().isEmpty());
        assertEquals(2, after.firstRow());
        assertEquals(1, after.getSegments().size());
        assertArrayEquals(new double[]{8, 7}, after.averageSpectrum(0, 0, 0, 1), 0);
        assertEquals(13, after.resolveExportRanges(0, 1, 0, 0).get(0).fileFromDelta);
        assertEquals(14, after.resolveExportRanges(0, 1, 0, 0).get(0).fileToDelta);
        assertArrayEquals(new double[]{4, 3}, before.averageSpectrum(0, 0, 2, 0), 0);
    }

    @Test public void reusingRawRowsClearsOnlyTheLeadingGapOnTheNewPage() {
        AtomSpectraSpectrogramData source = new AtomSpectraSpectrogramData();
        source.addWindowSegment(null, 8, 0);
        for (int i = 0; i < 3; i++)
            source.addBin(1, new long[]{i + 1, 5}, 1, new double[]{0, 1}, 3000L * i,
                    3000L * i + 1000, RowTelemetry.EMPTY, 1, 2, i != 0, 1, null, 0, 0, 0);
        AtomSpectraSpectrogramData copy = new AtomSpectraSpectrogramData();
        copy.addWindowSegment(null, 8, 1);
        copy.appendBins(source, 1, 2);
        copy.appendBins(source, 2, 3);
        AtomSpectraSpectrogramData.Snapshot page = copy.takeSnapshot();
        AtomSpectraSpectrogramData.SegmentData segment = page.getSegments().get(0);
        assertFalse(segment.chart.get(0).gap);
        assertTrue(segment.chart.get(1).gap);
        assertTrue(source.takeSnapshot().getSegments().get(0).chart.get(1).gap);
        assertEquals(3000, segment.boundaryTime(0, true));
        assertEquals(7000, segment.boundaryTime(1, false));
        assertArrayEquals(new double[]{2.5, 5}, page.averageSpectrum(0, 0, 0, 1), 0);
        assertEquals(1, page.resolveExportRanges(0, 0, 0, 1).get(0).fileFromDelta);
    }

    @Test public void initialReferenceSkipsUnusableLinesAndStopsAtFirstGridChange() {
        SpectrogramEventFrame.Line[] lines = new SpectrogramEventFrame.Line[51];
        for (int i = 0; i < lines.length; i++) {
            SpectrogramEventFrame.Line line = lines[i] = new SpectrogramEventFrame.Line();
            line.first = 800 + i * 2;
            line.stop = line.first + 2;
            line.startTime = i * 1000;
            line.endTime = line.startTime + 1000;
            line.detector = "A";
            line.channels = 3;
            line.calibration = new double[]{0, 1};
            line.seconds = 1;
            line.counts = (i + 1) * 10;
            line.sums[0] = line.counts;
        }
        lines[0].mixed = true;
        lines[1].seconds = 0;
        lines[2].seconds = 2;
        lines[4].calibration = new double[]{1, 2};
        SpectrogramEventFrame frame = new SpectrogramEventFrame(Arrays.asList(lines));
        SpectrogramEventFrame.Reference ref = frame.initialBackground();
        assertNotNull(ref);
        assertEquals(804, ref.range.first);
        assertEquals(807, ref.range.last);
        assertEquals(70.0 / 3, ref.rate[0], 1e-10);
        assertEquals(60 - 70.0 / 3, frame.value(5, 0, ref), 1e-10);
        assertTrue(Double.isNaN(frame.value(4, 0, ref)));
        assertTrue(Double.isNaN(frame.value(0, 0, ref)));
        SpectrogramEventFrame.Interval reverse = frame.drag(7, 3, ref.range, 0);
        assertEquals(806, reverse.first);
        assertEquals(815, reverse.last);
        assertEquals(3000, reverse.start);
        assertEquals(8000, reverse.end);
        lines[4].calibration = lines[2].calibration;
        assertEquals(811, frame.initialBackground().range.last);
        for (SpectrogramEventFrame.Line line : lines) line.mixed = true;
        assertNull(frame.initialBackground());
    }

    @Test public void roundedAxisRetainsTinyDistinctBoundsAndClampsOutsideThePlot() {
        SpectrogramEventFrame.RateAxis limits = SpectrogramEventFrame.RateAxis.fixed(0.012345, 0.023456);
        SpectrogramEventFrame.RateAxis rounded = limits.rounded();
        assertEquals(.0123, rounded.low, 1e-12);
        assertEquals(.0235, rounded.high, 1e-12);
        assertEquals(.0123, rounded.value(-1), 1e-12);
        assertEquals(.0235, rounded.value(2), 1e-12);
        assertEquals(.5, rounded.fraction(.0179), 1e-6);
        SpectrogramEventFrame.RateAxis tiny = SpectrogramEventFrame.RateAxis.fixed(1e-16, 2e-16);
        assertSame(tiny, tiny.rounded());
        assertNotEquals(tiny.left, tiny.right);
        assertSame(tiny, tiny.transform(Double.NaN, .5, 0));
        // Automatic padding can overflow even with finite input. Rounding must not
        // pass an infinite bound to fixed(), which rejects non-finite user limits.
        SpectrogramEventFrame.RateAxis huge = new SpectrogramEventFrame.RateAxis(0, Double.MAX_VALUE);
        assertSame(huge, huge.rounded());
        assertThrows(IllegalArgumentException.class, () -> SpectrogramEventFrame.RateAxis.fixed(1, 1));
    }

    @Test public void doseMappingKeepsTheMeasurementWhenOnlyItsFloatUncertaintyOverflows() {
        SensitivityProfile profile = new SensitivityProfile();
        profile.binEdges = new float[]{10, 20};
        // An empty energy band contributes one count to the variance but none to the dose.
        profile.compPsvPerCount = new double[]{1, 1e37};
        profile.nonCompPsvPerCount = 2;
        java.util.Map<Integer, byte[]> fields = AswfRowMapper.fields(
                new long[]{1, 0}, 1, new double[]{0, 15}, profile, null, 0, null);
        assertArrayEquals(AswfRowMapper.number(.0036f), fields.get(12));
        assertFalse(fields.containsKey(13));
        assertArrayEquals(AswfRowMapper.number(.0072f), fields.get(2));
        assertArrayEquals(AswfRowMapper.number(100), fields.get(11));
    }

    @Test public void rebasingFirstVisibleRowRemovesOnlyTheGapAndKeepsTheOriginalPeak() {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        SpectrogramBand previous = state.band;
        SpectrogramBand band = new SpectrogramBand(true, 1, 2);
        try {
            state.band = band;
            double[] calibration = {0, 1};
            long[] counts = {12, 4, 6, 8};
            float[] peaks = {10, 7};
            SpectrogramBand.Rates original = new SpectrogramBand.Rates(30, 2, counts, calibration, true,
                    3, peaks, 5, 23, 1, 4.5, 3.25);
            peaks[0] = 100;
            SpectrogramBand.Rates first = original.withoutGap();
            assertTrue(original.gap);
            assertFalse(first.gap);
            assertArrayEquals(new float[]{10, 7}, first.peaks, 0);
            assertEquals(15, first.total, 0);
            assertEquals(5, first.value(band), 0);
            assertEquals(23, first.peakCps, 0);
            assertEquals(1, first.peakOffset);
            assertEquals(3, first.lastGroupWithoutTail, 0);
            assertEquals(5, first.lastPeakWithoutTail, 0);
            assertEquals(4.5, first.dose, 0);
            assertEquals(3.25, first.compensated, 0);
            original.update(SpectrogramBand.FULL, counts, 2, calibration);
            assertTrue(first.matches(band));
            assertFalse(first.matches(SpectrogramBand.FULL));
            assertEquals(2, band.upperChannel(4), 0);
            assertEquals(3, SpectrogramBand.FULL.upperChannel(4), 0);
            assertTrue(Double.isNaN(first.value(SpectrogramBand.FULL)));
            assertEquals(5, band.rate(counts, 2, calibration), 0);
            calibration[1] = 2;
            assertEquals(2, band.rate(counts, 2, calibration), 0);
            assertEquals(7, band.rate(new long[]{1, 7}, 1, calibration), 0);
            assertTrue(Double.isNaN(new SpectrogramBand(false, -3, -1).rate(counts, 1, calibration)));
            assertTrue(Double.isNaN(new SpectrogramBand(false, 4, 5).rate(counts, 1, calibration)));
            state.band = SpectrogramBand.FULL;
            SpectrogramBand.Rates empty = new SpectrogramBand.Rates(0, 0, counts, calibration, false, 0);
            assertTrue(Double.isNaN(empty.peakCps));
            assertTrue(Double.isNaN(empty.total));
        } finally {
            state.band = previous;
        }
    }

    @Test public void groupedPeaksKeepTheStrongestCellWithoutAddingIndependentMaxima() throws Exception {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean old = state.hideLast;
        try {
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.addWindowSegment(null, 8, 0, "A");
            double[] grid = {0, 1};
            data.addDelta(new long[]{10, 4, 3, 99}, 1, 1000, grid, RowTelemetry.EMPTY);
            data.addDelta(new long[]{4, 40, 16, 200}, 2, 3000, grid, RowTelemetry.EMPTY);
            AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
            state.hideLast = true;
            SpectrogramFrame hidden = new SpectrogramFrame(page, 2, 2, SpectrogramProjection.PEAKS);
            assertArrayEquals(new float[]{20, 8}, hidden.segments.get(0).get(0), 0);
            SpectrogramFrame single = new SpectrogramFrame(page, 1, 1, SpectrogramProjection.PEAKS);
            assertArrayEquals(new float[]{10, 4, 3, 0}, single.segments.get(0).get(0), 0);
            state.hideLast = false;
            SpectrogramFrame visible = new SpectrogramFrame(page, 2, 2, SpectrogramProjection.PEAKS);
            assertArrayEquals(new float[]{20, 100}, visible.segments.get(0).get(0), 0);
            assertArrayEquals(new float[]{10, 4, 3, 99}, page.getSegments().get(0).getSpectrogram().get(0), 0);
            SpectrogramRangeExporter.Sum reference = new SpectrogramRangeExporter.Sum();
            reference.add(new long[]{3, 3, 3, 3}, 1000000, 1000, grid, "B");
            SpectrogramFrame incompatible = new SpectrogramFrame(page, 1, 1,
                    new SpectrogramProjection(1, reference, 0, 0));
            for (float value : incompatible.segments.get(0).get(0)) assertTrue(Float.isNaN(value));
        } finally {
            state.hideLast = old;
        }
    }

    @Test public void explicitClockWithoutEndAndZeroExposureDoNotInventGapsOrExportCounts() throws Exception {
        byte[] time = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(30000000L).array();
        Map<Integer, byte[]> explicit = Collections.singletonMap(5, time);
        SpectrogramReader.Bounds bounds = new SpectrogramReader.Bounds();
        bounds.include(Long.MIN_VALUE, 0, Collections.emptyMap());
        assertFalse(bounds.hasStart);
        assertFalse(bounds.hasEnd);
        bounds.include(Long.MIN_VALUE, 0, explicit);
        assertTrue(bounds.hasStart);
        assertFalse(bounds.hasEnd);
        assertFalse(bounds.inconsistent);
        assertFalse(bounds.orderedTimes);
        assertEquals(30000000L, bounds.start);

        long[] counts = {3, 7};
        double[] grid = {0, 1};
        SpectrogramReader.Row marker = new SpectrogramReader.Row(counts, grid, 0, Long.MIN_VALUE,
                1, 1, explicit, true);
        assertTrue(marker.hasStart);
        assertEquals(3000, marker.startMillis);
        assertFalse(marker.gapAfter(2999));
        assertTrue(marker.gapAfter(2998));
        SpectrogramReader.Row reversed = new SpectrogramReader.Row(counts, grid, 1, 20000000L,
                1, 2, explicit, true);
        assertFalse(reversed.hasStart);
        assertFalse(reversed.gapAfter(1));
        // Field 7 measures wall duration in microseconds, field 5 stores absolute 100 ns ticks.
        byte[] elapsed = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(3000000L).array();
        SpectrogramReader.Row timed = new SpectrogramReader.Row(counts, grid, 1000000, 70000000L,
                1, 3, Collections.singletonMap(7, elapsed), true);
        assertEquals(4000, timed.startMillis);
        assertFalse(timed.gapAfter(3999));
        assertTrue(timed.gapAfter(3998));
        SpectrogramRangeExporter.Sum sum = new SpectrogramRangeExporter.Sum();
        sum.add(marker, "A");
        assertNull(sum.startMillis);
        assertNull(sum.counts);
        sum.add(timed, "A");
        assertEquals(Long.valueOf(4000), sum.startMillis);
        assertEquals(7000, sum.end);
        assertEquals(1000000, sum.micros);
        assertArrayEquals(counts, sum.counts);
    }

    @Test public void explicitAndInferredBoundsHandleClockReversalAndUnsignedDurations() {
        SpectrogramReader.Bounds bounds = new SpectrogramReader.Bounds();
        byte[] time = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(30000).array();
        bounds.include(20000, 50, Collections.singletonMap(5, time));
        assertTrue(bounds.inconsistent);
        assertFalse(bounds.orderedTimes);
        assertEquals(20000, bounds.start);
        assertEquals(20000, bounds.end);
        for (long us : new long[]{-1, Long.MIN_VALUE, Long.MAX_VALUE / 10 + 1}) {
            assertEquals(Long.MIN_VALUE, SpectrogramReader.Bounds.begin(10000, us, Collections.emptyMap()));
            SpectrogramReader.Bounds unknownStart = new SpectrogramReader.Bounds();
            unknownStart.include(10000, us, Collections.emptyMap());
            assertTrue(unknownStart.inconsistent);
            assertFalse(unknownStart.orderedTimes);
            assertEquals(10000, unknownStart.start);
            assertEquals(10000, unknownStart.end);
        }
        assertEquals(Long.MIN_VALUE, SpectrogramReader.Bounds.begin(Long.MIN_VALUE + 10, 1, Collections.emptyMap()));
        assertEquals(Long.MIN_VALUE + 1, SpectrogramReader.Bounds.begin(Long.MIN_VALUE + 11, 1, Collections.emptyMap()));
        assertEquals(700000, SpectrogramReader.Bounds.begin(1000000, 1, Collections.singletonMap(7, time)));
        assertEquals(30000, SpectrogramReader.Bounds.begin(Long.MIN_VALUE, 1, Collections.singletonMap(5, time)));
        // Each interval is valid on its own. Either endpoint can go back independently.
        for (long[] second : new long[][]{{21000, 1900}, {19000, 500}, {20000, 1000}}) {
            SpectrogramReader.Bounds pair = new SpectrogramReader.Bounds();
            pair.include(20000, 1000, Collections.emptyMap());
            pair.include(second[0], second[1], Collections.emptyMap());
            assertFalse(pair.inconsistent);
            assertEquals(second[0] == 20000, pair.orderedTimes);
            assertEquals(Math.min(10000, second[0] - 10 * second[1]), pair.start);
            assertEquals(Math.max(20000, second[0]), pair.end);
        }
    }

    @Test public void interruptionOfVerificationRestoresInterruptFlagAndRejectsAbsentAnchors() {
        SpectrogramArchive archive = new SpectrogramArchive();
        archive.progress = 1;
        Thread.currentThread().interrupt();
        try {
            java.io.IOException error = assertThrows(java.io.IOException.class,
                    () -> archive.awaitVerified(new CancellationToken()));
            assertTrue(error.getCause() instanceof InterruptedException);
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
        AtomSpectraSpectrogramView.SelectionBound zero = AtomSpectraSpectrogramView.SelectionBound.zeroIndex();
        assertNull(archive.anchor(0, zero));
        assertFalse(archive.contains(zero));
        assertThrows(IllegalArgumentException.class, () -> archive.range(-1, 0));
        assertThrows(IllegalArgumentException.class, () -> archive.range(0, 1));
    }

    @Test public void returningToTheSameBackgroundRestoresContrastButReplacingItResetsTheCeiling() throws Exception {
        SpectrogramRangeExporter.Sum reference = new SpectrogramRangeExporter.Sum();
        reference.add(new long[]{2, 4}, 2000000L, 3000L, new double[]{0, 1}, "A");
        SpectrogramProjection first = new SpectrogramProjection(1, reference, 3, 4);
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        state.onNewRecording("contrast");
        try {
            state.colorCeiling = 40;
            state.colorBarMaxFraction = .75f;
            state.switchProjection(first);
            assertEquals(0, state.colorCeiling, 0);
            assertEquals(1, state.colorBarMaxFraction, 0);
            state.colorCeiling = 10;
            state.colorBarMaxFraction = .5f;
            state.switchProjection(SpectrogramProjection.ORIGINAL);
            assertEquals(40, state.colorCeiling, 0);
            assertEquals(.75f, state.colorBarMaxFraction, 0);
            state.switchProjection(first);
            assertEquals(10, state.colorCeiling, 0);
            assertEquals(.5f, state.colorBarMaxFraction, 0);
            state.switchProjection(new SpectrogramProjection(1, reference, 7, 8));
            assertEquals(0, state.colorCeiling, 0);
            assertEquals(1, state.colorBarMaxFraction, 0);
            state.switchProjection(SpectrogramProjection.ORIGINAL);
            assertEquals(40, state.colorCeiling, 0);
            assertEquals(.75f, state.colorBarMaxFraction, 0);
        } finally {
            state.onNewRecording("");
        }
    }

    @Test public void projectionUsesOriginalChannelsAndHidesOnlyTheLastChannel() throws Exception {
        SpectrogramRangeExporter.Sum reference = new SpectrogramRangeExporter.Sum();
        reference.add(new long[]{2, 4, 6, 8, 100}, 2000000L, 3000L, new double[]{0, 1}, "A");
        SpectrogramProjection p = new SpectrogramProjection(1, reference, 3, 4);
        assertFalse(SpectrogramProjection.ORIGINAL.difference());
        assertTrue(p.difference());
        assertArrayEquals(new float[]{3, 7, 50}, p.baseline(2, false), 0);
        assertArrayEquals(new float[]{3, 7, 0}, p.baseline(2, true), 0);
        assertArrayEquals(new float[]{6, 4}, p.baseline(3, true), 0);
        assertEquals(100, reference.counts[4]);
    }

    private static RowTelemetry telemetry(float dose, float compensated) {
        Map<Integer, byte[]> fields = new HashMap<>();
        fields.put(2, ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(dose).array());
        fields.put(12, ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(compensated).array());
        return RowTelemetry.decode(fields, true);
    }

    @Test public void doseDoesNotCountInvalidMeasurementsAsExposureOrDropValidZeroes() {
        SpectrogramDose result = new SpectrogramDose();
        result.add(null, 1);
        for (double duration : new double[]{0, -1, Double.NaN, Double.POSITIVE_INFINITY})
            result.add(telemetry(99, 99), duration);
        result.add(telemetry(-1, -2), 100);
        result.add(telemetry(Float.POSITIVE_INFINITY, Float.NaN), 100);
        assertTrue(Double.isNaN(result.dose()));
        assertTrue(Double.isNaN(result.compensated()));
        result.add(telemetry(0, -1), 2);
        result.add(telemetry(-1, 3), 3);
        SpectrogramDose next = new SpectrogramDose();
        next.add(telemetry(6, 0), 1);
        result.merge(next);
        assertEquals(2, result.dose(), 0);
        assertEquals(2.25, result.compensated(), 0);
        result.clear();
        assertTrue(Double.isNaN(result.dose()));
        assertTrue(Double.isNaN(result.compensated()));
    }

    @Test public void peakGroupsForgetOldCountsWhenTheRowCounterWraps() throws Exception {
        // Reach the rollover without scanning four billion rows. Leave the marks from
        // generation one intact so a missing reset would lose the next peak.
        SpectrogramBins bins = new SpectrogramBins();
        Class<SpectrogramBins> type = SpectrogramBins.class;
        java.lang.reflect.Method prepare = type.getDeclaredMethod("preparePeaks");
        java.lang.reflect.Method begin = type.getDeclaredMethod("begin", int.class, double[].class, long.class);
        java.lang.reflect.Method add = type.getDeclaredMethod("addRawPeaks", SpectrogramReader.Row.class, int.class);
        java.lang.reflect.Field generation = type.getDeclaredField("rowGeneration");
        java.lang.reflect.Field peaks = type.getDeclaredField("peaks");
        java.lang.reflect.Field offset = type.getDeclaredField("peakOffset");
        java.lang.reflect.AccessibleObject.setAccessible(
                new java.lang.reflect.AccessibleObject[]{prepare, begin, add, generation, peaks, offset}, true);
        double[] grid = {0, 1};
        prepare.invoke(bins);
        begin.invoke(bins, 3, grid, 0L);
        add.invoke(bins, new SpectrogramReader.Row(new long[]{1, 4, 0}, grid,
                1000000, 10000000, 1, 0, Collections.emptyMap(), false), 0);
        assertArrayEquals(new float[]{1, 4, 0}, (float[]) peaks.get(bins), 0f);
        generation.setInt(bins, -1);
        add.invoke(bins, new SpectrogramReader.Row(new long[]{22, 2, 8}, grid,
                2000000, 30000000, 1, 1, Collections.emptyMap(), false), 1);
        assertArrayEquals(new float[]{11, 4, 4}, (float[]) peaks.get(bins), 0f);
        assertEquals(1, offset.getInt(bins));
        add.invoke(bins, new SpectrogramReader.Row(new long[]{9, 5, 0}, grid,
                1000000, 40000000, 1, 2, Collections.emptyMap(), false), 2);
        assertArrayEquals(new float[]{11, 5, 4}, (float[]) peaks.get(bins), 0f);
        assertEquals(1, offset.getInt(bins));
    }

    @Test public void overflowingBinFailsBeforeModifyingThePreviousSum() throws Exception {
        // A real archive would need billions of maximum-width u32 rows to reach this boundary.
        SpectrogramBins bins = new SpectrogramBins();
        java.lang.reflect.Method begin = SpectrogramBins.class.getDeclaredMethod(
                "begin", int.class, double[].class, long.class);
        java.lang.reflect.Method add = SpectrogramBins.class.getDeclaredMethod("add", int.class, long.class);
        java.lang.reflect.Field sums = SpectrogramBins.class.getDeclaredField("sums");
        begin.setAccessible(true);
        add.setAccessible(true);
        sums.setAccessible(true);
        begin.invoke(bins, 2, new double[]{0, 1}, 0L);
        add.invoke(bins, 0, Long.MAX_VALUE - 0xffffffffL);
        add.invoke(bins, 0, 0xffffffffL);
        add.invoke(bins, 1, 7L);
        java.lang.reflect.InvocationTargetException failure = assertThrows(
                java.lang.reflect.InvocationTargetException.class, () -> add.invoke(bins, 0, 1L));
        assertTrue(failure.getCause() instanceof SpectrogramBins.Incompatible);
        assertArrayEquals(new long[]{Long.MAX_VALUE, 7}, (long[]) sums.get(bins));
    }

    @Test public void optionalGestureCallbacksDoNotEmitLegacySelectionOrChannelChanges() {
        int[] notifications = new int[2];
        AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener listener =
                new AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener() {
                    @Override public void onRowSelectionChanged() { notifications[0]++; }
                    @Override public void onVisibleChannelsChanged(int first, int last) { notifications[1]++; }
                };
        listener.onTimePan(14, 2);
        listener.onStopPan();
        listener.onTimePinch(2, 11, false, new AtomSpectraSpectrogramView.TimeAnchor(11, .5f, .25f));
        listener.onChannelPinch(4, 16, null);
        listener.onLivePageExpanded();
        listener.onViewportChanged();
        listener.onSliceChanged();
        listener.onRateSelection(11, 18);
        listener.onRateAxis(true);
        listener.onBandSelection(2, 7);
        listener.onTimeAxisTap(10, 12);
        listener.onEnergyAxisTap();
        listener.onColorChanged();
        assertArrayEquals(new int[]{0, 0}, notifications);
        listener.onRowSelectionChanged();
        listener.onVisibleChannelsChanged(2, 7);
        assertArrayEquals(new int[]{1, 1}, notifications);
    }

    @Test public void viewportKeepsOffCenterAnchorAndClampsAtBothEnds() {
        SpectrogramViewport v = new SpectrogramViewport(1001, 1024);
        for (SpectrogramViewport.Axis axis : Arrays.asList(v.time, v.channels)) {
            double focus = axis.at(.25);
            axis.scale(4, .25);
            assertEquals(focus, axis.at(.25), 0);
            assertEquals(.25f, axis.position(focus), 0);
            axis.set(-100, 1);
            assertEquals(0, axis.first());
            assertEquals(axis.minimum, axis.span, 0);
            axis.set(axis.limit, axis.span);
            assertEquals(Math.round(axis.limit), axis.stop());
            assertEquals(1, axis.position(axis.limit), 0);
            axis.reset();
            assertEquals(0, axis.first());
            assertEquals(axis.limit, axis.span, 0);
        }
    }

    private static SpectrogramEventSearch.Hit hit(boolean growth, long start, long end, double seconds) {
        SpectrogramEventFrame.Interval range = new SpectrogramEventFrame.Interval(1, 2, start, end);
        return new SpectrogramEventSearch.Hit(range, null, null, growth, false, 8, 1, 2,
                0, 1, 2, 1, seconds, seconds + 2, null);
    }

    @Test public void burstsWithMissingClockUseExposureAndNeverAbsorbGrowth() {
        SpectrogramEvents.Group group = new SpectrogramEvents.Group();
        group.add(hit(false, 1000, 3000, 1));
        assertTrue(group.accepts(hit(false, 0, 0, 13), 10));
        assertFalse(group.accepts(hit(false, 0, 0, 13.01), 10));
        assertFalse(group.accepts(hit(true, 3000, 5000, 3), 10));
        SpectrogramEventSearch.Hit equalScore = hit(false, 4000, 5000, 4);
        SpectrogramEventSearch.Hit first = group.strongest;
        group.add(equalScore);
        assertSame(first, group.strongest);
        SpectrogramEvents.Group growth = new SpectrogramEvents.Group();
        growth.add(hit(true, 0, 0, 1));
        assertFalse(growth.accepts(hit(false, 0, 0, 3), 10));
        assertThrows(IllegalArgumentException.class, () -> new SpectrogramEvents(Collections.emptyList(), -1));
        assertThrows(IllegalArgumentException.class,
                () -> new SpectrogramEventSearch.Options(false, false, 0, true, 0, 1));
        for (int[] invalid : new int[][]{{0, -1, 2}, {0, 2, 1}, {-1, 1, 2}, {3, 1, 2}}) {
            assertThrows(IllegalArgumentException.class, () -> new SpectrogramEventSearch.Options(
                    true, true, invalid[0], false, invalid[1], invalid[2]));
        }
        SpectrogramEventSearch.Trend trend = new SpectrogramEventSearch.Trend(6);
        trend.append(100, 0, 1, 2);
        trend.append(20, 2, 2, 3);
        assertEquals(1, trend.size);
        assertEquals(10, trend.rates[0], 0);
    }

    @Test public void automaticFitBinRoundsLargeRequestsOnlyWhenTheWholeCacheFitsTheBudget() {
        assertEquals(63, SpectrogramLevels.fitBin(63, 1_000_000, Integer.MAX_VALUE));
        int atLimit = SpectrogramUIViewState.MAX_SBIN - 5;
        int aboveLimit = SpectrogramUIViewState.MAX_SBIN - 4;
        assertTrue(atLimit >= 64);
        assertEquals((atLimit + 5) / 6 * 6, SpectrogramLevels.fitBin(atLimit, 1, Integer.MAX_VALUE));
        assertEquals(aboveLimit, SpectrogramLevels.fitBin(aboveLimit, 1, Integer.MAX_VALUE));

        // needed 73, 1000 rows: fitting by six costs 13 * 9, by four costs 14 * 7, by two costs 14 * 3.
        assertEquals(78, SpectrogramLevels.fitBin(73, 1000, 117));
        assertEquals(76, SpectrogramLevels.fitBin(73, 1000, 116));
        assertEquals(76, SpectrogramLevels.fitBin(73, 1000, 98));
        assertEquals(74, SpectrogramLevels.fitBin(73, 1000, 97));
        assertEquals(74, SpectrogramLevels.fitBin(73, 1000, 42));
        assertEquals(73, SpectrogramLevels.fitBin(73, 1000, 41));
    }

    private static File writeNative(File dir, String name) throws Exception {
        File file = new File(dir, name);
        try (AswfWriter.WriterSession writer = AswfWriter.open(file.getPath(), 2)) {
            for (int i = 0; i < 256; i++) writer.write(new long[]{i + 1, 5}, 1000000L);
            writer.complete();
        }
        return file;
    }

    private static SpectrogramBlockSums cachedBlocks(File file, double[] grid) throws Exception {
        SpectrogramBlockSums blocks = SpectrogramBlockSums.create(
                new SpectrogramArchive.Part(file, "A", 2, 256), 64, 1000);
        assertNotNull(blocks);
        long[] group = new long[2];
        long[] seen = {0};
        try (SpectrogramReader reader = new SpectrogramReader(file, 7)) {
            reader.scanRange(0, 256, row -> {
                blocks.time(row);
                for (int c = 0; c < group.length; c++) group[c] += row.counts[c];
                if (++seen[0] % 64 == 0) {
                    blocks.group(seen[0], group.clone(), grid, false, "A");
                    Arrays.fill(group, 0L);
                }
            });
        }
        return blocks;
    }

    @Test public void trimmedPrefixWithChangedCalibrationFallsBackToRawSums() throws Exception {
        File dir = Files.createTempDirectory("spg-block-calibration").toFile();
        try {
            File file = writeNative(dir, "changed.aswf");
            double[][] calibration = new double[1][];
            try (SpectrogramReader reader = new SpectrogramReader(file, 7)) {
                reader.scanRange(0, 1, row -> calibration[0] = row.calibration == null ? null : row.calibration.clone());
            }
            double[] old = {1, 2};
            if (Arrays.equals(old, calibration[0])) old = new double[]{3, 4};
            assertFalse(Arrays.equals(old, calibration[0]));
            SpectrogramBlockSums blocks = cachedBlocks(file, old);
            SpectrogramRangeExporter.Sum result = new SpectrogramRangeExporter.Sum();
            try (SpectrogramReader reader = new SpectrogramReader(file, 7)) {
                blocks.add(reader, 80, 256, result, new CancellationToken(), () -> {});
            }
            SpectrogramRangeExporter.Sum raw = new SpectrogramRangeExporter.Sum();
            try (SpectrogramReader reader = new SpectrogramReader(file, 7)) {
                SpectrogramBlockSums.raw(reader, 80, 256, raw, new CancellationToken(), () -> {});
            }
            assertArrayEquals(new long[]{29656, 880}, result.counts);
            assertEquals(176000000L, result.micros);
            assertArrayEquals(raw.counts, result.counts);
            assertEquals(raw.micros, result.micros);
            assertEquals(raw.end, result.end);
            assertEquals(raw.startMillis, result.startMillis);
            assertTrue(Arrays.equals(raw.calibration, result.calibration));
            assertTrue(Arrays.equals(calibration[0], result.calibration));
        } finally {
            Files.deleteIfExists(new File(dir, "changed.aswf").toPath());
            Files.deleteIfExists(dir.toPath());
        }
    }

    @Test public void interiorSelectionOfACachedBlockMatchesRawScan() throws Exception {
        File dir = Files.createTempDirectory("spg-block-interior").toFile();
        File file = new File(dir, "interior.aswf");
        try {
            writeNative(dir, "interior.aswf");
            SpectrogramBlockSums blocks = cachedBlocks(file, new double[]{0, 1});
            SpectrogramRangeExporter.Sum result = new SpectrogramRangeExporter.Sum();
            try (SpectrogramReader reader = new SpectrogramReader(file, 7)) {
                blocks.add(reader, 72, 200, result, new CancellationToken(), () -> {});
            }
            SpectrogramRangeExporter.Sum raw = new SpectrogramRangeExporter.Sum();
            try (SpectrogramReader reader = new SpectrogramReader(file, 7)) {
                SpectrogramBlockSums.raw(reader, 72, 200, raw, new CancellationToken(), () -> {});
            }
            assertArrayEquals(new long[]{17472, 640}, result.counts);
            assertEquals(128000000L, result.micros);
            assertArrayEquals(raw.counts, result.counts);
            assertEquals(raw.micros, result.micros);
            assertEquals(raw.end, result.end);
            assertTrue(Arrays.equals(raw.calibration, result.calibration));
        } finally {
            Files.deleteIfExists(file.toPath());
            Files.deleteIfExists(dir.toPath());
        }
    }
}
