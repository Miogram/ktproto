# 0068. next temporary key made ahead, on another connection

## what

- a session with pfs makes its next temporary key well before the current one expires: from
  1 hour before the end (a quarter of the lifetime for shorter keys) minus a random part of up to
  10 minutes (a 24th of the lifetime), it opens a second connection and runs the
  `p_q_inner_data_temp_dc` exchange there while calls keep running on the current connection
- once the next key is ready the session sends no new messages (acks and same-id re-sends of
  messages already sent still go out) and waits until every message sent with the old key has
  its answer. then it moves to the new connection: a new session on the new key whose first
  message is `auth.bindTempAuthKey`, then the queued calls with `initConnection`; the old
  connection is closed and the connection loop carries on receiving on the new one, without a
  reconnect, a `Disconnected` state or a backoff
- if answers are still missing 30 s after the next key was ready, the session drops the next
  key, lets new calls go out on the old one again and tries a minute later, so an answer that
  does not come never holds new calls for long and nothing is sent on two keys
- a failed exchange is tried again a minute later (a 24th of the lifetime for short keys); the
  old connection dropping while the session waits ends the attempt (the unanswered calls go out
  again with their ids on a new connection with the old key) and a later tick starts over
- the last minute stays as before: without a ready next key the session reconnects with a new
  one; with a ready key it moves to it although answers are missing. -404, `AUTH_KEY_PERM_EMPTY`
  and every binding error keep their handling (a new temporary key on a reconnect), and so does
  `ENCRYPTED_MESSAGE_INVALID`
- the session counts a key's lifetime from the start of its exchange (before: from its
  installation, which for a key made ahead can be half a minute later)
- the renewal that closed an idle session's connection in the last quarter of the lifetime is
  gone; idle and busy sessions renew the same way

## why

the old renewal closed the connection: in the last minute with calls in flight, or in the last
quarter when idle. calls the server had run but not answered were sent again with new msg_ids in
a new session, where the server cannot recognize them, so they could run twice, and the home
connection lost its updates for a moment. the pfs page allows the next key to be made in
advance. waiting for the old key's answers before moving costs new calls at most the time of
the slowest call in flight, and it means no call is ever sent on two keys

the binding is sent after the move, as the first message of the new session on the new
connection, not before it on the side: that keeps one session state in the session actor and
reuses the binding path with all its checks and failure handling. new calls wait one round
trip for it; the slow part, the key exchange with its factorization, is done before

## based on

- https://core.telegram.org/api/pfs: "a new key can also be generated in advance, so that the
  client has a new key ready by the time the old one has expired"
- https://core.telegram.org/method/auth.bindTempAuthKey (the binding, first on the new key)
- https://core.telegram.org/mtproto/description#session (a new key, a new session)
- https://core.telegram.org/mtproto/mtproto-transports (several connections to a dc)

## verification

- before the change, `./gradlew :ktproto-session:test --tests '*TemporaryKeysTest*'`: 7 tests,
  1 failed: `temporaryKeyIsRenewedAheadUnderLoadWithoutLosingCalls` (`the session never lost its
  connection: [Connected, Disconnected, Connecting, Connected]`). the test runs 40 calls, 50 ms
  apart, each answered 200 ms after the fake server ran it, and moves the session's clock to
  half an hour before the end of the key while they run; it checks that every call returns, that
  the server ran 41 `users.getUsers` (none twice), two bound keys, no rejected binding,
  `initConnection` once per key and a session that never left `Connected`. its sessions ping
  once a week, so the clock jump does not look like a connection without data for hours
- `temporaryKeyIsRenewedBeforeItExpires` now moves the idle session to 23.5 of 24 hours (it was
  19, the old idle rule) and still checks the reconnect with a new key in the last minute with a
  call in flight
- after: `./gradlew :ktproto-session:test :ktproto-client:test :ktproto-testing:test`: 52, 92
  and 10 tests, 0 failed
- `./gradlew :ktproto-session:test --tests '*TemporaryKeysTest' --tests '*FakeServerSessionTest'
  --rerun` three times: 7 and 24 tests, 0 failures each time (17.7 s and 10.2 s, 17.6 s and
  11.3 s, 17.8 s and 11.6 s); `./gradlew :ktproto-client:test --tests '*PerfectForwardSecrecyTest'
  --rerun` three times: 3 tests, 0 failures each time (3.5 s, 3.3 s, 3.4 s)
- live, `./gradlew :integration-tests:integrationTest --tests '*AuthKeyExchangeIT*'`: 6 tests
  passed, among them `temporaryKeyIsRenewedAheadOnAnotherConnection` on test dc 2 (the clock of
  the session moved to 30 minutes before the end, msg_ids with the real time): `temporary key
  expires in 1800 s, making the next one on another connection`, `next temporary key
  fc4e466358fb008e ready, waiting for 0 answers`, `temporary key fc4e466358fb008e bound`, the
  next call answered `400 CONNECTION_NOT_INITED` (the test session sends no `initConnection`),
  not `AUTH_KEY_PERM_EMPTY`

## left

- a call still unanswered in the last minute of the key is sent again with a new id on the new
  key, as before; with the renewal starting an hour earlier and retried every minute this needs
  a call in flight at every attempt
