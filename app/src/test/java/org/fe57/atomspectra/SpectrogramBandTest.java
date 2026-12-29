package org.fe57.atomspectra;

import org.junit.Test;
import static org.junit.Assert.*;

public class SpectrogramBandTest {
    @Test public void probeUsesTheSameChannelAsTheCompressedPixel() {
        float[] row = {Float.NaN, 4, -9, 0, 3, 5, 1};
        assertEquals(1, AtomSpectraSpectrogramView.peakColumn(row, 0, 2, false));
        assertEquals(2, AtomSpectraSpectrogramView.peakColumn(row, 0, 2, true));
        assertEquals(5, AtomSpectraSpectrogramView.peakColumn(row, 1, 2, true));
    }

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
    }

    @Test public void chartScaleDependsOnFractionOfAxisNotPhysicalUnits() {
        for (int type : new int[]{SpectrogramChartsView.ALL, SpectrogramChartsView.PEAK,
                SpectrogramChartsView.BAND, SpectrogramChartsView.DOSE, SpectrogramChartsView.COMP}) {
            for (double high : new double[]{.08, .5, 200, 3000}) {
                double v = high / 4;
                assertEquals(.25, SpectrogramChartsView.fraction(type, v, 0, high, "lin"), 1e-12);
                assertEquals(.5, SpectrogramChartsView.fraction(type, v, 0, high, "sqrt"), 1e-12);
                assertEquals(Math.log(64.75) / Math.log(256),
                        SpectrogramChartsView.fraction(type, v, 0, high, "log"), 1e-12);
                assertEquals(0, SpectrogramChartsView.fraction(type, 0, 0, high, "log"), 0);
                assertEquals(1, SpectrogramChartsView.fraction(type, high, 0, high, "log"), 1e-12);
            }
        }
        assertEquals(0, SpectrogramChartsView.fraction(SpectrogramChartsView.DOSE, 0, 0, 0, "log"), 0);
        assertEquals(.25, SpectrogramChartsView.fraction(SpectrogramChartsView.ALT, -8, -10, -2, "log"), 0);
        assertEquals(.5, SpectrogramChartsView.fraction(SpectrogramChartsView.ALL, 15, 10, 30, "sqrt"), 0);
    }

    @Test public void usbDriverCannotIdentifyASpecificInstrument() {
        String driver = "usb:1234:5678";
        assertNull(SpectrogramRecovery.usbIdentity(driver, null));
        assertNull(SpectrogramRecovery.usbIdentity(driver, "00000000"));
        assertNotEquals(SpectrogramRecovery.usbIdentity(driver, "1234"), SpectrogramRecovery.usbIdentity(driver, "2222"));
    }

    @Test public void bandRateUsesInclusiveChannelsAndRejectsNonPositiveExposure() {
        long[] counts = {3, 7, 11, 13};
        assertEquals(34, SpectrogramBand.FULL.rate(counts, 1, null), 0);
        assertEquals(34, new SpectrogramBand(false, 0, 4).rate(counts, 1, null), 0); // clipped to last channel
        assertEquals(13, new SpectrogramBand(false, 3, 3.75).rate(counts, 1, null), 0);
        assertEquals(11, new SpectrogramBand(false, 1.000001, 2.999999).rate(counts, 1, null), 0);
        assertEquals(24, new SpectrogramBand(false, 2, 3.000001).rate(counts, 1, null), 0);
        assertEquals(0, new SpectrogramBand(false, 3.000001, 3.999999).rate(counts, 1, null), 0);
        assertTrue(Double.isNaN(new SpectrogramBand(false, 4, 5).rate(counts, 1, null)));
        assertTrue(Double.isNaN(new SpectrogramBand(false, 0, -0.000001).rate(counts, 1, null)));
        assertTrue(Double.isNaN(new SpectrogramBand(false, 0, 1).rate(counts, 0, null)));
        assertTrue(Double.isNaN(new SpectrogramBand(false, 0, 1).rate(counts, -1, null)));
        double[] linear = {0, 1};
        assertEquals(18, new SpectrogramBand(true, 1, 2).rate(counts, 1, linear), 0);
        assertEquals(3, new SpectrogramBand(true, -0.5, 0).rate(counts, 1, linear), 0);
        assertEquals(0, new SpectrogramBand(true, 3.000001, 4).rate(counts, 1, linear), 0);
        assertTrue(Double.isNaN(new SpectrogramBand(true, 0, 1).rate(counts, 1, new double[]{0})));
        assertTrue(Double.isNaN(new SpectrogramBand(true, 0, 1).rate(counts, 0, linear)));
        assertEquals(0, new SpectrogramBand(true, 0, 1).rate(new long[0], 1, linear), 0);
        assertTrue(Double.isNaN(SpectrogramBand.FULL.rate(new long[0], 1, null)));
        assertEquals(6, SpectrogramBand.FULL.upperChannel(7), 0);
        assertEquals(0, SpectrogramBand.FULL.upperChannel(0), 0);
    }

    @Test public void channelBandAppliesFractionalOriginalChannelBoundsAndRejectsUntimedData() {
        long[] counts = {10, 20, 30, 40, 50};
        double[] calibration = {0, 1};
        assertEquals(35d, new SpectrogramBand(false, 1.2, 3.9).rate(counts, 2d, calibration), 0d);
        assertEquals(45d, new SpectrogramBand(false, 1d, 3d).rate(counts, 2d, calibration), 0d);
        assertEquals(15d, new SpectrogramBand(false, 1.01, 2.99).rate(counts, 2d, calibration), 0d);
        assertEquals(5d, new SpectrogramBand(false, -.9d, .9d).rate(counts, 2d, calibration), 0d);
        assertEquals(75d, new SpectrogramBand(false, -Double.MAX_VALUE, Double.POSITIVE_INFINITY)
                .rate(counts, 2d, calibration), 0d);
        assertEquals(25d, new SpectrogramBand(false, 3.9d, 99d).rate(counts, 2d, calibration), 0d);
        assertTrue(Double.isNaN(new SpectrogramBand(false, 5d, Double.POSITIVE_INFINITY)
                .rate(counts, 2d, calibration)));
        assertTrue(Double.isNaN(new SpectrogramBand(false, -1d, -.1d)
                .rate(counts, 2d, calibration)));
        assertTrue(Double.isNaN(new SpectrogramBand(false, 0d, 0d)
                .rate(new long[0], 2d, calibration)));
        SpectrogramBand single = new SpectrogramBand(false, 0d, 0d);
        for (double seconds : new double[]{0d, -1d, Double.NaN})
            assertTrue(Double.isNaN(single.rate(counts, seconds, calibration)));
    }

    @Test public void energyBandUsesInclusiveCurveLimitsAndRebuildsMaskForChangedInputs() {
        double[] curve = {4, -4, 1};
        long[] counts = {1, 2, 4, 8, 16};
        long[] longer = {1, 2, 4, 8, 16, 32, 64};
        assertEquals(2.5d, new SpectrogramBand(true, 1d, 1d).rate(counts, 4d, curve), 0d);
        assertEquals(1d, new SpectrogramBand(true, 0d, 0d).rate(counts, 4d, curve), 0d);

        SpectrogramBand bound = new SpectrogramBand(true, 16d, 16d);
        assertEquals(0d, bound.rate(counts, 4d, curve), 0d);
        assertEquals(16d, bound.rate(longer, 4d, curve), 0d);
        assertEquals(0d, bound.rate(counts, 4d, curve), 0d);
        double quadratic = curve[2];
        try {
            curve[2] = 0d;
            assertEquals(0d, bound.rate(longer, 4d, curve), 0d);
        } finally {
            curve[2] = quadratic;
        }
        assertEquals(16d, bound.rate(longer, 4d, curve), 0d);
        for (double seconds : new double[]{0d, -1d, Double.NaN})
            assertTrue(Double.isNaN(bound.rate(counts, seconds, curve)));
        assertTrue(Double.isNaN(new SpectrogramBand(true, 0d, 4d)
                .rate(new long[]{1}, 2d, new double[]{0d})));
    }
}
