package no.beint.glimt.test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.zip.CRC32;
import no.beint.glimt.*;
import no.beint.glimt.internal.Metadata;
import no.beint.glimt.internal.NativeLibrary;
import no.beint.glimt.internal.Orientation;
import no.beint.glimt.spi.NativeBundle;
import no.beint.glimt.spi.NativeResizer;
import no.beint.glimt.spi.PixelImage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class CoreContractTest {
    @TempDir Path temporary;

    private static byte[] fixture(String name) throws Exception {
        try (var stream = CoreContractTest.class.getResourceAsStream("/corpus/" + name)) {
            assertNotNull(stream, name);
            return stream.readAllBytes();
        }
    }

    @Test
    void decodeLimitsMaxDecodedBytesReportsLimitsExceeded() throws Exception {
        var byteLimits = DecodeLimits.DEFAULT.withMaxDecodedBytes(4);
        var direct = assertThrows(ImageException.class, () -> byteLimits.checkDimensions(10, 10, 4));
        assertEquals(ImageException.Reason.LIMITS_EXCEEDED, direct.reason());

        var converter = ImageConverter.builder().effort(0).limits(byteLimits).build();
        for (String name : List.of("rgba.gif", "rgb.bmp")) {
            var error = assertThrows(ImageException.class, () -> converter.convert(fixture(name)), name);
            assertEquals(ImageException.Reason.LIMITS_EXCEEDED, error.reason(), name + ": " + error.getMessage());
        }

        try (Arena arena = Arena.ofConfined()) {
            MemorySegment pixels = arena.allocate(4, 4).fill((byte) 0xff);
            PixelImage input = new PixelImage(1, 1, 8, 1, 1, 1, 13, false, 4, pixels, MemorySegment.NULL);
            var resizeErr = assertThrows(ImageException.class, () -> NativeResizer.of("resize")
                .resize(input, 4, 4, ResizeFilter.MITCHELL, byteLimits, arena));
            assertEquals(ImageException.Reason.LIMITS_EXCEEDED, resizeErr.reason());
        }

        var dimLimits = DecodeLimits.DEFAULT.withMaxDimension(5);
        var dimErr = assertThrows(ImageException.class, () -> dimLimits.checkDimensions(10, 4, 4));
        assertEquals(ImageException.Reason.DIMENSIONS_EXCEEDED, dimErr.reason());
        assertEquals("Image dimensions exceed configured limits: 10x4", dimErr.getMessage());
    }

    @Test
    void nativeLibraryWrapsOverrideLinkFailureAsMissingCodecImageException() throws Exception {
        String suffix = System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("mac") ? ".dylib" : ".so";
        byte[] invalidBinary = "not a native shared library".getBytes(StandardCharsets.UTF_8);

        Path badOverride = temporary.resolve("libglimt_bad_override" + suffix);
        Files.write(badOverride, invalidBinary);
        String overrideKey = "glimt.native.test_bad_override";
        System.setProperty(overrideKey, badOverride.toString());
        try {
            var error = assertThrows(ImageException.class, () -> NativeLibrary.load("test_bad_override"));
            assertEquals(ImageException.Reason.MISSING_CODEC, error.reason());
        } finally {
            System.clearProperty(overrideKey);
        }
    }

    @Test
    void nativeLibraryWrapsBundledLinkFailureAsMissingCodecImageException() throws Exception {
        String suffix = System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("mac") ? ".dylib" : ".so";
        byte[] invalidBinary = "not a native shared library".getBytes(StandardCharsets.UTF_8);

        String filename = "libglimt_test_bad_bundle" + suffix;
        String sha256 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(invalidBinary));
        FailingNativeBundle.platform = NativeLibrary.platform();
        FailingNativeBundle.filename = filename;
        FailingNativeBundle.manifest = (filename + "=" + sha256 + "\n").getBytes(StandardCharsets.UTF_8);
        FailingNativeBundle.binary = invalidBinary;

        Path service = temporary.resolve("bundle-service");
        Files.writeString(service, FailingNativeBundle.class.getName() + "\n");
        Path cacheDir = temporary.resolve("native-cache");
        Files.createDirectories(cacheDir);
        String previousCache = System.getProperty("glimt.native.cache");
        ClassLoader original = Thread.currentThread().getContextClassLoader();
        System.setProperty("glimt.native.cache", cacheDir.toString());
        try (var loader = new URLClassLoader(new URL[0], original) {
            @Override public Enumeration<URL> getResources(String name) throws IOException {
                return name.equals("META-INF/services/" + NativeBundle.class.getName())
                    ? Collections.enumeration(List.of(service.toUri().toURL())) : super.getResources(name);
            }
        }) {
            Thread.currentThread().setContextClassLoader(loader);
            var error = assertThrows(ImageException.class, () -> NativeLibrary.load("test_bad_bundle"));
            assertEquals(ImageException.Reason.MISSING_CODEC, error.reason());
            assertTrue(error.getMessage().contains("Cannot link bundled"), error.getMessage());
            try (var entries = Files.list(cacheDir)) {
                assertEquals(List.of(), entries.toList(), "Failed native extraction must be deleted");
            }
        } finally {
            Thread.currentThread().setContextClassLoader(original);
            if (previousCache == null) System.clearProperty("glimt.native.cache");
            else System.setProperty("glimt.native.cache", previousCache);
        }
    }

    @Test
    void deniedNativeAccessReportsMissingCodecWithoutPoisoningNativeMemory() throws Exception {
        Path javaBin = Path.of(System.getProperty("java.home"), "bin", "java");
        Path jpegFile = temporary.resolve("baseline.jpg");
        Files.write(jpegFile, fixture("baseline.jpg"));
        Process process = new ProcessBuilder(
            javaBin.toString(),
            "-Xmx128m",
            "-Djava.awt.headless=true",
            "--illegal-native-access=deny",
            "-cp", System.getProperty("java.class.path"),
            DeniedNativeAccessProbe.class.getName(),
            jpegFile.toString()
        ).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(process.waitFor(30, TimeUnit.SECONDS), "Probe timed out:\n" + output);
        assertEquals(0, process.exitValue(), "Probe failed:\n" + output);
    }

    @Test
    void preservesExplicitOrientationOneWhenLaterExifSegmentDiffers() throws Exception {
        byte[] source = fixture("orientation-6.jpg");
        byte[] exifOrientation1 = tiffWithOrientation(1);
        byte[] exifNoOrientation = {
            'I', 'I', 42, 0, 8, 0, 0, 0,
            0, 0 // 0 IFD0 entries
        };

        // Prepend an APP1 Exif\0\0 segment with explicit Orientation=1 before orientation-6.jpg's APP1.
        byte[] jpegExplicit1Then6 = prependJpegApp1Exif(source, exifOrientation1);
        assertEquals(1, Metadata.read(jpegExplicit1Then6, ImageFormat.JPEG, DecodeLimits.DEFAULT).orientation());
        var converted = ImageConverter.builder().effort(0).build().convert(jpegExplicit1Then6);
        assertEquals(97, converted.width());
        assertEquals(73, converted.height());

        // Prepending an EXIF segment without an orientation tag still lets the later EXIF orientation apply.
        byte[] jpegAbsentThen6 = prependJpegApp1Exif(source, exifNoOrientation);
        assertEquals(6, Metadata.read(jpegAbsentThen6, ImageFormat.JPEG, DecodeLimits.DEFAULT).orientation());

        // PNG with two eXIf chunks: explicit Orientation=1 followed by Orientation=6 keeps 1.
        byte[] pngExplicit1Then6 = pngWithExifChunks(exifOrientation1, tiffWithOrientation(6));
        assertEquals(1, Metadata.read(pngExplicit1Then6, ImageFormat.PNG, DecodeLimits.DEFAULT).orientation());

        // WebP with two EXIF chunks: explicit Orientation=1 followed by Orientation=6 keeps 1.
        byte[] webpExplicit1Then6 = webpWithExifChunks(exifOrientation1, tiffWithOrientation(6));
        assertEquals(1, Metadata.read(webpExplicit1Then6, ImageFormat.WEBP, DecodeLimits.DEFAULT).orientation());
    }

    private static byte[] tiffWithOrientation(int orientation) {
        byte[] tiff = new byte[22];
        ByteBuffer buf = ByteBuffer.wrap(tiff).order(ByteOrder.LITTLE_ENDIAN);
        tiff[0] = 'I';
        tiff[1] = 'I';
        buf.putShort(2, (short) 42);
        buf.putInt(4, 8);
        buf.putShort(8, (short) 1);
        buf.putShort(10, (short) 0x112);
        buf.putShort(12, (short) 3);
        buf.putInt(14, 1);
        buf.putShort(18, (short) orientation);
        return tiff;
    }

    private static byte[] prependJpegApp1Exif(byte[] jpeg, byte[] tiffPayload) {
        var out = new ByteArrayOutputStream(jpeg.length + 10 + tiffPayload.length);
        out.write(jpeg, 0, 2); // SOI
        out.write(0xff);
        out.write(0xe1);
        int segLength = 2 + 6 + tiffPayload.length;
        out.write((segLength >>> 8) & 0xff);
        out.write(segLength & 0xff);
        out.writeBytes(new byte[]{'E', 'x', 'i', 'f', 0, 0});
        out.writeBytes(tiffPayload);
        out.write(jpeg, 2, jpeg.length - 2);
        return out.toByteArray();
    }

    private static byte[] pngWithExifChunks(byte[]... exifPayloads) {
        var out = new ByteArrayOutputStream();
        out.writeBytes(new byte[]{(byte) 137, 80, 78, 71, 13, 10, 26, 10});
        for (byte[] payload : exifPayloads) {
            byte[] type = "eXIf".getBytes(StandardCharsets.ISO_8859_1);
            var crc = new CRC32();
            crc.update(type);
            crc.update(payload);
            out.writeBytes(ByteBuffer.allocate(4).putInt(payload.length).array());
            out.writeBytes(type);
            out.writeBytes(payload);
            out.writeBytes(ByteBuffer.allocate(4).putInt((int) crc.getValue()).array());
        }
        return out.toByteArray();
    }

    private static byte[] webpWithExifChunks(byte[]... exifPayloads) {
        var out = new ByteArrayOutputStream();
        out.writeBytes(new byte[]{'R', 'I', 'F', 'F', 0, 0, 0, 0, 'W', 'E', 'B', 'P'});
        for (byte[] payload : exifPayloads) {
            out.writeBytes("EXIF".getBytes(StandardCharsets.ISO_8859_1));
            out.writeBytes(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(payload.length).array());
            out.writeBytes(payload);
            if ((payload.length & 1) != 0) out.write(0);
        }
        return out.toByteArray();
    }

    public static final class FailingNativeBundle implements NativeBundle {
        static String platform, filename;
        static byte[] manifest, binary;
        public FailingNativeBundle() {}
        @Override public String codec() { return "test_bad_bundle"; }
        @Override public String platform() { return platform; }
        @Override public InputStream open(String name) {
            if ("manifest.properties".equals(name)) return new ByteArrayInputStream(manifest);
            if (filename.equals(name)) return new ByteArrayInputStream(binary);
            return null;
        }
    }

    public static final class DeniedNativeAccessProbe {
        public static void main(String[] args) throws Exception {
            Path jpegPath = Path.of(args[0]);
            byte[] jpegBytes = Files.readAllBytes(jpegPath);
            var converter = ImageConverter.builder().effort(0).build();
            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    converter.convert(jpegBytes);
                    throw new AssertionError("Expected ImageException on byte[] attempt " + attempt);
                } catch (ImageException error) {
                    if (error.reason() != ImageException.Reason.MISSING_CODEC ||
                        !error.getMessage().contains("Enable native access")) {
                        throw new AssertionError("Unexpected ImageException: " + error.reason() + " " + error.getMessage(), error);
                    }
                }
            }
            try {
                converter.convert(jpegPath);
                throw new AssertionError("Expected ImageException on Path conversion");
            } catch (ImageException error) {
                if (error.reason() != ImageException.Reason.MISSING_CODEC ||
                    !error.getMessage().contains("Enable native access")) {
                    throw new AssertionError("Unexpected Path ImageException: " + error.reason() + " " + error.getMessage(), error);
                }
            }
            // Pure-Java orientation path should work without crashing when native access is denied.
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment pixels = arena.allocate(8, 8);
                pixels.set(ValueLayout.JAVA_INT, 0, 0xff010203);
                pixels.set(ValueLayout.JAVA_INT, 4, 0xff040506);
                PixelImage rotated = Orientation.apply(
                    new PixelImage(2, 1, 8, 1, 6, 1, 13, false, 8, pixels, MemorySegment.NULL), arena);
                if (rotated.width() != 1 || rotated.height() != 2) {
                    throw new AssertionError("Unexpected oriented dimensions: " + rotated.width() + "x" + rotated.height());
                }
            }
        }
    }
}
