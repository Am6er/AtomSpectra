package org.fe57.atomspectra;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.TimeZone;
import java.util.zip.CRC32;

import static org.junit.Assert.*;

public class AswfAuditTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    private File indexed(String kind, aswf8.Spectrum... rows) throws Exception {
        File file = new File(folder.newFolder(), "rows.aswf");
        aswf8.AswfWriter.writeRawHeader(file.getPath(), "{\"source\":\"native\",\"kind\":\"" + kind
                + "\"}", 2, 1, 1, 0, null, Arrays.asList(rows));
        return file;
    }

    private static aswf8.Spectrum row(long seq) {
        return aswf8.Spectrum.of(new long[]{1, 2}, 500000, seq);
    }

    private SpectrogramArchive.Part read(File file) throws Exception {
        return new SpectrogramArchive.Part(file, 8, new CancellationToken());
    }

    // Only the second sequence number changes. Recompute the row CRC to test
    // semantic validation independently from the integrity check.
    private void sequence(File file, int seq) throws IOException {
        byte[] bytes = Files.readAllBytes(file.toPath());
        ByteBuffer b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        int index = (int) b.getLong(bytes.length - 40 + 16);
        int offset = (int) b.getLong(index + 8);
        b.putInt(offset + 36, seq);
        CRC32 crc = new CRC32();
        crc.update(bytes, offset, index - offset - 4);
        b.putInt(index - 4, (int) crc.getValue());
        Files.write(file.toPath(), bytes);
    }

    @Test public void indexedSegmentMustBeContiguousEvenWithValidCrc() throws Exception {
        File segment = indexed("segment", row(0), row(1));
        assertEquals(2, read(segment).count);
        sequence(segment, 2);
        IOException error = assertThrows(IOException.class, () -> read(segment));
        assertTrue(error.toString(), error.getMessage().contains("non-contiguous"));
        assertThrows(IllegalArgumentException.class, () -> indexed("segment", row(0), row(2)));
        assertEquals(2, read(indexed("segment", row(0xffffffffL), row(0))).count);
    }

    @Test public void indexedExportReportsGapsAndCountsIdenticalRowsOnce() throws Exception {
        File file = indexed("export", row(0), row(2));
        assertTrue(read(file).bounds.gaps);
        sequence(file, 0);
        SpectrogramReader.Bounds bounds = read(file).bounds;
        assertTrue(bounds.duplicates);
        assertFalse(bounds.gaps);
        try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
            SpectrogramRangeExporter.Sum sum = new SpectrogramRangeExporter.Sum();
            SpectrogramRangeExporter.sumAswf(reader, 0, 2, sum, new CancellationToken(), () -> {});
            assertArrayEquals(new long[]{1,2}, sum.counts);
            assertEquals(500000, sum.micros);
        }
    }

    private static aswf8.Spectrum timed(long end, long seq, int tag, long value) {
        byte[] field = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(value).array();
        return aswf8.Spectrum.of(end, 3000000, 1, seq, 0, new long[]{1,2}, null,
                Collections.singletonMap(tag, field));
    }

    @Test public void overlapUsesExplicitStartOrElapsedTimeAndFullPrecision() throws Exception {
        SpectrogramArchive archive = new SpectrogramArchive();
        SpectrogramArchive.Part a = read(indexed("export", timed(100000000, 0, 5, 0)));
        assertTrue(a.bounds.hasStart);
        assertEquals(0, a.bounds.start);
        archive.parts.add(a);
        SpectrogramArchive.Part b = read(indexed("export", timed(170000000, 0, 7, 4000000),
                timed(150000000, 1, 5, 99999999)));
        assertEquals(99999999, b.bounds.start);
        assertEquals(170000000, b.bounds.end);
        archive.parts.add(b);
        assertThrows(IOException.class, archive::sortAndCheck);
        assertEquals(90000000, read(indexed("export", timed(150000000, 0, 7, 6000000))).bounds.start);
    }

    @Test public void unsignedDurationAndTotalOverflowAreChecked() throws Exception {
        SpectrogramRangeExporter.Sum sum = new SpectrogramRangeExporter.Sum();
        double[] cal = {0, 1};
        sum.add(new long[]{1,2}, Long.MAX_VALUE, 0, cal, "d");
        sum.add(new long[]{1,2}, 1, 0, cal, "d");
        assertEquals(0x1.0p63 / 1e6, SpectrogramReader.seconds(sum.micros), 0);
        assertThrows(IOException.class, () -> sum.add(new long[]{1,2}, Long.MIN_VALUE, 0, cal, "d"));
        SpectrogramRangeExporter.Sum pulses = new SpectrogramRangeExporter.Sum();
        assertThrows(IOException.class, () -> pulses.add(new long[]{Long.MAX_VALUE, 1}, 1, 0, cal, "d"));
    }

    @Test public void txtRejectsNegativeUnderflowAndPreservesUnsignedMicros() throws Exception {
        File src = folder.newFile();
        File dest = new File(folder.getRoot(), "new.aswf");
        String header = "FORMAT: 3\ncomment\n0\n0\n0\n0\nname\ndevice\n18446744073709.551615\n2\n1\n0\n1\n";
        String delta = "0\n\n\n18446744073709.551615\n1\t2\n";
        Files.write(src.toPath(), (header + "-1e-500\n0\n" + delta).getBytes(StandardCharsets.UTF_8));
        assertThrows(IOException.class, () -> AtomTxtConverter.convert(src, dest, new CancellationToken(), n -> {}));
        Files.write(src.toPath(), (header + "0.1\n0\n" + delta).getBytes(StandardCharsets.UTF_8));
        assertTrue(AtomTxtConverter.convert(src, dest, new CancellationToken(), n -> {}).rounded);
        try (SpectrogramReader reader = new SpectrogramReader(dest, 8)) {
            assertEquals("18446744073709551615", reader.metadata.getString("base_us"));
            reader.readRange(0, 1, row -> assertEquals(-1L, row.micros));
        }
    }

    @Test public void mixedScalesAndZeroTimeNeverCreateFalseBinsOrMapPoints() {
        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
        data.addWindowSegment(null, 8, 0);
        data.addDelta(new long[1024], 1, 10, new double[]{0, 1}, RowTelemetry.EMPTY);
        data.addDelta(new long[5], 1, 20, new double[]{42}, RowTelemetry.EMPTY);
        data.addDelta(new long[5], 0, 30, new double[]{42}, RowTelemetry.position(55, 0));
        AtomSpectraSpectrogramData.Snapshot snapshot = data.takeSnapshot();
        assertFalse(snapshot.hasCalibration(0, 1));
        assertEquals(4, snapshot.channelToEnergy(0, 1, 4), 0);
        assertEquals(5, snapshot.averageSpectrum(0, 1, 0, 1).length);
        assertFalse(snapshot.canBinRows(2));
        assertFalse(data.hasLocatedRows());
        assertTrue(data.getMapSnapshot().isEmpty());
    }

    @Test public void repeatedResetsDoNotAccumulateEmptySegments() {
        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
        for (int i = 0; i < 100; i++) data.addSegment(new Spectrum(1024), null, "device");
        assertEquals(1, data.takeSnapshot().getSegments().size());
    }

    @Test public void fractionalXmlTimeUsesLocalOffsetAndSeparateBackground() throws Exception {
        TimeZone old = TimeZone.getDefault();
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("GMT+05:30"));
            Spectrum signal = new Spectrum(2).setSpectrum(new long[]{1,2}).setSpectrumTime(.5)
                    .setSpectrumDate(1700000000000L);
            Spectrum background = new Spectrum(2).setSpectrum(new long[]{8,9}).setSpectrumTime(.25);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            new SpectrumFileBqMoni().addSpectrum(signal).setBackgroundSpectrum(background)
                    .saveSpectrumAndCloseStream(new OutputStreamWriter(bytes, StandardCharsets.UTF_8), null);
            String xml = bytes.toString("UTF-8");
            assertTrue(xml.contains("T03:43:19.500+05:30</StartTime>"));
            assertTrue(xml.contains("T03:43:20.000+05:30</EndTime>"));
            assertTrue(xml.contains("<MeasurementTime>0.500000</MeasurementTime>"));
            assertTrue(xml.contains("<MeasurementTime>0.250000</MeasurementTime>"));
            assertTrue(xml.contains("<TotalPulseCount>17</TotalPulseCount>"));
        } finally {
            TimeZone.setDefault(old);
        }
    }
    @Test public void metadataRulesApplyToIndexedAndLiveProfiles() throws Exception {
        for (int mask : new int[]{0, 1, 3, 7, 15, 31}) {
            for (String invalid : new String[]{"\"fields\":{\"11\":\"private.invalid\"}",
                    "\"base_us\":\"01\"", "\"recovered\":true", "\"start\":123"}) {
                String json = "{\"kind\":\"export\",\"source\":\"native\"," + invalid + "}";
                File file = new File(folder.newFolder(), "bad.aswf");
                assertThrows(IOException.class, () -> aswf8.AswfWriter.writeRawHeader(file.getPath(),
                        json, 2, 4, mask, 0, null, Collections.singletonList(row(0))));
                assertFalse(file.exists());
            }
        }
    }

    @Test public void txtBoundsLinesAndHandlesSplitCrLf() throws Exception {
        char[] comment = new char[32756];
        Arrays.fill(comment, 'a');
        String body = "FORMAT: 3\r\n" + new String(comment) + "\r\n0\r\n0\r\n0\r\n0\r\nname\r\ndevice\r\n"
                + "0\r\n2\r\n1\r\n0\r\n1\r\n0\r\n0\r\n0\r\n\r\n\r\n1\r\n1\t2.0";
        try (AtomTxtConverter input = new AtomTxtConverter(new java.io.ByteArrayInputStream(
                body.getBytes(StandardCharsets.UTF_8)))) {
            assertArrayEquals(new long[]{1,2}, input.next().counts);
            assertNull(input.next());
        }
        byte[] oversized = new byte[2200000];
        Arrays.fill(oversized, (byte)'a');
        IOException error = assertThrows(IOException.class,
                () -> new AtomTxtConverter(new java.io.ByteArrayInputStream(oversized)));
        assertTrue(error.getMessage().contains("exceeds"));
    }
    @Test public void damagedCompleteAppendRowIsNotSilentlyTreatedAsTruncation() throws Exception {
        File file = new File(folder.getRoot(), "append.aswf");
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createAppendOnly(file.getPath(), 2)) {
            writer.write(row(0));
            writer.write(row(1));
        }
        byte[] image = Files.readAllBytes(file.toPath());
        Files.write(file.toPath(), Arrays.copyOf(image, image.length - 1));
        assertEquals(1, read(file).count);
        image[image.length - 1] ^= 1;
        Files.write(file.toPath(), image);
        assertThrows(IOException.class, () -> read(file));
    }

    @Test public void resumeAndRecoveryNeverCreateMissingArchives() {
        File absent = new File(folder.getRoot(), "missing.aswf");
        assertThrows(IOException.class, () -> aswf8.AswfWriter.resume(absent.getPath()));
        assertFalse(absent.exists());
        assertThrows(IOException.class, () -> aswf.AswfWriter.recover(absent.getPath()));
        assertFalse(absent.exists());
    }

    @Test public void wallClockIncludesPauseButMeasurementTimeDoesNot() throws Exception {
        File file = indexed("export", timed(30000000L, 0, 5, 0), timed(36030000000L, 1, 5, 36000000000L));
        SpectrogramRangeExporter.Sum sum = new SpectrogramRangeExporter.Sum();
        try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
            SpectrogramRangeExporter.sumAswf(reader, 0, 2, sum, new CancellationToken(), () -> {});
        }
        assertEquals(Long.valueOf(0), sum.startMillis);
        assertEquals(6000000, sum.micros);
        assertEquals(3603000, sum.end);
        Spectrum signal = new Spectrum(2).setSpectrum(sum.counts).setSpectrumTime(sum.micros / 1e6)
                .setSpectrumDate(sum.end);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        SpectrumFileBqMoni writer = new SpectrumFileBqMoni();
        writer.setSelectionStart(sum.startMillis);
        writer.addSpectrum(signal).setBackgroundSpectrum(signal)
                .saveSpectrumAndCloseStream(new OutputStreamWriter(bytes, StandardCharsets.UTF_8), null);
        String xml = bytes.toString("UTF-8");
        String start = xml.split("<StartTime>")[1].split("</StartTime>")[0];
        assertEquals(0, java.time.OffsetDateTime.parse(start).toInstant().toEpochMilli());
        assertTrue(xml.contains("<MeasurementTime>6.000000</MeasurementTime>"));
    }

    @Test public void pageBeginningInsideTimeBinKeepsOriginalGroups() {
        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
        data.addWindowSegment(null, 8, 1001);
        for (int i = 0; i < 4007; i++)
            data.addDelta(new long[]{i}, 1, i, new double[]{0, i < 3 ? 1 : 2}, RowTelemetry.EMPTY);
        AtomSpectraSpectrogramData.Snapshot snapshot = data.takeSnapshot();
        assertTrue(snapshot.canBinRows(4));
        AtomSpectraSpectrogramData.SegmentData s = snapshot.getSegments().get(0);
        assertEquals(0, s.binStart(0, 4));
        assertEquals(2, s.binEnd(0, 4));
        int bin = s.timeBin(5000 - 1001, 4);
        assertEquals(5000, s.binStart(bin, 4) + 1001);
        assertEquals(5003, s.binEnd(bin, 4) + 1001);
    }
}
