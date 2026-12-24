package org.fe57.atomspectra;

import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class SpectrogramSliceTest {
    @Test public void reverseAndCrossAnchorIncludesBothBins() {
        SpectrogramSlice slice = new SpectrogramSlice(217, 433, true, false);
        slice.move(0, 216);
        assertEquals(0, slice.first);
        assertEquals(433, slice.last);
        slice.move(434, 440);
        assertEquals(217, slice.first);
        assertEquals(440, slice.last);
        slice.move(217, 433);
        assertEquals(217, slice.first);
        assertEquals(433, slice.last);
    }

    @Test public void movingOneGripKeepsOtherExactEvenInSameBin() {
        SpectrogramSlice top = new SpectrogramSlice(134048, 134137, false, true);
        top.move(133800, 134199);
        assertEquals(133800, top.first);
        assertEquals(134137, top.last);
        top.move(134200, 134599);
        assertEquals(top.last, top.first);
        SpectrogramSlice bottom = new SpectrogramSlice(134048, 134137, false, false);
        bottom.move(133800, 134199);
        assertEquals(134048, bottom.first);
        assertEquals(134199, bottom.last);
        bottom.move(133400, 133799);
        assertEquals(bottom.first, bottom.last);
    }
}
