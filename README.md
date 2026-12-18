# Kotlin Atomic Asset Store

[![JVM checks](https://github.com/beratmumcu/kotlin-atomic-asset-store/actions/workflows/check.yml/badge.svg)](https://github.com/beratmumcu/kotlin-atomic-asset-store/actions/workflows/check.yml)

A small Kotlin/JVM store for replacing a group of files as one generation. It is useful for downloaded themes, sprite packs and other replaceable local assets. The storage design is adapted from PixelBuddy.

![A valid install, a rejected replacement, and recovery of the previous generation after corruption.](docs/generation-recovery.gif)

The preview follows a local run against a temporary store. It shows a rejected update, a successful replacement and recovery after the newest file is corrupted.

## Build and test

Use JDK 17 or later and the included Gradle wrapper. On Windows use `gradlew.bat`.

```sh
./gradlew test build
```

## Use the store

```kotlin
import dev.beratmumcu.assets.AtomicAssetStore
import java.nio.file.Path

val store = AtomicAssetStore(Path.of("local-assets", "theme"))
store.install(
    mapOf("palette.txt" to "forest".encodeToByteArray())
) { name, bytes ->
    require(name != "palette.txt" || bytes.isNotEmpty())
}
val palette = store.read()?.assets?.get("palette.txt")?.decodeToString()
```

Run `./gradlew jar` to build the library. Copy the resulting JAR from `build/libs/` into a JVM project that already depends on the Kotlin standard library.

## How replacement works

1. The caller provides up to 128 flat files totaling at most 16 MiB. A callback can validate the payload before it is written.
2. The store writes an isolated sibling directory. It records the byte length and SHA-256 of every file, then flushes each file.
3. A same-filesystem atomic directory move publishes all files at once. The destination filesystem must support atomic moves.
4. A read verifies recorded assets and selects the newest intact generation. The previous intact generation is retained for recovery. Interrupted staging folders are ignored and cleaned on a later operation.

Operations on the same dedicated directory are serialized with a file lock. Use a private local directory and let the store manage its contents. A snapshot contains independent in-memory copies. An I/O error such as denied access can be reported to the caller instead of treating the generation as corrupt. Asset names are flat and case-insensitive collisions are rejected.

The tests forcibly stop a child JVM immediately before and after publication. This validates process interruption on the test filesystem. Power-loss durability depends on the OS and filesystem. The library does not handle archive extraction or import preexisting application layouts. Treat SHA-256 as corruption detection and verify authenticity separately when accepting downloads.

[MIT license](LICENSE).
