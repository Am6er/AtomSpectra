package org.fe57.atomspectra;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.net.Uri;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;

import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;

import java.io.File;
import java.util.Arrays;

import static org.junit.Assert.*;

public class SpectrogramZoomTest {
    private final Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();

    @Test public void touchBeforeFirstFrameRespectsClickabilityAndNeverStartsSelection() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
            plot.layout(0, 0, 720, 480);
            assertNull(plot.getSnapshot());
            for (boolean clickable : new boolean[]{false, true}) {
                plot.setClickable(clickable);
                long down = SystemClock.uptimeMillis();
                MotionEvent press = MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, 300, 240, 0);
                MotionEvent cancel = MotionEvent.obtain(down, down + 10, MotionEvent.ACTION_CANCEL, 300, 240, 0);
                try {
                    assertEquals(clickable, plot.dispatchTouchEvent(press));
                    assertFalse(plot.drawingSlice());
                    if (clickable) assertTrue(plot.dispatchTouchEvent(cancel));
                    assertFalse(plot.isPressed());
                    assertFalse(plot.sliceArmed());
                    assertNull(plot.getSnapshot());
                } finally {
                    press.recycle();
                    cancel.recycle();
                }
            }
        });
    }

    private static void pinch(View view, boolean horizontal, Runnable moving, Runnable released) {
        pinch(view, horizontal, false, moving, released);
    }

    static void pinch(View view, boolean horizontal, boolean spread, Runnable moving, Runnable released) {
        pinch(view, horizontal, spread, .08f, moving, released);
    }

    private static void pinch(View view, boolean horizontal, boolean spread, float narrowSpan,
                              Runnable moving, Runnable released) {
        pinch(view, horizontal, spread, narrowSpan, .22f, .35f, moving, released);
    }

    private static void pinch(View view, boolean horizontal, boolean spread, float narrowSpan,
                              float wideSpan, float focus, Runnable moving, Runnable released) {
        pinch(view, horizontal, spread, narrowSpan, wideSpan, focus, focus, moving, released);
    }

    private static void pinch(View view, boolean horizontal, boolean spread, float narrowSpan,
                              float wideSpan, float focus, float finalFocus, Runnable moving, Runnable released) {
        Runnable finish = startPinch(view, horizontal, spread, narrowSpan, wideSpan, focus, finalFocus, released);
        moving.run();
        finish.run();
    }

    private interface Step { void send(int i); }

    static Runnable startPinch(View view, boolean horizontal, boolean spread, float narrowSpan,
                                       float wideSpan, float focus, float finalFocus, Runnable released) {
        return startPinch(view, horizontal, spread, narrowSpan, wideSpan, focus, finalFocus, released, false, false);
    }

    static void pinchAtRelease(View view, boolean horizontal, boolean liftFirst) {
        startPinch(view, horizontal, true, .08f, .22f, .35f, .35f, () -> {}, true, liftFirst).run();
    }

    private static Runnable startPinch(View view, boolean horizontal, boolean spread, float narrowSpan,
                                       float wideSpan, float focus, float finalFocus, Runnable released,
                                       boolean releaseOnly, boolean liftFirst) {
        long start = SystemClock.uptimeMillis();
        MotionEvent.PointerProperties p = new MotionEvent.PointerProperties(), q = new MotionEvent.PointerProperties();
        p.id = 0;
        q.id = 1;
        MotionEvent.PointerCoords a = new MotionEvent.PointerCoords(), b = new MotionEvent.PointerCoords();
        int[] actions = {MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN | 256,
                MotionEvent.ACTION_MOVE, MotionEvent.ACTION_POINTER_UP | (liftFirst ? 0 : 256), MotionEvent.ACTION_UP};
        Step gesture = i -> {
            float span = (i < 2) != spread ? wideSpan : narrowSpan;
            a.x = (.4f - (horizontal ? span : 0)) * view.getWidth();
            b.x = (.4f + (horizontal ? span : 0)) * view.getWidth();
            float y = i < 2 ? focus : finalFocus;
            a.y = (y - (horizontal ? 0 : span)) * view.getHeight();
            b.y = (y + (horizontal ? 0 : span)) * view.getHeight();
            MotionEvent event = MotionEvent.obtain(start, start + i * 16, actions[i], i == 0 || i == 4 ? 1 : 2,
                    new MotionEvent.PointerProperties[]{i == 4 && liftFirst ? q : p, q},
                    new MotionEvent.PointerCoords[]{i == 4 && liftFirst ? b : a, b},
                    0, 0, 1, 1, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
            try { view.dispatchTouchEvent(event); }
            finally { event.recycle(); }
        };
        gesture.send(0);
        gesture.send(1);
        if (!releaseOnly) gesture.send(2);
        return () -> {
            gesture.send(3);
            released.run();
            gesture.send(4);
        };
    }

    private static void cancelPinchWithThirdFinger(View view) {
        long start = SystemClock.uptimeMillis();
        MotionEvent.PointerProperties[] ids = new MotionEvent.PointerProperties[3];
        MotionEvent.PointerCoords[] points = new MotionEvent.PointerCoords[3];
        for (int i = 0; i < 3; i++) {
            ids[i] = new MotionEvent.PointerProperties();
            ids[i].id = i;
            ids[i].toolType = MotionEvent.TOOL_TYPE_FINGER;
            points[i] = new MotionEvent.PointerCoords();
            points[i].y = view.getHeight() * .35f;
        }
        int[] actions = {MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN | (1 << 8),
                MotionEvent.ACTION_MOVE, MotionEvent.ACTION_POINTER_DOWN | (2 << 8),
                MotionEvent.ACTION_MOVE, MotionEvent.ACTION_CANCEL};
        for (int step = 0; step < actions.length; step++) {
            float span = step < 2 ? .22f : .08f;
            points[0].x = (.4f - span) * view.getWidth();
            points[1].x = (.4f + span) * view.getWidth();
            points[2].x = (step == 3 ? .6f : .7f) * view.getWidth();
            MotionEvent event = MotionEvent.obtain(start, start + step * 16, actions[step],
                    step == 0 ? 1 : step < 3 ? 2 : 3, ids, points, 0, 0, 1, 1, 0, 0,
                    android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
            try { view.dispatchTouchEvent(event); }
            finally { event.recycle(); }
        }
    }

    private static class Draws extends Canvas {
        int bottom;
        boolean blending;
        float cursor = -1;
        String reading;

        @Override public void drawBitmap(Bitmap b, Rect src, Rect dst, Paint paint) {
            bottom = Math.max(bottom, dst.bottom);
            if (paint != null && paint.getAlpha() > 0 && paint.getAlpha() < 255) blending = true;
        }

        @Override public void drawLine(float x, float y, float x2, float y2, Paint paint) {
            if (paint.getColor() == 0xefffffff && x2 > x) cursor = y;
            if (paint.getColor() == 0xffffffff && x == x2 && y2 > y) cursor = x;
        }

        @Override public void drawText(String text, float x, float y, Paint paint) {
            if (text.contains(" · ")) reading = text;
        }
    }

    @Test public void shortLiveWindowKeepsHeightAndZoomCommitsColorsBeforeLastFingerUp() throws Exception {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String portrait = Constants.CONFIG.CONF_SPG_CBIN_PORTRAIT, landscape = Constants.CONFIG.CONF_SPG_CBIN_LANDSCAPE;
        SharedPreferences.Editor restore = prefs.edit();
        for (String key : new String[]{portrait, landscape, Constants.CONFIG.CONF_SPG_SBIN, SpectrogramUIViewState.CHARTS}) {
            if (prefs.contains(key)) restore.putInt(key, prefs.getInt(key, 1));
            else restore.remove(key);
        }
        File file = SpectrogramStorage.newRecording(app);
        model.clear();
        try {
            model.startPart(app, new Spectrum(1024), Uri.fromFile(file), "zoom", null);
            long[] row = new long[1024];
            Arrays.fill(row, 2);
            row[0] = 12;
            for (int i = 0; i < 80; i++)
                model.addDelta(row, 1, (i + 1) * 1000L, new double[]{0, 1}, RowTelemetry.EMPTY);
            prefs.edit().putInt(portrait, 1).putInt(landscape, 1).putInt(Constants.CONFIG.CONF_SPG_SBIN, 1)
                    .putInt(SpectrogramUIViewState.CHARTS, SpectrogramChartsView.DEFAULT).apply();
            for (boolean auto : new boolean[]{true, false}) {
                state.onNewRecording(model.getRecordingId(), model.archive());
                state.fitChannels = false;
                try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                    screen.onActivity(activity -> {
                        AtomSpectraSpectrogramView plot = activity.findViewById(R.id.viewSpectrogram);
                        state.autoRange = auto;
                        Draws before = new Draws();
                        plot.draw(before);
                        assertEquals(80 * plot.linePixels(), before.bottom);
                        assertTrue(before.bottom < plot.getHeight());
                        // A committed contraction now groups even a short recording. Return
                        // from an enlarged pitch first, so the probe still tests raw rows.
                        float focus = .5f * before.bottom / plot.getHeight();
                        pinch(plot, false, true, .015f, .06f, focus, () -> {}, () -> {});
                        assertTrue(drawnBottom(plot) > before.bottom);
                        pinch(plot, false, false, .015f, .06f, focus, () -> {}, () -> assertEquals(1, state.sbin));
                        assertEquals(before.bottom, drawnBottom(plot), 1);
                        float y = 10.1f * plot.linePixels();
                        MotionEvent tap = MotionEvent.obtain(0, 10, MotionEvent.ACTION_DOWN, plot.getWidth()*.4f, y, 0);
                        try { assertTrue(activity.onSingleTapConfirmed(tap)); }
                        finally { tap.recycle(); }
                        Draws probe = new Draws();
                        plot.rates().drawProbe(probe);
                        assertEquals(10.5f * plot.linePixels(), probe.cursor, .01f);
                        assertTrue(activity.findViewById(R.id.spgProbe).isShown());
                        long now = SystemClock.uptimeMillis();
                        for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
                            MotionEvent side = MotionEvent.obtain(now, now + action * 30L, action,
                                    plot.getWidth() * .94f, y, 0);
                            try { plot.dispatchTouchEvent(side); }
                            finally { side.recycle(); }
                        }
                        Draws sideProbe = new Draws();
                        plot.rates().drawProbe(sideProbe);
                        assertEquals(probe.cursor, sideProbe.cursor, 0);
                        assertFalse(activity.findViewById(R.id.spgProbe).isShown());
                        assertEquals(12, plot.colorHigh(), 0);
                        int portraitBin = state.cbinPortrait, landscapeBin = state.cbinLandscape;
                        cancelPinchWithThirdFinger(plot);
                        Draws cancelled = new Draws();
                        plot.draw(cancelled);
                        assertFalse(cancelled.blending);
                        assertEquals(before.bottom, cancelled.bottom);
                        assertEquals(portraitBin, state.cbinPortrait);
                        assertEquals(landscapeBin, state.cbinLandscape);
                        assertEquals(12, plot.colorHigh(), 0);
                        pinch(plot, true, () -> plot.draw(new Draws()), () -> {
                            assertFalse(activity.findViewById(R.id.spgProbe).isShown());
                            assertTrue(plot.visibleMaximum() > 12);
                            assertEquals(auto ? plot.visibleMaximum() : 12, plot.colorHigh(), 0);
                            plot.draw(new Draws());
                            SystemClock.sleep(12);
                            Draws transition = new Draws();
                            plot.draw(transition);
                            assertTrue(transition.blending);
                        });
                    });
                    SystemClock.sleep(350);
                    screen.onActivity(activity -> {
                        AtomSpectraSpectrogramView plot = activity.findViewById(R.id.viewSpectrogram);
                        Draws after = new Draws();
                        plot.draw(after);
                        assertFalse(after.blending);
                        assertEquals(auto ? plot.visibleMaximum() : 12, plot.colorHigh(), 0);
                    });
                }
                prefs.edit().putInt(portrait, 1).putInt(landscape, 1).apply();
            }
        } finally {
            model.clear();
            file.delete();
            restore.apply();
            state.onNewRecording("");
            state.loadFromPreferences(prefs);
        }
    }

    private static int drawnBottom(AtomSpectraSpectrogramView plot) {
        Draws canvas = new Draws();
        plot.draw(canvas);
        return canvas.bottom;
    }

    @Test public void firstLiveRowOnAlreadyOpenEmptyScreenKeepsNativePitch() throws Exception {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        File file = SpectrogramStorage.newRecording(app);
        model.clear();
        try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            String id = model.getRecordingId();
            model.startPart(app, new Spectrum(2), Uri.fromFile(file), "first", null);
            assertEquals(id, model.getRecordingId());
            model.addDelta(new long[]{100, 0}, 5, 5000L, new double[]{0, 1}, RowTelemetry.EMPTY);
            screen.onActivity(a -> {
                AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                int pitch = plot.spectrogramPlotHeightPx(plot.getHeight()) / plot.linesPerScreen();
                a.publishPage(0, 0);
                assertEquals(pitch, drawnBottom(plot));
                for (int i = 2; i <= 91; i++)
                    model.addDelta(new long[2], 5, i * 5000L, new double[]{0, 1}, RowTelemetry.EMPTY);
                a.publishPage(0, 0);
                int chrome = plot.getHeight() - plot.spectrogramPlotHeightPx(plot.getHeight());
                plot.layout(0, 0, plot.getWidth(), chrome + 60 * pitch);
                SpectrogramUIViewState.instance.autoRange = true;
                double before = plot.colorHigh();
                pinch(plot, false, () -> {}, () -> {
                    assertEquals(2, SpectrogramUIViewState.instance.sbin);
                    assertTrue(plot.visibleMaximum() < before);
                    assertEquals(plot.visibleMaximum(), plot.colorHigh(), .001);
                });
                a.applySpectrumBin(3);
                model.clear();
                a.publishPage(0, 0);
                assertEquals(1, SpectrogramUIViewState.instance.sbin);
            });
            screen.recreate();
            screen.onActivity(a -> assertEquals(1, SpectrogramUIViewState.instance.sbin));
        } finally {
            model.clear();
            file.delete();
        }
    }

    @Test public void pendingPinchProjectsBeyondLoadedRowsOnlyOnAContinuousPage() {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean compact = state.compactGaps;
        try {
            for (boolean pause : new boolean[]{false, true}) {
                AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
                data.addWindowSegment(Uri.EMPTY, 8, 0, "A");
                for (int i = 0; i < 90; i++) {
                    if (pause && i == 45) data.addWindowSegment(Uri.EMPTY, 8, 0, "B");
                    data.addDelta(new long[]{1, i}, 1, (i + 1 + (pause && i >= 45 ? 15 : 0)) * 1000L,
                            new double[]{0, 1}, RowTelemetry.EMPTY);
                }
                SpectrogramArchive archive = new SpectrogramArchive();
                archive.append(new SpectrogramArchive.Part(new File(app.getCacheDir(), "A"), "A", 2,
                        pause ? 45 : 120));
                if (pause) archive.append(new SpectrogramArchive.Part(new File(app.getCacheDir(), "B"), "B", 2, 75));
                AtomSpectraSpectrogramData loaded = new AtomSpectraSpectrogramData();
                loaded.replace(data, archive, 0);
                AtomSpectraSpectrogramData.Snapshot page = loaded.takeSnapshot();
                assertEquals(120, page.totalRows());
                assertEquals(90, page.rowCount());
                state.onNewRecording(archive.id);
                state.fitTime = false;
                state.sbin = 3;
                state.compactGaps = true;
                state.setSelection(page.atRow(0), page.atRow(0), page.atRow(0), page.atRow(0));
                InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                    AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                    plot.previewVisibilityChanged(true);
                    plot.layout(0, 0, 900, 1200);
                    plot.renderSpectrogram(page, state, false);
                    float before = projectedY(plot, 86);
                    assertTrue(before > 0);
                    assertNull(page.atRow(100));
                    plot.previewZoom(2, null, true);
                    assertEquals(before, projectedY(plot, 86), .01f);
                    plot.previewZoom(3, page.atRow(20), false);
                    assertEquals(before, projectedY(plot, 86), .01f);
                    plot.previewZoom(2, null, true,
                            new AtomSpectraSpectrogramView.TimeAnchor(100, .5f, .5f, 90));
                    float preview = projectedY(plot, 86);
                    if (pause) assertEquals(before, preview, .01f);
                    else assertTrue("projected y=" + preview + ", before=" + before,
                            preview > before && preview < plot.getHeight() / 2f);
                    assertEquals("hit testing still uses the loaded page", before, plot.probeY(86), .01f);
                    plot.clearZoomPreview();
                    assertEquals(before, projectedY(plot, 86), .01f);
                });
            }
        } finally {
            state.compactGaps = compact;
            state.onNewRecording("");
        }
    }

    @Test public void pinchPreviewCountsPartialGroupsOnBothSidesOfPause() {
        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
        for (int part = 0; part < 2; part++) {
            data.addWindowSegment(Uri.EMPTY, 8, 0, "test");
            for (int i = 0; i < 45; i++)
                data.addDelta(new long[]{1, 0}, 1, (part * 60 + i + 1) * 1000L,
                        new double[]{0, 1}, RowTelemetry.EMPTY);
        }
        AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean compact = state.compactGaps;
        try {
            state.onNewRecording("");
            state.fitTime = false;
            state.sbin = 3;
            state.compactGaps = true;
            state.setSelection(page.atRow(0), page.atRow(0), page.atRow(0), page.atRow(0));
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                plot.layout(0, 0, 900, 1200);
                plot.renderSpectrogram(page, state, false);
                int pitch = plot.linePixels();
                assertEquals(31 * pitch, drawnBottom(plot));
                plot.previewZoom(2, page.atRow(44), true);
                assertEquals((23 + 1 + 23) * pitch, drawnBottom(plot));
            });
        } finally {
            state.compactGaps = compact;
            state.onNewRecording("");
        }
    }

    // Sample inside drawing: the hit-test grid is deliberately unchanged
    // until the background read commits.
    static float projectedY(AtomSpectraSpectrogramView plot, long row) {
        class PivotDraws extends Draws {
            float y = -1;
            @Override public void drawBitmap(Bitmap b, Rect src, Rect dst, Paint paint) {
                super.drawBitmap(b, src, dst, paint);
                y = plot.probeY(row);
            }
        }
        PivotDraws canvas = new PivotDraws();
        plot.draw(canvas);
        return canvas.y;
    }

    @Test public void contractionAfterHeightLossRestoresNativePitchAtFinger() throws Exception {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        File file = new File(app.getCacheDir(), "height-change-" + System.nanoTime() + ".aswf");
        model.clear();
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 2)) {
                for (int i = 0; i < 1600; i++) writer.write(new long[]{i, 1}, 1000000);
                writer.complete();
            }
            SpectrogramArchive archive = new SpectrogramArchive();
            CancellationToken token = new CancellationToken();
            archive.append(new SpectrogramArchive.Part(file, 8, token));
            model.replace(archive.window(0, 1600, token, ignored -> {}), archive, 0);
            state.onNewRecording(archive.id);
            state.fitTime = state.autoScroll = false;
            AtomSpectraSpectrogramData.Snapshot page = model.takeSnapshot();
            state.project(page);
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                plot.layout(0, 0, 800, 900);
                plot.renderSpectrogram(page, state, false);
                plot.setOnSpectrogramStateChangedListener(new AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener() {
                    @Override public void onRowSelectionChanged() {}
                    @Override public void onVisibleChannelsChanged(int start, int end) {}
                    @Override public void onTimePinch(int group, long focus, boolean overview,
                                                      AtomSpectraSpectrogramView.TimeAnchor point) {
                        fail("The native grouping must remain unchanged");
                    }
                });
                int height = plot.spectrogramPlotHeightPx(plot.getHeight());
                state.intervalBin = 1;
                state.intervalLines = plot.linesPerScreen() + 50;
                plot.centerOn(page.atRow(800));
                drawnBottom(plot);
                float y = .6f * height;
                long pivot = page.globalRow(plot.rowAt(y));
                assertTrue(pivot > 0);
                float before = projectedY(plot, pivot);
                pinch(plot, false, false, .19f, .22f, y / plot.getHeight(), () -> {}, () -> {});
                assertEquals(0, state.intervalLines);
                assertEquals(1, state.sbin);
                assertFalse(state.fitTime);
                assertEquals(40 * plot.linePixels(), projectedY(plot, pivot + 40) - projectedY(plot, pivot), 1);
                assertEquals(before, projectedY(plot, pivot), plot.linePixels());
                assertEquals(pivot, page.globalRow(plot.rowAt(projectedY(plot, pivot))));
            });
        } finally {
            model.clear();
            state.onNewRecording("");
            if (file.exists()) assertTrue(file.delete());
        }
    }

    @Test public void cancelVisibleIntervalPreviewThenReturnToNativePitchAtSameFocus() throws Exception {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        int previous = prefs.getInt(Constants.CONFIG.CONF_SPG_SBIN, 1);
        File file = new File(app.getCacheDir(), "cancel-interval-" + System.nanoTime() + ".aswf");
        model.clear();
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 2)) {
                for (int i = 0; i < 1600; i++) writer.write(new long[]{i, 1}, 1000000);
                writer.complete();
            }
            SpectrogramArchive archive = new SpectrogramArchive();
            CancellationToken token = new CancellationToken();
            archive.append(new SpectrogramArchive.Part(file, 8, token));
            model.replace(archive.window(0, 1600, token, ignored -> {}), archive, 0);
            state.onNewRecording(archive.id);
            state.fitTime = false;
            state.setSbin(1, prefs);
            state.resetVerticalScroll(false);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    int chrome = plot.getHeight() - plot.spectrogramPlotHeightPx(plot.getHeight());
                    int height = 600 * plot.linePixels();
                    plot.layout(0, 0, plot.getWidth(), chrome + height);
                    state.intervalBin = 1;
                    state.intervalLines = 540;
                    state.fitTime = state.autoScroll = false;
                    plot.centerOn(plot.getSnapshot().atRow(800));
                    drawnBottom(plot);
                    float focus = .5f * height / plot.getHeight();
                    long pivot = plot.getSnapshot().globalRow(plot.rowAt(height * .5f));
                    float before = projectedY(plot, pivot + 40);
                    float center = projectedY(plot, pivot);
                    assertEquals(40 * height / 540f, before - center, 1);
                    startPinch(plot, false, true, .10f, .22f, focus, focus, () -> {});
                    assertTrue("The gesture must already be visible before cancellation",
                            projectedY(plot, pivot + 40) - projectedY(plot, pivot) > 1.5f * (before - center));
                    long now = SystemClock.uptimeMillis();
                    MotionEvent cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL,
                            .4f * plot.getWidth(), .5f * height, 0);
                    try { plot.dispatchTouchEvent(cancel); } finally { cancel.recycle(); }
                    assertEquals(540, state.intervalLines);
                    assertEquals(before, projectedY(plot, pivot + 40), 1);
                    assertEquals(center, projectedY(plot, pivot), 1);

                    // Above touch slop, inside the scale dead zone. A cancelled preview
                    // must not leak its magnification into the next gesture.
                    pinch(plot, false, false, .21f, .22f, focus, () -> {}, () -> {});
                    assertEquals(540, state.intervalLines);
                    assertEquals(pivot, plot.getSnapshot().globalRow(plot.rowAt(height * .5f)));
                    assertEquals(before, projectedY(plot, pivot + 40), 1);

                    // A small contraction exceeds the native viewport but still rounds to bin 1.
                    pinch(plot, false, false, .17f, .22f, focus, () -> {}, () -> {});
                    assertEquals(0, state.intervalLines);
                    assertEquals(1, state.sbin);
                    assertFalse(state.fitTime);
                    assertEquals(40 * plot.linePixels(), projectedY(plot, pivot + 40) - projectedY(plot, pivot), 1);
                    assertEquals(center, projectedY(plot, pivot), plot.linePixels());
                    AtomSpectraSpectrogramView.SelectionBound hit = plot.rowAt(projectedY(plot, pivot));
                    assertEquals(pivot, plot.getSnapshot().globalRow(hit));
                    assertArrayEquals(new float[]{pivot, 1}, plot.getSnapshot().getSegments()
                            .get(hit.segmentIndex).getSpectrogram().get(hit.rowIndex), 0);
                });
            }
        } finally {
            model.clear();
            if (file.exists()) assertTrue(file.delete());
            state.onNewRecording("");
            state.setSbin(previous, prefs);
        }
    }

    @Test public void offCenterPinchKeepsSourceRowWhileWaitingForWiderPage() throws Exception {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        int previous = prefs.getInt(Constants.CONFIG.CONF_SPG_SBIN, 1);
        File file = new File(app.getCacheDir(), "pivot-" + System.nanoTime() + ".aswf");
        model.clear();
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 2)) {
                for (int i = 0; i < 12000; i++) writer.write(new long[]{1, i}, 5000000);
                writer.complete();
            }
            SpectrogramArchive archive = new SpectrogramArchive();
            CancellationToken token = new CancellationToken();
            archive.append(new SpectrogramArchive.Part(file, 8, token));
            model.replace(archive.window(5488, 1024, token, ignored -> {}), archive, 5488);
            state.onNewRecording(archive.id);
            state.fitTime = false;
            state.setSbin(1, prefs);
            state.resetVerticalScroll(false);
            long[] anchor = new long[1];
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    int chrome = plot.getHeight() - plot.spectrogramPlotHeightPx(plot.getHeight());
                    plot.getLayoutParams().height = chrome + 600 * plot.linePixels();
                    plot.layout(0, 0, plot.getWidth(), chrome + 600 * plot.linePixels());
                    int height = plot.spectrogramPlotHeightPx(plot.getHeight());
                    plot.centerOn(plot.getSnapshot().atRow(6000));
                    float y = height * .25f;
                    long row = plot.getSnapshot().globalRow(plot.rowAt(y));
                    anchor[0] = row;
                    float wide = .22f * height;
                    float pad = 28 * plot.getResources().getDisplayMetrics().density;
                    float narrow = ((2 * wide + pad) / 3 - pad) / 2;
                    assertEquals(600, plot.linesPerScreen());
                    Runnable check = () -> assertEquals(y, projectedY(plot, row), plot.linePixels());
                    pinch(plot, false, false, narrow / plot.getHeight(), wide / plot.getHeight(),
                            y / plot.getHeight(), check, check);
                });
                waitForStride(model, 3);
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    float y = plot.spectrogramPlotHeightPx(plot.getHeight()) * .25f;
                    long row = anchor[0];
                    assertEquals(y, plot.probeY(row), plot.linePixels());
                    assertEquals(row / 3 * 3, plot.getSnapshot().globalRow(plot.rowAt(y)));
                    // A small spread rounds back to the same group. Translation
                    // of the midpoint must survive that rounding.
                    float finger = y / plot.getHeight();
                    pinch(plot, false, true, .12f, .136f, finger, finger + .08f, () -> {}, () -> {});
                    assertEquals(3, state.sbin);
                    assertEquals(y + .08f * plot.getHeight(), plot.probeY(row), plot.linePixels());
                });
                // Start another spread before the overview arrives. Its DOWN
                // belongs to the preview, whose pitch differs from the fit.
                Runnable[] finish = new Runnable[1];
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    int height = plot.spectrogramPlotHeightPx(plot.getHeight());
                    float first = .30f * height, second = .40f * height;
                    long base = plot.getSnapshot().globalRow(plot.rowAt(first));
                    // 12000 rows / 600 lines = 20 rows per line in the overview.
                    anchor[0] = base + Math.round((second - first) * 20 / plot.linePixels());
                    float pad = 28 * plot.getResources().getDisplayMetrics().density;
                    float focus = second / plot.getHeight();
                    float narrow = .08f * height / plot.getHeight();
                    float wide = 2 * narrow + pad / (2 * plot.getHeight());
                    pinch(plot, false, false, .005f, .28f * height / plot.getHeight(),
                            first / plot.getHeight(), () -> {}, () -> {});
                    finish[0] = startPinch(plot, false, true, narrow, wide, focus, focus, () -> {});
                });
                waitForStride(model, 20);
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertEquals(.40f * plot.spectrogramPlotHeightPx(plot.getHeight()),
                            projectedY(plot, anchor[0]), 2 * plot.linePixels());
                    finish[0].run();
                });
                waitForStride(model, 10);
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertEquals(.40f * plot.spectrogramPlotHeightPx(plot.getHeight()),
                            plot.probeY(anchor[0]), 2 * plot.linePixels());
                    // Returning to a full overview needs another asynchronous page. A quick
                    // one-finger drag must take control of this page before it can be swapped.
                    float y = .4f * plot.spectrogramPlotHeightPx(plot.getHeight());
                    long before = plot.getSnapshot().globalRow(plot.rowAt(y));
                    pinch(plot, false, false, .01f, .29f, .4f, () -> {}, () -> {});
                    View status = a.findViewById(R.id.spgOverviewStatus);
                    assertEquals(View.VISIBLE, status.getVisibility());
                    long now = SystemClock.uptimeMillis();
                    float x = .5f * plot.getWidth();
                    int step = android.view.ViewConfiguration.get(a).getScaledTouchSlop() * 2;
                    int[] actions = {MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_MOVE,
                            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_CANCEL};
                    int[] dy = {0, 1, step, step * 3, step * 3};
                    for (int i = 0; i < actions.length; i++) {
                        MotionEvent e = MotionEvent.obtain(now, now + i * 18L, actions[i], x, y - dy[i], 0);
                        try { plot.dispatchTouchEvent(e); }
                        finally { e.recycle(); }
                        assertEquals(i < 2 ? View.VISIBLE : View.GONE, status.getVisibility());
                    }
                    assertFalse(state.fitTime);
                    assertEquals(10, state.sbin);
                    assertTrue("the drag must move the old page", plot.getSnapshot().globalRow(plot.rowAt(y)) > before);
                });
            }
        } finally {
            model.clear();
            file.delete();
            state.onNewRecording("");
            state.setSbin(previous, prefs);
        }
    }

    @Test public void shortLivePinchGroupsOnlyAfterReturningToNativePitch() throws Exception {
        liveTimePinch(120);
    }

    @Test public void longLivePinchStretchesRawRowsAtTheTail() throws Exception {
        liveTimePinch(360);
    }

    private void liveTimePinch(int rows) throws Exception {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        int previous = state.sbin;
        File file = SpectrogramStorage.newRecording(app);
        model.clear();
        try {
            model.startPart(app, new Spectrum(128), Uri.fromFile(file), "short", null);
            long[] row = new long[128];
            row[0] = 5;
            for (int i = 1; i <= rows; i++)
                model.addDelta(row, 1, i * 1000L, new double[]{0, 1}, RowTelemetry.EMPTY);
            state.onNewRecording(model.getRecordingId(), model.archive());
            state.setSbin(1, prefs);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    int pitch = plot.linePixels();
                    int chrome = plot.getHeight() - plot.spectrogramPlotHeightPx(plot.getHeight());
                    plot.layout(0, 0, plot.getWidth(), chrome + 180 * pitch);
                    int pivot = rows - 60;
                    if (rows > 180) plot.centerOn(plot.getSnapshot().atRow(rows - 1));
                    float focus = plot.probeY(pivot) / plot.getHeight();
                    assertTrue(focus > .18f && focus < .82f);
                    pinch(plot, false, true, .06f, .18f, focus, () -> {}, () -> {});
                    assertTrue("Ten raw rows must grow beyond their native pitch",
                            plot.probeY(pivot + 10) - plot.probeY(pivot) > 10 * pitch);
                    assertEquals(1, state.sbin);
                    assertEquals(pivot, plot.getSnapshot().globalRow(plot.rowAt(focus * plot.getHeight())));
                    if (rows > 180) return;
                    pinch(plot, false, false, .06f, .18f, focus, () -> {}, () -> {});
                    assertEquals(1, state.sbin);
                    assertEquals(10 * pitch, plot.probeY(pivot + 10) - plot.probeY(pivot), 1);
                    assertEquals("Reverse pinch must leave no residual row stretch", 0, state.intervalLines);
                    pinch(plot, false, false, .06f, .18f, focus, () -> {}, () -> {});
                    assertTrue("Second contraction must group live rows", state.sbin > 1);
                    assertEquals(plot.probeY(0), plot.probeY(1), 0);
                    assertEquals(120, plot.getSnapshot().totalRows());
                    assertEquals(119, plot.getSnapshot().globalRow(plot.getVisibleEndRow()));
                    pinch(plot, false, true, .06f, .18f, focus, () -> {}, () -> {});
                    assertEquals("Undo grouping before enlarging pixels", 1, state.sbin);
                    assertEquals(pitch, plot.probeY(pivot + 1) - plot.probeY(pivot), .01f);
                    assertEquals(0, state.intervalLines);
                });
            }
        } finally {
            model.clear();
            file.delete();
            state.onNewRecording("");
            state.setSbin(previous, prefs);
        }
    }

    @Test public void livePinchOnPauseKeepsBothEdgesThroughRepaint() throws Exception {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        int previous = state.sbin;
        boolean compact = state.compactGaps;
        File first = SpectrogramStorage.newRecording(app), last = SpectrogramStorage.newRecording(app);
        model.clear();
        try {
            for (int part = 0; part < 2; part++) {
                model.startPart(app, new Spectrum(128), Uri.fromFile(part == 0 ? first : last),
                        "live", part == 0 ? null : model.getRecordingId());
                for (int i = 1; i <= 18; i++)
                    model.addDelta(new long[128], 1, (part * 23 + i) * 1000L, new double[]{0, 1}, RowTelemetry.EMPTY);
            }
            state.onNewRecording(model.getRecordingId(), model.archive());
            state.setSbin(1, prefs);
            state.compactGaps = false;
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    int pitch = plot.linePixels();
                    int chrome = plot.getHeight() - plot.spectrogramPlotHeightPx(plot.getHeight());
                    plot.layout(0, 0, plot.getWidth(), chrome + 110 * pitch);
                    float middle = (plot.probeY(17) + plot.probeY(18)) / 2;
                    float gap = plot.probeY(18) - plot.probeY(17) - pitch;
                    assertTrue(gap > pitch);
                    assertNull(plot.rowAt(middle));
                    float focus = middle / plot.getHeight();
                    float wide = .08f + testDp(28) * .5f / plot.getHeight();
                    pinch(plot, false, true, .04f, wide, focus, () -> {
                        assertEquals(middle, (projectedY(plot, 17) + projectedY(plot, 18)) / 2, 1);
                    }, () -> {});
                    assertEquals(middle, (plot.probeY(17) + plot.probeY(18)) / 2, 1);
                    assertEquals(gap + 2 * pitch, plot.probeY(18) - plot.probeY(17), 1);
                    assertEquals(18, plot.getSnapshot().globalRow(plot.rowAt(plot.probeY(18))));
                    float translated = (middle + 34 * pitch) / plot.getHeight();
                    float wider = .10f + testDp(28) * .125f / plot.getHeight();
                    pinch(plot, false, true, .08f, wider, focus, translated, () -> {}, () -> {});
                    assertEquals(middle + 34 * pitch, (plot.probeY(17) + plot.probeY(18)) / 2, 1);
                    float edge = plot.probeY(35);
                    assertTrue(edge > 0 && state.autoScroll);
                    a.publishPage(-1, 0);
                    assertEquals(edge, plot.probeY(35), 1);
                    model.addDelta(new long[128], 1, 42000L, new double[]{0, 1}, RowTelemetry.EMPTY);
                    a.publishPage(-1, 0);
                    assertEquals(edge, plot.probeY(35), 1);
                    assertTrue(plot.probeY(36) > edge);
                });
            }
        } finally {
            model.clear();
            first.delete();
            last.delete();
            state.onNewRecording("");
            state.compactGaps = compact;
            state.setSbin(previous, prefs);
        }
    }

    @Test public void manualGroupingLeavesRoomForIncomingRowsAtNativePitch() throws Exception {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        int previous = prefs.getInt(Constants.CONFIG.CONF_SPG_SBIN, 1);
        File file = SpectrogramStorage.newRecording(app);
        model.clear();
        try {
            model.startPart(app, new Spectrum(128), Uri.fromFile(file), "group", null);
            long[] row = new long[128];
            row[12] = 8;
            for (int i = 1; i <= 300; i++)
                model.addDelta(row, 5, i * 5000L, new double[]{0, 1}, RowTelemetry.EMPTY);
            state.onNewRecording(model.getRecordingId(), model.archive());
            state.setSbin(1, prefs);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    int pitch = plot.linePixels();
                    int chrome = plot.getHeight() - plot.spectrogramPlotHeightPx(plot.getHeight());
                    plot.layout(0, 0, plot.getWidth(), chrome + 600 * pitch);
                    assertEquals(600, plot.linesPerScreen());
                    assertEquals(300 * pitch, drawnBottom(plot));
                    a.applySpectrumBin(2);
                    assertEquals(150 * pitch, drawnBottom(plot));
                    a.applySpectrumBin(3);
                    assertEquals(100 * pitch, drawnBottom(plot));
                    assertEquals(299, plot.getSnapshot().globalRow(plot.getVisibleEndRow()));
                    assertEquals(99.5f * pitch, plot.probeY(299), .01f);
                    assertNull(plot.rowAt(100 * pitch));
                    float focus = 48.5f * pitch / plot.getHeight();
                    // The centre of the group 144..146 corresponds to raw row 145.
                    float wide = .045f + testDp(28) / (float) plot.getHeight();
                    pinch(plot, false, true, .015f, wide, focus, () -> {}, () -> {});
                    assertTrue(drawnBottom(plot) > 100 * pitch);
                    assertEquals(1, state.sbin);
                    assertEquals(145, plot.getSnapshot().globalRow(plot.rowAt(48.5f * pitch)));
                    assertEquals(pitch, plot.probeY(146) - plot.probeY(145), .01f);
                    pinch(plot, false, false, .015f, wide, focus, () -> {}, () -> {});
                    assertEquals(100 * pitch, drawnBottom(plot), 1);
                    assertEquals(3, state.sbin);
                    assertEquals(144, plot.getSnapshot().globalRow(plot.rowAt(48.5f * pitch)));
                    pinch(plot, false, true, .015f, wide, focus, () -> {}, () -> {});
                    a.applySpectrumBin(3);
                    a.publishPage(0, 0);
                    assertEquals(100 * pitch, drawnBottom(plot));
                    for (int i = 301; i <= 304; i++) {
                        model.addDelta(row, 5, i * 5000L, new double[]{0, 1}, RowTelemetry.EMPTY);
                        a.publishPage(0, 0);
                        assertEquals(((i + 2) / 3) * pitch, drawnBottom(plot));
                        assertEquals(i - 1, plot.getSnapshot().globalRow(plot.getVisibleEndRow()));
                    }
                    a.applySpectrumBin(1);
                    assertEquals(304 * pitch, drawnBottom(plot));
                    state.fitTime = true;
                    a.publishPage(0, 0);
                    assertEquals(600 * pitch, drawnBottom(plot));
                    a.applySpectrumBin(1);
                    assertEquals(304 * pitch, drawnBottom(plot));
                    a.applySpectrumBin(3);
                    for (int i = 305; i <= 600; i++)
                        model.addDelta(row, 5, i * 5000L, new double[]{0, 1}, RowTelemetry.EMPTY);
                    a.publishPage(0, 0);
                    // Below the data, the last edge stays put while the rows grow upwards.
                    int bottom = drawnBottom(plot);
                    assertNull(plot.rowAt(.35f * plot.getHeight()));
                    pinch(plot, false, true, () -> assertEquals(bottom, drawnBottom(plot), 1), () -> {});
                    assertEquals(bottom, drawnBottom(plot), 1);
                    assertEquals(1, state.sbin);
                    assertEquals(pitch, plot.probeY(599) - plot.probeY(598), .01f);
                    pinch(plot, false, true, () -> assertEquals(bottom, drawnBottom(plot), 1), () -> {});
                    assertEquals(bottom, drawnBottom(plot), 1);
                    float zoomed = (plot.probeY(599) - plot.probeY(550)) / 49;
                    assertTrue(zoomed > pitch && zoomed < 3 * pitch);
                    model.addDelta(row, 5, 601 * 5000L, new double[]{0, 1}, RowTelemetry.EMPTY);
                    a.publishPage(-1, 0); // Live append, without an explicit seek to row zero.
                    assertEquals(zoomed, plot.probeY(600) - plot.probeY(599), 1);
                    assertEquals(bottom + zoomed, drawnBottom(plot), 1);
                    pinch(plot, false, () -> {}, () -> {});
                    assertEquals(1, state.sbin);
                    assertEquals(pitch, plot.probeY(600) - plot.probeY(599), 1);
                    a.applySpectrumBin(3);
                    a.publishPage(0, 0);
                    assertEquals(201 * pitch, plot.probeY(600) - plot.probeY(0) + pitch, 1);
                    // Finish the last group, then append one row past the bottom.
                    // A negative center follows the normal live update path.
                    plot.layout(0, 0, plot.getWidth(), chrome + 201 * pitch);
                    for (int i = 602; i <= 604; i++) {
                        model.addDelta(row, 5, i * 5000L, new double[]{0, 1}, RowTelemetry.EMPTY);
                        a.publishPage(-1, 0);
                        assertEquals(i == 604 ? 3 : 0, plot.getSnapshot().globalRow(plot.getVisibleStartRow()));
                        assertEquals(i - 1, plot.getSnapshot().globalRow(plot.getVisibleEndRow()));
                    }
                });
            }
        } finally {
            model.clear();
            file.delete();
            state.onNewRecording("");
            state.setSbin(previous, prefs);
        }
    }

    private static void waitForStride(AtomSpectraSpectrogramData model, int stride) {
        long deadline = SystemClock.elapsedRealtime() + 5000;
        while (model.takeSnapshot().stride() != stride && SystemClock.elapsedRealtime() < deadline)
            SystemClock.sleep(20);
        assertEquals(stride, model.takeSnapshot().stride());
    }

    @Test public void fileOverviewFillsPlotButManualGroupingSurvivesRecreation() throws Exception {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        int previous = prefs.getInt(Constants.CONFIG.CONF_SPG_SBIN, 1);
        File file = new File(app.getCacheDir(), "group-" + System.nanoTime() + ".aswf");
        model.clear();
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 2)) {
                for (int i = 0; i < 91; i++) writer.write(new long[]{1, i}, 5000000);
                writer.complete();
            }
            SpectrogramArchive archive = new SpectrogramArchive();
            CancellationToken token = new CancellationToken();
            archive.append(new SpectrogramArchive.Part(file, 8, token));
            model.replace(archive.window(0, 91, token, ignored -> {}), archive, 0);
            state.onNewRecording(archive.id);
            state.setSbin(1, prefs);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertEquals(plot.spectrogramPlotHeightPx(plot.getHeight()), drawnBottom(plot));
                    a.applySpectrumBin(2);
                });
                waitForStride(model, 2);
                for (int pass = 0; pass < 2; pass++) {
                    if (pass == 1) screen.recreate();
                    screen.onActivity(a -> {
                        AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                        assertEquals(2, state.sbin);
                        assertFalse(state.fitTime);
                        int height = plot.spectrogramPlotHeightPx(plot.getHeight());
                        int pitch = height / plot.linesPerScreen();
                        assertEquals(46 * pitch, drawnBottom(plot));
                        assertEquals(90, plot.getSnapshot().globalRow(plot.rowAt(46 * pitch - 1)));
                        assertNull(plot.rowAt(46 * pitch));
                    });
                }
                archive.clearLevels();
                screen.onActivity(a -> a.applySpectrumBin(3));
                waitForStride(model, 3);
                // The preview and the exact ×2 page must both hold the ×3 row under the fingers.
                long[] anchor = new long[1];
                float[] focusY = new float[1];
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    int pitch = plot.linePixels();
                    int chrome = plot.getHeight() - plot.spectrogramPlotHeightPx(plot.getHeight());
                    plot.layout(0, 0, plot.getWidth(), chrome + 60 * pitch);
                    assertEquals(31 * pitch, drawnBottom(plot));
                    // At 320 dpi the footer makes 35% of the view fall below all 31 groups.
                    focusY[0] = 24.5f * pitch;
                    assertNotNull(plot.rowAt(focusY[0]));
                    anchor[0] = plot.getSnapshot().globalRow(plot.rowAt(focusY[0]));
                    pinch(plot, false, true, .14f, .22f, focusY[0] / plot.getHeight(), () -> {}, () ->
                            assertEquals(focusY[0], projectedY(plot, anchor[0]), pitch));
                });
                waitForStride(model, 2);
                // On a smaller plot an explicit 84-row interval uses 42 pairs.
                // Spreading should now request individual rows from the file.
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    int chrome = plot.getHeight() - plot.spectrogramPlotHeightPx(plot.getHeight());
                    assertEquals(focusY[0], plot.probeY(anchor[0]), plot.linePixels());
                    // The provisional bitmap may still be fading over the exact grid.
                    assertEquals(2, plot.getSnapshot().stride());
                    float last = plot.probeY(90);
                    assertEquals(90, plot.getSnapshot().globalRow(plot.rowAt(last)));
                    assertNull(plot.rowAt(last + plot.linePixels()));
                    state.intervalBin = 2;
                    state.intervalLines = 42;
                    plot.layout(0, 0, plot.getWidth(), chrome + 60 * plot.linePixels());
                    assertEquals(60, plot.linesPerScreen());
                    plot.centerOn(plot.getSnapshot().atRow(42));
                    pinch(plot, false, true, () -> {}, () -> {});
                });
                waitForStride(model, 1);
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    int chrome = plot.getHeight() - plot.spectrogramPlotHeightPx(plot.getHeight());
                    plot.layout(0, 0, plot.getWidth(), chrome + 60 * plot.linePixels());
                    pinch(plot, false, () -> {}, () -> {});
                    // The overview can group the existing raw page in memory.
                    assertTrue(state.fitTime);
                    assertEquals(2, state.sbin);
                    assertEquals(90, plot.getSnapshot().globalRow(plot.getVisibleEndRow()));
                    assertEquals(plot.spectrogramPlotHeightPx(plot.getHeight()), drawnBottom(plot));
                });
            }
        } finally {
            model.clear();
            file.delete();
            state.onNewRecording("");
            state.setSbin(previous, prefs);
        }
    }

    @Test public void shortLiveIntervalPinchesBackToNativePitchAndInAgain() throws Exception {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        int previous = prefs.getInt(Constants.CONFIG.CONF_SPG_SBIN, 1);
        File file = SpectrogramStorage.newRecording(app);
        model.clear();
        try {
            model.startPart(app, new Spectrum(128), Uri.fromFile(file), "short", null);
            long[] row = new long[128];
            row[12] = 8;
            for (int i = 1; i <= 48; i++)
                model.addDelta(row, 10, i * 10000L, new double[]{0, 1}, RowTelemetry.EMPTY);
            state.onNewRecording(model.getRecordingId(), model.archive());
            state.setSbin(1, prefs);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    int nativeBottom = drawnBottom(plot), height = plot.spectrogramPlotHeightPx(plot.getHeight());
                    assertEquals(48 * plot.linePixels(), nativeBottom);
                    // Same held page and viewport as a manually selected five-minute interval.
                    model.hold(plot.getSnapshot());
                    state.fitTime = state.autoScroll = false;
                    state.intervalBin = 1;
                    state.intervalLines = 30;
                    plot.centerOn(plot.getSnapshot().atRow(15));
                    assertEquals(height, drawnBottom(plot));
                    for (int i = 49; i <= 90; i++)
                        model.addDelta(row, 10, i * 10000L, new double[]{0, 1}, RowTelemetry.EMPTY);
                    a.publishPage(15, 0);
                    assertEquals(29, plot.getSnapshot().globalRow(plot.getVisibleEndRow()));
                    float y = .35f * plot.getHeight();
                    long pivot = plot.getSnapshot().globalRow(plot.rowAt(y));
                    pinch(plot, false, () -> assertTrue("Preview can shrink below full height",
                            drawnBottom(plot) < height), () -> {});
                    // The newly exposed area must contain data, without jumping to the tail.
                    assertTrue(state.intervalLines > 48 && state.intervalLines < 90);
                    assertEquals(0, plot.getSnapshot().globalRow(plot.getVisibleStartRow()));
                    assertEquals(pivot, plot.getSnapshot().globalRow(plot.rowAt(y)));
                    assertNull(plot.rowAt(0));
                    assertTrue(plot.getSnapshot().globalRow(plot.getVisibleEndRow()) >= 48);
                    assertFalse(model.followsTail());
                    for (int i = 0; i < 4 && state.intervalLines != 0; i++)
                        pinch(plot, false, () -> {}, () -> {});
                    assertEquals(0, state.intervalLines);
                    assertEquals(1, state.sbin);
                    assertTrue(model.followsTail());
                    int fullBottom = 90 * nativeBottom / 48;
                    assertEquals(pivot, plot.getSnapshot().globalRow(plot.rowAt(y)));
                    assertEquals(fullBottom, plot.probeY(89) - plot.probeY(0) + plot.linePixels(), 1);
                    assertEquals(89, plot.getSnapshot().globalRow(plot.rowAt(drawnBottom(plot) - 1)));
                    assertNull(plot.rowAt(drawnBottom(plot) + 1));
                    float beforeAppend = plot.probeY(pivot);
                    model.addDelta(row, 10, 910000L, new double[]{0, 1}, RowTelemetry.EMPTY);
                    a.publishPage(-1, 0);
                    assertEquals(beforeAppend, plot.probeY(pivot), .01f);
                    assertEquals(90, plot.getSnapshot().globalRow(plot.getVisibleEndRow()));
                    // Filling the bottom consumes only the necessary top margin.
                    int count = plot.linesPerScreen() - Math.round(plot.probeY(0) / plot.linePixels()) + 3;
                    for (int i = 92; i <= count; i++)
                        model.addDelta(row, 10, i * 10000L, new double[]{0, 1}, RowTelemetry.EMPTY);
                    a.publishPage(-1, 0);
                    assertEquals(count - 1, plot.getSnapshot().globalRow(plot.getVisibleEndRow()));
                    assertTrue(state.autoScroll);
                    assertTrue(plot.probeY(0) > 0);
                    pinch(plot, false, true, () -> {}, () -> {});
                    assertTrue(drawnBottom(plot) > fullBottom);
                    assertEquals(1, state.sbin);
                });
            }
        } finally {
            model.clear();
            file.delete();
            state.onNewRecording("");
            state.setSbin(previous, prefs);
            state.loadFromPreferences(prefs);
        }
    }

    @Test public void fadeKeepsBothHalvesWhenTilesExceedBudget() {
        Bitmap old = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
        old.eraseColor(0xffffffff);
        Rect src = new Rect(0, 0, 1, 1);
        for (int budget : new int[]{1, 2}) {
            SpectrogramZoomFade fade = new SpectrogramZoomFade();
            fade.capture(budget, 10, 0, 1000, 2);
            fade.remember(old, src, new Rect(10, 0, 510, 2));
            fade.remember(old, src, new Rect(510, 0, 1010, 2));
            fade.commit();
            Bitmap result = Bitmap.createBitmap(1010, 2, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(result);
            for (int ms : new int[]{0, 80, 161}) {
                result.eraseColor(0xff000000);
                assertEquals(ms < 160, fade.draw(canvas, 10000 + ms));
                int expected = ms == 0 ? 255 : ms == 80 ? 128 : 0;
                assertEquals(expected, result.getPixel(40, 1) & 255, 1);
                assertEquals(expected, result.getPixel(970, 1) & 255, 1);
                assertEquals(0xff000000, result.getPixel(5, 1));
            }
        }
    }

    @Test public void emptyProjectionDoesNotStartFade() {
        Bitmap result = Bitmap.createBitmap(40, 4, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(result);
        SpectrogramZoomFade fade = new SpectrogramZoomFade();
        fade.capture(2, 0, 0, 32, 4);
        fade.commit();
        for (long now : new long[]{10000, 10160}) {
            result.eraseColor(0xff102030);
            assertFalse("empty projection must not start a fade", fade.draw(canvas, now));
            assertEquals(0xff102030, result.getPixel(16, 2));
        }
    }

    @Test public void fadeClearAndUncommittedCaptureDiscardTheOverlay() {
        Bitmap white = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
        white.eraseColor(0xffffffff);
        Bitmap red = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
        red.eraseColor(0xffff0000);
        Rect src = new Rect(0, 0, 1, 1);
        int background = 0xff102030;
        Bitmap result = Bitmap.createBitmap(64, 4, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(result);
        SpectrogramZoomFade fade = new SpectrogramZoomFade();

        fade.remember(red, src, new Rect(0, 0, 32, 4));
        fade.capture(4, 0, 0, 64, 4);
        fade.remember(white, src, new Rect(0, 0, 64, 4));
        fade.commit();
        fade.remember(red, src, new Rect(0, 0, 32, 4));
        result.eraseColor(background);
        assertTrue(fade.draw(canvas, 10000));
        assertEquals(0xffffffff, result.getPixel(16, 2));
        assertEquals(0xffffffff, result.getPixel(48, 2));

        result.eraseColor(background);
        fade.clear();
        fade.commit();
        assertFalse(fade.draw(canvas, 10001));
        assertEquals(background, result.getPixel(16, 2));

        fade.capture(4, 0, 0, 64, 4);
        fade.remember(white, src, new Rect(0, 0, 64, 4));
        result.eraseColor(background);
        assertFalse(fade.draw(canvas, 10002));
        assertEquals(background, result.getPixel(16, 2));
        fade.commit();
        assertFalse(fade.draw(canvas, 10003));
        assertEquals(background, result.getPixel(16, 2));
    }

    @Test public void fadeRepeatedOverflowWithNewBoundsDropsOldPixelsAndExpires() {
        Rect src = new Rect(0, 0, 1, 1);
        Bitmap red = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
        red.eraseColor(0xffff0000);
        Bitmap green = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
        green.eraseColor(0xff00c000);
        Bitmap blue = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
        blue.eraseColor(0xff0000ff);
        Bitmap yellow = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
        yellow.eraseColor(0xffffff00);
        int background = 0xff101010;
        Bitmap result = Bitmap.createBitmap(640, 40, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(result);
        SpectrogramZoomFade fade = new SpectrogramZoomFade();

        fade.capture(1, 10, 2, 400, 6);
        fade.remember(red, src, new Rect(10, 2, 210, 8));
        fade.remember(red, src, new Rect(210, 2, 410, 8));
        fade.commit();
        result.eraseColor(background);
        assertTrue(fade.draw(canvas, 10000));
        assertEquals(0xffff0000, result.getPixel(100, 5));
        assertEquals(background, result.getPixel(500, 5));

        fade.capture(1, 30, 12, 600, 16);
        fade.remember(green, src, new Rect(30, 12, 170, 28));
        fade.remember(blue, src, new Rect(210, 12, 350, 28));
        fade.remember(yellow, src, new Rect(390, 12, 510, 28));
        fade.commit();
        result.eraseColor(background);
        assertTrue(fade.draw(canvas, 20000));
        assertEquals(0xff00c000, result.getPixel(100, 20));
        assertEquals(0xff0000ff, result.getPixel(280, 20));
        assertEquals(0xffffff00, result.getPixel(450, 20));
        assertEquals(background, result.getPixel(190, 20));
        assertEquals(background, result.getPixel(370, 20));
        assertEquals(background, result.getPixel(560, 20));
        assertEquals(background, result.getPixel(100, 5));

        result.eraseColor(background);
        assertTrue(fade.draw(canvas, 20000 + 159));
        result.eraseColor(background);
        assertFalse(fade.draw(canvas, 20000 + 160));
        assertEquals(background, result.getPixel(100, 20));
        assertEquals(background, result.getPixel(280, 20));
        assertEquals(background, result.getPixel(450, 20));
        assertFalse(fade.draw(canvas, 25000));
        assertEquals(background, result.getPixel(100, 20));
    }

    @Test public void previewAndFullscreenMarkTheMeasuredChannel() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            for (boolean full : new boolean[]{false, true}) {
                AtomSpectraSpectrogramPreviewView view = new AtomSpectraSpectrogramPreviewView(app);
                view.layout(0, 0, 840, 420);
                view.setInteractive(full);
                view.setOnClickListener(v -> view.inspectPoint());
                double[] counts = new double[16];
                counts[6] = 42;
                view.setSpectra(null, counts, null, null);
                if (full) view.restoreZoom(2, 16, 9, 1);
                else view.setVisibleChannelRange(2, 10);
                view.performClick();
                view.setSpectra(null, counts.clone(), null, null);
                Draws canvas = new Draws();
                view.draw(canvas);
                assertTrue(canvas.reading, canvas.reading.startsWith("6 ") && canvas.reading.contains("42 "));
                assertTrue(canvas.cursor > 420 && canvas.cursor < 520);
                view.showStatus("Loading");
                Draws empty = new Draws();
                view.draw(empty);
                assertEquals(-1, empty.cursor, 0);
            }
        });
    }

    private static int testDp(float value) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                Resources.getSystem().getDisplayMetrics());
    }

    private static void assertBound(AtomSpectraSpectrogramView.SelectionBound bound, int segment, int row) {
        assertNotNull(bound);
        assertEquals(segment, bound.segmentIndex);
        assertEquals(row, bound.rowIndex);
    }

    private static AtomSpectraSpectrogramData pausedData(int... rowsPerSegment) {
        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
        long timestamp = 10000L;
        for (int rows : rowsPerSegment) {
            data.addWindowSegment(Uri.EMPTY, 8, 0, "test");
            for (int i = 0; i < rows; i++) {
                data.addDelta(new long[]{1, 0}, 1, timestamp, new double[]{0, 1}, RowTelemetry.EMPTY);
                timestamp += 1000L;
            }
            timestamp += 60000L;
        }
        return data;
    }

    private static void sliceTouch(AtomSpectraSpectrogramView plot, long down, int action, float y) {
        MotionEvent event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 400, y, 0);
        try { assertTrue(plot.dispatchTouchEvent(event)); }
        finally { event.recycle(); }
    }

    @Test public void sliceAtFooterAndZoomPreviewNeverCommitAPhantomRow() {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean fit = state.fitTime, channels = state.fitChannels, auto = state.autoScroll;
        boolean preview = state.previewVisible;
        int charts = state.chartMask, bin = state.sbin;
        SpectrogramArchive archive = new SpectrogramArchive();
        archive.append(new SpectrogramArchive.Part(new File(app.getCacheDir(), "footer.aswf"), "test", 2, 1600));
        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
        data.replace(pausedData(1600), archive, 0);
        AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
        try {
            state.onNewRecording(archive.id);
            state.previewVisible = state.autoScroll = state.fitTime = false;
            state.chartMask = 0;
            state.sbin = 1;
            state.fitChannels = true;
            state.project(page);
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                plot.layout(0, 0, 900, 900);
                plot.renderSpectrogram(page, state, false);
                int bottom = plot.spectrogramPlotHeightPx(plot.getHeight());
                assertNull(plot.rowAt(-1));
                assertNull(plot.rowAt(bottom));
                assertFalse(plot.isTouchInContentArea(400, -1));
                assertFalse(plot.isTouchInContentArea(400, bottom + 1));
                assertTrue(plot.isTouchInContentArea(400, bottom));
                plot.armSlice(false);
                long down = SystemClock.uptimeMillis();
                sliceTouch(plot, down, MotionEvent.ACTION_DOWN, bottom);
                assertFalse(plot.drawingSlice());
                sliceTouch(plot, down, MotionEvent.ACTION_CANCEL, bottom);
                assertFalse(state.fgSelected);

                long row = page.globalRow(plot.rowAt(350));
                assertTrue(row >= 0);
                plot.armSlice(false);
                down = SystemClock.uptimeMillis();
                sliceTouch(plot, down, MotionEvent.ACTION_DOWN, 350);
                assertTrue(plot.drawingSlice());
                assertEquals(row, plot.sliceFirst());
                plot.draw(new Draws());
                plot.previewZoom(4, page.atRow(row), false);
                assertNull(plot.rowAt(350));
                sliceTouch(plot, down, MotionEvent.ACTION_CANCEL, 350);
                plot.clearZoomPreview();
                assertEquals(row, page.globalRow(plot.rowAt(350)));
                assertFalse(plot.drawingSlice());
                assertFalse(state.fgSelected);
            });
        } finally {
            state.onNewRecording("");
            state.previewVisible = preview;
            state.autoScroll = auto;
            state.fitTime = fit;
            state.fitChannels = channels;
            state.chartMask = charts;
            state.sbin = bin;
        }
    }

    @Test public void fractionalBottomPixelCannotSelectTheNextInvisibleGroup() {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean fit = state.fitTime, channels = state.fitChannels, auto = state.autoScroll;
        int charts = state.chartMask, bin = state.sbin;
        try {
            AtomSpectraSpectrogramData.Snapshot page = pausedData(600).takeSnapshot();
            state.onNewRecording("");
            state.fitTime = state.autoScroll = false;
            state.chartMask = 0;
            state.setSelection(page.atRow(0), page.atRow(0), page.atRow(0), page.atRow(0));
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                plot.layout(0, 0, 900, 900);
                plot.renderSpectrogram(page, state, false);
                int footer = 900 - plot.spectrogramPlotHeightPx(900);
                plot.layout(0, 0, 900, footer + 110);
                state.intervalBin = 1;
                state.intervalLines = 30;
                plot.renderSpectrogram(page, state, false);
                plot.alignTop(page.atRow(1));
                assertEquals(3, plot.linePixels());
                assertEquals(1, plot.getVisibleStartRow().rowIndex);
                assertEquals(30, plot.getVisibleEndRow().rowIndex);
                // The one-row offset rounds to four physical pixels at a 110/30 pitch.
                assertEquals(30, plot.rowAt(109f).rowIndex);
                assertNull(plot.rowAt(109.75f));
            });
        } finally {
            state.onNewRecording("");
            state.fitTime = fit;
            state.fitChannels = channels;
            state.autoScroll = auto;
            state.chartMask = charts;
            state.sbin = bin;
        }
    }

    @Test public void overviewAnchorsRespectBothEdgesAndPreservePauseRows() {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean fit = state.fitTime, channels = state.fitChannels, auto = state.autoScroll;
        boolean compact = state.compactGaps;
        int charts = state.chartMask, bin = state.sbin;
        try {
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(new File(app.getCacheDir(), "first"), "A", 2, 63));
            archive.append(new SpectrogramArchive.Part(new File(app.getCacheDir(), "second"), "B", 2, 63));
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.replace(pausedData(63, 63), archive, 0);
            AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
            state.onNewRecording(archive.id);
            state.compactGaps = state.autoScroll = false;
            state.chartMask = 0;
            state.project(page);
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                plot.layout(0, 0, 900, 1237);
                for (int row : new int[]{0, 125, 126}) {
                    float edge = row == 0 ? 0f : 1f;
                    state.fitPoint = new AtomSpectraSpectrogramView.TimeAnchor(row, edge, edge);
                    plot.renderSpectrogram(page, state, false);
                    plot.draw(new Draws());
                    assertEquals(0, page.globalRow(plot.getVisibleStartRow()));
                    assertEquals(125, page.globalRow(plot.getVisibleEndRow()));
                    float y = (plot.probeY(62) + plot.probeY(63)) / 2;
                    assertTrue(y > plot.probeY(62) && y < plot.probeY(63));
                    assertNull(plot.rowAt(y));
                }
            });
        } finally {
            state.onNewRecording("");
            state.fitTime = fit;
            state.fitChannels = channels;
            state.autoScroll = auto;
            state.compactGaps = compact;
            state.chartMask = charts;
            state.sbin = bin;
        }
    }

    @Test public void axisOmitsLabelsWhenStepUnderflowsOverflowsOrLeftEnergyIsInfinite() {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean fit = state.fitTime, channels = state.fitChannels;
        int charts = state.chartMask, bin = state.sbin, cp = state.cbinPortrait, cl = state.cbinLandscape;
        try {
            state.onNewRecording("");
            state.fitTime = false;
            state.chartMask = 0;
            state.cbinPortrait = state.cbinLandscape = 1;
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                double m = Double.MAX_VALUE;
                for (double[] grid : new double[][]{{0, Double.MIN_VALUE}, {0, 1.6e308}, {0, -m, m / 8}}) {
                    boolean cropped = grid.length == 3;
                    AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
                    data.addWindowSegment(Uri.EMPTY, 8, 0, "extreme-axis");
                    data.addDelta(new long[cropped ? 9 : 2], 1, 1000, grid, RowTelemetry.EMPTY);
                    AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
                    state.setSelection(page.atRow(0), page.atRow(0), page.atRow(0), page.atRow(0));
                    AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                    int left = 0;
                    plot.layout(0, 0, 900, 600);
                    while (left < 900 && !plot.isTouchInContentArea(left, 1)) left++;
                    assertTrue(left < 900);
                    state.fitChannels = !cropped;
                    state.horizontalOffsetPx = cropped ? 2 * plot.linePixels() : 0;
                    plot.layout(0, 0, left + (cropped ? 7 * plot.linePixels() : testDp(40)), 600);
                    plot.renderSpectrogram(page, state, false);
                    assertEquals(cropped ? 2 : 0, plot.getVisibleStartChannel());
                    assertEquals(cropped ? 8 : 1, plot.getVisibleEndChannel());
                    if (cropped) {
                        assertEquals(Double.NEGATIVE_INFINITY, page.channelToEnergy(0, 0, 2), 0);
                        assertEquals(0, page.channelToEnergy(0, 0, 8), 0);
                    }
                    AxisDraws canvas = new AxisDraws(plot.spectrogramPlotHeightPx(600), app.getString(R.string.spg_kev));
                    plot.draw(canvas);
                    assertEquals(0, canvas.ticks);
                    assertEquals(0, canvas.numeric);
                    assertNull(canvas.unit);
                    assertEquals(0, plot.rowAt(0).rowIndex);
                }
            });
        } finally {
            state.onNewRecording("");
            state.fitTime = fit;
            state.fitChannels = channels;
            state.chartMask = charts;
            state.sbin = bin;
            state.cbinPortrait = cp;
            state.cbinLandscape = cl;
        }
    }

    @Test public void rateOverflowBlacksOutOnlyTheUnrepresentableTileCell() {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean fit = state.fitTime, channels = state.fitChannels, hide = state.hideLast;
        int charts = state.chartMask, bin = state.sbin;
        try {
            state.onNewRecording("");
            state.fitTime = state.hideLast = false;
            state.chartMask = 0;
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.addWindowSegment(Uri.EMPTY, 8, 0, "extreme-rate");
            data.addDelta(new long[]{10, 1}, 1e-38, 1000, new double[]{0, 1}, RowTelemetry.EMPTY);
            AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
            state.setSelection(page.atRow(0), page.atRow(0), page.atRow(0), page.atRow(0));
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                plot.layout(0, 0, 900, 600);
                plot.renderSpectrogram(page, state, false);
                class Pixels extends Draws {
                    int calls;
                    @Override public void drawBitmap(Bitmap b, Rect src, Rect dst, Paint p) {
                        if (src.width() != 2 || src.height() != 1) return;
                        calls++;
                        assertEquals(android.graphics.Color.BLACK, b.getPixel(src.left, src.top));
                        assertNotEquals(android.graphics.Color.BLACK, b.getPixel(src.left + 1, src.top));
                    }
                }
                Pixels pixels = new Pixels();
                plot.draw(pixels);
                assertEquals(1, pixels.calls);
            });
        } finally {
            state.onNewRecording("");
            state.fitTime = fit;
            state.fitChannels = channels;
            state.hideLast = hide;
            state.chartMask = charts;
            state.sbin = bin;
        }
    }

    @Test public void resizingReusedLevelKeepsCenterAndDropsCachedPitchOnPartialPage() {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean fit = state.fitTime, channels = state.fitChannels, auto = state.autoScroll;
        boolean preview = state.previewVisible;
        int charts = state.chartMask, bin = state.sbin;
        try {
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(new File(app.getCacheDir(), "level"), "cached", 2, 3600));
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.replace(pausedData(3600), archive, 0);
            AtomSpectraSpectrogramData.Snapshot full = data.takeSnapshot();
            data.replace(pausedData(1800), archive, 0);
            AtomSpectraSpectrogramData.Snapshot part = data.takeSnapshot();
            state.onNewRecording(archive.id);
            state.previewVisible = state.autoScroll = state.fitTime = false;
            state.chartMask = 0;
            state.project(full);
            // The navigator reused a complete level grouped by three for a requested bin of two.
            state.sbin = state.intervalBin = 3;
            state.pinchBin = 2;
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                plot.layout(0, 0, 900, 850);
                int nativePitch = plot.linePixels();
                plot.renderSpectrogram(full, state, false);
                plot.centerOn(full.atRow(1800));
                assertTrue(plot.linePixels() > nativePitch);
                int pitch = plot.linePixels();
                plot.setOnSpectrogramStateChangedListener(new AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener() {
                    @Override public void onRowSelectionChanged() { fail("Unexpected selection"); }
                    @Override public void onVisibleChannelsChanged(int first, int last) {}
                    @Override public void onTimePinch(int group, long focus, boolean overview,
                                                     AtomSpectraSpectrogramView.TimeAnchor point) {
                        fail("Rounding to the same group should not load a new page");
                    }
                });
                float focus = .5f * plot.spectrogramPlotHeightPx(plot.getHeight()) / plot.getHeight();
                pinch(plot, false, false, .18f, .22f, focus, () -> {}, () -> {});
                assertSame(full, plot.getSnapshot());
                assertEquals(2, state.pinchBin);
                assertEquals(3, state.sbin);
                assertEquals(pitch, plot.linePixels());
                assertEquals(1800, full.globalRow(plot.captureViewportCenterAnchor()), 6);
                plot.previewVisibilityChanged(true);
                plot.layout(0, 0, 900, 550);
                long center = full.globalRow(plot.captureViewportCenterAnchor());
                assertEquals(1800, center, 6);
                plot.previewVisibilityChanged(false);
                plot.layout(0, 0, 900, 850);
                assertEquals(1800, full.globalRow(plot.captureViewportCenterAnchor()), 6);
                plot.discardPreviewPosition();
                state.project(part);
                plot.renderSpectrogram(part, state, false);
                assertEquals(nativePitch, plot.linePixels());
                plot.restoreOnLayout(900, false);
                plot.layout(0, 0, 900, 1);
                plot.layout(0, 0, 900, 600);
                assertEquals(nativePitch, plot.linePixels());
                assertEquals(900, part.globalRow(plot.captureViewportCenterAnchor()), 3);
            });
        } finally {
            state.onNewRecording("");
            state.fitTime = fit;
            state.fitChannels = channels;
            state.autoScroll = auto;
            state.previewVisible = preview;
            state.chartMask = charts;
            state.sbin = bin;
        }
    }

    private static void dragHandle(AtomSpectraSpectrogramView plot, float x, float fromY, float toY) {
        long now = SystemClock.uptimeMillis();
        int[] actions = {MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP};
        float[] ys = {fromY, toY, toY};
        for (int i = 0; i < actions.length; i++) {
            MotionEvent event = MotionEvent.obtain(now, now + i * 16L, actions[i], x, ys[i], 0);
            try { assertTrue(plot.dispatchTouchEvent(event)); }
            finally { event.recycle(); }
        }
    }

    // Capture only the rate strokes. The hardware flag is assigned after
    // Canvas has initialized its native backing for the other draw calls.
    private static final class RateStrokes extends Canvas {
        final Bitmap image;
        final Canvas result;
        final Rect[] lanes = {new Rect(), new Rect()};
        final Bitmap[] layers = new Bitmap[2];
        final boolean hardware;
        int count, paths;

        RateStrokes(boolean hardware) { this(hardware, 2000); }

        RateStrokes(boolean hardware, int height) {
            this.hardware = hardware;
            image = Bitmap.createBitmap(640, height, Bitmap.Config.ARGB_8888);
            result = new Canvas(image);
        }

        @Override public boolean isHardwareAccelerated() { return hardware; }

        // Rate strokes are clipped to their lane. Mirror that clip in the capture canvas.
        private final android.graphics.RectF lane = new android.graphics.RectF();
        @Override public boolean clipRect(float left, float top, float right, float bottom) {
            lane.set(left, top, right, bottom);
            return super.clipRect(left, top, right, bottom);
        }

        @Override public void drawPath(android.graphics.Path path, Paint p) {
            if (p.getStyle() == Paint.Style.STROKE) {
                lane.round(lanes[paths++]);
                result.save();
                result.clipRect(lane);
                result.drawPath(path, p);
                result.restore();
            }
        }

        @Override public void drawBitmap(Bitmap b, float x, float y, Paint p) {
            assertTrue(b.getWidth() <= 64);
            if (layers[count] == null) layers[count] = b;
            else assertSame(layers[count], b);
            count++;
            result.save();
            result.clipRect(lane);
            result.drawBitmap(b, x, y, p);
            result.restore();
        }

        void assertBothStrokes() {
            assertEquals(2, paths);
            assertTrue(lanes[0].right <= lanes[1].left);
            int[] scan = new int[image.getWidth()];
            for (Rect bounds : lanes) {
                boolean painted = false;
                for (int y = bounds.top; !painted && y < bounds.bottom; y++) {
                    image.getPixels(scan, 0, scan.length, bounds.left, y, bounds.width(), 1);
                    for (int x = 0; x < bounds.width(); x++) painted |= scan[x] != 0;
                }
                assertTrue("No stroke in " + bounds, painted);
            }
        }

        void capture(View plot) {
            count = paths = 0;
            image.eraseColor(0);
            plot.draw(this);
        }
    }

    @Test public void compressingShortRecordingReusesExactRateStrokesAcrossPause() throws Exception {
        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
        File first = SpectrogramStorage.newRecording(app), last = SpectrogramStorage.newRecording(app);
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        int mask = state.chartMask;
        boolean fromZero = state.chartsFromZero;
        SpectrogramEventFrame.RateAxis mean = state.meanAxis, peak = state.peakAxis;
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        int memory = prefs.getInt(SpectrogramMemory.KEY, -1);
        try {
            prefs.edit().putInt(SpectrogramMemory.KEY, 0).apply();
            SpectrogramMemory.reset();
            SpectrogramMemory.configure(app);
            for (int part = 0; part < 2; part++) {
                data.startPart(app, new Spectrum(128), Uri.fromFile(part == 0 ? first : last),
                        "live", part == 0 ? null : data.getRecordingId());
                long[] row = new long[128];
                for (int i = 1; i <= 150; i++) {
                    row[0] = 100 + i % 5;
                    data.addDelta(row, 1, (part * 210 + i) * 1000L, new double[]{0, 1}, RowTelemetry.EMPTY);
                }
            }
            AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
            state.onNewRecording(data.getRecordingId(), data.archive());
            state.chartMask = SpectrogramChartsView.RATES;
            state.chartsFromZero = true;
            state.autoScroll = state.fitTime = false;
            state.sbin = 1;
            state.setSelection(page.atRow(0), page.atRow(0), page.atRow(0), page.atRow(0));
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                plot.layout(0, 0, 640, 2000);
                plot.renderSpectrogram(page, state, false);
                // Growing the plot must reallocate both strips. Above the height limit
                // the same curves must be painted by the direct path renderer.
                for (int height : new int[]{1200, 2000, 4800}) {
                    plot.layout(0, 0, 640, height);
                    RateStrokes direct = new RateStrokes(false, height), resized = new RateStrokes(true, height);
                    pinch(plot, false, false, .14f, () -> {
                        direct.capture(plot);
                        resized.capture(plot);
                        direct.assertBothStrokes();
                        assertEquals(height > 4096 ? 0 : 2, resized.count);
                        assertEquals(2, resized.count + resized.paths);
                        assertTrue("rate lanes at height " + height, direct.image.sameAs(resized.image));
                    }, () -> {});
                }
                plot.layout(0, 0, 640, 2000);
                RateStrokes reference = new RateStrokes(false), projected = new RateStrokes(true);
                for (float span : new float[]{.14f, .08f, .06f}) {
                    if (span == .06f) SpectrogramMemory.trim();
                    pinch(plot, false, false, span, () -> {
                        reference.capture(plot);
                        projected.capture(plot);
                        assertEquals(2, reference.paths);
                        assertEquals(span == .06f ? 0 : 2, projected.count);
                        assertEquals(2, projected.count + projected.paths);
                        assertNotSame(projected.layers[0], projected.layers[1]);
                        assertTrue("Both curves and their gap must match the original paths",
                                reference.image.sameAs(projected.image));
                    }, () -> {});
                }
            });
        } finally {
            data.clear();
            first.delete();
            last.delete();
            state.onNewRecording("");
            state.chartMask = mask;
            state.chartsFromZero = fromZero;
            state.meanAxis = mean;
            state.peakAxis = peak;
            if (memory < 0) prefs.edit().remove(SpectrogramMemory.KEY).apply();
            else prefs.edit().putInt(SpectrogramMemory.KEY, memory).apply();
            SpectrogramMemory.reset();
            SpectrogramMemory.configure(app);
        }
    }

    @Test public void compactPauseStillConsumesOneLineInAnOtherwiseFullViewport() {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean compact = state.compactGaps;
        int charts = state.chartMask;
        try {
            state.onNewRecording("");
            state.fitTime = state.autoScroll = false;
            state.compactGaps = true;
            state.chartMask = 0;
            state.sbin = 1;
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                plot.layout(0, 0, 900, 900);
                int capacity = plot.linesPerScreen(), half = capacity / 2;
                AtomSpectraSpectrogramData.Snapshot page = pausedData(half, capacity - half).takeSnapshot();
                assertEquals(capacity, page.totalRows());
                state.setSelection(page.atRow(0), page.atRow(0), page.atRow(0), page.atRow(0));
                state.intervalBin = 1;
                state.intervalLines = capacity + 1;
                plot.renderSpectrogram(page, state, false);
                plot.alignTop(page.atRow(0));
                float expected = plot.spectrogramPlotHeightPx(plot.getHeight()) / (float) (capacity + 1);
                assertEquals(expected, (plot.probeY(half - 1) - plot.probeY(0)) / (half - 1), .005f);
                float above = plot.probeY(half - 1), below = plot.probeY(half);
                assertNull(plot.rowAt((above + below) / 2));
                assertEquals(half, page.globalRow(plot.rowAt(below)));
            });
        } finally {
            state.onNewRecording("");
            state.compactGaps = compact;
            state.chartMask = charts;
        }
    }

    @Test public void contractingFittedRowsOrClearedIntervalUsesTheCurrentRecordingLength() throws Exception {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        int charts = state.chartMask;
        model.clear();
        try {
            for (int rows : new int[]{30, 1200}) {
                File file = File.createTempFile("pinch-fit-", ".aswf", app.getCacheDir());
                assertTrue(file.delete());
                try {
                    try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 2)) {
                        for (int i = 0; i < rows; i++) writer.write(new long[]{i, 1}, 1000000);
                        writer.complete();
                    }
                    SpectrogramArchive source = new SpectrogramArchive();
                    CancellationToken token = new CancellationToken();
                    source.append(new SpectrogramArchive.Part(file, 8, token));
                    model.replace(source.window(0, rows, token, ignored -> {}), source, 0);
                    state.onNewRecording(source.id);
                    state.chartMask = 0;
                    state.fitTime = rows == 30;
                    state.autoScroll = false;
                    state.sbin = 1;
                    if (!state.fitTime) {
                        state.intervalBin = 1;
                        state.intervalLines = 30;
                    }
                    AtomSpectraSpectrogramData.Snapshot page = model.takeSnapshot();
                    state.project(page);
                    InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                        AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                        plot.layout(0, 0, 900, 900);
                        plot.renderSpectrogram(page, state, false);
                        int pitch = plot.linePixels();
                        assertTrue(pitch > 5);
                        int[] group = {0};
                        plot.setOnSpectrogramStateChangedListener(new AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener() {
                            @Override public void onRowSelectionChanged() { fail("Unexpected selection"); }
                            @Override public void onVisibleChannelsChanged(int start, int end) {}
                            @Override public void onTimePinch(int bin, long focus, boolean overview,
                                                              AtomSpectraSpectrogramView.TimeAnchor point) {
                                assertTrue(focus >= 0 && focus < rows);
                                group[0] = bin;
                            }
                        });
                        // Clearing the interval is visible to the gesture before the next page is drawn.
                        if (rows > 30) state.clearIntervalZoom();
                        pinch(plot, false, false, .08f, .20f, .45f, () -> {}, () -> {});
                        if (rows == 30) {
                            assertEquals(0, group[0]);
                            assertFalse(state.fitTime);
                            assertTrue(plot.linePixels() < pitch);
                        } else {
                            assertTrue(group[0] > 1);
                            assertEquals(0, state.intervalLines);
                        }
                        assertSame(page, plot.getSnapshot());
                    });
                } finally {
                    model.clear();
                    if (file.exists()) assertTrue(file.delete());
                }
            }
        } finally {
            state.onNewRecording("");
            state.chartMask = charts;
        }
    }

    @Test public void stretchedRowsKeepPauseLabelsAtNativeHeightAndTapsAligned() {
        AtomSpectraSpectrogramData.Snapshot page = pausedData(12, 12, 12).takeSnapshot();
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean compact = state.compactGaps;
        try {
            state.onNewRecording("");
            state.autoScroll = state.fitTime = state.compactGaps = false;
            state.sbin = 1;
            state.setSelection(page.atRow(0), page.atRow(0), page.atRow(0), page.atRow(0));
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                plot.layout(0, 0, 900, 1200);
                plot.renderSpectrogram(page, state, false);
                int nativePitch = plot.linePixels();
                float gap = plot.probeY(12) - plot.probeY(11) - nativePitch;
                assertTrue(gap > nativePitch);
                state.intervalBin = 1;
                state.intervalLines = 50;
                plot.renderSpectrogram(page, state, false);
                float pitch = plot.probeY(1) - plot.probeY(0);
                assertTrue(pitch > nativePitch);
                for (int row : new int[]{12, 24}) {
                    float before = plot.probeY(row - 1), after = plot.probeY(row);
                    assertEquals("pause height", gap, after - before - pitch, 1);
                    assertNull(plot.rowAt((before + after) / 2));
                    assertEquals(row, page.globalRow(plot.rowAt(after)));
                }
                assertEquals(35, page.globalRow(plot.rowAt(plot.probeY(35))));
                assertEquals(36 * pitch + 2 * gap, drawnBottom(plot), 1);
            });
        } finally {
            state.compactGaps = compact;
            state.onNewRecording("");
        }
    }

    @Test public void selectionHandleAcrossPausePicksNearestRowAndKeepsViewportAndOtherEndpoint() {
        AtomSpectraSpectrogramData data = pausedData(200, 200, 200);
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean previousCompact = state.compactGaps;
        boolean previousPreview = state.previewVisible;
        int previousCharts = state.chartMask;
        try {
            state.onNewRecording("");
            state.fitTime = false;
            state.fitChannels = false;
            state.previewVisible = false;
            state.chartMask = 0;
            state.compactGaps = false;
            state.autoScroll = false;
            state.sbin = 1;
            AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
            AtomSpectraSpectrogramView.SelectionBound start =
                    new AtomSpectraSpectrogramView.SelectionBound(0, 190);
            AtomSpectraSpectrogramView.SelectionBound untouched =
                    new AtomSpectraSpectrogramView.SelectionBound(1, 10);
            AtomSpectraSpectrogramView.SelectionBound background = page.atRow(0);
            state.setSelection(background, background, start, untouched);
            state.selectRegion(false);

            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                plot.layout(0, 0, 900, 600);
                plot.renderSpectrogram(page, state, false);
                plot.centerOn(start);

                long previousGlobal = page.globalRow(new AtomSpectraSpectrogramView.SelectionBound(0, 199));
                long nextGlobal = page.globalRow(new AtomSpectraSpectrogramView.SelectionBound(1, 0));
                float previousY = plot.probeY(previousGlobal);
                float nextY = plot.probeY(nextGlobal);
                int pitch = plot.linePixels();
                assertTrue(previousY >= 0);
                assertTrue(nextY > previousY);
                int gapRows = Math.round((nextY - previousY) / pitch) - 1;
                assertTrue("non-compact pause has a multi-row band", gapRows > 1);

                int vertical = state.verticalOffsetPx, horizontal = state.horizontalOffsetPx;
                int visibleStartSegment = plot.getVisibleStartRow().segmentIndex;
                int visibleStartRow = plot.getVisibleStartRow().rowIndex;
                int visibleEndSegment = plot.getVisibleEndRow().segmentIndex;
                int visibleEndRow = plot.getVisibleEndRow().rowIndex;
                float otherY = plot.probeY(page.globalRow(untouched));
                assertTrue(otherY >= 0);
                long firstTime = page.getSegments().get(0).getTimestamps().get(190);
                float leftX = testDp(43) + testDp(16);

                dragHandle(plot, leftX, plot.probeY(page.globalRow(start)), previousY + pitch);
                assertBound(plot.getFgLeftHandleRow(), 0, 199);
                assertBound(state.fgLeftBound, 0, 199);
                assertBound(plot.getFgRightHandleRow(), 1, 10);
                assertBound(state.fgRightBound, 1, 10);
                assertBound(state.bgLeftBound, 0, 0);
                assertBound(state.bgRightBound, 0, 0);
                assertTrue(state.fgSelected);
                assertFalse(state.bgSelected);
                assertEquals(vertical, state.verticalOffsetPx);
                assertEquals(horizontal, state.horizontalOffsetPx);
                assertFalse(state.autoScroll);
                assertSame(page, plot.getSnapshot());
                assertEquals(firstTime, page.getSegments().get(0).getTimestamps().get(190).longValue());
                assertEquals(otherY, plot.probeY(page.globalRow(untouched)), 0f);
                assertBound(plot.getVisibleStartRow(), visibleStartSegment, visibleStartRow);
                assertBound(plot.getVisibleEndRow(), visibleEndSegment, visibleEndRow);

                dragHandle(plot, leftX, plot.probeY(page.globalRow(state.fgLeftBound)), nextY - pitch);
                assertBound(plot.getFgLeftHandleRow(), 1, 0);
                assertBound(state.fgLeftBound, 1, 0);
                assertBound(plot.getFgRightHandleRow(), 1, 10);
                assertBound(state.fgRightBound, 1, 10);
                assertBound(state.bgLeftBound, 0, 0);
                assertBound(state.bgRightBound, 0, 0);
                assertTrue(state.fgSelected);
                assertFalse(state.bgSelected);
                assertEquals(vertical, state.verticalOffsetPx);
                assertEquals(horizontal, state.horizontalOffsetPx);
                assertFalse(state.autoScroll);
                assertSame(page, plot.getSnapshot());
                assertEquals(firstTime, page.getSegments().get(0).getTimestamps().get(190).longValue());
                assertEquals(otherY, plot.probeY(page.globalRow(untouched)), 0f);
                assertBound(plot.getVisibleStartRow(), visibleStartSegment, visibleStartRow);
                assertBound(plot.getVisibleEndRow(), visibleEndSegment, visibleEndRow);
            });
        } finally {
            state.compactGaps = previousCompact;
            state.previewVisible = previousPreview;
            state.chartMask = previousCharts;
            state.onNewRecording("");
        }
    }

    @Test public void selectionHandlePauseWithOneAdjacentSegmentUsesExistingNeighbor() {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean previousCompact = state.compactGaps;
        boolean previousPreview = state.previewVisible;
        int previousCharts = state.chartMask;
        try {
            state.onNewRecording("");
            state.fitTime = false;
            state.fitChannels = false;
            state.previewVisible = false;
            state.chartMask = 0;
            state.compactGaps = false;
            state.autoScroll = false;
            state.sbin = 1;
            AtomSpectraSpectrogramData trailing = pausedData(20, 20, 0);
            AtomSpectraSpectrogramData.Snapshot trailingPage = trailing.takeSnapshot();
            AtomSpectraSpectrogramView.SelectionBound trailingLeft =
                    new AtomSpectraSpectrogramView.SelectionBound(1, 10);
            AtomSpectraSpectrogramView.SelectionBound trailingRight =
                    new AtomSpectraSpectrogramView.SelectionBound(1, 19);
            AtomSpectraSpectrogramView.SelectionBound trailingBg = trailingPage.atRow(0);
            state.setSelection(trailingBg, trailingBg, trailingLeft, trailingRight);
            state.selectRegion(false);

            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                plot.layout(0, 0, 900, 1200);
                plot.renderSpectrogram(trailingPage, state, false);
                assertBound(plot.getVisibleEndRow(), 1, 19);
                float leftX = testDp(43) + testDp(16);
                float startY = plot.probeY(trailingPage.globalRow(trailingLeft));
                int vertical = state.verticalOffsetPx;
                float otherY = plot.probeY(trailingPage.globalRow(trailingRight));
                long firstTime = trailingPage.getSegments().get(1).getTimestamps().get(10);

                dragHandle(plot, leftX, startY, plot.getHeight() + plot.linePixels() * 4f);
                assertBound(plot.getFgLeftHandleRow(), 1, 19);
                assertBound(state.fgLeftBound, 1, 19);
                assertBound(plot.getFgRightHandleRow(), 1, 19);
                assertBound(state.fgRightBound, 1, 19);
                assertBound(plot.getVisibleEndRow(), 1, 19);
                assertEquals(vertical, state.verticalOffsetPx);
                assertTrue(state.fgSelected);
                assertSame(trailingPage, plot.getSnapshot());
                assertEquals(firstTime, trailingPage.getSegments().get(1).getTimestamps().get(10).longValue());
                assertEquals(otherY, plot.probeY(trailingPage.globalRow(trailingRight)), 0f);
            });

            state.onNewRecording("");
            state.fitTime = false;
            state.fitChannels = false;
            state.previewVisible = false;
            state.chartMask = 0;
            state.compactGaps = false;
            state.autoScroll = false;
            state.sbin = 1;
            AtomSpectraSpectrogramData leading = pausedData(0, 20, 20);
            AtomSpectraSpectrogramData.Snapshot leadingPage = leading.takeSnapshot();
            AtomSpectraSpectrogramView.SelectionBound leadingLeft =
                    new AtomSpectraSpectrogramView.SelectionBound(1, 10);
            AtomSpectraSpectrogramView.SelectionBound leadingRight =
                    new AtomSpectraSpectrogramView.SelectionBound(1, 19);
            AtomSpectraSpectrogramView.SelectionBound leadingBg = leadingPage.atRow(0);
            state.setSelection(leadingBg, leadingBg, leadingLeft, leadingRight);
            state.selectRegion(false);

            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                plot.layout(0, 0, 900, 1200);
                plot.renderSpectrogram(leadingPage, state, false);
                assertBound(plot.getVisibleStartRow(), 1, 0);
                float leftX = testDp(43) + testDp(16);
                float startY = plot.probeY(leadingPage.globalRow(leadingLeft));
                int vertical = state.verticalOffsetPx;
                float otherY = plot.probeY(leadingPage.globalRow(leadingRight));

                dragHandle(plot, leftX, startY, 0f);
                assertBound(plot.getFgLeftHandleRow(), 1, 0);
                assertBound(state.fgLeftBound, 1, 0);
                assertBound(plot.getFgRightHandleRow(), 1, 19);
                assertBound(state.fgRightBound, 1, 19);
                assertBound(plot.getVisibleStartRow(), 1, 0);
                assertEquals(vertical, state.verticalOffsetPx);
                assertTrue(state.fgSelected);
                assertSame(leadingPage, plot.getSnapshot());
                assertEquals(otherY, plot.probeY(leadingPage.globalRow(leadingRight)), 0f);
            });
        } finally {
            state.compactGaps = previousCompact;
            state.previewVisible = previousPreview;
            state.chartMask = previousCharts;
            state.onNewRecording("");
        }
    }

    @Test public void previewResizeIgnoresEachMissingOrOffPageSelectionEdge() throws Exception {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean preview = state.previewVisible;
        int charts = state.chartMask;
        File file = File.createTempFile("selection-edges-", ".aswf", app.getCacheDir());
        assertTrue(file.delete());
        model.clear();
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 2)) {
                for (int i = 0; i < 800; i++) writer.write(new long[]{i, 1}, 1000000);
                writer.complete();
            }
            CancellationToken token = new CancellationToken();
            SpectrogramArchive source = new SpectrogramArchive();
            source.append(new SpectrogramArchive.Part(file, 8, token));
            model.replace(source.window(100, 600, token, ignored -> {}), source, 100);
            AtomSpectraSpectrogramData.Snapshot page = model.takeSnapshot();
            SpectrogramArchive reopened = new SpectrogramArchive();
            reopened.append(new SpectrogramArchive.Part(file, 8, token));
            AtomSpectraSpectrogramView.SelectionBound foreign = reopened.anchor(600, page.atRow(600));
            assertNotNull(foreign);
            assertEquals(-1, page.globalRow(foreign));
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                for (boolean missing : new boolean[]{true, false}) {
                    for (boolean left : new boolean[]{true, false}) {
                        state.onNewRecording(source.id);
                        state.fitTime = state.autoScroll = false;
                        state.previewVisible = true;
                        state.chartMask = 0;
                        state.sbin = 1;
                        AtomSpectraSpectrogramView.SelectionBound edge =
                                missing ? foreign : page.project(left ? 90 : 710);
                        if (!missing) assertTrue(page.outside(edge));
                        // Exercise the view's defensive path before the activity reprojects its selection.
                        state.setSelection(page.atRow(100), page.atRow(100),
                                left ? edge : page.atRow(600), left ? page.atRow(620) : edge);
                        state.selectRegion(false);
                        AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                        plot.layout(0, 0, 900, 600);
                        plot.renderSpectrogram(page, state, false);
                        plot.alignTop(page.atRow(250));
                        assertEquals(250, page.globalRow(plot.getVisibleStartRow()));
                        plot.restoreOnLayout(-1, true);
                        plot.layout(0, 0, 900, 460);
                        assertEquals(250, page.globalRow(plot.getVisibleStartRow()));
                        assertSame(page, plot.getSnapshot());
                        assertEquals(missing ? -1 : (left ? 90 : 710),
                                page.globalRow(left ? state.fgLeftBound : state.fgRightBound));
                        assertEquals(left ? 620 : 600, page.globalRow(left ? state.fgRightBound : state.fgLeftBound));
                        state.project(page);
                        assertEquals(!missing, state.fgSelected);
                        plot.renderSpectrogram(page, state, false);
                        plot.alignTop(page.atRow(300));
                        assertEquals(300, page.globalRow(plot.getVisibleStartRow()));
                    }
                }
            });
        } finally {
            model.clear();
            state.onNewRecording("");
            state.previewVisible = preview;
            state.chartMask = charts;
            if (file.exists()) assertTrue(file.delete());
        }
    }

    @Test public void clearingSelectionBeforePreviewLayoutDoesNotJumpToTheOldInterval() {
        AtomSpectraSpectrogramData.Snapshot page = pausedData(600).takeSnapshot();
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean savedPreview = state.previewVisible;
        try {
            state.onNewRecording("");
            state.fitTime = false;
            state.autoScroll = false;
            state.previewVisible = false;
            state.setSelection(page.atRow(0), page.atRow(0), page.atRow(510), page.atRow(550));
            state.selectRegion(false);
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                plot.layout(0, 0, 900, 600);
                plot.renderSpectrogram(page, state, false);
                plot.alignTop(page.atRow(80));
                assertEquals(80, page.globalRow(plot.getVisibleStartRow()));
                assertTrue(page.globalRow(plot.getVisibleEndRow()) < 510);
                plot.previewVisibilityChanged(true);
                state.previewVisible = true;
                state.clearSelection();
                // Match the activity's reset for a non-empty snapshot.
                state.setSelection(page.atRow(0), page.atRow(0), page.atRow(0), page.atRow(0));
                plot.renderSpectrogram(page, state, false);
                plot.layout(0, 0, 900, 300);
                assertFalse(state.fgSelected || state.bgSelected);
                assertBound(plot.getFgLeftHandleRow(), 0, 0);
                assertBound(plot.getFgRightHandleRow(), 0, 0);
                assertEquals(80, page.globalRow(plot.getVisibleStartRow()));
                assertTrue(page.globalRow(plot.getVisibleEndRow()) < 510);

                // A new background selected after the cancellation must still fit.
                state.setSelection(page.atRow(510), page.atRow(550), page.atRow(0), page.atRow(0));
                state.selectRegion(true);
                plot.renderSpectrogram(page, state, false);
                plot.restoreOnLayout(-1, true);
                plot.layout(0, 0, 900, 400);
                assertTrue(page.globalRow(plot.getVisibleStartRow()) <= 510);
                assertTrue(page.globalRow(plot.getVisibleEndRow()) >= 550);
                assertTrue(state.bgSelected);
                assertFalse(state.fgSelected);
            });
        } finally {
            state.previewVisible = savedPreview;
            state.onNewRecording("");
        }
    }

    @Test public void contractionOutsidePartialPageAcrossTwoFilesUsesLastProjectedRow() throws Exception {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean compact = state.compactGaps;
        int charts = state.chartMask;
        org.junit.rules.TemporaryFolder folder = new org.junit.rules.TemporaryFolder(app.getCacheDir());
        folder.create();
        File a = new File(folder.getRoot(), "left.aswf");
        File b = new File(folder.getRoot(), "right.aswf");
        model.clear();
        try {
            SpectrogramArchive archive = new SpectrogramArchive();
            CancellationToken token = new CancellationToken();
            for (File file : new File[]{a, b}) {
                try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 2)) {
                    for (int i = 0; i < 520; i++) writer.write(new long[]{i, file == a ? 1 : 2}, 1000000);
                    writer.complete();
                }
                archive.append(new SpectrogramArchive.Part(file, 8, token));
            }
            model.replace(archive.window(500, 40, token, ignored -> {}), archive, 500);
            state.onNewRecording(archive.id);
            state.fitTime = state.autoScroll = false;
            state.compactGaps = true;
            state.chartMask = 0;
            AtomSpectraSpectrogramData.Snapshot page = model.takeSnapshot();
            state.project(page);
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                plot.layout(0, 0, 900, 900);
                plot.renderSpectrogram(page, state, false);
                assertEquals(2, page.getSegments().size());
                assertTrue(plot.probeY(539) < plot.getHeight() * .4f);
                assertFalse(plot.canReplayZoomTouch(2));
                long[] target = {-1};
                plot.setOnSpectrogramStateChangedListener(new AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener() {
                    @Override public void onRowSelectionChanged() { fail("Unexpected selection"); }
                    @Override public void onVisibleChannelsChanged(int start, int end) {}
                    @Override public void onTimePinch(int group, long focus, boolean overview,
                                                      AtomSpectraSpectrogramView.TimeAnchor point) {
                        assertTrue(group > 1);
                        assertNull(point);
                        assertEquals(-1L, target[0]);
                        target[0] = focus;
                    }
                });
                pinch(plot, false, false, .03f, .16f, .6f, () -> {}, () -> {});
                assertEquals(539L, target[0]);
                assertSame(page, plot.getSnapshot());
                assertFalse(state.fgSelected || state.bgSelected);
                assertEquals(500, page.globalRow(plot.getVisibleStartRow()));
                assertEquals(539, page.globalRow(plot.getVisibleEndRow()));
            });
        } finally {
            model.clear();
            state.compactGaps = compact;
            state.chartMask = charts;
            state.onNewRecording("");
            folder.delete();
        }
    }

    @Test public void centerInTheMarginAfterPinchAnchorsFirstRowAndAllowsScrollingAgain() {
        AtomSpectraSpectrogramData.Snapshot page = pausedData(400).takeSnapshot();
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        try {
            state.onNewRecording("");
            state.fitTime = false;
            state.autoScroll = false;
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                plot.layout(0, 0, 900, 400);
                int height = plot.spectrogramPlotHeightPx(plot.getHeight());
                state.setSelection(page.atRow(0), page.atRow(0), page.atRow(0), page.atRow(0));
                state.verticalOffsetPx = state.pinchOffset = -3 * height / 4;
                plot.renderSpectrogram(page, state, false);
                assertTrue(state.verticalOffsetPx < -height / 2);
                assertEquals(0, page.globalRow(plot.getVisibleStartRow()));
                assertBound(plot.captureViewportCenterAnchor(), 0, 0);
                assertTrue(plot.probeY(0) > height / 2f);
                plot.alignTop(page.atRow(43));
                assertEquals(0, state.pinchOffset);
                assertEquals(43, page.globalRow(plot.getVisibleStartRow()));
                assertTrue(page.globalRow(plot.captureViewportCenterAnchor()) > 43);
                assertSame(page, plot.getSnapshot());
            });
        } finally {
            state.onNewRecording("");
        }
    }

    @Test public void selectionHandleDragOutsideViewportClampsToVisibleStartAndEnd() {
        AtomSpectraSpectrogramData data = pausedData(200, 200, 200);
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean previousCompact = state.compactGaps;
        boolean previousPreview = state.previewVisible;
        int previousCharts = state.chartMask;
        try {
            state.onNewRecording("");
            state.fitTime = false;
            state.fitChannels = false;
            state.previewVisible = false;
            state.chartMask = 0;
            state.compactGaps = false;
            state.autoScroll = false;
            state.sbin = 1;
            AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
            AtomSpectraSpectrogramView.SelectionBound start =
                    new AtomSpectraSpectrogramView.SelectionBound(1, 100);
            AtomSpectraSpectrogramView.SelectionBound end =
                    new AtomSpectraSpectrogramView.SelectionBound(1, 110);
            AtomSpectraSpectrogramView.SelectionBound background = page.atRow(0);
            state.setSelection(background, background, start, end);
            state.selectRegion(false);

            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                plot.layout(0, 0, 900, 300);
                plot.renderSpectrogram(page, state, false);
                plot.centerOn(start);
                int pitch = plot.linePixels();
                AtomSpectraSpectrogramView.SelectionBound visibleStart = plot.getVisibleStartRow();
                AtomSpectraSpectrogramView.SelectionBound visibleEnd = plot.getVisibleEndRow();
                assertTrue(page.globalRow(visibleStart) > 0);
                assertTrue(page.globalRow(visibleEnd) < page.rowCount() - 1);
                int vertical = state.verticalOffsetPx, horizontal = state.horizontalOffsetPx;
                float otherY = plot.probeY(page.globalRow(end));
                long endTime = page.getSegments().get(1).getTimestamps().get(110);
                float leftX = testDp(43) + testDp(16);
                float rightX = plot.getWidth() - testDp(16);

                // A notification of a touch in another window is not a drag past
                // the top edge. The next actual drag must still grab the left handle.
                long now = SystemClock.uptimeMillis();
                MotionEvent outside = MotionEvent.obtain(now, now, MotionEvent.ACTION_OUTSIDE,
                        leftX, -2f * pitch, 0);
                try {
                    plot.onTouchEvent(outside);
                } finally {
                    outside.recycle();
                }
                assertBound(plot.getFgLeftHandleRow(), 1, 100);
                assertBound(state.fgLeftBound, 1, 100);
                assertBound(plot.getFgRightHandleRow(), 1, 110);
                assertBound(state.fgRightBound, 1, 110);
                assertEquals(vertical, state.verticalOffsetPx);
                assertEquals(horizontal, state.horizontalOffsetPx);

                dragHandle(plot, leftX, plot.probeY(page.globalRow(start)), -2f * pitch);
                assertBound(plot.getFgLeftHandleRow(), visibleStart.segmentIndex, visibleStart.rowIndex);
                assertBound(state.fgLeftBound, visibleStart.segmentIndex, visibleStart.rowIndex);
                assertBound(plot.getFgRightHandleRow(), 1, 110);
                assertBound(state.fgRightBound, 1, 110);
                assertBound(state.bgLeftBound, 0, 0);
                assertBound(state.bgRightBound, 0, 0);
                assertTrue(state.fgSelected);
                assertEquals(vertical, state.verticalOffsetPx);
                assertEquals(horizontal, state.horizontalOffsetPx);
                assertFalse(state.autoScroll);
                assertSame(page, plot.getSnapshot());
                assertEquals(endTime, page.getSegments().get(1).getTimestamps().get(110).longValue());
                assertEquals(otherY, plot.probeY(page.globalRow(end)), 0f);

                dragHandle(plot, rightX, plot.probeY(page.globalRow(end)), plot.getHeight() + 4f * pitch);
                assertBound(plot.getFgRightHandleRow(), visibleEnd.segmentIndex, visibleEnd.rowIndex);
                assertBound(state.fgRightBound, visibleEnd.segmentIndex, visibleEnd.rowIndex);
                assertBound(plot.getFgLeftHandleRow(), visibleStart.segmentIndex, visibleStart.rowIndex);
                assertBound(state.fgLeftBound, visibleStart.segmentIndex, visibleStart.rowIndex);
                assertBound(state.bgLeftBound, 0, 0);
                assertBound(state.bgRightBound, 0, 0);
                assertTrue(state.fgSelected);
                assertEquals(vertical, state.verticalOffsetPx);
                assertEquals(horizontal, state.horizontalOffsetPx);
                assertFalse(state.autoScroll);
                assertSame(page, plot.getSnapshot());
                assertEquals(endTime, page.getSegments().get(1).getTimestamps().get(110).longValue());
            });
        } finally {
            state.compactGaps = previousCompact;
            state.previewVisible = previousPreview;
            state.chartMask = previousCharts;
            state.onNewRecording("");
        }
    }
    // A continued spread keeps the measured edge of a pause under the fingers:
    // a pivot inside the pause band falls back to the nearest data row.
    @Test public void continuedZoomAcrossPauseAnchorsFirstRowOfNextPart() throws Exception {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean compact = state.compactGaps, preview = state.previewVisible;
        boolean auto = state.autoScroll, fit = state.fitTime;
        int bin = state.sbin;
        int charts = state.chartMask;
        File first = SpectrogramStorage.newRecording(app), last = SpectrogramStorage.newRecording(app);
        model.clear();
        try {
            int before = 31, after = 40, lines = 60;
            for (int part = 0; part < 2; part++) {
                model.startPart(app, new Spectrum(128), Uri.fromFile(part == 0 ? first : last),
                        "gap-zoom", part == 0 ? null : model.getRecordingId());
                long[] row = new long[128];
                row[12] = 8;
                for (int i = 1; i <= (part == 0 ? before : after); i++)
                    model.addDelta(row, 1, (part * 100 + i) * 1000L, new double[]{0, 1}, RowTelemetry.EMPTY);
            }
            state.onNewRecording(model.getRecordingId(), model.archive());
            state.fitTime = state.autoScroll = state.compactGaps = false;
            state.previewVisible = false;
            state.chartMask = 0;
            state.sbin = 1;
            AtomSpectraSpectrogramData.Snapshot page = model.takeSnapshot();
            state.setSelection(page.atRow(0), page.atRow(0), page.atRow(0), page.atRow(0));
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                plot.layout(0, 0, 900, 1200);
                plot.renderSpectrogram(page, state, false);
                int pitch = plot.linePixels();
                int chrome = plot.getHeight() - plot.spectrogramPlotHeightPx(plot.getHeight());
                plot.layout(0, 0, 900, chrome + lines * pitch);
                plot.renderSpectrogram(page, state, false);
                assertEquals(lines, plot.linesPerScreen());
                AtomSpectraSpectrogramView.TimeAnchor[] pinch = new AtomSpectraSpectrogramView.TimeAnchor[1];
                plot.setOnSpectrogramStateChangedListener(new AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener() {
                    @Override public void onRowSelectionChanged() {}
                    @Override public void onVisibleChannelsChanged(int start, int end) {}
                    @Override public void onTimePinch(int group, long focus, boolean overview,
                            AtomSpectraSpectrogramView.TimeAnchor point) { pinch[0] = point; }
                });
                long next = page.globalRow(new AtomSpectraSpectrogramView.SelectionBound(1, 0));
                plot.centerOn(page.atRow(before - 1));
                float y = plot.probeY(next) - .75f * pitch;
                assertNull("pause band has no row", plot.rowAt(y));
                long center = page.globalRow(plot.captureViewportCenterAnchor());
                assertEquals(before - 1, center);
                long now = SystemClock.uptimeMillis();
                MotionEvent.PointerProperties[] ids = {new MotionEvent.PointerProperties(), new MotionEvent.PointerProperties()};
                MotionEvent.PointerCoords[] points = {new MotionEvent.PointerCoords(), new MotionEvent.PointerCoords()};
                for (int i = 0; i < 2; i++) {
                    ids[i].id = i;
                    points[i].x = .5f * plot.getWidth() + (i == 0 ? -10 : 10);
                }
                float initial = 4 * pitch, spread = 24 * pitch;
                points[0].y = y - initial / 2;
                points[1].y = y + initial / 2;
                MotionEvent start = MotionEvent.obtain(now, now, MotionEvent.ACTION_POINTER_DOWN | 256, 2,
                        ids, points, 0, 0, 1, 1, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
                points[0].y = y - spread / 2;
                points[1].y = y + spread / 2;
                MotionEvent move = MotionEvent.obtain(now, now + 16, MotionEvent.ACTION_MOVE, 2,
                        ids, points, 0, 0, 1, 1, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
                try {
                    assertTrue(plot.continueTimeZoom(start, move, AtomSpectraSpectrogramView.PinchAxis.TIME,
                            1, center, null));
                    float pad = testDp(28);
                    float factor = Math.max(.125f, Math.min(8, (spread + pad) / (initial + pad)));
                    int rawLines = Math.max(1, Math.min(lines, Math.round(lines / factor)));
                    float stretched = plot.spectrogramPlotHeightPx(plot.getHeight()) / (float) rawLines;
                    assertEquals(y + .25f * pitch + .5f * stretched, projectedY(plot, next), 1.5f);
                    MotionEvent up = MotionEvent.obtain(now, now + 32, MotionEvent.ACTION_POINTER_UP | 256, 2,
                            ids, points, 0, 0, 1, 1, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
                    try {
                        assertTrue(plot.continueTimeZoom(start, up, AtomSpectraSpectrogramView.PinchAxis.TIME,
                                1, center, null));
                        assertNotNull(pinch[0]);
                        assertEquals(next, pinch[0].row);
                        assertEquals(0f, pinch[0].fraction, 0f);
                        assertEquals(rawLines, pinch[0].rawLines);
                    } finally { up.recycle(); }
                } finally {
                    move.recycle();
                    start.recycle();
                }
            });
        } finally {
            model.clear();
            first.delete();
            last.delete();
            state.onNewRecording("");
            state.compactGaps = compact;
            state.previewVisible = preview;
            state.chartMask = charts;
            state.autoScroll = auto;
            state.fitTime = fit;
            state.sbin = bin;
        }
    }

    @Test public void threeFingerInterruptionCancelsDraftSliceAndRestoresTouchHandling() throws Exception {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean compact = state.compactGaps, preview = state.previewVisible;
        boolean auto = state.autoScroll, fit = state.fitTime, channels = state.fitChannels;
        int charts = state.chartMask, bin = state.sbin;
        File file = SpectrogramStorage.newRecording(app);
        model.clear();
        try {
            model.startPart(app, new Spectrum(128), Uri.fromFile(file), "touch", null);
            long[] row = new long[128];
            row[12] = 8;
            for (int i = 1; i <= 400; i++)
                model.addDelta(row, 1, i * 1000L, new double[]{0, 1}, RowTelemetry.EMPTY);
            state.onNewRecording(model.getRecordingId(), model.archive());
            state.compactGaps = false;
            state.previewVisible = false;
            state.chartMask = 0;
            state.autoScroll = false;
            state.fitTime = false;
            state.sbin = 1;
            AtomSpectraSpectrogramData.Snapshot page = model.takeSnapshot();
            AtomSpectraSpectrogramView.SelectionBound background = page.atRow(0);
            AtomSpectraSpectrogramView.SelectionBound start = page.atRow(10);
            AtomSpectraSpectrogramView.SelectionBound end = page.atRow(15);
            state.setSelection(background, background, start, end);
            state.selectRegion(false);
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                plot.layout(0, 0, 900, 900);
                plot.renderSpectrogram(page, state, false);
                final int[] rowSelections = {0};
                plot.setOnSpectrogramStateChangedListener(
                        new AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener() {
                            @Override public void onRowSelectionChanged() { rowSelections[0]++; }
                            @Override public void onVisibleChannelsChanged(int from, int to) {}
                        });
                plot.armSlice(false);
                assertTrue(plot.sliceArmed());
                MotionEvent.PointerProperties[] ids = new MotionEvent.PointerProperties[3];
                MotionEvent.PointerCoords[] points = new MotionEvent.PointerCoords[3];
                for (int i = 0; i < 3; i++) {
                    ids[i] = new MotionEvent.PointerProperties();
                    ids[i].id = i;
                    ids[i].toolType = MotionEvent.TOOL_TYPE_FINGER;
                    points[i] = new MotionEvent.PointerCoords();
                }
                float width = plot.getWidth(), height = plot.getHeight();
                points[0].x = .45f * width;
                points[0].y = .30f * height;
                points[1].x = .55f * width;
                points[1].y = .50f * height;
                points[2].x = .60f * width;
                points[2].y = .40f * height;
                long down = SystemClock.uptimeMillis();
                MotionEvent first = MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN,
                        1, new MotionEvent.PointerProperties[]{ids[0]},
                        new MotionEvent.PointerCoords[]{points[0]}, 0, 0, 1, 1, 0, 0,
                        android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
                try { assertTrue(plot.dispatchTouchEvent(first)); } finally { first.recycle(); }
                assertTrue("The first contact owns a fresh draft slice", plot.drawingSlice());

                MotionEvent second = MotionEvent.obtain(down, down + 16,
                        MotionEvent.ACTION_POINTER_DOWN | (1 << 8), 2,
                        new MotionEvent.PointerProperties[]{ids[0], ids[1]},
                        new MotionEvent.PointerCoords[]{points[0], points[1]}, 0, 0, 1, 1, 0, 0,
                        android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
                try { assertTrue(plot.dispatchTouchEvent(second)); } finally { second.recycle(); }
                assertFalse("A second finger must abandon the draft selection", plot.drawingSlice());
                assertFalse(plot.pickingBackground());

                points[0].y = .27f * height;
                points[1].y = .53f * height;
                MotionEvent moving = MotionEvent.obtain(down, down + 32, MotionEvent.ACTION_MOVE, 2,
                        new MotionEvent.PointerProperties[]{ids[0], ids[1]},
                        new MotionEvent.PointerCoords[]{points[0], points[1]}, 0, 0, 1, 1, 0, 0,
                        android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
                try { assertTrue(plot.dispatchTouchEvent(moving)); } finally { moving.recycle(); }

                MotionEvent third = MotionEvent.obtain(down, down + 48,
                        MotionEvent.ACTION_POINTER_DOWN | (2 << 8), 3, ids, points, 0, 0, 1, 1, 0, 0,
                        android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
                try { assertTrue(plot.dispatchTouchEvent(third)); } finally { third.recycle(); }
                assertFalse(plot.drawingSlice());
                assertFalse(plot.pickingBackground());

                // Lift the three fingers one by one: the interrupted gesture's tail must stay inert.
                points[0].y = .20f * height;
                points[1].y = .60f * height;
                MotionEvent tailMove = MotionEvent.obtain(down, down + 64, MotionEvent.ACTION_MOVE, 3,
                        ids, points, 0, 0, 1, 1, 0, 0,
                        android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
                try { assertTrue(plot.dispatchTouchEvent(tailMove)); } finally { tailMove.recycle(); }
                MotionEvent liftThird = MotionEvent.obtain(down, down + 80,
                        MotionEvent.ACTION_POINTER_UP | (2 << 8), 3, ids, points, 0, 0, 1, 1, 0, 0,
                        android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
                try { assertTrue(plot.dispatchTouchEvent(liftThird)); } finally { liftThird.recycle(); }
                MotionEvent twoMove = MotionEvent.obtain(down, down + 96, MotionEvent.ACTION_MOVE, 2,
                        new MotionEvent.PointerProperties[]{ids[0], ids[1]},
                        new MotionEvent.PointerCoords[]{points[0], points[1]}, 0, 0, 1, 1, 0, 0,
                        android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
                try { assertTrue(plot.dispatchTouchEvent(twoMove)); } finally { twoMove.recycle(); }
                MotionEvent liftSecond = MotionEvent.obtain(down, down + 112,
                        MotionEvent.ACTION_POINTER_UP | (1 << 8), 2,
                        new MotionEvent.PointerProperties[]{ids[0], ids[1]},
                        new MotionEvent.PointerCoords[]{points[0], points[1]}, 0, 0, 1, 1, 0, 0,
                        android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
                try { assertTrue(plot.dispatchTouchEvent(liftSecond)); } finally { liftSecond.recycle(); }
                MotionEvent lastUp = MotionEvent.obtain(down, down + 128, MotionEvent.ACTION_UP,
                        1, new MotionEvent.PointerProperties[]{ids[0]},
                        new MotionEvent.PointerCoords[]{points[0]}, 0, 0, 1, 1, 0, 0,
                        android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
                try { assertTrue(plot.dispatchTouchEvent(lastUp)); } finally { lastUp.recycle(); }

                assertEquals(0, rowSelections[0]);
                assertTrue(state.fgSelected);
                assertFalse(state.bgSelected);
                assertBound(state.fgLeftBound, start.segmentIndex, start.rowIndex);
                assertBound(state.fgRightBound, end.segmentIndex, end.rowIndex);
                assertBound(state.bgLeftBound, background.segmentIndex, background.rowIndex);
                assertBound(state.bgRightBound, background.segmentIndex, background.rowIndex);
                assertBound(plot.getFgLeftHandleRow(), start.segmentIndex, start.rowIndex);
                assertBound(plot.getFgRightHandleRow(), end.segmentIndex, end.rowIndex);

                // The next real DOWN must not inherit ignoreGestureTail or a stale slice.
                plot.armSlice(false);
                points[0].x = .50f * width;
                points[0].y = .40f * height;
                long next = SystemClock.uptimeMillis() + 16;
                MotionEvent restart = MotionEvent.obtain(next, next, MotionEvent.ACTION_DOWN,
                        1, new MotionEvent.PointerProperties[]{ids[0]},
                        new MotionEvent.PointerCoords[]{points[0]}, 0, 0, 1, 1, 0, 0,
                        android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
                try { assertTrue(plot.dispatchTouchEvent(restart)); } finally { restart.recycle(); }
                assertTrue("A fresh selection gesture must be accepted after the three-finger tail",
                        plot.drawingSlice());
                MotionEvent cancel = MotionEvent.obtain(next, next + 16, MotionEvent.ACTION_CANCEL,
                        1, new MotionEvent.PointerProperties[]{ids[0]},
                        new MotionEvent.PointerCoords[]{points[0]}, 0, 0, 1, 1, 0, 0,
                        android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
                try { assertTrue(plot.dispatchTouchEvent(cancel)); } finally { cancel.recycle(); }
                assertFalse(plot.drawingSlice());
                assertFalse(plot.sliceArmed());
                assertEquals(0, rowSelections[0]);
                assertBound(state.fgLeftBound, start.segmentIndex, start.rowIndex);
                assertBound(state.fgRightBound, end.segmentIndex, end.rowIndex);
            });
        } finally {
            model.clear();
            file.delete();
            state.onNewRecording("");
            state.compactGaps = compact;
            state.previewVisible = preview;
            state.chartMask = charts;
            state.autoScroll = auto;
            state.fitTime = fit;
            state.fitChannels = channels;
            state.sbin = bin;
        }
    }

    @Test public void pointerZeroLiftKeepsGestureWithRemainingFingerWithoutSelectingRows() {
        AtomSpectraSpectrogramData.Snapshot page = pausedData(400).takeSnapshot();
        assertNull("This view exercises the non-pinching multi-touch path", page.source);
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean compact = state.compactGaps, preview = state.previewVisible;
        boolean auto = state.autoScroll, fit = state.fitTime, channels = state.fitChannels;
        int charts = state.chartMask, bin = state.sbin;
        try {
            state.onNewRecording("");
            state.compactGaps = false;
            state.previewVisible = false;
            state.chartMask = 0;
            state.autoScroll = false;
            state.fitTime = false;
            state.fitChannels = false;
            state.sbin = 1;
            state.setSelection(page.atRow(0), page.atRow(0), page.atRow(0), page.atRow(0));
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                plot.layout(0, 0, 900, 900);
                plot.renderSpectrogram(page, state, false);
                final int[] rowSelections = {0};
                plot.setOnSpectrogramStateChangedListener(
                        new AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener() {
                            @Override public void onRowSelectionChanged() { rowSelections[0]++; }
                            @Override public void onVisibleChannelsChanged(int from, int to) {}
                        });
                MotionEvent.PointerProperties first = new MotionEvent.PointerProperties();
                MotionEvent.PointerProperties second = new MotionEvent.PointerProperties();
                first.id = 0;
                second.id = 1;
                first.toolType = second.toolType = MotionEvent.TOOL_TYPE_FINGER;
                MotionEvent.PointerCoords a = new MotionEvent.PointerCoords();
                MotionEvent.PointerCoords b = new MotionEvent.PointerCoords();
                for (boolean liftZero : new boolean[]{true, false}) {
                    plot.centerOn(page.atRow(100));
                    long down = SystemClock.uptimeMillis();
                    float x = plot.getWidth() * .5f, y = plot.getHeight() * .55f;
                    a.x = x - 16f;
                    a.y = y;
                    b.x = x + 16f;
                    b.y = y;
                    MotionEvent start = MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN,
                            1, new MotionEvent.PointerProperties[]{first},
                            new MotionEvent.PointerCoords[]{a}, 0, 0, 1, 1, 0, 0,
                            android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
                    try { assertTrue(plot.dispatchTouchEvent(start)); } finally { start.recycle(); }
                    MotionEvent secondDown = MotionEvent.obtain(down, down + 16,
                            MotionEvent.ACTION_POINTER_DOWN | (1 << 8), 2,
                            new MotionEvent.PointerProperties[]{first, second},
                            new MotionEvent.PointerCoords[]{a, b}, 0, 0, 1, 1, 0, 0,
                            android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
                    try { assertTrue(plot.dispatchTouchEvent(secondDown)); } finally { secondDown.recycle(); }

                    int lifted = liftZero ? 0 : 1;
                    MotionEvent pointerUp = MotionEvent.obtain(down, down + 32,
                            MotionEvent.ACTION_POINTER_UP | (lifted << 8), 2,
                            new MotionEvent.PointerProperties[]{first, second},
                            new MotionEvent.PointerCoords[]{a, b}, 0, 0, 1, 1, 0, 0,
                            android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
                    try { assertTrue(plot.dispatchTouchEvent(pointerUp)); } finally { pointerUp.recycle(); }

                    MotionEvent.PointerProperties keepId = liftZero ? second : first;
                    MotionEvent.PointerCoords keepPoint = liftZero ? b : a;
                    keepPoint.y -= Math.max(160f, 4f * plot.linePixels());
                    MotionEvent move = MotionEvent.obtain(down, down + 48, MotionEvent.ACTION_MOVE,
                            1, new MotionEvent.PointerProperties[]{keepId},
                            new MotionEvent.PointerCoords[]{keepPoint}, 0, 0, 1, 1, 0, 0,
                            android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
                    try {
                        assertTrue(plot.dispatchTouchEvent(move));
                        assertTrue("The surviving pointer must continue the pan", plot.scrollingTime());
                    } finally { move.recycle(); }

                    MotionEvent cancel = MotionEvent.obtain(down, down + 64, MotionEvent.ACTION_CANCEL,
                            1, new MotionEvent.PointerProperties[]{keepId},
                            new MotionEvent.PointerCoords[]{keepPoint}, 0, 0, 1, 1, 0, 0,
                            android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
                    try { assertTrue(plot.dispatchTouchEvent(cancel)); } finally { cancel.recycle(); }
                    assertFalse(plot.scrollingTime());
                    assertSame(page, plot.getSnapshot());
                    assertFalse(state.fgSelected || state.bgSelected);
                    assertBound(state.fgLeftBound, 0, 0);
                    assertBound(state.fgRightBound, 0, 0);
                    assertBound(state.bgLeftBound, 0, 0);
                    assertBound(state.bgRightBound, 0, 0);
                    assertEquals(0, rowSelections[0]);
                }
            });
        } finally {
            state.onNewRecording("");
            state.compactGaps = compact;
            state.previewVisible = preview;
            state.chartMask = charts;
            state.autoScroll = auto;
            state.fitTime = fit;
            state.fitChannels = channels;
            state.sbin = bin;
        }
    }

    @Test public void liftingFingerInCollapsedWindowDoesNotBlockNextSlice() throws Exception {
        checkResizeDuringPinch(true);
    }

    @Test public void addingFingerInCollapsedWindowDoesNotStartPinchWithThreePointers() throws Exception {
        checkResizeDuringPinch(false);
    }

    static void sendContacts(AtomSpectraSpectrogramView plot, long down, int step,
                                     int action, int count) {
        MotionEvent.PointerProperties[] ids = new MotionEvent.PointerProperties[count];
        MotionEvent.PointerCoords[] points = new MotionEvent.PointerCoords[count];
        for (int i = 0; i < count; i++) {
            ids[i] = new MotionEvent.PointerProperties();
            ids[i].id = i;
            ids[i].toolType = MotionEvent.TOOL_TYPE_FINGER;
            points[i] = new MotionEvent.PointerCoords();
            points[i].x = 400 + i * 75;
            points[i].y = 350 + i * 80 - (step >= 5 ? 160 : 0);
        }
        MotionEvent event = MotionEvent.obtain(down, down + step * 16L, action, count,
                ids, points, 0, 0, 1, 1, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
        try { assertTrue(plot.dispatchTouchEvent(event)); }
        finally { event.recycle(); }
    }

    @Test public void subThresholdPinchKeepsTimeAnchorSeparateFromChannelFit() throws Exception {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean preview = state.previewVisible, auto = state.autoScroll;
        boolean fit = state.fitTime, channels = state.fitChannels;
        int charts = state.chartMask, bin = state.sbin;
        int portrait = state.cbinPortrait, landscape = state.cbinLandscape;
        File file = new File(app.getCacheDir(), "pinch-axis-" + System.nanoTime() + ".aswf");
        model.clear();
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 1024)) {
                long[] counts = new long[1024];
                for (int i = 0; i < 128; i++) {
                    counts[i] = 1;
                    writer.write(counts, 1000000);
                }
                writer.complete();
            }
            SpectrogramArchive archive = new SpectrogramArchive();
            CancellationToken token = new CancellationToken();
            archive.append(new SpectrogramArchive.Part(file, 8, token));
            model.replace(archive.window(0, 128, token, ignored -> {}), archive, 0);
            state.onNewRecording(archive.id);
            state.previewVisible = state.autoScroll = state.fitChannels = false;
            state.chartMask = 0;
            state.fitTime = true;
            state.cbinPortrait = state.cbinLandscape = state.sbin = 1;
            AtomSpectraSpectrogramData.Snapshot page = model.takeSnapshot();
            state.project(page);
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                plot.layout(0, 0, 900, 1100);
                plot.renderSpectrogram(page, state, false);
                int[] changes = {0};
                plot.setOnSpectrogramStateChangedListener(new AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener() {
                    @Override public void onRowSelectionChanged() { fail("Unexpected selection"); }
                    @Override public void onVisibleChannelsChanged(int start, int end) {}
                    @Override public void onChannelPinch(int group, int offset,
                            SpectrogramUIViewState.EnergyRequest request) {
                        assertEquals(0, group);
                        assertEquals(0, offset);
                        assertNull(request);
                        changes[0]++;
                    }
                    @Override public void onTimePinch(int group, long focus, boolean overview,
                            AtomSpectraSpectrogramView.TimeAnchor point) { fail("Unexpected time grouping"); }
                });
                // Use exactly half the spectrum so the fit group is unambiguous on every density.
                int pitch = 1;
                while (plot.channelOffsetBins(pitch) == 0) pitch++;
                int width = plot.getWidth() + (512 - plot.channelBinsOnScreen()) * pitch;
                plot.layout(0, 0, width, plot.getHeight());
                assertEquals(512, plot.channelBinsOnScreen());
                assertEquals(511, plot.getVisibleEndChannel());
                assertNull(state.fitPoint);
                pinch(plot, true, false, .225f, .244f, .45f, () -> {}, () -> {});
                assertNull(state.fitPoint);
                assertEquals(0, changes[0]);
                pinch(plot, false, false, .24f, .26f, .45f, () -> {}, () -> {});
                assertNotNull(state.fitPoint);
                assertTrue(state.fitPoint.row >= 0 && state.fitPoint.row < page.totalRows());
                assertTrue(state.fitTime);
                assertEquals(0, changes[0]);
                pinch(plot, true, false, .005f, .20f, .45f, () -> {}, () -> {});
                assertEquals(1, changes[0]);
            });
        } finally {
            model.clear();
            file.delete();
            state.onNewRecording("");
            state.previewVisible = preview;
            state.chartMask = charts;
            state.autoScroll = auto;
            state.fitTime = fit;
            state.fitChannels = channels;
            state.sbin = bin;
            state.cbinPortrait = portrait;
            state.cbinLandscape = landscape;
        }
    }

    @Test public void timePinchFinishesOnFullPageLoadedUnderFingers() throws Exception {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean preview = state.previewVisible, auto = state.autoScroll;
        boolean fit = state.fitTime, channels = state.fitChannels;
        int charts = state.chartMask, bin = state.sbin;
        int portrait = state.cbinPortrait, landscape = state.cbinLandscape;
        File file = new File(app.getCacheDir(), "pinch-reload-" + System.nanoTime() + ".aswf");
        model.clear();
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 2)) {
                long[] counts = new long[2];
                for (int i = 0; i < 128; i++) {
                    counts[0] = i + 1;
                    writer.write(counts, 1000000);
                }
                writer.complete();
            }
            SpectrogramArchive archive = new SpectrogramArchive();
            CancellationToken token = new CancellationToken();
            archive.append(new SpectrogramArchive.Part(file, 8, token));
            model.replace(archive.window(0, 8, token, ignored -> {}), archive, 0);
            AtomSpectraSpectrogramData.Snapshot first = model.takeSnapshot();
            model.replace(archive.window(0, 128, token, ignored -> {}), archive, 0);
            state.onNewRecording(archive.id);
            state.previewVisible = state.autoScroll = state.fitChannels = false;
            state.chartMask = 0;
            state.fitTime = false;
            state.fitChannels = true;
            state.sbin = 2;
            AtomSpectraSpectrogramData.Snapshot page = model.takeSnapshot();
            state.project(first);
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                plot.layout(0, 0, 900, 1100);
                plot.renderSpectrogram(first, state, false);
                int[] changes = {0};
                plot.setOnSpectrogramStateChangedListener(new AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener() {
                    @Override public void onRowSelectionChanged() { fail("Unexpected selection"); }
                    @Override public void onVisibleChannelsChanged(int start, int end) {}
                    @Override public void onTimePinch(int group, long focus, boolean overview,
                            AtomSpectraSpectrogramView.TimeAnchor point) {
                        assertEquals(1, group);
                        assertNull(point);
                        assertTrue(focus >= 0 && focus < page.totalRows());
                        assertFalse(overview);
                        changes[0]++;
                    }
                });
                assertTrue(first.rowCount() < first.totalRows());
                assertNull(plot.rowAt(495));
                pinch(plot, false, true, .07f, .22f, .45f, () -> {
                    assertEquals(0, changes[0]);
                    state.project(page);
                    plot.renderSpectrogram(page, state, false);
                    assertSame(page, plot.getSnapshot());
                    assertEquals(page.totalRows(), page.rowCount());
                }, () -> {});
                assertEquals(1, changes[0]);
            });
        } finally {
            model.clear();
            file.delete();
            state.onNewRecording("");
            state.previewVisible = preview;
            state.chartMask = charts;
            state.autoScroll = auto;
            state.fitTime = fit;
            state.fitChannels = channels;
            state.sbin = bin;
            state.cbinPortrait = portrait;
            state.cbinLandscape = landscape;
        }
    }

    private static MotionEvent symmetricSpan(long down, float span, boolean start) {
        MotionEvent.PointerProperties a = new MotionEvent.PointerProperties();
        MotionEvent.PointerProperties b = new MotionEvent.PointerProperties();
        a.id = 0;
        b.id = 1;
        MotionEvent.PointerCoords top = new MotionEvent.PointerCoords();
        MotionEvent.PointerCoords bottom = new MotionEvent.PointerCoords();
        top.x = bottom.x = 400;
        top.y = -span / 2;
        bottom.y = span / 2;
        return MotionEvent.obtain(down, start ? down : down + 16,
                start ? MotionEvent.ACTION_POINTER_DOWN | 256 : MotionEvent.ACTION_MOVE, 2,
                new MotionEvent.PointerProperties[]{a, b}, new MotionEvent.PointerCoords[]{top, bottom},
                0, 0, 1, 1, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
    }

    @Test public void deferredZoomRejectsCollapsedDetachedAndRoundedSpans() throws Exception {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean fit = state.fitTime, auto = state.autoScroll;
        int charts = state.chartMask, bin = state.sbin;
        File file = new File(app.getCacheDir(), "zoom-limit-" + System.nanoTime() + ".aswf");
        model.clear();
        try {
            AtomSpectraSpectrogramData page = pausedData(128);
            AtomSpectraSpectrogramData.Snapshot detached = page.takeSnapshot();
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(file, "test", 2, 128));
            model.replace(page, archive, 0);
            AtomSpectraSpectrogramData.Snapshot attached = model.takeSnapshot();
            state.onNewRecording(archive.id);
            state.fitTime = state.autoScroll = false;
            state.chartMask = 0;
            state.sbin = 1;
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                plot.setOnSpectrogramStateChangedListener(new AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener() {
                    @Override public void onRowSelectionChanged() { fail("Unexpected selection"); }
                    @Override public void onVisibleChannelsChanged(int start, int end) {}
                    @Override public void onTimePinch(int group, long focus, boolean overview,
                            AtomSpectraSpectrogramView.TimeAnchor point) { fail("Unexpected zoom"); }
                });
                // Synthetic component input. Adjacent large floats can become equal after padding.
                float pad = testDp(28);
                int slop = android.view.ViewConfiguration.get(app).getScaledTouchSlop();
                float end = 0, start = 0;
                for (int power = 24; power <= 32 && end == 0; power++) {
                    float value = Math.scalb(1f, power);
                    for (int i = 0; i < 16; i++) {
                        float smaller = Math.nextAfter(value, 0);
                        if (value - smaller >= slop && value + pad == smaller + pad) {
                            start = smaller;
                            end = value;
                            break;
                        }
                        value = smaller;
                    }
                }
                assertTrue(end > start);
                long down = SystemClock.uptimeMillis();
                MotionEvent begin = symmetricSpan(down, start, true);
                MotionEvent move = symmetricSpan(down, end, false);
                try {
                    for (AtomSpectraSpectrogramData.Snapshot snapshot :
                            new AtomSpectraSpectrogramData.Snapshot[]{detached, attached}) {
                        AtomSpectraSpectrogramView.SelectionBound first = snapshot.atRow(0);
                        state.setSelection(first, first, first, first);
                        plot.layout(0, 0, 900, 900);
                        plot.renderSpectrogram(snapshot, state, false);
                        assertFalse(plot.continueTimeZoom(begin, move,
                                AtomSpectraSpectrogramView.PinchAxis.TIME, 1, 50, null));
                        assertSame(snapshot, plot.getSnapshot());
                    }
                    plot.layout(0, 0, 900, 1);
                    assertFalse(plot.continueTimeZoom(begin, move,
                            AtomSpectraSpectrogramView.PinchAxis.TIME, 1, 50, null));
                    assertSame(attached, plot.getSnapshot());
                    assertEquals(1, state.sbin);
                } finally {
                    begin.recycle();
                    move.recycle();
                }
            });
        } finally {
            model.clear();
            state.onNewRecording("");
            state.fitTime = fit;
            state.autoScroll = auto;
            state.chartMask = charts;
            state.sbin = bin;
        }
    }

    private void checkResizeDuringPinch(boolean lift) throws Exception {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean compact = state.compactGaps, preview = state.previewVisible, auto = state.autoScroll;
        boolean fit = state.fitTime, channels = state.fitChannels;
        int charts = state.chartMask, bin = state.sbin;
        File file = new File(app.getCacheDir(), "pinch-resize-" + System.nanoTime() + ".aswf");
        model.clear();
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 2)) {
                for (int i = 0; i < 1600; i++) writer.write(new long[]{i, 1}, 1000000);
                writer.complete();
            }
            SpectrogramArchive archive = new SpectrogramArchive();
            CancellationToken token = new CancellationToken();
            archive.append(new SpectrogramArchive.Part(file, 8, token));
            model.replace(archive.window(0, 1600, token, ignored -> {}), archive, 0);
            state.onNewRecording(archive.id);
            state.compactGaps = state.previewVisible = false;
            state.chartMask = 0;
            state.autoScroll = state.fitTime = false;
            state.fitChannels = true;
            state.sbin = 1;
            AtomSpectraSpectrogramData.Snapshot page = model.takeSnapshot();
            state.project(page);
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                plot.layout(0, 0, 800, 900);
                plot.renderSpectrogram(page, state, false);
                assertTrue(plot.isTouchInContentArea(400, 350));
                assertNotNull(plot.rowAt(350));
                long down = SystemClock.uptimeMillis();
                sendContacts(plot, down, 0, MotionEvent.ACTION_DOWN, 1);
                if (!lift) plot.layout(0, 0, 800, 1);
                sendContacts(plot, down, 1, MotionEvent.ACTION_POINTER_DOWN | (1 << 8), 2);
                if (lift) {
                    plot.layout(0, 0, 800, 1);
                    sendContacts(plot, down, 2, MotionEvent.ACTION_POINTER_UP | (1 << 8), 2);
                    plot.layout(0, 0, 800, 900);
                } else {
                    plot.layout(0, 0, 800, 900);
                    sendContacts(plot, down, 2, MotionEvent.ACTION_POINTER_DOWN | (2 << 8), 3);
                    sendContacts(plot, down, 3, MotionEvent.ACTION_POINTER_UP | (2 << 8), 3);
                    sendContacts(plot, down, 4, MotionEvent.ACTION_POINTER_UP | (1 << 8), 2);
                }
                sendContacts(plot, down, 5, MotionEvent.ACTION_MOVE, 1);
                if (!lift) assertTrue("The remaining finger can still scroll", plot.scrollingTime());
                sendContacts(plot, down, 6, MotionEvent.ACTION_UP, 1);
                assertEquals(1, state.sbin);
                assertEquals(0, state.intervalBin);
                plot.armSlice(false);
                assertTrue(plot.sliceArmed());
                sendContacts(plot, down + 150, 0, MotionEvent.ACTION_DOWN, 1);
                assertTrue("A new slice must start after the previous contact ended", plot.drawingSlice());
                sendContacts(plot, down + 150, 1, MotionEvent.ACTION_CANCEL, 1);
                assertFalse(plot.drawingSlice());
            });
        } finally {
            model.clear();
            state.onNewRecording("");
            state.compactGaps = compact;
            state.previewVisible = preview;
            state.chartMask = charts;
            state.autoScroll = auto;
            state.fitTime = fit;
            state.fitChannels = channels;
            state.sbin = bin;
            if (file.exists()) assertTrue(file.delete());
        }
    }

    @Test public void stretchedIntervalPansAccumulateFractionalStepsAndKeepGapsWhole() {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean compact = state.compactGaps, preview = state.previewVisible, auto = state.autoScroll, fit = state.fitTime, channels = state.fitChannels;
        int charts = state.chartMask, sbin = state.sbin;
        try {
            for (boolean gapped : new boolean[]{false, true}) {
                AtomSpectraSpectrogramData.Snapshot page = (gapped ? pausedData(300, 300) : pausedData(600)).takeSnapshot();
                state.onNewRecording("");
                state.compactGaps = state.previewVisible = false;
                state.chartMask = 0;
                state.setSelection(page.atRow(0), page.atRow(0), page.atRow(0), page.atRow(0));
                state.autoScroll = state.fitTime = false;
                state.sbin = 1;
                InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                    AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                    plot.layout(0, 0, 900, 900);
                    plot.renderSpectrogram(page, state, false);
                    int height = plot.spectrogramPlotHeightPx(plot.getHeight());
                    int interval = plot.linesPerScreen() / 2 + 1;
                    while (height % interval == 0) interval++;
                    state.intervalBin = 1;
                    state.intervalLines = interval;
                    plot.renderSpectrogram(page, state, false);
                    int pitch = plot.linePixels();
                    assertTrue(interval < plot.linesPerScreen() && pitch * interval < height);
                    plot.centerOn(page.atRow(gapped ? 150 : 300));
                    int before = state.verticalOffsetPx;
                    int initial = android.view.ViewConfiguration.get(app).getScaledTouchSlop() + 40;
                    int steps = gapped ? 8 : 80;
                    boolean paused = panInOnePixelSteps(plot, state, plot.getWidth() * .5f,
                            plot.getHeight() * .5f, initial, steps);
                    int moved = state.verticalOffsetPx - before;
                    if (gapped) {
                        assertFalse("Gap rows scroll in whole pixels", paused);
                        assertEquals(initial + steps, moved);
                    } else {
                        assertTrue("Subpixel steps must accumulate", paused);
                        assertEquals(Math.round((initial + steps) * pitch / (height / (float) interval)), moved, 1);
                    }
                });
            }
        } finally {
            state.onNewRecording("");
            state.compactGaps = compact;
            state.previewVisible = preview;
            state.autoScroll = auto;
            state.fitTime = fit;
            state.fitChannels = channels;
            state.chartMask = charts;
            state.sbin = sbin;
        }
    }

    private static boolean panInOnePixelSteps(AtomSpectraSpectrogramView plot, SpectrogramUIViewState state,
                                              float x, float y, int initial, int steps) {
        long now = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, x, y, 0);
        try { assertTrue(plot.dispatchTouchEvent(down)); } finally { down.recycle(); }
        boolean paused = false;
        int previous = state.verticalOffsetPx;
        for (int i = 0; i <= steps; i++) {
            y -= i == 0 ? initial : 1;
            MotionEvent move = MotionEvent.obtain(now, now + (i + 1) * 10L, MotionEvent.ACTION_MOVE, x, y, 0);
            try { assertTrue(plot.dispatchTouchEvent(move)); } finally { move.recycle(); }
            if (i > 0 && state.verticalOffsetPx == previous) paused = true;
            previous = state.verticalOffsetPx;
        }
        MotionEvent cancel = MotionEvent.obtain(now, now + (steps + 2) * 10L, MotionEvent.ACTION_CANCEL, x, y, 0);
        try { plot.dispatchTouchEvent(cancel); } finally { cancel.recycle(); }
        return paused;
    }

    @Test public void zeroExposureHasNoSelectablePeakEvenAcrossZero() {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
        data.addWindowSegment(Uri.EMPTY, 8, 0, "A");
        data.addDelta(new long[]{9, 0}, 0, 1000, new double[]{0, 1}, RowTelemetry.EMPTY);
        AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
        try {
            state.onNewRecording("");
            state.setSelection(page.atRow(0), page.atRow(0), page.atRow(0), page.atRow(0));
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                long[] selected = {-1, -1};
                plot.setOnSpectrogramStateChangedListener(new AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener() {
                    @Override public void onRowSelectionChanged() {}
                    @Override public void onVisibleChannelsChanged(int start, int end) {}
                    @Override public void onRateSelection(long first, long last) {
                        selected[0] = first;
                        selected[1] = last;
                    }
                });
                plot.layout(0, 0, 900, 600);
                plot.renderSpectrogram(page, state, false);
                float y = plot.probeY(0);
                assertNotNull(plot.rowAt(y));
                // The normal UI uses a zero lower bound. Exercise the range API independently.
                plot.rateTap(y, true, -2, 2);
                assertArrayEquals(new long[]{-1, -1}, selected);
                plot.rateTap(y, false, 0, Double.MAX_VALUE);
                assertArrayEquals(new long[]{0, 0}, selected);
            });
        } finally {
            state.onNewRecording("");
        }
    }

    @Test public void rateTapFiltersCandidatesAndSelectsExactPeakNearPause() {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean compact = state.compactGaps, auto = state.autoScroll, fit = state.fitTime, channels = state.fitChannels; int charts = state.chartMask, bin = state.sbin;
        try {
            state.onNewRecording(""); state.compactGaps = true; state.chartMask = 0; state.fitTime = state.autoScroll = false; state.sbin = 1;
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.addWindowSegment(Uri.EMPTY, 8, 0, "A");
            for (int i = 0; i < 3; i++) addRateRow(data, 2, (i + 1) * 1000L);
            addRateRow(data, 6, 4000);
            data.addWindowSegment(Uri.EMPTY, 8, 0, "B");
            addRateRow(data, 2, 10000);
            addRateRow(data, 10, 11000);
            AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                long[] selected = {-1, -1};
                plot.setOnSpectrogramStateChangedListener(new AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener() {
                    @Override public void onRowSelectionChanged() {}
                    @Override public void onVisibleChannelsChanged(int start, int end) {}
                    @Override public void onRateSelection(long first, long last) { selected[0] = first; selected[1] = last; }
                });
                plot.layout(0, 0, 900, 600);
                plot.rateTap(100f, true, 6, 6);
                assertEquals(-1L, selected[0]);
                state.setSelection(page.atRow(0), page.atRow(0), page.atRow(0), page.atRow(0));
                plot.renderSpectrogram(page, state, false);
                float gapY = (plot.probeY(3) + plot.probeY(4)) / 2;
                assertNull(plot.rowAt(gapY));
                plot.rateTap(gapY, true, 6, 6); assertEquals(-1L, selected[0]);
                // The normal long press accepts all rates. A narrower component-level range
                // also exercises the search across the pause when the nearest sample is outside it.
                plot.rateTap(plot.probeY(4), true, 0, Double.MAX_VALUE);
                assertArrayEquals(new long[]{4, 4}, selected);
                plot.rateTap(plot.probeY(4), true, 6, 6);
                assertArrayEquals(new long[]{3, 3}, selected);
                selected[0] = selected[1] = -1;
                plot.rateTap(plot.probeY(4), true, 100, 100);
                assertArrayEquals(new long[]{-1, -1}, selected);
            });
        } finally {
            state.onNewRecording("");
            state.compactGaps = compact; state.chartMask = charts;
            state.autoScroll = auto; state.fitTime = fit; state.fitChannels = channels; state.sbin = bin;
        }
    }

    @Test public void inspectPauseSearchesOnlyVisibleRowsAfterCrossingPause() {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean compact = state.compactGaps, auto = state.autoScroll, fit = state.fitTime, channels = state.fitChannels; int charts = state.chartMask, bin = state.sbin;
        try {
            state.onNewRecording(""); state.compactGaps = true; state.chartMask = 0; state.fitTime = state.autoScroll = false; state.sbin = 1;
            float axis = testDp(43), left = axis - testDp(10) - testDp(3), x = left + 1f;
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                plot.layout(0, 0, 900, 600);
                assertFalse(plot.inspectPause(x, 0f, null));
                AtomSpectraSpectrogramData.Snapshot first = pausedData(4, 4).takeSnapshot();
                state.setSelection(first.atRow(0), first.atRow(0), first.atRow(0), first.atRow(0));
                plot.renderSpectrogram(first, state, false);
                assertFalse(plot.inspectPause(x, plot.probeY(0), null));
                AtomSpectraSpectrogramData data = pausedData(46, 46);
                SpectrogramArchive archive = new SpectrogramArchive();
                archive.append(new SpectrogramArchive.Part(new File(app.getCacheDir(), "A"), "A", 2, 46)); archive.append(new SpectrogramArchive.Part(new File(app.getCacheDir(), "B"), "B", 2, 80));
                AtomSpectraSpectrogramData loaded = new AtomSpectraSpectrogramData(); loaded.replace(data, archive, 0);
                AtomSpectraSpectrogramData.Snapshot page = loaded.takeSnapshot();
                int pitch = plot.linePixels();
                state.setSelection(page.atRow(0), page.atRow(0), page.atRow(0), page.atRow(0));
                plot.layout(0, 0, 900, plot.getHeight() - plot.spectrogramPlotHeightPx(plot.getHeight()) + 2 * pitch);
                plot.renderSpectrogram(page, state, false);
                plot.alignTop(page.atRow(45));
                assertFalse(plot.inspectPause(left - 1, 0f, null)); assertFalse(plot.inspectPause(axis + 1, 0f, null));
                assertFalse(plot.inspectPause(x, -1f, null));
                assertTrue(plot.inspectPause(x, plot.probeY(45) + pitch, null));
                plot.alignTop(page.atRow(46));
                assertFalse(plot.inspectPause(x, plot.probeY(46), null));
            });
        } finally {
            state.onNewRecording("");
            state.compactGaps = compact; state.chartMask = charts;
            state.autoScroll = auto; state.fitTime = fit; state.fitChannels = channels; state.sbin = bin;
        }
    }

    private static void addRateRow(AtomSpectraSpectrogramData data, long counts, long start) {
        data.addDelta(new long[]{counts, 0}, 1, start + 1000, new double[]{0, 1}, RowTelemetry.EMPTY);
    }
    private static final class AxisDraws extends Canvas {
        final float baseline; final String unitText;
        int texts, numeric, ticks; String unit; float unitX, unitY; Paint.Align align;
        AxisDraws(float baseline, String unitText) { this.baseline = baseline; this.unitText = unitText; }
        @Override public void drawBitmap(Bitmap b, Rect src, Rect dst, Paint p) {}
        @Override public void drawText(String text, float x, float y, Paint paint) {
            texts++;
            if (unitText.equals(text)) { unit = text; unitX = x; unitY = y; align = paint.getTextAlign(); }
            else if (paint.getTextAlign() == Paint.Align.CENTER && text.matches("[0-9]+")) numeric++;
        }
        @Override public void drawLine(float x, float y, float x2, float y2, Paint paint) {
            if (Math.abs(y - baseline) <= 1 && x == x2 && y2 > y) ticks++;
        }
    }
    @Test public void energyAxisSuppressesTicksForNonFiniteRangeAndUnrepresentableStep() {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean fit = state.fitTime, channels = state.fitChannels; int bin = state.sbin, cp = state.cbinPortrait, cl = state.cbinLandscape, charts = state.chartMask;
        try {
            state.onNewRecording(""); state.fitTime = false; state.fitChannels = true; state.sbin = 1; state.cbinPortrait = state.cbinLandscape = 1; state.chartMask = 0;
            int width = testDp(2000), height = testDp(400);
            String unit = app.getString(R.string.spg_kev);
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                for (int c = 0; c < 2; c++) {
                    AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
                    data.addWindowSegment(Uri.EMPTY, 8, 0, "energy-axis");
                    long[] counts = new long[c == 0 ? 3 : 2]; counts[0] = 1;
                    data.addDelta(counts, 1, 1700000000000L,
                            c == 0 ? new double[]{0, 1e308} : new double[]{1e18, 256}, RowTelemetry.EMPTY);
                    AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                    plot.layout(0, 0, width, height);
                    AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
                    state.setSelection(page.atRow(0), page.atRow(0), page.atRow(0), page.atRow(0));
                    plot.renderSpectrogram(page, state, false);
                    int baseline = plot.spectrogramPlotHeightPx(height);
                    AxisDraws canvas = new AxisDraws(baseline, unit);
                    plot.draw(canvas);
                    assertEquals(0, canvas.numeric);
                    assertEquals(0, canvas.ticks);
                    if (c == 0) assertNull(canvas.unit);
                    else {
                        assertEquals(unit, canvas.unit);
                        assertEquals(Paint.Align.RIGHT, canvas.align);
                        assertEquals(width, canvas.unitX, 1f);
                        assertTrue(canvas.unitY > baseline);
                    }
                }
            });
        } finally {
            state.onNewRecording("");
            state.fitTime = fit; state.fitChannels = channels; state.sbin = bin; state.cbinPortrait = cp; state.cbinLandscape = cl; state.chartMask = charts;
        }
    }

    @Test public void narrowViewSkipsAcquisitionLabelsWithoutHorizontalRoom() {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean fit = state.fitTime, channels = state.fitChannels; int bin = state.sbin, cp = state.cbinPortrait, cl = state.cbinLandscape, charts = state.chartMask;
        try {
            state.onNewRecording(""); state.fitTime = false; state.fitChannels = true; state.sbin = 1; state.cbinPortrait = state.cbinLandscape = 1; state.chartMask = 0;
            int height = testDp(300);
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.addWindowSegment(Uri.EMPTY, 8, 0, "narrow-axis");
            data.addDelta(new long[]{1, 1}, 1, 1700000000000L, new double[0], RowTelemetry.EMPTY);
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                plot.layout(0, 0, testDp(300), height);
                AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
                state.setSelection(page.atRow(0), page.atRow(0), page.atRow(0), page.atRow(0));
                plot.renderSpectrogram(page, state, false);
                plot.layout(0, 0, 1, height);
                AxisDraws canvas = new AxisDraws(plot.spectrogramPlotHeightPx(height), app.getString(R.string.spg_kev));
                plot.draw(canvas);
                assertEquals(0, canvas.texts);
                assertEquals(0, canvas.numeric);
            });
        } finally {
            state.onNewRecording("");
            state.fitTime = fit; state.fitChannels = channels; state.sbin = bin; state.cbinPortrait = cp; state.cbinLandscape = cl; state.chartMask = charts;
        }
    }
    @Test public void tinyOrRoundedRepeatPinchDoesNotPublishANewTarget() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            SpectrogramUIViewState state = SpectrogramUIViewState.instance;
            int bin = state.sbin, charts = state.chartMask;
            boolean fit = state.fitTime, auto = state.autoScroll, preview = state.previewVisible;
            try {
                for (boolean pause : new boolean[]{true, false}) {
                    SpectrogramArchive source = new SpectrogramArchive();
                    source.append(new SpectrogramArchive.Part(new File(app.getCacheDir(), "first"), "test", 2, pause ? 300 : 600));
                    if (pause) source.append(new SpectrogramArchive.Part(new File(app.getCacheDir(), "second"), "test", 2, 300));
                    AtomSpectraSpectrogramData loaded = new AtomSpectraSpectrogramData();
                    loaded.replace(pause ? pausedData(300, 300) : pausedData(600), source, 0);
                    AtomSpectraSpectrogramData.Snapshot page = loaded.takeSnapshot();
                    state.onNewRecording(source.id);
                    state.fitTime = state.autoScroll = state.previewVisible = false;
                    state.chartMask = 0;
                    state.selectRegion(false);
                    state.setSelection(page.atRow(0), page.atRow(0), page.atRow(10), page.atRow(20));
                    AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                    plot.layout(0, 0, 1000, 1600);
                    plot.renderSpectrogram(page, state, false);
                    plot.setOnSpectrogramStateChangedListener(new AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener() {
                        @Override public void onRowSelectionChanged() { fail("unexpected selection change"); }
                        @Override public void onVisibleChannelsChanged(int first, int last) {}
                        @Override public void onTimePinch(int group, long row, boolean fit,
                                AtomSpectraSpectrogramView.TimeAnchor point) { fail("unchanged group requested"); }
                    });
                    float pad = testDp(28), middle = plot.spectrogramPlotHeightPx(plot.getHeight()) * .5f;
                    long now = SystemClock.uptimeMillis();
                    MotionEvent start = symmetricSpan(now, 8 * pad, true);
                    start.offsetLocation(0, middle);
                    try {
                        for (float span : new float[]{7.45f, 6.5f}) {
                            MotionEvent end = symmetricSpan(now, span * pad, false);
                            end.setAction(MotionEvent.ACTION_POINTER_UP | 256);
                            end.offsetLocation(0, middle);
                            try {
                                assertTrue((8 - span) * pad > android.view.ViewConfiguration.get(app).getScaledTouchSlop());
                                assertFalse(plot.continueTimeZoom(start, end,
                                        AtomSpectraSpectrogramView.PinchAxis.TIME, 1, 150, null));
                                assertEquals(10, plot.sliceFirst());
                                assertEquals(20, plot.sliceLast());
                                assertEquals(1, state.sbin);
                            } finally { end.recycle(); }
                        }
                    } finally { start.recycle(); }
                }
            } finally {
                state.onNewRecording("");
                state.sbin = bin;
                state.chartMask = charts;
                state.fitTime = fit;
                state.autoScroll = auto;
                state.previewVisible = preview;
            }
        });
    }

    @Test public void continuedPendingZoomKeepsRowGroupsAndGoal() {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean preview = state.previewVisible, auto = state.autoScroll, fit = state.fitTime; int charts = state.chartMask, bin = state.sbin;
        try {
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app); plot.layout(0, 0, 900, 900);
                int lines = plot.linesPerScreen(), total = 4 * lines + 1, fitGroup = 1 + (total - 1) / lines;
                SpectrogramArchive source = new SpectrogramArchive();
                source.append(new SpectrogramArchive.Part(new File(app.getCacheDir(), "zoom"), "test", 2, total));
                AtomSpectraSpectrogramData loaded = new AtomSpectraSpectrogramData();
                loaded.replace(pausedData(total), source, 0);
                AtomSpectraSpectrogramData.Snapshot page = loaded.takeSnapshot();
                state.onNewRecording(""); state.previewVisible = state.autoScroll = state.fitTime = false;
                state.chartMask = 0; state.sbin = 1; state.setSelection(page.atRow(0), page.atRow(0), page.atRow(0), page.atRow(0));
                plot.renderSpectrogram(page, state, false);
                int row = 2 * lines + 1, capacity = Math.max(1, lines / 2);
                AtomSpectraSpectrogramView.TimeAnchor pending = new AtomSpectraSpectrogramView.TimeAnchor(row, 0, .5f, capacity);
                AtomSpectraSpectrogramView.TimeAnchor raw = new AtomSpectraSpectrogramView.TimeAnchor(row, 0, .5f, 0);
                long now = SystemClock.uptimeMillis(); float pad = testDp(28);
                MotionEvent start = symmetricSpan(now, 8 * pad, true), move = symmetricSpan(now, 1.25f * pad, false);
                MotionEvent up = MotionEvent.obtain(move), same = symmetricSpan(now, 8 * pad, false), fitUp = symmetricSpan(now, .5f * pad, false);
                up.setAction(MotionEvent.ACTION_POINTER_UP | 256); same.setAction(MotionEvent.ACTION_POINTER_UP | 256);
                fitUp.setAction(MotionEvent.ACTION_POINTER_UP | 256);
                float mid = plot.spectrogramPlotHeightPx(plot.getHeight()) * .5f;
                for (MotionEvent e : new MotionEvent[]{start, move, up, same, fitUp}) e.offsetLocation(0, mid);
                same.offsetLocation(0, mid * .125f);
                int[] group = {0}; long[] goal = {-1}; boolean[] overview = {false}; AtomSpectraSpectrogramView.TimeAnchor[] point = {null};
                plot.setOnSpectrogramStateChangedListener(new AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener() {
                    @Override public void onRowSelectionChanged() {}
                    @Override public void onVisibleChannelsChanged(int from, int to) {}
                    @Override public void onTimePinch(int g, long focus, boolean full, AtomSpectraSpectrogramView.TimeAnchor p) { group[0] = g; goal[0] = focus; overview[0] = full; point[0] = p; }
                });
                try {
                    assertTrue(plot.continueTimeZoom(start, move, AtomSpectraSpectrogramView.PinchAxis.TIME, 1, total / 2, pending));
                    assertTrue(plot.continueTimeZoom(start, up, AtomSpectraSpectrogramView.PinchAxis.TIME, 1, total / 2, pending));
                    assertEquals(1, group[0]); assertEquals(row, point[0].row); assertEquals(0f, point[0].fraction, 0f);
                    assertEquals(0, point[0].rawLines); assertEquals(point[0].center(total, lines, 1), goal[0]);
                    assertTrue(plot.continueTimeZoom(start, same, AtomSpectraSpectrogramView.PinchAxis.TIME, 1, total / 2, pending));
                    assertTrue(point[0].focus > .5f);
                    assertEquals(capacity, point[0].rawLines); assertEquals(1, group[0]); assertEquals(row, point[0].row);
                    assertEquals(0f, point[0].fraction, 1e-4f); assertEquals(point[0].center(total, capacity, 1), goal[0]);
                    assertTrue(plot.continueTimeZoom(start, up, AtomSpectraSpectrogramView.PinchAxis.TIME, 1, total / 2, raw));
                    assertEquals(4, group[0]); assertFalse(overview[0]); assertEquals(point[0].center(total, lines, 4), goal[0]);
                    assertTrue(plot.continueTimeZoom(start, fitUp, AtomSpectraSpectrogramView.PinchAxis.TIME, 1, total / 2, raw));
                    assertEquals(fitGroup, group[0]); assertTrue(overview[0]); assertEquals(point[0].center(total, lines, fitGroup), goal[0]);
                    SpectrogramArchive small = new SpectrogramArchive();
                    small.append(new SpectrogramArchive.Part(new File(app.getCacheDir(), "small"), "test", 2, lines));
                    loaded.replace(pausedData(lines), small, 0);
                    AtomSpectraSpectrogramData.Snapshot shorter = loaded.takeSnapshot();
                    state.setSelection(shorter.atRow(0), shorter.atRow(0), shorter.atRow(0), shorter.atRow(0)); plot.renderSpectrogram(shorter, state, false);
                    // A fresh contraction from an already fitted overview may continue past fit.
                    assertTrue(plot.continueTimeZoom(start, up, AtomSpectraSpectrogramView.PinchAxis.TIME, 1, lines / 2, null));
                    assertEquals(4, group[0]);
                    assertFalse(overview[0]);
                    assertEquals(lines / 2, point[0].row);
                    assertEquals(point[0].center(lines, lines, 4), goal[0]);
                } finally { start.recycle(); move.recycle(); up.recycle(); same.recycle(); fitUp.recycle(); }
            });
        } finally {
            state.onNewRecording(""); state.previewVisible = preview; state.autoScroll = auto; state.fitTime = fit;
            state.chartMask = charts; state.sbin = bin;
        }
    }

    @Test public void continuedZoomRejectsMissingRowsOnPartialPausedPage() {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean compact = state.compactGaps, preview = state.previewVisible, auto = state.autoScroll, fit = state.fitTime; int charts = state.chartMask, bin = state.sbin;
        try {
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(new File(app.getCacheDir(), "A"), "A", 2, 45));
            archive.append(new SpectrogramArchive.Part(new File(app.getCacheDir(), "B"), "B", 2, 75));
            AtomSpectraSpectrogramData loaded = new AtomSpectraSpectrogramData(); loaded.replace(pausedData(45, 45), archive, 0);
            AtomSpectraSpectrogramData.Snapshot page = loaded.takeSnapshot();
            assertEquals(120, page.totalRows()); assertEquals(90, page.rowCount()); assertNull(page.atRow(100));
            state.onNewRecording(""); state.compactGaps = true; state.previewVisible = state.autoScroll = state.fitTime = false;
            state.chartMask = 0; state.sbin = 1; state.setSelection(page.atRow(0), page.atRow(0), page.atRow(0), page.atRow(0));
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app); plot.layout(0, 0, 900, 1200); plot.renderSpectrogram(page, state, false);
                long now = SystemClock.uptimeMillis(); float pad = testDp(28);
                MotionEvent start = symmetricSpan(now, 8 * pad, true), move = symmetricSpan(now, 1.25f * pad, false);
                try {
                    plot.setOnSpectrogramStateChangedListener(new AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener() {
                        @Override public void onRowSelectionChanged() { fail("unexpected selection change"); }
                        @Override public void onVisibleChannelsChanged(int first, int last) {}
                    });
                    float mid = plot.spectrogramPlotHeightPx(plot.getHeight()) * .5f;
                    start.offsetLocation(0, mid);
                    move.offsetLocation(0, mid);
                    assertFalse(plot.continueTimeZoom(start, move, AtomSpectraSpectrogramView.PinchAxis.TIME, 1, 60, new AtomSpectraSpectrogramView.TimeAnchor(100, .25f, .5f, 1)));
                    assertFalse(plot.continueTimeZoom(start, move, AtomSpectraSpectrogramView.PinchAxis.TIME, 1, 100, null));
                    assertTrue(plot.continueTimeZoom(start, move, AtomSpectraSpectrogramView.PinchAxis.TIME, 1, 60, new AtomSpectraSpectrogramView.TimeAnchor(20, .25f, .5f, Math.max(1, plot.linesPerScreen() / 2))));
                } finally { start.recycle(); move.recycle(); }
            });
        } finally {
            state.onNewRecording(""); state.compactGaps = compact; state.previewVisible = preview; state.autoScroll = auto; state.fitTime = fit; state.chartMask = charts; state.sbin = bin;
        }
    }

    @Test public void returnedVerticalPinchAtUnitFactorKeepsRowAnchorAndRenderedFrame() {
        checkNeutralPinch(false);
        checkNeutralPinch(true);
    }

    private void checkNeutralPinch(boolean live) {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean fit = state.fitTime;
        boolean auto = state.autoScroll;
        int charts = state.chartMask;
        int bin = state.sbin;
        try {
            AtomSpectraSpectrogramData raw = new AtomSpectraSpectrogramData();
            raw.addWindowSegment(Uri.EMPTY, 8, 0, "test");
            for (int i = 0; i < 600; i++) {
                long level = (i & 1) == 0 ? 1000 : 1;
                raw.addDelta(new long[]{level, 1}, 1, 10000L + i * 1000L,
                        new double[]{0, 1}, RowTelemetry.EMPTY);
            }
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(
                    new File(app.getCacheDir(), "neutral-pinch"), "test", 2, 600));
            archive.live = live;
            AtomSpectraSpectrogramData loaded = new AtomSpectraSpectrogramData();
            loaded.replace(raw, archive, 0);
            AtomSpectraSpectrogramData.Snapshot page = loaded.takeSnapshot();
            state.onNewRecording(archive.id);
            state.fitTime = state.autoScroll = false;
            state.chartMask = 0;
            state.sbin = 1;
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                plot.layout(0, 0, 900, 900);
                int height = plot.spectrogramPlotHeightPx(900);
                int interval = height % 31 == 0 ? 37 : 31;
                int pivot = live ? 600 - interval + 5 : 100;
                if (!live) assertNotEquals(0L, (long) pivot * height % interval);
                state.intervalBin = 1;
                state.intervalLines = interval;
                state.autoScroll = live;
                state.project(page);
                plot.renderSpectrogram(page, state, live);
                if (!live) plot.alignTop(page.atRow(pivot));
                Bitmap before = Bitmap.createBitmap(900, 900, Bitmap.Config.ARGB_8888);
                plot.draw(new Canvas(before));
                float anchor = projectedY(plot, pivot);
                long down = SystemClock.uptimeMillis();
                float span = 4 * testDp(28);
                float middle = height * .5f;
                MotionEvent press = MotionEvent.obtain(down, down,
                        MotionEvent.ACTION_DOWN, 400, middle, 0);
                MotionEvent start = symmetricSpan(down, span, true);
                MotionEvent widen = symmetricSpan(down, span * 1.5f, false);
                MotionEvent back = symmetricSpan(down, span, false);
                start.offsetLocation(0, middle);
                widen.offsetLocation(0, middle);
                back.offsetLocation(0, middle);
                Bitmap frame = null;
                try {
                    assertTrue(plot.dispatchTouchEvent(press));
                    assertTrue(plot.dispatchTouchEvent(start));
                    assertTrue(plot.dispatchTouchEvent(widen));
                    assertTrue(plot.dispatchTouchEvent(back));
                    frame = Bitmap.createBitmap(900, 900, Bitmap.Config.ARGB_8888);
                    plot.draw(new Canvas(frame));
                    assertEquals(anchor, projectedY(plot, pivot), 0f);
                    assertTrue("A returned vertical pinch must keep the rendered frame",
                            before.sameAs(frame));
                    if (live) {
                        loaded.addDelta(new long[]{1000, 1}, 1, 610000L, new double[]{0, 1}, RowTelemetry.EMPTY);
                        AtomSpectraSpectrogramData.Snapshot next = loaded.takeSnapshot();
                        assertEquals(601, next.totalRows());
                        plot.renderSpectrogram(next, state, true);
                        assertTrue(anchor > 0);
                        assertEquals("Live row moved the anchor", anchor, projectedY(plot, pivot), 1f);
                    }
                } finally {
                    back.setAction(MotionEvent.ACTION_CANCEL);
                    plot.dispatchTouchEvent(back);
                    for (MotionEvent event : new MotionEvent[]{press, start, widen, back})
                        event.recycle();
                    before.recycle();
                    if (frame != null) frame.recycle();
                }
            });
        } finally {
            state.onNewRecording("");
            state.fitTime = fit;
            state.autoScroll = auto;
            state.chartMask = charts;
            state.sbin = bin;
        }
    }


    @Test public void partialPageManualIntervalPreviewChangesPitchAndRestoresAnchor() {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean fit = state.fitTime;
        boolean channels = state.fitChannels;
        boolean auto = state.autoScroll;
        boolean preview = state.previewVisible;
        int charts = state.chartMask;
        int bin = state.sbin;
        try {
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(
                    new File(app.getCacheDir(), "partial-preview"), "test", 2, 1800));
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.replace(pausedData(900), archive, 0);
            AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
            assertEquals(1800, page.totalRows());
            assertEquals(900, page.rowCount());
            state.onNewRecording(archive.id);
            state.fitTime = false;
            state.autoScroll = false;
            state.previewVisible = false;
            state.chartMask = 0;
            state.sbin = 3;
            state.intervalBin = 3;
            state.intervalLines = 100;
            state.project(page);
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                plot.layout(0, 0, 900, 900);
                plot.renderSpectrogram(page, state, false);
                plot.centerOn(page.atRow(450));
                int manualPitch = plot.linePixels();
                float manualY = projectedY(plot, 450);
                float manualStep = projectedY(plot, 453) - manualY;
                AtomSpectraSpectrogramView.SelectionBound manualAnchor =
                        plot.captureViewportCenterAnchor();
                assertNotNull(manualAnchor);
                assertTrue(manualStep > 0);
                plot.previewZoom(1, page.atRow(450), false);
                int previewPitch = plot.linePixels();
                assertTrue(previewPitch != manualPitch);
                float previewY = projectedY(plot, 450);
                float previewStep = projectedY(plot, 453) - previewY;
                assertEquals(previewPitch, previewStep, .01f);
                float center = plot.spectrogramPlotHeightPx(plot.getHeight()) / 2f;
                assertEquals(center, previewY, previewPitch);
                assertBound(plot.captureViewportCenterAnchor(), 0, 450);
                assertEquals(3, state.intervalBin);
                assertEquals(100, state.intervalLines);
                plot.clearZoomPreview();
                assertEquals(manualPitch, plot.linePixels());
                assertBound(plot.captureViewportCenterAnchor(),
                        manualAnchor.segmentIndex, manualAnchor.rowIndex);
                assertEquals(manualY, projectedY(plot, 450), .01f);
                assertEquals(manualStep, projectedY(plot, 453) - projectedY(plot, 450), .01f);
                assertEquals(3, state.intervalBin);
                assertEquals(100, state.intervalLines);
            });
        } finally {
            state.onNewRecording("");
            state.fitTime = fit;
            state.fitChannels = channels;
            state.autoScroll = auto;
            state.previewVisible = preview;
            state.chartMask = charts;
            state.sbin = bin;
        }
    }

    @Test
    public void manualIntervalWeakContractionKeepsFilePageCenterAnchor() {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        int charts = state.chartMask;
        boolean preview = state.previewVisible;
        boolean compact = state.compactGaps, fit = state.fitTime, auto = state.autoScroll;
        int previous = state.sbin;
        model.clear();
        try {
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(
                    new File(app.getCacheDir(), "manual-interval-page"),
                    "test",
                    2,
                    4096));
            model.replace(pausedData(2048), archive, 500);
            AtomSpectraSpectrogramData.Snapshot page = model.takeSnapshot();
            assertEquals(500, page.firstRow());
            assertEquals(2048, page.rowCount());
            assertTrue(page.rowCount() < page.totalRows());
            assertEquals(4096, page.totalRows());
            state.onNewRecording(archive.id);
            state.fitTime = false;
            state.autoScroll = false;
            state.previewVisible = false;
            state.compactGaps = false;
            state.chartMask = 0;
            state.sbin = 2;
            state.project(page);
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                plot.layout(0, 0, 900, 900);
                int lines = plot.linesPerScreen();
                assertTrue(lines > 2);
                assertTrue(page.rowCount() / 2 > lines - 1);
                state.intervalBin = state.sbin;
                state.intervalLines = lines - 1;
                plot.renderSpectrogram(page, state, false);
                plot.centerOn(page.atRow(page.firstRow() + page.rowCount() - 1));
                AtomSpectraSpectrogramView.SelectionBound anchor =
                        plot.captureViewportCenterAnchor();
                assertNotNull(anchor);
                long anchorRow = page.globalRow(anchor);
                float before = plot.probeY(anchorRow);
                float height = plot.getHeight();
                float pad = testDp(28);
                float wide = testDp(16) / height;
                float initial = 2f * wide * height;
                float narrow = (.85f * (initial + pad) - pad) / (2f * height);
                plot.setOnSpectrogramStateChangedListener(
                        new AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener() {
                    @Override public void onRowSelectionChanged() {
                        fail("Unexpected selection change");
                    }
                    @Override public void onVisibleChannelsChanged(int start, int end) {}
                    @Override public void onTimePinch(int group, long row, boolean overview,
                            AtomSpectraSpectrogramView.TimeAnchor point) {
                        fail("Unchanged binning must not request grouping");
                    }
                });
                // Focus on the footer below this page. Both fingers start within the view.
                float focus = 1 - testDp(18) / height;
                assertTrue(focus + wide < 1 && focus - wide > 0);
                pinch(plot, false, false, narrow, wide, focus, () -> {}, () -> {});
                assertEquals(2, state.sbin);
                assertEquals(0, state.intervalLines);
                assertEquals(0, state.intervalBin);
                assertEquals(0, state.pinchBin);
                assertNull(state.fitPoint);
                assertSame(page, plot.getSnapshot());
                assertEquals(before, plot.probeY(anchorRow), plot.linePixels());
            });
        } finally {
            model.clear();
            state.onNewRecording("");
            state.chartMask = charts;
            state.previewVisible = preview;
            state.compactGaps = compact;
            state.sbin = previous;
            state.fitTime = fit;
            state.autoScroll = auto;
        }
    }

    @Test
    public void draftSliceRedrawWithoutFileGesturesOrAtPreviewKeepsBounds() {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean fit = state.fitTime;
        boolean channels = state.fitChannels;
        boolean auto = state.autoScroll;
        boolean preview = state.previewVisible;
        int charts = state.chartMask;
        int bin = state.sbin;
        try {
            for (boolean live : new boolean[]{true, false}) {
                SpectrogramArchive archive = new SpectrogramArchive();
                archive.live = live;
                archive.append(new SpectrogramArchive.Part(
                        new File(app.getCacheDir(), "draft-slice-preview"),
                        "test",
                        2,
                        600));
                AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
                data.replace(pausedData(600), archive, 0);
                AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
                assertEquals(live, page.source.live);
                state.onNewRecording(archive.id);
                state.fitTime = false;
                state.fitChannels = true;
                state.autoScroll = false;
                state.previewVisible = false;
                state.chartMask = 0;
                state.sbin = 1;
                state.project(page);
                InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                    AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                    plot.layout(0, 0, 900, 900);
                    plot.renderSpectrogram(page, state, false);
                    plot.alignTop(page.atRow(0));
                    float y = plot.getHeight() * .5f;
                    assertTrue(plot.isTouchInContentArea(400f, y));
                    assertNotNull(plot.rowAt(y));
                    plot.armSlice(false);
                    long down = SystemClock.uptimeMillis();
                    sliceTouch(plot, down, MotionEvent.ACTION_DOWN, y);
                    assertTrue(plot.drawingSlice());
                    long first = plot.sliceFirst();
                    long last = plot.sliceLast();
                    assertEquals(first, last);
                    assertEquals(first, page.globalRow(plot.rowAt(y)));
                    for (int scale : live ? new int[]{0} : new int[]{1, 2}) {
                        if (scale > 0) {
                            plot.previewZoom(scale, page.atRow(first), true);
                        }
                        plot.draw(new Draws());
                        assertTrue(plot.drawingSlice());
                        assertEquals(first, plot.sliceFirst());
                        assertEquals(last, plot.sliceLast());
                    }
                    plot.clearZoomPreview();
                    sliceTouch(plot, down, MotionEvent.ACTION_UP, y);
                    assertFalse(plot.drawingSlice());
                    assertTrue(state.fgSelected);
                    assertEquals(first, page.globalRow(state.fgLeftBound));
                    assertEquals(last, page.globalRow(state.fgRightBound));
                });
            }
        } finally {
            state.onNewRecording("");
            state.fitTime = fit;
            state.fitChannels = channels;
            state.autoScroll = auto;
            state.previewVisible = preview;
            state.chartMask = charts;
            state.sbin = bin;
        }
    }

    @Test
    public void replayableBottomAxisSpreadOnPartialPageUsesProjectedFocus() {
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        int charts = state.chartMask;
        boolean preview = state.previewVisible;
        boolean fit = state.fitTime;
        boolean auto = state.autoScroll;
        int previous = state.sbin;
        model.clear();
        try {
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(
                    new File(app.getCacheDir(), "spread"), "test", 2, 4096));
            model.replace(pausedData(2048), archive, 500);
            AtomSpectraSpectrogramData.Snapshot page = model.takeSnapshot();
            assertTrue(page.firstRow() > 0 && page.rowCount() < page.totalRows());
            state.onNewRecording(archive.id);
            state.fitTime = false;
            state.autoScroll = false;
            state.previewVisible = false;
            state.chartMask = 0;
            state.sbin = 2;
            state.project(page);
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                plot.layout(0, 0, 900, 900);
                plot.renderSpectrogram(page, state, false);
                assertTrue(state.intervalLines == 0 && state.intervalBin == 0);
                plot.centerOn(page.atRow(page.firstRow() + page.rowCount() - 1));
                int groups = page.rowCount() / 2;
                int lines = plot.linesPerScreen();
                assertTrue(lines > 2 && groups > lines);
                int target = groups - lines / 2;
                long expectedFocus = page.firstRow() + 2L * target;
                int height = plot.getHeight();
                int plotHeight = plot.spectrogramPlotHeightPx(height);
                float pitch = plot.linePixels();
                float finalFocus = ((target + .5f - groups + lines)
                        * 2f * pitch / plotHeight - .5f) * plotHeight / height;
                float pad = testDp(28);
                float narrow = testDp(12) / (float) height;
                float initial = 2f * narrow * height;
                float wide = (1.5f * (initial + pad) - pad) / (2f * height);
                float focus = 1f - testDp(18) / (float) height;
                assertTrue(focus + narrow < 1f && focus - narrow > 0f
                        && finalFocus + wide < 1f && finalFocus - wide > 0f);
                assertTrue((focus - narrow) * height < plotHeight);
                int[] calls = {0};
                plot.setOnSpectrogramStateChangedListener(
                        new AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener() {
                    @Override public void onRowSelectionChanged() {
                        fail("Unexpected selection change");
                    }
                    @Override public void onVisibleChannelsChanged(int start, int end) {}
                    @Override public void onTimePinch(int group, long row, boolean overview,
                            AtomSpectraSpectrogramView.TimeAnchor point) {
                        assertEquals(1, group);
                        assertEquals(expectedFocus, row);
                        assertFalse(overview);
                        assertNull(point);
                        calls[0]++;
                    }
                });
                pinch(plot, false, true, narrow, wide, focus, finalFocus,
                        () -> assertTrue(plot.canReplayZoomTouch(1)), () -> {});
                assertEquals(1, calls[0]);
                assertEquals(2, state.sbin);
                assertNull(state.fitPoint);
            });
        } finally {
            model.clear();
            state.onNewRecording("");
            state.chartMask = charts;
            state.previewVisible = preview;
            state.sbin = previous;
            state.fitTime = fit;
            state.autoScroll = auto;
        }
    }

    @Test public void nonOverlappingPageReplacementResetsPinchAndKeepsSecondPage() {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean preview = state.previewVisible, auto = state.autoScroll;
        boolean fit = state.fitTime, channels = state.fitChannels;
        int charts = state.chartMask, bin = state.sbin;
        int vertical = state.verticalOffsetPx, horizontal = state.horizontalOffsetPx;
        try {
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(
                    new SpectrogramArchive.Part(new File(app.getCacheDir(), "pinch-pages"),
                            "test", 2, 768));
            AtomSpectraSpectrogramData loaded = new AtomSpectraSpectrogramData();
            loaded.replace(pausedData(256), archive, 0);
            AtomSpectraSpectrogramData.Snapshot first = loaded.takeSnapshot();
            loaded.replace(pausedData(256), archive, 512);
            AtomSpectraSpectrogramData.Snapshot second = loaded.takeSnapshot();
            assertTrue(second.firstRow() >= first.firstRow() + first.rowCount());
            state.onNewRecording(archive.id);
            state.previewVisible = false;
            state.autoScroll = false;
            state.fitTime = false;
            state.fitChannels = true;
            state.chartMask = 0;
            state.sbin = 1;
            state.project(first);
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(app);
                plot.layout(0, 0, 900, 1400);
                plot.renderSpectrogram(first, state, false);
                long pivot = 128;
                float focus = plot.probeY(pivot) / plot.getHeight();
                assertTrue("Pinch starts inside the visible plot", focus > .20f && focus < .80f);
                float nativePitch = plot.linePixels();
                float beforeStep =
                        (projectedY(plot, pivot + 2) - projectedY(plot, pivot)) / 2f;
                assertEquals(nativePitch, beforeStep, .01f);
                Runnable finish = startPinch(
                        plot, false, true, .06f, .20f, focus, focus, () -> {});
                float gestureStep =
                        (projectedY(plot, pivot + 2) - projectedY(plot, pivot)) / 2f;
                assertTrue(gestureStep > 1.5f * beforeStep);
                state.project(second);
                plot.renderSpectrogram(second, state, false);
                assertSame(second, plot.getSnapshot());
                long topRow = second.firstRow();
                float resetStep =
                        (projectedY(plot, topRow + 2) - projectedY(plot, topRow)) / 2f;
                assertEquals(nativePitch, resetStep, .01f);
                float top = projectedY(plot, topRow);
                long firstVisible = second.globalRow(plot.getVisibleStartRow());
                long lastVisible = second.globalRow(plot.getVisibleEndRow());
                assertEquals(second.firstRow(), firstVisible);
                assertEquals(second.firstRow() + second.rowCount() - 1, lastVisible);
                finish.run();
                assertSame(second, plot.getSnapshot());
                float releasedStep =
                        (projectedY(plot, topRow + 2) - projectedY(plot, topRow)) / 2f;
                assertEquals(nativePitch, releasedStep, .01f);
                assertEquals(top, projectedY(plot, topRow), .01f);
                assertEquals(firstVisible, second.globalRow(plot.getVisibleStartRow()));
                assertEquals(lastVisible, second.globalRow(plot.getVisibleEndRow()));
                assertEquals(1, state.sbin);
                assertEquals(0, state.intervalLines);
                assertEquals(0, state.intervalBin);
            });
        } finally {
            state.onNewRecording("");
            state.previewVisible = preview;
            state.autoScroll = auto;
            state.fitTime = fit;
            state.fitChannels = channels;
            state.chartMask = charts;
            state.sbin = bin;
            state.verticalOffsetPx = vertical;
            state.horizontalOffsetPx = horizontal;
        }
    }
}
