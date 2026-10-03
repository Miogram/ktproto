# 0045. cdn downloads

## what

- `downloadFile(..., cdn = true)`: `upload.getFile` goes out with `cdn_supported`; an
  `upload.fileCdnRedirect` sends the parts to the cdn dc (`CdnDownload` in `Cdn.kt`)
  - the cdn address comes from the options of `help.getConfig` with the `cdn` flag, the rsa key
    from `help.getCdnConfig` for that dc only, so the handshake fails unless the cdn proves it
    holds one of those keys; the key and the session stay in memory (a cdn may forget keys at any
    time, -404 makes a new one once)
  - the first call is `invokeWithLayer(initConnection(...))` with the api id and app version and
    `unknown` as device model and system version: no private data goes to the cdn, no
    authorization is imported, pushed updates are ignored
  - parts are `upload.getCdnFile` with the same 512 kb offsets and limits, decrypted with
    aes-256-ctr where the last 4 bytes of `encryption_iv` are `offset / 16` big-endian
  - every byte is checked against a sha-256 hash range from the master dc (the redirect's
    `file_hashes`, then `upload.getCdnFileHashes` for missing ones) with `constantTimeEquals`
    before the part is emitted; a part longer than the limit is refused, and a short part must be
    the end of the file (equal to `size`, or no hash beyond it when the size is unknown)
  - `upload.cdnFileReuploadNeeded` -> `upload.reuploadCdnFile` on the master dc (its hashes are
    added), then the part is asked again, at most 3 times
  - any cdn failure (connect, handshake, `FILE_TOKEN_INVALID`, `REQUEST_TOKEN_INVALID`, a failed
    check) discards the part and moves the rest of the download to the master dc without
    `cdn_supported`, as the spec asks for token errors
- the cdn connections are an extension of the client (`TelegramClient.extensions`, a map of
  `AutoCloseable` closed by `close()`), so `TelegramClient` itself does not reference the cdn code
- `FakeCdn` in `ktproto-testing` (`FakeCluster.enableCdn()`): a cdn dc with its own rsa key,
  announced with the `cdn` flag, serving the file encrypted like the real cdn; the master dcs
  answer `upload.getFile` with `cdn_supported` by a redirect with the first 1 mb of hashes, and
  implement `help.getCdnConfig` (pkcs#1 pem), `upload.getCdnFileHashes` and
  `upload.reuploadCdnFile`. switches: `missingRanges` (reupload needed), `tamperedOffsets` (one
  flipped byte), `expireFileToken()`

## why

agents guide p1 item 5: popular files of big channels are only served fast through cdn dcs,
and without `cdn_supported` the client could not use them

## based on

- https://core.telegram.org/cdn
- https://core.telegram.org/api/files#downloading-files
- https://core.telegram.org/constructor/upload.fileCdnRedirect
- https://core.telegram.org/method/upload.getCdnFile
- https://core.telegram.org/method/upload.reuploadCdnFile
- https://core.telegram.org/method/upload.getCdnFileHashes
- https://core.telegram.org/method/help.getCdnConfig

## verification

- `./gradlew :ktproto-client:test --tests '*DownloadTest*'`: 14 tests, 0 failed
  - a redirected 8 part download: equal content, every part served by the cdn, none by the
    master dc, `upload.getCdnFileHashes` called for the hashes beyond the first 1 mb, no
    `auth.importAuthorization` on the cdn; the same without a size; `cdn = false` gets no
    redirect
  - a missing range: one `upload.reuploadCdnFile`, equal content, nothing from the master dc
  - a part with one flipped byte: served by the cdn, rejected, fetched from the master dc,
    equal content
  - the file token expiring after the first part: the rest from the master dc, equal content
- `scripts/check-all.sh --no-integration`: passes; 172 tests, 0 skipped, 0 failed
  (`ktproto-client` 50); coverage lines 91.3 %, branches 69.2 % (`ktproto-client` 89.2 % and
  64.5 %); `tree shaking: ok`
- `scripts/tree-shaking-report.py`: 2589 generated, 76 kept top-level api classes (128 with
  companions) as before; release dex 288,148 bytes (286,508 in journal 0032). of the new client
  classes only `Dialer` is kept (every session dials through it); `CdnDownload` and
  `CdnConnections` are not in the probe's mapping

## left

- the cdn path is tested against `FakeCluster` only; the test dcs redirect files of dc 2
  accounts (https://core.telegram.org/cdn#testing-cdn-redirects), which needs the real login
  test (agents guide p0 item 3)
- hashes of files from the master dc (`upload.getFileHashes`) are not checked; that connection
  is authenticated by mtproto
