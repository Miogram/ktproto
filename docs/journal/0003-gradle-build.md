# 0003. set up the Gradle build

## what

- gradle wrapper 9.8.0
- version catalog `gradle/libs.versions.toml`: AGP 9.4.1, Kotlin 2.4.20, kotlinx.coroutines
  1.11.0, Kover 0.9.11, JUnit 6.1.3
- included build `build-logic` with the convention plugin `ktproto.kotlin-library`: Kotlin/JVM,
  explicit API mode, warnings as errors, Java 17 bytecode, JUnit Platform, Kover
- `gradle.properties` with explicit heaps: Gradle daemon `-Xmx2g`, Kotlin daemon `-Xmx3g`, both
  with G1 and `MaxHeapFreeRatio=40`, at most 4 workers
- module layout decided in [ADR 0001](../decisions/0001-jvm-modules-with-android-aggregator.md)

## why

the task asks for the latest stable AGP, Kotlin and Gradle. versions were checked on
2026-10-02:

- https://developer.android.com/build/releases/gradle-plugin lists AGP 9.4.0 as the current
  release (requires Gradle 9.6.0+, JDK 17, max API 37); Google Maven already has 9.4.1
- https://kotlinlang.org/docs/releases.html lists Kotlin 2.4.20 (2026-09-07) as latest stable
- https://gradle.org/releases/ lists Gradle 9.8.0 (2026-09-24)
- maven Central metadata for coroutines, Kover and JUnit

explicit heaps are needed because the build machine is memory constrained and the Kotlin
daemon otherwise defaults to ParallelGC, which does not return memory to the OS

## verification

```
./gradlew -p build-logic build
BUILD SUCCESSFUL in 1m 37s
./gradlew --version
Gradle 9.8.0, Kotlin 2.4.10 (embedded), Launcher JVM 17.0.20.1
```

## left

modules are added in the following milestones
