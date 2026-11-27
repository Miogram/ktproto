# 0216. a throttled path gets time to answer, and its sessions stop dialing every second

## what

- `MtProtoSession`: the answer timeout of the ping a call takes along adapts. `SessionConfig.answerTimeoutMillis` (15 s,
  was 7 s) is the least wait; four times the dc's recent answer time when that is longer; doubled after each connection
  in a row that got no answer (twice at most); never over 60 s (`answerTimeout`, `ANSWER_TIME_FACTOR`,
  `MAX_ANSWER_DOUBLINGS`, `MAX_ANSWER_TIMEOUT_MILLIS`). bytes of a frame still arriving extend it as before (journal
  0141)
- `AnswerTimes` (new, `@InternalKtprotoApi`): the time from a call's ping to the first message back that no slow frame
  held up; a slower answer counts at once, each faster one takes a quarter off. `TelegramClient` hands one per dc to
  every session of the dc, so a new file session starts from what the main session saw
- while a call's ping waits, its own timeout judges the connection, not the 30 s rule (ping interval plus grace), which
  could be shorter now; the 30 s rule of an idle connection waits while bytes of a frame arrive (`receivedBytes`)
- a connection the session ended because the ping got no answer (`unansweredConnection`) waits like a failed connect:
  `reconnectDelayMillis` (1 s) doubling to `maxReconnectDelayMillis` (30 s) until a message decrypts again, instead of
  0210's fixed second; so does a temporary key exchange that timed out ("timed out waiting for the server"). a
  connection the peer ended before a byte came (0210's vpn) still waits 1 s, a connection that worked for a second is
  still dialed again at once
- every wait past the first step is up to a quarter longer at random (`pause`), so the sessions of a dc that failed
  together do not dial together
- `MtProtoSession.gettingThrough`: false from a connection that got no answer (or a key exchange that timed out) until a
  message decrypts, true again when the session closes; a new connection of a session that is not getting through
  pings at once to find out. `TelegramClient`'s file sessions wait for the main session of their dc (else of the home
  dc) to get through before they dial (`awaitMainSession`, log line "the main session of dc 2 gets no answer: a file
  session of dc 2 waits for it before dialing")
- testing: `LatencyProxy.blackholeNew` (client tests): new connections taken and nothing let through

## why

the owner's phone (pixel 10 pro, lte in russia with a vpn on, build 1189, `/tmp/connlog-1189/`) showed "Chats" and
"Connecting…" in turns: logcat has `connection updating, after 7001 ms` and `connection connecting, after 1009 ms` in
turns from 17:21:32 to 17:22:52, and the main session (`d6bc8325684ba053`) connected every 8 s: `17:21:24.541`,
`17:21:32.568`, `17:21:40.584`, `17:21:48.596` … `17:22:52.785`, again 17:27:45 to 17:28:33. from 17:20 to 17:34 the protocol log
has 906 connects of 32 sessions (the main session, download and upload sessions of dc 2 and dc 4), 878 `nothing
received 7000 ms after a call, reconnecting`, 916 `… sent nothing on the last connection, trying the next address
first`, 45 `temporary key exchange failed: timed out waiting for the server` and 16 `connection N ready`; the attempts
counted past 130 (`next connect in 1 s, attempt 129` at 17:30:02.539).

the requests reached telegram: the log has 647 `<- rpc_result for unknown request …`, answers that came on a later
connection of the session for calls sent on one the watchdog had ended. by the time in their msg_id 333 of them came
more than 7 s after the call, 182 more than 15 s, 113 more than 30 s. replies were slow, not lost: some still came on
the connection they belonged to (`17:33:13.422 <- object 0x74ae4240`, 16 `connection N ready` in the window). the 7 s
of journal 0141 ended nearly every connection before its answer could come, 0210's fixed second dialed the next one at
once, and the main session and the file sessions did so in parallel: about one new connection a second to dc 2's
addresses, each sending its ping and calls again, while the network throttled them all

tdlib and telegram desktop take a few seconds while online, rtt-based. tcp's retransmission timeout grows the same way
(rfc 6298: the smoothed rtt plus four times its variance, doubled after a timeout, bounded)

## based on

- the owner's logs (`/tmp/connlog-1189/logcat.txt`, `protocol-log.txt`, `about.txt`: network cellular, vpn)
- journals 0141 (the answer timeout), 0149 L5 (only a message that decrypted proves a connection), 0210 (a dial a second
  after a silent connection), 0153 (the dialer moves on after a silent address)
- https://core.telegram.org/mtproto/service_messages#deferred-connection-closure--ping, rfc 6298

## verification

on the build pc through miogram's included build (`/tmp/wt-connecting`, `includeBuild("../ktproto")`), jvm:

- `./gradlew :ktproto:ktproto-session:test :ktproto:ktproto-client:test --continue`: session `94 tests completed, 2
  failed`, client `302 tests completed, 1 failed`, `BUILD FAILED in 8m 38s`. the new tests passed
  (`anAnswerTenSecondsLateCompletesTheCallOnItsConnection`, `aPathThatNeverAnswersWaitsLongerOnEachConnectionAndDials
  LessOften`, `fileSessionsDoNotDialWhileTheMainSessionGetsNoAnswer`, and `aConnectTheNetworkSwitchAbortedIsTriedAgain
  AfterTheFloor` with its jittered waits). failed: `OnPathAttacksTest.aReplayDoesNotHoldACallPastTheAnswerTimeout`
  (it counted to the old 7 s: now four replays 3 s apart, then the 15 s) and `aReplayedPacketIsNoSignOfLifeAndIsNot
  AcknowledgedAgain` (its last replay came in the moment the 30 s were up, bytes the actor had not taken yet that the
  new idle rule took for a frame arriving: the replay now goes before the clock moves), both `Timed out waiting for
  5000 ms`; and `DownloadTest.fileMigrationMidDownloadMovesTheWorkers` (`Expected value to be true` at line 157: no part
  was fetched from dc 1, the test took 0.64 s; it touches no rule of this change, so a race of the parts with the move
  is likely, and it passed in the run below)
- with the two tests changed, `./gradlew :ktproto:ktproto-session:test :ktproto:ktproto-client:test --tests
  '*DownloadTest*' --tests '*ParallelSessionsTest*' --tests '*ReconnectTimingTest*' --continue`: `BUILD SUCCESSFUL in
  2m 53s`, session 94 tests 0 failures, the three client classes 0 failures; `deadSocketUnderACall` passed within its
  15 s plus 2 s (the test took 17.8 s), `fileSessionsDoNotDialWhileTheMainSessionGetsNoAnswer` took 7.9 s,
  `aPathThatNeverAnswers…` 7.2 s
- the app's `:data:ktproto:testDebugUnitTest` and its connection tests: see miogram journal 1066

## left

- the answer time is measured from a ping that went out with a call: a dc that answers pings fast and one call slowly
  is judged by the pong, as before
- `gettingThrough` follows only connections the session ended for no answer and key exchanges that timed out: a vpn
  that ends every connection (0210) or connects that fail do not hold the file sessions back
- the temporary key exchange keeps its 15 s per step
- bytes the reader has read but the actor has not taken yet count as a frame arriving: a replay that comes in the moment
  a timeout is up buys the connection one more round of it
