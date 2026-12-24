package org.fe57.atomspectra;

import android.app.Activity;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Exact off-window preview. A late result must never replace a newer selection. */
final class SpectrogramSelectionPreview {
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private CancellationToken pending;
    private String previous;

    void cancel() {
        if (pending != null) pending.cancel();
        pending = null;
        previous = null;
    }

    boolean loading() { return pending != null; }

    void close() { cancel(); worker.shutdownNow(); }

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

    void load(Activity a, AtomSpectraSpectrogramPreviewView view, SpectrogramArchive.Range fg,
              SpectrogramArchive.Range bg) {
        boolean hideLast = SpectrogramUIViewState.instance.hideLast;
        String key = key(fg) + "/" + key(bg) + "/" + hideLast;
        if (key.equals(previous)) return;
        cancel();
        previous = key;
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
                long total = (fg == null ? 0 : fg.last - fg.first + 1)
                        + (bg == null ? 0 : bg.last - bg.first + 1);
                Runnable progress = new Runnable() {
                    long processed;
                    int previousPercent;
                    long nextUpdate = android.os.SystemClock.uptimeMillis() + 100;
                    @Override public void run() {
                        int percent = (int) (++processed * 100.0 / total);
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
                SpectrogramRangeExporter.Sum signal = fg == null ? null : SpectrogramEventAnalysis.read(fg, token, progress);
                SpectrogramRangeExporter.Sum background = bg == null ? null : SpectrogramEventAnalysis.readReference(bg, token, progress);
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
                a.runOnUiThread(() -> {
                    if (token == pending && !a.isDestroyed()) {
                        pending = null;
                        if (a instanceof AtomSpectraSpectrogram) ((AtomSpectraSpectrogram)a).updateExportButton();
                        view.setSpectra(back, front, calibrated ? energies : null, calibrated ? null : channels);
                        if (incompatible) view.setReferenceUnavailable();
                    }
                });
            } catch (IOException | RuntimeException e) {
                a.runOnUiThread(() -> {
                    if (token == pending && !a.isDestroyed()) {
                        pending = null;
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
