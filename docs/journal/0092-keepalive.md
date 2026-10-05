# 0092. pings every 20 s, a dead connection noticed after 30 s

## what

- `SessionConfig.pingIntervalMillis` defaults to 20 s (was 60 s) and
  `pingDisconnectDelaySeconds` to 35 (was 75)
- the dead connection check follows the ping interval with a grace of 10 s (was 15 s): no data
  for 30 s by default closes the connection and the session opens a new one
- download and upload sessions use the same config, so they ping alike; they still close after
  `ClientConfig.fileSessionIdleMillis` (60 s) without a call, nothing changed there
- test `FakeServerSessionTest.aConnectionThatStopsAnsweringIsReplacedAfterThePingIntervalAndGrace`:
  a connection wrapper (`SilenceableConnection`) that drops all incoming data without closing
  the socket, like a vpn that lost its route, and a test clock. 29 s after the silence the
  connection is kept (and the ping reached the server), at 31 s a second connection is opened
  and a call completes on it

## why

on the phone (prod servers, behind a vpn that aborts connections often) a connection cut
without a reset went unnoticed for up to 75 s: a ping every 60 s and a reconnect only after
60 s plus 15 s without data. updates telegram sent meanwhile went to the dead connection. with
a ping every 20 s and 30 s without data the client gives up on it first; the server, told
`disconnect_delay` 35, closes its side 5 s later at most, so neither side keeps a half dead
connection for long

## based on

- https://core.telegram.org/mtproto/service_messages#ping-messages-ping-pong
- https://core.telegram.org/mtproto/service_messages#deferred-connection-closure--ping: the
  server closes the connection `disconnect_delay` seconds after a `ping_delay_disconnect` unless
  the next one comes; the page's example is a ping every 60 s with 75 s, the values are the
  client's choice. 35 s keeps the example's 15 s for a late ping
- https://core.telegram.org/api/updates#subscribing-to-updates: updates go to the last
  active connection, so a dead one loses them until it is replaced

## verification

- the new test on the old defaults (`MtProtoSession.kt` stashed):
  `org.opentest4j.AssertionFailedError: expected: <20000> but was: <60000>`
- after the change,
  `./gradlew --max-workers=2 :ktproto-session:test --tests 'cn.ellerotta.ktproto.session.FakeServerSessionTest' --rerun`
  three times: `26 tests 0 failures 0 errors 0 skipped` each run (14.0 s, 14.1 s, 15.5 s)
- `./gradlew --max-workers=2 :ktproto-session:test :ktproto-client:test` then
  `scripts/test-summary.py`:

```
ktproto-client (test)                         tests   116  skipped   0  failed   0
ktproto-session (test)                        tests    58  skipped   0  failed   0
TOTAL                                         tests   174  skipped   0  failed   0
```

## left

- the grace is a constant (10 s); an app that sets a ping interval close to its disconnect delay
  gets a check after the server already closed the connection, which still ends in a reconnect
