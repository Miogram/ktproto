# Plan

ktproto is a pure Kotlin implementation of Telegram's MTProto 2.0 protocol, packaged for
Android (minSdk 31). This file lists the milestones and their checklists. A box is ticked only
after the matching tests pass and the result is recorded in [PROGRESS.md](PROGRESS.md).

## M0. Bootstrap

- [x] Repository identity, README, living documents, journal
- [x] Gradle wrapper (latest stable), version catalog, convention plugins in `build-logic`
- [x] Module layout decided and documented (ADR)

## M1. TL runtime (`ktproto-core`)

- [x] `TlWriter` / `TlReader` for int, long, double, int128, int256, string, bytes, Bool, vectors
- [x] Boxed/bare handling, `TlObject`, `TlFunction<R>`, `TlDecoder<T>` contracts
- [x] gzip_packed unpacking
- [x] Unit tests: primitive round trips, string/bytes padding boundaries (253/254), golden bytes
      from the docs

## M2. Schema and code generation

- [ ] Script that downloads the current TL schemas from core.telegram.org (`schema/*.tl`)
- [ ] TL parser (constructors, functions, flags, conditional fields, generics, bare types)
- [ ] Kotlin generator: one class per constructor, sealed interface per multi-constructor type,
      one class per function, per-type decoders (no global registry)
- [ ] `ktproto-mtproto` (service schema) and `ktproto-api` (API schema) modules
- [ ] Tests: parser tests, generated round trips, golden bytes from the auth key sample

## M3. Crypto (`ktproto-crypto`)

- [ ] AES-256-IGE, AES-256-CTR, SHA-1, SHA-256 wrappers
- [ ] RSA with RSA_PAD, public key fingerprints
- [ ] pq factorisation (Pollard rho, Brent)
- [ ] DH parameter validation (safe prime, generator, g_a/g_b ranges)
- [ ] MTProto 2.0 msg_key and AES key/iv derivation
- [ ] Constant time comparisons, secure random
- [ ] Tests: known vectors, the auth key sample, IGE vectors

## M4. Transports (`ktproto-transport`)

- [ ] Abridged, intermediate, padded intermediate framing (codec layer, pure functions)
- [ ] Transport errors and quick ack detection
- [ ] TCP connection on coroutines
- [ ] Optional obfuscation (AES-CTR) layer
- [ ] Tests: framing round trips, boundary lengths (127*4), loopback socket test

## M5. Auth key exchange (`ktproto-session`)

- [ ] Plain (unencrypted) message envelope
- [ ] req_pq_multi, req_DH_params, set_client_DH_params, retry handling
- [ ] All nonce, hash, fingerprint and DH checks
- [ ] Fake server (`ktproto-testing`) that performs the server side of the handshake
- [ ] Tests: golden sample replay, fake server handshake

## M6. Encrypted session (`ktproto-session`)

- [ ] Encrypt / decrypt with all security checks
- [ ] msg_id generation and time offset, seq_no rules
- [ ] Salts (initial, bad_server_salt, future salts)
- [ ] Acks, containers, gzip_packed, resend, msgs_state_req handling
- [ ] bad_msg_notification handling (16/17/32/33/48 ...)
- [ ] Pings (ping_delay_disconnect keep-alive)
- [ ] Tests: unit tests for every rule, fake server scenarios

## M7. Client (`ktproto-client`)

- [ ] `TelegramClient` with `invoke`, `invokeWithLayer` + `initConnection`
- [ ] Error types (`RpcException`, flood wait, migrate errors)
- [ ] DC migration with authorization export/import
- [ ] Flood wait policy
- [ ] Updates as `Flow`
- [ ] Auth key storage interface
- [ ] Tests: fake server end to end

## M8. Integration tests against Telegram test DCs

- [ ] Separate `integrationTest` task, credentials from env or `local.properties`
- [ ] Auth key exchange against a test DC
- [ ] At least one real RPC call

## M9. Android packaging and tree shaking

- [ ] `ktproto-android` Android library (minSdk 31)
- [ ] R8 probe app that uses one method
- [ ] Script that builds the probe and reports which schema classes survived

## M10. Tooling

- [ ] One command that runs everything (`scripts/check-all.sh`)
- [ ] Coverage report (Kover)
- [ ] GitHub Actions workflow

## M11. Proof-of-concept app (separate repository `ktproto-poc`)

- [ ] Compose + Material 3 Expressive app depending on the library through an included build
- [ ] Connect, key exchange, help.getConfig, log in with test phone, dialogs, send to Saved
      Messages, live protocol log
- [ ] UI test (Robolectric) and an instrumented test
- [ ] `./gradlew assembleDebug` passes

## M12. Final review

- [ ] Security self review of every module
- [ ] Living documents up to date
- [ ] Git history check (identity, subject-only messages)
