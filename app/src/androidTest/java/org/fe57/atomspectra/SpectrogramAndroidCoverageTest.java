package org.fe57.atomspectra;

import android.app.Dialog;
import android.content.Context;
import android.content.ContextWrapper;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorManager;
import android.location.Location;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.inspector.WindowInspector;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.RadioButton;
import android.widget.TextView;

import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;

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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

public class SpectrogramAndroidCoverageTest {
    private final Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();

    @Test public void unknownMenuItemBelowChannelIdsPreservesTheCurrentScale() {
        try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            screen.onActivity(a -> {
                SpectrogramUIViewState state = SpectrogramUIViewState.instance;
                int portrait = state.cbinPortrait, landscape = state.cbinLandscape;
                android.view.Menu menu = new android.widget.PopupMenu(a, a.findViewById(R.id.viewSpectrogram)).getMenu();
                assertFalse(a.onOptionsItemSelected(menu.add(0, 999, 0, "Other")));
                assertEquals(portrait, state.cbinPortrait);
                assertEquals(landscape, state.cbinLandscape);
                assertFalse(a.isFinishing());
            });
        }
    }

    @Test public void incompleteHandlePairsClearBothPreviewCurves() {
        AtomSpectraSpectrogramData.instance.clear();
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        boolean visible = state.previewVisible;
        try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            screen.onActivity(a -> {
                AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                AtomSpectraSpectrogramPreviewView preview = a.findViewById(R.id.viewSpectrogramPreview);
                AtomSpectraSpectrogramView.SelectionBound zero = AtomSpectraSpectrogramView.SelectionBound.zeroIndex();
                AtomSpectraSpectrogramData.Snapshot page = plot.getSnapshot();
                assertEquals(0, page.rowCount());
                state.previewVisible = true;
                try {
                    Field bg = field(AtomSpectraSpectrogramPreviewView.class, "background");
                    Field fg = field(AtomSpectraSpectrogramPreviewView.class, "foreground");
                    for (int missing = 0; missing < 4; missing++) {
                        state.setSelection(missing == 0 ? null : zero, missing == 1 ? null : zero,
                                missing == 2 ? null : zero, missing == 3 ? null : zero);
                        plot.renderSpectrogram(page, state, false);
                        preview.setSpectra(new double[]{1, 2}, new double[]{3, 4}, null, null);
                        assertNotNull(bg.get(preview));
                        assertNotNull(fg.get(preview));
                        call(a, "syncRegionsToPreview", new Class<?>[0]);
                        assertNull(bg.get(preview));
                        assertNull(fg.get(preview));
                    }
                } catch (ReflectiveOperationException e) {
                    throw new AssertionError(e);
                } finally {
                    state.clearSelection();
                    state.previewVisible = visible;
                    plot.renderSpectrogram(page, state, false);
                }
            });
        } finally {
            state.previewVisible = visible;
            state.clearSelection();
        }
    }

    @Test public void rowMapperCoversOptionalFieldsAndValidation() throws Exception {
        new AswfRowMapper();
        double[] calibration = {0, 1};
        Location location = new Location("gps");
        location.setLatitude(51.5);
        location.setLongitude(12.75);
        location.setTime(1700000000000L);
        location.setAccuracy(3);
        location.setAltitude(100);
        location.setSpeed(2);
        if (android.os.Build.VERSION.SDK_INT >= 26) location.setSpeedAccuracyMetersPerSecond(0.1f);
        Map<Integer, byte[]> fields = AswfRowMapper.fields(new long[]{1000, 4}, 1,
                calibration, SensitivityProfile.NANO8, location, 1013.25f, 22);
        for (int tag : new int[]{1, 2, 3, 11, 12, 13, 14, 15, 16, 17, 18, 20})
            assertTrue("missing tag " + tag, fields.containsKey(tag));

        assertEquals(android.os.Build.VERSION.SDK_INT >= 26, fields.containsKey(19));

        // Invalid coordinates drop the whole location, but keep independent readings.
        Location invalid = new Location("gps");
        invalid.setLatitude(Double.NaN);
        invalid.setLongitude(0);
        invalid.setTime(0);
        invalid.setAccuracy(-1);
        invalid.setSpeed(Float.NaN);
        invalid.setProvider("network");
        Map<Integer, byte[]> noPosition = AswfRowMapper.fields(new long[]{2}, 2,
                calibration, SensitivityProfile.NANO8, invalid, Float.NaN, null);
        assertFalse(noPosition.containsKey(1));
        assertFalse(noPosition.containsKey(14));
        assertFalse(noPosition.containsKey(17));
        assertFalse(noPosition.containsKey(18));
        assertTrue(noPosition.containsKey(2));

        // Measured zero dose still has a finite tag; errors are omitted when not valid.
        Map<Integer, byte[]> zero = AswfRowMapper.fields(new long[]{0}, 1,
                calibration, SensitivityProfile.NANO8, null, 0, 0);
        assertTrue(zero.containsKey(2));
        assertFalse(zero.containsKey(11));
        assertFalse(zero.containsKey(18));

        // Speed accuracy and other optional attributes are individually guarded.
        Location partial = new Location("other");
        partial.setLatitude(-10);
        partial.setLongitude(20);
        partial.setTime(Long.MAX_VALUE / 2);
        partial.setAccuracy(Float.NaN);
        partial.setAltitude(Double.POSITIVE_INFINITY);
        partial.setSpeed(3);
        if (android.os.Build.VERSION.SDK_INT >= 26) partial.setSpeedAccuracyMetersPerSecond(-1);
        partial.setProvider("network");
        Map<Integer, byte[]> partialFields = AswfRowMapper.fields(new long[]{1}, 1,
                calibration, new SensitivityProfile(), partial, -1, 5);
        assertTrue(partialFields.containsKey(1));
        assertFalse(partialFields.containsKey(14));
        assertFalse(partialFields.containsKey(15));
        assertFalse(partialFields.containsKey(16));
        assertTrue(partialFields.containsKey(17));
        assertFalse(partialFields.containsKey(19));
        assertEquals(2, partialFields.get(20)[0]);
        assertFalse(partialFields.containsKey(2));
        assertTrue(partialFields.containsKey(3));

        Location emptyProvider = new Location("");
        emptyProvider.setLatitude(0);
        emptyProvider.setLongitude(0);
        emptyProvider.setProvider("");
        Map<Integer, byte[]> providerless = AswfRowMapper.fields(new long[]{1}, 1,
                calibration, SensitivityProfile.NANO8, emptyProvider, 1013.25f, null);
        assertFalse(providerless.containsKey(20));
        emptyProvider.setProvider(null);
        assertFalse(AswfRowMapper.fields(new long[]{1}, 1,
                calibration, SensitivityProfile.NANO8, emptyProvider, 1013.25f, null).containsKey(20));

        requireApi26SpeedAccuracy(partial);
    }

    private static void requireApi26SpeedAccuracy(Location location) {
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            location.setSpeedAccuracyMetersPerSecond(0.25f);
            Map<Integer, byte[]> updated = AswfRowMapper.fields(new long[]{1}, 1,
                    new double[]{0, 1}, SensitivityProfile.NANO8, location, 1013.25f, null);
            assertTrue(updated.containsKey(19));
        }
    }

    @Test public void recordingPressureHandlesMissingSensorAndEventLifetimes() throws Exception {
        Context noSensor = new ContextWrapper(app) {
            @Override public Object getSystemService(String name) {
                return SENSOR_SERVICE.equals(name) ? null : super.getSystemService(name);
            }
        };
        RecordingPressure missing = new RecordingPressure(noSensor);
        missing.start();
        assertEquals(Float.NaN, missing.current(), 0);
        missing.stop();
        missing.onAccuracyChanged(null, 0);

        RecordingPressure pressure = new RecordingPressure(app);
        Field registered = RecordingPressure.class.getDeclaredField("registered");
        registered.setAccessible(true);
        Field timestamp = RecordingPressure.class.getDeclaredField("timestamp");
        timestamp.setAccessible(true);
        Field value = RecordingPressure.class.getDeclaredField("value");
        value.setAccessible(true);
        pressure.start();
        pressure.start();
        pressure.stop();
        assertFalse(registered.getBoolean(pressure));
        registered.setBoolean(pressure, true);
        pressure.start(); // already registered
        assertEquals(Float.NaN, pressure.current(), 0);
        timestamp.setLong(pressure, 0);
        assertEquals(Float.NaN, pressure.current(), 0);
        timestamp.setLong(pressure, SystemClock.elapsedRealtime());
        value.setFloat(pressure, 1013.5f);
        assertEquals(1013.5f, pressure.current(), 0.001f);
        timestamp.setLong(pressure, SystemClock.elapsedRealtime() + 120000);
        assertEquals(Float.NaN, pressure.current(), 0);
        timestamp.setLong(pressure, SystemClock.elapsedRealtime() - 120000);
        assertEquals(Float.NaN, pressure.current(), 0);

        Constructor<SensorEvent> ctor = SensorEvent.class.getDeclaredConstructor(int.class);
        ctor.setAccessible(true);
        SensorEvent event = ctor.newInstance(1);
        event.values[0] = 1000.25f;
        event.timestamp = SystemClock.elapsedRealtime() * 1000000L;
        pressure.onSensorChanged(event);
        assertEquals(1000.25f, pressure.current(), 0.01f);

        SensorManager manager = (SensorManager) app.getSystemService(Context.SENSOR_SERVICE);
        if (manager != null && manager.getDefaultSensor(Sensor.TYPE_PRESSURE) != null) {
            pressure.stop();
            pressure.start();
            assertTrue(registered.getBoolean(pressure));
            pressure.stop();
        }
    }

    @Test public void comparisonViewButtonsPickerAndMeasurePaths() throws Exception {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            SpectrogramComparison view = new SpectrogramComparison(app, null);
            view.layout(0, 0, 600, 100);
            for (SpectrogramComparison.Mode mode : SpectrogramComparison.Mode.values())
                assertNotNull(view.button(mode));
            assertThrows(IllegalArgumentException.class, () -> view.button(null));
            AtomicInteger changes = new AtomicInteger();
            view.bind(SpectrogramComparison.Mode.OVERLAY, mode -> changes.incrementAndGet());
            view.button(SpectrogramComparison.Mode.DIFFERENCE).performClick();
            assertEquals(1, changes.get());
            view.select(SpectrogramComparison.Mode.DIFFERENCE);
            assertEquals(1, changes.get());
            view.select(SpectrogramComparison.Mode.SLICE);
            view.select(SpectrogramComparison.Mode.BACKGROUND);
            view.select(SpectrogramComparison.Mode.OVERLAY);
            assertEquals(1, changes.get());
            view.measure(View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY));
            assertEquals(View.VISIBLE, view.getChildAt(4).getVisibility());
            for (int i = 0; i < 4; i++) assertEquals(View.GONE, view.getChildAt(i).getVisibility());
            view.measure(View.MeasureSpec.makeMeasureSpec(2000, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY));
            for (int i = 0; i < 4; i++) assertEquals(View.VISIBLE, view.getChildAt(i).getVisibility());
            view.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                    View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.UNSPECIFIED));
        });
    }

    @Test public void compareStateDefaultsAndInvalidArgumentsAreCovered() {
        SpectrogramComparison.Mode explicit = SpectrogramComparison.Mode.DIFFERENCE;
        SpectrogramCompareDialog.State background = new SpectrogramCompareDialog.State(
                null, new SpectrogramEventFrame.Interval(0, 1, 0, 0), null, null, null);
        assertEquals(SpectrogramComparison.Mode.OVERLAY, background.mode);
        SpectrogramCompareDialog.State noBackground = new SpectrogramCompareDialog.State(
                null, null, new SpectrogramEventFrame.Interval(0, 1, 0, 0), null, explicit);
        assertEquals(SpectrogramComparison.Mode.SLICE, noBackground.mode);
        SpectrogramCompareDialog.State withBackgroundMode = new SpectrogramCompareDialog.State(
                null, new SpectrogramEventFrame.Interval(0, 1, 0, 0), null, null, explicit);
        assertEquals(explicit, withBackgroundMode.mode);
    }

    @Test public void bandDialogGuardsNullOrEmptyInputs() {
        SpectrogramBandDialog.show(null, null, null);
        SpectrogramBandDialog.show(null, null, new SpectrogramChartsView(null));
        AtomSpectraSpectrogramData.Snapshot empty = new AtomSpectraSpectrogramData().takeSnapshot();
        SpectrogramBandDialog.show(null, empty, null);
    }

    @Test public void chartHelpersCoverSelectionUnitsAndFractionBranches() {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        int oldMask = state.chartMask;
        try {
            state.chartMask = 0;
            assertEquals(app.getString(R.string.side_hidden), SpectrogramChartsView.selectionLabel(app));
            state.chartMask = (1 << SpectrogramChartsView.ALL) | (1 << SpectrogramChartsView.PEAK);
            assertFalse(SpectrogramChartsView.selectionLabel(app).isEmpty());
            assertEquals(0, SpectrogramChartsView.limit(0));
            assertEquals((1 << SpectrogramChartsView.ALL) | (1 << SpectrogramChartsView.PEAK),
                    SpectrogramChartsView.limit(-1));
            for (int type = 0; type <= 7; type++)
                assertEquals(SpectrogramChartsView.isRate(type),
                        type == SpectrogramChartsView.ALL || type == SpectrogramChartsView.PEAK
                                || type == SpectrogramChartsView.BAND || type == SpectrogramChartsView.DOSE
                                || type == SpectrogramChartsView.COMP);
            assertEquals("GPS", SpectrogramChartsView.provider(app, 1));
            assertEquals(app.getString(R.string.spg_network), SpectrogramChartsView.provider(app, 2));
            assertTrue(SpectrogramChartsView.provider(app, 7).contains("7"));
            assertEquals(0, SpectrogramChartsView.fraction(SpectrogramChartsView.ALL, 0, 0, 0, "lin"), 0);
            assertEquals(.5, SpectrogramChartsView.fraction(SpectrogramChartsView.ALL, 1, 0, 0, "lin"), 0);
            assertEquals(-.5, SpectrogramChartsView.fraction(SpectrogramChartsView.ALL, -1, 0, 2, "log"), 0);
            assertEquals(0, SpectrogramChartsView.fraction(SpectrogramChartsView.ALT, .5, 0, 1, "log"), .5);
            assertEquals(Math.log(256) / Math.log(256),
                    SpectrogramChartsView.fraction(SpectrogramChartsView.ALL, 1, 0, 1,
                            AtomSpectraSpectrogramView.SCALE_LOG), 1e-12);
            assertEquals(.5, SpectrogramChartsView.fraction(SpectrogramChartsView.ALL, .25, 0, 1,
                    AtomSpectraSpectrogramView.SCALE_SQRT), 0);
            assertEquals(.25, SpectrogramChartsView.fraction(SpectrogramChartsView.ALL, .25, 0, 1, "lin"), 0);
        } finally {
            state.chartMask = oldMask;
        }
        assertEquals("1.5", SpectrogramColors.number(1.5));
        assertTrue(SpectrogramColors.validInput("12.34"));
        assertTrue(SpectrogramColors.validInput("12,34"));
        assertTrue(SpectrogramColors.validInput(""));
        assertFalse(SpectrogramColors.validInput("x"));
    }

    @Test public void selectionPreviewReadSelectionAndRateEdges() throws Exception {
        SpectrogramSelectionPreview preview = new SpectrogramSelectionPreview();
        assertFalse(preview.loading());
        preview.cancel();
        SpectrogramSelectionPreview.Read read = new SpectrogramSelectionPreview.Read();
        SpectrogramArchive archive = new SpectrogramArchive();
        SpectrogramArchive.Range one = new SpectrogramArchive.Range("r", 0, 1,
                java.util.Collections.emptyList());
        assertNull(read.select(archive, null));
        CancellationToken token = read.select(archive, one);
        assertNotNull(token);
        assertSame(token, read.select(archive, one));
        CancellationToken next = read.select(archive, new SpectrogramArchive.Range("r", 0, 2,
                java.util.Collections.emptyList()));
        assertTrue(token.isCancelled());
        assertNotNull(next);
        read.cancel();
        assertTrue(next.isCancelled());

        SpectrogramRangeExporter.Sum sum = new SpectrogramRangeExporter.Sum();
        sum.counts = new long[]{1, 2, 3};
        sum.micros = 1000000;
        assertArrayEquals(new double[]{1, 2, 3}, SpectrogramSelectionPreview.rates(sum, false), 0);
        assertArrayEquals(new double[]{1, 2, 0}, SpectrogramSelectionPreview.rates(sum, true), 0);
        sum.counts = new long[]{5};
        assertArrayEquals(new double[]{5}, SpectrogramSelectionPreview.rates(sum, true), 0);
        assertNull(SpectrogramSelectionPreview.rates(null, false));
        java.lang.reflect.Method key = SpectrogramSelectionPreview.class.getDeclaredMethod(
                "key", SpectrogramArchive.Range.class);
        key.setAccessible(true);
        assertEquals("", key.invoke(null, (Object) null));
        assertEquals("r/0/1", key.invoke(null, one));
        preview.close();
    }

    @Test public void previewReplacementShowsUpdatingThenReportsUnavailableForEmptySelection() throws Exception {
        android.app.Instrumentation test = InstrumentationRegistry.getInstrumentation();
        SpectrogramSelectionPreview preview = new SpectrogramSelectionPreview();
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch updating = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch unavailable = new java.util.concurrent.CountDownLatch(1);
        try (androidx.test.core.app.ActivityScenario<AtomSpectraSpectrogram> screen =
                     androidx.test.core.app.ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            preview.worker.execute(() -> {
                try { release.await(); }
                catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
            });
            screen.onActivity(a -> {
                AtomSpectraSpectrogramPreviewView view = new AtomSpectraSpectrogramPreviewView(a) {
                    @Override void showUpdating(String message) {
                        super.showUpdating(message);
                        if (message.equals(a.getString(R.string.spv_updating))) updating.countDown();
                    }
                    @Override void showStatus(String message) {
                        super.showStatus(message);
                        if (message.equals(a.getString(R.string.spg_preview_unavailable))) unavailable.countDown();
                    }
                };
                a.addContentView(view, new android.view.ViewGroup.LayoutParams(400, 200));
                preview.load(a, view, new SpectrogramArchive(), null, null);
                assertTrue(preview.loading());
                preview.cancel();
                assertFalse(preview.loading());
                preview.load(a, view, new SpectrogramArchive(), null, null);
                preview.load(a, view, new SpectrogramArchive(), null, null);
                assertTrue(preview.loading());
            });
            assertTrue(updating.await(5, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(1, unavailable.getCount());
            release.countDown();
            assertTrue(unavailable.await(5, java.util.concurrent.TimeUnit.SECONDS));
            screen.onActivity(a -> assertFalse(preview.loading()));
        } finally {
            release.countDown();
            test.runOnMainSync(preview::close);
            assertTrue(preview.worker.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS));
        }
    }

    @Test public void directTreeAndDocumentKeyRejectInvalidContentUris() throws Exception {
        assertFalse(SpectrogramDirect.localTree(android.net.Uri.parse(
                "content://com.android.externalstorage.documents/tree")));
        assertFalse(SpectrogramDirect.localTree(android.net.Uri.parse(
                "content://com.android.externalstorage.documents/")));
        java.lang.reflect.Method key = SpectrogramDirect.class.getDeclaredMethod(
                "documentKey", android.net.Uri.class);
        key.setAccessible(true);
        android.net.Uri nonDocument = android.net.Uri.parse("content://authority");
        assertSame(nonDocument, key.invoke(null, nonDocument));
        android.net.Uri valid = android.net.Uri.parse(
                "content://com.android.externalstorage.documents/tree/primary%3ADocs");
        assertEquals(valid, key.invoke(null, valid));
        android.net.Uri child = android.provider.DocumentsContract.buildDocumentUriUsingTree(
                valid, "primary:Docs/recording.aswf");
        assertEquals(android.provider.DocumentsContract.buildDocumentUri(
                valid.getAuthority(), "primary:Docs/recording.aswf"), key.invoke(null, child));

        android.content.SharedPreferences direct = app.getSharedPreferences("aswf-direct", Context.MODE_PRIVATE);
        String name = "coverage-selected.aswf";
        boolean had = direct.contains(name);
        String old = direct.getString(name, null);
        try {
            android.net.Uri uri = android.net.Uri.parse("content://coverage/picker");
            assertTrue(direct.edit().putString(name, uri.toString()).commit());
            File resolved = SpectrogramDirect.selected(app, uri);
            assertNotNull(resolved);
            assertEquals(name, resolved.getName());
        } finally {
            android.content.SharedPreferences.Editor editor = direct.edit();
            if (had) editor.putString(name, old);
            else editor.remove(name);
            editor.commit();
        }
    }

    @Test public void blockSumsStatsMissingFileAndIdentityFailure() throws Exception {
        File missing = new File(app.getCacheDir(), "missing-blocks-" + System.nanoTime());
        SpectrogramArchive.Part absent = new SpectrogramArchive.Part(missing, "d", 8, 10);
        assertNull(SpectrogramBlockSums.forFile(absent, 2, 1000000));

        File file = new File(app.getCacheDir(), "empty-blocks-" + System.nanoTime());
        assertTrue(file.createNewFile());
        SpectrogramArchive.Part part = new SpectrogramArchive.Part(file, "d", 8, 10);
        SpectrogramBlockSums sums = SpectrogramBlockSums.forFile(part, 2, 1000000);
        assertNotNull(sums);
        assertTrue(sums.current(part));
        java.lang.reflect.Field length = SpectrogramBlockSums.class.getDeclaredField("length");
        length.setAccessible(true);
        length.setLong(sums, 0);
        java.lang.reflect.Field modified = SpectrogramBlockSums.class.getDeclaredField("modified");
        modified.setAccessible(true);
        modified.setLong(sums, 0);
        assertTrue(file.delete());
        assertFalse(sums.current(part));
    }

    @Test public void dialogNumberParsingAndFormattingRejectExtremes() {
        EditText field = new EditText(app);
        field.setText("1,25");
        assertEquals(1.25, SpectrogramDialogs.decimal(field), 0);
        field.setText(" 2\u066b5 ");
        assertEquals(2.5, SpectrogramDialogs.decimal(field), 0);
        field.setText("1e9999");
        assertThrows(NumberFormatException.class, () -> SpectrogramDialogs.decimal(field));
        field.setText("1e-9999");
        assertThrows(NumberFormatException.class, () -> SpectrogramDialogs.decimal(field));
        assertEquals("1.5", SpectrogramDialogs.editableNumber(1.5));
        assertEquals("100", SpectrogramDialogs.editableNumber(1e2));
        SpectrogramDialogs.numberInput(field, android.text.InputType.TYPE_CLASS_NUMBER);
        assertEquals(1, field.getMaxLines());
        if (android.os.Build.VERSION.SDK_INT >= 29) assertTrue(field.isSingleLine());
    }

    @Test public void searchStateNavigationAndRoutingCoverNullAndBounds() throws Exception {
        SpectrogramSearchDialog.State state = new SpectrogramSearchDialog.State();
        assertEquals(0, state.count());
        assertNull(state.current());
        assertNull(state.move(1));
        SpectrogramEvents events = new SpectrogramEvents(java.util.Collections.emptyList(), 10);
        state.setRoute(events, 0, null);
        assertEquals(0, state.count());
        assertNull(state.current());
        assertNull(state.move(-1));
        assertNull(state.move(1));
        SpectrogramEventFrame.Interval range = new SpectrogramEventFrame.Interval(0, 2, 0, 0);
        SpectrogramEventSearch.Hit hit = new SpectrogramEventSearch.Hit(range, range, range,
                false, false, 1, 1, 2, 0, 1, 2, 1, 0, 0, null);
        SpectrogramEvents found = new SpectrogramEvents(java.util.Collections.singletonList(hit), 10);
        state.setRoute(found, 0, hit);
        assertEquals(1, state.count());
        assertSame(hit, state.current());
        assertNull(state.move(-1));
        assertNull(state.move(1));
        assertSame(hit, state.move(0));
        state.setRoute(found, 1, hit);
        assertEquals(1, state.count());
        state.setRoute(found, 2, hit);
        assertEquals(0, state.count());
        assertNull(state.current());
    }

    private static Object call(Object target, String name, Class<?>[] types, Object... args)
            throws ReflectiveOperationException {
        Method method = target.getClass().getDeclaredMethod(name, types);
        method.setAccessible(true);
        return method.invoke(target, args);
    }

    private static Field field(Class<?> owner, String name) throws ReflectiveOperationException {
        Field result = owner.getDeclaredField(name);
        result.setAccessible(true);
        return result;
    }

    private static ExecutorService staticWorker(Class<?> owner, String name)
            throws ReflectiveOperationException {
        return (ExecutorService) field(owner, name).get(null);
    }

    private static void awaitStaticWorker(Class<?> owner, String name) throws Exception {
        staticWorker(owner, name).submit(() -> {}).get(5, TimeUnit.SECONDS);
    }

    private static void flushMainLooper() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {});
    }

    private static void collect(View view, Class<?> type, List<View> result) {
        if (type.isInstance(view)) result.add(view);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) collect(group.getChildAt(i), type, result);
        }
    }

    private static View visibleCheckBoxRoot() {
        AtomicReference<View> found = new AtomicReference<>();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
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

    private static View visibleRadioRoot(int radioCount) {
        AtomicReference<View> found = new AtomicReference<>();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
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

    private static TextView findClickableText(View root, String text) {
        List<View> views = new ArrayList<>();
        collect(root, TextView.class, views);
        for (View view : views) {
            TextView label = (TextView) view;
            if (text.contentEquals(label.getText()) && label.isClickable() && label.hasOnClickListeners())
                return label;
        }
        return null;
    }

    private static Button findButton(View root, String text) {
        List<View> views = new ArrayList<>();
        collect(root, Button.class, views);
        for (View view : views)
            if (view instanceof Button && text.contentEquals(((Button) view).getText()))
                return (Button) view;
        return null;
    }

    private static View visibleSearchOptionsRoot() {
        AtomicReference<View> found = new AtomicReference<>();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            for (View root : WindowInspector.getGlobalWindowViews()) {
                if (!root.isShown() || root.getWindowToken() == null) continue;
                if (root.findViewById(R.id.searchBursts) != null) {
                    found.set(root);
                    return;
                }
            }
        });
        return found.get();
    }

    private static View findVisibleClickableText(String text) {
        AtomicReference<View> found = new AtomicReference<>();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            for (View root : WindowInspector.getGlobalWindowViews()) {
                if (!root.isShown() || root.getWindowToken() == null) continue;
                TextView hit = findClickableText(root, text);
                if (hit != null) {
                    found.set(hit);
                    return;
                }
            }
        });
        return found.get();
    }

    private static boolean hasVisibleTextContaining(String text) {
        AtomicReference<Boolean> found = new AtomicReference<>(false);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            for (View root : WindowInspector.getGlobalWindowViews()) {
                if (!root.isShown() || root.getWindowToken() == null) continue;
                List<View> views = new ArrayList<>();
                collect(root, TextView.class, views);
                for (View view : views) {
                    if (((TextView) view).getText().toString().contains(text)) {
                        found.set(true);
                        return;
                    }
                }
            }
        });
        return found.get();
    }

    private Map<String, ?> savePreferences() {
        return PrefHelper.getASSharedPreferences(app).getAll();
    }

    private void restorePreferences(Map<String, ?> saved) {
        android.content.SharedPreferences preferences = PrefHelper.getASSharedPreferences(app);
        android.content.SharedPreferences.Editor editor = preferences.edit().clear();
        for (Map.Entry<String, ?> entry : saved.entrySet()) {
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
    }

    private static void deleteQuietly(File file) {
        if (file != null && file.exists()) file.delete();
    }

    private File writeCoverageRecording(String name) throws Exception {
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
    @Test public void chartsRefreshHandlesTelemetryCancelAndStaleCallbacks() throws Exception {
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        Map<String, ?> savedPreferences = savePreferences();
        SpectrogramBand oldBand = state.band;
        int oldMask = state.chartMask;
        boolean oldFromZero = state.chartsFromZero;
        SpectrogramComparison.Mode oldComparison = state.comparison;
        File missing = new File(app.getCacheDir(), "missing-band-" + System.nanoTime());
        data.clear();
        data.setLimit(AtomSpectraSpectrogramData.MAX_ROWS);
        try {
            data.addWindowSegment(android.net.Uri.fromFile(missing), 8, 0, "A");
            data.addDelta(new long[]{10, 20}, 1, 1000, new double[]{0, 1}, RowTelemetry.EMPTY);
            final AtomSpectraSpectrogramView[] plotHolder = new AtomSpectraSpectrogramView[1];
            final SpectrogramChartsView[] chartsHolder = new SpectrogramChartsView[1];
            final SpectrogramFrame[] frameHolder = new SpectrogramFrame[1];
            final AtomSpectraSpectrogramView.VirtualRowMeta[] metaHolder =
                    new AtomSpectraSpectrogramView.VirtualRowMeta[1];
            try (ActivityScenario<AtomSpectraSpectrogram> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(activity -> {
                    state.band = SpectrogramBand.FULL;
                    AtomSpectraSpectrogramView plot = activity.findViewById(R.id.viewSpectrogram);
                    plotHolder[0] = plot;
                    assertNotNull(plot.getSnapshot());
                    SpectrogramBandDialog.show(activity, plot.getSnapshot(), plot.rates().charts);
                });
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                View bandRoot = visibleRadioRoot(2);
                InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                    List<View> radios = new ArrayList<>();
                    collect(bandRoot, RadioButton.class, radios);
                    ((RadioButton) radios.get(1)).setChecked(true);
                    Button apply = findButton(bandRoot,
                            bandRoot.getContext().getString(R.string.spg_band_apply));
                    assertNotNull(apply);
                    apply.performClick();
                });
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                assertTrue("Energy band was not applied", state.band.energy);

                screen.onActivity(activity -> {
                    try {
                        SpectrogramChartsView charts = plotHolder[0].rates().charts;
                        chartsHolder[0] = charts;
                        frameHolder[0] = new SpectrogramFrame(plotHolder[0].getSnapshot(), 1, 1);
                        Constructor<?> ctor = AtomSpectraSpectrogramView.VirtualRowMeta.class
                                .getDeclaredConstructor(int.class, int.class);
                        ctor.setAccessible(true);
                        metaHolder[0] = (AtomSpectraSpectrogramView.VirtualRowMeta) ctor.newInstance(0, 0);
                        AtomSpectraSpectrogramData.SegmentData segment =
                                plotHolder[0].getSnapshot().getSegments().get(0);
                        assertSame(RowTelemetry.EMPTY, segment.getTelemetry(0));
                        for (int type : new int[]{SpectrogramChartsView.ALT,
                                SpectrogramChartsView.SPEED, SpectrogramChartsView.PRESS}) {
                            assertTrue(Double.isNaN(charts.value(type, frameHolder[0], metaHolder[0])));
                        }

                        Field pendingField = field(SpectrogramChartsView.class, "pending");
                        Field pageField = field(SpectrogramChartsView.class, "page");
                        CancellationToken releasing = new CancellationToken();
                        pendingField.set(charts, releasing);
                        pageField.set(charts, plotHolder[0].getSnapshot());
                        charts.releasePage();
                        assertTrue(releasing.isCancelled());
                        assertNull(pendingField.get(charts));
                        assertNull(pageField.get(charts));
                    } catch (ReflectiveOperationException e) {
                        throw new AssertionError(e);
                    }
                });

                Field pendingField = field(SpectrogramChartsView.class, "pending");
                Field pageField = field(SpectrogramChartsView.class, "page");
                Field requestedField = field(SpectrogramChartsView.class, "requested");
                ExecutorService executor = staticWorker(SpectrogramChartsView.class, "worker");

                final CountDownLatch gate1 = new CountDownLatch(1);
                final CancellationToken[] preToken = new CancellationToken[1];
                screen.onActivity(activity -> {
                    try {
                        SpectrogramChartsView charts = chartsHolder[0];
                        pageField.set(charts, null);
                        requestedField.set(charts, null);
                        pendingField.set(charts, null);
                        executor.execute(() -> {
                            try { gate1.await(5, TimeUnit.SECONDS); }
                            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                        });
                        preToken[0] = new CancellationToken();
                        pendingField.set(charts, preToken[0]);
                        charts.value(SpectrogramChartsView.BAND, frameHolder[0], metaHolder[0]);
                    } catch (ReflectiveOperationException e) {
                        throw new AssertionError(e);
                    }
                });
                assertTrue("Previous refresh must be cancelled", preToken[0].isCancelled());
                gate1.countDown();
                awaitStaticWorker(SpectrogramChartsView.class, "worker");
                flushMainLooper();
                assertNull("Completed refresh must clear pending", pendingField.get(chartsHolder[0]));

                final CountDownLatch gate2 = new CountDownLatch(1);
                final CancellationToken[] replacement = new CancellationToken[1];
                screen.onActivity(activity -> {
                    try {
                        SpectrogramChartsView charts = chartsHolder[0];
                        pageField.set(charts, null);
                        requestedField.set(charts, null);
                        pendingField.set(charts, null);
                        executor.execute(() -> {
                            try { gate2.await(5, TimeUnit.SECONDS); }
                            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                        });
                        charts.value(SpectrogramChartsView.BAND, frameHolder[0], metaHolder[0]);
                        replacement[0] = new CancellationToken();
                        pendingField.set(charts, replacement[0]);
                    } catch (ReflectiveOperationException e) {
                        throw new AssertionError(e);
                    }
                });
                gate2.countDown();
                awaitStaticWorker(SpectrogramChartsView.class, "worker");
                flushMainLooper();
                assertSame("Stale refresh must not clear a replacement", replacement[0],
                        pendingField.get(chartsHolder[0]));

                final CountDownLatch gate3 = new CountDownLatch(1);
                screen.onActivity(activity -> {
                    try {
                        SpectrogramChartsView charts = chartsHolder[0];
                        pageField.set(charts, null);
                        requestedField.set(charts, null);
                        pendingField.set(charts, null);
                        executor.execute(() -> {
                            try { gate3.await(5, TimeUnit.SECONDS); }
                            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                        });
                        charts.value(SpectrogramChartsView.BAND, frameHolder[0], metaHolder[0]);
                        charts.releasePage();
                    } catch (ReflectiveOperationException e) {
                        throw new AssertionError(e);
                    }
                });
                gate3.countDown();
                awaitStaticWorker(SpectrogramChartsView.class, "worker");
                flushMainLooper();
                assertNull("Cancelled refresh must stay released", pendingField.get(chartsHolder[0]));
            }
        } finally {
            data.clear();
            data.setLimit(AtomSpectraSpectrogramData.MAX_ROWS);
            restorePreferences(savedPreferences);
            state.loadFromPreferences(PrefHelper.getASSharedPreferences(app));
            state.band = oldBand;
            state.chartMask = oldMask;
            state.chartsFromZero = oldFromZero;
            state.comparison = oldComparison;
            deleteQuietly(missing);
        }
    }
    @Test public void chartsChooserKeepsMaskWithoutBandEditCallback() throws Exception {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        Map<String, ?> savedPreferences = savePreferences();
        SpectrogramBand oldBand = state.band;
        int oldMask = state.chartMask;
        boolean oldFromZero = state.chartsFromZero;
        SpectrogramComparison.Mode oldComparison = state.comparison;
        try {
            final AtomicInteger edits = new AtomicInteger();
            try (ActivityScenario<AtomSpectraSpectrogram> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(activity -> {
                    AtomSpectraSpectrogramView plot = activity.findViewById(R.id.viewSpectrogram);
                    state.chartMask = 1 << SpectrogramChartsView.DOSE;
                    state.chartsFromZero = true;
                    plot.rates().charts.choose(activity, edits::incrementAndGet);
                });
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                View root = visibleCheckBoxRoot();
                String doneLabel = root.getContext().getString(R.string.water_done);
                InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                    TextView done = findClickableText(root, doneLabel);
                    assertNotNull(done);
                    done.performClick();
                });
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                assertEquals(0, edits.get());
                assertEquals(1 << SpectrogramChartsView.DOSE, state.chartMask);
            }
        } finally {
            restorePreferences(savedPreferences);
            state.loadFromPreferences(PrefHelper.getASSharedPreferences(app));
            state.band = oldBand;
            state.chartMask = oldMask;
            state.chartsFromZero = oldFromZero;
            state.comparison = oldComparison;
        }
    }

    @Test public void comparisonOfNarrowPartDoesNotInheritAnEmptyChannelRange() throws Exception {
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        Map<String, ?> saved = savePreferences();
        File narrow = writeCoverageRecording("comparison-narrow");
        File wide = new File(app.getCacheDir(), "comparison-wide-" + System.nanoTime() + ".aswf");
        AtomicReference<SpectrogramCompareDialog> opened = new AtomicReference<>();
        data.clear();
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(wide.getPath(), 8192)) {
                writer.write(aswf8.Spectrum.of(17000000010000000L, 1000000, 1, 0, 255, new long[8192],
                        new double[]{0, 1}, java.util.Collections.emptyMap()));
                writer.complete();
            }
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(narrow, 8, new CancellationToken()));
            archive.append(new SpectrogramArchive.Part(wide, 8, new CancellationToken()));
            data.replace(archive.window(0, 2, new CancellationToken(), ignored -> {}), archive, 0);
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                try {
                    screen.onActivity(a -> {
                        try {
                            call(a, "changeChannels", new Class<?>[]{int.class, int.class}, 1, 256);
                        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
                    });
                    java.util.concurrent.CountDownLatch panned = new java.util.concurrent.CountDownLatch(1);
                    screen.onActivity(a -> {
                        AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                        plot.postOnAnimation(new Runnable() {
                            @Override public void run() {
                                if (plot.getVisibleStartChannel() >= 8) panned.countDown();
                                else if (plot.isAttachedToWindow()) plot.postOnAnimation(this);
                            }
                        });
                    });
                    assertTrue("The chart must be panned past the narrow part", panned.await(10, TimeUnit.SECONDS));
                    screen.onActivity(a -> {
                        SpectrogramEventFrame.Interval first = new SpectrogramEventFrame.Interval(0, 0, 0, 0);
                        opened.set(new SpectrogramCompareDialog(a, archive,
                                new SpectrogramCompareDialog.State(archive, null, first, null, null), null));
                        opened.get().show();
                    });
                    awaitStaticWorker(SpectrogramCompareDialog.class, "WORKER");
                    flushMainLooper();
                    screen.onActivity(a -> {
                        try {
                            SpectrogramCompareDialog dialog = opened.get();
                            assertTrue(dialog.visible());
                            assertEquals(-1, dialog.state.zoomFirst);
                            assertEquals(0, dialog.state.zoomWidth);
                            AtomSpectraSpectrogramPreviewView curves = (AtomSpectraSpectrogramPreviewView)
                                    field(SpectrogramCompareDialog.class, "curves").get(dialog);
                            assertEquals(-1, curves.zoomFirst());
                            assertEquals(8, curves.zoomWidth());
                            assertArrayEquals(new double[]{10, 0, 0, 0, 0, 0, 0, 0},
                                    (double[]) field(AtomSpectraSpectrogramPreviewView.class, "foreground").get(curves), 0);
                        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
                    });
                } finally {
                    screen.onActivity(a -> { if (opened.get() != null) opened.get().close(); });
                }
            }
        } finally {
            data.clear();
            restorePreferences(saved);
            state.loadFromPreferences(PrefHelper.getASSharedPreferences(app));
            deleteQuietly(wide);
            deleteQuietly(narrow);
        }
    }

    @Test public void backgroundOutsideEitherPageEdgeUsesFullRangeAndZeroDurationClearsPreviousCurve() throws Exception {
        File file = new File(app.getCacheDir(), "preview-edges-" + System.nanoTime() + ".aswf");
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        Map<String, ?> saved = savePreferences();
        data.clear();
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 3)) {
                writer.write(new long[]{9, 0, 0}, 1000000);
                writer.write(new long[]{0, 0, 0}, 0);
                writer.write(new long[]{6, 4, 0}, 2000000);
                writer.write(new long[]{3, 5, 0}, 1000000);
                writer.complete();
            }
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(file, 8, new CancellationToken()));
            data.replace(archive.window(1, 2, new CancellationToken(), ignored -> {}), archive, 1);
            state.onNewRecording(archive.id);
            state.sbin = 1;
            state.fitTime = false;
            state.autoScroll = false;
            try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                AtomicReference<SpectrogramSelectionPreview> worker = new AtomicReference<>();
                Field background = field(AtomSpectraSpectrogramPreviewView.class, "background");
                Field foreground = field(AtomSpectraSpectrogramPreviewView.class, "foreground");
                Field selection = field(AtomSpectraSpectrogram.class, "rangePreview");
                for (int[] range : new int[][]{{2, 2}, {1, 1}, {0, 2}, {2, 3}}) {
                    screen.onActivity(a -> {
                        AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                        assertEquals(1, plot.getSnapshot().firstRow());
                        assertEquals(2, plot.getSnapshot().rowCount());
                        a.applyRegion(true, range[0], range[1]);
                        try {
                            call(a, "syncRegionsToPreview", new Class<?>[0]);
                            worker.set((SpectrogramSelectionPreview) selection.get(a));
                        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
                    });
                    worker.get().worker.submit(() -> {}).get(10, TimeUnit.SECONDS);
                    flushMainLooper();
                    screen.onActivity(a -> {
                        AtomSpectraSpectrogramPreviewView curve = a.findViewById(R.id.viewSpectrogramPreview);
                        assertFalse(worker.get().loading());
                        assertTrue(state.bgSelected);
                        assertFalse(state.fgSelected);
                        try {
                            assertNull(foreground.get(curve));
                            double[] back = (double[]) background.get(curve);
                            if (range[0] == 1) assertNull(back);
                            else if (range[0] == 0) assertArrayEquals(new double[]{5, 4.0 / 3, 0}, back, 1e-8);
                            else if (range[1] == 3) assertArrayEquals(new double[]{3, 3, 0}, back, 1e-8);
                            else assertArrayEquals(new double[]{3, 2, 0}, back, 1e-8);
                        } catch (IllegalAccessException e) { throw new AssertionError(e); }
                    });
                }
            }
        } finally {
            data.clear();
            restorePreferences(saved);
            state.loadFromPreferences(PrefHelper.getASSharedPreferences(app));
            deleteQuietly(file);
        }
    }

    @Test public void prefetchAcrossTwoFilesCannotPublishASinglePartDetailBuffer() throws Exception {
        Map<String, ?> saved = savePreferences();
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        File[] files = {new File(app.getCacheDir(), "first-warm-" + System.nanoTime() + ".aswf"),
                new File(app.getCacheDir(), "second-warm-" + System.nanoTime() + ".aswf")};
        Field nav = field(AtomSpectraSpectrogram.class, "navigator");
        Field loader = field(SpectrogramNavigator.class, "worker");
        Field ready = field(SpectrogramNavigator.class, "readyZoom");
        Field pages = field(SpectrogramLevels.class, "pages");
        data.clear();
        try {
            android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
            assertTrue(prefs.edit().putInt(SpectrogramMemory.KEY, 0).commit());
            SpectrogramMemory.reset();
            SpectrogramMemory.configure(app);
            assertEquals(0, SpectrogramMemory.profile());
            for (int parts = 1; parts <= files.length; parts++) {
                try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(files[parts - 1].getPath(), 8)) {
                    for (int i = 0; i < 100; i++) writer.write(new long[]{parts, i, 0, 0, 0, 0, 0, 0}, 1000000);
                    writer.complete();
                }
                SpectrogramArchive archive = new SpectrogramArchive();
                CancellationToken token = new CancellationToken();
                for (int i = 0; i < parts; i++)
                    archive.append(new SpectrogramArchive.Part(files[i], 8, token));
                data.replace(SpectrogramBins.window(archive, 0, parts * 100, 2, token, p -> {}), archive, 0);
                state.onNewRecording(archive.id);
                state.setSbin(2, prefs);
                state.fitTime = false;
                int count = parts;
                try (ActivityScenario<AtomSpectraSpectrogram> screen =
                             ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                    java.util.concurrent.CountDownLatch drained = new java.util.concurrent.CountDownLatch(1);
                    AtomicReference<AtomSpectraSpectrogramData.Snapshot> before = new AtomicReference<>();
                    screen.onActivity(a -> {
                        AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                        before.set(plot.getSnapshot());
                        assertEquals(2, before.get().stride());
                        assertEquals(count * 100, before.get().totalRows());
                        try {
                            SpectrogramNavigator navigator = (SpectrogramNavigator) nav.get(a);
                            navigator.releaseCache();
                            call(navigator, "warm", new Class<?>[0]);
                            ((SpectrogramWindowLoader) loader.get(navigator)).execute(drained::countDown);
                        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
                    });
                    assertTrue(drained.await(10, TimeUnit.SECONDS));
                    flushMainLooper();
                    screen.onActivity(a -> {
                        AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                        assertSame(before.get(), plot.getSnapshot());
                        try {
                            synchronized (archive.levels) {
                                List<?> cached = (List<?>) pages.get(archive.levels);
                                assertEquals("All parts must have been read", count, cached.size());
                            }
                            Object detail = ready.get(nav.get(a));
                            if (count == 1) assertNotNull(detail);
                            else assertNull(detail);
                        } catch (IllegalAccessException e) { throw new AssertionError(e); }
                    });
                }
                data.clear();
            }
        } finally {
            data.clear();
            for (File file : files) deleteQuietly(file);
            restorePreferences(saved);
            SpectrogramMemory.reset();
            SpectrogramMemory.configure(app);
            state.loadFromPreferences(PrefHelper.getASSharedPreferences(app));
        }
    }

    @Test public void zeroDurationRowShowsNoDataInBothPreviewsAndNextRowStillLoads() throws Exception {
        File file = new File(app.getCacheDir(), "empty-comparison-" + System.nanoTime() + ".aswf");
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramSelectionPreview preview = new SpectrogramSelectionPreview();
        Map<String, ?> saved = savePreferences();
        data.clear();
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 3)) {
                writer.write(new long[]{9, 0, 0}, 1000000);
                writer.write(new long[]{0, 0, 0}, 0);
                writer.write(new long[]{6, 4, 0}, 2000000);
                writer.complete();
            }
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(file, 8, new CancellationToken()));
            data.replace(archive.window(0, 1, new CancellationToken(), ignored -> {}), archive, 0);
            try (ActivityScenario<AtomSpectraSpectrogram> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                AtomicReference<SpectrogramCompareDialog> dialog = new AtomicReference<>();
                AtomicReference<AtomSpectraSpectrogramPreviewView> target = new AtomicReference<>();
                List<double[]> signals = new ArrayList<>();
                List<String> messages = new ArrayList<>();
                screen.onActivity(a -> {
                    SpectrogramEventFrame.Interval gap = new SpectrogramEventFrame.Interval(1, 1, 0, 0);
                    dialog.set(new SpectrogramCompareDialog(a, archive,
                            new SpectrogramCompareDialog.State(archive, null, gap, null, null), null));
                    dialog.get().show();
                    target.set(new AtomSpectraSpectrogramPreviewView(a) {
                        @Override void setArchiveSpectra(double[] back, double[] front, double[] grid, int[] channels) {
                            signals.add(front.clone());
                        }
                        @Override void showStatus(String message) { messages.add(message); }
                    });
                    preview.load(a, target.get(), archive, archive.range(1, 1), null);
                });
                awaitStaticWorker(SpectrogramCompareDialog.class, "WORKER");
                preview.worker.submit(() -> {}).get(10, TimeUnit.SECONDS);
                flushMainLooper();
                Field curves = field(SpectrogramCompareDialog.class, "curves");
                Field status = field(AtomSpectraSpectrogramPreviewView.class, "status");
                screen.onActivity(a -> {
                    try {
                        assertTrue(dialog.get().visible());
                        assertEquals(a.getString(R.string.event_no_data), status.get(curves.get(dialog.get())));
                    } catch (IllegalAccessException error) {
                        throw new AssertionError(error);
                    } finally {
                        dialog.get().close();
                    }
                    assertEquals(java.util.Collections.singletonList(a.getString(R.string.spg_preview_unavailable)), messages);
                    assertTrue(signals.isEmpty());
                    assertFalse(preview.loading());
                    preview.load(a, target.get(), archive, archive.range(2, 2), null);
                });
                preview.worker.submit(() -> {}).get(10, TimeUnit.SECONDS);
                flushMainLooper();
                screen.onActivity(a -> {
                    assertFalse(preview.loading());
                    assertEquals(1, messages.size());
                    assertEquals(1, signals.size());
                    assertArrayEquals(new double[]{3, 2, 0}, signals.get(0), 0);
                });
            }
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync(preview::close);
            data.clear();
            restorePreferences(saved);
            SpectrogramUIViewState.instance.loadFromPreferences(PrefHelper.getASSharedPreferences(app));
            if (file.exists()) assertTrue(file.delete());
        }
    }

    @Test public void compareDialogShowsLoadsZoomAndIgnoresStaleWork() throws Exception {
        java.util.concurrent.atomic.AtomicReference<CancellationToken> dismissed = new java.util.concurrent.atomic.AtomicReference<>();
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        Map<String, ?> savedPreferences = savePreferences();
        SpectrogramBand oldBand = state.band;
        int oldMask = state.chartMask;
        boolean oldFromZero = state.chartsFromZero;
        SpectrogramComparison.Mode oldComparison = state.comparison;
        File file = null;
        data.clear();
        data.setLimit(AtomSpectraSpectrogramData.MAX_ROWS);
        try {
            file = writeCoverageRecording("android-compare");
            final SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(file, 8, new CancellationToken()));
            AtomSpectraSpectrogramData page = archive.window(0, 1, new CancellationToken(), ignored -> {});
            data.replace(page, archive, 0);
            try (ActivityScenario<AtomSpectraSpectrogram> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(activity -> {
                    try {
                        SpectrogramCompareDialog fallback =
                                new SpectrogramCompareDialog(activity, archive, null, null);
                        assertSame(archive, fallback.state.archive);
                        assertEquals(SpectrogramComparison.Mode.SLICE, fallback.state.mode);

                        SpectrogramEventFrame.Interval rows = new SpectrogramEventFrame.Interval(0, 0, 0, 0);
                        SpectrogramCompareDialog callbackless = new SpectrogramCompareDialog(activity, archive,
                                new SpectrogramCompareDialog.State(archive, null, rows, null, null), null);
                        call(callbackless, "selectMode", new Class<?>[]{SpectrogramComparison.Mode.class},
                                SpectrogramComparison.Mode.DIFFERENCE);
                        assertEquals(SpectrogramComparison.Mode.DIFFERENCE, callbackless.state.mode);

                        Method timesRange = SpectrogramCompareDialog.class.getDeclaredMethod(
                                "times", SpectrogramEventFrame.Interval.class);
                        timesRange.setAccessible(true);
                        Method timesEstimated = SpectrogramCompareDialog.class.getDeclaredMethod(
                                "times", SpectrogramEventFrame.Interval.class, long.class, long.class);
                        timesEstimated.setAccessible(true);
                        String single = activity.getString(R.string.event_single_row, 1L);
                        assertEquals(single, timesRange.invoke(callbackless,
                                new SpectrogramEventFrame.Interval(0, 0, 1700000000000L, 0L)));
                        assertEquals(single, timesEstimated.invoke(callbackless, rows, 1700000000000L, 0L));

                        SpectrogramCompareDialog.State zoomState = new SpectrogramCompareDialog.State(
                                archive, null, rows, null, null);
                        SpectrogramCompareDialog zoomDialog = new SpectrogramCompareDialog(
                                activity, archive, zoomState, null);
                        assertSame(zoomState, zoomDialog.retain());
                        Field curvesField = field(SpectrogramCompareDialog.class, "curves");
                        AtomSpectraSpectrogramPreviewView preview =
                                new AtomSpectraSpectrogramPreviewView(activity);
                        curvesField.set(zoomDialog, preview);
                        zoomState.zoomFirst = 9;
                        zoomState.zoomWidth = 5;
                        zoomState.zoomVertical = 7f;
                        zoomDialog.retain();
                        assertEquals(9, zoomState.zoomFirst);
                        assertEquals(5, zoomState.zoomWidth);
                        assertEquals(7f, zoomState.zoomVertical, 0f);
                        preview.setSpectra(new double[]{1, 2}, new double[]{3, 4}, null, null);
                        preview.restoreZoom(0, 2, 1, 4f);
                        zoomDialog.retain();
                        assertEquals(0, zoomState.zoomFirst);
                        assertEquals(1, zoomState.zoomWidth);
                        assertEquals(4f, zoomState.zoomVertical, 0f);
                    } catch (ReflectiveOperationException e) {
                        throw new AssertionError(e);
                    }
                });

                final Field visibleStart = field(AtomSpectraSpectrogramView.class, "visibleStartChannel");
                final Field visibleEnd = field(AtomSpectraSpectrogramView.class, "visibleEndChannel");
                final Field tokenField = field(SpectrogramCompareDialog.class, "token");
                final Field curvesField = field(SpectrogramCompareDialog.class, "curves");
                final Field statusField = field(AtomSpectraSpectrogramPreviewView.class, "status");
                final Method current = SpectrogramCompareDialog.class.getDeclaredMethod(
                        "current", CancellationToken.class);
                current.setAccessible(true);
                final SpectrogramCompareDialog[] dialogHolder = new SpectrogramCompareDialog[1];
                final SpectrogramCompareDialog.State[] stateHolder = new SpectrogramCompareDialog.State[1];
                screen.onActivity(activity -> {
                    try {
                        AtomSpectraSpectrogramView plot = activity.findViewById(R.id.viewSpectrogram);
                        visibleStart.setInt(plot, 0);
                        visibleEnd.setInt(plot, 0);
                        stateHolder[0] = new SpectrogramCompareDialog.State(
                                archive, null, new SpectrogramEventFrame.Interval(0, 0, 0, 0), null, null);
                        dialogHolder[0] = new SpectrogramCompareDialog(
                                activity, archive, stateHolder[0], mode -> {});
                        dialogHolder[0].show();
                        assertTrue(dialogHolder[0].visible());
                    } catch (ReflectiveOperationException e) {
                        throw new AssertionError(e);
                    }
                });
                awaitStaticWorker(SpectrogramCompareDialog.class, "WORKER");
                flushMainLooper();
                screen.onActivity(activity -> {
                    try {
                        assertEquals(0, stateHolder[0].zoomFirst);
                        assertEquals(1, stateHolder[0].zoomWidth);
                        CancellationToken request = (CancellationToken) tokenField.get(dialogHolder[0]);
                        dialogHolder[0].close();
                        dismissed.set(request);
                        assertFalse(dialogHolder[0].visible());
                    } catch (ReflectiveOperationException e) {
                        throw new AssertionError(e);
                    }
                });
                flushMainLooper();
                assertTrue(dismissed.getAndSet(null).isCancelled());

                screen.onActivity(activity -> {
                    try {
                        AtomSpectraSpectrogramView plot = activity.findViewById(R.id.viewSpectrogram);
                        visibleStart.setInt(plot, 0);
                        visibleEnd.setInt(plot, 7);
                        stateHolder[0] = new SpectrogramCompareDialog.State(
                                archive, null, new SpectrogramEventFrame.Interval(0, 0, 0, 0), null, null);
                        dialogHolder[0] = new SpectrogramCompareDialog(
                                activity, archive, stateHolder[0], mode -> {});
                        dialogHolder[0].show();
                        assertTrue(dialogHolder[0].visible());
                    } catch (ReflectiveOperationException e) {
                        throw new AssertionError(e);
                    }
                });
                awaitStaticWorker(SpectrogramCompareDialog.class, "WORKER");
                flushMainLooper();
                screen.onActivity(activity -> {
                    assertEquals(-1, stateHolder[0].zoomFirst);
                    assertEquals(0, stateHolder[0].zoomWidth);
                    dialogHolder[0].close();
                    assertFalse(dialogHolder[0].visible());
                });

                screen.onActivity(activity -> {
                    try {
                        AtomSpectraSpectrogramView plot = activity.findViewById(R.id.viewSpectrogram);
                        visibleStart.setInt(plot, 0);
                        visibleEnd.setInt(plot, -1);
                        stateHolder[0] = new SpectrogramCompareDialog.State(
                                archive, null, new SpectrogramEventFrame.Interval(0, 0, 0, 0), null, null);
                        dialogHolder[0] = new SpectrogramCompareDialog(activity, archive, stateHolder[0], null);
                        dialogHolder[0].show();
                        assertTrue(dialogHolder[0].visible());
                        tokenField.set(dialogHolder[0], new CancellationToken());
                    } catch (ReflectiveOperationException e) {
                        throw new AssertionError(e);
                    }
                });
                awaitStaticWorker(SpectrogramCompareDialog.class, "WORKER");
                flushMainLooper();
                screen.onActivity(activity -> {
                    try {
                        assertEquals(-1, stateHolder[0].zoomFirst);
                        assertEquals(0, stateHolder[0].zoomWidth);
                        AtomSpectraSpectrogramPreviewView curves =
                                (AtomSpectraSpectrogramPreviewView) curvesField.get(dialogHolder[0]);
                        assertEquals(activity.getString(R.string.spg_preparing), statusField.get(curves));
                        dialogHolder[0].close();
                    } catch (ReflectiveOperationException e) {
                        throw new AssertionError(e);
                    }
                });
                screen.onActivity(activity -> {
                    try {
                        AtomSpectraSpectrogramView plot = activity.findViewById(R.id.viewSpectrogram);
                        visibleStart.setInt(plot, 2);
                        visibleEnd.setInt(plot, 5);
                        stateHolder[0] = new SpectrogramCompareDialog.State(
                                archive, null, new SpectrogramEventFrame.Interval(0, 0, 0, 0), null, null);
                        dialogHolder[0] = new SpectrogramCompareDialog(activity, archive, stateHolder[0], null);
                        dialogHolder[0].show();
                        assertTrue(dialogHolder[0].visible());
                    } catch (ReflectiveOperationException e) {
                        throw new AssertionError(e);
                    }
                });
                awaitStaticWorker(SpectrogramCompareDialog.class, "WORKER");
                flushMainLooper();
                screen.onActivity(activity -> {
                    try {
                        assertEquals(2, stateHolder[0].zoomFirst);
                        assertEquals(4, stateHolder[0].zoomWidth);
                        CancellationToken request = (CancellationToken) tokenField.get(dialogHolder[0]);
                        dialogHolder[0].close();
                        dismissed.set(request);
                    } catch (ReflectiveOperationException e) {
                        throw new AssertionError(e);
                    }
                });
                flushMainLooper();
                assertTrue(dismissed.getAndSet(null).isCancelled());

                screen.onActivity(activity -> {
                    SpectrogramArchive empty = new SpectrogramArchive();
                    data.replace(new AtomSpectraSpectrogramData(), empty, 0);
                    stateHolder[0] = new SpectrogramCompareDialog.State(
                            empty, null, new SpectrogramEventFrame.Interval(0, 0, 0, 0), null, null);
                    dialogHolder[0] = new SpectrogramCompareDialog(activity, empty, stateHolder[0], null);
                    dialogHolder[0].show();
                    assertTrue(dialogHolder[0].visible());
                });
                awaitStaticWorker(SpectrogramCompareDialog.class, "WORKER");
                flushMainLooper();
                screen.onActivity(activity -> {
                    try {
                        AtomSpectraSpectrogramPreviewView curves =
                                (AtomSpectraSpectrogramPreviewView) curvesField.get(dialogHolder[0]);
                        assertEquals(activity.getString(R.string.event_no_data), statusField.get(curves));
                        CancellationToken request = (CancellationToken) tokenField.get(dialogHolder[0]);
                        data.replace(new AtomSpectraSpectrogramData(), new SpectrogramArchive(), 0);
                        assertFalse((Boolean) current.invoke(dialogHolder[0], request));
                        dialogHolder[0].close();
                    } catch (ReflectiveOperationException e) {
                        throw new AssertionError(e);
                    }
                });

                screen.onActivity(activity -> {
                    SpectrogramArchive broken = new SpectrogramArchive();
                    broken.failure = new IOException("coverage failure");
                    data.replace(new AtomSpectraSpectrogramData(), broken, 0);
                    stateHolder[0] = new SpectrogramCompareDialog.State(
                            broken, null, new SpectrogramEventFrame.Interval(0, 0, 0, 0), null, null);
                    dialogHolder[0] = new SpectrogramCompareDialog(activity, broken, stateHolder[0], null);
                    dialogHolder[0].show();
                    assertTrue(dialogHolder[0].visible());
                    try {
                        tokenField.set(dialogHolder[0], new CancellationToken());
                    } catch (ReflectiveOperationException e) {
                        throw new AssertionError(e);
                    }
                });
                awaitStaticWorker(SpectrogramCompareDialog.class, "WORKER");
                flushMainLooper();
                screen.onActivity(activity -> {
                    try {
                        AtomSpectraSpectrogramPreviewView curves =
                                (AtomSpectraSpectrogramPreviewView) curvesField.get(dialogHolder[0]);
                        assertEquals(activity.getString(R.string.spg_preparing), statusField.get(curves));
                        dialogHolder[0].close();
                    } catch (ReflectiveOperationException e) {
                        throw new AssertionError(e);
                    }
                });
            }
        } finally {
            data.clear();
            data.setLimit(AtomSpectraSpectrogramData.MAX_ROWS);
            deleteQuietly(file);
            restorePreferences(savedPreferences);
            state.loadFromPreferences(PrefHelper.getASSharedPreferences(app));
            state.band = oldBand;
            state.chartMask = oldMask;
            state.chartsFromZero = oldFromZero;
            state.comparison = oldComparison;
        }
    }
    @Test public void dialogsNumberInputFocusAndRestoreGuards() throws Exception {
        java.util.concurrent.atomic.AtomicReference<Runnable> closed = new java.util.concurrent.atomic.AtomicReference<>();
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        Map<String, ?> savedPreferences = savePreferences();
        try (ActivityScenario<AtomSpectraSpectrogram> screen =
                     ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            screen.onActivity(activity -> {
                try {
                    EditText focused = new EditText(activity);
                    focused.setText("12");
                    activity.addContentView(focused, new ViewGroup.LayoutParams(200, 80));
                    assertTrue(focused.requestFocus());
                    assertTrue(focused.hasFocus());
                    SpectrogramDialogs.numberInput(focused, android.text.InputType.TYPE_CLASS_NUMBER);
                    assertEquals(1, focused.getMaxLines());
                    if (android.os.Build.VERSION.SDK_INT >= 29) assertTrue(focused.isSingleLine());

                    Context noInput = new ContextWrapper(activity) {
                        @Override public Object getSystemService(String name) {
                            return INPUT_METHOD_SERVICE.equals(name) ? null : super.getSystemService(name);
                        }
                    };
                    EditText noKeyboard = new EditText(noInput);
                    noKeyboard.setText("3");
                    activity.addContentView(noKeyboard, new ViewGroup.LayoutParams(200, 80));
                    assertTrue(noKeyboard.requestFocus());
                    assertTrue(noKeyboard.hasFocus());
                    SpectrogramDialogs.numberInput(noKeyboard, android.text.InputType.TYPE_CLASS_NUMBER);
                    assertEquals(1, noKeyboard.getMaxLines());

                    data.clear();
                    EditText field = new EditText(activity);
                    field.setText("saved");
                    Dialog first = new Dialog(activity);
                    first.show();
                    activity.dialogs.track(first, a -> {}, field);
                    Object retained = activity.dialogs.retain("fallback");
                    assertTrue(retained instanceof SpectrogramDialogs.State);
                    SpectrogramDialogs.State state = (SpectrogramDialogs.State) retained;

                    Dialog second = new Dialog(activity);
                    second.show();
                    field.setText("changed");
                    activity.dialogs.track(second, a -> {}, field);
                    state.restore(activity);
                    assertEquals("saved", field.getText().toString());

                    Dialog third = new Dialog(activity);
                    third.show();
                    activity.dialogs.track(third, a -> {}, field, new CheckBox(activity));
                    field.setText("changed again");
                    state.restore(activity);
                    assertEquals("changed again", field.getText().toString());

                    activity.dialogs.track(third, null, field, new CheckBox(activity));
                    assertEquals("no reopen", activity.dialogs.retain("no reopen"));

                    Dialog hidden = new Dialog(activity);
                    activity.dialogs.track(hidden, a -> {}, field);
                    assertEquals("not showing", activity.dialogs.retain("not showing"));
                    hidden.show();
                    activity.dialogs.close();
                    field.setText("after close");
                    assertFalse(hidden.isShowing());
                    closed.set(() -> {
                        state.restore(activity);
                        assertEquals("after close", field.getText().toString());
                    });
                } catch (Exception e) {
                    throw new AssertionError(e);
                }
            });

            flushMainLooper();
            screen.onActivity(activity -> closed.get().run());
        } finally {
            data.clear();
            data.setLimit(AtomSpectraSpectrogramData.MAX_ROWS);
            restorePreferences(savedPreferences);
            SpectrogramUIViewState state = SpectrogramUIViewState.instance;
            state.loadFromPreferences(PrefHelper.getASSharedPreferences(app));
        }
    }

    @Test public void previewWithoutExportButtonReusesCompletedIntervalThenReportsEmptyRange() throws Exception {
        File file = new File(app.getCacheDir(), "plain-host-" + System.nanoTime() + ".aswf");
        SpectrogramSelectionPreview preview = new SpectrogramSelectionPreview();
        try (ActivityScenario<AtomSpectraSpectrogramSettings> screen =
                     ActivityScenario.launch(AtomSpectraSpectrogramSettings.class)) {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 3)) {
                writer.write(new long[]{9, 6, 0}, 3_000_000);
                writer.complete();
            }
            SpectrogramArchive source = new SpectrogramArchive();
            source.append(new SpectrogramArchive.Part(file, 8, new CancellationToken()));
            SpectrogramArchive.Range first = source.range(0, 0);
            CountDownLatch displayed = new CountDownLatch(1);
            CountDownLatch empty = new CountDownLatch(1);
            List<double[]> signals = new ArrayList<>();
            AtomicReference<AtomSpectraSpectrogramPreviewView> target = new AtomicReference<>();
            screen.onActivity(a -> {
                target.set(new AtomSpectraSpectrogramPreviewView(a) {
                    @Override void setArchiveSpectra(double[] back, double[] front, double[] grid, int[] channels) {
                        super.setArchiveSpectra(back, front, grid, channels);
                        signals.add(front.clone());
                        displayed.countDown();
                    }
                    @Override void showStatus(String message) {
                        super.showStatus(message);
                        if (message.equals(a.getString(R.string.spg_preview_unavailable))) empty.countDown();
                    }
                });
                preview.load(a, target.get(), source, first, null);
            });
            assertTrue(displayed.await(10, TimeUnit.SECONDS));
            screen.onActivity(a -> {
                assertArrayEquals(new double[]{3, 2, 0}, signals.get(0), 0);
                assertFalse(preview.loading());
                preview.cancel();
                preview.load(a, target.get(), source, first, null);
                assertEquals(2, signals.size());
                assertArrayEquals(signals.get(0), signals.get(1), 0);
                assertFalse(preview.loading());
                preview.load(a, target.get(), source, null, null);
            });
            assertTrue(empty.await(10, TimeUnit.SECONDS));
            screen.onActivity(a -> {
                assertEquals(2, signals.size());
                assertFalse(preview.loading());
            });
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync(preview::close);
            if (file.exists()) assertTrue(file.delete());
        }
    }

    @Test public void sameIntervalOnAnotherArchiveMustReadItsOwnCounts() throws Exception {
        File folder = app.getCacheDir();
        File[] files = { File.createTempFile("fg-first", ".aswf", folder),
                File.createTempFile("fg-next", ".aswf", folder) };
        SpectrogramSelectionPreview preview = new SpectrogramSelectionPreview();
        List<double[]> signals = new ArrayList<>();
        try (ActivityScenario<AtomSpectraSpectrogramSettings> screen =
                     ActivityScenario.launch(AtomSpectraSpectrogramSettings.class)) {
            for (int i = 0; i < files.length; i++) {
                File file = files[i];
                assertTrue(file.delete());
                long counts = 2L + i * 6;
                try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 3)) {
                    writer.write(new long[]{counts, 4, 0}, 2_000_000);
                    writer.complete();
                }
                SpectrogramArchive archive = new SpectrogramArchive();
                archive.append(new SpectrogramArchive.Part(file, 8, new CancellationToken()));
                CountDownLatch displayed = new CountDownLatch(1);
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramPreviewView view = new AtomSpectraSpectrogramPreviewView(a) {
                        @Override void setArchiveSpectra(double[] back, double[] front, double[] grid, int[] channels) {
                            signals.add(front.clone());
                            displayed.countDown();
                        }
                    };
                    preview.load(a, view, archive, archive.range(0, 0), null);
                    assertTrue(preview.loading());
                });
                assertTrue(displayed.await(10, TimeUnit.SECONDS));
                assertEquals(i + 1, signals.size());
                assertArrayEquals(new double[]{counts / 2.0, 2, 0}, signals.get(i), 0);
            }
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync(preview::close);
            for (File file : files) if (file.exists()) assertTrue(file.delete());
        }
    }

    @Test public void destroyedHostRejectsCachedPreviewAndLateInvalidation() throws Exception {
        File file = new File(app.getCacheDir(), "late-preview-" + System.nanoTime() + ".aswf");
        SpectrogramSelectionPreview preview = new SpectrogramSelectionPreview();
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 3)) {
                writer.write(new long[]{9, 6, 0}, 3_000_000);
                writer.complete();
            }
            SpectrogramArchive source = new SpectrogramArchive();
            source.append(new SpectrogramArchive.Part(file, 8, new CancellationToken()));
            SpectrogramArchive.Range first = source.range(0, 0);
            CountDownLatch displayed = new CountDownLatch(1);
            AtomicInteger signals = new AtomicInteger(), errors = new AtomicInteger();
            AtomicReference<Runnable> update = new AtomicReference<>();
            AtomicReference<android.app.Activity> host = new AtomicReference<>();
            AtomicReference<AtomSpectraSpectrogramPreviewView> target = new AtomicReference<>();
            try (ActivityScenario<AtomSpectraSpectrogramSettings> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogramSettings.class)) {
                screen.onActivity(a -> {
                    host.set(a);
                    target.set(new AtomSpectraSpectrogramPreviewView(a) {
                        @Override void setArchiveSpectra(double[] b, double[] f, double[] e, int[] c) {
                            signals.incrementAndGet();
                            displayed.countDown();
                        }
                        @Override public boolean postDelayed(Runnable action, long delay) {
                            update.set(action);
                            return true;
                        }
                        @Override void showUpdating(String message) { errors.incrementAndGet(); }
                        @Override void showStatus(String message) { errors.incrementAndGet(); }
                    });
                    preview.load(a, target.get(), source, first, null);
                });
                assertTrue(displayed.await(10, TimeUnit.SECONDS));
                screen.onActivity(a -> preview.cancel());
            }
            assertTrue(host.get().isDestroyed());
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                // A stale request cannot redisplay the cache or post an error to a closed screen.
                preview.load(host.get(), target.get(), source, first, null);
                assertTrue(preview.loading());
                update.get().run();
                invalidatePreviewSource(source, false);
                preview.load(host.get(), target.get(), source, first, null);
                assertFalse(preview.loading());
            });
            preview.worker.submit(() -> {}).get(10, TimeUnit.SECONDS);
            flushMainLooper();
            assertEquals(1, signals.get());
            assertEquals(0, errors.get());
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync(preview::close);
            if (file.exists()) assertTrue(file.delete());
        }
    }

    @Test public void completedPreviewAndReadFailureCannotUpdateDestroyedHost() throws Exception {
        File file = new File(app.getCacheDir(), "closed-host-" + System.nanoTime() + ".aswf");
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 3)) {
                writer.write(new long[]{6, 4, 0}, 2_000_000);
                writer.write(new long[]{2, 1, 0}, 1_000_000);
                writer.complete();
            }
            SpectrogramArchive source = new SpectrogramArchive();
            source.append(new SpectrogramArchive.Part(file, 8, new CancellationToken()));
            for (boolean valid : new boolean[]{true, false}) {
                SpectrogramSelectionPreview preview = new SpectrogramSelectionPreview();
                CountDownLatch release = new CountDownLatch(1);
                AtomicInteger callbacks = new AtomicInteger();
                AtomicReference<android.app.Activity> host = new AtomicReference<>();
                try {
                    preview.worker.execute(() -> {
                        try { release.await(); }
                        catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
                    });
                    try (ActivityScenario<AtomSpectraSpectrogramSettings> screen =
                                 ActivityScenario.launch(AtomSpectraSpectrogramSettings.class)) {
                        screen.onActivity(a -> {
                            host.set(a);
                            AtomSpectraSpectrogramPreviewView target = new AtomSpectraSpectrogramPreviewView(a) {
                                @Override void setArchiveSpectra(double[] b, double[] f, double[] e, int[] c) {
                                    callbacks.incrementAndGet();
                                }
                                @Override void showUpdating(String message) { callbacks.incrementAndGet(); }
                                @Override void showStatus(String message) { callbacks.incrementAndGet(); }
                            };
                            preview.load(a, target, source, valid ? source.range(0, 1) : null, null);
                            assertTrue(preview.loading());
                        });
                    }
                    assertTrue(host.get().isDestroyed());
                    release.countDown();
                    preview.worker.submit(() -> {}).get(10, TimeUnit.SECONDS);
                    InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                    assertEquals(0, callbacks.get());
                } finally {
                    release.countDown();
                    InstrumentationRegistry.getInstrumentation().runOnMainSync(preview::close);
                }
            }
        } finally {
            if (file.exists()) assertTrue(file.delete());
        }
    }
    @Test public void previewRejectsCompletedReuseAfterArchiveCancellation() throws Exception {
        checkInvalidPreview(true, true, false);
    }

    @Test public void previewRejectsCompletedReuseAfterSourceFailure() throws Exception {
        checkInvalidPreview(false, true, false);
    }

    @Test public void repeatedPreviewKeyCannotHideVerificationFailure() throws Exception {
        checkInvalidPreview(false, false, false);
        checkInvalidPreview(true, false, false);
    }

    @Test public void partStartRejectsUnrelatedPausedTailsAndSeriesWithoutLosingTheirFiles() throws Exception {
        SpectrogramCatalog.initialize(app);
        java.util.List<File> files = new java.util.ArrayList<>();
        android.content.SharedPreferences catalog = app.getSharedPreferences("part-transition-fixture", 0);
        Context isolated = new android.content.ContextWrapper(app) {
            @Override public android.content.SharedPreferences getSharedPreferences(String name, int mode) {
                return "aswf-series".equals(name) ? catalog : super.getSharedPreferences(name, mode);
            }
        };
        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
        File dir = new File(app.getFilesDir(), "spectrograms");
        assertTrue(dir.isDirectory() || dir.mkdirs());
        try {
            for (int i = 0; i < 6; i++) files.add(File.createTempFile("transition-", ".aswf", dir));
            Spectrum base = new Spectrum(2);
            data.startPart(isolated, base, android.net.Uri.fromFile(files.get(0)), "A", "initial");
            SpectrogramArchive previous = data.archive();
            // The matching tail is only a baseline, so there is no history to join.
            data.startPart(isolated, base, android.net.Uri.fromFile(files.get(1)), "A", null, files.get(0));
            assertNotSame(previous, data.archive());
            assertEquals(1, data.archive().snapshot().size());
            data.addDelta(new long[]{1, 0}, 1, 1000, new double[]{0, 1}, RowTelemetry.EMPTY);
            previous = data.archive();
            data.startPart(isolated, base, android.net.Uri.fromFile(files.get(2)), "A", null, files.get(0));
            assertNotSame(previous, data.archive());
            assertEquals(0, data.archive().total);

            data.addDelta(new long[]{2, 0}, 1, 2000, new double[]{0, 1}, RowTelemetry.EMPTY);
            previous = data.archive();
            // At the model boundary an explicit new series cannot inherit the paused file.
            data.startPart(isolated, base, android.net.Uri.fromFile(files.get(3)), "A", "fresh", files.get(2));
            assertNotSame(previous, data.archive());
            assertEquals("fresh", data.archive().id);
            assertEquals(0, data.archive().total);
            data.addDelta(new long[]{3, 0}, 1, 3000, new double[]{0, 1}, RowTelemetry.EMPTY);
            previous = data.archive();
            data.startPart(isolated, base, android.net.Uri.fromFile(files.get(4)), "A", "replacement");
            assertNotSame(previous, data.archive());
            assertEquals("replacement", data.archive().tailSeries);
            data.interrupted(files.get(4));
            previous = data.archive();
            assertFalse(previous.live);
            data.startPart(isolated, base, android.net.Uri.fromFile(files.get(5)), "A", "replacement");
            assertNotSame(previous, data.archive());
            assertTrue(data.archive().live);
            assertEquals(files.get(5), data.archive().tail().file);
            assertEquals(1, data.archive().snapshot().size());
            for (File file : files) assertTrue(file.isFile());
        } finally {
            data.clear();
            assertTrue(catalog.edit().clear().commit());
            removeFixtureFiles(files);
        }
    }

    private static void removeFixtureFiles(java.util.List<File> files) throws Exception {
        java.lang.reflect.Field field = SpectrogramCatalog.class.getDeclaredField("retained");
        field.setAccessible(true);
        synchronized (SpectrogramCatalog.class) {
            ((java.util.Set<?>) field.get(null)).removeAll(files);
        }
        for (File file : files) if (file.exists()) assertTrue(file.delete());
    }

    @Test public void missingCatalogEntryAfterRegistrationAbortsResumeWithoutChangingThePage() throws Exception {
        SpectrogramCatalog.initialize(app);
        android.content.SharedPreferences catalog = app.getSharedPreferences("resume-disappearance-fixture", 0);
        String id = "resume-" + System.nanoTime();
        AtomicInteger disappeared = new AtomicInteger();
        Context isolated = new android.content.ContextWrapper(app) {
            @Override public android.content.SharedPreferences getSharedPreferences(String name, int mode) {
                if (!"aswf-series".equals(name)) return super.getSharedPreferences(name, mode);
                if (catalog.contains(id)) {
                    assertTrue(catalog.edit().remove(id).commit());
                    disappeared.incrementAndGet();
                }
                return catalog;
            }
        };
        File dir = new File(app.getFilesDir(), "spectrograms");
        assertTrue(dir.isDirectory() || dir.mkdirs());
        File file = File.createTempFile("resume-lost-", ".aswf", dir);
        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
        try {
            AtomSpectraSpectrogramData displayed = new AtomSpectraSpectrogramData();
            displayed.addWindowSegment(android.net.Uri.EMPTY, 8, 0, "display");
            displayed.addDelta(new long[]{7, 0}, 1, 1000, new double[]{0, 1}, RowTelemetry.EMPTY);
            SpectrogramArchive previous = new SpectrogramArchive();
            previous.append(new SpectrogramArchive.Part(new File(app.getCacheDir(), id), "display", 2, 1));
            data.replace(displayed, previous, 0);
            AtomSpectraSpectrogramData.Snapshot before = data.takeSnapshot();
            java.io.IOException error = assertThrows(java.io.IOException.class,
                    () -> data.resumePart(isolated, file, "A", 0, id));
            assertEquals("ASWF history changed", error.getMessage());
            assertEquals(1, disappeared.get());
            assertSame(before, data.takeSnapshot());
            assertEquals(1, data.takeSnapshot().rowCount());
            assertTrue(file.exists());
        } finally {
            data.clear();
            assertTrue(catalog.edit().clear().commit());
            removeFixtureFiles(java.util.Collections.singletonList(file));
        }
    }

    @Test public void closingCompletedFilesRequiresTheLiveTailInTheLoadedPage() throws Exception {
        File earlier = File.createTempFile("earlier-", ".aswf", app.getCacheDir());
        File current = File.createTempFile("current-", ".aswf", app.getCacheDir());
        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
        try {
            SpectrogramArchive source = new SpectrogramArchive();
            source.live = true;
            data.replace(new AtomSpectraSpectrogramData(), source, 0);
            assertFalse(data.hasCompletedSegments());
            source.append(new SpectrogramArchive.Part(earlier, "A", 2, 1));
            source.append(new SpectrogramArchive.Part(current, "A", 2, 1));
            data.replace(new AtomSpectraSpectrogramData(), source, source.total);
            assertTrue(data.hasCompletedSegments());
            assertFalse(data.closeCompleted(source, source.tail()));
            assertSame(source, data.archive());

            AtomSpectraSpectrogramData page = new AtomSpectraSpectrogramData();
            page.addWindowSegment(android.net.Uri.fromFile(earlier), 8, 0, "A");
            page.addDelta(new long[]{3, 5}, 1, 1000, new double[]{0, 1}, RowTelemetry.EMPTY);
            data.replace(page, source, 0);
            assertFalse(data.closeCompleted(source, source.tail()));
            assertSame(source, data.archive());
            assertEquals(2, source.snapshot().size());
            assertEquals(2, source.total);
            assertEquals(1, data.takeSnapshot().rowCount());
            assertEquals(0, data.takeSnapshot().firstRow());
            assertTrue(earlier.exists() && current.exists());
        } finally {
            data.clear();
            if (earlier.exists()) assertTrue(earlier.delete());
            if (current.exists()) assertTrue(current.delete());
        }
    }

    @Test public void startingASegmentAfterAnImportReplacesTheOldPageAndKeepsItsOwnSuffix() {
        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
        try {
            AtomSpectraSpectrogramData page = new AtomSpectraSpectrogramData();
            page.addWindowSegment(android.net.Uri.EMPTY, 8, 0);
            page.addDelta(new long[]{3, 5}, 1, 1000, new double[]{0, 1}, RowTelemetry.EMPTY);
            SpectrogramArchive imported = new SpectrogramArchive();
            imported.append(new SpectrogramArchive.Part(new File(app.getCacheDir(), "loaded.aswf"), "old", 2, 1));
            data.replace(page, imported, 0);
            assertEquals(1, data.takeSnapshot().rowCount());
            Spectrum baseline = new Spectrum(2);
            baseline.setSuffix("new");
            data.addSegment(baseline, android.net.Uri.EMPTY, "other");
            data.addDelta(new long[]{1, 2}, 1, 2000, new double[]{0, 1}, RowTelemetry.EMPTY);
            assertNull(data.archive());
            assertEquals(1, data.takeSnapshot().rowCount());
            assertEquals("new", data.takeSnapshot().firstSuffix());
        } finally {
            data.clear();
        }
    }

    @Test public void delayedHalfwayPreviewProgressOnlyUpdatesItsCurrentLiveHost() throws Exception {
        File file = new File(app.getCacheDir(), "preview-progress-" + System.nanoTime() + ".aswf");
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 3)) {
                writer.write(new long[]{9, 6, 0}, 3_000_000);
                writer.write(new long[]{1, 9, 0}, 2_000_000);
                writer.complete();
            }
            checkHalfwayProgress(file, false, false);
            checkHalfwayProgress(file, true, false);
            checkHalfwayProgress(file, false, true);
        } finally {
            if (file.exists()) assertTrue(file.delete());
        }
    }

    private void checkHalfwayProgress(File file, boolean cancel, boolean destroy) throws Exception {
        CountDownLatch reading = new CountDownLatch(1), release = new CountDownLatch(1);
        java.util.concurrent.atomic.AtomicBoolean armed = new java.util.concurrent.atomic.AtomicBoolean();
        File slowOpen = new File(file.getPath()) {
            @Override public String getAbsolutePath() {
                if (armed.compareAndSet(true, false)) {
                    reading.countDown();
                    try { assertTrue(release.await(10, TimeUnit.SECONDS)); }
                    catch (InterruptedException e) { throw new AssertionError(e); }
                    // Cross the preview's 100 ms throttling threshold before reading the first row.
                    android.os.SystemClock.sleep(120);
                }
                return super.getAbsolutePath();
            }
        };
        SpectrogramArchive source = new SpectrogramArchive();
        source.append(new SpectrogramArchive.Part(slowOpen, 8, new CancellationToken()));
        SpectrogramArchive.Range range = source.range(0, 1);
        SpectrogramSelectionPreview preview = new SpectrogramSelectionPreview();
        List<String> messages = new ArrayList<>();
        List<double[]> signals = new ArrayList<>();
        AtomicReference<String> halfway = new AtomicReference<>();
        try (ActivityScenario<AtomSpectraSpectrogramSettings> screen =
                     ActivityScenario.launch(AtomSpectraSpectrogramSettings.class)) {
            screen.onActivity(a -> {
                halfway.set(a.getString(R.string.spg_preview_progress, 50));
                AtomSpectraSpectrogramPreviewView view = new AtomSpectraSpectrogramPreviewView(a) {
                    @Override void showUpdating(String message) { messages.add(message); }
                    @Override void showStatus(String status) { fail(status); }
                    @Override void setArchiveSpectra(double[] back, double[] front, double[] grid, int[] channels) {
                        signals.add(front.clone());
                    }
                };
                armed.set(true);
                preview.load(a, view, source, range, null);
            });
            assertTrue(reading.await(5, TimeUnit.SECONDS));
            if (destroy) screen.moveToState(androidx.lifecycle.Lifecycle.State.DESTROYED);
            if (cancel) {
                screen.onActivity(a -> {
                    release.countDown();
                    // Both progress and result have been posted, but neither can run until this returns.
                    try { preview.worker.submit(() -> {}).get(3, TimeUnit.SECONDS); }
                    catch (Exception e) { throw new AssertionError(e); }
                    assertTrue(preview.loading());
                    preview.cancel();
                });
            } else release.countDown();
            preview.worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
            flushMainLooper();
            assertEquals(cancel || destroy ? 0 : 1, java.util.Collections.frequency(messages, halfway.get()));
            assertEquals(cancel || destroy ? 0 : 1, signals.size());
            if (!cancel && !destroy) assertArrayEquals(new double[]{2, 3, 0}, signals.get(0), 0);
        } finally {
            release.countDown();
            InstrumentationRegistry.getInstrumentation().runOnMainSync(preview::close);
            assertTrue(preview.worker.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    @Test public void changingSliceAfterReadOnlyPublishesTheLatestPreview() throws Exception {
        File file = new File(app.getCacheDir(), "queued-slice-" + System.nanoTime() + ".aswf");
        SpectrogramSelectionPreview preview = new SpectrogramSelectionPreview();
        try (ActivityScenario<AtomSpectraSpectrogramSettings> screen =
                     ActivityScenario.launch(AtomSpectraSpectrogramSettings.class)) {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 3)) {
                writer.write(new long[]{9, 6, 0}, 3_000_000);
                writer.write(new long[]{2, 8, 0}, 2_000_000);
                writer.complete();
            }
            SpectrogramArchive source = new SpectrogramArchive();
            source.append(new SpectrogramArchive.Part(file, 8, new CancellationToken()));
            SpectrogramArchive.Range first = source.range(0, 0), second = source.range(1, 1);
            List<double[]> signals = new ArrayList<>();
            List<String> errors = new ArrayList<>();
            screen.onActivity(a -> {
                AtomSpectraSpectrogramPreviewView view = new AtomSpectraSpectrogramPreviewView(a) {
                    @Override void setArchiveSpectra(double[] back, double[] front, double[] grid, int[] channels) {
                        super.setArchiveSpectra(back, front, grid, channels);
                        signals.add(front.clone());
                    }
                    @Override void showStatus(String status) { errors.add(status); }
                };
                preview.load(a, view, source, first, null);
                // Keep the first delivery queued on the UI thread until the new selection owns it.
                try { preview.worker.submit(() -> {}).get(3, TimeUnit.SECONDS); }
                catch (Exception e) { throw new AssertionError(e); }
                assertTrue(signals.isEmpty());
                assertTrue(preview.loading());
                preview.load(a, view, source, second, null);
            });
            preview.worker.submit(() -> {}).get(10, TimeUnit.SECONDS);
            flushMainLooper();
            screen.onActivity(a -> {
                assertTrue(errors.toString(), errors.isEmpty());
                assertEquals(1, signals.size());
                assertArrayEquals(new double[]{1, 4, 0}, signals.get(0), 0);
                assertFalse(preview.loading());
            });
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync(preview::close);
            assertTrue(preview.worker.awaitTermination(5, TimeUnit.SECONDS));
            if (file.exists()) assertTrue(file.delete());
        }
    }

    @Test public void previewRechecksArchiveAfterReadBeforePublishing() throws Exception {
        checkInvalidPreview(false, false, true);
        checkInvalidPreview(true, false, true);
    }

    private void checkInvalidPreview(boolean cancelled, boolean hide, boolean duringRead) throws Exception {
        File file = new File(app.getCacheDir(), "failed-preview-" + System.nanoTime() + ".aswf");
        SpectrogramSelectionPreview preview = new SpectrogramSelectionPreview();
        try (ActivityScenario<AtomSpectraSpectrogramSettings> screen =
                     ActivityScenario.launch(AtomSpectraSpectrogramSettings.class)) {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 3)) {
                writer.write(new long[]{9, 6, 0}, 3_000_000);
                writer.complete();
            }
            SpectrogramArchive source = new SpectrogramArchive();
            source.append(new SpectrogramArchive.Part(file, 8, new CancellationToken()));
            SpectrogramArchive.Range first = source.range(0, 0);
            CountDownLatch displayed = new CountDownLatch(1);
            List<double[]> signals = new ArrayList<>();
            List<String> errors = new ArrayList<>();
            AtomicReference<AtomSpectraSpectrogramPreviewView> target = new AtomicReference<>();
            screen.onActivity(a -> {
                target.set(new AtomSpectraSpectrogramPreviewView(a) {
                    @Override void setArchiveSpectra(double[] back, double[] front, double[] grid, int[] channels) {
                        super.setArchiveSpectra(back, front, grid, channels);
                        signals.add(front.clone());
                        displayed.countDown();
                    }
                    @Override void showStatus(String status) {
                        super.showStatus(status);
                        errors.add(status);
                    }
                });
                preview.load(a, target.get(), source, first, null);
                if (duringRead) {
                    // Let the reader post its result while this UI turn still owns the queue.
                    try {
                        preview.worker.submit(() -> {}).get(3, TimeUnit.SECONDS);
                    } catch (Exception e) {
                        throw new AssertionError(e);
                    }
                    invalidatePreviewSource(source, cancelled);
                }
            });
            if (!duringRead) {
                assertTrue(displayed.await(10, TimeUnit.SECONDS));
                screen.onActivity(a -> {
                    assertArrayEquals(new double[]{3, 2, 0}, signals.get(0), 0);
                    assertTrue(errors.isEmpty());
                    assertFalse(preview.loading());
                    invalidatePreviewSource(source, cancelled);
                    if (hide) preview.cancel();
                    preview.load(a, target.get(), source, first, null);
                });
            }
            preview.worker.submit(() -> {}).get(10, TimeUnit.SECONDS);
            flushMainLooper();
            screen.onActivity(a -> {
                assertEquals("invalid archive must not publish a spectrum", duringRead ? 0 : 1, signals.size());
                assertEquals(java.util.Collections.singletonList(a.getString(R.string.spg_preview_unavailable)), errors);
                assertFalse(preview.loading());
            });
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync(preview::close);
            assertTrue(preview.worker.awaitTermination(5, TimeUnit.SECONDS));
            if (file.exists()) assertTrue(file.delete());
        }
    }

    private static void invalidatePreviewSource(SpectrogramArchive source, boolean cancel) {
        if (cancel) source.lifetime.cancel();
        else source.failure = new IOException("verification failed");
    }

    @Test public void deferredSearchSuccessRestoresAfterDetachedWindowRebind() throws Exception {
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState viewState = SpectrogramUIViewState.instance;
        Map<String, ?> savedPreferences = savePreferences();
        SpectrogramBand oldBand = viewState.band;
        int oldMask = viewState.chartMask;
        boolean oldFromZero = viewState.chartsFromZero;
        SpectrogramComparison.Mode oldComparison = viewState.comparison;
        ExecutorService worker = staticWorker(SpectrogramSearchDialog.class, "WORKER");
        CountDownLatch gate = new CountDownLatch(1);
        SpectrogramSearchDialog[] active = new SpectrogramSearchDialog[1];
        File file = null;
        data.clear();
        data.setLimit(AtomSpectraSpectrogramData.MAX_ROWS);
        try {
            file = writeCoverageRecording("android-search-detached");
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(file, 8, new CancellationToken()));
            data.replace(archive.window(0, 1, new CancellationToken(), ignored -> {}), archive, 0);
            try (ActivityScenario<AtomSpectraSpectrogram> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                try {
                    worker.execute(() -> {
                        try { gate.await(10, TimeUnit.SECONDS); }
                        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                    });
                    AtomicReference<Context> ui = new AtomicReference<>();
                    screen.onActivity(activity -> {
                        ui.set(activity);
                        SpectrogramSearchDialog dialog = new SpectrogramSearchDialog(activity, archive, null);
                        active[0] = dialog;
                        dialog.show();
                    });
                    InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                    final View optionsRoot = visibleSearchOptionsRoot();
                    assertNotNull("Missing search options", optionsRoot);
                    screen.onActivity(activity -> {
                        View start = findClickableText(optionsRoot, activity.getString(R.string.search_start));
                        assertNotNull(start);
                        start.performClick();
                        assertNotNull(findClickableText(optionsRoot, activity.getString(android.R.string.cancel)));
                        assertNotNull(active[0]);
                        active[0].close(true);
                        active[0] = null;
                    });
                    gate.countDown();
                    awaitStaticWorker(SpectrogramSearchDialog.class, "WORKER");
                    flushMainLooper();
                    screen.onActivity(activity -> {
                        SpectrogramSearchDialog dialog = new SpectrogramSearchDialog(activity, archive, null);
                        active[0] = dialog;
                        dialog.show();
                    });
                    InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                    assertNotNull("Restored deferred results", findVisibleClickableText(
                            ui.get().getString(R.string.search_edit)));
                    assertNotNull("Restored retry action", findVisibleClickableText(
                            ui.get().getString(R.string.search_new)));
                    assertNull("Completed search must replace options", visibleSearchOptionsRoot());
                } finally {
                    gate.countDown();
                    InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                        if (active[0] != null) {
                            active[0].close(false);
                            active[0] = null;
                        }
                    });
                }
            }
        } finally {
            gate.countDown();
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                if (active[0] != null) {
                    active[0].close(false);
                    active[0] = null;
                }
            });
            try { awaitStaticWorker(SpectrogramSearchDialog.class, "WORKER"); }
            catch (Exception ignored) { }
            data.clear();
            data.setLimit(AtomSpectraSpectrogramData.MAX_ROWS);
            restorePreferences(savedPreferences);
            viewState.loadFromPreferences(PrefHelper.getASSharedPreferences(app));
            viewState.band = oldBand;
            viewState.chartMask = oldMask;
            viewState.chartsFromZero = oldFromZero;
            viewState.comparison = oldComparison;
            deleteQuietly(file);
        }
    }

    @Test public void deferredStaleAndFailedSearchResultsRespectClosedWindow() throws Exception {
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState viewState = SpectrogramUIViewState.instance;
        Map<String, ?> savedPreferences = savePreferences();
        SpectrogramBand oldBand = viewState.band;
        int oldMask = viewState.chartMask;
        boolean oldFromZero = viewState.chartsFromZero;
        SpectrogramComparison.Mode oldComparison = viewState.comparison;
        ExecutorService worker = staticWorker(SpectrogramSearchDialog.class, "WORKER");
        CountDownLatch gate = new CountDownLatch(1);
        SpectrogramSearchDialog[] active = new SpectrogramSearchDialog[1];
        File file = null;
        data.clear();
        data.setLimit(AtomSpectraSpectrogramData.MAX_ROWS);
        try {
            file = writeCoverageRecording("android-search-stale");
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(new SpectrogramArchive.Part(file, 8, new CancellationToken()));
            data.replace(archive.window(0, 1, new CancellationToken(), ignored -> {}), archive, 0);
            try (ActivityScenario<AtomSpectraSpectrogram> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                try {
                    AtomicReference<Context> ui = new AtomicReference<>();
                    screen.onActivity(activity -> {
                        ui.set(activity);
                        SpectrogramSearchDialog dialog = new SpectrogramSearchDialog(activity, archive, null);
                        active[0] = dialog;
                        dialog.show();
                    });
                    InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                    final View firstRoot = visibleSearchOptionsRoot();
                    assertNotNull("Missing search options", firstRoot);
                    screen.onActivity(activity -> {
                        View start = findClickableText(firstRoot, activity.getString(R.string.search_start));
                        assertNotNull(start);
                        start.performClick();
                        try {
                            awaitStaticWorker(SpectrogramSearchDialog.class, "WORKER");
                        } catch (Exception e) {
                            throw new AssertionError(e);
                        }
                        assertNotNull(findClickableText(firstRoot,
                                activity.getString(android.R.string.cancel)));
                        assertNotNull(active[0]);
                        active[0].close(false);
                        active[0] = null;
                    });
                    flushMainLooper();
                    screen.onActivity(activity -> {
                        SpectrogramSearchDialog dialog = new SpectrogramSearchDialog(activity, archive, null);
                        active[0] = dialog;
                        dialog.show();
                    });
                    InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                    assertNotNull("Stale completion must not replace options", visibleSearchOptionsRoot());
                    assertNotNull(findVisibleClickableText(ui.get().getString(R.string.search_start)));
                    assertNull(findVisibleClickableText(ui.get().getString(R.string.search_edit)));
                    final View secondRoot = visibleSearchOptionsRoot();
                    assertNotNull(secondRoot);
                    worker.execute(() -> {
                        try { gate.await(10, TimeUnit.SECONDS); }
                        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                    });
                    screen.onActivity(activity -> {
                        archive.failure = new IOException("deferred search failure");
                        View start = findClickableText(secondRoot, activity.getString(R.string.search_start));
                        assertNotNull(start);
                        start.performClick();
                        assertNotNull(active[0]);
                        active[0].close(true);
                        active[0] = null;
                    });
                    gate.countDown();
                    awaitStaticWorker(SpectrogramSearchDialog.class, "WORKER");
                    flushMainLooper();
                    screen.onActivity(activity -> {
                        SpectrogramSearchDialog dialog = new SpectrogramSearchDialog(activity, archive, null);
                        active[0] = dialog;
                        dialog.show();
                    });
                    InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                    assertNotNull("Deferred failure must restore options", visibleSearchOptionsRoot());
                    assertNotNull(findVisibleClickableText(ui.get().getString(R.string.search_start)));
                    assertNull(findVisibleClickableText(ui.get().getString(R.string.search_edit)));
                    assertTrue("Deferred failure must be visible",
                            hasVisibleTextContaining("deferred search failure"));
                } finally {
                    gate.countDown();
                    InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                        if (active[0] != null) {
                            active[0].close(false);
                            active[0] = null;
                        }
                    });
                }
            }
        } finally {
            gate.countDown();
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                if (active[0] != null) {
                    active[0].close(false);
                    active[0] = null;
                }
            });
            try { awaitStaticWorker(SpectrogramSearchDialog.class, "WORKER"); }
            catch (Exception ignored) { }
            data.clear();
            data.setLimit(AtomSpectraSpectrogramData.MAX_ROWS);
            restorePreferences(savedPreferences);
            viewState.loadFromPreferences(PrefHelper.getASSharedPreferences(app));
            viewState.band = oldBand;
            viewState.chartMask = oldMask;
            viewState.chartsFromZero = oldFromZero;
            viewState.comparison = oldComparison;
            deleteQuietly(file);
        }
    }
}
