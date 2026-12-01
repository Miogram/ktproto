# 0227. uploads go at the pace of the uplink

## what

- `Uplink` (`Uploads.kt`), one per dc in the client (`TelegramClient.uplink`), shared by all uploads of the dc:
  - its pace: for each part answered, the bytes of the dc's parts answered while it was in flight over the time it was
    (a delivery rate sample, as tcp's bbr takes them), the most of the samples of the last 10 s, else the last one alone
    if younger than 5 min, else not known
  - the parts of all uploads of the dc in flight together come to what that pace carries in 2 s, at least one part, one
    part while the pace is not known, up to `parallel` (64) per upload; one at a time while a session of the upload or
    the dc's main session gets no answer, as before (`TelegramClient.struggling`)
  - no new part goes while a call of the dc's main session has waited longer than 1 s for its answer (from its start
    when the uplink is known to be slow), until that call has waited 10 s. `TelegramClient.invokeOn` counts each call
    of a main session from `session.call` to its end (`mainCallStarted`, `mainCallEnded`)
- part size, chosen when an upload starts and the same for all its parts but the last, so always one telegram takes
  (a power of two from 1 kb dividing 512 kb): 32 kb (`SLOW_UPLOAD_PART_SIZE`, telegram android's size on a slow network)
  when the dc's uplink is known to carry less than 32 kb/s, and for a file up to 1 mb while the pace is not known yet
  (32 small parts cost a fast uplink nothing); else 128 kb as before; doubled past 4000 parts either way
  (`uploadPartSize(size, slow)`)
- an upload in larger parts that finds the uplink slow after two answered parts, with at most a quarter of the file up,
  starts over once in 32 kb parts under a new file id: the parts in flight are given up and an `Upload.Progress` of 0
  bytes with part -1 and the new `fileId` and `partSize` says so (miogram's `OutgoingQueue` already takes a new file id
  in its progress as a new upload). a resumed upload keeps its file id and part size and never starts over
- `UploadWindow` and `START_UPLOAD_WINDOW` are gone. unthrottled uploads (journal 0215) stay as they were: 16 parts of
  512 kb, no pace, no hold
- testing: `LatencyProxy.oneUplink`: what the connections send toward the server goes through one queue, first in first
  out, at `upBytesPerSecond`, as through a phone vpn whose local stack takes each write at once and whose tunnel carries
  the bytes in the order they were written; `upStalled` holds that queue (a radio stall). the old `upBytesPerSecond`
  alone shares the rate between connections slice by slice, so a small call never waited behind a part there

## why

a tester (jelebruh, 0.2.8, a sing-box/hiddify style vpn on beeline lte, `.qa/jele-1201/PLAN.md` §2.1, item P2.2 of its
plan; log `/tmp/jele2/`): a 234 kb photo took 164.6 s (logcat `upload done batch 3: 234 KB in 164635 ms`). at
19:48:52.837 two upload sessions each wrote a 128 kb part into the vpn, which took them at once; the uplink carried
10–14 kb/s. his `ReadHistory` at 19:48:53.119 was answered after 40.8 s and a `SaveDraft` after 69.9 s, behind those
bytes in the tunnel; both upload connections were taken for dead 15 s after the write (`nothing received 15001 ms`) and
every part went up to four times. a speed test of his afterwards showed 4.45 mbit/s down and 0 mbit/s up at that moment.

0218's window counted parts and grew by how fast each part was answered against a third of the answer timeout; it
started with two parts of 128 kb whatever the link, and nothing held a part back for the user's calls, so on his link
the first two parts alone were 21 s of uplink ahead of every message and read.

with the pace measured from answers, a slow uplink keeps one 32 kb part out (2.7 s at 12 kb/s), and a main call holds
the next one, so a message or a read waits behind a few seconds of upload at most; a stall leaves that one part out, not
a queue of them, and the first part answered quickly after it takes the pace back up (the most of the last 10 s). the
pace comes from answers, not from quick acks: the session does not ask for them yet (plan P1.2); once it does, a quick
ack's time would make the samples sooner and closer to the uplink alone.

the start-over: a part's size cannot change within an upload (telegram answers `FILE_PART_SIZE_CHANGED`), and the pace
is not known for the first upload of a run. small files take small parts then; a larger one starts in 128 kb parts and,
if two of them show a slow uplink, goes again in 32 kb parts, giving up at most a quarter of the file. two parts, not
one: the first part of a fresh upload session carries its connect and key exchange too, and alone it could make a fast
path with a long round trip look slow.

## based on

- the plan and the logs above; journal 0218 (128 kb parts, the window, resume), 0215 (unthrottled), 0216 (`gettingThrough`)
- https://core.telegram.org/api/files#uploading-files (part_size % 1024 = 0 and 524288 % part_size = 0, all parts of a
  file one size but the last, at most 4000 parts, the file id chosen by the client)
- telegram android's `FileUploadOperation` (32 kb parts and one request at a time on a slow network) [from the plan's
  tgnet notes; not re-read here]
- bbr's delivery rate samples: https://datatracker.ietf.org/doc/html/draft-cheng-iccrg-delivery-rate-estimation

## verification

on the build pc through miogram's included build (`/tmp/wt-uploadpace-app`, `includeBuild("../ktproto")`), jvm:

- red, the new `UploadPaceTest` on main 4fe3bef (its two `Uplink` unit tests left out, they do not compile there):
  `:ktproto:ktproto-client:test --tests '*UploadPaceTest*' --continue`: `BUILD FAILED in 4m 7s`, 4 tests, 3 failures:
  - `aTwelveKilobyteUplinkTakesAPhotoUpWhileTheMainSessionKeepsAnswering`: `expected: <[32768]> but was: <[131072]>`;
    printed `234 kb at 12 kb/s in 30913 ms, 365 kb up, main calls answered in [] ms` (not one call every 2 s came back
    while the photo went up)
  - `aStallInTheMiddleLeavesOnePartWaitingAndTheMainSessionFirstAfterIt`: `964852 bytes went up for 239616`; printed
    `234 kb at 12 kb/s with a 36 s stall in 116408 ms, 942 kb up, the read answered 52247 ms after the stall`
  - `anUploadInLargePartsStartsOverInSmallOnesOnASlowUplink`: no `Upload.Progress` with part -1
  - `thePaceComesBackUpOnceTheUplinkCarriesAgain` passed (`4 mb after a slow photo in 479 ms, at most 21 parts in
    flight`): it guards that the pace comes back, which the old window never lost
- green: `:ktproto:ktproto-client:test --tests '*UploadPaceTest*' --tests '*UploadTest*' --tests '*TransferSpeedTest*'
  --continue`: `BUILD SUCCESSFUL in 2m 47s`, `UploadPaceTest` 6, `UploadTest` 14, `TransferSpeedTest` 3, 0 failures:
  - `234 kb at 12 kb/s in 20161 ms, 240 kb up, main calls answered in [547, 793, 796, 797, 785, 783, 785] ms`
  - `234 kb at 12 kb/s with a 36 s stall in 61686 ms, 304 kb up, the read answered 5706 ms after the stall`, each part
    stored once
  - `4 mb after a slow photo in 473 ms, at most 63 parts in flight`
  - `transfer speed: upload 51275 KB in 5284 ms, 9704 KB/s at a 500 ms round trip` (under its 6 s; 5.1 s with 0218's window)

| his link in `LatencyProxy` (12 kb/s, one queue, 50 ms each way) | before | after |
|---|---|---|
| 234 kb photo | 30.9 s, 365 kb up, no main call answered during it | 20.2 s, 240 kb up, main calls in 0.55–0.80 s |
| the same with a 36 s stall 8 s in | 116.4 s, 942 kb up, a read made in the stall answered 52.2 s after it | 61.7 s, 304 kb up, the read 5.7 s after it |

the whole set, with miogram's connection and upload tests:

```
:ktproto:ktproto-session:test :ktproto:ktproto-client:test \
  :app:testProdDebugUnitTest --tests app.miogram.MusicBackgroundTest --tests app.miogram.ConnectionKeeperTest \
    --tests app.miogram.ConnectionStatusTest --tests app.miogram.FileDownloadTest --tests app.miogram.OutgoingUploadsTest \
    --tests app.miogram.CancelSendingFlowTest --tests app.miogram.OutgoingQueueFlowTest \
  :data:ktproto:testDebugUnitTest --tests app.miogram.OutgoingUploadsTest --tests app.miogram.OutgoingQueueTest \
    --tests app.miogram.MediaStreamTest --tests app.miogram.NetworkWatchTest --tests app.miogram.InFlightTest --continue
BUILD SUCCESSFUL in 12m 4s
```

ktproto-session 97 tests, ktproto-client 318, 0 failures (`UploadPaceTest` printed 20160 ms, 61680 ms and 472 ms this
time, `TransferSpeedTest` `upload 51275 KB in 5298 ms`). in miogram `MusicBackgroundTest` 3, `ConnectionKeeperTest` 4,
`ConnectionStatusTest` 12, `FileDownloadTest` 11, `OutgoingUploadsTest` 2, `CancelSendingFlowTest` 2,
`OutgoingQueueFlowTest` 2; data `OutgoingUploadsTest` 1, `OutgoingQueueTest` 13, `MediaStreamTest` 3, `NetworkWatchTest`
2, `InFlightTest` 1, 0 failures

## left

- the pace counts a part from its call to its answer, the server's time and the answer's way down included; quick acks
  (plan P1.2) would measure the uplink alone and sooner
- a main call that waits for long for reasons of its own holds new parts up to 10 s of its wait
- the start-over gives up the parts already up; a file over 1 mb as the first upload on a slow uplink pays two 128 kb
  parts (about 21 s at 12 kb/s) for it
- the bytes a closed connection left in a vpn's tunnel still go out; the session's re-sends after a stall (plan P0, P1)
  are not this change's: in the stall run the session still sent about 70 kb more than the file
- miogram's `OutgoingQueue` starts its saved parts over on a new file id, but not the count of parts it persisted
  (`persisted`), so after a start-over it writes the row's progress again only once the new parts pass the old count
