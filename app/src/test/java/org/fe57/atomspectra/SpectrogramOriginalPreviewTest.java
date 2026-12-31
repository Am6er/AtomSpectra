package org.fe57.atomspectra;

import org.junit.Test;

import static org.junit.Assert.*;

public class SpectrogramOriginalPreviewTest {
    @Test public void denseBarProbeUsesThePeakInsideTheTappedPixel() {
        double[] values = new double[8192];
        values[2048] = 100;
        values[2051] = -21;
        values[2058] = 300;
        assertEquals(2048, AtomSpectraSpectrogramPreviewView.barChannel(
                values, null, 0, 8191, 8191, 400, 100, false));
        assertEquals(2051, AtomSpectraSpectrogramPreviewView.barChannel(
                values, null, 0, 8191, 8191, 400, 100, true));
        assertEquals(2058, AtomSpectraSpectrogramPreviewView.barChannel(
                values, null, 0, 8191, 8191, 400, 101, false));
        values[8191] = 500;
        values[8190] = 200;
        assertEquals(8190, AtomSpectraSpectrogramPreviewView.barChannel(
                null, values, 4096, 8190, 4095, 400, 399, false));
    }

    @Test public void gaussianPeakUsesTheSameFilterAndSourceEdgesAtEveryResolution() throws Exception {
        for (int n : new int[]{1024, 2048, 4096, 8192}) {
            long[] counts = new long[n];
            for (int i = 0; i < n; i++) {
                double x = (i - n / 2) / 16.0;
                counts[i] = Math.round(10000 * Math.exp(-4 * Math.log(2) * x * x));
            }
            SpectrogramRangeExporter.Sum sum = new SpectrogramRangeExporter.Sum();
            sum.add(counts, 2000000, 0, new double[]{0, 1}, "A");
            double[] weights = new double[15];
            java.util.Arrays.fill(weights, 1.0 / weights.length);
            double[] compact = AtomSpectraSpectrogramPreviewView.filter(
                    SpectrogramSelectionPreview.rates(sum, false), null, weights, false);
            double[] full = AtomSpectraSpectrogramPreviewView.filter(
                    SpectrogramEventAnalysis.rates(sum), null, weights, false);
            assertArrayEquals(full, compact, 0);
            assertEquals(n / 2, AtomSpectraSpectrogramPreviewView.originalEdge(512, n));
            assertEquals(n, AtomSpectraSpectrogramPreviewView.originalEdge(1024, n));
            assertTrue(compact[n / 2] > compact[n / 2 - 1]);
        }
    }

    @Test public void fastHistoryHasItsOwnBoundedBudget() {
        long enough = 160L << 20;
        assertEquals(788, SpectrogramMemory.historyRows(330, 0, 3072, enough));
        assertEquals(4096, SpectrogramMemory.historyRows(330, 12, 3072, enough));
        assertEquals(1024, SpectrogramMemory.historyRows(330, 12, 1024, enough));
        assertEquals(512, SpectrogramMemory.historyRows(330, 12, 512, enough));
        assertTrue(SpectrogramMemory.historyRows(330, 12, 3072, 96L << 20) < 4096);
    }

    @Test public void wideSpectraKeepNeighboringPeaksBeforeFilteringAndComparison() throws Exception {
        long[] signal = new long[8192], reference = new long[8192];
        signal[4098] = 100;
        signal[4099] = 20;
        signal[8191] = 9000000;
        reference[4099] = 24;
        SpectrogramRangeExporter.Sum fg = new SpectrogramRangeExporter.Sum();
        SpectrogramRangeExporter.Sum bg = new SpectrogramRangeExporter.Sum();
        fg.add(signal, 2000000, 0, new double[]{1, 2, .001}, "A");
        bg.add(reference, 4000000, 0, new double[]{1, 2, .001}, "A");

        double[] a = SpectrogramSelectionPreview.rates(fg, true);
        double[] b = SpectrogramSelectionPreview.rates(bg, true);
        assertEquals(8192, a.length);
        assertEquals(50, a[4098], 0);
        assertEquals(10, a[4099], 0);
        assertEquals(6, b[4099], 0);
        assertEquals(0, a[8191], 0);
        assertEquals(4500000, SpectrogramSelectionPreview.rates(fg, false)[8191], 0);

        double[] filtered = AtomSpectraSpectrogramPreviewView.filter(a, null, new double[]{.25, .5, .25}, true);
        assertEquals(12.5, filtered[4097], 0);
        assertEquals(27.5, filtered[4098], 0);
        assertEquals(17.5, filtered[4099], 0);
        assertEquals(2.5, filtered[4100], 0);
    }

    @Test public void energyCoordinatesUseOriginalChannelForEveryPoint() {
        double[] energies = SpectrogramSelectionPreview.energies(8192, new double[]{1, 2, .001});
        assertEquals(8192, energies.length);
        for (int i : new int[]{0, 1, 4098, 4099, 8191})
            assertEquals(1 + 2.0 * i + .001 * i * i, energies[i], 1e-8);
    }
}
