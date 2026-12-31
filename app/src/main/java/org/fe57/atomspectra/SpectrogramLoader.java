package org.fe57.atomspectra;

import android.app.Activity;
import android.app.AlertDialog;
import android.net.Uri;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Stages imports off the UI thread. Only a finished window can replace the live model. */
final class SpectrogramLoader {
    private volatile Activity activity;
    private volatile boolean importing;
    private boolean detached;
    private Runnable deferred;
    private String order, message;
    private final AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
    private final String previous = model.getRecordingId();
    private final CancellationToken token = new CancellationToken();
    private final android.os.CancellationSignal documentQuery = new android.os.CancellationSignal();
    private final List<File> staged = new ArrayList<>();
    private final List<File> converted = new ArrayList<>();
    private AlertDialog dialog;
    private SpectrogramSheet importSheet;
    private ProgressBar importBar;
    private TextView importNote;
    private boolean importPhase, verifying;
    private long importRows, importTotal, lastImportUpdate;
    private Runnable done;
    private Runnable success;
    private SpectrogramArchive archive;
    private SpectrogramStorage.ReadLease lease;
    private boolean running;
    private long lastUpdate;

    interface WindowBudget { int rows(); }
    private final WindowBudget budget;

    SpectrogramLoader(Activity activity) {
        this(activity, AtomSpectraSpectrogramData::windowLimit);
    }

    SpectrogramLoader(Activity activity, WindowBudget budget) {
        this.activity = activity;
        this.budget = budget;
    }

    void openLocal(List<File> files, Runnable success, Runnable done) {
        lease = new SpectrogramStorage.ReadLease(files);
        List<Uri> uris = new ArrayList<>();
        for (File file : files) uris.add(Uri.fromFile(file));
        open(uris, success, done, true);
    }

    void open(List<Uri> uris, Runnable success, Runnable done) {
        List<File> local = new ArrayList<>();
        for (Uri uri : uris) {
            if (!"file".equals(uri.getScheme())) continue;
            File file = new File(uri.getPath());
            if (SpectrogramCatalog.retained(file)) local.add(file);
        }
        if (!local.isEmpty()) lease = new SpectrogramStorage.ReadLease(local);
        open(uris, success, done, false);
    }

    private void open(List<Uri> uris, Runnable success, Runnable done, boolean localSeries) {
        SpectrogramMemory.configure(activity);
        this.success = success;
        this.done = done;
        archive = new SpectrogramArchive();
        run(() -> {
            if (lease != null) lease.restore(activity, token);
            List<String> names = new ArrayList<>();
            for (Uri uri : uris) {
                token.check();
                SpectrogramMetadataCache.Document before = localSeries ? null :
                        SpectrogramMetadataCache.stat(activity, uri, documentQuery);
                token.check();
                String rawName = before != null && before.name != null ? before.name :
                        SpectrogramStorage.displayName(activity, uri);
                names.add(rawName);
                token.check();
                File recording = "file".equals(uri.getScheme()) ? new File(uri.getPath())
                        : SpectrogramDirect.selected(activity, uri);
                boolean direct = recording != null;
                File local = direct ? recording : SpectrogramStorage.copy(activity, uri, token,
                        n -> progress(R.string.spg_copying, n / 1024));
                if (!direct) staged.add(local);
                int version = SpectrogramReader.version(local);
                SpectrogramReader.Bounds verified = null;
                boolean legacy = version == 0;
                if (legacy) {
                    if (localSeries) throw new IOException("Expected an ASWF recording");
                    importing = true;
                    importProgress(false, 0, 0);
                    File temporary = SpectrogramStorage.conversionStage(activity);
                    staged.add(temporary);
                    verified = AtomTxtConverter.convert(local, temporary, token, new AtomTxtConverter.ConversionProgress() {
                        @Override public void converting(long rows) { importProgress(false, rows, 0); }
                        @Override public void verifying(long rows, long total) { importProgress(true, rows, total); }
                    });
                    token.check();
                    File dest = SpectrogramStorage.newConversion(activity, uri, rawName, local, temporary);
                    SpectrogramStorage.publishConversion(activity, temporary, dest);
                    staged.remove(temporary);
                    converted.add(dest);
                    staged.add(dest);
                    if (!direct && staged.remove(local)) SpectrogramStorage.discard(local);
                    local = dest;
                    version = 8;
                    activity.runOnUiThread(() -> {
                        if (token.isCancelled() || !running || !importPhase) return;
                        importPhase = false;
                        message = activity.getString(R.string.spectrogram_loading_dialog_title);
                        if (!detached) {
                            dismissDialogs();
                            showProgress();
                        }
                    });
                }
                progress(R.string.spg_checking, archive.parts.size() + 1);
                SpectrogramArchive.Part part = new SpectrogramArchive.Part(local, version, token,
                        n -> progress(R.string.spg_checking_row, n), verified, uris.size() == 1 || localSeries);
                part.displayName = rawName;
                part.owned = !direct && !legacy;
                archive.parts.add(part);
                if (before != null) {
                    SpectrogramMetadata h = part.header;
                    SpectrogramMetadataCache.opened(activity, before, legacy
                            ? new SpectrogramMetadata(3, h.title, h.time, part.count > 0) : h);
                }
            }
            // A local series can disappear between the catalog lookup and acquiring its lease.
            if (archive.parts.isEmpty()) throw new IOException(activity.getString(R.string.spg_changed));
            if (localSeries) {
                String id = SpectrogramCatalog.id(activity, archive.parts.get(0).file);
                if (id != null) archive.id = id;
            }
            if (!localSeries && archive.needsOrder()) {
                post(() -> {
                    order = android.text.TextUtils.join("\n", names);
                    showOrder();
                });
            } else display(localSeries);
        });
    }

    private void display(boolean ordered) throws IOException {
        archive.arrange(ordered);
        int limit = budget.rows();
        if (limit < 1) throw new IOException(activity.getString(R.string.spg_heap));
        android.util.DisplayMetrics metrics = activity.getResources().getDisplayMetrics();
        limit = Math.min(limit, SpectrogramMemory.window(metrics.widthPixels, metrics.heightPixels, 1));
        AtomSpectraSpectrogramData result = archive.window(0, limit, token,
                n -> progress(R.string.spectrogram_loading_dialog_message, n));
        token.check();
        result.prepareForOpen();
        post(() -> {
            if (AtomSpectraService.isRecording() || AtomSpectraService.isSpectrogramRecordingActive()
                    || SpectrogramRecorder.hasPendingWork()
                    || !previous.equals(model.getRecordingId())) {
                fail(new IOException(activity.getString(R.string.spg_changed)));
                return;
            }
            if (!converted.isEmpty()) {
                List<File> files = new ArrayList<>();
                // A mixed selection can contain external files and temporary SAF copies.
                // Only conversions belong to the app's private recording directory.
                for (SpectrogramArchive.Part part : archive.parts)
                    if (converted.contains(part.file)) files.add(part.file);
                try { SpectrogramCatalog.save(activity, archive.id, files); }
                catch (IOException e) { fail(e); return; }
            }
            model.replace(result, archive, 0);
            SpectrogramUIViewState.instance.onNewRecording(archive.id);
            SpectrogramUIViewState.instance.resetVerticalScroll(false);
            SpectrogramUIViewState.instance.setSbin(1, PrefHelper.getASSharedPreferences(activity));
            SpectrogramOverview.prepare(activity.getApplicationContext(), archive);
            staged.clear();
            for (File file : converted)
                SpectrogramStorage.publishLater(activity.getApplicationContext(), file, -1);
            java.util.Set<Integer> warnings = new java.util.LinkedHashSet<>();
            if (archive.incomplete) warnings.add(R.string.spg_partial);
            for (SpectrogramArchive.Part part : archive.parts) {
                if (part.bounds.duplicates) warnings.add(R.string.spg_duplicates);
                if (part.bounds.gaps) warnings.add(R.string.spg_gaps);
                if (part.bounds.inconsistent) warnings.add(R.string.spg_bad_times);
                if (part.bounds.rounded) warnings.add(R.string.spg_rounded);
            }
            StringBuilder message = new StringBuilder();
            for (int id : warnings) {
                if (message.length() != 0) message.append('\n');
                message.append(activity.getString(id));
            }
            ToastHelper.showToastAndLog(activity, LogTag.SPECTROGRAM_ACT,
                    message.length() == 0 ? activity.getString(R.string.spectrogram_load_success)
                            : message.toString());
            finish();
            success.run();
        });
    }

    private interface Job { void execute() throws IOException; }

    void detach() {
        detached = true;
        dismissDialogs();
        dialog = null;
        success = done = null;
    }

    void attach(Activity owner, Runnable success, Runnable done) {
        activity = owner;
        detached = false;
        this.success = success;
        this.done = done;
        if (deferred != null) {
            Runnable action = deferred;
            deferred = null;
            post(action);
        } else if (order != null) showOrder();
        else if (running && !token.isCancelled()) showProgress();
    }

    private void showOrder() {
        dialog = new AlertDialog.Builder(activity).setTitle(R.string.spg_order)
                .setMessage(activity.getString(R.string.spg_order_message, order))
                .setPositiveButton(android.R.string.ok, (d, w) -> run(() -> display(true)))
                .setNegativeButton(android.R.string.cancel, (d, w) -> cancel())
                .setOnCancelListener(d -> cancel()).show();
    }

    private String progressMessage(int id, long value) {
        String text = activity.getString(id, value);
        return importing ? text + "\n\n" + activity.getString(R.string.spg_import_close) : text;
    }

    private void showProgress() {
        if (importPhase) {
            showImportProgress();
            return;
        }
        dialog = new AlertDialog.Builder(activity).setTitle(R.string.spectrogram_loading_dialog_title)
                .setMessage(message)
                .setNegativeButton(android.R.string.cancel, (d, w) -> cancel())
                .setOnCancelListener(d -> cancel()).show();
    }

    private void dismissDialogs() {
        if (dialog != null) dialog.dismiss();
        if (importSheet != null) importSheet.dismiss();
        dialog = null;
        importSheet = null;
        importBar = null;
        importNote = null;
    }

    private void showImportProgress() {
        dismissDialogs();
        importSheet = new SpectrogramSheet(activity, R.string.water_import);
        importNote = importSheet.note("");
        importNote.setTextSize(14);
        importBar = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        importBar.setMax(1000);
        importSheet.add(importBar);
        importSheet.cancelButton();
        importSheet.setOnCancelListener(d -> cancel());
        updateImportProgress();
        importSheet.show();
    }

    private void updateImportProgress() {
        if (importNote == null || importBar == null) return;
        importNote.setText(verifying ? activity.getString(R.string.water_verify, importRows, importTotal)
                : activity.getString(R.string.water_convert, importRows));
        // The TXT row count is unknown until conversion completes.
        importBar.setIndeterminate(!verifying || importTotal <= 0);
        if (verifying && importTotal > 0) {
            importBar.setProgress(500 + (int)(500.0 * Math.min(importRows, importTotal) / importTotal));
        }
    }

    private void importProgress(boolean verify, long rows, long total) {
        long now = android.os.SystemClock.elapsedRealtime();
        if (rows != 0 && rows != total && now - lastImportUpdate < 150) return;
        lastImportUpdate = now;
        activity.runOnUiThread(() -> {
            if (token.isCancelled() || !running) return;
            boolean first = !importPhase;
            importPhase = true;
            verifying = verify;
            importRows = rows;
            importTotal = total;
            if (detached) return;
            if (first || importSheet == null || !importSheet.isShowing()) showImportProgress();
            else updateImportProgress();
        });
    }

    private void run(Job job) {
        running = true;
        order = null;
        message = progressMessage(R.string.spectrogram_loading_dialog_message, 0);
        new Thread(() -> {
            try { job.execute(); }
            catch (Exception e) { post(() -> fail(e)); }
        }, "ASWF-load").start();
        // Progress and completion are posted back to this UI thread. Start reading
        // while it builds the dialog, keeping Cancel available even on a slow import.
        showProgress();
    }

    private void post(Runnable action) {
        activity.runOnUiThread(() -> {
            if (detached) { deferred = action; return; }
            running = false;
            dismissDialogs();
            importPhase = false;
            if (token.isCancelled() || activity.isFinishing() || activity.isDestroyed()) finish();
            else action.run();
        });
    }

    private void progress(int id, long value) {
        long now = android.os.SystemClock.elapsedRealtime();
        if (value > 1 && now - lastUpdate < 150) return;
        lastUpdate = now;
        activity.runOnUiThread(() -> {
            if (token.isCancelled() || !running) return;
            if (importPhase) return;
            message = progressMessage(id, value);
            if (dialog != null && dialog.isShowing()) dialog.setMessage(message);
        });
    }

    void cancel() {
        token.cancel();
        documentQuery.cancel();
        dismissDialogs();
        if (!running) finish();
    }

    private void fail(Exception e) {
        AtomSpectraLog.error(activity, LogTag.SPECTROGRAM_ACT, "Cannot load spectrogram", e);
        ToastHelper.showToastOnly(activity, activity.getString(R.string.spectrogram_load_error, e.getMessage()));
        finish();
    }

    private void finish() {
        if (lease != null) lease.close();
        for (File file : staged) {
            if (converted.contains(file)) SpectrogramStorage.abandonConversion(activity, file);
            else SpectrogramStorage.discard(file);
        }
        staged.clear();
        if (done != null) done.run();
        done = null;
    }
}
