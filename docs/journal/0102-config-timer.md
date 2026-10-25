# 0102. the config refreshed on a timer

## what

- `connect()` starts a timer in the client's scope that waits until the config's `expires` and
  then fetches `help.getConfig` through `refreshConfigIfExpired` (one fetch at a time, a failure
  tried again a minute later), at most once a second; `disconnect()` stops it, the next
  `connect()` starts it again, `close()` cancels it with the scope
- the refresh before a new session stays, for when the timer has not caught up
- `TelegramClientTest.anExpiredConfigIsFetchedAgainWithoutAnyCall`: a config of one second is
  fetched twice more without any call or new session, not while disconnected, and again after
  the next `connect`
- `DownloadTest.anExpiredConfigIsFetchedBeforeANewSession` no longer counts exactly one more
  fetch, the timer may have made it

## why

the item "the config refreshed on a timer, not only on new sessions" of the app's todo list: a
client whose sessions stay open (the app keeps its main session for hours) kept the addresses of
the config it connected with until a file error or a new session

## based on

- https://core.telegram.org/api/datacenter ("dc addresses may change frequently")
- https://core.telegram.org/constructor/config (`expires`)
- journal 0065 (refresh before a new session)

## verification

```
./gradlew :ktproto-client:test --tests 'cn.ellerotta.ktproto.client.TelegramClientTest' --tests 'cn.ellerotta.ktproto.client.DownloadTest' -q --max-workers=2
TelegramClientTest tests="19" skipped="0" failures="0" errors="0"
DownloadTest tests="21" skipped="0" failures="0" errors="0"
scripts/check-all.sh --no-integration
tree shaking: ok (build/reports/tree-shaking.md)
TOTAL                                         lines  94.0% (3677/3913)  branches  72.8% (2474/3397)
ktproto-client (test)                         tests   123  skipped   0  failed   0
TOTAL                                         tests   293  skipped   1  failed   0
cd ../ktproto-poc && ./gradlew :app:testSandboxDebugUnitTest :app:assembleSandboxDebug
exit 0; app 201 tests, none failed
```

## left

- nothing
