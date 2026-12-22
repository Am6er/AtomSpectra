package org.fe57.atomspectra;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.zip.CRC32;

import static org.junit.Assert.*;

public class SpectrogramReaderTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();
    private final CancellationToken token = new CancellationToken();

    private File sample(String name) throws Exception {
        return new File(getClass().getResource("/aswf/" + name + ".aswf").toURI());
    }

    @Test public void opensAllSdkProfilesBySignature() throws Exception {
        for (String name : new String[]{"sample", "sdk", "demo", "mixed", "live", "v8/demo"}) {
            File file = sample(name);
            int version = SpectrogramReader.version(file);
            assertEquals(name.startsWith("v8") ? 8 : 7, version);
            try (SpectrogramReader r = new SpectrogramReader(file, version)) {
                r.validate(token, 16000000);
                long[] count = {0};
                r.readRange(0, r.rows, row -> {
                    assertTrue(row.counts.length > 0);
                    count[0]++;
                });
                assertTrue(r.rows > 0);
                assertEquals(r.rows, count[0]);
            }
        }
    }

    @Test public void referenceTelemetryAndBadPressureWithValidCrc() throws Exception {
        File file = sample("v8/reference");
        try (SpectrogramReader r = new SpectrogramReader(file, 8)) {
            r.readRange(0, 1, row -> {
                assertArrayEquals(new long[]{1, 2}, row.counts);
                assertEquals(760, row.telemetry.pressure, 0);
                assertEquals(500, row.millis - row.telemetry.fixMillis, 0);
                assertEquals(.25, row.telemetry.compensated, 0);
                assertEquals(4, row.telemetry.compensatedError, 0);
                assertEquals(55.75, row.telemetry.latitude, 0);
                assertEquals(.5, row.telemetry.speedAccuracy, 0);
            });
        }
        byte[] image = Files.readAllBytes(file.toPath());
        ByteBuffer b = ByteBuffer.wrap(image).order(ByteOrder.LITTLE_ENDIAN);
        int p = 67 + 44 + 2;
        while (b.getShort(p) != 18) p += 4 + b.getShort(p + 2);
        b.putFloat(p + 4, 0);
        CRC32 crc = new CRC32();
        crc.update(image, 67, 155);
        b.putInt(222, (int) crc.getValue());
        File bad = tmp.newFile("renamed.txt");
        Files.write(bad.toPath(), image);
        try (SpectrogramReader reader = new SpectrogramReader(bad, SpectrogramReader.version(bad))) {
            assertThrows(IOException.class, () -> reader.readRange(0, 1, row -> fail()));
        }
        image[3] = '7';
        Files.write(bad.toPath(), image);
        assertThrows(IOException.class, () -> SpectrogramReader.version(bad));
    }

    @Test public void exclusiveWriterAndInterruptedSnapshot() throws Exception {
        File f = new File(tmp.getRoot(), "live.aswf");
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(f.getPath(), 5)) {
            for (int i = 0; i < 513; i++) writer.write(new long[]{i, 0, 0, 0, 1}, 10000);
            byte[] before = Files.readAllBytes(f.toPath());
            assertThrows(IOException.class, () -> aswf8.AswfWriter.createLive(f.getPath(), 5));
            assertThrows(IOException.class, () -> aswf8.AswfWriter.resume(f.getPath()));
            assertArrayEquals(before, Files.readAllBytes(f.toPath()));
            try (SpectrogramReader snap = new SpectrogramReader(f, 8)) {
                assertFalse(snap.complete);
                assertEquals(513, snap.rows);
                SpectrogramRangeExporter.Sum sum = new SpectrogramRangeExporter.Sum();
                SpectrogramRangeExporter.sumAswf(snap, 255, 258, sum, token, () -> {});
                assertArrayEquals(new long[]{768,0,0,0,3}, sum.counts);
                assertEquals(30000, sum.micros);
            }
            writer.complete();
        }
    }

    @Test public void largeControlFileWhenSupplied() throws Exception {
        String path = System.getenv("ATOM_ASWF_CONTROL");
        org.junit.Assume.assumeNotNull(path);
        long[][] ranges = {
            {0,10,4298,19994164}, {255,258,1230,5998330}, {0,35000,15419034,70008050623L},
            {34999,35002,1334,5998186}, {35000,70000,15417672,70012052563L},
            {131838,131848,4390,19994038}, {228686,263686,15495656,69989946992L},
            {263676,263686,4249,18994228}, {0,263686,116179273,527320153700L}
        };
        try (SpectrogramReader r = new SpectrogramReader(new File(path), 7)) {
            // The original instrument may have resumed the file. The reference
            // intervals are fixed, including the entire original 263686-row prefix.
            assertTrue("Reference file has been truncated", r.rows >= 263686);
            for (long[] range : ranges) {
                SpectrogramRangeExporter.Sum sum = new SpectrogramRangeExporter.Sum();
                SpectrogramRangeExporter.sumAswf(r, range[0], range[1], sum, token, () -> {});
                assertEquals(range[2], Arrays.stream(sum.counts).sum());
                assertEquals(range[3], sum.micros);
                assertEquals(8192, sum.counts.length);
                assertEquals(5, sum.calibration.length);
            }
        }
    }
}
