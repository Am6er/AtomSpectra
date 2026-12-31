package org.fe57.atomspectra;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Intent;
import android.database.ContentObserver;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.text.Editable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextWatcher;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import static android.provider.DocumentsContract.Document.*;
import org.fe57.atomspectra.SpectrogramMetadataCache.Document;
import org.fe57.atomspectra.SpectrogramMetadataCache.Update;

final class SpectrogramPicker {
    static final int TREE_REQUEST = 8316;
    private static final String STATE = "spgPicker";
    interface Callback { void open(List<Uri> files); }

    // Two SAF trees can expose the same document. Use its provider identity for selection,
    // but keep the original tree URI because it carries the actual read grant.
    static Uri key(Uri uri) {
        return "content".equals(uri.getScheme())
                ? DocumentsContract.buildDocumentUri(uri.getAuthority(), DocumentsContract.getDocumentId(uri))
                : uri;
    }

    private static final class Selection {
        final Uri uri;
        final String name;
        Selection(Uri uri, String name) {
            this.uri = uri;
            this.name = name;
        }
    }

    private final class Entry {
        final String id, name;
        final boolean directory, device;
        final Uri uri, key;
        final Document document;
        SpectrogramName parsed;
        boolean resolved, timedRows;
        Entry(Uri tree, String id, String name, boolean directory, boolean device, long modified, long size) {
            this.id = id;
            this.name = name;
            this.directory = directory;
            this.device = device;
            uri = "file".equals(tree.getScheme()) ? Uri.fromFile(new File(id))
                    : DocumentsContract.buildDocumentUriUsingTree(tree, id);
            key = key(uri);
            parsed = SpectrogramName.parse(name, modified);
            document = directory ? null : new Document(uri, size, modified);
            resolved = directory;
        }

        boolean resolve(SpectrogramMetadata header, long modified) {
            SpectrogramName previous = parsed;
            boolean wasListed = listed();
            // A retry can observe a newer provider timestamp than the directory listing.
            SpectrogramName base = modified > 0 && modified != document.modified
                    ? SpectrogramName.parse(name, modified) : parsed;
            parsed = base.forList(header);
            resolved = true;
            timedRows = header.format == 3 && header.timedRows;
            return wasListed != listed() || listed() &&
                    (previous.time != parsed.time || !previous.title.equals(parsed.title));
        }

        boolean listed() {
            return directory || !name.toLowerCase(Locale.ROOT).endsWith(".txt") || resolved && timedRows;
        }
    }

    private final Activity activity;
    private final Callback callback;
    private final ArrayList<String> path = new ArrayList<>();
    private final LinkedHashMap<Uri, Selection> selected = new LinkedHashMap<>();
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    // A previous provider may ignore cancellation while blocked in read(). Keep browsing responsive.
    private final ExecutorService headers = Executors.newFixedThreadPool(2);
    private final ExecutorService previews = Executors.newSingleThreadExecutor();
    private final ArrayList<Entry> entries = new ArrayList<>(), visible = new ArrayList<>();
    private volatile String query = "";
    private Uri tree;
    private Dialog dialog;
    private Future<?> task, previewTask;
    private CancellationSignal signal;
    private int generation, previewGeneration, sort;
    private boolean destroyed, choosing, enumerating, active = true;
    private EditText search;
    private AlertDialog details, sortDialog;
    private boolean compact;
    private TextView location, sortButton, previewCaption, previewName, open;
    private View preview;
    private ListView list;
    private TextView empty;
    private Rows rows;
    private List<String> previewNames;
    private View loading;
    private boolean touching, scrolling, pendingFilter, finishedReading;
    // Directory and header results can join the next frame even when Android
    // has already scheduled a traversal for the dialog or the loading spinner.
    private final Handler results = androidx.core.os.HandlerCompat.createAsync(Looper.getMainLooper());
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable reload = () -> display(false, true);
    private ContentObserver observer;
    private final List<Uri> watched = new ArrayList<>();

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
            File local = SpectrogramStorage.localDirectory(working);
            Uri folder = local != null ? Uri.fromFile(local) : Uri.parse(working);
            try {
                setTree(folder);
            } catch (IllegalArgumentException invalidTree) {
                showDeviceFiles();
            }
        } else {
            showDeviceFiles();
        }
    }

    void showDeviceFiles() {
        dismissPopups();
        tree = Uri.EMPTY;
        path.clear();
        path.add("");
        display();
    }

    private void setTree(Uri uri) {
        String root;
        if ("content".equals(uri.getScheme())) {
            root = DocumentsContract.getTreeDocumentId(uri);
        } else {
            File local = SpectrogramStorage.localDirectory(uri.toString());
            if (local == null) throw new IllegalArgumentException("Invalid working folder");
            root = local.getPath();
        }
        query = "";
        tree = uri;
        path.clear();
        path.add(root);
        display();
    }

    private void chooseTree() {
        dismissPopups();
        try {
            cancelQuery();
            choosing = true;
            dialog.hide();
            activity.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                            | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION), TREE_REQUEST);
        } catch (RuntimeException e) {
            choosing = false;
            if (tree != null) display(); else cancel();
            Toast.makeText(activity, R.string.spg_picker_unavailable, Toast.LENGTH_LONG).show();
        }
    }

    void onTreeResult(int result, Intent data) {
        if (!active || destroyed) return;
        choosing = false;
        if (result != Activity.RESULT_OK || data == null || data.getData() == null) {
            if (tree != null) display(); else cancel();
            return;
        }
        try {
            setTree(data.getData());
        } catch (IllegalArgumentException e) {
            Toast.makeText(activity, R.string.spg_picker_unavailable, Toast.LENGTH_LONG).show();
            if (tree != null) display(); else cancel();
        }
    }

    void save(Bundle out) {
        if (!active) return;
        Bundle state = new Bundle();
        state.putString("query", query);
        state.putInt("sort", sort);
        state.putBoolean("choosing", choosing);
        if (details != null && details.isShowing()) state.putBoolean("details", true);
        if (sortDialog != null && sortDialog.isShowing()) state.putBoolean("sorting", true);
        if (tree != null) state.putString("tree", tree.toString());
        state.putStringArrayList("path", new ArrayList<>(path));
        ArrayList<String> files = new ArrayList<>(), names = new ArrayList<>();
        for (Selection item : selected.values()) {
            files.add(item.uri.toString());
            names.add(item.name);
        }
        state.putStringArrayList("files", files);
        state.putStringArrayList("names", names);
        out.putBundle(STATE, state);
    }

    static SpectrogramPicker restore(Activity activity, Bundle saved, Callback callback) {
        if (saved == null || !saved.containsKey(STATE)) return null;
        Bundle state = saved.getBundle(STATE);
        if (state == null) return null;
        SpectrogramPicker picker = new SpectrogramPicker(activity, callback);
        picker.query = state.getString("query", "");
        picker.sort = state.getInt("sort", 0);
        String tree = state.getString("tree");
        if (tree != null) picker.tree = Uri.parse(tree);
        ArrayList<String> path = state.getStringArrayList("path");
        if (path != null) picker.path.addAll(path);
        ArrayList<String> files = state.getStringArrayList("files");
        ArrayList<String> names = state.getStringArrayList("names");
        if (files != null) for (int i = 0; i < files.size(); i++) {
            Uri uri = Uri.parse(files.get(i));
            String name = names != null && i < names.size() ? names.get(i) : uri.getLastPathSegment();
            picker.selected.put(key(uri), new Selection(uri, name));
        }
        picker.choosing = state.getBoolean("choosing");
        if (!picker.choosing && picker.tree != null && !picker.path.isEmpty()) {
            picker.display();
            // The folder may have changed. Recompute proposed TXT names instead of
            // restoring a stale message, and update only the file details dialog.
            if (state.getBoolean("details")) picker.showPreview();
            else if (state.getBoolean("sorting")) picker.sortMenu();
        }
        return picker;
    }

    private void cancelQuery() {
        cancelQuery(false);
    }

    private void cancelQuery(boolean keepObserver) {
        generation++;
        main.removeCallbacks(reload);
        main.removeCallbacks(applyPending);
        pendingFilter = false;
        if (!keepObserver && observer != null) {
            activity.getContentResolver().unregisterContentObserver(observer);
            observer = null;
            watched.clear();
        }
        if (signal != null) signal.cancel();
        if (task != null) task.cancel(true);
        signal = null;
        task = null;
    }

    // A folder can disappear while the restored picker is already visible.
    // Its child dialogs must not survive the switch to a different folder.
    private void dismissPopups() {
        if (details != null) details.dismiss();
        if (sortDialog != null) sortDialog.dismiss();
        details = sortDialog = null;
    }

    void destroy() {
        destroyed = true;
        main.removeCallbacks(endTouch);
        dismissPopups();
        cancelQuery();
        previewGeneration++;
        if (previewTask != null) previewTask.cancel(true);
        executor.shutdownNow();
        headers.shutdownNow();
        previews.shutdownNow();
        if (dialog != null) dialog.dismiss();
        dialog = null;
        visible.clear();
        entries.clear();
    }

    private void display() {
        display(false, false);
    }

    private void display(boolean force, boolean keepPosition) {
        if (destroyed || tree == null || path.isEmpty()) return;
        cancelQuery(keepPosition);
        final int request = generation;
        final Uri currentTree = tree;
        final boolean root = path.size() == 1;
        final String parent = path.get(path.size() - 1);
        if ("content".equals(currentTree.getScheme()))
            observe(DocumentsContract.buildChildDocumentsUriUsingTree(currentTree, parent));
        final CancellationSignal cancellation = new CancellationSignal();
        signal = cancellation;
        task = executor.submit(() -> {
            ArrayList<Entry> result = new ArrayList<>();
            boolean failed = false;
            Uri notifications = null;
            try {
                if ("file".equals(currentTree.getScheme())) {
                    File[] children = new File(parent).listFiles();
                    if (children == null) throw new IllegalStateException();
                    for (File child : children) {
                        cancellation.throwIfCanceled();
                        boolean dir = child.isDirectory();
                        if (dir || (child.isFile() && matches(child.getName())))
                            result.add(new Entry(currentTree, child.getPath(), child.getName(), dir, false,
                                    child.lastModified(), dir ? -1 : child.length()));
                    }
                } else if (!Uri.EMPTY.equals(currentTree)) {
                    Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(currentTree, parent);
                    String[] columns = {COLUMN_DOCUMENT_ID, COLUMN_MIME_TYPE, COLUMN_DISPLAY_NAME, COLUMN_LAST_MODIFIED, COLUMN_SIZE};
                    try (Cursor cursor = activity.getContentResolver().query(children, columns, null, null, null, cancellation)) {
                        if (cursor == null) throw new IllegalStateException();
                        int idColumn = cursor.getColumnIndexOrThrow(COLUMN_DOCUMENT_ID);
                        int typeColumn = cursor.getColumnIndexOrThrow(COLUMN_MIME_TYPE);
                        int nameColumn = cursor.getColumnIndexOrThrow(COLUMN_DISPLAY_NAME);
                        int modifiedColumn = cursor.getColumnIndex(COLUMN_LAST_MODIFIED);
                        int sizeColumn = cursor.getColumnIndex(COLUMN_SIZE);
                        try { notifications = cursor.getNotificationUri(); }
                        catch (UnsupportedOperationException ignored) { /* Optional provider feature. */ }
                        while (cursor.moveToNext()) {
                            cancellation.throwIfCanceled();
                            String id = cursor.getString(idColumn);
                            boolean dir = MIME_TYPE_DIR.equals(cursor.getString(typeColumn));
                            String name = cursor.getString(nameColumn);
                            long modified = SpectrogramMetadataCache.number(cursor, modifiedColumn, 0);
                            if (id != null && (dir || matches(name)))
                                result.add(new Entry(currentTree, id, android.text.TextUtils.isEmpty(name)
                                        ? activity.getString(R.string.spg_ui_untitled) : name, dir, false, modified,
                                        SpectrogramMetadataCache.number(cursor, sizeColumn, -1)));
                        }
                    }
                }
                if (root) for (File file : SpectrogramCatalog.localFiles(activity))
                    result.add(new Entry(Uri.fromFile(file), file.getPath(), file.getName(), false, true,
                            file.lastModified(), file.length()));
            } catch (RuntimeException e) { failed = true; }
            if (cancellation.isCanceled()) return;
            List<Document> documents = new ArrayList<>();
            for (Entry entry : result) if (!entry.directory) documents.add(entry.document);
            Map<String, SpectrogramMetadata> cached = SpectrogramMetadataCache.lookup(activity, documents, force);
            for (Entry entry : result) if (!entry.directory) {
                SpectrogramMetadata header = cached.get(entry.document.key);
                if (header != null) entry.resolve(header, entry.document.modified);
            }
            final Uri watch = notifications;
            final boolean error = failed;
            results.post(() -> {
                if (destroyed || !active || choosing || request != generation) return;
                if (error && !Uri.EMPTY.equals(currentTree)) {
                    Toast.makeText(activity, R.string.spg_picker_unavailable, Toast.LENGTH_LONG).show();
                    showDeviceFiles();
                } else if (Uri.EMPTY.equals(currentTree) && result.isEmpty()) {
                    tree = null;
                    path.clear();
                    dialog.dismiss();
                    chooseTree();
                } else {
                    enumerating = false;
                    entries.clear();
                    entries.addAll(result);
                    refreshSelectedNames();
                    updateSelection();
                    // display() already cleared the list when navigating. If all
                    // entries still need TXT confirmation, there is nothing new
                    // to publish until the first header arrives.
                    boolean hasListed = false;
                    for (Entry entry : entries) if (entry.listed()) { hasListed = true; break; }
                    if (keepPosition) refreshRows(); else if (hasListed) filter();
                    if (watch != null) observe(watch);
                    // The visible rows may still belong to an earlier snapshot during a gesture.
                    Map<Uri, Entry> missing = new LinkedHashMap<>();
                    for (Entry entry : entries) if (!entry.resolved) missing.put(entry.key, entry);
                    if (missing.isEmpty()) {
                        finishReading();
                        return;
                    }
                    List<Entry> work = new ArrayList<>();
                    int first = Math.max(0, list.getFirstVisiblePosition());
                    for (int i = first; i < visible.size(); i++) {
                        Entry item = visible.get(i);
                        Entry current = item == null ? null : missing.remove(item.key);
                        if (current != null) work.add(current);
                    }
                    // Prioritize names matching the current search. Titles are
                    // unknown until read, so retain every other candidate too.
                    String needle = query.trim().toLowerCase(Locale.ROOT);
                    if (!needle.isEmpty()) {
                        java.util.Iterator<Entry> it = missing.values().iterator();
                        while (it.hasNext()) {
                            Entry entry = it.next();
                            if (entry.name.toLowerCase(Locale.ROOT).contains(needle)) {
                                work.add(entry);
                                it.remove();
                            }
                        }
                    }
                    work.addAll(missing.values());
                    task = headers.submit(() -> fill(work, cancellation));
                }
            });
        });
        // Enumerate in parallel with dialog inflation. The posted results run
        // on this same UI thread, after all controls have been initialized.
        ensureDialog();
        // show() also makes a previously hidden window visible after returning from SAF.
        dialog.show();
        if (!query.contentEquals(search.getText())) search.setText(query);
        updateHeader();
        if (!keepPosition) {
            entries.clear();
            filter();
            empty.setText(R.string.spg_ui_reading_folder);
        }
        finishedReading = false;
        enumerating = true;
        loading.setVisibility(View.VISIBLE);
        // A provider may replace a selected file with a directory under the same ID.
        // Do not open the old URI until this listing has been checked.
        updateSelection();
    }

    private void observe(Uri uri) {
        if (watched.contains(uri)) return;
        if (observer == null) observer = new ContentObserver(main) {
            @Override public void onChange(boolean self) {
                if (observer != this || destroyed || choosing) return;
                main.removeCallbacks(reload);
                main.postDelayed(reload, 350);
            }
        };
        try {
            activity.getContentResolver().registerContentObserver(uri, true, observer);
            watched.add(uri);
        } catch (RuntimeException ignored) { /* Optional, always enumerate again on open. */ }
    }

    // Worker-owned, scoped to a single directory. A nonmatching header
    // must not use up the immediate delivery for the current search.
    static final class FirstText {
        private String deliveredQuery;

        boolean deliverNow(String search, String name, SpectrogramMetadata header) {
            if (!header.timedRows || search.equals(deliveredQuery)
                    || !matchesQuery(name, header.title, search.trim().toLowerCase(Locale.ROOT))) return false;
            deliveredQuery = search;
            return true;
        }
    }

    // One queue per directory request. A timer delivers even an incomplete
    // batch if the provider blocks on the next document.
    private final class Headers implements Runnable {
        final CancellationSignal cancellation;
        private Map<Entry, Update> pending = new LinkedHashMap<>();
        private final FirstText first = new FirstText();

        Headers(CancellationSignal cancellation) { this.cancellation = cancellation; }

        synchronized void add(Entry entry, Update update) {
            pending.put(entry, update);
            if (first.deliverNow(query, entry.name, update.header)) {
                results.removeCallbacks(this);
                results.post(this);
            } else if (pending.size() == 1) results.postDelayed(this, 120);
        }

        @Override public void run() {
            if (cancellation.isCanceled()) return;
            Map<Entry, Update> changes;
            synchronized (this) {
                if (pending.isEmpty()) return;
                changes = pending;
                pending = new LinkedHashMap<>();
            }
            boolean changed = false;
            boolean wasReady = selectionReady();
            String needle = query.trim().toLowerCase(Locale.ROOT);
            for (Map.Entry<Entry, Update> change : changes.entrySet()) {
                Update result = change.getValue();
                Entry item = change.getKey();
                boolean matched = item.listed() && matchesQuery(item, needle);
                boolean updated = item.resolve(result.header, result.file.modified);
                changed |= updated && (matched || item.listed() && matchesQuery(item, needle));
            }
            if (refreshSelectedNames() || wasReady != selectionReady()) updateSelection();
            if (changed) refreshRows();
        }
    }

    private void fill(List<Entry> work, CancellationSignal cancellation) {
        Headers updates = new Headers(cancellation);
        List<Update> cacheBatch = new ArrayList<>();
        long last = SystemClock.uptimeMillis();
        for (Entry entry : work) {
            if (cancellation.isCanceled()) return;
            Update update = SpectrogramMetadataCache.read(activity, entry.document, cancellation);
            if (cancellation.isCanceled()) return;
            if (update != null) {
                updates.add(entry, update);
                cacheBatch.add(update);
            }
            if (cacheBatch.size() >= 64 || SystemClock.uptimeMillis() - last >= 120) {
                SpectrogramMetadataCache.store(activity, cacheBatch, cancellation);
                cacheBatch.clear();
                last = SystemClock.uptimeMillis();
            }
        }
        // Keep the first visible result independent of SQLite latency, but
        // signal completion only once the final cache transaction is finished.
        results.removeCallbacks(updates);
        results.post(updates);
        SpectrogramMetadataCache.store(activity, cacheBatch, cancellation);
        results.post(() -> {
            if (!cancellation.isCanceled()) finishReading();
        });
    }

    private void finishReading() {
        finishedReading = true;
        // A provider may list a selected TXT but fail to open it. Do not leave
        // an invisible check mark blocking the other files after a refresh.
        boolean removed = false;
        for (Entry entry : entries) {
            if (!entry.resolved && !entry.listed() && selected.remove(entry.key) != null) removed = true;
        }
        if (removed) {
            updateSelection();
            Toast.makeText(activity, R.string.spg_picker_unreadable_selection, Toast.LENGTH_LONG).show();
        }
        if (!pendingFilter) {
            loading.setVisibility(View.GONE);
            if (visible.isEmpty()) showEmpty();
        }
    }

    private final Runnable applyPending = () -> {
        if (pendingFilter && !touching && !scrolling) {
            pendingFilter = false;
            filter(true);
            if (finishedReading) loading.setVisibility(View.GONE);
        }
    };

    private void refreshRows() {
        pendingFilter = true;
        applyPending.run();
    }

    private final Runnable endTouch = () -> {
        touching = false;
        applyPending.run();
    };

    // Android can dispatch queued clicks after the picker is hidden for SAF or closed.
    private boolean acceptsInput() {
        // Through Android 9, Dialog.isShowing() stays true after hide().
        return dialog != null && !choosing && dialog.isShowing();
    }

    private View.OnClickListener pickerAction(Runnable action) {
        return v -> {
            if (acceptsInput()) action.run();
        };
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility") // Observe gestures only. ListView handles clicks.
    private void ensureDialog() {
        if (dialog != null) return;
        dialog = new Dialog(activity, android.R.style.Theme_Holo_NoActionBar);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setOnCancelListener(d -> cancel());
        dialog.setContentView(R.layout.spectrogram_picker);
        location = dialog.findViewById(R.id.pickerLocation);
        loading = dialog.findViewById(R.id.pickerLoading);
        dialog.findViewById(R.id.pickerRefresh).setOnClickListener(pickerAction(() -> display(true, true)));
        sortButton = dialog.findViewById(R.id.pickerSort);
        sortButton.setOnClickListener(pickerAction(this::sortMenu));
        search = dialog.findViewById(R.id.pickerSearch);
        View clear = dialog.findViewById(R.id.pickerClear);
        clear.setOnClickListener(pickerAction(() -> search.setText("")));
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                query = s.toString();
                clear.setVisibility(query.isEmpty() ? View.GONE : View.VISIBLE);
                filter();
            }
        });
        search.setText(query);
        search.setSelection(query.length());
        list = dialog.findViewById(R.id.pickerList);
        rows = new Rows();
        list.setAdapter(rows);
        list.setOnItemClickListener((parent, view, position, id) -> {
            if (!acceptsInput()) return;
            Entry entry = (Entry) view.getTag();
            // The parent row belongs to the folder where the gesture began.
            if (entry != null || path.equals(view.getTag(R.id.pickerList))) choose(entry);
        });
        list.setOnTouchListener((v, event) -> {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                main.removeCallbacks(endTouch);
                touching = true;
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                // A cancelled drag can end without an IDLE callback. A subsequent fling or
                // overscroll will report its own state before the delayed refresh.
                if (action == MotionEvent.ACTION_CANCEL) scrolling = false;
                // ListView may dispatch its click after ACTION_UP, while clearing the pressed state.
                main.postDelayed(endTouch, android.view.ViewConfiguration.getPressedStateDuration() + 16L);
            }
            return false;
        });
        list.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(AbsListView view, int state) {
                scrolling = state != SCROLL_STATE_IDLE;
                if (!scrolling) main.post(applyPending);
            }
            @Override public void onScroll(AbsListView v, int first, int count, int total) {}
        });
        empty = dialog.findViewById(R.id.pickerEmpty);
        preview = dialog.findViewById(R.id.pickerPreview);
        previewCaption = dialog.findViewById(R.id.pickerCaption);
        previewName = dialog.findViewById(R.id.pickerName);
        preview.setOnClickListener(pickerAction(this::showPreview));
        dialog.findViewById(R.id.pickerCancel).setOnClickListener(pickerAction(this::cancel));
        dialog.findViewById(R.id.pickerFolder).setOnClickListener(pickerAction(this::chooseTree));
        open = dialog.findViewById(R.id.pickerOpen);
        open.setOnClickListener(pickerAction(this::open));
        View header = dialog.findViewById(R.id.pickerHeader);
        dialog.findViewById(R.id.pickerContainer).addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob) -> {
            // Keep at least one selectable row above the keyboard in landscape.
            boolean shortWindow = b - t < 230 * v.getResources().getDisplayMetrics().density;
            if (shortWindow == compact) return;
            compact = shortWindow;
            header.setVisibility(compact ? View.GONE : View.VISIBLE);
            preview.setVisibility(compact || selected.isEmpty() ? View.GONE : View.VISIBLE);
            // The weighted list was measured with the old header and preview heights.
            // A visibility change during layout can leave it at zero until another resize.
            v.post(v::requestLayout);
        });
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0xff282828));
            window.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                    | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        }
    }

    private void updateHeader() {
        if (location == null) return;
        String value = path.isEmpty() ? "" : path.get(path.size() - 1);
        if (value.isEmpty()) value = activity.getString(R.string.spg_ui_device);
        else {
            int slash = value.lastIndexOf('/');
            if (slash < 0) slash = value.lastIndexOf(':');
            if (slash >= 0 && slash < value.length() - 1) value = value.substring(slash + 1);
        }
        location.setText(value);
        String label = activity.getString(sort < 2 ? R.string.spg_ui_sort_date : R.string.spg_ui_sort_name);
        sortButton.setText(activity.getString(R.string.spg_ui_sort_order, label, sort == 0 || sort == 3 ? "↓" : "↑"));
    }

    private void sortMenu() {
        String[] options = {activity.getString(R.string.spg_ui_date_new), activity.getString(R.string.spg_ui_date_old),
                activity.getString(R.string.spg_ui_name_asc), activity.getString(R.string.spg_ui_name_desc)};
        sortDialog = new AlertDialog.Builder(dialog.getContext()).setTitle(R.string.spg_ui_sort)
                .setSingleChoiceItems(options, sort, (d, which) -> {
                    if (!acceptsInput() || d != sortDialog || !sortDialog.isShowing()) return;
                    sort = which;
                    d.dismiss();
                    updateHeader();
                    filter();
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private void filter() {
        filter(false);
    }

    private boolean matchesQuery(Entry entry, String needle) {
        return matchesQuery(entry.name, entry.directory ? "" : entry.parsed.title, needle);
    }

    private static boolean matchesQuery(String name, String title, String needle) {
        return needle.isEmpty() || name.toLowerCase(Locale.ROOT).contains(needle)
                || title.toLowerCase(Locale.ROOT).contains(needle);
    }

    private void filter(boolean preserve) {
        if (rows == null) return;
        View top = preserve ? list.getChildAt(0) : null;
        Entry anchor = top == null ? null : (Entry) top.getTag();
        int offset = top == null ? 0 : top.getTop() - list.getPaddingTop();
        boolean atStart = list.getFirstVisiblePosition() == 0 && offset == 0;
        String needle = query.trim().toLowerCase(Locale.ROOT);
        visible.clear();
        for (Entry e : entries) {
            if (!e.listed()) continue;
            if (matchesQuery(e, needle)) visible.add(e);
        }
        Collections.sort(visible, (a, b) -> {
            if (a.directory != b.directory) return a.directory ? -1 : 1;
            int byName = a.directory ? a.name.compareToIgnoreCase(b.name) : a.parsed.title.compareToIgnoreCase(b.parsed.title);
            if (sort < 2 && !a.directory) {
                int byDate = Long.compare(b.parsed.time, a.parsed.time);
                if (byDate != 0) return sort == 0 ? byDate : -byDate;
            }
            if (byName != 0) return sort == 3 ? -byName : byName;
            return a.name.compareToIgnoreCase(b.name);
        });
        if (path.size() > 1) visible.add(0, null);
        rows.notifyDataSetChanged();
        if (!preserve) list.setSelection(0);
        else if (atStart) list.setSelectionFromTop(0, 0);
        else if (anchor != null) {
            for (int i = 0; i < visible.size(); i++) {
                Entry item = visible.get(i);
                if (item != null && item.key.equals(anchor.key)) {
                    list.setSelectionFromTop(i, offset);
                    break;
                }
            }
        }
        if (visible.isEmpty()) showEmpty();
        empty.setVisibility(visible.isEmpty() ? View.VISIBLE : View.GONE);
    }

    private void showEmpty() {
        empty.setText(!finishedReading ? R.string.spg_reading_headers :
                query.trim().isEmpty() ? R.string.spg_picker_empty : R.string.spg_no_matches);
    }

    private void choose(Entry e) {
        // A row may remain on screen until a gesture ends after a refresh.
        if (e != null) {
            for (Entry current : entries) if (current.key.equals(e.key)) {
                if (current.directory != e.directory || !current.listed()) return;
                e = current;
                break;
            }
            if (!entries.contains(e)) return;
        }
        if (e == null || e.directory) {
            query = "";
            if (e == null) path.remove(path.size() - 1); else path.add(e.id);
            display();
        } else {
            if (selected.remove(e.key) == null) {
                selected.put(e.key, new Selection(e.uri, e.name));
                // The tapped row can predate a directory refresh deferred until ACTION_UP.
                if (pendingFilter) refreshSelectedNames();
            }
            rows.notifyDataSetChanged();
            updateSelection();
        }
    }

    private final class Rows extends BaseAdapter {
        @Override public int getCount() { return visible.size(); }
        @Override public Entry getItem(int position) { return visible.get(position); }
        @Override public long getItemId(int position) { return position; }
        @Override public View getView(int position, View convert, ViewGroup parent) {
            Entry e = getItem(position);
            View row = convert == null ? dialog.getLayoutInflater().inflate(
                    R.layout.spectrogram_picker_row, parent, false) : convert;
            row.setTag(e);
            row.setTag(R.id.pickerList, e == null ? new ArrayList<>(path) : null);
            TextView name = row.findViewById(R.id.pickerTitle);
            TextView meta = row.findViewById(R.id.pickerDate);
            CheckBox check = row.findViewById(R.id.pickerChecked);
            String title = e == null ? "↑ " + activity.getString(R.string.spg_picker_up)
                    : e.directory ? "▸ " + e.name : e.parsed.title.isEmpty()
                    ? activity.getString(R.string.spg_ui_untitled) : e.parsed.title;
            name.setText(title);
            boolean file = e != null && !e.directory;
            meta.setVisibility(file ? View.VISIBLE : View.GONE);
            check.setVisibility(file ? View.VISIBLE : View.GONE);
            if (file) {
                String date = e.parsed.displayDate();
                String info = e.parsed.type + "  |  " + (date.isEmpty()
                        ? activity.getString(R.string.spg_ui_unknown_date) : date);
                if (e.device && !Uri.EMPTY.equals(tree)) info = activity.getString(R.string.spg_on_device, info);
                meta.setText(info);
                check.setChecked(selected.containsKey(e.key));
                row.setContentDescription(title + ", " + info + (check.isChecked()
                        ? ", " + activity.getString(R.string.spg_ui_selected_state) : ""));
            } else row.setContentDescription(title);
            return row;
        }
    }

    private boolean refreshSelectedNames() {
        if (selected.isEmpty()) return false;
        boolean renamed = false;
        for (Entry entry : entries) {
            Selection item = selected.get(entry.key);
            if (item != null && entry.resolved && (entry.directory || !entry.listed())) {
                selected.remove(entry.key);
                renamed = true;
            } else if (item != null && !entry.name.equals(item.name)) {
                // Keep the original tree grant and insertion order across provider renames.
                selected.put(entry.key, new Selection(item.uri, entry.name));
                renamed = true;
            }
        }
        return renamed;
    }

    private boolean hasTextSelection() {
        for (Selection item : selected.values())
            if (item.name.toLowerCase(Locale.ROOT).endsWith(".txt")) return true;
        return false;
    }

    private void updateSelection() {
        if (open == null) return;
        int n = selected.size();
        open.setText(activity.getString(R.string.spg_picker_open, n));
        boolean ready = n > 0 && selectionReady();
        open.setEnabled(ready);
        open.setTextColor(ready ? 0xfff2f2f2 : 0xff737373);
        preview.setVisibility(n == 0 || compact ? View.GONE : View.VISIBLE);
        previewNames = null;
        preview.setEnabled(false);
        int request = ++previewGeneration;
        if (previewTask != null) previewTask.cancel(true);
        if (details != null && details.isShowing()) {
            if (n == 0) details.dismiss();
            else {
                details.setTitle(activity.getString(R.string.spg_ui_selected, n));
                details.setMessage(selectionDetails());
            }
        }
        if (n == 0) return;
        previewCaption.setText(n == 1 ? activity.getString(R.string.spg_ui_filename)
                : activity.getString(R.string.spg_ui_selected, n));
        previewName.setText(R.string.spg_ui_preview_loading);
        if (!ready) return;
        ArrayList<Uri> uris = selectedUris();
        ArrayList<String> names = new ArrayList<>();
        for (Selection item : selected.values()) names.add(item.name);
        previewTask = previews.submit(() -> {
            List<String> result = null;
            try { result = SpectrogramStorage.preview(activity.getApplicationContext(), uris, names); }
            catch (IOException | RuntimeException ignored) {}
            final List<String> value = result;
            activity.runOnUiThread(() -> {
                if (destroyed || !active || choosing || request != previewGeneration) return;
                previewNames = value;
                if (details != null && details.isShowing()) details.setMessage(selectionDetails());
                preview.setEnabled(true);
                if (n == 1) {
                    boolean txt = names.get(0).toLowerCase(Locale.ROOT).endsWith(".txt");
                    previewCaption.setText(txt ? R.string.spg_ui_copy : R.string.spg_ui_filename);
                    if (value == null || value.isEmpty()) previewName.setText(R.string.spg_ui_preview_error);
                    else previewName.setText(value.get(0));
                } else previewName.setText(value == null ? R.string.spg_ui_preview_error : R.string.spg_ui_details);
            });
        });
    }

    private void appendName(SpannableStringBuilder text, int label, String name) {
        if (text.length() != 0) text.append("\n\n");
        int first = text.length();
        text.append(activity.getString(label));
        text.setSpan(new RelativeSizeSpan(.82f), first, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        text.setSpan(new ForegroundColorSpan(0xffbcbcbc), first, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        text.append('\n').append(name);
    }

    private CharSequence selectionDetails() {
        SpannableStringBuilder text = new SpannableStringBuilder();
        int i = 0;
        for (Selection item : selected.values()) {
            String name = item.name;
            appendName(text, R.string.spg_ui_source, name);
            if (name.toLowerCase(Locale.ROOT).endsWith(".txt") && previewNames != null && i < previewNames.size())
                appendName(text, R.string.spg_ui_copy_name, previewNames.get(i));
            i++;
        }
        return text;
    }

    private void showPreview() {
        if (selected.isEmpty()) return;
        details = new AlertDialog.Builder(dialog.getContext()).setTitle(activity.getString(R.string.spg_ui_selected, selected.size()))
                .setMessage(selectionDetails()).setPositiveButton(android.R.string.ok, null).show();
        TextView message = details.findViewById(android.R.id.message);
        if (message != null) message.setTextSize(16);
    }

    private void cancel() {
        active = false;
        destroy();
    }

    private ArrayList<Uri> selectedUris() {
        ArrayList<Uri> uris = new ArrayList<>();
        for (Selection item : selected.values()) uris.add(item.uri);
        return uris;
    }

    private void open() {
        if (selected.isEmpty() || !selectionReady()) return;
        cancel();
        callback.open(selectedUris());
    }

    private boolean selectionReady() {
        if (selected.isEmpty()) return true;
        if (enumerating && hasTextSelection()) return false;
        for (Entry entry : entries)
            if (selected.containsKey(entry.key) && (enumerating || !entry.listed())) return false;
        return true;
    }
}
