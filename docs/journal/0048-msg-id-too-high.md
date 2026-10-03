# 0048. msg_id too high

## what

- bad msg 17 (msg_id too high) takes the time from the notification's msg_id as before, and now
  starts a new session: new session_id, seq_no 0, msg_ids from the corrected time
  (`MessageIdGenerator.newSession`), and everything unanswered (the targets, `sent` and the
  same-id re-sends) goes out again with new ids
- every new session starts the ids over: the first one of an `MtProtoSession` and the one of
  each temporary key. the plain key exchange messages took ids before `server_time` was known,
  so with a fast clock the session continued from ids that were too high
- bad msg 32/33 use the same new session path, so same-id re-sends (also a pending
  `auth.bindTempAuthKey`, whose binding message names the session) get new ids in the new
  session instead of carrying the old msg_id and seq_no into it; pending acks and remembered
  containers of the old session are dropped
- the fake server answers bad msg 17 to an encrypted message more than 30 s ahead of its clock
  and 16 to one more than 300 s behind

## why

after a 17 the offset was corrected, but `next()` returns at least `last + 4`, and `last` came
from the fast clock. each re-send got 17 again: one round trip per try until real time caught
up with the fast ids. ids with the corrected time are lower than those already used, and client
ids must increase within a session, so the only way to send them at once is a new session.
with pfs, the default, this happened on every start with a clock more than 30 s fast, because
`req_pq_multi` took an id before the exchange synced the time

## based on

- https://core.telegram.org/mtproto/description#message-identifier-msg-id (client ids increase
  monotonically within a session; ids more than 30 s in the future or 300 s in the past)
- https://core.telegram.org/mtproto/service_messages_about_messages (17: synchronize the time,
  re-send with a correct msg_id; 32/33 seq_no)
- https://core.telegram.org/method/auth.bindTempAuthKey (the binding message carries the
  session that sends it)

## verification

- before the fix, `./gradlew :ktproto-session:test --tests '*FakeServerSessionTest*'`:
  18 tests, 2 failed, `msgIdTooHighStartsANewSession` and
  `fastClockAfterTheKeyExchangeDoesNotLoopOnMsgIdTooHigh`, both
  `TimeoutCancellationException: Timed out waiting for 5000 ms` (the 17 loop)
- after: `./gradlew :ktproto-session:test`: passed; `./gradlew :ktproto-testing:test`: passed
- `./gradlew :ktproto-session:test --tests '*FakeServerSessionTest' --tests '*MessageIdsTest' --rerun`
  three times: 28 tests, 0 failures each time (4.5 s, 4.8 s, 4.4 s)

## left

- requests of the old session that the server had accepted but not answered run again in the
  new session (as for 32/33 before); the server cannot match them across sessions
- the generator still uses the wall clock; a wall clock jump after the sync shifts every id
