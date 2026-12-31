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

    private boolean touch(android.view.View view, int action, float x, float y) {
        // Model a measured drag followed by a pause, not a 1 ms fling.
        if (action == MotionEvent.ACTION_DOWN) gestureStart = SystemClock.uptimeMillis() - 600;
        long offset = action == MotionEvent.ACTION_DOWN ? 0 : action == MotionEvent.ACTION_MOVE ? 450 : 600;
        MotionEvent event = MotionEvent.obtain(gestureStart, gestureStart + offset, action, x, y, 0);
        try { return view.onTouchEvent(event); }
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

    @Test public void delayedPageStopsInertiaAtItsEdgeButAllowsImmediateReverseDrag() throws Exception {
        File file = new File(app.getCacheDir(), "coast-" + System.nanoTime() + ".aswf");
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        int previousBin = state.sbin;
        boolean previousFit = state.fitTime;
        AtomSpectraSpectrogramView[] views = new AtomSpectraSpectrogramView[1];
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 4)) {
                for (int i = 0; i < 800; i++) writer.write(new long[]{1, i, 0, 0}, 1000000);
                writer.complete();
            }
            SpectrogramArchive archive = new SpectrogramArchive();
            CancellationToken token = new CancellationToken();
            archive.append(new SpectrogramArchive.Part(file, 8, token));
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.replace(archive.window(200, 500, token, ignored -> {}), archive, 200);
            AtomSpectraSpectrogramData.Snapshot snapshot = data.takeSnapshot();
            instrumentation.runOnMainSync(() -> {
                state.onNewRecording(archive.id);
                state.fitTime = false;
                state.sbin = 1;
                state.project(snapshot);
                // Detached to keep automatic animation frames and worker publication out of this interval.
                AtomSpectraSpectrogramView plot = views[0] = new AtomSpectraSpectrogramView(app);
                plot.layout(0, 0, 720, 780);
                plot.renderSpectrogram(snapshot, state, false);
                plot.alignTop(snapshot.atRow(200));
                assertEquals(200, snapshot.globalRow(plot.getVisibleStartRow()));
                long time = SystemClock.uptimeMillis() - 48;
                for (int i = 0; i <= 6; i++) {
                    int action = i == 0 ? MotionEvent.ACTION_DOWN :
                            i == 6 ? MotionEvent.ACTION_UP : MotionEvent.ACTION_MOVE;
                    MotionEvent e = MotionEvent.obtain(time, time + i * 8L, action, 1, 180 + i * 60, 0);
                    try { assertTrue(plot.dispatchTouchEvent(e)); } finally { e.recycle(); }
                }
                assertTrue(plot.scrollingTime());
            });
            SystemClock.sleep(40); // Advance the Android scroller to a nonzero step.
            instrumentation.runOnMainSync(() -> {
                views[0].computeScroll();
                views[0].computeScroll();
                assertTrue("A pending page should briefly keep the fling", views[0].scrollingTime());
                assertEquals(200, snapshot.globalRow(views[0].getVisibleStartRow()));
            });
            SystemClock.sleep(500); // Longer than the 450 ms grace period for a delayed page.
            instrumentation.runOnMainSync(() -> {
                AtomSpectraSpectrogramView plot = views[0];
                plot.computeScroll();
                assertFalse("No unconsumed fling after the deadline", plot.scrollingTime());
                assertEquals(200, snapshot.globalRow(plot.getVisibleStartRow()));
                assertTrue(touch(plot, MotionEvent.ACTION_DOWN, 1, 460));
                assertTrue(touch(plot, MotionEvent.ACTION_MOVE, 1, 310));
                assertTrue(touch(plot, MotionEvent.ACTION_MOVE, 1, 210));
                assertTrue(snapshot.globalRow(plot.getVisibleStartRow()) > 200);
                assertTrue(touch(plot, MotionEvent.ACTION_CANCEL, 1, 210));
            });
        } finally {
            instrumentation.runOnMainSync(() -> {
                if (views[0] != null) views[0].stopMotion();
                state.onNewRecording("");
                state.sbin = previousBin;
                state.fitTime = previousFit;
            });
            assertTrue(file.delete() || !file.exists());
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

    private void replaceLevelsFile(File file, int rows, long value, long stamp) throws Exception {
        if (file.exists()) assertTrue(file.delete());
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 5)) {
            for (int i = 0; i < rows; i++) writer.write(new long[]{value, 1, 0, 0, 0}, 1000000);
            writer.complete();
        }
        assertTrue(file.setLastModified(stamp));
        assertEquals(stamp, file.lastModified());
    }

    @Test public void changedPartInvalidatesEveryCachedScaleAndShortHistoryRejectsTheOldRange() throws Exception {
        File file = new File(app.getCacheDir(), "levels-change-" + System.nanoTime() + ".aswf");
        long stamp = 1700000000000L;
        SpectrogramMemory.reset();
        try {
            replaceLevelsFile(file, 160, 3, stamp);
            SpectrogramArchive source = new SpectrogramArchive();
            CancellationToken token = new CancellationToken();
            SpectrogramArchive.Part part = new SpectrogramArchive.Part(file, 8, token);
            source.append(part);
            SpectrogramLevels levels = source.levels;
            assertTrue(SpectrogramMemory.levelRows() >= 300);
            AtomSpectraSpectrogramData.Snapshot original =
                    levels.window(source, 0, 160, 8, token, p -> {}, true).takeSnapshot();
            assertEquals(3, original.getSegments().get(0).getSpectrogram().get(0)[0], 0);
            assertEquals(4, levels.pinchBin(part, 5, Integer.MAX_VALUE));
            levels.window(source, 0, 160, 1, token, p -> {}, false);
            long length = file.length();
            replaceLevelsFile(file, 160, 2, stamp + 60000);
            assertEquals(length, file.length());
            AtomSpectraSpectrogramData.Snapshot raw =
                    levels.window(source, 0, 160, 1, token, p -> {}, false).takeSnapshot();
            assertEquals(2, raw.getSegments().get(0).getSpectrogram().get(159)[0], 0);
            assertEquals(5, levels.pinchBin(part, 5, Integer.MAX_VALUE));
            assertEquals(3, original.getSegments().get(0).getSpectrogram().get(0)[0], 0);
            AtomSpectraSpectrogramData.Snapshot fresh =
                    levels.window(source, 0, 160, 8, token, p -> {}, true).takeSnapshot();
            assertEquals(2, fresh.getSegments().get(0).getSpectrogram().get(19)[0], 0);
            assertEquals(4, levels.pinchBin(part, 5, Integer.MAX_VALUE));
            // A provider can preserve the modification date while replacing the archive.
            replaceLevelsFile(file, 159, 2, stamp + 60000);
            assertNotEquals(length, file.length());
            for (int bin : new int[]{8, 1, 4}) {
                assertEquals("ASWF history changed", assertThrows(java.io.IOException.class,
                        () -> levels.window(source, 0, 160, bin, token, p -> fail(), false)).getMessage());
            }
            assertEquals(5, levels.pinchBin(part, 5, Integer.MAX_VALUE));
            assertThrows(java.io.IOException.class, () -> source.window(0, 160, token, n -> fail()));
            assertThrows(java.io.IOException.class, () ->
                    SpectrogramBins.window(source, 0, 160, 4, token, n -> fail()));
            replaceLevelsFile(file, 160, 1, stamp + 60000);
            assertEquals(1, levels.window(source, 0, 160, 4, token, p -> {}, false)
                    .takeSnapshot().getSegments().get(0).getSpectrogram().get(39)[0], 0);
        } finally {
            if (file.exists()) assertTrue(file.delete());
            SpectrogramMemory.reset();
        }
    }

    @Test public void nearestCompleteLevelWinsAcrossThePartialTailAndLiveReadsBypassTheCache() throws Exception {
        File file = new File(app.getCacheDir(), "levels-tail-" + System.nanoTime() + ".aswf");
        SpectrogramMemory.reset();
        try {
            replaceLevelsFile(file, 1981, 4, 1700000000000L);
            SpectrogramArchive source = new SpectrogramArchive();
            CancellationToken token = new CancellationToken();
            SpectrogramArchive.Part part = new SpectrogramArchive.Part(file, 8, token);
            source.append(part);
            SpectrogramLevels levels = source.levels;
            // A 66-row overview also builds the 33- and 11-row detail levels.
            // Each has a final group of just one original row.
            assertTrue(SpectrogramMemory.levelRows() >= 273);
            levels.window(source, 0, 1981, 66, token, p -> {}, true);
            assertEquals(33, levels.pinchBin(part, 44, 273));
            assertEquals(66, levels.pinchBin(part, 47, 273));
            assertEquals(11, levels.pinchBin(part, 10, 273));
            assertEquals(47, levels.pinchBin(part, 47, 272));
            for (int bin : new int[]{11, 33, 66}) {
                AtomSpectraSpectrogramData.Snapshot page = levels.window(source, 0, 1981, bin,
                        token, p -> fail("complete level read the file again"), false).takeSnapshot();
                assertEquals(1981, page.rowCount());
                assertEquals(1980 / bin + 1, page.storedRows());
                AtomSpectraSpectrogramData.SegmentData segment = page.getSegments().get(0);
                assertEquals(1, segment.getDurations().get(1980 / bin), 0);
                assertEquals(4, segment.getSpectrogram().get(1980 / bin)[0], 0);
            }
            levels.retainOverview(92);
            assertEquals(10, levels.pinchBin(part, 10, 92));
            assertEquals(33, levels.pinchBin(part, 44, 92));
            assertEquals(66, levels.pinchBin(part, 47, 92));
            source.live = true;
            replaceLevelsFile(file, 1981, 9, 1700000001000L);
            for (int bin : new int[]{1, 33}) {
                AtomSpectraSpectrogramData.Snapshot page = levels.window(source, 1980, 1, bin,
                        token, p -> {}, false).takeSnapshot();
                assertEquals(1, page.rowCount());
                assertEquals(9, page.getSegments().get(0).getSpectrogram().get(0)[0], 0);
            }
        } finally {
            SpectrogramMemory.reset();
            if (file.exists()) assertTrue(file.delete());
        }
    }

    @Test public void trimmedLevelsRejectLatePublicationAndProtectTheFittedOverview() throws Exception {
        File file = new File(app.getCacheDir(), "levels-epoch-" + System.nanoTime() + ".aswf");
        SpectrogramMemory.reset();
        try {
            replaceLevelsFile(file, 160, 4, 1700000000000L);
            SpectrogramArchive source = new SpectrogramArchive();
            CancellationToken token = new CancellationToken();
            SpectrogramArchive.Part part = new SpectrogramArchive.Part(file, 8, token);
            source.append(part);
            SpectrogramLevels levels = source.levels;
            assertTrue(SpectrogramMemory.levelRows() >= 300);
            assertThrows(java.io.IOException.class, () ->
                    levels.window(source, 1, 80, 8, token, p -> fail(), true));
            boolean[] trimmed = {false};
            AtomSpectraSpectrogramData.Snapshot page = levels.window(source, 0, 160, 8, token, p -> {
                if (!trimmed[0]) {
                    trimmed[0] = true;
                    levels.clear();
                }
            }, true).takeSnapshot();
            assertTrue(trimmed[0]);
            assertEquals(20, page.storedRows());
            assertEquals(4, page.getSegments().get(0).getSpectrogram().get(19)[0], 0);
            assertNull(part.blocks);
            assertEquals(7, levels.pinchBin(part, 7, Integer.MAX_VALUE));
            levels.window(source, 0, 160, 8, token, p -> {}, true);
            levels.window(source, 0, 64, 1, token, p -> {}, false);
            levels.window(source, 40, 100, 5, token, p -> {}, false);
            assertEquals(8, levels.pinchBin(part, 7, Integer.MAX_VALUE));
            levels.retainOverview(20);
            assertEquals(8, levels.pinchBin(part, 7, 20));
            assertEquals(5, levels.pinchBin(part, 5, 20));
            assertEquals(20, levels.window(source, 0, 160, 8, token, p -> fail("overview evicted"), false)
                    .takeSnapshot().storedRows());
            levels.retainOverview(19);
            assertEquals(7, levels.pinchBin(part, 7, Integer.MAX_VALUE));
            SpectrogramMemory.trim();
            for (int bin : new int[]{1, 8}) {
                AtomSpectraSpectrogramData.Snapshot next =
                        levels.window(source, 0, 160, bin, token, p -> {}, true).takeSnapshot();
                assertEquals(160 / bin, next.storedRows());
                assertEquals(4, next.getSegments().get(0).getSpectrogram().get(0)[0], 0);
            }
            assertEquals(7, levels.pinchBin(part, 7, Integer.MAX_VALUE));
        } finally {
            SpectrogramMemory.reset();
            if (file.exists()) assertTrue(file.delete());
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
            for (int fallback = 0; fallback < 3; fallback++) {
                source.live = fallback == 0;
                source.failure = fallback == 1 ? new java.io.IOException("verification failed") : null;
                if (fallback == 2) SpectrogramMemory.trim();
                try {
                    int[] rows = {0};
                    SpectrogramRangeExporter.Sum raw = SpectrogramSelectionSums.readBlocks(source, crossing, token,
                            new SpectrogramBlockSums.Progress() {
                                @Override public void run() { rows[0]++; }
                                @Override public void advance(long count) { fail("Unexpected cached block"); }
                            });
                    assertEquals(533, rows[0]);
                    assertArrayEquals(directSum.counts, raw.counts);
                    assertEquals(directSum.micros, raw.micros);
                    if (source.failure != null) {
                        SpectrogramEventFrame.Interval cut = new SpectrogramEventFrame.Interval(23, 555, 0, 0);
                        assertSame(source.failure, assertThrows(java.io.IOException.class,
                                () -> new SpectrogramEventAnalysis(source, null, cut, token)));
                    }
                } finally {
                    SpectrogramMemory.reset();
                    source.live = false;
                    source.failure = null;
                }
            }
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
                if (i == 64) assertFalse("Pinch must change the projection before UP", before.sameAs(during));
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
                    // The last spread enlarges the pending raw rows without subdividing counts.
                    pinchTime(plot, .5f);
                    pinchTime(plot, .5f);
                    pinchTime(plot, .4f);
                });
                until = SystemClock.elapsedRealtime() + 15000;
                while (model.takeSnapshot().stride() != 1 && SystemClock.elapsedRealtime() < until)
                    SystemClock.sleep(50);
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertEquals(1, state.sbin);
                    assertEquals(1, plot.getSnapshot().stride());
                    int height = plot.spectrogramPlotHeightPx(plot.getHeight());
                    long row = plot.getSnapshot().globalRow(plot.rowAt(height * .4f));
                    assertTrue("Raw rows must stay enlarged after publication",
                            plot.probeY(row + 1) - plot.probeY(row) > (float) height / plot.linesPerScreen());
                    assertEquals(ceiling, state.colorCeiling, 0);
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
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String binKey = Constants.CONFIG.CONF_SPG_SBIN;
        String previewKey = Constants.CONFIG.CONF_SPG_PREVIEW_VISIBLE;
        int bin = state.sbin;
        boolean preview = state.previewVisible, fit = state.fitTime;
        Integer savedBin = prefs.contains(binKey) ? prefs.getInt(binKey, 1) : null;
        Boolean savedPreview = prefs.contains(previewKey) ? prefs.getBoolean(previewKey, false) : null;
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
            state.onNewRecording(archive.id);
            state.fitTime = false;
            state.setSbin(4, prefs);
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
            state.onNewRecording("");
            state.sbin = bin;
            state.fitTime = fit;
            state.previewVisible = preview;
            SharedPreferences.Editor restore = prefs.edit();
            if (savedBin == null) restore.remove(binKey);
            else restore.putInt(binKey, savedBin);
            if (savedPreview == null) restore.remove(previewKey);
            else restore.putBoolean(previewKey, savedPreview);
            restore.apply();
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

    @Test public void liveGroupsReuseCompleteRowsAndRestartAtEachPart() throws Exception {
        File first = new File(app.getCacheDir(), "prior-" + System.nanoTime() + ".aswf");
        File second = new File(app.getCacheDir(), "writing-" + System.nanoTime() + ".aswf");
        try {
            for (File file : new File[]{first, second}) {
                try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 2)) {
                    for (int i = 0; i < 27; i++) writer.write(new long[]{i, file == first ? 1 : 7}, 1000000);
                    writer.complete();
                }
            }
            CancellationToken token = new CancellationToken();
            SpectrogramArchive source = new SpectrogramArchive();
            source.live = true;
            source.append(new SpectrogramArchive.Part(first, 8, token));
            SpectrogramArchive.Part tail = new SpectrogramArchive.Part(second, 8, token);
            tail.count = 23;
            source.append(tail);
            AtomSpectraSpectrogramData old = SpectrogramBins.window(source, 0, 50, 10, token, ignored -> {});
            for (int i = 0; i < 4; i++) source.advance();
            AtomSpectraSpectrogramData.Snapshot shifted = SpectrogramBins.window(
                    source, 10, 44, 10, token, ignored -> {}, old).takeSnapshot();
            AtomSpectraSpectrogramData.Snapshot direct = SpectrogramBins.window(
                    source, 10, 44, 10, token, ignored -> {}).takeSnapshot();
            assertEquals(44, shifted.rowCount());
            assertEquals(2, shifted.getSegments().size());
            assertSame(old.takeSnapshot().getSegments().get(0).getSpectrogram().get(1),
                    shifted.getSegments().get(0).getSpectrogram().get(0));
            assertEquals(50, old.rowCount());
            for (int part = 0; part < 2; part++) {
                AtomSpectraSpectrogramData.SegmentData a = direct.getSegments().get(part);
                AtomSpectraSpectrogramData.SegmentData b = shifted.getSegments().get(part);
                assertEquals(a.getRowCount(), b.getRowCount());
                assertEquals(a.getDurations(), b.getDurations());
                assertEquals(a.getTimestamps(), b.getTimestamps());
                for (int i = 0; i < a.chart.size(); i++) {
                    assertArrayEquals(a.getSpectrogram().get(i), b.getSpectrogram().get(i), 0);
                    assertArrayEquals(a.chart.get(i).peaks, b.chart.get(i).peaks, 0);
                    assertEquals(a.chart.get(i).gap, b.chart.get(i).gap);
                }
            }
        } finally {
            first.delete();
            second.delete();
        }
    }

    @Test public void explicitLiveOverviewRegroupsBeforeTheFirstRowLeavesTheScreen() throws Exception {
        model.clear();
        File file = SpectrogramStorage.newRecording(app);
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        int originalBin = state.sbin;
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 2)) {
            model.startPart(app, new Spectrum(2), Uri.fromFile(file), "overview", null);
            appendRow(writer, 0);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                int[] lines = new int[1];
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    state.fitTime = true;
                    state.resetVerticalScroll(true);
                    a.showLiveTail();
                    lines[0] = plot.linesPerScreen();
                    assertTrue(lines[0] > 1);
                });
                for (int i = 1; i <= lines[0]; i++) appendRow(writer, i);
                writer.syncCheckpoint();
                publishRows(screen);
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertTrue(state.fitTime);
                    assertEquals(2, state.sbin);
                    assertEquals(0, plot.getSnapshot().globalRow(plot.getVisibleStartRow()));
                    assertEquals(lines[0], plot.getSnapshot().globalRow(plot.getVisibleEndRow()));
                });
            }
            writer.complete();
        } finally {
            model.clear();
            state.onNewRecording("");
            state.setSbin(originalBin, PrefHelper.getASSharedPreferences(app));
            file.delete();
        }
    }

    @Test public void wideLivePageKeepsItsGridThroughFollowAndPartialGroup() throws Exception {
        model.clear();
        int originalBin = SpectrogramUIViewState.instance.sbin;
        File file = SpectrogramStorage.newRecording(app);
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 2)) {
            model.startPart(app, new Spectrum(2), Uri.fromFile(file), "wide", null);
            for (int i = 0; i < 4534; i++) appendRow(writer, i);
            writer.syncCheckpoint();
            SpectrogramArchive source = model.archive();
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                AtomSpectraSpectrogramData grouped = SpectrogramBins.window(source, 1140, 3394, 10,
                        new CancellationToken(), ignored -> {});
                long[] viewport = new long[2];
                screen.onActivity(a -> {
                    SpectrogramUIViewState state = SpectrogramUIViewState.instance;
                    assertTrue(model.moveWindow(grouped, source, 1140));
                    state.fitTime = false;
                    state.clearIntervalZoom();
                    state.setSbin(10, PrefHelper.getASSharedPreferences(a));
                    state.intervalBin = 10;
                    state.intervalLines = 340;
                    state.resetVerticalScroll(true);
                    a.showLiveTail();
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    viewport[0] = plot.getSnapshot().globalRow(plot.getVisibleStartRow());
                    viewport[1] = plot.linePixels();
                    assertTrue(viewport[0] < 4534 - 3072);
                    assertEquals(4533, plot.getSnapshot().globalRow(plot.getVisibleEndRow()));
                });
                appendRow(writer, 4534);
                writer.syncCheckpoint();
                publishRows(screen);
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertEquals(viewport[0], plot.getSnapshot().globalRow(plot.getVisibleStartRow()));
                    assertEquals(viewport[1], plot.linePixels());
                    assertEquals(4534, plot.getSnapshot().globalRow(plot.getVisibleEndRow()));
                    assertEquals(10, plot.getSnapshot().stride());
                    assertTrue(a.findViewById(R.id.spgNext).performLongClick());
                    assertEquals(viewport[0], plot.getSnapshot().globalRow(plot.getVisibleStartRow()));
                });
                for (int i = 4535; i <= 4540; i++) appendRow(writer, i);
                writer.syncCheckpoint();
                publishRows(screen);
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertEquals(viewport[0] + 10, plot.getSnapshot().globalRow(plot.getVisibleStartRow()));
                    assertEquals(4540, plot.getSnapshot().globalRow(plot.getVisibleEndRow()));
                    assertEquals(viewport[1], plot.linePixels());
                });
                screen.moveToState(androidx.lifecycle.Lifecycle.State.CREATED);
                appendRow(writer, 4541);
                writer.syncCheckpoint();
                screen.recreate();
                screen.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED);
                waitForPage(10, 4542);
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertEquals(4541, plot.getSnapshot().globalRow(plot.getVisibleEndRow()));
                    assertEquals(viewport[0] + 10, plot.getSnapshot().globalRow(plot.getVisibleStartRow()));
                    assertTrue(SpectrogramUIViewState.instance.autoScroll);
                });
                appendRow(writer, 4542);
                writer.syncCheckpoint();
                publishRows(screen);
                waitForPage(10, 4543);
            }
            writer.complete();
        } finally {
            model.clear();
            SpectrogramUIViewState.instance.onNewRecording("");
            SpectrogramUIViewState.instance.setSbin(originalBin, PrefHelper.getASSharedPreferences(app));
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

    @Test public void oversizedOverviewKeepsTheLoadedPageAndSelectionUsable() throws Exception {
        model.clear();
        File prefix = new File(app.getCacheDir(), "overview-limit-" + System.nanoTime() + ".aswf");
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(prefix.getPath(), 2)) {
            for (int i = 0; i < 10; i++) writer.write(new long[]{i + 1, 0}, 1000000);
            writer.complete();
        }
        try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            screen.onActivity(a -> {
                AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                SpectrogramUIViewState state = SpectrogramUIViewState.instance;
                // Keep only the real first page in memory. The archive index advertises
                // more rows than the overview can represent even at its largest group size.
                for (long total : new long[]{Integer.MAX_VALUE / 2L + 1, 4_000_000_000L}) {
                    SpectrogramArchive archive = new SpectrogramArchive();
                    archive.append(new SpectrogramArchive.Part(prefix,
                            "A", 2, total));
                    AtomSpectraSpectrogramData first = new AtomSpectraSpectrogramData();
                    first.addWindowSegment(null, 8, 0, "A");
                    for (int i = 0; i < 10; i++) first.addDelta(new long[]{i + 1, 0}, 1, (i + 1) * 1000L,
                            new double[]{0, 1}, RowTelemetry.EMPTY);
                    model.replace(first, archive, 0);
                    state.onNewRecording(archive.id);
                    state.autoScroll = false;
                    state.fgSelected = true;
                    AtomSpectraSpectrogramData.Snapshot page = model.takeSnapshot();
                    state.setSelection(page.atRow(0), page.atRow(0), page.atRow(1), page.atRow(3));
                    a.publishPage(-1, 0);
                    // Sufficient height can make the stride representable, but the
                    // global row index still exceeds the independent rendering limit.
                    boolean justOverLimit = total == Integer.MAX_VALUE / 2L + 1;
                    plot.layout(0, 0, 720, justOverLimit ? 12000 : 600);
                    if (justOverLimit) assertTrue((long) plot.linesPerScreen() *
                            SpectrogramUIViewState.MAX_SBIN >= total);
                    plot.getViewTreeObserver().dispatchOnPreDraw();
                    assertFalse(state.fitTime);
                    assertEquals(1, state.sbin);
                    assertSame(archive, plot.getSnapshot().source);
                    assertEquals(total, plot.getSnapshot().totalRows());
                    assertEquals(10, plot.getSnapshot().rowCount());
                    assertEquals(0, plot.getSnapshot().firstRow());
                    assertEquals(10, plot.getSnapshot().getSegments().get(0).getSpectrogram().get(9)[0], 0);
                    assertEquals(1, page.globalRow(state.fgLeftBound));
                    assertEquals(3, page.globalRow(state.fgRightBound));
                    assertEquals(android.view.View.GONE, a.findViewById(R.id.spgOverviewStatus).getVisibility());
                }
            });
        } finally { model.clear(); assertTrue(prefix.delete()); }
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

    @Test public void delayedPageStopsInertiaAtBoundaryAndAcceptsAnImmediateReverseDrag() throws Exception {
        AtomSpectraSpectrogramData page = new AtomSpectraSpectrogramData();
        page.addWindowSegment(Uri.EMPTY, 8, 0, "A");
        for (int i = 0; i < 800; i++)
            page.addDelta(new long[]{1, i}, 1, 1700000000000L + i * 1000L,
                    new double[]{0, 1}, RowTelemetry.EMPTY);
        SpectrogramArchive source = new SpectrogramArchive();
        source.append(new SpectrogramArchive.Part(new File(app.getCacheDir(), "delayed"), "A", 2, 1600));
        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
        data.replace(page, source, 0);
        AtomSpectraSpectrogramView[] view = new AtomSpectraSpectrogramView[1];
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        try {
            // Keep the page fixed. Advance real OverScroller frames without a loader or a main-thread sleep.
            instrumentation.runOnMainSync(() -> {
                state.onNewRecording(source.id);
                state.autoScroll = state.fitTime = false;
                AtomSpectraSpectrogramView plot = view[0] = new AtomSpectraSpectrogramView(app);
                plot.layout(0, 0, 900, 960);
                state.project(data.takeSnapshot());
                plot.renderSpectrogram(data.takeSnapshot(), state, false);
                plot.centerOn(plot.getSnapshot().atRow(799));
                assertEquals(799, plot.getSnapshot().globalRow(plot.getVisibleEndRow()));
                flick(plot, 240);
                assertTrue(plot.scrollingTime());
            });
            SystemClock.sleep(45);
            instrumentation.runOnMainSync(() -> {
                view[0].computeScroll();
                assertTrue(view[0].scrollingTime());
            });
            SystemClock.sleep(500);
            instrumentation.runOnMainSync(() -> {
                AtomSpectraSpectrogramView plot = view[0];
                plot.computeScroll();
                assertFalse(plot.scrollingTime());
                assertEquals(799, plot.getSnapshot().globalRow(plot.getVisibleEndRow()));
                touch(plot, MotionEvent.ACTION_DOWN, 1, 300);
                touch(plot, MotionEvent.ACTION_MOVE, 1, 520);
                touch(plot, MotionEvent.ACTION_UP, 1, 520);
                assertTrue(plot.getSnapshot().globalRow(plot.getVisibleEndRow()) < 799);
                assertFalse(plot.scrollingTime());
            });
        } finally {
            instrumentation.runOnMainSync(() -> state.onNewRecording(""));
        }
    }

    @Test public void flickCoastsAcrossRawPageAndReverseStopsAtFirstRow() throws Exception {
        File file = new File(app.getCacheDir(), "coast-" + System.nanoTime() + ".aswf");
        model.clear();
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 5)) {
                for (int i = 0; i < 16000; i++) writer.write(new long[]{i, 1, 0, 0, 0}, 1000000);
                writer.complete();
            }
            CancellationToken token = new CancellationToken();
            SpectrogramArchive source = new SpectrogramArchive();
            source.append(new SpectrogramArchive.Part(file, 8, token));
            model.replace(source.window(0, 720, token, ignored -> {}), source, 0);
            SpectrogramUIViewState state = SpectrogramUIViewState.instance;
            state.onNewRecording(source.id);
            state.fitTime = false;
            state.autoScroll = false;
            state.setSbin(1, PrefHelper.getASSharedPreferences(app));
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                long[] positions = new long[3];
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertEquals(1, plot.getSnapshot().stride());
                    int pitch = plot.linePixels();
                    int height = plot.getHeight() - plot.spectrogramPlotHeightPx(plot.getHeight());
                    plot.layout(0, 0, plot.getWidth(), height + 510 * pitch);
                    positions[0] = plot.getSnapshot().globalRow(plot.getVisibleStartRow());
                    flick(plot, 180 * pitch);
                    positions[1] = plot.getSnapshot().globalRow(plot.getVisibleStartRow());
                    assertTrue(positions[1] > positions[0]);
                });
                long end = SystemClock.uptimeMillis() + 12000;
                do {
                    screen.onActivity(a -> {
                        AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                        positions[2] = plot.getSnapshot().globalRow(plot.getVisibleStartRow());
                    });
                    if (positions[2] > positions[1] + 30 && model.takeSnapshot().firstRow() > 0) break;
                    SystemClock.sleep(40);
                } while (SystemClock.uptimeMillis() < end);
                assertTrue(java.util.Arrays.toString(positions), positions[2] > positions[1] + 30);
                assertTrue("expected a new page", model.takeSnapshot().firstRow() > 0);
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    flick(plot, -plot.getHeight() * 2);
                });
                end = SystemClock.uptimeMillis() + 12000;
                do {
                    screen.onActivity(a -> {
                        AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                        positions[2] = plot.getSnapshot().globalRow(plot.getVisibleStartRow());
                    });
                    if (positions[2] == 0) break;
                    SystemClock.sleep(40);
                } while (SystemClock.uptimeMillis() < end);
                assertEquals(0, positions[2]);
                assertSame(source, model.archive());
            }
        } finally {
            model.clear();
            assertTrue(file.delete());
        }
    }

    private void flick(AtomSpectraSpectrogramView plot, int distance) {
        long t = SystemClock.uptimeMillis() - 48;
        for (int i = 0; i <= 6; i++) {
            int action = i == 0 ? MotionEvent.ACTION_DOWN : i == 6 ? MotionEvent.ACTION_UP : MotionEvent.ACTION_MOVE;
            MotionEvent event = MotionEvent.obtain(t, t + i * 8, action, 1,
                    plot.getHeight() / 2f - distance * i / 6f, 0);
            try { plot.dispatchTouchEvent(event); } finally { event.recycle(); }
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

                // A reversed pair rounds outwards, without reordering or widening the background.
                state.setSelection(partial, right, right, partial);
                plot.renderSpectrogram(moved, state, false);
                plot.alignSelection(false);
                assertEquals(anchor + 3, moved.globalRow(plot.getFgLeftHandleRow()));
                assertEquals(anchor, moved.globalRow(plot.getFgRightHandleRow()));
                assertEquals(anchor + 1, moved.globalRow(plot.getBgLeftHandleRow()));
                assertEquals(anchor + 3, moved.globalRow(plot.getBgRightHandleRow()));
                state.setSelection(partial, right, partial, right);
                plot.renderSpectrogram(moved, state, false);
                plot.alignSelection(false);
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

    @Test public void delayedOpenCannotReplaceANewerPageOrItsSelection() throws Exception {
        model.clear();
        org.junit.rules.TemporaryFolder sandbox = new org.junit.rules.TemporaryFolder(app.getCacheDir());
        sandbox.create();
        try {
            File old = new File(sandbox.getRoot(), "old.aswf");
            File current = new File(sandbox.getRoot(), "current.aswf");
            replaceLevelsFile(old, 37, 17, 1700000000000L);
            replaceLevelsFile(current, 12, 42, 1700000001000L);
            byte[] original = java.nio.file.Files.readAllBytes(old.toPath());
            CancellationToken token = new CancellationToken();
            SpectrogramArchive newer = new SpectrogramArchive();
            newer.append(new SpectrogramArchive.Part(current, 8, token));
            AtomSpectraSpectrogramData window = newer.window(0, 12, token, p -> {});
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                java.util.concurrent.atomic.AtomicInteger published = new java.util.concurrent.atomic.AtomicInteger();
                java.util.concurrent.atomic.AtomicInteger completed = new java.util.concurrent.atomic.AtomicInteger();
                CountDownLatch finished = new CountDownLatch(1);
                SpectrogramUIViewState state = SpectrogramUIViewState.instance;
                screen.onActivity(a -> {
                    SpectrogramLoader loader = new SpectrogramLoader(a);
                    loader.openLocal(Collections.singletonList(old), published::incrementAndGet, () -> {
                        completed.incrementAndGet();
                        finished.countDown();
                    });
                    // Publish the replacement on the same UI turn, before the queued completion.
                    model.replace(window, newer, 0);
                    state.onNewRecording(newer.id);
                    state.fitTime = false;
                    state.selectRegion(false);
                    state.fgLeftBound = model.takeSnapshot().project(3);
                    state.fgRightBound = model.takeSnapshot().project(7);
                    a.publishPage(-1, 0);
                });
                assertTrue(finished.await(10, TimeUnit.SECONDS));
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    assertEquals(1, completed.get());
                    assertEquals(0, published.get());
                    assertSame(newer, model.archive());
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertSame(newer, plot.getSnapshot().source);
                    assertEquals(3, plot.sliceFirst());
                    assertEquals(7, plot.sliceLast());
                    assertEquals(42, plot.getSnapshot().getSegments().get(0).getSpectrogram().get(0)[0], 0);
                });
                assertArrayEquals(original, java.nio.file.Files.readAllBytes(old.toPath()));
            }
        } finally {
            model.clear();
            sandbox.delete();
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
            java.util.concurrent.atomic.AtomicInteger deliveries = new java.util.concurrent.atomic.AtomicInteger();
            Runnable success = () -> {
                deliveries.incrementAndGet();
                loaded.countDown();
            };
            screen.onActivity(a -> loader[0].attach(a, success, () -> {}));
            assertTrue(loaded.await(15, TimeUnit.SECONDS));
            screen.onActivity(a -> loader[0].detach());
            screen.recreate();
            screen.onActivity(a -> loader[0].attach(a, success, () -> {}));
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            assertEquals(1, deliveries.get());
            assertEquals(1, model.rowCount());
        } finally { model.clear(); file.delete(); }
    }

    @Test public void importProgressSurvivesDetachAndReopensAfterDialogDismissal() throws Exception {
        Class<?> jobType = Class.forName("org.fe57.atomspectra.SpectrogramLoader$Job");
        android.app.Activity[] old = new android.app.Activity[1];
        SpectrogramLoader[] loader = new SpectrogramLoader[1];
        try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            screen.onActivity(a -> {
                old[0] = a;
                loader[0] = new SpectrogramLoader(a);
                Object job = java.lang.reflect.Proxy.newProxyInstance(SpectrogramLoader.class.getClassLoader(),
                        new Class<?>[]{jobType}, (p, m, args) -> null);
                call(loader[0], "run", new Class<?>[]{jobType}, job);
                loader[0].detach();
                call(loader[0], "importProgress", new Class<?>[]{boolean.class, long.class, long.class}, true, 0L, 4L);
                assertNull(read(loader[0], "importSheet"));
            });
            screen.recreate();
            screen.onActivity(a -> {
                try {
                    loader[0].attach(a, () -> {}, () -> {});
                    android.app.Dialog dialog = (android.app.Dialog) read(loader[0], "importSheet");
                    assertTrue(dialog.isShowing());
                    assertNotSame(old[0], a);
                    assertTrue(old[0].isDestroyed());
                    assertSame(a, read(dialog, "owner"));
                    android.widget.ProgressBar bar = (android.widget.ProgressBar) read(loader[0], "importBar");
                    assertEquals(a.getString(R.string.water_verify, 0L, 4L),
                            ((android.widget.TextView) read(loader[0], "importNote")).getText().toString());
                    assertEquals(500, bar.getProgress());
                    call(loader[0], "importProgress", new Class<?>[]{boolean.class, long.class, long.class}, true, 4L, 4L);
                    assertSame(dialog, read(loader[0], "importSheet"));
                    assertEquals(a.getString(R.string.water_verify, 4L, 4L),
                            ((android.widget.TextView) read(loader[0], "importNote")).getText().toString());
                    assertEquals(1000, bar.getProgress());
                    dialog.dismiss();
                    call(loader[0], "importProgress", new Class<?>[]{boolean.class, long.class, long.class}, false, 0L, 0L);
                    Object reopened = read(loader[0], "importSheet");
                    assertNotSame(dialog, reopened);
                    assertTrue(((android.app.Dialog) reopened).isShowing());
                    assertTrue(((android.widget.ProgressBar) read(loader[0], "importBar")).isIndeterminate());
                    assertEquals(a.getString(R.string.water_convert, 0L),
                            ((android.widget.TextView) read(loader[0], "importNote")).getText().toString());
                } finally { loader[0].detach(); }
            });
        }
    }

    @Test public void loaderDropsLateProgressAndDeliveryWhenOwnerLeaves() throws Exception {
        Class<?> jobType = Class.forName("org.fe57.atomspectra.SpectrogramLoader$Job");
        for (boolean rotate : new boolean[]{false, true}) {
            java.util.concurrent.atomic.AtomicInteger done = new java.util.concurrent.atomic.AtomicInteger();
            java.util.concurrent.atomic.AtomicInteger accepted = new java.util.concurrent.atomic.AtomicInteger();
            SpectrogramLoader[] loader = new SpectrogramLoader[1];
            AtomSpectraSpectrogram[] owner = new AtomSpectraSpectrogram[1];
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> {
                    owner[0] = a;
                    loader[0] = new SpectrogramLoader(a);
                    loader[0].attach(a, accepted::incrementAndGet, done::incrementAndGet);
                    Object job = java.lang.reflect.Proxy.newProxyInstance(SpectrogramLoader.class.getClassLoader(),
                            new Class<?>[]{jobType}, (p, m, args) -> null);
                    call(loader[0], "run", new Class<?>[]{jobType}, job);
                    android.app.Dialog dialog = (android.app.Dialog) read(loader[0], "dialog");
                    assertTrue(dialog.isShowing());
                    dialog.dismiss();
                    call(loader[0], "progress", new Class<?>[]{int.class, long.class},
                            R.string.spectrogram_loading_dialog_message, 1L);
                    assertFalse(dialog.isShowing());
                    if (!rotate) {
                        a.finish();
                        assertTrue(a.isFinishing());
                    }
                });
                if (rotate) {
                    screen.recreate();
                    assertTrue(owner[0].isDestroyed());
                    assertFalse(owner[0].isFinishing());
                }
                InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                    call(loader[0], "post", new Class<?>[]{Runnable.class}, (Runnable) accepted::incrementAndGet);
                    assertEquals(1, done.get());
                    assertEquals(0, accepted.get());
                    assertNull(read(loader[0], "dialog"));
                    loader[0].cancel();
                    assertEquals(1, done.get());
                });
            }
        }
    }

    @Test public void cancelledLoaderDeliversCompletionOnceWithoutReopeningProgress() throws Exception {
        Class<?> jobType = Class.forName("org.fe57.atomspectra.SpectrogramLoader$Job");
        java.util.concurrent.atomic.AtomicInteger done = new java.util.concurrent.atomic.AtomicInteger();
        SpectrogramLoader[] loader = new SpectrogramLoader[1];
        try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            screen.onActivity(a -> {
                loader[0] = new SpectrogramLoader(a);
                loader[0].attach(a, () -> {}, done::incrementAndGet);
                Object job = java.lang.reflect.Proxy.newProxyInstance(SpectrogramLoader.class.getClassLoader(),
                        new Class<?>[]{jobType}, (p, m, args) -> null);
                call(loader[0], "run", new Class<?>[]{jobType}, job);
                loader[0].cancel();
                assertEquals(0, done.get());
                loader[0].detach();
            });
            screen.recreate();
            screen.onActivity(a -> {
                try {
                    loader[0].attach(a, () -> {}, done::incrementAndGet);
                    assertNull(read(loader[0], "importSheet"));
                    assertNull(read(loader[0], "dialog"));
                    call(loader[0], "post", new Class<?>[]{Runnable.class}, (Runnable) () -> fail("Cancelled completion ran"));
                    assertEquals(1, done.get());
                    loader[0].cancel();
                    assertEquals(1, done.get());
                } finally { loader[0].detach(); }
            });
        }
    }

    private static Object call(Object target, String name, Class<?>[] types, Object... args) {
        try {
            java.lang.reflect.Method method = target.getClass().getDeclaredMethod(name, types);
            method.setAccessible(true);
            return method.invoke(target, args);
        }
        catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }
    private static Object read(Object target, String name) {
        try {
            java.lang.reflect.Field field = target.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return field.get(target);
        }
        catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }

    @Test public void timeLookupUsesStrictEdgesAcrossFilesAndRejectsMissingTimes() throws Exception {
        long base = 1700000000000L;
        File a = new File(app.getCacheDir(), "time-a-" + System.nanoTime() + ".aswf");
        File b = new File(app.getCacheDir(), "time-b-" + System.nanoTime() + ".aswf");
        File unknown = new File(app.getCacheDir(), "time-unknown-" + System.nanoTime() + ".aswf");
        try {
            for (File file : new File[]{a, b}) {
                long offset = file == a ? 0 : 5000;
                try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 3)) {
                    for (int i = 0; i < 3; i++)
                        writer.write(aswf8.Spectrum.of((base + offset + (i + 1) * 1000) * 10000,
                                1000000, 1, i, 0, new long[]{i, 1, 0}, null, null));
                    writer.complete();
                }
            }
            CancellationToken token = new CancellationToken();
            SpectrogramArchive source = new SpectrogramArchive();
            source.append(new SpectrogramArchive.Part(a, 8, token));
            source.append(new SpectrogramArchive.Part(b, 8, token));
            assertTrue(SpectrogramIntervals.hasOrderedTimes(source));
            assertEquals(0, SpectrogramIntervals.find(source, base, true));
            assertEquals(1, SpectrogramIntervals.find(source, base + 1000, true));
            assertEquals(0, SpectrogramIntervals.find(source, base + 1000, false));
            assertEquals(3, SpectrogramIntervals.find(source, base + 4000, true));
            assertEquals(2, SpectrogramIntervals.find(source, base + 4000, false));
            assertEquals(5, SpectrogramIntervals.find(source, base + 8000, false));
            assertEquals(-1, SpectrogramIntervals.find(source, base + 8000, true));
            assertEquals(-1, SpectrogramIntervals.find(source, base, false));
            assertEquals("—", SpectrogramIntervals.format(0, base));
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(unknown.getPath(), 3)) {
                writer.write(new long[]{1, 0, 0}, 1000000);
                writer.complete();
            }
            SpectrogramArchive missing = new SpectrogramArchive();
            missing.append(new SpectrogramArchive.Part(unknown, 8, token));
            assertThrows(java.io.IOException.class, () -> SpectrogramIntervals.find(missing, base, true));
            assertThrows(java.io.IOException.class, () -> SpectrogramIntervals.find(missing, base, false));
        } finally { a.delete(); b.delete(); unknown.delete(); }
    }

    private interface IntervalFields {
        void use(AtomSpectraSpectrogram activity, android.widget.EditText from,
                 android.widget.EditText to, android.view.View apply);
    }

    private void intervalFields(ActivityScenario<AtomSpectraSpectrogram> screen, IntervalFields action) {
        intervalFields(screen, R.string.water_apply, action);
    }

    private void intervalFields(ActivityScenario<AtomSpectraSpectrogram> screen, int confirm, IntervalFields action) {
        java.util.concurrent.atomic.AtomicBoolean found = new java.util.concurrent.atomic.AtomicBoolean();
        long deadline = SystemClock.elapsedRealtime() + 10000;
        while (!found.get() && SystemClock.elapsedRealtime() < deadline) {
            screen.onActivity(a -> {
                for (android.view.View root : android.view.inspector.WindowInspector.getGlobalWindowViews()) {
                    java.util.ArrayList<android.view.View> from = new java.util.ArrayList<>();
                    java.util.ArrayList<android.view.View> to = new java.util.ArrayList<>();
                    java.util.ArrayList<android.view.View> apply = new java.util.ArrayList<>();
                    root.findViewsWithText(from, a.getString(R.string.water_from), android.view.View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
                    root.findViewsWithText(to, a.getString(R.string.water_to), android.view.View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
                    root.findViewsWithText(apply, a.getString(confirm), android.view.View.FIND_VIEWS_WITH_TEXT);
                    if (from.size() == 1 && to.size() == 1 && apply.size() == 1
                            && from.get(0) instanceof android.widget.EditText && to.get(0) instanceof android.widget.EditText) {
                        action.use(a, (android.widget.EditText) from.get(0), (android.widget.EditText) to.get(0), apply.get(0));
                        found.set(true);
                        return;
                    }
                }
            });
            if (!found.get()) SystemClock.sleep(40);
        }
        assertTrue("Interval dialog did not appear", found.get());
    }

    @Test @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    public void rowIntervalDialogRejectsInvalidInputAndAppliesInclusiveRows() throws Exception {
        model.clear();
        File file = new File(app.getCacheDir(), "row-dialog-" + System.nanoTime() + ".aswf");
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 3)) {
                for (int i = 0; i < 100; i++) writer.write(new long[]{i, 1, 0}, 1000000);
                writer.complete();
            }
            CancellationToken token = new CancellationToken();
            SpectrogramArchive source = new SpectrogramArchive();
            source.append(new SpectrogramArchive.Part(file, 8, token));
            model.replace(source.window(0, 100, token, ignored -> {}), source, 0);
            SpectrogramUIViewState state = SpectrogramUIViewState.instance;
            state.onNewRecording(source.id);
            state.fitTime = false;
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> a.editRegion(false));
                intervalFields(screen, (a, from, to, apply) -> {
                    from.setText("0");
                    to.setText("101");
                    assertTrue(apply.performClick());
                    assertNotNull(from.getError());
                    assertNotNull(to.getError());
                    from.setText("20");
                    to.setText("10");
                    assertTrue(apply.performClick());
                    assertNull(from.getError());
                    assertNull(to.getError());
                    java.util.ArrayList<android.view.View> errors = new java.util.ArrayList<>();
                    apply.getRootView().findViewsWithText(errors, a.getString(R.string.row_order),
                            android.view.View.FIND_VIEWS_WITH_TEXT);
                    assertEquals(1, errors.size());
                    assertTrue(errors.get(0).isShown());
                    assertFalse(state.fgSelected);
                    from.setText("11");
                    to.setText("15");
                    assertTrue(apply.performClick());
                });
                long deadline = SystemClock.elapsedRealtime() + 10000;
                while (!state.fgSelected && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(40);
                screen.onActivity(a -> {
                    assertTrue(state.fgSelected);
                    AtomSpectraSpectrogramData.Snapshot page = model.takeSnapshot();
                    assertEquals(10, page.globalRow(state.fgLeftBound));
                    assertEquals(14, page.globalRow(state.fgRightBound));
                    assertEquals(10, page.getSegments().get(0).getSpectrogram().get(10)[0], 0);
                });
            }
        } finally { model.clear(); file.delete(); }
    }

    private void dragPosition(android.view.View view, float from, float to, boolean cancel) {
        float y = view.getHeight() / 2f, width = view.getWidth();
        touch(view, MotionEvent.ACTION_DOWN, from * width, y);
        touch(view, MotionEvent.ACTION_MOVE, (from + to) * width / 2, y);
        touch(view, MotionEvent.ACTION_MOVE, to * width, y);
        touch(view, cancel ? MotionEvent.ACTION_CANCEL : MotionEvent.ACTION_UP, to * width, y);
    }

    @Test public void timelineDragClampsAtEndAndCancelKeepsViewport() throws Exception {
        model.clear();
        File file = new File(app.getCacheDir(), "timeline-drag-" + System.nanoTime() + ".aswf");
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 3)) {
                for (int i = 0; i < 16000; i++) writer.write(new long[]{i, 1, 0}, 1000000);
                writer.complete();
            }
            CancellationToken token = new CancellationToken();
            SpectrogramArchive source = new SpectrogramArchive();
            source.append(new SpectrogramArchive.Part(file, 8, token));
            model.replace(source.window(0, 1000, token, ignored -> {}), source, 0);
            state.onNewRecording(source.id);
            state.fitTime = false;
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> {
                    android.view.View timeline = a.findViewById(R.id.spgLocation);
                    assertTrue(timeline.isShown() && timeline.getWidth() > 0);
                    dragPosition(timeline, .05f, 1.2f, true);
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertEquals(0, plot.getSnapshot().globalRow(plot.getVisibleStartRow()));
                    dragPosition(timeline, .05f, 1.2f, false);
                });
                java.util.concurrent.atomic.AtomicBoolean atEnd = new java.util.concurrent.atomic.AtomicBoolean();
                long deadline = SystemClock.elapsedRealtime() + 15000;
                while (!atEnd.get() && SystemClock.elapsedRealtime() < deadline) {
                    screen.onActivity(a -> {
                        AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                        atEnd.set(plot.getSnapshot().globalRow(plot.getVisibleEndRow()) == 15999);
                    });
                    if (!atEnd.get()) SystemClock.sleep(50);
                }
                assertTrue("Timeline did not reach the final row", atEnd.get());
                screen.onActivity(a -> {
                    android.view.View timeline = a.findViewById(R.id.spgLocation);
                    dragPosition(timeline, .95f, .05f, false);
                });
                java.util.concurrent.atomic.AtomicBoolean movedBack = new java.util.concurrent.atomic.AtomicBoolean();
                deadline = SystemClock.elapsedRealtime() + 15000;
                while (!movedBack.get() && SystemClock.elapsedRealtime() < deadline) {
                    screen.onActivity(a -> {
                        AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                        long last = plot.getSnapshot().globalRow(plot.getVisibleEndRow());
                        movedBack.set(last >= 0 && last < 15999);
                    });
                    if (!movedBack.get()) SystemClock.sleep(50);
                }
                assertTrue("Reverse timeline drag did not move the viewport", movedBack.get());
                screen.onActivity(a -> assertTrue(a.findViewById(R.id.spgPrevious).performLongClick()));
                java.util.concurrent.atomic.AtomicBoolean atStart = new java.util.concurrent.atomic.AtomicBoolean();
                deadline = SystemClock.elapsedRealtime() + 15000;
                while (!atStart.get() && SystemClock.elapsedRealtime() < deadline) {
                    screen.onActivity(a -> {
                        AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                        atStart.set(plot.getSnapshot().globalRow(plot.getVisibleStartRow()) == 0);
                    });
                    if (!atStart.get()) SystemClock.sleep(50);
                }
                assertTrue("Long press previous did not return to first row", atStart.get());
            }
        } finally { model.clear(); file.delete(); }
    }
    private SpectrogramPositionView positionTimeline(long first, long last, long total) {
        SpectrogramPositionView view = new SpectrogramPositionView(app, null);
        view.layout(0, 0, 400, 160);
        view.setRange(first, last, total);
        return view;
    }

    private Bitmap positionBitmap(SpectrogramPositionView view) {
        Bitmap bitmap = Bitmap.createBitmap(view.getWidth(), view.getHeight(), Bitmap.Config.ARGB_8888);
        view.draw(new Canvas(bitmap));
        return bitmap;
    }

    @Test public void emptyAndVeryShortTimelineNeverPan() {
        instrumentation.runOnMainSync(() -> {
            java.util.ArrayList<Long> seeks = new java.util.ArrayList<>();
            SpectrogramPositionView empty = positionTimeline(0, -1, 0);
            empty.onSeek(left -> seeks.add(left));
            assertFalse(empty.performClick());
            assertFalse(touch(empty, MotionEvent.ACTION_DOWN, 20, 80));
            assertFalse(touch(empty, MotionEvent.ACTION_MOVE, 320, 80));
            assertFalse(touch(empty, MotionEvent.ACTION_UP, 320, 80));
            assertFalse(touch(empty, MotionEvent.ACTION_CANCEL, 320, 80));
            assertTrue(seeks.isEmpty());
            Bitmap pixels = Bitmap.createBitmap(400, 160, Bitmap.Config.ARGB_8888);
            try {
                Canvas canvas = new Canvas(pixels);
                canvas.drawColor(0xff123456);
                empty.draw(canvas);
                assertEquals("An empty recording must not draw a position band", 0xff123456, pixels.getPixel(200, 80));
            } finally { pixels.recycle(); }

            SpectrogramPositionView shortView = positionTimeline(0, 2, 3);
            shortView.onSeek(left -> seeks.add(left));
            int[] clicks = {0};
            shortView.setOnClickListener(v -> clicks[0]++);
            assertTrue(touch(shortView, MotionEvent.ACTION_DOWN, 100, 80));
            assertTrue(touch(shortView, MotionEvent.ACTION_UP, 100, 80));
            assertEquals("A tap on a short timeline is still a click", 1, clicks[0]);
            assertTrue(seeks.isEmpty());
            assertTrue(touch(shortView, MotionEvent.ACTION_DOWN, 20, 80));
            assertTrue(touch(shortView, MotionEvent.ACTION_MOVE, 200, 80));
            assertTrue(touch(shortView, MotionEvent.ACTION_UP, 380, 80));
            assertEquals("The whole short recording already fits: a drag is not a click", 1, clicks[0]);
            assertTrue("A fully visible short recording has nowhere to pan", seeks.isEmpty());
        });
    }

    @Test public void cancelledDragRestoresBandAndNextGestureClampsAtBoundaries() {
        instrumentation.runOnMainSync(() -> {
            SpectrogramPositionView view = positionTimeline(20, 39, 100);
            java.util.ArrayList<Long> seeks = new java.util.ArrayList<>();
            view.onSeek(left -> seeks.add(left));
            Bitmap committed = positionBitmap(view);
            Bitmap dragged = null;
            try {
                assertTrue(touch(view, MotionEvent.ACTION_DOWN, 100, 80));
                assertTrue(touch(view, MotionEvent.ACTION_MOVE, 300, 80));
                dragged = positionBitmap(view);
                assertFalse("Dragging should display the moved band before release", committed.sameAs(dragged));
                assertTrue(seeks.isEmpty());
                assertTrue(touch(view, MotionEvent.ACTION_CANCEL, 300, 80));
                Bitmap restored = positionBitmap(view);
                try {
                    assertTrue("Cancelled touch must redraw the committed viewport band", committed.sameAs(restored));
                } finally { restored.recycle(); }
                assertTrue("Cancelled touch must not seek", seeks.isEmpty());

                // New gestures start at both outer edges and clamp the requested row to the viewport limits.
                assertTrue(touch(view, MotionEvent.ACTION_DOWN, 399, 80));
                assertTrue(touch(view, MotionEvent.ACTION_MOVE, 0, 80));
                assertTrue(touch(view, MotionEvent.ACTION_UP, 0, 80));
                assertEquals(Collections.singletonList(0L), seeks);
                assertTrue(touch(view, MotionEvent.ACTION_DOWN, 0, 80));
                assertTrue(touch(view, MotionEvent.ACTION_MOVE, 399, 80));
                assertTrue(touch(view, MotionEvent.ACTION_UP, 399, 80));
                assertEquals(java.util.Arrays.asList(0L, 80L), seeks);
            } finally {
                committed.recycle();
                if (dragged != null) dragged.recycle();
            }
        });
    }

    @Test public void pendingSeekShowsRequestedBandAndAnchorsNewGestureAtRequestedRow() {
        instrumentation.runOnMainSync(() -> {
            SpectrogramPositionView view = positionTimeline(20, 39, 100);
            java.util.ArrayList<Long> seeks = new java.util.ArrayList<>();
            view.onSeek(left -> {
                seeks.add(left);
                view.waitForSeek(true);
            });
            Bitmap committed = positionBitmap(view);
            Bitmap requested = null;
            try {
                assertTrue(touch(view, MotionEvent.ACTION_DOWN, 100, 80));
                assertTrue(touch(view, MotionEvent.ACTION_MOVE, 300, 80));
                assertTrue(touch(view, MotionEvent.ACTION_UP, 300, 80));
                assertEquals(Collections.singletonList(70L), seeks);
                requested = positionBitmap(view);
                Bitmap expected = positionBitmap(positionTimeline(70, 89, 100));
                try {
                    assertTrue("While seeking, the bar should show the requested viewport band", expected.sameAs(requested));
                } finally { expected.recycle(); }

                assertTrue(touch(view, MotionEvent.ACTION_DOWN, 300, 80));
                assertTrue(touch(view, MotionEvent.ACTION_MOVE, 100, 80));
                Bitmap drag = positionBitmap(view);
                try {
                    assertTrue("The provisional band moved back to 20", committed.sameAs(drag));
                    assertFalse(requested.sameAs(drag));
                } finally { drag.recycle(); }
                assertTrue(touch(view, MotionEvent.ACTION_CANCEL, 100, 80));
                Bitmap cancelled = positionBitmap(view);
                try {
                    assertTrue("Cancel must restore pending row 70", requested.sameAs(cancelled));
                    assertEquals(Collections.singletonList(70L), seeks);
                } finally { cancelled.recycle(); }

                assertTrue(touch(view, MotionEvent.ACTION_DOWN, 300, 80));
                assertTrue(touch(view, MotionEvent.ACTION_MOVE, 100, 80));
                assertTrue(touch(view, MotionEvent.ACTION_UP, 100, 80));
                assertEquals("A new gesture during loading should start from the requested row, not the old viewport",
                        java.util.Arrays.asList(70L, 20L), seeks);

                view.waitForSeek(false);
                Bitmap settled = positionBitmap(view);
                try {
                    assertTrue("After loading, the bar should again show the committed viewport band", committed.sameAs(settled));
                } finally { settled.recycle(); }
            } finally {
                committed.recycle();
                if (requested != null) requested.recycle();
            }
        });
    }

    @Test public void mixedGroupingPreservesTimelineAndZoomRestoresOriginalCounts() throws Exception {
        model.clear();
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        int previousBin = state.sbin;
        boolean previousFit = state.fitTime;
        File file = new File(app.getCacheDir(), "incompatible-" + System.nanoTime() + ".aswf");
        try {
            double[] first = {1, 2, 3, 4, 5};
            double[] second = {6, 7, 8, 9, 10};
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.openRawHeader(
                    file.getPath(), "{\"kind\":\"export\",\"source\":\"native\"}", 5, 4, 15, 0, null)) {
                for (int i = 0; i < 16; i++) {
                    long[] counts = {i, 1, 0, 0, 1};
                    // Each group of four spans two distinct calibration grids.
                    writer.write(aswf8.Spectrum.of(10000000L * (i + 1), 1000000L, 1, i, 255, counts,
                            (i / 2) % 2 == 0 ? first : second, null));
                }
                writer.complete();
            }
            CancellationToken token = new CancellationToken();
            SpectrogramArchive source = new SpectrogramArchive();
            source.append(new SpectrogramArchive.Part(file, 8, token));
            model.replace(source.window(0, 16, token, ignored -> {}), source, 0);
            state.onNewRecording(source.id);
            state.fitTime = false;
            state.setSbin(1, prefs);
            final AtomSpectraSpectrogramData.Snapshot before = model.takeSnapshot();
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertSame(before, plot.getSnapshot());
                    assertEquals(1, before.stride());
                    assertEquals(16, before.rowCount());
                    state.fitTime = true;
                    a.applySpectrumBin(4);
                });
                waitForPage(4, 16);
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    AtomSpectraSpectrogramData.Snapshot grouped = plot.getSnapshot();
                    assertEquals(4, state.sbin);
                    assertFalse(state.fitTime);
                    assertEquals(4, grouped.stride());
                    assertEquals(0, grouped.firstRow());
                    assertEquals(16, grouped.rowCount());
                    int groups = 0;
                    for (AtomSpectraSpectrogramData.SegmentData part : grouped.getSegments()) {
                        for (int i = 0; i < part.getDurations().size(); i++) {
                            assertEquals(0, part.getDurations().get(i), 0);
                            assertEquals(4000L * (++groups), (long) part.getTimestamps().get(i));
                            for (float value : part.getSpectrogram().get(i)) assertEquals(0, value, 0);
                        }
                    }
                    assertEquals(4, groups);
                    a.applySpectrumBin(1);
                });
                waitForPage(1, 16);
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    int rows = 0;
                    for (AtomSpectraSpectrogramData.SegmentData part : plot.getSnapshot().getSegments()) {
                        for (float[] values : part.getSpectrogram()) {
                            assertEquals(rows++, values[0], 0);
                            assertEquals(1, values[1], 0);
                        }
                    }
                    assertEquals(16, rows);
                });
            }
        } finally {
            state.setSbin(previousBin, prefs);
            state.fitTime = previousFit;
            model.clear();
            file.delete();
        }
    }

    @Test public void timelineSeekAnchorsVisibleRowAtTopWithoutReloadingPage() throws Exception {
        model.clear();
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        int previousBin = state.sbin;
        boolean previousFit = state.fitTime;
        int count = 1000;
        File file = new File(app.getCacheDir(), "timeline-anchor-" + System.nanoTime() + ".aswf");
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 5)) {
                for (int i = 0; i < count; i++) writer.write(new long[]{i, 1, 0, 0, 0}, 1000000);
                writer.complete();
            }
            CancellationToken token = new CancellationToken();
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(file, 8, token));
            // The requested row and its centred estimate are both on this full-resolution page.
            model.replace(archive.window(0, 600, token, ignored -> {}), archive, 0);
            state.onNewRecording(archive.id);
            state.fitTime = false;
            state.setSbin(1, prefs);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramData.Snapshot before = model.takeSnapshot();
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertSame(before, plot.getSnapshot());
                    assertEquals(0, before.firstRow());
                    assertEquals(1, before.stride());
                    assertEquals(600, before.rowCount());
                    assertTrue(plot.getHeight() > 0 && plot.getWidth() > 0);
                    android.view.View timeline = a.findViewById(R.id.spgLocation);
                    assertTrue(timeline.isShown() && timeline.getWidth() > 0);
                    dragPosition(timeline, .10f, .30f, false);
                    assertSame("An in-page seek must anchor the existing page without a worker load",
                            before, plot.getSnapshot());
                    long top = before.globalRow(plot.getVisibleStartRow());
                    long expected = Math.round(.20f * count);
                    assertTrue("Timeline top row " + top + " should match requested anchor " + expected,
                            Math.abs(top - expected) <= 1);
                    assertNotNull(before.atRow(top));
                    assertEquals(top, before.globalRow(plot.getVisibleStartRow()));
                });
            }
        } finally {
            state.setSbin(previousBin, prefs);
            state.fitTime = previousFit;
            model.clear();
            file.delete();
        }
    }

    private AtomSpectraSpectrogramData rawPageForPendingSlice(int rows, String detector) {
        AtomSpectraSpectrogramData page = new AtomSpectraSpectrogramData();
        page.addWindowSegment(Uri.EMPTY, 8, 0, detector);
        for (int i = 0; i < rows; i++) {
            page.addDelta(new long[]{i + 1, 1}, 1, 1700000000000L + i * 1000L,
                    new double[]{0, 1}, RowTelemetry.EMPTY);
        }
        return page;
    }

    private SpectrogramArchive pendingSliceArchive(File file, int rows, String detector) {
        SpectrogramArchive archive = new SpectrogramArchive();
        archive.append(new SpectrogramArchive.Part(file, detector, 2, rows));
        return archive;
    }

    @Test public void initialTouchOnlyCancelsPendingFitForTheRenderedArchive() throws Exception {
        File file = File.createTempFile("fit-owner-", ".aswf", app.getCacheDir());
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        model.clear();
        try {
            SpectrogramArchive source = pendingSliceArchive(file, 64, "fit");
            SpectrogramArchive reopened = pendingSliceArchive(file, 64, "fit");
            AtomSpectraSpectrogramData first = rawPageForPendingSlice(64, "fit");
            AtomSpectraSpectrogramData second = rawPageForPendingSlice(64, "fit");
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(a);
                    plot.layout(0, 0, 720, 480);
                    SpectrogramNavigator nav = new SpectrogramNavigator(a, plot, () -> fail("unexpected load"));
                    long now = SystemClock.uptimeMillis();
                    MotionEvent down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 300, 240, 0);
                    MotionEvent up = MotionEvent.obtain(now, now + 15, MotionEvent.ACTION_UP, 300, 240, 0);
                    try {
                        model.replace(first, source, 0);
                        state.onNewRecording(source.id);
                        state.fitTime = false;
                        AtomSpectraSpectrogramData.Snapshot page = model.takeSnapshot();
                        nav.bind(page);
                        state.fitTime = true;
                        assertNull(plot.getSnapshot());
                        assertFalse(nav.deferTouch(down));
                        assertFalse(nav.deferTouch(up));
                        assertTrue(state.fitTime);
                        state.project(page);
                        plot.renderSpectrogram(page, state, false);
                        assertFalse(nav.deferTouch(down));
                        assertFalse(nav.deferTouch(up));
                        assertTrue("A completed full page needs no cancellation", state.fitTime);

                        model.replace(second, reopened, 0);
                        AtomSpectraSpectrogramData.Snapshot next = model.takeSnapshot();
                        nav.bind(next);
                        assertSame(source, plot.getSnapshot().source);
                        assertFalse(nav.deferTouch(down));
                        assertFalse(nav.deferTouch(up));
                        assertTrue("Old frame must not cancel the reopened archive's fit", state.fitTime);
                        state.project(next);
                        plot.renderSpectrogram(next, state, false);
                        assertSame(reopened, plot.getSnapshot().source);
                        assertFalse(nav.deferTouch(down));
                        assertFalse(nav.deferTouch(up));
                        assertFalse("Touch on the new frame claims the viewport before pre-draw", state.fitTime);
                    } finally {
                        down.recycle();
                        up.recycle();
                        nav.close();
                    }
                });
            }
        } finally {
            model.clear();
            state.onNewRecording("");
            assertTrue(file.delete());
        }
    }

    @Test public void seekWithinPartialPageReusesRowsWithEnoughSpaceOnBothSides() throws Exception {
        checkNavigatorWindow(false);
    }

    @Test public void partialPageSeekChecksViewportMarginsResolutionAndTop() throws Exception {
        model.clear();
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        int previousBin = state.sbin;
        boolean previousFit = state.fitTime, previousAuto = state.autoScroll;
        File file = File.createTempFile("partial-seek-", ".aswf", app.getCacheDir());
        SpectrogramArchive source = new SpectrogramArchive();
        try {
            replaceLevelsFile(file, 30000, 2, 1700000000000L);
            CancellationToken token = new CancellationToken();
            source.append(new SpectrogramArchive.Part(file, 8, token));
            AtomSpectraSpectrogramData raw = source.window(12000, 600, token, ignored -> {});
            java.lang.reflect.Field controller = AtomSpectraSpectrogram.class.getDeclaredField("navigator");
            controller.setAccessible(true);
            java.lang.reflect.Method aligned = SpectrogramNavigator.class.getDeclaredMethod("seek", long.class, long.class);
            aligned.setAccessible(true);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> {
                    model.replace(raw, source, 12000);
                    state.onNewRecording(source.id);
                    state.fitTime = state.autoScroll = false;
                    state.sbin = 1;
                    a.publishPage(12300, 0);
                });
                instrumentation.waitForIdleSync();
                // Each target is already on the current page. Resolution or a clipped viewport requires I/O.
                for (int step = 0; step < 6; step++) {
                    int stage = step;
                    int bin = stage == 5 ? 1 : 4;
                    AtomSpectraSpectrogramData.Snapshot before = model.takeSnapshot();
                    long[] target = {-1}, top = {-1};
                    screen.onActivity(a -> {
                        try {
                            SpectrogramNavigator nav = (SpectrogramNavigator) controller.get(a);
                            AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                            assertSame(before, plot.getSnapshot());
                            long start = before.firstRow(), stop = start + before.rowCount();
                            long span = (long) plot.linesPerScreen() * bin;
                            state.sbin = bin;
                            if (stage == 3 || stage == 4) {
                                // Test the timeline's two-coordinate seek independently of drag rounding.
                                top[0] = stage == 3 ? stop - span * 3 / 4 : start - bin;
                                target[0] = top[0] + span / 2;
                                assertNotNull(before.atRow(target[0]));
                                aligned.invoke(nav, target[0], top[0]);
                            } else {
                                target[0] = stage == 1 ? stop - 1 : stage == 2 ? start + 1 : (start + stop) / 2;
                                assertNotNull(before.atRow(target[0]));
                                nav.seek(target[0]);
                            }
                        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
                    });
                    waitFor("partial page reload at stage " + stage, () -> {
                        AtomSpectraSpectrogramData.Snapshot page = model.takeSnapshot();
                        return page != before && page.stride() == bin && page.atRow(target[0]) != null;
                    });
                    screen.onActivity(a -> {
                        AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                        AtomSpectraSpectrogramData.Snapshot page = plot.getSnapshot();
                        assertSame(source, model.archive());
                        assertSame(source, page.source);
                        assertSame(model.takeSnapshot(), page);
                        assertEquals(bin, page.stride());
                        long first = page.globalRow(plot.getVisibleStartRow());
                        long last = page.globalRow(plot.getVisibleEndRow());
                        assertTrue(first <= target[0] && last + bin > target[0]);
                        if (top[0] >= 0) assertEquals(top[0], first, bin - 1);
                    });
                }
            }
        } finally {
            model.clear();
            state.onNewRecording("");
            state.sbin = previousBin;
            state.fitTime = previousFit;
            state.autoScroll = previousAuto;
            source.clearLevels();
            source.lifetime.cancel();
            if (file.exists()) assertTrue(file.delete());
        }
    }
    @Test public void nearOverviewPinchFitsAllRowsAndDetailReturnsToOriginalFocus() throws Exception {
        checkNavigatorWindow(true);
    }

    @Test public void resizedPinchKeepsReusedLevelAndRequestedPitch() throws Exception {
        File file = File.createTempFile("cached-resize", ".aswf", app.getCacheDir());
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String key = Constants.CONFIG.CONF_SPG_SBIN;
        boolean had = prefs.contains(key), fit = state.fitTime, auto = state.autoScroll, range = state.autoRange;
        int previous = state.sbin, saved = prefs.getInt(key, 1);
        java.lang.reflect.Field navigator = AtomSpectraSpectrogram.class.getDeclaredField("navigator");
        navigator.setAccessible(true);
        model.clear();
        SpectrogramMemory.reset();
        try {
            replaceLevelsFile(file, 2400, 3, 1700000000000L);
            CancellationToken token = new CancellationToken();
            SpectrogramArchive source = new SpectrogramArchive();
            source.append(new SpectrogramArchive.Part(file, 8, token));
            model.replace(source.window(800, 800, token, ignored -> {}), source, 800);
            state.onNewRecording(source.id);
            state.fitTime = state.autoScroll = false;
            state.setSbin(1, prefs);
            try (ActivityScenario<AtomSpectraSpectrogram> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                source.levels.window(source, 0, 2400, 12, token, ignored -> {}, true);
                assertEquals(12, source.levels.pinchBin(source.tail(), 10, SpectrogramMemory.levelRows()));
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    SpectrogramNavigator nav;
                    try { nav = (SpectrogramNavigator) navigator.get(a); }
                    catch (IllegalAccessException e) { throw new AssertionError(e); }
                    state.autoRange = true;
                    int margin = plot.getHeight() - plot.spectrogramPlotHeightPx(plot.getHeight());
                    int height = margin + 30 * plot.linePixels() + 1;
                    plot.layout(0, 0, 720, height);
                    assertTrue(plot.partialLastLine());
                    AtomSpectraSpectrogramView.TimeAnchor focus =
                            new AtomSpectraSpectrogramView.TimeAnchor(1200, .5f, .5f);
                    assertTrue(nav.changeBin(10, 1200, focus));
                    assertEquals(12, nav.requestedBin());
                    assertNotNull(pendingPage(nav));
                    plot.layout(0, 0, 750, height);
                });
                long until = android.os.SystemClock.elapsedRealtime() + 5000;
                while (model.takeSnapshot().stride() != 12 && android.os.SystemClock.elapsedRealtime() < until)
                    InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    AtomSpectraSpectrogramData.Snapshot page = plot.getSnapshot();
                    assertSame(source, page.source);
                    assertEquals(12, page.stride());
                    assertEquals(0, page.firstRow());
                    assertEquals(2400, page.rowCount());
                    assertEquals(12, state.sbin);
                    assertEquals(10, state.pinchBin);
                    assertEquals(1200, page.globalRow(plot.captureViewportCenterAnchor()), 24);
                    // Both neighbouring pages are outside the file. A reverse pan may only warm the zoom.
                    int footer = plot.getHeight() - plot.spectrogramPlotHeightPx(plot.getHeight());
                    plot.layout(0, 0, plot.getWidth(), footer + 30 * plot.linePixels());
                    SpectrogramNavigator nav = (SpectrogramNavigator) read(a, "navigator");
                    nav.pan(-plot.linePixels(), 0);
                    assertEquals(-1, read(nav, "direction"));
                    ((Runnable) read(nav, "warmAtRest")).run();
                    assertNotNull(read(nav, "prefetch"));
                    assertNull(pendingPage(nav));
                    assertSame(page, plot.getSnapshot());
                });
            }
        } finally {
            model.clear();
            state.onNewRecording("");
            state.sbin = previous;
            state.fitTime = fit;
            state.autoScroll = auto;
            state.autoRange = range;
            if (had) prefs.edit().putInt(key, saved).apply();
            else prefs.edit().remove(key).apply();
            if (file.exists()) assertTrue(file.delete());
        }
    }


    @Test public void warmSkipsRawAndAlreadyCachedPredictionsAfterASecondPinch() throws Exception {
        File file = File.createTempFile("warm-prediction", ".aswf", app.getCacheDir());
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String key = Constants.CONFIG.CONF_SPG_SBIN;
        boolean had = prefs.contains(key), fit = state.fitTime, auto = state.autoScroll;
        int previous = state.sbin, saved = prefs.getInt(key, 1);
        model.clear();
        SpectrogramMemory.reset();
        try {
            replaceLevelsFile(file, 3200, 7, 1700000000000L);
            CancellationToken token = new CancellationToken();
            SpectrogramArchive source = new SpectrogramArchive();
            source.append(new SpectrogramArchive.Part(file, 8, token));
            model.replace(source.window(1200, 800, token, ignored -> {}), source, 1200);
            state.onNewRecording(source.id);
            state.fitTime = state.autoScroll = false;
            state.setSbin(1, prefs);
            try (ActivityScenario<AtomSpectraSpectrogram> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                instrumentation.waitForIdleSync();
                source.levels.window(source, 0, 3200, 8, token, ignored -> {}, true);
                for (int initialBin : new int[]{48, 11}) {
                    int predicted = initialBin == 48 ? 1 : 6;
                    screen.onActivity(a -> {
                        AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                        SpectrogramNavigator nav = (SpectrogramNavigator) read(a, "navigator");
                        int height = plot.spectrogramPlotHeightPx(plot.getHeight());
                        float center = height * .5f;
                        float pad = Math.round(28 * a.getResources().getDisplayMetrics().density);
                        float factor = initialBin == 48 ? 6 : 1.35f;
                        float wide = .4f * height, narrow = ((2 * wide + pad) / factor - pad) / 2;
                        assertTrue(narrow > 0);
                        AtomSpectraSpectrogramView.TimeAnchor focus =
                                new AtomSpectraSpectrogramView.TimeAnchor(1600, 0, .5f);
                        assertTrue(nav.changeBin(initialBin, 1600, focus));
                        MotionEvent down = pendingPinch(MotionEvent.ACTION_POINTER_DOWN | 256, 300, center, narrow);
                        MotionEvent up = pendingPinch(MotionEvent.ACTION_POINTER_UP | 256, 300, center, wide);
                        try {
                            assertTrue(plot.continueTimeZoom(down, up, plot.pendingAxis(down, down, up),
                                    initialBin, 1600, focus));
                        } finally {
                            down.recycle();
                            up.recycle();
                        }
                        assertEquals(8, nav.requestedBin());
                        assertEquals(predicted, plot.predictedTimeBin());
                    });
                    java.util.concurrent.atomic.AtomicBoolean ready = new java.util.concurrent.atomic.AtomicBoolean();
                    long until = android.os.SystemClock.elapsedRealtime() + 8000;
                    do {
                        screen.onActivity(a -> ready.set(pendingPage((SpectrogramNavigator) read(a, "navigator")) == null));
                        if (!ready.get()) instrumentation.waitForIdleSync();
                    } while (!ready.get() && android.os.SystemClock.elapsedRealtime() < until);
                    assertTrue(ready.get());
                    screen.onActivity(a -> {
                        SpectrogramNavigator nav = (SpectrogramNavigator) read(a, "navigator");
                        AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                        assertEquals(8, plot.getSnapshot().stride());
                        assertEquals(predicted, read(nav, "nextPinchBin"));
                        assertEquals(0, SpectrogramMemory.profile());
                        if (predicted == 6)
                            assertEquals(8, source.levels.pinchBin(source.tail(), 6, SpectrogramMemory.levelRows()));
                        ((Runnable) read(nav, "warmAtRest")).run();
                        assertNull(read(nav, "prefetch"));
                        assertTrue(nav.visibleFirst() <= 1600 && nav.visibleLast() >= 1600);
                        if (predicted == 6) {
                            // A pan supersedes the stationary pinch prediction, even when
                            // the current page needs no foreground read in that direction.
                            assertTrue(nav.visibleFirst() > 0);
                            nav.pan(-1, 0);
                            assertEquals(-1, read(nav, "direction"));
                            assertNull(pendingPage(nav));
                            ((Runnable) read(nav, "warmAtRest")).run();
                            assertNotNull(read(nav, "prefetch"));
                            assertEquals(8, plot.getSnapshot().stride());
                        }
                    });
                }
            }
        } finally {
            model.clear();
            state.onNewRecording("");
            state.sbin = previous;
            state.fitTime = fit;
            state.autoScroll = auto;
            if (had) prefs.edit().putInt(key, saved).apply();
            else prefs.edit().remove(key).apply();
            if (file.exists()) assertTrue(file.delete());
        }
    }


    private void checkNavigatorWindow(boolean overview) throws Exception {
        model.clear();
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String key = Constants.CONFIG.CONF_SPG_SBIN;
        boolean hadBin = prefs.contains(key);
        int original = prefs.getInt(key, 1);
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        int previous = state.sbin;
        int count = overview ? 402 : 1400;
        File file = File.createTempFile("navigation-fit-", ".aswf", app.getCacheDir());
        try {
            assertTrue(file.delete());
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 5)) {
                for (int i = 0; i < count; i++) writer.write(new long[]{i, 1, 0, 0, 0}, 1000000);
                writer.complete();
            }
            CancellationToken token = new CancellationToken();
            SpectrogramArchive source = new SpectrogramArchive();
            source.append(new SpectrogramArchive.Part(file, 8, token));
            int start = overview ? 0 : 100;
            AtomSpectraSpectrogramData window = source.window(start, overview ? count : 600, token, ignored -> {});
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    model.replace(window, source, start);
                    state.onNewRecording(source.id);
                    state.fitTime = state.autoScroll = false;
                    AtomSpectraSpectrogramData.Snapshot snapshot = model.takeSnapshot();
                    state.project(snapshot);
                    plot.renderSpectrogram(snapshot, state, false);
                    int lines = overview ? 2 : 32;
                    int margin = plot.getHeight() - plot.spectrogramPlotHeightPx(plot.getHeight());
                    plot.layout(0, 0, 720, margin + lines * plot.linePixels());
                    plot.renderSpectrogram(snapshot, state, false);
                    assertEquals(lines, plot.linesPerScreen());
                    SpectrogramNavigator nav = new SpectrogramNavigator(a, plot, () ->
                            plot.renderSpectrogram(model.takeSnapshot(), state, false));
                    try {
                        nav.bind(snapshot);
                        if (overview) {
                            // 402 rows need 201 per line. A pinch within 0.5% should fit both lines.
                            AtomSpectraSpectrogramView.TimeAnchor focus =
                                    new AtomSpectraSpectrogramView.TimeAnchor(317, .5f, .5f);
                            assertTrue(nav.changeBin(200, 317, focus));
                            assertTrue(state.fitTime);
                            assertSame(focus, state.fitPoint);
                            assertTrue(state.sbin >= 201);
                            assertEquals(0, nav.visibleFirst());
                            assertEquals(401, nav.visibleLast());
                            nav.detail(317);
                            assertFalse(state.fitTime);
                            assertEquals(1, state.sbin);
                            assertTrue(nav.visibleFirst() <= 317 && nav.visibleLast() >= 317);
                        } else {
                            for (long row : new long[]{512, 214, 650}) {
                                nav.seek(row);
                                assertEquals(row, (nav.visibleFirst() + nav.visibleLast() + 1) / 2);
                                assertSame(snapshot, plot.getSnapshot());
                                assertEquals(100, snapshot.firstRow());
                                assertEquals(600, snapshot.rowCount());
                            }
                        }
                    } finally {
                        nav.close();
                    }
                });
            }
        } finally {
            model.clear();
            state.onNewRecording("");
            state.sbin = previous;
            if (hadBin) prefs.edit().putInt(key, original).apply();
            else prefs.edit().remove(key).apply();
            file.delete();
        }
    }

    private static MotionEvent pendingPinch(int action, float x, float center, float radius) {
        MotionEvent.PointerProperties a = new MotionEvent.PointerProperties(), b = new MotionEvent.PointerProperties();
        a.id = 0;
        b.id = 1;
        MotionEvent.PointerCoords one = new MotionEvent.PointerCoords(), two = new MotionEvent.PointerCoords();
        one.x = 300;
        two.x = x;
        one.y = center - radius;
        two.y = center + radius;
        return MotionEvent.obtain(0, 20, action, 2, new MotionEvent.PointerProperties[]{a, b},
                new MotionEvent.PointerCoords[]{one, two}, 0, 0, 1, 1, 0, 0,
                android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
    }

    private static final class PinchResult implements AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener {
        int calls, group;
        long focus;
        boolean fit;
        AtomSpectraSpectrogramView.TimeAnchor point;

        @Override public void onVisibleChannelsChanged(int first, int last) {}
        @Override public void onRowSelectionChanged() { fail("A pending pinch must not select bins"); }
        @Override public void onTimePinch(int bin, long row, boolean overview, AtomSpectraSpectrogramView.TimeAnchor anchor) {
            calls++;
            group = bin;
            focus = row;
            fit = overview;
            point = anchor;
        }
    }

    @Test public void contractingGroupedIntervalKeepsThePivotAndDoesNotReloadThePage() throws Exception {
        File file = File.createTempFile("grouped-pinch-", ".aswf", app.getCacheDir());
        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        int previous = state.sbin;
        try {
            SpectrogramArchive source = pendingSliceArchive(file, 600, "interval");
            data.replace(rawPageForPendingSlice(600, "interval"), source, 0);
            AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
            instrumentation.runOnMainSync(() -> {
                state.onNewRecording(source.id);
                state.fitTime = state.autoScroll = false;
                state.sbin = state.intervalBin = 3;
                state.intervalLines = 40;
                state.project(page);
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                plot.layout(0, 0, 900, 1200);
                PinchResult changes = new PinchResult();
                plot.setOnSpectrogramStateChangedListener(changes);
                plot.renderSpectrogram(page, state, false);
                plot.centerOn(page.atRow(300));
                float focus = .4f * plot.getHeight();
                long pivot = page.globalRow(plot.rowAt(focus));
                float pitch = plot.probeY(pivot + 3) - plot.probeY(pivot);
                assertTrue(pitch > plot.linePixels());
                SpectrogramZoomTest.startPinch(plot, false, false, .12f, .20f, .4f, .4f, () -> {}).run();
                assertTrue(state.intervalLines > 40 && state.intervalLines < 67);
                assertEquals(3, state.intervalBin);
                assertEquals(3, state.sbin);
                assertEquals(0, changes.calls);
                assertSame(page, plot.getSnapshot());
                assertTrue(Math.abs(page.globalRow(plot.rowAt(focus)) - pivot) <= 3);
                float after = plot.probeY(pivot + 3) - plot.probeY(pivot);
                assertTrue(after > 0 && after < pitch);
                assertEquals(plot.spectrogramPlotHeightPx(plot.getHeight()) / (float) state.intervalLines,
                        after, 1);
            });
        } finally {
            data.clear();
            file.delete();
            state.onNewRecording("");
            state.sbin = previous;
        }
    }

    @Test public void continuedTimePinchUsesThePendingSourcePointBeyondTheDisplayedPage() throws Exception {
        File file = File.createTempFile("pending-pinch-", ".aswf", app.getCacheDir());
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        model.clear();
        try {
            SpectrogramArchive source = pendingSliceArchive(file, 5000, "pending");
            AtomSpectraSpectrogramData window = rawPageForPendingSlice(600, "pending");
            instrumentation.runOnMainSync(() -> {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                plot.layout(0, 0, 800, 900);
                model.replace(window, source, 0);
                state.onNewRecording(source.id);
                state.fitTime = state.autoScroll = false;
                state.sbin = 1;
                AtomSpectraSpectrogramData.Snapshot snapshot = model.takeSnapshot();
                state.project(snapshot);
                plot.renderSpectrogram(snapshot, state, false);
                assertNull(snapshot.atRow(2400));
                float height = plot.spectrogramPlotHeightPx(plot.getHeight());
                int up = MotionEvent.ACTION_POINTER_UP | 256;
                MotionEvent down = pendingPinch(MotionEvent.ACTION_POINTER_DOWN | 256, 300, height / 2, 60);
                MotionEvent drag = pendingPinch(MotionEvent.ACTION_MOVE, 300, height / 4, 60);
                MotionEvent translated = pendingPinch(up, 300, height / 4, 60);
                MotionEvent spread = pendingPinch(up, 300, height / 2, 180);
                MotionEvent sideways = pendingPinch(up, 710, height / 2, 100);
                MotionEvent stationary = pendingPinch(up, 300, height / 2, 60);
                MotionEvent footer = pendingPinch(MotionEvent.ACTION_POINTER_DOWN | 256, 300, height + 5, 2);
                MotionEvent footerDrag = pendingPinch(up, 300, height / 2, 2);
                MotionEvent single = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 300, 150, 0);
                try {
                    assertFalse(plot.continueTimeZoom(down, spread, plot.pendingAxis(down, down, spread), 8, 2400, null));
                    PinchResult changes = new PinchResult();
                    plot.setOnSpectrogramStateChangedListener(changes);
                    assertFalse(plot.continueTimeZoom(single, spread, AtomSpectraSpectrogramView.PinchAxis.UNDECIDED, 8, 2400, null));
                    assertFalse(plot.continueTimeZoom(footer, spread, plot.pendingAxis(footer, footer, spread), 8, 2400, null));
                    assertFalse("translation on energy axis must not scroll time",
                            plot.continueTimeZoom(footer, footerDrag, plot.pendingAxis(footer, footer, footerDrag),
                                    8, 2400, null));
                    assertFalse(plot.continueTimeZoom(down, sideways, plot.pendingAxis(down, down, sideways), 8, 2400, null));
                    assertFalse(plot.continueTimeZoom(down, stationary, plot.pendingAxis(down, down, stationary), 8, 2400, null));
                    assertEquals(0, changes.calls);
                    AtomSpectraSpectrogramView.TimeAnchor anchor =
                            new AtomSpectraSpectrogramView.TimeAnchor(2400, .25f, .5f);
                    assertTrue(plot.continueTimeZoom(down, drag, plot.pendingAxis(down, down, drag), 8, 2400, anchor));
                    assertEquals(0, changes.calls);
                    assertTrue(plot.continueTimeZoom(down, translated, plot.pendingAxis(down, down, translated), 8, 2400, anchor));
                    assertEquals(1, changes.calls);
                    assertEquals(8, changes.group);
                    assertFalse(changes.fit);
                    assertEquals(2400, changes.point.row);
                    assertEquals(.25f, changes.point.fraction, .001f);
                    assertEquals(.25f, changes.point.focus, .001f);
                    assertEquals(2400 + 2L * plot.linesPerScreen(), changes.focus);
                    assertTrue(plot.continueTimeZoom(down, spread, plot.pendingAxis(down, down, spread), 8, 2400, null));
                    assertEquals(2, changes.calls);
                    assertEquals(2400, changes.focus);
                    assertTrue(changes.group > 1 && changes.group < 8);
                    assertTrue(plot.predictedTimeBin() > 0 && plot.predictedTimeBin() < changes.group);
                    assertFalse(changes.fit);
                    assertTrue(plot.continueTimeZoom(down, spread, plot.pendingAxis(down, down, spread), 1, 2400, null));
                    assertEquals(3, changes.calls);
                    assertEquals(1, changes.group);
                    assertEquals(2400, changes.point.row);
                    assertTrue(changes.point.rawLines > 0 && changes.point.rawLines < plot.linesPerScreen());
                    assertFalse(changes.fit);
                    // Pending pages can extend beyond either end of the archive.
                    // Translation must stick to the actual edge and preserve its screen position.
                    AtomSpectraSpectrogramView.TimeAnchor first =
                            new AtomSpectraSpectrogramView.TimeAnchor(0, 0, .75f);
                    assertTrue(plot.continueTimeZoom(down, translated, plot.pendingAxis(down, down, translated),
                            1, 0, first));
                    assertEquals(4, changes.calls);
                    assertEquals(0, changes.point.row);
                    assertEquals(0, changes.point.fraction, .001f);
                    assertEquals(.5f, changes.point.focus, .001f);
                    AtomSpectraSpectrogramView.TimeAnchor last =
                            new AtomSpectraSpectrogramView.TimeAnchor(4999, 1, .25f);
                    assertTrue(plot.continueTimeZoom(down, translated, plot.pendingAxis(down, down, translated),
                            1, 4999, last));
                    assertEquals(5, changes.calls);
                    assertEquals(4999, changes.point.row);
                    assertEquals(1, changes.point.fraction, .001f);
                    assertEquals(0, changes.point.focus, .001f);
                    assertSame(snapshot, plot.getSnapshot());
                    assertFalse(state.fgSelected || state.bgSelected);
                    assertEquals(1, state.sbin);
                } finally {
                    plot.endPinch();
                    for (MotionEvent event : new MotionEvent[]{down, drag, translated, spread, sideways,
                            stationary, footer, footerDrag, single}) event.recycle();
                }
            });
        } finally {
            model.clear();
            state.onNewRecording("");
            assertTrue(file.delete());
        }
    }

    @Test public void pinchBeyondAShortFirstPageUsesArchiveExtentInsteadOfTheLastLoadedRow() throws Exception {
        File file = File.createTempFile("first-pinch-", ".aswf", app.getCacheDir());
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        model.clear();
        try {
            SpectrogramArchive source = pendingSliceArchive(file, 10000, "partial");
            AtomSpectraSpectrogramData window = rawPageForPendingSlice(12, "partial");
            instrumentation.runOnMainSync(() -> {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                plot.layout(0, 0, 800, 900);
                model.replace(window, source, 0);
                state.onNewRecording(source.id);
                state.fitTime = state.autoScroll = false;
                state.sbin = 1;
                AtomSpectraSpectrogramData.Snapshot snapshot = model.takeSnapshot();
                state.project(snapshot);
                plot.renderSpectrogram(snapshot, state, false);
                PinchResult result = new PinchResult();
                plot.setOnSpectrogramStateChangedListener(result);
                assertFalse(plot.canReplayZoomTouch(2));
                assertNull(plot.rowAt(plot.getHeight() * .45f));
                assertEquals(11, snapshot.globalRow(plot.captureViewportCenterAnchor()));
                SpectrogramZoomTest.startPinch(plot, false, false, .05f, .22f, .45f, .45f, () -> {}).run();
                assertEquals(1, result.calls);
                assertNull(result.point);
                assertTrue(result.group > 1);
                assertEquals("the first requested viewport is anchored to the beginning of the file",
                        (long) result.group * plot.linesPerScreen() / 2, result.focus);
                assertTrue(result.focus >= snapshot.rowCount());
                assertEquals(0, plot.predictedTimeBin());
                assertSame(snapshot, plot.getSnapshot());
                assertEquals(0, snapshot.globalRow(plot.getVisibleStartRow()));
                assertEquals(11, snapshot.globalRow(plot.getVisibleEndRow()));
                assertFalse(state.fgSelected || state.bgSelected);
            });
        } finally {
            model.clear();
            state.onNewRecording("");
            assertTrue(file.delete());
        }
    }

    @Test public void zoomReplayRequiresVisibleRowsOrTheCorrespondingTrueFileEdge() throws Exception {
        File file = File.createTempFile("replay-page-", ".aswf", app.getCacheDir());
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        model.clear();
        try {
            for (int first : new int[]{0, 1000, 2000}) {
                SpectrogramArchive source = pendingSliceArchive(file, 3000, "offset");
                AtomSpectraSpectrogramData window = new AtomSpectraSpectrogramData();
                window.addWindowSegment(Uri.EMPTY, 8, first, "offset");
                for (int i = first; i < first + 1000; i++) {
                    window.addDelta(new long[]{i, 1}, 1, 1700000000000L + i * 1000L,
                            new double[]{0, 1}, RowTelemetry.EMPTY);
                }
                instrumentation.runOnMainSync(() -> {
                    AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                    assertFalse(plot.canReplayZoomTouch(1));
                    plot.layout(0, 0, 800, 440);
                    model.replace(window, source, first);
                    state.onNewRecording(source.id);
                    state.fitTime = state.autoScroll = false;
                    state.sbin = 1;
                    AtomSpectraSpectrogramData.Snapshot page = model.takeSnapshot();
                    state.project(page);
                    plot.renderSpectrogram(page, state, false);
                    assertEquals(first, page.firstRow());
                    assertEquals(first, page.globalRow(plot.getVisibleStartRow()));
                    assertEquals(first == 0, plot.canReplayZoomTouch(1));
                    plot.centerOn(page.atRow(first + 500));
                    assertTrue(plot.canReplayZoomTouch(1));
                    assertFalse(plot.canReplayZoomTouch(128));
                    plot.alignTop(page.atRow(first + 999));
                    assertEquals(first + 999, page.globalRow(plot.getVisibleEndRow()));
                    assertEquals(first == 2000, plot.canReplayZoomTouch(1));
                });
            }
        } finally {
            model.clear();
            state.onNewRecording("");
            assertTrue(file.delete());
        }
    }

    @Test public void groupedPagePlanningNeverRoundsBeforeAnUnmatchedFirstPart() throws Exception {
        model.clear();
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        java.lang.reflect.Method start = SpectrogramNavigator.class.getDeclaredMethod(
                "pageStart", long.class, int.class);
        start.setAccessible(true);
        try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            screen.onActivity(a -> {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(a);
                plot.layout(0, 0, 700, 500);
                SpectrogramNavigator nav = new SpectrogramNavigator(a, plot, () -> fail("no I/O while planning"));
                try {
                    SpectrogramArchive archive = new SpectrogramArchive();
                    SpectrogramArchive.Part same = new SpectrogramArchive.Part(
                            new File(app.getCacheDir(), "alias"), "A", 2, 13);
                    // A repeated part object shares its new offset with the previous entry.
                    // Exercise the planner before publication, without reading these invalid ranges.
                    archive.append(same);
                    archive.append(same);
                    state.onNewRecording(archive.id);
                    model.replace(new AtomSpectraSpectrogramData(), archive, 0);
                    nav.bind(model.takeSnapshot());
                    assertEquals(13L, same.first);
                    assertEquals(0L, start.invoke(nav, 0L, 8));
                    assertNull(plot.getSnapshot());
                } catch (ReflectiveOperationException e) {
                    throw new AssertionError(e);
                } finally {
                    nav.close();
                }
            });
        } finally {
            model.clear();
            state.onNewRecording("");
        }
    }

    @Test public void groupedPageStartSkipsEmptyPartsAndAlignsToTheContainingRecording() throws Exception {
        model.clear();
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        java.lang.reflect.Method start = SpectrogramNavigator.class.getDeclaredMethod(
                "pageStart", long.class, int.class);
        java.lang.reflect.Method size = SpectrogramNavigator.class.getDeclaredMethod("windowSize", int.class);
        start.setAccessible(true);
        size.setAccessible(true);
        try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            screen.onActivity(a -> {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(a);
                plot.layout(0, 0, 700, 500);
                SpectrogramNavigator nav = new SpectrogramNavigator(a, plot, () -> fail("no I/O while planning"));
                try {
                    SpectrogramArchive archive = new SpectrogramArchive();
                    state.onNewRecording(archive.id);
                    state.fitTime = false;
                    model.replace(new AtomSpectraSpectrogramData(), archive, 0);
                    nav.bind(model.takeSnapshot());
                    // The planner is total even before the first publication.
                    assertEquals(0L, start.invoke(nav, 500L, 8));
                    File dir = app.getCacheDir();
                    archive.append(new SpectrogramArchive.Part(new File(dir, "empty"), "A", 2, 0));
                    archive.append(new SpectrogramArchive.Part(new File(dir, "first"), "A", 2, 13));
                    archive.append(new SpectrogramArchive.Part(new File(dir, "pause"), "A", 2, 0));
                    archive.append(new SpectrogramArchive.Part(new File(dir, "second"), "A", 2, 1000000));
                    long half = (int) size.invoke(nav, 8) / 2;
                    assertEquals(0L, start.invoke(nav, half, 8));
                    assertEquals(8L, start.invoke(nav, half + 12, 8));
                    assertEquals(13L, start.invoke(nav, half + 13, 8));
                    assertEquals(13L, start.invoke(nav, half + 20, 8));
                    assertEquals(21L, start.invoke(nav, half + 21, 8));
                    assertEquals(1000013L, archive.total);
                    assertFalse(state.fitTime);
                    assertNull(plot.getSnapshot());
                } catch (ReflectiveOperationException e) {
                    throw new AssertionError(e);
                } finally {
                    nav.close();
                }
            });
        } finally {
            model.clear();
            state.onNewRecording("");
        }
    }

    @Test public void navigationWaitsForFirstRenderablePageAndIgnoresTouchesOnEmptyScreen() {
        model.clear();
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            screen.onActivity(a -> {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(a);
                SpectrogramNavigator nav = new SpectrogramNavigator(a, plot, () -> fail("no rows to render"));
                try {
                    assertEquals(-1, nav.visibleFirst());
                    assertEquals(-1, nav.visibleLast());
                    plot.layout(0, 0, 720, 600);
                    assertNull(plot.captureViewportCenterAnchor());
                    AtomSpectraSpectrogramView.SelectionBound origin =
                            AtomSpectraSpectrogramView.SelectionBound.zeroIndex();
                    plot.centerOn(origin);
                    plot.alignTop(origin);
                    assertFalse(plot.setVisibleEnergyRange(10, 25));
                    assertFalse(nav.prepareChannels(2, false, 0, () -> fail("no channel grid")));
                    assertFalse(nav.changeBin(2, 0, null));
                    nav.showInterval(0, 0);
                    nav.reveal(0, 0);
                    nav.seek(0);
                    nav.detail(0);
                    nav.inspectPeak(0);
                    nav.fitRecording();
                    nav.follow();
                    nav.pan(12, 12);
                    nav.trim();
                    assertNull(plot.getSnapshot());
                    SpectrogramArchive source = new SpectrogramArchive();
                    model.replace(new AtomSpectraSpectrogramData(), source, 0);
                    state.onNewRecording(source.id);
                    state.fitTime = false;
                    AtomSpectraSpectrogramData.Snapshot empty = model.takeSnapshot();
                    nav.bind(empty);
                    nav.openSlice(source, 0, 0);
                    assertFalse(nav.prepareChannels(2, false, 0, () -> fail("no page")));
                    plot.renderSpectrogram(empty, state, false);
                    nav.viewportChanged();
                    nav.pan(12, 12);
                    nav.fitRecording();
                    nav.follow();
                    nav.openSlice(source, 0, 0);
                    assertFalse(nav.changeBin(2, 0, null));
                    assertFalse(nav.prepareChannels(2, false, 0, () -> fail("empty page")));
                    plot.centerOn(origin);
                    plot.previewZoom(2, origin, true);
                    plot.clearZoomPreview();
                    touch(plot, MotionEvent.ACTION_DOWN, 300, 240);
                    touch(plot, MotionEvent.ACTION_MOVE, 300, 80);
                    touch(plot, MotionEvent.ACTION_UP, 300, 80);
                    assertSame(empty, plot.getSnapshot());
                    assertNull(plot.captureViewportCenterAnchor());
                    assertFalse(plot.scrollingTime());
                    assertFalse(state.fgSelected || state.bgSelected || state.fitTime);
                    assertEquals(-1, nav.visibleFirst());
                    assertEquals(-1, nav.visibleLast());
                } finally {
                    nav.close();
                }
            });
        } finally {
            model.clear();
            state.onNewRecording("");
        }
    }

    @Test public void invalidRangesAndExpiredPeakActionsPreserveViewportAndPendingSelection() throws Exception {
        model.clear();
        File file = File.createTempFile("stale-ranges-", ".aswf", app.getCacheDir());
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        try {
            SpectrogramArchive source = pendingSliceArchive(file, 800, "ranges");
            AtomSpectraSpectrogramData page = rawPageForPendingSlice(800, "ranges");
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    plot.layout(0, 0, 720, 600);
                    model.replace(page, source, 0);
                    state.onNewRecording(source.id);
                    state.fitTime = state.autoScroll = false;
                    AtomSpectraSpectrogramData.Snapshot snapshot = model.takeSnapshot();
                    state.project(snapshot);
                    plot.renderSpectrogram(snapshot, state, false);
                    SpectrogramNavigator nav = new SpectrogramNavigator(a, plot, () ->
                            plot.renderSpectrogram(snapshot, state, false));
                    try {
                        nav.bind(snapshot);
                        nav.seek(100);
                        long initial = nav.visibleFirst();
                        nav.openSlice(source, 650, 655);
                        for (long[] range : new long[][]{{-1, 0}, {400, 399}, {10, 800}, {799, Long.MAX_VALUE}}) {
                            nav.showInterval(range[0], range[1]);
                            nav.reveal(range[0], range[1]);
                            nav.openSlice(source, range[0], range[1]);
                            a.display.select(range[0], range[1]);
                        }
                        for (long row : new long[]{-1, 800, Long.MAX_VALUE}) {
                            nav.seek(row);
                            nav.detail(row);
                            nav.inspectPeak(row);
                        }
                        nav.openSlice(new SpectrogramArchive(), 100, 120);
                        assertEquals(initial, nav.visibleFirst());
                        assertEquals(650, plot.sliceFirst());
                        assertEquals(655, plot.sliceLast());
                        plot.getViewTreeObserver().dispatchOnPreDraw();
                        assertTrue(nav.visibleFirst() > initial);
                        assertTrue(nav.visibleFirst() <= 650 && nav.visibleLast() >= 655);
                        assertEquals(650, plot.sliceFirst());
                        assertEquals(655, plot.sliceLast());
                        assertSame(snapshot, plot.getSnapshot());
                    } finally {
                        nav.close();
                    }
                });
            }
        } finally {
            model.clear();
            state.onNewRecording("");
            file.delete();
        }
    }

    @Test public void staleEventsCannotChangeTheSelectionBetweenModelAndPlotReplacement() throws Exception {
        model.clear();
        File file = File.createTempFile("replacing-archive-", ".aswf", app.getCacheDir());
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        try {
            SpectrogramArchive source = pendingSliceArchive(file, 128, "new");
            AtomSpectraSpectrogramData page = rawPageForPendingSlice(128, "new");
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    AtomSpectraSpectrogramData.Snapshot before = plot.getSnapshot();
                    model.replace(page, source, 0);
                    state.onNewRecording(source.id);
                    state.fitTime = state.autoScroll = false;
                    AtomSpectraSpectrogramData.Snapshot snapshot = model.takeSnapshot();
                    state.project(snapshot);
                    SpectrogramNavigator nav = new SpectrogramNavigator(a, plot, () ->
                            plot.renderSpectrogram(snapshot, state, false));
                    try {
                        nav.bind(snapshot);
                        nav.openSlice(source, 12, 18);
                        assertFalse(nav.prepareChannels(2, false, 0, () -> fail("stale channel commit")));
                        assertFalse(state.fgSelected);
                        assertSame(before, plot.getSnapshot());
                        plot.renderSpectrogram(snapshot, state, false);
                        nav.openSlice(source, 24, 29);
                        assertTrue(state.fgSelected);
                        assertEquals(24, plot.sliceFirst());
                        assertEquals(29, plot.sliceLast());
                    } finally {
                        nav.close();
                    }
                });
            }
        } finally {
            state.onNewRecording("");
            model.clear();
            file.delete();
        }
    }

    @Test public void pendingSliceFitIsCancelledByNewSeekAndSelection() throws Exception {
        model.clear();
        File file = null;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        try {
            file = File.createTempFile("pending-slice-seek-", ".aswf", app.getCacheDir());
            final int rows = 1600;
            final AtomSpectraSpectrogramData page = rawPageForPendingSlice(rows, "pending-seek");
            final SpectrogramArchive source = pendingSliceArchive(file, rows, "pending-seek");
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    plot.layout(0, 0, 720, 600);
                    model.replace(page, source, 0);
                    state.onNewRecording(source.id);
                    state.fitTime = false;
                    state.autoScroll = false;
                    state.sbin = 1;
                    AtomSpectraSpectrogramData.Snapshot snapshot = model.takeSnapshot();
                    state.project(snapshot);
                    plot.renderSpectrogram(snapshot, state, false);
                    SpectrogramNavigator navigator = new SpectrogramNavigator(a, plot, () ->
                            plot.renderSpectrogram(model.takeSnapshot(), state, false));
                    try {
                        navigator.bind(snapshot);
                        long initialStart = snapshot.globalRow(plot.getVisibleStartRow());
                        final long oldFirst = 40, oldLast = oldFirst + 1;
                        navigator.openSlice(source, oldFirst, oldLast);
                        assertEquals("The slice fit must still be waiting for pre-draw",
                                initialStart, snapshot.globalRow(plot.getVisibleStartRow()));
                        assertEquals(oldFirst, snapshot.globalRow(state.fgLeftBound));
                        assertEquals(oldLast, snapshot.globalRow(state.fgRightBound));

                        final long newFirst = 1200, newLast = newFirst + 1;
                        state.selectRegion(false);
                        state.fgLeftBound = snapshot.project(newFirst);
                        state.fgRightBound = snapshot.project(newLast);
                        plot.renderSpectrogram(snapshot, state, false);
                        navigator.seek(1400);
                        long start = snapshot.globalRow(plot.getVisibleStartRow());
                        long end = snapshot.globalRow(plot.getVisibleEndRow());
                        assertTrue(start > oldLast);
                        assertTrue(start <= 1400 && end >= 1400);
                        assertEquals(newFirst, snapshot.globalRow(state.fgLeftBound));
                        assertEquals(newLast, snapshot.globalRow(state.fgRightBound));

                        plot.getViewTreeObserver().dispatchOnPreDraw();
                        assertEquals("A cancelled slice fit cannot move the newer viewport",
                                start, snapshot.globalRow(plot.getVisibleStartRow()));
                        assertEquals(end, snapshot.globalRow(plot.getVisibleEndRow()));
                        assertEquals("A cancelled slice fit cannot replace the newer selection",
                                newFirst, snapshot.globalRow(state.fgLeftBound));
                        assertEquals(newLast, snapshot.globalRow(state.fgRightBound));
                        assertEquals(newFirst, plot.sliceFirst());
                        assertEquals(newLast, plot.sliceLast());
                    } finally {
                        navigator.cancel();
                    }
                });
            }
        } finally {
            state.onNewRecording("");
            model.clear();
            if (file != null) file.delete();
        }
    }

    @Test public void copiedOverviewCannotCancelAnExplicitIntervalAndClosingStopsSliceFit() throws Exception {
        File file = File.createTempFile("pre-draw-interval-", ".aswf", app.getCacheDir());
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean oldFit = state.fitTime, oldAuto = state.autoScroll;
        int oldBin = state.sbin;
        model.clear();
        try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            SpectrogramArchive source = pendingSliceArchive(file, 1600, "pre-draw");
            screen.onActivity(a -> {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(a);
                plot.layout(0, 0, 720, 600);
                model.replace(rawPageForPendingSlice(600, "pre-draw"), source, 0);
                state.onNewRecording(source.id);
                state.fitTime = true;
                state.autoScroll = false;
                state.sbin = 1;
                AtomSpectraSpectrogramData.Snapshot page = model.takeSnapshot();
                state.project(page);
                plot.renderSpectrogram(page, state, false);
                int[] refreshes = {0};
                SpectrogramNavigator nav = new SpectrogramNavigator(a, plot, () -> refreshes[0]++);
                try {
                    CancellationToken[] interval = new CancellationToken[1];
                    androidx.core.view.OneShotPreDrawListener.add(plot, () -> {
                        nav.showInterval(1400, 1405);
                        assertTrue(state.fitTime);
                        interval[0] = pendingPage(nav);
                    });
                    nav.bind(page);
                    plot.getViewTreeObserver().dispatchOnPreDraw();
                    assertNotNull(interval[0]);
                    assertSame(interval[0], pendingPage(nav));
                    assertFalse(interval[0].isCancelled());
                    nav.cancel();
                    assertTrue(interval[0].isCancelled());
                    nav.openSlice(source, 10, 12);
                    assertEquals(1, refreshes[0]);
                    a.finish();
                    assertTrue(a.isFinishing());
                    plot.getViewTreeObserver().dispatchOnPreDraw();
                    assertNull(pendingPage(nav));
                    assertEquals(1, refreshes[0]);
                    assertSame(page, plot.getSnapshot());
                } finally {
                    nav.close();
                }
            });
        } finally {
            model.clear();
            state.onNewRecording("");
            state.fitTime = oldFit;
            state.autoScroll = oldAuto;
            state.sbin = oldBin;
            assertTrue(file.delete());
        }
    }

    @Test public void archiveReplacementDuringPreDrawCancelsCopiedSliceAndOverviewCallbacks() throws Exception {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean oldFit = state.fitTime, oldAuto = state.autoScroll;
        int oldBin = state.sbin;
        model.clear();
        try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            screen.onActivity(a -> {
                for (boolean overview : new boolean[]{true, false}) {
                    AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(a);
                    plot.layout(0, 0, 720, 600);
                    SpectrogramArchive previous = pendingSliceArchive(new File(app.getCacheDir(), "first-page"), 900, "first");
                    SpectrogramArchive current = pendingSliceArchive(new File(app.getCacheDir(), "next-page"), 1000, "next");
                    model.replace(rawPageForPendingSlice(900, "first"), previous, 0);
                    state.onNewRecording(previous.id);
                    state.fitTime = overview;
                    state.autoScroll = false;
                    state.project(model.takeSnapshot());
                    plot.renderSpectrogram(model.takeSnapshot(), state, false);
                    int[] refreshes = {0};
                    SpectrogramNavigator nav = new SpectrogramNavigator(a, plot, () -> {
                        refreshes[0]++;
                        plot.renderSpectrogram(model.takeSnapshot(), state, false);
                    });
                    try {
                        long[] viewport = {-1, -1};
                        // ViewTreeObserver dispatches a snapshot of listeners. Removing the
                        // later listener from bind() must also invalidate its copied action.
                        androidx.core.view.OneShotPreDrawListener.add(plot, () -> {
                            model.replace(rawPageForPendingSlice(1000, "next"), current, 0);
                            AtomSpectraSpectrogramData.Snapshot page = model.takeSnapshot();
                            state.onNewRecording(current.id);
                            state.fitTime = state.autoScroll = false;
                            state.selectRegion(false);
                            state.fgLeftBound = page.project(720);
                            state.fgRightBound = page.project(721);
                            state.project(page);
                            plot.renderSpectrogram(page, state, false);
                            nav.bind(page);
                            nav.seek(700);
                            viewport[0] = page.globalRow(plot.getVisibleStartRow());
                            viewport[1] = page.globalRow(plot.getVisibleEndRow());
                            assertTrue(viewport[0] > 31 && viewport[0] <= 700 && viewport[1] >= 700);
                            state.fitTime = overview;
                            refreshes[0] = 0;
                        });
                        nav.bind(plot.getSnapshot());
                        if (!overview) nav.openSlice(previous, 30, 31);
                        plot.getViewTreeObserver().dispatchOnPreDraw();
                        AtomSpectraSpectrogramData.Snapshot page = plot.getSnapshot();
                        assertSame(current, page.source);
                        assertEquals(0, refreshes[0]);
                        assertEquals(viewport[0], page.globalRow(plot.getVisibleStartRow()));
                        assertEquals(viewport[1], page.globalRow(plot.getVisibleEndRow()));
                        assertEquals(720, plot.sliceFirst());
                        assertEquals(721, plot.sliceLast());
                    } finally {
                        nav.close();
                    }
                }
            });
        } finally {
            model.clear();
            state.onNewRecording("");
            state.fitTime = oldFit;
            state.autoScroll = oldAuto;
            state.sbin = oldBin;
        }
    }

    @Test public void pendingSliceFitIsCancelledWhenArchiveChanges() throws Exception {
        model.clear();
        File oldFile = null, newFile = null;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        try {
            oldFile = File.createTempFile("pending-slice-old-", ".aswf", app.getCacheDir());
            newFile = File.createTempFile("pending-slice-new-", ".aswf", app.getCacheDir());
            final int oldRows = 900;
            final int newRows = 1000;
            final AtomSpectraSpectrogramData oldPage = rawPageForPendingSlice(oldRows, "pending-old");
            final AtomSpectraSpectrogramData newPage = rawPageForPendingSlice(newRows, "pending-new");
            final SpectrogramArchive oldSource = pendingSliceArchive(oldFile, oldRows, "pending-old");
            final SpectrogramArchive newSource = pendingSliceArchive(newFile, newRows, "pending-new");
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    plot.layout(0, 0, 720, 600);
                    model.replace(oldPage, oldSource, 0);
                    state.onNewRecording(oldSource.id);
                    state.fitTime = false;
                    state.autoScroll = false;
                    state.sbin = 1;
                    AtomSpectraSpectrogramData.Snapshot before = model.takeSnapshot();
                    state.project(before);
                    plot.renderSpectrogram(before, state, false);
                    SpectrogramNavigator navigator = new SpectrogramNavigator(a, plot, () ->
                            plot.renderSpectrogram(model.takeSnapshot(), state, false));
                    try {
                        navigator.bind(before);
                        navigator.openSlice(oldSource, 30, 31);
                        assertEquals(30, before.globalRow(state.fgLeftBound));

                        model.replace(newPage, newSource, 0);
                        AtomSpectraSpectrogramData.Snapshot current = model.takeSnapshot();
                        state.onNewRecording(newSource.id);
                        state.fitTime = false;
                        state.autoScroll = false;
                        state.sbin = 1;
                        state.project(current);
                        plot.renderSpectrogram(current, state, false);
                        navigator.bind(current);

                        final long newFirst = 720, newLast = newFirst + 1;
                        state.selectRegion(false);
                        state.fgLeftBound = current.project(newFirst);
                        state.fgRightBound = current.project(newLast);
                        plot.renderSpectrogram(current, state, false);
                        navigator.seek(700);
                        long start = current.globalRow(plot.getVisibleStartRow());
                        long end = current.globalRow(plot.getVisibleEndRow());
                        assertTrue(start > 31);
                        assertTrue(start <= 700 && end >= 700);
                        assertSame(newSource, plot.getSnapshot().source);
                        assertEquals(newFirst, current.globalRow(state.fgLeftBound));
                        assertEquals(newLast, current.globalRow(state.fgRightBound));

                        plot.getViewTreeObserver().dispatchOnPreDraw();
                        assertSame(newSource, plot.getSnapshot().source);
                        assertEquals("The old archive's slice fit cannot move the new viewport",
                                start, current.globalRow(plot.getVisibleStartRow()));
                        assertEquals(end, current.globalRow(plot.getVisibleEndRow()));
                        assertEquals("The old archive's slice fit cannot replace the new selection",
                                newFirst, current.globalRow(state.fgLeftBound));
                        assertEquals(newLast, current.globalRow(state.fgRightBound));
                        assertEquals(newFirst, plot.sliceFirst());
                        assertEquals(newLast, plot.sliceLast());
                    } finally {
                        navigator.cancel();
                    }
                });
            }
        } finally {
            state.onNewRecording("");
            model.clear();
            if (oldFile != null) oldFile.delete();
            if (newFile != null) newFile.delete();
        }
    }

    private SpectrogramPositionView attachPositionTimeline(android.app.Activity activity, int width, int height,
                                                           long first, long last, long total) {
        SpectrogramPositionView view = new SpectrogramPositionView(activity, null);
        android.view.ViewGroup content = (android.view.ViewGroup) activity.findViewById(android.R.id.content);
        content.addView(view, new android.view.ViewGroup.LayoutParams(width, height));
        view.layout(0, 0, width, height);
        view.setRange(first, last, total);
        return view;
    }

    private static void resizePositionTimeline(SpectrogramPositionView view, int width, int height) {
        android.view.ViewGroup.LayoutParams params = view.getLayoutParams();
        params.width = width;
        params.height = height;
        view.setLayoutParams(params);
        view.layout(0, 0, width, height);
    }

    private static void closePositionTimeline(SpectrogramPositionView view) {
        if (view == null) return;
        android.view.ViewParent parent = view.getParent();
        if (parent instanceof android.view.ViewGroup) ((android.view.ViewGroup) parent).removeView(view);
        view.close();
    }

    private Bitmap awaitPositionThumbnail(SpectrogramPositionView view, Bitmap placeholder) {
        long until = SystemClock.elapsedRealtime() + 15000;
        while (SystemClock.elapsedRealtime() < until) {
            final Bitmap[] drawn = new Bitmap[1];
            instrumentation.runOnMainSync(() -> {
                drawn[0] = positionBitmap(view);
            });
            if (!placeholder.sameAs(drawn[0])) return drawn[0];
            drawn[0].recycle();
            Thread.yield();
        }
        fail("Position overview thumbnail did not load");
        return null;
    }

    @Test public void positionOverviewCacheRebuildsAfterResizeAndScrollUsesThumbnail() throws Exception {
        File file = new File(app.getCacheDir(), "position-cache-" + System.nanoTime() + ".aswf");
        SpectrogramArchive archive = new SpectrogramArchive();
        SpectrogramPositionView[] views = new SpectrogramPositionView[3];
        java.util.ArrayList<Bitmap> bitmaps = new java.util.ArrayList<>();
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 3)) {
                for (int i = 0; i < 96; i++) writer.write(new long[]{i + 1, 1, 0}, 1000000);
                writer.complete();
            }
            archive.append(new SpectrogramArchive.Part(file, 8, new CancellationToken()));
            final int total = (int) archive.total;
            assertEquals(96, total);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                final Bitmap[] placeholder = new Bitmap[1];
                screen.onActivity(a -> {
                    views[0] = attachPositionTimeline(a, 400, 160, 0, 19, total);
                    placeholder[0] = positionBitmap(views[0]);
                    views[0].bind(archive);
                });
                bitmaps.add(placeholder[0]);
                Bitmap initial = awaitPositionThumbnail(views[0], placeholder[0]);
                bitmaps.add(initial);

                final Bitmap[] stage = new Bitmap[1];
                instrumentation.runOnMainSync(() -> {
                    views[0].setRange(40, 59, total);
                    stage[0] = positionBitmap(views[0]);
                });
                Bitmap scrolled = stage[0];
                bitmaps.add(scrolled);
                assertFalse("Scrolling must move the band on the cached overview", initial.sameAs(scrolled));
                int barY = (int) Math.floor(160 - 23 * app.getResources().getDisplayMetrics().density) - 1;
                assertEquals("Pixels outside both viewports must keep the same cached overview",
                        initial.getPixel(300, barY), scrolled.getPixel(300, barY));
                assertNotEquals("The scrolled band must expose the overview inside the new viewport",
                        initial.getPixel(200, barY), scrolled.getPixel(200, barY));
                assertTrue("The new band must show the thumbnail instead of the empty background",
                        scrolled.getPixel(200, barY) != 0xff0a1116);

                instrumentation.runOnMainSync(() -> {
                    resizePositionTimeline(views[0], 320, 160);
                    stage[0] = positionBitmap(views[0]);
                });
                Bitmap widthResized = stage[0];
                bitmaps.add(widthResized);
                final Bitmap[] secondPlaceholder = new Bitmap[1];
                screen.onActivity(a -> {
                    views[1] = attachPositionTimeline(a, 320, 160, 40, 59, total);
                    secondPlaceholder[0] = positionBitmap(views[1]);
                    views[1].bind(archive);
                });
                bitmaps.add(secondPlaceholder[0]);
                Bitmap freshWidth = awaitPositionThumbnail(views[1], secondPlaceholder[0]);
                bitmaps.add(freshWidth);
                assertTrue("A width change must rebuild the overview cache at the new size",
                        freshWidth.sameAs(widthResized));

                final Bitmap[] stageFresh = new Bitmap[1];
                instrumentation.runOnMainSync(() -> {
                    views[0].setRange(70, 89, total);
                    views[1].setRange(70, 89, total);
                    stage[0] = positionBitmap(views[0]);
                    stageFresh[0] = positionBitmap(views[1]);
                });
                Bitmap resizedScrolled = stage[0];
                Bitmap freshScrolled = stageFresh[0];
                bitmaps.add(resizedScrolled);
                bitmaps.add(freshScrolled);
                assertFalse("Scrolling after a resize must still move the band", widthResized.sameAs(resizedScrolled));
                assertTrue("Scrolling must keep the resized overview identical to a freshly rendered one",
                        freshScrolled.sameAs(resizedScrolled));

                instrumentation.runOnMainSync(() -> {
                    resizePositionTimeline(views[0], 320, 120);
                    stage[0] = positionBitmap(views[0]);
                });
                Bitmap heightResized = stage[0];
                bitmaps.add(heightResized);
                final Bitmap[] thirdPlaceholder = new Bitmap[1];
                screen.onActivity(a -> {
                    views[2] = attachPositionTimeline(a, 320, 120, 70, 89, total);
                    thirdPlaceholder[0] = positionBitmap(views[2]);
                    views[2].bind(archive);
                });
                bitmaps.add(thirdPlaceholder[0]);
                Bitmap freshHeight = awaitPositionThumbnail(views[2], thirdPlaceholder[0]);
                bitmaps.add(freshHeight);
                assertTrue("A height change must rebuild the overview cache at the new size",
                        freshHeight.sameAs(heightResized));
            }
        } finally {
            instrumentation.runOnMainSync(() -> {
                for (SpectrogramPositionView view : views) closePositionTimeline(view);
            });
            for (Bitmap bitmap : bitmaps) {
                if (bitmap != null && !bitmap.isRecycled()) bitmap.recycle();
            }
            archive.lifetime.cancel();
            file.delete();
        }
    }

    @Test public void timelineRejectsReleaseFromThePreviousArchiveAndRestoresSingleTouch() {
        instrumentation.runOnMainSync(() -> {
            SpectrogramPositionView timeline = positionTimeline(20, 39, 100);
            java.util.List<Long> seeks = new java.util.ArrayList<>();
            int[] taps = {0};
            timeline.onSeek(seeks::add);
            timeline.setOnClickListener(v -> taps[0]++);
            try {
                for (boolean drag : new boolean[]{true, false}) {
                    assertTrue(touch(timeline, MotionEvent.ACTION_DOWN, 50, 80));
                    if (drag) assertTrue(touch(timeline, MotionEvent.ACTION_MOVE, 220, 80));
                    timeline.bind(new SpectrogramArchive());
                    timeline.setRange(10, 29, 100);
                    touch(timeline, MotionEvent.ACTION_UP, drag ? 300 : 50, 80);
                    assertTrue("release sought into a different recording " + seeks, seeks.isEmpty());
                    assertEquals(0, taps[0]);
                }
                assertTrue(touch(timeline, MotionEvent.ACTION_DOWN, 50, 80));
                assertTrue(touch(timeline, MotionEvent.ACTION_UP, 50, 80));
                assertEquals(1, taps[0]);
                assertTrue(touch(timeline, MotionEvent.ACTION_DOWN, 50, 80));
                assertTrue(touch(timeline, MotionEvent.ACTION_UP, 250, 80));
                assertEquals(Collections.singletonList(60L), seeks);
            } finally { timeline.close(); }
        });
    }

    @Test public void timelineDragBackToAnchorAndZeroWidthDoNotSeek() {
        instrumentation.runOnMainSync(() -> {
            SpectrogramPositionView view = positionTimeline(20, 39, 100);
            java.util.ArrayList<Long> seeks = new java.util.ArrayList<>();
            view.onSeek(left -> seeks.add(left));
            int[] clicks = {0};
            view.setOnClickListener(v -> clicks[0]++);
            Bitmap committed = positionBitmap(view);
            Bitmap away = null, back = null, settled = null;
            try {
                assertTrue(touch(view, MotionEvent.ACTION_DOWN, 100, 80));
                assertTrue(touch(view, MotionEvent.ACTION_MOVE, 300, 80));
                away = positionBitmap(view);
                assertFalse("Dragging away must preview a different band", committed.sameAs(away));
                assertTrue("Move events must not seek before release", seeks.isEmpty());
                assertTrue(touch(view, MotionEvent.ACTION_MOVE, 100, 80));
                back = positionBitmap(view);
                assertTrue("Returning to the anchor must restore the committed band preview", committed.sameAs(back));
                assertTrue(touch(view, MotionEvent.ACTION_UP, 100, 80));
                assertTrue("Releasing back at the anchor must not seek", seeks.isEmpty());
                assertEquals("A returning drag is not a click", 0, clicks[0]);
                settled = positionBitmap(view);
                assertTrue("The committed band remains after releasing at the anchor", committed.sameAs(settled));
            } finally {
                committed.recycle();
                if (away != null) away.recycle();
                if (back != null) back.recycle();
                if (settled != null) settled.recycle();
            }

            SpectrogramPositionView zero = new SpectrogramPositionView(app, null);
            assertEquals("The untouched view has no laid-out width", 0, zero.getWidth());
            zero.setRange(0, 9, 100);
            java.util.ArrayList<Long> zeroSeeks = new java.util.ArrayList<>();
            zero.onSeek(left -> zeroSeeks.add(left));
            assertFalse("A handled click requires a listener", zero.performClick());
            assertFalse("Zero width must ignore DOWN", touch(zero, MotionEvent.ACTION_DOWN, 20, 80));
            assertFalse("Zero width must ignore MOVE", touch(zero, MotionEvent.ACTION_MOVE, 320, 80));
            assertFalse("Zero width must ignore UP", touch(zero, MotionEvent.ACTION_UP, 320, 80));
            assertFalse("Zero width must ignore CANCEL", touch(zero, MotionEvent.ACTION_CANCEL, 320, 80));
            assertTrue("Zero width must never seek", zeroSeeks.isEmpty());
        });
    }

    @Test public void dragUsesUpdatedTotalForExactSeekAndCancelRestoresBand() {
        instrumentation.runOnMainSync(() -> {
            SpectrogramPositionView view = positionTimeline(20, 39, 100);
            java.util.ArrayList<Long> seeks = new java.util.ArrayList<>();
            view.onSeek(left -> seeks.add(left));
            Bitmap committed = null, dragged = null, restored = null;
            try {
                assertTrue(touch(view, MotionEvent.ACTION_DOWN, 100, 80));
                assertTrue(touch(view, MotionEvent.ACTION_MOVE, 200, 80));
                assertTrue("No seek while the finger is down", seeks.isEmpty());
                view.setRange(20, 39, 200);
                assertTrue(touch(view, MotionEvent.ACTION_MOVE, 300, 80));
                Bitmap preview = positionBitmap(view);
                Bitmap expectedPreview = positionBitmap(positionTimeline(120, 139, 200));
                try {
                    assertTrue("Moving after the total update must preview the new global band",
                            expectedPreview.sameAs(preview));
                } finally {
                    expectedPreview.recycle();
                    preview.recycle();
                }
                assertTrue(touch(view, MotionEvent.ACTION_UP, 300, 80));
                assertEquals("Only release seeks, using the grown total and the original anchor",
                        Collections.singletonList(120L), seeks);

                assertTrue(touch(view, MotionEvent.ACTION_DOWN, 100, 80));
                assertTrue(touch(view, MotionEvent.ACTION_MOVE, 200, 80));
                view.setRange(20, 39, 120);
                assertTrue(touch(view, MotionEvent.ACTION_MOVE, 390, 80));
                assertTrue(touch(view, MotionEvent.ACTION_UP, 390, 80));
                assertEquals("A shrunk total must clamp the exact global target row",
                        java.util.Arrays.asList(120L, 100L), seeks);
                assertEquals("Exactly two seeks were committed", 2, seeks.size());

                committed = positionBitmap(view);
                assertTrue(touch(view, MotionEvent.ACTION_DOWN, 100, 80));
                assertTrue(touch(view, MotionEvent.ACTION_MOVE, 300, 80));
                dragged = positionBitmap(view);
                assertFalse("Dragging with the updated total must preview another band", committed.sameAs(dragged));
                assertEquals("A preview must not seek", 2, seeks.size());
                assertTrue(touch(view, MotionEvent.ACTION_CANCEL, 300, 80));
                restored = positionBitmap(view);
                assertTrue("Cancel must restore the committed band after the total update",
                        committed.sameAs(restored));
                assertEquals("Cancel must not add a seek", 2, seeks.size());
            } finally {
                if (committed != null) committed.recycle();
                if (dragged != null) dragged.recycle();
                if (restored != null) restored.recycle();
            }
        });
    }

    @Test @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    public void unavailableIntervalKeepsPageAcrossRecreationAndCanBeRetried() throws Exception {
        model.clear();
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        int previousBin = state.sbin;
        boolean previousFit = state.fitTime, previousAuto = state.autoScroll;
        File file = File.createTempFile("interval-retry-", ".aswf", app.getCacheDir());
        File offline = new File(file.getParentFile(), file.getName() + ".offline");
        try {
            replaceLevelsFile(file, 256, 3, 1700000000000L);
            CancellationToken token = new CancellationToken();
            SpectrogramArchive source = new SpectrogramArchive();
            source.append(new SpectrogramArchive.Part(file, 8, token));
            model.replace(source.window(0, 30, token, ignored -> {}), source, 0);
            state.onNewRecording(source.id);
            state.fitTime = state.autoScroll = false;
            state.sbin = 1;
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                for (boolean retry : new boolean[]{false, true}) {
                    screen.onActivity(a -> {
                        SpectrogramNavigator nav = (SpectrogramNavigator) read(a, "navigator");
                        assertEquals(0, nav.visibleFirst());
                        assertEquals(29, nav.visibleLast());
                        assertTrue(a.findViewById(R.id.spgLocation).performClick());
                    });
                    android.view.View[] button = {null};
                    intervalFields(screen, android.R.string.ok, (a, from, to, apply) -> {
                        from.setText("151");
                        to.setText("154");
                        if (!retry) assertTrue(file.renameTo(offline));
                        button[0] = apply;
                        assertTrue(apply.performClick());
                        assertNull(from.getError());
                        assertNull(to.getError());
                    });
                    java.util.concurrent.atomic.AtomicBoolean done = new java.util.concurrent.atomic.AtomicBoolean();
                    waitFor("window request settled", () -> {
                        screen.onActivity(a -> done.set(!button[0].isAttachedToWindow() && a.hasWindowFocus()
                                && read(read(a, "navigator"), "pending") == null));
                        return done.get();
                    });
                    if (!retry) {
                        assertTrue(offline.renameTo(file));
                        screen.recreate();
                    } else {
                        screen.onActivity(a -> {
                            SpectrogramNavigator nav = (SpectrogramNavigator) read(a, "navigator");
                            assertEquals(150, nav.visibleFirst());
                            assertEquals(153, nav.visibleLast());
                            assertEquals(4, state.intervalLines);
                        });
                    }
                }
            }
        } finally {
            model.clear();
            state.onNewRecording("");
            state.sbin = previousBin;
            state.fitTime = previousFit;
            state.autoScroll = previousAuto;
            if (offline.exists()) assertTrue(offline.delete());
            if (file.exists()) assertTrue(file.delete());
        }
    }

    @Test public void touchDuringIntervalLoadCannotCancelItAsAnAutomaticOverview() throws Exception {
        checkIntervalOwnership(false);
    }

    @Test public void cancelledLiveIntervalStillShowsTheNextRecordedRow() throws Exception {
        checkIntervalOwnership(true);
    }

    private void checkIntervalOwnership(boolean live) throws Exception {
        model.clear();
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        int previousBin = state.sbin;
        boolean previousFit = state.fitTime, previousAuto = state.autoScroll;
        File file = File.createTempFile("interval-ownership-", ".aswf", app.getCacheDir());
        try {
            replaceLevelsFile(file, 256, 3, 1700000000000L);
            CancellationToken token = new CancellationToken();
            SpectrogramArchive source = new SpectrogramArchive();
            source.append(new SpectrogramArchive.Part(file, 8, token));
            int start = live ? 226 : 0;
            AtomSpectraSpectrogramData page = source.window(start, 30, token, ignored -> {});
            source.live = live;
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> {
                    model.replace(page, source, start);
                    state.onNewRecording(source.id);
                    state.fitTime = !live;
                    state.autoScroll = live;
                    state.sbin = 1;
                    state.project(model.takeSnapshot());
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    SpectrogramNavigator nav = (SpectrogramNavigator) read(a, "navigator");
                    nav.bind(model.takeSnapshot());
                    plot.renderSpectrogram(model.takeSnapshot(), state, live);
                    assertEquals(start, nav.visibleFirst());
                    assertEquals(start + 29, nav.visibleLast());
                    assertTrue(model.followsTail());
                    if (live) assertTrue(state.autoScroll);
                    else assertNotNull(read(nav, "pendingOverviewFit"));
                    nav.showInterval(150, 153);
                    Object request = read(nav, "pending");
                    assertNotNull(request);
                    if (live) {
                        nav.cancel();
                        model.addDelta(new long[]{9, 0, 0, 0, 0}, 1, 1700000256000L,
                                new double[]{0, 1}, RowTelemetry.EMPTY);
                        AtomSpectraSpectrogramData.Snapshot next = model.snapshotForDisplay(state.autoScroll);
                        plot.renderSpectrogram(next, state, state.autoScroll);
                        assertEquals(257, next.totalRows());
                        assertEquals(256, nav.visibleLast());
                        assertTrue(model.followsTail());
                        assertTrue(state.autoScroll);
                    } else {
                        assertTrue(deferSample(nav, MotionEvent.ACTION_DOWN, 300));
                        assertTrue(deferSample(nav, MotionEvent.ACTION_UP, 300));
                        assertSame(request, read(nav, "pending"));
                    }
                });
                if (!live) {
                    waitFor("requested interval published", () -> state.intervalLines == 4);
                    screen.onActivity(a -> {
                        SpectrogramNavigator nav = (SpectrogramNavigator) read(a, "navigator");
                        assertFalse(state.fitTime);
                        assertEquals(150, nav.visibleFirst());
                        assertEquals(153, nav.visibleLast());
                    });
                }
            }
        } finally {
            model.clear();
            state.onNewRecording("");
            state.sbin = previousBin;
            state.fitTime = previousFit;
            state.autoScroll = previousAuto;
            if (file.exists()) assertTrue(file.delete());
        }
    }

    @Test public void liveRowArrivingDuringGroupedIntervalIsVisibleAfterCancellation() throws Exception {
        model.clear();
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        int previousBin = state.sbin;
        boolean previousFit = state.fitTime, previousAuto = state.autoScroll;
        File file = File.createTempFile("live-interval-", ".aswf", app.getCacheDir());
        try {
            replaceLevelsFile(file, 2048, 3, 1700000000000L);
            CancellationToken token = new CancellationToken();
            SpectrogramArchive source = new SpectrogramArchive();
            source.append(new SpectrogramArchive.Part(file, 8, token));
            AtomSpectraSpectrogramData page = source.window(0, 2048, token, ignored -> {});
            source.live = true;
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> {
                    model.replace(page, source, 0);
                    state.onNewRecording(source.id);
                    state.fitTime = false;
                    state.autoScroll = true;
                    state.sbin = 1;
                    state.project(model.takeSnapshot());
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    SpectrogramNavigator nav = (SpectrogramNavigator) read(a, "navigator");
                    nav.bind(model.takeSnapshot());
                    plot.layout(0, 0, 720, 600);
                    plot.renderSpectrogram(model.takeSnapshot(), state, true);
                    int lines = plot.linesPerScreen();
                    assertTrue(lines > 2 && 2 * lines < 2048);
                    assertTrue(model.followsTail());
                    assertEquals(2047, nav.visibleLast());
                    nav.showInterval(0, lines * 3 / 2 - 1);
                    assertEquals(2, nav.requestedBin());
                    assertNotNull(read(nav, "pending"));
                    model.addDelta(new long[]{9, 0, 0, 0, 0}, 1, 1700002048000L,
                            new double[]{0, 1}, RowTelemetry.EMPTY);
                    plot.renderSpectrogram(model.snapshotForDisplay(state.autoScroll), state, state.autoScroll);
                    nav.cancel();
                    assertEquals(2049, plot.getSnapshot().totalRows());
                    assertEquals(2048, nav.visibleLast());
                    assertEquals(1, state.sbin);
                    assertTrue(state.autoScroll);
                    assertTrue(model.followsTail());
                });
            }
        } finally {
            model.clear();
            state.onNewRecording("");
            state.sbin = previousBin;
            state.fitTime = previousFit;
            state.autoScroll = previousAuto;
            if (file.exists()) assertTrue(file.delete());
        }
    }

    @Test public void failedIntervalReadPreservesVisibleRowsAfterRedraw() throws Exception {
        checkUnpublishedInterval(false);
    }

    @Test public void cancelledIntervalKeepsPreviousManualPitchAfterRedraw() throws Exception {
        checkUnpublishedInterval(true);
    }

    private void checkUnpublishedInterval(boolean cancel) throws Exception {
        model.clear();
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        int previousBin = state.sbin;
        boolean previousFit = state.fitTime, previousAuto = state.autoScroll;
        File file = File.createTempFile("nav-interval-", ".aswf", app.getCacheDir());
        SpectrogramNavigator[] nav = {null};
        int[] pitch = new int[1];
        long[] bounds = new long[2];
        try {
            replaceLevelsFile(file, 256, 3, 1700000000000L);
            CancellationToken token = new CancellationToken();
            SpectrogramArchive source = new SpectrogramArchive();
            source.append(new SpectrogramArchive.Part(file, 8, token));
            AtomSpectraSpectrogramData partial = source.window(0, 30, token, ignored -> {});
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                try {
                    screen.onActivity(a -> {
                        AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                        model.replace(partial, source, 0);
                        state.onNewRecording(source.id);
                        state.fitTime = state.autoScroll = false;
                        state.sbin = 1;
                        state.selectRegion(false);
                        state.project(model.takeSnapshot());
                        plot.renderSpectrogram(model.takeSnapshot(), state, false);
                        nav[0] = new SpectrogramNavigator(a, plot,
                                () -> plot.renderSpectrogram(model.takeSnapshot(), state, false));
                        nav[0].bind(model.takeSnapshot());
                    });
                    InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                    screen.onActivity(a -> {
                        AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                        assertTrue(plot.linesPerScreen() >= 12);
                        if (cancel) nav[0].showInterval(3, 14);
                        assertEquals(cancel ? 12 : 0, state.intervalLines);
                        pitch[0] = plot.linePixels();
                        bounds[0] = nav[0].visibleFirst();
                        bounds[1] = nav[0].visibleLast();
                        assertTrue(bounds[1] - bounds[0] >= 10);
                        if (!cancel) assertTrue(file.delete());
                        nav[0].showInterval(150, 153);
                        assertNotNull(read(nav[0], "pending"));
                        if (cancel) nav[0].cancel();
                    });
                    waitFor("interval read must settle", () -> read(nav[0], "pending") == null);
                    screen.onActivity(a -> {
                        AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                        assertEquals(0, model.takeSnapshot().firstRow());
                        assertEquals(30, model.takeSnapshot().rowCount());
                        plot.renderSpectrogram(model.takeSnapshot(), state, false);
                        assertEquals("failed request changed pitch", pitch[0], plot.linePixels());
                        assertEquals(bounds[0], nav[0].visibleFirst());
                        assertEquals(bounds[1], nav[0].visibleLast());
                        assertEquals(cancel ? 12 : 0, state.intervalLines);
                    });
                } finally {
                    screen.onActivity(a -> { if (nav[0] != null) nav[0].close(); });
                }
            }
        } finally {
            model.clear();
            state.onNewRecording("");
            state.sbin = previousBin;
            state.fitTime = previousFit;
            state.autoScroll = previousAuto;
            if (file.exists()) assertTrue(file.delete());
        }
    }

    @Test public void failedOverviewRestoresWindowAndNextSeekLoadsRecoveredFile() throws Exception {
        model.clear();
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        int previousBin = state.sbin;
        boolean previousFit = state.fitTime, previousAuto = state.autoScroll;
        final int total = 64;
        final File file = new File(app.getCacheDir(), "failed-window-" + System.nanoTime() + ".aswf");
        final SpectrogramNavigator[] navigator = {null};
        final AtomSpectraSpectrogramData.Snapshot[] before = {null};
        final java.util.concurrent.atomic.AtomicInteger refreshes =
                new java.util.concurrent.atomic.AtomicInteger();
        try {
            replaceLevelsFile(file, total, 3, 1700000000000L);
            CancellationToken token = new CancellationToken();
            final SpectrogramArchive source = new SpectrogramArchive();
            source.append(new SpectrogramArchive.Part(file, 8, token));
            final AtomSpectraSpectrogramData partial = source.window(0, 30, token, ignored -> {});
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                try {
                    screen.onActivity(a -> {
                        AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                        plot.layout(0, 0, 720, 600);
                        model.replace(partial, source, 0);
                        state.onNewRecording(source.id);
                        state.fitTime = false;
                        state.autoScroll = false;
                        state.sbin = 1;
                        state.selectRegion(false);
                        AtomSpectraSpectrogramData.Snapshot snapshot = model.takeSnapshot();
                        before[0] = snapshot;
                        state.project(snapshot);
                        plot.renderSpectrogram(snapshot, state, false);
                        navigator[0] = new SpectrogramNavigator(a, plot, () -> refreshes.incrementAndGet());
                        navigator[0].bind(snapshot);
                        assertTrue(file.delete());
                        state.fitTime = true;
                        navigator[0].fitRecording();
                        assertTrue("fit must queue a worker request", navigator[0].requestedBin() > 0);
                    });
                    waitFor("failed overview must finish its pending request",
                            () -> refreshes.get() == 1 && !state.fitTime
                                    && navigator[0].requestedBin() == state.sbin);
                    screen.onActivity(a -> {
                        AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                        assertSame(before[0], plot.getSnapshot());
                        AtomSpectraSpectrogramData.Snapshot kept = model.takeSnapshot();
                        assertSame(source, kept.source);
                        assertEquals(0, kept.firstRow());
                        assertEquals(30, kept.rowCount());
                        assertEquals(1, kept.stride());
                        assertEquals(0, navigator[0].visibleFirst());
                        assertEquals(29, navigator[0].visibleLast());
                        assertEquals(1, state.sbin);
                        assertEquals(1, navigator[0].requestedBin());
                        assertEquals(android.view.View.GONE, a.findViewById(R.id.spgReading).getVisibility());
                        assertEquals(android.view.View.GONE,
                                a.findViewById(R.id.spgOverviewStatus).getVisibility());
                    });
                    replaceLevelsFile(file, total, 7, 1700000001000L);
                    screen.onActivity(a -> navigator[0].seek(48));
                    waitFor("a seek after the failed request must publish the rewritten file", () -> {
                        AtomSpectraSpectrogramData.Snapshot page = model.takeSnapshot();
                        return page != before[0] && page.atRow(48) != null;
                    });
                    screen.onActivity(a -> {
                        AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                        AtomSpectraSpectrogramData.Snapshot recovered = model.takeSnapshot();
                        assertNotSame(before[0], recovered);
                        assertSame(source, recovered.source);
                        AtomSpectraSpectrogramData.Snapshot shown = plot.getSnapshot();
                        assertSame(source, shown.source);
                        assertEquals(recovered.firstRow(), shown.firstRow());
                        assertEquals(recovered.rowCount(), shown.rowCount());
                        assertEquals(recovered.stride(), shown.stride());
                        assertTrue(recovered.firstRow() <= 48);
                        assertTrue(recovered.firstRow() + recovered.rowCount() <= total);
                        assertNotNull(recovered.atRow(48));
                        assertEquals(7, recovered.getSegments().get(0).getSpectrogram().get(0)[0], 0);
                        assertEquals(1, state.sbin);
                        assertEquals(1, navigator[0].requestedBin());
                        assertFalse(state.fitTime);
                        assertEquals(1, refreshes.get());
                    });
                } finally {
                    screen.onActivity(a -> {
                        if (navigator[0] != null) navigator[0].close();
                    });
                }
            }
        } finally {
            model.clear();
            state.onNewRecording("");
            state.sbin = previousBin;
            state.fitTime = previousFit;
            state.autoScroll = previousAuto;
            file.delete();
        }
    }

    @Test public void changingArchiveCancelsPendingWindowAndPublishesNewSource() throws Exception {
        model.clear();
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        int previousBin = state.sbin;
        boolean previousFit = state.fitTime, previousAuto = state.autoScroll;
        final File firstFile = new File(app.getCacheDir(), "cancel-old-" + System.nanoTime() + ".aswf");
        final File secondFile = new File(app.getCacheDir(), "cancel-new-" + System.nanoTime() + ".aswf");
        final SpectrogramNavigator[] navigator = {null};
        final AtomSpectraSpectrogramData.Snapshot[] replaced = {null};
        final int secondRows = 2000;
        try {
            replaceLevelsFile(firstFile, 1800, 3, 1700000000000L);
            replaceLevelsFile(secondFile, secondRows, 9, 1700000001000L);
            CancellationToken token = new CancellationToken();
            final SpectrogramArchive firstSource = new SpectrogramArchive();
            firstSource.append(new SpectrogramArchive.Part(firstFile, 8, token));
            final SpectrogramArchive secondSource = new SpectrogramArchive();
            secondSource.append(new SpectrogramArchive.Part(secondFile, 8, token));
            final AtomSpectraSpectrogramData firstPage = firstSource.window(0, 600, token, ignored -> {});
            final AtomSpectraSpectrogramData secondPage = secondSource.window(0, 600, token, ignored -> {});
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                try {
                    screen.onActivity(a -> {
                        AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                        plot.layout(0, 0, 720, 600);
                        model.replace(firstPage, firstSource, 0);
                        state.onNewRecording(firstSource.id);
                        state.fitTime = false;
                        state.autoScroll = false;
                        state.sbin = 1;
                        state.selectRegion(false);
                        AtomSpectraSpectrogramData.Snapshot opened = model.takeSnapshot();
                        state.project(opened);
                        plot.renderSpectrogram(opened, state, false);
                        navigator[0] = new SpectrogramNavigator(a, plot, () ->
                                plot.renderSpectrogram(model.takeSnapshot(), state, false));
                        navigator[0].bind(opened);
                        navigator[0].seek(1500);
                        assertEquals(1, navigator[0].requestedBin());
                        // Replace the source before the queued worker result can reach the UI thread.
                        model.replace(secondPage, secondSource, 0);
                        state.onNewRecording(secondSource.id);
                        state.fitTime = false;
                        state.autoScroll = false;
                        state.sbin = 1;
                        state.selectRegion(false);
                        AtomSpectraSpectrogramData.Snapshot replacement = model.takeSnapshot();
                        replaced[0] = replacement;
                        state.project(replacement);
                        plot.renderSpectrogram(replacement, state, false);
                        navigator[0].bind(replacement);
                        navigator[0].seek(1900);
                        assertEquals(1, navigator[0].requestedBin());
                    });
                    waitFor("the replacement archive request must publish its own window", () -> {
                        AtomSpectraSpectrogramData.Snapshot page = model.takeSnapshot();
                        return page != replaced[0] && page.atRow(1900) != null;
                    });
                    screen.onActivity(a -> {
                        AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                        AtomSpectraSpectrogramData.Snapshot published = model.takeSnapshot();
                        assertSame(secondSource, model.archive());
                        assertSame(secondSource, published.source);
                        AtomSpectraSpectrogramData.Snapshot shown = plot.getSnapshot();
                        assertSame(secondSource, shown.source);
                        assertEquals(published.firstRow(), shown.firstRow());
                        assertEquals(published.rowCount(), shown.rowCount());
                        assertEquals(published.stride(), shown.stride());
                        assertTrue(published.firstRow() <= 1900);
                        assertTrue(published.firstRow() + published.rowCount() <= secondRows);
                        assertNotNull(published.atRow(1900));
                        assertEquals(9, published.getSegments().get(0).getSpectrogram().get(0)[0], 0);
                        assertEquals(1, state.sbin);
                        assertEquals(1, navigator[0].requestedBin());
                        assertFalse(state.fitTime);
                    });
                } finally {
                    screen.onActivity(a -> {
                        if (navigator[0] != null) navigator[0].close();
                    });
                }
            }
        } finally {
            model.clear();
            state.onNewRecording("");
            state.sbin = previousBin;
            state.fitTime = previousFit;
            state.autoScroll = previousAuto;
            firstFile.delete();
            secondFile.delete();
        }
    }

    @Test public void staleAndCancelledChannelFramesNeverCommit() throws Exception {
        model.clear();
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        int previousBin = state.sbin;
        boolean previousFit = state.fitTime, previousAuto = state.autoScroll;
        final File file = File.createTempFile("channel-frames-", ".aswf", app.getCacheDir());
        final SpectrogramNavigator[] navigator = {null};
        final ManualAnimationView[] view = {null};
        final AtomSpectraSpectrogramData.Snapshot[] before = {null};
        final java.util.concurrent.atomic.AtomicInteger commits =
                new java.util.concurrent.atomic.AtomicInteger();
        try {
            final SpectrogramArchive source = pendingSliceArchive(file, 64, "channels");
            final AtomSpectraSpectrogramData page = rawPageForPendingSlice(64, "channels");
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                try {
                    screen.onActivity(a -> {
                        ManualAnimationView plot = new ManualAnimationView(a);
                        plot.layout(0, 0, 800, 900);
                        view[0] = plot;
                        model.replace(page, source, 0);
                        state.onNewRecording(source.id);
                        state.fitTime = false;
                        state.autoScroll = false;
                        state.sbin = 1;
                        state.selectRegion(false);
                        AtomSpectraSpectrogramData.Snapshot snapshot = model.takeSnapshot();
                        before[0] = snapshot;
                        state.project(snapshot);
                        plot.renderSpectrogram(snapshot, state, false);
                        navigator[0] = new SpectrogramNavigator(a, plot, () ->
                                plot.renderSpectrogram(model.takeSnapshot(), state, false));
                        navigator[0].bind(snapshot);
                        assertTrue(navigator[0].prepareChannels(2, false, 0, () -> commits.addAndGet(10)));
                    });
                    Runnable stale = view[0].frames.poll(10, TimeUnit.SECONDS);
                    assertNotNull("channel worker did not queue a frame", stale);
                    screen.onActivity(a -> {
                        state.sbin = 2;
                        stale.run();
                    });
                    assertEquals("A frame for an obsolete time bin must not commit", 0, commits.get());
                    screen.onActivity(a -> {
                        assertSame(before[0], view[0].getSnapshot());
                        assertTrue(navigator[0].prepareChannels(2, false, 0, () -> commits.addAndGet(1)));
                    });
                    Runnable current = view[0].frames.poll(10, TimeUnit.SECONDS);
                    assertNotNull("current channel frame was not queued", current);
                    screen.onActivity(a -> current.run());
                    assertEquals("The matching channel frame must commit once", 1, commits.get());
                    screen.onActivity(a -> {
                        assertSame(before[0], view[0].getSnapshot());
                        assertTrue(navigator[0].prepareChannels(4, false, 0, () -> commits.addAndGet(100)));
                    });
                    Runnable cancelled = view[0].frames.poll(10, TimeUnit.SECONDS);
                    assertNotNull("cancelled channel frame was not queued", cancelled);
                    screen.onActivity(a -> {
                        navigator[0].cancelChannels();
                        cancelled.run();
                    });
                    assertEquals("A cancelled channel frame must not commit", 1, commits.get());
                    screen.onActivity(a -> assertSame(before[0], view[0].getSnapshot()));
                } finally {
                    screen.onActivity(a -> {
                        if (navigator[0] != null) navigator[0].close();
                    });
                }
            }
        } finally {
            model.clear();
            state.onNewRecording("");
            state.sbin = previousBin;
            state.fitTime = previousFit;
            state.autoScroll = previousAuto;
            file.delete();
        }
    }

    @Test public void delayedTimelineResultCannotRestoreAReleasedArchive() throws Exception {
        File source = new File(app.getCacheDir(), "delayed-trace-" + System.nanoTime() + ".aswf");
        SpectrogramArchive archive = new SpectrogramArchive();
        SpectrogramPositionView[] views = new SpectrogramPositionView[1];
        Bitmap[] empty = new Bitmap[1];
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(source.getPath(), 3)) {
                writer.write(new long[]{10, 0, 0}, 1000000);
                writer.write(new long[]{0, 0, 0}, 0);
                writer.write(new long[]{1, 0, 0}, 1000000);
                writer.complete();
            }
            archive.append(new SpectrogramArchive.Part(source, 8, new CancellationToken()));
            try (ActivityScenario<AtomSpectraSpectrogram> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> {
                    // A detached view queues post() until attachment. Finish the real read first.
                    views[0] = new SpectrogramPositionView(a, null);
                    views[0].layout(0, 0, 400, 160);
                    views[0].setRange(0, 1, 3);
                    empty[0] = positionBitmap(views[0]);
                    views[0].bind(archive);
                });
                SpectrogramOverview.worker.submit(() -> {}).get(10, java.util.concurrent.TimeUnit.SECONDS);
                java.util.concurrent.CountDownLatch drained = new java.util.concurrent.CountDownLatch(1);
                screen.onActivity(a -> {
                    views[0].bind(null);
                    views[0].post(drained::countDown);
                    android.view.ViewGroup root = a.findViewById(android.R.id.content);
                    root.addView(views[0], new android.view.ViewGroup.LayoutParams(400, 160));
                });
                assertTrue(drained.await(5, java.util.concurrent.TimeUnit.SECONDS));
                screen.onActivity(a -> {
                    try {
                        for (String name : new String[]{"source", "pending"}) {
                            java.lang.reflect.Field field = SpectrogramPositionView.class.getDeclaredField(name);
                            field.setAccessible(true);
                            assertNull("Stale result restored " + name, field.get(views[0]));
                        }
                    } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
                    Bitmap afterRelease = positionBitmap(views[0]);
                    try { assertTrue("An obsolete trace reappeared", empty[0].sameAs(afterRelease)); }
                    finally { afterRelease.recycle(); }
                    views[0].bind(archive);
                });
                Bitmap current = awaitPositionThumbnail(views[0], empty[0]);
                current.recycle();
                screen.onActivity(a -> closePositionTimeline(views[0]));
            }
        } finally {
            archive.lifetime.cancel();
            if (empty[0] != null) empty[0].recycle();
            assertTrue(source.delete() || !source.exists());
        }
    }

    @Test public void timelineIgnoresReversedSelectionAndDragWithoutSeekListener() {
        instrumentation.runOnMainSync(() -> {
            SpectrogramPositionView view = positionTimeline(20, 39, 100);
            Bitmap before = positionBitmap(view);
            try {
                view.selections(30, 29, 90, 89);
                assertTrue(touch(view, MotionEvent.ACTION_DOWN, 60, 80));
                assertTrue(touch(view, MotionEvent.ACTION_OUTSIDE, 100, 80));
                assertTrue(touch(view, MotionEvent.ACTION_UP, 220, 80));
                Bitmap after = positionBitmap(view);
                try { assertTrue(before.sameAs(after)); }
                finally { after.recycle(); }
                java.util.List<Long> seeks = new java.util.ArrayList<>();
                view.onSeek(seeks::add);
                assertTrue(touch(view, MotionEvent.ACTION_DOWN, 60, 80));
                assertTrue(touch(view, MotionEvent.ACTION_UP, 220, 80));
                assertEquals(java.util.Collections.singletonList(60L), seeks);
                // Drawing a collapsed view must not allocate a bitmap with a zero dimension.
                Canvas canvas = new Canvas();
                view.layout(0, 0, 0, 160);
                view.draw(canvas);
                view.layout(0, 0, 400, 1);
                view.draw(canvas);
                view.layout(0, 0, 400, 160);
                view.selections(30, 31, 90, 91);
                Bitmap restored = positionBitmap(view);
                try { assertFalse(before.sameAs(restored)); }
                finally { restored.recycle(); }
            } finally {
                before.recycle();
                view.close();
            }
        });
    }

    @Test public void positionTimelineRetriesLiveSourceAndResetsItBeforeNextBinding() throws Exception {
        final File first = new File(app.getCacheDir(), "position-live-first-" + System.nanoTime() + ".aswf");
        final File second = new File(app.getCacheDir(), "position-live-second-" + System.nanoTime() + ".aswf");
        final File third = new File(app.getCacheDir(), "position-live-third-" + System.nanoTime() + ".aswf");
        final SpectrogramPositionView[] views = new SpectrogramPositionView[1];
        final java.util.ArrayList<Bitmap> bitmaps = new java.util.ArrayList<>();
        final CancellationToken token = new CancellationToken();
        final SpectrogramArchive live = new SpectrogramArchive();
        final SpectrogramArchive replacement = new SpectrogramArchive();
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(first.getPath(), 3)) {
                for (int i = 0; i < 48; i++) writer.write(new long[]{i % 5 + 1, 1, 0}, 1000000);
                writer.complete();
            }
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(second.getPath(), 3)) {
                for (int i = 0; i < 32; i++) writer.write(new long[]{i % 7 + 2, 1, 0}, 1000000);
                writer.complete();
            }
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(third.getPath(), 3)) {
                for (int i = 0; i < 24; i++) writer.write(new long[]{i % 4 + 3, 1, 0}, 1000000);
                writer.complete();
            }
            live.live = true;
            live.append(new SpectrogramArchive.Part(first, 8, token));
            SpectrogramArchive.Part continuation = new SpectrogramArchive.Part(second, 8, token);
            SpectrogramArchive.Part tail = new SpectrogramArchive.Part(third, 8, token);
            replacement.append(new SpectrogramArchive.Part(third, 8, token));
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                final Bitmap[] firstPlaceholder = new Bitmap[1];
                screen.onActivity(a -> {
                    views[0] = attachPositionTimeline(a, 400, 160, 0, 19, (int) live.total);
                    firstPlaceholder[0] = positionBitmap(views[0]);
                    views[0].bind(live);
                });
                bitmaps.add(firstPlaceholder[0]);
                final Bitmap firstTrace = awaitPositionThumbnail(views[0], firstPlaceholder[0]);
                bitmaps.add(firstTrace);

                final Bitmap[] waiting = new Bitmap[1];
                instrumentation.runOnMainSync(() -> {
                    live.append(continuation);
                    views[0].bind(live);
                    waiting[0] = positionBitmap(views[0]);
                });
                bitmaps.add(waiting[0]);
                assertTrue("A scheduled live retry must keep the current overview", firstTrace.sameAs(waiting[0]));
                final Bitmap expanded = awaitPositionThumbnail(views[0], waiting[0]);
                bitmaps.add(expanded);

                final Bitmap[] reset = new Bitmap[1];
                instrumentation.runOnMainSync(() -> {
                    live.append(tail);
                    views[0].bind(live);
                    views[0].bind(null);
                    reset[0] = positionBitmap(views[0]);
                });
                bitmaps.add(reset[0]);
                assertTrue("Resetting the source must restore the empty overview including its overlay",
                        firstPlaceholder[0].sameAs(reset[0]));

                final Bitmap[] switchedPlaceholder = new Bitmap[1];
                instrumentation.runOnMainSync(() -> {
                    views[0].setRange(0, 23, (int) replacement.total);
                    views[0].bind(replacement);
                    switchedPlaceholder[0] = positionBitmap(views[0]);
                });
                bitmaps.add(switchedPlaceholder[0]);
                final Bitmap switched = awaitPositionThumbnail(views[0], switchedPlaceholder[0]);
                bitmaps.add(switched);
                // Compare the trace inside the band, clear of the white lower border.
                int base = (int) (160 - 23 * app.getResources().getDisplayMetrics().density);
                int changed = 0;
                for (int x = 20; x < 380; x++) {
                    for (int y = 16; y < base - 6; y++) {
                        if (switched.getPixel(x, y) != switchedPlaceholder[0].getPixel(x, y)) {
                            changed++;
                            break;
                        }
                    }
                }
                assertTrue("The replacement trace must span the overview", changed > 180);
            }
        } finally {
            instrumentation.runOnMainSync(() -> {
                if (views[0] != null) closePositionTimeline(views[0]);
            });
            for (Bitmap bitmap : bitmaps) {
                if (bitmap != null && !bitmap.isRecycled()) bitmap.recycle();
            }
            live.lifetime.cancel();
            replacement.lifetime.cancel();
            first.delete();
            second.delete();
            third.delete();
        }
    }

    @Test public void positionTimelineSkipsEmptyPartsAndRefreshesAppendedArchive() throws Exception {
        final File first = new File(app.getCacheDir(), "position-parts-first-" + System.nanoTime() + ".aswf");
        final File empty = new File(app.getCacheDir(), "position-parts-empty-" + System.nanoTime() + ".aswf");
        final File appended = new File(app.getCacheDir(), "position-parts-appended-" + System.nanoTime() + ".aswf");
        final SpectrogramArchive archive = new SpectrogramArchive();
        final CancellationToken token = new CancellationToken();
        final SpectrogramPositionView[] views = new SpectrogramPositionView[2];
        final java.util.ArrayList<Bitmap> bitmaps = new java.util.ArrayList<>();
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(first.getPath(), 3)) {
                for (int i = 0; i < 24; i++) writer.write(new long[]{i % 5 + 1, 1, 0}, 1000000);
                writer.complete();
            }
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(empty.getPath(), 3)) {
                writer.complete();
            }
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(appended.getPath(), 3)) {
                for (int i = 0; i < 40; i++) writer.write(new long[]{i % 7 + 2, 1, 0}, 1000000);
                writer.complete();
            }
            archive.append(new SpectrogramArchive.Part(first, 8, token));
            SpectrogramArchive.Part emptyPart = new SpectrogramArchive.Part(empty, 8, token);
            archive.append(emptyPart);
            assertEquals("The empty part must come from a real zero-row ASWF file", 0, emptyPart.count);
            assertEquals(24, archive.total);
            final SpectrogramArchive.Part appendedPart = new SpectrogramArchive.Part(appended, 8, token);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                final Bitmap[] placeholder = new Bitmap[1];
                screen.onActivity(a -> {
                    views[0] = attachPositionTimeline(a, 400, 160, 0, 23, 24);
                    placeholder[0] = positionBitmap(views[0]);
                    views[0].bind(archive);
                });
                bitmaps.add(placeholder[0]);
                Bitmap initial = awaitPositionThumbnail(views[0], placeholder[0]);
                bitmaps.add(initial);

                instrumentation.runOnMainSync(() -> {
                    archive.append(appendedPart);
                    views[0].bind(archive);
                });
                // The stored overview must be rebuilt for the grown non-live archive.
                Bitmap refreshed = awaitPositionThumbnail(views[0], initial);
                bitmaps.add(refreshed);

                final Bitmap[] expectedPlaceholder = new Bitmap[1];
                screen.onActivity(a -> {
                    views[1] = attachPositionTimeline(a, 400, 160, 0, 23, 24);
                    expectedPlaceholder[0] = positionBitmap(views[1]);
                    views[1].bind(archive);
                });
                bitmaps.add(expectedPlaceholder[0]);
                Bitmap expected = awaitPositionThumbnail(views[1], expectedPlaceholder[0]);
                bitmaps.add(expected);
                assertTrue("The appended rows and the skipped empty part must match a fresh timeline",
                        refreshed.sameAs(expected));
            }
        } finally {
            instrumentation.runOnMainSync(() -> {
                for (SpectrogramPositionView view : views) closePositionTimeline(view);
            });
            for (Bitmap bitmap : bitmaps) {
                if (bitmap != null && !bitmap.isRecycled()) bitmap.recycle();
            }
            archive.lifetime.cancel();
            assertTrue("first archive file was not deleted", first.delete() || !first.exists());
            assertTrue("empty archive file was not deleted", empty.delete() || !empty.exists());
            assertTrue("appended archive file was not deleted", appended.delete() || !appended.exists());
        }
    }

    @Test public void delayedLiveRetrySkipsNullSourceAndPendingLoad() throws Exception {
        final File detachedFile = new File(app.getCacheDir(), "position-retry-detached-" + System.nanoTime() + ".aswf");
        final File detachedTail = new File(app.getCacheDir(), "position-retry-detached-tail-" + System.nanoTime() + ".aswf");
        final File pendingFirst = new File(app.getCacheDir(), "position-retry-pending-first-" + System.nanoTime() + ".aswf");
        final File pendingSecond = new File(app.getCacheDir(), "position-retry-pending-second-" + System.nanoTime() + ".aswf");
        final File pendingThird = new File(app.getCacheDir(), "position-retry-pending-third-" + System.nanoTime() + ".aswf");
        final CancellationToken token = new CancellationToken();
        final SpectrogramArchive detachedArchive = new SpectrogramArchive();
        final SpectrogramArchive pendingArchive = new SpectrogramArchive();
        final SpectrogramPositionView[] views = new SpectrogramPositionView[2];
        final java.util.ArrayList<Bitmap> bitmaps = new java.util.ArrayList<>();
        final CountDownLatch releaseWorker = new CountDownLatch(1);
        boolean workerBlocked = false;
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(detachedFile.getPath(), 3)) {
                for (int i = 0; i < 20; i++) writer.write(new long[]{i % 5 + 1, 1, 0}, 1000000);
                writer.complete();
            }
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(detachedTail.getPath(), 3)) {
                for (int i = 0; i < 12; i++) writer.write(new long[]{i % 7 + 2, 1, 0}, 1000000);
                writer.complete();
            }
            detachedArchive.live = true;
            detachedArchive.append(new SpectrogramArchive.Part(detachedFile, 8, token));
            final SpectrogramArchive.Part detachedTailPart =
                    new SpectrogramArchive.Part(detachedTail, 8, token);

            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(pendingFirst.getPath(), 3)) {
                for (int i = 0; i < 24; i++) writer.write(new long[]{i % 5 + 1, 1, 0}, 1000000);
                writer.complete();
            }
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(pendingSecond.getPath(), 3)) {
                for (int i = 0; i < 32; i++) writer.write(new long[]{i % 7 + 2, 1, 0}, 1000000);
                writer.complete();
            }
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(pendingThird.getPath(), 3)) {
                for (int i = 0; i < 40; i++) writer.write(new long[]{i % 4 + 3, 1, 0}, 1000000);
                writer.complete();
            }
            pendingArchive.live = true;
            pendingArchive.append(new SpectrogramArchive.Part(pendingFirst, 8, token));
            final SpectrogramArchive.Part pendingSecondPart =
                    new SpectrogramArchive.Part(pendingSecond, 8, token);
            final SpectrogramArchive.Part pendingThirdPart =
                    new SpectrogramArchive.Part(pendingThird, 8, token);

            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                final Bitmap[] detachedPlaceholder = new Bitmap[1];
                screen.onActivity(a -> {
                    views[0] = attachPositionTimeline(a, 400, 160, 0, 19, 20);
                    detachedPlaceholder[0] = positionBitmap(views[0]);
                    views[0].bind(detachedArchive);
                });
                bitmaps.add(detachedPlaceholder[0]);
                Bitmap detachedTrace = awaitPositionThumbnail(views[0], detachedPlaceholder[0]);
                bitmaps.add(detachedTrace);

                final java.util.concurrent.atomic.AtomicInteger delayedProbes =
                        new java.util.concurrent.atomic.AtomicInteger();
                final CountDownLatch probeFinished = new CountDownLatch(1);
                instrumentation.runOnMainSync(() -> {
                    detachedArchive.append(detachedTailPart);
                    views[0].bind(detachedArchive);
                    views[0].postDelayed(() -> {
                        delayedProbes.incrementAndGet();
                        probeFinished.countDown();
                    }, 1900);
                    // Detach before closing: the retry already posted to the window handler remains due.
                    android.view.ViewParent parent = views[0].getParent();
                    if (parent instanceof android.view.ViewGroup) ((android.view.ViewGroup) parent).removeView(views[0]);
                    views[0].bind(null);
                });
                assertTrue("Delayed callback after detach did not run", probeFinished.await(10, TimeUnit.SECONDS));
                assertEquals(1, delayedProbes.get());
                Bitmap afterClose = positionBitmap(views[0]);
                bitmaps.add(afterClose);
                assertTrue("A closed timeline must stay empty", detachedPlaceholder[0].sameAs(afterClose));

                final Bitmap[] pendingPlaceholder = new Bitmap[1];
                screen.onActivity(a -> {
                    views[1] = attachPositionTimeline(a, 400, 160, 0, 23, 24);
                    pendingPlaceholder[0] = positionBitmap(views[1]);
                    views[1].bind(pendingArchive);
                });
                bitmaps.add(pendingPlaceholder[0]);
                Bitmap pendingInitial = awaitPositionThumbnail(views[1], pendingPlaceholder[0]);
                bitmaps.add(pendingInitial);

                final CountDownLatch workerEntered = new CountDownLatch(1);
                SpectrogramOverview.worker.execute(() -> {
                    workerEntered.countDown();
                    try { releaseWorker.await(15, TimeUnit.SECONDS); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                });
                workerBlocked = true;
                assertTrue("Overview worker did not block", workerEntered.await(10, TimeUnit.SECONDS));

                final java.lang.reflect.Field pendingField =
                        SpectrogramPositionView.class.getDeclaredField("pending");
                pendingField.setAccessible(true);
                final Object[] pending = new Object[1];
                final CountDownLatch retryPassed = new CountDownLatch(1);
                instrumentation.runOnMainSync(() -> {
                    pendingArchive.append(pendingSecondPart);
                    views[1].bind(pendingArchive);
                    pendingArchive.append(pendingThirdPart);
                    pendingArchive.live = false;
                    views[1].bind(pendingArchive);
                    try { pending[0] = pendingField.get(views[1]); }
                    catch (IllegalAccessException e) { throw new AssertionError(e); }
                    views[1].postDelayed(retryPassed::countDown, 1900);
                });
                assertTrue("Delayed live retry did not run", retryPassed.await(10, TimeUnit.SECONDS));
                instrumentation.runOnMainSync(() -> {
                    try {
                        assertSame("retryLive must not replace a pending load",
                                pending[0], pendingField.get(views[1]));
                    } catch (IllegalAccessException e) { throw new AssertionError(e); }
                });
                releaseWorker.countDown();
                Bitmap pendingRefreshed = awaitPositionThumbnail(views[1], pendingInitial);
                bitmaps.add(pendingRefreshed);
            }
        } finally {
            releaseWorker.countDown();
            if (workerBlocked) {
                SpectrogramOverview.worker.submit(() -> {}).get(10, TimeUnit.SECONDS);
            }
            instrumentation.runOnMainSync(() -> {
                for (SpectrogramPositionView view : views) closePositionTimeline(view);
            });
            for (Bitmap bitmap : bitmaps) {
                if (bitmap != null && !bitmap.isRecycled()) bitmap.recycle();
            }
            detachedArchive.lifetime.cancel();
            pendingArchive.lifetime.cancel();
            assertTrue("detached archive file was not deleted", detachedFile.delete() || !detachedFile.exists());
            assertTrue("detached tail file was not deleted", detachedTail.delete() || !detachedTail.exists());
            assertTrue("pending first file was not deleted", pendingFirst.delete() || !pendingFirst.exists());
            assertTrue("pending second file was not deleted", pendingSecond.delete() || !pendingSecond.exists());
            assertTrue("pending third file was not deleted", pendingThird.delete() || !pendingThird.exists());
        }
    }

    @Test public void pausedPendingOverviewResumesFitAndReusesItForFullInterval() throws Exception {
        model.clear();
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String key = Constants.CONFIG.CONF_SPG_SBIN;
        boolean hadBin = prefs.contains(key);
        int original = prefs.getInt(key, 1);
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        int previousBin = state.sbin;
        boolean previousFit = state.fitTime, previousAuto = state.autoScroll;
        final File file = new File(app.getCacheDir(), "paused-overview-" + System.nanoTime() + ".aswf");
        final SpectrogramArchive source = new SpectrogramArchive();
        final SpectrogramNavigator[] navigator = {null};
        final java.util.concurrent.atomic.AtomicInteger refreshes =
                new java.util.concurrent.atomic.AtomicInteger();
        final int rows = 512;
        try {
            replaceLevelsFile(file, rows, 4, 1700000000000L);
            CancellationToken token = new CancellationToken();
            source.append(new SpectrogramArchive.Part(file, 8, token));
            final AtomSpectraSpectrogramData data = source.window(0, rows, token, ignored -> {});
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                try {
                    screen.onActivity(a -> {
                        AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                        plot.layout(0, 0, 720, 600);
                        model.replace(data, source, 0);
                        state.onNewRecording(source.id);
                        state.fitTime = true;
                        state.autoScroll = false;
                        state.sbin = 1;
                        state.selectRegion(false);
                        final AtomSpectraSpectrogramData.Snapshot page = model.takeSnapshot();
                        assertEquals(rows, page.rowCount());
                        state.project(page);
                        plot.renderSpectrogram(page, state, false);
                        navigator[0] = new SpectrogramNavigator(a, plot, () -> {
                            refreshes.incrementAndGet();
                            plot.renderSpectrogram(model.takeSnapshot(), state, false);
                        });
                        navigator[0].bind(page);
                        navigator[0].pause();
                        navigator[0].bind(page);
                        assertEquals("Rebinding after pause must wait for layout before fitting", 0, refreshes.get());
                        plot.getViewTreeObserver().dispatchOnPreDraw();
                        assertEquals("The resumed fit must reuse the complete raw window", 1, refreshes.get());
                        assertTrue(state.fitTime);
                        assertEquals(0, navigator[0].visibleFirst());
                        assertEquals(rows - 1, navigator[0].visibleLast());
                        assertSame(page, plot.getSnapshot());

                        navigator[0].showInterval(0, rows - 1);
                        assertEquals("A repeated full interval should reuse the fitted window", 2, refreshes.get());
                        assertTrue(state.fitTime);
                        assertSame(page, plot.getSnapshot());
                    });
                } finally {
                    screen.onActivity(a -> {
                        if (navigator[0] != null) navigator[0].close();
                    });
                }
            }
        } finally {
            model.clear();
            state.onNewRecording("");
            state.sbin = previousBin;
            state.fitTime = previousFit;
            state.autoScroll = previousAuto;
            if (hadBin) prefs.edit().putInt(key, original).commit();
            else prefs.edit().remove(key).commit();
            source.clearLevels();
            source.lifetime.cancel();
            file.delete();
        }
    }

    @Test public void prefetchDropsCancelledAndReplacedFramesBeforeReusingTheCurrentPage() throws Exception {
        checkPrefetch(3, 1700000000000L);
    }

    @Test public void prefetchRejectsChangedTimestampEvenWhenFileLengthMatches() throws Exception {
        checkPrefetch(2, 1700000060000L);
    }

    @Test public void prefetchRejectsChangedLengthEvenWhenTimestampMatches() throws Exception {
        checkPrefetch(1000000, 1700000000000L);
    }

    private void checkPrefetch(long value, long stamp) throws Exception {
        File file = new File(app.getCacheDir(), "prefetch-" + System.nanoTime() + ".aswf");
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String key = Constants.CONFIG.CONF_SPG_SBIN;
        boolean hadBin = prefs.contains(key), fit = state.fitTime, auto = state.autoScroll, range = state.autoRange;
        int originalBin = state.sbin, savedBin = prefs.getInt(key, 1);
        java.lang.reflect.Field navigator = AtomSpectraSpectrogram.class.getDeclaredField("navigator");
        java.lang.reflect.Field worker = SpectrogramNavigator.class.getDeclaredField("worker");
        java.lang.reflect.Field job = SpectrogramNavigator.class.getDeclaredField("warmAtRest");
        java.lang.reflect.Field cache = SpectrogramNavigator.class.getDeclaredField("readyZoom");
        for (java.lang.reflect.Field field : new java.lang.reflect.Field[]{navigator, worker, job, cache})
            field.setAccessible(true);
        model.clear();
        SpectrogramMemory.reset();
        try {
            replaceLevelsFile(file, 1600, 3, 1700000000000L);
            CancellationToken token = new CancellationToken();
            SpectrogramArchive source = new SpectrogramArchive();
            source.append(new SpectrogramArchive.Part(file, 8, token));
            model.replace(source.window(200, 1000, token, ignored -> {}), source, 200);
            state.onNewRecording(source.id);
            state.fitTime = state.autoScroll = state.autoRange = false;
            state.setSbin(1, prefs);
            AtomSpectraSpectrogramData refreshed = source.window(200, 1000, token, ignored -> {});
            java.util.concurrent.atomic.AtomicReference<java.util.List<AtomSpectraSpectrogramData.SegmentData>>
                    prepared = new java.util.concurrent.atomic.AtomicReference<>();
            long[] focus = new long[1];
            try (ActivityScenario<AtomSpectraSpectrogram> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                instrumentation.waitForIdleSync();
                org.junit.Assume.assumeTrue("Prefetch requires the normal memory profile",
                        SpectrogramMemory.profile() == 0);
                for (int pass = value == 3 ? 0 : 2; pass < 3; pass++) {
                    int attempt = pass;
                    screen.onActivity(a -> {
                        AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                        try {
                            SpectrogramNavigator nav = (SpectrogramNavigator) navigator.get(a);
                            assertSame(source, plot.getSnapshot().source);
                            assertEquals(200, plot.getSnapshot().firstRow());
                            nav.releaseCache();
                            // Drain the single reader before the main thread handles its queued result.
                            ((Runnable) job.get(nav)).run();
                            CountDownLatch ready = new CountDownLatch(1);
                            ((SpectrogramWindowLoader) worker.get(nav)).execute(ready::countDown);
                            assertTrue("Background page did not finish", ready.await(3, TimeUnit.SECONDS));
                            if (attempt == 0) nav.releaseCache();
                            if (attempt == 1) {
                                assertTrue(model.moveWindow(refreshed, source, 200));
                                AtomSpectraSpectrogramData.Snapshot page = model.takeSnapshot();
                                assertNotSame(plot.getSnapshot(), page);
                                plot.renderSpectrogram(page, state, false);
                            }
                        } catch (Exception e) { throw new AssertionError(e); }
                    });
                    if (value != 3) {
                        long length = file.length();
                        replaceLevelsFile(file, 1600, value, stamp);
                        if (stamp == 1700000000000L) assertNotEquals(length, file.length());
                        else assertEquals(length, file.length());
                    }
                    screen.onActivity(a -> {
                        try {
                            SpectrogramNavigator nav = (SpectrogramNavigator) navigator.get(a);
                            AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                            assertEquals(200, plot.getSnapshot().firstRow());
                            if (attempt < 2) assertNull(cache.get(nav));
                            if (attempt == 2) {
                                Object buffer = cache.get(nav);
                                assertNotNull("No speculative page was prepared", buffer);
                                java.lang.reflect.Field field = buffer.getClass().getDeclaredField("page");
                                field.setAccessible(true);
                                AtomSpectraSpectrogramData loaded = (AtomSpectraSpectrogramData) field.get(buffer);
                                // takeSnapshot() would consume the prepared frame before publication.
                                java.lang.reflect.Field frame =
                                        AtomSpectraSpectrogramData.class.getDeclaredField("prepared");
                                frame.setAccessible(true);
                                AtomSpectraSpectrogramData.Snapshot snapshot =
                                        (AtomSpectraSpectrogramData.Snapshot) frame.get(loaded);
                                assertNotNull(snapshot);
                                prepared.set(snapshot.getSegments());
                                focus[0] = plot.getSnapshot().globalRow(plot.captureViewportCenterAnchor());
                                assertTrue(nav.changeBin(2, -1, null));
                            }
                        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
                    });
                }
                long deadline = SystemClock.elapsedRealtime() + 10000;
                while (model.takeSnapshot().stride() != 2 && SystemClock.elapsedRealtime() < deadline)
                    SystemClock.sleep(20);
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    AtomSpectraSpectrogramData.Snapshot page = plot.getSnapshot();
                    assertSame(source, page.source);
                    assertEquals(2, page.stride());
                    assertNotNull(page.atRow(focus[0]));
                    if (value == 3) assertSame(prepared.get(), page.getSegments());
                    else assertNotSame(prepared.get(), page.getSegments());
                    AtomSpectraSpectrogramData.SegmentData segment = page.getSegments().get(0);
                    assertEquals(2, segment.getDurations().get(0), 0);
                    assertEquals(value, segment.getSpectrogram().get(0)[0], 0);
                    assertEquals(value, segment.getSpectrogram().get(segment.getDurations().size() - 1)[0], 0);
                    assertTrue(plot.probeY(focus[0]) >= 0);
                });
            }
        } finally {
            model.clear();
            state.onNewRecording("");
            state.sbin = originalBin;
            state.fitTime = fit;
            state.autoScroll = auto;
            state.autoRange = range;
            if (hadBin) prefs.edit().putInt(key, savedBin).apply();
            else prefs.edit().remove(key).apply();
            assertTrue(file.delete() || !file.exists());
        }
    }

    @Test public void reversePanWhilePageLoadPendingClearsForwardOverflow() throws Exception {
        resizeDuringPan(true, false);
    }

    @Test public void collapsedPlotWaitsAndKeepsSubRowPanAcrossTwoWidthChanges() throws Exception {
        resizeDuringPan(false, false);
    }

    @Test public void liveHistoryKeepsSubRowPanAcrossTwoWidthChanges() throws Exception {
        resizeDuringPan(false, false, false, true);
    }

    @Test public void delayedPanCannotReplaceALongerWindowWithAnUnresolvableOldAnchor() throws Exception {
        checkDelayedNavigation(false);
    }

    @Test public void detachedNavigatorCannotPublishAfterHostRecreation() throws Exception {
        checkDelayedNavigation(true);
    }

    private void checkDelayedNavigation(boolean recreate) throws Exception {
        model.clear();
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        int previousBin = state.sbin;
        boolean fit = state.fitTime, auto = state.autoScroll;
        File file = new File(app.getCacheDir(), "delayed-owner-" + System.nanoTime() + ".aswf");
        SpectrogramArchive source = new SpectrogramArchive();
        SpectrogramNavigator[] nav = new SpectrogramNavigator[1];
        AtomSpectraSpectrogram[] owner = new AtomSpectraSpectrogram[1];
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch read = new java.util.concurrent.CountDownLatch(1);
        java.lang.reflect.Field worker = SpectrogramNavigator.class.getDeclaredField("worker");
        worker.setAccessible(true);
        try {
            replaceLevelsFile(file, 5000, 3, 1700000000000L);
            CancellationToken token = new CancellationToken();
            source.append(new SpectrogramArchive.Part(file, 8, token));
            AtomSpectraSpectrogramData longer = source.window(1000, 2800, token, ignored -> {});
            model.replace(source.window(1000, 900, token, ignored -> {}), source, 1000);
            state.onNewRecording(source.id);
            state.fitTime = state.autoScroll = false;
            state.sbin = 1;
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> {
                    owner[0] = a;
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    AtomSpectraSpectrogramData.Snapshot page = plot.getSnapshot();
                    assertEquals(900, page.rowCount());
                    plot.centerOn(page.atRow(1899));
                    // This controller has its own queue. The host only cancels its own navigator on rotation.
                    nav[0] = new SpectrogramNavigator(a, plot, () -> fail("unexpected load failure"));
                    nav[0].bind(page);
                    SpectrogramWindowLoader queue;
                    try { queue = (SpectrogramWindowLoader) worker.get(nav[0]); }
                    catch (IllegalAccessException e) { throw new AssertionError(e); }
                    queue.execute(() -> {
                        try { assertTrue(release.await(15, TimeUnit.SECONDS)); }
                        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                    });
                    if (recreate) nav[0].seek(4200);
                    else nav[0].pan(plot.linePixels(), plot.linePixels());
                    assertNotNull(pendingPage(nav[0]));
                    queue.execute(read::countDown);
                    if (!recreate) {
                        assertTrue(model.moveWindow(longer, source, 1000));
                        AtomSpectraSpectrogramData.Snapshot next = model.takeSnapshot();
                        nav[0].bind(next);
                        state.project(next);
                        plot.renderSpectrogram(next, state, false);
                        plot.centerOn(next.atRow(3100));
                        assertEquals(-1, page.globalRow(plot.captureViewportCenterAnchor()));
                        assertTrue(next.globalRow(plot.captureViewportCenterAnchor()) >= 3000);
                    }
                });
                if (recreate) {
                    screen.recreate();
                    assertTrue(owner[0].isDestroyed());
                    assertFalse(owner[0].isFinishing());
                }
                AtomSpectraSpectrogramData.Snapshot current = model.takeSnapshot();
                release.countDown();
                assertTrue(read.await(10, TimeUnit.SECONDS));
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    assertNull(pendingPage(nav[0]));
                    assertSame(source, model.archive());
                    assertSame(current, model.takeSnapshot());
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertSame(current, plot.getSnapshot());
                    assertEquals(1000, current.firstRow());
                    assertEquals(recreate ? 900 : 2800, current.rowCount());
                    if (!recreate) assertTrue(current.globalRow(plot.captureViewportCenterAnchor()) >= 3000);
                });
            }
        } finally {
            release.countDown();
            if (nav[0] != null) instrumentation.runOnMainSync(nav[0]::close);
            model.clear();
            state.onNewRecording("");
            state.sbin = previousBin;
            state.fitTime = fit;
            state.autoScroll = auto;
            source.clearLevels();
            if (file.exists()) assertTrue(file.delete());
        }
    }

    @Test public void cancelledPanCannotPublishAfterCollapsedPlotReopens() throws Exception {
        resizeDuringPan(false, true);
    }

    private static CancellationToken pendingPage(SpectrogramNavigator navigator) {
        try {
            java.lang.reflect.Field field = SpectrogramNavigator.class.getDeclaredField("pending");
            field.setAccessible(true);
            return (CancellationToken) field.get(navigator);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    @Test public void cancellationInSameLayoutPassPreventsStalePanPublication() throws Exception {
        resizeDuringPan(false, true, true);
    }

    private void resizeDuringPan(boolean reverse, boolean cancel) throws Exception {
        resizeDuringPan(reverse, cancel, false);
    }

    private void resizeDuringPan(boolean reverse, boolean cancel, boolean cancelOnLayout) throws Exception {
        resizeDuringPan(reverse, cancel, cancelOnLayout, false);
    }

    private void resizeDuringPan(boolean reverse, boolean cancel, boolean cancelOnLayout, boolean live) throws Exception {
        model.clear();
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        int previousBin = state.sbin;
        boolean previousFit = state.fitTime, previousAuto = state.autoScroll;
        final File file = new File(app.getCacheDir(), "reverse-pan-" + System.nanoTime() + ".aswf");
        final SpectrogramArchive source = new SpectrogramArchive();
        long[] expectedPixels = new long[1];
        int[] height = new int[1];
        SpectrogramNavigator[] nav = new SpectrogramNavigator[1];
        java.lang.reflect.Field navigator = AtomSpectraSpectrogram.class.getDeclaredField("navigator");
        navigator.setAccessible(true);
        java.lang.reflect.Field worker = SpectrogramNavigator.class.getDeclaredField("worker");
        worker.setAccessible(true);
        try {
            replaceLevelsFile(file, 4000, 2, 1700000000000L);
            CancellationToken token = new CancellationToken();
            source.live = live;
            source.append(new SpectrogramArchive.Part(file, 8, token));
            model.replace(source.window(1000, 1000, token, ignored -> {}), source, 1000);
            state.onNewRecording(source.id);
            state.fitTime = false;
            state.autoScroll = false;
            state.sbin = 1;
            state.selectRegion(false);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    AtomSpectraSpectrogramData.Snapshot page = plot.getSnapshot();
                    assertSame(source, page.source);
                    assertEquals(1000, page.firstRow());
                    plot.centerOn(page.atRow(page.firstRow() + page.rowCount() - 1));
                    long original = page.globalRow(plot.captureViewportCenterAnchor());
                    int pitch = plot.linePixels();
                    int pixels = pitch * 40 + (!reverse && pitch > 1 ? 1 : 0);
                    expectedPixels[0] = original * pitch + plot.centerRemainder() + pixels;
                    float x = plot.getWidth() * .6f, y = plot.getHeight() * .5f;
                    assertTrue(touch(plot, MotionEvent.ACTION_DOWN, x, y));
                    assertTrue(touch(plot, MotionEvent.ACTION_MOVE, x, y - pixels));
                    if (reverse) assertTrue(touch(plot, MotionEvent.ACTION_MOVE, x, y + pixels));
                    assertTrue(touch(plot, MotionEvent.ACTION_UP, x, reverse ? y + pixels : y - pixels));
                    if (reverse) {
                        long reversed = page.globalRow(plot.captureViewportCenterAnchor());
                        assertEquals(original - 80, reversed, 1);
                        expectedPixels[0] = reversed * pitch + plot.centerRemainder();
                    }
                    try { nav[0] = (SpectrogramNavigator) navigator.get(a); }
                    catch (IllegalAccessException e) { throw new AssertionError(e); }
                    assertNotNull(pendingPage(nav[0]));
                    // The pending page was prepared for the previous width.
                    height[0] = plot.getHeight();
                    if (cancelOnLayout) {
                        // Android dispatches a copy of the listeners. This callback runs before
                        // the pending page's listener during the same return to usable height.
                        plot.addOnLayoutChangeListener(new android.view.View.OnLayoutChangeListener() {
                            @Override public void onLayoutChange(android.view.View v, int l, int t, int r,
                                    int b, int oldL, int oldT, int oldR, int oldB) {
                                if (b - t != height[0]) return;
                                plot.removeOnLayoutChangeListener(this);
                                nav[0].cancel();
                            }
                        });
                    }
                    plot.setVisibility(android.view.View.GONE);
                    plot.layout(plot.getLeft(), plot.getTop(), plot.getRight() - 32,
                            reverse ? plot.getBottom() : plot.getTop());
                });
                if (!reverse) {
                    SpectrogramWindowLoader loader = (SpectrogramWindowLoader) worker.get(nav[0]);
                    CountDownLatch queued = new CountDownLatch(1);
                    loader.execute(queued::countDown);
                    assertTrue(queued.await(10, TimeUnit.SECONDS));
                    screen.onActivity(a -> {
                        AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                        assertEquals(0, plot.getHeight());
                        assertEquals(1000, model.takeSnapshot().firstRow());
                        CancellationToken request = pendingPage(nav[0]);
                        assertNotNull(request);
                        if (cancel && !cancelOnLayout) {
                            nav[0].cancel();
                            assertTrue(request.isCancelled());
                        }
                        // A second unusable height must not wake the request.
                        plot.layout(0, 0, plot.getWidth(), 1);
                        if (cancelOnLayout) assertFalse(request.isCancelled());
                        plot.layout(0, 0, plot.getWidth(), height[0]);
                        if (cancelOnLayout) assertTrue(request.isCancelled());
                        plot.layout(0, 0, plot.getWidth() - 16, height[0]);
                    });
                    if (cancel) {
                        CountDownLatch idle = new CountDownLatch(1);
                        loader.execute(idle::countDown);
                        assertTrue(idle.await(10, TimeUnit.SECONDS));
                        screen.onActivity(a -> {
                            assertNull(pendingPage(nav[0]));
                            assertEquals(1000, model.takeSnapshot().firstRow());
                        });
                        return;
                    }
                }
                waitForMove(1000);
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    AtomSpectraSpectrogramData.Snapshot after = plot.getSnapshot();
                    assertSame(source, after.source);
                    assertNotEquals(1000, after.firstRow());
                    long center = after.globalRow(plot.captureViewportCenterAnchor());
                    assertEquals("Resize must preserve the final drag including sub-row pixels",
                            expectedPixels[0], center * plot.linePixels() + plot.centerRemainder());
                    assertFalse(state.fitTime);
                });
            }
        } finally {
            model.clear();
            state.onNewRecording("");
            state.sbin = previousBin;
            state.fitTime = previousFit;
            state.autoScroll = previousAuto;
            source.clearLevels();
            source.lifetime.cancel();
            file.delete();
        }
    }

    @Test public void previousAndNextButtonsStepAndRepeatWithinBufferedPage() throws Exception {
        model.clear();
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        int previousBin = state.sbin;
        boolean previousFit = state.fitTime, previousAuto = state.autoScroll;
        final File file = new File(app.getCacheDir(), "row-buttons-" + System.nanoTime() + ".aswf");
        final SpectrogramArchive source = new SpectrogramArchive();
        try {
            replaceLevelsFile(file, 1000, 2, 1700000000000L);
            CancellationToken token = new CancellationToken();
            source.append(new SpectrogramArchive.Part(file, 8, token));
            final AtomSpectraSpectrogramData first = source.window(0, 600, token, ignored -> {});
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    plot.layout(0, 0, 720, 600);
                    model.replace(first, source, 0);
                    state.onNewRecording(source.id);
                    state.fitTime = false;
                    state.autoScroll = false;
                    state.sbin = 1;
                    state.selectRegion(false);
                    final AtomSpectraSpectrogramData.Snapshot page = model.takeSnapshot();
                    state.project(page);
                    plot.renderSpectrogram(page, state, false);
                    int lines = 16;
                    int margin = plot.getHeight() - plot.spectrogramPlotHeightPx(plot.getHeight());
                    plot.layout(0, 0, 720, margin + lines * plot.linePixels());
                    plot.renderSpectrogram(page, state, false);
                    assertEquals(lines, plot.linesPerScreen());
                    plot.centerOn(page.atRow(40));
                    SpectrogramNavigator nav = new SpectrogramNavigator(a, plot, () ->
                            plot.renderSpectrogram(model.takeSnapshot(), state, false));
                    try {
                        nav.bind(page);
                        nav.viewportChanged();
                        android.view.View next = a.findViewById(R.id.spgNext);
                        android.view.View previous = a.findViewById(R.id.spgPrevious);
                        assertTrue(next.isEnabled());
                        long start = page.globalRow(plot.captureViewportCenterAnchor());
                        assertTrue(next.performClick());
                        nav.viewportChanged();
                        long forward = page.globalRow(plot.captureViewportCenterAnchor());
                        assertTrue("Next must advance the visible row", forward > start);
                        assertTrue(next.performClick());
                        nav.viewportChanged();
                        long repeated = page.globalRow(plot.captureViewportCenterAnchor());
                        assertTrue("A repeated next action must advance again", repeated > forward);
                        assertTrue(previous.isEnabled());
                        assertTrue(previous.performClick());
                        nav.viewportChanged();
                        long backward = page.globalRow(plot.captureViewportCenterAnchor());
                        assertTrue("Previous must step back by the same viewport amount", backward < repeated);
                        assertTrue("Round trip must return near the forward position", Math.abs(backward - forward) <= 2);
                        assertSame(page, plot.getSnapshot());
                        assertSame(page, model.takeSnapshot());
                    } finally {
                        nav.close();
                    }
                });
            }
        } finally {
            model.clear();
            state.onNewRecording("");
            state.sbin = previousBin;
            state.fitTime = previousFit;
            state.autoScroll = previousAuto;
            source.clearLevels();
            source.lifetime.cancel();
            file.delete();
        }
    }

    @Test public void navigationGuardsIgnoreUnboundDisconnectedAndInvalidViewports() throws Exception {
        model.clear();
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        int oldBin = state.sbin;
        boolean oldFit = state.fitTime, oldAuto = state.autoScroll;
        File file = new File(app.getCacheDir(), "nav-guards-" + System.nanoTime() + ".aswf");
        final int rows = 512;
        SpectrogramArchive source = pendingSliceArchive(file, rows, "guards");
        try {
            replaceLevelsFile(file, rows, 3, 1700000000000L);
            model.replace(rawPageForPendingSlice(rows, "guards"), source, 0);
            state.onNewRecording(source.id);
            state.fitTime = state.autoScroll = false;
            state.sbin = 1;
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    android.view.View timeline = a.findViewById(R.id.spgLocation), next = a.findViewById(R.id.spgNext), previous = a.findViewById(R.id.spgPrevious);
                    SpectrogramNavigator nav = new SpectrogramNavigator(a, plot, () -> fail("unexpected load"));
                    try {
                        assertTrue(timeline.isShown() && timeline.getWidth() > 0);
                        assertTrue(next.performClick());
                        assertTrue(previous.performClick());
                        dragPosition(timeline, .10f, .30f, false);
                        nav.viewportChanged();
                        nav.showInterval(0, rows - 1);
                        nav.fitRecording();
                        nav.detail(0);
                        nav.follow();
                        AtomSpectraSpectrogramData.Snapshot page = model.takeSnapshot();
                        nav.bind(page);
                        nav.viewportChanged();
                        nav.showInterval(1, 2);
                        assertEquals(1, state.intervalBin);
                        assertTrue(state.intervalLines > 0);
                        state.clearIntervalZoom();
                        state.resetVerticalScroll(false);
                        plot.renderSpectrogram(page, state, false);
                        android.graphics.Bitmap image = android.graphics.Bitmap.createBitmap(plot.getWidth(), plot.getHeight(), android.graphics.Bitmap.Config.ARGB_8888);
                        plot.draw(new android.graphics.Canvas(image));
                        image.recycle();
                        assertEquals(0, nav.visibleFirst());
                        assertTrue(nav.visibleLast() >= 1);
                        AtomSpectraSpectrogramData.Snapshot empty = new AtomSpectraSpectrogramData().takeSnapshot();
                        plot.renderSpectrogram(empty, state, false);
                        assertEquals(-1, nav.visibleFirst());
                        assertEquals(-1, nav.visibleLast());
                        nav.viewportChanged();
                        dragPosition(timeline, .10f, .30f, false);
                        assertTrue(next.performClick());
                        assertSame(empty, plot.getSnapshot());
                        assertSame(page, model.takeSnapshot());
                        model.clear();
                        nav.bind(model.takeSnapshot());
                        assertEquals(android.view.View.GONE, a.findViewById(R.id.spgNavigation).getVisibility());
                        nav.viewportChanged();
                        dragPosition(timeline, .10f, .30f, false);
                        assertTrue(next.performClick());
                        nav.showInterval(0, 1);
                        nav.fitRecording();
                        nav.detail(0);
                        assertSame(empty, plot.getSnapshot());
                    } finally {
                        nav.close();
                    }
                });
            }
        } finally {
            model.clear();
            state.onNewRecording("");
            state.sbin = oldBin;
            state.fitTime = oldFit;
            state.autoScroll = oldAuto;
            source.clearLevels();
            source.lifetime.cancel();
            file.delete();
        }
    }

    @Test public void collapsedPlotCannotNavigateWithBoundsFromALongerPage() throws Exception {
        model.clear();
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        int oldBin = state.sbin;
        boolean oldFit = state.fitTime, oldAuto = state.autoScroll;
        File file = File.createTempFile("nav-collapse-", ".aswf", app.getCacheDir());
        final int rows = 1024;
        SpectrogramArchive source = new SpectrogramArchive();
        try {
            replaceLevelsFile(file, rows, 5, 1700000000000L);
            CancellationToken token = new CancellationToken();
            source.append(new SpectrogramArchive.Part(file, 8, token));
            model.replace(source.window(0, 64, token, ignored -> {}), source, 0);
            AtomSpectraSpectrogramData tail = source.window(rows - 1, 1, token, ignored -> {});
            AtomSpectraSpectrogramData end = source.window(rows, 1, token, ignored -> {});
            state.onNewRecording(source.id);
            state.fitTime = state.autoScroll = false;
            state.sbin = 1;
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    android.view.View timeline = a.findViewById(R.id.spgLocation);
                    android.view.View next = a.findViewById(R.id.spgNext);
                    android.view.View previous = a.findViewById(R.id.spgPrevious);
                    SpectrogramNavigator nav = new SpectrogramNavigator(a, plot, () -> fail("unexpected load"));
                    int width = plot.getWidth(), height = plot.getHeight();
                    try {
                        AtomSpectraSpectrogramData.Snapshot first = model.takeSnapshot();
                        nav.bind(first);
                        plot.renderSpectrogram(first, state, false);
                        nav.showInterval(0, 1);
                        assertEquals(2, state.intervalLines);
                        assertFalse(state.fitTime);
                        state.clearIntervalZoom();
                        state.resetVerticalScroll(false);
                        plot.renderSpectrogram(first, state, false);
                        android.graphics.Bitmap image = android.graphics.Bitmap.createBitmap(width, height,
                                android.graphics.Bitmap.Config.ARGB_8888);
                        try { plot.draw(new android.graphics.Canvas(image)); }
                        finally { image.recycle(); }
                        assertEquals(0, nav.visibleFirst());
                        assertTrue(nav.visibleLast() > 0);
                        nav.viewportChanged();
                        assertTrue(next.isEnabled());
                        assertFalse(previous.isEnabled());

                        // A new page can arrive while a relayout temporarily collapses the plot.
                        plot.alignTop(first.atRow(63));
                        assertEquals(63, nav.visibleLast());
                        plot.layout(0, 0, width, 0);
                        nav.pan(12, 12);
                        assertNull(pendingPage(nav));
                        assertSame(first, plot.getSnapshot());
                        assertTrue(model.moveWindow(tail, source, rows - 1));
                        AtomSpectraSpectrogramData.Snapshot last = model.takeSnapshot();
                        plot.renderSpectrogram(last, state, false);
                        assertEquals(rows - 1, nav.visibleFirst());
                        assertEquals(-1, nav.visibleLast());
                        nav.pan(12, 12);
                        assertNull(pendingPage(nav));
                        assertSame(last, plot.getSnapshot());
                        nav.viewportChanged();
                        assertTrue(next.isEnabled());
                        assertFalse(previous.isEnabled());
                        assertTrue(next.performClick());
                        dragPosition(timeline, .10f, .50f, false);
                        assertSame(last, plot.getSnapshot());
                        assertSame(last, model.takeSnapshot());
                        assertNull(read(nav, "pending"));

                        assertTrue(model.moveWindow(end, source, rows));
                        AtomSpectraSpectrogramData.Snapshot empty = model.takeSnapshot();
                        assertEquals(0, empty.rowCount());
                        assertEquals(rows, empty.totalRows());
                        plot.renderSpectrogram(empty, state, false);
                        nav.openSlice(source, 1, 2);
                        assertFalse(state.fgSelected);
                        assertNull(read(nav, "pending"));
                        assertSame(empty, model.takeSnapshot());
                    } finally {
                        nav.close();
                        plot.layout(0, 0, width, height);
                    }
                });
            }
        } finally {
            model.clear();
            state.onNewRecording("");
            state.sbin = oldBin;
            state.fitTime = oldFit;
            state.autoScroll = oldAuto;
            source.clearLevels();
            source.lifetime.cancel();
            assertTrue(file.delete());
        }
    }

    @Test public void partialArchiveDetailAndPausedFitUseRealNavigation() throws Exception {
        model.clear();
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        int oldBin = state.sbin;
        boolean oldFit = state.fitTime, oldAuto = state.autoScroll;
        final int total = 4096;
        File file = new File(app.getCacheDir(), "nav-partial-" + System.nanoTime() + ".aswf");
        final SpectrogramArchive source = new SpectrogramArchive();
        final SpectrogramNavigator[] nav = {null};
        try {
            replaceLevelsFile(file, total, 5, 1700000000000L);
            CancellationToken token = new CancellationToken();
            source.append(new SpectrogramArchive.Part(file, 8, token));
            model.replace(source.window(0, 32, token, ignored -> {}), source, 0);
            state.onNewRecording(source.id);
            state.fitTime = state.autoScroll = false;
            state.sbin = 1;
            final AtomSpectraSpectrogramData.Snapshot[] first = {null};
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                try {
                    screen.onActivity(a -> {
                        AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                        nav[0] = new SpectrogramNavigator(a, plot, () -> plot.renderSpectrogram(model.takeSnapshot(), state, false));
                        first[0] = model.takeSnapshot();
                        nav[0].bind(first[0]);
                        // Hold the queue until progress and publication have been posted.
                        nav[0].fitRecording();
                        CancellationToken overview = pendingPage(nav[0]);
                        assertNotNull(overview);
                        CountDownLatch prepared = new CountDownLatch(1);
                        ((SpectrogramWindowLoader) read(nav[0], "worker")).execute(prepared::countDown);
                        try {
                            assertTrue("Overview stalled", prepared.await(3, TimeUnit.SECONDS));
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            throw new AssertionError(e);
                        }
                        assertFalse(deferSample(nav[0], MotionEvent.ACTION_DOWN, 300));
                        assertTrue(overview.isCancelled());
                        assertFalse(deferSample(nav[0], MotionEvent.ACTION_UP, 300));
                    });
                    instrumentation.waitForIdleSync();
                    screen.onActivity(a -> {
                        android.widget.TextView status = a.findViewById(R.id.spgOverviewStatus);
                        assertEquals(android.view.View.GONE, status.getVisibility());
                        assertEquals(a.getString(R.string.spg_preparing), status.getText().toString());
                        assertNull(pendingPage(nav[0]));
                        assertFalse(state.fitTime);
                        assertSame(first[0], model.takeSnapshot());
                        nav[0].detail(300);
                        nav[0].detail(4);
                    });
                    waitFor("partial detail widens the window", () -> model.takeSnapshot() != first[0] && model.takeSnapshot().atRow(4) != null && model.takeSnapshot().rowCount() > 32);
                    screen.onActivity(a -> {
                        AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                        assertSame(model.takeSnapshot(), plot.getSnapshot());
                        int width = plot.getWidth(), height = plot.getHeight();
                        plot.layout(0, 0, width, 0);
                        state.fitTime = true;
                        nav[0].fitRecording();
                        assertTrue(state.fitTime);
                        plot.layout(0, 0, width, height);
                        nav[0].fitRecording();
                        assertTrue((Boolean) read(nav[0], "fitting"));
                        nav[0].pause();
                        assertTrue((Boolean) read(nav[0], "resumeFit"));
                        assertFalse((Boolean) read(nav[0], "fitting"));
                    });
                } finally {
                    screen.onActivity(a -> { if (nav[0] != null) nav[0].close(); });
                }
            }
        } finally {
            model.clear();
            state.onNewRecording("");
            state.sbin = oldBin;
            state.fitTime = oldFit;
            state.autoScroll = oldAuto;
            source.clearLevels();
            source.lifetime.cancel();
            file.delete();
        }
    }

    @Test public void groupingCommandsHonorPendingLoadAndStaleViewport() throws Exception {
        model.clear(); SpectrogramUIViewState state = SpectrogramUIViewState.instance; int oldBin = state.sbin; boolean oldFit = state.fitTime, oldAuto = state.autoScroll;
        File file = new File(app.getCacheDir(), "grouping-guards-" + System.nanoTime() + ".aswf"); SpectrogramArchive source = new SpectrogramArchive(), huge = new SpectrogramArchive();
        ManualAnimationView[] view = {null}; SpectrogramNavigator[] nav = {null}; AtomSpectraSpectrogramData.Snapshot[] before = {null};
        try {
            replaceLevelsFile(file, 5000, 2, 1700000000000L); CancellationToken token = new CancellationToken();
            source.append(new SpectrogramArchive.Part(file, 8, token)); final AtomSpectraSpectrogramData first = source.window(0, 600, token, ignored -> {});
            huge.append(new SpectrogramArchive.Part(file, "huge", 2, 1073741824)); huge.append(new SpectrogramArchive.Part(file, "extra", 2, 64));
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) { try {
                screen.onActivity(a -> { ManualAnimationView plot = new ManualAnimationView(a); view[0] = plot;
                    model.replace(first, source, 0); state.onNewRecording(source.id); state.fitTime = state.autoScroll = false; state.sbin = 1;
                    AtomSpectraSpectrogramData.Snapshot page = model.takeSnapshot(); state.project(page); state.selectRegion(false);
                    nav[0] = new SpectrogramNavigator(a, plot, () -> plot.renderSpectrogram(model.takeSnapshot(), state, false)); nav[0].bind(page);
                    assertFalse(nav[0].changeBin(2, 0, null)); nav[0].pan(12, 12); assertNull(plot.getSnapshot());
                    plot.layout(0, 0, 720, 600); plot.renderSpectrogram(page, state, false);
                    int height = plot.getHeight() - plot.spectrogramPlotHeightPx(plot.getHeight()) + 8 * plot.linePixels();
                    plot.layout(0, 0, 720, height); plot.renderSpectrogram(page, state, false); assertEquals(8, plot.linesPerScreen());
                    plot.layout(0, 0, 720, 0); assertFalse(nav[0].changeBin(2, -1, null)); nav[0].pan(plot.linePixels(), plot.linePixels()); assertSame(page, plot.getSnapshot());
                    plot.layout(0, 0, 720, height); plot.renderSpectrogram(page, state, false); assertTrue(nav[0].changeBin(1000, 10, null));
                    CancellationToken fitLoad = pendingPage(nav[0]); assertNotNull(fitLoad); nav[0].cancel(); assertTrue(fitLoad.isCancelled()); assertFalse(state.fitTime); assertSame(page, plot.getSnapshot());
                    model.replace(rawPageForPendingSlice(64, "huge"), huge, 0); state.onNewRecording(huge.id); state.fitTime = state.autoScroll = false; state.sbin = 1;
                    AtomSpectraSpectrogramData.Snapshot hugePage = model.takeSnapshot(); state.project(hugePage); plot.renderSpectrogram(hugePage, state, false); nav[0].bind(hugePage);
                    assertTrue(nav[0].changeBin(16, 10, null)); CancellationToken hugeLoad = pendingPage(nav[0]); assertNotNull(hugeLoad); nav[0].cancel(); assertTrue(hugeLoad.isCancelled()); assertSame(hugePage, plot.getSnapshot());
                    model.replace(first, source, 0); state.onNewRecording(source.id); state.fitTime = state.autoScroll = false; state.sbin = 1;
                    page = model.takeSnapshot(); state.project(page); state.selectRegion(false); plot.renderSpectrogram(page, state, false); nav[0].bind(page);
                    nav[0].seek(900); CancellationToken request = pendingPage(nav[0]); assertNotNull(request); before[0] = page;
                    assertSame(page, plot.getSnapshot()); assertSame(page, model.takeSnapshot()); assertTrue(state.fgSelected);
                    assertFalse(nav[0].prepareChannels(2, false, 0, () -> fail("pending page started channels")));
                    nav[0].pan(plot.linePixels(), plot.linePixels()); assertSame(request, pendingPage(nav[0])); assertFalse(request.isCancelled());
                    assertSame(page, plot.getSnapshot()); assertSame(page, model.takeSnapshot()); assertTrue(state.fgSelected);
                });
                waitFor("pending seek must publish after guards", () -> model.takeSnapshot() != before[0] && model.takeSnapshot().atRow(900) != null);
                screen.onActivity(a -> { view[0].renderSpectrogram(model.takeSnapshot(), state, false); view[0].centerOn(model.takeSnapshot().atRow(900));
                    assertTrue(nav[0].visibleFirst() <= 900 && nav[0].visibleLast() >= 900); assertTrue(state.fgSelected); });
            } finally { screen.onActivity(a -> { if (nav[0] != null) nav[0].close(); }); } }
        } finally { model.clear(); state.onNewRecording(""); state.sbin = oldBin; state.fitTime = oldFit; state.autoScroll = oldAuto;
            source.clearLevels(); source.lifetime.cancel(); huge.clearLevels(); huge.lifetime.cancel(); if (file.exists()) assertTrue(file.delete()); }
    }

    @Test public void staleChannelFramesRequireCurrentPageArchiveStateAndHost() throws Exception {
        model.clear(); SpectrogramUIViewState state = SpectrogramUIViewState.instance; int oldBin = state.sbin; boolean oldFit = state.fitTime, oldAuto = state.autoScroll, oldHide = state.hideLast; SpectrogramProjection oldProjection = state.projection;
        File file = File.createTempFile("channel-stale-", ".aswf", app.getCacheDir()); SpectrogramArchive source = pendingSliceArchive(file, 64, "stale"); AtomSpectraSpectrogramData data = rawPageForPendingSlice(64, "stale");
        ManualAnimationView[] view = {null}; SpectrogramNavigator[] nav = {null}; AtomSpectraSpectrogram[] owner = {null}; AtomSpectraSpectrogramData.Snapshot[] page = {null};
        try { try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) { try {
            screen.onActivity(a -> { owner[0] = a; ManualAnimationView plot = new ManualAnimationView(a); plot.layout(0, 0, 800, 900); view[0] = plot;
                model.replace(data, source, 0); state.onNewRecording(source.id); state.fitTime = state.autoScroll = false; state.sbin = 1; state.hideLast = true; state.projection = SpectrogramProjection.ORIGINAL;
                AtomSpectraSpectrogramData.Snapshot snapshot = model.takeSnapshot(); page[0] = snapshot; state.project(snapshot); state.selectRegion(false); plot.renderSpectrogram(snapshot, state, false);
                nav[0] = new SpectrogramNavigator(a, plot, () -> plot.renderSpectrogram(model.takeSnapshot(), state, false)); nav[0].bind(snapshot);
                assertEquals(0, nav[0].visibleFirst()); assertEquals(63, nav[0].visibleLast()); nav[0].pan(12, 12); assertNull(pendingPage(nav[0])); });
            for (int mode = 0; mode < 4; mode++) { final int m = mode;
                screen.onActivity(a -> { state.hideLast = true; state.projection = SpectrogramProjection.ORIGINAL; assertTrue(nav[0].prepareChannels(2, false, 0, () -> fail("stale channel frame committed"))); });
                Runnable frame = view[0].frames.poll(10, TimeUnit.SECONDS); assertNotNull("channel frame not queued", frame);
                screen.onActivity(a -> { ManualAnimationView plot = view[0];
                    if (m == 0) plot.renderSpectrogram(new AtomSpectraSpectrogramData().takeSnapshot(), state, false); else if (m == 1) model.clear(); else if (m == 2) state.hideLast = false; else state.projection = SpectrogramProjection.PEAKS;
                    frame.run(); assertTrue(state.fgSelected);
                    if (m == 0) plot.renderSpectrogram(page[0], state, false); else if (m == 1) model.replace(data, source, 0); else if (m == 2) state.hideLast = true; else state.projection = SpectrogramProjection.ORIGINAL;
                    assertSame(page[0], plot.getSnapshot()); });
            }
            screen.onActivity(a -> assertTrue(nav[0].prepareChannels(2, false, 0, () -> fail("destroyed host committed"))));
            Runnable destroyed = view[0].frames.poll(10, TimeUnit.SECONDS); assertNotNull("destroyed frame not queued", destroyed);
            screen.recreate();
            instrumentation.runOnMainSync(() -> { assertTrue(owner[0].isDestroyed()); assertFalse(owner[0].isFinishing()); model.replace(data, source, 0); state.sbin = 1; state.hideLast = true; state.projection = SpectrogramProjection.ORIGINAL; destroyed.run(); nav[0].close(); nav[0] = null; });
            screen.onActivity(a -> { nav[0] = new SpectrogramNavigator(a, view[0], () -> view[0].renderSpectrogram(model.takeSnapshot(), state, false)); nav[0].bind(page[0]); state.sbin = 1; state.hideLast = true; state.projection = SpectrogramProjection.ORIGINAL; assertTrue(nav[0].prepareChannels(2, false, 0, () -> fail("finishing host committed"))); });
            Runnable finishing = view[0].frames.poll(10, TimeUnit.SECONDS); assertNotNull("finishing frame not queued", finishing);
            screen.onActivity(a -> { a.finish(); finishing.run(); nav[0].close(); nav[0] = null; });
        } finally { if (nav[0] != null) instrumentation.runOnMainSync(() -> { if (nav[0] != null) nav[0].close(); }); } }
        } finally { model.clear(); state.onNewRecording(""); state.sbin = oldBin; state.fitTime = oldFit; state.autoScroll = oldAuto; state.hideLast = oldHide; state.projection = oldProjection; if (file.exists()) assertTrue(file.delete()); }
    }

    private void waitFor(String message, Condition ready) {
        long until = SystemClock.elapsedRealtime() + 15000;
        while (!ready.ready() && SystemClock.elapsedRealtime() < until)
            instrumentation.waitForIdleSync();
        assertTrue(message, ready.ready());
    }

    private interface Condition { boolean ready(); }

    private static boolean deferTouch(SpectrogramNavigator nav, MotionEvent event) {
        try { return nav.deferTouch(event); }
        finally { event.recycle(); }
    }

    private static boolean deferSample(SpectrogramNavigator nav, int action, int y) {
        return deferTouch(nav, MotionEvent.obtain(0, 20, action, 500, y, 0));
    }

    @Test public void deferredTrimRechecksPageVisibilityAndMemoryBeforeRetrying() throws Exception {
        File file = File.createTempFile("gesture-trim-", ".aswf", app.getCacheDir());
        SpectrogramArchive source = pendingSliceArchive(file, 1600, "trim");
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean oldFit = state.fitTime, oldAuto = state.autoScroll;
        int oldBin = state.sbin;
        model.clear();
        try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            screen.onActivity(a -> {
                ManualAnimationView plot = new ManualAnimationView(a);
                android.view.ViewGroup root = a.findViewById(android.R.id.content);
                root.addView(plot, new android.view.ViewGroup.LayoutParams(800, 900));
                plot.layout(0, 0, 800, 900);
                SpectrogramNavigator nav = new SpectrogramNavigator(a, plot, () -> fail("unexpected refresh"));
                try {
                    assertTrue(plot.isShown());
                    assertFalse(deferSample(nav, MotionEvent.ACTION_DOWN, 300));
                    nav.resume();
                    model.replace(rawPageForPendingSlice(800, "trim"), source, 0);
                    state.onNewRecording(source.id);
                    state.fitTime = state.autoScroll = false;
                    AtomSpectraSpectrogramData.Snapshot page = model.takeSnapshot();
                    nav.bind(page);
                    nav.trim();
                    assertNull(plot.getSnapshot());
                    state.project(page);
                    plot.renderSpectrogram(page, state, false);
                    SpectrogramMemory.trim();
                    assertTrue(page.storedRows() > SpectrogramMemory.rows());
                    plot.layout(0, 0, 800, 0);
                    nav.trim();
                    assertSame(page, plot.getSnapshot());
                    plot.layout(0, 0, 800, 900);
                    for (int pass = 0; pass < 4; pass++) {
                        state.fitTime = true;
                        assertFalse(deferSample(nav, MotionEvent.ACTION_DOWN, 300));
                        assertFalse(state.fitTime);
                        assertFalse(deferSample(nav, MotionEvent.ACTION_UP, 300));
                        Runnable trim = plot.frames.poll();
                        assertNotNull(trim);
                        if (pass == 0) {
                            plot.setVisibility(android.view.View.INVISIBLE);
                            trim.run();
                            plot.setVisibility(android.view.View.VISIBLE);
                        } else if (pass == 1) {
                            model.replace(rawPageForPendingSlice(800, "trim"), source, 0);
                            page = model.takeSnapshot();
                            assertNotSame(plot.getSnapshot(), page);
                            plot.renderSpectrogram(page, state, false);
                            trim.run();
                        } else if (pass == 2) {
                            nav.seek(1599);
                            CancellationToken request = pendingPage(nav);
                            assertNotNull(request);
                            trim.run();
                            assertSame(request, pendingPage(nav));
                            assertFalse(request.isCancelled());
                            nav.cancel();
                        } else {
                            assertTrue(nav.prepareChannels(2, false, 0, () -> fail("unexpected channel commit")));
                            trim.run();
                            assertSame(trim, plot.frames.poll());
                            nav.cancelChannels();
                            SpectrogramMemory.reset();
                            assertTrue(page.storedRows() <= SpectrogramMemory.rows());
                            trim.run();
                        }
                        assertTrue(plot.frames.isEmpty());
                        assertSame(page, plot.getSnapshot());
                        assertTrue("No trim read should be pending",
                                nav.prepareChannels(2, false, 0, () -> fail("unexpected change")));
                        nav.cancelChannels();
                    }
                } finally {
                    nav.close();
                    root.removeView(plot);
                }
            });
        } finally {
            SpectrogramMemory.reset();
            model.clear();
            state.onNewRecording("");
            state.sbin = oldBin;
            state.fitTime = oldFit;
            state.autoScroll = oldAuto;
            source.clearLevels();
            if (file.exists()) assertTrue(file.delete());
        }
    }

    @Test public void pendingOverviewDiscardsExcessContactsAndReplaysDragUntilRelease() throws Exception {
        File file = new File(app.getCacheDir(), "gesture-overview-" + System.nanoTime() + ".aswf");
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean oldFit = state.fitTime, oldAuto = state.autoScroll;
        int oldBin = state.sbin;
        model.clear();
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 2)) {
                for (int i = 0; i < 1600; i++) writer.write(new long[]{i + 1, 1}, 1000000);
                writer.complete();
            }
            SpectrogramArchive source = new SpectrogramArchive();
            source.append(new SpectrogramArchive.Part(file, 8, new CancellationToken()));
            AtomSpectraSpectrogramData part = source.window(0, 800, new CancellationToken(), ignored -> {});
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(a);
                    plot.layout(0, 0, 800, 900);
                    PinchResult pinch = new PinchResult();
                    plot.setOnSpectrogramStateChangedListener(pinch);
                    model.replace(part, source, 0);
                    state.onNewRecording(source.id);
                    state.fitTime = state.autoScroll = false;
                    state.selectRegion(false);
                    AtomSpectraSpectrogramData.Snapshot page = model.takeSnapshot();
                    state.setSelection(page.atRow(80), page.atRow(90), page.atRow(100), page.atRow(150));
                    state.project(page);
                    plot.renderSpectrogram(page, state, false);
                    SpectrogramNavigator nav = new SpectrogramNavigator(a, plot, () -> fail("unexpected publication"));
                    try {
                        nav.bind(page);
                        plot.setOnTouchListener((v, event) -> nav.deferTouch(event));
                        nav.fitRecording(new AtomSpectraSpectrogramView.TimeAnchor(400, .5f, .5f));
                        assertTrue(deferSample(nav, MotionEvent.ACTION_DOWN, 300));
                        assertTrue(deferTouch(nav, pendingPinch(MotionEvent.ACTION_POINTER_DOWN | 256, 500, 450, 150)));
                        Bitmap fitted = Bitmap.createBitmap(800, 900, Bitmap.Config.ARGB_8888);
                        Bitmap gesture = Bitmap.createBitmap(800, 900, Bitmap.Config.ARGB_8888);
                        try {
                            plot.draw(new android.graphics.Canvas(fitted));
                            assertTrue(deferTouch(nav, pendingPinch(MotionEvent.ACTION_MOVE, 500, 450, 270)));
                            plot.draw(new android.graphics.Canvas(gesture));
                            assertFalse(fitted.sameAs(gesture));
                            // Returning to the original span restores the pending fit without a second request.
                            assertTrue(deferTouch(nav, pendingPinch(MotionEvent.ACTION_MOVE, 500, 450, 150)));
                            gesture.eraseColor(0);
                            plot.draw(new android.graphics.Canvas(gesture));
                            assertTrue(fitted.sameAs(gesture));
                            assertEquals(0, pinch.calls);
                            assertSame(page, plot.getSnapshot());
                        } finally {
                            fitted.recycle();
                            gesture.recycle();
                        }
                        assertTrue(deferSample(nav, MotionEvent.ACTION_CANCEL, 300));
                        assertTrue(deferSample(nav, MotionEvent.ACTION_DOWN, 300));
                        for (int i = 0; i < 8; i++) {
                            assertTrue(deferTouch(nav, pendingPinch(MotionEvent.ACTION_POINTER_DOWN | 256, 500, 450, 150)));
                            assertTrue(deferTouch(nav, pendingPinch(MotionEvent.ACTION_POINTER_UP | 256, 500, 450, 150)));
                        }
                        assertTrue(deferSample(nav, MotionEvent.ACTION_CANCEL, 300));
                        assertEquals(0, pinch.calls);
                        // Drag along the time axis, away from the selection handles.
                        assertTrue(deferTouch(nav, MotionEvent.obtain(0, 20, MotionEvent.ACTION_DOWN, 1, 300, 0)));
                        assertTrue(deferTouch(nav, MotionEvent.obtain(0, 40, MotionEvent.ACTION_MOVE, 1, 160, 0)));
                        assertTrue(plot.scrollingTime());
                        MotionEvent up = MotionEvent.obtain(0, 300, MotionEvent.ACTION_UP, 1, 160, 0);
                        try { assertTrue(plot.dispatchTouchEvent(up)); }
                        finally { up.recycle(); }
                        assertFalse(plot.scrollingTime());
                        assertSame(page, plot.getSnapshot());
                        assertEquals(100, page.globalRow(state.fgLeftBound));
                        assertEquals(150, page.globalRow(state.fgRightBound));
                        assertFalse(state.fitTime);
                    } finally {
                        nav.close();
                    }
                });
            }
        } finally {
            model.clear();
            state.onNewRecording("");
            state.sbin = oldBin;
            state.fitTime = oldFit;
            state.autoScroll = oldAuto;
            if (file.exists()) assertTrue(file.delete());
        }
    }

    private static final class ManualAnimationView extends AtomSpectraSpectrogramView {
        final java.util.concurrent.LinkedBlockingQueue<Runnable> frames =
                new java.util.concurrent.LinkedBlockingQueue<>();

        ManualAnimationView(Context context) { super(context); }

        @Override public void postOnAnimation(Runnable action) { frames.add(action); }
    }


    @Test public void warmReusesPreparedZoomAndReadsAdjacentPage() throws Exception {
        File file = new File(app.getCacheDir(), "warm-adjacent-" + System.nanoTime() + ".aswf");
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String key = Constants.CONFIG.CONF_SPG_SBIN;
        boolean hadBin = prefs.contains(key), fit = state.fitTime, auto = state.autoScroll, range = state.autoRange;
        int oldBin = state.sbin, savedBin = prefs.getInt(key, 1);
        SpectrogramUIViewState.ColorSettings colors = state.new ColorSettings();
        SpectrogramArchive source = new SpectrogramArchive();
        final Object[] prepared = new Object[1];
        try {
            model.clear(); SpectrogramMemory.reset();
            replaceLevelsFile(file, 1600, 7, 1700000000000L);
            CancellationToken token = new CancellationToken();
            source.append(new SpectrogramArchive.Part(file, 8, token));
            model.replace(source.window(400, 1200, token, ignored -> {}), source, 400);
            state.onNewRecording(source.id);
            state.fitTime = state.autoScroll = state.autoRange = false;
            state.setSbin(1, prefs);
            try (ActivityScenario<AtomSpectraSpectrogram> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    try {
                        SpectrogramNavigator nav = (SpectrogramNavigator) read(a, "navigator");
                        nav.releaseCache();
                        ((Runnable) read(nav, "warmAtRest")).run();
                        CountDownLatch ready = new CountDownLatch(1);
                        ((SpectrogramWindowLoader) read(nav, "worker")).execute(ready::countDown);
                        assertTrue("Prepared zoom did not finish", ready.await(3, TimeUnit.SECONDS));
                    } catch (Exception e) { throw new AssertionError(e); }
                });
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    try {
                        SpectrogramNavigator nav = (SpectrogramNavigator) read(a, "navigator");
                        AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                        Object beforeResize = read(nav, "readyZoom");
                        assertNotNull(beforeResize);
                        boolean fitColumns = state.fitChannels;
                        try {
                            state.fitChannels = !fitColumns;
                            ((Runnable) read(nav, "warmAtRest")).run();
                            assertNull("A changed channel width invalidates the image", read(nav, "readyZoom"));
                        } finally {
                            state.fitChannels = fitColumns;
                        }
                        ((Runnable) read(nav, "warmAtRest")).run();
                        CountDownLatch replacement = new CountDownLatch(1);
                        ((SpectrogramWindowLoader) read(nav, "worker")).execute(replacement::countDown);
                        assertTrue("New image was not prepared", replacement.await(3, TimeUnit.SECONDS));
                    } catch (Exception e) { throw new AssertionError(e); }
                });
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    try {
                        SpectrogramNavigator nav = (SpectrogramNavigator) read(a, "navigator");
                        AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                        Object buffer = read(nav, "readyZoom");
                        assertNotNull("No prepared zoom page was cached", buffer);
                        AtomSpectraSpectrogramData loaded = (AtomSpectraSpectrogramData) read(buffer, "page");
                        AtomSpectraSpectrogramData.Snapshot snapshot =
                                (AtomSpectraSpectrogramData.Snapshot) read(loaded, "prepared");
                        assertNotNull(snapshot);
                        assertEquals(2, snapshot.stride());
                        assertEquals(7, snapshot.getSegments().get(0).getSpectrogram().get(0)[0], 0);
                        prepared[0] = snapshot.getSegments();
                        assertNull(pendingPage(nav));
                        nav.pan(plot.linePixels(), 0);
                        assertNull(pendingPage(nav));
                        ((Runnable) read(nav, "warmAtRest")).run();
                        CountDownLatch warmed = new CountDownLatch(1);
                        SpectrogramWindowLoader loader = (SpectrogramWindowLoader) read(nav, "worker");
                        loader.execute(warmed::countDown);
                        assertTrue("Neighbour warm did not finish", warmed.await(3, TimeUnit.SECONDS));
                        assertSame("Warm-up must keep the prepared zoom", buffer, read(nav, "readyZoom"));
                        // The data remain reusable when enabling auto range. Recompute the visible scale.
                        state.autoRange = true;
                        assertTrue(nav.changeBin(2, -1, null));
                        CountDownLatch published = new CountDownLatch(1);
                        loader.execute(published::countDown);
                        assertTrue("Warmed page did not publish", published.await(3, TimeUnit.SECONDS));
                    } catch (Exception e) { throw new AssertionError(e); }
                });
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramData.Snapshot page =
                            ((AtomSpectraSpectrogramView) a.findViewById(R.id.viewSpectrogram)).getSnapshot();
                    assertEquals(2, page.stride());
                    assertSame(prepared[0], page.getSegments());
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    SpectrogramNavigator nav = (SpectrogramNavigator) read(a, "navigator");
                    assertEquals(nav.visibleFirst(), state.colorFirst);
                    assertEquals(nav.visibleLast(), state.colorLast);
                    assertTrue(state.colorCeiling > 0);
                    assertEquals(plot.visibleMaximum(), state.colorCeiling, 0);
                    assertEquals(state.colorCeiling, plot.colorHigh(), 0);
                });
            }
        } finally {
            model.clear(); state.onNewRecording("");
            state.sbin = oldBin; state.fitTime = fit; state.autoScroll = auto; state.autoRange = range;
            colors.restore();
            if (hadBin) prefs.edit().putInt(key, savedBin).apply();
            else prefs.edit().remove(key).apply();
            source.clearLevels(); source.lifetime.cancel();
            if (file.exists()) assertTrue(file.delete());
        }
    }

    @Test
    public void timelineDragInsidePartialPageKeepsExactTopWithoutLoading()
            throws Exception {
        model.clear();
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        int previousBin = state.sbin;
        boolean previousFit = state.fitTime;
        boolean previousAuto = state.autoScroll;
        File file = File.createTempFile(
                "timeline-partial-", ".aswf", app.getCacheDir());
        SpectrogramArchive source = new SpectrogramArchive();
        try {
            replaceLevelsFile(file, 4000, 5, 1700000000000L);
            CancellationToken token = new CancellationToken();
            source.append(new SpectrogramArchive.Part(file, 8, token));
            AtomSpectraSpectrogramData window =
                    source.window(1000, 800, token, ignored -> {});
            model.replace(window, source, 1000);
            state.onNewRecording(source.id);
            state.fitTime = false;
            state.autoScroll = false;
            state.sbin = 1;
            final AtomSpectraSpectrogramData.Snapshot before =
                    model.takeSnapshot();
            try (ActivityScenario<AtomSpectraSpectrogram> screen =
                    ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot =
                            a.findViewById(R.id.viewSpectrogram);
                    android.view.View timeline =
                            a.findViewById(R.id.spgLocation);
                    SpectrogramNavigator nav =
                            (SpectrogramNavigator) read(a, "navigator");
                    assertNotNull(nav);
                    int margin = plot.getHeight()
                            - plot.spectrogramPlotHeightPx(plot.getHeight());
                    plot.layout(0, 0, plot.getWidth(),
                            margin + 100 * plot.linePixels());
                    state.project(before);
                    plot.renderSpectrogram(before, state, false);
                    assertEquals(100, plot.linesPerScreen());
                    plot.alignTop(before.atRow(1000));
                    nav.viewportChanged();
                    assertTrue(timeline.isShown());
                    assertTrue(timeline.getWidth() > 0);
                    assertEquals(1000,
                            before.globalRow(plot.getVisibleStartRow()));
                    dragPosition(timeline, .25f, .30f, false);
                    assertNull("In-page timeline seek must not load a page",
                            pendingPage(nav));
                    assertSame(before, model.takeSnapshot());
                    assertSame(before, plot.getSnapshot());
                    assertEquals(1000, before.firstRow());
                    assertEquals(800, before.rowCount());
                    assertEquals(1, before.stride());
                    assertEquals(1200,
                            before.globalRow(plot.getVisibleStartRow()));
                });
            }
        } finally {
            model.clear();
            state.onNewRecording("");
            state.sbin = previousBin;
            state.fitTime = previousFit;
            state.autoScroll = previousAuto;
            source.clearLevels();
            source.lifetime.cancel();
            if (file.exists()) {
                assertTrue(file.delete());
            }
        }
    }

    @Test public void failedFitAfterModelChangeWithoutBindCannotRefreshStaleArchive() throws Exception {
        model.clear();
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        int previousBin = state.sbin;
        boolean previousFit = state.fitTime;
        boolean previousAuto = state.autoScroll;
        final int total = 64;
        final File oldFile = new File(app.getCacheDir(), "stale-fit-" + System.nanoTime() + ".aswf");
        final File newFile = new File(app.getCacheDir(), "stale-new-" + System.nanoTime() + ".aswf");
        final SpectrogramArchive oldSource = new SpectrogramArchive();
        final SpectrogramArchive newSource = new SpectrogramArchive();
        final SpectrogramNavigator[] nav = {null};
        final CancellationToken[] request = {null};
        final AtomSpectraSpectrogramData.Snapshot[] newer = {null};
        final int[] refreshes = {0};
        try {
            replaceLevelsFile(oldFile, total, 3, 1700000000000L);
            replaceLevelsFile(newFile, total, 9, 1700000001000L);
            CancellationToken token = new CancellationToken();
            oldSource.append(new SpectrogramArchive.Part(oldFile, 8, token));
            newSource.append(new SpectrogramArchive.Part(newFile, 8, token));
            final AtomSpectraSpectrogramData oldPage = oldSource.window(0, 30, token, ignored -> {});
            final AtomSpectraSpectrogramData newPage = newSource.window(0, total, token, ignored -> {});
            try (ActivityScenario<AtomSpectraSpectrogram> screen =
                    ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                try {
                    screen.onActivity(a -> {
                        AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                        plot.layout(0, 0, 720, 600);
                        model.replace(oldPage, oldSource, 0);
                        state.onNewRecording(oldSource.id);
                        state.fitTime = false;
                        state.autoScroll = false;
                        state.sbin = 1;
                        state.selectRegion(false);
                        AtomSpectraSpectrogramData.Snapshot oldSnapshot = model.takeSnapshot();
                        state.project(oldSnapshot);
                        plot.renderSpectrogram(oldSnapshot, state, false);
                        nav[0] = new SpectrogramNavigator(a, plot, () -> refreshes[0]++);
                        nav[0].bind(oldSnapshot);
                        assertTrue(oldFile.delete());
                        state.fitTime = true;
                        nav[0].fitRecording();
                        request[0] = pendingPage(nav[0]);
                        assertNotNull("missing file fit must queue a request", request[0]);
                        model.replace(newPage, newSource, 0);
                        newer[0] = model.takeSnapshot();
                    });
                    waitFor("the stale request must cancel and return", () -> request[0].isCancelled());
                    screen.onActivity(a -> {
                        AtomSpectraSpectrogramData.Snapshot kept = model.takeSnapshot();
                        assertSame(newer[0], kept);
                        assertSame(newSource, kept.source);
                        assertEquals(9, kept.getSegments().get(0).getSpectrogram().get(0)[0], 0);
                        assertEquals(0, refreshes[0]);
                        assertTrue(request[0].isCancelled());
                        assertNull(pendingPage(nav[0]));
                    });
                } finally {
                    screen.onActivity(a -> {
                        if (nav[0] != null)
                            nav[0].close();
                    });
                }
            }
        } finally {
            model.clear();
            state.onNewRecording("");
            state.sbin = previousBin;
            state.fitTime = previousFit;
            state.autoScroll = previousAuto;
            oldFile.delete();
            newFile.delete();
        }
    }

    @Test
    public void latePeakResultAndReadErrorCannotAffectReplacedArchive() throws Exception {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        int previousBin = state.sbin;
        boolean previousFit = state.fitTime, previousAuto = state.autoScroll;
        model.clear();
        File valid = new File(app.getCacheDir(), "peak-old-" + System.nanoTime());
        File missing = new File(app.getCacheDir(), "peak-missing-" + System.nanoTime());
        java.lang.reflect.Field workerField = SpectrogramNavigator.class.getDeclaredField("worker");
        workerField.setAccessible(true);
        SpectrogramNavigator[] nav = {null};
        CountDownLatch inspected = new CountDownLatch(1);
        try {
            replaceLevelsFile(valid, 64, 7, 1700000000000L);
            try (ActivityScenario<AtomSpectraSpectrogram> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> {
                    try {
                        AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                        plot.layout(0, 0, 720, 600);
                        SpectrogramArchive oldArchive = pendingSliceArchive(valid, 64, "old");
                        oldArchive.append(new SpectrogramArchive.Part(missing, "missing", 2, 64));
                        SpectrogramArchive nextArchive = pendingSliceArchive(valid, 64, "next");
                        model.replace(rawPageForPendingSlice(64, "old"), oldArchive, 0);
                        state.onNewRecording(oldArchive.id);
                        state.fitTime = state.autoScroll = false;
                        AtomSpectraSpectrogramData.Snapshot oldPage = model.takeSnapshot();
                        state.project(oldPage);
                        plot.renderSpectrogram(oldPage, state, false);
                        nav[0] = new SpectrogramNavigator(a, plot,
                                () -> plot.renderSpectrogram(model.takeSnapshot(), state, false));
                        nav[0].bind(oldPage);
                        SpectrogramWindowLoader queue =
                                (SpectrogramWindowLoader) workerField.get(nav[0]);
                        nav[0].inspectPeak(0);
                        nav[0].inspectPeak(64);
                        queue.execute(inspected::countDown);
                        assertTrue("Peak inspection did not finish",
                                inspected.await(2, TimeUnit.SECONDS));
                        model.replace(rawPageForPendingSlice(64, "next"), nextArchive, 0);
                        state.onNewRecording(nextArchive.id);
                        state.fitTime = state.autoScroll = false;
                        AtomSpectraSpectrogramData.Snapshot current = model.takeSnapshot();
                        state.selectRegion(false);
                        state.setSelection(current.atRow(20), current.atRow(25),
                                current.atRow(30), current.atRow(35));
                        state.project(current);
                        plot.renderSpectrogram(current, state, false);
                        nav[0].bind(current);
                    } catch (Exception e) {
                        throw new AssertionError(e);
                    }
                });
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    AtomSpectraSpectrogramData.Snapshot current = model.takeSnapshot();
                    assertSame(current.source, model.archive());
                    assertSame(current, plot.getSnapshot());
                    assertEquals(64, model.archive().total);
                    assertEquals(30, current.globalRow(state.fgLeftBound));
                    assertEquals(35, current.globalRow(state.fgRightBound));
                    assertEquals(1, state.sbin);
                    assertFalse(state.fitTime);
                    assertFalse(state.autoScroll);
                });
            }
        } finally {
            if (nav[0] != null) instrumentation.runOnMainSync(nav[0]::close);
            model.clear();
            state.onNewRecording("");
            state.sbin = previousBin;
            state.fitTime = previousFit;
            state.autoScroll = previousAuto;
            assertTrue(!valid.exists() || valid.delete());
        }
    }


    @Test public void trimmedWarmPageIsNotPublishedOrReusedAfterScaleChange()
            throws Exception {
        java.util.concurrent.atomic.AtomicBoolean trimDuringRead =
                new java.util.concurrent.atomic.AtomicBoolean();
        File file = new File(app.getCacheDir(), "warm-trim-" + System.nanoTime() + ".aswf") {
            @Override public String getAbsolutePath() {
                // Uri.fromFile runs after warmRange checked the initial budget.
                if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()
                        && trimDuringRead.compareAndSet(true, false)) SpectrogramMemory.trim();
                return super.getAbsolutePath();
            }
        };
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean fit = state.fitTime, auto = state.autoScroll;
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String key = Constants.CONFIG.CONF_SPG_SBIN;
        boolean hadBin = prefs.contains(key);
        int oldBin = state.sbin, savedBin = prefs.getInt(key, 1);
        SpectrogramUIViewState.ColorSettings colors = state.new ColorSettings();
        SpectrogramArchive source = new SpectrogramArchive();
        final Object[] speculative = {null};
        try {
            model.clear();
            SpectrogramMemory.reset();
            replaceLevelsFile(file, 1600, 7, 1700000000000L);
            CancellationToken token = new CancellationToken();
            source.append(new SpectrogramArchive.Part(file, 8, token));
            model.replace(source.window(400, 1200, token, ignored -> {}), source, 400);
            state.onNewRecording(source.id);
            state.fitTime = state.autoScroll = state.autoRange = false;
            state.setSbin(1, prefs);
            try (ActivityScenario<AtomSpectraSpectrogram> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                instrumentation.waitForIdleSync();
                org.junit.Assume.assumeTrue("Speculative reads require the normal memory profile",
                        SpectrogramMemory.profile() == 0);
                CountDownLatch ready = new CountDownLatch(1);
                screen.onActivity(a -> {
                    SpectrogramNavigator nav = (SpectrogramNavigator) read(a, "navigator");
                    nav.releaseCache();
                    ((Runnable) read(nav, "warmAtRest")).run();
                    ((SpectrogramWindowLoader) read(nav, "worker")).execute(ready::countDown);
                });
                assertTrue(ready.await(10, TimeUnit.SECONDS));
                final CountDownLatch changed = new CountDownLatch(1);
                screen.onActivity(a -> {
                    SpectrogramNavigator nav = (SpectrogramNavigator) read(a, "navigator");
                    Object buffer = read(nav, "readyZoom");
                    assertNotNull(buffer);
                    speculative[0] = ((AtomSpectraSpectrogramData.Snapshot)
                            read(read(buffer, "page"), "prepared")).getSegments();
                    CountDownLatch release = new CountDownLatch(1);
                    ((SpectrogramWindowLoader) read(nav, "worker")).execute(() -> {
                        try { release.await(2, TimeUnit.SECONDS); }
                        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                    });
                    try {
                        assertTrue(nav.changeBin(2, -1, null));
                        SpectrogramMemory.trim();
                    } finally { release.countDown(); }
                    ((SpectrogramWindowLoader) read(nav, "worker")).execute(changed::countDown);
                });
                assertTrue(changed.await(10, TimeUnit.SECONDS));
                screen.onActivity(a -> {
                    try {
                        SpectrogramNavigator nav = (SpectrogramNavigator) read(a, "navigator");
                        AtomSpectraSpectrogramData.Snapshot page =
                                ((AtomSpectraSpectrogramView) a.findViewById(
                                        R.id.viewSpectrogram)).getSnapshot();
                        assertEquals(2, page.stride());
                        assertNotSame(speculative[0], page.getSegments());
                    } catch (Exception e) { throw new AssertionError(e); }
                });
                // Isolate a change of the available heap budget from Activity.onTrimMemory,
                // which also cancels the entire request. Verify the same warm-up without pressure.
                for (int step = 0; step < 4; step++) {
                    boolean beforeRead = step == 1, beforeDelivery = step == 2, duringRead = step == 3;
                    screen.onActivity(a -> {
                        SpectrogramNavigator nav = (SpectrogramNavigator) read(a, "navigator");
                        SpectrogramWindowLoader worker = (SpectrogramWindowLoader) read(nav, "worker");
                        SpectrogramMemory.reset();
                        nav.releaseCache();
                        assertEquals(0, SpectrogramMemory.profile());
                        CountDownLatch gate = new CountDownLatch(1);
                        if (beforeRead) worker.execute(() -> {
                            try { gate.await(2, TimeUnit.SECONDS); }
                            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                        });
                        try {
                            trimDuringRead.set(duringRead);
                            ((Runnable) read(nav, "warmAtRest")).run();
                            if (beforeRead) SpectrogramMemory.trim();
                        } finally { gate.countDown(); }
                        CountDownLatch done = new CountDownLatch(1);
                        worker.execute(done::countDown);
                        try { assertTrue(done.await(2, TimeUnit.SECONDS)); }
                        catch (InterruptedException e) { throw new AssertionError(e); }
                        if (beforeDelivery) SpectrogramMemory.trim();
                    });
                    screen.onActivity(a -> {
                        Object zoom = read(read(a, "navigator"), "readyZoom");
                        assertFalse("The worker never started reading", trimDuringRead.get());
                        if (beforeRead || beforeDelivery || duringRead)
                            assertNull("Trimmed speculative page was published", zoom);
                        else assertNotNull("Control warm-up did not prepare a page", zoom);
                    });
                }
            }
        } finally {
            SpectrogramMemory.reset();
            model.clear();
            state.onNewRecording("");
            if (hadBin) prefs.edit().putInt(key, savedBin).apply();
            else prefs.edit().remove(key).apply();
            state.sbin = oldBin;
            state.fitTime = fit;
            state.autoScroll = auto;
            colors.restore();
            source.clearLevels();
            source.lifetime.cancel();
            if (file.exists()) assertTrue(file.delete());
        }
    }

    @Test public void blockedLoadsDoNotReplayTouchAndAllowNextGesture() throws Exception {
        File file = new File(app.getCacheDir(), "gesture-load-" + System.nanoTime() + ".aswf");
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        SpectrogramArchive source = new SpectrogramArchive();
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String key = Constants.CONFIG.CONF_SPG_SBIN;
        boolean hadBin = prefs.contains(key);
        int oldBin = state.sbin, savedBin = prefs.getInt(key, 1);
        boolean oldFit = state.fitTime, oldAuto = state.autoScroll;
        AtomSpectraSpectrogramView[] plot = {null};
        SpectrogramNavigator[] nav = {null};
        model.clear();
        try {
            replaceLevelsFile(file, 4096, 3, 1700000000000L);
            CancellationToken token = new CancellationToken();
            source.append(new SpectrogramArchive.Part(file, 8, token));
            model.replace(source.window(0, 32, token, ignored -> {}), source, 0);
            state.onNewRecording(source.id);
            state.fitTime = state.autoScroll = false;
            state.setSbin(1, prefs);
            AtomSpectraSpectrogramData shortWindow = source.window(0, 12, token, ignored -> {});
            try (ActivityScenario<AtomSpectraSpectrogram> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    plot[0] = a.findViewById(R.id.viewSpectrogram);
                    nav[0] = (SpectrogramNavigator) read(a, "navigator");
                    nav[0].seek(900);
                    assertTrue(deferSample(nav[0], MotionEvent.ACTION_DOWN, 300));
                });
                waitFor("seek did not publish", () -> model.takeSnapshot().atRow(900) != null);
                screen.onActivity(a -> {
                    assertTrue(((java.util.ArrayDeque<?>) read(nav[0], "touches")).isEmpty());
                    assertTrue(deferSample(nav[0], MotionEvent.ACTION_UP, 300));
                    assertFalse(deferSample(nav[0], MotionEvent.ACTION_DOWN, 300));
                    long first = nav[0].visibleFirst();
                    dragTime(plot[0], -100);
                    assertTrue(nav[0].visibleFirst() < first);
                    assertFalse(state.fitTime || state.fgSelected || state.bgSelected);
                    assertTrue(state.sbin == 1 && model.takeSnapshot().stride() == 1);
                    model.replace(shortWindow, source, 0);
                    AtomSpectraSpectrogramData.Snapshot shortPage = model.takeSnapshot();
                    state.project(shortPage);
                    plot[0].renderSpectrogram(shortPage, state, false);
                    assertFalse(plot[0].canReplayZoomTouch(2));
                    AtomSpectraSpectrogramView.TimeAnchor point =
                            new AtomSpectraSpectrogramView.TimeAnchor(4, .5f, .5f);
                    assertTrue(nav[0].changeBin(2, 4, point));
                    assertTrue(deferSample(nav[0], MotionEvent.ACTION_DOWN, 300));
                });
                waitFor("zoom did not publish", () -> model.takeSnapshot().stride() == 2);
                screen.onActivity(a -> {
                    assertEquals(2, model.takeSnapshot().stride());
                    assertFalse(state.fitTime || state.fgSelected || state.bgSelected);
                    java.util.ArrayDeque<MotionEvent> pending =
                            (java.util.ArrayDeque<MotionEvent>) read(nav[0], "touches");
                    assertEquals(1, pending.size());
                    assertEquals(MotionEvent.ACTION_DOWN, pending.peekLast().getActionMasked());
                    assertTrue(deferSample(nav[0], MotionEvent.ACTION_UP, 300));
                    assertTrue(pending.isEmpty());
                    assertFalse(deferSample(nav[0], MotionEvent.ACTION_DOWN, 300));
                    // The pinch holds row four near the middle. Dragging first takes up
                    // the blank margin above row zero, moving the lower boundary.
                    long last = nav[0].visibleLast();
                    assertTrue("Zoom must leave room to pan", last >= 0 && last < source.total - 1);
                    dragTime(plot[0], 100);
                    assertTrue("Next gesture did not advance beyond " + last, nav[0].visibleLast() > last);
                    assertFalse(state.fitTime || state.fgSelected || state.bgSelected);
                    assertTrue(state.sbin == 2 && model.takeSnapshot().stride() == 2);
                });
            }
        } finally {
            model.clear();
            state.onNewRecording("");
            if (hadBin) prefs.edit().putInt(key, savedBin).apply();
            else prefs.edit().remove(key).apply();
            state.sbin = oldBin;
            state.fitTime = oldFit;
            state.autoScroll = oldAuto;
            source.clearLevels();
            source.lifetime.cancel();
            assertTrue(file.delete() || !file.exists());
        }
    }


    @Test public void sameBinChangeKeepsCenterAndIgnoresPreparedWiderZoom() throws Exception {
        File file = new File(app.getCacheDir(), "same-bin-" + System.nanoTime() + ".aswf");
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String key = Constants.CONFIG.CONF_SPG_SBIN;
        int oldBin = state.sbin, savedBin = prefs.getInt(key, 1);
        boolean hadBin = prefs.contains(key), fit = state.fitTime,
                auto = state.autoScroll, range = state.autoRange;
        SpectrogramUIViewState.ColorSettings colors = state.new ColorSettings();
        SpectrogramArchive source = new SpectrogramArchive();
        final Object[] prepared = new Object[1];
        final long[] center = new long[1];
        try {
            model.clear();
            SpectrogramMemory.reset();
            replaceLevelsFile(file, 1600, 7, 1700000000000L);
            CancellationToken token = new CancellationToken();
            source.append(new SpectrogramArchive.Part(file, 8, token));
            model.replace(source.window(400, 1200, token, ignored -> {}), source, 400);
            state.onNewRecording(source.id);
            state.fitTime = state.autoScroll = state.autoRange = false;
            state.setSbin(1, prefs);
            CountDownLatch ready = new CountDownLatch(1);
            try (ActivityScenario<AtomSpectraSpectrogram> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                instrumentation.waitForIdleSync();
                org.junit.Assume.assumeTrue("Speculative reads require the normal memory profile",
                        SpectrogramMemory.profile() == 0);
                screen.onActivity(a -> {
                    SpectrogramNavigator nav = (SpectrogramNavigator) read(a, "navigator");
                    nav.releaseCache();
                    ((Runnable) read(nav, "warmAtRest")).run();
                    ((SpectrogramWindowLoader) read(nav, "worker")).execute(ready::countDown);
                });
                assertTrue("Prepared zoom did not finish", ready.await(10, TimeUnit.SECONDS));
                instrumentation.waitForIdleSync();
                CountDownLatch published = new CountDownLatch(1);
                screen.onActivity(a -> {
                    SpectrogramNavigator nav = (SpectrogramNavigator) read(a, "navigator");
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    Object buffer = read(nav, "readyZoom");
                    assertNotNull("No prepared zoom page was cached", buffer);
                    AtomSpectraSpectrogramData loaded = (AtomSpectraSpectrogramData) read(buffer, "page");
                    AtomSpectraSpectrogramData.Snapshot zoom =
                            (AtomSpectraSpectrogramData.Snapshot) read(loaded, "prepared");
                    assertNotNull(zoom);
                    assertEquals(2, zoom.stride());
                    prepared[0] = zoom.getSegments();
                    assertEquals(1, plot.getSnapshot().stride());
                    center[0] = plot.getSnapshot().globalRow(plot.captureViewportCenterAnchor());
                    assertTrue(nav.changeBin(1, -1, null));
                    ((SpectrogramWindowLoader) read(nav, "worker")).execute(published::countDown);
                });
                assertTrue("Same-bin page did not publish", published.await(10, TimeUnit.SECONDS));
                int[] end = new int[1];
                instrumentation.waitForIdleSync();
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    AtomSpectraSpectrogramData.Snapshot page = plot.getSnapshot();
                    assertEquals(1, page.stride());
                    assertEquals(center[0], page.globalRow(plot.captureViewportCenterAnchor()));
                    assertNotSame(prepared[0], page.getSegments());
                    assertEquals(1, page.getSegments().get(0).getDurations().get(0), 0);
                    assertEquals(7, page.getSegments().get(0).getSpectrogram().get(0)[0], 0);
                    SpectrogramNavigator nav = (SpectrogramNavigator) read(a, "navigator");
                    end[0] = plot.linesPerScreen() * 3 / 2 - 1;
                    assertTrue(end[0] > 0 && end[0] < source.total - 1);
                    nav.showInterval(0, end[0]);
                    assertEquals(2, nav.requestedBin());
                });
                waitFor("file interval did not publish", () -> model.takeSnapshot().stride() == 2);
                screen.onActivity(a -> {
                    SpectrogramNavigator nav = (SpectrogramNavigator) read(a, "navigator");
                    assertEquals(0, nav.visibleFirst());
                    assertTrue(nav.visibleLast() >= end[0]);
                    assertEquals(2, state.intervalBin);
                });
            }
        } finally {
            model.clear();
            state.onNewRecording("");
            state.sbin = oldBin;
            state.fitTime = fit;
            state.autoScroll = auto;
            state.autoRange = range;
            colors.restore();
            if (hadBin) prefs.edit().putInt(key, savedBin).apply();
            else prefs.edit().remove(key).apply();
            source.clearLevels();
            source.lifetime.cancel();
            if (file.exists()) assertTrue(file.delete());
        }
    }

    @Test public void peakResponseAfterFinishedOrDestroyedHostKeepsSource() throws Exception {
        File file = new File(app.getCacheDir(), "peak-closed-" + System.nanoTime());
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        int previousBin = state.sbin;
        boolean previousFit = state.fitTime, previousAuto = state.autoScroll;
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        int savedBin = prefs.getInt(Constants.CONFIG.CONF_SPG_SBIN, -1);
        model.clear();
        try {
            replaceLevelsFile(file, 64, 7, 1700000000000L);
            for (boolean destroy : new boolean[]{false, true}) {
                SpectrogramNavigator[] nav = {null};
                CountDownLatch gate = new CountDownLatch(1), delivered = new CountDownLatch(1);
                try (ActivityScenario<AtomSpectraSpectrogram> screen =
                             ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                    screen.onActivity(a -> {
                        try {
                            AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                            SpectrogramArchive source = pendingSliceArchive(file, 64, "peak");
                            model.replace(rawPageForPendingSlice(64, "peak"), source, 0);
                            state.onNewRecording(source.id);
                            state.fitTime = state.autoScroll = false;
                            AtomSpectraSpectrogramData.Snapshot page = model.takeSnapshot();
                            state.project(page);
                            plot.renderSpectrogram(page, state, false);
                            nav[0] = (SpectrogramNavigator) read(a, "navigator");
                            nav[0].bind(page);
                            SpectrogramWindowLoader queue =
                                    (SpectrogramWindowLoader) read(nav[0], "worker");
                            queue.execute(() -> {
                                try {
                                    gate.await(10, TimeUnit.SECONDS);
                                } catch (InterruptedException e) {
                                    Thread.currentThread().interrupt();
                                }
                            });
                            nav[0].inspectPeak(0);
                            queue.execute(delivered::countDown);
                            if (!destroy) {
                                gate.countDown();
                                assertTrue("Peak answer was not delivered",
                                        delivered.await(2, TimeUnit.SECONDS));
                                a.finish();
                                assertTrue(a.isFinishing());
                                assertFalse(a.isDestroyed());
                            }
                        } catch (Exception e) {
                            throw new AssertionError(e);
                        }
                    });
                    if (destroy) {
                        // Queue the UI answer during the relaunch transaction. The old
                        // activity is destroyed before the next main-loop message.
                        AtomSpectraSpectrogram host = (AtomSpectraSpectrogram) read(nav[0], "activity");
                        androidx.test.runner.lifecycle.ActivityLifecycleMonitor monitor =
                                androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance();
                        androidx.test.runner.lifecycle.ActivityLifecycleCallback callback = (owner, stage) -> {
                            if (owner == host && stage == androidx.test.runner.lifecycle.Stage.STOPPED) {
                                gate.countDown();
                                try { assertTrue(delivered.await(2, TimeUnit.SECONDS)); }
                                catch (InterruptedException e) { throw new AssertionError(e); }
                            }
                        };
                        monitor.addLifecycleCallback(callback);
                        try { screen.recreate(); }
                        finally { monitor.removeLifecycleCallback(callback); }
                        assertEquals(0, delivered.getCount());
                        assertTrue(host.isDestroyed());
                        assertFalse(host.isFinishing());
                    }
                    instrumentation.waitForIdleSync();
                    assertSame(model.archive(), ((AtomSpectraSpectrogramView)
                            read(nav[0], "plot")).getSnapshot().source);
                } finally {
                    gate.countDown();
                }
            }
        } finally {
            model.clear();
            state.onNewRecording("");
            state.sbin = previousBin;
            state.fitTime = previousFit;
            state.autoScroll = previousAuto;
            if (savedBin < 0) prefs.edit().remove(Constants.CONFIG.CONF_SPG_SBIN).apply();
            else prefs.edit().putInt(Constants.CONFIG.CONF_SPG_SBIN, savedBin).apply();
            if (file.exists()) assertTrue(file.delete());
        }
    }
}
