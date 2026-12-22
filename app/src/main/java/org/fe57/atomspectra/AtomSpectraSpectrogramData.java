package org.fe57.atomspectra;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;

import org.fe57.atomspectra.AtomSpectraSpectrogramView.SelectionBound;

import java.util.Arrays;
import java.util.HashSet;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class AtomSpectraSpectrogramData {
    public static final AtomSpectraSpectrogramData instance = new AtomSpectraSpectrogramData();
    public static final int CHANNEL_COUNT = 1024;
    public static final int MAX_ROWS = 35000;

    // A segment groups rows recorded under a single base spectrum (calibration + device
    // info) and backing file. addDelta() always appends to the latest segment; a new
    // segment is only ever created explicitly via addSegment(), which appends rather than
    // replacing existing data.
    private static class Segment {
        private long baseDate;
        private final String baseSuffix;
        private final Uri spectrogramFileName;
        private final ArrayList<float[]> spectrogram = new ArrayList<>();
        private final ArrayList<Long> timestamps = new ArrayList<>();
        private final ArrayList<Float> durations = new ArrayList<>();
        private final ArrayList<MapPoint> mapPoints = new ArrayList<>();
        // Count of rows evicted from the front of this segment's in-memory arrays via
        // MAX_ROWS ring-buffer truncation. In-memory row 0 corresponds to file-local delta
        // index evictedRowCount, not 0, once eviction has happened - callers translating an
        // in-memory row position back into a file-local delta index (e.g. export) must add
        // this offset.
        private long evictedRowCount;
        private long fileStart;
        private int version;
        private String detector = "";
        private final ArrayList<Grid> grids = new ArrayList<>();
        private final ArrayList<RowTelemetry> telemetry = new ArrayList<>();
        private final ArrayList<Long> identities = new ArrayList<>();

        private Segment(Spectrum baseSpectrum, Uri spectrogramFileName) {
            baseDate = baseSpectrum == null ? 0 : baseSpectrum.getSpectrumDate();
            baseSuffix = baseSpectrum == null ? "" : baseSpectrum.getSuffix();
            this.spectrogramFileName = spectrogramFileName;
        }

        private int rowCount() {
            return this.spectrogram.size();
        }

    }

    private static final class Grid {
        final int channels;
        final double[] coefficients;
        Grid(int channels, double[] coefficients) {
            this.channels = channels;
            this.coefficients = coefficients.clone();
        }
        boolean matches(int n, double[] c) {
            return channels == n && Arrays.equals(coefficients, c);
        }
    }

    private SpectrogramArchive archive;
    private long firstRow;
    private int limit = windowLimit();

    static int windowLimit() {
        Runtime rt = Runtime.getRuntime();
        long free = rt.maxMemory() - (rt.totalMemory() - rt.freeMemory());
        // Retain heap for the old view, bitmap tiles, chart buffers, map and decoder.
        long budget = (free - 16L * 1024 * 1024) / 2;
        return (int) Math.max(0, Math.min(MAX_ROWS, budget / (CHANNEL_COUNT * 4 + 1024)));
    }

    SpectrogramArchive archive() {
        synchronized (spectrogramSync) { return archive; }
    }

    boolean moveWindow(AtomSpectraSpectrogramData loaded, SpectrogramArchive source, long start) {
        synchronized (spectrogramSync) {
            if (source == null || archive != source) return false;
            replace(loaded, source, start);
            return true;
        }
    }

    void replace(AtomSpectraSpectrogramData loaded, SpectrogramArchive source, long start) {
        synchronized (spectrogramSync) {
            if (archive != source) {
                releaseSegments();
                recordingId = loaded.recordingId;
            }
            segments.clear();
            segments.addAll(loaded.segments);
            selectionShifts.clear();
            archive = source;
            firstRow = start;
            limit = loaded.limit;
        }
    }

    void setLimit(int rows) { limit = rows; }

    private final Object spectrogramSync = new Object();
    private final ArrayList<Segment> segments = new ArrayList<>();

    public static final int SHIFT_SEGMENT_DROPPED = -1;
    private final ArrayList<Integer> selectionShifts = new ArrayList<>();

    private volatile String recordingId = java.util.UUID.randomUUID().toString();

    public static void notifyUpdated(Context context) {
        context.sendBroadcast(new Intent(Constants.ACTION.ACTION_SPECTROGRAM_UPDATED).setPackage(Constants.PACKAGE_NAME));
    }

    public String getRecordingId() {
        return recordingId;
    }

    public Uri getSpectrogramFileName() {
        synchronized (spectrogramSync) {
            Segment last = lastSegment();
            return last == null ? null : last.spectrogramFileName;
        }
    }

    /**
     * Starts a new segment with its own base spectrum (calibration + device info) and
     * backing file. A new recording replaces an imported window. Subsequent
     * segments append to the current recording.
     */
    void addSegment(Spectrum baseSpectrum, Uri spectrogramFileName, String detector) {
        synchronized (spectrogramSync) {
            if (archive != null) clear();
            // An empty segment is only the pending baseline. Repeated resets
            // must not retain an unbounded history of baselines.
            if (lastSegment() != null && lastSegment().rowCount() == 0)
                retire(segments.remove(segments.size() - 1));
            if (segments.isEmpty()) limit = Math.max(1, windowLimit());
            Segment segment = new Segment(baseSpectrum, spectrogramFileName);
            segment.detector = detector;
            segment.version = 8;
            segments.add(segment);
        }
    }

    void addWindowSegment(Uri uri, int version, long offset) {
        addWindowSegment(uri, version, offset, "");
    }

    void addWindowSegment(Uri uri, int version, long offset, String detector) {
        Segment segment = new Segment(null, uri);
        segment.detector = detector;
        segment.version = version;
        segment.fileStart = offset;
        segments.add(segment);
    }

    private Segment lastSegment() {
        return segments.isEmpty() ? null : segments.get(segments.size() - 1);
    }

    void addRow(SpectrogramReader.Row row, boolean indexed) {
        // Imported windows never evict rows while loading. Record the start
        // of the first displayed interval, even when it is a mid-file slice.
        if (lastSegment().rowCount() == 0) lastSegment().baseDate = row.startMillis;
        addDelta(row.counts, SpectrogramReader.seconds(row.micros), row.millis, row.calibration,
                row.telemetry, indexed ? row.identity : null);
    }

    void addDelta(long[] channels, double duration, long timestamp, double[] calibration, RowTelemetry telemetry) {
        addDelta(channels, duration, timestamp, calibration, telemetry, null);
    }

    private void addDelta(long[] channels, double duration, long timestamp,
                          double[] calibration, RowTelemetry telemetry, Long identity) {
        int n = channels.length;
        int m = Math.min(CHANNEL_COUNT, n);
        if (m == 0 || duration < 0) throw new IllegalArgumentException("Invalid spectrum");
        float[] rates = new float[m];
        long total = 0;
        for (int k = 0, i = 0; k < m; k++) {
            long sum = 0;
            int end = (k + 1) * n / m;
            while (i < end) sum += channels[i++];
            rates[k] = duration == 0 ? 0 : (float) (sum / duration);
            total += sum;
        }
        MapPoint point = new MapPoint(telemetry.latitude, telemetry.longitude, total, timestamp, duration);
        synchronized (spectrogramSync) {
            Segment current = lastSegment();
            if (current == null) throw new IllegalStateException("Missing spectrogram segment");
            Grid grid = current.grids.isEmpty() ? null : current.grids.get(current.grids.size() - 1);
            if (grid == null || !grid.matches(n, calibration)) grid = new Grid(n, calibration);
            current.grids.add(grid);
            current.identities.add(identity);
            current.telemetry.add(telemetry);
            current.spectrogram.add(rates);
            current.durations.add((float) duration);
            current.timestamps.add(timestamp);
            current.mapPoints.add(point);
            while (rowCountLocked() > limit) removeOldestRowLocked();
        }
    }

    // Removes the single globally-oldest row (always row 0 of the first segment, since
    // segments are appended in time order). Drops the first segment entirely once it runs
    // out of rows, unless it is the only (i.e. current) segment.
    private void removeOldestRowLocked() {
        Segment oldest = segments.get(0);
        if (oldest.rowCount() == 0) {
            retire(segments.remove(0));
            selectionShifts.add(SHIFT_SEGMENT_DROPPED);
            return;
        }
        firstRow++;
        oldest.grids.remove(0);
        oldest.telemetry.remove(0);
        oldest.identities.remove(0);
        oldest.spectrogram.remove(0);
        oldest.durations.remove(0);
        oldest.baseDate = oldest.timestamps.remove(0);
        oldest.mapPoints.remove(0);
        oldest.evictedRowCount++;

        int last = selectionShifts.size() - 1;
        if (last >= 0 && selectionShifts.get(last) > 0) {
            selectionShifts.set(last, selectionShifts.get(last) + 1);
        } else {
            selectionShifts.add(1);
        }

        if (oldest.rowCount() == 0 && segments.size() > 1) {
            retire(segments.remove(0));
            selectionShifts.add(SHIFT_SEGMENT_DROPPED);
        }
    }

    public int rowCount() {
        synchronized (spectrogramSync) {
            return rowCountLocked();
        }
    }

    private int rowCountLocked() {
        int total = 0;
        for (Segment segment : segments) {
            total += segment.rowCount();
        }
        return total;
    }

    private void releaseSegments() {
        if (archive != null) archive.releaseImports();
        else for (Segment s : segments) retire(s);
    }

    private void retire(Segment s) {
        if (s.version > 0 && s.spectrogramFileName != null)
            SpectrogramStorage.release(new java.io.File(s.spectrogramFileName.getPath()));
    }

    public void clear() {
        synchronized (spectrogramSync) {
            releaseSegments();
            segments.clear();
            selectionShifts.clear();
            archive = null;
            firstRow = 0;
            this.recordingId = java.util.UUID.randomUUID().toString();
        }
    }

    public boolean hasCompletedSegments() {
        synchronized (spectrogramSync) {
            return segments.size() > 1;
        }
    }

    public void leaveOnlyLastSegment() {
        synchronized (spectrogramSync) {
            archive = null;
            firstRow = lastSegment() == null ? 0 : lastSegment().evictedRowCount;
            while (segments.size() > 1) {
                retire(segments.remove(0));
                selectionShifts.add(SHIFT_SEGMENT_DROPPED);
            }
        }
    }

    // immutable snapshot of one segment's data; must be created under spectrogramSync
    // so that spectrogram, timestamps and durations have the same rows
    public static final class SegmentData {
        private final long baseDate;
        private final String baseSuffix;
        private final Uri spectrogramFileName;
        private final long offset;
        private final int version;
        final String detector;
        private final List<Grid> grids;
        private final List<RowTelemetry> telemetry;
        private final List<Long> identities;

        public RowTelemetry getTelemetry(int row) { return telemetry.get(row); }

        private final List<float[]> spectrogram;
        private final List<Long> timestamps;
        private final List<Float> durations;

        private SegmentData(Segment segment) {
            baseDate = segment.baseDate;
            baseSuffix = segment.baseSuffix;
            this.spectrogramFileName = segment.spectrogramFileName;
            this.offset = segment.fileStart + segment.evictedRowCount;
            this.version = segment.version;
            this.detector = segment.detector;
            this.grids = new ArrayList<>(segment.grids);
            this.telemetry = new ArrayList<>(segment.telemetry);
            this.identities = new ArrayList<>(segment.identities);
            this.spectrogram = Collections.unmodifiableList(new ArrayList<>(segment.spectrogram));
            this.timestamps = Collections.unmodifiableList(new ArrayList<>(segment.timestamps));
            this.durations = Collections.unmodifiableList(new ArrayList<>(segment.durations));
        }

        public List<float[]> getSpectrogram() {
            return spectrogram;
        }

        public List<Long> getTimestamps() {
            return timestamps;
        }

        public List<Float> getDurations() {
            return durations;
        }

        public int getRowCount() {
            return spectrogram.size();
        }

        // Keep groups aligned to the original file when the page begins mid-bin.
        int timeBin(int row, int size) { return ((int) (offset % size) + row) / size; }
        int binStart(int bin, int size) { return Math.max(0, bin * size - (int) (offset % size)); }
        int binEnd(int bin, int size) {
            return Math.min(getRowCount() - 1, (bin + 1) * size - (int) (offset % size) - 1);
        }

        public long getStartTime() {
            return baseDate;
        }

        public long getEndTime() {
            return timestamps.isEmpty() ? getStartTime() : timestamps.get(timestamps.size() - 1);
        }
    }

    // Consistent state of all segments. Selection bounds are segment/row indices into this
    // snapshot, so everything derived from a selection must be computed from it, not from live data.
    public static final class Snapshot {
        private final List<SegmentData> segments;
        // shifts accumulated before this snapshot, in order of occurrence: SHIFT_SEGMENT_DROPPED,
        // or a positive count of rows removed from the first segment
        private final List<Integer> selectionShifts;

        private final long first, total;
        private final int columns;

        public long firstRow() { return first; }
        public long totalRows() { return total; }
        public int channelCount() { return columns; }

        private Snapshot(List<SegmentData> segments, List<Integer> selectionShifts, long first, long total) {
            this.first = first;
            this.total = total;
            int max = 0;
            for (SegmentData segment : segments)
                for (float[] row : segment.spectrogram) max = Math.max(max, row.length);
            columns = max;
            this.segments = Collections.unmodifiableList(segments);
            this.selectionShifts = Collections.unmodifiableList(selectionShifts);
        }

        public List<SegmentData> getSegments() {
            return segments;
        }

        public List<Integer> getSelectionShifts() {
            return selectionShifts;
        }

        public int rowCount() {
            int total = 0;
            for (SegmentData segment : segments) {
                total += segment.getRowCount();
            }
            return total;
        }

        long globalRow(SelectionBound bound) {
            if (bound == null || bound.segmentIndex < 0 || bound.segmentIndex >= segments.size()
                    || bound.rowIndex < 0 || bound.rowIndex >= segments.get(bound.segmentIndex).getRowCount())
                return -1;
            long index = first + bound.rowIndex;
            for (int i = 0; i < bound.segmentIndex; i++) index += segments.get(i).getRowCount();
            return index;
        }

        SelectionBound atRow(long index) {
            if (index < first) return null;
            long offset = index - first;
            for (int i = 0; i < segments.size(); i++) {
                int count = segments.get(i).getRowCount();
                if (offset < count) return new SelectionBound(i, (int) offset);
                offset -= count;
            }
            return null;
        }

        String firstSuffix() {
            return segments.isEmpty() ? "" : segments.get(0).baseSuffix;
        }

        boolean canBinRows(int size) {
            if (size <= 1) return true;
            for (SegmentData segment : segments) {
                for (int i = 0; i < segment.getRowCount(); i++) {
                    if (segment.durations.get(i) <= 0 ||
                            (i > 0 && segment.timeBin(i, size) == segment.timeBin(i - 1, size)
                                    && segment.grids.get(i) != segment.grids.get(i - 1)))
                        return false;
                }
            }
            return true;
        }

        static final class Average {
            final double[] rates;
            final int segment, row;

            Average(double[] rates, int segment, int row) {
                this.rates = rates;
                this.segment = segment;
                this.row = row;
            }
        }

        public double[] averageSpectrum(int bound1Segment, int bound1Row, int bound2Segment, int bound2Row) {
            Average average = average(bound1Segment, bound1Row, bound2Segment, bound2Row);
            return average == null ? null : average.rates;
        }

        Average average(int bound1Segment, int bound1Row, int bound2Segment, int bound2Row) {
            int rowCount = rowCount();
            if (rowCount == 0) {
                return null;
            }

            int fromSegment = Math.max(0, Math.min(bound1Segment, bound2Segment));
            int toSegment = Math.min(segments.size() - 1, Math.max(bound1Segment, bound2Segment));
            if (fromSegment > toSegment) {
                // TODO: throw?
                return null;
            }

            int fromRow;
            int toRow;
            if (fromSegment == toSegment) {
                SegmentData segment = segments.get(fromSegment);
                fromRow = Math.max(0, Math.min(bound1Row, bound2Row));
                toRow = Math.min(segment.getRowCount() - 1, Math.max(bound1Row, bound2Row));
                if (fromRow > toRow) {
                    // TODO: throw?
                    return null;
                }
            } else {
                SegmentData from = segments.get(fromSegment);
                fromRow = Math.max(0, fromSegment == bound1Segment ? bound1Row : bound2Row);
                fromRow = Math.min(from.getRowCount() - 1, fromRow);

                SegmentData to = segments.get(toSegment);
                toRow = Math.max(0, toSegment == bound1Segment ? bound1Row : bound2Row);
                toRow = Math.min(to.getRowCount() - 1, toRow);
            }

            Grid scale = null;
            int scaleSegment = -1, scaleRow = -1;
            String detector = null;
            double[] result = null;
            double totalDuration = 0;
            for (int s = fromSegment; s <= toSegment; s++) {
                SegmentData segment = segments.get(s);
                if (segment.getRowCount() == 0) {
                    continue;
                }

                int fromSegmentRow = s == fromSegment
                        ? fromRow
                        : 0;
                fromSegmentRow = Constants.MinMax(fromSegmentRow, 0, segment.getRowCount() - 1);

                int toSegmentRow = s == toSegment
                        ? toRow
                        : segment.getRowCount() - 1;
                toSegmentRow = Constants.MinMax(toSegmentRow, 0, segment.getRowCount() - 1);

                HashSet<Long> seen = new HashSet<>();
                for (int i = fromSegmentRow; i <= toSegmentRow; i++) {
                    Long id = segment.identities.get(i);
                    if (id != null && !seen.add(id)) continue;
                    if (segment.durations.get(i) <= 0) continue;
                    Grid g = segment.grids.get(i);
                    if (scale == null) {
                        scale = g;
                        result = new double[Math.min(g.channels, CHANNEL_COUNT)];
                        scaleSegment = s;
                        scaleRow = i;
                        detector = segment.detector;
                    }
                    if (!java.util.Objects.equals(detector, segment.detector)) return null;
                    if (scale != g && !scale.matches(g.channels, g.coefficients)) return null;
                    double duration = segment.durations.get(i);
                    float[] row = segment.spectrogram.get(i);
                    totalDuration += duration;
                    for (int k = 0; k < row.length; k++) {
                        result[k] += row[k] * duration;
                    }
                }
            }

            if (totalDuration <= 0) {
                return null;
            }

            for (int k = 0; k < result.length; k++) {
                result[k] /= totalDuration;
            }

            return new Average(result, scaleSegment, scaleRow);
        }

        boolean sameGrid(int s, int r, int other, int index) {
            Grid a = segments.get(s).grids.get(r);
            Grid b = segments.get(other).grids.get(index);
            return a.matches(b.channels, b.coefficients);
        }

        public boolean hasCalibration(int segment, int row) {
            return segments.get(segment).grids.get(row).coefficients.length >= 2;
        }

        public int originalChannel(int segment, int row, int bin) {
            int n = segments.get(segment).grids.get(row).channels;
            int m = Math.min(n, CHANNEL_COUNT);
            return (Math.min(m - 1, bin) + 1) * n / m - 1;
        }

        public int binForChannel(int segment, int row, int channel) {
            int n = segments.get(segment).grids.get(row).channels;
            return ((Math.max(0, Math.min(channel, n - 1)) + 1) * Math.min(n, CHANNEL_COUNT) - 1) / n;
        }

        public double channelToEnergy(int segment, int row, int bin) {
            return energy(segment, row, originalChannel(segment, row, bin));
        }

        double energy(int segment, int row, int x) {
            double[] c = segments.get(segment).grids.get(row).coefficients;
            if (c.length < 2) return x;
            double y = 0;
            for (int i = c.length - 1; i >= 0; i--) y = y * x + c[i];
            return y;
        }

        /**
         * Resolves a selection range into an ordered list of per-segment file ranges, one entry
         * per segment overlapping it. A selection spanning a gap therefore yields multiple
         * entries, each pointing at a different segment's own backing file with that segment's
         * local delta indices. Segments are walked in chronological order, so the returned list
         * is chronologically ordered. Returns an empty list if there is no data or an
         * empty/invalid range.
         */
        public List<SegmentExportRange> resolveExportRanges(int bound1Segment, int bound1Row, int bound2Segment, int bound2Row) {
            List<SegmentExportRange> ranges = new ArrayList<>();

            int rowCount = rowCount();
            if (rowCount == 0) {
                return ranges;
            }

            int fromSegment = Math.max(0, Math.min(bound1Segment, bound2Segment));
            int toSegment = Math.min(segments.size() - 1, Math.max(bound1Segment, bound2Segment));
            if (fromSegment > toSegment) {
                // TODO: throw?
                return ranges;
            }

            int fromRow;
            int toRow;
            if (fromSegment == toSegment) {
                SegmentData segment = segments.get(fromSegment);
                fromRow = Math.max(0, Math.min(bound1Row, bound2Row));
                toRow = Math.min(segment.getRowCount() - 1, Math.max(bound1Row, bound2Row));
                if (fromRow > toRow) {
                    // TODO: throw?
                    return ranges;
                }
            } else {
                SegmentData from = segments.get(fromSegment);
                fromRow = Math.max(0, fromSegment == bound1Segment ? bound1Row : bound2Row);
                fromRow = Math.min(from.getRowCount() - 1, fromRow);

                SegmentData to = segments.get(toSegment);
                toRow = Math.max(0, toSegment == bound1Segment ? bound1Row : bound2Row);
                toRow = Math.min(to.getRowCount() - 1, toRow);
            }

            for (int s = fromSegment; s <= toSegment; s++) {
                SegmentData segment = segments.get(s);
                int fromSegmentRow = s == fromSegment
                        ? fromRow
                        : 0;
                int toSegmentRow = s == toSegment
                        ? toRow
                        : segment.getRowCount() - 1;
                if (segment.getRowCount() > 0) {
                    fromSegmentRow = Constants.MinMax(fromSegmentRow, 0, segment.getRowCount() - 1);
                    toSegmentRow = Constants.MinMax(toSegmentRow, 0, segment.getRowCount() - 1);
                    ranges.add(new SegmentExportRange(segment.spectrogramFileName, segment.version,
                            fromSegmentRow + segment.offset, toSegmentRow + segment.offset));
                }
            }

            return ranges;
        }
    }

    // slice of a single segment's own backing file, expressed in file indices
    public static final class SegmentExportRange {
        public final Uri spectrogramFileName;
        public final long fileFromDelta;
        public final long fileToDelta;

        final int version;

        private SegmentExportRange(Uri spectrogramFileName, int version, long fileFromDelta, long fileToDelta) {
            this.version = version;
            this.spectrogramFileName = spectrogramFileName;
            this.fileFromDelta = fileFromDelta;
            this.fileToDelta = fileToDelta;
        }
    }

    // Takes the selection shifts accumulated since the previous call, so only the owner of the
    // selection (the spectrogram activity) may call it; the shifts must be applied to the
    // selection before using it with this snapshot.
    public Snapshot takeSnapshot() {
        synchronized (spectrogramSync) {
            List<SegmentData> segmentsData = new ArrayList<>(segments.size());
            for (Segment segment : segments) {
                segmentsData.add(new SegmentData(segment));
            }
            List<Integer> shifts = new ArrayList<>(selectionShifts);
            selectionShifts.clear();
            return new Snapshot(segmentsData, shifts, firstRow, archive == null ? firstRow + rowCountLocked() : archive.total);
        }
    }

    /**
     * True if any retained spectrogram row has usable map coordinates.
     */
    public boolean hasLocatedRows() {
        synchronized (spectrogramSync) {
            for (Segment segment : segments) {
                for (MapPoint point : segment.mapPoints) {
                    if (point.durationSeconds > 0 && MapHelper.isFiniteInRange(point.latitude, point.longitude)) {
                        return true;
                    }
                }
            }
            return false;
        }
    }

    /**
     * Immutable map track snapshot for the map activity. Chronological runs of valid
     * points only; a new run starts at each spectrogram segment boundary and after any
     * row without a valid location.
     */
    public MapTrackSnapshot getMapSnapshot() {
        synchronized (spectrogramSync) {
            List<List<MapPoint>> tracks = new ArrayList<>();
            List<MapPoint> currentTrack = null;

            for (Segment segment : segments) {
                // Segment boundaries always break the track.
                currentTrack = null;
                for (MapPoint point : segment.mapPoints) {
                    if (point.durationSeconds <= 0 || !MapHelper.isFiniteInRange(point.latitude, point.longitude)) {
                        currentTrack = null;
                        continue;
                    }
                    if (currentTrack == null) {
                        currentTrack = new ArrayList<>();
                        tracks.add(currentTrack);
                    }
                    currentTrack.add(point);
                }
            }

            // Each archive page has its own extent, unlike a growing live track.
            String mapId = archive == null ? recordingId : recordingId + "/" + firstRow;
            return new MapTrackSnapshot(mapId, tracks);
        }
    }

    /**
     * Immutable spectrogram map payload: recording id plus chronological track runs.
     */
    public static final class MapTrackSnapshot {
        public final String recordingId;
        /**
         * Each inner list is one uninterrupted run of valid {@link MapPoint}s.
         */
        public final List<List<MapPoint>> tracks;

        private MapTrackSnapshot(String recordingId, List<List<MapPoint>> tracks) {
            this.recordingId = recordingId;
            List<List<MapPoint>> frozenTracks = new ArrayList<>(tracks.size());
            for (List<MapPoint> track : tracks) {
                frozenTracks.add(Collections.unmodifiableList(new ArrayList<>(track)));
            }
            this.tracks = Collections.unmodifiableList(frozenTracks);
        }

        public boolean isEmpty() {
            return tracks.isEmpty();
        }
    }
}
