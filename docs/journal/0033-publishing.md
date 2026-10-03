# 0033. publishing to maven local

## what

- `ktproto.kotlin-library` applies `maven-publish`, adds a sources jar and publishes the java
  component as `cn.ellerotta.ktproto:<module>:0.1.0` for modules named `ktproto-*` (the
  integration tests stay out); `ktproto.android-library` publishes the release variant of the aar
  with its sources
- `samples/maven-consumer`: a separate gradle build (not part of `settings.gradle.kts`) that
  resolves `ktproto-client` and `ktproto-testing` from maven local only, connects to
  `FakeCluster`, logs in and prints the dc and user
- `scripts/check-published.sh` runs both

## why

agents guide, p1 item 6: apps had to include the whole repository as an included build

## verification

- `./gradlew publishToMavenLocal`: all nine modules in `~/.m2`, the android pom depends on
  `ktproto-client` 0.1.0, the `ktproto-api` sources jar holds the 670 generated files
- `./gradlew -p samples/maven-consumer run`: `consumer ok: dc 2, user 2234`

## left

- maven central needs a license (none is chosen in the repository), signing and javadoc jars
