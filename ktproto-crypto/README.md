# ktproto-crypto

cryptographic building blocks of MTProto 2.0, built only on `javax.crypto`, `java.security`
and `java.math.BigInteger` (all available on Android API 31)

| API | Purpose | Spec |
|-----|---------|------|
| `AesIge` | AES-256-IGE on top of `AES/ECB/NoPadding` | [description](https://core.telegram.org/mtproto/description) |
| `AesCtr` | stateful AES-256-CTR for transport obfuscation | [transports](https://core.telegram.org/mtproto/mtproto-transports#transport-obfuscation) |
| `sha1`, `sha256`, `constantTimeEquals` | hashes and constant time comparison | [security guidelines](https://core.telegram.org/mtproto/security_guidelines) |
| `RsaPublicKey`, `rsaPad`, `rsaUnpad` | server keys, fingerprints, RSA_PAD | [auth key](https://core.telegram.org/mtproto/auth_key) step 4.1 |
| `PqFactorization` | Pollard-Brent factorization of `pq` | auth key step 3 |
| `DhChecks` | safe prime, generator and `g_a`/`g_b` range checks | security guidelines |
| `AuthKey`, `MtProtoKdf` | auth_key_id, aux hash, msg_key, AES key/iv, handshake keys | description, auth key |
| `PasswordSrp` | 2fa password hash (pbkdf2-hmac-sha512), srp 6a proof, p/g/`srp_B` checks, a new password's extended `salt1` and verifier (`newPassword`) | [srp](https://core.telegram.org/api/srp) |
| `RandomSource`, `SecureRandomSource` | injectable randomness (SecureRandom by default) | |

everything except `AuthKey`, `RsaPublicKey` and `SecurityCheckException` is marked
`@InternalKtprotoApi`

tests: `./gradlew :ktproto-crypto:test`
