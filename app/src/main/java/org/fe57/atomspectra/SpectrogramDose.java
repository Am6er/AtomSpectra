package org.fe57.atomspectra;

/** Dose rates are independent measurements. A missing value carries no exposure for that series. */
final class SpectrogramDose {
    private double doseSum, doseSeconds, compensatedSum, compensatedSeconds;

    void clear() {
        doseSum = doseSeconds = compensatedSum = compensatedSeconds = 0;
    }

    void add(RowTelemetry row, double seconds) {
        if (row == null || !(seconds > 0) || !Double.isFinite(seconds)) return;
        if (Double.isFinite(row.dose) && row.dose >= 0) {
            doseSum += row.dose * seconds;
            doseSeconds += seconds;
        }
        if (Double.isFinite(row.compensated) && row.compensated >= 0) {
            compensatedSum += row.compensated * seconds;
            compensatedSeconds += seconds;
        }
    }

    // Merge sufficient statistics, never an unweighted mean of child bins.
    void merge(SpectrogramDose child) {
        doseSum += child.doseSum;
        doseSeconds += child.doseSeconds;
        compensatedSum += child.compensatedSum;
        compensatedSeconds += child.compensatedSeconds;
    }

    double dose() { return doseSeconds > 0 ? doseSum / doseSeconds : Double.NaN; }
    double compensated() {
        return compensatedSeconds > 0 ? compensatedSum / compensatedSeconds : Double.NaN;
    }
}
