# Module ktproto

the api reference of ktproto, a kotlin implementation of telegram's
[mtproto 2.0](https://core.telegram.org/mtproto) for android. the
[guides](https://ktproto.miogr.am/) explain installation, the first login, files, secret chats, sessions and the
architecture; this reference lists every public declaration, module by module.

## which module to depend on

| app | dependency |
|-----|------------|
| android app | `ktproto-android` |
| its tests | `ktproto-testing` (test source sets only) |

the other modules come along through these and are rarely named in a build file. the
`ktproto-bom` aligns the versions of all of them, see [installation](https://ktproto.miogr.am/guide/installation).

## module map

| module | content |
|--------|---------|
| `ktproto-core` | tl runtime: `TlWriter`, `TlReader`, `TlObject`, `TlFunction`, gzip, the library version |
| `ktproto-crypto` | aes-ige, aes-ctr, `RSA_PAD`, pq factorization, dh checks, key derivation, srp, secret chat encryption |
| `ktproto-transport` | abridged, intermediate and padded intermediate transports over tcp, obfuscation, proxies |
| `ktproto-mtproto` | classes generated from the mtproto service schema |
| `ktproto-api` | classes generated from the telegram api schema |
| `ktproto-secret` | classes generated from the end-to-end schema of secret chats |
| `ktproto-session` | auth key exchange, perfect forward secrecy, the encrypted session, typed errors |
| `ktproto-client` | `TelegramClient`, session storage, updates, peer cache, files, pushes, secret chats |
| `ktproto-android` | android configuration, keystore-encrypted storage, network watcher |
| `ktproto-testing` | in-process fake telegram data centers for tests |

## layering

```text
ktproto-core
  ^-- ktproto-crypto, ktproto-transport, ktproto-mtproto, ktproto-api, ktproto-secret
        ^-- ktproto-session        (core, crypto, transport, mtproto)
              ^-- ktproto-client   (session, api, secret)
                    ^-- ktproto-android
                    ^-- ktproto-testing   (beside the client, for tests)
```

each module depends only on the ones below it. the protocol modules are plain kotlin/jvm
libraries compiled for java 17; only `ktproto-android` is an android library, and it carries
`libktproto.so`, the native aes and pbkdf2 the protocol modules call, for every abi.

## internal declarations

declarations annotated with `InternalKtprotoApi` are public only so that other ktproto modules
can use them. using one from an app needs an explicit opt-in, and they may change in any
release. everything without the annotation is the supported api.

more: [architecture](https://ktproto.miogr.am/guide/architecture), [r8 and tree shaking](https://ktproto.miogr.am/guide/r8),
[layer upgrades](https://ktproto.miogr.am/guide/layer-upgrades).
