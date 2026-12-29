package org.fe57.atomspectra;

import android.content.Context;
import android.content.SharedPreferences;

/** Separate budgets for retained rows and reusable, decoded neighbouring blocks. */
final class SpectrogramMemory {
    static final String KEY = "aswf-memory";
    static final long MIB = 1L << 20;
    private static volatile int mode;
    private static volatile boolean pressure;

    static void configure(Context c) {
        SharedPreferences sp = PrefHelper.getASSharedPreferences(c);
        mode = Math.min(2, Math.max(0, sp.getInt(KEY, 0)));
    }

    static void trim() { pressure = true; }
    static void reset() { pressure = false; }

    private static long free() {
        Runtime rt = Runtime.getRuntime();
        return rt.maxMemory() - rt.totalMemory() + rt.freeMemory();
    }

    static int profile() { return profile(free(), Runtime.getRuntime().maxMemory()); }

    static int profile(long available, long heapLimit) {
        if (pressure || available < 32 * MIB) return 2;
        if (mode == 0 && heapLimit < 192 * MIB) return 1;
        return mode;
    }

    static int rows() {
        long available = Math.max(0, free() - 12 * MIB);
        // Two windows, renderer, live tail and transient SDK/bitmap allocations coexist.
        int cap = profile() == 2 ? 512 : profile() == 1 ? 1024 : 3072;
        return (int) Math.min(cap, available / (5 * 5504));
    }

    static int window(int width, int height, int bin) {
        int visible = Math.max(256, Math.max(height, width / 2));
        long wanted = ((long) visible * bin + 255) / 256 * 256;
        return Math.max(1, (int) Math.min(rows(), wanted));
    }

    // A display row contains at most 1024 spectrum floats and, for binned pages,
    // another 1024 peak floats plus grid, chart and telemetry.
    // Reserve room for the visible page, the next page, and the raw block cache.
    static int levelRows() {
        int profile = profile();
        if (profile == 2) return 0;
        long cap = profile == 1 ? 6 * MIB : Math.min(32 * MIB, Runtime.getRuntime().maxMemory() / 8);
        return (int) (Math.min(cap, free() / 4) / 10240);
    }

    static long cacheBytes() { return cacheBytes(free(), Runtime.getRuntime().maxMemory()); }

    static long cacheBytes(long available, long heapLimit) {
        int profile = profile(available, heapLimit);
        return Math.min(available / 12, profile == 2 ? 0 : profile == 1 ? 2 * MIB : 12 * MIB);
    }
}
