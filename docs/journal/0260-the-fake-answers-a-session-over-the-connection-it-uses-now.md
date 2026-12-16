# 0260. the fake answers a session over the connection it uses now

## what

- `FakeTelegramServer` keeps, per session, the connection its last message came on (`sessionUses`, `connectionOf`), and
  `ServerConnection.onRpc` sends an answer there when the session moved to another open connection since the call came
  ("answer delivered on another connection of the session"); the answer of a session without an open connection still
  waits for its next one (journal 0231). telegram answers a session, not a connection: "a response to a query is not
  necessarily returned through the same connection that carried the original query"
  (https://core.telegram.org/mtproto/description#session)
- nothing changes in the client

## why

after journal 0258 the app's `ReactionsFlowTest.aReactionLongPressedInCommentsShowsWhoChoseItAndItsSet` timed out every
time. the test holds `messages.getCustomEmojiDocuments` (`FakeTelegram.holdCustomEmoji`) until the
reactors list showed. the fake runs the messages of a connection one after another, so the held call kept everything
behind it on that connection unanswered, the ping of the next call too. the protocol log of the failing run:

```
-> GetCustomEmojiDocuments (msg 6b22ef8c98106254, seq 159)
<- pong 9186290153591294744
-> ping_delay_disconnect (msg 6b22ef8c9ef9db20, seq 161)
-> GetMessageReactionsList (msg 6b22ef8c9ef9db24, seq 163)
no pong 4001 ms after a call (srtt 6 ms, rttvar 9 ms), nothing arrives: dialing a second connection beside connection 1
connection 2 opened beside connection 1
connection 2 answered: connection 1 closes, a main session's calls go over one connection
asking the server about 1 calls it took on a connection that ended, no answer since
…                                                                                 (the test lets the call go)
asking the server about 1 calls it took on a connection that ended, no answer since    (20 s after the first ask)
re-sending GetCustomEmojiDocuments 7719996098392121940, taken on a connection that ended: the server answered it and the answer was lost (state 100)
<- result vector of 1
```

before journal 0258 the first connection stayed open beside the second and the answer came on it. now the main session
closes it, and the fake wrote the answer onto the connection the client had closed, where it was lost; the client had it
only after its second `msgs_state_req`, 20 s later, and the set never showed within the test's wait. telegram sends the
answer over the session's connection of the moment, so the fake now does too. a slow call on telegram does not hold the session's pings either, so
the switch itself is an effect of the fake's one message at a time, which stays: other tests count on that order

## based on

- https://core.telegram.org/mtproto/description#session

## verification

failing first, the new `FakeServerSessionTest.aCallTheServerHoldsIsAnsweredOnTheConnectionTheSessionSwitchedTo` on
`0135072` with the fake unchanged (a held `help.getConfig`, a call after it whose ping waits behind it, the switch, then
the held call let go with no clock moving):

```
MIOGRAM_PC=1 /tmp/wt-gifts-gradle.sh -Pkotlin.daemon.jvmargs=-Xmx5g --continue :ktproto:ktproto-session:test --tests 'cn.ellerotta.ktproto.session.FakeServerSessionTest.aCallTheServerHoldsIsAnsweredOnTheConnectionTheSessionSwitchedTo'
FakeServerSessionTest > aCallTheServerHoldsIsAnsweredOnTheConnectionTheSessionSwitchedTo() FAILED
    kotlinx.coroutines.TimeoutCancellationException: Timed out waiting for 5000 ms   (the held call's answer)
```

with the change:

```
MIOGRAM_PC=1 /tmp/wt-gifts-gradle.sh -Pkotlin.daemon.jvmargs=-Xmx5g --continue :ktproto:ktproto-session:test :ktproto:ktproto-client:test :ktproto:ktproto-testing:test :app:compileProdReleaseKotlin :data:ktproto:testDebugUnitTest --tests … :app:testProdDebugUnitTest --tests … (22 classes)
ktproto-session 119 tests, 1 failed: aCallTheServerTookOnAConnectionThatEndedIsAskedAboutAndNotSentAgain (it looked for
  `answer delivered on a later connection`; the answer now goes out on the session's next connection as soon as it is
  open, `answer delivered on another connection of the session`, and the test takes either)
ktproto-client 354 tests, 0 failed; ktproto-testing 13, 0; :app:compileProdReleaseKotlin passed
app 150 tests, 4 failed: ProfileFlowTest.aGroupsMuteIsInTheMoreMenuTheVoiceChatInItsSquare (passed in the two runs
  after), ProfileFlowTest.aStickerPostIsDrawnInTheCardLikeACustomEmoji, SafetyFlowTest.theBlockedListUnblocksAndPicksSomeoneToBlock,
  SafetyFlowTest.aStoppedBotIsAmongTheBlockedAndIsUnblockedThere; ReactionsFlowTest 15 tests, 0 failed
the three that failed again fail the same with the fake of 0135072 and with the session and client of 123bd1a
(ProfileFlowTest and SafetyFlowTest alone: 24 tests, the same 3 failed each time): not ktproto's
then `:ktproto:ktproto-session:test` again: BUILD SUCCESSFUL in 2m 17s, 119 tests, 0 failed
```

## left

- the fake still answers the messages of one connection one after another; a held call keeps the session's pings
  unanswered, which telegram does not
