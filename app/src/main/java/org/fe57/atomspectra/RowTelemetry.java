package org.fe57.atomspectra;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Collections;
import java.util.Map;

/** Missing measurements are NaN, including missing position. Zero is a measured value. */
final class RowTelemetry {
    static final RowTelemetry EMPTY = new RowTelemetry(Collections.emptyMap(), false);
    final double latitude, longitude, temperature, dose, doseError, compensated, compensatedError, fixMillis,
            accuracy, altitude, speed, pressure, speedAccuracy, provider;

    static RowTelemetry position(double lat, double lon) {
        return decode(Collections.singletonMap(1, ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
                .putDouble(lat).putDouble(lon).array()), false);
    }

    static RowTelemetry decode(Map<Integer, byte[]> fields, boolean v8) {
        return fields.isEmpty() ? EMPTY : new RowTelemetry(fields, v8);
    }

    private RowTelemetry(Map<Integer, byte[]> f, boolean v8) {
        ByteBuffer gps = field(f, 1);
        latitude = gps == null ? Double.NaN : gps.getDouble();
        longitude = gps == null ? Double.NaN : gps.getDouble();
        dose = value(f, 2);
        temperature = value(f, 3);
        // Tags 11–20 can have unrelated meanings in v7.
        if (!v8) f = Collections.emptyMap();
        doseError = value(f, 11);
        compensated = value(f, 12);
        compensatedError = value(f, 13);
        ByteBuffer fix = field(f, 14);
        fixMillis = fix == null ? Double.NaN : fix.getLong() / 10000.0;
        accuracy = value(f, 15);
        altitude = value(f, 16);
        speed = value(f, 17);
        pressure = value(f, 18);
        speedAccuracy = value(f, 19);
        provider = f.containsKey(20) ? f.get(20)[0] & 255 : Double.NaN;
    }

    private static double value(Map<Integer, byte[]> f, int tag) {
        ByteBuffer b = field(f, tag);
        return b == null ? Double.NaN : b.getFloat();
    }

    private static ByteBuffer field(Map<Integer, byte[]> f, int tag) {
        byte[] bytes = f.get(tag);
        return bytes == null ? null : ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
    }
}
