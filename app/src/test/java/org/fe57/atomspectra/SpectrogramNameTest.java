package org.fe57.atomspectra;

import org.junit.Test;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import static org.junit.Assert.*;

public class SpectrogramNameTest {
    private static final String STAMP = "2026-11-28_17-48-04";

    @Test public void originalNameAndLocalTimeSurviveImport() throws Exception {
        SpectrogramName name = SpectrogramName.parse("Spectrogram-b3-duration-test-" + STAMP + ".TXT", 1);
        assertEquals("b3-duration-test", name.title);
        assertEquals("TXT", name.type);
        assertTrue(name.dated);
        assertEquals("28.11.2026  17:48:04", name.displayDate());
        assertEquals("b3-duration-test-" + STAMP + ".aswf", name.readHeader(header()).output());
        assertEquals("brest-minsk-auto-2025-08-22_02-29-13.aswf", SpectrogramName.parse(
                "Spectrogram-brest-minsk-2025-08-22_02-29-13-auto.txt", 0).output());
    }

    private static ByteArrayInputStream header() {
        return new ByteArrayInputStream(("\ufeffFORMAT: 3\r\ncomment\r\n1700000000000\r\n0\r\n0\r\n0\r\n"
                + "Город\r\nB3\r\n").getBytes(StandardCharsets.UTF_8));
    }

    @Test public void headerFillsOnlyMissingParts() throws Exception {
        SpectrogramName bare = SpectrogramName.parse("Sensitivity-nano-3.txt", 10).readHeader(header());
        assertEquals(1700000000000L, bare.time);
        assertEquals("Sensitivity-nano-3", bare.title);
        assertEquals("Город-" + STAMP + ".aswf",
                SpectrogramName.parse("Spectrogram-" + STAMP + ".txt", 0).readHeader(header()).output());
        assertFalse(SpectrogramName.parse("city-2026-02-31_00-00-00.txt", 12).dated);
        assertEquals("lab.data", SpectrogramName.parse("lab.data.txt", 42).title);
    }

    @Test public void onlyKnownLegacyIdsAreHidden() {
        for (String prefix : Arrays.asList("Spectrogram-", "Converted-")) {
            SpectrogramName old = SpectrogramName.parse(prefix + STAMP + "-123abcd4.aswf", 1);
            assertEquals("", old.title);
            assertTrue(old.dated);
        }
        assertEquals("lab-123abcd4", SpectrogramName.parse("lab-123abcd4.aswf", 0).title);
        assertEquals("camp (2)", SpectrogramName.parse("camp-" + STAMP + " (2).aswf", 0).title);
        assertEquals("camp-" + STAMP + ".aswf",
                SpectrogramName.recovery("camp-" + STAMP + " (2).aswf", 0));
    }

    @Test public void titleFallbackAndSafePath() {
        assertEquals("Река", SpectrogramName.title(" Река ", "lab", "B3"));
        assertEquals("lab", SpectrogramName.title("", "lab", "B3"));
        assertEquals("B3", SpectrogramName.title("", "Spectrum", "B3"));
        assertEquals("Atom Spectra", SpectrogramName.title("", "Спектр", ""));
        String unsafe = SpectrogramName.title("../a/b\\c:\n", "lab", null);
        assertEquals("_a_b_c_", unsafe);
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < 100; i++) text.append("Я🚗");
        String output = SpectrogramName.recording(text.toString(), 1700000000000L);
        assertTrue(output.getBytes(StandardCharsets.UTF_8).length < 240);
        assertFalse(output.contains("?"));
    }

    @Test public void collisionsUseFirstFreeNumber() {
        assertEquals("test (3).aswf", SpectrogramName.available("test.aswf",
                new HashSet<>(Arrays.asList("test.aswf", "test (2).aswf", "test (4).aswf"))));
    }
}
