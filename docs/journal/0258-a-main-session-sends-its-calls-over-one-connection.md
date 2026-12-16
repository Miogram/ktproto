# 0258. a main session sends its calls over one connection

## what

- `MtProtoSession`: a main session (`SessionConfig.fileSession` false) no longer sends calls over two connections at once.
  while the connection before the current one is still read (`draining`: the stalled one a second connection was dialed
  beside, kept across a reconnect of the second), the current one takes pings and service messages alone; the calls made
  meanwhile, and those moved or held for it, wait in the session (`switching`, `flush`). once something comes back on the
  current connection, the other one closes (`moveCalls`: "connection N answered: connection M closes, a main session's
  calls go over one connection") and every call goes on the current one, those the server did not confirm under their
  msg_ids, which telegram answers from what it keeps for them. a reconnect while one is read beside sends a ping at once,
  so it can answer. file sessions keep both connections and move only their small calls, as before (journal 0224)

## why

a tester (miogram 0.3.6 build 2080, ktproto 123bd1a, pixel 11 pro, android 17, three accounts, cellular through a vpn
whose tun address is 26.26.26.1, miogram journal 1724) was logged out while recording a voice message. the protocol log
(`protocol-log-previous.txt`) of the account's main session of dc 2 (`session adfbce1515436db5`):

```
22:54:30.650  no pong 4000 ms after a call (srtt 108 ms, rttvar 16 ms), nothing arrives: dialing a second connection beside connection 1
22:54:30.652  connection 2 opened beside connection 1
22:54:32.185  <- quick ack for msg 6b22d052a51eb85c after 5540 ms        (calls of 22:54:26 on connection 1)
22:54:32.253  <- result Messages … 22:54:32.315 <- result UserFull       (answered on connection 1)
22:54:32.344  -> SetTyping (msg 6b22d0585810624c, seq 435)               (on connection 2)
22:54:35.080  -> GetDifference (msg 6b22d05b147ae144, seq 437)           (on connection 2)
22:54:36.658  nothing received 6000 ms after a call, reconnecting        (connection 2)
22:54:37.664  connected (session adfbce1515436db5)                       (connection 3, connection 1 still read)
22:54:45.693  the connection beside the current one ended: connection closed by peer
```

for 15 s the main session's calls went over a second and then a third connection while the first, which had carried its
calls and still brought their answers and pushes, stayed open. that is the case of telegram's error page word for word:
`AUTH_KEY_DUPLICATED` "is only emitted if any of the non-media DC detects that an authorized session is sending requests
in parallel from two separate TCP connections, from the same or different IP addresses", and /api/datacenter
("parallel sessions"): more sessions than `tmp_sessions` towards the home dc make "the server … terminate all sessions
[with] an AUTH_KEY_DUPLICATED error". over a vpn the second connection may leave from another exit address. after the vpn
came back (22:54:45.640 "the default network works again") the session's held `GetDifference` got the answer the server
had kept for its msg_id (22:55:01.027 `result Difference`), and the first new call of the login, a download session's
`GetFile` on its first connection (`session 3ccb966504add11b`), got `rpc_error 406 AUTH_KEY_DUPLICATED` at 22:55:01.432.
a session's calls over two connections at once is what the page forbids, whatever the stall. ktproto's own fake ends a login
the same way (`SessionBehaviour.rejectParallelMainSessions`, journal 0199), but no test had stalled a main session under it

a hedge over two connections stays for file sessions: their transfers on media addresses are exempt ("dedicated file
transfer sessions on media DCs are exempt and may always be opened in parallel")

## based on

- https://core.telegram.org/api/errors#406-not-acceptable
- https://core.telegram.org/api/datacenter#parallel-sessions
- https://core.telegram.org/mtproto/service_messages_about_messages (a msg_id is answered once, resent answers come from
  the server's store)

## verification

failing first, the tests on 123bd1a with the main change left out, on the build pc through the app's wrapper:

```
MIOGRAM_PC=1 /tmp/wt-gifts-gradle.sh -Pkotlin.daemon.jvmargs=-Xmx5g --continue :ktproto:ktproto-session:test --tests 'cn.ellerotta.ktproto.session.FakeServerSessionTest.aMainSessionNeverSendsCallsOverTwoConnectionsAtOnce' --tests 'cn.ellerotta.ktproto.session.FakeServerSessionTest.anUplinkStallMovesSmallCallsToANewConnectionWithinSeconds' …
FakeServerSessionTest > aMainSessionNeverSendsCallsOverTwoConnectionsAtOnce() FAILED
    cn.ellerotta.ktproto.session.RpcException: 406 AUTH_KEY_DUPLICATED (help.getNearestDc)
FakeServerSessionTest > anUplinkStallMovesSmallCallsToANewConnectionWithinSeconds() FAILED
    org.opentest4j.AssertionFailedError: the first connection still open: […]
2 tests completed, 2 failed
```

`aMainSessionNeverSendsCallsOverTwoConnectionsAtOnce` replays the log with the fake's `rejectParallelMainSessions`: the
first connection's uplink stalls while pushes keep coming on it, the second is dialed beside it with a held uplink, a call
is made meanwhile, then the second's uplink is let go. before the change that call went on the second connection at once
and the fake ended the login. `anUplinkStallMovesSmallCallsToANewConnectionWithinSeconds`,
`aSlowButLiveConnectionHandsItsCallsToTheSecondOnce` (was `aSlowButLiveConnectionKeepsItsAnswers`) and
`MovedCallAnswerTest` pinned the first connection staying open for a main session; they now expect it closed once the
second answered, the call answered within seconds as before and run once by the server

with the change, the first run of the session suite (`:ktproto:ktproto-session:test`, and of the client
`TelegramClientTest`, `ParallelSessionsTest`, `UpdatesManagerTest`): 118 tests, 1 failed,
`aSlowButLiveConnectionKeepsItsAnswers` (`part.isActive`: the 20 kb part, sent again on the second connection, came back
at once from the server's store). it pinned the first connection of a main session staying open with the part on it and
was rewritten as `aSlowButLiveConnectionHandsItsCallsToTheSecondOnce`. then both suites:

```
MIOGRAM_PC=1 /tmp/wt-gifts-gradle.sh -Pkotlin.daemon.jvmargs=-Xmx5g --continue :ktproto:ktproto-session:test :ktproto:ktproto-client:test
BUILD SUCCESSFUL in 11m 13s
ktproto-session: 11 classes, 118 tests, 0 failed (FakeServerSessionTest 57, MovedCallAnswerTest 1, TemporaryKeysTest 12)
ktproto-client: 41 classes, 354 tests, 0 failed (TelegramClientTest 43, ParallelSessionsTest 8, UpdatesManagerTest 51,
DownloadTest, UploadTest and UploadPaceTest among them)
```

`./gradlew build` and `scripts/check-all.sh` were not run

## left

- the file sessions of a dc whose media addresses fail go over its regular address with the main session's bound
  temporary key and session ids of their own (journal 0214); they carry file transfers only, and telegram's page names
  only main sessions, so they stay
- the old connection may still be open at the server for a while after the client closed it on a black holed path; a
  vpn that restarts leaves that to the server, as for any client that reconnects
- not seen on a phone yet
