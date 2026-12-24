package org.fe57.atomspectra;

import android.content.Context;
import android.net.Uri;
import androidx.core.util.Pair;

import java.io.File;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;

import org.fe57.atomspectra.AtomSpectraSpectrogramData.SegmentExportRange;

/** Sums the original integer rows, independently for each selection. */
final class SpectrogramRangeExporter {
    static final class Selection {
        final Spectrum spectrum;
        final Long startMillis;

        Selection(Spectrum spectrum, Long startMillis) {
            this.spectrum = spectrum;
            this.startMillis = startMillis;
        }
    }

    static final class Sum {
        Long startMillis;
        long[] counts;
        long micros, end, total;
        double[] calibration;
        String device;

        void add(long[] values, long duration, long timestamp, double[] coefficients, String detector)
                throws IOException {
            add(values, duration, timestamp, coefficients, detector, null, values.length);
        }

        void add(SpectrogramReader.Row row, String detector) throws IOException {
            if (counts == null && row.hasStart && row.micros != 0) startMillis = row.startMillis;
            add(row.counts, row.micros, row.millis, row.calibration, detector, row.nonzero, row.size);
        }

        private void add(long[] values, long duration, long timestamp, double[] coefficients, String detector,
                         int[] nonzero, int size) throws IOException {
            if (duration == 0) return;
            if (counts == null) {
                counts = new long[values.length];
                calibration = coefficients;
                device = detector;
            } else if (values.length != counts.length || !Arrays.equals(calibration, coefficients)
                    || !device.equals(detector)) {
                throw new IncompatibleScale();
            }
            long updated = micros + duration;
            if ((updated ^ Long.MIN_VALUE) < (micros ^ Long.MIN_VALUE))
                throw new IOException("Duration overflow");
            micros = updated;
            end = timestamp;
            for (int k = 0; k < size; k++) {
                int i = nonzero == null ? k : nonzero[k];
                if (values[i] < 0 || values[i] > Long.MAX_VALUE - total) throw new IOException("Counts overflow");
                total += values[i];
                counts[i] += values[i];
            }
        }

        Spectrum spectrum(Context c, String name) throws IOException {
            if (counts == null) throw new IOException(c.getString(R.string.spg_no_time));
            Calibration scale = new Calibration(counts.length);
            scale.Calculate(calibration);
            if (!scale.isCorrect() || scale.getFactor() > Constants.MAX_POLI_SIZE)
                throw new IOException(c.getString(R.string.spg_uncalibrated));
            return new Spectrum(counts, SpectrogramReader.seconds(micros), scale).setSpectrumDate(end)
                    .setDeviceInfo(device).setSuffix(name).updateComments();
        }
    }

    static final class IncompatibleScale extends IOException { }

    static void sumAswf(SpectrogramReader reader, long from, long to, Sum sum,
                        CancellationToken token, Runnable progress) throws IOException {
        String device = reader.detector();
        if (reader.indexed && to - from > Runtime.getRuntime().maxMemory() / 480)
            throw new IOException("Insufficient memory for the ASWF identity table");
        HashSet<Long> seen = new HashSet<>();
        reader.scanRange(from, to, row -> {
            token.check();
            if (row.micros != 0 && (!reader.indexed || seen.add(row.identity))) {
                sum.add(row, device);
            }
            progress.run();
        });
    }

    static Selection read(Context c, List<SegmentExportRange> ranges, String name,
                         CancellationToken token, ProgressCallback<String> progress) throws IOException {
        Sum sum = new Sum();
        long n = 0;
        for (SegmentExportRange r : ranges) n += r.fileToDelta - r.fileFromDelta + 1;
        final long total = n;
        long[] processed = {0};
        Runnable tick = () -> {
            if (++processed[0] % Math.max(100, total / 200) == 0) progress.accept(c.getString(
                    R.string.spectrogram_spectrum_export_progress_combining_deltas_percent,
                    name, (int) (processed[0] * 100.0 / total)));
        };
        try {
            for (SegmentExportRange r : ranges) {
                token.check();
                progress.accept(c.getString(R.string.spectrogram_spectrum_export_progress_seeking_deltas, name));
                try (SpectrogramReader reader = new SpectrogramReader(
                        new File(r.spectrogramFileName.getPath()), r.version)) {
                    sumAswf(reader, r.fileFromDelta, r.fileToDelta + 1, sum, token, tick);
                }
            }
        } catch (IncompatibleScale e) {
            throw new IOException(c.getString(R.string.spg_incompatible), e);
        }
        token.check();
        return new Selection(sum.spectrum(c, name), sum.startMillis);
    }

    static String save(Context c, Selection selected, Selection background) throws IOException {
        Spectrum signal = selected.spectrum;
        boolean xml = background != null;
        if (!xml && !Constants.isValidChannelCount(signal.getDataArray().length)) {
            // The native reader pads non-standard channel counts. Its polynomial
            // must stay valid across that full array too.
            Calibration padded = new Calibration(SpectrumFileAS.nextSupportedChannelCount(signal.getDataArray().length));
            padded.Calculate(signal.getSpectrumCalibration().getCoeffArray());
            if (!padded.isCorrect()) throw new IOException(c.getString(R.string.spg_uncalibrated));
        }
        Pair<OutputStreamWriter, Uri> dest = SpectrumFile.prepareOutputFileStream(c,
                xml ? "Bq" : c.getString(R.string.file_atomspectra_spectrum_prefix),
                0, signal.getSuffix(), xml ? ".xml" : ".txt", xml ? "text/xml" : "text/plain", false);
        if (xml) {
            SpectrumFileBqMoni writer = new SpectrumFileBqMoni();
            writer.setSelectionStart(selected.startMillis);
            writer.forSpectrogram().addSpectrum(signal).setBackgroundSpectrum(background.spectrum);
            writer.saveSpectrumAndCloseStream(dest.first, c);
        } else {
            SpectrumFileAS writer = new SpectrumFileAS();
            writer.forSpectrogram().addSpectrum(signal);
            writer.saveSpectrumAndCloseStream(dest.first, c);
        }
        return dest.second.getPath();
    }
}
