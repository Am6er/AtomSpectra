package org.fe57.atomspectra;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.fe57.atomspectra.SpectrogramRangeExporter.Sum;
import java.io.File;
import java.io.InterruptedIOException;
import static org.junit.Assert.*;

public class SpectrogramBlockSumsTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();
    private final CancellationToken token = new CancellationToken();

    private static final class Steps implements SpectrogramBlockSums.Progress {
        long raw, cached;
        public void advance(long rows) { cached += rows; }
        public void run() { raw++; }
    }

    private SpectrogramBlockSums build(File file, int version, int bin, long budget) throws Exception {
        SpectrogramArchive.Part part = new SpectrogramArchive.Part(file, version, token, ignored -> {}, null, true);
        SpectrogramBlockSums blocks = SpectrogramBlockSums.create(part, bin, budget);
        assertNotNull(blocks);
        SpectrogramBins.Sink sink = (a,b,c,d,e,f,g,h,i,j,k,l,m,n) -> {};
        try (SpectrogramReader reader = new SpectrogramReader(file, version)) {
            SpectrogramBins.scanLevels(reader, 0, reader.rows, new int[]{bin, bin/2}, token,
                    new SpectrogramBins.Sink[]{sink, sink}, true, blocks);
        }
        assertTrue(blocks.current(part));
        return blocks;
    }

    private Steps compare(SpectrogramBlockSums blocks, SpectrogramReader reader, long first, long stop)
            throws Exception {
        Sum expected = new Sum(), actual = new Sum();
        SpectrogramBlockSums.raw(reader, first, stop, expected, token, () -> {});
        Steps steps = new Steps();
        blocks.add(reader, first, stop, actual, token, steps);
        assertEquals(stop - first, steps.raw + steps.cached);
        assertEquals(expected.startMillis, actual.startMillis);
        assertEquals(expected.end, actual.end);
        assertEquals(expected.total, actual.total);
        assertEquals(expected.micros, actual.micros);
        assertEquals(expected.device, actual.device);
        assertArrayEquals(expected.calibration, actual.calibration, 0);
        assertArrayEquals(expected.counts, actual.counts);
        return steps;
    }

    @Test public void exactEdgesPartialTailZeroTimeAndCancellation() throws Exception {
        File file = new File(folder.getRoot(), "blocks.aswf");
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 5)) {
            for (int i = 0; i < 53; i++)
                writer.write(new long[]{i, 1, 0, 0, 100000}, i % 4 == 0 ? 0 : 100003 + i);
            writer.complete();
        }
        SpectrogramBlockSums blocks = build(file, 8, 6, 2400);
        try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
            assertEquals(53, compare(blocks, reader, 0, 53).cached);
            assertEquals(0, compare(blocks, reader, 2, 8).cached);
            assertEquals(18, compare(blocks, reader, 3, 51).cached);
            assertEquals(17, compare(blocks, reader, 36, 53).cached);
            assertThrows(InterruptedIOException.class,
                    () -> blocks.add(reader, 0, 53, new Sum(), token, token::cancel));
        }
    }

    @Test public void largeControlFileMatchesEveryOriginalChannel() throws Exception {
        String path = System.getenv("ATOM_ASWF_CONTROL");
        org.junit.Assume.assumeNotNull(path);
        File file = new File(path);
        SpectrogramBlockSums blocks = build(file, 7, 978, 12L << 20);
        try (SpectrogramReader reader = new SpectrogramReader(file, 7)) {
            assertTrue(compare(blocks, reader, 978, 262104).cached > 255000);
            assertTrue(compare(blocks, reader, 34791, 166821).cached > 128000);
            assertEquals(reader.rows, compare(blocks, reader, 0, reader.rows).cached);
        }
    }

    @Test public void composePinchAroundSourceRowAndClampAtBothEnds() {
        assertEquals(4750, AtomSpectraSpectrogramView.zoomCenter(10000, 5000, 100, 10, 5, 0));
        assertEquals(5125, AtomSpectraSpectrogramView.zoomCenter(10000, 5000, 100, 10, 5, .75f));
        assertEquals(500, AtomSpectraSpectrogramView.zoomCenter(10000, 0, 100, 5, 10, .75f));
        assertEquals(9500, AtomSpectraSpectrogramView.zoomCenter(10000, 9999, 100, 5, 10, .25f));
        assertEquals(5000, AtomSpectraSpectrogramView.zoomCenter(10000, 7000, 100, 5, 100, .25f));
    }
}
