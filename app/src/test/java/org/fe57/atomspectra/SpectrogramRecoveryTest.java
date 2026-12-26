package org.fe57.atomspectra;

import java.io.File;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class SpectrogramRecoveryTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void resumeRequiresExactDeviceCalibrationAndCounters() throws Exception {
        File file = new File(temp.getRoot(), "record.aswf");
        Spectrum current = new Spectrum(2).setSpectrum(new long[]{12, 24}).setSpectrumTime(3);
        JSONArray cal = new JSONArray();
        for (double v : current.getSpectrumCalibration().getCoeffArray()) cal.put(v);
        JSONObject meta = new JSONObject().put("kind", "segment").put("source", "native")
                .put("base_us", "1000000").put("calibration", cal)
                .put("original", new JSONObject().put("device_id", "detector"));
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(
                file.getPath(), meta, 2, new long[]{10, 20})) {
            writer.write(aswf8.Spectrum.of(1700000000000L * 10000L, 2000000, 1, 0, 0,
                    new long[]{2, 4}, null, java.util.Collections.emptyMap()));
            writer.complete();
        }
        current.setSpectrumDate(1699999999999L);
        assertFalse(SpectrogramRecovery.matches(file, "detector", current));
        current.setSpectrumDate(1700000000000L);
        assertTrue(SpectrogramRecovery.matches(file, "detector", current));
        assertFalse(SpectrogramRecovery.matches(file, "other", current));
        current.setSpectrum(new long[]{13, 24});
        assertFalse(SpectrogramRecovery.matches(file, "detector", current));
    }

    @Test public void interruptedRowsAreVisibleBeyondConfirmedBoundary() throws Exception {
        File file = new File(temp.getRoot(), "interrupted.aswf");
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 2)) {
            writer.write(new long[]{1, 2}, 1000000);
        }
        SpectrogramRecovery.Info info = SpectrogramRecovery.inspect(file);
        assertEquals(1, info.visibleRows);
        assertFalse(info.complete);
        assertFalse(info.ambiguous);
    }

    @Test public void brokenCheckpointFallsBackButBadRowNeverGetsRepaired() throws Exception {
        File file = new File(temp.getRoot(), "fault.aswf");
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 3)) {
            for (int i = 0; i < 260; i++) writer.write(new long[]{1, i, 0}, 1000000);
        }
        byte[] image = java.nio.file.Files.readAllBytes(file.toPath());
        int checkpoint = new String(image, java.nio.charset.StandardCharsets.ISO_8859_1).indexOf("CKP8");
        assertTrue(checkpoint > 0);
        image[checkpoint + 48 + 44] ^= 1;
        java.nio.file.Files.write(file.toPath(), image);
        SpectrogramRecovery.Info surviving = SpectrogramRecovery.inspect(file);
        assertEquals(260, surviving.visibleRows);
        assertEquals(0, surviving.confirmedRows);
        image[checkpoint + 44] ^= 1;
        java.nio.file.Files.write(file.toPath(), image);
        assertThrows(java.io.IOException.class, () -> SpectrogramRecovery.inspect(file));
        assertArrayEquals(image, java.nio.file.Files.readAllBytes(file.toPath()));
        image[checkpoint + 44] ^= 1;
        image[checkpoint + 48 + 44] ^= 1;
        image[image.length - 1] ^= 1;
        java.nio.file.Files.write(file.toPath(), image);
        assertThrows(java.io.IOException.class, () -> aswf8.AswfWriter.recover(file.getPath()));
        assertArrayEquals(image, java.nio.file.Files.readAllBytes(file.toPath()));
    }

    @Test public void brokenOpenSlotAfterResumeRequiresCompleteSuccessor() throws Exception {
        File file = new File(temp.getRoot(), "resumed.aswf");
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 3)) {
            writer.write(new long[]{1, 0, 0}, 1000000);
            writer.complete();
        }
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.resume(file.getPath())) {
            writer.write(new long[]{2, 0, 0}, 1000000);
        }
        byte[] image = java.nio.file.Files.readAllBytes(file.toPath());
        int checkpoint = new String(image, java.nio.charset.StandardCharsets.ISO_8859_1).indexOf("CKP8");
        assertTrue(checkpoint > 0);
        image[checkpoint + 44] ^= 1;
        java.nio.file.Files.write(file.toPath(), image);
        assertThrows(java.io.IOException.class, () -> aswf8.AswfReader.openLive(file.getPath()));
        SpectrogramRecovery.Info probe = SpectrogramRecovery.inspect(file);
        assertTrue(probe.repairOnly);
        assertEquals(2, probe.visibleRows);
        assertArrayEquals(image, java.nio.file.Files.readAllBytes(file.toPath()));
        java.nio.file.Files.write(file.toPath(), java.util.Arrays.copyOf(image, image.length - 1));
        assertThrows(java.io.IOException.class, () -> SpectrogramRecovery.inspect(file));
        java.nio.file.Files.write(file.toPath(), image);
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.recover(file.getPath())) {
            assertEquals(2, writer.rowCount());
            writer.complete();
        }
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(file.getPath())) {
            assertEquals(2, reader.readRow(1).counts[0]);
        }
    }
}
