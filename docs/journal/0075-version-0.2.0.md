# 0075. version 0.2.0 and KtprotoVersion

## what

- `version=0.2.0` in `gradle.properties`, the only place the version is set: the maven
  artifacts, `KtprotoVersion` and `samples/maven-consumer` (which read the file) follow it.
  `CHANGELOG.md`: the unreleased section became `## [0.2.0] - 2026-10-04` under a fresh empty
  `## [Unreleased]`
- `KtprotoVersion` in `ktproto-core`, written by `generateKtprotoVersion` of the new
  `ktproto.version` convention plugin (`GenerateVersionTask`):
  - `NAME`: `<version>-<commit>`, plus `-dirty` when tracked files have uncommitted changes,
    the plain version when git is missing or the sources are not a repository
  - `VERSION` (const), `COMMIT` (`String?`), `DIRTY` (const)
  - git runs in two `ValueSource`s (`GitCommit`: `rev-parse --short=7 HEAD`, `GitDirty`:
    `status --porcelain --untracked-files=no`) wired to the task inputs, so the
    configuration cache is reused and the state is read again on every build
  - the layer stays `cn.ellerotta.ktproto.api.LAYER` in `ktproto-api` (core cannot depend on
    api); the kdoc points there
- `ClientConfig.appVersion` defaults to `unknown` instead of `0.1.0`, which was sent in
  `initConnection` as if it were the app's version. `androidClientConfig` already passes the
  package's `versionName`
- `samples/maven-consumer` reads the version from `gradle.properties`, prints
  `KtprotoVersion.NAME` and the layer, and targets java 17 with the running jdk instead of
  asking for a jdk 17 toolchain, which this machine (jdk 26 only) does not have
- AGENTS recipe "release a version", README install coordinates 0.2.0

## why

the version was hard coded in three places (gradle.properties, the consumer sample, the client
default) and the session format changed since 0.1.0 (`StoredSession` versions 3 and 4). apps
want to show which library build they run, including the commit

## based on

- https://keepachangelog.com/en/1.1.0/ and https://semver.org/spec/v2.0.0.html
- https://core.telegram.org/method/initConnection (`app_version`: application version)
- gradle `ValueSource` and configuration cache docs

## verification

```
./gradlew -p build-logic test
VersionSourceTest tests="3" failures="0"; TlParserTest tests="7"; KotlinGeneratorTest tests="8"
./gradlew :ktproto-core:test
> Task :ktproto-core:generateKtprotoVersion
BUILD SUCCESSFUL in 16s
Configuration cache entry stored.
KtprotoVersionTest tests="2" skipped="0" failures="0" errors="0"
./gradlew :ktproto-core:test     (again)
> Task :ktproto-core:generateKtprotoVersion UP-TO-DATE
BUILD SUCCESSFUL in 548ms
Configuration cache entry reused.
build/generated/version/kotlin/cn/ellerotta/ktproto/KtprotoVersion.kt:
    public const val NAME: String = "0.2.0-bb2dafa-dirty"
scripts/check-published.sh
~/.m2/repository/cn/ellerotta/ktproto/ktproto-core/0.2.0, the sources jar holds cn/ellerotta/ktproto/KtprotoVersion.kt
Cannot find a Java installation on your machine (Mac OS X 26.5 aarch64) matching: {languageVersion=17, ...}
(after dropping the toolchain from the consumer)
./gradlew -p samples/maven-consumer run
consumer ok: ktproto 0.2.0-bb2dafa-dirty, layer 225, dc 2, user 2234
```

## left

- a build from the published sources jar was not tried; without a `.git` the value sources
  return null and `NAME` is the plain version (`VersionSourceTest` covers the source it writes)
