# 0136. secret chats: SecretChats, storage, updates and the fake server

## what

- `SecretChats(client, storage)` in `cn.ellerotta.ktproto.client.secret`, one per account:
  - `request(user)`: `messages.getDhConfig` (p and g checked, cached by version, the server random
    mixed into the exponent), `messages.requestEncryption`; the chat waits as `Waiting` until the
    other side accepts, then the `encryptedChat` of `updateEncryption` gives `g_b`: the key is
    computed and its fingerprint compared with the server's, a mismatch or a bad `g_b` discards
    the chat ("messages.discardEncryption must be executed")
  - an `encryptedChatRequested` becomes a `Requested` chat; `accept(chatId)` checks `g_a`,
    answers `messages.acceptEncryption` with `g_b` and the fingerprint and checks the fingerprint
    the server echoes; `decline` and `discard(chatId, deleteHistory)` use
    `messages.discardEncryption`; `ENCRYPTION_ALREADY_ACCEPTED`, `ENCRYPTION_ALREADY_DECLINED`,
    `ENCRYPTION_DECLINED` and `CHAT_ID_INVALID` discard the chat locally; `delete` forgets it
  - a ready chat announces layer 144 with `decryptedMessageActionNotifyLayer`; messages go out
    with the lower of both layers (at least 73, like tdlib) and in constructors that layer knows
    (`decryptedMessageMediaDocument45` before 143, no underline, strike and blockquote before 101,
    no spoiler and custom emoji before 144)
  - sending: `sendText` (entities, reply, silent, no webpage, ttl), `sendMedia` (media without a
    file or with an `InputEncryptedFile`), `setTtl`, `markRead`, `deleteMessages` (own messages the
    other side may not have yet become deletions of themselves, as the seq_no page asks),
    `clearHistory`, `screenshot` as service messages; `setTyping` (`messages.setEncryptedTyping`)
    and `readHistory` (`messages.readEncryptedHistory`). every message gets its in_seq_no and
    out_seq_no (`2 * raw + x`) when it is created and is stored before it is sent; one whose send
    fails keeps its place and goes out first with the next send, `flush()` or `start()`. sends are
    serialised under one lock, so the server queues them in order
  - receiving: the key is chosen by the fingerprint the message starts with (the current one or the
    one before a re-keying), `msg_key`, padding and length are checked, a `decryptedMessageLayer`
    must carry at least 15 random bytes; sequence numbers of the wrong parity or an `in_seq_no`
    that goes back or past what was sent abort the chat; a repeated `out_seq_no` is dropped; one
    ahead of the next is held (stored decrypted) and the missing range is asked for once with
    `decryptedMessageActionResend`; a resend request is answered at once from the kept messages,
    encrypted again with the key in use (a range that is not kept aborts the chat); messages the
    other side confirmed with its `in_seq_no` are forgotten. layer 8 `decryptedMessageService`
    without sequence numbers is read for its `notifyLayer` only. a re-keying request is aborted
    with `decryptedMessageActionAbortKey` for now (re-keying is the next step)
  - events (`events`, a flow of `SecretChatEvent`): `ChatChanged` (requested, ready, layer, ttl,
    discarded), `NewMessage` (older constructors turned into `decryptedMessage`, with the
    `EncryptedFile`), `MessagesDeleted`, `HistoryCleared`, `TtlChanged`, `MessagesRead`,
    `HistoryRead` (`updateEncryptedMessagesRead`), `Typing` (`updateEncryptedChatTyping` and
    `decryptedMessageActionTyping`), `ScreenshotTaken`, `ChatDiscarded`; `chats` is a `StateFlow`
    of every `SecretChat` (state, creator, peer, layers, ttl, fingerprint, 36 byte visualization)
  - updates: `start(updatesManager)` follows the manager's batches, so pushed updates and those of
    `updates.getDifference` (its `new_encrypted_messages` come as `updateNewEncryptedMessage` with
    qts 0, its `other_updates` carry `updateEncryption`) reach the chats; `handle(update)` for
    apps without the manager. pushed encrypted messages are acknowledged with
    `messages.receivedQueue(max_qts)` after they are handled and stored; the difference's ones by
    the qts the next difference passes. a log out clears the chats
- `SecretChatStorage` (opaque bytes per chat, they hold keys): `InMemorySecretChatStorage`,
  `FileSecretChatStorage(directory)` (one `<chat id>.chat` per chat, plaintext) and
  `EncryptedSecretChatStorage(directory, key)` (the `KTPE` format of the session file, the file
  name authenticated so a chat's file does not open as another's); `androidSecretChatStorage(context,
  name)` in `ktproto-android` keeps `ktproto/<name>.secret/` in the no-backup directory under the
  keystore key `ktproto-secret-<name>`. a chat's state is version 1 of `SecretChatRecord`
- `ktproto-testing`: `FakeSecretChats` (`FakeCluster.secretChats`) is the server side: dh config
  (the published prime, g = 3, version 1, `dhConfigNotModified`), request, accept, discard,
  `messages.sendEncrypted` and `sendEncryptedService` relayed as `updateNewEncryptedMessage`
  with the next qts of the other account, typing, read history, `messages.receivedQueue`, errors as
  telegram gives them. it never sees a key. updates go to the connections of the other account's
  keys (`FakeTelegramServer.pushTo`); encrypted messages wait in the account's qts box until
  `messages.receivedQueue` or a difference acknowledges them, `updateEncryption` and what no
  connection took wait for the next difference. `FakeUpdates` reads each key's qts from it for
  `updates.getState` and `updates.getDifference` (`new_encrypted_messages`). `relayed` lists what
  was relayed, `dropRelay` loses messages, `relayAgain` repeats one

## why

secret chats for Miogram, step 3 of the contract: everything an app needs except files (next
step) and re-keying (the step after)

## based on

- https://core.telegram.org/api/end-to-end
- https://core.telegram.org/api/end-to-end/seq_no
- https://core.telegram.org/api/end-to-end#working-with-an-update-box
- https://core.telegram.org/api/end-to-end#updating-to-new-layers
- https://core.telegram.org/constructor/decryptedMessageLayer (at least 15 random bytes)
- tdlib `SecretChatActor.cpp` (current layer as the lower of both and at least 73, 31 random
  bytes, resend answered at once and only once)

## verification

```
./gradlew :ktproto-client:test --tests 'cn.ellerotta.ktproto.client.secret.*' :ktproto-android:compileDebugKotlin
BUILD SUCCESSFUL in 34s
SecretChatsTest tests 10 failed 0 (6.1 s), SecretChatStorageTest 5/0

./gradlew :ktproto-testing:test :ktproto-client:test
BUILD SUCCESSFUL in 2m 2s
ktproto-testing tests 12 failed 0, ktproto-client 164/0
```

`SecretChatsTest` runs two logged in clients on one `FakeCluster`, each with an `UpdatesManager`:
request and accept agree on the fingerprint and the visualization, both reach layer 144; messages
with entities, silent and a reply go both ways in order and are acknowledged; a declined request
and a discarded chat close both sides and the server answers `ENCRYPTION_DECLINED`; a message the
server loses is asked for again and the three arrive in order; a repeated and a tampered message
are dropped while the chat stays ready; ttl, read, screenshot, delete, clear history, typing and
read history reach the other side; a restart over `FileSecretChatStorage` continues the sequence
both ways; messages and a chat request sent while the other client is offline come with
`updates.getDifference`. `SecretChatStorageTest`: the state round trips, wiping zeroes the key,
one file per chat, the encrypted files hold no key in the clear and a tampered, renamed or foreign
file is skipped

## left

- encrypted files and re-keying (next steps), the simulated peer of the fake server
- only mtproto 2.0: messages of clients older than layer 73 are dropped (NOTES)
