package org.fe57.atomspectra;

import java.util.Arrays;

/** Inclusive interval on the original channel grid. Display binning never changes the integral. */
final class SpectrogramBand {
    static final SpectrogramBand FULL = new SpectrogramBand(false, 0, Integer.MAX_VALUE);

    double upperChannel(int channels) {
        return this == FULL ? Math.max(0, channels - 1) : high;
    }

    final boolean energy;
    final double low, high;
    private volatile EnergyMask cached;

    SpectrogramBand(boolean energy, double low, double high) {
        this.energy = energy;
        this.low = low;
        this.high = high;
    }

    private final class EnergyMask {
        final double[] coefficients;
        final boolean[] selected;

        EnergyMask(int channels, double[] calibration) {
            coefficients = calibration.clone();
            selected = new boolean[channels];
            // Calibration is not required to be monotonic.
            for (int i = 0; i < channels; i++) {
                double kev = 0;
                for (int k = coefficients.length - 1; k >= 0; k--) kev = kev * i + coefficients[k];
                selected[i] = kev >= low && kev <= high;
            }
        }
    }

    double rate(long[] counts, double seconds, double[] calibration) {
        if (seconds <= 0) return Double.NaN;
        long sum = 0;
        if (energy) {
            if (calibration.length < 2) return Double.NaN;
            EnergyMask mask = cached;
            if (mask == null || mask.selected.length != counts.length
                    || !Arrays.equals(mask.coefficients, calibration)) {
                cached = mask = new EnergyMask(counts.length, calibration);
            }
            for (int i = 0; i < counts.length; i++) if (mask.selected[i]) sum += counts[i];
        } else {
            if (low >= counts.length || high < 0) return Double.NaN;
            int end = (int) Math.min(counts.length - 1, high);
            for (int i = (int) Math.max(0, Math.ceil(low)); i <= end; i++) sum += counts[i];
        }
        return sum / seconds;
    }

    /** One scalar per row, shared with snapshots while the live window moves. */
    static final class Rates {
        final double total;
        // Already reduced by the file scanner for stride > 1. Keep last-row telemetry intact.
        final double dose, compensated;
        final float lastGroupWithoutTail;
        /** Maximum per displayed channel group among the original rows in this time bin. */
        final float[] peaks;
        final float lastPeakWithoutTail;
        /** Highest all-channel rate and the zero-based source-row offset within the bin. */
        final double peakCps;
        final int peakOffset;
        final boolean gap;
        private volatile Result band;

        Rates(long total, double duration, long[] counts, double[] calibration, boolean gap,
              float lastGroupWithoutTail) {
            this(total, duration, counts, calibration, gap, lastGroupWithoutTail,
                    null, lastGroupWithoutTail, duration > 0 ? total / duration : Double.NaN, 0, Double.NaN, Double.NaN);
        }

        Rates(long total, double duration, long[] counts, double[] calibration, boolean gap,
              float lastGroupWithoutTail, float[] peaks, float lastPeakWithoutTail,
              double peakCps, int peakOffset, double dose, double compensated) {
            this.dose = dose;
            this.compensated = compensated;
            this.lastGroupWithoutTail = lastGroupWithoutTail;
            this.peaks = peaks == null ? null : peaks.clone();
            this.lastPeakWithoutTail = peaks == null ? lastGroupWithoutTail : lastPeakWithoutTail;
            this.peakOffset = peakOffset;
            this.gap = gap;
            this.total = duration > 0 ? total / duration : Double.NaN;
            this.peakCps = peaks == null ? this.total : peakCps;
            SpectrogramBand request = SpectrogramUIViewState.instance.band;
            if (request == FULL) band = new Result(request, this.total);
            else update(request, counts, duration, calibration);
        }

        private Rates(Rates original) {
            total = original.total;
            dose = original.dose;
            compensated = original.compensated;
            lastGroupWithoutTail = original.lastGroupWithoutTail;
            peaks = original.peaks;
            lastPeakWithoutTail = original.lastPeakWithoutTail;
            peakCps = original.peakCps;
            peakOffset = original.peakOffset;
            band = original.band;
            gap = false;
        }

        Rates withoutGap() { return new Rates(this); }

        boolean matches(SpectrogramBand request) { return band.request == request; }
        double value(SpectrogramBand request) {
            Result current = band;
            return current.request == request ? current.rate : Double.NaN;
        }

        void update(SpectrogramBand request, long[] counts, double duration, double[] calibration) {
            band = new Result(request, request.rate(counts, duration, calibration));
        }
    }

    private static final class Result {
        final SpectrogramBand request;
        final double rate;
        Result(SpectrogramBand request, double rate) { this.request = request; this.rate = rate; }
    }
}
