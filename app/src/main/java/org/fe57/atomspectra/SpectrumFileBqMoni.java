package org.fe57.atomspectra;

import android.content.Context;
import android.net.Uri;

import androidx.annotation.NonNull;

import java.io.IOException;
import java.io.OutputStreamWriter;
import java.security.InvalidParameterException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public class SpectrumFileBqMoni extends SpectrumFile {
    private Long selectionStart;

    void setSelectionStart(Long startMillis) {
        selectionStart = startMillis;
    }

    private static String timestamp(SimpleDateFormat format, long millis) {
        // SimpleDateFormat on API 21 supports Z but not XXX.
        String value = format.format(new Date(millis));
        int minutes = value.length() - 2;
        return value.substring(0, minutes) + ":" + value.substring(minutes);
    }

    @Override
    public void loadSpectrum(@NonNull Uri histFile, Context context) {
        throw new UnsupportedOperationException("Load BqMoni is not supported");
    }

    @Override
    public void saveSpectrumAndCloseStream(@NonNull OutputStreamWriter docStream, Context context) throws IOException, InvalidParameterException {
        SimpleDateFormat timestamp = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSZ", Locale.US);
        long[] tmp;
        long calc_pulses;
        int time_count;
        Spectrum spectrum;
        Calibration exportCalibration;
        double[] coeffs;
        int num_channels;
        int count;
        try (OutputStreamWriter fw = docStream) {
            validateSaveState();

            fw.append("<?xml version=\"1.0\"?>\n");
            fw.append("  <ResultDataFile xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" xmlns:xsd=\"http://www.w3.org/2001/XMLSchema\">\n");
            fw.append("  <FormatVersion>120920</FormatVersion>\n");
            fw.append("  <ResultDataList>\n");
            for (int i = 0; i < spectrumCount(); i++) {
                spectrum = spectrumList.get(i);
                long end = spectrum.getSpectrumDate();
                if (end == 0) end = System.currentTimeMillis();
                // Live time excludes pauses between the selected intervals.
                long start = selectionStart != null && selectionStart <= end
                        ? selectionStart : end - Math.round(spectrum.getSpectrumTime() * 1000);
                String dateBegin = timestamp(timestamp, start);
                String dateNow = timestamp(timestamp, end);
                time_count = (int) spectrum.getSpectrumTime();
                tmp = spectrum.getDataArray();
                num_channels = tmp.length / channelCompression;
                calc_pulses = 0;
                for (int k = 0; k < num_channels * channelCompression; k += channelCompression) {
                    for (int l = 0; l < channelCompression; l++) {
                        calc_pulses += tmp[k + l];
                    }
                }
                exportCalibration = spectrum.getSpectrumCalibration();
                if (exportCalibration == null) {
                    throw new InvalidParameterException("Spectrum calibration is null");
                }

                coeffs = exportCalibration.getCoeffArray();
                count = 1;
                for (int j = 0; j < coeffs.length; j++) {
                    coeffs[j] *= count;
                    count *= channelCompression;
                }
                fw.append("    <ResultData>\n");
                fw.append("      <SampleInfo>\n");
                fw.append("        <Name>").append(xmlEscape(spectrum.getSuffix())).append("</Name>\n");
                fw.append("        <Location />\n");
                fw.append("        <Time>").append(dateBegin).append("</Time>\n");
                fw.append("        <Weight>1</Weight>\n");
                fw.append("        <Volume>1</Volume>\n");
                fw.append("        <Note />\n");
                fw.append("      </SampleInfo>\n");
                fw.append("      <DeviceConfigReference>\n");
                fw.append("        <Name>Atomspectra 2.0</Name>\n");
                fw.append("        <Guid>379b5443-f07f-4ddb-afcc-59d95222d295</Guid>\n");
                fw.append("      </DeviceConfigReference>\n");
                if (!isSpectrogramExport() && backgroundSpectrum != null && !backgroundSpectrum.isEmpty()) {
                    fw.append("      <BackgroundSpectrumFile>Background.xml</BackgroundSpectrumFile>\n");
                }
                fw.append("      <StartTime>").append(dateBegin).append("</StartTime>\n");
                fw.append("      <EndTime>").append(dateNow).append("</EndTime>\n");
                fw.append(String.format(Locale.US, "      <PresetTime>%d</PresetTime>\n", time_count));
                fw.append("      <EnergySpectrum>\n");
                fw.append(String.format(Locale.US, "        <NumberOfChannels>%d</NumberOfChannels>\n", num_channels));
                fw.append(String.format(Locale.US, "        <ChannelPitch>%.4f</ChannelPitch>\n", 100.0 * channelCompression / tmp.length));
                fw.append("        <EnergyCalibration>\n");
                fw.append(String.format(Locale.US, "          <PolynomialOrder>%d</PolynomialOrder>\n", coeffs.length - 1));
                fw.append("          <Coefficients>\n");
                for (double coeff : coeffs) {
                    fw.append(String.format(Locale.US, "            <Coefficient>%s</Coefficient>\n", coefficient(coeff)));
                }
                fw.append("          </Coefficients>\n");
                fw.append("        </EnergyCalibration>\n");
                fw.append(String.format(Locale.US, "        <ValidPulseCount>%d</ValidPulseCount>\n", calc_pulses));
                fw.append(String.format(Locale.US, "        <TotalPulseCount>%d</TotalPulseCount>\n", calc_pulses));
                fw.append(String.format(Locale.US, "        <MeasurementTime>%.6f</MeasurementTime>\n", spectrum.getSpectrumTime()));
                fw.append(String.format(Locale.US, "        <NumberOfSamples>%d</NumberOfSamples>\n", 0));
                fw.append("        <Spectrum>\n");

                for (int k = 0; k < tmp.length - channelCompression + 1; k += channelCompression) {
                    calc_pulses = 0;
                    for (int l = 0; l < channelCompression; l++)
                        calc_pulses += tmp[k + l];
                    fw.append(String.format(Locale.US, "          <DataPoint>%d</DataPoint>\n", calc_pulses));
                }

                fw.append("        </Spectrum>\n");
                fw.append("      </EnergySpectrum>\n");

                if (backgroundSpectrum != null && (!backgroundSpectrum.isEmpty())) {
                    tmp = backgroundSpectrum.getDataArray();
                    num_channels = tmp.length / channelCompression;
                    calc_pulses = 0;
                    for (int k = 0; k < num_channels * channelCompression; k += channelCompression) {
                        for (int l = 0; l < channelCompression; l++) {
                            calc_pulses += tmp[k + l];
                        }
                    }
                    exportCalibration = backgroundSpectrum.getSpectrumCalibration();
                    if (exportCalibration == null) {
                        throw new InvalidParameterException("Spectrum calibration is null");
                    }
                    coeffs = exportCalibration.getCoeffArray();
                    count = 1;
                    for (int j = 0; j < coeffs.length; j++) {
                        coeffs[j] *= count;
                        count *= channelCompression;
                    }
                    fw.append("      <BackgroundEnergySpectrum>\n");
                    fw.append(String.format(Locale.US, "        <NumberOfChannels>%d</NumberOfChannels>\n", num_channels));
                    fw.append(String.format(Locale.US, "        <ChannelPitch>%.4f</ChannelPitch>\n", 100.0 * channelCompression / tmp.length));
                    fw.append("        <EnergyCalibration>\n");
                    fw.append(String.format(Locale.US, "          <PolynomialOrder>%d</PolynomialOrder>\n", coeffs.length - 1));
                    fw.append("          <Coefficients>\n");
                    for (double coeff : coeffs) {
                        fw.append(String.format(Locale.US, "            <Coefficient>%s</Coefficient>\n", coefficient(coeff)));
                    }
                    fw.append("          </Coefficients>\n");
                    fw.append("        </EnergyCalibration>\n");
                    fw.append(String.format(Locale.US, "        <ValidPulseCount>%d</ValidPulseCount>\n", calc_pulses));
                    fw.append(String.format(Locale.US, "        <TotalPulseCount>%d</TotalPulseCount>\n", calc_pulses));
                    fw.append(String.format(Locale.US, "        <MeasurementTime>%.6f</MeasurementTime>\n", backgroundSpectrum.getSpectrumTime()));
                    fw.append(String.format(Locale.US, "        <NumberOfSamples>%d</NumberOfSamples>\n", 0));
                    fw.append("        <Spectrum>\n");

                    for (int k = 0; k < tmp.length - channelCompression + 1; k += channelCompression) {
                        calc_pulses = 0;
                        for (int l = 0; l < channelCompression; l++)
                            calc_pulses += tmp[k + l];
                        fw.append(String.format(Locale.US, "          <DataPoint>%d</DataPoint>\n", calc_pulses));
                    }

                    fw.append("        </Spectrum>\n");
                    fw.append("      </BackgroundEnergySpectrum>\n");
                }
                fw.append("      <Visible>true</Visible>\n");
                fw.append("      <PulseCollection>\n");
                fw.append("        <Format>Base64 encoded binary</Format>\n");
                fw.append("        <Pulses />\n");
                fw.append("      </PulseCollection>\n");
                fw.append("    </ResultData>\n");
            }

            fw.append("  </ResultDataList>\n");
            fw.append("</ResultDataFile>\n");
        }
    }

    private void validateSaveState() throws IllegalStateException {
        if (this.spectrumList.isEmpty()) {
            throw new IllegalStateException("No spectrum to save.");
        }
    }
}
