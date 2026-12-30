package org.fe57.atomspectra;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.inspector.WindowInspector;
import android.widget.TextView;

import androidx.test.core.app.ActivityScenario;
import androidx.test.filters.SdkSuppress;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry;
import androidx.test.runner.lifecycle.Stage;

import org.junit.Test;

import java.io.File;
import java.io.RandomAccessFile;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static org.fe57.atomspectra.Constants.CONFIG.*;
import static org.junit.Assert.*;

/** Start the real home screen with an unfinalized private archive and no hardware. */
@SdkSuppress(minSdkVersion = 29)
public class SpectrogramRecoveryUiTest {
    private final Instrumentation test = InstrumentationRegistry.getInstrumentation();
    private final Context app = test.getTargetContext();
    private final SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
    private final AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;

    private void await(String what, BooleanSupplier probe) {
        long end = SystemClock.uptimeMillis() + 15000;
        AtomicBoolean met = new AtomicBoolean();
        do {
            test.runOnMainSync(() -> met.set(probe.getAsBoolean()));
            if (met.get()) return;
            SystemClock.sleep(40);
        } while (SystemClock.uptimeMillis() < end);
        fail(what);
    }

    private View find(View view, String text) {
        if (view instanceof TextView && text.contentEquals(((TextView) view).getText())) return view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View item = find(group.getChildAt(i), text);
                if (item != null) return item;
            }
        }
        return null;
    }

    private void action(File source, int label, boolean click, boolean ambiguous) {
        await("Recovery action " + app.getString(label), () -> {
            for (View root : WindowInspector.getGlobalWindowViews()) {
                TextView message = root.findViewById(android.R.id.message);
                if (!root.hasWindowFocus() || message == null ||
                        !message.getText().toString().contains(source.getName())) continue;
                assertNull(find(root, app.getString(R.string.spg_recovery_resume)));
                assertNotNull(find(root, app.getString(R.string.spg_recovery_view)));
                assertEquals(!ambiguous, find(root, app.getString(R.string.spg_recovery_copy)) != null);
                View button = find(root, app.getString(label));
                if (button == null) return false;
                if (click) assertTrue(button.performClick());
                return true;
            }
            return false;
        });
    }

    private AtomSpectraSpectrogram viewer() {
        for (Activity a : ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED))
            if (a instanceof AtomSpectraSpectrogram) return (AtomSpectraSpectrogram) a;
        return null;
    }

    private File resumePart(String title, long time, String device, String series) throws Exception {
        File file = SpectrogramStorage.newRecording(app, title, time);
        org.json.JSONObject meta = new org.json.JSONObject().put("source", "native").put("kind", "segment")
                .put("base_us", "0").put("calibration", new org.json.JSONArray().put(0).put(1))
                .put("original", new org.json.JSONObject().put("device_id", device));
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(
                file.getPath(), meta, 3, new long[]{0, 0, 0})) {
            writer.write(aswf8.Spectrum.of(time * 10000L, 1000000, 1, 0, 0,
                    new long[]{5, 6, 7}, null, null));
            writer.complete();
        }
        SpectrogramCatalog.register(app, file, series);
        return file;
    }

    private static <T extends View> T childOfType(View root, Class<T> type) {
        if (type.isInstance(root)) return type.cast(root);
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                T child = childOfType(group.getChildAt(i), type);
                if (child != null) return child;
            }
        }
        return null;
    }

    @Test public void resumeSearchSelectsTheFilteredSeriesAndCancellationPreservesBothRecordings()
            throws Exception {
        String device = UUID.randomUUID().toString();
        String series = UUID.randomUUID().toString(), single = UUID.randomUUID().toString();
        java.util.List<File> files = new java.util.ArrayList<>();
        long time = 1700000000000L;
        SpectrogramStorage.beginExport();
        try {
            files.add(resumePart("NorthStation", time, device, series));
            files.add(resumePart("Continued", time + 3000, device, series));
            files.add(resumePart("SouthStation", time + 6000, device, single));
            File first = files.get(0), last = files.get(1), other = files.get(2);
            java.util.List<byte[]> before = new java.util.ArrayList<>();
            for (File file : files) before.add(Files.readAllBytes(file.toPath()));
            java.util.List<File> candidates = SpectrogramCatalog.resumable(app, device);
            assertEquals(java.util.Arrays.asList(other, last), candidates);
            try (ActivityScenario<AtomSpectraSpectrogram> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                AtomicReference<String> label = new AtomicReference<>();
                screen.onActivity(a -> {
                    label.set(a.getString(R.string.spg_series, first.getName(), 2));
                    int windows = WindowInspector.getGlobalWindowViews().size();
                    SpectrogramCatalog.showResume(a, java.util.Collections.emptyList());
                    assertEquals(windows, WindowInspector.getGlobalWindowViews().size());
                    SpectrogramCatalog.showResume(a, candidates);
                });
                await("Both the individual file and multipart label must be visible", () -> {
                    for (View root : WindowInspector.getGlobalWindowViews()) {
                        if (!root.hasWindowFocus() || find(root, label.get()) == null) continue;
                        assertNotNull(find(root, other.getName()));
                        assertNull(find(root, last.getName()));
                        android.widget.EditText query = childOfType(root, android.widget.EditText.class);
                        assertNotNull(query);
                        query.setText("unmatched-" + device);
                        return true;
                    }
                    return false;
                });
                await("The empty result must not retain an actionable item", () -> {
                    for (View root : WindowInspector.getGlobalWindowViews()) {
                        if (!root.hasWindowFocus()) continue;
                        View empty = find(root, root.getContext().getString(R.string.spg_no_matches));
                        if (empty == null || !empty.isShown()) continue;
                        assertEquals(0, childOfType(root, android.widget.ListView.class).getCount());
                        childOfType(root, android.widget.EditText.class).setText("  NORTHstation  ");
                        return true;
                    }
                    return false;
                });
                await("Filtered row zero must represent the second candidate", () -> {
                    for (View root : WindowInspector.getGlobalWindowViews()) {
                        if (!root.hasWindowFocus()) continue;
                        android.widget.ListView list = childOfType(root, android.widget.ListView.class);
                        if (list == null || list.getChildCount() != 1 || find(list, label.get()) == null) continue;
                        assertNull(find(list, other.getName()));
                        assertTrue(list.performItemClick(list.getChildAt(0), 0, list.getItemIdAtPosition(0)));
                        return true;
                    }
                    return false;
                });
                await("Confirmation must name the selected series", () -> {
                    for (View root : WindowInspector.getGlobalWindowViews()) {
                        TextView message = root.findViewById(android.R.id.message);
                        if (!root.hasWindowFocus() || message == null) continue;
                        assertEquals(label.get(), message.getText().toString());
                        assertTrue(root.findViewById(android.R.id.button2).performClick());
                        return true;
                    }
                    return false;
                });
                await("Cancelling returns focus to the spectrogram", () -> {
                    AtomSpectraSpectrogram activity = viewer();
                    return activity != null && activity.hasWindowFocus();
                });
            }
            assertEquals(candidates, SpectrogramCatalog.resumable(app, device));
            assertEquals(java.util.Arrays.asList(first, last), SpectrogramCatalog.lastSeries(app, last));
            assertEquals(java.util.Collections.singletonList(other), SpectrogramCatalog.lastSeries(app, other));
            for (int i = 0; i < files.size(); i++)
                assertArrayEquals(before.get(i), Files.readAllBytes(files.get(i).toPath()));
        } finally {
            try {
                assertTrue(app.getSharedPreferences("aswf-series", 0).edit().remove(series).remove(single).commit());
                for (File file : files) {
                    assertTrue(app.getSharedPreferences("aswf-native", 0).edit().remove(file.getName()).commit());
                    if (file.exists()) assertTrue(file.delete());
                }
            } finally { SpectrogramStorage.endExport(); }
        }
    }

    private enum Tail { OPEN, BAD_APPEND_ONLY, BAD_LIVE, DIRECT }

    private File interrupted(Tail tail) throws Exception {
        if (tail == Tail.DIRECT) return interruptedDocument();
        File file = SpectrogramStorage.newRecording(app, "Recovery" + System.nanoTime(), System.currentTimeMillis());
        SpectrogramCatalog.register(app, file, UUID.randomUUID().toString());
        if (tail != Tail.OPEN) {
            int start;
            try (aswf8.AswfWriter.WriterSession writer = tail == Tail.BAD_LIVE
                    ? aswf8.AswfWriter.createLive(file.getPath(), 2)
                    : aswf8.AswfWriter.createAppendOnly(file.getPath(), 2)) {
                writer.write(new long[]{1, 2}, 100);
                start = (int) file.length();
                writer.write(aswf8.Spectrum.of(1200, 200, 1, 1, 0, new long[2], null,
                        java.util.Collections.singletonMap(4, new byte[8])));
            }
            // Truncate the saturation count after its low byte, already larger than the channel grid.
            int tag = start + 44;
            byte[] partial = java.util.Arrays.copyOf(Files.readAllBytes(file.toPath()), tag + 7);
            assertEquals(4, partial[tag]);
            partial[tag + 6] = 3;
            Files.write(file.toPath(), partial);
        } else try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 1024)) {
            long[] row = new long[1024];
            for (int i = 0; i < 259; i++) {
                row[10] = i + 1;
                writer.write(row, 1000000);
            }
        }
        SpectrogramStorage.retainInterrupted(app, file, null);
        assertTrue(SpectrogramStorage.interrupted(app).contains(file));
        return file;
    }

    private File interruptedDocument() throws Exception {
        SpectrogramDirect direct = SpectrogramStorage.directRecording(app,
                SpectrogramTestDocuments.grant(app).toString(), "RecoveryDoc" + System.nanoTime(),
                System.currentTimeMillis(), true);
        try {
            org.json.JSONObject meta = new org.json.JSONObject().put("source", "native").put("kind", "segment")
                    .put("base_us", "0").put("calibration", new org.json.JSONArray().put(0).put(1))
                    .put("recording_id", direct.id)
                    .put("original", new org.json.JSONObject().put("device_id", "document"));
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createDocument(
                    direct.input.getChannel(), direct.output.getChannel(), meta, 1024, new long[1024])) {
                long[] row = new long[1024];
                for (int i = 0; i < 259; i++) {
                    row[10] = i + 1;
                    writer.write(row, 1000000);
                }
            }
        } finally { direct.close(); }
        File file = direct.file;
        SpectrogramCatalog.register(app, file, UUID.randomUUID().toString());
        assertTrue(SpectrogramDirect.interrupted(app, file));
        assertTrue(SpectrogramStorage.interrupted(app).contains(file));
        return file;
    }

    private byte[] sourceBytes(File file) throws Exception {
        if (file.isFile()) return Files.readAllBytes(file.toPath());
        String target = app.getSharedPreferences("aswf-direct", 0).getString(file.getName(), null);
        assertNotNull("Missing document target for " + file.getName(), target);
        try (java.io.InputStream input = app.getContentResolver().openInputStream(
                android.net.Uri.parse(target))) {
            assertNotNull("Unreadable document " + file.getName(), input);
            java.io.ByteArrayOutputStream result = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            for (int n; (n = input.read(buffer)) != -1; ) result.write(buffer, 0, n);
            return result.toByteArray();
        }
    }

    private void deleteTarget(String uri) throws Exception {
        android.net.Uri target = android.net.Uri.parse(uri);
        assertEquals(SpectrogramTestDocuments.AUTHORITY, target.getAuthority());
        androidx.documentfile.provider.DocumentFile doc =
                androidx.documentfile.provider.DocumentFile.fromSingleUri(app, target);
        assertNotNull(doc);
        if (doc.exists()) assertTrue(doc.delete());
    }

    private void discardDocument(File source, File copy, String series) throws Exception {
        assertTrue(SpectrogramDirect.document(source));
        if (copy != null && !copy.equals(source)) {
            assertEquals(new File(app.getFilesDir(), "spectrograms"), copy.getParentFile());
            assertEquals(series, SpectrogramCatalog.id(app, copy));
        }
        SharedPreferences direct = app.getSharedPreferences("aswf-direct", 0);
        SharedPreferences origins = app.getSharedPreferences("aswf-native", 0);
        SharedPreferences pending = app.getSharedPreferences("pending-aswf", 0);
        SharedPreferences saved = app.getSharedPreferences("published-aswf", 0);
        SharedPreferences destinations = app.getSharedPreferences("live-aswf-documents", 0);
        String uri = direct.getString(source.getName(), null);
        SharedPreferences.Editor seriesEdit = app.getSharedPreferences("aswf-series", 0).edit();
        if (series != null) seriesEdit.remove(series);
        for (File file : new File[]{source, copy}) {
            if (file == null) continue;
            String id = SpectrogramCatalog.id(app, file);
            if (id != null) seriesEdit.remove(id);
        }
        assertTrue("Failed to clean recovery series", seriesEdit.commit());
        if (uri != null) deleteTarget(uri);
        for (File file : new File[]{source, copy}) {
            if (file == null) continue;
            String name = file.getName();
            String proof = saved.getString(name, null);
            if (proof != null) {
                try {
                    String target = new org.json.JSONObject(proof).optString("uri", "");
                    if (!target.isEmpty()) deleteTarget(target);
                } catch (org.json.JSONException ignored) { }
            }
            String destination = destinations.getString(name, null);
            if (destination != null) deleteTarget(destination);
            assertTrue("Failed to clean document journal",
                    direct.edit().remove(name).remove("id/" + name).remove("writing/" + name).commit());
            assertTrue("Failed to clean document origin", origins.edit().remove(name).commit());
            assertTrue("Failed to clean pending recovery", pending.edit().remove(name).commit());
            saved.edit().remove(name).apply();
            destinations.edit().remove(name).apply();
            Files.deleteIfExists(file.toPath());
            Files.deleteIfExists(new File(file.getPath() + SpectrogramCatalog.STAGING).toPath());
        }
    }

    private void exercise(int choice) throws Exception {
        exercise(choice, Tail.OPEN);
    }

    private void exercise(int choice, Tail tail) throws Exception {
        boolean ambiguous = tail == Tail.BAD_APPEND_ONLY || tail == Tail.BAD_LIVE;
        assertNull("Clean emulator required", PrefHelper.getWorkingDir(app, false));
        data.clear();
        Map<String, ?> old = prefs.getAll();
        File file = interrupted(tail);
        String directSeries = tail == Tail.DIRECT ? SpectrogramCatalog.id(app, file) : null;
        byte[] bytes = sourceBytes(file);
        Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Instrumentation.ActivityMonitor system = new Instrumentation.ActivityMonitor() {
            @Override public Instrumentation.ActivityResult onStartActivity(Intent intent) {
                if ("android.content.pm.action.REQUEST_PERMISSIONS".equals(intent.getAction()) ||
                        Intent.ACTION_OPEN_DOCUMENT_TREE.equals(intent.getAction()))
                    return new Instrumentation.ActivityResult(Activity.RESULT_CANCELED, new Intent());
                return null;
            }
        };
        test.addMonitor(system);
        prefs.edit().putBoolean(CONF_CHECK_POWER, false).putBoolean(CONF_PERMISSIONS_REQUESTED, true)
                .putBoolean(CONF_ADD_GPS_TO_FILES, false).putBoolean(CONF_DEVICE_REMEMBER, true)
                .putInt(CONF_DEVICE_MODE, DeviceChoice.MODE_OFFLINE)
                .putString(CONF_DIRECTORY_SELECTED, SpectrogramTestDocuments.TREE.toString()).commit();
        try (ActivityScenario<AtomSpectra> screen = ActivityScenario.launch(AtomSpectra.class)) {
            try {
                action(file, choice, false, ambiguous);
                screen.recreate();
                action(file, choice, true, ambiguous);
                if (ambiguous) {
                    assertTrue(SpectrogramRecovery.inspect(file).ambiguous);
                    assertThrows(java.io.IOException.class, () -> SpectrogramRecovery.recoverCopy(app, file));
                }
                if (choice == android.R.string.cancel) {
                    await("Return to home", () -> WindowInspector.getGlobalWindowViews().stream()
                            .anyMatch(v -> v.hasWindowFocus() && v.findViewById(android.R.id.message) == null));
                    assertNull(data.archive());
                    assertTrue(SpectrogramStorage.interrupted(app).contains(file));
                } else {
                    await("Recovered archive rendered", () -> {
                        AtomSpectraSpectrogram a = viewer();
                        if (a == null) return false;
                        AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                        return plot != null && plot.getSnapshot() != null && plot.getSnapshot().totalRows() == 259;
                    });
                    File result = data.archive().tail().file;
                    boolean repair = choice == R.string.spg_recovery_copy;
                    assertEquals(repair, !result.equals(file));
                    assertEquals(repair, !SpectrogramStorage.interrupted(app).contains(file));
                    try (aswf8.AswfReader reader = aswf8.AswfReader.openLive(result.getPath())) {
                        assertEquals(repair, reader.isComplete());
                        assertEquals(259, reader.readRow(258).counts[10]);
                    }
                }
                assertArrayEquals(bytes, sourceBytes(file));
            } finally {
                test.runOnMainSync(() -> {
                    Activity a = viewer();
                    if (a != null) a.finish();
                });
                test.waitForIdleSync();
            }
        } finally {
            test.removeMonitor(system);
            File recovered = tail == Tail.DIRECT && data.archive() != null && data.archive().tail() != null
                    ? data.archive().tail().file : null;
            data.clear();
            app.getSharedPreferences("pending-aswf", 0).edit().remove(file.getName()).commit();
            SharedPreferences.Editor restore = prefs.edit();
            for (String key : new String[]{CONF_CHECK_POWER, CONF_PERMISSIONS_REQUESTED, CONF_ADD_GPS_TO_FILES,
                    CONF_DEVICE_REMEMBER, CONF_DEVICE_MODE, CONF_DIRECTORY_SELECTED}) {
                Object value = old.get(key);
                if (value == null) restore.remove(key);
                else if (value instanceof Boolean) restore.putBoolean(key, (Boolean) value);
                else if (value instanceof Integer) restore.putInt(key, (Integer) value);
                else restore.putString(key, (String) value);
            }
            test.runOnMainSync(() -> assertTrue(restore.commit()));
            app.stopService(new Intent(app, AtomSpectraService.class));
            test.waitForIdleSync();
            Thread.setDefaultUncaughtExceptionHandler(previous);
            if (tail == Tail.DIRECT) discardDocument(file, recovered, directSeries);
        }
    }

    @Test public void ambiguousAppendOnlyCopyIsRefusedAndOriginalStaysIntact() throws Exception {
        exercise(android.R.string.cancel, Tail.BAD_APPEND_ONLY);
    }

    @Test public void tornLiveSaturationCannotOfferRepairAfterHomeRecreation() throws Exception {
        exercise(android.R.string.cancel, Tail.BAD_LIVE);
    }

    @Test public void cancelKeepsInterruptedOriginal() throws Exception { exercise(android.R.string.cancel); }
    @Test public void inspectUnconfirmedTailWithoutRepair() throws Exception { exercise(R.string.spg_recovery_view); }
    @Test public void repairOpensCompletedCopyAfterRecreation() throws Exception { exercise(R.string.spg_recovery_copy); }
    @Test public void documentRecoveryCopiesCompletedRecordingAndPreservesOriginal() throws Exception {
        exercise(R.string.spg_recovery_copy, Tail.DIRECT);
    }

    private View focusedRecoveryDialog(File source) {
        for (View root : WindowInspector.getGlobalWindowViews()) {
            TextView message = root.findViewById(android.R.id.message);
            if (root.hasWindowFocus() && message != null &&
                    message.getText().toString().contains(source.getName()) &&
                    find(root, app.getString(R.string.spg_recovery_view)) != null) return root;
        }
        return null;
    }

    @Test public void occupiedRecoveryTargetRemainsIntactWhenBusySourceFailsAndRetrySucceeds() throws Exception {
        retryRecovery(Fault.BUSY);
    }

    @Test public void missingRecoverySourceFailsWithoutResidueAndSucceedsAfterRestore() throws Exception {
        retryRecovery(Fault.MISSING);
    }

    @Test public void recoveryPublishConflictPreservesForeignLinkAndAllowsRetry() throws Exception {
        retryRecovery(Fault.CONFLICT);
    }

    @Test public void sourceDamagedAfterPromptFailsWithoutResidueAndSucceedsAfterRestore() throws Exception {
        retryRecovery(Fault.DAMAGED);
    }

    private enum Fault { BUSY, MISSING, CONFLICT, DAMAGED }

    private void retryRecovery(Fault fault) throws Exception {
        assertNull("Clean emulator required", PrefHelper.getWorkingDir(app, false));
        data.clear();
        Map<String, ?> old = prefs.getAll();
        File file = interrupted(Tail.OPEN);
        File dir = file.getParentFile();
        byte[] sourceBytes = Files.readAllBytes(file.toPath());
        // The original already occupies the base name. Occupy the first alternative too.
        String base = SpectrogramName.recovery(file.getName(), file.lastModified());
        String prefix = base.substring(0, base.lastIndexOf('.')) + " (";
        File neighbour = new File(dir, SpectrogramName.available(base,
                java.util.Collections.singleton(file.getName())));
        File conflict = new File(dir, SpectrogramName.available(base,
                new HashSet<>(java.util.Arrays.asList(file.getName(), neighbour.getName()))));
        long sourceTime = file.lastModified();
        String missingPath = new File(dir, java.util.UUID.randomUUID().toString()).getPath();
        boolean linkCreated = false;
        assertFalse("Neighbour must be created by this test", neighbour.exists());
        byte[] neighbourBytes = {11, 13, 17, 19, 23, 29, 31, 37};
        Files.write(neighbour.toPath(), neighbourBytes);

        Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Instrumentation.ActivityMonitor system = new Instrumentation.ActivityMonitor() {
            @Override public Instrumentation.ActivityResult onStartActivity(Intent intent) {
                if ("android.content.pm.action.REQUEST_PERMISSIONS".equals(intent.getAction()) ||
                        Intent.ACTION_OPEN_DOCUMENT_TREE.equals(intent.getAction()))
                    return new Instrumentation.ActivityResult(Activity.RESULT_CANCELED, new Intent());
                return null;
            }
        };
        test.addMonitor(system);
        prefs.edit().putBoolean(CONF_CHECK_POWER, false).putBoolean(CONF_PERMISSIONS_REQUESTED, true)
                .putBoolean(CONF_ADD_GPS_TO_FILES, false).putBoolean(CONF_DEVICE_REMEMBER, true)
                .putInt(CONF_DEVICE_MODE, DeviceChoice.MODE_OFFLINE)
                .putString(CONF_DIRECTORY_SELECTED, SpectrogramTestDocuments.TREE.toString()).commit();

        SharedPreferences origins = app.getSharedPreferences("aswf-native", 0);
        AtomicReference<String> abandonedName = new AtomicReference<>();
        SharedPreferences.OnSharedPreferenceChangeListener watcher = null;
        RandomAccessFile lockFile = null;
        FileLock held = null;
        File recovered = null;
        try (ActivityScenario<AtomSpectra> screen = ActivityScenario.launch(AtomSpectra.class)) {
            try {
                action(file, R.string.spg_recovery_copy, false, false);
                final AtomicReference<View> firstDialog = new AtomicReference<>();
                test.runOnMainSync(() -> firstDialog.set(focusedRecoveryDialog(file)));
                assertNotNull("Recovery dialog must be visible before the fault", firstDialog.get());

                if (fault == Fault.BUSY) {
                    lockFile = new RandomAccessFile(file, "rw");
                    held = lockFile.getChannel().lock(1L << 62, 1, false);
                    assertTrue("Source lock must be held", held.isValid());
                } else if (fault == Fault.MISSING) {
                    Files.delete(file.toPath());
                } else if (fault == Fault.CONFLICT) {
                    // exists() follows links, but exclusive creation must see this occupied name.
                    android.system.Os.symlink(missingPath, conflict.getPath());
                    linkCreated = true;
                } else {
                    Files.write(file.toPath(), new byte[0]);
                }
                // createRecoveryStage reserves its output in aswf-native before trying the source lock.
                // Waiting for that reservation to disappear proves the failed attempt has finished,
                // without sleeping or letting the retry race it.
                final Set<String> beforeOrigins = new HashSet<>(origins.getAll().keySet());
                watcher = (shared, key) -> {
                    if (key != null && key.startsWith(prefix) && !beforeOrigins.contains(key))
                        abandonedName.compareAndSet(null, key);
                };
                origins.registerOnSharedPreferenceChangeListener(watcher);

                action(file, R.string.spg_recovery_copy, true, false);
                await(fault + " must abandon its stage and close the dialog", () -> {
                    String name = abandonedName.get();
                    if (name == null || origins.contains(name)) return false;
                    if (new File(dir, name + SpectrogramCatalog.STAGING).exists()) return false;
                    for (View root : WindowInspector.getGlobalWindowViews())
                        if (root == firstDialog.get() &&
                                find(root, app.getString(R.string.spg_recovery_copy)) != null) return false;
                    return true;
                });
                String abandoned = abandonedName.get();
                assertFalse("Failed recovery must not publish its target", new File(dir, abandoned).exists());
                assertFalse("Failed recovery left a staging file",
                        new File(dir, abandoned + SpectrogramCatalog.STAGING).exists());
                test.runOnMainSync(() -> {
                    assertNull("Failed recovery must not open a viewer", viewer());
                    assertNull("Failed recovery must not install an archive", data.archive());
                });
                if (fault == Fault.MISSING) {
                    assertFalse(file.exists());
                    assertTrue(app.getSharedPreferences("pending-aswf", 0).contains(file.getName()));
                    Files.write(file.toPath(), sourceBytes, java.nio.file.StandardOpenOption.CREATE_NEW);
                    assertTrue(file.setLastModified(sourceTime));
                } else if (fault == Fault.CONFLICT) {
                    assertEquals(conflict.getName(), abandoned);
                    assertEquals(missingPath, android.system.Os.readlink(conflict.getPath()));
                    Files.delete(conflict.toPath());
                    linkCreated = false;
                } else if (fault == Fault.DAMAGED) {
                    assertEquals("Damaged source must remain unchanged", 0, file.length());
                    Files.write(file.toPath(), sourceBytes);
                    assertTrue(file.setLastModified(sourceTime));
                }
                assertTrue("Failed recovery must keep the source interrupted",
                        SpectrogramStorage.interrupted(app).contains(file));
                assertArrayEquals("Failed recovery changed the source", sourceBytes, Files.readAllBytes(file.toPath()));
                assertArrayEquals("Failed recovery changed the occupied neighbour",
                        neighbourBytes, Files.readAllBytes(neighbour.toPath()));

                origins.unregisterOnSharedPreferenceChangeListener(watcher);
                watcher = null;
                if (fault == Fault.BUSY) {
                    assertTrue("Source lock must still be held", held.isValid());
                    held.release();
                    held = null;
                    lockFile.close();
                    lockFile = null;
                }

                screen.recreate();
                action(file, R.string.spg_recovery_copy, true, false);
                await("Recovered archive rendered after retry", () -> {
                    AtomSpectraSpectrogram a = viewer();
                    if (a == null) return false;
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    return plot != null && plot.getSnapshot() != null && plot.getSnapshot().totalRows() == 259;
                });
                recovered = data.archive().tail().file;
                assertNotNull("Recovered tail must exist", recovered);
                assertNotEquals("Recovery must create a copy", file, recovered);
                assertNotEquals("Recovery must not reuse the occupied neighbour", neighbour, recovered);
                assertTrue("Recovered copy must be a file", recovered.isFile());
                assertTrue("Occupied neighbour must remain a file", neighbour.isFile());
                assertFalse("Recovered source must leave the interrupted queue",
                        SpectrogramStorage.interrupted(app).contains(file));
                assertTrue("Recovered source must be retired in the catalog",
                        SpectrogramCatalog.alreadyRecovered(app, file));
                try (aswf8.AswfReader reader = aswf8.AswfReader.openLive(recovered.getPath())) {
                    assertTrue("Retry must produce a complete copy", reader.isComplete());
                    assertEquals(259, reader.rowCount());
                    assertEquals(259, reader.readRow(258).counts[10]);
                }
                assertArrayEquals("Retry changed the source", sourceBytes, Files.readAllBytes(file.toPath()));
                assertArrayEquals("Retry changed the occupied neighbour",
                        neighbourBytes, Files.readAllBytes(neighbour.toPath()));
            } finally {
                if (watcher != null) origins.unregisterOnSharedPreferenceChangeListener(watcher);
                if (held != null && held.isValid()) held.release();
                if (lockFile != null) lockFile.close();
                test.runOnMainSync(() -> {
                    Activity a = viewer();
                    if (a != null) a.finish();
                });
                test.waitForIdleSync();
            }
        } finally {
            test.removeMonitor(system);
            File archived = recovered;
            if (linkCreated) Files.deleteIfExists(conflict.toPath());
            if (archived == null && data.archive() != null && data.archive().tail() != null
                    && data.archive().tail().file.getName().startsWith(prefix))
                archived = data.archive().tail().file;
            String abandoned = abandonedName.get();
            File abandonedTarget = abandoned == null ? null : new File(dir, abandoned);
            data.clear();
            for (File temp : new File[]{archived, abandonedTarget, neighbour, file}) {
                if (temp != null) {
                    Files.deleteIfExists(temp.toPath());
                    Files.deleteIfExists(new File(temp.getPath() + SpectrogramCatalog.STAGING).toPath());
                }
            }
            SharedPreferences.Editor pending = app.getSharedPreferences("pending-aswf", 0).edit();
            for (File temp : new File[]{file, archived, abandonedTarget})
                if (temp != null) pending.remove(temp.getName());
            assertTrue(pending.commit());
            SharedPreferences.Editor originCleanup = origins.edit();
            for (File temp : new File[]{file, archived, abandonedTarget})
                if (temp != null) originCleanup.remove(temp.getName());
            originCleanup.apply();
            SharedPreferences.Editor restore = prefs.edit();
            for (String key : new String[]{CONF_CHECK_POWER, CONF_PERMISSIONS_REQUESTED, CONF_ADD_GPS_TO_FILES,
                    CONF_DEVICE_REMEMBER, CONF_DEVICE_MODE, CONF_DIRECTORY_SELECTED}) {
                Object value = old.get(key);
                if (value == null) restore.remove(key);
                else if (value instanceof Boolean) restore.putBoolean(key, (Boolean) value);
                else if (value instanceof Integer) restore.putInt(key, (Integer) value);
                else restore.putString(key, (String) value);
            }
            test.runOnMainSync(() -> assertTrue(restore.commit()));
            app.stopService(new Intent(app, AtomSpectraService.class));
            test.waitForIdleSync();
            Thread.setDefaultUncaughtExceptionHandler(previous);
        }
    }
}
