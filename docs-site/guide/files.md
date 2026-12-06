# file uploads and downloads

photos, videos, voice messages and documents move through telegram's [file api](https://core.telegram.org/api/files) in parts. ktproto does the part handling for you: `uploadFile` and `downloadFile` are flows that report progress, spread the parts over several connections, retry what fails and can go on where an earlier transfer stopped. this page shows both directions and the profile photo calls that build on them.

## uploads

`uploadFile(name, source)` uploads to the account's home dc and emits `Upload.Progress` while parts arrive, then one `Upload.Done` with the `InputFile` to pass to `messages.sendMedia`, `photos.uploadProfilePhoto` and the like:

<<< @/../docs-samples/src/main/kotlin/cn/ellerotta/ktproto/samples/Files.kt#upload{kotlin}

an `UploadSource` gives random access to the bytes: `UploadSource.of(file)` and `UploadSource.of(bytes)` are built in, and any other source (an android content uri, a cache) implements `size` and `read(offset, length)`. parts are read from several coroutines at once, so `read` must be safe to call concurrently.

what happens on the way:

- parts are 128 kb (32 kb on an uplink slower than 32 kb/s), larger only when a file would need more than 4000 parts
- files up to 10 mb go with `upload.saveFilePart` and an md5 of the whole file, larger ones with `upload.saveBigFilePart`
- several parts are in flight over four upload connections of the dc, as many as the uplink carries in about two seconds, so a slow network is not flooded and a fast one is used
- a part that fails with a network or server error is sent again, up to `retries` times; premium flood waits are waited out

the upload connections are separate from the one your other calls use, so a big upload does not hold up sending messages.

### resuming an upload

telegram keeps uploaded parts for a while. every `Upload.Progress` names its `fileId`, `partSize` and the `part` that just arrived; keep them, and after a failure pass an `UploadResume` with the parts already saved, so only the missing ones go again:

<<< @/../docs-samples/src/main/kotlin/cn/ellerotta/ktproto/samples/Files.kt#upload-resume{kotlin}

a resume that does not fit the file is ignored and the upload starts from the first part. an upload that turns out to run over a very slow uplink may start over once in smaller parts under a new file id; the sample notices the new id and forgets the old parts. if using the file later fails with `FILE_PART_X_MISSING`, telegram has dropped the parts in the meantime: upload it again without a resume.

## downloads

`downloadFile(location, dcId, size, offset)` emits `FilePart`s in file order. each part has its `offset`, the `bytes` and `downloaded`, the bytes up to its end, which is all a progress bar needs. a document from a message has everything for the location:

<<< @/../docs-samples/src/main/kotlin/cn/ellerotta/ktproto/samples/Files.kt#download{kotlin}

the `offset` starts the download anywhere: here at the end of what an earlier run wrote, so a download that was cancelled or failed goes on instead of starting over. it also serves seeking in a video.

pass the `size` when you know it (documents have it). with a size up to eight parts are in flight over four download connections and the part size grows from 128 kb to 512 kb and 1 mb on a fast link; without one parts come one by one until a short part ends the file. `dcId` is the dc that stores the file; a wrong one costs one `FILE_MIGRATE_X` round trip, which the client follows.

### file references

the location of a photo or document carries a `file_reference` that expires after a while (see [file references](https://core.telegram.org/api/file-references)). give `downloadFile` a `refresh` function that fetches the message or document again and returns the location with a fresh reference; the download then goes on from the part where it got `FILE_REFERENCE_EXPIRED`:

```kotlin
client.downloadFile(location, dcId, size, refresh = { reloadDocumentLocation(messageId) })
```

without `refresh` the error ends the download.

### more options

| parameter or call | what it does |
|---|---|
| `retries` | failed parts are asked for again as long as the flow is collected; a number limits the failures in a row |
| `cdn` | popular files may come from a [cdn dc](https://core.telegram.org/cdn); every part is checked against the hashes of the main dc, and a failing cdn moves the rest back to it. on by default |
| `priority` | `DownloadPriority.High` takes a free slot before normal downloads, for the file on screen; `DownloadPriority.Low` goes after them, for files fetched ahead of a tap, and keeps little of the link |
| `client.setDownloadQueueLimits(small, large)` | how many files download at once per dc (5 small and 2 above 20 mb by default); the rest wait while their flows are collected |
| `client.setTransferOptions(TransferOptions(unthrottled = true))` | 1 mb parts from the start and more connections, for accounts telegram does not slow down |

cancel the collecting coroutine to stop a download or an upload; nothing stays running behind it.

## profile photos

a profile photo is an upload followed by `photos.uploadProfilePhoto`:

<<< @/../docs-samples/src/main/kotlin/cn/ellerotta/ktproto/samples/Files.kt#profile-photo{kotlin}

to show someone's photo, `downloadProfilePhoto` takes the peer, and the photo id and dc from the user's or chat's `photo`. `big = false` gets the 160x160 version:

<<< @/../docs-samples/src/main/kotlin/cn/ellerotta/ktproto/samples/Files.kt#download-profile-photo{kotlin}

for the peer use `PeerCache.photoPeer(peer)`: it also returns the peer of a [min](https://core.telegram.org/api/min) user, whose photo telegram allows with the hash it came with. a user object also carries a tiny `stripped_thumb`; `expandStrippedThumbnail` turns it into a jpeg to show while the real photo loads.

## secret chat files

files in [secret chats](/guide/secret-chats) are encrypted on the device before they are uploaded; use `SecretChats.sendFile` and `downloadSecretFile` there instead of the calls on this page.
