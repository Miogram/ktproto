# 0138. re-keying of secret chats

## what

- `SecretChats` re-keys a chat once its key encrypted or decrypted more than 100 messages, or is a
  week old and was used (checked after every send and every received batch), and on
  `rekey(chatId)`:
  - the initiator sends `decryptedMessageActionRequestKey(exchange_id, g_a)` with a fresh exponent
    under the chat's p and g; the other side checks `g_a`, computes the key and answers
    `decryptedMessageActionAcceptKey(exchange_id, g_b, fingerprint)`; the initiator checks `g_b`
    and the fingerprint, sends `decryptedMessageActionCommitKey` as the last message under the old
    key and switches; the other side switches on the commit, or on the first message under the new
    key if the commit is still on the way, and answers `decryptedMessageActionNoop` so the
    initiator hears something under the new key
  - concurrent requests: the request with the smaller exchange_id gives way without an
    `abortKey`, equal ones both end; a request while this side has accepted another is aborted; a
    bad `g_a`, `g_b` or fingerprint aborts the exchange with `decryptedMessageActionAbortKey`, a
    commit naming another key aborts the chat; an `abortKey` ends the exchange
  - the old key stays until no message can need it: it is zeroed once a message arrives under the
    new key with no gap open (on the commit for the accepting side); the visualization stays the
    one of the original key
  - the exchange (stage, exponent, new key) is part of the stored chat, so a restart continues it

## why

secret chats, step 5 of the contract: official clients require pfs ("your client must support
forward secrecy in secret chats to be compatible")

## based on

- https://core.telegram.org/api/end-to-end/pfs
- https://core.telegram.org/api/end-to-end#perfect-forward-secrecy

## verification

```
./gradlew :ktproto-client:test --tests 'cn.ellerotta.ktproto.client.secret.*'
BUILD SUCCESSFUL in 16s
SecretRekeyTest tests 3 failed 0, SecretChatsTest 10/0, SecretFilesTest 4/0, SecretChatStorageTest 5/0
```

`SecretRekeyTest`: one side's `rekey` moves both to the same new fingerprint with the original
visualization and messages still go both ways; both sides request at once while the server holds
both requests back, the gaps bring them through `decryptedMessageActionResend` and both end on one
key; 110 messages in a row (more than 100 uses) re-key by themselves, every message arrives in order

## left

- the simulated peer of the fake server
