package org.fe57.atomspectra;

import org.junit.Test;
import java.io.File;
import java.io.InterruptedIOException;
import java.util.Collections;
import java.util.Arrays;

import static org.junit.Assert.*;

public class SpectrogramEventSearchTest {
    private static SpectrogramEventSearch search(boolean fast, boolean slow, int start, int count) {
        return new SpectrogramEventSearch(new SpectrogramEventSearch.Options(fast, slow, 1, start != 0,
                start, start + count - 1));
    }

    private static SpectrogramReader.Row row(int sequence, int seconds, long[] counts) throws Exception {
        return new SpectrogramReader.Row(counts, null, seconds * 1000000L, Long.MIN_VALUE,
                1, sequence, Collections.emptyMap(), true);
    }

    @Test public void burstAtFirstOrLastRowUsesDisjointReferenceInsideSlice() throws Exception {
        for (int peak : new int[]{0, 10}) {
            SpectrogramEventSearch s = search(true, false, 24, 11);
            for (int i = 0; i < 11; i++) {
                long[] counts = new long[8192];
                counts[401] = i == peak ? 500 : 0;
                counts[6500] = 1000 - counts[401];
                s.accept(row(i, 2, counts));
            }
            assertEquals(1, s.hits.size());
            SpectrogramEventSearch.Hit hit = s.hits.get(0);
            assertEquals(24 + peak, hit.range.first);
            assertEquals(1, hit.range.size());
            assertEquals(8, hit.before.size());
            assertEquals(peak == 0 ? 27 : 24, hit.before.first);
            assertEquals(0, hit.low);
            assertEquals(511, hit.high);
            assertEquals(250, hit.toRate, 0);
            assertFalse(s.testedGrowth);
        }
    }

    @Test public void explicitPauseAndBadRowsBreakTheBackground() throws Exception {
        for (int mode = 0; mode < 4; mode++) {
            SpectrogramEventSearch s = search(true, true, 0, 11);
            for (int i = 0; i <= 10; i++) {
                boolean peak = i == 10;
                long end = (i + 1) * 10_000_000L + (peak && mode == 0 ? 10_000_000L : 0);
                byte[] start = java.nio.ByteBuffer.allocate(8).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                        .putLong(end - 10_000_000L).array();
                s.accept(new SpectrogramReader.Row(new long[]{peak ? 1000 : 1}, new double[]{0, peak && mode == 1 ? 2 : 1},
                        i == 7 && mode == 2 ? 0 : 1000000, end, 1, peak && mode == 3 ? 15 : i,
                        Collections.singletonMap(5, start), true));
            }
            assertFalse(s.testedBurst);
            assertTrue(s.hits.isEmpty());
        }
    }

    @Test public void burstReferenceRespectsChannelChangesClockReversalsAndExplicitStartTolerance() throws Exception {
        for (String mode : new String[]{"channels", "clock", "overlap", "tolerance"}) {
            SpectrogramEventSearch search = search(true, false, 0, 11);
            for (int i = 0; i <= 10; i++) {
                boolean peak = i == 10;
                long end = (i + 1) * 10_000_000L;
                if (peak && mode.equals("clock")) end -= 10_000_000L;
                long start = end - 10_000_000L;
                if (peak && mode.equals("overlap")) start -= 20_000L;
                if (peak && mode.equals("tolerance")) start -= 10_000L;
                byte[] field = java.nio.ByteBuffer.allocate(8).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                        .putLong(start).array();
                long[] counts = new long[peak && mode.equals("channels") ? 256 : 128];
                counts[15] = peak ? 1000 : 1;
                search.accept(new SpectrogramReader.Row(counts, null, 1000000, end, 1, i,
                        Collections.singletonMap(5, field), true));
            }
            boolean accepted = mode.equals("tolerance");
            assertEquals(mode, accepted, search.testedBurst);
            assertEquals(mode, accepted ? 1 : 0, search.hits.size());
            if (accepted) assertEquals(10, search.hits.get(0).range.first);
        }
    }

    @Test public void hourlyWindowsCarryOvershootAndKeepWholeSourceRows() throws Exception {
        SpectrogramEventSearch s = search(false, true, 90, 393);
        for (int i = 0; i < 393; i++) {
            long[] counts = new long[128];
            counts[40] = 100 + i;
            counts[2] = 1000 - counts[40];
            s.accept(timedRow(i, 100000L + (i + 1) * 55000L, 55_000_000L, counts));
        }
        assertFalse(s.testedBurst);
        assertTrue(s.testedGrowth);
        assertEquals(1, s.hits.size());
        SpectrogramEventSearch.Hit h = s.hits.get(0);
        assertTrue(h.growth);
        assertFalse(h.drift);
        assertEquals(90, h.range.first);
        assertEquals(482, h.range.last);
        assertEquals(36, h.trend.size);
        int row = 0;
        for (int i = 0; i < 36; i++) {
            int from = row;
            int stop = ((i + 1) * 600 + 54) / 55;
            long total = 0;
            while (row < stop) total += 100 + row++;
            double exposure = 55.0 * (stop - from);
            assertEquals(exposure, h.trend.exposure[i], 0);
            assertEquals(total / exposure, h.trend.rates[i], 1e-12);
            assertEquals(100000L + from * 55000L, h.trend.starts[i]);
            assertEquals(100000L + stop * 55000L, h.trend.ends[i]);
        }
        assertEquals(393, row);
        assertEquals(131, h.before.size());
        assertEquals(131, h.after.size());
        assertTrue(h.low <= 40 && h.high >= 40);
        assertTrue(h.toRate > h.fromRate);
    }

    @Test public void constantRateWithVariableExposureProducesNoEvents() throws Exception {
        SpectrogramEventSearch s = search(true, true, 0, 7500);
        for (int i = 0; i < 7500; i++) {
            int sec = i % 2 == 0 ? 60 : 20;
            long[] counts = new long[128];
            Arrays.fill(counts, sec * 17L);
            s.accept(row(i, sec, counts));
        }
        assertTrue(s.testedBurst && s.testedGrowth);
        assertTrue(s.hits.isEmpty());
    }

    @Test public void burstBackgroundHonorsSessionBoundariesSequenceWrapAndExposureLimit() throws Exception {
        for (String mode : new String[]{"wrap", "session", "overLimit"}) {
            SpectrogramEventSearch s = search(true, false, 0, 11);
            for (int i = 0; i <= 10; i++) {
                boolean peak = i == 10;
                long micros = peak ? 65_000_000L + (mode.equals("overLimit") ? 1 : 0) : 1_000_000L;
                long session = peak && mode.equals("session") ? 8 : 7;
                s.accept(new SpectrogramReader.Row(new long[]{peak ? 50000 : 1}, null,
                        micros, Long.MIN_VALUE, session, (0xfffffff6L + i) & 0xffffffffL,
                        Collections.emptyMap(), true));
            }
            boolean accepted = mode.equals("wrap");
            assertEquals(mode, accepted ? 1 : 0, s.hits.size());
            if (accepted) {
                SpectrogramEventSearch.Hit hit = s.hits.get(0);
                assertEquals(10, hit.range.first);
                assertEquals(50000.0 / 65, hit.toRate, 1e-9);
            }
        }
    }

    @Test public void growthRequiresHigherFinalRateAndKeepsSeparatePeaksAtTheSameTime() throws Exception {
        SpectrogramEventSearch s = search(false, true, 0, 6);
        for (int i = 0; i < 6; i++) {
            long[] counts = new long[128];
            counts[12] = (i + 1) * 1000L;
            counts[65] = i == 3 ? 100000 : 100;
            counts[110] = (i + 1) * 2000L;
            s.accept(row(i, 3600, counts));
        }
        assertTrue(s.testedGrowth);
        assertEquals(2, s.hits.size());
        for (int peak : new int[]{12, 110}) {
            SpectrogramEventSearch.Hit first = s.hits.get(0);
            SpectrogramEventSearch.Hit hit = first.low <= peak && peak <= first.high ? first : s.hits.get(1);
            assertTrue(hit.growth);
            assertFalse(hit.drift);
            assertTrue(hit.low <= peak && peak <= hit.high);
            assertEquals(0, hit.range.first);
            assertEquals(5, hit.range.last);
            double scale = peak == 12 ? 1000 : 2000;
            assertEquals(1.5 * scale / 3600, hit.fromRate, 1e-9);
            assertEquals(5.5 * scale / 3600, hit.toRate, 1e-9);
        }
    }

    @Test public void counterMovingNeighborMarksDriftWithoutHidingSignal() throws Exception {
        SpectrogramEventSearch s = search(false, true, 0, 24);
        for (int i = 0; i < 24; i++) {
            long[] counts = new long[128];
            counts[40] = 100 + i * 1000L;
            counts[42] = 30000 - counts[40];
            s.accept(row(i, 3600, counts));
        }
        assertFalse(s.hits.isEmpty());
        assertTrue(s.hits.get(0).drift);
    }

    @Test public void actualFileScanUsesGlobalSliceCoordinatesAndCancels() throws Exception {
        File dir = java.nio.file.Files.createTempDirectory("event-search").toFile();
        File file = new File(dir,"test.aswf");
        try {
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.open(file.getPath(), 128)) {
                for (int i = 0; i < 200; i++) {
                    long[] counts = new long[128];
                    counts[25] = i == 30 || i == 130 ? 250 : 5;
                    writer.write(counts, 1000000);
                }
                writer.complete();
            }
            SpectrogramArchive archive = new SpectrogramArchive();
            CancellationToken token = new CancellationToken();
            archive.append(new SpectrogramArchive.Part(file, 8, token));
            SpectrogramEventSearch s = search(true, true, 100, 100);
            int[] percent = {0};
            s.scan(archive, token, (p, found) -> percent[0] = p);
            assertEquals(100, percent[0]);
            assertEquals(1, s.hits.size());
            assertEquals(130, s.hits.get(0).range.first);
            assertFalse(s.testedGrowth);
            // Missing files outside the selected interval must never be opened.
            SpectrogramArchive series = new SpectrogramArchive();
            series.append(new SpectrogramArchive.Part(new File(dir, "before"), "D", 128, 50));
            series.append(new SpectrogramArchive.Part(file, 8, token));
            series.append(new SpectrogramArchive.Part(new File(dir, "after"), "D", 128, 50));
            series.awaitVerified(token);
            SpectrogramEventSearch middle = search(true, false, 150, 100);
            percent[0] = 0;
            middle.scan(series, token, (p, found) -> percent[0] = p);
            assertEquals(100, percent[0]);
            assertEquals(1, middle.hits.size());
            assertEquals(180, middle.hits.get(0).range.first);
            try {
                search(true, false, 0, 200).scan(archive, token, (p, n) -> token.cancel());
                fail();
            } catch (InterruptedIOException expected) { assertTrue(token.isCancelled()); }
        } finally {
            file.delete();
            dir.delete();
        }
    }

    @Test public void noisyRecordingKeepsStrongestFiveHundredAndFlagsTruncation() throws Exception {
        SpectrogramEventSearch s = search(true, false, 0, 502 * 11);
        for (int block = 0; block < 502; ++block) {
            int peak = block == 500 ? 10000 : block == 501 ? 150 : 500;
            for (int i = 0; i < 11; ++i)
                s.accept(row(block * 12 + i, 1, new long[]{i == 10 ? peak : 1}));
            if (block == 499) {
                assertEquals(500, s.hits.size());
                assertFalse(s.truncated);
            }
        }
        assertTrue(s.truncated);
        assertEquals(500, s.hits.size());
        assertTrue(s.hits.stream().anyMatch(hit -> hit.range.first == 500 * 11 + 10));
        assertFalse(s.hits.stream().anyMatch(hit -> hit.range.first == 501 * 11 + 10));
    }

    @Test public void longObservationCannotBridgeTwoIndependentGrowthWindows() throws Exception {
        SpectrogramEventSearch s = search(false, true, 0, 12);
        for (int i = 0; i < 12; ++i) {
            long[] counts = new long[128];
            counts[41] = 100000L * (i + 1);
            s.accept(row(i, i == 5 ? 3601 : 3600, counts));
            if (i < 11) assertFalse(s.testedGrowth);
        }
        assertTrue(s.testedGrowth);
        for (SpectrogramEventSearch.Hit hit : s.hits) assertTrue(hit.range.first >= 6);
    }

    @Test public void incompleteOrFailedArchiveCannotReportSuccessfulSearch() throws Exception {
        SpectrogramArchive archive = new SpectrogramArchive();
        CancellationToken token = new CancellationToken();
        assertThrows(java.io.IOException.class, () -> search(true, false, 0, 1)
                .scan(archive, token, (p, n) -> fail()));
        archive.failure = new java.io.IOException("bad row");
        assertSame(archive.failure, assertThrows(java.io.IOException.class, () -> search(true, true, 0, 1)
                .scan(archive, token, (p, n) -> fail())));
    }

    @Test public void groupingRespectsTimeGapAndBreaksAndLeavesHitsInRankOrder() throws Exception {
        SpectrogramEventSearch search = search(true, false, 0, 360);
        for (int i = 0; i < 360; i++) {
            long counts = i == 30 || i == 151 || i == 310 ? 500 : i == 273 ? 1000 : 10;
            search.accept(row(i >= 290 ? i + 1 : i, 1, new long[]{counts}));
        }
        Collections.sort(search.hits, (a, b) -> Double.compare(b.score, a.score));
        SpectrogramEvents events = new SpectrogramEvents(search.hits);
        assertEquals(4, events.chronological.size());
        assertEquals(3, events.groups.size());
        assertEquals(1, events.series);
        assertEquals(273, search.hits.get(0).range.first);
        assertSame(search.hits.get(0), events.groups.get(0).strongest);
        assertEquals(30, events.filtered(1).get(0).range.first);
        assertEquals(310, events.filtered(1).get(3).range.first);
        assertTrue(events.filtered(2).isEmpty());
        for (SpectrogramEvents.Group g : events.groups) if (g.members.size() > 1) {
            assertEquals(30, g.range().first);
            assertEquals(151, g.range().last);
        }
        assertEquals(4, new SpectrogramEvents(search.hits, 119).groups.size());
        assertEquals(3, new SpectrogramEvents(search.hits, 120).groups.size());
        assertEquals(2, new SpectrogramEvents(search.hits, Integer.MAX_VALUE).groups.size());
        assertEquals(events.chronological, new SpectrogramEvents(search.hits, 0).chronological);
    }

    @Test public void shorterNestedBurstCannotShortenTheSeries() throws Exception {
        SpectrogramEventSearch s = search(true, false, 0, 65);
        for (int i = 0; i < 65; i++) {
            long extra = i == 20 ? 44 : i >= 28 && i <= 31 ? 51 : i >= 35 && i <= 39 ? 10 : 0;
            s.accept(row(i, 1, new long[]{1 + extra}));
        }
        SpectrogramEvents.Group group = new SpectrogramEvents(s.hits).groups.get(0);
        assertEquals(2, group.members.size());
        assertEquals(20, group.range().first);
        assertEquals(35, group.range().last);
        SpectrogramEventFrame.Interval next = new SpectrogramEventFrame.Interval(39, 39, 0, 0);
        assertTrue(group.accepts(new SpectrogramEventSearch.Hit(next, next, next, false, false,
                1, 5, 10, 0, 0, 1, group.strongest.segment, 39, 40, null), 3));
    }

    @Test public void burstGroupingUsesEndToStartAndOffSeparatesAdjacentRows() {
        java.util.List<SpectrogramEventSearch.Hit> hits = new java.util.ArrayList<>();
        long[] times = {1000, 2000, 13000, 24001};
        for (int i = 0; i < times.length; i++) {
            SpectrogramEventFrame.Interval span = new SpectrogramEventFrame.Interval(i, i, times[i], times[i] + 1000);
            hits.add(new SpectrogramEventSearch.Hit(span, span, span, false, false, i + 1,
                    5, 10, 0, 127, 128, 0, i, i + 1, null));
        }
        SpectrogramEvents separate = new SpectrogramEvents(hits, 0);
        assertEquals(4, separate.groups.size());
        assertEquals(0, separate.series);
        assertEquals(3, new SpectrogramEvents(hits, 9).groups.size());
        SpectrogramEvents limit = new SpectrogramEvents(hits, 10);
        assertEquals(2, limit.groups.size());
        assertEquals(3, limit.groups.get(1).members.size());
        assertEquals(1, new SpectrogramEvents(hits, 11).groups.size());
        assertEquals(hits, limit.filtered(1));
    }

    @Test public void timelinePreservesMeasuredRatesAndTimesAcrossRingWrap() throws Exception {
        for (int width : new int[]{6, 24, 48, 72}) {
            int hours = width + 5;
            SpectrogramEventSearch s = search(false, true, 0, hours * 6);
            for (int i = 0; i < hours * 6; i++) {
                long[] counts = new long[128];
                counts[31] = 600L * (100 + i + i * i);
                s.accept(new SpectrogramReader.Row(counts, null, 600000000L,
                        (1000L + (i + 1) * 600) * 10000000L, 1, i, Collections.emptyMap(), true));
            }
            SpectrogramEventSearch.Hit strongest = Collections.max(s.hits, (a,b) -> Double.compare(a.score,b.score));
            SpectrogramEventSearch.Trend trend = strongest.trend;
            assertEquals(width, trend.hours);
            assertEquals(width == 6 ? 36 : width, trend.size);
            assertEquals(strongest.range.start, trend.starts[0]);
            assertEquals(strongest.range.end, trend.ends[trend.size - 1]);
            double total = 0, live = 0;
            for (int i = 0; i < trend.size; i++) {
                if (i > 0) assertEquals(trend.ends[i-1], trend.starts[i]);
                assertEquals(trend.ends[i] - trend.starts[i], 1000 * trend.exposure[i], 1e-5);
                total += trend.rates[i] * trend.exposure[i];
                live += trend.exposure[i];
            }
            assertEquals(width * 3600., live, 1e-6);
            assertEquals(30, strongest.range.first);
            double expected = 0;
            for (long i = strongest.range.first; i <= strongest.range.last; i++)
                expected += (100 + i + i * i) * 600;
            assertEquals(expected, total, 1e-6);
        }
    }

    @Test public void changingFilterReindexesOrClearsTheCurrentEvent() throws Exception {
        SpectrogramEventSearch s = search(false, true, 0, 6);
        for (int i = 0; i < 6; i++) {
            long[] counts = new long[128];
            counts[31] = counts[70] = 1000 * (1 + i);
            s.accept(row(i, 3600, counts));
        }
        assertEquals(2, s.hits.size());
        SpectrogramEventSearch fast = search(true, false, 10, 30);
        for (int i = 0; i < 30; i++) fast.accept(row(i, 1, new long[]{i == 20 ? 500 : 10}));
        s.hits.addAll(fast.hits);
        SpectrogramEvents events = new SpectrogramEvents(s.hits);
        SpectrogramSearchDialog.State state = new SpectrogramSearchDialog.State();
        state.setRoute(events, 0, events.chronological.get(0));
        assertEquals(3, state.count());
        SpectrogramEventSearch.Hit a = state.current(), b = state.move(1);
        assertEquals(a.range.first, b.range.first);
        assertNotEquals(a.low, b.low);
        state.setRoute(events, 2, b);
        assertEquals(2, state.count());
        assertNull(state.move(1));
        assertSame(a, state.move(-1));
        state.setRoute(events, 1, a);
        assertNull(state.current());
        assertNull(state.move(1));
    }
    private static SpectrogramReader.Row timedRow(int sequence, long endMillis, long micros, long[] counts)
            throws Exception {
        return new SpectrogramReader.Row(counts, null, micros, endMillis * 10000L, 1, sequence,
                Collections.emptyMap(), true);
    }

    @Test public void twoNonOverlappingBurstsDuringWeakGrowthAreBothKept() throws Exception {
        SpectrogramEventSearch s = search(true, true, 0, 16);
        int growthHour = 0;
        for (int i = 0; i < 16; i++) {
            long[] counts = new long[128];
            if (i == 12 || i == 15) {
                counts[0] = 100000;
                s.accept(row(i, 65, counts));
            } else {
                if (growthHour < 6) {
                    counts[50] = growthHour == 5 ? 102 : 100;
                    counts[48] = 500 - 100 * growthHour;
                }
                growthHour++;
                s.accept(row(i, 3600, counts));
            }
        }
        assertTrue(s.testedBurst);
        assertTrue(s.testedGrowth);
        assertEquals(3, s.hits.size());
        SpectrogramEventSearch.Hit growth = null, firstBurst = null, secondBurst = null;
        for (SpectrogramEventSearch.Hit hit : s.hits) {
            if (hit.growth) growth = hit;
            else if (hit.range.first == 12) firstBurst = hit;
            else {
                assertEquals(15, hit.range.first);
                secondBurst = hit;
            }
        }
        assertNotNull(growth);
        assertNotNull(firstBurst);
        assertNotNull(secondBurst);
        assertTrue(growth.growth);
        assertTrue(growth.drift);
        assertEquals(0, growth.range.first);
        assertEquals(5, growth.range.last);
        assertEquals(49, growth.low);
        assertEquals(50, growth.high);
        assertEquals(128, growth.channels);
        assertEquals(200.0 / 7200, growth.fromRate, 1e-12);
        assertEquals(202.0 / 7200, growth.toRate, 1e-12);
        for (SpectrogramEventSearch.Hit burst : new SpectrogramEventSearch.Hit[]{firstBurst, secondBurst}) {
            assertFalse(burst.growth);
            assertFalse(burst.drift);
            assertEquals(1, burst.range.size());
            assertEquals(0, burst.low);
            assertEquals(7, burst.high);
            assertEquals(128, burst.channels);
            assertEquals(100000.0 / 65, burst.toRate, 1e-12);
        }
        assertEquals(0, firstBurst.fromRate, 0);
        assertEquals(100000.0 / 43265, secondBurst.fromRate, 1e-12);
    }

    @Test public void extremeExposureCannotCreateAPeakFromRoundedSignalOrBackgroundTime() throws Exception {
        SpectrogramEventSearch s = search(true, false, 0, 24);
        for (int i = 0; i < 13; i++) {
            // A legal unsigned duration can exceed the precision of the running
            // seconds sum. Subsequent microseconds can round away in either window.
            long micros = i == 0 ? 1_000_000L : i == 1 ? -1L : 1L;
            long[] counts = new long[128];
            counts[5] = i == 1 ? 1_000_000L : 0;
            s.accept(timedRow(i, 100000L + i, micros, counts));
        }
        assertTrue(s.hits.isEmpty());
        for (int i = 13; i < 24; i++) {
            long[] counts = new long[128];
            if (i == 23) counts[5] = 500;
            s.accept(timedRow(i, 200000L + (i - 13) * 1000L, 1_000_000L, counts));
        }
        assertEquals(1, s.hits.size());
        SpectrogramEventSearch.Hit hit = s.hits.get(0);
        assertEquals(23, hit.range.first);
        assertEquals(23, hit.range.last);
        assertEquals(500, hit.toRate, 0);
        assertEquals(0, hit.fromRate, 0);
        assertTrue(hit.score > 0 && hit.score < Double.POSITIVE_INFINITY);
    }

    @Test public void positiveClockGapSeparatesGrowthWindowsEvenWithContinuousSequence() throws Exception {
        SpectrogramEventSearch s = search(false, true, 0, 12);
        for (int i = 0; i < 12; i++) {
            long[] counts = new long[128];
            counts[50] = (i + 1) * 1000L;
            long end = 100000L + (i + 1) * 3600000L + (i >= 6 ? 1000 : 0);
            s.accept(timedRow(i, end, 3_600_000_000L, counts));
        }
        assertEquals(2, s.hits.size());
        for (int i = 0; i < 2; i++) {
            SpectrogramEventSearch.Hit hit = s.hits.get(i);
            assertTrue(hit.growth);
            assertEquals(i * 6, hit.range.first);
            assertEquals(i * 6 + 5, hit.range.last);
            assertEquals(6, hit.trend.size);
            for (int k = 0; k < 6; k++)
                assertEquals((i * 6 + k + 1) * 1000.0 / 3600, hit.trend.rates[k], 1e-12);
        }
    }

    @Test public void backwardOrRepeatedTimestampResetsGrowthWithoutLosingCompletedHits() throws Exception {
        for (String mode : new String[]{"backward", "equal", "completed"}) {
            SpectrogramEventSearch s = search(false, true, 0, 12);
            long previous = 0;
            int split = mode.equals("completed") ? 6 : 3;
            for (int i = 0; i < split * 2; i++) {
                long end = i == 0 ? 10_000_000L
                        : i == split ? previous - (mode.equals("equal") ? 0 : 1_000_000L)
                        : previous + 3_600_000L;
                long[] counts = new long[128];
                counts[50] = (long) (i % split + 1) * 1000;
                previous = end;
                s.accept(timedRow(i, end, 3_600_000_000L, counts));
                if (i == split && split == 3) {
                    assertFalse(s.testedGrowth);
                    assertTrue(s.hits.isEmpty());
                }
                if (i == split && split == 6) {
                    assertEquals(1, s.hits.size());
                    assertEquals(0, s.hits.get(0).range.first);
                    assertEquals(5, s.hits.get(0).range.last);
                }
            }
            if (split == 3) {
                assertFalse(mode, s.testedGrowth);
                assertTrue(mode, s.hits.isEmpty());
            } else {
                assertTrue(s.testedGrowth);
                assertEquals(2, s.hits.size());
                for (int j = 0; j < 2; j++) {
                    SpectrogramEventSearch.Hit hit = s.hits.get(j);
                    assertTrue(hit.growth);
                    assertFalse(hit.drift);
                    assertEquals(j * 6, hit.range.first);
                    assertEquals(j * 6 + 5, hit.range.last);
                    assertEquals(49, hit.low);
                    assertEquals(50, hit.high);
                    assertEquals(128, hit.channels);
                    assertEquals(3000.0 / 7200, hit.fromRate, 1e-12);
                    assertEquals(11000.0 / 7200, hit.toRate, 1e-12);
                }
            }
        }
    }

    private static SpectrogramEventSearch.Hit syntheticHit(long first, long last, boolean growth,
            double score, int low, int high, int channels) {
        SpectrogramEventFrame.Interval range = new SpectrogramEventFrame.Interval(first, last, 0, 0);
        return new SpectrogramEventSearch.Hit(range, range, range, growth, false, score,
                1, 2, low, high, channels, 0, 0, 0, null);
    }

    private static void feedBurstWithBackground(SpectrogramEventSearch s) throws Exception {
        for (int i = 0; i <= 10; i++) {
            long[] counts = new long[128];
            counts[0] = i == 10 ? 500 : 0;
            counts[100] = 1000;
            s.accept(row(i, 2, counts));
        }
    }

    private static void feedSingleGrowingPeak(SpectrogramEventSearch s) throws Exception {
        for (int i = 0; i < 6; i++) {
            long[] counts = new long[128];
            counts[50] = (i + 1) * 1000L;
            s.accept(row(i, 3600, counts));
        }
        assertTrue(s.testedGrowth);
    }

    @Test public void growthAndBurstAtTheSameTimeAndBandAreNotDeduplicated() throws Exception {
        SpectrogramEventSearch s = search(true, false, 0, 11);
        SpectrogramEventSearch.Hit growth = syntheticHit(10, 10, true, 1, 0, 127, 128);
        s.hits.add(growth);
        feedBurstWithBackground(s);
        assertEquals(2, s.hits.size());
        assertSame(growth, s.hits.get(0));
        assertTrue(growth.growth);
        SpectrogramEventSearch.Hit burst = s.hits.get(1);
        assertNotSame(growth, burst);
        assertFalse(burst.growth);
        assertEquals(10, burst.range.first);
        assertEquals(10, burst.range.last);
        assertEquals(0, burst.low);
        assertEquals(7, burst.high);
        assertEquals(250, burst.toRate, 0);
    }

    @Test public void burstDeduplicationUsesInclusiveTimeBoundsAndKeepsStrongerHit() throws Exception {
        long[][] overlapping = {{10, 10}, {10, 15}, {5, 10}};
        for (long[] range : overlapping) {
            SpectrogramEventSearch s = search(true, false, 0, 11);
            SpectrogramEventSearch.Hit old = syntheticHit(range[0], range[1], false, 1,
                    0, 127, 128);
            s.hits.add(old);
            feedBurstWithBackground(s);
            assertEquals(java.util.Arrays.toString(range), 1, s.hits.size());
            SpectrogramEventSearch.Hit actual = s.hits.get(0);
            assertNotSame(old, actual);
            assertFalse(actual.growth);
            assertEquals(10, actual.range.first);
            assertEquals(10, actual.range.last);
            assertEquals(0, actual.low);
            assertEquals(7, actual.high);
            assertEquals(250, actual.toRate, 0);
        }
        long[][] adjacent = {{11, 12}, {5, 9}};
        for (long[] range : adjacent) {
            SpectrogramEventSearch s = search(true, false, 0, 11);
            SpectrogramEventSearch.Hit old = syntheticHit(range[0], range[1], false, 1000000,
                    0, 127, 128);
            s.hits.add(old);
            feedBurstWithBackground(s);
            assertEquals(java.util.Arrays.toString(range), 2, s.hits.size());
            assertSame(old, s.hits.get(0));
            SpectrogramEventSearch.Hit actual = s.hits.get(1);
            assertNotSame(old, actual);
            assertEquals(10, actual.range.first);
            assertEquals(10, actual.range.last);
            assertFalse(actual.growth);
        }
        SpectrogramEventSearch s = search(true, false, 0, 11);
        SpectrogramEventSearch.Hit stronger = syntheticHit(10, 10, false, 1000000,
                0, 127, 128);
        s.hits.add(stronger);
        feedBurstWithBackground(s);
        assertEquals(1, s.hits.size());
        assertSame(stronger, s.hits.get(0));
        assertEquals(1000000, stronger.score, 0);
    }

    @Test public void growthDeduplicationUsesInclusiveBandBoundsAndKeepsAdjacentPeak() throws Exception {
        int[][] adjacent = {{51, 60}, {30, 48}};
        for (int[] band : adjacent) {
            SpectrogramEventSearch s = search(false, true, 0, 6);
            SpectrogramEventSearch.Hit old = syntheticHit(0, 5, true, 1000000,
                    band[0], band[1], 128);
            s.hits.add(old);
            feedSingleGrowingPeak(s);
            assertEquals(java.util.Arrays.toString(band), 2, s.hits.size());
            assertSame(old, s.hits.get(0));
            SpectrogramEventSearch.Hit actual = s.hits.get(1);
            assertNotSame(old, actual);
            assertTrue(actual.growth);
            assertEquals(0, actual.range.first);
            assertEquals(5, actual.range.last);
            assertEquals(49, actual.low);
            assertEquals(50, actual.high);
            assertEquals(128, actual.channels);
            assertTrue(actual.toRate > actual.fromRate);
        }
        int[][] touching = {{30, 49}, {50, 60}};
        for (int[] band : touching) {
            SpectrogramEventSearch s = search(false, true, 0, 6);
            SpectrogramEventSearch.Hit old = syntheticHit(0, 5, true, 1,
                    band[0], band[1], 128);
            s.hits.add(old);
            feedSingleGrowingPeak(s);
            assertEquals(java.util.Arrays.toString(band), 1, s.hits.size());
            SpectrogramEventSearch.Hit actual = s.hits.get(0);
            assertNotSame(old, actual);
            assertTrue(actual.growth);
            assertEquals(0, actual.range.first);
            assertEquals(5, actual.range.last);
            assertEquals(49, actual.low);
            assertEquals(50, actual.high);
            assertEquals(128, actual.channels);
            assertTrue(actual.toRate > actual.fromRate);
        }
    }
}