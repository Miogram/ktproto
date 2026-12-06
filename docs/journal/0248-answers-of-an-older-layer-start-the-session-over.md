# 0248. answers of an older layer start the session over

## what

/api/invoking says telegram may send constructors of an older layer than the connection's, "in some cases such as
updates from big channels", and asks clients to treat that like a 500 error: close and reopen the tcp socket,
initialize the session again with `initConnection` and call `updates.getDifference`. until now such an answer failed
with `MtProtoException: cannot decode result` and such a push was dropped with a log line (journal 0247 left this open)

- a result that does not decode for a constructor this layer lacks (`TlDecodeException.constructorId`, after
  `readRecovering` found no element to stand in) makes the session start over: the next call carries
  `invokeWithLayer(initConnection(...))` again (`initLost`), the connections close (`reconnectNow`) and the call is sent
  once more on the new one. the `SessionEvent.Connected` of the new connection makes the client catch up as after any
  reconnect: `ClientEvent.UpdatesGap`, `updates.getDifference` with an `UpdatesManager`, `updates.getState` without
- a pushed `updates` that does not decode for such a constructor inside it (not its top constructor: a push of another
  type is skipped as before) makes the home session do the same through `MtProtoSession.olderLayer`; each push counts
  once, whatever the number of collectors decoding it
- bounded: `LayerResets`, one per client and shared by its sessions (cdn sessions included), lets each auth key start
  over once in `SessionConfig.layerResetIntervalMillis` (10 min, new). within it the answer fails with
  `MtProtoException` as before, the push is dropped, and the log says why (`again within 10 min of the last reconnect
  for it: no new connection`); a call goes again at most once
- unknown constructors that `readRecovering` replaces (a message or update of a newer layer, journal 0115) change
  nothing: the answer decoded

## why

an answer of an older layer surfaced as an error to the app (the stories of journal 0247 after an update of the app),
and an update of one was lost until the next gap. the docs name the remedy; the bound keeps a server that answers in an
older layer for a while from making a reconnect loop

## based on

- https://core.telegram.org/api/invoking#layers: "the API may return constructors from older layers, different from the
  connection's current layer. Clients should treat this as a 500 server error, and handle it by closing and reopening
  the TCP socket, re-initializing the session with initConnection and invoking getDifference"
- https://core.telegram.org/api/updates#subscribing-to-updates (the catch-up after a new connection)

## verification

```
before the change (the new test on ce58537, origin/main):
./gradlew :ktproto-client:test --tests '*OlderLayerTest*'
OlderLayerTest > anAnswerOfAnOlderLayerIsAskedForAgainAfterInitConnectionOnANewConnection() FAILED
    cn.ellerotta.ktproto.session.MtProtoException: cannot decode result: unexpected constructor 0xd49f34c6 for Chat
OlderLayerTest > anUpdateOfAnOlderLayerMakesANewConnectionWithInitConnectionAndACatchUp() FAILED
    java.lang.AssertionError: initConnection on a new connection never came
OlderLayerTest > aSecondAnswerOfAnOlderLayerWithinTheIntervalFailsWithoutAnotherReconnect() FAILED
    cn.ellerotta.ktproto.session.MtProtoException: cannot decode result: unexpected constructor 0xd49f34c6 for Chat

after:
./gradlew :ktproto-client:test --tests '*OlderLayerTest*' --tests '*UnknownConstructorTest*'
BUILD SUCCESSFUL, OlderLayerTest 3 tests passed

./gradlew :ktproto-session:test :ktproto-client:test
ktproto-client (test)                         tests   334  skipped   0  failed   1
ktproto-session (test)                        tests   114  skipped   0  failed   0
the one failure is UploadPaceTest.anUploadInLargePartsStartsOverInSmallOnesOnASlowUplink, which times out on main
without this change as well (journal 0247)
```

## left

- an older layer's constructor at the top of a push (an `Updates` constructor that changed) is taken for an object of
  another type and skipped, as before
- a call sent again after its answer failed to decode ran twice on the server; telegram's 500 errors leave the same
  choice to the client, and calls that must not repeat carry their own `random_id`
