# getting started

this page takes an android app from an empty build to a logged in account: add the dependency, create a `TelegramClient`, log in with a phone code, send a message, receive updates and close the client again. every snippet on this page is compiled and runs in ktproto's own tests against the [fake server](/guide/testing), so it matches the api of @VERSION@.

## add the dependency

add jitpack for ktproto's group as [installation](/guide/installation#jitpack) shows (no account or token; github packages and an included build work too), then the bom and one module:

```kotlin
dependencies {
    implementation(platform("com.github.Miogram.ktproto:ktproto-bom:v@VERSION@"))
    implementation("com.github.Miogram.ktproto:ktproto-android")
}
```

`ktproto-android` brings `ktproto-client` and the native crypto library with it, and the generated schema of layer @LAYER@ (`cn.ellerotta.ktproto.api.functions.*` and `cn.ellerotta.ktproto.api.types.*`) and kotlinx-coroutines.

you also need your own `api_id` and `api_hash` from [my.telegram.org](https://my.telegram.org). keep them out of the repository: read them from the environment, `local.properties` or `BuildConfig` fields filled in by ci.

## create a client

a `TelegramClient` is configured once with a `ClientConfig`. the only required values are the api id and hash; the `storage` decides where the session (auth keys, home dc, user id) lives between runs. the default keeps it in memory, so every start would mean a new login:

<<< @/../docs-samples/src/main/kotlin/cn/ellerotta/ktproto/samples/GettingStarted.kt#config{kotlin}

a `FileSessionStorage` writes the file atomically and readable by the owner only, but in plaintext. an auth key is as good as the login, so encrypt it where you can. `EncryptedSessionStorage` seals the file with aes-256-gcm under a key you supply, for example one from a hardware backed key store:

<<< @/../docs-samples/src/main/kotlin/cn/ellerotta/ktproto/samples/GettingStarted.kt#encrypted-config{kotlin}

::: tip android
on android use `androidClientConfig(context, apiId, apiHash)`. it fills in the device model, android and app version and the language, and stores the session encrypted under a key of the android keystore in a folder that is never backed up. see [android](/guide/android).
:::

other options of `ClientConfig` (test servers, proxies, flood wait threshold, perfect forward secrecy) are described in the [api reference](/api/ktproto-client/cn.ellerotta.ktproto.client/-client-config/index.html) and in [sessions and dcs](/guide/sessions-and-dcs).

## connect and log in

`connect()` opens the connection to the home dc, runs the [key exchange](https://core.telegram.org/mtproto/auth_key) on the first start and returns telegram's `help.getConfig`. a restored session already carries a user, so check `userId` before asking for a code:

<<< @/../docs-samples/src/main/kotlin/cn/ellerotta/ktproto/samples/GettingStarted.kt#connect{kotlin}

the phone login is two calls of the [api](https://core.telegram.org/api/auth): `auth.sendCode` sends a code to the user's other telegram apps (or by sms), `auth.signIn` checks it. an account with two-step verification answers `SESSION_PASSWORD_NEEDED`; `checkPassword` then fetches the [srp](https://core.telegram.org/api/srp) parameters and sends the proof, so the password itself never leaves the device:

<<< @/../docs-samples/src/main/kotlin/cn/ellerotta/ktproto/samples/GettingStarted.kt#login{kotlin}

`code` and `password` are suspending functions, so a ui can wait for the user while the call is in flight. a dc migration (`PHONE_MIGRATE_X`, `USER_MIGRATE_X`) is followed inside the client: the calls above work whatever dc the account lives on.

### qr code login

instead of a phone code the user can scan a code with a telegram app that is already logged in. `qrLogin()` emits `tg://login?token=…` urls, a new one before each expires, and ends once a token was accepted. the same password step follows when the account needs it:

<<< @/../docs-samples/src/main/kotlin/cn/ellerotta/ktproto/samples/GettingStarted.kt#qr-login{kotlin}

see [qr login](https://core.telegram.org/api/qr-login) for how the token flows.

## send a message

`invoke` takes any generated function and returns its typed result. `InputPeerSelf` is the account's own saved messages; `randomId` lets telegram drop a send that went out twice:

<<< @/../docs-samples/src/main/kotlin/cn/ellerotta/ktproto/samples/GettingStarted.kt#send-message{kotlin}

other chats need an `InputPeer` with an access hash. the `PeerCache` below keeps them for you.

## receive updates

telegram pushes [updates](https://core.telegram.org/api/updates) to the connection: new messages, edits, reads, typing. `TelegramClient.updates()` is the raw flow of what arrives. most apps want `UpdatesManager` instead, which checks the pts, qts and seq of every update, fills gaps with `updates.getDifference`, saves its state and catches up after a restart. `PeerCache` learns the access hashes of every user and channel the account sees, so you can turn a `Peer` of a message into the `InputPeer` a call needs:

<<< @/../docs-samples/src/main/kotlin/cn/ellerotta/ktproto/samples/GettingStarted.kt#receive-updates{kotlin}

the order matters:

1. start the `PeerCache` before the manager, so it sees the first updates as well
2. collect `events` before `start()`; a collector that subscribes later misses what came before it
3. call `start()`; it catches up from the saved state first

a `Batch` holds updates in the order to apply them, each one exactly once, with the users and chats they mention. `Resync` means telegram cannot say what changed (the account was away too long, or telegram moved the account's pts): reload the dialog list. `ChannelResync` does the same for one channel: it comes once each time the manager loses the channel's place in its updates, and the channel's reloaded dialog gives the place back through `rememberChannel`. your own deletes come as `updateDeleteMessages` and `updateDeleteChannelMessages` like anyone else's, since telegram sends the session that deleted nothing more.

::: tip writing updates to a database
`events` is a hot flow: an update that arrives while your collector is busy is buffered, but one that arrives while no collector runs is gone, and the saved state may already be past it. an app that stores messages registers its writer with `addDurableConsumer` before `start()`: the manager then saves its state only after the writer returned, so a crash replays the updates it did not store.
:::

## close

`close()` ends every session and releases the sockets. the session stays in its storage, so the next `connect()` goes on without a login. close the update manager and peer cache first:

<<< @/../docs-samples/src/main/kotlin/cn/ellerotta/ktproto/samples/GettingStarted.kt#close{kotlin}

`disconnect()` instead only drops the connections; a later `connect()` or call opens them again with the same state.

## errors

calls throw typed exceptions, all subclasses of `MtProtoException`:

| exception | when |
|---|---|
| `RpcException` | telegram answered with an [error](https://core.telegram.org/api/errors): `code` (400, 401, 403, …), `errorMessage` (`PEER_ID_INVALID`), `method` (the call it answered) |
| `FloodWaitException` | an `RpcException` for `FLOOD_WAIT_X` and friends, with `seconds`; the client waits out short ones by itself (up to `floodWaitThresholdSeconds`, 60 by default) |
| `MigrateException` | an `RpcException` for `*_MIGRATE_X`, with `kind` and `dcId`; the client follows these by itself, so an app rarely sees one |
| `TransportErrorException` | the server sent a transport error code instead of a reply |
| `AuthKeyExchangeException` | the key exchange failed one of the [security checks](https://core.telegram.org/mtproto/security_guidelines) |
| `SessionClosedException` | the client was closed while the call was pending |

catch the specific ones first:

<<< @/../docs-samples/src/main/kotlin/cn/ellerotta/ktproto/samples/GettingStarted.kt#errors{kotlin}

an `RpcException` thrown by `invoke` carries the caller's suspended functions in its stack trace, so a log shows which line of the app made the call.

### logged out elsewhere

when the user ends the session from another device, or the account is deleted, the next call fails with a 401 and `client.events` emits `ClientEvent.AuthorizationChanged(null)` once. that is the signal to show the login again:

<<< @/../docs-samples/src/main/kotlin/cn/ellerotta/ktproto/samples/GettingStarted.kt#logged-out{kotlin}

## next steps

- [file uploads and downloads](/guide/files): photos, documents, progress and resume
- [secret chats](/guide/secret-chats): end-to-end encrypted chats
- [android](/guide/android): keystore storage, network changes, lifecycle
- [testing](/guide/testing): run your own code against fake telegram dcs
- the [api reference](/api/index.html) of every module
