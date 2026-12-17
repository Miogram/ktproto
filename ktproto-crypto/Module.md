# Module ktproto-crypto

the cryptography of mtproto 2.0: aes-ige, aes-ctr, whole messages and pbkdf2 in a native library
(rust, the rustcrypto crates) that `ktproto-android` ships for every android abi, the rest on
`java.security` and `java.math.BigInteger`, which android 12 (api 31) provides: aes-256-ige, aes-256-ctr,
sha hashes, `RSA_PAD`, `pq` factorization, diffie-hellman checks, the mtproto key derivation,
[srp](https://core.telegram.org/api/srp) for two-step verification and the end-to-end
encryption of secret chats.

it depends only on `ktproto-core`. `ktproto-transport` (obfuscation), `ktproto-session` (key
exchange, message encryption) and `ktproto-client` (passwords, pushes, secret chats) use it.

entry points for apps are few:

- `RsaPublicKey`: a server key, for a `ClientConfig` that talks to servers with their own keys
- `SecurityCheckException`: a server value failed a check of the
  [security guidelines](https://core.telegram.org/mtproto/security_guidelines); the connection
  is dropped, never trusted

everything else (`AesIge`, `AesCtr`, `MessageCipher`, `MtProtoKdf`, `DhChecks`, `PasswordSrp`,
`SecretChatCrypto`, ...) is marked `@InternalKtprotoApi`: other ktproto modules use it, apps
should not, and it may change in any release. hashes and keys are compared in constant time.

an app never needs this module as a direct dependency.

# Package cn.ellerotta.ktproto.crypto

aes-ige and aes-ctr, `RSA_PAD`, pollard-brent factorization, dh parameter and public value
checks, auth key ids and the
[mtproto 2.0 key derivation](https://core.telegram.org/mtproto/description), srp proofs and
the key, message and file encryption of
[secret chats](https://core.telegram.org/api/end-to-end).
