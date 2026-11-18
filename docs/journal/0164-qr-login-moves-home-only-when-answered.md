# 0164 - qr login moves the home dc only when it answered

## what

- `qrLogin` imports a `loginTokenMigrateTo` token through `invokeOn(dcId, …, movesHome = true)`: the named dc
  becomes the home dc once it answered the call, with a result or an error of its own (`SESSION_PASSWORD_NEEDED`),
  the way a `PHONE_`/`USER_MIGRATE` dc does since journal 0148 (review L13 of 18 november)
- `qrLogin` no longer catches the error and stores the dc itself

## why

the flood gate (`FloodGate`) answers a call of a method in a flood wait locally with a made-up
`FloodWaitException`, without any connection. `qrLogin` took every `RpcException` but a migration as "the dc
answered" and stored the dc as home, so a dc that cannot be reached could still become home through a local flood
wait, and the session was stranded there (the earlier review's L7, still open on this path). `invokeOn` only
moves the home dc after a call or an error from the dc itself

## based on

- https://core.telegram.org/api/qr-login (`auth.loginTokenMigrateTo`, `auth.importLoginToken`)
- https://core.telegram.org/api/errors#420-flood
- review `docs/11-18-sec-review.md`, L13

## verification

new test `QrLoginTest.aFloodWaitHeldBackLocallyMovesNoHomeDc`: dc 1 answers `auth.importLoginToken` with
`FLOOD_WAIT_600`, which closes the method locally; then a scanned token names dc 5, which the client has no address
for. the existing `aCloudPasswordIsCheckedAfterTheScan` still moves the home dc on `SESSION_PASSWORD_NEEDED`

before (client sources of the tree before this series):

```
$ ./gradlew :ktproto-client:test --tests '*QrLoginTest.aFloodWaitHeldBack*' …
QrLoginTest > aFloodWaitHeldBackLocallyMovesNoHomeDc() FAILED
aFloodWaitHeldBackLocallyMovesNoHomeDc(): expected: <2> but was: <5>
```

after (the client module run once with the other client fixes of this review):

```
$ ./gradlew :ktproto-client:test
BUILD SUCCESSFUL in 2m 44s
ktproto-client (test)                         tests   264  skipped   0  failed   0
```

## left

nothing
