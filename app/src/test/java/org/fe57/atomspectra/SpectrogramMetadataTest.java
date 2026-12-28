package org.fe57.atomspectra;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;

import static org.junit.Assert.*;

public class SpectrogramMetadataTest {
    private static ByteArrayInputStream text(String value) {
        return new ByteArrayInputStream(value.getBytes(StandardCharsets.UTF_8));
    }

    @Test public void standaloneBaselineIsNotARecordingAndOnlyFirstCompleteRowIsNeeded() throws Exception {
        String baseline = "\ufeffFORMAT: 3\r\ncomment\r\n1700000000000\r\n0\r\n0\r\n0\r\nLake\r\n"
                + "B3\r\n1.000123\r\n2\r\n1\r\n0\r\n3\r\n0.125\r\n10\r\n";
        assertFalse(SpectrogramMetadata.read(text(baseline)).timedRows);
        for (String partial : new String[]{"1700000001000\n", "1700000001000\n0\n0\n1\n2\n",
                "not-a-time\n0\n0\n1\n2\t3\n"})
            assertFalse(SpectrogramMetadata.read(text(baseline + partial)).timedRows);
        String row = "1700000001000\n0\n0\n1\n2\t3.0\t\n";
        StringBuilder tail = new StringBuilder();
        for (int i = 0; i < 10000; i++) tail.append(row);
        ByteArrayInputStream input = text(baseline + row + tail);
        SpectrogramMetadata metadata = SpectrogramMetadata.read(input);
        assertEquals(3, metadata.format);
        assertEquals("Lake", metadata.title);
        assertTrue(metadata.timedRows);
        assertTrue("Discovery must not scan the whole series", input.available() > 100000);
        for (int size = 1; size <= 24; size++) {
            // Split CRLF and a channel value at different positions in the buffer.
            try (AtomTxtConverter.Lines lines = new AtomTxtConverter.Lines(text(baseline + row), size)) {
                for (int i = 0; i < 7; i++) lines.required();
                assertTrue("buffer " + size, AtomTxtConverter.hasTimedRow(lines));
            }
        }
        assertFalse(SpectrogramMetadata.read(text(baseline.replace("0.125", "") + row)).timedRows);
    }

    @Test public void contentWinsForDisplayButNotConversionAndDateComesFromName() throws Exception {
        String txt = "\ufeffFORMAT: 3\r\ncomment\r\n1700000000000\r\n0\r\n0\r\n0\r\nРека\r\nB3\r\n";
        SpectrogramMetadata data = SpectrogramMetadata.read(text(txt));
        assertEquals(3, data.format);
        SpectrogramName name = SpectrogramName.parse("Spectrogram-Field-2026-11-28_17-48-04.txt", 5);
        assertEquals("Река", name.forList(data).title);
        assertEquals(name.time, name.forList(data).time);
        assertEquals("Field-2026-11-28_17-48-04.aswf", name.readHeader(text(txt)).output());
        assertEquals(1700000000000L, SpectrogramName.parse("Field.txt", 5).forList(data).time);
    }

    @Test public void longCommentDoesNotHideTheTimestampOrTitle() throws Exception {
        for (String eol : new String[]{"\r", "\n", "\r\n"}) {
            String txt = String.join(eol, "FORMAT: 3", new String(new char[9000]).replace('\0', 'x'),
                    "1700000000000", "0", "0", "0", "Река", "B3");
            SpectrogramMetadata data = SpectrogramMetadata.read(text(txt));
            assertEquals(3, data.format);
            assertEquals(1700000000000L, data.time);
            assertEquals("Река", data.title);
        }
    }

    @Test public void longTitleIsBoundedForPickerButSanitizedBeforeNaming() throws Exception {
        String txt = "FORMAT: 3\ncomment\n42\n0\n0\n0\n" + new String(new char[9000]).replace('\0', '.') + "River\n";
        assertEquals(512, SpectrogramMetadata.read(text(txt)).title.length());
        assertEquals("River", SpectrogramName.parse("Spectrogram-.txt", 0).readHeader(text(txt)).title);
        assertEquals(0, SpectrogramMetadata.read(text("This is an unrelated long line")).format);
    }

    @Test public void convertedAndNativeTitlesAndFallbacks() throws Exception {
        JSONObject json = new JSONObject().put("source", "atom3").put("original", new JSONObject()
                .put("lines", new JSONArray(Arrays.asList("FORMAT: 3", "", "42", "", "", "", "Town"))));
        SpectrogramMetadata converted = SpectrogramMetadata.aswfHeader(8, json);
        assertEquals("Town", converted.title);
        assertEquals(42, converted.time);
        assertEquals("Native", SpectrogramMetadata.aswfHeader(8, json.put("title", "Native")).title);
        SpectrogramMetadata other = SpectrogramMetadata.read(text("a text file\n"));
        assertEquals(0, other.format);
        SpectrogramName name = SpectrogramName.parse("notes.txt", 523).forList(other);
        assertEquals("notes", name.title);
        assertEquals(523, name.time);
    }

    @Test public void bothVersionsConsumeExactlyPrefixAndJsonAndCheckCrc() throws Exception {
        for (String file : new String[]{"demo", "v8/demo"}) {
            byte[] bytes = Files.readAllBytes(new File(getClass().getResource("/aswf/" + file + ".aswf").toURI()).toPath());
            int end = 32 + ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getInt(8);
            ByteArrayInputStream input = new ByteArrayInputStream(bytes);
            assertEquals(file.equals("demo") ? 7 : 8, SpectrogramMetadata.read(input).format);
            assertEquals(bytes.length - end, input.available());
            SpectrogramMetadata.read(new ByteArrayInputStream(bytes, 0, end));
            bytes[32] ^= 1;
            assertThrows(IOException.class, () -> SpectrogramMetadata.read(new ByteArrayInputStream(bytes)));
            assertThrows(IOException.class, () -> SpectrogramMetadata.read(new ByteArrayInputStream(bytes, 0, end - 1)));
        }
    }
}
