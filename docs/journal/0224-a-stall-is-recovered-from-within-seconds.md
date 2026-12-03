# 0224. a stall is recovered from within seconds

## what

- quick acks (https://core.telegram.org/mtproto/mtproto-transports#quick-ack):
  - `MtProtoSession` sends every payload that carries a content message with the transport's quick ack flag and keeps
    its token (`EncryptedMessages.encryptWithToken`: the first 32 bits of the sha-256 `msg_key` is taken from, read
    little-endian, top bit set). a `TransportPacket.QuickAck` marks the messages of the payload as taken (`Pending.acked`,
    like a `msgs_ack`), counts its bytes (`MtProtoSession.deliveredBytes`), is a round trip sample for a payload of at most
    16 kb, and starts the wait for the probe's pong over
  - transport: `TransportCodec.readFromClient` and `encodeQuickAck`, and `MtProtoTransport.sendQuickAck`, for the server's
    end ([`MtProtoTransport.accept`] reads the client's flag); padded intermediate also takes the bare token of
    intermediate, as tdlib reads both alike. `DecryptedMessage.quickAckToken` for the fake server
- nothing is sent twice on one connection. the resend timer of 0145 (a message sent again on the same connection when
  nothing was read for 20 s) is gone. when a connection ends, what the server took (quick ack or `msgs_ack`) is not sent
  again: telegram sends its answer on the session's next connection, which gets a ping at once so the server sees the
  session there. it is not sent again while that answer can still come: once the next connection answers something
  (`onCurrentAnswered`), and again every `resendAfterMillis` (20 s) without the answer, the session asks the server
  (`msgs_state_req`, `askState`) and goes by its `msgs_state_info`
  (`onStateInfo`): not received (1 to 3) goes again with a new msg_id, as
  https://core.telegram.org/mtproto/service_messages_about_messages asks; received and answered (4 with +64, the answer
  lost on its way) goes again under its msg_id, which telegram answers from what it keeps; received and still running
  waits on. what the server did not confirm goes again at once on the new connection, as before, except after a stall
  (nothing answered since a call's ping went unanswered, `gettingThrough` false): then it waits in `sent` as `HELD` until
  something comes on the new connection (`releaseHeld`; its ping goes at once), because the bytes of the ended connection
  may still be in the stalled tunnel and reach the server, and a copy behind each new connection only queued there
- stall detection from the session's own round trip time (`RoundTripTimes`, replacing `AnswerTimes`):
  - `srtt` and `rttvar` like tcp's (https://www.rfc-editor.org/rfc/rfc6298) from the session's pongs, the quick acks of its
    small payloads and the steps of its temporary key exchanges. the wait for a call's pong is `srtt + 4 rttvar`, at least
    `SessionConfig.answerTimeoutMillis` (now 4 s, was 15 s) and at most `maxAnswerTimeoutMillis` (new, 16 s), 2 s more
    after each stall in a row, back to the smoothed time with the next pong. before the first sample it is the floor.
    each session has its own: `AnswerTimes` was shared by the sessions of a dc and took a slower answer at once
  - only the probe's pong answers the probe. any new message cleared it before, an update push too
  - payloads ahead of the probe that the server did not confirm add the time they take at 4 kb/s, when they are over
    16 kb and the server sends quick acks in the session: a 128 kb part's pong comes only after the part
- past the wait (`stall`):
  - a connection that worked before or still receives stays open and is read on, and the loop dials a second connection
    beside it (`hedges`, `dialBeside`). once something comes back on it (`moveCalls`), the calls of at most 16 kb the
    server did not confirm move to it under their msg_ids: a stall of every connection does not queue a copy behind each
    new one (telegram answers a msg_id once and from its cache after); bigger calls (upload parts) stay on the first one.
    the first one (`draining`) is read until nothing came on it for an answer timeout, or 60 s while calls of its own are
    out; then its calls go on as those of any ended connection
  - a file session dials beside only a connection that still receives; one that worked and gets nothing at all is
    waited on up to 60 s: in a whole-link stall every hedge read nothing, counted as a failed media address and moved
    the session to the regular address with a new temporary key, its parts sent again under new ids
  - while the first one still receives and the second did not open (a failed dial), another one is tried at the next
    timeout; a connection that never answered, or got nothing since the second was asked for, is closed
  - the connection loop reads each connection in a coroutine of its own (`Reading`, `read`), so it can dial while it reads
- `gettingThrough` is false from a stall until something the session sent is answered (a result, a pong, an ack, a
  quick ack); a push no longer sets it
- waits after a failure:
  - the main session dials again after the fixed `reconnectDelayMillis` (1 s) after a connection that got no answer and
    after a temporary key exchange that timed out. `SessionConfig.fileSession` (set by `TelegramClient` for download and
    upload sessions) keeps the growing wait of 0216 for them; a failed connect still backs off in every session
  - a key exchange step waits `RoundTripTimes.exchangeStepTimeout`: four round trips of the session between the floor and
    three quarters of the cap (4 to 12 s by default, the most before the first sample), not a fixed 15 s; each step's
    answer is a round trip sample (`AuthKeyExchange.onRoundTrip`). only the main session's exchange sets `gettingThrough`
    false
- testing: the fake server sends quick acks (`SessionBehaviour.quickAcks`, on by default; `FakeTelegramServer.quickAcksSent`)
  and keeps an answer whose connection ended before it went out for the session's next message on any connection, as
  telegram does (`answer delivered on a later connection`); it answers `msgs_state_req` (4, +32 +64 once answered, 2 for
  an rpc it never got; `msgs_state_req` event), `SessionBehaviour.forgetNextRpc` quick-acks an rpc and drops it,
  `loseNextAnswer` runs one and loses its answer; its msg_ids are unique across connections (`nextMessageId`);
  `LatencyProxy.stall`, `uplinkStall`, `downBytesPerSecond`, `dropAfterUpBytes`

## why

a tester on a phone vpn over beeline lte (`/Users/ian/miogram/.qa/tester-1201/PLAN.md`, items p0 and p1; logs `/tmp/tester2/`,
`/tmp/tester/`): latency of 9 to 70 s under load, 10–14 kb/s up, one 36 s stall in which nothing came at all, and a speed
test at the time showed 4.45 mbit/s down and 0 up. "if it lags once, it's completely dead"

- one answer of about 10.9 s (the main session's, behind upload parts) set the dc's `AnswerTimes`, and every session
  then waited 43.7 s and 60 s before giving up a connection (0.2.8 log lines 1942 and 1977; 44.5, 78.3 and 78.5 s in
  0.2.7)
- the main session never noticed: pushes kept arriving on its connection while ReadHistory waited 40.8 s, SaveDraft
  69.9 s and UpdateStatus 60 s on a choked uplink, and each push cleared the probe
- `SaveFilePart` went out up to four times on one stream (19:48:52, 19:49:08, 19:49:28, 19:49:48) and a GetFile five times:
  the resend timer sent a part again on its connection when nothing was read for 20 s, behind the first copy
- every reconnect sent each 128 kb part again from its first byte, and nothing told what the server already had
- after a stall the waits grew to 16.3 and 17.4 s (36 s in 0.2.7), and key exchange steps timed out at 15 s six times
  (51 in 0.2.7); once allowed, the exchange took 1.3 s
- telegram android's tgnet: 4 s connection timeout, 2 s more per timeout up to 16 s, a fixed 1 s redial of the generic
  connection, quick acks, and a request never sent again on the connection it went out on (its `connectionToken`)

closing a connection that still receives because writes do not drain does not fix an uplink that carries nothing and
loses the downlink that works, so a stalled connection is kept as long as it receives; the second connection helps when
only that connection's flow is stuck (a vpn flow or tcp backing off), and it costs a tcp connect and a few hundred bytes

## based on

- https://core.telegram.org/mtproto/mtproto-transports#quick-ack
- https://core.telegram.org/mtproto/service_messages#deferred-connection-closure--ping
- https://core.telegram.org/mtproto/service_messages_about_messages#acknowledgment-of-receipt and
  #request-for-message-status-information (re-send with a new msg_id what the other party did not get)
- https://www.rfc-editor.org/rfc/rfc6298
- telegram android tgnet (`ConnectionSocket::checkTimeout`, `Connection::onDisconnectedInternal`, `RequestFlagNeedQuickAck`,
  `connectionToken`), as summarised in `.qa/tester-1201/PLAN.md` section 3

## verification

on the build pc, through the app worktree's runner, ktproto rebased on main 430d17b (journals 0223, 0226, 0227, 0228).
the first version of this change failed `UploadPaceTest.aStallInTheMiddleLeavesOnePartWaitingAndTheMainSessionFirstAfterIt`:
369 kb up and the read answered 8.39 s after the stall (bound 8 s; main: 304 kb, 6.0 s). with the protocol log on, a
new upload session's first connection had written a 32 kb part into the tunnel 1 s before the stall; it never answered,
was closed after the 4 s answer timeout, and the part (not confirmed) went again on each of the next connections, dialed
at 100, 233 and 412 ms of backoff into the same stalled one-queue uplink: three copies, about 96 kb, ahead of the main
session's read written 18 s into the stall. the held calls (`HELD`) fixed it; asking the server (`msgs_state_req`)
replaced the re-send of confirmed calls after 20 s, which had not been the cause here

```
./gradlew :ktproto:ktproto-session:test :ktproto:ktproto-transport:test :ktproto:ktproto-client:test (from the app)
ktproto-session: 111 tests, 0 failed; ktproto-transport: 33, 0 failed; ktproto-client: 324, 0 failed
upload pace: 234 kb at 12 kb/s with a 36 s stall in 59304 ms, 273 kb up, the read answered 495 ms after the stall
```

before that, `FakeServerSessionTest.aConnectionThatStillReceivesIsKeptWhileNoUplinkWorks` failed in 2 of 4 full runs and
often alone: once the uplink was back the first connection's quick ack and pong came, but not the call's result. with
the server's events and the client's repeats logged, the answer on the first connection had msg_id 6b0f52d24b851eb9, the
same as the pong the server sent on the new connection in the same millisecond, and the session dropped it as a repeat:
each `ServerConnection` numbered its messages on its own. the fake server now gives out msg_ids server-wide
(`FakeTelegramServer.nextMessageId`), as telegram numbers a session's messages together; 10 of 10 runs alone passed, then
the full run above. `TemporaryKeysTest.aSessionThatMovesToTheOtherKindOfAddressGoesOnWithTheKeyBoundThere` had failed
with a `ConcurrentModificationException` (its assertion message iterated the synchronized log while the session wrote to
it); it and `callsRunOnABoundTemporaryKey` copy the log under its lock, green in that run

`DownloadTest.aMediaAddressThatWorksBetweenSilentConnectionsKeepsTheFileSessions` failed once in a full run (10 file
connections, 8 of them to the media address) and passed in two other full runs and 3 of 3 alone; it passed 3 of 3
alone on the first version too. `DownloadTest.expiredFileReferencesAreRefreshedOnce` and
`fileMigrationMidDownloadMovesTheWorkers` failed once each in a full run and passed after, as on main.
`UploadTest.anUplinkStallUnderAnUploadKeepsTheFileSessionsOnTheMediaAddress` asked for at least two connections ended by
the stall, which held only when an upload session opened during it; on an idle build pc it failed for the first version
too (no connection ended: the warm session waits on its connection while its part is out). it now asks for at least
one media connection and still for none to the regular address

the app's connection and upload tests against this tree (`ConnectionStatusTest`, `ConnectionKeeperTest`,
`MusicBackgroundTest`, `FileDownloadTest`, `OutgoingUploadsTest`, `CancelSendingFlowTest`, `OutgoingQueueFlowTest`,
`InFlightTest`, `MediaStreamTest`, `NetworkWatchTest`, `OutgoingQueueTest`): 57 tests, 0 failed, once
`theForegroundReplacesAConnectionThatDiedInTheBackground` looks for the second connection beside the dead one instead
of "nothing received". `connectingEndsAsSoonAsTheNetworkComesBack` took 20 s with the first version (a call confirmed
before airplane mode waited `resendAfterMillis` for an answer lost with the connection) and never ended while the session
only asked after 20 s and waited on "received"; asking once the new connection answers, and sending a call whose answer
the server generated (4 +64) again under its msg_id, made it pass

red first for the stall detection, on main with only the testing infrastructure (fake server quick acks, `LatencyProxy`,
the codec's server side) and the new tests (`maxAnswerTimeoutMillis` replaced by 16 s, `fileSession` dropped, which main
does not have):

```
./gradlew -p ../ktproto :ktproto-session:test --tests <the new and changed stall tests> ...
10 tests completed, 8 failed
anUplinkStallMovesSmallCallsToANewConnectionWithinSeconds, aPartTheServerQuickAckedIsNotSentAgainAfterAReconnect,
aSlowButLiveConnectionKeepsItsAnswers, aCallAnswered45SecondsLateOnALiveConnectionIsSentOnce,
oneSlowAnswerDoesNotStretchTheNextStallDetection, aPathThatNeverAnswersIsDialedAgainAfterAFixedSecondByTheMainSession
  (expected <[4000, 6000, …, 16000]> but was <[15000, 30000, 60000, …]>),
aCallOnAConnectionThatDiedGoesOnASecondConnectionAfterTheAnswerTimeout,
TemporaryKeysTest.aKeyExchangeDuringAStallFinishesSoonAfterIt (the key came 10266 ms after the stall)
```

green, the same 10 pass (in the full runs above), the key 1.5 s steps. the first version of the hold test
(`aPartTheServerDidNotConfirmWaitsAfterAStallUntilANewConnectionAnswers`) showed the intermediate connections taking only
the ping; it failed only on its log line, as the server had not seen the session and `new_session_created` sent the part
again instead, and now lets the first connection's bytes reach the server

the photo of the tester's link (`UploadTest.aPhotoOverATwelveKilobyteUplinkGetsUpSoonAfterA36SecondStall`: 234 kb, 12
kb/s up, 150 ms one way, nothing either way for 36 s from 6 s in, `LatencyProxy.stall`), both on 430d17b, without the
change only the test and `LatencyProxy` copied in:

| | time | bytes up |
|---|---|---|
| main 430d17b | 64.9 s | 309,512 |
| this change | 58.8 s | 243,904 |

(the first version of this change: 67.2 s, 342,544 bytes.) the stall and the bytes take 56 s, so the way back after the
stall is about 3 s instead of 9; the photo of the tester's log took 164.6 s. `UploadPaceTest`'s stall on main 430d17b in
the same run: 62.0 s, 304 kb up, the read 6.0 s after the stall; with this change 59.3 s, 273 kb, 0.49 s.

real test dc 2 (`AuthKeyExchangeIT.temporaryKeyIsBound`, obfuscated intermediate): `<- quick ack for msg … after 105 ms`,
`after 89 ms`, the binding and a container answered on the same connection. `theServerQuickAcksOverEveryTransport` and
`encryptedSessionRpcs` timed out in the permanent key exchange at the test dc in that run (15 s steps of
`AuthKeyExchange`'s default, not this change's path)

## left

- a 128 kb part the server never confirmed is still sent again from its first byte when its connection ends; smaller
  parts (journal 0227) make that cheaper
- quick acks were checked against the fake server only; telegram android uses them on every transport, the padded
  intermediate form is taken both ways in case a server sends the bare token
- `deliveredBytes` is not yet what the upload pacing of 0227 measures the uplink by
