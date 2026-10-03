# 0053. file part retries

## what

- `backOff` (the retry of a download or upload part) treats every rpc error code except the
  client codes 303, 400, 401, 403, 404, 406 and 420 as a server error to retry, negative ones
  such as `-503 Timeout` included
- `FLOOD_PREMIUM_WAIT_X` on a part is always waited out, whatever `floodWaitThresholdSeconds`
  says, and does not count as a failure; a wait over 5 minutes still fails the part. the wait is
  a plain `delay`, so cancelling the transfer stops it
- `FLOOD_WAIT_0` waits one second, in `backOff` and in `invokeOn`, instead of retrying at once
- `backOff` returns the failures counted so far; the callers keep that count
- `FakeCluster.uploadPartErrors`: errors answered in order, once each, to the next
  `upload.saveFilePart` calls of a part number

## why

a single `-503` failed the whole download or upload, because only codes from 500 up were
retried. a premium flood wait over the threshold (10 s by default) failed the transfer too,
although the files page tells the client to repeat the part after X seconds

## based on

- https://core.telegram.org/api/errors#other-error-codes (an unlisted code may be treated as a
  500)
- https://core.telegram.org/api/errors (the client error codes 303, 400, 401, 403, 404, 406, 420)
- https://core.telegram.org/api/files (`FLOOD_PREMIUM_WAIT_X`: the query must be repeated by
  the client after X seconds)

## verification

- before the fix, `./gradlew :ktproto-client:test --tests '*UploadTest'`: 9 tests, 3 failed:
  `serverTimeoutsArePartFailuresToRetry` (`RpcException: -503 Timeout`),
  `premiumFloodWaitsOfPartsAreWaitedOut` (`FloodWaitException: 420 FLOOD_PREMIUM_WAIT_1`) and
  `floodWaitZeroWaitsASecond` (`not retried at once`); `clientErrorsOfPartsAreNotRetried`
  passed before and after
- after: `./gradlew :ktproto-client:test`: 71 tests, 0 failures
- `./gradlew :ktproto-client:test --tests '*UploadTest' --rerun` three times: 9 tests,
  0 failures each time (10.0 s, 10.0 s, 10.2 s)

## left

- ordinary `FLOOD_WAIT_X` over the threshold still fails a part (the threshold is the app's choice)
- the premium upsell the files page asks for is not surfaced
