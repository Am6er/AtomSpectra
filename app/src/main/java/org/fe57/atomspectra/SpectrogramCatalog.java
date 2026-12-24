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
    private static final String STAGING = ".recovering";

    static boolean alreadyRecovered(Context c, File original) {
        String series = id(c, original);
        return series != null && series.startsWith(ORIGINAL);
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("aswf-series", Context.MODE_PRIVATE);
    }

    private static File folder(Context c) { return new File(c.getFilesDir(), "spectrograms"); }

    static synchronized void initialize(Context c) {
        if (initialized) return;
        for (String id : prefs(c).getAll().keySet()) retained.addAll(files(c, id));
        for (File target : retained) {
            File staged = new File(target.getPath() + STAGING);
            if (!target.exists() && staged.exists() && !staged.renameTo(target))
                android.util.Log.w(LogTag.SPECTROGRAM_ACT, "Pending ASWF recovery rename");
        }
        // A crash between creating the file and recording its order must never destroy it.
        File[] entries = folder(c).listFiles();
        if (entries != null) {
            for (File file : entries) {
                if (file.getName().endsWith(".aswf.recovering")) {
                    File target = new File(folder(c), file.getName().substring(0, file.getName().length() - STAGING.length()));
                    if (!retained.contains(target)) SpectrogramStorage.discard(file);
                    continue;
                }
                if (!file.isFile() || !file.getName().endsWith(".aswf") || retained.contains(file)) continue;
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

    static List<File> files(Context c, String id) {
        List<File> result = new ArrayList<>();
        for (String name : prefs(c).getString(id, "").split("\n")) {
            if (!name.endsWith(".aswf") || !new File(name).getName().equals(name)) continue;
            result.add(new File(folder(c), name));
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
            if (!folder(c).equals(file.getParentFile()) || !file.getName().endsWith(".aswf")
                    || file.getName().contains("\n")) throw new IOException("Invalid archive path");
            if (text.length() > 0) text.append('\n');
            text.append(file.getName());
        }
        return text.toString();
    }

    static synchronized void register(Context c, File file, String id) throws IOException {
        initialize(c);
        List<File> parts = files(c, id);
        if (parts.contains(file)) return;
        parts.add(file);
        save(c, id, parts);
    }

    static synchronized void save(Context c, String id, List<File> parts) throws IOException {
        if (!prefs(c).edit().putString(id, names(c, parts)).commit()) throw new IOException("ASWF catalog");
        retained.addAll(parts);
    }

    static synchronized File replace(Context c, File original, File staged) throws IOException {
        String suffix = STAGING;
        String name = staged.getName();
        if (!name.endsWith(suffix) || !folder(c).equals(staged.getParentFile()))
            throw new IOException("Invalid recovery target");
        File copy = new File(folder(c), name.substring(0, name.length() - suffix.length()));
        if (copy.exists() || !staged.isFile()) throw new IOException("Recovery target unavailable");
        String id = id(c, original);
        SharedPreferences.Editor edit = prefs(c).edit();
        if (id == null) edit.putString(UUID.randomUUID().toString(), copy.getName());
        else {
            List<File> parts = files(c, id);
            parts.set(parts.indexOf(original), copy);
            edit.putString(id, names(c, parts)).putString(ORIGINAL + UUID.randomUUID(), original.getName());
        }
        // Persist the target first. Startup completes a rename interrupted by process death.
        if (!edit.commit()) throw new IOException("ASWF catalog");
        retained.add(copy);
        if (!staged.renameTo(copy)) {
            retained.add(staged);
            throw new IOException("Cannot publish recovered ASWF");
        }
        return copy;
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
                if (file.isFile() && !SpectrogramStorage.hasReceipt(c, file)) result.add(file);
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
            if (!SpectrogramStorage.nativeRecording(c, last.getName())) continue;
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
