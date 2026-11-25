# 0215. unthrottled transfers

## what

- `TransferOptions(unthrottled)` and `TelegramClient.setTransferOptions` (`TransferOptions.kt`): a client-wide switch,
  read by every `downloadFile` and `uploadFile` when it starts (the ones running keep theirs). off by default, nothing
  changes then
- an unthrottled download asks for 1 mb parts (`MAX_DOWNLOAD_PART_SIZE`, the largest `upload.getFile` takes) from its
  first request on: `DownloadPace(unthrottled = true)` starts at 1 mb and judges no pace, so no 128 kb parts while the
  rate is measured and no step down on a slow link. the offset rules stay: each part is the largest size up to 1 mb that
  its offset is a multiple of (`limitAt`), so a resumed download at 1.5 mb asks for 512 kb up to the 2 mb boundary and
  1 mb parts after it, and no part crosses a 1 mb boundary. a file of unknown size goes one part at a time as before,
  in 1 mb parts
- parts in flight: `UNTHROTTLED_PARALLEL_DOWNLOADS` (16) for a download, `MAX_PARALLEL_UPLOADS` (16 of 512 kb) for an
  upload, whatever `parallel` the caller passed (the app's streaming source passes 4, secret files pass 4)
- sessions: `TelegramClient.Kind` has eight download and eight upload sessions per dc now (`Download5..8`,
  `Upload5..8`, a flag per entry instead of the `||` chains); a transfer takes turns on the first four
  (`FILE_SESSIONS`), an unthrottled one on all eight (`UNTHROTTLED_FILE_SESSIONS`), each part on the one with the fewest
  of the file's parts as before (`Lanes`). cdn parts follow the same lanes (eight cdn sessions when unthrottled)
- untouched, also when unthrottled: the upload part size (512 kb is already the largest, `524288 % part_size == 0`), the
  4000 part cap, the download queues of `setDownloadQueueLimits` (telegram's app config values
  `small_queue_max_active_operations_count`/`large_queue_max_active_operations_count`: they say how many files load at
  once, not how fast one does), retries, flood waits and `FLOOD_PREMIUM_WAIT_X`, which the parts still wait out. the
  library has no pacing (no bytes per second cap) to lift

## why

the app's owner asked for a debug switch "disable download/upload speed limits". telegram limits the speed of accounts
without premium on its servers (`FLOOD_PREMIUM_WAIT_X`, the "faster downloads" premium perk): no client can lift that,
and the parts must keep waiting it out. what a client does control is its own caution: the part size ramp, the parts in
flight and the connections per dc. the switch lifts those to the most an official client uses, so it adds no request
pattern telegram does not see from its own apps: telegram desktop grows to 8 sessions per dc for downloads and uploads
(`kMaxSessionsCount`), with up to 16 × 128 kb = 2 mb waited on each download session (16 mb per dc, here 16 parts of
1 mb) and 1 mb sent on each upload session (8 mb, here 16 parts of 512 kb over 8 sessions). the spec leaves the parts in
flight (x) and the parallel queues on their own connections (y) to the client ("can be tuned to achieve maximum
performance")

## based on

- https://core.telegram.org/api/files (part sizes, `upload.getFile` offset and limit rules, the tunable x parts in
  flight and y parallel connections, `FLOOD_PREMIUM_WAIT_X`, `upload_max_fileparts_*`)
- telegram desktop `Telegram/SourceFiles/storage/download_manager_mtproto.cpp` (`kMaxWaitedInSession = 16 *
  kDownloadPartSize`, `kMaxSessionsCount = 8`) and `storage/file_upload.cpp` (`kMaxUploadPerSession = 1024 * 1024`,
  `kMaxSessionsCount = 8`), branch `dev`, read 25 november 2026
- journals 0152 and 0196 (the ramp, parts in flight, four sessions)

## verification

`./gradlew :ktproto-client:test --tests '*DownloadTest*nthrottled*' --tests '*UploadTest*nthrottled*'` (mac, jvm): 4
tests, all passed after one fix of the first try's check (`parts answered at once: 8`: the fake server answers one call
of a connection at a time, so the test now checks the client's parts in flight, `FilePart.inFlight`, and the eight
sessions answering at once)

- `anUnthrottledDownloadAsksForOneMbPartsFromTheFirstOverEightSessions`: a 30 mb file with `parallel = 2`: every
  `upload.getFile` asked for 1 mb, the offsets tile the file, 8 download sessions, more than 8 parts in flight
- `anUnthrottledDownloadKeepsTheOffsetRulesWhenResumedAndWithoutASize`: resumed at 1.5 mb: one 512 kb part then 11 of
  1 mb (the fake server refuses a range across a 1 mb boundary like telegram); without a size 1 mb parts one at a time;
  switched back, the next download starts at 128 kb
- `anUnthrottledPaceStaysAtTheLargestPart`: a slow arrival keeps 1 mb, `limitAt` keeps the alignment
- `anUnthrottledUploadSpreadsItsPartsOverEightSessionsInValidSizes`: 21 parts of 512 kb (the last shorter) over 8
  upload sessions with `parallel = 1`, the file assembled

`./gradlew :ktproto-client:test --tests '*TransferSpeedTest*' -i` (50 mb at a 500 ms round trip through `LatencyProxy`):

```
transfer speed: upload 51275 KB in 3981 ms, 12880 KB/s at a 500 ms round trip
transfer speed: download 51275 KB in 4693 ms, 10926 KB/s at a 500 ms round trip
transfer speed: unthrottled download 51275 KB in 2389 ms, 21463 KB/s at a 500 ms round trip
```

`./gradlew build`: `BUILD SUCCESSFUL in 4m 11s`; `scripts/test-summary.py`: `ktproto-client (test) tests 301 skipped 0
failed 0`, `TOTAL tests 568 skipped 0 failed 0`

`scripts/check-all.sh --no-integration` stopped at its first step, `./gradlew -p build-logic test`: `Dependency
verification failed for configuration ':detachedConfiguration2' ... junit-bom-5.10.1.pom (org.junit:junit-bom:5.10.1)`
(build-logic and `gradle/verification-metadata.xml` untouched by this change). its other steps by hand: `./gradlew build
:koverXmlReport :koverHtmlReport :koverVerify :samples:r8-probe:assembleRelease :samples:r8-probe:assembleDebug` exit 0,
`scripts/tree-shaking-report.py` ok, `scripts/coverage-summary.py`: `TOTAL lines 94.0% (6260/6663) branches 74.3%
(4297/5781)`

## left

- the speed on telegram's servers is unmeasured here: an account without premium gets `FLOOD_PREMIUM_WAIT_X` either
  way, and whether 8 connections help a premium account depends on the link (they help a lossy or far one most)
- the upload's bytes in flight stay at telegram desktop's 8 mb; only the connections double
- the build-logic step of `check-all.sh` fails on the verification metadata of `junit-bom-5.10.1.pom`, unrelated to
  this change
