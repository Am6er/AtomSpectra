package org.fe57.atomspectra;

import org.fe57.atomspectra.SpectrogramEventSearch.Hit;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Group only for presentation. Each original hit remains individually addressable. */
final class SpectrogramEvents {
    static final int DEFAULT_GAP_SECONDS = 120;
    final int gapSeconds;

    static final class Group {
        final List<Hit> members = new ArrayList<>();
        Hit strongest;
        private Hit furthest;
        boolean expanded;

        void add(Hit h) {
            members.add(h);
            if (furthest == null || h.range.last > furthest.range.last) furthest = h;
            if (strongest == null || h.score > strongest.score) strongest = h;
        }

        boolean accepts(Hit next, int gapSeconds) {
            Hit last = furthest;
            if (gapSeconds == 0 || last.segment != next.segment || next.growth || last.growth) return false;
            if (last.range.end > 0 && next.range.start > 0)
                return next.range.start - last.range.end <= gapSeconds * 1000L;
            return next.startSeconds - last.endSeconds <= gapSeconds;
        }

        SpectrogramEventFrame.Interval range() {
            Hit first = members.get(0), last = furthest;
            return new SpectrogramEventFrame.Interval(first.range.first, last.range.last,
                    first.range.start, last.range.end);
        }
    }

    final List<Group> groups = new ArrayList<>();
    final List<Hit> chronological;
    int series;

    SpectrogramEvents(List<Hit> hits) {
        this(hits, DEFAULT_GAP_SECONDS);
    }

    SpectrogramEvents(List<Hit> hits, int gapSeconds) {
        if (gapSeconds < 0) throw new IllegalArgumentException("Negative burst interval");
        this.gapSeconds = gapSeconds;
        chronological = new ArrayList<>(hits);
        Collections.sort(chronological, (a, b) -> Long.compare(a.range.first, b.range.first));
        Group bursts = null;
        for (Hit h : chronological) {
            if (h.growth) {
                Group single = new Group();
                single.add(h);
                groups.add(single);
            } else {
                if (bursts == null || !bursts.accepts(h, gapSeconds)) {
                    bursts = new Group();
                    groups.add(bursts);
                }
                bursts.add(h);
                if (bursts.members.size() == 2) series++;
            }
        }
        Collections.sort(groups, (a, b) -> Double.compare(b.strongest.score, a.strongest.score));
    }

    List<Hit> filtered(int filter) {
        if (filter == 0) return chronological;
        List<Hit> selected = new ArrayList<>();
        for (Hit h : chronological) if (filter == (h.growth ? 2 : 1)) selected.add(h);
        return selected;
    }
}
