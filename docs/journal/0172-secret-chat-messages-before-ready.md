# 0172. secret chats: messages before the chat is ready wait for it

## what

- a message for a chat this side asked for that is still `Waiting` is stored encrypted in the
  chat's record (`SecretChatRecord.early`, at most `MAX_HELD` messages and `MAX_HELD_BYTES`,
  later ones dropped and logged) instead of dropped; once `updateEncryption` makes the chat ready
  they are decrypted and sequenced as if they came then, after the layer notification
- a message for a chat id not known yet waits for `chatsLock`, as `updateEncryption` already did,
  so a `request` still adding its chat does not lose it
- `SecretChatRecord` format 4 adds the list; formats 1 to 3 still read
- the fix is in `SecretChats` only, `UpdatesManager` keeps the server's order
- tests: `SecretEarlyMessagesTest` (messages before the update in one batch, and handled and
  acknowledged before a restart with the update after it)

## why

review of 18 november 2026, L3 (the earlier review's L12): in a difference the encrypted messages
come before the `updateEncryption` in `other_updates` that makes the chat ready, so the first
messages were dropped and then acknowledged with the difference's qts, lost for good

## based on

- https://core.telegram.org/api/end-to-end#sending-a-request
- https://core.telegram.org/constructor/updates.difference
- `docs/11-18-sec-review.md` L3

## verification

before the change (the run of all new tests of this slice, journal 0170):

```
SecretEarlyMessagesTest messagesBeforeTheChatIsReadyWaitForIt() :: kotlinx.coroutines.TimeoutCancellationException: Timed out waiting for 10000 ms
SecretEarlyMessagesTest messagesBeforeTheChatIsReadyAreStoredUntilItIs() :: kotlinx.coroutines.TimeoutCancellationException: Timed out waiting for 10000 ms
```

after it:

```
~/.miogram-bridge/with-gradle-lock.sh ./gradlew :ktproto-client:test --tests '*SecretEarlyMessagesTest' --tests '*SecretChatStorageTest' --tests '*SecretChatsTest' --tests '*FakeSecretPeerTest' --tests '*SecretChatsLimitsTest' --tests '*SecretDiscardTest' --continue
BUILD SUCCESSFUL in 20s
testsuite name="cn.ellerotta.ktproto.client.secret.SecretEarlyMessagesTest" tests="2" skipped="0" failures="0" errors="0"
testsuite name="cn.ellerotta.ktproto.client.secret.SecretChatStorageTest" tests="6" skipped="0" failures="0" errors="0"
testsuite name="cn.ellerotta.ktproto.client.secret.SecretChatsTest" tests="10" skipped="0" failures="0" errors="0"
testsuite name="cn.ellerotta.ktproto.client.secret.SecretChatsLimitsTest" tests="8" skipped="0" failures="0" errors="0"
testsuite name="cn.ellerotta.ktproto.client.secret.SecretDiscardTest" tests="3" skipped="0" failures="0" errors="0"
testsuite name="cn.ellerotta.ktproto.client.secret.FakeSecretPeerTest" tests="5" skipped="0" failures="0" errors="0"
```

## left

- the fake server's difference does not reorder the updates by itself; the tests give
  `SecretChats.handle` the order of a real difference from the updates alice's manager saw
