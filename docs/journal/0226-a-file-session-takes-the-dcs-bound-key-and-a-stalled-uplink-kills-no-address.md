# 0226. a file session takes the dc's bound key, and a stalled uplink kills no address

## what

- `TemporaryKeys.boundKey(handshakeDcId)`: the bound temporary key of the same permanent key that the dc's sessions keep
  for that address. `MtProtoSession`, where it would make a temporary key on a new connection (none yet, a key of the
  other kind of address than the one dialed, one about to expire), first takes that one (`sharedKey`): a new server
  session on it (new session id, ids, acks and salts start over, unanswered calls go again with new ids, initConnection on
  the first call), nothing to bind, log line "going on with the bound temporary key of dc N another session uses" and
  "temporary key of dc N taken up, expires at …". not a key the server lost under this session (-404,
  `AUTH_KEY_PERM_EMPTY`: `keyLost` keeps its id), nor one within the last minute of its life. `TelegramClient` hands the
  stored key of that handshake dc id (`boundTemporaryKey`, the lookup the session's start used already). so a file session
  that leaves a dead media address (0214) goes on with the regular key the main session bound, as telegram android's
  generic, download and upload connections of a dc share its `authKeyTemp`; it makes a key only when none is bound
- `MtProtoTransport.bytesWritten`: the bytes of the frames whose write returned (the kernel or a vpn on the phone took
  them). nothing judges a connection alive by it. `silent(transport)` (`DcAddresses.kt`): nothing read and at most
  `QUEUED_WRITE_BYTES` (16 kb) written. the dialer's "sent nothing on the last connection, trying the next address
  first" takes only silent connections; `MediaRoute` counts a connection that read nothing after a larger write half a
  failure (it counts in halves, the fall back at 4 as before at 2 whole ones), so two of them no longer move a session, and
  logs "the media address of dc N failed in a row, last nothing read after a write of 128 kb: …"
- testing: `LatencyProxy`'s one uplink (`oneUplink`, journal 0227) carries nothing while `upStalled`: the credit it had
  saved before the stall (up to 4 kb) went through it, so pings, a key exchange and small calls passed a "stalled" uplink

## why

a tester on a phone vpn over russian mobile data (`/Users/ian/miogram/.qa/tester-1201/PLAN.md` §2.1, P2.1; logs `/tmp/tester2/`):
a 234 kb photo took 164.6 s. both upload sessions wrote their 128 kb part into the vpn at once (19:48:52.8), read nothing
within the answer timeout (15 s, then 43.7 s) and were ended; after two such connections `MediaRoute` took the media
address for dead (19:49:54.9, "failed 2 times in a row (nothing read)") although the same address answered later and the
downlink delivered pushes every 2–8 s the whole time. on the regular address the session needed a key of its own: six
exchange time-outs at 15 s per step and their backoff (4.6, 8.9, 16.3 s) later the keys were bound at 19:51:19.1 and
19:51:26.3, 84 to 91 s after the fall back; 0.2.7 spent 3 min 18 s the same way (14:15:05 → 14:18:23). the link had been
fine since 19:50:37; the exchange then took 1.3 s. his speed test afterwards: 4.45 mbit/s down, 0 up, 93 ms: the stalls
are on the uplink. a connection that read nothing after a large write shows an uplink that does not move, which ends
connections to every address alike; the regular address is behind the same uplink

the key: the main session's regular key was bound and stored all along (`stored.temporaryKeys[dc]`), and a new file session
on a dc without media addresses already started on it (journal 0153). only a session that moved there later did not look
it up. one temporary key used by several sessions is plain mtproto (one auth key, many session ids), and several temporary
keys bound to one permanent key at once is what ktproto does already (the media and the regular one, journal 0214)

why half and not nothing: a media address behind a black hole and an upload in flight looks the same from the client, and
without quick acks (plan P1.2) nothing tells them apart. counted half, a stalled uplink keeps the session on its address
for four connections in a row (with 0216's growing answer timeout about 15 + 30 + 60 + 60 s of nothing read at all), and
the fall back after them costs no key exchange now

## based on

- the plan and logs above; journals 0153 (temporary keys per handshake dc id, kept and resumed), 0210 (silent
  connections), 0214 (media fall back), 0216 (answer timeout), 0218 (a write's time counts against nothing)
- telegram android `Datacenter`: `authKeyTemp` shared by the generic, download and upload connections, `authKeyMediaTemp`
  for media (read for the plan, `agent://BeelinePlan.TgnetFacts`)
- https://core.telegram.org/api/pfs, https://core.telegram.org/method/auth.bindTempAuthKey,
  https://core.telegram.org/mtproto/description (session ids per auth key)

## verification

on the build pc through miogram's included build (`/tmp/wt-mediakeyreuse-app`, detached at miogram 79c06bded), jvm, on
ktproto 21a438f (with journal 0227's upload pacing):

- red, the new and changed tests on the code of 21a438f (`:ktproto:ktproto-client:test --tests
  '*DownloadTest.aMediaFallbackGoesOn*' --tests '*DownloadTest.aDownloadGoesOnOverTheRegular*' --tests
  '*UploadTest.anUplinkStall*' --tests '*DialerTest*'`, with a throwaway measuring test): `15 tests completed, 5 failed`
  - `aMediaFallbackGoesOnWithTheRegularKeyTheMainSessionBound`: `a file session made a temporary key for the regular
    address ==> expected: <2> but was: <6>` (`req_pq_multi` on dc 2)
  - `aDownloadGoesOnOverTheRegularAddressWhenTheMediaOneDiesUnderIt`: `the regular address got a temporary key of its
    own. Array elements differ at index 0`
  - `anUplinkStallUnderAnUploadKeepsTheFileSessionsOnTheMediaAddress`: `a file session left the media address ==>
    expected: <4> but was: <5>` (again with the proxy fix: `9 tests completed, 1 failed`, `UploadPaceTest` 6 passing)
  - `DialerTest.anAddressThatTookALargeWriteAndSentNothingBackStaysFirst`: `expected: <DcAddress(… 149.154.167.51 …)> but
    was: <DcAddress(… 2001:67c:4e8:f002::a …)>`; `aMediaConnectionThatReadNothingAfterALargeWriteCountsHalfTowardTheFallback`:
    `three connections that ended with a part on its way moved the session`
  - `TemporaryKeysTest.aSessionThatMovesToTheOtherKindOfAddressGoesOnWithTheKeyBoundThere` needs `TemporaryKeys.boundKey`
    and does not compile on the old code
- green: `:ktproto:ktproto-transport:test :ktproto:ktproto-session:test :ktproto:ktproto-client:test
  :app:testProdDebugUnitTest --tests app.miogram.MusicBackgroundTest --tests …ConnectionKeeperTest --tests
  …ConnectionStatusTest --tests …FileDownloadTest --tests …OutgoingUploadsTest :data:ktproto:testDebugUnitTest --tests
  …MediaStreamTest --tests …NetworkWatchTest --tests …OutgoingQueueTest --tests …OutgoingUploadsTest --continue`:
  `BUILD SUCCESSFUL in 12m 41s`; transport 32, session 99, client 327 (`UploadPaceTest` 6 among them), app 32, data 20
  tests, 0 failures (the throwaway measuring test included)
- on 4fe3bef, before the rebase, the same green set had one failure each in two runs, `DownloadTest.expiredFileReferences
  AreRefreshedOnce` and `aMediaAddressThatWorksBetweenSilentConnectionsKeepsTheFileSessions`; a throwaway test ran each
  20 times on the old code and on the new: `0 of 20 failed` all four times, so they are counted as the timing tests they are

effect, measured with the throwaway test (not kept): `FakeCluster`, each address of dc 2 behind a `LatencyProxy` of 100 ms
each way whose uplink is one queue of 12 kb/s (`oneUplink`), the main session on the regular one, default session
settings, a 234 kb photo, a 36 s stall of both uplinks (`upStalled`, with the fix above):

| scenario | before (21a438f) | after |
|---|---|---|
| upload sessions open on the media address, the stall from 8 s into the upload | 61.96 s, no fall back, no key exchange | 61.98 s, the same |
| media address refusing every connection, fresh upload sessions, the stall from the start | 65.0 s; the fall back at 6.4 s, exchange time-outs at 21.4 and 37.4 s, the key at 41.0 s; 6 `req_pq_multi`, 250 kb up | 65.6 s; the fall back at 6.4 s on the main session's key, 0 `req_pq_multi`, 311 kb up |

with 0227's pacing one 32 kb part is out at a time, so neither row piles copies into the stalled queue any more (on
4fe3bef the second row went from 57.1 s to 97.6 s with 740 kb up). in this model both rows end at the stall plus 20 s of
bytes at 12 kb/s: the key the old code made at 41.0 s came 0.7 s after the stall ended, the exchange's waits stayed at 1 s.
the gain of the key is the exchange that no longer fails during a stall and its growing waits after it (16.3–17.4 s in
the tester's log); the gain of the address rule shows where an upload part is out when the answer timeout ends a
connection (`anUplinkStall…`, 1 s timeout), not with the 15 s default and 32 kb parts here

## left

- each session still renews its own key ahead of expiry (`renewAtMillis` is taken over with the key, so the main session
  and the file sessions on its key make their next ones about together, each on a connection of its own while it goes on
  with the old key); a follower could take up the owner's next key instead
- the half count is a guess at the stall's length; quick acks (plan P1.2) would show whether the server got the part and
  let a stalled uplink count for nothing
- an upload part that never gets out still costs a connection per answer timeout, and each such connection leaves a copy
  of the part in the phone's uplink queue; with the key at once a part reaches that queue sooner. 0227's single 32 kb part
  keeps that to a few copies (311 kb up for 234 kb in the second row); plan P0.2 and P1.2 (quick acks) would end it
- every new file session spends its two failures on a dead media address before it falls back (0214), about 2 s each in
  the second row, where four sessions came one after the other
