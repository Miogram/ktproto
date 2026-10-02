# Protocol

How each MTProto piece is implemented, mapped to the official documentation on
core.telegram.org. Sections are added as the pieces are implemented.

## TL serialization

Source: https://core.telegram.org/mtproto/serialize

| Piece | Implementation |
|-------|----------------|
| `int`, `long`, `double` | little endian, `TlWriter.writeInt/Long/Double` |
| `int128`, `int256` | raw 16/32 bytes kept as `ByteArray` (never reordered) |
| `string`, `bytes` | length <= 253: 1 byte length; otherwise `0xFE` + 3 byte length; zero padding to 4 |
| `Bool` | boxed `boolTrue#997275b5` / `boolFalse#bc799737` |
| `Vector t` | `vector#1cb5c415`, count, elements; bare `vector t` omits the constructor number |
| `gzip_packed#3072cfa1` | `unwrapGzipPacked` replaces the packed object with its unpacked bytes |

All reads are bounds-checked (`TlDecodeException`), as required by the
[security guidelines](https://core.telegram.org/mtproto/security_guidelines) ("on no account
access data past the end of the buffer").

## TL schema to Kotlin

Sources: https://core.telegram.org/mtproto/TL, https://core.telegram.org/mtproto/TL-combinators

| TL | Kotlin |
|----|--------|
| `int`, `long`, `double` | `Int`, `Long`, `Double` |
| `string` | `String` (UTF-8) |
| `bytes`, `int128`, `int256` | `ByteArray` |
| `Bool` | `Boolean` (`boolTrue`/`boolFalse`) |
| `flags:#` | not a property; computed from the optional fields when serializing |
| `x:flags.N?true` | `Boolean`, sets bit N |
| `x:flags.N?T` | nullable property, sets bit N when not null |
| `Vector<T>` / `vector<T>` | `List<T>` (boxed / bare) |
| type with one constructor | the constructor class |
| type with several constructors | `sealed interface Type<Name>` |
| `{X:Type} query:!X = X` | `class F<X>(query: TlFunction<X>) : TlFunction<X>` |

## Cryptography

| Piece | Implementation | Source |
|-------|----------------|--------|
| AES-256-IGE | `AesIge`, block chaining over `AES/ECB/NoPadding`, iv = c0 (16) + p0 (16) | /mtproto/description |
| msg_key | `SHA256(substr(auth_key, 88+x, 32) + plaintext)[8..24]`, x = 0 client, 8 server | /mtproto/description |
| aes_key, aes_iv | `MtProtoKdf.aesKeyIv` (sha256_a / sha256_b slices) | /mtproto/description |
| auth_key_id | last 8 bytes of SHA1(auth_key), little endian | /mtproto/description |
| RSA_PAD | `rsaPad`: pad to 192, reverse, SHA256(temp_key + data), AES-IGE zero iv, xor key, RSA | /mtproto/auth_key 4.1 |
| tmp_aes_key/iv | `MtProtoKdf.handshakeKeyIv` | /mtproto/auth_key step 6 |
| new_nonce_hashN | last 16 bytes of SHA1(new_nonce + N + aux_hash) | /mtproto/auth_key step 9 |
| server salt | new_nonce[0..8] xor server_nonce[0..8] | /mtproto/auth_key step 9 |
| DH checks | `DhChecks.checkDhParams`, `checkPublicValue` | /mtproto/security_guidelines |
| pq | `PqFactorization` (Pollard rho, Brent) | /mtproto/auth_key step 3 |

## Transports

Source: https://core.telegram.org/mtproto/mtproto-transports

| Protocol | Header | Frame |
|----------|--------|-------|
| Abridged | `ef` | `len/4` (1 byte) or `7f` + 3 bytes LE; quick ack: top bit |
| Intermediate | `eeeeeeee` | 4 bytes LE length; quick ack: bit 31 |
| Padded intermediate | `dddddddd` | 4 bytes LE length of payload + 0..15 random bytes |

Incoming quick acks and transport errors (negative 32-bit codes) are returned as separate
`TransportPacket` variants. Obfuscation follows the pseudocode on the transports page (64-byte
init payload, AES-256-CTR both ways, protocol tag at offset 56).

## Auth key exchange

Source: https://core.telegram.org/mtproto/auth_key. Implementation: `AuthKeyExchange`.

| Step | Message | Checks |
|------|---------|--------|
| 1-2 | `req_pq_multi` -> `resPQ` | nonce equal, a known fingerprint offered |
| 3 | factorize `pq` | `p < q`, `p * q == pq` |
| 4-5 | `req_DH_params` with `RSA_PAD(p_q_inner_data_dc)` | data <= 144 bytes |
| 6 | `server_DH_params_ok` | nonces, SHA-1 of the answer, padding < 16, safe prime, generator, `g_a` range |
| 7 | `set_client_DH_params` | `g_b` range, `retry_id` = previous aux hash on retry |
| 9 | `dh_gen_ok` / `dh_gen_retry` / `dh_gen_fail` | nonces, `new_nonce_hash1/2/3` in constant time |

The first salt is `new_nonce[0..8] xor server_nonce[0..8]`; `server_time` sets the time offset of
the msg_id generator. The DC id sent in `p_q_inner_data_dc` is +10000 for test DCs and negative
for media DCs.

## Message identifiers and sequence numbers

Source: https://core.telegram.org/mtproto/description

- msg_id: `(unixtime << 32) | (fraction * 2^32)`, lowest two bits cleared, strictly increasing,
  corrected by the server time offset (`MessageIdGenerator`).
- seq_no: content-related messages `2n + 1` (then `n++`), others `2n` (`SeqNoGenerator`).
