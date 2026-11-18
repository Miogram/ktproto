# security review of 18 november 2026

findings of a code review of the whole library on 18 november 2026, tree 0.4.7 (about 14,000 lines
of production code). nothing was built or run: every finding comes from reading, so none has a
working proof of concept and memory figures are computed, not measured. each item is open until
its box is ticked in the commit that fixes it. line numbers are from that day's tree and drift. the
review before it is `docs/10-11-sec-audit.md`

scope: every production source file, the build logic, the scripts and the workflows

attackers considered: someone on the network path, a proxy operator, a cdn, the telegram server,
the other party of a chat, a local reader or writer of the app's files, a reader of logs

severity, as in the review before: `H` a key, plaintext or the account is lost or a check is
bypassed; `M` a denial of service a realistic attacker reaches, or a real weakening; `L` hardening,
a small leak, local only or hard to reach

## summary

no high finding: nothing in this tree lets an attacker recover a key, read plaintext, forge a
message or bypass an authentication check. 3 medium and 27 low findings: denial of service,
data-loss edge cases and hardening. seven items of the review before are only partly fixed
("earlier review")

## medium

- [x] **M1 - `pingProxy` decodes an unauthenticated answer with no size cap** (fixed, journal 0161)
  `ktproto-client/…/client/Proxies.kt:42`: the key exchange refuses answers over 4 KiB before
  decoding (`AuthKeyExchange.kt:220`), but `pingProxy` decodes `ResPQ` straight from a frame of up
  to 16 MiB and compares the nonce only afterwards
  - who: the operator of a proxy being pinged (one from a `tg://proxy` link, say), or anyone on the
    plaintext leg to a socks5 proxy
  - effect: one answer with about 2 million fingerprints costs roughly 85–100 MB (computed), likely
    an `OutOfMemoryError` on android; the earlier review's M2 on a path its fix missed
  - fix: the same 4 KiB cap before `PlainMessage.decode`
- [x] **M2 - secret chats: the other party can still drive sustained sending** (fixed, journal 0170)
  `ktproto-client/…/secret/SecretChats.kt:718-722`, `:805-812`, `:1043`: one resend request makes
  this side send up to 500 messages a minute per chat, each rewriting the stored record. the limit
  is per chat, so several chats multiply it, and unsent outgoing messages are never trimmed, so
  replies queued while sends lag grow the record without bound
  - who: the other party of a secret chat, with no help from the server
  - effect: a resulting `FLOOD_WAIT` closes `messages.sendEncryptedService` for the whole account
    (telegram's real thresholds not verified); the earlier review's M4 is only partly fixed
  - fix: cap unsent protocol replies, a budget across chats, and no record rewrite for every sent
    message
- [x] **M3 - the tl code generator copies schema text into kotlin source unescaped** (fixed, journal 0180)
  `build-logic/…/tl/KotlinGenerator.kt:324-330`, `TlParser.kt:6`, `scripts/update-schema.py:47-61`:
  the whole schema line goes into a kdoc comment, the parser takes any characters in the result
  type, and `api.tl` lines are not checked against a grammar. a line with `*/` ends the comment and
  the rest becomes source. the api schema is pinned to a third-party repository
  (`schema/source.txt`)
  - who: whoever controls a future schema source, or gets a layer bump merged
  - effect: possibly attacker-written code compiled into `ktproto-api`. the unescaped flow is
    confirmed; a payload that compiles end to end was not shown, and the committed schemas contain
    nothing suspicious
  - fix: check every line against a strict grammar and refuse `*/`, backticks, `$` and `"`

## low

paths are from the repository's root; client files are under
`ktproto-client/src/main/kotlin/cn/ellerotta/ktproto/client/`

### storage

- [x] **L1** (fixed, journal 0181) `SessionStorage.kt:247-253`: any `GeneralSecurityException` on load counts as "no
  session"; the client then makes a new key and overwrites the real session. whether a passing
  android keystore error maps to that exception was not verified. trigger: no attacker, a
  passing failure

### secret chats

- [x] **L2** (fixed, journal 0171) `secret/SecretChats.kt:348-359`: `discard()` and `delete()` wipe keys only after the
  server call succeeds; offline or on a server error the keys and kept plaintext stay in storage.
  trigger: the server, or being offline
- [x] **L3** (fixed, journal 0172) `UpdatesManager.kt:676-678`, `secret/SecretChats.kt:835`: in a difference, encrypted
  messages come before the `updateEncryption` that makes the chat ready, so the first messages are
  dropped and then acknowledged. trigger: no attacker, the order the server sends
- [x] **L4** (fixed, journal 0173) `secret/SecretChats.kt:908-913`: if the app's event sink keeps throwing, the 33rd held
  message aborts the chat and wipes the undelivered ones. trigger: a failure in the app
- [x] **L5** (fixed, journal 0174) `secret/SecretChats.kt:195-197`, `:907`: the update collector has no exception
  handler; an `IllegalArgumentException` from re-encoding an oversized message stops secret chats
  for the life of the process. trigger: the server together with a chat member
- [x] **L6** (fixed, journal 0175) `secret/SecretChats.kt:639`: discarded chats pile up as records and files, and 16
  undecided requests silently block every later one. trigger: any user who can send chat requests
- [x] **L7** (fixed, journal 0176) `secret/SecretChats.kt:1085-1086`: a re-keying step is stored in two writes; a crash
  between them desyncs the chat silently and no timeout recovers it. trigger: a crash in a narrow
  window
- [x] **L8** (fixed, journal 0177) `ktproto-crypto/…/SecretChatCrypto.kt:55`, `:76`: each encrypted or decrypted message
  leaves an un-zeroed copy of the chat key on the heap. trigger: someone who can read process
  memory

### tl decoding

- [x] **L9** `ktproto-core/…/tl/TlReader.kt:259-270`: recovery from an unknown constructor
  resynchronises on the first plausible offset, which can lie inside strings a chat peer controls,
  which could give attacker-built `Message` objects; not shown to be exploitable. trigger: a chat
  peer, only when the server sends an unknown constructor (fixed, journal 0162)
- [x] **L10** `ktproto-core/…/tl/TlReader.kt:151-156`, `:222`: boxed vectors behind a 1000:1 gzip
  cost about 200 MB from one small frame, and recovery re-decodes a result up to 256 times on the
  session actor. trigger: a hostile server (fixed, journal 0162)

### transport

- [x] **L11** `ktproto-transport/…/Socks5.kt:47`, `DcAddresses.kt:23`: a dc address with `:` that is
  not an ipv6 literal is resolved by the local resolver, outside the proxy. trigger: a hostile
  server, against a user behind socks5 (fixed, journal 0163)
- [x] **L12** `ktproto-transport/…/Connection.kt:123`: name resolution sits outside every deadline
  and cannot be cancelled, so a ping or reconnect returns only when the os resolver gives up.
  trigger: someone on the path dropping dns (fixed, journal 0163)

### client

- [x] **L13** `QrLogin.kt:63-69`, `TelegramClient.kt:367-374`: a flood wait made locally counts as
  "the dc answered", so a home dc that cannot be reached can still be stored during qr login.
  trigger: a hostile server (fixed, journal 0164)
- [x] **L14** `TelegramClient.kt:612`: the server's dc options replace the stored list with no
  fallback to the built-in addresses; a bad list makes the session useless until storage is
  cleared. trigger: a hostile home dc (fixed, journal 0165)
- [x] **L15** `UpdatesManager.kt:516-534`, `ktproto-android/…/AndroidClient.kt:62`: a local pts
  ahead of the server's is never corrected, so later updates are dropped as duplicates; android
  always accepts a plaintext update-state file. trigger: a hostile server, or a writer of the app's
  files (fixed, journal 0166)
- [x] **L16** `UpdatesManager.kt:201`, `PeerCache.kt:108-111`: the updates inbox, the channel map
  and the peer cache grow without bound and are persisted whole. trigger: a hostile server (fixed, journal 0167)
- [x] **L17** `TelegramClient.kt:644-648`: with the config's `expires` in the past by the device
  clock, `help.getConfig` is fetched and the session rewritten every second. trigger: no attacker,
  a wrong device clock (fixed, journal 0168)
- [x] **L18** `TelegramClient.kt:373-374`, `:412`: flood-wait seconds overflow `Int`, so a call can
  suspend for about 25 days instead of failing. trigger: a hostile server (fixed, journal 0168)
- [x] **L19** (fixed, journal 0181) `SessionStorage.kt:397-413`: temp files left by a killed process are never cleaned;
  with `FileSessionStorage` they hold plaintext auth keys that survive a logout. trigger: a reader of
  the app's files
- [x] **L20** (fixed, journal 0181) `Push.kt:84-89`: `SessionStorage.applyDcUpdate` loads, changes and saves outside the
  save lock, so an older snapshot can land last. trigger: a race with a running client
- [x] **L21** `TelegramClient.kt:477-486`: logout keeps the stored config, the previous user's
  `autologin_token` included. trigger: the next user, or a reader of the session file (fixed, journal 0169)

### logs

- [x] **L22** (fixed, journal 0182) `build-logic/…/tl/KotlinGenerator.kt:449-466`: generated `toString` still prints the
  cdn `encryption_key` and `encryption_iv`, login codes, invite hashes and gift slugs when
  request-body logging is on. trigger: a reader of logs
- [x] **L23** (fixed, journal 0183) `UpdateState.kt:13`, `Push.kt:169-188`, `Links.kt:189-211`: hand-written `toString`
  prints channel access hashes, push text and bot start parameters if an app logs these objects.
  trigger: a reader of logs

### build and ci

- [x] **L24** (fixed, journal 0184) `samples/maven-consumer/settings.gradle.kts:10`, `README.md:72-74`:
  `cn.ellerotta.ktproto` resolves through `mavenLocal()` and then maven central with no content
  filter. trigger: whoever can publish under that group
- [x] **L25** (fixed, journal 0185) `.github/workflows/ci.yml:37-39`: the api id and hash are job-wide, so they reach every
  action step and any pushed ref. trigger: a collaborator with write access, or a compromised action
- [x] **L26** (fixed, journal 0185) `integration-tests/build.gradle.kts:32-35`: the api hash goes in as a jvm system
  property, visible on the process's command line. trigger: a local user on a shared build machine
- [x] **L27** (fixed, journal 0186) `scripts/update_deps.py:444`, `:291`: the new wrapper checksum is written without
  checking it is 64 hex characters. trigger: a compromised download origin

## earlier review

`docs/10-11-sec-audit.md` has all 19 boxes ticked. most fixes hold (M1, M3, L1 to L6, L8, L9, L11,
L16); these seven are incomplete:

- M2: the vector size cap was not applied to `pingProxy` (M1 here)
- M4: resend limits are per chat only and the unsent queue is unbounded (M2 here)
- L7: the qr login path still stores a home dc that never answered (L13 here)
- L12: messages for a chat that is not ready are still dropped and acknowledged (L3 here)
- L13: discarded chats still pile up (L6 here)
- L14: generated and hand-written `toString` still print the fields under "logs" (L22, L23 here)
- L15: temp-file leftovers and the unlocked `applyDcUpdate` remain (L19, L20 here)

the documented decision L10 still stands: with perfect forward secrecy off, two plaintext `-404`
frames from anyone on the path drop the permanent key. forward secrecy is on by default

## checked and clean

- pinned server keys: both rsa keys carry telegram's published fingerprints, `d09d1d85de64fd85`
  (production) and `b25898df208d2603` (test)
- key exchange: nonces, the answer hash, the dh prime and generator and the `g_a`/`g_b` ranges are
  checked before use, in constant time
- message layer: `msg_key` is verified before any field is parsed; length, padding, parity, session
  id, replay window and nesting are enforced
- forward secrecy: with it on, no path encrypts a message with the permanent key
- secret chat crypto: reflection, replay across re-keying, sequence parity, dh checks on every path
  and fingerprint checks hold
- cdn, push, links, srp: hash coverage of cdn bytes, push decryption checks, link host matching and
  srp parameter checks hold
- storage envelope: aes-256-gcm with a fresh iv; magic, format and file name bound as associated
  data
- supply chain: no secrets in the tree; all five github action pins match their upstream tags;
  dependency verification is enforcing and sha256 only

## to compare by hand

the review could not reach gradle's download host, so these were not checked against the
published values for gradle 9.9.1:

- `distributionSha256Sum`: `d8a18a7a841dd5df825d35a685fad6f2d7f12ac0c280e57b67c27b4a520ba228`
- `gradle-wrapper.jar` sha256: `7a9ce74cff467ca1bf60a4fcd9f05185acceda4d0f382434d393e17864262c5d`

compared on 18 november 2026 (journal 0187):

- the distribution checksum equals the published
  https://services.gradle.org/distributions/gradle-9.9.1-bin.zip.sha256
- the wrapper jar is not 9.9.1's (published
  https://services.gradle.org/distributions/gradle-9.9.1-wrapper.jar.sha256:
  `621008afc4f5d59357fcf06ffa644dd5aade5e091bdc363742710445f73cdaf8`). its checksum is the published
  `wrapperChecksumUrl` of gradle 9.7.0 and 9.7.1 (and their milestones and release candidates) in
  https://services.gradle.org/versions/all, so it is a genuine gradle wrapper jar that version bumps
  did not regenerate, not a foreign one; the wrapper downloads 9.9.1 and checks it against
  `distributionSha256Sum` either way
- regenerated with `./gradlew wrapper --gradle-version 9.9.1` (journal 0188): the jar's sha256 is now
  the published `621008af…`, and `gradlew.bat` is 9.9.1's
