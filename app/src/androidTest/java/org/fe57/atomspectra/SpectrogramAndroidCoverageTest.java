package org.fe57.atomspectra;

import android.content.Context;
import android.content.ContextWrapper;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorManager;
import android.location.Location;
import android.os.SystemClock;
import android.view.View;
import android.widget.EditText;
import android.widget.TextView;

import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class SpectrogramAndroidCoverageTest {
    private final Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();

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
}
