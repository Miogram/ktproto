# testing

how to run every test suite and what each one covers

all commands are run from the repository root. on a memory constrained machine wrap them in
`systemd-run --user --scope -q -p MemoryMax=6G -p MemorySwapMax=2G`

## everything at once

```
scripts/check-all.sh                  # all checks, integration tests if credentials are set
scripts/check-all.sh --no-integration
```

runs build-logic tests, `./gradlew build` (unit and fake server tests of every module, android
unit tests, lint-free compilation with warnings as errors, `animalsnifferMain` of every published jvm module
against android api 31, journal 0233), the aggregated coverage report and
its 80 % line and 72 % branch bounds, the r8 probe and tree-shaking report, the integration tests, and prints the
coverage and test summaries. ci (`.github/workflows/ci.yml`) runs the same script

## schema check

`.github/workflows/schema.yml` runs every monday (and on demand): it downloads the schemas with
`scripts/update-schema.py --source-file schema/source.txt` (core.telegram.org, or the pinned url
in `schema/source.txt`) and fails when `schema/` changed; it also fails when core.telegram.org
publishes a layer newer than `schema/api.tl` and warns when it publishes the pinned one. run the
same locally: `scripts/update-schema.py --source-file schema/source.txt && git diff --stat -- schema/`
and `scripts/update-schema.py --official-layer`

## published artifacts

```
scripts/check-published.sh
```

publishes every `ktproto-*` module and the bom to maven local, then builds and runs
`samples/maven-consumer`, a separate gradle build that resolves ktproto from maven local only
(through `ktproto-bom`), logs in on `FakeCluster` and prints `consumer ok: dc 2, user <id>`

## documentation samples

```
./gradlew :docs-samples:testDebugUnitTest
./gradlew docs
```

`docs-samples` holds the code the guides import (`// #region` snippets); its tests run the getting
started, files, secret chat and testing samples against `FakeCluster`, so a guide's code that stops
working fails `./gradlew build`. `./gradlew docs` renders the site (vitepress, node 20 or newer) with
the dokka api reference into `build/docs-site`

## coverage

```
./gradlew :koverXmlReport :koverHtmlReport :koverVerify
scripts/coverage-summary.py
```

the html report is in `build/reports/kover/html`. generated schema code and the test fixtures
are excluded; the generated classes are covered by the round-trip tests of every constructor

## unit tests

```
./gradlew test
```

runs the JUnit Platform tests of every module. results are written to
`<module>/build/test-results/test/` and `<module>/build/reports/tests/test/index.html`

### ktproto-core

`./gradlew :ktproto-core:test`

- `TlCodecTest`: primitive round trips, little-endian layout, string/bytes length boundaries
  (0, 253, 254, 65536, ...), zero padding, vectors, `Bool`, truncated input rejection, and a
  golden test that decodes and re-encodes the `resPQ` sample from
  https://core.telegram.org/mtproto/samples-auth_key
- `GzipTest`: gzip round trip, `gzip_packed` unwrapping, size limit, trailing byte detection, an
  8 mib input that unpacks to 5 bytes allocating less than 4 mib (not four times its length)
- `TlRecoveryTest`: `readRecovering` over a tiny hand-written schema: strict outside of it, an
  element replaced before the next one, a last element ending at the limit or at the next
  vector, the first error when no end decodes, no recovery outside recoverable vectors; two vectors
  of half the element cap less their own count read and a third, empty one fails (journal 0192)
- `TlVectorBoundsTest` (journal 0148): a 16 mib frame announcing 16777212 longs and a count of a
  quarter of the bytes with a bad third element each allocate under 1 mib (the thread's
  allocation counter) before `TlDecodeException`, recoverable vectors too; long vectors still
  decode; 524289 empty vectors in one fail, 200000 ints still read (journal 0192)
- `TlFormatTest`: byte previews, `tlHidden` (`<hidden>`, `null` for an absent value) and
  `tlMaskPhone` (first digits and the last two, short numbers masked whole)
- `KtprotoVersionTest`: `KtprotoVersion.VERSION` is `version` of `gradle.properties` (read
  from the file), `NAME` is `VERSION`, commit and `-dirty` as the fields say

### build-logic (TL parser and generator, version source)

`./gradlew -p build-logic test`

- `TlParserTest`: flags, conditional fields, namespaces, high constructor numbers, generics,
  bare types, built-in skipping, sections and the layer header; the committed `schema/*.tl` parse
  (journal 0193)
- `KotlinGeneratorTest`: generated layout, namespaces, generic functions, transitive skipping of
  `Object`, keyword escaping, clash detection, sample coverage, the `Undecodable` stand-in of a
  recoverable type (fixed offsets of `id` and `out`) and `followedByVector` of its vector fields,
  secret fields marked hidden and phones masked in the field table (`tlFields`) that the shared `toString` reads, file
  keys and ivs of secret media hidden while `key:string` stays visible; invite hashes and links,
  payloads, match codes, the beginning of a login word and every name ending in `slug` (journal 0190);
  a schema line with `*/`, a backtick, quotes or `$` refused by the generator itself (journal 0193);
  a lone constructor outside its type's namespace generated in its own package, a sealed type spread over
  namespaces refused (journal 0238); an earlier layer's form of a constructor (`schema/legacy.tl`) decoded by its type's
  and its own decoder, one whose bytes the current constructor reads otherwise (a field without a flag missing, another
  type or order, a bit an old field sets for a skipped one, another result, an unknown name, a current id) refused (journal 0253);
  each class's one superclass: `TlCombinator` for a lone constructor, the sealed class of its type, `TlMethod<R>` of a
  method, generic ones included (journal 0266)
- `VersionSourceTest`: names with and without a commit and the dirty mark, the generated
  `KtprotoVersion` source with and without git

### test summary

`scripts/test-summary.py` prints tests/skipped/failed per module from the JUnit XML files and
exits with status 1 if anything failed

### ktproto-mtproto

`./gradlew :ktproto-mtproto:test`

- `GeneratedRoundTripTest`: round trip of a minimal and a full sample of every generated
  constructor and function
- `AuthKeySampleGoldenTest`: byte-for-byte comparison with the handshake dumps on
  https://core.telegram.org/mtproto/samples-auth_key
- `HiddenFieldsTest`: `toString` of `resPQ`, the dh inner data, `future_salt` and
  `bind_auth_key_inner` shows no nonce, dh value, salt, key id or session id

### ktproto-api

`./gradlew :ktproto-api:test`

- `GeneratedRoundTripTest`: 4303 samples, every API constructor and non-generic function
- `GeneratedMembersTest` (journal 0265): `toString` of 17 values (nested, vectors of objects and of bytes, bytes longer
  than the preview, empty bytes and vectors, flags, nulls, doubles, a generic wrapper, fieldless objects, hidden fields
  and a masked phone) as the classes printed them before the shared `toString`; equal values equal and hash alike,
  bytes and `Vector<bytes>` by content, any field or another constructor with the same fields tells values apart,
  doubles compare as numbers (`0.0` is `-0.0`, `NaN` is not itself)
- `InferredTypesTest` (journal 0266): a function returning one of two constructors of a type, or one of two methods
  of a result, without a declared type is inferred as that type (`TypePageListOrderedItem`, `TypeInputPeer`, an object
  among them) or a `TlFunction` of that result; it does not compile otherwise
- `TlCombinatorTest` (ktproto-core, journal 0267): two constructors that are instances of one class, as r8's class merging
  makes them, are not equal when fieldless or when their fields are equal; the same constructor with the same fields is
- `ApiSchemaTest`: layer constant, generic wrappers, flags, shared flag bits, `Bool` and vector
  results, decoder dispatch, `toString`
- `LegacyConstructorTest`: bytes of layers 225 to 229 decode as layer 236's constructors: a hand-built
  `messageReplyHeader#1b97dd66` (reply id, quote) by `TypeMessageReplyHeader` and `MessageReplyHeader`, written back
  with the current id; a `message` and a `messages.sendMessage` whose reply is of that layer equal the ones they were
  made from; an id no layer listed has still fails (journal 0253)
- `SchemaWireFormatTest`: 8234 layouts of every API constructor and non-generic function: bytes
  written from its `schema/api.tl` line by a schema reader of the test's own (no optional field, each
  flag bit alone, every optional field) decode with the generated decoder and encode back to the
  same bytes; a field in the wrong order, under the wrong flag or bit, or of the wrong type fails,
  which the round trip through the generated code alone cannot show (journal 0247)
- `StoriesDecodeTest`: `stories.allStories` with every layer 236 field (each story item kind, the
  forward header, every media area, privacy rules, views with reactions, albums, music, the stealth
  mode) written by hand from the schema lines and by the encoder: the same bytes, decoded to the
  same value; with layer 229's number of `channel` (`0xd49f34c6`) it fails at its first channel
  with the error a phone reported (journal 0247)
- `UnknownConstructorTest`: crafted history pages and update batches with a constructor no layer
  has (`0x0badc0de` in place of `messageMediaContact`, `message`, `updateDeleteMessages`,
  `userEmpty`): strict decoding fails naming it; `readRecovering` keeps every other message
  equal, the bad one is `TypeMessage.Undecodable` with its id and `out` and the page serializes
  back to the same bytes, for a middle, a last and three bad messages; an unknown message
  constructor gives no id; updates lose only the bad update (a message outside a vector takes its
  update along); an unknown user still fails the page
- `HiddenFieldsTest`: `toString` hides the api hash, login codes and their hash, srp `A` and
  `M1`, login, bot, fcm and logout tokens, the push secret, file bytes, exported authorizations,
  file references and access hashes, the 2fa hint and email patterns, invite links, urls, ips of
  sessions and message texts, and masks phone numbers
- `HiddenFieldsTest.temporaryPasswordsPaymentDataEmailPatternsAndIntegrityNoncesAreHidden`
  (journal 0151): `tmp_password`, `DataJSON.data`, `email_pattern` and `play_integrity_nonce`;
  `first_name` and `last_name` of a contact hidden too
- `HiddenFieldsTest.matchCodesLoginWordsCredentialPayloadsAndSlugsAreHidden` (journal 0190): url login
  match codes, `SentCodeTypeSmsWord.beginning`, `FirebasePnvIntent.digitalCredentialPayload` and an
  invoice slug
- `NestingDepthTest`: `textBold` nested up to `MAX_TL_NESTING` decodes, one level more and a
  million levels (4 mb) fail with `TlDecodeException` instead of a `StackOverflowError`, two
  values near the limit side by side both decode, a nested `jsonArray` and a `pageBlockParagraph`
  around deep text fail the same way

### ktproto-secret

`./gradlew :ktproto-secret:test`

- `GeneratedRoundTripTest`: a minimal and a full sample of every end-to-end constructor
- `SecretSchemaTest`: layer 144, the bytes of `decryptedMessageActionNotifyLayer` and of the head of
  a `decryptedMessageLayer`, old service constructors still decode, file keys and ivs hidden in
  `toString`
- `SecretHiddenFieldsTest` (journal 0151): captions, thumbnails, file names, audio titles,
  performers and waveforms, contact names, coordinates, venue titles, addresses and ids hidden in
  `toString`, the phone masked

### ktproto-crypto

`./gradlew :ktproto-crypto:test`; `cargo test` in `ktproto-crypto/src/main/rust` for the rust crate

every `Test` task of the convention plugins depends on `:ktproto-crypto:cargoHost`, which builds the native library
for the machine the tests run on (`ktproto-crypto/build/rustHost`), and names it with `-Dktproto.native.library`
(journal 0262)

- rust unit tests (`cargo test`, journal 0262): the aes-128-ige vectors of openssl's igetest, out-of-place ige
  decryption in two calls equal to in place, partial blocks and bad key lengths refused; the nist aes-256-ctr vector
  streamed in pieces of 5, 16 and 11 bytes from a misaligned state; the mtproto 2.0 key derivation vectors of the
  published auth key; sealed messages of 0 bytes to 512 kb open in both directions and with a header of 28 or 0 bytes,
  never with the other direction's keys; a flipped bit of `msg_key`, the body or the padding refused; a length that
  leaves more than 1024 bytes of padding or (with whole words) is not a multiple of 4 refused; the quick ack token

- `AuthKeySampleCryptoTest`: replays every crypto step of the official auth key sample
  (tmp key/iv, answer decryption, client data encryption, g_b, auth_key, new_nonce_hash1, pq)
- `PrimitivesTest`: AES-IGE OpenSSL vectors, aes-256-ige of 64 bytes, 16 kb and 512 kb against the output of the
  kotlin aes-ige the library had before its native crypto (journal 0262), AES-CTR NIST vector and streaming, 200 000
  bytes streamed in random pieces up to 5000 bytes equal to one call (journal 0262), `MessageCipher` round trips at 1
  kb, 16 kb and 512 kb with the header and token back, the other direction and a tampered `msg_key` refused with the
  header left untouched (journal 0262), SHA vectors,
  pq factorization (a prime and a number rho cannot split within its step limit refused at once),
  overflow-safe mulmod, mulmod against `BigInteger` for edge and random operands and moduli below 2^63 and pinned factors
  of known pq values, squares and numbers of three and more primes (journal 0263), DH parameter and range checks, production key
  fingerprint, RSA_PAD round trip with a generated key and tamper detection, MTProto 2.0 key
  derivation vectors (the msg_key `MessageCipher.seal` writes, and its ciphertext opened with the published aes_key and
  aes_iv, journal 0262), `AuthKey` basics (its `toString` shows no key id)
- `PrimalityTest` (journal 0148): `millerRabin` passes telegram's and rfc 3526's safe primes and
  their halves, classifies 0..200, refuses strong pseudoprimes to the first 4 to 13 prime bases,
  carmichael numbers and products of large primes; `checkDhParams` refuses a prime whose half is
  composite
- `PasswordSrpTest`: 2fa srp against a sample computed with telethon 1.45.0 and checked with
  the server side of the protocol (`src/test/resources/srp-sample.txt`), pbkdf2 against the
  jdk, rejection of a bad g, prime and `srp_B`, the caller's password, salt and `x` intact after
  a check; `newPassword` appends the 32 random bytes to `salt1` (another salt each call), its
  verifier is the one of that salt, a bad g is refused
- `RsaPemTest`: a pkcs#1 key parses, every truncation of it throws `IllegalArgumentException`
- `SecretChatCryptoTest`: end-to-end encryption against a literal second implementation of the
  spec (both directions, 0 to 1000 bytes), the exact bytes the kotlin implementation made for a fixed key, message and
  random in both directions (journal 0262), padding range, round trips, any changed byte, bad padding
  and length with a valid msg_key, fingerprint, visualization, dh agreement and rejected public
  values and primes, the file fingerprint and part-wise aes-ige
- `RecentPrimesTest`: 1000 primes through the cache of checked dh primes leave the last 8, a prime used again outlives an older one

### ktproto-transport

`./gradlew :ktproto-transport:test`

- `TransportCodecTest`: abridged length forms (126/127 words, 3-byte form), quick ack bits, a client's quick ack request read
  on the server's end and the server's token read back for every protocol (journal 0224),
  padded lengths, round trips for every protocol, transport error and quick ack recognition,
  oversized frame rejection, obfuscation init constraints and an obfuscated in-memory pipe in
  both directions with and without an MTProxy secret
- `TcpTransportTest`: real loopback TCP exchange for every protocol, plain and obfuscated,
  connect failure and peer close; against a tarpit (accepts, then neither sends nor reads for
  10 s): a read under `withTimeout(300)` and a write under `withTimeout(1000)` end with the
  timeout within 3 and 4 s, the read leaving the socket closed, and a write with a 500 ms stall
  limit ends with "write stalled" (journal 0147); the default `TransportOptions` open a connection with the 64 bytes of
  transport obfuscation, never the plain `eeeeeeee` tag, and no zero run of the message follows in the clear (journal 0211)
- `ReadGrowingTest`: 100 bytes of a frame announced as 16 mib allocate less than 256 kib (the
  thread's allocation counter) before the end of the stream fails the read; lengths around the
  64 kib start and its doublings arrive whole from a stream giving 4093 bytes a read
- `TcpReadTest` (journal 0263): over loopback, a read cancelled mid header or mid body ends with its timeout and leaves
  the connection closed, a peer closing mid header or mid body ends the read with "connection closed by peer" and the
  `EOFException`, a blocked read ends with `TransportClosedException` when the connection closes, 2000 frames sent
  together arrive whole and in order with `bytesRead` counting them; on a recording socket, bytes already here are read
  on the caller's thread, a read that may block leaves it, and a cancelled caller with its bytes here gets its
  cancellation and the socket closes
- `ProxyTransportTest`: socks5 through `FakeSocks5Proxy` (credentials, address forms), mtproxy
  secrets (hex, base64url, `dd`, `ee`), fake tls signed with the key and a forged answer refused;
  a socks5 and an `ee` proxy that stay silent end `MtProtoTransport.connect` at its 500 ms
  handshake deadline with `TransportClosedException`; a fake tls frame announced as 16 mib with a
  record of 4 bytes allocates less than 256 kib before the end of the stream (journal 0147)
- `WebProxyTest` (journal 0264): the four bridge capability vectors of the relay protocol (root and base path, plain
  and `dd` secrets) and the bridge url, which never carries the secret; addresses canonicalized (lower cased host, an
  internationalized one in ascii, `https://` and a trailing `/` dropped, the path's case kept) and refused (ports,
  user info, queries, single labels, ip addresses as `127.1` or `0x7f.1`, empty and dotted path segments, escapes, a
  path over 128 characters); plain, `dd` and base64url secrets taken, `ee` refused; a `TransportProxy.Web` hides its
  secret
- `WebFramesTest` (journal 0264): the big endian frame layout, a message of six frames in order, and every malformed
  message a `WebProxyProtocolException` (empty, cut header or payload, over 1 mib, an unknown type, a stream id or
  payload its type does not allow, more than 4096 frames)
- `WebProxyTunnelTest` (journal 0264), the relay played frame by frame over a scripted carrier: HELLO, WELCOME, then a
  stream's OPEN and DATA both ways; a write of 4 mib and 100 bytes goes out in 64 DATA of 64 kib and waits for a
  WINDOW of the relay for the rest; reads hand credit back in a WINDOW of 256 kib; DATA past the window, a frame for a
  stream never opened, a frame before WELCOME, BYE and the carrier's failure end the carrier and its streams, while
  DATA, WINDOW and CLOSE for a stream just closed are dropped; a relay CLOSE ends that stream only; PING gets its
  token back; no WELCOME within the startup time fails the start and the next one waits the back-off, the third
  failure in a row says `Failed`; `stop`, another proxy and an idle carrier end it

### ktproto-session

`./gradlew :ktproto-session:test`

- `AuthKeyExchangeGoldenTest`: the client against the server messages of the official sample
  (exact `set_client_DH_params` bytes, auth key and salt); unknown key, wrong nonce, a prime `pq`
  and transport error cases
- `AuthKeyExchangeHostileAnswersTest` (journal 0148): a handshake answer over 4096 bytes, an
  `encrypted_answer` of 16 to 64 bytes and a 12 byte plain message end with
  `AuthKeyExchangeException`; the unknown key error names the count of fingerprints, not them
- `EncryptedMessagesTest`: both directions, padding limits, 1 to 15 bytes after the last block
  dropped only with `paddedTransport` and refused otherwise, a cut block refused, tampering,
  wrong direction, wrong key, msg_id parity; the exact payloads and quick ack tokens the kotlin implementation made for a
  64 byte message in both directions with the published auth key and a counter random, decrypted back to their fields,
  and the sha-256 and token of its 1 kb, 16 kb and 512 kb messages, which come back whole and fail on a flipped
  `msg_key` bit (journal 0262)
- `FakeServerSessionTest`: the session against the fake server over tcp: every transport,
  30 concurrent calls batched in containers and acknowledged, `bad_server_salt`, bad msg 16 and
  32, bad msg 17 from a clock 2 minutes fast (one new session, no loop; none at all after a key
  exchange that took the server time; `timeOffsetMillis` then 2 minutes behind, from the server's msg_id, journal 0270),
  `msgs_state_info` and `msg_resend_req` sent once (not
  again after 20 s or a reconnect), four 512 kb file parts re-sent after `reconnectNow` without a
  message over 1 mib (`largestMessageBytes`), a request over the size limit refused unsent, future
  salts fetched again after a `bad_server_salt` (`rotateSalts`) and when fewer than two are left
  (`futureSaltCount = 1`, a minute later), gzip results, containerized answers with acks, rpc errors, a lost answer re-sent after a
  reconnect without executing twice, a late answer to the msg_id a call went out under before a
  `bad_msg_notification` 20 sent it again completing the call (journal 0144), a call answered after 2 s
  without an ack while data keeps arriving never sent again with a 300 ms resend interval (no
  "re-sending", no duplicate on the server, journal 0145), a 256 kb part written at 64 kb/s (4 s, `SlowUplink`) with a 1 s
  answer timeout answered on its one connection without "nothing received", "no data" or "re-sending", four 128 kb parts
  with `maxContainerCallBytes` 64 kb each in a message under 256 kb while ten small calls still share containers
  (journal 0218), `reconnectNow` ending a 60 s backoff at once and replacing a
  connection that stopped answering (the request completes on the new one), pushed updates,
  pings and future salts, close, unknown key (two -404s), a single -404 twice with a decrypted
  answer in between (a new session each time, the key stays; `SessionBehaviour.notFoundOnce`), a
  reconnect reported once with `SessionEvent.Connected` after the ping it sends at once (not the
  first connection, no `NewSession` for the same session; a ping does not move the updates, a
  call does), the default 20 s ping and 35 s disconnect delay, and a connection whose incoming
  data stops without a close (`SilenceableConnection`, test clock) kept 29 s and replaced after
  31 s, an idle session that reads its clock not once in a second of real time (the old tick
  did 4 times) and still sends its acks when the ack delay is over and its ping exactly at the
  ping interval (`TestClock`, which wakes the session's wait when moved), and a result logged
  as `<- result NearestDc` by default and with its fields only with `logRequestBodies`. the
  first call on a connection takes a ping along, so the idle test counts pings from there.
  reconnects (journal 0141, 0224): a call on a connection that went silent takes a ping along and goes out on a second
  connection under its msg_id once the 4 s answer timeout of the test clock is over (not 1 ms before; the copy gets the
  cached answer), a frame still arriving (`SilenceableConnection.arriving`, `Connection.bytesRead`) keeps the connection one
  more timeout, `checkConnection` replaces a connection that died while idle after the answer timeout, a connection that
  worked for over a second is replaced without a 60 s backoff, and `reconnectNow` gives up a connect that never returns.
  four failed dials log their waits as `next connect in 500 ms, attempt 2` up to `next connect in 4 s, attempt 5`, each
  step past the first up to a quarter longer (journal 0195); five connections closed before a byte came back each wait the
  first step (`next connect in 200 ms`, attempts 2 to 6) and the call is answered within 3 s (journal 0210). stalls
  (journal 0224, `PathConnection`: writes return at once and wait while `uplinkHeld`, reads come `late` on the test clock
  or never while `silent`): an uplink stall while pushes keep coming moves the call to a second connection at the 4 s
  timeout, and the main session closes the first once the second answered; with `rejectParallelMainSessions` a call made
  while the second connection had not answered yet waits for that instead of going over it beside the first, and the fake
  ends no login (journal 0258); a call the fake holds keeps the next call's ping unanswered on that connection, the main
  session switches to a second one and closes the first, and the held call's answer, let go with no clock moving, comes
  on the second at once (`answer delivered on another connection of the session`, journal 0260); an answer to a call
  written before the probe, coming after it, holds the stall
  seen only one recheck longer: 5 s, not 8 s (journal 0257); with no uplink at all the connection that receives is never closed in 60 s of the
  test clock (at most one beside it) and the call is answered once the uplink is back; a slow but live connection is
  closed once the second answered, its 20 kb part goes again there and the server runs it once (journal 0258); after one answer of 10 s the
  next silent connection is left within 16 s; a path that never answers keeps each connection 4, 6, 8 … 16 s and the main
  session dials again after the fixed first step, a file session (`fileSession`) after 100, 200, 400, 800 ms; quick acks:
  a part the server confirmed is not sent again after the connection drops (its answer comes on the next one, `answer
  delivered on a later connection`), one it did not confirm (`quickAcks = false`) is (the test waits for the server's
  `duplicate request, cached answer`: the held answer goes out ahead of the copy, journal 0231), and a call answered 45 s
  late on a live connection goes out once; a call the server confirmed on a connection that ended and answers late is asked about
  (`msgs_state_req`) and not sent again, one it confirmed and lost (`forgetNextRpc`) goes again once it says state 2,
  one whose answer was lost (`loseNextAnswer`) is answered within 5 s of a reconnect (state 4 +32 +64, sent again
  under its msg_id) instead of after `resendAfterMillis`;
  after a stall a 32 kb part the server did not confirm waits while three new file session connections take a ping
  each (under 4 kb written on them), and goes once on the one that answers
- `RequestNameTest`: request names without fields, wrappers unwrapped, a `query` field of a
  normal function not followed, only the wrapper classes followed (`InvokeWebViewCustomMethod`
  with a `query=` in its json named alone, journal 0149); results as their constructor, a
  vector's size, a bool or a class name, never a field
- `MovedCallAnswerTest`: a call on a connection whose downlink stalls (the server got it and answered), with the
  session's one thread held while the second connection's pong and then the first connection's quick ack and answer come:
  the main session closes the first once the second answered, the call completes, no `rpc_result for unknown request`,
  and the server ran it once (journals 0255, 0258)
- `OnPathAttacksTest` (journal 0149): what someone on the network path does with captured,
  withheld or junk frames, through `PathConnection` (records the server's frames, drops them,
  injects its own): a replayed packet neither acknowledged again nor keeping a black-holed
  connection past 30 s of the test clock, nor a call past its 4 s answer timeout (quick ack tokens pass through); a junk frame and
  -404 after every temporary key exchange backing off to the cap (gaps of at least 750 ms with an
  800 ms cap); 400 frames of 64 kib
  against an actor held at the first one read only as far as the 8 mib queue; a
  `bad_msg_notification` 16 or 17 about no waiting message, 400 s old or new, moving neither the
  clock nor the session
- `MessageIdsTest`: msg_id rules, clock going backwards, fraction encoding, time sync, ids of a
  new session after the offset moved back, seq_no
  rules, plain message codec (golden bytes of step 1), RPC error classification, handshake DC
  ids, built-in key fingerprints
- `HostileMessagesTest`: what a server holding the key could send, through
  `FakeTelegramServer.pushRaw`: 100000 nested containers (2.4 mb) and a container in a container
  discarded, gzip in gzip discarded while gzip around a container and a container around gzip
  still arrive, and the session answering calls afterwards; a `pong` and `future_salts` naming
  a pending `help.getNearestDc` (sent by a fake handler through `FakeCall.messageId`) ignored, the
  call returning its own result and no salts stored; a message 400 s old ignored while one
  200 s old arrives; a message 120 s in the future taken once (its replay dropped), the client's
  ids following it until `bad_msg_notification` 17 sets the clock back; a device clock jumping
  10 minutes ahead after the key exchange: a server message ignored, the
  `bad_msg_notification` 17 for the next call taken, the clock set back and the call answered
- `SessionCloseTest`: closing a session while its connection loop is busy, against fake
  connections: 600 sessions whose loop reports the connection the shutdown closed 0 to 4 µs
  after the close (before the event channel closes, between that and the cancellation of the
  scope, after both) let no exception reach the uncaught exception handler; a session closed
  while its one thread is held, before the reader of its new connection ran, still reads that
  connection to its end (journal 0231); with reads and a
  connect that cancellation does not end, like those of a socket, a connection whose connect
  ends after `close` is closed, and `close` during a temporary key exchange closes its
  connection, fails the pending call with `SessionClosedException` and leaves the state `Closed`;
  against the fake server with the session's coroutines on one thread, a connection whose connect
  returned just as the session closed (the shutdown runs before the loop takes it) is closed: the
  fake has no connection open and the pending call fails with `SessionClosedException` (journal 0220)
- `TemporaryKeysTest`: pfs against the fake server: calls run on a bound temporary key and
  count as the permanent key, the binding goes first and initConnection follows once; a
  temporary key the server forgot is replaced and initConnection sent again without touching the
  permanent key; renewal with a test clock: idle at 23.5 of 24 hours, 40 calls running while the
  next key is made on a second connection (all answered, none run twice, two bindings, the
  session never leaves `Connected`), and forced at expiry with a call in flight; `ENCRYPTED_MESSAGE_INVALID` for a new permanent key bound again, for an old one
  fatal (`AuthKeyUnknownException`); no `SaltsChanged` for temporary keys; the move to a key made
  ahead reported once with `Connected` after its binding, its new session not reported again,
  and neither the key exchange nor the binding on the new connection moving the updates; a session that moves from
  the media address (a key of its own) to the regular one goes on with the key the main session bound there
  (`TemporaryKeys.boundKey`): no third key exchange, initConnection again on it, both sessions' calls answered (journal 0226);
  four calls sent together each carry initConnection, none in `invokeWithLayer` alone, and a call after an answer goes
  without a wrapper (journals 0247, 0252); a call answered `CONNECTION_LAYER_INVALID` goes once more with
  initConnection and the caller sees its answer, a second such answer reaches the caller (journal 0252)

### ktproto-testing (fake server)

`./gradlew :ktproto-testing:test`

the secret chat side of the fake (`FakeSecretChats`, `FakeSecretPeer`) is exercised by the
`ktproto-client` secret chat tests: two real clients through it, and one client against the
simulated peer

- `FakeServerHandshakeTest`: full handshake over loopback TCP for every transport, plain and
  obfuscated; `dh_gen_retry`; `-444` on a wrong DC id
- `SessionBehaviour.notFoundOnce` answers the next encrypted message with -404 although the key
  is known, as telegram does for incorrect fields
- `FakeTelegramServer.openConnections()` and `openMediaConnections()` count the client
  connections open now, `connectionsAccepted()` (and `FakeCluster.connectionsAccepted()` over
  all dcs) every one accepted so far, also the ones that closed again, so a test can say that
  nothing connected; `updatesConnections()` those updates go to: `push` sends, like telegram,
  per auth key only to the connection that last carried an api call other than file transfers
  and `invokeWithoutUpdates` (https://core.telegram.org/api/updates#subscribing-to-updates);
  pings and `auth.bindTempAuthKey` do not count, and a closed one loses the update
- `FakePush.registerErrors` queues errors for the next `account.registerDevice` calls (one each, before a device is registered)
- `FakeTelegramServer.pushRaw(body, messageId, contentRelated)` sends serialized bytes as they
  are to every encrypted session, with a chosen msg_id when given: messages telegram would not
  send, for the checks of the client
- `FakeTelegramServer.moveMediaAddress` moves the media address; file calls over the old one
  get `MTPROTO_CLUSTER_INVALID`. `configSeconds` sets the lifetime of `help.getConfig`
  and `webfileDcId` its `webfile_dc_id` (4 by default), the dc of `upload.getWebFile`
- `FakeTelegramServer.floodHandshakes` answers the next n `req_pq_multi` with transport error
  -429 and closes the connection
- `FakeTelegramServer.rotateSalts` changes the salt of every key like the 30 minute rotation;
  `SessionBehaviour.futureSaltCount` caps the salts `get_future_salts` returns
- the fake server records the largest client message it decrypted (`largestMessageBytes`)
- the fake server logs `msgs_state_info` and answers `msg_resend_req` with `msgs_state_info`
  (it keeps no sent messages); `FakeTelegramServer.pushService` sends service messages such as
  `msgs_state_req` or `msg_detailed_info`
- the fake server answers bad msg 17 to an encrypted message whose msg_id is more than 30 s
  ahead of its clock and 16 to one more than 300 s behind, like telegram
- `FakeServerBindingTest`: `auth.bindTempAuthKey` with hand-made messages: a bound key acts for
  its permanent key, `AUTH_KEY_PERM_EMPTY` before binding, `TEMP_AUTH_KEY_ALREADY_BOUND`,
  `ENCRYPTED_MESSAGE_INVALID` for a wrong msg_id, nonce, session, temporary key, `expires_at`,
  permanent key or `msg_key`, `EXPIRES_AT_INVALID`, `TEMP_AUTH_KEY_EMPTY` for a permanent key,
  -404 for a forgotten temporary key; `CONNECTION_LAYER_INVALID` for a call in `invokeWithLayer` alone before the
  session's initConnection, which counts once the payload carrying it was handled (telegram runs a payload's messages in
  parallel), the same call answered after it (journal 0252)
- `FakeUpdatesTest`: the update boxes of `FakeCluster.updates` called without a client:
  `updates.getState`, a difference with messages and other updates (a deletion, an edit from
  `editMessage`), slices, `differenceTooLong`, channel differences, `channelDifferenceTooLong`, a
  wrong access hash, and joins: `channels.joinChannel` and `messages.importChatInvite`
  (`invites`) answering `messages.chatInviteJoinResultOk` with `updateChannel`, their errors, and
  `messages.chatInviteJoinResultWebView` for a channel with a guard bot (`joinGuards`), and an
  own message of another fake (`sent`) taking the next pts and listed by the difference

### ktproto-client

`./gradlew :ktproto-client:test`

- the ends of a download's waits (journal 0268): `DownloadTest.aPartWhoseAnswerNeverComesIsAskedAgain`, the server holds
  the first ask of a part for good and the download still ends, the part asked again after its deadline (1 s in the
  test); `ParallelSessionsTest.fileSessionsDialOnceTheirWaitForASilentMainSessionIsOver`, the main address of dc 2
  black-holed for the rest of the test, the file sessions wait 2 s (the test's limit) for the main session, log that
  the wait ran out and download over the media address
- `DialerTest` on the virtual clock (journal 0141): a black-holed ipv4 address (5 s connect
  timeout) does not hold up ipv6, which connects 250 + 50 ms after the start; a failed address
  starts the next at once and the one that worked goes first next time; of two connections the
  slower is never used (closed); every address failing fails the dial; a dial given up while the
  connection that won waits for the other attempt to end closes it, and against the fake server a
  connection that opens as its session closes, the dial given up before the race took it, is
  closed (journal 0220); of three addresses, the first connecting at 500 ms, just as the wait after
  the second (started at 250 ms) ends, wins at 500 ms, where the dial hung for good once the other
  two had failed (journal 0221); a connection that read nothing after a 128 kb write keeps its address first, and a media
  route ends three such connections in a row without falling back, then a fourth that read nothing after a small write
  moves it (journal 0226)
- `ParallelSessionsTest` (journals 0199, 0201, 0209): with `SessionBehaviour.rejectParallelMainSessions` (the fake ends a key's
  authorization with `406 AUTH_KEY_DUPLICATED` when its api calls come over a second non-media connection while the first
  is open), a second client on one storage is refused with `MainSessionTakenException` (dc 2) while the first keeps its
  connection and gets no 406, and goes on once the first is closed; a client with `receiveUpdates` false never becomes
  the fake's updates connection (`updatesConnections()` 0, before and after its connection was dropped), emits no
  `UpdatesGap` and refuses an `UpdatesManager`; behind a `LatencyProxy` per address (ipv4
  accepting and closing at once, like a vpn without a route) the main session is on ipv6 and the file sessions of a
  download on the ipv6 media address; ipv6 closed and ipv4 working, the main session moves and the next download's file
  sessions are on the ipv4 media address; no file session ever dials the media address of the other ip version
  (`LatencyProxy.accepted`), and the ones on ipv6 close as the main connection opens over ipv4, before anything goes out
  on it (the client's log), their links ending after it. with the ipv6 addresses on closed ports (a vpn without an ipv6 route): a main session
  whose connection ended silently dials the ipv6 address first and connects over ipv4, and the file sessions on the
  ipv4 media address stay open (`LatencyProxy.accepted` unchanged, `dropLinks`); through a `FakeSocks5Proxy` whose
  ipv4 connects take 600 ms (`connectDelayMillis`), so the ipv6 address is started and fails before ipv4 connects, a
  download still comes over the ipv4 media address. while every connection to dc 2's regular address is taken and lets
  nothing through (`LatencyProxy.blackholeNew`, a 1 s answer timeout) a download's file sessions never dial the media
  address (once "a file session of dc 2 waits for it before dialing" is logged, `accepted` stays 0 for 3 s); once the main session
  gets an answer again the call and the download complete (journal 0216). a download over sessions of its own is no `UpdatesGap`, a
  main connection dropped after it is (journal 0272)
- `ReconnectTimingTest` over `LatencyProxy` (a tcp proxy adding 50 ms each way, its connects
  local, `blackhole` lets nothing through without closing) with the default `SessionConfig`,
  printing `reconnect timing:` lines into the test's system out and asserting the way back each took, not its time: a
  resume after `disconnect` catches up a missed message with one `updates.getDifference` and no other call, key
  exchange, binding or `bad_server_salt` before it; a dropped connection and a network change (`reconnectNow` over
  black-holed connections, "reconnecting now") dial again without a back-off (no "next connect in"); a call on a
  black-holed connection ends its wait at the answer timeout ("no pong" or "nothing received"), not at the idle rule
  ("no data for")

- `FloodGateTest` with a fake clock: a flood wait closes its method only, the rest counts down
  to open, the longer wait wins, `FLOOD_WAIT_0` closes for a second, `SLOWMODE_WAIT_X` and
  `2FA_CONFIRM_WAIT_X` close nothing
- `UnknownConstructorTest` against `FakeCluster`: a `messages.getHistory` page whose middle
  message has a media constructor of no layer arrives with the other two messages and a
  `TypeMessage.Undecodable` of id 2, the session log naming `0xbadc0de`; a pushed `updates` with
  such a message in `updateNewMessage` reaches `updates()` with that update as
  `TypeUpdate.Undecodable` and the next one intact
- `OlderLayerTest` against `FakeCluster` with an `UpdatesManager`: `channel` with its number before layer 236
  (`0xd49f34c6`) in the answer to a bare `channels.getChannels` makes a new connection, and the call goes once more inside
  `invokeWithLayer(236, initConnection(...))` (the handler sees layer null, then 236) and returns the channel, followed by
  `updates.getDifference`; the same channel in a pushed `updates` makes a new connection with initConnection and a
  `updates.getDifference`; a second such answer within the ten minutes fails with `MtProtoException` and no second
  reconnect (journal 0248)
- `TelegramClientTest` against `FakeCluster` (two fake dcs over tcp): `timeOffsetMillis` 0 before a session and 90 s
  after the handshake and an answer of a home dc whose clock runs 90 s ahead (`FakeTelegramServer.clockOffsetSeconds`),
  kept after a `disconnect` (journal 0270); an idle client leaving `Ready` once the network is cut (`FakeCluster.cut`)
  and not `Ready` again for 3 s of attempts, a call made meanwhile waiting, no connection accepted, and the call answered
  once it is back (`restore`, journal 0271); a logout's `future_auth_token` given back with `auth.sendCode` logging in without
  a code and stored for the next client, an unknown one getting a code (`FakeCluster.futureAuthTokens`, journal 0274); connect and config, a dead first address
  (192.0.2.1) leaving the next one dialed before its 5 s connect timeout ran out (`FakeTelegramServer.acceptTimes`), an
  expiring config (`configSeconds = 1`) fetched again without any call, nothing while
  disconnected, again after the next `connect`, a lifetime of a second to a day whatever `expires`
  says (journal 0191), one
  initConnection per session, a `disconnect` during `connect` failing it with `SessionClosedException`
  while a call made offline waits for the next `connect`, a `disconnect` just after the home session joined the open
  sessions (`sessionOpened`) leaving the closed session neither watched nor followed (journal 0221), and one just after
  a phone migration found dc 1's main session (`newHomeFound`) leaving that closed session not followed (journal 0222),
  phone migration and login, cross-dc file download with exported
  authorization, flood waits (a `FLOOD_WAIT_2` holding back three more calls of the method made while the first waits
  at the gate, all sent 1.9 s or more after it, while another method goes on without a gate wait in the log; a 600 s
  wait failing the next call without sending it; waits over the threshold in total; `SLOWMODE_WAIT_X` to the caller at
  once, no call held back at the gate), restore from a session file, log out, a session ended elsewhere
  (`FakeCluster.revokeAuthorization`: one `AuthorizationChanged(null)`, user gone from the stored
  session, the keys of both dcs dropped, the other dc no longer answering for the old account,
  login again on a new key; with `AUTH_KEY_UNREGISTERED` the home key stays; with `AUTH_KEY_DUPLICATED` on every call
  the login ends after the call's run on a newly bound temporary key, while one 406 alone binds a new temporary key,
  answers the call and keeps the login and the permanent key, journal 0259), `auth.logOut`
  dropping the key of a dc with an import (`FakeCluster` still accepts it there) so another
  account gets its own import, an imported authorization revoked on its dc only (imported again) and
  then everywhere (logged out), rejected key replacement (without pfs), one -404 without pfs keeping the key and the login, a permanent key exchange repeated after two -429s
  (`FakeTelegramServer.floodHandshakes`) and one with an unknown rsa key not repeated,
  typed rpc errors, decoded updates, stored session encoding, updates reaching a logged in client
  without an `UpdatesManager` again after the server dropped its connection and after
  `reconnectNow`, with no call from the app (one `updates.getState` each)
- `TelegramClientTest` home dc and saves (journal 0151): a `NETWORK_MIGRATE_999` fails the call
  and leaves dc 2 home, in memory and in the storage, without `HomeDcChanged`; a migration whose
  new dc answers with an rpc error moves the home dc; after a phone migration the client is ready
  and a push of dc 1 reaches `updates()`; two saves whose first one is slow land in the order of
  their snapshots
- `AtomicFileTest` (journal 0151): session and secret chat files `rw-------`, a created folder
  `rwx------`, a world readable old file and a stale temporary file of the old fixed name replaced by
  an owner-only file, 20 concurrent writes through two writers of one file leave one whole file and
  no temporary file; temporary files a killed process left go on load once a minute old and all with
  a logout, other files of the folder stay (journal 0181)
- `EncryptedUpdateStateStorageTest` (journal 0151): no access hash in the clear, tampering, another
  key and a renamed file load as no state, a plaintext file migrated only with `migratePlaintext`, a
  key store that fails now thrown from `load` with the file kept (journal 0189)
- `PerfectForwardSecrecyTest` against `FakeCluster`: the login belongs to the permanent key and
  survives lost temporary keys, a phone migration and a download on another dc bind keys to that
  dc's permanent key, an unknown permanent key is replaced (`AuthKeyReset`, new login), a key
  created less than 60 s before a restart bound again after `ENCRYPTED_MESSAGE_INVALID`
  (`rejectBindOnce`) with the key and the login kept
- `StoredSaltTest` against `FakeCluster`, whose servers keep one salt per auth key like telegram:
  a restored session sends its first rpc without `bad_server_salt`, a salt rotated while the app
  was closed costs `bad_server_salt` once per message sent with it and is saved, version 1 and
  version 2 session bytes still load, key creation times survive encoding (all without pfs)
- `EncryptedSessionStorageTest`: no plaintext auth key on disk, fresh iv per save, tampering,
  wrong key and a renamed file load as no session, a planted plaintext file loads as no session and
  is migrated only with `migratePlaintext` (journal 0151), concurrent saves; format 2:
  the key provider called once for five saves and once for a new storage's load and save, a flipped
  bit in the wrapped key or an iv loads as no session, a format 1 file opens and is written in format 2;
  a file that can never open is moved aside to `.unreadable` and no new save replaces it, a key
  store that fails now throws from `load` and `update` and leaves the file, and a client whose key
  store fails once while it reads the session fails `connect` instead of making a new key over it
  (journal 0181)
- `PasswordTest`: 2fa login against `FakeCluster(password = ...)`, which verifies the srp proof
  like the server: `SESSION_PASSWORD_NEEDED` (no logout event), hint, wrong password, login,
  account without password
- `ThumbnailsTest`: a 40x24 two-color jpeg written by imageio at quality 0.2, stripped like the
  server does, expanded and decoded again with its size and colors; malformed input rejected
- `WaveformTest`: 1..8 and 31, 0, 31 against hand-packed bytes (bit order and byte boundaries),
  100 random samples round trip in 63 bytes, clamping and empty input
- `LinksTest`: every link form of https://core.telegram.org/api/links in `t.me`, `telegram.me`,
  `telegram.dog`, `<username>.t.me` and `tg:` spelling against its expected `TelegramLink`, unknown
  and malformed links (bad escapes, invalid utf-8, wrong hosts, reserved subdomains, bad ids, missing
  required parameters, links the page says to ignore) as null, and 20000 random strings without an exception
- `SecretsInToStringTest` (journal 0151): `ClientConfig` hides the api hash, `TransportProxy` the
  mtproxy secret and socks5 password, `TelegramLink` login codes, tokens, invite hashes and slugs,
  gift codes, the phone confirmation hash and proxy secrets and passwords; bot and mini app start
  parameters, a channel's access hash in `UpdateState` and the names and texts of a
  `PushNotification` (journal 0183); invoice slugs and the values of passport parameters (journal 0190)
- `QrLoginTest` against `FakeCluster`, whose `acceptLoginToken` plays the scanning phone: a
  token accepted on the same dc, one for an account on another dc (home dc moves, the token is
  imported there), expired tokens replaced, and a cloud password checked after the scan on the
  new dc
- `QrLoginTest.aTokenMovedToADcThatCannotBeReachedLeavesTheHomeDc` (journal 0151): a token
  accepted for an account on a dc without an address fails the flow and leaves dc 2 home and stored;
  `anAccountOnAnotherDcMovesTheHomeDc` also has a push of dc 1 reach `updates()` after the scan
- `UploadTest` against `FakeCluster`, which checks part numbers, sizes, the big file part count
  and the authorization like the server: a 10 part file of 128 kb parts with its md5, an 83 part big file in 6
  parallel workers with equal parts, parts failing once with `500 INTERNAL` retried, a file read
  in place, empty, unauthorized and too big uploads, parts sent over the media address when the
  dc announces one, `-503 Timeout` retried, `FLOOD_PREMIUM_WAIT_1` waited out four times under a
  0 s threshold with one `ClientEvent.PremiumSpeedLimited` for the upload, `FLOOD_WAIT_0` waiting a second, a 406 not retried
  (`FakeCluster.uploadPartErrors` answers queued errors per part), a media address moved under
  an open upload session (`MTPROTO_CLUSTER_INVALID`, one new config, the file completes); the
  upload sessions that stored parts open one media connection each (journal 0196). part sizes grow
  from 128 kb (32 kb on a slow uplink) only past 4000 parts; an `UploadResume` sends only the parts it lacks, under its file
  id (`FakeCluster.uploadPartCalls`), and one that does not fit the file is ignored;
  `aSlowUplinkGetsEveryPartThroughWithoutSendingItOverAndOver`: 768 kb through a `LatencyProxy` whose
  uplink carries 88 kb/s (`upBytesPerSecond`) with a 4 s answer timeout: done within a minute,
  progress at most 128 kb a step, no part stored more than twice and at most twice the file's bytes
  up (`upBytes`) (journal 0218); `anUplinkStallUnderAnUploadKeepsTheFileSessionsOnTheMediaAddress`: a 234 kb photo
  while the media proxy's one uplink stalls 9 s (`oneUplink`, `upStalled`; 1 s answer timeout, the upload sessions keyed
  by a first upload): every file connection stays on the media address, however many the stall ends (journal 0226;
  since 0224 a file session waits on a connection that worked while its part is out, so often none)
- `UploadPaceTest` (journal 0227): every session of dc 2, the main one too, through a `LatencyProxy` whose uplink is one
  queue, first in first out, like a phone vpn's tunnel (`oneUplink`; `upStalled` holds it): a 234 kb photo at 12 kb/s in
  32 kb parts, each stored once and one at a time (`Upload.Progress.inFlight` 0), while a `help.getConfig` every 2 s is
  answered with less than a part and 8 kb up meanwhile; the same photo with a 36 s stall that starts once a third of it
  is up: done, under 6 small parts more up than the file, a read made during the stall answered with less than 3 parts
  up after the stall's end; after a slow photo with the uplink fast again a 4 mb file with
  8 or more parts in flight; a 1.5 mb file at 20 kb/s starting in 128 kb parts starts over after two of them in 32 kb
  parts under a new file id (`Upload.Progress` 0 bytes, part -1). on `Uplink` with a test clock: one 32 kb part at a time
  at 12 kb/s, none while a main call waits and the held one going after it is answered, no hold past 10 s of its wait; a
  part answered in 100 ms after one held 40 s letting 640 kb out, one at a time while struggling. the one uplink counts
  its credit in doubles: `nanoTime` times the rate as a `Long` overflowed on a machine up for more than 5.3 days and the
  tunnel carried nothing (journal 0249)
- `DownloadTest` against `FakeCluster`, which enforces the offset and limit rules of
  `upload.getFile` like the server: `FLOOD_PREMIUM_WAIT_1` on two parts announced once per
  download (`FakeCluster.downloadPartErrors` answers queued errors per offset), a multi-mb file of odd size in 4 parallel parts emitted in
  order while the first part, failing once and held on the server until another part was answered, is retried, the parts
  of a download whose coroutines a dispatcher starts newest first (`NewestFirst`) out in the order of the file, the first
  four of them before the dc's first answer (journal 0256), a part
  answering `-503 Timeout` four times in a row asked
  for again until it comes with every other part fetched once (journal 0144), resume at an unaligned offset and without a size, the
  file moving to another dc mid download (the later parts held on dc 2 until it moved, then all from dc 1), 8 parallel
  parts on a fresh dc with one export and one
  import; the media address used by downloads only, an idle download session closed after
  `fileSessionIdleMillis = 500` (`openMediaConnections`) while the main one stays, and opened
  again by the next download, a media address moved under an open
  download session (`FakeTelegramServer.moveMediaAddress`: `MTPROTO_CLUSTER_INVALID`, one
  `help.getConfig` for 4 parallel parts) and before a new one with an expired config
  (`configSeconds = 1`: fetched again first, no error at all), an
  unreachable media address passed over for the next media one, an ipv4 address falling back to the ipv6 one, a closed first
  ipv4 address falling back to the second one, `tcpo_only` options dropped and duplicates
  removed, the address order; a media address that refuses every connect, or behind a `LatencyProxy` closes every
  connection before a byte comes back (`refuse`), downloads over the regular address, and one that goes dead
  after the first part of a download (the later parts held on the server until then) finishes it there on the regular
  key the main session bound, the
  stored regular and media keys unchanged, and a fall back from a media address behind `refuse` makes no `req_pq_multi`
  and binds no key beside the main session's (journal 0226); a media address whose connections end twice during a
  download, the next one of each session closed at
  once (`refuseNext`) and the one after it answering (`quietLinks`), keeps every file connection (journal 0214),
  an expired file reference refreshed once for all parts, `FILE_REFERENCE_*` errors without a
  working refresh; against the fake cdn dc of `FakeCluster.enableCdn()` (its own rsa key,
  aes-256-ctr parts, master dc hashes and reuploads): a redirected download with and without a
  size, cdn turned off, a reupload, a tampered part rejected and fetched from the master dc, an
  expired file token (the later parts held on the cdn until then, `FakeCdn.heldOffsets`), an idle cdn session closed (one
  per lane, four `new_session_created`) and the next download reconnecting on the same
  key (one `req_pq_multi`), a cdn that stops answering `upload.getCdnFile` after a first download made its key and
  sessions left for the master dc
  after the call deadline (2 s in the test, journal 0147); with two small slots a third file
  waits until the first two are collected, the queues kept per dc and size, a new limit counting
  from the next download that starts or ends; with one slot a `DownloadPriority.High` file gets
  its first part while a normal one is held open and before a normal one waiting, and
  `DownloadQueue` hands slots to high files first, the newest first, the last normal ones that ran
  waiting (journal 0157). a 12 mb file of odd size comes byte for byte, in 128 kb parts first and 512 kb
  and 1 mb parts at offsets of their size once they arrive fast enough, the parts tiling the file once, from four
  sessions (`FakeCluster.downloadSessions`) whose first parts wait on the server until all four are answered at once
  (`maxActiveDownloads`); the same file with a 500, a -503 then `FLOOD_WAIT_1`, the connections dropped while the 3 mb
  part waits on the server and the file reference expired while the 9 mb part does, still assembles byte for byte;
  `DownloadPace` on a fake clock asks for 512 kb
  parts at 1.25 mb/s, 1 mb parts at 2.5 mb/s, 512 kb again at 427 kb/s and 128 kb at 128 kb/s, and
  a big file's pace judged from its first part (1 mb in flight answered in 400 ms: 1 mb parts; in
  10 s: 128 kb; a small file waits for half a second of parts) (journals 0152, 0196); a first part held on the server
  leaves more than 8 later parts answered before it, and the same big file unthrottled through the cdn comes in 1 mb
  parts checked against the master's 128 kb hashes (journal 0196); the whole file
  missing on the cdn costs one reupload for all parts in flight (`FakeCdn.reupload` brings the
  whole file back), a 513 byte `request_token` (`FakeCdn.requestTokenSize`) is refused and the
  part comes from the master dc, and a master dc part longer than its limit or short before the
  known size fails the download (journal 0152)
- downloads within the dc's flood control (journal 0250): with two small slots a third file of 1 mb waits until the first
  two are collected; `DownloadQueue` hands slots to normal files before low ones (fetched ahead), the last low one that
  ran waiting once normal ones come on top, high ones before both; a `FLOOD_WAIT_5` of dc 2's first part holds no part of
  a file from dc 1 (`FakeCluster.extraFiles`, on every dc), which comes in well under 3 s; a 400 kb file comes in one call
  of 512 kb. `FileWindowTest` on a fake clock: a flood wait with ten calls in flight halves the window to five once, the
  other calls on their way and the parts held at the gate during the wait cut no more, it grows by one per window of
  answers to nine, below the ten that flooded, and to the limit a minute later; a later flood cuts it to two; waiting
  parts go high (the newest first), normal, low, each of the others in their order, and the others wait while a high one
  is on its way; low files keep two calls in flight whatever the window; a cancelled waiter hands its turn on. the bytes on
  their way (journal 0254): four parts of 128 kb before the first answer, the fifth waits; a first answer after 1 s takes the
  budget to the least, 256 kb, the next half a second later to 384 kb, which lets the fifth go; so does a first answer to
  the last of the four, which counts the 128 kb that came in that second, not the 512 kb that went out before it (journal
  0256); 128 kb every 32 ms is a
  budget of 6 mb. a picture goes past the 512 kb of a video's part, two pictures of 200 kb within the budget, the newest
  waiting one next, the video's next part only once no picture is on its way
- `TransferSpeedTest` (journal 0196): a 50 mb file down and up through `LatencyProxy` at 250 ms
  each way, half a second per part as on the owner's phone: byte for byte, every part within the
  `upload.getFile` rules, the download with all 8 parts in flight (`FilePart.inFlight`) and 1 mb parts from 8 mb on,
  the upload in 128 kb parts with 63 or more others in flight (`Upload.Progress.inFlight`) over four sessions
  (`FakeCluster.uploadSessions`); unthrottled (`TransferOptions`, journal 0215) the download keeps 16 parts in flight
  over eight sessions, of 1 mb past the first 8 mb (journal 0273). the times are printed (4.4 s down and 3.8 s up, 8.1 s
  and 14.1 s before journal 0196).
  an album behind files fetched ahead (journal 0250): at 200 ms and 4 mbit/s, against a dc that answers `FLOOD_WAIT_2`
  past 8 calls in flight (`FakeCluster.floodGetFileAbove`, counted until the reckoned downlink of
  `downloadBytesPerSecond` delivered the answer, then to every call until the wait is over), five files of 7.2 mb fetched
  ahead and then an album of four sizes (380 kb): with the five low the album's first photo comes within 1.5 s and all
  four within 3 s; with them normal at most a window of flood waits (12)
  pictures behind a big file (journal 0254): at a 100 ms round trip and 2 mbit/s, a 12 mb file downloading for 5 s, then
  four pictures of 80 kb as `DownloadPriority.High`: the first within 2.5 s and all four within 4 s (1.8 s and 2.4 to 2.9 s),
  the first within 3 s with the speed limits off (`TransferOptions.unthrottled`; 2.4 s and 2.9 s, journal 0273); on the code
  before 4.7 s to the first, and none within 20 s unthrottled
- unthrottled transfers (journal 0215): `DownloadTest` asks a 30 mb file with `parallel = 2` in small parts first and in
  1 mb ones past 8 mb, over eight download sessions answered at once once the dc's first answers told its rate (journal
  0254), with more than 8 parts in flight; resumed at 1.5 mb small parts, then 1 mb ones (the fake server refuses a range
  across a 1 mb boundary); without a size 1 mb parts one at a time; switched back, 128 kb parts first again; a
  `DownloadPace` judging each part alone takes 1 mb after 128 kb in 50 ms and keeps it when later parts waited longer, stays
  at 128 kb for parts of 0.6 s whatever else was asked for, and takes 1 mb after half a second of parts 0.3 s away; a file
  fetched ahead asks for 128 kb parts only (journal 0254). `UploadTest` sends 21 parts of 512 kb (only the last shorter)
  over eight upload sessions with `parallel = 1`. `TransferSpeedTest` (journal 0273): over a link of 64 kb/s that a picture
  was measured on, the first part of a 6 mb song is 128 kb and there within 5.5 s (16 s for the 1 mb one of before)
- a stopped download's part (journal 0254): a 400 kb file's one call held on the server, the download cancelled: a 100 kb
  file asked for next has not come after 500 ms, while the held answer is out, and comes within 3 s once it came
- `WebProxyTest` (journal 0264), the tunnel over `FakeWebProxyRelay` and `FakeMtProxy` in front of `FakeCluster`: a
  client logs in and downloads a 4.5 mib file through the relay, every dc connection coming from the mtproxy; a relay
  under a base path with a plain secret; `useProxy` onto the relay and back, `stop` closing the carrier; a capability
  of another secret gets no carrier and no socket opens; a WEB proxy without a tunnel fails instead of opening a
  socket, and `pingProxy` refuses it
- `ProxyTest` over `FakeSocks5Proxy`: a proxy in the config, `useProxy` on and off while
  connected, `pingProxy` through a working and a closed proxy, and through a socks5 and an `ee`
  tarpit that holds the connection until the ping returns: `TransportClosedException` from its 1 s timeout, so a ping
  whose timeout could not fire would never return (journal 0147)
- `UpdatesManagerTest` against `FakeCluster.updates`: an answer's updates before a push behind it while its caller's dispatcher is held (journal 0219), live updates once and in order (short,
  container, a repeated push dropped by pts and seq), a short message from a user never seen
  fetched by `updates.getDifference` with the user and the next one applied as it is,
  `updatePtsChanged` (`FakeUpdates.ptsChanged`) followed by `updates.getState`, a pts gap filled by `updates.getDifference`,
  a seq gap and `updatesTooLong`, rpc results (`updateShortSentMessage`,
  `messages.affectedMessages`) moving pts without a difference, the `updateShortSentMessage` of
  `messages.sendMessage` delivered once as the request's message (chat, sender, text, entities,
  reply, silent; channels left to the pts, mentions by user, the server's entities first) and not
  again by a catch-up, the `affectedMessages` of
  `channels.deleteMessages` moving the channel's pts (the fake answers it), the
  `messages.chatInviteJoinResultOk` of `channels.joinChannel` moving a supergroup's pts with the
  service message of the join, the `payments.paymentResult` of `payments.sendStarsForm` and the
  `messages.invitedUsers` of `messages.addChatUser` delivering their message and moving the common pts without a
  difference (journal 0241), a channel pts the
  fake refuses with `PERSISTENT_TIMESTAMP_INVALID` resetting that channel only (`ChannelResync`,
  one request, no `updates.getState`), a channel failing with `PERSISTENT_TIMESTAMP_OUTDATED` not
  holding back another channel or the common difference and fetched once it recovers, a channel
  refused with a 400 no longer fetched (`FakeUpdates.channelErrors`), `updateChannelTooLong` of a
  channel without a pts, in a difference (at telegram's current pts or without one) and pushed, a
  `ChannelResync` each and no channel difference from the hint, the channel going on from the pts
  `rememberChannel` then gives (`channelTooLong(push = false)`, journal 0202), channel pts with
  `updates.getChannelDifference` after a gap and `updateChannelTooLong`, slices and
  `differenceTooLong` (`Resync`), polling an open channel and stopping after `closeChannel` (a push after the close
  shows it was handled with no poll out), polls a second or more apart without a `timeout` (three in under 6 s,
  `FakeUpdates.channelDifferenceTimes`) and the `timeout` the fake returns apart with one (`channelDifferenceTimeout`),
  `disconnect` closing every connection with a call made meanwhile waiting and nothing fetched until
  `connect`, which fetches the missed message with `updates.getDifference` and answers the call,
  only the first 10 open channels with the eleventh starting when one closes, an open channel
  without a pts polled only once `rememberChannel` gives one, the periodic state check
  (`stateCheckMillis` 1 s: a message the fake did not push found by `updates.getState` and
  fetched with one `updates.getDifference`; 500 ms with nothing missed: three `updates.getState`,
  no difference, the saved state unchanged), a restart that catches up from a state file,
  a stored state the storage fails to read once read again after a second and caught up with
  `updates.getDifference`, not started over with `updates.getState` (journal 0189),
  log out clearing the state, a session ended elsewhere seen by its own `getDifference` (the
  client logs out, the manager clears the state), state encoding, and a check that every update of `schema/api.tl`
  with `pts_count` or `qts` is put into the right box; after the server dropped the connections
  one `updates.getDifference` without a call from the app, and the next push arrives on the new
  connection; with temporary keys the server forgot meanwhile still one (the -404 of the ping,
  then a new key, a new session and one report); `catchingUp` true during a slow
  `updates.getDifference` after a reconnect (`FakeUpdates.differenceDelayMillis`) and false once
  it ends, and never true for channel differences, an open channel's polls and the periodic state
  check, with every answer 300 ms late (`SessionBehaviour.answerDelayMillis`); a `connect` after
  `disconnect` with an unexpired config keeps the bound temporary key (no new key, no binding),
  fetches no `help.getConfig` and catches up with exactly one `updates.getDifference`; the
  protocol log names a supergroup's message, edit (`FakeUpdates.editChannelMessage`) and deletion
  (`deleteChannelMessages`) with the group, ids and pts and the edit pushed again as left out,
  never the text (journal 0194); with every answer 300 ms late `channelsCatchingUp` holds an open
  channel through its first poll and not through the three polls after it, and a closed channel
  through the difference of a gap in it (journal 0197); a durable consumer (`addDurableConsumer`) that never finishes
  writing a message keeps the saved state before it past the save interval and through `close`, and the next manager
  on that storage fetches the message again with one `updates.getDifference` from there; collectors of `events` get each
  batch only after the durable consumer wrote it; a durable consumer that throws stops the saves of that run while
  `events` goes on (journal 0200); the catch up of a start from a saved state asks with `pts_total_limit` 1000 from
  `ptsTotalLimit(true)` and a later gap's difference without one (`FakeUpdates.differenceTotalLimits`, journal 0203); after
  a cold start a short message from user 7, kept by the `PeerCache` file of the run before, is applied without
  `updates.getDifference`, and one mentioning user 9 by name (`FakeUpdates.message(entities = …)`) is fetched with one
  (journal 0204); with the default gap wait the difference that fills a gap comes a second or more after the push that
  showed the gap (`differenceTimes`, journal 0205);
  three `differenceTooLong` in a row (`FakeUpdates.tooLongAnswers`) give three `Resync`, the second request at once (no
  back-off in the log) and the
  next ones 1 s and 2 s later (`FakeUpdates.differenceTimes`, journal 0206); a pushed `updateDcOptions` reaches the app and
  its address replaces dc 2's regular ipv4 address in the stored session, dc 1 keeping its own (journal 0207); the state
  saved stays before the final `updates.difference` while a durable consumer writes its message, and through `close`;
  a `close` while a periodic state check applied a pushed message and a slow channel difference runs saves no state past
  it, the next start fetching it again; own deletes (`messages.deleteMessages`, a test handler) reach a durable consumer
  as `updateDeleteMessages` with the answer's pts and pts_count once each and in pts order, waiting in a gap before them,
  closing one a pushed message waits in (no difference), with pts_count 0 for ids deleted before, never after a state
  that covers them was saved, and none again from a catch up; `channels.deleteMessages` as `updateDeleteChannelMessages`;
  one `ChannelResync` for a channel refused with a 400, for a gap of a channel without an access hash (no channel
  difference, the next post with the channel starting it again), for the channel evicted past 10 000 and for a refused
  pts, and one `Resync` after `updatePtsChanged`; `caughtUp` false for a manager not started, true after the start's
  state, false while the difference of a reconnect runs and true after it, false after a log out (journal 0269)
- `PeerCacheTest` against `FakeCluster.updates`, whose `messages.getDialogs` and
  `messages.getHistory` check access hashes and `inputPeerUserFromMessage` like the server: peers
  from dialogs (by id, username, phone, self), a min user pushed from a supergroup keeping the
  full hash of another and reached through its message while its min hash is rejected, a min user
  only mentioned by name (`messageEntityMentionName`) reached through that message, and
  `photoPeer` (min users by their min hash, full ones by theirs, self, the channel), a restart
  from the peer file (before `connect`), another account on the same file, an encrypted file with
  the right and a wrong key, a key store that fails now failing `start` with the file kept and the
  next `start` loading the peers (journal 0189), log out clearing the peers and their file, and peers learned from
  `UpdatesManager` events (containers, channel posts, a difference), communities and community
  forbidden from `communities.getJoinedCommunities` as `InputChannel`s, and a supergroup joined
  through `messages.importChatInvite` (`messages.chatInviteJoinResultOk`); a format 1 peer file (300 kb under the key itself) read, written again in format 2, the next save without the key
- `PushTest`: a payload encrypted by `encryptPushPayload` (`ktproto-testing`, written from
  /api/push-updates#notification-encryption) decrypted into its typed fields, a payload the kotlin implementation encrypted
  decrypted to its json (journal 0262), a push without a
  `data` object and with `custom` as a json string, a flipped bit in `msg_key` or the
  ciphertext and a cut payload rejected as a `msg_key` mismatch, another secret rejected by its
  `auth_key_id`, length prefixes leaving fewer than 12 or more than 1024 bytes of padding
  rejected; against `FakeCluster.push`: `account.registerDevice` with token type 2, no sandbox and
  a 256 byte secret that is stored with the session, kept by a second registration, `no_muted`
  off by default and sent by the second one with `noMuted = true` (`FakePush.Device.noMuted`), used by a
  restarted client before `connect`, and dropped by `unregisterPushDevice` and by `auth.logOut`;
  401 before the login and `TOKEN_EMPTY`; version 3 session bytes loading without a secret;
  a refused registration (`FakePush.registerErrors`) stores no secret; a client whose only dc 2
  address is dead cannot connect until `applyDcUpdate` adds the live one (kept in the storage
  too), the same on a storage without a client, with an ipv6 address in brackets, a duplicate
  moved to the front and bad addresses refused; `forgetLogin` emits `AuthorizationChanged(null)`
  and leaves no user and no secret in the storage; a dc address applied through a storage while a
  client's storage of the same file saves a newer session leaves the newer one (journal 0181)

### ktproto-client secret chats

`./gradlew :ktproto-client:test --tests 'cn.ellerotta.ktproto.client.secret.*'`

- `SecretChatsTest`: two logged in clients on one `FakeCluster`, each with an `UpdatesManager`
  and `SecretChats`: request and accept agree on fingerprint, visualization and layer 144;
  messages both ways in order with entities, silent and replies, acknowledged with
  `messages.receivedQueue`; decline; discard with history (`ENCRYPTION_DECLINED` afterwards);
  a message lost by the server is asked for with `decryptedMessageActionResend` and the three
  arrive in order; repeated and tampered messages dropped; ttl, read, screenshot, delete, clear
  history, typing and read history; a restart over `FileSecretChatStorage`; messages and a request
  missed while offline come with `updates.getDifference`; a `start` while the key store of
  `EncryptedSecretChatStorage` is busy fails, and the next one has the chat working (journal 0189)
- `SecretFilesTest`: a small and a big file through `sendFile`, the server holding them encrypted,
  download with the media's key, a stored file sent again by id, a wrong key or size refused, parts
  encrypted out of order equal to the whole
- `SecretRekeyTest`: re-keying by one side, by both at once (requests held back by the server and
  resent through the gap), and by itself after 110 messages; both sides end on one key, the
  visualization stays, messages go on both ways
- `FakeSecretPeerTest`: one client against `FakeSecretPeer`: requests both ways, accept and
  decline, text, files and service actions both ways, re-keying started by either side
- `SecretChatsEdgeTest`: older constructors normalized, media and entities for older layers, a bad
  dh prime, an unreadable stored chat, a typing action, a message after the end of a chat
- `SecretChatsLimitsTest` (journal 0150): against a hostile `FakeSecretPeer` (`skip`, `confirms`)
  and fake server (`sendDelayMillis`, `requestAnswerChatId`, `forgeRequest`): 33 messages held
  after a gap nobody fills abort the chat with at most 32 ever stored, a gap over 1000 aborts at
  once; ten resend requests for 40 kept messages answered once while the server takes 100 ms per
  send and another chat goes on both ways while those resends are still going out; 520 messages the peer never confirms leave
  at most 500 kept; a `requestEncryption` answer naming a ready chat refused with the chat
  unchanged; a message whose `onEvent` never returned comes again after a restart, one whose
  `onEvent` threw comes with the next message; a 300 byte `g_a` and a 17th waiting request dropped
- `SecretChatStorageTest`: the stored state round trips, wiping zeroes keys, file storage per
  chat, encrypted storage without keys in the clear, tampered, renamed and foreign files skipped, a
  key store that fails now thrown from `load` with no chat left out (journal 0189)

## integration tests (telegram test servers)

`./gradlew :integration-tests:integrationTest`

not part of `check`. credentials: `TELEGRAM_API_ID` / `TELEGRAM_API_HASH` or `telegram.apiId` /
`telegram.apiHash` in `local.properties` (never committed), handed to the test jvm through its
environment, never as system properties on its command line (journal 0185). tests that need them are skipped
otherwise. see `integration-tests/README.md` for the list; `AuthKeyExchangeIT` needs none (key
exchanges, bindings and the renewal of a temporary key on a second connection)

### ktproto-android

`./gradlew :ktproto-android:testDebugUnitTest`

- `SessionFileTest`: session file layout and name validation, file storage round trip
- `NetworkChangesTest`: when a default network callback means a new network: not the network in
  use when watching starts, not capability updates of the same network, not a network without
  internet, yes after a switch, after a loss and when watching started offline

## tree-shaking proof

```
./gradlew :samples:r8-probe:assembleRelease :samples:r8-probe:assembleDebug
scripts/tree-shaking-report.py
```

fails if r8 keeps classes that the probe does not use (messages, updates, files, config) or
drops the one method it calls; a class r8 merged into another or inlined counts as kept, the mapping names its members
with it
