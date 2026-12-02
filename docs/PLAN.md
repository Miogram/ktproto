# plan

ktproto is a pure Kotlin implementation of Telegram's MTProto 2.0 protocol, packaged for
Android (minSdk 31). this file lists the milestones and their checklists. a box is ticked only
after the matching tests pass and the result is recorded in [PROGRESS.md](PROGRESS.md)

## M0. bootstrap

- [x] repository identity, README, living documents, journal
- [x] gradle wrapper (latest stable), version catalog, convention plugins in `build-logic`
- [x] module layout decided and documented (ADR)

## M1. TL runtime (`ktproto-core`)

- [x] `TlWriter` / `TlReader` for int, long, double, int128, int256, string, bytes, Bool, vectors
- [x] boxed/bare handling, `TlObject`, `TlFunction<R>`, `TlDecoder<T>` contracts
- [x] gzip_packed unpacking
- [x] unit tests: primitive round trips, string/bytes padding boundaries (253/254), golden bytes
      from the docs

## M2. schema and code generation

- [x] script that downloads the current TL schemas from core.telegram.org (`schema/*.tl`)
- [x] TL parser (constructors, functions, flags, conditional fields, generics, bare types)
- [x] kotlin generator: one class per constructor, sealed interface per multi-constructor type,
      one class per function, per-type decoders (no global registry)
- [x] `ktproto-mtproto` (service schema) and `ktproto-api` (API schema) modules
- [x] tests: parser tests, generated round trips, golden bytes from the auth key sample

## M3. crypto (`ktproto-crypto`)

- [x] AES-256-IGE, AES-256-CTR, SHA-1, SHA-256 wrappers
- [x] RSA with RSA_PAD, public key fingerprints
- [x] pq factorisation (Pollard rho, Brent)
- [x] DH parameter validation (safe prime, generator, g_a/g_b ranges)
- [x] MTProto 2.0 msg_key and AES key/iv derivation
- [x] constant time comparisons, secure random
- [x] tests: known vectors, the auth key sample, IGE vectors

## M4. transports (`ktproto-transport`)

- [x] abridged, intermediate, padded intermediate framing (codec layer, pure functions)
- [x] transport errors and quick ack detection
- [x] TCP connection on coroutines
- [x] optional obfuscation (AES-CTR) layer
- [x] tests: framing round trips, boundary lengths (127*4), loopback socket test

## M5. auth key exchange (`ktproto-session`)

- [x] plain (unencrypted) message envelope
- [x] req_pq_multi, req_DH_params, set_client_DH_params, retry handling
- [x] all nonce, hash, fingerprint and DH checks
- [x] fake server (`ktproto-testing`) that performs the server side of the handshake
- [x] tests: golden sample replay, fake server handshake

## M6. encrypted session (`ktproto-session`)

- [x] encrypt / decrypt with all security checks
- [x] msg_id generation and time offset, seq_no rules
- [x] salts (initial, bad_server_salt, future salts)
- [x] acks, containers, gzip_packed, resend, msgs_state_req handling
- [x] bad_msg_notification handling (16/17/32/33/48 ...)
- [x] pings (ping_delay_disconnect keep-alive)
- [x] tests: unit tests for every rule, fake server scenarios

## M7. client (`ktproto-client`)

- [x] `TelegramClient` with `invoke`, `invokeWithLayer` + `initConnection`
- [x] error types (`RpcException`, flood wait, migrate errors)
- [x] DC migration with authorization export/import
- [x] flood wait policy
- [x] updates as `Flow`
- [x] auth key storage interface
- [x] file downloads: chunked `upload.getFile`, `FILE_MIGRATE_X` via `auth.exportAuthorization` /
      `auth.importAuthorization`, separate sessions for media DCs, progress as a `Flow`
- [x] profile photo helper (`inputPeerPhotoFileLocation`, small and big sizes)
- [x] tests: fake server end to end

## M8. integration tests against Telegram test DCs

- [x] separate `integrationTest` task, credentials from env or `local.properties`
- [x] auth key exchange against a test DC
- [x] at least one real RPC call
- [ ] test number login (blocked: telegram does not allow logins on the test servers)

## M9. android packaging and tree shaking

- [x] `ktproto-android` Android library (minSdk 31)
- [x] R8 probe app that uses one method
- [x] script that builds the probe and reports which schema classes survived

## M10. tooling

- [x] one command that runs everything (`scripts/check-all.sh`)
- [x] coverage report (Kover)
- [x] GitHub Actions workflow

## M11. proof-of-concept app, now Miogram (repository folder `ktproto-poc`, done)

- [x] Compose + Material 3 Expressive app depending on the library through an included build
- [x] theme from the provided files: `MioTheme` (dynamic color, expressive motion), `Shapes` and
      `MioShapes`, `Typography` with Google Sans Flex (variable font resource plus the downloadable
      font provider certificates in `font_certs.xml`)
- [x] connect, key exchange, help.getConfig, log in with a test phone number and code
- [x] dialogs list with user, group and channel profile photos (avatars downloaded through the
      library, cached on disk)
- [x] chat history of a dialog, sending a message (Saved Messages and any dialog)
- [x] file downloads: photos and documents from messages with progress, saved to app storage,
      including files that live on another DC
- [x] own profile screen (name, phone, profile photo), log out
- [x] live protocol log screen
- [x] UI test (Robolectric) and an instrumented test
- [x] `./gradlew assembleDebug` passes

## M12. final review (done)

- [x] security self review of every module
- [x] living documents up to date
- [x] git history check (identity, subject-only messages)

## M13. two-factor login

- [x] srp 6a password check (`PasswordSrp`) with a golden sample from an independent implementation
- [x] `checkPassword` after `SESSION_PASSWORD_NEEDED`, `passwordCheck` for other methods
- [x] password support in `FakeCluster`, server side checked like the real server
- [x] password screen and test/prod flavors in the app (Miogram)

## M14. update gap recovery

- [x] server side update boxes in `FakeCluster` (`FakeUpdates`): getState, getDifference with slices and too long, getChannelDifference, rpcs that move pts
- [x] `UpdatesManager`: pts, qts and seq checks, duplicates, 0.5 s gap buffer, `updates.getDifference`, `updates.getChannelDifference`
- [x] rpc results that move pts (`Updates`, `messages.affected*`) through a client result hook
- [x] catch up on start, on a new server session, on `updatesTooLong` and after 15 idle minutes
- [x] saved update state (`FileUpdateStateStorage`, `androidUpdateStateStorage`)
- [x] the app (Miogram) consumes `UpdatesManager` instead of raw updates

## M15. file uploads

- [x] `uploadFile` over `UploadSource`: `upload.saveFilePart` with md5 up to 10 mb, `upload.saveBigFilePart` above
- [x] parallel parts on a separate upload session, retries for 5xx, transport errors and short flood waits
- [x] upload parts in `FakeCluster` with the server's size and part rules

## M16. qr code login

- [x] `qrLogin` flow: export, renew, `updateLoginToken`, migrate and import, success recorded like `auth.signIn`
- [x] login tokens and a scanning phone in `FakeCluster`, with 2fa after the scan

## M18. secret chats

- [x] end-to-end schema generated into `ktproto-secret` (layer 144)
- [x] mtproto 2.0 end-to-end encryption, key fingerprint and visualization, dh, file keys, with tests
- [x] `SecretChats`: request, accept, discard, sending and receiving in sequence order, gaps and
      resends, ttl, read, typing, storage (memory, file, encrypted, android), updates wiring
- [x] encrypted files: upload and download with their own keys
- [x] re-keying after 100 messages or a week, concurrent requests
- [x] fake server support with a simulated peer (`FakeSecretPeer`), two-client tests

## M17. publishing

- [x] `maven-publish` in the convention plugins, sources jars, the release aar
- [x] a separate consumer build against maven local (`samples/maven-consumer`, `scripts/check-published.sh`)
- [x] licence gpl-3.0-only, complete poms, sources (without comments) and dokka javadoc jars, signing with an
      in-memory key, gradle module metadata, the bom `ktproto-bom` (journal 0229)
- [x] repositories: maven local, staging directory, forgejo, github packages; maven central ready behind
      `ktproto.public` (journal 0229)
- [x] release workflow for tags `v*` in plain shell steps (`.github/workflows/publish.yml`, journal 0229)
- [ ] maven central and jitpack: once the repository is public (namespace, secrets, `ktproto.public=true`)

## M20. documentation site

- [x] vitepress guides and the dokka api reference of every module, `./gradlew docs` into `build/docs-site`, samples
      compiled and tested in `docs-samples` (journal 0229)
- [ ] serve it at its own host (dns, nginx; `docs-site/guide/publishing.md`)

## M19. layer 233 (not started, waiting for the go-ahead)

telegram's apps use layer 233 ([TGScheme 451a9dc](https://github.com/TGScheme/Schema/commit/451a9dc76e027013e77a46822355f159550ac739));
ktproto stays on 229 for now, which is safe: the server answers in the layer a client announces.
compared with 229: 138 new entries, 17 changed, none removed. everything about the wallet and
ton (wallet cards, nfts, ton connect, mnemonic key parts, gram transfers, the ton address
entity, onramp) is out of scope and will not be adopted

- [ ] pin the 233 schema (`scripts/update-schema.py --url …`, `schema/source.txt`) and regenerate
- [ ] changed constructors the app reads: `channel` (forum_sidebar, in_news, pinned_msg_id),
      `user` (bot_forum_sidebar), `userFull` / `channelFull` (share_theme), `messageReplyHeader` /
      `inputReplyToMessage` (quote_rich), `username` (deletable, expired), `config` (fpnv_allowed)
- [ ] `botVerification` / `botVerifierSettings`: the description becomes `TextWithEntities`
      instead of a string, the one change that breaks callers
- [ ] changed functions: `channels.toggleForum` (sidebar), `payments.getStarGiftWithdrawalUrl`
      (tmp_password instead of the srp check), `bots.checkUsername`, `bots.setCustomVerification`,
      `messages.acceptUrlAuth` (its ton connect field stays unused), `auth.initFirebasePnvLogin`
- [ ] new, worth a look later: widgets (bot, inline and message widgets), share themes,
      no-paid-messages tokens, `messages.transcribeAudioFile`, star gift deposit / withdraw /
      display / delete, `bots.addUsername` / `removeUsername`, `auth.cancelWebTokenAuthorization`,
      `updateEditForumTopic`
