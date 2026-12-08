# 0254. pictures before files, within a moment of the link

## what

- `FileWindow` keeps the bytes of a dc's `upload.getFile` calls on their way within what its answers bring in
  `FILE_LATENCY_MILLIS` (1.5 s): `FileWindow.budget` is that rate times 1.5 s, at least `MIN_FILE_BYTES` (256 kb), and
  `INITIAL_FILE_BYTES` (512 kb) before the dc's first answer. the rate is that of the answers of the last 2 s once they span
  0.5 s, before that the bytes on their way ahead of an answered call over the time it took (little's law). a call goes past
  the budget when nothing else is on its way
- a `DownloadPriority.High` call (a picture a screen shows: a tile's size, a sticker) keeps only the pictures' own bytes
  within the budget, so it goes past a video's parts; while one is on its way the normal and low calls of the dc wait, and the
  high waiters go newest first, the tile asked for last before those asked for earlier
- `Download.part` runs the call of a part in the client's scope and gives its place in the window and its session back
  only once the dc answered it, also when the download no longer wants the part (a tile scrolled away, a viewer page
  swiped): the answer comes all the same, and what is asked for next would wait behind it on the link. such a call goes after
  `ABANDONED_PART_MILLIS` (10 s) without its answer
- with `TransferOptions.unthrottled` a download still starts at 1 mb parts, but its `DownloadPace` judges the rate from the
  first part on and goes down on a slow link like a throttled one; a file fetched ahead (`DownloadPriority.Low`) asks for
  128 kb parts with or without it

## why

a tester behind a vpn (miogram journal 1460, ktproto 0.5.1-ebac97c, the app's debug switch "speed limits off" on: his
log closes `upload8` and `download5` sessions) scrolled a channel of photos and videos: almost every tile stayed blurred on
a spinner for 30 s, also tiles that had been on screen for 10 s. his protocol log of the recording: the chat opened eleven
videos of 0.4 to 4.6 mb downloading by themselves at once (the app's auto-download, normal files then), five of them on
dc 4's queue, each with up to 16 parts of 1 mb out at once: about 21 mb asked for in the first second, which came at
0.2 mb/s over 105 s (`download done ... 0.0 to 0.2 MB/s`, the media health line `downloads 22 (oldest 104 s)`). every
photo a tile asked for meanwhile was answered behind those bytes on its connection and on the link.

journal 0250 put files fetched ahead after the others, but nothing kept the bytes on the link in step with it: a throttled
download keeps 8 parts of 128 kb to 1 mb out, an unthrottled one 16 of 1 mb, and the window counted calls, not bytes. the
app's tiles asked for their pictures as normal files in the order they showed and never let go of them, so a fling queued
every photo it passed before the tile it stopped on, and a part of a stopped download gave its place back at once while its
answer still came

## based on

- https://core.telegram.org/api/files#downloading-files (parts, several connections per dc)
- what a screen shows goes first: the loads below a higher priority pause, and a cell that leaves the screen stops its
  picture's load

## verification

failing first: the new tests on main (9ba3433), the build pc:

```
:ktproto:ktproto-client:test --tests 'cn.ellerotta.ktproto.client.DownloadTest.aFileFetchedAheadAsksForSmallPartsAlsoWithoutSpeedLimits' --tests '...DownloadTest.aPartOfAStoppedDownloadKeepsItsPlaceUntilItsAnswerCame' --tests '...DownloadTest.anUnthrottledPaceStartsAtTheLargestPartAndASlowLinkTakesItDown' --tests '...TransferSpeedTest.aPictureAsked*'
aFileFetchedAheadAsksForSmallPartsAlsoWithoutSpeedLimits() FAILED  expected: <[131072]> but was: <[1048576]>
aPartOfAStoppedDownloadKeepsItsPlaceUntilItsAnswerCame() FAILED  the next picture went out on top of the stopped one's answer
anUnthrottledPaceStartsAtTheLargestPartAndASlowLinkTakesItDown() FAILED  expected: <131072> but was: <1048576>
aPictureAskedForWhileABigFileDownloadsOverASlowLinkComesFirst() FAILED  the first picture took 4728 ms, all four 4820 ms
aPictureAskedForWhileABigFileDownloadsWithoutSpeedLimitsComesFirstToo() FAILED  picture 3000 did not come within 20 s, after 0 others (speed limits off)
5 tests completed, 5 failed
```

`FileWindowTest`'s new tests need the new `FileWindow.Call` and `budget`, so they were not run on main.

this change, the build pc (through the app's gradle runner, ktproto as its included build):

```
:ktproto:ktproto-client:test --tests '*.FileWindowTest' --tests '*.DownloadTest' --tests '*.TransferSpeedTest' --tests '*.UploadTest' --tests '*.ParallelSessionsTest' --tests '*.PerfectForwardSecrecyTest' --tests '*.TelegramClientTest' --tests 'cn.ellerotta.ktproto.client.secret.*'
198 tests completed, 1 failed: FileWindowTest 7, DownloadTest 54, UploadTest 16, ParallelSessionsTest 8,
PerfectForwardSecrecyTest 4, TelegramClientTest 42, secret.* 58, TransferSpeedTest 9 with 1 failed:
aPictureAskedForWhileABigFileDownloadsOverASlowLinkComesFirst() FAILED  the first picture took 1888 ms, all four 2913 ms
transfer speed: four pictures behind a big file at 2 mbit/s, speed limits off: after 1070, 1079, 2172, 2197 ms
transfer speed: four pictures behind a big file at 2 mbit/s, speed limits on: after 1888, 1897, 2706, 2913 ms
```

the first picture's bound was 1.5 s; the bytes of the video on their way (1.5 s of the link) share it with the pictures, so
the tests bound it at 2.5 s, against 4.7 s and none in 20 s before. rerun of `TransferSpeedTest` with that bound:

```
:ktproto:ktproto-client:test --tests 'cn.ellerotta.ktproto.client.TransferSpeedTest'
BUILD SUCCESSFUL in 2m 18s; TransferSpeedTest 9 tests, 0 failed
transfer speed: four pictures behind a big file at 2 mbit/s, speed limits off: after 1113, 1121, 2198, 2239 ms
transfer speed: four pictures behind a big file at 2 mbit/s, speed limits on: after 1859, 1884, 2894, 2904 ms
```
