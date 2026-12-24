package org.fe57.atomspectra;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;

public class SpectrogramMaximaTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    private static long[] row(long first, long second, long third, long tail) {
        long[] counts = new long[8192];
        counts[0] = first;
        counts[8] = second;
        counts[8190] = third;
        counts[8191] = tail;
        return counts;
    }

    private File recording(boolean spikeInLastChannel) throws Exception {
        File file = new File(folder.getRoot(), "maxima.aswf");
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 8192)) {
            writer.write(row(2, 3, 1, spikeInLastChannel ? 1000 : 1), 1_000_000);
            writer.write(row(8, 4, 2, 2), 1_000_000);
            writer.write(row(4, 10, 3, 3), 1_000_000);
            writer.write(row(7, 2, 4, 4), 1_000_000);
            writer.complete();
        }
        return file;
    }

    private static final class Result {
        final float[] peaks;
        final float tailWithoutLast;
        final double total;
        final int offset;
        Result(float[] peaks, float tailWithoutLast, double total, int offset) {
            this.peaks = peaks == null ? null : peaks.clone();
            this.tailWithoutLast = tailWithoutLast;
            this.total = total;
            this.offset = offset;
        }
    }

    @Test public void channelPeaksNeverCombineDifferentRowsAndOffsetsStayWithinParentBin() throws Exception {
        File file = recording(false);
        try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
            List<Result> fine = new ArrayList<>();
            List<Result> coarse = new ArrayList<>();
            SpectrogramBins.scanLevels(reader, 0, 4, new int[]{4, 2}, new CancellationToken(),
                    new SpectrogramBins.Sink[]{
                            (c, s, g, a, b, t, dose, compensated, gap, n, peaks, tail, total, offset) ->
                                    coarse.add(new Result(peaks, tail, total, offset)),
                            (c, s, g, a, b, t, dose, compensated, gap, n, peaks, tail, total, offset) ->
                                    fine.add(new Result(peaks, tail, total, offset))
                    });
            assertEquals(2, fine.size());
            assertEquals(1, coarse.size());
            assertEquals(8, coarse.get(0).peaks[0], 0);
            assertEquals(10, coarse.get(0).peaks[1], 0);
            assertEquals(4, coarse.get(0).tailWithoutLast, 0);
            assertEquals(20, coarse.get(0).total, 0);
            assertEquals(2, coarse.get(0).offset);
            assertEquals(8, fine.get(0).peaks[0], 0);
            assertEquals(4, fine.get(0).peaks[1], 0);
            assertEquals(1, fine.get(0).offset);
            assertEquals(10, fine.get(1).peaks[1], 0);
            assertEquals(0, fine.get(1).offset);
        } finally {
            file.delete();
        }
    }

    @Test public void totalPeakIncludesLastChannelWhileDisplayedTailCanBeHidden() throws Exception {
        File file = recording(true);
        try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
            Result[] result = {null};
            SpectrogramBins.scan(reader, 0, 4, 4, new CancellationToken(),
                    (c, s, g, a, b, t, dose, compensated, gap, n, peaks, tail, total, offset) ->
                            result[0] = new Result(peaks, tail, total, offset));
            assertEquals(1006, result[0].total, 0);
            assertEquals(0, result[0].offset);
            assertEquals(1001, result[0].peaks[1023], 0);
            assertEquals(4, result[0].tailWithoutLast, 0);
        } finally {
            file.delete();
        }
    }

    @Test public void singleSourceRowsUseTheirOrdinaryRatesWithoutPeakArrays() throws Exception {
        SpectrogramBand.Rates sample = new SpectrogramBand.Rates(17, 1, row(7, 2, 4, 4),
                new double[0], false, 4);
        assertEquals(4, sample.lastPeakWithoutTail, 0);
        assertEquals(17, sample.peakCps, 0);
        File file = recording(false);
        try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
            List<Result> result = new ArrayList<>();
            SpectrogramBins.scan(reader, 0, 4, 1, new CancellationToken(),
                    (c, s, g, a, b, t, dose, compensated, gap, n, peaks, tail, total, offset) ->
                            result.add(new Result(peaks, tail, total, offset)));
            assertEquals(4, result.size());
            assertEquals(null, result.get(0).peaks);
            assertEquals(7, result.get(0).total, 0);
            assertEquals(0, result.get(0).offset);
            assertEquals(20, result.get(2).total, 0);
        } finally {
            file.delete();
        }
    }

    @Test public void unevenChannelGridMatchesMeanBoundaries() throws Exception {
        File file = new File(folder.getRoot(), "uneven.aswf");
        long[] counts = new long[1025];
        counts[1] = 9;
        counts[1023] = 3;
        counts[1024] = 600;
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), counts.length)) {
            writer.write(counts, 1000000);
            writer.complete();
        }
        try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
            SpectrogramBins.scan(reader, 0, 1, 2, new CancellationToken(),
                    (c, s, g, a, b, t, dose, compensated, gap, n, peaks, tail, total, offset) -> {
                        assertEquals(9, peaks[1], 0);
                        assertEquals(603, peaks[1023], 0);
                        assertEquals(3, tail, 0);
                    });
        }
    }
}
