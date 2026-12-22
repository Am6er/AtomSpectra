package org.fe57.atomspectra;

import org.junit.Test;
import static org.junit.Assert.*;

public class SpectrogramPickerTest {
    @Test public void filtersExtensionsIgnoringCase() {
        assertTrue(SpectrogramPicker.matches("record.AsWf", false));
        assertTrue(SpectrogramPicker.matches("record.TXT", true));
        assertFalse(SpectrogramPicker.matches("record.txt", false));
        assertFalse(SpectrogramPicker.matches("record.aswf", true));
        assertFalse(SpectrogramPicker.matches("record.txt.bak", true));
        assertFalse(SpectrogramPicker.matches(null, true));
    }
}
