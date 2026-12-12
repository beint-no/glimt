# Glimt

Convert images to AVIF on JDK 27. Glimt bundles native codecs and calls them
through the Java Foreign Function & Memory API. It needs no installed image
tools, runtime downloads or third-party Java libraries.

[Javadocs](https://javadoc.io/doc/no.beint.glimt/core/latest/index.html) ·
[Maven Central](https://central.sonatype.com/namespace/no.beint.glimt) ·
[Changelog](CHANGELOG.md)

## Quick start

The default bundle targets **Linux x64 musl**. For macOS ARM64, Linux x64
glibc or a portable build, [select a platform](docs/deployment.md).

```kotlin
dependencies {
    implementation("no.beint.glimt:all:0.10.1")
}
```

Run with `--enable-native-access=ALL-UNNAMED` on the classpath or
`--enable-native-access=no.beint.glimt` on the module path.

```java
import no.beint.glimt.ImageConverter;
import java.nio.file.Path;

var images = ImageConverter.builder().longestEdge(1280).build();
images.convert(Path.of("photo.jpg"), Path.of("photo.avif"));
```

Reuse the thread-safe converter. For byte arrays, `images.toAvif(input)`
returns encoded bytes. Use `images.convert(input)` for dimensions, source
format, frame count and `writeTo(outputStream)`. Glimt detects formats from
the bytes. Check `ImageException.reason()` to distinguish invalid input,
missing codecs and exceeded limits.

## Smaller AVIF files

Resize to the display size first. `longestEdge` and `fitWithin` respect
orientation and aspect ratio, without cropping or enlarging by default.
Use `ImageConverter.create()` to keep the original dimensions.

| Setting | Default | When to change it |
| --- | --- | --- |
| `quality` | 75 | Lower it while checking that fine detail and text stay clear. |
| `effort` | 4 | Raise it for images served many times if extra encode time is acceptable. The range is 0–10. |
| `chroma` | 4:4:4 | Test 4:2:0 at matched visual quality. It can cost more bytes on product photos. |
| `alphaQuality` | 90 | Check cut-out edges on light and dark backgrounds. Use 100 for exact alpha. |
| `threads` | 1 | Budget codec threads across all concurrent conversions. |

[Measure compression and throughput](docs/benchmarks.md) on representative
images before changing defaults.

## Formats and modules

Use `all` or [select individual modules](docs/deployment.md). Keep all Glimt
dependencies on the same version. Set up the decoders for your input formats
and include `resize` when setting bounds.

| Module | Support |
| --- | --- |
| `avif` | AVIF input and output, alpha, 8/10/12-bit, grids and orientation |
| `jpeg` | JPEG input, including progressive, grayscale and CMYK/YCCK |
| `png` | PNG and APNG, palette, interlace, 8/16-bit and full-range CICP |
| `webp` | Lossy, lossless and animated WebP |
| `heic` | HEVC images in HEIC/HEIF |
| `jxl` | JPEG XL input with integer samples through 16 bits |
| `jdk-imageio` | GIF, BMP, TIFF and WBMP via JDK readers, 8-bit sRGB, requires `java.desktop` |
| `extra` | RGB/gray PSD and PSB composites, PNM/PAM, ICO and TGA |
| `resize` | Alpha-aware resizing, linear light for 8-bit sRGB, Mitchell filtering by default |
| `jpegli` | Standard JPEG output via `JpegConverter.create().toJpeg(input)`, with a white background by default |

AVIF uses strict validation and excludes minimized `mif3` containers and
grids that share colour and alpha tiles. Glimt does not read SVG, PDF,
RAW camera files, JPEG 2000 or OpenEXR.

## What survives conversion

* Glimt applies orientation and strips EXIF, GPS and XMP. It treats untagged
  images as sRGB, replaces sRGB-equivalent profiles with colour tags and
  retains other RGB profiles. Gray ICC and CMYK JPEG profiles convert to sRGB.
* Lossy AVIF drops fully opaque alpha and clears colour under fully transparent
  pixels. AVIF supports up to 12 bits per channel. Lossless mode requires
  unchanged depth and 4:4:4 and preserves the samples passed to the encoder.
* Multi-frame inputs are rejected by default. Opt into `.frames(FramePolicy.FIRST_FRAME)`
  to keep only the first displayed frame or primary image. Keep originals
  when you need auxiliary images, gain maps or HDR mastering metadata.

## Resource limits

`DecodeLimits.DEFAULT` allows 64 MiB of input, 40 million pixels, 32,768 pixels
per axis, a 320 MiB decoded buffer, 4 MiB per supported metadata chunk and
1,000 frames. Output defaults to a 64 MiB limit. Native codecs run in-process
and need additional workspace. Limit concurrency and process memory accordingly.

```java
try (var async = images.async(2, 6, 150L << 20)) {
    var result = async.convert(input).get();
    result.writeTo(outputStream);
}
```

Share one async converter across requests. This example bounds work to two
workers, six queued tasks and 150 MiB of input snapshots. Excess work fails
with `RejectedExecutionException`. Cancelled or timed-out queued tasks release
their bytes when dequeued. Active native work runs to completion. Call
`close()` at shutdown, outside worker callbacks, to drain admitted work.

## Maintainers

[Build, test and publish](docs/native-build.md) ·
[Native licenses and HEIC replacement](docs/native-licenses.md) ·
[Apache-2.0 license](LICENSE)
