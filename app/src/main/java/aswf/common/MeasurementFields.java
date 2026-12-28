package aswf.common;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Map;

/** Wire rules for tags 11 to 20. They are opaque extensions in v7 and measurements in v8. */
public enum MeasurementFields {
    V7, V8;

    /** Returns -1 if this wire version does not prescribe a length for the tag. */
    public int fixedSize(int id) {
        if (this == V7 || id < 11 || id > 20) return -1;
        return id == 14 ? 8 : id == 20 ? 1 : 4;
    }

    /**
     * Validate the complete fields and any next tag whose value has not arrived.
     * The codec has already checked standard fields, tag order and uniqueness.
     */
    public void validate(Map<Integer, byte[]> fields, long duration, int pending) throws IOException {
        if (this == V7) return;
        for (int id = 11; id <= 20; id++) {
            byte[] value = fields.get(id);
            if (value == null) continue;
            if (value.length != fixedSize(id)) throw new IOException("invalid v8 field length");
            if (id != 14 && id != 20) {
                float v = little(value).getFloat(0);
                if (Float.isInfinite(v) || Float.isNaN(v) || (id != 16 && v < 0) || (id == 18 && v == 0))
                    throw new IOException("invalid v8 value");
            }
            if (id == 14 && little(value).getLong(0) == Long.MIN_VALUE)
                throw new IOException("invalid v8 field relationship");
            checkPrerequisites(fields, duration, id);
        }
        if (pending != 0) checkPrerequisites(fields, duration, pending);
    }

    // Every prerequisite is in the row header or has a smaller tag number.
    private static void checkPrerequisites(Map<Integer, byte[]> fields, long duration, int id)
            throws IOException {
        if (id == 11 && (!fields.containsKey(2) || little(fields.get(2)).getFloat(0) <= 0)
                || id == 12 && duration == 0
                || id == 13 && (!fields.containsKey(12) || little(fields.get(12)).getFloat(0) <= 0)
                || (id == 14 || id == 15 || id == 20) && !fields.containsKey(1)
                || id == 19 && !fields.containsKey(17))
            throw new IOException("invalid v8 field relationship");
    }

    private static ByteBuffer little(byte[] value) {
        return ByteBuffer.wrap(value).order(ByteOrder.LITTLE_ENDIAN);
    }
}
