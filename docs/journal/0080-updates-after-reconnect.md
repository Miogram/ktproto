# 0080. updates after a reconnect

## what

- `MtProtoSession` reports every connection after its first with `SessionEvent.Connected` once
  it is ready: the server answered a message of the current session on it and the key is bound.
  without a new temporary key a reconnect sends `ping_delay_disconnect` at once, so the pong
  makes it ready without waiting for a call; with a new temporary key (a reconnect after -404 or
  near expiry, the move to the key made ahead on its own connection) the successful
  `auth.bindTempAuthKey` does. a new session the client starts on a connection (bad msg 17, 32,
  33) is reported the same way. the first connection is not reported: the session was opened for
  a call, which goes out on it
- a `new_session_created` that arrives while a report is owed, or that names a first message not
  later than the first packet sent after the report, is folded into it and emits no
  `SessionEvent.NewSession`; later ones still do
- `TelegramClient`: `Connected` of the main session of the home dc, while logged in, emits
  `ClientEvent.UpdatesGap`. a started `UpdatesManager` (counted in the internal
  `updateFollowers`) answers with `updates.getDifference`; without one the client calls
  `updates.getState` itself, one at a time
- `FakeTelegramServer.push` sends, per permanent key, only to the connection that last carried
  an api call other than `upload.*` file methods and `invokeWithoutUpdates`; pings and
  `auth.bindTempAuthKey` do not count, a closed connection loses the update.
  `updatesConnections()` counts the open connections updates go to

## why

the app only got new messages after the user did something. the updates page: "update events are
sent to an authorized user into the last active connection (except for connections needed for
downloading / uploading files). so to start receiving updates the client needs to init connection
and call api method". after a plain reconnect of the home main session (same session, new tcp
connection: network change and `reconnectNow`, a dead connection, the server closing it) the
session sent only pings, acks and re-sends, so telegram kept pushing to the old connection until
the app called something. nothing fired on such a reconnect: `SessionEvent` had only
`NewSession`, `AuthKeyInvalid` and `SaltsChanged`

the other paths that change the home connection:

- the move to a temporary key made ahead (journal 0068): a new session on the second connection
  whose first message is the binding. it emitted `NewSession` before, so `UpdatesManager` caught
  up, but an app without one did not; now it is a `Connected` after the binding
- -404 without pfs: a new session on the next connection, `NewSession` came with the first
  answer; now the reconnect is reported and that `new_session_created` is folded into it
- bad msg 17 (and 32, 33): a new session on the same connection; the unanswered calls are sent
  again in it, now also reported so missed updates are fetched
- the key exchange of the next temporary key runs plain messages on its own connection and binds
  only after the session moved there, so it cannot become the active connection before; file
  sessions carry only `upload.*` calls, which the page leaves out

why `updates.getDifference` and not a bare call: what telegram pushed to the old connection is
gone, so the catch-up is needed anyway and the same call makes the new connection active. why
the client checks for an `UpdatesManager` instead of always calling `updates.getState`: two calls
per reconnect for apps that use the manager. `updates.State` is five ints, `TelegramClient` still
keeps nothing of the `Updates` graph

why readiness waits for an answer: reporting at once on a reused temporary key that the server
lost would trigger a catch-up that ends in -404, then a second one after the new key's binding.
with the ping the -404 comes first and there is one report. why the fold of `new_session_created`
is sound: the caller's call after `Connected` is sent after the first packet that followed the
report, and requests older than `first_msg_id` are sent again in the new session by the session
itself, so that call runs in the new session and covers what the server lost

## based on

- https://core.telegram.org/api/updates#subscribing-to-updates
- https://core.telegram.org/mtproto/service_messages (`new_session_created`, `ping_delay_disconnect`)
- https://core.telegram.org/api/pfs

## verification

the three new client tests against the library at `c2491fb` (only the fake server and the tests
changed):

```
./gradlew --max-workers=2 -q :ktproto-client:test --tests '*UpdatesManagerTest.aReconnect*' --tests '*UpdatesManagerTest.aNewTemporaryKey*' --tests '*TelegramClientTest.updatesReachTheClientAgain*'
updatesReachTheClientAgainAfterAReconnectWithoutAnAppCall(): kotlinx.coroutines.TimeoutCancellationException: Timed out waiting for 10000 ms
aReconnectCatchesUpAndMakesTheNewConnectionReceiveUpdates(): kotlinx.coroutines.TimeoutCancellationException: Timed out waiting for 10000 ms
aNewTemporaryKeyAfterAReconnectCatchesUpOnce(): passed (a new temporary key always brought `new_session_created`)
```

`aNewTemporaryKeyAfterAReconnectCatchesUpOnce` first failed with the fix (2 differences instead
of 1): the log showed one report and one catch-up, the second difference was the short message
of a user the manager had not seen yet; the test now learns the user first, like
`liveUpdatesArriveOnceAndInOrder`. `aReconnectIsReportedOnceTheServerAnswersOnIt` first failed
on the `NewSession` of the first connection, which is reported as before; the test now checks it
and clears the events

with the fix, the touched classes three times:

```
./gradlew --max-workers=2 -q --continue :ktproto-session:test --tests '*FakeServerSessionTest' --tests '*TemporaryKeysTest' :ktproto-client:test --tests '*TelegramClientTest' --tests '*UpdatesManagerTest' --rerun   (x3)
run 1: ktproto-client tests 41 failed 0, ktproto-session tests 33 failed 0
run 2: ktproto-client tests 41 failed 0, ktproto-session tests 33 failed 0
run 3: ktproto-client tests 41 failed 0, ktproto-session tests 33 failed 0
```

```
scripts/check-all.sh --no-integration
BUILD SUCCESSFUL in 28s
tree shaking: ok (build/reports/tree-shaking.md)
cn.ellerotta.ktproto.client                   lines  93.1% (2074/2228)  branches  71.2% (1648/2315)
cn.ellerotta.ktproto.session                  lines  91.6% (836/913)  branches  72.3% (418/578)
TOTAL                                         lines  93.6% (3573/3819)  branches  72.5% (2380/3283)
ktproto-client (test)                         tests   115  skipped   0  failed   0
ktproto-session (test)                        tests    54  skipped   0  failed   0
TOTAL                                         tests   280  skipped   2  failed   0
```

(the first attempt failed in `:samples:r8-probe:mergeLibDexDebug`: the dexing transform state
under `ktproto-*/build/.transforms` of this worktree named class files of another checkout;
removing those build directories fixed it)

r8 probe, before (library at `c2491fb`) and after: 77 -> 79 kept top-level api classes (129 ->
132 with companions), release dex 325,052 -> 327,124 bytes; the two new top-level classes are
`functions.updates.GetState` and `types.updates.State`

```
./gradlew :integration-tests:integrationTest --rerun
AuthKeyExchangeIT: 6 PASSED (temporaryKeyIsRenewedAheadOnAnotherConnection among them)
ClientIT > configGzipAndPhoneMigration() SKIPPED, loginMessagesAndFiles() SKIPPED (no api id)
BUILD SUCCESSFUL in 30s
```

## left

- not checked on telegram itself: logged-in flows cannot run on the test dcs (NOTES, "blockers")
- not logged in, nothing is sent after a reconnect: a qr login sees an accepted token only at its
  next `auth.exportLoginToken` (at most a minute)
- a reconnect while a catch-up is in flight costs a second catch-up after the first returns
