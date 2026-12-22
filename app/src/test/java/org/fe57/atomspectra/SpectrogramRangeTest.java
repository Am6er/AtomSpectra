package org.fe57.atomspectra;

import org.junit.Test;
import static org.junit.Assert.*;

public class SpectrogramRangeTest {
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
