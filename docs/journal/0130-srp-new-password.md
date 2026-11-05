# 0130. a new 2fa password's salt1 gets its 32 random bytes in the library

## what

- `PasswordSrp.newPassword(password, salt1, salt2, g, p, random = SecureRandomSource())`: checks p
  and g like a dh group (`DhChecks.checkDhParams`, `SecurityCheckException`), appends 32 random
  bytes to the server's `new_algo.salt1`, and returns that `salt1` with the verifier
  `v = g^x mod p` of `x = PH2(password, salt1, salt2)` as `SrpNewPassword`; `x` is zeroed
- kdoc of `PasswordSrp.verifier`: the hash it takes must come from a `salt1` extended by 32 random
  bytes, as `newPassword` does
- existing callers compile unchanged; Miogram's `PasswordHash` extends the salt itself and is not
  touched

## why

security audit of 5 november 2026 (Miogram `docs/SECURITY.md`, low, library): `verifier` takes a
hash, and nothing said that https://core.telegram.org/api/srp#setting-a-new-2fa-password wants the
client to append 32 random bytes to `salt1` before hashing a new password. a caller that hashed with
the server's `salt1` as it came would give every account of that server the same salt

## based on

- https://core.telegram.org/api/srp#setting-a-new-2fa-password
- https://core.telegram.org/method/account.updatePasswordSettings

## verification

```
./gradlew :ktproto-crypto:test
BUILD SUCCESSFUL in 5s
ktproto-crypto tests 27 skipped 0 failed 0, PasswordSrpTest 4/0
```

`PasswordSrpTest.newPasswordExtendsSalt1By32RandomBytes`: with scripted random bytes the new `salt1`
is the server's followed by those 32 bytes and the verifier is `verifier(passwordHash(password,
newSalt1, salt2))`; two calls with the default random give different salts; g = 2 with that prime is
refused

## left

- nothing
