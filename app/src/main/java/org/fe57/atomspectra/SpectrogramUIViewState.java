package org.fe57.atomspectra;

import android.annotation.SuppressLint;
import android.content.SharedPreferences;
import android.content.res.Configuration;

import java.util.List;

/**
 * Spectrogram view state: display prefs (palette, scale, bins, toggles) and session viewport
 * (pan, color bar, selection). Written by the activity and view, read by the view.
 * Lives as a process singleton so values survive Activity recreate (e.g. rotation).
 */
public final class SpectrogramUIViewState {
    public static final SpectrogramUIViewState instance = new SpectrogramUIViewState();

    public static final int MAX_SBIN = 1000000;
    public static final int MAX_CBIN = 10;
    public static final int DEFAULT_CBIN_PORTRAIT = 2;
    public static final int DEFAULT_CBIN_LANDSCAPE = 1;
    private static final int[] CBIN_VALUES = {1, 2, 3, 4, 5, 6, 8, 10};

    public volatile String scale = AtomSpectraSpectrogramView.SCALE_SQRT;
    public volatile String palette = AtomSpectraSpectrogramView.PALETTE_IRON;
    public volatile int sbin = 1;
    public volatile int cbinPortrait = DEFAULT_CBIN_PORTRAIT;
    public volatile int cbinLandscape = DEFAULT_CBIN_LANDSCAPE;
    public volatile boolean previewVisible;
    boolean fitTime, fitChannels = true;
    static final class EnergyRequest {
        final double low, high;
        final double[] calibration;
        EnergyRequest(double low, double high, double[] calibration) {
            this.low = low;
            this.high = high;
            this.calibration = calibration;
        }
    }
    EnergyRequest energyRequest;
    // Explicit time windows can be shorter than a screen of ungrouped rows.
    int intervalLines, intervalBin;
    // A pitch chosen by pinching a short recording can leave empty space.
    // A time range selected by its endpoints must still allow data-level zoom.
    boolean shortPitch;
    AtomSpectraSpectrogramView.TimeAnchor fitPoint;

    // A cached group can have a different pitch from the nominal pinch scale.
    int pinchBin;

    void clearIntervalZoom() {
        intervalLines = intervalBin = pinchBin = 0;
        pinchOffset = 0;
        fitPoint = null;
        shortPitch = false;
    }
    public volatile boolean backgroundVisible = true;
    static final String HIDE_LAST = "spg-hide-last-channel";
    volatile boolean hideLast = true;
    SpectrogramComparison.Mode comparison = SpectrogramComparison.Mode.OVERLAY;
    volatile SpectrogramProjection projection = SpectrogramProjection.ORIGINAL;
    boolean wantDifference;
    SpectrogramProjection lastDifference;
    SpectrogramEventFrame.RateAxis meanAxis, peakAxis;
    private final double[] ceilings = new double[3];
    private final float[] lows = new float[3], highs = {1, 1, 1};
    private final long[] firstRows = new long[3], lastRows = new long[3];

    private void saveColorRange() {
        int old = projection.mode;
        ceilings[old] = colorCeiling;
        lows[old] = colorBarMinFraction;
        highs[old] = colorBarMaxFraction;
        firstRows[old] = colorFirst;
        lastRows[old] = colorLast;
    }

    void switchProjection(SpectrogramProjection next) {
        if (projection == next) return;
        saveColorRange();
        projection = next;
        boolean newReference = next.difference() && next != lastDifference;
        if (next.difference()) lastDifference = next;
        loadColorRange(newReference);
    }

    private void loadColorRange(boolean newReference) {
        int mode = projection.mode;
        colorCeiling = newReference ? 0 : ceilings[mode];
        colorBarMinFraction = lows[mode];
        colorBarMaxFraction = highs[mode];
        if (newReference) colorBarMaxFraction = 1;
        colorFirst = firstRows[mode];
        colorLast = lastRows[mode];
    }

    // A single edit can visit several modes and create a temporary reference region.
    final class ColorSettings {
        final SpectrogramProjection selected = projection, reference = lastDifference;
        final boolean difference = wantDifference, auto = autoRange, visible = visibleChannelsOnly;
        final String curve = scale, colors = palette;
        final boolean background = backgroundVisible, selectedBg = bgSelected, lostBg = bgLost;
        final AtomSpectraSpectrogramView.SelectionBound left = bgLeftBound, right = bgRightBound;
        private final double[] limits;
        private final float[] min, max;
        private final long[] first, last;

        ColorSettings() {
            saveColorRange();
            limits = ceilings.clone();
            min = lows.clone();
            max = highs.clone();
            first = firstRows.clone();
            last = lastRows.clone();
        }

        void restorePreferences() {
            backgroundVisible = background;
            autoRange = auto;
            visibleChannelsOnly = visible;
            scale = curve;
            palette = colors;
        }

        void restoreBackground() {
            backgroundVisible = background;
            bgSelected = selectedBg;
            bgLost = lostBg;
            bgLeftBound = left;
            bgRightBound = right;
        }

        void restore() {
            restorePreferences();
            restoreBackground();
            projection = selected;
            lastDifference = reference;
            wantDifference = difference;
            System.arraycopy(limits, 0, ceilings, 0, limits.length);
            System.arraycopy(min, 0, lows, 0, min.length);
            System.arraycopy(max, 0, highs, 0, max.length);
            System.arraycopy(first, 0, firstRows, 0, first.length);
            System.arraycopy(last, 0, lastRows, 0, last.length);
            loadColorRange(false);
        }
    }

    boolean readChannelVisibility(SharedPreferences preferences) {
        boolean hide = preferences.getBoolean(HIDE_LAST, true);
        if (hideLast == hide) return false;
        hideLast = hide;
        java.util.Arrays.fill(ceilings, 0);
        colorCeiling = 0;
        colorFirst = colorLast = -1;
        return true;
    }
    public volatile boolean compactGaps = false;
    public volatile int chartMask = SpectrogramChartsView.DEFAULT;
    static final String CHARTS = "spg-chart-types";
    boolean chartsFromZero = true;
    static final String CHARTS_FROM_ZERO = "spg-charts-from-zero";
    static final String VISIBLE_CHANNELS = "spg-color-visible-channels";
    boolean visibleChannelsOnly;
    volatile SpectrogramBand band = SpectrogramBand.FULL;

    /** Vertical pan in px (not persisted). */
    public volatile int verticalOffsetPx = 0;
    // At a recording boundary a pinch may leave space above or below the data.
    // A drag can consume that space but cannot increase it.
    int pinchOffset;
    /** Horizontal pan in px (not persisted). */
    public volatile int horizontalOffsetPx = 0;
    /** Follow latest rows when pinned to bottom (not persisted). */
    public volatile boolean autoScroll = true;
    /** Color-bar contrast window (not persisted). */
    double colorCeiling;
    long colorFirst, colorLast;
    public volatile float colorBarMinFraction = 0f;
    public volatile float colorBarMaxFraction = 1f;
    volatile boolean autoRange;
    static final String AUTO_RANGE = "spg-auto-color-range";

    /** Recording id that selection / sbin reset are scoped to (not persisted). */
    public volatile String recordingId = "";
    public volatile AtomSpectraSpectrogramView.SelectionBound bgLeftBound = null;
    public volatile AtomSpectraSpectrogramView.SelectionBound bgRightBound = null;
    public volatile AtomSpectraSpectrogramView.SelectionBound fgLeftBound = null;
    public volatile AtomSpectraSpectrogramView.SelectionBound fgRightBound = null;

    int selectionBinning;
    boolean fgSelected, bgSelected;
    boolean fgLost, bgLost;

    void selectRegion(boolean background) {
        if (background) {
            bgSelected = true;
            bgLost = false;
        } else {
            fgSelected = true;
            fgLost = false;
        }
    }

    private SpectrogramUIViewState() {
    }

    public int getCbin(int orientation) {
        if (orientation == Configuration.ORIENTATION_PORTRAIT) {
            return cbinPortrait;
        }
        return cbinLandscape;
    }

    public static int[] cbinValues() {
        return CBIN_VALUES.clone();
    }

    public static boolean canIncreaseCbin(int value) {
        return cbinIndex(clampCbin(value)) < CBIN_VALUES.length - 1;
    }

    public static boolean canDecreaseCbin(int value) {
        return cbinIndex(clampCbin(value)) > 0;
    }

    public static int nextCbin(int value) {
        int index = cbinIndex(clampCbin(value));
        return CBIN_VALUES[Math.min(index + 1, CBIN_VALUES.length - 1)];
    }

    public static int previousCbin(int value) {
        int index = cbinIndex(clampCbin(value));
        return CBIN_VALUES[Math.max(index - 1, 0)];
    }

    public void setCbin(int orientation, int value, SharedPreferences sp) {
        int clamped = clampCbin(value);
        if (orientation == Configuration.ORIENTATION_PORTRAIT) {
            cbinPortrait = clamped;
            sp.edit().putInt(Constants.CONFIG.CONF_SPG_CBIN_PORTRAIT, clamped).apply();
        } else {
            cbinLandscape = clamped;
            sp.edit().putInt(Constants.CONFIG.CONF_SPG_CBIN_LANDSCAPE, clamped).apply();
        }
    }

    public void setSbin(int value, SharedPreferences sp) {
        sbin = clampSbin(value);
        sp.edit().putInt(Constants.CONFIG.CONF_SPG_SBIN, sbin).apply();
    }

    @SuppressLint("ApplySharedPref")
    public void setScale(String value, SharedPreferences sp) {
        scale = sanitizeScale(value);
        sp.edit().putString(Constants.CONFIG.CONF_SPG_SCALE, scale).commit();
    }

    @SuppressLint("ApplySharedPref")
    public void setPalette(String value, SharedPreferences sp) {
        palette = sanitizePalette(value);
        sp.edit().putString(Constants.CONFIG.CONF_SPG_PALETTE, palette).commit();
    }

    @SuppressLint("ApplySharedPref")
    public void setPreviewVisible(boolean value, SharedPreferences sp) {
        previewVisible = value;
        sp.edit().putBoolean(Constants.CONFIG.CONF_SPG_PREVIEW_VISIBLE, value).commit();
    }

    @SuppressLint("ApplySharedPref")
    public void setBackgroundVisible(boolean value, SharedPreferences sp) {
        backgroundVisible = value;
        sp.edit().putBoolean(Constants.CONFIG.CONF_SPG_BACKGROUND_VISIBLE, value).commit();
    }

    @SuppressLint("ApplySharedPref")
    public void setCompactGaps(boolean value, SharedPreferences sp) {
        compactGaps = value;
        sp.edit().putBoolean(Constants.CONFIG.CONF_SPG_COMPACT_GAPS, value).commit();
    }

    /**
     * New spectrogram recording: clear selection and reset spectrum binning.
     * Does not reset palette, scale, channel bins, or visibility toggles.
     */
    void onNewRecording(String newRecordingId, SpectrogramArchive source) {
        onNewRecording(newRecordingId);
        // An empty screen may receive its first live row under the same ID.
        fitTime = source != null && !source.live;
    }

    public void onNewRecording(String newRecordingId) {
        recordingId = newRecordingId != null ? newRecordingId : "";
        sbin = 1;
        energyRequest = null;
        fitTime = fitChannels = true;
        clearIntervalZoom();
        band = SpectrogramBand.FULL;
        comparison = SpectrogramComparison.Mode.OVERLAY;
        projection = SpectrogramProjection.ORIGINAL;
        lastDifference = null;
        java.util.Arrays.fill(ceilings, 0);
        java.util.Arrays.fill(lows, 0);
        java.util.Arrays.fill(highs, 1);
        meanAxis = peakAxis = null;
        wantDifference = false;
        clearSelection();
        verticalOffsetPx = 0;
        horizontalOffsetPx = 0;
        autoScroll = true;
        colorCeiling = 0;
        colorFirst = colorLast = -1;
        colorBarMinFraction = 0f;
        colorBarMaxFraction = 1f;
    }

    public void resetVerticalScroll(boolean follow) {
        verticalOffsetPx = 0;
        pinchOffset = 0;
        autoScroll = follow;
    }

    boolean loseRegion(boolean background) {
        if (background) {
            if (!bgSelected) return false;
            bgSelected = false;
            bgLost = true;
            return backgroundVisible;
        }
        if (!fgSelected) return false;
        fgSelected = false;
        fgLost = true;
        return true;
    }

    void pin(AtomSpectraSpectrogramData.Snapshot snapshot) {
        if (snapshot.source == null || snapshot.rowCount() == 0) return;
        if (bgSelected) {
            bgLeftBound = snapshot.project(snapshot.globalRow(bgLeftBound));
            bgRightBound = snapshot.project(snapshot.globalRow(bgRightBound));
        }
        if (fgSelected) {
            fgLeftBound = snapshot.project(snapshot.globalRow(fgLeftBound));
            fgRightBound = snapshot.project(snapshot.globalRow(fgRightBound));
        }
    }

    void project(AtomSpectraSpectrogramData.Snapshot snapshot) {
        if (snapshot.source == null || snapshot.rowCount() == 0) return;
        pin(snapshot);
        if (!fgSelected || fgLeftBound == null || fgRightBound == null) {
            loseRegion(false);
            fgLeftBound = fgRightBound = snapshot.atRow(snapshot.firstRow());
        }
        if (!bgSelected || bgLeftBound == null || bgRightBound == null) {
            loseRegion(true);
            bgLeftBound = bgRightBound = snapshot.atRow(snapshot.firstRow());
        }
    }

    boolean applySelectionShifts(List<Integer> shifts) {
        boolean lost = false;
        for (int shift : shifts) {
            if (bgLeftBound == null || bgRightBound == null || fgLeftBound == null || fgRightBound == null)
                break;
            if (bgLeftBound.removedBy(shift) || bgRightBound.removedBy(shift)) lost |= loseRegion(true);
            if (fgLeftBound.removedBy(shift) || fgRightBound.removedBy(shift)) lost |= loseRegion(false);
            setSelection(bgLeftBound.shifted(shift), bgRightBound.shifted(shift),
                    fgLeftBound.shifted(shift), fgRightBound.shifted(shift));
        }
        return lost;
    }

    public void clearSelection() {
        fgSelected = bgSelected = fgLost = bgLost = false;
        selectionBinning = 0;
        bgLeftBound = null;
        bgRightBound = null;
        fgLeftBound = null;
        fgRightBound = null;
    }

    public void setSelection(
            AtomSpectraSpectrogramView.SelectionBound bgLeft,
            AtomSpectraSpectrogramView.SelectionBound bgRight,
            AtomSpectraSpectrogramView.SelectionBound fgLeft,
            AtomSpectraSpectrogramView.SelectionBound fgRight) {
        bgLeftBound = bgLeft;
        bgRightBound = bgRight;
        fgLeftBound = fgLeft;
        fgRightBound = fgRight;
    }

    public void loadFromPreferences(SharedPreferences sp) {
        readChannelVisibility(sp);
        autoRange = sp.getBoolean(AUTO_RANGE, false);
        visibleChannelsOnly = sp.getBoolean(VISIBLE_CHANNELS, false);
        chartMask = SpectrogramChartsView.limit(sp.getInt(CHARTS, SpectrogramChartsView.DEFAULT));
        chartsFromZero = sp.getBoolean(CHARTS_FROM_ZERO, true);
        scale = sanitizeScale(sp.getString(Constants.CONFIG.CONF_SPG_SCALE, AtomSpectraSpectrogramView.SCALE_SQRT));
        palette = sanitizePalette(sp.getString(Constants.CONFIG.CONF_SPG_PALETTE, AtomSpectraSpectrogramView.PALETTE_IRON));
        sbin = clampSbin(sp.getInt(Constants.CONFIG.CONF_SPG_SBIN, 1));
        cbinPortrait = clampCbin(sp.getInt(Constants.CONFIG.CONF_SPG_CBIN_PORTRAIT, DEFAULT_CBIN_PORTRAIT));
        cbinLandscape = clampCbin(sp.getInt(Constants.CONFIG.CONF_SPG_CBIN_LANDSCAPE, DEFAULT_CBIN_LANDSCAPE));
        previewVisible = sp.getBoolean(Constants.CONFIG.CONF_SPG_PREVIEW_VISIBLE, false);
        backgroundVisible = sp.getBoolean(Constants.CONFIG.CONF_SPG_BACKGROUND_VISIBLE, true);
        compactGaps = sp.getBoolean(Constants.CONFIG.CONF_SPG_COMPACT_GAPS, false);
    }

    private static int clampSbin(int value) {
        return Math.max(1, Math.min(MAX_SBIN, value));
    }

    private static int clampCbin(int value) {
        int nearestValue = CBIN_VALUES[0];
        int nearestDistance = Math.abs(value - nearestValue);
        for (int cbin : CBIN_VALUES) {
            int distance = Math.abs(value - cbin);
            if (distance < nearestDistance) {
                nearestValue = cbin;
                nearestDistance = distance;
            }
        }
        return nearestValue;
    }

    private static int cbinIndex(int value) {
        for (int i = 0; i < CBIN_VALUES.length; i++) {
            if (CBIN_VALUES[i] == value) {
                return i;
            }
        }
        return 0;
    }

    private static String sanitizeScale(String value) {
        if (AtomSpectraSpectrogramView.SCALE_LIN.equals(value)
                || AtomSpectraSpectrogramView.SCALE_SQRT.equals(value)
                || AtomSpectraSpectrogramView.SCALE_LOG.equals(value)) {
            return value;
        }
        return AtomSpectraSpectrogramView.SCALE_SQRT;
    }

    private static String sanitizePalette(String value) {
        if (AtomSpectraSpectrogramView.PALETTE_IRON.equals(value)
                || AtomSpectraSpectrogramView.PALETTE_LIME.equals(value)
                || AtomSpectraSpectrogramView.PALETTE_YELLOW.equals(value)
                || AtomSpectraSpectrogramView.PALETTE_GLOW.equals(value)
                || AtomSpectraSpectrogramView.PALETTE_OCEAN.equals(value)
                || AtomSpectraSpectrogramView.PALETTE_GRAY.equals(value)) {
            return value;
        }
        return AtomSpectraSpectrogramView.PALETTE_IRON;
    }
}
