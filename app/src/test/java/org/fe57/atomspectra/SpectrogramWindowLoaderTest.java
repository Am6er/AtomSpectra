package org.fe57.atomspectra;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

public class SpectrogramWindowLoaderTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    // Keep the production trim/reset policy, but isolate reads from unrelated
    // allocations and GC in the shared Gradle test worker.
    private static final long AVAILABLE = 192 * SpectrogramMemory.MIB;
    private static final long HEAP_LIMIT = 256 * SpectrogramMemory.MIB;
    private static final SpectrogramWindowLoader.CacheBudget BUDGET = new SpectrogramWindowLoader.CacheBudget() {
        @Override public long bytes() { return SpectrogramMemory.cacheBytes(AVAILABLE, HEAP_LIMIT); }
        @Override public boolean readAhead() { return SpectrogramMemory.profile(AVAILABLE, HEAP_LIMIT) == 0; }
    };

    @Test public void cacheBudgetHonorsMemoryThresholdAndExplicitPressureIndependently() {
        long boundary = 32 * SpectrogramMemory.MIB;
        try {
            assertEquals(2, SpectrogramMemory.profile(boundary - 1, HEAP_LIMIT));
            assertEquals(0, SpectrogramMemory.cacheBytes(boundary - 1, HEAP_LIMIT));
            long smallHeap = 192 * SpectrogramMemory.MIB;
            assertEquals(1, SpectrogramMemory.profile(boundary, smallHeap - 1));
            assertEquals(2 * SpectrogramMemory.MIB, SpectrogramMemory.cacheBytes(boundary, smallHeap - 1));
            assertEquals(0, SpectrogramMemory.profile(boundary, smallHeap));
            assertEquals(boundary / 12, SpectrogramMemory.cacheBytes(boundary, HEAP_LIMIT));
            assertEquals(12 * SpectrogramMemory.MIB, BUDGET.bytes());
            assertTrue(BUDGET.readAhead());
            SpectrogramMemory.trim();
            assertEquals(0, BUDGET.bytes());
            assertFalse(BUDGET.readAhead());
            SpectrogramWindowLoader.CacheBudget defaults = SpectrogramMemory::cacheBytes;
            assertFalse(defaults.readAhead());
            assertEquals(0, defaults.bytes());
        } finally {
            SpectrogramMemory.reset();
        }
        assertTrue(BUDGET.readAhead());
        assertEquals(12 * SpectrogramMemory.MIB, BUDGET.bytes());
    }

    private static void write(File file, int counts) throws Exception {
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 2)) {
            for (int i = 0; i < 65; i++) writer.write(new long[]{counts, i}, 1_000_000);
            writer.complete();
        }
    }

    @Test public void inFlightReadCannotRepopulateClearedCacheAfterArchiveSwitch() throws Exception {
        replaceAtSamePath(true);
    }

    @Test public void reopenedPartDoesNotReuseBlocksWithIdenticalFileAttributes() throws Exception {
        replaceAtSamePath(false);
    }

    private void replaceAtSamePath(boolean clearDuringRead) throws Exception {
        File file = new File(tmp.getRoot(), "live.aswf");
        write(file, 17);
        FileTime timestamp = Files.getLastModifiedTime(file.toPath());
        long length = file.length();
        SpectrogramArchive.Part part = new SpectrogramArchive.Part(file, "A", 2, 65);
        // Exercise identity and invalidation even when a preceding test filled the JVM heap.
        // The trim/reset test below uses the real pressure-dependent budget.
        SpectrogramWindowLoader.CacheBudget budget = () -> 12 * SpectrogramMemory.MIB;
        SpectrogramWindowLoader loader = new SpectrogramWindowLoader(budget);
        try {
            // Reproduce a switch after the worker has decoded the first block but before
            // it publishes the block and fetches its neighbour. No timing assumptions.
            AtomSpectraSpectrogramData old = new AtomSpectraSpectrogramData() {
                @Override void addRow(SpectrogramReader.Row row, boolean indexed) {
                    super.addRow(row, indexed);
                    if (clearDuringRead && rowCount() == 64) loader.clear();
                }
            };
            old.addWindowSegment(null, 8, 0, "A");
            long generation;
            try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
                assertEquals(15, reader.mask);
                assertTrue("Test requires a cacheable block",
                        budget.bytes() >= 64 * (512L + 8L * reader.channels));
                generation = reader.generation;
                loader.read(part, reader, 0, 65, old, new CancellationToken());
            }
            assertEquals(65, old.rowCount());
            assertEquals(17, old.takeSnapshot().getSegments().get(0).getSpectrogram().get(63)[0], 0);

            Files.delete(file.toPath());
            write(file, 18);
            Files.setLastModifiedTime(file.toPath(), timestamp);
            assertEquals(length, file.length());
            assertEquals(timestamp, Files.getLastModifiedTime(file.toPath()));
            AtomSpectraSpectrogramData current = new AtomSpectraSpectrogramData();
            // Test the invalidation while retaining the same Part independently of
            // the identity change on a separate open without explicit cache release.
            SpectrogramArchive.Part next = clearDuringRead ? part : new SpectrogramArchive.Part(file, "B", 2, 65);
            current.addWindowSegment(null, 8, 63, next.detector);
            try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
                assertEquals(15, reader.mask);
                assertTrue("Test requires a cacheable block",
                        budget.bytes() >= 64 * (512L + 8L * reader.channels));
                assertEquals(generation, reader.generation);
                if (!clearDuringRead) {
                    // Same key must still hit the cached old rows despite the new bytes on disk.
                    AtomSpectraSpectrogramData hit = window(63, 2, part.detector);
                    loader.read(part, reader, 63, 65, hit, new CancellationToken());
                    assertEquals(2, hit.rowCount());
                    for (float[] row : hit.takeSnapshot().getSegments().get(0).getSpectrogram())
                        assertEquals("Expected a real cache hit", 17, row[0], 0);
                }
                loader.read(next, reader, 63, 65, current, new CancellationToken());
            }
            assertEquals(2, current.rowCount());
            for (float[] row : current.takeSnapshot().getSegments().get(0).getSpectrogram())
                assertEquals("Stale block from the closed archive", 18, row[0], 0);
        } finally {
            loader.close();
        }
    }

    @Test public void overlappingReadsCannotExchangeBlocksAcrossClearAtSameKey() throws Exception {
        final int rows = 256;
        final int oldRows = 193;
        File oldFile = new File(tmp.getRoot(), "overlap-old.aswf");
        File freshFile = new File(tmp.getRoot(), "overlap-fresh.aswf");
        SpectrogramWindowLoader loader = new SpectrogramWindowLoader(BUDGET);
        final CountDownLatch oldAtCachedBlock = new CountDownLatch(1);
        final CountDownLatch oldAfterStalePut = new CountDownLatch(1);
        final CountDownLatch resumeCachedBlock = new CountDownLatch(1);
        final CountDownLatch resumeAfterStalePut = new CountDownLatch(1);
        final AtomicBoolean cachedBlockReached = new AtomicBoolean();
        final AtomicBoolean stalePutReached = new AtomicBoolean();
        final AtomicReference<Throwable> oldFailure = new AtomicReference<>();
        Thread oldThread = null;
        try {
            assertEquals("Test requires the default cache profile", 0, SpectrogramMemory.profile(AVAILABLE, HEAP_LIMIT));
            assertTrue("Test requires a cacheable block",
                    BUDGET.bytes() >= 64 * (512L + 8L * 2));
            writeVersion(oldFile, rows, 17);
            writeVersion(freshFile, rows, 18);
            FileTime timestamp = Files.getLastModifiedTime(oldFile.toPath());
            Files.setLastModifiedTime(freshFile.toPath(), timestamp);
            assertEquals(oldFile.length(), freshFile.length());
            assertEquals(timestamp, Files.getLastModifiedTime(freshFile.toPath()));

            // The readers expose versions 17 and 18, but the shared Part and identical
            // file attributes give them the same cache key.
            SpectrogramArchive.Part part = new SpectrogramArchive.Part(freshFile, "A", 2, rows);
            try (SpectrogramReader oldReader = new SpectrogramReader(oldFile, 8);
                 SpectrogramReader freshReader = new SpectrogramReader(freshFile, 8)) {
                assertEquals(15, oldReader.mask);
                assertEquals(15, freshReader.mask);
                assertEquals(rows, oldReader.rows);
                assertEquals(rows, freshReader.rows);
                assertEquals(oldReader.generation, freshReader.generation);
                try {
                    AtomSpectraSpectrogramData warm = window(0, rows, "A");
                    loader.read(part, oldReader, 0, rows, warm, new CancellationToken());
                    assertVersion(warm, 0, rows, 17);

                    final AtomSpectraSpectrogramData old = new AtomSpectraSpectrogramData() {
                        @Override void addRow(SpectrogramReader.Row row, boolean indexed) {
                            super.addRow(row, indexed);
                            if (rowCount() == 1) {
                                cachedBlockReached.set(true);
                                oldAtCachedBlock.countDown();
                                awaitBarrier(resumeCachedBlock);
                            } else if (rowCount() == oldRows) {
                                // Block 128 has been decoded and its put has run; block 192 has started.
                                stalePutReached.set(true);
                                oldAfterStalePut.countDown();
                                awaitBarrier(resumeAfterStalePut);
                            }
                        }
                    };
                    old.addWindowSegment(null, 8, 0, "A");
                    old.setLimit(rows);
                    oldThread = new Thread(new Runnable() {
                        @Override public void run() {
                            try {
                                loader.read(part, oldReader, 0, oldRows, old, new CancellationToken());
                            } catch (Throwable error) {
                                oldFailure.set(error);
                            } finally {
                                oldAtCachedBlock.countDown();
                                oldAfterStalePut.countDown();
                            }
                        }
                    }, "old-window-read");
                    oldThread.start();

                    awaitBarrier(oldAtCachedBlock);
                    throwIfFailed(oldFailure);
                    assertTrue("Old read did not reach the cached first block", cachedBlockReached.get());
                    loader.clear();

                    // The new epoch fills blocks 0 and 64 (read-ahead) with version 18.
                    AtomSpectraSpectrogramData freshFirst = window(0, 1, "A");
                    loader.read(part, freshReader, 0, 1, freshFirst, new CancellationToken());
                    assertVersion(freshFirst, 0, 1, 18);

                    resumeCachedBlock.countDown();
                    awaitBarrier(oldAfterStalePut);
                    throwIfFailed(oldFailure);
                    assertTrue("Old read did not pass its stale put attempt", stalePutReached.get());

                    // The old request must neither consume fresh block 64 nor publish old block 128.
                    AtomSpectraSpectrogramData freshTail = window(128, 1, "A");
                    loader.read(part, freshReader, 128, 129, freshTail, new CancellationToken());
                    assertVersion(freshTail, 128, 129, 18);

                    resumeAfterStalePut.countDown();
                    oldThread.join(10000);
                    assertFalse("Old read did not return", oldThread.isAlive());
                    throwIfFailed(oldFailure);
                    assertVersion(old, 0, oldRows, 17);
                } finally {
                    resumeCachedBlock.countDown();
                    resumeAfterStalePut.countDown();
                    if (oldThread != null) {
                        oldThread.join(10000);
                        assertFalse("Reader still alive after releasing both barriers", oldThread.isAlive());
                    }
                }
            }
        } finally {
            loader.close();
            Files.deleteIfExists(oldFile.toPath());
            Files.deleteIfExists(freshFile.toPath());
        }
    }

    private static long channel0(int row, boolean high) {
        return (high ? 24L : 16L) + (row & 7);
    }

    private static long channel1(int row, boolean high) {
        return (high ? 700_000L : 600_000L) + row;
    }

    private static void writePairs(File file, int rows, boolean firstHigh, boolean secondHigh, boolean mask15)
            throws Exception {
        try (aswf8.AswfWriter.WriterSession writer = mask15
                ? aswf8.AswfWriter.createLive(file.getPath(), 2)
                : aswf8.AswfWriter.openRawHeader(file.getPath(),
                        "{\"kind\":\"export\",\"source\":\"native\"}", 2, 3, 7, 0, null)) {
            for (int i = 0; i < rows; i++)
                writer.write(new long[]{channel0(i, firstHigh), channel1(i, secondHigh)}, 1_000_000);
            writer.complete();
        }
    }

    private static void replaceContent(File target, File scratch, int rows, boolean firstHigh, boolean secondHigh,
                                       boolean mask15, FileTime timestamp, long length) throws Exception {
        Files.deleteIfExists(scratch.toPath());
        writePairs(scratch, rows, firstHigh, secondHigh, mask15);
        assertEquals(length, scratch.length());
        Files.copy(scratch.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
        Files.setLastModifiedTime(target.toPath(), timestamp);
        assertEquals(length, target.length());
        assertEquals(timestamp, Files.getLastModifiedTime(target.toPath()));
    }

    private static AtomSpectraSpectrogramData window(int from, int limit, String detector) {
        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
        data.addWindowSegment(null, 8, from, detector);
        data.setLimit(limit);
        return data;
    }

    private static void assertPairs(AtomSpectraSpectrogramData data, int from, int to,
                                    boolean firstHigh, boolean secondHigh) {
        assertEquals(to - from, data.rowCount());
        List<float[]> rows = data.takeSnapshot().getSegments().get(0).getSpectrogram();
        assertEquals(to - from, rows.size());
        for (int i = from; i < to; i++) {
            float[] row = rows.get(i - from);
            assertTrue("Missing channels at row " + i, row.length >= 2);
            assertEquals("Channel 0 at row " + i, (double) channel0(i, firstHigh), (double) row[0], 0.0);
            assertEquals("Channel 1 at row " + i, (double) channel1(i, secondHigh), (double) row[1], 0.0);
        }
    }

    private static void writeVersion(File file, int rows, int version) throws Exception {
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 2)) {
            for (int i = 0; i < rows; i++) writer.write(new long[]{version, i}, 1_000_000);
            writer.complete();
        }
    }

    private static void assertVersion(AtomSpectraSpectrogramData data, int from, int to, int version) {
        assertEquals(to - from, data.rowCount());
        List<float[]> rows = data.takeSnapshot().getSegments().get(0).getSpectrogram();
        assertEquals(to - from, rows.size());
        for (int i = from; i < to; i++) {
            float[] row = rows.get(i - from);
            assertTrue("Missing channels at row " + i, row.length >= 2);
            assertEquals("Version at row " + i, (double) version, (double) row[0], 0.0);
            assertEquals("Sequence at row " + i, (double) i, (double) row[1], 0.0);
        }
    }

    private static void awaitBarrier(CountDownLatch barrier) {
        try {
            assertTrue("Timed out waiting for the other read",
                    barrier.await(10, java.util.concurrent.TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted at test barrier", e);
        }
    }

    private static void throwIfFailed(AtomicReference<Throwable> failure) throws Exception {
        Throwable error = failure.get();
        if (error instanceof Exception) throw (Exception) error;
        if (error instanceof Error) throw (Error) error;
        if (error != null) throw new AssertionError(error);
    }

    @Test public void cacheCapacityReleasesTheOldestBlocksAndKeepsTheNewest() throws Exception {
        final int blocks = 560;
        final int rows = blocks * 64;
        File file = new File(tmp.getRoot(), "capacity.aswf");
        File scratch = new File(tmp.getRoot(), "capacity-next.aswf");
        // Keep LRU eviction independent of transient heap pressure in the JVM.
        // The separate bypass test exercises actual trim and reset notifications.
        SpectrogramWindowLoader loader = new SpectrogramWindowLoader(() -> 12 * SpectrogramMemory.MIB);
        try {
            writePairs(file, rows, false, false, true);
            FileTime timestamp = Files.getLastModifiedTime(file.toPath());
            long length = file.length();
            SpectrogramArchive.Part part = new SpectrogramArchive.Part(file, "A", 2, rows);
            AtomSpectraSpectrogramData all = window(0, rows, "A");
            long generation;
            try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
                assertEquals(15, reader.mask);
                assertEquals(rows, reader.rows);
                generation = reader.generation;
                loader.read(part, reader, 0, rows, all, new CancellationToken());
            }
            assertPairs(all, 0, rows, false, false);

            // Same length, modification time and read attributes, different contents.
            replaceContent(file, scratch, rows, true, true, true, timestamp, length);

            // The newest block is still cached, while the oldest block has been evicted
            // and must be read again from the changed file.
            AtomSpectraSpectrogramData tail = window(rows - 2, 2, "A");
            AtomSpectraSpectrogramData head = window(0, 2, "A");
            try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
                assertEquals(15, reader.mask);
                assertEquals(generation, reader.generation);
                loader.read(part, reader, rows - 2, rows, tail, new CancellationToken());
            }
            assertPairs(tail, rows - 2, rows, false, false);
            try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
                assertEquals(15, reader.mask);
                assertEquals(generation, reader.generation);
                loader.read(part, reader, 0, 2, head, new CancellationToken());
            }
            assertPairs(head, 0, 2, true, true);
        } finally {
            loader.close();
            Files.deleteIfExists(scratch.toPath());
            Files.deleteIfExists(file.toPath());
        }
    }

    @Test public void twoReadersPublishingTheSameBlockChargeTheBudgetOnlyOnce() throws Exception {
        File file = new File(tmp.getRoot(), "simultaneous.aswf");
        File scratch = new File(tmp.getRoot(), "replacement.aswf");
        writePairs(file, 64, false, false, true);
        FileTime timestamp = Files.getLastModifiedTime(file.toPath());
        long length = file.length();
        SpectrogramArchive.Part same = new SpectrogramArchive.Part(file, "A", 2, 64);
        SpectrogramArchive.Part other = new SpectrogramArchive.Part(file, "B", 2, 64);
        SpectrogramWindowLoader loader = new SpectrogramWindowLoader(() -> 54 * 1024);
        try {
            AtomSpectraSpectrogramData second = window(0, 64, "A");
            AtomSpectraSpectrogramData first = new AtomSpectraSpectrogramData() {
                @Override void addRow(SpectrogramReader.Row row, boolean indexed) {
                    super.addRow(row, indexed);
                    if (rowCount() != 1) return;
                    // Finish the second cache miss while the first block is still decoding.
                    try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
                        loader.read(same, reader, 0, 64, second, new CancellationToken());
                    } catch (IOException failure) { throw new AssertionError(failure); }
                }
            };
            first.addWindowSegment(null, 8, 0, "A");
            first.setLimit(64);
            try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
                loader.read(same, reader, 0, 64, first, new CancellationToken());
                loader.read(other, reader, 0, 64, window(0, 64, "B"), new CancellationToken());
            }
            assertPairs(first, 0, 64, false, false);
            assertPairs(second, 0, 64, false, false);
            replaceContent(file, scratch, 64, true, true, true, timestamp, length);
            try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
                for (SpectrogramArchive.Part part : new SpectrogramArchive.Part[]{same, other}) {
                    AtomSpectraSpectrogramData hit = window(0, 64, part.detector);
                    loader.read(part, reader, 0, 64, hit, new CancellationToken());
                    assertPairs(hit, 0, 64, false, false);
                }
            }
        } finally { loader.close(); }
    }

    @Test public void rereadingOldBlocksProtectsThemWhenTheBudgetShrinks() throws Exception {
        checkEviction(false);
        checkEviction(true);
    }

    private void checkEviction(boolean shrink) throws Exception {
        // Each two-channel block takes just over 25 KiB. Six fit initially,
        // then only four. Read entire parts so no neighbour can be prefetched.
        long[] budget = {160 * 1024};
        SpectrogramWindowLoader loader = new SpectrogramWindowLoader(() -> budget[0]);
        try {
            final int rows = 128;
            File file = new File(tmp.getRoot(), shrink ? "reduced.aswf" : "steady.aswf");
            File scratch = new File(tmp.getRoot(), "replacement.aswf");
            writePairs(file, rows, false, false, true);
            long length = file.length();
            FileTime timestamp = Files.getLastModifiedTime(file.toPath());
            SpectrogramArchive.Part hot = new SpectrogramArchive.Part(file, "A", 2, rows);
            SpectrogramArchive.Part cold = new SpectrogramArchive.Part(file, "B", 2, rows);
            SpectrogramArchive.Part added = new SpectrogramArchive.Part(file, "C", 2, rows);
            try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
                for (SpectrogramArchive.Part part : new SpectrogramArchive.Part[]{hot, cold, hot}) {
                    AtomSpectraSpectrogramData batch = window(0, rows, part.detector);
                    loader.read(part, reader, 0, rows, batch, new CancellationToken());
                    assertPairs(batch, 0, rows, false, false);
                }
            }
            replaceContent(file, scratch, rows, true, true, true, timestamp, length);
            try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
                if (shrink) budget[0] = 105 * 1024;
                for (SpectrogramArchive.Part part : new SpectrogramArchive.Part[]{added, hot, cold}) {
                    AtomSpectraSpectrogramData batch = window(0, rows, part.detector);
                    loader.read(part, reader, 0, rows, batch, new CancellationToken());
                    boolean fresh = part == added || (shrink && part == cold);
                    assertPairs(batch, 0, rows, fresh, fresh);
                }
                // A positive but sub-block budget bypasses the cache on the next read.
                budget[0] = 1024;
                AtomSpectraSpectrogramData direct = window(0, rows, hot.detector);
                loader.read(hot, reader, 0, rows, direct, new CancellationToken());
                assertPairs(direct, 0, rows, true, true);
            }
        } finally { loader.close(); }
    }

    @Test public void readAheadLoadsBothEdgesAndTheIncompleteLastBlock() throws Exception {
        final int rows = 12 * 64 + 8;
        File file = new File(tmp.getRoot(), "ahead.aswf");
        File scratch = new File(tmp.getRoot(), "ahead-next.aswf");
        SpectrogramWindowLoader loader = new SpectrogramWindowLoader(BUDGET);
        try {
            assertEquals("Test requires the default cache profile", 0, SpectrogramMemory.profile(AVAILABLE, HEAP_LIMIT));
            assertTrue("Test requires a cacheable block",
                    BUDGET.bytes() >= 64 * (512L + 8L * 2));
            writePairs(file, rows, false, false, true);
            FileTime timestamp = Files.getLastModifiedTime(file.toPath());
            long length = file.length();
            SpectrogramArchive.Part part = new SpectrogramArchive.Part(file, "A", 2, rows);
            AtomSpectraSpectrogramData first = window(704, 26, "A");
            long generation;
            try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
                assertEquals(15, reader.mask);
                assertEquals(rows, reader.rows);
                generation = reader.generation;
                loader.read(part, reader, 704, 730, first, new CancellationToken());
            }
            assertPairs(first, 704, 730, false, false);

            // Same length, modification time and read attributes, different contents.
            replaceContent(file, scratch, rows, true, true, true, timestamp, length);

            try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
                assertEquals(15, reader.mask);
                assertEquals(rows, reader.rows);
                assertEquals(generation, reader.generation);

                AtomSpectraSpectrogramData offset = window(710, 5, "A");
                loader.read(part, reader, 710, 715, offset, new CancellationToken());
                assertPairs(offset, 710, 715, false, false);

                AtomSpectraSpectrogramData left = window(640, 64, "A");
                loader.read(part, reader, 640, 704, left, new CancellationToken());
                assertPairs(left, 640, 704, false, false);

                AtomSpectraSpectrogramData tail = window(768, 8, "A");
                loader.read(part, reader, 768, 776, tail, new CancellationToken());
                assertPairs(tail, 768, 776, false, false);

                AtomSpectraSpectrogramData middle = window(256, 4, "A");
                loader.read(part, reader, 256, 260, middle, new CancellationToken());
                assertPairs(middle, 256, 260, true, true);

                SpectrogramArchive.Part other = new SpectrogramArchive.Part(file, "B", 2, rows);
                AtomSpectraSpectrogramData uncachedTail = window(768, 8, "B");
                loader.read(other, reader, 768, 776, uncachedTail, new CancellationToken());
                assertPairs(uncachedTail, 768, 776, true, true);
            }
        } finally {
            loader.close();
            Files.deleteIfExists(scratch.toPath());
            Files.deleteIfExists(file.toPath());
        }
    }

    @Test public void bypassStreamsAllChannelsHonorsCancellationAndClearsCache() throws Exception {
        final int rows = 150;
        File file = new File(tmp.getRoot(), "bypass.aswf");
        File scratch = new File(tmp.getRoot(), "bypass-next.aswf");
        File masked = new File(tmp.getRoot(), "masked.aswf");
        File maskedScratch = new File(tmp.getRoot(), "masked-next.aswf");
        SpectrogramWindowLoader loader = new SpectrogramWindowLoader(BUDGET);
        SpectrogramMemory.reset();
        try {
            assertEquals("Test requires the default cache profile", 0, SpectrogramMemory.profile(AVAILABLE, HEAP_LIMIT));
            assertTrue("Test requires a cacheable block",
                    BUDGET.bytes() >= 64 * (512L + 8L * 2));
            writePairs(file, rows, false, false, true);
            FileTime timestamp = Files.getLastModifiedTime(file.toPath());
            long length = file.length();
            SpectrogramArchive.Part part = new SpectrogramArchive.Part(file, "A", 2, rows);
            AtomSpectraSpectrogramData warm = window(0, 64, "A");
            long generation;
            try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
                assertEquals(15, reader.mask);
                assertEquals(rows, reader.rows);
                generation = reader.generation;
                loader.read(part, reader, 0, 64, warm, new CancellationToken());
            }
            assertPairs(warm, 0, 64, false, false);

            replaceContent(file, scratch, rows, true, true, true, timestamp, length);

            // A mask other than 15 must stream directly even with enough cache capacity.
            writePairs(masked, rows, false, false, false);
            FileTime maskedTime = Files.getLastModifiedTime(masked.toPath());
            long maskedLength = masked.length();
            SpectrogramArchive.Part maskedPart = new SpectrogramArchive.Part(masked, "M", 2, rows);
            AtomSpectraSpectrogramData maskedOld = window(0, rows, "M");
            long maskedGeneration;
            try (SpectrogramReader reader = new SpectrogramReader(masked, 8)) {
                assertEquals(7, reader.mask);
                assertEquals(rows, reader.rows);
                maskedGeneration = reader.generation;
                loader.read(maskedPart, reader, 0, rows, maskedOld, new CancellationToken());
            }
            assertPairs(maskedOld, 0, rows, false, false);
            replaceContent(masked, maskedScratch, rows, true, true, false, maskedTime, maskedLength);
            AtomSpectraSpectrogramData maskedNew = window(0, 4, "M");
            try (SpectrogramReader reader = new SpectrogramReader(masked, 8)) {
                assertEquals(7, reader.mask);
                assertEquals(maskedGeneration, reader.generation);
                loader.read(maskedPart, reader, 0, 4, maskedNew, new CancellationToken());
            }
            assertPairs(maskedNew, 0, 4, true, true);

            // Zero cache budget streams directly and drops previously cached blocks.
            SpectrogramMemory.trim();
            assertEquals(2, SpectrogramMemory.profile(AVAILABLE, HEAP_LIMIT));
            assertEquals(0, BUDGET.bytes());
            AtomSpectraSpectrogramData direct = window(0, rows, "A");
            try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
                assertEquals(15, reader.mask);
                assertEquals(generation, reader.generation);
                loader.read(part, reader, 0, rows, direct, new CancellationToken());
            }
            assertPairs(direct, 0, rows, true, true);

            try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
                final CancellationToken token = new CancellationToken();
                final AtomSpectraSpectrogramData partial = new AtomSpectraSpectrogramData() {
                    @Override void addRow(SpectrogramReader.Row row, boolean indexed) {
                        super.addRow(row, indexed);
                        if (rowCount() == 5) token.cancel();
                    }
                };
                partial.addWindowSegment(null, 8, 0, "A");
                partial.setLimit(rows);
                try {
                    loader.read(part, reader, 0, rows, partial, token);
                    fail("Cancelled direct read must fail");
                } catch (java.io.InterruptedIOException expected) {
                    assertTrue(token.isCancelled());
                }
                assertTrue(token.isCancelled());
                assertEquals(5, partial.rowCount());
            }

            SpectrogramMemory.reset();
            assertEquals(0, SpectrogramMemory.profile(AVAILABLE, HEAP_LIMIT));
            AtomSpectraSpectrogramData cleared = window(0, 64, "A");
            try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
                assertEquals(15, reader.mask);
                assertEquals(generation, reader.generation);
                loader.read(part, reader, 0, 64, cleared, new CancellationToken());
            }
            assertPairs(cleared, 0, 64, true, true);

            // Cancellation during a cached miss must not publish the partial block.
            SpectrogramArchive.Part fresh = new SpectrogramArchive.Part(file, "C", 2, rows);
            try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
                final CancellationToken token = new CancellationToken();
                final AtomSpectraSpectrogramData partial = new AtomSpectraSpectrogramData() {
                    @Override void addRow(SpectrogramReader.Row row, boolean indexed) {
                        super.addRow(row, indexed);
                        if (rowCount() == 3) token.cancel();
                    }
                };
                partial.addWindowSegment(null, 8, 64, "C");
                partial.setLimit(rows - 64);
                try {
                    loader.read(fresh, reader, 64, rows, partial, token);
                    fail("Cancelled cached read must fail");
                } catch (java.io.InterruptedIOException expected) {
                    assertTrue(token.isCancelled());
                }
                assertTrue(token.isCancelled());
                assertEquals(3, partial.rowCount());
            }
            AtomSpectraSpectrogramData recovered = window(64, rows - 64, "C");
            try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
                loader.read(fresh, reader, 64, rows, recovered, new CancellationToken());
            }
            assertPairs(recovered, 64, rows, true, true);

            // A block whose budget disappears while it is decoded must not be published.
            replaceContent(file, scratch, rows, false, true, true, timestamp, length);
            SpectrogramArchive.Part shrinking = new SpectrogramArchive.Part(file, "D", 2, rows);
            final boolean[] trimmed = {false};
            final AtomSpectraSpectrogramData decoded = new AtomSpectraSpectrogramData() {
                @Override void addRow(SpectrogramReader.Row row, boolean indexed) {
                    super.addRow(row, indexed);
                    if (!trimmed[0]) {
                        trimmed[0] = true;
                        SpectrogramMemory.trim();
                    }
                }
            };
            decoded.addWindowSegment(null, 8, 0, "D");
            decoded.setLimit(4);
            AtomSpectraSpectrogramData nextContent = window(0, 4, "D");
            try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
                assertEquals(15, reader.mask);
                assertEquals(generation, reader.generation);
                loader.read(shrinking, reader, 0, 4, decoded, new CancellationToken());
            }
            assertTrue(trimmed[0]);
            assertPairs(decoded, 0, 4, false, true);
            assertEquals(0, BUDGET.bytes());

            replaceContent(file, scratch, rows, true, false, true, timestamp, length);
            SpectrogramMemory.reset();
            assertEquals(0, SpectrogramMemory.profile(AVAILABLE, HEAP_LIMIT));
            try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
                assertEquals(15, reader.mask);
                assertEquals(generation, reader.generation);
                loader.read(shrinking, reader, 0, 4, nextContent, new CancellationToken());
            }
            assertPairs(nextContent, 0, 4, true, false);
        } finally {
            SpectrogramMemory.reset();
            loader.close();
            Files.deleteIfExists(scratch.toPath());
            Files.deleteIfExists(maskedScratch.toPath());
            Files.deleteIfExists(file.toPath());
            Files.deleteIfExists(masked.toPath());
        }
    }
}
