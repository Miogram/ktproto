# 0221. a dial takes an attempt that comes as its wait ends, and a session is watched before anything can close it

## what

the two leftovers of journal 0220

- `Dialer.race` waited for the next attempt with `withTimeoutOrNull(250 ms) { results.receive() }`. an attempt that came
  as the 250 ms ran out could be handed to the receive and then lost: the timeout cancelled the receive after the
  channel had given it the attempt and before it resumed, and a cancelled receive throws instead of returning what it
  got. since journal 0220 the channel closes such an attempt's connection, before it stayed open; either way the race
  never counted the attempt as ended, so once every other address had failed it waited for it for good: the dial hung,
  and the session's connection loop with it, without a connection and without an error, until a `reconnectNow` or a
  close gave it up. the wait is a `select` of the channel's `onReceive` and `onTimeout`: one of the two is chosen, and an
  attempt that came first is the select's result
- `TelegramClient.sessionFor` added a new session to the open sessions under the client's lock and started it and its
  watcher after the lock: a `disconnect` (or a key reset, a logout) in between took it out and closed it before it had a
  watcher, then the watcher started and was never cancelled, and for the home dc's main session the client followed the
  closed session (its pushes, its state) until the next connect. the session is now started and watched inside the same
  lock, so whatever takes it out closes a watched session
- `TelegramClient.sessionOpened`, internal: runs once a new session joined the open sessions, before the caller gets it;
  the test disconnects there

## why

- a dial that never ends leaves a session without a connection and without an error; a watcher that is never cancelled
  keeps the closed session and its client's coroutine for the life of the client

## based on

- https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines.selects/select.html (one clause
  is selected), https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines/suspend-cancellable-coroutine.html
  (prompt cancellation), https://www.rfc-editor.org/rfc/rfc8305#section-5

## verification

the tests, each red before the change (run from miogram's root through `includeBuild`, on the build pc):

- `DialerTest.aConnectionThatOpensAsTheNextAddressIsDueWins`, on the virtual clock: three addresses; the first connects
  at 500 ms, its attempt scheduled at the start and so run just before the end of the wait that began at 250 ms with the
  second; the second fails at 1 250 ms, the third 10 ms after it started. the dial must return the first's connection
  at 500 ms, within 10 s of virtual time
- `TelegramClientTest.aSessionOpenedAsTheClientDisconnectsIsNotWatchedAfterwards`, against `FakeCluster`: `connect` with
  `sessionOpened` disconnecting the client once the home session joined the open sessions; `connect` fails with
  `SessionClosedException`, and once the session is `Closed` its `onUnhandled` must be null. `watch` starts the watcher and
  the following of the home session's pushes together, so a session followed after the disconnect is one whose watcher
  started after its close

```
:ktproto:ktproto-client:test --tests 'cn.ellerotta.ktproto.client.DialerTest' \
  --tests 'cn.ellerotta.ktproto.client.TelegramClientTest' --continue
```

before: `DialerTest` tests="8" failures="1" ("the dial waits for an attempt it lost"), `TelegramClientTest` tests="39"
failures="1" ("the disconnect left the closed session watched ==> expected: <null> but was: <...TelegramClient$$Lambda...>").
after: 8 and 39 tests, 0 failures; both repeated 20 times in one jvm (a throwaway test, not committed):
`REPEAT dial failures=0 of 20, watch failures=0 of 20`

```
:ktproto:ktproto-session:test :ktproto:ktproto-client:test :ktproto:ktproto-transport:test \
  :app:testProdDebugUnitTest --tests app.miogram.MusicBackgroundTest --tests app.miogram.ConnectionKeeperTest \
    --tests app.miogram.MusicOfflineTest --tests app.miogram.MusicOfflineFlowTest --tests app.miogram.FileDownloadTest \
    --tests app.miogram.ConnectionStatusTest --tests app.miogram.OfflineChatBarFlowTest \
  :data:ktproto:testDebugUnitTest --tests app.miogram.MediaStreamTest --tests app.miogram.NetworkWatchTest --continue
BUILD SUCCESSFUL in 6m 39s
```

ktproto-session 97 tests, ktproto-client 311, ktproto-transport 32, 0 failures; in miogram `MusicBackgroundTest` 3,
`ConnectionKeeperTest` 4, `MusicOfflineTest` 3, `MusicOfflineFlowTest` 3, `FileDownloadTest` 11, `ConnectionStatusTest` 12,
`OfflineChatBarFlowTest` 1, `MediaStreamTest` 3, `NetworkWatchTest` 2, 0 failures

## left

- `TelegramClient.followNewHome` (after the home dc moved) looks up the dc's main session under the lock and follows it
  after: a `disconnect` in between leaves the closed session followed until the next connect, the same order as the
  watcher here, without a watcher. not changed here; a test needs a point between the lookup and the follow
