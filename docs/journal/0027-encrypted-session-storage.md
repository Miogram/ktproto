# 0027. encrypt the session file

## what

- `EncryptedSessionStorage` in `ktproto-client`: aes-256-gcm with any `SecretKey`, file layout
  `KTPE` + format version + 12 byte iv + ciphertext and tag, the file name as associated data.
  undecryptable files load as no session; plaintext files are encrypted on the first load
- `androidKeystoreKey` and an encrypted `androidSessionStorage` by default in `ktproto-android`
- session files are written one at a time; two concurrent saves used to share the temp file

## why

the session file holds the auth keys, which are full access to the account

## based on

- https://developer.android.com/privacy-and-security/keystore
- https://core.telegram.org/mtproto/security_guidelines

## verification

- `./gradlew :ktproto-client:test`: 15 tests (4 new in `EncryptedSessionStorageTest`)
- `./gradlew :ktproto-android:testDebugUnitTest :ktproto-android:assembleRelease`: ok

## left

the keystore itself only runs on a device; the jvm tests use a software key
