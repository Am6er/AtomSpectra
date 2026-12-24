package org.fe57.atomspectra;

import android.graphics.Bitmap;
import android.graphics.Color;

import java.io.IOException;
import java.util.List;

/** Display-only projection of an immutable page. Gaps are inserted by the view at layout time. */
final class SpectrogramRaster {
    static final class Style {
        final int[] lut;
        final double min, invRange;
        final int fitWidth;
        final SpectrogramProjection projection;

        Style(int[] lut, double min, double invRange, int fitWidth) {
            this(lut, min, invRange, fitWidth, SpectrogramUIViewState.instance.projection);
        }

        private Style(int[] lut, double min, double invRange, int fitWidth, SpectrogramProjection projection) {
            this.projection = projection;
            this.lut = lut;
            this.min = min;
            this.invRange = invRange;
            this.fitWidth = fitWidth;
        }

        boolean matches(int[] colors, double low, double inverse) {
            return min == low && invRange == inverse && java.util.Arrays.equals(lut, colors);
        }

        // A prediction only. The view verifies the scale against its actual
        // viewport before drawing, including any intervening layout changes.
        Style fitted(SpectrogramFrame frame, int first, int end) {
            return fitted(frame, first, end, 0, Integer.MAX_VALUE);
        }

        Style fitted(SpectrogramFrame frame, int first, int end, int offset, int columns) {
            if (frame.traces.size() != 1 || frame.projection != projection) return this;
            List<SpectrogramFrame.Rate> rows = frame.traces.get(0);
            float high = 0;
            for (int i = Math.max(0, first); i < Math.min(end, rows.size()); i++) {
                float[] values = frame.segments.get(0).get(i);
                if (columns >= values.length) high = Math.max(high, rows.get(i).maximum);
                else {
                    int left = Math.min(offset, values.length - columns);
                    high = Math.max(high, SpectrogramFrame.maximum(values, left, left + columns));
                }
            }
            if (high <= 0) return this;
            double low = projection.difference() ? -high : 0;
            return new Style(lut, low, 1.0 / (high - low), fitWidth, projection);
        }

        int color(float v) {
            if (Float.isNaN(v) || Float.isInfinite(v)) return projection.difference() ? 0xff404040 : Color.BLACK;
            int last = lut.length-1;
            return lut[(int)Math.min(last, Math.round(Math.max(0, v-min)*invRange*last))];
        }

        SpectrogramRaster prepare(SpectrogramFrame frame, CancellationToken token) throws IOException {
            if (lut == null || invRange <= 0) return null;
            if (frame.raster != null && frame.raster.style.fitWidth == fitWidth
                    && frame.raster.style.matches(lut, min, invRange)) return frame.raster;
            int count = 0, width = 0;
            int[] starts = new int[frame.segments.size()];
            for (int i = 0; i < starts.length; i++) {
                List<float[]> rows = frame.segments.get(i);
                starts[i] = count;
                count += rows.size();
                if (!rows.isEmpty()) width = rows.get(0).length;
            }
            if (fitWidth > 0) width = Math.min(width, fitWidth);
            int profile = SpectrogramMemory.profile();
            int budget = profile == 2 ? 512 : profile == 1 ? 1024 : 8192;
            // Keep the existing tiled renderer for pages exceeding the texture or heap budget.
            if (count < 1 || width < 1 || count > 2048 || width > 2048 || width*count > budget*256)
                return null;
            token.check();
            Bitmap image = Bitmap.createBitmap(width, count, Bitmap.Config.ARGB_8888);
            // Every cell is written below. Opaque textures need no destination blend.
            boolean opaque = true;
            for (int color : lut) if (Color.alpha(color) != 255) { opaque = false; break; }
            if (opaque) image.setHasAlpha(false);
            int[] strip = new int[width * Math.min(count, 32)];
            int y = 0, pos = 0;
            for (List<float[]> rows : frame.segments) for (float[] row : rows) {
                token.check();
                for (int x = 0; x < width; x++) {
                    float v = width == row.length ? row[x] : AtomSpectraSpectrogramView.pixelPeak(row, x, width, frame.projection.difference());
                    strip[pos++] = color(v);
                }
                if (pos == strip.length || y + pos/width == count) {
                    image.setPixels(strip, 0, width, 0, y, width, pos/width);
                    y += pos/width;
                    pos = 0;
                }
            }
            image.prepareToDraw();
            return new SpectrogramRaster(this, image, starts);
        }
    }

    final Style style;
    final Bitmap image;
    final int[] starts;

    private SpectrogramRaster(Style style, Bitmap image, int[] starts) {
        this.style = style;
        this.image = image;
        this.starts = starts;
    }
}
