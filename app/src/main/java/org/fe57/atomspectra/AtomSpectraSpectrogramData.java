package org.fe57.atomspectra;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;

import org.fe57.atomspectra.AtomSpectraSpectrogramView.SelectionBound;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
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
        private int stride = 1, rawRows;
        private final ArrayList<Long> binStarts = new ArrayList<>();
        private int version;
        private String detector = "";
        private final ArrayList<SpectrogramBand.Rates> chart = new ArrayList<>();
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
    private int limit = MAX_ROWS;

    // Writers always append to segments. A historical view never replaces the live tail.
    private AtomSpectraSpectrogramData detached;
    private Snapshot cached;
    private Snapshot held;
    private Snapshot prepared;
    private long detachedStart;

    SpectrogramFrame prepare(int channelBin, int timeBin) {
        Snapshot page = prepared != null ? prepared : takeSnapshot();
        SpectrogramFrame frame = page.frame(channelBin, page.canBinRows(timeBin) ? timeBin : 1);
        prepared = page;
        return frame;
    }

    // onNewRecording resets both axes and the projection. Build that exact frame
    // before publication, without changing the state of the still-visible file.
    SpectrogramFrame prepareForOpen() {
        Snapshot page = takeSnapshot();
        SpectrogramFrame frame = new SpectrogramFrame(page, 1, 1, SpectrogramProjection.ORIGINAL);
        page.installFrame(frame);
        prepared = page;
        return frame;
    }

    void hold(Snapshot current) {
        synchronized (spectrogramSync) {
            if (current != null && current.source == archive && archive != null && archive.live && detached == null)
                held = current;
        }
    }

    static int windowLimit() { return SpectrogramMemory.rows(); }

    boolean followsTail() {
        synchronized (spectrogramSync) { return detached == null && held == null; }
    }

    long tailStart() {
        synchronized (spectrogramSync) { return firstRow; }
    }

    // Detached pages are immutable once published. The recorder only mutates segments
    // on the owning model, which must never escape to a background reader.
    AtomSpectraSpectrogramData historyPage(SpectrogramArchive source) {
        synchronized (spectrogramSync) { return archive == source ? detached : null; }
    }

    void followTail() {
        synchronized (spectrogramSync) { detached = null; held = null; cached = null; }
    }

    // A zoomed-out view can reveal rows added after hold(). Only replace the
    // page in place if its origin is still present in the live buffer.
    boolean releaseShortPage(Snapshot page) {
        synchronized (spectrogramSync) {
            if (archive == null || archive != page.source || !archive.live || firstRow != 0
                    || page.firstRow() != 0 || (held == null && detached == null)) return false;
            followTail();
            return true;
        }
    }

    Snapshot snapshotForDisplay(boolean follow) {
        synchronized (spectrogramSync) {
            Snapshot page = takeSnapshot();
            // A drag or seek can reach the end on a frozen page. Keep its scale and
            // contents until a new row actually arrives, then resume the live window.
            if (follow && archive != null && archive.live
                    && page.firstRow() + page.rowCount() < page.totalRows()) {
                followTail();
                return takeSnapshot();
            }
            return page;
        }
    }

    SpectrogramArchive.Range takeMapRange() {
        synchronized (spectrogramSync) {
            if (archive == null || archive.total == 0 || archive.failure != null) return null;
            SpectrogramUIViewState state = SpectrogramUIViewState.instance;
            if (state.fgSelected && recordingId.equals(state.recordingId)) {
                Snapshot s = takeSnapshot();
                return s.range(state.fgLeftBound, state.fgRightBound);
            }
            return archive.range(0, archive.total - 1);
        }
    }

    void interrupted(File file) {
        synchronized (spectrogramSync) {
            if (archive != null && archive.live && !archive.parts.isEmpty()
                    && archive.parts.get(archive.parts.size() - 1).file.equals(file)) {
                // A restart must first re-open the file to establish its actual durable boundary.
                archive.live = false;
                archive.incomplete = true;
            }
        }
    }

    void startPart(Context context, Spectrum base, Uri uri, String detector, String seriesId) throws IOException {
        startPart(context, base, uri, detector, seriesId, null);
    }

    void startPart(Context context, Spectrum base, Uri uri, String detector, String seriesId, File pausedTail)
            throws IOException {
        SpectrogramMemory.configure(context);
        synchronized (spectrogramSync) {
            SpectrogramArchive.Part previous = archive == null ? null : archive.tail();
            boolean sameDevice = previous != null && archive.live && previous.detector.equals(detector);
            boolean join = sameDevice && pausedTail != null && previous.file.equals(pausedTail)
                    && archive.total > 0 && seriesId == null;
            // A manually opened archive is a view, not a paused or interrupted writer.
            // Keep its ownership and pending verification, but never reuse its catalog ID.
            boolean opened = previous != null && !archive.live && archive.tailSeries == null
                    && archive.failure == null && archive.total > 0 && seriesId == null;
            if (archive != null && !opened && !join && (!sameDevice || seriesId == null
                    || !seriesId.equals(archive.tailSeries))) clear();
            File file = new File(uri.getPath());
            String physical = seriesId != null ? seriesId : join || opened ? java.util.UUID.randomUUID().toString() : recordingId;
            SpectrogramCatalog.register(context, file, physical);
            if (opened) {
                // Only an ungrouped page ending at the last row can grow in place.
                // Keep other pages visible while the recorder starts a separate raw buffer.
                if (firstRow + rowCountLocked() != archive.total || takeSnapshot().stride() != 1) {
                    held = takeSnapshot();
                    segments.clear();
                    firstRow = archive.total;
                    prepared = null;
                }
                archive.live = true;
            } else if (archive == null) {
                archive = new SpectrogramArchive();
                archive.live = true;
                archive.id = recordingId = physical;
            }
            archive.tailSeries = physical;
            archive.append(new SpectrogramArchive.Part(file, detector, base.getDataArray().length, 0));
            addSegment(base, uri, detector);
        }
    }

    static final class ResumePage {
        final SpectrogramArchive history;
        final AtomSpectraSpectrogramData page;
        final long first, lastTicks;

        ResumePage(SpectrogramArchive history, AtomSpectraSpectrogramData page, long first, long lastTicks) {
            this.history = history;
            this.page = page;
            this.first = first;
            this.lastTicks = lastTicks;
        }
    }

    static ResumePage prepareResume(Context context, List<File> parts, String seriesId, String detector,
                                    File staged) throws IOException {
        SpectrogramMemory.configure(context);
        SpectrogramArchive history = new SpectrogramArchive();
        history.id = history.tailSeries = seriesId;
        history.live = true;
        CancellationToken token = new CancellationToken();
        for (int i = 0; i < parts.size() - 1; i++) {
            File prior = parts.get(i);
            history.append(new SpectrogramArchive.Part(prior, SpectrogramReader.version(prior),
                    token, ignored -> {}, null, true, detector));
        }
        File file = staged == null ? parts.get(parts.size() - 1) : SpectrogramCatalog.recoveryTarget(context, staged);
        long lastTicks;
        try (aswf8.AswfReader reader = SpectrogramDirect.read(staged == null ? file : staged, false, false)) {
            if (!detector.equals(SpectrogramRecovery.nativeIdentity(reader)))
                throw new IOException(context.getString(R.string.spg_resume_unavailable));
            // Once the catalog changes the original path no longer owns this series.
            long count = reader.rowCount();
            lastTicks = count > 0 ? reader.readRow(count - 1).endTicks : 0;
            history.append(new SpectrogramArchive.Part(file, detector, reader.channels(), count));
        }
        int rows = Math.max(1, windowLimit());
        long first = Math.max(0, history.total - rows);
        AtomSpectraSpectrogramData tail = history.window(first, rows, token, ignored -> {}, null, staged, detector);
        if (history.tail().count == 0) tail.addWindowSegment(Uri.fromFile(file), 8, 0, detector);
        return new ResumePage(history, tail, first, lastTicks);
    }

    void resumePart(Context context, File file, String detector, long existingRows, String seriesId)
            throws IOException {
        String id = seriesId == null ? java.util.UUID.randomUUID().toString() : seriesId;
        SpectrogramCatalog.register(context, file, id);
        List<File> parts = SpectrogramCatalog.files(context, id);
        if (parts.isEmpty() || !file.equals(parts.get(parts.size() - 1))) throw new IOException("ASWF history changed");
        ResumePage prepared = prepareResume(context, parts, id, detector, null);
        if (prepared.history.tail().count != existingRows) throw new IOException("ASWF history changed");
        resumePart(context, prepared);
    }

    void resumePart(Context context, ResumePage prepared) {
        if (prepared.history.parts.size() > 1)
            SpectrogramOverview.prepare(context.getApplicationContext(), prepared.history);
        replace(prepared.page, prepared.history, prepared.first);
    }

    SpectrogramArchive archive() {
        synchronized (spectrogramSync) { return archive; }
    }

    boolean moveWindow(AtomSpectraSpectrogramData loaded, SpectrogramArchive source, long start) {
        synchronized (spectrogramSync) {
            if (source == null || archive != source) return false;
            if (source.live) {
                held = null;
                detached = loaded;
                detachedStart = start;
                cached = null;
            } else replace(loaded, source, start);
            return true;
        }
    }

    void replace(AtomSpectraSpectrogramData loaded, SpectrogramArchive source, long start) {
        synchronized (spectrogramSync) {
            if (archive != source) {
                releaseSegments();
                recordingId = source == null ? loaded.recordingId : source.id;
            }
            cached = null;
            detached = null;
            held = null;
            prepared = null;
            segments.clear();
            segments.addAll(loaded.segments);
            selectionShifts.clear();
            archive = source;
            firstRow = start;
            // An imported page is immutable. Reuse the segment lists and grid
            // collected by the worker, binding file coordinates only on publication.
            if (source != null && !source.live && loaded.prepared != null) {
                cached = new Snapshot(loaded.prepared, start, source.total, source);
            } else prepared = loaded.prepared;
            limit = loaded.limit;
        }
    }

    void trimTail() {
        synchronized (spectrogramSync) {
            if (archive == null || !archive.live) return;
            limit = Math.max(1, windowLimit());
            while (rowCountLocked() > limit) removeOldestRowLocked();
            cached = null;
        }
    }

    void setLimit(int rows) {
        if (rows < 0) throw new IllegalArgumentException("Negative spectrogram row limit");
        limit = rows;
    }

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
     * backing file. startPart handles any transition from an imported view first.
     */
    void addSegment(Spectrum baseSpectrum, Uri spectrogramFileName, String detector) {
        synchronized (spectrogramSync) {
            if (archive != null && !archive.live) clear();
            cached = null;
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

    void addBin(int stride, long[] counts, double seconds, double[] grid, long start, long end,
                RowTelemetry last, double dose, double compensated, boolean gap, int rows,
                float[] peaks, float lastPeakWithoutTail, double peakCps, int peakOffset) {
        Segment s = lastSegment();
        if (s.rowCount() == 0) s.baseDate = start;
        limit = Integer.MAX_VALUE;
        s.stride = stride;
        s.rawRows += rows;
        addDelta(counts, null, 0, seconds, end, grid, last, null, gap, start, dose, compensated,
                peaks, lastPeakWithoutTail, peakCps, peakOffset);
    }

    // Display groups are immutable after construction. A shifted page can share the
    // spectra and metadata of its overlap, but owns its own row lists and file offsets.
    void appendBins(AtomSpectraSpectrogramData source, int first, int end) {
        appendBins(source.lastSegment(), first, end);
    }

    // Only whole groups are stable while a file grows. Re-read the last
    // incomplete group including its preceding timestamp, even across eviction.
    long reuseGroups(AtomSpectraSpectrogramData previous, long from, long to, int bin) {
        if (previous == null || from % bin != 0) return from;
        Segment dst = lastSegment();
        for (Segment src : previous.segments) {
            if (src.stride != bin || !src.spectrogramFileName.equals(dst.spectrogramFileName)
                    || src.fileStart > from || src.fileStart % bin != 0) continue;
            long stop = Math.min(to, src.fileStart + src.rawRows);
            stop -= stop % bin;
            if (stop <= from) return from;
            appendBins(src, (int) ((from - src.fileStart) / bin), (int) ((stop - src.fileStart) / bin));
            return stop;
        }
        return from;
    }

    private void appendBins(Segment src, int first, int end) {
        Segment dst = lastSegment();
        if (dst.rowCount() == 0) dst.baseDate = first == 0 ? src.baseDate : src.binStarts.get(first);
        limit = Integer.MAX_VALUE;
        dst.stride = src.stride;
        dst.rawRows += src.stride == 1 ? end - first :
                Math.min(src.rawRows, end * src.stride) - first * src.stride;
        dst.binStarts.addAll(src.binStarts.subList(first, end));
        dst.spectrogram.addAll(src.spectrogram.subList(first, end));
        dst.timestamps.addAll(src.timestamps.subList(first, end));
        dst.durations.addAll(src.durations.subList(first, end));
        dst.mapPoints.addAll(src.mapPoints.subList(first, end));
        dst.chart.addAll(src.chart.subList(first, end));
        // The previous row is deliberately unknown at a raw window's left edge.
        // Other joins retain the gap determined from the preceding file timestamp.
        if (src.stride == 1 && dst.chart.size() == end - first && dst.chart.get(0).gap)
            dst.chart.set(0, dst.chart.get(0).withoutGap());
        dst.grids.addAll(src.grids.subList(first, end));
        dst.telemetry.addAll(src.telemetry.subList(first, end));
        dst.identities.addAll(src.identities.subList(first, end));
    }

    void addRow(SpectrogramReader.Row row, boolean indexed) {
        Segment segment = lastSegment();
        long previous = segment.timestamps.isEmpty() ? 0 : segment.timestamps.get(segment.rowCount() - 1);
        addRow(row, indexed, previous);
    }

    void addRow(SpectrogramReader.Row row, boolean indexed, long previous) {
        // Imported windows never evict rows while loading. Record the start
        // of the first displayed interval, even when it is a mid-file slice.
        Segment segment = lastSegment();
        if (segment.rowCount() == 0) segment.baseDate = row.startMillis;
        addDelta(row.counts, row.nonzero, row.size, SpectrogramReader.seconds(row.micros), row.millis,
                row.calibration, row.telemetry, indexed ? row.identity : null, row.gapAfter(previous),
                row.startMillis, Double.NaN, Double.NaN, null, 0, 0, 0);
    }

    void addDelta(long[] channels, double duration, long timestamp, double[] calibration, RowTelemetry telemetry) {
        addDelta(channels, duration, timestamp, calibration, telemetry, null, false, 0);
    }

    void addDelta(long[] channels, double duration, long timestamp, double[] calibration, RowTelemetry telemetry,
                  long start) {
        addDelta(channels, duration, timestamp, calibration, telemetry, null, false, start);
    }

    private void addDelta(long[] channels, double duration, long timestamp,
                          double[] calibration, RowTelemetry telemetry, Long identity, boolean gap, long start) {
        addDelta(channels, null, 0, duration, timestamp, calibration, telemetry, identity, gap, start,
                Double.NaN, Double.NaN, null, 0, 0, 0);
    }

    private void addDelta(long[] channels, int[] nonzero, int size, double duration, long timestamp,
                          double[] calibration, RowTelemetry telemetry, Long identity, boolean gap, long start,
                          double dose, double compensated, float[] peaks, float lastPeakWithoutTail,
                          double peakCps, int peakOffset) {
        int n = channels.length;
        int m = Math.min(CHANNEL_COUNT, n);
        if (m == 0 || duration < 0) throw new IllegalArgumentException("Invalid spectrum");
        float[] rates = new float[m];
        float lastGroupWithoutTail = 0;
        long total = 0;
        // scanRange lends sorted nonzero indices. Jump straight to each occupied
        // display bin. Dense, live and pre-binned rows retain the sequential loop.
        boolean sparse = nonzero != null && size < m;
        for (int k = 0, i = 0; k < m; k++) {
            if (sparse) {
                if (i == size) break;
                // Inverse of floor((k + 1) * n / m), including unequal bin widths.
                k = (int) (((nonzero[i] + 1L) * m - 1) / n);
            }
            long sum = 0;
            int end = (k + 1) * n / m;
            if (sparse) {
                while (i < size && nonzero[i] < end) sum += channels[nonzero[i++]];
            } else {
                while (i < end) sum += channels[i++];
            }
            rates[k] = duration == 0 ? 0 : (float) (sum / duration);
            if (k == m - 1 && duration > 0) {
                // Subtract in integer space, before a large overflow channel can round away its neighbours.
                lastGroupWithoutTail = n > 1 ? (float) ((sum - channels[n - 1]) / duration) : rates[k];
            }
            total += sum;
        }
        MapPoint point = new MapPoint(telemetry.latitude, telemetry.longitude, total, timestamp, duration);
        synchronized (spectrogramSync) {
            Segment current = lastSegment();
            if (current == null) throw new IllegalStateException("Missing spectrogram segment");
            Grid grid = current.grids.isEmpty() ? null : current.grids.get(current.grids.size() - 1);
            if (grid == null || !grid.matches(n, calibration)) grid = new Grid(n, calibration);
            current.grids.add(grid);
            current.chart.add(new SpectrogramBand.Rates(total, duration, channels, calibration, gap,
                    lastGroupWithoutTail, peaks, lastPeakWithoutTail, peakCps, peakOffset, dose, compensated));
            current.identities.add(identity);
            current.telemetry.add(telemetry);
            current.spectrogram.add(rates);
            current.durations.add((float) duration);
            current.timestamps.add(timestamp);
            current.binStarts.add(start);
            current.mapPoints.add(point);
            if (detached == null) cached = null;
            prepared = null;
            if (archive != null && archive.live) {
                archive.advance();
                limit = Math.max(1, windowLimit());
            }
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
        oldest.chart.remove(0);
        oldest.telemetry.remove(0);
        oldest.identities.remove(0);
        oldest.spectrogram.remove(0);
        oldest.durations.remove(0);
        oldest.binStarts.remove(0);
        oldest.baseDate = oldest.timestamps.remove(0);
        oldest.mapPoints.remove(0);
        oldest.evictedRowCount++;

        if (archive != null) {
            if (oldest.rowCount() == 0 && segments.size() > 1) segments.remove(0);
            return;
        }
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
            if (held != null) return held.rowCount();
            return detached == null ? rowCountLocked() : detached.rowCountLocked();
        }
    }

    private int rowCountLocked() {
        int total = 0;
        for (Segment segment : segments) {
            total += segment.stride == 1 ? segment.rowCount() : segment.rawRows;
        }
        return total;
    }

    boolean usesFile(File file) {
        synchronized (spectrogramSync) {
            if (archive != null) {
                for (SpectrogramArchive.Part part : archive.snapshot()) if (file.equals(part.file)) return true;
            }
            for (Segment segment : segments)
                if (segment.spectrogramFileName != null && file.getPath().equals(segment.spectrogramFileName.getPath())) return true;
            return false;
        }
    }

    void discardUnusedCopy(File file, String proof, android.system.StructStat verified) throws IOException {
        synchronized (spectrogramSync) {
            if (!usesFile(file)) SpectrogramStorage.discardVerified(file, proof, verified);
        }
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
            cached = null;
            detached = null;
            held = null;
            prepared = null;
            segments.clear();
            selectionShifts.clear();
            archive = null;
            firstRow = 0;
            this.recordingId = java.util.UUID.randomUUID().toString();
        }
    }

    boolean hasCompletedSegments() {
        synchronized (spectrogramSync) {
            return archive != null && archive.live && archive.tail() != null && archive.tail().first > 0;
        }
    }

    // A recorder notification may still be queued when the user opens a menu.
    boolean canCloseCompleted(Snapshot shown) {
        synchronized (spectrogramSync) {
            return shown != null && hasCompletedSegments() && archive == shown.source && archive.tail() == shown.tail;
        }
    }

    // Rebase the current file atomically. In-flight exports keep their original, immutable offsets.
    boolean closeCompleted(SpectrogramArchive expected, SpectrogramArchive.Part tail) {
        synchronized (spectrogramSync) {
            if (archive != expected || !hasCompletedSegments() || archive.tail() != tail
                    || lastSegment() == null || !tail.file.getPath().equals(lastSegment().spectrogramFileName.getPath()))
                return false;
            SpectrogramArchive next = new SpectrogramArchive();
            next.live = true;
            next.tailSeries = expected.tailSeries;
            next.append(new SpectrogramArchive.Part(tail.file, tail.detector, tail.channels, tail.count));
            while (segments.size() > 1) segments.remove(0);
            cached = held = prepared = null;
            detached = null;
            selectionShifts.clear();
            firstRow = tail.count - rowCountLocked();
            archive = next;
            recordingId = next.id;
            expected.releaseExcept(tail.file);
            return true;
        }
    }

    // immutable snapshot of one segment's data; must be created under spectrogramSync
    // so that spectrogram, timestamps and durations have the same rows
    public static final class SegmentData {
        private final long baseDate;
        private final String baseSuffix;
        private final Uri spectrogramFileName;
        private final long offset;
        final int stride;
        private final int rawRows;
        private final int version;
        final String detector;
        final List<SpectrogramBand.Rates> chart;
        private final List<Grid> grids;
        private final List<RowTelemetry> telemetry;
        private final List<Long> identities;

        public RowTelemetry getTelemetry(int row) { return telemetry.get(row); }

        private final List<float[]> spectrogram;
        private final List<Long> timestamps;
        private final List<Float> durations;
        private final List<Long> binStarts;

        private SegmentData(Segment segment) {
            baseDate = segment.baseDate;
            baseSuffix = segment.baseSuffix;
            this.spectrogramFileName = segment.spectrogramFileName;
            this.offset = segment.fileStart + segment.evictedRowCount;
            stride = segment.stride;
            rawRows = stride == 1 ? segment.rowCount() : segment.rawRows;
            this.version = segment.version;
            this.detector = segment.detector;
            this.grids = new ArrayList<>(segment.grids);
            this.chart = new ArrayList<>(segment.chart);
            this.telemetry = new ArrayList<>(segment.telemetry);
            this.identities = new ArrayList<>(segment.identities);
            this.spectrogram = Collections.unmodifiableList(new ArrayList<>(segment.spectrogram));
            this.timestamps = Collections.unmodifiableList(new ArrayList<>(segment.timestamps));
            this.durations = Collections.unmodifiableList(new ArrayList<>(segment.durations));
            binStarts = new ArrayList<>(segment.binStarts);
        }

        // A grouped row has exact timestamps only at its outer edges.
        long boundaryTime(int row, boolean start) {
            int i = stored(row);
            if (!start) return row == Math.min(rawRows, (i + 1) * stride) - 1 ? timestamps.get(i) : 0;
            if (row != i * stride) return 0;
            return binStarts.get(i);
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

        // SelectionBound and all file ranges stay in original row coordinates.
        public int getRowCount() { return rawRows; }
        int stored(int row) { return row / stride; }
        private Grid grid(int row) { return grids.get(stored(row)); }

        boolean matchesReference(int stored, SpectrogramRangeExporter.Sum reference) {
            return java.util.Objects.equals(detector, reference.device)
                    && grids.get(stored).matches(reference.counts.length, reference.calibration);
        }

        void refreshBand(SpectrogramBand band, CancellationToken token) throws IOException {
            int from = 0, end = chart.size();
            while (from < end && chart.get(from).matches(band)) from++;
            while (end > from && chart.get(end - 1).matches(band)) end--;
            if (from == end || spectrogramFileName == null) return;
            try (SpectrogramReader reader = new SpectrogramReader(new File(spectrogramFileName.getPath()), version)) {
                // Chart indices count display groups. Validate the original rows
                // needed by the last group, which may be partial.
                long stop = offset + Math.min(rawRows, (long) end * stride);
                if (reader.rows < stop) throw new IOException("ASWF history changed");
                int[] index = {from};
                if (stride > 1) {
                    SpectrogramBins.scanBand(reader, offset + (long) from * stride, stop,
                            stride, token, (counts, duration, calibration, start, last, telemetry, dose, compensated,
                                            gap, n, peaks, tail, peakCps, peakOffset) ->
                                    chart.get(index[0]++).update(band, counts, duration, calibration));
                    return;
                }
                reader.readRange(offset + from, stop, row -> {
                    token.check();
                    chart.get(index[0]++).update(band, row.counts, SpectrogramReader.seconds(row.micros), row.calibration);
                });
            }
        }

        // Keep groups aligned to the original file when the page begins mid-bin.
        long fileBin(int bin, int size) { return offset / size + bin; }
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

        private SpectrogramFrame frame;

        void installFrame(SpectrogramFrame prepared) {
            frame = prepared;
        }

        SpectrogramFrame frame(int x, int y) {
            if (frame == null || frame.channelBin != x || frame.timeBin != y
                    || frame.projection != SpectrogramUIViewState.instance.projection
                    || frame.hideLast != SpectrogramUIViewState.instance.hideLast)
                frame = new SpectrogramFrame(this, x, y);
            return frame;
        }

        private Snapshot(Snapshot page, long total) {
            this(page, page.first, total, page.source);
        }

        private Snapshot(Snapshot page, long first, long total, SpectrogramArchive source) {
            this.source = source;
            tail = source.tail();
            this.first = first;
            columns = page.columns;
            segments = page.segments;
            selectionShifts = Collections.emptyList();
            frame = page.frame;
            this.total = total;
        }

        final SpectrogramArchive source;
        // A new part can start before its first row. The total alone cannot identify it.
        final SpectrogramArchive.Part tail;
        private final long first, total;
        private final int columns;

        public long firstRow() { return first; }
        public long totalRows() { return total; }
        public int channelCount() { return columns; }

        int originalChannels() {
            int max = 0;
            for (SegmentData s : segments) for (Grid g : s.grids) max = Math.max(max, g.channels);
            return max;
        }

        private Snapshot(List<SegmentData> segments, List<Integer> selectionShifts, long first, long total, SpectrogramArchive source) {
            this.source = source;
            tail = source == null ? null : source.tail();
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

        boolean outside(SelectionBound a) {
            long row = globalRow(a);
            return row < first || row - first >= rowCount();
        }

        // Only native rows inside this page can prove a selection has no exposure.
        boolean noExposure(SelectionBound a, SelectionBound b) {
            if (stride() != 1 || outside(a) || outside(b)) return false;
            long left = Math.min(globalRow(a), globalRow(b)) - first;
            long right = Math.max(globalRow(a), globalRow(b)) - first;
            for (SegmentData segment : segments) {
                int count = segment.getRowCount();
                for (int i = (int) Math.max(0, left); i < count && i <= right; i++)
                    if (segment.durations.get(i) > 0) return false;
                left -= count;
                right -= count;
                if (right < 0) break;
            }
            return true;
        }

        List<SegmentExportRange> freeze(SelectionBound a, SelectionBound b) {
            if (source == null) return resolveExportRanges(a.segmentIndex, a.rowIndex, b.segmentIndex, b.rowIndex);
            SpectrogramArchive.Range range = range(a, b);
            return range == null ? Collections.emptyList() : range.ranges;
        }

        SpectrogramArchive.Range range(SelectionBound a, SelectionBound b) {
            long left = globalRow(a), right = globalRow(b);
            if (source == null || left < 0 || right < 0 || left >= total || right >= total) return null;
            return source.range(left, right);
        }

        SelectionBound project(long row) {
            if (row < 0 || row >= total || source == null || rowCount() == 0) return null;
            SelectionBound local = atRow(Math.max(first, Math.min(first + rowCount() - 1, row)));
            return source.anchor(row, local);
        }

        long globalRow(SelectionBound bound) {
            if (bound != null && bound.recording != null)
                return source != null && source.id.equals(bound.recording) && source.contains(bound) ? bound.global : -1;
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

        int stride() { return segments.isEmpty() ? 1 : segments.get(0).stride; }

        int storedRows() {
            int n = 0;
            for (SegmentData s : segments) n += s.chart.size();
            return n;
        }

        boolean canBinRows(int size) {
            if (stride() > 1) return size == stride();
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
            Average average = average(bound1Segment, bound1Row, bound2Segment, bound2Row, false);
            return average == null ? null : average.rates;
        }

        Average average(int bound1Segment, int bound1Row, int bound2Segment, int bound2Row) {
            return average(bound1Segment, bound1Row, bound2Segment, bound2Row, SpectrogramUIViewState.instance.hideLast);
        }

        private Average average(int bound1Segment, int bound1Row, int bound2Segment, int bound2Row, boolean hideLast) {
            int rowCount = rowCount();
            // Arbitrary partial bins must be read exactly from the archive by SpectrogramSelectionPreview.
            if (rowCount == 0 || stride() > 1) {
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

                // Match the timeline and the full-screen comparison. Only export deduplicates identities.
                for (int i = fromSegmentRow; i <= toSegmentRow; i++) {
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
                    int drawn = hideLast ? row.length - 1 : row.length;
                    for (int k = 0; k < drawn; k++) {
                        result[k] += row[k] * duration;
                    }
                    if (hideLast) result[drawn] += segment.chart.get(i).lastGroupWithoutTail * duration;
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
            Grid a = segments.get(s).grid(r);
            Grid b = segments.get(other).grid(index);
            return a.matches(b.channels, b.coefficients);
        }

        boolean comparable(Average signal, Average background) {
            return signal != null && background != null
                    && java.util.Objects.equals(segments.get(signal.segment).detector, segments.get(background.segment).detector)
                    && sameGrid(signal.segment, signal.row, background.segment, background.row);
        }

        double[] calibration(int segment, int row) {
            return segments.get(segment).grid(row).coefficients.clone();
        }

        public boolean hasCalibration(int segment, int row) {
            return segments.get(segment).grid(row).coefficients.length >= 2;
        }

        public int originalChannel(int segment, int row, int bin) {
            int n = segments.get(segment).grid(row).channels;
            int m = Math.min(n, CHANNEL_COUNT);
            return (Math.min(m - 1, bin) + 1) * n / m - 1;
        }

        public int binForChannel(int segment, int row, int channel) {
            int n = segments.get(segment).grid(row).channels;
            return ((Math.max(0, Math.min(channel, n - 1)) + 1) * Math.min(n, CHANNEL_COUNT) - 1) / n;
        }

        public double channelToEnergy(int segment, int row, int bin) {
            return energy(segment, row, originalChannel(segment, row, bin));
        }

        double energy(int segment, int row, int x) {
            double[] c = segments.get(segment).grid(row).coefficients;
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
                            fromSegmentRow + segment.offset, toSegmentRow + segment.offset,
                            segment.offset + segment.getRowCount()));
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

        // A selected prefix alone cannot detect a file truncated beyond the selection.
        final long minimumFileRows;

        SegmentExportRange(Uri spectrogramFileName, int version, long fileFromDelta, long fileToDelta,
                           long minimumFileRows) {
            this.minimumFileRows = minimumFileRows;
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
            if (held != null) {
                if (held.total != archive.total || held.tail != archive.tail()) held = new Snapshot(held, archive.total);
                return held;
            }
            if (cached != null) {
                if (cached.total != archive.total) cached = new Snapshot(cached, archive.total);
                return cached;
            }
            AtomSpectraSpectrogramData page = detached == null ? this : detached;
            List<SegmentData> segmentsData = new ArrayList<>(page.segments.size());
            for (Segment segment : page.segments) segmentsData.add(new SegmentData(segment));
            List<Integer> shifts = new ArrayList<>(selectionShifts);
            selectionShifts.clear();
            Snapshot snapshot = new Snapshot(segmentsData, shifts, detached == null ? firstRow : detachedStart,
                    archive == null ? firstRow + rowCountLocked() : archive.total, archive);
            if (page.prepared != null) snapshot.frame = page.prepared.frame;
            page.prepared = null;
            if (archive != null) cached = snapshot;
            return snapshot;
        }
    }

    /**
     * True if any retained spectrogram row has usable map coordinates.
     */
    public boolean hasLocatedRows() {
        synchronized (spectrogramSync) {
            if (archive != null && archive.total > rowCountLocked() && archive.failure == null) return true;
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
