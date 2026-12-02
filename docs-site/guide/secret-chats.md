# secret chats

secret chats are telegram's [end-to-end encrypted](https://core.telegram.org/api/end-to-end) one-to-one chats: the two devices agree on a key with diffie-hellman, and the server only relays bytes it cannot read. `SecretChats` runs the whole protocol for one account: requesting and accepting chats, encrypting every message, keeping the sequence in order, answering resend requests and renewing the key. your app stores what it shows and sends text and files.

## how it fits in

a secret chat lives on one device. its key never leaves the device and the server keeps no history, so the state of every chat (keys, sequence numbers, messages not yet confirmed by the other side) is written to a `SecretChatStorage` before anything is acknowledged. pick the storage like the session's:

| storage | where |
|---|---|
| `InMemorySecretChatStorage` | nowhere; chats are gone after a restart, for tests |
| `FileSecretChatStorage(directory)` | one plaintext file per chat |
| `EncryptedSecretChatStorage(directory) { key }` | one aes-256-gcm file per chat |
| `androidSecretChatStorage(context)` | the encrypted one, under an android keystore key, never backed up ([android](/guide/android)) |

encrypted messages arrive as updates, so `SecretChats` hangs off the same [`UpdatesManager`](/guide/getting-started#receive-updates) as the rest of the app.

## events

everything that happens in the chats reaches one handler, in order:

<<< @/../docs-samples/src/main/kotlin/cn/ellerotta/ktproto/samples/SecretChats.kt#secret-events{kotlin}

| event | meaning |
|---|---|
| `ChatChanged` | a chat appeared or changed: requested, accepted, ready, a new layer or ttl, discarded. `chat.state` is `Waiting`, `Requested`, `Ready` or `Discarded` |
| `NewMessage` | a message of the other side as a `DecryptedMessage`; a file comes in `file` |
| `MessagesDeleted`, `HistoryCleared` | the other side deleted messages or the whole history |
| `MessagesRead`, `HistoryRead` | the other side read messages |
| `TtlChanged` | the self-destruct time of new messages changed |
| `Typing`, `ScreenshotTaken` | the other side is typing, took a screenshot |
| `ChatDiscarded` | the chat was closed |

two rules come with the handler:

- **store before returning.** a message counts as delivered once the handler returns. if the process dies first, or the handler throws, the message comes again with the next one of its chat or the next start; a `randomId` you already have is such a repeat.
- **do not wait for `SecretChats` inside it.** the handler runs while its chat is locked, so a call on the same chat would wait forever. launch such calls, as the sample does with `accept`.

## start

`start(updates)` loads the stored chats, delivers what the handler did not take before and sends what failed to go out. call it before the update manager starts, so no encrypted message arrives before the chats are loaded:

<<< @/../docs-samples/src/main/kotlin/cn/ellerotta/ktproto/samples/SecretChats.kt#secret-start{kotlin}

if `start` throws (a storage that cannot be read now), nothing has started; start the manager only after it returned. a log out clears the chats: their keys died with the authorization.

## open a chat

`request(user)` sends `messages.requestEncryption` and returns the chat in `Waiting`. it becomes `Ready` once the other side accepts, which can take a while, since the other user's device has to be online. `chats` is a `StateFlow` of every chat, handy to wait on or to show:

<<< @/../docs-samples/src/main/kotlin/cn/ellerotta/ktproto/samples/SecretChats.kt#secret-request{kotlin}

a request from someone else appears as `ChatChanged` with state `Requested`; `accept(chatId)` finishes the key exchange and `decline(chatId)` refuses it.

before the chat is used, both users can compare `keyVisualization`, 36 bytes that telegram apps draw as an image and emoji, to make sure nobody sits between them (see [key visualization](https://core.telegram.org/api/end-to-end/pfs#key-visualization)). it stays the same when the key is renewed.

## send

<<< @/../docs-samples/src/main/kotlin/cn/ellerotta/ktproto/samples/SecretChats.kt#secret-send{kotlin}

`sendText` also takes entities, a reply, a self-destruct time and `silent`. a message takes its place in the chat's sequence before it is sent: if sending fails it throws, but the message still goes out with the next send or `flush()`. pass your own `randomId` to recognize it either way.

## files

files are encrypted on the device with a one-time key before they are uploaded. `sendFile` uploads and builds the media from that key, whose key, iv and size go into the message:

<<< @/../docs-samples/src/main/kotlin/cn/ellerotta/ktproto/samples/SecretChats.kt#secret-send-file{kotlin}

an incoming file comes with its `NewMessage`; `secretFileKey()` reads the key from the media and `downloadSecretFile` decrypts while it downloads:

<<< @/../docs-samples/src/main/kotlin/cn/ellerotta/ktproto/samples/SecretChats.kt#secret-receive-file{kotlin}

before anything is fetched the key is checked against the file's fingerprint, and at the end the length against the size the message names; either mismatch throws `SecurityCheckException`.

## other actions

| call | what it does |
|---|---|
| `setTtl(chatId, seconds)` | self-destruct time of new messages, for both sides |
| `markRead(chatId, randomIds)`, `readHistory(chatId, maxDate)` | read receipts |
| `deleteMessages(chatId, randomIds)`, `clearHistory(chatId)` | delete on both sides |
| `setTyping(chatId, typing)`, `screenshot(chatId, randomIds)` | typing and screenshot notices |
| `rekey(chatId)` | renew the key now; it happens on its own after 100 messages or a week ([perfect forward secrecy](https://core.telegram.org/api/end-to-end/pfs)) |

## close a chat

`discard` closes the chat for both sides, optionally deleting the history on the other device too. the keys and messages are wiped here first, so nothing stays behind even without a network; the chat stays in `chats` as `Discarded` until `delete`:

<<< @/../docs-samples/src/main/kotlin/cn/ellerotta/ktproto/samples/SecretChats.kt#secret-close{kotlin}

`close()` on `SecretChats` only stops following updates; the state is already stored.

## limits

ktproto speaks mtproto 2.0 only, so it cannot chat with clients older than layer 73 (from before 2017). what the other side sends cannot grow without bound: a gap of more than 1000 messages, or more than 32 messages held back after a gap, aborts the chat, as telegram's own apps do, and resend requests are answered only up to a few a minute.
