package org.fe57.atomspectra;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.Resources;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.View;
import android.view.MotionEvent;

import java.util.Locale;

/**
 * Lightweight spectrum preview rendering two CPS curves or bar plots on shared axes.
 * Compares a blue background with an amber slice, each averaged over its own row range.
 *
 * <p>The X axis can be clipped to a sub-range of channels via
 * {@link #setVisibleChannelRange(int, int)} so it stays in lockstep with the spectrogram's
 * horizontal pan. Y is auto-scaled within the visible window using the current
 * lin/sqrt/log scale.
 */
@SuppressLint({"DefaultLocale", "DrawAllocation"})
public class AtomSpectraSpectrogramPreviewView extends View {
    private int backgroundColor = 0xFF44E044;
    private float tapX = -1, tapY, barZero;
    private int probeChannel = -1;
    private String reading;
    private final Paint probe = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Runnable dismiss = this::clearPoint;
    private int bandFirst = -1, bandLast = -1;

    void highlightBand(int first, int last) {
        bandFirst = first;
        bandLast = last;
        invalidate();
    }


    @Override public boolean dispatchTouchEvent(android.view.MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) clearPoint();
        if (event.getActionMasked() == android.view.MotionEvent.ACTION_UP) {
            tapX = event.getX();
            tapY = event.getY();
        }
        return super.dispatchTouchEvent(event);
    }

    @Override public boolean performClick() {
        boolean clicked = super.performClick();
        tapX = -1;
        return clicked;
    }

    void inspectPoint() {
        int count = count();
        if (count < 1 || unavailable()) return;
        int left = axisMargin(), width = Math.max(1, getWidth() - left - dpToPx(MARGIN_RIGHT_DP));
        float fraction = tapX < 0 ? .5f : limit((tapX - left) / width, 0, 1);
        int start = firstChannel(count), stop = lastChannel(count, start);
        if (stop < start) return;
        int i = start + Math.round(fraction * (stop - start));
        if (bars && tapX >= 0 && stop - start >= width) {
            double[] signal = smooth ? filteredSignal : foreground;
            double[] reference = smooth ? filteredBackground : background;
            boolean signed = mode == SpectrogramComparison.Mode.DIFFERENCE && signal != null && reference != null;
            if (signed && difference == null) difference = subtract(signal, reference);
            double[] front = mode == SpectrogramComparison.Mode.BACKGROUND ? null : signed ? difference : signal;
            double[] back = mode == SpectrogramComparison.Mode.OVERLAY || front == null ? reference : null;
            int pixel = Math.max(0, Math.min(width - 1, (int) (tapX - left)));
            int last = hideLast && count > 1 ? Math.min(count - 2, stop) : stop;
            i = barChannel(front, back, start, last, stop - start, width, pixel, signed && tapY > barZero);
        }
        if (i < 0 || i >= count || hideLast && count > 1 && i == count - 1) return;
        String value;
        if (foreground == null || mode == SpectrogramComparison.Mode.BACKGROUND) {
            if (background == null) return;
            value = formatCps(background[i]);
        } else if (background == null || mode == SpectrogramComparison.Mode.SLICE || i >= background.length) {
            value = formatCps(foreground[i]);
        } else if (mode == SpectrogramComparison.Mode.DIFFERENCE) {
            value = formatCps(foreground[i] - background[i]);
        } else {
            value = getResources().getString(R.string.water_values, formatCps(foreground[i]), formatCps(background[i]));
        }
        String unit = axisUnit();
        probeChannel = i;
        reading = getResources().getString(R.string.water_reading,
                formatTick(axisValue(i)), unit, value, getResources().getString(R.string.water_cps));
        announceForAccessibility(reading);
        removeCallbacks(dismiss);
        postDelayed(dismiss, 4000);
        invalidate();
    }

    // Draw, probe and retain the same whole channels. Rounding the edges
    // outwards while saving a rounded width shifts the probe after rotation.
    private int zoomWidth(int count) {
        return Math.min(count, Math.max(1, Math.round((zoomRight - zoomLeft) * count)));
    }

    private int zoomStart(int count) {
        return Math.min(count - zoomWidth(count), Math.round(zoomLeft * count));
    }

    private void setHorizontalZoom(float left, float span, int count) {
        float maxLeft = 1f - span;
        // A one-channel window must not move past the last drawable channel.
        // Clamp the actual pan position so reversing a drag moves immediately.
        if (hideLast && count > 1 && Math.round(span * count) <= 1)
            maxLeft = Math.min(maxLeft, (count - 2f) / count);
        zoomLeft = limit(left, 0, maxLeft);
        zoomRight = zoomLeft + span;
    }

    // A selected spectrum can have a different grid from the visible live tail.
    // Transform both edges using the selected spectrum, once its exact size is known.
    static int originalEdge(int edge, int count) {
        int bins = Math.min(count, AtomSpectraSpectrogramData.CHANNEL_COUNT);
        return bins == 0 ? 0 : (int) ((long) Math.min(bins, Math.max(0, edge)) * count / bins);
    }

    private int firstChannel(int count) {
        if (interactive) return zoomStart(count);
        return heatmapRange ? originalEdge(visibleStartChannel, count) : Math.max(0, visibleStartChannel);
    }

    private int lastChannel(int count, int start) {
        if (interactive) return start + zoomWidth(count) - 1;
        if (visibleEndChannel < 0) return count - 1;
        return heatmapRange ? originalEdge(visibleEndChannel + 1, count) - 1 : Math.min(count - 1, visibleEndChannel);
    }

    private void clearPoint() {
        if (probeChannel < 0) return;
        removeCallbacks(dismiss);
        probeChannel = -1;
        invalidate();
    }

    @Override protected void onDetachedFromWindow() {
        highlightBand(-1, -1);
        clearPoint();
        super.onDetachedFromWindow();
    }

    private void drawPoint(Canvas canvas, int first, int span, int left, int top, int width, int bottom) {
        float fraction = span == 0 ? .5f : (probeChannel - first) / (float) span;
        float x = left + fraction * width;
        if (bars && span >= width)
            x = left + barPixel(probeChannel - first, width / (float) span, width) + .5f;
        probe.setColor(0xb0000000);
        probe.setStrokeWidth(dpToPx(3));
        canvas.drawLine(x, top, x, bottom, probe);
        probe.setColor(Color.WHITE);
        probe.setStrokeWidth(dpToPx(1));
        canvas.drawLine(x, top, x, bottom, probe);
        float padding = dpToPx(6);
        probe.setTextSize(dpToPx(12));
        float w = probe.measureText(reading) + 2 * padding;
        float scale = Math.min(1, getWidth() / w);
        canvas.save();
        canvas.translate(fraction < .5f ? getWidth() - w * scale : 0, top);
        canvas.scale(scale, scale);
        probe.setColor(0xf020272a);
        canvas.drawRect(0, 0, w, probe.descent() - probe.ascent() + 2 * padding, probe);
        probe.setColor(Color.WHITE);
        canvas.drawText(reading, padding, padding - probe.ascent(), probe);
        canvas.restore();
    }

    private int axisMargin() {
        float width = paintText.measureText("0.00");
        if (mode == SpectrogramComparison.Mode.DIFFERENCE)
            width = Math.max(width, paintText.measureText("−0.00"));
        return Math.max(dpToPx(MARGIN_LEFT_DP), (int) Math.ceil(width) + dpToPx(4));
    }
    private int sourceColor = Color.WHITE;

    void setCurveColors(int baseline, int signal) {
        backgroundColor = baseline;
        sourceColor = signal;
        invalidate();
    }
    private static final int COLOR_GRID = 0xFF293236;
    private static final int COLOR_AXIS = 0xFF707070;
    private static final int COLOR_LABEL = 0xFFBAC7CC;

    private static final float TEXT_FONT_SIZE_DP = 10f;
    private static final float STROKE_WIDTH_DP = 1.2f;
    private static final float MARGIN_LEFT_DP = 32f;
    private static final float MARGIN_RIGHT_DP = 6f;
    private static final float MARGIN_TOP_DP = 3f;
    private static final float MARGIN_BOTTOM_DP = 19f;

    private double[] background;
    private double[] foreground;
    private double[] difference;
    private double[] filteredSignal, filteredBackground;
    private double[] weights;
    private boolean smooth, bars;

    void setStyle(boolean smooth, boolean bars) {
        if (this.bars == bars && this.smooth == smooth) return;
        this.bars = bars;
        if (this.smooth != smooth) {
            this.smooth = smooth;
            updateCurves();
        }
        invalidate();
    }

    // Work only on new spectra or a filter change, never while panning or drawing.
    // Keep the measured arrays for inspection and reuse both output buffers.
    private void updateCurves() {
        difference = null;
        if (!smooth) return;
        int radius = 8 * Math.max(1, Math.min(5, UIViewState.instance.smoothWindow)) - 1;
        if (weights == null || weights.length != 2 * radius + 1)
            weights = AtomSpectraFindIsotope.calcSavitzkyGolayWeight(0, 3, radius);
        filteredSignal = filter(foreground, filteredSignal, weights, hideLast);
        filteredBackground = filter(background, filteredBackground, weights, hideLast);
    }

    static double[] filter(double[] input, double[] output, double[] weights, boolean hideLast) {
        if (input == null) return null;
        int radius = weights.length / 2;
        int end = input.length - (hideLast ? 1 : 0) - radius;
        if (output == null || output.length != input.length) output = new double[input.length];
        // Preserve the unsmoothed edges, as in the main spectrum.
        System.arraycopy(input, 0, output, 0, input.length);
        for (int i = radius; i < end; i++) {
            double sum = 0;
            for (int j = 0; j < weights.length; j++) sum += input[i - radius + j] * weights[j];
            output[i] = Math.max(0, sum);
        }
        return output;
    }

    private SpectrogramComparison.Mode mode = SpectrogramComparison.Mode.OVERLAY;
    private boolean hideLast;
    private boolean missingReference;
    boolean canCombine() {
        return !missingReference && foreground != null && background != null
                && foreground.length == background.length;
    }

    private boolean unavailable() {
        return status != null || missingReference && mode != SpectrogramComparison.Mode.SLICE
                || mode == SpectrogramComparison.Mode.DIFFERENCE && foreground != null && background != null
                && foreground.length != background.length;
    }
    private double[] energies;
    private int[] channels;
    private String scale = AtomSpectraSpectrogramView.SCALE_LIN;
    private int visibleStartChannel = -1;
    private boolean heatmapRange;
    private int visibleEndChannel = -1;
    private String status;
    private String updating;
    private boolean interactive;
    private float zoomLeft, zoomRight = 1f, verticalZoom = 1f;
    private float downX, downY, lastX, initialSpanX, initialSpanY, initialLeft, initialRight, initialVertical;
    private int pinchAxis;
    private boolean multiTouch, dragged, pinchEnded;

    void setInteractive(boolean enabled) {
        interactive = enabled;
        if (enabled) setClickable(true);
    }

    void resetZoom() {
        clearPoint();
        zoomLeft = 0f;
        zoomRight = 1f;
        verticalZoom = 1f;
        invalidate();
    }

    private int count() {
        // Match the horizontal axis used by onDraw, including an independently sized reference.
        if (mode == SpectrogramComparison.Mode.BACKGROUND || foreground == null)
            return background == null ? 0 : background.length;
        return foreground.length;
    }

    int zoomFirst() {
        int count = count();
        return zoomWidth(count) == count ? -1 : zoomStart(count);
    }
    int zoomWidth() { return zoomWidth(count()); }
    float zoomVertical() { return verticalZoom; }

    void restoreZoom(int first, int count, int width, float vertical) {
        if (count <= 0) return;
        if (first < 0) {
            zoomLeft = 0;
            zoomRight = 1;
        } else {
            if (width <= 0) width = Math.min(count, Math.max(32, count / 8));
            width = Math.min(count, width);
            first = Math.max(0, Math.min(count - width, first));
            setHorizontalZoom(first / (float) count, width / (float) count, count);
        }
        verticalZoom = limit(vertical > 0 ? vertical : 1f, .25f, 32f);
        invalidate();
    }

    private final Paint paintLine = new Paint();
    private final Paint paintBars = new Paint();
    private float[] barLines = new float[0];
    private final Paint paintGrid = new Paint();
    private final Paint paintAxis = new Paint();
    private final Paint paintText = new Paint();
    private final Paint paintFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path curvePath = new Path(), fillPath = new Path();

    public AtomSpectraSpectrogramPreviewView(Context context) {
        super(context);
        init();
    }

    public AtomSpectraSpectrogramPreviewView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public AtomSpectraSpectrogramPreviewView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        paintLine.setAntiAlias(true);
        paintLine.setStyle(Paint.Style.STROKE);
        paintLine.setStrokeWidth(dpToPx(STROKE_WIDTH_DP));

        paintGrid.setAntiAlias(false);
        paintGrid.setColor(COLOR_GRID);
        paintGrid.setStrokeWidth(1);

        paintAxis.setAntiAlias(false);
        paintAxis.setColor(COLOR_AXIS);
        paintAxis.setStrokeWidth(1);

        paintText.setAntiAlias(true);
        paintText.setColor(COLOR_LABEL);
        paintText.setTextSize(dpToPx(TEXT_FONT_SIZE_DP));
    }

    // The archive result owns a unique immutable grid and rates. Keep the view's
    // buffers separate. A replay can retain the display list unless the status
    // changed or the smoothing window needs to be applied again.
    void setArchiveSpectra(double[] back, double[] front, double[] energies, int[] channels) {
        double[] baseline = back == null ? null : back.clone();
        double[] signal = front == null ? null : front.clone();
        if (status == null && updating == null && !missingReference && !smooth
                && (energies != null || channels != null) && this.energies == energies && this.channels == channels
                && java.util.Arrays.equals(foreground, signal) && java.util.Arrays.equals(background, baseline)) {
            foreground = signal;
            background = baseline;
        } else setSpectra(baseline, signal, energies, channels);
    }

    public void setSpectra(double[] background, double[] foreground, double[] energies, int[] channels) {
        // Live updates can rebuild the very same selection in fresh arrays.
        if (probeChannel >= 0 && (!java.util.Arrays.equals(this.background, background)
                || !java.util.Arrays.equals(this.foreground, foreground)
                || !java.util.Arrays.equals(this.energies, energies)
                || !java.util.Arrays.equals(this.channels, channels))) clearPoint();
        status = null;
        updating = null;
        this.channels = channels;
        this.background = background;
        this.foreground = foreground;
        missingReference = false;
        updateCurves();
        this.energies = energies;
        invalidate();
    }

    void setMode(SpectrogramComparison.Mode mode) {
        if (this.mode == mode) return;
        clearPoint();
        this.mode = mode;
        invalidate();
    }

    void setReferenceUnavailable() {
        missingReference = true;
        invalidate();
    }

    void hideLastRawChannel(boolean hide) {
        if (hideLast == hide) return;
        clearPoint();
        hideLast = hide;
        updateCurves();
        invalidate();
    }

    static double[] subtract(double[] signal, double[] baseline) {
        if (signal.length != baseline.length) throw new IllegalArgumentException("Different channel grids");
        double[] net = new double[signal.length];
        for (int i = 0; i < net.length; i++) net[i] = signal[i] - baseline[i];
        return net;
    }

    void showStatus(String message) {
        setSpectra(null, null, null, null);
        status = message;
    }

    /** Keep the last complete curves visible while the next selection is being read. */
    void showUpdating(String message) {
        if (foreground == null && background == null) {
            status = message;
            invalidate();
            return;
        }
        updating = message;
        invalidate();
    }

    public void setScale(String scale) {
        if (this.scale.equals(scale)) return;
        this.scale = scale;
        invalidate();
    }

    /**
     * Restricts the X axis to channels in [startChannel, endChannel] (inclusive) in the
     * unbinned channel space. Pass -1, -1 to show the full range.
     */
    public void setVisibleChannelRange(int startChannel, int endChannel) {
        setVisibleChannelRange(startChannel, endChannel, false);
    }

    void setVisibleChannelRange(int startChannel, int endChannel, boolean heatmap) {
        if (visibleStartChannel == startChannel && visibleEndChannel == endChannel && heatmapRange == heatmap) return;
        heatmapRange = heatmap;
        clearPoint();
        this.visibleStartChannel = startChannel;
        this.visibleEndChannel = endChannel;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        canvas.drawColor(0xff101416);

        int viewWidth = getWidth();
        int viewHeight = getHeight();
        if (viewWidth <= 0 || viewHeight <= 0) {
            return;
        }
        if (unavailable()) {
            paintText.setTextAlign(Paint.Align.CENTER);
            canvas.drawText(status != null ? status : getResources().getString(R.string.event_no_data), viewWidth / 2f,
                    (viewHeight - paintText.ascent() - paintText.descent()) / 2f, paintText);
            return;
        }

        String cpsUnit = getResources().getString(R.string.spg_cps);
        int marginLeft = axisMargin();
        int marginRight = dpToPx(MARGIN_RIGHT_DP);
        int marginTop = dpToPx(MARGIN_TOP_DP);
        int marginBottom = dpToPx(MARGIN_BOTTOM_DP);

        int plotLeft = marginLeft;
        int plotTop = marginTop;
        int plotRight = viewWidth - marginRight;
        int plotBottom = viewHeight - marginBottom;
        int plotWidth = plotRight - plotLeft;
        int plotHeight = plotBottom - plotTop;
        if (plotWidth <= 0 || plotHeight <= 0) {
            return;
        }

        double[] signal = smooth ? filteredSignal : foreground;
        double[] baseline = smooth ? filteredBackground : background;
        boolean signed = mode == SpectrogramComparison.Mode.DIFFERENCE && signal != null && baseline != null;
        if (signed && difference == null) difference = subtract(signal, baseline);
        double[] front = mode == SpectrogramComparison.Mode.BACKGROUND ? null : signed ? difference : signal;
        double[] back = mode == SpectrogramComparison.Mode.OVERLAY || front == null ? baseline : null;
        int channelCount = front != null ? front.length : back != null ? back.length : 0;
        if (channelCount == 0) return;
        int startCh = firstChannel(channelCount);
        int endCh = lastChannel(channelCount, startCh);
        if (startCh >= channelCount) return;
        if (endCh < startCh) return;
        int chSpan = endCh - startCh;
        // Keep the physical channel axis and zoom mapping unchanged.
        int lastDrawn = hideLast && channelCount > 1 ? Math.min(channelCount - 2, endCh) : endCh;
        if (bandFirst >= 0 && bandLast >= bandFirst && lastDrawn >= startCh) {
            int first = Math.max(startCh, sourceChannelIndex(bandFirst, true, channelCount));
            int last = Math.min(lastDrawn, sourceChannelIndex(bandLast, false, channelCount));
            if (first <= last) {
                float step = chSpan == 0 ? plotWidth : plotWidth / (float) chSpan;
                float left = chSpan == 0 ? plotLeft : Math.max(plotLeft, plotLeft + (first - startCh - .5f) * step);
                float right = chSpan == 0 ? plotRight : Math.min(plotRight, plotLeft + (last - startCh + .5f) * step);
                canvas.save();
                canvas.clipRect(left, plotTop, right, plotBottom);
                canvas.drawColor(0x3868e0ea);
                canvas.restore();
            }
        }

        double maxCpsValue = 0, negative = 0;
        double minNonZeroCpsValue = Double.MAX_VALUE;
        for (int curve = 0; curve < 2; curve++) {
            double[] values = curve == 0 ? back : front;
            if (values == null) continue;
            // Tiny residuals from the filter must not stretch the logarithmic
            // axis. Anchor its lower scale to the measured channel intensities.
            boolean rawFloor = smooth && AtomSpectraSpectrogramView.SCALE_LOG.equals(scale);
            double[] reference = rawFloor ? (curve == 0 ? background : foreground) : values;
            for (int i = startCh; i <= lastDrawn && i < values.length; i++) {
                double val = Math.abs(rawFloor && signed ? foreground[i] - background[i] : reference[i]);
                maxCpsValue = Math.max(maxCpsValue, values[i]);
                if (signed) negative = Math.max(negative, -values[i]);
                if (val < minNonZeroCpsValue && val > 0) {
                    minNonZeroCpsValue = val;
                }
            }
        }
        if (signed) maxCpsValue = Math.max(maxCpsValue, negative * .18);
        if (maxCpsValue <= 0) {
            maxCpsValue = 1;
        }
        if (minNonZeroCpsValue > maxCpsValue) {
            minNonZeroCpsValue = maxCpsValue;
        }
        maxCpsValue /= verticalZoom;
        double yStep = niceCeiling(maxCpsValue / 4);
        maxCpsValue = Math.ceil(maxCpsValue / yStep) * yStep;
        if (signed) negative = Math.max(maxCpsValue * .2, negative / verticalZoom);
        float zero = plotTop + (float)(plotHeight * maxCpsValue / (maxCpsValue + negative));
        barZero = zero;
        for (int i = 0; i <= 2; i++) {
            float y = signed && i == 1 ? zero : plotTop + plotHeight * i / 2f;
            canvas.drawLine(plotLeft, y, plotRight, y, paintGrid);
        }
        String axisUnit = axisUnit();
        float unitLeft = plotRight - paintText.measureText(axisUnit) - dpToPx(5);
        double low = axisValue(startCh), high = axisValue(endCh);
        if (high > low) {
            double step = niceAxisStep((high - low) / Math.max(2, plotWidth / dpToPx(42)));
            paintText.setTextAlign(Paint.Align.CENTER);
            for (double value = Math.ceil(low / step) * step; value <= high; value += step) {
                if (value + step == value) break;
                int idx = channelAt(value, startCh, endCh);
                float x = plotLeft + plotWidth * (idx - startCh) / (float) Math.max(1, chSpan);
                if (x + paintText.measureText(formatTick(value)) / 2 > unitLeft) continue;
                canvas.drawLine(x, plotTop, x, plotBottom, paintGrid);
                canvas.drawText(formatTick(value), x, plotBottom + paintText.getTextSize() + dpToPx(2), paintText);
            }
        }
        paintText.setTextAlign(Paint.Align.RIGHT);
        canvas.drawText(axisUnit, plotRight, plotBottom + paintText.getTextSize() + dpToPx(2), paintText);
        canvas.drawLine(plotLeft, plotTop, plotLeft, plotBottom, paintAxis);
        canvas.drawLine(plotLeft, plotBottom, plotRight, plotBottom, paintAxis);
        paintText.setTextAlign(Paint.Align.RIGHT);
        canvas.drawText(formatCps(maxCpsValue), plotLeft - dpToPx(3), plotTop + paintText.getTextSize(), paintText);
        if (signed) {
            canvas.drawText("0", plotLeft - dpToPx(2), zero + paintText.getTextSize() / 3, paintText);
            canvas.drawText("−" + formatCps(negative), plotLeft - dpToPx(2), plotBottom, paintText);
        } else {
            canvas.drawText(formatCps(midpoint(scale, maxCpsValue, minNonZeroCpsValue)), plotLeft - dpToPx(3), plotTop + plotHeight / 2f, paintText);
            canvas.drawText("0", plotLeft - dpToPx(2), plotBottom, paintText);
        }

        if (lastDrawn < startCh) return;
        canvas.save();
        canvas.clipRect(plotLeft, plotTop, plotRight, plotBottom);
        if (back != null) {
            paintLine.setColor(backgroundColor);
            // Keep the baseline visible under a nearly identical slice without shifting either curve.
            if (front != null) paintLine.setStrokeWidth(dpToPx(1.6f));
            drawSpectrum(canvas, back, startCh, lastDrawn, chSpan, plotLeft, plotTop, plotWidth, plotHeight, maxCpsValue, minNonZeroCpsValue, zero, negative);
            paintLine.setStrokeWidth(dpToPx(STROKE_WIDTH_DP));
        }
        if (front != null) {
            paintLine.setColor(signed ? 0xff68e0ea : sourceColor);
            if (bars && back != null) paintLine.setAlpha(170);
            drawSpectrum(canvas, front, startCh, lastDrawn, chSpan, plotLeft, plotTop, plotWidth, plotHeight, maxCpsValue, minNonZeroCpsValue, zero, negative);
        }
        if (signed) {
            canvas.drawLine(plotLeft, zero, plotRight, zero, paintAxis);
        }
        canvas.restore();
        if (updating != null && !updating.isEmpty()) {
            paintText.setTextAlign(Paint.Align.RIGHT);
            float x = plotRight - dpToPx(4);
            float y = plotTop + paintText.getTextSize();
            paintText.setColor(0xff68e0ea);
            canvas.drawText(updating, x, y, paintText);
            paintText.setColor(COLOR_LABEL);
        }
        if (probeChannel >= startCh && probeChannel <= lastDrawn)
            drawPoint(canvas, startCh, chSpan, plotLeft, plotTop, plotWidth, plotBottom);
    }

    // Tick lookup and the probe must use one grid for the entire displayed curve.
    // A reference alone can have a different length from the selected spectrum.
    private boolean energyAxis() {
        return energies != null && energies.length >= count();
    }

    // The selection reports inclusive original channel numbers. The plot can
    // also be supplied a sparse channel grid, so resolve both ends separately.
    private int sourceChannelIndex(int channel, boolean lower, int count) {
        if (channels == null || channels.length < count) {
            if (lower) return Math.max(0, Math.min(count, channel));
            return Math.max(-1, Math.min(count - 1, channel));
        }
        int lo = 0, hi = count;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (channels[mid] < channel || !lower && channels[mid] == channel) lo = mid + 1;
            else hi = mid;
        }
        return lower ? lo : lo - 1;
    }

    private String axisUnit() {
        return getResources().getString(energyAxis() ? R.string.spg_kev : R.string.spg_channel);
    }

    private double axisValue(int channel) {
        if (energyAxis()) return energies[channel];
        return channels == null || channels.length < count() ? channel : channels[channel];
    }

    private int channelAt(double value, int lo, int hi) {
        while (lo < hi) {
            int mid = (lo + hi) / 2;
            if (axisValue(mid) < value) lo = mid + 1;
            else hi = mid;
        }
        return lo;
    }

    private static double niceCeiling(double value) {
        if (!(value > 0) || !Double.isFinite(value)) return 1;
        double power = Math.pow(10, Math.floor(Math.log10(value)));
        double n = value / power;
        return power * (n <= 1 ? 1 : n <= 2 ? 2 : n <= 2.5 ? 2.5 : n <= 5 ? 5 : 10);
    }

    static double niceAxisStep(double value) {
        if (!(value > 0) || !Double.isFinite(value)) return 1;
        double power = Math.pow(10, Math.floor(Math.log10(value)));
        double n = value / power;
        return power * (n <= 1 ? 1 : n <= 2 ? 2 : n <= 2.5 ? 2.5 : n <= 3.05 ? 3 : n <= 4 ? 4 : n <= 5 ? 5 : n <= 6 ? 6 : n <= 7.5 ? 7.5 : 10);
    }

    static String formatTick(double v) {
        if (Math.abs(v) >= 1 && Math.abs(v - Math.rint(v)) < 1e-8)
            return String.format(Locale.getDefault(), "%.0f", v);
        return String.format(Locale.getDefault(), "%.2f", v).replaceAll("0+$", "")
                .replaceAll("[.,]$", "");
    }

    private static float limit(float value, float low, float high) {
        return Math.max(low, Math.min(high, value));
    }

    private boolean withinTapSlop(MotionEvent event) {
        return Math.abs(event.getX() - downX) < dpToPx(5)
                && Math.abs(event.getY() - downY) < dpToPx(5);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (!interactive) return super.onTouchEvent(event);
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            downX = lastX = event.getX();
            downY = event.getY();
            multiTouch = dragged = pinchEnded = false;
            pinchAxis = 0;
            return true;
        }
        // Once either finger leaves or a third joins, the next pair of
        // indices no longer describes the original pinch.
        if (pinchEnded) return true;
        if (action == MotionEvent.ACTION_CANCEL || event.getPointerCount() > 2) {
            pinchEnded = true;
            return true;
        }
        if (action == MotionEvent.ACTION_POINTER_DOWN && event.getPointerCount() == 2) {
            multiTouch = true;
            pinchAxis = 0;
            initialSpanX = Math.abs(event.getX(1) - event.getX(0));
            initialSpanY = Math.abs(event.getY(1) - event.getY(0));
            initialLeft = zoomLeft;
            initialRight = zoomRight;
            initialVertical = verticalZoom;
            downX = (event.getX(0) + event.getX(1)) * .5f;
            downY = (event.getY(0) + event.getY(1)) * .5f;
            return true;
        }
        // The last movement may arrive only with the two-pointer release.
        if (action == MotionEvent.ACTION_POINTER_UP) pinchEnded = true;
        if (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP || pinchEnded) {
            int width = Math.max(1, getWidth() - axisMargin() - dpToPx(MARGIN_RIGHT_DP));
            if (event.getPointerCount() >= 2 && multiTouch) {
                float spanX = Math.abs(event.getX(1) - event.getX(0));
                float spanY = Math.abs(event.getY(1) - event.getY(0));
                float dx = spanX - initialSpanX, dy = spanY - initialSpanY;
                if (pinchAxis == 0 && Math.max(Math.abs(dx), Math.abs(dy)) >= dpToPx(6))
                    pinchAxis = Math.abs(dx) >= Math.abs(dy) ? 1 : 2;
                if (pinchAxis == 1) {
                    float factor = (spanX + dpToPx(14)) / (initialSpanX + dpToPx(14));
                    float minimum = 1f / Math.max(1, Math.min(1024, count()));
                    float span = limit((initialRight - initialLeft) / factor, minimum, 1f);
                    float focus = limit((downX - axisMargin()) / width, 0f, 1f);
                    setHorizontalZoom(initialLeft + (initialRight - initialLeft - span) * focus, span, count());
                } else if (pinchAxis == 2) {
                    verticalZoom = limit(initialVertical * (spanY + dpToPx(14)) /
                            (initialSpanY + dpToPx(14)), .25f, 32f);
                }
            } else if (!multiTouch) {
                // Commit to one gesture. A tap must not move its own axis, and
                // returning to the starting point must not turn a pan into a tap.
                if (!dragged && withinTapSlop(event)) {
                    if (action == MotionEvent.ACTION_UP) performClick();
                    return true;
                }
                dragged = true;
                float span = zoomRight - zoomLeft;
                setHorizontalZoom(zoomLeft - (event.getX() - lastX) / width * span, span, count());
                lastX = event.getX();
            }
            invalidate();
        }
        return true;
    }

    private void drawSpectrum(Canvas canvas, double[] values, int startCh, int endCh, int chSpan,
                              int plotLeft, int plotTop, int plotWidth, int plotHeight,
                              double maxValue, double minNonZeroValue, float zero, double negative) {
        if (startCh >= values.length) return;

        if (bars) {
            drawBars(canvas, values, startCh, Math.min(endCh, values.length - 1), chSpan,
                    plotLeft, plotTop, plotWidth, plotHeight, maxValue, minNonZeroValue, zero, negative);
            return;
        }

        curvePath.reset();
        float firstX = 0, lastX = 0;
        boolean hasPrev = false;
        for (int ch = startCh; ch <= endCh && ch < values.length; ch++) {
            double v = values[ch];
            float x = plotLeft + (chSpan == 0 ? plotWidth / 2f : plotWidth * (ch - startCh) / (float) chSpan);
            float amplitude = v < 0 ? plotTop + plotHeight - zero : zero - plotTop;
            double ratio = scaledRatio(Math.abs(v), v < 0 ? negative : maxValue, minNonZeroValue);
            float y = zero - amplitude * (float) Math.copySign(ratio, v);
            if (startCh == endCh) {
                canvas.drawLine(x, zero, x, y, paintLine);
                canvas.drawCircle(x, y, dpToPx(2), paintLine);
            } else if (hasPrev) curvePath.lineTo(x, y);
            else {
                firstX = x;
                curvePath.moveTo(x, y);
            }
            lastX = x;
            hasPrev = true;
        }
        if (startCh != endCh && hasPrev) {
            fillPath.set(curvePath);
            fillPath.lineTo(lastX, zero);
            fillPath.lineTo(firstX, zero);
            fillPath.close();
            paintFill.setColor((paintLine.getColor() & 0x00ffffff) | 0x16000000);
            canvas.drawPath(fillPath, paintFill);
            canvas.drawPath(curvePath, paintLine);
        }
    }

    // A single draw call per trace. With more channels than pixels retain both
    // extrema in each column so a narrow peak or a negative residual stays visible.
    private static int barPixel(int index, float step, int width) {
        return Math.min(width - 1, Math.round(index * step));
    }

    // Probe the extremum actually drawn in a dense pixel. The readout still
    // uses the original (unfiltered) rates at the selected source channel.
    static int barChannel(double[] front, double[] back, int first, int last, int span,
                          int width, int pixel, boolean negative) {
        float step = width / (float) span;
        int best = -1;
        double height = -1;
        for (int i = first + Math.max(0, (int) ((pixel - .5f) / step) - 1); i <= last; i++) {
            int x = barPixel(i - first, step, width);
            if (x > pixel) break;
            if (x < pixel) continue;
            double value = front != null && i < front.length ? front[i] : 0;
            if (back != null && i < back.length) value = Math.max(value, back[i]);
            double h = negative ? -value : value;
            if (best < 0 || h > height) {
                best = i;
                height = h;
            }
        }
        return best;
    }

    private void drawBars(Canvas canvas, double[] values, int first, int last, int span,
                          int left, int top, int width, int height, double max, double minNonZero,
                          float zero, double negative) {
        int capacity = 4 * Math.min(last - first + 1, width);
        if (barLines.length < capacity) barLines = new float[capacity];
        float step = span == 0 ? width : width / (float) span;
        if (step > 1) {
            paintBars.setColor(paintLine.getColor());
            paintBars.setStyle(Paint.Style.FILL);
            // Android may antialias Paint() by default. Fractional adjacent
            // rectangles then blend with the background at their shared edge.
            paintBars.setAntiAlias(false);
            for (int i = first; i <= last; i++) {
                double value = values[i];
                if (value == 0) continue;
                int x1 = span == 0 ? left : Math.max(left, left + Math.round((i - first - .5f) * step));
                int x2 = span == 0 ? left + width
                        : Math.min(left + width, left + Math.round((i - first + .5f) * step));
                float y = value < 0
                        ? zero + (top + height - zero) * (float) scaledRatio(-value, negative, minNonZero)
                        : zero - (zero - top) * (float) scaledRatio(value, max, minNonZero);
                canvas.drawRect(x1, Math.min(zero, y), x2, Math.max(zero, y), paintBars);
            }
            return;
        }
        int n = 0;
        for (int i = first; i <= last; ) {
            int pixel = barPixel(i - first, step, width);
            float x = pixel + .5f;
            double low = 0, high = 0;
            do {
                low = Math.min(low, values[i]);
                high = Math.max(high, values[i]);
                i++;
            } while (i <= last && barPixel(i - first, step, width) == pixel);
            if (low == 0 && high == 0) continue;
            barLines[n++] = left + x;
            barLines[n++] = zero - (zero - top) * (float) scaledRatio(high, max, minNonZero);
            barLines[n++] = left + x;
            barLines[n++] = zero + (top + height - zero) * (float) scaledRatio(-low, negative, minNonZero);
        }
        paintBars.setColor(paintLine.getColor());
        paintBars.setStyle(Paint.Style.STROKE);
        paintBars.setStrokeWidth(1);
        canvas.drawLines(barLines, 0, n, paintBars);
    }

    // Label the value at half the height of the transformed axis.
    static double midpoint(String scale, double max, double minNonZero) {
        if (AtomSpectraSpectrogramView.SCALE_SQRT.equals(scale)) return max / 4;
        if (AtomSpectraSpectrogramView.SCALE_LOG.equals(scale))
            return max / (Math.sqrt(1 + max / minNonZero) + 1);
        return max / 2;
    }

    private double scaledRatio(double value, double max, double minNonZero) {
        if (value <= 0 || max <= 0) {
            return 0;
        }

        double ratio = 0;
        switch (this.scale) {
            case AtomSpectraSpectrogramView.SCALE_LOG:
                ratio = Math.log1p(value / minNonZero) / Math.log1p(max / minNonZero);
                break;
            case AtomSpectraSpectrogramView.SCALE_SQRT:
                ratio = Math.sqrt(value) / Math.sqrt(max);
                break;
            default:
                ratio = value / max;
                break;

        }

        if (ratio < 0) ratio = 0;
        if (ratio > 1) ratio = 1;

        return ratio;
    }

    private static String formatCps(double v) {
        // Use the same fallback as the spectrogram probe for nonzero rates
        // too small to be represented with two decimal places.
        return v != 0 && Math.abs(v) < .005 ? SpectrogramProbe.number(v, "0.##") : formatTick(v);
    }

    private int dpToPx(float dp) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp,
                Resources.getSystem().getDisplayMetrics());
    }
}
