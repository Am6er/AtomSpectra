package org.fe57.atomspectra;

import org.junit.Test;

import java.io.File;
import java.lang.reflect.Field;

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
}
