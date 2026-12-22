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
    private final Activity activity;
    private final AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
    private final String previous = model.getRecordingId();
    private final CancellationToken token = new CancellationToken();
    private final List<File> staged = new ArrayList<>();
    private final List<File> converted = new ArrayList<>();
    private AlertDialog dialog;
    private Runnable done;
    private Runnable success;
    private SpectrogramArchive archive;
    private boolean running;
    private long lastUpdate;

    SpectrogramLoader(Activity activity) { this.activity = activity; }

    void open(List<Uri> uris, boolean importTxt, Runnable success, Runnable done) {
        this.success = success;
        this.done = done;
        archive = new SpectrogramArchive();
        run(() -> {
            for (Uri uri : uris) {
                token.check();
                File local = SpectrogramStorage.copy(activity, uri, token,
                        n -> progress(R.string.spg_copying, n / 1024));
                staged.add(local);
                int version = SpectrogramReader.version(local);
                SpectrogramReader.Bounds verified = null;
                boolean legacy = version == 0;
                if (legacy != importTxt)
                    throw new IOException(activity.getString(importTxt ? R.string.spg_expect_txt : R.string.spg_expect_aswf));
                if (legacy) {
                    File dest = SpectrogramStorage.newConversion(activity);
                    progress(R.string.spg_converting, 0);
                    verified = AtomTxtConverter.convert(local, dest, token, n -> progress(R.string.spg_converting, n));
                    converted.add(dest);
                    staged.add(dest);
                    SpectrogramStorage.discard(local);
                    staged.remove(local);
                    local = dest;
                    version = 8;
                }
                progress(R.string.spg_checking, archive.parts.size() + 1);
                archive.parts.add(new SpectrogramArchive.Part(local, version, token,
                        n -> progress(R.string.spg_checking_row, n), verified));
            }
            archive.sortAndCheck();
            int limit = AtomSpectraSpectrogramData.windowLimit();
            if (limit < 1) throw new IOException(activity.getString(R.string.spg_heap));
            // Keep room for two overlapping pages and their rendered bitmaps.
            if (archive.total > limit) limit = Math.min(limit, 8192);
            AtomSpectraSpectrogramData result = archive.window(0, limit, token,
                    n -> progress(R.string.spectrogram_loading_dialog_message, n));
            token.check();
            post(() -> {
                if (AtomSpectraService.isRecording() || AtomSpectraService.isSpectrogramRecordingActive()
                        || SpectrogramRecorder.hasPendingWork()
                        || !previous.equals(model.getRecordingId())) {
                    fail(new IOException(activity.getString(R.string.spg_changed)));
                    return;
                }
                model.replace(result, archive, 0);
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
        });
    }

    private interface Job { void execute() throws IOException; }

    private void run(Job job) {
        running = true;
        dialog = new AlertDialog.Builder(activity).setTitle(R.string.spectrogram_loading_dialog_title)
                .setMessage(activity.getString(R.string.spectrogram_loading_dialog_message, 0))
                .setNegativeButton(android.R.string.cancel, (d, w) -> cancel())
                .setOnCancelListener(d -> cancel()).show();
        new Thread(() -> {
            try { job.execute(); }
            catch (Exception e) { post(() -> fail(e)); }
        }, "ASWF-load").start();
    }

    private void post(Runnable action) {
        activity.runOnUiThread(() -> {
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
            if (!token.isCancelled() && dialog != null && dialog.isShowing())
                dialog.setMessage(activity.getString(id, value));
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
        for (File file : staged) SpectrogramStorage.discard(file);
        staged.clear();
        if (done != null) done.run();
        done = null;
    }
}
