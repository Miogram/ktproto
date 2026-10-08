# 0099. connect interrupted by disconnect

## what

- `TelegramClient.connect()` fails with `SessionClosedException` when `disconnect()` comes
  before its `help.getConfig` is answered, instead of waiting for the next `connect()` like
  other calls (journal 0098). `invokeOn` takes `waitWhileOffline`, false only for `connect`
- `TelegramClientTest.disconnectDuringConnectFailsItAndAWaitingCallGoesOutAfterTheNextConnect`:
  `help.getConfig` held by the fake, `disconnect` fails the `connect`, a call made offline still
  waits, the next `connect` lets it through

## why

an app keeps one connect at a time behind a lock (the app's `TelegramClientHolder.connect`).
a connect that the app's background disconnect interrupted waited inside that lock for a
`connect()` that could only come through the same lock

## based on

- journal 0098

## verification

```
./gradlew :ktproto-client:test --tests 'cn.ellerotta.ktproto.client.TelegramClientTest' --tests 'cn.ellerotta.ktproto.client.UpdatesManagerTest' -q --max-workers=2
TelegramClientTest tests="18" skipped="0" failures="0" errors="0"
UpdatesManagerTest tests="28" skipped="0" failures="0" errors="0"
scripts/check-all.sh --no-integration
tree shaking: ok (build/reports/tree-shaking.md)
TOTAL                                         lines  94.0% (3640/3872)  branches  72.8% (2458/3375)
ktproto-client (test)                         tests   121  skipped   0  failed   0
TOTAL                                         tests   291  skipped   1  failed   0
```

## left

- nothing
