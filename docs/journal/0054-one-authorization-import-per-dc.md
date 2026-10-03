# 0054. one authorization import per dc

## what

- `TelegramClient.importAuthorization` runs under a mutex per dc and checks again inside it
  whether the dc is authorized (and the user still logged in); calls that waited skip the
  transfer
- `DownloadTest.parallelPartsOnAFreshDcImportTheAuthorizationOnce`: 8 parallel parts of a file
  on a dc the account has not used yet cause one `auth.exportAuthorization` and one
  `auth.importAuthorization`

## why

the check and the transfer ran without a lock, so every part in flight saw the dc unauthorized
and ran its own export and import: 8 pairs for one download, on methods with flood limits

## based on

- https://core.telegram.org/api/datacenter#authorization-transfer (one export on the home dc,
  one import on the target dc)

## verification

- before the fix, `./gradlew :ktproto-client:test --tests '*DownloadTest'`: 15 tests, 1 failed,
  `parallelPartsOnAFreshDcImportTheAuthorizationOnce`: `expected: <1> but was: <8>`
- after: `./gradlew :ktproto-client:test`: 72 tests, 0 failures
- `./gradlew :ktproto-client:test --tests '*DownloadTest' --rerun` three times: 15 tests,
  0 failures each time (4.9 s, 5.5 s, 5.3 s)

## left

- nothing known
