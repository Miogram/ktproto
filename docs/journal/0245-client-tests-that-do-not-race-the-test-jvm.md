# 0245. client tests that do not race the test jvm

## what

a sweep of every test of `ktproto-client` for assertions that fail when the test jvm gets little cpu: a test-side trigger
that must come before the client or the fake does something else, a fixed `delay` followed by an assertion that something
happened, an upper bound on wall time, a short `withTimeout` around what takes milliseconds. each now waits on a signal
from the fake or the client, or asserts the property the test is about. bounds that stay on the wall clock or a measured
rate are listed under "left" with their margins

testing (`ktproto-testing`):

- `FakeCdn.heldOffsets`: a cdn part waits until its deferred completes, then goes on with the file token of that moment,
  like `FakeCluster.heldDownloadOffsets` (journal 0244)
- `FakeCluster` records an answered part's offset and limit together, so `downloadedOffsets` and `downloadedLimits` pair up
  also when two connections answer at once (two tests zipped them)
- `FakeTelegramServer.acceptTimes` (when each connection was accepted) and `FakeUpdates.channelDifferenceTimes` (when each
  `updates.getChannelDifference` came), for gaps measured where they happen

`DownloadTest`:

- `fileMigrationMidDownloadMovesTheWorkers`: the parts after the first wait on dc 2 until the collector moved the file, so
  they meet `FILE_MIGRATE_1`; every one of them comes from dc 1 (was: at least one)
- the same hold for the media address that dies under a download (`aDownloadGoesOnOverTheRegularAddressWhenTheMediaOneDiesUnderIt`,
  instead of 200 ms per part; its collector also waits until the media key is stored) and the expired cdn token (`FakeCdn.heldOffsets`)
- `aBigDownloadThatFailsOnTheWayStillAssemblesTheFile`: the connections drop when the 3 mb part reaches the server and the
  reference expires when the 9 mb part does, not when the collector gets them
- `parallelPartsAreEmittedInFileOrder`, `aSlowPartDoesNotHoldUpThePartsAfterIt`: part 0 is held until other parts were
  answered (was: a retry half a second later, a part 1.5 s slow)
- `aBigFileComesInLargePartsOverFourSessionsAtOnce`, `anUnthrottledDownloadAsksForOneMbPartsFromTheFirstOverEightSessions`:
  each session's first part is held until all are answered at once (was: 150 ms per part, hoping for overlap)
- `aBigRedirectedFileComesFromTheCdnInLargeCheckedParts` runs unthrottled: 1 mb cdn parts from the first, each checked
  against the 128 kb hashes; the pace's growth is left to the `DownloadPace` tests on their fake clock
- `idleCdnSessionsAreClosedAndKeepTheirKey` counts the cdn's new sessions, not its open connections, of which one may
  already have idled out; `aCdnThatNeverAnswersMovesTheDownloadToTheMasterDc` makes the cdn key with a first download,
  so its 2 s call deadline covers the unanswered calls alone; `aHighPriorityFile…` starts its downloads undispatched
  instead of `delay(200)`
- short timeouts around waits of milliseconds dropped (the test's 120 s guard stays)

`TransferSpeedTest`, `UploadPaceTest`, `UploadTest` (the speeds are still printed):

- the 50 mb download: 8 parts in flight (`FilePart.inFlight`) and 1 mb parts from 8 mb on, instead of under 6 s; the
  upload: 63 or more parts in flight, 128 kb parts, four sessions, instead of under 6 s; the unthrottled download: 16 in
  flight, 1 mb parts, eight sessions, instead of under 4 s
- the files over a slow downlink: no time bound, the connections opened and the bytes received (nothing twice) stay
- the download whose connection dies: the session's own line `while the dc answers its other sessions, reconnecting`
  instead of under 20 s
- the 12 kb/s uplink: one part at a time (`Upload.Progress.inFlight` 0) and under one part plus 8 kb up during each main
  call, instead of bounds of 1.3 times the bytes' time and 4 s; the stall starts once a third of the photo is up instead
  of after 8 s, and the read after it is answered with under 3 parts up; the pace that comes back keeps its `inFlight`
  check without the 8 s
- `theUplinkKeepsOneSmallPartOut…`: 500 ms around a suspending wait raised to a 10 s hang guard

the other classes:

- `TelegramClientTest`: the flood wait test waits for the client's `flood wait` line instead of 300 and 500 ms; slowmode
  asserts that no call waited at the gate instead of under 2 s; the dead first address measures the dial up to the live
  address's accept (`acceptTimes`) against the 5 s connect timeout instead of the whole connect under 3 s; the config
  test waits until the connections are closed before it counts; the update test waits for the server's `getState`
- `UpdatesManagerTest`: waits for the difference, the resyncs and the polls instead of fixed drains; after `closeChannel`
  a pushed marker shows the close was taken with no poll out; poll gaps and the gap's one second wait are measured on the
  server's timestamps; `repeatedDifferenceTooLongBacksOff` waits for its resyncs and reads "at once" from the back-off log
- `ParallelSessionsTest`: the file sessions' move to ipv4 is read from the proxies' accept counts and the client's log
  instead of a 150 ms sampler; the no-answer case waits for its log line before the 3 s window
- `ReconnectTimingTest`: each run asserts the way back it took (one `getDifference` and no key exchange, binding or
  `bad_server_salt` for a resume; no back-off for a dropped connection or a network change; the answer timeout, not the
  idle rule, for a dead socket) instead of 400 ms, 800 ms and 9 s; the times are printed as before
- `ProxyTest`: the tarpit holds the connection until the ping returns, so only the ping's own timeout can end it (was:
  under 3 s against a 10 s tarpit); `SecretChatsLimitsTest`: chat b is answered while chat a's resends still go out,
  instead of within 3 s; `DialerTest`'s only hang guard 5 s to 60 s; short timeouts dropped in `PasswordTest`,
  `PerfectForwardSecrecyTest` and `TelegramClientTest`

`docs/TESTING.md` and `docs-site/guide/testing.md` describe the tests and the new fake members

## why

the third run of the re-tagged v0.5.0 (publish job, a runner with two cores) failed in `:ktproto-client:test`:
`DownloadTest > fileMigrationMidDownloadMovesTheWorkers() FAILED`, `Expected value to be true` at `DownloadTest.kt:157`.
the test moved the file to dc 1 when its collector got the first part; on a busy runner every part had come from dc 2 by
then, and dc 1 got no `upload.getFile`. the same race as journal 0244's file reference test, so the whole suite was swept
instead of one test at a time

the contention below reproduces it: 1 of 2 runs of origin/main failed on this test

## based on

- https://core.telegram.org/api/files (`FILE_MIGRATE_X`, cdn redirects)
- https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines/-coroutine-start/-u-n-d-i-s-p-a-t-c-h-e-d.html

## verification

on the mac (8 cores; the pc slot was busy), each run under contention: eight `yes > /dev/null` running for the whole
gradle run and the test jvm told it has two cpus (`-XX:ActiveProcessorCount=2`, a throwaway `testCpus` property in
`ktproto-client/build.gradle.kts`, not kept), load average 17 to 20; `./gradlew --max-workers=4 -Dorg.gradle.jvmargs=-Xmx3g
:ktproto-client:test --rerun --continue`, one hold of the mac gradle slot per run

origin/main 4faa3ef (a worktree of its own):

```
base-1: BUILD SUCCESSFUL in 10m 27s
base-2: 331 tests completed, 1 failed
DownloadTest > fileMigrationMidDownloadMovesTheWorkers() FAILED
```

this change, five runs (the first and the last with `:ktproto-testing:test`, the last also `:ktproto-session:test`):

```
fix-1: BUILD SUCCESSFUL in 8m 46s   ktproto-client 331 tests, 0 failed; ktproto-testing 12, 0 failed
fix-2: BUILD SUCCESSFUL in 8m 29s   331 tests, 0 failed
fix-3: BUILD SUCCESSFUL in 8m 27s   331 tests, 0 failed
fix-4: BUILD SUCCESSFUL in 8m 26s   331 tests, 0 failed
fix-5: BUILD SUCCESSFUL in 8m 29s   331 tests, 0 failed; ktproto-testing 12, ktproto-session 113, 0 failed
DownloadTest 34.4 to 35.6 s in each
transfer speed: download 51275 KB in 4603 ms, 11139 KB/s at a 500 ms round trip   (fix-5)
transfer speed: upload 51275 KB in 5398 ms, 9499 KB/s at a 500 ms round trip
```

## left

- still on the clock or a measured rate, each with a wide margin:
  - `UploadTest.aPhotoOverATwelveKilobyteUplinkGetsUpSoonAfterA36SecondStall`: under the stall plus the bytes' time
    (56 s, the proxy's clock) plus 24 s, eight times the 3 s the way back took (journal 0224)
  - the 1 mb parts of the 50 mb download need 2 mb/s against about 8 mb/s offered; the upload's ramp, parts answered
    within 2 s against a 0.5 s round trip; `aBigFileComesInLargeParts…`, 512 kb parts at 1 mb/s on loopback
  - `TelegramClientTest.aDeadFirstAddressDoesNotHoldUpTheConnection`: the dial under 5 s against about 250 ms;
    `UpdatesManagerTest.withoutATimeoutAnOpenChannelIsPolledEverySecond`: three poll gaps under 6 s against 3 s
  - `aSlowPartDoesNotHoldUpThePartsAfterIt` waits up to 30 s for 9 parts that come in milliseconds, only for a clear
    message; `aCdnThatNeverAnswers…` needs its call to reach the connected cdn within the 2 s deadline
- `theUplinkKeepsOneSmallPartOut…` no longer tells a part woken by the end of the main call from one woken by the
  uplink's 1 s recheck; that needs the recheck injectable in `Uplink`
