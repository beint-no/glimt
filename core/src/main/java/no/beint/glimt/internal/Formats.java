package no.beint.glimt.internal;

import java.util.Arrays;
import no.beint.glimt.ImageFormat;

/** @hidden */
public final class Formats {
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
        if (matches(data, JPEG_MAGIC)) return ImageFormat.JPEG;
        if (matches(data, PNG_MAGIC)) return ImageFormat.PNG;
        if (text(data, 0, "RIFF") && text(data, 8, "WEBP")) return ImageFormat.WEBP;
        if (text(data, 0, "GIF87a") || text(data, 0, "GIF89a")) return ImageFormat.GIF;
        if (text(data, 0, "BM")) return ImageFormat.BMP;
        if (matches(data, TIFF_LE_MAGIC) || matches(data, TIFF_BE_MAGIC) ||
            matches(data, BIGTIFF_LE_MAGIC) || matches(data, BIGTIFF_BE_MAGIC)) return ImageFormat.TIFF;
        if (matches(data, JXL_CODESTREAM_MAGIC) || matches(data, JXL_CONTAINER_MAGIC)) return ImageFormat.JPEG_XL;
        if (matches(data, JP2_CONTAINER_MAGIC) || matches(data, JP2_CODESTREAM_MAGIC)) return ImageFormat.JPEG_2000;
        if (matches(data, ICO_MAGIC)) return ImageFormat.ICO;
        if (text(data, 0, "8BPS")) return ImageFormat.PSD;
        if (data.length > 2 && data[0] == 'P' && data[1] >= '1' && data[1] <= '7' && Character.isWhitespace(data[2])) return ImageFormat.PNM;
        if (text(data, 0, "#?RADIANCE") || text(data, 0, "#?RGBE")) return ImageFormat.HDR;
        if (matches(data, EXR_MAGIC)) return ImageFormat.EXR;
        if (text(data, data.length - 18, "TRUEVISION-XFILE.\0")) return ImageFormat.TGA;
        int cursor = 0;
        while (cursor + 16 <= data.length && cursor < 1_048_576) {
            long size = unsignedInt(data, cursor);
            if (size < 8 || size > data.length - cursor) break;
            if (text(data, cursor + 4, "ftyp")) {
                boolean heic = false;
                for (int offset = cursor + 8; offset + 4 <= cursor + size; offset += 4) {
                    if (offset == cursor + 12) continue;
                    if (text(data, offset, "avif") || text(data, offset, "avis")) return ImageFormat.AVIF;
                    if (text(data, offset, "heic") || text(data, offset, "heix") || text(data, offset, "hevc") ||
                        text(data, offset, "hevx") || text(data, offset, "mif1") || text(data, offset, "msf1")) heic = true;
                }
                return heic ? ImageFormat.HEIC : ImageFormat.UNKNOWN;
            }
            cursor += (int) size;
        }
        if (isWbmp(data)) return ImageFormat.WBMP;
        // TGA v1 has no magic. Only consider a consistent raster header, after
        // all signature-bearing formats; the decoder validates the full file.
        if (data.length >= 18 && (data[1] == 0 || data[1] == 1)) {
            int kind = data[2] & 255, depth = data[16] & 255;
            int width = (data[12] & 255) | (data[13] & 255) << 8;
            int height = (data[14] & 255) | (data[15] & 255) << 8;
            if (width > 0 && height > 0 && (data[17] & 0xc0) == 0 &&
                ((kind == 2 || kind == 10) && data[1] == 0 && (depth == 16 || depth == 24 || depth == 32) ||
                 (kind == 3 || kind == 11) && data[1] == 0 && (depth == 8 || depth == 16) ||
                 (kind == 1 || kind == 9) && data[1] == 1 && (depth == 8 || depth == 16))) return ImageFormat.TGA;
        }
        return ImageFormat.UNKNOWN;
    }
    private static boolean isWbmp(byte[] data) {
        // Exact packed length is stronger evidence than TGA v1's header
        // heuristic, which can otherwise match arbitrary bitmap pixel bytes.
        if (data.length >= 4 && data[0] == 0 && data[1] == 0) {
            int pos = 2; long width = 0, height = 0;
            for (int dimension = 0; dimension < 2; dimension++) {
                long value = 0; int count = 0, octet;
                do {
                    if (pos == data.length || ++count > 5) return false;
                    octet = data[pos++] & 255; value = (value << 7) | (octet & 127);
                } while ((octet & 128) != 0);
                if (dimension == 0) width = value; else height = value;
            }
            if (width > 0 && width <= 65536 && height > 0 && height <= 65536 &&
                ((width + 7) / 8) * height == data.length - pos) return true;
        }
        return false;
    }
    public static boolean text(byte[] data, int offset, String value) {
        int length = value.length();
        if (offset < 0 || offset > data.length - length) return false;
        for (int i = 0; i < length; i++) if ((data[offset + i] & 255) != value.charAt(i)) return false;
        return true;
    }
    private static boolean matches(byte[] data, byte[] magic) {
        return data.length >= magic.length && Arrays.equals(data, 0, magic.length, magic, 0, magic.length);
    }
    public static long unsignedInt(byte[] data, int offset) {
        return ((long)(data[offset] & 255) << 24) | ((long)(data[offset + 1] & 255) << 16) |
            ((long)(data[offset + 2] & 255) << 8) | (data[offset + 3] & 255);
    }
}
