# 0195. reconnect waits and network callbacks in the log

## what

- `MtProtoSession` writes a line before every reconnect wait: `next connect in 4 s, attempt 4` (whole seconds as `s`, anything
  else in `ms`), the attempt counted since the last connection on which a message decrypted (a failed dial, a failed temporary key
  exchange and a connection that never worked each count one; one that worked starts again at 1). the lines after it stay as they
  were: `the network changed, connecting again` when `retryNow` ends the wait, nothing when `reconnectNow` does
- `watchNetwork` writes which callback made it act, through the config's `ProtocolLogger`: `a new default network: reconnecting
  now` before `reconnectNow`, `the default network works again: connecting what waits` before `retryNow`

## why

Miogram's owner waited on "Connecting…" after unlocking his phone (Miogram journal 0862). his protocol log had the failed dials
(`connect failed: … after 5000ms`) but not how long the session then waited, nor whether a network callback came, so the time
between a dial and the next could not be told from a session that was not trying at all. the app's part of that report was a holder
that took a closed client for open; with these lines the next log shows the library's waits too

## based on

- https://developer.android.com/reference/android/net/ConnectivityManager#registerDefaultNetworkCallback(android.net.ConnectivityManager.NetworkCallback)
- journals 0141 (the backoff, `STABLE_CONNECTION_MILLIS`), 0153 (`retryNow`), 0154 (the `ECONNABORTED` shortcut)

## verification

`FakeServerSessionTest.aConnectTheNetworkSwitchAbortedIsTriedAgainAfterTheFloor` now also reads the log: four failed dials give
exactly `next connect in 500 ms, attempt 2`, `… 1 s, attempt 3`, `… 2 s, attempt 4`, `… 4 s, attempt 5` (the last wait cut
short by the abort as before). the app's `NetworkWatchTest` checks the watcher's `a new default network: reconnecting now` with the
real `watchNetwork` on robolectric (Miogram journal 0862)

```
$ ~/.miogram-bridge/with-gradle-lock.sh ./gradlew --continue :ktproto-session:test :ktproto-client:test --tests '*ReconnectTimingTest' --tests '*TelegramClientTest' --tests '*UpdatesManagerTest' :ktproto-transport:test :ktproto-android:testDebugUnitTest
BUILD SUCCESSFUL in 2m 38s
ktproto-session 91 tests (FakeServerSessionTest 38), ktproto-client 78 (ReconnectTimingTest 4, TelegramClientTest 36,
UpdatesManagerTest 38), ktproto-transport 31, ktproto-android 9 (NetworkChangesTest 6, SessionFileTest 3): 0 failures
reconnect timing: network change 267 ms, dropped connection 223 ms, dead socket 7118 ms, resume: connect() returned 3 ms,
missed message caught up 123 ms
```

the app built against this tree ran its connection tests (Miogram journal 0862): `:app` 66 tests, `:data:ktproto` 21, 0 failures

## left

- nothing
