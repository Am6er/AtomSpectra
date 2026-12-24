package org.fe57.atomspectra;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.Resources;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.View;

import java.util.Locale;

/**
 * Lightweight spectrum preview rendering two CPS line plots overlayed on the same axes.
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
    private float tapX = -1;
    private int bandFirst = -1, bandLast = -1;

    void highlightBand(int first, int last) {
        bandFirst = first;
        bandLast = last;
        invalidate();
    }

    @Override public boolean dispatchTouchEvent(android.view.MotionEvent event) {
        if (event.getActionMasked() == android.view.MotionEvent.ACTION_UP) tapX = event.getX();
        return super.dispatchTouchEvent(event);
    }

    @Override public boolean performClick() {
        boolean clicked = super.performClick();
        tapX = -1;
        return clicked;
    }

    int tappedChannel(int count) {
        if (tapX < 0) return count / 2;
        int left = axisMargin();
        return Math.round((tapX-left)*(count-1)/Math.max(1, getWidth()-left-dpToPx(MARGIN_RIGHT_DP)));
    }

    private int axisMargin() {
        float width = paintText.measureText(getResources().getString(R.string.spg_cps));
        if (mode == SpectrogramComparison.Mode.DIFFERENCE)
            width = Math.max(width, paintText.measureText("−0.000"));
        return Math.max(dpToPx(MARGIN_LEFT_DP), (int) Math.ceil(width) + dpToPx(4));
    }
    private int sourceColor = Color.WHITE;

    void setCurveColors(int baseline, int signal) {
        backgroundColor = baseline;
        sourceColor = signal;
        invalidate();
    }
    private static final int COLOR_GRID = 0xFF303030;
    private static final int COLOR_AXIS = 0xFF707070;
    private static final int COLOR_LABEL = 0xFFB0B0B0;

    private static final float TEXT_FONT_SIZE_DP = 10f;
    private static final float STROKE_WIDTH_DP = 1.2f;
    private static final float MARGIN_LEFT_DP = 28f;
    private static final float MARGIN_RIGHT_DP = 6f;
    private static final float MARGIN_TOP_DP = 8f;
    private static final float MARGIN_BOTTOM_DP = 16f;

    private double[] background;
    private double[] foreground;
    private double[] difference;
    private SpectrogramComparison.Mode mode = SpectrogramComparison.Mode.OVERLAY;
    private boolean hideLast;
    private boolean missingReference;
    boolean canCombine() { return !missingReference && foreground != null && background != null; }
    private double[] energies;
    private int[] channels;
    private String scale = AtomSpectraSpectrogramView.SCALE_SQRT;
    private int visibleStartChannel = -1;
    private int visibleEndChannel = -1;
    private String status;

    private final Paint paintLine = new Paint();
    private final Paint paintGrid = new Paint();
    private final Paint paintAxis = new Paint();
    private final Paint paintText = new Paint();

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

    public void setSpectra(double[] background, double[] foreground, double[] energies, int[] channels) {
        status = null;
        this.channels = channels;
        this.background = background;
        this.foreground = foreground;
        missingReference = false;
        difference = null;
        this.energies = energies;
        invalidate();
    }

    void setMode(SpectrogramComparison.Mode mode) {
        if (this.mode == mode) return;
        this.mode = mode;
        invalidate();
    }

    void setReferenceUnavailable() {
        missingReference = true;
        invalidate();
    }

    void hideLastRawChannel(boolean hide) {
        hideLast = hide;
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

    public void setScale(String scale) {
        this.scale = scale;
        invalidate();
    }

    /**
     * Restricts the X axis to channels in [startChannel, endChannel] (inclusive) in the
     * unbinned channel space. Pass -1, -1 to show the full range.
     */
    public void setVisibleChannelRange(int startChannel, int endChannel) {
        this.visibleStartChannel = startChannel;
        this.visibleEndChannel = endChannel;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        canvas.drawColor(Color.BLACK);

        int viewWidth = getWidth();
        int viewHeight = getHeight();
        if (viewWidth <= 0 || viewHeight <= 0) {
            return;
        }
        if (status != null || missingReference && mode != SpectrogramComparison.Mode.SLICE) {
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

        boolean signed = mode == SpectrogramComparison.Mode.DIFFERENCE && foreground != null && background != null;
        if (signed && difference == null) difference = subtract(foreground, background);
        double[] front = signed ? difference : foreground;
        double[] back = mode == SpectrogramComparison.Mode.OVERLAY || front == null ? background : null;
        int channelCount = front != null ? front.length : back != null ? back.length : 0;
        if (channelCount == 0) return;
        int startCh = (visibleStartChannel < 0) ? 0 : Math.max(0, visibleStartChannel);
        int endCh = (visibleEndChannel < 0) ? (channelCount - 1) : Math.min(channelCount - 1, visibleEndChannel);
        if (startCh >= channelCount) return;
        if (endCh < startCh) return;
        int chSpan = endCh - startCh;
        // Keep the physical channel axis and zoom mapping unchanged.
        int lastDrawn = hideLast && channelCount > 1 ? Math.min(channelCount - 2, endCh) : endCh;
        if (bandFirst >= 0 && bandLast >= startCh && bandFirst <= endCh) {
            float scale = plotWidth / (float) (chSpan + 1);
            float left = plotLeft + (Math.max(bandFirst, startCh) - startCh) * scale;
            float right = plotLeft + (Math.min(bandLast, endCh) - startCh + 1) * scale;
            canvas.save();
            canvas.clipRect(left, plotTop, right, plotBottom);
            canvas.drawColor(0x3868e0ea);
            canvas.restore();
        }

        // grid + axes
        int hLines = 1;
        for (int i = 0; i <= hLines; i++) {
            float y = plotTop + plotHeight * i / (float) hLines;
            canvas.drawLine(plotLeft, y, plotRight, y, paintGrid);
        }
        int vLines = 4;
        for (int i = 0; i <= vLines; i++) {
            float x = plotLeft + plotWidth * i / (float) vLines;
            canvas.drawLine(x, plotTop, x, plotBottom, paintGrid);
        }
        canvas.drawLine(plotLeft, plotTop, plotLeft, plotBottom, paintAxis);
        canvas.drawLine(plotLeft, plotBottom, plotRight, plotBottom, paintAxis);

        double maxCpsValue = 0;
        double minNonZeroCpsValue = Double.MAX_VALUE;
        for (int curve = 0; curve < 2; curve++) {
            double[] values = curve == 0 ? back : front;
            if (values == null) continue;
            for (int i = startCh; i <= lastDrawn && i < values.length; i++) {
                double val = Math.abs(values[i]);
                if (val > maxCpsValue) {
                    maxCpsValue = val;
                }
                if (val < minNonZeroCpsValue && val > 0) {
                    minNonZeroCpsValue = val;
                }
            }
        }
        if (maxCpsValue <= 0) {
            maxCpsValue = 1;
        }
        if (minNonZeroCpsValue > maxCpsValue) {
            minNonZeroCpsValue = maxCpsValue;
        }

        // X labels
        // left bound
        if (chSpan > 0) drawXLabel(canvas, startCh, plotLeft, plotBottom + paintText.getTextSize() + dpToPx(2), Paint.Align.LEFT);
        // middle
        drawXLabel(canvas, (startCh + endCh) / 2,
                (plotLeft + plotRight) / 2f,
                plotBottom + paintText.getTextSize() + dpToPx(2),
                Paint.Align.CENTER);
        // right bound
        if (chSpan > 0) drawXLabel(canvas, endCh, plotRight, plotBottom + paintText.getTextSize() + dpToPx(2), Paint.Align.RIGHT);

        // Y label - max CPS
        paintText.setTextAlign(Paint.Align.RIGHT);
        canvas.drawText(formatCps(maxCpsValue), plotLeft - dpToPx(2), plotTop + paintText.getTextSize(), paintText);
        canvas.drawText(cpsUnit, plotLeft - dpToPx(2), plotTop + paintText.getTextSize() * 2, paintText);
        if (signed) {
            float zero = plotTop + plotHeight / 2f;
            canvas.drawText("0", plotLeft - dpToPx(2), zero + paintText.getTextSize() / 3, paintText);
            canvas.drawText("−" + formatCps(maxCpsValue), plotLeft - dpToPx(2), plotBottom, paintText);
        } else canvas.drawText("0", plotLeft - dpToPx(2), plotBottom, paintText);

        if (lastDrawn < startCh) return;
        if (back != null) {
            paintLine.setColor(backgroundColor);
            // Keep the baseline visible under a nearly identical slice without shifting either curve.
            if (front != null) paintLine.setStrokeWidth(dpToPx(2.6f));
            drawSpectrum(canvas, back, startCh, lastDrawn, chSpan, plotLeft, plotTop, plotWidth, plotHeight, maxCpsValue, minNonZeroCpsValue, false);
            paintLine.setStrokeWidth(dpToPx(STROKE_WIDTH_DP));
        }
        if (front != null) {
            paintLine.setColor(sourceColor);
            drawSpectrum(canvas, front, startCh, lastDrawn, chSpan, plotLeft, plotTop, plotWidth, plotHeight, maxCpsValue, minNonZeroCpsValue, signed);
        }
        if (signed) {
            float zero = plotTop + plotHeight / 2f;
            canvas.drawLine(plotLeft, zero, plotRight, zero, paintAxis);
        }
    }

    private void drawXLabel(Canvas canvas, int channel, float x, float y, Paint.Align align) {
        paintText.setTextAlign(align);
        String label;
        if (energies != null && channel >= 0 && channel < energies.length && Double.isFinite(energies[channel])) {
            label = Math.round(energies[channel]) + " " + getResources().getString(R.string.spg_kev);
        } else {
            int original = channels == null ? channel : channels[channel];
            if (channels != null && align == Paint.Align.LEFT)
                original = channel == 0 ? 0 : channels[channel - 1] + 1;
            if (channels != null && align == Paint.Align.CENTER && original < channels[channels.length - 1])
                original++;
            label = original + " " + getResources().getString(R.string.spg_channel);
        }
        canvas.drawText(label, x, y, paintText);
    }

    private void drawSpectrum(Canvas canvas, double[] values, int startCh, int endCh, int chSpan,
                              int plotLeft, int plotTop, int plotWidth, int plotHeight,
                              double maxValue, double minNonZeroValue, boolean signed) {
        if (startCh >= values.length) return;
        float zero = plotTop + plotHeight * (signed ? .5f : 1f);
        float amplitude = zero - plotTop;
        float prevX = 0, prevY = 0;
        boolean hasPrev = false;
        for (int ch = startCh; ch <= endCh && ch < values.length; ch++) {
            double v = values[ch];
            float x = plotLeft + (chSpan == 0 ? plotWidth / 2f : plotWidth * (ch - startCh) / (float) chSpan);
            double ratio = scaledRatio(Math.abs(v), maxValue, minNonZeroValue);
            float y = zero - amplitude * (float) Math.copySign(ratio, v);
            if (startCh == endCh) {
                canvas.drawLine(x, zero, x, y, paintLine);
                canvas.drawCircle(x, y, dpToPx(2), paintLine);
            } else if (hasPrev) {
                canvas.drawLine(prevX, prevY, x, y, paintLine);
            }
            prevX = x;
            prevY = y;
            hasPrev = true;
        }
    }

    private double scaledRatio(double value, double max, double minNonZero) {
        if (value <= 0 || max <= 0) {
            return 0;
        }

        double ratio = 0;
        switch (this.scale) {
            case AtomSpectraSpectrogramView.SCALE_LOG:
                if (max <= minNonZero) {
                    ratio = 1;
                } else {
                    ratio = Math.log(value / minNonZero + 1) / Math.log(max / minNonZero + 1);
                }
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
        if (v >= 1000) {
            return String.format(Locale.US, "%.0f", v);
        } else if (v >= 10) {
            return String.format(Locale.US, "%.1f", v);
        } else if (v >= 1) {
            return String.format(Locale.US, "%.2f", v);
        }
        return String.format(Locale.US, v > 0 && v < .001 ? "%.1g" : "%.3f", v);
    }

    private int dpToPx(float dp) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp,
                Resources.getSystem().getDisplayMetrics());
    }
}
