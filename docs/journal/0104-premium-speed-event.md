# 0104. an event for the premium upsell on FLOOD_PREMIUM_WAIT

## what

- `ClientEvent.PremiumSpeedLimited(upload, seconds)`: the first `FLOOD_PREMIUM_WAIT_X` of a
  download or upload emits it on `events` (`PremiumWaitNotice` per transfer, passed to
  `backOff`); later waits of the same transfer are waited out silently
- `invokeOn` no longer waits out `FLOOD_PREMIUM_WAIT_X` itself on download and upload sessions
  (it did when X was under `floodWaitThresholdSeconds`, so short premium waits of downloads never
  reached `backOff`): the part loops wait them out and announce them
- `FakeCluster.downloadPartErrors`: queued errors per `upload.getFile` offset, like
  `uploadPartErrors` for parts
- `DownloadTest.premiumFloodWaitsAreAnnouncedOncePerDownload` (three waits on two parts of one
  download, one event; a second download without waits adds none) and `UploadTest.premiumFloodWaitsOfPartsAreWaitedOut`
  (four waits, one event)

## why

the item "an event for the premium upsell on `FLOOD_PREMIUM_WAIT`" of the app's todo list: the
app shows non-premium users that premium would make the slowed transfer faster

## based on

- https://core.telegram.org/api/files (`FLOOD_PREMIUM_WAIT_X`: the part must be repeated after
  X seconds; premium users are not limited)
- https://core.telegram.org/api/config (`upload_premium_speedup_notify_period`,
  `upload_premium_speedup_download`, `upload_premium_speedup_upload`, read by the app)

## verification

```
./gradlew :ktproto-client:test --tests '*DownloadTest*' --tests '*UploadTest*' -q
(no output, exit 0)
scripts/check-all.sh --no-integration
tree shaking: ok (build/reports/tree-shaking.md)
TOTAL                                         lines  94.0% (3700/3936)  branches  73.0% (2500/3425)
ktproto-client (test)                         tests   126  skipped   0  failed   0
TOTAL                                         tests   296  skipped   1  failed   0
```

## left

- nothing in the library; the app rate limits the notice by `upload_premium_speedup_notify_period`
