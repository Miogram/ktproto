# architecture

how ktproto is put together: the modules and what each depends on, how one session runs, how
updates reach an app, and the rules that keep an app's build small. you do not need any of this
to use the library, but it explains why the api looks the way it does.

## module graph

ktproto is ten library modules, published with a bom that aligns their versions. each depends only on the ones below it:

```text
ktproto-core                 tl runtime, library version
  ^-- ktproto-crypto         aes-ige, aes-ctr, rsa_pad, dh checks, kdf, srp, secret chat crypto
  ^-- ktproto-transport      tcp transports, obfuscation, proxies
  ^-- ktproto-mtproto        generated: mtproto service schema
  ^-- ktproto-api            generated: telegram api schema
  ^-- ktproto-secret         generated: end-to-end schema of secret chats
        ^-- ktproto-session          key exchange, pfs, encrypted session
              ^-- ktproto-client     TelegramClient, storage, updates, peers, files, secret chats
                    ^-- ktproto-android    android config, keystore storage, network watcher
                    ^-- ktproto-testing    fake data centers, for tests only
```

| you write | depend on |
|-----------|-----------|
| an android app | `ktproto-android` |
| tests | `ktproto-testing` in test source sets |

everything below `ktproto-android` is a plain kotlin/jvm library compiled for java 17 that uses
only jdk apis android 12 also has (`java.security`, `java.math.BigInteger`, `java.util.zip`,
sockets), and r8 shrinks it like any other dependency. aes-ige, aes-ctr, the encryption of whole
messages and pbkdf2 run in `libktproto`, a small rust library that `ktproto-android` ships for
each abi, one native call per message, file part or stream piece. the protocol code is tested on
an ordinary jvm with a build of that library for the test machine. the reference of each module is under
[/api/](/api/index.html).

## generated schema classes

telegram describes its protocol in [tl](https://core.telegram.org/mtproto/TL) schemas. ktproto
generates kotlin classes from three of them at build time:

| schema | module | package |
|--------|--------|---------|
| [mtproto service schema](https://core.telegram.org/schema/mtproto) | `ktproto-mtproto` | `cn.ellerotta.ktproto.mtproto` |
| [api schema](https://core.telegram.org/schema), layer @LAYER@ | `ktproto-api` | `cn.ellerotta.ktproto.api` |
| [end-to-end schema](https://core.telegram.org/schema/end-to-end) | `ktproto-secret` | `cn.ellerotta.ktproto.secret` |

the shape is the same in each:

- one class per constructor in `types[.namespace]`, an `object` when it has no fields
- one sealed class `Type<Name>` per type with several constructors; a type with one
  constructor is just that class
- one class per method in `functions[.namespace]`, a `TlFunction<R>` (through `TlMethod<R>`) with `R` the
  result type, so `invoke` returns the right type without a cast
- the companion object of each class is its decoder; a sealed type's decoder dispatches only
  over its own constructors

for example `messages.sendMessage` is
[`cn.ellerotta.ktproto.api.functions.messages.SendMessage`](/api/ktproto-api/cn.ellerotta.ktproto.api.functions.messages/index.html)
and `inputPeerSelf` is `cn.ellerotta.ktproto.api.types.InputPeerSelf`, a `TypeInputPeer`.

## tree shaking

an app that calls three methods should not ship two thousand classes. that rules out the usual
design of a tl library, a global map from constructor numbers to decoders, because such a map
references every class and r8 can remove none of them. ktproto follows three rules instead:

- **no registry.** decoding starts from the method that was called: each `TlFunction` decodes
  its own result, and each decoder only names the constructors of its own type
- **no reflection.** nothing is looked up by name at runtime, so no keep rules are needed
- **no side effects in static initializers.** loading one class never drags in others

what stays after r8 is the closure of the methods an app calls and their result types. an
android app that calls one method keeps under a hundred of the roughly 2600 generated top-level
api classes. see [r8 and tree shaking](/guide/r8) for how to check this in your own build.

the same rule shapes the client. features that would pull in large parts of the schema live
outside `TelegramClient`, as separate classes or extension functions:

| feature | where | what an app that does not use it saves |
|---------|-------|-----------------------------------------|
| decoded updates | `updates()`, `UpdatesManager` | the whole `Updates` type graph |
| peer cache | `PeerCache` | access hash bookkeeping |
| secret chats | `SecretChats` | all of `ktproto-secret` |
| downloads and cdn | `downloadFile` | `upload.*` and cdn classes |
| pushes | `registerPushDevice`, `decryptPush` | push decoding |
| deep links | `parseTelegramLink` | the link parser |

this is why there is no `client.updates` property: if `TelegramClient` itself decoded updates,
every app would keep every update constructor, even one that only downloads files. the client
only offers raw update bytes (`rawUpdates`) and a hook for results; whoever wants typed updates
calls `updates()` or creates an `UpdatesManager`, and pays for them there.

## internal api

kotlin's `internal` is per module, but crypto primitives, transport framing and session
internals must be visible to the other ktproto modules. such declarations are public and carry
`@InternalKtprotoApi`, an opt-in annotation at error level:

```kotlin
@OptIn(InternalKtprotoApi::class) // only if you really need it
val digest = sha256(bytes) // cn.ellerotta.ktproto.crypto.sha256 is internal api
```

the ktproto modules opt in for each other. an app should not: these declarations may change in
any release without notice. everything without the annotation is the supported api, and the
[api reference](/api/index.html) shows the annotation on every declaration that has it.

## the session actor

each connection to a data center is driven by one session in `ktproto-session`. a session is an
actor: one coroutine owns all of its protocol state (msg_ids, seq_no, server salts, pending
requests, acks), and everything else talks to it through a channel. there are no locks in the
protocol code.

```text
caller --invoke(fn)--> event channel --> session actor --encrypt--> transport --> tcp
                                              ^                                    |
             reader coroutine --incoming------+------------- decrypt <-------------+
             timer --tick at the deadline-----+   acks, re-sends, pings, salts, key renewal
```

- a caller's `invoke` puts the request on the channel and suspends until its answer arrives
- a reader coroutine per connection decrypts frames and hands them to the actor, which checks
  them against the [security guidelines](https://core.telegram.org/mtproto/security_guidelines)
  and matches `rpc_result`s to requests
- there is no periodic tick: after each batch of events the actor computes when it next needs to
  act (an ack, a re-send, a ping, a salt or key renewal) and one timer waits for that moment;
  an idle session without a connection sleeps
- a connection that stops answering is replaced, and requests the server did not confirm go
  again on the new connection; one that was confirmed is not sent twice, its answer comes on
  the new connection

`TelegramClient` keeps several sessions per data center: a main session for ordinary calls, and
separate download and upload sessions that open on demand and close when idle. it gives each a
temporary key for [perfect forward secrecy](/guide/sessions-and-dcs#perfect-forward-secrecy)
and wraps the calls of every connection in `invokeWithLayer(initConnection(...))` until the server has answered one.

## the updates pipeline

telegram pushes updates to the connection that last carried an api call of the logged-in user.
ktproto turns that stream, plus the updates inside call results, into a gap-free sequence:

```text
home dc main session --pushed bytes--> TelegramClient.rawUpdates --+
TelegramClient.invoke results (Updates, messages.affected*) -------+--> UpdatesManager actor
ClientEvent.UpdatesGap, AuthorizationChanged ----------------------+        |
                                                                            v
                          updates.getState / getDifference / getChannelDifference when needed
                                                                            |
                                     writer --> durable consumers (app database, SecretChats)
                                            --> events (Batch, Resync, ChannelResync)
                                            --> UpdateStateStorage (pts, qts, seq, date, channels)
```

- one actor owns the update state and checks every update against its box (the common pts,
  qts, seq or a channel's pts), as described in [working with updates](https://core.telegram.org/api/updates).
  out-of-order updates wait up to a second; real gaps are filled with a difference
- one writer coroutine hands each batch to the durable consumers (`addDurableConsumer`), waits
  for them, then emits it on `events`; the state is saved only after everything before it was
  written. a process killed in between fetches those updates again on its next start
- after a reconnect of the home connection the client emits `ClientEvent.UpdatesGap`, and the
  manager calls `updates.getDifference`, which both catches up and makes the new connection
  the one telegram pushes to
- every five minutes the manager compares its state with `updates.getState` and fetches a
  difference only when something was missed
- the results of your own sends are applied like pushes, so your own messages show up in
  `events` at once

`updates()` is the light alternative: it decodes the pushed updates as a `Flow<TypeUpdates>` and
does nothing else, no gap checks and no saved state.

one update state belongs to one login and one writer. keep one `UpdateStateStorage` per account
and give it to one `UpdatesManager` on the one client that follows that account.

## peers, files and secret chats

the other optional parts follow the same pattern of a small owner with its own lock or actor:

- `PeerCache` reads the `users` and `chats` of any result through the generated field interfaces
  `WithUsers`, `WithChats` and `WithMessages`, so it never needs to name result types. it keeps
  full access hashes, falls back to `input*FromMessage` for [min](https://core.telegram.org/api/min)
  peers, and clears itself when the account changes
- `downloadFile` and `uploadFile` run their parts over several file sessions of a data center,
  in parallel and in order, and follow `FILE_MIGRATE_X`, file reference refreshes and
  [cdn](https://core.telegram.org/cdn) redirects; see [files](/guide/files)
- `SecretChats` keeps a lock and a sender per chat, stores every received message before the
  app sees it, and reuses the file transfers with encryption added per part; see
  [secret chats](/guide/secret-chats)
