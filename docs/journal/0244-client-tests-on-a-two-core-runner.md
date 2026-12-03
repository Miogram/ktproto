# 0244. the client tests on a two-core runner: a file reference test that raced its collector, a speed test that ran out of heap

## what

- `DownloadTest.expiredFileReferencesAreRefreshedOnce` holds every part after the first on the fake server
  (`FakeCluster.heldDownloadOffsets`, new) until the collector got the first part and let the reference expire, so the
  parts out with the old reference meet `FILE_REFERENCE_EXPIRED` however late the collector runs
- testing: `FakeCluster.heldDownloadOffsets`, file offsets whose next `upload.getFile` waits on the server until its deferred
  completes, then goes on with the file reference of that moment (like `heldUploadParts` for uploads)
- testing: a `FakeTelegramServer` keeps at most 16 mb of answers for calls sent again under their msg_id, the oldest
  dropped first; it kept every answer for its whole life, 50 mb for the 50 mb downloads of `TransferSpeedTest`
- `TransferSpeedTest`'s two 50 mb downloads check each part against the file as it comes instead of keeping the parts and
  copying them into one array

## why

the two github runs of the re-tagged v0.5.0 (runners with two cores) failed in `:ktproto-client:test`, each on something
else:

1. publish job: `DownloadTest > expiredFileReferencesAreRefreshedOnce() FAILED`, `expected: <1> but was: <0>` at
   `DownloadTest.kt:188`. the test expired the reference when its collector got the first part. the download asks for the
   parts of a file of known size well ahead of its collector, the file is 1.2 mb in ten 128 kb parts: on a busy runner every
   part was answered before the collector ran, none met the expired reference and nothing was refreshed. a race of the test; the download shares one
   refresh among the parts that failed with the same reference (`Download.refreshFrom`, by generation), which the run below
   keeps proving
2. ci job: `Gradle Test Executor 8 FAILED … java.lang.OutOfMemoryError: Java heap space` at `TransferSpeedTest.kt:93`,
   `ByteArrayOutputStream.toByteArray` in `aBigDownloadKeepsEnoughBytesInFlightForAHalfSecondRoundTrip`. the test jvm has
   `maxHeapSize = "1g"` (build-logic, every module). no test leaks: the live heap after a full gc stayed at 35 to 87 mb
   from the first test class to the last (the whole module under `-Xlog:gc`, below). the download test alone needed most
   of it: g1 on a 1 gb heap has 1 mb regions, a byte array of 512 kb or more takes regions of its own (humongous), and a
   part of 1 mb plus its array header takes two. the heap dump at the oom of a run with 384 mb (`TransferSpeedTest` only),
   its byte arrays of 512 kb and more counted from the dump:

   ```
   67108864 bytes x 1  = 64 MB   the ByteArrayOutputStream's buffer
   52506577 bytes x 1  = 50 MB   FakeCluster.fileBytes
    1048592 bytes x 48 = 48 MB   the fake server's cached answers (every part, never dropped)
    1048576 bytes x 48 = 48 MB   the parts the test kept
   ```

   306 regions of 384 held, and the copy of 50 mb (`toByteArray`) found no 50 regions in a row. with 1 gb the same test
   peaked at 479 humongous regions in a run with 512 mb, and young collections left 491 of 512 mb in use: on 1 gb it fit
   with less room than it looks, and a runner that resent parts (each copy cached once more under its new msg_id) or
   collected later ran out

the 1 gb stay as they are: the module's live heap is under 100 mb between tests, and after this change the speed tests run
in 384 mb

## based on

- https://docs.oracle.com/en/java/javase/17/gctuning/garbage-first-g1-garbage-collector1.html (humongous objects: half a
  region or more, in contiguous regions)
- https://core.telegram.org/api/file_reference

## verification

on the mac (the pc slot was taken for hours), `./gradlew --max-workers=4 -Dorg.gradle.jvmargs=-Xmx3g`, the test jvm held
to two cpus (`-XX:ActiveProcessorCount=2 -XX:+UseG1GC -Xlog:gc*`, a throwaway change of `ktproto-client/build.gradle.kts`,
not kept), a sampler taking `jcmd GC.class_histogram` every 8 s

the whole module before the speed test change (`:ktproto-client:test --rerun`; the cap of the fake server's answers was
written while it compiled and may be in it), with throwaway copies of the reference test whose collector waits 1 s before
it expires the reference:

```
333 tests completed, 1 failed
DownloadTest > demoOldWithALateCollector() FAILED   (the old test)   expected: <1> but was: <0>
demoNewWithALateCollector   passed, 1.403 s       (held parts)
expiredFileReferencesAreRefreshedOnce   passed, 1.097 s
live heap after the 63 sampled full gcs: 35 to 87 mb; largest heap after any gc 436 mb of 1 gb
```

`:ktproto-client:test --tests '*TransferSpeedTest*'`, test heap 384 mb, origin/main's test and fake server:

```
Gradle Test Executor 3 FAILED
    java.lang.OutOfMemoryError: Java heap space
        at …TransferSpeedTest$aBigDownloadKeepsEnoughBytesInFlightForAHalfSecondRoundTrip$1.invokeSuspend(TransferSpeedTest.kt:93)
Pause Full (G1 Compaction Pause) 342M->342M(384M)
```

and with 512 mb it passed at the edge (humongous regions up to 479, 491 of 512 mb in use after young collections)

the same with this change, `--tests '*TransferSpeedTest*' --tests '*DownloadTest*'`, test heap 384 mb:

```
BUILD SUCCESSFUL in 2m 22s
DownloadTest 48 tests, 0 failed; TransferSpeedTest 5 tests, 0 failed
live heap after full gcs at most 191 mb of 384
transfer speed: download 51275 KB in 4463 ms, 11489 KB/s at a 500 ms round trip
transfer speed: unthrottled download 51275 KB in 2259 ms, 22698 KB/s at a 500 ms round trip
```

then the modules the fake server serves, as they build (test heap 1 gb, all cpus, no gc logging):

```
./gradlew :ktproto-testing:test :ktproto-session:test :ktproto-client:test --rerun --continue
BUILD SUCCESSFUL in 8m 38s
ktproto-testing 12 tests, ktproto-session 113, ktproto-client 331, 0 failed
expiredFileReferencesAreRefreshedOnce 0.286 s
transfer speed: download 51275 KB in 4608 ms, 11127 KB/s at a 500 ms round trip
```

## left

- `aBigUploadKeepsEnoughBytesInFlightForAHalfSecondRoundTrip` still compares the whole file (`uploadedFile`, 50 mb), which
  checks the size rules of the parts too; it fits the 384 mb above
