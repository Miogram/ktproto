# 0101. cdn sessions closed when idle

## what

- `CdnConnections` counts the calls of each cdn session and closes a session without a call for
  `ClientConfig.fileSessionIdleMillis` (60 s by default, 0 never), checked every quarter of that
  by a reaper in its own scope, which `close` cancels; the same rule as the client's download
  and upload sessions (journal 0067)
- the auth key of a cdn dc (with its first salt and its message id generator) stays in memory
  after its session closed, so the next redirect to that cdn reconnects without a key exchange;
  a -404 drops the key as before, a closed session only the session
- `DownloadTest.idleCdnSessionsAreClosedAndKeepTheirKey`: a redirected download, half a second
  idle closes the cdn connection, a second download is served by the cdn again on the same key
  (one `req_pq_multi` on the fake cdn)

## why

the item "cdn sessions closed when idle" of the app's todo list: a cdn session stayed open,
pinging every 20 s, until the client disconnected, while every other file session closes after a
minute without a call

## based on

- https://core.telegram.org/cdn
- journal 0067 (idle file sessions)

## verification

```
./gradlew :ktproto-client:test --tests 'cn.ellerotta.ktproto.client.DownloadTest' -q --max-workers=2
DownloadTest tests="21" skipped="0" failures="0" errors="0"
scripts/check-all.sh --no-integration
tree shaking: ok (build/reports/tree-shaking.md)
TOTAL                                         lines  94.0% (3669/3905)  branches  72.8% (2471/3393)
ktproto-client (test)                         tests   122  skipped   0  failed   0
TOTAL                                         tests   292  skipped   1  failed   0
cd ../ktproto-poc && ./gradlew :app:testSandboxDebugUnitTest :app:assembleSandboxDebug
exit 0; app 201 tests, none failed
```

## left

- nothing
