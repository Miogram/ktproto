# faq

short answers to the questions that come up first when building on ktproto: credentials, test
servers, platforms, the licence, threads, logging, errors and coroutines.

## where do i get an api_id and api_hash?

log in on [my.telegram.org](https://my.telegram.org), open "api development tools" and create an
application. you get a numeric `api_id` and a string `api_hash`; pass both to `ClientConfig` (or
`androidClientConfig`). they identify your app, not a user, and telegram shows the app's name in
every user's list of active sessions.

keep them out of your repository: read them from the environment, `local.properties` or your
build's secrets. `ClientConfig.toString()` hides the hash, so a config in a log or crash report
does not leak it. read telegram's [api terms of service](https://core.telegram.org/api/terms)
before you publish an app.

## can i use telegram's test servers?

yes, with `testMode = true`: the client then uses the test dcs and the test rsa key. telegram's
test environment is separate from production, accounts included. phone numbers of the form
`99966XYYYY` (X is the dc, 1 to 3) are reserved for tests and log in with the code XXXXX,
for example `9996621234` with `22222`, see [user authorization](https://core.telegram.org/api/auth#test-accounts).

::: warning
telegram currently does not let accounts log in on the test servers: `auth.signIn` answers
`PHONE_CODE_INVALID` even with the documented code. everything before the login works there (key
exchange, temporary keys, `auth.sendCode`, dc migration). for tests of logged-in behaviour use
the fake cluster of `ktproto-testing`, see [testing](/guide/testing).
:::

## is ktproto kotlin multiplatform?

no. ktproto targets android only. the protocol modules are plain kotlin/jvm libraries built on
`java.security`, `java.math.BigInteger` and java sockets, with their aes and pbkdf2 in a small
rust library that `ktproto-android`, an android library, ships for arm64-v8a, armeabi-v7a, x86_64
and x86. there are no ios, desktop jvm, native or js targets.

## which java and android versions does it need?

| | minimum |
|-|---------|
| android | minSdk 31 (android 12) |
| java | 17 to build (the bytecode targets 17) |
| kotlin | 2.4 or newer (the release is compiled with kotlin 2.4) |

minSdk 31 is the floor `ktproto-android` is built and tested for; the protocol modules use only
jdk apis that android 12 provides.

## what does the licence mean for my app?

ktproto is licensed under the [gnu general public license, version 3 only](https://www.gnu.org/licenses/gpl-3.0.html)
(`GPL-3.0-only`).

- you may use, study, change and share it, also commercially
- an app that includes ktproto and is distributed (for example published in an app store, or
  given to anyone outside your organization) is a combined work: the whole app must be
  distributed under terms compatible with gpl 3.0, and its users get the corresponding source
  code under those terms
- code under licences compatible with gpl 3.0 can be combined with it, including code under
  "gpl 2.0 or later" (which may be used under gpl 3.0), lgpl, apache 2.0, mit and bsd licences.
  code under "gpl 2.0 only" cannot
- using ktproto privately, without distributing the result, places no obligations on you

this is a summary, not legal advice; the licence text in the repository is what counts.

## is TelegramClient thread safe?

yes. a `TelegramClient` is meant to be shared: call `invoke` and the other functions from any
thread or coroutine, concurrently. each session is an actor that owns its protocol state, and
the client guards its own state with locks. the same holds for `UpdatesManager`, `PeerCache` and
`SecretChats`.

your own implementations of `SessionStorage`, `UpdateStateStorage`, `PeerStorage`,
`SecretChatStorage` and `ProtocolLogger` may be called from several threads at once and must be
safe for that.

use one client per login in a process. a second client of the same login is refused with
`MainSessionTakenException`, see [one main session per key](/guide/sessions-and-dcs#one-main-session-per-key).

## how do i see what the library does?

pass a `ProtocolLogger` in `ClientConfig.logger`. it receives one readable line per protocol
event: connects and reconnect waits, key exchanges and temporary keys, the name of each request
and result, re-sends, salts, skipped unknown constructors.

```kotlin
val config = ClientConfig(apiId, apiHash, logger = { line -> Log.d("ktproto", line) })
```

by default the log never contains request or result bodies, because they hold login codes,
hashes, tokens and messages. only `SessionConfig(logRequestBodies = true)` (passed as
`ClientConfig.session`) adds them; use that in development only. without a logger, nothing is
formatted at all.

for performance work, `Tracing.tracer` receives trace sections (decryption, decoding, updates);
on android, forward them to `android.os.Trace`.

## which errors can a call throw?

every protocol error is an `MtProtoException`:

| exception | meaning |
|-----------|---------|
| `RpcException` | telegram answered with an [error](https://core.telegram.org/api/errors): `code` (400, 403, ...), `errorMessage` (`CHANNEL_PRIVATE`), `type` and `parameter` for messages like `FLOOD_WAIT_17`, and `method`, the call it answered |
| `FloodWaitException` | a flood wait longer than the client waits for you; `seconds` is what is left |
| `MigrateException` | a `303` error the client could not follow by itself |
| `SessionClosedException` | the client was closed, or `disconnect` ended a `connect` in progress |
| `TransportErrorException` | a transport error such as `-404` that the client did not recover from |
| `AuthKeyExchangeException` | the key exchange failed |
| `RequestTooLargeException` | the request is over telegram's size limit and was not sent |

besides these, `SecurityCheckException` means a server value failed a check of the
[security guidelines](https://core.telegram.org/mtproto/security_guidelines) and the connection
was dropped, and `TlDecodeException` means an answer did not decode.

the message of an `RpcException` names the call, `400 CHANNEL_PRIVATE (channels.getFullChannel)`,
and an exception thrown by `invoke` carries the stack of the coroutines that called it, so a
crash report points at your code. a login that ended elsewhere also arrives as
`ClientEvent.AuthorizationChanged(null)`, see [logout](/guide/sessions-and-dcs#logout-and-authorizationchanged).

## how does ktproto use coroutines?

- every network call is a `suspend` function and never blocks the calling thread; call it from
  any dispatcher, the main thread included
- streams are flows: `state` and `events` of the client, `updates()`, `UpdatesManager.events`,
  `downloadFile` parts, `qrLogin` steps
- cancelling a coroutine cancels its call on the client side. a request that already went out
  may still be executed by telegram; for sends, use a fresh `random_id` and check the result
  rather than assuming the cancel stopped it
- the client runs its sessions in a scope of its own; `close()` ends it. `disconnect()` closes
  the network but keeps the client, its keys and its storage for a later `connect()`

the only coroutine dependency is kotlinx-coroutines, which `ktproto-client` exposes.
