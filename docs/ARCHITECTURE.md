# architecture

this document describes the module graph, the data flow and the tree-shaking strategy. it is
updated together with every structural change

## module graph

planned layout (see [PLAN.md](PLAN.md)); modules are added milestone by milestone

```
ktproto-core        TL runtime: TlWriter, TlReader, TlObject, TlFunction, TlDecoder  [done]
ktproto-crypto      AES-IGE, AES-CTR, whole messages, PBKDF2 (native), SHA, RSA_PAD, pq factorisation, DH checks, KDF  [done]
ktproto-transport   abridged / intermediate / padded intermediate framing, TCP  [done]
ktproto-mtproto     generated MTProto service schema (handshake + service messages)  [done]
ktproto-api         generated Telegram API schema  [done]
ktproto-secret      generated end-to-end schema of secret chat contents  [done]
ktproto-session     auth key exchange and the encrypted MTProto session  [done]
ktproto-client      TelegramClient: RPC, errors, migration, updates  [done]
ktproto-android     Android library (minSdk 31) bundling the above  [done]
ktproto-testing     in-process fake Telegram server for tests  [handshake done]
```

the protocol modules are plain Kotlin/JVM; only `ktproto-android` is an Android library. see
[ADR 0001](decisions/0001-jvm-modules-with-android-aggregator.md). aes-ige, aes-ctr, the encryption of whole mtproto 2.0
messages and pbkdf2 run in `libktproto`, a rust crate in `ktproto-crypto/src/main/rust` behind `NativeCrypto`;
`ktproto-android` ships it for the four android abis, tests load a host build ([ADR 0008](decisions/0008-native-crypto-android-only.md))

## build structure

- `build-logic/` is an included build that provides convention plugins. every library module
  applies `ktproto.kotlin-library`, which enables explicit API mode, Java 17 bytecode, JUnit
  Platform tests and Kover coverage
- `ktproto.version` (applied by `ktproto-core`) generates `KtprotoVersion` from `version` in
  `gradle.properties` and the git state (`GitCommit`, `GitDirty` value sources, configuration
  cache compatible) into `build/generated/version/kotlin`
- versions live in `gradle/libs.versions.toml`
- `CargoBuildTask` (build-logic, `cn.ellerotta.ktproto.build.rust`) runs cargo on the crate of `libktproto`:
  `:ktproto-crypto:cargoHost` for the machine the tests run on (every `Test` task of the convention plugins depends on
  it and gets `-Dktproto.native.library`), `:ktproto-android:cargoAndroid` for the four abis with the ndk's clang,
  added to the aar's jni libraries. cargo's target directories are under each module's `build/`

## code generation and tree shaking

TL classes are generated at build time from `schema/*.tl` by the `ktproto.tl-schema` plugin
(`build-logic`). the design is recorded in [ADR 0002](decisions/0002-tl-code-generation.md):

- one class per constructor and per function, a sealed class per multi-constructor type;
- decoders are companion objects that only reference the constructors of their own type;
- every function decodes its own result (`TlFunction.decodeResult`);
- every class extends `TlCombinator` (`ktproto-core`), whose one `toString`, `equals` and `hashCode` read the field
  table the class gives (`tlFields`: class and field names, the fields to hide, then the values), so no class carries
  those three methods; it does so through its one superclass, the sealed class of its type or `TlMethod<R>` for a
  method, so a value that is one of several of them is inferred as that type; fieldless constructors and methods are
  `object`s;
- no global registry, no reflection, no static initializers with side effects;
- constructors with a required `users:Vector<User>`, `chats:Vector<Chat>` or
  `messages:Vector<Message>` field implement `WithUsers`, `WithChats` or `WithMessages`, so
  code reads those fields from any result with one cast instead of a `when` over the schema;
- the recoverable types `Message` and `Update` have a companion that is a
  `TlRecoverableDecoder` and a nested `Undecodable` stand-in, and their vector fields are read
  with `readVector(decoder, followedByVector)`, so `TlReader.readRecovering` can replace one
  element with an unknown constructor instead of failing the result (PROTOCOL, "unknown
  constructors"); the dispatch stays inside the type

calling one method therefore keeps only that method class and the closure of its result type

the end-to-end schema of secret chats (`schema/secret.tl`) is generated the same way into its own
module, `ktproto-secret` (`cn.ellerotta.ktproto.secret`): its constructors are tl objects inside
encrypted messages, never rpc results, and several share their names with api constructors
(`messageEntityBold`, `sendMessageTypingAction`), so they need their own package

## public API boundary

declarations that other ktproto modules need but applications should not use are marked with
`@InternalKtprotoApi` (see [ADR 0003](decisions/0003-internal-api-opt-in.md))

## session data flow

```
caller --invoke(fn)--> event channel --> session actor --encrypt--> transport --> tcp
                                              ^                                    |
             reader coroutine --Incoming------+------------- decrypt <-------------+
             timer --Tick at the deadline-----+  acks, resends, pings, salts, key renewal
```

the actor is the only owner of msg_ids, seq_no, salts, pending requests and acks, so the
session needs no locks; callers suspend on a `CompletableDeferred` per request. a request sent
again under a new msg_id (an old id after a reconnect, `bad_server_salt`, `bad_msg_notification`,
a new session or key) keeps its earlier ids until it is answered: telegram may still answer one of
them, and that answer completes the request (journal 0144). a request its caller cancelled after it
went out keeps its ids with its name in the log's memory (the newest 256), so its late answer logs
as `<- rpc_result for cancelled <name>`, not as an unknown request (journal 0223)

nothing is sent twice on one connection: tcp loses no bytes on a connection that lives, so a
copy would only wait behind the first. every payload with a content message asks for a quick ack
(https://core.telegram.org/mtproto/mtproto-transports#quick-ack): a message the server confirmed
(quick ack or `msgs_ack`) is not sent again when its connection ends, its answer comes on the next
one. once that connection answers, and again every `resendAfterMillis` without the answer, the
server is asked about it (`msgs_state_req`): what it has not got goes again with a new msg_id, what
it answered (the answer lost with the connection) under its msg_id, the rest waits. what the server did not
confirm goes again at once on the new connection; after a stall (nothing answered since a call's
ping went unanswered) only once the new connection answers something, so a stalled tunnel does not
queue a copy behind each new connection. pings are never sent again (journals 0145, 0224)

the connection loop reads each connection in a coroutine of its own. when a call's ping gets no
pong within the session's answer timeout (its smoothed round trip time, 4 to 16 s, extended while
a longer frame or answers to the session's own calls still arrive, journal 0230), a connection
that worked before or still receives keeps being read and the loop dials a second one beside it;
once that one answers, the small calls the server did not confirm move to it under their msg_ids. the first one is closed
once it has been quiet for an answer timeout (60 s while calls of its own are out on it); one that
never answered is closed at once (journal 0224). a main session sends its calls over one connection: while the first one
is read on, the second takes its ping alone, and once it answered the first closes and every call goes on the second;
telegram ends a login whose session sends calls over two connections at once (`406 AUTH_KEY_DUPLICATED`, journal 0258)

there is no periodic tick: after every batch of events the actor works out the earliest moment
its timers need it (the ack delay, the resend of an unanswered message, the next ping, the dead
connection check, future salts, the rebinding and renewal of a temporary key) and publishes it.
the timer coroutine waits for that moment on the session's `Clock` (`delayUntil`) and sends one
`Tick`; a newer deadline replaces the wait. without a connection nothing is due and the session
sleeps until an event comes. a tick that returned early (a reconnect, a new key) and left
something due looks again 250 ms later instead of in a busy loop

`close()` (and a fatal error) end the session in the actor: pending requests fail with
`SessionClosedException`, the actor's connection and the one the connection loop is opening or
making a temporary key on are closed, then the event channel closes and the scope is cancelled.
the loop hands its events over with `trySend` and stops when that fails, so a report racing the
shutdown neither throws out of the scope nor leaves a connection open, and its state changes
no longer replace `Closed`. a connection is the loop's from the moment its connect returned
(`adopt`), not only once it came back through the coroutines of the dial: a shutdown that
cancels them on the way loses the value but closes the connection, and one that opens after
the shutdown is closed at once. a dial the `Dialer` gives up closes the connections it opened
meanwhile as well (journal 0220)

with perfect forward secrecy ([ADR 0006](decisions/0006-perfect-forward-secrecy.md)) the
connection loop runs a temporary key exchange on each new connection that needs a key and hands
the key to the actor with the connection:

```
connection loop: connect --> p_q_inner_data_temp_dc exchange --Connected(transport, temporary key)--> actor
actor: new session_id and seq_no --> auth.bindTempAuthKey alone (binding message built for its msg_id)
       --> bound: queued calls flow, each one wrapped in invokeWithLayer(initConnection(...)) until one of them is
           answered without an error
tick: an hour before expiry --> second connection: next key exchange --NextKeyReady--> actor
actor: holds new messages until the old key's answers are in --> new session on the second connection,
       binding first --> old connection closed, the loop receives on the new one (handoff)
tick: last minute without a next key --> close --> loop reconnects with a new key
-404 / binding errors --> new temporary key;  ENCRYPTED_MESSAGE_INVALID --> AuthKeyInvalid, the client replaces the permanent key
```

`TelegramClient` creates and stores the permanent key per dc as before and gives each session
(main, download, upload) a `TemporaryKeys` with the bind function from `ktproto-api` and a
`ConnectionInit`; the session module itself does not depend on the api schema

## updates

```
home dc session --unhandled--> TelegramClient.updates() --+
TelegramClient.invoke results (Updates, affected*) -------+--> UpdatesManager actor --> writer --> durable consumers (app database, SecretChats)
ClientEvent.UpdatesGap, AuthorizationChanged -------------+        |                     |    --> events (Batch, Resync, ChannelResync)
                                    getState / getDifference /     |                     +--> UpdateStateStorage (pts, qts, date, seq, channel pts)
                                    getChannelDifference <---------+
```

`UpdatesManager` lives in `ktproto-client` but outside `TelegramClient`: an app that never
creates one does not keep the `Updates` type graph. the client only offers an internal result
hook. one actor coroutine owns the state, so there are no locks; it checks every update against
its box (common pts, qts, seq, or a channel pts), buffers out-of-order updates for 1 s and
fills real gaps with a difference. what it emits is gap-free and duplicate-free. `catchingUp` is
true while the account-wide catch up runs (`updates.getDifference` with its slices, or the
`updates.getState` of a lost state, and while it waits to retry one), for an app's "updating"
line; channel differences, polls of open channels and the periodic state check leave it false.
`caughtUp` is true once this run fetched the account's difference (or the state of a lost one) and while no such catch
up is due or running: false before the first, unlike `catchingUp`, and never true together with it.
`channelsCatchingUp` is the set of channels whose difference fetches what they missed (a gap, an
open channel's first poll after `openChannel` or a reconnect), waiting or running, until it gets
through; the later polls of an open channel leave it out

the actor hands what it emits and the states to save to one writer coroutine, in order. the
writer gives each event to the durable consumers (`addDurableConsumer`: an app's database writer,
`SecretChats`) and waits for them, then to `events`; a state reaches `UpdateStateStorage` only
after every event before it was written, so a process killed in between fetches those updates
again on its next start (the state is never ahead of the stored messages). the writer is the storage's only writer: saves, the clear of a log out and the
state shown in `state` all go through it. a consumer that throws stops the saves until `close`. every save hands on what
the actor applied and did not hand on yet before it queues the state (the last answer of a catch up included, journal
0269), and `close` saves no state while anything it covers was not handed on

the manager tells each time it skips updates: `Resync` after `updates.differenceTooLong`, a refused common pts and
`updatePtsChanged` (the state is then taken anew from `updates.getState`), before the state that skips them is saved;
one `ChannelResync` for every loss of a channel's pts: `updates.channelDifferenceTooLong`, a refused pts or channel, a gap
of a channel without an access hash, the oldest channel let go of past the 10 000 kept, `updateChannelTooLong` of a
channel without a pts

an update state belongs to one login and has one writer in the process: one `UpdatesManager`
on one client. the library keeps it so: a second client of a login cannot open a main session
while the first has one (`MainSessions` refuses with `MainSessionTakenException`, journal 0201),
a helper client for an account the app does not show (`ClientConfig.receiveUpdates` false) is
never telegram's update target and refuses a manager, and the manager is the only one that
saves, clears or shows its storage (journal 0200). an app keeps one storage per login and hands
it to the manager of the one client that follows that login's updates

a result is applied like a push, so an own message reaches the events at once: the `Updates` of
`messages.sendMedia` and the other sends carry its `updateNewMessage` (or channel message), and
the `updateShortSentMessage` of `messages.sendMessage`, which has only the id, pts, date and what
the server added, becomes the `updateNewMessage` of the message built from the request (chat,
text, entities, reply, silent). telegram sends that session nothing else about the message, and
its pts is taken, so a later difference would not bring it either. the same holds for an own delete: the
`messages.affectedMessages` of `messages.deleteMessages` and `channels.deleteMessages` becomes the
`updateDeleteMessages` or `updateDeleteChannelMessages` of the request's ids with its pts and pts_count, checked in its
box like any update (a pts_count of 0 too: the messages are not there)

the client alone decides whether a 401 ended the login (a logout error from the home dc while
logged in) and then emits `AuthorizationChanged(null)`; the manager clears its state on that
event and treats other 401s like any failed call, so a session ended elsewhere is reported once
wherever the 401 shows up first

telegram sends updates only to the connection that last carried an api call, so a new home
connection has to make one:

```
session: reconnect --> ping (or with a new key: auth.bindTempAuthKey) --answer--> SessionEvent.Connected
         new_session_created before or right after it --> folded into Connected (no NewSession)
client (home dc, main session, logged in): Connected --> ClientEvent.UpdatesGap
         UpdatesManager started --> updates.getDifference (catch-up and subscription in one call)
         none started            --> TelegramClient calls updates.getState itself
```

an app in the background closes the network without dropping the client:

```
disconnect(): offline, every session and cdn connection and the config timer closed, state Disconnected; keys, salts, storage stay
invoke while offline --> waits (calls the closing interrupted too, SessionClosedException is not thrown to them)
connect(): online --> help.getConfig on a new home session --> UpdatesGap --> updates.getDifference
   config timer: at each `expires` --> help.getConfig (stopped by disconnect)
disconnect() before connect() is done --> connect() fails with SessionClosedException, it never waits
close() while offline --> waiting calls fail with SessionClosedException
connect() after close(), also while a close goes on --> SessionClosedException; the state stays Closed, nothing dials or claims a main session
```

the client's own state (the stored session, the open sessions, the per-dc locks) is behind one monitor that no section
holds across a suspension, so a caller whose thread does not run (a main thread blocked in that very close) cannot hold
it. `disconnect()` and `close()` take the open sessions under it and tell each session to close without waiting for its
connection; a session's temporary key is saved on the way if the storage's turn comes within 2 s (journal 0236)

the storage is a copy of that state for the next start. a save that throws (a full disk) fails nothing: `TelegramClient.save`
logs it and saves the session as it is by then again after 1 s, doubling to 60 s, until one lands, and once more on `close()`;
`PeerCache` does the same with its peers (journal 0279)

## secret chats

```
UpdatesManager.events (Batch: pushed and difference updates) --+
SecretChats.handle(update) ------------------------------------+--> SecretChats (a lock per chat) --> SecretChatStorage (a record per chat)
app: request / accept / send* / setTtl / ... ------------------+        |   messages.*Encryption*, receivedQueue (in the background)
                                                                        +--> onEvent (SecretChatEvent, awaited), chats (StateFlow<List<SecretChat>>)
                                                                        +--> a sender per chat: sendEncrypted*, one at a time, in order
```

`SecretChats` lives in `cn.ellerotta.ktproto.client.secret`, outside `TelegramClient`, and is the
only user of the `ktproto-secret` schema, so an app without secret chats keeps none of it. each
chat has its own mutex over its record, and a second one that lets one sender at a time go through
its unsent messages in sequence order, taking the record's lock only to pick and encrypt the next
message and to mark it sent: one call at a time keeps the server's order (the seq_no page asks for
`invokeAfterMsgs` chains), and no network call holds a record's lock except the user's own accept
(a discard wipes the chat under the lock first and tells the server after it, journal 0171). what
updates make a chat send (resend answers, layer notifications, re-keying,
aborts) goes out in the background, so a busy chat holds up neither the others nor the updates
(journal 0150). a received message is stored with its chat before the app's `onEvent` sees it and
leaves the record only after `onEvent` returned; `receivedQueue` comes after the store. the pure
crypto lives in `ktproto-crypto` (`SecretChatCrypto`, `SecretChatDh`, `SecretFileCrypto`) and is
shared with the fake server

files reuse `uploadFile` and `downloadFile`: `uploadSecretFile` hands it an `UploadSource` that
encrypts each part as it is read, `downloadSecretFile` decrypts the parts `downloadFile` emits in
order, so parallel parts, retries, migrations and cdn redirects work unchanged

## peers

```
TelegramClient.invoke results --WithUsers / WithChats / WithMessages--+
UpdatesManager.events (Batch, ChannelResync) or updates() -------------+--> PeerCache --> inputPeer / inputUser / inputChannel
ClientEvent.AuthorizationChanged --------------------------------------+        |
                                                                                +--> PeerStorage (owner, hashes, usernames, phones, contexts)
```

`PeerCache` is optional and lives outside `TelegramClient` for the same reason as
`UpdatesManager`. it reads the `users`, `chats` and `messages` of any result through the
generated field interfaces, so it never names the result types (see
[ADR 0005](decisions/0005-peer-cache.md)). one lock guards its maps, lookups are plain
functions. a min user or channel never replaces a full access hash; without a full hash the
lookup builds `input*FromMessage` from a message that names the peer, or returns null;
`photoPeer` gives a min user's own hash for its profile photo. the
entries belong to one account: they are dropped when the user logs out or another user logs in,
and saved at most once a second and on `close`

## downloads

```
downloadFile --parts in order--> FilePart flow
   | up to 8 parts in flight (async in a supervisor scope, a semaphore freed on arrival, awaited in order,
   | the parts not yet emitted within 1.5 x parallel mb); 16 when unthrottled (TransferOptions, journal 0215)
   | 128 kb parts, 512 kb from 1 mb/s, 1 mb from 2 mb/s (DownloadPace over the last 2 s; a 4 mb file from its first part;
   | an unthrottled one from its first part too, by what that part alone brought)
   +--> Download: shared dc (FILE_MIGRATE), location (refresh), cdn state
          +--> invokeOn(dc, upload.getFile, Kind.Download..Download4) --> four download sessions, each part on the one with the fewest of the file's parts (Lanes; media address first); Download..Download8 when unthrottled
          +--> CdnDownload --> CdnConnections (client extension) --> four cdn sessions on one key (own keys, no user), eight when unthrottled
                  hashes, reuploads --> invokeOn(master dc, ..., Kind.Main)
```

every session dials its dc through a `Dialer` over the candidate addresses (ipv4 before ipv6,
the media address first for downloads and uploads, raced 250 ms apart like happy eyeballs), read
from the current config on every dial; a file session's `MediaRoute` moves it to the regular addresses after two dials in
a row onto the media one that failed or read nothing (journal 0214);
`MTPROTO_CLUSTER_INVALID` on a part fetches the config once for all parts (`configGeneration`)
and closes the dc's file sessions. download and upload sessions count their running calls and
close after `ClientConfig.fileSessionIdleMillis` without one; the next file call opens a new one.
cdn sessions do the same (`CdnConnections`' own reaper), keeping their keys in memory for the
next one. the cdn code lives in `Cdn.kt` and is reached only from
`downloadFile`: `TelegramClient` keeps a map of `AutoCloseable` extensions that it closes, so
an app that never downloads does not keep the cdn classes

## push

```
registerPushDevice --account.registerDevice(secret, no_muted)--> home dc
        +--> TelegramClient.setPushSecret --> StoredSession.pushSecret --> SessionStorage
fcm data["p"] --> decryptPush --> TelegramClient.pushSecret (storage, no connection)
        --> PushNotification.decrypt: auth_key_id, msg_key, aes-ige, length --> json --> PushNotification
DC_UPDATE push --> applyDcUpdate(dc, "host:port") --> TelegramClient.amendSession | SessionStorage (no client)
        --> StoredSession.withDcAddress: first of the dc's addresses --> the next dial tries it (Dialer, candidates)
SESSION_REVOKE push --> forgetLogin --> TelegramClient.loggedOut(user = null, dropHomeKey = true) --> AuthorizationChanged(null)
```

`Push.kt` holds extension functions and the decoder, so an app without pushes keeps none of it;
`TelegramClient` only carries the secret in the stored session and clears it with the login.
the json reader is a small private one in the same file, the library has no json dependency

## links

```
tg:path?query | [http(s)://](t.me|telegram.me|telegram.dog|www.*|<username>.t.me)/path?query
   --> parseTelegramLink: fragment dropped, path segments and query values percent-decoded (strict utf-8)
   --> TelegramLink (sealed): Username, Message(ChatRef), ChatInvite, StickerSet, Share, MtProxy, WebProxy, ... or null
```

`Links.kt` is a pure function over strings, outside `TelegramClient`: no network, no schema
types, so an app that never reads links keeps none of it. `t.me/<username>?...` and
`tg://resolve?domain=<username>&...` share one parameter reader, as the page defines them with
the same parameters; a `<username>.t.me` host becomes `t.me/<username>/...`. resolving
usernames, hashes and slugs is left to the app

## tree-shaking result

`samples/r8-probe` calls only `help.getNearestDc`. r8 keeps 82 of 2956 generated top-level api
classes (148 of 5748 including companions, those merged into other classes counted); the dex shrinks from 13,047,036 to
410,144 bytes. `updates.getState` and `updates.State` are among them, for the subscription after a reconnect.
see [ADR 0004](decisions/0004-tree-shaking-proof.md) and `scripts/tree-shaking-report.py`
