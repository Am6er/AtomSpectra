package org.fe57.atomspectra;

final class DeltaDoseCalculator {
    static double[] calculate(long[] counts, double seconds, double[] calibration, SensitivityProfile profile) {
        if (!(seconds > 0) || calibration == null || profile.binEdges.length == 0) return null;
        long[] bins = new long[profile.binEdges.length];
        long total = 0;
        for (int i = 0; i < counts.length; i++) {
            double energy = 0;
            for (int j = calibration.length - 1; j >= 0; j--) energy = energy * i + calibration[j];
            int bin = 0;
            while (bin < profile.binEdges.length - 1 && energy > profile.binEdges[bin]) bin++;
            bins[bin] += counts[i];
            total += counts[i];
        }
        double[] compensated = compensated(bins, seconds, profile);
        double noncomp = total * profile.nonCompPsvPerCount * SensitivityProfile.PSV_PER_COUNT_TO_USV_H / seconds;
        return new double[]{noncomp, noncomp > 0 ? 100 / Math.sqrt(total) : 0,
                compensated[0], compensated[1]};
    }

    // Same per-bin variance convention as search. Empty bins contribute one count of uncertainty.
    static double[] compensated(long[] bins, double seconds, SensitivityProfile profile) {
        double weighted = 0, variance = 0;
        for (int i = 0; i < bins.length; i++) {
            double weight = profile.compPsvPerCount[i];
            weighted += bins[i] * weight;
            variance += Math.max(1, bins[i]) * weight * weight;
        }
        double dose = weighted * SensitivityProfile.PSV_PER_COUNT_TO_USV_H / seconds;
        return new double[]{dose, dose > 0 ? 100 * Math.sqrt(variance) / weighted : 0};
    }
}
