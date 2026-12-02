# 0230. a download session leaves a dead connection at once and keeps a busy one

## what

- `DcAnswers` (ktproto-session, `@InternalKtprotoApi`), one per dc in `TelegramClient`, shared by the main and file sessions
  of the dc: what they sent that the server answered (a result, a pong, a quick ack), counted a second after its answer
  came. a file session whose connection gets nothing at all after a call (`stall`, "nothing arrives") waited on it up to
  60 s (0224); now it closes it and dials again at the answer timeout when the dc answered its other sessions something
  they sent after its call ("nothing received … while the dc answers its other sessions, reconnecting"). its calls go on as
  after any ended connection: what the server did not confirm waits for the new connection's answer (`HELD`) and goes
  under its msg_id. with nothing answered on the dc, a stall of the whole link, it still waits on its connection
- `MtProtoSession`: the wait for the pong of a call's ping is extended, like for the bytes of a longer frame still arriving,
  when a message on the connection answered something the session sent since the last look (a result, an ack, a pong:
  what sets `answeredSomething`, kept as `probeAnswered`). before, a new message since the ping (`probeFresh`) sent the
  session straight to `stall` at the deadline, even with the next part's bytes coming in. pushes alone still do not extend
  it, so a stalled uplink under a downlink of pushes is found as in 0224
- testing: `LatencyProxy.downBytes`, the bytes delivered toward the client, to count what came down twice, and
  `SessionBehaviour.silenceOnNextRpc`: the connection whose next payload carries that rpc takes it without a quick ack,
  runs and answers nothing, sends nothing more and stays open, a flow dropped as the call went out

(0229 is the prebuilt libraries and documentation site, `build/publish`)

## why

tester ShprotQuartz on miogram 0.2.8 (ktproto a2bbac6): "what's going on with download speed?!"; 0.2.7 (ktproto af05f9d)
was fine. `Files.kt` and `FloodGate.kt` did not change between the two, the sessions did (0224, 0226). his log
(`/Users/ian/miogram/.qa/dlspeed-log/`, prod 0.2.8-1ef6701, wifi with a vpn, dc 2):

- `download done 98db7b: 105563 KB in 148885 ms, 0.7 MB/s, 256 parts of up to 1024 KB, 5.6 in flight on average (at most 8)`
  (logcat 23:34:21); a 6.4 mb video earlier came at 2.7 mb/s. at 23:33:01.94 two download sessions each sent a
  `GetFile` of the file with its ping, and nothing came back on their connections:

  ```
  23:33:05.941  no pong 4001 ms after a call (srtt 250 ms, rttvar 3 ms), nothing arrives: the file session waits on connection 1
  23:33:05.944  no pong 4001 ms after a call (srtt 259 ms, rttvar 16 ms), nothing arrives: the file session waits on connection 1
  23:33:06.900  no pong 4000 ms after a call (srtt 249 ms, rttvar 9 ms), nothing arrives: dialing a second connection beside connection 2
  23:33:07.775  1 calls moved from connection 2 to connection 3
  23:33:11.942  no pong 10002 ms after a call … (18, 28, 40 and 54 s the same, both sessions)
  23:34:11.947  nothing received 70004 ms after a call, reconnecting
  23:34:11.949  nothing received 70009 ms after a call, reconnecting
  23:34:12.923  2 calls held since the stall go on connection 2
  ```

  the main session's connection had died at the same moment (its `SetTyping` of 23:33:02.9 got nothing); its second
  connection answered within 0.9 s (23:33:07.775), and a third download session got a part every second all along
  (`<- result File` at 02.66, 04.03, 04.98, 06.37, 07.42 …). the path worked; only those flows were gone. the two sessions
  waited the 60 s of 0224 on them, and the file's parts past them filled the window of 12 mb: one `result File` between
  23:34:00 and 23:34:10. the same 70 s wait came at 21:27:11 (to 21:28:21) and 22:21:58 in his two processes. 0224 made a
  file session wait on a connection that gets nothing, because in a stall of the whole link a second connection got nothing
  either and counted as a failed media address; before 0224 the session closed such a connection after its answer timeout
  (15 s or more)
- six "though messages arrive: the uplink stalls" stalls, among them 23:33:29.266 (srtt 650 ms) on the download session that
  took the chat's thumbnails beside the file's 1 mb parts: the quick ack of its ping's payload came after 4513 ms, behind
  parts, while results kept coming on it. that is the second cause below; the matrix shows what it costs
- 126 `FLOOD_WAIT_3` to `_9` on `GetFile` (most in the previous process, 21:20–22:06), each holding every `GetFile` of the
  client (`FloodGate`, unchanged since 0.2.7); no `FILE_MIGRATE`, no cdn redirect

the second cause: 0224 made only the probe's pong answer the probe, with a wait of `srtt + 4 rttvar` from 4 s. a download
session's `srtt` comes from its first pongs on an idle connection (about 200 ms), so its wait is the 4 s floor; with several
files at once (the app runs up to five small and two large ones per dc, each with 8 parts in flight on the same four
download sessions) a call's ping went out behind three to seven parts on its connection, and its pong came only after
them: 7 s at a quarter of 4 mbit/s. the first of those parts arriving set `probeFresh`, and at the deadline `stall` took
the busy downlink for a stalled uplink, dialed a second connection and moved the calls the server had not quick-acked yet
(their quick acks queued behind the same parts) to it under their msg_ids, and the server answered them a second time: up
to 1 mb a part. each new connection's pong then waited behind the old one's parts, and the next stall came. from the
protocol log of two 10 mb files at 1 mbit/s and 200 ms (4 parts in flight per session), main a2bbac6:

```
6619 -> ping_delay_disconnect (msg 6b10501a48f5c28c, seq 11)
6619 -> GetFile (msg 6b10501a48f5c290, seq 13)
10783 <- result File
14624 no pong 8001 ms after a call (srtt 204 ms, rttvar 77 ms), though messages arrive: the uplink stalls: dialing a second connection beside connection 1
14628 connection 2 opened beside connection 1
14985 2 calls moved from connection 1 to connection 2
...
27348 no pong 12358 ms after a call (srtt 4095 ms, rttvar 6739 ms), though messages arrive: the uplink stalls: dialing a second connection beside connection 2
```

at 6619 + 4000 a part was still coming in and nothing new had arrived, which extended the wait; at 10783 a part ended
(`probeFresh`), and at 14624 the next part's bytes were arriving, yet the session hedged. 45 such stalls in that download,
49 connections and 9.2 mb of 20 mb received twice. one file alone keeps two parts per session, and the pong comes right
behind the one part ahead of it: no stall at any rate measured, which is why one download on a clean link looked fine

## verification

measured on the build pc with a throwaway `DownloadLinkMatrixTest` (not committed): `FakeCluster`, every dc behind a
`LatencyProxy` with `downBytesPerSecond` set after the login, `SessionConfig(fetchFutureSalts = false)` as the app, and
`downloadFile(location, dcId = 2, size)` as miogram's `MediaRepository` calls it, 20 mb in all. 21a438f (before 0224 and
0226), 430d17b (before 0224, with 0226) and main a2bbac6 ran at once, each in its own gradle; the busy connection part of
this change alone later (no connection dies on these links, so the dead connection part has nothing to act on).
each cell: time, over the time of the bytes at the link rate, then for main and this change the bytes received beyond
the file's, the connections opened during the download (4: the download sessions) and the stalls (`no pong` lines)

one file of 20 mb (two parts in flight per session):

| link | 21a438f | 430d17b | main a2bbac6 | this change |
|---|---|---|---|---|
| 1 mbit/s, 60 ms | 168.1 s, 1.00 | 168.1 s, 1.00 | 168.1 s, 1.00; +26 kb, 4, 0 | 168.1 s, 1.00; +26 kb, 4, 0 |
| 1 mbit/s, 200 ms | 168.2 s, 1.00 | 168.2 s, 1.00 | 168.2 s, 1.00; +26 kb, 4, 0 | 168.2 s, 1.00; +27 kb, 4, 0 |
| 4 mbit/s, 60 ms | 42.1 s, 1.00 | 42.1 s, 1.00 | 42.1 s, 1.00; +26 kb, 4, 0 | 42.1 s, 1.00; +26 kb, 4, 0 |
| 4 mbit/s, 200 ms | 42.2 s, 1.01 | 42.2 s, 1.01 | 42.2 s, 1.01; +26 kb, 4, 0 | 42.2 s, 1.01; +26 kb, 4, 0 |
| 20 mbit/s, 60 ms | 8.47 s, 1.01 | 8.47 s, 1.01 | 8.46 s, 1.01; +5 kb, 4, 0 | 8.49 s, 1.01; +5 kb, 4, 0 |
| 20 mbit/s, 200 ms | 8.88 s, 1.06 | 8.90 s, 1.06 | 8.89 s, 1.06; +5 kb, 4, 0 | 8.70 s, 1.04; +5 kb, 4, 0 |
| 100 mbit/s, 60 ms | 1.81 s, 1.08 | 1.83 s, 1.09 | 1.88 s, 1.12; +5 kb, 4, 0 | 2.00 s, 1.19; +5 kb, 4, 0 |
| 100 mbit/s, 200 ms | 2.08 s, 1.24 | 2.10 s, 1.25 | 2.07 s, 1.23; +5 kb, 4, 0 | 2.36 s, 1.40; +5 kb, 4, 0 |

files at once (the app downloads several per dc at a time), 20 mb in all:

| link, files | 21a438f | 430d17b | main a2bbac6 | this change |
|---|---|---|---|---|
| 1 mbit/s, 200 ms, 2 × 10 mb | 168.2 s, 1.00 | 168.2 s, 1.00 | 242.4 s, 1.44; +9.2 mb, 49, 45 | 168.2 s, 1.00; +23 kb, 4, 0 |
| 4 mbit/s, 200 ms, 2 × 10 mb | 42.4 s, 1.01 | 42.4 s, 1.01 | 42.4 s, 1.01; +22 kb, 4, 0 | 42.4 s, 1.01; +22 kb, 4, 0 |
| 20 mbit/s, 200 ms, 2 × 10 mb | 8.72 s, 1.04 | 8.76 s, 1.04 | 9.49 s, 1.13; +2.0 mb, 5, 1 | 8.67 s, 1.03; +5 kb, 4, 0 |
| 4 mbit/s, 60 ms, 4 × 5 mb | 42.1 s, 1.00 | 42.1 s, 1.00 | 47.7 s, 1.14; +2.8 mb, 14, 10 | 42.1 s, 1.00; +20 kb, 4, 0 |
| 4 mbit/s, 200 ms, 4 × 5 mb | 42.2 s, 1.01 | 42.2 s, 1.01 | 48.7 s, 1.16; +3.3 mb, 12, 8 | 42.2 s, 1.01; +20 kb, 4, 0 |
| 20 mbit/s, 200 ms, 4 × 5 mb | 8.66 s, 1.03 | 8.66 s, 1.03 | 8.67 s, 1.03; +13 kb, 4, 0 | 8.66 s, 1.03; +12 kb, 4, 0 |

no tree asked the server for a part twice (`FakeCluster.downloadedOffsets` held each offset once per file): the bytes
beyond the file on main are the moved calls, sent under their msg_ids and answered again from the server's cache (44, 1,
10 and 8 "calls moved" lines in the four rows that stalled). one 1 mb `upload.getFile` on a 4 mbit/s downlink at 200 ms took
2.37 s and did not stall in any tree: its ping went in the same container and the pong came first (202 ms); with four more
on the same session after it, 5 mb came in 11.2 s (11.9 s with this change), no stall either

red first for the busy connection, on main a2bbac6 with only the test
(`TransferSpeedTest.filesDownloadingTogetherOverASlowDownlinkGoAtItsPaceOnTheirConnections`: four 3 mb files at once,
4 mbit/s, 200 ms) and `LatencyProxy.downBytes`:

```
./gradlew :ktproto-client:test --tests '*TransferSpeedTest*'
4 tests completed, 1 failed
AssertionFailedError: connections opened ==> expected: <4> but was: <12>
transfer speed: 4 downloads together at 4 mbit/s (25165 ms of downlink), 15285348 bytes received 12288 KB in 31009 ms
```

red for the dead connection, the pattern of the tester's log, on the busy connection part alone
(`aDownloadSessionWhoseConnectionDiesIsDialedAgainWhileTheOthersBringTheirParts`: a 16 mb file at 20 mbit/s and 200 ms;
after 2 mb the newest download connection of dc 2 delivers nothing from the next bytes its session writes, a call):

```
./gradlew :ktproto-client:test --tests '*TransferSpeedTest.aDownloadSession*'
AssertionFailedError: the rest of the download took 77242 ms after a connection died
transfer speed: download after one of its connections died, 7 connections 14336 KB in 77242 ms
```

green, with both parts, before the rebase on 2bab07c: `:ktproto-session:test :ktproto-transport:test :ktproto-client:test`
`BUILD SUCCESSFUL in 10m 42s`, session 111, transport 33, client 326 tests, 0 failed; the dead connection: `14336 KB in 9664
ms`; the downloads together: `12595208 bytes received 12288 KB in 25402 ms`

after the rebase on 2bab07c, the same three suites: session 111, transport 33, client 326 tests, 1 failed:
`aDownloadSessionWhoseConnectionDiesIsDialedAgainWhileTheOthersBringTheirParts`, `the rest of the download took 32935 ms
after a connection died` (bound 20 s). six runs of it alone right after, with the protocol log: 10489, 11309, 11201, 9999,
9713 and 11132 ms, each with `nothing received 8001 ms after a call while the dc answers its other sessions, reconnecting`
and `1 calls held since the stall go on connection 2` about 9 s after the drop. the slow run had no log; 33 s is the 30 s
rule for a connection without a ping out (`no data for 30 s`), so the dropped write may have carried no call there (see
left). `UploadPaceTest` and the photo stall in that run: 59.3 s, 273 kb, the read 0.49 s after the stall; 58.8 s,
243,904 bytes

100 mbit/s again, main a2bbac6 and the busy connection part one after the other, three times each: 2081, 2061, 2115 ms
and 2096, 2120, 2231 ms (60 and 200 ms) on main, 2080, 2232, 2225 ms and 2103, 2293, 2305 ms with the change; no stall in
either, the part's only work there is a flag set per message

0224's numbers stay: its stall tests (`anUplinkStallMovesSmallCallsToANewConnectionWithinSeconds`,
`aConnectionThatStillReceivesIsKeptWhileNoUplinkWorks`, `aFrameStillArrivingIsNoDeadConnection`, ...) pass, the photo of
the tester's link (`aPhotoOverATwelveKilobyteUplinkGetsUpSoonAfterA36SecondStall`) took 58.8 s with 243,904 bytes up in
0224 and 58.8 s with 243,904 now, `UploadPaceTest`'s stall 59.3 s, 273 kb, the read 0.49 s after it, as in 0224

miogram c359b43ef against the busy connection part (its included build, on the build pc): `:app:testSandboxDebugUnitTest --tests
'*FileDownloadTest' --tests '*MusicBackgroundTest' :data:ktproto:testDebugUnitTest --tests '*MediaStreamTest'`: `BUILD
SUCCESSFUL in 4m 23s`, `FileDownloadTest` 11, `MusicBackgroundTest` 3, `MediaStreamTest` 3, 0 failed; the same against
both parts after the rebase: 11, 3 and 3, 0 failed

the dead connection test first dropped the newest proxy connection of dc 2 at the next bytes its session wrote, which
could be an ack alone: then no ping waited for its pong and only the 30 s rule ended the connection (the 33 s run above).
the fake server now takes the drop at a payload that carries an `upload.getFile` (`silenceOnNextRpc`), as in the tester's
log, and the test prints the protocol log when it fails. on the build pc while it ran other builds, 10 runs of it alone:
9284, 9831, 9574, 9483, 9335, 9606, 9621, 7048, 9451 and 9339 ms, 10 passed; `:ktproto-session:test :ktproto-client:test`
once: session 111, 0 failed; client 326, 1 failed (9344 ms for this test), `DownloadTest.aMediaAddressThatWorksBetweenSilentConnectionsKeepsTheFileSessions`
(`every file connection went to the media address ==> expected: <11> but was: <12>`), the test journal 0224 saw fail
once in a full run on its own branch; 5 runs of it alone after: 5 passed

## left

- the calls moved to a second connection after a real stall are those the server did not quick-ack; on a busy downlink
  their quick acks may still be queued behind parts, so a download session that does stall can still get a part twice
- a session's `srtt` comes from pongs that may wait behind its own answers; the extension above makes that matter less, the
  wait itself still starts from the floor on a fresh download session
- a file session whose connection dies with parts out and no call after (no ping waiting for its pong) is still found
  only by the 30 s rule for a connection that receives nothing, as in 0.2.7. a ping when calls are out and nothing came
  for an answer timeout would find it in about 8 s, but on a slow uplink that ping queues behind a part and its stall
  could close an upload connection mid-part, so it needs its own look at the upload tests
