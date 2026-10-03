# 0044. file reference refresh in downloads

## what

- `downloadFile(..., refresh: (suspend () -> TypeInputFileLocation)? = null)`: on
  `FILE_REFERENCE_EXPIRED`, `FILE_REFERENCE_INVALID` or any other `FILE_REFERENCE_*` error the
  download calls `refresh` and repeats the part with the returned location from the same offset
  - the app supplies `refresh`: it knows where the file came from (a message, a profile photo,
    a sticker set) and fetches it again for a new `file_reference`
  - parts that fail with the same reference share one call: the location carries a generation,
    and a part refreshes only when nobody replaced the reference it used
  - a part refreshes at most twice (once for itself, once when another part refreshed at the
    same time), then the error fails the download, so a `refresh` that keeps returning stale
    references cannot loop
  - without `refresh` the error fails the download as before
- `FakeCluster`: the fake document has a `fileReference` (empty at first, so old tests keep
  working); `expireFileReference()` replaces it, and `upload.getFile` with an expired reference
  answers `FILE_REFERENCE_EXPIRED`, with an unknown one `FILE_REFERENCE_INVALID`

## why

file references expire after a while; a long download, a resumed one or a file from an old
message failed with `FILE_REFERENCE_EXPIRED` and the app had to start over

## based on

- https://core.telegram.org/api/file-references
- https://core.telegram.org/api/files#downloading-files (the errors of `upload.getFile`)

## verification

- `./gradlew :ktproto-client:test --tests '*DownloadTest*'`: 10 tests, 0 failed
  - the reference expires after the first part of 8 with 4 in flight: equal content, one
    `refresh` call for all parts
  - an expired reference without `refresh` fails with `FILE_REFERENCE_EXPIRED`; a `refresh`
    that returns a wrong reference is called twice, then `FILE_REFERENCE_INVALID` fails the
    download
- `./gradlew build`: passes; `scripts/test-summary.py`: 154 tests, 0 skipped, 0 failed
  (`ktproto-client` 46)

## left

- refreshing the reference of other calls (`messages.sendMedia` with a stale `inputDocument`,
  `photos.updateProfilePhoto`) is up to the caller
