# 0214. a file session falls back from a dead media address to the regular one

## what

- `MediaRoute` (`DcAddresses.kt`), one per file session (download and upload): counts the session's dials onto a media
  address that failed (no address connected) or gave a connection that read nothing before it ended (judged by the dial
  after it, `MtProtoTransport.bytesRead == 0`, the rule of the dialer's "sent nothing" and of 0210). after 2 in a row
  (telegram desktop's `kMediaConnectTimeoutsBeforeFallback`) the session dials the dc's regular addresses
  (`fileAddresses(…, regular = true)`: the same ip version rule as 0209) for the rest of its life, with the log line
  "the media address of dc N failed 2 times in a row (nothing read | no connect): this file session goes over the regular
  address, with a temporary key of its own". a media connection that read a byte starts the count over. a dial whose
  connection the session closes at once because the main session moved to the other ip version counts for nothing
- the next session starts on the media addresses again: the file sessions close after `fileSessionIdleMillis` without a
  call (60 s by default), so the next download after a pause tries media first, as telegram desktop's counter lives in
  its session too
- the temporary keys: nothing new. `MtProtoSession` already makes a key of its own for an address of the other kind than
  the one its key was made for (`madeForOtherAddress`, "the temporary key is for dc -2, dialed dc 2: making one for it")
  and binds it to the dc's permanent key with `auth.bindTempAuthKey`; the stored keys are per handshake dc id, so the
  media one (-2) stays for the next session and the new regular one replaces the stored one of dc 2 (a bound key of the
  same permanent key, which the next main session may resume). the permanent key is per dc and serves both routes
- parts in flight go on: the session sends what was unanswered again on the new connection, as after any reconnect
- untouched: the main session, cdn sessions (`CdnConnections` dial the cdn dc's addresses, no media kind), the permanent
  key exchange (regular address as before), `MTPROTO_CLUSTER_INVALID`
- testing: `LatencyProxy.refuseNext` (closes only the next N connections) and `quietLinks` (open connections that have
  not delivered a byte yet); `DownloadTest`'s `test` takes a `storage`

## why

journal 0199 took away the old fall back (an unreachable or silent media address went to the regular address with a
regular temporary key) so that file sessions stay off the main dc, and 0209/0210 then fixed which ip version and how
fast they redial. what was left: a network or vpn that blocks the media ips or ends every connection to them (the
testers of 0209/0210 and `/tmp/conndrop.md`: a sing-box style vpn ending ~40 % of all connections silently, media and
regular alike) leaves the file sessions dialing the media address once a second for as long as it stays dead, every
download stalled while the main session works. telegram desktop's patch 0347 ("stalled media downloads fall back to
the regular connection") does the same after two connect timeouts on a `MediaCluster` dc, with a fresh temporary key on
the regular route and the counter reset by a connection on the media one. ktproto counts silent connections too: a vpn
on the phone takes every tcp connect, so a connect alone proves nothing there (0210), and every connection gets an
answer to something (a probe ping after a working connection, else the key exchange or the first call), so one that
read nothing within its life was not answered. two in a row keeps 0210's single silent closes on a working media path
from moving a session (the healthy test below)

## based on

- https://raw.githubusercontent.com/nitreojs/tele/main/patches/tdesktop/0347-fix-stalled-media-downloads-fall-back-to-the-regular.patch
  (`SessionPrivate::waitConnectedFailed`, `realDcTypeChanged`, `onConnected`)
- https://core.telegram.org/api/files (media dcs), https://core.telegram.org/constructor/dcOption (`media_only`),
  https://core.telegram.org/api/pfs (a temporary key per connection bound to the permanent key)
- journals 0199 (the fall back it removed), 0209 (ip version), 0210 (silent connections), 0153 (temporary keys per
  handshake dc id)

## verification

failing first (`./gradlew :ktproto-client:test --tests '*DownloadTest.aMediaAddress*' --tests
'*DownloadTest.fileSessionsStay*'`, mac, jvm, on 64dba73 with only the tests added): `4 tests completed, 2 failed`

- `aMediaAddressThatEndsEveryConnectionAtOnceFallsBackToTheRegularOne` (the media option behind a `LatencyProxy` with
  `refuse`): `no download in 20 s: the file sessions dial the dead media address only` (20.1 s)
- `aMediaAddressThatRefusesEveryConnectFallsBackToTheRegularOne` (the media option on a closed port): the same (21.1 s)
- `aMediaAddressThatWorksBetweenSilentConnectionsKeepsTheFileSessions` and `fileSessionsStayOnTheMediaAddressesWhenTheDc
  HasSome` passed, as they should (no fall back existed)

with the fix the four pass (0.45 s, 0.54 s, 0.75 s, 0.2 s). `aDownloadGoesOnOverTheRegularAddressWhenTheMediaOneDies
UnderIt` was written with the fix: 200 ms per part on the server, after the first part the media proxy refuses and drops
its links; the download completes, more connections reached the fake than media ones, the stored regular key (10002)
changes and the media one (-10002) keeps its bytes. its first version (drop at the third part, no part delay, keys
compared at once) failed once in the full class run (`the regular address got a temporary key of its own`): every part
had come before the drop and the key is stored asynchronously. against the fix with the switch disabled (`regular =
true` in `MediaRoute.failed` replaced by `false`) the three fall back tests fail (`no download in 20 s …`, `the download
stalled after the media address went dead`, ~20 s each) and the healthy one passes; with the reset taken out
(`failures = 0` dropped) the healthy test fails three runs out of three: `every file connection went to the media
address ==> expected: <8> but was: <12>`. with the fix the four new tests passed eight runs in a row

suites: `./gradlew --continue :ktproto-transport:test :ktproto-session:test :ktproto-client:test` (before the in-flight
test was reworked): transport 32, session 92 tests, 0 failures; client 296 tests, 1 failed: `UpdatesManagerTest.aManager
StartedBeforeTheStoredSessionLoadsFollowsTheLogin` with `java.nio.file.FileSystemException: …/ktproto….session: No space
left on device` (the mac's disk had 550 mb left); `./gradlew :ktproto-client:test --tests '*UpdatesManagerTest'` again:
`BUILD SUCCESSFUL in 1m 16s`, 48 tests, 0 failures. the same three suites after the rework: `BUILD SUCCESSFUL in 3m
42s`, transport 32, session 92, client 296 tests, 0 failures (`DownloadTest` 44, `ParallelSessionsTest` 5)

## left

- the switch holds for the session's life: a media path that comes back is used again only by the next session (after
  `fileSessionIdleMillis` without calls). a session busy for hours stays on the regular address; telegram desktop's
  stays too
- a file session on the regular address is a second session of the login talking to the main dc, which 0199 avoided.
  telegram's 406 page names file sessions on media dcs as exempt and says nothing of file sessions on regular ones;
  telegram desktop and android open download sessions on regular addresses whenever a dc has no media ones, so
  `AUTH_KEY_DUPLICATED` is not expected from them [INFERENCE: not observed against telegram]. the fake's
  `rejectParallelMainSessions` exempts file transfers likewise
- each new session spends its two failures before it falls back: about 2 s of silent connections on a vpn that ends
  them (0210's 1 s waits), 2 × the 5 s connect timeout plus the backoff on a black hole
- Miogram (`ktproto-poc`) was not built against this tree; nothing public changed
