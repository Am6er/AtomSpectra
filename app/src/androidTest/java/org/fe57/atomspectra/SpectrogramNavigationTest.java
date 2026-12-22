package org.fe57.atomspectra;

import android.app.Instrumentation;
import android.content.Context;
import android.location.Location;
import android.net.Uri;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.widget.SeekBar;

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

    private static void touch(android.view.View view, int action, float x, float y) {
        long now = SystemClock.uptimeMillis();
        MotionEvent event = MotionEvent.obtain(now, now, action, x, y, 0);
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
            screen.onActivity(a -> new SpectrogramLoader(a).open(Collections.singletonList(Uri.fromFile(file)), false,
                    loaded::countDown, () -> {}));
            assertTrue("No range dialog expected", loaded.await(30, TimeUnit.SECONDS));
            screen.recreate();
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
                touch(plot, MotionEvent.ACTION_MOVE, 1, y - 100000);
                touch(plot, MotionEvent.ACTION_UP, 1, y - 100000);
            });
            waitForMove(0);
            long middle = model.takeSnapshot().firstRow();
            assertTrue(middle < model.rowCount());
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
                SeekBar bar = a.findViewById(R.id.spgPosition);
                assertTrue(bar.isShown());
                touch(bar, MotionEvent.ACTION_DOWN, bar.getWidth() - 1, 10);
                touch(bar, MotionEvent.ACTION_UP, bar.getWidth() - 1, 10);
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
                assertTrue(SpectrogramUIViewState.instance.fgLost);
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
            screen.onActivity(a -> new SpectrogramLoader(a).open(Collections.singletonList(Uri.fromFile(file)), true,
                    () -> accepted.set(true), finished::countDown));
            assertTrue(finished.await(10, TimeUnit.SECONDS));
            instrumentation.waitForIdleSync();
            assertFalse(accepted.get());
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
