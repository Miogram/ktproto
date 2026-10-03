# 0042. parallel downloads and a start offset

## what

- `downloadFile(location, dcId, size, offset = 0, parallel = 4, retries = 3)`; existing calls
  with three arguments and `downloadProfilePhoto` keep working
  - with a known `size` up to `parallel` parts (1..8, `MAX_PARALLEL_DOWNLOADS`) are in flight on
    the download session; without it parts are fetched one at a time until a short part, as
    before
  - parts are emitted in file order: each part is an `async` in a supervisor scope, the flow
    awaits them in order, and a semaphore lets a new part start only when an earlier one was
    emitted, so at most `parallel` parts are held in memory. a part that fails surfaces only when
    its turn comes, so a request past a too large `size` cannot fail a finished download
  - `offset` resumes or seeks: requests start at the 512 kb boundary below it (every request is
    `offset` a multiple of 512 kb and `limit` 512 kb, which meets the 4 kb, 1 mb divisor and
    1 mb chunk rules without `precise`), the first part is cut to start exactly at `offset`
  - `FILE_MIGRATE_X` is handled by the download, not by `invokeOn`: the dc is shared by all
    parts, so a part that meets the migration moves the parts started after it
  - 5xx, transport errors and flood waits under the threshold are retried per part with a
    growing pause; the retry rule is shared with `uploadFile` (`backOff`)
- `FakeCluster`: `fileSize`, a mutable `fileDcId` (moving the file mid download),
  `failDownloadOffsetsOnce`, `downloadedOffsets`, and the real range rules of `upload.getFile`:
  `OFFSET_INVALID` for an offset that is not a multiple of 4 kb (1 kb with `precise`),
  `LIMIT_INVALID` for a limit that is not a multiple of 4 kb (1 kb), does not divide 1 mb (is
  above 1 mb with `precise`) or crosses a 1 mb boundary

## why

agents guide p1 item 5 and the app: one 512 kb part per round trip is slow for big files, and
video playback and resumed downloads need a start offset

## based on

- https://core.telegram.org/api/files#downloading-files
- https://core.telegram.org/method/upload.getFile
- https://core.telegram.org/api/datacenter#file-access

## verification

- `/tmp/ktg.sh :ktproto-client:test --tests '*DownloadTest*'`: 4 tests, 0 failed
  - a 4,003,349 byte file in 8 parts with 4 in flight: equal content, parts in order, the failing
    first part answered after parts 1-3 and nothing else before it
  - resume at 700,000 with a size and at 1 mb without one, nothing at `offset == size`
- `/tmp/ktg.sh build` (the gradle build behind a machine-wide lock): passes;
  `scripts/test-summary.py`: 148 tests, 0 skipped, 0 failed (`ktproto-client` 40)
  - the fake's `OFFSET_INVALID` and `LIMIT_INVALID`
- `/tmp/ktg.sh :ktproto-client:test`: see the step build below

## left

- media dcs, ipv6 fallback, file reference refresh and cdn redirects (journals 0043-0045)
- `upload.getFileHashes` for files from the master dc is not used: the master dc connection is
  already authenticated by mtproto
