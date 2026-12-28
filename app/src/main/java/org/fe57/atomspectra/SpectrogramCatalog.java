package org.fe57.atomspectra;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** One ordered entry per series. The ASWF files remain independently readable and authoritative. */
final class SpectrogramCatalog {
    private static final Set<File> retained = new HashSet<>();
    private static boolean initialized;
    private static final String ORIGINAL = "recovered-original-";
    static final String STAGING = ".recovering";

    static boolean alreadyRecovered(Context c, File original) {
        String series = id(c, original);
        return series != null && series.startsWith(ORIGINAL);
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("aswf-series", Context.MODE_PRIVATE);
    }

    private static File folder(Context c) { return new File(c.getFilesDir(), "spectrograms"); }

    // Persist the detached entry together with the proposed target. A cold start can
    // then undo exactly this replacement if another file acquired the reserved name.
    private static final String PENDING = "pending-recovery/";

    private static final String CONFLICT = "occupied";

    static synchronized boolean recoveryConflict(Context c, File target) {
        return prefs(c).contains(PENDING + target.getName())
                || retained.contains(new File(target.getPath() + STAGING));
    }

    private static boolean publish(File staged, File target) throws IOException {
        // Private storage only. Reserve the destination atomically, never rename over
        // a pre-existing file (even an empty one). Android denies hard links to app data.
        java.io.FileDescriptor reservation;
        try {
            reservation = android.system.Os.open(target.getPath(), android.system.OsConstants.O_CREAT
                    | android.system.OsConstants.O_EXCL | android.system.OsConstants.O_WRONLY, 0600);
        } catch (android.system.ErrnoException e) {
            if (e.errno == android.system.OsConstants.EEXIST && !target.isDirectory()) return false;
            throw new IOException("Cannot publish recovered ASWF", e);
        }
        try {
            android.system.StructStat own = android.system.Os.fstat(reservation);
            android.system.StructStat current = android.system.Os.lstat(target.getPath());
            if (own.st_dev != current.st_dev || own.st_ino != current.st_ino || current.st_size != 0)
                return false;
            if (!staged.renameTo(target)) {
                current = android.system.Os.lstat(target.getPath());
                if (own.st_dev == current.st_dev && own.st_ino == current.st_ino && current.st_size == 0)
                    SpectrogramStorage.discard(target);
                throw new IOException("Cannot publish recovered ASWF");
            }
            return true;
        } catch (android.system.ErrnoException e) {
            throw new IOException("Cannot check recovery reservation", e);
        } finally {
            try { android.system.Os.close(reservation); }
            catch (android.system.ErrnoException e) {
                android.util.Log.w(LogTag.SPECTROGRAM_ACT, "Closing ASWF reservation", e);
            }
        }
    }

    private static void reconcile(Context c, String id) {
        SharedPreferences catalog = prefs(c);
        if (id.startsWith(PENDING)) {
            // A collision can be resolved before the other file was ever catalogued.
            if (CONFLICT.equals(catalog.getString(id, null))) {
                String name = id.substring(PENDING.length());
                if (name.equals(new File(name).getName()) && !new File(folder(c), name).exists())
                    catalog.edit().remove(id).apply();
            }
            return;
        }
        List<File> parts = files(c, id);
        for (int i = 0; i < parts.size(); i++) {
            File target = parts.get(i);
            if (!folder(c).equals(target.getParentFile())) continue;
            File staged = new File(target.getPath() + STAGING);
            String key = PENDING + target.getName();
            String detached = catalog.getString(key, null);
            if (CONFLICT.equals(detached)) continue;
            try {
                boolean stagedCopy = staged.isFile();
                boolean published = stagedCopy ? publish(staged, target)
                        : detached == null || target.isFile() && target.length() > 0
                        || SpectrogramStorage.hasReceipt(c, target);
                if (published) {
                    if (detached != null) catalog.edit().remove(key).apply();
                    continue;
                }
                // Another file took the target, or both names disappeared before publication.
                // In either case restore the previous order from the same journal entry.
                if (detached == null) {
                    // Legacy catalog: no association to an original. Keep both and hide this series.
                    retained.addAll(parts);
                    retained.add(staged);
                    continue;
                }
                SharedPreferences.Editor undo = catalog.edit();
                if (stagedCopy || target.exists()) undo.putString(key, CONFLICT);
                else undo.remove(key);
                if (detached.isEmpty()) {
                    undo.remove(id);
                } else {
                    List<File> original = files(c, detached);
                    if (original.size() != 1) throw new IOException("Missing recovery original");
                    parts.set(i, original.get(0));
                    undo.putString(id, names(c, parts)).remove(detached);
                    // Restore the prompt first. A crash here still leaves the journal for a retry.
                    SpectrogramStorage.restoreInterruptedOriginal(c, original.get(0));
                }
                if (undo.commit()) SpectrogramStorage.discard(staged);
                else retained.add(staged);
            } catch (IOException pending) {
                retained.addAll(parts);
                retained.add(staged);
                android.util.Log.w(LogTag.SPECTROGRAM_ACT, "Pending ASWF recovery", pending);
            }
        }
    }

    static synchronized void initialize(Context c) {
        if (initialized) return;
        for (String id : prefs(c).getAll().keySet()) reconcile(c, id);
        for (String id : prefs(c).getAll().keySet()) retained.addAll(files(c, id));
        // A crash between creating the file and recording its order must never destroy it.
        File[] entries = folder(c).listFiles();
        if (entries != null) {
            for (File file : entries) {
                if (file.getName().endsWith(".aswf.recovering")) {
                    File target = new File(folder(c), file.getName().substring(0, file.getName().length() - STAGING.length()));
                    if (!retained.contains(target) && !retained.contains(file)) SpectrogramStorage.discard(file);
                }
            }
            for (File file : entries) {
                if (!file.isFile() || !file.getName().endsWith(".aswf") || retained.contains(file)) continue;
                // A failed journal rollback hides the target from files(). Giving it
                // another owner here would make the next retry depend on key order.
                if (!retained.contains(new File(file.getPath() + STAGING)))
                    prefs(c).edit().putString(UUID.randomUUID().toString(), file.getName()).apply();
                retained.add(file);
            }
        }
        initialized = true;
    }

    static synchronized boolean retained(File file) { return retained.contains(file); }

    static synchronized void addNames(Set<String> names) {
        for (File file : retained) names.add(file.getName());
    }

    static synchronized List<File> files(Context c, String id) {
        if (id == null || id.startsWith(PENDING)) return Collections.emptyList();
        List<File> result = new ArrayList<>();
        for (String name : prefs(c).getString(id, "").split("\n")) {
            if (!name.endsWith(".aswf") || !new File(name).getName().equals(name)) continue;
            File file = SpectrogramDirect.resolve(c, new File(folder(c), name));
            if (retained.contains(new File(file.getPath() + STAGING)) && file.isFile())
                return Collections.emptyList();
            result.add(file);
        }
        return result;
    }

    static synchronized String id(Context c, File file) {
        initialize(c);
        for (String id : prefs(c).getAll().keySet()) if (files(c, id).contains(file)) return id;
        return null;
    }

    private static String names(Context c, List<File> parts) throws IOException {
        StringBuilder text = new StringBuilder();
        for (File file : parts) {
            if (!file.equals(SpectrogramDirect.resolve(c, new File(folder(c), file.getName())))
                    || !file.getName().endsWith(".aswf")
                    || file.getName().contains("\n")) throw new IOException("Invalid archive path");
            if (text.length() > 0) text.append('\n');
            text.append(file.getName());
        }
        return text.toString();
    }

    static synchronized void register(Context c, File file, String id) throws IOException {
        initialize(c);
        List<File> parts = files(c, id);
        if (parts.isEmpty() && !prefs(c).getString(id, "").isEmpty())
            throw new IOException("Unresolved ASWF history");
        if (parts.contains(file)) return;
        parts.add(file);
        save(c, id, parts);
    }

    static synchronized void save(Context c, String id, List<File> parts) throws IOException {
        SharedPreferences catalog = prefs(c);
        String previous = catalog.getString(id, null);
        if (!catalog.edit().putString(id, names(c, parts)).commit()) {
            // A null previous value removes a newly created series from the in-memory catalog.
            if (!catalog.edit().putString(id, previous).commit())
                throw new IOException("ASWF catalog rollback failed");
            throw new IOException("ASWF catalog");
        }
        retained.addAll(parts);
    }

    static File recoveryTarget(Context c, File staged) throws IOException {
        String suffix = STAGING;
        String name = staged.getName();
        if (!name.endsWith(suffix) || !folder(c).equals(staged.getParentFile()))
            throw new IOException("Invalid recovery target");
        return new File(folder(c), name.substring(0, name.length() - suffix.length()));
    }

    static synchronized File replaceTail(Context c, String series, List<File> expected, File staged)
            throws IOException {
        if (expected.isEmpty() || !files(c, series).equals(expected))
            throw new IOException("ASWF history changed");
        File original = expected.get(expected.size() - 1);
        if (!series.equals(replacementSeries(c, original))) throw new IOException("ASWF history changed");
        return replace(c, original, staged, series);
    }

    // A replacement must have one unambiguous position, regardless of preference key order.
    private static String replacementSeries(Context c, File original) throws IOException {
        initialize(c);
        String owner = null;
        for (String id : prefs(c).getAll().keySet()) {
            List<File> parts = files(c, id);
            int index = parts.indexOf(original);
            if (index < 0) continue;
            if (owner != null || index != parts.lastIndexOf(original)) throw new IOException("ASWF history changed");
            owner = id;
        }
        return owner;
    }

    static synchronized File replace(Context c, File original, File staged) throws IOException {
        return replace(c, original, staged, replacementSeries(c, original));
    }

    private static File replace(Context c, File original, File staged, String id) throws IOException {
        File copy = recoveryTarget(c, staged);
        if (copy.exists() || !staged.isFile()) throw new IOException("Recovery target unavailable");
        SharedPreferences catalog = prefs(c);
        SharedPreferences.Editor edit = catalog.edit();
        String key = PENDING + copy.getName();
        SharedPreferences.Editor rollback = catalog.edit().remove(key);
        if (id == null) {
            String created = UUID.randomUUID().toString();
            edit.putString(created, copy.getName()).putString(key, "");
            rollback.remove(created);
        } else {
            List<File> parts = files(c, id);
            parts.set(parts.indexOf(original), copy);
            String detached = ORIGINAL + UUID.randomUUID();
            edit.putString(id, names(c, parts)).putString(detached, original.getName())
                    .putString(key, detached);
            rollback.putString(id, catalog.getString(id, null)).remove(detached);
        }
        // Persist the target first. Startup completes a publication interrupted by process death.
        if (!edit.commit()) {
            // commit() can change memory before reporting a disk failure. If even the
            // rollback fails, keep the staged bytes for startup to reconcile with disk.
            if (!rollback.commit()) retained.add(staged);
            throw new IOException("ASWF catalog");
        }
        try {
            if (publish(staged, copy)) {
                retained.add(copy);
                catalog.edit().remove(key).apply();
                return copy;
            }
        } catch (IOException pending) {
            // Transient publication failure, e.g. a directory blocking the target.
            retained.add(copy);
            retained.add(staged);
            throw pending;
        }
        if (!rollback.putString(key, CONFLICT).commit()) retained.add(staged);
        throw new IOException("Recovery target unavailable");
    }

    static synchronized List<File> lastSeries(Context c, File last) {
        String id = id(c, last);
        if (id == null || id.startsWith(ORIGINAL)) return Collections.emptyList();
        List<File> parts = files(c, id);
        return !parts.isEmpty() && last.equals(parts.get(parts.size() - 1)) ? parts : Collections.emptyList();
    }

    static List<File> localFiles(Context c) {
        initialize(c);
        List<File> result = new ArrayList<>();
        for (String id : prefs(c).getAll().keySet()) {
            for (File file : files(c, id)) {
                if (folder(c).equals(file.getParentFile()) && file.isFile()
                        && !recoveryConflict(c, file) && !SpectrogramStorage.hasReceipt(c, file))
                    result.add(file);
            }
        }
        return result;
    }

    // Only the last part can be continued. Do not query a document provider under the catalog lock.
    static List<File> resumable(Context c, String identity) {
        initialize(c);
        List<File> result = new ArrayList<>();
        if (identity == null) return result;
        for (String id : prefs(c).getAll().keySet()) {
            if (id.startsWith(ORIGINAL)) continue;
            List<File> parts = files(c, id);
            if (parts.isEmpty()) continue;
            File last = parts.get(parts.size() - 1);
            if (recoveryConflict(c, last) || !SpectrogramStorage.nativeRecording(c, last.getName())) continue;
            if (SpectrogramStorage.canResume(c, parts, identity)) result.add(last);
        }
        Collections.sort(result, (a, b) -> Long.compare(
                SpectrogramName.parse(b.getName(), b.lastModified()).time,
                SpectrogramName.parse(a.getName(), a.lastModified()).time));
        return result;
    }

    static void showResume(Activity a, List<File> candidates) {
        if (candidates.isEmpty()) return;
        List<String> labels = new ArrayList<>();
        for (File file : candidates) {
            List<File> parts = lastSeries(a, file);
            labels.add(parts.size() < 2 ? file.getName() : a.getString(R.string.spg_series,
                    parts.get(0).getName(), parts.size()));
        }
        AlertDialog dialog = new AlertDialog.Builder(a).setTitle(R.string.spg_resume_menu)
                .setNegativeButton(android.R.string.cancel, null).create();
        dialog.setView(new SpectrogramSearch(a, labels, false, false, "", new SpectrogramSearch.Listener() {
            @Override public void query(String text) {}
            @Override public boolean checked(int i) { return false; }
            @Override public void choose(int i, boolean checked) {
                dialog.dismiss();
                new AlertDialog.Builder(a).setTitle(R.string.spg_continue_local).setMessage(labels.get(i))
                        .setPositiveButton(R.string.spg_continue_local,
                                (d, w) -> AtomSpectraService.requestResume(a, candidates.get(i)))
                        .setNegativeButton(android.R.string.cancel, null).show();
            }
        }).view);
        dialog.show();
    }
}
