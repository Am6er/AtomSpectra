package org.fe57.atomspectra;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.util.Arrays;

import static org.junit.Assert.*;

/** The two wire versions share a codec, but each generated version needs its own exercise. */
public class AswfCodecRegressionTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();
    private static final String META = "{\"kind\":\"export\",\"source\":\"native\",\"calibration\":[0,1]}";
    private static final int N = 19;

    private interface Writer extends AutoCloseable {
        void write(long[] counts, long micros) throws IOException;
        void writeIdentity(int index, int session, long sequence) throws IOException;
        void checkpoint() throws IOException;
        void complete() throws IOException;
        long count();
        @Override void close() throws IOException;
    }

    private static Writer wrap(aswf.AswfWriter.WriterSession w) {
        return new Writer() {
            public void writeIdentity(int index, int session, long sequence) throws IOException {
                w.write(aswf.Spectrum.of(Long.MIN_VALUE, duration(index), session, sequence, 0,
                        counts(index), null, null));
            }
            public void write(long[] c, long d) throws IOException { w.write(c, d); }
            public void checkpoint() throws IOException { w.syncCheckpoint(); }
            public void complete() throws IOException { w.complete(); }
            public long count() { return w.rowCount(); }
            public void close() throws IOException { w.close(); }
        };
    }

    private static Writer wrap(aswf8.AswfWriter.WriterSession w) {
        return new Writer() {
            public void writeIdentity(int index, int session, long sequence) throws IOException {
                w.write(aswf8.Spectrum.of(Long.MIN_VALUE, duration(index), session, sequence, 0,
                        counts(index), null, null));
            }
            public void write(long[] c, long d) throws IOException { w.write(c, d); }
            public void checkpoint() throws IOException { w.syncCheckpoint(); }
            public void complete() throws IOException { w.complete(); }
            public long count() { return w.rowCount(); }
            public void close() throws IOException { w.close(); }
        };
    }

    private Writer open(File file, int version, int mask, int base) throws IOException {
        double[] baseline = base == 0 ? null : new double[N];
        if (baseline != null) {
            baseline[0] = base == 1 ? 0xffffffffL : .125;
            baseline[N - 1] = 17;
        }
        return version == 7
                ? wrap(aswf.AswfWriter.openRawHeader(file.getPath(), META, N, 4, mask, base, baseline))
                : wrap(aswf8.AswfWriter.openRawHeader(file.getPath(), META, N, 4, mask, base, baseline));
    }

    private static Writer resume(File file, int version, boolean recovery) throws IOException {
        if (version == 7) return wrap(recovery ? aswf.AswfWriter.recover(file.getPath())
                : aswf.AswfWriter.resume(file.getPath()));
        return wrap(recovery ? aswf8.AswfWriter.recover(file.getPath()) : aswf8.AswfWriter.resume(file.getPath()));
    }

    private static long duration(int row) { return row % 13 == 0 ? 0 : 100003L + row * 123L; }

    private static long[] counts(int row) {
        long[] c = new long[N];
        for (int ch = 0; ch < N; ch++) {
            switch (row % 6) {
                case 0: c[ch] = 0; break;
                case 1: c[ch] = ch == N - 1 ? 0xffffffffL : 0; break;
                case 2: c[ch] = (ch * 17 + row) & 255; break;
                case 3: c[ch] = 65535 - ch; break;
                case 4: c[ch] = 0x10000L + ch; break;
                default: c[ch] = ch % 5 == 0 ? row + ch : 0;
            }
        }
        return c;
    }

    private static void verifyRow(long index, long micros, long[] values) {
        assertEquals(duration((int) index), micros);
        assertArrayEquals(counts((int) index), values);
    }

    private static void verify(File file, int version, int mask, int rows, boolean live) throws IOException {
        if (version == 7) {
            try (aswf.AswfReader r = live ? aswf.AswfReader.openLive(file.getPath()) : aswf.AswfReader.open(file.getPath())) {
                assertEquals(mask, r.mask());
                assertEquals(rows, r.rowCount());
                int[] next = {0};
                r.readAll(s -> { verifyRow(next[0]++, s.durationUs, s.counts); });
                assertEquals(rows, next[0]);
                checkSlices7(r, rows);
                assertThrows(IllegalArgumentException.class, () -> r.readSlice(-1, 0, s -> {}));
            }
        } else {
            try (aswf8.AswfReader r = live ? aswf8.AswfReader.openLive(file.getPath()) : aswf8.AswfReader.open(file.getPath())) {
                assertEquals(mask, r.mask());
                assertEquals(rows, r.rowCount());
                int[] next = {0};
                r.readAll(s -> { verifyRow(next[0]++, s.durationUs, s.counts); });
                assertEquals(rows, next[0]);
                checkSlices8(r, rows);
                assertThrows(IllegalArgumentException.class, () -> r.readSlice(-1, 0, s -> {}));
            }
        }
    }

    private static void checkSlices7(aswf.AswfReader r, int rows) throws IOException {
        for (int first : new int[]{0, 63, 254, 255, 256, 511, rows - 3}) {
            if (first >= rows) continue;
            int stop = Math.min(rows, first + 3);
            int[] n = {first};
            r.scan(first, stop, false, (s, indices, size) -> {
                verifyRow(n[0]++, s.durationUs, s.counts);
                verifyIndices(s.counts, indices, size);
            });
            assertEquals(stop, n[0]);
        }
    }

    private static void checkSlices8(aswf8.AswfReader r, int rows) throws IOException {
        for (int first : new int[]{0, 63, 254, 255, 256, 511, rows - 3}) {
            if (first >= rows) continue;
            int stop = Math.min(rows, first + 3);
            int[] n = {first};
            r.scan(first, stop, false, (s, indices, size) -> {
                verifyRow(n[0]++, s.durationUs, s.counts);
                verifyIndices(s.counts, indices, size);
            });
            assertEquals(stop, n[0]);
        }
    }

    private static void verifyIndices(long[] counts, int[] indices, int size) {
        if (indices == null) { assertEquals(counts.length, size); return; }
        int n = 0;
        for (int i = 0; i < counts.length; i++) if (counts[i] != 0) assertEquals(i, indices[n++]);
        assertEquals(n, size);
    }

    @Test public void masksBaselinesAndBlockSeeksRoundTrip() throws Exception {
        for (int version : new int[]{7, 8}) for (int mask : new int[]{0, 1, 3, 7, 15, 31}) {
            int base = mask == 0 ? 0 : mask == 1 || mask == 7 ? 1 : 2;
            File file = new File(tmp.getRoot(), "v" + version + "-m" + mask + ".aswf");
            try (Writer w = open(file, version, mask, base)) {
                for (int i = 0; i < 520; i++) {
                    w.write(counts(i), duration(i));
                    if (mask == 15 && (i == 0 || i == 260)) w.checkpoint();
                }
                assertEquals(520, w.count());
                w.complete();
                w.complete();
                assertThrows(IllegalStateException.class, () -> w.write(counts(0), 1));
            }
            verify(file, version, mask, 520, false);
            byte[] bytes = Files.readAllBytes(file.toPath());
            if (version == 7) {
                assertEquals("native", aswf.AswfReader.readMetadata(new ByteArrayInputStream(bytes)).getString("source"));
                try (aswf.AswfReader r = aswf.AswfReader.open(file.getPath())) {
                    assertEquals(base, r.baselineType());
                    if (base != 0) assertEquals(base == 1 ? 0xffffffffL : .125, r.baseline()[0], 0);
                }
            } else {
                assertEquals("native", aswf8.AswfReader.readMetadata(new ByteArrayInputStream(bytes)).getString("source"));
                try (aswf8.AswfReader r = aswf8.AswfReader.open(file.getPath())) {
                    assertEquals(base, r.baselineType());
                    if (base != 0) assertEquals(base == 1 ? 0xffffffffL : .125, r.baseline()[0], 0);
                }
            }
        }
    }

    @Test public void resumeRebuildsTheIdentityIndexAcrossMultipleCompactBlocks() throws Exception {
        for (int version : new int[]{7, 8}) for (int mask : new int[]{3, 7, 15, 31}) {
            File file = new File(tmp.getRoot(), "blocks-" + version + "-" + mask + ".aswf");
            try (Writer w = open(file, version, mask, 0)) {
                // A stable prefix of closed sessions makes the writer store compact block states.
                for (int i = 0; i < 1031; ++i)
                    w.writeIdentity(i, Math.min(20, i + 1), Math.max(0, i - 19));
                w.complete();
            }
            byte[] before = Files.readAllBytes(file.toPath());
            if (mask >= 15) assertTrue("No compact state in mask " + mask,
                    new String(before, java.nio.charset.StandardCharsets.ISO_8859_1).contains("DIF" + version));
            try (Writer w = resume(file, version, false)) {
                assertEquals(1031L, w.count());
                assertThrows(IllegalArgumentException.class, () -> w.writeIdentity(1031, 1, 0));
                assertThrows(IllegalArgumentException.class, () -> w.writeIdentity(1031, 20, 511));
                assertThrows(IllegalArgumentException.class, () -> w.writeIdentity(1031, 20, 1011));
                w.complete();
            }
            assertArrayEquals(before, Files.readAllBytes(file.toPath()));
            try (Writer w = resume(file, version, false)) {
                w.writeIdentity(1031, 20, 1012);
                w.complete();
            }
            verify(file, version, mask, 1032, false);
        }
    }

    @Test public void verifiedScansRequireTheWholeFileAndPropagateConsumerFailures() throws Exception {
        for (int version : new int[]{7, 8}) {
            File file = new File(tmp.getRoot(), "scan-" + version + ".aswf");
            try (Writer w = open(file, version, 15, 0)) {
                for (int i = 0; i < 513; ++i) w.write(counts(i), duration(i));
                w.complete();
            }
            IOException stop = new IOException("cancelled by reader");
            if (version == 7) {
                try (aswf.AswfReader r = aswf.AswfReader.open(file.getPath())) {
                    assertThrows(IllegalArgumentException.class, () -> r.readRow(-1));
                    assertThrows(IllegalArgumentException.class, () -> r.readRow(513));
                    assertThrows(IllegalArgumentException.class, () -> r.scan(1, 513, true, (s, a, n) -> fail()));
                    assertThrows(IllegalArgumentException.class, () -> r.scan(0, 512, true, (s, a, n) -> fail()));
                    assertSame(stop, assertThrows(IOException.class, () -> r.scan(0, 513, true,
                            (s, a, n) -> { if (s.index == 256) throw stop; })));
                    assertTrue(r.readSlice(513, 513).isEmpty());
                    assertArrayEquals(counts(512), r.readSlice(511, 513).get(1).counts);
                    assertEquals(513, r.readAll().size());
                }
            } else {
                try (aswf8.AswfReader r = aswf8.AswfReader.open(file.getPath())) {
                    assertThrows(IllegalArgumentException.class, () -> r.readRow(-1));
                    assertThrows(IllegalArgumentException.class, () -> r.readRow(513));
                    assertThrows(IllegalArgumentException.class, () -> r.scan(1, 513, true, (s, a, n) -> fail()));
                    assertThrows(IllegalArgumentException.class, () -> r.scan(0, 512, true, (s, a, n) -> fail()));
                    assertSame(stop, assertThrows(IOException.class, () -> r.scan(0, 513, true,
                            (s, a, n) -> { if (s.index == 256) throw stop; })));
                    assertTrue(r.readSlice(513, 513).isEmpty());
                    assertArrayEquals(counts(512), r.readSlice(511, 513).get(1).counts);
                    assertEquals(513, r.readAll().size());
                }
            }
        }
    }

    @Test public void resumeAndExplicitRecoveryPreserveTheVerifiedPrefix() throws Exception {
        for (int version : new int[]{7, 8}) {
            File file = new File(tmp.getRoot(), "resume-" + version + ".aswf");
            try (Writer w = open(file, version, 15, 0)) {
                for (int i = 0; i < 258; i++) w.write(counts(i), duration(i));
                w.checkpoint();
                w.complete();
            }
            try (Writer w = resume(file, version, false)) {
                assertEquals(258, w.count());
                for (int i = 258; i < 260; i++) w.write(counts(i), duration(i));
                // Simulate process exit before publishing the last rows.
            }
            verify(file, version, 15, 260, true);
            byte[] image = Files.readAllBytes(file.toPath());
            Files.write(file.toPath(), Arrays.copyOf(image, image.length - 1));
            assertThrows(IOException.class, () -> resume(file, version, false));
            try (Writer w = resume(file, version, true)) {
                assertEquals(259, w.count());
                w.write(counts(259), duration(259));
                w.complete();
            }
            verify(file, version, 15, 260, false);
        }
    }

    @Test public void headerAndRowCorruptionAreRejectedWithoutRepairingTheFile() throws Exception {
        for (int version : new int[]{7, 8}) {
            File file = new File(tmp.getRoot(), "damage-" + version + ".aswf");
            try (Writer w = open(file, version, 15, 1)) {
                for (int i = 0; i < 3; i++) w.write(counts(i), duration(i));
            }
            byte[] original = Files.readAllBytes(file.toPath());
            byte[] bad = original.clone();
            bad[28] ^= 1; // Header checksum.
            Files.write(file.toPath(), bad);
            assertThrows(IOException.class, () -> verify(file, version, 15, 3, true));
            bad = original.clone();
            int row = new String(bad, java.nio.charset.StandardCharsets.ISO_8859_1).indexOf("ROW" + version);
            assertTrue(row > 0);
            int rowSize = ByteBuffer.wrap(bad).order(ByteOrder.LITTLE_ENDIAN).getInt(row + 4);
            bad[row + rowSize - 1] ^= 1; // A complete first row with a bad CRC.
            Files.write(file.toPath(), bad);
            assertThrows(IOException.class, () -> verify(file, version, 15, 3, true));
            assertThrows(IOException.class, () -> resume(file, version, true));
            assertArrayEquals(bad, Files.readAllBytes(file.toPath()));
        }
    }
}
