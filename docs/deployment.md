# Deployment

## Choose a native bundle

| Platform | Runtime |
| --- | --- |
| `linux-x64-musl` (default) | Alpine 3.24, musl 1.2.6. Resize requires AVX2. |
| `macos-arm64` | Apple Silicon, macOS 26+ |

Each codec brings its musl bundle. For another platform, add its bundle for each
codec you use: the artifact is named `<codec>-<platform>`. Glimt loads the one that
matches the machine, so an application can carry several. For example, to read JPEG
and PNG and write resized AVIF, also on a Mac:

```kotlin
dependencies {
    implementation("no.beint.glimt:avif:0.11.0")
    for (module in listOf("jpeg", "png", "resize")) {
        runtimeOnly("no.beint.glimt:$module:0.11.0")
    }
    for (module in listOf("avif", "jpeg", "png", "resize")) {
        runtimeOnly("no.beint.glimt:$module-macos-arm64:0.11.0")
    }
}
```

This works in every build tool. Versions up to 0.10.3 also have bundles for
`linux-x64-glibc`, and Gradle capabilities such as
`no.beint.glimt:avif-platform-macos-arm64`. Later versions have neither.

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
