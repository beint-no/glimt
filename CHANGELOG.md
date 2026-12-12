# Changelog

## 0.10.1

* Enforce `DecodeLimits.maxMetadataBytes` on JPEG EXIF payloads before reading orientation, including the six-byte EXIF identifier. Default limits are unchanged.
* Avoid allocating a byte array for each text signature comparison during format detection and metadata scans.
* Update ImageMagick in the optional `extra` bundle to 7.1.2-37.

## 0.10.0

* Use AVX2 in the Linux x64 musl resize library. On AX42, resizing a 1920 × 1440 sRGB image to 320, 960 or 1280 pixels took 4–15% less time in the native resize step.

## 0.9.0

* Build Apple Silicon libraries on macOS 26 with a macOS 26 deployment target. Build the Linux musl libraries on Alpine 3.24 and verify them in the BellSoft runtime used on AX42. The JVM smoke test compiles for JDK 27.

## 0.8.0

* Upgrade stb_image_resize2 from 2.18 to 2.51 in its maintained upstream repository. The new resize implementation changes rounding and can change RGB values under fully transparent pixels. Regenerate byte-for-byte resize fixtures when adopting this release.
* Use the upstream sRGB table indexing fix in place of the local patch.

## 0.7.1

* Update libyuv for ARM64 clipping and pixel conversion fixes, and JPEGli for its color quantization fixes.

## 0.7.0

* Synthesize and embed standard RGB ICC profiles via Little CMS in JPEGli for known SDR CICP colour spaces without an embedded ICC profile (Display P3, BT.709, BT.2020).
* Fix WebP Gray-ICC handling so colour transformation runs after pixel decoding rather than on uninitialized memory.
* Route HEIC ICC profiles through the shared colour path so sRGB profiles collapse for linear-light resizing and Gray ICC profiles decode cleanly.
* Clamp 10-bit and 12-bit resized samples to `(1 << depth) - 1` after negative-lobe filters (`MITCHELL`, `CATMULLROM`).
* Mark sub-rectangle first APNG frames composited onto a transparent canvas as having alpha, wrap malformed JDK ImageIO runtime exceptions as `ImageException`, free native memory on `reinterpret` failure, and preserve EXIF orientation when a later APP1 segment omits tag `0x112`.
* Add structured `ImageException.Reason` classification and unify native/Java dimension-limit error wording across all codecs.
* Add `with*` helpers on `DecodeLimits` and `AvifOptions`, and `ImageConverter.Builder` parity with `JpegConverter.Builder`.

## 0.6.5

* Update dav1d to 1.5.5 for AVIF decoding fixes and x86 and ARM optimizations.
  Refresh libyuv for colour conversion fixes and JPEGli for Huffman table initialization.
* Update zlib to 1.4 and ImageMagick to 7.1.2-36 for upstream correctness
  and security fixes.
* Update libjxl to 0.13.0 and its pinned Brotli dependency to 1.2.1 for
  decoder fixes.

## 0.6.4

* Update libheif to 1.23.7, a security release fixing fourteen high-rated
  issues, among them a use-after-free when grid tiles decode in parallel and
  CPU exhaustion through crafted derived images, coded pictures and
  transformations. Decoding now refuses such files as a security limit.
* Update libjpeg-turbo to 3.2.1, which fixes CVE-2026-75466, buffer overruns
  in rarely used decompression paths and wrong scanline skipping with
  non-fancy upsampling.
* Update Little CMS to 2.20 (fixes a possible crash with malformed profiles),
  libaom to 3.15.3 (encoder integer overflow), ImageMagick to 7.1.2-35 and the
  Meson build tool to 1.12.1.

## 0.6.3

* Read a malformed EXIF orientation as unrotated instead of failing the image.
  Phones and scanners write orientation 0, or store the tag as a LONG; browsers
  and libjpeg show those files unrotated. ReAI had receipt photos and a Shopify
  product image that could not be converted because of it. A valid value in a
  LONG tag is still applied, and truncated EXIF is still rejected.

## 0.6.2

* Update libpng to 1.6.59 for CVE-2026-46675, a use-after-free of zlib input in
  `png_read_end` after incomplete zTXt, iTXt or iCCP decompression.
* Update libheif to 1.23.6, libde265 to 1.1.3 and ImageMagick to 7.1.2-34.
* Check tag-pinned native sources against upstream weekly. Dependabot cannot read
  `native/sources.json`; `native/upstream.py` reports newer releases and
  `--update` rewrites the pins and checksums.

## 0.6.1

* Give AVIF input the same colour handling as every other decoder. 0.6.0
  collapsed sRGB profiles everywhere else, so an AVIF re-encode kept its profile
  and its unspecified transfer characteristic and still resized in gamma space.
  That is the path a thumbnail pipeline uses most.

## 0.6.0

* Tag CICP sRGB instead of carrying an embedded profile that renders as sRGB.
  Every encoded image loses 0.4-0.6 kB, which is about 2.5% of a 320 px
  rendition, the resizer sees the transfer function and interpolates in linear
  light instead of gamma space, and decoders that ignore ICC profiles no longer
  get unspecified colour. WebP now shares the JPEG and PNG colour path.
* Drop a fully opaque alpha channel and flatten the colour under fully
  transparent pixels for every AVIF conversion, not only for resized images.
  Lossless conversions keep their samples.
* Default alpha quality is 90 rather than lossless. On cut-out product
  photographs lossless alpha costs about a fifth of the whole file, for an alpha
  error of at most 4/255.
* Update libaom to 3.15.2, which is 0.6-3.8% smaller at equal SSIMULACRA2 and
  carries the 3.15.0 security fixes.

## 0.5.4

* Route 8-bit full-range RGBA to 4:4:4 AVIF colour conversion through libyuv
  with a pinned libavif patch; about 8.5 ms less per 1.92-megapixel encode.
* Orient pixels into uninitialized native memory instead of a zero-filled arena
  buffer; EXIF flips and rotations take 14–41% less time.
* Decode still WebP images directly into the pixel buffer, skip the PNG buffer
  clear for non-interlaced images and return `toAvif`/`toJpeg` output without a
  second copy.
* Require libjpeg-turbo SIMD at native configure time and document the third
  performance pass with raw measurements.

## 0.5.3

* Build with a JDK 27 toolchain and publish `--release 27` artifacts; consumers need JDK 27.
* Publish releases from the tag-triggered GitHub workflow.

## 0.5.2

* Pack JDK-decoded RGBA pixels into one memory store, preserving channel bytes,
  transparency and GIF canvas offsets.
* Add complete JDK fallback decode benchmarks and byte-level regression coverage
  for BMP, TIFF, GIF and WBMP.

## 0.5.1

* Skip cancelled or otherwise completed queued JPEG/AVIF conversions before
  decoding, releasing their input reservation when dequeued.
* Speed up EXIF transforms with whole-pixel copies, bulk vertical flips and
  tiled rotations, preserving samples, alpha, metadata and padded-row support.
* Avoid repeated source verification and Little CMS builds within one native
  build, stream canonical source hashes, and remove discarded sanitizer compiles.
* Add cancellation, orientation and source-hash regression tests, orientation
  benchmarks and a performance audit with raw before/after measurements.
* Select the downloaded platform explicitly when testing reused native bundles,
  including glibc hosts that also have a musl loader installed.

## 0.5.0

* Make Linux x64 musl, ReAI's production runtime, the zero-configuration native
  bundle for every codec instead of shipping all supported platforms by default.
* Publish explicit Gradle variants for macOS ARM64, Linux x64 glibc and portable
  all-platform artifacts, replacing consumer-side exclusions and JAR-name filters.
* Verify default, platform-specific and portable dependency graphs and run Glimt's
  own tests against the native variant selected for the build host.

## 0.4.1

* Clarify that bundled native artifacts automatically handle supported macOS,
  glibc and musl runtimes; move platform trimming into an advanced deployment
  guide and mark repository Dockerfiles as maintainer-only verification assets.
* Document the executable-JAR native-access manifest, allowing classpath
  applications to avoid a separate JVM launcher argument.
* Preserve the glibc 2.35 build floor while testing release binaries in clean
  Ubuntu 22.04 and Ubuntu 26.04 runtime images.
* Add a responsive GitHub Pages product and documentation site, plus automated
  checks for stale consumer coordinates and broken local documentation links.
* Update GitHub Actions to their current major releases, add Dependabot coverage
  for build tooling and Docker images, and move the sanitizer gate to Ubuntu 24.04.
* Update the bundled dav1d AV1 decoder from 1.5.3 to 1.5.4.
* Document the narrow sanitizer-derived native patches and why third-party
  license texts must remain in the artifacts that redistribute those components.

## 0.4.0

* Add the optional JPEGli output module with a reusable `JpegConverter`,
  immutable `JpegOptions` and bounded asynchronous conversion.
* Support quality, 4:2:0/4:4:4 chroma, progressive scans, adaptive
  quantization, transparency backgrounds, ICC profiles and 8/10/12/16-bit
  decoded input.
* Share decode, orientation, target-aware JPEG downscaling and resize behavior
  between the AVIF and JPEG output pipelines.
* Pin JPEGli and its exact Highway/libjpeg source revisions, package the encoder
  in platform-specific native modules and enforce the existing release
  provenance, license, clean-runtime and sanitizer gates.
* Strip symbol and debug tables from release-native bundles while retaining
  instrumented symbols in the separate sanitizer build.
* Add cross-format JPEG interoperability, option, limit, alpha, colour,
  concurrency and recovery tests plus real-photo JMH coverage.
* Document quality-matched experiments on receipt/document and product-photo
  workloads, including why existing lossy JPEGs should not be re-encoded.

## 0.3.0

* Decode large JPEG uploads at the smallest libjpeg-turbo scaling factor that
  still covers the requested output, then apply the exact high-quality resize.
* Resize pixels on their raw axes before materializing EXIF orientation, while
  preserving the same user-visible bounds and high visual equivalence.
* Transfer libavif's final encoded allocation directly to the FFM bridge owner,
  removing a native allocation and full output copy.
* Extend the decoder SPI and native ABI with backwards-compatible target hints;
  Java 0.3 accepts native ABI 1 through 3.
* Add real-photograph decode and conversion benchmarks, encoder thread/chroma
  matrices, alpha resizing, orientation ordering, concurrent throughput, managed
  allocation profiling, and an executable benchmark smoke task.
* Add quality and bounded-memory regression tests for scaled JPEG decoding and
  every EXIF orientation.
* Retry transient, rate-limit, and server failures while fetching pinned native
  sources, using an atomic archive replacement for reliable release builds.
* Avoid duplicate full native builds for feature-branch push and pull-request
  events, and cancel stale verification when a branch advances.

## 0.2.0

* Add the optional `resize` module and `fitWithin`/`longestEdge` conversion API.
* Preserve aspect ratio, apply orientation before sizing, and avoid enlargement by default.
* Add alpha-aware, linear-light filtering for 8-bit sRGB pixels and native
  16-bit sample filtering for 10/12/16-bit decode paths.
* Add an opaque fast path and omit unnecessary AVIF alpha data for opaque sources.
* Add resize correctness, cross-codec, sanitizer and JMH benchmark coverage.

## 0.1.0

* Initial modular JDK 26 FFM image-to-AVIF release.
