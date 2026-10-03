# 0031. file uploads

## what

- `uploadFile(name, source, parallel = 4, retries = 3): Flow<Upload>` in `ktproto-client`
  - `UploadSource` gives the size and random-access reads; `UploadSource.of(bytes)` and
    `UploadSource.of(file)` cover the common cases, apps can wrap content uris themselves
  - a random `file_id`, 512 kb parts (`UPLOAD_PART_SIZE`), at most 4000 parts
    (`MAX_UPLOAD_PARTS`, 2 gb); up to `BIG_FILE_SIZE` (10 mb) `upload.saveFilePart` and an
    `inputFile` with the md5 of the content, above that `upload.saveBigFilePart` with
    `file_total_parts` and an `inputFileBig`
  - workers take the next part number from a counter, so up to `parallel` parts are in flight;
    they go over a new `Upload` session kind on the home dc, so chat calls do not wait behind
    512 kb parts
  - a failed part is retried with a growing pause for 5xx, transport errors and flood waits
    under the threshold; other rpc errors fail the upload
  - events: `Upload.Progress(uploaded, total)` per part, then `Upload.Done(file, total)`
- `FakeCluster` accepts `upload.saveFilePart` and `upload.saveBigFilePart` with the server's
  checks (authorization, part number, at most 512 kb, not empty, a stable total for big files),
  can fail chosen parts once (`failUploadPartsOnce`) and reassembles a file (`uploadedFile`),
  rejecting part sizes that break the rules

## why

agents guide, p0 item 2: the library could download but not upload, so the app cannot send
photos or files

## based on

- https://core.telegram.org/api/files#uploading-files
- https://core.telegram.org/method/upload.saveFilePart
- https://core.telegram.org/method/upload.saveBigFilePart

## verification

- `./gradlew :ktproto-client:test`: 29 tests, 4 new in `UploadTest`
- r8 probe: 76 top-level api classes kept, release dex 286,148 bytes

## left

- `FILE_PART_X_MISSING` from the method that uses the file means the server dropped the parts;
  the caller uploads again
- uploads of encrypted files for secret chats are not covered
