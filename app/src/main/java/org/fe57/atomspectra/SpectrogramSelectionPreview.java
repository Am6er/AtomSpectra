package org.fe57.atomspectra;

import android.app.Activity;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Exact off-window preview. A late result must never replace a newer selection. */
final class SpectrogramSelectionPreview {
    // Serialize the preview, band readout and difference reference. A second consumer
    // of an in-flight interval will find the completed sum when its turn arrives.
    final ExecutorService worker = Executors.newSingleThreadExecutor();
    final SpectrogramSelectionSums sums = new SpectrogramSelectionSums();
    // Make completed data eligible for the upcoming traversal even if the
    // selection handles have already invalidated the plot for that frame.
    private final android.os.Handler results =
            androidx.core.os.HandlerCompat.createAsync(android.os.Looper.getMainLooper());
    private CancellationToken pending;
    private CancellationToken lifetime;
    private String previous;
    private Result completed;
    private final Read signalRead = new Read(), backgroundRead = new Read();

    // One rendered selection, independent of the worker's mutable signal/background slots.
    // Keep it across hide/show, but never reuse it for another opening of the same file.
    private static final class Result {
        final CancellationToken lifetime;
        final String key;
        final double[] back, front, energies;
        final int[] channels;
        final boolean incompatible;

        Result(CancellationToken lifetime, String key, double[] back, double[] front,
               double[] energies, int[] channels, boolean incompatible) {
            this.lifetime = lifetime;
            this.key = key;
            this.back = back;
            this.front = front;
            this.energies = energies;
            this.channels = channels;
            this.incompatible = incompatible;
        }

        void show(AtomSpectraSpectrogramPreviewView view) {
            view.setArchiveSpectra(back, front, energies, channels);
            if (incompatible) view.setReferenceUnavailable();
        }
    }

    // UI-thread ownership. Replacing the result does not have to interrupt the
    // worker while it is summing the unchanged half of a new selection.
    static final class Read {
        private CancellationToken lifetime, token;
        private long first, last;

        CancellationToken select(SpectrogramArchive source, SpectrogramArchive.Range range) {
            if (range == null) {
                cancel();
                return null;
            }
            if (token != null && lifetime == source.lifetime && first == range.first && last == range.last)
                return token;
            cancel();
            lifetime = source.lifetime;
            first = range.first;
            last = range.last;
            return token = new CancellationToken();
        }

        void cancel() {
            if (token != null) token.cancel();
            token = null;
        }
    }

    void cancel() {
        signalRead.cancel();
        backgroundRead.cancel();
        if (pending != null) pending.cancel();
        pending = null;
        lifetime = null;
        previous = null;
    }

    boolean loading() { return pending != null; }

    void close() { cancel(); completed = null; worker.shutdownNow(); }

    static double[] rates(SpectrogramRangeExporter.Sum sum, boolean hideLast) {
        if (sum == null) return null;
        int n = sum.counts.length;
        double[] result = new double[Math.min(AtomSpectraSpectrogramData.CHANNEL_COUNT, n)];
        for (int k = 0, i = 0; k < result.length; k++) {
            int end = (k + 1) * n / result.length;
            if (hideLast && n > 1 && end == n) end--;
            while (i < end) result[k] += sum.counts[i++];
            result[k] /= SpectrogramReader.seconds(sum.micros);
        }
        return result;
    }

    private boolean rejectInvalidArchive(Activity a, AtomSpectraSpectrogramPreviewView view,
                                         SpectrogramArchive source) {
        if (source.failure == null && !source.lifetime.isCancelled()) return false;
        cancel();
        completed = null;
        if (!a.isDestroyed()) {
            if (a instanceof AtomSpectraSpectrogram) ((AtomSpectraSpectrogram)a).updateExportButton();
            view.showStatus(a.getString(R.string.spg_preview_unavailable));
        }
        return true;
    }

    void load(Activity a, AtomSpectraSpectrogramPreviewView view, SpectrogramArchive source,
              SpectrogramArchive.Range fg, SpectrogramArchive.Range bg) {
        // An unchanged selection can outlive deferred verification or its archive.
        if (rejectInvalidArchive(a, view, source)) return;
        boolean hideLast = SpectrogramUIViewState.instance.hideLast;
        String key = key(fg) + "/" + key(bg) + "/" + hideLast;
        if (source.lifetime == lifetime && key.equals(previous)) return;
        if (pending != null) pending.cancel();
        CancellationToken readFg = signalRead.select(source, fg);
        CancellationToken readBg = backgroundRead.select(source, bg);
        lifetime = source.lifetime;
        previous = key;
        if (completed != null && completed.lifetime == lifetime && completed.key.equals(key)
                && !source.live && !a.isDestroyed()) {
            pending = null;
            completed.show(view);
            if (a instanceof AtomSpectraSpectrogram) ((AtomSpectraSpectrogram)a).updateExportButton();
            return;
        }
        if (completed != null && completed.lifetime != lifetime) completed = null;
        CancellationToken token = new CancellationToken();
        pending = token;
        if (a instanceof AtomSpectraSpectrogram) ((AtomSpectraSpectrogram)a).updateExportButton();
        view.postDelayed(() -> {
            if (token == pending && !a.isDestroyed())
                view.showUpdating(a.getString(R.string.spv_updating));
        }, 180);
        worker.execute(() -> {
            try {
                token.check();
                long total = sums.prepare(source, fg, bg);
                Runnable progress = new SpectrogramBlockSums.Progress() {
                    long processed;
                    int previousPercent;
                    long nextUpdate = android.os.SystemClock.uptimeMillis() + 100;
                    @Override public void advance(long rows) {
                        processed += rows;
                        int percent = (int) (processed * 100.0 / total);
                        if (percent == previousPercent || percent >= 100) return;
                        previousPercent = percent;
                        long now = android.os.SystemClock.uptimeMillis();
                        if (now < nextUpdate) return;
                        nextUpdate = now + 100;
                        a.runOnUiThread(() -> {
                            if (token == pending && !a.isDestroyed())
                                view.showUpdating(a.getString(R.string.spg_preview_progress, percent));
                        });
                    }
                };
                SpectrogramRangeExporter.Sum signal = fg == null ? null : sums.read(source, fg, false, readFg, progress);
                token.check();
                SpectrogramRangeExporter.Sum background = null;
                if (bg != null) {
                    try { background = sums.read(source, bg, true, readBg, progress); }
                    catch (SpectrogramRangeExporter.IncompatibleScale mixed) {
                        background = new SpectrogramRangeExporter.Sum();
                    }
                }
                token.check();
                SpectrogramRangeExporter.Sum grid = signal == null ? background : signal;
                if (grid == null || grid.counts == null) throw new IOException("No rows with positive duration");
                boolean incompatible = fg != null && bg != null && !SpectrogramEventAnalysis.compatible(signal, background);
                double[] front = rates(signal, hideLast), back = incompatible ? null : rates(background, hideLast);
                int n = grid.counts.length, m = Math.min(AtomSpectraSpectrogramData.CHANNEL_COUNT, n);
                int[] channels = new int[m];
                double[] energies = new double[m];
                for (int i = 0; i < m; i++) {
                    channels[i] = (i + 1) * n / m - 1;
                    for (int k = grid.calibration.length - 1; k >= 0; k--)
                        energies[i] = energies[i] * channels[i] + grid.calibration[k];
                }
                boolean calibrated = grid.calibration.length >= 2;
                Result result = new Result(source.lifetime, key, back, front,
                        calibrated ? energies : null, calibrated ? null : channels, incompatible);
                results.post(() -> {
                    if (token == pending && !a.isDestroyed()) {
                        // Verification can finish after the worker has queued this result.
                        if (rejectInvalidArchive(a, view, source)) return;
                        pending = null;
                        if (a instanceof AtomSpectraSpectrogram) ((AtomSpectraSpectrogram)a).updateExportButton();
                        completed = source.live ? null : result;
                        result.show(view);
                    }
                });
            } catch (IOException | RuntimeException e) {
                a.runOnUiThread(() -> {
                    if (token == pending && !a.isDestroyed()) {
                        pending = null;
                        previous = null;
                        if (a instanceof AtomSpectraSpectrogram) ((AtomSpectraSpectrogram)a).updateExportButton();
                        view.showStatus(a.getString(R.string.spg_preview_unavailable));
                    }
                });
            }
        });
    }

    private static String key(SpectrogramArchive.Range r) {
        return r == null ? "" : r.recordingId + "/" + r.first + "/" + r.last;
    }
}
