# 0019. prove tree shaking with r8

## what

- `samples/r8-probe`: android app calling only `help.getNearestDc`, release build minified by
  r8 with `proguard-android-optimize.txt`
- `scripts/tree-shaking-report.py`: counts generated api classes and the api classes in r8's
  `mapping.txt`, compares dex sizes, checks that `GetNearestDc` and `NearestDc` stay and that
  `messages.SendMessage`, `TypeMessage`, `TypeUpdates`, `upload.GetFile` and `Config` are gone
- [ADR 0004](../decisions/0004-tree-shaking-proof.md)

## why

the design of [ADR 0002](../decisions/0002-tl-code-generation.md) (no registry, per-type
decoders, results decoded by the called function) is only worth something if r8 really drops the
schema

## verification

```
./gradlew :samples:r8-probe:assembleRelease :samples:r8-probe:assembleDebug
BUILD SUCCESSFUL in 1m 19s
scripts/tree-shaking-report.py
- generated api classes (incl. companions): 5034
- api classes kept by r8: 128
- top-level api classes: 2589 generated, 76 kept
- dex size: release 282,392 bytes, debug (no r8) 11,480,080 bytes
- apk size: release 302,871 bytes, debug 11,502,157 bytes
all checks ok
```

r8 reported no missing classes, so the jvm modules only use apis available on android 12

the 76 kept classes are `GetNearestDc`/`NearestDc`, the `InvokeWithLayer`/`InitConnection`
wrappers, `auth.exportAuthorization`/`importAuthorization` and the `User` graph (user, input
peer, peer color, emoji status, message entities of the terms of service) needed by the
client's authorization transfer

## left

the authorization transfer could move to an extension function to shave the `User` graph off
apps that never log in; not needed for the proof
