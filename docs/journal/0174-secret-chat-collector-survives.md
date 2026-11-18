# 0174. secret chats: one failed batch does not stop the collector

## what

- the two collectors `SecretChats.start` launches (the updates manager's batches, the client's log
  out) run each batch through `guarded`: an exception other than cancellation is logged and the
  next batch is handled. what was stored before the failure stays, a message that was held in
  memory only goes on with the chat's next message, and the batch is not acknowledged with
  `messages.receivedQueue`
- a received message is held as the decrypted bytes that came (`plain`), no longer as
  `DecryptedMessageLayer.toByteArray()` of the decoded message: decoding them again gives the same
  message, while encoding a decoded one again could throw `IllegalArgumentException` (a string
  whose invalid utf-8 became replacement characters can outgrow the 16 mib tl limit)
- tests: `SecretCollectorTest` (the storage fails once while a message is stored; the next message
  brings both)

## why

review of 18 november 2026, L5: the update collector had no exception handler, so one exception,
such as an `IllegalArgumentException` from encoding an oversized message again, stopped secret
chats for the life of the process

## based on

- `docs/11-18-sec-review.md` L5

## verification

before the change (the run of all new tests of this slice, journal 0170):

```
SecretCollectorTest aFailedBatchLeavesTheNextOnesHandled() :: kotlinx.coroutines.TimeoutCancellationException: Timed out waiting for 20000 ms
```

after it:

```
~/.miogram-bridge/with-gradle-lock.sh ./gradlew :ktproto-client:test --tests '*SecretCollectorTest' --tests '*SecretChatsTest' --tests '*SecretChatsLimitsTest' --tests '*SecretFailingAppTest' --tests '*SecretRekeyTest' --continue
BUILD SUCCESSFUL in 21s
testsuite name="cn.ellerotta.ktproto.client.secret.SecretCollectorTest" tests="1" skipped="0" failures="0" errors="0"
testsuite name="cn.ellerotta.ktproto.client.secret.SecretChatsTest" tests="10" skipped="0" failures="0" errors="0"
testsuite name="cn.ellerotta.ktproto.client.secret.SecretChatsLimitsTest" tests="8" skipped="0" failures="0" errors="0"
testsuite name="cn.ellerotta.ktproto.client.secret.SecretFailingAppTest" tests="1" skipped="0" failures="0" errors="0"
testsuite name="cn.ellerotta.ktproto.client.secret.SecretRekeyTest" tests="3" skipped="0" failures="0" errors="0"
```

## left

- no test sends a message whose second encoding throws: the simulated peer only sends valid
  strings; the path is gone rather than caught
