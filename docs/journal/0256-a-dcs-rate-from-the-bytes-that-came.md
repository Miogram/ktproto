# 0256. a dc's rate from the bytes that came, a file's parts in its order

## what

- `FileWindow.measure`: until the answers of the last moments span 0.5 s, the rate of a dc's answers is the bytes its
  answers brought since the answered call went out (`Call.deliveredBefore` against the window's running `delivered`),
  that call's own included, over the time it took. before (journal 0254) it was the bytes on their way when the call
  went out, its own included, over that time (little's law), which counts every call that went out before it in the
  same moment as if the dc had answered those first
- `downloadFile` starts each part's coroutine undispatched: it runs in the loop that asks for the parts until it waits
  for its place in the dc's window, so the parts of a file take their places in the order of the file. before, each part
  took its place once the dispatcher ran its coroutine, and a pool of several threads (the app's `Dispatchers.IO`) runs
  them in any order

## why

miogram's release gate on integrate/039 failed
`FileDownloadTest.aTilesPictureComesWhileAFileATapAskedForDownloadsOverASlowLink` (miogram journal 1460) in 2 of 3 runs:
`the tile's picture took 3895 ms behind the file`, against a bound of 3 s. the test downloads a 1.3 mb document over the
fake's link of 200 000 bytes/s (`FakeTelegram.downlinkBytesPerSecond`: whole answers one after another, in the order the
dc answers them) and asks for a tile's 60 kb picture a second after the document's first part. on the build pc it passed
5 runs of 5, 1246 ms in each of the three timed. the picture's call reached the server at once and waited behind the
parts on the link.

the window's budget, read in the test: 512 kb before the first answer, then 1148074 bytes (765 000 bytes/s for a link of
200 000), then about 300 kb. the four parts of 128 kb that go out before the first answer go on four download sessions,
and the dc answers them in the order they reach it, which is not the order the window let them out. when the last of
them came first, after 0.66 s, it carried `ahead` = 512 kb, so the link looked four times as fast for half a second:
eight parts went out, 1 mb on the link, and the picture asked for a second later came 3.2 to 3.9 s later. on a real link
the same happens when the calls reach the dc out of order and its answers queue one after another at the slow hop. the
bytes that came since a call went out never count a call whose answer has not come. with the fake changed for a run to
answer the first four parts in the reverse of the order they reached it, the budget went to 1182604 bytes and the
picture took 3231 ms.

a run in the same test also failed `the file is still on its way`: the document was done before the picture. the part
at offset 0 had gone out fifth or later, so its answer was the ninth and the test, which waits for the first part,
asked for the picture only as the document ended. the collector emits a file's parts in order, so a part taken before
the first one only delays everything a screen shows of it.

## based on

- delivery rate estimation (the bytes delivered over the interval since a packet went out, never the bytes in flight
  at its send): https://datatracker.ietf.org/doc/html/draft-cheng-iccrg-delivery-rate-estimation
- https://core.telegram.org/api/files#downloading-files (parts of a file in parallel over several connections of a dc)

## verification

failing first: the new tests on main (a241e1b), this mac (the build pc was taken):

```
MIOGRAM_LOCAL=1 /tmp/wt-gifts-gradle.sh --continue :ktproto:ktproto-client:test --tests 'cn.ellerotta.ktproto.client.FileWindowTest' --tests 'cn.ellerotta.ktproto.client.DownloadTest.aDownloadsPartsTake*' --rerun
DownloadTest > aDownloadsPartsTakeTheirPlacesInTheOrderOfTheFileWhateverOrderTheyStartIn() FAILED
  expected: <[0, 131072, 262144, 393216]> but was: <[524288, 655360, 786432, 917504]>
FileWindowTest > theFirstAnswerTellsTheRateByTheBytesThatCameWhicheverCallTheDcAnsweredFirst() FAILED
  expected: <262144> but was: <786432>
9 tests completed, 2 failed
```

the first run of the download test on main hung instead of failing: its download, left on the closed dispatcher,
never ended. the test now cancels it while the dispatcher still runs.

this change:

```
MIOGRAM_LOCAL=1 /tmp/wt-gifts-gradle.sh --continue :ktproto:ktproto-client:test --tests 'cn.ellerotta.ktproto.client.FileWindowTest' --tests 'cn.ellerotta.ktproto.client.DownloadTest' --tests 'cn.ellerotta.ktproto.client.TransferSpeedTest' :data:ktproto:testDebugUnitTest --tests 'app.miogram.FileLoaderStallTest' :app:testProdDebugUnitTest --tests 'app.miogram.FileDownloadTest' --tests 'app.miogram.MediaHealthTest' --tests 'app.miogram.ProfilePhotoPreloadTest' --tests 'app.miogram.DownloadsSaverTest' --tests 'app.miogram.SaveToDownloadsFlowTest' --tests 'app.miogram.NativesDownloadTest' --rerun
BUILD SUCCESSFUL in 13m 24s
FileWindowTest 8 tests, 0 failed; DownloadTest 55, 0; TransferSpeedTest 9, 0; the app's FileLoaderStallTest 1, 0;
FileDownloadTest 14, 0; MediaHealthTest 1, 0; ProfilePhotoPreloadTest 2, 0; DownloadsSaverTest 3, 0;
SaveToDownloadsFlowTest 2, 0; NativesDownloadTest 3, 0
transfer speed: four pictures behind a big file at 2 mbit/s, speed limits on: after 1952, 1992, 2950, 2973 ms
transfer speed: four pictures behind a big file at 2 mbit/s, speed limits off: after 1629, 1733, 1751, 1763 ms
transfer speed: download 51275 KB in 5174 ms, 9910 KB/s at a 500 ms round trip
```

## left

- the rate before the answers span 0.5 s reads low while several answers arrive together (a link the sessions share
  fairly): the first of four reads a quarter of the link, and the estimate reaches it with the last of them. journal
  0254's estimate read the same there once the last came, and more than the link when the dc answered out of order
