package org.fe57.atomspectra;

import org.junit.Test;

import java.io.File;
import java.lang.reflect.Field;
import java.util.List;

import static org.junit.Assert.*;

public class SpectrogramDataCoverageTest {
    private static Field field(Class<?> type, String name) throws Exception {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static SpectrogramArchive liveArchive(long total) throws Exception {
        SpectrogramArchive archive = new SpectrogramArchive();
        archive.live = true;
        archive.total = total;
        return archive;
    }

    private static void row(AtomSpectraSpectrogramData data, long count, long timestamp) {
        data.addDelta(new long[]{count, 1}, 1, timestamp, new double[]{0, 1}, RowTelemetry.EMPTY);
    }

    @Test public void holdReleaseInterruptAndTrimRespectArchiveOwnership() throws Exception {
        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
        Field archiveField = field(AtomSpectraSpectrogramData.class, "archive");
        Field firstStore = field(AtomSpectraSpectrogramData.class, "firstRow");
        DataAccess access = new DataAccess(data);

        data.hold(null);
        data.addWindowSegment(null, 8, 0, "A");
        row(data, 2, 1000);
        AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
        data.hold(page);

        SpectrogramArchive archive = liveArchive(1);
        archiveField.set(data, archive);
        access.setFirstRow(0);
        AtomSpectraSpectrogramData.Snapshot live = data.takeSnapshot();
        data.hold(live);
        assertNotNull(access.held());
        access.setDetached(new AtomSpectraSpectrogramData());
        data.hold(live);

        // releaseShortPage rejects unheld pages, non-live archives, and non-zero first rows.
        access.setDetached(null);
        access.setHeld(null);
        assertFalse(data.releaseShortPage(live));
        archive.live = false;
        assertFalse(data.releaseShortPage(live));
        archive.live = true;
        access.setFirstRow(1);
        assertFalse(data.releaseShortPage(live));
        access.setFirstRow(0);
        access.setHeld(live);
        assertTrue(data.releaseShortPage(live));
        assertTrue(data.followsTail());

        data.interrupted(new File("other"));
        SpectrogramArchive.Part part = new SpectrogramArchive.Part(new File("same"), "dev", 2, 1);
        archive.parts.clear();
        archive.parts.add(part);
        data.interrupted(part.file);
        assertFalse(archive.live);
        assertTrue(archive.incomplete);

        // trimTail has separate guards for absent and non-live archives.
        AtomSpectraSpectrogramData empty = new AtomSpectraSpectrogramData();
        empty.trimTail();
        archiveField.set(empty, archive);
        archive.live = false;
        empty.trimTail();
        archive.live = true;
        empty.trimTail();
    }

    private static final class DataAccess {
        final Object target;
        final Field firstRowField;
        final Field heldField;
        final Field detachedField;
        long firstRow;

        DataAccess(Object target) throws Exception {
            this.target = target;
            this.firstRowField = field(AtomSpectraSpectrogramData.class, "firstRow");
            this.heldField = field(AtomSpectraSpectrogramData.class, "held");
            this.detachedField = field(AtomSpectraSpectrogramData.class, "detached");
        }

        void setFirstRow(long value) throws Exception { firstRowField.setLong(target, value); }
        Object held() throws Exception { return heldField.get(target); }
        void setHeld(Object value) throws Exception { heldField.set(target, value); }
        void setDetached(Object value) throws Exception { detachedField.set(target, value); }
    }

    @Test public void mapRangeSelectionAndReplaceCoverBothSourceKinds() throws Exception {
        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
        Field archiveField = field(AtomSpectraSpectrogramData.class, "archive");
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        String oldRecording = state.recordingId;
        boolean oldFg = state.fgSelected;
        AtomSpectraSpectrogramView.SelectionBound oldLeft = state.fgLeftBound;
        AtomSpectraSpectrogramView.SelectionBound oldRight = state.fgRightBound;
        try {
            assertNull(data.takeMapRange());
            data.addWindowSegment(null, 8, 0, "A");
            row(data, 3, 1000);
            row(data, 4, 2000);
            row(data, 5, 3000);
            row(data, 6, 4000);
            SpectrogramArchive archive = liveArchive(0);
            archiveField.set(data, archive);
            assertNull(data.takeMapRange());
            archive.failure = new java.io.IOException("failed");
            archive.total = 4;
            assertNull(data.takeMapRange());
            archive.failure = null;
            state.recordingId = data.getRecordingId();
            state.fgLeftBound = new AtomSpectraSpectrogramView.SelectionBound(0, 1);
            state.fgRightBound = new AtomSpectraSpectrogramView.SelectionBound(0, 2);
            state.fgSelected = false;
            SpectrogramArchive.Range all = data.takeMapRange();
            assertEquals(0, all.first);
            assertEquals(3, all.last);
            state.fgSelected = true;
            SpectrogramArchive.Range selected = data.takeMapRange();
            assertEquals(1, selected.first);
            assertEquals(2, selected.last);
            state.recordingId = "other";
            SpectrogramArchive.Range unrelated = data.takeMapRange();
            assertEquals(0, unrelated.first);
            assertEquals(3, unrelated.last);
        } finally {
            state.recordingId = oldRecording;
            state.fgSelected = oldFg;
            state.fgLeftBound = oldLeft;
            state.fgRightBound = oldRight;
        }

        AtomSpectraSpectrogramData loaded = new AtomSpectraSpectrogramData();
        loaded.addWindowSegment(null, 8, 0, "B");
        row(loaded, 4, 2000);
        AtomSpectraSpectrogramData target = new AtomSpectraSpectrogramData();
        field(AtomSpectraSpectrogramData.class, "archive").set(target, new SpectrogramArchive());
        target.replace(loaded, null, 0);
        assertEquals(loaded.getRecordingId(), target.getRecordingId());
        SpectrogramArchive imported = new SpectrogramArchive();
        imported.id = "imported";
        target.replace(loaded, imported, 0);
        assertEquals("imported", target.getRecordingId());
        loaded.prepareForOpen();
        SpectrogramArchive closed = new SpectrogramArchive();
        closed.id = "closed";
        target.replace(loaded, closed, 3);
        assertEquals(3, target.takeSnapshot().firstRow());
        SpectrogramArchive live = liveArchive(1);
        live.id = "live";
        target.replace(loaded, live, 0);
        assertEquals("live", target.getRecordingId());
    }

    @Test public void addingSegmentsRowsAndEvictionCoverEmptyAndOverflowCases() throws Exception {
        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
        assertThrows(IllegalStateException.class, () -> row(data, 1, 1000));
        DataAccess access = new DataAccess(data);
        SpectrogramArchive archive = liveArchive(0);
        SpectrogramArchive.Part part = new SpectrogramArchive.Part(new File("live"), "dev", 2, 0);
        archive.append(part);
        field(AtomSpectraSpectrogramData.class, "archive").set(data, archive);

        data.addSegment(null, null, "dev");
        assertThrows(IllegalArgumentException.class,
                () -> data.addDelta(new long[0], 1, 1000, new double[]{0, 1}, RowTelemetry.EMPTY));
        assertThrows(IllegalArgumentException.class,
                () -> data.addDelta(new long[]{1}, -1, 1000, new double[]{0, 1}, RowTelemetry.EMPTY));
        data.addSegment(null, null, "dev");
        row(data, 1, 1000);
        assertEquals(1, data.rowCount());
        assertTrue(data.hasCompletedSegments() == false);

        // Evict an empty leading segment and then a row-bearing leading segment.
        AtomSpectraSpectrogramData evict = new AtomSpectraSpectrogramData();
        evict.addWindowSegment(null, 8, 0, "A");
        evict.addWindowSegment(null, 8, 0, "B");
        evict.setLimit(0);
        row(evict, 1, 1000);
        assertEquals(0, evict.rowCount());
        AtomSpectraSpectrogramData normal = new AtomSpectraSpectrogramData();
        normal.setLimit(1);
        normal.addWindowSegment(null, 8, 0, "A");
        normal.addWindowSegment(null, 8, 0, "B");
        row(normal, 1, 1000);
        row(normal, 2, 2000);
        assertEquals(1, normal.rowCount());
        assertEquals(java.util.Arrays.asList(-1, 1), normal.takeSnapshot().getSelectionShifts());

        // Archive-backed eviction drops the emptied leading segment and records a segment-drop shift.
        AtomSpectraSpectrogramData live = new AtomSpectraSpectrogramData();
        live.addWindowSegment(null, 8, 0, "A");
        live.addWindowSegment(null, 8, 0, "B");
        live.setLimit(0);
        SpectrogramArchive liveSource = liveArchive(0);
        liveSource.live = false;
        liveSource.append(new SpectrogramArchive.Part(new File("one"), "dev", 2, 0));
        field(AtomSpectraSpectrogramData.class, "archive").set(live, liveSource);
        row(live, 1, 1000);
        assertEquals(0, live.rowCount());
        assertTrue(live.takeSnapshot().getSelectionShifts().contains(
                AtomSpectraSpectrogramData.SHIFT_SEGMENT_DROPPED));

        // Empty snapshot metadata and range guards.
        AtomSpectraSpectrogramData empty = new AtomSpectraSpectrogramData();
        assertEquals("", empty.takeSnapshot().firstSuffix());
        assertEquals(1, empty.takeSnapshot().stride());
        AtomSpectraSpectrogramData.Snapshot snapshot = empty.takeSnapshot();
        assertNull(snapshot.averageSpectrum(0, 0, 0, 0));
        assertNull(snapshot.averageSpectrum(3, 0, 4, 0));
        assertFalse(snapshot.comparable(null, null));
        assertNull(snapshot.range(AtomSpectraSpectrogramView.SelectionBound.zeroIndex(),
                AtomSpectraSpectrogramView.SelectionBound.zeroIndex()));
    }

    @Test public void completedSegmentsAndFirstSuffixHandleMissingArchiveState() throws Exception {
        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
        Field archiveField = field(AtomSpectraSpectrogramData.class, "archive");
        assertFalse(data.hasCompletedSegments());
        SpectrogramArchive archive = liveArchive(0);
        archive.append(new SpectrogramArchive.Part(new File("f"), "d", 2, 0));
        archiveField.set(data, archive);
        assertFalse(data.hasCompletedSegments());
        archive.tail().first = 1;
        assertTrue(data.hasCompletedSegments());
        archive.live = false;
        assertFalse(data.hasCompletedSegments());
        assertEquals("", data.takeSnapshot().firstSuffix());
        assertTrue(data.takeSnapshot().getSegments().isEmpty());
    }

    @Test public void archivedSegmentsAfterEvictionKeepDistinctGlobalAndLocalCoordinates() throws Exception {
        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
        SpectrogramArchive archive = new SpectrogramArchive();
        archive.id = "evicted";
        archive.append(new SpectrogramArchive.Part(new File("first"), "dev", 2, 2));
        archive.append(new SpectrogramArchive.Part(new File("second"), "dev", 2, 2));
        data.setLimit(3);
        data.addWindowSegment(null, 8, 0, "dev");
        data.addDelta(new long[]{2, 1}, 1, 1100, new double[]{0, 1}, RowTelemetry.EMPTY, 100);
        data.addDelta(new long[]{3, 1}, 1, 2100, new double[]{0, 1}, RowTelemetry.EMPTY, 101);
        data.addWindowSegment(null, 8, 0, "dev");
        data.addDelta(new long[]{4, 1}, 1, 3100, new double[]{0, 1}, RowTelemetry.EMPTY, 200);
        AtomSpectraSpectrogramData window = new AtomSpectraSpectrogramData();
        window.replace(data, archive, 0);
        window.addDelta(new long[]{5, 1}, 1, 4100, new double[]{0, 1}, RowTelemetry.EMPTY, 201);

        AtomSpectraSpectrogramData.Snapshot page = window.takeSnapshot();
        assertEquals(1, page.firstRow());
        assertEquals(4, page.totalRows());
        assertEquals(3, page.rowCount());
        assertTrue(page.getSelectionShifts().isEmpty());
        assertEquals(2, page.getSegments().size());

        AtomSpectraSpectrogramData.SegmentData first = page.getSegments().get(0);
        AtomSpectraSpectrogramData.SegmentData second = page.getSegments().get(1);
        assertEquals(1, first.getRowCount());
        assertEquals(2, second.getRowCount());
        assertEquals(101, first.boundaryTime(0, true));
        assertEquals(2100, first.boundaryTime(0, false));
        assertEquals(2100, first.getEndTime());
        assertEquals(200, second.boundaryTime(0, true));
        assertEquals(3100, second.boundaryTime(0, false));
        assertEquals(4100, second.getEndTime());

        List<AtomSpectraSpectrogramData.SegmentExportRange> ranges =
                page.resolveExportRanges(0, 0, 1, 1);
        assertEquals(2, ranges.size());
        assertEquals(1, ranges.get(0).fileFromDelta);
        assertEquals(1, ranges.get(0).fileToDelta);
        assertEquals(2, ranges.get(0).minimumFileRows);
        assertEquals(0, ranges.get(1).fileFromDelta);
        assertEquals(1, ranges.get(1).fileToDelta);
        assertEquals(2, ranges.get(1).minimumFileRows);

        AtomSpectraSpectrogramView.SelectionBound localFirst = page.atRow(1);
        AtomSpectraSpectrogramView.SelectionBound localLast = page.atRow(3);
        assertEquals(0, localFirst.segmentIndex);
        assertEquals(0, localFirst.rowIndex);
        assertEquals(1, localLast.segmentIndex);
        assertEquals(1, localLast.rowIndex);
        assertNull(page.atRow(0));
        assertNull(page.atRow(4));
        assertEquals(1, page.globalRow(new AtomSpectraSpectrogramView.SelectionBound(0, 0)));
        assertEquals(2, page.globalRow(new AtomSpectraSpectrogramView.SelectionBound(1, 0)));
        assertEquals(3, page.globalRow(new AtomSpectraSpectrogramView.SelectionBound(1, 1)));

        AtomSpectraSpectrogramView.SelectionBound firstAnchor = page.project(1);
        AtomSpectraSpectrogramView.SelectionBound lastAnchor = page.project(3);
        assertEquals(0, firstAnchor.segmentIndex);
        assertEquals(0, firstAnchor.rowIndex);
        assertEquals("evicted", firstAnchor.recording);
        assertSame(archive.parts.get(0).file, firstAnchor.file);
        assertEquals(1, firstAnchor.fileRow);
        assertEquals(1, firstAnchor.global);
        assertEquals(1, lastAnchor.segmentIndex);
        assertEquals(1, lastAnchor.rowIndex);
        assertSame(archive.parts.get(1).file, lastAnchor.file);
        assertEquals(1, lastAnchor.fileRow);
        assertEquals(3, lastAnchor.global);
        assertEquals(1, page.globalRow(firstAnchor));
        assertEquals(3, page.globalRow(lastAnchor));
        assertNull(page.project(4));

        // The row is outside the loaded page, but still addressable in the archive.
        AtomSpectraSpectrogramView.SelectionBound evicted = page.project(0);
        assertNotNull(evicted);
        assertEquals(0, evicted.fileRow);
        assertSame(archive.parts.get(0).file, evicted.file);
        assertEquals(0, page.globalRow(evicted));
        assertTrue(page.outside(evicted));

        AtomSpectraSpectrogramView.SelectionBound invalid = new AtomSpectraSpectrogramView.SelectionBound(0, 1);
        assertEquals(-1, page.globalRow(invalid));
        assertNull(page.range(invalid, lastAnchor));
        assertNull(page.range(firstAnchor, invalid));
        assertNull(page.range(null, lastAnchor));
    }

    @Test public void groupedRowsExposeRawCountsOuterBoundaryTimesAndNoRawAverage() {
        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
        data.addWindowSegment(null, 8, 5, "dev");
        double[] grid = {0, 1};
        data.addBin(2, new long[]{10, 20, 30, 40}, 4, grid, 1000, 4000,
                RowTelemetry.EMPTY, 0, 0, false, 2, null, 0, 0, 0);
        data.addBin(2, new long[]{5, 6, 7, 8}, 2, grid, 5000, 7000,
                RowTelemetry.EMPTY, 0, 0, false, 1, null, 0, 0, 0);

        AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
        AtomSpectraSpectrogramData.SegmentData segment = page.getSegments().get(0);
        assertEquals(3, segment.getRowCount());
        assertEquals(3, page.rowCount());
        assertEquals(2, page.storedRows());
        assertEquals(2, page.stride());
        assertEquals(1000, segment.getStartTime());
        assertEquals(7000, segment.getEndTime());
        assertEquals(java.util.Arrays.asList(4000L, 7000L), segment.getTimestamps());
        assertEquals(java.util.Arrays.asList(4f, 2f), segment.getDurations());

        assertEquals(1000, segment.boundaryTime(0, true));
        assertEquals(0, segment.boundaryTime(0, false));
        assertEquals(0, segment.boundaryTime(1, true));
        assertEquals(4000, segment.boundaryTime(1, false));
        assertEquals(5000, segment.boundaryTime(2, true));
        assertEquals(7000, segment.boundaryTime(2, false));

        List<AtomSpectraSpectrogramData.SegmentExportRange> ranges =
                page.resolveExportRanges(0, 0, 0, 2);
        assertEquals(1, ranges.size());
        assertEquals(5, ranges.get(0).fileFromDelta);
        assertEquals(7, ranges.get(0).fileToDelta);
        assertEquals(8, ranges.get(0).minimumFileRows);
        assertTrue(page.canBinRows(2));
        assertFalse(page.canBinRows(3));
        assertNull(page.averageSpectrum(0, 0, 0, 2));
    }

    @Test public void averagesRequireMatchingDetectorAndCalibrationAcrossSegments() {
        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
        double[] grid = {0, 1};
        data.addWindowSegment(null, 8, 0, "A");
        data.addDelta(new long[]{2, 4}, 1, 1000, grid, RowTelemetry.EMPTY);
        data.addWindowSegment(null, 8, 1, "A");
        data.addDelta(new long[]{12, 8}, 4, 2000, grid, RowTelemetry.EMPTY);
        data.addWindowSegment(null, 8, 2, "A");
        data.addDelta(new long[]{5, 5}, 1, 3000, new double[]{1, 2}, RowTelemetry.EMPTY);
        data.addWindowSegment(null, 8, 3, "B");
        data.addDelta(new long[]{7, 7}, 1, 4000, grid, RowTelemetry.EMPTY);

        AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
        assertArrayEquals(new double[]{2.8, 2.4}, page.averageSpectrum(0, 0, 1, 0), 1e-6);
        assertNull(page.averageSpectrum(1, 0, 2, 0));
        AtomSpectraSpectrogramData.Snapshot.Average first = page.average(0, 0, 0, 0);
        AtomSpectraSpectrogramData.Snapshot.Average second = page.average(1, 0, 1, 0);
        AtomSpectraSpectrogramData.Snapshot.Average third = page.average(2, 0, 2, 0);
        AtomSpectraSpectrogramData.Snapshot.Average fourth = page.average(3, 0, 3, 0);
        assertTrue(page.comparable(first, second));
        assertFalse(page.comparable(first, third));
        assertFalse(page.comparable(first, fourth));
        assertFalse(page.comparable(first, null));

        AtomSpectraSpectrogramData different = new AtomSpectraSpectrogramData();
        different.addWindowSegment(null, 8, 0, "A");
        different.addDelta(new long[]{2, 4}, 1, 1000, grid, RowTelemetry.EMPTY);
        different.addWindowSegment(null, 8, 1, "B");
        different.addDelta(new long[]{12, 8}, 4, 2000, grid, RowTelemetry.EMPTY);
        assertNull(different.takeSnapshot().averageSpectrum(0, 0, 1, 0));
    }
}
