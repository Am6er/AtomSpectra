package org.fe57.atomspectra;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PathMeasure;
import android.graphics.Rect;
import android.graphics.RectF;
import android.net.Uri;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.widget.TextView;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;

import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/** Canvas commands from the software draw path, in the same coordinates as the view. */
public class SpectrogramRenderingRegressionTest {
    private final Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();

    private interface Check { void run() throws Exception; }

    private void onMain(Check check) throws Exception {
        AtomicReference<Throwable> error = new AtomicReference<>();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            try { check.run(); } catch (Throwable t) { error.set(t); }
        });
        if (error.get() != null) throw new AssertionError(error.get());
    }

    private int dp(float n) {
        return Math.max(1, Math.round(n * app.getResources().getDisplayMetrics().density));
    }

    private SpectrogramUIViewState state() throws Exception {
        Constructor<SpectrogramUIViewState> c = SpectrogramUIViewState.class.getDeclaredConstructor();
        c.setAccessible(true);
        SpectrogramUIViewState s = c.newInstance();
        s.onNewRecording("");
        s.chartMask = 0;
        s.fitTime = false;
        s.autoScroll = false;
        AtomSpectraSpectrogramView.SelectionBound zero = AtomSpectraSpectrogramView.SelectionBound.zeroIndex();
        s.setSelection(zero, zero, zero, zero);
        return s;
    }

    private static final class Text {
        final String text;
        final float x, y, left, right, top, bottom;
        final Paint.Align align;
        final int color;
        Text(String text, float x, float y, Paint p) {
            this.text = text; this.x = x; this.y = y; align = p.getTextAlign(); color = p.getColor();
            float width = p.measureText(text);
            left = x - (align == Paint.Align.CENTER ? width / 2 : align == Paint.Align.RIGHT ? width : 0);
            right = left + width;
            // Use the painted digits. Font-wide leading also reserves space for accents.
            Rect ink = new Rect();
            p.getTextBounds(text, 0, text.length(), ink);
            top = y + ink.top;
            bottom = y + ink.bottom;
        }
    }

    private static final class Line {
        final float x, y, x2, y2;
        final int color;
        Line(float x, float y, float x2, float y2, Paint p) {
            this.x = x; this.y = y; this.x2 = x2; this.y2 = y2; color = p.getColor();
        }
    }

    private static final class Commands extends Canvas {
        static final class BitmapDraw {
            final Bitmap bitmap;
            final Rect src, dst;
            final int color;
            BitmapDraw(Bitmap bitmap, Rect src, Rect dst, Paint p) {
                this.bitmap = bitmap;
                this.src = src == null ? null : new Rect(src);
                this.dst = dst == null ? null : new Rect(dst);
                color = p == null ? 0 : p.getColor();
            }
        }

        static final class RectDraw {
            final float left, top, right, bottom;
            final int color;
            RectDraw(float left, float top, float right, float bottom, Paint p) {
                this.left = left; this.top = top; this.right = right; this.bottom = bottom;
                color = p == null ? 0 : p.getColor();
            }
        }

        final List<Text> texts = new ArrayList<>();
        final List<Line> lines = new ArrayList<>();
        final List<Path> pathsGeometry = new ArrayList<>();
        final List<float[]> barPoints = new ArrayList<>();
        final List<BitmapDraw> bitmapDraws = new ArrayList<>();
        final List<RectDraw> rectDraws = new ArrayList<>();
        final List<Integer> clears = new ArrayList<>();
        int images, paths, circles, barBatches;
        @Override public void drawColor(int color) { clears.add(color); }
        @Override public void drawText(String t, float x, float y, Paint p) { texts.add(new Text(t, x, y, p)); }
        @Override public void drawLine(float x, float y, float x2, float y2, Paint p) {
            lines.add(new Line(x, y, x2, y2, p));
        }
        @Override public void drawBitmap(Bitmap b, Rect src, Rect dst, Paint p) {
            images++;
            bitmapDraws.add(new BitmapDraw(b, src, dst, p));
        }
        @Override public void drawRect(float left, float top, float right, float bottom, Paint p) {
            rectDraws.add(new RectDraw(left, top, right, bottom, p));
        }
        @Override public void drawRect(RectF rect, Paint p) {
            rectDraws.add(new RectDraw(rect.left, rect.top, rect.right, rect.bottom, p));
        }
        @Override public void drawPath(Path path, Paint p) {
            paths++;
            pathsGeometry.add(new Path(path));
        }
        @Override public void drawCircle(float x, float y, float radius, Paint p) { circles++; }
        @Override public void drawLines(float[] pts, int offset, int count, Paint p) {
            barBatches++;
            float[] copy = new float[count];
            System.arraycopy(pts, offset, copy, 0, count);
            barPoints.add(copy);
        }
    }

    private static boolean containsText(Commands c, String text) {
        for (Text t : c.texts) if (t.text.equals(text)) return true;
        return false;
    }

    @Test public void differenceTextureKeepsSymmetricLimitsMissingCellsAndPaletteIdentity() throws Exception {
        onMain(() -> {
            SpectrogramUIViewState ui = SpectrogramUIViewState.instance;
            SpectrogramProjection saved = ui.projection;
            boolean hidden = ui.hideLast;
            try {
                ui.hideLast = false;
                ui.projection = SpectrogramProjection.ORIGINAL;
                double[] scale = {0, 1};
                AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
                data.addWindowSegment(null, 8, 0, "A");
                data.addDelta(new long[]{1, 4, 8}, 1, 1000, scale, RowTelemetry.EMPTY);
                data.addDelta(new long[]{4, 4, 5}, 1, 2000, scale, RowTelemetry.EMPTY);
                data.addDelta(new long[]{4, 4, 5}, 1, 3000, new double[]{0, 2}, RowTelemetry.EMPTY);
                SpectrogramRangeExporter.Sum background = new SpectrogramRangeExporter.Sum();
                background.add(new long[]{4, 4, 5}, 1000000, 1000, scale, "A");
                int[] colors = {Color.BLUE, Color.BLACK, Color.RED};
                SpectrogramRaster.Style original = new SpectrogramRaster.Style(colors, 0, 1, 0);
                ui.projection = new SpectrogramProjection(1, background, 0, 0);
                SpectrogramFrame frame = new SpectrogramFrame(data.takeSnapshot(), 1, 1);
                SpectrogramRaster.Style style = new SpectrogramRaster.Style(colors, -1, .5, 0);
                assertSame(original, original.fitted(frame, 0, 3));
                assertSame(style, style.fitted(frame, 1, 3));
                SpectrogramRaster.Style fitted = style.fitted(frame, 0, 3);
                assertEquals(-3, fitted.min, 0);
                assertEquals(1.0 / 6, fitted.invRange, 0);
                assertEquals(0xff404040, fitted.color(Float.POSITIVE_INFINITY));
                assertEquals(Color.BLACK, original.color(Float.NEGATIVE_INFINITY));
                CancellationToken token = new CancellationToken();
                frame.raster = fitted.prepare(frame, token);
                assertNotNull(frame.raster);
                Bitmap image = frame.raster.image;
                assertEquals(Color.BLUE, image.getPixel(0, 0));
                assertEquals(Color.BLACK, image.getPixel(1, 0));
                assertEquals(Color.RED, image.getPixel(2, 0));
                assertEquals(0xff404040, image.getPixel(1, 2));
                SpectrogramRaster.Style equivalent = new SpectrogramRaster.Style(colors.clone(), -3, 1.0 / 6, 0);
                assertSame(frame.raster, equivalent.prepare(frame, token));
                assertNotSame(frame.raster, new SpectrogramRaster.Style(colors, -3, 1.0 / 5, 0)
                        .prepare(frame, token));
                data.addWindowSegment(null, 8, 0, "B");
                data.addDelta(new long[]{1, 2, 3}, 1, 4000, scale, RowTelemetry.EMPTY);
                SpectrogramFrame multiple = new SpectrogramFrame(data.takeSnapshot(), 1, 1);
                assertEquals(2, multiple.traces.size());
                assertSame(style, style.fitted(multiple, 0, 3));
                assertTrue(fitted.matches(colors.clone(), -3, 1.0 / 6));
                assertFalse(fitted.matches(colors, -3, 1.0 / 5));
                int[] other = {Color.BLUE, 0x80000000, Color.GREEN};
                SpectrogramRaster alternate = new SpectrogramRaster.Style(other, -3, 1.0 / 6, 0)
                        .prepare(frame, token);
                assertNotSame(frame.raster, alternate);
                assertTrue(alternate.image.hasAlpha());
                assertEquals(0x80000000, alternate.image.getPixel(1, 0));
                assertEquals(Color.GREEN, alternate.image.getPixel(2, 0));
                assertEquals(Color.RED, image.getPixel(2, 0));
                SpectrogramRaster narrow = new SpectrogramRaster.Style(colors, -3, 1.0 / 6, 2)
                        .prepare(frame, token);
                assertEquals(2, narrow.image.getWidth());
                assertNotSame(frame.raster, narrow);
            } finally {
                ui.hideLast = hidden;
                ui.projection = saved;
            }
        });
    }

    @Test public void peakTextureDeclinesEmptyOrOversizedSamplesAndAcceptsBoundaryWidth() throws Exception {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean hidden = state.hideLast;
        try {
            state.hideLast = false;
            SpectrogramRaster.Style style = new SpectrogramRaster.Style(
                    new int[]{Color.BLACK, Color.WHITE}, 0, 1, 0);
            for (int width : new int[]{0, 2049, 2048}) {
                AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
                data.addWindowSegment(null, 8, 0, "A");
                float[] maxima = new float[width];
                if (width > 0) maxima[width - 1] = 1;
                // Exercise the texture boundary independently of the normal binner's width cap.
                data.addBin(2, new long[]{1, 2}, 2, new double[]{0, 1}, 1000, 3000,
                        RowTelemetry.EMPTY, 0, 0, false, 2, maxima, 0, 1, 0);
                SpectrogramFrame frame = new SpectrogramFrame(data.takeSnapshot(), 1, 2, SpectrogramProjection.PEAKS);
                assertEquals(width, frame.segments.get(0).get(0).length);
                SpectrogramRaster raster = style.prepare(frame, new CancellationToken());
                if (width == 2048) {
                    assertNotNull(raster);
                    assertEquals(2048, raster.image.getWidth());
                    assertEquals(Color.WHITE, raster.image.getPixel(2047, 0));
                } else {
                    assertNull(raster);
                    assertNull(frame.raster);
                }
            }
        } finally {
            state.hideLast = hidden;
        }
    }

    @Test public void trimmedRasterUsesTheExactPixelBudgetAndChecksCancellationBeforeAllocation() throws Exception {
        int[] colors = {Color.BLACK, Color.WHITE};
        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
        data.addWindowSegment(null, 8, 0, "A");
        long[] counts = new long[1024];
        counts[0] = 1;
        double[] grid = {0, 1};
        for (int i = 0; i < 128; i++) data.addDelta(counts, 1, (i + 1) * 1000L, grid, RowTelemetry.EMPTY);
        SpectrogramFrame exact = new SpectrogramFrame(data.takeSnapshot(), 1, 1, SpectrogramProjection.ORIGINAL);
        data.addDelta(counts, 1, 129000, grid, RowTelemetry.EMPTY);
        SpectrogramFrame over = new SpectrogramFrame(data.takeSnapshot(), 1, 1, SpectrogramProjection.ORIGINAL);
        CancellationToken token = new CancellationToken();
        SpectrogramRaster.Style style = new SpectrogramRaster.Style(colors, 0, 1, 0);
        SpectrogramMemory.trim();
        try {
            assertNull(new SpectrogramRaster.Style(null, 0, 1, 0).prepare(exact, token));
            assertNull(new SpectrogramRaster.Style(colors, 0, 0, 0).prepare(exact, token));
            assertNull(style.prepare(over, token));
            SpectrogramRaster image = style.prepare(exact, token);
            assertNotNull(image);
            assertEquals(1024, image.image.getWidth());
            assertEquals(128, image.image.getHeight());
            assertEquals(Color.WHITE, image.image.getPixel(0, 127));
            assertNotNull(new SpectrogramRaster.Style(colors, 0, 1, 512).prepare(over, token));
            token.cancel();
            assertThrows(java.io.InterruptedIOException.class, () -> style.prepare(exact, token));
        } finally { SpectrogramMemory.reset(); }
    }

    @Test public void trendDrawsAndSelectsDatedAndElapsedIntervals() throws Exception {
        onMain(() -> {
            for (boolean dated : new boolean[]{true, false}) {
                SpectrogramEventSearch.Trend trend = new SpectrogramEventSearch.Trend(6);
                for (int i = 0; i < 6; i++) {
                    long start = dated ? 1700000000000L + i * 3600000L : 0;
                    trend.append(10 + i * 3, 10, start, dated ? start + 3600000 : 0);
                }
                TextView readout = new TextView(app);
                SpectrogramTrendView view = new SpectrogramTrendView(app, trend, readout, -1);
                assertEquals(5, view.selected());
                view.layout(0, 0, dp(500), dp(240));
                Commands full = new Commands();
                view.draw(full);
                assertTrue(full.paths >= 2);
                assertTrue(full.circles >= 6);
                assertTrue(full.texts.size() >= 7);
                String last = readout.getText().toString();
                MotionEvent down = MotionEvent.obtain(0, 10, MotionEvent.ACTION_DOWN, 0, dp(80), 0);
                MotionEvent up = MotionEvent.obtain(0, 20, MotionEvent.ACTION_UP, 0, dp(80), 0);
                try {
                    assertTrue(view.onTouchEvent(down));
                    assertTrue(view.onTouchEvent(up));
                } finally { down.recycle(); up.recycle(); }
                assertEquals(0, view.selected());
                assertNotEquals(last, readout.getText().toString());
                view.onKeyDown(KeyEvent.KEYCODE_DPAD_RIGHT, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT));
                assertEquals(1, view.selected());
                view.onKeyDown(KeyEvent.KEYCODE_DPAD_LEFT, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT));
                assertEquals(0, view.selected());
                view.layout(0, 0, dp(70), dp(70));
                Commands small = new Commands();
                view.draw(small);
                assertTrue(small.paths >= 2);
                assertTrue(small.circles >= 1);
                view.layout(0, 0, 1, 1);
                view.draw(new Commands());
            }
        });
    }

    @Test public void probeMatchesTheOnlyDrawnChannelAndSkipsAHiddenOverflowBin() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramPreviewView view = new AtomSpectraSpectrogramPreviewView(app);
            view.hideLastRawChannel(true);
            view.setStyle(false, false);
            view.setSpectra(null, new double[]{7}, null, new int[]{0});
            for (int size : new int[]{0, 1}) {
                view.layout(0, 0, size, size);
                Commands empty = new Commands();
                view.draw(empty);
                assertTrue(empty.lines.isEmpty() && empty.texts.isEmpty());
            }
            view.layout(0, 0, dp(500), dp(220));
            view.inspectPoint();
            Commands one = new Commands();
            view.draw(one);
            assertEquals(1, one.circles);
            String units = app.getString(R.string.water_cps);
            assertTrue(one.texts.stream().anyMatch(t -> t.text.endsWith(" · " + AtomSpectraSpectrogramPreviewView.formatTick(7) + " " + units)));
            view.setSpectra(null, new double[]{7, 0, 900}, null, new int[]{0, 1, 2});
            view.setVisibleChannelRange(2, 2);
            view.inspectPoint();
            Commands hidden = new Commands();
            view.draw(hidden);
            assertEquals(0, hidden.circles);
            assertTrue(hidden.texts.stream().noneMatch(t -> t.text.endsWith(" " + units)));
            view.hideLastRawChannel(false);
            view.inspectPoint();
            Commands visible = new Commands();
            view.draw(visible);
            assertEquals(1, visible.circles);
            assertTrue(visible.texts.stream().anyMatch(t -> t.text.endsWith(" · " + AtomSpectraSpectrogramPreviewView.formatTick(900) + " " + units)));
            for (int[] range : new int[][]{{3, 5}, {2, 1}}) {
                view.setVisibleChannelRange(range[0], range[1]);
                view.inspectPoint();
                Commands invalid = new Commands();
                view.draw(invalid);
                assertTrue(invalid.texts.isEmpty() && invalid.circles == 0);
            }
        });
    }

    @Test public void zoomClipsHighlightedBandAtBothEdgesAndWaitsForUsableHeight() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramPreviewView view = new AtomSpectraSpectrogramPreviewView(app);
            view.setInteractive(true);
            view.setArchiveSpectra(null, new double[]{1, 2, 3, 4, 5, 6, 7, 8}, null, null);
            view.restoreZoom(2, 8, 4, 1);
            view.highlightBand(0, 3);
            int width = dp(380), height = dp(190);
            for (int h : new int[]{0, dp(12)}) {
                view.layout(0, 0, width, h);
                Commands empty = new Commands();
                view.draw(empty);
                assertTrue(empty.lines.isEmpty() && empty.texts.isEmpty());
                assertFalse(empty.clears.contains(0x3868e0ea));
            }
            view.layout(0, 0, width, height);
            for (int[] band : new int[][]{{0, 1}, {6, 7}, {0, 3}, {4, 7}, {0, 7}}) {
                view.highlightBand(band[0], band[1]);
                Commands commands = new Commands();
                view.draw(commands);
                RectF plot = previewPlot(commands);
                assertEquals(band[1] >= 2 && band[0] <= 5, commands.clears.contains(0x3868e0ea));
                Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                Bitmap unmarked = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                try {
                    view.draw(new Canvas(bitmap));
                    view.highlightBand(-1, -1);
                    view.draw(new Canvas(unmarked));
                    for (int channel = 2; channel <= 5; channel++) {
                        int x = Math.round(plot.left + (channel - 1.5f) * plot.width() / 4);
                        int colored = 0;
                        for (int y = (int) plot.top + 1; y < (int) plot.bottom; y++) {
                            if (bitmap.getPixel(x, y) != unmarked.getPixel(x, y)) colored++;
                        }
                        assertEquals("Visible channel " + channel, band[0] <= channel && channel <= band[1],
                                colored > plot.height() / 2);
                    }
                } finally {
                    unmarked.recycle();
                    bitmap.recycle();
                }
            }
        });
    }

    @Test public void archiveReplayUpdatesChangedRatesAndRebuildsSmoothingForANewGrid() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramPreviewView view = new AtomSpectraSpectrogramPreviewView(app);
            view.layout(0, 0, dp(500), dp(220));
            int[] grid = {20, 21, 22};
            double[] signal = {1, 7, 3}, background = {1, 1, 1};
            view.setMode(SpectrogramComparison.Mode.SLICE);
            view.setArchiveSpectra(background, signal, null, grid);
            view.inspectPoint();
            assertPreviewReading(view, 21, R.string.spg_channel, true);
            view.setArchiveSpectra(background, new double[]{1, 9, 3}, null, grid);
            assertPreviewReading(view, 21, R.string.spg_channel, false);
            view.setArchiveSpectra(background, signal, null, grid);
            view.inspectPoint();
            view.setArchiveSpectra(new double[]{1, 3, 1}, signal, null, grid);
            assertPreviewReading(view, 21, R.string.spg_channel, false);
            view.setReferenceUnavailable();
            assertFalse(view.canCombine());
            int window = UIViewState.instance.smoothWindow;
            try {
                UIViewState.instance.smoothWindow = 1;
                view.setStyle(true, false);
                view.setArchiveSpectra(background, signal, null, grid);
                assertTrue(view.canCombine());
                UIViewState.instance.smoothWindow = 2;
                view.setArchiveSpectra(new double[]{2}, new double[]{7}, null, new int[]{64});
                view.setInteractive(true);
                view.hideLastRawChannel(true);
                view.restoreZoom(0, 1, 1, 1);
                view.inspectPoint();
                assertPreviewReading(view, 64, R.string.spg_channel, true);
            } finally { UIViewState.instance.smoothWindow = window; }
        });
    }

    @Test public void differenceWhileLoadingKeepsTheBackgroundAndCentersItsSingleBar() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramPreviewView view = new AtomSpectraSpectrogramPreviewView(app);
            view.layout(0, 0, dp(420), dp(190));
            view.setArchiveSpectra(new double[]{2, 7, 3}, null, null, new int[]{10, 11, 12});
            view.setMode(SpectrogramComparison.Mode.DIFFERENCE);
            view.setStyle(true, true);
            view.setScale(AtomSpectraSpectrogramView.SCALE_LOG);
            view.showUpdating("loading");
            view.setVisibleChannelRange(1, 1);
            view.inspectPoint();
            Commands waiting = new Commands();
            view.draw(waiting);
            assertTrue(containsText(waiting, "loading"));
            assertEquals(1, waiting.barPoints.size());
            float[] bar = waiting.barPoints.get(0);
            assertEquals(4, bar.length);
            assertEquals(previewPlot(waiting).centerX(), bar[0], 1f);
            assertEquals(bar[0], bar[2], 0);
            assertNotEquals(bar[1], bar[3], 0);
            assertPreviewReading(view, 11, R.string.spg_channel, true);
            view.showUpdating("");
            Commands quiet = new Commands();
            view.draw(quiet);
            assertFalse(containsText(quiet, "loading"));
            assertArrayEquals(bar, quiet.barPoints.get(0), 0);
            view.setSpectra(new double[]{2, 7, 3}, new double[]{3, 10, 4}, null, new int[]{10, 11, 12});
            assertPreviewReading(view, 11, R.string.spg_channel, false);
        });
    }

    @Test public void previewVerticalTicksFallBackAtInvalidStepsAndRoundFiniteValuesUp() throws Exception {
        java.lang.reflect.Method ceiling = AtomSpectraSpectrogramPreviewView.class
                .getDeclaredMethod("niceCeiling", double.class);
        ceiling.setAccessible(true);
        for (double step : new double[]{0, -0.5, Double.NaN, Double.POSITIVE_INFINITY}) {
            assertEquals(1, (double) ceiling.invoke(null, step), 0);
        }
        assertEquals(2.5, (double) ceiling.invoke(null, 2.5), 0);
        assertEquals(5, (double) ceiling.invoke(null, Math.nextUp(2.5)), 0);
        assertEquals(0.25, (double) ceiling.invoke(null, 0.21), 1e-12);
    }

    @Test public void previewTicksHandleUnitStepsAndIndistinguishableAdjacentEnergies() throws Exception {
        assertEquals(1, AtomSpectraSpectrogramPreviewView.niceAxisStep(1), 0);
        onMain(() -> {
            AtomSpectraSpectrogramPreviewView view = new AtomSpectraSpectrogramPreviewView(app);
            view.layout(0, 0, dp(500), dp(220));
            double base = 1e15;
            view.setSpectra(null, new double[]{1, 2}, new double[]{base, Math.nextUp(base)}, null);
            Commands tight = new Commands();
            view.draw(tight);
            assertEquals(2, tight.paths);
            assertTrue(containsText(tight, app.getString(R.string.spg_kev)));
            // A partial energy grid falls back to the explicit channel, then the array index.
            view.setMode(SpectrogramComparison.Mode.SLICE);
            view.setSpectra(new double[]{7}, new double[]{1, 7, 7}, new double[]{55}, new int[]{16, 17, 18});
            view.setVisibleChannelRange(1, 1);
            view.inspectPoint();
            assertPreviewReading(view, 17, R.string.spg_channel, true);
            Commands partial = new Commands();
            view.draw(partial);
            assertTrue(containsText(partial, app.getString(R.string.spg_channel)));
            assertFalse(containsText(partial, app.getString(R.string.spg_kev)));
            view.setVisibleChannelRange(0, 0);
            view.setMode(SpectrogramComparison.Mode.BACKGROUND);
            view.inspectPoint();
            assertPreviewReading(view, 55, R.string.spg_kev, true);
            view.setMode(SpectrogramComparison.Mode.SLICE);
            view.setSpectra(null, new double[]{1, 7, 7}, null, new int[]{0, 17});
            view.setVisibleChannelRange(1, 1);
            view.inspectPoint();
            assertPreviewReading(view, 1, R.string.spg_channel, true);
            view.setVisibleChannelRange(2, 2);
            view.inspectPoint();
            assertPreviewReading(view, 2, R.string.spg_channel, true);
        });
    }

    @Test public void archiveReplayKeepsProbeOnlyForTheSameChannelAndEnergyGrid() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramPreviewView view = new AtomSpectraSpectrogramPreviewView(app);
            view.layout(0, 0, dp(500), dp(220));
            double[] signal = {1, 7, 9};
            int[] channels = {10, 11, 12};
            view.setArchiveSpectra(null, signal, null, channels);
            view.inspectPoint();
            assertPreviewReading(view, 11, R.string.spg_channel, true);
            view.setArchiveSpectra(null, signal.clone(), null, channels);
            assertPreviewReading(view, 11, R.string.spg_channel, true);
            view.showUpdating("refreshing");
            view.setArchiveSpectra(null, signal, null, channels.clone());
            assertPreviewReading(view, 11, R.string.spg_channel, true);

            int[] shifted = {21, 22, 23};
            view.setArchiveSpectra(null, signal, null, shifted);
            assertPreviewReading(view, 11, R.string.spg_channel, false);
            view.inspectPoint();
            assertPreviewReading(view, 22, R.string.spg_channel, true);
            view.setArchiveSpectra(null, signal, new double[]{40, 42, 44}, shifted);
            assertPreviewReading(view, 22, R.string.spg_channel, false);
            view.inspectPoint();
            assertPreviewReading(view, 42, R.string.spg_kev, true);
            view.setArchiveSpectra(null, signal, new double[]{40, 43, 44}, shifted);
            assertPreviewReading(view, 42, R.string.spg_kev, false);
            view.inspectPoint();
            assertPreviewReading(view, 43, R.string.spg_kev, true);
        });
    }

    private void assertPreviewReading(AtomSpectraSpectrogramPreviewView view, int x, int unit, boolean visible) {
        Commands canvas = new Commands();
        view.draw(canvas);
        String reading = app.getString(R.string.water_reading,
                AtomSpectraSpectrogramPreviewView.formatTick(x), app.getString(unit),
                AtomSpectraSpectrogramPreviewView.formatTick(7), app.getString(R.string.water_cps));
        assertEquals(reading, visible, containsText(canvas, reading));
        assertFalse(containsText(canvas, "refreshing"));
    }

    @Test public void restoringOnlyTheHiddenOverflowChannelShowsTheLastUsableChannel() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramPreviewView view = new AtomSpectraSpectrogramPreviewView(app);
            view.layout(0, 0, dp(500), dp(220));
            view.setInteractive(true);
            view.hideLastRawChannel(true);
            view.setArchiveSpectra(null, new double[]{1, 2, 7, 999}, null, new int[]{0, 1, 2, 3});
            view.restoreZoom(3, 4, 1, Float.NaN);
            assertEquals(2, view.zoomFirst());
            assertEquals(1, view.zoomWidth());
            assertEquals(1f, view.zoomVertical(), 0f);
            view.inspectPoint();
            assertPreviewReading(view, 2, R.string.spg_channel, true);
        });
    }

    @Test public void previewDrawsComparisonModesStylesAndPendingStates() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramPreviewView view = new AtomSpectraSpectrogramPreviewView(app);
            view.layout(0, 0, dp(500), dp(220));
            double[] bg = new double[128], signal = new double[128], energy = new double[128];
            int[] channels = new int[128];
            for (int i = 0; i < 128; i++) {
                bg[i] = 2 + i % 4;
                signal[i] = i % 7;
                energy[i] = i * 2;
                channels[i] = i;
            }
            view.setSpectra(bg, signal, energy, channels);
            Commands overlay = new Commands();
            view.draw(overlay);
            assertTrue(overlay.paths >= 4);
            assertTrue(containsText(overlay, app.getString(R.string.spg_kev)));
            view.inspectPoint();
            Commands probe = new Commands();
            view.draw(probe);
            assertTrue(probe.texts.size() > overlay.texts.size());
            view.showUpdating("pending");
            Commands updating = new Commands();
            view.draw(updating);
            assertTrue(containsText(updating, "pending"));
            view.setMode(SpectrogramComparison.Mode.DIFFERENCE);
            view.setSpectra(bg, signal, null, channels);
            view.setVisibleChannelRange(20, 75);
            view.setStyle(true, true);
            view.setScale(AtomSpectraSpectrogramView.SCALE_LOG);
            view.hideLastRawChannel(true);
            Commands bars = new Commands();
            view.draw(bars);
            assertTrue(bars.barBatches > 0);
            assertTrue(containsText(bars, app.getString(R.string.spg_channel)));
            view.setReferenceUnavailable();
            Commands unavailable = new Commands();
            view.draw(unavailable);
            assertTrue(containsText(unavailable, app.getString(R.string.event_no_data)));
            view.setMode(SpectrogramComparison.Mode.SLICE);
            Commands slice = new Commands();
            view.draw(slice);
            assertTrue(slice.barBatches > 0);
            view.showStatus("empty");
            Commands empty = new Commands();
            view.draw(empty);
            assertTrue(containsText(empty, "empty"));
        });
    }

    @Test public void rateLanesDrawTracesAndMissingMeasurementsAndProbe() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            for (int part = 0; part < 2; part++) {
                data.addWindowSegment(Uri.EMPTY, 8, 0, "test");
                for (int i = 0; i < 30; i++)
                    data.addDelta(new long[]{i + 1, 2, 0}, 1, 1700000000000L + (part * 60 + i) * 1000L,
                            new double[]{0, 1}, RowTelemetry.EMPTY);
            }
            SpectrogramUIViewState state = state();
            state.chartMask = SpectrogramChartsView.RATES;
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            Commands rates = draw(plot, data, state, dp(650), dp(400));
            String[] titles = app.getResources().getStringArray(R.array.side_keys);
            assertTrue(containsText(rates, titles[SpectrogramChartsView.ALL]));
            assertTrue(containsText(rates, titles[SpectrogramChartsView.PEAK]));
            assertTrue("Both lanes draw paths", rates.paths >= 4);
            plot.rates().mark(data.takeSnapshot().atRow(1), () -> {});
            Commands probe = new Commands();
            plot.draw(probe);
            boolean cursor = false;
            for (Line l : probe.lines) if (l.color == 0xefffffff && l.y == l.y2 && l.x2 > l.x) cursor = true;
            assertTrue("Probe draws across plot and lanes", cursor);
            plot.rates().clearPoint();
            state.chartMask = (1 << SpectrogramChartsView.ALT) | (1 << SpectrogramChartsView.PRESS);
            Commands missing = draw(plot, data, state, dp(650), dp(400));
            assertTrue(containsText(missing, titles[SpectrogramChartsView.ALT]));
            assertTrue(containsText(missing, titles[SpectrogramChartsView.PRESS]));
            assertTrue("Missing telemetry is shown explicitly", containsText(missing, "—"));
        });
    }

    private Commands draw(AtomSpectraSpectrogramView plot, AtomSpectraSpectrogramData data,
                          SpectrogramUIViewState state, int width, int height) {
        plot.layout(0, 0, width, height);
        plot.renderSpectrogram(data.takeSnapshot(), state, false);
        Commands c = new Commands();
        plot.draw(c);
        return c;
    }

    @Test public void updatingPreviewKeepsBothCurvesUntilReplacementOrFailure() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramPreviewView view = new AtomSpectraSpectrogramPreviewView(app, null, 0);
            view.layout(0, 0, dp(380), dp(190));
            view.showUpdating("initial");
            Commands first = new Commands();
            view.draw(first);
            assertTrue(first.texts.stream().anyMatch(t -> t.text.equals("initial")));
            view.setSpectra(new double[]{1, 2, 3, 5}, new double[]{10, 4, 1, 5},
                    new double[]{0, 1, 2, 3}, new int[]{0, 1, 2, 3});
            view.showUpdating("refreshing");
            Commands busy = new Commands();
            view.draw(busy);
            assertTrue(view.canCombine());
            assertTrue(busy.texts.stream().anyMatch(t -> t.text.equals("refreshing")));
            assertTrue(busy.texts.stream().anyMatch(t -> t.text.equals("10")));
            assertFalse(busy.texts.stream().anyMatch(t -> t.text.equals("initial")));
            view.setSpectra(null, new double[]{2, 3, 4, 6}, null, new int[]{0, 1, 2, 3});
            Commands done = new Commands();
            view.draw(done);
            assertFalse(view.canCombine());
            assertFalse(done.texts.stream().anyMatch(t -> t.text.equals("refreshing")));
            view.showStatus("read failed");
            Commands failed = new Commands();
            view.draw(failed);
            assertEquals(1, failed.texts.size());
            assertEquals("read failed", failed.texts.get(0).text);
        });
    }

    private static RectF previewPlot(Commands c) {
        RectF plot = new RectF(Float.NaN, Float.NaN, Float.NaN, Float.NaN);
        for (Line l : c.lines) {
            if (l.color != 0xFF707070) continue;
            if (l.x == l.x2 && l.y2 > l.y) {
                plot.left = l.x;
                plot.top = l.y;
                plot.bottom = l.y2;
            } else if (l.y == l.y2 && l.x2 > l.x) {
                plot.right = l.x2;
                plot.bottom = l.y;
            }
        }
        assertFalse("Preview plot left axis is drawn", Float.isNaN(plot.left));
        assertFalse("Preview plot right edge is drawn", Float.isNaN(plot.right));
        assertFalse("Preview plot top edge is drawn", Float.isNaN(plot.top));
        assertFalse("Preview plot bottom axis is drawn", Float.isNaN(plot.bottom));
        assertTrue(plot.width() > 0 && plot.height() > 0);
        return plot;
    }

    private static RectF pathBounds(Path path) {
        RectF bounds = new RectF();
        path.computeBounds(bounds, true);
        assertTrue("Path has a non-empty contour", new PathMeasure(path, false).getLength() > 0);
        return bounds;
    }

    private static void assertRect(String what, RectF actual, float left, float top, float right, float bottom) {
        assertEquals(what + " left", left, actual.left, 0.05f);
        assertEquals(what + " top", top, actual.top, 0.05f);
        assertEquals(what + " right", right, actual.right, 0.05f);
        assertEquals(what + " bottom", bottom, actual.bottom, 0.05f);
    }

    private static void assertBars(String what, float[] points, RectF plot, double[] values, double scaleMax) {
        assertEquals(what + " point count", 4 * values.length, points.length);
        for (int i = 0; i < values.length; i++) {
            float x = plot.left + plot.width() * i / (values.length - 1f);
            float top = plot.bottom - plot.height() * (float) (values[i] / scaleMax);
            assertEquals(what + " channel " + i + " x", x, points[4 * i], 0.05f);
            assertEquals(what + " channel " + i + " top", top, points[4 * i + 1], 0.05f);
            assertEquals(what + " channel " + i + " x end", x, points[4 * i + 2], 0.05f);
            assertEquals(what + " channel " + i + " baseline", plot.bottom, points[4 * i + 3], 0.05f);
            assertTrue(what + " channel " + i + " is a non-empty segment", points[4 * i + 3] > points[4 * i + 1]);
        }
    }

    @Test public void updatingPreviewDrawsNonEmptyCurvesAndBarsAtPlotCoordinates() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramPreviewView view = new AtomSpectraSpectrogramPreviewView(app, null, 0);
            view.layout(0, 0, dp(500), dp(220));
            double[] background = {2, 8, 4, 6};
            double[] foreground = {4, 12, 8, 10};
            view.setScale(AtomSpectraSpectrogramView.SCALE_LIN);
            view.setStyle(false, false);
            view.setSpectra(background, foreground, null, new int[]{0, 1, 2, 3});
            view.showUpdating("refreshing");
            Commands curves = new Commands();
            view.draw(curves);
            assertTrue(containsText(curves, "refreshing"));
            assertEquals("Two curves, each with a fill and a stroke", 4, curves.paths);
            assertEquals(4, curves.pathsGeometry.size());
            RectF plot = previewPlot(curves);
            float topBackground = plot.bottom - plot.height() * 8f / 15f;
            float lowBackground = plot.bottom - plot.height() * 2f / 15f;
            float topForeground = plot.bottom - plot.height() * 12f / 15f;
            float lowForeground = plot.bottom - plot.height() * 4f / 15f;
            assertRect("Background fill", pathBounds(curves.pathsGeometry.get(0)),
                    plot.left, topBackground, plot.right, plot.bottom);
            assertRect("Background curve", pathBounds(curves.pathsGeometry.get(1)),
                    plot.left, topBackground, plot.right, lowBackground);
            assertRect("Foreground fill", pathBounds(curves.pathsGeometry.get(2)),
                    plot.left, topForeground, plot.right, plot.bottom);
            assertRect("Foreground curve", pathBounds(curves.pathsGeometry.get(3)),
                    plot.left, topForeground, plot.right, lowForeground);

            view.setStyle(false, true);
            view.showUpdating("refreshing");
            Commands bars = new Commands();
            view.draw(bars);
            assertTrue(containsText(bars, "refreshing"));
            assertEquals("Background and foreground bar batches", 2, bars.barPoints.size());
            assertBars("Background bars", bars.barPoints.get(0), plot, background, 15);
            assertBars("Foreground bars", bars.barPoints.get(1), plot, foreground, 15);
        });
    }

    @Test public void backgroundPreviewDrawsShorterBaselineWhenForegroundIsLongerAfterUpdating() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramPreviewView view = new AtomSpectraSpectrogramPreviewView(app, null, 0);
            view.layout(0, 0, dp(500), dp(220));
            double[] background = {2, 8};
            double[] foreground = {4, 12, 8, 10};
            view.setMode(SpectrogramComparison.Mode.BACKGROUND);
            view.setScale(AtomSpectraSpectrogramView.SCALE_LIN);
            view.setStyle(false, false);
            view.setSpectra(background, foreground, null, new int[]{0, 1, 2, 3});
            view.showUpdating("refreshing");
            Commands curves = new Commands();
            view.draw(curves);
            assertTrue(containsText(curves, "refreshing"));
            assertEquals("Only the baseline fill and stroke are drawn", 2, curves.paths);
            assertEquals(2, curves.pathsGeometry.size());
            RectF plot = previewPlot(curves);
            float lowBaseline = plot.bottom - plot.height() * 2f / 8f;
            assertRect("Baseline fill", pathBounds(curves.pathsGeometry.get(0)),
                    plot.left, plot.top, plot.right, plot.bottom);
            assertRect("Baseline curve", pathBounds(curves.pathsGeometry.get(1)),
                    plot.left, plot.top, plot.right, lowBaseline);
            assertTrue(containsText(curves, "8"));
            assertFalse("Longer foreground maximum is not rendered", containsText(curves, "12"));

            view.setStyle(false, true);
            view.showUpdating("refreshing");
            Commands bars = new Commands();
            view.draw(bars);
            assertTrue(containsText(bars, "refreshing"));
            assertEquals("Only the baseline produces a bar batch", 1, bars.barPoints.size());
            assertBars("Baseline bars", bars.barPoints.get(0), plot, background, 8);
        });
    }

    @Test public void nativeRowPitchAndGapUnitsMatchScreenDensityAndDuration() throws Exception {
        onMain(() -> {
            for (int[] spec : new int[][]{{120, 1}, {160, 2}, {213, 2}, {240, 2}, {320, 2}, {480, 3}, {640, 4}}) {
                android.content.res.Configuration config = new android.content.res.Configuration();
                config.densityDpi = spec[0];
                Context context = app.createConfigurationContext(config);
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(context, null, 0);
                assertEquals("density " + spec[0], spec[1], plot.linePixels());
                assertEquals(context.getString(R.string.spectrogram_gap_duration_seconds, 59),
                        plot.formatGapDuration(59999));
                assertEquals(context.getString(R.string.spectrogram_gap_duration_minutes, 1),
                        plot.formatGapDuration(60000));
                assertEquals(context.getString(R.string.spectrogram_gap_duration_minutes_seconds, 1, 1),
                        plot.formatGapDuration(61000));
                assertEquals(context.getString(R.string.spectrogram_gap_duration_hours, 1),
                        plot.formatGapDuration(3600000));
                assertEquals(context.getString(R.string.spectrogram_gap_duration_hours_minutes, 1, 1),
                        plot.formatGapDuration(3660000));
                assertEquals(context.getString(R.string.spectrogram_gap_duration_days, 1),
                        plot.formatGapDuration(86400000));
                assertEquals(context.getString(R.string.spectrogram_gap_duration_days_hours, 1, 1),
                        plot.formatGapDuration(90000000));
            }
        });
    }

    private static void drag(AtomSpectraSpectrogramView plot, float x, float from, float to) {
        long down = android.os.SystemClock.uptimeMillis();
        int i = 0;
        for (int action : new int[]{android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_MOVE,
                android.view.MotionEvent.ACTION_UP}) {
            android.view.MotionEvent event = android.view.MotionEvent.obtain(down, down + 30L * i++,
                    action, x, action == android.view.MotionEvent.ACTION_DOWN ? from : to, 0);
            try { assertTrue(plot.dispatchTouchEvent(event)); } finally { event.recycle(); }
        }
    }

    private static void collectLabels(android.view.View view, List<String> labels) {
        if (view instanceof android.widget.TextView)
            labels.add(((android.widget.TextView) view).getText().toString());
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) collectLabels(group.getChildAt(i), labels);
        }
    }

    private static List<String> describe(android.app.Activity activity, SpectrogramProbe probe) {
        SpectrogramSheet sheet = new SpectrogramSheet(activity, R.string.probe_cell);
        probe.describe(sheet);
        List<String> labels = new ArrayList<>();
        collectLabels(sheet.getWindow().getDecorView(), labels);
        return labels;
    }

    @Test public void russianPressureUnitFitsItsLaneOnNarrowTwoChartScreens() throws Exception {
        onMain(() -> {
            android.content.res.Configuration config =
                    new android.content.res.Configuration(app.getResources().getConfiguration());
            config.setLocale(new java.util.Locale("ru"));
            Context russian = app.createConfigurationContext(config);
            String unit = russian.getResources().getStringArray(R.array.side_units)[SpectrogramChartsView.PRESS];
            assertEquals("мм рт. ст.", unit);
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.addWindowSegment(Uri.EMPTY, 8, 0, "test");
            RowTelemetry pressure = RowTelemetry.decode(Collections.singletonMap(18, AswfRowMapper.number(1013)), true);
            data.addBin(1, new long[]{1, 2, 0}, 1, new double[0], 0, 1000, pressure,
                    Double.NaN, Double.NaN, false, 1, null, 0, 0, 0);
            SpectrogramUIViewState options = state();
            options.chartMask = (1 << SpectrogramChartsView.ALL) | (1 << SpectrogramChartsView.PRESS);
            for (int width : new int[]{dp(180), dp(240), dp(540)}) {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(russian);
                Commands commands = draw(plot, data, options, width, dp(360));
                float laneWidth = (plot.rates().width - dp(7)) / 2f;
                Text label = null;
                for (Text t : commands.texts) if (unit.equals(t.text)) label = t;
                assertNotNull("pressure unit at width " + width, label);
                assertEquals(width - laneWidth * .5f, label.x, 1);
                assertTrue(label.right > label.left);
                assertTrue("unit overlaps the adjacent lane", label.left >= width - laneWidth + dp(2) - 1);
                assertTrue("unit crosses the right edge", label.right <= width - dp(2) + 1);
            }
        });
    }

    @Test public void probeDoesNotInventEndTimeAndKeepsFractionalSecondsInDetails() {
        try (androidx.test.core.app.ActivityScenario<AtomSpectraSpectrogram> screen =
                     androidx.test.core.app.ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            screen.onActivity(a -> {
                AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
                data.addWindowSegment(Uri.EMPTY, 8, 0, "test");
                Calendar clock = Calendar.getInstance();
                clock.clear();
                clock.set(2026, Calendar.DECEMBER, 15, 13, 14, 15);
                long start = clock.getTimeInMillis();
                for (int end : new int[]{0, 1250, 2000, 3000}) {
                    data.addBin(1, new long[]{1, 0, 2}, 1, new double[0], end == 3000 ? start + 1250 : start,
                            end == 0 ? 0 : start + end, RowTelemetry.EMPTY, Double.NaN, Double.NaN,
                            false, 1, null, 0, 0, 0);
                }
                AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
                for (int i = 0; i < 4; i++) {
                    SpectrogramProbe probe = new SpectrogramProbe(a, page, page.atRow(i), 0, 1, 1,
                            SpectrogramProjection.ORIGINAL, 1, 3);
                    List<String> details = describe(a, probe);
                    assertTrue(details.contains(probe.rows));
                    if (i == 0) {
                        assertEquals(probe.rows, probe.stamp);
                        assertFalse(details.stream().anyMatch(t -> t.contains("13:14:15")));
                    } else if (i == 3) {
                        assertEquals("13:14:16–13:14:18", probe.stamp);
                        assertTrue(details.toString(), details.contains("15.12.2026 · 13:14:16.250–13:14:18.000"));
                    } else {
                        String stop = i == 1 ? "13:14:16" : "13:14:17";
                        assertEquals("13:14:15–" + stop, probe.stamp);
                        String range = i == 1 ? "13:14:15.000–13:14:16.250" : probe.stamp;
                        assertTrue(details.toString(), details.contains("15.12.2026 · " + range));
                    }
                }
            });
        }
    }

    @Test public void limitedMemoryModeLosesBothCachesUnderPressureAndRestoresItsOwnBudget() {
        android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String key = SpectrogramMemory.KEY;
        boolean present = prefs.contains(key);
        int original = prefs.getInt(key, 0);
        try {
            prefs.edit().putInt(key, 1).apply();
            SpectrogramMemory.reset();
            SpectrogramMemory.configure(app);
            assertEquals(1, SpectrogramMemory.profile());
            assertEquals(6 * SpectrogramMemory.MIB / 10240, SpectrogramMemory.levelRows());
            assertEquals(2 * SpectrogramMemory.MIB, SpectrogramMemory.cacheBytes());
            assertEquals(1024, SpectrogramMemory.window(2048, 4096, 8));
            SpectrogramMemory.trim();
            assertEquals(2, SpectrogramMemory.profile());
            assertEquals(0, SpectrogramMemory.levelRows());
            assertEquals(0, SpectrogramMemory.cacheBytes());
            assertTrue(SpectrogramMemory.window(2048, 4096, 8) <= 512);
            SpectrogramMemory.reset();
            assertEquals(1, SpectrogramMemory.profile());
            assertEquals(2 * SpectrogramMemory.MIB, SpectrogramMemory.cacheBytes());
            prefs.edit().putInt(key, Integer.MAX_VALUE).apply();
            SpectrogramMemory.configure(app);
            assertEquals(2, SpectrogramMemory.profile());
            assertEquals(0, SpectrogramMemory.cacheBytes());
        } finally {
            if (present) prefs.edit().putInt(key, original).apply();
            else prefs.edit().remove(key).apply();
            SpectrogramMemory.reset();
            SpectrogramMemory.configure(app);
        }
    }

    @Test public void probeDistinguishesMidnightUnknownTimeAndIsolatedMeasurements() {
        try (androidx.test.core.app.ActivityScenario<AtomSpectraSpectrogram> screen =
                     androidx.test.core.app.ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            screen.onActivity(a -> {
                SpectrogramUIViewState state = SpectrogramUIViewState.instance;
                boolean old = state.hideLast;
                try {
                    state.hideLast = true;
                    Calendar clock = Calendar.getInstance();
                    clock.clear();
                    clock.set(2026, Calendar.DECEMBER, 15, 0, 0, 0);
                    long midnight = clock.getTimeInMillis();
                    AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
                    data.addWindowSegment(Uri.EMPTY, 8, 0, "test");
                    int[] tags = {11, 13, 15, 16, 17, 19, 20, 14, 18, 12, 2};
                    for (int tag : tags) {
                        byte[] value = tag == 20 ? new byte[]{2} : tag == 14 ?
                                java.nio.ByteBuffer.allocate(8).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                                        .putLong(midnight * 10000).array() : AswfRowMapper.number(3);
                        RowTelemetry sample = RowTelemetry.decode(Collections.singletonMap(tag, value), true);
                        data.addBin(1, new long[]{1, 0, 2}, .5, new double[0], midnight - 250, midnight + 250,
                                sample, Double.NaN, Double.NaN, false, 1, null, 0, 0, 0);
                    }
                    data.addBin(1, new long[]{1, 0, 2}, 1, new double[]{0, 2}, 0, midnight,
                            RowTelemetry.EMPTY, Double.NaN, Double.NaN, false, 1, null, 0, 0, 0);
                    data.addBin(1, new long[]{1, 0, 2}, 1, new double[]{0, 2}, 0, 0,
                            RowTelemetry.EMPTY, Double.NaN, Double.NaN, false, 1, null, 0, 0, 0);
                    AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
                    int[] names = {R.string.spg_dose_error, R.string.spg_comp_error, R.string.spg_accuracy,
                            R.string.spg_alt, R.string.spg_speed, R.string.spg_speed_accuracy, R.string.spg_provider,
                            R.string.spg_fix, R.string.spg_pressure, R.string.probe_comp, R.string.probe_dose};
                    for (int i = 0; i < tags.length; i++) {
                        SpectrogramProbe probe = new SpectrogramProbe(a, page, page.atRow(i), 0, 1, 1,
                                SpectrogramProjection.PEAKS, .00001f, 0);
                        assertEquals(String.format(java.util.Locale.getDefault(),
                                "%02d.%02d %02d:%02d:%02d.%03d–%02d.%02d %02d:%02d:%02d.%03d",
                                14, 12, 23, 59, 59, 750, 15, 12, 0, 0, 0, 250), probe.stamp);
                        assertEquals(new java.text.DecimalFormat("0").format(0) + " " + a.getString(R.string.spg_channel), probe.band);
                        assertTrue(probe.rates, probe.rates.contains(new java.text.DecimalFormat("0.##E0").format(.00001f)));
                        assertTrue(probe.rates.contains(a.getString(R.string.probe_max)));
                        List<String> labels = describe(a, probe);
                        String prefix = a.getString(names[i]) + " · ";
                        assertTrue(labels.toString(), labels.stream().anyMatch(t -> t.startsWith(prefix)));
                        assertFalse(labels.toString(), labels.stream().anyMatch(t -> t.contains("NaN")));
                    }
                    SpectrogramProbe endOnly = new SpectrogramProbe(a, page, page.atRow(tags.length), 2, 1, 1,
                            SpectrogramProjection.ORIGINAL, Float.NaN, Double.POSITIVE_INFINITY);
                    assertEquals(endOnly.rows, endOnly.stamp);
                    assertEquals("—", endOnly.band);
                    assertTrue(endOnly.rates.contains("—"));
                    assertTrue(describe(a, endOnly).contains(java.text.DateFormat.getDateTimeInstance()
                            .format(new java.util.Date(midnight))));
                    state.hideLast = false;
                    SpectrogramProbe noClock = new SpectrogramProbe(a, page, page.atRow(tags.length + 1), 2, 1, 1,
                            SpectrogramProjection.ORIGINAL, 2, 3);
                    assertEquals(noClock.rows, noClock.stamp);
                    assertEquals(new java.text.DecimalFormat("0").format(4) + " " + a.getString(R.string.spg_kev), noClock.band);
                    assertFalse(describe(a, noClock).contains(""));
                } finally { state.hideLast = old; }
            });
        }
    }

    private static AtomSpectraSpectrogramData pausedRecording() {
        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
        for (int part = 0; part < 2; ++part) {
            data.addWindowSegment(Uri.EMPTY, 8, 0, "A");
            for (int i = 0; i < 80; ++i) {
                long t = 1700000000000L + (part * 200 + i) * 1000L;
                data.addBin(1, new long[]{2, 1}, 1, new double[]{0, 1}, t - 1000, t,
                        RowTelemetry.EMPTY, Double.NaN, Double.NaN, false, 1, null, 0, 0, 0);
            }
        }
        return data;
    }

    @Test public void liveGripIgnoresJitterInsideItsHitRadius() throws Exception {
        liveGripRebind(false);
    }

    @Test public void liveGripCannotCommitIntoAnotherRecording() throws Exception {
        liveGripRebind(true);
    }

    private void liveGripRebind(boolean switchRecording) throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramData data = pausedRecording();
            AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
            SpectrogramUIViewState s = state();
            s.onNewRecording("first");
            s.selectRegion(false);
            s.setSelection(page.atRow(15), page.atRow(50), page.atRow(110), page.atRow(145));
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            draw(plot, data, s, dp(450), dp(600));
            float x = dp(43) + dp(16), y = plot.probeY(112);
            long t = android.os.SystemClock.uptimeMillis();
            assertTrue(touch(plot, t, t, MotionEvent.ACTION_DOWN, x, y));
            if (switchRecording) {
                assertTrue(touch(plot, t, t+10, MotionEvent.ACTION_MOVE, x, plot.probeY(92)));
                assertEquals(92, plot.sliceFirst());
                data = pausedRecording();
                page = data.takeSnapshot();
                s.onNewRecording("second");
                s.selectRegion(false);
                s.setSelection(page.atRow(15), page.atRow(50), page.atRow(118), page.atRow(139));
                s.energyRequest = new SpectrogramUIViewState.EnergyRequest(0, 1, new double[]{0, 1});
                draw(plot, data, s, dp(450), dp(600));
                assertTrue(touch(plot, t, t+15, MotionEvent.ACTION_MOVE, x + dp(100), y));
                assertNotNull(s.energyRequest);
            }
            assertTrue(touch(plot, t, t+20, MotionEvent.ACTION_UP, x,
                    switchRecording ? plot.probeY(95) : y+1));
            assertEquals(switchRecording ? 118 : 110, page.globalRow(s.fgLeftBound));
            assertEquals(switchRecording ? 139 : 145, plot.sliceLast());
        });
    }

    @Test public void cancelledLiveGripRestoresBothSelectionsAndAllowsAnotherDrag() throws Exception {
        liveGripRelease(MotionEvent.ACTION_CANCEL);
    }

    @Test public void secondFingerAbortsLiveGripWithoutLeavingAPreview() throws Exception {
        liveGripRelease(MotionEvent.ACTION_POINTER_DOWN);
    }

    @Test public void liveGripUsesReleasePositionEvenWithoutMove() throws Exception {
        liveGripRelease(MotionEvent.ACTION_UP);
    }

    private void liveGripRelease(int action) throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramData data = pausedRecording();
            AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
            SpectrogramUIViewState s = state();
            s.backgroundVisible = true;
            s.selectRegion(true);
            s.selectRegion(false);
            s.setSelection(page.atRow(15), page.atRow(50), page.atRow(110), page.atRow(145));
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            int[] committed = {0};
            plot.setOnSpectrogramStateChangedListener(new AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener() {
                @Override public void onRowSelectionChanged() { committed[0]++; }
                @Override public void onVisibleChannelsChanged(int first, int last) {}
            });
            draw(plot, data, s, dp(450), dp(600));
            float x = plot.getWidth() - dp(28), y = plot.probeY(65);
            long t = android.os.SystemClock.uptimeMillis();
            assertTrue(touch(plot, t, t, MotionEvent.ACTION_DOWN, x, plot.probeY(50)));
            if (action != MotionEvent.ACTION_UP) {
                assertTrue(touch(plot, t, t+10, MotionEvent.ACTION_MOVE, x, y));
                assertEquals(65, plot.regionEdge(true, false));
            }
            if (action == MotionEvent.ACTION_POINTER_DOWN) {
                int second = 1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT;
                assertTrue(touchTwo(plot, t, t+20, action | second, x, y, x/2, y));
                assertTrue(touchTwo(plot, t, t+30, MotionEvent.ACTION_POINTER_UP | second, x, y, x/2, y));
                s.energyRequest = new SpectrogramUIViewState.EnergyRequest(0, 1, new double[]{0, 1});
                assertTrue(touch(plot, t, t+35, MotionEvent.ACTION_MOVE, x - dp(100), y));
                assertTrue(touch(plot, t, t+40, MotionEvent.ACTION_UP, x - dp(100), y));
                assertNotNull(s.energyRequest);
            } else {
                assertTrue(touch(plot, t, t+20, action, x, y));
            }
            int expected = action == MotionEvent.ACTION_UP ? 65 : 50;
            assertEquals(expected, plot.regionEdge(true, false));
            assertEquals(expected, page.globalRow(s.bgRightBound));
            assertEquals(15, page.globalRow(s.bgLeftBound));
            assertEquals(110, page.globalRow(s.fgLeftBound));
            assertEquals(145, page.globalRow(s.fgRightBound));
            int changes = action == MotionEvent.ACTION_UP ? 1 : 0;
            assertEquals(changes, committed[0]);
            drag(plot, x, plot.probeY(expected), plot.probeY(42));
            assertEquals(42, page.globalRow(s.bgRightBound));
            assertEquals(changes + 1, committed[0]);
        });
    }

    @Test public void adjacentProbeSkipsPauseBandsButStopsAtCalibrationChanges() throws Exception {
        onMain(() -> {
            for (boolean changed : new boolean[]{false, true}) {
                AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
                for (int part = 0; part < 2; part++) {
                    data.addWindowSegment(Uri.EMPTY, 8, 0, "sensor");
                    double slope = changed && part == 1 ? 2 : 1;
                    for (int i = 0; i < 10; i++) data.addDelta(new long[]{1, i + 2}, 1,
                            1700000000000L + (part * 60 + i) * 1000L, new double[]{0, slope}, RowTelemetry.EMPTY);
                }
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                SpectrogramUIViewState options = state();
                options.compactGaps = false;
                draw(plot, data, options, dp(440), dp(550));
                AtomSpectraSpectrogramData.Snapshot page = plot.getSnapshot();
                float before = plot.probeY(9), after = plot.probeY(10);
                assertTrue(before >= 0 && after > before + plot.linePixels());
                assertNull(plot.rowAt((before + after) / 2));
                assertEquals(8, page.globalRow(plot.adjacentRow(page.atRow(9), -1)));
                assertEquals(11, page.globalRow(plot.adjacentRow(page.atRow(10), 1)));
                assertEquals(changed ? -1 : 10, page.globalRow(plot.adjacentRow(page.atRow(9), 1)));
                assertEquals(changed ? -1 : 9, page.globalRow(plot.adjacentRow(page.atRow(10), -1)));
            }
        });
    }

    @Test public void armedSignalIgnoresAxisTapAndCommitsWithoutBandListener() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramData data = sliceArchive(120);
            AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            SpectrogramUIViewState s = state();
            s.backgroundVisible = true;
            s.selectRegion(true);
            s.setSelection(page.project(70), page.project(80), page.atRow(0), page.atRow(0));
            draw(plot, data, s, dp(450), dp(600));
            plot.armSlice(false);
            long now = android.os.SystemClock.uptimeMillis();
            float y = plot.probeY(18), x = dp(160);
            assertTrue(touch(plot, now, now, MotionEvent.ACTION_DOWN, 1, y));
            assertTrue(touch(plot, now, now + 5, MotionEvent.ACTION_UP, 1, y));
            assertTrue(plot.sliceArmed());
            assertFalse(plot.drawingSlice());
            assertFalse(s.fgSelected);
            assertTrue(touch(plot, now + 10, now + 10, MotionEvent.ACTION_DOWN, x, y));
            assertTrue(plot.drawingSlice());
            assertTrue(touch(plot, now + 10, now + 20, MotionEvent.ACTION_UP, x, plot.probeY(23)));
            assertFalse(plot.sliceArmed());
            assertTrue(s.fgSelected);
            assertEquals(18, page.globalRow(s.fgLeftBound));
            assertEquals(23, page.globalRow(s.fgRightBound));
            assertEquals(70, page.globalRow(s.bgLeftBound));
            assertEquals(80, page.globalRow(s.bgRightBound));
        });
    }

    @Test public void dividerDragStretchesExistingColumnsThenRebinsProbesOnRelease() throws Exception {
        android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String key = app.getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE ? "spg-split-wide" : "spg-split";
        boolean saved = prefs.contains(key);
        float fraction = prefs.getFloat(key, 1f / 3);
        prefs.edit().remove(key).commit();
        try {
            onMain(() -> {
                AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
                data.addWindowSegment(Uri.EMPTY, 8, 0, "sensor");
                long[] bins = new long[1024];
                for (int i = 0; i < bins.length; i++) bins[i] = i + 1;
                data.addDelta(bins, 1, 1700000000000L, new double[]{0, 1}, RowTelemetry.EMPTY);
                SpectrogramUIViewState options = state();
                options.fitChannels = true;
                options.chartMask = 1 << SpectrogramChartsView.BAND;
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                plot.layout(0, 0, 720, dp(360));
                plot.renderSpectrogram(data.takeSnapshot(), options, false);
                AtomSpectraSpectrogramView.SelectionBound row = plot.getSnapshot().atRow(0);
                SpectrogramRatePlot rates = plot.rates();
                float d = android.content.res.Resources.getSystem().getDisplayMetrics().density;
                int left = (int) (43 * d);
                int initial = plot.getWidth() - left - rates.width;
                float grip = plot.getWidth() - rates.width + 3.5f * d;
                long t = android.os.SystemClock.uptimeMillis();
                assertTrue(touch(plot, t, t, MotionEvent.ACTION_DOWN, grip, 100));
                assertTrue(rates.resizing());
                // Before the first frame there is no previous raster to reuse.
                assertEquals(1024 / initial - 1, plot.probeColumnAt(left + .25f, row));
                plot.draw(new Commands());
                assertTrue(touch(plot, t, t + 20, MotionEvent.ACTION_MOVE, grip - 125, 100));
                int narrowed = plot.getWidth() - left - rates.width;
                assertTrue(narrowed > 0 && narrowed < initial);
                plot.draw(new Commands());
                int pixel = 0;
                while (pixel < narrowed && (pixel + 1) * 1024 / narrowed ==
                        ((int) ((pixel + .25f) * initial / narrowed) + 1) * 1024 / initial) pixel++;
                assertTrue(pixel < narrowed);
                float x = left + pixel + .25f;
                int stretched = plot.probeColumnAt(x, row);
                int cachedPixel = (int) ((pixel + .25f) * initial / narrowed);
                assertEquals((cachedPixel + 1) * 1024 / initial - 1, stretched);
                assertTrue(touch(plot, t, t + 40, MotionEvent.ACTION_UP, grip - 125, 100));
                assertFalse(rates.resizing());
                plot.draw(new Commands());
                assertEquals((pixel + 1) * 1024 / narrowed - 1, plot.probeColumnAt(x, row));
                assertNotEquals(stretched, plot.probeColumnAt(x, row));
            });
        } finally {
            if (saved) prefs.edit().putFloat(key, fraction).commit(); else prefs.edit().remove(key).commit();
        }
    }

    @Test public void axisCornerAndEmptyChartAreaDoNotTriggerActionsOrInspectPhantomRows() throws Exception {
        onMain(() -> {
            int width = dp(480), height = dp(320);
            SpectrogramUIViewState options = state();
            options.chartMask = 1 << SpectrogramChartsView.ALL;
            options.bgSelected = true;
            options.fgSelected = false;
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            int[] axes = new int[2];
            plot.setOnSpectrogramStateChangedListener(new AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener() {
                @Override public void onVisibleChannelsChanged(int first, int last) {}
                @Override public void onRowSelectionChanged() { fail("unexpected interval change"); }
                @Override public void onTimeAxisTap(float x, float y) { axes[0]++; }
                @Override public void onEnergyAxisTap() { axes[1]++; }
            });
            draw(plot, sliceArchive(15), options, width, height);
            long t = android.os.SystemClock.uptimeMillis();
            float x = width - dp(14);
            assertTrue(plot.rates().contains(x, height / 2f));
            assertNull(plot.rowAt(height / 2f));
            for (float[] p : new float[][]{{dp(1), height - 1}, {x, height / 2f}}) {
                assertTrue(touch(plot, t, t, MotionEvent.ACTION_DOWN, p[0], p[1]));
                assertTrue(touch(plot, t, t+10, MotionEvent.ACTION_UP, p[0], p[1]));
                t += 50;
                assertArrayEquals(new int[]{0, 0}, axes);
                assertTrue(plot.rates().matches(-1, -1));
            }
            float y = plot.probeY(7);
            assertTrue(y > 0);
            for (float[] p : new float[][]{{dp(2), y}, {width / 2f, height - 1}, {x, y}}) {
                assertTrue(touch(plot, t, t, MotionEvent.ACTION_DOWN, p[0], p[1]));
                assertTrue(touch(plot, t, t+10, MotionEvent.ACTION_UP, p[0], p[1]));
                t += 50;
            }
            assertArrayEquals(new int[]{1, 1}, axes);
            assertTrue(options.bgSelected);
            assertFalse(options.fgSelected);
            assertTrue(plot.rates().matches(7, -1));
        });
    }

    @Test public void heldDifferenceRejectsRateTapsAndYieldsToExplicitViewportUpdates() throws Exception {
        onMain(() -> {
            SpectrogramUIViewState ui = SpectrogramUIViewState.instance;
            SpectrogramProjection old = ui.projection;
            boolean hidden = ui.hideLast;
            try {
                SpectrogramRangeExporter.Sum background = new SpectrogramRangeExporter.Sum();
                background.add(new long[]{10, 2, 1, 1, 0, 0, 0, 0}, 1000000, 1000, new double[]{0, 1}, "A");
                SpectrogramProjection difference = new SpectrogramProjection(1, background, 0, 0);
                for (int mode = 0; mode < 4; mode++) {
                    int width = dp(480), height = dp(240);
                    SpectrogramUIViewState options = state();
                    options.chartMask = 1 << SpectrogramChartsView.ALL;
                    options.hideLast = ui.hideLast = false;
                    options.projection = ui.projection = difference;
                    options.wantDifference = true;
                    AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                    listenToState(plot);
                    AtomSpectraSpectrogramData data = sliceArchive(600);
                    draw(plot, data, options, width, height);
                    AtomSpectraSpectrogramData.Snapshot page = plot.getSnapshot();
                    options.projection = ui.projection = SpectrogramProjection.ORIGINAL;
                    assertTrue(plot.holdingDifference());
                    plot.renderSpectrogram(page, options, false);
                    assertTrue(plot.holdingDifference());
                    long t = android.os.SystemClock.uptimeMillis();
                    float x = width - dp(14), y = plot.probeY(8);
                    assertNotNull(plot.rowAt(y));
                    assertTrue(touch(plot, t, t, MotionEvent.ACTION_DOWN, x, y));
                    assertTrue(touch(plot, t, t+15, MotionEvent.ACTION_UP, x, y));
                    assertTrue(plot.rates().matches(-1, -1));
                    if (mode == 0) options.hideLast = ui.hideLast = true;
                    plot.renderSpectrogram(page, options, mode == 3, mode == 1 ? page.atRow(350) : null, 0,
                            mode == 2 ? new AtomSpectraSpectrogramView.TimeAnchor(350, .5f, .5f) : null);
                    assertFalse("stale signed frame, mode " + mode, plot.holdingDifference());
                    assertSame(page, plot.getSnapshot());
                    if (mode == 3) assertEquals(599, page.globalRow(plot.getVisibleEndRow()));
                    if (mode == 1 || mode == 2) {
                        assertTrue(page.globalRow(plot.getVisibleStartRow()) <= 350);
                        assertTrue(page.globalRow(plot.getVisibleEndRow()) >= 350);
                    }
                }
            } finally {
                ui.projection = old;
                ui.hideLast = hidden;
            }
        });
    }

    @Test public void twoFingerReleaseDuringPagePreviewDoesNotSwallowTheNextAxisTap() throws Exception {
        onMain(() -> {
            SpectrogramUIViewState options = state();
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            int[] axes = {0};
            plot.setOnSpectrogramStateChangedListener(new AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener() {
                @Override public void onVisibleChannelsChanged(int first, int last) {}
                @Override public void onRowSelectionChanged() { fail("unexpected interval change"); }
                @Override public void onTimeAxisTap(float x, float y) { axes[0]++; }
                @Override public void onTimePinch(int group, long center, boolean overview,
                        AtomSpectraSpectrogramView.TimeAnchor point) { fail("stale pinch committed"); }
            });
            draw(plot, sliceArchive(1200), options, dp(360), dp(320));
            long t = android.os.SystemClock.uptimeMillis();
            float x = dp(160), y = dp(75), secondY = dp(190);
            int second = 1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT;
            assertTrue(touch(plot, t, t, MotionEvent.ACTION_DOWN, x, y));
            assertTrue(touchTwo(plot, t, t+10, MotionEvent.ACTION_POINTER_DOWN | second, x, y, x, secondY));
            int pitch = plot.linePixels();
            plot.previewZoom(2, plot.getSnapshot().atRow(500), false);
            assertTrue(plot.linePixels() < pitch);
            assertTrue(touchTwo(plot, t, t+20, MotionEvent.ACTION_POINTER_UP | second, x, y, x, secondY));
            plot.clearZoomPreview();
            assertEquals(pitch, plot.linePixels());
            assertTrue(touch(plot, t, t+30, MotionEvent.ACTION_MOVE, x, y+1));
            assertTrue(touch(plot, t, t+40, MotionEvent.ACTION_UP, x, y+1));
            assertEquals(0, axes[0]);
            assertTrue(touch(plot, t+60, t+60, MotionEvent.ACTION_DOWN, dp(2), y));
            assertTrue(touch(plot, t+60, t+80, MotionEvent.ACTION_UP, dp(2), y));
            assertEquals("a fresh tap must reach the time axis", 1, axes[0]);
        });
    }

    @Test public void pinchAboveAPartialPageDoesNotFabricateAFirstRowAnchor() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramData raw = new AtomSpectraSpectrogramData();
            raw.addWindowSegment(Uri.EMPTY, 8, 0, "A");
            for (int i = 0; i < 80; i++) raw.addDelta(new long[]{1, i + 1}, 1, 1700000000000L + i * 1000L,
                    new double[]{0, 1}, RowTelemetry.EMPTY);
            SpectrogramArchive source = new SpectrogramArchive();
            source.append(new SpectrogramArchive.Part(new java.io.File(app.getCacheDir(), source.id), "A", 2, 3000));
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.replace(raw, source, 500);
            SpectrogramUIViewState options = state();
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            int[] calls = {0};
            plot.setOnSpectrogramStateChangedListener(new AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener() {
                @Override public void onVisibleChannelsChanged(int first, int last) {}
                @Override public void onRowSelectionChanged() { fail("unexpected selection change"); }
                @Override public void onTimePinch(int group, long center, boolean overview,
                        AtomSpectraSpectrogramView.TimeAnchor point) {
                    ++calls[0];
                    assertNull(point);
                    assertEquals(2, group);
                    assertTrue(center > 500 && center < source.total);
                }
            });
            draw(plot, data, options, dp(360), dp(320));
            assertEquals(500, plot.getSnapshot().globalRow(plot.getVisibleStartRow()));
            long t = android.os.SystemClock.uptimeMillis();
            float x = dp(160), y = dp(20), top = -dp(100), end = -dp(26);
            int second = 1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT;
            assertTrue(touch(plot, t, t, MotionEvent.ACTION_DOWN, x, y));
            assertTrue(touch(plot, t, t+10, MotionEvent.ACTION_MOVE, x, top));
            assertTrue(touchTwo(plot, t, t+20, MotionEvent.ACTION_POINTER_DOWN | second, x, top, x, y));
            assertTrue(touchTwo(plot, t, t+30, MotionEvent.ACTION_MOVE, x, end, x, y));
            assertTrue(touchTwo(plot, t, t+40, MotionEvent.ACTION_POINTER_UP | second, x, end, x, y));
            assertTrue(touch(plot, t, t+50, MotionEvent.ACTION_UP, x, end));
            assertEquals(1, calls[0]);
        });
    }

    @Test public void delayedLongPressCannotBeginASliceOverAPreviewOrLostPage() throws Exception {
        onMain(() -> {
            class Plot extends AtomSpectraSpectrogramView {
                Runnable hold;
                Plot() { super(app); }
                @Override public boolean postDelayed(Runnable action, long delay) {
                    if (delay != 350) return super.postDelayed(action, delay);
                    hold = action;
                    return true;
                }
            }
            AtomSpectraSpectrogramData data = sliceArchive(600);
            for (int mode = 0; mode < 3; mode++) {
                Plot plot = new Plot();
                SpectrogramUIViewState options = state();
                draw(plot, data, options, dp(360), dp(190));
                long t = android.os.SystemClock.uptimeMillis();
                float x = dp(160), y = dp(60);
                assertNotNull(plot.rowAt(y));
                assertTrue(touch(plot, t, t, MotionEvent.ACTION_DOWN, x, y));
                assertNotNull(plot.hold);
                if (mode == 0) draw(plot, pausedRecording(), options, dp(360), dp(190));
                if (mode == 1) {
                    plot.previewZoom(2, plot.getSnapshot().atRow(300), false);
                    assertNull(plot.rowAt(y));
                }
                if (mode == 2) plot.layout(0, 0, dp(360), 0);
                plot.hold.run();
                assertFalse(plot.drawingSlice());
                assertFalse(options.fgSelected || options.bgSelected);
                plot.clearZoomPreview();
                touch(plot, t, t+400, MotionEvent.ACTION_CANCEL, x, y);
            }
        });
    }

    @Test public void selectionResetDuringDragDoesNotExposeAStaleGripBeforeRepaint() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramData data = pausedRecording();
            AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            SpectrogramUIViewState options = state();
            options.selectRegion(false);
            options.setSelection(page.atRow(0), page.atRow(0), page.atRow(30), page.atRow(50));
            listenToState(plot);
            draw(plot, data, options, dp(450), dp(600));
            float x = dp(43) + dp(16), y = plot.probeY(30);
            long t = android.os.SystemClock.uptimeMillis();
            MotionEvent down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0);
            try {
                assertTrue(plot.sliceTarget(down));
                assertTrue(plot.dispatchTouchEvent(down));
                options.clearSelection();
                assertTrue(touch(plot, t, t+15, MotionEvent.ACTION_CANCEL, x, y));
                options.setSelection(page.atRow(0), page.atRow(0), page.atRow(30), page.atRow(50));
                options.selectRegion(false);
                assertFalse(plot.sliceTarget(down));
                plot.renderSpectrogram(page, options, false);
                assertTrue(plot.sliceTarget(down));
                assertEquals(30, plot.regionEdge(false, true));
                assertEquals(50, plot.regionEdge(false, false));
            } finally { down.recycle(); }
        });
    }

    @Test public void previewInterruptedSpreadRestoresRenderedPitchBeforeAnyFurtherTouch() throws Exception {
        onMain(() -> {
            SpectrogramUIViewState options = state();
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            listenToState(plot);
            Commands initial = draw(plot, sliceArchive(1200), options, dp(360), dp(320));
            assertFalse(initial.bitmapDraws.isEmpty());
            Commands.BitmapDraw nativeRows = initial.bitmapDraws.get(0);
            long t = android.os.SystemClock.uptimeMillis();
            float x = dp(160), y = dp(75), secondY = dp(190), spreadY = dp(278);
            int second = 1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT;
            assertTrue(touch(plot, t, t, MotionEvent.ACTION_DOWN, x, y));
            assertTrue(touchTwo(plot, t, t+10, MotionEvent.ACTION_POINTER_DOWN | second, x, y, x, secondY));
            assertTrue(touchTwo(plot, t, t+20, MotionEvent.ACTION_MOVE, x, y, x, spreadY));
            Commands zoom = new Commands();
            plot.draw(zoom);
            Commands.BitmapDraw enlarged = zoom.bitmapDraws.get(0);
            assertTrue(enlarged.dst.height() * nativeRows.src.height()
                    > nativeRows.dst.height() * enlarged.src.height());
            int pitch = plot.linePixels();
            plot.previewZoom(2, plot.getSnapshot().atRow(500), false);
            assertTrue(plot.linePixels() < pitch);
            assertTrue(touchTwo(plot, t, t+30, MotionEvent.ACTION_POINTER_UP | second, x, y, x, spreadY));
            plot.clearZoomPreview();
            assertTrue(touch(plot, t, t+40, MotionEvent.ACTION_UP, x, y));
            Commands after = new Commands();
            plot.draw(after);
            assertEquals(nativeRows.src, after.bitmapDraws.get(0).src);
            assertEquals(nativeRows.dst, after.bitmapDraws.get(0).dst);
            assertEquals(1, options.sbin);
        });
    }

    @Test public void newDownRecoversAfterAnUnfinishedTwoFingerGestureAtUnitScale() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            int[] axes = {0};
            plot.setOnSpectrogramStateChangedListener(new AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener() {
                @Override public void onVisibleChannelsChanged(int first, int last) {}
                @Override public void onRowSelectionChanged() { fail("unexpected interval change"); }
                @Override public void onTimeAxisTap(float x, float y) { axes[0]++; }
            });
            draw(plot, sliceArchive(1200), state(), dp(360), dp(320));
            long t = android.os.SystemClock.uptimeMillis();
            float x = dp(160), y = dp(75);
            assertTrue(touch(plot, t, t, MotionEvent.ACTION_DOWN, x, y));
            assertTrue(touchTwo(plot, t, t+10, MotionEvent.ACTION_POINTER_DOWN | 256, x, y, x, dp(190)));
            // A navigation request can consume the remainder of the old event stream.
            assertTrue(touch(plot, t+500, t+500, MotionEvent.ACTION_DOWN, dp(2), y));
            assertTrue(touch(plot, t+500, t+510, MotionEvent.ACTION_UP, dp(2), y));
            assertEquals(1, axes[0]);
        });
    }

    @Test public void lowerAxisDoesNotStartAnArmedSliceOrDragItsHandle() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            SpectrogramUIViewState options = state();
            draw(plot, sliceArchive(120), options, dp(360), dp(240));
            plot.armSlice(false);
            assertTrue(plot.sliceArmed());
            int x = plot.getWidth() / 2, y = plot.getHeight() - dp(2);
            assertFalse(plot.isTouchInContentArea(x, y));
            long t = android.os.SystemClock.uptimeMillis();
            assertTrue(touch(plot, t, t, MotionEvent.ACTION_DOWN, x, y));
            assertTrue(plot.sliceArmed());
            assertFalse(plot.drawingSlice());
            assertTrue(touch(plot, t, t + 10, MotionEvent.ACTION_UP, x, y));
            assertFalse(options.fgSelected);
            assertTrue(plot.sliceArmed());
            assertTrue(touch(plot, t + 30, t + 30, MotionEvent.ACTION_DOWN, x, dp(80)));
            assertTrue(plot.drawingSlice());
            assertFalse(plot.sliceArmed());
            assertTrue(touch(plot, t + 30, t + 40, MotionEvent.ACTION_CANCEL, x, dp(80)));
            assertFalse(plot.drawingSlice());
            assertFalse(options.fgSelected);
        });
    }

    @Test public void bottomRequestClearsAnchoredMarginOnFileAndLocalPages() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramData local = new AtomSpectraSpectrogramData();
            local.addSegment(null, Uri.EMPTY, "local");
            for (int i = 0; i < 500; ++i)
                local.addDelta(new long[]{1, 2, 3}, 1, (i + 1L) * 1000, new double[]{0, 1}, RowTelemetry.EMPTY);
            for (AtomSpectraSpectrogramData data : new AtomSpectraSpectrogramData[]{sliceArchive(500), local}) {
                AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
                assertEquals(data == local, page.source == null);
                SpectrogramUIViewState s = state();
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                plot.layout(0, 0, dp(360), dp(220));
                plot.renderSpectrogram(page, s, false, null, 0,
                        new AtomSpectraSpectrogramView.TimeAnchor(0, 0, .5f));
                assertTrue(s.pinchOffset < 0);
                assertEquals(0, page.globalRow(plot.getVisibleStartRow()));
                plot.renderSpectrogram(page, s, true);
                assertEquals(0, s.pinchOffset);
                assertEquals(499, page.globalRow(plot.getVisibleEndRow()));
                assertTrue(page.globalRow(plot.getVisibleStartRow()) > 0);
            }
        });
    }

    @Test public void secondViewerContractsTheIntervalSetByTheFirstAtNativePitch() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramData.Snapshot page = sliceArchive(1200).takeSnapshot();
            SpectrogramUIViewState shared = state();
            AtomSpectraSpectrogramView first = new AtomSpectraSpectrogramView(app);
            AtomSpectraSpectrogramView second = new AtomSpectraSpectrogramView(app);
            for (AtomSpectraSpectrogramView plot : new AtomSpectraSpectrogramView[]{first, second}) {
                listenToState(plot);
                plot.layout(0, 0, dp(360), dp(360));
                plot.renderSpectrogram(page, shared, false);
                plot.centerOn(page.atRow(500));
            }
            int nativePitch = second.linePixels();
            SpectrogramZoomTest.startPinch(first, false, true, .12f, .24f, .4f, .4f, () -> {}).run();
            int stretched = shared.intervalLines;
            assertEquals(1, shared.intervalBin);
            assertTrue(stretched > 1 && stretched < second.linesPerScreen());
            assertTrue(first.linePixels() > nativePitch);
            assertEquals(nativePitch, second.linePixels());
            float y = .4f * second.getHeight();
            long pivot = page.globalRow(second.rowAt(y));
            SpectrogramZoomTest.startPinch(second, false, false, .18f, .24f, .4f, .4f, () -> {}).run();
            float factor = (.36f * second.getHeight() + dp(28)) / (.48f * second.getHeight() + dp(28));
            assertEquals(Math.round(stretched / factor), shared.intervalLines);
            assertEquals(1, shared.sbin);
            assertEquals(1, shared.intervalBin);
            assertEquals(pivot, page.globalRow(second.rowAt(y)));
            assertSame(page, second.getSnapshot());
        });
    }


    @Test public void smallSpreadOnManualPairsKeepsPitchAndAnchoredGroup() throws Exception {
        onMain(() -> {
            SpectrogramUIViewState options = state();
            options.intervalBin = options.sbin = 2;
            options.intervalLines = 12;
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            plot.setOnSpectrogramStateChangedListener(new AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener() {
                @Override public void onVisibleChannelsChanged(int first, int last) {}
                @Override public void onRowSelectionChanged() { fail("unexpected selection change"); }
                @Override public void onTimePinch(int group, long center, boolean overview,
                        AtomSpectraSpectrogramView.TimeAnchor point) { fail("unnecessary page reload"); }
            });
            draw(plot, sliceArchive(240), options, dp(360), dp(360));
            plot.centerOn(plot.getSnapshot().atRow(120));
            int pitch = plot.linePixels();
            float y = .4f * plot.getHeight();
            long pivot = plot.getSnapshot().globalRow(plot.rowAt(y));
            assertTrue(pivot > 0);
            Runnable finish = SpectrogramZoomTest.startPinch(plot, false, true, .18f, .21f, .4f, .4f, () -> {});
            AtomSpectraSpectrogramData.Snapshot page = plot.getSnapshot();
            plot.renderSpectrogram(page, options, false);
            finish.run();
            assertEquals(2, options.sbin);
            assertEquals(12, options.intervalLines);
            assertEquals(pitch, plot.linePixels());
            assertEquals(pivot, plot.getSnapshot().globalRow(plot.rowAt(y)));
        });
    }

    @Test public void timeAxisPinchBelowPartialPageUsesLoadedCenterWithoutInventingAnAnchor() throws Exception {
        onMain(() -> {
            for (boolean live : new boolean[]{false, true}) {
                SpectrogramArchive source = new SpectrogramArchive();
                source.live = live;
                source.append(new SpectrogramArchive.Part(new java.io.File(app.getCacheDir(), source.id), "A", 2, 3000));
                AtomSpectraSpectrogramData raw = new AtomSpectraSpectrogramData();
                raw.addWindowSegment(Uri.EMPTY, 8, 0, "A");
                for (int i = 0; i < 20; i++) raw.addDelta(new long[]{1, i + 1}, 1,
                        1700000000000L + i * 1000L, new double[]{0, 1}, RowTelemetry.EMPTY);
                AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
                data.replace(raw, source, 0);
                SpectrogramUIViewState options = state();
                options.intervalBin = options.sbin = 2;
                options.intervalLines = 10;
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                int[] changes = {0};
                plot.setOnSpectrogramStateChangedListener(new AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener() {
                    @Override public void onVisibleChannelsChanged(int first, int last) {}
                    @Override public void onRowSelectionChanged() { fail("unexpected selection change"); }
                    @Override public void onTimePinch(int group, long center, boolean overview,
                            AtomSpectraSpectrogramView.TimeAnchor point) {
                        ++changes[0];
                        assertEquals(1, group);
                        assertNull(point);
                        assertFalse(overview);
                        assertTrue("unloaded center " + center, center >= 0 && center < 20);
                    }
                });
                int height = dp(320);
                draw(plot, data, options, dp(360), height);
                assertEquals(!live, plot.fileGestures());
                assertEquals(19, plot.getSnapshot().globalRow(plot.getVisibleEndRow()));
                long t = android.os.SystemClock.uptimeMillis();
                float x = dp(4), y = height - dp(22), edge = height - dp(2), end = height - dp(70);
                int second = 1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT;
                assertTrue(touch(plot, t, t, MotionEvent.ACTION_DOWN, x, y));
                assertTrue(touchTwo(plot, t, t+10, MotionEvent.ACTION_POINTER_DOWN | second, x, y, x, edge));
                assertTrue(touchTwo(plot, t, t+20, MotionEvent.ACTION_MOVE, x, end, x, edge));
                assertTrue(touchTwo(plot, t, t+30, MotionEvent.ACTION_POINTER_UP | second, x, end, x, edge));
                assertTrue(touch(plot, t, t+40, MotionEvent.ACTION_UP, x, end));
                assertEquals(1, changes[0]);
                assertEquals(20, plot.getSnapshot().rowCount());
            }
        });
    }

    @Test public void slightHorizontalExpansionOfFullyVisibleManualGroupsKeepsEveryChannel() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            plot.layout(0, 0, 800, 900);
            int visible = plot.channelBinsOnScreen();
            int channels = visible * 3 / 2;
            assertTrue(channels > visible && channels <= AtomSpectraSpectrogramData.CHANNEL_COUNT);
            long[] counts = new long[channels];
            counts[0] = 4;
            counts[channels - 1] = 8;
            AtomSpectraSpectrogramData raw = new AtomSpectraSpectrogramData();
            raw.addWindowSegment(Uri.EMPTY, 8, 0, "sensor");
            raw.addDelta(counts, 1, 1700000000000L, new double[]{0, 1}, RowTelemetry.EMPTY);
            SpectrogramArchive source = new SpectrogramArchive();
            source.append(new SpectrogramArchive.Part(new java.io.File(app.getCacheDir(), "coarse"), "sensor", channels, 1));
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.replace(raw, source, 0);
            SpectrogramUIViewState options = state();
            options.fitChannels = false;
            options.cbinPortrait = options.cbinLandscape = 2;
            plot.setOnSpectrogramStateChangedListener(new AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener() {
                @Override public void onRowSelectionChanged() { fail("unexpected interval change"); }
                @Override public void onVisibleChannelsChanged(int first, int last) {}
                @Override public void onChannelPinch(int group, int offset,
                        SpectrogramUIViewState.EnergyRequest request) { fail("redundant channel request"); }
            });
            draw(plot, data, options, 800, 900);
            assertEquals(visible, plot.channelBinsOnScreen());
            assertEquals(0, plot.getVisibleStartChannel());
            assertEquals(channels - 1, plot.getVisibleEndChannel());
            try {
                SpectrogramZoomTest.startPinch(plot, true, true, .22f, .26f, .35f, .35f,
                        () -> assertEquals(0, plot.getVisibleStartChannel())).run();
                assertEquals(channels - 1, plot.getVisibleEndChannel());
                assertEquals(2, options.getCbin(app.getResources().getConfiguration().orientation));
                assertFalse(options.fitChannels);
            } finally { plot.endPinch(); }
        });
    }

    @Test public void contractionOfGroupedRowsKeepsManualPitchAcrossAPauseUntilNativeSpacing() throws Exception {
        onMain(() -> {
            for (boolean nativePitch : new boolean[]{false, true}) {
                SpectrogramArchive source = new SpectrogramArchive();
                AtomSpectraSpectrogramData raw = new AtomSpectraSpectrogramData();
                for (int part = 0; part < 2; part++) {
                    source.append(new SpectrogramArchive.Part(new java.io.File(app.getCacheDir(), "part-" + part), "sensor", 2, 600));
                    raw.addWindowSegment(Uri.EMPTY, 8, 0, "sensor");
                    for (int i = 0; i < 600; i++) raw.addDelta(new long[]{1, i + 1}, 1,
                            1700000000000L + (i + part * 900) * 1000L, new double[]{0, 1}, RowTelemetry.EMPTY);
                }
                AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
                data.replace(raw, source, 0);
                SpectrogramUIViewState options = state();
                options.compactGaps = false;
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                plot.layout(0, 0, 900, 900);
                options.sbin = options.intervalBin = 2;
                options.intervalLines = nativePitch ? plot.linesPerScreen() : 30;
                plot.setOnSpectrogramStateChangedListener(new AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener() {
                    @Override public void onRowSelectionChanged() { fail("unexpected selection change"); }
                    @Override public void onVisibleChannelsChanged(int first, int last) {}
                    @Override public void onTimePinch(int group, long center, boolean overview,
                            AtomSpectraSpectrogramView.TimeAnchor anchor) { fail("group size must remain two"); }
                });
                draw(plot, data, options, 900, 900);
                int pitch = plot.linePixels();
                plot.centerOn(plot.getSnapshot().atRow(599));
                int before = options.intervalLines;
                float pad = (int) (28 * android.content.res.Resources.getSystem().getDisplayMetrics().density);
                float factor = (2 * .18f * 900 + pad) / (2 * .22f * 900 + pad);
                SpectrogramZoomTest.startPinch(plot, false, false, .18f, .22f, .45f, .45f, () -> {}).run();
                assertEquals(2, options.sbin);
                assertEquals(nativePitch ? 0 : Math.round(before / factor), options.intervalLines);
                if (!nativePitch) assertTrue(plot.linePixels() < pitch);
                assertTrue(plot.probeY(599) >= 0);
                assertTrue(plot.probeY(600) > plot.probeY(599));
            }
        });
    }

    @Test public void initialDrawAndEmptyRecordingExposeStatusWithoutSelectableRows() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            plot.layout(0, 0, dp(360), dp(280));
            plot.setRecordingState(true, 10, false);
            Commands first = new Commands();
            plot.draw(first);
            assertTrue(first.clears.contains(Color.BLACK));
            assertTrue(containsText(first, app.getString(R.string.spectrogram_delta_interval, 10)));
            assertEquals(1, first.circles);
            MotionEvent before = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, dp(170), dp(40), 0);
            try {
                assertFalse(plot.sliceTarget(before));
                assertFalse(plot.drawingSlice());
            } finally { before.recycle(); }
            assertNull(plot.getSnapshot());
            assertFalse(plot.fileGestures());
            assertNull(plot.rowAt(dp(20)));
            assertEquals(-1f, plot.probeY(0), 0);
            plot.setRecordingState(false, 10, true);
            Commands failed = draw(plot, new AtomSpectraSpectrogramData(), state(), dp(360), dp(280));
            assertTrue(containsText(failed, app.getString(R.string.delta_failed_short)));
            assertEquals(0, failed.circles);
            assertNull(plot.rowAt(dp(20)));
            assertEquals(-1f, plot.probeY(0), 0);
        });
    }

    @Test public void hiddenBackgroundAndOffscreenSignalDoNotPaintFalseIntervalLines() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramData data = pausedRecording();
            AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            SpectrogramUIViewState s = state();
            s.backgroundVisible = false;
            s.selectRegion(true);
            s.selectRegion(false);
            s.setSelection(page.atRow(25), page.atRow(31), page.atRow(0), page.atRow(159));
            int width = dp(450), height = dp(100);
            draw(plot, data, s, width, height);
            plot.centerOn(page.atRow(35));
            Commands middle = new Commands();
            plot.draw(middle);
            assertTrue(page.globalRow(plot.getVisibleStartRow()) > 0);
            assertTrue(page.globalRow(plot.getVisibleEndRow()) < 159);
            assertTrue(plot.probeY(25) >= 0);
            assertFalse(middle.lines.stream().anyMatch(l -> l.color == 0xffffcc66 || l.color == 0xff70baff));
            long t = android.os.SystemClock.uptimeMillis();
            float x = dp(43) + dp(28), y = plot.probeY(25);
            assertTrue(touch(plot, t, t, MotionEvent.ACTION_DOWN, x, y));
            assertTrue(touch(plot, t, t + 10, MotionEvent.ACTION_MOVE, x, y + dp(20)));
            assertTrue(touch(plot, t, t + 20, MotionEvent.ACTION_CANCEL, x, y));
            assertEquals(25, page.globalRow(s.bgLeftBound));
            assertEquals(31, page.globalRow(s.bgRightBound));
            s.backgroundVisible = true;
            plot.renderSpectrogram(page, s, false);
            plot.centerOn(page.atRow(35));
            Commands both = new Commands();
            plot.draw(both);
            assertEquals(2, both.lines.stream().filter(l -> l.color == 0xff70baff).count());
            assertFalse(both.lines.stream().anyMatch(l -> l.color == 0xffffcc66));
        });
    }

    @Test public void emptyPageDuringHandleDragInvalidatesThePendingCommit() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramData data = pausedRecording();
            AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            SpectrogramUIViewState s = state();
            s.selectRegion(false);
            s.setSelection(page.atRow(0), page.atRow(0), page.atRow(30), page.atRow(50));
            plot.setOnSpectrogramStateChangedListener(new AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener() {
                @Override public void onRowSelectionChanged() { fail("late drag committed"); }
                @Override public void onVisibleChannelsChanged(int first, int last) {}
            });
            draw(plot, data, s, dp(450), dp(600));
            float x = dp(43) + dp(16), y = plot.probeY(30), target = plot.probeY(44);
            long t = android.os.SystemClock.uptimeMillis();
            assertTrue(touch(plot, t, t, MotionEvent.ACTION_DOWN, x, y));
            assertTrue(touch(plot, t, t + 5, MotionEvent.ACTION_MOVE, x, y));
            assertEquals(30, plot.regionEdge(false, true));
            assertTrue(touch(plot, t, t + 10, MotionEvent.ACTION_MOVE, x, target));
            assertEquals(44, plot.regionEdge(false, true));
            assertTrue(touch(plot, t, t + 11, MotionEvent.ACTION_MOVE, x, y));
            assertEquals(30, plot.regionEdge(false, true));
            assertTrue(touch(plot, t, t + 12, MotionEvent.ACTION_MOVE, x, target));
            assertEquals(44, plot.regionEdge(false, true));
            s.onNewRecording("cleared");
            draw(plot, new AtomSpectraSpectrogramData(), s, dp(450), dp(600));
            assertTrue(touch(plot, t, t + 15, MotionEvent.ACTION_UP, x, target));
            assertNull(plot.getVisibleStartRow());
            assertNull(plot.getVisibleEndRow());
            assertFalse(s.fgSelected);
        });
    }

    @Test public void recordingSwitchAndRebinningDiscardLiveHandlePreviewUntilFreshDown() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramData data = pausedRecording();
            AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
            SpectrogramUIViewState s = state(); s.onNewRecording("first"); s.backgroundVisible = true; s.selectRegion(true); s.selectRegion(false);
            s.setSelection(page.atRow(16), page.atRow(55), page.atRow(110), page.atRow(145));
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            int[] committed = {0};
            plot.setOnSpectrogramStateChangedListener(new AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener() {
                @Override public void onRowSelectionChanged() { committed[0]++; }
                @Override public void onVisibleChannelsChanged(int first, int last) {}
            });
            draw(plot, data, s, dp(450), dp(600));
            float x = dp(43) + dp(16);
            long t = android.os.SystemClock.uptimeMillis();
            assertTrue(touch(plot, t, t, MotionEvent.ACTION_DOWN, x, plot.probeY(110)));
            assertTrue(touch(plot, t, t + 10, MotionEvent.ACTION_MOVE, x, plot.probeY(92)));
            assertEquals(92, plot.regionEdge(false, true)); assertEquals(110, page.globalRow(s.fgLeftBound));
            assertEquals(16, page.globalRow(s.bgLeftBound)); assertEquals(55, page.globalRow(s.bgRightBound));
            s.sbin = 2; draw(plot, data, s, dp(450), dp(600));
            assertEquals(110, plot.regionEdge(false, true)); assertEquals(145, plot.regionEdge(false, false));
            assertTrue(touch(plot, t, t + 15, MotionEvent.ACTION_MOVE, x, plot.probeY(70)));
            assertTrue(touch(plot, t, t + 16, MotionEvent.ACTION_UP, x, plot.probeY(70)));
            assertEquals(0, committed[0]); long next = t + 100;
            assertTrue(touch(plot, next, next, MotionEvent.ACTION_DOWN, x, plot.probeY(110)));
            assertTrue(touch(plot, next, next + 10, MotionEvent.ACTION_MOVE, x, plot.probeY(92)));
            assertEquals(92, plot.regionEdge(false, true)); assertEquals(110, page.globalRow(s.fgLeftBound));
            assertTrue(touch(plot, next + 20, next + 20, MotionEvent.ACTION_DOWN, x, plot.probeY(110))); assertEquals(110, plot.regionEdge(false, true)); assertTrue(touch(plot, next + 20, next + 30, MotionEvent.ACTION_MOVE, x, plot.probeY(92)));
            s.onNewRecording("second"); s.selectRegion(true); s.selectRegion(false);
            s.setSelection(page.atRow(20), page.atRow(55), page.atRow(118), page.atRow(139));
            assertTrue(touch(plot, next, next + 40, MotionEvent.ACTION_MOVE, x, plot.probeY(70)));
            assertTrue(touch(plot, next, next + 50, MotionEvent.ACTION_UP, x, plot.probeY(70)));
            assertEquals(118, plot.regionEdge(false, true)); assertEquals(139, plot.regionEdge(false, false));
            assertEquals(20, plot.regionEdge(true, true)); assertEquals(55, plot.regionEdge(true, false));
            assertEquals(0, committed[0]);
            long fresh = next + 100;
            assertTrue(touch(plot, fresh, fresh, MotionEvent.ACTION_DOWN, x, plot.probeY(118)));
            assertTrue(touch(plot, fresh, fresh + 10, MotionEvent.ACTION_MOVE, x, plot.probeY(100)));
            assertTrue(touch(plot, fresh, fresh + 20, MotionEvent.ACTION_UP, x, plot.probeY(100)));
            assertEquals(1, committed[0]); assertEquals(100, plot.regionEdge(false, true)); assertEquals(139, plot.regionEdge(false, false));
            assertEquals(100, page.globalRow(s.fgLeftBound)); assertEquals(139, page.globalRow(s.fgRightBound));
            assertEquals(20, page.globalRow(s.bgLeftBound)); assertEquals(55, page.globalRow(s.bgRightBound));
            assertTrue(s.fgSelected && s.bgSelected);
        });
    }

    @Test public void interruptedPinchIsResetBeforeFreshFileSelectionDrag() throws Exception {
        onMain(() -> {
            SpectrogramArchive source = new SpectrogramArchive(); source.live = true;
            java.io.File file = new java.io.File(app.getCacheDir(), "pinch-" + source.id + ".aswf");
            source.append(new SpectrogramArchive.Part(file, "live", 3, 24));
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.replace(new AtomSpectraSpectrogramData(), source, 0);
            data.addSegment(null, Uri.fromFile(file), "live");
            for (int i = 0; i < 24; i++) data.addDelta(new long[]{1, 2, 0}, 1, 1700000000000L + i * 1000L, new double[]{0, 1}, RowTelemetry.EMPTY);
            AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
            SpectrogramUIViewState s = state(); s.recordingId = source.id; s.selectRegion(false);
            s.setSelection(page.atRow(0), page.atRow(0), page.atRow(4), page.atRow(18));
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            plot.layout(0, 0, dp(450), dp(360)); s.project(page); plot.renderSpectrogram(page, s, false);
            long t = android.os.SystemClock.uptimeMillis(); float x = dp(200), y = plot.probeY(8);
            int second = 1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT;
            assertTrue(touch(plot, t, t, MotionEvent.ACTION_DOWN, x, y));
            assertTrue(touchTwo(plot, t, t + 10, MotionEvent.ACTION_POINTER_DOWN | second, x, y, x, y + dp(20)));
            assertTrue(touchTwo(plot, t, t + 20, MotionEvent.ACTION_MOVE, x, y - dp(30), x, y + dp(30)));
            float grip = dp(43) + dp(16);
            assertTrue(touch(plot, t + 30, t + 30, MotionEvent.ACTION_DOWN, grip, plot.probeY(4)));
            assertTrue(touch(plot, t + 30, t + 40, MotionEvent.ACTION_MOVE, grip, plot.probeY(14)));
            assertTrue(touch(plot, t + 30, t + 50, MotionEvent.ACTION_UP, grip, plot.probeY(14)));
            assertEquals(14, plot.regionEdge(false, true)); assertEquals(18, plot.regionEdge(false, false));
            assertEquals(14, page.globalRow(s.fgLeftBound)); assertEquals(18, page.globalRow(s.fgRightBound));
            assertTrue(s.fgSelected); assertFalse(s.bgSelected);
        });
    }

    @Test public void liveGripsSnapToTheNearestSideOfAPauseWithoutMovingOtherBounds() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramData data = pausedRecording();
            SpectrogramUIViewState s = state();
            s.compactGaps = false;
            s.backgroundVisible = true;
            s.selectRegion(true);
            s.selectRegion(false);
            AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
            s.setSelection(page.atRow(15), page.atRow(50), page.atRow(110), page.atRow(145));
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            int[] committed = {0};
            plot.setOnSpectrogramStateChangedListener(new AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener() {
                @Override public void onRowSelectionChanged() { committed[0]++; }
                @Override public void onVisibleChannelsChanged(int first, int last) {}
            });
            draw(plot, data, s, dp(450), dp(600));
            float before = plot.probeY(79), after = plot.probeY(80);
            assertTrue(after - before > 3 * plot.linePixels());
            drag(plot, plot.getWidth() - dp(28), plot.probeY(50), before + (after - before) * .25f);
            assertEquals(79, page.globalRow(s.bgRightBound));
            assertEquals(15, page.globalRow(s.bgLeftBound));
            drag(plot, dp(43) + dp(16), plot.probeY(110), before + (after - before) * .75f);
            assertEquals(80, page.globalRow(s.fgLeftBound));
            assertEquals(145, page.globalRow(s.fgRightBound));
            drag(plot, dp(43) + dp(28), plot.probeY(15), plot.probeY(30));
            drag(plot, plot.getWidth() - dp(16), plot.probeY(145), plot.probeY(124));
            assertEquals(30, page.globalRow(s.bgLeftBound));
            assertEquals(79, page.globalRow(s.bgRightBound));
            assertEquals(80, page.globalRow(s.fgLeftBound));
            assertEquals(124, page.globalRow(s.fgRightBound));
            assertEquals(4, committed[0]);
            // Multi-touch on the in-memory view must not commit an extra selection.
            SpectrogramZoomTest.pinch(plot, true, true, () -> {}, () -> {});
            SpectrogramZoomTest.pinch(plot, false, false, () -> {}, () -> {});
            assertEquals(4, committed[0]);
            assertEquals(30, plot.regionEdge(true, true));
            assertEquals(79, plot.regionEdge(true, false));
            assertEquals(80, plot.sliceFirst());
            assertEquals(124, plot.sliceLast());
        });
    }

    @Test public void pauseGutterRespondsOnlyAtTheBoundaryOfTheTwoFiles() throws Exception {
        java.io.File[] files = new java.io.File[2];
        CancellationToken token = new CancellationToken();
        SpectrogramArchive archive = new SpectrogramArchive();
        try {
            for (int part = 0; part < 2; ++part) {
                java.io.File file = files[part] = java.io.File.createTempFile("pause-", ".aswf", app.getCacheDir());
                assertTrue(file.delete());
                try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 3)) {
                    for (int i = 0; i < 80; ++i) {
                        long millis = 1700000000000L + (part * 200L + i) * 1000;
                        writer.write(aswf8.Spectrum.of(millis * 10000, 1000000, 1, i, 0,
                                new long[]{1, 2, 3}, null, null));
                    }
                    writer.complete();
                }
                archive.append(new SpectrogramArchive.Part(file, 8, token));
            }
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.replace(SpectrogramBins.window(archive, 0, 160, 1, token, percent -> {}), archive, 0);
            onMain(() -> {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                SpectrogramUIViewState s = state();
                s.compactGaps = false;
                draw(plot, data, s, dp(450), dp(650));
                float a = plot.probeY(79), b = plot.probeY(80);
                assertTrue(a > 0 && b > a + plot.linePixels());
                float y = (a + b) / 2;
                assertTrue(plot.inspectPause(dp(38), y, null));
                assertFalse(plot.inspectPause(dp(5), y, null));
                assertFalse(plot.inspectPause(dp(65), y, null));
                assertFalse(plot.inspectPause(dp(38), -1, null));
                assertFalse(plot.inspectPause(dp(38), plot.probeY(25), null));
                assertFalse(s.bgSelected || s.fgSelected);
                assertEquals(160, plot.getSnapshot().totalRows());
            });
        } finally {
            token.cancel();
            for (java.io.File file : files) if (file != null) file.delete();
        }
    }

    @Test public void gapOnlyViewportLeavesTheProvisionalSliceOnTheLastMeasuredRow() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramData raw = new AtomSpectraSpectrogramData();
            SpectrogramArchive source = new SpectrogramArchive();
            for (int part = 0; part < 2; part++) {
                raw.addWindowSegment(Uri.EMPTY, 8, 0, "sensor");
                raw.addDelta(new long[]{1, 2}, 1, 1700000000000L + part * 90000L,
                        new double[]{0, 1}, RowTelemetry.EMPTY);
                source.append(new SpectrogramArchive.Part(new java.io.File(app.getCacheDir(), "gap-" + part), "sensor", 2, 1));
            }
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.replace(raw, source, 0);
            SpectrogramUIViewState s = state();
            s.compactGaps = false;
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            draw(plot, data, s, dp(360), dp(300));
            int pitch = plot.linePixels();
            int chrome = plot.getHeight() - plot.spectrogramPlotHeightPx(plot.getHeight());
            draw(plot, data, s, dp(360), chrome + 2 * pitch);
            float x = dp(160), y = plot.probeY(0);
            long now = android.os.SystemClock.uptimeMillis();
            plot.armSlice(false);
            assertTrue(touch(plot, now, now, MotionEvent.ACTION_DOWN, x, y));
            assertTrue(plot.drawingSlice());
            plot.centerOn(plot.getSnapshot().atRow(0), 3 * pitch);
            assertNull(plot.getVisibleStartRow());
            assertTrue(touch(plot, now, now + 10, MotionEvent.ACTION_MOVE, x, y + pitch));
            assertEquals(0, plot.sliceFirst());
            assertEquals(0, plot.sliceLast());
            assertTrue(touch(plot, now, now + 15, MotionEvent.ACTION_CANCEL, x, y));
            assertFalse(plot.drawingSlice());
            assertFalse(s.fgSelected);
            s.selectRegion(true);
            MotionEvent gap = MotionEvent.obtain(now, now+20, MotionEvent.ACTION_DOWN, x, y, 0);
            try { assertFalse(plot.sliceTarget(gap)); }
            finally { gap.recycle(); }
            assertNull(plot.getVisibleEndRow());
        });
    }

    @Test public void singleFirstRowRemainsSelectableWhenBottomFallsInPause() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            for (int part = 0; part < 2; part++) {
                data.addWindowSegment(Uri.EMPTY, 8, 0, "A");
                data.addDelta(new long[]{1, 2}, 1, 1700000000000L + part * 90000L,
                        new double[]{0, 1}, RowTelemetry.EMPTY);
            }
            for (boolean compact : new boolean[]{true, false}) {
                SpectrogramUIViewState s = state();
                s.compactGaps = compact;
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                draw(plot, data, s, dp(360), dp(300));
                int pitch = plot.linePixels();
                int chrome = plot.getHeight() - plot.spectrogramPlotHeightPx(plot.getHeight());
                draw(plot, data, s, dp(360), chrome + 2 * pitch);
                assertEquals(2, plot.linesPerScreen());
                assertNotNull(plot.getVisibleStartRow());
                assertNotNull("row zero before the pause, compact=" + compact, plot.getVisibleEndRow());
                assertEquals(0, plot.getVisibleEndSegmentIndex());
                assertEquals(0, plot.getVisibleEndRow().rowIndex);
                float y = plot.probeY(0);
                assertEquals(0, plot.getSnapshot().globalRow(plot.rowAt(y)));
                assertNull(plot.rowAt(y + pitch));
                if (!compact) {
                    plot.centerOn(plot.getSnapshot().atRow(0), 3 * pitch);
                    assertNull(plot.getVisibleStartRow());
                    assertNull(plot.getVisibleEndRow());
                    assertNull(plot.rowAt(y));
                    assertEquals(-1f, plot.probeY(plot.getSnapshot().globalRow(plot.getVisibleStartRow())), 0f);
                    s.selectRegion(false);
                    Commands gap = new Commands();
                    plot.draw(gap);
                    assertFalse(gap.lines.stream().anyMatch(l -> l.color == 0xffffcc66));
                    if (android.os.Build.VERSION.SDK_INT >= 29) {
                        android.graphics.RenderNode root = new android.graphics.RenderNode("pause only");
                        root.setPosition(0, 0, plot.getWidth(), plot.getHeight());
                        android.graphics.Canvas canvas = root.beginRecording();
                        try { plot.draw(canvas); } finally { root.endRecording(); }
                        assertTrue(root.hasDisplayList());
                        root.discardDisplayList();
                        assertNull(plot.getVisibleEndRow());
                    }
                    assertEquals(-1f, plot.probeY(0), 0f);
                    assertEquals(-1f, plot.probeY(1), 0f);
                }
                plot.centerOn(plot.getSnapshot().atRow(1));
                assertEquals(1, plot.getVisibleEndSegmentIndex());
                assertEquals(1, plot.getSnapshot().globalRow(plot.getVisibleStartRow()));
                assertEquals(1, plot.getSnapshot().globalRow(plot.rowAt(plot.probeY(1))));
            }
        });
    }

    @Test public void channelBoundsClampAtBothEndsAndRecoverAfterZeroSizeLayout() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.addWindowSegment(Uri.EMPTY, 8, 0, "A");
            data.addDelta(new long[1024], 1, 1700000000000L, new double[]{0, 1}, RowTelemetry.EMPTY);
            SpectrogramUIViewState s = state();
            s.fitChannels = false;
            s.cbinPortrait = s.cbinLandscape = 1;
            s.hideLast = false;
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            assertEquals(0, plot.getVisibleEndSegmentIndex());
            assertEquals(1, plot.channelBinsOnScreen());
            assertNull(plot.rowAt(0));
            int width = dp(340), height = dp(200);
            s.horizontalOffsetPx = -10;
            draw(plot, data, s, width, height);
            int visible = plot.channelBinsOnScreen();
            assertTrue(visible > 1 && visible < 1024);
            assertEquals(0, plot.getVisibleStartChannel());
            assertEquals(visible - 1, plot.getVisibleEndChannel());
            assertEquals(0, s.horizontalOffsetPx);
            s.horizontalOffsetPx = Integer.MAX_VALUE;
            draw(plot, data, s, width, height);
            assertEquals(1024 - visible, plot.getVisibleStartChannel());
            assertEquals(1023, plot.getVisibleEndChannel());
            assertTrue(s.horizontalOffsetPx > 0 && s.horizontalOffsetPx < Integer.MAX_VALUE);
            AtomSpectraSpectrogramView.SelectionBound row = plot.getSnapshot().atRow(0);
            for (int h : new int[]{0, 1}) {
                plot.layout(0, 0, width, h);
                assertNull(plot.captureViewportCenterAnchor());
                plot.centerOn(row);
            }
            draw(plot, data, s, width, height);
            assertEquals(0, plot.getSnapshot().globalRow(plot.captureViewportCenterAnchor()));
            assertEquals(1023, plot.getVisibleEndChannel());
            assertEquals(0xff03030b, AtomSpectraSpectrogramView.ironColor(0));
            assertEquals(0xfffffff8, AtomSpectraSpectrogramView.ironColor(1));
        });
    }

    private AtomSpectraSpectrogramData sliceArchive(int rows) {
        AtomSpectraSpectrogramData page = new AtomSpectraSpectrogramData();
        page.addWindowSegment(Uri.EMPTY, 8, 0, "A");
        for (int i = 0; i < rows; i++)
            page.addDelta(new long[]{1, 2, 3, 4, 5, 6, 7, 8}, 1, 1700000000000L + i * 1000L,
                    new double[]{0, 1}, RowTelemetry.EMPTY);
        SpectrogramArchive source = new SpectrogramArchive();
        source.append(new SpectrogramArchive.Part(new java.io.File(app.getCacheDir(), "slice"), "A", 8, rows));
        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
        data.replace(page, source, 0);
        return data;
    }

    @Test public void sliceEdgeFramesScrollBothWaysStopAtEndsAndCancelWithoutPublishing() throws Exception {
        onMain(() -> {
            class Plot extends AtomSpectraSpectrogramView {
                Runnable next;
                Plot() { super(app); }
                @Override public void postOnAnimation(Runnable frame) {
                    assertNull("Only one edge scroll per frame", next);
                    next = frame;
                }
                @Override public boolean removeCallbacks(Runnable frame) {
                    if (next != frame) return super.removeCallbacks(frame);
                    next = null;
                    return true;
                }
                void advance() {
                    Runnable frame = next;
                    assertNotNull(frame);
                    next = null;
                    frame.run();
                }
            }
            AtomSpectraSpectrogramData data = sliceArchive(500);
            Plot plot = new Plot();
            plot.armSlice(false);
            assertFalse(plot.sliceArmed());
            SpectrogramUIViewState options = state();
            draw(plot, data, options, dp(360), dp(150));
            AtomSpectraSpectrogramData.Snapshot page = plot.getSnapshot();
            plot.previewZoom(2, page.atRow(250), false);
            assertNull(plot.rowAt(dp(65)));
            plot.armSlice(false);
            assertFalse(plot.sliceArmed());
            assertTrue(touch(plot, 100, 100, MotionEvent.ACTION_DOWN, dp(160), dp(65)));
            assertTrue(touch(plot, 100, 120, MotionEvent.ACTION_UP, dp(160), dp(65)));
            assertFalse(plot.drawingSlice());
            plot.clearZoomPreview();
            int x = dp(160), y = dp(65);
            long start = android.os.SystemClock.uptimeMillis();
            for (int edge : new int[]{0, plot.getHeight()}) {
                plot.centerOn(page.atRow(250));
                long first = page.globalRow(plot.getVisibleStartRow());
                long anchor = page.globalRow(plot.rowAt(y));
                plot.armSlice(false);
                assertTrue(plot.sliceArmed());
                MotionEvent down = MotionEvent.obtain(start, start, MotionEvent.ACTION_DOWN, x, y, 0);
                try {
                    assertFalse(plot.consumedSliceTouch(down));
                    assertTrue(plot.dispatchTouchEvent(down));
                    assertTrue(plot.consumedSliceTouch(down));
                } finally {
                    down.recycle();
                }
                assertTrue(plot.drawingSlice());
                assertTrue(touch(plot, start, start + 10, MotionEvent.ACTION_MOVE, x, edge));
                assertTrue(touch(plot, start, start + 20, MotionEvent.ACTION_MOVE, x, y));
                plot.advance();
                assertNull(plot.next);
                assertEquals(first, page.globalRow(plot.getVisibleStartRow()));
                assertTrue(touch(plot, start, start + 30, MotionEvent.ACTION_MOVE, x, edge));
                assertTrue(touch(plot, start, start + 40, MotionEvent.ACTION_MOVE, x, edge));
                plot.advance();
                assertTrue(edge == 0 ? page.globalRow(plot.getVisibleStartRow()) < first
                        : page.globalRow(plot.getVisibleStartRow()) > first);
                for (int i = 0; i < 500 && plot.next != null; i++) plot.advance();
                assertNull(plot.next);
                assertEquals(edge == 0 ? 0 : anchor, plot.sliceFirst());
                assertEquals(edge == 0 ? anchor : 499, plot.sliceLast());
                assertFalse(options.fgSelected);
                assertTrue(touch(plot, start, start + 50, MotionEvent.ACTION_CANCEL, x, edge));
                assertFalse(plot.drawingSlice() || options.fgSelected);
                assertEquals(-1, plot.sliceFirst());
                start += 100;
            }
            // The frame may already have been copied to the UI queue when the
            // viewport changes. It must not continue a stale edge drag.
            for (int mode = 0; mode < 3; mode++) {
                plot.layout(0, 0, dp(360), dp(150));
                plot.centerOn(page.atRow(250));
                plot.armSlice(false);
                assertTrue(touch(plot, start, start, MotionEvent.ACTION_DOWN, x, y));
                assertTrue(touch(plot, start, start + 10, MotionEvent.ACTION_MOVE, x, 0));
                assertTrue(plot.drawingSlice());
                Runnable copied = plot.next;
                assertNotNull(copied);
                plot.next = null;
                if (mode == 0) plot.cancelSlice();
                if (mode == 1) plot.layout(0, 0, dp(360), 0);
                if (mode == 2) {
                    plot.previewZoom(2, page.atRow(250), false);
                    assertNull(plot.rowAt(y));
                }
                long before = plot.sliceFirst();
                copied.run();
                assertEquals(before, plot.sliceFirst());
                assertNull(plot.next);
                assertFalse(options.fgSelected);
                plot.cancelSlice();
                plot.clearZoomPreview();
                start += 100;
            }
        });
    }

    @Test public void foregroundSliceDescribesOnlyVisibleChannelsAgainstAnActiveBackground() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramData data = sliceArchive(10);
            long start = android.os.SystemClock.uptimeMillis();
            for (boolean background : new boolean[]{true, false}) {
                for (boolean hidden : new boolean[]{false, true}) {
                    for (int group : new int[]{1, 2}) {
                        SpectrogramUIViewState options = state();
                        options.selectRegion(true);
                        options.backgroundVisible = background;
                        options.fitChannels = false;
                        options.cbinLandscape = options.cbinPortrait = group;
                        options.hideLast = hidden;
                        AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                        java.util.List<String> bands = new java.util.ArrayList<>();
                        plot.setOnSpectrogramStateChangedListener(new AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener() {
                            @Override public void onVisibleChannelsChanged(int first, int last) {}
                            @Override public void onRowSelectionChanged() {}
                            @Override public void onBandSelection(int first, int last) {
                                bands.add(first + "-" + last);
                            }
                        });
                        draw(plot, data, options, dp(360), dp(190));
                        float y = plot.probeY(6);
                        for (int x : new int[]{dp(43) + 1, plot.getWidth() - 1}) {
                            int first = plot.channelBinAt(x) * group;
                            assertEquals(x < dp(50) ? 0 : 8 - group, first);
                            int last = Math.min(first + group - 1, hidden ? 6 : 7);
                            bands.clear();
                            plot.armSlice(false);
                            assertTrue(touch(plot, start, start, MotionEvent.ACTION_DOWN, x, y));
                            assertTrue(plot.drawingSlice());
                            assertTrue(bands.isEmpty());
                            assertTrue(touch(plot, start, start + 20, MotionEvent.ACTION_UP, x, y));
                            assertTrue(options.fgSelected && options.bgSelected);
                            assertEquals(6, plot.sliceFirst());
                            assertEquals(6, plot.sliceLast());
                            if (background && last >= first)
                                assertEquals(java.util.Collections.singletonList(first + "-" + last), bands);
                            else assertTrue(bands.isEmpty());
                            start += 40;
                        }
                    }
                }
            }
        });
    }

    @Test public void sliceInBlankColumnsOfShorterSpectrumDoesNotProposeABand() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramData page = new AtomSpectraSpectrogramData();
            page.addWindowSegment(Uri.EMPTY, 8, 0, "A");
            for (int i = 0; i < 10; i++)
                page.addDelta(i < 5 ? new long[]{1, 2} : new long[]{1, 2, 3, 4}, 1,
                        1700000000000L + i * 1000L, new double[]{0, 1}, RowTelemetry.EMPTY);
            SpectrogramUIViewState options = state();
            options.fitChannels = true;
            options.hideLast = false;
            options.selectRegion(true);
            options.backgroundVisible = true;
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            draw(plot, page, options, dp(360), dp(190));
            plot.armSlice(false);
            assertFalse(plot.sliceArmed());
            SpectrogramArchive source = new SpectrogramArchive();
            source.append(new SpectrogramArchive.Part(new java.io.File(app.getCacheDir(), "mixed"), "A", 4, 10));
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.replace(page, source, 0);
            options.recordingId = source.id;
            java.util.List<Integer> bands = new java.util.ArrayList<>();
            plot.setOnSpectrogramStateChangedListener(new AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener() {
                @Override public void onVisibleChannelsChanged(int first, int last) {}
                @Override public void onRowSelectionChanged() {}
                @Override public void onBandSelection(int first, int last) {
                    bands.add(first);
                    bands.add(last);
                }
            });
            draw(plot, data, options, dp(360), dp(190));
            long t = android.os.SystemClock.uptimeMillis();
            int x = plot.getWidth() - 1;
            assertEquals(3, plot.channelBinAt(x));
            for (int row : new int[]{3, 7}) {
                float y = plot.probeY(row);
                plot.armSlice(false);
                assertTrue(touch(plot, t, t, MotionEvent.ACTION_DOWN, x, y));
                assertTrue(touch(plot, t, t + 20, MotionEvent.ACTION_UP, x, y));
                assertEquals(row, plot.sliceFirst());
                assertEquals(row, plot.sliceLast());
                if (row == 3) assertTrue(bands.isEmpty());
                else assertEquals(java.util.Arrays.asList(3, 3), bands);
                t += 40;
            }
        });
    }

    @Test public void scrollingTimeReportsOnlyTheActiveVerticalDragUntilCancellation() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.addWindowSegment(Uri.EMPTY, 8, 0, "A");
            long[] counts = new long[1024];
            counts[0] = 1;
            for (int i = 0; i < 500; i++)
                data.addDelta(counts, 1, 1700000000000L + i * 1000L,
                        new double[]{0, 1}, RowTelemetry.EMPTY);
            SpectrogramUIViewState s = state();
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            s.fitChannels = false;
            s.cbinLandscape = s.cbinPortrait = 1;
            draw(plot, data, s, dp(360), dp(190));
            plot.centerOn(plot.getSnapshot().atRow(250));
            int x = dp(180), y = dp(80), step = dp(40);
            for (boolean vertical : new boolean[]{false, true}) {
                int nextX = vertical ? x : x - step;
                int nextY = vertical ? y - step : y;
                long down = android.os.SystemClock.uptimeMillis();
                int channel = plot.getVisibleStartChannel();
                long first = plot.getSnapshot().globalRow(plot.getVisibleStartRow());
                assertTrue(touch(plot, down, down, MotionEvent.ACTION_DOWN, x, y));
                assertFalse(plot.scrollingTime());
                assertTrue(touch(plot, down, down + 25, MotionEvent.ACTION_MOVE, nextX, nextY));
                assertEquals(vertical, plot.scrollingTime());
                long moved = plot.getSnapshot().globalRow(plot.getVisibleStartRow());
                if (vertical) {
                    assertTrue(moved > first);
                    assertEquals(channel, plot.getVisibleStartChannel());
                } else {
                    assertEquals(first, moved);
                    assertTrue(plot.getVisibleStartChannel() > channel);
                }
                assertTrue(touch(plot, down, down + 50, MotionEvent.ACTION_CANCEL, nextX, nextY));
                assertFalse(plot.scrollingTime());
                plot.computeScroll();
                assertEquals(moved, plot.getSnapshot().globalRow(plot.getVisibleStartRow()));
            }
        });
    }

    @Test public void impossibleOverviewPivotKeepsOnePixelPerGroupAndAllowsPanning() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramData page = new AtomSpectraSpectrogramData();
            page.addWindowSegment(Uri.EMPTY, 8, 0, "A");
            for (int i = 0; i < 200; i++)
                page.addDelta(new long[]{1, i}, 1, 1700000000000L + i * 1000L,
                        new double[]{0, 1}, RowTelemetry.EMPTY);
            SpectrogramArchive source = new SpectrogramArchive();
            source.append(new SpectrogramArchive.Part(new java.io.File(app.getCacheDir(), "pivot"), "A", 2, 200));
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.replace(page, source, 0);
            SpectrogramUIViewState s = state();
            s.fitTime = true;
            s.fitPoint = new AtomSpectraSpectrogramView.TimeAnchor(175, .5f, .05f);
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            draw(plot, data, s, dp(360), dp(140));
            assertFalse(s.fitTime);
            assertNull(s.fitPoint);
            assertTrue(plot.linePixels() >= 1);
            assertEquals(175, plot.getSnapshot().globalRow(plot.rowAt(plot.probeY(175))));
            plot.centerOn(plot.getSnapshot().atRow(0));
            assertEquals(0, plot.getSnapshot().globalRow(plot.getVisibleStartRow()));
            plot.centerOn(plot.getSnapshot().atRow(199));
            assertEquals(199, plot.getSnapshot().globalRow(plot.getVisibleEndRow()));
        });
    }

    @Test public void logarithmicPreviewKeepsZeroAndNegativeRatesOnBaseline() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramPreviewView view = new AtomSpectraSpectrogramPreviewView(app);
            view.layout(0, 0, dp(600), dp(300));
            view.setScale(AtomSpectraSpectrogramView.SCALE_LOG);
            view.setSpectra(null, new double[]{0, -2}, null, new int[]{0, 1});
            Commands curves = new Commands();
            view.draw(curves);
            RectF plot = previewPlot(curves);
            assertEquals(2, curves.paths);
            assertRect("Zero and negative log curve", pathBounds(curves.pathsGeometry.get(1)),
                    plot.left, plot.bottom, plot.right, plot.bottom);
            view.setStyle(false, true);
            Commands bars = new Commands();
            view.draw(bars);
            assertEquals(1, bars.barPoints.size());
            float[] points = bars.barPoints.get(0);
            assertEquals(4, points.length);
            assertEquals(plot.bottom, points[1], .05f);
            assertEquals(plot.bottom, points[3], .05f);
        });
    }

    @Test public void layoutChangeDropsAnchorWhenItsPartVanishedOrBecameEmpty() throws Exception {
        onMain(() -> {
            for (boolean keepEmpty : new boolean[]{true, false}) {
                AtomSpectraSpectrogramData original = new AtomSpectraSpectrogramData();
                original.setLimit(800);
                for (int part = 0; part < 2; part++) {
                    original.addWindowSegment(Uri.EMPTY, 8, 0, "A");
                    for (int i = 0; i < 400; i++)
                        original.addDelta(new long[]{1, 2}, 1, 1700000000000L + (part * 800 + i) * 1000L,
                                new double[]{0, 1}, RowTelemetry.EMPTY);
                }
                SpectrogramUIViewState options = state();
                options.compactGaps = false;
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                draw(plot, original, options, dp(380), dp(220));
                AtomSpectraSpectrogramData.Snapshot first = plot.getSnapshot();
                plot.centerOn(first.atRow(600));
                plot.draw(new Commands());
                assertEquals(600, first.globalRow(plot.captureViewportCenterAnchor()));

                AtomSpectraSpectrogramData replacement = new AtomSpectraSpectrogramData();
                replacement.setLimit(512);
                replacement.addWindowSegment(Uri.EMPTY, 8, 0, "B");
                for (int i = 0; i < 400; i++)
                    replacement.addDelta(new long[]{4, 5}, 1, 1700010000000L + i * 1000L,
                            new double[]{0, 1}, RowTelemetry.EMPTY);
                if (keepEmpty) replacement.addWindowSegment(Uri.EMPTY, 8, 0, "B");
                options.compactGaps = true;
                draw(plot, replacement, options, dp(380), dp(220));
                AtomSpectraSpectrogramData.Snapshot current = plot.getSnapshot();
                assertEquals(400, current.rowCount());
                long centered = current.globalRow(plot.captureViewportCenterAnchor());
                assertTrue("New viewport must point to a stored row", centered >= 0 && centered < 400);
                plot.centerOn(current.atRow(175));
                plot.draw(new Commands());
                assertEquals(175, current.globalRow(plot.captureViewportCenterAnchor()));
            }
        });
    }

    @Test public void gapNextToEmptyPartAnchorsOnlyToRealRowsOnEitherSide() throws Exception {
        onMain(() -> {
            java.lang.reflect.Method nearest = AtomSpectraSpectrogramView.class
                    .getDeclaredMethod("nearestAnchor", int.class);
            nearest.setAccessible(true);
            for (boolean leading : new boolean[]{true, false}) {
                AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
                data.setLimit(512);
                if (leading) data.addWindowSegment(Uri.EMPTY, 8, 0, "A");
                data.addWindowSegment(Uri.EMPTY, 8, 0, "B");
                for (int i = 0; i < 300; i++)
                    data.addDelta(new long[]{1, 2}, 1, 1700000000000L + i * 1000L,
                            new double[]{0, 1}, RowTelemetry.EMPTY);
                if (!leading) data.addWindowSegment(Uri.EMPTY, 8, 0, "C");
                SpectrogramUIViewState options = state();
                options.compactGaps = false;
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                draw(plot, data, options, dp(380), dp(220));
                AtomSpectraSpectrogramData.Snapshot page = plot.getSnapshot();
                assertEquals(300, page.rowCount());
                AtomSpectraSpectrogramView.SelectionBound anchor =
                        (AtomSpectraSpectrogramView.SelectionBound) nearest.invoke(plot, leading ? 0 : Integer.MAX_VALUE);
                assertNotNull(anchor);
                assertEquals(leading ? 0 : 299, page.globalRow(anchor));
                plot.centerOn(page.atRow(150));
                plot.draw(new Commands());
                long before = page.globalRow(plot.captureViewportCenterAnchor());
                assertEquals(150, before);
                plot.centerOn(null, 3 * plot.linePixels());
                plot.alignTop(null);
                plot.draw(new Commands());
                assertEquals(before, page.globalRow(plot.captureViewportCenterAnchor()));
            }
        });
    }

    @Test public void viewportCenteredInsidePauseUsesTheNearestPhysicalRow() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.setLimit(800);
            for (int part = 0; part < 2; part++) {
                data.addWindowSegment(Uri.EMPTY, 8, 0, part == 0 ? "A" : "B");
                for (int i = 0; i < 400; i++) {
                    long end = 1700000000000L + (part * 800 + i) * 1000L;
                    data.addDelta(new long[]{1, 2}, 1, end, new double[]{0, 1}, RowTelemetry.EMPTY);
                }
            }
            for (boolean compact : new boolean[]{false, true}) {
                SpectrogramUIViewState s = state();
                s.compactGaps = compact;
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                assertNull(plot.captureViewportCenterAnchor());
                draw(plot, data, s, dp(380), dp(220));
                AtomSpectraSpectrogramData.Snapshot page = plot.getSnapshot();
                plot.centerOn(page.atRow(399));
                plot.draw(new Commands());
                int pitch = plot.linePixels();
                int separation = Math.round((plot.probeY(400) - plot.probeY(399)) / pitch);
                if (compact) assertEquals(2, separation);
                else assertTrue(separation > 2);
                for (int step = 0; step <= separation; step++) {
                    plot.centerOn(page.atRow(399), step * pitch);
                    plot.draw(new Commands());
                    assertEquals("compact=" + compact + ", step=" + step + "/" + separation,
                            step * 2 < separation ? 399 : 400,
                            page.globalRow(plot.captureViewportCenterAnchor()));
                }
            }
        });
    }

    @Test public void gapWarningDistinguishesDetectorAndCalibrationChanges() throws Exception {
        onMain(() -> {
            String[] warnings = {"", app.getString(R.string.spectrogram_gap_mismatch_device),
                    app.getString(R.string.spectrogram_gap_mismatch_calibration),
                    app.getString(R.string.spectrogram_gap_mismatch_both)};
            for (int changes = 0; changes <= 3; changes++) {
                AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
                for (int part = 0; part < 2; part++) {
                    boolean device = part > 0 && (changes & 1) != 0;
                    boolean calibration = part > 0 && (changes & 2) != 0;
                    data.addWindowSegment(Uri.EMPTY, 8, 0, device ? "B" : "A");
                    for (int i = 0; i < 40; i++) {
                        long t = 1700000000000L + (part * 160 + i) * 1000L;
                        data.addBin(1, new long[]{2, 1}, 1, new double[]{0, calibration ? 2 : 1},
                                t - 1000, t, RowTelemetry.EMPTY, Double.NaN, Double.NaN, false, 1, null, 0, 0, 0);
                    }
                }
                Commands c = draw(new AtomSpectraSpectrogramView(app), data, state(), dp(650), dp(550));
                int labels = 0;
                for (Text t : c.texts) {
                    for (int i = 1; i < warnings.length; i++) {
                        if (warnings[i].equals(t.text)) {
                            assertEquals(warnings[changes], t.text);
                            labels++;
                        }
                    }
                }
                assertEquals(changes == 0 ? 0 : 1, labels);
            }
        });
    }

    @Test public void emptyAxesAndTinyRotationSizesDoNotCrash() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            SpectrogramUIViewState state = state();
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            Commands normal = draw(plot, data, state, dp(500), dp(300));
            boolean vertical = false, horizontal = false;
            for (Line l : normal.lines) {
                if (l.color != Color.WHITE) continue;
                vertical |= l.x == l.x2 && Math.abs(l.y2 - l.y) > dp(100);
                horizontal |= l.y == l.y2 && Math.abs(l.x2 - l.x) > dp(100);
            }
            assertTrue("Empty time axis", vertical);
            assertTrue("Empty energy axis", horizontal);
            assertEquals(0, normal.images);
            for (int[] size : new int[][]{{1, 1}, {dp(20), dp(200)}, {dp(200), dp(10)},
                    {dp(300), dp(500)}, {dp(500), dp(300)}}) {
                Commands c = draw(plot, data, state, size[0], size[1]);
                assertEquals(0, c.images);
            }
        });
    }

    @Test public void emptyFirstSegmentStillDrawsLaterData() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.addWindowSegment(Uri.EMPTY, 8, 0, "test");
            data.addWindowSegment(Uri.EMPTY, 8, 0, "test");
            data.addDelta(new long[]{1, 5, 2}, 1, 1700000000000L, new double[]{0, 1}, RowTelemetry.EMPTY);
            SpectrogramUIViewState state = state();
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            Commands tiny = draw(plot, data, state, dp(20), dp(10));
            assertEquals(0, tiny.images);
            Commands normal = draw(plot, data, state, dp(500), dp(300));
            assertTrue("Later segment must produce a raster", normal.images > 0);
        });
    }

    @Test public void channelAndEnergyTicksUseSourceCoordinatesWithPartialBin() throws Exception {
        onMain(() -> {
            for (boolean calibrated : new boolean[]{false, true}) {
                AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
                data.addWindowSegment(Uri.EMPTY, 8, 0, "test");
                long[] counts = new long[1001];
                counts[1000] = 10;
                data.addDelta(counts, 1, 1700000000000L,
                        calibrated ? new double[]{0, 2} : new double[0], RowTelemetry.EMPTY);
                SpectrogramUIViewState state = state();
                state.fitChannels = false;
                state.cbinPortrait = state.cbinLandscape = 3; // 334 bins, last has two channels.
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                int width = dp(1000), height = dp(300);
                Commands c = draw(plot, data, state, width, height);
                int baseline = plot.spectrogramPlotHeightPx(height);
                float left = plot.plotLeft(), span = width - left; // No chart lanes.
                List<Line> ticks = new ArrayList<>();
                for (Line l : c.lines) {
                    if (Math.abs(l.y - baseline) <= 1 && l.x == l.x2 && l.y2 > l.y) ticks.add(l);
                }
                assertTrue("Expected several axis ticks", ticks.size() >= 3);
                int labels = 0;
                float previousRight = -1;
                for (Text t : c.texts) {
                    if (t.y < baseline || !t.text.matches("[0-9]+")) continue;
                    double value = Double.parseDouble(t.text);
                    assertTrue(value <= (calibrated ? 2000 : 1000));
                    float expected = left + span * (float)(value / (calibrated ? 2000 : 1000));
                    boolean found = false;
                    // A tick is quantized to the next source channel, plus pixel rounding.
                    for (Line tick : ticks) if (Math.abs(tick.x - expected) <= span * .004f + 2) found = true;
                    assertTrue("Tick for " + t.text + " at " + expected, found);
                    assertTrue("Axis labels overlap", t.left >= previousRight);
                    previousRight = t.right;
                    labels++;
                }
                assertTrue("Expected numeric labels", labels >= 3);
            }
        });
    }

    @Test public void midnightAtTheBottomOfAShortPlotShowsTheNewDateWithoutClipping() throws Exception {
        onMain(() -> {
            Calendar day = Calendar.getInstance();
            day.clear();
            day.set(2026, Calendar.NOVEMBER, 10, 0, 0, 0);
            long midnight = day.getTimeInMillis();
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            int width = dp(380);
            plot.layout(0, 0, width, dp(240));
            int chrome = plot.getHeight() - plot.spectrogramPlotHeightPx(plot.getHeight());
            int rows = Math.round((float) dp(39) / plot.linePixels());
            int height = chrome + rows * plot.linePixels();
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.addWindowSegment(Uri.EMPTY, 8, 0, "test");
            for (int i = 1; i <= rows; i++) {
                long t = midnight + (i - rows) * 1000L;
                data.addBin(1, new long[]{2, 1}, 1, new double[]{0, 1}, t - 1000, t,
                        RowTelemetry.EMPTY, Double.NaN, Double.NaN, false, 1, null, 0, 0, 0);
            }
            Commands shortPlot = draw(plot, data, state(), width, height);
            java.text.SimpleDateFormat format = new java.text.SimpleDateFormat("dd.MM", java.util.Locale.getDefault());
            String previous = format.format(new java.util.Date(midnight - 1));
            String current = format.format(new java.util.Date(midnight));
            List<String> ticks = new ArrayList<>();
            for (Text t : shortPlot.texts) {
                if (t.align != Paint.Align.RIGHT || t.x >= plot.plotLeft()
                        || t.y > plot.spectrogramPlotHeightPx(height)) continue;
                ticks.add(t.text);
                assertTrue(t.text, t.top >= -1 && t.bottom <= plot.spectrogramPlotHeightPx(height) + 1);
            }
            assertTrue(ticks.toString(), ticks.contains(previous));
            assertTrue(ticks.toString(), ticks.contains(current));
            assertFalse(ticks.toString(), ticks.contains("00:00:00"));
        });
    }

    @Test public void midnightAndGapLabelsStayInsidePlotWithoutOverlap() throws Exception {
        onMain(() -> {
            Calendar midnight = Calendar.getInstance();
            midnight.set(2026, Calendar.NOVEMBER, 10, 0, 0, 0);
            midnight.set(Calendar.MILLISECOND, 0);
            long start = midnight.getTimeInMillis() - 20000;
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            for (int part = 0; part < 2; part++) {
                data.addWindowSegment(Uri.EMPTY, 8, 0, "test");
                for (int i = 0; i < 40; i++) {
                    long t = start + (part * 160 + i + 1) * 1000L;
                    data.addBin(1, new long[]{2, 1}, 1, new double[]{0, 1}, t - 1000, t,
                            RowTelemetry.EMPTY, Double.NaN, Double.NaN, false, 1, null, 0, 0, 0);
                }
            }
            SpectrogramUIViewState state = state();
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            int height = dp(650);
            Commands c = draw(plot, data, state, dp(500), height);
            List<Text> time = new ArrayList<>();
            boolean gap = false;
            String expectedGap = app.getString(R.string.spectrogram_gap_label,
                    app.getString(R.string.spectrogram_gap_duration_minutes, 2));
            for (Text t : c.texts) {
                if (t.align == Paint.Align.RIGHT && t.x < plot.plotLeft() && t.y < plot.spectrogramPlotHeightPx(height))
                    time.add(t);
                if (t.align == Paint.Align.CENTER && t.y > 0 && t.y < plot.spectrogramPlotHeightPx(height)
                        && !t.text.matches("[0-9]+")) {
                    assertTrue(t.top >= 0);
                    assertTrue(t.bottom <= plot.spectrogramPlotHeightPx(height));
                    gap |= expectedGap.equals(t.text);
                }
            }
            assertTrue("Gap duration label", gap);
            assertTrue("Time and date labels", time.size() >= 4);
            // A date may be drawn before a clock while positioned below it.
            Collections.sort(time, (a, b) -> Float.compare(a.top, b.top));
            float bottom = -1;
            for (Text t : time) {
                assertTrue("Time label clipped horizontally", t.left >= -1);
                assertTrue("Time labels overlap at " + t.text, t.top >= bottom - 1);
                bottom = t.bottom;
            }
            state.compactGaps = true;
            Commands compact = draw(plot, data, state, dp(500), height);
            for (Text t : compact.texts) {
                if (t.align == Paint.Align.CENTER && t.y < plot.spectrogramPlotHeightPx(height))
                    assertTrue("Compact gaps must omit gap text", t.text.matches("[0-9]+"));
            }
        });
    }

    @Test public void rateLaneLabelsStayInTheirOwnersLanesAcrossGapsAndGrids() throws Exception {
        onMain(() -> {
            Calendar clock = Calendar.getInstance();
            clock.clear();
            clock.set(2026, Calendar.DECEMBER, 15, 0, 0, 0);
            long midnight = clock.getTimeInMillis();
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.addWindowSegment(Uri.EMPTY, 8, 0, "A");
            long[][] first = {{6, 4}, {8, 2}, {12, 8}, {10, 10}};
            for (int i = 0; i < first.length; i++) {
                long start = midnight - 2000 + i * 1000L;
                data.addBin(1, first[i], 1, new double[]{0, 1}, start, start + 1000,
                        RowTelemetry.EMPTY, Double.NaN, Double.NaN, i == 2, 1, null, 0, 0, 0);
            }
            data.addWindowSegment(Uri.EMPTY, 8, 0, "B");
            long[][] second = {{1, 1, 1, 1, 1, 1, 1, 1}, {2, 2, 2, 2, 2, 2, 2, 2}};
            for (int i = 0; i < second.length; i++) {
                long start = midnight + 60000 + i * 1000L;
                data.addBin(1, second[i], 1, new double[]{0, 1}, start, start + 1000,
                        RowTelemetry.EMPTY, Double.NaN, Double.NaN, false, 1, null, 0, 0, 0);
            }
            SpectrogramUIViewState state = state();
            state.chartMask = SpectrogramChartsView.RATES;
            state.chartsFromZero = false;
            state.compactGaps = false;
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            int width = dp(650);
            Commands drawn = draw(plot, data, state, width, dp(400));
            String[] titles = app.getResources().getStringArray(R.array.side_keys);
            String[] units = app.getResources().getStringArray(R.array.side_units);
            float density = app.getResources().getDisplayMetrics().density;
            int span = plot.rates().width - Math.round(7 * density);
            assertTrue("Two rate lanes need a positive width", span > 0);
            float left = width - span;
            int[] lanes = {SpectrogramChartsView.ALL, SpectrogramChartsView.PEAK};
            for (int j = 0; j < lanes.length; j++) {
                int type = lanes[j];
                float mid = left + (j + .5f) * span / lanes.length;
                Text title = null, unit = null;
                for (Text t : drawn.texts) {
                    if (t.text.equals(titles[type]) && t.color == SpectrogramChartsView.COLORS[type]
                            && Math.abs(t.x - mid) <= .01f) title = t;
                    if (t.text.equals(units[type]) && t.color == 0xffc2cdd2
                            && Math.abs(t.x - mid) <= .01f) unit = t;
                }
                assertNotNull("Title for lane " + type + " at " + mid, title);
                assertNotNull("Unit for lane " + type + " at " + mid, unit);
            }
            assertTrue("Each lane draws a fill and a trace", drawn.paths >= 4);
        });
    }

    private static boolean tap(AtomSpectraSpectrogramView plot, float x, float y) {
        MotionEvent down = MotionEvent.obtain(1000L, 1000L, MotionEvent.ACTION_DOWN, x, y, 0);
        MotionEvent up = MotionEvent.obtain(1000L, 1020L, MotionEvent.ACTION_UP, x, y, 0);
        try {
            return plot.dispatchTouchEvent(down) && plot.dispatchTouchEvent(up);
        } finally {
            down.recycle();
            up.recycle();
        }
    }

    @Test public void rateInspectionOverlayShowsValuesAtBothSidesOfMidnight() throws Exception {
        onMain(() -> {
            Calendar clock = Calendar.getInstance();
            clock.clear();
            clock.set(2026, Calendar.DECEMBER, 15, 0, 0, 0);
            long midnight = clock.getTimeInMillis();
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.addWindowSegment(Uri.EMPTY, 8, 0, "A");
            long[][] counts = {{6, 4}, {8, 2}, {12, 8}};
            for (int i = 0; i < counts.length; i++) {
                long start = midnight - 2000 + i * 1000L;
                data.addBin(1, counts[i], 1, new double[]{0, 1}, start, start + 1000,
                        RowTelemetry.EMPTY, Double.NaN, Double.NaN, false, 1, null, 0, 0, 0);
            }
            SpectrogramUIViewState state = state();
            state.chartMask = 1 << SpectrogramChartsView.ALL;
            state.chartsFromZero = false;
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            plot.setOnSpectrogramStateChangedListener(new AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener() {
                @Override public void onRowSelectionChanged() {}
                @Override public void onVisibleChannelsChanged(int first, int last) {}
            });
            draw(plot, data, state, dp(650), dp(400));
            AtomSpectraSpectrogramData.Snapshot page = plot.getSnapshot();
            String unit = app.getResources().getStringArray(R.array.side_units)[SpectrogramChartsView.ALL];
            java.text.DecimalFormat format = new java.text.DecimalFormat("0.###");
            float x = plot.getWidth() - dp(1);
            try {
                float before = plot.probeY(1);
                assertTrue("Row before midnight must be on screen", before >= 0);
                assertTrue("Tap reaches the rate lane", tap(plot, x, before));
                Commands first = new Commands();
                plot.draw(first);
                String firstValue = format.format(page.getSegments().get(0).chart.get(1).total) + " " + unit;
                assertTrue("Timestamp before midnight: " + first.texts.size(), containsText(first, "23:59:59"));
                assertTrue("Mean rate before midnight: " + firstValue, containsText(first, firstValue));
                plot.rates().clearPoint();
                float after = plot.probeY(2);
                assertTrue("Row at midnight must be on screen", after >= 0);
                assertTrue("Second tap reaches the rate lane", tap(plot, x, after));
                Commands second = new Commands();
                plot.draw(second);
                String secondValue = format.format(page.getSegments().get(0).chart.get(2).total) + " " + unit;
                assertTrue("Timestamp at midnight", containsText(second, "00:00:00"));
                assertTrue("Mean rate at midnight: " + secondValue, containsText(second, secondValue));
                assertFalse("Previous probe value must be cleared", containsText(second, firstValue));
            } finally {
                plot.rates().clearPoint();
            }
        });
    }

    @Test public void probeLabelsChannelRangeAndSingleEdgeOnDifferentChannelGrids() throws Exception {
        SpectrogramUIViewState ui = SpectrogramUIViewState.instance;
        boolean hidden = ui.hideLast;
        try {
            ui.hideLast = false;
            Calendar clock = Calendar.getInstance();
            clock.clear();
            clock.set(2026, Calendar.DECEMBER, 15, 0, 0, 0);
            long midnight = clock.getTimeInMillis();
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.addWindowSegment(Uri.EMPTY, 8, 0, "A");
            data.addBin(1, new long[2048], 1, new double[]{1, .5}, midnight - 1000, midnight,
                    RowTelemetry.EMPTY, Double.NaN, Double.NaN, false, 1, null, 0, 0, 0);
            data.addWindowSegment(Uri.EMPTY, 8, 0, "B");
            data.addBin(1, new long[1024], 1, new double[0], midnight + 60000, midnight + 61000,
                    RowTelemetry.EMPTY, Double.NaN, Double.NaN, false, 1, null, 0, 0, 0);
            data.addWindowSegment(Uri.EMPTY, 8, 0, "C");
            data.addBin(1, new long[5], 1, new double[]{10, 2}, 0, 0,
                    RowTelemetry.EMPTY, Double.NaN, Double.NaN, false, 1, null, 0, 0, 0);
            AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
            java.text.DecimalFormat number = new java.text.DecimalFormat("0.##");
            java.text.DecimalFormat rate = new java.text.DecimalFormat("0.###");
            String kev = app.getString(R.string.spg_kev);
            String channel = app.getString(R.string.spg_channel);
            String cps = app.getString(R.string.water_cps);
            java.util.Locale locale = java.util.Locale.getDefault();
            java.util.TimeZone zone = java.util.TimeZone.getDefault();

            double[] scale = {0, 1};
            SpectrogramRangeExporter.Sum background = new SpectrogramRangeExporter.Sum();
            background.add(new long[]{4, 4, 5}, 1000000, 1000, scale, "A");
            SpectrogramProjection difference = new SpectrogramProjection(1, background, 0, 0);
            SpectrogramProbe wide = new SpectrogramProbe(app, page, page.atRow(0), 1, 4, 1,
                    difference, 1.25f, 7.5);
            assertEquals(app.getString(R.string.probe_one, 1, page.totalRows()), wide.rows);
            java.text.SimpleDateFormat crossing = new java.text.SimpleDateFormat("dd.MM HH:mm:ss", locale);
            crossing.setTimeZone(zone);
            assertEquals(crossing.format(new java.util.Date(midnight - 1000)) + "–"
                    + crossing.format(new java.util.Date(midnight)), wide.stamp);
            assertEquals(number.format(5) + "–" + number.format(8.5) + " " + kev, wide.band);
            assertTrue(wide.rates, wide.rates.contains(app.getString(R.string.probe_diff)));
            assertTrue(wide.rates, wide.rates.contains(rate.format(1.25)));
            assertTrue(wide.rates, wide.rates.contains(rate.format(7.5)));
            assertTrue(wide.rates, wide.rates.contains(cps));

            SpectrogramProbe narrow = new SpectrogramProbe(app, page, page.atRow(1), 1, 4, 1,
                    SpectrogramProjection.PEAKS, 3.5f, 12.25);
            assertEquals(app.getString(R.string.probe_one, 2, page.totalRows()), narrow.rows);
            java.text.SimpleDateFormat clockOnly = new java.text.SimpleDateFormat("HH:mm:ss", locale);
            clockOnly.setTimeZone(zone);
            assertEquals(clockOnly.format(new java.util.Date(midnight + 60000)) + "–"
                    + clockOnly.format(new java.util.Date(midnight + 61000)), narrow.stamp);
            assertEquals(number.format(4) + "–" + number.format(7) + " " + channel, narrow.band);
            assertTrue(narrow.rates, narrow.rates.contains(app.getString(R.string.probe_max)));
            assertTrue(narrow.rates, narrow.rates.contains(rate.format(3.5)));
            assertTrue(narrow.rates, narrow.rates.contains(cps));

            SpectrogramProbe single = new SpectrogramProbe(app, page, page.atRow(2), 1, 4, 1,
                    SpectrogramProjection.ORIGINAL, 2, 3);
            assertEquals(app.getString(R.string.probe_one, 3, page.totalRows()), single.rows);
            assertEquals(single.rows, single.stamp);
            assertEquals(number.format(18) + " " + kev, single.band);
            assertTrue(single.rates, single.rates.contains(app.getString(R.string.probe_cell)));
            assertTrue(single.rates, single.rates.contains(rate.format(2)));
            assertTrue(single.rates, single.rates.contains(cps));
        } finally {
            ui.hideLast = hidden;
        }
    }

    private static boolean tap(AtomSpectraSpectrogramPreviewView view, float x, float y) {
        return touch(view, 1000L, 1000L, MotionEvent.ACTION_DOWN, x, y)
                && touch(view, 1000L, 1020L, MotionEvent.ACTION_UP, x, y);
    }

    private static boolean touch(android.view.View view, long downTime, long eventTime,
                                 int action, float x, float y) {
        MotionEvent event = MotionEvent.obtain(downTime, eventTime, action, x, y, 0);
        try {
            return view.dispatchTouchEvent(event);
        } finally {
            event.recycle();
        }
    }

    private static boolean touchTwo(android.view.View view, long downTime, long eventTime,
                                    int action, float x0, float y0, float x1, float y1) {
        MotionEvent event = twoPointer(downTime, eventTime, action, x0, y0, x1, y1);
        try {
            return view.dispatchTouchEvent(event);
        } finally {
            event.recycle();
        }
    }

    private static MotionEvent twoPointer(long downTime, long eventTime, int action,
                                          float x0, float y0, float x1, float y1) {
        MotionEvent.PointerProperties[] properties = {
                new MotionEvent.PointerProperties(), new MotionEvent.PointerProperties()
        };
        properties[0].id = 0;
        properties[0].toolType = MotionEvent.TOOL_TYPE_FINGER;
        properties[1].id = 1;
        properties[1].toolType = MotionEvent.TOOL_TYPE_FINGER;
        MotionEvent.PointerCoords[] coords = {
                new MotionEvent.PointerCoords(), new MotionEvent.PointerCoords()
        };
        coords[0].x = x0; coords[0].y = y0; coords[0].pressure = 1f; coords[0].size = 1f;
        coords[1].x = x1; coords[1].y = y1; coords[1].pressure = 1f; coords[1].size = 1f;
        return MotionEvent.obtain(downTime, eventTime, action, 2, properties, coords,
                0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
    }

    private static float[] previewPlot(AtomSpectraSpectrogramPreviewView view) {
        Commands commands = new Commands();
        view.draw(commands);
        float[] bounds = {-1f, -1f, -1f, -1f};
        for (Line line : commands.lines) {
            if (line.color != 0xFF707070) continue;
            if (line.x == line.x2 && line.y < line.y2) {
                bounds[0] = line.x;
                bounds[2] = line.y;
                bounds[3] = line.y2;
            } else if (line.y == line.y2 && line.x < line.x2) {
                bounds[1] = line.x2;
            }
        }
        return bounds;
    }

    private static float probeLineX(Commands commands) {
        for (Line line : commands.lines) {
            if (line.color == Color.WHITE && line.x == line.x2) return line.x;
        }
        return -1f;
    }

    @Test public void previewInspectionCoversBackgroundOnlyMissingReferenceAndCompositeReadings() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramPreviewView view = new AtomSpectraSpectrogramPreviewView(app);
            view.layout(0, 0, dp(520), dp(240));
            view.setStyle(false, false);
            String cps = app.getString(R.string.water_cps);
            String channel = app.getString(R.string.spg_channel);
            String kev = app.getString(R.string.spg_kev);
            double[] background = {10, 20, 30};
            int[] channels = {2, 5, 9};
            view.setSpectra(background, null, null, channels);
            view.setVisibleChannelRange(1, 1);
            view.setInteractive(true);
            assertTrue(tap(view, dp(400), dp(120)));
            view.setInteractive(false);
            view.inspectPoint();
            Commands backgroundOnly = new Commands();
            view.draw(backgroundOnly);
            String expected = app.getString(R.string.water_reading,
                    AtomSpectraSpectrogramPreviewView.formatTick(channels[1]), channel,
                    AtomSpectraSpectrogramPreviewView.formatTick(background[1]), cps);
            assertTrue("Background-only marker", containsText(backgroundOnly, expected));
            assertEquals(1, backgroundOnly.circles);

            double[] signal = {3, 7, 2};
            int[] grid = {0, 1, 2};
            view.setMode(SpectrogramComparison.Mode.BACKGROUND);
            view.setVisibleChannelRange(0, 2);
            view.setSpectra(background, signal, null, grid);
            view.inspectPoint();
            Commands backgroundMode = new Commands();
            view.draw(backgroundMode);
            expected = app.getString(R.string.water_reading,
                    AtomSpectraSpectrogramPreviewView.formatTick(grid[1]), channel,
                    AtomSpectraSpectrogramPreviewView.formatTick(background[1]), cps);
            assertTrue("BACKGROUND ignores foreground for the reading", containsText(backgroundMode, expected));

            double[] energies = {1.25, 2.5, 7.5};
            view.setMode(SpectrogramComparison.Mode.OVERLAY);
            view.setVisibleChannelRange(0, 2);
            view.setSpectra(background, signal, energies, grid);
            view.inspectPoint();
            String pair = app.getString(R.string.water_values,
                    AtomSpectraSpectrogramPreviewView.formatTick(signal[1]),
                    AtomSpectraSpectrogramPreviewView.formatTick(background[1]));
            expected = app.getString(R.string.water_reading,
                    AtomSpectraSpectrogramPreviewView.formatTick(energies[1]), kev, pair, cps);
            view.setStyle(false, true);
            Commands overlayBars = new Commands();
            view.draw(overlayBars);
            assertTrue(overlayBars.barBatches > 0);
            assertTrue("Composite foreground/background reading", containsText(overlayBars, expected));
            view.setStyle(false, false);

            view.setMode(SpectrogramComparison.Mode.DIFFERENCE);
            view.setVisibleChannelRange(0, 2);
            view.setSpectra(background, signal, null, grid);
            view.inspectPoint();
            Commands difference = new Commands();
            view.draw(difference);
            expected = app.getString(R.string.water_reading,
                    AtomSpectraSpectrogramPreviewView.formatTick(grid[1]), channel,
                    AtomSpectraSpectrogramPreviewView.formatTick(signal[1] - background[1]), cps);
            assertTrue("Signed difference reading", containsText(difference, expected));

            view.setSpectra(null, signal, null, grid);
            view.inspectPoint();
            Commands signalOnly = new Commands();
            view.draw(signalOnly);
            expected = app.getString(R.string.water_reading,
                    AtomSpectraSpectrogramPreviewView.formatTick(grid[1]), channel,
                    AtomSpectraSpectrogramPreviewView.formatTick(signal[1]), cps);
            assertTrue("Missing baseline falls back to the foreground", containsText(signalOnly, expected));

            view.setMode(SpectrogramComparison.Mode.OVERLAY);
            view.setVisibleChannelRange(0, 2);
            view.setSpectra(background, signal, null, grid);
            view.setReferenceUnavailable();
            view.inspectPoint();
            Commands missing = new Commands();
            view.draw(missing);
            assertTrue(containsText(missing, app.getString(R.string.event_no_data)));
            assertTrue(missing.lines.stream().noneMatch(line -> line.color == Color.WHITE && line.x == line.x2));

            view.setMode(SpectrogramComparison.Mode.SLICE);
            view.setVisibleChannelRange(1, 1);
            view.inspectPoint();
            Commands slice = new Commands();
            view.draw(slice);
            expected = app.getString(R.string.water_reading,
                    AtomSpectraSpectrogramPreviewView.formatTick(grid[1]), channel,
                    AtomSpectraSpectrogramPreviewView.formatTick(signal[1]), cps);
            assertTrue("Slice remains inspectable without a reference", containsText(slice, expected));
            assertEquals(1, slice.circles);

            view.setMode(SpectrogramComparison.Mode.OVERLAY);
            view.showStatus("no rows");
            view.inspectPoint();
            Commands status = new Commands();
            view.draw(status);
            assertTrue(containsText(status, "no rows"));
            assertEquals(1, status.texts.size());

            view.setSpectra(null, null, null, null);
            view.inspectPoint();
            Commands blank = new Commands();
            view.draw(blank);
            assertTrue(blank.lines.isEmpty());
            assertTrue(blank.texts.isEmpty());

            double[] shortBackground = {4, 8};
            double[] longSignal = {1, 2, 3, 6};
            int[] shortGrid = {0, 1, 2, 3};
            view.setMode(SpectrogramComparison.Mode.OVERLAY);
            view.setVisibleChannelRange(0, 3);
            view.setSpectra(shortBackground, longSignal, null, shortGrid);
            Commands unevenWide = new Commands();
            view.draw(unevenWide);
            assertTrue(unevenWide.paths >= 4);
            view.setVisibleChannelRange(3, 3);
            Commands uneven = new Commands();
            view.draw(uneven);
            assertEquals(1, uneven.circles);
            view.setMode(SpectrogramComparison.Mode.SLICE);
            view.inspectPoint();
            Commands unevenSlice = new Commands();
            view.draw(unevenSlice);
            expected = app.getString(R.string.water_reading,
                    AtomSpectraSpectrogramPreviewView.formatTick(shortGrid[3]), channel,
                    AtomSpectraSpectrogramPreviewView.formatTick(longSignal[3]), cps);
            assertTrue("Longer signal remains inspectable in SLICE", containsText(unevenSlice, expected));

            double[] left = {3, 4};
            double[] right = {1};
            assertThrows(IllegalArgumentException.class,
                    () -> AtomSpectraSpectrogramPreviewView.subtract(left, right));
            assertArrayEquals(new double[]{3, 4}, left, 0);
            assertArrayEquals(new double[]{1}, right, 0);
        });
    }

    @Test public void shortBackgroundUsesItsOwnProbeAndZoomRange() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramPreviewView view = new AtomSpectraSpectrogramPreviewView(app);
            view.layout(0, 0, dp(520), dp(240));
            view.setSpectra(new double[]{4, 8}, new double[]{1, 2, 3, 6}, null, new int[]{0, 1, 2, 3});
            view.setMode(SpectrogramComparison.Mode.BACKGROUND);
            view.setVisibleChannelRange(0, 3);
            view.inspectPoint();
            Commands background = new Commands();
            view.draw(background);
            assertTrue(containsText(background, app.getString(R.string.water_reading,
                    "1", app.getString(R.string.spg_channel), "8", app.getString(R.string.water_cps))));
            assertEquals(2, view.zoomWidth());
            view.setMode(SpectrogramComparison.Mode.SLICE);
            assertEquals(4, view.zoomWidth());
        });
    }

    @Test public void overlayReadsOnlyThePresentChannelAndRejectsAnUnequalDifference() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramPreviewView view = new AtomSpectraSpectrogramPreviewView(app);
            view.layout(0, 0, dp(520), dp(240));
            view.setSpectra(new double[]{4, 8}, new double[]{1, 2, 3, 6}, null, new int[]{0, 1, 2, 3});
            view.setMode(SpectrogramComparison.Mode.OVERLAY);
            view.setVisibleChannelRange(3, 3);
            view.inspectPoint();
            Commands overlay = new Commands();
            view.draw(overlay);
            assertTrue(containsText(overlay, app.getString(R.string.water_reading,
                    "3", app.getString(R.string.spg_channel), "6", app.getString(R.string.water_cps))));
            assertFalse(view.canCombine());
            view.setMode(SpectrogramComparison.Mode.DIFFERENCE);
            view.inspectPoint();
            Commands unavailable = new Commands();
            view.draw(unavailable);
            assertTrue(containsText(unavailable, app.getString(R.string.event_no_data)));
            assertEquals(0, unavailable.paths);
            view.setSpectra(new double[]{1, 2, 3, 4}, new double[]{1, 2, 3, 6}, null, new int[]{0, 1, 2, 3});
            assertTrue(view.canCombine());
            view.inspectPoint();
            Commands restored = new Commands();
            view.draw(restored);
            assertTrue(containsText(restored, app.getString(R.string.water_reading,
                    "3", app.getString(R.string.spg_channel), "2", app.getString(R.string.water_cps))));
        });
    }

    @Test public void hiddenThirdChannelDoesNotAbsorbTheFirstBackwardPan() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramPreviewView view = new AtomSpectraSpectrogramPreviewView(app);
            view.layout(0, 0, dp(500), dp(260));
            view.setInteractive(true);
            view.hideLastRawChannel(true);
            view.setSpectra(null, new double[]{7, 11, 900}, null, new int[]{0, 1, 2});
            view.restoreZoom(1, 3, 1, 1);
            float[] bounds = previewPlot(view);
            float y = dp(90);
            for (int pass = 0; pass < 2; pass++) {
                long time = 1000 + pass * 100;
                assertTrue(touch(view, time, time, MotionEvent.ACTION_DOWN, bounds[1], y));
                assertTrue(touch(view, time, time + 10, MotionEvent.ACTION_UP, bounds[0], y));
                assertEquals(1, view.zoomFirst());
                if (pass == 1) view.restoreZoom(view.zoomFirst(), 3, view.zoomWidth(), view.zoomVertical());
                assertTrue(touch(view, time + 20, time + 20, MotionEvent.ACTION_DOWN, bounds[0], y));
                assertTrue(touch(view, time + 20, time + 30, MotionEvent.ACTION_UP, bounds[1], y));
                assertEquals("return pan " + pass, 0, view.zoomFirst());
                assertEquals(1, view.zoomWidth());
            }
        });
    }

    @Test public void singleChannelComparisonRetainsARealWidthAfterLargePinch() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramPreviewView view = new AtomSpectraSpectrogramPreviewView(app);
            view.layout(0, 0, dp(500), dp(260));
            view.setInteractive(true);
            view.setSpectra(null, new double[]{7}, null, new int[]{5});
            SpectrogramZoomTest.pinch(view, false, true, () -> {}, () -> {});
            float gain = view.zoomVertical();
            assertTrue(gain > 1);
            SpectrogramZoomTest.pinch(view, true, true, () -> {}, () -> {});
            assertEquals(1, view.zoomWidth());
            assertEquals(-1, view.zoomFirst());
            assertEquals(gain, view.zoomVertical(), 0);
            view.inspectPoint();
            Commands channel = new Commands();
            view.draw(channel);
            assertTrue(containsText(channel, app.getString(R.string.water_reading, "5",
                    app.getString(R.string.spg_channel), "7", app.getString(R.string.water_cps))));
        });
    }

    @Test public void nonBinaryChannelGridRestoresFirstAndLastProbeWithoutRoundingOutwards() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramPreviewView view = new AtomSpectraSpectrogramPreviewView(app);
            view.layout(0, 0, dp(500), dp(260));
            view.setInteractive(true);
            view.setOnClickListener(v -> view.inspectPoint());
            double[] signal = new double[1000];
            java.util.Arrays.fill(signal, 3);
            view.setSpectra(null, signal, null, null);
            // Fractions such as 0.251f cannot be represented exactly.
            for (int first : new int[]{1, 21, 127, 249, 251, 253, 501, 503, 507, 511, 513}) {
                view.restoreZoom(first, signal.length, 2, 1);
                for (int edge = 0; edge <= 1; edge++) {
                    int channel = first + edge;
                    assertTrue(tap(view, edge == 0 ? 1 : view.getWidth() - 1, dp(100)));
                    Commands marked = new Commands();
                    view.draw(marked);
                    assertTrue("channel " + channel, containsText(marked, app.getString(R.string.water_reading,
                            Integer.toString(channel), app.getString(R.string.spg_channel), "3",
                            app.getString(R.string.water_cps))));
                }
            }
        });
    }

    @Test public void previewPanUsesReleaseBeyondSlopEvenWithoutALargeMoveEvent() throws Exception {
        checkFinalPan(false);
    }

    @Test public void previewPanReturningOnlyOnReleaseRestoresTheAxisWithoutOpeningAProbe() throws Exception {
        checkFinalPan(true);
    }

    private void checkFinalPan(boolean returnOnRelease) throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramPreviewView view = new AtomSpectraSpectrogramPreviewView(app);
            view.layout(0, 0, dp(600), dp(300));
            view.setSpectra(null, new double[1024], null, null);
            view.setInteractive(true);
            view.setOnClickListener(v -> view.inspectPoint());
            view.restoreZoom(256, 1024, 512, 1);
            float[] bounds = previewPlot(view);
            float x = dp(300), y = dp(130), delta = (bounds[1] - bounds[0]) / 4;
            assertTrue(touch(view, 1000, 1000, MotionEvent.ACTION_DOWN, x, y));
            assertTrue(touch(view, 1000, 1020, MotionEvent.ACTION_MOVE, x + (returnOnRelease ? delta : dp(2)), y));
            assertEquals(returnOnRelease ? 128 : 256, view.zoomFirst());
            assertTrue(touch(view, 1000, 1040, MotionEvent.ACTION_UP, returnOnRelease ? x : x + delta, y));
            assertEquals(returnOnRelease ? 256 : 128, view.zoomFirst());
            assertEquals(512, view.zoomWidth());
            Commands released = new Commands();
            view.draw(released);
            assertEquals(-1f, probeLineX(released), 0);
        });
    }

    @Test public void previewDragReturningToItsOriginDoesNotProduceAProbeTap() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramPreviewView view = new AtomSpectraSpectrogramPreviewView(app);
            view.layout(0, 0, dp(600), dp(300));
            view.setSpectra(null, new double[1024], null, null);
            view.setInteractive(true);
            view.setOnClickListener(v -> view.inspectPoint());
            view.restoreZoom(256, 1024, 512, 1);
            float x = dp(300), y = dp(130);
            assertTrue(touch(view, 1000, 1000, MotionEvent.ACTION_DOWN, x, y));
            assertTrue(touch(view, 1000, 1020, MotionEvent.ACTION_MOVE, x + dp(100), y));
            assertTrue(view.zoomFirst() < 256);
            assertTrue(touch(view, 1000, 1040, MotionEvent.ACTION_MOVE, x, y));
            assertTrue(touch(view, 1000, 1060, MotionEvent.ACTION_UP, x, y));
            assertEquals(256, view.zoomFirst());
            Commands dragged = new Commands();
            view.draw(dragged);
            assertEquals("a pan is not a tap", -1f, probeLineX(dragged), 0);
            assertTrue(tap(view, x, y));
            Commands tapped = new Commands();
            view.draw(tapped);
            assertTrue(probeLineX(tapped) > 0);
        });
    }

    @Test public void previewTapWithinSlopDoesNotPanBeforeReportingTheChannel() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramPreviewView view = new AtomSpectraSpectrogramPreviewView(app);
            view.layout(0, 0, dp(600), dp(300));
            view.setSpectra(null, new double[8192], null, null);
            view.setInteractive(true);
            view.setOnClickListener(v -> view.inspectPoint());
            view.restoreZoom(2048, 8192, 4096, 1);
            float x = dp(300), y = dp(130);
            assertTrue(touch(view, 1000, 1000, MotionEvent.ACTION_DOWN, x, y));
            assertTrue(touch(view, 1000, 1020, MotionEvent.ACTION_MOVE, x + dp(2), y));
            assertTrue(touch(view, 1000, 1040, MotionEvent.ACTION_UP, x + dp(2), y));
            assertEquals(2048, view.zoomFirst());
            Commands tapped = new Commands();
            view.draw(tapped);
            assertEquals(x + dp(2), probeLineX(tapped), 1f);
            assertTrue(touch(view, 2000, 2000, MotionEvent.ACTION_DOWN, x, y));
            assertTrue(touch(view, 2000, 2020, MotionEvent.ACTION_MOVE, x, y + dp(10)));
            assertTrue(touch(view, 2000, 2040, MotionEvent.ACTION_UP, x, y + dp(10)));
            Commands moved = new Commands();
            view.draw(moved);
            assertEquals(-1f, probeLineX(moved), 0);
            assertEquals(2048, view.zoomFirst());
        });
    }

    @Test public void previewDistinguishesSmallNegativeRatesFromZeroInTheDifferenceProbe() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramPreviewView view = new AtomSpectraSpectrogramPreviewView(app);
            view.layout(0, 0, dp(600), dp(300));
            view.setMode(SpectrogramComparison.Mode.DIFFERENCE);
            view.setVisibleChannelRange(0, 2);
            view.setSpectra(new double[]{0, .0005, 0}, new double[]{0, 0, 0}, null, new int[]{0, 1, 2});
            view.inspectPoint();
            Commands negative = new Commands();
            view.draw(negative);
            String units = app.getString(R.string.water_cps);
            String channel = app.getString(R.string.spg_channel);
            String signed = new java.text.DecimalFormat("0.##E0").format(-.0005);
            assertTrue(containsText(negative, app.getString(R.string.water_reading, "1", channel, signed, units)));
            assertTrue(containsText(negative, "−" + new java.text.DecimalFormat("0.##E0").format(.0005)));
            view.setSpectra(new double[]{0, .0005, 0}, new double[]{0, .0005, 0}, null, new int[]{0, 1, 2});
            view.inspectPoint();
            Commands zero = new Commands();
            view.draw(zero);
            assertTrue(containsText(zero, app.getString(R.string.water_reading, "1", channel, "0", units)));
        });
    }

    @Test public void previewTouchMovesAndClearsProbeAtTheReleasedChannel() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramPreviewView view = new AtomSpectraSpectrogramPreviewView(app);
            view.layout(0, 0, dp(600), dp(300));
            view.setStyle(false, false);
            double[] signal = new double[64];
            int[] channels = new int[64];
            for (int i = 0; i < signal.length; i++) {
                signal[i] = i + 1.5;
                channels[i] = 3 * i + 2;
            }
            view.setSpectra(null, signal, null, channels);
            float[] plot = previewPlot(view);
            float left = plot[0], right = plot[1], top = plot[2], bottom = plot[3];
            assertTrue(left >= 0 && right > left && bottom > top);

            assertFalse(touch(view, 1000L, 1000L, MotionEvent.ACTION_DOWN, left + dp(10), top + dp(10)));
            assertFalse(touch(view, 1000L, 1020L, MotionEvent.ACTION_UP, left + dp(10), top + dp(10)));

            view.setInteractive(true);
            float width = right - left;
            float y = (top + bottom) * .5f;
            float x = left + width * .25f;
            float from = x + dp(16);
            int expectedIndex = Math.round(.25f * (signal.length - 1));
            assertTrue(touch(view, 2000L, 2000L, MotionEvent.ACTION_DOWN, from, y));
            assertTrue(touch(view, 2000L, 2010L, MotionEvent.ACTION_MOVE, x, y));
            assertTrue(touch(view, 2000L, 2020L, MotionEvent.ACTION_UP, x, y));
            view.inspectPoint();
            Commands marked = new Commands();
            view.draw(marked);
            float snappedX = left + expectedIndex / (float) (signal.length - 1) * width;
            assertEquals(snappedX, probeLineX(marked), .05f);
            String cps = app.getString(R.string.water_cps);
            String expectedReading = app.getString(R.string.water_reading,
                    AtomSpectraSpectrogramPreviewView.formatTick(channels[expectedIndex]),
                    app.getString(R.string.spg_channel),
                    AtomSpectraSpectrogramPreviewView.formatTick(signal[expectedIndex]), cps);
            assertTrue(containsText(marked, expectedReading));

            float rightTapX = left + width * .7f;
            assertTrue(touch(view, 2100L, 2100L, MotionEvent.ACTION_DOWN, rightTapX, y));
            Commands cleared = new Commands();
            view.draw(cleared);
            assertEquals(-1f, probeLineX(cleared), 0f);
            assertFalse(containsText(cleared, expectedReading));
            assertTrue(touch(view, 2100L, 2120L, MotionEvent.ACTION_UP, rightTapX, y));
            view.inspectPoint();
            Commands centered = new Commands();
            view.draw(centered);
            int centerIndex = Math.round(.5f * (signal.length - 1));
            float centerX = left + centerIndex / (float) (signal.length - 1) * width;
            assertEquals(centerX, probeLineX(centered), .05f);
            expectedReading = app.getString(R.string.water_reading,
                    AtomSpectraSpectrogramPreviewView.formatTick(channels[centerIndex]),
                    app.getString(R.string.spg_channel),
                    AtomSpectraSpectrogramPreviewView.formatTick(signal[centerIndex]), cps);
            assertTrue(containsText(centered, expectedReading));
        });
    }

    @Test public void previewPinchPanAndZoomKeepMarkerOnTheVisibleChannel() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramPreviewView view = new AtomSpectraSpectrogramPreviewView(app);
            view.layout(0, 0, dp(600), dp(300));
            view.setStyle(false, false);
            view.setInteractive(true);
            int n = 64;
            double[] signal = new double[n];
            int[] channels = new int[n];
            for (int i = 0; i < n; i++) {
                signal[i] = i + 1;
                channels[i] = i + 2;
            }
            view.setSpectra(null, signal, null, channels);
            float[] plot = previewPlot(view);
            float left = plot[0], right = plot[1], top = plot[2], bottom = plot[3];
            float width = right - left;
            assertTrue(left >= 0 && width > 0 && bottom > top);
            assertEquals(-1, view.zoomFirst());
            assertEquals(n, view.zoomWidth());
            assertEquals(1f, view.zoomVertical(), 0f);

            long horizontalDown = 3000L;
            float x0 = left + width * .30f, x1 = left + width * .55f;
            float y0 = top + dp(40), y1 = top + dp(60);
            assertTrue(touch(view, horizontalDown, horizontalDown, MotionEvent.ACTION_DOWN, x0, y0));
            assertTrue(touchTwo(view, horizontalDown, horizontalDown + 10L,
                    MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                    x0, y0, x1, y1));
            assertTrue(touchTwo(view, horizontalDown, horizontalDown + 20L, MotionEvent.ACTION_MOVE,
                    x0, y0, x1, y1));
            assertEquals(n, view.zoomWidth());
            assertEquals(1f, view.zoomVertical(), 0f);
            float x1Wide = x1 + width * .40f;
            assertTrue(touchTwo(view, horizontalDown, horizontalDown + 30L, MotionEvent.ACTION_MOVE,
                    x0, y0, x1Wide, y1));
            int padding = (int) (14 * android.content.res.Resources.getSystem().getDisplayMetrics().density);
            float factor = (x1Wide - x0 + padding) / (x1 - x0 + padding);
            float span = Math.max(1f / 1024f, Math.min(1f, 1f / factor));
            float focus = Math.max(0f, Math.min(1f, (((x0 + x1) * .5f) - left) / width));
            float zoomedLeft = Math.max(0f, Math.min(1f - span, (1f - span) * focus));
            assertEquals(Math.round(span * n), view.zoomWidth());
            assertEquals(Math.round(zoomedLeft * n), view.zoomFirst());
            assertEquals(1f, view.zoomVertical(), 0f);
            assertTrue(touchTwo(view, horizontalDown, horizontalDown + 40L,
                    MotionEvent.ACTION_POINTER_UP | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                    x0, y0, x1Wide, y1));
            assertTrue(touch(view, horizontalDown, horizontalDown + 50L, MotionEvent.ACTION_UP, x0, y0));
            int horizontalWidth = view.zoomWidth();
            int horizontalFirst = view.zoomFirst();

            long verticalDown = 4000L;
            float vx0 = left + width * .30f, vx1 = left + width * .55f;
            float vy0 = top + dp(40), vy1 = top + dp(60);
            assertTrue(touch(view, verticalDown, verticalDown, MotionEvent.ACTION_DOWN, vx0, vy0));
            assertTrue(touchTwo(view, verticalDown, verticalDown + 10L,
                    MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                    vx0, vy0, vx1, vy1));
            float vy1Tall = vy1 + dp(130);
            assertTrue(touchTwo(view, verticalDown, verticalDown + 20L, MotionEvent.ACTION_MOVE,
                    vx0, vy0, vx1, vy1Tall));
            float verticalFactor = (vy1Tall - vy0 + padding) / (vy1 - vy0 + padding);
            float expectedVertical = Math.max(.25f, Math.min(32f, verticalFactor));
            assertEquals(expectedVertical, view.zoomVertical(), .0001f);
            assertEquals(horizontalWidth, view.zoomWidth());
            assertEquals(horizontalFirst, view.zoomFirst());
            assertTrue(touchTwo(view, verticalDown, verticalDown + 30L,
                    MotionEvent.ACTION_POINTER_UP | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                    vx0, vy0, vx1, vy1Tall));
            assertTrue(touch(view, verticalDown, verticalDown + 40L, MotionEvent.ACTION_UP, vx0, vy0));

            long panDown = 5000L;
            float panStart = left + width * .80f;
            float panEnd = panStart + width;
            float panY = (top + bottom) * .5f;
            assertTrue(touch(view, panDown, panDown, MotionEvent.ACTION_DOWN, panStart, panY));
            assertTrue(touch(view, panDown, panDown + 10L, MotionEvent.ACTION_MOVE, panEnd, panY));
            assertEquals(0, view.zoomFirst());
            assertEquals(horizontalWidth, view.zoomWidth());
            assertTrue(touch(view, panDown, panDown + 20L, MotionEvent.ACTION_UP, panEnd, panY));

            view.restoreZoom(8, n, 32, 4f);
            assertEquals(8, view.zoomFirst());
            assertEquals(32, view.zoomWidth());
            assertEquals(4f, view.zoomVertical(), 0f);
            long markTime = 6000L;
            float centerX = left + width * .5f;
            float centerY = (top + bottom) * .5f;
            assertTrue(touch(view, markTime, markTime, MotionEvent.ACTION_DOWN, centerX, centerY));
            assertTrue(touch(view, markTime, markTime + 20L, MotionEvent.ACTION_UP, centerX, centerY));
            view.inspectPoint();
            Commands marked = new Commands();
            view.draw(marked);
            int expectedIndex = 24;
            float expectedMarker = left + (expectedIndex - 8) / 31f * width;
            assertEquals(expectedMarker, probeLineX(marked), .05f);
            String cps = app.getString(R.string.water_cps);
            String expectedReading = app.getString(R.string.water_reading,
                    AtomSpectraSpectrogramPreviewView.formatTick(channels[expectedIndex]),
                    app.getString(R.string.spg_channel),
                    AtomSpectraSpectrogramPreviewView.formatTick(signal[expectedIndex]), cps);
            assertTrue(containsText(marked, expectedReading));

            view.resetZoom();
            assertEquals(-1, view.zoomFirst());
            assertEquals(n, view.zoomWidth());
            assertEquals(1f, view.zoomVertical(), 0f);
            Commands reset = new Commands();
            view.draw(reset);
            assertEquals(-1f, probeLineX(reset), 0f);
            view.restoreZoom(4, 0, 10, 3f);
            assertEquals(-1, view.zoomFirst());
            assertEquals(n, view.zoomWidth());
            assertEquals(1f, view.zoomVertical(), 0f);
        });
    }

    private static byte[] floatBytes(double value) {
        return java.nio.ByteBuffer.allocate(4).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                .putFloat((float) value).array();
    }

    private static RowTelemetry decodedRow(Integer provider, double altitude, double speed, double pressure) {
        java.util.Map<Integer, byte[]> fields = new java.util.LinkedHashMap<>();
        if (provider != null) fields.put(20, new byte[]{(byte) (int) provider});
        if (!Double.isNaN(altitude)) fields.put(16, floatBytes(altitude));
        if (!Double.isNaN(speed)) fields.put(17, floatBytes(speed));
        if (!Double.isNaN(pressure)) fields.put(18, floatBytes(pressure));
        return fields.isEmpty() ? RowTelemetry.EMPTY : RowTelemetry.decode(fields, true);
    }

    private static void addTelemetryBin(AtomSpectraSpectrogramData data, long start, RowTelemetry reading) {
        data.addBin(1, new long[]{2, 1}, 1, new double[]{0, 1}, start, start + 1000L,
                reading, Double.NaN, Double.NaN, false, 1, null, 0, 0, 0);
    }

    private static void listenToState(AtomSpectraSpectrogramView plot) {
        plot.setOnSpectrogramStateChangedListener(new AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener() {
            @Override public void onRowSelectionChanged() {}
            @Override public void onVisibleChannelsChanged(int first, int last) {}
        });
    }

    @Test public void probeShowsLastGroupSampleProviderNetworkUnknownNumericAndMissing() {
        try (androidx.test.core.app.ActivityScenario<AtomSpectraSpectrogram> screen =
                     androidx.test.core.app.ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            screen.onActivity(a -> {
                Calendar clock = Calendar.getInstance();
                clock.clear();
                clock.set(2026, Calendar.DECEMBER, 15, 12, 0, 0);
                long start = clock.getTimeInMillis();
                AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
                data.addWindowSegment(Uri.EMPTY, 8, 0, "test");
                RowTelemetry[] rows = {
                        decodedRow(1, Double.NaN, Double.NaN, Double.NaN),
                        decodedRow(5, Double.NaN, Double.NaN, Double.NaN),
                        decodedRow(1, Double.NaN, Double.NaN, Double.NaN),
                        decodedRow(2, Double.NaN, Double.NaN, Double.NaN),
                        decodedRow(2, Double.NaN, Double.NaN, Double.NaN),
                        decodedRow(1, Double.NaN, Double.NaN, Double.NaN),
                        decodedRow(6, Double.NaN, Double.NaN, Double.NaN),
                        decodedRow(7, Double.NaN, Double.NaN, Double.NaN),
                        decodedRow(2, Double.NaN, Double.NaN, Double.NaN),
                        decodedRow(7, Double.NaN, Double.NaN, Double.NaN),
                        decodedRow(1, Double.NaN, Double.NaN, Double.NaN),
                        decodedRow(0, Double.NaN, Double.NaN, Double.NaN),
                        decodedRow(2, Double.NaN, Double.NaN, Double.NaN),
                        decodedRow(7, Double.NaN, Double.NaN, Double.NaN),
                        decodedRow(null, 88.8, Double.NaN, Double.NaN)
                };
                for (int i = 0; i < rows.length; i++) addTelemetryBin(data, start + i * 1000L, rows[i]);
                AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
                String providerPrefix = a.getString(R.string.spg_provider) + " · ";
                String other = providerPrefix + a.getString(R.string.spg_other);
                String endSample = a.getString(R.string.spg_end_sample);

                SpectrogramProbe networkProbe = new SpectrogramProbe(a, page, page.atRow(0), 0, 1, 4,
                        SpectrogramProjection.ORIGINAL, 1, 2);
                assertEquals(0, networkProbe.first);
                assertEquals(3, networkProbe.last);
                List<String> networkLabels = describe(a, networkProbe);
                assertTrue(networkLabels.toString(), networkLabels.contains(
                        a.getString(R.string.spg_window_rows, 1, 4, page.totalRows())));
                assertTrue(networkLabels.toString(), networkLabels.contains(endSample));
                assertTrue(networkLabels.toString(), networkLabels.contains(
                        providerPrefix + a.getString(R.string.spg_network)));
                assertFalse(networkLabels.toString(), networkLabels.contains(providerPrefix + "GPS"));
                assertFalse(networkLabels.toString(), networkLabels.contains(other + " (5)"));

                SpectrogramProbe unknownProbe = new SpectrogramProbe(a, page, page.atRow(4), 0, 1, 4,
                        SpectrogramProjection.ORIGINAL, 1, 2);
                assertEquals(4, unknownProbe.first);
                assertEquals(7, unknownProbe.last);
                List<String> unknownLabels = describe(a, unknownProbe);
                assertTrue(unknownLabels.toString(), unknownLabels.contains(other + " (7)"));
                assertFalse(unknownLabels.toString(), unknownLabels.contains(
                        providerPrefix + a.getString(R.string.spg_network)));
                assertFalse(unknownLabels.toString(), unknownLabels.contains(other + " (6)"));

                SpectrogramProbe zeroProbe = new SpectrogramProbe(a, page, page.atRow(8), 0, 1, 4,
                        SpectrogramProjection.ORIGINAL, 1, 2);
                assertEquals(8, zeroProbe.first);
                assertEquals(11, zeroProbe.last);
                List<String> zeroLabels = describe(a, zeroProbe);
                assertTrue("Zero is a measured provider value: " + zeroLabels, zeroLabels.contains(other + " (0)"));
                assertFalse(zeroLabels.toString(), zeroLabels.contains(providerPrefix + "GPS"));
                assertFalse(zeroLabels.toString(), zeroLabels.contains(other + " (7)"));

                SpectrogramProbe missingProbe = new SpectrogramProbe(a, page, page.atRow(12), 0, 1, 4,
                        SpectrogramProjection.ORIGINAL, 1, 2);
                assertEquals(12, missingProbe.first);
                assertEquals(14, missingProbe.last);
                List<String> missingLabels = describe(a, missingProbe);
                assertTrue(missingLabels.toString(), missingLabels.contains(
                        a.getString(R.string.spg_window_rows, 13, 15, page.totalRows())));
                assertTrue(missingLabels.toString(), missingLabels.contains(endSample));
                assertFalse("Missing provider must not reuse an earlier group sample: " + missingLabels,
                        missingLabels.stream().anyMatch(t -> t.startsWith(providerPrefix)));
                assertTrue(missingLabels.toString(), missingLabels.contains(
                        a.getString(R.string.spg_alt) + " · "
                                + new java.text.DecimalFormat("0.0").format(88.8)));
                assertFalse(missingLabels.toString(), missingLabels.stream().anyMatch(t -> t.contains("NaN")));
            });
        }
    }

    @Test public void rateLanesReadTheLastSampleOfEachGroupForAltitudeSpeedAndPressure() throws Exception {
        onMain(() -> {
            Calendar clock = Calendar.getInstance();
            clock.clear();
            clock.set(2026, Calendar.DECEMBER, 15, 12, 0, 0);
            long start = clock.getTimeInMillis();
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.addWindowSegment(Uri.EMPTY, 8, 0, "test");
            RowTelemetry earlier = decodedRow(1, 10, 1, 900);
            RowTelemetry[] rows = {
                    earlier, earlier, earlier, decodedRow(2, 125.5, 10, 1013.25),
                    decodedRow(1, 400, 40, 800), decodedRow(1, 400, 40, 800),
                    decodedRow(1, 400, 40, 800), decodedRow(7, Double.NaN, 20, Double.NaN),
                    decodedRow(2, 222, 22, 922), decodedRow(2, 222, 22, 922),
                    decodedRow(null, Double.NaN, Double.NaN, Double.NaN)
            };
            for (int i = 0; i < rows.length; i++) addTelemetryBin(data, start + i * 1000L, rows[i]);
            SpectrogramUIViewState state = state();
            state.sbin = 4;
            state.chartMask = (1 << SpectrogramChartsView.ALT) | (1 << SpectrogramChartsView.SPEED);
            state.chartsFromZero = false;
            state.compactGaps = false;
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            listenToState(plot);
            int width = dp(650);
            draw(plot, data, state, width, dp(400));
            String[] units = app.getResources().getStringArray(R.array.side_units);
            java.text.DecimalFormat format = new java.text.DecimalFormat("0.###");
            float x = plot.getWidth() - dp(1);
            try {
                assertTrue("First group must be on screen", plot.probeY(0) >= 0);
                assertTrue("Tap reaches the altitude and speed lanes", tap(plot, x, plot.probeY(0)));
                Commands first = new Commands();
                plot.draw(first);
                assertTrue("Altitude from the group's last sample: " + first.texts, containsText(first,
                        format.format(125.5) + " " + units[SpectrogramChartsView.ALT]));
                assertTrue("Speed from the group's last sample: " + first.texts, containsText(first,
                        format.format(10.0 * 3.6) + " " + units[SpectrogramChartsView.SPEED]));
                assertFalse("Earlier altitude inside the group must not be used: " + first.texts, containsText(first,
                        format.format(10.0) + " " + units[SpectrogramChartsView.ALT]));

                plot.rates().clearPoint();
                assertTrue("Middle group must be on screen", plot.probeY(4) >= 0);
                assertTrue("Tap reaches the middle group", tap(plot, x, plot.probeY(4)));
                Commands middle = new Commands();
                plot.draw(middle);
                assertTrue("Missing altitude at the last sample: " + middle.texts, containsText(middle,
                        "— " + units[SpectrogramChartsView.ALT]));
                assertTrue("Speed from the middle group's last sample: " + middle.texts, containsText(middle,
                        format.format(20.0 * 3.6) + " " + units[SpectrogramChartsView.SPEED]));
                assertFalse("Earlier measured altitude inside the group must not fill a missing last sample: "
                        + middle.texts, containsText(middle, format.format(400.0) + " " + units[SpectrogramChartsView.ALT]));

                plot.rates().clearPoint();
                assertTrue("Partial last group must be on screen", plot.probeY(8) >= 0);
                assertTrue("Tap reaches the partial last group", tap(plot, x, plot.probeY(8)));
                Commands last = new Commands();
                plot.draw(last);
                assertTrue("Missing altitude at the partial group's last sample: " + last.texts, containsText(last,
                        "— " + units[SpectrogramChartsView.ALT]));
                assertTrue("Missing speed at the partial group's last sample: " + last.texts, containsText(last,
                        "— " + units[SpectrogramChartsView.SPEED]));
                assertFalse("Earlier measured speed inside the group must not fill a missing last sample: "
                        + last.texts, containsText(last, format.format(22.0 * 3.6) + " " + units[SpectrogramChartsView.SPEED]));

                plot.rates().clearPoint();
                state.chartMask = (1 << SpectrogramChartsView.ALT) | (1 << SpectrogramChartsView.PRESS);
                draw(plot, data, state, width, dp(400));
                assertTrue("Tap reaches the altitude and pressure lanes", tap(plot, x, plot.probeY(0)));
                Commands pressure = new Commands();
                plot.draw(pressure);
                assertTrue("Pressure from the group's last sample: " + pressure.texts, containsText(pressure,
                        format.format(1013.25) + " " + units[SpectrogramChartsView.PRESS]));
                assertTrue("Altitude with pressure lanes: " + pressure.texts, containsText(pressure,
                        format.format(125.5) + " " + units[SpectrogramChartsView.ALT]));

                plot.rates().clearPoint();
                assertTrue("Tap reaches the missing pressure group", tap(plot, x, plot.probeY(4)));
                Commands missingPressure = new Commands();
                plot.draw(missingPressure);
                assertTrue("Missing pressure at the middle group's last sample: " + missingPressure.texts,
                        containsText(missingPressure, "— " + units[SpectrogramChartsView.PRESS]));
                assertFalse("Earlier measured pressure inside the group must not fill a missing last sample: "
                        + missingPressure.texts, containsText(missingPressure,
                        format.format(800.0) + " " + units[SpectrogramChartsView.PRESS]));
            } finally {
                plot.rates().clearPoint();
            }
        });
    }

    @Test public void rateLanesShowMissingWhenLastSampleOfEveryGroupLacksTelemetry() throws Exception {
        onMain(() -> {
            Calendar clock = Calendar.getInstance();
            clock.clear();
            clock.set(2026, Calendar.DECEMBER, 15, 12, 0, 0);
            long start = clock.getTimeInMillis();
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.addWindowSegment(Uri.EMPTY, 8, 0, "test");
            RowTelemetry[] rows = new RowTelemetry[11];
            for (int i = 0; i < rows.length; i++) rows[i] = decodedRow(2, 250, 30, 1000);
            for (int i : new int[]{3, 7, 10}) rows[i] = RowTelemetry.EMPTY;
            for (int i = 0; i < rows.length; i++) addTelemetryBin(data, start + i * 1000L, rows[i]);
            SpectrogramUIViewState state = state();
            state.sbin = 4;
            state.chartMask = (1 << SpectrogramChartsView.ALT) | (1 << SpectrogramChartsView.SPEED);
            state.chartsFromZero = false;
            state.compactGaps = false;
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            int width = dp(650);
            Commands drawn = draw(plot, data, state, width, dp(400));
            float density = app.getResources().getDisplayMetrics().density;
            int span = plot.rates().width - Math.round(7 * density);
            assertTrue("Two lanes need a positive width", span > 0);
            float left = width - span;
            int[] lanes = {SpectrogramChartsView.ALT, SpectrogramChartsView.SPEED};
            for (int j = 0; j < lanes.length; j++) {
                float mid = left + (j + .5f) * span / lanes.length;
                boolean missing = drawn.texts.stream().anyMatch(t -> t.text.equals("—")
                        && t.color == 0xffc2cdd2 && Math.abs(t.x - mid) <= .01f);
                assertTrue("Lane " + lanes[j] + " must show missing when every group ends without telemetry: "
                        + drawn.texts, missing);
            }
            assertEquals("Measured rows before each group's end must not create traces", 0, drawn.paths);
        });
    }

    @Test public void clearingToEmptyCanvasRemovesOldStripsAndSkipsAxesWithoutRoom() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.addWindowSegment(Uri.EMPTY, 8, 0, "A");
            data.addDelta(new long[]{1, 2, 3, 4, 5, 6, 7, 8}, 1, 1700000000000L,
                    new double[]{0, 1}, RowTelemetry.EMPTY);
            SpectrogramUIViewState state = state();
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            int width = dp(500), height = dp(300);
            Commands populated = draw(plot, data, state, width, height);
            assertFalse("Populated view draws visible strips", populated.bitmapDraws.isEmpty());

            AtomSpectraSpectrogramData empty = new AtomSpectraSpectrogramData();
            Commands cleared = draw(plot, empty, state, width, height);
            assertTrue("Supplying an empty snapshot must evict old strips", cleared.bitmapDraws.isEmpty());
            assertEquals("An empty view draws only its two axes", 2, cleared.lines.size());
            assertEquals(Collections.singletonList(Color.BLACK), cleared.clears);
            int plotHeight = plot.spectrogramPlotHeightPx(height);
            boolean vertical = false, horizontal = false;
            for (Line line : cleared.lines) {
                assertEquals("Both empty axes are white", Color.WHITE, line.color);
                vertical |= line.x == plot.plotLeft() - .5f && line.x == line.x2
                        && line.y == 0f && line.y2 == plotHeight;
                horizontal |= line.y == plotHeight - .5f && line.y == line.y2
                        && line.x == plot.plotLeft() && line.x2 == width;
            }
            assertTrue("Empty time axis spans the plot", vertical);
            assertTrue("Empty energy axis spans the plot", horizontal);

            for (int[] size : new int[][]{{dp(20), dp(200)}, {dp(200), dp(10)}}) {
                Commands hidden = draw(plot, empty, state, size[0], size[1]);
                assertTrue("Undersized empty view has no strips", hidden.bitmapDraws.isEmpty());
                assertTrue("Undersized empty view cannot fit an axis", hidden.lines.isEmpty());
                assertEquals(Collections.singletonList(Color.BLACK), hidden.clears);
            }
        });
    }

    @Test public void preparedRasterCanvasClipsPartialWindowAndKeepsPaletteExtremes() throws Exception {
        onMain(() -> {
            SpectrogramUIViewState ui = SpectrogramUIViewState.instance;
            boolean hidden = ui.hideLast;
            try {
                ui.hideLast = false;
                AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
                data.addWindowSegment(Uri.EMPTY, 8, 0, "A");
                long[] counts = new long[8];
                counts[7] = 2000;
                for (int i = 0; i < 300; i++) {
                    data.addDelta(counts, 1, 1700000000000L + i * 1000L,
                            new double[]{0, 1}, RowTelemetry.EMPTY);
                }

                SpectrogramUIViewState state = state();
                state.fitChannels = true;
                state.palette = AtomSpectraSpectrogramView.PALETTE_IRON;
                state.scale = AtomSpectraSpectrogramView.SCALE_LIN;
                state.colorCeiling = 1000;
                state.colorBarMinFraction = .1f;
                state.colorBarMaxFraction = 1f;
                int width = dp(260), height = dp(120);
                SpectrogramArchive source = new SpectrogramArchive();
                source.append(new SpectrogramArchive.Part(new java.io.File(app.getCacheDir(), "partial-" + source.id),
                        "A", 8, 2000));
                AtomSpectraSpectrogramData window = new AtomSpectraSpectrogramData();
                window.replace(data, source, 0);
                AtomSpectraSpectrogramView full = new AtomSpectraSpectrogramView(app);
                full.layout(0, 0, width, height);
                full.renderSpectrogram(window.takeSnapshot(), state, false);
                int plotHeight = full.spectrogramPlotHeightPx(height);
                AtomSpectraSpectrogramData.Snapshot page = full.getSnapshot();
                SpectrogramFrame frame = page.frame(1, 1);
                SpectrogramRaster raster = full.rasterStyle(true).prepare(frame, new CancellationToken());
                assertNotNull(raster);
                frame.raster = raster;
                page.installFrame(frame);
                full.renderSpectrogram(page, state, false);

                Commands whole = new Commands();
                full.draw(whole);
                assertEquals(1, whole.bitmapDraws.size());
                Commands.BitmapDraw wholeDraw = whole.bitmapDraws.get(0);
                assertSame(raster.image, wholeDraw.bitmap);
                assertNotNull(wholeDraw.src);
                assertNotNull(wholeDraw.dst);
                assertEquals(0, wholeDraw.src.left);
                assertEquals(8, wholeDraw.src.right);
                assertTrue(wholeDraw.src.bottom > wholeDraw.src.top);
                assertTrue(wholeDraw.src.bottom < 300);
                assertEquals(full.plotLeft(), wholeDraw.dst.left);
                assertEquals(width, wholeDraw.dst.right);
                assertTrue(wholeDraw.dst.top <= 0);
                assertTrue(wholeDraw.dst.bottom >= plotHeight);
                assertEquals(4, whole.rectDraws.size());
                for (Commands.RectDraw rect : whole.rectDraws) assertEquals(Color.BLACK, rect.color);
                assertTrue("Fully covered opaque raster avoids a full clear", whole.clears.isEmpty());
                assertEquals(AtomSpectraSpectrogramView.ironColor(0),
                        wholeDraw.bitmap.getPixel(wholeDraw.src.left, wholeDraw.src.top));
                assertEquals(AtomSpectraSpectrogramView.ironColor(1),
                        wholeDraw.bitmap.getPixel(wholeDraw.src.right - 1, wholeDraw.src.top));

                full.previewZoom(1, null, true, new AtomSpectraSpectrogramView.TimeAnchor(1500, 0, .5f));
                Commands outside = new Commands();
                full.draw(outside);
                assertEquals(Collections.singletonList(Color.BLACK), outside.clears);
                assertTrue("No current-page cells at an unloaded position", outside.bitmapDraws.isEmpty());
                assertSame(page, full.getSnapshot());
                full.endPinch();
                Commands restored = new Commands();
                full.draw(restored);
                assertSame(raster.image, restored.bitmapDraws.get(0).bitmap);
                assertEquals(wholeDraw.src, restored.bitmapDraws.get(0).src);

                SpectrogramUIViewState partialState = state();
                partialState.fitChannels = false;
                partialState.cbinPortrait = partialState.cbinLandscape = 1;
                partialState.palette = AtomSpectraSpectrogramView.PALETTE_IRON;
                partialState.scale = AtomSpectraSpectrogramView.SCALE_LIN;
                partialState.colorCeiling = 1000;
                partialState.colorBarMinFraction = .1f;
                partialState.colorBarMaxFraction = 1f;
                partialState.horizontalOffsetPx = Integer.MAX_VALUE;
                int partialWidth = dp(50);
                AtomSpectraSpectrogramView partial = new AtomSpectraSpectrogramView(app);
                partial.layout(0, 0, partialWidth, height);
                partial.renderSpectrogram(data.takeSnapshot(), partialState, false);
                AtomSpectraSpectrogramData.Snapshot partialPage = partial.getSnapshot();
                SpectrogramFrame partialFrame = partialPage.frame(1, 1);
                SpectrogramRaster partialRaster = partial.rasterStyle(false)
                        .prepare(partialFrame, new CancellationToken());
                assertNotNull(partialRaster);
                partialFrame.raster = partialRaster;
                partialPage.installFrame(partialFrame);
                partial.renderSpectrogram(partialPage, partialState, false);
                partial.centerOn(partialPage.atRow(150));

                Commands clipped = new Commands();
                partial.draw(clipped);
                assertEquals(1, clipped.bitmapDraws.size());
                Commands.BitmapDraw clippedDraw = clipped.bitmapDraws.get(0);
                assertSame(partialRaster.image, clippedDraw.bitmap);
                assertNotNull(clippedDraw.src);
                assertNotNull(clippedDraw.dst);
                assertTrue(clippedDraw.src.left > 0);
                assertEquals(8, clippedDraw.src.right);
                assertTrue(clippedDraw.src.top > 0);
                assertTrue(clippedDraw.src.bottom > clippedDraw.src.top);
                assertTrue(clippedDraw.src.bottom < 300);
                assertEquals(partial.plotLeft(), clippedDraw.dst.left);
                assertEquals(partialWidth, clippedDraw.dst.right);
                assertTrue(clippedDraw.dst.top <= 0);
                assertTrue(clippedDraw.dst.bottom >= partial.spectrogramPlotHeightPx(height));
                assertEquals(Collections.singletonList(Color.BLACK), clipped.clears);
                assertTrue("Partial views must not take the covered-raster shortcut", clipped.rectDraws.isEmpty());
                assertEquals(AtomSpectraSpectrogramView.ironColor(0),
                        clippedDraw.bitmap.getPixel(clippedDraw.src.left, clippedDraw.src.top));
                assertEquals(AtomSpectraSpectrogramView.ironColor(1),
                        clippedDraw.bitmap.getPixel(clippedDraw.src.right - 1, clippedDraw.src.top));
            } finally {
                ui.hideLast = hidden;
            }
        });
    }

    @Test public void compressedTilePeaksUseExactPixelBoundsAndClipToPaletteEnds() throws Exception {
        onMain(() -> {
            SpectrogramUIViewState ui = SpectrogramUIViewState.instance;
            boolean hidden = ui.hideLast;
            try {
                ui.hideLast = false;
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                int width = dp(120), height = dp(120);
                plot.layout(0, 0, width, height);
                int columns = Math.min(AtomSpectraSpectrogramData.CHANNEL_COUNT, width - plot.plotLeft());
                assertTrue("The viewport must compress channels into several pixels",
                        columns > 1 && columns < AtomSpectraSpectrogramData.CHANNEL_COUNT);
                long[] peaks = new long[AtomSpectraSpectrogramData.CHANNEL_COUNT];
                for (int pixel = 0; pixel < columns; pixel++) {
                    int begin = pixel * AtomSpectraSpectrogramData.CHANNEL_COUNT / columns;
                    int end = (pixel + 1) * AtomSpectraSpectrogramData.CHANNEL_COUNT / columns;
                    assertTrue("Each compressed pixel owns at least two channels", end - begin >= 2);
                    if ((pixel & 1) == 0) peaks[begin] = 2000;
                    else peaks[end - 1] = 2000;
                }
                AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
                data.addWindowSegment(Uri.EMPTY, 8, 0, "A");
                data.addDelta(peaks, 1, 1700000000000L, new double[]{0, 1}, RowTelemetry.EMPTY);
                data.addDelta(new long[AtomSpectraSpectrogramData.CHANNEL_COUNT], 1, 1700000001000L,
                        new double[]{0, 1}, RowTelemetry.EMPTY);
                SpectrogramUIViewState state = state();
                state.fitChannels = true;
                state.scale = AtomSpectraSpectrogramView.SCALE_LIN;
                state.palette = AtomSpectraSpectrogramView.PALETTE_IRON;
                state.colorCeiling = 1000;
                state.colorBarMinFraction = 0f;
                state.colorBarMaxFraction = 1f;
                Commands drawn = draw(plot, data, state, width, height);
                assertFalse(drawn.bitmapDraws.isEmpty());
                int covered = 0;
                for (Commands.BitmapDraw draw : drawn.bitmapDraws) {
                    assertNotNull(draw.src);
                    assertEquals("The whole tile starts at the first data row", 0, draw.src.top);
                    assertEquals("Both data rows are selected", 2, draw.src.bottom);
                    for (int x = draw.src.left; x < draw.src.right; x++) {
                        covered++;
                        assertEquals("A peak at either group edge must reach the top color at x=" + x,
                                AtomSpectraSpectrogramView.ironColor(1), draw.bitmap.getPixel(x, 0));
                        assertEquals("Zero counts must remain at the bottom color at x=" + x,
                                AtomSpectraSpectrogramView.ironColor(0), draw.bitmap.getPixel(x, 1));
                    }
                }
                assertEquals("Every visible compressed pixel is drawn exactly once", columns, covered);
            } finally {
                ui.hideLast = hidden;
            }
        });
    }

    @Test public void signedDifferenceCanvasKeepsNegativeZeroAndMissingTilesDistinct() throws Exception {
        float[] peaks = {1f, -6f, 5f, Float.NaN, -8f, 2f};
        assertEquals(1, AtomSpectraSpectrogramView.peakColumn(peaks, 0, 2, true));
        assertEquals(2, AtomSpectraSpectrogramView.peakColumn(peaks, 0, 2, false));
        assertEquals(4, AtomSpectraSpectrogramView.peakColumn(peaks, 1, 2, true));
        assertEquals(5, AtomSpectraSpectrogramView.peakColumn(peaks, 1, 2, false));
        assertEquals(-6f, AtomSpectraSpectrogramView.pixelPeak(peaks, 0, 2, true), 0f);
        assertEquals(2f, AtomSpectraSpectrogramView.pixelPeak(peaks, 1, 2, false), 0f);
        onMain(() -> {
            SpectrogramUIViewState ui = SpectrogramUIViewState.instance;
            SpectrogramProjection saved = ui.projection;
            boolean hidden = ui.hideLast;
            try {
                ui.hideLast = false;
                double[] scale = {0, 1}, other = {0, 2};
                AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
                data.addWindowSegment(Uri.EMPTY, 8, 0, "A");
                data.addDelta(new long[]{9, 9, 9}, 1, 1000L, scale, RowTelemetry.EMPTY);
                data.addDelta(new long[]{0, 0, 0}, 1, 2000L, scale, RowTelemetry.EMPTY);
                data.addDelta(new long[]{4, 4, 5}, 1, 3000L, scale, RowTelemetry.EMPTY);
                data.addDelta(new long[]{9, 9, 9}, 1, 4000L, other, RowTelemetry.EMPTY);
                SpectrogramRangeExporter.Sum background = new SpectrogramRangeExporter.Sum();
                background.add(new long[]{4, 4, 5}, 1000000, 1000, scale, "A");
                SpectrogramProjection difference = new SpectrogramProjection(1, background, 0, 0);
                ui.projection = difference;
                SpectrogramUIViewState state = state();
                state.projection = difference;
                state.fitChannels = true;
                state.scale = AtomSpectraSpectrogramView.SCALE_LIN;
                state.palette = AtomSpectraSpectrogramView.PALETTE_IRON;
                state.chartMask = 0;
                state.colorCeiling = 0;
                state.colorBarMinFraction = 0f;
                state.colorBarMaxFraction = 1f;
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                Commands drawn = draw(plot, data, state, dp(300), dp(160));
                assertEquals(1, drawn.bitmapDraws.size());
                Commands.BitmapDraw draw = drawn.bitmapDraws.get(0);
                assertNotNull(draw.src);
                assertNotNull(draw.dst);
                assertEquals(0, draw.src.left);
                assertEquals(3, draw.src.right);
                assertEquals(0, draw.src.top);
                assertEquals(4, draw.src.bottom);
                assertEquals("Positive maximum uses the warm endpoint", 0xffffd746,
                        draw.bitmap.getPixel(0, 0));
                assertEquals("Negative minimum uses the cool endpoint", 0xff4cb8ff,
                        draw.bitmap.getPixel(2, 1));
                assertEquals("A zero difference stays black", Color.BLACK,
                        draw.bitmap.getPixel(0, 2));
                assertEquals("A missing reference cell is neutral gray", 0xff404040,
                        draw.bitmap.getPixel(0, 3));
            } finally {
                ui.hideLast = hidden;
                ui.projection = saved;
            }
        });
    }

    @Test public void dataOnlyViewportSkipsDistantGapsAndClipsLabelsAtABandEdge() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            double[] grid = {0, 1}; long start = 1700000000000L;
            data.addWindowSegment(Uri.EMPTY, 8, 0, "A");
            for (int i = 0; i < 4; i++) data.addBin(1, new long[]{1, 2, 3}, 1, grid,
                    start + i * 1000L, start + (i + 1) * 1000L, RowTelemetry.EMPTY,
                    Double.NaN, Double.NaN, false, 1, null, 0, 0, 0);
            data.addWindowSegment(Uri.EMPTY, 8, 0, "A");
            for (int i = 0; i < 300; i++) data.addBin(1, new long[]{i + 1, 2, 3}, 1, grid,
                    start + 10000 + i * 1000L, start + 11000 + i * 1000L, RowTelemetry.EMPTY,
                    Double.NaN, Double.NaN, false, 1, null, 0, 0, 0);
            String label = app.getString(R.string.spectrogram_gap_label,
                    app.getString(R.string.spectrogram_gap_duration_seconds, 6));
            SpectrogramUIViewState state = state(); AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            int width = dp(500), height = dp(120);
            draw(plot, data, state, width, height);
            AtomSpectraSpectrogramData.Snapshot page = plot.getSnapshot();
            plot.alignTop(page.atRow(page.totalRows() - 200));
            assertEquals(1, plot.getVisibleStartRow().segmentIndex); assertEquals(100, plot.getVisibleStartRow().rowIndex);
            Commands dataOnly = new Commands(); plot.draw(dataOnly);
            assertFalse(dataOnly.bitmapDraws.isEmpty()); assertFalse(containsText(dataOnly, label));
            int pitch = plot.linePixels();
            plot.centerOn(page.atRow(4), (plot.spectrogramPlotHeightPx(height) / pitch / 2) * pitch - 1);
            assertNull("The viewport starts inside the gap band", plot.rowAt(0.5f));
            assertEquals(1, plot.getVisibleStartRow().segmentIndex); assertEquals(0, plot.getVisibleStartRow().rowIndex);
            Commands clipped = new Commands(); plot.draw(clipped);
            assertFalse("Rows after the clipped gap band are still drawn", clipped.bitmapDraws.isEmpty());
            assertFalse("A label centred above the plot is omitted", containsText(clipped, label));
            state.fitChannels = true;
            plot.renderSpectrogram(page, state, false);
            SpectrogramFrame frame = page.frame(1, 1);
            frame.raster = plot.rasterStyle(true).prepare(frame, new CancellationToken());
            assertNotNull(frame.raster);
            assertFalse(frame.raster.image.hasAlpha());
            page.installFrame(frame);
            plot.renderSpectrogram(page, state, false);
            plot.centerOn(page.atRow(4), (plot.spectrogramPlotHeightPx(height) / pitch / 2) * pitch - 1);
            assertNull(plot.rowAt(.5f));
            Commands prepared = new Commands();
            plot.draw(prepared);
            assertEquals(Collections.singletonList(Color.BLACK), prepared.clears);
            assertEquals(1, prepared.bitmapDraws.size());
            Commands.BitmapDraw band = prepared.bitmapDraws.get(0);
            assertSame(frame.raster.image, band.bitmap);
            assertEquals(4, band.src.top);
            assertTrue("The uncovered pause must precede the first raster row", band.dst.top > 0);
            assertFalse(containsText(prepared, label));
        });
    }

    @Test public void zeroRangeSignedDifferenceUsesNeutralMidpointAndKeepsMissingCellsGray() throws Exception {
        onMain(() -> {
            SpectrogramUIViewState ui = SpectrogramUIViewState.instance;
            SpectrogramProjection saved = ui.projection; boolean hidden = ui.hideLast;
            try {
                ui.hideLast = false;
                double[] scale = {0, 1}, other = {0, 2};
                AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
                data.addWindowSegment(Uri.EMPTY, 8, 0, "A");
                data.addDelta(new long[]{4, 4, 5}, 1, 1000L, scale, RowTelemetry.EMPTY);
                data.addDelta(new long[]{9, 9, 9}, 1, 2000L, other, RowTelemetry.EMPTY);
                SpectrogramRangeExporter.Sum background = new SpectrogramRangeExporter.Sum();
                background.add(new long[]{4, 4, 5}, 1000000, 1000, scale, "A");
                SpectrogramProjection difference = new SpectrogramProjection(1, background, 0, 0);
                ui.projection = difference;
                SpectrogramUIViewState state = state();
                state.projection = difference; state.fitChannels = true;
                state.scale = AtomSpectraSpectrogramView.SCALE_LOG; state.palette = AtomSpectraSpectrogramView.PALETTE_IRON;
                state.chartMask = 0; state.colorCeiling = 0; state.colorBarMinFraction = 0f; state.colorBarMaxFraction = 1f;
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                Commands drawn = draw(plot, data, state, dp(300), dp(160));
                assertEquals(0.0, plot.colorLow(), 0.0); assertEquals(0.0, plot.colorHigh(), 0.0);
                assertEquals(1, drawn.bitmapDraws.size());
                Commands.BitmapDraw draw = drawn.bitmapDraws.get(0);
                assertNotNull(draw.src); assertEquals(0, draw.src.top); assertEquals(2, draw.src.bottom);
                for (int x = draw.src.left; x < draw.src.right; x++) {
                    assertEquals("Zero difference at a zero-width range stays neutral", Color.BLACK,
                            draw.bitmap.getPixel(x, 0));
                    assertEquals("Missing reference stays distinct", 0xff404040, draw.bitmap.getPixel(x, 1));
                }
            } finally {
                ui.hideLast = hidden; ui.projection = saved;
            }
        });
    }

    @Test public void logarithmicAndSquareRootScalesCapOverflowAndIncompleteBinsAtPaletteEnds() throws Exception {
        onMain(() -> {
            SpectrogramUIViewState ui = SpectrogramUIViewState.instance;
            boolean hidden = ui.hideLast;
            try {
                ui.hideLast = false;
                double[] grid = {0, 1};
                AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
                data.addWindowSegment(Uri.EMPTY, 8, 0, "A");
                data.addDelta(new long[]{0, 0, 0, 0, 0}, 1, 1000L, grid, RowTelemetry.EMPTY);
                data.addDelta(new long[]{0, 0, 0, 0, 3000}, 1, 2000L, grid, RowTelemetry.EMPTY);
                data.addDelta(new long[]{3000, 3000, 3000, 3000, 3000}, 1, 3000L, grid, RowTelemetry.EMPTY);
                SpectrogramUIViewState state = state();
                state.fitChannels = false; state.cbinPortrait = state.cbinLandscape = 3;
                state.palette = AtomSpectraSpectrogramView.PALETTE_IRON; state.chartMask = 0;
                state.colorCeiling = 1000; state.colorBarMinFraction = 0f; state.colorBarMaxFraction = 1f;
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                for (String scale : new String[]{AtomSpectraSpectrogramView.SCALE_LOG, AtomSpectraSpectrogramView.SCALE_SQRT}) {
                    state.scale = scale;
                    Commands drawn = draw(plot, data, state, dp(300), dp(150));
                    assertEquals(scale, 1, drawn.bitmapDraws.size());
                    Commands.BitmapDraw image = drawn.bitmapDraws.get(0);
                    assertNotNull(image.src); assertEquals(0, image.src.left); assertEquals(2, image.src.right);
                    assertEquals(0, image.src.top); assertEquals(3, image.src.bottom);
                    assertEquals(AtomSpectraSpectrogramView.ironColor(0), image.bitmap.getPixel(0, 0));
                    assertEquals(AtomSpectraSpectrogramView.ironColor(0), image.bitmap.getPixel(1, 0));
                    assertEquals(AtomSpectraSpectrogramView.ironColor(0), image.bitmap.getPixel(0, 1));
                    assertEquals(AtomSpectraSpectrogramView.ironColor(1), image.bitmap.getPixel(1, 1));
                    assertEquals(AtomSpectraSpectrogramView.ironColor(1), image.bitmap.getPixel(0, 2));
                    assertEquals(AtomSpectraSpectrogramView.ironColor(1), image.bitmap.getPixel(1, 2));
                }
            } finally {
                ui.hideLast = hidden;
            }
        });
    }

    @Test public void initialLiveRowAndClearedPreviewReturnToNativePitch() throws Exception {
        onMain(() -> {
            SpectrogramArchive source = new SpectrogramArchive();
            source.live = true;
            java.io.File file = new java.io.File(app.getCacheDir(), "preview-" + source.id + ".aswf");
            source.append(new SpectrogramArchive.Part(file, "live", 3, 0));
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.replace(new AtomSpectraSpectrogramData(), source, 0);
            data.addSegment(null, Uri.fromFile(file), "live");
            SpectrogramUIViewState s = state();
            s.recordingId = source.id;
            s.previewVisible = false;
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            plot.layout(0, 0, dp(400), dp(360));
            // Keep the grouping identical when a new part starts with an empty frame.
            AtomSpectraSpectrogramData earlier = new AtomSpectraSpectrogramData();
            earlier.addWindowSegment(Uri.EMPTY, 8, 0, "earlier");
            earlier.addDelta(new long[]{9, 8, 7}, 1, 1000, new double[]{0, 1}, RowTelemetry.EMPTY);
            plot.renderSpectrogram(earlier.takeSnapshot(), s, false);
            assertNotNull(plot.getVisibleStartRow());
            plot.renderSpectrogram(data.takeSnapshot(), s, false);
            assertNull(plot.getVisibleStartRow());
            assertNull(plot.getVisibleEndRow());

            double[] grid = {0, 1};
            data.addDelta(new long[]{1, 2, 0}, 1, 1000, grid, RowTelemetry.EMPTY);
            AtomSpectraSpectrogramData.Snapshot first = data.takeSnapshot();
            plot.renderSpectrogram(first, s, false);
            assertSame(source, first.source);
            assertSame(first, plot.getSnapshot());
            assertEquals(0, first.globalRow(plot.rowAt(plot.probeY(0))));
            int pitch = plot.linePixels();
            for (int i = 1; i < 400; i++)
                data.addDelta(new long[]{1, i, 0}, 1, (i + 1L) * 1000, grid, RowTelemetry.EMPTY);
            AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
            s.fgLeftBound = page.atRow(20);
            s.fgRightBound = page.atRow(280);
            s.selectRegion(false);
            s.project(page);
            plot.renderSpectrogram(page, s, false);
            plot.previewVisibilityChanged(true);
            s.previewVisible = true;
            plot.layout(0, 0, dp(400), dp(210));
            assertTrue(plot.linePixels() < pitch);
            assertEquals(20, plot.sliceFirst());
            assertEquals(280, plot.sliceLast());
            s.fgSelected = false;
            plot.renderSpectrogram(page, s, false);
            assertEquals(pitch, plot.linePixels());
            assertSame(page, plot.getSnapshot());
            assertEquals(-1, plot.sliceFirst());
            assertEquals(-1, plot.sliceLast());
            assertEquals(400, page.rowCount());
        });
    }


    @Test public void releasingSliceOnOlderLiveSnapshotRejectsLostEndpointAndAllowsRetry() throws Exception {
        onMain(() -> {
            SpectrogramArchive source = new SpectrogramArchive();
            source.live = true;
            java.io.File file = new java.io.File(app.getCacheDir(), "slice-" + source.id + ".aswf");
            source.append(new SpectrogramArchive.Part(file, "live", 3, 0));
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.replace(new AtomSpectraSpectrogramData(), source, 0);
            data.addSegment(null, Uri.fromFile(file), "live");
            double[] grid = {0, 1};
            data.addDelta(new long[]{1, 2, 0}, 1, 1000, grid, RowTelemetry.EMPTY);
            AtomSpectraSpectrogramData.Snapshot old = data.takeSnapshot();
            data.addDelta(new long[]{3, 4, 0}, 1, 2000, grid, RowTelemetry.EMPTY);
            AtomSpectraSpectrogramData.Snapshot current = data.takeSnapshot();
            assertSame(old.source, current.source);
            assertEquals(1, old.totalRows());
            assertEquals(2, current.totalRows());
            SpectrogramUIViewState options = state();
            options.recordingId = source.id;
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            plot.layout(0, 0, dp(500), dp(360));
            options.project(current);
            plot.renderSpectrogram(current, options, false);
            float x = dp(160), y = plot.probeY(1);
            assertEquals(1, current.globalRow(plot.rowAt(y)));
            long t = android.os.SystemClock.uptimeMillis();
            plot.armSlice(true);
            assertTrue(touch(plot, t, t, MotionEvent.ACTION_DOWN, x, y));
            assertTrue(plot.drawingSlice() && plot.pickingBackground());
            options.project(old);
            plot.renderSpectrogram(old, options, false);
            assertTrue(plot.drawingSlice());
            assertTrue(touch(plot, t, t + 20, MotionEvent.ACTION_UP, x, plot.probeY(0)));
            assertFalse(plot.drawingSlice() || plot.pickingBackground() || plot.sliceArmed());
            assertFalse(options.fgSelected || options.bgSelected);

            options.project(current);
            plot.renderSpectrogram(current, options, false);
            plot.armSlice(false);
            y = plot.probeY(1);
            assertTrue(touch(plot, t + 40, t + 40, MotionEvent.ACTION_DOWN, x, y));
            assertTrue(touch(plot, t + 40, t + 60, MotionEvent.ACTION_UP, x, y));
            assertTrue(options.fgSelected);
            assertFalse(options.bgSelected);
            assertEquals(1, plot.sliceFirst());
            assertEquals(1, plot.sliceLast());

            // A stationary handle has both endpoints on the missing row.
            float grip = dp(43) + dp(16);
            assertTrue(touch(plot, t + 80, t + 80, MotionEvent.ACTION_DOWN, grip, y));
            assertTrue(plot.drawingSlice());
            options.project(old);
            plot.renderSpectrogram(old, options, false);
            assertTrue(options.fgLost);
            assertFalse(options.fgSelected);
            assertTrue(touch(plot, t + 80, t + 100, MotionEvent.ACTION_UP, grip, y));
            assertFalse(plot.drawingSlice() || plot.sliceArmed());
            assertFalse(options.fgSelected);
            options.project(current);
            plot.renderSpectrogram(current, options, false);
            assertEquals(-1, plot.sliceFirst());
            assertEquals(-1, plot.sliceLast());
            assertTrue(options.fgLost);

            plot.armSlice(false);
            y = plot.probeY(1);
            assertTrue(touch(plot, t + 120, t + 120, MotionEvent.ACTION_DOWN, x, y));
            assertTrue(touch(plot, t + 120, t + 140, MotionEvent.ACTION_UP, x, y));
            assertFalse(options.fgLost);
            assertEquals(1, plot.sliceFirst());
            assertEquals(1, plot.sliceLast());
        });
    }

    @Test public void cancelledLiveGripWaitsForFreshBoundsBeforeDrawing() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramData.Snapshot page = pausedRecording().takeSnapshot();
            SpectrogramUIViewState options = state();
            options.onNewRecording("live");
            options.selectRegion(false);
            options.setSelection(page.atRow(15), page.atRow(50), page.atRow(110), page.atRow(145));
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            listenToState(plot);
            plot.layout(0, 0, dp(450), dp(600));
            plot.renderSpectrogram(page, options, false);
            float x = dp(43) + dp(16), y = plot.probeY(110);
            long t = android.os.SystemClock.uptimeMillis();
            assertTrue(touch(plot, t, t, MotionEvent.ACTION_DOWN, x, y));
            assertTrue(touch(plot, t, t + 10, MotionEvent.ACTION_MOVE, x, plot.probeY(92)));
            assertEquals(92, plot.regionEdge(false, true));
            options.clearSelection();
            assertTrue(touch(plot, t, t + 20, MotionEvent.ACTION_CANCEL, x, y));
            Commands cleared = new Commands();
            plot.draw(cleared);
            // The shared selection may already be visible in another viewer.
            options.setSelection(page.atRow(15), page.atRow(50), page.atRow(118), page.atRow(139));
            options.selectRegion(false);
            Commands stale = new Commands();
            plot.draw(stale);
            assertEquals(cleared.circles, stale.circles);
            assertEquals(cleared.lines.size(), stale.lines.size());
            plot.renderSpectrogram(page, options, false);
            Commands refreshed = new Commands();
            plot.draw(refreshed);
            assertTrue(refreshed.lines.size() > stale.lines.size());
            assertEquals(118, plot.regionEdge(false, true));
            assertEquals(139, plot.regionEdge(false, false));
        });
    }


    @Test public void liveGripCancelledByDifferentStateObjectOnSameSnapshotKeepsSelections() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramData data = pausedRecording();
            AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
            SpectrogramUIViewState oldState = state();
            oldState.onNewRecording("live");
            oldState.backgroundVisible = true;
            oldState.selectRegion(true);
            oldState.selectRegion(false);
            oldState.setSelection(page.atRow(15), page.atRow(50), page.atRow(110), page.atRow(145));
            SpectrogramUIViewState newState = state();
            newState.onNewRecording("live");
            newState.backgroundVisible = true;
            newState.selectRegion(true);
            newState.selectRegion(false);
            newState.setSelection(page.atRow(20), page.atRow(55), page.atRow(118), page.atRow(139));
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            int[] committed = {0};
            plot.setOnSpectrogramStateChangedListener(new AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener() {
                @Override public void onRowSelectionChanged() { committed[0]++; }
                @Override public void onVisibleChannelsChanged(int first, int last) {}
            });
            plot.layout(0, 0, dp(450), dp(600));
            plot.renderSpectrogram(page, oldState, false);

            float x = dp(43) + dp(16);
            long t = android.os.SystemClock.uptimeMillis();
            assertTrue(touch(plot, t, t, MotionEvent.ACTION_DOWN, x, plot.probeY(110)));
            assertFalse(plot.drawingSlice());
            assertTrue(touch(plot, t, t + 10, MotionEvent.ACTION_MOVE, x, plot.probeY(92)));
            assertEquals(92, plot.regionEdge(false, true));
            assertEquals(110, page.globalRow(oldState.fgLeftBound));

            plot.renderSpectrogram(page, newState, false);
            assertEquals(118, plot.regionEdge(false, true));
            assertEquals(139, plot.regionEdge(false, false));
            assertEquals(20, plot.regionEdge(true, true));
            assertEquals(55, plot.regionEdge(true, false));
            assertEquals(15, page.globalRow(oldState.bgLeftBound));
            assertEquals(50, page.globalRow(oldState.bgRightBound));
            assertEquals(110, page.globalRow(oldState.fgLeftBound));
            assertEquals(145, page.globalRow(oldState.fgRightBound));
            assertEquals(20, page.globalRow(newState.bgLeftBound));
            assertEquals(55, page.globalRow(newState.bgRightBound));
            assertEquals(118, page.globalRow(newState.fgLeftBound));
            assertEquals(139, page.globalRow(newState.fgRightBound));
            assertTrue(oldState.fgSelected && oldState.bgSelected);
            assertTrue(newState.fgSelected && newState.bgSelected);

            assertTrue(touch(plot, t, t + 20, MotionEvent.ACTION_MOVE, x, plot.probeY(70)));
            assertTrue(touch(plot, t, t + 30, MotionEvent.ACTION_UP, x, plot.probeY(70)));
            assertEquals(0, committed[0]);
            assertEquals(118, plot.regionEdge(false, true));
            assertEquals(15, page.globalRow(oldState.bgLeftBound));
            assertEquals(50, page.globalRow(oldState.bgRightBound));
            assertEquals(110, page.globalRow(oldState.fgLeftBound));
            assertEquals(145, page.globalRow(oldState.fgRightBound));
            assertEquals(20, page.globalRow(newState.bgLeftBound));
            assertEquals(55, page.globalRow(newState.bgRightBound));
            assertEquals(118, page.globalRow(newState.fgLeftBound));
            assertEquals(139, page.globalRow(newState.fgRightBound));

            long next = t + 1000;
            assertTrue(touch(plot, next, next, MotionEvent.ACTION_DOWN, x, plot.probeY(118)));
            assertTrue(touch(plot, next, next + 10, MotionEvent.ACTION_MOVE, x, plot.probeY(92)));
            assertTrue(touch(plot, next, next + 20, MotionEvent.ACTION_UP, x, plot.probeY(92)));
            assertEquals(1, committed[0]);
            assertEquals(92, plot.regionEdge(false, true));
            assertEquals(92, page.globalRow(newState.fgLeftBound));
            assertEquals(139, page.globalRow(newState.fgRightBound));
            assertEquals(20, page.globalRow(newState.bgLeftBound));
            assertEquals(55, page.globalRow(newState.bgRightBound));
            assertEquals(15, page.globalRow(oldState.bgLeftBound));
            assertEquals(50, page.globalRow(oldState.bgRightBound));
            assertEquals(110, page.globalRow(oldState.fgLeftBound));
            assertEquals(145, page.globalRow(oldState.fgRightBound));
        });
    }

    @Test public void liveGripWithSameStateRenderMatchesNormalGesture() throws Exception {
        onMain(() -> {
            for (boolean render : new boolean[]{false, true}) {
                AtomSpectraSpectrogramData data = pausedRecording();
                AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
                SpectrogramUIViewState options = state();
                options.onNewRecording("live");
                options.backgroundVisible = true;
                options.selectRegion(true);
                options.selectRegion(false);
                options.setSelection(page.atRow(15), page.atRow(50), page.atRow(110), page.atRow(145));
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                int[] committed = {0};
                plot.setOnSpectrogramStateChangedListener(new AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener() {
                    @Override public void onRowSelectionChanged() { committed[0]++; }
                    @Override public void onVisibleChannelsChanged(int first, int last) {}
                });
                plot.layout(0, 0, dp(450), dp(600));
                plot.renderSpectrogram(page, options, false);
                float x = dp(43) + dp(16);
                long t = android.os.SystemClock.uptimeMillis();
                assertTrue(touch(plot, t, t, MotionEvent.ACTION_DOWN, x, plot.probeY(110)));
                assertTrue(touch(plot, t, t + 10, MotionEvent.ACTION_MOVE, x, plot.probeY(92)));
                assertEquals(92, plot.regionEdge(false, true));
                if (render) {
                    plot.renderSpectrogram(page, options, false);
                    assertEquals(110, plot.regionEdge(false, true));
                    assertEquals(110, page.globalRow(options.fgLeftBound));
                }
                assertTrue(touch(plot, t, t + 20, MotionEvent.ACTION_UP, x, plot.probeY(92)));
                assertEquals(92, page.globalRow(options.fgLeftBound));
                assertEquals(145, page.globalRow(options.fgRightBound));
                assertEquals(15, page.globalRow(options.bgLeftBound));
                assertEquals(50, page.globalRow(options.bgRightBound));
                assertEquals(92, plot.regionEdge(false, true));
                assertEquals(1, committed[0]);
            }
        });
    }
    private static AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener energyPins(final List<SpectrogramUIViewState.EnergyRequest> pins, final int[] command) {
        return new AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener() {
            @Override public void onRowSelectionChanged() {}
            @Override public void onVisibleChannelsChanged(int first, int last) {}
            @Override public void onChannelPinch(int group, int offset, SpectrogramUIViewState.EnergyRequest request) { command[0] = group; command[1] = offset; pins.add(request); }
        };
    }
    @Test public void energyRequestFallsBackToFitWhenNoChannelGroupCanShowTheWholeBand() throws Exception {
        onMain(() -> {
            SpectrogramUIViewState s = state();
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.addWindowSegment(Uri.EMPTY, 8, 0, "wide");
            data.addDelta(new long[1024], 1, 1700000000000L, new double[]{0, 1}, RowTelemetry.EMPTY);
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            List<SpectrogramUIViewState.EnergyRequest> pins = new ArrayList<>();
            int[] command = {-1, -1};
            plot.setOnSpectrogramStateChangedListener(energyPins(pins, command));
            s.fitChannels = true;
            plot.layout(0, 0, dp(135), dp(240));
            plot.renderSpectrogram(data.takeSnapshot(), s, false);
            assertTrue(plot.channelBinsOnScreen() > 1);
            for (int group : SpectrogramUIViewState.cbinValues())
                assertTrue(plot.channelBinsOnScreen() * group < 1024);
            assertTrue(plot.setVisibleEnergyRange(0, 1023));
            assertEquals(1, pins.size());
            assertEquals(0, pins.get(0).low, 0);
            assertEquals(1023, pins.get(0).high, 0);
            assertArrayEquals(new int[]{0, 0}, command);
            assertEquals(0, plot.visibleEnergyMin(), 0);
            assertEquals(1023, plot.visibleEnergyMax(), 0);
        });
    }

    @Test public void invalidInMemoryChannelGroupCannotReportCalibratedEnergy() throws Exception {
        onMain(() -> {
            SpectrogramUIViewState s = state();
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.addWindowSegment(Uri.EMPTY, 8, 0, "single");
            data.addDelta(new long[]{1}, 1, 1700000000000L, new double[]{2, 1}, RowTelemetry.EMPTY);
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            plot.layout(0, 0, dp(340), dp(200));
            // Exercise the public state contract directly. Persisted preferences clamp the group on read.
            s.fitChannels = false;
            s.cbinPortrait = s.cbinLandscape = -1;
            plot.renderSpectrogram(data.takeSnapshot(), s, false);
            assertNotNull(plot.getVisibleEndRow());
            assertTrue(plot.getVisibleEndChannel() < 0);
            assertTrue(Double.isNaN(plot.visibleEnergyMin()));
            assertTrue(Double.isNaN(plot.visibleEnergyMax()));
            s.cbinPortrait = s.cbinLandscape = 1;
            plot.renderSpectrogram(data.takeSnapshot(), s, false);
            assertEquals(0, plot.getVisibleEndChannel());
            assertEquals(2, plot.visibleEnergyMin(), 0);
            assertEquals(2, plot.visibleEnergyMax(), 0);
        });
    }

    @Test public void energyRangeRejectsUnsafeRequestsAndFitsSupportedChannelsAcrossPlotWidths() throws Exception {
        onMain(() -> {
            SpectrogramUIViewState s = state();
            List<SpectrogramUIViewState.EnergyRequest> pins = new ArrayList<>();
            int[] command = {-1, 0};
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            plot.setOnSpectrogramStateChangedListener(energyPins(pins, command));
            assertFalse(plot.setVisibleEnergyRange(400, 1598));
            assertTrue(Double.isNaN(plot.visibleEnergyMin()));
            assertTrue(Double.isNaN(plot.visibleEnergyMax()));
            plot.layout(0, 0, dp(340), dp(200));
            plot.renderSpectrogram(new AtomSpectraSpectrogramData().takeSnapshot(), s, false);
            assertTrue(Double.isNaN(plot.visibleEnergyMin()));
            assertTrue(Double.isNaN(plot.visibleEnergyMax()));
            assertFalse(plot.setVisibleEnergyRange(400, 1598));
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.addWindowSegment(Uri.EMPTY, 8, 0, "A");
            data.addDelta(new long[1024], 1, 1700000000000L, new double[]{0, 2}, RowTelemetry.EMPTY);
            AtomSpectraSpectrogramData.Snapshot good = data.takeSnapshot();
            plot.renderSpectrogram(good, s, false);
            assertEquals(0, plot.visibleEnergyMin(), 0); assertEquals(2046, plot.visibleEnergyMax(), 0);
            plot.setOnSpectrogramStateChangedListener(null); assertFalse(plot.setVisibleEnergyRange(400, 1598));
            plot.setOnSpectrogramStateChangedListener(energyPins(pins, command));
            for (double[] bad : new double[][]{{Double.NaN, 1}, {1, Double.NaN}, {Double.NEGATIVE_INFINITY, 1},
                    {1, Double.POSITIVE_INFINITY}, {2, 1}, {1, 1}}) assertFalse(plot.setVisibleEnergyRange(bad[0], bad[1]));
            assertFalse(plot.setVisibleEnergyRange(-10, -1)); assertFalse(plot.setVisibleEnergyRange(2047, 3000));
            assertTrue(pins.isEmpty());
            data.addDelta(new long[1024], 1, 1700000001000L, new double[]{5, 0}, RowTelemetry.EMPTY);
            plot.renderSpectrogram(data.takeSnapshot(), s, false);
            assertFalse(plot.setVisibleEnergyRange(4, 6));
            AtomSpectraSpectrogramData raw = new AtomSpectraSpectrogramData();
            raw.addWindowSegment(Uri.EMPTY, 8, 0, "C");
            raw.addDelta(new long[1024], 1, 1700000002000L, new double[0], RowTelemetry.EMPTY);
            plot.renderSpectrogram(raw.takeSnapshot(), s, false);
            assertTrue(Double.isNaN(plot.visibleEnergyMin())); assertTrue(Double.isNaN(plot.visibleEnergyMax()));
            assertFalse(plot.setVisibleEnergyRange(400, 1598));
            AtomSpectraSpectrogramData single = new AtomSpectraSpectrogramData();
            single.addWindowSegment(Uri.EMPTY, 8, 0, "D");
            single.addDelta(new long[]{1}, 1, 1700000003000L, new double[]{0, 2}, RowTelemetry.EMPTY);
            plot.renderSpectrogram(single.takeSnapshot(), s, false);
            assertEquals(1, plot.getSnapshot().channelCount()); assertFalse(plot.setVisibleEnergyRange(0.5, 1.5)); assertTrue(pins.isEmpty());
            plot.renderSpectrogram(good, s, false);
            assertTrue(plot.setVisibleEnergyRange(400, 1598));
            assertEquals(1, pins.size()); SpectrogramUIViewState.EnergyRequest request = pins.get(0);
            assertEquals(400, request.low, 0); assertEquals(1598, request.high, 0);
            assertArrayEquals(new double[]{0, 2}, request.calibration, 0);
            int bin = command[0], visible = plot.channelBinsOnScreen();
            assertTrue(bin > 0);
            assertEquals((200 / bin + 799 / bin + 1 - visible) / 2, plot.channelOffsetBins(command[1]));
            s.fitChannels = false; s.cbinPortrait = s.cbinLandscape = bin; s.horizontalOffsetPx = command[1];
            plot.renderSpectrogram(good, s, false);
            assertTrue(plot.getVisibleStartChannel() <= 200 && plot.getVisibleEndChannel() >= 799);
            pins.clear(); command[0] = -1; command[1] = 0;
            s.fitChannels = true; s.horizontalOffsetPx = 0;
            plot.layout(0, 0, dp(2000), dp(200)); plot.renderSpectrogram(good, s, false);
            assertTrue(plot.setVisibleEnergyRange(400, 1598));
            assertEquals(1, pins.size()); assertEquals(0, command[0]); assertEquals(0, command[1]);
            request = pins.get(0); assertEquals(400, request.low, 0); assertEquals(1598, request.high, 0);
            assertEquals(0, plot.getVisibleStartChannel()); assertEquals(1023, plot.getVisibleEndChannel());
        });
    }

    @Test public void groupedFrameAndColorRefreshInvalidateRasterUnlessHoldingDifference() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData(); data.addWindowSegment(Uri.EMPTY, 8, 0, "A");
            long[] row = new long[8]; row[7] = 500; double[] grid = {0, 1};
            for (int i = 0; i < 4; i++) data.addDelta(row, 1, 1000L + i * 1000L, grid, RowTelemetry.EMPTY);
            SpectrogramUIViewState ui = SpectrogramUIViewState.instance;
            String oldScale = ui.scale, oldPalette = ui.palette; SpectrogramProjection oldProjection = ui.projection;
            boolean oldHidden = ui.hideLast; double oldCeiling = ui.colorCeiling; float oldMin = ui.colorBarMinFraction, oldMax = ui.colorBarMaxFraction;
            try {
                ui.scale = AtomSpectraSpectrogramView.SCALE_LIN; ui.palette = AtomSpectraSpectrogramView.PALETTE_IRON; ui.colorCeiling = 1000;
                ui.projection = SpectrogramProjection.ORIGINAL; ui.hideLast = false; ui.colorBarMinFraction = 0f; ui.colorBarMaxFraction = 1f;
                AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot(); SpectrogramFrame first = page.frame(1, 1);
                AtomSpectraSpectrogramView blank = new AtomSpectraSpectrogramView(app); blank.refreshColors(); assertEquals(0, blank.colorHigh(), 0);
                AtomSpectraSpectrogramData.Snapshot empty = new AtomSpectraSpectrogramData().takeSnapshot();
                blank.renderSpectrogram(empty, state(), false);
                blank.applyChannelFrame(empty.frame(1, 1), true);
                assertNull(blank.getSnapshot().atRow(0));
                assertEquals(0, blank.visibleMaximum(), 0);
                SpectrogramUIViewState state = state(); state.hideLast = false; state.fitChannels = true; state.scale = AtomSpectraSpectrogramView.SCALE_LIN;
                state.palette = AtomSpectraSpectrogramView.PALETTE_IRON; state.colorCeiling = 1000; state.colorBarMinFraction = 0f; state.colorBarMaxFraction = 1f;
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app); plot.layout(0, 0, dp(160), dp(120)); plot.renderSpectrogram(page, state, false);
                first.raster = plot.rasterStyle(true).prepare(first, new CancellationToken()); assertNotNull(first.raster);
                plot.renderSpectrogram(page, state, false); Commands whole = new Commands(); plot.draw(whole);
                assertSame(first.raster.image, whole.bitmapDraws.get(0).bitmap); assertEquals(AtomSpectraSpectrogramView.ironColor(.5), first.raster.image.getPixel(first.raster.image.getWidth() - 1, 0));
                SpectrogramFrame grouped = page.frame(2, 1); grouped.raster = plot.rasterStyle(true).prepare(grouped, new CancellationToken()); assertNotNull(grouped.raster);
                ui.colorCeiling = 500; plot.refreshColors(); assertEquals(500, plot.colorHigh(), 0); Commands limited = new Commands(); plot.draw(limited);
                assertNotSame(first.raster.image, limited.bitmapDraws.get(0).bitmap); Commands.BitmapDraw d = limited.bitmapDraws.get(limited.bitmapDraws.size() - 1);
                assertEquals(AtomSpectraSpectrogramView.ironColor(1), d.bitmap.getPixel(d.src.right - 1, d.src.top));
                ui.colorCeiling = 1000; plot.refreshColors(); Commands restored = new Commands(); plot.draw(restored); assertSame(first.raster.image, restored.bitmapDraws.get(0).bitmap);
                ui.palette = AtomSpectraSpectrogramView.PALETTE_GRAY; plot.refreshColors(); Commands recolored = new Commands(); plot.draw(recolored);
                assertNotSame(first.raster.image, recolored.bitmapDraws.get(0).bitmap); d = recolored.bitmapDraws.get(recolored.bitmapDraws.size() - 1);
                assertEquals(0xFF838383, d.bitmap.getPixel(d.src.right - 1, d.src.top));
                plot.applyChannelFrame(grouped, true); Commands applied = new Commands(); plot.draw(applied); assertNotSame(grouped.raster.image, applied.bitmapDraws.get(0).bitmap);
                d = applied.bitmapDraws.get(applied.bitmapDraws.size() - 1); assertEquals(0xFF838383, d.bitmap.getPixel(d.src.right - 1, d.src.top));
                SpectrogramRangeExporter.Sum bg = new SpectrogramRangeExporter.Sum(); bg.add(row.clone(), 1000000, 1000, grid, "A");
                SpectrogramProjection difference = new SpectrogramProjection(1, bg, 0, 0); ui.projection = difference; state.projection = difference; state.wantDifference = true;
                AtomSpectraSpectrogramView held = new AtomSpectraSpectrogramView(app); held.layout(0, 0, dp(160), dp(120)); held.renderSpectrogram(page, state, false);
                state.projection = SpectrogramProjection.ORIGINAL; assertTrue(held.holdingDifference()); double heldHigh = held.colorHigh();
                ui.palette = AtomSpectraSpectrogramView.PALETTE_OCEAN; ui.scale = AtomSpectraSpectrogramView.SCALE_LOG; ui.colorCeiling = 750; ui.colorBarMinFraction = .2f; ui.colorBarMaxFraction = .8f;
                held.refreshColors(); assertEquals(heldHigh, held.colorHigh(), 0); assertEquals(-heldHigh, held.colorLow(), 0);
            } finally {
                ui.scale = oldScale; ui.palette = oldPalette; ui.projection = oldProjection; ui.hideLast = oldHidden;
                ui.colorCeiling = oldCeiling; ui.colorBarMinFraction = oldMin; ui.colorBarMaxFraction = oldMax;
            }
        });
    }

    @Test public void visibleMaximumInvalidatesCacheForVerticalAndCroppedChannelBounds() throws Exception {
        onMain(() -> {
            SpectrogramUIViewState ui = SpectrogramUIViewState.instance; SpectrogramProjection oldProjection = ui.projection; boolean oldHidden = ui.hideLast;
            try {
                ui.projection = SpectrogramProjection.ORIGINAL; ui.hideLast = false;
                SpectrogramUIViewState state = state(); state.fitChannels = false; state.cbinPortrait = state.cbinLandscape = 1;
                state.visibleChannelsOnly = false; state.horizontalOffsetPx = 0; state.verticalOffsetPx = 0;
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app); int width = dp(120), height = dp(120);
                plot.layout(0, 0, width, height); int initialRows = plot.linesPerScreen(), rows = initialRows + 6;
                AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData(); data.addWindowSegment(Uri.EMPTY, 8, 0, "A"); double[] grid = {0, 1};
                for (int i = 0; i < rows; i++) {
                    long[] counts = new long[1024]; java.util.Arrays.fill(counts, 17L);
                    if (i == 0) { counts[0] = 900; counts[300] = 1000; }
                    if (i == initialRows + 3) counts[0] = 2000;
                    data.addDelta(counts, 1, 1700000000000L + i * 1000L, grid, RowTelemetry.EMPTY);
                }
                AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot(); plot.renderSpectrogram(page, state, false);
                assertTrue("High row is initially below viewport", plot.endDisplayLine() < initialRows + 3);
                assertEquals(1000, plot.visibleMaximum(), 0); state.visibleChannelsOnly = true; assertTrue(plot.getVisibleEndChannel() < 300); assertEquals(900, plot.visibleMaximum(), 0);
                state.visibleChannelsOnly = false; state.horizontalOffsetPx = dp(100); plot.renderSpectrogram(page, state, false); assertEquals(1000, plot.visibleMaximum(), 0);
                state.visibleChannelsOnly = true; assertTrue(plot.getVisibleStartChannel() > 0 && plot.getVisibleEndChannel() < 300); assertEquals(17, plot.visibleMaximum(), 0);
                state.visibleChannelsOnly = false; state.horizontalOffsetPx = 0; plot.renderSpectrogram(page, state, false); assertEquals(1000, plot.visibleMaximum(), 0);
                int before = plot.endDisplayLine();
                plot.layout(0, 0, width, dp(200));
                assertTrue(plot.endDisplayLine() > before); assertEquals(0, plot.firstDisplayLine()); assertEquals(2000, plot.visibleMaximum(), 0);
            } finally { ui.hideLast = oldHidden; ui.projection = oldProjection; }
        });
    }

    @Test public void coastHonorsLiveBoundsAndStopsAtPendingArchivePage() throws Exception {
        AtomSpectraSpectrogramView[] plots = new AtomSpectraSpectrogramView[3];
        java.util.concurrent.CountDownLatch frame = new java.util.concurrent.CountDownLatch(1);
        onMain(() -> {
            long[] row = {1, 2}; double[] grid = {0, 1}; int width = dp(360), height = dp(190);
            for (int mode = 0; mode < 3; mode++) {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app); plot.layout(0, 0, width, height);
                int rows = plot.linesPerScreen() + 1;
                SpectrogramArchive source = new SpectrogramArchive(); java.io.File file = new java.io.File(app.getCacheDir(), "coast-" + source.id + ".aswf"); AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
                if (mode == 0) {
                    source.live = true; source.append(new SpectrogramArchive.Part(file, "live", 8, 0));
                    data.replace(new AtomSpectraSpectrogramData(), source, 0); data.addSegment(null, Uri.fromFile(file), "live");
                    for (int i = 0; i < rows; i++) data.addDelta(row, 1, 1700000000000L + i * 1000L, grid, RowTelemetry.EMPTY);
                } else {
                    AtomSpectraSpectrogramData page = new AtomSpectraSpectrogramData(); page.addWindowSegment(Uri.EMPTY, 8, 0, "A");
                    for (int i = 0; i < rows; i++) page.addDelta(row, 1, 1700000000000L + i * 1000L, grid, RowTelemetry.EMPTY);
                    source.append(new SpectrogramArchive.Part(file, "A", 8, mode == 1 ? 2L * rows : rows)); data.replace(page, source, 0);
                }
                SpectrogramUIViewState s = state(); plot.renderSpectrogram(data.takeSnapshot(), s, false);
                int extra = plot.spectrogramPlotHeightPx(height) / plot.linePixels() / 2 * plot.linePixels() + plot.linePixels() - 1;
                long t = android.os.SystemClock.uptimeMillis(); float x = dp(180), down = dp(135), up = dp(70);
                assertTrue(touch(plot, t, t, MotionEvent.ACTION_DOWN, x, down)); assertTrue(touch(plot, t, t + 10, MotionEvent.ACTION_MOVE, x, dp(105)));
                assertTrue(touch(plot, t, t + 20, MotionEvent.ACTION_MOVE, x, up)); plot.centerOn(plot.getSnapshot().atRow(0), extra); assertEquals(0, plot.firstDisplayLine());
                assertTrue(touch(plot, t, t + 30, MotionEvent.ACTION_UP, x, up));
                plots[mode] = plot;
            }
            // Advance the animation clock without looping on the UI thread.
            android.view.Choreographer clock = android.view.Choreographer.getInstance();
            clock.postFrameCallback(t -> clock.postFrameCallback(next -> frame.countDown()));
        });
        assertTrue(frame.await(5, java.util.concurrent.TimeUnit.SECONDS));
        onMain(() -> {
            for (int mode = 0; mode < plots.length; mode++) {
                AtomSpectraSpectrogramView plot = plots[mode];
                int rows = plot.linesPerScreen() + 1;
                plot.computeScroll();
                plot.draw(new Commands());
                assertEquals("mode " + mode, 1, plot.firstDisplayLine()); assertEquals("mode " + mode, rows, plot.endDisplayLine());
                assertEquals("mode " + mode, 1L, plot.getSnapshot().globalRow(plot.getVisibleStartRow())); assertEquals("mode " + mode, rows - 1L, plot.getSnapshot().globalRow(plot.getVisibleEndRow()));
            }
        });
    }

    @Test public void pinchStartsOnBlankTrailingPauseCachedPitchAndClearedViewportKeepBounds() throws Exception {
        onMain(() -> {
            long[] row = {1, 2}; double[] grid = {0, 1}; int width = dp(360), height = dp(190);
            AtomSpectraSpectrogramData page = new AtomSpectraSpectrogramData(); page.addWindowSegment(Uri.EMPTY, 8, 0, "A");
            for (int i = 0; i < 4; i++) page.addDelta(row, 1, 1700000000000L + i * 1000L, grid, RowTelemetry.EMPTY);
            SpectrogramArchive partial = new SpectrogramArchive(); partial.append(new SpectrogramArchive.Part(new java.io.File(app.getCacheDir(), "pinch-" + partial.id), "A", 8, 8));
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData(); data.replace(page, partial, 0);
            SpectrogramUIViewState s = state(); AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            listenToState(plot); draw(plot, data, s, width, height);
            float x = dp(180), y = dp(100); long t = android.os.SystemClock.uptimeMillis();
            int second = 1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT;
            assertTrue(touch(plot, t, t, MotionEvent.ACTION_DOWN, x, y));
            assertTrue(touchTwo(plot, t, t + 10, MotionEvent.ACTION_POINTER_DOWN | second, x, y - dp(40), x, y + dp(40)));
            assertTrue(touchTwo(plot, t, t + 20, MotionEvent.ACTION_POINTER_UP | second, x, y - dp(40), x, y + dp(40)));
            assertTrue(touch(plot, t, t + 30, MotionEvent.ACTION_UP, x, y));
            assertEquals(0, plot.firstDisplayLine()); assertEquals(4, plot.endDisplayLine()); assertEquals(0L, plot.getSnapshot().globalRow(plot.getVisibleStartRow())); assertEquals(3L, plot.getSnapshot().globalRow(plot.getVisibleEndRow()));
            AtomSpectraSpectrogramData tail = new AtomSpectraSpectrogramData(); tail.addWindowSegment(Uri.EMPTY, 8, 0, "A");
            tail.addDelta(row, 1, 1700000000000L, grid, RowTelemetry.EMPTY); tail.addWindowSegment(Uri.EMPTY, 8, 0, "B");
            SpectrogramArchive full = new SpectrogramArchive(); full.append(new SpectrogramArchive.Part(new java.io.File(app.getCacheDir(), "pause-" + full.id), "A", 8, 1));
            AtomSpectraSpectrogramData paused = new AtomSpectraSpectrogramData(); paused.replace(tail, full, 0); s.compactGaps = true;
            AtomSpectraSpectrogramView pause = new AtomSpectraSpectrogramView(app); listenToState(pause); draw(pause, paused, s, width, height);
            float cy = dp(85); t = android.os.SystemClock.uptimeMillis();
            assertTrue(touch(pause, t, t, MotionEvent.ACTION_DOWN, x, cy));
            assertTrue(touchTwo(pause, t, t + 10, MotionEvent.ACTION_POINTER_DOWN | second, x, cy - dp(70), x, cy + dp(70)));
            assertTrue(touchTwo(pause, t, t + 20, MotionEvent.ACTION_MOVE, x, cy - dp(75), x, cy + dp(75)));
            assertTrue(touchTwo(pause, t, t + 30, MotionEvent.ACTION_POINTER_UP | second, x, cy - dp(75), x, cy + dp(75)));
            assertTrue(touch(pause, t, t + 40, MotionEvent.ACTION_UP, x, cy));
            assertEquals(0, pause.firstDisplayLine()); assertEquals(2, pause.endDisplayLine()); assertEquals(0L, pause.getSnapshot().globalRow(pause.getVisibleStartRow())); assertEquals(0L, pause.getSnapshot().globalRow(pause.getVisibleEndRow()));
            SpectrogramUIViewState cached = state(); cached.pinchBin = 2; cached.intervalBin = cached.sbin;
            AtomSpectraSpectrogramView pinned = new AtomSpectraSpectrogramView(app); draw(pinned, sliceArchive(240), cached, width, height);
            int visible = Math.min(Math.round(pinned.linesPerScreen() * 2f), 240); pinned.previewVisibilityChanged(true);
            assertEquals(0, pinned.firstDisplayLine()); assertEquals(visible, pinned.endDisplayLine());
            assertEquals(0L, pinned.getSnapshot().globalRow(pinned.getVisibleStartRow())); assertEquals(visible - 1L, pinned.getSnapshot().globalRow(pinned.getVisibleEndRow()));
            AtomSpectraSpectrogramData.Snapshot empty = new AtomSpectraSpectrogramData().takeSnapshot(); AtomSpectraSpectrogramView cleared = new AtomSpectraSpectrogramView(app);
            cleared.setOnSpectrogramStateChangedListener(new AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener() {
                @Override public void onRowSelectionChanged() {} @Override public void onVisibleChannelsChanged(int first, int last) {} @Override public void onStopPan() { cleared.renderSpectrogram(empty, s, false); }
            });
            draw(cleared, data, s, width, height); t = android.os.SystemClock.uptimeMillis();
            assertTrue(touch(cleared, t, t, MotionEvent.ACTION_DOWN, x, y));
            assertTrue(touchTwo(cleared, t, t + 10, MotionEvent.ACTION_POINTER_DOWN | second, x, y - dp(40), x, y + dp(40)));
            assertNull(cleared.getVisibleStartRow()); assertNull(cleared.getVisibleEndRow());
            assertTrue(touchTwo(cleared, t, t + 20, MotionEvent.ACTION_POINTER_UP | second, x, y - dp(40), x, y + dp(40)));
        });
    }

    @Test public void partiallyVisibleBackgroundGripTapAndReturnKeepExactBounds() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramData data = pausedRecording();
            AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
            SpectrogramUIViewState s = state();
            s.selectRegion(true);
            s.setSelection(page.atRow(20), page.atRow(140), page.atRow(0), page.atRow(0));
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            int[] committed = {0};
            plot.setOnSpectrogramStateChangedListener(new AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener() {
                @Override public void onRowSelectionChanged() { committed[0]++; }
                @Override public void onVisibleChannelsChanged(int first, int last) {}
            });
            draw(plot, data, s, dp(450), dp(150));
            float x = plot.getWidth() - dp(28);
            float y = plot.spectrogramPlotHeightPx(plot.getHeight()) - dp(6);
            long t = android.os.SystemClock.uptimeMillis();
            assertTrue(touch(plot, t, t, MotionEvent.ACTION_DOWN, x, y));
            assertTrue(touch(plot, t, t + 10, MotionEvent.ACTION_UP, x, y));
            assertEquals(0, committed[0]);
            assertEquals(20, plot.regionEdge(true, true));
            assertEquals(140, plot.regionEdge(true, false));
            assertEquals(20, page.globalRow(s.bgLeftBound));
            assertEquals(140, page.globalRow(s.bgRightBound));
            assertTrue(touch(plot, t + 20, t + 20, MotionEvent.ACTION_DOWN, x, y));
            assertTrue(touch(plot, t + 20, t + 30, MotionEvent.ACTION_MOVE, x, plot.probeY(10)));
            assertEquals(10, plot.regionEdge(true, true));
            assertEquals(20, plot.regionEdge(true, false));
            assertEquals(20, page.globalRow(s.bgLeftBound));
            assertEquals(140, page.globalRow(s.bgRightBound));
            assertTrue(touch(plot, t + 20, t + 40, MotionEvent.ACTION_MOVE, x, y));
            assertEquals(20, plot.regionEdge(true, true));
            assertEquals(140, plot.regionEdge(true, false));
            assertTrue(touch(plot, t + 20, t + 50, MotionEvent.ACTION_UP, x, y));
            assertEquals(20, plot.regionEdge(true, true));
            assertEquals(140, plot.regionEdge(true, false));
            assertEquals(20, page.globalRow(s.bgLeftBound));
            assertEquals(140, page.globalRow(s.bgRightBound));
        });
    }

    @Test public void partiallyVisibleForegroundGripIntoGapOnlyViewportKeepsExactBounds() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramData data = pausedRecording();
            AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
            SpectrogramUIViewState s = state();
            s.backgroundVisible = false;
            s.selectRegion(false);
            s.setSelection(page.atRow(0), page.atRow(0), page.atRow(0), page.atRow(159));
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            draw(plot, data, s, dp(360), dp(300));
            int pitch = plot.linePixels();
            int chrome = plot.getHeight() - plot.spectrogramPlotHeightPx(plot.getHeight());
            draw(plot, data, s, dp(360), chrome + 2 * pitch);
            assertNotNull(plot.getVisibleStartRow());
            int[] grabs = {0};
            plot.setOnSpectrogramStateChangedListener(new AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener() {
                @Override public void onRowSelectionChanged() {}
                @Override public void onVisibleChannelsChanged(int first, int last) {}
                @Override public void onStopPan() { grabs[0]++; }
            });
            float x = plot.getWidth() - dp(16), y = dp(6);
            long t = android.os.SystemClock.uptimeMillis();
            assertTrue(touch(plot, t, t, MotionEvent.ACTION_DOWN, x, y));
            assertEquals("Visible grip must own the gesture", 1, grabs[0]);
            plot.centerOn(page.atRow(79), 3 * pitch);
            assertNull(plot.getVisibleStartRow());
            assertNull(plot.getVisibleEndRow());
            float target = y + dp(20);
            assertTrue(touch(plot, t, t + 10, MotionEvent.ACTION_MOVE, x, target));
            assertEquals(0, plot.regionEdge(false, true));
            assertEquals(159, plot.regionEdge(false, false));
            assertEquals(0, page.globalRow(s.fgLeftBound));
            assertEquals(159, page.globalRow(s.fgRightBound));
            assertTrue(touch(plot, t, t + 20, MotionEvent.ACTION_UP, x, target));
            assertEquals(0, plot.regionEdge(false, true));
            assertEquals(159, plot.regionEdge(false, false));
            assertEquals(0, page.globalRow(s.fgLeftBound));
            assertEquals(159, page.globalRow(s.fgRightBound));
        });
    }

    @Test public void pinnedLiveBottomResetOrLayoutChangeKeepsExactLastRows() throws Exception {
        onMain(() -> {
            long[] row = {1, 2, 3, 4, 5, 6, 7, 8};
            double[] grid = {0, 1};
            for (boolean reset : new boolean[]{false, true}) {
                AtomSpectraSpectrogramData data = sliceArchive(600);
                AtomSpectraSpectrogramData.Snapshot first = data.takeSnapshot();
                first.source.live = true;
                SpectrogramUIViewState s = state();
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                plot.layout(0, 0, dp(360), dp(190));
                plot.renderSpectrogram(first, s, true);
                assertEquals(599L, first.globalRow(plot.getVisibleEndRow()));
                s.pinchOffset = -plot.linePixels();
                AtomSpectraSpectrogramData.Snapshot next;
                if (reset) {
                    AtomSpectraSpectrogramData replacement = sliceArchive(620);
                    next = replacement.takeSnapshot();
                    next.source.live = true;
                } else {
                    data.addDelta(row, 1, 1700000000000L + 600000L, grid, RowTelemetry.EMPTY);
                    s.sbin = 2;
                    next = data.takeSnapshot();
                }
                plot.renderSpectrogram(next, s, true);
                int capacity = plot.linesPerScreen();
                int groups = (next.rowCount() + s.sbin - 1) / s.sbin;
                assertSame(next, plot.getSnapshot());
                assertTrue(groups > capacity);
                AtomSpectraSpectrogramView.SelectionBound start = plot.getVisibleStartRow();
                AtomSpectraSpectrogramView.SelectionBound end = plot.getVisibleEndRow();
                assertEquals(0, start.segmentIndex);
                assertEquals((groups - capacity) * s.sbin, start.rowIndex);
                assertEquals(0, end.segmentIndex);
                assertEquals(next.rowCount() - 1, end.rowIndex);
                assertEquals(next.rowCount() - 1L, next.globalRow(end));
                assertEquals(next.rowCount() - 1L,
                        next.globalRow(plot.rowAt(plot.probeY(next.rowCount() - 1L))));
            }
        });
    }


    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void hardwareFooterPreservesTopAndRefreshesBottomWhenChartsExpandHeight() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramData data = sliceArchive(240);
            SpectrogramUIViewState state = state();
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            int width = dp(500);
            int height = dp(320);
            plot.layout(0, 0, width, height);
            plot.renderSpectrogram(data.takeSnapshot(), state, false);
            float density = android.content.res.Resources.getSystem()
                    .getDisplayMetrics().density;
            int offPlotHeight = plot.spectrogramPlotHeightPx(height);
            int stroke = (int)(1.5f * density);
            int footerTop = Math.max(0, offPlotHeight - stroke - 1);
            List<android.graphics.RenderNode> first = new ArrayList<>();
            captureFooter(plot, width, height, first);
            assertEquals(1, first.size());
            android.graphics.RenderNode footer = first.get(0);
            assertTrue(footer.hasDisplayList());
            assertEquals(width, footer.getWidth());
            assertEquals(footerTop, footer.getTop());
            assertEquals(height, footer.getBottom());
            state.chartMask = SpectrogramChartsView.RATES;
            plot.chartsChanged();
            int delta = offPlotHeight - plot.spectrogramPlotHeightPx(height);
            assertEquals((int)(32f * density) - (int)(25f * density), delta);
            int expanded = height + delta;
            plot.layout(0, 0, width, expanded);
            List<android.graphics.RenderNode> second = new ArrayList<>();
            captureFooter(plot, width, expanded, second);
            assertEquals(1, second.size());
            assertSame("footer stays cached", footer, second.get(0));
            assertEquals("top stays anchored", footerTop, footer.getTop());
            assertEquals("bottom follows height", expanded, footer.getBottom());
            Commands labels = new Commands();
            plot.draw(labels);
            String[] titles = app.getResources().getStringArray(R.array.side_keys);
            assertTrue(containsText(labels, titles[SpectrogramChartsView.ALL]));
            assertTrue(containsText(labels, app.getString(R.string.spg_kev)));
            int baseline = plot.spectrogramPlotHeightPx(expanded);
            int numeric = 0;
            int ticks = 0;
            for (Line line : labels.lines) {
                if (Math.abs(line.y - baseline) <= 1 && line.x == line.x2 && line.y2 > line.y) {
                    ticks++;
                }
            }
            for (Text text : labels.texts) {
                if (!text.text.matches("[0-9]+") || text.y < baseline) {
                    continue;
                }
                numeric++;
                assertTrue(text.top >= footer.getTop() && text.bottom <= footer.getBottom());
            }
            assertTrue("footer ticks", ticks > 0);
            assertTrue("footer numeric labels", numeric > 0);
            footer.discardDisplayList();
        });
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    private static void captureFooter(AtomSpectraSpectrogramView plot, int width,
            int height, List<android.graphics.RenderNode> nodes) {
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        try {
            Canvas canvas = new Canvas(bitmap) {
                @Override public boolean isHardwareAccelerated() {
                    return true;
                }
                @Override public void drawRenderNode(android.graphics.RenderNode node) {
                    nodes.add(node);
                }
            };
            plot.draw(canvas);
        } finally {
            bitmap.recycle();
        }
    }

    @Test public void rightmostManualChannelZoomKeepsEnergyAxisAtLastGroup() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            int width = plot.plotLeft() + plot.linePixels();
            int height = dp(360);
            SpectrogramUIViewState options = state();
            options.fitChannels = false;
            options.cbinPortrait = options.cbinLandscape = 3;
            options.horizontalOffsetPx = Integer.MAX_VALUE;
            Commands initial = draw(plot, sliceArchive(4), options, width, height);
            String unit = app.getString(R.string.spg_kev);
            assertEquals(1, plot.channelBinsOnScreen());
            assertEquals(6, plot.getVisibleStartChannel());
            assertEquals(7, plot.getVisibleEndChannel());
            assertTrue("Energy axis is drawn before zoom", containsText(initial, unit));
            float right = plot.plotLeft() + plot.linePixels();
            float x0 = right - .25f;
            float x1 = right - .125f;
            float y = dp(80);
            float half = dp(60);
            long t = android.os.SystemClock.uptimeMillis();
            int second = 1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT;
            try {
                assertTrue(touch(plot, t, t, MotionEvent.ACTION_DOWN, x0, y));
                assertTrue(touchTwo(plot, t, t + 10,
                        MotionEvent.ACTION_POINTER_DOWN | second, x0, y, x1, y + dp(12)));
                assertTrue(touchTwo(plot, t, t + 20,
                        MotionEvent.ACTION_MOVE, x0 - half, y, x1 + half, y + dp(12)));
                Commands zoom = new Commands();
                plot.draw(zoom);
                assertTrue("Energy axis must stay drawn on the last group",
                        containsText(zoom, unit));
            } finally {
                touch(plot, t, t + 30, MotionEvent.ACTION_CANCEL, x0, y);
                plot.endPinch();
            }
        });
    }


    @Test
    public void hardwareBandPinchDrawsBandLaneWithoutStaleSelection() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.addWindowSegment(Uri.EMPTY, 8, 0, "band");
            long[] counts = new long[1024];
            for (int i = 0; i < counts.length; i++) {
                counts[i] = i + 1;
            }
            for (int row = 0; row < 40; row++) {
                data.addDelta(counts, 1, 1700000000000L + row * 1000L,
                        new double[]{0, 1}, RowTelemetry.EMPTY);
            }
            SpectrogramArchive source = new SpectrogramArchive();
            source.append(new SpectrogramArchive.Part(new java.io.File(app.getCacheDir(),
                    "band-" + source.id + ".aswf"), "band", 8, 40));
            AtomSpectraSpectrogramData window = new AtomSpectraSpectrogramData();
            window.replace(data, source, 0);
            SpectrogramUIViewState state = state();
            state.chartMask = 1 << SpectrogramChartsView.BAND;
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            listenToState(plot);
            plot.layout(0, 0, dp(480), dp(320));
            plot.renderSpectrogram(window.takeSnapshot(), state, false);
            assertTrue(plot.fileGestures());
            assertTrue("BAND lane reserves a rate plot", plot.rates().width > 0);
            String[] titles = app.getResources().getStringArray(R.array.side_keys);
            int second = 1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT;
            float x = dp(100);
            float y = dp(80);
            long t = android.os.SystemClock.uptimeMillis();
            try {
                assertTrue(touch(plot, t, t, MotionEvent.ACTION_DOWN, x, y));
                assertTrue(touchTwo(plot, t, t + 10, MotionEvent.ACTION_POINTER_DOWN | second,
                        x, y, x + dp(30), y));
                assertTrue(touchTwo(plot, t, t + 20, MotionEvent.ACTION_MOVE,
                        x, y, x + dp(70), y));
                Commands stretched = new Commands();
                plot.draw(stretched);
                assertTrue("BAND lane remains visible during horizontal stretch",
                        containsText(stretched, titles[SpectrogramChartsView.BAND]));
                assertTrue("BAND curve is redrawn during horizontal stretch",
                        stretched.paths >= 2);
                if (android.os.Build.VERSION.SDK_INT >= 29) {
                    android.graphics.RenderNode root =
                            new android.graphics.RenderNode("band pinch");
                    try {
                        assertTrue(plot.rates().width > 0);
                        root.setPosition(0, 0, plot.getWidth(), plot.getHeight());
                        android.graphics.Canvas canvas = root.beginRecording();
                        try {
                            plot.draw(canvas);
                        } finally {
                            root.endRecording();
                        }
                        assertTrue("BAND hardware draw records a display list",
                                root.hasDisplayList());
                    } finally {
                        root.discardDisplayList();
                    }
                }
                state.chartMask = 1 << SpectrogramChartsView.ALL;
                plot.chartsChanged();
                Commands switched = new Commands();
                plot.draw(switched);
                assertTrue("Replacement lane is drawn", containsText(switched,
                        titles[SpectrogramChartsView.ALL]));
                assertFalse("Old BAND lane is not retained", containsText(switched,
                        titles[SpectrogramChartsView.BAND]));
            } finally {
                plot.endPinch();
                plot.rates().clearPoint();
            }
        });
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void hardwareFooterRefreshesScaleOnSameSnapshotAcrossWidths() throws Exception {
        onMain(() -> {
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            int width = dp(500);
            int height = dp(160);
            plot.layout(0, 0, width, height);
            int rows = plot.linesPerScreen() * 2 + 2;
            AtomSpectraSpectrogramData page = new AtomSpectraSpectrogramData();
            page.addWindowSegment(Uri.EMPTY, 8, 0, "A");
            for (int i = 0; i < rows; i++) {
                long start = 1700000000000L + i * 1000L;
                page.addBin(1, new long[]{1, 2, 3, 4}, 1, new double[]{0, 100},
                        start, start + 1000L, RowTelemetry.EMPTY,
                        Double.NaN, Double.NaN, false, 1, null, 0, 0, 0);
            }
            page.addWindowSegment(Uri.EMPTY, 8, 0, "B");
            for (int i = 0; i < rows; i++) {
                long start = 1700000000000L + (rows + 10L + i) * 1000L;
                page.addBin(1, new long[]{1, 2, 3, 4, 5, 6, 7, 8}, 1, new double[]{0, 1},
                        start, start + 1000L, RowTelemetry.EMPTY,
                        Double.NaN, Double.NaN, false, 1, null, 0, 0, 0);
            }
            SpectrogramArchive source = new SpectrogramArchive();
            source.append(new SpectrogramArchive.Part(
                    new java.io.File(app.getCacheDir(), "two-widths-a"), "A", 4, rows));
            source.append(new SpectrogramArchive.Part(
                    new java.io.File(app.getCacheDir(), "two-widths-b"), "B", 8, rows));
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.replace(page, source, 0);
            AtomSpectraSpectrogramData.Snapshot snapshot = data.takeSnapshot();
            plot.renderSpectrogram(snapshot, state(), false);
            assertEquals(0, plot.getVisibleEndRow().segmentIndex);
            List<android.graphics.RenderNode> first = new ArrayList<>();
            captureFooter(plot, width, height, first);
            assertEquals(1, first.size());
            android.graphics.RenderNode footer = first.get(0);
            assertTrue(footer.hasDisplayList());
            String unit = app.getString(R.string.spg_kev);
            Commands initial = new Commands();
            plot.draw(initial);
            assertTrue(containsText(initial, unit));
            List<String> firstScale =
                    energyLabels(initial, plot.spectrogramPlotHeightPx(height));
            assertFalse(firstScale.isEmpty());
            plot.alignTop(snapshot.atRow(rows));
            assertSame(snapshot, plot.getSnapshot());
            assertEquals(1, plot.getVisibleEndRow().segmentIndex);
            List<android.graphics.RenderNode> second = new ArrayList<>();
            captureFooter(plot, width, height, second);
            assertEquals(1, second.size());
            assertSame("footer stays cached", footer, second.get(0));
            Commands scrolled = new Commands();
            plot.draw(scrolled);
            assertTrue(containsText(scrolled, unit));
            List<String> secondScale =
                    energyLabels(scrolled, plot.spectrogramPlotHeightPx(height));
            assertFalse(secondScale.isEmpty());
            assertNotEquals("energy scale follows the other segment", firstScale, secondScale);
            footer.discardDisplayList();
        });
    }

    private static List<String> energyLabels(Commands canvas, int baseline) {
        List<String> labels = new ArrayList<>();
        for (Text text : canvas.texts) {
            if (text.text.matches("[0-9]+") && text.y >= baseline) {
                labels.add(text.text);
            }
        }
        return labels;
    }

    @Test public void secondTicksStayInsideTheTimeAxisAfterFontRounding() throws Exception {
        onMain(() -> {
            Calendar clock = Calendar.getInstance();
            clock.clear();
            clock.set(2026, Calendar.DECEMBER, 20, 12, 34, 50);
            long start = clock.getTimeInMillis();
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.addWindowSegment(Uri.EMPTY, 8, 0, "time");
            for (int i = 0; i < 80; i++)
                data.addDelta(new long[]{1, 2}, .125, start + i * 125L,
                        new double[]{0, 1}, RowTelemetry.EMPTY);
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            plot.layout(0, 0, dp(360), dp(320));
            plot.renderSpectrogram(data.takeSnapshot(), state(), false);
            Commands frame = new Commands();
            plot.draw(frame);
            String prefix = new java.text.SimpleDateFormat("HH:mm:", java.util.Locale.getDefault())
                    .format(clock.getTime());
            int ticks = 0;
            for (Text text : frame.texts) {
                if (!text.text.startsWith(prefix)) continue;
                assertTrue(text.text, text.left >= 0);
                assertTrue(text.text, text.right <= dp(33));
                assertEquals(8, text.text.length());
                ticks++;
            }
            assertTrue("No neighbouring second ticks", ticks >= 2);
        });
    }


    @Test public void incomingDownStopsDeferredCoastAndNotifiesPanStop() throws Exception {
        java.util.concurrent.CountDownLatch elapsed =
                new java.util.concurrent.CountDownLatch(1);
        AtomSpectraSpectrogramView[] plots = new AtomSpectraSpectrogramView[1];
        int[] stopCalls = {0};
        onMain(() -> {
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            plots[0] = plot;
            int width = dp(360);
            int height = dp(190);
            plot.layout(0, 0, width, height);
            int rows = plot.linesPerScreen() + 1;
            long[] row = {1, 2};
            double[] grid = {0, 1};
            SpectrogramArchive source = new SpectrogramArchive();
            java.io.File file =
                    new java.io.File(app.getCacheDir(), "coast-" + source.id + ".aswf");
            AtomSpectraSpectrogramData page = new AtomSpectraSpectrogramData();
            page.addWindowSegment(Uri.EMPTY, 8, 0, "A");
            for (int i = 0; i < rows; i++) {
                page.addDelta(row, 1, 1700000000000L + i * 1000L, grid, RowTelemetry.EMPTY);
            }
            source.append(new SpectrogramArchive.Part(file, "A", 8, 2L * rows));
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.replace(page, source, 0);
            plot.renderSpectrogram(data.takeSnapshot(), state(), false);
            plot.setOnSpectrogramStateChangedListener(
                    new AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener() {
                        @Override public void onRowSelectionChanged() {}
                        @Override public void onVisibleChannelsChanged(int first, int last) {}
                        @Override
                        public void onStopPan() {
                            stopCalls[0]++;
                        }
                    });
            int extra = plot.spectrogramPlotHeightPx(height)
                    / plot.linePixels() / 2 * plot.linePixels() + plot.linePixels() - 1;
            long t = android.os.SystemClock.uptimeMillis();
            float x = dp(180);
            float downY = dp(135);
            float midY = dp(121);
            float upY = dp(107);
            assertTrue(touch(plot, t, t, MotionEvent.ACTION_DOWN, x, downY));
            assertTrue(touch(plot, t, t + 10, MotionEvent.ACTION_MOVE, x, midY));
            assertTrue(touch(plot, t, t + 20, MotionEvent.ACTION_MOVE, x, upY));
            plot.centerOn(plot.getSnapshot().atRow(0), extra);
            assertEquals(0, plot.firstDisplayLine());
            assertTrue(touch(plot, t, t + 30, MotionEvent.ACTION_UP, x, upY));
            assertEquals(0, stopCalls[0]);
            android.os.Handler handler =
                    new android.os.Handler(android.os.Looper.getMainLooper());
            // The first scroll frame arrives after the real fling clock has expired.
            assertTrue(handler.postDelayed(elapsed::countDown, 2000L));
        });
        assertTrue(elapsed.await(5, java.util.concurrent.TimeUnit.SECONDS));
        onMain(() -> {
            AtomSpectraSpectrogramView plot = plots[0];
            int rows = plot.linesPerScreen() + 1;
            plot.computeScroll();
            assertEquals(1, plot.firstDisplayLine());
            assertEquals(rows, plot.endDisplayLine());
            assertTrue(plot.scrollingTime());
            java.lang.reflect.Field field =
                    AtomSpectraSpectrogramView.class.getDeclaredField("inertia");
            field.setAccessible(true);
            android.widget.OverScroller inertia = (android.widget.OverScroller) field.get(plot);
            assertTrue("The coast must be sustained by deferred travel alone", inertia.isFinished());
            long t = android.os.SystemClock.uptimeMillis();
            float x = dp(180);
            float y = dp(70);
            assertTrue(touch(plot, t, t, MotionEvent.ACTION_DOWN, x, y));
            assertEquals(1, stopCalls[0]);
            int first = plot.firstDisplayLine();
            int end = plot.endDisplayLine();
            plot.computeScroll();
            plot.draw(new Commands());
            assertEquals(first, plot.firstDisplayLine());
            assertEquals(end, plot.endDisplayLine());
            assertFalse(plot.scrollingTime());
            plot.setOnSpectrogramStateChangedListener(null);
            touch(plot, t, t + 10, MotionEvent.ACTION_CANCEL, x, y);
        });
    }


    @Test public void immediateFlingZeroStepFrameAndNextGestureCancel() throws Exception {
        // Choreographer fixes the animation time for the whole callback.
        java.util.concurrent.FutureTask<Void> frame = new java.util.concurrent.FutureTask<>(() -> {
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.addWindowSegment(Uri.EMPTY, 8, 0, "A");
            long[] counts = new long[1024];
            counts[0] = 1;
            for (int i = 0; i < 500; i++) {
                data.addDelta(counts, 1, 1700000000000L + i * 1000L,
                        new double[]{0, 1}, RowTelemetry.EMPTY);
            }
            SpectrogramUIViewState s = state();
            s.fitChannels = false;
            s.cbinLandscape = s.cbinPortrait = 1;
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            draw(plot, data, s, dp(360), dp(190));
            plot.centerOn(plot.getSnapshot().atRow(250));
            float x = dp(180);
            float upY = dp(70);
            long t = android.os.SystemClock.uptimeMillis();
            assertTrue(touch(plot, t, t, MotionEvent.ACTION_DOWN, x, dp(135)));
            assertTrue(touch(plot, t, t + 10, MotionEvent.ACTION_MOVE, x, dp(105)));
            assertTrue(touch(plot, t, t + 20, MotionEvent.ACTION_MOVE, x, upY));
            int firstLine = plot.firstDisplayLine();
            long firstRow = plot.getSnapshot().globalRow(plot.getVisibleStartRow());
            int remainder = plot.centerRemainder();
            MotionEvent up = MotionEvent.obtain(t, t + 30,
                    MotionEvent.ACTION_UP, x, upY, 0);
            try {
                boolean handled = plot.dispatchTouchEvent(up);
                plot.computeScroll();
                assertTrue(handled);
                assertTrue("valid flick must launch OverScroller inertia",
                        plot.scrollingTime());
                assertEquals("zero-step frame preserves first display line",
                        firstLine, plot.firstDisplayLine());
                assertEquals("zero-step frame preserves first visible row",
                        firstRow,
                        plot.getSnapshot().globalRow(plot.getVisibleStartRow()));
                assertEquals("zero-step frame preserves sub-line offset",
                        remainder, plot.centerRemainder());
                assertTrue(touch(plot, t, t + 40, MotionEvent.ACTION_DOWN,
                        dp(2), dp(80)));
                assertFalse("next gesture cancels inertia", plot.scrollingTime());
                plot.computeScroll();
                assertEquals(firstLine, plot.firstDisplayLine());
                assertEquals(firstRow,
                        plot.getSnapshot().globalRow(plot.getVisibleStartRow()));
                assertEquals(remainder, plot.centerRemainder());
                assertTrue(touch(plot, t, t + 50, MotionEvent.ACTION_CANCEL,
                        dp(2), dp(80)));
            } finally {
                plot.stopMotion();
                up.recycle();
            }
            return null;
        });
        onMain(() -> android.view.Choreographer.getInstance().postFrameCallback(time -> frame.run()));
        frame.get(5, java.util.concurrent.TimeUnit.SECONDS);
    }
}
