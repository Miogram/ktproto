# android

`ktproto-android` is a small aar on top of `ktproto-client`: `libktproto.so`, the native aes and pbkdf2 of the protocol, for arm64-v8a, armeabi-v7a, x86_64 and x86, a `ClientConfig` filled in from the device, session, update, peer and secret chat storage encrypted under keys of the android keystore, and a network watcher that reconnects as soon as the phone changes networks. everything else, the client itself included, is the plain jvm library, so the rest of this guide set applies unchanged.

## requirements

| | |
|---|---|
| minSdk | 31 (android 12) |
| permissions | `ACCESS_NETWORK_STATE` comes with the library's manifest; add `INTERNET` to the app's own |
| r8 | no rules to add, see below |

add the dependency as in [installation](/guide/installation):

```kotlin
dependencies {
    implementation(platform("cn.ellerotta.ktproto:ktproto-bom:@VERSION@"))
    implementation("cn.ellerotta.ktproto:ktproto-android")
}
```

## the client config

`androidClientConfig` returns a `ClientConfig` with the device model (`Build.MANUFACTURER` and `MODEL`), the android version, the app's `versionName` and the system language, which telegram shows in the user's list of active sessions. the session goes to `androidSessionStorage`:

<<< @/../docs-samples/src/main/kotlin/cn/ellerotta/ktproto/samples/Android.kt#android-config{kotlin}

pass `testMode = true` to use telegram's [test servers](https://core.telegram.org/api/auth#test-accounts), and `sessionName` for a second account (each name gets its own files and keys). any other option goes through `copy`, since the result is a plain data class.

## encrypted storage

every storage of the library has an android version that encrypts with aes-256-gcm under its own key in the android keystore:

| function | file under `noBackupFilesDir/ktproto/` | holds |
|---|---|---|
| `androidSessionStorage(context, name)` | `<name>.session` | auth keys, home dc, user id |
| `androidUpdateStateStorage(context, name)` | `<name>.updates` | pts, qts, seq, the channels' access hashes |
| `androidPeerStorage(context, name)` | `<name>.peers` | access hashes, usernames and phone numbers of contacts |
| `androidSecretChatStorage(context, name)` | `<name>.secret/` | keys and pending messages of secret chats |

the keys are created on first use, inside strongbox when the device has one and in the trusted execution environment otherwise; they cannot be exported. each file has its own random key, wrapped by the keystore key, so the keystore does one small operation per process instead of encrypting whole files. `noBackupFilesDir` is left out of android's automatic backups, so an auth key never ends up in a cloud backup.

what happens when something goes wrong:

- a file that can never be decrypted again (the app was reinstalled and the keystore key is gone, or the file was tampered with) is moved aside to `<file>.unreadable` and loads as empty: the user logs in again
- a keystore error that may pass (a busy strongbox) is thrown from `load`, so `connect` fails and the file stays as it was for the next try
- a plaintext file loads as no session, because anyone able to write it could plant their own keys. an app that stored sessions unencrypted before turns on `migratePlaintext` for as long as its users are moving over:

<<< @/../docs-samples/src/main/kotlin/cn/ellerotta/ktproto/samples/Android.kt#android-migrate{kotlin}

`encrypted = false` keeps plain files, for debugging. `androidKeystoreKey(alias)` gives the same kind of key for a storage of your own.

## network changes

a phone moves between wifi and mobile data all the time. without help the client notices a dead socket only through a ping timeout or its reconnect backoff. `watchNetwork` listens to the `ConnectivityManager` and reconnects every session at once when the default network changes, and ends a reconnect wait when the network works again:

```kotlin
val watcher = client.watchNetwork(context)
// ...
watcher.close() // with the client, or on logout
```

## lifecycle

keep one client per account for the whole process, not per activity or screen: the client holds connections, the update state and the peer cache, and telegram allows only [one main connection per key](/guide/sessions-and-dcs#one-main-session-per-key) anyway. a class owned by the `Application` (or your dependency injection's singleton scope) does it:

<<< @/../docs-samples/src/main/kotlin/cn/ellerotta/ktproto/samples/Android.kt#android-telegram{kotlin}

<<< @/../docs-samples/src/main/kotlin/cn/ellerotta/ktproto/samples/Android.kt#android-application{kotlin}

some points about the android process:

- the client does not need a foreground service to stay correct. when the process is frozen in the background its connections die; once it runs again the client reconnects, and the update manager catches up from its saved state with `updates.getDifference`
- to get messages while the app is not running, register for push notifications with `registerPushDevice` and decrypt them with `decryptPush` (see the [api reference](/api/ktproto-client/cn.ellerotta.ktproto.client/index.html))
- call `close()` on logout or when the account is removed. a killed process needs no cleanup: every storage writes atomically, and updates whose state was not saved yet are fetched again on the next start
- a `ViewModel` observes the client's flows (`state`, `events`, the update manager's `events`, `SecretChats.chats`) instead of owning the client

## r8

ktproto ships no consumer proguard rules and needs none: there is no reflection, no constructor registry and no serialization by name in the library. r8 keeps the generated schema classes the app calls and drops the rest. see [r8 and tree shaking](/guide/r8) for how that works and how to check it in your build.
