package org.fe57.atomspectra;

import org.junit.Test;
import static org.junit.Assert.*;

public class SpectrogramBandTest {
    @Test public void originalChannelAndFractionalEnergyDoNotIncludeAdjacentChannels() {
        long[] counts = new long[8192];
        counts[8104] = 100;
        counts[8105] = 6;
        counts[8106] = 200;
        assertEquals(3, new SpectrogramBand(false, 8105, 8105).rate(counts, 2, null), 0);
        SpectrogramBand energy = new SpectrogramBand(true, 2026.25, 2026.25);
        assertEquals(3, energy.rate(counts, 2, new double[]{0, .25}), 0);
        assertEquals(50, energy.rate(counts, 2, new double[]{.25, .25}), 0);
        assertTrue(Double.isNaN(energy.rate(counts, 2, new double[]{})));
        assertTrue(Double.isNaN(energy.rate(counts, 0, new double[]{0, .25})));
    }

    @Test public void fullBandAndFittedImageKeepOriginalEdgeChannels() {
        long[] counts = new long[8192];
        counts[8191] = 8;
        assertEquals(8191, SpectrogramBand.FULL.upperChannel(counts.length), 0);
        assertEquals(4, SpectrogramBand.FULL.rate(counts, 2, null), 0);
        float[] row = new float[512];
        for (int i = 0; i < row.length; i++) {
            row[i] = 42;
            int pixel = ((i + 1) * 270 - 1) / row.length;
            assertEquals(42, AtomSpectraSpectrogramView.pixelPeak(row, pixel, 270), 0);
            row[i] = 0;
        }
    }

    @Test public void nonMonotoneGridAndDisplayTransforms() {
        SpectrogramBand band = new SpectrogramBand(true, 1, 1);
        assertEquals(8, band.rate(new long[]{3, 10, 5}, 1, new double[]{1, -2, 1}), 0);
        assertEquals(4, SpectrogramChartsView.scaled(0, 4, AtomSpectraSpectrogramView.SCALE_LIN), 0);
        assertEquals(2, SpectrogramChartsView.scaled(1, 4, AtomSpectraSpectrogramView.SCALE_SQRT), 0);
        assertEquals(Math.log(5), SpectrogramChartsView.scaled(0, 4, AtomSpectraSpectrogramView.SCALE_LOG), 1e-12);
        assertEquals(0, SpectrogramChartsView.scaled(1, 0, AtomSpectraSpectrogramView.SCALE_LOG), 0);
        assertEquals(-8, SpectrogramChartsView.scaled(SpectrogramChartsView.ALT, -8, AtomSpectraSpectrogramView.SCALE_LOG), 0);
    }

    @Test public void usbDriverCannotIdentifyASpecificInstrument() {
        String driver = "usb:1234:5678";
        assertNull(SpectrogramRecovery.usbIdentity(driver, null));
        assertNull(SpectrogramRecovery.usbIdentity(driver, "00000000"));
        assertNotEquals(SpectrogramRecovery.usbIdentity(driver, "1234"), SpectrogramRecovery.usbIdentity(driver, "2222"));
    }
}
