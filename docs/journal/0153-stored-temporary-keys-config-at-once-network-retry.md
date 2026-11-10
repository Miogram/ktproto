# 0153 - stored temporary keys, the config at once, a retry when the network is back

## what

the owner: "make ktproto connection more faster". measured first, on the owner's protocol log of
10 november (pixel 10 pro, wifi behind a vpn, ktproto 0.2.1) and on the pixel 3a (wifi behind a
vpn, the installed release 0.1.9-8db1e17 with ktproto 0.2.1)

where a cold start spends its time, the first connection of the process (ms after its first
network line):

| step | owner, median of 43-50 | 3a, runs 1-3 |
|---|---|---|
| tcp connect + `req_pq_multi` -> `resPQ` | 241 | ~95 / 392 / 332 |
| `resPQ` -> `req_DH_params` (pq, rsa) | 32 | 88 / 15 / 15 |
| `req_DH_params` -> `server_DH_params_ok` | 639 | 624 / 657 / 691 |
| `set_client_DH_params` -> `dh_gen_ok` | 100 | 106 / 149 / 142 |
| `auth.bindTempAuthKey` round trip | 109 | 108 / 149 / 112 |
| first answered call | ~1120 | ~1150 / 1362 / 1276 |
| first `messages.Dialogs` | ~1250 | ~1530 / 1907 / 1677 |

- every process start, every account's client and every file session (download, upload) made a
  new temporary key and bound it: about 1 s each before its first call. the owner's log has 52
  temporary key exchanges in 68 minutes (`temporary key: req_pq_multi`), each followed by a
  binding. the bound key of a session was handed on only to the next session of the same dc and
  kind in the same process
- `help.getConfig` went in the same container as the first call, but `connect()` returned only
  with its answer, and the app's repositories wait for `connect()`: the chats waited one more round
  trip
- the transport handshake costs nothing (the header or the obfuscation payload goes out with the
  first packet), there is no dns (dc addresses are ip literals), the known `dh_prime` skips miller
  rabin (journal 0148), `initConnection` already rides on the first call, and the addresses of a
  dc are raced with 250 ms between them (rfc 8305). the 10 s handshake deadline and the socket
  deadlines (m1) cost nothing on a working connection, and the backoff reset of l5 does not
  delay the first attempt
- resume after the background (the app disconnects after 15 s with the screen off) already went
  on with the kept key: `connecting` -> first answer 410 / 402 ms on the 3a, of which the vpn's own
  connect upstream is most (the tcp connect to the vpn returns in 5 ms)
- a network change behind a vpn: the default network is the vpn's and stays the same, so
  `watchNetwork` never called `reconnectNow` (no "reconnecting now" in either of the owner's
  logs); the sessions waited out their backoff. on the 3a with wifi off for 4 s the session
  connected 3.5 s after wifi came back, at the end of a 4 s backoff. the vpn also accepts every tcp
  connect at once and resets it later, so the dialer kept choosing the address that "connected"

what telegram android does (DrKLO/Telegram, `TMessagesProj/jni/tgnet`):

- `Datacenter::serializeToStream` writes `authKeyTemp` and `authKeyMediaTemp` with their ids, and
  `lastInitVersion`, so a restart sends its first request on the stored temporary key; the key is
  handed to `onHandshakeComplete` only after `auth.bindTempAuthKey` returned true, with
  `TEMP_AUTH_KEY_EXPIRE_TIME` 24 h (`Defines.h`, `Handshake.cpp`)
- `Datacenter::getAuthKey`: the generic, download and upload connections of a dc share
  `authKeyTemp`; media connections of a dc with a media address use `authKeyMediaTemp`
- `ConnectionsManager::setNetworkAvailable` connects the datacenters that wait as soon as the
  network is back; tgnet moves to the next address of a dc after a failed connection

the changes:

- `BoundTemporaryKey` carries the handshake dc id it was made for and is built by the client; the
  session emits `SessionEvent.TemporaryKeyChanged` when its bound key or salts change and
  `SessionEvent.TemporaryKeyLost` on -404 and `AUTH_KEY_PERM_EMPTY`. a kept key made for the
  other kind of address (media or regular) than the one dialed is not used there
- `TelegramClient` keeps the bound keys per handshake dc id in `StoredSession.temporaryKeys`
  (version 5) while logged in and gives them to every new session of that dc and address kind:
  the file sessions share the main session's key when the dc has no media address, and the first
  session after a restart sends its first call (with `initConnection`) in its first packet. on
  load a key past its expiry is dropped; a logout, a dropped permanent key and a lost key drop it
  too. only a storage with `keepsTemporaryKeys` (the encrypted one) gets them (see the addendum)
- `StoredSession.config`: the last `help.getConfig`. the first `connect` of a process and one
  after `disconnect` return the last config once the home connection is up and fetch an expired
  one in the background; a `connect` while connected still fetches one
- `Dialer`: an address whose last connection never received a byte goes after the others on the
  next dial
- `MtProtoSession.retryNow` and `TelegramClient.retryNow` end a reconnect wait without touching
  open connections or resetting the backoff; `watchNetwork` calls it when the default network
  turns validated or changes its transports, so wifi coming back under a vpn ends the wait

`StoredSession` version 5 cannot be read by older builds: an app downgraded after this version
ran loads no session and logs out. the format and the new api (`retryNow`, the session events,
`StoredTemporaryKey`, `SessionStorage.keepsTemporaryKeys`) make the next version 0.4.0

the pfs tradeoff: a temporary key used to live in the process's memory only; now it is also in
the encrypted session file until it expires, at most 24 h (`SessionConfig.temporaryKeySeconds`).
whoever gets the device's disk and its keystore, and has recorded the traffic, reads back to the
start of the stored key instead of nothing. the permanent key still never encrypts a message.
this is what telegram android does with `authKeyTemp`

## why

about 1 s of every cold start and of every new file session was a key exchange and a binding
that the official app does once a day; one more round trip was `help.getConfig`; and behind a
vpn a network change waited out the backoff

## based on

- https://core.telegram.org/api/pfs (temporary keys, `expires_at`, binding)
- https://core.telegram.org/api/invoking#saving-client-info (`initConnection` with the first call)
- https://core.telegram.org/api/datacenter (`help.getConfig`)
- https://www.rfc-editor.org/rfc/rfc8305 (happy eyeballs)
- DrKLO/Telegram `TMessagesProj/jni/tgnet/Datacenter.cpp` (`serializeToStream`, `getAuthKey`,
  `onHandshakeComplete`), `Handshake.cpp` (`auth.bindTempAuthKey` before the key is kept),
  `ConnectionsManager.cpp` (`setNetworkAvailable`), `Defines.h` (`TEMP_AUTH_KEY_EXPIRE_TIME`)

## verification

tests, run through the shared gradle lock in ktproto-poc (composite build):

```
/tmp/miogram-gradle.sh :ktproto:ktproto-session:test :ktproto:ktproto-client:test :data:ktproto:compileDebugKotlin --continue
ktproto-client: 224 tests, 0 failed
ktproto-session: 89 tests, 1 failed: FakeServerSessionTest.answersToServiceMessagesAreSentOnce,
  "cannot connect to 127.0.0.1:58649: Connect timed out" (a loopback connect during an app release
  build on the same 8 gb machine; the test is untouched and passed in the run before)
:data:ktproto:compileDebugKotlin: compiled
```

new tests: `TelegramClientTest.theNextStartGoesOnWithTheStoredTemporaryKeyAndConfig` (a restart
sends its first call without `req_pq_multi`, `bound temporary key`, `bad_server_salt` or
`help.getConfig` before it, `initConnection` rides along), `aStoredTemporaryKeyTheServerLostIsReplaced`
(-404 on the stored key, a new one stored, a logout empties them), `aPlaintextFileKeepsNoTemporaryKey`,
`aDeadFirstAddressDoesNotHoldUpTheConnection` (192.0.2.1 first: connected well under the 5 s
connect timeout; on this mac a local proxy accepts the connect and resets it, which is what made
the dialer rotation necessary), `DialerTest.anAddressThatConnectsButSendsNothingGoesLastOnTheNextDial`,
`FakeServerSessionTest.retryNowEndsAReconnectWaitAndLeavesAnOpenConnection`. adapted: a
disconnect during a first connect (a later one no longer waits for `help.getConfig`), the stale
salt and lost permanent key tests make a call after `connect`, a restart that must bind forgets
the server's temporary keys first, and dc 2's download session shares its main session's key

pixel 3a, wifi behind a vpn, the same account, 0.2.0-766ef0a release (before) and a release
build of the same trees with this change (after); cold start = `am force-stop`, `am start`, times
from the first network line of the process in the protocol log:

| | before (5 runs) | after (5 runs, after one warm-up start) |
|---|---|---|
| first answered call | 1189 / 3302 / 1977 / 1499 / 4235, median 1977 ms | 235 / 257 / 254 / 277 / 289, median 257 ms |
| first `messages.Dialogs` | 1685 / 3767 / 2563 / 2109 / 4691, median 2563 ms | 388 / 408 / 427 / 441 / 453, median 427 ms |
| key exchange + binding | in every run | none: `connected`, then `InvokeWithLayer > InitConnection > GetDifference` in the first packet |
| resume after 20 s with the screen off, `connecting` -> first answer | 343 / 285 ms | 280 / 430 ms |
| wifi off 4 s and on: on -> first answer | 3751 ms, at the end of a 4 s backoff | 2887 ms: "the network changed, connecting again" from the vpn's callback, the backoff would have run to 8 s |

the variance before is the vpn's connect upstream inside the key exchange (`resPQ` after 2.2 and
2.4 s in runs 2 and 5). resume already went on with the kept key in the process, so it stays
where it was. the network change is one run each and depends on when wifi was back; what it
shows is that the attempt follows the network callback instead of the backoff timer

## addendum: review findings

a read-only security review of the change found no high or medium finding and three lows, fixed
here before the commit:

- stored keys could outlive their expiry: `persist()` filtered nothing, a clock that was ahead
  when a key was made gave it an `expiresAtMillis` days away, and an expired key stayed on disk
  until the next save. now every save, load and resume takes only keys that have not expired and
  expire at most their lifetime plus a minute from now, none without pfs, and a save is scheduled
  for the first expiry
- `retryNow` could skip l5's wait: a call while connecting or connected stayed in the conflated
  channel and ended the next wait at once, and `watchNetwork` called it on every capabilities
  callback (signal strength included). now the channel is emptied when an attempt starts and when
  a connection ends, an attempt a retry starts comes at least `reconnectDelayMillis` after the one
  before, and `watchNetwork` calls it only when the same default network turns validated or runs
  over other transports (`NetworkChanges.onState`)
- a custom `SessionStorage` got the temporary keys. keeping them is opt-in now:
  `SessionStorage.keepsTemporaryKeys`, false by default, true for `EncryptedSessionStorage`
  (`InMemorySessionStorage(keepsTemporaryKeys = true)` for tests); `persist()` clears them for any
  other storage, which replaces the `FileSessionStorage` filter. the app's `RememberedSessionStorage`
  passes its storage's answer on (app journal 0665)

tests: `TelegramClientTest.expiredAndOverlongTemporaryKeysAreNeitherUsedNorWritten`,
`aStorageThatDoesNotKeepTemporaryKeysGetsNone`, `FakeServerSessionTest.retryNowWhileConnectedLeavesTheNextWaitAlone`
(and `retryNowEndsAReconnectWaitAndLeavesAnOpenConnection` with the floor),
`NetworkChangesTest.theSameNetworkRetriesOnlyWhenItComesBack`

```
/tmp/miogram-gradle.sh :ktproto:ktproto-session:test :ktproto:ktproto-client:test :ktproto:ktproto-android:test :data:ktproto:compileDebugKotlin --continue
BUILD SUCCESSFUL: ktproto-session 90 tests, 0 failed (the loopback timeout of the run before did
not come back); ktproto-client 229, 0 failed; ktproto-android 8 (testDebugUnitTest), 0 failed;
:data:ktproto compiled
```

the 3a numbers above were taken before this addendum; it changes nothing on a working
connection (the keys are within their lifetime, the app's storage keeps them)

## left

- the server time offset is not stored: a phone whose clock is off by more than telegram's
  window pays one `bad_msg_notification` round trip on a warm start (tgnet stores `timeDifference`)
- a -404 on a stored key waits out the first reconnect delay (1 s) before the new key: the l5
  backoff stays as it is, a server restart is rare
- a new session's dialer still starts with the first address of the dc even when another
  session's dialer found it silent
