package org.fe57.atomspectra;

import android.app.Activity;
import android.app.AlertDialog;
import android.net.Uri;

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
    private final List<File> staged = new ArrayList<>();
    private final List<File> converted = new ArrayList<>();
    private AlertDialog dialog;
    private Runnable done;
    private Runnable success;
    private SpectrogramArchive archive;
    private SpectrogramStorage.ReadLease lease;
    private boolean running;
    private long lastUpdate;

    SpectrogramLoader(Activity activity) { this.activity = activity; }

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
                names.add(uri.getLastPathSegment());
                token.check();
                boolean direct = "file".equals(uri.getScheme());
                File local = direct ? new File(uri.getPath()) : SpectrogramStorage.copy(activity, uri, token,
                        n -> progress(R.string.spg_copying, n / 1024));
                if (!direct) staged.add(local);
                int version = SpectrogramReader.version(local);
                SpectrogramReader.Bounds verified = null;
                boolean legacy = version == 0;
                if (legacy) {
                    if (localSeries) throw new IOException("Expected an ASWF recording");
                    importing = true;
                    File dest = SpectrogramStorage.newConversion(activity);
                    progress(R.string.spg_converting, 0);
                    File temporary = new File(dest.getPath() + ".converting");
                    staged.add(temporary);
                    verified = AtomTxtConverter.convert(local, temporary, token, n -> progress(R.string.spg_converting, n));
                    token.check();
                    if (dest.exists() || !temporary.renameTo(dest)) throw new IOException("Cannot publish conversion");
                    staged.remove(temporary);
                    converted.add(dest);
                    staged.add(dest);
                    if (!direct && staged.remove(local)) SpectrogramStorage.discard(local);
                    local = dest;
                    version = 8;
                }
                progress(R.string.spg_checking, archive.parts.size() + 1);
                SpectrogramArchive.Part part = new SpectrogramArchive.Part(local, version, token,
                        n -> progress(R.string.spg_checking_row, n), verified, uris.size() == 1 || localSeries);
                part.owned = !direct && !legacy;
                archive.parts.add(part);
            }
            if (localSeries && !archive.parts.isEmpty()) {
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
        int limit = AtomSpectraSpectrogramData.windowLimit();
        if (limit < 1) throw new IOException(activity.getString(R.string.spg_heap));
        android.util.DisplayMetrics metrics = activity.getResources().getDisplayMetrics();
        limit = Math.min(limit, SpectrogramMemory.window(metrics.widthPixels, metrics.heightPixels, 1));
        AtomSpectraSpectrogramData result = archive.window(0, limit, token,
                n -> progress(R.string.spectrogram_loading_dialog_message, n));
        token.check();
        result.prepare(SpectrogramUIViewState.instance.getCbin(activity.getResources().getConfiguration().orientation), 1);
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
        if (dialog != null) dialog.dismiss();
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
        dialog = new AlertDialog.Builder(activity).setTitle(R.string.spectrogram_loading_dialog_title)
                .setMessage(message)
                .setNegativeButton(android.R.string.cancel, (d, w) -> cancel())
                .setOnCancelListener(d -> cancel()).show();
    }

    private void run(Job job) {
        running = true;
        order = null;
        message = progressMessage(R.string.spectrogram_loading_dialog_message, 0);
        showProgress();
        new Thread(() -> {
            try { job.execute(); }
            catch (Exception e) { post(() -> fail(e)); }
        }, "ASWF-load").start();
    }

    private void post(Runnable action) {
        activity.runOnUiThread(() -> {
            if (detached) { deferred = action; return; }
            running = false;
            if (dialog != null) dialog.dismiss();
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
            message = progressMessage(id, value);
            if (dialog != null && dialog.isShowing()) dialog.setMessage(message);
        });
    }

    void cancel() {
        token.cancel();
        if (dialog != null) dialog.dismiss();
        if (!running) finish();
    }

    private void fail(Exception e) {
        AtomSpectraLog.error(activity, LogTag.SPECTROGRAM_ACT, "Cannot load spectrogram", e);
        ToastHelper.showToastOnly(activity, activity.getString(R.string.spectrogram_load_error, e.getMessage()));
        finish();
    }

    private void finish() {
        if (lease != null) lease.close();
        for (File file : staged) SpectrogramStorage.discard(file);
        staged.clear();
        if (done != null) done.run();
        done = null;
    }
}
