# Build, test and publish Glimt

Applications use [published bundles](deployment.md). Build codecs locally
when developing Glimt.

## Build and test

Install JDK 27, [Smie](https://github.com/beint-no/smie), Python 3.15, uv, C/C++ compilers, CMake, Ninja, pkg-config,
Make and patch. Add NASM on x86-64, patchelf and Perl on Linux, or the
Command Line Tools on macOS. The build script pins Meson through uv.

```sh
uv run --script native/build.py
uv run --script tools/placeholder-bundles.py
smie check
uv run --script tools/runtime-smoke.py
```

Build on the target platform. On Alpine Linux, `native/build.py` defaults to
`linux-x64-musl` (`macos-arm64` on macOS). `native/Dockerfile.musl` does the
whole musl build and test. Use `--codecs avif,jpeg,png,resize` for a partial build.
The full test suite needs all codecs for the host.

`placeholder-bundles.py` creates empty folders for the platforms that are not
built here. Smie runs the image corpus, conversion and API tests. The smoke test runs
a small bundle on the classpath and module path with only `java.base`.
[AVIF compression and timing measurements](benchmarks.md) are separate.

To exercise the native bridges and codecs under ASan and UBSan on Linux, run
the instrumented build and harness together.

```sh
CC=clang CXX=clang++ uv run --script native/build.py --sanitize
CC=clang CXX=clang++ uv run --script native/sanitize.py
```

## Maintaining codecs

* The C ABI in [glimt.h](../native/src/glimt.h) isolates Java from upstream
  struct layouts. `NativeCodec` uses FFM and scoped arenas to release native
  buffers. Both output converters share `ConversionPipeline`. JPEG decoding
  can downscale to cover the target before the exact resize. Rotated inputs
  resize on the source axes to keep the orientation copy small.
* [sources.json](../native/sources.json) pins archives and [patches](../native/patches/README.md).
  Gitiles archives use a canonical tree hash because timestamps vary. Sources
  and build trees live in `native/.work`, bundles in `native/dist/<platform>/<codec>`.
  A build tree is reused until a source or patch it is built from changes.
* The weekly upstream check tracks tagged releases. Run
  `uv run --script native/upstream.py --update --only png,heif` to update
  selected pins and checksums. Review commit-pinned dependencies manually,
  including JPEGli and its matching Highway and libjpeg-turbo revisions.

## Publish

1. Update the version in `smie.toml`, the README, the deployment
   examples and the changelog.
2. Check the release PR's Verify run for both native builds, the Alpine musl
   test suite and clean container, and sanitizers. For local release verification, run
   `uv run --script native/build.py --fetch-sources` followed by
   `uv run --script tools/collect-native-release.py <verify-run-id>`.
   Collection checks the workflow revision, sanitizer result and ZIP digests,
   then runs `tools/verify-release.py` over all 18 bundles and their sources.
3. Keep the archives and collected ZIPs under `native/.work` through publication.
   Run `smie bundle` and the runtime smoke test above. Inspect the JARs, POMs
   and [notices](native-licenses.md) before merging.
4. Fast-forward `main` and push `v<version>` at the merged commit. The
   [publish workflow](../.github/workflows/publish.yml) waits for the tagged
   commit's Verify run, fetches sources, collects bundles, signs and publishes
   to Maven Central. For a tagged commit, `smie publish` also runs
   `tools/verify-release.py`, so incomplete bundles are never published.
5. Resolve the published artifacts from Central in a clean consumer and run
   conversions before updating downstream applications.

For Java-only testing, dispatch Verify with `native_run` set to a successful
native run. This checks for unchanged native inputs and reruns Java and
runtime tests. Tag publication still requires a successful push run on `main`.
