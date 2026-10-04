# 0064. one -404 without pfs is not a lost key

## what

- without pfs, the first transport error -404 no longer ends the session: the connection is
  dropped and the next one starts a new session (new session_id, seq_no and msg_ids, unanswered
  requests re-sent with new ids). only a second -404 before any message from the server
  decrypted ends the session with `AuthKeyInvalid`, after which the client drops the key as
  before. a message that decrypts proves the key known and starts the count over
- with pfs nothing changed: every -404 makes a new temporary key
- `SessionBehaviour.notFoundOnce` in `ktproto-testing`: the fake server answers the next
  encrypted message with -404 although it knows the key

## why

a -404 dropped the permanent key at once, and on the home dc the login with it. the transports
page gives -404 two meanings: the key is unknown, or mtproto fields are incorrect (a packet
length over the transport length, and so on). a malformed packet must not cost the login. a
key the server really lost answers -404 again on a fresh connection and a fresh session, which
is the proof the client waits for

## based on

- https://core.telegram.org/mtproto/mtproto-transports#transport-errors: "404 ... if the
  specified auth key ID cannot be found by the DC ... or during normal operation for example if
  some MTProto fields are incorrect"
- https://core.telegram.org/mtproto/description#session (a new session starts its msg_ids and
  seq_no over)

## verification

- before the fix, `./gradlew :ktproto-session:test --tests '*FakeServerSessionTest*'`: 24 tests,
  1 failed: `singleNotFoundStartsANewSession` (`TransportErrorException: transport error -404`);
  `./gradlew :ktproto-client:test --tests '*TelegramClientTest.singleNotFoundKeepsTheKey'` with
  the old `MtProtoSession`: 1 failed (`RpcException: 401 AUTH_KEY_UNREGISTERED`, the key and the
  login were dropped)
- after: `./gradlew :ktproto-session:test :ktproto-client:test :ktproto-testing:test`: 51, 86 and
  10 tests, 0 failed; `unknownAuthKeyIsFatal` and `rejectedKeyIsReplaced` (a key the server
  forgot: two -404s) pass unchanged
- `./gradlew :ktproto-session:test --tests '*FakeServerSessionTest' --rerun` three times: 24
  tests, 0 failures each time (10.6 s, 11.5 s, 10.4 s); `./gradlew :ktproto-client:test --tests
  '*TelegramClientTest' --rerun` three times: 16 tests, 0 failures each time (7.6 s, 7.5 s, 7.4 s)

## left

- nothing known
