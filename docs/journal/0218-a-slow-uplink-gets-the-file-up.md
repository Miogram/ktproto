# 0218. a slow uplink gets the file up

## what

- `MtProtoSession`: the time a write takes counts against nothing that judges the connection. the actor writes a
  container and waits in the write while the socket's buffer is full, the network taking its bytes all that while; once
  the write is done (`wrote`) the wait for the probe's answer (`probeSentAt`, and `probeStartedAt` for the answer time when
  the probe went in that write), the 30 s without data (`lastReceivedAt`) and the resend interval of every message out
  (`sentAt`) start that much later. so the answer timeout counts from the end of the write that took the call out: the
  server answers a container only once it has all of it
- `SessionConfig.maxContainerCallBytes` (default 1 mib, as before): past the first call a container takes calls of at most
  that many bytes (acks and pings do not count; the first call always goes, behind the acks and the ping in front of it).
  `TelegramClient` gives its download and upload sessions 64 kb (`FILE_CONTAINER_CALL_BYTES`), so each upload part goes in a
  container of its own and no part's answer waits behind another part's bytes; small calls still share containers
- `uploadFile`:
  - parts of 128 kb (`UPLOAD_PART_SIZE`, was 512 kb), doubled only for a file that would need more than 4000 parts
    (`uploadPartSize`: 256 kb past 500 mb, 512 kb, `MAX_UPLOAD_PART_SIZE`, past 1000 mb). unthrottled uploads keep 512 kb parts, 16 in flight
    (`UNTHROTTLED_PARALLEL_UPLOADS`)
  - `UploadWindow`: 2 parts in flight at first (`START_UPLOAD_WINDOW`), 2 more for each part answered within a third of
    the session's answer timeout (5 s by default), up to `parallel` (default `MAX_PARALLEL_UPLOADS`, now 64 of 128 kb: the
    8 mb that 16 parts of 512 kb were, so a fast path with a long round trip stays as fast); a part that took longer halves
    it, at least to 1, once for each window's worth of answers; and 1 part at a time while a session of the upload or the
    dc's main session gets no answer (`TelegramClient.struggling`, `MtProtoSession.gettingThrough`, looked at again each
    second while the window is full)
  - `Upload.Progress` comes for each part with its `fileId`, `partSize` and `part`; `uploadFile(resume =
    UploadResume(fileId, partSize, saved))` sends only the parts not saved, under that file id, and first reports the bytes
    saved (`part` -1); a resume whose part size telegram would not take or whose parts are not of the file is ignored
- testing: `FakeCluster.uploadPartCalls` (how often each part of each file id reached the server) and `heldUploadParts` (a
  part held on the server until a deferred completes); `LatencyProxy.upBytesPerSecond` caps what all its connections
  deliver toward the server together, `upBytes` counts it (client tests)

## why

a tester (jelebruh, 0.2.7, mobile data on a very bad link) sent a 5 mb video that never got up; he cancelled it after 25
min (`/Users/ian/miogram/.qa/jele-1130/REPORT.md`, log `/tmp/jele/protocol-log.txt` lines 10335–13930). the upload
started at 18:48:25 on four upload sessions, ten `SaveFilePart` of 512 kb at once in containers of two (up to 1 mib).
18:48:40.504, exactly 15 s later: `nothing received 15001 ms after a call, reconnecting`; then `no data for 30001 ms`,
`send failed: write stalled: 16384 bytes not sent in 30000 ms`, and `re-sending SaveFilePart` × 7 at 18:49:01, 18:55:37,
18:56:27, 18:57:18, 18:58:09, 19:11:28, 19:12:34, 19:13:47. no `row 3 uploaded`, no rpc error, no flood wait. texts sent
right after it went in seconds.

the session timed a call's answer from before the container went out, and on a link that could not move a 1 mib
container in 15 to 30 s no answer could come in time: every connection was ended, and every unanswered part written again
from its first byte on the next one (journal 0145 made downloads 128 kb parts for the same kind of link; uploads stayed at
512 kb). in a session test a 256 kb part written at 64 kb/s with a 1 s answer timeout shows it: `nothing received 4273 ms
after a call, reconnecting` on every connection and the call never done.

why not a written-bytes counter, as the diagnosis proposed: the actor itself writes, and waits in the write, so nothing
of it ticks while a write is under way, and after it a counter moves only by the actor's own writes. the pings it writes
every 20 s into the socket's buffer of a dead connection would have moved such a counter and kept that connection alive for
good. the time spent in a write is the network taking bytes: only that is not held against the connection.

telegram android uploads in 128 kb parts (`FileUploadOperation`), fewer at a time on a slow network.

## based on

- the report and the tester's protocol log above; journals 0145 (128 kb download parts on a slow link), 0196 (16 parts of
  512 kb in flight, `TransferSpeedTest`), 0216 (the answer timeout, `gettingThrough`)
- https://core.telegram.org/api/files#uploading-files (part sizes: a multiple of 1 kb dividing 512 kb, at most 4000 parts;
  the file id chosen by the client, parts saved under it)
- https://core.telegram.org/mtproto/service_messages#deferred-connection-closure--ping

## verification

on the build pc through miogram's included build (`/tmp/wt-slowupload`, `includeBuild("../ktproto")`), jvm:

- red, with the new tests on the code before (`git apply` of the change taken back for the run):
  `./gradlew :ktproto:ktproto-session:test --tests '*FakeServerSessionTest.aLargeWriteOnASlowUplink*'
  :ktproto:ktproto-client:test --tests '*UploadTest.aSlowUplinkGetsEveryPart*' --continue`: `BUILD FAILED in 2m 35s`,
  `FakeServerSessionTest` 1 test 1 failure (`nothing received 4273 ms after a call, reconnecting`, then `nothing received
  4141 ms …` on the next connection, the call never done), `UploadTest` 1 test 1 failure (progress `[0, 262144, 786432]`,
  steps of 256 and 512 kb). that red run had the uplink at 128 kb/s and a 3 s answer timeout; the test now has 88 kb/s and
  4 s, so a part alone takes longer than a third of the timeout and two together fit in it with a second to spare; the old
  code fails it the same way (its steps are 256 and 512 kb whatever the rate)
- green: `./gradlew :ktproto:ktproto-session:test :ktproto:ktproto-client:test --tests '*UploadTest*' --tests
  '*TransferSpeedTest*' --tests '*SecretFilesTest*' --tests '*DownloadTest*' --tests '*ParallelSessionsTest*' --tests
  '*ReconnectTimingTest*'` with miogram's outgoing and upload tests (miogram journal 1163): `BUILD SUCCESSFUL in 8m 24s`;
  session 96 tests 0 failures (`FakeServerSessionTest` 43, with `aLargeWriteOnASlowUplinkIsNotMistakenForADeadConnection`
  in 4.5 s on one connection and `aFileSessionSendsEachPartInAContainerOfItsOwn`); client `UploadTest` 14,
  `TransferSpeedTest` 3, `SecretFilesTest` 4, `DownloadTest` 47, `ParallelSessionsTest` 6, `ReconnectTimingTest` 4, 0
  failures; `aSlowUplinkGetsEveryPartThroughWithoutSendingItOverAndOver` 9.5 s. `TransferSpeedTest`: `upload 51275 KB in
  5085 ms, 10083 KB/s at a 500 ms round trip` (under its 6 s; 3.8 s with 16 parts of 512 kb from the start, journal 0196)
- after the last change (a container's messages stamped when it is built, not when the flush began):
  `:ktproto:ktproto-session:test :ktproto:ktproto-client:test --tests '*UploadTest*' --tests '*TransferSpeedTest*' --tests
  '*DownloadTest*'` and the app's `OutgoingUploadsTest`: `BUILD SUCCESSFUL in 3m 40s`, session 96 tests, `UploadTest` 14,
  `TransferSpeedTest` 3 (`upload 51275 KB in 5091 ms`), `DownloadTest` 47, 0 failures
- an earlier run of the same set failed `DownloadTest.fileMigrationMidDownloadMovesTheWorkers` once (no part from dc 1,
  the race journal 0216 saw); it passed in both runs above

## left

- the bytes a write left in the kernel's send buffer still go out after the write returned; on a link whose buffer holds
  more than the answer timeout's worth the probe can still end a connection. the window keeps few parts out then, and
  0216's doubling of the answer timeout after an unanswered connection still applies
- the window measures a part from its call to its answer, retries and flood waits included; a premium wait halves it
- a fast path with a long round trip starts slower: 2 parts, growing by 2 per quick answer, so the 50 mb of
  `TransferSpeedTest` take 5.1 s instead of 3.8 s, with 0.9 s left under its bound
- the app keeps the parts saved only in the process (miogram journal 1163); across a restart a file goes up from its
  first part
