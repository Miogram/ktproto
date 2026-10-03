# 0049. service answers sent once

## what

- messages the session sends that are not content-related (`msgs_state_info` for a
  `msgs_state_req`, `msg_resend_req` after a `msg_detailed_info`) are no longer kept in the
  unanswered requests: they are sent once and forgotten
- `FakeTelegramServer.pushService` sends a message that is not content-related; the fake server
  logs `msgs_state_info` and answers `msg_resend_req` with `msgs_state_info`. before, it
  answered both with bad msg 35, which hid the problem: the notification removed them

## why

nothing acknowledges or answers these messages, so they stayed in `sent` and the 20 s re-send
timer and every reconnect sent them again, forever, one more per `msgs_state_req` or
`msg_detailed_info` received. each repeated `msg_resend_req` asked the server to send the
answer again, which can be a 512 kb file part

## based on

- https://core.telegram.org/mtproto/service_messages_about_messages (`msgs_state_info` "does
  not require an acknowledgment"; on `msg_resend_req` the server re-sends the messages or
  returns `msgs_state_info`; only content-related messages are acknowledged)
- https://core.telegram.org/mtproto/description#content-related-message

## verification

- before the fix, `./gradlew :ktproto-session:test --tests '*FakeServerSessionTest*'`:
  19 tests, 1 failed, `answersToServiceMessagesAreSentOnce`: `expected: <1> but was: <5>`
  (events `msgs_state_info, msg_resend_req, msg_resend_req, msgs_state_info, msg_resend_req,
  msgs_state_info, ...` with a 300 ms re-send timer, and both again after the reconnect)
- after: `./gradlew :ktproto-session:test`: passed
- `./gradlew :ktproto-session:test --tests '*FakeServerSessionTest' --rerun` three times:
  19 tests, 0 failures each time (6.7 s, 6.3 s, 5.3 s)

## left

- a `msg_resend_req` lost with its connection is not repeated; the server's own re-send of the
  answer or a later `msg_detailed_info` covers it
