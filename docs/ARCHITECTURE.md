# Architecture

This document describes the module graph, the data flow and the tree-shaking strategy. It is
updated together with every structural change.

## Module graph

Planned layout (see [PLAN.md](PLAN.md)); modules are added milestone by milestone.

```
ktproto-core        TL runtime: TlWriter, TlReader, TlObject, TlFunction, TlDecoder
ktproto-crypto      AES-IGE, AES-CTR, SHA, RSA_PAD, pq factorisation, DH checks, KDF
ktproto-transport   abridged / intermediate / padded intermediate framing, TCP
ktproto-mtproto     generated MTProto service schema (handshake + service messages)
ktproto-api         generated Telegram API schema
ktproto-session     auth key exchange and the encrypted MTProto session
ktproto-client      TelegramClient: RPC, errors, migration, updates
ktproto-android     Android library (minSdk 31) bundling the above
ktproto-testing     in-process fake Telegram server for tests
```

The protocol modules are plain Kotlin/JVM; only `ktproto-android` is an Android library. See
[ADR 0001](decisions/0001-jvm-modules-with-android-aggregator.md).

## Build structure

- `build-logic/` is an included build that provides convention plugins. Every library module
  applies `ktproto.kotlin-library`, which enables explicit API mode, Java 17 bytecode, JUnit
  Platform tests and Kover coverage.
- Versions live in `gradle/libs.versions.toml`.
