# 0173. secret chats: an app that keeps failing does not abort the chat

## what

- the limit of 32 messages (512 kib) held after a gap aborts a chat only for a real gap. when the
  next message in order is held, so only the app's `onEvent` failed on it, a message past the
  limit first gives the app another try (`drain`); if the app took some, the message is placed
  again, otherwise it is dropped and logged. once the app takes the held ones, the dropped
  messages are a gap that the chat asks for with `decryptedMessageActionResend`, as for any gap;
  the other side keeps them, since this side's `in_seq_no` did not confirm them
- tests: `SecretFailingAppTest` (40 messages while the app fails on every one, then the app
  recovers and gets all of them in order, the chat stays ready)

## why

review of 18 november 2026, L4: if the app's event sink kept throwing, the 33rd held message
aborted the chat and wiped the undelivered ones, a failure in the app ending the chat for both

## based on

- https://core.telegram.org/api/end-to-end/seq_no
- `docs/11-18-sec-review.md` L4

## verification

before the change (the run of all new tests of this slice, journal 0170):

```
SecretFailingAppTest anAppThatKeepsFailingDoesNotAbortTheChat() :: kotlinx.coroutines.TimeoutCancellationException: Timed out waiting for 10000 ms
```

(the app saw 32 failures, the 33rd message aborted the chat instead of reaching it)

after it:

```
~/.miogram-bridge/with-gradle-lock.sh ./gradlew :ktproto-client:test --tests '*SecretFailingAppTest' --tests '*SecretChatsLimitsTest' --tests '*SecretChatsTest' --continue
BUILD SUCCESSFUL in 22s
testsuite name="cn.ellerotta.ktproto.client.secret.SecretFailingAppTest" tests="1" skipped="0" failures="0" errors="0"
testsuite name="cn.ellerotta.ktproto.client.secret.SecretChatsTest" tests="10" skipped="0" failures="0" errors="0"
testsuite name="cn.ellerotta.ktproto.client.secret.SecretChatsLimitsTest" tests="8" skipped="0" failures="0" errors="0"
```

## left

- nothing
