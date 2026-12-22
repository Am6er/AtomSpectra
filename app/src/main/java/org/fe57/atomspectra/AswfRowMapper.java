package org.fe57.atomspectra;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.LinkedHashMap;
import java.util.Map;
import android.location.Location;

final class AswfRowMapper {
    static byte[] number(float value) {
        return ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(value).array();
    }
    static Map<Integer, byte[]> fields(long[] counts, double seconds, double[] calibration,
                                       SensitivityProfile profile, Location location, float pressure, Integer temperature) {
        Map<Integer, byte[]> result = new LinkedHashMap<>();
        if (location != null && !MapHelper.isFiniteInRange(location.getLatitude(), location.getLongitude()))
            location = null;
        if (location != null) {
            result.put(1, ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
                    .putDouble(location.getLatitude()).putDouble(location.getLongitude()).array());
        }
        if (temperature != null) result.put(3, number(temperature.floatValue()));
        double[] dose = DeltaDoseCalculator.calculate(counts, seconds, calibration, profile);
        if (dose != null) {
            putDose(result, 2, 11, (float) dose[0], (float) dose[1]);
            putDose(result, 12, 13, (float) dose[2], (float) dose[3]);
        }
        if (location != null) {
            if (location.getTime() > 0 && location.getTime() <= Long.MAX_VALUE / 10000)
                result.put(14, ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(location.getTime()*10000).array());
            if (location.hasAccuracy() && valid(location.getAccuracy())) result.put(15, number(location.getAccuracy()));
            if (location.hasAltitude() && Float.isFinite((float) location.getAltitude())) result.put(16, number((float)location.getAltitude()));
            if (location.hasSpeed() && valid(location.getSpeed())) {
                result.put(17, number(location.getSpeed()));
                if (android.os.Build.VERSION.SDK_INT >= 26 && location.hasSpeedAccuracy()
                        && valid(location.getSpeedAccuracyMetersPerSecond()))
                    result.put(19, number(location.getSpeedAccuracyMetersPerSecond()));
            }
            String provider = location.getProvider();
            if (provider != null && !provider.isEmpty()) result.put(20, new byte[]{(byte)("gps".equals(provider) ? 1 : "network".equals(provider) ? 2 : 0)});
        }
        float mmHg = (float) (pressure * 100.0 / 133.322387415);
        if (Float.isFinite(mmHg) && mmHg > 0) result.put(18, number(mmHg));
        return result;
    }

    private static boolean valid(float v) { return Float.isFinite(v) && v >= 0; }

    private static void putDose(Map<Integer, byte[]> fields, int tag, int errorTag, float value, float error) {
        if (!valid(value)) return;
        fields.put(tag, number(value));
        if (value > 0 && valid(error)) fields.put(errorTag, number(error));
    }
}
