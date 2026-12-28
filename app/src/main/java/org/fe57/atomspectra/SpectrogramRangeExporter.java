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
            boolean first = counts == null;
            add(row.counts, row.micros, row.millis, row.calibration, detector, row.nonzero, row.size);
            if (first && row.hasStart && row.micros != 0) startMillis = row.startMillis;
        }

        private void add(long[] values, long duration, long timestamp, double[] coefficients, String detector,
                         int[] nonzero, int size) throws IOException {
            if (duration == 0) return;
            if (counts != null && (values.length != counts.length || !Arrays.equals(calibration, coefficients)
                    || !device.equals(detector))) {
                throw new IncompatibleScale();
            }
            long updated = micros + duration;
            if ((updated ^ Long.MIN_VALUE) < (micros ^ Long.MIN_VALUE))
                throw new IOException("Duration overflow");
            // Validate the entire contribution before publishing any channel or time bound.
            long nextTotal = total;
            for (int k = 0; k < size; k++) {
                long value = values[nonzero == null ? k : nonzero[k]];
                if (value < 0 || value > Long.MAX_VALUE - nextTotal) throw new IOException("Counts overflow");
                nextTotal += value;
            }
            if (counts == null) {
                counts = new long[values.length];
                calibration = coefficients;
                device = detector;
            }
            for (int k = 0; k < size; k++) {
                int i = nonzero == null ? k : nonzero[k];
                counts[i] += values[i];
            }
            total = nextTotal;
            micros = updated;
            end = timestamp;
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

    static Spectrum read(Context c, List<SegmentExportRange> ranges, String name,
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
        return sum.spectrum(c, name);
    }

    static String save(Context c, Spectrum spectrum) throws IOException {
        Pair<OutputStreamWriter, Uri> dest = SpectrumFile.prepareOutputFileStream(c,
                c.getString(R.string.file_atomspectra_spectrum_prefix), 0, spectrum.getSuffix(),
                ".txt", "text/plain", false, false, false, false);
        writeNative(c, dest.first, spectrum);
        return SpectrogramStorage.displayName(c, dest.second);
    }

    static void writeNative(Context context, OutputStreamWriter stream, Spectrum spectrum) throws IOException {
        SpectrumFileAS writer = new SpectrumFileAS();
        writer.forSpectrogram().addSpectrum(spectrum);
        writer.saveSpectrumAndCloseStream(stream, context);
    }
}
