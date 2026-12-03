# 0235. jitpack builds from an empty gradle home

## what

jitpack's first build (commit 3182842, https://jitpack.io/com/github/Miogram/ktproto/318284224b/build.log) failed three
ways; this fixes each:

- dependency verification: `junit-bom-5.11.4.module` had no entry (only its `.pom`), so `:build-logic:compileClasspath`
  failed. a warm gradle cache never asks for a bom's `.module` that an empty one fetches. `gradle/verification-metadata.xml`
  regenerated with `--write-verification-metadata sha256 publishToMavenLocal` from an empty `GRADLE_USER_HOME` as jitpack
  runs it: 19 lines added, none removed (`junit-bom` 5.11.4 and 5.14.3 `.module`, `bc-jdk18on-bom` 1.80.2 `.module`,
  `jackson-base` 2.22.2 `.pom`); the `.module` of junit-bom 5.11.4 has the sha-256 central publishes
  (a9a4f27be94e99b9d570162d246a80f686d277d5d31aeb5481047cf51daf46e4). `build-logic/gradle/verification-metadata.xml`
  (for `./gradlew -p build-logic`) got the animal sniffer plugin of journal 0233 and its dependencies, 52 lines added,
  none removed
- the android platform: the image's `sdkmanager` now hands over to the android cli, which names the platform
  `platforms;android-37.0` (`Package platforms/android-37 not found`). `jitpack.yml` installs `platforms;android-37.0`
  through `android sdk install`, else `sdkmanager`, and passes `-Pktproto.compileSdk` with the newest platform the image
  has. `ktproto.compileSdk` (default 37) sets `compileSdk` of `ktproto-android`, `docs-samples` and the r8 probe; the
  aar's `minSdk` stays 31
- `fatal: detected dubious ownership in repository at '/build'`: `jitpack.yml` marks the build directory safe, so the
  git commit in `KtprotoVersion` is read again

## why

jitpack is the first way to install ktproto in the guide (journal 0234), and its build failed

## based on

- https://jitpack.io/docs/BUILDING/
- https://docs.gradle.org/current/userguide/dependency_verification.html
- https://d.android.com/tools/agents/android-cli
- the jitpack log above

## verification

```
GRADLE_USER_HOME=/tmp/gh-clean-jitpack (empty) JITPACK=true GROUP=com.github.Miogram ARTIFACT=ktproto VERSION=jitpack2test \
  ./gradlew --write-verification-metadata sha256 publishToMavenLocal --no-configuration-cache --max-workers=2 -Pktproto.compileSdk=36
BUILD SUCCESSFUL in 8m 43s
gradle/verification-metadata.xml | 19 +++++++++++++++++++

GRADLE_USER_HOME=/tmp/gh-clean-jitpack ./gradlew -p build-logic --write-verification-metadata sha256 help
build-logic/gradle/verification-metadata.xml | 52 ++++++++++++++++++++++++++++

then, verifying, from another empty gradle home:
GRADLE_USER_HOME=/tmp/gh-clean-jitpack2 JITPACK=true GROUP=com.github.Miogram ARTIFACT=ktproto VERSION=jitpack2test \
  ./gradlew publishToMavenLocal --no-configuration-cache --max-workers=2 -Pktproto.compileSdk=36
BUILD SUCCESSFUL in 9m 36s
~/.m2/repository/com/github/Miogram/ktproto/: ktproto-android, -api, -bom, -client, -core, -crypto, -mtproto, -secret,
-session, -testing, -transport (version jitpack2test); the aar: minSdkVersion="31", minCompileSdk=36
```

## left

- jitpack's own run of this commit: whether `android sdk install` exists on its image and gets platform 37.0; if not, the
  build compiles against the image's newest platform and the aar asks apps for that compileSdk
