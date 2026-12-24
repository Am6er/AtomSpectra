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
        assertSame(previous, read(fg, false));
        assertEquals(351, sums.prepare(archive, null, bg));
        assertThrows(IllegalStateException.class, () -> sums.read(archive, bg, true, token,
                () -> { throw new IllegalStateException(); }));
        assertEquals(351, sums.prepare(archive, null, bg));
        archive.lifetime.cancel();
        assertThrows(InterruptedIOException.class, () -> read(fg, false));
    }
}
