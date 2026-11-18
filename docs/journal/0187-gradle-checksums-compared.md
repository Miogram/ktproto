# 0187. gradle checksums compared

## what

the two gradle 9.9.1 checksums the review of 18 november 2026 left "to compare by hand" were compared
with gradle's published values, and the result is written under that heading in
`docs/11-18-sec-review.md`:

- `distributionSha256Sum` in `gradle/wrapper/gradle-wrapper.properties` matches the published
  checksum of `gradle-9.9.1-bin.zip`
- `gradle/wrapper/gradle-wrapper.jar` does not match the published 9.9.1 wrapper jar, but matches
  the published wrapper jar of gradle 9.7.0 and 9.7.1: a genuine jar left from before the bumps,
  since `scripts/update_deps.py` and the bump recipe change `gradle-wrapper.properties` only

no code changed

## why

the review could not reach services.gradle.org

## based on

- https://services.gradle.org/distributions/gradle-9.9.1-bin.zip.sha256
- https://services.gradle.org/distributions/gradle-9.9.1-wrapper.jar.sha256
- https://services.gradle.org/versions/all (`wrapperChecksumUrl` of every release)
- https://docs.gradle.org/current/userguide/gradle_wrapper.html#manually_verifying_the_gradle_wrapper_jar

## verification

```
$ curl -fsSL https://services.gradle.org/distributions/gradle-9.9.1-bin.zip.sha256
d8a18a7a841dd5df825d35a685fad6f2d7f12ac0c280e57b67c27b4a520ba228
$ curl -fsSL https://services.gradle.org/distributions/gradle-9.9.1-wrapper.jar.sha256
621008afc4f5d59357fcf06ffa644dd5aade5e091bdc363742710445f73cdaf8
$ grep distributionSha256Sum gradle/wrapper/gradle-wrapper.properties
distributionSha256Sum=d8a18a7a841dd5df825d35a685fad6f2d7f12ac0c280e57b67c27b4a520ba228
$ shasum -a 256 gradle/wrapper/gradle-wrapper.jar
7a9ce74cff467ca1bf60a4fcd9f05185acceda4d0f382434d393e17864262c5d  gradle/wrapper/gradle-wrapper.jar
```

every 8.x and 9.x release's published wrapper checksum from `versions/all` (182 fetched), compared
with the jar's:

```
matches: ['9.7.1', '9.7.0', '9.7.0-rc-3', '9.7.0-rc-2', '9.7.0-rc-1', '9.7.0-milestone-3', '9.7.0-milestone-2']
checked 182
```

## left

- the wrapper jar could be regenerated for 9.9.1 (`./gradlew wrapper --gradle-version 9.9.1
  --gradle-distribution-sha256-sum …`, twice); not done here, the 9.7 jar is genuine and verifies
  the distribution the same way
