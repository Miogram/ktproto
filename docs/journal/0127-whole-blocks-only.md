# 0127. encrypted data in whole blocks, transport padding only where the transport adds it

## what

- `EncryptedMessages.decrypt(..., paddedTransport = false)`: the encrypted data after `auth_key_id`
  and `msg_key` must be a multiple of 16 bytes, else `InvalidMessageException` (the message is
  discarded and the connection closed, like every failed check). with `paddedTransport = true` the
  0 to 15 bytes after the last block are dropped first, as before
- `MtProtoSession` hands the flag of the connection a payload came from to the actor
  (`Event.Incoming.paddedTransport`, true for `TransportProtocol.PaddedIntermediate`); the fake
  server's `ServerConnection` passes it for its accepted transport

## why

security audit of 5 november 2026 (Miogram `docs/SECURITY.md`, low, library): `decrypt` truncated any
ciphertext to whole blocks on every transport. `msg_key` covers the truncated plaintext, so nothing
was decrypted that should not be, but bytes added to an abridged or intermediate frame were silently
ignored where the security guidelines ask for the length to be checked. only the padded
intermediate transport appends 0 to 15 random bytes
(https://core.telegram.org/mtproto/mtproto-transports#padded-intermediate)

## based on

- https://core.telegram.org/mtproto/security_guidelines#mtproto-encrypted-messages
- https://core.telegram.org/mtproto/mtproto-transports#padded-intermediate

## verification

```
./gradlew :ktproto-session:test :ktproto-testing:test
BUILD SUCCESSFUL in 43s
ktproto-session tests 68 skipped 0 failed 0, ktproto-testing tests 12 skipped 0 failed 0
```

`EncryptedMessagesTest.onlyThePaddedTransportMayAddBytesAfterTheLastBlock`: a message with 1 to 15
bytes appended decrypts with `paddedTransport` and is refused without it; the message cut by 1 to
15 bytes is refused. `FakeServerSessionTest` (every transport, the padded one obfuscated) answers
calls over the padded intermediate transport in both directions

## left

- nothing
