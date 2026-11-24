# changelog

all notable changes to this project are documented in this file

the format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html)

## [Unreleased]

### Added

- docs: the security review of 18 november 2026 in `docs/11-18-sec-review.md`: no high, 3 medium and 27 low findings, each with a box for its fix (journal 0160)
- client: `UpdatesManager` names every update it gets in the protocol log, one line each with its chat, message ids and pts and never a text (`updates: push updateEditChannelMessage ch… msg … pts …/1`), says what it did with it (left out as already applied, waiting behind a gap, a container whose seq was applied) and sums up each channel difference; testing: `FakeUpdates.editChannelMessage` and `deleteChannelMessages` (journal 0194)
- session, android: every reconnect wait is a protocol log line with its length and the attempt after it (`next connect in 4 s, attempt 4`), and `watchNetwork` logs which default network callback made it reconnect or retry (`a new default network: reconnecting now`, `the default network works again: connecting what waits`) (journal 0195)
- client: `FilePart.inFlight` and `Upload.Progress.inFlight` tell how many parts of the file were on their way, for a speed line; testing: `FakeCluster.slowDownloadOffsets` and `uploadSessions` (journal 0196)
- client: `UpdatesManager.channelsCatchingUp`, the channels whose `updates.getChannelDifference` fetches what they missed (a gap, an open channel's first poll after `openChannel` or a reconnect) until it gets through, never an open channel's later polls, so an app can say a chat or many channels are updating; testing: `FakeUpdates.channelDifferenceDelayMillis` makes the fake's channel differences slow (journal 0197)
- core, session, client: `Tracer` and `Tracing.tracer`, a hook an app sets to see the library's cpu work in its traces (on android `Trace.beginSection`): `ktproto:encrypt`, `ktproto:decrypt`, `ktproto:gunzip`, `ktproto:decodeResult`, `ktproto:updatesDecode`, `ktproto:updatesApply`, `ktproto:differenceApply`, `ktproto:channelDifferenceApply`; none by default, then a section costs one read (journal 0198)
- client: `ClientConfig.receiveUpdates` (default true): false makes a helper client for an account an app does not show, every call of its main sessions in `invokeWithoutUpdates` so telegram never sends it updates, no `UpdatesGap` or `updates.getState` on a new connection, and an `UpdatesManager` refuses to start on it (journal 0201)

### Changed

- client: `downloadFile` keeps its parts going past a slow one (a part's slot frees when its bytes arrive; the parts not yet emitted stay within 1.5 × `parallel` mb), sends each part to the download session with the fewest of the file's parts, asks for 1 mb parts from 2 mb/s on (512 kb from 1 mb/s as before), and a file of 4 mb or more judges its pace from its first part; `uploadFile` sends 16 parts at once (`MAX_PARALLEL_UPLOADS`, was 4) over four upload sessions, each part to the one with the fewest. at a half second per part a 50 mb file now comes down in 4.4 s instead of 8.1 s and goes up in 3.8 s instead of 14.1 s (journal 0196)
- client: file sessions dial the dc's `media_only` addresses only when it has some (no fall back to the main dc's addresses, as telegram android's download connections) and only in the ip version of the dc's main session; before the main session dials an address of the other ip version, the file sessions on the old one close. `ClientEvent.AuthorizationChanged` has the `reason` of a login that ended without a log out (`SESSION_REVOKED`, `AUTH_KEY_DUPLICATED`, ...); testing: `SessionBehaviour.rejectParallelMainSessions`, and `FakeCluster.revokeAuthorization` with `AUTH_KEY_DUPLICATED` answers `406` (journal 0199)
- client: a second client of a login in the process is refused (`MainSessionTakenException`) while the first has its main session on that dc open, instead of closing the first's; the two no longer take turns, which hid a client left open (journal 0201)

### Fixed

- android: `androidKeystoreKey` makes the key in the tee when strongbox fails with any `ProviderException`, such as "Keystore key generation failed" on phones that report a strongbox but refuse its keys, not only with `StrongBoxUnavailableException` (journal 0159)
- client: `406 AUTH_KEY_DUPLICATED` ends the login: on the home dc the user is forgotten and every key dropped, the home key too, and `AuthorizationChanged(null, "AUTH_KEY_DUPLICATED")` comes, `UpdatesManager` stops instead of asking `updates.getDifference` again and again on the dead key; on another dc that dc's key goes and the call is made once more on a new one. telegram sends it when a login's main session talks to its non-media dc over two connections at once; one main session per permanent key and dc now runs in the process: a client that opens one closes another client's first (journal 0199)
- client: `UpdatesManager` saves the update state only after the app wrote the updates before it: `addDurableConsumer` registers a writer (an app's database, `SecretChats` now) that gets every event in order, before `events`, and the state follows once it returned; one writer coroutine is the storage's only writer. before, the state was saved up to a second after the events went out, whether the app had stored them or not, so a process killed in between resumed past updates it never wrote and never fetched them again (journal 0200)
- client: `UpdatesManager` no longer starts a channel it has no pts of at the pts of an `updateChannelTooLong` (telegram's current one, from which a difference is empty and skips what the channel missed without a word): it emits `ChannelResync` for it, so the app reloads the dialog and hands its pts on with `rememberChannel` (journal 0202)

### Security

- tl: the parser and `scripts/update-schema.py` take only lines of a strict tl grammar (names `[A-Za-z_][A-Za-z0-9_]*`, no `/`, `*/`, backtick, `$`, quote or backslash), so schema text cannot end a kdoc comment or reach generated source as code (review M3, journal 0180)
- core: `TlReader.readRecovering` skips an element with an unknown constructor only when exactly one end of it decodes, so bytes a chat peer chose inside it cannot become a message, and re-decodes about 64 mib at most; one reader decodes at most 1048576 vector elements (`MAX_TL_VECTOR_ELEMENTS`), so a small `gzip_packed` of boxed ints costs no 200 mib (review L9, L10, journal 0162)
- client: `EncryptedSessionStorage` moves a file that can never decrypt (bad tag, unknown format) aside to `<file>.unreadable` instead of letting the new session overwrite it, and throws any other key failure from `load`, so a passing key store error fails `connect` instead of replacing the session; `AtomicFile` deletes temporary files of killed processes (a minute old on read, all on delete or logout) and locks per file across instances; new `SessionStorage.update(transform)` makes `SessionStorage.applyDcUpdate` one locked load and save, so it cannot write an older session over a client's newer save (review L1, L19, L20, journal 0181)
- client: secret chats resend at most 500 messages a minute across all chats (`MAX_RESEND_ALL_CHATS`), abort a chat once 64 protocol replies wait to go out (`MAX_UNSENT_REPLIES`) and store a chat once per run of sends instead of after every message; the stored chat format is 2, format 1 still reads (review M2, journal 0170)
- tl: generated `toString` also hides `encryption_key` and `encryption_iv` of cdn files, login `codes`, `start_param`, `receipt`, `slug` and `*_slug`, and string `hash` fields (invite and confirmation hashes) (review L22, journal 0182)
- client: `SecretChats.discard` and `delete` wipe the chat's keys and messages before `messages.discardEncryption`, so a server error or no network leaves nothing behind; a discard the server did not hear of is stored and told on the next `start` or `flush`, a delete forgets the chat anyway and throws; the stored chat format is 3 (review L2, journal 0171)
- client: secret chat messages that come before the `updateEncryption` making their chat ready, as a difference orders them, are stored with the waiting chat and handled once it is ready instead of dropped and acknowledged; the stored chat format is 4 (review L3, journal 0172)
- client: `ChannelUpdateState.toString` hides the access hash, `PushNotification.toString` prints `loc_args` as a count and hides `message`, `custom` and `raw`, and `TelegramLink.Username`, `MainWebApp`, `WebApp` and `AttachMenu` hide the bot start parameters (review L23, journal 0183)
- build: `samples/maven-consumer` and the install section of README take `mavenLocal()` only for the group `cn.ellerotta.ktproto` (`exclusiveContent`), so maven central cannot serve that group and maven local nothing else (review L24, journal 0184)
- client: an app whose secret chat `onEvent` keeps failing no longer aborts the chat at the 33rd held message: past the limit a new message gives the app another try and is otherwise dropped, to be asked for again once the app took the held ones (review L4, journal 0173)
- build: `scripts/update_deps.py` writes a new wrapper checksum only when the download is 64 hex digits and nothing else; `rewrite_wrapper` refuses anything else, so a bad origin cannot add lines to `gradle-wrapper.properties` (review L27, journal 0186)
- client: a failure while `SecretChats` handles a batch of updates or a log out is logged and the next batch handled, instead of stopping secret chats for the life of the process; a received message is stored as the bytes that came instead of encoded again, which could throw (review L5, journal 0174)
- build: ci sets the telegram api id and hash only on the integration test step, and runs that job only for pushes to `main`; the integration tests get them through the test jvm's environment instead of system properties on its command line (review L25, L26, journal 0185)
- client: a secret chat request withdrawn before it was accepted is forgotten, at most 100 discarded chats are kept, and a new request pushes out the oldest waiting one (of its user past 3, of all past 16) instead of being dropped, so 16 undecided requests no longer block every later one (review L6, journal 0175)
- client: each step of a secret chat re-keying is stored in one write (the new stage with the message that announces it, the queued commit with the switch to the new key), so a crash between two writes can no longer desync the chat (review L7, journal 0176)
- crypto: `SecretChatCrypto.encrypt` and `decrypt` zero the copy of the chat key their `AuthKey` makes, so a message no longer leaves one on the heap (review L8, journal 0177)
- client: `pingProxy` refuses an answer over 4096 bytes before decoding it, like the key exchange (`MAX_PLAIN_ANSWER_BYTES`), so a pinged proxy or the plaintext leg to a socks5 proxy cannot cost 100 mb with one `resPQ` (review M1, journal 0161)
- transport: a socks5 `CONNECT` sends an address with a `:` only as an ipv6 literal and refuses anything else instead of resolving it with the local resolver outside the proxy, and the client drops dc options that are no ip literal; `TcpConnection.factory` looks a name up within the connect timeout and outside the caller's scope, so a cancelled or timed out connect no longer waits for the os resolver, and never looks up an ip literal (review L11, L12, journal 0163)
- client: `qrLogin` moves the home dc to the dc of a `loginTokenMigrateTo` only once that dc answered, so a flood wait the client answers itself no longer stores a dc that was never reached (review L13, journal 0164)
- client: a dc's connections try the built-in addresses after those of the server's config, so a list of addresses that lead nowhere no longer strands the session until its storage is cleared (review L14, journal 0165)
- client: `UpdatesManager` replaces a local pts, qts or seq that the periodic `updates.getState` check finds ahead of the server's twice in a row and catches up from there, so such a state no longer drops every later update as a duplicate; android: `androidUpdateStateStorage` ignores a plaintext update state file unless asked to migrate it (`migratePlaintext`, off by default) (review L15, journal 0166)
- client: `UpdatesManager` keeps at most 1000 waiting pushes (more are dropped and fetched with a difference) and 10000 channels, `PeerCache` at most 50000 users and 50000 channels, the one used longest ago going first, so a server cannot grow them, saved whole, without bound (review L16, journal 0167)
- client: the config expires its own lifetime (`expires - date`) after it arrived by the device's clock, so a clock that differs from the server's no longer fetches `help.getConfig` and rewrites the session every second; flood waits add up as a `Long`, so a huge `FLOOD_WAIT_X` after a short one fails the call instead of wrapping below the threshold and sleeping (review L17, L18, journal 0168)
- client: a logout forgets the stored and the kept config with the user's `autologin_token`; the next connect fetches a new one (review L21, journal 0169)
- client: `EncryptedUpdateStateStorage`, `EncryptedPeerStorage` and `EncryptedSecretChatStorage` throw a key failure that may pass (a busy key store) from `load` and keep the file, like `EncryptedSessionStorage`; `UpdatesManager` reads the state again with backoff instead of stopping, `PeerCache.start` and `SecretChats.start` throw with nothing started, so a busy key store no longer replaces the peers by an empty cache or drops a secret chat and its messages (journal 0189)
- tl: generated `toString` also hides `invite_hash`, `chat_invite_hash`, `invite_link`, `payload`, `bot_payload`, `digital_credential_payload`, `match_code`, `match_codes`, `beginning` (the start of a login word) and every name ending in `slug`; `TelegramLink.Invoice` hides its slug and `TelegramLink.Passport` the values of its parameters (journal 0190)
- client: a config lives a day at most (`expires - date` clamped to 1 s to 24 h), so a server's `expires` far ahead can no longer keep its dc list and limits, stored ones too, for good (journal 0191)
- core: each vector counts as one element toward `MAX_TL_VECTOR_ELEMENTS` besides its elements, so a value of half a million empty vectors (a list object each) is refused as well (journal 0192)
- codegen: `KotlinGenerator` refuses a schema line with `/`, a backtick, `$`, a quote or a backslash before writing it into a kdoc, a second check after the parser's (journal 0193)

## [0.4.7] - 2026-11-13

### Added

- testing: `FakeRpcHandler.handler(constructorId)` returns the handler a method has, so an app's fake can wrap the cluster's answer (miogram's login answers wrap `auth.sendCode` and `auth.signIn`) instead of replacing it (journal 0158)

## [0.4.6] - 2026-11-13

### Added

- client: `downloadFile(priority = DownloadPriority.High)` takes its dc's download slot before every normal file, the newest high one first, and a normal download past the limit asks for no new part until it has a slot again, as telegram android's `FileLoaderPriorityQueue` loads thumbnails and stickers with `PRIORITY_HIGH`; a changed queue limit counts from the next download that starts or ends (journal 0157)

## [0.4.5] - 2026-11-12

### Fixed

- updates: open channels are fetched right after a reconnect or new session instead of at telegram's poll timeout, so posts and edits pushed into the old connection show at once (journal 0156)

## [0.4.4] - 2026-11-11

### Changed

- android: `androidClientConfig` sends `system_version` as `Android <release>` without the sdk level, so the devices list of every telegram app no longer shows "(sdk NN)" (journal 0155)

## [0.4.3] - 2026-11-11

### Fixed

- session: a dial, key exchange or connection that fails with ECONNABORTED ("Software caused connection abort", the network switched under the socket) is tried again after reconnectDelayMillis instead of the backoff, once in a row (journal 0154)

## [0.4.2] - 2026-11-11

### Fixed

- client: a connect with a stored config returns once the home connection is up again, not after the catch-up's answer (0.4.1 held reconnects for a long updates.getDifference); a peer cache that has no owner yet answers for the logged in user, so the own chat works before the first result (journal 0153)

## [0.4.1] - 2026-11-11

### Fixed

- client: a connect with a stored config, while logged in, returns once the home dc answered the catch-up call on the new connection (at most answerTimeoutMillis), so the peer cache knows the account and updates go to the new connection; 0.4.0 returned when tcp was up and the app's first send to its own chat failed with an unknown peer (journal 0153)
- testing: FakeUpdates builds updates.getDifference from one snapshot of the qts box, so an encrypted message relayed during a difference is no longer counted in its qts without being sent (journal 0153)

## [0.4.0] - 2026-11-10

### Changed

- client: downloads spread their parts over four download sessions of the dc, keep 8 parts in flight by default and ask for 512 kb parts once they arrive at 1 mb/s or more (128 kb below 256 kb/s); cdn parts use four sessions per cdn dc, and `upload.getCdnFileHashes`/`upload.reuploadCdnFile` go to the master dc's main session; a 70 mb file on a pixel 3a went from 2.8 to 12 mb/s (journal 0152)
- connection: bound temporary keys and the last config are kept in the session (StoredSession version 5; older builds cannot read it, a downgrade logs out), only by a storage that opts in with SessionStorage.keepsTemporaryKeys (EncryptedSessionStorage), only with pfs and within each key's lifetime, so a restart and new file sessions send their first call without a key exchange, binding or help.getConfig (3a cold start: first answer 1977 → 257 ms median); an address that sent nothing goes last on the next dial; retryNow ends reconnect waits when the network comes back (validated again or other transports, also behind a vpn), never faster than reconnectDelayMillis (journal 0153)

### Security

- client: a cdn `request_token` over 512 bytes is refused and the parts of a file share one cdn reupload at a time; each cdn session has its own msg_id generator; a file part longer than asked for, or short before the known size, fails the download (journal 0152)

## [0.3.0] - 2026-11-10

### Changed

- secret chats: `SecretChats(client, storage, onEvent)` replaces the `events` flow; a message is acknowledged once `onEvent` returned (journal 0150)

### Security

- `docs/10-11-sec-audit.md`: the findings of the security review of 10 november 2026, each with its place, attack and fix and a box to tick: 4 medium (socket reads no timeout reaches, a vector count that allocates four times a frame before authentication, and two ways for the other side of a secret chat to stall or fill the client) and 15 low; every finding is fixed in journals 0147 to 0151 and its box ticked (journal 0146)
- transport: socket reads and writes end when their caller is cancelled (the socket is closed), a write that sends nothing for 30 s closes the connection, and `MtProtoTransport.connect` gives the socks5 / fake tls handshake one 10 s deadline (`handshakeTimeoutMillis`); a silent proxy or peer no longer holds a thread, a socket or the session for good; `pingProxy` ends within its timeout with `TransportClosedException` instead of a cancellation (review M1, journal 0147)
- transport: fake tls frames grow their buffer as records arrive instead of allocating the announced length, up to 16 mib, at once (review L3, journal 0147)
- client: cdn calls have a 30 s deadline, connect and key exchange included; a cdn that never answers `upload.getCdnFile` fails like any cdn failure and the download continues on the master dc (review L11, journal 0147)
- core: a vector's count may be at most a quarter of the bytes left and presizes at most 4096 list slots; a 16 mib `resPQ` announcing 16.7 million fingerprints no longer ends in `OutOfMemoryError` before authentication (review M2, journal 0148)
- session: key exchange answers over 4096 bytes and `encrypted_answer`s under 80 bytes are refused before decoding, the unknown key error names the number of fingerprints instead of the list, and every malformed answer ends the exchange with `AuthKeyExchangeException` (review L2, journal 0148)
- crypto: `dh_prime` and `(dh_prime-1)/2` (key exchange, srp, secret chats) are checked with 64 rounds of miller-rabin with `SecureRandom` bases instead of `BigInteger.isProbablePrime`; `DhChecks.checkDhParams` lost its `certainty` parameter (journal 0148)
- session: a replayed or old packet no longer counts as a sign of life (dead connection check, a call's 7 s answer timeout, the -404 count, the ready report) and is not acknowledged again; 16 repeats close the connection (review L4, journal 0149)
- session: the reconnect backoff resets only after a new message decrypted on the connection, not on any frame, so junk plus -404 backs off to 30 s (review L5, journal 0149)
- session: the socket reader waits while 8 mib of frames are queued for the session actor instead of queueing without bound (review L6, journal 0149)
- session: a bad_msg_notification 16 or 17 acts only when its bad_msg_id names a message still waiting for its answer (review L8, journal 0149)
- session: the default request log follows only the wrapper functions by class name, so InvokeWebViewCustomMethod's json is not printed (review L14, journal 0149)
- storage: EncryptedSessionStorage and androidSessionStorage no longer take a plaintext session file unless migratePlaintext is set (off by default); a planted file loads as no session (review L1, journal 0151)
- client: a PHONE_, NETWORK_ or USER_MIGRATE and qr login's loginTokenMigrateTo move and store the home dc only after the new dc answered, so a dc without an address no longer breaks the session for good; the new dc's open session is followed for pushes at the switch (review L7, journal 0151)
- storage: session, update state, peer and secret chat files are created owner-only (rw-------, folders rwx------), synced and replaced with one atomic move through a temporary file of their own per write; the delete-before-rename fallback is gone; saves of the client land in the order of their snapshots (review L15, journal 0151)
- android: androidUpdateStateStorage is encrypted (EncryptedUpdateStateStorage, keystore key ktproto-updates-<name>), the plaintext file of earlier versions is migrated on the first load (review L15, journal 0151)
- logs: generated toString also hides tmp_password, data, email_pattern, play_integrity_nonce and the secret chat fields caption, file_name, first_name, last_name, title, address, lat, long, venue_id, thumb, performer, waveform; ClientConfig, TransportProxy and TelegramLink hide the api hash, proxy secrets and passwords, login codes, tokens and invite hashes (review L14, journal 0151)
- build: workflow actions pinned by commit sha with permissions: contents: read, the wrapper checks distributionSha256Sum, gradle/verification-metadata.xml verifies dependencies by sha-256 (review L16, journal 0151)
- secret chats: a gap of more than 1000 messages, or a 33rd message (512 kib) held after a gap, aborts the chat instead of growing the stored record (review M3, journal 0150)
- secret chats: a lock and a background sender per chat; resend requests answered at most 5 times and for 500 messages a minute per chat, never twice for a range within it; at most 500 unconfirmed sent messages kept (review M4, journal 0150)
- secret chats: an answer to `requestEncryption` naming a known chat throws `SecurityCheckException` and leaves that chat's keys as they were (review L9, journal 0150)
- secret chats: a received message stays in its stored chat until the app's `onEvent` returned, so a crash or a failing app gets it again instead of losing it (review L12, journal 0150)
- secret chats: at most 16 requests wait to be accepted, a `g_a` over 256 bytes is dropped on arrival, no unbounded event queue (review L13, journal 0150)
- build: AGENTS.md recipe for dependency bumps regenerates the verification metadata and the wrapper checksum (journal 0151)

## [0.2.1] - 2026-11-09

### Added

- proxies (journal 0143): `TransportOptions.proxy` with `TransportProxy.MtProxy(host, port, secret)` (`MtProxySecret.parse`: plain, `dd` padded intermediate, `ee` fake tls with telegram android's client hello) and `TransportProxy.Socks5(host, port, username, password)`; `TelegramClient.useProxy(proxy)` replaces open connections (cdn too) and `pingProxy(proxy)` times an unencrypted `req_pq_multi` through a proxy; ktproto-testing `FakeSocks5Proxy`
- `SecretChats.sendText`, `sendMedia` and `sendFile` take an optional `randomId`, so an app that keeps its messages knows a message's id also when sending throws (journal 0142)
- `SecretChatsEdgeTest`: older layers' constructors, media and entities for older peers, a bad dh prime, unreadable stored chats, typing actions, messages after the end of a chat; kover leaves out the generated `cn.ellerotta.ktproto.secret` schema like the api schema (journal 0140)
- `FakeSecretChats.peer(userId)`: `FakeSecretPeer`, a simulated secret chat client on the fake server for tests of an app with one client: it requests, accepts and declines chats, sends text, files and service actions, shows what the client sent decrypted, answers resends and re-keys (journal 0139)
- secret chats re-key after more than 100 messages or a week, and on `SecretChats.rekey(chatId)`: request, accept, commit, abort and noop of https://core.telegram.org/api/end-to-end/pfs, concurrent requests resolved by the larger exchange_id, the old key kept until nothing can need it (journal 0138)
- files in secret chats: `uploadSecretFile` and `SecretChats.sendFile` (one-time key and iv, aes-256-ige part by part, `inputEncryptedFileUploaded` / `inputEncryptedFileBigUploaded`), `downloadSecretFile` (fingerprint and size checked, decrypted in order), `SecretFileKey` and `secretFileKey()` of received media; the fake server stores, forwards and serves encrypted files (journal 0137)
- secret chats: `SecretChats(client, storage)` requests, accepts, declines and discards chats, sends text, media and service actions (ttl, read, delete, clear history, screenshot) in sequence order, keeps them for resends, holds messages after a gap and asks for the missing ones, drops repeated and failing messages, aborts on bad sequence numbers, and reports `SecretChatEvent`s; `start(updatesManager)` follows pushed and difference updates and acknowledges with `messages.receivedQueue`; `SecretChatStorage` with `InMemorySecretChatStorage`, `FileSecretChatStorage`, `EncryptedSecretChatStorage` and `androidSecretChatStorage(context, name)`; `FakeCluster.secretChats` (`FakeSecretChats`) is the server side with per-account qts boxes, `FakeTelegramServer.pushTo(keys, update)` pushes to some keys only, and `FakeUpdates` answers `updates.getState` and `updates.getDifference` with each key's qts and encrypted messages (journal 0136)
- `SecretChatCrypto` (mtproto 2.0 end-to-end encryption and decryption of secret chat messages, key fingerprint, key visualization), `SecretChatDh` (dh parameters and public values checked like the auth key exchange, the server random mixed into the exponent) and `SecretFileCrypto` (file key fingerprint, part-wise aes-ige) in `ktproto-crypto` (journal 0135)
- `ktproto-secret`: the end-to-end schema of secret chats (`schema/secret.tl`, layer 144, from https://core.telegram.org/schema/end-to-end) generated into `cn.ellerotta.ktproto.secret`, older layers' constructors kept with their layer appended (`decryptedMessage45`); `scripts/update-schema.py` downloads and flattens it; `toString` hides the `key`, `iv` and `random_bytes` bytes of secret media (journal 0134)
- `PasswordSrp.newPassword(password, salt1, salt2, g, p, random)`: the `salt1` and verifier of a new 2fa password, `salt1` extended by 32 random bytes as https://core.telegram.org/api/srp#setting-a-new-2fa-password asks and p, g checked first (`SrpNewPassword`); `verifier`'s kdoc says its hash needs such a `salt1` (journal 0130)
- `FakeTelegramServer.pushRaw(body, messageId, contentRelated)` sends serialized bytes as they are, with a chosen msg_id when given, for tests of messages a client must refuse
- `FakeCall.messageId`: the msg_id of the request a fake rpc handler answers
- an unknown constructor (a newer layer than the schema) in one element of a `Vector<Message>` or `Vector<Update>` no longer fails the whole result: `TlReader.readRecovering` searches the end of that element, checked by decoding the rest exactly to the end, and puts `TypeMessage.Undecodable` / `TypeUpdate.Undecodable` (bytes, unknown constructor, a message's `id` and `out`) in its place; rpc results in the session and `updates()` decode this way and log the skipped range and constructor; without a fitting end the result fails as before (ADR 0007, journal 0115). the generator takes `recoverableTypes` (`TlRecoverableDecoder`, `readVector(decoder, followedByVector)`)
- `PeerCache.photoPeer(peer)`: the input peer for `inputPeerPhotoFileLocation`, a user known only as min by its min access hash (the one place telegram takes it, https://core.telegram.org/constructor/user); `FakeUpdates.groupMessage(mentions = ...)` mentions users by name
- `PeerCache` addresses a min peer through any message that names it, like tdlib's `get_message_user_ids`: also the bot it came via, the replied chat and a reply's origin, users mentioned by name (`messageEntityMentionName`), a shared contact and the users a service message adds or removes, not only the sender and the forward's origin (https://core.telegram.org/api/min)
- `UpdatesManager.catchingUp`: true while the account-wide catch up runs (`updates.getDifference` and its slices, the `updates.getState` of a lost state, a retry of either), never for channel differences, polls or the periodic state check, so an app can show "updating" only for that; `FakeUpdates.differenceDelayMillis` makes the fake's `updates.getDifference` slow
- `FakeTelegramServer.webfileDcId` sets the `webfile_dc_id` of the fake `help.getConfig` (4 by default), so tests can send `upload.getWebFile` to a dc of the cluster (https://core.telegram.org/api/files#downloading-webfiles)
- `applyDcUpdate(dcId, "host:port")` on `TelegramClient` and on a `SessionStorage` (and `StoredSession.withDcAddress`) adds the address of a `DC_UPDATE` push before the known ones of that dc, so the next connection tries it, also in a process without a client; `forgetLogin()` ends the login locally for a `SESSION_REVOKE` push (keys and push secret dropped, `ClientEvent.AuthorizationChanged(null)` emitted, nothing sent to telegram) (https://core.telegram.org/api/push-updates)
- `FakePush.registerErrors` queues errors the next `account.registerDevice` calls answer with, for tests of a registration that is refused and tried again
- `FakeTelegramServer.connectionsAccepted()` and `FakeCluster.connectionsAccepted()` count the client connections accepted so far, closed ones included, for tests that say nothing connected
- `ClientEvent.PremiumSpeedLimited(upload, seconds)`: the first `FLOOD_PREMIUM_WAIT_X` of a download or upload is announced once, for a premium upsell; download and upload sessions no longer wait out short premium waits inside `invokeOn`, the part loops do; `FakeCluster.downloadPartErrors` queues errors per download offset
- `downloadFile` downloads at most a few files at once from one dc, the rest wait for a slot: 5 files up to 20 mb and 2 bigger ones by default (`DEFAULT_SMALL_DOWNLOADS`, `DEFAULT_LARGE_DOWNLOADS`, `LARGE_DOWNLOAD_SIZE`), `setDownloadQueueLimits` takes the app config's `small_queue_max_active_operations_count` and `large_queue_max_active_operations_count`
- `help.getConfig` is fetched again each time its `expires` passes while the client is connected, not only before a new session, so the dc addresses stay current on a client whose sessions stay open
- cdn sessions close after `ClientConfig.fileSessionIdleMillis` without a call, like download sessions; their keys stay in memory, so the next redirect to that cdn reconnects without a new key exchange
- `TelegramClient.disconnect()` closes every connection but keeps the client, its stored session and the updates manager; calls made meanwhile, and the ones it interrupted, wait for the next `connect()`, whose new home session makes a started `UpdatesManager` catch up with `updates.getDifference`; a `connect()` that `disconnect()` interrupts fails with `SessionClosedException` instead of waiting; for apps that go offline in the background
- `registerPushDevice(noMuted = true)` sets `no_muted` of `account.registerDevice`, so telegram sends no silent background pushes for muted chats (https://core.telegram.org/method/account.registerDevice); `FakePush.Device.noMuted` records the flag
- `parseTelegramLink` reads `tg:` uris and `t.me`, `telegram.me`, `telegram.dog` and `<username>.t.me` links into a sealed `TelegramLink`: usernames with draft text, profile and bot parameters, phone numbers, public, private and topic message links, invites, sticker and emoji sets, share, proxy and socks, login codes, boosts, folders, stories, invoices, mini apps, settings and every other `tg:` and `t.me` type on https://core.telegram.org/api/links; unknown and malformed links are null
- `SessionEvent.Connected`: a session reports each connection after its first once the server answered on it (with pfs once its temporary key is bound), and a new session it started on a connection; a reconnect pings at once so the report does not wait for a call
- `FakeUpdates.editMessage`: an edited message as a common pts event (`updateEditMessage`), pushed in an `updates` container with the given users and listed among the other updates of `updates.getDifference`
- `FakeTelegramServer.updatesConnections()` counts the open connections updates go to
- `scripts/update-schema.py --url URL` takes the api schema from a pinned raw `.tl` file for a layer core.telegram.org does not publish yet, `--source-file schema/source.txt` from the url in that file, `--official-layer` prints the layer on core.telegram.org; the header of `schema/api.tl` records the source url and the layer
- `FakeUpdates` answers `channels.joinChannel` and `messages.importChatInvite` (hashes in `invites`) with `messages.chatInviteJoinResultOk`, or `messages.chatInviteJoinResultWebView` for channels in `joinGuards`
- `FakeUpdates.sent(message)` records an own message that another fake's send answers (`messages.sendMedia` and the like) as the next common pts event, listed by `updates.getDifference`, and returns its pts for the answer

### Fixed

- `MtProtoSession` no longer sends a message again on its resend timer while the connection is alive (journal 0145): a `upload.getFile` whose 128–512 kb answer streamed in for longer than `resendAfterMillis` (20 s) without an ack went out again every 20 s with the same msg_id, and telegram sent the part again (a device log showed 22 re-sent parts for 11 results on a slow link). like telegram android's tgnet, a message is now sent again only on a new connection, or by the timer when its connection read nothing since it went out; a ping is never sent again (unanswered ones were re-sent every 20 s for good)
- downloads no longer give up on `-503 Timeout` (journal 0144): `downloadFile` and `downloadSecretFile` asked for a part at most 3 more times after a server or transport error and then failed the whole download, dropping the other parts in flight, so a big file on a slow file dc never finished; a part is now asked for again for as long as the flow is collected (`retries` defaults to `Int.MAX_VALUE`), the wait growing by 0.5 s per failure up to 10 s, and every `FLOOD_WAIT_X` of a part is waited out, also above `floodWaitThresholdSeconds`, as telegram android's tgnet does for file requests. `MtProtoSession` keeps the msg_ids a call went out under before it was sent again with a new one (a reconnect with an old id, `bad_server_salt`, `bad_msg_notification`, a new session or key) until the call is answered: a late `rpc_result` for an earlier id now completes the call instead of being dropped as "rpc_result for unknown request"
- `UpdatesManager` delivered nothing for a text sent with `messages.sendMessage`: telegram answers it with `updateShortSentMessage` (id, pts, date, what the server added) and sends that session nothing else, the manager only moved its pts, so the message never reached the events and a later difference did not bring it either; it is now delivered as the `updateNewMessage` of the message built from the request (chat, text, entities, reply, silent) (https://core.telegram.org/api/updates, https://core.telegram.org/constructor/updateShortSentMessage)
- an `UpdatesManager` started before the client's first call (the stored session not loaded yet) took the account for logged out: it cleared the saved update state, dropped every push and never fetched the difference, so apps only saw new messages after a manual reload
- after a reconnect of the home dc in the same session (network change, `reconnectNow`, a dead connection, the server closing it) no update arrived until the app made a call, because telegram sends updates only to the connection that last carried an api call (https://core.telegram.org/api/updates#subscribing-to-updates); without an `UpdatesManager` the same held after a new session (the move to a temporary key made ahead, a new key, -404). the client now emits `ClientEvent.UpdatesGap` for every such reconnect while logged in: `UpdatesManager` answers with `updates.getDifference`, which also fetches what was missed; without an `UpdatesManager` the client calls `updates.getState` itself. a `new_session_created` that the call after the reconnect covers no longer emits a second gap
- closing a session could throw `ClosedSendChannelException` out of its scope as an uncaught exception: when the connection loop reported a dropped connection (or a packet, a new connection, a -404) after the event channel closed but before the scope was cancelled, `send` threw. the loop now hands its events over with `trySend` and stops once the session is closed. a connection that finished opening after `close` was never closed, a temporary key exchange in progress kept its connection open until the server answered, and a failed connect or exchange after `close` set the state back from `Closed` to `Disconnected`; shutdown now also closes the connection the loop is opening or making a key on, and `Closed` stays

### Changed

- `DOWNLOAD_PART_SIZE` is 128 kb instead of 512 kb (journal 0145), telegram android's part of a big file and the range of a cdn file hash: on a slow link a part, and so a download's progress, lands every few seconds instead of every 10 to 40 s
- reconnects are faster (journal 0141): a connection that worked for a second and drops is opened again at once, not after 1 s; `reconnectNow` also gives up a connect under way (cancelling a tcp connect closes its socket); a tcp connect gives up after 5 s instead of 10; the addresses of a dc are raced like happy eyeballs (the next one 250 ms after the one before or at its failure, rfc 8305), so a hanging ipv4 address no longer holds up ipv6 for the whole timeout; a call takes a ping along (unless one is out, first in its container) and the connection is replaced when nothing arrives within `SessionConfig.answerTimeoutMillis` (7 s) instead of the 30 s of an idle one (`Connection.bytesRead` keeps a long frame from counting as dead); `TelegramClient.checkConnection()` sends such a ping without a call (an app coming back to the foreground); a `connect()` after `disconnect()` keeps the bound temporary key of the closed session (no key exchange, no binding, `MtProtoSession.boundKey`, `resumeKey`), skips `help.getConfig` while the last one has not expired and starts the `updates.getDifference` with the first message instead of after `new_session_created`. measured over a 100 ms round trip (`ReconnectTimingTest`): a resume caught up in 111 ms instead of 683, a dropped connection in 224 ms instead of 1250, a call on a dead connection answered after 7119 ms instead of 31142
- `MtProtoSession` no longer wakes every 250 ms: it sleeps until its next deadline (the ack delay, a resend, the next ping, the dead connection check, future salts, the rebinding or renewal of a temporary key) and, without a connection, until an event comes, which saves the battery of an idle app; acks, resends, pings and renewals keep their times, now exact instead of up to 250 ms late. `Clock.delayUntil(millis)` is what the session waits on: the system clock delays (again if the wall clock was set back), a test clock overrides it so moving it wakes the session (journal 0133)
- flood waits hold back every caller of the method: after `FLOOD_WAIT_X` or `FLOOD_PREMIUM_WAIT_X` the client sends no call of that method (constructor) until the wait is over, the calls wait for it instead (other methods go on), so a second caller is no longer sent into the wait and answered with its rest; `ClientConfig.floodWaitThresholdSeconds` (default 60 s instead of 10, tdlib's limit) is now the total a call waits, without the old 3 retries, above it the call fails with `FloodWaitException` holding the rest of the wait, without being sent while the method is closed; `SLOWMODE_WAIT_X` goes to the caller at once instead of being waited out when short (journal 0113)
- `EncryptedSessionStorage` and `EncryptedPeerStorage` write format 2: the contents under a random aes-256 file key that the given key (the android keystore key) wraps, so the keystore does one small operation per process instead of encrypting the whole file; a file of format 1 opens and is written again in format 2 (journal 0111)

- the coverage check also needs 72 % branch coverage over all modules, next to the 80 % line bound
- docs call the app Miogram; its repository folder stays `ktproto-poc`
- `FakeTelegramServer.push` (and `FakeUpdates`) pushes like telegram: per auth key only to the connection that last carried an api call other than file transfers and `invokeWithoutUpdates`, not to every connection; pings and the binding of a temporary key do not count
- sessions ping every 20 s with a 35 s `disconnect_delay` (was 60 s and 75 s, `SessionConfig.pingIntervalMillis`, `pingDisconnectDelaySeconds`) and drop a connection after the ping interval plus 10 s without data (30 s, was 75 s), so a connection a vpn or network change cut silently is replaced before the server gives up on it and before updates are lost to it
- `UpdatesManager` asks `updates.getState` every 5 min plus a random 0 to 60 s while logged in and connected and fetches `updates.getDifference` only when the server's pts, qts or seq is ahead; the answer never moves the local state. the constructor parameter `stateCheckMillis` (default 300 s) replaces `idleTimeoutMillis`: the `getDifference` after 15 min without updates is gone, the check covers it and also finds an update lost while other boxes kept getting updates
- `schema/api.tl` is layer 229 from a pinned commit of the TGScheme schema repository (`schema/source.txt`), since core.telegram.org still publishes 225
- the weekly schema check compares against the pinned source while `schema/source.txt` is set, fails when core.telegram.org publishes a newer layer than ours and warns when it publishes the pinned one
- `ktproto-api` is layer 229 (1663 constructors, 821 functions): rich messages, ephemeral messages, communities, keyboard buttons as `keyboardButton` with a `ButtonType` and inline rows of `keyboardInlineButton` with an `InlineButtonType` (`TypeKeyboardButton` and the `keyboardButton*` subclasses are gone), `messages.importChatInvite` and `channels.joinChannel` returning `messages.ChatInviteJoinResult`; the session sends `invokeWithLayer(229, ...)`
- `UpdatesManager` and `PeerCache` read the updates inside `messages.chatInviteJoinResultOk`, so a join moves pts and its chats get their access hashes; `UpdatesManager` sequences the qts updates `updateBotStarsSubscription` and `updateBotSubscriptionExpire`
- `PeerCache` keeps the access hashes of `community` and `communityForbidden` with the channels, since communities are addressed by `InputChannel`

### Security

- generated `toString`, and so the protocol log's `<- result` lines, prints `<hidden>` for secret fields: nonces, dh values, salts, the key and session ids of `bind_auth_key_inner` and the encrypted binding, login codes and `phone_code_hash`, the api hash, passwords and srp `A` / `M1`, every `*token`, `*tokens` and `*secret` field (login, bot, fcm and logout tokens, push secrets), file bytes, exported authorizations and file references; `phone` and `phone_number` are masked to their first digits and the last two (`+7999 *** ** 67`); new runtime helpers `tlHidden` and `tlMaskPhone` (journal 0116)
- the handshake's `dh_gen_ok` and the temporary key lines (made, bound, the next one ready) no longer log key ids, and `AuthKey.toString` is `AuthKey(<hidden>)`
- a server message nesting `msg_container` in `msg_container` (or `gzip_packed` in `gzip_packed`) is discarded instead of unpacked recursively: a few hundred kb of nested containers overflowed the session actor's stack and ended the session with every pending call; any other error a message makes the decoders throw now discards it and reconnects instead of ending the actor (journal 0117)
- the decoders of recursive tl types (17 in layer 229: `RichText`, `PageBlock`, `JSONValue`, `InputPeer`, `MessageMedia`, `WebPage` and the ones they reach) count their nesting through `TlReader.nested`; more than `MAX_TL_NESTING` (128) levels fail with `TlDecodeException` instead of overflowing the stack of whoever decodes the result (journal 0118)
- the protocol log shows rpc results by their constructor only (`<- result ChatInviteExported`, `<- result vector of 20`, a bool as itself) unless `SessionConfig.logRequestBodies` is on; the first 300 characters of every result reached any logger, with invite links, ips of other sessions, the 2fa hint and message texts (journal 0119)
- generated `toString` also hides `hint`, `email_unconfirmed_pattern`, `login_email_pattern`, `link`, `url`, `access_hash`, `ip` and `message` (the 2fa hint, invite links, addresses of other sessions, message texts), for logs with `logRequestBodies` on (journal 0120)
- a bare `pong` or `future_salts` no longer completes whatever request its msg_id names: a pong only completes a ping, future salts only `get_future_salts` (and only then are they stored); one naming an api call used to return the wrong object to the caller, a `ClassCastException` at the call site (journal 0121)
- the key exchange refuses a prime `pq` at once and gives pollard's rho at most 2^22 steps (`PqFactorization.MAX_STEPS`, telegram's `pq` needs about 2^16): a server-chosen prime kept a thread busy without any bound, the step timeout only covers waiting for the server (journal 0122)
- `RsaPublicKey.fromPem` (the cdn keys of `help.getCdnConfig`) throws `IllegalArgumentException` for a pem cut anywhere instead of reading past its end into an `ArrayIndexOutOfBoundsException` (journal 0123)
- `DhChecks` keeps the last 8 verified dh primes instead of every prime a server ever sent; the published prime needs no entry (journal 0124)
- `applyDcUpdate` takes the address of a `DC_UPDATE` push only as an ipv4 or ipv6 literal with a port, as telegram sends it (`111.112.113.114:443`); a host name, which the device's dns would resolve, is refused and nothing is stored (journal 0125)
- a server message whose msg_id is more than 300 s behind the server time is ignored once the clock is synced (a key exchange or a `bad_msg_notification` 16 / 17); the `bad_msg_notification` 16 and 17 in it are still taken, so a device clock that jumped ahead is set again. a later msg_id moves the server time forward first, as tdlib does, so a message from the future is taken and the clock follows it; its replay is still dropped by the recent ids (`MessageIdGenerator.synced`, `advanceTo`, journal 0126)
- `EncryptedMessages.decrypt` refuses encrypted data that is not whole 16 byte blocks; only with `paddedTransport = true`, which the session and the fake server pass for the padded intermediate transport, are the 0 to 15 bytes after the last block dropped. every transport used to drop them, so bytes added to an abridged or intermediate frame went unnoticed (journal 0127)
- documented on `ClientConfig.perfectForwardSecrecy` and `SessionEvent.AuthKeyInvalid`: transport error -404 is plaintext and unauthenticated, telegram has no authenticated rejection of a key; with pfs it only renews the temporary key, without pfs two in a row reset the permanent key and on the home dc the login (journal 0128)
- handshake, message key and srp secrets held in byte arrays are zeroed after use: `new_nonce`, the temporary aes key and iv, the decrypted dh answer, `b`'s bytes and refused keys of the key exchange, `rsa_pad`'s temporary key and plaintext, the aes keys and intermediate hashes of every message (the auth key is now hashed in place instead of copied in slices), srp's `SH`, `PH1`, pbkdf2 output, `x`, `a` and `k_a` (pbkdf2 reuses one block for its 100000 rounds); `BigInteger` values cannot be zeroed (journal 0129)
- `TcpConnection` reads a frame into a buffer that starts at 64 kib and doubles as the bytes arrive, instead of allocating the announced length (up to the 16 mib `MAX_PACKET_SIZE`, which stays) before the first byte; `gunzip` presizes its output to four times the input but at most 1 mib, not up to 64 mib (journal 0131)

## [0.2.0] - 2026-10-04

### Fixed

- `UpdatesManager` polled an open channel every 30 s, counted from the start of the poll, when telegram gave no `timeout` (the page asks for 1 s after the final answer), polled any number of open channels (the page asks for at most 10) and woke up for open channels whose pts it did not know; it now waits `timeout` or 1 s after the final answer, polls only the first 10 open channels (an eleventh starts when one of them closes), and schedules a channel only once its pts and access hash are known. `channelPollMillis` defaults to 1 s; `FakeUpdates.channelDifferenceTimeout` sets the `timeout` of the fake answers
- `scripts/check-all.sh` exited 0 when the tree-shaking report failed
- the config refresh before new sessions referenced `help.getConfig` from every call, so r8 kept `Config` in apps that never call `connect()`; it now runs through a function `connect()` sets
- a permanent key created less than 60 s before a restart counted as old, so an `ENCRYPTED_MESSAGE_INVALID` on its first binding after the restart dropped it with the login; its creation time is now stored with it (`StoredSession.authKeyCreatedAt`, format version 3, versions 1 and 2 still load)
- renewing a temporary key closed the connection (in the last minute even with calls in flight, which were sent again in a new session and could run twice); the next key is now made ahead, from about an hour before the end with a random offset, on a second connection, and the session moves to it once the old key's answers are in, without a reconnect
- every session the client dropped (key reset, logout, closed session) left its event collector running until the client closed
- `tcpo_only` dc options were used without their secret with obfuscated transports and, listed first, hid the regular address; they are dropped now, and every other address of a dc is kept as a fallback instead of the first one per kind
- dc addresses were fetched only by `connect()`: an expired `help.getConfig` is now fetched again before the next new session, sessions redial with the current addresses, and `MTPROTO_CLUSTER_INVALID` from a file call fetches the config, recreates the dc's file sessions and repeats the part instead of failing the transfer
- without pfs one transport error -404 dropped the auth key, on the home dc with the login, although -404 also answers malformed fields; the first one now reconnects with a new session and only a second one before any message decrypts drops the key
- a failed permanent key exchange (a slow step, a dropped connection, a transport error such as -429) failed `connect()` at once; it is tried up to 4 times with backoff now, failed security checks still end it
- after a logout (`auth.logOut` or a logout 401 from the home dc) the keys of the other dcs kept the authorizations imported for the old account, so calls there without a login still ran as that account; they are dropped with their sessions now, and the home key too unless the error was `AUTH_KEY_UNREGISTERED`
- `updatePtsChanged` was passed on without effect, so later common updates looked like gaps or duplicates; `UpdatesManager` now fetches the state with `updates.getState`
- `updateShortMessage` and `updateShortChatMessage` from a user or chat the client had never seen were emitted without the user or chat, so the app could not show or answer them; `UpdatesManager` now fetches them with `updates.getDifference`, which brings the peers
- `updateChannelTooLong` from `updates.getDifference` for a channel `UpdatesManager` did not follow yet (after a login, a channel joined elsewhere) was dropped without a word; the channel now starts at the update's pts and is fetched, and the update reaches the app when it cannot be
- one channel whose difference kept failing (`PERSISTENT_TIMESTAMP_OUTDATED`, a 400 such as `FROZEN_PARTICIPANT_MISSING`, a network error) stopped every other channel and delayed the common difference with its backoff; channels now retry on their own, behind the others, and client errors stop following that channel
- `PERSISTENT_TIMESTAMP_INVALID` from `updates.getChannelDifference` made `UpdatesManager` call `updates.getState` and the same channel difference again without a pause, with a `Resync` each time; it now forgets that channel's pts and emits `ChannelResync` for it
- `UpdatesManager` applied the pts of `messages.affected*` results of calls on a channel (`channels.deleteMessages`, `messages.readMentions` on a channel, ...) to the common box: a fake gap there and a missed one in the channel; they now move the channel's box
- parallel calls to a dc without the authorization each exported and imported it (8 pairs for a download with 8 parts); one transfer per dc runs at a time now
- file parts failed on the first `-503 Timeout` (or any other unlisted error code) instead of retrying it like a 500, and on any `FLOOD_PREMIUM_WAIT_X` over the flood threshold, which the client must wait out; `FLOOD_WAIT_0` retried at once in a tight loop and now waits a second
- upload sessions dialed the regular address of the dc, a second parallel connection to it; like download sessions they now use the `media_only` address first
- future salts were fetched once per key: after a `bad_server_salt` dropped them, or once they ran out, every salt change cost another `bad_server_salt` and re-send. they are fetched again after `bad_server_salt` and when fewer than two are left
- re-sent messages skipped the container size check, so two re-sent 512 kb upload parts went out in one container over 1 mib; a request over 1 mib - 4 kib now fails with `RequestTooLargeException` instead of being sent and re-sent after every reconnect
- the session kept the `msgs_state_info` and `msg_resend_req` it sent as unanswered and re-sent them every 20 s and on every reconnect, forever; each `msg_resend_req` made the server send the answer again
- a clock more than 30 s fast caused a run of bad msg 17 (msg_id too high), one round trip each until real time caught up: the ids kept counting from those taken with the wrong time. a 17 now starts a new session with ids from the corrected time, and a session's ids no longer continue from those of its key exchange
- the protocol log named the first call of a key without the `initConnection` wrapper the session adds to it
- a session ended elsewhere (another device, `account.resetAuthorization`, deleted account) was never reported: a logout 401 from the home dc now clears the user and emits `AuthorizationChanged(null)` once; a 401 on a dc with an imported authorization imports it again
- `UpdatesManager` stopped for good on any 401, also one that is not a logout; it now follows the client's decision
- `new_session_created` re-sent requests that were inside the container the new session started with, so they ran twice
- `unknownAuthKeyIsFatal` could miss the event it waits for (it subscribed after the call)
- two concurrent session saves could write the same temporary file
- `TelegramClient.state` could still be `Connecting` right after `connect()` returned
- the tl generator sources in `build-logic` were ignored by the `build/` rule and missing from the repository

### Security

- cdn parts are emitted only after a constant-time sha-256 check against the master dc's hashes; unhashed, overlong or cut parts are refused and fetched from the master dc
- android sessions are encrypted with aes-256-gcm under an android keystore key (`EncryptedSessionStorage`, `androidKeystoreKey`), plaintext files are migrated
- the protocol log shows request names only; whole requests with codes and tokens need `SessionConfig.logRequestBodies`

### Changed

- compact lowercase comment and documentation style, no comments in Gradle files
- version 0.2.0 (the session format changed since 0.1.0); `version` in `gradle.properties` is the only place it is set, the maven consumer sample reads it from there and builds with the running jdk (java 17 bytecode) instead of a jdk 17 toolchain
- `ClientConfig.appVersion` defaults to `unknown` instead of `0.1.0`, which looked like the app's version in `initConnection`; apps pass their own (`androidClientConfig` uses the package's `versionName`)

### Added

- `KtprotoVersion` in `ktproto-core`, generated by the `ktproto.version` convention plugin: `NAME` (`<version>-<commit>`, `-dirty` with uncommitted changes, the plain version without git), `VERSION`, `COMMIT`, `DIRTY`; the git state comes from a configuration-cache compatible value source, the published maven version stays the plain `version`
- push notifications: `registerPushDevice` and `unregisterPushDevice` (`account.registerDevice` with fcm token type 2, not sandboxed, and a 256 byte secret for encrypted pushes), `decryptPush` and `PushNotification.decrypt` for the `p` field of an fcm push (auth_key_id, msg_key in constant time, aes-256-ige with the mtproto 2.0 keys of a server message, length and padding checked) into a typed `PushNotification` with the raw json; the secret is stored with the session (`StoredSession.pushSecret`, format version 4, versions 1 to 3 still load) and dropped on logout; `FakeCluster.push` answers both methods and builds encrypted fcm data for a registered device (`fcmData`, `encryptPushPayload`)
- `ClientConfig.fileSessionIdleMillis`: download and upload sessions without a call for 60 s are closed and opened again on demand, main sessions stay; `FakeTelegramServer.openConnections` and `openMediaConnections`
- `encodeWaveform` and `decodeWaveform`: the 5 bit samples of a voice message's `documentAttributeAudio.waveform`, packed least significant bit first
- perfect forward secrecy, on by default (`ClientConfig.perfectForwardSecrecy`): every session encrypts with a temporary key bound by `auth.bindTempAuthKey`, renewed before it expires and replaced when the server loses it; temporary keys and their binding checks in `FakeTelegramServer`
- the server salts of each auth key are stored with it (`StoredSession.salts`, format version 2, version 1 files still load), so a restored session no longer starts with `bad_server_salt`; `SessionEvent.SaltsChanged` reports changes
- cdn downloads: `upload.fileCdnRedirect` is followed to the cdn dc (own rsa keys from `help.getCdnConfig`, no authorization), parts are decrypted with aes-256-ctr and checked against the master dc's sha-256 hashes in constant time, `upload.reuploadCdnFile` on `cdnFileReuploadNeeded`, any cdn failure continues on the master dc; `downloadFile(cdn = false)` turns redirects off; `FakeCdn` in `ktproto-testing`
- file reference refresh: `downloadFile(refresh = ...)` asks the app for a fresh location on `FILE_REFERENCE_*` errors, once for all parts in flight, and continues at the same offset; expirable file references in `FakeCluster`
- media dcs and ipv6: download sessions connect to the dc's `media_only` address when `help.getConfig` announces one, ipv6 addresses are kept and tried when the ipv4 ones fail (`DcAddress.ipv6`); `FakeTelegramServer` has a media address and announces `dcOptions`
- parallel downloads: `downloadFile` takes `offset` (resume, seek), `parallel` and `retries`; parts stay in file order, `FILE_MIGRATE_X` moves every part, transient errors are retried per part; `FakeCluster` enforces the `upload.getFile` offset and limit rules
- `androidPeerStorage`: the peer cache in `noBackupFilesDir`, encrypted with aes-256-gcm under its own keystore key
- `PeerCache`: access hashes of the users and channels the account sees, learned from rpc results and updates, with the min rules (`input*FromMessage`, a min hash never replaces a full one), lookups by id, username and phone, saved through `PeerStorage` (`InMemoryPeerStorage`, `FilePeerStorage`, `EncryptedPeerStorage`) and cleared on log out; `messages.getDialogs`, `messages.getHistory` with access hash checks and min group members (`groupMessage`, `minUser`) in `FakeCluster.updates`
- generated api constructors with a required `users`, `chats` or `messages` vector implement `WithUsers`, `WithChats` or `WithMessages`
- `watchNetwork` in `ktproto-android`: reconnects at once when the default network changes to another network with internet; the library manifest declares `ACCESS_NETWORK_STATE`
- `TelegramClient.reconnectNow` and `MtProtoSession.reconnectNow`: end a reconnect wait at once or drop the current connection, unanswered calls are sent again
- `FakeCluster.revokeAuthorization`: ends an authorization server side, its keys answer 401 (`AUTH_KEY_UNREGISTERED`, `SESSION_REVOKED`, ...) until they log in again
- channel polling in `UpdatesManager`: `openChannel` and `closeChannel`, at the interval telegram suggests
- weekly schema check workflow: fails when telegram publishes a new tl layer
- `expandStrippedThumbnail`: the jpeg of a `photoStrippedSize`, for instant photo previews
- maven publishing: every `ktproto-*` module publishes to maven local (jar or aar, sources, pom); `samples/maven-consumer` and `scripts/check-published.sh` prove a separate build can use them
- qr code login: `qrLogin` flow with `tg://login` tokens, renewal, `auth.loginTokenMigrateTo` with a home dc move, 2fa after the scan; login tokens and a scanning phone (`acceptLoginToken`) in `FakeCluster`
- file uploads: `uploadFile` with `UploadSource` (bytes or a file) and `Upload` progress, `upload.saveFilePart` with md5 up to 10 mb and `upload.saveBigFilePart` above, parallel parts on a separate upload session, retries; upload parts in `FakeCluster` with the server checks
- `UpdatesManager` in `ktproto-client`: pts, qts and seq checks for pushed updates and rpc results, duplicates dropped, gaps filled with `updates.getDifference` and `updates.getChannelDifference`, catch up on start, new session, `updatesTooLong` and after 15 idle minutes; `UpdateState` with `FileUpdateStateStorage` and `androidUpdateStateStorage`
- `FakeUpdates` in `ktproto-testing` (`FakeCluster.updates`): server side pts, qts and seq boxes with `updates.getState`, `updates.getDifference` (slices, too long), `updates.getChannelDifference`, `messages.sendMessage` and `messages.readHistory`; tests make gaps by not pushing
- `AGENTS.md`: hard rules, commands, module map, recipes, known traps and prioritized next steps for contributors
- two-factor login: `checkPassword` and `passwordCheck` in `ktproto-client`, `PasswordSrp` in `ktproto-crypto`, cloud password support in `FakeCluster`
- proof-of-concept app in the separate `ktproto-poc` repository, using the library as an included build
- project plan and documentation skeleton
- gradle 9.8.0 build with a version catalog and the `ktproto.kotlin-library` convention plugin
- `scripts/update-schema.py` and the Layer 225 schemas in `schema/`
- TL parser and Kotlin code generator (`ktproto.tl-schema` plugin) with generated round-trip samples
- `ktproto-mtproto`: generated MTProto service schema
- `ktproto-api`: generated Telegram API schema, Layer 225 (1569 constructors, 783 functions)
- `ktproto-session`: auth key exchange with all security checks, msg_id/seq_no generators, error types
- maven coordinates `cn.ellerotta.ktproto:<module>:<version>` (`version` from `gradle.properties`) for included builds
- `scripts/check-all.sh`, aggregated kover coverage with an 80 % bound, github actions workflow
- r8 tree-shaking proof (`samples/r8-probe`, `scripts/tree-shaking-report.py`)
- `ktproto-android`: android library (minSdk 31) with session storage in `noBackupFilesDir` and a device based config
- integration tests against the telegram test servers (`integrationTest` task)
- `ktproto-client`: `TelegramClient` with migrations, flood waits, authorization transfer, session storage, updates flow and file downloads
- encrypted mtproto 2.0 session: containers, acks, salts, resends, pings, reconnects, gzip results, bad_msg handling
- `ktproto-testing`: in-process fake Telegram server (handshake), test fixtures
- `ktproto-transport`: abridged, intermediate and padded intermediate framing over TCP, quick acks, transport errors, obfuscation
- `ktproto-crypto`: AES-IGE, AES-CTR, RSA_PAD, pq factorization, DH checks, MTProto 2.0 key derivation
- `InternalKtprotoApi` opt-in marker for cross-module internals
- `ktproto-core`: TL runtime (`TlWriter`, `TlReader`, `TlObject`, `TlFunction`, gzip helpers)
