package org.fe57.atomspectra;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;

import org.fe57.atomspectra.AtomSpectraSpectrogramData.SegmentExportRange;
import org.fe57.atomspectra.SpectrogramEventFrame.Interval;
import org.fe57.atomspectra.SpectrogramRangeExporter.Sum;

/** Exact source reads for details. Never infer a partial interval from the screen raster. */
final class SpectrogramEventAnalysis {
    final Sum background, signal;

    SpectrogramEventAnalysis(SpectrogramArchive archive, Interval bg, Interval fg, CancellationToken token)
            throws IOException {
        signal = read(archive.range(fg.first, fg.last), token, () -> {});
        background = bg == null ? new Sum() : readReference(archive.range(bg.first, bg.last), token, () -> {});
        if (archive.failure != null) throw archive.failure;
    }

    static Sum readReference(SpectrogramArchive.Range range, CancellationToken token, Runnable progress) throws IOException {
        try { return read(range, token, progress); }
        catch (SpectrogramRangeExporter.IncompatibleScale mixed) { return new Sum(); }
    }

    static Sum read(SpectrogramArchive.Range range, CancellationToken token, Runnable progress) throws IOException {
        Sum sum = new Sum();
        for (SegmentExportRange part : range.ranges) {
            token.check();
            try (SpectrogramReader reader = reader(part)) {
                // The visual timeline includes each stored row. Identity deduplication is export-only.
                String detector = reader.detector();
                reader.scanRange(part.fileFromDelta, part.fileToDelta + 1, row -> {
                    token.check();
                    sum.add(row, detector);
                    progress.run();
                });
            }
        }
        token.check();
        return sum;
    }

    boolean compatible() {
        return compatible(signal, background);
    }

    static boolean compatible(Sum signal, Sum background) {
        return signal.counts != null && background.counts != null && signal.counts.length == background.counts.length
                && Arrays.equals(signal.calibration, background.calibration) && signal.device.equals(background.device);
    }

    static double[] rates(Sum sum) {
        double seconds = SpectrogramReader.seconds(sum.micros);
        double[] result = new double[sum.counts.length];
        for (int i = 0; i < result.length; i++) result[i] = sum.counts[i] / seconds;
        return result;
    }

    private static SpectrogramReader reader(SegmentExportRange part) throws IOException {
        return new SpectrogramReader(new File(part.spectrogramFileName.getPath()), part.version);
    }

    static long gapDuration(SpectrogramArchive archive, Interval range, CancellationToken token) throws IOException {
        long[] previous = {0}, gap = {0};
        for (SegmentExportRange part : archive.range(Math.max(0, range.first - 1), range.last).ranges) {
            token.check();
            try (SpectrogramReader reader = reader(part)) {
                reader.scanRange(part.fileFromDelta, part.fileToDelta + 1, r -> {
                    token.check();
                    if (r.gapAfter(previous[0])) gap[0] += r.startMillis - previous[0];
                    previous[0] = r.millis;
                });
            }
        }
        return gap[0];
    }
}
