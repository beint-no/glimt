# Native source patches

Keep a patch only while a test or benchmark demonstrates a problem in the
pinned upstream source. Record its checksum in [sources.json](../sources.json),
include it in the affected source JAR and run the native test matrix.

* [libheif](heif/0001-memory-reader-empty-read.patch) handles empty reads
  and checks the remaining length without overflowing the end position.
* [libavif](avif/0001-libyuv-full-range-yuv444.patch) uses libyuv's
  `ARGBToJ444` for 8-bit full-range RGBA to 4:4:4 conversion, avoiding the
  scalar float loop on Glimt's default AVIF path.

Remove a patch when the pinned upstream release includes the fix and the
unpatched build passes the sanitizer and platform checks.
