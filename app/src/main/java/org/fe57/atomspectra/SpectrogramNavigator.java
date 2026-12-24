package org.fe57.atomspectra;

import android.view.View;
import android.view.MotionEvent;
import android.app.AlertDialog;
import android.widget.EditText;
import android.text.InputType;

import androidx.core.view.OneShotPreDrawListener;

import org.fe57.atomspectra.AtomSpectraSpectrogramData.Snapshot;

/** Navigates an imported archive in file order. Only the UI thread swaps complete pages. */
final class SpectrogramNavigator {
    private final AtomSpectraSpectrogram activity;
    private final AtomSpectraSpectrogramView plot;
    private final Runnable refresh;
    private final AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
    private final View panel, progress;
    private final SpectrogramRangeLabel label;
    private final View go;
    private final SpectrogramPositionView location;
    private final View firstButton, previousButton, nextButton, lastButton;
    private final SpectrogramWindowLoader worker = new SpectrogramWindowLoader();
    private final SpectrogramLevels levels = new SpectrogramLevels();
    private CancellationToken pending, prefetch;
    private OneShotPreDrawListener pendingSliceFit;
    private CancellationToken channelJob;
    private DetailBuffer readyZoom;
    private boolean paging;
    private long unconsumedPx;
    private int direction;
    private long lastMove;
    private float rowsPerMs;
    private int requestedBin;
    private SpectrogramArchive archive;

    SpectrogramNavigator(AtomSpectraSpectrogram activity, AtomSpectraSpectrogramView plot, Runnable refresh) {
        this.activity = activity;
        this.plot = plot;
        this.refresh = refresh;
        panel = activity.findViewById(R.id.spgNavigation);
        progress = activity.findViewById(R.id.spgReading);
        label = activity.findViewById(R.id.spgWindowInfo);
        go = activity.findViewById(R.id.spgGo);
        location = activity.findViewById(R.id.spgLocation);
        go.setOnClickListener(v -> jump());
        firstButton = activity.findViewById(R.id.spgFirst);
        previousButton = activity.findViewById(R.id.spgPrevious);
        nextButton = activity.findViewById(R.id.spgNext);
        lastButton = activity.findViewById(R.id.spgLast);
        firstButton.setOnClickListener(v -> seek(0));
        previousButton.setOnClickListener(v -> step(-1));
        nextButton.setOnClickListener(v -> step(1));
        lastButton.setOnClickListener(v -> follow());
        label.setOnClickListener(v -> jump());
        panel.addOnLayoutChangeListener((v, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            if (r - l != oldR - oldL) {
                // A restored detail page can hide the jump button during layout.
                // Let the weighted label reclaim its width after this pass.
                panel.post(() -> {
                    if (!panel.isAttachedToWindow()) return;
                    viewportChanged();
                    label.requestLayout();
                });
            }
        });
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
        if (opened && archive != null && !archive.live && SpectrogramUIViewState.instance.fitTime) {
            if (snapshot.rowCount() < archive.total) plot.setReading(true);
            plot.post(() -> {
                if (archive == next && !activity.isDestroyed() && !activity.isFinishing()
                        && SpectrogramUIViewState.instance.fitTime && pending == null && !resumeFit) fitRecording();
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

    private boolean sharedTitle;
    private long nextLabelTime;
    private boolean labelQueued;
    private final Runnable refreshLabel = () -> {
        labelQueued = false;
        long first = visibleFirst(), last = visibleLast();
        if (archive != null && first >= 0 && last >= first) showPosition(first, last);
    };

    void shareTitleSpace(boolean shared) {
        sharedTitle = shared;
        viewportChanged();
    }

    void viewportChanged() {
        if (archive == null) return;
        long first = visibleFirst(), last = visibleLast();
        if (first < 0 || last < first) return;
        boolean whole = first == 0 && last == archive.total - 1;
        if (!whole && !archive.live && pending == null && !fitting) {
            plot.removeCallbacks(warmAtRest);
            plot.postDelayed(warmAtRest, 220);
        }
        boolean compact = whole || fitting;
        float width = panel.getWidth() / panel.getResources().getDisplayMetrics().density;
        boolean edges = !compact && !sharedTitle && width >= 344;
        boolean steps = !compact && width >= 214;
        firstButton.setVisibility(edges ? View.VISIBLE : View.GONE);
        lastButton.setVisibility(edges ? View.VISIBLE : View.GONE);
        previousButton.setVisibility(steps ? View.VISIBLE : View.GONE);
        nextButton.setVisibility(steps ? View.VISIBLE : View.GONE);
        go.setVisibility(compact && !sharedTitle && width >= 290 ? View.VISIBLE : View.GONE);
        location.setRange(first, last, archive.total);
        // The position marker tracks every frame. Avoid re-laying out the text
        // for every motion sample and always display the final range.
        long delay = nextLabelTime - android.os.SystemClock.uptimeMillis();
        if (!compact && plot.scrollingTime() && delay > 0) {
            if (!labelQueued) labelQueued = label.postDelayed(refreshLabel, delay);
        } else {
            if (labelQueued) label.removeCallbacks(refreshLabel);
            labelQueued = false;
            showPosition(first, last);
        }
        enable(firstButton, first > 0);
        enable(previousButton, first > 0);
        enable(nextButton, last < archive.total - 1);
        enable(lastButton, last < archive.total - 1 || archive.live && !model.followsTail());
    }

    private void showPosition(long first, long last) {
        nextLabelTime = android.os.SystemClock.uptimeMillis() + 64;
        String text = fitting ? activity.getString(R.string.spg_loading, percent)
                : first == 0 && last == archive.total - 1 ? activity.getString(R.string.spg_whole, archive.total)
                : activity.getString(R.string.spg_position_rows, first + 1, last + 1, archive.total);
        label.show(text);
    }

    private void step(int direction) {
        long first = visibleFirst(), last = visibleLast();
        if (archive == null || first < 0 || last < first) return;
        long center = first + (last - first) / 2;
        long step = Math.max(1, (last - first + 1) * 9 / 10);
        seek(direction < 0 ? Math.max(0, center - step) : center + Math.min(step, archive.total - 1 - center));
    }

    private void jump() {
        SpectrogramArchive source = archive;
        if (source == null) return;
        EditText input = new EditText(activity);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setSingleLine();
        input.setText(Long.toString(Math.max(0, visibleFirst()) + 1));
        input.selectAll();
        android.widget.LinearLayout fields = new android.widget.LinearLayout(activity);
        fields.setOrientation(android.widget.LinearLayout.VERTICAL);
        fields.addView(input);
        AlertDialog dialog = new AlertDialog.Builder(activity).setTitle(R.string.spg_ui_jump)
                .setMessage(activity.getString(R.string.spg_jump_limit, source.total))
                .setView(fields).setNeutralButton(R.string.spg_fit, (d, w) -> fitRecording())
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.spg_go, null).create();
        if (firstButton.getVisibility() != View.VISIBLE && !SpectrogramUIViewState.instance.fitTime) {
            android.widget.LinearLayout shortcuts = new android.widget.LinearLayout(activity);
            fields.addView(shortcuts);
            for (int id : new int[]{R.string.spg_ui_first, R.string.spg_ui_last}) {
                android.widget.Button button = new android.widget.Button(activity);
                button.setText(id);
                button.setOnClickListener(v -> {
                    dialog.dismiss();
                    if (archive != source) return;
                    if (id == R.string.spg_ui_first) seek(0);
                    else follow();
                });
                shortcuts.addView(button, new android.widget.LinearLayout.LayoutParams(0, -2, 1));
            }
        }
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            try {
                long row = Long.parseLong(input.getText().toString());
                if (row <= 0 || row > source.total) throw new NumberFormatException();
                dialog.dismiss();
                if (archive == source) detail(row - 1);
            } catch (NumberFormatException e) {
                input.setError(activity.getString(R.string.spg_bad_range));
            }
        });
    }

    private boolean fitting, resumeFit;

    void pause() {
        plot.stopMotion();
        resumeFit = fitting;
        cancel();
    }
    private int percent;

    void fitRecording() {
        if (archive == null || archive.total < 1 || plot.getHeight() == 0) return;
        plot.stopMotion();
        cancel();
        Snapshot s = plot.getSnapshot();
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        long lines = Math.max(1, Math.min(plot.linesPerScreen(), Math.max(1, SpectrogramMemory.rows())));
        long need = 1 + (archive.total - 1) / lines;
        if (need > SpectrogramUIViewState.MAX_SBIN || archive.total > Integer.MAX_VALUE / 2) {
            state.fitTime = false;
            plot.setReading(false);
            ToastHelper.showToastOnly(activity, activity.getString(R.string.spg_window_limit));
            return;
        }
        // Reuse a fitted archive across layout changes if every line still fits.
        if (state.fitTime && s.rowCount() == archive.total && s.stride() > 1
                && plot.fitsStoredLines(s.storedRows())) return;
        int bin = (int) need;
        if (s.rowCount() == archive.total && (s.stride() == bin || s.stride() == 1 && s.canBinRows(bin))) {
            state.fitTime = true;
            if (state.sbin != bin) state.setSbin(bin, PrefHelper.getASSharedPreferences(activity));
            state.resetVerticalScroll(false);
            refresh.run();
            return;
        }
        if (state.fitTime && s.rowCount() < archive.total) plot.setReading(true);
        fitting = true;
        percent = 0;
        viewportChanged();
        load(s, 0, 0, false, bin);
    }

    void detail(long row) {
        if (archive == null || row < 0 || row >= archive.total) return;
        cancel();
        Snapshot s = plot.getSnapshot();
        if (s.stride() == 1 && s.atRow(row) != null && s.rowCount() == archive.total) {
            SpectrogramUIViewState.instance.setSbin(1, PrefHelper.getASSharedPreferences(activity));
            SpectrogramUIViewState.instance.fitTime = false;
            refresh.run();
            seek(row);
        } else load(s, pageStart(row, 1), row, false, 1);
    }

    void follow() {
        if (archive == null || archive.total == 0) return;
        cancel();
        if (!archive.live) { seek(archive.total - 1); return; }
        SpectrogramUIViewState.instance.fitTime = false;
        model.followTail();
        SpectrogramUIViewState.instance.resetVerticalScroll(true);
        refresh.run();
        plot.centerOn(plot.getSnapshot().atRow(plot.getSnapshot().totalRows() - 1));
    }

    void seek(long row) {
        if (archive == null || row < 0 || row >= archive.total) return;
        cancel();
        Snapshot s = plot.getSnapshot();
        SpectrogramUIViewState.instance.fitTime = false;
        int bin = SpectrogramUIViewState.instance.sbin;
        long start = pageStart(row, bin);
        SpectrogramUIViewState.instance.autoScroll = false;
        model.hold(s);
        long half = (long) plot.linesPerScreen() * bin / 2;
        plot.stopMotion();
        if (s.atRow(row) != null && (s.stride() == 1 || s.stride() == bin)
                && (start == s.firstRow() || s.rowCount() == archive.total
                || s.stride() == bin && row - half >= s.firstRow()
                && row + half < s.firstRow() + s.rowCount())) {
            plot.centerOn(s.atRow(row));
        }
        else load(s, start, row, false, bin);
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
                fitSlice(first, last);
        });
        plot.invalidate();
    }

    private void fitSlice(long first, long last) {
        long center = first + (last - first) / 2;
        int lines = Math.max(1, plot.linesPerScreen() * 4 / 5);
        int bin = (int) Math.min(SpectrogramUIViewState.MAX_SBIN, (last - first) / lines + 1);
        if (bin == 1 && plot.getSnapshot().stride() == 1 && SpectrogramUIViewState.instance.sbin == 1) seek(center);
        else if (bin == 1) detail(center);
        else load(plot.getSnapshot(), pageStart(center, bin), center, false, bin);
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

    boolean changeBin(int bin) {
        return changeBin(bin, -1);
    }

    boolean changeBin(int bin, long focus) {
        cancel();
        Snapshot s = plot.getSnapshot();
        if (archive == null || s == null || s.rowCount() == 0
                || archive.live && s.stride() == 1 && (s.rowCount() == archive.total || model.followsTail()))
            return false;
        long center = s.globalRow(plot.captureViewportCenterAnchor());
        if (center < 0) return false;
        if (focus >= 0) center = focus;
        else if (visibleFirst() == 0 && visibleLast() == archive.total - 1) center = archive.total / 2;
        else if (visibleFirst() == 0) center = 0;
        else if (visibleLast() == archive.total - 1) center = archive.total - 1;
        load(s, pageStart(center, bin), center, false, bin, readyZoom, focus >= 0);
        return true;
    }

    // Keep the current snapshot authoritative until both the regrouped data and
    // its image are ready. A page switch or a newer gesture invalidates the job.
    boolean prepareChannels(int bin, boolean fit, Runnable commit) {
        Snapshot page = plot.getSnapshot();
        cancelChannels();
        if (archive == null || archive.live || page == null || page.source != archive
                || pending != null || page.rowCount() == 0) return false;
        stopPrefetch();
        int time = SpectrogramUIViewState.instance.sbin;
        SpectrogramRaster.Style style = plot.rasterStyle(fit);
        CancellationToken token = channelJob = new CancellationToken();
        worker.execute(() -> {
            try {
                token.check();
                SpectrogramFrame frame = new SpectrogramFrame(page, bin, time);
                token.check();
                frame.raster = style.prepare(frame, token);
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
                    }
                });
            } catch (java.io.IOException cancelled) {
                // CancellationToken.check() is the only I/O exception here.
            }
        });
        return true;
    }

    private void cancelChannels() {
        if (channelJob == null) return;
        channelJob.cancel();
        channelJob = null;
        plot.endPinch();
    }

    private long pageStart(long row, int bin) {
        int size = windowSize(bin);
        long start = Math.max(0, Math.min(archive.total - size, row - size / 2));
        if (bin == 1) return start;
        for (SpectrogramArchive.Part part : archive.snapshot()) {
            if (start >= part.first && start - part.first < part.count)
                return start - (start - part.first) % bin;
        }
        return start;
    }

    private int windowSize(int bin) {
        if (bin == 1) {
            int screens = archive.live || SpectrogramMemory.profile() != 0 ? 2 : 6;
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
        if (archive == null || pending != null && !paging) return;
        long first = visibleFirst(), last = visibleLast();
        if (first < 0 || last < first || first == 0 && last == archive.total - 1) return;
        Snapshot s = plot.getSnapshot();
        if (dy < 0) {
            SpectrogramUIViewState.instance.autoScroll = false;
            model.hold(s);
        }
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
        if (!archive.live && bin <= 2) {
            long travel = Math.max(0, (s.rowCount() - (last - first + 1)) / 2);
            margin = Math.min(travel * 3 / 4, margin + Math.round(300 * rowsPerMs * bin));
            lead = Math.min(travel / 3, Math.round(150 * rowsPerMs * bin));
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
        worker.execute(() -> {
            try {
                // Both jobs reuse overlaps. A foreground action preempts them at the next row.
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
                            if (prefetch == token && plot.getSnapshot() == s) readyZoom = buffer;
                        });
                        break;
                    }
                }
                if (next >= 0) warmRange(source, next, size, scale, token);
            } catch (java.io.IOException ignored) {
                // A foreground request rechecks the file and reports any error.
            }
        });
    }

    private AtomSpectraSpectrogramData warmRange(SpectrogramArchive source, long offset, int size, int bin,
                           CancellationToken token) throws java.io.IOException {
        token.check();
        if (size / bin > SpectrogramMemory.levelRows()) return null;
        return levels.window(source, offset, size, bin, token, ignored -> {}, false);
    }

    private void load(Snapshot s, long start, long target, boolean followPan, int scale) {
        load(s, start, target, followPan, scale, null, false);
    }

    private void load(Snapshot s, long requestedStart, long target, boolean followPan, int scale,
                      DetailBuffer buffer, boolean fromPinch) {
        cancelChannels();
        SpectrogramArchive source = archive;
        stopPrefetch();
        paging = followPan;
        boolean fitPage = fitting;
        if (!followPan) plot.stopMotion();
        // pageStart rounds down to the local group boundary. Include the remaining tail.
        int span = windowSize(scale);
        readyZoom = null;
        requestedBin = scale;
        int channels = channelBin();
        int width = plot.getWidth(), height = plot.getHeight();
        SpectrogramRaster.Style style = plot.rasterStyle(SpectrogramUIViewState.instance.fitChannels);
        CancellationToken token = new CancellationToken();
        pending = token;
        pinchRequest = fromPinch && plot.canReplayZoomTouch(scale);
        progress.postDelayed(() -> {
            if (pending == token) progress.setVisibility(View.VISIBLE);
        }, 180);
        if (!followPan && !fitPage && scale != SpectrogramUIViewState.instance.sbin)
            plot.previewZoom(scale, s.atRow(target), fromPinch);
        int halfScreen = plot.linesPerScreen() / 2 + 2;
        worker.execute(() -> {
            if (token.isCancelled()) return;
            try {
                boolean hit = buffer != null && !followPan && !fitPage && !source.live
                        && s.stride() != scale && buffer.covers(target, halfScreen, source.total)
                        && SpectrogramMemory.profile() == 0 && buffer.matches(scale, channels, style);
                long start = hit ? buffer.start : requestedStart;
                int limit = fitPage || source.total - start - span < scale
                        ? (int) (source.total - start) : span;
                AtomSpectraSpectrogramData page = hit ? buffer.page : scale == 1 && source.live
                        ? source.window(start, limit, token, ignored -> {}, worker)
                        : levels.window(source, start, limit, scale, token, value -> {
                            if (fitPage) activity.runOnUiThread(() -> {
                                if (pending == token) { percent = value; viewportChanged(); }
                            });
                        }, fitPage);
                token.check();
                if (!hit) {
                    SpectrogramFrame prepared = page.prepare(channels, scale);
                    if (!source.live) prepared.raster = style.prepare(prepared, token);
                }
                token.check();
                activity.runOnUiThread(() -> {
                    if (pending != token) return;
                    long row = followPan ? panTarget(s, scale) : target;
                    long remainder = unconsumedPx % plot.linePixels();
                    int carry = followPan && scale <= 2 && !source.live ?
                            plot.centerRemainder() + (int) remainder : 0;
                    boolean replay = pinchRequest && !touches.isEmpty();
                    finishRequest();
                    if (activity.isFinishing() || activity.isDestroyed() || model.archive() != source) return;
                    if (width != plot.getWidth() || height != plot.getHeight()) {
                        if (fitPage) fitRecording();
                        else load(s, pageStart(target, scale), target, false, scale);
                        return;
                    }
                    if (row < 0) { viewportChanged(); return; }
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
                    SpectrogramUIViewState state = SpectrogramUIViewState.instance;
                    state.fitTime = fitPage;
                    if (state.sbin != scale) state.setSbin(scale, PrefHelper.getASSharedPreferences(activity));
                    state.pin(s);
                    state.resetVerticalScroll(false);
                    activity.publishPage(row, carry);
                    if (replay) replayTouches();
                    if (!fitPage && !source.live) {
                        plot.removeCallbacks(warmAtRest);
                        plot.postDelayed(warmAtRest, 120);
                    }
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

    private boolean pinchRequest, blockedGesture;
    private final java.util.ArrayDeque<MotionEvent> touches = new java.util.ArrayDeque<>();

    // Both GestureDetector and the plot must see DOWN on the same projection.
    // Keep only a short follow-up gesture while the zoom raster is in flight.
    boolean deferTouch(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            discardTouches();
            blockedGesture = pending != null && !paging;
        }
        if (!blockedGesture) return false;
        if (action == MotionEvent.ACTION_CANCEL || touches.size() >= 64) discardTouches();
        else if (pinchRequest && (action == MotionEvent.ACTION_DOWN || !touches.isEmpty()))
            touches.add(MotionEvent.obtainNoHistory(event));
        if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_UP) blockedGesture = false;
        return true;
    }

    private void replayTouches() {
        java.util.ArrayDeque<MotionEvent> events = new java.util.ArrayDeque<>(touches);
        touches.clear();
        while (!events.isEmpty()) {
            MotionEvent event = events.remove();
            plot.dispatchTouchEvent(event);
            event.recycle();
        }
    }

    private void discardTouches() {
        while (!touches.isEmpty()) touches.remove().recycle();
    }

    void interruptPan() {
        cancelChannels();
        if (paging) cancel();
    }

    void releaseCache() {
        stopPrefetch();
        readyZoom = null;
        worker.clear();
        levels.clear();
    }

    void trim() {
        cancel();
        releaseCache();
        Snapshot s = plot.getSnapshot();
        if (s == null || archive == null || s.storedRows() <= SpectrogramMemory.rows()) return;
        long center = s.globalRow(plot.captureViewportCenterAnchor());
        if (archive.live && model.followsTail()) {
            model.trimTail();
            refresh.run();
        } else if (center >= 0) {
            int bin = SpectrogramUIViewState.instance.sbin;
            load(s, pageStart(center, bin), center, false, bin);
        }
    }

    void cancel() {
        discardTouches();
        finishRequest();
    }

    private void finishRequest() {
        if (pendingSliceFit != null) {
            pendingSliceFit.removeListener();
            pendingSliceFit = null;
        }
        pinchRequest = false;
        cancelChannels();
        stopPrefetch();
        paging = false;
        unconsumedPx = 0;
        plot.clearZoomPreview();
        plot.setReading(false);
        fitting = false;
        requestedBin = 0;
        if (pending != null) pending.cancel();
        pending = null;
        progress.setVisibility(View.GONE);
    }

    void close() {
        cancel();
        readyZoom = null;
        label.removeCallbacks(refreshLabel);
        worker.close();
        levels.clear();
    }
}
