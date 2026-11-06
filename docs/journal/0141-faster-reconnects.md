# 0141. faster reconnects

## what

measured first, over a tcp proxy with a 100 ms round trip in front of the fake dcs
(`ReconnectTimingTest`, `LatencyProxy`), with the default `SessionConfig`:

| way back | before | after |
|---|---|---|
| resume: `connect()` after `disconnect()`, a missed message caught up | 683 ms (`connect()` returned after 682 ms) | 111 ms (`connect()` returned after 3 ms) |
| the server drops a connection that has been up a while, missed message caught up | 1250 ms | 224 ms |
| a call on a connection that died without a reset (black-holed) | 31142 ms | 7119 ms |
| a network change (`reconnectNow` over black-holed connections), caught up | 252 ms | 231 ms |

the proxy's connects are local, so a tcp handshake costs nothing in these numbers; on a phone
each new connection adds one round trip to every row. the "before" rows come from the first
version of the test on `main` (no 1.5 s pause after the setup, which only the dropped connection
row depends on: the old code waited 1 s there anyway)

where the time went and what changed:

- resume (an app that closed its connection in the background): a new `MtProtoSession` made a
  new temporary key (`req_pq_multi`, `req_DH_params`, `set_client_DH_params`: three round trips
  and a 2048 bit exponentiation), bound it (a fourth), sent `help.getConfig` with
  `initConnection`, and only the `new_session_created` in its answer made the updates manager
  ask for the difference: about six round trips before the catch-up even started, and every call
  of the app waited for `help.getConfig`
  - `DcSession.close` keeps the session's bound temporary key with its salts
    (`MtProtoSession.boundKey`, refreshed by the actor after every batch, `BoundTemporaryKey`),
    and the next session of the same dc, kind and permanent key starts with it (`resumeKey`):
    no key exchange, no binding. an expired key is replaced as before, a -404 still makes a new
    one, a key reset changes the permanent key id so the old one is not used
  - `connect()` after `disconnect()` with an unexpired `help.getConfig` (`lastConfig`, kept by
    `updateDcs`) opens the home session, emits `ClientEvent.UpdatesGap` at once (`resubscribe`),
    restarts the config timer and returns the cached config once the session is `Connected`;
    the `new_session_created` of that session no longer counts as a second gap
    (`DcSession.gapCovered`, set from `homeGapCovered`). the difference goes out with the first
    message. if the session closes for another reason than a disconnect, `connect()` falls back
    to `help.getConfig`
- a dropped connection waited 1 s before the first try, also after hours of working: a
  connection that got payloads and lasted at least a second (`STABLE_CONNECTION_MILLIS`) is now
  opened again at once; a failed connect or a connection that dropped sooner backs off as before
  (1 s doubling to 30 s), so a server that accepts and drops cannot make a busy loop
- a dead connection without a reset was only noticed after the ping interval plus 10 s of
  silence (30 s). now every call takes a `ping_delay_disconnect` along unless one is out already
  (`probe`), and when nothing at all arrives within `SessionConfig.answerTimeoutMillis` (7 s) the
  connection is replaced and the call sent again. a slow answer is fine, the pong comes first; a
  long frame that is still arriving keeps the connection (`Connection.bytesRead`, counted by
  `TcpConnection` under its buffer, passed through by the obfuscated and prefixed connections and
  `MtProtoTransport`). `MtProtoSession.checkConnection` / `TelegramClient.checkConnection` send
  such a ping without a call, for an app that comes back to the foreground. the idle rule (20 s
  pings, 30 s) stays
- `reconnectNow` (the network watcher's reaction to a new default network) ended a backoff and
  closed the current connection, but a connect under way, e.g. a syn sent over the wifi that just
  went away, ran into its 10 s timeout first. the loop now races the dial against the wake
  (`dial`) and gives it up; `TcpConnection.factory` closes the socket when its caller is
  cancelled, since a blocking connect ignores cancellation. a connect that comes back after a
  cancellation is closed
- the dialer tried a dc's addresses one by one with 10 s each: a black-holed ipv4 address held up
  ipv6 for the whole timeout. `Dialer` now races them like happy eyeballs (rfc 8305): the next
  address starts 250 ms after the one before or as soon as it fails, the first connection wins,
  the others are cancelled or closed. a tcp connect gives up after 5 s (syns at 0, 1 and 3 s)
  instead of 10

## why

the owner asked for faster reconnects where it is safe, the way telegram's clients do it:
telegram desktop races its test connections over ipv4 and ipv6 and restarts a connection that
gets no answer within a few seconds after a request, tdlib pings and disconnects on short,
rtt-based timeouts while the app is online, and the android client keeps its temporary keys
(even across restarts) instead of making a new one per connection

## based on

- https://core.telegram.org/mtproto/service_messages#deferred-connection-closure--ping
- https://core.telegram.org/api/pfs
- https://core.telegram.org/api/updates#recovering-gaps
- https://core.telegram.org/api/updates#subscribing-to-updates
- https://core.telegram.org/api/datacenter
- https://www.rfc-editor.org/rfc/rfc8305#section-5

## verification

before, on `main` (`fc91c87`) with only `ReconnectTimingTest` and `LatencyProxy` added:

```
/tmp/gw <worktree of main> :ktproto-client:test --tests '*ReconnectTimingTest*'
reconnect timing: network change: missed message caught up 252 ms at a 100 ms round trip
reconnect timing: dropped connection: missed message caught up 1250 ms at a 100 ms round trip
reconnect timing: dead socket: call answered 31142 ms at a 100 ms round trip
reconnect timing: resume: client ready 448 ms at a 100 ms round trip
reconnect timing: resume: connect() returned 682 ms at a 100 ms round trip
reconnect timing: resume: missed message caught up 683 ms at a 100 ms round trip
reconnect timing: resume: first call after connect() answered 798 ms at a 100 ms round trip
```

after, rebased on `36ac8f3`:

```
/tmp/gw /Users/ian/miogram/ktproto-fastreconnect build :koverXmlReport :koverHtmlReport :koverVerify :samples:r8-probe:assembleRelease :samples:r8-probe:assembleDebug
exit 0
scripts/tree-shaking-report.py: ok
scripts/coverage-summary.py
TOTAL                                         lines  93.4% (5034/5388)  branches  72.9% (3397/4657)
scripts/test-summary.py
build-logic (test)                            tests    10  skipped   0  failed   0
integration-tests (integrationTest)           tests     8  skipped   1  failed   0
ktproto-android (testDebugUnitTest)           tests     7  skipped   0  failed   0
ktproto-api (test)                            tests    22  skipped   0  failed   0
ktproto-client (test)                         tests   189  skipped   0  failed   0
ktproto-core (test)                           tests    28  skipped   0  failed   0
ktproto-crypto (test)                         tests    39  skipped   0  failed   0
ktproto-mtproto (test)                        tests    10  skipped   0  failed   0
ktproto-secret (test)                         tests     6  skipped   0  failed   0
ktproto-session (test)                        tests    75  skipped   0  failed   0
ktproto-testing (test)                        tests    12  skipped   0  failed   0
ktproto-transport (test)                      tests    13  skipped   0  failed   0
TOTAL                                         tests   419  skipped   1  failed   0
FakeServerSessionTest 33, TemporaryKeysTest 8, SessionCloseTest 3, DialerTest 4,
ReconnectTimingTest 4, UpdatesManagerTest 33, TelegramClientTest 23, PerfectForwardSecrecyTest 4: 0 failures
reconnect timing: network change: missed message caught up 231 ms at a 100 ms round trip
reconnect timing: dropped connection: missed message caught up 224 ms at a 100 ms round trip
reconnect timing: dead socket: call answered 7119 ms at a 100 ms round trip
reconnect timing: resume: connect() returned 3 ms at a 100 ms round trip
reconnect timing: resume: missed message caught up 111 ms at a 100 ms round trip
reconnect timing: resume: first call after connect() answered 221 ms at a 100 ms round trip
```

an earlier run gave 127, 305, 7296 and 241 ms. on the way: `TemporaryKeysTest`'s jumping clock
(30 minutes at once) looked like a call without an answer, so `JUMPING_CLOCK` sets the answer
timeout as high as its ping interval; `SessionCloseTest.aConnectionOpenedAfterCloseIsClosed`
caught a connect that ignored the cancellation of a closed session and was not closed (`dial`
closes it now); `TelegramClientTest.disconnectDuringConnect...` held `help.getConfig` of the
second connect, which a fresh config no longer fetches, so it lets the config expire first. the
fake server runs the messages of a connection one after another, so a held call kept the pong
behind it; the ping goes first in its container now (telegram answers pings at once anyway)

the app on this library (Miogram journal 0509, an app worktree whose `ktproto` sibling is this
worktree): `:data:ktproto:testDebugUnitTest` 180 tests, 0 failures; `:app:testProdDebugUnitTest`
496 tests, 1 skipped, 0 failures. the first full app run had `DialogsLiveTest.followsMessagesReadsAndPinsWithoutReloading`
time out (15 s) under the load of the whole suite; it passed alone (1 of 3 tests, 0 failures)
and in the second full run (1.23 s)

## left

- the timings come from a proxy on one machine; numbers from a phone (wifi to lte, airplane
  mode off) are not measured
- a temporary key is still not stored across process starts
