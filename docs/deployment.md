# Deployment

## Choose a native bundle

| Gradle platform | Runtime |
| --- | --- |
| `linux-x64-musl` (default) | Alpine 3.24, musl 1.2.6. Resize requires AVX2. |
| `linux-x64-glibc` | glibc 2.43+, tested on Ubuntu 26.04 |
| `macos-arm64` | Apple Silicon, macOS 26+ |
| `portable` | All three platforms |

For the default, use the [quick start](../README.md). To replace the default
bundle, request the platform capability on `all` or on each native codec you
select. For example, to read JPEG and PNG and write resized AVIF on Linux
with glibc, use these Gradle Kotlin DSL dependencies.

```kotlin
dependencies {
    implementation("no.beint.glimt:avif:0.10.1") {
        capabilities { requireCapability("no.beint.glimt:avif-platform-linux-x64-glibc") }
    }
    for (module in listOf("jpeg", "png", "resize")) {
        runtimeOnly("no.beint.glimt:$module:0.10.1") {
            capabilities { requireCapability("no.beint.glimt:$module-platform-linux-x64-glibc") }
        }
    }
}
```

For a single application that runs on every supported platform, use
`implementation("no.beint.glimt:all:0.10.1")` with the capability
`no.beint.glimt:all-platform-portable`.

## Launch and packaging

Grant native access to `ALL-UNNAMED` on the classpath or `no.beint.glimt`
on the module path. For an executable classpath JAR, including Spring Boot's
`bootJar`, the application can grant access in its manifest.

```kotlin
tasks.withType<Jar>().configureEach {
    manifest.attributes["Enable-Native-Access"] = "ALL-UNNAMED"
}
```

Glimt discovers codecs and native bundles through ServiceLoader. Spring Boot
preserves the descriptors. Shaded JARs must merge `META-INF/services`.

Glimt extracts the matching libraries into a private directory under
`java.io.tmpdir` and verifies their checksums before loading them. If the
parent is read-only or mounted with `noexec`, set
`-Dglimt.native.cache=/opt/application/native-cache` to an existing writable
directory that permits loading shared libraries.
