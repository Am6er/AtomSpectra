package org.fe57.atomspectra;

import org.junit.Test;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.Collections;

import org.fe57.atomspectra.SpectrogramArchive.Range;
import org.fe57.atomspectra.SpectrogramRangeExporter.Sum;

import static org.junit.Assert.*;

public class SpectrogramSelectionSumsTest {
    private final SpectrogramArchive archive = new SpectrogramArchive();
    private final CancellationToken token = new CancellationToken();
    private final Range fg = range(123, 140), bg = range(150, 500);
    private int reads;
    private final SpectrogramSelectionSums sums = new SpectrogramSelectionSums((range, t, progress) -> {
        reads++;
        Sum sum = new Sum();
        sum.add(new long[]{range.first, range.last}, 2000000, 0, new double[]{0, 1}, "A");
        progress.run();
        return sum;
    });

    private Range range(long first, long last) {
        return new Range(archive.id, first, last, Collections.emptyList());
    }

    private Sum read(Range range, boolean reference) throws IOException {
        return sums.read(archive, range, reference, token, () -> {});
    }

    @Test public void rejectedRowCannotPartiallyChangeSelectedCountsOrTime() throws IOException {
        Sum sum = new Sum();
        double[] grid = {0, 1};
        SpectrogramReader.Row invalid = new SpectrogramReader.Row(new long[]{1, -1}, grid,
                1000000, 20000000, 1, 0, Collections.emptyMap(), true);
        assertThrows(IOException.class, () -> sum.add(invalid, "old"));
        assertNull(sum.startMillis);
        assertNull(sum.counts);
        assertNull(sum.device);
        assertNull(sum.calibration);
        assertEquals(0, sum.total);
        assertEquals(0, sum.micros);
        assertEquals(0, sum.end);

        sum.add(new long[]{4, 7}, 3000000, 8000, grid, "new");
        assertArrayEquals(new long[]{4, 7}, sum.counts);
        assertEquals("new", sum.device);
    }

    @Test public void overflowInLaterChannelLeavesPreviousSelectionReusable() throws IOException {
        Sum sum = new Sum();
        double[] grid = {0, 1};
        sum.add(new long[]{4, 7}, 3000000, 8000, grid, "new");
        for (long bad : new long[]{Long.MAX_VALUE, -1}) {
            assertThrows(IOException.class, () ->
                    sum.add(new long[]{3, bad}, 1000000, 9000, grid, "new"));
            assertArrayEquals(new long[]{4, 7}, sum.counts);
            assertEquals(11, sum.total);
            assertEquals(3000000, sum.micros);
            assertEquals(8000, sum.end);
        }
        sum.add(new long[]{1, 2}, 2000000, 10000, grid, "new");
        assertArrayEquals(new long[]{5, 9}, sum.counts);
        assertEquals(14, sum.total);
        assertEquals(5000000, sum.micros);
        assertEquals(10000, sum.end);
    }

    @Test public void sparseFileRowOverflowLeavesEarlierChannelsAndExposureUntouched() throws IOException {
        java.io.File file = java.io.File.createTempFile("sparse-sum-", ".aswf");
        try {
            assertTrue(file.delete());
            long[] input = new long[1024];
            input[17] = 2;
            input[980] = 3;
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), input.length)) {
                writer.write(input, 1000000);
                writer.complete();
            }
            Sum sum = new Sum();
            long[] before = new long[input.length];
            before[500] = Long.MAX_VALUE - 4;
            int[] visited = {0};
            try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
                reader.scanRange(0, 1, row -> {
                    visited[0]++;
                    assertNotNull(row.nonzero);
                    assertEquals(2, row.size);
                    sum.add(before, 2000000, 9000, row.calibration, "A");
                    assertThrows(IOException.class, () -> sum.add(row, "A"));
                });
            }
            assertEquals(1, visited[0]);
            assertArrayEquals(before, sum.counts);
            assertEquals(Long.MAX_VALUE - 4, sum.total);
            assertEquals(2000000, sum.micros);
            assertEquals(9000, sum.end);
        } finally {
            assertTrue(!file.exists() || file.delete());
        }
    }

    @Test public void unsignedDurationAndScaleFailuresPreserveTheCompletedSum() throws IOException {
        Sum sum = new Sum();
        double[] grid = {0, 1};
        sum.add(new long[]{100}, 0, 7000, new double[]{0, 4}, "ignored");
        assertNull(sum.counts);
        assertNull(sum.device);
        assertNull(sum.calibration);
        sum.add(new long[]{4, 7}, Long.MAX_VALUE, 8000, grid, "A");
        sum.add(new long[]{1, 0}, 1, 9000, grid, "A");
        assertEquals(Long.MIN_VALUE, sum.micros);
        sum.add(new long[]{1, 0}, Long.MAX_VALUE, 10000, grid, "A");
        long[] next = {3, 5};
        assertThrows(SpectrogramRangeExporter.IncompatibleScale.class,
                () -> sum.add(next, 1, 11000, new double[]{0, 2}, "A"));
        assertThrows(SpectrogramRangeExporter.IncompatibleScale.class,
                () -> sum.add(next, 1, 11000, grid, "B"));
        assertThrows(SpectrogramRangeExporter.IncompatibleScale.class,
                () -> sum.add(new long[]{1}, 1, 11000, grid, "A"));
        IOException overflow = assertThrows(IOException.class,
                () -> sum.add(next, 1, 11000, grid, "A"));
        assertEquals("Duration overflow", overflow.getMessage());
        assertEquals(-1L, sum.micros);
        assertEquals(10000, sum.end);
        assertArrayEquals(new long[]{6, 7}, sum.counts);
        assertEquals(13, sum.total);
        assertEquals("A", sum.device);
        assertArrayEquals(new double[]{0, 1}, sum.calibration, 0);
    }

    @Test public void assigningSignalAsBackgroundProtectsItDuringNextRead() throws IOException {
        Sum first = read(fg, false);
        read(bg, true);
        Range moved = range(123, 141);
        assertEquals(19, sums.prepare(archive, moved, fg));
        Sum second = read(moved, false);
        assertSame(first, read(fg, true));
        assertSame(second, read(moved, false));
        assertEquals(3, reads);
    }

    @Test public void previewAndBandShareExactIntervalsIndependently() throws IOException {
        assertEquals(369, sums.prepare(archive, fg, bg));
        Sum signal = read(fg, false), background = read(bg, true);
        assertSame(signal, read(range(123, 140), false));
        assertSame(background, read(range(150, 500), true));
        assertEquals(2, reads);
        Range moved = range(123, 141);
        assertEquals(19, sums.prepare(archive, moved, bg));
        Sum next = read(moved, false);
        assertArrayEquals(new long[]{123,141}, next.counts);
        assertSame(background, read(bg, true));
        assertEquals(3, reads);
        read(range(151, 500), true);
        assertSame(next, read(moved, false));
        assertEquals(4, reads);
    }

    @Test public void matchingOrExchangedIntervalsNeedNoDuplicateReads() throws IOException {
        assertEquals(18, sums.prepare(archive, fg, fg));
        Sum a = read(fg, false);
        assertSame(a, read(fg, true));
        Sum b = read(bg, true);
        assertEquals(0, sums.prepare(archive, bg, fg));
        assertSame(b, read(bg, false));
        assertSame(a, read(fg, true));
        assertEquals(2, reads);
    }

    @Test public void reopenedRecordingDoesNotReuseCatalogId() throws IOException {
        Sum first = read(fg, false);
        SpectrogramArchive reopened = new SpectrogramArchive();
        reopened.id = archive.id;
        SpectrogramSelectionPreview.Read request = new SpectrogramSelectionPreview.Read();
        CancellationToken original = request.select(archive, fg);
        assertSame(original, request.select(archive, range(123, 140)));
        CancellationToken replacement = request.select(reopened, fg);
        assertTrue(original.isCancelled());
        assertNotSame(original, replacement);
        assertFalse(replacement.isCancelled());
        CancellationToken shifted = request.select(reopened, range(124, 140));
        assertTrue(replacement.isCancelled());
        assertFalse(shifted.isCancelled());
        assertSame(shifted, request.select(reopened, range(124, 140)));
        request.cancel();
        assertTrue(shifted.isCancelled());
        assertEquals(18, sums.prepare(reopened, fg, null));
        assertNotSame(first, sums.read(reopened, fg, false, token, () -> {}));
        assertEquals(2, reads);
    }

    @Test public void movingSignalDuringReferenceReadKeepsOnlyTheReferenceInFlight() throws IOException {
        SpectrogramSelectionPreview.Read signal = new SpectrogramSelectionPreview.Read();
        SpectrogramSelectionPreview.Read reference = new SpectrogramSelectionPreview.Read();
        CancellationToken old = signal.select(archive, fg);
        CancellationToken active = reference.select(archive, bg);
        Sum completed = sums.read(archive, bg, true, active, () -> {
            signal.select(archive, range(123, 141));
            assertSame(active, reference.select(archive, range(150, 500)));
            assertTrue(old.isCancelled());
        });
        assertSame(completed, read(bg, true));
        assertEquals(1, reads);
        reference.select(archive, null);
        assertTrue(active.isCancelled());
    }

    @Test public void cancelledAndFailedReadsNeverReplaceCompletedSums() throws IOException {
        Sum previous = read(fg, false);
        CancellationToken aborted = new CancellationToken();
        assertThrows(InterruptedIOException.class,
                () -> sums.read(archive, bg, false, aborted, aborted::cancel));
        assertTrue(aborted.isCancelled());
        assertEquals(2, reads);
        assertSame(previous, read(fg, false));
        assertEquals(351, sums.prepare(archive, null, bg));
        IllegalStateException failure = new IllegalStateException("progress");
        assertSame(failure, assertThrows(IllegalStateException.class, () ->
                sums.read(archive, bg, true, token, () -> { throw failure; })));
        assertEquals(3, reads);
        assertSame(previous, read(fg, false));
        assertEquals(351, sums.prepare(archive, null, bg));
        archive.lifetime.cancel();
        assertThrows(InterruptedIOException.class, () -> read(fg, false));
    }
}
