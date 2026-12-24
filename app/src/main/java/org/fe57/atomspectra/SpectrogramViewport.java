package org.fe57.atomspectra;

import org.fe57.atomspectra.SpectrogramEventFrame.RateAxis;

/** Coordinates are source rows and original channels, independent of bitmap resolution. */
final class SpectrogramViewport {
    final Axis time, channels;
    // Null means follow the data. A manual range belongs to this overview only.
    RateAxis mean, peak;

    SpectrogramViewport(long rows, int width) {
        time = new Axis(rows, 8);
        channels = new Axis(width, Math.max(4, width * 4.0 / SpectrogramEventFrame.COLUMNS));
    }

    static final class Axis {
        final double limit, minimum;
        double start, span;

        Axis(double limit, double minimum) {
            this.limit = span = limit;
            this.minimum = Math.min(minimum, limit);
        }

        void set(double first, double length) {
            span = Math.min(limit, Math.max(minimum, length));
            start = Math.min(limit - span, Math.max(0, first));
        }

        void scale(double factor, double focus) {
            double length = Math.min(limit, Math.max(minimum, span / factor));
            set(start + focus * (span - length), length);
        }

        long first() { return Math.round(start); }
        long stop() { return Math.round(start + span); }
        double at(double fraction) { return start + fraction * span; }
        float position(double coordinate) { return (float) ((coordinate - start) / span); }
        void reset() { set(0, limit); }
    }
}
