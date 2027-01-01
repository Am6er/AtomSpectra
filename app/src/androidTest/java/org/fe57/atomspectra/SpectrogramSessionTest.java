package org.fe57.atomspectra;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import androidx.test.platform.app.InstrumentationRegistry;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.fe57.atomspectra.SpectrumSource.*;
import static org.junit.Assert.*;

/** Exercise the service receiver with a controllable source, without opening hardware. */
public class SpectrogramSessionTest {
    private final Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();
    private final Map<Field, Object> saved = new LinkedHashMap<>();
    private final CountDownLatch start = new CountDownLatch(1);
    private final Handler input = new Handler(Looper.getMainLooper());
    private final Spectrum foreground = SpectrumData.instance.foreground;
    private Spectrum previous;
    private AtomSpectraService service;
    private BroadcastReceiver receiver;
    private int starts, stops;
    private String serial = "0000";

    private static class Session extends AtomSpectraService {
        volatile String notification = "";
        Session(Context app) { attachBaseContext(app); }
        @Override public void sendBroadcast(Intent ignored) {}
        @Override void refreshServiceNotification() { notification = serviceNotificationText(); }
    }

    private Field field(String name) throws Exception {
        Field field = AtomSpectraService.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private void set(String name, Object value) throws Exception {
        Field field = field(name);
        if (!saved.containsKey(field)) saved.put(field, field.get(service));
        field.set(service, value);
    }

    private void dispatch(Intent intent) {
        intent.putExtra(EXTRA_SOURCE_INSTANCE_ID, 17);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> receiver.onReceive(app, intent));
    }

    @Before public void setup() throws Exception {
        previous = new Spectrum(foreground);
        service = new Session(app);
        receiver = (BroadcastReceiver) field("broadcastReceiver").get(service);
        SpectrumSource source = (SpectrumSource) Proxy.newProxyInstance(SpectrumSource.class.getClassLoader(),
                new Class[]{SpectrumSource.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "instanceId": return 17;
                        case "deviceId": return serial;
                        case "connectionPhase": return ConnectionPhase.NONE;
                        case "isAppendSource": return false;
                        case "requestStart": starts++; start.countDown(); break;
                        case "requestStop": stops++; break;
                    }
                    return null;
                });
        set("service_context", app);
        set("activeSource", source);
        set("snapshotSource", source);
        set("inputHandler", input);
        set("readyInstrument", "test");
        set("sessionState", AtomSpectraService.DeviceSessionState.LOCKED);
        set("lockedDevice", new AtomSpectraService.LockedDevice(TYPE_BLUZ, "test", "test"));
        set("deviceReady", true);
        set("deviceStatus", STATUS_CONNECTED_IDLE);
        set("inputDeviceInfo", "test");
        set("spgInterval", 1);
        set("is_recording", false);
        set("screenFromDevice", true);
        set("screenFromFile", false);
        set("connectDecisionPending", false);
        set("unverifiedStop", false);
        set("deviceChannelCount", foreground.getDataArray().length);
        set("spectrogramConfirmedAt", 0L);
        set("spectrogramWriteFailed", false);
        AtomSpectraSpectrogramData.instance.clear();
    }

    @After public void restore() throws Exception {
        if (AtomSpectraService.isRecording()) dispatch(new Intent(Constants.ACTION.ACTION_STOP_RECORDING));
        SpectrogramRecorder recorder = (SpectrogramRecorder) field("spectrogramRecorder").get(service);
        if (recorder != null) {
            CountDownLatch done = new CountDownLatch(1);
            recorder.shutdown(done::countDown);
            assertTrue(done.await(10, TimeUnit.SECONDS));
        }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        AtomSpectraSpectrogramData.instance.clear();
        foreground.ReinitializeFrom(previous);
        for (Map.Entry<Field, Object> e : saved.entrySet()) e.getKey().set(service, e.getValue());
    }

    @Test public void delayedPreferenceCallbackAfterDestroyLeavesSessionUntouched() throws Exception {
        android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        set("sp", prefs);
        android.content.SharedPreferences.OnSharedPreferenceChangeListener queued =
                (android.content.SharedPreferences.OnSharedPreferenceChangeListener)
                        field("onSharedPreferenceChangeListener").get(service);
        // SharedPreferences snapshots listeners before posting a background commit to main.
        set("service_context", null);
        set("spgInterval", 57);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                queued.onSharedPreferenceChanged(prefs, Constants.CONFIG.CONF_SPG_DELTA_DURATION));
        assertEquals(57, field("spgInterval").getInt(service));
        assertNull(field("spectrogramRecorder").get(service));
    }

    private File resumableFile() throws Exception {
        return resumableFile(java.util.UUID.randomUUID().toString());
    }

    private File resumableFile(String series) throws Exception {
        long[] counts = new long[foreground.getDataArray().length];
        counts[0] = 10;
        foreground.setSpectrum(counts).setSpectrumTime(1).setDeviceInfo("test");
        JSONArray cal = new JSONArray();
        for (double v : foreground.getSpectrumCalibration().getCoeffArray()) cal.put(v);
        JSONObject meta = new JSONObject().put("kind", "segment").put("source", "native")
                .put("base_us", "1000000").put("calibration", cal)
                .put("original", new JSONObject().put("device_id", "test"));
        File file = SpectrogramStorage.newRecording(app);
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(
                file.getPath(), meta, counts.length, counts)) {
            writer.complete();
        }
        SpectrogramCatalog.register(app, file, series);
        return file;
    }

    private File resume() throws Exception {
        File file = resumableFile();
        dispatch(new Intent("org.fe57.atomspectra.RESUME_SPECTROGRAM").putExtra("file", file.getPath()));
        assertTrue(start.await(10, TimeUnit.SECONDS));
        assertNull(field("spectrogramRecorder").get(service));
        assertNotNull(field("resumeLease").get(service));
        return file;
    }

    @Test public void earlyDataThenStartTimeoutDoesNotReplaceTheRecording() throws Exception {
        File original = resume();
        long[] counts = foreground.getDataArray().clone();
        counts[0]++;
        dispatch(new Intent(ACTION_SOURCE_DATA).putExtra(EXTRA_SOURCE_DATA_HISTOGRAM, counts)
                .putExtra(EXTRA_SOURCE_DATA_RECORDING_TIME, 1.0));
        dispatch(new Intent(ACTION_SOURCE_ERROR).putExtra(EXTRA_SOURCE_ERROR_OP, OP_START)
                .putExtra(EXTRA_SOURCE_ERROR_REASON, REASON_TIMEOUT));
        dispatch(new Intent(ACTION_SOURCE_STATUS).putExtra(EXTRA_SOURCE_STATUS, STATUS_CONNECTED_COLLECTING));
        assertFalse(AtomSpectraService.isRecording());
        assertNull(field("resumeLease").get(service));
        assertNull(field("spectrogramRecorder").get(service));
        assertEquals(Collections.singletonList(original), SpectrogramCatalog.lastSeries(app, original));
    }

    @Test public void stopBeforeConfirmationCancelsResume() throws Exception {
        File original = resume();
        dispatch(new Intent(Constants.ACTION.ACTION_STOP_RECORDING));
        dispatch(new Intent(ACTION_SOURCE_STATUS).putExtra(EXTRA_SOURCE_STATUS, STATUS_CONNECTED_COLLECTING));
        assertEquals(1, stops);
        assertFalse(AtomSpectraService.isRecording());
        assertNull(field("resumeLease").get(service));
        assertNull(field("spectrogramRecorder").get(service));
        assertEquals(Collections.singletonList(original), SpectrogramCatalog.lastSeries(app, original));
    }

    @Test public void changedEarlierPartAfterStartShowsWriteErrorAndKeepsAcquiringDeviceCounts() throws Exception {
        String series = java.util.UUID.randomUUID().toString();
        File first = resumableFile(series);
        File tail = resumableFile(series);
        byte[] before = java.nio.file.Files.readAllBytes(tail.toPath());
        android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String interval = Constants.CONFIG.CONF_SPG_DELTA_DURATION;
        boolean present = prefs.contains(interval);
        int savedInterval = prefs.getInt(interval, 0);
        prefs.edit().putInt(interval, 10).apply();
        set("spgRecordingActive", false);
        set("sp", prefs);
        try (androidx.test.core.app.ActivityScenario<AtomSpectraSpectrogram> screen =
                     androidx.test.core.app.ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            dispatch(new Intent("org.fe57.atomspectra.RESUME_SPECTROGRAM").putExtra("file", tail.getPath()));
            assertTrue(start.await(10, TimeUnit.SECONDS));
            assertNotNull(field("resumeLease").get(service));
            assertEquals(1, starts);
            JSONObject meta;
            try (aswf8.AswfReader reader = aswf8.AswfReader.open(first.getPath())) {
                meta = reader.metadata();
            }
            meta.getJSONObject("original").put("device_id", "another");
            java.nio.file.Files.delete(first.toPath());
            int channels = foreground.getDataArray().length;
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(
                    first.getPath(), meta, channels, new long[channels])) {
                writer.complete();
            }
            byte[] replacement = java.nio.file.Files.readAllBytes(first.toPath());
            status(STATUS_CONNECTED_COLLECTING);
            long deadline = android.os.SystemClock.elapsedRealtime() + 10000;
            java.util.concurrent.atomic.AtomicBoolean visible = new java.util.concurrent.atomic.AtomicBoolean();
            do {
                screen.onActivity(a -> {
                    android.widget.TextView hint = a.findViewById(R.id.recordHint);
                    visible.set(hint.isShown() && hint.getText().toString().contains(a.getString(R.string.delta_error)));
                });
                if (!visible.get()) android.os.SystemClock.sleep(20);
            } while (!visible.get() && android.os.SystemClock.elapsedRealtime() < deadline);
            assertTrue("viewer did not report the failed write", visible.get());
            assertTrue(AtomSpectraService.spectrogramWriteFailed);
            assertFalse(AtomSpectraService.isSpectrogramRecordingActive());
            assertNull(field("resumeLease").get(service));
            frame(16, 2);
            assertTrue(AtomSpectraService.isRecording());
            assertEquals(16, foreground.getDataArray()[0]);
            assertEquals(2, foreground.getSpectrumTime(), 0);
            assertEquals(0, stops);
            assertNull(AtomSpectraSpectrogramData.instance.archive());
            assertEquals(java.util.Arrays.asList(first, tail), SpectrogramCatalog.files(app, series));
            assertArrayEquals(before, java.nio.file.Files.readAllBytes(tail.toPath()));
            assertArrayEquals(replacement, java.nio.file.Files.readAllBytes(first.toPath()));
        } finally {
            if (AtomSpectraService.isRecording()) dispatch(new Intent(Constants.ACTION.ACTION_STOP_RECORDING));
            if (present) prefs.edit().putInt(interval, savedInterval).apply();
            else prefs.edit().remove(interval).apply();
            app.getSharedPreferences("aswf-series", 0).edit().remove(series).commit();
            app.getSharedPreferences("aswf-native", 0).edit().remove(first.getName()).remove(tail.getName()).commit();
            java.nio.file.Files.deleteIfExists(first.toPath());
            java.nio.file.Files.deleteIfExists(tail.toPath());
        }
    }

    @Test public void confirmedStartUsesFrozenIdleCounters() throws Exception {
        File original = resume();
        String id = SpectrogramCatalog.id(app, original);
        foreground.getDataArray()[0]++;
        dispatch(new Intent(ACTION_SOURCE_STATUS).putExtra(EXTRA_SOURCE_STATUS, STATUS_CONNECTED_COLLECTING));
        dispatch(new Intent(Constants.ACTION.ACTION_STOP_RECORDING));
        SpectrogramRecorder recorder = (SpectrogramRecorder) field("spectrogramRecorder").get(service);
        assertNotNull(recorder);
        CountDownLatch done = new CountDownLatch(1);
        recorder.shutdown(done::countDown);
        assertTrue(done.await(10, TimeUnit.SECONDS));
        field("spectrogramRecorder").set(service, null);
        assertNull(field("resumeLease").get(service));
        assertFalse(AtomSpectraService.spectrogramWriteFailed);
        assertEquals(1, SpectrogramCatalog.files(app, id).size());
        assertNotEquals(original, SpectrogramCatalog.files(app, id).get(0));
    }

    private void status(int value) {
        dispatch(new Intent(ACTION_SOURCE_STATUS).putExtra(EXTRA_SOURCE_STATUS, value));
    }

    private void frame(long pulses, double seconds) {
        long[] counts = new long[foreground.getDataArray().length];
        counts[0] = pulses;
        dispatch(new Intent(ACTION_SOURCE_DATA).putExtra(EXTRA_SOURCE_DATA_HISTOGRAM, counts)
                .putExtra(EXTRA_SOURCE_DATA_RECORDING_TIME, seconds));
    }

    private void startFrames() throws Exception {
        set("sp", PrefHelper.getASSharedPreferences(app));
        set("recoveryPending", false);
        set("spgRecordingActive", false);
        set("is_recording", true);
        status(STATUS_CONNECTED_COLLECTING);
        frame(10, 1);
        frame(15, 2);
    }

    private void finishFrames() throws Exception {
        dispatch(new Intent(Constants.ACTION.ACTION_STOP_RECORDING));
        SpectrogramRecorder recorder = (SpectrogramRecorder) field("spectrogramRecorder").get(service);
        assertNotNull(recorder);
        CountDownLatch closed = new CountDownLatch(1);
        recorder.shutdown(closed::countDown);
        assertTrue(closed.await(10, TimeUnit.SECONDS));
        field("spectrogramRecorder").set(service, null);
        assertFalse(AtomSpectraService.spectrogramWriteFailed);
    }

    @Test public void disconnectedCollectorReturnsWithoutASecondStartOrDoubleCounting() throws Exception {
        checkDisconnectedSource(STATUS_CONNECTED_COLLECTING);
    }

    @Test public void disconnectedIdleDeviceRestartsOnceAndKeepsTheRecordedPrefix() throws Exception {
        checkDisconnectedSource(STATUS_CONNECTED_IDLE);
    }

    private void checkDisconnectedSource(int returnedStatus) throws Exception {
        for (String name : new String[]{"recordingSuspendedAt", "recordingResumedAt", "recordingSuspendedSaved",
                "recordingSuspendSourceType", "recordingSuspendReason", "recordingSuspensionEpisode",
                "recordingSuspensionAcknowledged"}) set(name, field(name).get(service));
        set("isRecordingSuspended", false);
        startFrames();
        Intent loss = new Intent(ACTION_SOURCE_DISCONNECTED).putExtra(EXTRA_SOURCE_DISCONNECT_REASON, "test loss");
        dispatch(loss);
        long episode = AtomSpectraService.pendingRecordingSuspensionEpisode();
        assertTrue(episode > 0);
        assertEquals(AtomSpectraService.RECORDING_SUSPEND_REASON_BT_DISCONNECT, AtomSpectraService.recordingSuspendReason);
        assertTrue(AtomSpectraService.isRecording());
        dispatch(loss);
        assertEquals(episode, AtomSpectraService.pendingRecordingSuspensionEpisode());
        AtomSpectraService.acknowledgeRecordingSuspension(episode - 1);
        assertEquals(episode, AtomSpectraService.pendingRecordingSuspensionEpisode());
        AtomSpectraService.acknowledgeRecordingSuspension(episode);
        assertEquals(0, AtomSpectraService.pendingRecordingSuspensionEpisode());
        assertTrue(AtomSpectraService.isRecordingSuspended);
        assertEquals(15, foreground.getDataArray()[0]);
        dispatch(new Intent(ACTION_SOURCE_READY).putExtra(EXTRA_SOURCE_STATUS, returnedStatus));
        assertFalse(AtomSpectraService.isRecordingSuspended);
        assertNotNull(AtomSpectraService.recordingResumedAt);
        assertEquals(returnedStatus == STATUS_CONNECTED_IDLE ? 1 : 0, starts);
        status(STATUS_CONNECTED_COLLECTING);
        frame(15, 2);
        frame(24, 3);
        finishFrames();
        SpectrogramArchive archive = AtomSpectraSpectrogramData.instance.archive();
        assertEquals(2, archive.snapshot().size());
        assertEquals(2, archive.total);
        try (aswf8.AswfReader first = aswf8.AswfReader.open(archive.snapshot().get(0).file.getPath());
             aswf8.AswfReader second = aswf8.AswfReader.open(archive.tail().file.getPath())) {
            assertEquals(5, first.readRow(0).counts[0]);
            assertEquals(9, second.readRow(0).counts[0]);
        }
    }

    @Test public void silentRecoveryWithGrowingCountersKeepsOneFileAndEveryDelta() throws Exception {
        startFrames();
        status(STATUS_RECOVERING);
        status(STATUS_RECOVERING);
        frame(900, 50);
        assertEquals(15, foreground.getDataArray()[0]);
        status(STATUS_CONNECTED_EXECUTING_COMMAND);
        status(STATUS_CONNECTED_COLLECTING);
        assertFalse(AtomSpectraService.isRecordingSuspended);
        assertEquals(0, starts);
        frame(24, 3);
        frame(24, 3);
        frame(30, 4);
        finishFrames();
        SpectrogramArchive archive = AtomSpectraSpectrogramData.instance.archive();
        assertEquals(1, archive.snapshot().size());
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(archive.tail().file.getPath())) {
            assertEquals(3, reader.rowCount());
            assertEquals(5, reader.readRow(0).counts[0]);
            assertEquals(9, reader.readRow(1).counts[0]);
            assertEquals(6, reader.readRow(2).counts[0]);
            for (int i = 0; i < 3; i++) assertEquals(1000000, reader.readRow(i).durationUs);
        }
    }

    @Test public void repeatedUsbRecoveryKeepsSingleDirectRecording() throws Exception {
        SpectrogramTestRecordings.awaitBeforeChangingDirectory();
        android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String key = Constants.CONFIG.CONF_DIRECTORY_SELECTED;
        String previousFolder = prefs.getString(key, null);
        File directory = new File(app.getCacheDir(), "usb-recovery-" + java.util.UUID.randomUUID());
        assertTrue(directory.mkdir());
        try {
            assertTrue(prefs.edit().putString(key, directory.getAbsolutePath()).commit());
            serial = "AB1234";
            set("lockedDevice", new AtomSpectraService.LockedDevice(TYPE_SPECTRA_PRO, "usb", "test"));
            startFrames();
            for (int i = 1; i <= 3; i++) {
                status(STATUS_RECOVERING);
                status(STATUS_CONNECTED_EXECUTING_COMMAND);
                status(STATUS_CONNECTED_COLLECTING);
                frame(15 + 8 * i, 2 + 3 * i);
            }
            finishFrames();
            SpectrogramArchive archive = AtomSpectraSpectrogramData.instance.archive();
            assertEquals(1, archive.snapshot().size());
            assertEquals(directory.getCanonicalFile(), archive.tail().file.getParentFile().getCanonicalFile());
            assertArrayEquals(new File[]{archive.tail().file}, directory.listFiles());
            try (aswf8.AswfReader reader = aswf8.AswfReader.open(archive.tail().file.getPath())) {
                assertTrue(reader.isComplete());
                assertEquals(4, reader.rowCount());
                assertEquals(5, reader.readRow(0).counts[0]);
                for (int i = 1; i <= 3; i++) {
                    assertEquals(8, reader.readRow(i).counts[0]);
                    assertEquals(3000000, reader.readRow(i).durationUs);
                }
            }
        } finally {
            prefs.edit().putString(key, previousFolder).commit();
            AtomSpectraSpectrogramData.instance.clear();
            File[] files = directory.listFiles();
            if (files != null) for (File file : files) file.delete();
            directory.delete();
        }
    }

    @Test public void silentRecoveryWithResetStartsNewBaseline() throws Exception {
        startFrames();
        status(STATUS_RECOVERING);
        status(STATUS_CONNECTED_COLLECTING);
        frame(1, 1);
        frame(7, 2);
        finishFrames();
        SpectrogramArchive archive = AtomSpectraSpectrogramData.instance.archive();
        assertEquals(2, archive.snapshot().size());
        try (aswf8.AswfReader first = aswf8.AswfReader.open(archive.snapshot().get(0).file.getPath());
             aswf8.AswfReader second = aswf8.AswfReader.open(archive.tail().file.getPath())) {
            assertEquals(5, first.readRow(0).counts[0]);
            assertEquals(6, second.readRow(0).counts[0]);
        }
        try (SpectrogramReader reader = new SpectrogramReader(archive.tail().file, 8)) {
            assertTrue(reader.gapBefore());
        }
    }

    @Test public void recoveryKeepsExactBaselineAndRejectsLateSourceAndClear() throws Exception {
        startFrames();
        status(STATUS_RECOVERING);
        status(STATUS_RECOVERING);
        dispatch(new Intent(Constants.ACTION.ACTION_CLEAR_SPECTRUM));
        dispatch(new Intent(Constants.ACTION.ACTION_STOP_RECORDING));
        assertEquals(0, stops);
        assertTrue(AtomSpectraService.isRecording());
        assertEquals(15, foreground.getDataArray()[0]);
        status(STATUS_CONNECTED_EXECUTING_COMMAND);
        status(STATUS_CONNECTED_COLLECTING);
        long[] late = new long[foreground.getDataArray().length];
        late[0] = 900;
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> receiver.onReceive(app,
                new Intent(ACTION_SOURCE_DATA).putExtra(EXTRA_SOURCE_INSTANCE_ID, 16)
                        .putExtra(EXTRA_SOURCE_DATA_HISTOGRAM, late)
                        .putExtra(EXTRA_SOURCE_DATA_RECORDING_TIME, 50.0)));
        assertEquals(15, foreground.getDataArray()[0]);
        verifyContinuousFrames();
    }

    private void verifyContinuousFrames() throws Exception {
        frame(15, 2);
        frame(24, 3);
        finishFrames();
        SpectrogramArchive archive = AtomSpectraSpectrogramData.instance.archive();
        assertEquals(1, archive.snapshot().size());
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(archive.tail().file.getPath())) {
            assertEquals(2, reader.rowCount());
            assertEquals(5, reader.readRow(0).counts[0]);
            assertEquals(9, reader.readRow(1).counts[0]);
        }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void restartConfirmationAfterRecreationSendsOnlyOneCommand() throws Exception {
        startFrames();
        android.app.Instrumentation test = InstrumentationRegistry.getInstrumentation();
        CountDownLatch restart = new CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger commands = new java.util.concurrent.atomic.AtomicInteger();
        BroadcastReceiver bridge = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                commands.incrementAndGet();
                receiver.onReceive(context, intent);
                restart.countDown();
            }
        };
        androidx.core.content.ContextCompat.registerReceiver(app, bridge,
                new android.content.IntentFilter(Constants.ACTION.ACTION_RESTART_SPECTROGRAM),
                androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED);
        try (androidx.test.core.app.ActivityScenario<AtomSpectraSpectrogram> screen =
                     androidx.test.core.app.ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            for (boolean confirm : new boolean[]{false, true}) {
                screen.onActivity(a -> {
                    android.view.Menu menu = new android.widget.PopupMenu(a, a.findViewById(R.id.spgMore)).getMenu();
                    a.onCreateOptionsMenu(menu);
                    a.onPrepareOptionsMenu(menu);
                    android.view.MenuItem clear = menu.findItem(R.id.action_spectrogram_clear);
                    assertEquals(a.getString(R.string.spectrogram_clear), clear.getTitle().toString());
                    assertTrue(a.onOptionsItemSelected(clear));
                });
                test.waitForIdleSync();
                if (confirm) screen.recreate();
                test.waitForIdleSync();
                screen.onActivity(a -> {
                    String title = a.getString(confirm ? R.string.spectrogram_clear_restart_button
                            : R.string.dialog_cancel_button);
                    for (android.view.View root : android.view.inspector.WindowInspector.getGlobalWindowViews()) {
                        java.util.ArrayList<android.view.View> matches = new java.util.ArrayList<>();
                        root.findViewsWithText(matches, title, android.view.View.FIND_VIEWS_WITH_TEXT);
                        for (android.view.View v : matches) if (v instanceof android.widget.Button && v.isShown()
                                && title.contentEquals(((android.widget.Button) v).getText())) {
                            assertTrue(v.performClick());
                            return;
                        }
                    }
                    fail("Missing action " + title);
                });
                test.waitForIdleSync();
                if (!confirm) assertEquals(0, commands.get());
            }
            assertTrue(restart.await(10, TimeUnit.SECONDS));
            verifyRestartedFrames();
            assertEquals(1, commands.get());
        } finally {
            app.unregisterReceiver(bridge);
        }
    }

    @Test public void restartCutsQueuedFramesWithoutResettingDeviceCounters() throws Exception {
        startFrames();
        dispatch(new Intent(Constants.ACTION.ACTION_RESTART_SPECTROGRAM));
        verifyRestartedFrames();
    }

    private void verifyRestartedFrames() throws Exception {
        assertTrue(AtomSpectraService.isRecording());
        assertEquals(0, stops);
        frame(20, 3);
        frame(29, 4);
        finishFrames();
        SpectrogramArchive archive = AtomSpectraSpectrogramData.instance.archive();
        assertEquals(1, archive.snapshot().size());
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(archive.tail().file.getPath())) {
            assertEquals(20, reader.baseline()[0], 0);
            assertEquals(1, reader.rowCount());
            assertEquals(9, reader.readRow(0).counts[0]);
        }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void resumeChooserNeedsConfirmationAndForwardsTheChosenArchive() throws Exception {
        File file = resumableFile();
        String id = SpectrogramCatalog.id(app, file);
        android.app.Instrumentation test = InstrumentationRegistry.getInstrumentation();
        android.content.IntentFilter filter = new android.content.IntentFilter("org.fe57.atomspectra.RESUME_SPECTROGRAM");
        androidx.core.content.ContextCompat.registerReceiver(app, receiver, filter,
                androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED);
        try (androidx.test.core.app.ActivityScenario<AtomSpectraSpectrogram> screen =
                     androidx.test.core.app.ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            for (boolean confirm : new boolean[]{false, true}) {
                screen.onActivity(a -> SpectrogramCatalog.showResume(a, Collections.singletonList(file)));
                test.waitForIdleSync();
                screen.onActivity(a -> {
                    for (android.view.View root : android.view.inspector.WindowInspector.getGlobalWindowViews()) {
                        android.view.View item = root.findViewById(android.R.id.text1);
                        if (!(item instanceof android.widget.TextView) ||
                                !file.getName().contentEquals(((android.widget.TextView) item).getText())) continue;
                        android.widget.ListView list = (android.widget.ListView) item.getParent();
                        assertTrue(list.performItemClick(item, 0, list.getItemIdAtPosition(0)));
                        return;
                    }
                    fail("Missing resume candidate " + file);
                });
                test.waitForIdleSync();
                screen.onActivity(a -> {
                    for (android.view.View root : android.view.inspector.WindowInspector.getGlobalWindowViews()) {
                        android.widget.TextView message = root.findViewById(android.R.id.message);
                        if (message == null || !file.getName().contentEquals(message.getText())) continue;
                        assertTrue(root.findViewById(confirm ? android.R.id.button1 : android.R.id.button2).performClick());
                        return;
                    }
                    fail("Missing resume confirmation");
                });
                test.waitForIdleSync();
                if (!confirm) {
                    assertEquals(1, start.getCount());
                    assertNull(field("resumeLease").get(service));
                }
            }
            assertTrue(start.await(10, TimeUnit.SECONDS));
            assertEquals(file, field("spectrogramResumeFile").get(service));
            Spectrum frozen = (Spectrum) field("resumeBaseline").get(service);
            assertNotNull("Missing idle baseline", frozen);
            assertEquals(1, frozen.getSpectrumTime(), 0);
            assertEquals(10, frozen.getDataArray()[0]);
            assertTrue("Baseline no longer matches chosen archive", SpectrogramRecovery.matches(file, "test", frozen));
            status(STATUS_CONNECTED_COLLECTING);
            assertNull(field("resumeLease").get(service));
            frame(16, 2);
            finishFrames();
            File resumed = SpectrogramCatalog.files(app, id).get(0);
            assertNotEquals(file, resumed);
            try (aswf8.AswfReader reader = aswf8.AswfReader.open(resumed.getPath())) {
                assertEquals(1, reader.rowCount());
                assertEquals(6, reader.readRow(0).counts[0]);
            }
        } finally { app.unregisterReceiver(receiver); }
    }

    private void unidentifiedReturn() throws Exception {
        set("lockedDevice", new AtomSpectraService.LockedDevice(TYPE_SPECTRA_PRO, "usb", "test"));
        set("deviceReady", false);
        foreground.getDataArray()[0] = 17;
        dispatch(new Intent(ACTION_SOURCE_READY).putExtra(EXTRA_SOURCE_STATUS, STATUS_CONNECTED_COLLECTING)
                .putExtra(EXTRA_UNVERIFIED_STOP, true).putExtra(EXTRA_SOURCE_CHANNEL_COUNT, foreground.getDataArray().length));
        assertTrue(AtomSpectraService.isConnectDecisionPending());
        assertFalse(AtomSpectraService.isRecording());
    }

    @Test public void explicitAcceptanceAdoptsUnidentifiedCollector() throws Exception {
        unidentifiedReturn();
        service.discardScreenForDevice();
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        assertFalse(AtomSpectraService.isConnectDecisionPending());
        assertTrue(AtomSpectraService.isRecording());
        assertEquals(0, stops);
    }

    @Test public void unidentifiedCollectingReturnRequiresDecisionBeforeClearOrStop() throws Exception {
        unidentifiedReturn();
        dispatch(new Intent(Constants.ACTION.ACTION_CLEAR_SPECTRUM));
        dispatch(new Intent(Constants.ACTION.ACTION_STOP_RECORDING));
        assertEquals(0, stops);
        assertEquals(17, foreground.getDataArray()[0]);
        assertFalse(AtomSpectraService.isRecording());
        service.stopAndGoOffline();
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        assertFalse(AtomSpectraService.isConnectDecisionPending());
        assertFalse(AtomSpectraService.isRecording());
        assertEquals(0, stops);
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void activeSeriesCanOnlyLeaveTheViewerAndCannotOpenThePicker() throws Exception {
        android.app.Instrumentation test = InstrumentationRegistry.getInstrumentation();
        SpectrogramArchive source = splitRecording();
        File tail = source.tail().file;
        long count = source.total;
        Field picker = AtomSpectraSpectrogram.class.getDeclaredField("picker");
        picker.setAccessible(true);
        try {
            for (boolean recording : new boolean[]{true, false}) {
                // Acquisition and file recording finish at different times on the service thread.
                set("is_recording", recording);
                set("spgRecordingActive", !recording);
                try (androidx.test.core.app.ActivityScenario<AtomSpectraSpectrogram> screen =
                             androidx.test.core.app.ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                    screen.onActivity(a -> {
                        assertTrue(a.findViewById(R.id.spgOpen).performClick());
                        try { assertNull(picker.get(a)); }
                        catch (IllegalAccessException e) { throw new AssertionError(e); }
                        assertFalse(a.isFinishing());
                        assertTrue(a.findViewById(R.id.spgMore).performClick());
                    });
                    test.waitForIdleSync();
                    screen.onActivity(a -> {
                        assertTrue(clickShownText(a.getString(R.string.smenu_close)));
                        assertTrue(a.isFinishing());
                        assertNull(findShownText(a.getString(R.string.smenu_close_question)));
                    });
                }
                assertSame(source, AtomSpectraSpectrogramData.instance.archive());
                assertEquals(count, source.total);
                assertEquals(tail, source.tail().file);
                assertTrue(tail.isFile());
            }
        } finally {
            set("is_recording", true);
            set("spgRecordingActive", true);
            finishFrames();
            SpectrogramUIViewState.instance.onNewRecording("");
        }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void recordingBetweenClosePromptAndConfirmationPreservesTheCurrentFile() throws Exception {
        android.app.Instrumentation test = InstrumentationRegistry.getInstrumentation();
        File file = offlineRecordingFile();
        SpectrogramArchive archive = offlineArchive(file);
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        try {
            data.replace(offlinePage(archive), archive, 0);
            for (String flag : new String[]{"is_recording", "spgRecordingActive"}) {
                set("is_recording", false);
                set("spgRecordingActive", false);
                try (androidx.test.core.app.ActivityScenario<AtomSpectraSpectrogram> screen =
                             androidx.test.core.app.ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                    screen.onActivity(a -> assertTrue(a.findViewById(R.id.spgMore).performClick()));
                    test.waitForIdleSync();
                    screen.onActivity(a -> {
                        assertTrue(clickShownText(a.getString(R.string.smenu_close)));
                        assertNotNull(findShownText(a.getString(R.string.smenu_close_question)));
                    });
                    test.waitForIdleSync();
                    set(flag, true);
                    screen.onActivity(a -> {
                        assertTrue(clickShownText(a.getString(R.string.smenu_confirm)));
                        assertTrue(a.isFinishing());
                    });
                }
                assertSame(archive, data.archive());
                assertEquals(1, data.rowCount());
                assertEquals(file, data.archive().tail().file);
                assertTrue(file.isFile());
            }
        } finally {
            set("is_recording", false);
            set("spgRecordingActive", false);
            data.clear();
            if (file.exists()) assertTrue(file.delete());
        }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void writerQueuedAfterClosePromptProtectsStoppedLiveSeries() throws Exception {
        android.app.Instrumentation test = InstrumentationRegistry.getInstrumentation();
        SpectrogramArchive source = splitRecording();
        finishFrames();
        assertTrue(source.live);
        assertFalse(AtomSpectraService.isRecording());
        assertFalse(AtomSpectraService.isSpectrogramRecordingActive());
        File tail = source.tail().file;
        long total = source.total;
        CountDownLatch blocked = new CountDownLatch(1), release = new CountDownLatch(1);
        CountDownLatch drained = new CountDownLatch(1);
        try (androidx.test.core.app.ActivityScenario<AtomSpectraSpectrogram> screen =
                     androidx.test.core.app.ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            screen.onActivity(a -> assertTrue(a.findViewById(R.id.spgMore).performClick()));
            test.waitForIdleSync();
            screen.onActivity(a -> {
                assertTrue(clickShownText(a.getString(R.string.smenu_close)));
                assertNotNull(findShownText(a.getString(R.string.smenu_close_question)));
            });
            SpectrogramRecorder writer = new SpectrogramRecorder(app, new SpectrogramRecorder.Listener() {
                public void opened() {}
                public void updated() {}
                public void closed() {}
                public void failed(Exception e) { throw new AssertionError(e); }
            });
            writer.shutdown(() -> {
                blocked.countDown();
                try {
                    if (release.await(10, TimeUnit.SECONDS)) drained.countDown();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            });
            try {
                assertTrue(blocked.await(5, TimeUnit.SECONDS));
                screen.onActivity(a -> {
                    assertTrue(SpectrogramRecorder.hasPendingWork());
                    assertTrue(clickShownText(a.getString(R.string.smenu_confirm)));
                    assertTrue(a.isFinishing());
                });
            } finally {
                release.countDown();
                assertTrue(drained.await(5, TimeUnit.SECONDS));
            }
        }
        assertSame(source, AtomSpectraSpectrogramData.instance.archive());
        assertEquals(total, source.total);
        assertEquals(tail, source.tail().file);
        assertTrue(tail.isFile());
    }


    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void activeSeriesKeepsDetachedHistoryUntilFollowIsRestoredOnResume() throws Exception {
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        SpectrogramArchive source = splitRecording();
        try {
            assertTrue(AtomSpectraService.isRecording());
            AtomSpectraSpectrogramData first = source.window(0, 1, new CancellationToken(), ignored -> {});
            assertTrue(data.moveWindow(first, source, 0));
            state.onNewRecording(data.getRecordingId());
            state.resetVerticalScroll(false);
            try (androidx.test.core.app.ActivityScenario<AtomSpectraSpectrogram> screen =
                         androidx.test.core.app.ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView view = a.findViewById(R.id.viewSpectrogram);
                    assertSame(source, view.getSnapshot().source);
                    assertEquals(0, view.getSnapshot().firstRow());
                    assertEquals(1, view.getSnapshot().rowCount());
                    assertFalse(data.followsTail());
                });
                screen.moveToState(androidx.lifecycle.Lifecycle.State.CREATED);
                InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                    assertFalse(data.followsTail());
                    state.resetVerticalScroll(true);
                });
                screen.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED);
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView view = a.findViewById(R.id.viewSpectrogram);
                    AtomSpectraSpectrogramData.Snapshot page = view.getSnapshot();
                    assertSame(source, page.source);
                    assertTrue(data.followsTail());
                    assertEquals(source.total, page.firstRow() + page.rowCount());
                    AtomSpectraSpectrogramView.SelectionBound last = page.project(source.total - 1);
                    assertSingleExportRow(page.freeze(last, last), source.tail().file, 2, 2);
                });
            }
        } finally {
            finishFrames();
            state.onNewRecording("");
        }
    }


    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void menuCannotClosePartsOfAnArchiveThatHasNotReachedTheScreen() throws Exception {
        checkCloseBeforeRefresh(false);
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void clearConfirmationWaitsForTheNewEmptyTailOnAHeldPage() throws Exception {
        checkCloseBeforeRefresh(true);
    }

    private void checkCloseBeforeRefresh(boolean sameSeries) throws Exception {
        android.app.Instrumentation test = InstrumentationRegistry.getInstrumentation();
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String binKey = Constants.CONFIG.CONF_SPG_SBIN;
        int previous = prefs.getInt(binKey, -1);
        SpectrogramArchive old = splitRecording();
        finishFrames();
        File tail = SpectrogramStorage.newRecording(app);
        File first = sameSeries ? null : SpectrogramStorage.newRecording(app);
        String series = sameSeries ? old.tailSeries : java.util.UUID.randomUUID().toString();
        String detector = old.tail().detector;
        try (androidx.test.core.app.ActivityScenario<AtomSpectraSpectrogram> screen =
                     androidx.test.core.app.ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            test.waitForIdleSync();
            if (sameSeries) {
                data.hold(data.takeSnapshot());
                assertFalse(data.followsTail());
            } else {
                try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(first.getPath(), 4)) {
                    data.startPart(app, new Spectrum(4), android.net.Uri.fromFile(first), detector, series);
                    long[] counts = {5, 0, 0, 0};
                    writer.write(counts, 1000000);
                    data.addDelta(counts, 1, 2000, new double[]{0, 1}, RowTelemetry.EMPTY);
                    writer.complete();
                }
            }
            // The writer has published the baseline, but the activity is still showing its previous page.
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(tail.getPath(), 4)) {
                data.startPart(app, new Spectrum(4), android.net.Uri.fromFile(tail), detector, series);
                set("spgRecordingActive", true);
                SpectrogramArchive current = data.archive();
                assertEquals(sameSeries, current == old);
                assertFalse(data.canCloseCompleted(null));
                assertTrue(data.hasCompletedSegments());
                assertEquals(0, current.tail().count);
                int parts = current.snapshot().size();
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertSame(old, plot.getSnapshot().source);
                    if (sameSeries) {
                        assertEquals(current.total, plot.getSnapshot().totalRows());
                        android.view.Menu menu = new android.widget.PopupMenu(a, a.findViewById(R.id.spgMore)).getMenu();
                        a.onCreateOptionsMenu(menu);
                        a.onPrepareOptionsMenu(menu);
                        assertTrue(a.onOptionsItemSelected(menu.findItem(R.id.action_spectrogram_clear)));
                    } else assertTrue(a.findViewById(R.id.spgMore).performClick());
                });
                test.waitForIdleSync();
                screen.onActivity(a -> {
                    String label = a.getString(sameSeries ? R.string.dialog_cancel_button : R.string.smenu_gaps);
                    android.view.View shown = findShownText(label);
                    assertNotNull(shown);
                    a.publishPage(-1, 0);
                    assertNull("Old dialog offered to close a different tail",
                            findShownText(a.getString(R.string.close_completed)));
                    assertSame(current, data.archive());
                    assertEquals(parts, current.snapshot().size());
                    if (sameSeries) assertTrue(clickShownText(label));
                    else assertTrue(clickShownDescription(rootOf(shown), a.getString(android.R.string.cancel)));
                });
                test.waitForIdleSync();
                screen.onActivity(a -> assertTrue(a.findViewById(R.id.spgMore).performClick()));
                test.waitForIdleSync();
                screen.onActivity(a -> assertTrue(clickShownText(a.getString(R.string.close_completed))));
                assertEquals(1, data.archive().snapshot().size());
                assertEquals(tail, data.archive().tail().file);
                assertEquals(0, data.archive().total);
                writer.complete();
            }
        } finally {
            set("spgRecordingActive", false);
            state.onNewRecording("");
            data.clear();
            if (previous < 0) prefs.edit().remove(binKey).apply();
            else prefs.edit().putInt(binKey, previous).apply();
            if (first != null && first.exists()) assertTrue(first.delete());
            if (tail.exists()) assertTrue(tail.delete());
        }
    }

    private void drainRecording() {
        long end = android.os.SystemClock.elapsedRealtime() + 10000;
        while (SpectrogramRecorder.hasPendingWork() && android.os.SystemClock.elapsedRealtime() < end)
            android.os.SystemClock.sleep(10);
        assertFalse(SpectrogramRecorder.hasPendingWork());
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
    }

    @Test public void groupedImportStaysReadableWhileRawRecordingGrows() throws Exception {
        File file = offlineRowsFile(1, 2, 3, 4, 5, 6);
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        try {
            SpectrogramArchive archive = offlineArchive(file);
            data.replace(SpectrogramBins.window(archive, 0, 6, 3, new CancellationToken(), ignored -> {}), archive, 0);
            startFrames();
            finishFrames();
            assertEquals(7, archive.total);
            assertEquals(3, data.takeSnapshot().stride());
            assertEquals(6, data.takeSnapshot().rowCount());
            data.followTail();
            assertEquals(6, data.takeSnapshot().firstRow());
            assertEquals(1, data.takeSnapshot().rowCount());
            assertEquals(1, data.takeSnapshot().stride());
            assertEquals(2, archive.window(5, 2, new CancellationToken(), ignored -> {}).rowCount());
        } finally {
            file.delete();
        }
    }

    @Test public void partialImportKeepsItsPositionAndSeparateLiveCoordinates() throws Exception {
        File file = offlineRowsFile(1, 2, 3, 4, 5, 6);
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        try {
            SpectrogramArchive archive = offlineArchive(file);
            data.replace(archive.window(1, 2, new CancellationToken(), ignored -> {}), archive, 1);
            startFrames();
            drainRecording();
            assertEquals(1, data.takeSnapshot().firstRow());
            assertEquals(2, data.takeSnapshot().rowCount());
            assertEquals(7, data.takeSnapshot().totalRows());
            assertEquals(6, data.tailStart());
            assertEquals(6, data.snapshotForDisplay(true).firstRow());
            assertEquals(1, data.takeSnapshot().rowCount());
            assertEquals(2, archive.range(5, 6).ranges.size());
            finishFrames();
        } finally {
            file.delete();
        }
    }

    @Test public void firstRowCountsDeviceSecondsAndSurvivesRecreation() throws Exception {
        android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String key = Constants.CONFIG.CONF_SPG_DELTA_DURATION;
        int previous = prefs.getInt(key, -1);
        prefs.edit().putInt(key, 10).commit();
        set("spgInterval", 10);
        set("isRecordingSuspended", false);
        set("firstIntervalSeconds", 0);
        try {
            startFrames();
            drainRecording();
            try (androidx.test.core.app.ActivityScenario<AtomSpectraSpectrogram> screen =
                         androidx.test.core.app.ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> assertProgress(a, 1, R.string.spg_first_progress));
                frame(23, 4.5);
                drainRecording();
                screen.onActivity(a -> assertProgress(a, 3, R.string.spg_first_progress));
                screen.recreate();
                screen.onActivity(a -> assertProgress(a, 3, R.string.spg_first_progress));
                frame(26, 11);
                drainRecording();
                screen.onActivity(a -> {
                    assertFalse(a.findViewById(R.id.recordHint).isShown());
                    assertFalse(a.findViewById(R.id.firstRowProgress).isShown());
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertEquals(1, plot.getSnapshot().rowCount());
                });
                dispatch(new Intent(Constants.ACTION.ACTION_STOP_RECORDING));
                drainRecording();
                set("is_recording", true);
                status(STATUS_CONNECTED_COLLECTING);
                frame(27, 12);
                frame(34, 15);
                drainRecording();
                screen.onActivity(a -> assertProgress(a, 3, R.string.spg_first_compact));
            }
        } finally {
            if (previous < 0) prefs.edit().remove(key).commit();
            else prefs.edit().putInt(key, previous).commit();
        }
    }

    private void assertProgress(AtomSpectraSpectrogram a, int seconds, int message) {
        android.widget.ProgressBar bar = a.findViewById(R.id.firstRowProgress);
        assertTrue(bar.isShown());
        assertEquals(10, bar.getMax());
        assertEquals(seconds, bar.getProgress());
        android.widget.TextView hint = a.findViewById(R.id.recordHint);
        assertTrue(hint.isShown());
        assertEquals(a.getString(message, 10 - seconds), hint.getText().toString());
    }

    @Test public void notificationShowsSavingTimeOnlyAfterWriteFailure() throws Exception {
        set("isRecordingSuspended", false);
        set("SearchFSM", 1);
        startFrames();
        drainRecording();
        Session session = (Session) service;
        String rows = app.getResources().getQuantityString(R.plurals.spg_notify_rows, 1, 1);
        long deadline = android.os.SystemClock.elapsedRealtime() + 5000;
        while (!session.notification.contains(rows) && android.os.SystemClock.elapsedRealtime() < deadline)
            android.os.SystemClock.sleep(20);
        assertTrue(session.notification, session.notification.contains(rows));
        assertTrue(session.notification, session.notification.contains(
                app.getString(R.string.spg_notify_dose, MeasurementData.instance.doseRate.compensated)));
        long stamp = 1700000000000L;
        set("spectrogramConfirmedAt", stamp);
        String date = AtomSpectraService.formatLocalTimeAsISOLikeString(new java.util.Date(stamp));
        String text = service.serviceNotificationText();
        assertTrue(text, text.contains(app.getString(R.string.spg_notify_duration, "00:00:02")));
        assertTrue(text, text.contains(app.getResources().getQuantityString(R.plurals.spg_notify_rows, 1, 1)));
        assertTrue(text, text.contains(app.getString(R.string.spg_notify_cps, 0)));
        assertFalse(text, text.contains(date));
        assertFalse(text, text.contains(app.getString(R.string.spg_notify_error)));
        frame(-1, 2);
        drainRecording();
        assertTrue(AtomSpectraService.isRecording());
        assertTrue(AtomSpectraService.spectrogramWriteFailed);
        text = session.notification;
        assertTrue(text, text.contains(app.getString(R.string.spg_notify_error)));
        long confirmed = field("spectrogramConfirmedAt").getLong(service);
        assertTrue(confirmed > stamp);
        date = AtomSpectraService.formatLocalTimeAsISOLikeString(new java.util.Date(confirmed));
        assertTrue(text, text.contains(app.getString(R.string.spg_last_confirmed, date)));
        set("spectrogramConfirmedAt", 0L);
        assertFalse(service.serviceNotificationText().contains(date));
    }

    @Test public void pausedDoseIsHiddenUntilNewIntegrationCompletes() throws Exception {
        set("isRecordingSuspended", false);
        set("SearchFSM", 1);
        startFrames();
        String oldDose = app.getString(R.string.spg_notify_dose, MeasurementData.instance.doseRate.compensated);
        assertTrue(service.serviceNotificationText().contains(oldDose));
        dispatch(new Intent(Constants.ACTION.ACTION_STOP_RECORDING));
        drainRecording();
        set("is_recording", true);
        status(STATUS_CONNECTED_COLLECTING);
        frame(16, 2.1);
        assertFalse(service.serviceNotificationText().contains(oldDose));
        frame(24, 3.2);
        assertTrue(service.serviceNotificationText().contains(
                app.getString(R.string.spg_notify_dose, MeasurementData.instance.doseRate.compensated)));
    }

    @Test public void startKeepsOpenedFilesSeparateFromNewRecording() throws Exception {
        File first = offlineRowsFile(3, 5), last = offlineRowsFile(7, 9);
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        try {
            SpectrogramArchive archive = offlineArchive(first);
            archive.append(offlineArchive(last).tail());
            data.replace(offlinePage(archive), archive, 0);
            startFrames();
            drainRecording();
            assertSame(archive, data.archive());
            assertEquals(5, archive.total);
            assertEquals(3, archive.snapshot().size());
            assertEquals(4, archive.tail().first);
            assertEquals(1, archive.tail().count);
            assertTrue(service.serviceNotificationText().contains(
                    app.getResources().getQuantityString(R.plurals.spg_notify_rows, 1, 1)));
            assertEquals(Collections.singletonList(archive.tail().file),
                    SpectrogramCatalog.files(app, archive.tailSeries));
            assertEquals(5, data.takeSnapshot().rowCount());
            assertTrue(data.closeCompleted(archive, archive.tail()));
            assertEquals(1, data.archive().total);
            frame(21, 3);
            finishFrames();
            assertEquals(2, data.archive().total);
            try (aswf8.AswfReader reader = aswf8.AswfReader.open(data.archive().tail().file.getPath())) {
                assertEquals(5, reader.readRow(0).counts[0]);
                assertEquals(6, reader.readRow(1).counts[0]);
            }
            assertTrue(first.isFile() && last.isFile());
        } finally {
            first.delete();
            last.delete();
        }
    }

    private File offlineRecordingFile() throws Exception {
        long[] counts = new long[foreground.getDataArray().length];
        counts[0] = 10;
        File file = new File(app.getCacheDir(), "offline-" + java.util.UUID.randomUUID() + ".aswf");
        aswf8.AswfWriter.write(file.getPath(), counts.length,
                Collections.singletonList(aswf8.Spectrum.of(counts, 1_000_000L, 0)));
        return file;
    }

    private SpectrogramArchive offlineArchive(File file) throws Exception {
        SpectrogramArchive archive = new SpectrogramArchive();
        archive.append(new SpectrogramArchive.Part(file, SpectrogramReader.version(file),
                new CancellationToken(), ignored -> {}, null));
        return archive;
    }

    private AtomSpectraSpectrogramData offlinePage(SpectrogramArchive archive) throws Exception {
        return archive.window(0, 100, new CancellationToken(), ignored -> {});
    }

    private File offlineRowsFile(long... pulses) throws Exception {
        long[] counts = new long[foreground.getDataArray().length];
        File file = new File(app.getCacheDir(), "offline-" + java.util.UUID.randomUUID() + ".aswf");
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), counts.length)) {
            for (long pulse : pulses) {
                counts[0] = pulse;
                writer.write(counts.clone(), 1_000_000L);
            }
            writer.complete();
            return file;
        } catch (Exception e) {
            file.delete();
            throw e;
        }
    }

    private static android.view.View rootOf(android.view.View view) {
        while (view.getParent() instanceof android.view.View) view = (android.view.View) view.getParent();
        return view;
    }

    private static android.view.View findShownText(String text) {
        for (android.view.View root : android.view.inspector.WindowInspector.getGlobalWindowViews()) {
            java.util.ArrayList<android.view.View> matches = new java.util.ArrayList<>();
            root.findViewsWithText(matches, text, android.view.View.FIND_VIEWS_WITH_TEXT);
            for (android.view.View v : matches) {
                if (!v.isShown() || !(v instanceof android.widget.TextView)) continue;
                if (text.contentEquals(((android.widget.TextView) v).getText())) return v;
            }
        }
        return null;
    }

    private static android.view.View findShownDescription(android.view.View root, String text) {
        java.util.ArrayList<android.view.View> matches = new java.util.ArrayList<>();
        root.findViewsWithText(matches, text, android.view.View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
        for (android.view.View v : matches) {
            if (!v.isShown()) continue;
            if (text.contentEquals(v.getContentDescription())) return v;
        }
        return null;
    }

    private static android.view.View clickableFor(android.view.View v) {
        while (v != null && !v.hasOnClickListeners()) {
            android.view.ViewParent parent = v.getParent();
            v = parent instanceof android.view.View ? (android.view.View) parent : null;
        }
        return v;
    }

    private static boolean clickShownText(String text) {
        android.view.View target = clickableFor(findShownText(text));
        return target != null && target.isEnabled() && target.performClick();
    }

    private static boolean clickShownDescription(android.view.View root, String text) {
        android.view.View target = clickableFor(findShownDescription(root, text));
        return target != null && target.isEnabled() && target.performClick();
    }

    private static android.view.View shownRow(String label) {
        android.view.View view = findShownText(label);
        return view != null && view.getParent() instanceof android.view.View
                ? (android.view.View) view.getParent() : null;
    }

    private static android.widget.CheckBox shownCheckBox(String label) {
        android.view.View row = shownRow(label);
        if (!(row instanceof android.view.ViewGroup)) return null;
        android.view.ViewGroup group = (android.view.ViewGroup) row;
        for (int i = 0; i < group.getChildCount(); i++)
            if (group.getChildAt(i) instanceof android.widget.CheckBox)
                return (android.widget.CheckBox) group.getChildAt(i);
        return null;
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void emptyArchiveMenuTogglesDisplayAndClosesViewDirectly() throws Exception {
        final android.app.Instrumentation test = InstrumentationRegistry.getInstrumentation();
        final SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        final boolean oldBackground = state.backgroundVisible, oldGaps = state.compactGaps;
        try (androidx.test.core.app.ActivityScenario<AtomSpectraSpectrogram> screen =
                     androidx.test.core.app.ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            test.waitForIdleSync();
            screen.onActivity(a -> {
                assertNull(AtomSpectraSpectrogramData.instance.archive());
                assertFalse(a.findViewById(R.id.spgSearch).isEnabled());
                assertEquals(android.view.View.VISIBLE, a.findViewById(R.id.recordHint).getVisibility());
                a.findViewById(R.id.spgMore).performClick();
            });
            test.waitForIdleSync();
            screen.onActivity(a -> {
                for (int title : new int[]{R.string.smenu_search, R.string.water_time,
                        R.string.smenu_slice, R.string.smenu_follow, R.string.smenu_map}) {
                    android.view.View row = shownRow(app.getString(title));
                    assertNotNull("Missing menu row " + app.getString(title), row);
                    assertFalse("Empty archive must disable " + app.getString(title), row.isEnabled());
                }
                assertTrue(clickShownText(app.getString(R.string.smenu_background)));
                assertEquals(!oldBackground, state.backgroundVisible);
                android.widget.CheckBox background = shownCheckBox(app.getString(R.string.smenu_background));
                assertNotNull(background);
                assertEquals(!oldBackground, background.isChecked());
                assertTrue(clickShownText(app.getString(R.string.smenu_gaps)));
                assertEquals(!oldGaps, state.compactGaps);
                android.widget.CheckBox gaps = shownCheckBox(app.getString(R.string.smenu_gaps));
                assertNotNull(gaps);
                assertEquals(!oldGaps, gaps.isChecked());
                android.view.View menu = rootOf(findShownText(app.getString(R.string.smenu_gaps)));
                assertNotNull(menu);
                assertTrue(clickShownDescription(menu, app.getString(android.R.string.cancel)));
            });
            test.waitForIdleSync();
            screen.onActivity(a -> {
                assertNull("Close icon must dismiss the menu", findShownText(app.getString(R.string.smenu_gaps)));
                assertFalse(a.isFinishing());
                a.findViewById(R.id.spgMore).performClick();
            });
            test.waitForIdleSync();
            screen.onActivity(a -> {
                assertTrue(clickShownText(app.getString(R.string.smenu_close)));
                assertTrue("Empty archive closes the view without confirmation", a.isFinishing());
                assertNull(findShownText(app.getString(R.string.smenu_close_question)));
            });
        } finally {
            state.setBackgroundVisible(oldBackground, PrefHelper.getASSharedPreferences(app));
            state.setCompactGaps(oldGaps, PrefHelper.getASSharedPreferences(app));
        }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void offlineArchiveOptionsMenuClosesViewAndClearsState() throws Exception {
        final android.app.Instrumentation test = InstrumentationRegistry.getInstrumentation();
        File file = null;
        try {
            file = offlineRecordingFile();
            final SpectrogramArchive archive = offlineArchive(file);
            AtomSpectraSpectrogramData.instance.replace(offlinePage(archive), archive, 0);
            try (androidx.test.core.app.ActivityScenario<AtomSpectraSpectrogram> screen =
                         androidx.test.core.app.ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                test.waitForIdleSync();
                screen.onActivity(a -> {
                    assertSame(archive, AtomSpectraSpectrogramData.instance.archive());
                    android.view.Menu menu = new android.widget.PopupMenu(a, a.findViewById(R.id.spgMore)).getMenu();
                    assertTrue(a.onCreateOptionsMenu(menu));
                    assertTrue(a.onPrepareOptionsMenu(menu));
                    android.view.MenuItem close = menu.findItem(R.id.action_spectrogram_clear);
                    assertEquals(a.getString(R.string.spg_close_view), close.getTitle().toString());
                    assertTrue(menu.findItem(R.id.action_spg_range).isEnabled());
                    assertTrue(menu.findItem(R.id.action_spg_follow).isEnabled());
                    assertTrue(a.onOptionsItemSelected(close));
                    assertTrue(a.isFinishing());
                    assertNull(AtomSpectraSpectrogramData.instance.archive());
                    assertNull(SpectrogramUIViewState.instance.fgLeftBound);
                    assertNull(SpectrogramUIViewState.instance.fgRightBound);
                });
                test.waitForIdleSync();
            }
        } finally {
            if (file != null) file.delete();
        }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void staleCloseConfirmationDoesNotClearArchiveReplacedWhileSheetWasOpen() throws Exception {
        final android.app.Instrumentation test = InstrumentationRegistry.getInstrumentation();
        File firstFile = null, secondFile = null;
        try {
            firstFile = offlineRecordingFile();
            secondFile = offlineRecordingFile();
            final SpectrogramArchive first = offlineArchive(firstFile);
            final SpectrogramArchive second = offlineArchive(secondFile);
            final AtomSpectraSpectrogramData secondPage = offlinePage(second);
            AtomSpectraSpectrogramData.instance.replace(offlinePage(first), first, 0);
            try (androidx.test.core.app.ActivityScenario<AtomSpectraSpectrogram> screen =
                         androidx.test.core.app.ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                test.waitForIdleSync();
                screen.onActivity(a -> a.findViewById(R.id.spgMore).performClick());
                test.waitForIdleSync();
                screen.onActivity(a -> {
                    assertTrue(clickShownText(app.getString(R.string.smenu_close)));
                    assertFalse(a.isFinishing());
                    assertNotNull(findShownText(app.getString(R.string.smenu_close_question)));
                    assertNotNull(findShownText(app.getString(R.string.smenu_confirm)));
                });
                test.waitForIdleSync();
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramData.instance.replace(secondPage, second, 0);
                    assertSame(second, AtomSpectraSpectrogramData.instance.archive());
                    assertTrue(clickShownText(app.getString(R.string.smenu_confirm)));
                    assertTrue("Stale confirmation must only leave the view", a.isFinishing());
                });
                test.waitForIdleSync();
                assertSame(second, AtomSpectraSpectrogramData.instance.archive());
                assertEquals(1, second.total);
                assertEquals(1, second.snapshot().size());
                assertNotNull(second.tail());
                assertEquals(1, second.tail().count);
            }
        } finally {
            if (firstFile != null) firstFile.delete();
            if (secondFile != null) secondFile.delete();
        }
    }
    private static void assertSingleExportRow(java.util.List<AtomSpectraSpectrogramData.SegmentExportRange> ranges,
                                               File file, long from, long to) {
        assertNotNull(ranges);
        assertEquals(1, ranges.size());
        assertEquals(android.net.Uri.fromFile(file), ranges.get(0).spectrogramFileName);
        assertEquals(from, ranges.get(0).fileFromDelta);
        assertEquals(to, ranges.get(0).fileToDelta);
    }

    private static void clearLiveSpectrogramFixture(File file, AtomSpectraSpectrogramData data,
                                                     SpectrogramUIViewState state) {
        data.clear();
        state.onNewRecording("");
        if (file != null && file.exists()) file.delete();
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void liveMixedGridRejectsBinningWithoutReplacingSelectionOrExportRows() throws Exception {
        File file = null;
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String binKey = Constants.CONFIG.CONF_SPG_SBIN;
        int previous = prefs.getInt(binKey, Integer.MIN_VALUE);
        String series = java.util.UUID.randomUUID().toString();
        try {
            file = SpectrogramStorage.newRecording(app, "Mixed" + System.nanoTime(), 1700000000000L);
            File expectedFile = file;
            // Keep the display model and its backing ASWF in sync, including both inline grids.
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 4)) {
                data.startPart(app, new Spectrum(4), android.net.Uri.fromFile(file), "test", series);
                for (int i = 0; i < 2; i++) {
                    double[] grid = {0, i + 1};
                    long[] counts = {5 + i, 2, 0, 0};
                    long end = 2000L + 1000L * i;
                    writer.write(aswf8.Spectrum.of(end * 10000L, 1000000, 1, i, 255, counts, grid, null));
                    data.addDelta(counts, 1.0, end, grid, RowTelemetry.EMPTY);
                }
                writer.complete();
            }
            SpectrogramArchive archive = data.archive();
            assertNotNull(archive);
            assertTrue(archive.live);
            assertEquals(2, archive.total);
            assertEquals(2, archive.window(0, 2, new CancellationToken(), ignored -> {}).rowCount());
            java.io.IOException mixedScale = assertThrows(java.io.IOException.class,
                    () -> SpectrogramRangeExporter.read(app, archive.range(0, 1).ranges,
                            "both", new CancellationToken(), ignored -> {}));
            assertTrue(mixedScale.getCause() instanceof SpectrogramRangeExporter.IncompatibleScale);
            Spectrum one = SpectrogramRangeExporter.read(app, archive.range(0, 0).ranges,
                    "first", new CancellationToken(), ignored -> {});
            assertArrayEquals(new long[]{5, 2, 0, 0}, one.getDataArray());
            assertEquals(1, one.getSpectrumTime(), 0);

            AtomSpectraSpectrogramData.Snapshot mixed = data.takeSnapshot();
            assertEquals(2, mixed.rowCount());
            assertEquals(1, mixed.stride());
            assertFalse("A live page with two grids in one bucket must not be grouped locally", mixed.canBinRows(2));

            state.onNewRecording(data.getRecordingId());
            state.fgLeftBound = mixed.project(0);
            state.fgRightBound = mixed.project(0);
            assertNotNull(state.fgLeftBound);
            assertNotNull(state.fgRightBound);
            state.selectRegion(false);
            state.fitTime = false;
            state.setSbin(2, prefs);

            try (androidx.test.core.app.ActivityScenario<AtomSpectraSpectrogram> screen =
                         androidx.test.core.app.ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView view = a.findViewById(R.id.viewSpectrogram);
                    AtomSpectraSpectrogramData.Snapshot page = view.getSnapshot();
                    assertNotNull(page);
                    assertSame(archive, page.source);
                    assertFalse(page.canBinRows(2));
                    assertEquals("Unsupported live grouping must fall back to single rows", 1, state.sbin);
                    assertEquals("Keep the saved manual step for other data", 2, prefs.getInt(binKey, 1));
                    assertTrue(state.fgSelected);
                    assertFalse(state.fgLost);
                    assertEquals(0L, page.globalRow(state.fgLeftBound));
                    assertEquals(0L, page.globalRow(state.fgRightBound));
                    assertSingleExportRow(page.freeze(state.fgLeftBound, state.fgRightBound), expectedFile, 0, 0);

                    // A one-line viewport needs a bin of two, but the grids cannot be combined locally.
                    int height = view.getHeight(), width = view.getWidth();
                    int footer = height - view.spectrogramPlotHeightPx(height);
                    view.layout(0, 0, width, footer + view.linePixels());
                    SpectrogramNavigator nav = new SpectrogramNavigator(a, view, () -> fail("unexpected local fit"));
                    try {
                        nav.bind(page);
                        assertEquals(1, view.linesPerScreen());
                        nav.fitRecording();
                        assertEquals(2, nav.requestedBin());
                        android.view.MotionEvent down = android.view.MotionEvent.obtain(
                                10, 10, android.view.MotionEvent.ACTION_DOWN, width / 2f, 1, 0);
                        try { assertTrue(nav.deferTouch(down)); }
                        finally { down.recycle(); }
                        assertEquals(2, nav.requestedBin());
                        assertSame(page, view.getSnapshot());
                        assertEquals(1, state.sbin);
                        assertSingleExportRow(page.freeze(state.fgLeftBound, state.fgRightBound), expectedFile, 0, 0);
                    } finally {
                        nav.close();
                        view.layout(0, 0, width, height);
                    }
                    a.applySpectrumBin(2);
                    assertEquals("Rejected regrouping must keep the current row step", 1, state.sbin);
                    assertTrue(state.fgSelected);
                    assertFalse(state.fgLost);
                    assertEquals(0L, page.globalRow(state.fgLeftBound));
                    assertEquals(0L, page.globalRow(state.fgRightBound));
                    assertSingleExportRow(page.freeze(state.fgLeftBound, state.fgRightBound), expectedFile, 0, 0);
                });
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            }
        } finally {
            clearLiveSpectrogramFixture(file, data, state);
            app.getSharedPreferences("aswf-series", 0).edit().remove(series).apply();
            if (file != null) app.getSharedPreferences("aswf-native", 0).edit().remove(file.getName()).apply();
            if (previous == Integer.MIN_VALUE) prefs.edit().remove(binKey).apply();
            else prefs.edit().putInt(binKey, previous).apply();
        }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void liveSelectionOutsideRenderedPageKeepsOriginalRowsForExport() throws Exception {
        File file = null;
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        try {
            startFrames();
            frame(24, 3);
            finishFrames();
            SpectrogramArchive archive = data.archive();
            assertNotNull(archive);
            assertTrue(archive.live);
            file = archive.tail().file;
            File expectedFile = file;

            AtomSpectraSpectrogramData.Snapshot full = data.takeSnapshot();
            assertEquals(2, full.rowCount());
            assertEquals(2, full.totalRows());
            AtomSpectraSpectrogramView.SelectionBound selected = full.project(0);
            assertNotNull(selected);

            AtomSpectraSpectrogramData pageData = archive.window(1, 1, new CancellationToken(), ignored -> {});
            assertTrue(data.moveWindow(pageData, archive, 1));
            assertFalse(data.followsTail());
            AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
            assertEquals(1L, page.firstRow());
            assertEquals(1, page.rowCount());
            assertEquals(2L, page.totalRows());
            assertTrue(page.outside(selected));

            state.onNewRecording(data.getRecordingId());
            state.fgLeftBound = selected;
            state.fgRightBound = selected;
            state.selectRegion(false);

            try (androidx.test.core.app.ActivityScenario<AtomSpectraSpectrogram> screen =
                         androidx.test.core.app.ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView view = a.findViewById(R.id.viewSpectrogram);
                    AtomSpectraSpectrogramData.Snapshot shown = view.getSnapshot();
                    assertNotNull(shown);
                    assertSame(archive, shown.source);
                    assertEquals(1L, shown.firstRow());
                    assertEquals(1, shown.rowCount());
                    assertTrue(state.fgSelected);
                    assertFalse(state.fgLost);
                    assertTrue("The earlier selection must remain outside the historical page",
                            shown.outside(state.fgLeftBound));
                    assertTrue(shown.outside(state.fgRightBound));
                    assertEquals(0L, shown.globalRow(state.fgLeftBound));
                    assertEquals(0L, shown.globalRow(state.fgRightBound));
                    assertSingleExportRow(shown.freeze(state.fgLeftBound, state.fgRightBound), expectedFile, 0, 0);
                });
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            }
            data.followTail();
            assertTrue(data.followsTail());
            AtomSpectraSpectrogramData.Snapshot restored = data.takeSnapshot();
            assertEquals(0, restored.firstRow());
            assertEquals(2, restored.rowCount());
            assertFalse(restored.outside(selected));
            assertSingleExportRow(restored.freeze(selected, selected), expectedFile, 0, 0);
            Spectrum one = SpectrogramRangeExporter.read(app, restored.freeze(selected, selected),
                    "first", new CancellationToken(), ignored -> {});
            assertEquals(5, one.getDataArray()[0]);
            assertEquals(1, one.getSpectrumTime(), 0);
        } finally {
            clearLiveSpectrogramFixture(file, data, state);
        }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void groupedArchivePageAdoptsStrideAndPreservesVisibleRows() throws Exception {
        File file = null;
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        int previousSbin = prefs.getInt(Constants.CONFIG.CONF_SPG_SBIN, 1);
        try {
            file = offlineRowsFile(3, 6, 9, 12, 15, 18, 21, 24);
            SpectrogramArchive archive = offlineArchive(file);
            AtomSpectraSpectrogramData raw = archive.window(0, 100, new CancellationToken(), ignored -> {});
            AtomSpectraSpectrogramData grouped = SpectrogramBins.window(archive, 0, 8, 3,
                    new CancellationToken(), ignored -> {});
            data.replace(raw, archive, 0);
            state.onNewRecording(data.getRecordingId());
            state.fitTime = false;
            prefs.edit().putInt(Constants.CONFIG.CONF_SPG_SBIN, 5).commit();

            try (androidx.test.core.app.ActivityScenario<AtomSpectraSpectrogram> screen =
                         androidx.test.core.app.ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView view = a.findViewById(R.id.viewSpectrogram);
                    AtomSpectraSpectrogramData.Snapshot initial = view.getSnapshot();
                    assertNotNull(initial);
                    assertEquals(1, initial.stride());
                    assertEquals(5, state.sbin);
                    assertEquals(5, prefs.getInt(Constants.CONFIG.CONF_SPG_SBIN, 1));

                    AtomSpectraSpectrogramView.SelectionBound first = initial.project(0);
                    AtomSpectraSpectrogramView.SelectionBound last = initial.project(7);
                    assertNotNull(first);
                    assertNotNull(last);
                    state.fgLeftBound = first;
                    state.fgRightBound = last;
                    state.selectRegion(false);

                    data.replace(grouped, archive, 0);
                    a.publishPage(0, 0);

                    AtomSpectraSpectrogramData.Snapshot shown = view.getSnapshot();
                    assertNotNull(shown);
                    assertNotSame(initial, shown);
                    assertSame(archive, shown.source);
                    assertEquals(0L, shown.firstRow());
                    assertEquals(8L, shown.totalRows());
                    assertEquals(8, shown.rowCount());
                    assertEquals(3, shown.stride());
                    assertEquals(3, shown.storedRows());
                    assertTrue(shown.canBinRows(3));
                    assertFalse(shown.canBinRows(2));
                    assertEquals("A grouped page sets the active time step", 3, state.sbin);
                    assertEquals("The grouped time step is saved", 3,
                            prefs.getInt(Constants.CONFIG.CONF_SPG_SBIN, 1));

                    assertTrue(state.fgSelected);
                    assertFalse(state.fgLost);
                    assertEquals(0L, shown.globalRow(state.fgLeftBound));
                    assertEquals(7L, shown.globalRow(state.fgRightBound));
                    assertSingleExportRow(shown.freeze(state.fgLeftBound, state.fgRightBound), archive.tail().file, 0, 7);

                    java.util.List<float[]> groups = shown.getSegments().get(0).getSpectrogram();
                    assertEquals(3, groups.size());
                    assertEquals(6f, groups.get(0)[0], 0.001f);
                    assertEquals(15f, groups.get(1)[0], 0.001f);
                    assertEquals(22.5f, groups.get(2)[0], 0.001f);
                });
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            }
        } finally {
            data.clear();
            state.onNewRecording("");
            prefs.edit().putInt(Constants.CONFIG.CONF_SPG_SBIN, previousSbin).commit();
            if (file != null && file.exists()) file.delete();
        }
    }

    private SpectrogramArchive splitRecording() throws Exception {
        startFrames(); status(STATUS_RECOVERING); status(STATUS_CONNECTED_COLLECTING);
        frame(1, 1); frame(7, 2); frame(10, 3); frame(12, 4);
        long until = android.os.SystemClock.elapsedRealtime() + 10000;
        SpectrogramArchive archive;
        do {
            archive = AtomSpectraSpectrogramData.instance.takeSnapshot().source;
            if (archive != null && archive.snapshot().size() == 2 && archive.tail().count >= 3) break;
            android.os.SystemClock.sleep(10);
        } while (android.os.SystemClock.elapsedRealtime() < until);
        assertNotNull(archive);
        assertEquals(2, archive.snapshot().size());
        assertEquals(3L, archive.tail().count);
        return archive;
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void closeCompletedDropsFinishedSelectionAndKeepsRecordingTail() throws Exception {
        final AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        final SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        final android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        final String binKey = Constants.CONFIG.CONF_SPG_SBIN;
        final int oldBin = prefs.getInt(binKey, Integer.MIN_VALUE);
        try {
            final SpectrogramArchive old = splitRecording();
            final long first = old.tail().first, last = old.total - 1, tailCount = old.tail().count;
            final File tail = old.tail().file;
            try (androidx.test.core.app.ActivityScenario<AtomSpectraSpectrogram> screen = androidx.test.core.app.ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramData.Snapshot page = ((AtomSpectraSpectrogramView) a.findViewById(R.id.viewSpectrogram)).getSnapshot();
                    assertSame(old, page.source);
                    state.fgLeftBound = page.project(0); state.fgRightBound = page.project(first); state.selectRegion(false);
                    state.bgLeftBound = page.project(first); state.bgRightBound = page.project(last); state.selectRegion(true);
                    a.findViewById(R.id.spgMore).performClick();
                });
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                screen.onActivity(a -> assertTrue(clickShownText(app.getString(R.string.close_completed))));
                SpectrogramArchive next = data.archive();
                assertNotSame(old, next);
                assertTrue(next.live); assertEquals(1, next.snapshot().size());
                assertEquals(tail.getPath(), next.tail().file.getPath());
                assertEquals(tailCount, next.tail().count);
                assertTrue(AtomSpectraService.isRecording());
                AtomSpectraSpectrogramData.Snapshot after = data.takeSnapshot();
                assertFalse("Finished-part selection must be dropped", state.fgSelected);
                screen.onActivity(a -> assertEquals(-1,
                        ((AtomSpectraSpectrogramView) a.findViewById(R.id.viewSpectrogram)).regionEdge(false, true)));
                assertTrue("Current-part selection must survive", state.bgSelected);
                assertEquals(0L, after.globalRow(state.bgLeftBound));
                assertEquals(last - first, after.globalRow(state.bgRightBound));
                frame(15, 5); finishFrames();
                assertEquals(tailCount + 1, data.archive().tail().count);
            }
        } finally {
            state.onNewRecording("");
            if (oldBin == Integer.MIN_VALUE) prefs.edit().remove(binKey).apply();
            else prefs.edit().putInt(binKey, oldBin).apply();
        }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void closeCompletedPreservesCurrentSelectionAndClosesSearch() throws Exception {
        final AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        final SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        final android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        final String binKey = Constants.CONFIG.CONF_SPG_SBIN;
        final int oldBin = prefs.getInt(binKey, Integer.MIN_VALUE);
        try {
            final SpectrogramArchive old = splitRecording();
            final long first = old.tail().first, last = old.total - 1, tailCount = old.tail().count;
            final File tail = old.tail().file;
            try (androidx.test.core.app.ActivityScenario<AtomSpectraSpectrogram> screen = androidx.test.core.app.ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramData.Snapshot page = ((AtomSpectraSpectrogramView) a.findViewById(R.id.viewSpectrogram)).getSnapshot();
                    assertSame(old, page.source);
                    state.fgLeftBound = page.project(first); state.fgRightBound = page.project(last); state.selectRegion(false);
                    state.bgLeftBound = page.project(0); state.bgRightBound = page.project(first); state.selectRegion(true);
                    a.findViewById(R.id.spgSearch).performClick();
                    assertNotNull("Search must be active", old.search);
                    a.findViewById(R.id.spgMore).performClick();
                });
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                screen.onActivity(a -> assertTrue(clickShownText(app.getString(R.string.close_completed))));
                SpectrogramArchive next = data.archive();
                assertNotSame(old, next);
                assertTrue(next.live); assertEquals(1, next.snapshot().size());
                assertEquals(tail.getPath(), next.tail().file.getPath());
                assertEquals(tailCount, next.tail().count);
                assertNull("A new archive cannot inherit a search from the removed parts", next.search);
                screen.onActivity(a -> assertNull(findShownText(a.getString(R.string.search_start))));
                assertTrue(AtomSpectraService.isRecording());
                AtomSpectraSpectrogramData.Snapshot after = data.takeSnapshot();
                assertTrue("Current-part selection must survive", state.fgSelected);
                assertEquals(0L, after.globalRow(state.fgLeftBound));
                assertEquals(last - first, after.globalRow(state.fgRightBound));
                assertFalse("Finished-part selection must be dropped", state.bgSelected);
                screen.onActivity(a -> assertEquals(-1,
                        ((AtomSpectraSpectrogramView) a.findViewById(R.id.viewSpectrogram)).regionEdge(true, true)));
                finishFrames();
            }
        } finally {
            state.onNewRecording("");
            if (oldBin == Integer.MIN_VALUE) prefs.edit().remove(binKey).apply();
            else prefs.edit().putInt(binKey, oldBin).apply();
        }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void staleCloseCompletedMenuActionLeavesReplacementArchiveIntact() throws Exception {
        final android.app.Instrumentation test = InstrumentationRegistry.getInstrumentation();
        final AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        final SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        final android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        final String binKey = Constants.CONFIG.CONF_SPG_SBIN;
        final int oldBin = prefs.getInt(binKey, Integer.MIN_VALUE);
        File replacementFile = null;
        try {
            final SpectrogramArchive old = splitRecording(); finishFrames();
            assertTrue(old.live);
            try (androidx.test.core.app.ActivityScenario<AtomSpectraSpectrogram> screen = androidx.test.core.app.ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                test.waitForIdleSync();
                screen.onActivity(a -> {
                    assertSame(old, ((AtomSpectraSpectrogramView) a.findViewById(R.id.viewSpectrogram)).getSnapshot().source);
                    a.findViewById(R.id.spgMore).performClick();
                });
                test.waitForIdleSync();
                replacementFile = offlineRecordingFile();
                final SpectrogramArchive replacement = offlineArchive(replacementFile);
                final AtomSpectraSpectrogramData loaded = offlinePage(replacement);
                screen.onActivity(a -> {
                    data.replace(loaded, replacement, 0); a.publishPage(0, 0);
                    assertSame(replacement, ((AtomSpectraSpectrogramView) a.findViewById(R.id.viewSpectrogram)).getSnapshot().source);
                    assertTrue(clickShownText(app.getString(R.string.close_completed)));
                    assertSame(replacement, data.archive());
                    assertFalse(a.isFinishing());
                });
                test.waitForIdleSync();
                assertSame(replacement, data.archive());
                assertEquals(1, replacement.total);
                assertEquals(1, replacement.snapshot().size());
                assertEquals(1, replacement.tail().count);
                assertEquals(1, data.takeSnapshot().rowCount());
            }
        } finally {
            state.onNewRecording("");
            if (oldBin == Integer.MIN_VALUE) prefs.edit().remove(binKey).apply();
            else prefs.edit().putInt(binKey, oldBin).apply();
            if (replacementFile != null) replacementFile.delete();
        }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void closeCompletedFromConfirmationKeepsRowsAppendedToSameTail() throws Exception {
        final AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        final SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        final android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        final String binKey = Constants.CONFIG.CONF_SPG_SBIN;
        final int oldBin = prefs.getInt(binKey, Integer.MIN_VALUE);
        try {
            final SpectrogramArchive old = splitRecording();
            final long first = old.tail().first, last = old.total - 1, tailCount = old.tail().count;
            final File tail = old.tail().file, finished = old.snapshot().get(0).file;
            try (androidx.test.core.app.ActivityScenario<AtomSpectraSpectrogram> screen =
                         androidx.test.core.app.ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramData.Snapshot page = ((AtomSpectraSpectrogramView) a.findViewById(R.id.viewSpectrogram)).getSnapshot();
                    assertSame(old, page.source);
                    state.fgLeftBound = page.project(0); state.fgRightBound = page.project(first); state.selectRegion(false);
                    state.bgLeftBound = page.project(first); state.bgRightBound = page.project(last); state.selectRegion(true);
                    android.view.Menu menu = new android.widget.PopupMenu(a, a.findViewById(R.id.spgMore)).getMenu();
                    a.onCreateOptionsMenu(menu); a.onPrepareOptionsMenu(menu);
                    assertTrue(a.onOptionsItemSelected(menu.findItem(R.id.action_spectrogram_clear)));
                });
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                assertNotNull(findShownText(app.getString(R.string.close_completed)));
                frame(15, 5); finishFrames();
                assertSame("Tail grows in the same archive while confirmation is open", old, data.archive());
                assertEquals(tailCount + 1, old.tail().count);
                screen.onActivity(a -> assertTrue(clickShownText(app.getString(R.string.close_completed))));
                SpectrogramArchive next = data.archive();
                assertNotSame(old, next); assertTrue(next.live); assertEquals(1, next.snapshot().size());
                assertEquals(tail.getPath(), next.tail().file.getPath());
                assertNotEquals(finished.getPath(), next.tail().file.getPath());
                assertEquals(tailCount + 1, next.total); assertEquals(tailCount + 1, next.tail().count);
                assertEquals(0L, next.tail().first);
                AtomSpectraSpectrogramData.Snapshot after = data.takeSnapshot();
                assertEquals(0L, after.firstRow()); assertEquals(tailCount + 1, after.rowCount());
                assertFalse("Finished-part selection must be dropped", state.fgSelected);
                assertTrue("Current-part selection must survive", state.bgSelected);
                assertEquals(0L, after.globalRow(state.bgLeftBound));
                assertEquals(tailCount - 1, after.globalRow(state.bgRightBound));
                assertFalse("Single live tail has nothing completed to close", data.closeCompleted(next, next.tail()));
                assertEquals(tailCount + 1, next.tail().count);
            }
        } finally {
            state.onNewRecording("");
            if (oldBin == Integer.MIN_VALUE) prefs.edit().remove(binKey).apply();
            else prefs.edit().putInt(binKey, oldBin).apply();
        }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void staleCloseCompletedInConfirmationRejectsNewTailInSameArchive() throws Exception {
        final AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        final SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        final android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        final String binKey = Constants.CONFIG.CONF_SPG_SBIN;
        final int oldBin = prefs.getInt(binKey, Integer.MIN_VALUE);
        try {
            final SpectrogramArchive old = splitRecording();
            final SpectrogramArchive.Part tail = old.tail();
            final long first = tail.first, last = old.total - 1, tailCount = tail.count, oldTotal = old.total;
            final File oldFile = tail.file;
            try (androidx.test.core.app.ActivityScenario<AtomSpectraSpectrogram> screen =
                         androidx.test.core.app.ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramData.Snapshot page = ((AtomSpectraSpectrogramView) a.findViewById(R.id.viewSpectrogram)).getSnapshot();
                    assertSame(old, page.source);
                    state.fgLeftBound = page.project(0); state.fgRightBound = page.project(first); state.selectRegion(false);
                    state.bgLeftBound = page.project(first); state.bgRightBound = page.project(last); state.selectRegion(true);
                    android.view.Menu menu = new android.widget.PopupMenu(a, a.findViewById(R.id.spgMore)).getMenu();
                    a.onCreateOptionsMenu(menu); a.onPrepareOptionsMenu(menu);
                    assertTrue(a.onOptionsItemSelected(menu.findItem(R.id.action_spectrogram_clear)));
                });
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                assertNotNull(findShownText(app.getString(R.string.close_completed)));
                frame(1, 1); frame(7, 2); finishFrames();
                assertSame("Replacement tail stays in the same archive", old, data.archive());
                assertEquals(3, old.snapshot().size()); assertSame(tail, old.snapshot().get(1));
                assertNotSame("Confirmation captured the old tail", tail, old.tail());
                assertEquals(oldTotal + 1, old.total);
                assertNotEquals(oldFile.getPath(), old.tail().file.getPath());
                screen.onActivity(a -> {
                    assertTrue(clickShownText(app.getString(R.string.close_completed)));
                    assertSame("A stale tail must not close the archive", old, data.archive());
                    assertEquals(3, old.snapshot().size()); assertSame(tail, old.snapshot().get(1));
                    assertEquals(tailCount, tail.count);
                    assertTrue(state.fgSelected); assertTrue(state.bgSelected);
                });
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                assertSame(old, data.archive());
                AtomSpectraSpectrogramData.Snapshot kept = data.takeSnapshot();
                assertSame(old, kept.source);
                assertEquals(0L, kept.globalRow(state.fgLeftBound));
                assertEquals(first, kept.globalRow(state.fgRightBound));
                assertEquals(first, kept.globalRow(state.bgLeftBound));
                assertEquals(last, kept.globalRow(state.bgRightBound));
            }
        } finally {
            state.onNewRecording("");
            if (oldBin == Integer.MIN_VALUE) prefs.edit().remove(binKey).apply();
            else prefs.edit().putInt(binKey, oldBin).apply();
        }
    }
}
