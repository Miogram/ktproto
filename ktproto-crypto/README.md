# ktproto-crypto

cryptographic building blocks of MTProto 2.0. aes-ige, aes-ctr, whole messages and pbkdf2 run in
`libktproto`, the rust crate in `src/main/rust` (rustcrypto `aes`, `ctr`, `sha2`, `pbkdf2`), one jni call
each through `NativeCrypto`; the rest uses `java.security` and `java.math.BigInteger` (all available on
Android API 31). `ktproto-android` ships the library for the android abis, tests load a host build

| API | Purpose | Spec |
|-----|---------|------|
| `AesIge` | AES-IGE (128, 192, 256), native | [description](https://core.telegram.org/mtproto/description) |
| `AesCtr` | AES-256-CTR stream for transport obfuscation and cdn files, one native cipher per stream | [transports](https://core.telegram.org/mtproto/mtproto-transports#transport-obfuscation) |
| `MessageCipher` | a whole mtproto 2.0 message in one native call: msg_key, aes key and iv, aes-ige, the msg_key and length checks (cloud messages, secret chats, pushes) | [description](https://core.telegram.org/mtproto/description) |
| `sha1`, `sha256`, `constantTimeEquals` | hashes and constant time comparison | [security guidelines](https://core.telegram.org/mtproto/security_guidelines) |
| `RsaPublicKey`, `rsaPad`, `rsaUnpad` | server keys, fingerprints, RSA_PAD | [auth key](https://core.telegram.org/mtproto/auth_key) step 4.1 |
| `PqFactorization` | Pollard-Brent factorization of `pq` | auth key step 3 |
| `DhChecks` | safe prime, generator and `g_a`/`g_b` range checks | security guidelines |
| `AuthKey`, `MtProtoKdf` | auth_key_id, aux hash, mtproto 1.0 key/iv of the binding message, handshake keys | description, auth key |
| `PasswordSrp` | 2fa password hash (pbkdf2-hmac-sha512, native), srp 6a proof, p/g/`srp_B` checks, a new password's extended `salt1` and verifier (`newPassword`) | [srp](https://core.telegram.org/api/srp) |
| `RandomSource`, `SecureRandomSource` | injectable randomness (SecureRandom by default) | |

everything except `AuthKey`, `RsaPublicKey` and `SecurityCheckException` is marked
`@InternalKtprotoApi`

tests: `./gradlew :ktproto-crypto:test` (builds the host library first), `cargo test` in `src/main/rust`
