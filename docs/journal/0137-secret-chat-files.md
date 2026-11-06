# 0137. files in secret chats

## what

- `SecretFileKey(key, iv, size)`: the one-time 32 byte aes key and iv of a file and its size before
  padding, `fingerprint` (md5 of key and iv folded to 32 bits), `SecretFileKey.random(size)`;
  `TypeDecryptedMessageMedia.secretFileKey()` reads it from a received photo, video, document or
  audio of any layer (null for media without a file or with a key of the wrong length)
- `TelegramClient.uploadSecretFile(source, key, parallel, retries)`: the file padded with random
  bytes to whole blocks and encrypted with aes-256-ige through `uploadFile` (parallel parts,
  retries, big parts above 10 mb); the encryption runs part by part (`EncryptingSource`): ige chains
  every block to the one before, so the iv at the end of each part is remembered and a part read out
  of order is encrypted from the nearest earlier one. the last event, `SecretUpload.Done`, carries
  `inputEncryptedFileUploaded` (with the md5 of the encrypted bytes) or
  `inputEncryptedFileBigUploaded` with the fingerprint, and the key
- `SecretChats.sendFile(chatId, source, media = { key -> ... }, ...)`: upload, then the media the
  app builds from the key (`key.key`, `key.iv`, `key.size`) goes out with `messages.sendEncryptedFile`;
  `SentSecretMessage.file` is the stored `encryptedFile`, which `sendMedia(..., file =
  InputEncryptedFile(id, accessHash))` sends again without an upload (forwarding, and resends)
- `TelegramClient.downloadSecretFile(file, key, parallel, retries)`: `upload.getFile` of
  `inputEncryptedFileLocation` on the file's dc through `downloadFile`, decrypted part by part in
  file order and cut to the media's size; a fingerprint that does not match the key or a size that
  does not pad to the file's size throws `SecurityCheckException` before anything is fetched, a file
  that ends early throws after
- the fake server stores uploaded parts as an `encryptedFile` on `messages.sendEncryptedFile`
  (md5 checked for small files, whole blocks required), forwards stored ones, relays them in
  `encryptedMessage.file` and serves them to `upload.getFile`; `fileBytes(id)` shows what it holds,
  `storeFile` puts one there directly

## why

secret chats, step 4 of the contract: media with files

## based on

- https://core.telegram.org/api/end-to-end#sending-encrypted-files
- https://core.telegram.org/api/files
- https://core.telegram.org/method/messages.sendEncryptedFile

## verification

```
./gradlew :ktproto-client:test --tests 'cn.ellerotta.ktproto.client.secret.*' :ktproto-testing:test
BUILD SUCCESSFUL in 39s
SecretFilesTest tests 4 failed 0, SecretChatsTest 10/0, SecretChatStorageTest 5/0
```

`SecretFilesTest`: a 1 300 001 byte document goes out in 3 parts (progress up to the padded
1 300 016 bytes), the server holds it encrypted, the receiver reads the key from the media and
downloads the same bytes; a file of 10 mb + 4 kb takes `inputEncryptedFileBigUploaded` and the
stored file is sent again by id; a random key and a wrong size are refused; parts read out of order
encrypt like the whole file

## left

- re-keying, the simulated peer
