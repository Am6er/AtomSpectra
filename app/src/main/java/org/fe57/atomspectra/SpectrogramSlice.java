package org.fe57.atomspectra;

/** Uncommitted finger gesture. All coordinates are inclusive original file rows. */
final class SpectrogramSlice {
    final long anchorFirst, anchorLast;
    final boolean creating, movingStart;
    long first, last;

    SpectrogramSlice(long first, long last, boolean creating, boolean movingStart) {
        this.anchorFirst = this.first = first;
        this.anchorLast = this.last = last;
        this.creating = creating;
        this.movingStart = movingStart;
    }

    void move(long binFirst, long binLast) {
        if (creating) {
            first = Math.min(anchorFirst, binFirst);
            last = Math.max(anchorLast, binLast);
        } else if (movingStart) {
            first = Math.min(anchorLast, binFirst);
        } else {
            last = Math.max(anchorFirst, binLast);
        }
    }
}
