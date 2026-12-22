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
}
