# 0246. sources jars stripped without python

## what

jitpack's build of v0.5.0 failed in `:ktproto-android:stripSourceComments`: the task ran `python3 scripts/mirror_tool.py
strip`, and the image's python 3 is older than f-strings (`SyntaxError: invalid syntax` at `mirror_tool.py:74`). its
`before_install` failed too (`android sdk install` is no command there, its `sdkmanager` stops on
`NoClassDefFoundError: javax/xml/bind/annotation/XmlSchema`), but the android gradle plugin installed platform 37.0 and
build tools 36 by itself

- `KotlinComments.kt` in build-logic strips the comments of kotlin sources in the build: a port of the kotlin part of
  `mirror_tool.py strip` with its rules (strings, raw strings, templates, chars and backtick names kept, a licence header
  and `// #region` markers kept, emptied lines dropped, blank runs collapsed outside strings, words and operators kept
  apart where a comment stood) and its check that the code outside comments is unchanged. `stripSourceComments` uses it,
  so publishing runs no python. `mirror_tool.py` stays for the public mirror (`publish-mirror.sh`), which needs a recent
  python on the maintainer's machine only
- `jitpack.yml`: no platform install and no compileSdk guess; `before_install` only trusts the build directory, the
  plugin installs the platform

## why

jitpack is the first install path in the guide, and its v0.5.0 build failed

## based on

- jitpack's build log of v0.5.0
- `scripts/mirror_tool.py` (the rules ported)

## verification

```
./gradlew -p build-logic test --tests '*KotlinCommentsTest*'
tests 7, skipped 0, failures 0 (one strips every kotlin source of the repository and checks a second strip changes nothing)

parity with the python tool: every kotlin file under ktproto-*/src (167) and every generated one under
ktproto-*/build/generated (707, the tl schemas and KtprotoVersion), stripped by KotlinComments and by
python3 scripts/mirror_tool.py strip: diff -r finds no difference

JITPACK=true GROUP=com.github.Miogram ARTIFACT=ktproto VERSION=jp3test ./gradlew publishToMavenLocal --no-configuration-cache --max-workers=2
BUILD SUCCESSFUL in 1m
sources jars: ktproto-android, ktproto-client, ktproto-api without a comment line
```
