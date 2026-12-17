# 0262. aes, whole messages and pbkdf2 in native code

## what

- `ktproto-crypto/src/main/rust`: the crate `libktproto` (rust 2024, `aes` 0.9.4, `ctr` 0.10.1, `sha2` 0.11.3, `pbkdf2`
  0.13.0 with hmac only, `jni` 0.22.4, all pinned with `=` and in `Cargo.lock`; release profile opt-level 3, fat lto, one
  codegen unit, `panic = "unwind"`, stripped). seven jni entries of `NativeCrypto`, each inside the jni crate's
  `with_env`, which catches a panic and throws it, like any error it returns, as a `RuntimeException`:
  - `seal(authKey, fromServer, data)`: `data` is `auth_key_id`, room for `msg_key` and the padded plaintext; one call
    hashes `msg_key`, derives `aes_key` and `aes_iv`, encrypts in place and gives the quick ack token
  - `open(authKey, fromServer, payload, encryptedLength, header, wholeWords)`: reads the first blocks to size the body,
    allocates it once, then decrypts every block from the payload (held critical, no copy on art) in 4 kb pieces into
    the header, the body and nowhere (padding), hashing each piece; every block is decrypted and hashed whatever the
    length says, `msg_key` is compared in constant time, then the length against 12 to 1024 bytes of padding. a failed
    check gives null and leaves the header zeroed
  - `ige` in place (16, 24 or 32 byte keys), `ctrInit` and `ctr` (an aes-256-ctr stream whose state lives in a direct
    buffer of `ctrStateSize` bytes, placed aligned in it, so the gc frees it with its `AesCtr`), `pbkdf2Sha512`
- kotlin: `NativeCrypto` loads the library in one place: `System.loadLibrary("ktproto")` on android, or a copy of the
  file named by `-Dktproto.native.library` (one per class loader, for robolectric's sandboxes); a failure is an
  `UnsatisfiedLinkError` that names what is missing. `TelegramClient`'s constructor loads it (`loadNativeCrypto`)
- `MessageCipher.seal` and `open` replace `MtProtoKdf.messageKey`, `messageKeyLarge` and `aesKeyIv`, deleted.
  `EncryptedMessages` writes the header, body and padding straight into the array that is sent and seals it in place;
  `decrypt` gets the body as the one array it allocates (before: the payload's copy, the plaintext, the body).
  `SecretChatCrypto`, `PushNotification.decryptJson` and the fake's `encryptPushPayload` use the same two calls.
  `AesIge` and `AesCtr` keep their api over the native calls (their kotlin loops deleted), with `encryptInPlace`,
  `decryptInPlace` and `processInPlace`; `ObfuscatedConnection` decrypts the bytes it reads in place.
  `PasswordSrp.pbkdf2Sha512` is one native call. sha-1 and sha-256 of the key exchange, fingerprints and dh checks,
  mtproto 1.0 of the binding message, rsa, dh and gzip stay on the jdk
- build: `CargoBuildTask` in build-logic. `:ktproto-crypto:cargoHost` builds the host library into
  `ktproto-crypto/build/rustHost`; the convention plugins make every `Test` task depend on it and set
  `ktproto.native.library`. `:ktproto-android:cargoAndroid` builds arm64-v8a, armeabi-v7a, x86_64 and x86 with the ndk's
  clang for api 31 (ndk 29.0.14206865, `-z max-page-size=16384`), added to the aar's jni libraries as a generated
  directory of every variant. cargo's target directories are under each module's `build/`. `ktproto-android`'s
  `consumer-rules.pro` keeps the names of `NativeCrypto`'s native methods; the library looks up no class
- session: a request's log text (`function.toString()`, cut to 300 characters with `logRequestBodies`) is made lazily
  on the session's thread when a line first names it, not on every `invoke`
- docs: ADR 0008, README and the guides (installation, testing, faq, architecture, android, r8, getting started, the
  dokka page): ktproto is android only, how jvm tests get the host build; ci, publish and jitpack install rust's android
  targets and the ndk

## why

a benchmark of the library's code on a redmi 5 plus (ktbench 1.2.0): a 512 kb message decrypted in 72 ms in kotlin and
3.3 ms in rust; pbkdf2-hmac-sha512 with 100 000 rounds took 2.04 s and 0.14 s. aes-ige makes one jca call per 16 byte
block, so kotlin cannot batch it; pbkdf2 is about 200 000 small mac calls. every file part and message goes through
the first, every 2fa check through the second. the owner decided that what moves to rust leaves kotlin, with no
fallback and no switch, and that ktproto supports android only

## based on

- https://core.telegram.org/mtproto/description (msg_key, aes_key and aes_iv, aes-ige)
- https://core.telegram.org/mtproto/security_guidelines (msg_key checked over the whole plaintext before the length,
  in constant time; a failed length check answered like a failed msg_key check)
- https://core.telegram.org/mtproto/mtproto-transports#transport-obfuscation and #quick-ack
- https://core.telegram.org/api/end-to-end, https://core.telegram.org/api/push-updates, https://core.telegram.org/api/srp

## verification

the known answers in the kotlin tests (aes-256-ige of 64 bytes, 16 kb and 512 kb; messages of 64 bytes in both
directions and of 1 kb, 16 kb and 512 kb with their quick ack tokens; secret chat messages; a push) were made by the
kotlin code this change deletes: its 0.6.0 jars (`ktproto-crypto`, `-session`, `-core`, built from the sources of
`32c7bae`) run from a small java program with a fixed auth key and a counter random. the new tests call
`MessageCipher`, `processInPlace` and `decryptInPlace`, which that code does not have

rust, this mac (aarch64-apple-darwin, cargo 1.99.0):

```
cargo test --release --locked            # in ktproto-crypto/src/main/rust, CARGO_TARGET_DIR=../../../build/cargo
test result: ok. 9 passed; 0 failed; 0 ignored; 0 measured; 0 filtered out
cargo clippy --release --locked --all-targets
(no warnings)
cargo check --release --locked --target {aarch64-linux-android,armv7-linux-androideabi,i686-linux-android,x86_64-linux-android}
Finished `release` profile [optimized] target(s)
```

the build pc, rebased on `next` (`d3aebf1`):

```
/tmp/standalone-gradle.sh /Users/ian/miogram/wt/ktp-native :ktproto-crypto:test :ktproto-mtproto:test :ktproto-secret:test \
  :ktproto-transport:test :ktproto-session:test :ktproto-testing:test :ktproto-client:test :ktproto-android:testDebugUnitTest \
  :ktproto-android:assembleDebug :docs-samples:testDebugUnitTest --continue
BUILD SUCCESSFUL in 11m 13s
ktproto-crypto 51/0, ktproto-mtproto 10/0, ktproto-secret 7/0, ktproto-transport 42/0, ktproto-session 121/0,
ktproto-testing 13/0, ktproto-client 355/0, ktproto-android 9/0, docs-samples 17/0 (tests/failed, none skipped)

/tmp/standalone-gradle.sh /Users/ian/miogram/wt/ktp-native :ktproto-crypto:test :ktproto-crypto:animalsnifferMain \
  :ktproto-session:animalsnifferMain :samples:r8-probe:assembleRelease --continue
BUILD SUCCESSFUL in 37s
ktproto-crypto 51/0
scripts/tree-shaking-report.py: every check ok
```

`unzip -l ktproto-android/build/outputs/aar/ktproto-android-debug.aar` (and the r8 probe's release apk under `lib/`):

```
502592  jni/arm64-v8a/libktproto.so
408484  jni/armeabi-v7a/libktproto.so
653216  jni/x86/libktproto.so
605640  jni/x86_64/libktproto.so
```

`llvm-readelf -lW` of the arm64-v8a and x86_64 libraries: every `LOAD` aligned `0x4000`; 7 `Java_` symbols exported;
`NEEDED` only `libc.so` and `libdl.so`. the host library is only in `ktproto-crypto/build/rustHost`, in no artifact

## left

- not run on a phone here: the four android libraries are built and packed, the arm64 one is what the benchmark
  measured in its own crate
- jitpack's build image is unknown: `jitpack.yml` installs rustup, the four targets and the ndk with whichever
  sdkmanager the image has, untested
- an app's jvm tests on published artifacts must build the host library from ktproto's source of the same version
