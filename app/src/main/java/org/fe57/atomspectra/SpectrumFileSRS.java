package org.fe57.atomspectra;

import androidx.annotation.StringRes;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.Charset;
import java.util.TimeZone;

/** SpectrRad SRS: packed SpHead followed by nPoint packed TSpData records (sasspc.h). */
final class SpectrumFileSRS {
    private static final int HEADER_BYTES = 3072;
    private static final int RECORD_BYTES = 5;
    private static final Charset ANSI = Charset.forName("windows-1251");

    static final class UnsupportedSpectrum extends IllegalArgumentException {
        @StringRes final int messageId;

        UnsupportedSpectrum(@StringRes int messageId) {
            this.messageId = messageId;
        }
    }

    private SpectrumFileSRS() {}

    static final class Export {
        final byte[] bytes;
        // Only a degree reduction needs confirmation. Zero is a valid measured error.
        final Double maxErrorKeV;

        Export(byte[] bytes, Double maxErrorKeV) {
            this.bytes = bytes;
            this.maxErrorKeV = maxErrorKeV;
        }
    }

    static Export encode(Spectrum spectrum, int compression) {
        long[] counts = spectrum.getDataArray();
        if (counts.length == 0 || compression < 1) throw new IllegalArgumentException("Invalid channel grouping");
        int channels = 1 + (counts.length - 1) / compression;
        // nPoint is an int, but the matching ADCPAR.nChan is an unsigned short.
        if (channels > 0xffff) throw new UnsupportedSpectrum(R.string.srs_channels_error);

        ByteBuffer file = ByteBuffer.allocate(HEADER_BYTES + channels * RECORD_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        file.putInt(2, channels);
        file.putShort(6, (short) RECORD_BYTES);
        putText(file, 8, 16, "GAMMA");
        putText(file, 24, 32, "GEOM0");
        file.putShort(56, (short) channels);
        file.putShort(72, (short) 1); // M.MeasMode (single measurement)

        double seconds = spectrum.getSpectrumTime();
        double millis = seconds * 1000;
        if (!(millis >= 0 && millis <= Long.MAX_VALUE)) throw new IllegalArgumentException("Invalid acquisition time");
        file.putDouble(145, millis); // LTime and RTime: Atom Spectra has one acquisition duration.
        file.putDouble(153, millis);
        long end = spectrum.getSpectrumDate();
        TimeZone zone = TimeZone.getDefault();
        if (end != 0) {
            file.putDouble(173, localDate(end - Math.round(millis), zone));
            file.putDouble(181, localDate(end, zone));
        }
        // Unset dates use the local Unix epoch in SpectrRad.
        double unset = localDate(0, zone);
        for (int offset : new int[]{189, 383, 391, 399, 407, 1012, 2072, 2080}) {
            file.putDouble(offset, unset);
        }

        Double maxErrorKeV = putCalibration(file, spectrum.getSpectrumCalibration(), compression, channels);
        file.putFloat(241, 1); // ADrift: identity correction
        if (spectrum.getGPSDate() > 0) {
            file.putDouble(463, spectrum.getLatitude());
            file.putDouble(471, spectrum.getLongitude());
        }
        putText(file, 495, 64, spectrum.getSuffix());
        putText(file, 623, 128, spectrum.getComments());
        file.putShort(1007, (short) 0xabcd); // SPHEADDESCR
        file.put(1009, (byte) 1); // CURVersion
        file.putInt(2024, channels - 1); // MarkPos
        putText(file, 2972, 80, spectrum.getDeviceInfo());

        file.position(HEADER_BYTES);
        double total = 0;
        for (int i = 0; i < counts.length; ) {
            int size = Math.min(compression, counts.length - i);
            double sum = 0;
            for (int j = 0; j < size; j++) sum += counts[i++];
            file.putFloat((float) sum);
            file.put((byte) 0); // no marker
            total += sum;
        }
        if (seconds > 0) file.putFloat(361, (float) (total / seconds));
        return new Export(file.array(), maxErrorKeV);
    }

    private static double localDate(long millis, TimeZone zone) {
        // TDateTime counts local days since 1899-12-30.
        return 25569 + (millis + (double) zone.getOffset(millis)) / 86400000;
    }

    private static void putText(ByteBuffer file, int offset, int size, String value) {
        if (value == null || value.isEmpty()) return;
        byte[] bytes = value.getBytes(ANSI);
        file.position(offset);
        file.put(bytes, 0, Math.min(bytes.length, size - 1));
    }

    private static Double putCalibration(ByteBuffer file, Calibration calibration, int compression, int channels) {
        // PnECal[10] holds two endpoints, two tangent pairs and up to four polynomial coefficients.
        double[] coeff = calibration.getCoeffArray();
        if (coeff == null || coeff.length < 2 || coeff.length > 5) {
            throw new UnsupportedSpectrum(R.string.srs_calibration_error);
        }
        double center = (channels - 1) / 2.0;
        // Substitute x = compression * (z + center) in a + bx + cx^2 + dx^3.
        // As with SPE, the first source channel of a group defines its energy.
        double b = coeff[1] * compression;
        double c = coeff.length > 2 ? coeff[2] * compression * compression : 0;
        double d = coeff.length > 3 ? coeff[3] * compression * compression * compression : 0;
        double[] p = {coeff[0] + center * (b + center * (c + center * d)),
                b + center * (2 * c + 3 * d * center), c + 3 * d * center, d};

        Double maxErrorKeV = null;
        if (coeff.length == 5) {
            double q = coeff[4] * compression * compression * compression * compression;
            approximateQuartic(p, q, center);
            maxErrorKeV = maxChannelError(calibration, p, compression, channels, center);
        }

        int rank = Math.min(coeff.length, 4);
        file.put(200, (byte) rank); // Rang, with kNorm = 0 and Scale = SC_LIN
        file.position(201);
        file.putFloat(0);
        file.putFloat(channels - 1);
        for (double z : new double[]{-center, center}) {
            file.putFloat(checkedFloat(p[1] + z * (2 * p[2] + 3 * p[3] * z)));
            file.putFloat(checkedFloat(p[0] - z * z * (p[2] + 2 * p[3] * z)));
        }
        for (int i = rank - 1; i >= 0; i--) file.putFloat(checkedFloat(p[i]));
        return maxErrorKeV;
    }

    private static float checkedFloat(double value) {
        if (!(Math.abs(value) <= Float.MAX_VALUE)) throw new UnsupportedSpectrum(R.string.srs_calibration_error);
        return (float) value;
    }

    private static void approximateQuartic(double[] p, double q, double h) {
        // z runs from -h to h. Subtract the minimax residual q*h^4*T4(z/h)/8
        // from q*(z+h)^4, where T4(t) = 8t^4 - 8t^2 + 1. No division at h = 0.
        p[0] += 0.875 * q * h * h * h * h;
        p[1] += 4 * q * h * h * h;
        p[2] += 7 * q * h * h;
        p[3] += 4 * q * h;

        // The fit can turn near a flat part of the original scale. Keep the rounded
        // cubic increasing by raising its linear coefficient only if necessary.
        for (int i = 0; i < p.length; i++) p[i] = checkedFloat(p[i]);
        double min = 3 * p[3] * h * h - 2 * Math.abs(p[2]) * h;
        if (p[3] > 0 && Math.abs(p[2]) < 3 * p[3] * h) {
            min = -p[2] * p[2] / (3 * p[3]); // interior minimum of 2*p2*z + 3*p3*z^2
        }
        if (p[1] + min < 0) p[1] = Math.nextUp(checkedFloat(-min));
    }

    private static double maxChannelError(Calibration original, double[] p, int compression, int channels, double center) {
        double max = 0;
        double previous = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < channels; i++) {
            double z = i - center;
            double energy = p[0] + z * (p[1] + z * (p[2] + z * p[3]));
            double error = Math.abs(energy - original.toEnergy(i * compression));
            if (!(energy > previous) || !(error <= Double.MAX_VALUE)) {
                throw new UnsupportedSpectrum(R.string.srs_calibration_error);
            }
            max = Math.max(max, error);
            previous = energy;
        }
        return max;
    }
}
