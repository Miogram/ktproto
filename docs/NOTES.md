# notes

blockers, decisions and spec discrepancies found while building ktproto

## spec discrepancies

### `string` vs `bytes` in the MTProto schema

the [auth key page](https://core.telegram.org/mtproto/auth_key) declares binary fields such as
`pq`, `p`, `q`, `encrypted_data` as `string`. the current
[MTProto schema](https://core.telegram.org/schema/mtproto) declares them as `bytes`. both have the
same wire format, so the generator follows the schema and maps them to `ByteArray`

### `Server_DH_Params` has a single constructor

the auth key page still describes `server_DH_params_fail`, but the current MTProto schema only
contains `server_DH_params_ok#d0e8075c`. the generated code therefore represents the type by the
`ServerDHParamsOk` class directly. a failed `req_DH_params` is reported by the server as a
transport error (-404), which the transport layer surfaces

### layer 236 is not on core.telegram.org

core.telegram.org still serves layer 225 (https://core.telegram.org/api/layers lists 225 as the
newest) while telegram's apps already speak 236. `schema/api.tl` therefore comes from a pinned
commit of the TGScheme schema repository (`schema/source.txt`,
https://github.com/TGScheme/Schema), a `.tl` file extracted from telegram's client apps.
`scripts/update-schema.py` drops its comment lines and moves its trailing `// LAYER 236` into the
header next to the source url. the weekly check compares against the pinned file and fails once
core.telegram.org publishes a newer layer, and warns when it publishes the pinned one, so the pin
goes away

the pin is the newest of TGScheme's two layer 236 commits (9168125, 3 december 2026): the one
before it (dc8afcd) had lost `bots.checkUsername`, `bots.exportBotToken`,
`messages.getFutureChatCreatorAfterLeave`, `messages.getVoipModels` and `bots.setBotSettings`,
which the schema in telegram's apps' sources still has

layer 236 is the first to give a lone constructor a type of another namespace
(`walletStakingPrepared = wallet.StakingPrepared`, `walletStakingInfo = wallet.StakingInfo`).
the generator puts a type with one constructor in the constructor's package, since that class is
the type; a sealed type still needs its constructors in its own namespace

`updateMessageWidgetData` carries a `pts` and `pts_count` and a `peer` that may be a channel;
`UpdatesManager` puts it in the common box whatever the peer, as telegram's apps do

the file is a superset of what core.telegram.org lists: besides layer 236 it keeps constructors
and methods the official page dropped long ago or never had (client-only or legacy):
`userStatusHidden`, `premiumGiftOption`, `messages.webViewResult`, `updateTranscribeAudio`,
`updateBotSubscriptionExpire` and `updateBotStarsSubscription` (both with a `qts`),
`contacts.importCard`, `messages.forwardMessage`, `messages.getAllChats`, `messages.getStatsURL`,
`folders.deleteFolder`, `messages.getWebViewResult`, `messages.setWebViewResult`,
`payments.requestRecurringPayment`, and the old `kicked` flag of `chat`. they do not break the
generator (0 skipped) and cost nothing in apps thanks to tree shaking, so the file is kept as
published. `updateBotStarsSubscription` and `updateBotSubscriptionExpire` carry a `qts`, so
`UpdatesManager` sequences them like the other qts updates

### the end-to-end schema page

https://core.telegram.org/schema/end-to-end says "layer 225" in its header (the api layer of the
site) and lists constructors under the layer that changed them, the last secret chat one being 144
(spoiler and custom emoji entities); its section 216 adds json and group call message types that
no secret chat message contains. `schema/secret.tl` keeps what `decryptedMessageLayer` can reach and
records layer 144, the layer tdlib speaks as well. older forms of a constructor stay under their
layer's name, so a client of layer 46 to 142 still sends `decryptedMessageMediaDocument45` with a
32-bit size and it decodes

### test DC addresses

the docs say the test DC addresses are shown in the API development tools panel on
my.telegram.org. they are not listed on core.telegram.org. the addresses used here come from
tdlib (`td/telegram/ConfigManager.cpp`), used for reference only:

| DC | Address |
|----|---------|
| 1  | 149.154.175.10 |
| 2  | 149.154.167.40 |
| 3  | 149.154.175.117 |

the test RSA public key is also taken from tdlib (`td/telegram/net/PublicRsaKeySharedMain.cpp`)
The production key is the same one listed by tdlib and Telegram Android

## decisions

see [decisions/](decisions/) for ADRs

## style

- comments and docs start lowercase and have no trailing dot; Gradle files have no comments;
  KDoc is one short line plus an optional link to core.telegram.org

## build environment

- the build runs on a memory constrained WSL2 machine (about 11 GB). heavy Gradle commands are
  wrapped in `systemd-run --user --scope -p MemoryMax=6G -p MemorySwapMax=2G`, and both the
  Gradle and Kotlin daemons have explicit heaps in `gradle.properties`
- gradle 9.8.0 prints a deprecation warning about `Configuration.setVisible(boolean)`. it comes
  from a third-party plugin applied by the build, not from the build scripts of this repository

## client decisions

- the client does not hard-code dc4/dc5 of the test servers: only dc1-3 are published as test
  dcs, but every address announced by `help.getConfig` (any dc id, media-only entries included)
  replaces the built-in list, and migrations to any dc id work
- download and upload sessions are separate sessions that connect to the dc's `media_only` addresses when
  `help.getConfig` announces some, and to the regular address when it does not. a file session whose dials onto the
  media address failed or gave a connection that read nothing twice in a row goes over the regular address for the
  rest of its life, on the dc's bound regular temporary key (the main session's; one of its own only without it, journal
  0226); the next session starts on the media address again (journal 0214, telegram desktop's media cluster fall back).
  a connection that read nothing after a write of more than 16 kb (an upload part in a phone vpn whose uplink stopped)
  counts half there, and does not send the dialer to the next address. the permanent key is still created over a
  regular address with the positive dc id, like the main connection; the media address uses the same key
- the config is fetched by `connect()`, and again whenever its `expires` passes while the client
  is connected: a timer started by `connect()` and stopped by `disconnect()` (journal 0102; at
  most once a second, a failure tried again a minute later), and before a new session when the
  timer has not caught up. its lifetime is `expires - date` clamped to a second to a day, so a
  server cannot make it never expire (journals 0168, 0191). `MTPROTO_CLUSTER_INVALID` is not on core.telegram.org;
  it is taken as "this media address moved": new config, new file sessions, the part again
  (journal 0065)
- `tcpo_only` options are dropped: they need the option's `secret` for obfuscation, which the
  client does not send. every other address is kept and tried in the order of the config
  (journal 0066)
- `downloadFile` holds a slot of its dc's queue while its flow runs (journal 0103): 5 files up to
  20 mb and 2 bigger ones by default, the example values of `small_queue_max_active_operations_count`
  and `large_queue_max_active_operations_count` on /api/config, which the app passes with
  `setDownloadQueueLimits` (the library does not read `help.getAppConfig`). a changed limit
  counts from the next download that starts or ends on a queue. a collector that stops collecting
  keeps its slot. `DownloadPriority.High` files (telegram android's `PRIORITY_HIGH`: thumbnails,
  stickers) take slots before normal ones, the newest first, and a normal download that falls past
  the limit asks for no new part until it has a slot again, the way `FileLoaderPriorityQueue`
  pauses operations; its parts in flight still arrive (journal 0157)
- the `upload.getFile` calls of all downloads from a dc stay within its `FileWindow` (journal 0250): 12 at most (16
  unthrottled), halved on `FLOOD_WAIT_X` to half the calls in flight and kept below them for a minute, one more for
  every window of answers. a download session's flood wait closes `upload.getFile` on its dc only (`FloodGate` keys
  them by dc and method), and the parts that got it or were held at the gate wait outside the window, so they go out as
  it lets them when the wait ends instead of all at once. a tester's log (miogram 0.2.9, ktproto 0.4.7, a vpn from
  russia) had 404 `FLOOD_WAIT_1..9` for `upload.getFile` in 18 minutes, 150 bursts of up to 7, with about 19 calls in
  flight at each (5 files of up to 8 parts), and 864 calls held at the gate that all went at once when it opened.
  `DownloadPriority.Low` (telegram android's `PRIORITY_LOW` for what it loads ahead) goes after normal files in the
  queue and the window, asks for 128 kb parts and keeps two calls of the dc in flight over all low files: the parts
  in flight are on the link ahead of what a screen asks for, 2.4 mb of photos at 512 kb each took 5 s at 4 mbit/s
  before the album behind them. a file of a known size up to 512 kb comes in one call (one call counts against the
  flood control, not four), and the lanes are the dc's, over all its files, so photos of one part spread over the
  four sessions instead of all taking the first
- download and upload sessions close after `ClientConfig.fileSessionIdleMillis` (60 s) without a
  call and open again on demand; main sessions never close by themselves (journal 0067)
- sessions ping every 20 s with `disconnect_delay` 35 and drop a connection after 30 s without
  data (journal 0092). with 60 s / 75 s a connection a vpn or a network change had cut without
  a reset went unnoticed for 75 s, and updates sent meanwhile went to it. the page
  (/mtproto/service_messages#deferred-connection-closure--ping) gives a ping every 60 s with
  75 s as an example and leaves the values to the client; 35 s leaves the same 15 s for a late
  ping as the example. the 10 s grace covers a slow pong and stays under the delay, so the
  client notices a dead connection before the server closes it. download and upload sessions
  ping alike and still close after `fileSessionIdleMillis` without a call
- the 30 s only cover an idle connection: a call takes a ping along (unless one is out already)
  and the connection is replaced when nothing at all (no pong, no byte of a longer frame) arrives
  within the answer timeout (journal 0141): 15 s (`SessionConfig.answerTimeoutMillis`) or four
  times the dc's recent answer time, doubled after each connection without an answer, at most
  60 s (journal 0216). it was 7 s, like tdlib's and telegram desktop's timeouts while online,
  until a russian mobile network that answers in 10 s or more saw every connection end before
  its answer (owner's log of build 1189). a slow answer is no dead
  connection, the pong comes first; a frame still arriving counts through `Connection.bytesRead`.
  the ping costs about 50 bytes per call, and only when none is waiting for its pong
- the addresses of a dc are raced (happy eyeballs, rfc 8305: the next after 250 ms or a
  failure), ipv4 first, so an ipv6 address helps as soon as ipv4 hangs; an address that worked is
  tried first on reconnects, unless its last connection never received a byte (a vpn or proxy that
  accepts every tcp connect and resets it later): then the next address goes first, as tgnet moves
  to the next address after a failed connection (journal 0153). a tcp connect gives up after 5 s
- bound temporary keys are kept per handshake dc id (regular and media addresses apart, like
  tgnet's `authKeyTemp` and `authKeyMediaTemp` in `Datacenter`) and stored with the session while
  logged in (`StoredSession.temporaryKeys`, version 5, journal 0153): a new session of the dc, the
  file sessions included, and the first one after a restart go on with the key and its salts,
  without a key exchange and without `auth.bindTempAuthKey`. the key lives in the server's ram
  until it expires; a -404 or `AUTH_KEY_PERM_EMPTY` drops the stored copy and makes a new one, a
  key made for the other kind of address than the one dialed is not used there. the config is
  stored too (`StoredSession.config`): the first `connect` of a process and one after `disconnect`
  return the last config once the connection is up and renew it in the background when it
  expired, as telegram's apps do not wait for `help.getConfig` at start either
- downloads send `cdn_supported` by default (`downloadFile(cdn = false)` turns it off). any cdn
  failure (unreachable, handshake, `FILE_TOKEN_INVALID`, `REQUEST_TOKEN_INVALID`, a bad hash)
  moves the rest of that download to the master dc without `cdn_supported`, so a broken or
  hostile cdn costs speed, not the file. cdn keys and sessions live in memory only (a cdn may
  drop keys at any time). a cdn session closes after `fileSessionIdleMillis` without a call like a
  download session; its key stays in memory until the client disconnects, so the next redirect to
  that cdn only reconnects (a -404 still drops it); its `initConnection` carries the api id and app version but
  `unknown` instead of the device model and system version
- the salts of each auth key are stored with it: the current salt and the future salts with
  their validity. a restored key starts with a future salt valid now, otherwise the stored
  current one; a stale salt costs one `bad_server_salt`, after which the new one is stored. the
  salts are saved when they change, never per message. with pfs those of the permanent key are
  not used: a session starts with the stored salts of its temporary key, or with the salt of a new one
- future salts are asked for when fewer than two are valid (at most once a minute) and right
  after a `bad_server_salt`, so a long running session does not pay a `bad_server_salt` round
  trip at every salt change; a restored key with enough stored salts asks for none at start
- perfect forward secrecy is on by default (ADR 0006): temporary keys with a 24 h lifetime,
  shared by the sessions of a dc and address kind and stored in the encrypted session file
  (journal 0153). the next key is made about an hour before the end on a second connection and
  taken over once the answers of the old key are in, so a renewal neither drops the connection
  nor sends a call on two keys (journal 0068). the creation time
  of each permanent key is stored with it (journal 0069), so the 60 s rule holds after a
  restart; keys saved by versions before 3 have none and count as older than 60 s
- a logout (own or from elsewhere) drops the keys of every dc but the home dc: their imported
  authorizations belong to the old account and the client cannot know what the server still
  accepts on them. the home key is dropped too after a logout 401 other than
  `AUTH_KEY_UNREGISTERED`, instead of calling `auth.logOut` on it: nothing documents that a key
  whose authorization was revoked can log in again, and a new key costs one exchange (journal 0062)
- the push secret of `registerPushDevice` lives in `StoredSession.pushSecret` (format version 4,
  versions 1 to 3 still load) rather than in a storage of its own: it is a 256 byte key like the
  auth keys, so it belongs in the file that android already encrypts with a keystore key; it
  ends with the login in the same write (`loggedOut` clears it), and an app needs no second
  storage to wire up. it is written only after `account.registerDevice` succeeds, reused by
  every later registration so pushes in flight still decrypt, and dropped by
  `unregisterPushDevice`. `decryptPush` reads it without connecting, for a push that starts the
  process (journal 0073)
- `DC_UPDATE` pushes (journal 0108): the page says "add the received server address to the list of
  possible addresses for the specified DC", so `withDcAddress` puts it first and keeps the others
  (no duplicate), and the next `help.getConfig` replaces the list with the server's, as it does
  every address. the page recommends calling `help.getConfig` at once for dc 1; the library does
  not: the next connect fetches it, and a push-only process has no connection to fetch it with.
  a session without a stored list (never connected) is left alone, the client then uses its
  config's addresses and a list with the one pushed address would hide them. `SESSION_REVOKE`:
  `forgetLogin` drops the login like a `401` logout error does (every key, the home key too, the
  push secret), the app decides whether the push is for its account (`user_id`) and that it was
  decrypted, which the page requires
- flood waits (journal 0113): telegram android waits out a `FLOOD_WAIT_X` per request with no
  limit (`ConnectionsManager.cpp`, `minStartTime`), tdlib per query up to 60 s in total
  (`NetQueryDelayer::delay`, `total_timeout_limit_`) and then fails it. neither holds back the
  other requests of the method, so a second caller of the same method is sent during the wait and
  answered with the rest of it (a tester's log: `FLOOD_WAIT_6`, 0.3 s later `FLOOD_WAIT_5`). the
  client closes the method (constructor number) for the wait, for every caller, and keeps tdlib's
  60 s total. /api/errors says 420 means too many calls of "the given method with the given input
  parameters"; the key is the method alone, which holds back a superset of those calls, so nothing
  is sent that the server would flood. the price: a call with other parameters waits too, or fails
  without being sent when the rest is over 60 s (an `auth.sendCode` for another number after an
  hour-long wait, until the client is created again). a peer in the key would need a `when` over
  the functions (ADR 0002). `SLOWMODE_WAIT_X` goes to the caller like telegram android does
  (`discardResponse = false`); tdlib delays it, but a slowmode belongs to one chat and the app shows it

## secret chats

- mtproto 2.0 only: clients older than layer 73 (2017) send mtproto 1.0, which ktproto does not
  decrypt, so their messages are dropped; the end-to-end page itself calls 1.0 deprecated
- the layer sent is max(73, min(144, peer)), as tdlib does, not ktproto's own 144: a peer that has
  not announced its layer yet still decodes the message
- `SecretChats` keeps one chat's calls and sends in order without `invokeAfterMsgs` chains: a lock
  per chat over its record and one sender per chat whose next send waits for the previous one's
  answer, which keeps the server's order and is fast enough for a chat (one lock over every chat
  until journal 0150)
- a send that fails (network) keeps its sequence number and goes out before the next message, so
  the other side never sees a hole for it; the call still throws, so the app can mark it pending
- the difference's `new_encrypted_messages` carry no qts; they are acknowledged by the qts the next
  difference passes, as the end-to-end page allows, not with `messages.receivedQueue`
- a difference lists its `new_encrypted_messages` before the `updateEncryption` in
  `other_updates` that makes a chat this side asked for ready: messages for such a waiting chat
  are stored encrypted in its record (at most 32, 512 kib) and decrypted once the update comes, so
  their acknowledgement loses nothing (journal 0172, review of 18 november L3). a message for an
  unknown chat waits for a `request` still adding its chat
- re-keying starts by itself on either side once a key has more than 100 uses (encrypted plus
  decrypted) or is a week old: both sides count the same messages, so they often ask at once,
  which the concurrent rule of the pfs page settles. each step is stored in one write, the new
  stage together with the message that announces it, the queued commit together with the switch
  to the new key (journal 0176, review of 18 november L7): a crash between two writes left a stage
  the other side never heard of, or a commit without the switch, which desynced the chat with no
  timeout to end it
- a log out (`AuthorizationChanged(null)`) clears every chat: their keys belonged to the
  authorization

## publishing

- publishing lives in the convention plugins `ktproto.publishing` (the vanniktech maven-publish plugin: poms from
  the `POM_*` entries of `gradle.properties`, the description from each module's `description`, the repositories
  `forgejo`, `githubPackages` and `staging`, maven central only with `ktproto.public=true`, signing only when
  `signingInMemoryKey` is set) and `ktproto.dokka` (the javadoc jars and the api reference). `ktproto.kotlin-library`
  publishes the java component of every `ktproto-*` module, `ktproto.android-library` the release variant of the
  aar, `ktproto-bom` is a java platform. coordinates come from `gradle.properties` (`group`, `version`)
- sources jars hold the sources without comments (`scripts/mirror_tool.py strip`), as the public mirror does
- the generated tl sources are part of the `ktproto-api` and `ktproto-mtproto` sources jars
- the library version is `version` in `gradle.properties` and nowhere else. `KtprotoVersion` is
  generated into `ktproto-core` by the `ktproto.version` convention plugin: `NAME` adds the
  short commit and `-dirty` (tracked files changed; untracked files do not count) to
  `VERSION`, `COMMIT` is null and `NAME` the plain version when git is missing or the sources
  are not a repository (a build from the sources jar). git runs in `ValueSource`s wired to the
  task's inputs, so the configuration cache is reused and the state is read again on every
  build. the published maven version stays the plain `version`; the layer stays where it is
  generated, `cn.ellerotta.ktproto.api.LAYER` (core cannot depend on api)
- `ClientConfig.appVersion` is the app's version in `initConnection`, not the library's: the
  default is `unknown`, `androidClientConfig` passes the package's `versionName`
- licence: gpl-3.0-only (the owner's decision of 2 december 2026, journal 0229), the text in `LICENSE` and in
  every pom. the repository is public since 3 december 2026 (journal 0234): jitpack builds every tag as
  `com.github.Miogram.ktproto:<module>:<tag>` (the `JITPACK` environment variable switches the coordinates), github
  packages has `cn.ellerotta.ktproto` with a read token, maven central is not set up. the lan forgejo registry is
  configured only from `~/.gradle/gradle.properties` (`ktproto.forgejo.url`), never in the repository

## updates

- updates rebuilt from a difference (`new_messages`, `new_encrypted_messages`) are emitted as
  `updateNewMessage`, `updateNewChannelMessage` or `updateNewEncryptedMessage` with pts 0, so an
  app handles one shape; short updates (`updateShortMessage`, `updateShortChatMessage`) become
  `updateNewMessage` with a full `message`
- an update with an unknown constructor (PROTOCOL, "unknown constructors") is delivered as
  `TypeUpdate.Undecodable` and applies nothing: a pts it carried is missed, so the next update
  shows a gap and `updates.getDifference` follows, whose `new_messages` then hold such a message
  as `TypeMessage.Undecodable` (no peer, so no channel pts either). a `updateShort` with one fails
  as before and is dropped with a log line
- a channel's pts starts with the first update seen for it (also `updateChannelTooLong` with a
  pts, which getDifference sends for channels to catch up on), its access hash comes from the
  `chats` of updates; apps can add channels from their dialogs with `rememberChannel`. a gap in a
  channel without an access hash cannot be filled and is dropped
- big channels do not push every post: `openChannel` polls a channel with
  `updates.getChannelDifference` while the app shows it, again after the `timeout` of the last
  final answer or after 1 s when it has none (/api/updates#subscribing-to-updates-of-channels-supergroups),
  `closeChannel` stops. only the first 10 open channels, in opening order, are polled, as the
  page asks; an eleventh `openChannel` is kept and starts polling when one of the first ten is
  closed (dropping the oldest instead would stop a chat the user still sees). a channel without a
  known pts and access hash has no poll time until an update or `rememberChannel` brings them, so
  it costs no wake-ups
- the update state file holds only counters and channel ids and access hashes, so it is not
  encrypted; it is saved at most once a second and on `close`
- `UpdatesManager` keeps the ids of the users and chats it saw in updates, differences and
  results with `users` or `chats` (up to 100,000 each, then it starts over; not saved). a short
  message naming another peer goes through `updates.getDifference`, which brings the peer: after
  a restart that costs one difference for the first short message of each peer
- channel differences fail one channel at a time: each channel has its own retry time and
  backoff and goes to the end of the queue, a client error (400, 403, 406) drops the channel
  until its next update, and the common difference never waits for a channel
- the result hook of `TelegramClient` passes the call with its result. the box of a
  `messages.affected*` result is picked by a `when` over the seven methods that return one for a
  channel, not over the schema, so the manager keeps referencing only what it uses
- the list of updates with pts or qts is written by hand; `UpdatesManagerTest` compares it with
  `schema/api.tl`, so a new layer that adds one fails the test
- telegram sends updates to the connection that last carried an api call, so after a reconnect
  of the home dc nothing arrived until the app called something (journal 0080). the session
  reports a ready connection (`SessionEvent.Connected`) and the client turns it into
  `ClientEvent.UpdatesGap` while logged in: a catch-up is needed anyway, since what was pushed to
  the old connection is gone, and `updates.getDifference` is the api call that subscribes. the
  client calls `updates.getState` only when no `UpdatesManager` is started (`updateFollowers`):
  `updates.State` is five ints and pulls in none of the `Updates` graph. readiness waits for an
  answer on the connection (a ping at once, or the binding with a new temporary key), so a
  stale temporary key (-404 on the ping) leads to one catch-up on the next connection, not two;
  and a `new_session_created` the call after the report covers is not reported again
- not logged in, nothing is sent after a reconnect: `updateLoginToken` of a qr login may miss
  a new connection, `qrLogin` renews its token at least once a minute and sees the result then
- `UpdatesManager` asks `updates.getState` every `stateCheckMillis` (5 min) plus a random fifth
  of it (0 to 60 s), while logged in, with a known state and the home dc connected, and calls
  `updates.getDifference` only when the server's pts, qts or seq is ahead (journal 0093). the
  answer never moves the local state: taking its pts would skip whatever was missed. pushes
  queued while the call ran are applied before comparing, so traffic alone does not cause a
  difference. it replaces the `getDifference` after 15 min without updates, which only ran on a
  quiet account: a private message lost on a dead connection while a busy supergroup (its own
  pts box) kept sending waited for the next private message to show the gap, and the check
  costs five ints, not a difference. a disconnected client skips the check, the reconnect
  catches up anyway (`ClientEvent.UpdatesGap`), and every catch-up starts the interval again

## peers

- `PeerCache` follows the merge rules of https://core.telegram.org/constructor/user: the
  virtual `min_access_hash` is `min && (phone unset || phone non-empty)`, and such a hash only
  replaces a missing or min one. the same rule is applied to `min` channels, whose access hash
  the `channel` page does not describe separately. min constructors do not change usernames or
  phones of a full entry
- a min access hash is kept and handed out only by `photoPeer`, for `inputPeerPhotoFileLocation`
  (journal 0114). a min peer gets `input*FromMessage` from the newest message that names it (its
  sender, the forward's origin, the bot it came via, the replied chat and a reply's origin, users
  mentioned through `messageEntityMentionName`, a shared contact, users a service message adds or
  removes), if that chat has a full hash (or is a basic group or the own user). without a context
  the lookup is null, never a guessed hash or 0
- basic groups need no hash: `inputPeer(PeerChat(id))` is always `inputPeerChat`
- communities (layer 229, `community`, `communityForbidden`) have no peer or input peer of their
  own: `communities.*`, `inputNotifyCommunity` and `inputDialogPeerCommunity` take an
  `InputChannel` with the community's id, so their access hashes are kept with the channels and
  `inputChannel(id)` serves them
- `messages.importChatInvite` and `channels.joinChannel` return
  `messages.chatInviteJoinResultOk` since layer 229; the cache and `UpdatesManager` read the
  `updates` inside it like any other `Updates` result. `messages.chatInviteJoinResultWebView`
  (a guard bot checks the join first) carries only users, which the cache keeps
- results that wrap an `Updates` (`carriedUpdates`, journal 0241): `messages.chatInviteJoinResultOk`,
  `messages.invitedUsers` (`messages.addChatUser`, `messages.createChat`, `channels.inviteToChannel`) and
  `payments.paymentResult` (`payments.sendPaymentForm`, `payments.sendStarsForm`); the cache and `UpdatesManager`
  read the updates inside them. `payments.paymentVerificationNeeded` carries none
- the cache stores its owner's user id. a client that is not loaded yet (before `connect`)
  reports no user, so the saved entries are served until the client says another user is
  logged in; a different user gets nothing and the first result or login event of that user
  replaces the entries

## security review

done for every module before the first release. the review of 10 november 2026 and its open
findings (4 medium, 15 low) are in [10-11-sec-audit.md](10-11-sec-audit.md); a fix ticks its box
there and writes its decision here

- key exchange: nonce, server_nonce and new_nonce hashes compared in constant time, answer
  hash and padding of `encrypted_answer` checked, dh_prime, g, g_a and g_b checked as in the
  security guidelines. a prime `pq` is refused before rho runs, and rho stops after 2^22 steps
  (telegram's `pq` needs about 2^16): the factorization runs on a thread no timeout covers
  (journal 0122)
- byte array secrets are zeroed after use (journal 0129): `new_nonce`, the temporary aes key and iv
  and the rest of the key exchange, `rsa_pad`'s temporary key and plaintext, the message aes keys
  (the auth key is hashed in place, no slices copied), srp's intermediate hashes, `x`, `a` and
  `k_a`. `BigInteger` values (`b`, `g_ab`, srp `a`, `x`, `S`) and the key schedules inside
  `Cipher` and `Mac` cannot be zeroed and wait for the garbage collector. `SecretChatCrypto`
  zeroes the copy of the chat key its `AuthKey` makes for each message once the message is done
  (journal 0177, review of 18 november L8)
- encrypted messages: auth_key_id, msg_key (constant time), length and 12 to 1024 bytes of
  padding, msg_id parity, session_id, replays dropped by a window of recent msg_ids. a failed
  check discards the message and reconnects
- secret chats (journal 0136): a message whose key, `msg_key`, padding, random bytes or tl does not
  check out is dropped and logged, never shown; a sequence number of the wrong parity, an
  `in_seq_no` that goes back or past what this side sent, an unanswerable resend request and a key
  fingerprint that differs from the server's abort the chat as the seq_no and end-to-end pages
  require; keys of discarded chats are zeroed; chat state on disk is encrypted on android. a
  discard or delete wipes the chat here before `messages.discardEncryption` (journal 0171, review
  of 18 november L2): a server error or no network no longer keeps keys and messages on disk; a
  discard the server did not hear of is stored (`discardPending`) and told on the next `start` or
  `flush`, a delete forgets the chat anyway and throws the server's error
- secret chat limits (journal 0150, security review M3, M4, L9, L12, L13): the other side or the
  server cannot grow a chat's record or hold up the chats. a gap of more than 1000 messages, or a
  33rd message (or 512 kib) held after a gap, aborts the chat, as telegram's android app aborts at
  its 5th held message; a resend request is answered in the background by the chat's own sender,
  at most 5 requests and 500 messages a minute per chat and 500 a minute of all chats together
  (journal 0170, review of 18 november M2), never a range answered within that minute again
  (telegram's app keeps the requested ranges for the same reason); more than 64 protocol replies
  (layer, resend requests, re-keying) waiting to go out, as under a flood wait, abort the chat,
  and the sender stores a chat once per run of sends, not per message; at most 500 sent
  messages (512 kib) wait for the other side's confirmation, the oldest sent ones are dropped
  (asked for later, the chat aborts as for any unanswerable resend); at most 16 requests of
  other users wait to be accepted, 3 of one user, and a new one pushes out the oldest (of its
  user, then of all) without a word to the server, so neither one user nor a flood of requests
  keeps later ones out and no request makes this side send; a request withdrawn before it was
  accepted is forgotten and at most 100 discarded chats the server knows of are kept, the oldest
  going first (journal 0175, review of 18 november L6); a `g_a` over 256 bytes is dropped on
  arrival. an answer to
  `messages.requestEncryption` naming a chat that exists here throws `SecurityCheckException` and
  leaves that chat as it was: discarding the id would end the existing chat too. a received
  message is stored in its chat's record before the app hears of it and leaves the record only
  once the app's `onEvent` returned, so neither a process that dies nor an app that fails loses
  it: it comes again with the next message or start, and the app drops a random id it has. an app
  that keeps failing does not abort the chat (journal 0173, review of 18 november L4): with the
  next message in order held, the gap limit does not apply; past 32 held ones a new message gets
  the app another try and is dropped if it fails again, to be asked for with a resend request
  once the app took the held ones. the collectors of `start` log a failed batch (storage, a bug)
  and go on with the next one instead of ending secret chats for the process, and a received
  message is kept as the bytes that came, not encoded again (journal 0174, review of 18 november
  L5). a
  queue of decrypted events in the record with an explicit confirm call was rejected: a second
  path next to the events and a call every app must remember
- secret chat messages (journal 0135): the key fingerprint, `msg_key` (constant time, over the
  padding too), the length and 12 to 1024 bytes of padding are checked before anything is decoded;
  the dh `p` and `g` of `messages.getDhConfig` and every `g_a` and `g_b` (also of re-keying) get the
  checks of the auth key exchange; the server's random is mixed into the exponent, never used alone
- a container inside a container and `gzip_packed` inside `gzip_packed` are discarded: the spec
  forbids the first, and nesting either without bound (24 bytes a container level, frames up to
  16 mib) overflowed the stack of the session actor, which then died with every pending call;
  each level of nested gzip cost an inflate of up to 32 mib. any other error a message makes the
  decoders throw discards the message and reconnects like a failed check, it never ends the actor
  (journal 0117)
- a frame's buffer grows as its bytes arrive (64 kib, doubling, journal 0131): `TcpConnection`
  allocated the announced length, up to `MAX_PACKET_SIZE` (16 mib), before the first byte, so a
  peer could cost 16 mib per frame header. the 16 mib limit stays (an rpc result may be large:
  `upload.getFile` parts of 1 mib, long vectors); `gunzip` presizes four times the input but at
  most 1 mib instead of up to 64 mib
- generated decoders of types that can hold themselves (found by the generator from the field
  graph: `RichText`, `PageBlock`, `JSONValue` and 14 more in layer 229) run their `decodeBare`
  inside `TlReader.nested`, which fails past 128 levels (`MAX_TL_NESTING`); telegram's formatted
  text and instant view blocks nest a few levels, a hostile result a million (journal 0118)
- a vector's count may be at most a quarter of the bytes left (every tl value takes 4 bytes or
  more) and presizes at most 4096 list slots; `ArrayList(count)` cost 4 bytes per input byte
  before any element, a 16 mib `resPQ` was an `OutOfMemoryError` before authentication. handshake
  answers over 4096 bytes are refused before they are decoded (the largest real one,
  `server_DH_params_ok`, is 652), an `encrypted_answer` under 80 bytes as well, the unknown key
  error names the number of fingerprints, not the list, and every parse failure of the exchange
  is an `AuthKeyExchangeException` (journal 0148)
- `dh_prime` and `(dh_prime-1)/2` (key exchange, srp, secret chats) pass 64 rounds of
  miller-rabin with bases from `SecureRandom` (`millerRabin`), not `isProbablePrime`, which runs
  2 rounds on 2048 bits whatever certainty is asked; telegram's prime and the last 8 that passed
  are not tested again (journal 0148)
- a bare `pong` or `future_salts` completes only the request it can answer (`ping` /
  `ping_delay_disconnect`, `get_future_salts`); `invoke` casts its result unchecked, so one naming
  another call used to reach the caller as a `ClassCastException` (journal 0121)
- the encrypted data must be whole 16 byte blocks; only on the padded intermediate transport,
  which appends 0 to 15 random bytes, are the bytes after the last block dropped. they used to be
  dropped on every transport, so bytes added to an abridged or intermediate frame went unnoticed
  (journal 0127)
- msg_id window (journal 0126): once the clock is synced (a key exchange, or a
  `bad_msg_notification` 16 or 17) a server message whose outer msg_id is more than 300 s behind
  the server time is ignored, except the `bad_msg_notification` 16 and 17 in it, which set the
  clock again. like tdlib's `AuthData::check_packet` a later msg_id first moves the server time
  forward, so a message from the future is taken rather than refused: a device clock set back
  must not make every server message unacceptable, and ids sent from a clock that went too far
  get 17, which brings it back. the recent ids still drop the replay of a future id. without pfs a
  restored key has no synced clock until telegram corrects it, and the window is off until then
- replays and junk from the path (journal 0149): only a message of the current session that is
  inside the msg_id window and new counts as a sign of life (the dead connection check, a call's
  answer timeout, the -404 count without pfs, the connection reported ready) and resets the
  reconnect backoff; a frame that does not decrypt or a replayed packet does neither, a repeated
  outer message is not acknowledged again (one repeated inside a new container still is: telegram
  sends it again after a lost ack) and 16 of them close the connection. the reader stops reading
  the socket while 8 mib of frames wait for the actor. a `bad_msg_notification` 16 or 17 acts only
  when its `bad_msg_id` names a message still waiting for its answer, so a withheld one cannot set
  the clock back or start a new session; one about a lone `msgs_ack` is ignored too, the next ping
  brings the correction. the default log follows only the wrapper functions (`invokeWithLayer`,
  `initConnection`, `invokeAfterMsg`, …) into their `query`, by class name, never a name prefix
- the protocol log printed whole requests, so `auth.sendCode` showed the api hash,
  `auth.signIn` the code and `auth.importAuthorization` the start of the token. it now logs
  only request names (`InvokeWithLayer > InitConnection > SignIn`), and results only by their
  constructor (`<- result ChatInviteExported`, `<- result vector of 20`, a bool as itself, since
  journal 0119: the first 300 characters of every result put invite links, ips of other sessions,
  the password hint and message texts into a log apps let users share); full requests and
  results need `SessionConfig(logRequestBodies = true)`
- with `logRequestBodies` results are logged whole (the first 300 characters), so generated
  `toString` never prints a secret field: key material (nonces, dh values, salts, key and session
  ids of a binding, the encrypted binding), login codes and their hashes, the api hash, passwords
  and srp `A` / `M1`, every `*token`, `*tokens` and `*secret` field, file bytes and file
  references read `<hidden>`, and since journal 0120 the 2fa `hint`, `email_unconfirmed_pattern`
  and `login_email_pattern`, `link` (invite links are bearer secrets), `url`, `access_hash`, `ip`
  (of other sessions) and `message` (texts) as well; `phone` and `phone_number` keep their first
  digits and the last two (`+7999 *** ** 67`). handshake and temporary key log lines name no key
  id, and `AuthKey.toString` neither (journal 0116). msg ids, session ids and peer ids stay: they
  are what a protocol log is read for and are useless without the key or the account. Miogram's
  `LogRedaction` hides the same field names in its own log lines
- since journal 0194 `UpdatesManager` logs each update it gets (`updates: push updateEditChannelMessage ch… msg … pts …/1`)
  with the chat, message ids and pts it names and moves, what it did with one it did not deliver (`already applied at …,
  … left out`, `after a gap at …, waits`, a container's seq already applied) and a line per channel difference; never a
  text, the update's own fields are not printed. typing and statuses in short updates are left out
- since journal 0151 the names hidden by generated `toString` also cover `tmp_password`, `data`
  (`DataJSON` holds payment credentials), `email_pattern`, `play_integrity_nonce`, and what a
  secret chat message carries besides its text: `caption`, `file_name`, `first_name`,
  `last_name`, `title`, `address`, `lat`, `long`, `venue_id`, `thumb`, `performer` and `waveform`.
  by name and in every schema, so an api `User` prints `firstName=<hidden>` too. hiding every
  string and bytes field not known safe was rejected: usernames, error texts, type names, mime
  types, lang codes and device fields would go with it and the body log would no longer show what
  was sent; the cost is that a secret field under a new name needs its name added. hand-written
  classes hide theirs in `toString` as well: `ClientConfig.apiHash`, the mtproxy secret and socks5
  password of `TransportProxy`, and the bearer secrets of `TelegramLink` (login codes, qr, contact
  and oauth tokens, invite hashes and slugs of chats, folders, conferences and video chats, gift
  codes, the phone confirmation hash, proxy secrets and passwords)
- since journal 0182 (review L22 of 18 november) generated `toString` hides `encryption_key` and
  `encryption_iv` (the key of a cdn file), `codes` (login codes), `start_param`, `receipt`, `slug`
  and every `*_slug`, and `hash` when it is a `string` (invite and confirmation hashes; the
  `hash:long` of cached lists stays); since journal 0183 (review L23) the hand-written
  `ChannelUpdateState` hides its access hash, `PushNotification` prints its `loc_args` as a count
  and hides `message`, `custom` and `raw`, and the bot and mini app links of `TelegramLink` hide
  their start parameters
- the home dc is stored only after a call on it worked (journal 0151): a `PHONE_`, `NETWORK_` or
  `USER_MIGRATE_X` and qr login's `auth.loginTokenMigrateTo` used to store the named dc before the
  dial, so a dc without an address (`NETWORK_MIGRATE_999`) left a session that failed every call,
  also after a restart. now the call goes there and the home dc moves once that dc answered with
  a result or an rpc error of its own (`SESSION_PASSWORD_NEEDED` after `USER_MIGRATE` or a qr
  token must leave the password check there); a dial or transport failure leaves the old one. the
  new dc's main session, opened before the switch, becomes the followed home session at the
  switch (its pushes and state are the client's)
- plaintext sessions (journal 0151): `EncryptedSessionStorage` used to take a file without the
  `KTPE` magic as a plaintext session and seal it, so whoever could write one file into the
  app's directory planted auth keys, a user and dc addresses of their own. it is now
  `migratePlaintext`, off by default (also in `androidSessionStorage`): such a file loads as no
  session and the next save replaces it. the update state is migrated from plaintext
  (`EncryptedUpdateStateStorage`, `migratePlaintext = true` in `androidUpdateStateStorage`): it
  holds no key and no login, a planted one costs a catch-up from a wrong point at most
- files (journal 0151): `AtomicFile`, behind every session, update state, peer and secret chat
  file, creates them `rw-------` and the folders it creates `rwx------` where the file system has
  posix permissions (a jvm desktop left auth keys and chat keys readable by other users), writes
  a temporary file of its own random name per write (the one fixed name of earlier versions was
  shared by two storages of one file and could keep looser permissions; a leftover is deleted),
  `fsync`s it and replaces the file with one `ATOMIC_MOVE`, so a crash leaves the old file or the
  new one; the old fallback deleted the file before renaming. the folder is not synced: after a crash the old file may
  come back, which is no worse than a save that did not happen. `TelegramClient` takes the
  snapshot of a save inside its save lock, so of two saves the newer state lands last (an older
  snapshot written last could put a logged out login back on disk). on android the update state
  is encrypted like the peer cache, under keystore key `ktproto-updates-<name>`: it holds the ids
  and access hashes of the joined channels
- supply chain (journal 0151): the workflows take their actions by commit sha (the tag in a
  comment) with `permissions: contents: read`, the wrapper checks the distribution's
  `distributionSha256Sum`, and `gradle/verification-metadata.xml` holds sha-256 sums of every
  dependency of a resolvable configuration, and of the platform jars of `aapt2`, which a detached
  configuration fetches while a task runs (added by hand, journal 0151). a version bump has to
  regenerate it (`./gradlew --write-verification-metadata sha256 help`, plus the task that
  resolves a detached configuration if one is reported missing); in the composite build of
  Miogram the root build's file applies instead
- the session file lives in `noBackupFilesDir` and is written through a temp file, one write at
  a time (two concurrent saves used to share the temp file)
- on android the session file is encrypted with aes-256-gcm under a non-exportable keystore key
  (strongbox when available). a stolen file without the device is useless, root on the device
  can still use the key through the keystore. `setUnlockedDeviceRequired` is not set: it would
  stop background reconnects while the screen is locked
- cdn downloads: a cdn dc is untrusted. its key must be one of `help.getCdnConfig` for that
  dc (the main keys are not offered, a truncated pem fails as malformed, journal 0123),
  it gets no authorization and its pushes are ignored.
  every decrypted byte is checked against a sha-256 hash from the master dc
  (`upload.fileCdnRedirect`, `upload.getCdnFileHashes`, `upload.reuploadCdnFile`) with
  `constantTimeEquals` before the part is emitted; bytes without a hash are refused. a part
  longer than requested is refused, and a short part must end the file (at `size`, or with no
  hash beyond it), so a cdn cannot cut a file at a hash boundary. a failed check discards the
  part and downloads it from the master dc (`CdnDownload.verify`, journal 0045)
- the peer cache holds access hashes (useless without the account's auth key), usernames and
  phone numbers of contacts. the phone numbers are personal data, so `androidPeerStorage`
  encrypts the file like the session (aes-256-gcm, own keystore key `ktproto-peers-<name>`,
  file name as associated data) and keeps it in `noBackupFilesDir`; `FilePeerStorage` is the
  plaintext jvm variant. a file that can never decrypt loads as an empty cache; a key store that
  fails now is thrown from `PeerCache.start`, so an empty cache never replaces the file (journal 0189)
- since format 2 (journal 0111) both files are encrypted under a random aes-256 key of their own,
  stored wrapped by the keystore key: the keystore unwraps 32 bytes once per process instead of
  running aes over the whole file (a phone's strongbox took 4.5 s for the peer cache). the file key
  lives in the process's memory like the decrypted session; a stolen file still needs the device's
  keystore. format 1 files are read and written again in format 2
- perfect forward secrecy (https://core.telegram.org/api/pfs): with the default
  `perfectForwardSecrecy = true` the permanent key only binds temporary keys and never encrypts
  a message, so a stolen session file does not decrypt recorded traffic of earlier connections.
  the temporary key exchange runs every check of the permanent one. the binding message uses
  mtproto 1.0 only as /method/auth.bindTempAuthKey prescribes (sha1 `msg_key`, sha1 key
  derivation) and only for that message; incoming messages are still checked as mtproto 2.0.
  the fake server verifies the binding like telegram (key ids, `msg_key` in constant time,
  seq_no 0, the msg_id of the request, nonce, temporary key, session and `expires_at`) and
  refuses api calls on unbound keys with `AUTH_KEY_PERM_EMPTY`
- transport error -404 (journal 0128) is a plaintext 4 byte frame: anyone on the network path can
  send it, and telegram has no authenticated way to reject a key. with pfs it only makes the
  session renew its temporary key; the permanent key is dropped only on `ENCRYPTED_MESSAGE_INVALID`,
  which comes encrypted with the temporary key. without pfs two -404 in a row before any message
  decrypts drop the permanent key (`SessionEvent.AuthKeyInvalid`), on the home dc with the login, so
  an attacker on the path can force a new login. this is the cost of turning pfs off, documented on
  `ClientConfig.perfectForwardSecrecy`. it stays: a key telegram really lost is reported by
  nothing but -404, and a client that ignored it could never log in again
- stored temporary keys (journal 0153): a bound temporary key and its salts are written into the
  session file so a restart skips the key exchange and the binding (about 1 s on a phone), as
  tgnet serializes `authKeyTemp` with its `Datacenter`. the cost: whoever gets the device's disk
  and its keystore and has recorded the traffic can read it back to the start of that key, at most
  24 h (`SessionConfig.temporaryKeySeconds`); before, a temporary key lived only while the
  process ran. limits: only a storage that opts in with `SessionStorage.keepsTemporaryKeys`
  (`EncryptedSessionStorage`; a custom or plaintext one gets none), only with pfs and while
  logged in; each save, load and use takes only keys that have not expired and expire no
  further ahead than their lifetime plus a minute (a clock that was ahead cannot make one last),
  and a save is scheduled for the first expiry so an expired key leaves the disk then. they go
  with a logout, with a dropped permanent key (`AUTH_KEY_*`, a rejected binding:
  `ENCRYPTED_MESSAGE_INVALID`) and when the server lost one (-404, `AUTH_KEY_PERM_EMPTY`)
- `retryNow` (journal 0153) cannot undo the reconnect backoff of review l5: only a call during
  the failed attempt or the wait after it ends that wait, the attempt it starts comes at least
  `reconnectDelayMillis` after the one before, and `watchNetwork` calls it only when the default
  network turns validated or changes its transports, not on every capabilities callback
- encrypted pushes (https://core.telegram.org/api/push-updates#notification-encryption) are
  checked like messages: the `auth_key_id` of the secret, `msg_key` recomputed with x = 8 and
  compared with `constantTimeEquals`, a ciphertext of whole 16 byte blocks, and a length prefix
  that leaves 12 to 1024 bytes of padding. any failure throws `SecurityCheckException` and the
  push is not shown. whether telegram's push padding always stays in that range could not be
  checked against a real push (no fcm project here); the page asks for the mtproto checks
- socket deadlines (journal 0147, review M1): a blocking socket read or write ignores
  cancellation, so a `withTimeout` around one never fired, and a peer that accepts tcp and then
  stays silent (a proxy, a `tg://proxy` link to a tarpit, the path) held a thread and a socket for
  good. `TcpConnection` closes its socket when the caller of a read or write is cancelled, as the
  connect already did; a write that sends nothing for 30 s (16 kib a step, so a slow link that
  moves is not cut) closes it too, so a peer that stops reading cannot hold the session actor;
  `MtProtoTransport.connect` gives the handshake after the tcp connect (socks5, fake tls) 10 s in
  all; `pingProxy` ends within its timeout with `TransportClosedException`, not a
  cancellation the app's catch would rethrow. reads keep no idle timeout: an idle connection is
  the session's to judge (pings, `answerTimeoutMillis`). `soTimeout` was not taken: it covers no
  write and ends a read only by polling
- fake tls frames (journal 0147, review L3) grow as their records arrive, like plain frames since
  journal 0131: the frame length inside an `ee` proxy's records is as forgeable (aes-ctr flips
  bits) and used to allocate up to 16 mib at once
- cdn calls (journal 0147, review L11) have 30 s each, the connect and the key exchange included;
  a cdn that never answers `upload.getCdnFile` fails like any other cdn failure and the download
  goes on at the master dc. 30 s covers two 512 kb parts on one of four cdn sessions at 256 kb/s,
  below which a download goes back to 128 kb parts (journal 0152); a cdn slower than that only costs speed
- schema text (journal 0180, review M3 of 18 november) goes into kdoc lines and identifiers of the
  generated code, so `TlParser` and `scripts/update-schema.py` take only a strict tl grammar: ascii
  names, the tl punctuation, and no `/`, `*/`, backtick, `$`, quote or backslash. a schema that
  needs more fails the build instead of reaching the source; `KotlinGenerator` checks each line
  again before it writes the kdoc (journal 0193)
- recovery from an unknown constructor (journal 0162, review L9 and L10 of 18 november) takes an
  element's end only when no other candidate end decodes too, since the unknown element may hold
  bytes a chat peer chose, and re-decodes at most about 64 mib (4 to 256 decodes by size). the
  vectors of one reader hold at most 1048576 elements: the 4 bytes of a boxed int cost about 24
  on the heap, and 32 mib unpacked from a small `gzip_packed` were about 200 mib. each vector counts
  as one element more, so empty vectors, a list each, are bounded too (journal 0192)
- session files (journal 0181, review L1, L19 and L20 of 18 november): only a bad gcm tag, an
  unknown format or contents that do not decode make `EncryptedSessionStorage` give up on a file,
  and then it moves the file aside to `<file>.unreadable` instead of letting the next save replace
  it; any other failure of the key throws from `load`, since on android a key store error may
  pass and a null would make the client overwrite a good session with a new key. `AtomicFile`
  deletes the temporary files of killed processes (a minute old on read, all on delete) and locks
  per file for the whole process; `SessionStorage.update` gives `applyDcUpdate` a load and save in
  one turn with the client's saves
- `pingProxy` (journal 0161, review M1 of 18 november) refuses an answer over 4096 bytes before
  decoding it, the cap of the key exchange (`MAX_PLAIN_ANSWER_BYTES`): the answer to an unencrypted
  `req_pq_multi` through a proxy is the proxy's to write
- addresses (journal 0163, review L11 and L12 of 18 november) are parsed by `ipLiteral`, never by
  `InetAddress.getByName`, which looks up any text it cannot parse: behind socks5 a dc address with
  a `:` is an ipv6 literal or refused, and dc options that are no ip literal are dropped. a name is
  looked up outside the connecting coroutine, within the connect timeout, since the lookup blocks
  and ignores both cancellation and a closed socket
- update state ahead of the server (journal 0166, review L15 of 18 november): a pts, qts or seq above
  the server's at two state checks in a row is replaced by the server's and caught up from with a
  difference; one check is not proof, since a push applied right after the server's answer is ahead
  of it for a moment. android ignores a plaintext update state file unless asked to migrate it

## blockers

### no login on the test servers

`auth.signIn` on the test servers answers `PHONE_CODE_INVALID` for `99966XYYYY` numbers with
the documented code (dc number repeated), for every dc, both code lengths and both published
sample api ids (tdesktop test-only id, tdlib example id); see journal 0017. as of 2026-10
telegram does not let accounts log in on the test servers at all, a personal api id included.
everything without a login still works there (key exchange, temporary key binding,
`auth.sendCode`, `PHONE_MIGRATE_X`). logged-in behaviour (updates, downloads, uploads, cdn,
logout elsewhere) is covered by `FakeCluster` only and checked against the spec pages;
`ClientIT.loginMessagesAndFiles` stays skipped

### test dcs 4 and 5

`help.getConfig` on the test servers lists only dcs 1, 2 and 3 (2026-10-02). production has five
dcs; `TelegramServers.productionDcs()` contains all five and the client uses whatever dcs the
config announces
