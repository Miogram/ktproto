# 0063. retry the permanent key exchange

## what

- `TelegramClient` runs the key exchange for a permanent key up to 4 times: after a timeout of
  a step, an i/o error (connect, read, write, closed connection) or a transport error, it waits
  `SessionConfig.reconnectDelayMillis`, doubling up to `maxReconnectDelayMillis`, dials again and
  starts over. failed checks (nonces, hashes, dh parameters, no known rsa key, malformed answers,
  `dh_gen_fail`) are not retried and reach the caller as before
- `FakeTelegramServer.floodHandshakes`: the next n `req_pq_multi` get transport error -429 and a
  closed connection

## why

the exchange is a few plain round trips over a fresh connection; one dropped socket or slow step
failed `connect()` on a first launch, while temporary key exchanges were already retried by the
session's connection loop. a server that sends a bad answer is a different case: the security
guidelines treat it as an attack, so it stays fatal

## based on

- https://core.telegram.org/mtproto/auth_key (the exchange)
- https://core.telegram.org/mtproto/mtproto-transports#transport-errors (-429 for too many
  connections in a short time, so the backoff)
- https://core.telegram.org/mtproto/security_guidelines (failed checks end the exchange)

## verification

- before the fix, `./gradlew :ktproto-client:test --tests '*TelegramClientTest*'`: 15 tests,
  1 failed: `permanentKeyExchangeIsRetriedAfterTransportErrors`
  (`TransportErrorException: transport error -429`); `failedKeyExchangeChecksAreNotRetried`
  passed before and after (one `req_pq_multi`)
- after: `./gradlew :ktproto-client:test :ktproto-testing:test`: 85 and 10 tests, 0 failed
- `./gradlew :ktproto-client:test --tests '*TelegramClientTest' --rerun` three times: 15 tests,
  0 failures each time (6.9 s, 6.7 s, 6.7 s)

## left

- a malformed answer may come from a broken network rather than an attacker; it is not retried
  because the exchange cannot tell the two apart
