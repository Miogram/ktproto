# 0135. end-to-end encryption, diffie-hellman and file keys of secret chats

## what

`ktproto-crypto` gets the pure crypto of secret chats, used by the client and by the fake server
(`@InternalKtprotoApi`):

- `SecretChatCrypto.encrypt(key, message, fromCreator, random)`: mtproto 2.0 end-to-end, the 8 byte
  key fingerprint, `msg_key` and aes-256-ige of `length + message + padding`, the padding 12 to
  1024 random bytes to whole blocks (12 to 27 plus 0 to 15 random extra blocks). the key
  derivation is that of cloud messages with the chat key in place of the auth key
  (`MtProtoKdf.messageKey` and `aesKeyIv`), x = 0 for messages from the chat's creator and 8 the
  other way
- `decrypt(key, data, fromCreator)` returns null for a wrong fingerprint, a `msg_key` that does
  not match (compared in constant time, over the padding too), a length that is negative or not a
  multiple of 4 and padding outside 12..1024; intermediate plaintexts and aes keys are zeroed
- `keyFingerprint(key)`: the last 64 bits of sha1(key) as a little-endian long (the auth key id
  formula); `keyVisualization(original, layer46)`: 16 bytes of sha1 of the original key and 20 of
  sha256 of the key at layer 46, 36 bytes
- `SecretChatDh`: `checkParams(g, p)` with the auth key exchange's `DhChecks` (safe 2048-bit prime,
  `g` generating the subgroup of order `(p-1)/2`, checked primes cached), `newExponent(g, p,
  serverRandom)` with 256 own random bytes xor the server's (the docs say the server random must not
  be used alone) and `g_a` drawn again in the 2^-64 case it falls outside `[2^1984, p - 2^1984]`,
  `sharedKey(gB, a, p)` after `checkPublicValue`, padded to 256 bytes
- `SecretFileCrypto`: `fingerprint(key, iv)` (md5 of key and iv, the two halves of its first 8
  bytes xored, as a tl int), `paddedSize`, `nextIv(ciphertext, plaintext)` to continue aes-ige part
  by part (the last cipher and plain blocks are the next iv), so files are encrypted and decrypted
  in upload and download parts

## why

secret chats, step 2: the client and the fake server must encrypt the same way, and the crypto is
checked on its own before the state machine uses it

## based on

- https://core.telegram.org/api/end-to-end#serialization-and-encryption-of-outgoing-messages
- https://core.telegram.org/api/end-to-end#key-generation
- https://core.telegram.org/api/end-to-end#sending-encrypted-files
- https://core.telegram.org/api/end-to-end/pfs#key-visualization
- https://core.telegram.org/mtproto/security_guidelines

## verification

```
./gradlew :ktproto-crypto:test
BUILD SUCCESSFUL in 1m 29s (together with the schema tests of journal 0134)
ktproto-crypto tests 39 failed 0, SecretChatCryptoTest 12/0
```

telegram publishes no vectors for end-to-end messages, so `SecretChatCryptoTest` writes the spec
out a second time (sha256 over the key slices, aes-ige block by block over `AES/ECB`) and compares
bytes for messages of 0 to 1000 bytes in both directions with the same random padding; it also
checks the padding range for sizes 0 to 200, round trips, that the other direction and another key
fail, that changing any single byte of a message or its length fails, that padding of 4 or 1036
bytes and an odd length fail even with a valid `msg_key`, the fingerprint against a little-endian
read of sha1, the visualization, both sides of a dh exchange reaching the same 256 byte key,
the server random mixed into the exponent, rejected public values (1, 2, p-1, just outside the
2^1984 margins) and prime, the file fingerprint against an md5 fold and part-wise aes-ige equal to
the whole

## left

- the state machine that uses it (next step)
