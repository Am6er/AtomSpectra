package org.fe57.atomspectra;

import aswf.AswfWriter;

import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

public class SpectrogramSliceTest {
    @Test public void reverseAndCrossAnchorIncludesBothBins() {
        SpectrogramSlice slice = new SpectrogramSlice(217, 433, true, false);
        slice.move(0, 216);
        assertEquals(0, slice.first);
        assertEquals(433, slice.last);
        slice.move(434, 440);
        assertEquals(217, slice.first);
        assertEquals(440, slice.last);
        slice.move(217, 433);
        assertEquals(217, slice.first);
        assertEquals(433, slice.last);
    }

    @Test public void movingOneGripKeepsOtherExactEvenInSameBin() {
        SpectrogramSlice top = new SpectrogramSlice(134048, 134137, false, true);
        top.move(133800, 134199);
        assertEquals(133800, top.first);
        assertEquals(134137, top.last);
        top.move(134200, 134599);
        assertEquals(top.last, top.first);
        SpectrogramSlice bottom = new SpectrogramSlice(134048, 134137, false, false);
        bottom.move(133800, 134199);
        assertEquals(134048, bottom.first);
        assertEquals(134199, bottom.last);
        bottom.move(133400, 133799);
        assertEquals(bottom.first, bottom.last);
    }

    @Test public void resumeRejectsOpenLiveArchiveThatRecoveryCanComplete() throws IOException {
        File dir = Files.createTempDirectory("spectrogram-live-").toFile();
        File archive = new File(dir, "live.aswf");
        try {
            try (AswfWriter.WriterSession writer = AswfWriter.createLive(archive.getPath(), 4)) {
                writer.write(new long[]{1, 2, 3, 4}, 1000);
            }
            try (AswfWriter.WriterSession ignored = AswfWriter.resume(archive.getPath())) {
                fail("resume accepted a recording that was never completed");
            } catch (IOException expected) {
                assertEquals("live recording is not complete", expected.getMessage());
            }
            try (AswfWriter.WriterSession recovered = AswfWriter.recover(archive.getPath())) {
                assertEquals(1, recovered.rowCount());
                recovered.complete();
            }
        } finally {
            Files.deleteIfExists(archive.toPath());
            Files.deleteIfExists(dir.toPath());
        }
    }
}
