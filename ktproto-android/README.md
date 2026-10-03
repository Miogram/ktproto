# ktproto-android

android library (aar, namespace `cn.ellerotta.ktproto.android`, minSdk 31) that exposes the
client and adds android helpers

```kotlin
val client = TelegramClient(androidClientConfig(context, apiId, apiHash, testMode = true))
```

- `androidClientConfig`: device model, android version, app version and language from the device,
  session stored with `androidSessionStorage`
- `androidSessionStorage`: `EncryptedSessionStorage` in `noBackupFilesDir/ktproto/<name>.session`,
  so auth keys never end up in backups and are never on disk in the clear. the aes-256-gcm key
  lives in the android keystore (strongbox when available) and cannot be exported; an older
  plaintext file is encrypted on the first load. `encrypted = false` keeps the plain file
- `androidKeystoreKey`: creates or loads such a keystore key
- `watchNetwork`: `client.watchNetwork(context)` reconnects every session at once when the
  default network changes to another network with internet, so the client does not wait out its
  reconnect backoff or a ping timeout on a socket of the old network; close the result to stop.
  the library manifest declares `ACCESS_NETWORK_STATE`
- no consumer proguard rules: nothing in ktproto uses reflection

tests: `./gradlew :ktproto-android:testDebugUnitTest`
