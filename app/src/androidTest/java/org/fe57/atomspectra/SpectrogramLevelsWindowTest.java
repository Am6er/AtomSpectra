package org.fe57.atomspectra;
import android.graphics.Color;
import org.junit.Test;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;

public class SpectrogramLevelsWindowTest {
    private static File writeLevelsFile(File directory, String name, int channels, int rows) throws IOException {
        List<aswf.Spectrum> spectra = new ArrayList<>(rows);
        for (int i = 0; i < rows; i++) {
            long[] counts = new long[channels];
            for (int c = 0; c < channels; c++) counts[c] = (long) (c + 1) * (i + 1);
            spectra.add(aswf.Spectrum.of((i + 1) * 10_000_000L, 1_000_000L, 1, i, 0, counts, null, null));
        }
        File file = new File(directory, name);
        aswf.AswfWriter.write(file.getPath(), channels, spectra);
        return file;
    }

    private static SpectrogramArchive.Part levelsPart(File file) throws IOException {
        return new SpectrogramArchive.Part(file, 7, new CancellationToken());
    }

    private static ProgressCallback<Integer> ignoreProgress() {
        return ignored -> {};
    }

    private static void deleteLevelsDirectory(File directory) throws IOException {
        File[] files = directory.listFiles();
        if (files != null) for (File file : files) Files.deleteIfExists(file.toPath());
        Files.deleteIfExists(directory.toPath());
    }

    @Test public void binnedWindowIsFileAlignedAcrossPartsAndReusesOnlyMatchingSlicesAfterChannelChange()
            throws Exception {
        File directory = Files.createTempDirectory("aswf-levels-parts-").toFile();
        try {
            SpectrogramMemory.reset();
            File fileA = writeLevelsFile(directory, "two.aswf", 2, 24);
            File fileB = writeLevelsFile(directory, "three.aswf", 3, 12);
            SpectrogramArchive.Part partA = levelsPart(fileA);
            SpectrogramArchive.Part partB = levelsPart(fileB);
            assertEquals(2, partA.channels);
            assertEquals(3, partB.channels);
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(partA);
            archive.append(partB);
            CancellationToken token = new CancellationToken();
            assertTrue(SpectrogramMemory.levelRows() > 0);

            SpectrogramLevels uncached = new SpectrogramLevels();
            List<Integer> uncachedProgress = new ArrayList<>();
            AtomSpectraSpectrogramData uncachedPartial = uncached.window(archive, 16, 20, 4, token,
                    uncachedProgress::add, false);
            assertEquals(Arrays.asList(20, 40, 60, 80, 100), uncachedProgress);
            assertBinnedRange(uncachedPartial, true);

            SpectrogramLevels levels = new SpectrogramLevels();
            List<Integer> fullProgress = new ArrayList<>();
            AtomSpectraSpectrogramData full = levels.window(archive, 0, 36, 4, token, fullProgress::add, false);
            assertEquals(Arrays.asList(11, 22, 33, 44, 55, 66, 77, 88, 100), fullProgress);
            assertBinnedRange(full, false);

            List<Integer> cachedProgress = new ArrayList<>();
            AtomSpectraSpectrogramData cachedPartial = levels.window(archive, 16, 20, 4, token,
                    cachedProgress::add, false);
            assertTrue(cachedProgress.isEmpty());
            assertBinnedRange(cachedPartial, true);

            IOException unaligned = assertThrows(IOException.class,
                    () -> levels.window(archive, 2, 8, 4, token, ignoreProgress(), false));
            assertEquals("Unaligned spectrogram page", unaligned.getMessage());
            List<Integer> afterFailure = new ArrayList<>();
            levels.window(archive, 16, 20, 4, token, afterFailure::add, false);
            assertTrue(afterFailure.isEmpty());

            // Only the second file changes on disk; its full cached page must be rebuilt for every channel count.
            assertTrue(fileB.setLastModified(fileB.lastModified() + 2000));
            List<Integer> modifiedProgress = new ArrayList<>();
            AtomSpectraSpectrogramData modified = levels.window(archive, 0, 36, 4, token,
                    modifiedProgress::add, false);
            assertEquals(Arrays.asList(77, 88, 100), modifiedProgress);
            assertBinnedRange(modified, false);

            archive.live = true;
            try {
                AtomSpectraSpectrogramData raw = levels.window(archive, 0, 36, 1, token,
                        ignoreProgress(), false);
                AtomSpectraSpectrogramData.Snapshot snapshot = raw.takeSnapshot();
                assertEquals(2, snapshot.getSegments().size());
                AtomSpectraSpectrogramData.SegmentData rawA = snapshot.getSegments().get(0);
                AtomSpectraSpectrogramData.SegmentData rawB = snapshot.getSegments().get(1);
                assertEquals(24, rawA.getRowCount());
                assertEquals(24, rawA.chart.size());
                assertArrayEquals(new float[]{1f, 2f}, rawA.getSpectrogram().get(0), 0f);
                assertArrayEquals(new float[]{24f, 48f}, rawA.getSpectrogram().get(23), 0f);
                assertEquals(12, rawB.getRowCount());
                assertEquals(12, rawB.chart.size());
                assertArrayEquals(new float[]{1f, 2f, 3f}, rawB.getSpectrogram().get(0), 0f);
                assertArrayEquals(new float[]{12f, 24f, 36f}, rawB.getSpectrogram().get(11), 0f);
            } finally {
                archive.live = false;
            }

            SpectrogramMemory.trim();
            try {
                List<Integer> fallbackProgress = new ArrayList<>();
                AtomSpectraSpectrogramData fallback = levels.window(archive, 0, 36, 4, token,
                        fallbackProgress::add, false);
                assertEquals(Arrays.asList(11, 22, 33, 44, 55, 66, 77, 88, 100), fallbackProgress);
                assertBinnedRange(fallback, false);
                assertEquals(8, levels.pinchBin(partA, 8, Integer.MAX_VALUE));
            } finally {
                SpectrogramMemory.reset();
            }
        } finally {
            deleteLevelsDirectory(directory);
        }
    }

    private static int[] rasterColors() {
        return new int[]{Color.BLACK, 0xff400000, 0xff800000, Color.RED};
    }

    private static void addRasterRows(AtomSpectraSpectrogramData data, int channels, int firstRow, int count) {
        double[] grid = {0, 1};
        for (int row = firstRow; row < firstRow + count; row++) {
            long[] counts = new long[channels];
            for (int x = 0; x < channels; x++) counts[x] = (x + 3 * row) % 4;
            if (channels > 1) counts[channels - 1] = 0;
            data.addDelta(counts, 1, (row + 1) * 1000L, grid, RowTelemetry.EMPTY);
        }
    }

    private static AtomSpectraSpectrogramData rasterData(int channels, int rows) {
        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
        data.addWindowSegment(null, 8, 0, "raster");
        addRasterRows(data, channels, 0, rows);
        return data;
    }

    private static SpectrogramFrame rasterFrame(AtomSpectraSpectrogramData data) {
        return new SpectrogramFrame(data.takeSnapshot(), 1, 1, SpectrogramProjection.ORIGINAL);
    }

    private static void assertRasterMatchesSamples(SpectrogramRaster raster, SpectrogramFrame frame,
                                                   SpectrogramRaster.Style style) {
        assertNotNull(raster);
        int width = raster.image.getWidth();
        int y = 0;
        for (List<float[]> segment : frame.segments) {
            for (float[] samples : segment) {
                assertEquals(width, samples.length);
                for (int x = 0; x < width; x++) {
                    assertEquals("raster pixel at " + x + "," + y,
                            style.color(samples[x]), raster.image.getPixel(x, y));
                }
                y++;
            }
        }
        assertEquals(raster.image.getHeight(), y);
    }

    @Test public void rasterPreparationSkipsEmptySegmentsAndMatchesMixedNeighborSamples() throws Exception {
        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
        data.addWindowSegment(null, 8, 0, "empty-first");
        SpectrogramFrame empty = rasterFrame(data);
        CancellationToken token = new CancellationToken();
        int[] colors = rasterColors();
        SpectrogramRaster.Style style = new SpectrogramRaster.Style(colors, 0, 1.0 / (colors.length - 1), 0);

        assertTrue(empty.segments.get(0).isEmpty());
        assertNull(style.prepare(empty, token));
        assertNull(empty.raster);
        assertEquals(0, empty.segments.get(0).size());

        data.addWindowSegment(null, 8, 0, "samples");
        addRasterRows(data, 4, 0, 3);
        data.addWindowSegment(null, 8, 0, "empty-last");
        SpectrogramFrame mixed = rasterFrame(data);
        assertEquals(3, mixed.segments.size());
        assertTrue(mixed.segments.get(0).isEmpty());
        assertEquals(3, mixed.segments.get(1).size());
        assertTrue(mixed.segments.get(2).isEmpty());

        SpectrogramRaster raster = style.prepare(mixed, token);
        assertRasterMatchesSamples(raster, mixed, style);
        assertArrayEquals(new int[]{0, 0, 3}, raster.starts);
        assertEquals(4, raster.image.getWidth());
        assertEquals(3, raster.image.getHeight());
        assertEquals(colors[1], raster.image.getPixel(1, 0));
        assertEquals(colors[3], raster.image.getPixel(0, 1));
        assertEquals(colors[2], raster.image.getPixel(0, 2));
        assertNull(empty.raster);
        assertNull(style.prepare(empty, token));
    }

    @Test public void rasterPixelBudgetAllowsExactBoundaryAndFallsBackAboveItWithoutChangingNeighbors()
            throws Exception {
        int channels = 128, rows = 1024;
        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
        data.addWindowSegment(null, 8, 0, "pixel-budget");
        addRasterRows(data, channels, 0, rows - 1);
        SpectrogramFrame below = rasterFrame(data);
        addRasterRows(data, channels, rows - 1, 1);
        SpectrogramFrame exact = rasterFrame(data);
        addRasterRows(data, channels, rows, 1);
        SpectrogramFrame overRows = rasterFrame(data);
        SpectrogramFrame overWidth = rasterFrame(rasterData(channels + 1, rows));

        int[] colors = rasterColors();
        SpectrogramRaster.Style style = new SpectrogramRaster.Style(colors, 0, 1.0 / (colors.length - 1), 0);
        CancellationToken token = new CancellationToken();
        SpectrogramMemory.trim();
        try {
            SpectrogramRaster belowRaster = style.prepare(below, token);
            assertNotNull(belowRaster);
            assertEquals(channels, belowRaster.image.getWidth());
            assertEquals(rows - 1, belowRaster.image.getHeight());
            assertEquals(style.color(below.segments.get(0).get(rows - 2)[channels - 2]),
                    belowRaster.image.getPixel(channels - 2, rows - 2));

            SpectrogramRaster exactRaster = style.prepare(exact, token);
            assertRasterMatchesSamples(exactRaster, exact, style);
            assertArrayEquals(new int[]{0}, exactRaster.starts);
            assertEquals(131072, exactRaster.image.getWidth() * exactRaster.image.getHeight());
            assertNull(exact.raster);

            assertNull(style.prepare(overRows, token));
            assertNull(overRows.raster);
            assertEquals(rows + 1, overRows.segments.get(0).size());
            assertEquals(channels, overRows.segments.get(0).get(rows).length);
            assertEquals(1f, overRows.segments.get(0).get(rows)[1], 0f);

            assertNull(style.prepare(overWidth, token));
            assertNull(overWidth.raster);
            assertEquals(rows, overWidth.segments.get(0).size());
            assertEquals(channels + 1, overWidth.segments.get(0).get(rows - 1).length);
            assertEquals(2f, overWidth.segments.get(0).get(rows - 1)[1], 0f);

            SpectrogramRaster recovered = style.prepare(below, token);
            assertNotNull(recovered);
            assertEquals(channels, recovered.image.getWidth());
            assertEquals(rows - 1, recovered.image.getHeight());
            assertEquals(style.color(below.segments.get(0).get(0)[1]),
                    recovered.image.getPixel(1, 0));
            assertEquals(style.color(below.segments.get(0).get(rows - 2)[channels - 1]),
                    recovered.image.getPixel(channels - 1, rows - 2));
        } finally {
            SpectrogramMemory.reset();
        }
    }

    @Test public void balancedMemoryLimitsRasterAreaAndFitsAnOverBudgetFrameWithoutChangingPeaks()
            throws Exception {
        android.content.Context app = androidx.test.platform.app.InstrumentationRegistry
                .getInstrumentation().getTargetContext();
        android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        boolean configured = prefs.contains(SpectrogramMemory.KEY);
        int original = prefs.getInt(SpectrogramMemory.KEY, 0);
        int[] colors = rasterColors();
        SpectrogramRaster.Style style = new SpectrogramRaster.Style(colors, 0, 1.0 / 3, 0);
        CancellationToken token = new CancellationToken();
        try {
            prefs.edit().putInt(SpectrogramMemory.KEY, 1).apply();
            SpectrogramMemory.configure(app);
            assertEquals(1, SpectrogramMemory.profile());
            assertNull(style.prepare(rasterFrame(rasterData(8, 0)), token));
            SpectrogramFrame boundary = rasterFrame(rasterData(1024, 256));
            SpectrogramRaster exact = style.prepare(boundary, token);
            assertNotNull(exact);
            assertEquals(1024, exact.image.getWidth());
            assertEquals(256, exact.image.getHeight());
            assertEquals(colors[3], exact.image.getPixel(0, 1));

            SpectrogramFrame wide = rasterFrame(rasterData(1024, 257));
            assertNull(style.prepare(wide, token));
            SpectrogramRaster.Style fit = new SpectrogramRaster.Style(colors, 0, 1.0 / 3, 512);
            SpectrogramRaster reduced = fit.prepare(wide, token);
            assertNotNull(reduced);
            assertEquals(512, reduced.image.getWidth());
            assertEquals(257, reduced.image.getHeight());
            assertEquals(colors[3], reduced.image.getPixel(1, 0));
            assertEquals(1024, wide.segments.get(0).get(0).length);
            assertEquals(3f, wide.segments.get(0).get(0)[3], 0);
            assertNull(wide.raster);
        } finally {
            android.content.SharedPreferences.Editor restore = prefs.edit();
            if (configured) restore.putInt(SpectrogramMemory.KEY, original);
            else restore.remove(SpectrogramMemory.KEY);
            restore.apply();
            SpectrogramMemory.configure(app);
        }
    }

    @Test public void rasterRowCapFallsBackAbove2048EvenWithPixelBudgetRoom() throws Exception {
        int channels = 4, rows = 2048;
        AtomSpectraSpectrogramData data = rasterData(channels, rows);
        SpectrogramFrame atCap = rasterFrame(data);
        addRasterRows(data, channels, rows, 1);
        SpectrogramFrame aboveCap = rasterFrame(data);
        int[] colors = rasterColors();
        SpectrogramRaster.Style style = new SpectrogramRaster.Style(colors, 0, 1.0 / (colors.length - 1), 0);
        CancellationToken token = new CancellationToken();
        SpectrogramMemory.trim();
        try {
            assertTrue((long) (rows + 1) * channels < 131072L);
            assertNull(style.prepare(aboveCap, token));
            assertNull(aboveCap.raster);
            assertEquals(rows + 1, aboveCap.segments.get(0).size());
            assertEquals(1f, aboveCap.segments.get(0).get(rows)[1], 0f);

            SpectrogramRaster raster = style.prepare(atCap, token);
            assertRasterMatchesSamples(raster, atCap, style);
            assertArrayEquals(new int[]{0}, raster.starts);
            assertEquals(channels * rows, raster.image.getWidth() * raster.image.getHeight());
            assertNull(atCap.raster);
            assertNotNull(style.prepare(atCap, token));
        } finally {
            SpectrogramMemory.reset();
        }
    }

    private static void assertBinnedRange(AtomSpectraSpectrogramData page, boolean partial) {
        AtomSpectraSpectrogramData.Snapshot snapshot = page.takeSnapshot();
        assertEquals(2, snapshot.getSegments().size());
        AtomSpectraSpectrogramData.SegmentData a = snapshot.getSegments().get(0);
        AtomSpectraSpectrogramData.SegmentData b = snapshot.getSegments().get(1);
        float[][] ratesA = {{2.5f, 5f}, {6.5f, 13f}, {10.5f, 21f}, {14.5f, 29f}, {18.5f, 37f}, {22.5f, 45f}};
        long[] timesA = {4000, 8000, 12000, 16000, 20000, 24000};
        float[][] ratesB = {{2.5f, 5f, 7.5f}, {6.5f, 13f, 19.5f}, {10.5f, 21f, 31.5f}};
        long[] timesB = {4000, 8000, 12000};
        int first = partial ? 4 : 0;
        int count = partial ? 2 : 6;
        assertEquals(partial ? 8 : 24, a.getRowCount());
        assertEquals(count, a.chart.size());
        assertEquals(count, a.getSpectrogram().size());
        for (int i = 0; i < count; i++) {
            assertEquals(4.0, a.getDurations().get(i).doubleValue(), 0);
            assertEquals(Long.valueOf(timesA[first + i]), a.getTimestamps().get(i));
            assertArrayEquals(ratesA[first + i], a.getSpectrogram().get(i), 0f);
        }
        assertEquals(12, b.getRowCount());
        assertEquals(3, b.chart.size());
        for (int i = 0; i < 3; i++) {
            assertEquals(4.0, b.getDurations().get(i).doubleValue(), 0);
            assertEquals(Long.valueOf(timesB[i]), b.getTimestamps().get(i));
            assertArrayEquals(ratesB[i], b.getSpectrogram().get(i), 0f);
        }
        List<AtomSpectraSpectrogramData.SegmentExportRange> ranges = snapshot.resolveExportRanges(0, 0, 1, 11);
        assertEquals(2, ranges.size());
        assertEquals(partial ? 16 : 0, ranges.get(0).fileFromDelta);
        assertEquals(23, ranges.get(0).fileToDelta);
        assertEquals(0, ranges.get(1).fileFromDelta);
        assertEquals(11, ranges.get(1).fileToDelta);
    }

    @Test public void smallLevelCacheKeepsOnlyCompleteFittedPagesAndRejectsStalePublication() throws Exception {
        File directory = Files.createTempDirectory("aswf-levels-cache-").toFile();
        try {
            SpectrogramMemory.reset();
            int budget = SpectrogramMemory.levelRows();
            assertTrue(budget >= 24);
            File fileA = writeLevelsFile(directory, "cache.aswf", 2, 24);
            SpectrogramArchive archive = new SpectrogramArchive();
            SpectrogramArchive.Part partA = levelsPart(fileA);
            archive.append(partA);
            CancellationToken token = new CancellationToken();

            SpectrogramLevels levels = new SpectrogramLevels();
            assertEquals(4, levels.pinchBin(partA, 4, budget));
            assertEquals(1, levels.pinchBin(partA, 1, Integer.MAX_VALUE));
            levels.window(archive, 0, 24, 2, token, ignoreProgress(), false); // 12 rows
            assertEquals(2, levels.pinchBin(partA, 4, budget));
            assertEquals(4, levels.pinchBin(partA, 4, 11));
            assertEquals(8, levels.pinchBin(partA, 8, budget));
            levels.window(archive, 0, 24, 12, token, ignoreProgress(), false); // 2 rows
            assertEquals(12, levels.pinchBin(partA, 10, budget)); // retained 14
            levels.window(archive, 0, 12, 6, token, ignoreProgress(), false); // partial, 2 rows
            // A partial page cannot serve a full overview, even if its pitch is closer.
            assertEquals(2, levels.pinchBin(partA, 4, Integer.MAX_VALUE));
            levels.window(archive, 0, 24, 1, token, ignoreProgress(), false); // raw, 24 rows
            assertEquals(10, levels.pinchBin(partA, 10, 39)); // retained 40
            assertEquals(12, levels.pinchBin(partA, 10, 40));
            levels.retainOverview(Integer.MAX_VALUE); // drops partial bin 6 and raw bin 1
            assertEquals(10, levels.pinchBin(partA, 10, 13)); // retained 14
            assertEquals(12, levels.pinchBin(partA, 10, 14));
            assertEquals(2, levels.pinchBin(partA, 4, Integer.MAX_VALUE));

            // Fitted pages: the partial-sized full page is evicted before the overview, then only the overview remains.
            levels.clear();
            assertEquals(4, levels.pinchBin(partA, 4, Integer.MAX_VALUE));
            levels.window(archive, 0, 24, 3, token, ignoreProgress(), true); // overview, 8 rows
            levels.window(archive, 0, 24, 12, token, ignoreProgress(), false); // full, 2 rows
            levels.window(archive, 0, 24, 4, token, ignoreProgress(), false); // full, 6 rows
            levels.retainOverview(10); // retained 16 -> 10: bin 4 is oversized for target / 5
            assertEquals(4, levels.pinchBin(partA, 4, 9)); // retained 10
            assertEquals(3, levels.pinchBin(partA, 4, 10)); // bin 4 gone, bin 3 remains the closest
            levels.clear();
            levels.window(archive, 0, 24, 3, token, ignoreProgress(), true); // overview, 8 rows
            levels.window(archive, 0, 24, 24, token, ignoreProgress(), false); // fitted full page, 1 row
            assertEquals(24, levels.pinchBin(partA, 32, Integer.MAX_VALUE));
            assertEquals(3, levels.pinchBin(partA, 4, Integer.MAX_VALUE));
            levels.retainOverview(5); // small fitted page first, overview last
            assertEquals(32, levels.pinchBin(partA, 32, Integer.MAX_VALUE));
            assertEquals(4, levels.pinchBin(partA, 4, Integer.MAX_VALUE));

            // Clearing during a read invalidates the captured epoch, so nothing made by that read is retained.
            levels.clear();
            List<Integer> invalidatedProgress = new ArrayList<>();
            boolean[] invalidated = {false};
            AtomSpectraSpectrogramData invalidatedRead = levels.window(archive, 0, 24, 4, token, value -> {
                invalidatedProgress.add(value);
                if (!invalidated[0]) {
                    levels.clear();
                    invalidated[0] = true;
                }
            }, false);
            assertEquals(Arrays.asList(16, 33, 50, 66, 83, 100), invalidatedProgress);
            assertEquals(6, invalidatedRead.takeSnapshot().getSegments().get(0).chart.size());
            List<Integer> cleanRetry = new ArrayList<>();
            levels.window(archive, 0, 24, 4, token, cleanRetry::add, false);
            assertEquals(invalidatedProgress, cleanRetry);

            // A published overview caches both its levels and block sums; the second call reads nothing.
            partA.blocks = null;
            List<Integer> overviewProgress = new ArrayList<>();
            AtomSpectraSpectrogramData overview = levels.window(archive, 0, 24, 8, token,
                    overviewProgress::add, true);
            assertEquals(Arrays.asList(33, 66, 100), overviewProgress);
            assertEquals(3, overview.takeSnapshot().getSegments().get(0).chart.size());
            SpectrogramBlockSums published = partA.blocks;
            assertNotNull(published);
            List<Integer> overviewHit = new ArrayList<>();
            levels.window(archive, 0, 24, 8, token, overviewHit::add, true);
            assertTrue(overviewHit.isEmpty());
            assertSame(published, partA.blocks);

            // Changing the file while its overview is read prevents the block sums and levels from being published as current.
            partA.blocks = null;
            SpectrogramLevels stale = new SpectrogramLevels();
            long initialModified = fileA.lastModified();
            List<Integer> changedProgress = new ArrayList<>();
            boolean[] changed = {false};
            AtomSpectraSpectrogramData changedRead = stale.window(archive, 0, 24, 8, token, value -> {
                changedProgress.add(value);
                if (!changed[0]) {
                    assertTrue(fileA.setLastModified(initialModified + 4000));
                    changed[0] = true;
                }
            }, true);
            assertEquals(Arrays.asList(33, 66, 100), changedProgress);
            assertEquals(3, changedRead.takeSnapshot().getSegments().get(0).chart.size());
            assertNull(partA.blocks);
            List<Integer> changedRetryProgress = new ArrayList<>();
            stale.window(archive, 0, 24, 8, token, changedRetryProgress::add, true);
            assertEquals(changedProgress, changedRetryProgress);
            assertNotNull(partA.blocks);

            // The same guard applies when the cache generation moves during a full overview scan.
            partA.blocks = null;
            SpectrogramLevels raced = new SpectrogramLevels();
            List<Integer> racedProgress = new ArrayList<>();
            boolean[] racedOnce = {false};
            raced.window(archive, 0, 24, 8, token, value -> {
                racedProgress.add(value);
                if (!racedOnce[0]) {
                    raced.clear();
                    racedOnce[0] = true;
                }
            }, true);
            assertNull(partA.blocks);
            List<Integer> racedRetry = new ArrayList<>();
            raced.window(archive, 0, 24, 8, token, racedRetry::add, true);
            assertEquals(racedProgress, racedRetry);
            assertNotNull(partA.blocks);

            // One row more than the level budget is returned to the caller but is never retained.
            int count = 2 * (budget + 1);
            File fileB = writeLevelsFile(directory, "over-budget.aswf", 1, count);
            SpectrogramArchive large = new SpectrogramArchive();
            large.append(levelsPart(fileB));
            SpectrogramLevels noRoom = new SpectrogramLevels();
            List<Integer> firstAttempt = new ArrayList<>();
            AtomSpectraSpectrogramData built = noRoom.window(large, 0, count, 2, token,
                    firstAttempt::add, false);
            assertFalse(firstAttempt.isEmpty());
            AtomSpectraSpectrogramData.Snapshot page = built.takeSnapshot();
            assertEquals(count, page.getSegments().get(0).getRowCount());
            assertEquals(budget + 1, page.getSegments().get(0).chart.size());
            assertEquals(1.5f, page.getSegments().get(0).getSpectrogram().get(0)[0], 0f);
            assertEquals((float) ((2L * count - 1) / 2.0),
                    page.getSegments().get(0).getSpectrogram().get(budget)[0], 0f);
            List<Integer> secondAttempt = new ArrayList<>();
            noRoom.window(large, 0, count, 2, token, secondAttempt::add, false);
            assertEquals(firstAttempt, secondAttempt);
        } finally {
            SpectrogramMemory.reset();
            deleteLevelsDirectory(directory);
        }
    }

    @Test public void overviewPublishesAllThreeFittedLevelsAndReusesThemWithoutRefilling() throws Exception {
        Path directory = Files.createTempDirectory("spectrogram-levels-");
        File file = directory.resolve("levels.aswf").toFile();
        try {
            writeRows(file, 144, new long[]{10, 20});
            SpectrogramArchive archive = new SpectrogramArchive();
            SpectrogramArchive.Part part = new SpectrogramArchive.Part(file, 8, new CancellationToken());
            archive.append(part);
            assertTrue("The three fitted levels must fit the row cache", SpectrogramMemory.levelRows() >= 18);
            assertTrue("The finest fitted level must fit one page", SpectrogramMemory.rows() >= 12);

            List<Integer> progress = new ArrayList<>();
            AtomSpectraSpectrogramData overview = archive.levels.window(archive, 0, (int) archive.total, 72,
                    new CancellationToken(), pct -> progress.add(pct), true);
            assertFalse(progress.isEmpty());
            assertNotNull(part.blocks);
            assertTrue(part.blocks.current(part));
            assertEquals(144, overview.rowCount());

            AtomSpectraSpectrogramData.SegmentData coarse = overview.takeSnapshot().getSegments().get(0);
            assertEquals(72, coarse.stride);
            assertEquals(2, coarse.getSpectrogram().size());
            for (float[] row : coarse.getSpectrogram())
                assertArrayEquals(new float[]{10, 20}, row, 0);

            for (int bin : new int[]{36, 12}) {
                List<Integer> cachedProgress = new ArrayList<>();
                AtomSpectraSpectrogramData fitted = archive.levels.window(archive, 0, (int) archive.total, bin,
                        new CancellationToken(), pct -> cachedProgress.add(pct), false);
                AtomSpectraSpectrogramData.SegmentData segment = fitted.takeSnapshot().getSegments().get(0);
                assertEquals(144, fitted.rowCount());
                assertEquals(bin, segment.stride);
                assertEquals(144 / bin, segment.getSpectrogram().size());
                assertTrue("Published level " + bin + " was refilled", cachedProgress.isEmpty());
                for (float[] row : segment.getSpectrogram())
                    assertArrayEquals(new float[]{10, 20}, row, 0);
            }
        } finally {
            deleteTree(directory);
        }
    }

    @Test public void grownSnapshotReusesTheCachedIncompleteFinalWindowPrefix() throws Exception {
        Path directory = Files.createTempDirectory("spectrogram-tail-");
        File firstFile = directory.resolve("first.aswf").toFile();
        File secondFile = directory.resolve("second.aswf").toFile();
        try {
            writeRows(firstFile, 144, new long[]{10, 20});
            writeRows(secondFile, 72, new long[]{30, 40});
            SpectrogramArchive archive = new SpectrogramArchive();
            SpectrogramArchive.Part first = new SpectrogramArchive.Part(firstFile, 8, new CancellationToken());
            archive.append(first);
            assertEquals(144, archive.total);

            List<Integer> initialProgress = new ArrayList<>();
            AtomSpectraSpectrogramData tail = archive.levels.window(archive, 72, 144, 24,
                    new CancellationToken(), pct -> initialProgress.add(pct), false);
            assertFalse(initialProgress.isEmpty());
            assertEquals(72, tail.rowCount());
            AtomSpectraSpectrogramData.SegmentData prefix = tail.takeSnapshot().getSegments().get(0);
            assertEquals(72, prefix.getRowCount());
            assertEquals(24, prefix.stride);
            assertEquals(3, prefix.getSpectrogram().size());
            for (float[] row : prefix.getSpectrogram())
                assertArrayEquals(new float[]{10, 20}, row, 0);

            SpectrogramArchive.Part second = new SpectrogramArchive.Part(secondFile, 8, new CancellationToken());
            archive.append(second);
            assertEquals(216, archive.total);
            List<Integer> resumedProgress = new ArrayList<>();
            AtomSpectraSpectrogramData grown = archive.levels.window(archive, 72, 144, 24,
                    new CancellationToken(), pct -> resumedProgress.add(pct), false);
            assertEquals(144, grown.rowCount());
            assertEquals(3, resumedProgress.size());
            assertEquals(66, resumedProgress.get(0).intValue());
            assertEquals(100, resumedProgress.get(2).intValue());

            AtomSpectraSpectrogramData.Snapshot page = grown.takeSnapshot();
            assertEquals(2, page.getSegments().size());
            AtomSpectraSpectrogramData.SegmentData reused = page.getSegments().get(0);
            AtomSpectraSpectrogramData.SegmentData added = page.getSegments().get(1);
            assertEquals(72, reused.getRowCount());
            assertEquals(72, added.getRowCount());
            assertEquals(24, reused.stride);
            assertEquals(24, added.stride);
            assertEquals(3, reused.getSpectrogram().size());
            assertEquals(3, added.getSpectrogram().size());
            for (float[] row : reused.getSpectrogram())
                assertArrayEquals(new float[]{10, 20}, row, 0);
            for (float[] row : added.getSpectrogram())
                assertArrayEquals(new float[]{30, 40}, row, 0);
        } finally {
            deleteTree(directory);
        }
    }

    @Test public void sourceReplacementRebindsImportedPageWithoutLosingPreparedRows() throws Exception {
        Path directory = Files.createTempDirectory("spectrogram-source-");
        File file = directory.resolve("history.aswf").toFile();
        try {
            writeRows(file, 5, new long[]{3, 7});
            AtomSpectraSpectrogramData loaded = new AtomSpectraSpectrogramData();
            loaded.addWindowSegment(null, 8, 0, "A");
            loaded.addDelta(new long[]{6, 4}, 1, 2000, new double[]{0, 1}, RowTelemetry.EMPTY);
            assertNotNull(loaded.prepare(1, 1));

            SpectrogramArchive previous = new SpectrogramArchive();
            previous.live = true;
            AtomSpectraSpectrogramData target = new AtomSpectraSpectrogramData();
            target.replace(loaded, previous, 0);

            SpectrogramArchive source = new SpectrogramArchive();
            source.append(new SpectrogramArchive.Part(file, 8, new CancellationToken()));
            target.replace(loaded, source, 1);
            AtomSpectraSpectrogramData.Snapshot snapshot = target.takeSnapshot();
            assertSame(source, snapshot.source);
            assertEquals(1, snapshot.firstRow());
            assertEquals(1, snapshot.rowCount());
            assertEquals(5, snapshot.totalRows());
            assertArrayEquals(new double[]{6, 4}, snapshot.averageSpectrum(0, 0, 0, 0), 0);
            assertSame(snapshot, target.takeSnapshot());

            AtomSpectraSpectrogramView.SelectionBound located = snapshot.project(1);
            assertNotNull(located);
            assertTrue(source.contains(located));
            SpectrogramArchive.Range range = snapshot.range(located, located);
            assertNotNull(range);
            assertEquals(1, range.first);
            assertEquals(1, range.last);
            assertEquals(1, range.ranges.size());
            assertEquals(1, range.ranges.get(0).fileFromDelta);
            assertEquals(1, range.ranges.get(0).fileToDelta);
        } finally {
            deleteTree(directory);
        }
    }

    private static File writeCalibrationRows(Path directory, String name, int rows) throws IOException {
        File file = directory.resolve(name).toFile();
        try (aswf.AswfWriter.WriterSession writer = aswf.AswfWriter.createLive(file.getPath(), 2)) {
            for (int i = 0; i < rows; i++) {
                double[] calibration = i % 2 == 0 ? new double[]{1, 0} : new double[]{2, 0};
                writer.write(aswf.Spectrum.of((i + 1) * 10_000_000L, 1_000_000L, 1, i, 255,
                        new long[]{i + 1, 2L * (i + 1)}, calibration, null));
            }
            writer.complete();
        }
        return file;
    }

    @Test public void mixedCalibrationGroupsKeepTimeAndZoomRestoresEveryOriginalCount()
            throws Exception {
        Path directory = Files.createTempDirectory("aswf-fit-incompatible-");
        try {
            File file = writeCalibrationRows(directory, "calibrations.aswf", 32);
            SpectrogramMemory.reset();
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.append(levelsPart(file));
            CancellationToken token = new CancellationToken();
            AtomSpectraSpectrogramData grouped = archive.levels.window(archive, 0, 32, 2, token,
                    ignoreProgress(), true);
            AtomSpectraSpectrogramData.Snapshot overview = grouped.takeSnapshot();
            AtomSpectraSpectrogramData.SegmentData coarse = overview.getSegments().get(0);
            assertEquals(2, overview.stride());
            assertEquals(16, coarse.getSpectrogram().size());
            for (int i = 0; i < 16; i++) {
                assertEquals((i + 1) * 2000L, (long) coarse.getTimestamps().get(i));
                assertEquals(0f, coarse.getDurations().get(i), 0f);
                assertArrayEquals(new float[]{0f, 0f}, coarse.getSpectrogram().get(i), 0f);
            }

            AtomSpectraSpectrogramData retry = archive.levels.window(archive, 0, 32, 1, token,
                    ignoreProgress(), true);
            AtomSpectraSpectrogramData.Snapshot snapshot = retry.takeSnapshot();
            AtomSpectraSpectrogramData.SegmentData raw = snapshot.getSegments().get(0);
            assertEquals(1, snapshot.stride());
            assertEquals(32, raw.getRowCount());
            assertEquals(32, raw.chart.size());
            assertEquals(32, raw.getSpectrogram().size());
            assertArrayEquals(new float[]{1f, 2f}, raw.getSpectrogram().get(0), 0f);
            for (int i = 0; i < 32; i++) {
                assertEquals((i + 1) * 1000L, (long) raw.getTimestamps().get(i));
                assertEquals(1f, raw.getDurations().get(i), 0f);
                assertArrayEquals(new float[]{i + 1, 2 * (i + 1)}, raw.getSpectrogram().get(i), 0f);
            }
        } finally {
            SpectrogramMemory.reset();
            deleteTree(directory);
        }
    }

    private static final class BalancedLevels implements AutoCloseable {
        private final android.content.Context app =
                androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().getTargetContext();
        private final android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(app);
        private final int old = prefs.getInt(SpectrogramMemory.KEY, -1);

        BalancedLevels() { this(1); }

        BalancedLevels(int mode) {
            SpectrogramMemory.reset();
            prefs.edit().putInt(SpectrogramMemory.KEY, mode).apply();
            SpectrogramMemory.configure(app);
        }

        @Override public void close() {
            SpectrogramMemory.reset();
            if (old < 0) prefs.edit().remove(SpectrogramMemory.KEY).apply();
            else prefs.edit().putInt(SpectrogramMemory.KEY, old).apply();
            SpectrogramMemory.configure(app);
        }
    }

    @Test public void halvedDetailLevelsKeepAlignedPartialTailAcrossWindowChanges() throws Exception {
        Path directory = Files.createTempDirectory("spectrogram-levels-tail-");
        try (BalancedLevels ignored = new BalancedLevels()) {
            File file = directory.resolve("tail.aswf").toFile();
            writeRows(file, 144, new long[]{10, 20});
            SpectrogramArchive archive = new SpectrogramArchive();
            SpectrogramArchive.Part part = new SpectrogramArchive.Part(file, 8, new CancellationToken());
            archive.append(part);
            CancellationToken token = new CancellationToken();
            SpectrogramLevels levels = new SpectrogramLevels();
            List<Integer> progress = new ArrayList<>();
            AtomSpectraSpectrogramData full = levels.window(archive, 0, 144, 64, token, progress::add, true);
            assertFalse(progress.isEmpty());
            AtomSpectraSpectrogramData.SegmentData all = full.takeSnapshot().getSegments().get(0);
            assertEquals(144, full.rowCount());
            assertEquals(64, all.stride);
            assertEquals(3, all.getSpectrogram().size());
            assertEquals(64f, all.getDurations().get(0), 0f);
            assertEquals(64f, all.getDurations().get(1), 0f);
            assertEquals(16f, all.getDurations().get(2), 0f);
            for (float[] row : all.getSpectrogram()) assertArrayEquals(new float[]{10, 20}, row, 0f);
            assertEquals(32, levels.pinchBin(part, 30, Integer.MAX_VALUE));
            assertEquals(16, levels.pinchBin(part, 14, Integer.MAX_VALUE));
            List<Integer> hit = new ArrayList<>();
            AtomSpectraSpectrogramData shortened = levels.window(archive, 0, 100, 64, token, hit::add, false);
            assertTrue(hit.isEmpty());
            AtomSpectraSpectrogramData.SegmentData head = shortened.takeSnapshot().getSegments().get(0);
            assertEquals(128, shortened.rowCount());
            assertEquals(2, head.getSpectrogram().size());
            for (float[] row : head.getSpectrogram()) assertArrayEquals(new float[]{10, 20}, row, 0f);
            AtomSpectraSpectrogramData shifted = levels.window(archive, 64, 80, 64, token, ignoreProgress(), false);
            AtomSpectraSpectrogramData.SegmentData tail = shifted.takeSnapshot().getSegments().get(0);
            assertEquals(80, shifted.rowCount());
            assertEquals(2, tail.getSpectrogram().size());
            assertEquals(64f, tail.getDurations().get(0), 0f);
            assertEquals(16f, tail.getDurations().get(1), 0f);
            for (float[] row : tail.getSpectrogram()) assertArrayEquals(new float[]{10, 20}, row, 0f);
        } finally {
            SpectrogramMemory.reset();
            deleteTree(directory);
        }
    }

    @Test public void detailLevelsRespectBudgetAndReleaseCacheUnderMemoryPressure() throws Exception {
        Path directory = Files.createTempDirectory("spectrogram-levels-limit-");
        try (BalancedLevels ignored = new BalancedLevels()) {
            int budget = SpectrogramMemory.levelRows();
            assertTrue(budget > 0);
            CancellationToken token = new CancellationToken();
            int groups = budget / 3 + 1, rows = groups * 8;
            File budgetFile = directory.resolve("budget.aswf").toFile();
            writeRows(budgetFile, rows, new long[]{10, 20});
            SpectrogramArchive budgetArchive = new SpectrogramArchive();
            budgetArchive.append(new SpectrogramArchive.Part(budgetFile, 8, token));
            SpectrogramLevels budgetLevels = new SpectrogramLevels();
            AtomSpectraSpectrogramData budgetPage = budgetLevels.window(budgetArchive, 0, rows, 8, token,
                    ignoreProgress(), true);
            AtomSpectraSpectrogramData.SegmentData budgetCoarse =
                    budgetPage.takeSnapshot().getSegments().get(0);
            assertEquals(rows, budgetCoarse.getRowCount());
            assertEquals(groups, budgetCoarse.getSpectrogram().size());
            assertEquals(8, budgetCoarse.stride);
            for (float[] row : budgetCoarse.getSpectrogram()) assertArrayEquals(new float[]{10, 20}, row, 0f);
            assertEquals(8, budgetLevels.pinchBin(budgetArchive.snapshot().get(0), 6, Integer.MAX_VALUE));
            // Under explicit memory pressure no fitted page should remain available.
            SpectrogramMemory.trim();
            AtomSpectraSpectrogramData fallback = budgetLevels.window(budgetArchive, 0, rows, 8, token,
                    ignoreProgress(), true);
            assertEquals(rows, fallback.takeSnapshot().rowCount());
            assertEquals(6, budgetLevels.pinchBin(budgetArchive.snapshot().get(0), 6, Integer.MAX_VALUE));
        } finally {
            SpectrogramMemory.reset();
            deleteTree(directory);
        }
    }

    @Test public void fittedLevelEvictionReleasesFirstEqualRankDetailBeforeOverviewAndCoarserFit() throws Exception {
        Path directory = Files.createTempDirectory("spectrogram-levels-evict-");
        try (BalancedLevels ignored = new BalancedLevels()) {
            File file = directory.resolve("evict.aswf").toFile();
            writeRows(file, 24, new long[]{10, 20});
            SpectrogramArchive archive = new SpectrogramArchive();
            SpectrogramArchive.Part part = new SpectrogramArchive.Part(file, 8, new CancellationToken());
            archive.append(part);
            CancellationToken token = new CancellationToken();
            SpectrogramLevels levels = new SpectrogramLevels();
            levels.window(archive, 0, 24, 3, token, ignoreProgress(), true);
            levels.window(archive, 0, 24, 12, token, ignoreProgress(), false);
            levels.window(archive, 0, 24, 24, token, ignoreProgress(), false);
            assertEquals(12, levels.pinchBin(part, 11, Integer.MAX_VALUE));
            levels.retainOverview(10);
            assertEquals(11, levels.pinchBin(part, 11, Integer.MAX_VALUE));
            assertEquals(3, levels.pinchBin(part, 4, Integer.MAX_VALUE));
            assertEquals(24, levels.pinchBin(part, 23, Integer.MAX_VALUE));
        } finally {
            SpectrogramMemory.reset();
            deleteTree(directory);
        }
    }

    @Test public void partialOverviewKeepsOnlyRequestedLevelAndNeverPublishesBlockSums() throws Exception {
        Path directory = Files.createTempDirectory("spectrogram-levels-partial-overview-");
        try (BalancedLevels ignored = new BalancedLevels()) {
            File file = directory.resolve("partial-overview.aswf").toFile();
            writeRows(file, 144, new long[]{10, 20});
            SpectrogramArchive archive = new SpectrogramArchive();
            SpectrogramArchive.Part part = new SpectrogramArchive.Part(file, 8, new CancellationToken());
            archive.append(part);
            CancellationToken token = new CancellationToken();
            SpectrogramLevels levels = new SpectrogramLevels();
            List<Integer> progress = new ArrayList<>();
            AtomSpectraSpectrogramData prefix = levels.window(archive, 0, 100, 4, token, progress::add, true);
            assertEquals(25, progress.size());
            for (int i = 0; i < progress.size(); i++) assertEquals((i + 1) * 4, progress.get(i).intValue());
            AtomSpectraSpectrogramData.SegmentData head = prefix.takeSnapshot().getSegments().get(0);
            assertEquals(100, head.getRowCount());
            assertEquals(4, head.stride);
            assertEquals(25, head.getSpectrogram().size());
            assertNull(part.blocks);
            for (int i = 0; i < 25; i++) {
                assertEquals(4f, head.getDurations().get(i), 0f);
                assertArrayEquals(new float[]{10, 20}, head.getSpectrogram().get(i), 0f);
            }
            AtomSpectraSpectrogramData shifted = levels.window(archive, 32, 64, 8, token, ignoreProgress(), true);
            AtomSpectraSpectrogramData.SegmentData tail = shifted.takeSnapshot().getSegments().get(0);
            assertEquals(64, tail.getRowCount());
            assertEquals(8, tail.stride);
            assertEquals(8, tail.getSpectrogram().size());
            assertNull(part.blocks);
            for (int i = 0; i < 8; i++) {
                assertEquals(8f, tail.getDurations().get(i), 0f);
                assertArrayEquals(new float[]{10, 20}, tail.getSpectrogram().get(i), 0f);
            }
        } finally {
            deleteTree(directory);
        }
    }

    @Test public void shrinkUnderBudgetEvictsRawAndPartialPagesBeforeReusableLevels() throws Exception {
        Path directory = Files.createTempDirectory("spectrogram-levels-shrink-");
        try (BalancedLevels ignored = new BalancedLevels()) {
            int budget = SpectrogramMemory.levelRows();
            assertTrue(budget >= 32);
            long[] counts = {10, 20};
            CancellationToken token = new CancellationToken();
            File rawFile = directory.resolve("raw.aswf").toFile();
            writeRows(rawFile, budget, counts);
            SpectrogramArchive rawArchive = new SpectrogramArchive();
            SpectrogramArchive.Part rawPart = new SpectrogramArchive.Part(rawFile, 8, token);
            rawArchive.append(rawPart);
            SpectrogramLevels rawLevels = new SpectrogramLevels();
            AtomSpectraSpectrogramData rawPage = rawLevels.window(rawArchive, 0, budget, 1, token,
                    ignoreProgress(), false);
            AtomSpectraSpectrogramData.SegmentData raw = rawPage.takeSnapshot().getSegments().get(0);
            assertEquals(budget, raw.getRowCount());
            assertEquals(1, raw.stride);
            assertEquals(budget, raw.getSpectrogram().size());
            assertArrayEquals(new float[]{10, 20}, raw.getSpectrogram().get(budget - 1), 0f);
            rawLevels.window(rawArchive, 0, budget, 2, token, ignoreProgress(), false);
            int detailRows = 1 + (budget - 1) / 2;
            assertEquals(2, rawLevels.pinchBin(rawPart, 3, detailRows));
            int total = 2 * budget;
            File partialFile = directory.resolve("partial.aswf").toFile();
            writeRows(partialFile, total, counts);
            int prefixRaw = budget - budget % 2;
            SpectrogramArchive prefixArchive = new SpectrogramArchive();
            SpectrogramArchive.Part prefixPart = new SpectrogramArchive.Part(partialFile, 8, token);
            prefixArchive.append(prefixPart);
            SpectrogramLevels prefixLevels = new SpectrogramLevels();
            AtomSpectraSpectrogramData prefix = prefixLevels.window(prefixArchive, 0, prefixRaw, 2, token,
                    ignoreProgress(), false);
            AtomSpectraSpectrogramData.SegmentData prefixSegment = prefix.takeSnapshot().getSegments().get(0);
            assertEquals(prefixRaw, prefixSegment.getRowCount());
            assertEquals(2, prefixSegment.stride);
            assertEquals(prefixRaw / 2, prefixSegment.getSpectrogram().size());
            assertArrayEquals(new float[]{10, 20}, prefixSegment.getSpectrogram().get(prefixRaw / 2 - 1), 0f);
            int fullRows = 1 + (total - 1) / 3;
            AtomSpectraSpectrogramData full = prefixLevels.window(prefixArchive, 0, total, 3, token,
                    ignoreProgress(), false);
            AtomSpectraSpectrogramData.SegmentData fullSegment = full.takeSnapshot().getSegments().get(0);
            assertEquals(total, fullSegment.getRowCount());
            assertEquals(3, fullSegment.stride);
            assertEquals(fullRows, fullSegment.getSpectrogram().size());
            assertEquals((float) (total % 3 == 0 ? 3 : total % 3),
                    fullSegment.getDurations().get(fullRows - 1), 0f);
            assertEquals(3, prefixLevels.pinchBin(prefixPart, 4, fullRows));
            SpectrogramArchive shiftedArchive = new SpectrogramArchive();
            SpectrogramArchive.Part shiftedPart = new SpectrogramArchive.Part(partialFile, 8, token);
            shiftedArchive.append(shiftedPart);
            SpectrogramLevels shiftedLevels = new SpectrogramLevels();
            int start = budget - budget % 2;
            AtomSpectraSpectrogramData shifted = shiftedLevels.window(shiftedArchive, start, budget, 2, token,
                    ignoreProgress(), false);
            AtomSpectraSpectrogramData.SegmentData shiftedSegment = shifted.takeSnapshot().getSegments().get(0);
            int shiftedRaw = total - start;
            assertEquals(shiftedRaw, shiftedSegment.getRowCount());
            assertEquals(2, shiftedSegment.stride);
            assertEquals(shiftedRaw / 2, shiftedSegment.getSpectrogram().size());
            assertEquals(2f, shiftedSegment.getDurations().get(shiftedRaw / 2 - 1), 0f);
            assertArrayEquals(new float[]{10, 20}, shiftedSegment.getSpectrogram().get(0), 0f);
            shiftedLevels.window(shiftedArchive, 0, total, 3, token, ignoreProgress(), false);
            assertEquals(3, shiftedLevels.pinchBin(shiftedPart, 4, fullRows));
        } finally {
            deleteTree(directory);
        }
    }

    @Test public void overviewRespectsTrimBetweenBudgetSnapshotAndDetailAllocation() throws Exception {
        Path directory = Files.createTempDirectory("spectrogram-levels-trim-");
        try (BalancedLevels ignored = new BalancedLevels(0)) {
            for (int bin : new int[]{8, 72}) {
                SpectrogramMemory.reset();
                int groups = bin == 8 ? 257 : 86;
                int rows = groups * bin;
                File file = directory.resolve("trim-" + bin + ".aswf").toFile();
                writeRows(file, rows, new long[]{10, 20});
                SpectrogramArchive archive = new SpectrogramArchive();
                SpectrogramArchive.Part part = new SpectrogramArchive.Part(file, 8, new CancellationToken());
                archive.append(part);
                assertTrue(SpectrogramMemory.levelRows() >= 602);
                CancellationToken trimAfterBudget = new CancellationToken() {
                    @Override public void check() throws java.io.InterruptedIOException {
                        super.check();
                        SpectrogramMemory.trim();
                    }
                };
                List<Integer> progress = new ArrayList<>();
                AtomSpectraSpectrogramData overview = archive.levels.window(archive, 0, rows, bin,
                        trimAfterBudget, progress::add, true);
                assertEquals(2, SpectrogramMemory.profile());
                assertEquals(100, progress.get(progress.size() - 1).intValue());
                AtomSpectraSpectrogramData.SegmentData coarse = overview.takeSnapshot().getSegments().get(0);
                assertEquals(groups, coarse.getSpectrogram().size());
                assertEquals(rows, coarse.getRowCount());
                assertArrayEquals(new float[]{10, 20}, coarse.getSpectrogram().get(groups - 1), 0f);
                assertNull(part.blocks);
                // At most 512 detail rows. Reject 514 halves or replace 516 thirds by 344 halves.
                if (bin == 8) assertEquals(5, archive.levels.pinchBin(part, 5, Integer.MAX_VALUE));
                else assertEquals(18, archive.levels.pinchBin(part, 15, Integer.MAX_VALUE));
                SpectrogramMemory.reset();
                progress.clear();
                int detail = bin == 8 ? 4 : 18;
                AtomSpectraSpectrogramData detailPage = archive.levels.window(archive, 0, rows, detail,
                        new CancellationToken(), progress::add, false);
                assertEquals(rows, detailPage.rowCount());
                assertEquals(rows / detail, detailPage.takeSnapshot().getSegments().get(0).getSpectrogram().size());
                assertEquals(bin == 72, progress.isEmpty());
            }
        } finally {
            deleteTree(directory);
        }
    }

    @Test public void cancellationAtBlockPublicationRejectsWindowAndLeavesBlockSumsUnpublished() throws Exception {
        File directory = Files.createTempDirectory("aswf-cancel-publish-").toFile();
        try (BalancedLevels ignored = new BalancedLevels()) {
            SpectrogramArchive archive = new SpectrogramArchive();
            SpectrogramArchive.Part part = levelsPart(writeLevelsFile(directory, "cancel.aswf", 2, 24));
            archive.append(part);
            SpectrogramLevels levels = archive.levels;
            CancellationToken lateCancel = new CancellationToken() {
                @Override public boolean isCancelled() {
                    if (Thread.holdsLock(levels)) cancel();
                    return super.isCancelled();
                }
            };
            List<Integer> progress = new ArrayList<>();
            try {
                levels.window(archive, 0, 24, 8, lateCancel, progress::add, true);
                fail("A cancelled window must not be delivered");
            } catch (java.io.InterruptedIOException expected) {
                assertTrue(lateCancel.isCancelled());
            }
            assertEquals(Arrays.asList(33, 66, 100), progress);
            assertNull(part.blocks);
            levels.clear();
            AtomSpectraSpectrogramData retry = levels.window(archive, 0, 24, 8,
                    new CancellationToken(), ignoreProgress(), true);
            assertEquals(24, retry.rowCount());
            assertEquals(3, retry.takeSnapshot().getSegments().get(0).getSpectrogram().size());
            assertNotNull(part.blocks);
            assertTrue(part.blocks.current(part));
        } finally {
            deleteLevelsDirectory(directory);
        }
    }

    @Test public void blockSumsRejectGrowthAndVolumeSwitchAfterCheckingFileTime() throws Exception {
        android.content.Context app =
                androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().getTargetContext();
        File external = app.getExternalCacheDir();
        assertNotNull(external);
        File directory = Files.createTempDirectory("aswf-block-recheck-").toFile();
        File copy = null;
        File link = new File(directory, "selected.aswf");
        try {
            File original = writeLevelsFile(directory, "original.aswf", 2, 24);
            copy = File.createTempFile("block-mirror-", ".aswf", external);
            Files.copy(original.toPath(), copy.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            File mirror = copy;
            assertNotEquals(android.system.Os.stat(original.getPath()).st_dev,
                    android.system.Os.stat(mirror.getPath()).st_dev);
            for (boolean switchVolume : new boolean[]{true, false}) {
                android.system.Os.symlink(original.getPath(), link.getPath());
                class SelectedFile extends File {
                    boolean change;
                    SelectedFile() { super(link.getPath()); }
                    @Override public long lastModified() {
                        long time = super.lastModified();
                        if (change) {
                            change = false;
                            try {
                                if (switchVolume) {
                                    Files.delete(toPath());
                                    android.system.Os.symlink(mirror.getPath(), getPath());
                                } else {
                                    try (java.io.FileOutputStream out = new java.io.FileOutputStream(original, true)) {
                                        out.write(42);
                                    }
                                }
                            } catch (IOException | android.system.ErrnoException e) {
                                throw new AssertionError(e);
                            }
                        }
                        return time;
                    }
                }
                SelectedFile selected = new SelectedFile();
                SpectrogramArchive.Part part = levelsPart(selected);
                SpectrogramBlockSums sums = SpectrogramBlockSums.forFile(part, 8, 1024 * 1024);
                assertNotNull(sums);
                assertTrue(sums.current(part));
                selected.change = true;
                assertFalse(sums.current(part));
                assertFalse(selected.change);
                assertEquals(mirror.length() + (switchVolume ? 0 : 1), selected.length());
                assertEquals((switchVolume ? mirror : original).getCanonicalFile(), selected.getCanonicalFile());
                assertTrue(link.delete());
            }
        } finally {
            Files.deleteIfExists(link.toPath());
            if (copy != null) Files.deleteIfExists(copy.toPath());
            deleteLevelsDirectory(directory);
        }
    }

    @Test public void overviewHalvesSecondLevelInsteadOfThirdWhenBudgetRejectsThirds() throws Exception {
        Path directory = Files.createTempDirectory("spectrogram-levels-overview-budget-");
        try (BalancedLevels ignored = new BalancedLevels()) {
            int budget = SpectrogramMemory.levelRows();
            assertTrue(budget >= 32);
            int groups = (budget + 9) / 9;
            int rows = groups * 72;
            File file = directory.resolve("overview-budget.aswf").toFile();
            writeRows(file, rows, new long[]{10, 20});
            SpectrogramArchive archive = new SpectrogramArchive();
            SpectrogramArchive.Part part = new SpectrogramArchive.Part(file, 8, new CancellationToken());
            archive.append(part);
            CancellationToken token = new CancellationToken();
            SpectrogramLevels levels = new SpectrogramLevels();
            List<Integer> progress = new ArrayList<>();
            AtomSpectraSpectrogramData overview = levels.window(archive, 0, rows, 72, token, progress::add, true);
            assertFalse(progress.isEmpty());
            assertEquals(100, progress.get(progress.size() - 1).intValue());
            AtomSpectraSpectrogramData.SegmentData coarse = overview.takeSnapshot().getSegments().get(0);
            assertEquals(rows, coarse.getRowCount());
            assertEquals(72, coarse.stride);
            assertEquals(groups, coarse.getSpectrogram().size());
            for (int i = 0; i < groups; i++) {
                assertEquals(72f, coarse.getDurations().get(i), 0f);
                assertArrayEquals(new float[]{10, 20}, coarse.getSpectrogram().get(i), 0f);
            }
            assertNotNull(part.blocks);
            assertEquals(18, levels.pinchBin(part, 24, Integer.MAX_VALUE));
        } finally {
            deleteTree(directory);
        }
    }

    @Test public void detailBufferCoversStableInteriorAndTrueArchiveEdges() throws Exception {
        Path directory = Files.createTempDirectory("spectrogram-detail-buffer-");
        try {
            File file = writeLevelsFile(directory.toFile(), "buffer.aswf", 2, 200);
            SpectrogramArchive.Part part = levelsPart(file);
            AtomSpectraSpectrogramData page = rasterData(2, 24);
            SpectrogramRaster.Style style = new SpectrogramRaster.Style(rasterColors(), 0, 1.0 / 3, 0);
            Class<?> type = Class.forName(SpectrogramNavigator.class.getName() + "$DetailBuffer");
            java.lang.reflect.Constructor<?> constructor = type.getDeclaredConstructor(SpectrogramArchive.Part.class,
                    long.class, int.class, int.class, SpectrogramRaster.Style.class, AtomSpectraSpectrogramData.class);
            constructor.setAccessible(true);
            java.lang.reflect.Method covers = type.getDeclaredMethod("covers", long.class, int.class, long.class);
            covers.setAccessible(true);
            Object interior = constructor.newInstance(part, 100L, 4, 2, style, page);
            assertEquals("before start", Boolean.FALSE, covers.invoke(interior, 99L, 2, 200L));
            assertEquals("too close to left", Boolean.FALSE, covers.invoke(interior, 107L, 2, 200L));
            assertEquals("at left margin", Boolean.TRUE, covers.invoke(interior, 108L, 2, 200L));
            assertEquals("past right margin", Boolean.TRUE, covers.invoke(interior, 115L, 2, 200L));
            assertEquals("too close to right", Boolean.FALSE, covers.invoke(interior, 116L, 2, 200L));
            assertEquals("at page end", Boolean.FALSE, covers.invoke(interior, 124L, 2, 200L));
            Object leftEdge = constructor.newInstance(part, 0L, 4, 2, style, page);
            assertEquals("archive start", Boolean.TRUE, covers.invoke(leftEdge, 0L, 2, 200L));
            assertEquals("near archive start", Boolean.TRUE, covers.invoke(leftEdge, 7L, 2, 200L));
            assertEquals("page right edge", Boolean.FALSE, covers.invoke(leftEdge, 16L, 2, 200L));
            Object rightEdge = constructor.newInstance(part, 176L, 4, 2, style, page);
            assertEquals("page left edge at tail", Boolean.FALSE, covers.invoke(rightEdge, 183L, 2, 200L));
            assertEquals("interior at tail", Boolean.TRUE, covers.invoke(rightEdge, 184L, 2, 200L));
            assertEquals("archive end", Boolean.TRUE, covers.invoke(rightEdge, 199L, 2, 200L));
            assertEquals("after archive end", Boolean.FALSE, covers.invoke(rightEdge, 200L, 2, 200L));
        } finally {
            deleteTree(directory);
        }
    }

    @Test public void detailBufferRequiresSameScaleChannelsAndRasterStyle() throws Exception {
        Path directory = Files.createTempDirectory("spectrogram-detail-style-");
        try {
            File file = writeLevelsFile(directory.toFile(), "style.aswf", 2, 12);
            SpectrogramArchive.Part part = levelsPart(file);
            int[] colors = rasterColors();
            SpectrogramRaster.Style style = new SpectrogramRaster.Style(colors, .25, .5, 0);
            Class<?> type = Class.forName(SpectrogramNavigator.class.getName() + "$DetailBuffer");
            java.lang.reflect.Constructor<?> constructor = type.getDeclaredConstructor(SpectrogramArchive.Part.class,
                    long.class, int.class, int.class, SpectrogramRaster.Style.class, AtomSpectraSpectrogramData.class);
            constructor.setAccessible(true);
            java.lang.reflect.Method sameStyle = type.getDeclaredMethod("sameStyle", int.class, int.class,
                    SpectrogramRaster.Style.class);
            sameStyle.setAccessible(true);
            Object buffer = constructor.newInstance(part, 0L, 4, 2, style, rasterData(2, 12));
            assertEquals(Boolean.TRUE, sameStyle.invoke(buffer, 4, 2,
                    new SpectrogramRaster.Style(colors.clone(), .25, .5, 0)));
            assertEquals(Boolean.FALSE, sameStyle.invoke(buffer, 8, 2, style));
            assertEquals(Boolean.FALSE, sameStyle.invoke(buffer, 4, 3, style));
            assertEquals(Boolean.FALSE, sameStyle.invoke(buffer, 4, 2,
                    new SpectrogramRaster.Style(colors.clone(), .25, .5, 32)));
            assertEquals(Boolean.FALSE, sameStyle.invoke(buffer, 4, 2,
                    new SpectrogramRaster.Style(colors.clone(), .25, .6, 0)));
        } finally {
            deleteTree(directory);
        }
    }

    @Test public void navigatorScaleColumnsAndWarmRangeRespectVisibilityAndMemoryBudget() throws Exception {
        try (BalancedLevels ignored = new BalancedLevels()) {
            Path directory = Files.createTempDirectory("spectrogram-warm-budget-");
            final SpectrogramNavigator[] nav = new SpectrogramNavigator[1];
            final SpectrogramUIViewState state = SpectrogramUIViewState.instance;
            final boolean visible = state.visibleChannelsOnly;
            try (androidx.test.core.app.ActivityScenario<AtomSpectraSpectrogram> screen =
                         androidx.test.core.app.ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                java.lang.reflect.Method columns = SpectrogramNavigator.class.getDeclaredMethod("scaleColumns", boolean.class);
                columns.setAccessible(true);
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    nav[0] = new SpectrogramNavigator(a, plot, () -> {});
                    try {
                        state.visibleChannelsOnly = false;
                        assertEquals(Integer.MAX_VALUE, columns.invoke(nav[0], false));
                        state.visibleChannelsOnly = true;
                        assertEquals(Integer.MAX_VALUE, columns.invoke(nav[0], true));
                        assertEquals(plot.channelBinsOnScreen(), columns.invoke(nav[0], false));
                    } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
                });
                int budget = SpectrogramMemory.levelRows(), bin = 2, rows = (budget + 1) * bin;
                assertTrue(budget > 0);
                SpectrogramArchive archive = new SpectrogramArchive();
                archive.append(levelsPart(writeLevelsFile(directory.toFile(), "warm-budget.aswf", 2, rows)));
                java.lang.reflect.Method warmRange = SpectrogramNavigator.class.getDeclaredMethod("warmRange", SpectrogramArchive.class, long.class, int.class, int.class, CancellationToken.class);
                warmRange.setAccessible(true);
                AtomSpectraSpectrogramData allowed = (AtomSpectraSpectrogramData) warmRange.invoke(nav[0], archive, 0L, budget * bin, bin, new CancellationToken());
                assertNotNull("Page at the row budget must load", allowed);
                assertEquals(budget, allowed.takeSnapshot().storedRows());
                assertNull("First page above the row budget must be rejected", warmRange.invoke(nav[0], archive, 0L, rows, bin, new CancellationToken()));
            } finally {
                if (nav[0] != null) androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
                        .runOnMainSync(() -> nav[0].close());
                state.visibleChannelsOnly = visible;
                deleteTree(directory);
            }
        }
    }

    @Test public void detailBufferRejectsChangedProjectionWithoutChangingViewState() throws Exception {
        Path directory = Files.createTempDirectory("spectrogram-detail-projection-");
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        SpectrogramUIViewState.ColorSettings saved = state.new ColorSettings();
        try {
            File file = writeLevelsFile(directory.toFile(), "projection.aswf", 2, 12);
            SpectrogramArchive.Part part = levelsPart(file);
            state.switchProjection(SpectrogramProjection.ORIGINAL);
            SpectrogramRaster.Style first = new SpectrogramRaster.Style(rasterColors(), .25, .5, 0);
            state.switchProjection(SpectrogramProjection.PEAKS);
            SpectrogramRaster.Style second = new SpectrogramRaster.Style(rasterColors(), .25, .5, 0);
            Class<?> type = Class.forName(SpectrogramNavigator.class.getName() + "$DetailBuffer");
            java.lang.reflect.Constructor<?> constructor = type.getDeclaredConstructor(SpectrogramArchive.Part.class, long.class, int.class, int.class, SpectrogramRaster.Style.class, AtomSpectraSpectrogramData.class);
            constructor.setAccessible(true);
            java.lang.reflect.Method sameStyle = type.getDeclaredMethod("sameStyle", int.class, int.class, SpectrogramRaster.Style.class);
            sameStyle.setAccessible(true);
            Object buffer = constructor.newInstance(part, 0L, 4, 2, first, rasterData(2, 12));
            assertEquals(Boolean.TRUE, sameStyle.invoke(buffer, 4, 2, first));
            assertEquals(Boolean.FALSE, sameStyle.invoke(buffer, 4, 2, second));
        } finally {
            saved.restore();
            deleteTree(directory);
        }
    }

    @Test public void firstOverviewKeepsUserContrastAndBoundsChangedDuringLoad() throws Exception {
        Path directory = Files.createTempDirectory("spectrogram-overview-contrast-");
        File file = directory.resolve("overview.aswf").toFile();
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        SpectrogramUIViewState.ColorSettings saved = state.new ColorSettings();
        boolean savedFit = state.fitTime, savedScroll = state.autoScroll, savedChannels = state.fitChannels, hadBin; int savedSbin = state.sbin, originalBin;
        android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(InstrumentationRegistry.getInstrumentation().getTargetContext());
        String key = Constants.CONFIG.CONF_SPG_SBIN;
        hadBin = prefs.contains(key); originalBin = prefs.getInt(key, 1);
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        SpectrogramArchive archive = new SpectrogramArchive();
        try {
            writeRows(file, 2048, new long[]{10, 20});
            archive.append(new SpectrogramArchive.Part(file, 8, new CancellationToken()));
            for (int variant = 0; variant < 4; variant++) {
                final int mode = variant;
                model.clear(); final SpectrogramNavigator[] nav = new SpectrogramNavigator[1]; final SpectrogramWindowLoader[] queue = new SpectrogramWindowLoader[1];
                final CountDownLatch release = new CountDownLatch(1), done = new CountDownLatch(1);
                final double[] expected = new double[1]; final long[] bounds = new long[2];
                AtomSpectraSpectrogramData raw = archive.window(0, 512, new CancellationToken(), ignored -> {});
                try (ActivityScenario<AtomSpectraSpectrogram> screen = ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                    InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                    screen.onActivity(a -> { try {
                        java.lang.reflect.Field field = AtomSpectraSpectrogram.class.getDeclaredField("navigator"); field.setAccessible(true); nav[0] = (SpectrogramNavigator) field.get(a);
                        field = SpectrogramNavigator.class.getDeclaredField("worker"); field.setAccessible(true); queue[0] = (SpectrogramWindowLoader) field.get(nav[0]);
                    } catch (ReflectiveOperationException e) { throw new AssertionError(e); } });
                    screen.onActivity(a -> {
                        model.replace(raw, archive, 0);
                        state.onNewRecording(archive.id);
                        state.resetVerticalScroll(false);
                        state.autoScroll = false;
                        state.autoRange = false;
                        state.fitTime = false;
                        a.publishPage(-1, 0);
                    });
                    // Binding the archive displays the navigation panel and shrinks the plot.
                    // Start the contrast change on that first measured page, before any resize retry.
                    CountDownLatch laidOut = new CountDownLatch(1);
                    screen.onActivity(a -> {
                        android.view.View plot = a.findViewById(R.id.viewSpectrogram);
                        androidx.core.view.OneShotPreDrawListener.add(plot, laidOut::countDown);
                        plot.invalidate();
                    });
                    assertTrue(laidOut.await(10, TimeUnit.SECONDS));
                    screen.onActivity(a -> {
                        AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                        queue[0].execute(() -> {
                            try { release.await(30, TimeUnit.SECONDS); }
                            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                        });
                        state.autoRange = mode == 0;
                        assertEquals(0, state.colorFirst);
                        assertEquals(511, state.colorLast);
                        assertTrue(state.colorCeiling > 0);
                        state.fitTime = true;
                        nav[0].fitRecording();
                        double initial = state.colorCeiling;
                        if (mode > 0) {
                            state.colorCeiling = mode == 1 ? initial + 123 : initial;
                            state.colorBarMinFraction = mode < 3 ? .25f : 0f;
                            state.colorBarMaxFraction = 1f;
                            state.colorFirst = mode == 3 ? nav[0].visibleFirst() : -1;
                            state.colorLast = mode == 3 ? nav[0].visibleLast() : -1;
                            plot.refreshColors();
                            expected[0] = state.colorCeiling; bounds[0] = state.colorFirst; bounds[1] = state.colorLast;
                        }
                        queue[0].execute(done::countDown);
                    });
                    release.countDown();
                    assertTrue("overview load must finish for variant " + mode, done.await(15, TimeUnit.SECONDS));
                    // A concurrent relayout causes the navigator to queue a replacement page.
                    long deadline = android.os.SystemClock.elapsedRealtime() + 15000;
                    while (model.takeSnapshot().stride() == 1 && android.os.SystemClock.elapsedRealtime() < deadline)
                        android.os.SystemClock.sleep(30);
                    InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                    screen.onActivity(a -> {
                        AtomSpectraSpectrogramData.Snapshot page = a.<AtomSpectraSpectrogramView>findViewById(R.id.viewSpectrogram).getSnapshot();
                        assertSame(archive, page.source);
                        assertEquals(0, page.firstRow()); assertTrue("first overview must bin rows for variant " + mode, page.stride() > 1); assertEquals(archive.total, page.rowCount());
                        if (mode == 0) { assertTrue(state.autoRange); assertTrue(state.colorCeiling > 0); }
                        else {
                            assertEquals(expected[0], state.colorCeiling, 0);
                            assertEquals(bounds[0], state.colorFirst); assertEquals(bounds[1], state.colorLast);
                            if (mode < 3) assertEquals(.25f, state.colorBarMinFraction, 0f);
                            if (mode == 3) { assertEquals(0, bounds[0]); assertTrue(bounds[1] >= 0 && bounds[1] < 511); }
                        }
                    });
                } finally {
                    release.countDown();
                }
            }
        } finally {
            model.clear(); state.onNewRecording(""); state.sbin = savedSbin; state.fitTime = savedFit;
            state.fitChannels = savedChannels; state.autoScroll = savedScroll; saved.restore();
            if (hadBin) prefs.edit().putInt(key, originalBin).commit(); else prefs.edit().remove(key).commit();
            archive.clearLevels(); archive.lifetime.cancel(); deleteTree(directory);
        }
    }

    @Test public void shrunkOverviewReloadsCoarserGroupsAndPreservesSums() throws Exception {
        Path dir = Files.createTempDirectory("spectrogram-fit-shrink-");
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        SpectrogramUIViewState.ColorSettings saved = state.new ColorSettings();
        boolean savedFit = state.fitTime;
        int savedSbin = state.sbin;
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        SpectrogramArchive archive = new SpectrogramArchive();
        final AtomSpectraSpectrogramView[] plotRef = {null};
        android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(
                InstrumentationRegistry.getInstrumentation().getTargetContext());
        String key = Constants.CONFIG.CONF_SPG_SBIN;
        boolean hadBin = prefs.contains(key), savedScroll = state.autoScroll;
        int originalBin = prefs.getInt(key, 1);
        model.clear();
        try (ActivityScenario<AtomSpectraSpectrogram> screen =
                     ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            int groups = 24, initial = 4, rows = groups * initial;
            File file = dir.resolve("fit-shrink.aswf").toFile();
            writeRows(file, rows, new long[]{10, 20});
            CancellationToken token = new CancellationToken();
            archive.append(new SpectrogramArchive.Part(file, 8, token));
            AtomSpectraSpectrogramData grouped = archive.levels.window(archive, 0,
                    rows, initial, token, ignoreProgress(), false);
            final SpectrogramNavigator[] nav = new SpectrogramNavigator[1];
            final SpectrogramWindowLoader[] queue = new SpectrogramWindowLoader[1];
            final int[] expected = {0};
            final CountDownLatch done = new CountDownLatch(1);
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            screen.onActivity(a -> {
                try {
                    java.lang.reflect.Field f = AtomSpectraSpectrogram.class
                            .getDeclaredField("navigator");
                    f.setAccessible(true);
                    nav[0] = (SpectrogramNavigator) f.get(a);
                    f = SpectrogramNavigator.class.getDeclaredField("worker");
                    f.setAccessible(true);
                    queue[0] = (SpectrogramWindowLoader) f.get(nav[0]);
                } catch (ReflectiveOperationException e) {
                    throw new AssertionError(e);
                }
                plotRef[0] = a.findViewById(R.id.viewSpectrogram);
                int height = plotRef[0].getHeight();
                int pixels = Math.min(16, groups - 1);
                int target = height - plotRef[0].spectrogramPlotHeightPx(height) + pixels;
                android.view.ViewGroup.LayoutParams params = plotRef[0].getLayoutParams();
                if (params instanceof android.widget.LinearLayout.LayoutParams)
                    ((android.widget.LinearLayout.LayoutParams) params).weight = 0;
                params.height = target;
                plotRef[0].layout(plotRef[0].getLeft(), plotRef[0].getTop(),
                        plotRef[0].getRight(), plotRef[0].getTop() + target);
                model.replace(grouped, archive, 0);
                state.onNewRecording(archive.id);
                state.autoScroll = false;
                state.sbin = initial;
                state.fitTime = false;
                a.publishPage(-1, 0);
                long lines = Math.max(1, Math.min(plotRef[0].linesPerScreen(),
                        Math.max(1, SpectrogramMemory.rows())));
                expected[0] = SpectrogramLevels.fitBin((int) (1 + (rows - 1) / lines),
                        rows, SpectrogramMemory.levelRows());
                assertEquals(initial, plotRef[0].getSnapshot().stride());
                assertTrue(expected[0] > initial);
                assertFalse(plotRef[0].fitsStoredLines(groups));
                state.fitTime = true;
                nav[0].fitRecording();
                queue[0].execute(done::countDown);
            });
            assertTrue(done.await(15, TimeUnit.SECONDS));
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            screen.onActivity(a -> {
                AtomSpectraSpectrogramData.Snapshot after = plotRef[0].getSnapshot();
                assertEquals(rows, after.rowCount());
                assertEquals(expected[0], after.stride());
                assertEquals(expected[0], state.sbin);
                assertTrue(state.fitTime);
                assertEquals((rows + expected[0] - 1) / expected[0], after.storedRows());
                double elapsed = 0;
                for (float seconds : after.getSegments().get(0).getDurations()) elapsed += seconds;
                assertEquals(rows, elapsed, 0);
                for (float[] row : after.getSegments().get(0).getSpectrogram())
                    assertArrayEquals(new float[]{10f, 20f}, row, 0f);
            });
        } finally {
            model.clear();
            state.onNewRecording("");
            state.sbin = savedSbin;
            state.fitTime = savedFit;
            state.autoScroll = savedScroll;
            saved.restore();
            if (hadBin) prefs.edit().putInt(key, originalBin).apply();
            else prefs.edit().remove(key).apply();
            archive.clearLevels();
            archive.lifetime.cancel();
            deleteTree(dir);
        }
    }
    @Test public void multipartOverviewAndWholeLinePartApplyAutoRangeScaleAndBounds() throws Exception {
        Path dir = Files.createTempDirectory("spectrogram-nav-parts-");
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        SpectrogramUIViewState.ColorSettings saved = state.new ColorSettings();
        boolean savedFit = state.fitTime, savedScroll = state.autoScroll, savedChannels = state.fitChannels;
        int savedSbin = state.sbin;
        android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(
                InstrumentationRegistry.getInstrumentation().getTargetContext());
        String binKey = Constants.CONFIG.CONF_SPG_SBIN;
        int oldPref = prefs.getInt(binKey, -1);
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        // Eleven groups plus the one-line separator occupy exactly twelve lines.
        boolean oldCompact = state.compactGaps;
        final int rows = 12;
        File aFile = writeLevelsFile(dir.toFile(), "parts-a.aswf", 2, 20);
        File bFile = writeLevelsFile(dir.toFile(), "parts-b.aswf", 2, 10);
        File sFile = writeLevelsFile(dir.toFile(), "single.aswf", 2, rows);
        SpectrogramArchive[] archives = {new SpectrogramArchive(), new SpectrogramArchive()};
        archives[0].append(levelsPart(aFile));
        archives[0].append(levelsPart(bFile));
        archives[1].append(levelsPart(sFile));
        model.clear();
        try (ActivityScenario<AtomSpectraSpectrogram> screen =
                     ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            final SpectrogramNavigator[] nav = new SpectrogramNavigator[1];
            final SpectrogramWindowLoader[] queue = new SpectrogramWindowLoader[1];
            screen.onActivity(a -> { try {
                java.lang.reflect.Field f = AtomSpectraSpectrogram.class.getDeclaredField("navigator");
                f.setAccessible(true);
                nav[0] = (SpectrogramNavigator) f.get(a);
                f = SpectrogramNavigator.class.getDeclaredField("worker");
                f.setAccessible(true);
                queue[0] = (SpectrogramWindowLoader) f.get(nav[0]);
                AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                int height = plot.getHeight();
                int overhead = height - plot.spectrogramPlotHeightPx(height);
                f = AtomSpectraSpectrogramView.class.getDeclaredField("POINT_SIZE_PX");
                f.setAccessible(true);
                int target = overhead + rows * f.getInt(plot);
                android.view.ViewGroup.LayoutParams params = plot.getLayoutParams();
                if (params instanceof android.widget.LinearLayout.LayoutParams)
                    ((android.widget.LinearLayout.LayoutParams) params).weight = 0;
                params.height = target;
                plot.layout(plot.getLeft(), plot.getTop(), plot.getRight(), plot.getTop() + target);
                assertEquals(rows, plot.linesPerScreen());
                assertFalse(plot.partialLastLine());
            } catch (ReflectiveOperationException e) { throw new AssertionError(e); } });
            for (int i = 0; i < archives.length; i++) {
                final SpectrogramArchive archive = archives[i];
                final AtomSpectraSpectrogramData raw =
                        archive.window(0, 1, new CancellationToken(), ignored -> {});
                final CountDownLatch done = new CountDownLatch(1);
                screen.onActivity(a -> {
                    model.replace(raw, archive, 0);
                    state.onNewRecording(archive.id, null);
                    state.compactGaps = true;
                    state.autoRange = true;
                    a.publishPage(-1, 0);
                    state.sbin = 1 + (int) (archive.total - 1) / rows;
                    nav[0].fitRecording();
                    queue[0].execute(done::countDown);
                });
                assertTrue(done.await(15, TimeUnit.SECONDS));
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                AtomSpectraSpectrogramData.Snapshot page = model.takeSnapshot();
                assertEquals(archive.snapshot().size(), page.getSegments().size());
                assertEquals(1 + (int) (archive.total - 1) / rows, page.stride());
                assertEquals(page.stride(), state.sbin);
                assertEquals(0, state.colorFirst);
                assertEquals(archive.total - 1, state.colorLast);
            }
        } finally {
            model.clear();
            state.onNewRecording("");
            state.sbin = savedSbin;
            if (oldPref == -1) prefs.edit().remove(binKey).apply();
            else prefs.edit().putInt(binKey, oldPref).apply();
            state.compactGaps = oldCompact;
            state.fitTime = savedFit;
            state.fitChannels = savedChannels;
            state.autoScroll = savedScroll;
            saved.restore();
            for (SpectrogramArchive archive : archives) {
                archive.clearLevels();
                archive.lifetime.cancel();
            }
            deleteTree(dir);
        }
    }
    private static void writeRows(File file, int rows, long[] counts) throws Exception {
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), counts.length)) {
            for (int i = 0; i < rows; i++) writer.write(counts, 1_000_000L);
            writer.complete();
        }
    }

    private static void deleteTree(Path root) throws IOException {
        if (root == null || !Files.exists(root)) return;
        try (java.util.stream.Stream<Path> paths = Files.walk(root)) {
            java.util.Iterator<Path> iterator = paths.sorted(java.util.Comparator.reverseOrder()).iterator();
            while (iterator.hasNext()) Files.deleteIfExists(iterator.next());
        }
    }

    @Test public void failedWindowMoveKeepsRecordingChangedDuringPublication() throws Exception {
        Path directory = Files.createTempDirectory("spectrogram-window-switch-");
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        SpectrogramUIViewState.ColorSettings saved = state.new ColorSettings();
        boolean savedFit = state.fitTime, savedScroll = state.autoScroll;
        boolean savedChannels = state.fitChannels;
        int savedSbin = state.sbin;
        android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(
                InstrumentationRegistry.getInstrumentation().getTargetContext());
        String binKey = Constants.CONFIG.CONF_SPG_SBIN;
        int oldPref = prefs.getInt(binKey, -1);
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        SpectrogramArchive source = new SpectrogramArchive();
        SpectrogramArchive next = new SpectrogramArchive();
        final SpectrogramNavigator[] nav = new SpectrogramNavigator[1];
        model.clear();
        try {
            source.append(levelsPart(writeLevelsFile(directory.toFile(), "source.aswf", 2, 1024)));
            next.append(levelsPart(writeLevelsFile(directory.toFile(), "next.aswf", 2, 24)));
            CancellationToken token = new CancellationToken();
            AtomSpectraSpectrogramData sourcePage = source.levels.window(
                    source, 0, 512, 2, token, ignoreProgress(), false);
            final AtomSpectraSpectrogramData nextPage = next.window(
                    0, 24, token, ignored -> {});
            model.replace(sourcePage, source, 0);
            state.onNewRecording(source.id);
            state.fitTime = false;
            state.autoScroll = false;
            state.autoRange = false;
            state.sbin = 2;
            final CountDownLatch changed = new CountDownLatch(1);
            final boolean[] armed = {false}, fired = {false};
            try (ActivityScenario<AtomSpectraSpectrogram> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                screen.onActivity(a -> {
                    class SwitchingView extends AtomSpectraSpectrogramView {
                        SwitchingView(android.content.Context context) {
                            super(context);
                        }
                        @Override int linesPerScreen() {
                            int lines = super.linesPerScreen();
                            if (!armed[0] || fired[0])
                                return lines;
                            fired[0] = true;
                            model.replace(nextPage, next, 0);
                            changed.countDown();
                            return lines;
                        }
                    }
                    SwitchingView view = new SwitchingView(a);
                    view.layout(0, 0, 720, 900);
                    view.renderSpectrogram(model.takeSnapshot(), state, false);
                    nav[0] = new SpectrogramNavigator(a, view, () -> {});
                    nav[0].bind(view.getSnapshot());
                    nav[0].seek(768);
                    armed[0] = true;
                });
                assertTrue("publication must reach archive switch",
                        changed.await(15, TimeUnit.SECONDS));
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                assertSame(next, model.archive());
                assertEquals(next.id, model.getRecordingId());
                assertEquals(24, model.takeSnapshot().totalRows());
                assertSame(next, model.takeSnapshot().source);
            } finally {
                if (nav[0] != null)
                    InstrumentationRegistry.getInstrumentation()
                            .runOnMainSync(() -> nav[0].close());
            }
        } finally {
            model.clear();
            state.onNewRecording("");
            state.sbin = savedSbin;
            if (oldPref == -1) prefs.edit().remove(binKey).apply();
            else prefs.edit().putInt(binKey, oldPref).apply();
            state.fitTime = savedFit;
            state.fitChannels = savedChannels;
            state.autoScroll = savedScroll;
            saved.restore();
            source.clearLevels();
            source.lifetime.cancel();
            next.lifetime.cancel();
            deleteTree(directory);
        }
    }


    @Test public void firstOverviewKeepsBoundsSetOnVisibleFragmentBeforeLoad() throws Exception {
        File file = Files.createTempDirectory("spg-bounds-").resolve("overview.aswf").toFile();
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        SpectrogramUIViewState.ColorSettings saved = state.new ColorSettings();
        boolean fit = state.fitTime, scroll = state.autoScroll, channels = state.fitChannels;
        int savedSbin = state.sbin;
        android.content.SharedPreferences prefs = PrefHelper.getASSharedPreferences(
                InstrumentationRegistry.getInstrumentation().getTargetContext());
        String key = Constants.CONFIG.CONF_SPG_SBIN;
        int original = prefs.getInt(key, 1);
        boolean hadKey = prefs.contains(key);
        AtomSpectraSpectrogramData model = AtomSpectraSpectrogramData.instance;
        SpectrogramArchive archive = new SpectrogramArchive();
        final SpectrogramNavigator[] nav = new SpectrogramNavigator[1];
        final SpectrogramWindowLoader[] queue = new SpectrogramWindowLoader[1];
        final long[] bounds = new long[2];
        final CountDownLatch done = new CountDownLatch(1);
        try {
            writeRows(file, 4096, new long[]{10, 20});
            archive.append(new SpectrogramArchive.Part(file, 8, new CancellationToken()));
            AtomSpectraSpectrogramData raw = archive.window(0, 1600, new CancellationToken(), ignored -> {});
            try (ActivityScenario<AtomSpectraSpectrogram> screen =
                         ActivityScenario.launch(AtomSpectraSpectrogram.class)) {
                screen.onActivity(a -> {
                    try {
                        java.lang.reflect.Field field =
                                AtomSpectraSpectrogram.class.getDeclaredField("navigator");
                        field.setAccessible(true);
                        nav[0] = (SpectrogramNavigator) field.get(a);
                        field = SpectrogramNavigator.class.getDeclaredField("worker");
                        field.setAccessible(true);
                        queue[0] = (SpectrogramWindowLoader) field.get(nav[0]);
                    } catch (ReflectiveOperationException e) {
                        throw new AssertionError(e);
                    }
                    model.replace(raw, archive, 0);
                    state.onNewRecording(archive.id);
                    state.autoScroll = state.autoRange = state.fitTime = false;
                    state.setSbin(1, prefs);
                    a.publishPage(-1, 0);
                });
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramView plot = a.findViewById(R.id.viewSpectrogram);
                    AtomSpectraSpectrogramData.Snapshot partial = plot.getSnapshot();
                    plot.centerOn(partial.atRow(800));
                    bounds[0] = nav[0].visibleFirst();
                    bounds[1] = nav[0].visibleLast();
                    state.colorFirst = bounds[0];
                    state.colorLast = bounds[1];
                    state.colorCeiling = 2500;
                    state.colorBarMinFraction = .25f;
                    plot.refreshColors();
                    long lines = Math.max(1, Math.min(plot.linesPerScreen(), SpectrogramMemory.rows()));
                    state.sbin = SpectrogramLevels.fitBin((int) (1 + (archive.total - 1) / lines),
                            archive.total, SpectrogramMemory.levelRows());
                    state.fitTime = true;
                    nav[0].fitRecording();
                    queue[0].execute(done::countDown);
                });
                assertTrue(done.await(15, TimeUnit.SECONDS));
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                screen.onActivity(a -> {
                    AtomSpectraSpectrogramData.Snapshot page = a
                            .<AtomSpectraSpectrogramView>findViewById(R.id.viewSpectrogram).getSnapshot();
                    assertTrue(page.source == archive && page.firstRow() == 0 && page.stride() > 1
                            && page.rowCount() == archive.total && bounds[0] > page.firstRow());
                    assertTrue(state.fitTime && !state.autoRange && state.colorCeiling == 2500
                            && state.colorBarMinFraction == .25f && state.colorBarMaxFraction == 1f
                            && state.colorFirst == bounds[0] && state.colorLast == bounds[1]);
                });
            }
        } finally {
            model.clear();
            state.onNewRecording("");
            state.sbin = savedSbin;
            if (hadKey) prefs.edit().putInt(key, original).apply();
            else prefs.edit().remove(key).apply();
            state.fitTime = fit;
            state.fitChannels = channels;
            state.autoScroll = scroll;
            saved.restore();
            archive.clearLevels();
            archive.lifetime.cancel();
            deleteTree(file.getParentFile().toPath());
        }
    }
}
