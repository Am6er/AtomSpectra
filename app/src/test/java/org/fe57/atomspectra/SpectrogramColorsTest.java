package org.fe57.atomspectra;

import org.junit.Test;

import static org.junit.Assert.*;

public class SpectrogramColorsTest {
    @Test public void weakComparisonRatesKeepTheirSignWithoutChangingNormalPrecision() {
        java.util.Locale locale = java.util.Locale.getDefault();
        java.text.DecimalFormat small = new java.text.DecimalFormat("0.##E0");
        for (double value : new double[]{.0001, -.0001, 1.e-12, -1.32e-8}) {
            assertEquals(small.format(value), SpectrogramProbe.rate(value));
            assertEquals(small.format(value), SpectrogramProbe.rate(value, true));
            assertEquals((value > 0 ? "+" : "") + small.format(value), SpectrogramProbe.netRate(value));
        }
        assertEquals(small.format(.00499), SpectrogramProbe.rate(.00499));
        assertEquals(String.format(locale, "%.2f", .005), SpectrogramProbe.rate(.005));
        assertEquals(String.format(locale, "%.3f", .0005), SpectrogramProbe.rate(.0005, true));
        assertEquals(String.format(locale, "%+.3f", .0005), SpectrogramProbe.netRate(.0005));
        assertEquals(String.format(locale, "%.2f", 10d), SpectrogramProbe.rate(10));
        assertEquals(String.format(locale, "%+.3f", 0d), SpectrogramProbe.netRate(-0d));
        for (double invalid : new double[]{Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
            assertEquals("—", SpectrogramProbe.netRate(invalid));
            assertEquals("—", SpectrogramProbe.rate(invalid));
        }
    }

    @Test public void previewTicksFollowTheSelectedTransferCurve() {
        assertEquals(4, AtomSpectraSpectrogramPreviewView.midpoint("lin", 8, 1), 0);
        assertEquals(2, AtomSpectraSpectrogramPreviewView.midpoint("sqrt", 8, 1), 0);
        assertEquals(3, AtomSpectraSpectrogramPreviewView.midpoint("log", 15, 1), 1e-12);
    }

    @Test public void sharedChannelAxisKeepsPreferredStepsAcrossDecadesAndInvalidSpans() {
        double[][] choices = {
                {.99, 1}, {1.01, 2}, {2.01, 2.5}, {2.51, 3}, {3.04, 3},
                {3.06, 4}, {4.01, 5}, {5.01, 6}, {6.01, 7.5}, {7.51, 10}
        };
        for (double decade : new double[]{.001, 1, 1000}) {
            for (double[] choice : choices) {
                double span = decade * choice[0];
                assertEquals("span " + span, decade * choice[1],
                        AtomSpectraSpectrogramPreviewView.niceAxisStep(span), decade * 1e-10);
            }
        }
        for (double span : new double[]{0, -1, Double.NaN, Double.POSITIVE_INFINITY})
            assertEquals(1, AtomSpectraSpectrogramPreviewView.niceAxisStep(span), 0);
    }

    @Test public void limitsShowAtMostTwoFractionDigits() {
        assertEquals("4.87", SpectrogramColors.number(4.8666667938));
        assertEquals("0.09", SpectrogramColors.number(0.086666));
        assertEquals("0", SpectrogramColors.number(0.001));
        assertEquals("1.2", SpectrogramColors.number(1.2));
        assertEquals("12", SpectrogramColors.number(12));
    }

    @Test public void limitFieldsAllowEditingButNotAThirdFractionDigit() {
        for (String value : new String[]{"", "4", "4.", "4.8", "4.87", "0,09", ".", ",", ".09", ",5", "000.00"})
            assertTrue(value, SpectrogramColors.validInput(value));
        for (String value : new String[]{"4.866", "0,001", "4.8.7", "4,8.7", "-1", "+1", "2e3", "NaN", "∞", "1 000", "１.２"})
            assertFalse(value, SpectrogramColors.validInput(value));
    }
}
