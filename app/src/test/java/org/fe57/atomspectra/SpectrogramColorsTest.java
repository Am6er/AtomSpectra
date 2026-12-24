package org.fe57.atomspectra;

import org.junit.Test;

import static org.junit.Assert.*;

public class SpectrogramColorsTest {
    @Test public void previewTicksFollowTheSelectedTransferCurve() {
        assertEquals(4, AtomSpectraSpectrogramPreviewView.midpoint("lin", 8, 1), 0);
        assertEquals(2, AtomSpectraSpectrogramPreviewView.midpoint("sqrt", 8, 1), 0);
        assertEquals(3, AtomSpectraSpectrogramPreviewView.midpoint("log", 15, 1), 1e-12);
    }

    @Test public void limitsShowAtMostTwoFractionDigits() {
        assertEquals("4.87", SpectrogramColors.number(4.8666667938));
        assertEquals("0.09", SpectrogramColors.number(0.086666));
        assertEquals("0", SpectrogramColors.number(0.001));
        assertEquals("1.2", SpectrogramColors.number(1.2));
        assertEquals("12", SpectrogramColors.number(12));
    }

    @Test public void limitFieldsAllowEditingButNotAThirdFractionDigit() {
        for (String value : new String[]{"", "4", "4.", "4.8", "4.87", "0,09"})
            assertTrue(value, SpectrogramColors.validInput(value));
        for (String value : new String[]{"4.866", "0,001", "4.8.7", "4,8.7"})
            assertFalse(value, SpectrogramColors.validInput(value));
    }
}
