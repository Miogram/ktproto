# 0097. pushes without muted chats

## what

- `registerPushDevice(..., noMuted: Boolean = false)` passes `no_muted` (`flags.0`) of
  `account.registerDevice`. the default keeps what callers got before
- `FakePush.Device.noMuted`: the fake records the flag of each registration
- `PushTest.registerKeepsTheSecretWithTheSessionAndUnregisterDropsIt`: the first registration
  sends no flag, the second one with `noMuted = true` sends it, the secret stays

## why

an app that shows no notification for muted chats does not need telegram's silent
`MESSAGE_MUTED` pushes, which wake it for nothing: "avoid receiving silent and invisible
background notifications. useful to save battery" (the method's page)

## based on

- https://core.telegram.org/method/account.registerDevice
- https://core.telegram.org/api/push-updates

## verification

```
./gradlew :ktproto-client:test --tests 'cn.ellerotta.ktproto.client.PushTest' -q --max-workers=2
PushTest tests="9" skipped="0" failures="0" errors="0"
scripts/check-all.sh --no-integration
tree shaking: ok (build/reports/tree-shaking.md)
TOTAL                                         lines  93.9% (3617/3850)  branches  72.8% (2442/3353)
ktproto-client (test)                         tests   119  skipped   0  failed   0
ktproto-testing (test)                        tests    11  skipped   0  failed   0
TOTAL                                         tests   289  skipped   1  failed   0
```

## left

- nothing
