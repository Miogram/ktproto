# 0166 - a local state ahead of the server

## what

- `UpdatesManager`: when the periodic `updates.getState` check finds the local pts, qts or seq ahead of the server's
  at two checks in a row, the server's values replace the ones that are ahead and a `updates.getDifference` follows
  from there (review L15 of 18 november)
- android: `androidUpdateStateStorage(…, migratePlaintext = false)`: a plaintext update state file is ignored unless
  the app asks to migrate one, like `androidSessionStorage`; it was always accepted and encrypted

## why

- a state ahead of the server's (planted in the state file, left by a bug, or sent by a hostile server) was never
  corrected: every later update has a pts at or below the local one and was dropped as a duplicate, for good. the
  check only looked for a state behind the server. one check is not enough: a push applied between the server's
  answer and the comparison is ahead of that answer for a moment, and taking the server's value then would deliver
  that update twice; at the next check the server has it too
- anyone who can write the app's files could put a plaintext state in place of the encrypted one, and android took
  it. the state holds no key and no login, so ignoring an old plaintext file costs one catch-up from `getState`

## based on

- https://core.telegram.org/api/updates (`updates.getState`, pts, qts, seq, `updates.getDifference`)
- review `docs/11-18-sec-review.md`, L15

## verification

new test `UpdatesManagerTest.aLocalStateAheadOfTheServerIsReplacedAtTheSecondCheck`: a stored state with pts
1000000, state checks every 500 ms; the state must drop below and the next pushed message must arrive. the plaintext
path of `EncryptedUpdateStateStorage` without migration is covered by `EncryptedUpdateStateStorageTest`; the
keystore is not in robolectric, so `androidUpdateStateStorage` itself is only compiled and run by the module's tests

before (client sources of the tree before this series):

```
$ ./gradlew :ktproto-client:test --tests '*UpdatesManagerTest.aLocalStateAhead*' …
UpdatesManagerTest > aLocalStateAheadOfTheServerIsReplacedAtTheSecondCheck() FAILED
kotlinx.coroutines.TimeoutCancellationException: Timed out waiting for 10000 ms
```

after (the client module run once with the other client fixes of this review):

```
$ ./gradlew :ktproto-client:test
BUILD SUCCESSFUL in 2m 44s
ktproto-client (test)                         tests   264  skipped   0  failed   0
$ ./gradlew :ktproto-android:test :ktproto-testing:test
BUILD SUCCESSFUL in 12s
ktproto-android (testDebugUnitTest)           tests     9  skipped   0  failed   0
ktproto-testing (test)                        tests    12  skipped   0  failed   0
```

## left

- channel boxes ahead of the server are not checked: `getState` has no channel pts, and a channel's difference
  answers with its own pts
- an app upgrading from a version that wrote plaintext update state passes `migratePlaintext = true` once, or
  catches up from `getState`
