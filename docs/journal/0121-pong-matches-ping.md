# 0121. a pong completes a ping, future salts complete get_future_salts

## what

- every pending message remembers the constructor of its request as made (before an
  `initConnection` wrapper; 0 for the built binding)
- a bare `pong` completes the request its `msg_id` names only when that request is `ping` or
  `ping_delay_disconnect`, a bare `future_salts` only when it is `get_future_salts`; otherwise the
  answer is logged (`<- pong for GetNearestDc of another type, ignored`) and the request stays
  pending for its own result. future salts that answer nothing are not stored
- `FakeCall.messageId`: the msg_id of the request a fake rpc handler answers

## why

security audit of 5 november 2026 (Miogram `docs/SECURITY.md`, low, library): `pong` and
`future_salts` completed whatever request their `msg_id` named. `invoke` casts the result
unchecked, so a pong for `help.getNearestDc` reached the caller as a `ClassCastException` far from
the session, and future salts naming any call replaced the salts. only a server holding the key can
send them, but a wrong answer must not complete a call

## based on

- https://core.telegram.org/mtproto/service_messages#ping-messages-pingpong
- https://core.telegram.org/mtproto/service_messages#request-for-several-future-salts

## verification

```
./gradlew :ktproto-crypto:test :ktproto-session:test --tests '*HostileMessagesTest*' --tests '*AuthKeyExchangeGoldenTest*' --tests '*FakeServerSessionTest*' --tests '*TemporaryKeysTest*' :ktproto-client:test --tests '*PushTest*'
BUILD SUCCESSFUL in 1m 2s
HostileMessagesTest tests=3 failures=0, FakeServerSessionTest 27/0, TemporaryKeysTest 8/0,
AuthKeyExchangeGoldenTest 4/0, PushTest 13/0, crypto PrimitivesTest 14/0
```

`HostileMessagesTest.aPongOrFutureSaltsNamingACallOfAnotherTypeLeaveItPending`: the fake server
answers `help.getNearestDc` with a pong and future salts naming the call before its result; the
call returns its `NearestDc`, both are logged as ignored and no salts are stored.
`FakeServerSessionTest.pingsAndFutureSalts` still sees pings answered and salts stored

## left

- nothing
