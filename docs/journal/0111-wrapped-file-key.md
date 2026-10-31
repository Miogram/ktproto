# 0111. encrypted files under a wrapped key of their own

## what

- `GcmEnvelope` writes format 2: `KTPE`, the version, a random aes-256 file key wrapped by the
  given key (its 12 byte iv, the 32 byte key and its tag, the file name and `key` as associated
  data), then the 12 byte iv and the contents under the file key with their tag (the file name as
  associated data, as before). the unwrapped file key stays in memory, so later seals need no
  keystore operation and a new process needs one, the unwrap
- format 1 (the contents under the given key itself) still opens; `EncryptedSessionStorage` and
  `EncryptedPeerStorage` seal a format 1 file again in format 2 right after reading it, like the
  plaintext session migration
- tests: `EncryptedSessionStorageTest.theKeyWrapsAFileKeyAndIsUsedOncePerProcess` (five saves
  call the key provider once, a new storage unwraps once and seals with the same wrapped key),
  `aTamperedWrappedKeyLoadsAsNoSession` (a flipped bit in the wrapping iv, the wrapped key or
  the contents' iv), `aFormatOneFileOpensAndIsSealedAgain`;
  `PeerCacheTest.aFormatOnePeerFileIsReadAndSealedAgain` (300 kb under the key itself, read,
  rewritten in format 2, the next save without the key)

## why

the app measured its cold start on a pixel 10 pro (app journal 0386): the peer cache's file took
4.5 s to decrypt, ten `IKeystoreOperation::update` calls of about 470 ms to `keystore2`, because
android keystore aes runs inside strongbox in small steps. every save of the cache paid the same
in the background. the session file is small but paid a keystore round trip per save too. with
a wrapped file key the keystore only handles 32 bytes per process

## based on

- https://developer.android.com/privacy-and-security/keystore: strongbox "is slower and has fewer
  resources", and keys can be used to wrap others
- nist sp 800-38d, 8.3: random 96 bit ivs under one key stay safe for up to 2^32 encryptions,
  far more than a process seals

## verification

```
./gradlew :ktproto-client:test --tests '*EncryptedSessionStorageTest' --tests '*PeerCacheTest'
ktproto-client/build/test-results/test 15 tests 0 failed

./gradlew build
exit=0
ktproto-client (test)                         tests   137  skipped   0  failed   0
TOTAL                                         tests   308  skipped   1  failed   0
```

the app's sandbox and prod benchmark builds compile against it; the time on the phone is in the
app's journal once measured there

## left

- the keystore keys stay strongbox backed when the device has one; with the file key wrapped
  their speed no longer matters much
