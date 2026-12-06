# 0250. downloads within the dc's flood control

## what

- `FileWindow` (new, per dc in `TelegramClient.fileWindows`): the `upload.getFile` calls of every download from a dc
  together stay within a window of `MAX_FILE_WINDOW` (12; `UNTHROTTLED_PARALLEL_DOWNLOADS`, 16, unthrottled). a
  `FLOOD_WAIT_X` halves it to half the calls in flight (at least `MIN_FILE_WINDOW`, 2) and keeps it below the calls that
  brought the wait for `FLOOD_CEILING_MILLIS` (a minute); the other calls on their way that get the wait, and the parts
  held at the gate during it, cut no more (`FLOOD_CUT_MILLIS`, or the wait if longer). it grows by one for every window of
  parts answered. waiting parts go high, normal, low, each in their order of asking
- `FloodGate` keys a download session's flood wait by dc and method (`floodKey`), so `FLOOD_WAIT_X` of one dc's
  `upload.getFile` no longer holds the parts of every other dc (avatars and stickers on the home dc behind a channel's
  media dc). `invokeOn` hands a download session's flood wait, the gate's too, straight to `Download.part`, which gives
  its window place back and waits outside the window: when the wait ends the parts go out as the window lets them, not
  all at once
- `DownloadPriority.Low`, for files fetched ahead of a tap: after every normal file in the queue (`DownloadQueue.enter`)
  and in the window, in 128 kb parts, and the low files of a dc keep `LOW_FILE_CALLS` (2) calls in flight together
- a file of a known size up to `ONE_PART_SIZE` (512 kb) comes in one call from offset 0, and `Lanes` belong to the dc
  (`FileWindow.lanes`) instead of each file, so photos of one part take the least busy session instead of all the first
- `FakeCluster`: `extraFiles` (documents by id on every dc), `floodGetFileAbove` and `floodWaitSeconds`,
  `downloadBytesPerSecond` (the downlink the server reckons its answers arrive at: a call counts as in flight until its
  answer would have arrived, so the fake sees what the client keeps in flight), `getFileCalls`, `getFileFloods`

## why

a tester in russia behind a vpn (miogram 0.2.9, ktproto 0.4.7): media took forever, an album of four photos stayed on
spinners, everything else over the vpn was fast. his protocol log of 18 minutes (19:17 to 19:35):

- round trips were short: quick acks after 75 to 100 ms, `srtt 99 ms` in the one hedge, 400 to 970 ms only while parts
  queued in bursts. no cdn redirect, no `FILE_MIGRATE`, files from dcs 1, 2, 4 and 5
- 404 `rpc_error 420 FLOOD_WAIT_1..9 for GetFile` (940 s of waits), in 150 bursts: 63 of one error, 38 of four, 23 of
  five. by the calls sent less the answers, about 19 `upload.getFile` were in flight when one came (median; p90 22, max
  35): five files a dc at once (`DEFAULT_SMALL_DOWNLOADS`), each up to `MAX_PARALLEL_DOWNLOADS` (8) parts. 864 calls
  were held at the gate (`flood wait N s for GetFile`), on every dc, and all went at once when it opened: in 19:26 to
  19:29 139 of 553 calls got a flood wait, and the waits grew from 1 to 9 s
- each photo at its largest size (`_w`, 371 kb on average, up to 890 kb) was three to seven 128 kb calls
- the 4 s rule closed one connection: an upload session's fresh connection at 19:27:31 got nothing for its
  `saveFilePart` while the dc answered the other sessions; the part went again 1 s later and was answered in 0.3 s. one
  `no pong` dialed a second connection. a slowly arriving answer already keeps its connection (the bytes read move the
  probe on, journal 0145): the backlog's slow part did not happen in this log, and nothing changes there

the app's side (miogram journal 1371): every photo and video of the messages loaded downloaded whole by itself, as
normal files, 65 to 70 at once, ahead of the album's own sizes

## based on

- https://core.telegram.org/api/errors#420-flood: `FLOOD_WAIT_X`, wait before the method may be called again
- https://core.telegram.org/api/files#downloading-files: `limit` divisible by 4 kb, 1 mb divisible by `limit`, the range
  within one 1 mb chunk; a 512 kb call at offset 0 fits
- telegram android's `FileLoader` priorities (`PRIORITY_HIGH`, `PRIORITY_NORMAL`, `PRIORITY_LOW` for preloads)

## verification

failing first: `TransferSpeedTest`'s album on origin/main ebac97c with the new `FakeCluster` (the album test with its
five files normal, `DownloadPriority.Low` not there yet):

```
./gradlew :ktproto-client:test --tests '*TransferSpeedTest.anAlbum*'
org.opentest4j.AssertionFailedError: the album took 11994 ms     (flood control above 12)
transfer speed: album behind Normal files fetched ahead, flood control above 8: first photo after 13653 ms, all four after 30443 ms, everything after 31112 ms, 162 upload.getFile calls, 97 flood waits
transfer speed: album behind Normal files fetched ahead, flood control above 8: first photo after 18026 ms, all four after 31400 ms, everything after 32084 ms, 165 upload.getFile calls, 100 flood waits
transfer speed: album behind Normal files fetched ahead, flood control above 8: first photo after 14131 ms, all four after 27301 ms, everything after 31827 ms, 162 upload.getFile calls, 97 flood waits
transfer speed: album behind Normal files fetched ahead, flood control above 8: first photo after 8928 ms, all four after 26980 ms, everything after 31013 ms, 161 upload.getFile calls, 96 flood waits
```

this change (200 ms round trip, 4 mbit/s, `FLOOD_WAIT_2` past 8 calls in flight, 7.2 mb fetched ahead, then four sizes
of 380 kb; the link alone takes 15.2 s for all):

```
./gradlew :ktproto-client:test --tests 'cn.ellerotta.ktproto.client.FileWindowTest' --tests 'cn.ellerotta.ktproto.client.FloodGateTest' \
  --tests 'cn.ellerotta.ktproto.client.DownloadTest' --tests '*TransferSpeedTest.anAlbum*' --tests '*TransferSpeedTest.filesFromOneDc*'
DownloadTest 51 tests, 0 failed; TransferSpeedTest 2, 0; FileWindowTest 5, 0; FloodGateTest 4, 0
transfer speed: album behind Normal files fetched ahead, flood control above 8: first photo after 8365 ms, all four after 14379 ms, everything after 20610 ms, 61 upload.getFile calls, 5 flood waits
transfer speed: album behind Low files fetched ahead, flood control above 8: first photo after 790 ms, all four after 1318 ms, everything after 20933 ms, 64 upload.getFile calls, 0 flood waits

./gradlew :ktproto-client:test --tests 'cn.ellerotta.ktproto.client.TransferSpeedTest' --tests 'cn.ellerotta.ktproto.client.UploadTest' --tests 'cn.ellerotta.ktproto.client.TelegramClientTest'
TransferSpeedTest 7 tests, 0 failed; TelegramClientTest 42, 0; UploadTest 16, 0
transfer speed: album behind Normal files fetched ahead, flood control above 8: first photo after 11962 ms, all four after 18125 ms, everything after 21138 ms, 61 upload.getFile calls, 5 flood waits
transfer speed: album behind Low files fetched ahead, flood control above 8: first photo after 772 ms, all four after 1365 ms, everything after 20833 ms, 64 upload.getFile calls, 0 flood waits
transfer speed: download 51275 KB in 4408 ms                  (origin/main 4600 ms)
transfer speed: unthrottled download 51275 KB in 2365 ms      (origin/main 2437 ms)
transfer speed: 4 downloads together at 4 mbit/s 12288 KB in 25446 ms   (origin/main 25509 ms)
transfer speed: download after one of its connections died 14336 KB in 9762 ms   (origin/main 9773 ms)
transfer speed: upload 51275 KB in 5349 ms                    (origin/main 5278 ms)
```

before the low files kept two calls in flight, the album behind low files took 4986 ms to its first photo and 8188 ms
to all four: twelve calls of the files ahead, most of them 400 kb photos in one call, were on the link in front of it.
fetched ahead, the files take 20.9 s instead of the link's 15.2 s: two 128 kb calls at a 200 ms round trip carry about
350 kb/s of the 500

`onlyAFewFilesDownloadAtOnceFromADc` takes 1 mb files now: its 256 kb files came in one call each, so the third file's
first part was its last
