package org.fe57.atomspectra;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

public class SpectrogramUtilityCoverageTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    @Test public void packageUtilityClassesCanBeInstantiated() throws IOException {
        new DeltaDoseCalculator();
        new SpectrogramTime();
        new SpectrogramIntervalSetting();
        new SpectrogramRangeExporter();
        new AswfRowMapper();
        new SpectrogramMemory();
        new SpectrogramOverview();
        new SpectrogramCatalog();
        new SpectrogramStorage();
        SpectrogramStorage.release(null);
        File staged = tmp.newFile("released-aswf");
        SpectrogramStorage.release(staged);
        assertTrue(staged.isFile());
        SpectrogramStorage.discard(null);
        SpectrogramStorage.discard(staged);
        assertFalse(staged.exists());
    }

    @Test public void memoryProfilesExerciseAllConfiguredModes() throws Exception {
        Field mode = SpectrogramMemory.class.getDeclaredField("mode");
        mode.setAccessible(true);
        Field pressure = SpectrogramMemory.class.getDeclaredField("pressure");
        pressure.setAccessible(true);
        int originalMode = mode.getInt(null);
        boolean originalPressure = pressure.getBoolean(null);
        try {
            for (int value : new int[]{0, 1, 2}) {
                mode.setInt(null, value);
                SpectrogramMemory.reset();
                Runtime runtime = Runtime.getRuntime();
                long available = runtime.maxMemory() - runtime.totalMemory() + runtime.freeMemory();
                int expected = available < 32 * SpectrogramMemory.MIB ? 2
                        : value == 0 && runtime.maxMemory() < 192 * SpectrogramMemory.MIB ? 1 : value;
                assertEquals(expected, SpectrogramMemory.profile());
                assertTrue(SpectrogramMemory.rows() >= 0);
                assertTrue(SpectrogramMemory.window(640, 480, 4) >= 1);
                assertTrue(SpectrogramMemory.levelRows() >= 0);
                assertTrue(SpectrogramMemory.cacheBytes() >= 0);
            }
            mode.setInt(null, 0);
            SpectrogramMemory.trim();
            assertEquals(2, SpectrogramMemory.profile());
        } finally {
            pressure.setBoolean(null, originalPressure);
            mode.setInt(null, originalMode);
        }
    }

    @Test public void emptyAndPartialMapPayloadsAreHandledWithoutAndroid() throws Exception {
        SpectrogramArchive.Range empty = new SpectrogramArchive.Range("id", 0, 0, Collections.emptyList());
        MapArchivePayload payload = new MapArchivePayload(empty);
        assertFalse(payload.isEmpty());
        assertThrows(IOException.class, () -> payload.detail(0));
        assertThrows(IOException.class, () -> payload.detail(1));

        Field ready = MapArchivePayload.class.getDeclaredField("ready");
        ready.setAccessible(true);
        Field points = MapArchivePayload.class.getDeclaredField("points");
        points.setAccessible(true);
        Field first = MapArchivePayload.class.getDeclaredField("first");
        first.setAccessible(true);

        ready.setBoolean(payload, true);
        assertTrue(payload.isEmpty());

        SpectrogramReader.Row row = new SpectrogramReader.Row(new long[]{1, 2},
                new double[]{0, 1}, 1000000, 10000000, 1, 1, Collections.emptyMap(), false);
        Class<?> pointType = Class.forName("org.fe57.atomspectra.MapArchivePayload$Point");
        Constructor<?> pointConstructor = pointType.getDeclaredConstructor(long.class, long.class,
                SpectrogramReader.Row.class);
        pointConstructor.setAccessible(true);
        Object point = pointConstructor.newInstance(0L, 0L, row);
        List<Object> stored = new ArrayList<>();
        stored.add(point);
        points.set(payload, stored);
        assertFalse(payload.isEmpty());

        points.set(payload, new ArrayList<>());
        first.set(payload, point);
        assertFalse(payload.isEmpty());
    }

    @Test public void probeNumberFormattingHandlesTinyAndMissingValues() {
        java.util.Locale previous = java.util.Locale.getDefault();
        try {
            java.util.Locale.setDefault(java.util.Locale.ROOT);
            assertEquals("—", SpectrogramProbe.number(Double.NaN, "0.###"));
            assertEquals("—", SpectrogramProbe.number(Double.POSITIVE_INFINITY, "0.###"));
            assertTrue(SpectrogramProbe.number(0.0003, "0.###").contains("E"));
            assertEquals("0.5", SpectrogramProbe.number(0.5, "0.###").replace(',', '.'));
            assertEquals("—", SpectrogramProbe.rate(Double.POSITIVE_INFINITY));
            assertTrue(SpectrogramProbe.rate(0.001).contains("E"));
            assertTrue(SpectrogramProbe.rate(0.001, true).contains("001"));
            assertTrue(SpectrogramProbe.netRate(0).startsWith("+"));
            assertTrue(SpectrogramProbe.netRate(-0.001).startsWith("-"));
        } finally {
            java.util.Locale.setDefault(previous);
        }
    }

    @Test public void timedRowProbeRejectsInvalidAndTruncatedText() throws Exception {
        String validHeader = "device\n0\n2\n1\n0\n1\n0\n0\n";
        String validRow = "1700000000000\n0\n30\n1\n1\t2\t\n";
        try (AtomTxtConverter.Lines lines = new AtomTxtConverter.Lines(new ByteArrayInputStream(
                (validHeader + validRow).getBytes(StandardCharsets.UTF_8)), 32768)) {
            assertTrue(AtomTxtConverter.hasTimedRow(lines));
        }
        try (AtomTxtConverter.Lines lines = new AtomTxtConverter.Lines(new ByteArrayInputStream(
                "device\n0\n0\n1\n0\n1\n".getBytes(StandardCharsets.UTF_8)), 32768)) {
            assertFalse(AtomTxtConverter.hasTimedRow(lines));
        }
        try (AtomTxtConverter.Lines lines = new AtomTxtConverter.Lines(new ByteArrayInputStream(
                "device\nnot-a-number\n2\n1\n0\n1\n".getBytes(StandardCharsets.UTF_8)), 32768)) {
            assertFalse(AtomTxtConverter.hasTimedRow(lines));
        }
        try (AtomTxtConverter.Lines lines = new AtomTxtConverter.Lines(new ByteArrayInputStream(
                (validHeader + "1700000000000\n0\n30\n1\n1\t\n").getBytes(StandardCharsets.UTF_8)), 32768)) {
            assertFalse(AtomTxtConverter.hasTimedRow(lines));
        }
    }

}
