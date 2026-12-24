package org.fe57.atomspectra;

import org.junit.Test;
import static org.junit.Assert.*;

public class SpectrogramPickerTest {
    @Test public void filtersExtensionsIgnoringCase() {
        assertTrue(SpectrogramPicker.matches("record.AsWf"));
        assertTrue(SpectrogramPicker.matches("record.TXT"));
        assertFalse(SpectrogramPicker.matches("record.txt.bak"));
        assertFalse(SpectrogramPicker.matches("unfinished.aswf.recovering"));
        assertFalse(SpectrogramPicker.matches(null));
    }
}
