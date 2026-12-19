package no.beint.glimt.test;

import java.io.ByteArrayOutputStream;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import no.beint.glimt.*;
import no.beint.glimt.internal.Alpha;
import no.beint.glimt.internal.Metadata;
import no.beint.glimt.internal.NativeMemory;
import no.beint.glimt.spi.NativeCodec;
import no.beint.glimt.spi.PixelImage;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ApiContractTest {
    private static byte[] fixture(String name) throws Exception {
        try (var stream = ApiContractTest.class.getResourceAsStream("/corpus/" + name)) {
            assertNotNull(stream, name);
            return stream.readAllBytes();
        }
    }

    @Test
    void preservesOrientationWhenLaterJpegApp1ExifSegmentOmitsOrientationTag() throws Exception {
        byte[] source = fixture("orientation-6.jpg");
        // Insert a second valid APP1 Exif\0\0 segment right after the first APP1 segment,
        // containing a valid little-endian TIFF header with 0 IFD entries (no Orientation tag).
        int firstApp1Pos = -1;
        int firstApp1End = -1;
        for (int pos = 2; pos + 4 <= source.length && (source[pos] & 0xff) == 0xff;) {
            int marker = source[pos + 1] & 0xff;
            int length = ((source[pos + 2] & 0xff) << 8) | (source[pos + 3] & 0xff);
            if (marker == 0xe1) {
                firstApp1Pos = pos;
                firstApp1End = pos + 2 + length;
                break;
            }
            pos += 2 + length;
        }
        assertTrue(firstApp1Pos >= 2, "orientation-6.jpg should contain an APP1 segment");

        byte[] emptyExifPayload = {
            'E', 'x', 'i', 'f', 0, 0,
            'I', 'I', 42, 0, 8, 0, 0, 0,
            0, 0 // 0 IFD0 entries
        };
        var patched = new ByteArrayOutputStream(source.length + 4 + emptyExifPayload.length);
        patched.write(source, 0, firstApp1End);
        patched.write(0xff);
        patched.write(0xe1);
        int segLength = 2 + emptyExifPayload.length;
        patched.write((segLength >>> 8) & 0xff);
        patched.write(segLength & 0xff);
        patched.writeBytes(emptyExifPayload);
        patched.write(source, firstApp1End, source.length - firstApp1End);
        byte[] jpegWithTwoApp1 = patched.toByteArray();

        Metadata metadata = Metadata.read(jpegWithTwoApp1, ImageFormat.JPEG, DecodeLimits.DEFAULT);
        assertEquals(6, metadata.orientation());
        var converted = ImageConverter.builder().effort(0).build().convert(jpegWithTwoApp1);
        assertEquals(73, converted.width());
        assertEquals(97, converted.height());
    }

    @Test
    void nativeMemoryFreesAllocationWhenReinterpretFails() {
        Arena closed = Arena.ofConfined();
        closed.close();
        assertThrows(IllegalStateException.class, () -> NativeMemory.allocateUninitialized(closed, 64));
        try (Arena open = Arena.ofConfined()) {
            assertThrows(IllegalArgumentException.class, () -> NativeMemory.allocateUninitialized(open, 0));
            var segment = NativeMemory.allocateUninitialized(open, 64);
            assertEquals(64, segment.byteSize());
        }
    }

    @Test
    void exposesStructuredImageExceptionReasonsAndUnifiedDimensionWording() throws Exception {
        // Legacy constructors remain compatible and default to CODEC_FAILURE.
        var legacy = new ImageException("plain");
        assertEquals(ImageException.Reason.CODEC_FAILURE, legacy.reason());
        var legacyWithCause = new ImageException("wrapped", new RuntimeException("boom"));
        assertEquals(ImageException.Reason.CODEC_FAILURE, legacyWithCause.reason());

        // Java DecodeLimits dimension check.
        var limits = DecodeLimits.DEFAULT.withMaxDimension(50);
        var javaDim = assertThrows(ImageException.class, () -> limits.checkDimensions(97, 73, 4));
        assertEquals(ImageException.Reason.DIMENSIONS_EXCEEDED, javaDim.reason());
        assertEquals("Image dimensions exceed configured limits: 97x73", javaDim.getMessage());

        // Native dimension check (matches Java wording with colon).
        byte[] webp = fixture("lossless.webp");
        try (Arena arena = Arena.ofConfined()) {
            var nativeDim = assertThrows(ImageException.class, () -> NativeCodec.of("webp").decode(
                arena.allocateFrom(ValueLayout.JAVA_BYTE, webp), limits, FramePolicy.REJECT, arena));
            assertEquals(ImageException.Reason.DIMENSIONS_EXCEEDED, nativeDim.reason());
            assertEquals("Image dimensions exceed configured limits: 97x73", nativeDim.getMessage());
        }

        var converter = ImageConverter.builder().effort(0).build();

        // INVALID_INPUT: empty input.
        var emptyErr = assertThrows(ImageException.class, () -> converter.convert(new byte[0]));
        assertEquals(ImageException.Reason.INVALID_INPUT, emptyErr.reason());

        // UNSUPPORTED_FORMAT: unrecognized bytes.
        var unknownErr = assertThrows(ImageException.class, () -> converter.convert("not-an-image".getBytes(StandardCharsets.UTF_8)));
        assertEquals(ImageException.Reason.UNSUPPORTED_FORMAT, unknownErr.reason());

        // MISSING_CODEC: recognized format with no installed decoder (HDR).
        var hdrErr = assertThrows(ImageException.class, () -> converter.convert(fixture("rgb.hdr")));
        assertEquals(ImageException.Reason.MISSING_CODEC, hdrErr.reason());

        // LIMITS_EXCEEDED: maxInputBytes.
        var inputLimitConverter = ImageConverter.builder().limits(DecodeLimits.DEFAULT.withMaxInputBytes(10)).build();
        var inputLimitErr = assertThrows(ImageException.class, () -> inputLimitConverter.convert(fixture("rgba.png")));
        assertEquals(ImageException.Reason.LIMITS_EXCEEDED, inputLimitErr.reason());

        // LIMITS_EXCEEDED: maxDecodedBytes in native decoder.
        var decodedLimitConverter = ImageConverter.builder().limits(DecodeLimits.DEFAULT.withMaxDecodedBytes(4)).build();
        var decodedLimitErr = assertThrows(ImageException.class, () -> decodedLimitConverter.convert(fixture("lossless.webp")));
        assertEquals(ImageException.Reason.LIMITS_EXCEEDED, decodedLimitErr.reason());

        // MULTI_FRAME_REJECTED: animated WebP and GIF under FramePolicy.REJECT.
        var multiWebp = assertThrows(ImageException.class, () -> converter.convert(fixture("animated.webp")));
        assertEquals(ImageException.Reason.MULTI_FRAME_REJECTED, multiWebp.reason());
        var multiGif = assertThrows(ImageException.class, () -> converter.convert(fixture("animated.gif")));
        assertEquals(ImageException.Reason.MULTI_FRAME_REJECTED, multiGif.reason());

        // LIMITS_EXCEEDED: maxFrames exceeded even with FIRST_FRAME.
        var oneFrameConverter = ImageConverter.builder().frames(FramePolicy.FIRST_FRAME)
            .limits(DecodeLimits.DEFAULT.withMaxFrames(1)).build();
        var frameLimitErr = assertThrows(ImageException.class, () -> oneFrameConverter.convert(fixture("animated.webp")));
        assertEquals(ImageException.Reason.LIMITS_EXCEEDED, frameLimitErr.reason());

        // OUTPUT_LIMIT_EXCEEDED: AVIF maxOutputBytes.
        var tinyAvif = ImageConverter.builder().effort(0).maxOutputBytes(10).build();
        var avifOverflow = assertThrows(ImageException.class, () -> tinyAvif.convert(fixture("rgba.png")));
        assertEquals(ImageException.Reason.OUTPUT_LIMIT_EXCEEDED, avifOverflow.reason());
    }

    @Test
    void decodeLimitsWithMethodsUpdateSingleFieldsAndValidate() {
        DecodeLimits base = DecodeLimits.DEFAULT;
        assertEquals(1234L, base.withMaxInputBytes(1234L).maxInputBytes());
        assertEquals(base.maxPixels(), base.withMaxInputBytes(1234L).maxPixels());

        assertEquals(5678L, base.withMaxPixels(5678L).maxPixels());
        assertEquals(base.maxInputBytes(), base.withMaxPixels(5678L).maxInputBytes());

        assertEquals(9000L, base.withMaxDecodedBytes(9000L).maxDecodedBytes());
        assertEquals(base.maxMetadataBytes(), base.withMaxDecodedBytes(9000L).maxMetadataBytes());

        assertEquals(4096L, base.withMaxMetadataBytes(4096L).maxMetadataBytes());
        assertEquals(base.maxDimension(), base.withMaxMetadataBytes(4096L).maxDimension());

        assertEquals(2048, base.withMaxDimension(2048).maxDimension());
        assertEquals(base.maxFrames(), base.withMaxDimension(2048).maxFrames());

        assertEquals(7, base.withMaxFrames(7).maxFrames());
        assertEquals(base.maxInputBytes(), base.withMaxFrames(7).maxInputBytes());

        assertThrows(IllegalArgumentException.class, () -> base.withMaxInputBytes(0));
        assertThrows(IllegalArgumentException.class, () -> base.withMaxPixels(0));
        assertThrows(IllegalArgumentException.class, () -> base.withMaxDecodedBytes(3));
        assertThrows(IllegalArgumentException.class, () -> base.withMaxMetadataBytes(0));
        assertThrows(IllegalArgumentException.class, () -> base.withMaxDimension(0));
        assertThrows(IllegalArgumentException.class, () -> base.withMaxFrames(0));
    }

    @Test
    void avifOptionsWithMethodsAndImageConverterBuilderParityWork() throws Exception {
        AvifOptions opts = AvifOptions.DEFAULT
            .withThreads(4)
            .withBitDepth(10)
            .withChroma(Chroma.YUV420)
            .withMaxOutputBytes(2L << 20);
        assertEquals(4, opts.threads());
        assertEquals(10, opts.bitDepth());
        assertEquals(Chroma.YUV420, opts.chroma());
        assertEquals(2L << 20, opts.maxOutputBytes());
        assertEquals(AvifOptions.DEFAULT.quality(), opts.quality());
        assertThrows(IllegalArgumentException.class, () -> opts.withLossless(true)); // lossless requires YUV444
        assertThrows(IllegalArgumentException.class, () -> AvifOptions.DEFAULT.withThreads(0));
        assertThrows(IllegalArgumentException.class, () -> AvifOptions.DEFAULT.withBitDepth(16));
        assertThrows(IllegalArgumentException.class, () -> AvifOptions.DEFAULT.withMaxOutputBytes(0));

        ImageConverter converter = ImageConverter.builder()
            .effort(0)
            .chroma(Chroma.YUV420)
            .threads(2)
            .bitDepth(10)
            .lossless(false)
            .maxOutputBytes(1L << 20)
            .build();
        assertEquals(Chroma.YUV420, converter.options().chroma());
        assertEquals(2, converter.options().threads());
        assertEquals(10, converter.options().bitDepth());
        assertFalse(converter.options().lossless());
        assertEquals(1L << 20, converter.options().maxOutputBytes());

        ConvertedImage converted = converter.convert(fixture("rgba.png"));
        assertEquals(10, converted.bitDepth());
        assertEquals(ImageFormat.AVIF, ImageFormat.detect(converted.bytes()));
    }

    @Test
    void alphaNormalizeHandlesOpaquePrefixAndWideDepthsInSinglePass() {
        try (Arena arena = Arena.ofConfined()) {
            // 8-bit with padded stride: row 0 fully opaque, row 1 has transparent (dirty & clean) and semi-transparent pixels.
            long stride8 = 3L * 4 + 3;
            MemorySegment buf8 = arena.allocate(stride8 * 2, 1);
            // Row 0: 3 opaque pixels
            for (int x = 0; x < 3; x++) {
                long off = x * 4L;
                buf8.set(ValueLayout.JAVA_BYTE, off, (byte) (10 + x));
                buf8.set(ValueLayout.JAVA_BYTE, off + 1, (byte) (20 + x));
                buf8.set(ValueLayout.JAVA_BYTE, off + 2, (byte) (30 + x));
                buf8.set(ValueLayout.JAVA_BYTE, off + 3, (byte) 255);
            }
            // Row 1: dirty transparent, clean transparent, semi-transparent
            buf8.set(ValueLayout.JAVA_BYTE, stride8, (byte) 99);
            buf8.set(ValueLayout.JAVA_BYTE, stride8 + 1, (byte) 88);
            buf8.set(ValueLayout.JAVA_BYTE, stride8 + 2, (byte) 77);
            buf8.set(ValueLayout.JAVA_BYTE, stride8 + 3, (byte) 0);
            buf8.set(ValueLayout.JAVA_INT_UNALIGNED, stride8 + 4, 0);
            buf8.set(ValueLayout.JAVA_BYTE, stride8 + 8, (byte) 55);
            buf8.set(ValueLayout.JAVA_BYTE, stride8 + 9, (byte) 66);
            buf8.set(ValueLayout.JAVA_BYTE, stride8 + 10, (byte) 77);
            buf8.set(ValueLayout.JAVA_BYTE, stride8 + 11, (byte) 128);

            PixelImage img8 = new PixelImage(3, 2, 8, 1, 1, 1, 13, true, stride8, buf8, MemorySegment.NULL);
            PixelImage norm8 = Alpha.normalize(img8);
            assertSame(img8, norm8);
            assertTrue(norm8.hasAlpha());
            assertArrayEquals(new byte[]{10, 20, 30, (byte) 255}, buf8.asSlice(0, 4).toArray(ValueLayout.JAVA_BYTE));
            assertArrayEquals(new byte[]{0, 0, 0, 0}, buf8.asSlice(stride8, 4).toArray(ValueLayout.JAVA_BYTE));
            assertArrayEquals(new byte[]{0, 0, 0, 0}, buf8.asSlice(stride8 + 4, 4).toArray(ValueLayout.JAVA_BYTE));
            assertArrayEquals(new byte[]{55, 66, 77, (byte) 128}, buf8.asSlice(stride8 + 8, 4).toArray(ValueLayout.JAVA_BYTE));

            // Wide depths (10, 12, 16): fully opaque drops alpha; opaque prefix + dirty transparent zeroes only alpha == 0.
            for (int depth : new int[]{10, 12, 16}) {
                int max = (1 << depth) - 1;
                long stride16 = 2L * 8 + 2;
                MemorySegment opaqueBuf = arena.allocate(stride16 * 2, 2);
                for (int y = 0; y < 2; y++) {
                    for (int x = 0; x < 2; x++) {
                        long off = y * stride16 + x * 8L;
                        opaqueBuf.set(ValueLayout.JAVA_SHORT_UNALIGNED, off, (short) (max / 2));
                        opaqueBuf.set(ValueLayout.JAVA_SHORT_UNALIGNED, off + 2, (short) (max / 3));
                        opaqueBuf.set(ValueLayout.JAVA_SHORT_UNALIGNED, off + 4, (short) (max / 4));
                        opaqueBuf.set(ValueLayout.JAVA_SHORT_UNALIGNED, off + 6, (short) max);
                    }
                }
                PixelImage opaqueImg = new PixelImage(2, 2, depth, 1, 1, 1, 13, true, stride16, opaqueBuf, MemorySegment.NULL);
                assertFalse(Alpha.normalize(opaqueImg).hasAlpha(), "depth " + depth);

                // Mark pixel (1, 1) transparent with non-zero RGB and pixel (0, 1) semi-transparent.
                opaqueBuf.set(ValueLayout.JAVA_SHORT_UNALIGNED, stride16 + 6, (short) (max - 1));
                opaqueBuf.set(ValueLayout.JAVA_SHORT_UNALIGNED, stride16 + 8 + 6, (short) 0);
                PixelImage mixed = Alpha.normalize(opaqueImg);
                assertTrue(mixed.hasAlpha(), "depth " + depth);
                assertEquals((short) (max / 2), opaqueBuf.get(ValueLayout.JAVA_SHORT_UNALIGNED, stride16));
                assertEquals(0L, opaqueBuf.get(ValueLayout.JAVA_LONG_UNALIGNED, stride16 + 8));
            }
        }
    }

    @Test
    void detectsAllBinarySignaturesAndParsesLittleAndBigEndianWebpExif() {
        assertEquals(ImageFormat.TIFF, ImageFormat.detect(new byte[]{73, 73, 42, 0}));
        assertEquals(ImageFormat.TIFF, ImageFormat.detect(new byte[]{77, 77, 0, 42}));
        assertEquals(ImageFormat.TIFF, ImageFormat.detect(new byte[]{73, 73, 43, 0}));
        assertEquals(ImageFormat.TIFF, ImageFormat.detect(new byte[]{77, 77, 0, 43}));
        assertEquals(ImageFormat.JPEG_XL, ImageFormat.detect(new byte[]{(byte) 0xff, 0x0a}));
        assertEquals(ImageFormat.JPEG_XL, ImageFormat.detect(new byte[]{0, 0, 0, 12, 74, 88, 76, 32, 13, 10, (byte) 135, 10}));
        assertEquals(ImageFormat.JPEG_2000, ImageFormat.detect(new byte[]{0, 0, 0, 12, 106, 80, 32, 32, 13, 10, (byte) 135, 10}));
        assertEquals(ImageFormat.JPEG_2000, ImageFormat.detect(new byte[]{(byte) 0xff, 0x4f, (byte) 0xff, 0x51}));
        assertEquals(ImageFormat.EXR, ImageFormat.detect(new byte[]{0x76, 0x2f, 0x31, 1}));

        for (boolean littleEndian : new boolean[]{true, false}) {
            for (boolean withPrefix : new boolean[]{false, true}) {
                for (int type : new int[]{3, 4}) {
                    byte[] tiff = new byte[22];
                    ByteBuffer buf = ByteBuffer.wrap(tiff).order(littleEndian ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN);
                    tiff[0] = (byte) (littleEndian ? 'I' : 'M');
                    tiff[1] = tiff[0];
                    buf.putShort(2, (short) 42);
                    buf.putInt(4, 8);
                    buf.putShort(8, (short) 1);
                    buf.putShort(10, (short) 0x112);
                    buf.putShort(12, (short) type);
                    buf.putInt(14, 1);
                    if (type == 3) buf.putShort(18, (short) 6);
                    else buf.putInt(18, 6);

                    var exifPayload = new ByteArrayOutputStream();
                    if (withPrefix) exifPayload.writeBytes(new byte[]{'E', 'x', 'i', 'f', 0, 0});
                    exifPayload.writeBytes(tiff);
                    // Add one trailing byte to exercise odd-length RIFF chunk padding.
                    exifPayload.write(0);
                    byte[] chunk = exifPayload.toByteArray();

                    var webp = new ByteArrayOutputStream();
                    webp.writeBytes(new byte[]{'R', 'I', 'F', 'F', 0, 0, 0, 0, 'W', 'E', 'B', 'P'});
                    webp.writeBytes(new byte[]{'E', 'X', 'I', 'F'});
                    webp.writeBytes(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(chunk.length).array());
                    webp.writeBytes(chunk);
                    if ((chunk.length & 1) != 0) webp.write(0);

                    Metadata meta = Metadata.read(webp.toByteArray(), ImageFormat.WEBP, DecodeLimits.DEFAULT);
                    assertEquals(6, meta.orientation(), "le=" + littleEndian + " prefix=" + withPrefix + " type=" + type);
                }
            }
        }
    }
}
