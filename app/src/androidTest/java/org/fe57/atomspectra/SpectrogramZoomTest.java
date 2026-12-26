package org.fe57.atomspectra;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.net.Uri;
import android.os.SystemClock;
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

    private static Runnable startPinch(View view, boolean horizontal, boolean spread, float narrowSpan,
                                       float wideSpan, float focus, float finalFocus, Runnable released) {
        long start = SystemClock.uptimeMillis();
        MotionEvent.PointerProperties p = new MotionEvent.PointerProperties(), q = new MotionEvent.PointerProperties();
        p.id = 0;
        q.id = 1;
        MotionEvent.PointerCoords a = new MotionEvent.PointerCoords(), b = new MotionEvent.PointerCoords();
        int[] actions = {MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN | 256,
                MotionEvent.ACTION_MOVE, MotionEvent.ACTION_POINTER_UP | 256, MotionEvent.ACTION_UP};
        Step gesture = i -> {
            float span = (i < 2) != spread ? wideSpan : narrowSpan;
            a.x = (.4f - (horizontal ? span : 0)) * view.getWidth();
            b.x = (.4f + (horizontal ? span : 0)) * view.getWidth();
            float y = i < 2 ? focus : finalFocus;
            a.y = (y - (horizontal ? 0 : span)) * view.getHeight();
            b.y = (y + (horizontal ? 0 : span)) * view.getHeight();
            MotionEvent event = MotionEvent.obtain(start, start + i * 16, actions[i], i == 0 || i == 4 ? 1 : 2,
                    new MotionEvent.PointerProperties[]{p, q}, new MotionEvent.PointerCoords[]{a, b},
                    0, 0, 1, 1, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
            try { view.dispatchTouchEvent(event); }
            finally { event.recycle(); }
        };
        gesture.send(0);
        gesture.send(1);
        gesture.send(2);
        return () -> {
            gesture.send(3);
            released.run();
            gesture.send(4);
        };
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
                        pinch(plot, false, () -> {
                            Draws during = new Draws();
                            plot.draw(during);
                            assertEquals(before.bottom, during.bottom);
                        }, () -> assertEquals(1, state.sbin));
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
    private static float projectedY(AtomSpectraSpectrogramView plot, long row) {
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
                });
            }
        } finally {
            model.clear();
            file.delete();
            state.onNewRecording("");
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
                    Runnable anchored = () -> assertEquals(144, plot.getSnapshot().globalRow(plot.rowAt(48.5f * pitch)));
                    pinch(plot, false, true, .022f, .068f, focus, () -> {}, anchored);
                    assertTrue(drawnBottom(plot) > 100 * pitch);
                    assertEquals(3, state.sbin);
                    pinch(plot, false, false, .022f, .068f, focus, () -> {}, anchored);
                    assertEquals(100 * pitch, drawnBottom(plot), 1);
                    assertEquals(3, state.sbin);
                    pinch(plot, false, true, .022f, .068f, focus, () -> {}, anchored);
                    a.applySpectrumBin(3);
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
                    // This gesture starts on the empty area below the data.
                    pinch(plot, false, true, () -> {}, () -> {});
                    int zoomed = drawnBottom(plot);
                    assertTrue(zoomed > 200 * pitch && zoomed < 600 * pitch);
                    model.addDelta(row, 5, 601 * 5000L, new double[]{0, 1}, RowTelemetry.EMPTY);
                    a.publishPage(0, 0);
                    assertEquals(zoomed * 201.0 / 200, drawnBottom(plot), 1);
                    pinch(plot, false, () -> {}, () -> {});
                    assertEquals(201 * pitch, plot.probeY(600) - plot.probeY(0) + pitch, 1);
                    assertEquals(3, state.sbin);
                    a.applySpectrumBin(3);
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
                    focusY[0] = .35f * plot.getHeight();
                    anchor[0] = plot.getSnapshot().globalRow(plot.rowAt(focusY[0]));
                    pinch(plot, false, true, .14f, () -> {}, () ->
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
}
