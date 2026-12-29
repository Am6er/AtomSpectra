package org.fe57.atomspectra;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.inspector.WindowInspector;
import android.widget.Button;
import android.widget.ListView;
import android.widget.TextView;

import androidx.test.core.app.ActivityScenario;
import androidx.test.filters.SdkSuppress;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.fe57.atomspectra.Constants.CONFIG.*;
import static org.junit.Assert.*;

/** Regression 403a420. Block system pickers and discovery, leaving the real activity lifecycle in place. */
@SdkSuppress(minSdkVersion = 29)
public class SpectrogramStartupTest {
    private final Instrumentation test = InstrumentationRegistry.getInstrumentation();

    private void directoryPrompt(ActivityScenario<AtomSpectra> screen, boolean confirm) {
        AtomicBoolean found = new AtomicBoolean();
        long limit = SystemClock.uptimeMillis() + 10000;
        do {
            screen.onActivity(a -> {
                for (View root : WindowInspector.getGlobalWindowViews()) {
                    if (!root.hasWindowFocus()) continue;
                    TextView message = root.findViewById(android.R.id.message);
                    Button ok = root.findViewById(android.R.id.button1);
                    if (message == null || ok == null ||
                            !a.getString(R.string.working_dir_rationale).contentEquals(message.getText())) continue;
                    found.set(true);
                    if (confirm) assertTrue(ok.performClick());
                }
            });
            if (found.get()) return;
            SystemClock.sleep(40);
        } while (SystemClock.uptimeMillis() < limit);
        fail("Missing working folder explanation");
    }

    private static ListView findIntervalChooser(View view, String offLabel) {
        if (view instanceof ListView) {
            ListView list = (ListView) view;
            if (list.getAdapter() != null && list.getAdapter().getCount() > 0
                    && offLabel.contentEquals(String.valueOf(list.getAdapter().getItem(0)))) return list;
        } else if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                ListView found = findIntervalChooser(group.getChildAt(i), offLabel);
                if (found != null) return found;
            }
        }
        return null;
    }

    private ListView intervalChooser(Activity activity) {
        String off = activity.getString(R.string.delta_off);
        for (View root : WindowInspector.getGlobalWindowViews()) {
            ListView list = findIntervalChooser(root, off);
            if (list != null) return list;
        }
        fail("Missing interval chooser");
        return null;
    }

    private void assertOffIntervalLabel(ActivityScenario<AtomSpectraSpectrogramSettings> screen) {
        screen.onActivity(activity -> {
            TextView delta = activity.findViewById(R.id.spgDeltaDurationText);
            assertNotNull("Missing delta interval setting", delta);
            assertEquals(activity.getString(R.string.settings_spg_save_delta_off),
                    delta.getText().toString());
        });
    }

    private void assertIntervalLabel(ActivityScenario<AtomSpectraSpectrogramSettings> screen, int seconds) {
        screen.onActivity(activity -> {
            TextView delta = activity.findViewById(R.id.spgDeltaDurationText);
            assertNotNull("Missing delta interval setting", delta);
            assertEquals(activity.getString(R.string.settings_spg_delta_duration, seconds),
                    delta.getText().toString());
        });
    }

    private void restorePreferences(SharedPreferences preferences, Map<String, ?> snapshot) {
        SharedPreferences.Editor editor = preferences.edit().clear();
        for (Map.Entry<String, ?> entry : snapshot.entrySet()) {
            String key = entry.getKey();
            Object value = entry.getValue();
            if (value instanceof Boolean) editor.putBoolean(key, (Boolean) value);
            else if (value instanceof Float) editor.putFloat(key, (Float) value);
            else if (value instanceof Integer) editor.putInt(key, (Integer) value);
            else if (value instanceof Long) editor.putLong(key, (Long) value);
            else if (value instanceof String) editor.putString(key, (String) value);
            else if (value instanceof Set) {
                Set<String> strings = new HashSet<>();
                for (Object item : (Set<?>) value) strings.add((String) item);
                editor.putStringSet(key, strings);
            } else {
                throw new AssertionError("Unsupported preference value for " + key + ": " + value);
            }
        }
        AtomicBoolean committed = new AtomicBoolean();
        test.runOnMainSync(() -> committed.set(editor.commit()));
        assertTrue("Could not restore preferences", committed.get());
    }

    private void await(String description, java.util.function.BooleanSupplier ready) {
        long deadline = SystemClock.uptimeMillis() + 15000;
        do {
            test.waitForIdleSync();
            if (ready.getAsBoolean()) return;
            SystemClock.sleep(40);
        } while (SystemClock.uptimeMillis() < deadline);
        fail("Timeout waiting for " + description);
    }

    private Button findButton(View view, String text) {
        if (view instanceof Button && text.contentEquals(((Button) view).getText())) return (Button) view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                Button found = findButton(group.getChildAt(i), text);
                if (found != null) return found;
            }
        }
        return null;
    }

    @Test public void exitCompletelyWhileRecordingRemovesTheServiceNotification() throws Exception {
        exitRecording(false);
    }

    @Test public void immediateRelaunchWaitsForClosingRecorderAndBindsFreshService() throws Exception {
        exitRecording(true);
    }

    private void exitRecording(boolean relaunch) throws Exception {
        Context app = test.getTargetContext();
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        assertNull("Use a clean test emulator", PrefHelper.getWorkingDir(app, false));
        Map<String, ?> old = prefs.getAll();
        if (android.os.Build.VERSION.SDK_INT >= 33 && !AppPermissions.areNotificationsAllowed(app))
            test.getUiAutomation().grantRuntimePermission(app.getPackageName(), android.Manifest.permission.POST_NOTIFICATIONS);
        android.app.NotificationManager manager = app.getSystemService(android.app.NotificationManager.class);
        AtomSpectraService.DeviceSessionState previousSession = AtomSpectraService.sessionState;
        java.io.File folder = java.nio.file.Files.createTempDirectory(app.getCacheDir().toPath(), "exit").toFile();
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Instrumentation.ActivityMonitor permissions = test.addMonitor(
                new IntentFilter("android.content.pm.action.REQUEST_PERMISSIONS"),
                new Instrumentation.ActivityResult(Activity.RESULT_CANCELED, new Intent()), true);
        prefs.edit().putBoolean(CONF_CHECK_POWER, false).putBoolean(CONF_PERMISSIONS_REQUESTED, true)
                .putBoolean(CONF_ADD_GPS_TO_FILES, false).putBoolean(CONF_DEVICE_REMEMBER, true)
                .putInt(CONF_DEVICE_MODE, DeviceChoice.MODE_OFFLINE).putInt(CONF_SPG_DELTA_DURATION, 1)
                .putString(CONF_DIRECTORY_SELECTED, folder.getAbsolutePath()).apply();
        try (ActivityScenario<AtomSpectra> screen = ActivityScenario.launch(AtomSpectra.class)) {
            java.lang.reflect.Field bound = AtomSpectra.class.getDeclaredField("boundService");
            bound.setAccessible(true);
            AtomSpectraService[] service = new AtomSpectraService[1];
            await("bound foreground service", () -> {
                screen.onActivity(a -> {
                    try { service[0] = (AtomSpectraService) bound.get(a); }
                    catch (IllegalAccessException e) { throw new AssertionError(e); }
                });
                return service[0] != null && AtomSpectraService.isStarted;
            });
            // Supply cumulative frames without hardware. The service, recorder, menu and OS are real.
            java.lang.reflect.Field input = AtomSpectraService.class.getDeclaredField("inputHandler");
            input.setAccessible(true);
            java.util.concurrent.FutureTask<Void> frames = new java.util.concurrent.FutureTask<>(() -> {
                java.lang.reflect.Field ready = AtomSpectraService.class.getDeclaredField("deviceReady");
                java.lang.reflect.Field status = AtomSpectraService.class.getDeclaredField("deviceStatus");
                ready.setAccessible(true);
                status.setAccessible(true);
                AtomSpectraService.sessionState = AtomSpectraService.DeviceSessionState.LOCKED;
                ready.setBoolean(null, true);
                status.setInt(null, SpectrumSource.STATUS_CONNECTED_COLLECTING);
                java.lang.reflect.Method record = AtomSpectraService.class.getDeclaredMethod("setRecordingState", boolean.class);
                java.lang.reflect.Method frame = AtomSpectraService.class.getDeclaredMethod(
                        "handleSpectrogramRecording", Spectrum.class, Integer.class);
                record.setAccessible(true);
                frame.setAccessible(true);
                record.invoke(service[0], true);
                long now = System.currentTimeMillis();
                for (int i = 1; i <= 2; i++) {
                    long[] counts = new long[1024];
                    counts[0] = i;
                    frame.invoke(service[0], new Spectrum(1024).setSpectrum(counts).setSpectrumTime(i)
                            .setSpectrumDate(now + i * 1000).setDeviceInfo("exit"), null);
                }
                return null;
            });
            assertTrue(((android.os.Handler) input.get(service[0])).post(frames));
            frames.get(10, java.util.concurrent.TimeUnit.SECONDS);
            java.util.concurrent.atomic.AtomicInteger notice = new java.util.concurrent.atomic.AtomicInteger(-1);
            await("active recorder and visible foreground notification", () -> AtomSpectraService.isRecording()
                    && AtomSpectraService.isSpectrogramRecordingActive()
                    && java.util.Arrays.stream(manager.getActiveNotifications()).anyMatch(n -> {
                        android.app.Notification value = n.getNotification();
                        if ((value.flags & android.app.Notification.FLAG_FOREGROUND_SERVICE) == 0
                                || !String.valueOf(value.extras.getCharSequence(android.app.Notification.EXTRA_TEXT))
                                .contains(app.getString(R.string.app_bar_spectrum_update))) return false;
                        notice.set(n.getId());
                        return true;
                    }));
            if (relaunch) {
                java.lang.reflect.Field recorder = AtomSpectraService.class.getDeclaredField("spectrogramRecorder");
                java.lang.reflect.Field worker = SpectrogramRecorder.class.getDeclaredField("worker");
                recorder.setAccessible(true);
                worker.setAccessible(true);
                ((java.util.concurrent.ExecutorService) worker.get(recorder.get(service[0]))).execute(() -> {
                    try { release.await(20, java.util.concurrent.TimeUnit.SECONDS); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                });
            }
            screen.onActivity(a -> assertTrue(a.onOptionsItemSelected(
                    new android.widget.PopupMenu(a, a.getWindow().getDecorView()).getMenu()
                            .add(0, R.id.action_exit, 0, R.string.action_exit))));
            AtomicBoolean confirmed = new AtomicBoolean();
            await("recording exit confirmation", () -> {
                screen.onActivity(a -> {
                    for (View root : WindowInspector.getGlobalWindowViews()) {
                        TextView message = root.findViewById(android.R.id.message);
                        if (message == null || !a.getString(R.string.dialog_confirm_exit_while_recording_message)
                                .contentEquals(message.getText())) continue;
                        Button exit = findButton(root, a.getString(R.string.dialog_exit_anyway_button));
                        assertNotNull(exit);
                        confirmed.set(exit.performClick());
                        break;
                    }
                });
                return confirmed.get();
            });
            if (relaunch) {
                // Android can defer destroying the outgoing activity until
                // the next task has drawn. Relaunch as soon as it is paused.
                await("closing service", () -> screen.getState() != androidx.lifecycle.Lifecycle.State.RESUMED
                        && AtomSpectraService.stopping);
                try (ActivityScenario<AtomSpectra> reopened = ActivityScenario.launch(AtomSpectra.class)) {
                    reopened.onActivity(a -> {
                        try { assertNull(bound.get(a)); }
                        catch (IllegalAccessException e) { throw new AssertionError(e); }
                    });
                    release.countDown();
                    await("new service with input queue", () -> {
                        AtomicBoolean ready = new AtomicBoolean();
                        reopened.onActivity(a -> {
                            try {
                                Object next = bound.get(a);
                                ready.set(next != null && next != service[0] && input.get(next) != null
                                        && AtomSpectraService.isStarted);
                            } catch (IllegalAccessException e) { throw new AssertionError(e); }
                        });
                        return ready.get();
                    });
                }
                return;
            }
            await("activity and recorder shutdown", () -> screen.getState() == androidx.lifecycle.Lifecycle.State.DESTROYED
                    && !AtomSpectraService.isStarted && !AtomSpectraService.isRecording()
                    && !AtomSpectraService.isSpectrogramRecordingActive());
            java.util.function.BooleanSupplier removed = () -> java.util.Arrays.stream(manager.getActiveNotifications())
                    .noneMatch(n -> n.getId() == notice.get());
            await("notification removal", removed);
            // A late recorder callback must not re-post the notification as a regular one.
            SystemClock.sleep(500);
            assertTrue("Service notification returned after shutdown", removed.getAsBoolean());
        } finally {
            release.countDown();
            test.removeMonitor(permissions);
            app.stopService(new Intent(app, AtomSpectraService.class));
            Thread.setDefaultUncaughtExceptionHandler(previous);
            await("service teardown", () -> !AtomSpectraService.isStarted && !AtomSpectraService.isRecording());
            AtomSpectraService.sessionState = previousSession;
            AtomSpectraSpectrogramData.instance.clear();
            restorePreferences(prefs, old);
            java.io.File[] files = folder.listFiles();
            if (files != null) for (java.io.File file : files) assertTrue(file.delete());
            assertTrue(folder.delete());
        }
    }

    @Test public void initialFolderDecisionPrecedesDeviceSelectionEvenAfterRecreation() {
        Context app = test.getTargetContext();
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        Map<String, ?> old = prefs.getAll();
        assertNull("Use a clean test emulator", PrefHelper.getWorkingDir(app, false));
        Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Instrumentation.ActivityResult cancelled = new Instrumentation.ActivityResult(Activity.RESULT_CANCELED,
                new Intent());
        // An action filter can also match an explicit intent with no action. Match the class first.
        Instrumentation.ActivityMonitor devices = test.addMonitor(
                AtomSpectraDeviceSelect.class.getName(), cancelled, true);
        Instrumentation.ActivityMonitor permissions = test.addMonitor(
                new IntentFilter("android.content.pm.action.REQUEST_PERMISSIONS"), cancelled, true);
        Instrumentation.ActivityMonitor picker = test.addMonitor(
                new IntentFilter(Intent.ACTION_OPEN_DOCUMENT_TREE), cancelled, true);
        prefs.edit().putBoolean(CONF_CHECK_POWER, false).putBoolean(CONF_PERMISSIONS_REQUESTED, true)
                .putBoolean(CONF_ADD_GPS_TO_FILES, false).apply();
        try (ActivityScenario<AtomSpectra> screen = ActivityScenario.launch(AtomSpectra.class)) {
            directoryPrompt(screen, false);
            assertEquals(0, devices.getHits());
            screen.recreate();
            directoryPrompt(screen, false);
            assertEquals(0, picker.getHits());
            assertEquals(0, devices.getHits());
            directoryPrompt(screen, true);
            long limit = SystemClock.uptimeMillis() + 10000;
            while (devices.getHits() == 0 && SystemClock.uptimeMillis() < limit) {
                test.waitForIdleSync();
                SystemClock.sleep(40);
            }
            assertEquals(1, picker.getHits());
            assertEquals(1, devices.getHits());
            assertNull(PrefHelper.getWorkingDir(app, false));
        } finally {
            test.removeMonitor(devices);
            test.removeMonitor(picker);
            test.removeMonitor(permissions);
            SharedPreferences.Editor restore = prefs.edit();
            for (String key : new String[]{CONF_CHECK_POWER, CONF_PERMISSIONS_REQUESTED, CONF_ADD_GPS_TO_FILES}) {
                if (old.containsKey(key)) restore.putBoolean(key, (Boolean) old.get(key));
                else restore.remove(key);
            }
            try {
                // Commit on the main thread while the listener still owns a live service.
                // Posting from a worker can deliver the callback after onDestroy().
                test.runOnMainSync(() -> assertTrue(restore.commit()));
            } finally {
                try {
                    app.stopService(new Intent(app, AtomSpectraService.class));
                    // stopService returns before onDestroy resets the shared foreground spectrum.
                    AtomicBoolean stopped = new AtomicBoolean();
                    long deadline = SystemClock.uptimeMillis() + 10000;
                    do {
                        test.runOnMainSync(() -> stopped.set(!AtomSpectraService.isStarted));
                        if (stopped.get()) break;
                        SystemClock.sleep(20);
                    } while (SystemClock.uptimeMillis() < deadline);
                    assertTrue("Service still owns the foreground spectrum", stopped.get());
                    test.waitForIdleSync();
                } finally {
                    Thread.setDefaultUncaughtExceptionHandler(previous);
                }
            }
        }
    }

    @Test public void settingsHomeSavesEditedRecordingNameAfterRecreation() {
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(test.getTargetContext());
        Map<String, ?> old = prefs.getAll();
        try {
            try (ActivityScenario<AtomSpectraSpectrogramSettings> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogramSettings.class)) {
                screen.onActivity(a -> a.<TextView>findViewById(R.id.spgRecordingName).setText("First series"));
                screen.recreate();
                screen.onActivity(a -> {
                    TextView name = a.findViewById(R.id.spgRecordingName);
                    assertEquals("First series", name.getText().toString());
                    name.setText("  Second series  ");
                    android.view.Menu menu = new android.widget.PopupMenu(a, name).getMenu();
                    assertTrue(a.onOptionsItemSelected(menu.add(0, android.R.id.home, 0, "Up")));
                    assertTrue(a.isFinishing());
                });
                test.waitForIdleSync();
            }
            assertEquals("Second series", prefs.getString(SpectrogramName.PREFERENCE, null));
            try (ActivityScenario<AtomSpectraSpectrogramSettings> reopened =
                         ActivityScenario.launch(AtomSpectraSpectrogramSettings.class)) {
                reopened.onActivity(a -> assertEquals("Second series",
                        a.<TextView>findViewById(R.id.spgRecordingName).getText().toString()));
            }
        } finally {
            restorePreferences(prefs, old);
        }
    }

    @Test public void existingProfileMigrationPersistsExplicitOffAcrossSettingsRestart() {
        Context app = test.getTargetContext();
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        Map<String, ?> old = prefs.getAll();
        try {
            assertTrue(prefs.edit().clear().putBoolean(SpectrogramRecorder.EARLY_SYNC, true).commit());
            assertFalse(prefs.contains(CONF_SPG_DELTA_DURATION));

            SpectrogramIntervalSetting.initialize(prefs);

            assertTrue("Existing profile must store the interval explicitly",
                    prefs.contains(CONF_SPG_DELTA_DURATION));
            assertEquals(0, prefs.getInt(CONF_SPG_DELTA_DURATION, -1));
            assertTrue(prefs.getBoolean(SpectrogramRecorder.EARLY_SYNC, false));
            try (ActivityScenario<AtomSpectraSpectrogramSettings> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogramSettings.class)) {
                assertOffIntervalLabel(screen);
                screen.recreate();
                test.waitForIdleSync();
                assertOffIntervalLabel(screen);
                assertTrue(prefs.contains(CONF_SPG_DELTA_DURATION));
                assertEquals(0, prefs.getInt(CONF_SPG_DELTA_DURATION, -1));
            }
            try (ActivityScenario<AtomSpectraSpectrogramSettings> restarted =
                         ActivityScenario.launch(AtomSpectraSpectrogramSettings.class)) {
                assertOffIntervalLabel(restarted);
                assertTrue(prefs.contains(CONF_SPG_DELTA_DURATION));
                assertEquals(0, prefs.getInt(CONF_SPG_DELTA_DURATION, -1));
                assertTrue(prefs.getBoolean(SpectrogramRecorder.EARLY_SYNC, false));
            }
        } finally {
            restorePreferences(prefs, old);
        }
    }

    @Test public void settingsChooserPersistsExplicitOffFromFreshDefaultAfterRestart() {
        Context app = test.getTargetContext();
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        Map<String, ?> old = prefs.getAll();
        try {
            assertTrue(prefs.edit().clear().commit());
            assertTrue(prefs.getAll().isEmpty());
            SpectrogramIntervalSetting.initialize(prefs);

            int initial = prefs.getInt(CONF_SPG_DELTA_DURATION, -1);
            assertEquals(Constants.SPG_INTERVAL_DEFAULT, initial);
            assertTrue("Fresh profile should keep a positive default interval", initial > 0);

            try (ActivityScenario<AtomSpectraSpectrogramSettings> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogramSettings.class)) {
                assertIntervalLabel(screen, initial);
                screen.onActivity(activity -> {
                    View delta = activity.findViewById(R.id.spgDeltaDurationText);
                    assertNotNull("Missing delta interval setting", delta);
                    assertTrue(delta.performClick());
                });
                test.waitForIdleSync();
                screen.onActivity(activity -> {
                    ListView choices = intervalChooser(activity);
                    int step = Constants.SPG_DELTA_DURATION_MIN;
                    assertEquals(1 + Constants.SPG_DELTA_DURATION_MAX / step,
                            choices.getAdapter().getCount());
                    int expectedIndex = initial % step == 0 ? initial / step : -1;
                    assertEquals("The current interval should be selected", expectedIndex,
                            choices.getCheckedItemPosition());
                    assertTrue(choices.performItemClick(choices, 0, choices.getItemIdAtPosition(0)));
                });
                test.waitForIdleSync();

                assertTrue(prefs.contains(CONF_SPG_DELTA_DURATION));
                assertEquals(0, prefs.getInt(CONF_SPG_DELTA_DURATION, -1));
                assertOffIntervalLabel(screen);
                screen.recreate();
                test.waitForIdleSync();
                assertOffIntervalLabel(screen);
                assertEquals(0, prefs.getInt(CONF_SPG_DELTA_DURATION, -1));
            }
            try (ActivityScenario<AtomSpectraSpectrogramSettings> restarted =
                         ActivityScenario.launch(AtomSpectraSpectrogramSettings.class)) {
                assertOffIntervalLabel(restarted);
                assertTrue(prefs.contains(CONF_SPG_DELTA_DURATION));
                assertEquals(0, prefs.getInt(CONF_SPG_DELTA_DURATION, -1));
            }
        } finally {
            restorePreferences(prefs, old);
        }
    }
}
