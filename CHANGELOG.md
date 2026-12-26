# Changelog

## 0.11.1

* Skip IDCT scaling on lossless (SOF3) JPEGs so resizing cannot overflow the output buffer, and classify tables-only / corrupt-ICC JPEGs as `INVALID_INPUT`.
* Enforce `maxMetadataBytes` on oversized PNG `iCCP` chunks instead of letting libpng silently drop them.
* Detect alpha on WebP animated sub-rectangles and VP8X+VP8L frames.
* Decode untagged grayscale BMP and TIFF images as sRGB in `jdk-imageio` instead of linear `CS_GRAY`.
* Fix `DecodeLimits.checkDimensions` reason for `maxDecodedBytes`, `NativeLibrary` link error wrapping, `NativeMemory` fallback when native access is denied, and EXIF `Orientation=1` precedence.
* Preserve unbundled `@rpath` libraries when building with `--sanitize` on macOS.

## 0.11.0

* Artifacts no longer have Gradle capabilities for selecting a platform. Add the bundles
  of the platform instead, such as `no.beint.glimt:avif-macos-arm64`. See
  [Deployment](docs/deployment.md).
* Remove the `linux-x64-glibc` bundles. Glimt supports macOS ARM64 and Linux x64 musl.
* Run CI test suites and Maven Central publishing on Alpine Linux x64 musl (production target);
  `macos-26` CI builds the `macos-arm64` native bundles without duplicating Java test runs.
* Update `stb_image_resize2` to 2.52 and refresh `libyuv`.

## 0.10.3

* `convert(Path)` reads named pipes and devices as streams again. 0.10.2 lost their first byte and then blocked.
* The two async converters share one bounded executor implementation; their public API is unchanged.
* Native JARs no longer carry a redundant `Automatic-Module-Name` manifest entry next to their module descriptor.

## 0.10.2

* Cache synthesized CICP ICC profiles, hoist background blending, and add fast paths in the JPEGli native bridge; normalize alpha in one pass during native resize and move ImageMagick colour conversion outside the global MagickCore mutex.
* Read `convert(Path)` inputs directly into off-heap native memory via `FileChannel`, eliminate format-detection and metadata allocations, and tighten native FFM cleanup.
* Update libjpeg-turbo to 3.2.2 and ImageMagick to 7.1.2-38.

## 0.10.1

* Enforce `DecodeLimits.maxMetadataBytes` on JPEG EXIF payloads, including the six-byte identifier.
* Reduce allocations during format detection and metadata scans. Update ImageMagick to 7.1.2-37.

## 0.10.0

* Linux x64 musl resizing now requires AVX2.

## 0.9.0

* Target macOS 26 on Apple Silicon and Alpine 3.24 for Linux musl.

## 0.8.0

* Upgrade stb_image_resize2 from 2.18 to 2.51, including the upstream sRGB lookup fix.
  Rounding and RGB under transparent pixels can change. Regenerate byte-exact resize fixtures.

## 0.7.1

* Update libyuv for ARM64 clipping and pixel conversion fixes and JPEGli for colour quantization fixes.

## 0.7.0

* Add `ImageException.Reason`, options and limits helpers, and matching AVIF and JPEG builder methods.
* Embed JPEG ICC profiles for known SDR colour spaces. Fix WebP and HEIC profile handling.
* Fix 10/12-bit resize clipping, partial APNG frame alpha, repeated JPEG EXIF segments,
  ImageIO error handling and native cleanup on buffer transfer failure.

## 0.6.5

* Update dav1d to 1.5.5, zlib to 1.4, ImageMagick to 7.1.2-36, libjxl to 0.13.0
  and Brotli to 1.2.1. Refresh libyuv and JPEGli for conversion and Huffman fixes.

## 0.6.4

* Update libheif to 1.23.7 for memory safety and resource limits, and libjpeg-turbo
  to 3.2.1 for CVE-2026-75466 and decoding fixes.
* Update Little CMS to 2.20 for malformed profiles, libaom to 3.15.3 for encoder
  overflow, ImageMagick to 7.1.2-35 and Meson to 1.12.1.

## 0.6.3

* Treat invalid EXIF orientation values as unrotated. Honour valid LONG values
  and continue to reject truncated EXIF.

## 0.6.2

* Update libpng to 1.6.59 for CVE-2026-46675, libheif to 1.23.6, libde265 to
  1.1.3 and ImageMagick to 7.1.2-34.

## 0.6.1

* Apply sRGB profile detection to AVIF input so thumbnails resize in linear light.

## 0.6.0

* Replace sRGB-equivalent ICC profiles with CICP tags and normalize opaque and
  transparent pixels for lossy AVIF. Alpha quality defaults to 90. Set
  `alphaQuality(100)` for lossless alpha.
* Update libaom to 3.15.2, including the 3.15.0 security fixes.

## 0.5.4

* Speed up AVIF 4:4:4 conversion with libyuv. Reduce buffer copies in orientation,
  WebP, PNG and encoded output. Native builds require libjpeg-turbo SIMD.

## 0.5.3

* Require JDK 27.

## 0.5.2

* Speed up RGBA conversion for JDK image readers.

## 0.5.1

* Skip queued conversions whose futures have completed and release their input
  reservations on dequeue. Speed up EXIF transformations and native builds.

## 0.5.0

* Default to Linux x64 musl bundles. Select a [Gradle variant](docs/deployment.md)
  for macOS ARM64, glibc or all platforms.

## 0.4.1

* Update dav1d to 1.5.4. Document native access for executable JARs.

## 0.4.0

* Add JPEG output through `JpegConverter` and the optional `jpegli` module.

## 0.3.0

* Add JPEG decode target hints to the SPI and native ABI. Resize before
  applying orientation and avoid a native copy of encoded AVIF.

## 0.2.0

* Add optional alpha-aware resizing with `fitWithin` and `longestEdge`.

## 0.1.0

* Initial JDK 26 image-to-AVIF release.
