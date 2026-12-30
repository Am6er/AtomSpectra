package org.fe57.atomspectra;

import java.io.File;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class SpectrogramRecoveryTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void recoveryCountsAcceptExactLimitAndRejectOverflowWithoutWrappingOtherChannels() {
        // A maximum u32 baseline and 2^31 - 1 maximum deltas still fit in a signed long.
        long previous = (1L << 31) * 0xffffffffL;
        assertEquals(Long.MAX_VALUE - Integer.MAX_VALUE, previous);
        long[] exact = {previous, 8};
        assertTrue(SpectrogramRecovery.addCounts(exact, new long[]{Integer.MAX_VALUE, 2}));
        assertArrayEquals(new long[]{Long.MAX_VALUE, 10}, exact);
        assertTrue(SpectrogramRecovery.addCounts(exact, new long[]{0, 0}));
        assertFalse(SpectrogramRecovery.addCounts(exact, new long[]{1, 3}));
        assertArrayEquals(new long[]{Long.MAX_VALUE, 13}, exact);

        long[] overflow = {1, previous, 3};
        assertFalse(SpectrogramRecovery.addCounts(overflow, new long[]{2, 1L << 31, 5}));
        assertArrayEquals(new long[]{3, previous, 8}, overflow);
        assertFalse(SpectrogramRecovery.addCounts(overflow, new long[]{0, 0xffffffffL, 7}));
        assertArrayEquals(new long[]{3, previous, 15}, overflow);
    }

    @Test public void inspectionReportsOnlyTheVerifiedPrefixBeforeCorruptionInAnEarlierBlock() throws Exception {
        File file = new File(temp.getRoot(), "bad-prefix.aswf");
        int damaged;
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 2)) {
            for (int i = 0; i < 7; i++) writer.write(new long[]{1, i}, 1000000);
            damaged = Math.toIntExact(file.length());
            for (int i = 7; i < 257; i++) writer.write(new long[]{1, i}, 1000000);
            writer.complete();
        }
        byte[] image = java.nio.file.Files.readAllBytes(file.toPath());
        assertEquals('R', image[damaged]);
        image[damaged + 44] ^= 1;
        java.nio.file.Files.write(file.toPath(), image);
        java.io.IOException error = assertThrows(java.io.IOException.class, () -> SpectrogramRecovery.inspect(file));
        assertNotNull(error.getCause());
        assertEquals("Verified prefix: 7 rows. " + error.getCause().getMessage(), error.getMessage());
        assertArrayEquals(image, java.nio.file.Files.readAllBytes(file.toPath()));
    }

    @Test public void resumeRequiresExactDeviceCalibrationAndCounters() throws Exception {
        File file = new File(temp.getRoot(), "record.aswf");
        Spectrum current = new Spectrum(2).setSpectrum(new long[]{12, 24}).setSpectrumTime(3);
        JSONArray cal = new JSONArray();
        for (double v : current.getSpectrumCalibration().getCoeffArray()) cal.put(v);
        JSONObject meta = new JSONObject().put("kind", "segment").put("source", "native")
                .put("base_us", "1000000").put("calibration", cal)
                .put("original", new JSONObject().put("device_id", "detector"));
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(
                file.getPath(), meta, 2, new long[]{10, 20})) {
            writer.write(aswf8.Spectrum.of(1700000000000L * 10000L, 2000000, 1, 0, 0,
                    new long[]{2, 4}, null, java.util.Collections.emptyMap()));
            writer.complete();
        }
        current.setSpectrumDate(1699999999999L);
        assertFalse(SpectrogramRecovery.matches(file, "detector", current));
        current.setSpectrumDate(1700000000000L);
        assertTrue(SpectrogramRecovery.matches(file, "detector", current));
        assertFalse(SpectrogramRecovery.matches(file, "other", current));
        current.setSpectrum(new long[]{13, 24});
        assertFalse(SpectrogramRecovery.matches(file, "detector", current));
    }

    @Test public void resumeChecksEveryRowsCalibrationEvenWhenTheLastGridMatches() throws Exception {
        checkInlineCalibration(new double[]{3, 5}, false);
    }

    @Test public void resumeRequiresAnEnergyScaleForEveryRow() throws Exception {
        checkInlineCalibration(new double[0], false);
    }

    @Test public void resumeAcceptsEquivalentInlineAndHeaderCalibrations() throws Exception {
        checkInlineCalibration(null, true);
    }

    @Test public void resumeRejectsExtraInlineChannelEvenWhenScaleAndCumulativePrefixMatch() throws Exception {
        checkInlineCalibration(null, false, new long[]{1, 2, 0});
    }

    private void checkInlineCalibration(double[] inline, boolean expected) throws Exception {
        checkInlineCalibration(inline, expected, new long[]{1, 2});
    }

    private void checkInlineCalibration(double[] inline, boolean expected, long[] first) throws Exception {
        Spectrum current = new Spectrum(2).setSpectrum(new long[]{12, 24}).setSpectrumTime(3);
        current.setSpectrumDate(1700000000000L);
        JSONArray cal = new JSONArray();
        double[] header = current.getSpectrumCalibration().getCoeffArray();
        for (double coefficient : header) cal.put(coefficient);
        JSONObject metadata = new JSONObject().put("kind", "segment").put("source", "native")
                .put("base_us", "1000000").put("calibration", cal)
                .put("original", new JSONObject().put("device_id", "detector"));
        File file = new File(temp.getRoot(), "grids.aswf");
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(
                file.getPath(), metadata, 2, new long[]{10, 20})) {
            writer.write(aswf8.Spectrum.of(1699999999000L * 10000L, 1000000, 1, 0,
                    255, first, inline == null ? header : inline, null));
            writer.write(aswf8.Spectrum.of(1700000000000L * 10000L, 1000000, 1, 1,
                    0, new long[]{1, 2}, null, null));
            writer.complete();
        }
        byte[] before = java.nio.file.Files.readAllBytes(file.toPath());
        assertEquals("detector", SpectrogramRecovery.nativeIdentity(file));
        assertEquals(expected, SpectrogramRecovery.matches(file, "detector", current));
        assertArrayEquals(before, java.nio.file.Files.readAllBytes(file.toPath()));
    }

    @Test public void onlyCompletedV8CanSupplyTheNativeIdentityForContinuation() throws Exception {
        JSONObject metadata = new JSONObject().put("kind", "segment").put("source", "native")
                .put("base_us", "1000000").put("calibration", new JSONArray().put(0).put(2))
                .put("original", new JSONObject().put("device_id", "detector"));
        for (int version : new int[]{7, 8}) {
            for (boolean complete : new boolean[]{false, true}) {
                File file = new File(temp.getRoot(), version + "-" + complete + ".aswf");
                if (version == 8) {
                    try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(
                            file.getPath(), metadata, 2, new long[]{10, 20})) {
                        writer.write(new long[]{1, 2}, 1000000);
                        if (complete) writer.complete();
                    }
                } else {
                    try (aswf.AswfWriter.WriterSession writer = aswf.AswfWriter.createLive(
                            file.getPath(), metadata, 2, new long[]{10, 20})) {
                        writer.write(new long[]{1, 2}, 1000000);
                        if (complete) writer.complete();
                    }
                }
                try (SpectrogramReader reader = new SpectrogramReader(file, version)) {
                    assertEquals(complete, reader.complete);
                    assertEquals("detector", reader.detector());
                    assertEquals(complete && version == 8 ? "detector" : null, reader.nativeIdentity());
                    assertEquals(1, reader.rows);
                }
            }
        }
    }

    @Test public void resumeRejectsDifferentDimensionsScaleTimeOrRowIdentity() throws Exception {
        Spectrum current = new Spectrum(2).setSpectrum(new long[]{12, 24}).setSpectrumTime(3);
        current.setSpectrumDate(1700000000000L);
        for (String problem : new String[]{"channels", "coefficients", "gain", "time", "session",
                "sequence", "missingBase", "badTime", "overflow", "fractional", "tooLarge", "noIdentity"}) {
            File file = new File(temp.getRoot(), problem + ".aswf");
            JSONArray cal = new JSONArray();
            for (double v : current.getSpectrumCalibration().getCoeffArray()) cal.put(v);
            if (problem.equals("coefficients")) cal.put(1.0);
            if (problem.equals("gain")) cal.put(0, cal.getDouble(0) + .1);
            String base = problem.equals("overflow") ? Long.toString(Long.MAX_VALUE)
                    : problem.equals("badTime") ? "18446744073709551615" : problem.equals("time") ? "1000001" : "1000000";
            JSONObject meta = new JSONObject().put("kind", "segment").put("source", "native")
                    .put("base_us", base).put("calibration", cal);
            if (!problem.equals("noIdentity"))
                meta.put("original", new JSONObject().put("device_id", "detector"));
            double[] baseline = problem.equals("missingBase") ? null : new double[]{10, 20};
            if (problem.equals("fractional")) baseline[0] = 10.25;
            if (problem.equals("tooLarge")) baseline[0] = 4294967296.0;
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.openRawHeader(
                    file.getPath(), meta.toString(), 2, 4, 15, baseline == null ? 0 : 2, baseline)) {
                writer.write(aswf8.Spectrum.of(1700000000000L * 10000L, 2000000,
                        problem.equals("session") ? 2 : 1, problem.equals("sequence") ? 1 : 0,
                        0, new long[]{2, 4}, null, java.util.Collections.emptyMap()));
                writer.complete();
            }
            byte[] before = java.nio.file.Files.readAllBytes(file.toPath());
            if (problem.equals("badTime")) {
                assertThrows(java.io.IOException.class, () -> SpectrogramRecovery.matches(file, "detector", current));
            } else {
                assertFalse(problem, SpectrogramRecovery.matches(file, "detector",
                        problem.equals("channels") ? new Spectrum(4) : current));
            }
            assertArrayEquals(problem, before, java.nio.file.Files.readAllBytes(file.toPath()));
        }
    }

    @Test public void detectorUsesOriginalIdentityThenSerialModelAndLegacyHeaderInOrder() throws Exception {
        String[] expected = {"device", "serial", "model", "legacy", ""};
        for (int i = 0; i < expected.length; i++) {
            JSONObject original = new JSONObject();
            if (i < 4) original.put("lines", new JSONArray().put(7, "legacy"));
            if (i == 0) original.put("device_id", "device");
            JSONObject meta = new JSONObject().put("kind", "segment").put("source", "native")
                    .put("original", original);
            if (i < 2) meta.put("serial", "serial");
            if (i < 3) meta.put("model", "model");
            File file = new File(temp.getRoot(), "detector-" + i + ".aswf");
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(
                    file.getPath(), meta, 2, null)) {
                writer.write(new long[]{1, 2}, 1000000);
                writer.complete();
            }
            try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
                assertEquals(expected[i], reader.detector());
            }
        }
    }

    @Test public void emptyAndUnidentifiedFilesDoNotAdvertiseADeviceOrLastSequence() throws Exception {
        File file = new File(temp.getRoot(), "empty.aswf");
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 2)) {
            assertEquals(0, writer.rowCount());
        }
        SpectrogramRecovery.Info info = SpectrogramRecovery.inspect(file);
        assertEquals(0, info.visibleRows);
        assertEquals(-1, info.session);
        assertEquals(-1, info.sequence);
        assertNull(info.identity);
        assertFalse(SpectrogramRecovery.sameDevice(file, null));
        for (String serial : new String[]{null, "", " ", "0000", "FFFF", "fF"})
            assertNull(SpectrogramRecovery.usbIdentity("usb", serial));
        assertEquals("usb:12AF", SpectrogramRecovery.usbIdentity("usb", "12af"));
    }

    @Test public void interruptedRowsAreVisibleBeyondConfirmedBoundary() throws Exception {
        File file = new File(temp.getRoot(), "interrupted.aswf");
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 2)) {
            writer.write(new long[]{1, 2}, 1000000);
        }
        SpectrogramRecovery.Info info = SpectrogramRecovery.inspect(file);
        assertEquals(1, info.visibleRows);
        assertFalse(info.complete);
        assertFalse(info.ambiguous);
    }

    @Test public void brokenCheckpointFallsBackButBadRowNeverGetsRepaired() throws Exception {
        File file = new File(temp.getRoot(), "fault.aswf");
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 3)) {
            for (int i = 0; i < 260; i++) writer.write(new long[]{1, i, 0}, 1000000);
        }
        byte[] image = java.nio.file.Files.readAllBytes(file.toPath());
        int checkpoint = new String(image, java.nio.charset.StandardCharsets.ISO_8859_1).indexOf("CKP8");
        assertTrue(checkpoint > 0);
        image[checkpoint + 48 + 44] ^= 1;
        java.nio.file.Files.write(file.toPath(), image);
        SpectrogramRecovery.Info surviving = SpectrogramRecovery.inspect(file);
        assertEquals(260, surviving.visibleRows);
        assertEquals(0, surviving.confirmedRows);
        image[checkpoint + 44] ^= 1;
        java.nio.file.Files.write(file.toPath(), image);
        assertThrows(java.io.IOException.class, () -> SpectrogramRecovery.inspect(file));
        assertArrayEquals(image, java.nio.file.Files.readAllBytes(file.toPath()));
        image[checkpoint + 44] ^= 1;
        image[checkpoint + 48 + 44] ^= 1;
        image[image.length - 1] ^= 1;
        java.nio.file.Files.write(file.toPath(), image);
        assertThrows(java.io.IOException.class, () -> aswf8.AswfWriter.recover(file.getPath()));
        assertArrayEquals(image, java.nio.file.Files.readAllBytes(file.toPath()));
    }

    @Test public void brokenOpenSlotAfterResumeRequiresCompleteSuccessor() throws Exception {
        File file = new File(temp.getRoot(), "resumed.aswf");
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 3)) {
            writer.write(new long[]{1, 0, 0}, 1000000);
            writer.complete();
        }
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.resume(file.getPath())) {
            writer.write(new long[]{2, 0, 0}, 1000000);
        }
        byte[] image = java.nio.file.Files.readAllBytes(file.toPath());
        int checkpoint = new String(image, java.nio.charset.StandardCharsets.ISO_8859_1).indexOf("CKP8");
        assertTrue(checkpoint > 0);
        image[checkpoint + 44] ^= 1;
        java.nio.file.Files.write(file.toPath(), image);
        assertThrows(java.io.IOException.class, () -> aswf8.AswfReader.openLive(file.getPath()));
        SpectrogramRecovery.Info probe = SpectrogramRecovery.inspect(file);
        assertTrue(probe.repairOnly);
        assertEquals(2, probe.visibleRows);
        assertArrayEquals(image, java.nio.file.Files.readAllBytes(file.toPath()));
        java.nio.file.Files.write(file.toPath(), java.util.Arrays.copyOf(image, image.length - 1));
        assertThrows(java.io.IOException.class, () -> SpectrogramRecovery.inspect(file));
        java.nio.file.Files.write(file.toPath(), image);
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.recover(file.getPath())) {
            assertEquals(2, writer.rowCount());
            writer.complete();
        }
        try (aswf8.AswfReader reader = aswf8.AswfReader.open(file.getPath())) {
            assertEquals(2, reader.readRow(1).counts[0]);
        }
    }

    @Test public void nativeContinuationIdentityRequiresClosedNativeSegmentWithUsableBaseline() throws Exception {
        JSONArray calibration = new JSONArray().put(1.0);
        JSONObject metadata = new JSONObject().put("kind", "segment").put("source", "native")
                .put("base_us", "1000000").put("calibration", calibration)
                .put("original", new JSONObject().put("device_id", "detector"));
        File valid = new File(temp.getRoot(), "native-complete.aswf");
        try (aswf8.AswfWriter.WriterSession writer =
                     aswf8.AswfWriter.createLive(valid.getPath(), metadata, 2, new long[]{10, 20})) {
            writer.write(new long[]{2, 4}, 2000000);
            writer.complete();
        }
        byte[] before = java.nio.file.Files.readAllBytes(valid.toPath());
        assertEquals("detector", SpectrogramRecovery.nativeIdentity(valid));
        assertEquals("detector", SpectrogramRecovery.inspect(valid).identity);
        assertTrue(SpectrogramRecovery.sameDevice(valid, "detector"));
        assertFalse(SpectrogramRecovery.sameDevice(valid, "another detector"));
        assertArrayEquals(before, java.nio.file.Files.readAllBytes(valid.toPath()));

        String[] problems = {"open", "mask", "source", "kind", "noIdentity", "missingBaseTime",
                "noCalibration", "noBaseline", "noDevice"};
        for (String problem : problems) {
            File file = new File(temp.getRoot(), "native-" + problem + ".aswf");
            JSONObject meta = new JSONObject(metadata.toString());
            long[] baseline = new long[]{10, 20};
            if (problem.equals("mask")) {
                try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.openRawHeader(
                        file.getPath(), meta.toString(), 2, 4, 31, 1, new double[]{10, 20})) {
                    writer.write(new long[]{2, 4}, 2000000);
                    writer.complete();
                }
            } else {
                if (problem.equals("source")) meta.put("source", "atom3");
                else if (problem.equals("kind")) meta.put("kind", "export");
                else if (problem.equals("noIdentity")) meta.remove("original");
                else if (problem.equals("missingBaseTime")) meta.remove("base_us");
                else if (problem.equals("noCalibration")) meta.remove("calibration");
                else if (problem.equals("noBaseline")) baseline = null;
                else if (problem.equals("noDevice")) meta.put("original", new JSONObject());
                try (aswf8.AswfWriter.WriterSession writer =
                             aswf8.AswfWriter.createLive(file.getPath(), meta, 2, baseline)) {
                    writer.write(new long[]{2, 4}, 2000000);
                    if (!problem.equals("open")) writer.complete();
                }
            }
            before = java.nio.file.Files.readAllBytes(file.toPath());
            if (problem.equals("open")) {
                assertThrows(java.io.IOException.class, () -> SpectrogramRecovery.nativeIdentity(file));
                assertArrayEquals(before, java.nio.file.Files.readAllBytes(file.toPath()));
                continue;
            }
            assertNull(problem, SpectrogramRecovery.nativeIdentity(file));
            assertFalse(problem, SpectrogramRecovery.sameDevice(file, "detector"));
            assertArrayEquals(problem, before, java.nio.file.Files.readAllBytes(file.toPath()));
        }
    }

    @Test public void continuationMatchRejectsUnclosedNonLiveAndUnsuitableBaselineData() throws Exception {
        Spectrum current = new Spectrum(2).setSpectrum(new long[]{12, 24}).setSpectrumTime(3);
        current.setSpectrumDate(1700000000000L);
        JSONArray cal = new JSONArray();
        for (double v : current.getSpectrumCalibration().getCoeffArray()) cal.put(v);
        JSONObject metadata = new JSONObject().put("kind", "segment").put("source", "native")
                .put("base_us", "1000000").put("calibration", cal)
                .put("original", new JSONObject().put("device_id", "detector"));
        String[] problems = {"open", "mask", "noCalibration", "missingBaseTime", "negativeDuration"};
        for (String problem : problems) {
            File file = new File(temp.getRoot(), "continuation-" + problem + ".aswf");
            JSONObject meta = new JSONObject(metadata.toString());
            if (problem.equals("mask")) {
                try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.openRawHeader(
                        file.getPath(), meta.toString(), 2, 4, 31, 1, new double[]{10, 20})) {
                    writer.write(aswf8.Spectrum.of(1700000000000L * 10000L, 2000000, 1, 0, 0,
                            new long[]{2, 4}, null, java.util.Collections.emptyMap()));
                    writer.complete();
                }
            } else {
                if (problem.equals("noCalibration")) meta.remove("calibration");
                if (problem.equals("missingBaseTime")) meta.remove("base_us");
                long durationUs = problem.equals("negativeDuration") ? -1L : 2000000L;
                try (aswf8.AswfWriter.WriterSession writer =
                             aswf8.AswfWriter.createLive(file.getPath(), meta, 2, new long[]{10, 20})) {
                    writer.write(aswf8.Spectrum.of(1700000000000L * 10000L, durationUs, 1, 0, 0,
                            new long[]{2, 4}, null, java.util.Collections.emptyMap()));
                    if (!problem.equals("open")) writer.complete();
                }
            }
            byte[] before = java.nio.file.Files.readAllBytes(file.toPath());
            if (problem.equals("open"))
                assertThrows(java.io.IOException.class, () -> SpectrogramRecovery.matches(file, "detector", current));
            else assertFalse(problem, SpectrogramRecovery.matches(file, "detector", current));
            assertArrayEquals(problem, before, java.nio.file.Files.readAllBytes(file.toPath()));
        }
    }

    @Test public void matchingCountersCannotSubstituteForNativeRecordingIdentity() throws Exception {
        Spectrum current = new Spectrum(2).setSpectrum(new long[]{12, 24}).setSpectrumTime(3);
        current.setSpectrumDate(1700000000000L);
        JSONArray cal = new JSONArray();
        for (double v : current.getSpectrumCalibration().getCoeffArray()) cal.put(v);
        for (String problem : new String[]{"missing", "empty", "export", "foreign"}) {
            String device = problem.equals("missing") ? null : problem.equals("empty") ? "" : "detector";
            JSONObject meta = new JSONObject().put("kind", problem.equals("export") ? "export" : "segment")
                    .put("source", problem.equals("foreign") ? "atom3" : "native")
                    .put("base_us", "1000000").put("calibration", cal)
                    .put("original", new JSONObject().put("device_id", device));
            File file = new File(temp.getRoot(), problem + ".aswf");
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(
                    file.getPath(), meta, 2, new long[]{10, 20})) {
                writer.write(aswf8.Spectrum.of(1700000000000L * 10000L, 2000000, 1, 0, 0,
                        new long[]{2, 4}, null, java.util.Collections.emptyMap()));
                writer.complete();
            }
            assertNull(problem, SpectrogramRecovery.nativeIdentity(file));
            assertFalse(problem, SpectrogramRecovery.matches(file, device, current));
        }
    }

    @Test public void incompleteReaderDoesNotMatchOrAdoptDisplayModelAsNativeIdentity() throws Exception {
        Spectrum current = new Spectrum(2).setSpectrum(new long[]{12, 24}).setSpectrumTime(3);
        current.setSpectrumDate(1700000000000L);
        JSONArray cal = new JSONArray();
        for (double v : current.getSpectrumCalibration().getCoeffArray()) cal.put(v);
        JSONObject metadata = new JSONObject().put("kind", "segment").put("source", "native")
                .put("base_us", "1000000").put("model", "display-model").put("calibration", cal)
                .put("original", new JSONObject());
        File file = new File(temp.getRoot(), "unfinished-model.aswf");
        try (aswf8.AswfWriter.WriterSession writer =
                     aswf8.AswfWriter.createLive(file.getPath(), metadata, 2, new long[]{10, 20})) {
            writer.write(aswf8.Spectrum.of(1700000000000L * 10000L, 2000000, 1, 0, 0,
                    new long[]{2, 4}, null, java.util.Collections.emptyMap()));
        }
        try (aswf8.AswfReader reader = aswf8.AswfReader.openLive(file.getPath())) {
            assertFalse(reader.isComplete());
            assertFalse(SpectrogramRecovery.matches(reader, "display-model", current));
            assertNull(SpectrogramRecovery.nativeIdentity(reader));
        }
    }
}
