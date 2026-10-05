# 0090. clean session close

## what

- the connection loop of `MtProtoSession` hands its events to the actor (`Connected`,
  `Incoming`, `Disconnected`, `NotFound`) with `trySend` (`report`) instead of `send`. once the
  event channel is closed the report fails, and the loop closes its connection and ends
- `shutdown` also closes `loopTransport`: the connection the loop is opening, making a temporary
  key on or receiving on, which the actor may not know yet
- the actor closes the transport of a `Connected` it drops after the close, as it did for
  `NextKeyReady`
- the loop's state changes (`Connecting`, `Disconnected` after a failed connect or key exchange)
  go through `stateFlow.update` and leave `Closed` as it is
- `SessionCloseTest`: three tests against fake connections

## why

the app's test run once failed in `QrLoginFlowTest` with an uncaught `ClosedSendChannelException`
from `MtProtoSession.runConnectionLoop` of a session an earlier test had closed (coroutines-test
keeps uncaught exceptions it sees between tests and hands them to the next `runTest`).

shutdown runs in the actor: it closes the actor's connection, then the event channel, then
cancels the scope. the loop runs on another thread. when its read fails because shutdown closed
the connection, it reported `Disconnected` with `events.send`. on the unbounded channel `send`
never suspends; after the close it throws `CancellationException` if the loop's coroutine is
already cancelled, but `ClosedSendChannelException` if the scope is not cancelled yet. that
exception ended the loop coroutine, and with a `SupervisorJob` and no handler it went to the
uncaught exception handler. the window is the time between `events.close()` and `scope.cancel()`
reaching the loop: short, and a little longer in tests, where coroutines debug mode is on (the
escaped trace carries a `CoroutineId`) and the cancellation exception gets a stack trace

every send to the channel, read for the same race:

- `invoke`, `close`, the tick and the job that makes the next temporary key used `trySend`
  already; that job closes its connection when the session is gone, and `dropNextKey` cancels it
- `send(Incoming)` and `send(NotFound)`: the same throw. `send(Connected)` after a connect that
  ended after the close: the throw, or with the scope cancelled `CancellationException`, and in
  both cases the new connection stayed open
- a `Connected` that was queued behind `Close` was dropped without closing its transport (the
  loop kept reading on it)
- a temporary key exchange in progress: cancellation does not end a blocking socket read
  (`TcpConnection.readExactly` on `Dispatchers.IO`), so the exchange's connection stayed open
  until the server answered; on a dead network until tcp gave up
- when such a read or a connect then failed, the loop set `Disconnected` over `Closed`;
  `TelegramClient` maps session states to its own
- `SessionEvent.Connected` is emitted by the actor with `tryEmit` and checks `closed`: unchanged

why `trySend` and not catching the exception: on an unbounded channel `trySend` fails only on a
closed channel, which is exactly "the session is closed", and nothing has to be caught. why
shutdown closes `loopTransport` from the actor: `reconnectNow` already closes it from any thread

## based on

- https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines.channels/-send-channel/send.html
  (`send` on a closed channel throws `ClosedSendChannelException`)
- https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines.channels/-send-channel/try-send.html
- https://kotlinlang.org/docs/exception-handling.html (uncaught exceptions, supervision)
- no telegram page: nothing on the wire changes

## verification

the new tests against the library at `d11817e` (only `MtProtoSession.kt` reset to it), three
runs:

```
./gradlew --max-workers=2 -q --continue :ktproto-session:test --tests '*SessionCloseTest' --rerun   (x3)
aConnectionOpenedAfterCloseIsClosed(): AssertionFailedError: the connection opened after close stays open   (3 of 3)
closeDuringATemporaryKeyExchangeClosesItsConnection(): AssertionFailedError: the connection of the key exchange stays open   (3 of 3)
closeWhileTheLoopReportsItsDroppedConnectionLetsNothingEscape(): AssertionError: 53 / 32 / 40 exceptions escaped the session: [kotlinx.coroutines.channels.ClosedSendChannelException: Channel was closed]
```

the escaped trace ends in `BufferedChannel.send` from `MtProtoSession.runConnectionLoop
(MtProtoSession.kt:389)`, the `events.send(Event.Disconnected(id, e))` after a failed read. the
race cannot be made deterministic without a hook between `events.close()` and `scope.cancel()`,
so the test sweeps the moment the loop reports: the first version (300 sessions, 0 to 30 µs in
100 ns steps) caught 6, 12, 5, 3 and 0 escapes in five runs; 1000 sessions at 0 to 2 µs in 40 ns
steps caught 128, 110 and 122, and 600 sessions at 0 to 4 µs in 40 ns steps (the test now) 48,
43 and 43, both spread over the whole range. the two connection tests failed in every run. with
the fix but without the state guard, `closeDuringATemporaryKeyExchangeClosesItsConnection` fails
with `expected: <Closed> but was: <Disconnected>`

with the fix:

```
./gradlew --max-workers=2 -q --continue :ktproto-session:test --rerun
SessionCloseTest: 3 passed (0.34 s, 0.22 s, 0.39 s); ktproto-session tests 57 failed 0
```

the touched classes five times:

```
./gradlew --max-workers=2 -q --continue :ktproto-session:test --tests '*SessionCloseTest' --tests '*FakeServerSessionTest' --tests '*TemporaryKeysTest' :ktproto-client:test --tests '*TelegramClientTest' --rerun   (x5)
run 1: ktproto-client tests 17 failed 0, ktproto-session tests 36 failed 0
run 2: ktproto-client tests 17 failed 0, ktproto-session tests 36 failed 0
run 3: ktproto-client tests 17 failed 0, ktproto-session tests 36 failed 0
run 4: ktproto-client tests 17 failed 0, ktproto-session tests 36 failed 0
run 5: ktproto-client tests 17 failed 0, ktproto-session tests 36 failed 0
```

```
scripts/check-all.sh --no-integration
BUILD SUCCESSFUL in 1m 53s
tree shaking: ok (build/reports/tree-shaking.md)
cn.ellerotta.ktproto.client                   lines  93.1% (2074/2228)  branches  71.2% (1648/2315)
cn.ellerotta.ktproto.session                  lines  92.1% (844/916)  branches  73.1% (433/592)
TOTAL                                         lines  93.7% (3581/3822)  branches  72.7% (2396/3297)
ktproto-client (test)                         tests   115  skipped   0  failed   0
ktproto-session (test)                        tests    57  skipped   0  failed   0
TOTAL                                         tests   283  skipped   2  failed   0
```

## left

- not run here: the app's tests with this library (`QrLoginFlowTest` was where it showed)
- not checked: a connect cancelled while `TcpConnection.factory` is in `withContext(Dispatchers.IO)`
  may lose the connected socket, since `withContext` discards the result of a cancelled caller;
  that is in `ktproto-transport` and unchanged here
- the job that makes the next temporary key is cancelled on close, but its read, like the
  loop's before, ends only when the server answers; it then closes its connection
