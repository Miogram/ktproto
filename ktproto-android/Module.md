# Module ktproto-android

the android library of ktproto (aar, minSdk 31): `ktproto-client` plus `libktproto.so`, the native
aes and pbkdf2 of the protocol for arm64-v8a, armeabi-v7a, x86_64 and x86, and android defaults for
configuration, encrypted storage and network changes.

it is the top of the module graph and re-exports `ktproto-client` (and through it the protocol
modules and the generated schema), so it is the only ktproto dependency an android app needs.

entry points:

- `androidClientConfig`: a `ClientConfig` with device model, android version, app version and
  language from the device, and the session in `androidSessionStorage`
- `androidSessionStorage`: an `EncryptedSessionStorage` in `noBackupFilesDir`, sealed with
  aes-256-gcm under a non-exportable android keystore key, so auth keys are never in backups and
  never on disk in the clear
- `androidUpdateStateStorage`, `androidPeerStorage`, `androidSecretChatStorage`: the same
  encryption for the update state, the peer cache and secret chats
- `androidKeystoreKey`, `sessionFile`: the keystore key and file behind these storages
- `watchNetwork`: reconnects every session at once when the default network changes, instead of
  waiting out the reconnect backoff; the manifest declares `ACCESS_NETWORK_STATE`

no consumer proguard rules are shipped or needed, see [r8](https://ktproto.miogr.am/guide/r8). more in
[android](https://ktproto.miogr.am/guide/android).

# Package cn.ellerotta.ktproto.android

android client configuration, keystore-encrypted session, update state, peer and secret chat
storage, and the network watcher.
