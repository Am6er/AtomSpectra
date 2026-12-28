package org.fe57.atomspectra;

import org.junit.Test;
import static org.junit.Assert.*;

public class SpectrogramPickerTest {
    @Test public void firstMatchingVerifiedTextBypassesBatchDelay() {
        SpectrogramPicker.FirstText first = new SpectrogramPicker.FirstText();
        SpectrogramMetadata single = new SpectrogramMetadata(3, "Target", 0);
        SpectrogramMetadata series = new SpectrogramMetadata(3, "Long run", 0, true);
        assertFalse(first.deliverNow("target", "target.txt", single));
        assertFalse(first.deliverNow("target", "other.txt", series));
        assertTrue(first.deliverNow("target", "Target.txt", series));
        assertFalse(first.deliverNow("target", "Target2.txt", series));
        assertTrue(first.deliverNow(" RUN ", "other.txt", series));
        assertTrue(first.deliverNow("", "other.txt", series));
        assertFalse(first.deliverNow("", "next.txt", series));
    }

    @Test public void filtersExtensionsIgnoringCase() {
        assertTrue(SpectrogramPicker.matches("record.AsWf"));
        assertTrue(SpectrogramPicker.matches("record.TXT"));
        assertFalse(SpectrogramPicker.matches("record.txt.bak"));
        assertFalse(SpectrogramPicker.matches("unfinished.aswf.recovering"));
        assertFalse(SpectrogramPicker.matches(null));
    }
}
