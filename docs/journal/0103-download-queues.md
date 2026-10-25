# 0103. a cap on files downloading at once per dc

## what

- `downloadFile` takes a slot of its dc's queue before its first part and keeps it while its flow
  runs (`DownloadQueues`, a `Semaphore` per dc and size class, held by the client): files up to
  `LARGE_DOWNLOAD_SIZE` (20 mb) and files without a size in the small queue, bigger ones in the
  large one; more files wait
- `setDownloadQueueLimits(small, large)` takes the app config's
  `small_queue_max_active_operations_count` and `large_queue_max_active_operations_count`; until
  it is called 5 and 2 apply (`DEFAULT_SMALL_DOWNLOADS`, `DEFAULT_LARGE_DOWNLOADS`), the example
  values of /api/config. a changed limit makes new slots, running downloads keep theirs
- `DownloadTest.onlyAFewFilesDownloadAtOnceFromADc` (two slots, three held collectors: the third
  file waits until the gate opens) and `downloadQueuesAreKeptPerDcAndSize`

## why

the item "a cap on files downloading at once per dc" of the app's todo list

## based on

- https://core.telegram.org/api/config (`small_queue_max_active_operations_count`,
  `large_queue_max_active_operations_count`: "a soft limit, specifying the maximum number of
  files that should be downloaded in parallel from the same dc")

## verification

```
./gradlew :ktproto-client:test --tests 'cn.ellerotta.ktproto.client.DownloadTest' -q --max-workers=2
DownloadTest tests="23" skipped="0" failures="0" errors="0"
scripts/check-all.sh --no-integration
tree shaking: ok (build/reports/tree-shaking.md)
TOTAL                                         lines  94.0% (3692/3927)  branches  72.9% (2493/3419)
ktproto-client (test)                         tests   125  skipped   0  failed   0
TOTAL                                         tests   295  skipped   1  failed   0
cd ../ktproto-poc && ./gradlew :app:testSandboxDebugUnitTest :app:assembleSandboxDebug
exit 0; app 201 tests, none failed
```

## left

- the app does not pass its app config's values yet; the defaults apply
