# 0003. Set up the Gradle build

## What

- Gradle wrapper 9.8.0.
- Version catalog `gradle/libs.versions.toml`: AGP 9.4.1, Kotlin 2.4.20, kotlinx.coroutines
  1.11.0, Kover 0.9.11, JUnit 6.1.3.
- Included build `build-logic` with the convention plugin `ktproto.kotlin-library`: Kotlin/JVM,
  explicit API mode, warnings as errors, Java 17 bytecode, JUnit Platform, Kover.
- `gradle.properties` with explicit heaps: Gradle daemon `-Xmx2g`, Kotlin daemon `-Xmx3g`, both
  with G1 and `MaxHeapFreeRatio=40`, at most 4 workers.
- Module layout decided in [ADR 0001](../decisions/0001-jvm-modules-with-android-aggregator.md).

## Why

The task asks for the latest stable AGP, Kotlin and Gradle. Versions were checked on
2026-10-02:

- https://developer.android.com/build/releases/gradle-plugin lists AGP 9.4.0 as the current
  release (requires Gradle 9.6.0+, JDK 17, max API 37); Google Maven already has 9.4.1.
- https://kotlinlang.org/docs/releases.html lists Kotlin 2.4.20 (2026-09-07) as latest stable.
- https://gradle.org/releases/ lists Gradle 9.8.0 (2026-09-24).
- Maven Central metadata for coroutines, Kover and JUnit.

Explicit heaps are needed because the build machine is memory constrained and the Kotlin
daemon otherwise defaults to ParallelGC, which does not return memory to the OS.

## Verification

```
./gradlew -p build-logic build
BUILD SUCCESSFUL in 1m 37s
./gradlew --version
Gradle 9.8.0, Kotlin 2.4.10 (embedded), Launcher JVM 17.0.20.1
```

## Left

Modules are added in the following milestones.
