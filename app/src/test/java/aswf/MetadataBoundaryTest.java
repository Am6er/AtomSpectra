package aswf;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;

import static org.junit.Assert.*;

/** Validate metadata before a file is created, including opaque original values. */
public class MetadataBoundaryTest {
    private static void validate(int version, String json, int mask, int base) throws Exception {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        if (version == 7) {
            Codec.Header h = new Codec.Header();
            h.minor = 4;
            h.mask = mask;
            h.baseKind = base;
            Codec.loadMetadata(h, 16, bytes);
            return;
        }
        Class<?> header = Class.forName("aswf8.Codec$Header");
        java.lang.reflect.Constructor<?> ctor = header.getDeclaredConstructor();
        ctor.setAccessible(true);
        Object h = ctor.newInstance();
        for (String field : new String[]{"minor", "mask", "baseKind"}) {
            java.lang.reflect.Field f = header.getDeclaredField(field);
            f.setAccessible(true);
            f.setInt(h, field.equals("minor") ? 4 : field.equals("mask") ? mask : base);
        }
        Method m = Class.forName("aswf8.Codec").getDeclaredMethod("loadMetadata", header, int.class, byte[].class);
        m.setAccessible(true);
        try {
            m.invoke(null, h, 16, bytes);
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof Exception) throw (Exception) e.getCause();
            throw e;
        }
    }

    private static String nativeMeta(String extra) {
        return "{\"kind\":\"export\",\"source\":\"native\"" + extra + "}";
    }

    @Test public void metadataRejectsInvalidTypesRangesAndDeclarations() throws Exception {
        String[] invalid = {
            ",\"title\":5", ",\"model\":null", ",\"serial\":false", ",\"original\":[]",
            ",\"base_us\":\"01\"", ",\"base_us\":\"18446744073709551616\"",
            ",\"start\":\"-9223372036854775808\"", ",\"start\":\"01\"", ",\"start\":\"bad\"",
            ",\"fields\":{\"16383\":\"x\"}", ",\"fields\":{\"32768\":\"x\"}",
            ",\"fields\":{\"016384\":\"x\"}", ",\"fields\":{\"16384\":\"\"}",
            ",\"fields\":{\"16384\":\"x\",\"16385\":\"x\"}",
            ",\"fields\":{\"16384\":1}", ",\"recovered\":true",
            ",\"recovery_reason\":\"why\"", ",\"recovered\":false,\"recovery_reason\":\"why\"",
            ",\"recovered\":true,\"recovery_reason\":\"\"",
            ",\"aswt_hex\":\"abc\"", ",\"calibration\":[]", ",\"calibration\":[\"x\"]",
            ",\"calibration\":[1e9999]", ",\"grids\":{\"0\":{\"channels\":1}}",
            ",\"grids\":{\"255\":{\"channels\":1}}", ",\"grids\":{\"1\":{\"channels\":0}}",
            ",\"grids\":{\"1\":{\"channels\":65537}}",
            ",\"grids\":{\"01\":{\"channels\":16}}", ",\"grids\":{\"1\":{\"channels\":\"16\"}}",
            ",\"calibration\":" + java.util.Collections.nCopies(34, 1),
            ",\"recovered\":true,\"recovery_reason\":3"
        };
        for (int version : new int[]{7, 8}) {
            for (String extra : invalid) {
                try {
                    validate(version, nativeMeta(extra), 15, 0);
                    fail("accepted " + extra);
                } catch (IOException | org.json.JSONException expected) { }
            }
            assertThrows(IOException.class, () -> validate(version,
                    nativeMeta(",\"grids\":{\"1\":{\"channels\":2}}"), 0, 0));
            validate(version, nativeMeta(",\"base_us\":\"18446744073709551615\",\"start\":\"0\","
                    + "\"fields\":{\"16384\":\"sensor\"},\"calibration\":[0,1],"
                    + "\"grids\":{\"1\":{\"channels\":3,\"calibration\":[1,2]}}"), 15, 0);
        }
    }

    @Test public void aswf6TrailerChecksPlacementChecksumAndRecoveredMetadata() throws Exception {
        byte[] trailer = new byte[64];
        ByteBuffer b = ByteBuffer.wrap(trailer).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(0, 0x54575341).putInt(4, 0x00400001);
        CRC32 crc = new CRC32();
        crc.update(trailer, 0, 60);
        b.putInt(60, (int) crc.getValue());
        StringBuilder hex = new StringBuilder();
        for (byte value : trailer) hex.append(String.format(java.util.Locale.ROOT, "%02x", value & 255));
        String prefix = "{\"kind\":\"export\",\"source\":\"aswf6\"";
        for (int version : new int[]{7, 8}) {
            validate(version, prefix + ",\"aswt_hex\":\"" + hex + "\"}", 15, 0);
            validate(version, prefix + ",\"recovered\":true,\"recovery_reason\":\"tail\","
                    + "\"original\":{\"recovered_aswt_hex\":\"" + hex + "\"}}", 15, 0);
            String recovered = prefix + ",\"recovered\":true,\"recovery_reason\":\"tail\"";
            validate(version, recovered + "}", 15, 0);
            validate(version, recovered + ",\"original\":{}}", 15, 0);
            validate(version, "{\"kind\":\"stitched\",\"source\":\"aswf6\"}", 15, 0);
            validate(version, "{\"kind\":\"segment\",\"source\":\"aswf6\",\"aswt_hex\":\""
                    + hex + "\"}", 15, 1);
            assertThrows(IOException.class, () -> validate(version,
                    "{\"kind\":\"segment\",\"source\":\"native\",\"recovered\":true,\"recovery_reason\":\"tail\"}",
                    15, 1));
            for (String invalid : new String[]{"00" + hex.substring(2), hex.substring(0, 8) + "ff" + hex.substring(10)}) {
                assertEquals("invalid ASWT", assertThrows(IOException.class, () -> validate(version,
                        prefix + ",\"aswt_hex\":\"" + invalid + "\"}", 15, 0)).getMessage());
                assertThrows(IOException.class, () -> validate(version, recovered
                        + ",\"original\":{\"recovered_aswt_hex\":\"" + invalid + "\"}}", 15, 0));
            }
            assertThrows(IOException.class, () -> validate(version, prefix + "}", 15, 0));
            assertThrows(IOException.class, () -> validate(version, prefix + ",\"aswt_hex\":\""
                    + hex.substring(0, 126) + "ff\"}", 15, 0));
            assertThrows(IOException.class, () -> validate(version,
                    "{\"kind\":\"segment\",\"source\":\"aswf6\"}", 15, 0));
        }
    }

    @Test public void assigningRecordIdPreservesNestedKeysAndOriginalNumberTokens() throws Exception {
        String json = " { \"nested\":{\"record_id\":\"inner\"}, \"\\u0072ecord_id\": [1,2], \"n\":1e9999 } ";
        String result = Codec.assignRecordId(json);
        assertTrue(result.contains("\"record_id\":\"inner\""));
        assertTrue(result.contains("\"n\":1e9999"));
        assertTrue(result.matches("(?s).*\\\\u0072ecord_id\"\\s*:\\s*\"[0-9a-f]{32}\".*"));
        assertTrue(Codec.assignRecordId("{}").matches("\\{\"record_id\":\"[0-9a-f]{32}\"}"));
    }
    private static final class TrackedInput extends ByteArrayInputStream {
        boolean closed;
        TrackedInput(byte[] bytes) { super(bytes); }
        @Override public void close() throws IOException {
            closed = true;
            super.close();
        }
    }

    private static byte[] metadataExportBytes(int version) throws Exception {
        Path dir = Files.createTempDirectory("aswf-metadata-export-");
        Path file = dir.resolve("valid.aswf");
        try {
            String metadata = "{\"kind\":\"export\",\"source\":\"native\",\"calibration\":[0,1]}";
            if (version == 7) {
                try (AswfWriter.WriterSession writer = AswfWriter.openRawHeader(
                        file.toString(), metadata, 2, 1, 1, 0, null)) {
                    writer.write(new long[]{11, 12}, 1000);
                    writer.complete();
                }
            } else {
                try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.openRawHeader(
                        file.toString(), metadata, 2, 1, 1, 0, null)) {
                    writer.write(new long[]{11, 12}, 1000);
                    writer.complete();
                }
            }
            return Files.readAllBytes(file);
        } finally {
            Files.deleteIfExists(file);
            Files.deleteIfExists(dir);
        }
    }

    private static byte[] replaceMetadata(byte[] source, String expected, String replacement) {
        assertEquals("same-length metadata replacement", expected.length(), replacement.length());
        int size = ByteBuffer.wrap(source).order(ByteOrder.LITTLE_ENDIAN).getInt(8);
        String json = new String(source, 32, size, StandardCharsets.UTF_8);
        int at = json.indexOf(expected);
        assertTrue("metadata must contain " + expected, at >= 0);
        byte[] changed = source.clone();
        byte[] bytes = replacement.getBytes(StandardCharsets.UTF_8);
        assertEquals("ASCII replacement length", expected.length(), bytes.length);
        System.arraycopy(bytes, 0, changed, 32 + at, bytes.length);
        CRC32 headerCrc = new CRC32();
        headerCrc.update(changed, 0, 28);
        headerCrc.update(changed, 32, size);
        ByteBuffer header = ByteBuffer.wrap(changed).order(ByteOrder.LITTLE_ENDIAN);
        header.putInt(28, (int) headerCrc.getValue());
        int footer = changed.length - 40;
        assertEquals('E', changed[footer]);
        header.putInt(footer + 28, (int) headerCrc.getValue());
        CRC32 footerCrc = new CRC32();
        footerCrc.update(changed, footer, 36);
        header.putInt(footer + 36, (int) footerCrc.getValue());
        return changed;
    }

    private static AutoCloseable openAs(int version, String path) throws IOException {
        return version == 7 ? AswfReader.open(path) : aswf8.AswfReader.open(path);
    }

    private static void readMetadataAs(int version, InputStream input) throws IOException {
        if (version == 7) AswfReader.readMetadata(input);
        else aswf8.AswfReader.readMetadata(input);
    }

    @Test public void invalidMetadataTypeWithValidHeaderAndFooterFailsOpenAndReleasesFileInBothVersions() throws Exception {
        Path dir = Files.createTempDirectory("aswf-invalid-metadata-open-");
        Path validFile = dir.resolve("valid.aswf");
        Path[] badFiles = {dir.resolve("bad-aswf.aswf"), dir.resolve("bad-aswf8.aswf")};
        try {
            for (int version : new int[]{7, 8}) {
                byte[] valid = metadataExportBytes(version);
                byte[] damaged = replaceMetadata(valid, "\"calibration\":[0,1]", "\"calibration\":false");
                Files.write(validFile, valid);
                Path badFile = badFiles[version == 7 ? 0 : 1];
                Files.write(badFile, damaged);
                IOException failure = assertThrows("ASWF version " + version, IOException.class,
                        () -> openAs(version, badFile.toString()));
                assertEquals("invalid ASWF metadata", failure.getMessage());
                assertNotNull("metadata parser must be the rejection cause", failure.getCause());
                assertArrayEquals("failed open must leave damaged input unchanged", damaged,
                        Files.readAllBytes(badFile));
                // Windows refuses to delete a file while the failed reader still owns its handle.
                Files.delete(badFile);
                assertFalse(Files.exists(badFile));
                if (version == 7) {
                    try (AswfReader reader = AswfReader.open(validFile.toString())) {
                        assertEquals("native", reader.metadata().getString("source"));
                        assertEquals(1, reader.rowCount());
                        assertArrayEquals(new long[]{11, 12}, reader.readRow(0).counts);
                    }
                } else {
                    try (aswf8.AswfReader reader = aswf8.AswfReader.open(validFile.toString())) {
                        assertEquals("native", reader.metadata().getString("source"));
                        assertEquals(1, reader.rowCount());
                        assertArrayEquals(new long[]{11, 12}, reader.readRow(0).counts);
                    }
                }
            }
        } finally {
            for (Path file : badFiles) Files.deleteIfExists(file);
            Files.deleteIfExists(validFile);
            Files.deleteIfExists(dir);
        }
    }

    @Test public void malformedJsonMetadataWithValidHeaderAndFooterStopsPreviewAndOpenInBothVersions() throws Exception {
        Path dir = Files.createTempDirectory("aswf-invalid-json-open-");
        Path validFile = dir.resolve("valid.aswf");
        Path[] badFiles = {dir.resolve("bad-aswf.aswf"), dir.resolve("bad-aswf8.aswf")};
        try {
            for (int version : new int[]{7, 8}) {
                byte[] valid = metadataExportBytes(version);
                byte[] damaged = replaceMetadata(valid, "[0,1]", "[0,1}");
                int metadataSize = ByteBuffer.wrap(damaged).order(ByteOrder.LITTLE_ENDIAN).getInt(8);
                Files.write(validFile, valid);
                TrackedInput input = new TrackedInput(damaged);
                IOException preview = assertThrows("preview ASWF version " + version, IOException.class,
                        () -> readMetadataAs(version, input));
                assertEquals("invalid JSON: expected , or ]", preview.getMessage());
                assertNull("syntax rejection must not depend on a JSON library exception", preview.getCause());
                assertEquals("preview must stop at the end of metadata",
                        damaged.length - 32 - metadataSize, input.available());
                assertFalse("preview must not close the caller's stream", input.closed);

                Path badFile = badFiles[version == 7 ? 0 : 1];
                Files.write(badFile, damaged);
                IOException failure = assertThrows("open ASWF version " + version, IOException.class,
                        () -> openAs(version, badFile.toString()));
                assertEquals(preview.getMessage(), failure.getMessage());
                assertNull(failure.getCause());
                assertArrayEquals("failed open must leave damaged input unchanged", damaged,
                        Files.readAllBytes(badFile));
                Files.delete(badFile);
                assertFalse(Files.exists(badFile));
                try (AutoCloseable reader = (AutoCloseable) openAs(version, validFile.toString())) {
                    assertNotNull(reader);
                }
            }
        } finally {
            for (Path file : badFiles) Files.deleteIfExists(file);
            Files.deleteIfExists(validFile);
            Files.deleteIfExists(dir);
        }
    }
}
