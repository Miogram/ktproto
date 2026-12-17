# ktproto

[![licence: gpl-3.0-only](https://img.shields.io/badge/licence-GPL--3.0--only-475d92)](LICENSE)
[![tl layer 236](https://img.shields.io/badge/tl%20layer-236-535e78)](https://core.telegram.org/schema)
[![android minSdk 31](https://img.shields.io/badge/android-minSdk%2031-535e78)](ktproto-android)

a kotlin implementation of telegram's [mtproto 2.0](https://core.telegram.org/mtproto)
for android (minSdk 31), built to be tree-shakeable. aes-ige, aes-ctr, whole message encryption and pbkdf2 run in a
small rust library (`libktproto`, the rustcrypto crates) that `ktproto-android` ships for arm64-v8a, armeabi-v7a,
x86_64 and x86

- tl runtime and a code generator for the current schema (layer 236, 1788 constructors and 908
  methods), with no constructor registry and no reflection, so r8 keeps only what an app calls;
  a message or update of a newer layer costs only itself (`TypeMessage.Undecodable`) when the
  rest of the result still decodes, not the whole history page or update batch
- auth key exchange with every check of the security guidelines, perfect forward secrecy with
  temporary keys bound by `auth.bindTempAuthKey` (on by default)
- mtproto 2.0 encryption, msg_id and seq_no rules, salts, acks, containers, gzip_packed,
  re-sends, pings, bad_msg_notification handling, reconnects
- abridged, intermediate and padded intermediate transports over tcp, obfuscated by default
- `TelegramClient`: coroutine based calls, dc migration, flood waits, authorization transfer,
  session storage, updates as a `Flow`, `disconnect` and `connect` again without losing state
- file downloads (`downloadFile`): 128 kb parts, 512 kb and 1 mb ones on a fast link, 8 in flight over four download sessions and emitted in order,
  over the media address of the dc, resume or seek with a start offset, `FILE_MIGRATE_X`,
  parts retried for as long as the download runs, file reference refresh, cdn redirects with sha-256 checks of every part;
  ipv6 addresses as a fallback for every session
- qr code login (`qrLogin`): renewed tokens, dc migration, 2fa after the scan
- push notifications (`registerPushDevice`, `decryptPush`): fcm registration with a secret kept
  in the session, optionally without the silent pushes of muted chats (`noMuted`), and decryption of encrypted pushes into a typed `PushNotification`
- file uploads (`uploadFile`): 128 kb parts (32 kb on a slow uplink), up to 64 in flight over four upload sessions on the
  media address of the dc, as many as the dc's uplink carries in two seconds and none while a call of the main session
  waits, md5 for small files, `saveBigFilePart` for big ones, retries per part, and an `UploadResume` to go on with the
  parts an earlier upload saved
- unthrottled transfers (`setTransferOptions(TransferOptions(unthrottled = true))`): 1 mb download parts from the first,
  16 parts in flight, eight download and eight upload sessions per dc (telegram's own limit of accounts without premium stays)
- voice message waveforms (`encodeWaveform`, `decodeWaveform`) and stripped photo thumbnails
  (`expandStrippedThumbnail`)
- deep links (`parseTelegramLink`): every `tg:` and `t.me` link type of
  [the links page](https://core.telegram.org/api/links) into a typed `TelegramLink`, without
  the network
- `UpdatesManager`: gap-free updates with pts, qts and seq checks, `updates.getDifference` and
  `updates.getChannelDifference`, a saved update state that catches up after a restart, and an
  `updates.getState` check every 5 min that fetches a difference only when something was missed
- `PeerCache`: access hashes of every user and channel the account sees, saved across
  restarts, with the [min](https://core.telegram.org/api/min) rules (`input*FromMessage`
  instead of unusable hashes), lookups by id, username and phone
- in-process fake telegram server for offline tests, integration tests against the telegram
  test servers

## modules

| module | content |
|--------|---------|
| `ktproto-core` | tl reader/writer, `TlObject`, `TlFunction`, gzip |
| `ktproto-crypto` | aes-ige, aes-ctr and mtproto 2.0 messages (native, `src/main/rust`), rsa_pad, pq factorization, dh checks, key derivation, secret chat encryption |
| `ktproto-transport` | transports, tcp, obfuscation |
| `ktproto-mtproto` | generated mtproto service schema |
| `ktproto-api` | generated telegram api schema |
| `ktproto-secret` | generated end-to-end schema of secret chat contents |
| `ktproto-session` | auth key exchange, encrypted session |
| `ktproto-client` | `TelegramClient`, storage, updates, peer cache, downloads, secret chats |
| `ktproto-android` | android library with the native crypto library for every abi, device config, session and peer storage and a network watcher |
| `ktproto-testing` | fake telegram dcs on loopback for the tests of ktproto and of apps built on it |
| `ktproto-bom` | bill of materials: one version for every module |

see [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) and [docs/PROTOCOL.md](docs/PROTOCOL.md)

## quick start

requirements: jdk 17, android sdk with platform 37 and ndk 29.0.14206865 (`sdk.dir` in `local.properties`), rust
through rustup with the android targets
(`rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android i686-linux-android`); gradle
finds cargo through `-Pcargo`, `$CARGO` or `~/.cargo/bin/cargo`. the tests load a build of the native library for the
machine they run on (`:ktproto-crypto:cargoHost`), which no artifact contains

```
./gradlew build                 # all modules and unit/fake server tests
scripts/check-all.sh            # everything: coverage, r8 proof, integration tests
```

## install

ktproto builds on [jitpack](https://jitpack.io/#Miogram/ktproto) from every tag, no account or token needed; the bom
`ktproto-bom` gives every module one version:

```kotlin
// settings.gradle.kts
dependencyResolutionManagement {
    repositories {
        exclusiveContent {
            forRepository { maven("https://jitpack.io") }
            filter { includeGroup("com.github.Miogram.ktproto") }
        }
        google()
        mavenCentral()
    }
}

// build.gradle.kts
dependencies {
    implementation(platform("com.github.Miogram.ktproto:ktproto-bom:v0.6.0"))
    implementation("com.github.Miogram.ktproto:ktproto-android")
    testImplementation("com.github.Miogram.ktproto:ktproto-testing")  // fake dcs for your tests
}
```

the same artifacts are on github packages as `cn.ellerotta.ktproto:<module>:0.6.0` (github asks for a token with
`read:packages` there even for public packages); maven central: not yet.

every module ships a sources jar (without comments), a javadoc jar (dokka html), a pom with licence and scm, and
gradle module metadata; `ktproto-android` is the release aar, with `libktproto.so` for arm64-v8a, armeabi-v7a, x86_64
and x86. ktproto runs on android only: the jvm modules need that library, and no artifact carries one for a desktop
jvm. an app's jvm tests that run `ktproto-testing` load a host build of it, see `docs-site/guide/testing.md`. the guide `docs-site/guide/installation.md` has the
version catalog and the github packages variant; `docs-site/guide/publishing.md` how a release is published.

`./gradlew publishToMavenLocal` puts every artifact into `~/.m2`, and `scripts/check-published.sh` builds
`samples/maven-consumer` against the published artifacts only (through the bom, with `mavenLocal()` filtered to
the group). or use ktproto as an included build:

```kotlin
// settings.gradle.kts of your app
includeBuild("../ktproto")

// app/build.gradle.kts
dependencies {
    implementation("cn.ellerotta.ktproto:ktproto-android:0.6.0")
}
```

the version is `version` in `gradle.properties`. at runtime `KtprotoVersion.NAME` (in
`ktproto-core`) holds it with the commit, e.g. `0.4.7-99e9e81`, `-dirty` for a build with
uncommitted changes and the plain version for a build without git; the maven version stays
plain. the tl layer is `cn.ellerotta.ktproto.api.LAYER`

## usage

```kotlin
val client = TelegramClient(androidClientConfig(context, apiId, apiHash, testMode = true))
val config = client.connect()

val sent = client.invoke(SendCode(phone, apiId, apiHash, CodeSettings())) as SentCode
val auth = try {
    client.invoke(SignIn(phone, sent.phoneCodeHash, phoneCode = code))
} catch (e: RpcException) {
    if (e.errorMessage != "SESSION_PASSWORD_NEEDED") throw e
    client.checkPassword(password)                 // 2fa: srp proof, auth.checkPassword
}

client.invoke(SendMessage(peer = InputPeerSelf, message = "hello", randomId = Random.nextLong()))

val updates = UpdatesManager(client, FileUpdateStateStorage(File("account.updates")))
val peers = PeerCache(client, FilePeerStorage(File("account.peers")), updates)
peers.start()                                                        // before updates.start()
scope.launch { updates.events.collect { event -> println(event) } }   // Batch, Resync, ChannelResync
updates.start()

val peer = peers.inputPeer(dialog.peer) ?: return                    // null: no usable access hash
client.invoke(GetHistory(peer, offsetId = 0, offsetDate = 0, addOffset = 0, limit = 50, maxId = 0, minId = 0, hash = 0))
```

when the session is ended elsewhere (another device, deleted account) the next call fails with a
401 `RpcException` and `client.events` emits `ClientEvent.AuthorizationChanged(null)` once: show
the login screen

on android, reconnect at once when the default network changes (wifi to mobile, back from
airplane mode) instead of waiting out the reconnect backoff or a ping timeout:

```kotlin
val watcher = client.watchNetwork(context)   // ACCESS_NETWORK_STATE comes with the library manifest
watcher.close()                               // stop watching, e.g. on logout or with the client
```

secret chats (https://core.telegram.org/api/end-to-end) follow the same manager:

```kotlin
val secret = SecretChats(client, androidSecretChatStorage(context)) { event ->
    store(event)                                                       // NewMessage, ChatChanged, ...; acknowledged once it returns
}
secret.start(updates)                                                 // before updates.start()
val chat = secret.request(inputUser)                                  // Waiting until accepted
secret.sendText(chat.id, "hello")                                     // once it is Ready
```

errors are typed: `RpcException` (with `FloodWaitException`, `MigrateException`),
`TransportErrorException`, `AuthKeyExchangeException`, `SessionClosedException`. an `RpcException`
names the call it answered (`method`, in the message: `400 CHANNEL_PRIVATE (channels.getFullChannel)`),
and one thrown by `TelegramClient.invoke` has the caller's suspended functions in its stack

get your own `api_id` and `api_hash` on https://my.telegram.org

a complete compose app using the library lives in the separate Miogram repository (folder `ktproto-poc`)

## documentation

the documentation site, guides and the api reference of every module, is built by `./gradlew docs` into
`build/docs-site` (vitepress for the guides in `docs-site/`, dokka for the api; node 20 or newer). the code in the
guides comes from the `docs-samples` module, compiled and tested by `./gradlew build`.


- [AGENTS.md](AGENTS.md): rules and next steps for contributors
- [docs/PLAN.md](docs/PLAN.md), [docs/PROGRESS.md](docs/PROGRESS.md)
- [docs/TESTING.md](docs/TESTING.md), [docs/NOTES.md](docs/NOTES.md)
- [docs/10-11-sec-audit.md](docs/10-11-sec-audit.md): open findings of the security review of 10 november 2026
- [docs/decisions](docs/decisions), [docs/journal](docs/journal)
- [CHANGELOG.md](CHANGELOG.md)

## licence

ktproto is free software under the [gnu general public license, version 3 only](LICENSE) (`GPL-3.0-only`). an
app that ships ktproto is a combined work and must be distributed under terms compatible with the gpl version 3,
with its corresponding source. code under the gpl version 2 "or later" may be combined with it (used under
version 3); code under "gpl version 2 only" may not

