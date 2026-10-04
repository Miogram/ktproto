# 0069. creation time of permanent keys stored

## what

- `StoredSession.authKeyCreatedAt`: when this client created the auth key of each dc (unix
  millis), written with the key in the same save. the session format is version 3; versions 1
  and 2 still load (without creation times, so those keys count as old, as before)
- `TelegramClient` takes the creation time from the stored session instead of a map in memory,
  and drops it with its key (key reset, logout)
- `PerfectForwardSecrecyTest.unknownPermanentKeyIsReplaced` now dates its restored key two
  minutes back: the stored time made it a key younger than 60 s, which is bound again rather
  than dropped

## why

the 60 s rule of ADR 0006 (`ENCRYPTED_MESSAGE_INVALID` on binding a permanent key this client
created less than 60 s ago means the key has not reached every server yet: bind again) only
knew keys created since the process started. an app restarted within that minute, for example
right after the first login, took the rejection as a lost key and dropped it with the login

## based on

- https://core.telegram.org/api/pfs: on `ENCRYPTED_MESSAGE_INVALID` from `auth.bindTempAuthKey`,
  "if and only if the permanent auth key used in the request was created more than 60 seconds
  ago: drop both the temporary and permanent auth keys ... otherwise, retry binding"
- https://core.telegram.org/method/auth.bindTempAuthKey

## verification

- before the fix, `./gradlew :ktproto-client:test --tests '*PerfectForwardSecrecyTest*'` (with the
  `StoredSaltTest` changes set aside, they need the new field to compile): 4 tests, 1 failed:
  `newPermanentKeyIsBoundAgainAfterARestart` (`RpcException: 401 AUTH_KEY_UNREGISTERED`: the
  restarted client dropped the key and the login on the binding the fake rejected once)
- `StoredSaltTest.version2SessionLoadsWithoutKeyCreationTimes` (hand-written version 2 bytes with
  salts) and `keyCreationTimesSurviveEncoding`
- after: `./gradlew :ktproto-client:test :ktproto-testing:test :ktproto-android:testDebugUnitTest`:
  95, 10 and 7 tests, 0 failed
- `./gradlew :ktproto-client:test --tests '*PerfectForwardSecrecyTest' --tests '*StoredSaltTest'
  --rerun` three times: 4 and 6 tests, 0 failures each time (6.7 s and 0.16 s, 6.7 s and 0.13 s,
  6.7 s and 0.15 s)

## left

- keys stored by older versions have no creation time and still count as old
