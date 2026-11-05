# 0129. handshake, message key and srp secrets zeroed after use

## what

- `AuthKeyExchange`: `new_nonce`, the encoded `p_q_inner_data`, the temporary aes key and iv, the
  decrypted `server_DH_inner_data`, the random bytes of `b`, the `g_ab` bytes and the key of every
  answer but `dh_gen_ok` (a `dh_gen_retry`, a failed check) are filled with zeros, in a `finally`
  so a failed exchange zeroes them too. the returned `AuthKey` and the salt are never touched
- `rsaPad`: the padded data, its reversed copy, the temporary key and every array derived from it
  (each gives the plaintext back) are zeroed, also for the rounds whose value is over the modulus
- `MtProtoKdf.aesKeyIv`, `aesKeyIvV1`: the auth key is hashed in place
  (`MessageDigest.update(key, offset, length)`) instead of through `copyOfRange` slices, which left
  up to 36 bytes of the key per slice in the heap for every message; the intermediate hashes are
  zeroed. `handshakeKeyIv` zeroes its three sha1 values. the aes key and iv are zeroed by their users
  after encrypting or decrypting (`EncryptedMessages`, `BindingMessages`, `PushNotification`)
- `PasswordSrp.passwordHash` zeroes `SH(password, salt1)`, `PH1` and the pbkdf2 output; `check`
  zeroes the `x` it computed; the random bytes of `a` and the padded `k_a` of `M1` are zeroed.
  `pbkdf2Sha512` writes every round into one 64 byte block (`Mac.doFinal(block, 0)`), zeroed at the
  end, instead of leaving 100000 arrays to the garbage collector

## why

security audit of 5 november 2026 (Miogram `docs/SECURITY.md`, low, library): handshake and srp
secrets stayed in the heap until collected. a heap dump or a memory disclosure after a key exchange
or a 2fa check could show `new_nonce`, the temporary key or the password hash

what cannot be zeroed: `BigInteger` is immutable and has no way to clear its magnitude, so `b`,
`g_ab`, the srp `a`, `x`, `k*v` and `S` stay in the heap until collected; so do the key schedules
inside `javax.crypto.Cipher` and `Mac` and the copy `SecretKeySpec` keeps (it is not destroyable on
the jdk). arrays the caller passes in or gets back (the auth key, the salts, `x` given to
`checkWithHash`, the `SrpAnswer`) are the caller's and are left alone; the permanent key lives in
`AuthKey` and the stored session for as long as the login

## based on

- https://core.telegram.org/mtproto/auth_key
- https://core.telegram.org/api/srp

## verification

```
./gradlew :ktproto-crypto:test :ktproto-session:test :ktproto-testing:test :ktproto-client:test --tests '*PushTest*' --tests '*TwoStep*' --tests '*Password*'
BUILD SUCCESSFUL in 49s
ktproto-crypto tests 26 failed 0, ktproto-session 68/0, ktproto-testing 12/0, ktproto-client 16/0
```

the known answer tests of the key derivation (`PrimitivesTest.mtproto2KeyDerivation` for
`aesKeyIv`, `mtproto1KeyDerivation`, `AuthKeySampleCryptoTest.temporaryKeyAndIv` for `handshakeKeyIv`), the
golden exchange (`AuthKeyExchangeGoldenTest`: exact auth key and salt) and the srp reference sample
pass unchanged. `PasswordSrpTest.matchesTheReferenceSample` also checks that the password, `salt1`
and the `x` a caller holds are intact after `check` and `checkWithHash`

## left

- nothing
