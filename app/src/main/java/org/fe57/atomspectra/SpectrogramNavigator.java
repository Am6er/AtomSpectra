package org.fe57.atomspectra;

import android.view.View;
import android.view.MotionEvent;
import androidx.core.view.OneShotPreDrawListener;

import org.fe57.atomspectra.AtomSpectraSpectrogramData.Snapshot;
import org.fe57.atomspectra.AtomSpectraSpectrogramView.PinchAxis;
import org.fe57.atomspectra.AtomSpectraSpectrogramView.TimeAnchor;

/** Navigates an imported archive in file order. Only the UI thread swaps complete pages. */
final class SpectrogramNavigator {
    private final AtomSpectraSpectrogram activity;
    private final AtomSpectraSpectrogramView plot;
    private final Runnable refresh;
    private final AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
    private final View panel, progress;
    private final android.widget.TextView overviewStatus;
    private final SpectrogramPositionView location;
    private final View previousButton, nextButton;
    private final SpectrogramWindowLoader worker = new SpectrogramWindowLoader();
    private CancellationToken pending, prefetch;
    private CancellationToken liveRead;
    private boolean touching, deferredGrowth;
    private OneShotPreDrawListener pendingSliceFit, pendingOverviewFit, pendingLiveFollow;
    private View.OnLayoutChangeListener pendingPanLayout;
    private CancellationToken channelJob;
    private DetailBuffer readyZoom;
    private boolean paging;
    private long unconsumedPx;
    private int direction;
    private long lastMove;
    private float rowsPerMs;
    private int requestedBin, nextPinchBin;
    private SpectrogramArchive archive;

    SpectrogramNavigator(AtomSpectraSpectrogram activity, AtomSpectraSpectrogramView plot, Runnable refresh) {
        this.activity = activity;
        this.plot = plot;
        this.refresh = refresh;
        panel = activity.findViewById(R.id.spgNavigation);
        progress = activity.findViewById(R.id.spgReading);
        overviewStatus = activity.findViewById(R.id.spgOverviewStatus);
        location = activity.findViewById(R.id.spgLocation);
        location.setOnClickListener(v -> activity.viewTime());
        location.onSeek(left -> {
            long first = visibleFirst(), last = visibleLast();
            if (archive == null || first < 0 || last < first) return;
            // The final group may be shorter than those in the current viewport.
            if (left == 0) seek(0);
            else if (left >= archive.total - (last - first + 1)) seek(archive.total - 1);
            // Estimate the page center for I/O only. The new page may have different gaps.
            else seek(left + (last - first) / 2, left);
            location.waitForSeek(pending != null);
        });
        previousButton = activity.findViewById(R.id.spgPrevious);
        nextButton = activity.findViewById(R.id.spgNext);
        previousButton.setOnClickListener(v -> step(-1));
        nextButton.setOnClickListener(v -> step(1));
        previousButton.setOnLongClickListener(v -> { seek(0); return true; });
        nextButton.setOnLongClickListener(v -> { follow(); return true; });
    }

    void bind(Snapshot snapshot) {
        SpectrogramArchive next = snapshot.source;
        if (archive != next) {
            plot.stopMotion();
            cancel();
            releaseCache();
            direction = 0;
            lastMove = 0;
            rowsPerMs = 0;
        }
        boolean opened = archive != next || resumeFit;
        resumeFit = false;
        archive = next;
        location.bind(next);
        if (opened && archive != null && !archive.live && SpectrogramUIViewState.instance.fitTime) {
            // Showing the navigation bar changes the plot height. A posted task can
            // run before layout and force a second full scan at a different stride.
            pendingOverviewFit = OneShotPreDrawListener.add(plot, () -> {
                pendingOverviewFit = null;
                if (archive == next && !activity.isDestroyed() && !activity.isFinishing()
                        && SpectrogramUIViewState.instance.fitTime && pending == null && !resumeFit)
                    fitRecording(SpectrogramUIViewState.instance.fitPoint);
            });
        }
        panel.setVisibility(archive != null && snapshot.totalRows() > 0 ? View.VISIBLE : View.GONE);
    }

    long visibleFirst() {
        Snapshot s = plot.getSnapshot();
        return s == null ? -1 : s.globalRow(plot.getVisibleStartRow());
    }

    long visibleLast() {
        Snapshot s = plot.getSnapshot();
        return s == null ? -1 : s.globalRow(plot.getVisibleEndRow());
    }

    private static void enable(View button, boolean enabled) {
        button.setEnabled(enabled);
        button.setAlpha(enabled ? 1f : .32f);
    }

    void viewportChanged() {
        if (archive == null) return;
        long first = visibleFirst(), last = visibleLast();
        if (first < 0 || last < first) return;
        Snapshot page = plot.getSnapshot();
        if (archive.live && last < page.totalRows() - 1) model.hold(page);
        boolean whole = first == 0 && last == archive.total - 1;
        if (!whole && !archive.live && pending == null && !fitting) {
            plot.removeCallbacks(warmAtRest);
            plot.postDelayed(warmAtRest, 220);
        }
        location.setRange(first, last, archive.total);
        enable(previousButton, first > 0);
        enable(nextButton, last < archive.total - 1);
    }

    void showInterval(long first, long last) {
        if (archive == null || first < 0 || last < first || last >= archive.total) return;
        plot.discardPreviewPosition();
        if (first == 0 && last == archive.total - 1) { fitRecording(); return; }
        cancel();
        plot.stopMotion();
        fitSlice(first, last, Math.max(1, plot.linesPerScreen()), true);
    }

    void reveal(long first, long last) {
        if (archive != null && first >= 0 && last >= first && last < archive.total) {
            if (last-first < visibleLast()-visibleFirst()) seek(first+(last-first)/2);
            else showInterval(first, last);
        }
    }

    private void step(int direction) {
        long first = visibleFirst(), last = visibleLast();
        if (archive == null || first < 0 || last < first) return;
        long center = first + (last - first) / 2;
        long step = Math.max(1, (last - first + 1) * 9 / 10);
        seek(direction < 0 ? Math.max(0, center - step) : center + Math.min(step, archive.total - 1 - center));
    }

    private boolean fitting, resumeFit;

    void pause() {
        touching = deferredGrowth = false;
        plot.stopMotion();
        resumeFit = fitting || pendingOverviewFit != null;
        cancel();
    }


    void fitRecording() {
        fitRecording(null);
    }

    void fitRecording(TimeAnchor point) {
        if (archive == null || archive.total < 1 || plot.getHeight() == 0) return;
        plot.stopMotion();
        cancel();
        Snapshot s = plot.getSnapshot();
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        int budget = Math.max(1, SpectrogramMemory.rows());
        long lines = Math.max(1, Math.min(plot.linesPerScreen(), budget));
        long need = 1 + (archive.total - 1) / lines;
        if (need > SpectrogramUIViewState.MAX_SBIN || archive.total > Integer.MAX_VALUE / 2) {
            state.fitTime = false;
            ToastHelper.showToastOnly(activity, activity.getString(R.string.spg_window_limit));
            return;
        }
        // Reuse a fitted archive across layout changes if every line still fits.
        boolean reusable = s.rowCount() == archive.total && s.storedRows() <= budget;
        if (point == state.fitPoint && state.fitTime && reusable && s.stride() > 1
                && plot.fitsStoredLines(s.storedRows())) return;
        int bin = !archive.live && archive.snapshot().size() == 1
                ? SpectrogramLevels.fitBin((int) need, archive.total, SpectrogramMemory.levelRows())
                : (int) need;
        if (reusable && (s.stride() == bin || s.stride() == 1 && s.canBinRows(bin))) {
            state.clearIntervalZoom();
            state.fitTime = true;
            state.fitPoint = point;
            if (state.sbin != bin) state.setSbin(bin, PrefHelper.getASSharedPreferences(activity));
            state.resetVerticalScroll(false);
            refresh.run();
            activity.pageColorsReady();
            return;
        }
        fitting = true;

        viewportChanged();
        load(s, 0, 0, false, bin, null, 0, point);
    }

    void detail(long row) {
        detail(row, 0);
    }

    private void detail(long row, int interval) {
        if (archive == null || row < 0 || row >= archive.total) return;
        cancel();
        Snapshot s = plot.getSnapshot();
        if (s.stride() == 1 && s.atRow(row) != null && s.rowCount() == archive.total) {
            applyInterval(1, interval);
            SpectrogramUIViewState.instance.setSbin(1, PrefHelper.getASSharedPreferences(activity));
            SpectrogramUIViewState.instance.fitTime = false;
            refresh.run();
            seek(row);
        } else load(s, pageStart(row, 1), row, false, 1, null, 0, null, -1, interval);
    }

    void follow() {
        if (archive == null || archive.total == 0) return;
        cancel();
        if (!archive.live) { seek(archive.total - 1); return; }
        plot.stopMotion();
        SpectrogramUIViewState.instance.fitTime = false;
        SpectrogramUIViewState.instance.resetVerticalScroll(true);
        // Publishing the top of the page even briefly would make viewportChanged()
        // freeze it as history before we reached the current recording tail.
        activity.showLiveTail();
    }

    private void cancelLiveRead() {
        if (pendingLiveFollow != null) {
            pendingLiveFollow.removeListener();
            pendingLiveFollow = null;
        }
        if (liveRead != null) liveRead.cancel();
        liveRead = null;
    }

    // Follow is a property of the viewport. The raw recording buffer is only
    // one possible supplier for it. Never publish its clipped prefix as a preview.
    Snapshot displayPage(boolean jump) {
        Snapshot page = model.takeSnapshot();
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        if (page.source == null || !page.source.live || page.totalRows() == 0) return page;
        Snapshot shown = plot.getSnapshot();
        if (!state.autoScroll || pending != null) return page;
        if (archive != page.source) bind(page);
        if (plot.getHeight() == 0 && page.firstRow() + page.rowCount() < page.totalRows()) {
            // After recreation the old page knows the new total, but cannot yet
            // show the new rows. Do not lose follow while measuring the viewport.
            if (pendingLiveFollow == null) pendingLiveFollow = OneShotPreDrawListener.add(plot, () -> {
                pendingLiveFollow = null;
                if (archive == page.source && model.archive() == archive && archive.live
                        && !activity.isFinishing() && !activity.isDestroyed()) {
                    state.autoScroll = true;
                    activity.showLiveTail();
                }
            });
            return page;
        }
        SpectrogramMemory.recoverIfPossible();
        long end = page.totalRows();
        int bin = Math.max(1, state.sbin);
        int lines = state.intervalBin == bin && state.intervalLines > 0
                ? state.intervalLines : Math.max(1, plot.linesPerScreen());
        lines = Math.min(lines, Math.max(1, SpectrogramMemory.rows()));
        long first = state.fitTime ? 0 : liveFirst(page.source, end, lines, bin);
        boolean atEnd = page.firstRow() + page.rowCount() == end;
        boolean rawFits = model.tailStart() <= first;
        // Raw updates in place already preserve a live pinch pivot (and must
        // invalidate it on eviction). Only defer a switch of the backing page.
        if (touching && !jump && shown != null && page.source == shown.source
                && page.totalRows() > shown.totalRows() && (page.stride() > 1 || !rawFits)) {
            deferredGrowth = true;
            return null;
        }
        if (state.fitTime && end > (long) lines * bin && plot.getHeight() > 0) {
            long needed = 1 + (end - 1) / lines;
            if (atEnd && page.firstRow() == 0 && page.stride() == 1
                    && needed <= SpectrogramUIViewState.MAX_SBIN && page.canBinRows((int) needed)) {
                state.setSbin((int) needed, PrefHelper.getASSharedPreferences(activity));
                return page;
            }
            if (liveRead == null) loadLivePage(page, lines, bin);
            return null;
        }
        if (atEnd && page.firstRow() <= first && page.stride() == bin
                && (!jump || bin > 1 || model.followsTail() || !rawFits))
            return page;
        if (rawFits && (page.stride() == 1 || bin == 1)) {
            if (jump && !model.followsTail()) model.followTail();
            return model.snapshotForDisplay(true);
        }
        if ((atEnd && page.firstRow() == 0) || plot.getHeight() == 0)
            return page;
        if (liveRead == null) loadLivePage(page, lines, bin);
        return null;
    }

    // Work backwards from the last measurement. A partial group consumes
    // one display line, and every new physical part starts a new group.
    private static long liveFirst(SpectrogramArchive source, long end, int lines, int bin) {
        if (bin == 1) return Math.max(0, end - lines);
        java.util.List<SpectrogramArchive.Part> parts = source.snapshot();
        for (int i = parts.size() - 1; i >= 0; i--) {
            SpectrogramArchive.Part part = parts.get(i);
            long count = Math.min(end - part.first, part.count);
            if (count <= 0) continue;
            long groups = 1 + (count - 1) / bin;
            if (groups >= lines) return part.first + (groups - lines) * bin;
            lines -= (int) groups;
        }
        return 0;
    }

    private void loadLivePage(Snapshot page, int lines, int bin) {
        SpectrogramArchive source = page.source;
        long end = page.totalRows();
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean fit = state.fitTime;
        // Grow automatic overview groups geometrically. Rebuilding the entire
        // overview on every one-line increase in required stride is quadratic.
        long needed = 1 + (end - 1) / lines;
        if (fit && (needed > SpectrogramUIViewState.MAX_SBIN || end > Integer.MAX_VALUE / 2)) {
            state.fitTime = false;
            ToastHelper.showToastOnly(activity, activity.getString(R.string.spg_window_limit));
            plot.post(refresh);
            return;
        }
        int scale = fit && needed > bin
                ? (int) Math.min(SpectrogramUIViewState.MAX_SBIN, Math.max(needed, bin + Math.max(1, bin / 4)))
                : bin;
        int groups = Math.max(lines, windowSize(scale) / scale);
        long earliest = fit ? 0 : liveFirst(source, end, groups, scale);
        long required = fit ? 0 : liveFirst(source, end, lines, scale);
        // A prepared interval can be narrower than the normal pan cache. Avoid
        // reading a new prefix just to fill unused space on each append.
        long start = page.stride() == scale && page.firstRow() <= required
                ? Math.max(earliest, page.firstRow()) : earliest;
        // The group at the left edge must start at the file's own grid origin.
        if (end - start > Integer.MAX_VALUE) {
            ToastHelper.showToastOnly(activity, activity.getString(R.string.spg_window_limit));
            return;
        }
        int size = (int) (end - start);
        AtomSpectraSpectrogramData previous = model.historyPage(source);
        int channels = channelBin();
        CancellationToken token = liveRead = new CancellationToken();
        worker.execute(() -> {
            try {
                token.check();
                AtomSpectraSpectrogramData next = scale == 1
                        ? source.window(start, size, token, ignored -> {}, worker)
                        : SpectrogramBins.window(source, start, size, scale, token, ignored -> {}, previous);
                token.check();
                next.prepare(channels, scale);
                activity.runOnUiThread(() -> {
                    if (liveRead != token) return;
                    liveRead = null;
                    if (archive != source || !source.live || source.lifetime.isCancelled()
                            || !state.autoScroll || state.sbin != bin
                            || state.fitTime != fit || activity.isFinishing() || activity.isDestroyed()) return;
                    if (next.rowCount() < size) {
                        ToastHelper.showToastOnly(activity, activity.getString(R.string.spg_preview_unavailable));
                        return;
                    }
                    if (!model.moveWindow(next, source, start)) return;
                    if (scale != bin) state.setSbin(scale, PrefHelper.getASSharedPreferences(activity));
                    activity.showLiveTail();
                    activity.pageColorsReady();
                });
            } catch (Exception e) {
                activity.runOnUiThread(() -> {
                    if (liveRead != token) return;
                    liveRead = null;
                    if (model.archive() != source) return;
                    AtomSpectraLog.error(activity, LogTag.SPECTROGRAM_ACT, "Cannot extend live page", e);
                    ToastHelper.showToastOnly(activity, activity.getString(R.string.spectrogram_load_error, e.getMessage()));
                });
            }
        });
    }

    void seek(long row) {
        seek(row, -1);
    }

    private void seek(long row, long top) {
        seek(row, top, 0);
    }

    private void seek(long row, long top, int interval) {
        if (archive == null || row < 0 || row >= archive.total) return;
        cancel();
        Snapshot s = plot.getSnapshot();
        if (interval == 0) holdViewport();
        int bin = SpectrogramUIViewState.instance.sbin;
        long start = pageStart(row, bin, false, top);
        long half = (long) plot.linesPerScreen() * bin / 2;
        plot.stopMotion();
        if (s.atRow(row) != null && (top < 0 || s.atRow(top) != null)
                && (s.stride() == 1 || s.stride() == bin)
                && (start == s.firstRow() || s.rowCount() == archive.total
                || s.stride() == bin && (top >= 0
                ? top + (long) plot.linesPerScreen() * bin <= s.firstRow() + s.rowCount()
                : row - half >= s.firstRow() && row + half < s.firstRow() + s.rowCount()))) {
            applyInterval(bin, interval);
            if (top >= 0) plot.alignTop(s.atRow(top));
            else plot.centerOn(s.atRow(row));
        } else load(s, start, row, false, bin, null, 0, null, top, interval);
    }

    void openSlice(SpectrogramArchive source, long first, long last) {
        openSlice(source, first, last, true);
    }

    void openEvent(SpectrogramArchive source, SpectrogramEventSearch.Hit hit) {
        openSlice(source, hit.range.first, hit.range.last, false);
    }

    private void openSlice(SpectrogramArchive source, long first, long last, boolean inspect) {
        Snapshot s = plot.getSnapshot();
        if (archive != source || s == null || s.source != source || first < 0 || last < first
                || last >= s.totalRows() || s.rowCount() == 0) return;
        cancel();
        plot.cancelSlice();
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        state.clearIntervalZoom();
        state.selectRegion(false);
        state.fgLeftBound = s.project(first);
        state.fgRightBound = s.project(last);
        state.autoScroll = false;
        state.fitTime = false;
        model.hold(s);
        refresh.run();
        if (first == last && inspect) {
            inspectPeak(first);
            return;
        }
        // The spectrum panel and event bar can both change the height of the plot.
        // Use the actual space left after layout, including in landscape.
        pendingSliceFit = OneShotPreDrawListener.add(plot, () -> {
            pendingSliceFit = null;
            if (archive == source && !activity.isFinishing() && !activity.isDestroyed())
                fitSlice(first, last, Math.max(1, plot.linesPerScreen() * 4 / 5), false);
        });
        plot.invalidate();
    }

    private void fitSlice(long first, long last, int lines, boolean fillWindow) {
        long center = first + (last - first) / 2;

        int bin = (int) Math.min(SpectrogramUIViewState.MAX_SBIN, (last - first) / lines + 1);
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        int interval = 0;
        if (fillWindow) {
            // Include the groups containing both boundaries of the requested interval.
            long groups = last / bin - first / bin + 1;
            interval = (int) Math.min(lines + 1L, groups);
            center = Math.min(last, (first / bin + groups / 2) * bin);
        }
        if (bin == 1 && plot.getSnapshot().stride() == 1 && state.sbin == 1) seek(center, -1, interval);
        else if (bin == 1) detail(center, interval);
        else load(plot.getSnapshot(), pageStart(center, bin), center, false, bin, null, 0, null, -1, interval);
    }

    // Only the page that actually reaches the screen may change the manual pitch.
    // A normal seek keeps the current interval. Opening a slice already reset it.
    private void applyInterval(int bin, int interval) {
        if (interval == 0) return;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        holdViewport();
        state.clearIntervalZoom();
        state.intervalBin = bin;
        state.intervalLines = interval;
    }

    private void holdViewport() {
        SpectrogramUIViewState.instance.fitTime = false;
        SpectrogramUIViewState.instance.autoScroll = false;
        model.hold(plot.getSnapshot());
    }

    void inspectPeak(long row) {
        SpectrogramArchive source = archive;
        if (source == null || row < 0 || row >= source.total) return;
        detail(row);
        AtomSpectraSpectrogramData.SegmentExportRange range = source.range(row, row).ranges.get(0);
        worker.execute(() -> {
            try (SpectrogramReader reader = new SpectrogramReader(
                    new java.io.File(range.spectrogramFileName.getPath()), range.version)) {
                reader.readRange(range.fileFromDelta, range.fileToDelta + 1, raw -> {
                    int highest = 0;
                    long total = 0;
                    for (int i = 0; i < raw.counts.length; i++) {
                        if (raw.counts[i] > raw.counts[highest]) highest = i;
                        total += raw.counts[i];
                    }
                    String time = raw.millis == 0 ? "" : java.text.DateFormat.getDateTimeInstance()
                            .format(new java.util.Date(raw.millis));
                    String message = activity.getString(R.string.spg_peak_row, row + 1, time,
                            total, highest, raw.counts[highest]);
                    activity.runOnUiThread(() -> {
                        if (archive == source && !activity.isDestroyed() && !activity.isFinishing())
                            ToastHelper.showToastOnly(activity, message);
                    });
                });
            } catch (java.io.IOException e) {
                AtomSpectraLog.error(activity, LogTag.SPECTROGRAM_ACT, "Cannot read peak", e);
            }
        });
    }

    int requestedBin() {
        return requestedBin > 0 ? requestedBin : SpectrogramUIViewState.instance.sbin;
    }

    boolean changeBin(int bin, long focus, TimeAnchor point) {
        cancel();
        if (focus < 0) SpectrogramUIViewState.instance.clearIntervalZoom();
        Snapshot s = plot.getSnapshot();
        if (archive == null || s == null || s.rowCount() == 0
                || archive.live && s.stride() == 1 && (s.rowCount() == archive.total
                || model.followsTail() && (focus < 0 || s.rowCount() >= (long) plot.linesPerScreen() * bin)))
            return false;
        long center = s.globalRow(plot.captureViewportCenterAnchor());
        if (center < 0) return false;
        if (focus >= 0) center = focus;
        else if (visibleFirst() == 0 && visibleLast() == archive.total - 1) center = archive.total / 2;
        else if (visibleFirst() == 0) center = 0;
        else if (visibleLast() == archive.total - 1) center = archive.total - 1;
        int requested = bin;
        if (focus >= 0 && !archive.live && archive.total <= Integer.MAX_VALUE / 2) {
            long fit = 1 + (archive.total - 1) / Math.max(1, Math.min(plot.linesPerScreen(), SpectrogramMemory.rows()));
            if (fit >= 64 && requested >= fit * .995 && requested < fit) {
                fitRecording(point);
                return true;
            }
            java.util.List<SpectrogramArchive.Part> parts = archive.snapshot();
            // Zooming out to overview was handled by fitRecording(). Spreading
            // from a coarser manual bin must keep the requested native pitch.
            if (requested < fit && parts.size() == 1)
                bin = archive.levels.pinchBin(parts.get(0), requested, SpectrogramMemory.levelRows());
        }
        load(s, bin != requested ? 0 : pageStart(center, bin, focus >= 0), center, false, bin,
                readyZoom, focus >= 0 ? requested : 0, point);
        return true;
    }

    // Keep the current snapshot authoritative until both the regrouped data and
    // its image are ready. A page switch or a newer gesture invalidates the job.
    boolean prepareChannels(int bin, boolean fit, int offset, Runnable commit) {
        Snapshot page = plot.getSnapshot();
        cancelChannels();
        if (archive == null || archive.live || page == null || page.source != archive
                || pending != null || page.rowCount() == 0) return false;
        stopPrefetch();
        int time = SpectrogramUIViewState.instance.sbin;
        SpectrogramRaster.Style style = plot.rasterStyle(fit);
        boolean auto = SpectrogramUIViewState.instance.autoRange;
        int left = plot.channelOffsetBins(offset), columns = scaleColumns(fit);
        int first = plot.firstDisplayLine(), end = plot.endDisplayLine();
        CancellationToken token = channelJob = new CancellationToken();
        worker.execute(() -> {
            try {
                token.check();
                SpectrogramFrame frame = new SpectrogramFrame(page, bin, time);
                token.check();
                frame.raster = (auto ? style.fitted(frame, first, end, left, columns) : style).prepare(frame, token);
                plot.postOnAnimation(new Runnable() {
                    @Override public void run() {
                        if (channelJob != token) return;
                        if (plot.snappingChannels()) {
                            plot.postOnAnimation(this);
                            return;
                        }
                        channelJob = null;
                        plot.endPinch();
                        if (plot.getSnapshot() != page || model.archive() != page.source
                                || SpectrogramUIViewState.instance.sbin != time
                                || frame.hideLast != SpectrogramUIViewState.instance.hideLast
                                || frame.projection != SpectrogramUIViewState.instance.projection
                                || activity.isFinishing() || activity.isDestroyed()) return;
                        page.installFrame(frame);
                        commit.run();
                        plot.applyChannelFrame(frame, fit);
                        activity.pageColorsReady();
                    }
                });
            } catch (java.io.IOException cancelled) {
                // CancellationToken.check() is the only I/O exception here.
            }
        });
        return true;
    }

    void cancelChannels() {
        if (channelJob == null) return;
        channelJob.cancel();
        channelJob = null;
        plot.endPinch();
    }

    private long pageStart(long row, int bin) {
        return pageStart(row, bin, false);
    }

    private long pageStart(long row, int bin, boolean pinch) {
        return pageStart(row, bin, pinch, -1);
    }

    private long pageStart(long row, int bin, boolean pinch, long top) {
        int size = pinch ? pinchSize(bin) : windowSize(bin);
        // A tight memory budget may leave no margin before the requested top row.
        long margin = Math.max(0, size - (long) plot.linesPerScreen() * bin) / 2;
        long preferred = top >= 0 ? top - margin : row - size / 2;
        long start = Math.max(0, Math.min(archive.total - size, preferred));
        return alignedStart(start, bin);
    }

    private long alignedStart(long start, int bin) {
        if (bin == 1) return start;
        for (SpectrogramArchive.Part part : archive.snapshot()) {
            if (start >= part.first && start - part.first < part.count)
                return start - (start - part.first) % bin;
        }
        return start;
    }

    // Load the viewport and a small pan margin first. A regular pan can extend it
    // through the aligned level cache without rereading the overlapping groups.
    private int pinchSize(int bin) {
        int normal = windowSize(bin);
        if (archive.live || bin < 8 || archive.snapshot().size() != 1) return normal;
        int lines = plot.linesPerScreen();
        // Leave enough decoded rows for an immediate half-screen swipe on either side.
        // On very coarse levels cap the extra I/O and let the next pan extend the page.
        int margin = Math.min(lines, Math.max(lines / 3, 16384 / bin));
        return (int) Math.min(normal, (long) bin * (lines + margin + 8));
    }

    private int windowSize(int bin) {
        if (bin == 1) {
            if (archive.live) {
                boolean moving = paging || android.os.SystemClock.uptimeMillis() - lastMove <= 120;
                return SpectrogramMemory.historyRows(plot.linesPerScreen(), moving ? rowsPerMs : 0);
            }
            int screens = SpectrogramMemory.profile() != 0 ? 2 : 6;
            int cap = screens == 2 ? SpectrogramMemory.window(plot.getWidth(), plot.getHeight(), 1)
                    : Math.min(2048, Math.max(1, SpectrogramMemory.rows()));
            return Math.min(cap, Math.max(256, plot.linesPerScreen() * screens + 128));
        }
        int lines = Math.max(1, Math.min(SpectrogramMemory.rows(), plot.linesPerScreen() * 2 + 32));
        // Keep up to four screens together when the archive fits the current budget.
        // The first two zoom steps then pan without a single disk read.
        if (!archive.live && archive.total <= Integer.MAX_VALUE / 2
                && archive.total <= (long) bin * Math.min(Math.min(SpectrogramMemory.rows(),
                SpectrogramMemory.levelRows()), plot.linesPerScreen() * 4 + 8)) return (int) archive.total;
        return (int) Math.min(Integer.MAX_VALUE / 2, (long) lines * bin);
    }

    void pan(int dy, int overflow) {
        cancelLiveRead();
        if (archive == null || pending != null && !paging) return;
        long first = visibleFirst(), last = visibleLast();
        if (first < 0 || last < first || first == 0 && last == archive.total - 1) return;
        Snapshot s = plot.getSnapshot();
        long now = android.os.SystemClock.uptimeMillis();
        long elapsed = now - lastMove;
        if (elapsed > 120 || direction != Integer.signum(dy)) rowsPerMs = 0;
        else if (elapsed > 0) rowsPerMs = .7f * rowsPerMs +
                .3f * Math.abs(dy) / (plot.linePixels() * (float) elapsed);
        lastMove = now;
        direction = Integer.signum(dy);
        long end = s.firstRow() + s.rowCount();
        // Keep the part of each drag that fell outside the buffered page. If the
        // finger reverses, the displayed position becomes authoritative again.
        if (dy > 0 && unconsumedPx < 0 || dy < 0 && unconsumedPx > 0) unconsumedPx = 0;
        if (overflow < 0 && s.firstRow() > 0 || overflow > 0 && end < archive.total)
            unconsumedPx += overflow;
        if (pending != null) return;
        int bin = SpectrogramUIViewState.instance.sbin;
        long margin = Math.min(s.rowCount() / 6, last - first + 32);
        // Start preparing the back buffer before a fast flick reaches the edge.
        // Keep enough overlap for the entire current viewport even on a reversal.
        long lead = 0;
        if (!archive.live || SpectrogramMemory.profile() == 0) {
            long travel = Math.max(0, (s.rowCount() - (last - first + 1)) / 2);
            // Coarse groups can require tens of thousands of physical rows.
            // Start the read early on those pages too. The short page just
            // after a pinch has less margin than a regular panning page.
            long available = Math.max(travel, (windowSize(bin) - (last - first + 1)) / 2);
            margin = Math.min(travel * 3 / 4, margin + Math.round(300 * rowsPerMs * bin));
            lead = Math.min(available / 3, Math.round(150 * rowsPerMs * bin));
        }
        if (dy > 0 ? end == archive.total || last < end - 1 - margin
                   : s.firstRow() == 0 || first > s.firstRow() + margin) return;
        long center = panTarget(s, bin);
        if (center < 0) return;
        long start = pageStart(center + direction * lead, bin);
        if (start == s.firstRow() && windowSize(bin) <= s.rowCount()) {
            if (overflow == 0) return;
            start = pageStart(dy > 0 ? end : s.firstRow() - 1, bin);
        }
        load(s, start, center, true, bin);
    }

    private long panTarget(Snapshot s, int bin) {
        long center = s.globalRow(plot.captureViewportCenterAnchor());
        if (center < 0) return -1;
        long shift = unconsumedPx / plot.linePixels() * bin;
        return center + Math.max(-center, Math.min(archive.total - 1 - center, shift));
    }

    private final Runnable warmAtRest = this::warm;

    // One unpublished alternate view. Row arrays are shared with SpectrogramLevels.
    // Never use a speculative view for an explicit seek, a live source or a cut.
    private static final class DetailBuffer {
        final SpectrogramArchive.Part part;
        final long start, modified, length;
        final int scale, channels;
        final SpectrogramRaster.Style style;
        final AtomSpectraSpectrogramData page;

        DetailBuffer(SpectrogramArchive.Part part, long start, int scale, int channels,
                     SpectrogramRaster.Style style, AtomSpectraSpectrogramData page) {
            this.part = part;
            this.start = start;
            this.scale = scale;
            this.channels = channels;
            this.style = style;
            this.page = page;
            modified = part.file.lastModified();
            length = part.file.length();
        }

        boolean covers(long center, int halfScreen, long total) {
            long margin = (long) halfScreen * scale;
            long end = start + page.rowCount();
            return center >= start && center < end && (start == 0 || center - start >= margin)
                    && (end == total || end - center > margin);
        }

        boolean sameStyle(int bin, int columns, SpectrogramRaster.Style colors) {
            return scale == bin && channels == columns && style.fitWidth == colors.fitWidth
                    && style.projection == colors.projection
                    && style.matches(colors.lut, colors.min, colors.invRange);
        }

        boolean matches(int bin, int columns, SpectrogramRaster.Style colors) {
            return sameStyle(bin, columns, colors) && part.file.length() == length && part.file.lastModified() == modified;
        }
    }

    private int channelBin() {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        return state.fitChannels ? 1 : state.getCbin(activity.getResources().getConfiguration().orientation);
    }

    private int scaleColumns(boolean fit) {
        return !fit && SpectrogramUIViewState.instance.visibleChannelsOnly
                ? plot.channelBinsOnScreen() : Integer.MAX_VALUE;
    }

    private void stopPrefetch() {
        plot.removeCallbacks(warmAtRest);
        if (prefetch != null) prefetch.cancel();
        prefetch = null;
    }

    private void warm() {
        SpectrogramArchive source = archive;
        Snapshot s = plot.getSnapshot();
        if (source == null || source.live || s == null || s.source != source
                || pending != null || SpectrogramMemory.profile() != 0 || !plot.isShown()) return;
        long center = s.globalRow(plot.captureViewportCenterAnchor());
        if (center < 0) return;
        int scale = SpectrogramUIViewState.instance.sbin;
        if (scale != s.stride() || s.rowCount() == source.total && scale == 1) return;
        if (scale >= 8 && nextPinchBin > 0 && direction == 0 && source.snapshot().size() == 1) {
            // Predict the next pinch from the last ratio. Prime only the central screen
            // when the next level is too large to keep in full.
            int predicted = nextPinchBin;
            if (predicted < 2 || source.levels.pinchBin(source.snapshot().get(0), predicted,
                    SpectrogramMemory.levelRows()) != predicted) return;
            int span = pinchSize(predicted);
            long offset = pageStart(center, predicted, true);
            stopPrefetch();
            CancellationToken token = prefetch = new CancellationToken();
            worker.execute(() -> {
                try { warmRange(source, offset, span, predicted, token); }
                catch (java.io.IOException ignored) { /* Foreground reads report failures. */ }
            });
            return;
        }
        if (s.rowCount() == source.total && scale >= 64) return;
        int alternate = scale == 1 ? 2 : scale / 2;
        long start = s.firstRow(), end = start + s.rowCount();
        long anchor = direction < 0 ? start - 1 : end;
        if (anchor < 0 || anchor >= source.total) anchor = direction < 0 ? end : start - 1;
        int size = windowSize(scale);
        long adjacent = anchor < 0 || anchor >= source.total ? -1 : pageStart(anchor, scale);
        if (scale == 1 && direction == 0) adjacent = -1;
        if (visibleFirst() == 0) center = 0;
        else if (visibleLast() == source.total - 1) center = source.total - 1;
        long zoom = pageStart(center, alternate);
        int zoomSize = windowSize(alternate);
        final long next = adjacent;
        stopPrefetch();
        int channels = channelBin();
        SpectrogramRaster.Style style = plot.rasterStyle(SpectrogramUIViewState.instance.fitChannels);
        boolean reuse = readyZoom != null && readyZoom.sameStyle(alternate, channels, style)
                && readyZoom.covers(center, plot.linesPerScreen() / 2 + 2, source.total);
        if (!reuse) readyZoom = null;
        if (reuse && next < 0) return;
        CancellationToken token = prefetch = new CancellationToken();
        boolean panning = next >= 0 && direction != 0;
        worker.execute(() -> {
            try {
                // Both jobs reuse overlaps. A foreground action preempts them at the next row.
                if (panning) warmRange(source, next, size, scale, token);
                AtomSpectraSpectrogramData page = reuse ? null : warmRange(source, zoom, zoomSize, alternate, token);
                if (page != null && scale <= 2 && SpectrogramMemory.profile() == 0) {
                    for (SpectrogramArchive.Part part : source.snapshot()) {
                        if (zoom < part.first || zoom + page.rowCount() > part.first + part.count) continue;
                        DetailBuffer buffer = new DetailBuffer(part, zoom, alternate, channels, style, page);
                        token.check();
                        SpectrogramFrame frame = page.prepare(channels, alternate);
                        frame.raster = style.prepare(frame, token);
                        token.check();
                        activity.runOnUiThread(() -> {
                            // Preparing the raster can itself exhaust the speculative read budget.
                            if (prefetch == token && plot.getSnapshot() == s && SpectrogramMemory.profile() == 0)
                                readyZoom = buffer;
                        });
                        break;
                    }
                }
                if (next >= 0 && !panning) warmRange(source, next, size, scale, token);
            } catch (java.io.IOException ignored) {
                // A foreground request rechecks the file and reports any error.
            }
        });
    }

    private AtomSpectraSpectrogramData warmRange(SpectrogramArchive source, long offset, int size, int bin,
                           CancellationToken token) throws java.io.IOException {
        token.check();
        if (size / bin > SpectrogramMemory.levelRows()) return null;
        return source.levels.window(source, offset, size, bin, token, ignored -> {}, false);
    }

    private void load(Snapshot s, long start, long target, boolean followPan, int scale) {
        load(s, start, target, followPan, scale, null, 0, null);
    }

    private void load(Snapshot s, long requestedStart, long target, boolean followPan, int scale,
                      DetailBuffer buffer, int pinchBin, TimeAnchor point) {
        load(s, requestedStart, target, followPan, scale, buffer, pinchBin, point, -1, 0);
    }

    private void load(Snapshot s, long requestedStart, long target, boolean followPan, int scale,
                      DetailBuffer buffer, int pinchBin, TimeAnchor point, long top, int interval) {
        if (!followPan) direction = 0;
        boolean fromPinch = pinchBin > 0;
        boolean reuseLevel = fromPinch && pinchBin != scale;
        cancelChannels();
        SpectrogramArchive source = archive;
        stopPrefetch();
        paging = followPan;
        boolean fitPage = fitting;
        if (!followPan) plot.stopMotion();
        // pageStart rounds down to the local group boundary. Include the remaining tail.
        int span = reuseLevel ? (int) source.total : fromPinch ? pinchSize(scale) : windowSize(scale);
        readyZoom = null;
        requestedBin = scale;
        int channels = channelBin();
        int width = plot.getWidth(), height = plot.getHeight();
        SpectrogramRaster.Style style = plot.rasterStyle(SpectrogramUIViewState.instance.fitChannels);
        CancellationToken token = new CancellationToken();
        pending = token;
        zoomBin = fromPinch ? pinchBin : point != null ? scale : 0;
        zoomCenter = target;
        zoomPoint = point;
        if (fitPage) {
            overviewStatus.setText(R.string.spg_preparing);
            overviewStatus.setVisibility(View.VISIBLE);
        } else {
            progress.postDelayed(() -> {
                if (pending == token) progress.setVisibility(View.VISIBLE);
            }, 350);
        }
        // A preview of earlier live rows would freeze the tail before the interval is loaded.
        if (point != null || !followPan && !fitPage && (fromPinch || scale != SpectrogramUIViewState.instance.sbin
                && (interval == 0 || !source.live)))
            plot.previewZoom(fromPinch ? pinchBin : scale, s.atRow(target), fromPinch || point != null, point);
        pinchRequest = fitPage && point != null || fromPinch && plot.canReplayZoomTouch(pinchBin);
        int lines = plot.linesPerScreen();
        int halfScreen = lines / 2 + 2;
        boolean partial = plot.partialLastLine();
        SpectrogramUIViewState display = SpectrogramUIViewState.instance;
        boolean firstOverview = fitPage && display.fitTime && s.rowCount() < source.total
                && display.colorFirst == s.firstRow() && display.colorLast == s.firstRow() + s.rowCount() - 1;
        double initialCeiling = display.colorCeiling;
        boolean auto = !source.live && (display.autoRange || firstOverview);
        int left = plot.channelOffsetBins(display.horizontalOffsetPx), columns = scaleColumns(display.fitChannels);
        worker.execute(() -> {
            if (token.isCancelled()) return;
            try {
                boolean hit = !reuseLevel && buffer != null && !followPan && !fitPage && !source.live
                        && s.stride() != scale && buffer.covers(target, halfScreen, source.total)
                        && SpectrogramMemory.profile() == 0 && buffer.matches(scale, channels, style);
                long start = hit ? buffer.start : requestedStart;
                int limit = fitPage || source.total - start - span < scale
                        ? (int) (source.total - start) : span;
                AtomSpectraSpectrogramData page = hit ? buffer.page : scale == 1 && source.live
                        ? source.window(start, limit, token, ignored -> {}, worker)
                        : source.levels.window(source, start, limit, scale, token, value -> {
                            if (fitPage && value % 2 == 0) activity.runOnUiThread(() -> {
                                if (pending == token) overviewStatus.setText(
                                        activity.getString(R.string.spg_fit_progress, Math.min(99, value)));
                            });
                        }, fitPage);
                token.check();
                if (!hit || auto) {
                    SpectrogramFrame prepared = page.prepare(channels, scale);
                    if (!source.live) {
                        SpectrogramRaster.Style colors = style;
                        if (auto && prepared.segments.size() == 1) {
                            int count = prepared.segments.get(0).size();
                            int visible = fitPage ? count : reuseLevel
                                    ? Math.max(1, Math.round(lines * (float) pinchBin / scale)) : lines;
                            int center = (int) ((target - start) / scale);
                            int first = Math.max(0, Math.min(count - visible, center - visible / 2));
                            int end = first + visible + (partial && !reuseLevel ? 1 : 0);
                            colors = style.fitted(prepared, first, end, left, columns);
                        }
                        prepared.raster = colors.prepare(prepared, token);
                    }
                }
                token.check();
                Runnable publish = () -> {
                    long row = followPan ? panTarget(s, scale) : target;
                    long dragPixels = unconsumedPx;
                    long remainder = dragPixels % plot.linePixels();
                    int carry = followPan ?
                            plot.centerRemainder() + (int) remainder : 0;
                    // A second vertical pinch already owns a source point on
                    // the preview. Replaying DOWN on a fitted overview would
                    // pick a different row when its pitch changes.
                    boolean replay = pinchRequest && !projectingGesture && !touches.isEmpty();
                    finishRequest();
                    if (activity.isFinishing() || activity.isDestroyed() || model.archive() != source) return;
                    if (row < 0) { viewportChanged(); return; }
                    if (width != plot.getWidth() || height != plot.getHeight()) {
                        if (fitPage) fitRecording(point);
                        else if (followPan) {
                            // Resizing invalidates the prepared page. Keep following the finger,
                            // including a reversal since the original request and any sub-row carry.
                            unconsumedPx = dragPixels;
                            load(s, pageStart(row, scale), row, true, scale);
                        } else load(s, reuseLevel ? 0 : pageStart(target, scale, fromPinch, top), target, false, scale,
                                null, pinchBin, point, top, interval);
                        return;
                    }
                    long half = (long) plot.linesPerScreen() * scale / 2;
                    if (followPan && (row < start || row - start >= page.rowCount()
                            || start > 0 && row - half < start
                            || start + page.rowCount() < source.total && row + half >= start + page.rowCount())) {
                        long revised = pageStart(row, scale);
                        if (revised != start) {
                            long current = s.globalRow(plot.captureViewportCenterAnchor());
                            unconsumedPx = (row - current) / scale * plot.linePixels() + remainder;
                            load(s, revised, row, true, scale);
                            return;
                        }
                    }
                    if (!model.moveWindow(page, source, start)) return;
                    applyInterval(scale, interval);
                    SpectrogramUIViewState state = SpectrogramUIViewState.instance;
                    if (firstOverview && !state.autoRange && state.colorCeiling == initialCeiling
                            && state.colorFirst == s.firstRow() && state.colorLast == s.firstRow() + s.rowCount() - 1)
                        state.colorCeiling = 0;
                    // Until publication a pan can cancel the overview. The old
                    // page must retain its pitch, even when it uses a cached level.
                    if (fitPage || fromPinch) state.clearIntervalZoom();
                    state.fitTime = fitPage;
                    state.fitPoint = fitPage ? point : null;
                    nextPinchBin = 0;
                    if (fromPinch) {
                        if (!source.live && source.snapshot().size() == 1)
                            nextPinchBin = plot.predictedTimeBin();
                        if (point != null && point.rawLines > 0 && scale == 1) {
                            state.intervalBin = 1;
                            state.intervalLines = point.rawLines;
                        } else if (reuseLevel) {
                            state.pinchBin = pinchBin;
                            state.intervalBin = scale;
                        }
                    }
                    if (state.sbin != scale) state.setSbin(scale, PrefHelper.getASSharedPreferences(activity));
                    state.pin(s);
                    state.resetVerticalScroll(false);
                    activity.publishPage(row, carry, point);
                    if (top >= 0) plot.alignTop(plot.getSnapshot().atRow(top));
                    if (replay) replayTouches();
                    else if (blockedGesture && !touches.isEmpty()
                            && touches.peekLast().getActionMasked() == MotionEvent.ACTION_MOVE)
                        continuePinch(touches.peekLast());
                    if (!fitPage && !source.live) {
                        plot.removeCallbacks(warmAtRest);
                        plot.postDelayed(warmAtRest, 120);
                    }
                };
                activity.runOnUiThread(() -> {
                    if (pending != token) return;
                    if (followPan && !plot.fitsStoredLines(1)) {
                        // A collapsed plot has no center. Keep the request cancellable until layout.
                        pendingPanLayout = (v, l, t, r, b, oldL, oldT, oldR, oldB) -> {
                            if (plot.fitsStoredLines(1) && pending == token) publish.run();
                        };
                        plot.addOnLayoutChangeListener(pendingPanLayout);
                    } else publish.run();
                });
            } catch (Exception e) {
                activity.runOnUiThread(() -> {
                    if (pending != token) return;
                    cancel();
                    if (model.archive() != source) return;
                    if (fitPage) {
                        SpectrogramUIViewState.instance.fitTime = false;
                        refresh.run();
                    }
                    viewportChanged();
                    if (e instanceof SpectrogramBins.Incompatible) {
                        SpectrogramUIViewState.instance.fitTime = false;
                        ToastHelper.showToastOnly(activity, activity.getString(R.string.spg_incompatible_bin));
                        return;
                    }
                    AtomSpectraLog.error(activity, LogTag.SPECTROGRAM_ACT, "Cannot read archive", e);
                    ToastHelper.showToastOnly(activity, activity.getString(R.string.spectrogram_load_error, e.getMessage()));
                });
            }
        });
    }

    private boolean pinchRequest, blockedGesture, projectingGesture;
    private int zoomBin, gestureBin;
    private PinchAxis gestureAxis = PinchAxis.UNDECIDED;
    private MotionEvent axisMove; // Owned and recycled by touches.
    private long zoomCenter, gestureCenter;
    private TimeAnchor zoomPoint, gesturePoint;
    private boolean trimAfterGesture;
    private final java.util.ArrayDeque<MotionEvent> touches = new java.util.ArrayDeque<>();

    // Both GestureDetector and the plot must see DOWN on the same projection.
    // Keep DOWN, the pointer transitions and the latest movement. A completed
    // vertical pinch supersedes the pending target even on an incomplete page.
    boolean deferTouch(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            touching = true;
            deferredGrowth = liveRead != null;
            cancelLiveRead();
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            touching = false;
            if (deferredGrowth) {
                deferredGrowth = false;
                plot.post(refresh);
            }
        }
        if (action == MotionEvent.ACTION_DOWN) {
            // The first page is usable while the overview builds. A gesture takes
            // ownership of the viewport, including before the first pre-draw.
            Snapshot page = plot.getSnapshot();
            if (zoomPoint == null && archive != null && !archive.live && page != null && page.source == archive
                    && (fitting || pendingOverviewFit != null
                    || pending == null && SpectrogramUIViewState.instance.fitTime && page.rowCount() < archive.total)) {
                SpectrogramUIViewState.instance.fitTime = false;
                cancel();
                // A cancelled overview can no longer replace the oversized page.
                trimAfterGesture = page.storedRows() > SpectrogramMemory.rows();
            }
            discardTouches();
            blockedGesture = pending != null && !paging;
            gestureBin = zoomBin;
            gestureCenter = zoomCenter;
            gesturePoint = zoomPoint;
        } else if (trimAfterGesture && (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)) {
            trimAfterGesture = false;
            Snapshot page = plot.getSnapshot();
            plot.postOnAnimation(new Runnable() {
                @Override public void run() {
                    if (page == null || page != plot.getSnapshot() || page.source != archive
                            || pending != null || !plot.isShown()) return;
                    // POINTER_UP may still be preparing a horizontal pinch. Trimming
                    // first would cancel its channel job and lose the user's zoom.
                    if (channelJob != null) plot.postOnAnimation(this);
                    else if (page.storedRows() > SpectrogramMemory.rows()) trim();
                }
            });
        }
        if (!blockedGesture) return false;
        // A gesture-driven overview can be superseded by another time pinch.
        // A one-finger drag must instead regain control of the current page.
        if (fitting && zoomPoint != null && !touches.isEmpty() && event.getPointerCount() == 1
                && (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP) && touches.size() <= 2
                && touches.peekLast().getPointerCount() == 1) {
            MotionEvent down = touches.peekFirst();
            int slop = android.view.ViewConfiguration.get(activity).getScaledTouchSlop();
            if (Math.hypot(event.getX() - down.getX(), event.getY() - down.getY()) >= slop) {
                SpectrogramUIViewState.instance.fitTime = false;
                finishRequest();
                // Deliver the final sample through the listener too. Replaying only
                // DOWN after a fast UP would leave automatic contrast suspended.
                touches.add(MotionEvent.obtainNoHistory(event));
                replayTouches();
                return true;
            }
        }
        if ((action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_POINTER_UP)
                && continuePinch(event) && action == MotionEvent.ACTION_POINTER_UP) return true;
        if (projectingGesture && action != MotionEvent.ACTION_MOVE) restoreProjection();
        if (action == MotionEvent.ACTION_CANCEL || event.getPointerCount() > 2 || touches.size() >= 16)
            discardTouches();
        else if (gestureBin > 0 && (action == MotionEvent.ACTION_DOWN || !touches.isEmpty())) {
            // Replay needs both the movement that locked the axis and the latest position.
            if (action == MotionEvent.ACTION_MOVE && touches.peekLast() != axisMove
                    && touches.peekLast().getActionMasked() == action)
                touches.removeLast().recycle();
            touches.add(MotionEvent.obtainNoHistory(event));
            if (axisMove == null && gestureAxis != PinchAxis.UNDECIDED) axisMove = touches.peekLast();
        }
        if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_UP) {
            blockedGesture = false;
            if (!pinchRequest) discardTouches();
        }
        return true;
    }

    private boolean continuePinch(MotionEvent event) {
        if (gestureBin <= 0 || event.getPointerCount() != 2) return false;
        MotionEvent start = null;
        for (MotionEvent touch : touches) {
            // Like the plot, ignore the rest of the gesture after either finger lifts.
            if (touch.getActionMasked() == MotionEvent.ACTION_POINTER_UP) return false;
            if (touch.getActionMasked() == MotionEvent.ACTION_POINTER_DOWN) start = touch;
        }
        if (start == null) return false;
        if (gestureAxis == PinchAxis.UNDECIDED) gestureAxis = plot.pendingAxis(touches.peekFirst(), start, event);
        boolean moved = plot.continueTimeZoom(start, event, gestureAxis, gestureBin, gestureCenter, gesturePoint);
        if (event.getActionMasked() == MotionEvent.ACTION_MOVE) {
            if (moved) projectingGesture = true;
            else if (projectingGesture) restoreProjection();
        }
        return moved;
    }

    private void restoreProjection() {
        projectingGesture = false;
        plot.clearZoomPreview();
        if (zoomBin > 0) plot.previewZoom(zoomBin, plot.getSnapshot().atRow(zoomCenter), true, zoomPoint);
    }

    private void replayTouches() {
        java.util.ArrayDeque<MotionEvent> events = new java.util.ArrayDeque<>(touches);
        touches.clear();
        axisMove = null;
        while (!events.isEmpty()) {
            MotionEvent event = events.remove();
            plot.dispatchTouchEvent(event);
            event.recycle();
        }
    }

    private void discardTouches() {
        if (projectingGesture) restoreProjection();
        gestureBin = 0;
        gesturePoint = null;
        axisMove = null;
        gestureAxis = PinchAxis.UNDECIDED;
        while (!touches.isEmpty()) touches.remove().recycle();
    }

    void interruptPan() {
        cancelChannels();
        if (paging) cancel();
    }

    void releaseCache() {
        stopPrefetch();
        readyZoom = null;
        nextPinchBin = 0;
        worker.clear();
        if (archive != null) archive.clearLevels();
    }

    private int memoryProfile = SpectrogramMemory.profile();

    void resume() {
        // Returning from another activity does not by itself imply memory pressure.
        SpectrogramMemory.recoverIfPossible();
        int profile = SpectrogramMemory.profile();
        Snapshot page = plot.getSnapshot();
        if (profile != memoryProfile || profile == 2 || page != null && page.storedRows() > SpectrogramMemory.rows())
            trim();
        memoryProfile = profile;
    }

    void trim() {
        // resume() may trim before the first layout on a low-memory device.
        // The scheduled fit will use the new budget and has no worker to cancel yet.
        if (pendingOverviewFit != null || pendingLiveFollow != null) {
            releaseCache();
            return;
        }
        cancel();
        releaseCache();
        Snapshot s = plot.getSnapshot();
        if (archive == null) return;
        // A held history page and the writing tail use separate buffers. Even a
        // small history page can hide a tail that still exceeds the new limit.
        if (archive.live) model.trimTail();
        if (s == null || s.storedRows() <= SpectrogramMemory.rows()) return;
        long center = s.globalRow(plot.captureViewportCenterAnchor());
        if (archive.live && model.followsTail()) {
            activity.showLiveTail();
        } else if (center >= 0) {
            int bin = SpectrogramUIViewState.instance.sbin;
            load(s, pageStart(center, bin), center, false, bin);
        }
    }

    void cancel() {
        rowsPerMs = 0;
        trimAfterGesture = false;
        discardTouches();
        finishRequest();
    }

    private void finishRequest() {
        cancelLiveRead();
        projectingGesture = false;
        if (pendingPanLayout != null) {
            plot.removeOnLayoutChangeListener(pendingPanLayout);
            pendingPanLayout = null;
        }
        if (pendingOverviewFit != null) {
            pendingOverviewFit.removeListener();
            pendingOverviewFit = null;
        }
        if (pendingSliceFit != null) {
            pendingSliceFit.removeListener();
            pendingSliceFit = null;
        }
        pinchRequest = false;
        zoomBin = 0;
        zoomPoint = null;
        cancelChannels();
        stopPrefetch();
        paging = false;
        unconsumedPx = 0;
        plot.clearZoomPreview();
        overviewStatus.setVisibility(View.GONE);
        fitting = false;
        requestedBin = 0;
        if (pending != null) pending.cancel();
        pending = null;
        location.waitForSeek(false);
        progress.setVisibility(View.GONE);
    }

    void close() {
        cancel();
        readyZoom = null;
        if (archive != null) {
            if (archive.live || SpectrogramMemory.profile() != 0 || model.archive() != archive)
                archive.clearLevels();
            else archive.levels.retainOverview(SpectrogramMemory.levelRows() * 3 / 4);
        }
        location.close();
        worker.close();
    }
}
