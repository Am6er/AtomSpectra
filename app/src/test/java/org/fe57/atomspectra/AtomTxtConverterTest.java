package org.fe57.atomspectra;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.*;

public class AtomTxtConverterTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();
    private static final String HEADER = "\ufeffFORMAT: 3\nспектр\n0\n0\n0\n0\nname\ndevice\n0.000123\n2\n1\n0\n3\n0.125\n10\n";
    private static final String ROW = "1700000000000\n0\n30\n1.000001\n2\t3.0\t\n";

    @Test public void pickerChecksBaselineAndSingleDigitGrammarAcrossCarriageReturnBoundaries() throws Exception {
        String header = HEADER.substring(HEADER.indexOf("device"));
        for (String end : new String[]{"\r", "\r\n", "\n"}) {
            for (int buffer : new int[]{1, 2, 7, 128}) {
                for (String invalid : new String[]{"", "0.125", "10"}) {
                    String record = (invalid.isEmpty() ? header : header.replace(invalid + "\n", "\n")) + ROW;
                    try (AtomTxtConverter.Lines lines = new AtomTxtConverter.Lines(
                            new java.io.ByteArrayInputStream(record.replace("\n", end)
                                    .getBytes(StandardCharsets.UTF_8)), buffer)) {
                        assertEquals("baseline " + invalid + ", buffer " + buffer,
                                invalid.isEmpty(), AtomTxtConverter.hasTimedRow(lines));
                    }
                }
            }
        }
        for (String invalid : new String[]{"0\n1", "65537\n1", "2\n-1", "2\n33"}) {
            try (AtomTxtConverter.Lines lines = new AtomTxtConverter.Lines(
                    new java.io.ByteArrayInputStream((header.replace("2\n1", invalid) + ROW)
                            .getBytes(StandardCharsets.UTF_8)), 3)) {
                assertFalse(invalid, AtomTxtConverter.hasTimedRow(lines));
            }
        }
        for (char digit : new char[]{'/', '0', '9', ':'}) {
            String row = ROW.replace("2\t", digit + "\t");
            try (AtomTxtConverter.Lines lines = new AtomTxtConverter.Lines(
                    new java.io.ByteArrayInputStream((header + row).getBytes(StandardCharsets.UTF_8)), 1)) {
                assertEquals("character " + digit, digit == '0' || digit == '9',
                        AtomTxtConverter.hasTimedRow(lines));
            }
        }
    }

    @Test public void failedStagingDeletionDefersCleanupAndPreservesConversionError() throws Exception {
        File src = tmp.newFile();
        byte[] bytes = (HEADER + ROW + "invalid-time\n").getBytes(StandardCharsets.UTF_8);
        Files.write(src.toPath(), bytes);
        class BusyDestination extends File {
            int deletions, deferred;
            BusyDestination() { super(tmp.getRoot(), "locked.aswf"); }
            @Override public boolean delete() { deletions++; return false; }
            @Override public void deleteOnExit() { deferred++; }
        }
        BusyDestination dest = new BusyDestination();
        IOException error = assertThrows(IOException.class,
                () -> AtomTxtConverter.convert(src, dest, new CancellationToken(), ignored -> {}));
        assertTrue(error.toString(), error.getMessage().contains("#2"));
        assertEquals(1, dest.deletions);
        assertEquals(1, dest.deferred);
        assertTrue(dest.isFile());
        assertArrayEquals(bytes, Files.readAllBytes(src.toPath()));
        // A subsequent collision must not schedule an existing file for cleanup.
        byte[] staged = Files.readAllBytes(dest.toPath());
        assertThrows(IOException.class,
                () -> AtomTxtConverter.convert(src, dest, new CancellationToken(), ignored -> {}));
        assertEquals(1, dest.deletions);
        assertEquals(1, dest.deferred);
        assertArrayEquals(staged, Files.readAllBytes(dest.toPath()));
    }

    @Test public void metadataJsonFailureIsWrappedAsIOException() throws Exception {
        File src = tmp.newFile();
        Files.write(src.toPath(), (HEADER + ROW).getBytes(StandardCharsets.UTF_8));
        try (AtomTxtConverter input = new AtomTxtConverter(new java.io.FileInputStream(src))) {
            java.lang.reflect.Field calibration = AtomTxtConverter.class.getDeclaredField("calibration");
            calibration.setAccessible(true);
            double[] values = (double[]) calibration.get(input);
            values[0] = Double.NaN;
            java.lang.reflect.Method metadata = AtomTxtConverter.class.getDeclaredMethod("metadata");
            metadata.setAccessible(true);
            try {
                metadata.invoke(input);
                fail("non-finite calibration accepted in metadata JSON");
            } catch (java.lang.reflect.InvocationTargetException error) {
                assertTrue(error.getCause() instanceof IOException);
            }
        }
    }

    @Test public void onlyTimedRowsAfterTheBaselineIdentifyALegacyRecording() throws Exception {
        for (String end : new String[]{"", "\n\n", "\r\n"}) {
            byte[] baseline = (HEADER + end).getBytes(StandardCharsets.UTF_8);
            try (AtomTxtConverter input = new AtomTxtConverter(new java.io.ByteArrayInputStream(baseline))) {
                assertNull("A standalone spectrum has no time series", input.next());
            }
            byte[] series = (HEADER + end + ROW).getBytes(StandardCharsets.UTF_8);
            try (AtomTxtConverter input = new AtomTxtConverter(new java.io.ByteArrayInputStream(series))) {
                assertArrayEquals(new long[]{2, 3}, input.next().counts);
                assertNull(input.next());
            }
        }
    }

    @Test public void interruptedWriteIdentifiesItsRowAndLeavesNoPartialConversion() throws Exception {
        File src = tmp.newFile(), dest = new File(tmp.getRoot(), "interrupted.aswf");
        StringBuilder text = new StringBuilder(HEADER);
        for (int i = 0; i < 101; i++) text.append(ROW);
        byte[] original = text.toString().getBytes(StandardCharsets.UTF_8);
        Files.write(src.toPath(), original);
        IOException error;
        try {
            error = assertThrows(IOException.class, () -> AtomTxtConverter.convert(src, dest,
                    new CancellationToken(), new AtomTxtConverter.ConversionProgress() {
                        @Override public void converting(long rows) {
                            assertEquals(100, rows);
                            Thread.currentThread().interrupt();
                        }
                        @Override public void verifying(long rows, long total) {
                            fail("Incomplete output must not enter verification");
                        }
                    }));
        } finally {
            Thread.interrupted();
        }
        assertTrue(error.toString(), error.getMessage().startsWith("FORMAT 3 #101: "));
        assertTrue(error.getCause() instanceof java.nio.channels.ClosedByInterruptException);
        assertFalse(dest.exists());
        assertArrayEquals(original, Files.readAllBytes(src.toPath()));
        AtomTxtConverter.convert(src, dest, new CancellationToken(), rows -> {});
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(dest.getPath())) {
            assertTrue(reader.isComplete());
            assertEquals(101, reader.rowCount());
            assertArrayEquals(new long[]{2, 3}, reader.readRow(100).counts);
        }
    }

    @Test public void invalidHeaderIsRejectedBeforeCreatingAFile() throws Exception {
        File src = tmp.newFile(), dest = new File(tmp.getRoot(), "bad-header.aswf");
        for (String[] variant : new String[][]{
                {"FORMAT: 3", "FORMAT: 2", "Expected FORMAT: 3"},
                {"0.000123", "-1", "Negative duration"},
                {"0.000123", "1e100", "Invalid microseconds"},
                {"0.000123", "18446744073709.551616", "Duration overflow"},
                {"\n2\n1\n", "\n0\n1\n", "Invalid channel count or degree"},
                {"\n2\n1\n", "\n65537\n1\n", "Invalid channel count or degree"},
                {"\n2\n1\n", "\n2\n-1\n", "Invalid channel count or degree"},
                {"\n2\n1\n", "\n2\n33\n", "Invalid channel count or degree"},
                {"\n3\n", "\n1e1000\n", "Overflow"},
                {"0.125", "1e1000", "Baseline overflow"}}) {
            byte[] data = (HEADER.replace(variant[0], variant[1]) + ROW).getBytes(StandardCharsets.UTF_8);
            Files.write(src.toPath(), data);
            IOException error = assertThrows(IOException.class,
                    () -> AtomTxtConverter.convert(src, dest, new CancellationToken(), n -> fail()));
            assertTrue(error.toString(), error.getMessage().startsWith("FORMAT 3 header: " + variant[2]));
            assertFalse(dest.exists());
            assertArrayEquals(data, Files.readAllBytes(src.toPath()));
        }
    }

    @Test public void invalidCoordinatesTimestampsAndCountsReportTheExactSourceRow() throws Exception {
        File src = tmp.newFile(), dest = new File(tmp.getRoot(), "bad-row.aswf");
        for (String[] variant : new String[][]{
                {"1700000000000", "922337203685478", "Timestamp overflow"},
                {"1700000000000", "-922337203685478", "Timestamp overflow"},
                {"\n0\n30\n", "\n91\n30\n", "Invalid GPS"},
                {"\n0\n30\n", "\n30\n-181\n", "Invalid GPS"},
                {"\n0\n30\n", "\nNaN\n1\n", "Incomplete GPS pair"},
                {"\n0\n30\n", "\n1\nNaN\n", "Incomplete GPS pair"},
                {"\n0\n30\n", "\n\n30\n", "Incomplete GPS pair"},
                {"3.0", "3.", "Missing fractional part"},
                {"3.0", "3.01", "Expected an integral count"},
                {"3.0", "", "Missing channel 1"}}) {
            byte[] data = (HEADER + ROW + "\n" + ROW.replace(variant[0], variant[1])).getBytes(StandardCharsets.UTF_8);
            Files.write(src.toPath(), data);
            IOException error = assertThrows(IOException.class,
                    () -> AtomTxtConverter.convert(src, dest, new CancellationToken(), n -> fail()));
            assertEquals("FORMAT 3 #2: " + variant[2], error.getMessage());
            assertFalse(dest.exists());
            assertArrayEquals(data, Files.readAllBytes(src.toPath()));
        }
    }

    @Test public void changedInputBetweenConversionAndVerificationNeverPublishesTheCopy() throws Exception {
        File src = tmp.newFile(), dest = new File(tmp.getRoot(), "unverified.aswf");
        String original = HEADER + ROW;
        String badRow = "FORMAT 3 #1: verification failed";
        for (String[] variant : new String[][]{
                {HEADER.replace("0.125", "0.5") + ROW, "Invalid converted baseline"},
                {HEADER.replace("0.000123", "0.000124") + ROW, "Invalid converted header"},
                {HEADER.replace("device", "another detector") + ROW, "Invalid converted header"},
                {HEADER.replace("name", "renamed") + ROW, "Invalid converted header"},
                {HEADER, badRow},
                {HEADER + ROW.replace("1.000001", "1.1"), badRow},
                {HEADER + ROW.replace("1700000000000", "0"), badRow},
                {HEADER + ROW.replace("3.0", "4.0"), badRow},
                {HEADER.replace("\n3\n", "\n2\n") + ROW, badRow},
                {HEADER + ROW.replace("\n30\n", "\n0\n"), badRow},
                {original + ROW, "Missing converted rows"}}) {
            Files.write(src.toPath(), original.getBytes(StandardCharsets.UTF_8));
            byte[] changed = variant[0].getBytes(StandardCharsets.UTF_8);
            AtomTxtConverter.ConversionProgress progress = new AtomTxtConverter.ConversionProgress() {
                @Override public void converting(long rows) { fail(); }
                @Override public void verifying(long rows, long total) {
                    if (rows != 0) return;
                    assertEquals(1, total);
                    try {
                        Files.write(src.toPath(), changed);
                    } catch (IOException e) { throw new AssertionError(e); }
                }
            };
            IOException error = assertThrows(IOException.class,
                    () -> AtomTxtConverter.convert(src, dest, new CancellationToken(), progress));
            assertEquals(variant[1], error.getMessage());
            assertFalse(dest.exists());
            assertArrayEquals(changed, Files.readAllBytes(src.toPath()));
        }
    }

    @Test public void headerOnlyConversionChecksCalibrationEvenWithoutRows() throws Exception {
        File src = tmp.newFile(), dest = new File(tmp.getRoot(), "empty.aswf");
        byte[] empty = HEADER.getBytes(StandardCharsets.UTF_8);
        Files.write(src.toPath(), empty);
        AtomTxtConverter.convert(src, dest, new CancellationToken(), n -> {});
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(dest.getPath())) {
            assertEquals(0, reader.rowCount());
            assertEquals(3, reader.metadata().getJSONArray("calibration").getDouble(1), 0);
        }
        Files.delete(dest.toPath());
        byte[] changed = HEADER.replace("\n3\n", "\n4\n").getBytes(StandardCharsets.UTF_8);
        AtomTxtConverter.ConversionProgress progress = new AtomTxtConverter.ConversionProgress() {
            @Override public void converting(long rows) { fail(); }
            @Override public void verifying(long rows, long total) {
                try {
                    Files.write(src.toPath(), changed);
                } catch (IOException e) { throw new AssertionError(e); }
            }
        };
        IOException error = assertThrows(IOException.class,
                () -> AtomTxtConverter.convert(src, dest, new CancellationToken(), progress));
        assertEquals("Invalid converted calibration", error.getMessage());
        assertFalse(dest.exists());
        assertArrayEquals(changed, Files.readAllBytes(src.toPath()));
    }

    @Test public void verificationRejectsIncompleteOrMislabeledStagingFilesAndKeepsTheTxt() throws Exception {
        File src = tmp.newFile(), dest = new File(tmp.getRoot(), "staging.aswf");
        byte[] empty = HEADER.getBytes(StandardCharsets.UTF_8);
        Files.write(src.toPath(), empty);
        for (String defect : new String[]{"incomplete", "original", "lines", "shortHeader",
                "calibration", "shortScale"}) {
            AtomTxtConverter.ConversionProgress progress = new AtomTxtConverter.ConversionProgress() {
                @Override public void converting(long rows) { fail(); }
                @Override public void verifying(long rows, long total) {
                    assertEquals(0, total);
                    try {
                        org.json.JSONObject metadata;
                        double[] baseline;
                        try (aswf8.AswfReader reader = aswf8.AswfReader.open(dest.getPath())) {
                            metadata = reader.metadata();
                            baseline = reader.baseline();
                        }
                        switch (defect) {
                            case "original": metadata.remove("original"); break;
                            case "lines": metadata.getJSONObject("original").remove("lines"); break;
                            case "shortHeader": metadata.getJSONObject("original").getJSONArray("lines").remove(1); break;
                            case "calibration": metadata.remove("calibration"); break;
                            case "shortScale": metadata.getJSONArray("calibration").remove(1); break;
                        }
                        Files.delete(dest.toPath());
                        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.openRawHeader(
                                dest.getPath(), metadata.toString(), baseline.length, 4, 15, 2, baseline)) {
                            if (!defect.equals("incomplete")) writer.complete();
                        }
                    } catch (IOException | org.json.JSONException e) { throw new AssertionError(e); }
                }
            };
            IOException failure = assertThrows(IOException.class,
                    () -> AtomTxtConverter.convert(src, dest, new CancellationToken(), progress));
            String field = defect.equals("calibration") || defect.equals("shortScale") ? "calibration" : "header";
            assertEquals(defect, defect.equals("incomplete") ? "live recording is not complete"
                    : "Invalid converted " + field, failure.getMessage());
            assertFalse(dest.exists());
            assertArrayEquals(empty, Files.readAllBytes(src.toPath()));
        }
    }

    @Test public void onlyTheLegacyZeroPairSuppressesAnOtherwiseValidPosition() throws Exception {
        File src = tmp.newFile(), dest = new File(tmp.getRoot(), "meridian.aswf");
        String text = HEADER + ROW + ROW.replace("\n0\n30\n", "\n-42.5\n0\n")
                + ROW.replace("\n0\n30\n", "\n-0.0\n0.0\n");
        Files.write(src.toPath(), text.getBytes(StandardCharsets.UTF_8));
        AtomTxtConverter.convert(src, dest, new CancellationToken(), n -> {});
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(dest.getPath())) {
            assertEquals(3, reader.rowCount());
            java.nio.ByteBuffer coordinates = java.nio.ByteBuffer.allocate(16).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            assertArrayEquals(coordinates.putDouble(0).putDouble(30).array(), reader.readRow(0).fields.get(1));
            coordinates.clear();
            assertArrayEquals(coordinates.putDouble(-42.5).putDouble(0).array(), reader.readRow(1).fields.get(1));
            assertFalse(reader.readRow(2).fields.containsKey(1));
        }
    }

    @Test public void automaticConversionIncludesRowsOutsideWindow() throws Exception {
        File src = tmp.newFile("old.bin"), dest = new File(tmp.getRoot(), "copy.aswf");
        StringBuilder text = new StringBuilder(HEADER);
        for (int i = 0; i < 35000; i++) text.append(ROW);
        text.append("0\nNaN\nNaN\n0\n0\t4294967295\n");
        byte[] bytes = text.toString().getBytes(StandardCharsets.UTF_8);
        Files.write(src.toPath(), bytes);
        AtomTxtConverter.convert(src, dest, new CancellationToken(), n -> {});
        assertArrayEquals(bytes, Files.readAllBytes(src.toPath()));
        try (aswf8.AswfReader r = aswf8.AswfReader.open(dest.getPath())) {
            assertEquals(35001, r.rowCount());
            assertEquals(2, r.baselineType());
            assertArrayEquals(new double[]{.125, 10}, r.baseline(), 0);
            assertEquals("123", r.metadata().getString("base_us"));
            assertEquals("спектр", r.metadata().getJSONObject("original").getJSONArray("lines").getString(1));
            assertEquals(1000001, r.readRow(0).durationUs);
            assertTrue(r.readRow(0).fields.containsKey(1));
            assertFalse(r.readRow(0).fields.containsKey(14));
            aswf8.Spectrum last = r.readRow(35000);
            assertEquals(0, last.durationUs);
            assertEquals(Long.MIN_VALUE, last.endTicks);
            assertEquals(4294967295L, last.counts[1]);
            assertFalse(last.fields.containsKey(1));
        }
    }

    @Test public void rejectsTruncationInvalidCountsAndSubMicroseconds() throws Exception {
        File src = tmp.newFile(), dest = new File(tmp.getRoot(), "copy.aswf");
        for (String bad : new String[]{"1\n0\n", "0\n1\n\n1\n1\t2\n", "0\n\n\n1e-29\n1\t1\n",
                "0\n\n\n1\n1\t2\t3\n", "0\n\n\n1\n-1\t0\n", "0\n\n\n1\n1\t4294967296\n"}) {
            Files.write(src.toPath(), (HEADER + ROW + bad).getBytes(StandardCharsets.UTF_8));
            IOException e = assertThrows(IOException.class,
                    () -> AtomTxtConverter.convert(src, dest, new CancellationToken(), n -> {}));
            assertTrue(e.getMessage(), e.getMessage().contains("#2"));
            assertFalse(dest.exists());
        }
    }

    @Test public void cancellationAndCollisionLeaveOriginalIntact() throws Exception {
        File src = tmp.newFile(), dest = new File(tmp.getRoot(), "copy.aswf");
        Files.write(src.toPath(), (HEADER + ROW).getBytes(StandardCharsets.UTF_8));
        CancellationToken token = new CancellationToken();
        token.cancel();
        assertThrows(IOException.class, () -> AtomTxtConverter.convert(src, dest, token, n -> {}));
        assertFalse(dest.exists());
        Files.write(dest.toPath(), new byte[]{42});
        assertThrows(IOException.class, () -> AtomTxtConverter.convert(src, dest, new CancellationToken(), n -> {}));
        assertArrayEquals(new byte[]{42}, Files.readAllBytes(dest.toPath()));
    }

    @Test public void headerChangedDuringConversionFailsVerificationAndKeepsSourceIntact() throws Exception {
        File src = tmp.newFile(), dest = new File(tmp.getRoot(), "changed-while-importing.aswf");
        StringBuilder rows = new StringBuilder();
        for (int i = 0; i < 100; i++) rows.append(ROW);
        String original = HEADER + rows;
        for (String[] variant : new String[][]{
                {"0.000123", "0.000124", "Invalid converted header"},
                {"device", "second", "Invalid converted header"},
                {"\n3\n", "\n4\n", "FORMAT 3 #1: verification failed"}}) {
            // A same-size edit leaves the active stream at EOF. Only verification can detect it.
            String changedText = original.replace(variant[0], variant[1]);
            assertEquals(original.length(), changedText.length());
            byte[] changed = changedText.getBytes(StandardCharsets.UTF_8);
            Files.write(src.toPath(), original.getBytes(StandardCharsets.UTF_8));
            AtomTxtConverter.ConversionProgress progress = new AtomTxtConverter.ConversionProgress() {
                @Override public void converting(long rows) {
                    assertEquals(100, rows);
                    try {
                        Files.write(src.toPath(), changed);
                    } catch (IOException e) { throw new AssertionError(e); }
                }
                @Override public void verifying(long rows, long total) { }
            };
            IOException error = assertThrows(IOException.class,
                    () -> AtomTxtConverter.convert(src, dest, new CancellationToken(), progress));
            assertEquals(variant[2], error.getMessage());
            assertFalse(dest.exists());
            assertArrayEquals(changed, Files.readAllBytes(src.toPath()));
        }
    }

    @Test public void decimalCommasAreRejectedWhileIntegralDotFormsAreAccepted() throws Exception {
        File src = tmp.newFile(), dest = new File(tmp.getRoot(), "comma-decimal.aswf");
        for (String[] variant : new String[][]{
                {"\n0\n3\n", "\n0\n3,0\n", "FORMAT 3 header: "},
                {"0.125", "0,125", "FORMAT 3 header: "},
                {"0.000123", "0,000123", "FORMAT 3 header: "},
                {"\n0\n30\n", "\n0,0\n30\n", "FORMAT 3 #1: "},
                {"1.000001", "1,000001", "FORMAT 3 #1: "},
                {"\t3.0\t", "\t3,0\t", "FORMAT 3 #1: "}}) {
            byte[] data = (HEADER + ROW).replace(variant[0], variant[1]).getBytes(StandardCharsets.UTF_8);
            Files.write(src.toPath(), data);
            IOException error = assertThrows(IOException.class,
                    () -> AtomTxtConverter.convert(src, dest, new CancellationToken(), n -> fail()));
            assertTrue(error.getMessage(), error.getMessage().startsWith(variant[2]));
            assertFalse(dest.exists());
            assertArrayEquals(data, Files.readAllBytes(src.toPath()));
        }
        String validText = (HEADER + ROW).replace("2\t3.0\t", "2.000\t3.000\t");
        byte[] valid = validText.getBytes(StandardCharsets.UTF_8);
        Files.write(src.toPath(), valid);
        try {
            AtomTxtConverter.convert(src, dest, new CancellationToken(), n -> {});
            try (aswf8.AswfReader reader = aswf8.AswfReader.open(dest.getPath())) {
                assertEquals(1, reader.rowCount());
                aswf8.Spectrum row = reader.readRow(0);
                assertArrayEquals(new long[]{2, 3}, row.counts);
                assertEquals(1000001, row.durationUs);
            }
            assertArrayEquals(valid, Files.readAllBytes(src.toPath()));
        } finally {
            Files.deleteIfExists(dest.toPath());
        }
    }

    @Test public void utf8BomlessMixedLineEndingsAndMalformedBytesAreHandledAtBufferBoundaries() throws Exception {
        File src = tmp.newFile(), dest = new File(tmp.getRoot(), "utf-boundary.aswf");
        StringBuilder device = new StringBuilder();
        for (int i = 0; i < 32737; i++) device.append('\u0434');
        device.append("\uD83D\uDE00").append("-detector");
        StringBuilder text = new StringBuilder();
        text.append("FORMAT: 3\n\u0441\u043f\u0435\u043a\u0442\u0440\n0\n0\n0\n0\nname\n").append(device).append("\r\n");
        text.append("0.000123\r2\n1\r\n0\n3\r\n0.125\r10\n");
        text.append(ROW).append("\r\n").append(ROW.replace("\n", "\r\n")).append(ROW.replace("\n", "\r"));
        byte[] bytes = text.toString().getBytes(StandardCharsets.UTF_8);
        Files.write(src.toPath(), bytes);
        try {
            AtomTxtConverter.convert(src, dest, new CancellationToken(), n -> {});
            assertArrayEquals(bytes, Files.readAllBytes(src.toPath()));
            try (aswf8.AswfReader reader = aswf8.AswfReader.open(dest.getPath())) {
                assertEquals(3, reader.rowCount());
                for (int i = 0; i < 3; i++) {
                    aswf8.Spectrum row = reader.readRow(i);
                    assertEquals(1000001, row.durationUs);
                    assertEquals(1700000000000L * 10000L, row.endTicks);
                    assertArrayEquals(new long[]{2, 3}, row.counts);
                    assertTrue(row.fields.containsKey(1));
                }
                org.json.JSONObject metadata = reader.metadata();
                assertEquals("123", metadata.getString("base_us"));
                org.json.JSONArray lines = metadata.getJSONObject("original").getJSONArray("lines");
                String[] expected = {"FORMAT: 3", "\u0441\u043f\u0435\u043a\u0442\u0440", "0", "0", "0", "0", "name",
                        device.toString(), "0.000123", "2", "1"};
                assertEquals(expected.length, lines.length());
                for (int i = 0; i < expected.length; i++)
                    assertEquals(expected[i], lines.getString(i));
            }
        } finally {
            Files.deleteIfExists(dest.toPath());
        }
        File badDest = new File(tmp.getRoot(), "malformed-utf.aswf");
        byte[] malformed = (HEADER.replace("0.000123", "0.0X0123") + ROW).getBytes(StandardCharsets.UTF_8);
        int marker = -1;
        for (int i = 0; i < malformed.length; i++) if (malformed[i] == 'X') { marker = i; break; }
        assertTrue(marker >= 0);
        malformed[marker] = (byte) 0xFF;
        Files.write(src.toPath(), malformed);
        IOException error = assertThrows(IOException.class,
                () -> AtomTxtConverter.convert(src, badDest, new CancellationToken(), n -> fail()));
        assertTrue(error.getMessage(), error.getMessage().startsWith("FORMAT 3 header: "));
        assertFalse(badDest.exists());
        assertArrayEquals(malformed, Files.readAllBytes(src.toPath()));
    }
}
