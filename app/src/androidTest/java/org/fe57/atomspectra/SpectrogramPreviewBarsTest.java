package org.fe57.atomspectra;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class SpectrogramPreviewBarsTest {
    @Test public void wideBarsTouchAndKeepRealZerosEmpty() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            AtomSpectraSpectrogramPreviewView view = new AtomSpectraSpectrogramPreviewView(
                    InstrumentationRegistry.getInstrumentation().getTargetContext());
            view.layout(0, 0, 640, 200);
            int color = 0xffffcc66;
            view.setCurveColors(0xff70baff, color);
            view.setStyle(false, true);
            double[] signal = {1, 1, 1, 1, 0, 1, 1, 1};
            view.setSpectra(null, signal, null, null);
            Bitmap bitmap = Bitmap.createBitmap(640, 200, Bitmap.Config.ARGB_8888);
            try {
                view.draw(new Canvas(bitmap));
                int first = -1, last = -1, gap = 0;
                for (int x = 0; x < 640; x++) {
                    if (bitmap.getPixel(x, 80) == color) {
                        if (first < 0) first = x;
                        last = x;
                    }
                }
                assertTrue("Bars should occupy most of the plot", last - first > 450);
                for (int x = first; x <= last; x++) if (bitmap.getPixel(x, 80) != color) gap++;
                // Only the deliberately zero channel leaves a gap.
                assertTrue("Expected one channel of empty space, got " + gap, gap > 30 && gap < 120);
                signal[4] = 1;
                view.setSpectra(null, signal.clone(), null, null);
                bitmap.eraseColor(0);
                view.draw(new Canvas(bitmap));
                for (int x = first; x <= last; x++)
                    assertEquals("Artificial gap at " + x, color, bitmap.getPixel(x, 80));
            } finally {
                bitmap.recycle();
            }
        });
    }

    @Test public void bandHighlightUsesOriginalChannelNumbers() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            AtomSpectraSpectrogramPreviewView view = new AtomSpectraSpectrogramPreviewView(
                    InstrumentationRegistry.getInstrumentation().getTargetContext());
            view.layout(0, 0, 640, 200);
            view.setSpectra(null, new double[]{1, 1, 1, 1}, null, new int[]{0, 10, 20, 30});
            class Bands extends Canvas {
                float left, right;
                int calls;
                @Override public boolean clipRect(float l, float t, float r, float b) {
                    left = l;
                    right = r;
                    calls++;
                    return super.clipRect(l, t, r, b);
                }
            }
            view.highlightBand(10, 20);
            Bands bands = new Bands();
            view.draw(bands);
            assertEquals(1, bands.calls);
            assertTrue(bands.left > 32 && bands.right < 640 && bands.right > bands.left);
            view.highlightBand(11, 19);
            bands.calls = 0;
            view.draw(bands);
            assertEquals(0, bands.calls);
        });
    }
}
