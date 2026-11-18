# 0171. secret chats: a discard wipes the chat before the server hears of it

## what

- `SecretChats.discard` wipes the chat's keys and messages and stores it as discarded first, then
  calls `messages.discardEncryption` outside the chat's lock. a failure (an rpc error other than
  the closed ones, no network) still throws, but nothing secret is left in storage; the record
  keeps `discardPending`, and the next `start` (in the background) or `flush` tells the server,
  with the `delete_history` the user asked for
- `SecretChats.delete` forgets the chat here even if the server cannot be told, then throws the
  error; forgetting takes the chat's lock as well, so a save in flight cannot write the file back
- an abort uses the same stored flag instead of a single try in the background
- `SecretChatRecord` format 3 adds `discardPending`; `encode(version)` writes older formats for the
  migration test, `SecretChatStorageTest.olderRecordsStillRead` reads formats 1 and 2
- tests: `SecretDiscardTest` (a refused discard wipes and is told on `flush`, told after a restart,
  a refused delete still forgets)

## why

review of 18 november 2026, L2: `discard()` and `delete()` wiped keys only after the server call
succeeded, so offline or on a server error the keys and the kept plaintext stayed in storage

## based on

- https://core.telegram.org/method/messages.discardEncryption
- `docs/11-18-sec-review.md` L2

## verification

before the change (the run of all new tests of this slice, journal 0170):

```
SecretDiscardTest aDiscardTheServerRefusedIsToldAfterARestart() :: kotlinx.coroutines.TimeoutCancellationException: Timed out waiting for 10000 ms
SecretDiscardTest aDeleteTheServerRefusesStillForgetsTheChat() :: org.opentest4j.AssertionFailedError: actual value is not null ==> expected: <null> but was: <SecretChat(id=2056327587, peerUserId=9000, isCreator=false, state=Ready, layer=144, ttlSeconds=0)>
SecretDiscardTest aDiscardTheServerRefusesStillWipesTheChatAndIsToldLater() :: org.opentest4j.AssertionFailedError: expected: <Discarded> but was: <Ready>
```

after it:

```
~/.miogram-bridge/with-gradle-lock.sh ./gradlew :ktproto-client:test --tests '*SecretDiscardTest' --tests '*SecretChatStorageTest' --tests '*SecretChatsTest' --tests '*SecretChatsEdgeTest' --tests '*FakeSecretPeerTest' --tests '*SecretChatsLimitsTest' --continue
BUILD SUCCESSFUL in 23s
testsuite name="cn.ellerotta.ktproto.client.secret.SecretDiscardTest" tests="3" skipped="0" failures="0" errors="0"
testsuite name="cn.ellerotta.ktproto.client.secret.SecretChatStorageTest" tests="6" skipped="0" failures="0" errors="0"
testsuite name="cn.ellerotta.ktproto.client.secret.SecretChatsTest" tests="10" skipped="0" failures="0" errors="0"
testsuite name="cn.ellerotta.ktproto.client.secret.SecretChatsEdgeTest" tests="5" skipped="0" failures="0" errors="0"
testsuite name="cn.ellerotta.ktproto.client.secret.SecretChatsLimitsTest" tests="8" skipped="0" failures="0" errors="0"
testsuite name="cn.ellerotta.ktproto.client.secret.FakeSecretPeerTest" tests="5" skipped="0" failures="0" errors="0"
```

## left

- a deleted chat the server never heard of stays open there until the other side closes it: the
  record that could retry is gone, as the caller asked
