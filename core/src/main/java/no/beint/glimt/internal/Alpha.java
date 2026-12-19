package no.beint.glimt.internal;

import java.lang.foreign.MemorySegment;
import no.beint.glimt.spi.PixelImage;
import static java.lang.foreign.ValueLayout.JAVA_INT_UNALIGNED;
import static java.lang.foreign.ValueLayout.JAVA_LONG_UNALIGNED;

/** @hidden */
public final class Alpha {
    private Alpha() {}

    /**
     * Drops an alpha channel that turns out to be fully opaque and flattens the
     * colour of fully transparent pixels. The native resizer already does this
     * for its output, but an image that fits the requested bounds, or a
     * converter without bounds, never reaches it. A redundant alpha plane still
     * gets encoded, and invisible colour under transparent pixels costs real
     * bits in the colour planes.
     */
    public static PixelImage normalize(PixelImage source) {
        if (!source.hasAlpha()) return source;
        MemorySegment pixels = source.pixels();
        int width = source.width(), height = source.height();
        long stride = source.stride();
        boolean transparency = source.depth() > 8
            ? normalizeWide(pixels, width, height, stride, (1 << source.depth()) - 1)
            : normalize8(pixels, width, height, stride);
        if (!transparency) {
            return new PixelImage(width, height, source.depth(), source.frames(),
                source.orientation(), source.primaries(), source.transfer(), false, stride,
                pixels, source.icc());
        }
        return source;
    }

    private static boolean normalize8(MemorySegment pixels, int width, int height, long stride) {
        boolean transparency = false;
        long rowBytes = width * 4L;
        for (int y = 0; y < height; y++) {
            long offset = y * stride;
            long end = offset + rowBytes;
            for (; offset < end; offset += 4) {
                int pixel = pixels.get(JAVA_INT_UNALIGNED, offset);
                int alpha = pixel >>> 24;
                if (alpha != 255) {
                    transparency = true;
                    // Zeroing the whole pixel also leaves the already zero alpha untouched.
                    if (alpha == 0 && pixel != 0) pixels.set(JAVA_INT_UNALIGNED, offset, 0);
                }
            }
        }
        return transparency;
    }

    private static boolean normalizeWide(MemorySegment pixels, int width, int height, long stride, int opaque) {
        boolean transparency = false;
        long rowBytes = width * 8L;
        for (int y = 0; y < height; y++) {
            long offset = y * stride;
            long end = offset + rowBytes;
            for (; offset < end; offset += 8) {
                long pixel = pixels.get(JAVA_LONG_UNALIGNED, offset);
                int alpha = (int) (pixel >>> 48);
                if (alpha != opaque) {
                    transparency = true;
                    // Zeroing the whole pixel also leaves the already zero alpha untouched.
                    if (alpha == 0 && pixel != 0L) pixels.set(JAVA_LONG_UNALIGNED, offset, 0L);
                }
            }
        }
        return transparency;
    }
}
