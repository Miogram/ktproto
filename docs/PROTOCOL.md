# protocol

how each MTProto piece is implemented, mapped to the official documentation on
core.telegram.org. sections are added as the pieces are implemented

## TL serialization

source: https://core.telegram.org/mtproto/serialize

| Piece | Implementation |
|-------|----------------|
| `int`, `long`, `double` | little endian, `TlWriter.writeInt/Long/Double` |
| `int128`, `int256` | raw 16/32 bytes kept as `ByteArray` (never reordered) |
| `string`, `bytes` | length <= 253: 1 byte length; otherwise `0xFE` + 3 byte length; zero padding to 4 |
| `Bool` | boxed `boolTrue#997275b5` / `boolFalse#bc799737` |
| `Vector t` | `vector#1cb5c415`, count, elements; bare `vector t` omits the constructor number |
| `gzip_packed#3072cfa1` | `unwrapGzipPacked` replaces the packed object with its unpacked bytes |

all reads are bounds-checked (`TlDecodeException`), as required by the
[security guidelines](https://core.telegram.org/mtproto/security_guidelines) ("on no account
access data past the end of the buffer")

### unknown constructors

TL objects carry no length, so a constructor the schema does not know (a newer layer, a layer
telegram changed after the schema was pinned) cannot be skipped: its fields are unknown. the
decoder of the type throws `TlDecodeException` with `constructorId`. rpc results (in
`MtProtoSession`) and pushed updates (`updates()`) are decoded inside `TlReader.readRecovering`,
which narrows the loss to one element of a `Vector<Message>` or `Vector<Update>` (the recoverable
types of the generator):

1. the vector read notes where the element started and where the unknown constructor was found,
   for the innermost recoverable element and every one around it
2. the end of that element is searched from the failure on, in 4-byte steps: a position that
   starts another constructor of the element type, or, for the last element, the `vector`
   constructor of the next field (the generator knows it: in every message and update container
   a vector follows) or the end of the value
3. each candidate is checked by decoding the whole value again with that element replaced; it is
   taken only when everything after it decodes with the right element counts and ends exactly at
   the end of the result, and no other candidate of the same element does (bytes inside the
   unknown element may come from a chat peer, journal 0162). more failed elements are searched the
   same way (depth first, at most 8 candidates per element and 64 mib of decoding in total: between
   4 and 256 decodes by the size of the result); a budget spent before every candidate was tried
   fails the result
4. the element becomes `TypeMessage.Undecodable` / `TypeUpdate.Undecodable` with its bytes (so the
   result serializes back unchanged), the unknown constructor, and for messages `id` and `out` read
   from their fixed offsets; the session logs the range and the constructor

without such a position the first error stands and the call fails as before. an unknown
constructor outside those vectors (a user, a chat, the single update of `updateShort`) still fails
the result. a decoder that stops reading a vector at an element it cannot read loses the rest
of the object and relies on a current schema; and the search here is the extra safety for an app
between schema updates

## TL schema to Kotlin

sources: https://core.telegram.org/mtproto/TL, https://core.telegram.org/mtproto/TL-combinators

| TL | Kotlin |
|----|--------|
| `int`, `long`, `double` | `Int`, `Long`, `Double` |
| `string` | `String` (UTF-8) |
| `bytes`, `int128`, `int256` | `ByteArray` |
| `Bool` | `Boolean` (`boolTrue`/`boolFalse`) |
| `flags:#` | not a property; computed from the optional fields when serializing |
| `x:flags.N?true` | `Boolean`, sets bit N |
| `x:flags.N?T` | nullable property, sets bit N when not null |
| `Vector<T>` / `vector<T>` | `List<T>` (boxed / bare) |
| type with one constructor | the constructor class |
| type with several constructors | `sealed class Type<Name>` |
| element of `Vector<Message>` / `Vector<Update>` with an unknown constructor | `TypeMessage.Undecodable` / `TypeUpdate.Undecodable` inside `readRecovering` |
| `{X:Type} query:!X = X` | `class F<X>(query: TlFunction<X>) : TlMethod<X>`, a `TlFunction<X>` |

three schemas are generated: `schema/mtproto.tl` (`cn.ellerotta.ktproto.mtproto`), `schema/api.tl`
(`cn.ellerotta.ktproto.api`) and `schema/secret.tl` (`cn.ellerotta.ktproto.secret`), the contents
of secret chat messages, https://core.telegram.org/schema/end-to-end flattened to layer 144 with
older forms of a constructor named after their layer (`decryptedMessage45`)

## cryptography

| Piece | Implementation | Source |
|-------|----------------|--------|
| AES-256-IGE | `AesIge`, one native call per buffer (rust `aes`), iv = c0 (16) + p0 (16) | /mtproto/description |
| msg_key | `SHA256(substr(auth_key, 88+x, 32) + plaintext)[8..24]`, x = 0 client, 8 server | /mtproto/description |
| aes_key, aes_iv | sha256_a / sha256_b slices, inside `MessageCipher.seal` and `open`: msg_key, key derivation, aes-ige and the msg_key check of a whole message in one native call | /mtproto/description |
| auth_key_id | last 8 bytes of SHA1(auth_key), little endian | /mtproto/description |
| RSA_PAD | `rsaPad`: pad to 192, reverse, SHA256(temp_key + data), AES-IGE zero iv, xor key, RSA | /mtproto/auth_key 4.1 |
| tmp_aes_key/iv | `MtProtoKdf.handshakeKeyIv` | /mtproto/auth_key step 6 |
| new_nonce_hashN | last 16 bytes of SHA1(new_nonce + N + aux_hash) | /mtproto/auth_key step 9 |
| server salt | new_nonce[0..8] xor server_nonce[0..8] | /mtproto/auth_key step 9 |
| DH checks | `DhChecks.checkDhParams`, `checkPublicValue` | /mtproto/security_guidelines |
| pq | `PqFactorization` (Pollard rho, Brent) | /mtproto/auth_key step 3 |
| secret chat messages | `SecretChatCrypto`: fingerprint (8) + msg_key (16) + aes-ige(int32 le length + `decryptedMessageLayer` + 12..1024 random bytes), msg_key and keys as cloud messages with the chat key, x = 0 from the creator and 8 the other way | /api/end-to-end |
| secret chat keys | `SecretChatDh`: p and g checked like the auth key exchange, a = own random xor the server's, g_a/g_b in `[2^1984, p - 2^1984]`, key = pow(g_b, a) mod p padded to 256 bytes, fingerprint = last 64 bits of sha1(key), visualization = sha1(key)[0..16] + sha256(key)[0..20] | /api/end-to-end, /api/end-to-end/pfs |
| secret chat files | `SecretFileCrypto`: random 32 byte key and iv, aes-256-ige over the file padded to 16, fingerprint = md5(key + iv)[0..4] xor [4..8]; parts chained with `nextIv` | /api/end-to-end#sending-encrypted-files |

## transports

source: https://core.telegram.org/mtproto/mtproto-transports

| Protocol | Header | Frame |
|----------|--------|-------|
| Abridged | `ef` | `len/4` (1 byte) or `7f` + 3 bytes LE; quick ack: top bit |
| Intermediate | `eeeeeeee` | 4 bytes LE length; quick ack: bit 31 |
| Padded intermediate | `dddddddd` | 4 bytes LE length of payload + 0..15 random bytes |

incoming quick acks and transport errors (negative 32-bit codes) are returned as separate
`TransportPacket` variants. obfuscation follows the pseudocode on the transports page (64-byte
init payload, AES-256-CTR both ways, protocol tag at offset 56); `TransportOptions` obfuscates by
default, as telegram's apps do, so no connection starts with a protocol tag (journal 0211)

### web proxy

source: tproxy-server's PROTOCOL.md and BASE_PATH.md there

a WEB proxy is an mtproxy behind an https relay. each mtproto connection runs the usual mtproxy obfuscation (dc id in
the init payload, padded intermediate for `dd`) inside a logical stream; `WebProxyTunnel` multiplexes the streams over
one carrier session that the app brings (a hidden web view loading the relay's bridge page), and the relay turns each
stream into a tcp connection to its mtproxy (journal 0264)

- bridge url: `https://H/[P/]?bridge=` and base64url of hmac-sha256(secret bytes with the `dd` byte, context), the
  context the frozen v1 label and `H` at the root, the v2 label, `H` and `P` under a base path
- frames: `type:u8 | stream_id:u24 | length:u32 | payload`, big endian; OPEN 01, DATA 02, CLOSE 03, WINDOW 04 (u32
  delta), PING 05, PONG 06, HELLO 10 (`01`), WELCOME 11, BYE 1f; payloads up to 1 mib, 4096 frames a message
- the client says HELLO and opens streams after WELCOME, ids never reused; 4 mib of credit per stream each way, DATA of
  64 kib at most, credit handed back as the reader takes the bytes; CLOSE aborts a stream (queued data dropped), the
  last 4096 closed ids are kept so frames still in flight for them are dropped; any other violation ends the carrier
- links: `t.me/webproxy?server=H[%2FP]&secret=…` and `tg://webproxy`; under a base path the secret is base64url of
  0x70 and the secret, an unmarked one refused; no port (always 443)

## auth key exchange

source: https://core.telegram.org/mtproto/auth_key. implementation: `AuthKeyExchange`

| Step | Message | Checks |
|------|---------|--------|
| 1-2 | `req_pq_multi` -> `resPQ` | nonce equal, a known fingerprint offered |
| 3 | factorize `pq` | not prime, `p < q`, `p * q == pq`, found within 2^22 steps of rho |
| 4-5 | `req_DH_params` with `RSA_PAD(p_q_inner_data_dc)` | data <= 144 bytes |
| 6 | `server_DH_params_ok` | nonces, SHA-1 of the answer, padding < 16, safe prime, generator, `g_a` range |
| 7 | `set_client_DH_params` | `g_b` range, `retry_id` = previous aux hash on retry |
| 9 | `dh_gen_ok` / `dh_gen_retry` / `dh_gen_fail` | nonces, `new_nonce_hash1/2/3` in constant time |

the first salt is `new_nonce[0..8] xor server_nonce[0..8]`; `server_time` sets the time offset of
the msg_id generator. the DC id sent in `p_q_inner_data_dc` is +10000 for test DCs and negative
for media DCs; permanent keys are created over the regular address, so the client sends the
positive id. `TelegramClient` tries a permanent key exchange up to 4 times, with the reconnect
backoff in between, after a step timeout, an i/o error or a transport error; a failed check ends
it at once

## message identifiers and sequence numbers

source: https://core.telegram.org/mtproto/description

- msg_id: `(unixtime << 32) | (fraction * 2^32)`, lowest two bits cleared, strictly increasing
  within a session, corrected by the server time offset (`MessageIdGenerator`); every new session
  starts the ids over from the corrected time, so plain key exchange messages sent before the
  offset was known do not push the ids of the session ahead
- seq_no: content-related messages `2n + 1` (then `n++`), others `2n` (`SeqNoGenerator`)

## encrypted messages

source: https://core.telegram.org/mtproto/description, /mtproto/security_guidelines

- layout `auth_key_id | msg_key | aes-ige(salt | session_id | msg_id | seq_no | length | body | padding)`
- padding 12..1024 bytes, total a multiple of 16
- receive checks: auth key id, encrypted data a multiple of 16 bytes (the padded intermediate
  transport's 0 to 15 bytes after the last block dropped first, only on that transport), msg_key
  (constant time, always computed), length and padding range, msg_id parity, session id, replay
  window of the last 1000 msg_ids
- msg_id window, once the clock is synced (key exchange, `bad_msg_notification` 16 / 17): the
  server time first moves forward to a later msg_id, then an
  outer msg_id more than 300 s behind it is ignored, except the `bad_msg_notification` 16 and 17
  in it; a message from the future is never refused, its replay is a known id

## perfect forward secrecy

sources: https://core.telegram.org/api/pfs, https://core.telegram.org/method/auth.bindTempAuthKey,
https://core.telegram.org/mtproto/auth_key, https://core.telegram.org/mtproto/description_v1.
implementation: `MtProtoSession` with `TemporaryKeys`, `BindingMessages`, `MtProtoKdf.aesKeyIvV1`

| step | implementation |
|------|----------------|
| permanent key | key exchange with `p_q_inner_data_dc`, stored per dc; never encrypts a message afterwards |
| temporary key | on every connection that needs one: key exchange with `p_q_inner_data_temp_dc` and `expires_in` (`SessionConfig.temporaryKeySeconds`, 24 h); `expires_at` = local time at the start + server time offset + `expires_in`. a bound one is kept per handshake dc id (regular and media addresses apart) and stored in the encrypted session file while logged in: new sessions of the dc and the first one after a restart go on with it and its salts, no exchange and no binding; a key made for the other kind of address than the one dialed is not used there. a session that needs a key for the address it dialed (a file session moving from a dead media address to the regular one, a session without a key yet) first takes the bound one the dc's sessions keep for that address (`TemporaryKeys.boundKey`, a new server session on it, nothing to bind), which every connection of the dc may use; never one the server lost under it (journal 0226) |
| new session | random session_id, seq_no 0, the salt of the temporary key exchange (or the stored salts of a kept key); unanswered requests re-sent with new msg_ids after the binding |
| binding | `auth.bindTempAuthKey(perm_auth_key_id, nonce, expires_at, encrypted_message)` alone, before anything else on the temporary key, not wrapped |
| encrypted_message | `bind_auth_key_inner(nonce, temp_auth_key_id, perm_auth_key_id, temp_session_id, expires_at)` after `random:int128`, the msg_id of the request, seq_no 0 and length 40; `msg_key` = SHA1(those 72 bytes)[4..20]; 8 random padding bytes; aes-ige with the mtproto 1.0 key and iv from the permanent key (x = 0); `perm_auth_key_id` and `msg_key` in front. built when the request gets its msg_id, rebuilt for a new one |
| initConnection | wraps every api call of each session (a kept key too) and after each binding (and after the first use of a permanent key without pfs) until one call that carried it is answered without an error; it goes in the same message as the call, never as a round trip of its own. telegram runs a session's calls in parallel: one run before `initConnection` gets the layer saved with the key, an older app version's (journal 0247), and one in `invokeWithLayer` alone gets `400 CONNECTION_LAYER_INVALID` (journal 0252). a call answered `CONNECTION_LAYER_INVALID` or `CONNECTION_NOT_INITED` goes once more, it and the calls after it with `initConnection` again |
| renewal | from 1 h before the end (a quarter of shorter lifetimes) minus up to 10 min at random: the next key is made on a second connection while calls go on; then new messages wait until every message of the old key has its answer (at most 30 s, else the next key is dropped and tried again a minute later), the session moves to the new connection with a new session, binds, sends the waiting calls and closes the old connection. in the last minute without a next key: close, reconnect, new key, new binding (/api/pfs: "a new key can also be generated in advance") |
| -404, `AUTH_KEY_PERM_EMPTY` | new temporary key, the stored copy of the old one is dropped (`SessionEvent.TemporaryKeyLost`); the request that got `AUTH_KEY_PERM_EMPTY` is sent once more |
| `TEMP_AUTH_KEY_EMPTY`, `TEMP_AUTH_KEY_ALREADY_BOUND`, `EXPIRES_AT_INVALID`, other binding errors | new temporary key |
| `ENCRYPTED_MESSAGE_INVALID` | permanent key created by this client less than 60 s ago (the creation time is stored with the key, `StoredSession.authKeyCreatedAt`): bind again after 1 s; otherwise `AuthKeyUnknownException`, the client drops the permanent key (and on the home dc the login) and creates a new one |
| salts | those of a temporary key are stored with it (`SessionEvent.TemporaryKeyChanged`); `SessionEvent.SaltsChanged` is for the permanent key without pfs |

## service messages

source: https://core.telegram.org/mtproto/service_messages,
https://core.telegram.org/mtproto/service_messages_about_messages

| message | handling in `MtProtoSession` |
|---------|------------------------------|
| `msg_container` | sent when more than one message is queued, at most 100 messages and 1 mib with the headers, for new and re-sent messages alike (a single larger message goes alone); past the first call its calls come to at most `SessionConfig.maxContainerCallBytes` (1 mib; 64 kb on file sessions, so each upload part goes in a container of its own, journal 0218); a request over 1 mib - 4 kib fails with `RequestTooLargeException` without being sent; received ones are unpacked, a container inside a container is discarded (/mtproto/service_messages#simple-container), and so is `gzip_packed` inside `gzip_packed` |
| `rpc_result` | matched by `req_msg_id`; `gzip_packed` unpacked; `rpc_error` -> typed exception |
| `msgs_ack` | sent for every content-related message; received ones mark requests delivered |
| `bad_server_salt` | salt replaced, request re-sent with a new msg_id, future salts dropped and fetched again at once |
| `bad_msg_notification` | 16 time sync + re-send; 17 time sync + new session (session_id, seq_no and msg_ids start over: the correct ids are lower than those already used) with everything unanswered re-sent; 20 re-send; 32/33 new session with everything unanswered re-sent; others fail |
| `new_session_created` | salt replaced, requests older than `first_msg_id` re-sent except those inside a container from `first_msg_id` on (their ids are lower than the container's), `SessionEvent.NewSession` unless a `SessionEvent.Connected` covers it (see reconnects) |
| `future_salts` | asked for (`get_future_salts` 32) when fewer than two are valid, at most once a minute and never twice at a time; stored, salt chosen by validity window; the current and future salts are saved with the auth key (`SessionEvent.SaltsChanged`, `StoredSession.salts`) and used by a restored key; a bare `future_salts` whose `req_msg_id` names anything but a `get_future_salts` is ignored |
| `ping_delay_disconnect` / `pong` | keep-alive every 20 s (`SessionConfig.pingIntervalMillis`) with a 35 s disconnect delay (`pingDisconnectDelaySeconds`): the server closes a connection whose next ping does not come within 35 s; a `pong` completes only a `ping` or `ping_delay_disconnect`, one naming another request is ignored and that request waits for its result |
| `msg_detailed_info` | ack if the answer was received, `msg_resend_req` otherwise (sent once, not tracked: nothing acknowledges or answers it) |
| `msgs_state_req` | answered with `msgs_state_info` (sent once, not tracked: it needs no acknowledgment) |
| `msg_resend_req` | requested messages re-sent |
| `msgs_state_info` | the answer to the session's own `msgs_state_req` about calls the server confirmed on a connection that ended (asked once the next connection answers, then every `resendAfterMillis` without the answer): states 1 to 3 (not received) send the call again with a new msg_id, 4 with +64 (answered) under its msg_id, other states wait on for its answer (journal 0224) |

## reconnects

source: https://core.telegram.org/mtproto/service_messages#deferred-connection-closure--ping

- without pfs a transport error -404 starts a new session on the next connection; a second one
  before any message decrypted ends the session with `AuthKeyInvalid`
- a connection on which a new message decrypted and that lasted at least a second is opened again
  at once when it drops; a connection that connected and ended before a single byte came back (a
  vpn that takes every connect on the phone) waits 1 s and starts the backoff over, like telegram
  android's 1 s reconnect timer (journal 0210). a connection the main session ended because a
  call's ping got no pong (below), and a temporary key exchange of the main session that timed out,
  also wait the fixed 1 s (journal 0224); in a file
  session they, a failed connect and a connection that dropped sooner after bytes came wait 1 s,
  doubling up to 30 s until a message decrypts again, past the first step up to a quarter longer at
  random so the sessions of a dc do not dial together (a frame that does not decrypt or a replayed
  one does not count, journal 0149; journal 0216)
- every payload that carries a content message asks for a quick ack
  (https://core.telegram.org/mtproto/mtproto-transports#quick-ack; the token is the first 32 bits of
  the sha-256 `msg_key` is taken from, little-endian, top bit set). what the server confirmed with a
  quick ack or `msgs_ack` is not sent again when its connection ends: telegram sends its answer on
  the session's next connection. once that connection answers something, and again every
  `resendAfterMillis` (20 s) without the answer, the session asks with `msgs_state_req`: what the
  server's `msgs_state_info` says it has not got (states 1 to 3) goes again with a new msg_id, as
  the page asks; what it received and answered (4 with +64, the answer lost with the connection)
  goes again under its msg_id, which telegram answers from what it keeps; the rest waits. what it did not confirm is sent again on the new
  connection (same msg_id while it is younger than 250 s, so the server answers from its cache
  instead of running it twice); after a stall (nothing answered since a call's ping went unanswered)
  it waits until the new connection answers something (its ping), as the bytes of the ended one may
  still reach the server through the stalled tunnel and a copy behind each new connection queued
  there. nothing is ever sent twice on one connection (journal 0224)
- no new message for the ping interval plus 10 s (30 s by default, under the 35 s disconnect
  delay) closes the connection and opens a new one, unless bytes of a frame arrived meanwhile
- a call takes a `ping_delay_disconnect` along (first in its container) unless one is out
  already, and only its pong answers it: a push says the downlink works, nothing about the uplink
  (https://core.telegram.org/mtproto/service_messages#deferred-connection-closure--ping). the wait
  for the pong is the session's own smoothed round trip time, `srtt + 4 rttvar` of its pongs, small
  quick acks and key exchange steps (https://www.rfc-editor.org/rfc/rfc6298), at least
  `answerTimeoutMillis` (4 s) and at most `maxAnswerTimeoutMillis` (16 s), 2 s more after each
  stall in a row (journal 0224). it counts from the end of the
  write that took the ping out (the time a write takes, the network taking its bytes, counts
  against none of the waits, journal 0218), or from the quick ack of its payload; payloads ahead of
  it the server did not confirm add the time they take at 4 kb/s. bytes of a longer frame still
  arriving extend it, and so do answers to what the session sent (results, acks): on a slow downlink
  the pong waits behind the parts of the downloads on its connection. pushes alone do not (journal
  0230). past it:
  - a connection that worked before or still receives stays open and is read on, and a second
    connection is dialed beside it; once something comes back on it, the calls of at most 16 kb
    the server did not confirm move to it under their msg_ids, bigger ones (upload parts) stay. an answer, ack or quick ack
    of such a call that comes before its copy left, on either connection, is the call's and the copy stays home: telegram
    answers the session and a msg_id once (journal 0255). the first one is closed once nothing
    came on it for an answer timeout, or 60 s while calls of its own are out; while it still
    receives and the second did not open, another one is tried after the next timeout
    a main session sends its calls over one connection: while the first one is read on, the second takes its ping and
    service messages alone, and once something came back on it the first closes and every call goes on the second
    (telegram ends a login whose session sends calls over two connections at once, `406 AUTH_KEY_DUPLICATED`, journal 0258)
  - a connection that never answered, or got nothing since the second one was asked for, is closed. a file session
    does not dial beside a connection that gets nothing at all (the second one would get nothing either through the same
    stalled path and count as a failed media address): a connection that worked waits up to 60 s, then is closed. it is
    closed at once, and dialed again, when the dc answered its other sessions something they sent after the call, a
    second or more before (`DcAnswers`): the path works and only that connection's flow is gone (journal 0230)
  `MtProtoSession.gettingThrough` is false from such a stall (or a timed out key exchange of the
  main session) until something the session sent is answered again; while the main session of a
  dc (else of the home dc) is not getting through, its file sessions do not dial. `checkConnection`
  sends such a ping without a call, e.g. when an app comes back to the foreground
- a step of a temporary key exchange waits four round trips of the session, between
  `answerTimeoutMillis` and three quarters of `maxAnswerTimeoutMillis` (4 to 12 s), not a fixed 15 s
  (journal 0224)
- `MtProtoSession.reconnectNow` (`TelegramClient.reconnectNow`) ends a reconnect wait at once and
  resets the backoff, or drops the current connection, or gives up a connect under way (its
  socket is closed); a connection opened while it was called is dropped as well, it may run over
  the network that went away
- a tcp connect gives up after 5 s (syns at 0, 1 and 3 s); the addresses of a dc are raced like
  happy eyeballs (https://www.rfc-editor.org/rfc/rfc8305#section-5): the next one starts when the
  one before failed or did not connect within 250 ms, the first connection wins
- `TelegramClient.disconnect` closes every session but keeps the client and the bound temporary
  keys of the sessions; calls wait until `connect`, whose new home session is a gap the updates
  manager fills with `updates.getDifference` (https://core.telegram.org/api/updates#recovering-gaps).
  that `connect`, like the first one of a process with a config stored by an earlier start, does
  not wait for `help.getConfig`: it opens the home session, emits `ClientEvent.UpdatesGap` at once
  so the difference goes out with the first message (the server's `new_session_created` of that
  session is then no second gap) and returns the last config once the connection is up, without
  waiting for the catch-up (an update pushed to the old connection meanwhile is in its
  difference); an expired config is fetched again in the background. the peer cache answers for
  the logged in user while it has no owner yet. a new session of the same permanent key goes on
  with its kept bound temporary key while it is valid (no key exchange, no
  `auth.bindTempAuthKey`; a -404 still makes a new one)
- a dial, temporary key exchange or connection that fails with `ECONNABORTED` ("Software caused
  connection abort", the local network switched under the socket) ends the wait after it like
  `retryNow`, after the `reconnectDelayMillis` floor; a second one in a row waits out the backoff
  (journal 0154)
- `TelegramClient.reconnectNow` (a new default network) replaces every connection;
  `TelegramClient.retryNow` (the same default network turned validated or runs over other
  transports, e.g. wifi back under a vpn) only ends the reconnect waits: a call before the failed
  attempt started does not count, the attempt comes at least `reconnectDelayMillis` after the one
  before, open connections stay and the backoff keeps growing when the attempt fails. each wait is
  a line of the protocol logger (`next connect in 4 s, attempt 4`, the attempts counted since the
  last connection that worked), and `watchNetwork` writes which callback made it reconnect or retry
  (journal 0195)
- updates go only to "the last active connection" of the user, the one that last carried an api
  call (https://core.telegram.org/api/updates#subscribing-to-updates); pings, acks and re-sends
  do not move them. a session therefore reports every connection after its first with
  `SessionEvent.Connected` once the server answered on it: without a new key a reconnect pings
  at once and the pong (or any message of the session) makes it ready; with a new temporary key
  (a reconnect after -404 or expiry, or the move to a key made ahead on its second connection)
  the successful `auth.bindTempAuthKey` does. a new session the client starts on a connection
  (bad msg 17, 32, 33) is reported the same way. the first connection is not reported, it carries
  the call the session was opened for
- a `new_session_created` before such a report, or for a message not later than the first one
  sent after it, is folded into the report: the caller's call after `Connected` runs in the new
  session and covers what the server lost. later ones are `SessionEvent.NewSession`
- `TelegramClient`, for the main session of the home dc while logged in: `Connected` emits
  `ClientEvent.UpdatesGap`; `UpdatesManager` answers with `updates.getDifference`, and without a
  started `UpdatesManager` the client calls `updates.getState` itself (one at a time: one in
  flight is sent again on the next connection). its `NewSession` is an `UpdatesGap` too, a file
  session's is not (journal 0272): file sessions carry only file transfers, which
  the page leaves out ("except for connections needed for downloading / uploading files"); the
  key exchange of the next temporary key on its own connection is no api call, and the binding
  on it comes only after the session moved there

## secret chats

source: https://core.telegram.org/api/end-to-end, /api/end-to-end/seq_no, /api/end-to-end/pfs

| piece | implementation |
|-------|----------------|
| creation | `messages.getDhConfig(version, 256)`, p and g checked once per prime; a = own random xor the server's; `messages.requestEncryption(user, random_id, g_a)` (an answer naming a chat that exists here is refused with `SecurityCheckException`); the `encryptedChat` update's `g_b` gives the key, its fingerprint must equal the server's or the chat is discarded |
| acceptance | `encryptedChatRequested` -> `Requested` (dropped with a `g_a` over 256 bytes or while 16 requests wait); `messages.acceptEncryption(g_b, fingerprint)`; the echoed fingerprint is checked |
| layer | ktproto speaks 144; the peer's layer starts at 46 and rises with every `decryptedMessageLayer.layer` and `decryptedMessageActionNotifyLayer` (also wrapped in a layer 8 `decryptedMessageService`); messages go out with max(73, min(144, peer)) in that layer's constructors; `notifyLayer(144)` right after the key exchange |
| sequence numbers | raw counters from 0, sent as `2 * raw + x` (x = 1 for the creator's out_seq_no, 0 for its in_seq_no, the other way for the participant), given when the message is created; wrong parity, an in_seq_no going back or past the own out_seq_no abort the chat; out_seq_no below the next is a repeat (dropped), above it is held and the gap asked for once with `decryptedMessageActionResend` (wire numbers); a gap of more than 1000 or more than 32 held messages (512 kib) abort the chat; resend requests answered from the kept messages in the background, at most 5 requests and 500 messages a minute per chat and no range twice within it |
| kept messages | every sent `decryptedMessageLayer` until the other side's in_seq_no passes it, at most 500 (512 kib), the oldest sent ones dropped first; sent again encrypted with the key in use, a file as `inputEncryptedFile` of the stored file |
| acknowledgement | a received message is stored with its chat first and leaves it once the app's `onEvent` returned; pushed `updateNewEncryptedMessage`s with `messages.receivedQueue(max_qts)` after they are stored; the difference's by the next difference's qts |
| random bytes | 31 in every `decryptedMessageLayer`, at least 15 required in received ones |
| re-keying | after more than 100 uses of a key or a week with one use: `requestKey(exchange_id, g_a)`, `acceptKey(g_b, fingerprint)`, `commitKey` (last message under the old key), switch on the commit or the first message under the new key, `noop` back; concurrent requests: the smaller exchange_id gives way, equal ones both end; `abortKey` for bad values or a second exchange; the old key zeroed after the first message under the new one without a gap |
| files | random key and iv per file, padded with random bytes to 16, aes-256-ige part by part (the iv after a part is its last cipher and plain block), `inputEncryptedFileUploaded(md5 of the encrypted file)` up to 10 mb, `inputEncryptedFileBigUploaded` above, fingerprint = md5(key + iv) folded; download through `inputEncryptedFileLocation`, fingerprint and padded size checked first |

## client

source: https://core.telegram.org/api/invoking, /api/datacenter, /api/errors, /api/files

| piece | implementation |
|-------|----------------|
| layer | the api calls of each session and after each newly bound key are `invokeWithLayer(236, initConnection(api_id, device, ..., query))`, wrapped by the session (`ConnectionInit`), until one of them is answered; layer 236 is not on core.telegram.org yet, `schema/api.tl` comes from the pinned url in `schema/source.txt` (NOTES) |
| older layer | an answer or a pushed `updates` that does not decode for a constructor this layer lacks (not the top object of a push, which may be of another type) is an older layer's, which telegram sends at times: like a 500 error the session reconnects, the next call carries `initConnection` again, the answer's call goes once more and the `Connected` after the reconnect brings `updates.getDifference` (/api/invoking#layers). once per key in `SessionConfig.layerResetIntervalMillis` (10 min) for all sessions of a client; within it the answer fails with `MtProtoException` and the push is dropped, logged both (journal 0248) |
| dc migration | `PHONE/NETWORK/USER_MIGRATE_X` change the home dc, `FILE/STATS_MIGRATE_X` repeat on dc X |
| dc addresses | `help.getConfig` options without cdn and `tcpo_only` ones (their secret is not supported), each address once, all of them fallbacks; each session tries ipv4 before ipv6 and download and upload sessions the `media_only` address before the regular one, starting with the address that worked last and reading the current config on every dial (/api/datacenter); `help.getConfig` is fetched again when its `expires` passes (a timer while connected, and before a new session), and after `MTPROTO_CLUSTER_INVALID` from a file call, which also recreates the dc's file sessions and repeats the part; an `updateDcOptions` the `UpdatesManager` delivers merges its options into the session's addresses (those of each dc, kind and ip version it names replace the known ones, journal 0207; /constructor/updateDcOptions) |
| authorization transfer | `auth.exportAuthorization` on the home dc, `auth.importAuthorization` on the target; one transfer per dc at a time, calls waiting for it use its result |
| flood wait | `FLOOD_WAIT_X` and `FLOOD_PREMIUM_WAIT_X` close the method (constructor) on the client until the wait is over: the call and every other call of that method wait instead of being sent, other methods go on; a call waits up to the threshold in total (default 60 s), otherwise `FloodWaitException` with the rest of the wait, without sending while the method is closed; `FLOOD_WAIT_0` waits 1 s; `SLOWMODE_WAIT_X` (and other 420 waits such as `2FA_CONFIRM_WAIT_X`) go to the caller at once and close nothing (journal 0113). a download session's `upload.getFile` is closed on its dc only, and its parts wait outside the dc's window, which the wait halves (journal 0250) |
| files | `downloadFile`: `upload.getFile` with 128 kb parts at 128 kb offsets, 512 kb parts at 512 kb offsets once the parts arrive at 1 mb/s or more, 1 mb parts at 1 mb offsets from 2 mb/s (back a size below a quarter of the rate that brought it; offset and limit divisible by 4 kb, 1 mb divisible by limit, inside one 1 mb chunk); a file of 4 mb or more judges the rate from its first part (bytes in flight over the part's time); a start offset is rounded down and the first part cut; a known size up to 512 kb in one 512 kb call (journal 0250); with a known size up to 8 parts in flight (8 by default), each on the download session (connection) of the dc with the fewest parts of all its downloads, all the dc's calls within its window of 12 (halved by a flood wait, journal 0250), emitted in order, a part's slot free once it arrived and the parts not yet emitted within 1.5 × `parallel` mb; `FILE_MIGRATE_X` moves every later part; server errors (5xx and any code but 303, 400, 401, 403, 404, 406 and 420, such as -503 `Timeout`, /api/errors#other-error-codes), transport errors and short flood waits retried per part; `FLOOD_PREMIUM_WAIT_X` always waited out (up to 5 min) and not counted (/api/files), the first of a download or upload emits `ClientEvent.PremiumSpeedLimited` |
| file references | `FILE_REFERENCE_*` from `upload.getFile` calls the caller's `refresh` once for all parts that used the old reference, at most twice per part, and repeats the part (/api/file-references) |
| cdn | `upload.getFile(cdn_supported)` -> `upload.fileCdnRedirect`: cdn address from the `cdn` options of `help.getConfig`, key exchange with the cdn's key from `help.getCdnConfig` (+10000 on test dcs, never negative), `initConnection` without device details, `upload.getCdnFile` with the same parts on four sessions of one key, aes-256-ctr with the last 4 bytes of the iv set to `offset / 16` big-endian, sha-256 per hash range checked in constant time (missing hashes from `upload.getCdnFileHashes`), `upload.cdnFileReuploadNeeded` -> `upload.reuploadCdnFile`; hashes and reuploads on the master dc's main session (the download sessions got `VOLUME_LOC_NOT_FOUND`); any failure, a cdn call without an answer within 30 s included, continues on the master dc (/cdn) |
| stripped thumbnails | `expandStrippedThumbnail`: version byte 1, height and width patched into the 623 byte jfif header (quality 20 tables, standard huffman, 4:2:0), the scan data, `ffd9` (/api/files#stripped-thumbnails) |
| voice waveform | `encodeWaveform` / `decodeWaveform`: 5 bit samples (0..31), sample i at bit i * 5, least significant bit first, `ceil(n * 5 / 8)` bytes; decoding reads every whole 5 bit group (/constructor/documentAttributeAudio, bit order from its linked example) |
| uploads | `uploadFile`: random `file_id`, 128 kb parts, 32 kb ones when the dc's uplink is known to carry less than 32 kb/s and for a file up to 1 mb while that is not known yet, larger (up to 512 kb) only for a file that would need more than 4000 parts (a multiple of 1 kb dividing 512 kb, only the last one shorter, chosen when the upload starts); `upload.saveFilePart` and `inputFile` with the md5 up to 10 mb, `upload.saveBigFilePart` with `file_total_parts` and `inputFileBig` above; on four upload sessions of the home dc, each part on the one with the fewest, retried per part like downloads. the uploads of a dc share an `Uplink`: its pace is the bytes answered while a part was in flight over that part's time, the most of the last 10 s (the last one alone after a quiet, forgotten after 5 min), and the parts in flight of all of them together come to what that pace carries in 2 s, one part while it is not known, at least one, up to 64 per upload; one while a session of the upload or the dc's main session gets no answer; no new part while a call of the dc's main session has waited longer than 1 s (from its start on a slow uplink), up to 10 s of its wait. an upload in larger parts that finds the uplink slow after two parts, with at most a quarter of the file up, starts over once in 32 kb parts under a new file id (journals 0218, 0227); `UploadResume` (the file id, part size and parts an earlier upload saved, from `Upload.Progress`) sends only the missing parts under the same file id and part size; download and upload sessions without a call for `ClientConfig.fileSessionIdleMillis` (60 s) are closed and opened again on the next file call |
| unthrottled transfers | `setTransferOptions(TransferOptions(unthrottled = true))`, read when a transfer starts: `downloadFile` begins with 128 kb parts as any download, takes 1 mb ones (the largest size up to 1 mb its offset is a multiple of, so a part stays inside one 1 mb chunk) as soon as a part showed the link is fast, asks for 1 mb parts from the first one without a size, and keeps 16 parts in flight over eight download sessions per dc; `uploadFile` keeps 16 parts of 512 kb in flight over eight upload sessions; the caller's `parallel` is ignored. this stays within what telegram's servers take from one client (8 sessions per dc, 2 mb waited per download session, 1 mb sent per upload session); the part size and count rules, the download queues and `FLOOD_PREMIUM_WAIT_X` (telegram's own limit of accounts without premium) stay (/api/files, journal 0215) |
| key loss | without pfs the first transport error -404 reconnects with a new session and a second one before any message decrypted drops the key (-404 also answers incorrect fields, /mtproto/mtproto-transports#transport-errors); with pfs `ENCRYPTED_MESSAGE_INVALID` on binding does (a lost temporary key is only replaced); a new key is created and the call repeated once |
| logout elsewhere | a 401 logout error (`AUTH_KEY_UNREGISTERED`, `AUTH_KEY_INVALID`, `SESSION_REVOKED`, `SESSION_EXPIRED`, `USER_DEACTIVATED`, `USER_DEACTIVATED_BAN`) from the home dc while logged in clears the user and the imported dcs, drops the keys of the other dcs and, unless it was `AUTH_KEY_UNREGISTERED`, the home key, and emits `AuthorizationChanged(null, error)` once, then the error reaches the caller; `auth.logOut` drops the keys of the other dcs too; the same error on another dc drops that import and imports again once. `SESSION_PASSWORD_NEEDED` and `AUTH_KEY_PERM_EMPTY` are not logouts (/api/errors#401-unauthorized) |
| parallel main sessions | `406 AUTH_KEY_DUPLICATED`: telegram saw the login talk to a non-media dc over two connections at once (/api/errors#406-not-acceptable). with pfs the first one for a call drops the temporary keys of that dc's permanent key, closes its sessions so each binds a new key, and runs the call once more (one 406 is often a false alarm after a reconnect race; journal 0259); the same answer on the newly bound key, or one without pfs, ends the login: from the home dc like a 401 with every key dropped, from another dc that key goes and the call runs once more. a main session never sends calls over two connections at once (journal 0258). one main session per permanent key and dc in the process (`MainSessions`: another client's main session is refused with `MainSessionTakenException` while the first's is open, journal 0201); a client with `ClientConfig.receiveUpdates` false sends every main session call in `invokeWithoutUpdates` and never catches up (/api/updates#subscribing-to-updates); file sessions dial only the `media_only` addresses of a dc that has some, in the ip version of the address its main session connected over (the home dc's when it has none), and close once the main session connected over the other ip version; an address the main session only tried does not count (journal 0209). a file session whose dials onto the media address failed or read nothing twice in a row takes the regular addresses of that ip version for the rest of its life, with a temporary key of its own, the media one kept for the next session (journal 0214) |
| updates | `UpdatesManager`: pts, qts and seq checked for every pushed update and every result that moves them (`Updates`, also inside the `messages.chatInviteJoinResultOk` of `messages.importChatInvite` and `channels.joinChannel`, the `messages.invitedUsers` of `messages.addChatUser`, `messages.createChat` and `channels.inviteToChannel` and the `payments.paymentResult` of `payments.sendPaymentForm` and `payments.sendStarsForm`, `messages.affected*`; the `messages.affected*` of `channels.deleteMessages`, `channels.deleteParticipantHistory` and of `messages.readMentions`, `readReactions`, `unpinAllMessages`, `deleteTopicHistory`, `readPollVotes` on a channel move that channel's box); `updateShortMessage` / `updateShortChatMessage` naming a user or chat not seen with an update or result nor kept with its full access hash by the `PeerCache` started with the manager (sender, chat, forward source, via bot, users mentioned by name) is incomplete and fetched with `updates.getDifference` instead (/api/updates#recovering-gaps); `updatePtsChanged` -> `updates.getState` (/constructor/updatePtsChanged); duplicates dropped, gaps wait 1 s, then `updates.getDifference` (`pts_total_limit` from the app, slices repeated, `differenceTooLong` -> `Resync`, one right after another waiting 1 s doubling to 60 s before the next request) or `updates.getChannelDifference` per channel (`final` loop, `channelDifferenceTooLong` -> `ChannelResync`; `PERSISTENT_TIMESTAMP_INVALID` forgets that channel's pts -> `ChannelResync`; `updateChannelTooLong` of a channel without a pts is a `ChannelResync` (the app reloads the dialog and gives its pts with `rememberChannel`; the update's pts is telegram's current one, a difference from it would skip the backlog), of a known one fetches it, and is passed on to the app when that is impossible (from a difference) or always (pushed); a 400, 403 or 406 stops following the channel; other failures, `PERSISTENT_TIMESTAMP_OUTDATED` included, retry that channel with its own backoff (1 s doubling to 60 s) behind the others, while the common box goes on); catch up on start, on `new_session_created` and on `updatesTooLong`; every 5 min plus a random 0 to 60 s (`stateCheckMillis` plus a fifth of it) while logged in and connected `updates.getState`, and `updates.getDifference` only when its pts, qts or seq is ahead of the local state, which the answer itself never moves (/api/updates); open channels polled again `timeout` seconds after the final answer, 1 s without one, at most the first 10 opened, and only once their pts and access hash are known (/api/updates#subscribing-to-updates-of-channels-supergroups) |
| qr login | `qrLogin`: `auth.exportLoginToken`, the token as `tg://login?token=<base64url>`, renewed at `expires` or when `updateLoginToken` arrives; `auth.loginTokenMigrateTo` moves the home dc and calls `auth.importLoginToken` there; `auth.loginTokenSuccess` records the authorization like `auth.signIn` (/api/qr-login) |
| 2fa | `SESSION_PASSWORD_NEEDED` -> `account.getPassword`, srp 6a with pbkdf2-hmac-sha512 (100000 rounds), `auth.checkPassword`; p and g checked like dh params, `srp_B` in (0, p), `A` and `srp_B - k*v` in the 2^1984 range; `SRP_ID_INVALID` retried once (/api/srp) |
| push | `registerPushDevice`: `account.registerDevice` (token type 2, `app_sandbox` false, a 256 byte `secret` kept in `StoredSession.pushSecret`), `unregisterPushDevice`: `account.unregisterDevice`; `PushNotification.decrypt`: base64url `p` = `auth_key_id` (of the secret) + `msg_key` + aes-256-ige data with the mtproto 2.0 keys for x = 8, `msg_key` checked in constant time, int32 le length + json + 12 to 1024 bytes of padding (/api/push-updates#notification-encryption) |
| deep links | `parseTelegramLink`: `tg:` / `tg://` and `t.me`, `telegram.me`, `telegram.dog` with or without `http(s)://`; `<username>.t.me` read as `t.me/<username>/` unless the name is a single letter, `www` or reserved (`addemoji` ... `z`); the fragment ignored; `t.me/<username>?...` and `tg://resolve?domain=` share the parameters (`post`, `story`, `album`, `collection`, `appname`, `startapp`, `attach`, `startattach`, `game`, `ref`, video chats, `boost`, `direct`, else `text`, `profile`, `start`, `startgroup`, `startchannel` with `admin`); `t.me/+<digits>` is a phone, any other `+<hash>` an invite; message `t` as `123`, `10:23` or `1h23m10s`, a non-positive `task` rejects the link, `option` kept only as valid base64url utf-8; `start` and `startgroup` over 64 base64url characters dropped; ids, emoji and time links and unknown `tg:` types are null (help.getDeepLinkInfo is left to the app) (/api/links) |
