# 0239. verification metadata from a clean machine with jdk 17

## what

the release run of v0.5.0 failed in `scripts/check-all.sh --no-integration` on a github runner (jdk 17, empty gradle
cache) before any task ran: `Dependency verification failed for configuration 'classpath': kotlinx-coroutines-bom-1.8.0.pom
(org.jetbrains.kotlinx:kotlinx-coroutines-bom:1.8.0) from repository Gradle Central Plugin Repository`, in the standalone
build of `build-logic` (`./gradlew -p build-logic test`, the first step of check-all), which checks against
`build-logic/gradle/verification-metadata.xml`. journal 0235 regenerated that file with `help` from a cache the root
build had filled, so the metadata a fresh `-p build-logic` fetches through the plugin portal was not all there

`build-logic/gradle/verification-metadata.xml` regenerated from an empty `GRADLE_USER_HOME` with jdk 17
(`./gradlew -p build-logic --write-verification-metadata sha256 test`): 22 lines added, none removed —
`kotlinx-coroutines-bom` 1.8.0 `.pom`, `guava-parent` 33.4.0-jre `.pom`, the `.module` files of `bc-jdk18on-bom` 1.80.2
and `junit-bom` 5.10.2, 5.11.0-M2 and 5.11.4. the root build's `--write-verification-metadata sha256` run of every
task of check-all from the same empty home added nothing to `gradle/verification-metadata.xml`

## why

the release workflow and every fresh machine run check-all from an empty cache

## based on

- https://docs.gradle.org/current/userguide/dependency_verification.html
- the failed run of the publish workflow for v0.5.0

## verification

jdk 17.0.21.1 (temurin), on the mac:

```
GRADLE_USER_HOME=/tmp/gh-v1 (empty) ./gradlew -p build-logic --write-verification-metadata sha256 test
BUILD SUCCESSFUL in 2m 7s
GRADLE_USER_HOME=/tmp/gh-v1 ./gradlew --write-verification-metadata sha256 build :koverXmlReport :koverHtmlReport \
  :koverVerify :samples:r8-probe:assembleRelease :samples:r8-probe:assembleDebug --continue
gradle/verification-metadata.xml unchanged; build-logic/gradle/verification-metadata.xml | 22 ++++++++++++++++++++++

then verifying, from another empty home:
GRADLE_USER_HOME=/tmp/gh-v2 (empty) scripts/check-all.sh --no-integration
./gradlew -p build-logic test: BUILD SUCCESSFUL in 4m 2s; the root build resolved and ran its tests (no dependency
verification failure), stopped by timing tests on the loaded mac (load average about 15)
GRADLE_USER_HOME=/tmp/gh-v2 ./gradlew build :koverXmlReport :koverHtmlReport :koverVerify \
  :samples:r8-probe:assembleRelease :samples:r8-probe:assembleDebug --continue
no dependency verification failure; tree shaking: ok; tests 661, failed 4: TransferSpeedTest (3, bytes in flight
measured by wall time) and docs-samples GettingStartedTest.logsInOnceAndResumesTheStoredSession (junit could not delete
its temp dir on macos)
./gradlew :koverXmlReport :koverHtmlReport :koverVerify (the failed test tasks excluded): BUILD SUCCESSFUL
```

## left

- the release run on github (the integrator moves the v0.5.0 tag and watches it)
- TransferSpeedTest measures wall time and fails on a loaded machine
