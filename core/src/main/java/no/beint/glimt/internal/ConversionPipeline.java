package no.beint.glimt.internal;

import java.io.IOException;
import java.io.InputStream;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.ServiceLoader;
import java.util.Set;
import no.beint.glimt.DecodeLimits;
import no.beint.glimt.FramePolicy;
import no.beint.glimt.ImageException;
import no.beint.glimt.ImageFormat;
import no.beint.glimt.ResizeOptions;
import no.beint.glimt.spi.DecodeTarget;
import no.beint.glimt.spi.ImageDecoder;
import no.beint.glimt.spi.ImageResizer;
import no.beint.glimt.spi.PixelImage;

/**
 * Shared decode, orientation and resize path for the public output converters.
 * @hidden
 */
public final class ConversionPipeline {
    private final DecodeLimits limits;
    private final FramePolicy framePolicy;
    private final ResizeOptions resizeOptions;
    private final Map<ImageFormat, ImageDecoder> decoders;
    private final ImageResizer resizer;
    private final boolean resizerNormalizesAlpha;

    public ConversionPipeline(DecodeLimits limits, FramePolicy framePolicy, ResizeOptions resizeOptions) {
        this.limits = Objects.requireNonNull(limits);
        this.framePolicy = Objects.requireNonNull(framePolicy);
        this.resizeOptions = resizeOptions;
        EnumMap<ImageFormat, ImageDecoder> selected = new EnumMap<>(ImageFormat.class);
        for (ImageDecoder decoder : ServiceLoader.load(ImageDecoder.class)) {
            for (ImageFormat format : decoder.formats()) {
                if (selected.putIfAbsent(format, decoder) != null) {
                    throw new IllegalStateException("Multiple decoders registered for " + format);
                }
            }
        }
        decoders = Map.copyOf(selected);
        var resizers = ServiceLoader.load(ImageResizer.class).stream().toList();
        if (resizers.size() > 1) throw new IllegalStateException("At most one image resizer may be installed");
        resizer = resizers.isEmpty() ? null : resizers.getFirst().get();
        if (resizeOptions != null && resizer == null) {
            throw new IllegalStateException("Resizing requires no.beint.glimt:resize");
        }
        resizerNormalizesAlpha = resizer != null &&
            "no.beint.glimt.resize.StbImageResizer".equals(resizer.getClass().getName());
    }

    public Set<ImageFormat> supportedFormats() { return decoders.keySet(); }
    public DecodeLimits limits() { return limits; }
    public Optional<ResizeOptions> resizeOptions() { return Optional.ofNullable(resizeOptions); }

    public <T> T convert(byte[] input, Encoder<T> encoder) {
        Objects.requireNonNull(input, "input");
        Objects.requireNonNull(encoder, "encoder");
        if (input.length < 1) {
            throw new ImageException(ImageException.Reason.INVALID_INPUT, "Input exceeds configured byte limit or is empty");
        }
        if (input.length > limits.maxInputBytes()) {
            throw new ImageException(ImageException.Reason.LIMITS_EXCEEDED, "Input exceeds configured byte limit or is empty");
        }
        ImageFormat format = Formats.detect(input);
        ImageDecoder decoder = requireDecoder(format);
        Metadata metadata = checkMetadata(Metadata.read(input, format, limits));
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment encoded = NativeMemory.allocateUninitialized(arena, input.length);
            MemorySegment.copy(input, 0, encoded, ValueLayout.JAVA_BYTE, 0, input.length);
            return decodeAndEncode(encoded, format, decoder, metadata, arena, encoder);
        }
    }

    public <T> T convert(Path input, Encoder<T> encoder) throws IOException {
        Objects.requireNonNull(input, "input");
        Objects.requireNonNull(encoder, "encoder");
        try (FileChannel channel = FileChannel.open(input, StandardOpenOption.READ)) {
            long size = channel.size();
            if (size > limits.maxInputBytes()) {
                throw new ImageException(ImageException.Reason.LIMITS_EXCEEDED, "Input exceeds configured byte limit or is empty");
            }
            if (size == 0) {
                // Regular empty files fail immediately; special files that report size 0 fall back to stream reading.
                ByteBuffer probe = ByteBuffer.allocate(1);
                if (channel.read(probe) <= 0) {
                    throw new ImageException(ImageException.Reason.INVALID_INPUT, "Input exceeds configured byte limit or is empty");
                }
                return convertViaStream(input, encoder);
            }
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment encoded = NativeMemory.allocateUninitialized(arena, size);
                ByteBuffer buffer = encoded.asByteBuffer();
                while (buffer.hasRemaining()) {
                    if (channel.read(buffer) < 0) break;
                }
                int total = buffer.position();
                if (total < 1) {
                    throw new ImageException(ImageException.Reason.INVALID_INPUT, "Input exceeds configured byte limit or is empty");
                }
                if (total == size) {
                    ByteBuffer extra = ByteBuffer.allocate(1);
                    if (channel.read(extra) > 0) {
                        if (size >= limits.maxInputBytes()) {
                            throw new ImageException(ImageException.Reason.LIMITS_EXCEEDED, "Input exceeds configured byte limit or is empty");
                        }
                        return convertViaStream(input, encoder);
                    }
                } else {
                    encoded = encoded.asSlice(0, total);
                }
                ImageFormat format = Formats.detect(encoded);
                ImageDecoder decoder = requireDecoder(format);
                Metadata metadata = checkMetadata(Metadata.read(encoded, format, limits));
                return decodeAndEncode(encoded, format, decoder, metadata, arena, encoder);
            }
        } catch (UnsupportedOperationException fallback) {
            return convertViaStream(input, encoder);
        }
    }

    private <T> T convertViaStream(Path input, Encoder<T> encoder) throws IOException {
        try (InputStream stream = Files.newInputStream(input)) {
            return convert(stream.readNBytes(Math.toIntExact(limits.maxInputBytes() + 1)), encoder);
        }
    }

    private ImageDecoder requireDecoder(ImageFormat format) {
        ImageDecoder decoder = decoders.get(format);
        if (decoder == null) {
            ImageException.Reason reason = format == ImageFormat.UNKNOWN
                ? ImageException.Reason.UNSUPPORTED_FORMAT
                : ImageException.Reason.MISSING_CODEC;
            throw new ImageException(reason, "No decoder installed for " + format + ". Supported: " + supportedFormats());
        }
        return decoder;
    }

    private Metadata checkMetadata(Metadata metadata) {
        if (metadata.frames() > 1 && framePolicy == FramePolicy.REJECT) {
            throw new ImageException(ImageException.Reason.MULTI_FRAME_REJECTED, "Multi-frame image requires FIRST_FRAME policy");
        }
        if (Thread.currentThread().isInterrupted()) {
            throw new ImageException(ImageException.Reason.CODEC_FAILURE, "Conversion interrupted before decoding");
        }
        return metadata;
    }

    private <T> T decodeAndEncode(MemorySegment encoded, ImageFormat format, ImageDecoder decoder,
                                  Metadata metadata, Arena arena, Encoder<T> encoder) {
        Dimensions planned = plannedDimensions(metadata);
        DecodeTarget target = decodeTarget(planned, metadata.orientation());
        PixelImage pixels = decoder.decode(encoded, format, limits, framePolicy, target, arena);
        limits.checkDimensions(pixels.width(), pixels.height(), pixels.depth() > 8 ? 8 : 4);
        int frames = Math.max(pixels.frames(), metadata.frames());
        if (frames > limits.maxFrames()) {
            throw new ImageException(ImageException.Reason.LIMITS_EXCEEDED, "Image frame count exceeds configured limit");
        }
        if (frames > 1 && framePolicy == FramePolicy.REJECT) {
            throw new ImageException(ImageException.Reason.MULTI_FRAME_REJECTED, "Image frame policy rejected input");
        }
        int orientation = pixels.orientation() != 1 ? pixels.orientation() : metadata.orientation();
        pixels = pixels.withMetadata(frames, orientation);
        boolean alphaNormalized;
        if (resizeOptions != null && orientation != 1) {
            if (planned == null) {
                planned = dimensions(orientation >= 5 ? pixels.height() : pixels.width(),
                    orientation >= 5 ? pixels.width() : pixels.height());
            }
            PixelImage resized = resize(pixels, rawDimensions(planned, orientation), arena);
            alphaNormalized = resized != pixels && resizerNormalizesAlpha;
            pixels = Orientation.apply(resized.withMetadata(frames, orientation), arena);
        } else {
            pixels = Orientation.apply(pixels, arena);
            PixelImage resized = resize(pixels, planned, arena);
            alphaNormalized = resized != pixels && resizerNormalizesAlpha;
            pixels = resized;
        }
        if (Thread.currentThread().isInterrupted()) throw new ImageException(ImageException.Reason.CODEC_FAILURE, "Conversion interrupted before encoding");
        return encoder.encode(pixels, frames, format, alphaNormalized, arena);
    }

    private PixelImage resize(PixelImage pixels, Dimensions planned, Arena arena) {
        if (resizeOptions == null) return pixels;
        Dimensions dimensions = planned == null ? dimensions(pixels.width(), pixels.height()) : planned;
        int width = dimensions.width(), height = dimensions.height();
        if (!resizeOptions.allowEnlargement() && (width > pixels.width() || height > pixels.height())) {
            throw new ImageException("Decoder downscaling undershot the requested resize target");
        }
        if (width == pixels.width() && height == pixels.height()) return pixels;
        if (Thread.currentThread().isInterrupted()) throw new ImageException("Conversion interrupted before resizing");
        return Objects.requireNonNull(resizer).resize(pixels, width, height, resizeOptions.filter(), limits, arena);
    }

    private Dimensions plannedDimensions(Metadata metadata) {
        if (resizeOptions == null || metadata.width() == 0) return null;
        boolean swapsAxes = metadata.orientation() >= 5;
        int width = swapsAxes ? metadata.height() : metadata.width();
        int height = swapsAxes ? metadata.width() : metadata.height();
        return dimensions(width, height);
    }

    private Dimensions dimensions(int sourceWidth, int sourceHeight) {
        double scale = Math.min((double) resizeOptions.maxWidth() / sourceWidth,
            (double) resizeOptions.maxHeight() / sourceHeight);
        if (!resizeOptions.allowEnlargement()) scale = Math.min(1.0, scale);
        int width = Math.max(1, Math.min(resizeOptions.maxWidth(), (int) Math.round(sourceWidth * scale)));
        int height = Math.max(1, Math.min(resizeOptions.maxHeight(), (int) Math.round(sourceHeight * scale)));
        return new Dimensions(width, height);
    }

    private static DecodeTarget decodeTarget(Dimensions planned, int orientation) {
        if (planned == null) return DecodeTarget.NONE;
        Dimensions raw = rawDimensions(planned, orientation);
        return new DecodeTarget(raw.width(), raw.height());
    }

    private static Dimensions rawDimensions(Dimensions oriented, int orientation) {
        return orientation >= 5 ? new Dimensions(oriented.height(), oriented.width()) : oriented;
    }

    private record Dimensions(int width, int height) {}

    /** @hidden */
    @FunctionalInterface
    public interface Encoder<T> {
        T encode(PixelImage pixels, int sourceFrames, ImageFormat sourceFormat, boolean alphaNormalized, Arena arena);
    }
}
