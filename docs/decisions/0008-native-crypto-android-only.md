# ADR 0008. native aes, message encryption and pbkdf2; android only

## status

accepted; amends ADR 0001 (the protocol modules no longer run on a plain jvm without a native library)

## context

a benchmark of the library's own code on a slow phone (redmi 5 plus) put the cost of the crypto in kotlin over the
jca, one jca call per aes block: a 512 kb file part took 72 ms to decrypt, 3.3 ms in rust; pbkdf2-hmac-sha512 with
100 000 rounds took 2.04 s, 0.14 s in rust. aes-ige chains every block through the previous plaintext and ciphertext,
so kotlin cannot batch it into fewer calls, and pbkdf2 is about 200 000 small mac calls. every message and every file
part goes through aes-ige, every 2fa check through pbkdf2

## decision

- `ktproto-crypto/src/main/rust` is a rust crate (`libktproto`, the rustcrypto crates `aes`, `ctr`, `sha2` and
  `pbkdf2` only, pinned, with `Cargo.lock`) behind `NativeCrypto`'s jni methods. one native call does a whole mtproto
  2.0 message (`MessageCipher`: msg_key, the key derivation, aes-ige, the msg_key check), a buffer of aes-ige (key
  exchange, `rsaPad`, secret files), a piece of an aes-ctr stream whose state lives in a direct buffer (obfuscation,
  cdn files), or a pbkdf2. no kotlin implementation of these stays, and there is no switch back
- `ktproto-android` builds the crate for arm64-v8a, armeabi-v7a, x86_64 and x86 with the ndk's clang and ships the
  libraries in its aar. android loads the library when the first `TelegramClient` is made; a missing one is an
  `UnsatisfiedLinkError` that names it
- the tests of every module load a build for the machine that runs them (`:ktproto-crypto:cargoHost`, named by the
  system property `ktproto.native.library`). it is never published: ktproto supports android only
- sha-1 and sha-256 of the key exchange, fingerprints and dh checks, rsa and dh with `BigInteger`, the binding message
  of mtproto 1.0 and gzip stay on the jdk: one call each, rarely

## consequences

- building ktproto needs rust with the four android targets and ndk 29.0.14206865, also on ci and jitpack
- an app's jvm tests that run the fake server need the host build too (`docs-site/guide/testing.md`)
- the jni names of `NativeCrypto` are an interface between the jar and the library: `ktproto-android`'s consumer rules
  keep them, and renaming one needs both sides
- a native library has to be safe on any input: it checks every length and range it is given and returns an error
  (thrown as `RuntimeException`) rather than reading outside a buffer, and the release profile unwinds, so a panic in
  an entry point (each runs inside the jni crate's `catch_unwind`) becomes a `RuntimeException` too instead of ending
  the app on bytes from the network. the kotlin side checks lengths first with `require`
