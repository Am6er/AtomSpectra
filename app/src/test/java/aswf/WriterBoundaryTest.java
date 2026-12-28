package aswf;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.ReadableByteChannel;
import java.nio.channels.WritableByteChannel;
import java.nio.file.Files;
import java.util.Arrays;

import static org.junit.Assert.*;

/** Exercise writer failures without overwriting an existing recording. */
public class WriterBoundaryTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();
    private static final String META = "{\"kind\":\"export\",\"source\":\"native\"}";

    /** Limit transfers while retaining a real seekable file and its ownership rules. */
    private static class TestChannel extends FileChannel {
        private final FileChannel out;
        private int remaining;
        TestChannel(FileChannel out, int remaining) { this.out = out; this.remaining = remaining; }
        @Override public int write(ByteBuffer data) throws IOException {
            if (remaining < 0) return out.write(data);
            if (remaining == 0) {
                remaining = -1;
                throw new IOException("injected partial write");
            }
            int limit = data.limit();
            try {
                data.limit(data.position() + Math.min(remaining, data.remaining()));
                int written = out.write(data);
                remaining -= written;
                return written;
            } finally { data.limit(limit); }
        }
        @Override public long position() throws IOException { return out.position(); }
        @Override public FileChannel position(long p) throws IOException { out.position(p); return this; }
        @Override public FileChannel truncate(long n) throws IOException { out.truncate(n); return this; }
        @Override public void force(boolean metadata) throws IOException { out.force(metadata); }
        @Override protected void implCloseChannel() throws IOException { out.close(); }
        @Override public long size() throws IOException { return out.size(); }
        @Override public int read(ByteBuffer b) throws IOException { return out.read(b); }
        @Override public int read(ByteBuffer b, long p) { throw new AssertionError(); }
        @Override public int write(ByteBuffer b, long p) throws IOException { return out.write(b, p); }
        @Override public long read(ByteBuffer[] b, int i, int n) { throw new AssertionError(); }
        @Override public long write(ByteBuffer[] b, int i, int n) { throw new AssertionError(); }
        @Override public long transferTo(long p, long n, WritableByteChannel c) { throw new AssertionError(); }
        @Override public long transferFrom(ReadableByteChannel c, long p, long n) { throw new AssertionError(); }
        @Override public MappedByteBuffer map(MapMode m, long p, long n) { throw new AssertionError(); }
        @Override public FileLock lock(long p, long n, boolean shared) { throw new AssertionError(); }
        @Override public FileLock tryLock(long p, long n, boolean shared) { throw new AssertionError(); }
    }

    @Test public void changedStateSizeDuringOpenCannotCertifyAClosedSnapshot() throws Exception {
        for (int mask : new int[]{7, 15}) {
            File file = new File(tmp.getRoot(), "state-race-" + mask);
            String path = file.getPath();
            try (AswfWriter.WriterSession writer = AswfWriter.openRawHeader(path,
                    "{\"kind\":\"export\",\"source\":\"native\"}", 2, 4, mask, 0, null)) {
                writer.write(new long[]{11, 42}, 1000);
                writer.complete();
            }
            byte[] saved = Files.readAllBytes(file.toPath());
            ByteBuffer data = ByteBuffer.wrap(saved).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            int first = 32 + data.getInt(8);
            int newest = data.getLong(first + 8) > data.getLong(first + 56) ? first : first + 48;
            long state = data.getLong(newest + 24);
            assertEquals(saved.length, state + data.getInt((int) state + 4));
            for (boolean live : new boolean[]{true, false}) {
                // A provider serves a valid state and then changes its size on the final reread.
                boolean[] changed = {false};
                try (FileChannel input = new TestChannel(new RandomAccessFile(file, "r").getChannel(), -1) {
                    @Override public int read(ByteBuffer b) throws IOException {
                        boolean reread = position() == state + 4 && b.remaining() == 4;
                        int start = b.position();
                        int n = super.read(b);
                        if (reread && n == 4) {
                            b.put(start, (byte) (b.get(start) ^ 1));
                            changed[0] = true;
                        }
                        return n;
                    }
                }) {
                    if (live) {
                        try (Codec.Reader reader = new Codec.Reader(input, true)) {
                            assertFalse(reader.complete);
                            assertEquals(1, reader.rowCount);
                            assertEquals(saved.length - state, reader.incompleteTailBytes());
                            assertArrayEquals(new long[]{11, 42}, reader.readRow(0).counts);
                        }
                    } else {
                        assertEquals("live recording changed during open", assertThrows(IOException.class,
                                () -> new Codec.Reader(input, false)).getMessage());
                    }
                    assertTrue(changed[0]);
                    assertTrue(input.isOpen());
                }
            }
            assertArrayEquals(saved, Files.readAllBytes(file.toPath()));
            try (AswfReader reader = AswfReader.open(path)) {
                assertTrue(reader.isComplete());
                assertEquals(1, reader.readAll().size());
            }
        }
    }

    @Test public void shortReadsAndChangingSizeRespectAppendOnlyBoundariesAndChannelOwnership() throws Exception {
        File file = new File(tmp.getRoot(), "short-reads.aswf");
        try (AswfWriter.WriterSession writer = AswfWriter.createAppendOnly(file.getPath(), 3)) {
            writer.write(new long[]{1, 7, 42}, 12345);
            writer.complete();
        }
        byte[] original = Files.readAllBytes(file.toPath());
        long start;
        try (FileChannel input = new TestChannel(new RandomAccessFile(file, "r").getChannel(), -1) {
            boolean stalled;
            @Override public int read(ByteBuffer buffer) throws IOException {
                if (!stalled) { stalled = true; return 0; }
                int limit = buffer.limit();
                try {
                    buffer.limit(buffer.position() + Math.min(7, buffer.remaining()));
                    return super.read(buffer);
                } finally { buffer.limit(limit); }
            }
        }) {
            try (Codec.Reader reader = new Codec.Reader(input, true)) {
                assertTrue(reader.complete);
                assertEquals(1, reader.rowCount);
                assertArrayEquals(new long[]{1, 7, 42}, reader.readRow(0).counts);
                start = reader.h.startRows;
            }
            assertTrue(input.isOpen());
        }
        // The first size check saw both checkpoints. A provider can report a
        // different length by the time the reader opens the live row stream.
        for (long changed : new long[]{start - 1, 1L << 62}) {
            try (FileChannel input = new TestChannel(new RandomAccessFile(file, "r").getChannel(), -1) {
                int calls;
                @Override public long size() throws IOException {
                    return ++calls == 1 ? super.size() : changed;
                }
            }) {
                assertEquals("invalid append-only header", assertThrows(IOException.class,
                        () -> new Codec.Reader(input, true)).getMessage());
                assertTrue(input.isOpen());
            }
            assertArrayEquals(original, Files.readAllBytes(file.toPath()));
        }
    }

    @Test public void truncatedIndexBetweenOpenAndValidationNeverEmitsRowsOrClosesSharedChannel() throws Exception {
        File file = new File(tmp.getRoot(), "index.aswf");
        try (AswfWriter.WriterSession writer = AswfWriter.open(file.getPath(), 2)) {
            writer.write(new long[]{1, 7}, 12345);
            writer.complete();
        }
        try (FileChannel input = new RandomAccessFile(file, "rw").getChannel()) {
            try (Codec.Reader reader = new Codec.Reader(input, false)) {
                assertEquals(1, reader.rowCount);
                assertArrayEquals(new long[]{1, 7}, reader.readRow(0).counts);
                input.truncate(reader.h.indexStart + Long.BYTES - 1);
                IOException error = assertThrows(IOException.class,
                        () -> reader.readAll(row -> fail("truncated index must be rejected before the first row")));
                assertEquals("CRC range out of bounds", error.getMessage());
            }
            assertTrue(input.isOpen());
        }
    }

    @Test public void unsignedLiveBaselineSurvivesResumeAndAbsentDoubleBaselineStaysAbsent() throws Exception {
        org.json.JSONObject meta = new org.json.JSONObject(META);
        String path = new File(tmp.getRoot(), "live-baseline").getPath();
        long[] baseline = {0, 0xffffffffL};
        try (AswfWriter.WriterSession writer = AswfWriter.createLive(path, meta, 2, baseline)) {
            baseline[1] = 0;
            writer.write(new long[]{3, 5}, 1000);
            writer.complete();
        }
        try (AswfWriter.WriterSession writer = AswfWriter.resume(path)) {
            writer.syncCheckpoint();
            writer.write(new long[]{7, 11}, 2000);
            writer.complete();
        }
        try (AswfReader reader = AswfReader.open(path)) {
            assertEquals(1, reader.baselineType());
            assertArrayEquals(new double[]{0, 4294967295d}, reader.baseline(), 0);
            assertEquals(2, reader.readAll().size());
            assertArrayEquals(new long[]{7, 11}, reader.readRow(1).counts);
        }
        String other = new File(tmp.getRoot(), "absent-baseline").getPath();
        AswfWriter.writeWithDoubleBaseline(other, meta, 2, 1, null,
                java.util.Collections.singletonList(Spectrum.of(new long[]{1, 2}, 10, 0)));
        try (AswfReader reader = AswfReader.open(other)) {
            assertEquals(0, reader.baselineType());
            assertNull(reader.baseline());
            assertArrayEquals(new long[]{1, 2}, reader.readRow(0).counts);
        }
    }

    @Test public void exhaustedGenerationRefusesResumeImageAndFailsClosedOnCheckpoint() throws Exception {
        java.lang.reflect.Field generation = AswfWriter.WriterSession.class.getDeclaredField("generation");
        generation.setAccessible(true);
        File file = new File(tmp.getRoot(), "no-more-checkpoints");
        String path = file.getPath();
        try (AswfWriter.WriterSession writer = AswfWriter.createLive(path, 2)) {
            writer.write(new long[]{1, 2}, 10);
            writer.complete();
        }
        byte[] closed = Files.readAllBytes(file.toPath());
        try (AswfWriter.WriterSession resumed = AswfWriter.resume(path)) {
            generation.setLong(resumed, Long.MAX_VALUE);
            assertEquals("ASWF generation limit", assertThrows(IOException.class, resumed::liveImage).getMessage());
            assertThrows(IOException.class, () -> resumed.write(new long[]{3, 5}, 20));
        }
        assertArrayEquals(closed, Files.readAllBytes(file.toPath()));
        try (AswfWriter.WriterSession resumed = AswfWriter.resume(path)) {
            resumed.write(new long[]{3, 5}, 20);
            byte[] pending = Files.readAllBytes(file.toPath());
            generation.setLong(resumed, Long.MAX_VALUE);
            assertEquals("generation overflow", assertThrows(ArithmeticException.class, resumed::syncCheckpoint).getMessage());
            assertThrows(IOException.class, resumed::liveImage);
            assertThrows(IOException.class, resumed::complete);
            assertThrows(IOException.class, resumed::syncCheckpoint);
            assertEquals(1, resumed.confirmedRowCount());
            assertArrayEquals(pending, Files.readAllBytes(file.toPath()));
        }
        try (AswfWriter.WriterSession recovered = AswfWriter.recover(path)) {
            assertEquals(2, recovered.rowCount());
            recovered.complete();
        }
        try (AswfReader reader = AswfReader.open(path)) {
            assertArrayEquals(new long[]{3, 5}, reader.readRow(1).counts);
        }
    }

    @Test public void stalledRowWriteRollsBackAndShortSlotReadCannotProduceAMirror() throws Exception {
        java.lang.reflect.Field out = AswfWriter.WriterSession.class.getDeclaredField("out");
        out.setAccessible(true);
        File file = new File(tmp.getRoot(), "stalled-export");
        try (AswfWriter.WriterSession writer = AswfWriter.open(file.getPath(), 2)) {
            writer.write(new long[]{1, 2}, 10);
            byte[] first = Files.readAllBytes(file.toPath());
            FileChannel original = (FileChannel) out.get(writer);
            out.set(writer, new TestChannel(original, -1) {
                @Override public int write(ByteBuffer b) { return 0; }
            });
            assertEquals("file write made no progress", assertThrows(IOException.class,
                    () -> writer.write(new long[]{3, 5}, 20)).getMessage());
            assertArrayEquals(first, Files.readAllBytes(file.toPath()));
            assertEquals(1, writer.rowCount());
            out.set(writer, original);
            original.position(0);
            writer.write(new long[]{3, 5}, 20);
            writer.complete();
        }
        try (AswfReader reader = AswfReader.open(file.getPath())) {
            assertEquals(2, reader.readAll().size());
            assertArrayEquals(new long[]{3, 5}, reader.readRow(1).counts);
        }
        File live = new File(tmp.getRoot(), "mirror-short-slots");
        AswfWriter.WriterSession writer = AswfWriter.createLive(live.getPath(), 2);
        try {
            writer.write(new long[]{7, 11}, 30);
            writer.syncCheckpoint();
            byte[] prefix = Files.readAllBytes(live.toPath());
            FileChannel original = (FileChannel) out.get(writer);
            out.set(writer, new TestChannel(original, -1) {
                @Override public int read(ByteBuffer b, long p) { return -1; }
            });
            assertEquals("Short ASWF slots", assertThrows(IOException.class, writer::liveImage).getMessage());
            assertArrayEquals(prefix, Files.readAllBytes(live.toPath()));
            out.set(writer, original);
            writer.complete();
        } finally { writer.close(); }
        assertThrows(IOException.class, writer::liveImage);
        try (AswfReader reader = AswfReader.open(live.getPath())) {
            assertArrayEquals(new long[]{7, 11}, reader.readRow(0).counts);
        }
    }

    @Test public void interruptedHeaderCannotLeaveThePathLockedOrPublishAnArchive() throws Exception {
        for (boolean live : new boolean[]{false, true}) {
            File file = new File(tmp.getRoot(), "cancel-header-" + live);
            String path = file.getPath();
            java.util.concurrent.FutureTask<Void> task = new java.util.concurrent.FutureTask<>(() -> {
                Thread.currentThread().interrupt();
                try (AswfWriter.WriterSession ignored = live ? AswfWriter.createLive(path, 2)
                        : AswfWriter.open(path, 2)) {
                    fail("Interrupted writer created a header");
                } catch (java.nio.channels.ClosedByInterruptException expected) {
                    assertTrue(Thread.currentThread().isInterrupted());
                }
                return null;
            });
            new Thread(task, "cancel-aswf-header").start();
            task.get(10, java.util.concurrent.TimeUnit.SECONDS);
            assertTrue(file.isFile());
            assertEquals(0, file.length());
            assertThrows(IOException.class, () -> AswfReader.openLive(path));
            Files.delete(file.toPath());
            try (AswfWriter.WriterSession retry = AswfWriter.createLive(path, 2)) {
                retry.write(new long[]{1, 5}, 10000);
                retry.complete();
            }
            try (AswfReader reader = AswfReader.open(path)) {
                assertArrayEquals(new long[]{1, 5}, reader.readRow(0).counts);
            }
        }
    }

    @Test public void indexAllocationFailureAfterWritingCannotPublishAnIncompleteExport() throws Exception {
        File file = new File(tmp.getRoot(), "failed-index");
        byte[] interrupted;
        try (AswfWriter.WriterSession writer = AswfWriter.open(file.getPath(), 2)) {
            writer.write(new long[]{1, 2}, 100);
            long previousEnd = file.length();
            // The row bytes are already on disk when the offset list has to grow.
            java.lang.reflect.Field offsets = AswfWriter.WriterSession.class.getDeclaredField("offsets");
            offsets.setAccessible(true);
            OutOfMemoryError injected = new OutOfMemoryError("offset list allocation");
            java.util.List<?> first = (java.util.List<?>) offsets.get(writer);
            offsets.set(writer, new java.util.ArrayList<Long>(java.util.Collections.singletonList((Long) first.get(0))) {
                @Override public boolean add(Long offset) { throw injected; }
            });
            assertSame(injected, assertThrows(OutOfMemoryError.class, () -> writer.write(new long[]{3, 5}, 200)));
            assertEquals(1, writer.rowCount());
            interrupted = Files.readAllBytes(file.toPath());
            assertTrue(interrupted.length > previousEnd);
            assertThrows(IOException.class, () -> writer.write(new long[]{7, 11}, 300));
            assertThrows(IOException.class, writer::complete);
        }
        assertArrayEquals(interrupted, Files.readAllBytes(file.toPath()));
        assertThrows(IOException.class, () -> AswfReader.open(file.getPath()));
    }

    @Test public void exhaustedCheckpointOrFileAddressCannotAppendAnyBytes() throws Exception {
        for (String name : new String[]{"generation", "dataEnd"}) {
            File file = new File(tmp.getRoot(), "limit-" + name);
            try (AswfWriter.WriterSession writer = AswfWriter.createLive(file.getPath(), 2)) {
                writer.write(new long[]{1, 2}, 100);
                writer.syncCheckpoint();
                byte[] original = Files.readAllBytes(file.toPath());
                java.lang.reflect.Field limit = AswfWriter.WriterSession.class.getDeclaredField(name);
                limit.setAccessible(true);
                long before = limit.getLong(writer);
                limit.setLong(writer, name.equals("generation") ? Long.MAX_VALUE : (1L << 62) - 1);
                assertEquals("recording limit reached", assertThrows(IOException.class,
                        () -> writer.write(new long[]{3, 5}, 200)).getMessage());
                assertEquals(1, writer.rowCount());
                assertArrayEquals(original, Files.readAllBytes(file.toPath()));
                limit.setLong(writer, before);
                writer.write(new long[]{3, 5}, 200);
                writer.complete();
            }
            try (AswfReader reader = AswfReader.open(file.getPath())) {
                assertEquals(2, reader.readAll().size());
                assertArrayEquals(new long[]{3, 5}, reader.readRow(1).counts);
            }
        }
    }

    @Test public void partialRowOrFooterIsRolledBackBeforeRetryOrRecovery() throws Exception {
        java.lang.reflect.Field field = AswfWriter.WriterSession.class.getDeclaredField("out");
        field.setAccessible(true);
        for (String phase : new String[]{"export-row", "index", "footer", "live-row"}) {
            boolean live = phase.equals("live-row"), row = phase.endsWith("-row");
            File file = new File(tmp.getRoot(), phase);
            try (AswfWriter.WriterSession writer = live ? AswfWriter.createLive(file.getPath(), 2)
                    : AswfWriter.open(file.getPath(), 2)) {
                writer.write(new long[]{1, 2}, 100);
                if (live) writer.syncCheckpoint();
                byte[] original = Files.readAllBytes(file.toPath());
                FileChannel channel = (FileChannel) field.get(writer);
                field.set(writer, new TestChannel(channel, phase.equals("footer") ? 11 : 3));
                IOException failure = assertThrows(IOException.class, () -> {
                    if (row) writer.write(new long[]{3, 5}, 200);
                    else writer.complete();
                });
                assertEquals("injected partial write", failure.getMessage());
                assertEquals(0, failure.getSuppressed().length);
                assertEquals(1, writer.rowCount());
                assertEquals(original.length, channel.position());
                assertArrayEquals(original, Files.readAllBytes(file.toPath()));
                if (live) {
                    assertThrows(IOException.class, writer::complete);
                    assertThrows(IOException.class, writer::syncCheckpoint);
                    assertThrows(IOException.class, () -> writer.write(new long[]{3, 5}, 200));
                } else {
                    if (row) writer.write(new long[]{3, 5}, 200);
                    writer.complete();
                }
            }
            if (live) {
                try (AswfWriter.WriterSession recovered = AswfWriter.recover(file.getPath())) {
                    recovered.write(new long[]{3, 5}, 200);
                    recovered.complete();
                }
            }
            try (AswfReader reader = AswfReader.open(file.getPath())) {
                assertTrue(reader.isComplete());
                assertEquals(row ? 2 : 1, reader.rowCount());
                assertArrayEquals(new long[]{1, 2}, reader.readRow(0).counts);
                if (row) assertArrayEquals(new long[]{3, 5}, reader.readRow(1).counts);
            }
        }
    }

    /** Hold the SDK lock in another JVM. An overlapping lock in this JVM throws instead. */
    public static final class LockOwner {
        public static void main(String[] args) throws IOException {
            try (RandomAccessFile file = new RandomAccessFile(args[0], "rw");
                 FileLock lock = file.getChannel().lock(1L << 62, 1, false)) {
                Files.createFile(new File(args[1]).toPath());
                System.in.read();
            }
        }
    }

    @Test public void otherProcessOwnsWriterLockUntilItReleasesTheFile() throws Exception {
        File file = new File(tmp.getRoot(), "locked.aswf");
        try (AswfWriter.WriterSession writer = AswfWriter.createLive(file.getPath(), 2)) {
            writer.write(new long[]{1, 2}, 10000);
            writer.complete();
        }
        byte[] before = Files.readAllBytes(file.toPath());
        File ready = new File(tmp.getRoot(), "ready");
        File launcher = new File(System.getProperty("java.home"),
                File.separatorChar == '\\' ? "bin/java.exe" : "bin/java");
        File classes = new File(LockOwner.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        Process owner = new ProcessBuilder(launcher.getPath(), "-cp", classes.getPath(),
                LockOwner.class.getName(), file.getPath(), ready.getPath())
                .redirectErrorStream(true).redirectOutput(new File(tmp.getRoot(), "lock.log")).start();
        try {
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(15);
            while (!ready.isFile() && owner.isAlive() && System.nanoTime() < deadline) Thread.sleep(20);
            assertTrue("writer did not acquire the file", ready.isFile());
            assertEquals("live writer lock is held", assertThrows(IOException.class,
                    () -> LiveFiles.open(file, false)).getMessage());
            assertArrayEquals(before, Files.readAllBytes(file.toPath()));
        } finally {
            owner.getOutputStream().close();
            if (!owner.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)) {
                owner.destroyForcibly();
                assertTrue(owner.waitFor(5, java.util.concurrent.TimeUnit.SECONDS));
            }
        }
        assertEquals(0, owner.exitValue());
        try (AswfWriter.WriterSession writer = AswfWriter.resume(file.getPath())) {
            writer.write(new long[]{3, 4}, 20000);
            writer.complete();
        }
        try (AswfReader reader = AswfReader.open(file.getPath())) {
            assertEquals(2, reader.rowCount());
            assertArrayEquals(new long[]{1, 2}, reader.readRow(0).counts);
            assertArrayEquals(new long[]{3, 4}, reader.readRow(1).counts);
        }
    }

    @Test public void failedLockAcquisitionAllowsReopenAfterOwnerReleases() throws Exception {
        File file = tmp.newFile();
        try (RandomAccessFile owner = new RandomAccessFile(file, "rw");
             FileLock lock = owner.getChannel().lock(1L << 62, 1, false)) {
            assertThrows(java.nio.channels.OverlappingFileLockException.class, () -> LiveFiles.open(file, false));
            assertTrue(lock.isValid());
        }
        try (LiveFiles writer = LiveFiles.open(file, false)) {
            assertTrue(writer.channel.isOpen());
        }
        assertTrue(file.delete());
    }

    @Test public void disjointIntervalsAtCapacityCanBeJoinedBeforeRetryingARejectedIdentity() throws Exception {
        File file = new File(tmp.getRoot(), "intervals.aswf");
        long[] counts = {2, 7};
        try (AswfWriter.WriterSession writer = AswfWriter.openRawHeader(
                file.getPath(), META, 2, 2, 3, 0, null)) {
            for (int i = 0; i < 65536; i++) writer.write(Spectrum.of(counts, 100, i * 2L));
            Spectrum extra = Spectrum.of(new long[]{9, 1}, 100, 131072);
            long before = file.length();
            assertEquals("live sequence-interval limit exceeded",
                    assertThrows(IOException.class, () -> writer.write(extra)).getMessage());
            assertEquals(before, file.length());
            assertEquals(65536, writer.rowCount());
            // Filling the hole between 0 and 2 releases one interval.
            writer.write(Spectrum.of(new long[]{4, 5}, 100, 1));
            writer.write(extra);
            writer.complete();
        }
        try (AswfReader reader = AswfReader.open(file.getPath())) {
            assertEquals(65538, reader.rowCount());
            assertEquals(131070, reader.readRow(65535).sequence);
            assertArrayEquals(new long[]{4, 5}, reader.readRow(65536).counts);
            assertEquals(131072, reader.readRow(65537).sequence);
            assertArrayEquals(new long[]{9, 1}, reader.readRow(65537).counts);
        }
    }

    @Test public void rejectedProfileGridTelemetryAndDuplicateIdentityLeaveTheNextSlotFree() throws Exception {
        File file = new File(tmp.getRoot(), "basic.aswf");
        long[] counts = {2, 7};
        try (AswfWriter.WriterSession writer = AswfWriter.openRawHeader(
                file.getPath(), META, 2, 0, 0, 0, null)) {
            assertThrows(IllegalArgumentException.class, () -> writer.write(
                    Spectrum.of(10, 10, 1, 0, 1, counts, null, null)));
            assertThrows(IOException.class, () -> writer.write(
                    Spectrum.of(10, 10, 1, 0, 0, counts, null, java.util.Collections.singletonMap(0x8008, new byte[2]))));
            Spectrum first = Spectrum.of(counts, 10, 0);
            writer.write(first);
            assertEquals("duplicate session/sequence",
                    assertThrows(IllegalArgumentException.class, () -> writer.write(first)).getMessage());
            assertEquals(1, writer.rowCount());
            writer.write(Spectrum.of(new long[]{4, 5}, 10, 1));
            writer.complete();
        }
        try (AswfReader reader = AswfReader.open(file.getPath())) {
            assertEquals(2, reader.rowCount());
            assertArrayEquals(counts, reader.readRow(0).counts);
            assertArrayEquals(new long[]{4, 5}, reader.readRow(1).counts);
        }
    }

    @Test public void segmentRejectsSessionChangesAndShortFlagsAcrossUnsignedSequenceWrap() throws Exception {
        File file = new File(tmp.getRoot(), "wrap.aswf");
        long[] counts = {3, 4};
        try (AswfWriter.WriterSession writer = AswfWriter.createAppendOnly(file.getPath(), 2)) {
            writer.write(Spectrum.of(counts, 100, 0xffffffffL));
            assertEquals("segment identity must be contiguous", assertThrows(IllegalArgumentException.class,
                    () -> writer.write(Spectrum.of(10, 100, 2, 0, 0, counts, null, null))).getMessage());
            assertThrows(IOException.class, () -> writer.write(
                    Spectrum.of(10, 100, 1, 0, 0, counts, null, java.util.Collections.singletonMap(4, new byte[1]))));
            assertEquals(1, writer.rowCount());
            writer.write(Spectrum.of(new long[]{1, 2}, 100, 0));
            writer.complete();
        }
        try (AswfReader reader = AswfReader.open(file.getPath())) {
            assertEquals(2, reader.rowCount());
            assertEquals(0xffffffffL, reader.readRow(0).sequence);
            assertEquals(0, reader.readRow(1).sequence);
            assertEquals(1, reader.readRow(1).session);
            assertArrayEquals(new long[]{1, 2}, reader.readRow(1).counts);
        }
    }

    private static Spectrum sensors(long sequence, int first, int count) {
        StringBuilder json = new StringBuilder("{");
        for (int i = first; i < first + count; i++) {
            if (i != first) json.append(',');
            json.append("\"x").append(i).append("\":{\"value\":1,\"unit\":\"V\"}");
        }
        byte[] fields = json.append('}').toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
        return Spectrum.of(10, 10, 1, sequence, 0, new long[]{1, 2}, null,
                java.util.Collections.singletonMap(8, fields));
    }

    @Test public void liveSensorLimitRejectsOnlyNewNamesAndKeepsExistingUnitsUsable() throws Exception {
        File file = new File(tmp.getRoot(), "units.aswf");
        try (AswfWriter.WriterSession writer = AswfWriter.openRawHeader(
                file.getPath(), META, 2, 2, 3, 0, null)) {
            for (int i = 0; i < 65536; i += 1024) writer.write(sensors(i / 1024, i, 1024));
            long before = file.length();
            assertEquals("live sensor-name limit exceeded",
                    assertThrows(IOException.class, () -> writer.write(sensors(64, 65536, 1))).getMessage());
            assertEquals(before, file.length());
            assertEquals(64, writer.rowCount());
            writer.write(sensors(64, 65535, 1));
            writer.complete();
        }
        try (AswfReader reader = AswfReader.open(file.getPath())) {
            assertEquals(65, reader.rowCount());
            assertArrayEquals(sensors(64, 65535, 1).fields.get(8), reader.readRow(64).fields.get(8));
        }
    }

    @Test public void staleMirrorCannotRewindAnAlreadyCopiedCheckpoint() throws Exception {
        File file = new File(tmp.getRoot(), "newer.aswf"), dest = tmp.newFile();
        try (AswfWriter.WriterSession writer = AswfWriter.createLive(file.getPath(), 2);
             FileChannel target = new RandomAccessFile(dest, "rw").getChannel()) {
            AswfWriter.LiveImage older = writer.liveImage();
            writer.write(new long[]{1, 2}, 1000);
            writer.syncCheckpoint();
            AswfWriter.LiveImage newer = writer.liveImage();
            newer.copyTo(file, target, null, new byte[17]);
            byte[] good = Files.readAllBytes(dest.toPath());
            assertEquals("ASWF destination changed",
                    assertThrows(IOException.class, () -> older.copyTo(file, target, newer, new byte[7])).getMessage());
            assertArrayEquals(good, Files.readAllBytes(dest.toPath()));
            writer.write(new long[]{3, 4}, 2000);
            writer.complete();
            writer.liveImage().copyTo(file, target, newer, new byte[7]);
        }
        assertArrayEquals(Files.readAllBytes(file.toPath()), Files.readAllBytes(dest.toPath()));
        try (AswfReader reader = AswfReader.open(dest.getPath())) {
            assertEquals(2, reader.rowCount());
            assertArrayEquals(new long[]{1, 2}, reader.readRow(0).counts);
            assertArrayEquals(new long[]{3, 4}, reader.readRow(1).counts);
        }
    }

    @Test public void rejectedHeadersAndBaselinesNeverCreateOrReplaceFiles() throws Exception {
        File file = new File(tmp.getRoot(), "bad.aswf");
        String path = file.getPath();
        assertThrows(NullPointerException.class, () -> AswfWriter.createLive(path, null, 2, null));
        assertThrows(NullPointerException.class, () -> AswfWriter.createAppendOnly(path, null, 2, null));
        for (int[] profile : new int[][]{{65537, 4, 15, 0}, {8193, 0, 0, 0},
                {2, -1, 0, 0}, {2, 65536, 0, 0}, {2, 0, 1, 0},
                {2, 1, 1, -1}, {2, 1, 1, 3}, {2, 3, 31, 0}, {2, 3, 15, 0}, {2, 2, 7, 0}}) {
            assertThrows(Arrays.toString(profile), IllegalArgumentException.class, () ->
                    AswfWriter.openRawHeader(path, META, profile[0], profile[1], profile[2], profile[3], null));
            assertFalse(file.exists());
        }
        for (String invalid : new String[]{"{", new String(new char[1048577])})
            assertEquals("JSON size", assertThrows(IllegalArgumentException.class, () ->
                    AswfWriter.openRawHeader(path, invalid, 2, 1, 1, 0, null)).getMessage());
        assertThrows(IllegalArgumentException.class, () -> AswfWriter.openRawHeader(path, META, 0, 4, 15, 0, null));
        assertThrows(IllegalArgumentException.class, () -> AswfWriter.openRawHeader(path, META, 1, 0, 0, 0, null));
        assertThrows(IllegalArgumentException.class, () -> AswfWriter.openRawHeader(path, META, 2, 1, 15, 0, null));
        assertThrows(IllegalArgumentException.class, () -> AswfWriter.openRawHeader(path, META, 2, 4, 15, 1, null));
        for (double[] baseline : new double[][] {
                {1}, {-1, 0}, {Double.NaN, 0}, {Double.POSITIVE_INFINITY, 0}, {0.5, 0}, {0x1.0p32, 0}
        }) {
            assertThrows(IllegalArgumentException.class,
                    () -> AswfWriter.openRawHeader(path, META, 2, 4, 15, 1, baseline));
            assertFalse(file.exists());
        }
        try (AswfWriter.WriterSession writer = AswfWriter.createLive(path, 2)) {
            writer.write(new long[]{2, 1}, 1000);
            writer.complete();
        }
        byte[] before = Files.readAllBytes(file.toPath());
        assertThrows(IOException.class, () -> AswfWriter.createLive(path, 2));
        assertArrayEquals(before, Files.readAllBytes(file.toPath()));
    }

    @Test public void rejectedRowsLeaveSessionUsableAndSegmentIdentityContiguous() throws Exception {
        File file = new File(tmp.getRoot(), "segment.aswf");
        AswfWriter.WriterSession writer = AswfWriter.createAppendOnly(file.getPath(), 2);
        try {
            writer.write(Spectrum.of(new long[]{1, 2}, 100, 0));
            assertThrows(IllegalArgumentException.class, () -> writer.write((long[]) null, 100));
            assertThrows(IllegalArgumentException.class, () -> writer.write(Spectrum.writerSimple(null, 100, 1, 1)));
            for (int grid : new int[]{-1, 256})
                assertThrows(IllegalArgumentException.class, () -> writer.write(Spectrum.of(
                        20000, 100, 1, 1, grid, new long[]{3, 4}, null, java.util.Collections.emptyMap())));
            assertThrows(IllegalArgumentException.class, () -> writer.write(Spectrum.of(new long[]{3, 4}, 100, 2)));
            assertThrows(IllegalArgumentException.class, () -> writer.write(new long[]{3}, 100));
            assertThrows(IOException.class, () -> writer.write(new long[]{-1, 0}, 100));
            assertEquals(1, writer.rowCount());
            assertThrows(IllegalStateException.class, writer::syncCheckpoint);
            assertThrows(IOException.class, writer::liveImage);
            writer.write(new long[]{3, 4}, 200);
            writer.complete();
            writer.complete();
            assertThrows(IllegalStateException.class, () -> writer.write(new long[]{1, 1}, 100));
        } finally { writer.close(); }
        writer.close();
        assertThrows(IllegalStateException.class, writer::complete);
        assertThrows(IllegalStateException.class, writer::syncCheckpoint);
        assertThrows(IllegalStateException.class, () -> writer.write(new long[]{1, 1}, 100));
        try (AswfReader reader = AswfReader.open(file.getPath())) {
            assertEquals(2, reader.rowCount());
            assertArrayEquals(new long[]{1, 2}, reader.readRow(0).counts);
            assertArrayEquals(new long[]{3, 4}, reader.readRow(1).counts);
            assertEquals(1, reader.readRow(1).sequence);
        }
        try (AswfWriter.WriterSession resumed = AswfWriter.resume(file.getPath())) {
            resumed.write(new long[]{5, 6}, 300);
            resumed.complete();
        }
        try (AswfReader reader = AswfReader.open(file.getPath())) {
            assertEquals(3, reader.rowCount());
            assertArrayEquals(new long[]{5, 6}, reader.readRow(2).counts);
        }
    }

    @Test public void liveMirrorHandlesShortWritesAndRejectsStalledOrShrinkingStorage() throws Exception {
        File source = new File(tmp.getRoot(), "mirror.aswf");
        File target = tmp.newFile();
        AswfWriter.LiveImage first, last;
        try (AswfWriter.WriterSession writer = AswfWriter.createLive(source.getPath(), 3)) {
            writer.syncCheckpoint();
            writer.write(new long[]{1, 2, 3}, 500);
            first = writer.liveImage();
            writer.write(new long[]{4, 5, 6}, 750);
            writer.complete();
            assertThrows(IllegalStateException.class, writer::syncCheckpoint);
            last = writer.liveImage();
        }
        byte[] expected = Files.readAllBytes(source.toPath());
        byte[] buffer = new byte[31];
        try (FileChannel stalled = new TestChannel(new RandomAccessFile(target, "rw").getChannel(), -1) {
            @Override public int write(ByteBuffer bytes, long position) { return 0; }
        }) {
            assertEquals("file write made no progress", assertThrows(IOException.class,
                    () -> last.copyTo(source, stalled, null, buffer)).getMessage());
            assertEquals(0, stalled.size());
        }
        try (FileChannel shortWrites = new TestChannel(new RandomAccessFile(target, "rw").getChannel(), -1) {
            @Override public int write(ByteBuffer bytes, long position) throws IOException {
                int limit = bytes.limit();
                try {
                    bytes.limit(bytes.position() + Math.min(bytes.remaining(), 5));
                    return super.write(bytes, position);
                } finally { bytes.limit(limit); }
            }
        }) {
            first.copyTo(source, shortWrites, null, buffer);
            last.copyTo(source, shortWrites, first, buffer);
            assertArrayEquals(expected, Files.readAllBytes(target.toPath()));
            assertThrows(IOException.class, () -> first.copyTo(source, shortWrites, last, buffer));
            assertArrayEquals(expected, Files.readAllBytes(target.toPath()));
            shortWrites.truncate(0);
        }
        try (FileChannel shrinking = new TestChannel(new RandomAccessFile(target, "rw").getChannel(), -1) {
            @Override public void force(boolean metadata) throws IOException {
                super.force(metadata);
                truncate(Math.max(0, size() - 1));
            }
        }) {
            assertEquals("ASWF destination length mismatch", assertThrows(IOException.class,
                    () -> last.copyTo(source, shrinking, null, buffer)).getMessage());
            assertTrue(shrinking.size() < expected.length);
        }
        assertArrayEquals(expected, Files.readAllBytes(source.toPath()));
        try (AswfReader reader = AswfReader.open(source.getPath())) {
            assertEquals(2, reader.rowCount());
            assertArrayEquals(new long[]{4, 5, 6}, reader.readRow(1).counts);
        }
    }

    @Test public void capturedImagesRejectWrongDestinationAndRemainIndependentOfWriter() throws Exception {
        File file = new File(tmp.getRoot(), "live.aswf"), dest = tmp.newFile();
        try (AswfWriter.WriterSession writer = AswfWriter.createLive(file.getPath(), 2);
             FileChannel target = new RandomAccessFile(dest, "rw").getChannel()) {
            AswfWriter.LiveImage empty = writer.liveImage();
            assertThrows(IOException.class, () -> empty.copyTo(file, target, null, new byte[0]));
            empty.copyTo(file, target, null, new byte[13]);
            writer.write(new long[]{1, 2}, 1000);
            AswfWriter.LiveImage first = writer.liveImage();
            writer.syncCheckpoint();
            AswfWriter.LiveImage checkpoint = writer.liveImage();
            writer.write(new long[]{3, 4}, 2000);
            first.copyTo(file, target, empty, new byte[7]);
            checkpoint.copyTo(file, target, first, new byte[11]);
            target.truncate(0);
            assertThrows(IOException.class, () -> checkpoint.copyTo(file, target, first, new byte[7]));
            writer.complete();
        }
        try (AswfReader reader = AswfReader.open(file.getPath())) {
            assertEquals(2, reader.rowCount());
            assertArrayEquals(new long[]{3, 4}, reader.readRow(1).counts);
        }
    }

    @Test public void incompleteAppendOnlyTailRequiresExplicitRecoveryAndPreservesOriginalRows() throws Exception {
        File file = new File(tmp.getRoot(), "tail.aswf");
        try (AswfWriter.WriterSession writer = AswfWriter.createAppendOnly(file.getPath(), 2)) {
            writer.write(new long[]{1, 2}, 100);
            writer.write(new long[]{3, 4}, 200);
        }
        byte[] bytes = Files.readAllBytes(file.toPath());
        Files.write(file.toPath(), Arrays.copyOf(bytes, bytes.length - 2));
        assertThrows(IOException.class, () -> AswfWriter.resume(file.getPath()));
        try (AswfWriter.WriterSession writer = AswfWriter.recover(file.getPath())) {
            assertEquals(1, writer.rowCount());
            assertTrue(writer.incompleteTailBytes() > 0);
            writer.write(new long[]{7, 8}, 300);
            writer.complete();
        }
        try (AswfReader reader = AswfReader.open(file.getPath())) {
            assertEquals(2, reader.rowCount());
            assertArrayEquals(new long[]{1, 2}, reader.readRow(0).counts);
            assertArrayEquals(new long[]{7, 8}, reader.readRow(1).counts);
        }
    }

    @Test public void failedPublicationAfterResumeKeepsClosedBytesAndAllowsAnotherResume() throws Exception {
        java.lang.reflect.Field out = AswfWriter.WriterSession.class.getDeclaredField("out");
        out.setAccessible(true);
        for (int mask : new int[]{7, 15}) {
            for (String mode : new String[]{"force", "slot"}) {
                File file = new File(tmp.getRoot(), "resume-publish-" + mask + "-" + mode);
                String path = file.getPath();
                try {
                    try (AswfWriter.WriterSession writer = AswfWriter.openRawHeader(
                            path, META, 2, 4, mask, 0, null)) {
                        writer.write(new long[]{1, 2}, 100);
                        writer.complete();
                    }
                    byte[] closed = Files.readAllBytes(file.toPath());
                    AswfWriter.WriterSession resumed = AswfWriter.resume(path);
                    try {
                        assertEquals(1, resumed.rowCount());
                        assertEquals(1, resumed.confirmedRowCount());
                        FileChannel original = (FileChannel) out.get(resumed);
                        final IOException injected = new IOException("injected publication failure");
                        out.set(resumed, new TestChannel(original, -1) {
                            @Override public void force(boolean metadata) throws IOException {
                                if ("force".equals(mode)) throw injected;
                                super.force(metadata);
                            }
                            @Override public int write(ByteBuffer bytes, long position) {
                                if ("slot".equals(mode)) return 0;
                                throw new AssertionError("unexpected positional write");
                            }
                        });
                        IOException failed = assertThrows(IOException.class,
                                () -> resumed.write(new long[]{3, 4}, 200));
                        if ("force".equals(mode)) {
                            assertSame(injected, failed);
                        } else {
                            assertEquals("file write made no progress", failed.getMessage());
                        }
                        assertEquals(1, resumed.rowCount());
                        assertEquals(1, resumed.confirmedRowCount());
                        assertArrayEquals(closed, Files.readAllBytes(file.toPath()));
                        assertThrows(IOException.class, () -> resumed.write(new long[]{5, 6}, 300));
                        assertThrows(IOException.class, resumed::complete);
                        if (mask == 15) {
                            assertEquals("Cannot publish after an uncertain write",
                                    assertThrows(IOException.class, resumed::syncCheckpoint).getMessage());
                        } else {
                            assertThrows(IllegalStateException.class, resumed::syncCheckpoint);
                        }
                        assertArrayEquals(closed, Files.readAllBytes(file.toPath()));
                    } finally {
                        resumed.close();
                    }
                    assertArrayEquals(closed, Files.readAllBytes(file.toPath()));
                    try (AswfWriter.WriterSession retry = AswfWriter.resume(path)) {
                        assertEquals(1, retry.rowCount());
                        retry.write(new long[]{3, 4}, 200);
                        retry.complete();
                    }
                    try (AswfReader reader = AswfReader.open(path)) {
                        assertTrue(reader.isComplete());
                        assertEquals(mask, reader.mask());
                        assertEquals(2, reader.rowCount());
                        assertArrayEquals(new long[]{1, 2}, reader.readRow(0).counts);
                        assertArrayEquals(new long[]{3, 4}, reader.readRow(1).counts);
                        assertEquals(1, reader.readRow(1).sequence);
                    }
                } finally {
                    Files.deleteIfExists(file.toPath());
                }
            }
        }
    }

    @Test public void failedSyncCheckpointPreservesUnconfirmedRowsAndAllowsRecovery() throws Exception {
        java.lang.reflect.Field out = AswfWriter.WriterSession.class.getDeclaredField("out");
        out.setAccessible(true);
        for (String mode : new String[]{"force", "slot"}) {
            File file = new File(tmp.getRoot(), "sync-publish-" + mode);
            String path = file.getPath();
            try {
                try (AswfWriter.WriterSession writer = AswfWriter.createLive(path, 3)) {
                    writer.write(new long[]{5, 6, 7}, 100);
                    writer.write(new long[]{8, 9, 10}, 200);
                    byte[] pending = Files.readAllBytes(file.toPath());
                    assertEquals(0, writer.confirmedRowCount());
                    FileChannel original = (FileChannel) out.get(writer);
                    final IOException injected = new IOException("injected checkpoint failure");
                    out.set(writer, new TestChannel(original, -1) {
                        @Override public void force(boolean metadata) throws IOException {
                            if ("force".equals(mode)) throw injected;
                            super.force(metadata);
                        }
                        @Override public int write(ByteBuffer bytes, long position) {
                            if ("slot".equals(mode)) return 0;
                            throw new AssertionError("unexpected positional write");
                        }
                    });
                    IOException failed = assertThrows(IOException.class, writer::syncCheckpoint);
                    if ("force".equals(mode)) {
                        assertSame(injected, failed);
                    } else {
                        assertEquals("file write made no progress", failed.getMessage());
                    }
                    assertEquals(0, writer.confirmedRowCount());
                    assertEquals(2, writer.rowCount());
                    assertArrayEquals(pending, Files.readAllBytes(file.toPath()));
                    assertThrows(IOException.class, writer::syncCheckpoint);
                    assertThrows(IOException.class, () -> writer.write(new long[]{11, 12, 13}, 300));
                    assertThrows(IOException.class, writer::complete);
                    assertArrayEquals(pending, Files.readAllBytes(file.toPath()));
                }
                try (AswfReader live = AswfReader.openLive(path)) {
                    assertFalse(live.isComplete());
                    assertEquals(0, live.confirmedRowCount());
                    assertEquals(2, live.rowCount());
                    assertArrayEquals(new long[]{8, 9, 10}, live.readRow(1).counts);
                }
                try (AswfWriter.WriterSession recovered = AswfWriter.recover(path)) {
                    assertEquals(2, recovered.rowCount());
                    assertEquals(0, recovered.confirmedRowCount());
                    recovered.write(new long[]{11, 12, 13}, 300);
                    recovered.syncCheckpoint();
                    assertEquals(3, recovered.confirmedRowCount());
                    recovered.complete();
                }
                try (AswfReader reader = AswfReader.open(path)) {
                    assertTrue(reader.isComplete());
                    assertEquals(3, reader.rowCount());
                    assertArrayEquals(new long[]{5, 6, 7}, reader.readRow(0).counts);
                    assertArrayEquals(new long[]{8, 9, 10}, reader.readRow(1).counts);
                    assertArrayEquals(new long[]{11, 12, 13}, reader.readRow(2).counts);
                    assertEquals(2, reader.readRow(2).sequence);
                }
            } finally {
                Files.deleteIfExists(file.toPath());
            }
        }
    }

    @Test public void syncCheckpointRejectsExportAndMask7WritersWithoutChangingTheirBytes() throws Exception {
        for (boolean export : new boolean[]{true, false}) {
            File file = new File(tmp.getRoot(), "sync-profile-" + export);
            try {
                AswfWriter.WriterSession writer = export ? AswfWriter.open(file.getPath(), 2)
                        : AswfWriter.openRawHeader(file.getPath(), META, 2, 4, 7, 0, null);
                try {
                    writer.write(new long[]{2, 4}, 100);
                    byte[] before = Files.readAllBytes(file.toPath());
                    assertEquals("Expected an active mask-15 writer",
                            assertThrows(IllegalStateException.class, writer::syncCheckpoint).getMessage());
                    assertArrayEquals(before, Files.readAllBytes(file.toPath()));
                    writer.write(new long[]{6, 8}, 200);
                    writer.complete();
                } finally {
                    writer.close();
                }
                try (AswfReader reader = AswfReader.open(file.getPath())) {
                    assertEquals(2, reader.rowCount());
                    assertArrayEquals(new long[]{2, 4}, reader.readRow(0).counts);
                    assertArrayEquals(new long[]{6, 8}, reader.readRow(1).counts);
                }
            } finally {
                Files.deleteIfExists(file.toPath());
            }
        }
    }

    @Test public void partialCloseAfterCheckpointRequiresRecoveryAndMovedFileContinuesWithState() throws Exception {
        File source = new File(tmp.getRoot(), "partial-live.aswf");
        try (AswfWriter.WriterSession writer = AswfWriter.createLive(source.getPath(), 2)) {
            writer.write(new long[]{1, 2}, 100);
            writer.syncCheckpoint();
            byte[] checkpointed = Files.readAllBytes(source.toPath());
            assertEquals(1, writer.confirmedRowCount());
            writer.syncCheckpoint();
            assertArrayEquals(checkpointed, Files.readAllBytes(source.toPath()));
            assertEquals(1, writer.confirmedRowCount());
            writer.write(new long[]{3, 4}, 200);
            assertEquals(2, writer.rowCount());
            assertEquals(1, writer.confirmedRowCount());
        }
        byte[] partial = Files.readAllBytes(source.toPath());
        assertEquals("live recording is not complete", assertThrows(IOException.class,
                () -> AswfWriter.resume(source.getPath())).getMessage());
        assertArrayEquals(partial, Files.readAllBytes(source.toPath()));
        File moved = new File(tmp.getRoot(), "moved-partial-live.aswf");
        Files.move(source.toPath(), moved.toPath());
        assertFalse(source.exists());
        try (AswfWriter.WriterSession recovered = AswfWriter.recover(moved.getPath())) {
            assertEquals(2, recovered.rowCount());
            assertEquals(1, recovered.confirmedRowCount());
            assertEquals(0, recovered.incompleteTailBytes());
            assertFalse(recovered.ambiguousTail());
            assertEquals(1, recovered.lastSession());
            assertEquals(1, recovered.lastSequence());
            assertEquals(2, recovered.nextPhysicalIndex());
            recovered.write(new long[]{5, 6}, 300);
            recovered.syncCheckpoint();
            assertEquals(3, recovered.confirmedRowCount());
            recovered.complete();
        }
        try (AswfReader reader = AswfReader.open(moved.getPath())) {
            assertTrue(reader.isComplete());
            assertEquals(3, reader.rowCount());
            assertArrayEquals(new long[]{1, 2}, reader.readRow(0).counts);
            assertArrayEquals(new long[]{3, 4}, reader.readRow(1).counts);
            assertArrayEquals(new long[]{5, 6}, reader.readRow(2).counts);
            assertEquals(2, reader.readRow(2).sequence);
        }
    }

    @Test public void appendOnlyRecoveryTruncatesPartialRowAfterClosedCheckpointAndKeepsIdentity() throws Exception {
        File file = new File(tmp.getRoot(), "closed-append-tail.aswf");
        String path = file.getPath();
        try (AswfWriter.WriterSession writer = AswfWriter.createAppendOnly(path, 2)) {
            writer.write(new long[]{1, 2}, 100);
            writer.write(new long[]{3, 4}, 200);
            writer.complete();
        }
        byte[] closed = Files.readAllBytes(file.toPath());
        Files.write(file.toPath(), new byte[]{'R', 'O', 'W', (byte) ('0' + Codec.MAJOR)}, java.nio.file.StandardOpenOption.APPEND);
        byte[] damaged = Files.readAllBytes(file.toPath());
        assertEquals(closed.length + 4, damaged.length);
        assertEquals("recording is not closed", assertThrows(IOException.class,
                () -> AswfWriter.resume(path)).getMessage());
        assertArrayEquals(damaged, Files.readAllBytes(file.toPath()));
        try (AswfWriter.WriterSession recovered = AswfWriter.recover(path)) {
            assertEquals(2, recovered.rowCount());
            assertEquals(2, recovered.confirmedRowCount());
            assertEquals(4, recovered.incompleteTailBytes());
            assertFalse(recovered.ambiguousTail());
            recovered.complete();
        }
        assertArrayEquals(closed, Files.readAllBytes(file.toPath()));
        try (AswfWriter.WriterSession resumed = AswfWriter.resume(path)) {
            assertEquals(2, resumed.rowCount());
            resumed.write(new long[]{7, 8}, 300);
            resumed.complete();
        }
        try (AswfReader reader = AswfReader.open(path)) {
            assertTrue(reader.isComplete());
            assertEquals(3, reader.rowCount());
            assertArrayEquals(new long[]{1, 2}, reader.readRow(0).counts);
            assertArrayEquals(new long[]{3, 4}, reader.readRow(1).counts);
            assertArrayEquals(new long[]{7, 8}, reader.readRow(2).counts);
            assertEquals(1, reader.readRow(2).session);
            assertEquals(2, reader.readRow(2).sequence);
        }
    }

    @Test public void liveImagesRejectForeignPrefixesAndResumedClosedWriterExposesMatchingCheckpoints() throws Exception {
        File small = new File(tmp.getRoot(), "small-live.aswf");
        File large = new File(tmp.getRoot(), "large-live.aswf");
        File target = tmp.newFile();
        String largeMeta = "{\"kind\":\"export\",\"source\":\"native\",\"title\":\"another recording\"}";
        byte[] closedBytes;
        try (AswfWriter.WriterSession smallWriter = AswfWriter.createLive(small.getPath(), 2);
             AswfWriter.WriterSession largeWriter = AswfWriter.openRawHeader(
                     large.getPath(), largeMeta, 2, 4, 15, 0, null);
             FileChannel channel = new RandomAccessFile(target, "rw").getChannel()) {
            AswfWriter.LiveImage smallEmpty = smallWriter.liveImage();
            AswfWriter.LiveImage largeEmpty = largeWriter.liveImage();
            smallEmpty.copyTo(small, channel, null, new byte[13]);
            byte[] prefix = Files.readAllBytes(target.toPath());
            assertArrayEquals(Arrays.copyOf(Files.readAllBytes(small.toPath()), prefix.length), prefix);
            assertEquals("ASWF destination changed", assertThrows(IOException.class,
                    () -> largeEmpty.copyTo(large, channel, smallEmpty, new byte[11])).getMessage());
            assertArrayEquals(prefix, Files.readAllBytes(target.toPath()));
            smallWriter.write(new long[]{1, 2}, 100);
            smallWriter.syncCheckpoint();
            AswfWriter.LiveImage smallFirst = smallWriter.liveImage();
            smallFirst.copyTo(small, channel, smallEmpty, new byte[7]);
            smallWriter.write(new long[]{3, 4}, 200);
            smallWriter.complete();
            AswfWriter.LiveImage smallClosed = smallWriter.liveImage();
            smallClosed.copyTo(small, channel, smallFirst, new byte[5]);
            closedBytes = Files.readAllBytes(small.toPath());
            assertArrayEquals(closedBytes, Files.readAllBytes(target.toPath()));
            largeWriter.write(new long[]{9, 8}, 300);
            largeWriter.complete();
        }
        try (AswfReader reader = AswfReader.open(target.getPath())) {
            assertTrue(reader.isComplete());
            assertEquals(2, reader.rowCount());
            assertArrayEquals(new long[]{1, 2}, reader.readRow(0).counts);
            assertArrayEquals(new long[]{3, 4}, reader.readRow(1).counts);
            assertEquals(1, reader.readRow(1).sequence);
        }
        try (AswfReader reader = AswfReader.open(large.getPath())) {
            assertTrue(reader.isComplete());
            assertEquals(1, reader.rowCount());
            assertArrayEquals(new long[]{9, 8}, reader.readRow(0).counts);
        }
        File snapshot = tmp.newFile();
        File closedCopy = tmp.newFile();
        AswfWriter.LiveImage resumedClosed;
        try (AswfWriter.WriterSession resumed = AswfWriter.resume(small.getPath())) {
            assertEquals(2, resumed.rowCount());
            assertEquals(2, resumed.confirmedRowCount());
            AswfWriter.LiveImage resumedOpen = resumed.liveImage();
            try (FileChannel openTarget = new RandomAccessFile(snapshot, "rw").getChannel()) {
                resumedOpen.copyTo(small, openTarget, null, new byte[9]);
            }
            assertArrayEquals(closedBytes, Files.readAllBytes(small.toPath()));
            resumed.complete();
            resumedClosed = resumed.liveImage();
        }
        assertArrayEquals(closedBytes, Files.readAllBytes(small.toPath()));
        try (AswfReader reader = AswfReader.openLive(snapshot.getPath())) {
            assertFalse(reader.isComplete());
            assertEquals(2, reader.rowCount());
            assertEquals(3, reader.liveGeneration());
            assertArrayEquals(new long[]{3, 4}, reader.readRow(1).counts);
        }
        try (FileChannel closedTarget = new RandomAccessFile(closedCopy, "rw").getChannel()) {
            resumedClosed.copyTo(small, closedTarget, null, new byte[9]);
        }
        assertArrayEquals(closedBytes, Files.readAllBytes(closedCopy.toPath()));
    }
}
