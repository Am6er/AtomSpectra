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
    private int stops;

    private static class Session extends AtomSpectraService {
        Session(Context app) { attachBaseContext(app); }
        @Override public void sendBroadcast(Intent ignored) {}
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
                        case "deviceId": return "0000";
                        case "connectionPhase": return ConnectionPhase.NONE;
                        case "isAppendSource": return false;
                        case "requestStart": start.countDown(); break;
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

    private File resume() throws Exception {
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
        SpectrogramCatalog.register(app, file, java.util.UUID.randomUUID().toString());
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
}
