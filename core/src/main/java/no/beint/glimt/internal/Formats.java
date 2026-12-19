package no.beint.glimt.internal;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteOrder;
import java.util.Arrays;
import no.beint.glimt.ImageFormat;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_INT_UNALIGNED;

/** @hidden */
public final class Formats {
    private static final ValueLayout.OfInt INT_BE = JAVA_INT_UNALIGNED.withOrder(ByteOrder.BIG_ENDIAN);
    private static final byte[] JPEG_MAGIC = {(byte) 0xff, (byte) 0xd8, (byte) 0xff};
    private static final byte[] PNG_MAGIC = {(byte) 137, 80, 78, 71, 13, 10, 26, 10};
    private static final byte[] TIFF_LE_MAGIC = {73, 73, 42, 0};
    private static final byte[] TIFF_BE_MAGIC = {77, 77, 0, 42};
    private static final byte[] BIGTIFF_LE_MAGIC = {73, 73, 43, 0};
    private static final byte[] BIGTIFF_BE_MAGIC = {77, 77, 0, 43};
    private static final byte[] JXL_CODESTREAM_MAGIC = {(byte) 0xff, 0x0a};
    private static final byte[] JXL_CONTAINER_MAGIC = {0, 0, 0, 12, 74, 88, 76, 32, 13, 10, (byte) 135, 10};
    private static final byte[] JP2_CONTAINER_MAGIC = {0, 0, 0, 12, 106, 80, 32, 32, 13, 10, (byte) 135, 10};
    private static final byte[] JP2_CODESTREAM_MAGIC = {(byte) 0xff, 0x4f, (byte) 0xff, 0x51};
    private static final byte[] ICO_MAGIC = {0, 0, 1, 0};
    private static final byte[] EXR_MAGIC = {0x76, 0x2f, 0x31, 1};

    private Formats() {}
    public static ImageFormat detect(byte[] data) {
        return detect(data, null, data.length);
    }
    public static ImageFormat detect(MemorySegment data) {
        return detect(null, data, data.byteSize());
    }
    private static ImageFormat detect(byte[] array, MemorySegment segment, long length) {
        if (matches(array, segment, length, JPEG_MAGIC)) return ImageFormat.JPEG;
        if (matches(array, segment, length, PNG_MAGIC)) return ImageFormat.PNG;
        if (text(array, segment, length, 0, "RIFF") && text(array, segment, length, 8, "WEBP")) return ImageFormat.WEBP;
        if (text(array, segment, length, 0, "GIF87a") || text(array, segment, length, 0, "GIF89a")) return ImageFormat.GIF;
        if (text(array, segment, length, 0, "BM")) return ImageFormat.BMP;
        if (matches(array, segment, length, TIFF_LE_MAGIC) || matches(array, segment, length, TIFF_BE_MAGIC) ||
            matches(array, segment, length, BIGTIFF_LE_MAGIC) || matches(array, segment, length, BIGTIFF_BE_MAGIC)) return ImageFormat.TIFF;
        if (matches(array, segment, length, JXL_CODESTREAM_MAGIC) || matches(array, segment, length, JXL_CONTAINER_MAGIC)) return ImageFormat.JPEG_XL;
        if (matches(array, segment, length, JP2_CONTAINER_MAGIC) || matches(array, segment, length, JP2_CODESTREAM_MAGIC)) return ImageFormat.JPEG_2000;
        if (matches(array, segment, length, ICO_MAGIC)) return ImageFormat.ICO;
        if (text(array, segment, length, 0, "8BPS")) return ImageFormat.PSD;
        if (length > 2 && byteAt(array, segment, 0) == 'P') {
            int second = byteAt(array, segment, 1);
            if (second >= '1' && second <= '7' && Character.isWhitespace((byte) byteAt(array, segment, 2))) return ImageFormat.PNM;
        }
        if (text(array, segment, length, 0, "#?RADIANCE") || text(array, segment, length, 0, "#?RGBE")) return ImageFormat.HDR;
        if (matches(array, segment, length, EXR_MAGIC)) return ImageFormat.EXR;
        if (text(array, segment, length, length - 18, "TRUEVISION-XFILE.\0")) return ImageFormat.TGA;
        long cursor = 0;
        while (cursor + 16 <= length && cursor < 1_048_576) {
            long size = unsignedInt(array, segment, cursor);
            if (size < 8 || size > length - cursor) break;
            if (text(array, segment, length, cursor + 4, "ftyp")) {
                boolean heic = false;
                for (long offset = cursor + 8; offset + 4 <= cursor + size; offset += 4) {
                    if (offset == cursor + 12) continue;
                    if (text(array, segment, length, offset, "avif") || text(array, segment, length, offset, "avis")) return ImageFormat.AVIF;
                    if (text(array, segment, length, offset, "heic") || text(array, segment, length, offset, "heix") ||
                        text(array, segment, length, offset, "hevc") || text(array, segment, length, offset, "hevx") ||
                        text(array, segment, length, offset, "mif1") || text(array, segment, length, offset, "msf1")) heic = true;
                }
                return heic ? ImageFormat.HEIC : ImageFormat.UNKNOWN;
            }
            cursor += size;
        }
        if (isWbmp(array, segment, length)) return ImageFormat.WBMP;
        // TGA v1 has no magic. Only consider a consistent raster header, after
        // all signature-bearing formats; the decoder validates the full file.
        if (length >= 18) {
            int colorMapType = byteAt(array, segment, 1);
            if (colorMapType == 0 || colorMapType == 1) {
                int kind = byteAt(array, segment, 2), depth = byteAt(array, segment, 16);
                int width = byteAt(array, segment, 12) | byteAt(array, segment, 13) << 8;
                int height = byteAt(array, segment, 14) | byteAt(array, segment, 15) << 8;
                if (width > 0 && height > 0 && (byteAt(array, segment, 17) & 0xc0) == 0 &&
                    ((kind == 2 || kind == 10) && colorMapType == 0 && (depth == 16 || depth == 24 || depth == 32) ||
                     (kind == 3 || kind == 11) && colorMapType == 0 && (depth == 8 || depth == 16) ||
                     (kind == 1 || kind == 9) && colorMapType == 1 && (depth == 8 || depth == 16))) return ImageFormat.TGA;
            }
        }
        return ImageFormat.UNKNOWN;
    }
    private static boolean isWbmp(byte[] array, MemorySegment segment, long length) {
        // Exact packed length is stronger evidence than TGA v1's header
        // heuristic, which can otherwise match arbitrary bitmap pixel bytes.
        if (length >= 4 && byteAt(array, segment, 0) == 0 && byteAt(array, segment, 1) == 0) {
            long pos = 2, width = 0, height = 0;
            for (int dimension = 0; dimension < 2; dimension++) {
                long value = 0; int count = 0, octet;
                do {
                    if (pos == length || ++count > 5) return false;
                    octet = byteAt(array, segment, pos++); value = (value << 7) | (octet & 127);
                } while ((octet & 128) != 0);
                if (dimension == 0) width = value; else height = value;
            }
            if (width > 0 && width <= 65536 && height > 0 && height <= 65536 &&
                ((width + 7) / 8) * height == length - pos) return true;
        }
        return false;
    }
    static int byteAt(byte[] array, MemorySegment segment, long offset) {
        return (array != null ? array[(int) offset] : segment.get(JAVA_BYTE, offset)) & 255;
    }
    static boolean text(byte[] array, MemorySegment segment, long dataLength, long offset, String value) {
        int length = value.length();
        if (offset < 0 || offset > dataLength - length) return false;
        if (array != null) {
            int base = (int) offset;
            for (int i = 0; i < length; i++) if ((array[base + i] & 255) != value.charAt(i)) return false;
        } else {
            for (int i = 0; i < length; i++) if ((segment.get(JAVA_BYTE, offset + i) & 255) != value.charAt(i)) return false;
        }
        return true;
    }
    private static boolean matches(byte[] array, MemorySegment segment, long length, byte[] magic) {
        if (length < magic.length) return false;
        if (array != null) return Arrays.equals(array, 0, magic.length, magic, 0, magic.length);
        for (int i = 0; i < magic.length; i++) if (segment.get(JAVA_BYTE, i) != magic[i]) return false;
        return true;
    }
    static long unsignedInt(byte[] array, MemorySegment segment, long offset) {
        if (array != null) {
            int base = (int) offset;
            return ((long) (array[base] & 255) << 24) | ((long) (array[base + 1] & 255) << 16) |
                ((long) (array[base + 2] & 255) << 8) | (array[base + 3] & 255);
        }
        return Integer.toUnsignedLong(segment.get(INT_BE, offset));
    }
}
