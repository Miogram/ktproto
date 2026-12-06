# 0249. a slow uplink on a machine up for days

## what

`LatencyProxy`'s one uplink (`oneUplink`, the phone vpn's tunnel of `UploadPaceTest` and `UploadTest`) counts the bytes
it may carry in doubles: `upCredit + (now - upCounted) / 1e9 * rate` instead of `(now - upCounted) * rate / 1e9`, whose
product was a `Long`. no test changed; `Uploads.kt` is not touched

## why

`UploadPaceTest.anUploadInLargePartsStartsOverInSmallOnesOnASlowUplink` timed out on the mac on main (ce58537), alone
and with the whole module (journal 0247): `TimeoutCancellationException: Timed out waiting for 90000 ms`. a run with the
protocol log and a sampler of the proxy every second (thrown away afterwards) showed that nothing at all went up once
the test set the uplink to 20 kb/s: `proxyUp=2568` (the login's bytes) from the first 128 kb part to the timeout, the
fake server got no `upload.saveFilePart`, and each session dialed again and again (`nothing received 4008 ms after a
call, reconnecting`, then 6, 8, 10, 12 s)

the uplink's first count starts from `upCounted = 0`, so `(now - upCounted) * rate` is `System.nanoTime()` times the
rate. on macos `nanoTime` counts from boot: the run's was 488 362 s (the mac up since 30 november, 5 days 17 hours).
times 20 000 that is 9.8e18, past `Long.MAX_VALUE` (9.2e18): the credit came out at about -8.7e9 bytes, five days of
20 kb/s, and the tunnel carried nothing for the rest of the test. the bound is 2^63 / rate ns: 5.3 days at 20 kb/s and
8.9 days at the 12 kb/s of the other slow uplink tests, which would have failed next. a machine up for less passes (a
fresh ci runner; the mac was up about four days when journal 0245's runs passed on 4 december), so it looked like a
test that fails on the mac alone, and no commit broke it: the commit that added the test fails the same way on this mac
now

the test does not race the test jvm: the pace it measures comes from the proxy's rate, one part at a time, with a wide
margin (at most 20 kb/s against the 32 kb/s that makes an uplink slow), and the start-over follows the client's events,
so it stays as it is

## based on

- https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/lang/System.html#nanoTime(): "the value returned
  represents nanoseconds since some fixed but arbitrary origin time", here the mac's boot
- https://core.telegram.org/api/files#uploading-files (the parts and file ids the test checks)

## verification

on the mac (the pc slot left out, `MIOGRAM_LOCAL=1`), the test alone:

```
sysctl -n kern.boottime
{ sec = 1796036333, usec = 241370 } Mon Nov 30 13:58:53 2026

origin/main ce58537, ./gradlew :ktproto-client:test --tests '*UploadPaceTest.anUploadInLargeParts*'
anUploadInLargePartsStartsOverInSmallOnesOnASlowUplink() time="92.162"
kotlinx.coroutines.TimeoutCancellationException: Timed out waiting for 90000 ms

the same with the log and the sampler:
DBG 488361903 UPL send part=0 size=131072 lane=0 flying=1
DBG 488365931 nothing received 4008 ms after a call, reconnecting
DBG 488446407 SAMPLE proxyUp=2568 down=2712 links=12 parts={}
(proxyUp=2568 and parts={} in every sample from the first part on)

883afab (journal 0245) and d913a54 (journal 0227, which added the test), each in a worktree of its own:
UploadPaceTest > anUploadInLargePartsStartsOverInSmallOnesOnASlowUplink() FAILED

this change, with the log (thrown away afterwards):
DBG 490024953 UPL part=0 done=131072 answered=0 rate=9938 slow=true check=true
DBG 490038187 UPL part=1 done=262144 answered=1 rate=9905 slow=true check=true
DBG 490038200 the uplink of dc 2 carries 9905 bytes/s: the upload of video.mp4 starts over in 32 kb parts
BUILD SUCCESSFUL in 45s
```

this change, `./gradlew :ktproto-client:test --rerun --tests '*UploadPaceTest*'` three times, then
`--tests '*Upload*'` once:

```
run 1: BUILD SUCCESSFUL in 2m 9s   UploadPaceTest 6 tests, 0 failures, anUploadInLargeParts… 28.061 s
run 2: BUILD SUCCESSFUL in 2m      UploadPaceTest 6 tests, 0 failures, anUploadInLargeParts… 28.207 s
run 3: BUILD SUCCESSFUL in 2m      UploadPaceTest 6 tests, 0 failures, anUploadInLargeParts… 28.209 s
upload pace: 234 kb at 12 kb/s in 20178 ms, 240 kb up, main calls answered in [552, 791, 790, 793, 780, 776, 778] ms   (run 3)
upload pace: 234 kb at 12 kb/s with a 36 s stall in 59134 ms, 273 kb up, the read answered 2900 ms and 34604 bytes after the stall
upload pace: 4 mb after a slow photo in 510 ms, at most 63 parts in flight

*Upload*: BUILD SUCCESSFUL in 3m 40s
UploadPaceTest 6, UploadTest 16, TransferSpeedTest 1 tests, 0 failures
```

## left

- each 128 kb part of the test goes up twice: every upload session's first connection is closed when the ping in front
  of its part gets no pong within the 4 s answer timeout (the part takes 6.5 s at 20 kb/s, and a session that has seen
  no quick ack yet allows nothing for the bytes ahead of the pong, `MtProtoSession.probeDeadline`), the tunnel still
  carries the closed connection's bytes, and the part goes again once the next connection's ping is answered. the
  uplink is measured at about 9.9 kb/s for 20 and the start-over comes after 26 s instead of 13. a session behaviour,
  not this change's
- the proxy's downlink and its per-connection uplink (`uplink`, `downlink`) count in whole nanoseconds per byte and had
  no such product
