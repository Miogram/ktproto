# 0273. an unthrottled download begins small

## what

- `DownloadPace`: with `TransferOptions.unthrottled` a download of a known size begins with 128 kb parts like any other and
  takes the larger sizes from its first part on. until half a second of arrivals tells the rate, each part is judged alone, its own
  bytes over its own time: the link carries at least that, so until then the size only grows
- without a size, one part at a time, it still asks for 1 mb parts from the first one

## why

a tester's log with the debug switch that lifts the client's limits on, over mobile data and a vpn: a song was tapped, the
player's first `upload.getFile` asked for 1 mb at offset 0, and the answer came 45 s later. nothing played until then: 128 kb of
the same link are 6 s.

the switch is there for speed on a fast link, and there the small beginning costs a round trip or two, then the parts are 1 mb as
before. the bytes in flight over a part's time, by which a big throttled file judges its first part, do not work here: of the
sixteen parts asked for most wait for their place in the dc's window (`FileWindow.budget`), so 2 mb over 0.6 s looked like 3 mb/s
on a link of 250 kb/s.

## verification

- `TransferSpeedTest.aSongOverABadLinkBeginsAfterASmallPartWithoutSpeedLimitsToo`: over a link of 64 kb/s that a picture was measured
  on, the first part of a 6 mb song is there after 4.2 s; the 1 mb part of before takes 16 s of that link
- `DownloadTest.anUnthrottledPaceGrowsWithWhatEachPartAloneShows`: 128 kb after 50 ms brings 1 mb parts at once, parts of 0.6 s on a
  2 mbit/s vpn never do, a dc 0.3 s away gets them after half a second
- a 50 mb file at a 500 ms round trip still comes faster with the switch than without it: 3.6 s against 4.8 s
- four pictures asked for behind a big file at 2 mbit/s come after 2.4 to 2.9 s with the switch, as without it (1.8 to 2.9 s);
  they were a second faster while the file's first 1 mb part had its pace taken down, so that test allows 3 s for the first

```
/tmp/standalone-gradle.sh /Users/ian/miogram/wt/ktp-cache :ktproto-client:test --tests '*DownloadTest*' --tests '*TransferSpeedTest*' \
  --tests '*FileWindow*' --continue
BUILD SUCCESSFUL
DownloadTest: tests="56" skipped="0" failures="0" errors="0"
TransferSpeedTest: tests="10" skipped="0" failures="0" errors="0"
FileWindowTest: tests="8" skipped="0" failures="0" errors="0"
```

## left

nothing
