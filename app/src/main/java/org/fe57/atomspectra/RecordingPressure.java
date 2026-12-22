package org.fe57.atomspectra;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.SystemClock;

final class RecordingPressure implements SensorEventListener {
    private final SensorManager manager;
    private volatile float value = Float.NaN;
    private volatile long timestamp;
    private boolean registered;
    RecordingPressure(Context context) {
        manager = (SensorManager) context.getSystemService(Context.SENSOR_SERVICE);
    }
    void start() {
        if (registered || manager == null) return;
        Sensor sensor = manager.getDefaultSensor(Sensor.TYPE_PRESSURE);
        if (sensor != null) registered = manager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_NORMAL);
    }
    void stop() {
        if (registered) manager.unregisterListener(this);
        registered = false;
        timestamp = 0;
    }
    float current() {
        long age = SystemClock.elapsedRealtime() - timestamp;
        return registered && timestamp > 0 && age >= 0 && age < 60000 ? value : Float.NaN;
    }
    public void onSensorChanged(SensorEvent event) {
        value = event.values[0];
        timestamp = event.timestamp / 1000000L;
    }
    public void onAccuracyChanged(Sensor sensor, int accuracy) {}
}
