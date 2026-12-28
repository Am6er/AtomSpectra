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
