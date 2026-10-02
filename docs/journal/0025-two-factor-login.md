# 0025. two-factor login

## what

- `PasswordSrp` in `ktproto-crypto`: `PH2` with pbkdf2-hmac-sha512 (100000 rounds, own
  implementation on `Mac` because the jdk factory only takes char passwords), srp 6a proof
  `A`/`M1`, checks of p and g (reusing `DhChecks`), `srp_B`, `A` and `srp_B - k*v`
- `checkPassword` and `passwordCheck` in `ktproto-client`; an `auth.authorization` result already
  marks the client as logged in, so nothing else in the client changed
- `FakeCluster(password = ..., passwordHint = ...)`: `SESSION_PASSWORD_NEEDED`, `account.password`
  with a fresh `srp_B` per call, server side proof check, `SRP_ID_INVALID` for reused ids

## why

a production login stopped at `401 SESSION_PASSWORD_NEEDED` on an account with a cloud password

## based on

- https://core.telegram.org/api/srp
- telethon 1.45.0 `telethon/password.py` as an independent reference for the golden sample and
  the extra range checks

## verification

- `./gradlew :ktproto-crypto:test`: 21 tests, the sample (x, v, A, M1) matches byte for byte
- `./gradlew :ktproto-client:test :ktproto-testing:test`: 11 and 3 tests, 0 failures

## left

password recovery by email and setting or changing a password are not wrapped (the generated
functions can be called directly, `PasswordSrp.verifier` gives `new_password_hash`)
