# 0098. disconnect without closing the client

## what

- `TelegramClient.disconnect()`: marks the client offline, closes every session (main, download,
  upload, every dc) and the cdn connections, sets the state to `Disconnected` and logs
  `disconnected`. the stored session, keys, salts, dc addresses and the updates manager stay
- calls while offline wait for `connect()` instead of opening a connection: `invokeOn` waits at
  the top of its loop, a `SessionClosedException` from a session `disconnect` closed sends the
  call again after the wait (not counted as a key reset), and a session that finished opening
  after `disconnect` is not kept. `close()` while offline fails the waiting calls with
  `SessionClosedException`
- `connect()` turns the client online first. its new home session is a new session and a new
  connection, so a started `UpdatesManager` gets `ClientEvent.UpdatesGap` and fetches what was
  missed with `updates.getDifference` (journal 0080)
- `UpdatesManagerTest.disconnectClosesTheConnectionsUntilConnectWhichCatchesUp`

## why

an android app in the background should not keep a socket and its pings alive, but it should
not throw away the client either: building a new one loads the session, restarts the updates
manager and the peer cache, and loses calls in flight. with `disconnect` the app closes the
network after a while in the background and calls `connect` when it comes back

## based on

- https://core.telegram.org/api/updates (recovering gaps, subscribing to updates)
- https://developer.android.com/topic/performance/power

## verification

```
./gradlew :ktproto-client:test --tests 'cn.ellerotta.ktproto.client.UpdatesManagerTest' -q --max-workers=2
UpdatesManagerTest tests="28" skipped="0" failures="0" errors="0"
scripts/check-all.sh --no-integration
tree shaking: ok (build/reports/tree-shaking.md)
TOTAL                                         lines  94.0% (3637/3869)  branches  72.8% (2454/3369)
ktproto-client (test)                         tests   120  skipped   0  failed   0
TOTAL                                         tests   290  skipped   1  failed   0
```

## left

- a call waiting while offline waits for as long as the app stays offline; callers that need an
  answer in the background must `connect()` first
