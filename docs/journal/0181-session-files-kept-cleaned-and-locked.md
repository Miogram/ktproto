# 0181. session files kept, cleaned and locked

## what

- `EncryptedSessionStorage.load` tells a file that can never open from a failure that may pass. a bad
  gcm tag (`AEADBadTagException`: tampered, foreign, or the key that sealed it is gone), a file in no
  known format or a key of the wrong size (`UnreadableFileException`, internal) and a decrypted file
  that does not decode: the file is moved aside to `<file>.unreadable` (replacing an older one) and
  loads as no session, so the new session the client makes never overwrites it. any other failure
  (the key provider or the cipher throwing something else, a key store that is busy) is thrown from
  `load`, the file stays, and the client does not start: `connect` fails with it and the next try
  opens the session. `clear` deletes the file aside too
- `AtomicFile`, behind every session, update state, peer and secret chat file, deletes the
  temporary files a killed process left (`<name>.<digits>.tmp` and the fixed `<name>.tmp` of older
  versions): on a read those at least a minute old (a write in progress of a live process takes
  milliseconds), with `delete` (a logout) all of them. with `FileSessionStorage` they held plaintext
  auth keys that outlived a logout
- `AtomicFile` takes one lock per file for the whole process instead of one per instance, so two
  storages of one file take turns as well
- `SessionStorage.update(transform)`: replaces the stored session by a function of it in one turn
  with `save`. `FileSessionStorage` and `EncryptedSessionStorage` read, change and write under the
  file's lock, `InMemorySessionStorage` under its own; the default loads and saves (as before) for
  storages of the app. `SessionStorage.applyDcUpdate` goes through it, so it can no longer write an
  older session over a newer save of a client running on the same file
- review L1, L19 and L20 ticked

## why

review of 18 november 2026:

- L1: every `GeneralSecurityException` on load counted as no session, so a passing key store error
  made the client create a new key and overwrite the real session
- L19: temporary files of a killed process were never cleaned
- L20: `SessionStorage.applyDcUpdate` loaded, changed and saved outside any lock, so an older
  snapshot could land after a client's newer save, a new key or a logout included

## based on

- `docs/11-18-sec-review.md` L1, L19, L20
- https://developer.android.com/reference/javax/crypto/AEADBadTagException
- https://core.telegram.org/api/push-updates (`DC_UPDATE`)

## verification

new tests: `EncryptedSessionStorageTest.aFileThatCanNeverOpenIsMovedAsideNotOverwritten`,
`aKeyStoreThatFailsNowLeavesTheFileAlone`, `aClientWhoseSessionCannotBeDecryptedNowDoesNotStartOver`
(a key store that fails once while the session is read: before, the client made a new key and
replaced the session), `AtomicFileTest.temporaryFilesOfAKilledProcessGoOnLoadAndLogout`,
`PushTest.aPushedDcAddressDoesNotPutBackAnOlderSession` (the push storage's key store holds the
unwrap while a client's storage saves a newer session).

against the code before the change (`SessionStorage.kt` and `Push.kt` of HEAD put back, the one
line calling the new `update` left out of the test):

```
$ ./gradlew :ktproto-client:test --tests '*EncryptedSessionStorageTest' --tests '*AtomicFileTest' --tests '*PushTest'
AtomicFileTest > temporaryFilesOfAKilledProcessGoOnLoadAndLogout() FAILED
EncryptedSessionStorageTest > aKeyStoreThatFailsNowLeavesTheFileAlone() FAILED
EncryptedSessionStorageTest > aFileThatCanNeverOpenIsMovedAsideNotOverwritten() FAILED
PushTest > aPushedDcAddressDoesNotPutBackAnOlderSession() FAILED
29 tests completed, 4 failed
BUILD FAILED in 11s
$ ./gradlew :ktproto-client:test --tests '*EncryptedSessionStorageTest.aClient*'
EncryptedSessionStorageTest > aClientWhoseSessionCannotBeDecryptedNowDoesNotStartOver() FAILED
BUILD FAILED in 7s
```

with the change:

```
$ ./gradlew :ktproto-client:test --tests '*EncryptedSessionStorageTest' --tests '*AtomicFileTest' --tests '*PushTest'
BUILD SUCCESSFUL in 8s
```

`EncryptedSessionStorageTest` 11 tests, `AtomicFileTest` 4, `PushTest` 14, none skipped or failed

## left

- `EncryptedUpdateStateStorage`, the encrypted peer storage and `EncryptedSecretChatStorage` still
  read any decryption failure as no data; they hold no key of the account (the secret chat storage
  skips the chat), so a passing failure costs a catch-up or a resync, not the login
- secret chat temporary files are cleaned per chat file, so one left by the first save of a chat
  whose file never landed stays until a file of that chat id is read or deleted
