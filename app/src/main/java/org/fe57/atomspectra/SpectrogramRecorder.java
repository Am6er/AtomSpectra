package org.fe57.atomspectra;

import android.content.Context;
import android.location.Location;
import android.net.Uri;
import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.Calendar;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONObject;

/** Serializes frame writes and session boundaries on one worker. */
final class SpectrogramRecorder {
    interface Listener {
        default void starting() {}
        default void firstInterval(int seconds) {}
        void opened();
        void updated();
        void closed();
        void failed(Exception error);
        default void confirmed(long timeMillis) {}
    }
    private final Context context;
    private final Listener listener;
    interface FreeSpace { long bytes(File file); }
    private final FreeSpace space;
    interface RowWrite { void write(aswf8.AswfWriter.WriterSession writer, aswf8.Spectrum row) throws IOException; }
    private final RowWrite rowWrite;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    // Stop can return to the UI before the first frame opens its file or
    // before a queued Clear drains. Do not let an import race those operations.
    private static final AtomicInteger pending = new AtomicInteger();

    static boolean hasPendingWork() { return pending.get() != 0; }

    private void enqueue(Runnable action) {
        pending.incrementAndGet();
        worker.execute(() -> {
            try { action.run(); }
            finally { pending.decrementAndGet(); }
        });
    }

    private final Semaphore slots = new Semaphore(8);
    private long generation, workerGeneration;
    private boolean accepting = true;
    private Spectrum base;
    private Frame latest;
    private Uri uri;
    private File file;
    private aswf8.AswfWriter.WriterSession writer;
    private SpectrogramPublication publication;
    private SpectrogramDirect direct;
    interface LocalTree { boolean test(Uri tree); }
    private final LocalTree localTree;
    private int day;
    private long sequence;
    private boolean failed;
    private boolean uncertainWrite;
    private long confirmedRows, lastSize, lastSizeTime, lastSyncTime;
    static final String EARLY_SYNC = "aswf-early-sync";
    private double bytesPerSecond;
    private String seriesId;
    // Owned by the writer queue. A pause only joins the view, never the counter baseline.
    private File pausedTail;
    private File resumeFile;
    private SpectrogramStorage.ReadLease resumeLease;
    private boolean suspendedRecording;
    private boolean gapBefore;

    synchronized void suspended() {
        tail = null;
        lastSubmitted = submittedBase = null;
        if (!worker.isShutdown()) enqueue(() -> suspendedRecording = true);
    }

    synchronized void requestResume(File file) {
        requestResume(file, null);
    }

    synchronized void requestResume(File file, SpectrogramStorage.ReadLease lease) {
        if (worker.isShutdown()) {
            if (lease != null) lease.close();
            return;
        }
        queued = true;
        enqueue(() -> {
            releaseResume();
            pausedTail = null;
            resumeLease = lease;
            resumeFile = file;
            seriesId = SpectrogramCatalog.id(context, file);
        });
    }

    private void releaseResume() {
        if (resumeLease != null) resumeLease.close();
        resumeLease = null;
        resumeFile = null;
    }

    synchronized boolean acceptingFrames() { return accepting; }

    private synchronized void stopGeneration() {
        failed = true;
        // A Stop/Reset may already have enqueued the following generation.
        if (workerGeneration == generation) {
            accepting = false;
            lastSubmitted = submittedBase = null;
            tail = null;
        }
    }
    private boolean queued;
    private String detector;

    SpectrogramRecorder(Context context, Listener listener) {
        this(context, listener, file -> new android.os.StatFs(file.getParent()).getAvailableBytes());
    }

    SpectrogramRecorder(Context context, Listener listener, FreeSpace space) {
        this(context, listener, space, aswf8.AswfWriter.WriterSession::write);
    }

    SpectrogramRecorder(Context context, Listener listener, FreeSpace space, RowWrite rowWrite) {
        this(context, listener, space, rowWrite, SpectrogramDirect::localTree);
    }

    SpectrogramRecorder(Context context, Listener listener, FreeSpace space, RowWrite rowWrite, LocalTree localTree) {
        this.localTree = localTree;
        this.space = space;
        this.rowWrite = rowWrite;
        this.context = context.getApplicationContext();
        this.listener = listener;
    }

    // A queued task can be replaced only until the worker claims it. Keep the
    // first sample of every series, since it is the baseline for later deltas.
    private Frame lastSubmitted;
    // Producer-side row boundary. The writer's base can lag by the entire queue.
    private Frame submittedBase;
    private long submittedPartStart;
    private FrameTask tail;

    private static final class Frame {
        final Spectrum spectrum;
        final long receivedAt = android.os.SystemClock.elapsedRealtime();
        final String source;
        final int interval;
        final boolean midnight;
        final Location fix;
        final float pressure;
        final Integer temperature;
        final SensitivityProfile profile;

        Frame(Spectrum s, String source, int interval, boolean midnight,
              Location location, float pressure, Integer temperature, SensitivityProfile profile) {
            fix = location == null ? null : new Location(location);
            spectrum = new Spectrum(s);
            spectrum.setLocation(fix).setSpectrumDate(s.getSpectrumDate()).updateComments();
            this.source = source;
            this.interval = interval;
            this.midnight = midnight;
            this.pressure = pressure;
            this.temperature = temperature;
            this.profile = profile.copy();
        }

        boolean follows(Frame previous) {
            return previous != null && source.equals(previous.source) && interval == previous.interval
                    && midnight == previous.midnight
                    && spectrum.getSpectrumDate() >= previous.spectrum.getSpectrumDate()
                    && spectrum.getSpectrumDate() <= Long.MAX_VALUE / 10000
                    && (!midnight || day(spectrum.getSpectrumDate()) == day(previous.spectrum.getSpectrumDate()))
                    && Double.isFinite(spectrum.getSpectrumTime())
                    && spectrum.getSpectrumTime() < Long.MAX_VALUE / 1000000.0
                    && continuous(previous.spectrum, spectrum);
        }
    }

    private final class FrameTask implements Runnable {
        final long ticket = generation;
        final Frame before = lastSubmitted;
        final Frame intervalStart = submittedBase;
        final long partStart = submittedPartStart;
        Frame frame;
        boolean merged;

        // Called with the recorder locked. Replacing the tail removes any row
        // boundary it would have created, so always start from the same snapshot.
        void submit(Frame next) {
            frame = lastSubmitted = next;
            Frame start = intervalStart;
            long now = next.spectrum.getSpectrumDate();
            submittedPartStart = now;
            if (before == null || !next.source.equals(before.source)
                    || !continuous(before.spectrum, next.spectrum)) {
                start = next;
            } else if (now < before.spectrum.getSpectrumDate()) {
                start = before;
            } else if (next.midnight && day(now) != day(partStart)) {
                start = next;
            } else {
                submittedPartStart = partStart;
            }
            submittedBase = next.spectrum.getSpectrumTime() - start.spectrum.getSpectrumTime()
                    >= next.interval ? next : start;
        }

        @Override public void run() {
            Frame current;
            synchronized (SpectrogramRecorder.this) {
                if (tail == this) tail = null;
                current = frame;
            }
            try {
                if (ticket != workerGeneration || failed) return;
                if (base == null) listener.starting();
                if (merged) ToastHelper.showToastAndLog(context, LogTag.SERVICE,
                        context.getString(R.string.spg_merged_frames));
                process(current);
            } catch (Exception e) {
                if (base == null) AtomSpectraLog.error(context, LogTag.SERVICE,
                        context.getString(R.string.log_spg_autosave_start_error), e);
                stopGeneration();
                // Only an input rejection leaves the previous pending interval safe to flush.
                closeFile(e instanceof InvalidFrame, e);
            } finally {
                releaseResume();
                slots.release();
            }
        }
    }

    synchronized void frame(Spectrum spectrum, String source, int interval, boolean midnight,
                            Location location, float pressure, Integer temperature, SensitivityProfile profile) {
        if (!accepting || interval <= 0) return;
        queued = true;
        Frame next = new Frame(spectrum, source, interval, midnight, location, pressure, temperature, profile);
        if (!slots.tryAcquire()) {
            // Replacing a queued frame also removes a possible ASWF row boundary.
            // Keep the accepted tail if the combined increment no longer fits.
            if (tail != null && tail.frame.follows(tail.before) && next.follows(tail.frame)
                    && fitsDelta(tail.intervalStart.spectrum, next.spectrum)) {
                tail.submit(next);
                tail.merged = true;
                return;
            }
            accepting = false;
            enqueue(() -> {
                if (!failed) closeFile(true, new IOException(context.getString(R.string.spg_queue_full)));
            });
            return;
        }
        tail = new FrameTask();
        tail.submit(next);
        enqueue(tail);
    }

    synchronized void forgetPause() {
        if (!worker.isShutdown()) enqueue(() -> pausedTail = null);
    }

    // A rejected command with no frames must not discard an earlier paused tail.
    synchronized void commandFailed() {
        if (queued) boundary(false);
    }

    void boundary(boolean clear) { boundary(clear, false); }

    synchronized void boundary(boolean clear, boolean pause) {
        if (worker.isShutdown()) return;
        if (!queued && !clear) {
            if (!pause) forgetPause();
            return;
        }
        queued = false;
        tail = null;
        lastSubmitted = submittedBase = null;
        long nextGeneration = ++generation;
        enqueue(() -> {
            File previous = file;
            closeFile();
            pausedTail = pause && !clear && !failed && seriesId != null ? previous : null;
            seriesId = null;
            releaseResume();
            suspendedRecording = false;
            gapBefore = false;
            failed = false;
            workerGeneration = nextGeneration;
            if (clear) {
                AtomSpectraSpectrogramData.instance.clear();
                listener.updated();
            }
        });
        accepting = true;
    }

    synchronized void shutdown(Runnable finished) {
        if (worker.isShutdown()) return;
        accepting = false;
        enqueue(() -> {
            try { closeFile(); }
            finally { releaseResume(); finished.run(); }
        });
        worker.shutdown();
    }

    private static int day(long millis) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(millis);
        return c.get(Calendar.YEAR) * 1000 + c.get(Calendar.DAY_OF_YEAR);
    }

    static boolean continuous(Spectrum previous, Spectrum next) {
        long[] a = previous.getDataArray(), b = next.getDataArray();
        if (!java.util.Objects.equals(previous.getDeviceInfo(), next.getDeviceInfo()) || previous.getSourceChannelCount() != next.getSourceChannelCount() || a.length != b.length || next.getSpectrumTime() < previous.getSpectrumTime()
                || !Arrays.equals(previous.getSpectrumCalibration().getCoeffArray(), next.getSpectrumCalibration().getCoeffArray()))
            return false;
        for (int i = 0; i < a.length; i++) if (b[i] < a[i]) return false;
        return true;
    }

    private static final class InvalidFrame extends IOException {
        InvalidFrame(String message) { super(message); }
    }

    // Both frames have already passed the continuity check.
    private static boolean fitsDelta(Spectrum previous, Spectrum next) {
        long[] start = previous.getDataArray(), end = next.getDataArray();
        for (int i = 0; i < end.length; i++)
            if (end[i] - start[i] > 0xffffffffL) return false;
        return true;
    }

    private void process(Frame frame) throws Exception {
        Spectrum next = frame.spectrum;
        long now = next.getSpectrumDate();
        if (next.getSourceChannelCount() != next.getDataArray().length
                || !Double.isFinite(next.getSpectrumTime()) || next.getSpectrumTime() < 0
                || next.getSpectrumTime() >= Long.MAX_VALUE / 1000000.0
                || now > Long.MAX_VALUE / 10000 || now < Long.MIN_VALUE / 10000)
            throw new InvalidFrame("Invalid device frame");
        for (long value : next.getDataArray())
            if (value < 0) throw new InvalidFrame("Negative device count");
        if (suspendedRecording) {
            suspendedRecording = false;
            // A real suspension ends the physical part even when the returned
            // counters match. Flush the last accepted tail before rebasing.
            if (base != null && latest != null) {
                boolean changedDevice = !java.util.Objects.equals(frame.source, detector);
                closeFile();
                if (failed) return; // A queued resume must not reopen a failed generation.
                if (changedDevice) seriesId = null;
                gapBefore = true;
                ToastHelper.showToastOnly(context, context.getString(R.string.spg_resume_gap));
            }
        }
        if (base == null && resumeFile != null) {
            File requested = resumeFile;
            resumeFile = null;
            boolean continuous;
            long previousRows;
            Uri existing = SpectrogramDirect.target(context, requested);
            try (aswf8.AswfReader prior = SpectrogramDirect.read(requested, false, false)) {
                SpectrogramDirect.verifyIdentity(context, requested, prior);
                if (seriesId == null || frame.source == null
                        || !frame.source.equals(SpectrogramRecovery.nativeIdentity(prior)))
                    throw new IOException(context.getString(R.string.spg_resume_unavailable));
                previousRows = prior.rowCount();
                continuous = SpectrogramRecovery.matches(prior, frame.source, next);
            }
            if (continuous) {
                File copy = existing == null ? SpectrogramRecovery.recoverCopy(context, requested, frame.source, next) : null;
                boolean adopted = false;
                try {
                    // An unavailable earlier part must not retire the original tail.
                    // Read the complete initial window before committing the catalog change.
                    java.util.List<File> parts = SpectrogramCatalog.lastSeries(context, requested);
                    if (parts.isEmpty()) throw new IOException(context.getString(R.string.spg_resume_unavailable));
                    AtomSpectraSpectrogramData.ResumePage prepared = AtomSpectraSpectrogramData.prepareResume(
                            context, parts, seriesId, frame.source, copy);
                    if (prepared.history.tail().count != previousRows)
                        throw new IOException("ASWF history changed");
                    if (existing == null) {
                        copy = SpectrogramCatalog.replaceTail(context, seriesId, parts, copy);
                        writer = aswf8.AswfWriter.resume(copy.getPath());
                    } else {
                        direct = SpectrogramDirect.acquire(context, requested, existing, false);
                        try (aswf8.AswfReader locked = aswf8.AswfReader.openDocument(
                                direct.input.getChannel(), () -> {}, false, false)) {
                            if (!direct.id.equals(locked.metadata().optString("recording_id"))
                                    || !parts.equals(SpectrogramCatalog.lastSeries(context, requested))
                                    || !SpectrogramRecovery.matches(locked, frame.source, next))
                                throw new IOException(context.getString(R.string.spg_resume_unavailable));
                            direct.header = SpectrogramMetadata.aswfHeader(8, locked.metadata());
                        }
                        writer = aswf8.AswfWriter.resumeDocument(direct.input.getChannel(), direct.output.getChannel());
                        direct.wrote();
                        direct.markResuming(context);
                        copy = requested;
                    }
                    sequence = writer.rowCount();
                    if (sequence > 0 && (writer.lastSession() != 1 || writer.lastSequence() != sequence - 1))
                        throw new IOException("Unexpected recording identity");
                    file = copy;
                    uri = Uri.fromFile(copy);
                    detector = frame.source;
                    day = day(now);
                    base = next;
                    latest = frame;
                    if (sequence != prepared.history.tail().count) throw new IOException("ASWF history changed");
                    AtomSpectraSpectrogramData.instance.resumePart(context, prepared);
                    confirmedRows = sequence;
                    lastSize = fileSize();
                    lastSyncTime = lastSizeTime = android.os.SystemClock.elapsedRealtime();
                    bytesPerSecond = 0;
                    adopted = true;
                    startPublication();
                    listener.opened();
                    if (prepared.lastTicks > 0) listener.confirmed(prepared.lastTicks / 10000L);
                    return;
                } finally {
                    if (!adopted) {
                        if (writer != null) { writer.close(); writer = null; }
                        if (existing == null) SpectrogramStorage.abandonRecovery(context, copy);
                        file = null;
                        uri = null;
                        base = null;
                        latest = null;
                    }
                }
            } else {
                gapBefore = true;
                AtomSpectraSpectrogramData.instance.resumePart(context, requested, frame.source,
                        previousRows, seriesId);
                ToastHelper.showToastOnly(context, context.getString(R.string.spg_resume_gap));
            }
        }
        Spectrum baseline = next;
        if (base != null && (!frame.source.equals(detector) || !continuous(latest.spectrum, next))) {
            boolean changedDevice = !frame.source.equals(detector);
            closeFile();
            if (changedDevice) seriesId = null;
            else gapBefore = true;
        } else if (base != null) {
            // Validate before replacing the last good frame, including a midnight split.
            if (!fitsDelta(base, next)) throw new InvalidFrame("ASWF delta outside u32");
            if (now < latest.spectrum.getSpectrumDate()) {
                // Rebase the last accepted counters onto the new wall clock. The
                // monotonic interval spans the adjustment without losing a delta.
                long elapsed = frame.receivedAt - latest.receivedAt;
                baseline = new Spectrum(latest.spectrum).setSpectrumDate(
                        Math.max(Long.MIN_VALUE / 10000, now - elapsed));
                closeFile();
                gapBefore = true;
                ToastHelper.showToastOnly(context, context.getString(R.string.spg_clock_gap));
            } else if (frame.midnight && day(now) != day) {
                AtomSpectraLog.event(context, LogTag.SERVICE, context.getString(R.string.log_spg_midnight_restart));
                latest = frame;
                closeFile();
            }
        }
        if (failed) return;
        if (base == null) {
            detector = frame.source;
            day = day(now);
            String title = SpectrogramName.title(PrefHelper.getASSharedPreferences(context)
                    .getString(SpectrogramName.PREFERENCE, ""), next.getSuffix(), next.getDeviceInfo());
            long start = now > 0 ? now : System.currentTimeMillis();
            String directory = SpectrogramStorage.workingDirectory(context);
            try {
                direct = SpectrogramStorage.directRecording(context, directory, title, start,
                        directory != null && localTree.test(Uri.parse(directory)));
            } catch (IOException | RuntimeException unavailable) {
                // Fallback is safe only before any ASWF bytes have been written.
                AtomSpectraLog.error(context, LogTag.SERVICE, "Direct recording unavailable", unavailable);
            }
            file = direct == null ? SpectrogramStorage.newRecording(context, title, start) : direct.file;
            JSONObject meta = new JSONObject().put("kind", "segment").put("source", "native")
                    .put("base_us", Long.toString(Math.round(baseline.getSpectrumTime() * 1000000)))
                    .put("model", next.getDeviceInfo()).put("title", title)
                    .put("original", new JSONObject().put("device_id", detector)
                            .put("dose_source", "Atom Spectra non-compensated delta")
                            .put("gap_before", gapBefore));
            org.json.JSONArray cal = new org.json.JSONArray();
            for (double v : next.getSpectrumCalibration().getCoeffArray()) cal.put(v);
            meta.put("calibration", cal);
            if (direct == null) {
                writer = aswf8.AswfWriter.createLive(file.getAbsolutePath(), meta,
                        baseline.getDataArray().length, baseline.getDataArray());
            } else {
                meta.put("recording_id", direct.id);
                writer = aswf8.AswfWriter.createDocument(direct.input.getChannel(), direct.output.getChannel(),
                        meta, baseline.getDataArray().length, baseline.getDataArray());
                direct.header = SpectrogramMetadata.aswfHeader(8, meta);
                direct.wrote();
            }
            gapBefore = false;
            sequence = 0;
            uri = Uri.fromFile(file);
            base = baseline;
            latest = frame;
            File previous = pausedTail;
            pausedTail = null;
            AtomSpectraSpectrogramData.instance.startPart(context, baseline, uri, detector, seriesId, previous);
            seriesId = SpectrogramCatalog.id(context, file);
            confirmedRows = 0;
            lastSize = fileSize();
            lastSyncTime = lastSizeTime = android.os.SystemClock.elapsedRealtime();
            bytesPerSecond = 0;
            startPublication();
            listener.opened();
            if (baseline == next) return;
        }
        latest = frame;
        double elapsed = next.getSpectrumTime() - base.getSpectrumTime();
        if (elapsed >= frame.interval) append(frame);
        else if (sequence == 0) listener.firstInterval((int) elapsed);
    }

    private void startPublication() {
        if (direct != null) return;
        publication = new SpectrogramPublication(context, file);
        publication.update(writer);
    }

    private long fileSize() throws IOException {
        return direct == null ? file.length() : direct.output.getChannel().size();
    }

    private void append(Frame frame) throws Exception {
        long clock = android.os.SystemClock.elapsedRealtime();
        if (direct != null) direct.checkUnchanged();
        long size = fileSize();
        // Measure wall-clock growth over a real interval. Backlogged frames can
        // otherwise look like a sustained stream of megabytes per second.
        if (clock - lastSizeTime >= 1000 && size >= lastSize) {
            double rate = (size - lastSize) * 1000.0 / (clock - lastSizeTime);
            bytesPerSecond = bytesPerSecond == 0 ? rate : (3 * bytesPerSecond + rate) / 4;
            lastSize = size;
            lastSizeTime = clock;
        }
        long available = direct == null ? space.bytes(file) : direct.available();
        // Keep space for closing and for one worst-case row.
        long reserve = 8L * 1024 * 1024 + 8L * frame.spectrum.getDataArray().length;
        if (available < reserve + bytesPerSecond * 60) {
            double seconds = bytesPerSecond > 0 ? Math.max(0, available - reserve) / bytesPerSecond : 0;
            throw new IOException(context.getString(R.string.spg_space_stop, seconds));
        }
        Spectrum next = frame.spectrum;
        long now = next.getSpectrumDate();
        long[] counts = next.getDataArray().clone();
        for (int i = 0; i < counts.length; i++) counts[i] -= base.getDataArray()[i];
        for (long value : counts) {
            if (value < 0 || value > 0xffffffffL) throw new IOException("ASWF delta outside u32");
        }
        double[] calibration = next.getSpectrumCalibration().getCoeffArray();
        long durationUs = Math.round(next.getSpectrumTime() * 1000000)
                - Math.round(base.getSpectrumTime() * 1000000);
        if (durationUs < 0) throw new IOException("Invalid spectrogram duration");
        double elapsed = durationUs / 1000000.0;
        java.util.Map<Integer, byte[]> fields =
                AswfRowMapper.fields(counts, elapsed, calibration, frame.profile, frame.fix, frame.pressure, frame.temperature);
        // Wall time and detector live time need not advance at the same rate.
        long startMillis = base.getSpectrumDate();
        fields.put(5, java.nio.ByteBuffer.allocate(8).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                .putLong(startMillis * 10000L).array());
        aswf8.Spectrum row = aswf8.Spectrum.of(now * 10000L, durationUs, 1, sequence, 0,
                counts, null, fields);
        try {
            uncertainWrite = true;
            rowWrite.write(writer, row);
            if (clock - lastSyncTime >= 300000 && writer.confirmedRowCount() < sequence + 1
                    && PrefHelper.getASSharedPreferences(context).getBoolean(EARLY_SYNC, false)) {
                writer.syncCheckpoint();
            }
            if (direct != null) direct.wrote();
            uncertainWrite = false;
        } catch (IOException | RuntimeException failure) {
            // A failed write may have reached disk. Never replay it blindly.
            try (aswf8.AswfReader snap = SpectrogramDirect.read(file, true, false)) {
                if (snap.rowCount() == sequence + 1 && !snap.ambiguousTail()
                        && snap.incompleteTailBytes() == 0) {
                    aswf8.Spectrum tail = snap.readRow(sequence);
                    if (tail.session == 1 && tail.sequence == sequence && tail.endTicks == row.endTicks
                            && tail.durationUs == durationUs && Arrays.equals(tail.counts, counts)) {
                        base = next;
                        AtomSpectraSpectrogramData.instance.addDelta(counts, elapsed, now, calibration,
                                RowTelemetry.decode(fields, true), startMillis);
                        listener.updated();
                    }
                }
            } catch (Exception check) { failure.addSuppressed(check); }
            throw failure;
        }
        if (publication != null) publication.update(writer);
        sequence++;
        base = next;
        if (writer.confirmedRowCount() > confirmedRows) {
            lastSyncTime = clock;
            confirmedRows = writer.confirmedRowCount();
            if (confirmedRows == sequence) listener.confirmed(now);
        }
        if (durationUs == 0) ToastHelper.showToastAndLog(context, LogTag.SERVICE,
                context.getString(R.string.spg_no_elapsed));
        AtomSpectraSpectrogramData.instance.addDelta(counts, elapsed, now, calibration,
                RowTelemetry.decode(fields, true), startMillis);
        listener.updated();
    }

    private void closeFile() { closeFile(!failed, null); }

    private static Exception recordFailure(Exception primary, Exception failure) {
        if (primary == null) return failure;
        if (primary != failure) primary.addSuppressed(failure);
        return primary;
    }

    private void closeFile(boolean flush, Exception problem) {
        if (writer == null && base == null && problem == null) return;
        if (flush && base != null && latest != null && continuous(base, latest.spectrum)) {
            Spectrum end = latest.spectrum;
            // A detector with a whole-second clock may report extra counts at the
            // same time. Preserve these as raw d=0 data, never invent a duration.
            if (Math.round(end.getSpectrumTime() * 1e6) > Math.round(base.getSpectrumTime() * 1e6)
                    || !Arrays.equals(end.getDataArray(), base.getDataArray())) {
                try {
                    append(latest);
                } catch (Exception e) {
                    problem = recordFailure(problem, e);
                }
            }
        }
        boolean completedDirect = false;
        if (writer != null) {
            // Rejection before a write leaves the prefix publishable. Never
            // append a footer if the outcome of the last write is unknown.
            boolean complete = !uncertainWrite;
            try (aswf8.AswfWriter.WriterSession session = writer) {
                if (complete) {
                    if (direct != null) direct.checkUnchanged();
                    session.complete();
                    if (publication != null) publication.update(session);
                }
            } catch (Exception e) {
                complete = false;
                problem = recordFailure(problem, e);
            }
            if (complete) {
                // On an unchanged resume, base carries the reconnect time, not the last row time.
                if (sequence > confirmedRows && base != null) listener.confirmed(base.getSpectrumDate());
            }
            if (direct == null) {
                try {
                    if (complete) SpectrogramStorage.publishLater(context, file, sequence, publication);
                    else SpectrogramStorage.retainInterrupted(context, file, publication);
                } catch (RuntimeException error) {
                    // Startup can rediscover the private recording. Always finish this generation.
                    problem = recordFailure(problem, error);
                }
            } else completedDirect = complete;
            if (!complete) {
                AtomSpectraSpectrogramData.instance.interrupted(file);
                seriesId = null;
            }
        }
        if (direct != null) {
            try {
                direct.close();
                if (completedDirect) SpectrogramDirect.finished(context, file);
            } catch (IOException | RuntimeException e) {
                // Storage can reject access to the direct recording journal itself.
                problem = recordFailure(problem, e);
            }
            direct = null;
        }
        if (problem != null) {
            if (!failed) stopGeneration();
        } else if (base != null && !failed) {
            AtomSpectraLog.event(context, LogTag.SERVICE, context.getString(R.string.log_spg_autosave_completed));
        }
        writer = null;
        publication = null;
        uncertainWrite = false;
        base = null;
        latest = null;
        uri = null;
        file = null;
        listener.closed();
        if (problem != null) listener.failed(problem);
    }
}
