package org.fe57.atomspectra;

import org.junit.Test;
import static org.junit.Assert.*;

public class SpectrogramTimeTest {
    @Test public void acceptsEachPrecisionIndependently() {
        long a = SpectrogramTime.parse(1700000000000L, "22:40");
        assertEquals(3115000, SpectrogramTime.parse(a, "23:31:55") - a);
        assertEquals(500, SpectrogramTime.parse(a, "22:40:00.5") - a);
        assertEquals(50, SpectrogramTime.parse(a, "22:40:00,05") - a);
        assertEquals(3, SpectrogramTime.parse(a, "22:40:00.003") - a);
        assertEquals("22:40", SpectrogramTime.clock(a));
        assertEquals("24:00:00.001", SpectrogramTime.length(86400001));
    }

    @Test public void rejectsRolloverAndGarbage() {
        for (String text : new String[]{"24:00","10:60","10:00:60","10:00:00.1234","12:12x","", "12:1"})
            assertThrows(IllegalArgumentException.class, () -> SpectrogramTime.parse(1700000000000L, text));
    }

    @Test public void clockAndDurationFormattingCarryWithoutTimeOverflow() {
        java.util.TimeZone previous = java.util.TimeZone.getDefault();
        try {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"));
            assertEquals(86_399_999L, SpectrogramTime.parse(43_200_000L, "23:59:59.999"));
            assertEquals(0L, SpectrogramTime.parse(43_200_000L, "00:00:00.000"));
            assertEquals("00:00", SpectrogramTime.clock(0L));
            assertEquals("00:00:59.999", SpectrogramTime.clock(59_999L));
            assertEquals("00:01", SpectrogramTime.clock(60_000L));
            assertEquals("00:59:59.999", SpectrogramTime.clock(3_599_999L));
            assertEquals("01:00", SpectrogramTime.clock(3_600_000L));
            assertEquals("23:59:59.999", SpectrogramTime.clock(86_399_999L));
            assertEquals("00:00", SpectrogramTime.clock(86_400_000L));
            assertEquals("23:59:59.999", SpectrogramTime.clock(-1L));
            assertEquals("07:12:55.807", SpectrogramTime.clock(Long.MAX_VALUE));
            assertEquals("00:00:00", SpectrogramTime.length(0L));
            assertEquals("00:00:00.999", SpectrogramTime.length(999L));
            assertEquals("00:00:01", SpectrogramTime.length(1000L));
            assertEquals("00:00:59.999", SpectrogramTime.length(59_999L));
            assertEquals("00:01:00", SpectrogramTime.length(60_000L));
            assertEquals("00:59:59.999", SpectrogramTime.length(3_599_999L));
            assertEquals("01:00:00", SpectrogramTime.length(3_600_000L));
            assertEquals("24:00:00", SpectrogramTime.length(86_400_000L));
            assertEquals("2562047788015:12:55.807", SpectrogramTime.length(Long.MAX_VALUE));
        } finally { java.util.TimeZone.setDefault(previous); }
    }
}
