# ADR 0001. Pure Kotlin/JVM modules with an Android library on top

## Status

Accepted.

## Context

The library must run on Android (minSdk 31) and be pure Kotlin. It must also be tested
heavily: TL codecs, crypto vectors, an in-process fake server and integration tests against the
Telegram test DCs. The development machine has about 11 GB of RAM for everything, so build cost
matters.

## Decision

- The protocol layers (`ktproto-core`, `ktproto-crypto`, `ktproto-transport`,
  `ktproto-mtproto`, `ktproto-api`, `ktproto-session`, `ktproto-client`) are plain Kotlin/JVM
  modules compiled to Java 17 bytecode. They only use JDK APIs that Android 12 (API 31) also
  provides: `javax.crypto` (AES/ECB, AES/CTR), `java.security` (SHA-1, SHA-256, SecureRandom),
  `java.math.BigInteger`, `java.util.zip` and `java.nio` sockets.
- `ktproto-android` is an Android library (`com.android.library`, namespace
  `cn.ellerotta.ktproto.android`, minSdk 31) that re-exports the client and adds Android
  specific pieces (file based session storage under `Context.filesDir`).
- Android apps depend on `ktproto-android` (or directly on the JVM modules they need).

## Consequences

- Unit tests, fake server tests and integration tests run on the plain JVM, quickly and without
  an emulator or Robolectric.
- R8 sees ordinary JVM bytecode and can shrink it like any other dependency. The tree-shaking
  proof uses an Android app with R8, so the Android toolchain is still exercised, and R8 reports
  missing classes if a JVM module used an API that does not exist on Android.
- No Android resources or manifest entries are needed in the protocol layers.
