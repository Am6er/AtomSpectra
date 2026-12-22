package org.fe57.atomspectra;

import org.junit.Test;
import static org.junit.Assert.*;

public class SpectrogramRecorderTest {
    private Spectrum spectrum(long count, double seconds) {
        return new Spectrum(2).setSpectrum(new long[]{count, 0}).setSpectrumTime(seconds);
    }
    @Test public void checksCounterAndTimeResets() {
        Spectrum first = spectrum(100, 10);
        assertTrue(SpectrogramRecorder.continuous(first, spectrum(130, 15)));
        assertFalse(SpectrogramRecorder.continuous(first, spectrum(90, 15)));
        assertFalse(SpectrogramRecorder.continuous(first, spectrum(130, 1)));
    }
}
