# 0196. more bytes in flight: downloads keep 8 parts of up to 1 mb going, uploads 16 parts on four sessions

## what

- downloads (`Files.kt`, `downloadFile`):
  - a part's slot is free once its bytes arrived, not once it was emitted. the parts asked for and
    not yet emitted stay within a window of one and a half times `parallel` parts of 1 mb (12 mb at
    the default 8), so a slow part holds up the parts after it only once 4 mb more arrived past
    it. a file of unknown size still goes one part at a time and asks for nothing past its end
  - each part goes to the download session with the fewest parts of the file in flight, the next
    in turn on a tie (`Lanes`), instead of part i on session i % 4, so a stalled connection gets
    fewer parts
  - `DownloadPace` has three part sizes instead of two: 128 kb, 512 kb from 1 mb/s, 1 mb
    (`MAX_DOWNLOAD_PART_SIZE`, the largest `upload.getFile` allows) from 2 mb/s
    (`FASTER_DOWNLOAD_BYTES_PER_SECOND`), back one size below a quarter of the rate that brought it
    (512 kb below 256 kb/s as before, 1 mb below 512 kb/s). `limitAt` asks for the largest size a
    part's offset is a multiple of, so every part stays in one 1 mb chunk. `fast` and
    `SLOW_DOWNLOAD_BYTES_PER_SECOND` are gone
  - a file of at least 4 mb (`EARLY_PACE_SIZE`) judges its pace from its first part on: until
    half a second of arrivals, the bytes in flight over the time the part took (little's law). a
    fast link gets large parts after one round trip instead of after half a second of small ones;
    1 mb in flight answered after 10 s (a slow link shared by four sessions) still keeps 128 kb
    parts. smaller files keep the part sizes they had
  - `FilePart.inFlight`: the parts of the file asked for and not yet arrived when the part was
    emitted, for the app's log line
- uploads (`Uploads.kt`, `uploadFile`): 16 parts in flight by default (`MAX_PARALLEL_UPLOADS`,
  `parallel` up to 16; was 4 of at most 8) on four upload sessions of the home dc
  (`TelegramClient.Kind`: `Upload`, `Upload2`, `Upload3`, `Upload4`; `Kind.upload`), each part on
  the session with the fewest parts in flight. parts stay 512 kb. `Upload.Progress.inFlight`: the
  parts still on their way when the part was stored
- `ktproto-testing`: `FakeCluster.slowDownloadOffsets` (one slow answer on its connection),
  `uploadSessions`; `uploadedFile` joins the parts in one buffer (it copied the file once per
  part, quadratic for 50 mb)

## why

the owner: "can we make file downloading faster?", then "and the same for uploads". measured
first, on the owner's pixel 10 pro (cellular through a vpn, miogram 0.2.4-86ba5a8 with ktproto
0.4.7, `/tmp/dl` and `/tmp/ul`):

- download: "download done 9edd2e: 105563 KB in 26373 ms, file", 4.0 mb/s. in the protocol log of
  17:46:31–17:46:58 231 `GetFile` (about 457 kb each, so mostly 512 kb parts) on four download
  sessions. requests and `result File` matched in order: a part took 532 ms from request to answer
  (median; p90 1143 ms) while a ping came back in about 140 ms, and only 5 parts were in flight in
  the median, at most 10 with the photos of the screen. grouped by the parts in flight when a part
  was asked for, its time grows slowly: 1 in flight 377 ms (17 parts), 3: 464 ms, 5: 566 ms, 7:
  608 ms. a least squares line through them is `latency = 0.37 s + bytes in flight / 11 mb/s`, so
  more bytes in flight still bring more speed (1 part: 1.2 mb/s, 7 parts: 5.1 mb/s). with 5 parts
  of 457 kb (2.2 mb) it gives 3.9 mb/s, the 4.0 mb/s measured. 8 parts were allowed but a slot came
  free only when its part was emitted in file order: with a p90 twice the median, the parts that
  arrived behind a slow one held their slots. the log names no session for a result, so a cap per
  connection cannot be told apart from one per link; the slow growth of the time with the parts in
  flight says neither was reached
- upload: "upload done batch 40: 108749 KB in 31581 ms, video", 3.4 mb/s. 213 `SaveBigFilePart`
  of 512 kb in 17:49:39–17:50:09, all on the one upload session, a new part right after each
  `result true`: 4 parts (2 mb) in flight, so a part took about 2 mb / 3.4 mb/s = 0.59 s
- no `FLOOD_WAIT` or `FLOOD_PREMIUM_WAIT` in either log, so the server did not slow these down
- streaming (the app's `TelegramDataSource`, `parallel = 2`): 2 parts of 128 kb in flight take
  0.39 s by the line above, 0.64 mb/s, under the 1 mb/s that brings 512 kb parts, so a video on
  this link streamed at about 0.64 mb/s and never got larger parts

telegram android (`FileLoadOperation.java`, `FileUploadOperation.java`, master of november 2026):
downloads of a big file use 128 kb parts (512 kb with its experimental parameters) and, with its
download byte budget, 2 mb in flight over 2 connections (premium: 16 mb over 8 connections,
`ConnectionsManager.DownloadConnectionsCount`); uploads of a big file use 512 kb parts with 8 mb in
flight (`maxUploadingKBytes`) over 4 upload connections (premium 8), each part on the connection
with the fewest parts in flight. tdlib also uploads over several sessions. so 8 mb in flight is
between its download budgets and equal to its upload budget, and four sessions each stay below its
premium connection counts

model, `throughput = bytes in flight / (0.37 s + bytes in flight / 11 mb/s)`:

| | before | after |
|---|---|---|
| 105 mb download | 5 × 457 kb in flight: 3.9 mb/s (measured 4.0), 26.4 s | 8 × 1 mb: 7.3 mb/s, about 14.5 s |
| streamed video (app parallel 2 → 4) | 2 × 128 kb: 0.64 mb/s | 4 × 1 mb: 5.4 mb/s |
| 108 mb upload | 4 × 512 kb: 3.4 mb/s measured, 31.6 s | 16 × 512 kb: 6.4 mb/s if the upload follows the same line (0.37 s + 2 mb / 9.1 mb/s = 0.59 s), about 17 s; the uplink may cap it first |

memory: a download holds at most 12 mb of parts (was 4 mb), an upload 8 mb (was 2 mb). the
security bounds stay: the 8 mib reader bound is per session and a 1 mb part fits it; cdn parts of
1 mb are checked against the 128 kb hashes like the 512 kb ones were; at the slowest rate that
keeps 1 mb parts (512 kb/s) 8 mb in flight over four lanes take about 16 s, under the 30 s cdn
deadline

## based on

- https://core.telegram.org/api/files#downloading-files (limit at most 1 mb, dividing 1 mb, a part
  inside one 1 mb chunk), https://core.telegram.org/api/files#uploading-files (512 kb parts, big
  files above 10 mb with `upload.saveBigFilePart`)
- https://core.telegram.org/cdn (hashes per 128 kb)
- telegram android `TMessagesProj/src/main/java/org/telegram/messenger/FileLoadOperation.java`
  (`updateParams`, `updateDownloadByteBudget`), `FileUploadOperation.java` (`maxUploadingKBytes`,
  `uploadConnectionsCount`, the connection with the fewest parts), `tgnet/ConnectionsManager.java`
  (`DownloadConnectionsCount`, `UploadConnectionsCountPremium`)

## verification

before the change, the new tests against the code as it was:

```
~/.miogram-bridge/with-gradle-lock.sh ./gradlew :ktproto-client:test --tests 'cn.ellerotta.ktproto.client.TransferSpeedTest' --tests 'cn.ellerotta.ktproto.client.DownloadTest.aSlowPartDoesNotHoldUpThePartsAfterIt' --continue -q -i
DownloadTest > aSlowPartDoesNotHoldUpThePartsAfterIt() FAILED: parts answered before the slow first one: 7
transfer speed: upload 51275 KB in 14080 ms, 3641 KB/s at a 500 ms round trip
TransferSpeedTest > aBigUploadKeepsEnoughBytesInFlightForAHalfSecondRoundTrip() FAILED: the upload took 14080 ms
transfer speed: download 51275 KB in 8103 ms, 6328 KB/s at a 500 ms round trip
TransferSpeedTest > aBigDownloadKeepsEnoughBytesInFlightForAHalfSecondRoundTrip() FAILED: the download took 8103 ms
```

`TransferSpeedTest` runs a 50 mb file each way through `LatencyProxy` at 250 ms each way, so a
part takes half a second as on the owner's phone; the loopback behind it has no bandwidth limit,
so the time is the bytes in flight over the round trip. the upload's 3.6 mb/s matches the
owner's 3.4 mb/s

after:

```
~/.miogram-bridge/with-gradle-lock.sh ./gradlew :ktproto-client:test --tests 'cn.ellerotta.ktproto.client.TransferSpeedTest' --tests 'cn.ellerotta.ktproto.client.DownloadTest' --tests 'cn.ellerotta.ktproto.client.UploadTest' --tests 'cn.ellerotta.ktproto.client.secret.SecretFilesTest' --tests 'cn.ellerotta.ktproto.client.TelegramClientTest' --tests 'cn.ellerotta.ktproto.client.ThumbnailsTest' --continue -q -i
transfer speed: upload 51275 KB in 3833 ms, 13377 KB/s at a 500 ms round trip
transfer speed: download 51275 KB in 4417 ms, 11608 KB/s at a 500 ms round trip
BUILD SUCCESSFUL in 1m 28s
DownloadTest 40, TelegramClientTest 36, ThumbnailsTest 2, TransferSpeedTest 2, UploadTest 10, SecretFilesTest 4: 0 failures
```

the first run after the change (before `aBigRedirectedFileComesFromTheCdnInLargeCheckedParts`
was added and the bound moved from 5 s to 6 s) had the same suites green, 39 in `DownloadTest`,
at 4448 ms down and 3790 ms up. changed for the new pipeline: `parallelPartsAreEmittedInFileOrder`
(later parts now come before the retried part 0 instead of stopping at 4 in flight),
`aBigFileComesInLargePartsOverFourSessionsAtOnce` (parts of 512 kb or 1 mb, each at an offset of
its size), the pace test (three sizes), `UploadTest.uploadsUseTheMediaAddress` (two parts open two
upload sessions). the app's tests of downloads, streams and uploads (miogram journal 0863) passed
against this library. not run: `./gradlew build`, `scripts/check-all.sh`

## left

- the phone's next log: the app's "download done" and "upload done" lines now tell the speed, the
  part sizes and the parts in flight (miogram journal 0863)
- the server could cap a connection rather than the link; a protocol log that names the session
  of each result would tell. more sessions (telegram android's premium 8) only if it does
- `rpc_drop_answer` for the parts of a closed stream: after a seek up to 4 mb of the old position
  are still on their way on the connections (about 0.36 s at 11 mb/s)
- uploads still do not resume: a stopped upload starts again with a new file id
- premium accounts could take a larger budget, as telegram android's 16 mb; the library does not
  know whether the account is premium
