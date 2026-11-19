# 0189. update state, peers and secret chats kept through key store errors

## what

- `GcmEnvelope.openReadable`: the plaintext, null for a file no retry opens (a bad gcm tag, an unknown
  format, a file key of the wrong size), and any other failure (a busy key store) thrown.
  `EncryptedSessionStorage` reads through it as before (journal 0181), and now so do the other three
  encrypted storages
- `EncryptedUpdateStateStorage`, `EncryptedPeerStorage` and `EncryptedSecretChatStorage` throw a key
  failure that may pass from `load` and leave the file; only a file that can never open still loads
  as no state, an empty cache or a skipped chat. the kdoc of `UpdateStateStorage.load`,
  `PeerStorage.load` and `SecretChatStorage.load` says so for storages of the app
- their callers do not take the failure for no data:
  - `UpdatesManager` asks the storage (and the client's stored login) again after 1 s, doubling up
    to 60 s, until it reads; pushes that come meanwhile wait (at most 1000, then a gap as before).
    before, the exception ended the manager's coroutine for good
  - `PeerCache.start` throws with nothing started, so a later `start` loads the peers; before, the
    cache started empty and its first save replaced the stored peers
  - `SecretChats.start` throws with nothing started and nothing loaded; a later `start` loads every
    chat. before, the chat was skipped and its incoming messages were dropped as of an unknown chat

## why

journal 0181 left it: a passing key store failure made the update state start over from
`updates.getState` (skipping what the stored state still had to fetch), replaced the peer file by an
empty cache, and made a secret chat vanish until the next start, while its messages arrived and were
dropped and acknowledged

## based on

- `docs/11-18-sec-review.md` L1 and journal 0181 (the same split for the session file)
- ported from PR #1 by wqzw (`SessionStorage.kt` `GcmEnvelope.open`, which threw a key store failure
  instead of returning no data); here the failure keeps its own type, as `EncryptedSessionStorage`
  already throws it, and the callers retry or fail instead of only passing it on
- https://developer.android.com/reference/javax/crypto/AEADBadTagException
- https://core.telegram.org/api/updates (`updates.getState`, `updates.getDifference`)

## verification

new tests: `EncryptedUpdateStateStorageTest.aKeyStoreThatFailsNowLeavesTheFileAlone`,
`SecretChatStorageTest.aKeyStoreThatFailsNowLeavesNoChatOut`,
`PeerCacheTest.aKeyStoreThatFailsNowLeavesThePeersForTheNextStart`,
`UpdatesManagerTest.aStateThatCannotBeReadNowIsReadAgainNotReplaced` (the storage fails the first
load; the message sent meanwhile must come with `updates.getDifference` and no `updates.getState`),
`SecretChatsTest.aStartWhileTheKeyStoreIsBusyFailsAndKeepsTheChat` (a fresh
`EncryptedSecretChatStorage` whose key store fails: `start` fails, the chat file stays, the next
`start` has the chat and a message from the peer arrives).

against the client sources before the change (the tests of the change kept):

```
$ ./gradlew :ktproto-client:test --tests '*EncryptedUpdateStateStorageTest' --tests '*SecretChatStorageTest' --tests '*PeerCacheTest' --tests '*UpdatesManagerTest.aStateThatCannotBeReadNow*' --tests '*SecretChatsTest.aStart*' --tests '*EncryptedSessionStorageTest'
EncryptedUpdateStateStorageTest > aKeyStoreThatFailsNowLeavesTheFileAlone() FAILED
PeerCacheTest > aKeyStoreThatFailsNowLeavesThePeersForTheNextStart() FAILED
UpdatesManagerTest > aStateThatCannotBeReadNowIsReadAgainNotReplaced() FAILED
    kotlinx.coroutines.TimeoutCancellationException: Timed out waiting for 10000 ms
SecretChatStorageTest > aTamperedRenamedOrForeignFileIsSkipped() FAILED
    kotlinx.coroutines.test.UncaughtExceptionsBeforeTest: There were uncaught exceptions before the test started.
SecretChatStorageTest > aKeyStoreThatFailsNowLeavesNoChatOut() FAILED
SecretChatsTest > aStartWhileTheKeyStoreIsBusyFailsAndKeepsTheChat() FAILED
34 tests completed, 6 failed
BUILD FAILED in 21s
```

(the tampered file test failed only on the exception the dead update manager left in the jvm)

with the change:

```
$ ./gradlew :ktproto-client:test :ktproto-android:test
BUILD SUCCESSFUL in 2m 50s
$ scripts/test-summary.py
ktproto-android (testDebugUnitTest)           tests     9  skipped   0  failed   0
ktproto-client (test)                         tests   269  skipped   0  failed   0
```

## left

- an app that calls `PeerCache.start` or `SecretChats.start` now gets the key store's exception
  where it got an empty cache or a missing chat; miogram's `TelegramClientHolder.prepared` starts
  both and does not catch it yet, so a busy key store fails opening the client there (try again
  later) instead of losing data
- `UpdatesManager` retries silently; there is no event for an app that wants to show it
- a key failure while a state, the peers or a chat is saved still throws from the save as before
