package no.beint.glimt.test;

import java.awt.color.ColorSpace;
import java.awt.color.ICC_Profile;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.lang.foreign.Arena;
import java.lang.foreign.ValueLayout;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.plugins.tiff.BaselineTIFFTagSet;
import javax.imageio.plugins.tiff.TIFFDirectory;
import javax.imageio.plugins.tiff.TIFFField;
import javax.imageio.plugins.tiff.TIFFTag;
import no.beint.glimt.DecodeLimits;
import no.beint.glimt.FramePolicy;
import no.beint.glimt.ImageException;
import no.beint.glimt.ImageFormat;
import no.beint.glimt.imageio.JdkImageDecoder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class JdkImageDecoderTest {
    @ParameterizedTest
    @ValueSource(strings = {"BMP", "TIFF", "GIF", "WBMP"})
    void preservesEveryChannelFromTheJdkReader(String format) throws Exception {
        int type = switch (format) {
            case "BMP" -> BufferedImage.TYPE_INT_RGB;
            case "WBMP" -> BufferedImage.TYPE_BYTE_BINARY;
            default -> BufferedImage.TYPE_INT_ARGB;
        };
        var source = new BufferedImage(33, 17, type);
        for (int y = 0; y < source.getHeight(); y++) {
            for (int x = 0; x < source.getWidth(); x++) {
                source.setRGB(x, y, ((x * 11 + y) & 255) << 24 | ((x * 7) & 255) << 16 |
                    ((y * 13) & 255) << 8 | ((x * 3 + y * 5) & 255));
            }
        }
        byte[] encoded;
        try (var bytes = new ByteArrayOutputStream()) {
            assertTrue(ImageIO.write(source, format, bytes));
            encoded = bytes.toByteArray();
        } finally { source.flush(); }
        var expected = ImageIO.read(new ByteArrayInputStream(encoded));
        assertNotNull(expected);
        try (Arena arena = Arena.ofConfined()) {
            var actual = new JdkImageDecoder().decode(arena.allocateFrom(ValueLayout.JAVA_BYTE, encoded),
                ImageFormat.valueOf(format), DecodeLimits.DEFAULT, FramePolicy.REJECT, arena);
            assertEquals(expected.getWidth(), actual.width());
            assertEquals(expected.getHeight(), actual.height());
            for (int y = 0; y < actual.height(); y++) {
                for (int x = 0; x < actual.width(); x++) {
                    int argb = expected.getRGB(x, y);
                    byte[] rgba = {(byte) (argb >>> 16), (byte) (argb >>> 8), (byte) argb, (byte) (argb >>> 24)};
                    assertArrayEquals(rgba, actual.pixels().asSlice(y * actual.stride() + x * 4L, 4).toArray(ValueLayout.JAVA_BYTE));
                }
            }
        } finally { expected.flush(); }
    }

    @Test
    void wrapsMalformedJdkImageIoRuntimeExceptionsAsImageException() {
        // Malformed BMP with bitfields/invalid masks and malformed TIFF/GIF headers that can
        // provoke RuntimeExceptions (RasterFormatException, IllegalArgumentException, NPE) in JDK ImageIO.
        byte[] malformedBmp = new byte[66];
        malformedBmp[0] = 'B'; malformedBmp[1] = 'M';
        malformedBmp[2] = 66;
        malformedBmp[10] = 66; // pixel data offset
        malformedBmp[14] = 40; // BITMAPINFOHEADER
        malformedBmp[18] = 1;  // width = 1
        malformedBmp[22] = 1;  // height = 1
        malformedBmp[26] = 1;  // planes = 1
        malformedBmp[28] = 32; // bpp = 32
        malformedBmp[30] = 3;  // BI_BITFIELDS with zero masks -> RasterFormatException/IllegalArgumentException in JDK BMPImageReader

        byte[] malformedGif = {'G', 'I', 'F', '8', '9', 'a', 1, 0, 1, 0, 0, 0, 0, 0x2c, 0, 0, 0, 0, 1, 0, 1, 0, 0, 2, 0};

        byte[] malformedTiff = {'I', 'I', 42, 0, 8, 0, 0, 0, 1, 0, 0, 1, 4, 0, 1, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0};

        var decoder = new JdkImageDecoder();
        try (Arena arena = Arena.ofConfined()) {
            var bmpErr = assertThrows(ImageException.class, () -> decoder.decode(
                arena.allocateFrom(ValueLayout.JAVA_BYTE, malformedBmp), ImageFormat.BMP, DecodeLimits.DEFAULT, FramePolicy.REJECT, arena));
            assertEquals(ImageException.Reason.INVALID_INPUT, bmpErr.reason());

            var gifErr = assertThrows(ImageException.class, () -> decoder.decode(
                arena.allocateFrom(ValueLayout.JAVA_BYTE, malformedGif), ImageFormat.GIF, DecodeLimits.DEFAULT, FramePolicy.REJECT, arena));
            assertEquals(ImageException.Reason.INVALID_INPUT, gifErr.reason());

            var tiffErr = assertThrows(ImageException.class, () -> decoder.decode(
                arena.allocateFrom(ValueLayout.JAVA_BYTE, malformedTiff), ImageFormat.TIFF, DecodeLimits.DEFAULT, FramePolicy.REJECT, arena));
            assertEquals(ImageException.Reason.INVALID_INPUT, tiffErr.reason());
        }
    }

    @Test
    void decodesUntaggedGrayscaleBmpAndTiffAsSrgbWhileHonoringEmbeddedGrayIcc() throws Exception {
        // 8-bit BMP with a standard 0..255 grayscale palette: pixel 128 has literal RGB (128, 128, 128).
        int headerSize = 54, paletteSize = 256 * 4, dataOffset = headerSize + paletteSize;
        byte[] grayBmp = new byte[dataOffset + 4];
        ByteBuffer bmpBuf = ByteBuffer.wrap(grayBmp).order(ByteOrder.LITTLE_ENDIAN);
        grayBmp[0] = 'B'; grayBmp[1] = 'M';
        bmpBuf.putInt(2, grayBmp.length);
        bmpBuf.putInt(10, dataOffset);
        bmpBuf.putInt(14, 40);
        bmpBuf.putInt(18, 1);
        bmpBuf.putInt(22, 1);
        bmpBuf.putShort(26, (short) 1);
        bmpBuf.putShort(28, (short) 8);
        bmpBuf.putInt(46, 256);
        for (int i = 0; i < 256; i++) {
            int off = headerSize + i * 4;
            grayBmp[off] = (byte) i;
            grayBmp[off + 1] = (byte) i;
            grayBmp[off + 2] = (byte) i;
        }
        grayBmp[dataOffset] = (byte) 128;

        // Untagged 8-bit BlackIsZero, 8-bit WhiteIsZero, 16-bit gray, straight & premultiplied gray+alpha TIFFs.
        byte[] gray8Black = minimalGrayTiff(8, 1, new byte[]{(byte) 128});
        byte[] gray8White = minimalGrayTiff(8, 0, new byte[]{(byte) 100}); // 255 - 100 = 155
        byte[] gray16 = minimalGrayTiff(16, 1, new byte[]{0, (byte) 0x80}); // 0x8000 -> 128
        byte[] grayAlphaStraight = minimalGrayAlphaTiff(8, 2, new byte[]{(byte) 128, (byte) 128});
        byte[] grayAlphaPremul = minimalGrayAlphaTiff(8, 1, new byte[]{(byte) 64, (byte) 128});
        byte[] grayAlpha16Premul = minimalGrayAlphaTiff(16, 1, new byte[]{0, (byte) 0x40, 0, (byte) 0x80});

        // Tagged grayscale TIFF with explicit linear CS_GRAY ICC profile must still convert 128 -> ~188.
        var graySource = new BufferedImage(1, 1, BufferedImage.TYPE_BYTE_GRAY);
        graySource.getRaster().setSample(0, 0, 0, 128);
        byte[] taggedLinearGrayTiff;
        var writer = ImageIO.getImageWritersByFormatName("TIFF").next();
        try (var bytes = new ByteArrayOutputStream(); var ios = ImageIO.createImageOutputStream(bytes)) {
            var param = writer.getDefaultWriteParam();
            var metadata = writer.getDefaultImageMetadata(ImageTypeSpecifier.createFromRenderedImage(graySource), param);
            var directory = TIFFDirectory.createFromMetadata(metadata);
            byte[] grayIcc = ICC_Profile.getInstance(ColorSpace.CS_GRAY).getData();
            directory.addTIFFField(new TIFFField(
                BaselineTIFFTagSet.getInstance().getTag(BaselineTIFFTagSet.TAG_ICC_PROFILE),
                TIFFTag.TIFF_UNDEFINED, grayIcc.length, grayIcc));
            writer.setOutput(ios);
            writer.write(null, new IIOImage(graySource, null, directory.getAsMetadata()), param);
            ios.flush();
            taggedLinearGrayTiff = bytes.toByteArray();
        } finally {
            writer.dispose();
            graySource.flush();
        }

        var decoder = new JdkImageDecoder();
        try (Arena arena = Arena.ofConfined()) {
            assertArrayEquals(new byte[]{(byte) 128, (byte) 128, (byte) 128, (byte) 255},
                decoder.decode(arena.allocateFrom(ValueLayout.JAVA_BYTE, grayBmp), ImageFormat.BMP,
                    DecodeLimits.DEFAULT, FramePolicy.REJECT, arena).pixels().toArray(ValueLayout.JAVA_BYTE));
            assertArrayEquals(new byte[]{(byte) 128, (byte) 128, (byte) 128, (byte) 255},
                decoder.decode(arena.allocateFrom(ValueLayout.JAVA_BYTE, gray8Black), ImageFormat.TIFF,
                    DecodeLimits.DEFAULT, FramePolicy.REJECT, arena).pixels().toArray(ValueLayout.JAVA_BYTE));
            assertArrayEquals(new byte[]{(byte) 155, (byte) 155, (byte) 155, (byte) 255},
                decoder.decode(arena.allocateFrom(ValueLayout.JAVA_BYTE, gray8White), ImageFormat.TIFF,
                    DecodeLimits.DEFAULT, FramePolicy.REJECT, arena).pixels().toArray(ValueLayout.JAVA_BYTE));
            assertArrayEquals(new byte[]{(byte) 128, (byte) 128, (byte) 128, (byte) 255},
                decoder.decode(arena.allocateFrom(ValueLayout.JAVA_BYTE, gray16), ImageFormat.TIFF,
                    DecodeLimits.DEFAULT, FramePolicy.REJECT, arena).pixels().toArray(ValueLayout.JAVA_BYTE));
            assertArrayEquals(new byte[]{(byte) 128, (byte) 128, (byte) 128, (byte) 128},
                decoder.decode(arena.allocateFrom(ValueLayout.JAVA_BYTE, grayAlphaStraight), ImageFormat.TIFF,
                    DecodeLimits.DEFAULT, FramePolicy.REJECT, arena).pixels().toArray(ValueLayout.JAVA_BYTE));
            assertArrayEquals(new byte[]{(byte) 128, (byte) 128, (byte) 128, (byte) 128},
                decoder.decode(arena.allocateFrom(ValueLayout.JAVA_BYTE, grayAlphaPremul), ImageFormat.TIFF,
                    DecodeLimits.DEFAULT, FramePolicy.REJECT, arena).pixels().toArray(ValueLayout.JAVA_BYTE));
            assertArrayEquals(new byte[]{(byte) 128, (byte) 128, (byte) 128, (byte) 128},
                decoder.decode(arena.allocateFrom(ValueLayout.JAVA_BYTE, grayAlpha16Premul), ImageFormat.TIFF,
                    DecodeLimits.DEFAULT, FramePolicy.REJECT, arena).pixels().toArray(ValueLayout.JAVA_BYTE));

            var linearConverted = decoder.decode(arena.allocateFrom(ValueLayout.JAVA_BYTE, taggedLinearGrayTiff),
                ImageFormat.TIFF, DecodeLimits.DEFAULT, FramePolicy.REJECT, arena);
            assertEquals(188, Byte.toUnsignedInt(linearConverted.pixels().get(ValueLayout.JAVA_BYTE, 0)), 2);
            assertEquals(255, Byte.toUnsignedInt(linearConverted.pixels().get(ValueLayout.JAVA_BYTE, 3)));
        }
    }

    private static byte[] minimalGrayTiff(int bitsPerSample, int photometric, byte[] pixelBytes) {
        int dataOffset = 8 + 2 + 8 * 12 + 4;
        ByteBuffer b = ByteBuffer.allocate(dataOffset + pixelBytes.length).order(ByteOrder.LITTLE_ENDIAN);
        b.put((byte) 'I').put((byte) 'I').putShort((short) 42).putInt(8);
        b.putShort((short) 8);
        tiffTag(b, 256, 4, 1, 1);
        tiffTag(b, 257, 4, 1, 1);
        tiffTag(b, 258, 3, 1, bitsPerSample);
        tiffTag(b, 259, 3, 1, 1);
        tiffTag(b, 262, 3, 1, photometric);
        tiffTag(b, 273, 4, 1, dataOffset);
        tiffTag(b, 277, 3, 1, 1);
        tiffTag(b, 279, 4, 1, pixelBytes.length);
        b.putInt(0);
        b.put(pixelBytes);
        return b.array();
    }

    private static byte[] minimalGrayAlphaTiff(int bitsPerSample, int extraSample, byte[] pixelBytes) {
        int dataOffset = 8 + 2 + 9 * 12 + 4;
        ByteBuffer b = ByteBuffer.allocate(dataOffset + pixelBytes.length).order(ByteOrder.LITTLE_ENDIAN);
        b.put((byte) 'I').put((byte) 'I').putShort((short) 42).putInt(8);
        b.putShort((short) 9);
        tiffTag(b, 256, 4, 1, 1);
        tiffTag(b, 257, 4, 1, 1);
        tiffTag(b, 258, 3, 2, (bitsPerSample & 0xffff) | ((bitsPerSample & 0xffff) << 16));
        tiffTag(b, 259, 3, 1, 1);
        tiffTag(b, 262, 3, 1, 1);
        tiffTag(b, 273, 4, 1, dataOffset);
        tiffTag(b, 277, 3, 1, 2);
        tiffTag(b, 279, 4, 1, pixelBytes.length);
        tiffTag(b, 338, 3, 1, extraSample);
        b.putInt(0);
        b.put(pixelBytes);
        return b.array();
    }

    private static void tiffTag(ByteBuffer b, int tag, int type, int count, int value) {
        b.putShort((short) tag).putShort((short) type).putInt(count).putInt(value);
    }
}
