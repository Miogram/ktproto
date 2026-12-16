# sessions and dcs

telegram runs several data centers (dcs), and an account lives on one of them, its home dc.
ktproto keeps one auth key per dc, opens sessions to the dcs it needs, moves the login between
them, and stores everything that lets the next start skip the key exchange and the login. this
guide covers what is stored and where, how keys and connections behave, and what an app sees
when something goes wrong.

## session storage

`ClientConfig.storage` decides where a client keeps its `StoredSession`: the home dc, the auth
key of each dc, the logged-in user, salts, dc addresses, the last config and the push secret.
whoever holds these bytes holds the login, so pick the storage with that in mind.

| storage | where | use it for |
|---------|-------|------------|
| `InMemorySessionStorage` | memory | tests, short-lived tools; the default |
| `FileSessionStorage` | a plain file | jvm tools on a machine you control |
| `EncryptedSessionStorage` | a file sealed with aes-256-gcm under a `SecretKey` you provide | jvm apps |
| `androidSessionStorage` | `noBackupFilesDir`, sealed under an android keystore key | android apps (`androidClientConfig` uses it) |

all file storages write atomically through a temporary file, sync, and create the file readable
by its owner only. a session can also be kept anywhere else by implementing `SessionStorage`
(`load`, `save`, `clear`; implementations are called from several threads).

the encrypted storages have a few extra rules:

- a plain file in their place loads as no session, since a planted file would carry someone
  else's keys. pass `migratePlaintext = true` once if your app stored plain sessions before;
  the file is then encrypted on its first load
- a file that can never be decrypted again (the keystore key is gone, the file was tampered with)
  is moved aside to `<name>.unreadable` and the user logs in again; a keystore error that may
  pass is thrown from `connect` and the file is left alone
- only they receive bound temporary keys (`SessionStorage.keepsTemporaryKeys`), so a restart
  goes on with the same keys without a new exchange; a plain storage never sees them

on android, the update state, the peer cache and secret chats have encrypted storages of their
own (`androidUpdateStateStorage`, `androidPeerStorage`, `androidSecretChatStorage`), see
[android](/guide/android).

### format stability

the stored session is a small versioned binary format. every ktproto release reads the files of
every earlier release and writes its own version, so updating the library keeps users logged
in. the other direction is not promised: after a downgrade, an older release may not read a
newer file and then starts without a session (a new login). keep that in mind before rolling
back a release.

## perfect forward secrecy

[perfect forward secrecy](https://core.telegram.org/api/pfs) is on by default
(`ClientConfig.perfectForwardSecrecy`). the permanent auth key of a dc is used only to create and
bind temporary keys; every message is encrypted with a temporary key, so someone who steals the
permanent key later cannot decrypt traffic recorded before.

- each temporary key lives 24 hours and is bound with `auth.bindTempAuthKey`
- the next key is made about an hour before the end on a second connection and taken over
  without dropping calls
- a temporary key the server lost (transport error `-404`) is simply replaced; the login stays
- if telegram no longer knows the permanent key, the client creates a new one; on the home dc
  that ends the login (see [logout](#logout-and-authorizationchanged))

turning pfs off saves one key exchange and one round trip per connection, but costs more than
secrecy: without it, an unauthenticated `-404` from anyone on the network path can make the
client drop its permanent key, and on the home dc its login. leave it on in apps.

## dc migration

a call can be answered with a `303` error that names another dc. `TelegramClient.invoke`
follows it:

| error | what happens |
|-------|--------------|
| `PHONE_MIGRATE_X`, `NETWORK_MIGRATE_X`, `USER_MIGRATE_X` | the home dc becomes X (`ClientEvent.HomeDcChanged`) and the call is repeated there |
| `FILE_MIGRATE_X`, `STATS_MIGRATE_X` | the call is repeated on dc X, the home dc stays |

before the first call on another dc of a logged-in user, the client moves the authorization
there with `auth.exportAuthorization` and `auth.importAuthorization`; concurrent calls wait for
one transfer. to call a specific dc yourself, use `invokeOn(dcId, function)`. a `MigrateException`
reaches your code only if it cannot be handled this way.

the client starts with the built-in addresses of the production or test dcs and replaces them
with those of `help.getConfig` on `connect`. the config is fetched again when it expires and is
stored, so the next start returns the last one at once and refreshes it in the background. each
dc is dialed over all its addresses, ipv4 before ipv6, raced a moment apart, starting with the
address that worked last.

## file sessions and media dcs

downloads and uploads do not share the main session. each dc gets up to four download and four
upload sessions (eight each with `TransferOptions(unthrottled = true)`), so a big transfer never
blocks a message send.

- file sessions dial the dc's `media_only` addresses first, as telegram's apps do, and fall back
  to the regular addresses when those fail or stay silent
- they open on demand and close after `ClientConfig.fileSessionIdleMillis` (60 s) without a
  call; main sessions stay open
- they share the dc's auth key and temporary keys, so opening one costs no new login

see [files](/guide/files) for the transfer api itself.

## cdn downloads

popular files may be served by a [cdn dc](https://core.telegram.org/cdn). `downloadFile` allows
that by default (`cdn = false` turns it off). cdn parts arrive encrypted and every part is
checked against the sha-256 hashes of the master dc before it is emitted. cdn keys live in
memory only. any cdn failure (unreachable, expired token, bad hash, no answer within 30 s) moves
the rest of the download back to the master dc, so a broken or hostile cdn costs speed, never
the file.

## reconnects

sessions reconnect by themselves. calls made while there is no connection wait; calls the
server did not confirm are sent again on the next connection, and none is ever sent twice on the
same one.

- a connection is checked with pings every 20 s; one that stays silent is replaced. a call also
  takes a ping along, so a dead connection is noticed within seconds of using it
- failed connects back off from 1 s up to 30 s, with some randomness so the sessions of a dc do
  not dial together
- after a reconnect of the home connection the client emits `ClientEvent.UpdatesGap` and an
  `UpdatesManager` catches up with `updates.getDifference`

an app can help:

| call | when |
|------|------|
| `reconnectNow()` | the default network changed: replace every connection now |
| `retryNow()` | the network may be back: end the backoff waits, leave working connections alone |
| `checkConnection()` | the app came back to the foreground: ping every connection now |
| `disconnect()` / `connect()` | go offline in the background and come back without losing state |
| `close()` | done with the client for good |

on android, `client.watchNetwork(context)` calls the first two for you.

## flood waits

telegram answers too many calls of a method with `420 FLOOD_WAIT_X`. ktproto treats the wait
as applying to the method for every caller of the client:

- the call waits and is sent again; meanwhile other calls of the same method wait too instead
  of being sent, while other methods go on
- a call waits up to `ClientConfig.floodWaitThresholdSeconds` in total (60 s by default); a
  longer wait throws `FloodWaitException` with the remaining `seconds`
- `SLOWMODE_WAIT_X` is about one chat and goes to the caller at once
- `FLOOD_PREMIUM_WAIT_X` slows down file transfers of accounts without premium; the transfer
  waits and the client emits `ClientEvent.PremiumSpeedLimited` once, a cue to offer premium

## logout and authorizationchanged

`client.events` emits `ClientEvent.AuthorizationChanged(userId)` when the user logs in, and
`AuthorizationChanged(null, reason)` when the login ends:

- the app called `auth.logOut`
- a `401` logout error from the home dc while logged in: the session was ended on another
  device, the account was deleted or banned (`SESSION_REVOKED`, `AUTH_KEY_UNREGISTERED`,
  `USER_DEACTIVATED`, ...)
- `406 AUTH_KEY_DUPLICATED` twice for one call: telegram saw the login on two connections at once.
  the first one only makes the client bind new temporary keys and run the call again (see below)
- `forgetLogin()` after a `SESSION_REVOKE` push

the event comes once, before the error reaches the caller, wherever the error shows up first.
the client forgets the user and the keys of the other dcs; `UpdatesManager`, `PeerCache` and
`SecretChats` clear their state for that account. show the login screen.

`ClientEvent.AuthKeyReset(dcId)` says a dc's key was replaced; on the home dc that also means a
new login.

## one main session per key

telegram ends a login whose main session talks to the same dc over two connections at once. a main
session never sends its calls over two connections: when it dials a second connection past a
stalled one, only a ping goes on the new one until it answers, then the stalled one closes. two
`TelegramClient`s of one login in one process would talk over two connections, so ktproto refuses
it: while one client has the main session of a key and dc open, another client's call on it throws
`MainSessionTakenException`. use one client per login, or close the first before opening the
second.

with perfect forward secrecy a first `AUTH_KEY_DUPLICATED` drops the dc's temporary keys and runs
the call again on a newly bound one, since one is often a false alarm after a reconnect race; only the same
answer on the new key (or one without perfect forward secrecy) ends the login.

a second client that only helps (for example to fetch something for an account the app is not
showing) can set `ClientConfig.receiveUpdates = false`: its calls go out in
`invokeWithoutUpdates`, telegram never sends it updates, and an `UpdatesManager` refuses to start
on it.
