package org.fe57.atomspectra;

/** Immutable display transform shared by the UI and the window loader. */
final class SpectrogramProjection {
    static final SpectrogramProjection ORIGINAL = new SpectrogramProjection(0, null, -1, -1);
    static final SpectrogramProjection PEAKS = new SpectrogramProjection(2, null, -1, -1);
    final int mode;
    final SpectrogramRangeExporter.Sum reference;
    final CancellationToken lifetime;
    final long first, last;
    final double[] rates, hidden;

    SpectrogramProjection(int mode, SpectrogramRangeExporter.Sum reference, long first, long last) {
        this(mode, reference, first, last, null);
    }

    SpectrogramProjection(int mode, SpectrogramRangeExporter.Sum reference, long first, long last,
                          CancellationToken lifetime) {
        this.lifetime = lifetime;
        this.mode = mode;
        this.reference = reference;
        this.first = first;
        this.last = last;
        rates = SpectrogramSelectionPreview.rates(reference, false);
        hidden = SpectrogramSelectionPreview.rates(reference, true);
    }

    boolean difference() { return reference != null; }

    /** Sum the same contiguous groups as the displayed spectrum. */
    float[] baseline(int bin, boolean hideLast) {
        double[] source = hideLast ? hidden : rates;
        float[] grouped = new float[(source.length + bin - 1) / bin];
        for (int i = 0; i < source.length; i++) grouped[i/bin] += (float) source[i];
        return grouped;
    }
}
