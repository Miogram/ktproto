# 0257. a sign of life looked at again within a second

## what

- `MtProtoSession.onTick`: when a probe's wait ends with life on the connection (a long frame still arriving, or an
  answer to something the session sent), the probe is looked at again after `PROBE_RECHECK_MILLIS` (1 s), and each
  second after while bytes keep coming, instead of after another whole answer timeout. a step with no bytes, or with
  pushes alone, is the stall (`stall`). the first wait is the answer timeout as before

## why

a tester's log (miogram build 1908, xiaomi on wifi, miogram journal 1600): the main connection wrote a container with
the probe and a `upload.getCdnFileHashes` at 10:48:07.216; 7 ms later came the answer to another `getCdnFileHashes`
written 53 ms before the probe; then the uplink stalled. nine calls (`messages.getHistory`, `messages.sendMessage` …)
went out on it, one push came at 12.660, and the container was quick-acked 8458 ms after its write. at the 4 s deadline
(11.216) the bytes of that answer counted as life and the probe got another 4 s: `no pong 8003 ms after a call (srtt 52
ms, rttvar 0 ms), though messages arrive: the uplink stalls`. the second connection answered the moved calls within
200 ms. one answer that came at the start of the wait says nothing of the probe's write; a downlink busy with answers
(the parts of four downloads on a slow link) brings more bytes within a second, and keeps the pong behind them as before

## verification

failing first, the new test on 45ae807 with the main change left out, this mac:

```
timeout 1800 /Users/ian/.miogram-bridge/with-gradle-lock.sh ./gradlew :ktproto-session:test --tests 'cn.ellerotta.ktproto.session.FakeServerSessionTest.anAnswerToAnEarlierCallDoesNotHoldAStallForAWholeTimeout' --max-workers=1 --continue
stall seen 8000 ms after the probe
FakeServerSessionTest > anAnswerToAnEarlierCallDoesNotHoldAStallForAWholeTimeout() FAILED
  no pong 8000 ms after a call (srtt 0 ms, rttvar 0 ms), nothing arrives: dialing a second connection beside connection 1
```

this change:

```
timeout 1800 /Users/ian/.miogram-bridge/with-gradle-lock.sh ./gradlew :ktproto-session:test :ktproto-client:test --tests 'cn.ellerotta.ktproto.client.TransferSpeedTest' --tests 'cn.ellerotta.ktproto.client.UploadPaceTest' --max-workers=1 --continue
BUILD SUCCESSFUL in 7m 14s
stall seen 5000 ms after the probe
FakeServerSessionTest 56 tests, 0 failed (oneSlowAnswerDoesNotStretchTheNextStallDetection,
anUplinkStallMovesSmallCallsToANewConnectionWithinSeconds, aConnectionThatStillReceivesIsKeptWhileNoUplinkWorks among
them); TemporaryKeysTest 12, 0; MessageIdsTest 11, 0; the other session classes 33, 0; TransferSpeedTest 9, 0
(filesDownloadingTogetherOverASlowDownlinkGoAtItsPaceOnTheirConnections: 4 downloads at 4 mbit/s, 474 KB/s);
UploadPaceTest 6, 0
```

## left

- a downlink that brings bytes only every few seconds (a part trickling below about 1 kb/s) now meets the stall a
  recheck after its last bytes: a second connection is dialed beside it and the small calls move, the first is read on
- not seen on a phone
