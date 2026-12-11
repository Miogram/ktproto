# 0255. the answer to a moved call is the call's

## what

- a call queued to go again under its msg_id (`resendSameId`: moved to the connection dialed beside a stalled one,
  `moveCalls`; held after a stall, `releaseHeld`; asked for again after `msgs_state_info` or `msg_resend_req`) leaves `sent`
  until the next flush writes the copy. an `rpc_result` for its msg_id that came in that gap found neither `sent` nor
  `resent` and was dropped as `rpc_result for unknown request`. now `onRpcResult` looks in that queue too
  (`queuedAgain`): the answer completes the call and the copy is never written
- a quick ack or `msgs_ack` of such a call (also as part of an acknowledged container) takes it out of the queue as well
  (`takenBeforeResend`): the server has it, so it waits in `sent` for its answer instead of going again. on the
  connection it went out on, if that connection is still the current one or the one beside it; otherwise as a call
  `orphan` keeps after its connection ended (`connection = 0`, its state asked once the current connection answers, then
  every `resendAfterMillis`)
- a `msg_resend_req` from the server for such a call changes nothing: it is queued already

## why

a tester (miogram, pixel 7, ktproto 0.5.1-c8c39f9) sat on the app's "Updating…" title for about 2.5 minutes. her protocol
log: `GetDifference` went out on connection 1, `no pong 4001 ms after a call`, a second connection was dialed beside it
and `6 calls moved from connection 1 to connection 2`. in the same round of the actor, before the flush, the answers to
four of the moved calls came, `GetDifference`'s among them: `rpc_result for unknown request` four times. they were
acknowledged with the rest (`msgs_ack 9`), and the copies went out under the same msg_ids. telegram answers a msg_id
once, and it had delivered that answer and got the ack, so the copy got a quick ack and nothing more. nothing asks about
a call on a connection that lives, so `GetDifference` waited until that connection ended (the network switched at
04:37:20). the next connection answered at 04:38:01, and the `msgs_state_req` then said "answered, the answer was lost"
(state 108).

the late state request was not the bug: the session asks about calls the server took on a connection that ended, and
does not ask about calls on a live one, whose answer tcp delivers. the answer had come and was dropped, so no state
request was due. once the answer is the call's, no extra timer is needed. a call re-sent under its msg_id still gets
telegram's answer again, or a `msg_detailed_info` that `msg_resend_req` follows, as long as the answer was never
acknowledged, which only a dropped answer was

## based on

- https://core.telegram.org/mtproto/service_messages_about_messages (acknowledgment, `msg_resend_req`, `msgs_state_req`;
  an answer belongs to the session and its msg_id, not to a connection)
- https://core.telegram.org/mtproto/description#message-identifier-msg-id (a msg_id is answered once)

## verification

failing first: `MovedCallAnswerTest` on main (c8c39f9) with the new test only, this mac:

```
./gradlew :ktproto-session:test --tests 'cn.ellerotta.ktproto.session.MovedCallAnswerTest' -q
1 test completed, 1 failed
AssertionFailedError: [... no pong 4000 ms after a call (srtt 0 ms, rttvar 0 ms), nothing arrives: dialing a second
connection beside connection 1, connection 2 opened beside connection 1, ..., <- pong ..., 1 calls moved from connection 1
to connection 2, connection 2 ready, <- quick ack for msg 6b1b3ab075c28f68 after 4000 ms, <- pong ...,
<- rpc_result for unknown request 6b1b3ab075c28f64, -> msgs_ack 1, ..., -> msg_container of 3 ..., <- result NearestDc ...]
```

the tester's sequence: the move, the answer dropped as unknown and acknowledged, the copy under the same msg_id (which
the fake server answers from its cache, so the call completed only that way).

this change:

```
./gradlew :ktproto-session:test :ktproto-client:test --continue -q
ktproto-session: 11 test classes, tests=116 failures=0 errors=0 skipped=0
ktproto-client: 41 test classes, tests=351 failures=0 errors=0 skipped=0

./gradlew :ktproto-session:test --tests 'cn.ellerotta.ktproto.session.MovedCallAnswerTest' --rerun -q   (4 times)
run 1: tests="1" failures="0"
run 2: tests="1" failures="0"
run 3: tests="1" failures="0"
run 4: tests="1" failures="0"
```

## left

- the app is not built against this change here; the session's public api is unchanged
- the test covers the answer on the first connection; an answer the server sends on the second one (telegram's to the
  session, as in the tester's log) goes through the same lookup
