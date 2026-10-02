# Architecture

This document describes the module graph, the data flow and the tree-shaking strategy. It is
updated together with every structural change.

## Module graph

Planned layout (see [PLAN.md](PLAN.md)); modules are added milestone by milestone.

```
ktproto-core        TL runtime: TlWriter, TlReader, TlObject, TlFunction, TlDecoder  [done]
ktproto-crypto      AES-IGE, AES-CTR, SHA, RSA_PAD, pq factorisation, DH checks, KDF  [done]
ktproto-transport   abridged / intermediate / padded intermediate framing, TCP  [done]
ktproto-mtproto     generated MTProto service schema (handshake + service messages)  [done]
ktproto-api         generated Telegram API schema  [done]
ktproto-session     auth key exchange and the encrypted MTProto session  [handshake done]
ktproto-client      TelegramClient: RPC, errors, migration, updates
ktproto-android     Android library (minSdk 31) bundling the above
ktproto-testing     in-process fake Telegram server for tests  [handshake done]
```

The protocol modules are plain Kotlin/JVM; only `ktproto-android` is an Android library. See
[ADR 0001](decisions/0001-jvm-modules-with-android-aggregator.md).

## Build structure

- `build-logic/` is an included build that provides convention plugins. Every library module
  applies `ktproto.kotlin-library`, which enables explicit API mode, Java 17 bytecode, JUnit
  Platform tests and Kover coverage.
- Versions live in `gradle/libs.versions.toml`.

## Code generation and tree shaking

TL classes are generated at build time from `schema/*.tl` by the `ktproto.tl-schema` plugin
(`build-logic`). The design is recorded in [ADR 0002](decisions/0002-tl-code-generation.md):

- one class per constructor and per function, a sealed interface per multi-constructor type;
- decoders are companion objects that only reference the constructors of their own type;
- every function decodes its own result (`TlFunction.decodeResult`);
- no global registry, no reflection, no static initializers with side effects.

Calling one method therefore keeps only that method class and the closure of its result type.

## Public API boundary

Declarations that other ktproto modules need but applications should not use are marked with
`@InternalKtprotoApi` (see [ADR 0003](decisions/0003-internal-api-opt-in.md)).
