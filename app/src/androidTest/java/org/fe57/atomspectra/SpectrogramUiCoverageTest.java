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

    @Test public void menuHelpersHandleMissingItemsAndUnknownActions() throws Exception {
        try (ActivityScenario<AtomSpectraSpectrogram> screen =
                     ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            screen.onActivity(activity -> {
                try {
                    call(activity, "updateChannelBinMenu", new Class<?>[0]);
                    call(activity, "updateMapMenu", new Class<?>[0]);
                    call(activity, "updateBackgroundMenu", new Class<?>[0]);
                    call(activity, "updateScalePaletteMenu", new Class<?>[0]);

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
                        call(activity, "openFiles", new Class[]{java.util.List.class},
                                java.util.Collections.emptyList());
                        Field pressure = field(SpectrogramMemory.class, "pressure");
                        boolean previous = pressure.getBoolean(null);
                        try {
                            SpectrogramMemory.reset();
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
}
