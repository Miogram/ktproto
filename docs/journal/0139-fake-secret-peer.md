# 0139. a simulated secret chat peer on the fake server

## what

- `FakeSecretChats.peer(userId)` returns a `FakeSecretPeer`: user `userId` as a secret chat client
  without a connection, for tests of an app that runs one client. updates for that user go to the
  peer instead of a connection; it speaks the end-to-end protocol on its own, a second
  implementation next to `SecretChats` that the tests run against:
  - `requestChat(toUserId)`, `awaitRequest()`, `accept(chatId)`, `decline(chatId)`,
    `discard(chatId, deleteHistory)`, `autoAccept`, `awaitReady(chatId)`, `isReady`,
    `isDiscarded`, `keyFingerprint`, `peerLayer`
  - `sendText(chatId, text, entities, ttlSeconds, replyToRandomId)`, `sendMessage(chatId,
    decryptedMessage, file)`, `sendFile(chatId, bytes, media = { key, iv, size -> ... }, text)`
    (encrypted with a new key and stored on the server as `messages.sendEncryptedFile` would),
    `sendAction(chatId, action)` for service actions, `setTyping`, `readHistory`
  - `received` and `next(filter)`: what the client sent, decrypted (`Received` with `text`,
    `action`, `file`), `downloadFile(file, key, iv, size)` reads a file the client sent, `updates`
    lists typing and read updates
  - it announces layer 144, holds messages after a gap and asks for them, answers resend requests,
    answers the client's re-keying and starts its own (`rekey(chatId)`) with the concurrent rule
- `FakeSecretChats` runs request, accept, discard, send, typing and read history for a user
  (`requestAs`, `acceptAs`, ...) shared by the rpc handlers and the peers; `FakeCluster.close()`
  stops the peers; `ktproto-testing` depends on `ktproto-secret`

## why

secret chats, step 6 of the contract: Miogram's tests run one client and need the other side

## based on

- https://core.telegram.org/api/end-to-end
- https://core.telegram.org/api/end-to-end/seq_no
- https://core.telegram.org/api/end-to-end/pfs

## verification

```
./gradlew :ktproto-client:test --tests 'cn.ellerotta.ktproto.client.secret.*' :ktproto-testing:test
BUILD SUCCESSFUL in 21s
FakeSecretPeerTest tests 4 failed 0, SecretChatsTest 10/0, SecretFilesTest 4/0, SecretRekeyTest 3/0,
SecretChatStorageTest 5/0, ktproto-testing 12/0
```

`FakeSecretPeerTest` runs one client against a peer: the peer asks and the client accepts (same
fingerprint, layer 144 both ways, text with entities and a reply both ways); the client asks and the
peer accepts, then declines a second request; files both ways (the client downloads the peer's,
the peer decrypts the client's), ttl, typing and read history from the peer, read messages and
typing from the client; the peer re-keys, then follows the client's re-keying, messages go on

## left

- nothing for the library; the app part (repository, database, ui) builds on the public api
