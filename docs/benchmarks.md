# Measuring AVIF compression

Compare the bytes needed for the same visible result at the intended display
size. A single encoder quality number can produce very different results
across images.

1. Sample everyday uploads, including product photos, transparent cut-outs,
   screenshots and documents. Start from the original when available.
2. Make one reference per size with the same orientation, colour handling
   and resize filter. Encode each candidate from that reference.
3. Sweep quality around the range you use. Decode the outputs and interpolate
   bytes at matching SSIMULACRA2 scores within the measured range. Compare
   totals and individual images by content type.
4. Inspect text, texture and edges at display size. Composite transparency
   over both black and white and check alpha separately.
5. Measure encode time and throughput at realistic concurrency. Record the
   corpus, dimensions, settings, codec revisions, JDK and hardware.

Glimt's product-photo tests found that increasing effort saved more bytes
than switching to 4:2:0 at comparable quality. For cut-outs, alpha quality
had a large effect on file size. Recheck both on your own images.

## Timing and allocation

After [building the native codecs](native-build.md), run the JMH smoke test
or collect measurements. The full run writes `benchmarks/build/jmh-results.json`.
Save each run before starting the next one.

```sh
./gradlew :benchmarks:benchmarkSmoke
./gradlew :benchmarks:jmh
uv run --script tools/compare-benchmarks.py baseline.json candidate.json
```

Positive changes indicate improvement for both latency and throughput.
To profile Java allocation for a single conversion benchmark, run
`./gradlew :benchmarks:jmh --args='RealImageConversionBenchmark.mobile1600 -prof gc'`.
Measure native memory separately.
