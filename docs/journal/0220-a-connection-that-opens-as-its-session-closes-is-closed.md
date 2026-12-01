# 0220. a connection that opens as its session closes is closed

## what

- found by miogram's `MusicBackgroundTest` with the build pc's cores held by busy loops (its journal 1201): in 4 of 1 650
  runs the fake's second dc kept one regular (not media) connection open for the 20 s after `TelegramClient.disconnect`
  logged `disconnected`. each timed out run's thread dump has exactly one thread in `SocketDispatcher.read0` under
  `TcpConnection.readExactly`: the fake server's reader of that connection (`FakeTelegramServer` reads every connection it
  accepted through the same `TcpConnection`). no thread of the client read it: the connection had opened, and nobody on the
  client side had it any more
- cause: a connect that returned just before the session's shutdown. the transport travels from the connect back to the
  connection loop through coroutines: in `MtProtoSession.dial` the `async` of the connect, the `select` that resumes the
  loop and the `supervisorScope` around them; in the client's `Dialer` the attempt's `launch`, the channel of the race and
  the `coroutineScope` around it. the shutdown cancels the session's scope, and a coroutine cancelled after the value was
  made drops it: a `select` or `receive` resumed in a job cancelled before it ran throws `CancellationException`, and a scope
  whose job was cancelled ends in the cancellation even when its block returned a value. the shutdown only knew the loop's
  connection once the loop had it back (`loopTransport`), so it closed nothing, and the dropped transport stayed open. the
  window is one dispatch long, which is why it took a loaded machine; the `isActive` check after the connect covered only a
  connect that returned after the cancellation
- `MtProtoSession`: the connection is the loop's from the moment its connect returns: the dialing coroutine hands it to
  `adopt`, which, under a lock the shutdown takes as well, makes it `loopTransport`, or closes it when the session has shut
  down (`loopClosed`). the shutdown closes `loopTransport`, also one whose dial the cancellation dropped on the way; a
  `reconnectNow` that gives up the dial closes whatever the dial adopted. the loop clears it only after closing it
  (`release`, `drop`). the next temporary key's connection goes through `adopt` as well
- `Dialer`: the results channel closes any attempt it could not deliver (`onUndeliveredElement`: an attempt handed to a
  `receive` cancelled before it resumed) and, when the race ends either way, is cancelled, which closes any attempt left in
  it; an attempt that comes later is closed as before. `dial` closes the winner when its scope ends in a cancellation while
  it waits for the other attempts
- `TcpConnection.factory`: a connect given up as it finished (its scope ends in the cancellation after the connect) closes
  its socket; before, only a cancellation during the connect did
- `MtProtoSession(dispatcher)`: the dispatcher of the session's coroutines, `Dispatchers.Default` unless a test pins them to
  one thread to order them

## why

- a session that is closed must leave no connection: on a phone a leaked socket holds the radio and a slot of telegram's
  connections per ip, and in the app's tests the fake counts it as open

## based on

- https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines.channels/-channel/ (undelivered
  elements), https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines/suspend-cancellable-coroutine.html
  (prompt cancellation)

## verification

the tests, each red before the change (run from miogram's root through `includeBuild`, on the build pc):

- `SessionCloseTest.aConnectionThatOpensAsTheSessionClosesIsClosed`: against `FakeTelegramServer`, the session's coroutines
  on one thread; the connect returns a connection to the fake and closes the session on its way out, so the actor's
  shutdown runs between the connect's return and the loop going on. the fake must count no open connection within 5 s
  and the pending call must fail with `SessionClosedException`
- `DialerTest.aConnectionThatOpensAsTheSessionClosesIsClosed`: a session dialing through a `Dialer` whose attempt connects
  to the fake, closes the session and returns its connection only once the attempt was cancelled: the fake must count no
  open connection within 5 s
- `DialerTest.theWinnerOfADialGivenUpWhileAnotherAttemptEndsIsClosed`: on the virtual clock ipv6 wins at 300 ms while the
  ipv4 attempt takes until 1 s to end (a connect that ignores cancellation); the dial is cancelled at 400 ms: the winner
  must be closed

```
:ktproto:ktproto-session:test --tests 'cn.ellerotta.ktproto.session.SessionCloseTest' \
  :ktproto:ktproto-client:test --tests 'cn.ellerotta.ktproto.client.DialerTest' --continue
```

before: `SessionCloseTest` tests="4" failures="1" ("the connection that opened as the session closed stays open (1 open)"),
`DialerTest` tests="7" failures="2" (the same message, and "the connection that won a dial given up stays open"). after:
4 and 7 tests, 0 failures. each of the three repeated 20 times in one jvm (a throwaway test, not committed), against the
sources of main with only the `dispatcher` parameter added: `REPEAT session failures=20 of 20`,
`REPEAT dialer winner failures=20 of 20, session failures=20 of 20`; against the change: 0 of 20 each

```
:ktproto:ktproto-session:test :ktproto:ktproto-client:test :ktproto:ktproto-transport:test \
  :app:testProdDebugUnitTest --tests app.miogram.MusicBackgroundTest --tests app.miogram.ConnectionKeeperTest \
    --tests app.miogram.MusicOfflineTest --tests app.miogram.MusicOfflineFlowTest --tests app.miogram.FileDownloadTest \
    --tests app.miogram.ConnectionStatusTest --tests app.miogram.OfflineChatBarFlowTest \
  :data:ktproto:testDebugUnitTest --tests app.miogram.MediaStreamTest --tests app.miogram.NetworkWatchTest --continue
BUILD SUCCESSFUL in 11m 20s
```

ktproto-session 97 tests, ktproto-client 309, ktproto-transport 32, 0 failures; in miogram `MusicBackgroundTest` 3,
`ConnectionKeeperTest` 4, `MusicOfflineTest` 3, `MusicOfflineFlowTest` 3, `FileDownloadTest` 11, `ConnectionStatusTest` 12,
`OfflineChatBarFlowTest` 1, `MediaStreamTest` 3, `NetworkWatchTest` 2, 0 failures

the tcp connect's window (between the end of its connect and the end of its scope) has no suspension point, so no test can
put a cancellation there; that a scope cancelled while it waits drops the value its block returned is what the winner test
shows for the dialer's scope

## left

- the `<- result File` that once came after `disconnected` is an answer the session read before it took its close:
  `disconnect` queues the closes and logs at once, and the actor handles the events before the close in order; after the
  shutdown nothing is handed on (`handle` drops incoming frames once `closed`). not changed: an answer that arrived is
  better delivered than dropped and the call sent again
- `TelegramClient.sessionFor` starts a new session and its watcher after it registered it, outside the lock: a
  `disconnect` in between closes it before it starts. its close is the first event its actor takes, so no connection
  stays (and one it dials is closed now), but the watcher of its events starts after the close and is never cancelled
- `Dialer.race` waits for the next attempt with `withTimeoutOrNull` around `receive`: an attempt handed over just as the
  250 ms run out is lost to the race (its connection is closed now, before it stayed open), and if every other address
  then fails the dial waits for an attempt that never comes. not seen, older than this change
