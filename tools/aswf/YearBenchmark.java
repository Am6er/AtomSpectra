package org.fe57.atomspectra;

import java.io.File;
import aswf8.AswfWriter;

public final class YearBenchmark {
    static final int N = 1024;
    static int year, step, peakRow;
    static final int PEAK_CHANNEL = 777;
    static final long PEAK = 1000000, BASE = 19218336;
    static void generate(File file) throws Exception {
        if (file.exists()) throw new IllegalStateException("Output already exists: " + file);
        long[] counts = new long[N];
        for (int i = 0; i < 192; i++) counts[i * 5] = 100000 + i;
        long start = System.nanoTime();
        try (AswfWriter.WriterSession writer = AswfWriter.createLive(file.getAbsolutePath(), N)) {
            for (int i = 0; i < year; i++) {
                if (i == peakRow) counts[PEAK_CHANNEL] = PEAK;
                writer.write(counts, step * 1000000L);
                if (i == peakRow) counts[PEAK_CHANNEL] = 0;
                if (i % 1000000 == 0) System.out.printf("generate %,d rows %.1f s%n", i, (System.nanoTime()-start)/1e9);
            }
            writer.complete();
        }
        System.out.printf("generated %,d bytes in %.1f s%n", file.length(), (System.nanoTime()-start)/1e9);
    }
    static long used() {
        Runtime rt = Runtime.getRuntime();
        return rt.totalMemory() - rt.freeMemory();
    }
    static long settled() throws InterruptedException {
        System.gc();
        Thread.sleep(150);
        return used();
    }
    static void measure(File file) throws Exception {
        if (step == 5 && file.length() <= (1L << 31)) throw new AssertionError("Expected file > 2 GiB: " + file.length());
        System.out.printf("file %,d bytes; max heap %,d bytes%n", file.length(), Runtime.getRuntime().maxMemory());
        CancellationToken token = new CancellationToken();
        SpectrogramWindowLoader loader = new SpectrogramWindowLoader();
        long opened = System.nanoTime();
        SpectrogramArchive.Part part = new SpectrogramArchive.Part(file, 8, token, ignored -> {}, null, true);
        if (!part.deferred) throw new AssertionError("Expected sliced open");
        System.out.printf("Open and read edges: %.2f ms%n", (System.nanoTime() - opened) / 1e6);
        try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
            if (reader.rows != year || reader.mask != 15) throw new AssertionError("Unexpected header");
            {
                int rows = year;
                System.out.printf("duration rows %,d%n", rows);
                for (int i = 0; i < 10; i++) {
                    long center = (i % 3 == 0 ? 0 : i % 3 == 1 ? rows / 2 : rows - 256);
                    AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
                    data.setLimit(256);
                    data.addWindowSegment(null, 8, center);
                    long start = System.nanoTime();
                    loader.read(part, reader, center, center + 256, data, token);
                    data.prepare(2, 1);
                    if (data.rowCount() != 256) throw new AssertionError("Window size");
                    System.out.printf("  jump %d row %,d %.2f ms retained %,d%n",
                            i, center, (System.nanoTime()-start)/1e6, settled());
                }
            }
            reader.readRange(peakRow - 1, peakRow + 2, row -> {
                if (row.counts[PEAK_CHANNEL] != 0 && row.counts[PEAK_CHANNEL] != PEAK)
                    throw new AssertionError("Unexpected peak");
            });
            for (int delta = -1; delta <= 1; delta++) {
                final long index = peakRow + delta;
                reader.readRange(index, index + 1, row -> {
                    if (row.counts[PEAK_CHANNEL] != (index == peakRow ? PEAK : 0))
                        throw new AssertionError("Peak position");
                });
            }
            System.out.println("Peak verified at row " + peakRow + ", channel " + PEAK_CHANNEL);
            {
                int rows = year;
                long start = System.nanoTime();
                SpectrogramRangeExporter.Sum sum = new SpectrogramRangeExporter.Sum();
                SpectrogramRangeExporter.sumAswf(reader, 0, rows, sum, token, () -> {});
                long expected = BASE * rows + (rows > peakRow ? PEAK : 0);
                if (sum.total != expected || sum.micros != (long) rows * step * 1000000L
                        || sum.counts[PEAK_CHANNEL] != (rows > peakRow ? PEAK : 0))
                    throw new AssertionError("Incorrect sum " + sum.total + " expected " + expected);
                System.out.printf("sum %,d rows = %,d impulses, %.1f s; heap %,d%n",
                        rows, sum.total, (System.nanoTime()-start)/1e9, settled());
            }
        } finally { loader.close(); }
        for (var pool : java.lang.management.ManagementFactory.getMemoryPoolMXBeans())
            if (pool.getType() == java.lang.management.MemoryType.HEAP)
                System.out.printf("heap pool %s peak %,d%n", pool.getName(), pool.getPeakUsage().getUsed());
    }
    public static void main(String[] args) throws Exception {
        java.util.Locale.setDefault(java.util.Locale.US);
        step = Integer.parseInt(args[2]);
        year = 365 * 86400 / step;
        peakRow = year / 2;
        if (args[0].equals("generate")) generate(new File(args[1]));
        else if (args[0].equals("measure")) {
            java.util.concurrent.atomic.AtomicBoolean running = new java.util.concurrent.atomic.AtomicBoolean(true);
            java.util.concurrent.atomic.AtomicLong peak = new java.util.concurrent.atomic.AtomicLong();
            Thread sampler = new Thread(() -> {
                var bean = java.lang.management.ManagementFactory.getMemoryMXBean();
                while (running.get()) {
                    peak.accumulateAndGet(bean.getHeapMemoryUsage().getUsed(), Math::max);
                    try { Thread.sleep(5); } catch (InterruptedException e) { return; }
                }
            });
            sampler.setDaemon(true);
            sampler.start();
            try { measure(new File(args[1])); }
            finally {
                running.set(false);
                sampler.join();
                System.out.printf("Sampled heap peak (5 ms): %,d bytes%n", peak.get());
            }
        } else throw new IllegalArgumentException(args[0]);
    }
}
