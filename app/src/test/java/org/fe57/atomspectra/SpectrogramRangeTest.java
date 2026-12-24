package org.fe57.atomspectra;

import org.junit.Test;
import static org.junit.Assert.*;

public class SpectrogramRangeTest {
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
            assertEquals(4, SpectrogramSelectionPreview.rates(sum, true)[1023], 0);
            assertEquals(500000004, SpectrogramSelectionPreview.rates(sum, false)[1023], 0);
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
        assertEquals(35012, snap.resolveExportRanges(0,0,1,1).get(0).fileFromDelta);
        assertEquals(21, snap.resolveExportRanges(0,0,1,1).get(1).fileToDelta);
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
        assertEquals(35000, snapshot.resolveExportRanges(0, 0, 0, 34999).get(0).fileToDelta);
    }

    @Test public void liveEvictionInvalidatesOnlyTheSelectionItTouches() {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        state.clearSelection();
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
        } finally {
            state.clearSelection();
        }
    }
}
