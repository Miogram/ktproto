# 0128. -404 without pfs resets the permanent key, documented

## what

- kdoc of `ClientConfig.perfectForwardSecrecy`: a transport error -404 is plaintext and
  unauthenticated, telegram has no authenticated rejection of a key; with pfs it only renews the
  temporary key, without pfs two in a row before any message decrypts reset the permanent key and,
  on the home dc, the login
- kdoc of `SessionEvent.AuthKeyInvalid`: what raises it with and without pfs
- `docs/NOTES.md`, security review: the same, and why the behaviour stays

## why

security audit of 5 november 2026 (Miogram `docs/SECURITY.md`, low, library): without pfs two -404
frames, which anyone on the network path can send, drop the permanent key and force a new login.
there is nothing to authenticate it with: https://core.telegram.org/mtproto/mtproto-transports#transport-errors
defines -404 as a bare 4 byte code, and it is the only thing telegram sends for a key it lost. a
client that ignored it would never recover from a lost key, so the behaviour stays and the switch
is documented. with pfs (the default, and what Miogram uses) a -404 only renews the temporary key;
the permanent key is dropped only for `ENCRYPTED_MESSAGE_INVALID` on binding, an rpc error encrypted
with the temporary key

## based on

- https://core.telegram.org/mtproto/mtproto-transports#transport-errors
- https://core.telegram.org/api/pfs
- https://core.telegram.org/method/auth.bindTempAuthKey

## verification

documentation only

```
./gradlew :ktproto-session:compileKotlin :ktproto-client:compileKotlin
BUILD SUCCESSFUL in 4s
```

## left

- nothing
