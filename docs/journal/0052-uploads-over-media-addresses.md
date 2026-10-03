# 0052. uploads over media addresses

## what

- upload sessions (`Kind.Upload`) dial the dc's `media_only` address first, like download
  sessions, and fall back to the regular one when there is none or it cannot be reached
- `UploadTest.uploadsUseTheMediaAddress`: with a media address announced, the upload session
  is the only connection to it

## why

`uploadFile` parts went over a second session on the regular address of the home dc. file
queries, `upload.saveFilePart` included, belong on the media dc when one is announced, and
parallel sessions on the regular address of the home dc are limited

## based on

- https://core.telegram.org/api/files (general considerations: large queries such as
  `upload.saveFilePart` go to the media dc with the required id when one is available)
- https://core.telegram.org/api/datacenter#parallel-sessions (only file transfer sessions on
  media dcs may always be opened in parallel)

## verification

- before the fix, `./gradlew :ktproto-client:test --tests '*UploadTest'`: 5 tests, 1 failed,
  `uploadsUseTheMediaAddress`: `expected: <1> but was: <0>` media connections
- after: `./gradlew :ktproto-client:test`: 67 tests, 0 failures
- `./gradlew :ktproto-client:test --tests '*UploadTest' --rerun` three times: 5 tests,
  0 failures each time (2.6 s, 2.5 s, 2.7 s)

## left

- a dc without a `media_only` address still gets file sessions on its regular address
