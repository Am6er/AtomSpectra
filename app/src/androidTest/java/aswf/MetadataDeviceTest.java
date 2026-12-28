package aswf;

import androidx.test.platform.app.InstrumentationRegistry;
import org.json.JSONObject;
import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.*;

/** Android's org.json treats large exponents differently from the desktop library. */
public class MetadataDeviceTest {
    private static final String HEADER = "{\"kind\":\"export\",\"source\":\"native\",";
    private final File root = InstrumentationRegistry.getInstrumentation().getTargetContext().getCacheDir();

    @Test public void oversizedOpaqueNumbersKeepOriginalBytesAndDoNotPoisonMetadata() throws Exception {
        for (String extra : new String[]{"\"extra\":1e9999", "\"extra\":[-9e999,12.5,0]"}) {
            String json = HEADER + extra + ",\"label\":\"1e9999 \\\"-3e400\\\"\",\"calibration\":[-1,2]}";
            File file = new File(root, "opaque-" + System.nanoTime() + ".aswf");
            try {
                try (AswfWriter.WriterSession writer = AswfWriter.openRawHeader(
                        file.getPath(), json, 2, 4, 1, 0, null)) {
                    writer.write(new long[]{9, 6}, 20);
                    writer.complete();
                }
                try (RandomAccessFile bytes = new RandomAccessFile(file, "r")) {
                    bytes.seek(32);
                    byte[] expected = json.getBytes(StandardCharsets.UTF_8);
                    byte[] actual = new byte[expected.length];
                    bytes.readFully(actual);
                    assertArrayEquals(expected, actual);
                }
                try (AswfReader reader = AswfReader.open(file.getPath())) {
                    JSONObject metadata = reader.metadata();
                    assertEquals("1e9999 \"-3e400\"", metadata.getString("label"));
                    if (extra.contains("[")) {
                        assertTrue(metadata.getJSONArray("extra").isNull(0));
                        assertEquals(12.5, metadata.getJSONArray("extra").getDouble(1), 0);
                        assertEquals(0, metadata.getJSONArray("extra").getInt(2));
                    } else assertSame(JSONObject.NULL, metadata.get("extra"));
                    assertArrayEquals(new double[]{-1, 2}, reader.readRow(0).calibration, 0);
                    assertArrayEquals(new long[]{9, 6}, reader.readRow(0).counts);
                }
            } finally {
                if (file.exists()) assertTrue(file.delete());
            }
        }
    }

    @Test public void invalidTypedFieldsAreRejectedBeforeCreatingTheTarget() throws Exception {
        File file = new File(root, "typed-" + System.nanoTime() + ".aswf");
        for (String field : new String[]{"\"calibration\":[0,-1e9999]", "\"calibration\":false",
                "\"calibration\":null", "\"calibration\":[0,\"1e9999\"]"}) {
            try (AswfWriter.WriterSession unexpected = AswfWriter.openRawHeader(
                    file.getPath(), HEADER + field + "}", 2, 4, 1, 0, null)) {
                fail(field);
            } catch (IOException expected) {
                assertFalse(file.exists());
            } finally {
                if (file.exists()) assertTrue(file.delete());
            }
        }
    }
}
