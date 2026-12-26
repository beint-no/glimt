package no.beint.glimt.internal;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteOrder;
import no.beint.glimt.*;
import static java.lang.foreign.ValueLayout.JAVA_INT_UNALIGNED;
import static java.lang.foreign.ValueLayout.JAVA_SHORT_UNALIGNED;

/**
 * Bounded metadata inspection; never follows external references.
 * @hidden
 */
public record Metadata(int orientation, int frames, int width, int height) {
    private static final ValueLayout.OfShort SHORT_LE = JAVA_SHORT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfShort SHORT_BE = JAVA_SHORT_UNALIGNED.withOrder(ByteOrder.BIG_ENDIAN);
    private static final ValueLayout.OfInt INT_LE = JAVA_INT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfInt INT_BE = JAVA_INT_UNALIGNED.withOrder(ByteOrder.BIG_ENDIAN);

    public static Metadata read(byte[] input, ImageFormat format, DecodeLimits limits) {
        return read(input, null, input.length, format, limits);
    }
    public static Metadata read(MemorySegment input, ImageFormat format, DecodeLimits limits) {
        return read(null, input, input.byteSize(), format, limits);
    }
    private static Metadata read(byte[] array, MemorySegment segment, long sizeLimit, ImageFormat format, DecodeLimits limits) {
        int orientation = 0, frames = 1, width = 0, height = 0;
        if (format == ImageFormat.JPEG) {
            long pos = 2;
            while (pos < sizeLimit && Formats.byteAt(array, segment, pos) == 255) {
                while (pos < sizeLimit && Formats.byteAt(array, segment, pos) == 255) pos++;
                if (pos >= sizeLimit) break;
                int marker = Formats.byteAt(array, segment, pos++);
                if (marker == 0xda || marker == 0xd9) break;
                if (marker == 1 || marker >= 0xd0 && marker <= 0xd7) continue;
                if (pos + 2 > sizeLimit) throw new ImageException(ImageException.Reason.INVALID_INPUT, "Truncated JPEG marker");
                int length = unsignedShort(array, segment, pos, false);
                if (length < 2 || length > sizeLimit - pos) throw new ImageException(ImageException.Reason.INVALID_INPUT, "Invalid JPEG marker size");
                if (marker == 0xe1 && Formats.text(array, segment, sizeLimit, pos + 2, "Exif\0\0")) {
                    if (length - 2 > limits.maxMetadataBytes()) throw new ImageException(ImageException.Reason.LIMITS_EXCEEDED, "Oversized EXIF metadata");
                    int parsed = exif(array, segment, sizeLimit, pos + 8, length - 8);
                    if (parsed != 0 && orientation == 0) orientation = parsed;
                } else if (isStartOfFrame(marker)) {
                    if (length < 8) throw new ImageException(ImageException.Reason.INVALID_INPUT, "Invalid JPEG frame header");
                    int frameHeight = unsignedShort(array, segment, pos + 3, false);
                    int frameWidth = unsignedShort(array, segment, pos + 5, false);
                    if (frameWidth < 1 || frameHeight < 1) throw new ImageException(ImageException.Reason.INVALID_INPUT, "Invalid JPEG dimensions");
                    if (width != 0 && (width != frameWidth || height != frameHeight))
                        throw new ImageException(ImageException.Reason.INVALID_INPUT, "Conflicting JPEG frame dimensions");
                    width = frameWidth; height = frameHeight;
                }
                pos += length;
            }
        } else if (format == ImageFormat.PNG) {
            long pos = 8;
            while (pos + 12 <= sizeLimit) {
                long size = Formats.unsignedInt(array, segment, pos);
                if (size > sizeLimit - pos - 12) throw new ImageException(ImageException.Reason.INVALID_INPUT, "Truncated PNG chunk");
                if (Formats.text(array, segment, sizeLimit, pos + 4, "eXIf")) {
                    if (size > limits.maxMetadataBytes()) throw new ImageException(ImageException.Reason.LIMITS_EXCEEDED, "Oversized EXIF metadata");
                    int parsed = exif(array, segment, sizeLimit, pos + 8, size);
                    if (parsed != 0 && orientation == 0) orientation = parsed;
                } else if (Formats.text(array, segment, sizeLimit, pos + 4, "acTL")) {
                    if (size != 8) throw new ImageException(ImageException.Reason.INVALID_INPUT, "Invalid APNG animation control");
                    long count = Formats.unsignedInt(array, segment, pos + 8);
                    if (count < 1) throw new ImageException(ImageException.Reason.INVALID_INPUT, "Invalid APNG frame count");
                    if (count > limits.maxFrames()) throw new ImageException(ImageException.Reason.LIMITS_EXCEEDED, "APNG frame count exceeds configured limit");
                    frames = (int) count;
                }
                pos += 12 + size;
            }
        } else if (format == ImageFormat.WEBP) {
            long pos = 12;
            while (pos + 8 <= sizeLimit) {
                long size = Integer.toUnsignedLong(signedInt(array, segment, pos + 4, true));
                if (size > sizeLimit - pos - 8) throw new ImageException(ImageException.Reason.INVALID_INPUT, "Truncated WebP chunk");
                if (Formats.text(array, segment, sizeLimit, pos, "EXIF")) {
                    if (size > limits.maxMetadataBytes()) throw new ImageException(ImageException.Reason.LIMITS_EXCEEDED, "Oversized EXIF metadata");
                    long prefix = Formats.text(array, segment, sizeLimit, pos + 8, "Exif\0\0") ? 6 : 0;
                    int parsed = exif(array, segment, sizeLimit, pos + 8 + prefix, size - prefix);
                    if (parsed != 0 && orientation == 0) orientation = parsed;
                }
                long next = pos + 8L + size + (size & 1);
                if (next > sizeLimit) throw new ImageException(ImageException.Reason.INVALID_INPUT, "Truncated WebP padding");
                pos = next;
            }
        }
        return new Metadata(orientation != 0 ? orientation : 1, frames, width, height);
    }
    private static boolean isStartOfFrame(int marker) {
        return marker >= 0xc0 && marker <= 0xcf && marker != 0xc4 && marker != 0xc8 && marker != 0xcc;
    }
    private static int exif(byte[] array, MemorySegment segment, long dataLength, long start, long size) {
        if (size < 8 || start < 0 || size > dataLength - start) throw new ImageException(ImageException.Reason.INVALID_INPUT, "Truncated EXIF header");
        boolean littleEndian;
        int first = Formats.byteAt(array, segment, start), second = Formats.byteAt(array, segment, start + 1);
        if (first == 'I' && second == 'I') littleEndian = true;
        else if (first == 'M' && second == 'M') littleEndian = false;
        else throw new ImageException(ImageException.Reason.INVALID_INPUT, "Invalid EXIF byte order");
        if (unsignedShort(array, segment, start + 2, littleEndian) != 42) throw new ImageException(ImageException.Reason.INVALID_INPUT, "Invalid EXIF header");
        long offset = Integer.toUnsignedLong(signedInt(array, segment, start + 4, littleEndian));
        if (offset < 8 || offset > size - 2L) throw new ImageException(ImageException.Reason.INVALID_INPUT, "Invalid EXIF directory offset");
        long dirStart = start + offset;
        int count = unsignedShort(array, segment, dirStart, littleEndian);
        if (offset + 2L + 12L * count > size) throw new ImageException(ImageException.Reason.INVALID_INPUT, "Truncated EXIF directory");
        for (int i = 0; i < count; i++) {
            long field = dirStart + 2 + i * 12L;
            if (unsignedShort(array, segment, field, littleEndian) == 0x112) {
                // Cameras and scanners write 0 or a LONG here. Browsers and libjpeg show such files
                // unrotated, so a malformed tag means no rotation rather than an unreadable image.
                int type = unsignedShort(array, segment, field + 2, littleEndian);
                if (signedInt(array, segment, field + 4, littleEndian) != 1 || (type != 3 && type != 4)) return 1;
                int value = type == 3 ? unsignedShort(array, segment, field + 8, littleEndian) : signedInt(array, segment, field + 8, littleEndian);
                return value >= 1 && value <= 8 ? value : 1;
            }
        }
        return 0;
    }
    private static int unsignedShort(byte[] array, MemorySegment segment, long offset, boolean littleEndian) {
        if (array != null) {
            int i = (int) offset;
            return littleEndian
                ? (array[i] & 255) | ((array[i + 1] & 255) << 8)
                : ((array[i] & 255) << 8) | (array[i + 1] & 255);
        }
        return Short.toUnsignedInt(segment.get(littleEndian ? SHORT_LE : SHORT_BE, offset));
    }
    private static int signedInt(byte[] array, MemorySegment segment, long offset, boolean littleEndian) {
        if (array != null) {
            int i = (int) offset;
            return littleEndian
                ? (array[i] & 255) | ((array[i + 1] & 255) << 8) |
                    ((array[i + 2] & 255) << 16) | ((array[i + 3] & 255) << 24)
                : ((array[i] & 255) << 24) | ((array[i + 1] & 255) << 16) |
                    ((array[i + 2] & 255) << 8) | (array[i + 3] & 255);
        }
        return segment.get(littleEndian ? INT_LE : INT_BE, offset);
    }
}
