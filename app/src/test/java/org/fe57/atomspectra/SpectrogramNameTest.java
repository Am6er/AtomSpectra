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

    @Test public void missingInvalidOrEpochTimeNeverInventsARecordingDate() throws Exception {
        SpectrogramName bare = SpectrogramName.parse("experiment", -1);
        assertEquals("", bare.displayDate());
        assertEquals("experiment.aswf", bare.output());
        assertSame(bare, bare.readHeader(new ByteArrayInputStream(new byte[0])));
        assertEquals("auto", SpectrogramName.parse(STAMP + "-auto.txt", 2).title);
        assertEquals("run-auto", SpectrogramName.parse("run-" + STAMP + "-auto.txt", 2).title);
        assertEquals("山", SpectrogramName.title(null, "山", "B3"));
        assertEquals("Atom Spectra", SpectrogramName.title(null, null, null));
        SpectrogramName dated = SpectrogramName.parse("run-" + STAMP + ".txt", 0);
        assertFalse(dated.displayDate().isEmpty());
        assertEquals(dated.time, dated.forList(new SpectrogramMetadata(3, "", 90)).time);
        assertEquals(12, SpectrogramName.parse("x.txt", 12).forList(new SpectrogramMetadata(3, "", 0)).time);
        assertFalse(SpectrogramName.parse("run.txt", 1).displayDate().isEmpty());
        java.util.TimeZone old = java.util.TimeZone.getDefault();
        try {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"));
            SpectrogramName epoch = SpectrogramName.parse("1970-01-01_00-00-00.aswf", 10);
            assertEquals(0, epoch.time);
            assertEquals("01.01.1970  00:00:00", epoch.displayDate());
            assertEquals("00:00", SpectrogramTime.clock(0));
            assertEquals("00:00:01", SpectrogramTime.clock(1000));
            assertEquals("00:00:01.001", SpectrogramTime.clock(1001));
        } finally {
            java.util.TimeZone.setDefault(old);
        }
    }

    @Test public void pickerDistinguishesPartialTextFromUnsupportedBinaryVersions() throws Exception {
        for (String text : new String[]{"", "A", "AXYZ", "ASXY", "note", "FORMAT: 2", "FORMAT: 3333333"}) {
            SpectrogramMetadata m = SpectrogramMetadata.read(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
            assertEquals(text, 0, m.format);
        }
        assertThrows(java.io.IOException.class, () -> SpectrogramMetadata.read(
                new ByteArrayInputStream("ASW9".getBytes(StandardCharsets.UTF_8))));
        for (String stamp : new String[]{"invalid", "-1", "9223372036854775808"}) {
            SpectrogramMetadata m = SpectrogramMetadata.read(new ByteArrayInputStream(
                    ("FORMAT: 3\ncomment\n" + stamp + "\n").getBytes(StandardCharsets.UTF_8)));
            assertEquals(3, m.format);
            assertEquals(0, m.time);
            assertEquals("", m.title);
        }
        StringBuilder label = new StringBuilder();
        for (int i = 0; i < 512; i++) label.appendCodePoint(0x1f680);
        assertEquals(label.toString(), new SpectrogramMetadata(3, label.toString(), 0).title);
        assertEquals(label.toString(), new SpectrogramMetadata(3, label + "extra", 0).title);
        org.json.JSONObject original = new org.json.JSONObject();
        org.json.JSONObject json = new org.json.JSONObject().put("source", "atom3").put("original", original);
        assertEquals("", SpectrogramMetadata.aswfHeader(7, json).title);
        original.put("lines", new org.json.JSONArray().put(2, "456").put(6, " header "));
        assertEquals("header", SpectrogramMetadata.aswfHeader(8, json).title);
        json.put("title", " custom ");
        SpectrogramMetadata preferred = SpectrogramMetadata.aswfHeader(8, json);
        assertEquals("custom", preferred.title);
        assertEquals(456, preferred.time);
    }

    @Test public void collisionsUseFirstFreeNumber() {
        assertEquals("test (3).aswf", SpectrogramName.available("test.aswf",
                new HashSet<>(Arrays.asList("test.aswf", "test (2).aswf", "test (4).aswf"))));
    }

    private static String repeated(char c, int count) {
        char[] chars = new char[count];
        Arrays.fill(chars, c);
        return new String(chars);
    }

    private static ByteArrayInputStream header(long time, String title) {
        return new ByteArrayInputStream(("\ufeffFORMAT: 3\r\ncomment\r\n" + time + "\r\n0\r\n0\r\n0\r\n"
                + title + "\r\nB3\r\n").getBytes(StandardCharsets.UTF_8));
    }

    @Test public void multibyteTitleIsClippedOnWholeCodePointBeforeTimestamp() {
        String ascii187 = repeated('A', 187);
        String cut = ascii187 + "é山";
        assertEquals(cut, SpectrogramName.title(ascii187 + "é山🚗B", "", ""));
        assertEquals(192, cut.getBytes(StandardCharsets.UTF_8).length);
        assertEquals(189, cut.length());
        assertEquals(189, cut.codePointCount(0, cut.length()));
        long time = SpectrogramName.parse("seed-" + STAMP + ".aswf", 0).time;
        assertEquals(cut + "-" + STAMP + ".aswf", SpectrogramName.recording(ascii187 + "é山🚗B", time));

        String ascii188 = repeated('A', 188);
        String emojiAtLimit = ascii188 + "🚗";
        assertEquals(emojiAtLimit, SpectrogramName.title(emojiAtLimit + "B", "", ""));
        assertEquals(192, emojiAtLimit.getBytes(StandardCharsets.UTF_8).length);
        assertEquals(190, emojiAtLimit.length());
        assertEquals(189, emojiAtLimit.codePointCount(0, emojiAtLimit.length()));

        String ascii191 = repeated('A', 191);
        assertEquals(ascii191, SpectrogramName.title(ascii191 + " B", "", ""));
    }

    @Test public void headerAndPickerFillOnlyMissingMultibyteTitleAndTime() throws Exception {
        String longTitle = repeated('Я', 63) + "山" + repeated('Ж', 31) + "🚗tail";
        String clipped = repeated('Я', 63) + "山" + repeated('Ж', 31);
        SpectrogramName filled = SpectrogramName.parse(".txt", 12).readHeader(header(1700000000000L, longTitle));
        assertEquals(clipped, filled.title);
        assertEquals(191, clipped.getBytes(StandardCharsets.UTF_8).length);
        assertEquals(1700000000000L, filled.time);
        assertFalse(filled.dated);
        assertEquals("TXT", filled.type);

        SpectrogramName keptTime = SpectrogramName.parse("Sensitivity-nano-3.txt", 10)
                .readHeader(header(0L, "Город"));
        assertEquals("Sensitivity-nano-3", keptTime.title);
        assertEquals(10L, keptTime.time);
        assertFalse(keptTime.dated);

        SpectrogramName fromHeader = SpectrogramName.parse("run.txt", 12)
                .forList(new SpectrogramMetadata(3, "Поле-2", 1700000000000L));
        assertEquals("Поле-2", fromHeader.title);
        assertEquals(1700000000000L, fromHeader.time);
        assertFalse(fromHeader.dated);

        SpectrogramName keptTitle = SpectrogramName.parse("run.txt", 12)
                .forList(new SpectrogramMetadata(3, "", 90));
        assertEquals("run", keptTitle.title);
        assertEquals(90L, keptTitle.time);
        assertFalse(keptTitle.dated);
    }

    @Test public void repeatedRecoveryStripsOnlyTrailingConflictAndKeepsTitleParts() {
        String title = "camp (2)-auto";
        String base = title + "-" + STAMP + ".aswf";
        long modified = 123456789L;
        assertEquals(base, SpectrogramName.recovery(base, modified));
        assertEquals(base, SpectrogramName.recovery(title + "-" + STAMP + " (2).aswf", modified));
        assertEquals(base, SpectrogramName.recovery(title + "-" + STAMP + " (3).aswf", modified));

        HashSet<String> used = new HashSet<>();
        assertEquals(base, SpectrogramName.available(base, used));
        used.add(base);
        String second = SpectrogramName.available(base, used);
        assertEquals(title + "-" + STAMP + " (2).aswf", second);
        used.add(second);
        String recoveredSecond = SpectrogramName.recovery(second, modified);
        assertEquals(base, recoveredSecond);
        String third = SpectrogramName.available(recoveredSecond, used);
        assertEquals(title + "-" + STAMP + " (3).aswf", third);
        used.add(third);
        String recoveredThird = SpectrogramName.recovery(third, modified);
        assertEquals(base, recoveredThird);
        assertEquals(title + "-" + STAMP + " (4).aswf", SpectrogramName.available(recoveredThird, used));
    }
}
