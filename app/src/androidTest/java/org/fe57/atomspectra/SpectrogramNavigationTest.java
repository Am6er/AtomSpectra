package org.fe57.atomspectra;

import android.app.Instrumentation;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.location.Location;
import android.net.Uri;
import android.os.SystemClock;
import android.view.Menu;
import android.view.MotionEvent;
import android.widget.PopupMenu;

import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;

import java.io.File;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

public class SpectrogramNavigationTest {
    private final Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
    private final Context app = instrumentation.getTargetContext();
    private final AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;

    private long gestureStart;

    private void touch(android.view.View view, int action, float x, float y) {
        // Model a measured drag followed by a pause, not a 1 ms fling.
        if (action == MotionEvent.ACTION_DOWN) gestureStart = SystemClock.uptimeMillis() - 600;
        long offset = action == MotionEvent.ACTION_DOWN ? 0 : action == MotionEvent.ACTION_MOVE ? 450 : 600;
        MotionEvent event = MotionEvent.obtain(gestureStart, gestureStart + offset, action, x, y, 0);
        try { view.onTouchEvent(event); }
        finally { event.recycle(); }
    }

    private void waitForMove(long old) {
        long until = SystemClock.elapsedRealtime() + 15000;
        while (SystemClock.elapsedRealtime() < until && model.takeSnapshot().firstRow() == old)
            SystemClock.sleep(80);
        instrumentation.waitForIdleSync();
        assertNotEquals(old, model.takeSnapshot().firstRow());
    }

    @Test public void oceanPaletteSurvivesRecreationWithBecqMoniColors() {
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String key = Constants.CONFIG.CONF_SPG_PALETTE;
        String original = prefs.getString(key, null);
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        String previous = state.palette;
        state.setPalette(AtomSpectraSpectrogramView.PALETTE_IRON, prefs);
        try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            screen.onActivity(a -> {
                Menu menu = new PopupMenu(a, a.findViewById(R.id.spgMore)).getMenu();
                a.onCreateOptionsMenu(menu);
                assertTrue(a.onOptionsItemSelected(menu.findItem(R.id.action_palette_ocean)));
                assertTrue(menu.findItem(R.id.action_palette_ocean).isChecked());
                assertEquals(AtomSpectraSpectrogramView.PALETTE_OCEAN, prefs.getString(key, null));
            });
            screen.recreate();
            screen.onActivity(a -> {
                AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                int[] colors = plot.paletteColors();
                assertEquals(256, colors.length);
                assertEquals(0xff071b35, colors[1]); // Fractional components are truncated.
                int[] stops = {0xff081a34, 0xff054f7b, 0xff00b1c8, 0xff71d8a9, 0xfffce27c, 0xfff36b50};
                for (int i = 0; i < stops.length; i++) assertEquals(stops[i], colors[i * 51]);
            });
        } finally {
            prefs.edit().putString(key, original).commit();
            state.palette = previous;
        }
    }

    @Test public void pinchChoosesNearestSupportedChannelGroupIncludingFit() {
        assertEquals(0, AtomSpectraSpectrogramView.channelGroup(1024, 174, 5.9f));
        assertEquals(3, AtomSpectraSpectrogramView.channelGroup(1024, 174, 2.94f));
        assertEquals(1, AtomSpectraSpectrogramView.channelGroup(1024, 174, .5f));
        assertEquals(8, AtomSpectraSpectrogramView.channelGroup(8192, 400, 7.9f));
        assertEquals(0, AtomSpectraSpectrogramView.channelGroup(128, 174, .5f));
    }

    @Test public void autoRangeCanIncludeOffscreenChannels() {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean oldCrop = state.visibleChannelsOnly;
        int portrait = state.cbinPortrait, landscape = state.cbinLandscape;
        try {
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.addWindowSegment(Uri.EMPTY, 8, 0);
            long[] counts = new long[1024];
            counts[1] = 5;
            counts[1010] = 19;
            data.addDelta(counts, 1, 1000, new double[]{0,1}, RowTelemetry.EMPTY);
            data.addDelta(counts, 0, 1000, new double[]{0,1}, RowTelemetry.EMPTY);
            state.onNewRecording("");
            AtomSpectraSpectrogramView.SelectionBound zero = AtomSpectraSpectrogramView.SelectionBound.zeroIndex();
            state.setSelection(zero, zero, zero, zero);
            state.fitChannels = false;
            state.cbinPortrait = state.cbinLandscape = 1;
            instrumentation.runOnMainSync(() -> {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                plot.layout(0, 0, 640, 750);
                plot.renderSpectrogram(data.takeSnapshot(), state, false);
                assertTrue(plot.getVisibleEndChannel() < 1010);
                state.visibleChannelsOnly = false;
                assertEquals(19, plot.visibleMaximum(), .001);
                state.visibleChannelsOnly = true;
                assertEquals(5, plot.visibleMaximum(), .001);
            });
        } finally {
            state.visibleChannelsOnly = oldCrop;
            state.cbinPortrait = portrait;
            state.cbinLandscape = landscape;
            state.onNewRecording("");
        }
    }

    @Test public void preparedWindowKeepsSourceIndicesAndFitsOnlyVisibleRows() throws Exception {
        File file = new File(app.getCacheDir(), "prepared-" + System.nanoTime() + ".aswf");
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 5)) {
                for (int i = 0; i < 10; i++) writer.write(new long[]{i, 1, 0, 0, 0}, 1000000);
                writer.complete();
            }
            SpectrogramArchive archive = new SpectrogramArchive();
            CancellationToken token = new CancellationToken();
            archive.append(new SpectrogramArchive.Part(file, 8, token));
            AtomSpectraSpectrogramData window = archive.window(3, 5, token, ignored -> {});
            SpectrogramFrame frame = window.prepare(1, 1);
            int[] palette = {0xff000000, 0xffffffff};
            SpectrogramRaster.Style style = new SpectrogramRaster.Style(palette, 0, 1, 0);
            SpectrogramRaster.Style fitted = style.fitted(frame, 1, 3);
            assertEquals(1.0 / 5, fitted.invRange, 0);
            assertEquals(1.0, fitted.fitted(frame, 1, 3, 1, 2).invRange, 0);
            assertEquals(8, SpectrogramFrame.maximum(new float[]{
                    9, Float.NaN, Float.NEGATIVE_INFINITY, -8, 3}, 1, 5), 0);
            assertEquals(7, frame.max, 0);
            frame.raster = fitted.prepare(frame, token);
            assertSame(frame.raster, fitted.prepare(frame, token));
            assertNotSame(frame.raster, style.fitted(frame, 1, 5).prepare(frame, token));
            AtomSpectraSpectrogramData display = new AtomSpectraSpectrogramData();
            display.replace(window, archive, 3);
            AtomSpectraSpectrogramData.Snapshot page = display.takeSnapshot();
            assertSame(frame, page.frame(1, 1));
            assertSame(archive, page.source);
            assertEquals(10, page.totalRows());
            assertEquals(3, page.firstRow());
            assertEquals(5, page.rowCount());
            assertEquals(7, page.globalRow(page.atRow(7)));
            assertNull(page.atRow(8));
            assertNotSame(frame, page.frame(2, 1));
        } finally { file.delete(); }
    }

    @Test public void selectionKeepsMultiSegmentScaleButNewDataInvalidatesIt() {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean compact = state.compactGaps;
        try {
            state.onNewRecording("");
            state.compactGaps = false;
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            for (int i = 1; i <= 2; i++) {
                data.addWindowSegment(Uri.EMPTY, 8, 0, "device" + i);
                data.addDelta(new long[]{i, 0}, 1, i * 2000, new double[]{0, 1}, RowTelemetry.EMPTY);
            }
            AtomSpectraSpectrogramData.Snapshot first = data.takeSnapshot();
            AtomSpectraSpectrogramView.SelectionBound zero = AtomSpectraSpectrogramView.SelectionBound.zeroIndex();
            state.setSelection(zero, zero, zero, zero);
            instrumentation.runOnMainSync(() -> {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                plot.layout(0, 0, 900, 1200);
                plot.renderSpectrogram(first, state, false);
                assertEquals(2, plot.visibleMaximum(), .001);
                state.selectRegion(true);
                plot.renderSpectrogram(first, state, false);
                assertEquals(2, plot.visibleMaximum(), .001);
                state.compactGaps = true;
                plot.renderSpectrogram(first, state, false);
                assertEquals(2, plot.visibleMaximum(), .001);
                data.addDelta(new long[]{17, 0}, 1, 5000, new double[]{0, 1}, RowTelemetry.EMPTY);
                plot.renderSpectrogram(data.takeSnapshot(), state, false);
                assertEquals(17, plot.visibleMaximum(), .001);
            });
        } finally {
            state.compactGaps = compact;
            state.onNewRecording("");
        }
    }

    @Test public void coarseChannelGroupsFillPlotAndMatchTouchesAfterResize() throws Exception {
        File file = new File(app.getCacheDir(), "width-" + System.nanoTime() + ".aswf");
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        int portrait = state.cbinPortrait, landscape = state.cbinLandscape;
        try {
            long[] counts = new long[32];
            counts[29] = 100;
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), counts.length)) {
                for (int i = 0; i < 10; i++) writer.write(counts, 1000000);
                writer.complete();
            }
            SpectrogramArchive archive = new SpectrogramArchive();
            CancellationToken token = new CancellationToken();
            archive.append(new SpectrogramArchive.Part(file, 8, token));
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.replace(archive.window(0, 10, token, ignored -> {}), archive, 0);
            state.onNewRecording(archive.id);
            AtomSpectraSpectrogramData.Snapshot snapshot = data.takeSnapshot();
            state.project(snapshot);
            state.fitChannels = false;
            state.cbinPortrait = state.cbinLandscape = 8;
            state.horizontalOffsetPx = 123;
            instrumentation.runOnMainSync(() -> {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                for (int width : new int[]{540, 1280}) {
                    plot.layout(0, 0, width, 780);
                    plot.renderSpectrogram(snapshot, state, false);
                    android.graphics.Bitmap image = android.graphics.Bitmap.createBitmap(width, 780,
                            android.graphics.Bitmap.Config.ARGB_8888);
                    plot.draw(new android.graphics.Canvas(image));
                    assertEquals(0, state.horizontalOffsetPx);
                    assertEquals(0, plot.getVisibleStartChannel());
                    assertEquals(31, plot.getVisibleEndChannel());
                    int x = (width - plot.rates().width) * 9 / 10;
                    assertEquals(3, plot.channelBinAt(x));
                    assertNotEquals(android.graphics.Color.BLACK, image.getPixel(x, 300));
                    image.recycle();
                }
            });
        } finally {
            state.cbinPortrait = portrait;
            state.cbinLandscape = landscape;
            state.onNewRecording("");
            file.delete();
        }
    }

    @Test public void fullRecordingKeepsOriginalGroupsAndSelectionAcrossFiles() throws Exception {
        File a = File.createTempFile("bin-a", ".aswf", app.getCacheDir());
        File b = File.createTempFile("bin-b", ".aswf", app.getCacheDir());
        try {
            CancellationToken token = new CancellationToken();
            SpectrogramArchive source = new SpectrogramArchive();
            for (File file : new File[]{a, b}) {
                assertTrue(file.delete());
                try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 5)) {
                    for (int i = 0; i < 17; i++)
                        writer.write(new long[]{i, 1, 0, 0, 5}, i % 2 == 0 ? 1000000 : 2000000);
                    writer.complete();
                }
                source.append(new SpectrogramArchive.Part(file, 8, token));
            }
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.replace(SpectrogramBins.window(source, 8, 26, 4, token, percent -> {}), source, 8);
            AtomSpectraSpectrogramData.Snapshot snapshot = data.takeSnapshot();
            assertEquals(26, snapshot.rowCount());
            assertEquals(8, snapshot.storedRows());
            assertEquals(38.0 / 6, snapshot.frame(1, 4).segments.get(0).get(0)[0], .0001);
            assertEquals(16, snapshot.frame(1, 4).segments.get(1).get(4)[0], 0);
            SpectrogramFrame frame = snapshot.frame(1, 4);
            int[] colors = {0xff000000, 0xff0000ff, 0xffff0000};
            SpectrogramRaster.Style style = new SpectrogramRaster.Style(colors, 0, 1.0 / 16, 2);
            SpectrogramRaster raster = style.prepare(frame, token);
            assertNotNull(raster);
            assertFalse(raster.image.hasAlpha());
            assertEquals(2, raster.image.getWidth());
            assertEquals(8, raster.image.getHeight());
            assertEquals(3, raster.starts[1]);
            assertEquals(colors[1], raster.image.getPixel(0, 0));
            assertEquals(colors[2], raster.image.getPixel(0, 7));
            assertFalse(style.matches(colors, 1, 1.0 / 16));
            assertEquals(android.graphics.Color.BLACK, style.color(Float.NaN));
            assertEquals(33, snapshot.globalRow(snapshot.atRow(33)));
            SpectrogramArchive.Range selection = snapshot.range(snapshot.project(15), snapshot.project(18));
            assertEquals(2, selection.ranges.size());
            assertEquals(15, selection.ranges.get(0).fileFromDelta);
            assertEquals(16, selection.ranges.get(0).fileToDelta);
            assertEquals(0, selection.ranges.get(1).fileFromDelta);
            assertEquals(1, selection.ranges.get(1).fileToDelta);
            SpectrogramBand narrow = new SpectrogramBand(false, 4, 4);
            AtomSpectraSpectrogramData.SegmentData segment = snapshot.getSegments().get(0);
            segment.refreshBand(narrow, token);
            assertEquals(20.0 / 6, segment.chart.get(0).value(narrow), .0001);
            assertEquals(5, segment.chart.get(2).value(narrow), 0);
        } finally {
            a.delete();
            b.delete();
        }
    }

    @Test public void cachedScalesMatchDirectScansAcrossEdgesAndSegments() throws Exception {
        File a = File.createTempFile("levels-a", ".aswf", app.getCacheDir());
        File b = File.createTempFile("levels-b", ".aswf", app.getCacheDir());
        try {
            SpectrogramArchive source = new SpectrogramArchive();
            CancellationToken token = new CancellationToken();
            for (File file : new File[]{a, b}) {
                assertTrue(file.delete());
                try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 5)) {
                    for (int i = 0; i < 293; i++)
                        writer.write(new long[]{i, 1, i % 2, 0, 3}, (i % 3 + 1) * 1000000);
                    writer.complete();
                }
                source.append(new SpectrogramArchive.Part(file, 8, token));
            }
            SpectrogramMemory.reset();
            SpectrogramLevels levels = source.levels;
            levels.window(source, 0, 586, 66, token, ignored -> {}, true);
            assertNotNull(source.snapshot().get(0).blocks);
            assertNotNull(source.snapshot().get(1).blocks);
            SpectrogramArchive.Range crossing = source.range(23, 555);
            SpectrogramRangeExporter.Sum directSum = SpectrogramEventAnalysis.read(crossing, token, () -> {});
            SpectrogramRangeExporter.Sum cachedSum = SpectrogramSelectionSums.readBlocks(
                    source, crossing, token, () -> {});
            assertArrayEquals(directSum.counts, cachedSum.counts);
            assertEquals(directSum.micros, cachedSum.micros);
            assertEquals(directSum.end, cachedSum.end);
            assertEquals(directSum.startMillis, cachedSum.startMillis);
            assertEquals(33, levels.pinchBin(source.snapshot().get(0), 29, Integer.MAX_VALUE));
            assertEquals(11, levels.pinchBin(source.snapshot().get(0), 13, Integer.MAX_VALUE));
            assertEquals(3, levels.pinchBin(source.snapshot().get(0), 3, Integer.MAX_VALUE));
            assertEquals(29, levels.pinchBin(source.snapshot().get(0), 29, 0));
            levels.window(source, 0, 586, 28, token, ignored -> {}, true);
            for (int[] query : new int[][]{{0, 586, 66}, {0, 586, 33}, {0, 586, 11}, {0, 586, 28}, {0, 586, 14}, {70, 324, 7},
                    {24, 126, 6}, {0, 222, 6}, {60, 419, 6}, {293, 293, 6},
                    {87, 198, 1}, {183, 210, 1}, {182, 212, 2}, {76, 254, 1},
                    {267, 319, 1}, {294, 180, 1}, {0, 586, 1}}) {
                int start = query[0], size = query[1], bin = query[2];
                AtomSpectraSpectrogramData.Snapshot direct =
                        (bin == 1 ? source.window(start, size, token, ignored -> {}) :
                                SpectrogramBins.window(source, start, size, bin, token, ignored -> {})).takeSnapshot();
                AtomSpectraSpectrogramData.Snapshot cached =
                        levels.window(source, start, size, bin, token, ignored -> {}, false).takeSnapshot();
                assertEquals(direct.rowCount(), cached.rowCount());
                assertEquals(direct.storedRows(), cached.storedRows());
                assertEquals(direct.getSegments().size(), cached.getSegments().size());
                for (int k = 0; k < direct.getSegments().size(); k++) {
                    AtomSpectraSpectrogramData.SegmentData before = direct.getSegments().get(k);
                    AtomSpectraSpectrogramData.SegmentData after = cached.getSegments().get(k);
                    assertEquals(before.getRowCount(), after.getRowCount());
                    assertEquals(before.getDurations(), after.getDurations());
                    assertEquals(before.getTimestamps(), after.getTimestamps());
                    assertEquals(before.getStartTime(), after.getStartTime());
                    for (int j = 0; j < before.getSpectrogram().size(); j++) {
                        assertArrayEquals(before.getSpectrogram().get(j), after.getSpectrogram().get(j), 0);
                        assertEquals(before.chart.get(j).total, after.chart.get(j).total, 0);
                        assertEquals(before.chart.get(j).gap, after.chart.get(j).gap);
                        assertArrayEquals(before.chart.get(j).peaks, after.chart.get(j).peaks, 0);
                        assertEquals(before.chart.get(j).peakOffset, after.chart.get(j).peakOffset);
                    }
                }
                if (bin == 1 && start == 76) {
                    java.util.List<AtomSpectraSpectrogramData.SegmentExportRange> cut =
                            cached.resolveExportRanges(0, 215, 1, 2);
                    assertEquals(2, cut.size());
                    assertEquals(291, cut.get(0).fileFromDelta);
                    assertEquals(292, cut.get(0).fileToDelta);
                    assertEquals(0, cut.get(1).fileFromDelta);
                    assertEquals(2, cut.get(1).fileToDelta);
                }
            }
            token.cancel();
            try {
                levels.window(source, 0, 586, 14, token, ignored -> {}, false);
                fail("Cancelled cache hit");
            } catch (java.io.InterruptedIOException expected) { }
        } finally { a.delete(); b.delete(); }
    }

    @Test public void rawWindowReusesCompressedRowsAndPreservesOriginalChannels() throws Exception {
        File file = new File(app.getCacheDir(), "raw-overlap-" + System.nanoTime() + ".aswf");
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 8192)) {
                for (int i = 0; i < 96; i++) {
                    long[] counts = new long[8192];
                    counts[i * 67] = i + 1;
                    counts[8191] = 3;
                    writer.write(counts, 1000000);
                }
                writer.complete();
            }
            SpectrogramMemory.reset();
            SpectrogramArchive source = new SpectrogramArchive();
            CancellationToken token = new CancellationToken();
            source.append(new SpectrogramArchive.Part(file, 8, token));
            SpectrogramLevels levels = new SpectrogramLevels();
            AtomSpectraSpectrogramData.SegmentData first = levels.window(source, 0, 64, 1, token,
                    ignored -> {}, false).takeSnapshot().getSegments().get(0);
            levels.window(source, 0, 96, 2, token, ignored -> {}, false);
            AtomSpectraSpectrogramData.Snapshot shifted = levels.window(source, 32, 64, 1, token,
                    ignored -> {}, false).takeSnapshot();
            AtomSpectraSpectrogramData.SegmentData second = shifted.getSegments().get(0);
            // Time ticks at an overlapping row must not move when the page origin changes.
            for (int group : new int[]{1, 2, 5, 16}) {
                for (int i = 0; i < 32; i++) {
                    assertEquals(first.fileBin(first.timeBin(32 + i, group), group),
                            second.fileBin(second.timeBin(i, group), group));
                }
            }
            if (SpectrogramMemory.levelRows() >= 144)
                assertSame(first.getSpectrogram().get(32), second.getSpectrogram().get(0));
            assertEquals(8191, shifted.originalChannel(0, 0, shifted.channelCount() - 1));
            for (int i = 0; i < 64; i++) {
                float[] spectrum = second.getSpectrogram().get(i);
                assertEquals(i + 33, spectrum[(i + 32) * 67 / 8], 0);
                assertEquals(3, spectrum[spectrum.length - 1], 0);
                assertEquals(i + 36, second.chart.get(i).total, 0);
            }
        } finally { file.delete(); }
    }

    private void waitForPage(int stride, long end) {
        long until = SystemClock.elapsedRealtime() + 30000;
        while (SystemClock.elapsedRealtime() < until) {
            AtomSpectraSpectrogramData.Snapshot s = model.takeSnapshot();
            if ((stride == 0 ? s.stride() > 1 : s.stride() == stride)
                    && s.firstRow() + s.rowCount() == end) {
                instrumentation.waitForIdleSync();
                return;
            }
            SystemClock.sleep(50);
        }
        fail("Page did not reach row " + end + " with stride " + stride);
    }

    private static void pinchTime(AtomSpectraSpectrogramView plot, float focus) {
        pinchTime(plot, focus, true);
    }

    private static void pinchTime(AtomSpectraSpectrogramView plot, float focus, boolean expectZoom) {
        AtomSpectraSpectrogramData.Snapshot original = plot.getSnapshot();
        Bitmap before = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888);
        Bitmap during = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888);
        long start = SystemClock.uptimeMillis();
        MotionEvent.PointerProperties p = new MotionEvent.PointerProperties(), q = new MotionEvent.PointerProperties();
        p.id = 0;
        q.id = 1;
        MotionEvent.PointerCoords a = new MotionEvent.PointerCoords(), b = new MotionEvent.PointerCoords();
        a.x = b.x = plot.getWidth() * .5f;
        for (int i = 0; i <= 76; i++) {
            int action = i == 0 ? MotionEvent.ACTION_DOWN : i == 1 ? MotionEvent.ACTION_POINTER_DOWN | 256
                    : i == 75 ? MotionEvent.ACTION_POINTER_UP | 256 : i == 76 ? MotionEvent.ACTION_UP
                    : MotionEvent.ACTION_MOVE;
            float span = .075f + .1f * Math.max(0, Math.min(1, (i - 1) / 73f));
            // The focus is relative to the data area. The footer takes a larger
            // fraction of the view when a previous test left the preview open.
            int height = plot.spectrogramPlotHeightPx(plot.getHeight());
            a.y = (focus - span) * height;
            b.y = (focus + span) * height;
            MotionEvent event = MotionEvent.obtain(start, start + i, action, i == 0 || i == 76 ? 1 : 2,
                    new MotionEvent.PointerProperties[]{p, q}, new MotionEvent.PointerCoords[]{a, b},
                    0, 0, 1, 1, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
            try { plot.dispatchTouchEvent(event); }
            finally { event.recycle(); }
            if (i == 1 || i == 64) {
                Canvas canvas = new Canvas(i == 1 ? before : during);
                canvas.scale(256f / plot.getWidth(), 256f / plot.getHeight());
                plot.draw(canvas);
                assertSame(original, plot.getSnapshot());
                if (i == 64) assertEquals("Pinch projection before UP", expectZoom, !before.sameAs(during));
            }
        }
    }

    @Test public void openFittedZoomAndReachPartialLastGroup() throws Exception {
        android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        boolean previousAuto = prefs.getBoolean(SpectrogramUIViewState.AUTO_RANGE, false);
        // This scenario checks that the fixed scale survives both zoom and paging.
        prefs.edit().putBoolean(SpectrogramUIViewState.AUTO_RANGE, false).apply();
        model.clear();
        int count = 263699;
        File file = new File(app.getCacheDir(), "fit-" + System.nanoTime() + ".aswf");
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 5)) {
                for (int i = 0; i < count; i++) writer.write(new long[]{i, 1, 0, 0, 0}, 1000000);
                writer.complete();
            }
            SpectrogramArchive archive = new SpectrogramArchive();
            CancellationToken token = new CancellationToken();
            archive.append(new SpectrogramArchive.Part(file, 8, token));
            model.replace(archive.window(0, 512, token, ignored -> {}), archive, 0);
            SpectrogramUIViewState state = SpectrogramUIViewState.instance;
            state.onNewRecording(archive.id);
            state.resetVerticalScroll(false);
            int fitted;
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                waitForPage(0, count);
                fitted = model.takeSnapshot().stride();
                double ceiling = state.colorCeiling;
                assertTrue(ceiling > count / 2.0);
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertEquals(0, plot.getSnapshot().globalRow(plot.getVisibleStartRow()));
                    assertEquals(count - 1, plot.getSnapshot().globalRow(plot.getVisibleEndRow()));
                    assertTrue(plot.getSnapshot().storedRows() < 3073);
                    // Both gestures finish in one UI turn. The first page cannot be
                    // published yet, and the second gesture exceeds the old 64-event limit.
                    pinchTime(plot, .25f);
                    pinchTime(plot, .70f);
                });
                long until = SystemClock.elapsedRealtime() + 15000;
                while (model.takeSnapshot().stride() == fitted
                        && SystemClock.elapsedRealtime() < until) SystemClock.sleep(50);
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    long first = plot.getSnapshot().globalRow(plot.getVisibleStartRow());
                    long last = plot.getSnapshot().globalRow(plot.getVisibleEndRow());
                    assertTrue(last - first < count * .38);
                    assertEquals(.43, (first + last) / (2.0 * count), .055);
                    a.applySpectrumBin(4);
                });
                until = SystemClock.elapsedRealtime() + 15000;
                while (model.takeSnapshot().stride() != 4 && SystemClock.elapsedRealtime() < until)
                    SystemClock.sleep(50);
                screen.onActivity(a -> {
                    assertEquals(4, state.sbin);
                    assertEquals(ceiling, state.colorCeiling, 0);
                    a.findViewById(R.id.spgNext).performLongClick();
                });
                waitForPage(4, count);
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertEquals(count - 1, plot.getSnapshot().globalRow(plot.getVisibleEndRow()));
                    assertEquals(ceiling, state.colorCeiling, 0);
                    assertEquals(count - 2, plot.getSnapshot().frame(1, 4).segments.get(0)
                            .get(plot.getSnapshot().storedRows() - 1)[0], .001);
                    float x = plot.getWidth() * .6f, y = plot.getHeight() * .4f;
                    touch(plot, MotionEvent.ACTION_DOWN, x, y);
                    touch(plot, MotionEvent.ACTION_MOVE, x, y + 100);
                    touch(plot, MotionEvent.ACTION_UP, x, y + 100);
                    assertTrue(plot.getSnapshot().globalRow(plot.getVisibleEndRow()) < count - 1);
                    // Finish three more gestures before publishing any page.
                    // The last one must not overshoot the pending 1:1 scale.
                    pinchTime(plot, .5f);
                    pinchTime(plot, .5f);
                    pinchTime(plot, .4f, false);
                });
            }
            if (SpectrogramMemory.profile() == 0) {
                assertNotNull(archive.snapshot().get(0).blocks);
                instrumentation.runOnMainSync(() -> ((AtomSpectraApplication) app.getApplicationContext())
                        .onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW));
                assertNull(archive.snapshot().get(0).blocks);
                assertEquals(fitted - 1, archive.levels.pinchBin(archive.snapshot().get(0),
                        fitted - 1, Integer.MAX_VALUE));
            }
        } finally {
            prefs.edit().putBoolean(SpectrogramUIViewState.AUTO_RANGE, previousAuto).apply();
            SpectrogramUIViewState.instance.autoRange = previousAuto;
            model.clear();
            file.delete();
        }
    }

    @Test public void drawReverseCancelAndClearSlice() throws Exception {
        model.clear();
        File file = new File(app.getCacheDir(), "slice-" + System.nanoTime() + ".aswf");
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 5)) {
                for (int i = 0; i < 4000; i++) writer.write(new long[]{i, 1, 0, 2, 0}, 1000000);
                writer.complete();
            }
            SpectrogramArchive archive = new SpectrogramArchive();
            CancellationToken token = new CancellationToken();
            archive.append(new SpectrogramArchive.Part(file, 8, token));
            model.replace(SpectrogramBins.window(archive, 0, 4000, 4, token, p -> {}), archive, 0);
            SpectrogramUIViewState state = SpectrogramUIViewState.instance;
            state.onNewRecording(archive.id);
            state.fitTime = false;
            state.setSbin(4, PrefHelper.getASSharedPreferences(app));
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    AtomSpectraSpectrogramData.Snapshot snapshot = plot.getSnapshot();
                    float x = plot.getWidth() * .6f, y = plot.getHeight() * .25f, z = plot.getHeight() * .54f;
                    long first = snapshot.globalRow(plot.rowAt(y)), last = snapshot.globalRow(plot.rowAt(z)) + 3;
                    assertTrue(last > first && first >= 0);
                    a.findViewById(R.id.spgSelect).performClick();
                    touch(plot, MotionEvent.ACTION_DOWN, x, z);
                    touch(plot, MotionEvent.ACTION_MOVE, x, y);
                    assertFalse(state.fgSelected);
                    touch(plot, MotionEvent.ACTION_UP, x, y);
                    assertTrue(state.fgSelected);
                    assertEquals(first, snapshot.globalRow(state.fgLeftBound));
                    assertEquals(last, snapshot.globalRow(state.fgRightBound));
                    a.findViewById(R.id.spgBackground).performClick();
                    assertTrue(plot.sliceArmed() && plot.pickingBackground());
                    touch(plot, MotionEvent.ACTION_DOWN, x, y);
                    touch(plot, MotionEvent.ACTION_UP, x, z);
                    assertTrue(state.bgSelected);
                    assertEquals(first, snapshot.globalRow(state.bgLeftBound));
                    assertEquals(last, snapshot.globalRow(state.bgRightBound));
                    assertEquals(first, plot.sliceFirst());
                    assertEquals(last, plot.sliceLast());
                    a.clearRegion(true);
                    assertFalse(state.bgSelected);
                    assertTrue(state.fgSelected);
                    a.findViewById(R.id.spgBackground).performClick();
                    a.onBackPressed();
                    assertFalse(plot.sliceArmed());
                    assertFalse(a.isFinishing());
                    assertFalse(a.findViewById(R.id.spgMore).isLongClickable());
                    plot.armSlice(false);
                    touch(plot, MotionEvent.ACTION_DOWN, x, y);
                    touch(plot, MotionEvent.ACTION_CANCEL, x, y);
                    assertEquals(first, plot.sliceFirst());
                    assertEquals(last, plot.sliceLast());
                    if (!state.previewVisible) a.findViewById(R.id.buttonPreviewToggle).performClick();
                });
                screen.recreate();
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    assertTrue(state.fgSelected);
                    AtomSpectraSpectrogramView restored = a.findViewById(R.id.viewSpectrogram);
                    assertTrue(state.previewVisible);
                    assertTrue(restored.getSnapshot().globalRow(restored.getVisibleStartRow()) <= restored.sliceFirst());
                    assertTrue(restored.getSnapshot().globalRow(restored.getVisibleEndRow()) >= restored.sliceLast());
                    a.findViewById(R.id.buttonPreviewToggle).performClick();
                    a.clearRegion(false);
                    assertFalse(state.fgSelected);
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    plot.centerOn(plot.getSnapshot().atRow(0));
                    float x = plot.getWidth() * .6f;
                    a.findViewById(R.id.spgSelect).performClick();
                    touch(plot, MotionEvent.ACTION_DOWN, x, plot.getHeight() * .25f);
                    touch(plot, MotionEvent.ACTION_MOVE, x, plot.getHeight());
                });
                SystemClock.sleep(350);
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertTrue(plot.getSnapshot().globalRow(plot.getVisibleStartRow()) > 0);
                    touch(plot, MotionEvent.ACTION_UP, plot.getWidth() * .6f, plot.getHeight());
                    assertEquals(3L, plot.sliceLast() % 4);
                });
            }
        } finally {
            model.clear();
            file.delete();
        }
    }

    private void dragTime(AtomSpectraSpectrogramView plot, int pixels) {
        float y = plot.getHeight() / 2f;
        touch(plot, MotionEvent.ACTION_DOWN, 1, y);
        touch(plot, MotionEvent.ACTION_MOVE, 1, y - pixels);
        touch(plot, MotionEvent.ACTION_UP, 1, y - pixels);
    }

    private void appendRow(aswf8.AswfWriter.WriterSession writer, int row) throws Exception {
        long[] counts = {row, 1};
        writer.write(counts, 1000000);
        model.addDelta(counts, 1, row * 1000L, new double[]{0, 1}, RowTelemetry.EMPTY);
    }

    private void publishRows(ActivityScenario<AtomSpectraSpectrogram> screen) {
        long total = model.archive().total;
        AtomSpectraSpectrogramData.notifyUpdated(app);
        long until = SystemClock.elapsedRealtime() + 5000;
        long[] shown = {-1};
        do {
            screen.onActivity(a -> {
                AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                shown[0] = plot.getSnapshot().totalRows();
            });
            if (shown[0] == total) return;
            SystemClock.sleep(30);
        } while (SystemClock.elapsedRealtime() < until);
        assertEquals(total, shown[0]);
    }

    @Test public void probeTracksTheLastPartialGroupAndStopsAtCalibrationChanges() throws Exception {
        model.clear();
        File file = SpectrogramStorage.newRecording(app);
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        int previous = state.sbin;
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 2)) {
            model.startPart(app, new Spectrum(2), Uri.fromFile(file), "probe", null);
            for (int i = 0; i < 5; i++) appendRow(writer, i);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                String[] initial = new String[1];
                screen.onActivity(a -> {
                    a.applySpectrumBin(4);
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    MotionEvent tap = MotionEvent.obtain(0, 0, MotionEvent.ACTION_UP, plot.plotLeft() + 5, plot.probeY(4), 0);
                    try { assertTrue(a.onSingleTapConfirmed(tap)); }
                    finally { tap.recycle(); }
                    initial[0] = ((android.widget.TextView) a.findViewById(R.id.spgProbe)).getText().toString();
                    assertFalse(a.findViewById(R.id.probeDown).isEnabled());
                });
                appendRow(writer, 5);
                publishRows(screen);
                screen.onActivity(a -> {
                    android.widget.TextView probe = a.findViewById(R.id.spgProbe);
                    assertTrue(probe.isShown());
                    assertNotEquals(initial[0], probe.getText().toString());
                    assertFalse(a.findViewById(R.id.probeDown).isEnabled());
                });
                for (int i = 6; i < 9; i++) appendRow(writer, i);
                publishRows(screen);
                screen.onActivity(a -> assertTrue(a.findViewById(R.id.probeDown).isEnabled()));
                for (int i = 9; i < 12; i++) appendRow(writer, i);
                writer.write(new long[]{12, 1}, 1000000);
                model.addDelta(new long[]{12, 1}, 1, 12000, new double[]{0, 2}, RowTelemetry.EMPTY);
                publishRows(screen);
                screen.onActivity(a -> {
                    a.findViewById(R.id.probeDown).performClick();
                    assertTrue(a.findViewById(R.id.probeUp).isEnabled());
                    assertFalse(a.findViewById(R.id.probeDown).isEnabled());
                });
            }
            writer.complete();
        } finally {
            state.setSbin(previous, prefs);
            model.clear();
            file.delete();
        }
    }

    @Test public void liveScrollFollowsOnlyWhileLastRowIsVisible() throws Exception {
        model.clear();
        File file = SpectrogramStorage.newRecording(app);
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 2)) {
            model.startPart(app, new Spectrum(2), Uri.fromFile(file), "scroll", null);
            int rows = 3100; // Beyond even the largest live window.
            for (int i = 0; i < rows; i++) appendRow(writer, i);
            assertTrue(model.takeSnapshot().firstRow() > 0);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                long[] range = new long[2];
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    a.findViewById(R.id.spgNext).performLongClick();
                    assertEquals(rows - 1, plot.getSnapshot().globalRow(plot.getVisibleEndRow()));
                });
                appendRow(writer, rows);
                publishRows(screen);
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertEquals(rows, plot.getSnapshot().globalRow(plot.getVisibleEndRow()));
                    dragTime(plot, -40 * plot.linePixels());
                    range[0] = plot.getSnapshot().globalRow(plot.getVisibleStartRow());
                    range[1] = plot.getSnapshot().globalRow(plot.getVisibleEndRow());
                    assertTrue(range[1] < rows);
                });
                appendRow(writer, rows + 1);
                publishRows(screen);
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertEquals(range[0], plot.getSnapshot().globalRow(plot.getVisibleStartRow()));
                    assertEquals(range[1], plot.getSnapshot().globalRow(plot.getVisibleEndRow()));
                    a.findViewById(R.id.spgNext).performClick();
                });
                waitForPage(1, rows + 2);
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertEquals(rows + 1, plot.getSnapshot().globalRow(plot.getVisibleEndRow()));
                    dragTime(plot, -40 * plot.linePixels());
                    dragTime(plot, 40 * plot.linePixels());
                    assertEquals(rows + 1, plot.getSnapshot().globalRow(plot.getVisibleEndRow()));
                });
                appendRow(writer, rows + 2);
                appendRow(writer, rows + 3);
                publishRows(screen);
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertEquals(rows + 3, plot.getSnapshot().globalRow(plot.getVisibleEndRow()));
                });
            }
            writer.complete();
        } finally {
            model.clear();
            file.delete();
        }
    }

    @Test public void liveUpdateKeepsFittedHistorySelection() throws Exception {
        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
        File file = SpectrogramStorage.newRecording(app);
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean preview = state.previewVisible;
        try {
            data.startPart(app, new Spectrum(2), Uri.fromFile(file), "scroll", null);
            for (int i = 0; i < 500; i++)
                data.addDelta(new long[]{1, 2}, 1, i * 1000L, new double[]{0, 1}, RowTelemetry.EMPTY);
            AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
            data.hold(page);
            data.addDelta(new long[]{1, 2}, 1, 500000, new double[]{0, 1}, RowTelemetry.EMPTY);
            instrumentation.runOnMainSync(() -> {
                state.onNewRecording(data.getRecordingId());
                state.previewVisible = true;
                state.selectRegion(false);
                state.setSelection(page.atRow(0), page.atRow(0), page.atRow(50), page.atRow(220));
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                plot.layout(0, 0, 800, 600);
                plot.renderSpectrogram(page, state, true);
                plot.previewVisibilityChanged(true);
                plot.layout(0, 0, 800, 360);
                long first = page.globalRow(plot.getVisibleStartRow());
                long last = page.globalRow(plot.getVisibleEndRow());
                assertTrue(first <= 50 && last >= 220 && last < 499);
                AtomSpectraSpectrogramData.Snapshot next = data.snapshotForDisplay(state.autoScroll);
                plot.renderSpectrogram(next, state, false);
                assertEquals(first, next.globalRow(plot.getVisibleStartRow()));
                assertEquals(last, next.globalRow(plot.getVisibleEndRow()));
            });
        } finally {
            data.clear();
            state.onNewRecording("");
            state.previewVisible = preview;
            file.delete();
        }
    }

    @Test public void initialOverviewUsesTheLaidOutPlotAndHonorsEarlyTouch() throws Exception {
        model.clear();
        File file = new File(app.getCacheDir(), "fit-" + System.nanoTime() + ".aswf");
        try {
            long[] counts = new long[1024];
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), counts.length)) {
                for (int i = 0; i < 2048; i++) {
                    counts[0] = i + 1;
                    writer.write(counts, 1000000);
                }
                writer.complete();
            }
            for (int rows : new int[]{512, 2048}) {
                checkInitialOverview(file, rows, true, false);
                checkInitialOverview(file, rows, false, false);
            }
            checkInitialOverview(file, 2048, true, true);
        } finally {
            file.delete();
        }
    }

    private void checkInitialOverview(File file, int rows, boolean interrupt, boolean pinch) throws Exception {
        SpectrogramArchive archive = new SpectrogramArchive();
        CancellationToken token = new CancellationToken();
        archive.append(new SpectrogramArchive.Part(file, 8, token));
        AtomSpectraSpectrogramData first = archive.window(0, rows, token, ignored -> {});
        try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            screen.onActivity(a -> {
                AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                android.view.View status = a.findViewById(R.id.spgOverviewStatus);
                model.replace(first, archive, 0);
                SpectrogramUIViewState state = SpectrogramUIViewState.instance;
                state.onNewRecording(archive.id);
                a.publishPage(-1, 0);
                assertEquals(android.view.View.GONE, status.getVisibility());
                if (rows == archive.total) {
                    // A complete raw page can exceed the reduced budget before first draw.
                    a.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW);
                }
                if (pinch) {
                    SpectrogramZoomTest.pinch(plot, true, true, () -> {}, () -> {});
                } else if (interrupt) {
                    // Dispatch through the Activity's OnTouchListener as a real gesture does.
                    long now = SystemClock.uptimeMillis();
                    for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL}) {
                        MotionEvent event = MotionEvent.obtain(now, now, action, 100, 100, 0);
                        try { plot.dispatchTouchEvent(event); }
                        finally { event.recycle(); }
                    }
                }
                // Drive layout and pre-draw in this turn, before any posted task can run.
                plot.layout(0, 0, 720, 600);
                plot.getViewTreeObserver().dispatchOnPreDraw();
                assertEquals(!interrupt, state.fitTime);
                assertEquals(interrupt ? android.view.View.GONE : android.view.View.VISIBLE,
                        status.getVisibility());
            });
            if (!interrupt) {
                waitForPage(0, archive.total);
                assertTrue(model.takeSnapshot().storedRows() <= SpectrogramMemory.rows());
            } else if (rows == archive.total) {
                long until = SystemClock.elapsedRealtime() + 5000;
                while (model.takeSnapshot().storedRows() > 512 && SystemClock.elapsedRealtime() < until)
                    SystemClock.sleep(25);
                assertTrue(model.takeSnapshot().storedRows() <= 512);
                assertEquals(1, model.takeSnapshot().stride());
                assertFalse(SpectrogramUIViewState.instance.fitTime);
                if (pinch) assertFalse(SpectrogramUIViewState.instance.fitChannels);
            }
        } finally {
            SpectrogramMemory.reset();
            model.clear();
        }
    }

    @Test public void archiveScrollSeekAndRotation() throws Exception {
        model.clear();
        int count = AtomSpectraSpectrogramData.MAX_ROWS + 1;
        File file = new File(app.getCacheDir(), "large-" + System.nanoTime() + ".aswf");
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 5)) {
            for (int i = 0; i < count; i++) writer.write(new long[]{i, 1, 0, 0, 0}, 1000000);
            writer.complete();
        }
        try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            CountDownLatch loaded = new CountDownLatch(1);
            screen.onActivity(a -> new SpectrogramLoader(a).open(Collections.singletonList(Uri.fromFile(file)),
                    () -> {
                        // Enter detail mode before the next layout can schedule automatic fitting.
                        SpectrogramUIViewState.instance.fitTime = false;
                        loaded.countDown();
                    }, () -> {}));
            assertTrue("No range dialog expected", loaded.await(30, TimeUnit.SECONDS));
            screen.recreate();
            // A high-density display may fit the loader's entire raw page at ×4.
            // Leave enough data for a forward drag and a nonzero next page start
            // even with the two-screen read-ahead window.
            int[] lines = new int[1];
            screen.onActivity(a -> lines[0] = ((AtomSpectraSpectrogramView)
                    a.findViewById(R.id.viewSpectrogram)).linesPerScreen());
            int rawRows = 4 * (lines[0] * 3 / 2 + 32);
            if (model.rowCount() < rawRows) {
                SpectrogramArchive source = model.archive();
                assertTrue(model.moveWindow(source.window(0, rawRows, new CancellationToken(),
                        ignored -> {}, null), source, 0));
                screen.recreate();
            }
            String id = model.getRecordingId();
            assertEquals(count, model.takeSnapshot().totalRows());
            assertEquals(0, model.takeSnapshot().firstRow());
            assertTrue(model.rowCount() < count);
            String firstMap = model.getMapSnapshot().recordingId;
            int anchor = (model.rowCount() / 4 - 3) * 4;
            screen.onActivity(a -> {
                AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                SpectrogramUIViewState state = SpectrogramUIViewState.instance;
                state.setSbin(4, PrefHelper.getASSharedPreferences(a));
                state.selectRegion(false);
                state.fgLeftBound = plot.getSnapshot().atRow(anchor);
                state.fgRightBound = plot.getSnapshot().atRow(anchor + 3);
                plot.renderSpectrogram(plot.getSnapshot(), state, false);
                float y = plot.getHeight() / 2f;
                touch(plot, MotionEvent.ACTION_DOWN, 1, y);
                // Stop six groups beyond the raw page. A 100000-pixel swipe now
                // correctly reaches the very end instead of losing the excess.
                int dy = (model.rowCount() / 4 - plot.linesPerScreen() + 6) * plot.linePixels();
                touch(plot, MotionEvent.ACTION_MOVE, 1, y - dy);
                touch(plot, MotionEvent.ACTION_UP, 1, y - dy);
            });
            waitForMove(0);
            long middle = model.takeSnapshot().firstRow();
            assertTrue("Offset " + middle + ", window " + model.rowCount() + ", anchor " + anchor, middle < model.rowCount());
            screen.onActivity(a -> {
                AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                assertEquals(anchor + 12 + 6 * 4 - plot.linesPerScreen() * 4,
                        plot.getSnapshot().globalRow(plot.getVisibleStartRow()));
            });
            assertEquals(anchor, model.takeSnapshot().globalRow(SpectrogramUIViewState.instance.fgLeftBound));
            assertEquals(anchor + 3, model.takeSnapshot().globalRow(SpectrogramUIViewState.instance.fgRightBound));
            assertNotEquals(firstMap, model.getMapSnapshot().recordingId);
            AtomSpectraSpectrogramData.Snapshot moved = model.takeSnapshot();
            AtomSpectraSpectrogramView.SelectionBound left = SpectrogramUIViewState.instance.fgLeftBound;
            AtomSpectraSpectrogramView.SelectionBound right = SpectrogramUIViewState.instance.fgRightBound;
            AtomSpectraSpectrogramData.SegmentExportRange range = moved.resolveExportRanges(
                    left.segmentIndex, left.rowIndex, right.segmentIndex, right.rowIndex).get(0);
            SpectrogramRangeExporter.Sum sum = new SpectrogramRangeExporter.Sum();
            try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
                SpectrogramRangeExporter.sumAswf(reader, range.fileFromDelta, range.fileToDelta + 1,
                        sum, new CancellationToken(), () -> {});
            }
            assertEquals(4L * anchor + 6, sum.counts[0]);
            assertEquals(4000000L, sum.micros);
            screen.onActivity(a -> {
                SpectrogramUIViewState state = SpectrogramUIViewState.instance;
                AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                AtomSpectraSpectrogramView.SelectionBound partial = moved.atRow(anchor + 1);
                state.setSelection(partial, right, partial, right);
                plot.renderSpectrogram(moved, state, false);
                plot.alignSelection(true);
                assertEquals(anchor + 1, moved.globalRow(plot.getFgLeftHandleRow()));
                assertEquals(anchor, moved.globalRow(plot.getBgLeftHandleRow()));
                plot.renderSpectrogram(moved, state, false);
                plot.alignSelection(false);
                assertEquals(anchor + 1, moved.globalRow(plot.getBgLeftHandleRow()));
                assertEquals(anchor, moved.globalRow(plot.getFgLeftHandleRow()));
                state.setSbin(1, PrefHelper.getASSharedPreferences(a));
                state.fgRightBound = state.fgLeftBound;
                android.view.View latest = a.findViewById(R.id.spgNext);
                assertTrue(latest.isShown());
                latest.performLongClick();
            });
            waitForMove(middle);
            screen.recreate();
            screen.onActivity(a -> {
                AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                AtomSpectraSpectrogramData.Snapshot snapshot = plot.getSnapshot();
                assertEquals(count, snapshot.firstRow() + snapshot.rowCount());
                assertEquals(count - 1, snapshot.globalRow(plot.getVisibleEndRow()));
                assertEquals(count - 1, snapshot.getSegments().get(0).getSpectrogram().get(snapshot.rowCount() - 1)[0], 0);
                assertEquals(id, model.getRecordingId());
                SpectrogramUIViewState saved = SpectrogramUIViewState.instance;
                assertFalse(saved.fgLost);
                assertTrue(saved.fgSelected);
                assertEquals(anchor + 1, snapshot.globalRow(saved.fgLeftBound));
                assertEquals(anchor + 1, snapshot.freeze(saved.fgLeftBound, saved.fgRightBound).get(0).fileFromDelta);
                assertNull(plot.rowAt(plot.getHeight() - 1));
                float y = plot.getHeight() / 2f;
                touch(plot, MotionEvent.ACTION_DOWN, 1, y);
                touch(plot, MotionEvent.ACTION_MOVE, 1, y + 100000);
                touch(plot, MotionEvent.ACTION_UP, 1, y + 100000);
            });
            long end = count - model.rowCount();
            waitForMove(end);
            assertTrue(model.takeSnapshot().firstRow() < end);
            CountDownLatch finished = new CountDownLatch(1);
            java.util.concurrent.atomic.AtomicBoolean accepted = new java.util.concurrent.atomic.AtomicBoolean();
            File invalid = File.createTempFile("invalid", ".txt", app.getCacheDir());
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(invalid)) {
                out.write("FORMAT: 0\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            screen.onActivity(a -> new SpectrogramLoader(a).open(java.util.Arrays.asList(
                    Uri.fromFile(file), Uri.fromFile(invalid)),
                    () -> accepted.set(true), finished::countDown));
            assertTrue(finished.await(10, TimeUnit.SECONDS));
            instrumentation.waitForIdleSync();
            assertFalse(accepted.get());
            assertTrue(invalid.exists());
            assertTrue(invalid.delete());
            assertEquals(id, model.getRecordingId());
        } finally {
            model.clear();
            file.delete();
        }
    }

    @Test public void recordingRetainsOriginalFixWhenReceptionDeteriorates() throws Exception {
        org.junit.Assume.assumeTrue(android.os.Build.VERSION.SDK_INT >= 28);
        instrumentation.getUiAutomation().grantRuntimePermission(app.getPackageName(),
                android.Manifest.permission.ACCESS_COARSE_LOCATION);
        instrumentation.getUiAutomation().grantRuntimePermission(app.getPackageName(),
                android.Manifest.permission.ACCESS_FINE_LOCATION);
        // A while-in-use location grant also requires a resumed foreground activity.
        try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            long until = SystemClock.elapsedRealtime() + 5000;
            while (!AppPermissions.isLocationGranted(app) && SystemClock.elapsedRealtime() < until)
                SystemClock.sleep(50);
            assertTrue(AppPermissions.isLocationGranted(app));
            GPSLocator locator = new GPSLocator(app);
            locator.hasGPS = true;
            assertNull(locator.recordingFix());
            Location fix = new Location("gps");
            fix.setTime(1700000000000L);
            fix.setAccuracy(5);
            fix.setLatitude(51);
            fix.setLongitude(28);
            fix.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos() - 120000000000L);
            locator.rememberLastKnown(fix);
            assertEquals(28, locator.recordingFix().getLongitude(), 0);
            fix.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos());
            fix.setLongitude(30);
            locator.onLocationChanged(fix);
            fix.setLongitude(50);
            fix.setAccuracy(500);
            locator.onLocationChanged(fix);
            Location saved = locator.recordingFix();
            assertNotNull(saved);
            assertEquals(30, saved.getLongitude(), 0);
            assertEquals(1700000000000L, saved.getTime());
            saved.setLongitude(11);
            assertEquals(30, locator.recordingFix().getLongitude(), 0);
            locator.setActive(false);
            assertNull(locator.recordingFix());
        }
    }

    @Test public void searchKeepsOriginalPositionsAndCheckedFiles() {
        try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            screen.onActivity(a -> {
                boolean[] selected = new boolean[3];
                SpectrogramSearch search = new SpectrogramSearch(a,
                        java.util.Arrays.asList("up", "Лес.aswf", "Test.aswf"), true, true, "",
                        new SpectrogramSearch.Listener() {
                            public void query(String text) {}
                            public boolean checked(int i) { return selected[i]; }
                            public void choose(int i, boolean on) { selected[i] = on; }
                        });
                android.widget.EditText query = (android.widget.EditText) search.view.getChildAt(0);
                android.widget.ListView list = (android.widget.ListView) search.view.getChildAt(1);
                query.setText("EST");
                assertEquals(2, list.getCount());
                list.performItemClick(null, 1, 1);
                assertTrue(selected[2]);
                query.setText("лес");
                assertEquals("Лес.aswf", list.getItemAtPosition(1));
                assertFalse(list.isItemChecked(1));
                query.setText("");
                assertTrue(list.isItemChecked(2));
            });
        }
    }

    @Test public void loadingAcrossActivityRecreationDeliversOnce() throws Exception {
        model.clear();
        File file = new File(app.getCacheDir(), "reload-" + System.nanoTime() + ".aswf");
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 3)) {
            writer.write(new long[]{1, 2, 3}, 1000000);
            writer.complete();
        }
        try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            SpectrogramLoader[] loader = new SpectrogramLoader[1];
            CountDownLatch loaded = new CountDownLatch(1);
            screen.onActivity(a -> {
                loader[0] = new SpectrogramLoader(a);
                loader[0].openLocal(Collections.singletonList(file), () -> fail("Detached activity"), () -> {});
                loader[0].detach();
            });
            screen.recreate();
            screen.onActivity(a -> loader[0].attach(a, loaded::countDown, () -> {}));
            assertTrue(loaded.await(15, TimeUnit.SECONDS));
            assertEquals(1, model.rowCount());
        } finally { model.clear(); file.delete(); }
    }
}
