# 0051. future salts fetched again

## what

- `get_future_salts` is sent when fewer than two future salts are valid for more than the 60 s
  margin, at most once a minute, and at once after a `bad_server_salt` (which drops the future
  salts as before); never while one is unanswered. it replaces the one fetch per key
- a restored key with two or more valid stored salts no longer asks for salts at start
- `FakeTelegramServer.rotateSalts()` gives every key a new salt; `SessionBehaviour.futureSaltCount`
  caps how many salts `get_future_salts` returns

## why

salts were fetched once per key (per process without pfs, per temporary key with it). after the
first `bad_server_salt` cleared them, or once the 32 ran out, each salt change cost a
`bad_server_salt` round trip and a re-send for the rest of the session

## based on

- https://core.telegram.org/mtproto/description#server-salt (the salt changes every 30 minutes)
- https://core.telegram.org/mtproto/service_messages#request-for-several-future-salts
- https://core.telegram.org/mtproto/service_messages_about_messages (`bad_server_salt`)

## verification

- before the fix, `./gradlew :ktproto-session:test --tests '*FakeServerSessionTest*'`:
  23 tests, 2 failed, `futureSaltsAreFetchedAgainAfterBadServerSalt` and
  `futureSaltsAreFetchedAgainWhenFewAreLeft`, both `TimeoutCancellationException: Timed out
  waiting for 5000 ms` waiting for the second `get_future_salts`
- after: `./gradlew :ktproto-session:test`: passed; `./gradlew :ktproto-client:test --tests
  '*StoredSaltTest'`: 4 tests, 0 failures
- `./gradlew :ktproto-session:test --tests '*FakeServerSessionTest' --rerun` three times:
  23 tests, 0 failures each time (7.9 s, 7.6 s, 7.6 s)

## left

- with pfs every new temporary key starts without future salts and asks for them once bound
