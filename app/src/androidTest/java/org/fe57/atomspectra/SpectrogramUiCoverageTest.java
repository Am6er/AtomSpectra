package org.fe57.atomspectra;

import android.app.Dialog;
import android.app.Instrumentation;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.view.inspector.WindowInspector;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.PopupMenu;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;

import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

public class SpectrogramUiCoverageTest {
    private final Instrumentation test = InstrumentationRegistry.getInstrumentation();
    private Map<String, ?> savedPreferences;

    @Before public void savePreferences() {
        android.content.Context app = test.getTargetContext();
        savedPreferences = PrefHelper.getASSharedPreferences(app).getAll();
        AtomSpectraSpectrogramData.instance.clear();
        AtomSpectraSpectrogramData.instance.setLimit(AtomSpectraSpectrogramData.MAX_ROWS);
        SpectrogramUIViewState.instance.onNewRecording("");
    }

    @After public void restorePreferences() {
        android.content.Context app = test.getTargetContext();
        android.content.SharedPreferences preferences = PrefHelper.getASSharedPreferences(app);
        android.content.SharedPreferences.Editor editor = preferences.edit().clear();
        for (Map.Entry<String, ?> entry : savedPreferences.entrySet()) {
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
            }
        }
        editor.apply();
        SpectrogramUIViewState.instance.loadFromPreferences(preferences);
        AtomSpectraSpectrogramData.instance.clear();
        AtomSpectraSpectrogramData.instance.setLimit(AtomSpectraSpectrogramData.MAX_ROWS);
        SpectrogramUIViewState.instance.onNewRecording("");
    }

    private static Object call(Object target, String name, Class<?>[] types, Object... args)
            throws ReflectiveOperationException {
        Method method = target.getClass().getDeclaredMethod(name, types);
        method.setAccessible(true);
        return method.invoke(target, args);
    }

    private static Field field(Class<?> type, String name) throws ReflectiveOperationException {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static void collect(View view, Class<?> type, List<View> result) {
        if (type.isInstance(view)) result.add(view);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) collect(group.getChildAt(i), type, result);
        }
    }

    private View visibleCheckBoxRoot() {
        AtomicReference<View> found = new AtomicReference<>();
        test.runOnMainSync(() -> {
            for (View root : WindowInspector.getGlobalWindowViews()) {
                if (!root.isShown() || root.getWindowToken() == null) continue;
                List<View> boxes = new ArrayList<>();
                collect(root, CheckBox.class, boxes);
                if (boxes.size() == SpectrogramChartsView.ORDER.length) {
                    found.set(root);
                    return;
                }
            }
        });
        assertNotNull("Missing chart chooser window", found.get());
        return found.get();
    }

    private TextView findText(View root, String text) {
        List<View> views = new ArrayList<>();
        collect(root, TextView.class, views);
        for (View view : views)
            if (text.contentEquals(((TextView) view).getText())) return (TextView) view;
        return null;
    }

    private TextView findClickableText(View root, String text) {
        List<View> views = new ArrayList<>();
        collect(root, TextView.class, views);
        for (View view : views) {
            TextView label = (TextView) view;
            if (text.contentEquals(label.getText()) && label.isClickable() && label.hasOnClickListeners())
                return label;
        }
        return null;
    }

    @Test public void menuWithoutSelectableBackgroundStillRunsTheChosenAction() {
        try (ActivityScenario<AtomSpectraSpectrogram> screen =
                     ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            screen.onActivity(activity -> {
                SpectrogramMenu actions = new SpectrogramMenu(activity);
                AtomicInteger clicks = new AtomicInteger();
                android.content.res.Resources.Theme theme = activity.getTheme();
                android.content.res.Resources.Theme saved = activity.getResources().newTheme();
                saved.setTo(theme);
                try {
                    // Simulate an owner whose theme omits the optional row highlight.
                    theme.setTo(activity.getResources().newTheme());
                    assertFalse(theme.resolveAttribute(android.R.attr.selectableItemBackground,
                            new android.util.TypedValue(), true));
                    actions.action(R.drawable.ic_smenu_close, R.string.smenu_scale, "", clicks::incrementAndGet);
                } finally {
                    theme.setTo(saved);
                }
                actions.show();
                try {
                    TextView label = findText(actions.getWindow().getDecorView(), activity.getString(R.string.smenu_scale));
                    assertNotNull(label);
                    View row = (View) label.getParent();
                    assertNull(row.getBackground());
                    assertTrue(row.performClick());
                    assertEquals(1, clicks.get());
                    assertFalse(actions.isShowing());
                } finally {
                    actions.dismiss();
                }
            });
        }
    }

    @Test public void menuHelpersHandleMissingItemsAndUnknownActions() throws Exception {
        try (ActivityScenario<AtomSpectraSpectrogram> screen =
                     ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            screen.onActivity(activity -> {
                try {
                    call(activity, "updateChannelBinMenu", new Class<?>[0]);
                    call(activity, "updateMapMenu", new Class<?>[0]);
                    call(activity, "updateBackgroundMenu", new Class<?>[0]);
                    call(activity, "updateScalePaletteMenu", new Class<?>[0]);

                    SpectrogramMenu actions = new SpectrogramMenu(activity);
                    AtomicInteger clicks = new AtomicInteger();
                    actions.action(R.drawable.ic_smenu_close, R.string.smenu_scale, "", clicks::incrementAndGet);
                    actions.show();
                    try {
                        TextView label = findText(actions.getWindow().getDecorView(), activity.getString(R.string.smenu_scale));
                        assertNotNull(label);
                        ViewGroup row = (ViewGroup) label.getParent();
                        assertEquals("only icon and label", 2, row.getChildCount());
                        assertTrue(row.performClick());
                        assertEquals(1, clicks.get());
                        assertFalse(actions.isShowing());
                    } finally {
                        actions.dismiss();
                    }
                    Field options = field(AtomSpectraSpectrogram.class, "optionsMenu");
                    Menu menu = new PopupMenu(activity, activity.findViewById(R.id.spgMore)).getMenu();
                    options.set(activity, menu);
                    call(activity, "buildChannelBinMenu", new Class<?>[0]);
                    menu.add(0, R.id.action_spectrogram_channel_bin, 0, "no submenu");
                    call(activity, "buildChannelBinMenu", new Class<?>[0]);

                    call(activity, "updateChannelBinMenu", new Class<?>[0]);
                    call(activity, "updateMapMenu", new Class<?>[0]);
                    call(activity, "updateBackgroundMenu", new Class<?>[0]);
                    call(activity, "updateScalePaletteMenu", new Class<?>[0]);

                    for (int id : new int[]{R.id.action_spectrogram_channel_bin,
                            R.id.action_spectrogram_view_map,
                            R.id.action_spectrogram_show_background,
                            R.id.action_spectrogram_compact_gaps,
                            R.id.action_palette_iron, R.id.action_palette_lime,
                            R.id.action_palette_yellow, R.id.action_palette_glow,
                            R.id.action_palette_gray, R.id.action_palette_ocean,
                            R.id.action_scale_lin, R.id.action_scale_sqrt, R.id.action_scale_log})
                        menu.add(0, id, 0, "item");
                    SpectrogramUIViewState state = SpectrogramUIViewState.instance;
                    String oldPalette = state.palette, oldScale = state.scale;
                    try {
                        for (String palette : new String[]{
                                AtomSpectraSpectrogramView.PALETTE_IRON, AtomSpectraSpectrogramView.PALETTE_LIME,
                                AtomSpectraSpectrogramView.PALETTE_YELLOW, AtomSpectraSpectrogramView.PALETTE_GLOW,
                                AtomSpectraSpectrogramView.PALETTE_GRAY, AtomSpectraSpectrogramView.PALETTE_OCEAN,
                                "unknown"}) {
                            state.palette = palette;
                            call(activity, "updateScalePaletteMenu", new Class<?>[0]);
                        }
                        for (String scale : new String[]{
                                AtomSpectraSpectrogramView.SCALE_LIN, AtomSpectraSpectrogramView.SCALE_LOG,
                                AtomSpectraSpectrogramView.SCALE_SQRT, "unknown"}) {
                            state.scale = scale;
                            call(activity, "updateScalePaletteMenu", new Class<?>[0]);
                        }
                        call(activity, "updateChannelBinMenu", new Class<?>[0]);
                        call(activity, "updateMapMenu", new Class<?>[0]);
                        call(activity, "updateBackgroundMenu", new Class<?>[0]);
                    } finally {
                        state.palette = oldPalette;
                        state.scale = oldScale;
                    }

                    MenuItem unknown = menu.add(0, 987654321, 0, "unknown");
                    assertFalse(activity.onOptionsItemSelected(unknown));
                    Object formatted = call(activity, "rate", new Class<?>[]{double.class}, .0123456);
                    assertNotNull(formatted);
                    Object rounded = call(activity, "rate", new Class<?>[]{double.class}, 12.345);
                    assertNotNull(rounded);
                    assertEquals(1f / activity.getResources().getDisplayMetrics().density,
                            activity.pxToDp(1f), 1e-6f);
                } catch (ReflectiveOperationException e) {
                    throw new AssertionError(e);
                }
            });
        }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void menuCommandsOpenColorAndTimeEditorsAndDisableEmptyArchiveRanges() throws Exception {
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            screen.onActivity(a -> {
                a.intervals.show(true, false);
                assertNull(a.dialogs.retain(null));
                data.replace(new AtomSpectraSpectrogramData(), new SpectrogramArchive(), 0);
                AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                plot.renderSpectrogram(data.takeSnapshot(), SpectrogramUIViewState.instance, false);
                assertSame(data.archive(), plot.getSnapshot().source);
                Menu menu = new PopupMenu(a, a.findViewById(R.id.spgMore)).getMenu();
                assertTrue(a.onCreateOptionsMenu(menu));
                assertTrue(a.onPrepareOptionsMenu(menu));
                assertFalse(menu.findItem(R.id.action_spg_range).isEnabled());
                assertFalse(menu.findItem(R.id.action_spg_follow).isEnabled());
                a.intervals.show(true, false);
                assertTrue(a.onOptionsItemSelected(menu.add(0, R.id.spgTime, 0, "time")));
            });
            test.waitForIdleSync();
            screen.onActivity(a -> {
                assertTrue(WindowInspector.getGlobalWindowViews().stream().anyMatch(root ->
                        root.isShown() && findText(root, a.getString(R.string.spg_view_all)) != null
                                && findText(root, a.getString(R.string.spg_custom)) != null));
            });
            test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
            test.waitForIdleSync();
            screen.onActivity(a -> {
                Menu menu = new PopupMenu(a, a.findViewById(R.id.spgMore)).getMenu();
                assertTrue(a.onOptionsItemSelected(menu.add(0, R.id.spgPeaks, 0, "display")));
            });
            test.waitForIdleSync();
            screen.onActivity(a -> assertTrue(WindowInspector.getGlobalWindowViews().stream().anyMatch(root ->
                    root.isShown() && findText(root, a.getString(R.string.display_group)) != null)));
            test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
            test.waitForIdleSync();
            screen.onActivity(a -> assertEquals(0, data.archive().total));
        }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 30)
    @Test public void settingsIgnoreClearedPreferenceKeyAndRejectNonLocalFileAuthority() throws Exception {
        android.content.Context app = test.getTargetContext();
        android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        String directory = Constants.CONFIG.CONF_DIRECTORY_SELECTED;
        String invalid = "file://elsewhere/retained";
        assertTrue(prefs.edit().putString(directory, invalid).commit());
        android.content.SharedPreferences isolated = app.getSharedPreferences("settings-clear-fixture", 0);
        assertTrue(isolated.edit().putBoolean("previous", true).commit());
        Field listener = field(AtomSpectraSpectrogramSettings.class, "logPreferenceChange");
        try (ActivityScenario<AtomSpectraSpectrogramSettings> screen =
                     ActivityScenario.launch(AtomSpectraSpectrogramSettings.class)) {
            screen.onActivity(a -> {
                TextView location = a.findViewById(R.id.spgRecordLocation);
                String missing = a.getString(R.string.spg_record_location, a.getString(R.string.error_working_dir_not_set));
                assertEquals(missing, location.getText().toString());
                android.content.SharedPreferences.OnSharedPreferenceChangeListener observer;
                try {
                    observer = (android.content.SharedPreferences.OnSharedPreferenceChangeListener) listener.get(a);
                } catch (IllegalAccessException e) { throw new AssertionError(e); }
                List<String> keys = new ArrayList<>();
                android.content.SharedPreferences.OnSharedPreferenceChangeListener capture = (sp, key) -> {
                    keys.add(key);
                    observer.onSharedPreferenceChanged(sp, key);
                };
                isolated.registerOnSharedPreferenceChangeListener(capture);
                try {
                    assertTrue(isolated.edit().clear().commit());
                    assertEquals(java.util.Collections.singletonList(null), keys);
                    assertTrue(isolated.edit().putBoolean("following", true).commit());
                    assertEquals(java.util.Arrays.asList(null, "following"), keys);
                    assertEquals(invalid, prefs.getString(directory, null));
                    assertEquals(missing, location.getText().toString());
                } finally {
                    isolated.unregisterOnSharedPreferenceChangeListener(capture);
                }
            });
        } finally {
            assertTrue(isolated.edit().clear().commit());
        }
    }

    @Test public void settingsUnknownMenuItemReturnsSuper() throws Exception {
        try (ActivityScenario<AtomSpectraSpectrogramSettings> screen =
                     ActivityScenario.launch(AtomSpectraSpectrogramSettings.class)) {
            screen.onActivity(activity -> {
                MenuItem item = new PopupMenu(activity, new View(activity)).getMenu()
                        .add(0, 987654, 0, "unknown");
                assertFalse(activity.onOptionsItemSelected(item));
            });
        }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void chartsChooserRowsLimitAndBandEditCallback() throws Exception {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        int oldMask = state.chartMask;
        boolean oldFromZero = state.chartsFromZero;
        try {
            try (ActivityScenario<AtomSpectraSpectrogram> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(activity -> {
                    state.chartMask = SpectrogramChartsView.DEFAULT;
                    state.chartsFromZero = true;
                    AtomSpectraSpectrogramView plot = activity.findViewById(R.id.viewSpectrogram);
                    plot.rates().charts.choose(activity, () -> {});
                });
                test.waitForIdleSync();
                View root = visibleCheckBoxRoot();
                test.runOnMainSync(() -> {
                    List<View> boxes = new ArrayList<>();
                    collect(root, CheckBox.class, boxes);
                    CheckBox peak = (CheckBox) boxes.get(1);
                    assertFalse(peak.isEnabled());
                    ((View) peak.getParent()).performClick();
                    assertFalse(peak.isChecked());
                    CheckBox all = (CheckBox) boxes.get(0);
                    assertTrue(all.isEnabled());
                    ((View) all.getParent()).performClick();
                    assertFalse(all.isChecked());
                    TextView hide = findText(root, activityString(root, R.string.side_hide));
                    assertNotNull(hide);
                    hide.performClick();
                });
                test.waitForIdleSync();
                assertEquals(0, state.chartMask);
            }

            AtomicInteger edits = new AtomicInteger();
            try (ActivityScenario<AtomSpectraSpectrogram> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(activity -> {
                    state.chartMask = 0;
                    state.chartsFromZero = false;
                    AtomSpectraSpectrogramView plot = activity.findViewById(R.id.viewSpectrogram);
                    plot.rates().charts.choose(activity, edits::incrementAndGet);
                });
                test.waitForIdleSync();
                View root = visibleCheckBoxRoot();
                String doneLabel = root.getContext().getString(R.string.water_done);
                test.runOnMainSync(() -> {
                    List<View> boxes = new ArrayList<>();
                    collect(root, CheckBox.class, boxes);
                    CheckBox band = (CheckBox) boxes.get(4);
                    assertFalse(band.isChecked());
                    ((View) band.getParent()).performClick();
                    assertTrue(band.isChecked());
                    TextView done = findClickableText(root, doneLabel);
                    assertNotNull(done);
                    done.performClick();
                });
                test.waitForIdleSync();
                assertEquals("chart mask " + state.chartMask, 1, edits.get());
                assertTrue((state.chartMask & 1) != 0);
                // Confirming an already selected band must not open the editor again.
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    plot.rates().charts.choose(a, edits::incrementAndGet);
                });
                test.waitForIdleSync();
                View reopened = visibleCheckBoxRoot();
                test.runOnMainSync(() -> {
                    TextView done = findClickableText(reopened, doneLabel);
                    assertNotNull(done);
                    assertTrue(done.performClick());
                });
                test.waitForIdleSync();
                assertEquals(1, edits.get());
                assertEquals(1, state.chartMask);
                assertFalse(state.chartsFromZero);
            }
        } finally {
            state.chartMask = oldMask;
            state.chartsFromZero = oldFromZero;
        }
    }

    private static String activityString(View root, int id) {
        return root.getContext().getString(id);
    }

    @Test public void dialogsTrackRetainCloseAndRestoreState() throws Exception {
        try (ActivityScenario<AtomSpectraSpectrogram> screen =
                     ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            screen.onActivity(activity -> {
                AtomSpectraSpectrogramData.instance.clear();
                EditText field = new EditText(activity);
                field.setText("12");
                CheckBox check = new CheckBox(activity);
                check.setChecked(true);
                Dialog first = new Dialog(activity);
                first.show();
                activity.dialogs.track(first, a -> {}, field, check);
                activity.dialogs.track(first, a -> {}, field, check);
                Object retained = activity.dialogs.retain(null);
                assertTrue(retained instanceof SpectrogramDialogs.State);
                SpectrogramDialogs.State state = (SpectrogramDialogs.State) retained;
                state.values[0] = Integer.valueOf(1);
                state.values[1] = "not-bool";
                state.restore(activity);
                assertEquals("12", field.getText().toString());
                assertTrue(check.isChecked());
                activity.dialogs.close();
                assertEquals("fallback", activity.dialogs.retain("fallback"));
                field.setText("changed");
                state.restore(activity);
                assertEquals("changed", field.getText().toString());

                Dialog second = new Dialog(activity);
                first.show();
                activity.dialogs.track(first, a -> {}, field);
                second.show();
                activity.dialogs.track(second, a -> {}, field);
                assertFalse(first.isShowing());
                activity.dialogs.track(second, a -> {}, field);
                Dialog third = new Dialog(activity);
                activity.dialogs.track(third, a -> {}, field);
                Dialog fourth = new Dialog(activity);
                activity.dialogs.track(fourth, a -> {}, field);
                activity.dialogs.close();
                assertFalse(second.isShowing());
            });
        }
    }

    private View visibleRootWith(int radioCount) {
        AtomicReference<View> found = new AtomicReference<>();
        test.runOnMainSync(() -> {
            for (View root : WindowInspector.getGlobalWindowViews()) {
                if (!root.isShown() || root.getWindowToken() == null) continue;
                List<View> radios = new ArrayList<>();
                collect(root, RadioButton.class, radios);
                if (radios.size() == radioCount) {
                    found.set(root);
                    return;
                }
            }
        });
        assertNotNull("Missing dialog window", found.get());
        return found.get();
    }

    private static Button findButton(View root, String text) {
        List<View> views = new ArrayList<>();
        collect(root, Button.class, views);
        for (View view : views)
            if (view instanceof Button && text.contentEquals(((Button) view).getText())) return (Button) view;
        return null;
    }

    private static List<EditText> edits(View root) {
        List<View> views = new ArrayList<>();
        collect(root, EditText.class, views);
        List<EditText> result = new ArrayList<>();
        for (View view : views) result.add((EditText) view);
        return result;
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void bandDialogUiCoversDisabledEnergyApplyAndAllChannels() throws Exception {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        SpectrogramBand oldBand = state.band;
        try (ActivityScenario<AtomSpectraSpectrogram> screen =
                     ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            state.band = SpectrogramBand.FULL;
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.addWindowSegment(null, 8, 0, "A");
            data.addDelta(new long[]{1, 2, 3}, 1, 1000, new double[0], RowTelemetry.EMPTY);
            AtomSpectraSpectrogramData.Snapshot noCal = data.takeSnapshot();
            screen.onActivity(activity -> {
                AtomSpectraSpectrogramView plot = activity.findViewById(R.id.viewSpectrogram);
                SpectrogramBandDialog.show(activity, noCal, plot.rates().charts);
            });
            test.waitForIdleSync();
            View root = visibleRootWith(2);
            test.runOnMainSync(() -> {
                List<View> radios = new ArrayList<>();
                collect(root, RadioButton.class, radios);
                RadioButton channels = (RadioButton) radios.get(0);
                RadioButton energy = (RadioButton) radios.get(1);
                assertFalse(energy.isEnabled());
                energy.setChecked(true);
                assertTrue(channels.isChecked());
                List<EditText> fields = edits(root);
                fields.get(0).setText("2");
                fields.get(1).setText("1");
                Button apply = findButton(root, root.getContext().getString(R.string.spg_band_apply));
                assertNotNull(apply);
                apply.performClick();
                assertEquals(root.getContext().getString(R.string.spg_band_invalid_order),
                        fields.get(1).getError().toString());
                Button all = findButton(root,
                        root.getContext().getString(R.string.spg_band_all_channels, 2));
                assertNotNull("Missing all-channels button", all);
                all.performClick();
            });
            test.waitForIdleSync();

            // Empty snapshot disables the all-channels button and leaves the form closable.
            AtomSpectraSpectrogramData.Snapshot empty = new AtomSpectraSpectrogramData().takeSnapshot();
            screen.onActivity(activity -> {
                AtomSpectraSpectrogramView plot = activity.findViewById(R.id.viewSpectrogram);
                SpectrogramBandDialog.show(activity, empty, plot.rates().charts);
            });
            test.waitForIdleSync();
            View emptyRoot = visibleRootWith(2);
            test.runOnMainSync(() -> {
                List<View> buttons = new ArrayList<>();
                collect(emptyRoot, Button.class, buttons);
                Button cancel = null;
                String cancelLabel = emptyRoot.getContext().getString(android.R.string.cancel);
                for (View view : buttons)
                    if (view instanceof Button && cancelLabel.contentEquals(((Button) view).getText()))
                        cancel = (Button) view;
                assertNotNull(cancel);
                Button allEmpty = findButton(emptyRoot,
                        emptyRoot.getContext().getString(R.string.spg_band_all_channels, 0));
                assertNotNull("Missing all-channels button for empty snapshot", allEmpty);
                assertFalse("All-channels button must be disabled", allEmpty.isEnabled());
                cancel.performClick();
            });
            test.waitForIdleSync();

            // Starting at channel zero does not select all channels if the upper end is smaller.
            screen.onActivity(activity -> {
                AtomSpectraSpectrogramView plot = activity.findViewById(R.id.viewSpectrogram);
                SpectrogramBandDialog.show(activity, noCal, plot.rates().charts);
            });
            test.waitForIdleSync();
            View limitedRoot = visibleRootWith(2);
            test.runOnMainSync(() -> {
                List<EditText> fields = edits(limitedRoot);
                fields.get(0).setText("0");
                fields.get(1).setText("1");
                Button apply = findButton(limitedRoot, limitedRoot.getContext().getString(R.string.spg_band_apply));
                assertNotNull(apply);
                assertTrue(apply.performClick());
            });
            test.waitForIdleSync();
            assertNotSame(SpectrogramBand.FULL, state.band);
            assertFalse(state.band.energy);
            assertEquals(3, state.band.rate(new long[]{1, 2, 3}, 1, new double[0]), 0);

            // Calibrated energy mode applies a non-default band.
            AtomSpectraSpectrogramData cal = new AtomSpectraSpectrogramData();
            cal.addWindowSegment(null, 8, 0, "A");
            cal.addDelta(new long[]{1, 2, 3}, 1, 1000, new double[]{0, 1}, RowTelemetry.EMPTY);
            AtomSpectraSpectrogramData.Snapshot calibrated = cal.takeSnapshot();
            state.band = SpectrogramBand.FULL;
            screen.onActivity(activity -> {
                AtomSpectraSpectrogramView plot = activity.findViewById(R.id.viewSpectrogram);
                SpectrogramBandDialog.show(activity, calibrated, plot.rates().charts);
            });
            test.waitForIdleSync();
            View calRoot = visibleRootWith(2);
            test.runOnMainSync(() -> {
                List<View> radios = new ArrayList<>();
                collect(calRoot, RadioButton.class, radios);
                RadioButton energy = (RadioButton) radios.get(1);
                assertTrue(energy.isEnabled());
                energy.setChecked(true);
                Button apply = findButton(calRoot, calRoot.getContext().getString(R.string.spg_band_apply));
                assertNotNull(apply);
                apply.performClick();
            });
            test.waitForIdleSync();
            assertTrue(state.band.energy);
        } finally {
            state.band = oldBand;
        }
    }

    @Test public void infoShowsDatedTitleAndLocalPartWithoutInventingAnUnknownRange() throws Exception {
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        data.clear();
        File named = writeCoverageRecording("info-archive");
        File local = new File(named.getParentFile(), "info-no-time-" + System.nanoTime() + ".aswf");
        File openEnded = new File(named.getParentFile(), "info-start-only-" + System.nanoTime() + ".aswf");
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(local.getPath(), 8)) {
                writer.write(new long[8], 1000000);
                writer.complete();
            }
            long start = 17000000100000000L;
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(openEnded.getPath(), 8)) {
                byte[] explicit = java.nio.ByteBuffer.allocate(8).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                        .putLong(start).array();
                writer.write(aswf8.Spectrum.of(Long.MIN_VALUE, 1000000, 1, 0, 255, new long[8],
                        new double[]{0, 1}, java.util.Collections.singletonMap(5, explicit)));
                writer.complete();
            }
            String label = "2026-03-24_07-32-04.aswf";
            SpectrogramArchive archive = new SpectrogramArchive();
            SpectrogramArchive.Part first = new SpectrogramArchive.Part(named, 8, new CancellationToken());
            first.displayName = label;
            SpectrogramArchive.Part second = new SpectrogramArchive.Part(local, 8, new CancellationToken());
            assertNull(second.displayName);
            assertFalse(second.bounds.hasStart);
            SpectrogramArchive.Part third = new SpectrogramArchive.Part(openEnded, 8, new CancellationToken());
            assertTrue(third.bounds.hasStart);
            assertEquals(start, third.bounds.start);
            assertFalse(third.bounds.hasEnd);
            archive.append(first);
            archive.append(second);
            archive.append(third);
            data.replace(archive.window(0, 3, new CancellationToken(), ignored -> {}), archive, 0);
            Field current = field(SpectrogramDialogs.class, "current");
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> {
                    TextView subtitle = a.findViewById(R.id.spgSubtitle);
                    assertEquals(View.VISIBLE, subtitle.getVisibility());
                    String date = new java.text.SimpleDateFormat("dd.MM.yyyy", java.util.Locale.getDefault())
                            .format(new java.util.GregorianCalendar(2026, 2, 24).getTime());
                    assertEquals(a.getString(R.string.water_details, a.getString(R.string.spectrogram_menu), date),
                            subtitle.getText().toString());
                    assertTrue(a.findViewById(R.id.spgTitle).performClick());
                    Dialog dialog;
                    try { dialog = (Dialog) current.get(a.dialogs); }
                    catch (IllegalAccessException error) { throw new AssertionError(error); }
                    View root = dialog.getWindow().getDecorView();
                    assertNotNull(findText(root, label));
                    assertNotNull(findText(root, local.getName()));
                    java.text.DateFormat fmt = java.text.DateFormat.getDateTimeInstance();
                    String range = a.getString(R.string.water_range, fmt.format(new java.util.Date(1699999999000L)),
                            fmt.format(new java.util.Date(1700000000000L)));
                    assertNotNull(findText(root, range));
                    assertNull(findText(root, a.getString(R.string.water_range,
                            fmt.format(new java.util.Date(second.bounds.start / 10000)),
                            fmt.format(new java.util.Date(second.bounds.end / 10000)))));
                    assertNotNull(findText(root, openEnded.getName()));
                    assertNull(findText(root, a.getString(R.string.water_range,
                            fmt.format(new java.util.Date(start / 10000)),
                            fmt.format(new java.util.Date(third.bounds.end / 10000)))));
                    dialog.dismiss();
                });
            }
            data.clear();
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> {
                    assertEquals(View.GONE, a.findViewById(R.id.spgSubtitle).getVisibility());
                    assertTrue(a.findViewById(R.id.spgTitle).performClick());
                    Dialog dialog;
                    try { dialog = (Dialog) current.get(a.dialogs); }
                    catch (IllegalAccessException error) { throw new AssertionError(error); }
                    View root = dialog.getWindow().getDecorView();
                    assertNotNull(findText(root, a.getString(R.string.water_info)));
                    assertNull(findText(root, label));
                    assertNull(findText(root, local.getName()));
                    dialog.dismiss();
                });
            }
        } finally {
            data.clear();
            archiveCleanup(named);
            archiveCleanup(local);
            archiveCleanup(openEnded);
        }
    }

    @Test public void spectrumBinBoundsAndRepeatKeepSettingsAndRangeWithoutArchive() throws Exception {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            screen.onActivity(a -> {
                android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(a);
                AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                assertNull(plot.getSnapshot().source);
                state.fitTime = false;
                state.clearIntervalZoom();
                try {
                    for (int bin : new int[]{1, SpectrogramUIViewState.MAX_SBIN, 2}) {
                        state.setSbin(bin, prefs);
                        int left = plot.getVisibleStartChannel(), right = plot.getVisibleEndChannel();
                        if (bin == 1) call(a, "reduceSpectrumBin", new Class<?>[0]);
                        else if (bin == SpectrogramUIViewState.MAX_SBIN)
                            call(a, "increaseSpectrumBin", new Class<?>[0]);
                        else a.applySpectrumBin(bin);
                        assertEquals(bin, state.sbin);
                        assertEquals(bin, prefs.getInt(Constants.CONFIG.CONF_SPG_SBIN, 0));
                        assertFalse(state.fitTime);
                        assertEquals(left, plot.getVisibleStartChannel());
                        assertEquals(right, plot.getVisibleEndChannel());
                    }
                } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
            });
        }
    }

    private File writeCoverageRecording(String name) throws Exception {
        android.content.Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();
        File file = new File(app.getCacheDir(), name + System.nanoTime() + ".aswf");
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 8)) {
            long[] counts = new long[8];
            counts[0] = 10;
            writer.write(aswf8.Spectrum.of(17000000000000000L, 1000000, 1, 0, 255, counts,
                    new double[]{0, 1}, java.util.Collections.emptyMap()));
            writer.complete();
        }
        return file;
    }

    @Test public void chartsValueCoversRatesTelemetryZeroExposureAndDefault() throws Exception {
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        data.clear();
        data.setLimit(AtomSpectraSpectrogramData.MAX_ROWS);
        try {
            data.addWindowSegment(null, 8, 0, "A");
            data.addDelta(new long[]{0, 0}, 0, 1000, new double[]{0, 1}, RowTelemetry.EMPTY);
            data.addDelta(new long[]{10, 20}, 1, 2000, new double[]{0, 1}, RowTelemetry.EMPTY);
            try (ActivityScenario<AtomSpectraSpectrogram> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(activity -> {
                    try {
                        AtomSpectraSpectrogramView plot = activity.findViewById(R.id.viewSpectrogram);
                        AtomSpectraSpectrogramData.Snapshot snapshot = plot.getSnapshot();
                        assertNotNull(snapshot);
                        SpectrogramFrame emptyFrame = new SpectrogramFrame(snapshot, 1, 1);
                        SpectrogramFrame groupFrame = new SpectrogramFrame(snapshot, 1, 2);
                        Constructor<?> ctor = AtomSpectraSpectrogramView.VirtualRowMeta.class
                                .getDeclaredConstructor(int.class, int.class);
                        ctor.setAccessible(true);
                        AtomSpectraSpectrogramView.VirtualRowMeta meta =
                                (AtomSpectraSpectrogramView.VirtualRowMeta) ctor.newInstance(0, 0);
                        SpectrogramChartsView charts = plot.rates().charts;
                        for (int type : new int[]{SpectrogramChartsView.ALL, SpectrogramChartsView.DOSE,
                                SpectrogramChartsView.COMP, SpectrogramChartsView.PEAK,
                                SpectrogramChartsView.ALT, SpectrogramChartsView.SPEED,
                                SpectrogramChartsView.PRESS, SpectrogramChartsView.BAND, 99}) {
                            charts.value(type, emptyFrame, meta);
                            charts.value(type, groupFrame, meta);
                        }
                        double emptyAll = charts.value(SpectrogramChartsView.ALL, emptyFrame, meta);
                        assertTrue("empty ALL=" + emptyAll, Double.isNaN(emptyAll));
                        assertEquals(30.0, charts.value(SpectrogramChartsView.ALL, groupFrame, meta), 1e-6);
                        assertTrue(Double.isNaN(charts.value(99, groupFrame, meta)));
                        charts.releasePage();
                        charts.releasePage();
                    } catch (ReflectiveOperationException e) {
                        throw new AssertionError(e);
                    }
                });
            }
        } finally {
            data.clear();
            SpectrogramUIViewState.instance.onNewRecording("");
        }
    }

    @Test public void colorEditorProtectsDraftDuringZoomAndRejectsItAfterArchiveChange() throws Exception {
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        File file = writeCoverageRecording("color-draft");
        SpectrogramColors.Draft[] draft = new SpectrogramColors.Draft[1];
        try {
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(file, 8, new CancellationToken()));
            data.replace(archive.window(0, 1, new CancellationToken(), ignored -> {}), archive, 0);
            Field controller = field(AtomSpectraSpectrogram.class, "colors");
            Field navigator = field(AtomSpectraSpectrogram.class, "navigator");
            Field pending = field(SpectrogramColors.class, "fitPending");
            try (ActivityScenario<AtomSpectraSpectrogram> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(activity -> {
                    try {
                        AtomSpectraSpectrogramView plot = activity.findViewById(R.id.viewSpectrogram);
                        SpectrogramColors colors = (SpectrogramColors) controller.get(activity);
                        assertSame(archive, plot.getSnapshot().source);
                        state.autoRange = true;
                        colors.zoomReady();
                        assertTrue(plot.visibleMaximum() > 0);
                        assertEquals(plot.visibleMaximum(), state.colorCeiling, 0);
                        state.colorBarMaxFraction = .5f;
                        colors.zoomReady();
                        assertEquals(1f, state.colorBarMaxFraction, 0);
                        colors.colorOptions();
                        state.colorBarMaxFraction = .75f;
                        colors.zoomReady();
                        colors.viewportChanged();
                        assertFalse(pending.getBoolean(colors));
                        assertEquals(.75f, state.colorBarMaxFraction, 0);
                        draft[0] = colors.retain();
                        assertNotNull(draft[0]);
                        assertSame(archive, draft[0].archive);
                        data.clear();
                        plot.renderSpectrogram(data.takeSnapshot(), state, false);
                        colors.showScale();
                        assertNull(colors.retain());
                        assertFalse(activity.findViewById(R.id.spgScaleInfo).isEnabled());

                        SpectrogramColors unbound = new SpectrogramColors(activity,
                                new AtomSpectraSpectrogramView(activity),
                                (SpectrogramNavigator) navigator.get(activity));
                        try {
                            unbound.showScale();
                            unbound.colorOptions();
                            assertNull(unbound.retain());
                            assertFalse(activity.findViewById(R.id.spgScaleInfo).isEnabled());
                        } finally {
                            unbound.close();
                        }
                    } catch (ReflectiveOperationException e) {
                        throw new AssertionError(e);
                    }
                });
                test.waitForIdleSync();
                screen.onActivity(activity -> {
                    try {
                        SpectrogramColors colors = (SpectrogramColors) controller.get(activity);
                        assertNull(data.archive());
                        colors.colorOptions(draft[0]);
                        assertNull(colors.retain());
                        colors.colorOptions();
                        assertNotNull(colors.retain());
                        colors.close();
                        colors.colorOptions();
                        assertNull(colors.retain());
                    } catch (ReflectiveOperationException e) {
                        throw new AssertionError(e);
                    }
                });
            }
        } finally {
            data.clear();
            archiveCleanup(file);
        }
    }

    @Test public void colorsEditorLifecycleAndEditorHelpers() throws Exception {
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        File file = writeCoverageRecording("colors-editor");
        try {
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(file, 8, new CancellationToken()));
            data.replace(archive.window(0, 1, new CancellationToken(), ignored -> {}), archive, 0);
            try (ActivityScenario<AtomSpectraSpectrogram> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(activity -> {
                    try {
                        AtomSpectraSpectrogramView plot = activity.findViewById(R.id.viewSpectrogram);
                        Field colorsField = AtomSpectraSpectrogram.class.getDeclaredField("colors");
                        colorsField.setAccessible(true);
                        SpectrogramColors colors = (SpectrogramColors) colorsField.get(activity);
                        state.autoRange = false;
                        colors.colorOptions();
                        SpectrogramColors.Draft draft = colors.retain();
                        assertNotNull(draft);
                        colors.showScale();
                        colors.colorOptions();
                        colors.colorOptions(draft);
                        Field editorField = SpectrogramColors.class.getDeclaredField("editor");
                        editorField.setAccessible(true);
                        Object editor = editorField.get(colors);
                        assertNotNull(editor);

                        call(editor, "updateMode", new Class<?>[0]);
                        call(editor, "updateChoices", new Class<?>[0]);
                        call(editor, "updateVisible", new Class<?>[0]);
                        call(editor, "sync", new Class<?>[0]);
                        call(editor, "restoreInputs", new Class[]{double.class, double.class,
                                String.class, String.class}, 0.5, 2.0, "0,5", "2");
                        call(editor, "setLimits", new Class[]{double.class, double.class}, 0.5, 2.0);
                        call(editor, "valid", new Class[]{double.class, double.class}, 1.0, 2.0);
                        call(editor, "valid", new Class[]{double.class, double.class}, 2.0, 1.0);
                        call(editor, "valid", new Class[]{double.class, double.class}, -1.0, 2.0);
                        call(editor, "validLimit", new Class[]{double.class}, Double.NaN);
                        state.wantDifference = true;
                        call(editor, "updateMode", new Class<?>[0]);
                        state.wantDifference = false;
                        call(editor, "updateMode", new Class<?>[0]);
                        for (int title : new int[]{R.string.display_values, R.string.spectrogram_palette,
                                R.string.smenu_scale}) {
                            call(editor, "choose", new Class[]{int.class}, title);
                            Field pickerField = editor.getClass().getDeclaredField("picker");
                            pickerField.setAccessible(true);
                            Dialog picker = (Dialog) pickerField.get(editor);
                            assertNotNull(picker);
                            picker.dismiss();
                        }
                        call(editor, "dropdown", new Class[]{int.class}, R.string.event_bg);
                        state.autoRange = true;
                        call(editor, "updateVisible", new Class<?>[0]);
                        call(editor, "sync", new Class<?>[0]);
                        state.autoRange = false;
                        colors.close();
                        assertNull(colors.retain());
                        colors.showScale();
                        colors.pageReady();
                        colors.zoomReady();
                        colors.viewportChanged();
                        colors.touch(true);
                        colors.touch(false);
                        colors.zoomReady();
                        colors.pageReady();
                        state.autoRange = true;
                        colors.zoomReady();
                        colors.viewportChanged();
                        colors.pageReady();
                        state.autoRange = false;
                    } catch (ReflectiveOperationException e) {
                        throw new AssertionError(e);
                    }
                });
            }
        } finally {
            data.clear();
            state.onNewRecording("");
            archiveCleanup(file);
        }
    }

    @Test public void activityCallbacksPreviewGuardsAndExportBranchEdges() throws Exception {
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        File file = writeCoverageRecording("activity");
        try {
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(file, 8, new CancellationToken()));
            data.replace(archive.window(0, 1, new CancellationToken(), ignored -> {}), archive, 0);
            try (ActivityScenario<AtomSpectraSpectrogram> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(activity -> {
                    try {
                        AtomSpectraSpectrogramView plot = activity.findViewById(R.id.viewSpectrogram);
                        assertFalse(activity.onDown(null));
                        activity.onShowPress(null);
                        assertFalse(activity.onSingleTapUp(null));
                        assertFalse(activity.onScroll(null, null, 0, 0));
                        activity.onLongPress(null);
                        assertFalse(activity.onFling(null, null, 0, 0));
                        Field listenerField = AtomSpectraSpectrogramView.class
                                .getDeclaredField("stateChangedListener");
                        listenerField.setAccessible(true);
                        Object listener = listenerField.get(plot);
                        assertNotNull(listener);
                        listener.getClass().getMethod("onColorChanged").invoke(listener);

                        // Region preview synchronization while drawing a slice, without preview,
                        // with null bounds, and with live bounds.
                        call(activity, "syncRegionsToPreview", new Class<?>[0]);
                        state.previewVisible = true;
                        call(activity, "syncRegionsToPreview", new Class<?>[0]);
                        List<AtomSpectraSpectrogramView.SelectionBound> bounds =
                                new ArrayList<>();
                        AtomSpectraSpectrogramData.Snapshot snapshot = plot.getSnapshot();
                        bounds.add(snapshot.atRow(snapshot.firstRow()));
                        state.setSelection(bounds.get(0), bounds.get(0), bounds.get(0), bounds.get(0));
                        state.selectRegion(false);
                        state.selectRegion(true);
                        call(activity, "syncRegionsToPreview", new Class<?>[0]);
                        Field sliceField = AtomSpectraSpectrogramView.class.getDeclaredField("slice");
                        sliceField.setAccessible(true);
                        sliceField.set(plot, new SpectrogramSlice(0, 0, true, false));
                        call(activity, "syncRegionsToPreview", new Class<?>[0]);
                        sliceField.set(plot, null);
                        state.clearSelection();

                        call(activity, "applyRegion", new Class[]{boolean.class, long.class, long.class},
                                false, 0L, 99L);
                        call(activity, "applyRegion", new Class[]{boolean.class, long.class, long.class},
                                true, 0L, 0L);
                        state.clearSelection();
                        call(activity, "savePreview", new Class<?>[0]);
                        call(activity, "savePreview", new Class<?>[0]);
                        call(activity, "saveComparison", new Class[]{
                                SpectrogramCompareDialog.State.class, boolean.class},
                                new SpectrogramCompareDialog.State(
                                        new SpectrogramArchive(), null, null, null, null), true);
                        call(activity, "showSpectrumExportNameDialog", new Class[]{
                                AtomSpectraSpectrogramData.Snapshot.class, java.util.List.class,
                                java.util.List.class, SpectrogramComparison.Mode.class, boolean.class},
                                snapshot, java.util.Collections.emptyList(), null,
                                SpectrogramComparison.Mode.OVERLAY, true);
                        call(activity, "showSpectrumExportNameDialog", new Class[]{
                                AtomSpectraSpectrogramData.Snapshot.class, java.util.List.class,
                                java.util.List.class, SpectrogramComparison.Mode.class, boolean.class},
                                snapshot, null, java.util.Collections.emptyList(),
                                SpectrogramComparison.Mode.OVERLAY, true);
                        call(activity, "showSpectrumExportNameDialog", new Class[]{
                                AtomSpectraSpectrogramData.Snapshot.class, java.util.List.class,
                                java.util.List.class, SpectrogramComparison.Mode.class, boolean.class},
                                snapshot, null, null, SpectrogramComparison.Mode.OVERLAY, true);
                        archive.failure = new IOException("broken source");
                        call(activity, "showSpectrumExportNameDialog", new Class[]{
                                AtomSpectraSpectrogramData.Snapshot.class, java.util.List.class,
                                java.util.List.class, SpectrogramComparison.Mode.class, boolean.class},
                                snapshot, java.util.Collections.singletonList((Object) null), null,
                                SpectrogramComparison.Mode.OVERLAY, true);
                        archive.failure = null;

                        activity.onActivityResult(12345, 0, null);
                        Field picker = field(AtomSpectraSpectrogram.class, "picker");
                        assertNull(picker.get(activity));
                        activity.onActivityResult(SpectrogramPicker.TREE_REQUEST, android.app.Activity.RESULT_CANCELED, null);
                        assertNull(picker.get(activity));
                        call(activity, "openFiles", new Class[]{java.util.List.class},
                                java.util.Collections.emptyList());
                        Field pressure = field(SpectrogramMemory.class, "pressure");
                        boolean previous = pressure.getBoolean(null);
                        try {
                            SpectrogramMemory.reset();
                            activity.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE);
                            assertFalse(pressure.getBoolean(null));
                            activity.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN);
                            assertFalse(pressure.getBoolean(null));
                            activity.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW);
                            assertTrue(pressure.getBoolean(null));
                            assertEquals(0, SpectrogramMemory.cacheBytes());
                        } finally {
                            pressure.setBoolean(null, previous);
                        }
                        activity.onSaveInstanceState(new android.os.Bundle());
                        call(activity, "updateExportButton", new Class<?>[0]);
                        assertNotNull(call(activity, "rate", new Class[]{double.class}, 0.05));
                        assertNotNull(call(activity, "rate", new Class[]{double.class}, 0.25));
                        assertTrue(activity.pxToDp(1f) > 0);
                        MenuItem unknown = new PopupMenu(activity, new View(activity)).getMenu()
                                .add(0, 987654, 0, "unknown");
                        assertFalse(activity.onOptionsItemSelected(unknown));
                        Field optionsMenu = AtomSpectraSpectrogram.class.getDeclaredField("optionsMenu");
                        optionsMenu.setAccessible(true);
                        optionsMenu.set(activity, null);
                        call(activity, "updateChannelBinMenu", new Class<?>[0]);
                        call(activity, "updateMapMenu", new Class<?>[0]);
                        call(activity, "updateBackgroundMenu", new Class<?>[0]);
                        call(activity, "updateScalePaletteMenu", new Class<?>[0]);
                    } catch (ReflectiveOperationException e) {
                        throw new AssertionError(e);
                    }
                });
            }
        } finally {
            state.previewVisible = false;
            data.clear();
            data.setLimit(AtomSpectraSpectrogramData.MAX_ROWS);
            state.onNewRecording("");
            archiveCleanup(file);
        }
    }

    @Test public void compareDialogFormattingRatesAndCurrentStateBranches() throws Exception {
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        File file = writeCoverageRecording("compare");
        try {
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(file, 8, new CancellationToken()));
            data.replace(archive.window(0, 1, new CancellationToken(), ignored -> {}), archive, 0);
            try (ActivityScenario<AtomSpectraSpectrogram> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(activity -> {
                    try {
                        org.fe57.atomspectra.SpectrogramEventFrame.Interval rows =
                                new org.fe57.atomspectra.SpectrogramEventFrame.Interval(0, 0, 0, 0);
                        org.fe57.atomspectra.SpectrogramEventFrame.Interval many =
                                new org.fe57.atomspectra.SpectrogramEventFrame.Interval(0, 2, 0, 0);
                        org.fe57.atomspectra.SpectrogramEventFrame.Interval sameDay =
                                new org.fe57.atomspectra.SpectrogramEventFrame.Interval(0, 0,
                                        1700000000000L, 1700003600000L);
                        org.fe57.atomspectra.SpectrogramEventFrame.Interval sameMonth =
                                new org.fe57.atomspectra.SpectrogramEventFrame.Interval(0, 0,
                                        1700000000000L, 1700170000000L);
                        org.fe57.atomspectra.SpectrogramEventFrame.Interval nextMonth =
                                new org.fe57.atomspectra.SpectrogramEventFrame.Interval(0, 0,
                                        1700000000000L, 1707000000000L);
                        SpectrogramCompareDialog.State state = new SpectrogramCompareDialog.State(
                                archive, sameDay, sameDay, null, SpectrogramComparison.Mode.OVERLAY);
                        SpectrogramCompareDialog dialog = new SpectrogramCompareDialog(
                                activity, archive, state, mode -> {});
                        Class<?>[] interval = {SpectrogramEventFrame.Interval.class};
                        Class<?>[] estimated = {SpectrogramEventFrame.Interval.class, long.class, long.class};
                        String single = activity.getString(R.string.event_single_row, 1L);
                        assertEquals(single, call(dialog, "times", interval, rows));
                        assertEquals(activity.getString(R.string.event_rows, 1L, 3L),
                                call(dialog, "times", interval, many));
                        java.util.TimeZone zone = java.util.TimeZone.getDefault();
                        try {
                            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"));
                            assertEquals("22:13 – 23:13", call(dialog, "times", interval, sameDay));
                            assertEquals("14.11 22:13 – 16.11 21:26", call(dialog, "times", interval, sameMonth));
                            assertEquals("14.11 22:13 – 03.02 22:40", call(dialog, "times", interval, nextMonth));
                            assertEquals("22:13 – 23:13", call(dialog, "times", estimated,
                                    rows, 1700000000000L, 1700003600000L));
                            assertEquals(single, call(dialog, "times", estimated, rows, 0L, 0L));
                        } finally {
                            java.util.TimeZone.setDefault(zone);
                        }
                        assertEquals(R.string.event_bg, call(dialog, "backgroundTitle", new Class<?>[0]));
                        assertEquals(R.string.event_sliced, call(dialog, "signalTitle", new Class<?>[0]));

                        Field ratesField = field(SpectrogramCompareDialog.class, "rates");
                        Field reference = field(SpectrogramCompareDialog.class, "referenceAvailable");
                        TextView rates = new TextView(activity);
                        ratesField.set(dialog, rates);
                        reference.setBoolean(dialog, false);
                        Class<?>[] rateArgs = {double[].class};
                        double[] readings = {3, 2};
                        String cps = activity.getString(R.string.spg_cps);
                        String bg = activity.getString(R.string.event_bg);
                        call(dialog, "updateRates", rateArgs, readings);
                        assertEquals(activity.getString(R.string.event_bad_grid), rates.getText().toString());
                        reference.setBoolean(dialog, true);
                        state.mode = SpectrogramComparison.Mode.DIFFERENCE;
                        call(dialog, "updateRates", rateArgs, readings);
                        assertEquals(activity.getString(R.string.spg_net_rate, SpectrogramProbe.netRate(-1), cps),
                                rates.getText().toString());
                        state.mode = SpectrogramComparison.Mode.SLICE;
                        call(dialog, "updateRates", rateArgs, readings);
                        assertEquals(activity.getString(R.string.spg_slice_rate, SpectrogramProbe.rate(2), cps),
                                rates.getText().toString());
                        state.mode = SpectrogramComparison.Mode.BACKGROUND;
                        call(dialog, "updateRates", rateArgs, readings);
                        assertEquals(activity.getString(R.string.event_interval, bg,
                                activity.getString(R.string.spg_rate_value, SpectrogramProbe.rate(3))),
                                rates.getText().toString());
                        state.backgroundOnly = true;
                        state.mode = SpectrogramComparison.Mode.OVERLAY;
                        call(dialog, "updateRates", rateArgs, readings);
                        String only = activity.getString(R.string.event_interval, bg,
                                activity.getString(R.string.spg_rate_value, SpectrogramProbe.rate(2)));
                        assertEquals(only, rates.getText().toString());
                        state.backgroundOnly = false;
                        call(dialog, "updateRates", rateArgs, new Object[]{null});
                        assertEquals(only, rates.getText().toString());
                        ratesField.set(dialog, null);
                        call(dialog, "updateRates", new Class[]{double[].class}, (Object) new double[]{1, 2});

                        Field tokenField = field(SpectrogramCompareDialog.class, "token");
                        CancellationToken request = new CancellationToken();
                        tokenField.set(dialog, request);
                        assertFalse((Boolean) call(dialog, "current",
                                new Class[]{CancellationToken.class}, request));
                        Field dialogField = field(SpectrogramCompareDialog.class, "dialog");
                        Dialog actual = (Dialog) dialogField.get(dialog);
                        actual.show();
                        assertTrue((Boolean) call(dialog, "current",
                                new Class[]{CancellationToken.class}, request));
                        CancellationToken other = new CancellationToken();
                        assertFalse((Boolean) call(dialog, "current",
                                new Class[]{CancellationToken.class}, other));
                        request.cancel();
                        assertFalse((Boolean) call(dialog, "current",
                                new Class[]{CancellationToken.class}, request));
                        actual.dismiss();

                        call(dialog, "selectMode",
                                new Class[]{SpectrogramComparison.Mode.class},
                                SpectrogramComparison.Mode.DIFFERENCE);
                        // A dialog whose archive no longer matches or lacks a foreground
                        // must not open a window.
                        SpectrogramCompareDialog missing = new SpectrogramCompareDialog(
                                activity, archive, new SpectrogramCompareDialog.State(
                                archive, null, null, null, null), mode -> {});
                        missing.show();
                        assertFalse(missing.visible());
                        SpectrogramCompareDialog wrong = new SpectrogramCompareDialog(
                                activity, archive, new SpectrogramCompareDialog.State(
                                new SpectrogramArchive(), null, sameDay, null, null), mode -> {});
                        wrong.show();
                        assertFalse(wrong.visible());

                        SpectrogramCompareDialog stale = new SpectrogramCompareDialog(
                                activity, archive, state, mode -> fail("stale comparison notified its owner"));
                        assertNotNull(state.foreground);
                        data.clear();
                        assertNotSame(archive, data.archive());
                        stale.show();
                        assertFalse(stale.visible());
                    } catch (ReflectiveOperationException e) {
                        throw new AssertionError(e);
                    }
                });
            }
        } finally {
            data.clear();
            SpectrogramUIViewState.instance.onNewRecording("");
            archiveCleanup(file);
        }
    }

    @Test public void displayColorsAndSelectionGuardsCoverLiveAndGuardBranches() throws Exception {
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        File file = writeCoverageRecording("display");
        try {
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(file, 8, new CancellationToken()));
            data.replace(archive.window(0, 1, new CancellationToken(), ignored -> {}), archive, 0);
            try (ActivityScenario<AtomSpectraSpectrogram> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(activity -> {
                    try {
                        AtomSpectraSpectrogramView plot = activity.findViewById(R.id.viewSpectrogram);
                        assertNotNull(plot.getSnapshot());
                        state.autoRange = false;
                        state.bgSelected = false;
                        state.backgroundVisible = false;
                        SpectrogramUIViewState.ColorSettings original = state.new ColorSettings();
                        activity.display.previewMode(1, original);
                        assertTrue(state.wantDifference);
                        assertTrue(state.bgSelected);
                        activity.display.previewMode(1, original);
                        activity.display.previewMode(2, original);
                        assertEquals(SpectrogramProjection.PEAKS, state.projection);
                        activity.display.previewMode(0, original);
                        assertEquals(SpectrogramProjection.ORIGINAL, state.projection);
                        activity.display.restoreColors(original);
                        boolean selected = state.fgSelected;
                        AtomSpectraSpectrogramView.SelectionBound left = state.fgLeftBound;
                        AtomSpectraSpectrogramView.SelectionBound right = state.fgRightBound;
                        for (long[] invalid : new long[][]{{-1, 0}, {0, -1}, {0, 100}}) {
                            activity.display.select(invalid[0], invalid[1]);
                            assertEquals(selected, state.fgSelected);
                            assertSame(left, state.fgLeftBound);
                            assertSame(right, state.fgRightBound);
                        }
                        activity.display.select(0, 0);
                        assertTrue(state.fgSelected);
                        activity.display.retain();
                        activity.display.selectionChanged();
                        state.clearSelection();
                        activity.display.selectionChanged();
                        activity.display.chooseRegion(false);
                        assertTrue(plot.sliceArmed());
                        assertFalse(plot.pickingBackground());
                        activity.display.chooseRegion(false);
                        assertFalse(plot.sliceArmed());
                        activity.display.chooseRegion(true);
                        assertTrue(plot.sliceArmed());
                        assertTrue(plot.pickingBackground());
                        activity.display.chooseRegion(true);
                        assertFalse(plot.sliceArmed());
                        state.bgSelected = true;
                        activity.display.selectionChanged();
                        activity.display.regionOptions(false);
                        activity.dialogs.close();
                        state.fgSelected = false;
                        state.bgSelected = false;
                        activity.display.describeBand(0, 0);
                        activity.display.compare(null);

                        Field colorsField = AtomSpectraSpectrogram.class.getDeclaredField("colors");
                        colorsField.setAccessible(true);
                        SpectrogramColors colors = (SpectrogramColors) colorsField.get(activity);
                        colors.showScale();
                        colors.showScale();
                        colors.viewportChanged();
                        colors.zoomReady();
                        colors.touch(true);
                        colors.touch(false);
                        colors.pageReady();
                        assertNull(colors.retain());
                        Field fitField = SpectrogramColors.class.getDeclaredField("fit");
                        fitField.setAccessible(true);
                        Runnable fit = (Runnable) fitField.get(colors);
                        Field touching = SpectrogramColors.class.getDeclaredField("touching");
                        touching.setAccessible(true);
                        Field editing = SpectrogramColors.class.getDeclaredField("editing");
                        editing.setAccessible(true);
                        Field closed = SpectrogramColors.class.getDeclaredField("closed");
                        closed.setAccessible(true);
                        boolean oldAuto = state.autoRange;
                        state.autoRange = true;
                        fit.run();
                        touching.setBoolean(colors, true);
                        fit.run();
                        touching.setBoolean(colors, false);
                        editing.setBoolean(colors, true);
                        fit.run();
                        editing.setBoolean(colors, false);
                        closed.setBoolean(colors, true);
                        fit.run();
                        closed.setBoolean(colors, false);
                        state.autoRange = oldAuto;
                        colors.close();
                    } catch (ReflectiveOperationException e) {
                        throw new AssertionError(e);
                    }
                });
            }
        } finally {
            data.clear();
            state.onNewRecording("");
            archiveCleanup(file);
        }
    }

    private static void archiveCleanup(File file) {
        SpectrogramStorage.discard(file);
    }

    @Test public void emptyDisplayGuardsReturnWithoutThrowing() throws Exception {
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        data.clear();
        state.onNewRecording("");
        try (ActivityScenario<AtomSpectraSpectrogram> screen =
                     ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            screen.onActivity(activity -> {
                SpectrogramUIViewState.ColorSettings original = state.new ColorSettings();
                activity.display.previewMode(0, original);
                activity.display.previewMode(1, original);
                activity.display.regionOptions(false);
                activity.display.regionOptions(true);
                activity.display.describeBand(0, 0);
                activity.display.compare(null);
                activity.display.select(0, 0);
                activity.display.selectionChanged();
                try {
                    AtomSpectraSpectrogramView.SelectionBound zero =
                            AtomSpectraSpectrogramView.SelectionBound.zeroIndex();
                    state.previewVisible = true;
                    state.setSelection(zero, zero, zero, zero);
                    call(activity, "syncRegionsToPreview", new Class<?>[0]);
                    call(activity, "applyRegion", new Class[]{boolean.class, long.class, long.class},
                            false, 0L, 0L);
                    state.clearSelection();
                    state.previewVisible = false;
                    call(activity, "savePreview", new Class<?>[0]);
                } catch (ReflectiveOperationException e) {
                    throw new AssertionError(e);
                }
            });
        }
    }

    @Test public void bandDialogCalibrationAndCheckedBoundBranches() throws Exception {
        try (ActivityScenario<AtomSpectraSpectrogram> screen =
                     ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            screen.onActivity(activity -> {
                try {
                    Method calibration = SpectrogramBandDialog.class.getDeclaredMethod(
                            "calibration", AtomSpectraSpectrogramData.Snapshot.class, int.class);
                    calibration.setAccessible(true);
                    Method checkedBound = SpectrogramBandDialog.class.getDeclaredMethod(
                            "checkedBound", EditText.class, boolean.class, int.class);
                    checkedBound.setAccessible(true);

                    AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
                    data.addWindowSegment(null, 8, 0, "A");
                    data.addDelta(new long[]{1, 2, 3}, 1, 1000, new double[]{0, 1}, RowTelemetry.EMPTY);
                    Object good = calibration.invoke(null, data.takeSnapshot(), 3);
                    Field available = good.getClass().getDeclaredField("available");
                    available.setAccessible(true);
                    assertTrue(available.getBoolean(good));

                    AtomSpectraSpectrogramData noCal = new AtomSpectraSpectrogramData();
                    noCal.addWindowSegment(null, 8, 0, "B");
                    noCal.addDelta(new long[]{1}, 1, 1000, new double[0], RowTelemetry.EMPTY);
                    Object unavailable = calibration.invoke(null, noCal.takeSnapshot(), 1);
                    assertFalse(available.getBoolean(unavailable));

                    AtomSpectraSpectrogramData nan = new AtomSpectraSpectrogramData();
                    nan.addWindowSegment(null, 8, 0, "C");
                    nan.addDelta(new long[]{1}, 1, 1000, new double[]{0, Double.NaN}, RowTelemetry.EMPTY);
                    Object nonFinite = calibration.invoke(null, nan.takeSnapshot(), 1);
                    assertFalse(available.getBoolean(nonFinite));

                    EditText field = new EditText(activity);
                    field.setText("1,5");
                    assertEquals(1.5, (Double) checkedBound.invoke(null, field, true, 3), 0);
                    field.setText("x");
                    assertNull(checkedBound.invoke(null, field, true, 3));
                    assertNotNull(field.getError());
                    field.setText("2.5");
                    assertNull(checkedBound.invoke(null, field, false, 3));
                    field.setText("-1");
                    assertNull(checkedBound.invoke(null, field, false, 3));
                    field.setText("3");
                    assertNull(checkedBound.invoke(null, field, false, 3));
                    field.setText("2");
                    assertEquals(2.0, (Double) checkedBound.invoke(null, field, false, 3), 0);
                    field.setText("999999999999999999999999999999");
                    assertNull(checkedBound.invoke(null, field, false, 3));
                } catch (ReflectiveOperationException e) {
                    throw new AssertionError(e);
                }
            });
        }
    }

    private static android.text.TextWatcher captionUpdate(CountDownLatch updated) {
        return new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {}
            public void afterTextChanged(android.text.Editable s) { updated.countDown(); }
        };
    }

    private void awaitIntervalReads(SpectrogramIntervals intervals) throws Exception {
        java.util.concurrent.ExecutorService worker = (java.util.concurrent.ExecutorService)
                field(SpectrogramIntervals.class, "worker").get(intervals);
        worker.submit(() -> {}).get(10, TimeUnit.SECONDS);
        test.waitForIdleSync();
    }

    @Test public void spectrogramWithoutSystemActionBarStillOpensItsControls() {
        androidx.test.runner.MonitoringInstrumentation runner = (androidx.test.runner.MonitoringInstrumentation) test;
        runner.interceptActivityUsing(new androidx.test.runner.intercepting.SingleActivityFactory<AtomSpectraSpectrogram>(
                AtomSpectraSpectrogram.class) {
            @Override protected AtomSpectraSpectrogram create(android.content.Intent intent) {
                return new AtomSpectraSpectrogram() {
                    @Override protected void onCreate(android.os.Bundle state) {
                        requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
                        super.onCreate(state);
                    }
                };
            }
        });
        try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            screen.onActivity(a -> {
                assertNull(a.getActionBar());
                assertTrue(a.findViewById(R.id.viewSpectrogram).isShown());
                View more = a.findViewById(R.id.spgMore);
                assertTrue(more.isShown());
                assertTrue(more.performClick());
                assertNotNull(a.dialogs.retain(null));
            });
        } finally {
            runner.useDefaultInterceptingActivityFactory();
        }
    }

    @Test public void intervalBeforeFirstDrawOrWithoutAnArchiveDoesNotOpenAnEditor() throws Exception {
        androidx.test.runner.lifecycle.ActivityLifecycleMonitor monitor =
                androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance();
        AtomicInteger beforeStart = new AtomicInteger();
        androidx.test.runner.lifecycle.ActivityLifecycleCallback callback = (activity, stage) -> {
            if (!(activity instanceof AtomSpectraSpectrogram)
                    || stage != androidx.test.runner.lifecycle.Stage.CREATED) return;
            AtomSpectraSpectrogram host = (AtomSpectraSpectrogram) activity;
            AtomSpectraSpectrogramView plot = host.findViewById(R.id.viewSpectrogram);
            if (plot.getSnapshot() == null) {
                host.intervals.show(false, false);
                if (host.dialogs.retain(null) == null) beforeStart.incrementAndGet();
            }
        };
        monitor.addLifecycleCallback(callback);
        try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            screen.onActivity(a -> {
                assertEquals(1, beforeStart.get());
                AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                assertNotNull(plot.getSnapshot());
                assertNull(plot.getSnapshot().source);
                a.intervals.show(true, false);
                assertNull(a.dialogs.retain(null));
            });
        } finally {
            monitor.removeLifecycleCallback(callback);
        }
    }

    @Test public void folderNameLookupKeepsFallbackOnMissingNamesAndClosingScreens() throws Exception {
        android.content.Context app = test.getTargetContext();
        android.net.Uri tree = SpectrogramTestDocuments.grant(app);
        android.net.Uri root = android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, "fixtures");
        assertTrue(PrefHelper.getASSharedPreferences(app).edit()
                .putString(Constants.CONFIG.CONF_DIRECTORY_SELECTED, tree.toString()).commit());
        for (String marker : new String[]{"SettingsNullName.txt", "SettingsEmptyName.txt"}) {
            android.net.Uri flag = android.provider.DocumentsContract.createDocument(
                    app.getContentResolver(), root, "text/plain", marker);
            assertNotNull(flag);
            try {
                assertEquals(marker.contains("Null") ? null : "",
                        androidx.documentfile.provider.DocumentFile.fromTreeUri(app, tree).getName());
                checkFolderLabel(false, false, false);
            } finally {
                assertTrue(android.provider.DocumentsContract.deleteDocument(app.getContentResolver(), flag));
            }
        }
        checkFolderLabel(true, false, false);
        checkFolderLabel(true, true, false);
        checkFolderLabel(true, false, true);
    }

    private void checkFolderLabel(boolean named, boolean destroy, boolean finish) throws Exception {
        CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicReference<Thread> worker = new AtomicReference<>();
        AtomicReference<TextView> label = new AtomicReference<>();
        AtomicReference<String> expected = new AtomicReference<>();
        androidx.test.runner.MonitoringInstrumentation runner = (androidx.test.runner.MonitoringInstrumentation) test;
        runner.interceptActivityUsing(new androidx.test.runner.intercepting.SingleActivityFactory<AtomSpectraSpectrogramSettings>(
                AtomSpectraSpectrogramSettings.class) {
            @Override protected AtomSpectraSpectrogramSettings create(android.content.Intent intent) {
                return new AtomSpectraSpectrogramSettings() {
                    @Override protected void onCreate(android.os.Bundle state) {
                        requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
                        super.onCreate(state);
                    }
                    @Override public android.content.Context getApplicationContext() {
                        android.content.Context app = super.getApplicationContext();
                        if ("Spectrogram-FolderName".equals(Thread.currentThread().getName())) {
                            worker.set(Thread.currentThread());
                            started.countDown();
                            try { assertTrue(release.await(10, TimeUnit.SECONDS)); }
                            catch (InterruptedException e) { throw new AssertionError(e); }
                        }
                        return app;
                    }
                };
            }
        });
        try (ActivityScenario<AtomSpectraSpectrogramSettings> screen =
                     ActivityScenario.launch(AtomSpectraSpectrogramSettings.class)) {
            assertTrue(started.await(5, TimeUnit.SECONDS));
            screen.onActivity(a -> {
                assertNull(a.getActionBar());
                label.set(a.findViewById(R.id.spgRecordLocation));
                String fallback = a.getString(R.string.spg_record_location, a.getString(R.string.error_working_dir_not_set));
                assertEquals(fallback, label.get().getText().toString());
                expected.set(named && !finish && !destroy ? a.getString(R.string.spg_record_location, "fixtures") : fallback);
            });
            if (destroy) screen.moveToState(androidx.lifecycle.Lifecycle.State.DESTROYED);
            if (finish) {
                screen.onActivity(a -> {
                    release.countDown();
                    try { worker.get().join(3000); }
                    catch (InterruptedException e) { throw new AssertionError(e); }
                    assertFalse(worker.get().isAlive());
                    a.finish();
                    assertTrue(a.isFinishing());
                    assertFalse(a.isDestroyed());
                });
            } else release.countDown();
            worker.get().join(5000);
            assertFalse(worker.get().isAlive());
            test.waitForIdleSync();
            test.runOnMainSync(() -> assertEquals(expected.get(), label.get().getText().toString()));
        } finally {
            release.countDown();
            runner.useDefaultInterceptingActivityFactory();
            if (worker.get() != null) worker.get().join(5000);
        }
    }

    @Test public void delayedPublicationCheckLeavesClosingSettingsUntouched() throws Exception {
        for (boolean destroyed : new boolean[]{true, false}) {
            java.util.concurrent.CountDownLatch started = new java.util.concurrent.CountDownLatch(1);
            java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
            java.util.concurrent.CountDownLatch drained = new java.util.concurrent.CountDownLatch(1);
            AtomicReference<View> retry = new AtomicReference<>();
            SpectrogramStorage.checkPending(test.getTargetContext(), () -> {
                started.countDown();
                try { release.await(); }
                catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
            });
            try {
                assertTrue(started.await(5, TimeUnit.SECONDS));
                try (ActivityScenario<AtomSpectraSpectrogramSettings> screen =
                             ActivityScenario.launch(AtomSpectraSpectrogramSettings.class)) {
                    screen.onActivity(a -> {
                        View button = a.findViewById(R.id.spgRetryPublish);
                        retry.set(button);
                        // Preserve the disabled retry state while an earlier check is in flight.
                        button.setEnabled(false);
                        button.setVisibility(View.INVISIBLE);
                    });
                    SpectrogramStorage.checkPending(test.getTargetContext(), drained::countDown);
                    if (destroyed) {
                        screen.moveToState(androidx.lifecycle.Lifecycle.State.DESTROYED);
                        release.countDown();
                        assertTrue(drained.await(5, TimeUnit.SECONDS));
                    } else {
                        screen.onActivity(a -> {
                            release.countDown();
                            try { assertTrue(drained.await(3, TimeUnit.SECONDS)); }
                            catch (InterruptedException e) { throw new AssertionError(e); }
                            a.finish();
                            assertTrue(a.isFinishing());
                            assertFalse(a.isDestroyed());
                        });
                    }
                    test.waitForIdleSync();
                    test.runOnMainSync(() -> {
                        assertFalse(retry.get().isEnabled());
                        assertEquals(View.INVISIBLE, retry.get().getVisibility());
                    });
                }
            } finally {
                release.countDown();
            }
        }
    }

    @Test public void metadataClearFailureReenablesOnlyAnOpenSettingsScreen() throws Exception {
        checkFailedCacheClear(false, false);
        checkFailedCacheClear(true, false);
        checkFailedCacheClear(false, true);
    }

    private void checkFailedCacheClear(boolean destroyBeforeDelivery, boolean finishBeforeDelivery) throws Exception {
        android.content.Context app = test.getTargetContext();
        File cache = new File(app.getCacheDir(), "cache-clear-" + System.nanoTime());
        assertTrue(cache.mkdir());
        java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch resume = new java.util.concurrent.CountDownLatch(1);
        AtomicReference<Thread> worker = new AtomicReference<>();
        AtomicInteger reads = new AtomicInteger();
        android.content.Context isolated = new android.content.ContextWrapper(app) {
            @Override public File getCacheDir() {
                if (reads.incrementAndGet() == 1) {
                    // Hold overview cleanup before metadata cleanup takes its lock.
                    worker.set(Thread.currentThread());
                    entered.countDown();
                    try {
                        if (!resume.await(10, TimeUnit.SECONDS)) throw new AssertionError("cache worker blocked");
                    } catch (InterruptedException e) { throw new AssertionError(e); }
                    return cache;
                }
                throw new SecurityException("metadata cache unavailable");
            }
        };
        androidx.test.runner.MonitoringInstrumentation runner = (androidx.test.runner.MonitoringInstrumentation) test;
        androidx.test.runner.intercepting.SingleActivityFactory<AtomSpectraSpectrogramSettings> factory =
                new androidx.test.runner.intercepting.SingleActivityFactory<AtomSpectraSpectrogramSettings>(
                        AtomSpectraSpectrogramSettings.class) {
                    @Override protected AtomSpectraSpectrogramSettings create(android.content.Intent intent) {
                        return new AtomSpectraSpectrogramSettings() {
                            @Override public android.content.Context getApplicationContext() {
                                return "Spectrogram-CacheClear".equals(Thread.currentThread().getName())
                                        ? isolated : super.getApplicationContext();
                            }
                        };
                    }
                };
        AtomicReference<View> button = new AtomicReference<>();
        try {
            runner.interceptActivityUsing(factory);
            try (ActivityScenario<AtomSpectraSpectrogramSettings> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogramSettings.class)) {
                screen.onActivity(a -> {
                    button.set(a.findViewById(R.id.spgRemoveCache));
                    assertTrue(button.get().performClick());
                    assertFalse(button.get().isEnabled());
                });
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                if (destroyBeforeDelivery) screen.moveToState(androidx.lifecycle.Lifecycle.State.DESTROYED);
                if (finishBeforeDelivery) {
                    screen.onActivity(a -> {
                        resume.countDown();
                        try { worker.get().join(3000); }
                        catch (InterruptedException e) { throw new AssertionError(e); }
                        assertFalse(worker.get().isAlive());
                        a.finish();
                        assertTrue(a.isFinishing());
                        assertFalse(a.isDestroyed());
                    });
                } else resume.countDown();
                worker.get().join(5000);
                assertFalse(worker.get().isAlive());
                assertEquals(2, reads.get());
                test.waitForIdleSync();
                test.runOnMainSync(() -> {
                    assertEquals(!destroyBeforeDelivery && !finishBeforeDelivery, button.get().isEnabled());
                    if (!finishBeforeDelivery) assertEquals(!destroyBeforeDelivery, button.get().isAttachedToWindow());
                });
            }
        } finally {
            resume.countDown();
            runner.useDefaultInterceptingActivityFactory();
            if (worker.get() != null) worker.get().join(5000);
            assertTrue(cache.delete());
        }
    }

    @Test public void intervalUsesRowsAtEpochStartOrWhenClockBoundsCollapse() throws Exception {
        assertIntervalRows(new long[][]{{10_000_000L, 1_000_000L}, {20_000_000L, 1_000_000L}}, 0, 1);
        assertIntervalRows(new long[][]{{20_000_000L, 0L}}, 0, 0);
        // Only the selected row starts at millisecond zero after truncation.
        assertIntervalRows(new long[][]{{-10_000L, 1_000L}, {10_000_000L, 1_000_900L}}, 1, 1);
    }

    @Test public void intervalUsesRowsWhenArchiveEndIsZeroAfterNegativeTicks() throws Exception {
        // Selected row ends at -1 ms, only the end of the archive is zero.
        assertIntervalRows(new long[][]{{-10_000L, 1_000L}, {0L, 1_000L}}, 0, 0);
    }

    @Test public void intervalUsesRowsWhenOnlySelectedEndRoundsToEpoch() throws Exception {
        assertIntervalRows(new long[][]{{-10_000L, 1_000L}, {1L, 2_000L}, {30_000L, 1_000L}}, 1, 1);
    }

    private void assertIntervalRows(long[][] rows, int first, int last) throws Exception {
        File file = new File(test.getTargetContext().getCacheDir(), "epoch-" + System.nanoTime() + ".aswf");
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean preview = state.previewVisible;
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 8)) {
                for (int i = 0; i < rows.length; i++) {
                    writer.write(aswf8.Spectrum.of(rows[i][0], rows[i][1], 1, i, 255,
                            new long[]{10, 0, 0, 0, 0, 0, 0, 0}, new double[]{0, 1},
                            java.util.Collections.emptyMap()));
                }
                writer.complete();
            }
            SpectrogramArchive archive = new SpectrogramArchive();
            CancellationToken token = new CancellationToken();
            archive.append(new SpectrogramArchive.Part(file, 8, token));
            assertTrue(SpectrogramIntervals.hasOrderedTimes(archive));
            data.replace(archive.window(0, rows.length, token, ignored -> {}), archive, 0);
            state.onNewRecording(archive.id);
            state.previewVisible = false;
            Field current = field(SpectrogramDialogs.class, "current");
            AtomicReference<SpectrogramIntervals> intervals = new AtomicReference<>();
            AtomicReference<Dialog> form = new AtomicReference<>();
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> {
                    a.applyRegion(false, first, last);
                    intervals.set(a.intervals);
                    a.intervals.show(false, false);
                });
                awaitIntervalReads(intervals.get());
                screen.onActivity(a -> {
                    try { form.set((Dialog) current.get(a.dialogs)); }
                    catch (IllegalAccessException e) { throw new AssertionError(e); }
                    View root = form.get().getWindow().getDecorView();
                    assertNotNull(findText(root, a.getString(R.string.water_signal_title)));
                    String bounds = a.getString(R.string.water_date_missing) + " 1–" + rows.length;
                    assertNotNull(bounds, findText(root, bounds));
                    List<EditText> fields = edits(root);
                    assertEquals(2, fields.size());
                    assertEquals(Integer.toString(first + 1), fields.get(0).getText().toString());
                    assertEquals(Integer.toString(last + 1), fields.get(1).getText().toString());
                    for (EditText field : fields) {
                        assertEquals(android.text.InputType.TYPE_CLASS_NUMBER,
                                field.getInputType() & android.text.InputType.TYPE_MASK_CLASS);
                    }
                    fields.get(0).setText("1");
                    assertTrue(findText(root, a.getString(R.string.water_apply)).performClick());
                });
                awaitIntervalReads(intervals.get());
                screen.onActivity(a -> {
                    assertFalse(form.get().isShowing());
                    assertTrue(state.fgSelected);
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertEquals(0, plot.sliceFirst());
                    assertEquals(last, plot.sliceLast());
                });
            }
        } finally {
            state.previewVisible = preview;
            data.clear();
            state.onNewRecording("");
            archiveCleanup(file);
        }
    }

    @Test public void intervalUsesRowNumbersWhenOnlyTheEndTimestampIsUnknown() throws Exception {
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        File timed = writeCoverageRecording("known-start");
        File missing = new File(timed.getParentFile(), "unknown-end-" + System.nanoTime() + ".aswf");
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(missing.getPath(), 8)) {
                writer.write(new long[8], 1000000);
                writer.complete();
            }
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(timed, 8, new CancellationToken()));
            archive.append(new SpectrogramArchive.Part(missing, 8, new CancellationToken()));
            AtomSpectraSpectrogramData page = archive.window(0, 1, new CancellationToken(), ignored -> {});
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                AtomicReference<TextView> result = new AtomicReference<>();
                AtomicReference<SpectrogramIntervals> intervals = new AtomicReference<>();
                AtomicReference<TextView> detached = new AtomicReference<>();
                screen.onActivity(a -> {
                    data.replace(page, archive, 0);
                    SpectrogramUIViewState options = SpectrogramUIViewState.instance;
                    options.onNewRecording(archive.id);
                    options.fitTime = false;
                    options.sbin = 1;
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    AtomSpectraSpectrogramData.Snapshot snapshot = data.takeSnapshot();
                    options.project(snapshot);
                    plot.renderSpectrogram(snapshot, options, false);
                    assertEquals(1699999999000L, plot.sliceTime(0, true));
                    intervals.set(a.intervals);
                    result.set(new TextView(a));
                    a.intervals.label(result.get(), false, 0, 1, false);
                    SpectrogramSheet sheet = new SpectrogramSheet(a, R.string.water_time);
                    sheet.show();
                    ViewGroup row = (ViewGroup) a.intervals.describe(sheet, archive.range(0, 0).ranges,
                            false, null, "closing");
                    detached.set((TextView) row.getChildAt(1));
                    sheet.dismiss();
                });
                awaitIntervalReads(intervals.get());
                screen.onActivity(a -> {
                    assertEquals(a.getString(R.string.spg_slice) + " #1 – #2", result.get().getContentDescription());
                    assertEquals("—", detached.get().getText().toString());
                });
            }
        } finally {
            data.clear();
            archiveCleanup(timed);
            archiveCleanup(missing);
        }
    }

    @Test public void intervalUsesRowsAfterFileReorderingAndIgnoresApplyWhileFinishing() throws Exception {
        File file = new File(test.getTargetContext().getCacheDir(), "changed-clock-" + System.nanoTime() + ".aswf");
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean preview = state.previewVisible;
        try {
            writeClockRows(file, 2, 4, 7, 9);
            SpectrogramArchive archive = new SpectrogramArchive();
            CancellationToken token = new CancellationToken();
            archive.append(new SpectrogramArchive.Part(file, 8, token));
            assertTrue(SpectrogramIntervals.hasOrderedTimes(archive));
            data.replace(archive.window(0, 4, token, ignored -> {}), archive, 0);
            state.onNewRecording(archive.id);
            state.previewVisible = false;
            Field current = field(SpectrogramDialogs.class, "current");
            AtomicReference<SpectrogramIntervals> intervals = new AtomicReference<>();
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> {
                    a.applyRegion(false, 1, 2);
                    intervals.set(a.intervals);
                });
                // Keep the original bounds in the snapshot. Only the two inner timestamps now run backwards.
                assertTrue(file.delete());
                writeClockRows(file, 2, 7, 4, 9);
                screen.onActivity(a -> a.intervals.show(false, false));
                awaitIntervalReads(intervals.get());
                screen.onActivity(a -> {
                    Dialog dialog;
                    try { dialog = (Dialog) current.get(a.dialogs); }
                    catch (IllegalAccessException e) { throw new AssertionError(e); }
                    assertNotNull(dialog);
                    View root = dialog.getWindow().getDecorView();
                    assertNotNull(findText(root, a.getString(R.string.water_date_missing) + " 1–4"));
                    List<EditText> fields = edits(root);
                    assertEquals(2, fields.size());
                    assertEquals("2", fields.get(0).getText().toString());
                    assertEquals("3", fields.get(1).getText().toString());
                    fields.get(0).setText("1");
                    a.finish();
                    assertTrue(a.isFinishing());
                    assertFalse(a.isDestroyed());
                    assertTrue(findText(root, a.getString(R.string.water_apply)).performClick());
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertEquals(1, plot.sliceFirst());
                    assertEquals(2, plot.sliceLast());
                });
            }
        } finally {
            data.clear();
            state.onNewRecording("");
            state.previewVisible = preview;
            archiveCleanup(file);
        }
    }

    private void writeClockRows(File file, int... endSeconds) throws IOException {
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 8)) {
            for (int i = 0; i < endSeconds.length; i++) {
                writer.write(aswf8.Spectrum.of(endSeconds[i] * 10_000_000L, 1_000_000L, 1, i, 255,
                        new long[]{10, 0, 0, 0, 0, 0, 0, 0}, new double[]{0, 1},
                        java.util.Collections.emptyMap()));
            }
            writer.complete();
        }
    }

    @Test public void intervalRejectsEarlierTimeAndDetectsReplacedRowsBeforeApply() throws Exception {
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        File recording = writeCoverageRecording("time-validation");
        try {
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(recording, 8, new CancellationToken()));
            data.replace(archive.window(0, 1, new CancellationToken(), ignored -> {}), archive, 0);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                AtomicReference<SpectrogramIntervals> intervals = new AtomicReference<>();
                AtomicReference<Dialog> form = new AtomicReference<>();
                AtomicReference<EditText> start = new AtomicReference<>();
                AtomicReference<TextView> apply = new AtomicReference<>();
                Field current = field(SpectrogramDialogs.class, "current");
                screen.onActivity(a -> {
                    intervals.set(a.intervals);
                    a.intervals.show(false, true);
                    a.intervals.show(false, false);
                });
                awaitIntervalReads(intervals.get());
                screen.onActivity(a -> {
                    try {
                        form.set((Dialog) current.get(a.dialogs));
                    } catch (IllegalAccessException error) { throw new AssertionError(error); }
                    View root = form.get().getWindow().getDecorView();
                    assertNotNull(findText(root, a.getString(R.string.water_signal_title)));
                    assertNull(findText(root, a.getString(R.string.water_background_title)));
                    List<View> inputs = new ArrayList<>();
                    collect(root, EditText.class, inputs);
                    assertEquals(2, inputs.size());
                    start.set((EditText) inputs.get(0));
                    assertEquals(SpectrogramTime.clock(1699999999000L), start.get().getText().toString());
                    apply.set(findText(root, a.getString(R.string.water_apply)));
                    start.get().setText(SpectrogramTime.clock(1699999998000L));
                    assertTrue(apply.get().performClick());
                    assertNotNull(start.get().getError());
                    assertTrue(form.get().isShowing());
                    assertFalse(SpectrogramUIViewState.instance.fgSelected);
                });
                // Keep the original bounds in the form while the file is replaced at the same path.
                assertTrue(recording.delete());
                try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(recording.getPath(), 8)) {
                    writer.write(aswf8.Spectrum.of(16999999000000000L, 1000000, 1, 0, 255, new long[8],
                            new double[]{0, 1}, java.util.Collections.emptyMap()));
                    writer.complete();
                }
                screen.onActivity(a -> {
                    start.get().setText(SpectrogramTime.clock(1699999999500L));
                    assertTrue(apply.get().performClick());
                    assertNull(start.get().getError());
                });
                awaitIntervalReads(intervals.get());
                screen.onActivity(a -> {
                    assertTrue(form.get().isShowing());
                    assertNotNull(findText(form.get().getWindow().getDecorView(),
                            a.getString(R.string.water_interval_error)));
                    assertFalse(SpectrogramUIViewState.instance.fgSelected);
                    form.get().dismiss();
                });
            }
        } finally {
            data.clear();
            archiveCleanup(recording);
        }
    }

    @Test public void intervalRestoresMidnightDraftAfterDatePickerDismissalAndTimezoneCollapse() throws Exception {
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        java.util.TimeZone zone = java.util.TimeZone.getDefault();
        File recording = new File(test.getTargetContext().getCacheDir(), "midnight-" + System.nanoTime() + ".aswf");
        try {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"));
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(recording.getPath(), 8)) {
                long[] counts = new long[]{10, 0, 0, 0, 0, 0, 0, 0};
                writer.write(aswf8.Spectrum.of(17040672000000000L, 600_000_000L, 1, 0, 255, counts, new double[]{0, 1}, java.util.Collections.emptyMap()));
                writer.write(aswf8.Spectrum.of(17040678000000000L, 600_000_000L, 1, 1, 255, counts, new double[]{0, 1}, java.util.Collections.emptyMap()));
                writer.complete();
            }
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(recording, 8, new CancellationToken()));
            data.replace(archive.window(0, 2, new CancellationToken(), ignored -> {}), archive, 0);
            AtomicReference<SpectrogramIntervals> intervals = new AtomicReference<>();
            Field picker = field(SpectrogramIntervals.class, "picker"), current = field(SpectrogramDialogs.class, "current");
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> {
                    a.applyRegion(false, 0, 1);
                    intervals.set(a.intervals);
                    a.intervals.show(false, false);
                });
                awaitIntervalReads(intervals.get());
                screen.onActivity(a -> {
                    try {
                        Dialog dialog = (Dialog) current.get(a.dialogs);
                        View root = dialog.getWindow().getDecorView();
                        List<View> inputs = new ArrayList<>(); collect(root, EditText.class, inputs);
                        assertEquals(2, inputs.size());
                        EditText start = (EditText) inputs.get(0), end = (EditText) inputs.get(1);
                        assertEquals("23:50", start.getText().toString());
                        assertEquals("00:10", end.getText().toString());
                        TextView date = findClickableText(root, "31.12.2023  ▾");
                        assertNotNull(date); assertTrue(date.performClick());
                        Dialog chosen = (Dialog) picker.get(a.intervals);
                        assertTrue(chosen instanceof android.app.DatePickerDialog && chosen.isShowing());
                        chosen.dismiss();
                        a.intervals.savePicker();
                        Object editing = field(SpectrogramIntervals.class, "editing").get(a.intervals);
                        assertNull(field(editing.getClass(), "pickerState").get(editing));
                        assertTrue(date.performClick());
                        assertTrue(((Dialog) picker.get(a.intervals)).isShowing());
                        start.setText("23:52");
                        end.setText("00:08");
                    } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
                });
                java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("GMT+2"));
                screen.recreate();
                test.waitForIdleSync();
                screen.onActivity(a -> {
                    try {
                        Dialog dialog = (Dialog) current.get(a.dialogs);
                        assertNotNull(dialog);
                        View root = dialog.getWindow().getDecorView();
                        List<View> inputs = new ArrayList<>(); collect(root, EditText.class, inputs);
                        assertEquals(2, inputs.size());
                        assertEquals("23:52", ((EditText) inputs.get(0)).getText().toString());
                        assertEquals("00:08", ((EditText) inputs.get(1)).getText().toString());
                        assertNull(picker.get(a.intervals));
                        assertNull(findClickableText(root, "01.01.2024  ▾"));
                        ((EditText) inputs.get(0)).setText("01:50");
                        ((EditText) inputs.get(1)).setText("02:10");
                        assertTrue(findText(root, a.getString(R.string.water_apply)).performClick());
                        intervals.set(a.intervals);
                    } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
                });
                awaitIntervalReads(intervals.get());
                screen.onActivity(a -> {
                    assertTrue(SpectrogramUIViewState.instance.fgSelected);
                    try { assertNull(current.get(a.dialogs)); }
                    catch (IllegalAccessException e) { throw new AssertionError(e); }
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertEquals(0, plot.sliceFirst());
                    assertEquals(1, plot.sliceLast());
                });
            }
        } finally {
            java.util.TimeZone.setDefault(zone);
            data.clear();
            archiveCleanup(recording);
        }
    }

    @Test public void delayedIntervalCaptionsNeverChangeAfterHostDestruction() throws Exception {
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        File first = writeCoverageRecording("caption-first");
        File last = writeCoverageRecording("caption-last");
        CountDownLatch gate = new CountDownLatch(1), done = new CountDownLatch(1);
        AtomicReference<TextView> caption = new AtomicReference<>(), detail = new AtomicReference<>();
        AtomicReference<String> initial = new AtomicReference<>();
        androidx.test.runner.MonitoringInstrumentation runner = (androidx.test.runner.MonitoringInstrumentation) test;
        try {
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(first, 8, new CancellationToken()));
            archive.append(new SpectrogramArchive.Part(last, 8, new CancellationToken()));
            AtomSpectraSpectrogramData partial = archive.window(0, 1, new CancellationToken(), ignored -> {});
            runner.interceptActivityUsing(new androidx.test.runner.intercepting.SingleActivityFactory<AtomSpectraSpectrogram>(
                    AtomSpectraSpectrogram.class) {
                @Override protected AtomSpectraSpectrogram create(android.content.Intent intent) {
                    return new AtomSpectraSpectrogram() {
                        @Override protected void onDestroy() {
                            // Queue both UI deliveries in the same turn that closes their original host.
                            gate.countDown();
                            try { assertTrue(done.await(3, TimeUnit.SECONDS)); }
                            catch (InterruptedException e) { throw new AssertionError(e); }
                            finally { super.onDestroy(); }
                        }
                    };
                }
            });
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> {
                    data.replace(partial, archive, 0);
                    state.onNewRecording(archive.id);
                    state.fitTime = false;
                    state.sbin = 1;
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    AtomSpectraSpectrogramData.Snapshot snapshot = data.takeSnapshot();
                    state.project(snapshot);
                    plot.renderSpectrogram(snapshot, state, false);
                    assertEquals(0, plot.sliceTime(1, false));
                    java.util.concurrent.ExecutorService worker;
                    try { worker = (java.util.concurrent.ExecutorService)
                            field(SpectrogramIntervals.class, "worker").get(a.intervals); }
                    catch (ReflectiveOperationException e) { throw new AssertionError(e); }
                    worker.execute(() -> {
                        try { assertTrue(gate.await(10, TimeUnit.SECONDS)); }
                        catch (InterruptedException e) { throw new AssertionError(e); }
                    });
                    caption.set(new TextView(a));
                    a.intervals.label(caption.get(), false, 0, 1, false);
                    initial.set(a.getString(R.string.spg_slice) + " —");
                    assertEquals(initial.get(), caption.get().getContentDescription());
                    SpectrogramSheet sheet = new SpectrogramSheet(a, R.string.water_time);
                    sheet.show();
                    ViewGroup row = (ViewGroup) a.intervals.describe(sheet, archive.range(0, 0).ranges,
                            false, null, "closing");
                    detail.set((TextView) row.getChildAt(1));
                    sheet.dismiss();
                    worker.execute(done::countDown);
                });
                screen.moveToState(androidx.lifecycle.Lifecycle.State.DESTROYED);
                test.waitForIdleSync();
                test.runOnMainSync(() -> {
                    assertEquals(0, done.getCount());
                    assertEquals(initial.get(), caption.get().getContentDescription());
                    assertEquals("—", detail.get().getText().toString());
                });
            }
        } finally {
            gate.countDown();
            runner.useDefaultInterceptingActivityFactory();
            data.clear();
            state.onNewRecording("");
            archiveCleanup(first);
            archiveCleanup(last);
        }
    }

    @Test public void intervalCaptionsSpanLoadedAndExternalRowsAndStopAfterClose() throws Exception {
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        File loaded = writeCoverageRecording("interval-start");
        File outside = writeCoverageRecording("interval-end");
        try {
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(loaded, 8, new CancellationToken()));
            archive.append(new SpectrogramArchive.Part(outside, 8, new CancellationToken()));
            AtomSpectraSpectrogramData partial = archive.window(0, 1, new CancellationToken(), ignored -> {});
            data.clear();
            AtomicReference<TextView> target = new AtomicReference<>();
            AtomicReference<String> expected = new AtomicReference<>();
            CountDownLatch updated = new CountDownLatch(1);
            try (ActivityScenario<AtomSpectraSpectrogram> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(activity -> {
                    data.replace(partial, archive, 0);
                    state.onNewRecording(archive.id);
                    state.fitTime = false;
                    state.sbin = 1;
                    AtomSpectraSpectrogramView plot = activity.findViewById(R.id.viewSpectrogram);
                    AtomSpectraSpectrogramData.Snapshot snapshot = data.takeSnapshot();
                    state.project(snapshot);
                    plot.renderSpectrogram(snapshot, state, false);
                    assertEquals(1699999999000L, plot.sliceTime(0, true));
                    assertEquals(0, plot.sliceTime(1, false));
                    TextView label = new TextView(activity);
                    target.set(label);
                    String title = activity.getString(R.string.spg_slice) + " ";
                    activity.intervals.label(label, false, 1, 0, false);
                    assertEquals(title + activity.getString(R.string.water_empty), label.getContentDescription());
                    activity.intervals.label(label, false, 0, 1, false);
                    assertEquals(title + "—", label.getContentDescription());
                    java.text.DateFormat fmt = new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault());
                    expected.set(title + fmt.format(new java.util.Date(1699999999000L))
                            + " – " + fmt.format(new java.util.Date(1700000000000L)));
                    label.addTextChangedListener(captionUpdate(updated));
                });
                assertTrue("Missing off-page end", updated.await(5, TimeUnit.SECONDS));
                screen.onActivity(activity -> {
                    assertEquals(expected.get(), target.get().getContentDescription());
                    activity.intervals.close();
                    activity.intervals.show(false, false);
                    TextView late = new TextView(activity);
                    activity.intervals.label(late, true, 0, 1, false);
                    assertEquals(activity.getString(R.string.event_bg) + " —", late.getContentDescription());
                    assertNull(activity.dialogs.retain(null));
                });
            }
        } finally {
            data.clear();
            state.onNewRecording("");
            archiveCleanup(loaded);
            archiveCleanup(outside);
        }
    }

    @Test public void labelOffWindowReadFailureLeavesFallback() throws Exception {
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        File loaded = writeCoverageRecording("label-loaded");
        File missing = writeCoverageRecording("label-missing");
        File markerFile = writeCoverageRecording("label-marker");
        try {
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(loaded, 8, new CancellationToken()));
            archive.append(new SpectrogramArchive.Part(missing, 8, new CancellationToken()));
            archive.append(new SpectrogramArchive.Part(markerFile, 8, new CancellationToken()));
            AtomSpectraSpectrogramData partial = archive.window(0, 1, new CancellationToken(), ignored -> {});
            data.clear();
            AtomicReference<TextView> target = new AtomicReference<>();
            CountDownLatch markerUpdated = new CountDownLatch(1);
            try (ActivityScenario<AtomSpectraSpectrogram> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(activity -> {
                    data.replace(partial, archive, 0);
                    state.onNewRecording(archive.id);
                    state.fitTime = false;
                    state.sbin = 1;
                    AtomSpectraSpectrogramView plot = activity.findViewById(R.id.viewSpectrogram);
                    AtomSpectraSpectrogramData.Snapshot snapshot = data.takeSnapshot();
                    state.project(snapshot);
                    plot.renderSpectrogram(snapshot, state, false);
                    assertEquals(1, plot.getSnapshot().rowCount());
                    assertTrue("Missing source was not removed", missing.delete());
                    TextView label = new TextView(activity);
                    TextView marker = new TextView(activity);
                    target.set(label);
                    activity.intervals.label(label, false, 1, 1, false);
                    activity.intervals.label(marker, false, 2, 2, false);
                    // Skip the immediate placeholder. Only a queued result can release the latch.
                    marker.addTextChangedListener(captionUpdate(markerUpdated));
                });
                assertTrue("Marker read did not finish", markerUpdated.await(5, TimeUnit.SECONDS));
                test.runOnMainSync(() -> assertEquals(
                        target.get().getContext().getString(R.string.spg_slice) + " —",
                        target.get().getContentDescription()));
            }
        } finally {
            data.clear();
            state.onNewRecording("");
            archiveCleanup(loaded);
            if (missing.exists()) archiveCleanup(missing);
            archiveCleanup(markerFile);
        }
    }

    @Test public void labelStaleOffWindowCallbackDoesNotReplaceNewCaption() throws Exception {
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        File loaded = writeCoverageRecording("label-current");
        File outside = writeCoverageRecording("label-outside");
        try {
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(loaded, 8, new CancellationToken()));
            archive.append(new SpectrogramArchive.Part(outside, 8, new CancellationToken()));
            AtomSpectraSpectrogramData partial = archive.window(0, 1, new CancellationToken(), ignored -> {});
            data.clear();
            AtomicReference<TextView> target = new AtomicReference<>();
            AtomicReference<String> expected = new AtomicReference<>();
            CountDownLatch markerUpdated = new CountDownLatch(1);
            try (ActivityScenario<AtomSpectraSpectrogram> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(activity -> {
                    data.replace(partial, archive, 0);
                    state.onNewRecording(archive.id);
                    state.fitTime = false;
                    state.sbin = 1;
                    AtomSpectraSpectrogramView plot = activity.findViewById(R.id.viewSpectrogram);
                    AtomSpectraSpectrogramData.Snapshot snapshot = data.takeSnapshot();
                    state.project(snapshot);
                    plot.renderSpectrogram(snapshot, state, false);
                    assertEquals(1, plot.getSnapshot().rowCount());
                    TextView label = new TextView(activity);
                    TextView marker = new TextView(activity);
                    target.set(label);
                    activity.intervals.label(label, false, 1, 1, false);
                    assertEquals(activity.getString(R.string.spg_slice) + " —",
                            label.getContentDescription());
                    activity.intervals.label(label, true, 0, 0, true);
                    expected.set(label.getContentDescription().toString());
                    assertEquals(activity.getString(R.string.event_bg) + " "
                            + activity.getString(android.R.string.cancel), expected.get());
                    activity.intervals.label(marker, false, 1, 1, false);
                    marker.addTextChangedListener(captionUpdate(markerUpdated));
                });
                assertTrue("Marker read did not finish", markerUpdated.await(5, TimeUnit.SECONDS));
                test.runOnMainSync(() -> assertEquals(expected.get(), target.get().getContentDescription()));
            }
        } finally {
            data.clear();
            state.onNewRecording("");
            archiveCleanup(loaded);
            archiveCleanup(outside);
        }
    }

    private static SpectrogramColors colorController(AtomSpectraSpectrogram activity)
            throws ReflectiveOperationException {
        return (SpectrogramColors) field(AtomSpectraSpectrogram.class, "colors").get(activity);
    }

    private static Object colorEditor(SpectrogramColors colors) throws ReflectiveOperationException {
        Object editor = field(SpectrogramColors.class, "editor").get(colors);
        assertNotNull("Missing color editor", editor);
        return editor;
    }

    private static View colorRangeBar(Object editor) throws ReflectiveOperationException {
        View bar = (View) field(editor.getClass(), "bar").get(editor);
        assertNotNull("Missing color range bar", bar);
        return bar;
    }

    private static void layOutColorRangeBar(View bar) {
        if (bar.getWidth() > 0) return;
        int width = Math.max(1, bar.getResources().getDisplayMetrics().widthPixels - 64);
        bar.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        bar.layout(0, 0, bar.getMeasuredWidth(), bar.getMeasuredHeight());
        assertTrue("Color range bar was not laid out", bar.getWidth() > 0);
    }

    private static double colorRangeMaximum(AtomSpectraSpectrogramView plot) {
        double visible = plot.visibleMaximum();
        double maximum = visible > 0 && !Double.isNaN(visible) && !Double.isInfinite(visible)
                ? visible : plot.colorHigh();
        assertTrue("Missing color range maximum",
                maximum > 0 && !Double.isNaN(maximum) && !Double.isInfinite(maximum));
        return maximum;
    }

    private static void prepareColorRange(SpectrogramUIViewState state, AtomSpectraSpectrogramView plot,
                                          boolean auto, double maximum) {
        state.autoRange = auto;
        state.colorCeiling = maximum;
        state.colorBarMinFraction = 0.25f;
        state.colorBarMaxFraction = 1f;
        state.colorFirst = state.colorLast = -1;
        plot.refreshColors();
        assertEquals(maximum * 0.25, plot.colorLow(), maximum * 1e-6);
        assertEquals(maximum, plot.colorHigh(), maximum * 1e-6);
    }

    private static float colorBarX(View bar, double value) throws ReflectiveOperationException {
        return (Float) call(bar, "x", new Class<?>[]{double.class}, value);
    }

    private static double colorBarValue(View bar, float x) throws ReflectiveOperationException {
        float left = (Float) call(bar, "left", new Class<?>[0]);
        float right = (Float) call(bar, "right", new Class<?>[0]);
        double max = field(bar.getClass(), "max").getDouble(bar);
        float at = Math.max(0f, Math.min(1f, (x - left) / (right - left)));
        return Math.max(max / 1000, Math.round(at * 1000) * max / 1000);
    }

    private static android.view.MotionEvent singleTouch(int action, float x) {
        long now = android.os.SystemClock.uptimeMillis();
        return android.view.MotionEvent.obtain(now, now, action, x, 1f, 0);
    }

    private static android.view.MotionEvent multiTouch(int action, int actionIndex, float... xs) {
        long now = android.os.SystemClock.uptimeMillis();
        android.view.MotionEvent.PointerProperties[] properties =
                new android.view.MotionEvent.PointerProperties[xs.length];
        android.view.MotionEvent.PointerCoords[] coords =
                new android.view.MotionEvent.PointerCoords[xs.length];
        for (int i = 0; i < xs.length; i++) {
            properties[i] = new android.view.MotionEvent.PointerProperties();
            properties[i].id = i;
            properties[i].toolType = android.view.MotionEvent.TOOL_TYPE_FINGER;
            coords[i] = new android.view.MotionEvent.PointerCoords();
            coords[i].x = xs[i];
            coords[i].y = 1f;
            coords[i].pressure = 1f;
            coords[i].size = 1f;
        }
        int masked = action;
        if (action == android.view.MotionEvent.ACTION_POINTER_DOWN
                || action == android.view.MotionEvent.ACTION_POINTER_UP) {
            masked |= actionIndex << android.view.MotionEvent.ACTION_POINTER_INDEX_SHIFT;
        }
        return android.view.MotionEvent.obtain(now, now, masked, xs.length, properties, coords,
                0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
    }

    private static boolean sendTouch(View bar, android.view.MotionEvent event) {
        try {
            return bar.onTouchEvent(event);
        } finally {
            event.recycle();
        }
    }

    @Test public void colorRangeBarCancelRestoresAndReleaseCommits() throws Exception {
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        File file = writeCoverageRecording("colors-range-commit");
        SpectrogramUIViewState.ColorSettings saved = state.new ColorSettings();
        try {
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(file, 8, new CancellationToken()));
            data.replace(archive.window(0, 1, new CancellationToken(), ignored -> {}), archive, 0);
            double[] range = new double[1];
            try (ActivityScenario<AtomSpectraSpectrogram> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                test.waitForIdleSync();
                screen.onActivity(activity -> {
                    try {
                        AtomSpectraSpectrogramView plot = activity.findViewById(R.id.viewSpectrogram);
                        range[0] = colorRangeMaximum(plot);
                        prepareColorRange(state, plot, true, range[0]);
                        colorController(activity).colorOptions();
                    } catch (ReflectiveOperationException e) {
                        throw new AssertionError(e);
                    }
                });
                test.waitForIdleSync();
                screen.onActivity(activity -> {
                    SpectrogramColors colors = null;
                    try {
                        colors = colorController(activity);
                        Object editor = colorEditor(colors);
                        View bar = colorRangeBar(editor);
                        layOutColorRangeBar(bar);
                        AtomSpectraSpectrogramView plot = activity.findViewById(R.id.viewSpectrogram);
                        EditText low = (EditText) field(editor.getClass(), "low").get(editor);
                        EditText high = (EditText) field(editor.getClass(), "high").get(editor);
                        CheckBox auto = (CheckBox) field(editor.getClass(), "auto").get(editor);
                        CheckBox visible = (CheckBox) field(editor.getClass(), "visible").get(editor);
                        AtomicInteger clicks = new AtomicInteger();
                        bar.setOnClickListener(v -> clicks.incrementAndGet());
                        double maximum = range[0];
                        assertTrue(auto.isChecked());
                        assertTrue(visible.isEnabled());
                        assertEquals(SpectrogramColors.number(maximum * 0.25), low.getText().toString());
                        assertEquals(SpectrogramColors.number(maximum), high.getText().toString());

                        float lowX = colorBarX(bar, maximum * 0.25);
                        float highX = colorBarX(bar, maximum);
                        float halfX = colorBarX(bar, maximum * 0.5);
                        float upperX = colorBarX(bar, maximum * 0.875);
                        float finalX = colorBarX(bar, maximum * 0.625);

                        // ACTION_CANCEL rolls back the whole drag, including the automatic flag.
                        assertTrue(sendTouch(bar, singleTouch(android.view.MotionEvent.ACTION_DOWN, highX)));
                        assertFalse(state.autoRange);
                        assertTrue(sendTouch(bar, singleTouch(android.view.MotionEvent.ACTION_MOVE, halfX)));
                        double draggedLow = plot.colorLow();
                        double draggedHigh = plot.colorHigh();
                        assertTrue("Upper limit must move", draggedHigh < maximum * 0.95);
                        assertTrue("Upper limit must stay above lower", draggedHigh > draggedLow * 1.5);
                        assertFalse(auto.isChecked());
                        assertTrue(sendTouch(bar, singleTouch(android.view.MotionEvent.ACTION_CANCEL, halfX)));
                        assertEquals(0, clicks.get());
                        assertTrue(state.autoRange);
                        assertEquals(maximum * 0.25, plot.colorLow(), maximum * 1e-6);
                        assertEquals(maximum, plot.colorHigh(), maximum * 1e-6);
                        assertEquals(SpectrogramColors.number(maximum * 0.25), low.getText().toString());
                        assertEquals(SpectrogramColors.number(maximum), high.getText().toString());
                        assertTrue(auto.isChecked());
                        assertTrue(visible.isEnabled());
                        assertNull(field(bar.getClass(), "start").get(bar));

                        // Releasing on the last moved coordinate commits the lower handle.
                        assertTrue(sendTouch(bar, singleTouch(android.view.MotionEvent.ACTION_DOWN, lowX)));
                        assertTrue(sendTouch(bar, singleTouch(android.view.MotionEvent.ACTION_MOVE, halfX)));
                        double committedLow = plot.colorLow();
                        double committedHigh = plot.colorHigh();
                        assertTrue(committedLow > maximum * 0.4 && committedLow < maximum * 0.6);
                        assertEquals(maximum, committedHigh, maximum * 1e-6);
                        assertFalse(state.autoRange);
                        assertTrue(sendTouch(bar, singleTouch(android.view.MotionEvent.ACTION_UP, halfX)));
                        assertEquals(1, clicks.get());
                        assertEquals(committedLow, plot.colorLow(), 0.0);
                        assertEquals(committedHigh, plot.colorHigh(), 0.0);
                        assertEquals(SpectrogramColors.number(committedLow), low.getText().toString());
                        assertEquals(SpectrogramColors.number(committedHigh), high.getText().toString());
                        assertFalse(state.autoRange);
                        assertNull(field(bar.getClass(), "start").get(bar));

                        // Releasing at a different coordinate applies that coordinate as final value.
                        assertTrue(sendTouch(bar, singleTouch(android.view.MotionEvent.ACTION_DOWN, highX)));
                        assertTrue(sendTouch(bar, singleTouch(android.view.MotionEvent.ACTION_MOVE, upperX)));
                        double movedHigh = plot.colorHigh();
                        assertTrue(movedHigh > committedLow && movedHigh < maximum);
                        assertTrue(sendTouch(bar, singleTouch(android.view.MotionEvent.ACTION_UP, finalX)));
                        assertEquals(2, clicks.get());
                        double finalHigh = plot.colorHigh();
                        assertTrue("Release coordinate must set final upper limit",
                                finalHigh > committedLow && finalHigh < movedHigh);
                        assertEquals(colorBarValue(bar, finalX), finalHigh, maximum * 1e-9);
                        assertEquals(SpectrogramColors.number(finalHigh), high.getText().toString());
                        assertEquals(SpectrogramColors.number(committedLow), low.getText().toString());
                        // The stored lower fraction is a float relative to the changed upper limit.
                        assertEquals(committedLow, plot.colorLow(), maximum * Math.ulp(1f));
                        assertFalse(state.autoRange);
                        assertNull(field(bar.getClass(), "start").get(bar));
                    } catch (ReflectiveOperationException e) {
                        throw new AssertionError(e);
                    } finally {
                        if (colors != null) colors.close();
                    }
                });
                test.waitForIdleSync();
            }
        } finally {
            saved.restore();
            data.clear();
            state.onNewRecording("");
            archiveCleanup(file);
        }
    }

    @Test public void colorRangeBarDisabledRejectsAndRollsBackActiveDrag() throws Exception {
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        File file = writeCoverageRecording("colors-range-disabled");
        SpectrogramUIViewState.ColorSettings saved = state.new ColorSettings();
        try {
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(file, 8, new CancellationToken()));
            data.replace(archive.window(0, 1, new CancellationToken(), ignored -> {}), archive, 0);
            double[] range = new double[1];
            try (ActivityScenario<AtomSpectraSpectrogram> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                test.waitForIdleSync();
                screen.onActivity(activity -> {
                    try {
                        AtomSpectraSpectrogramView plot = activity.findViewById(R.id.viewSpectrogram);
                        range[0] = colorRangeMaximum(plot);
                        prepareColorRange(state, plot, true, range[0]);
                        colorController(activity).colorOptions();
                    } catch (ReflectiveOperationException e) {
                        throw new AssertionError(e);
                    }
                });
                test.waitForIdleSync();
                screen.onActivity(activity -> {
                    SpectrogramColors colors = null;
                    try {
                        colors = colorController(activity);
                        Object editor = colorEditor(colors);
                        View bar = colorRangeBar(editor);
                        layOutColorRangeBar(bar);
                        AtomSpectraSpectrogramView plot = activity.findViewById(R.id.viewSpectrogram);
                        EditText low = (EditText) field(editor.getClass(), "low").get(editor);
                        EditText high = (EditText) field(editor.getClass(), "high").get(editor);
                        CheckBox auto = (CheckBox) field(editor.getClass(), "auto").get(editor);
                        CheckBox visible = (CheckBox) field(editor.getClass(), "visible").get(editor);
                        double maximum = range[0];
                        float highX = colorBarX(bar, maximum);
                        float halfX = colorBarX(bar, maximum * 0.5);
                        float upperX = colorBarX(bar, maximum * 0.875);
                        AtomicInteger clicks = new AtomicInteger();
                        bar.setOnClickListener(v -> clicks.incrementAndGet());

                        // A disabled bar rejects the initial touch without touching the values.
                        bar.setEnabled(false);
                        assertFalse(sendTouch(bar, singleTouch(android.view.MotionEvent.ACTION_DOWN, highX)));
                        assertEquals(0, clicks.get());
                        assertTrue(state.autoRange);
                        assertEquals(maximum * 0.25, plot.colorLow(), maximum * 1e-6);
                        assertEquals(maximum, plot.colorHigh(), maximum * 1e-6);
                        assertEquals(SpectrogramColors.number(maximum * 0.25), low.getText().toString());
                        assertEquals(SpectrogramColors.number(maximum), high.getText().toString());
                        assertTrue(auto.isChecked());
                        assertTrue(visible.isEnabled());
                        assertNull(field(bar.getClass(), "start").get(bar));

                        // Disabling during an active drag cancels it and restores the start snapshot.
                        bar.setEnabled(true);
                        assertTrue(sendTouch(bar, singleTouch(android.view.MotionEvent.ACTION_DOWN, highX)));
                        assertTrue(sendTouch(bar, singleTouch(android.view.MotionEvent.ACTION_MOVE, halfX)));
                        assertFalse(state.autoRange);
                        double draggedLow = plot.colorLow();
                        double draggedHigh = plot.colorHigh();
                        assertTrue(draggedHigh < maximum * 0.95 && draggedHigh > draggedLow * 1.5);
                        assertFalse(auto.isChecked());
                        bar.setEnabled(false);
                        assertTrue(sendTouch(bar, singleTouch(android.view.MotionEvent.ACTION_MOVE, upperX)));
                        assertFalse(bar.isEnabled());
                        assertEquals(0, clicks.get());
                        assertNull(field(bar.getClass(), "start").get(bar));
                        assertTrue(state.autoRange);
                        assertEquals(maximum * 0.25, plot.colorLow(), maximum * 1e-6);
                        assertEquals(maximum, plot.colorHigh(), maximum * 1e-6);
                        assertEquals(SpectrogramColors.number(maximum * 0.25), low.getText().toString());
                        assertEquals(SpectrogramColors.number(maximum), high.getText().toString());
                        assertTrue(auto.isChecked());
                        assertTrue(visible.isEnabled());
                        bar.setEnabled(true);
                    } catch (ReflectiveOperationException e) {
                        throw new AssertionError(e);
                    } finally {
                        if (colors != null) colors.close();
                    }
                });
                test.waitForIdleSync();
            }
        } finally {
            saved.restore();
            data.clear();
            state.onNewRecording("");
            archiveCleanup(file);
        }
    }

    @Test public void colorRangeBarMultiPointerCancelsActiveDrag() throws Exception {
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        File file = writeCoverageRecording("colors-range-multipointer");
        SpectrogramUIViewState.ColorSettings saved = state.new ColorSettings();
        try {
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(file, 8, new CancellationToken()));
            data.replace(archive.window(0, 1, new CancellationToken(), ignored -> {}), archive, 0);
            double[] range = new double[1];
            try (ActivityScenario<AtomSpectraSpectrogram> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                test.waitForIdleSync();
                screen.onActivity(activity -> {
                    try {
                        AtomSpectraSpectrogramView plot = activity.findViewById(R.id.viewSpectrogram);
                        range[0] = colorRangeMaximum(plot);
                        prepareColorRange(state, plot, true, range[0]);
                        colorController(activity).colorOptions();
                    } catch (ReflectiveOperationException e) {
                        throw new AssertionError(e);
                    }
                });
                test.waitForIdleSync();
                screen.onActivity(activity -> {
                    SpectrogramColors colors = null;
                    try {
                        colors = colorController(activity);
                        Object editor = colorEditor(colors);
                        View bar = colorRangeBar(editor);
                        layOutColorRangeBar(bar);
                        AtomSpectraSpectrogramView plot = activity.findViewById(R.id.viewSpectrogram);
                        EditText low = (EditText) field(editor.getClass(), "low").get(editor);
                        EditText high = (EditText) field(editor.getClass(), "high").get(editor);
                        CheckBox auto = (CheckBox) field(editor.getClass(), "auto").get(editor);
                        CheckBox visible = (CheckBox) field(editor.getClass(), "visible").get(editor);
                        double maximum = range[0];
                        float highX = colorBarX(bar, maximum);
                        float halfX = colorBarX(bar, maximum * 0.5);
                        float upperX = colorBarX(bar, maximum * 0.875);
                        float finalX = colorBarX(bar, maximum * 0.625);
                        AtomicInteger clicks = new AtomicInteger();
                        bar.setOnClickListener(v -> clicks.incrementAndGet());

                        assertTrue(sendTouch(bar, singleTouch(android.view.MotionEvent.ACTION_DOWN, highX)));
                        assertTrue(sendTouch(bar, singleTouch(android.view.MotionEvent.ACTION_MOVE, halfX)));
                        assertFalse(state.autoRange);
                        double draggedLow = plot.colorLow();
                        double draggedHigh = plot.colorHigh();
                        assertTrue(draggedHigh < maximum * 0.95 && draggedHigh > draggedLow * 1.5);
                        assertFalse(auto.isChecked());

                        // A second pointer cancels the active drag and restores its start snapshot.
                        assertTrue(sendTouch(bar, multiTouch(android.view.MotionEvent.ACTION_POINTER_DOWN, 1,
                                halfX, upperX)));
                        assertNull(field(bar.getClass(), "start").get(bar));
                        assertEquals(0, clicks.get());
                        assertTrue(state.autoRange);
                        assertEquals(maximum * 0.25, plot.colorLow(), maximum * 1e-6);
                        assertEquals(maximum, plot.colorHigh(), maximum * 1e-6);
                        assertEquals(SpectrogramColors.number(maximum * 0.25), low.getText().toString());
                        assertEquals(SpectrogramColors.number(maximum), high.getText().toString());
                        assertTrue(auto.isChecked());
                        assertTrue(visible.isEnabled());

                        // Further multi-pointer motion and release after cancellation are ignored.
                        assertTrue(sendTouch(bar, multiTouch(android.view.MotionEvent.ACTION_MOVE, 0,
                                halfX, upperX)));
                        assertTrue(sendTouch(bar, singleTouch(android.view.MotionEvent.ACTION_UP, highX)));
                        assertEquals(0, clicks.get());
                        assertTrue(state.autoRange);
                        assertEquals(maximum * 0.25, plot.colorLow(), maximum * 1e-6);
                        assertEquals(maximum, plot.colorHigh(), maximum * 1e-6);

                        // A single pointer drag still commits after the cancelled multi-pointer gesture.
                        assertTrue(sendTouch(bar, singleTouch(android.view.MotionEvent.ACTION_DOWN, highX)));
                        assertTrue(sendTouch(bar, singleTouch(android.view.MotionEvent.ACTION_MOVE, finalX)));
                        double newHigh = plot.colorHigh();
                        assertTrue(newHigh > maximum * 0.25 && newHigh < maximum * 0.95);
                        assertTrue(sendTouch(bar, singleTouch(android.view.MotionEvent.ACTION_UP, finalX)));
                        assertEquals(1, clicks.get());
                        assertEquals(newHigh, plot.colorHigh(), 0.0);
                        assertEquals(SpectrogramColors.number(newHigh), high.getText().toString());
                        assertEquals(SpectrogramColors.number(maximum * 0.25), low.getText().toString());
                        assertFalse(state.autoRange);
                        assertNull(field(bar.getClass(), "start").get(bar));
                    } catch (ReflectiveOperationException e) {
                        throw new AssertionError(e);
                    } finally {
                        if (colors != null) colors.close();
                    }
                });
                test.waitForIdleSync();
            }
        } finally {
            saved.restore();
            data.clear();
            state.onNewRecording("");
            archiveCleanup(file);
        }
    }

    @Test public void colorRangeBarModeAndArchiveChangesCancelWithoutOldRollback() throws Exception {
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        File file = writeCoverageRecording("colors-range-mode");
        File otherFile = writeCoverageRecording("colors-range-archive");
        SpectrogramUIViewState.ColorSettings saved = state.new ColorSettings();
        try {
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(file, 8, new CancellationToken()));
            SpectrogramArchive other = new SpectrogramArchive();
            other.append(new SpectrogramArchive.Part(otherFile, 8, new CancellationToken()));
            AtomSpectraSpectrogramData replacement = other.window(0, 1, new CancellationToken(), ignored -> {});
            data.replace(archive.window(0, 1, new CancellationToken(), ignored -> {}), archive, 0);
            double[] range = new double[1];
            try (ActivityScenario<AtomSpectraSpectrogram> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                test.waitForIdleSync();
                screen.onActivity(activity -> {
                    try {
                        AtomSpectraSpectrogramView plot = activity.findViewById(R.id.viewSpectrogram);
                        range[0] = colorRangeMaximum(plot);
                        prepareColorRange(state, plot, true, range[0]);
                        colorController(activity).colorOptions();
                    } catch (ReflectiveOperationException e) {
                        throw new AssertionError(e);
                    }
                });
                test.waitForIdleSync();
                screen.onActivity(activity -> {
                    SpectrogramColors colors = null;
                    try {
                        colors = colorController(activity);
                        Object editor = colorEditor(colors);
                        View bar = colorRangeBar(editor);
                        layOutColorRangeBar(bar);
                        AtomSpectraSpectrogramView plot = activity.findViewById(R.id.viewSpectrogram);
                        double maximum = range[0];
                        float highX = colorBarX(bar, maximum);
                        float halfX = colorBarX(bar, maximum * 0.5);
                        float upperX = colorBarX(bar, maximum * 0.875);

                        assertTrue(sendTouch(bar, singleTouch(android.view.MotionEvent.ACTION_DOWN, highX)));
                        assertTrue(sendTouch(bar, singleTouch(android.view.MotionEvent.ACTION_MOVE, halfX)));
                        assertFalse(state.autoRange);
                        double draggedLow = plot.colorLow();
                        double draggedHigh = plot.colorHigh();
                        assertTrue(draggedHigh < maximum * 0.95 && draggedHigh > draggedLow * 1.5);

                        // Switching projection invalidates the drag; cancellation must keep the new mode range.
                        state.switchProjection(SpectrogramProjection.PEAKS);
                        plot.refreshColors();
                        colors.showScale();
                        assertEquals(SpectrogramProjection.PEAKS, state.projection);
                        assertEquals(0.0, state.colorCeiling, 0.0);
                        assertEquals(0.0, plot.colorLow(), 0.0);
                        assertEquals(0.0, plot.colorHigh(), 0.0);
                        assertTrue(sendTouch(bar, singleTouch(android.view.MotionEvent.ACTION_MOVE, upperX)));
                        assertNull(field(bar.getClass(), "start").get(bar));
                        assertEquals(SpectrogramProjection.PEAKS, state.projection);
                        assertFalse(state.autoRange);
                        assertEquals(0.0, state.colorCeiling, 0.0);
                        assertEquals(0.0, plot.colorLow(), 0.0);
                        assertEquals(0.0, plot.colorHigh(), 0.0);

                        // Replacing the archive invalidates the editor; cancellation must not roll back old data.
                        state.switchProjection(SpectrogramProjection.ORIGINAL);
                        prepareColorRange(state, plot, true, maximum);
                        colors.showScale();
                        assertTrue(sendTouch(bar, singleTouch(android.view.MotionEvent.ACTION_DOWN, highX)));
                        assertTrue(sendTouch(bar, singleTouch(android.view.MotionEvent.ACTION_MOVE, halfX)));
                        assertFalse(state.autoRange);
                        draggedLow = plot.colorLow();
                        draggedHigh = plot.colorHigh();
                        assertTrue(draggedHigh < maximum * 0.95 && draggedHigh > draggedLow * 1.5);
                        data.replace(replacement, other, 0);
                        assertSame(other, data.archive());
                        assertNotSame(field(editor.getClass(), "archive").get(editor), data.archive());
                        assertTrue(sendTouch(bar, singleTouch(android.view.MotionEvent.ACTION_MOVE, upperX)));
                        assertNull(field(bar.getClass(), "start").get(bar));
                        assertFalse(state.autoRange);
                        assertEquals(draggedLow, plot.colorLow(), 0.0);
                        assertEquals(draggedHigh, plot.colorHigh(), 0.0);
                        assertEquals(draggedHigh, state.colorCeiling, 0.0);
                        assertTrue(plot.colorHigh() < maximum * 0.95);
                    } catch (ReflectiveOperationException e) {
                        throw new AssertionError(e);
                    } finally {
                        if (colors != null) colors.close();
                    }
                });
                test.waitForIdleSync();
            }
        } finally {
            saved.restore();
            data.clear();
            state.onNewRecording("");
            archiveCleanup(file);
            archiveCleanup(otherFile);
        }
    }

    @Test public void colorRangeBarOutsideDuringDragAndSameCoordinateRelease() throws Exception {
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        File file = writeCoverageRecording("colors-range-outside");
        SpectrogramUIViewState.ColorSettings saved = state.new ColorSettings();
        try {
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(file, 8, new CancellationToken()));
            data.replace(archive.window(0, 1, new CancellationToken(), ignored -> {}), archive, 0);
            double[] range = new double[1];
            try (ActivityScenario<AtomSpectraSpectrogram> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                test.waitForIdleSync();
                screen.onActivity(activity -> {
                    try {
                        AtomSpectraSpectrogramView plot = activity.findViewById(R.id.viewSpectrogram);
                        range[0] = colorRangeMaximum(plot);
                        prepareColorRange(state, plot, true, range[0]);
                        colorController(activity).colorOptions();
                    } catch (ReflectiveOperationException e) {
                        throw new AssertionError(e);
                    }
                });
                test.waitForIdleSync();
                screen.onActivity(activity -> {
                    SpectrogramColors colors = null;
                    try {
                        colors = colorController(activity);
                        Object editor = colorEditor(colors);
                        View bar = colorRangeBar(editor);
                        layOutColorRangeBar(bar);
                        AtomSpectraSpectrogramView plot = activity.findViewById(R.id.viewSpectrogram);
                        EditText low = (EditText) field(editor.getClass(), "low").get(editor);
                        EditText high = (EditText) field(editor.getClass(), "high").get(editor);
                        double maximum = range[0];
                        float highX = colorBarX(bar, maximum);
                        float halfX = colorBarX(bar, maximum * 0.5);
                        float outsideX = colorBarX(bar, maximum * 0.875);
                        float lateX = colorBarX(bar, maximum * 0.75);
                        AtomicInteger clicks = new AtomicInteger();
                        bar.setOnClickListener(v -> clicks.incrementAndGet());

                        assertTrue(sendTouch(bar, singleTouch(android.view.MotionEvent.ACTION_DOWN, highX)));
                        assertTrue(sendTouch(bar, singleTouch(android.view.MotionEvent.ACTION_MOVE, halfX)));
                        double draggedLow = plot.colorLow();
                        double draggedHigh = plot.colorHigh();
                        assertTrue(draggedHigh < maximum * 0.95 && draggedHigh > draggedLow * 1.5);
                        assertFalse(state.autoRange);

                        // An outside action during a drag does not apply its coordinate or release the handle.
                        assertTrue(sendTouch(bar, singleTouch(android.view.MotionEvent.ACTION_OUTSIDE, outsideX)));
                        assertNotNull(field(bar.getClass(), "start").get(bar));
                        assertEquals(0, clicks.get());
                        assertFalse(state.autoRange);
                        assertEquals(draggedLow, plot.colorLow(), 0.0);
                        assertEquals(draggedHigh, plot.colorHigh(), 0.0);

                        // Releasing at the dragged coordinate commits that result once without reapplying it.
                        assertTrue(sendTouch(bar, singleTouch(android.view.MotionEvent.ACTION_UP, halfX)));
                        assertNull(field(bar.getClass(), "start").get(bar));
                        assertEquals(1, clicks.get());
                        assertFalse(state.autoRange);
                        assertEquals(draggedLow, plot.colorLow(), 0.0);
                        assertEquals(draggedHigh, plot.colorHigh(), 0.0);
                        assertEquals(SpectrogramColors.number(draggedLow), low.getText().toString());
                        assertEquals(SpectrogramColors.number(draggedHigh), high.getText().toString());

                        // A later outside event after release must not apply anything spontaneously.
                        assertTrue(sendTouch(bar, singleTouch(android.view.MotionEvent.ACTION_OUTSIDE, lateX)));
                        assertNull(field(bar.getClass(), "start").get(bar));
                        assertEquals(1, clicks.get());
                        assertFalse(state.autoRange);
                        assertEquals(draggedLow, plot.colorLow(), 0.0);
                        assertEquals(draggedHigh, plot.colorHigh(), 0.0);
                    } catch (ReflectiveOperationException e) {
                        throw new AssertionError(e);
                    } finally {
                        if (colors != null) colors.close();
                    }
                });
                test.waitForIdleSync();
            }
        } finally {
            saved.restore();
            data.clear();
            state.onNewRecording("");
            archiveCleanup(file);
        }
    }

    @Test public void paletteDialogRespectsDismissalCommitAndArchiveReplacement() throws Exception {
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        File file = writeCoverageRecording("palette-lifecycle");
        SpectrogramUIViewState.ColorSettings saved = state.new ColorSettings();
        try {
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(file, 8, new CancellationToken()));
            data.replace(archive.window(0, 1, new CancellationToken(), ignored -> {}), archive, 0);
            try (ActivityScenario<AtomSpectraSpectrogram> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                AtomicReference<android.app.AlertDialog> picker = new AtomicReference<>();
                AtomicReference<Dialog> parent = new AtomicReference<>();
                for (int step = 0; step < 3; step++) {
                    final boolean closeParent = step == 0, replace = step == 2;
                    screen.onActivity(a -> {
                        try {
                            SpectrogramColors colors = colorController(a);
                            colors.colorOptions();
                            Object editor = colorEditor(colors);
                            parent.set((Dialog) field(SpectrogramColors.class, "sheet").get(colors));
                            call(editor, "choose", new Class[]{int.class}, R.string.spectrogram_palette);
                            picker.set((android.app.AlertDialog) field(editor.getClass(), "picker").get(editor));
                        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
                    });
                    test.waitForIdleSync();
                    String before = state.palette;
                    String next = "lime".equals(before) ? "iron" : "lime";
                    screen.onActivity(a -> {
                        assertTrue(picker.get().isShowing());
                        if (closeParent) {
                            parent.get().cancel();
                            return;
                        }
                        if (replace) data.clear();
                        android.widget.ListView items = picker.get().getListView();
                        int choice = "lime".equals(next) ? 1 : 0;
                        assertEquals(a.getString(choice == 1 ? R.string.smenu_lime : R.string.smenu_iron),
                                items.getItemAtPosition(choice).toString());
                        assertTrue(items.performItemClick(items.getChildAt(choice - items.getFirstVisiblePosition()),
                                choice, items.getItemIdAtPosition(choice)));
                        assertEquals(replace ? before : next, state.palette);
                        if (!replace) {
                            TextView done = findClickableText(parent.get().getWindow().getDecorView(),
                                    a.getString(R.string.water_done));
                            assertNotNull(done);
                            assertTrue(done.performClick());
                            assertFalse(parent.get().isShowing());
                        }
                        // A delayed cancel after confirmation must leave the saved palette intact.
                        parent.get().cancel();
                    });
                    test.waitForIdleSync();
                    screen.onActivity(a -> {
                        assertFalse(picker.get().isShowing());
                        assertFalse(parent.get().isShowing());
                        assertEquals(closeParent || replace ? before : next, state.palette);
                        if (!closeParent) assertEquals(state.palette, PrefHelper.getASSharedPreferences(a)
                                .getString(Constants.CONFIG.CONF_SPG_PALETTE, null));
                    });
                }
            }
        } finally {
            saved.restore();
            data.clear();
            state.onNewRecording("");
            archiveCleanup(file);
        }
    }

    @Test public void colorEditorVisibleChannelsAutoFitPendingAndConfirm() throws Exception {
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        File file = writeCoverageRecording("colors-visible-auto");
        SpectrogramUIViewState.ColorSettings saved = state.new ColorSettings();
        try {
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(file, 8, new CancellationToken()));
            data.replace(archive.window(0, 1, new CancellationToken(), ignored -> {}), archive, 0);
            try (ActivityScenario<AtomSpectraSpectrogram> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                test.waitForIdleSync();
                screen.onActivity(activity -> {
                    SpectrogramColors colors = null;
                    try {
                        AtomSpectraSpectrogramView plot = activity.findViewById(R.id.viewSpectrogram);
                        colors = colorController(activity);

                        state.autoRange = false;
                        state.visibleChannelsOnly = true;
                        state.colorFirst = state.colorLast = -1;
                        state.colorBarMinFraction = 0.25f;
                        state.colorBarMaxFraction = 0.75f;
                        double maximum = plot.visibleMaximum();
                        assertTrue("Missing visible maximum: " + maximum,
                                maximum > 0 && !Double.isInfinite(maximum));
                        double manualCeiling = maximum * 0.8;
                        state.colorCeiling = manualCeiling;
                        plot.refreshColors();
                        double manualLow = plot.colorLow();
                        double manualHigh = plot.colorHigh();

                        // A delayed fit callback is a no-op when auto range is disabled.
                        Field pending = field(SpectrogramColors.class, "fitPending");
                        Runnable fit = (Runnable) field(SpectrogramColors.class, "fit").get(colors);
                        pending.setBoolean(colors, true);
                        fit.run();
                        assertFalse(pending.getBoolean(colors));
                        assertFalse(state.autoRange);
                        assertEquals(manualCeiling, state.colorCeiling, 0.0);
                        assertEquals(0.25f, state.colorBarMinFraction, 0f);
                        assertEquals(0.75f, state.colorBarMaxFraction, 0f);

                        colors.colorOptions();
                        Object editor = colorEditor(colors);
                        EditText low = (EditText) field(editor.getClass(), "low").get(editor);
                        EditText high = (EditText) field(editor.getClass(), "high").get(editor);
                        CheckBox auto = (CheckBox) field(editor.getClass(), "auto").get(editor);
                        CheckBox visible = (CheckBox) field(editor.getClass(), "visible").get(editor);
                        assertFalse(auto.isChecked());
                        assertTrue(visible.isChecked());
                        assertFalse(visible.isEnabled());

                        // In manual mode the visible-channels flag changes without refitting.
                        visible.setChecked(false);
                        assertFalse(state.autoRange);
                        assertFalse(state.visibleChannelsOnly);
                        assertFalse(visible.isChecked());
                        assertFalse(visible.isEnabled());
                        assertEquals(manualCeiling, state.colorCeiling, 0.0);
                        assertEquals(0.25f, state.colorBarMinFraction, 0f);
                        assertEquals(0.75f, state.colorBarMaxFraction, 0f);
                        assertEquals(manualLow, plot.colorLow(), 0.0);
                        assertEquals(manualHigh, plot.colorHigh(), 0.0);
                        assertEquals(SpectrogramColors.number(manualLow), low.getText().toString());
                        assertEquals(SpectrogramColors.number(manualHigh), high.getText().toString());

                        // Enabling auto range fits the visible maximum and enables the flag.
                        auto.setChecked(true);
                        assertTrue(state.autoRange);
                        assertTrue(auto.isChecked());
                        assertTrue(visible.isEnabled());
                        double fitted = plot.visibleMaximum();
                        assertTrue("Missing fitted maximum: " + fitted,
                                fitted > 0 && !Double.isInfinite(fitted));
                        assertEquals(fitted, state.colorCeiling, 0.0);
                        assertEquals(0f, state.colorBarMinFraction, 0f);
                        assertEquals(1f, state.colorBarMaxFraction, 0f);
                        assertEquals(0.0, plot.colorLow(), 0.0);
                        assertEquals(fitted, plot.colorHigh(), 0.0);
                        assertEquals(SpectrogramColors.number(plot.colorLow()), low.getText().toString());
                        assertEquals(SpectrogramColors.number(plot.colorHigh()), high.getText().toString());

                        // A stale range left by a viewport event is refitted when visible changes in auto mode.
                        state.colorCeiling = fitted * 0.6;
                        state.colorBarMinFraction = 0.2f;
                        state.colorBarMaxFraction = 0.8f;
                        plot.refreshColors();
                        visible.setChecked(true);
                        assertTrue(state.autoRange);
                        assertTrue(state.visibleChannelsOnly);
                        assertTrue(visible.isChecked());
                        assertTrue(visible.isEnabled());
                        double refitted = plot.visibleMaximum();
                        assertEquals(refitted, state.colorCeiling, 0.0);
                        assertEquals(0f, state.colorBarMinFraction, 0f);
                        assertEquals(1f, state.colorBarMaxFraction, 0f);
                        assertEquals(0.0, plot.colorLow(), 0.0);
                        assertEquals(refitted, plot.colorHigh(), 0.0);
                        assertEquals(SpectrogramColors.number(plot.colorLow()), low.getText().toString());
                        assertEquals(SpectrogramColors.number(plot.colorHigh()), high.getText().toString());

                        // A pending difference waits before auto-fitting and disables the visible flag.
                        state.wantDifference = true;
                        call(editor, "updateMode", new Class<?>[0]);
                        assertTrue(field(editor.getClass(), "waiting").getBoolean(editor));
                        assertFalse(visible.isEnabled());
                        assertEquals(0.45f, visible.getAlpha(), 1e-6f);
                        assertFalse(auto.isEnabled());
                        state.wantDifference = false;
                        call(editor, "updateMode", new Class<?>[0]);
                        assertFalse(field(editor.getClass(), "waiting").getBoolean(editor));
                        assertTrue(visible.isEnabled());
                        assertEquals(1f, visible.getAlpha(), 1e-6f);
                        assertTrue(auto.isEnabled());

                        // Confirming persists both auto range and visible-channels flags.
                        TextView done = (TextView) field(editor.getClass(), "done").get(editor);
                        assertTrue(done.performClick());
                        assertTrue(field(editor.getClass(), "committed").getBoolean(editor));
                        android.content.SharedPreferences preferences =
                                PrefHelper.getASSharedPreferences(activity);
                        assertTrue(preferences.getBoolean(SpectrogramUIViewState.AUTO_RANGE, false));
                        assertTrue(preferences.getBoolean(SpectrogramUIViewState.VISIBLE_CHANNELS, false));
                    } catch (ReflectiveOperationException e) {
                        throw new AssertionError(e);
                    } finally {
                        if (colors != null) colors.close();
                    }
                });
                test.waitForIdleSync();
            }
        } finally {
            saved.restore();
            data.clear();
            state.onNewRecording("");
            archiveCleanup(file);
        }
    }

    @Test public void colorEditorResumeRestoresAutoFitAndManualDraft() throws Exception {
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        File file = writeCoverageRecording("colors-resume");
        SpectrogramUIViewState.ColorSettings saved = state.new ColorSettings();
        try {
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(file, 8, new CancellationToken()));
            data.replace(archive.window(0, 1, new CancellationToken(), ignored -> {}), archive, 0);
            try (ActivityScenario<AtomSpectraSpectrogram> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                test.waitForIdleSync();
                screen.onActivity(activity -> {
                    SpectrogramColors colors = null;
                    try {
                        AtomSpectraSpectrogramView plot = activity.findViewById(R.id.viewSpectrogram);
                        colors = colorController(activity);
                        state.autoRange = true;
                        state.visibleChannelsOnly = false;
                        state.colorFirst = state.colorLast = -1;
                        state.colorBarMinFraction = 0.25f;
                        state.colorBarMaxFraction = 0.75f;
                        double maximum = plot.visibleMaximum();
                        assertTrue("Missing visible maximum: " + maximum,
                                maximum > 0 && !Double.isInfinite(maximum));
                        double openCeiling = maximum * 0.8;
                        state.colorCeiling = openCeiling;
                        plot.refreshColors();

                        colors.colorOptions();
                        Object editor = colorEditor(colors);
                        call(editor, "sync", new Class<?>[0]);
                        EditText low = (EditText) field(editor.getClass(), "low").get(editor);
                        EditText high = (EditText) field(editor.getClass(), "high").get(editor);
                        CheckBox auto = (CheckBox) field(editor.getClass(), "auto").get(editor);
                        CheckBox visible = (CheckBox) field(editor.getClass(), "visible").get(editor);
                        SpectrogramColors.Draft autoDraft = colors.retain();
                        assertNotNull(autoDraft);
                        assertTrue(autoDraft.settings.auto);

                        // Resuming an auto-range draft refits its restored range.
                        state.autoRange = false;
                        state.visibleChannelsOnly = true;
                        state.colorCeiling = maximum * 0.4;
                        state.colorBarMinFraction = 0.5f;
                        state.colorBarMaxFraction = 0.6f;
                        plot.refreshColors();
                        call(editor, "resume", new Class[]{SpectrogramColors.Draft.class}, autoDraft);
                        assertTrue(state.autoRange);
                        assertFalse(state.visibleChannelsOnly);
                        assertTrue(auto.isChecked());
                        assertFalse(visible.isChecked());
                        assertTrue(visible.isEnabled());
                        assertEquals(plot.visibleMaximum(), state.colorCeiling, 0.0);
                        assertEquals(0f, state.colorBarMinFraction, 0f);
                        assertEquals(1f, state.colorBarMaxFraction, 0f);
                        assertEquals(0.0, plot.colorLow(), 0.0);
                        assertEquals(plot.visibleMaximum(), plot.colorHigh(), 0.0);

                        // Resuming a manual draft keeps its limits and leaves auto range off.
                        state.autoRange = false;
                        state.visibleChannelsOnly = false;
                        double manualCeiling = maximum * 0.7;
                        state.colorCeiling = manualCeiling;
                        state.colorBarMinFraction = 0.3f;
                        state.colorBarMaxFraction = 0.9f;
                        state.colorFirst = state.colorLast = -1;
                        plot.refreshColors();
                        call(editor, "sync", new Class<?>[0]);
                        double manualLow = plot.colorLow();
                        double manualHigh = plot.colorHigh();
                        SpectrogramColors.Draft manualDraft = colors.retain();
                        assertNotNull(manualDraft);
                        assertFalse(manualDraft.settings.auto);

                        state.autoRange = true;
                        state.visibleChannelsOnly = true;
                        state.colorCeiling = maximum;
                        state.colorBarMinFraction = 0f;
                        state.colorBarMaxFraction = 1f;
                        plot.refreshColors();
                        call(editor, "resume", new Class[]{SpectrogramColors.Draft.class}, manualDraft);
                        assertFalse(state.autoRange);
                        assertFalse(state.visibleChannelsOnly);
                        assertFalse(auto.isChecked());
                        assertFalse(visible.isChecked());
                        assertFalse(visible.isEnabled());
                        assertEquals(manualCeiling, state.colorCeiling, 0.0);
                        assertEquals(0.3f, state.colorBarMinFraction, 0f);
                        assertEquals(0.9f, state.colorBarMaxFraction, 0f);
                        assertEquals(manualLow, plot.colorLow(), 0.0);
                        assertEquals(manualHigh, plot.colorHigh(), 0.0);
                        assertEquals(SpectrogramColors.number(manualLow), low.getText().toString());
                        assertEquals(SpectrogramColors.number(manualHigh), high.getText().toString());

                        // Cancelling after a resume restores the settings captured when the editor opened.
                        call(editor, "restore", new Class<?>[0]);
                        assertTrue(state.autoRange);
                        assertFalse(state.visibleChannelsOnly);
                        assertEquals(openCeiling, state.colorCeiling, 0.0);
                        assertEquals(0.25f, state.colorBarMinFraction, 0f);
                        assertEquals(0.75f, state.colorBarMaxFraction, 0f);
                    } catch (ReflectiveOperationException e) {
                        throw new AssertionError(e);
                    } finally {
                        if (colors != null) colors.close();
                    }
                });
                test.waitForIdleSync();
            }
        } finally {
            saved.restore();
            data.clear();
            state.onNewRecording("");
            archiveCleanup(file);
        }
    }

    @Test public void groupedProbeRequiresBothEndsBeforeSelectingAndTheSameSourceBeforeNavigating() throws Exception {
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        File file = new File(test.getTargetContext().getCacheDir(), "probe-range-" + System.nanoTime() + ".aswf");
        File other = new File(test.getTargetContext().getCacheDir(), "probe-replaced-" + System.nanoTime() + ".aswf");
        int oldBin = state.sbin;
        boolean oldFit = state.fitTime, oldAuto = state.autoScroll;
        try {
            writeClockRows(file, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12);
            writeClockRows(other, 21, 22, 23);
            SpectrogramArchive source = new SpectrogramArchive(), next = new SpectrogramArchive();
            source.append(new SpectrogramArchive.Part(file, 8, new CancellationToken()));
            next.append(new SpectrogramArchive.Part(other, 8, new CancellationToken()));
            AtomSpectraSpectrogramData full = source.window(0, 12, new CancellationToken(), ignored -> {});
            AtomSpectraSpectrogramData tail = source.window(5, 7, new CancellationToken(), ignored -> {});
            AtomSpectraSpectrogramData head = source.window(0, 6, new CancellationToken(), ignored -> {});
            AtomSpectraSpectrogramData replacement = next.window(0, 3, new CancellationToken(), ignored -> {});
            data.replace(full, source, 0);
            state.onNewRecording(source.id);
            state.fitTime = false;
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                test.waitForIdleSync();
                screen.onActivity(a -> {
                    try {
                        AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                        for (int step = 0; step < 3; step++) {
                            assertTrue(data.moveWindow(full, source, 0));
                            state.fitTime = state.autoScroll = false;
                            state.sbin = 4;
                            a.publishPage(4, 0);
                            AtomSpectraSpectrogramView.SelectionBound hit = plot.getSnapshot().atRow(4);
                            SpectrogramProbe reading = plot.inspectPoint(hit, 0);
                            assertEquals(4, reading.first);
                            assertEquals(7, reading.last);
                            call(a, "showProbe", new Class[]{AtomSpectraSpectrogramView.class,
                                    AtomSpectraSpectrogramView.SelectionBound.class, int.class}, plot, hit, 0);
                            assertTrue(a.findViewById(R.id.spgProbe).performClick());
                            Dialog sheet = (Dialog) field(SpectrogramDialogs.class, "current").get(a.dialogs);
                            View root = sheet.getWindow().getDecorView();
                            TextView select = findClickableText(root, a.getString(R.string.probe_select));
                            TextView detail = findClickableText(root, a.getString(R.string.spg_at_row, 5));
                            assertNotNull(select);
                            assertNotNull(detail);
                            state.sbin = 1;
                            if (step < 2) {
                                assertTrue(data.moveWindow(step == 0 ? tail : head, source, step == 0 ? 5 : 0));
                                a.publishPage(5, 0);
                                assertEquals(step == 0, plot.getSnapshot().atRow(4) == null);
                                assertEquals(step == 1, plot.getSnapshot().atRow(7) == null);
                                assertTrue(select.performClick());
                            } else {
                                data.replace(replacement, next, 0);
                                a.publishPage(1, 0);
                                assertTrue(detail.performClick());
                                assertSame(next, data.archive());
                                assertEquals(3, plot.getSnapshot().rowCount());
                            }
                            assertFalse(state.fgSelected);
                            assertFalse(sheet.isShowing());
                        }
                    } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
                });
            }
        } finally {
            data.clear();
            state.onNewRecording("");
            state.sbin = oldBin;
            state.fitTime = oldFit;
            state.autoScroll = oldAuto;
            archiveCleanup(file);
            archiveCleanup(other);
        }
    }

    @Test public void menuBeforeFirstDeltaUsesChannelChoicesInsteadOfAnInvalidEnergyRange() {
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            screen.onActivity(a -> {
                data.replace(new AtomSpectraSpectrogramData(), new SpectrogramArchive(), 0);
                AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                plot.renderSpectrogram(data.takeSnapshot(), state, false);
                assertEquals(0, plot.getSnapshot().rowCount());
                try {
                    call(a, "showControls", new Class[0]);
                    Field current = field(SpectrogramDialogs.class, "current");
                    Dialog menu = (Dialog) current.get(a.dialogs);
                    View root = menu.getWindow().getDecorView();
                    for (int id : new int[]{R.string.smenu_search, R.string.water_time,
                            R.string.smenu_slice, R.string.smenu_follow}) {
                        TextView label = findText(root, a.getString(id));
                        assertNotNull(label);
                        assertFalse(((View) label.getParent()).isEnabled());
                    }
                    View energy = (View) findText(root, a.getString(R.string.smenu_energy)).getParent();
                    assertTrue(energy.isEnabled());
                    assertTrue(energy.performClick());
                    assertFalse(menu.isShowing());
                    assertChannelChoices(a, (Dialog) current.get(a.dialogs));
                } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
            });
        } finally {
            data.clear();
            state.onNewRecording("");
        }
    }

    private void assertChannelChoices(AtomSpectraSpectrogram a, Dialog options) {
        assertTrue(options.isShowing());
        android.widget.ListView choices = ((android.app.AlertDialog) options).getListView();
        assertEquals(1 + SpectrogramUIViewState.cbinValues().length, choices.getCount());
        assertEquals(a.getString(R.string.spg_fit_channels), choices.getItemAtPosition(0).toString());
        options.dismiss();
    }

    @Test public void overflowAtEitherEnergyBoundaryFallsBackToChannelChoices() {
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        int previousPortrait = state.cbinPortrait, previousLandscape = state.cbinLandscape;
        int previousOffset = state.horizontalOffsetPx;
        boolean fit = state.fitChannels;
        data.clear();
        try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            test.waitForIdleSync();
            screen.onActivity(a -> {
                AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                int width = plot.getWidth(), height = plot.getHeight();
                try {
                    plot.layout(0, 0, Math.min(480, width), height);
                    for (boolean lower : new boolean[]{false, true}) {
                        // Only the polynomial result overflows. All stored coefficients are finite.
                        double m = Double.MAX_VALUE * .8;
                        double[] calibration = lower ? new double[]{0, -m, m / 1023}
                                : new double[]{0, m};
                        data.clear();
                        data.addWindowSegment(android.net.Uri.EMPTY, 8, 0, "extreme");
                        data.addDelta(new long[1024], 1, 1700000000000L, calibration, RowTelemetry.EMPTY);
                        state.fitChannels = false;
                        state.cbinPortrait = state.cbinLandscape = 1;
                        state.horizontalOffsetPx = lower ? 100000 : 0;
                        AtomSpectraSpectrogramView.SelectionBound zero =
                                AtomSpectraSpectrogramView.SelectionBound.zeroIndex();
                        state.setSelection(zero, zero, zero, zero);
                        plot.renderSpectrogram(data.takeSnapshot(), state, false);
                        double min = plot.visibleEnergyMin(), max = plot.visibleEnergyMax();
                        assertTrue(min + " to " + max, max > min);
                        assertEquals(lower, Double.isInfinite(min));
                        assertEquals(!lower, Double.isInfinite(max));
                        call(a, "energyRange", new Class[0]);
                        assertChannelChoices(a, (Dialog) field(SpectrogramDialogs.class, "current").get(a.dialogs));
                    }
                } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
                finally {
                    data.clear();
                    plot.renderSpectrogram(data.takeSnapshot(), state, false);
                    plot.layout(0, 0, width, height);
                }
            });
        } finally {
            data.clear();
            state.onNewRecording("");
            state.cbinPortrait = previousPortrait;
            state.cbinLandscape = previousLandscape;
            state.fitChannels = fit;
            state.horizontalOffsetPx = previousOffset;
        }
    }

    @Test public void tappingAnotherRowMovesProbeAndRecreationDropsAnOffPageProbeSheet() throws Exception {
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        File file = new File(test.getTargetContext().getCacheDir(), "probe-relocate-" + System.nanoTime() + ".aswf");
        try {
            writeClockRows(file, 2, 4, 7, 9, 12, 14);
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(file, 8, new CancellationToken()));
            data.replace(archive.window(0, 3, new CancellationToken(), ignored -> {}), archive, 0);
            AtomSpectraSpectrogramData next = archive.window(3, 3, new CancellationToken(), ignored -> {});
            state.onNewRecording(archive.id);
            state.fitTime = false;
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                test.waitForIdleSync();
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    float x = plot.getWidth() * .4f;
                    long down = android.os.SystemClock.uptimeMillis();
                    assertTrue(confirmedTap(a, down, x, plot.probeY(0)));
                    TextView probe = a.findViewById(R.id.spgProbe);
                    String first = probe.getText().toString();
                    assertTrue(plot.rates().inspecting());
                    float y = plot.probeY(1);
                    down += 30;
                    assertTrue(dispatchPlot(plot, down, down, android.view.MotionEvent.ACTION_DOWN, x, y));
                    assertTrue(dispatchPlot(plot, down, down + 10, android.view.MotionEvent.ACTION_UP, x, y));
                    assertTrue(confirmedTap(a, down, x, y));
                    dispatchPlot(plot, down, down + 20, android.view.MotionEvent.ACTION_CANCEL, x, y);
                    assertNotEquals(first, probe.getText().toString());
                    assertTrue(plot.rates().matches(1, plot.probeColumnAt(x, plot.rowAt(y))));
                    assertTrue(probe.performClick());
                    try {
                        Dialog sheet = (Dialog) field(SpectrogramDialogs.class, "current").get(a.dialogs);
                        assertTrue(sheet.isShowing());
                    } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
                    assertTrue(data.moveWindow(next, archive, 3));
                    a.publishPage(3, 0);
                    assertNull(plot.getSnapshot().atRow(1));
                });
                screen.recreate();
                test.waitForIdleSync();
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertSame(archive, plot.getSnapshot().source);
                    assertNull(plot.getSnapshot().atRow(1));
                    assertFalse(plot.rates().inspecting());
                    assertFalse(a.findViewById(R.id.probeBar).isShown());
                    assertNull(a.dialogs.retain(null));
                });
            }
        } finally {
            data.clear();
            state.onNewRecording("");
            archiveCleanup(file);
        }
    }

    @Test public void stoppedViewerDefersAWindowBroadcastUntilRestart() throws Exception {
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        File file = new File(test.getTargetContext().getCacheDir(), "stopped-window-" + System.nanoTime() + ".aswf");
        try {
            writeClockRows(file, 2, 4, 7, 9);
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(file, 8, new CancellationToken()));
            data.replace(archive.window(0, 2, new CancellationToken(), ignored -> {}), archive, 0);
            AtomSpectraSpectrogramData next = archive.window(2, 2, new CancellationToken(), ignored -> {});
            state.onNewRecording(archive.id);
            state.fitTime = false;
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                AtomicReference<AtomSpectraSpectrogramView> view = new AtomicReference<>();
                screen.onActivity(a -> {
                    view.set(a.findViewById(R.id.viewSpectrogram));
                    assertEquals(0, view.get().getSnapshot().firstRow());
                });
                screen.moveToState(androidx.lifecycle.Lifecycle.State.CREATED);
                assertTrue(data.moveWindow(next, archive, 2));
                android.content.Context app = test.getTargetContext();
                CountDownLatch delivered = new CountDownLatch(1);
                app.sendOrderedBroadcast(new android.content.Intent(Constants.ACTION.ACTION_SPECTROGRAM_UPDATED)
                        .setPackage(app.getPackageName()), null, new android.content.BroadcastReceiver() {
                    @Override public void onReceive(android.content.Context c, android.content.Intent i) {
                        delivered.countDown();
                    }
                }, null, 0, null, null);
                assertTrue("Update not delivered", delivered.await(5, TimeUnit.SECONDS));
                test.runOnMainSync(() -> assertEquals(0, view.get().getSnapshot().firstRow()));
                screen.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED);
                screen.onActivity(a -> {
                    assertSame(view.get(), a.findViewById(R.id.viewSpectrogram));
                    assertSame(archive, view.get().getSnapshot().source);
                    assertEquals(2, view.get().getSnapshot().firstRow());
                    assertEquals(2, view.get().getSnapshot().rowCount());
                });
            }
        } finally {
            data.clear();
            state.onNewRecording("");
            archiveCleanup(file);
        }
    }

    @Test public void unarchivedProbeShowsDetailsWithoutArchiveActions() throws Exception {
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        data.clear();
        try {
            data.addWindowSegment(android.net.Uri.EMPTY, 8, 0, "queued");
            data.addDelta(new long[]{10, 2}, 1, 1700000000000L, new double[]{0, 1}, RowTelemetry.EMPTY);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                test.waitForIdleSync();
                screen.onActivity(a -> {
                    try {
                        AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                        assertNull(plot.getSnapshot().source);
                        assertTrue(confirmedTap(a, android.os.SystemClock.uptimeMillis(), plot.getWidth() * .4f, plot.probeY(0)));
                        assertTrue(a.findViewById(R.id.spgProbe).performClick());
                        Dialog sheet = (Dialog) field(SpectrogramDialogs.class, "current").get(a.dialogs);
                        assertTrue(sheet.isShowing());
                        View root = sheet.getWindow().getDecorView();
                        assertNull(findClickableText(root, a.getString(R.string.probe_select)));
                        assertNull(findClickableText(root, a.getString(R.string.spg_at_row, 1)));
                        sheet.dismiss();
                        assertFalse(state.fgSelected);
                    } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
                });
            }
        } finally {
            data.clear();
            state.onNewRecording("");
        }
    }

    @Test public void liveProbeStepsSelectsRowsAndRestoresDialogAfterRecreation() throws Exception {
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance; SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        File file = new File(test.getTargetContext().getCacheDir(), "probe-live-" + System.nanoTime() + ".aswf");
        try {
            writeClockRows(file, 2, 4, 7); SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(file, 8, new CancellationToken()));
            data.replace(archive.window(0, 3, new CancellationToken(), ignored -> {}), archive, 0);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> { try {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram); AtomSpectraSpectrogramData.Snapshot page = plot.getSnapshot();
                    assertSame(archive, page.source);
                    call(a, "showProbe", new Class[]{AtomSpectraSpectrogramView.class, AtomSpectraSpectrogramView.SelectionBound.class, int.class}, plot, page.atRow(page.firstRow()), 0);
                    TextView probe = a.findViewById(R.id.spgProbe); String first = probe.getText().toString();
                    assertTrue(a.findViewById(R.id.probeUp).performClick()); assertEquals(first, probe.getText().toString());
                    assertTrue(a.findViewById(R.id.probeDown).performClick()); assertNotEquals(first, probe.getText().toString());
                    assertTrue(probe.performClick()); Dialog sheet = (Dialog) field(SpectrogramDialogs.class, "current").get(a.dialogs);
                    TextView accept = findClickableText(sheet.getWindow().getDecorView(), a.getString(R.string.probe_select));
                    assertNotNull(accept); assertTrue(accept.performClick());
                    assertTrue(state.fgSelected); assertEquals(1, plot.sliceFirst()); assertEquals(1, plot.sliceLast());
                    call(a, "showProbe", new Class[]{AtomSpectraSpectrogramView.class, AtomSpectraSpectrogramView.SelectionBound.class, int.class}, plot, page.atRow(page.firstRow()), 0);
                    assertTrue(probe.performClick());
                } catch (ReflectiveOperationException e) { throw new AssertionError(e); } });
                screen.recreate(); test.waitForIdleSync();
                screen.onActivity(a -> { assertEquals(View.VISIBLE, a.findViewById(R.id.probeBar).getVisibility());
                    try { assertNotNull(field(SpectrogramDialogs.class, "current").get(a.dialogs)); } catch (ReflectiveOperationException e) { throw new AssertionError(e); } });
            }
        } finally { data.clear(); state.onNewRecording(""); archiveCleanup(file); }
    }

    @Test public void staleProbeCommandsIgnoreReplacedWindowAndArchive() throws Exception {
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance; SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        File firstFile = new File(test.getTargetContext().getCacheDir(), "probe-old-" + System.nanoTime() + ".aswf");
        File secondFile = new File(test.getTargetContext().getCacheDir(), "probe-new-" + System.nanoTime() + ".aswf");
        try {
            writeClockRows(firstFile, 2, 4, 7, 9); writeClockRows(secondFile, 20, 40);
            SpectrogramArchive old = new SpectrogramArchive(), next = new SpectrogramArchive();
            old.append(new SpectrogramArchive.Part(firstFile, 8, new CancellationToken())); next.append(new SpectrogramArchive.Part(secondFile, 8, new CancellationToken()));
            AtomSpectraSpectrogramData otherPage = old.window(2, 2, new CancellationToken(), ignored -> {});
            AtomSpectraSpectrogramData replacementPage = next.window(0, 2, new CancellationToken(), ignored -> {});
            data.replace(old.window(0, 2, new CancellationToken(), ignored -> {}), old, 0);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(activity -> { try {
                    AtomSpectraSpectrogramView plot = activity.findViewById(R.id.viewSpectrogram); AtomSpectraSpectrogramData.Snapshot page = plot.getSnapshot();
                    assertSame(old, page.source);
                    // Capture the callback at registration without depending on Android private fields.
                    View actual = activity.findViewById(R.id.probeDown);
                    actual.setId(View.NO_ID);
                    View.OnClickListener[] last = new View.OnClickListener[1];
                    View down = new View(activity) {
                        @Override public void setOnClickListener(OnClickListener listener) {
                            super.setOnClickListener(listener);
                            if (listener != null) last[0] = listener;
                        }
                    };
                    down.setId(R.id.probeDown);
                    activity.addContentView(down, new android.view.ViewGroup.LayoutParams(1, 1));
                    call(activity, "showProbe", new Class[]{AtomSpectraSpectrogramView.class, AtomSpectraSpectrogramView.SelectionBound.class, int.class}, plot, page.atRow(page.firstRow()), 0);
                    TextView probe = activity.findViewById(R.id.spgProbe); String shown = probe.getText().toString();
                    View.OnClickListener stale = last[0];
                    assertNotNull(stale);
                    assertTrue(probe.performClick()); Dialog sheet = (Dialog) field(SpectrogramDialogs.class, "current").get(activity.dialogs);
                    data.replace(otherPage, old, 2);
                    call(activity, "updateSpectrogram", new Class[]{boolean.class}, false);
                    assertSame(old, plot.getSnapshot().source); assertEquals(2, plot.getSnapshot().firstRow());
                    stale.onClick(down); assertEquals(shown, probe.getText().toString()); assertEquals(View.GONE, activity.findViewById(R.id.probeBar).getVisibility());
                    data.replace(replacementPage, next, 0);
                    call(activity, "updateSpectrogram", new Class[]{boolean.class}, false);
                    assertSame(next, plot.getSnapshot().source); stale.onClick(down); assertEquals(shown, probe.getText().toString());
                    AtomSpectraSpectrogramData.Snapshot fresh = plot.getSnapshot(); AtomSpectraSpectrogramView.SelectionBound row = fresh.atRow(fresh.firstRow() + 1);
                    state.setSelection(row, row, row, row); state.selectRegion(false);
                    TextView accept = findClickableText(sheet.getWindow().getDecorView(), activity.getString(R.string.probe_select));
                    assertNotNull(accept); assertTrue(accept.performClick());
                    assertTrue(state.fgSelected); assertSame(row, state.fgLeftBound); assertSame(row, state.fgRightBound);
                } catch (ReflectiveOperationException e) { throw new AssertionError(e); } });
            }
        } finally { data.clear(); state.onNewRecording(""); archiveCleanup(firstFile); archiveCleanup(secondFile); }
    }
    private static boolean dispatchPlot(View view, long down, long time, int action, float x, float y) {
        android.view.MotionEvent event = android.view.MotionEvent.obtain(down, time, action, x, y, 0);
        try { return view.dispatchTouchEvent(event); } finally { event.recycle(); }
    }
    private static void checkHardwareFrame(AtomSpectraSpectrogramView plot, boolean drawing) {
        if (android.os.Build.VERSION.SDK_INT < 29) throw new AssertionError("RenderNode requires API 29");
        android.graphics.RenderNode root = new android.graphics.RenderNode("test frame");
        root.setPosition(0, 0, plot.getWidth(), plot.getHeight());
        android.graphics.Canvas canvas = root.beginRecording();
        try {
            assertTrue(canvas.isHardwareAccelerated());
            plot.draw(canvas);
        } finally {
            root.endRecording();
        }
        try {
            Object footer = field(AtomSpectraSpectrogramView.class, "footer").get(plot);
            assertNotNull(footer);
            android.graphics.RenderNode axis = (android.graphics.RenderNode) field(footer.getClass(), "node").get(footer);
            assertTrue(axis.hasDisplayList());
            assertEquals(plot.getWidth(), axis.getWidth());
            assertEquals(plot.getHeight(), axis.getBottom());
            assertTrue(axis.getTop() < plot.spectrogramPlotHeightPx(plot.getHeight()));
            AtomSpectraSpectrogramView.SelectionBound row =
                    (AtomSpectraSpectrogramView.SelectionBound) field(footer.getClass(), "row").get(footer);
            assertEquals(0, row.compareTo(plot.getVisibleEndRow()));
            if (drawing) {
                Object backdrop = field(AtomSpectraSpectrogramView.class, "sliceBackdrop").get(plot);
                assertNotNull(backdrop);
                android.graphics.RenderNode layer =
                        (android.graphics.RenderNode) field(backdrop.getClass(), "node").get(backdrop);
                assertTrue(layer.hasDisplayList());
                assertEquals(plot.getWidth(), layer.getWidth());
                assertEquals(plot.getHeight(), layer.getHeight());
            }
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        } finally {
            root.discardDisplayList();
        }
    }

    @Test @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    public void hardwareFooterAndSliceBackdropTrackResizeAndCalibration() throws Exception {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        File file = new File(test.getTargetContext().getCacheDir(), "hardware-resize-" + System.nanoTime() + ".aswf");
        int oldMask = state.chartMask;
        boolean oldPreview = state.previewVisible;
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 8)) {
                long[] counts = {10, 20, 30, 40, 50, 60, 70, 80};
                for (int i = 0; i < 2; i++) {
                    writer.write(aswf8.Spectrum.of(17000000000000000L + i * 10_000_000L, 1_000_000, 1, i,
                            255, counts, new double[]{0, i + 1}, java.util.Collections.emptyMap()));
                }
                writer.complete();
            }
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(file, 8, new CancellationToken()));
            AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
            data.replace(archive.window(0, 2, new CancellationToken(), ignored -> {}), archive, 0);
            AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
            state.onNewRecording(archive.id);
            state.fitTime = state.autoScroll = state.previewVisible = false;
            state.intervalLines = state.intervalBin = 1;
            state.chartMask = 0;
            state.project(page);
            test.runOnMainSync(() -> {
                AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(test.getTargetContext());
                plot.layout(0, 0, 900, 850);
                plot.renderSpectrogram(page, state, false);
                plot.alignTop(page.atRow(0));
                assertEquals(0, page.globalRow(plot.getVisibleEndRow()));
                checkHardwareFrame(plot, false);
                plot.alignTop(page.atRow(1));
                assertEquals(1, page.globalRow(plot.getVisibleEndRow()));
                checkHardwareFrame(plot, false);
                plot.armSlice(false);
                long down = android.os.SystemClock.uptimeMillis();
                assertTrue(dispatchPlot(plot, down, down, android.view.MotionEvent.ACTION_DOWN, 400, 350));
                assertTrue(plot.drawingSlice());
                for (int[] size : new int[][]{{900, 850}, {760, 850}, {760, 640}, {4000, 640}}) {
                    plot.layout(0, 0, size[0], size[1]);
                    checkHardwareFrame(plot, true);
                    assertTrue(plot.drawingSlice());
                    assertEquals(1, plot.sliceFirst());
                }
                dispatchPlot(plot, down, down + 20, android.view.MotionEvent.ACTION_CANCEL, 400, 350);
                assertFalse(plot.drawingSlice());
                assertFalse(state.fgSelected);
            });
        } finally {
            state.onNewRecording("");
            state.chartMask = oldMask;
            state.previewVisible = oldPreview;
            archiveCleanup(file);
        }
    }

    @Test public void delayedProbeRequiresSameArchiveAndColumnButAcceptsRefreshedRows() throws Exception {
        checkProbeRefresh(false, false);
        checkProbeRefresh(true, false);
        checkProbeRefresh(false, true);
    }

    private void checkProbeRefresh(boolean replaceArchive, boolean resize) throws Exception {
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean preview = state.previewVisible;
        int charts = state.chartMask;
        File first = new File(test.getTargetContext().getCacheDir(), "first-tap-" + System.nanoTime() + ".aswf");
        File other = new File(test.getTargetContext().getCacheDir(), "other-tap-" + System.nanoTime() + ".aswf");
        try {
            writeClockRows(first, 2, 4, 7, 9);
            SpectrogramArchive source = new SpectrogramArchive();
            source.append(new SpectrogramArchive.Part(first, 8, new CancellationToken()));
            SpectrogramArchive next = replaceArchive ? new SpectrogramArchive() : source;
            if (replaceArchive) {
                writeClockRows(other, 11, 12, 14, 15);
                next.append(new SpectrogramArchive.Part(other, 8, new CancellationToken()));
            }
            data.replace(source.window(0, 3, new CancellationToken(), ignored -> {}), source, 0);
            AtomSpectraSpectrogramData wider = next.window(0, 4, new CancellationToken(), ignored -> {});
            state.onNewRecording(source.id);
            state.chartMask = 0;
            state.fitTime = false;
            java.util.concurrent.CountDownLatch delivered = new java.util.concurrent.CountDownLatch(1);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                test.waitForIdleSync();
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    float x = plot.getWidth() * .4f, y = plot.probeY(1);
                    assertTrue(plot.isTouchInContentArea(x, y));
                    assertEquals(1, plot.getSnapshot().globalRow(plot.rowAt(y)));
                    int column = plot.probeColumnAt(x, plot.rowAt(y));
                    long down = android.os.SystemClock.uptimeMillis();
                    assertTrue(dispatchPlot(plot, down, down, android.view.MotionEvent.ACTION_DOWN, x, y));
                    assertTrue(dispatchPlot(plot, down, down + 5, android.view.MotionEvent.ACTION_UP, x, y));
                    data.replace(wider, next, 0);
                    if (replaceArchive) {
                        state.onNewRecording(next.id);
                        state.fitTime = false;
                    }
                    a.publishPage(-1, 0);
                    assertSame(next, plot.getSnapshot().source);
                    assertEquals(4, plot.getSnapshot().rowCount());
                    int width = plot.getWidth();
                    if (resize) plot.layout(0, 0, width * 2, plot.getHeight());
                    assertEquals(1, plot.getSnapshot().globalRow(plot.rowAt(y)));
                    assertEquals(resize, column != plot.probeColumnAt(x, plot.rowAt(y)));
                    if (resize) {
                        // Confirm before the next layout restores the original width.
                        assertFalse(confirmedTap(a, down, x, y));
                        dispatchPlot(plot, down, down + 10, android.view.MotionEvent.ACTION_CANCEL, x, y);
                        plot.layout(0, 0, width, plot.getHeight());
                        delivered.countDown();
                    } else {
                        plot.postDelayed(delivered::countDown, android.view.ViewConfiguration.getDoubleTapTimeout() + 100);
                    }
                });
                assertTrue(delivered.await(5, java.util.concurrent.TimeUnit.SECONDS));
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    boolean expected = !replaceArchive && !resize;
                    assertEquals("archive=" + replaceArchive + ", resize=" + resize, expected, plot.rates().inspecting());
                    assertEquals(expected ? View.VISIBLE : View.GONE, a.findViewById(R.id.probeBar).getVisibility());
                });
            }
        } finally {
            data.clear();
            state.onNewRecording("");
            state.previewVisible = preview;
            state.chartMask = charts;
            archiveCleanup(first);
            if (other.exists()) archiveCleanup(other);
        }
    }

    private static boolean confirmedTap(AtomSpectraSpectrogram a, long down, float x, float y) {
        android.view.MotionEvent event = android.view.MotionEvent.obtain(down, down, android.view.MotionEvent.ACTION_DOWN, x, y, 0);
        try { return a.onSingleTapConfirmed(event); } finally { event.recycle(); }
    }
    @Test public void delayedChartTapRepeatsProbeYieldsToSliceAndStaysOnItsPage() throws Exception {
        checkDelayedChartTap(false);
        checkDelayedChartTap(true);
    }

    private void checkDelayedChartTap(boolean touchAxis) throws Exception {
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance; SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean oldPreview = state.previewVisible;
        File file = new File(test.getTargetContext().getCacheDir(), "probe-tap-" + System.nanoTime() + ".aswf");
        try {
            writeClockRows(file, 2, 4, 7, 9); SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(file, 8, new CancellationToken()));
            data.replace(archive.window(0, 3, new CancellationToken(), ignored -> {}), archive, 0);
            AtomSpectraSpectrogramData shifted = archive.window(1, 3, new CancellationToken(), ignored -> {});
            java.util.concurrent.CountDownLatch delivered = new java.util.concurrent.CountDownLatch(1);
            state.onNewRecording(archive.id); state.fitTime = false;
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                test.waitForIdleSync();
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram); AtomSpectraSpectrogramData.Snapshot page = plot.getSnapshot();
                    float x = plot.getWidth() * .4f, y = plot.probeY(page.firstRow() + 1), blank = plot.getHeight() * .5f;
                    assertTrue(y >= 0 && y < blank && plot.rowAt(blank) == null);
                    long t = android.os.SystemClock.uptimeMillis();
                    assertTrue(dispatchPlot(plot, t, t, android.view.MotionEvent.ACTION_DOWN, x, y));
                    assertTrue(dispatchPlot(plot, t, t + 10, android.view.MotionEvent.ACTION_UP, x, y));
                    assertTrue(confirmedTap(a, t, x, y));
                    assertEquals(View.VISIBLE, a.findViewById(R.id.probeBar).getVisibility());
                    assertEquals(View.INVISIBLE, a.findViewById(R.id.spgControlPanel).getVisibility());
                    dispatchPlot(plot, t, t + 20, android.view.MotionEvent.ACTION_CANCEL, x, y);
                    long r = t + 30;
                    assertTrue(dispatchPlot(plot, r, r, android.view.MotionEvent.ACTION_DOWN, x, y));
                    assertEquals(View.GONE, a.findViewById(R.id.probeBar).getVisibility());
                    assertTrue(dispatchPlot(plot, r, r + 10, android.view.MotionEvent.ACTION_UP, x, y));
                    assertTrue(confirmedTap(a, r, x, y));
                    assertEquals(View.GONE, a.findViewById(R.id.probeBar).getVisibility());
                    assertEquals(View.VISIBLE, a.findViewById(R.id.spgControlPanel).getVisibility());
                    assertFalse(plot.rates().inspecting());
                    dispatchPlot(plot, r, r + 20, android.view.MotionEvent.ACTION_CANCEL, x, y);
                    assertTrue(a.findViewById(R.id.spgSelect).performClick() && plot.sliceArmed());
                    long s = r + 30;
                    assertTrue(dispatchPlot(plot, s, s, android.view.MotionEvent.ACTION_DOWN, x, y));
                    assertTrue(plot.drawingSlice()); assertFalse(confirmedTap(a, s, x, y));
                    assertFalse(plot.rates().inspecting());
                    dispatchPlot(plot, s, s + 10, android.view.MotionEvent.ACTION_CANCEL, x, y);
                    long b = s + 30;
                    assertTrue(dispatchPlot(plot, b, b, android.view.MotionEvent.ACTION_DOWN, x, blank));
                    assertTrue(dispatchPlot(plot, b, b + 10, android.view.MotionEvent.ACTION_UP, x, blank));
                    assertFalse(confirmedTap(a, b, x, blank)); assertFalse(plot.rates().inspecting());
                    dispatchPlot(plot, b, b + 20, android.view.MotionEvent.ACTION_CANCEL, x, blank);
                    state.previewVisible = true;
                    AtomSpectraSpectrogramView.SelectionBound left = page.project(page.firstRow()), right = page.project(page.firstRow() + 3);
                    state.setSelection(left, left, left, right); state.selectRegion(false);
                    a.publishPage(-1, 0);
                    assertFalse(a.findViewById(R.id.buttonExportSpectrum).isEnabled());
                    state.previewVisible = false;
                    long p = b + 30;
                    assertTrue(dispatchPlot(plot, p, p, android.view.MotionEvent.ACTION_DOWN, x, y));
                    assertTrue(dispatchPlot(plot, p, p + 10, android.view.MotionEvent.ACTION_UP, x, y));
                    assertEquals(1, page.globalRow(plot.rowAt(y)));
                    data.replace(shifted, archive, 1);
                    a.publishPage(-1, 0);
                    assertEquals(2, plot.getSnapshot().globalRow(plot.rowAt(y)));
                    assertFalse(plot.rates().inspecting());
                    if (touchAxis) {
                        assertTrue(dispatchPlot(plot, p + 20, p + 20, android.view.MotionEvent.ACTION_DOWN, 0, y));
                        dispatchPlot(plot, p + 20, p + 30, android.view.MotionEvent.ACTION_CANCEL, 0, y);
                    }
                    plot.postDelayed(delivered::countDown, android.view.ViewConfiguration.getDoubleTapTimeout() + 100);
                });
                assertTrue(delivered.await(5, java.util.concurrent.TimeUnit.SECONDS));
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    assertEquals("Stale tap opened the probe on a different row",
                            View.GONE, a.findViewById(R.id.probeBar).getVisibility());
                    assertFalse(plot.rates().inspecting());
                });
            }
        } finally { data.clear(); state.onNewRecording(""); state.previewVisible = oldPreview; archiveCleanup(file); }
    }

    private AtomSpectraSpectrogramView fittedPlot(int width, int height, int charts, boolean prepared) {
        AtomSpectraSpectrogramData raw = new AtomSpectraSpectrogramData();
        raw.addWindowSegment(android.net.Uri.EMPTY, 8, 0, "A");
        long[] counts = new long[AtomSpectraSpectrogramData.CHANNEL_COUNT];
        java.util.Arrays.fill(counts, 1000);
        for (int i = 0; i < 300; i++)
            raw.addDelta(counts, 1, 1700000000000L + i * 1000L, new double[]{0, 1}, RowTelemetry.EMPTY);
        SpectrogramArchive source = new SpectrogramArchive();
        File file = new File(test.getTargetContext().getCacheDir(), "fitted-plot");
        source.append(new SpectrogramArchive.Part(file, "A", 8, 300));
        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
        data.replace(raw, source, 0);
        AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        state.onNewRecording(source.id);
        state.fitTime = state.autoScroll = false;
        state.fitChannels = true;
        state.sbin = 1;
        state.hideLast = false;
        state.chartMask = charts;
        state.scale = AtomSpectraSpectrogramView.SCALE_LIN;
        state.palette = AtomSpectraSpectrogramView.PALETTE_IRON;
        state.colorCeiling = 1000;
        state.colorBarMinFraction = 0;
        state.colorBarMaxFraction = 1;
        state.autoRange = false;
        state.project(page);
        AtomSpectraSpectrogramView plot = new AtomSpectraSpectrogramView(test.getTargetContext());
        plot.rates().resetWidth();
        plot.layout(0, 0, width, height);
        plot.renderSpectrogram(page, state, false);
        if (prepared) {
            SpectrogramFrame frame = page.frame(1, 1);
            try { frame.raster = plot.rasterStyle(charts != 0).prepare(frame, new CancellationToken()); }
            catch (Exception e) { throw new AssertionError(e); }
            assertNotNull(frame.raster);
            page.installFrame(frame);
            plot.renderSpectrogram(page, state, false);
        }
        return plot;
    }

    private static int pixel(AtomSpectraSpectrogramView plot, int x, int y) {
        android.graphics.Bitmap image = android.graphics.Bitmap.createBitmap(
                plot.getWidth(), plot.getHeight(), android.graphics.Bitmap.Config.ARGB_8888);
        try {
            plot.draw(new android.graphics.Canvas(image));
            return image.getPixel(x, y);
        } finally {
            image.recycle();
        }
    }

    @Test public void fittedSpeedDividerPaintsPreparedRasterThroughDragAndRelease() {
        test.runOnMainSync(() -> {
            for (boolean firstDraw : new boolean[]{true, false}) {
                AtomSpectraSpectrogramView plot = fittedPlot(720, 600, 1 << SpectrogramChartsView.SPEED, true);
                float density = plot.getResources().getDisplayMetrics().density;
                int left = plot.getWidth() - plot.rates().width;
                int x = left - Math.round(13 * density), y = plot.getHeight() / 4;
                int heat = AtomSpectraSpectrogramView.ironColor(1);
                if (!firstDraw) assertEquals(heat, pixel(plot, x, y));
                long t = android.os.SystemClock.uptimeMillis();
                float grip = left + 3.5f * density, moved = grip - 100 * density;
                assertTrue(dispatchPlot(plot, t, t, android.view.MotionEvent.ACTION_DOWN, grip, 100));
                assertTrue(plot.rates().resizing());
                assertTrue(dispatchPlot(plot, t, t + 20, android.view.MotionEvent.ACTION_MOVE, moved, 100));
                assertEquals(0xff0c1318, pixel(plot, x, y));
                assertEquals(heat, pixel(plot, plot.plotLeft() + 10, y));
                assertTrue(dispatchPlot(plot, t, t + 40, android.view.MotionEvent.ACTION_UP, moved, 100));
                assertFalse(plot.rates().resizing());
                assertEquals(0xff0c1318, pixel(plot, x, y));
                assertEquals(heat, pixel(plot, plot.plotLeft() + 10, y));
            }
        });
    }

    @Test public void verticalFitPinchOutPaintsTilesWithAndWithoutWideRaster() {
        test.runOnMainSync(() -> {
            for (boolean prepared : new boolean[]{false, true}) {
                AtomSpectraSpectrogramView plot = fittedPlot(480, 420, 0, prepared);
                float x = plot.plotLeft() + 60;
                long t = android.os.SystemClock.uptimeMillis();
                assertTrue(dispatchPlot(plot, t, t, android.view.MotionEvent.ACTION_DOWN, x, 80));
                assertTrue(verticalTouch(plot, t, t + 10, android.view.MotionEvent.ACTION_POINTER_DOWN | 256, x, 80, 260));
                assertTrue(verticalTouch(plot, t, t + 20, android.view.MotionEvent.ACTION_MOVE, x, 130, 210));
                assertEquals(AtomSpectraSpectrogramView.ironColor(1), pixel(plot, plot.plotLeft() + 10, plot.getHeight() / 2));
                assertTrue(verticalTouch(plot, t, t + 30, android.view.MotionEvent.ACTION_POINTER_UP | 256, x, 130, 210));
                assertTrue(dispatchPlot(plot, t, t + 40, android.view.MotionEvent.ACTION_CANCEL, x, 130));
            }
        });
    }

    private static boolean verticalTouch(View view, long down, long time, int action, float x, float y0, float y1) {
        android.view.MotionEvent.PointerProperties[] p = {new android.view.MotionEvent.PointerProperties(), new android.view.MotionEvent.PointerProperties()};
        p[0].id = 0; p[1].id = 1; p[0].toolType = p[1].toolType = android.view.MotionEvent.TOOL_TYPE_FINGER;
        android.view.MotionEvent.PointerCoords[] c = {new android.view.MotionEvent.PointerCoords(), new android.view.MotionEvent.PointerCoords()};
        c[0].x = c[1].x = x; c[0].y = y0; c[1].y = y1; c[0].pressure = c[1].pressure = 1f; c[0].size = c[1].size = 1f;
        android.view.MotionEvent e = android.view.MotionEvent.obtain(down, time, action, 2, p, c, 0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
        try { return view.dispatchTouchEvent(e); } finally { e.recycle(); }
    }
}
