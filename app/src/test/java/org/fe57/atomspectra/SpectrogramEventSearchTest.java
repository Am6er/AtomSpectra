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

    @Test public void hourlyWindowsCarryOvershootAndKeepWholeSourceRows() throws Exception {
        SpectrogramEventSearch s = search(false, true, 90, 393);
        for (int i = 0; i < 393; i++) {
            long[] counts = new long[128];
            counts[40] = 100 + i;
            counts[2] = 1000 - counts[40];
            s.accept(row(i, 55, counts));
        }
        assertFalse(s.testedBurst);
        assertTrue(s.testedGrowth);
        assertEquals(1, s.hits.size());
        SpectrogramEventSearch.Hit h = s.hits.get(0);
        assertTrue(h.growth);
        assertFalse(h.drift);
        assertEquals(90, h.range.first);
        assertEquals(482, h.range.last);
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
            try {
                search(true, false, 0, 200).scan(archive, token, (p, n) -> token.cancel());
                fail();
            } catch (InterruptedIOException expected) { assertTrue(token.isCancelled()); }
        } finally {
            file.delete();
            dir.delete();
        }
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
}
