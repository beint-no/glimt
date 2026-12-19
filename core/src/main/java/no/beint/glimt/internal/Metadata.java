package no.beint.glimt.internal;

import no.beint.glimt.*;

/**
 * Bounded metadata inspection; never follows external references.
 * @hidden
 */
public record Metadata(int orientation, int frames, int width, int height) {
    public static Metadata read(byte[] input, ImageFormat format, DecodeLimits limits) {
        int orientation = 1, frames = 1, width = 0, height = 0;
        if (format == ImageFormat.JPEG) {
            int pos = 2;
            while (pos < input.length && (input[pos] & 255) == 255) {
                while (pos < input.length && (input[pos] & 255) == 255) pos++;
                if (pos >= input.length) break;
                int marker = input[pos++] & 255;
                if (marker == 0xda || marker == 0xd9) break;
                if (marker == 1 || marker >= 0xd0 && marker <= 0xd7) continue;
                if (pos + 2 > input.length) throw new ImageException(ImageException.Reason.INVALID_INPUT, "Truncated JPEG marker");
                int length = (input[pos] & 255) * 256 + (input[pos + 1] & 255);
                if (length < 2 || length > input.length - pos) throw new ImageException(ImageException.Reason.INVALID_INPUT, "Invalid JPEG marker size");
                if (marker == 0xe1 && Formats.text(input, pos + 2, "Exif\0\0")) {
                    if (length - 2 > limits.maxMetadataBytes()) throw new ImageException(ImageException.Reason.LIMITS_EXCEEDED, "Oversized EXIF metadata");
                    int parsed = exif(input, pos + 8, length - 8);
                    if (parsed != 0 && orientation == 1) orientation = parsed;
                } else if (isStartOfFrame(marker)) {
                    if (length < 8) throw new ImageException(ImageException.Reason.INVALID_INPUT, "Invalid JPEG frame header");
                    int frameHeight = (input[pos + 3] & 255) * 256 + (input[pos + 4] & 255);
                    int frameWidth = (input[pos + 5] & 255) * 256 + (input[pos + 6] & 255);
                    if (frameWidth < 1 || frameHeight < 1) throw new ImageException(ImageException.Reason.INVALID_INPUT, "Invalid JPEG dimensions");
                    if (width != 0 && (width != frameWidth || height != frameHeight))
                        throw new ImageException(ImageException.Reason.INVALID_INPUT, "Conflicting JPEG frame dimensions");
                    width = frameWidth; height = frameHeight;
                }
                pos += length;
            }
        } else if (format == ImageFormat.PNG) {
            int pos = 8;
            while (pos + 12 <= input.length) {
                long size = Formats.unsignedInt(input, pos);
                if (size > input.length - pos - 12) throw new ImageException(ImageException.Reason.INVALID_INPUT, "Truncated PNG chunk");
                if (Formats.text(input, pos + 4, "eXIf")) {
                    if (size > limits.maxMetadataBytes()) throw new ImageException(ImageException.Reason.LIMITS_EXCEEDED, "Oversized EXIF metadata");
                    int parsed = exif(input, pos + 8, (int) size);
                    if (parsed != 0 && orientation == 1) orientation = parsed;
                } else if (Formats.text(input, pos + 4, "acTL")) {
                    if (size != 8) throw new ImageException(ImageException.Reason.INVALID_INPUT, "Invalid APNG animation control");
                    long count = Formats.unsignedInt(input, pos + 8);
                    if (count < 1) throw new ImageException(ImageException.Reason.INVALID_INPUT, "Invalid APNG frame count");
                    if (count > limits.maxFrames()) throw new ImageException(ImageException.Reason.LIMITS_EXCEEDED, "APNG frame count exceeds configured limit");
                    frames = (int) count;
                }
                pos += 12 + (int) size;
            }
        } else if (format == ImageFormat.WEBP) {
            int pos = 12;
            while (pos + 8 <= input.length) {
                long size = unsignedIntLE(input, pos + 4);
                if (size > input.length - pos - 8) throw new ImageException(ImageException.Reason.INVALID_INPUT, "Truncated WebP chunk");
                if (Formats.text(input, pos, "EXIF")) {
                    if (size > limits.maxMetadataBytes()) throw new ImageException(ImageException.Reason.LIMITS_EXCEEDED, "Oversized EXIF metadata");
                    int prefix = Formats.text(input, pos + 8, "Exif\0\0") ? 6 : 0;
                    int parsed = exif(input, pos + 8 + prefix, (int) size - prefix);
                    if (parsed != 0 && orientation == 1) orientation = parsed;
                }
                long next = pos + 8L + size + (size & 1);
                if (next > input.length) throw new ImageException(ImageException.Reason.INVALID_INPUT, "Truncated WebP padding");
                pos = (int) next;
            }
        }
        return new Metadata(orientation, frames, width, height);
    }
    private static boolean isStartOfFrame(int marker) {
        return marker >= 0xc0 && marker <= 0xcf && marker != 0xc4 && marker != 0xc8 && marker != 0xcc;
    }
    private static int exif(byte[] bytes, int start, int size) {
        if (size < 8 || start < 0 || size > bytes.length - start) throw new ImageException(ImageException.Reason.INVALID_INPUT, "Truncated EXIF header");
        boolean littleEndian;
        if (bytes[start] == 'I' && bytes[start + 1] == 'I') littleEndian = true;
        else if (bytes[start] == 'M' && bytes[start + 1] == 'M') littleEndian = false;
        else throw new ImageException(ImageException.Reason.INVALID_INPUT, "Invalid EXIF byte order");
        if (unsignedShort(bytes, start + 2, littleEndian) != 42) throw new ImageException(ImageException.Reason.INVALID_INPUT, "Invalid EXIF header");
        long offset = Integer.toUnsignedLong(signedInt(bytes, start + 4, littleEndian));
        if (offset < 8 || offset > size - 2L) throw new ImageException(ImageException.Reason.INVALID_INPUT, "Invalid EXIF directory offset");
        int dirStart = start + (int) offset;
        int count = unsignedShort(bytes, dirStart, littleEndian);
        if (offset + 2L + 12L * count > size) throw new ImageException(ImageException.Reason.INVALID_INPUT, "Truncated EXIF directory");
        for (int i = 0; i < count; i++) {
            int field = dirStart + 2 + i * 12;
            if (unsignedShort(bytes, field, littleEndian) == 0x112) {
                // Cameras and scanners write 0 or a LONG here. Browsers and libjpeg show such files
                // unrotated, so a malformed tag means no rotation rather than an unreadable image.
                int type = unsignedShort(bytes, field + 2, littleEndian);
                if (signedInt(bytes, field + 4, littleEndian) != 1 || (type != 3 && type != 4)) return 1;
                int value = type == 3 ? unsignedShort(bytes, field + 8, littleEndian) : signedInt(bytes, field + 8, littleEndian);
                return value >= 1 && value <= 8 ? value : 1;
            }
        }
        return 0;
    }
    private static long unsignedIntLE(byte[] data, int offset) {
        return (data[offset] & 255L) | ((data[offset + 1] & 255L) << 8) |
            ((data[offset + 2] & 255L) << 16) | ((data[offset + 3] & 255L) << 24);
    }
    private static int unsignedShort(byte[] data, int offset, boolean littleEndian) {
        return littleEndian
            ? (data[offset] & 255) | ((data[offset + 1] & 255) << 8)
            : ((data[offset] & 255) << 8) | (data[offset + 1] & 255);
    }
    private static int signedInt(byte[] data, int offset, boolean littleEndian) {
        return littleEndian
            ? (data[offset] & 255) | ((data[offset + 1] & 255) << 8) |
                ((data[offset + 2] & 255) << 16) | ((data[offset + 3] & 255) << 24)
            : ((data[offset] & 255) << 24) | ((data[offset + 1] & 255) << 16) |
                ((data[offset + 2] & 255) << 8) | (data[offset + 3] & 255);
    }
}
