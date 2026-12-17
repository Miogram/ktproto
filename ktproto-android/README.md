# ktproto-android

android library (aar, namespace `cn.ellerotta.ktproto.android`, minSdk 31) that exposes the
client, carries the native crypto library and adds android helpers

```kotlin
val client = TelegramClient(androidClientConfig(context, apiId, apiHash, testMode = true))
```

- `androidClientConfig`: device model, android version, app version and language from the device,
  session stored with `androidSessionStorage`
- `androidSessionStorage`: `EncryptedSessionStorage` in `noBackupFilesDir/ktproto/<name>.session`,
  so auth keys never end up in backups and are never on disk in the clear. the aes-256-gcm key
  lives in the android keystore (strongbox when available) and cannot be exported. a plaintext
  file loads as no session (a file planted there would carry someone else's keys);
  `migratePlaintext = true` encrypts one on the first load instead, for apps that stored sessions
  unencrypted before. `encrypted = false` keeps the plain file. a file the keystore key can never
  open again is moved aside to `<name>.session.unreadable`; a keystore error that may pass is
  thrown from `load`, so `connect` fails and the session file stays as it was
- `androidUpdateStateStorage`: `EncryptedUpdateStateStorage` in `ktproto/<name>.updates` under
  keystore key `ktproto-updates-<name>` (the state holds the access hashes of the channels); a
  plaintext file of an older version is encrypted on the first load. `androidPeerStorage` and
  `androidSecretChatStorage` are encrypted the same way
- `androidKeystoreKey`: creates or loads such a keystore key
- `watchNetwork`: `client.watchNetwork(context)` reconnects every session at once when the
  default network changes to another network with internet, so the client does not wait out its
  reconnect backoff or a ping timeout on a socket of the old network; close the result to stop.
  the library manifest declares `ACCESS_NETWORK_STATE`
- `libktproto.so` for arm64-v8a, armeabi-v7a, x86_64 and x86, built by `cargoAndroid` from
  `ktproto-crypto/src/main/rust` with the ndk's clang (16 kb pages); the client loads it when it is made
- one consumer proguard rule (`consumer-rules.pro`): the native method names of `NativeCrypto`,
  which the library binds to. nothing in ktproto uses reflection

tests: `./gradlew :ktproto-android:testDebugUnitTest`
