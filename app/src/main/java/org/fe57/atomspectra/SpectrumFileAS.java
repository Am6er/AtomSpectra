package org.fe57.atomspectra;

import android.content.Context;
import android.net.Uri;
import android.util.Log;

import androidx.annotation.NonNull;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.security.InvalidParameterException;
import java.util.Date;
import java.util.Locale;

//This is the main class to load and store own Atom Spectra spectrum
public class SpectrumFileAS extends SpectrumFile {
    private static final String TAG = "SpectrumFileAS";

    @Override
    public void loadSpectrum(@NonNull Uri spectrumFilePath, Context context) throws InvalidParameterException, IOException {
        validateLoadState();

        InputStream inputFile = context.getContentResolver().openInputStream(spectrumFilePath);
        if (inputFile == null) {
            throw new IOException("Unable to open spectrum file: " + spectrumFilePath);
        }
        try (InputStream in = inputFile;
             BufferedReader fr = new BufferedReader(new InputStreamReader(in))) {
            String version = fr.readLine();
            if (!version.matches("^[+-]?\\d+(\\.(\\d+)?)?$")) {
                loadSpectrumV3(fr, version);
            } else {
                loadSpectrumV1(fr, version);
            }
        }
    }

    // old spectrum data
    private void loadSpectrumV1(BufferedReader fr, String version) throws InvalidParameterException, IOException {
        Spectrum spectrum = new Spectrum();

        double spectrumTime;
        try {
            spectrumTime = Double.parseDouble(version);
        } catch (Exception e) {
            throw new InvalidParameterException(String.format("Unable to parse spectrum time: %s", version));
        }
        spectrum.setSpectrumTime(spectrumTime);

        String poliFactorStr = fr.readLine();
        int poliFactor;
        try {
            poliFactor = Integer.parseInt(poliFactorStr);
        } catch (Exception e) {
            throw new InvalidParameterException(String.format("Unable to parse polinom factor: %s", poliFactorStr));
        }

        if ((poliFactor < 1) || (poliFactor > Constants.MAX_POLI_SIZE)) {
            throw new InvalidParameterException(String.format("Unsupported polinom factor value: %d", poliFactor));
        }
        Calibration save_calibration = new Calibration(Constants.DEFAULT_CHANNEL_COUNT);
        // V1 files carry no channel count, so they retain the legacy ADC-width assumption.
        int hist_compress = 1;

        double cal, cal_E;
        for (int i = 0; i <= poliFactor; i++) {
            String channelStr = fr.readLine();
            double channel;
            try {
                channel = Double.parseDouble(channelStr);
            } catch (Exception e) {
                throw new InvalidParameterException(String.format("Unable to parse calibration channel: %s", channelStr));
            }
            cal = channel / hist_compress;

            String energyStr = fr.readLine();
            double energy;
            try {
                energy = Double.parseDouble(energyStr);
            } catch (Exception e) {
                throw new InvalidParameterException(String.format("Unable to parse calibration energy: %s", energyStr));
            }
            cal_E = energy;

            if (save_calibration.containsPointChannel((int) cal)) {
                throw new InvalidParameterException("The same calibration point has been already added");
            }
            save_calibration.addPoint((int) cal, cal_E);
        }
        save_calibration.Calculate();
        if (!save_calibration.isCorrect()) {
            throw new InvalidParameterException("Incorrect calibration");
        }
        long[] tmp = new long[Constants.DEFAULT_CHANNEL_COUNT];
        for (int i = 0; i < Constants.DEFAULT_CHANNEL_COUNT; i++) {
            for (int j = 0; j < hist_compress; j++) {
                if ((i * hist_compress + j) < 65536) {
                    String countsStr = fr.readLine();
                    long counts;
                    try {
                        counts = Long.parseLong(countsStr);
                    } catch (Exception e) {
                        throw new InvalidParameterException(String.format("Unable to parse channel counts: %s", countsStr));
                    }

                    tmp[i] += counts;
                }
            }
        }
        spectrum.setSpectrumCalibration(save_calibration)
                .setSpectrumOnly(tmp)
                .setChanged(false);

        spectrumList.add(spectrum);
    }

    //V2, V3 spectrum data
    private void loadSpectrumV3(BufferedReader fr, String version) throws InvalidParameterException, IOException {
        Spectrum spectrum = new Spectrum();
        int formatCode;
        try {
            formatCode = Integer.parseInt(version.substring(8));
        } catch (Exception ignored) {
            throw new InvalidParameterException(String.format("Unable to parse version string: %s", version));
        }

        if (formatCode < 1 || formatCode > 3) {
            throw new InvalidParameterException(String.format("Unsupported version: %d", formatCode));
        }
        if (formatCode >= 2) {
            String comments = fr.readLine();
            String dateStr = fr.readLine();
            long date;
            try {
                date = Long.parseLong(dateStr);
            } catch (Exception e) {
                throw new InvalidParameterException(String.format("Unable to parse date: %s", dateStr));
            }

            String GPSDateStr = fr.readLine();
            long GPSDate;
            try {
                GPSDate = Long.parseLong(GPSDateStr);
            } catch (Exception e) {
                throw new InvalidParameterException(String.format("Unable to parse gps date: %s", GPSDateStr));
            }

            String latStr = fr.readLine();
            double lat;
            try {
                lat = Double.parseDouble(latStr);
            } catch (Exception e) {
                throw new InvalidParameterException(String.format("Unable to parse gps latitude: %s", latStr));
            }

            String lonStr = fr.readLine();
            double lon;
            try {
                lon = Double.parseDouble(lonStr);
            } catch (Exception e) {
                throw new InvalidParameterException(String.format("Unable to parse gps longitude: %s", lonStr));
            }

            spectrum
                    .setLocationOnly(lat, lon, GPSDate)
                    .setComments(comments)
                    .setSpectrumDate(date);
        }
        if (formatCode >= 3) {
            spectrum
                    .setSuffix(fr.readLine())
                    .setDeviceInfo(fr.readLine());
        }

        String spectrumTimeStr = fr.readLine();
        double spectrumTime;
        try {
            spectrumTime = Double.parseDouble(spectrumTimeStr);
        } catch (Exception e) {
            throw new InvalidParameterException(String.format("Unable to parse spectrum time: %s", spectrumTimeStr));
        }
        spectrum.setSpectrumTime(spectrumTime);

        String channelCountStr = fr.readLine();
        int channelCount;
        try {
            channelCount = Integer.parseInt(channelCountStr);
        } catch (Exception e) {
            throw new InvalidParameterException(String.format("Unable to parse channel count: %s", channelCountStr));
        }
        if (channelCount <= 0 || channelCount > (1 << 30)) {
            throw new InvalidParameterException(String.format("Unsupported channel count: %d", channelCount));
        }
        int declaredChannelCount = channelCount;
        if (!Constants.isValidChannelCount(channelCount)) {
            channelCount = nextSupportedChannelCount(channelCount);
            Log.w(TAG, String.format(Locale.US,
                    "Unsupported channel count %d; padding spectrum to %d channels",
                    declaredChannelCount, channelCount));
        }
        spectrum.setSourceChannelCount(declaredChannelCount);

        String calPoliFactorStr = fr.readLine();
        int calPoliFactor;
        try {
            calPoliFactor = Integer.parseInt(calPoliFactorStr);
        } catch (Exception e) {
            throw new InvalidParameterException(String.format("Unable to parse calibration polinom factor: %s", calPoliFactorStr));
        }

        if ((calPoliFactor < 1) || (calPoliFactor > Constants.MAX_POLI_SIZE)) {
            throw new InvalidParameterException(String.format("Unsupported calibration polinom factor: %d", calPoliFactor));
        }

        Calibration save_calibration = new Calibration(channelCount);
        if (formatCode >= 3) {
            double[] coeffs = new double[calPoliFactor + 1];
            for (int i = 0; i <= calPoliFactor; i++) {
                String poliCoeffStr = fr.readLine();
                double poliCoeff;
                try {
                    poliCoeff = Double.parseDouble(poliCoeffStr);
                } catch (Exception e) {
                    throw new InvalidParameterException(String.format("Unable to parse calibration coefficient: %s", poliCoeffStr));
                }

                coeffs[i] = poliCoeff;
            }
            save_calibration.Calculate(coeffs);
        } else {
            double cal, cal_E;
            for (int i = 0; i <= calPoliFactor; i++) {
                String channelStr = fr.readLine();
                double channel;
                try {
                    channel = Double.parseDouble(channelStr);
                } catch (Exception e) {
                    throw new InvalidParameterException(String.format("Unable to parse calibration channel: %s", channelStr));
                }
                cal = channel;

                String energyStr = fr.readLine();
                double energy;
                try {
                    energy = Double.parseDouble(energyStr);
                } catch (Exception e) {
                    throw new InvalidParameterException(String.format("Unable to parse calibration energy: %s", energyStr));
                }
                cal_E = energy;

                if (save_calibration.containsPointChannel((int) cal)) {
                    throw new InvalidParameterException("The same calibration point has been already added");
                }
                save_calibration.addPoint((int) cal, cal_E);
            }
            save_calibration.Calculate();
        }
        if (!save_calibration.isCorrect()) {
            throw new InvalidParameterException("Incorrect calibration");
        }

        long[] tmp = new long[channelCount];
        for (int i = 0; i < declaredChannelCount; i++) {
            String countsStr = fr.readLine();
            try {
                tmp[i] = Long.parseLong(countsStr);
            } catch (Exception e) {
                throw new InvalidParameterException(String.format("Unable to parse channel counts: %s", countsStr));
            }
        }

        spectrum.setSpectrumCalibration(save_calibration)
                .setSpectrumOnly(tmp)
                .setChanged(false);

        spectrumList.add(spectrum);
    }

    private static String singleLine(String text) {
        return text == null ? "" : text.replace('\r', ' ').replace('\n', ' ');
    }

    static int nextSupportedChannelCount(int channelCount) {
        if (channelCount <= Constants.MIN_CHANNEL_COUNT) {
            return Constants.MIN_CHANNEL_COUNT;
        }

        int highestPowerOfTwo = Integer.highestOneBit(channelCount);
        return highestPowerOfTwo == channelCount ? channelCount : highestPowerOfTwo << 1;
    }

    @Override
    public void saveSpectrumAndCloseStream(@NonNull OutputStreamWriter docStream, Context context) throws IOException, IllegalStateException {
        try (OutputStreamWriter fw = docStream) {
            validateSaveState();
            Spectrum spectrum = spectrumList.get(0);
            long[] tmp = spectrum.getDataArray();
            double time = spectrum.getSpectrumTime();

            fw.append("FORMAT: 3\n");
            fw.append(String.format(Locale.US, "%s\n", singleLine(spectrum.getComments())));                           //version 2
            if (spectrum.getSpectrumDate() == 0) {
                fw.append(String.format(Locale.US, "%d\n", new Date().getTime()));                         //version 2
            } else {
                fw.append(String.format(Locale.US, "%s\n", spectrum.getSpectrumDate()));                   //version 2
            }
            fw.append(String.format(Locale.US, "%s\n", spectrum.getGPSDate()));                            //version 2
            fw.append(String.format(Locale.US, "%s\n", spectrum.getLatitude()));                           //version 2
            fw.append(String.format(Locale.US, "%s\n", spectrum.getLongitude()));                          //version 2
            fw.append(singleLine(spectrum.getSuffix())).append("\n");                                                         //version 3
            fw.append(singleLine(spectrum.getDeviceInfo())).append("\n");                                                    //version 3
            fw.append(String.format(Locale.US, "%f\n", time));
            fw.append(String.format(Locale.US, "%d\n", tmp.length));
            fw.append(String.format(Locale.US, "%d\n", spectrum.getSpectrumCalibration().getFactor()));
            for (double coeff : spectrum.getSpectrumCalibration().getCoeffArray()) {
                fw.append(coefficient(coeff)).append("\n");
            }
            for (long l : tmp) {
                fw.append(String.format(Locale.US, "%d\n", l));
            }
        }
    }

    private void validateSaveState() throws IllegalStateException {
        if (this.spectrumList.isEmpty()) {
            throw new IllegalStateException("No spectrum to save.");
        }

        if (this.spectrumList.size() > 1) {
            throw new IllegalStateException("Only single spectrum is supported by AtomSpectra file format.");
        }

        if (this.backgroundSpectrum != null) {
            throw new IllegalStateException("Background spectrum is not supported by AtomSpectra file format.");
        }
    }

    private void validateLoadState() throws IllegalStateException {
        if (!this.spectrumList.isEmpty()) {
            throw new IllegalStateException("Spectrum is already loaded.");
        }
    }
}
