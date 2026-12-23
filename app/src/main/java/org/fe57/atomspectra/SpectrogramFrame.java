package org.fe57.atomspectra;

import java.util.ArrayList;
import java.util.List;

/** A display-sized window. Binning never visits a segment outside this window. */
final class SpectrogramFrame {
    final int channelBin, timeBin;
    final ArrayList<List<float[]>> segments = new ArrayList<>();
    double max;

    SpectrogramFrame(AtomSpectraSpectrogramData.Snapshot snapshot, int channelBin, int timeBin) {
        this.channelBin = channelBin;
        this.timeBin = timeBin;
        int width = (snapshot.channelCount() + channelBin - 1) / channelBin;
        for (AtomSpectraSpectrogramData.SegmentData s : snapshot.getSegments()) {
            List<float[]> rows = new ArrayList<>();
            segments.add(rows);
            List<float[]> original = s.getSpectrogram();
            for (int i = 0; i < original.size();) {
                int end = s.binEnd(rows.size(), timeBin);
                float[] first = original.get(i);
                float[] rates;
                if (channelBin == 1 && end == i && first.length == width && s.getDurations().get(i) > 0) {
                    rates = first;
                    i++;
                } else {
                    rates = new float[width];
                    int present = (first.length + channelBin - 1) / channelBin;
                    double seconds = 0;
                    for (; i <= end; i++) {
                        float duration = s.getDurations().get(i);
                        if (duration <= 0) continue;
                        seconds += duration;
                        float[] row = original.get(i);
                        for (int x = 0; x < row.length; x++) rates[x / channelBin] += row[x] * duration;
                    }
                    // Snapshot.canBinRows guarantees one grid per time bin.
                    for (int x = 0; x < width; x++)
                        rates[x] = x < present && seconds > 0 ? (float) (rates[x] / seconds) : Float.NaN;
                }
                for (float v : rates) if (v > max) max = v;
                rows.add(rates);
            }
        }
    }
}
