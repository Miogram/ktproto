# 0009. Add the crypto module

## What

New module `ktproto-crypto`:

- AES-256-IGE (`AesIge`) on `AES/ECB/NoPadding`, AES-256-CTR (`AesCtr`) on `AES/CTR/NoPadding`.
- `sha1`, `sha256`, `constantTimeEquals`, byte helpers.
- `RsaPublicKey` with PKCS#1 PEM parsing and the TL based fingerprint; `rsaPad` (RSA_PAD with
  temporary key retry when the value is not below the modulus) and the server side `rsaUnpad`.
- `PqFactorization`: Pollard rho with Brent cycle detection using overflow-safe 63-bit modular
  arithmetic.
- `DhChecks`: 2048-bit safe prime test (cached for the published prime), generator conditions
  for g = 2..7, `1 < x < p - 1` and `2^1984 <= x <= p - 2^1984` for `g_a`/`g_b`.
- `AuthKey` (id = lower 64 bits of SHA-1, aux hash = upper 64 bits) and `MtProtoKdf`
  (`msg_key`, AES key/iv for x = 0 and 8, handshake tmp key/iv, `new_nonce_hash`, initial salt).
- `RandomSource` with `SecureRandomSource` as the default.
- `InternalKtprotoApi` opt-in marker in `ktproto-core`
  ([ADR 0003](../decisions/0003-internal-api-opt-in.md)).

## Based on

- https://core.telegram.org/mtproto/description (msg_key, aes_key/aes_iv, auth_key_id)
- https://core.telegram.org/mtproto/auth_key (RSA_PAD, tmp_aes_key/iv, new_nonce_hash, salt)
- https://core.telegram.org/mtproto/security_guidelines (DH checks, constant time compares)
- https://core.telegram.org/mtproto/samples-auth_key (golden values)
- RSA public keys: tdlib `td/telegram/net/PublicRsaKeySharedMain.cpp` (reference only)

## Verification

```
./gradlew :ktproto-crypto:test
BUILD SUCCESSFUL in 59s
ktproto-crypto (test)   tests 18  skipped 0  failed 0
```

Golden checks from the official sample: tmp_aes_key/iv, decryption of `encrypted_answer` to
`answer_with_hash` (and back), encryption of `client_DH_inner_data` with the published padding,
`g_b = 3^b mod p`, `auth_key = g_a^b mod p`, `new_nonce_hash1`, pq = 1786331737 * 1880278339,
and the production key fingerprint `0xd09d1d85de64fd85`. The AES-IGE OpenSSL vectors, the NIST
SP 800-38A CTR vector and the MTProto 2.0 msg_key/key/iv values were recomputed independently
with a short Python script (pycryptodome) before being used.

## Left

Use these primitives in the handshake (M5) and the encrypted session (M6).
