# security review

findings of a code review of the library on 10 november 2026, tree `5b017ef` (0.2.1). nothing was
changed by the review; each item below is open until its box is ticked in the commit that fixes
it. line numbers are from that day's tree and drift. the review before it, of 5 november 2026, is
in Miogram's `docs/SECURITY.md` (`../ktproto-poc`); its library items are journals 0116 to 0131

scope: `ktproto-core`, the tl generator in `build-logic`, `ktproto-crypto`, `ktproto-transport`,
`ktproto-session`, `ktproto-client` (secret chats included), `ktproto-android`, the workflows and
the gradle setup. `ktproto-testing` is test only and was not reviewed

attackers considered: someone on the network path, the operator of a socks5 or mtproxy proxy, a
cdn dc, the telegram server (for secret chats; elsewhere only for crashes and lost keys), the
other side of a chat, another local app or a reader of the files, a reader of logs

severity: `H` a key, plaintext or the account is lost or a check is bypassed; `M` a denial of
service a realistic attacker reaches, or a real weakening; `L` hardening, a small leak, local
only or hard to reach

how sure each item is:

- `[run]`: reproduced against the built 0.2.1 jars, see "reproductions"
- `[read]`: the cited lines were read a second time and say what the item says
- `[once]`: found in one reading of the code, not checked a second time, not run

## summary

no high finding: nothing found breaks a key, a plaintext or an authentication. the key exchange,
the message checks, srp, the secret chat dh, sequence numbers and re-keying, the cdn hash checks
and the encrypted files on android hold on every point traced ("checked and clean"). 4 medium
findings, all denial of service: two reachable before any authentication (M1, M2), two by the
other side of a secret chat (M3, M4). 15 low findings and one documented decision (L10)

M2 goes first: it is the only crash an attacker on the path reaches before authentication, and
its fix is a few lines

## medium

- [x] **M1 - socket reads and writes ignore every timeout** (fixed, journal 0147) `[run]`
  `ktproto-transport/.../Connection.kt:53-72`: `write` and `readExactly` block inside
  `withContext(Dispatchers.IO)`, the socket has no `soTimeout`, and `withContext` returns only
  when its block does, so a `withTimeout` around it cannot fire. reached from
  `ktproto-client/.../Proxies.kt:29` (`pingProxy`), `ktproto-session/.../AuthKeyExchange.kt:201`
  (the 15 s step timeout), `Socks5.kt:13-40` and `FakeTls.kt:71-76` (proxy handshakes, on a raw
  connection nobody else can close). the connect itself is fine (`Connection.kt:92-103` closes
  the socket on cancellation)
  attack: a proxy operator, a `tg://proxy` or `tg://socks` link to a tarpit, or someone on the
  path accepts tcp and then stays silent. `pingProxy` never returns and its `finally` never
  closes; each stuck call holds one `Dispatchers.IO` thread and one socket, 64 of them starve
  every other socket read in the process. a stall inside a proxy handshake keeps the connection
  loop in `dialing.join()` (`MtProtoSession.kt:500-501`), so turning the proxy off does not
  recover `[once]`; a peer that stops reading blocks the actor in `write` (`:1162`) with its own
  watchdog `[once]`
  fix: close the socket when the caller is cancelled, as the connect already does (or set
  `soTimeout`), and give `MtProtoTransport.connect` one deadline over the proxy handshakes
- [x] **M2 - a vector's count is bounded by bytes, not by elements** (fixed, journal 0148) `[run]`
  `ktproto-core/.../tl/TlReader.kt:153-156` and `:173-176`: `count > remaining` is the only
  bound, then `ArrayList<T>(count)`: 4 bytes of array per input byte before the first element
  is read. reached without authentication in `AuthKeyExchange.kt:210-212` (a plain answer of up
  to `MAX_PACKET_SIZE`, 16 mib, decoded before the nonce is compared), and behind the key through
  `gzip_packed` (32 mib, `Gzip.kt:9`) and nested vectors `[once]`
  attack: someone on the path or a proxy answers `req_pq_multi` with a 16 mib `resPQ` whose
  fingerprint vector announces 16.7 million longs. measured: `OutOfMemoryError` in a 128 mib
  heap, the handshake holds one more 16 mib copy (`PlainMessage.decode`). the error is no
  `Exception`, so the handlers around the key exchange do not catch it `[once]`; with pfs a key
  exchange runs on nearly every connection, so it repeats
  fix: `ArrayList(minOf(count, remaining / 4, 4096))` in both places; refuse a handshake answer
  longer than a few kib in `AuthKeyExchange.receive`
- [x] **M3 - secret chats: the messages held after a gap have no limit** (fixed, journal 0150) `[read]`
  `ktproto-client/.../secret/SecretChats.kt:759-763`: a message ahead of `inSeq` is appended to
  `record.held` and the whole record is encoded, sealed and written again. `:750` only drops an
  equal seq, `askForGap` (`:778-787`) only limits the resend requests
  attack: the other side sends valid messages with distinct far-ahead `out_seq_no` and never
  fills the gap. n messages cost n rewrites of a record that grows with n, under the lock of all
  secret chats, until memory or the disk ends; the record is stored, so a restart does not help.
  a server that drops one message for good gets the same from honest traffic
  fix: a limit on the gap and on the held messages and bytes (a few dozen), abort the chat past it
- [x] **M4 - secret chats: one resend request sends up to 1000 messages under the lock of all chats** (fixed, journal 0150) `[read]`
  `SecretChats.kt:674-683`, called from `:754-757` before the gap check. `MAX_RESEND` bounds one
  request, nothing bounds how often a range is asked for. `in_seq_no` may stand still (`:793`
  only refuses a decrease), so `record.outgoing` is never trimmed (`:797`), and a `requestKey`
  during an accepted re-key makes this side queue an `abortKey` (`:855`), so the other side
  grows the pool without the user `[once]`
  attack: the other side repeats `decryptedMessageActionResend` over the kept range. each one
  costs up to 1000 `messages.sendEncrypted*` calls and record rewrites inside `locked {}`
  (`:205`), flood waits included: every secret chat stalls, and once the 1024 slots of the
  updates buffer fill (`UpdatesManager.kt:202`) the cloud updates stall too `[once]`
  fix: a rate limit per chat and no second resend of a range just sent; a limit on unconfirmed
  `outgoing`; the sends outside the common lock, or a lock per chat

## low

### handshake, transport, session

- [x] **L2 - the handshake reports a hostile answer badly** (fixed, journal 0148) `[read]`
  (`AuthKeyExchange.kt:98`, `:126-128`). the server's fingerprint list goes whole into the
  exception text (megabytes with M2's frame); an `encrypted_answer` of 16 bytes makes
  `TlReader(answerWithHash, 20)` throw `IllegalArgumentException`, which `run()` (`:71-77`)
  does not turn into `AuthKeyExchangeException`. print the count, refuse an answer under 48 bytes
- [x] **L3 - fake tls allocates the announced length at once** (fixed, journal 0147) `[once]` (`FakeTls.kt:39-40`,
  `ByteArray(count)`), up to 16 mib a frame header through an `ee` proxy; aes-ctr is malleable,
  so a flipped length bit is enough. journal 0131 fixed this for `TcpConnection` only. grow the
  buffer as `readGrowing` does
- [x] **L4 - a replayed packet counts as a sign of life** (fixed, journal 0149) `[once]` (`MtProtoSession.kt:1200-1206`,
  `:1213-1214`, `:1280-1283`). `notFoundAgainIsFatal`, `probeSentAt` and `lastReceivedAt` are set
  before the time window and the replay check, and the replay is acknowledged again. someone who
  black-holes the connection and replays one captured packet keeps it `Connected` with calls
  hanging. touch that state only for a message that is in the window and new
- [x] **L5 - an unauthenticated frame resets the reconnect backoff** (fixed, journal 0149) `[once]`
  (`MtProtoSession.kt:451-454`, `:465-468`, `:480-485`). a junk frame and then `-404` on every
  connection force a temporary key exchange about every second instead of backing off to 30 s.
  reset the backoff only after a message decrypted
- [x] **L6 - nothing slows the socket reader down for the actor** (fixed, journal 0149) `[once]`
  (`MtProtoSession.kt:164`, `:454`): `Channel.UNLIMITED` and `trySend`. large valid frames
  replayed faster than the actor decrypts them queue without bound. not measured. a bounded
  channel, and a close after a few replays
- [x] **L8 - a withheld `bad_msg_notification` 16 or 17 sets the clock back** (fixed, journal 0149) `[once]`
  (`MtProtoSession.kt:1207-1211`, `:1478-1493`, `:1607`). it is exempt from the 300 s window
  (journal 0126) and acts also when `bad_msg_id` names nothing outstanding; 17 starts a new
  session. whether telegram can be made to send one was not checked. act only when the targets
  are not empty
- [x] **L11 - cdn calls have no deadline** (fixed, journal 0147) `[once]` (`Cdn.kt:71`, `:153`, `:264`,
  `Files.kt:249-257`). the fallback to the master dc runs on an exception only, so a cdn that
  completes the handshake and never answers `upload.getCdnFile` hangs the download. against
  NOTES "a broken or hostile cdn costs speed, not the file". a `withTimeout` around the call,
  treated like any other cdn failure (it needs M1)

### client

- [x] **L1 - the encrypted session storage takes a plaintext file** (fixed, journal 0151) `[read]`
  (`SessionStorage.kt:161-168`). a file without the `KTPE` magic is decoded as a `StoredSession`
  and sealed under the keystore key. whoever can write one file into the app's directory (a
  path traversal elsewhere in the app, a restored data directory) plants auth keys, user id and
  dc addresses of their own: the app then runs inside the attacker's account, and without pfs
  against the attacker's server. `EncryptedPeerStorage` has no such path. make the migration a
  constructor flag, off by default
- [x] **L7 - the home dc is stored before it is checked** (fixed, journal 0151) `[read]` (`TelegramClient.kt:365`,
  `:515-517`, `:590`; `QrLogin.kt:60-61` `[once]`). `setHomeDc(e.dcId)` persists the id of a
  `PHONE_`, `NETWORK_` or `USER_MIGRATE_X`; only the dial after it finds no address. a server
  answering `NETWORK_MIGRATE_999` leaves a session that fails every call, also after a restart,
  until the storage is cleared `[once]`. switch and store after a call on the new dc worked
- [x] **L15 - files on the jvm and the order of saves** (fixed, journal 0151) `[once]`
  - `AtomicFile` (`SessionStorage.kt:306-312`, lines `[read]`) writes with the default
    permissions, so `FileSessionStorage` and `FileSecretChatStorage` leave auth keys and chat
    keys readable by other users of a desktop; no fsync before the rename, and the fallback
    deletes before it renames. owner-only files, fsync, `Files.move(ATOMIC_MOVE)`
  - `persist()` (`TelegramClient.kt:488-490`) takes its snapshot under the client lock and
    writes outside it: two saves can land oldest last and put a logged out login back on disk.
    take the snapshot inside the writer's lock
  - `androidUpdateStateStorage` (`AndroidClient.kt:44-50`, `UpdateState.kt:32-37`) is plaintext
    and holds the ids and access hashes of the joined channels, next to an encrypted peer cache

### secret chats

- [x] **L9 - `request()` replaces a chat the server names again** (fixed, journal 0150) `[read]`
  (`SecretChats.kt:238-248`). `records[record.id] = record` without the `containsKey` check the
  incoming path has (`:532`): a server answering `encryptedChatWaiting` with the id of a ready
  chat replaces its keys without `wipe()` and without `ChatDiscarded`. refuse the answer and
  discard the new chat
- [x] **L12 - a message is acknowledged before the app can have stored it** (fixed, journal 0150) `[once]`
  (`SecretChats.kt:773`, `:220`, `:803`). `inSeq` is saved and `messages.receivedQueue` sent
  while the message is only in a `SharedFlow` without replay: a process that dies in between,
  or an app not collecting yet, loses it for good (the server deleted it, a resend is dropped as
  repeated at `:750`). keep undelivered events in the record, or hand them to a suspending sink
  of the app before the save
- [x] **L13 - state that grows with what the server or the other side sends** (fixed, journal 0150) `[once]`
  (`SecretChats.kt:531-538`, `:133-138`). every `encryptedChatRequested` becomes a record and a
  file, its `g_a` unchecked and of any length until `accept`; the event queue is
  `Channel.UNLIMITED`. a limit on pending requests, `g_a` of at most 256 bytes, a bounded queue

### logs

- [x] **L14 - data leakage through `toString`** (fixed, journal 0149, 0151) `[once]`
  - the generator hides fields by name (`KotlinGenerator.kt:447-460`) and misses `tmp_password`
    (`schema/api.tl:1032,1037`), `DataJSON.data` (payment credentials, `:993,1033-1034`),
    `email_pattern`, `play_integrity_nonce`, and of the secret schema `caption`, `file_name`,
    `first_name`, `last_name`, `title`, `address`, `lat`, `long` and `thumb`. NOTES says generated
    `toString` never prints a secret field. reached with `logRequestBodies` on, or when an app
    logs the objects. add the names, or hide every string and bytes field not known to be safe
  - data classes print their secrets: `ClientConfig.apiHash` (`ClientConfig.kt:34-41`),
    `TransportProxy.MtProxy.secret` and `Socks5.password` (`Proxy.kt:17-25`), `TelegramLink`
    login codes, tokens and proxy secrets (`Links.kt:111-171`). the library logs none of them;
    override `toString`
  - the default log takes request names from `toString` (`MtProtoSession.kt:353`, `:1584-1587`):
    `InvokeWebViewCustomMethod` starts with `Invoke` and is read as a wrapper, so a `query=` in
    its json prints the characters after it. match the wrapper classes, not a name prefix

### build

- [x] **L16 - supply chain** (fixed, journal 0151) `[read]`. `.github/workflows/ci.yml` and `schema.yml` take their
  actions by tag (`actions/checkout@v4`, `gradle/actions/setup-gradle@v4`) and have no
  `permissions:` block; `gradle/wrapper/gradle-wrapper.properties` has no
  `distributionSha256Sum`; there is no `gradle/verification-metadata.xml`. the integration job
  with the api credentials runs on `push` only, not on pull requests, which is right. pin the
  actions by commit, `permissions: contents: read`, the wrapper checksum, dependency verification

## by design, noted

- **L10 - without pfs two `-404` frames drop the permanent key** (`MtProtoSession.kt:1267-1272`,
  `TelegramClient.kt:715,772-797`): decided in journal 0128 and written on
  `ClientConfig.perfectForwardSecrecy`; pfs is on by default. an authenticated way exists now:
  make a temporary key, bind it, and drop the permanent key only on `ENCRYPTED_MESSAGE_INVALID`
- the secret chat schema has no content hash and aes-ige is not authenticated, so a server can
  garble the end of a secret file unnoticed; a limit of the protocol, apps must not treat file
  content as authenticated
- the encrypted files have no protection against an older copy put back by someone with access
  to the file system
- `isProbablePrime` on openjdk runs few rounds for 2048 bits; no way to pass it for both `p` and
  `(p-1)/2` is known, an explicit miller-rabin with `SecureRandom` bases would be cheap

## checked and clean

all of this `[once]`

- key exchange: nonces and the three `new_nonce_hash` in constant time, rsa keys only the pinned
  ones by fingerprint, `rsa_pad` per the page, `p_q_inner_data_dc` / `_temp_dc` with the dc id,
  the answer's hash and padding before any field is used, `dh_prime`, `g`, `g_a`, `g_b` per the
  guidelines, at most 5 retries, secrets zeroed; `pq` at most 8 bytes, rho stops after 2^22 steps
- messages: `auth_key_id`, whole blocks, `msg_key` in constant time before anything is parsed,
  length and 12 to 1024 bytes of padding, parity, `session_id`, x = 0 out and 8 in; recent ids
  refuse a replay and, once full, everything below the window; containers at most 1024 and never
  nested, gzip never nested and at most 32 mib
- pfs: the permanent key only signs the binding, no path falls back to it, `-404` only renews
  the temporary key, `ENCRYPTED_MESSAGE_INVALID` counts only as the answer to the current binding
- randomness: `SecureRandom` behind every `RandomSource` that reaches a secret; the one
  `kotlin.random.Random` is the jitter of polls (`UpdatesManager.kt:617`)
- srp: pbkdf2-hmac-sha512 with 100000 rounds, `p` and `g` checked, `0 < B < p`, `u != 0`,
  unknown algorithms refused
- transport: lengths bounded before reading on all three framings, the obfuscation init from
  `SecureRandom` with every forbidden first word refused, the fake tls answer checked by hmac in
  constant time, socks5 names resolved by the proxy and credentials over 255 bytes refused, never
  a direct connection when a proxy is set
- tl: every primitive read is bounds checked, `readBytes` cannot overflow, recursive types count
  their nesting, unknown constructors throw
- secret chats: `p` and `g` of every `dhConfig` checked, the server's random only mixed in,
  `g_a` / `g_b` checked on every path, a fingerprint mismatch discards and wipes, no mtproto 1.0
  path, parity and order of sequence numbers, the layer only rises, `exchange_id` matched in
  re-keying and the new key's fingerprint checked, files with fresh keys, fingerprint and size
  checked, no path derived from a file name
- storage: aes-256-gcm with a fresh iv, the magic, format and file name as associated data (no
  downgrade of the format, no swapped file), the keystore key not exportable, everything under
  `noBackupFilesDir`, session names without path characters
- cdn: keys only from `help.getCdnConfig` on the home dc, every range checked against a sha-256
  from the master dc in constant time, bytes without a hash refused
- push: `auth_key_id`, `msg_key` in constant time, padding; links: pure parsing, hosts matched
  whole, userinfo, backslash and idn forms refused, the regexes anchored
- no api hash and no key file in the tracked files or the history (a pattern search)

## reproductions

run on macos arm64, zulu jdk 26, against `ktproto-core-0.2.1.jar` and
`ktproto-transport-0.2.1.jar` of this tree with kotlin-stdlib 2.4.21 and
kotlinx-coroutines-core-jvm 1.11.0 on the classpath. the two programs were single java files and
are not kept; android's heap limits differ from the jvm's `-Xmx`

M1: a `ServerSocket` on loopback accepts, sends nothing and closes after 8000 ms; the client
runs `withTimeout(1000) { TcpConnection.wrap(socket).readExactly(4) }` in `runBlocking`

```
java -cp <jars> HangPoc.java
ended with TransportClosedException
withTimeout(1000 ms) around readExactly returned after 7955 ms (silent peer closes at 8000 ms)
```

M2: a 16 mib array filled with `0x5a`, its first int the count 16777212, read with
`TlReader(buffer, 0, buffer.size).readBareVector { readLong() }`

```
java -Xmx96m -cp <jars> VecPoc.java
max heap 96 MiB, frame 16 MiB, vector count 16777212
result: java.lang.OutOfMemoryError: Java heap space
java -Xmx128m -cp <jars> VecPoc.java
max heap 128 MiB, frame 16 MiB, vector count 16777212
result: java.lang.OutOfMemoryError: Java heap space
java -Xmx160m -cp <jars> VecPoc.java
max heap 160 MiB, frame 16 MiB, vector count 16777212
result: cn.ellerotta.ktproto.tl.TlDecodeException: need 4 bytes at 16777216, only 0 left
java -Xmx192m -cp <jars> VecPoc.java
max heap 192 MiB, frame 16 MiB, vector count 16777212
result: cn.ellerotta.ktproto.tl.TlDecodeException: need 4 bytes at 16777216, only 0 left
```

the same array filled with zeros fits in 96 mib (`TlDecodeException`): the jvm caches the boxed
zero, so only the 64 mib backing array is added
