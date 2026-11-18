# 0170. secret chats: a sending budget the other side cannot run up

## what

- resends of all chats together share one budget: at most 500 messages a minute
  (`MAX_RESEND_ALL_CHATS`), on top of the 5 requests and 500 messages a minute of each chat. a
  request over it is dropped and logged like the other resend limits, the chat stays open
- protocol replies made while handling the other side's messages (layer notification, resend
  request, every re-keying message) are marked as replies (`Outgoing.reply`). when 64 of them
  wait to go out (`MAX_UNSENT_REPLIES`), the next one aborts the chat instead of joining the queue,
  as the other limits do; a commit that does not get queued leaves the key as it is
- the sender stores the chat once after a run of sends instead of after every message; only a
  file send is stored at once (a resend must name the stored file, not the uploaded parts). a
  resend request no longer stores the messages it marks unsent: after a restart the other side
  asks again
- `SecretChatRecord` format 2 adds the reply flag; format 1 records still read (no reply)
- tests: `SecretSendingBudgetTest` (budget across chats, reply cap, writes per resend),
  `SecretChatStorageTest.aVersion1RecordStillReads`; the one-peer helpers of
  `SecretChatsLimitsTest` moved to `SecretChatHarness` for the new test classes

## why

review of 18 november 2026, M2: one resend request made a chat send up to 500 messages a minute,
each one rewriting the stored record; the limit was per chat, so several chats multiplied it, and
unsent outgoing messages were never trimmed, so replies queued while sends lagged (a flood wait)
grew the record without bound. a resulting `FLOOD_WAIT` on `messages.sendEncryptedService` closes
it for the whole account

## based on

- https://core.telegram.org/api/end-to-end/seq_no
- https://core.telegram.org/api/end-to-end/pfs
- `docs/11-18-sec-review.md` M2, `docs/10-11-sec-audit.md` M4

## verification

the new tests before the change (the other new test classes of this slice ran with them):

```
~/.miogram-bridge/with-gradle-lock.sh ./gradlew :ktproto-client:test --tests '*SecretSendingBudgetTest' ... --continue
SecretSendingBudgetTest aResendDoesNotRewriteTheChatForEveryMessage() :: org.opentest4j.AssertionFailedError: 43 writes for a resend of 40 messages
SecretSendingBudgetTest resendsOfAllChatsShareOneBudget() :: org.opentest4j.AssertionFailedError: expected: <0> but was: <260>
SecretSendingBudgetTest protocolRepliesThatCannotGoOutAbortTheChatAtTheLimit() :: kotlinx.coroutines.TimeoutCancellationException: Timed out waiting for 20000 ms
23 tests completed, 15 failed
```

after it:

```
~/.miogram-bridge/with-gradle-lock.sh ./gradlew :ktproto-client:test --tests '*SecretSendingBudgetTest'
BUILD SUCCESSFUL in 6s
TEST-cn.ellerotta.ktproto.client.secret.SecretSendingBudgetTest.xml: tests="3" skipped="0" failures="0"
```

the other secret chat classes (`SecretChatStorageTest`, `SecretChatsLimitsTest`, `SecretChatsTest`,
`SecretRekeyTest`, `SecretFilesTest`, `FakeSecretPeerTest`, `SecretChatsEdgeTest`) passed in the
same run as the first try of the new class: 44 tests completed, 1 failed, the reply cap test, which
waited for the server to hear of the abort while the fake still answered the hanging send (the
fake answers a connection's calls in order); it now checks the abort here

## left

- telegram's real flood thresholds for `messages.sendEncryptedService` are not known; the budget
  is a guess on the safe side
