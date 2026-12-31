package org.fe57.atomspectra;

import android.content.Context;

import java.io.File;
import java.util.Collection;
import java.util.Collections;

import static org.junit.Assert.*;

/** Wait for the recorder's own files before a later test installs a different working directory. */
final class SpectrogramTestRecordings {
    private SpectrogramTestRecordings() {}

    // A publisher resolves the destination after verification, potentially after recorder shutdown.
    static void awaitBeforeChangingDirectory() throws Exception {
        awaitPublication(null);
    }

    private static void awaitPublication(Collection<File> created) throws Exception {
        java.lang.reflect.Field field = SpectrogramStorage.class.getDeclaredField("finishing");
        field.setAccessible(true);
        long limit = android.os.SystemClock.uptimeMillis() + 10000;
        while (true) {
            synchronized (SpectrogramStorage.class) {
                java.util.Set<?> active = (java.util.Set<?>) field.get(null);
                if (created == null ? active.isEmpty() && !SpectrogramStorage.retrying()
                        : Collections.disjoint(created, active)) return;
            }
            assertTrue("Publication still running", android.os.SystemClock.uptimeMillis() < limit);
            Thread.sleep(20);
        }
    }

    static void release(Context app, Collection<File> created) throws Exception {
        if (created.isEmpty()) return;
        awaitPublication(created);
        for (File file : created) {
            assertEquals(new File(app.getFilesDir(), "spectrograms"), file.getParentFile());
            String id = SpectrogramCatalog.id(app, file);
            if (id != null && created.containsAll(SpectrogramCatalog.files(app, id)))
                assertTrue(app.getSharedPreferences("aswf-series", 0).edit().remove(id).commit());
            for (String store : new String[]{"pending-aswf", "aswf-native", "published-aswf", "live-aswf-documents"})
                assertTrue(app.getSharedPreferences(store, 0).edit().remove(file.getName()).commit());
            SpectrogramStorage.discard(file);
            assertFalse(file.exists());
        }
    }
}
