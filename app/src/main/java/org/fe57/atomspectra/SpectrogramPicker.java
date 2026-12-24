package org.fe57.atomspectra;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.provider.DocumentsContract;
import android.widget.Toast;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import static android.provider.DocumentsContract.Document.*;

final class SpectrogramPicker {
    static final int TREE_REQUEST = 8316;
    private static final String STATE = "spgPicker";
    interface Callback {
        void open(List<Uri> files);
    }
    private static final class Entry {
        final String id, name;
        final boolean directory;
        final Uri uri;
        Entry(Uri tree, String id, String name, boolean directory) {
            this.id = id;
            this.name = name;
            this.directory = directory;
            uri = "file".equals(tree.getScheme()) ? Uri.fromFile(new File(id))
                    : DocumentsContract.buildDocumentUriUsingTree(tree, id);
        }
    }

    private final Activity activity;
    private final Callback callback;
    private final ArrayList<String> path = new ArrayList<>();
    private final LinkedHashSet<Uri> selected = new LinkedHashSet<>();
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private String query = "";
    private Uri tree;
    private AlertDialog dialog;
    private Future<?> task;
    private CancellationSignal signal;
    private int generation;
    private boolean destroyed, choosing, active = true;

    SpectrogramPicker(Activity activity, Callback callback) {
        this.activity = activity;
        this.callback = callback;
    }

    static boolean matches(String name) {
        if (name == null) return false;
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".aswf") || lower.endsWith(".txt");
    }

    void show() {
        String working = PrefHelper.getWorkingDir(activity, false);
        if (working != null) {
            try {
                setTree(working.startsWith("/") ? Uri.fromFile(new File(working)) : Uri.parse(working));
                return;
            } catch (RuntimeException ignored) { }
        }
        showDeviceFiles();
    }

    void showDeviceFiles() {
        tree = Uri.EMPTY;
        path.clear();
        path.add("");
        display();
    }

    private void setTree(Uri uri) {
        String root = "file".equals(uri.getScheme()) ? uri.getPath() : DocumentsContract.getTreeDocumentId(uri);
        query = "";
        tree = uri;
        path.clear();
        path.add(root);
        display();
    }

    private void chooseTree() {
        try {
            choosing = true;
            activity.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                            | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION), TREE_REQUEST);
        } catch (RuntimeException e) {
            choosing = false;
            Toast.makeText(activity, R.string.spg_picker_unavailable, Toast.LENGTH_LONG).show();
        }
    }

    void onTreeResult(int result, Intent data) {
        choosing = false;
        if (result != Activity.RESULT_OK || data == null || data.getData() == null) {
            if (tree != null) display();
            else active = false;
            return;
        }
        try {
            setTree(data.getData());
        } catch (RuntimeException e) {
            Toast.makeText(activity, R.string.spg_picker_unavailable, Toast.LENGTH_LONG).show();
        }
    }

    void save(Bundle out) {
        if (!active) return;
        Bundle state = new Bundle();
        state.putString("query", query);
        state.putBoolean("choosing", choosing);
        if (tree != null) state.putString("tree", tree.toString());
        state.putStringArrayList("path", new ArrayList<>(path));
        ArrayList<String> files = new ArrayList<>();
        for (Uri uri : selected) files.add(uri.toString());
        state.putStringArrayList("files", files);
        out.putBundle(STATE, state);
    }

    static SpectrogramPicker restore(Activity activity, Bundle saved, Callback callback) {
        if (saved == null || !saved.containsKey(STATE)) return null;
        Bundle state = saved.getBundle(STATE);
        if (state == null) return null;
        SpectrogramPicker picker = new SpectrogramPicker(activity, callback);
        picker.query = state.getString("query", "");
        String tree = state.getString("tree");
        if (tree != null) picker.tree = Uri.parse(tree);
        ArrayList<String> path = state.getStringArrayList("path");
        if (path != null) picker.path.addAll(path);
        ArrayList<String> files = state.getStringArrayList("files");
        if (files != null) for (String file : files) picker.selected.add(Uri.parse(file));
        picker.choosing = state.getBoolean("choosing");
        if (!picker.choosing && picker.tree != null && !picker.path.isEmpty()) picker.display();
        return picker;
    }

    private void cancelQuery() {
        generation++;
        if (signal != null) signal.cancel();
        if (task != null) task.cancel(true);
        signal = null;
        task = null;
    }

    void destroy() {
        destroyed = true;
        cancelQuery();
        executor.shutdownNow();
        if (dialog != null) dialog.dismiss();
        dialog = null;
    }

    private void display() {
        if (destroyed || tree == null || path.isEmpty()) return;
        cancelQuery();
        final int request = generation;
        final Uri currentTree = tree;
        final boolean root = path.size() == 1;
        final String parent = path.get(path.size() - 1);
        final CancellationSignal cancellation = new CancellationSignal();
        signal = cancellation;
        task = executor.submit(() -> {
            ArrayList<Entry> entries = new ArrayList<>();
            boolean failed = false;
            try {
                if ("file".equals(currentTree.getScheme())) {
                    // Android 5–7 stores the working folder as a filesystem path.
                    File[] children = new File(parent).listFiles();
                    if (children == null) throw new IllegalStateException();
                    for (File child : children) {
                        cancellation.throwIfCanceled();
                        boolean dir = child.isDirectory();
                        if (dir || (child.isFile() && matches(child.getName())))
                            entries.add(new Entry(currentTree, child.getPath(), child.getName(), dir));
                    }
                } else if (!Uri.EMPTY.equals(currentTree)) {
                    Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(currentTree, parent);
                    String[] columns = {COLUMN_DOCUMENT_ID, COLUMN_MIME_TYPE, COLUMN_DISPLAY_NAME};
                    try (Cursor cursor = activity.getContentResolver().query(children, columns, null, null, null, cancellation)) {
                        if (cursor == null) throw new IllegalStateException();
                        int idColumn = cursor.getColumnIndexOrThrow(COLUMN_DOCUMENT_ID);
                        int typeColumn = cursor.getColumnIndexOrThrow(COLUMN_MIME_TYPE);
                        int nameColumn = cursor.getColumnIndexOrThrow(COLUMN_DISPLAY_NAME);
                        while (cursor.moveToNext()) {
                            cancellation.throwIfCanceled();
                            String id = cursor.getString(idColumn);
                            boolean dir = MIME_TYPE_DIR.equals(cursor.getString(typeColumn));
                            String name = cursor.getString(nameColumn);
                            if (id != null && (dir || matches(name)))
                                entries.add(new Entry(currentTree, id, name == null ? "" : name, dir));
                        }
                    }
                }
                if (root) {
                    for (File file : SpectrogramCatalog.localFiles(activity)) {
                        entries.add(new Entry(Uri.fromFile(file), file.getPath(),
                                activity.getString(R.string.spg_on_device, file.getName()), false));
                    }
                }
                Collections.sort(entries, (a, b) -> a.directory != b.directory
                        ? (a.directory ? -1 : 1) : a.name.compareToIgnoreCase(b.name));
            } catch (RuntimeException e) {
                failed = true;
            }
            final boolean error = failed;
            activity.runOnUiThread(() -> {
                if (destroyed || request != generation) return;
                if (error && !Uri.EMPTY.equals(currentTree)) {
                    Toast.makeText(activity, R.string.spg_picker_unavailable, Toast.LENGTH_LONG).show();
                    showDeviceFiles();
                } else if (Uri.EMPTY.equals(currentTree) && entries.isEmpty()) {
                    tree = null;
                    path.clear();
                    chooseTree();
                } else present(entries);
            });
        });
    }

    private void present(List<Entry> entries) {
        int offset = path.size() > 1 ? 1 : 0;
        String[] labels = new String[entries.size() + offset];
        if (offset != 0) labels[0] = "↑ " + activity.getString(R.string.spg_picker_up);
        for (int i = 0; i < entries.size(); i++) {
            Entry entry = entries.get(i);
            labels[i + offset] = entry.directory ? "▸ " + entry.name : entry.name;
        }
        AlertDialog.Builder builder = new AlertDialog.Builder(activity)
                .setTitle(R.string.ask_select_spectrogram)
                .setNegativeButton(android.R.string.cancel, (d, w) -> active = false)
                .setPositiveButton(activity.getString(R.string.spg_picker_open, selected.size()), (d, w) -> {
                    active = false;
                    if (!selected.isEmpty()) callback.open(new ArrayList<>(selected));
                })
                .setNeutralButton(R.string.spg_picker_folder, (d, w) -> chooseTree());
        if (labels.length == 0) {
            builder.setMessage(R.string.spg_picker_empty);
        } else {
            builder.setView(new SpectrogramSearch(activity, java.util.Arrays.asList(labels), true,
                    offset != 0, query, new SpectrogramSearch.Listener() {
                @Override public void query(String text) { query = text; }
                @Override public boolean checked(int i) {
                    return i >= offset && selected.contains(entries.get(i - offset).uri);
                }
                @Override public void choose(int index, boolean value) {
                    Entry entry = index < offset ? null : entries.get(index - offset);
                    if (entry == null || entry.directory) {
                        dialog.dismiss();
                        query = "";
                        if (entry == null) path.remove(path.size() - 1);
                        else path.add(entry.id);
                        display();
                    } else {
                        if (value) selected.add(entry.uri); else selected.remove(entry.uri);
                        android.widget.Button open = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
                        open.setText(activity.getString(R.string.spg_picker_open, selected.size()));
                        open.setEnabled(!selected.isEmpty());
                    }
                }
            }).view);
        }
        dialog = builder.create();
        dialog.setOnCancelListener(d -> active = false);
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(!selected.isEmpty());
    }
}
