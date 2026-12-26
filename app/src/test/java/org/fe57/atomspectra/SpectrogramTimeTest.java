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
}
