# 0012. adopt a compact comment and documentation style

## what

- removed every comment from the Gradle build files and `gradle.properties`
- condensed KDoc to one short summary line, plus a `see <url>` line when the comment points to
  the official docs; dropped the long multi-paragraph explanations and `@param`/`@property` tags
- every code comment, KDoc, python docstring and markdown sentence now starts lowercase and has
  no trailing dot; identifiers and acronyms keep their case (`TlWriter`, AES, MTProto)
- the generator emits the same style: one KDoc per class quoting the TL line and linking the
  official page, no KDoc on companions and helper members, a lowercase header line
- section names of the changelog (`Added`, `[Unreleased]`) keep their Keep a Changelog spelling

## why

requested by the repository owner: fewer comments, lowercase, no dots at the end, no comments in
Gradle files

## verification

```
./gradlew build
BUILD SUCCESSFUL in 2m 29s
./gradlew :ktproto-api:test && ./gradlew -p build-logic test
scripts/test-summary.py
TOTAL   tests 91  skipped 0  failed 0
```

## left

new code follows the same style
