package org.fe57.atomspectra;

import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.Charset;
import java.util.Calendar;
import java.util.GregorianCalendar;

import static org.junit.Assert.*;

public class SpectrumFileSRSTest {
    private static ByteBuffer encode(Spectrum spectrum, int compression) {
        return ByteBuffer.wrap(SpectrumFileSRS.encode(spectrum, compression)).order(ByteOrder.LITTLE_ENDIAN);
    }

    @Test public void packedHeaderAndRecordsMatchSpectrRad() {
        // Layout, first four records and energy anchors from 0405281650040.SRS.
        long[] counts = new long[700];
        counts[0] = 1188;
        counts[1] = 1202;
        counts[2] = 1244;
        counts[3] = 1249;
        counts[699] = 3;
        Calibration calibration = new Calibration(700);
        calibration.Calculate(new double[]{1061.23 - 239 * 4.343152523, 4.343152523});
        Calendar stop = new GregorianCalendar(2004, Calendar.MAY, 28, 16, 19, 42);
        Spectrum spectrum = new Spectrum(counts, 1802, calibration).setSpectrumDate(stop.getTimeInMillis())
                .setSuffix("Проба").setComments("Фон").setLocation(55.75, 37.5, 1);
        ByteBuffer file = encode(spectrum, 1);
        assertEquals(6572, file.capacity());
        assertEquals(700, file.getInt(2));
        assertEquals(5, file.getShort(6));
        assertEquals(700, file.getShort(56));
        assertEquals(1802000, file.getDouble(145), 0);
        assertEquals(1802000, file.getDouble(153), 0);
        assertEquals(38135.680347222224, file.getDouble(181), 1e-10);
        assertEquals(1802, (file.getDouble(181) - file.getDouble(173)) * 86400, 1e-6);
        assertEquals(55.75, file.getDouble(463), 0);
        assertEquals(37.5, file.getDouble(471), 0);
        assertEquals("Проба", new String(file.array(), 495, 5, Charset.forName("windows-1251")));
        assertEquals(0, file.get(500));
        assertEquals((byte) 0xd4, file.get(623));
        assertEquals(0xabcd, file.getShort(1007) & 0xffff);
        assertEquals(1, file.get(1009));
        assertEquals(2, file.get(200));
        assertEquals(661.66, energy(file, 147), 0.001);
        assertEquals(1460.8, energy(file, 331), 0.001);
        for (int i = 0; i < counts.length; i++) {
            assertEquals(counts[i], file.getFloat(3072 + 5 * i), 0);
            assertEquals(0, file.get(3076 + 5 * i));
        }
    }

    @Test public void compressionKeepsRemainderAndTransformsPolynomialAndTangents() {
        for (double[] coeff : new double[][]{{3, 2, 0.125}, {3, 2, 0.125, 0.015625}}) {
            Calibration calibration = new Calibration(11);
            calibration.Calculate(coeff);
            Spectrum spectrum = new Spectrum(new long[]{1, 2, 3, 4, 5, 6, 70, 8, 9, 10, 11}, 0.125, calibration);
            ByteBuffer file = encode(spectrum, 3);
            assertEquals(4, file.getInt(2));
            assertEquals(125, file.getDouble(145), 0);
            assertEquals(129 / 0.125, file.getFloat(361), 0);
            assertEquals(0, file.getDouble(463), 0);
            assertEquals(0, file.getDouble(471), 0);
            assertEquals(coeff.length, file.get(200));
            assertEquals(1, file.getFloat(241), 0);
            int[] grouped = {6, 15, 87, 21};
            for (int i = 0; i < grouped.length; i++) {
                assertEquals(grouped[i], file.getFloat(3072 + 5 * i), 0);
                assertEquals(calibration.toEnergy(3 * i), energy(file, i), 1e-5);
            }
            assertEquals(6, file.getFloat(209), 1e-5);
            assertEquals(3, file.getFloat(213) - 1.5 * file.getFloat(209), 1e-5);
            assertEquals(calibration.toEnergy(9), file.getFloat(221) + 1.5 * file.getFloat(217), 1e-5);
        }
    }

    private static double energy(ByteBuffer file, int channel) {
        double z = channel - (file.getFloat(201) + file.getFloat(205)) / 2.0;
        double result = 0;
        for (int i = 0; i < file.get(200); i++) result = result * z + file.getFloat(225 + i * 4);
        return result;
    }

    @Test public void unrepresentableScaleOrAdcSizeIsRejected() {
        Calibration calibration = new Calibration(1024);
        calibration.Calculate(new double[]{0, 1, 0, 0, 1e-12});
        Spectrum spectrum = new Spectrum(1024).setSpectrumCalibration(calibration);
        assertThrows(SpectrumFileSRS.UnsupportedSpectrum.class, () -> encode(spectrum, 1));
        Spectrum large = new Spectrum(65536);
        assertThrows(SpectrumFileSRS.UnsupportedSpectrum.class, () -> encode(large, 1));
        assertEquals(32768, encode(large, 2).getShort(56) & 0xffff);
    }
}
