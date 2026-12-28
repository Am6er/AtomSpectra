package org.fe57.atomspectra;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.util.Collections;

import org.fe57.atomspectra.SpectrogramRangeExporter.Sum;

import static org.junit.Assert.*;

/** Regressions for exact slices and file-aligned reductions, including partial tails. */
public class SpectrogramArchiveRegressionTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();
    private static final int ROWS = 1031, CHANNELS = 17;
    private final CancellationToken token = new CancellationToken();

    private static AtomSpectraSpectrogramData rawPage(int first, int count) {
        AtomSpectraSpectrogramData page = new AtomSpectraSpectrogramData();
        page.addWindowSegment(null, 8, first, "archive");
        for (int i = first; i < first + count; i++)
            page.addDelta(new long[]{i, 1}, 1, (i + 1) * 1000L, new double[]{0, 1}, RowTelemetry.EMPTY);
        return page;
    }

    @Test public void preparingAnUpdatedWindowDropsStaleBinsAndNeverMixesDifferentGrids() {
        AtomSpectraSpectrogramData window = rawPage(0, 3);
        SpectrogramFrame grouped = window.prepare(1, 2);
        assertEquals(2, grouped.timeBin);
        assertEquals(2, grouped.segments.get(0).size());
        assertSame(grouped, window.prepare(1, 2));
        for (long[] bad : new long[][]{new long[0], new long[]{1, 2}}) {
            assertThrows(IllegalArgumentException.class, () -> window.addDelta(bad, bad.length == 0 ? 1 : -1,
                    4000, new double[]{0, 1}, RowTelemetry.EMPTY));
            assertSame(grouped, window.prepare(1, 2));
        }
        window.addDelta(new long[]{90, 1}, 1, 4000, new double[]{0, 2}, RowTelemetry.EMPTY);
        SpectrogramFrame split = window.prepare(1, 2);
        assertNotSame(grouped, split);
        assertEquals(1, split.timeBin);
        assertEquals(4, split.segments.get(0).size());
        assertEquals(2, split.segments.get(0).get(2)[0], 0);
        assertEquals(90, split.segments.get(0).get(3)[0], 0);
        assertEquals(2, grouped.segments.get(0).size());
        assertEquals(2, grouped.segments.get(0).get(1)[0], 0);
        assertSame(split, window.takeSnapshot().frame(1, 1));

        AtomSpectraSpectrogramData untimed = rawPage(0, 1);
        untimed.addDelta(new long[]{99, 1}, 0, 2000, new double[]{0, 1}, RowTelemetry.EMPTY);
        SpectrogramFrame separate = untimed.prepare(1, 2);
        assertEquals(1, separate.timeBin);
        assertEquals(2, separate.segments.get(0).size());
        assertTrue(Float.isNaN(separate.segments.get(0).get(1)[0]));
    }

    @Test public void heldLivePageTracksTheNewTotalButReleasesOnlyAtTheOriginalOrigin() {
        File file = new File(tmp.getRoot(), "tail.aswf");
        SpectrogramArchive archive = new SpectrogramArchive();
        archive.live = true;
        archive.append(new SpectrogramArchive.Part(file, "archive", 2, 3));
        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
        assertNull(data.getSpectrogramFileName());
        assertNull(data.takeMapRange());
        data.trimTail();
        data.interrupted(file);
        AtomSpectraSpectrogramData.Snapshot unrelated = rawPage(0, 2).takeSnapshot();
        assertFalse(data.releaseShortPage(unrelated));
        data.replace(rawPage(0, 3), archive, 0);
        AtomSpectraSpectrogramData.Snapshot first = data.takeSnapshot();
        assertFalse(data.releaseShortPage(first));
        data.hold(null);
        data.hold(unrelated);
        assertTrue(data.followsTail());
        data.hold(first);
        assertFalse(data.followsTail());
        data.addDelta(new long[]{3, 1}, 1, 4000, new double[]{0, 1}, RowTelemetry.EMPTY);
        assertEquals(3, data.rowCount());
        assertEquals(3, first.totalRows());
        assertEquals(4, data.snapshotForDisplay(false).totalRows());
        assertNull(data.takeSnapshot().atRow(3));
        assertFalse(data.releaseShortPage(unrelated));
        assertTrue(data.releaseShortPage(first));
        assertTrue(data.followsTail());
        assertEquals(4, data.rowCount());
        assertArrayEquals(new double[]{3, 1}, data.takeSnapshot().averageSpectrum(0, 3, 0, 3), 0);
        assertFalse(data.moveWindow(rawPage(0, 1), null, 0));
        assertFalse(data.moveWindow(rawPage(0, 1), new SpectrogramArchive(), 0));
        assertTrue(data.moveWindow(rawPage(1, 2), archive, 1));
        AtomSpectraSpectrogramData.Snapshot history = data.takeSnapshot();
        assertEquals(1, history.firstRow());
        assertEquals(2, data.rowCount());
        assertFalse(data.releaseShortPage(history));
        data.hold(first);
        assertSame(history, data.takeSnapshot());
        assertEquals(4, data.snapshotForDisplay(true).rowCount());
        assertTrue(data.followsTail());
        data.interrupted(new File(tmp.getRoot(), "other.aswf"));
        assertTrue(archive.live);
        data.interrupted(file);
        assertFalse(archive.live);
        assertTrue(archive.incomplete);
        data.hold(data.takeSnapshot());
        assertTrue(data.followsTail());
        assertFalse(data.releaseShortPage(first));
    }

    @Test public void projectingOffPageRowsKeepsTheirFileIdentityAndRejectsStaleBounds() {
        File file = new File(tmp.getRoot(), "part.aswf");
        SpectrogramArchive archive = new SpectrogramArchive();
        archive.append(new SpectrogramArchive.Part(file, "archive", 2, 12));
        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
        data.replace(rawPage(4, 3), archive, 4);
        AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
        assertNull(page.project(-1));
        assertNull(page.project(12));
        for (int row : new int[]{0, 3, 4, 5, 6, 7, 11}) {
            AtomSpectraSpectrogramView.SelectionBound bound = page.project(row);
            assertNotNull(bound);
            assertEquals(row, page.globalRow(bound));
            assertEquals(row < 4 || row > 6, page.outside(bound));
            assertEquals(Math.max(0, Math.min(2, row - 4)), bound.rowIndex);
        }
        AtomSpectraSpectrogramView.SelectionBound valid = page.project(5);
        for (AtomSpectraSpectrogramView.SelectionBound bad : new AtomSpectraSpectrogramView.SelectionBound[]{
                null, new AtomSpectraSpectrogramView.SelectionBound(-1, 0),
                new AtomSpectraSpectrogramView.SelectionBound(1, 0),
                new AtomSpectraSpectrogramView.SelectionBound(0, -1),
                new AtomSpectraSpectrogramView.SelectionBound(0, 3),
                new AtomSpectraSpectrogramView.SelectionBound(0, 1, archive.id, file, 4, 5)}) {
            assertEquals(-1, page.globalRow(bad));
            assertNull(page.range(valid, bad));
            assertTrue(page.freeze(bad, valid).isEmpty());
        }
        AtomSpectraSpectrogramData.Snapshot plain = rawPage(0, 1).takeSnapshot();
        assertEquals(-1, plain.globalRow(valid));
        assertNull(plain.project(0));
        assertNull(plain.range(plain.atRow(0), plain.atRow(0)));
        assertEquals(1, plain.freeze(plain.atRow(0), plain.atRow(0)).size());
        data.replace(new AtomSpectraSpectrogramData(), archive, 0);
        assertNull(data.takeSnapshot().project(0));
        assertTrue(data.hasLocatedRows());
        archive.failure = new IOException("invalid history");
        assertFalse(data.hasLocatedRows());
        assertNull(data.takeMapRange());
    }

    @Test public void eventWindowChecksCoverageAndDelayedFailuresAcrossParts() throws Exception {
        SpectrogramArchive archive = new SpectrogramArchive();
        for (int n = 0; n < 3; n++) {
            File file = new File(tmp.getRoot(), "part-" + n);
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 2)) {
                for (int i = 0; i < 3; i++)
                    writer.write(aswf8.Spectrum.of((1L + n * 10 + i) * 10000000L, 1000000, 1, i, 0,
                            new long[]{n * 3 + i, 0}, null, Collections.emptyMap()));
            }
            archive.append(new SpectrogramArchive.Part(file, 8, token));
        }
        java.util.List<Integer> progress = new java.util.ArrayList<>();
        SpectrogramEventFrame f = SpectrogramEventFrame.load(null, archive, 4, 8, 10, false, token, progress::add);
        assertEquals(4, f.first);
        assertEquals(8, f.stop);
        assertEquals(java.util.Arrays.asList(25, 50, 75, 100), progress);
        assertEquals(4, f.lines.length);
        for (int i = 0; i < 4; i++) {
            assertEquals(4 + i, f.lines[i].row);
            assertEquals(4 + i, f.lines[i].counts);
            assertEquals(i == 2, f.lines[i].gap);
        }
        for (long[] range : new long[][]{{9, 10}, {8, 10}, {-1, 2}}) {
            assertEquals("Recording changed", assertThrows(IOException.class, () ->
                    SpectrogramEventFrame.load(null, archive, range[0], range[1], 3, false, token, p -> {})).getMessage());
        }
        // A full-resolution request inside a part must still respect the left cut.
        SpectrogramEventFrame cut = SpectrogramEventFrame.load(null, archive, 4, 6, 2, true, token, p -> {});
        assertEquals(4, cut.first);
        assertEquals(6, cut.stop);
        assertEquals(4, cut.lines[0].counts);
        IOException failure = new IOException("late validation failure");
        assertSame(failure, assertThrows(IOException.class, () ->
                SpectrogramEventFrame.load(null, archive, 3, 5, 2, false, token, p -> archive.failure = failure)));
        assertSame(failure, assertThrows(IOException.class, () ->
                SpectrogramEventFrame.load(null, archive, 3, 5, 2, false, token, p -> fail())));
    }

    @Test public void projectionWaitsForAPageAndDropsOnlyTheRegionWithAStaleEndpoint() throws Exception {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        SpectrogramArchive archive = new SpectrogramArchive();
        archive.append(new SpectrogramArchive.Part(fixture(8), 8, token));
        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
        try {
            state.onNewRecording(null, null);
            assertEquals("", state.recordingId);
            assertFalse(state.fitTime);
            state.onNewRecording(archive.id, archive);
            assertTrue(state.fitTime);
            AtomSpectraSpectrogramView.SelectionBound valid =
                    new AtomSpectraSpectrogramView.SelectionBound(0, 1);
            AtomSpectraSpectrogramView.SelectionBound stale =
                    new AtomSpectraSpectrogramView.SelectionBound(0, 1, "other", archive.tail().file, 1, 1);
            state.setSelection(valid, valid, valid, valid);
            state.selectRegion(false);
            state.selectRegion(true);
            for (int i = 0; i < 2; i++) {
                AtomSpectraSpectrogramData.Snapshot empty = data.takeSnapshot();
                state.pin(empty);
                state.project(empty);
                assertSame(valid, state.fgLeftBound);
                assertSame(valid, state.bgRightBound);
                assertTrue(state.bgSelected && state.fgSelected);
                if (i == 0) data.replace(new AtomSpectraSpectrogramData(), archive, 0);
            }
            AtomSpectraSpectrogramData loaded = new AtomSpectraSpectrogramData();
            loaded.addWindowSegment(null, 8, 0, archive.tail().detector);
            try (SpectrogramReader reader = new SpectrogramReader(archive.tail().file, 8)) {
                reader.scanRange(0, 3, row -> loaded.addRow(row, reader.indexed));
            }
            data.replace(loaded, archive, 0);
            AtomSpectraSpectrogramData.Snapshot page = data.takeSnapshot();
            for (int end = 0; end < 4; end++) {
                state.selectRegion(true);
                state.selectRegion(false);
                state.setSelection(end == 0 ? stale : valid, end == 1 ? stale : valid,
                        end == 2 ? stale : valid, end == 3 ? stale : valid);
                state.project(page);
                boolean lostBackground = end < 2;
                assertEquals(lostBackground, state.bgLost);
                assertEquals(!lostBackground, state.fgLost);
                assertEquals(!lostBackground, state.bgSelected);
                assertEquals(lostBackground, state.fgSelected);
                assertEquals(lostBackground ? 0 : 1, page.globalRow(state.bgLeftBound));
                assertEquals(lostBackground ? 0 : 1, page.globalRow(state.bgRightBound));
                assertEquals(lostBackground ? 1 : 0, page.globalRow(state.fgLeftBound));
                assertEquals(lostBackground ? 1 : 0, page.globalRow(state.fgRightBound));
            }
        } finally {
            state.onNewRecording("");
        }
    }

    @Test public void selectionBoundsRequireBothFileAndGlobalCoordinatesAndSurviveEmptyParts() throws Exception {
        SpectrogramArchive archive = new SpectrogramArchive();
        assertNull(archive.tail());
        assertEquals(0, archive.window(0, 1, token, n -> fail()).rowCount());
        SpectrogramArchive deferred = new SpectrogramArchive();
        SpectrogramArchive.Part waiting = new SpectrogramArchive.Part(fixture(8), 8, token, n -> {}, null, true);
        deferred.append(waiting);
        assertEquals("Verification incomplete", assertThrows(IOException.class,
                () -> deferred.awaitVerified(token)).getMessage());
        try (SpectrogramReader reader = new SpectrogramReader(waiting.file, 8)) {
            waiting.verified = reader.validate(token, 1 << 20, n -> {});
        }
        deferred.awaitVerified(token);
        File empty = tmp.newFile(), file = tmp.newFile();
        SpectrogramArchive.Part first = new SpectrogramArchive.Part(empty, "D", 4, 0);
        SpectrogramArchive.Part part = new SpectrogramArchive.Part(file, "D", 4, 5);
        archive.append(first);
        archive.append(part);
        part.bounds.hasStart = true;
        assertTrue(archive.needsOrder());
        archive.arrange(false);
        assertSame(part, archive.tail());
        part.bounds.hasEnd = true;
        assertFalse(archive.needsOrder());
        archive.arrange(false);
        assertEquals(5, archive.total);
        assertEquals(0, part.first);
        AtomSpectraSpectrogramView.SelectionBound local = new AtomSpectraSpectrogramView.SelectionBound(1, 2);
        assertNull(archive.anchor(-1, local));
        assertNull(archive.anchor(5, local));
        AtomSpectraSpectrogramView.SelectionBound bound = archive.anchor(4, local);
        assertEquals(file, bound.file);
        assertEquals(4, bound.fileRow);
        assertTrue(archive.contains(bound));
        for (long[] pair : new long[][]{{-1, -1}, {5, 5}, {2, 1}})
            assertFalse(archive.contains(new AtomSpectraSpectrogramView.SelectionBound(
                    1, 2, bound.recording, file, pair[0], pair[1])));
        for (int[] range : new int[][]{{-1, 1}, {6, 1}, {0, 0}})
            assertThrows(IllegalArgumentException.class, () -> archive.window(range[0], range[1], token, n -> fail()));
        first.count = Long.MAX_VALUE;
        assertEquals("Row count overflow", assertThrows(IOException.class, () -> archive.arrange(true)).getMessage());
    }

    @Test public void verificationDistinguishesTruncatedAndDamagedFinalRowsForBothVersions() throws Exception {
        for (int version : new int[]{7, 8}) {
            File file = new File(tmp.getRoot(), "final-row-" + version);
            byte[] empty;
            if (version == 7) {
                try (aswf.AswfWriter.WriterSession writer = aswf.AswfWriter.createAppendOnly(file.getPath(), 2)) {
                    empty = Files.readAllBytes(file.toPath());
                    writer.write(new long[]{1, 2}, 1000);
                    writer.write(new long[]{3, 4}, 2000);
                }
            } else {
                try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createAppendOnly(file.getPath(), 2)) {
                    empty = Files.readAllBytes(file.toPath());
                    writer.write(new long[]{1, 2}, 1000);
                    writer.write(new long[]{3, 4}, 2000);
                }
            }
            byte[] bytes = Files.readAllBytes(file.toPath());
            Files.write(file.toPath(), empty);
            try (SpectrogramReader reader = new SpectrogramReader(file, version)) {
                assertEquals(0, reader.rows);
                SpectrogramReader.Bounds edges = reader.edges(token);
                assertFalse(edges.hasStart);
                assertFalse(edges.hasEnd);
            }
            byte[] truncated = java.util.Arrays.copyOf(bytes, bytes.length - 1);
            Files.write(file.toPath(), truncated);
            try (SpectrogramReader reader = new SpectrogramReader(file, version)) {
                assertEquals(1, reader.rows);
                assertFalse(reader.complete);
                int[] visits = {0};
                reader.validate(token, 1 << 20, ignored -> {}, row -> {
                    assertEquals(1000, row.micros);
                    assertArrayEquals(new long[]{1, 2}, row.counts);
                    visits[0]++;
                });
                assertEquals(1, visits[0]);
            }
            assertArrayEquals(truncated, Files.readAllBytes(file.toPath()));
            bytes[bytes.length - 1] ^= 1;
            Files.write(file.toPath(), bytes);
            try (SpectrogramReader reader = new SpectrogramReader(file, version)) {
                assertEquals(1, reader.rows);
                assertEquals("Invalid or ambiguous ASWF tail", assertThrows(IOException.class,
                        () -> reader.validate(token, 1 << 20, ignored -> fail(), row -> fail())).getMessage());
            }
            assertArrayEquals(bytes, Files.readAllBytes(file.toPath()));
        }
    }

    private File changingGrid(int width, int[] grids) throws Exception {
        File file = new File(tmp.getRoot(), "grids-" + width + ".aswf");
        String metadata = "{\"kind\":\"export\",\"source\":\"native\",\"calibration\":[0,1],"
                + "\"grids\":{\"1\":{\"channels\":" + width + ",\"calibration\":[2,3]}}}";
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.openRawHeader(
                file.getPath(), metadata, 2, 4, 15, 0, null)) {
            for (int i = 0; i < grids.length; i++) {
                long[] counts = new long[grids[i] == 0 ? 2 : width];
                counts[0] = i + 1;
                counts[counts.length - 1] = 2;
                writer.write(aswf8.Spectrum.of((i + 2L) * 10000000L, 1000000, 1, i,
                        grids[i], counts, null, Collections.emptyMap()));
            }
            writer.complete();
        }
        return file;
    }

    @Test public void multilevelReductionIsolatesChangesOfGridAndRecoversAfterMixedPairs() throws Exception {
        int[] grids = {0, 0, 1, 1, 1, 1, 1, 1, 0, 1, 0, 0};
        File file = changingGrid(3, grids);
        int[] next = {0, 0};
        int[] bins = {4, 2};
        SpectrogramBins.Sink[] sinks = new SpectrogramBins.Sink[2];
        for (int level = 0; level < bins.length; level++) {
            final int k = level;
            sinks[k] = (counts, seconds, scale, start, end, telemetry, dose, compensated,
                        gap, rows, peaks, tail, max, offset) -> {
                int first = next[k], after = first + bins[k];
                boolean mixed = k == 0 ? first != 4 : first == 8;
                int width = grids[first] == 0 ? 2 : 3;
                assertEquals(bins[k], rows);
                assertEquals((first + 1) * 1000L, start);
                assertEquals((after + 1) * 1000L, end);
                assertEquals(mixed, gap);
                assertEquals(width, counts.length);
                assertEquals(width, peaks.length);
                assertArrayEquals(width == 2 ? new double[]{0, 1} : new double[]{2, 3}, scale, 0);
                assertEquals(mixed ? 0 : rows, seconds, 0);
                if (mixed) {
                    assertArrayEquals(new long[width], counts);
                } else {
                    assertEquals((first + 1 + after) * rows / 2, counts[0]);
                    assertEquals(2 * rows, counts[width - 1]);
                    assertEquals(after, peaks[0], 0);
                    assertEquals(2, peaks[width - 1], 0);
                    assertEquals(after + 2, max, 0);
                    assertEquals(rows - 1, offset);
                }
                next[k] = after;
            };
        }
        try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
            SpectrogramBins.scanLevels(reader, 0, grids.length, bins, token, sinks);
        }
        assertArrayEquals(new int[]{12, 12}, next);
    }

    @Test public void oversizedSecondaryGridNeverLeavesAPartialWindowInTheCache() throws Exception {
        int[] grids = new int[67];
        java.util.Arrays.fill(grids, 1, 64, 1);
        File file = changingGrid(65536, grids);
        SpectrogramArchive.Part part = new SpectrogramArchive.Part(file, 8, token);
        SpectrogramWindowLoader loader = new SpectrogramWindowLoader();
        try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
            assertEquals(2, reader.channels);
            for (int from : new int[]{0, 57, 63, 24}) {
                int to = Math.min(grids.length, from + 10);
                AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
                data.addWindowSegment(null, 8, from, "A");
                loader.read(part, reader, from, to, data, token);
                AtomSpectraSpectrogramData.SegmentData segment = data.takeSnapshot().getSegments().get(0);
                assertEquals(to - from, segment.getSpectrogram().size());
                for (int i = from; i < to; i++) {
                    float[] rates = segment.getSpectrogram().get(i - from);
                    assertEquals(grids[i] == 0 ? 2 : AtomSpectraSpectrogramData.CHANNEL_COUNT, rates.length);
                    assertEquals(i + 1, rates[0], 0);
                    assertEquals(2, rates[rates.length - 1], 0);
                    assertEquals(1, segment.getDurations().get(i - from), 0);
                }
            }
        } finally {
            loader.close();
        }
    }

    @Test public void cachedAndLowMemoryWindowsReturnExactlyTheRequestedRows() throws Exception {
        File file = fixture(8);
        SpectrogramArchive.Part part = new SpectrogramArchive.Part(file, 8, token);
        SpectrogramWindowLoader loader = new SpectrogramWindowLoader();
        try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
            for (int[] range : new int[][]{{65, 191}, {113, 134}, {ROWS - 12, ROWS},
                    {ROWS - 7, ROWS - 1}, {61, 69}}) {
                int from = range[0], to = range[1];
                if (from == 61) SpectrogramMemory.trim();
                AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
                data.addWindowSegment(null, 8, from, "A");
                loader.read(part, reader, from, to, data, token);
                AtomSpectraSpectrogramData.SegmentData segment = data.takeSnapshot().getSegments().get(0);
                assertEquals(to - from, segment.getSpectrogram().size());
                for (int i = from; i < to; i++) {
                    double seconds = duration(i) / 1e6;
                    assertEquals(seconds, segment.getDurations().get(i - from), 1e-6);
                    float[] rates = segment.getSpectrogram().get(i - from);
                    for (int c = 0; c < CHANNELS; c++) {
                        assertEquals(seconds == 0 ? 0f : (float) (count(i, c) / seconds), rates[c], 0);
                    }
                }
            }
        } finally {
            loader.close();
            SpectrogramMemory.reset();
        }
    }

    @Test public void memoryPressureEvictsOldLivePartsWithoutMovingGlobalRowsOrPinnedSnapshots() {
        SpectrogramMemory.trim();
        try {
            int limit = Math.max(1, AtomSpectraSpectrogramData.windowLimit());
            AtomSpectraSpectrogramData loaded = new AtomSpectraSpectrogramData();
            loaded.setLimit(limit + 3);
            loaded.addWindowSegment(null, 8, 0, "A");
            loaded.addDelta(new long[]{1}, 1, 1000, new double[]{0, 1}, RowTelemetry.EMPTY);
            loaded.addWindowSegment(null, 8, 0, "A");
            for (int i = 0; i < limit + 2; i++)
                loaded.addDelta(new long[]{i + 2}, 1, 2000 + i * 1000L, new double[]{0, 1}, RowTelemetry.EMPTY);
            SpectrogramArchive archive = new SpectrogramArchive();
            archive.live = true;
            archive.total = limit + 3;
            AtomSpectraSpectrogramData model = new AtomSpectraSpectrogramData();
            model.replace(loaded, archive, 0);
            AtomSpectraSpectrogramData.Snapshot pinned = model.takeSnapshot();
            model.trimTail();
            AtomSpectraSpectrogramData.Snapshot trimmed = model.takeSnapshot();
            assertEquals(3, trimmed.firstRow());
            assertEquals(pinned.totalRows(), trimmed.totalRows());
            assertEquals(1, trimmed.getSegments().size());
            assertEquals(2, trimmed.resolveExportRanges(0, 0, 0, 0).get(0).fileFromDelta);
            assertEquals(4, trimmed.getSegments().get(0).getSpectrogram().get(0)[0], 0);
            assertEquals(0, pinned.firstRow());
            assertEquals(2, pinned.getSegments().size());
            assertEquals(1, pinned.getSegments().get(0).getSpectrogram().get(0)[0], 0);
        } finally {
            SpectrogramMemory.reset();
        }
    }

    @Test public void visibleSnapshotKeepsItsGridCountsAndFileOffsetsAfterLiveEviction() {
        AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
        data.setLimit(2);
        data.addWindowSegment(null, 8, 35000, "A");
        data.addDelta(new long[]{10, 4, 0}, 2, 2000, new double[]{1, 3}, RowTelemetry.EMPTY);
        data.addDelta(new long[]{11, 5, 0}, 1, 3000, new double[]{1, 3}, RowTelemetry.EMPTY);
        AtomSpectraSpectrogramData.Snapshot visible = data.takeSnapshot();

        // Simulate the writer advancing past both handles before the export worker starts.
        data.addDelta(new long[]{41, 5, 0}, 1, 4000, new double[]{7, 4}, RowTelemetry.EMPTY);
        data.addDelta(new long[]{45, 7, 0}, 1, 5000, new double[]{7, 4}, RowTelemetry.EMPTY);
        AtomSpectraSpectrogramData.Snapshot current = data.takeSnapshot();
        assertEquals(35002, current.resolveExportRanges(0, 0, 0, 1).get(0).fileFromDelta);
        assertEquals(11, current.channelToEnergy(0, 0, 1), 0);
        assertArrayEquals(new double[]{43, 6, 0}, current.averageSpectrum(0, 0, 0, 1), 0);

        assertEquals(35000, visible.resolveExportRanges(0, 1, 0, 0).get(0).fileFromDelta);
        assertEquals(35001, visible.resolveExportRanges(0, 1, 0, 0).get(0).fileToDelta);
        assertEquals(4, visible.channelToEnergy(0, 1, 1), 0);
        assertArrayEquals(new double[]{7, 3, 0}, visible.averageSpectrum(0, 1, 0, 0), 0);
    }

    // Include empty exposures with deliberately nonempty counts. They must not
    // contribute to an integrated spectrum, even at cache boundaries.
    private static long duration(int row) {
        return row % 11 == 0 ? 0 : 100003L + (row * 7919L) % 1000000;
    }

    private static long count(int row, int channel) {
        if ((row + channel) % 7 == 0) return 0;
        if (channel == CHANNELS - 1) return 0xffffffffL - row;
        return (row * 31L + channel * 13L + 1) % 1009;
    }

    private static long[] counts(int row) {
        long[] result = new long[CHANNELS];
        for (int ch = 0; ch < CHANNELS; ch++) result[ch] = count(row, ch);
        return result;
    }

    private File fixture(int version) throws IOException {
        File file = new File(tmp.getRoot(), "range-" + version + ".aswf");
        if (version == 7) {
            try (aswf.AswfWriter.WriterSession writer = aswf.AswfWriter.createLive(file.getPath(), CHANNELS)) {
                for (int i = 0; i < ROWS; i++) writer.write(counts(i), duration(i));
                writer.complete();
            }
        } else {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), CHANNELS)) {
                for (int i = 0; i < ROWS; i++) writer.write(counts(i), duration(i));
                writer.complete();
            }
        }
        return file;
    }

    /** Independent reference calculated from the input, without using the reader or reducer. */
    private static void assertSum(int first, int stop, Sum actual) {
        long[] expected = new long[CHANNELS];
        long micros = 0, total = 0;
        for (int row = first; row < stop; row++) {
            int source = row % ROWS;
            if (duration(source) == 0) continue;
            micros += duration(source);
            for (int ch = 0; ch < CHANNELS; ch++) {
                expected[ch] += count(source, ch);
                total += count(source, ch);
            }
        }
        if (micros == 0) assertNull(actual.counts);
        else assertArrayEquals("rows " + first + ".." + stop, expected, actual.counts);
        assertEquals(micros, actual.micros);
        assertEquals(total, actual.total);
    }

    private static final class Steps implements SpectrogramBlockSums.Progress {
        long raw, cached;
        @Override public void run() { raw++; }
        @Override public void advance(long n) { cached += n; }
    }

    @Test public void indexedReaderChecksMemoryBeforeScanningAndCanRetry() throws Exception {
        File file = new File(tmp.getRoot(), "indexed.aswf");
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), CHANNELS)) {
            for (int i = 0; i < 10; i++) writer.write(counts(i), duration(i));
            writer.complete();
        }
        try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
            assertTrue(reader.indexed);
            assertThrows(IOException.class, () -> reader.validate(token, 1599, last -> fail()));
            assertThrows(IOException.class, () -> SpectrogramRangeExporter.sumAswf(reader, 0,
                    Runtime.getRuntime().maxMemory() / 480 + 1, new Sum(), token, () -> fail()));
            SpectrogramReader.Bounds verified = reader.validate(token, 1600, last -> {});
            assertFalse(verified.duplicates);
            assertFalse(verified.gaps);
            Sum exact = new Sum();
            SpectrogramRangeExporter.sumAswf(reader, 0, 10, exact, token, () -> {});
            assertSum(0, 10, exact);
        }
    }

    @Test public void damagedSignaturesRetainBothOpenErrorsWithoutChangingInput() throws Exception {
        File file = tmp.newFile();
        for (String text : new String[]{"FORMAT: 3", "\ufeffFORMAT: 3"}) {
            java.nio.file.Files.write(file.toPath(), text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            assertEquals(0, SpectrogramReader.version(file));
        }
        for (String prefix : new String[]{"", "BINARY", "AXYZ12", "ASXYZ1", "ASW7xx", "ASW8\\0"}) {
            java.nio.file.Files.write(file.toPath(), prefix.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            assertThrows(IOException.class, () -> SpectrogramReader.version(file));
        }
        assertThrows(IOException.class, () -> new SpectrogramReader(file, 9));
        for (int v : new int[]{7, 8}) {
            byte[] header = {'A', 'S', 'W', (byte) ('0' + v), (byte) v, 0};
            java.nio.file.Files.write(file.toPath(), header);
            assertEquals(v, SpectrogramReader.version(file));
            IOException error = assertThrows(IOException.class, () -> new SpectrogramReader(file, v));
            assertEquals(1, error.getSuppressed().length);
            assertTrue(error.getSuppressed()[0] instanceof IOException);
            assertArrayEquals(header, java.nio.file.Files.readAllBytes(file.toPath()));
        }
    }

    @Test public void incompatibleOrOverflowedBlockFallsBackToExactSourceRows() throws Exception {
        File file = fixture(8);
        SpectrogramArchive.Part part = new SpectrogramArchive.Part(file, 8, token);
        try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
            for (int mode = 0; mode < 3; mode++) {
                SpectrogramBlockSums blocks = SpectrogramBlockSums.create(part, 8, 1024);
                assertNotNull(blocks);
                long[] initial = new long[CHANNELS];
                initial[0] = mode == 0 ? Long.MAX_VALUE : 2;
                long[] next = new long[CHANNELS];
                next[0] = 1;
                SpectrogramReader.Row time = new SpectrogramReader.Row(next, null, 1000000, 10000000,
                        1, 0, Collections.emptyMap(), true);
                blocks.time(time);
                blocks.group(8, initial, new double[]{0, 1}, false, "A");
                blocks.time(time);
                blocks.group(16, next, new double[]{0, mode == 1 ? 2 : 1}, false, mode == 2 ? "B" : "A");
                Steps steps = new Steps();
                Sum sum = new Sum();
                blocks.add(reader, 0, ROWS, sum, token, steps);
                assertEquals(ROWS, steps.raw);
                assertEquals(0, steps.cached);
                assertSum(0, ROWS, sum);
            }
        }
    }

    @Test public void exactSlicesAtBothEndsAndMiddleMatchInputWithAndWithoutBlocks() throws Exception {
        for (int version : new int[]{7, 8}) {
            File file = fixture(version);
            SpectrogramArchive.Part part = new SpectrogramArchive.Part(file, version, token, ignored -> {}, null, true);
            SpectrogramBlockSums blocks = SpectrogramBlockSums.create(part, 8, 1 << 20);
            assertNotNull(blocks);
            try (SpectrogramReader reader = new SpectrogramReader(file, version)) {
                SpectrogramBins.Sink sink = (a,b,c,d,e,f,g,h,i,j,k,l,m,n) -> {};
                SpectrogramBins.scanLevels(reader, 0, ROWS, new int[]{8,4,1}, token,
                        new SpectrogramBins.Sink[]{sink,sink,sink}, false, blocks);
                int[][] ranges = {
                        {0, ROWS}, {0, 1}, {515, 516}, {ROWS-1, ROWS},
                        {0, 11}, {510, 521}, {ROWS-11, ROWS},
                        {0, 257}, {387, 644}, {ROWS-257, ROWS},
                        {254, 259}, {511, 514}, {1023, ROWS}, {8, 16}, {10, 11}
                };
                for (int[] range : ranges) {
                    int first = range[0], stop = range[1];
                    Sum direct = new Sum(), accelerated = new Sum();
                    SpectrogramRangeExporter.sumAswf(reader, first, stop, direct, token, () -> {});
                    Steps steps = new Steps();
                    blocks.add(reader, first, stop, accelerated, token, steps);
                    assertSum(first, stop, direct);
                    assertSum(first, stop, accelerated);
                    assertEquals(stop - first, steps.raw + steps.cached);
                    assertEquals(direct.end, accelerated.end);
                    assertEquals(direct.startMillis, accelerated.startMillis);
                    assertEquals(direct.device, accelerated.device);
                    assertArrayEquals(direct.calibration, accelerated.calibration, 0);
                }
                // A whole partial tail is cacheable, whereas incomplete edges
                // of a block must be read from the original rows.
                Steps whole = new Steps(), edges = new Steps();
                blocks.add(reader, 0, ROWS, new Sum(), token, whole);
                blocks.add(reader, 3, 21, new Sum(), token, edges);
                assertEquals(ROWS, whole.cached);
                assertEquals(8, edges.cached);
                assertEquals(10, edges.raw);
                CancellationToken cancelled = new CancellationToken();
                assertThrows(InterruptedIOException.class,
                        () -> blocks.add(reader, 0, ROWS, new Sum(), cancelled, cancelled::cancel));
            }
        }
    }

    @Test public void multilevelGroupsAndPartialTailMatchOriginalRows() throws Exception {
        File file = fixture(8);
        try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
            int[] bins = {32, 8, 1};
            int[] next = {0, 0, 0};
            SpectrogramBins.Sink[] sinks = new SpectrogramBins.Sink[bins.length];
            for (int level = 0; level < bins.length; level++) {
                final int k = level;
                sinks[level] = (values, seconds, grid, start, end, telemetry, dose, compensated,
                                gap, rows, peaks, tailPeak, peakCps, peakOffset) -> {
                    int first = next[k], stop = Math.min(ROWS, first + bins[k]);
                    long[] expected = new long[CHANNELS];
                    long micros = 0;
                    for (int row = first; row < stop; row++) {
                        micros += duration(row);
                        if (duration(row) != 0)
                            for (int ch = 0; ch < CHANNELS; ch++) expected[ch] += count(row, ch);
                    }
                    assertArrayEquals(expected, values);
                    assertEquals(micros / 1000000.0, seconds, 1.e-9);
                    assertEquals(stop - first, rows);
                    next[k] = stop;
                };
            }
            SpectrogramBins.scanLevels(reader, 0, ROWS, bins, token, sinks, false, null);
            assertArrayEquals(new int[]{ROWS, ROWS, ROWS}, next);
            for (int[] invalid : new int[][]{{7, 4}, {0, 1}, {4, -1}})
                assertThrows(IllegalArgumentException.class, () -> SpectrogramBins.scanLevels(
                        reader, 0, ROWS, invalid, token, new SpectrogramBins.Sink[]{sinks[0], sinks[1]}));
        }
    }

    @Test public void signalAndBackgroundReuseExactSumsAcrossFileBoundaryAndSwap() throws Exception {
        SpectrogramArchive archive = new SpectrogramArchive();
        for (int version : new int[]{7, 8}) {
            File file = fixture(version);
            SpectrogramArchive.Part part = new SpectrogramArchive.Part(file, version, token, ignored -> {}, null, true);
            part.blocks = SpectrogramBlockSums.create(part, 8, 1 << 20);
            assertNotNull(part.blocks);
            try (SpectrogramReader reader = new SpectrogramReader(file, version)) {
                SpectrogramBins.Sink sink = (a,b,c,d,e,f,g,h,i,j,k,l,m,n) -> {};
                SpectrogramBins.scanLevels(reader, 0, ROWS, new int[]{8}, token,
                        new SpectrogramBins.Sink[]{sink}, false, part.blocks);
            }
            archive.append(part);
        }
        int[] reads = {0};
        SpectrogramSelectionSums sums = new SpectrogramSelectionSums((range, t, progress) -> {
            reads[0]++;
            return SpectrogramSelectionSums.readBlocks(archive, range, t, progress);
        });
        SpectrogramArchive.Range signal = new SpectrogramArchive.Range(archive.id, 500, 540, Collections.emptyList());
        SpectrogramArchive.Range background = new SpectrogramArchive.Range(
                archive.id, ROWS - 5, ROWS + 7, Collections.emptyList());
        assertEquals(54, sums.prepare(archive, signal, background));
        Sum fg = sums.read(archive, signal, false, token, () -> {});
        Sum bg = sums.read(archive, background, true, token, () -> {});
        assertSum(500, 541, fg);
        assertSum(ROWS - 5, ROWS + 8, bg);
        assertTrue(SpectrogramEventAnalysis.compatible(fg, bg));
        assertEquals(0, sums.prepare(archive, background, signal));
        assertSame(bg, sums.read(archive, background, false, token, () -> {}));
        assertSame(fg, sums.read(archive, signal, true, token, () -> {}));
        assertEquals(2, reads[0]);
        SpectrogramArchive.Range moved = new SpectrogramArchive.Range(archive.id, 500, 541, Collections.emptyList());
        assertEquals(42, sums.prepare(archive, moved, signal));
        assertSum(500, 542, sums.read(archive, moved, false, token, () -> {}));
        assertSame(fg, sums.read(archive, signal, true, token, () -> {}));
        assertEquals(3, reads[0]);
    }

    @Test public void incompatibleAndOverflowingSelectionsFailInsteadOfChangingTheGrid() throws Exception {
        Sum sum = new Sum();
        sum.add(new long[]{1, 2}, 1000000, 0, new double[]{0, 1}, "A");
        assertThrows(SpectrogramRangeExporter.IncompatibleScale.class,
                () -> sum.add(new long[]{1, 2}, 1000000, 0, new double[]{0, 2}, "A"));
        assertThrows(SpectrogramRangeExporter.IncompatibleScale.class,
                () -> sum.add(new long[]{1, 2}, 1000000, 0, new double[]{0, 1}, "B"));
        assertThrows(SpectrogramRangeExporter.IncompatibleScale.class,
                () -> sum.add(new long[]{1}, 1000000, 0, new double[]{0, 1}, "A"));
        Sum other = new Sum();
        assertFalse(SpectrogramEventAnalysis.compatible(other, sum));
        assertFalse(SpectrogramEventAnalysis.compatible(sum, other));
        other.add(new long[]{2, 1}, 1000000, 0, new double[]{0, 1}, "B");
        assertFalse(SpectrogramEventAnalysis.compatible(sum, other));
        Sum differentChannels = new Sum(), differentGrid = new Sum();
        differentChannels.add(new long[]{3}, 1000000, 0, new double[]{0, 1}, "A");
        differentGrid.add(new long[]{1, 2}, 1000000, 0, new double[]{0, 2}, "A");
        assertFalse(SpectrogramEventAnalysis.compatible(sum, differentChannels));
        assertFalse(SpectrogramEventAnalysis.compatible(sum, differentGrid));
        Sum overflow = new Sum();
        assertThrows(IOException.class, () -> overflow.add(new long[]{-1}, 1, 0, new double[]{0, 1}, "A"));
        overflow.add(new long[]{Long.MAX_VALUE}, 1, 0, new double[]{0, 1}, "A");
        assertThrows(IOException.class, () -> overflow.add(new long[]{1}, 1, 0, new double[]{0, 1}, "A"));
    }

    @Test public void cancelledWindowReadLeavesOutputEmptyAndDoesNotPoisonTheLoader() throws Exception {
        File file = fixture(8);
        SpectrogramArchive.Part part = new SpectrogramArchive.Part(file, 8, token);
        SpectrogramWindowLoader loader = new SpectrogramWindowLoader();
        int from = 57, to = 130;
        try {
            CancellationToken cancelled = new CancellationToken();
            cancelled.cancel();
            AtomSpectraSpectrogramData rejected = new AtomSpectraSpectrogramData();
            rejected.addWindowSegment(null, 8, from, "A");
            try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
                assertThrows(InterruptedIOException.class,
                        () -> loader.read(part, reader, from, to, rejected, cancelled));
            }
            AtomSpectraSpectrogramData.Snapshot rejectedPage = rejected.takeSnapshot();
            assertEquals(0, rejectedPage.rowCount());
            assertEquals(0, rejectedPage.getSegments().get(0).getDurations().size());
            assertEquals(0, rejectedPage.getSegments().get(0).getSpectrogram().size());

            AtomSpectraSpectrogramData accepted = new AtomSpectraSpectrogramData();
            accepted.addWindowSegment(null, 8, from, "A");
            try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
                loader.read(part, reader, from, to, accepted, token);
            }
            AtomSpectraSpectrogramData.SegmentData segment = accepted.takeSnapshot().getSegments().get(0);
            assertEquals(to - from, segment.getDurations().size());
            assertEquals(to - from, segment.getSpectrogram().size());
            for (int i = from; i < to; i++) {
                double seconds = duration(i) / 1e6;
                assertEquals(seconds, segment.getDurations().get(i - from), 1e-6);
                float[] rates = segment.getSpectrogram().get(i - from);
                for (int c = 0; c < CHANNELS; c++)
                    assertEquals(seconds == 0 ? 0f : (float) (count(i, c) / seconds), rates[c], 0);
            }
        } finally {
            loader.close();
            SpectrogramMemory.reset();
        }
    }

    @Test public void smallStrideInvalidationKeepsNeighborsAndRereadsOnlyTheMiddleBlock() throws Exception {
        File file = fixture(8);
        SpectrogramArchive.Part part = new SpectrogramArchive.Part(file, 8, token);
        int bin = 8;
        long groups = (ROWS + bin - 1L) / bin;
        // The budget admits all coarse groups, keeping the block stride equal to one bin.
        long budget = groups * (512L + 8L * part.channels);
        SpectrogramBlockSums blocks = SpectrogramBlockSums.create(part, bin, budget);
        assertNotNull(blocks);
        try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
            SpectrogramBins.Sink sink = (a, b, c, d, e, f, g, h, i, j, k, l, m, n) -> {};
            SpectrogramBins.scanLevels(reader, 0, ROWS, new int[]{bin}, token,
                    new SpectrogramBins.Sink[]{sink}, false, blocks);

            // The second coarse group of block 64 (rows 512..519) is incompatible
            // with its first group, so only this middle block must be discarded.
            SpectrogramReader.Row incompatible = new SpectrogramReader.Row(new long[]{1}, null,
                    1000000, 10000000, 1, 0, Collections.emptyMap(), true);
            blocks.time(incompatible);
            blocks.group(520, new long[]{1}, new double[]{0, 2}, false, "incompatible");

            Steps left = new Steps();
            Sum leftSum = new Sum();
            blocks.add(reader, 504, 512, leftSum, token, left);
            assertEquals(0, left.raw);
            assertEquals(8, left.cached);
            assertSum(504, 512, leftSum);

            Steps middle = new Steps();
            Sum middleSum = new Sum();
            blocks.add(reader, 512, 520, middleSum, token, middle);
            assertEquals(8, middle.raw);
            assertEquals(0, middle.cached);
            assertSum(512, 520, middleSum);

            Steps right = new Steps();
            Sum rightSum = new Sum();
            blocks.add(reader, 520, 528, rightSum, token, right);
            assertEquals(0, right.raw);
            assertEquals(8, right.cached);
            assertSum(520, 528, rightSum);

            Steps full = new Steps();
            Sum fullSum = new Sum();
            blocks.add(reader, 0, ROWS, fullSum, token, full);
            assertEquals(8, full.raw);
            assertEquals(ROWS - 8, full.cached);
            assertSum(0, ROWS, fullSum);
        }
    }

    @Test public void invalidAggregationBoundsFailBeforeChangingTheAccumulator() throws Exception {
        File file = fixture(8);
        SpectrogramArchive.Part part = new SpectrogramArchive.Part(file, 8, token);
        SpectrogramBlockSums blocks = SpectrogramBlockSums.create(part, 8, 1 << 20);
        assertNotNull(blocks);
        try (SpectrogramReader reader = new SpectrogramReader(file, 8)) {
            SpectrogramBins.Sink sink = (a, b, c, d, e, f, g, h, i, j, k, l, m, n) -> {};
            SpectrogramBins.scanLevels(reader, 0, ROWS, new int[]{8}, token,
                    new SpectrogramBins.Sink[]{sink}, false, blocks);
            blocks.add(reader, ROWS, ROWS, new Sum(), token, () -> fail());
            long[][] invalid = {{-1, 8}, {8, 7}, {ROWS, ROWS + 1}, {0, ROWS + 1}, {Long.MIN_VALUE, 0}};
            for (long[] bounds : invalid) {
                Sum target = new Sum();
                assertThrows(IllegalArgumentException.class,
                        () -> SpectrogramBlockSums.raw(reader, bounds[0], bounds[1], target, token, () -> fail()));
                assertThrows(java.util.Arrays.toString(bounds), IllegalArgumentException.class,
                        () -> blocks.add(reader, bounds[0], bounds[1], target, token, () -> fail()));
                assertNull(target.counts);
                assertEquals(0, target.micros);
                assertEquals(0, target.total);

                long[] seededCounts = {13, 29, 47};
                double[] seededGrid = {0, 1, 2};
                Sum seeded = new Sum();
                seeded.add(seededCounts.clone(), 1234567, 7654321, seededGrid.clone(), "kept");
                assertThrows(java.util.Arrays.toString(bounds), IllegalArgumentException.class,
                        () -> SpectrogramBlockSums.raw(reader, bounds[0], bounds[1], seeded, token, () -> fail()));
                assertThrows(java.util.Arrays.toString(bounds), IllegalArgumentException.class,
                        () -> blocks.add(reader, bounds[0], bounds[1], seeded, token, () -> fail()));
                assertArrayEquals(seededCounts, seeded.counts);
                assertArrayEquals(seededGrid, seeded.calibration, 0);
                assertEquals(1234567, seeded.micros);
                assertEquals(7654321, seeded.end);
                assertEquals(89, seeded.total);
                assertEquals("kept", seeded.device);
                assertNull(seeded.startMillis);
            }
        }
    }

    @Test public void damagedArchivePartIsNotPublishedAndCannotSeedAPartialWindow() throws Exception {
        File valid = fixture(8);
        byte[] original = Files.readAllBytes(valid.toPath());
        int row = -1, found = 0;
        for (int i = 0; i + 8 <= original.length; i++) {
            if (original[i] == 'R' && original[i + 1] == 'O' && original[i + 2] == 'W'
                    && (original[i + 3] == '7' || original[i + 3] == '8')) {
                if (++found == 2) {
                    row = i;
                    break;
                }
                i += 3;
            }
        }
        assertTrue("second ASWF row header", row >= 0);
        int size = (original[row + 4] & 255) | ((original[row + 5] & 255) << 8)
                | ((original[row + 6] & 255) << 16) | ((original[row + 7] & 255) << 24);
        assertTrue("valid second ASWF row length", size > 8 && row + size <= original.length);
        byte[] damaged = original.clone();
        damaged[row + size - 1] ^= 1;
        File corrupt = new File(tmp.getRoot(), "damaged-window.aswf");
        Files.write(corrupt.toPath(), damaged);

        SpectrogramArchive archive = new SpectrogramArchive();
        SpectrogramArchive.Part good = new SpectrogramArchive.Part(valid, 8, token);
        archive.append(good);
        long total = archive.total;
        assertThrows(IOException.class, () -> archive.append(new SpectrogramArchive.Part(corrupt, 8, token)));
        assertEquals(1, archive.parts.size());
        assertSame(good, archive.tail());
        assertEquals(total, archive.total);
        assertEquals(ROWS, archive.total);

        SpectrogramWindowLoader loader = new SpectrogramWindowLoader();
        try {
            SpectrogramArchive.Part stale = new SpectrogramArchive.Part(corrupt, "archive", CHANNELS, 64);
            for (int attempt = 0; attempt < 2; attempt++) {
                AtomSpectraSpectrogramData data = new AtomSpectraSpectrogramData();
                data.addWindowSegment(null, 8, 0, stale.detector);
                assertThrows(IOException.class, () -> {
                    try (SpectrogramReader reader = new SpectrogramReader(corrupt, 8)) {
                        loader.read(stale, reader, 0, Math.min(64L, reader.rows), data, token);
                    }
                });
            }
        } finally {
            loader.close();
            SpectrogramMemory.reset();
        }
        assertArrayEquals(damaged, Files.readAllBytes(corrupt.toPath()));
    }
}