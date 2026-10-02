# ktproto-android

android library (aar, namespace `cn.ellerotta.ktproto.android`, minSdk 31) that exposes the
client and adds android helpers

```kotlin
val client = TelegramClient(androidClientConfig(context, apiId, apiHash, testMode = true))
```

- `androidClientConfig`: device model, android version, app version and language from the device,
  session stored with `androidSessionStorage`
- `androidSessionStorage`: `FileSessionStorage` in `noBackupFilesDir/ktproto/<name>.session`, so
  auth keys never end up in backups
- no consumer proguard rules: nothing in ktproto uses reflection

tests: `./gradlew :ktproto-android:testDebugUnitTest`
