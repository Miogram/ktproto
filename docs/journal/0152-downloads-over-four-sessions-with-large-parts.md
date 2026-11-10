# 0152. downloads over four sessions, 512 kb parts on a fast link, cdn hashes on the main session

## what

- `downloadFile` (`Files.kt`): the parts of a file take turns on four download sessions of the
  dc (`TelegramClient.Kind`: `Download`, `Download2`, `Download3`, `Download4`; part i on session
  i % 4), each its own connection, actor and reader. `parallel` defaults to 8
  (`MAX_PARALLEL_DOWNLOADS`) instead of 4
- part size adapts: 128 kb (`DOWNLOAD_PART_SIZE`) at first; `DownloadPace` measures the bytes that
  arrived over the last 2 s (judged once they span 0.5 s), and from 1 mb/s on the download asks for
  512 kb parts (`LARGE_DOWNLOAD_PART_SIZE`) from the next 512 kb boundary on, below 256 kb/s for
  128 kb parts again. so a fast link carries 8 × 512 kb = 4 mb in flight, a slow one keeps the
  progress steps and the no-resend behaviour of journal 0145. the emitter checks the end of the
  file against each part's own limit (`RequestedPart`)
- cdn: `CdnConnections` keeps sessions per cdn dc and lane on one key, each lane with its own
  `MessageIdGenerator` synced to the key exchange's server time; a part goes to the lane of its
  download session. `upload.getCdnFileHashes` and `upload.reuploadCdnFile` go to the master dc's
  main session instead of a download session
- `ktproto-testing`: `FakeCluster.downloadPartDelayMillis`, `downloadedLimits`,
  `downloadSessions`, `maxActiveDownloads`; `FakeCall.sessionId`

## why

the owner: a 114 mb file took about a minute (≈2 mb/s) where telegram android took 5–8 s on the
same phone and network. measured first:

- the owner's protocol log of 10 november (`~/miogram/.qa/log1110/protocol-log.txt`, miogram
  0.1.9, ktproto 0.2.1, pixel 10 pro): the 108 097 184 byte apk resumed at 68 681 728 and saved at
  18:15:52.838 after the download session's results started at 18:15:19, so 39.4 mb in about 33 s
  (1.2 mb/s); in that window one download session answered 850 `GetFile` with up to 17 requests
  outstanding at about 30 results/s (3.75 mib/s at 128 kb), so a request waited about 0.5 s
  (little's law) while a `ping_delay_disconnect` came back in 80–100 ms. the requests queued on
  one connection
- the same log: every cdn redirect failed on its first `upload.getCdnFileHashes` with
  `400 VOLUME_LOC_NOT_FOUND` (seven times, then "continuing on dc 2"), so popular files never came
  from a cdn. telegram android sends that call, and `upload.reuploadCdnFile`, with
  `ConnectionTypeGeneric` (`FileLoadOperation.requestFileOffsets`), not on a download connection
- the pixel 3a, before (miogram 0.1.9-8db1e17 as installed): the 79 mb `Telegram.apk` 13.2.0 of
  @TAndroidAPK (wifi, a vpn on), `wlan0` rx bytes sampled every 0.2 s from `/proc/net/dev`: 82.7 mb
  received in 29.0 s between 1 % and 99 %, 2.8 mb/s, flat between 2.2 and 3.6 mb/s each second
- aes-ige on the 3a (`app_process` with a dex of the same loop as `AesIge`, one cipher call per
  16 byte block through conscrypt): 13.9 mib/s per core; aes-ctr bulk 805 mib/s, sha-256 921
  mib/s. one session decrypts in its actor, so one session cannot go much past 14 mib/s on this
  phone; four sessions decrypt on four threads. the per block jni call stays: a table based aes in
  kotlin would be faster but not constant time
- disk: the app's `MediaRepository.download` appends each part to a `.part` file with one
  unbuffered `write` and no fsync, the atomic storage writes of l15 are for session files only;
  one progress event per part. nothing there to change

telegram android (`FileLoadOperation.java`, master of november 2026): `updateParams` uses 512 kb
parts with 8 requests in flight under its experimental parameters (128 kb × 4 otherwise), and its
download byte budget spreads the requests of a big file over `downloadConnectionsCount`
connections (2, premium 8 = `ConnectionsManager.DownloadConnectionsCount`), choosing the
connection per request as `ConnectionTypeDownload | (requestsCount & (count - 1)) << 16`;
tgnet keeps `DOWNLOAD_CONNECTIONS_COUNT` download connections per datacenter (`Defines.h`,
`Datacenter::getDownloadConnection`), each with its own session. tdlib's `FileDownloader` also
asks for parts in parallel on download sessions, up to its resource limit

four sessions instead of two: the log shows one connection topping out near 4 mib/s with 16
requests outstanding, and the 3a decrypts about 14 mib/s per session. 512 kb parts only on a fast
link: journal 0145 moved to 128 kb parts so a slow link sees progress every few seconds and a part
never streams in for over 20 s; at 256 kb/s over four sessions two 512 kb parts per session still
take 16 s, under the 30 s cdn deadline (journal 0147)

the security fixes stay as they were: the 8 mib reader bound (l6) is per session and a download
holds at most `parallel` parts (4 mb) plus the frames in flight; socket deadlines (m1), replay and
backoff rules (l4, l5), the home dc rule (l7) and storage (l15) are untouched; cdn parts are still
checked against the master's hashes in constant time

## based on

- https://core.telegram.org/api/files#downloading-files (offset and limit rules, 512 kb parts at
  512 kb offsets stay inside one 1 mb chunk)
- https://core.telegram.org/cdn (`upload.getCdnFileHashes`, `upload.reuploadCdnFile` on the master dc)
- telegram android `TMessagesProj/src/main/java/org/telegram/messenger/FileLoadOperation.java`
  (`updateParams`, `updateDownloadByteBudget`, `requestFileOffsets`, the connection type of each
  request), `TMessagesProj/jni/tgnet/Defines.h` (`DOWNLOAD_CONNECTIONS_COUNT`),
  `Datacenter.cpp` (`getDownloadConnection`), `ConnectionsManager.java` (`DownloadConnectionsCount`)
- tdlib `td/telegram/files/FileDownloader.cpp`

## verification

run from the app's tree with FastConnect's work in progress in the same tree:

```
/tmp/miogram-gradle.sh :ktproto:ktproto-client:test --tests 'cn.ellerotta.ktproto.client.DownloadTest' --tests 'cn.ellerotta.ktproto.client.TelegramClientTest' --tests 'cn.ellerotta.ktproto.client.PerfectForwardSecrecyTest' --tests 'cn.ellerotta.ktproto.client.secret.SecretFilesTest' --tests 'cn.ellerotta.ktproto.client.ThumbnailsTest' --continue -q
70 tests completed, 2 failed
```

`DownloadTest` 30 of 30 passed, the new ones included:
`aBigFileComesInLargePartsOverFourSessionsAtOnce` (2.2 s), `aBigDownloadThatFailsOnTheWayStillAssemblesTheFile`
(3.2 s), `theDownloadPaceTurnsFastAtOneMegabyteASecondAndSlowBelowAQuarter`. the two failures,
`PerfectForwardSecrecyTest.unknownPermanentKeyIsReplaced` ("Key 2 is missing in the map") and
`TelegramClientTest.aDeadFirstAddressDoesNotHoldUpTheConnection`, are in tests FastConnect was
changing at the same time and call no download. changed for the four sessions: the media
connection counts of `downloadsUseTheMediaAddress` (4), `idleDownloadSessionsAreClosedAndOpenedAgain`
(4, then 8), `idleCdnSessionsAreClosedAndKeepTheirKey` (4 open, still one `req_pq_multi`), and the
answer order of `parallelPartsAreEmittedInFileOrder` (parts 1–3 in any order, then 0)

on the pixel 3a, same wifi and vpn, same channel and method as the before number (`wlan0` rx from
`/proc/net/dev` every 0.2 s, time between 1 % and 99 % of the bytes), miogram 0.2.0-766ef0a, a
release-signed test build of both trees with this change and FastConnect's work at the time. the
79 mb file was already in the cache, so two other apks of the channel were measured:

| build | file | received | time | rate | per second |
|---|---|---|---|---|---|
| 0.1.9-8db1e17 (before) | 13.2.0, 79 mb | 82.7 mb | 29.0 s | 2.8 mb/s | 2.2–3.6 |
| 0.2.0-766ef0a (after) | 13.1.1, 71 mb | 73.8 mb | 5.7 s | 12.6 mb/s | 12.1, 14.9, 11.8, 11.0 |
| 0.2.0-766ef0a (after) | 13.0.3, 70 mb | 73.3 mb | 6.0 s | 12.0 mb/s | 9.6, 11.6, 12.3, 11.5, 14.7 |

about 4.4 times faster; at that rate the owner's 114 mb file takes about 9 s instead of 40–60 s.
the app shows both files as downloaded afterwards

not run: `./gradlew build`, `scripts/check-all.sh`

## left

- the device numbers do not say whether the cdn served the apks (the protocol log was not read);
  whether `upload.getCdnFileHashes` on the main session ends `VOLUME_LOC_NOT_FOUND` is still to be
  seen in a log from the owner's phone
- `AesIge` calls the cipher once per 16 byte block (13.9 mib/s per core on the 3a); four sessions
  spread it over four threads. faster needs a native or hardware path that stays constant time
- premium accounts could use more sessions and a bigger budget (telegram android: 8 connections,
  16 mb); the library does not know whether the account is premium

## addendum: review of this change

a read-only security review of 0152 found nothing high or medium; these lows and infos are fixed:

- (low) `upload.reuploadCdnFile` now goes on the main session, and its `request_token` comes from
  the cdn: a hostile cdn could send a token of almost 1 mib for each of the 8 parts in flight, up to
  three times each, and hold the home connection with them. `CdnDownload` refuses a token over
  512 bytes (`MAX_REQUEST_TOKEN_BYTES`, a bound of our own for an opaque token) as a cdn failure, so
  the download goes on at the master dc, and runs one reupload at a time: a part that met
  `upload.cdnFileReuploadNeeded` waits for a reupload under way and, if one ended since it asked,
  asks the cdn again without its own (a reupload brings the whole file back to the cdn;
  `FakeCdn.reupload` does the same now). the parts in flight that got the same redirect share one
  `CdnDownload` now (`CdnDownload.follows`); before, each of them made its own, with its own
  hashes, and the first test run of this fix counted 8 reuploads for 8 parts
- (info) the cdn lanes shared the key's `MessageIdGenerator`, and a new session on one lane resets
  its `last`, so another lane could repeat a msg_id. each lane has its own generator now, synced
  with `syncWithServerMessageId` from an id of the key's generator, so the replay window
  (`inTimeWindow`) stays on
- (info) a master dc part longer than its limit would overlap the next part, and a short part
  before a known size ended the file early without a word. both fail the download with
  `MtProtoException` now; without a size a short part is still the end of the file. the cdn path
  checked both already

new tests: `partsMissingOnTheCdnTogetherShareOneReupload` (the whole file missing on the cdn, one
reupload, nothing from the master dc), `anOversizedCdnRequestTokenIsRefused` (513 byte token: no
reupload call, the part from the master dc), `aPartLongerThanAskedForOrShortBeforeTheEndIsRefused`

```
/tmp/miogram-gradle.sh :ktproto:ktproto-client:test --tests 'cn.ellerotta.ktproto.client.DownloadTest' --tests 'cn.ellerotta.ktproto.client.secret.SecretFilesTest' -q
37 tests completed, 1 failed   (DownloadTest 33 with 1 failure: partsMissingOnTheCdnTogetherShareOneReupload, expected 1 reupload but was 8; SecretFilesTest 4, 0 failures)
```

after the shared `CdnDownload`:

```
/tmp/miogram-gradle.sh :ktproto:ktproto-client:test --tests 'cn.ellerotta.ktproto.client.DownloadTest' -q
DownloadTest: tests="33" skipped="0" failures="0" errors="0"
```
