# 0243. ci downloads from a maven central mirror

## what

the release runs of v0.5.0 on github failed twice with `Received status code 429 Too Many Requests` from
repo.maven.apache.org (reached through the plugin portal's redirect) while resolving build-logic's classpath
(`kotlin-gradle-plugins-bom`, `kotlin-gradle-plugin-api` 2.4.21): a runner starts with an empty gradle cache and
central limits the shared addresses of the hosted runners

- `.github/gradle/central-mirror.init.gradle.kts`: an init script that puts google's mirror of maven central
  (`https://maven-central.storage-download.googleapis.com/maven2/`) first in the plugin repositories and the dependency
  repositories of every build (the root build, the included build-logic and `./gradlew -p build-logic`); a build that
  declares no plugin repositories keeps the plugin portal. dependency verification checks the artifacts by their
  sha-256 wherever they come from, so nothing else changes
- the ci and publish workflows copy it into `~/.gradle/init.d/` after setting up the jdk, so every gradle run of the job
  (check-all's three, the publishing ones) uses it; local builds and jitpack never see it
- `.github/gradle/retry-on-network-error.sh` runs a command and, when it failed on a download (`Received status code 429`
  or 5xx, `Could not GET`/`HEAD`/`resolve`/`download`, timeouts, resets) and no test failed, runs it once more after a
  minute. check-all, the integration tests and both publishing steps go through it; an upload error (`PUT`) is never
  retried, so a version is not pushed twice

## why

a release must not depend on central's rate limit for the runners' addresses

## based on

- https://storage-download.googleapis.com/maven-central/index.html (google's mirror of maven central)
- https://docs.gradle.org/current/userguide/init_scripts.html
- https://docs.gradle.org/current/userguide/dependency_verification.html

## verification

```
GRADLE_USER_HOME=<empty, the init script in init.d> ./gradlew -p build-logic help --info
BUILD SUCCESSFUL in 43s; downloads: 59 from maven-central.storage-download.googleapis.com, 4 from plugins.gradle.org
then ./gradlew help --info (root build)
BUILD SUCCESSFUL in 6m 5s; downloads: 301 from maven-central.storage-download.googleapis.com, 83 from dl.google.com,
none from repo.maven.apache.org; dependency verification passed

the retry wrapper with a fake command printing "Could not GET … Received status code 429": warning, a second run, exit 0;
with "There were failing tests" in the output: no retry, exit 1

actionlint 1.7.12 .github/workflows/*.yml
(no findings)
```

## left

- the first run on github (the integrator re-tags v0.5.0 and watches it)
