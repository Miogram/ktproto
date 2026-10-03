# architecture

this document describes the module graph, the data flow and the tree-shaking strategy. it is
updated together with every structural change

## module graph

planned layout (see [PLAN.md](PLAN.md)); modules are added milestone by milestone

```
ktproto-core        TL runtime: TlWriter, TlReader, TlObject, TlFunction, TlDecoder  [done]
ktproto-crypto      AES-IGE, AES-CTR, SHA, RSA_PAD, pq factorisation, DH checks, KDF  [done]
ktproto-transport   abridged / intermediate / padded intermediate framing, TCP  [done]
ktproto-mtproto     generated MTProto service schema (handshake + service messages)  [done]
ktproto-api         generated Telegram API schema  [done]
ktproto-session     auth key exchange and the encrypted MTProto session  [done]
ktproto-client      TelegramClient: RPC, errors, migration, updates  [done]
ktproto-android     Android library (minSdk 31) bundling the above  [done]
ktproto-testing     in-process fake Telegram server for tests  [handshake done]
```

the protocol modules are plain Kotlin/JVM; only `ktproto-android` is an Android library. see
[ADR 0001](decisions/0001-jvm-modules-with-android-aggregator.md)

## build structure

- `build-logic/` is an included build that provides convention plugins. every library module
  applies `ktproto.kotlin-library`, which enables explicit API mode, Java 17 bytecode, JUnit
  Platform tests and Kover coverage
- versions live in `gradle/libs.versions.toml`

## code generation and tree shaking

TL classes are generated at build time from `schema/*.tl` by the `ktproto.tl-schema` plugin
(`build-logic`). the design is recorded in [ADR 0002](decisions/0002-tl-code-generation.md):

- one class per constructor and per function, a sealed interface per multi-constructor type;
- decoders are companion objects that only reference the constructors of their own type;
- every function decodes its own result (`TlFunction.decodeResult`);
- no global registry, no reflection, no static initializers with side effects;
- constructors with a required `users:Vector<User>`, `chats:Vector<Chat>` or
  `messages:Vector<Message>` field implement `WithUsers`, `WithChats` or `WithMessages`, so
  code reads those fields from any result with one cast instead of a `when` over the schema

calling one method therefore keeps only that method class and the closure of its result type

## public API boundary

declarations that other ktproto modules need but applications should not use are marked with
`@InternalKtprotoApi` (see [ADR 0003](decisions/0003-internal-api-opt-in.md))

## session data flow

```
caller --invoke(fn)--> event channel --> session actor --encrypt--> transport --> tcp
                                              ^                                    |
             reader coroutine --Incoming------+------------- decrypt <-------------+
             tick (250 ms) -------------------+  acks, resends, pings
```

the actor is the only owner of msg_ids, seq_no, salts, pending requests and acks, so the
session needs no locks; callers suspend on a `CompletableDeferred` per request

## updates

```
home dc session --unhandled--> TelegramClient.updates() --+
TelegramClient.invoke results (Updates, affected*) -------+--> UpdatesManager actor --> events (Batch, Resync, ChannelResync)
ClientEvent.UpdatesGap, AuthorizationChanged -------------+        |  getState / getDifference / getChannelDifference
                                                                   +--> UpdateStateStorage (pts, qts, date, seq, channel pts)
```

`UpdatesManager` lives in `ktproto-client` but outside `TelegramClient`: an app that never
creates one does not keep the `Updates` type graph. the client only offers an internal result
hook. one actor coroutine owns the state, so there are no locks; it checks every update against
its box (common pts, qts, seq, or a channel pts), buffers out-of-order updates for 0.5 s and
fills real gaps with a difference. what it emits is gap-free and duplicate-free

the client alone decides whether a 401 ended the login (a logout error from the home dc while
logged in) and then emits `AuthorizationChanged(null)`; the manager clears its state on that
event and treats other 401s like any failed call, so a session ended elsewhere is reported once
wherever the 401 shows up first

## tree-shaking result

`samples/r8-probe` calls only `help.getNearestDc`. r8 keeps 76 of 2592 generated top-level api
classes (128 of 5037 including companions); the dex shrinks from 11,628,280 to 286,728 bytes.
see [ADR 0004](decisions/0004-tree-shaking-proof.md) and `scripts/tree-shaking-report.py`
