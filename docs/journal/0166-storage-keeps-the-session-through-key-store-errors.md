# 0166 - storage: a key store error keeps the session, no copies left, one save lock, no config after a logout

findings L1, L19, L20 and L21 of the security review of 18 november 2026
(`docs/11-18-sec-review.md`), the rest of L15 of the review of 10 november 2026

## what

- L1: `GcmEnvelope.open` still throws a `GeneralSecurityException` for a file that does not
  authenticate (`AEADBadTagException`: tampered, foreign, or sealed under a key that is gone) or is
  no file of its format, and the encrypted storages load such a file as nothing, as before. any
  other `GeneralSecurityException` (the key store failed: `KeyStoreException`,
  `UnrecoverableKeyException`, ...) becomes the new `StorageUnavailableException` (an
  `IOException`), which reaches the caller of `load`: the client does not make a new key and save
  over a session that may be fine. this holds for the session, update state, peer and secret chat
  storages
- L19: `AtomicFile` deletes the temporary copies of its file (`<name>.<random>.tmp`) that a killed
  process left: a write deletes those over a minute old (a younger one may belong to a write of
  another storage of the same file), `delete` (a logout, `clear`) deletes all of them
- L20: one save lock per `SessionStorage` in the process (`SessionStorageUsers`), taken by the
  client's saves and its first load. `SessionStorage.applyDcUpdate` takes it too and, while a client
  of the process has loaded that storage, makes the change through the client, whose next save
  would otherwise write its older snapshot over it
- L21: a logout drops the stored config (`StoredSession.config`, with the user's
  `autologin_token`) and the one in memory; the next `connect` asks for a fresh one

## why

- android's keystore can fail for a moment (a busy or restarting keystore daemon); that read as
  "no session", and the next connect made a new key and overwrote the user's login for good
- with `FileSessionStorage` a leftover copy holds the plaintext auth keys, and it survived a logout
- a push handler and a running client in one process could each save, and the older snapshot
  landed last
- the config of the previous user stayed on disk for the next one

## verification

new tests: `EncryptedSessionStorageTest.aFailingKeyStoreIsAnErrorAndKeepsTheFile`,
`AtomicFileTest.copiesAKilledProcessLeftAreDeletedByTheNextWriteAndByALogout`,
`PushTest.aDcAddressStoredWithoutTheClientIsNotLostToTheClientsNextSave`; and
`TelegramClientTest.logOutDropsTheKeysOfOtherDcs` checks the config is gone

```
./gradlew :ktproto-client:test --tests '*PushTest' --tests '*TelegramClientTest' --tests '*AtomicFileTest' --tests '*EncryptedSessionStorageTest' --tests '*StoredSaltTest' --tests '*EncryptedUpdateStateStorageTest' --tests '*PeerCacheTest' --tests '*SecretChatStorageTest'
BUILD SUCCESSFUL in 43s
scripts/test-summary.py
ktproto-client (test)                         tests    81  skipped   0  failed   0
```

## left

whether a passing android keystore failure is a `GeneralSecurityException` or a runtime
`ProviderException` (which already reached the caller) was not checked on a phone. an app's own
storage class shares the lock only through the client and `applyDcUpdate`
