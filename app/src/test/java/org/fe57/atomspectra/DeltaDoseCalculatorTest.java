package org.fe57.atomspectra;

import org.junit.Test;
import static org.junit.Assert.*;

public class DeltaDoseCalculatorTest {
    @Test public void zeroCountsHaveNoRelativeUncertainty() {
        double[] dose = DeltaDoseCalculator.calculate(new long[]{0, 0}, 5, new double[]{0, 1}, SensitivityProfile.NANO8);
        assertEquals(0, dose[0], 0);
        assertEquals(0, dose[1], 0);
        assertEquals(0, dose[2], 0);
        assertEquals(0, dose[3], 0);
    }
    @Test public void usesDeltaDurationAndPoissonCounts() {
        double[] dose = DeltaDoseCalculator.calculate(new long[]{25, 0}, 5, new double[]{0, 1}, SensitivityProfile.NANO8);
        assertEquals(25 * .754 / 5 * .0036, dose[0], 1e-10);
        assertEquals(20, dose[1], 1e-10);
    }
    @Test public void missingCalibrationOrSensitivityCannotProduceDose() {
        assertNull(DeltaDoseCalculator.calculate(new long[]{1}, 1, null, SensitivityProfile.NANO8));
        assertNull(DeltaDoseCalculator.calculate(new long[]{1}, 1, new double[]{0, 1}, new SensitivityProfile()));
    }

    @Test public void rejectsZeroDuration() {
        assertNull(DeltaDoseCalculator.calculate(new long[]{1}, 0, new double[]{0, 1}, SensitivityProfile.NANO8));
        assertNull(DeltaDoseCalculator.calculate(new long[]{1}, Double.NaN, new double[]{0, 1}, SensitivityProfile.NANO8));
    }
}
