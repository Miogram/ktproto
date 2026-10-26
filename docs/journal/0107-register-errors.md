# 0107. fake dcs refuse a registration on demand

## what

- `FakePush.registerErrors`: errors the next `account.registerDevice` calls of logged in keys
  answer with, one each in order; nothing is registered by a refused call
- `PushTest.aRefusedRegistrationStoresNoSecretAndTheNextOneWorks`: `registerPushDevice` throws the
  queued `TOKEN_INVALID`, stores no secret and registers no device, the next call works

## why

the app retries a push registration that failed (a work request with a backoff) and its test needs
a server that refuses it once

## verification

```
scripts/check-all.sh --no-integration
tree shaking: ok (build/reports/tree-shaking.md)
TOTAL                                         lines  94.0% (3701/3936)  branches  73.0% (2500/3425)
ktproto-client (test)                         tests   127  skipped   0  failed   0
TOTAL                                         tests   297  skipped   1  failed   0
```
