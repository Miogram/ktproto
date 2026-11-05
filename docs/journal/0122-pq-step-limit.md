# 0122. a prime or hard pq fails the handshake at once

## what

- `PqFactorization.factorize` refuses a prime `pq` (`BigInteger.isProbablePrime(64)`, microseconds
  for 63 bits) with `SecurityCheckException("pq is prime")` before pollard's rho runs
- rho counts its steps over every seed; past `PqFactorization.MAX_STEPS` (2^22) it throws
  `SecurityCheckException("pq not factorized within ... steps")`, which fails the key exchange
  like every other check (`AuthKeyExchangeException`). telegram's `pq`, two primes below 2^32,
  takes about 2^16 steps

## why

security audit of 5 november 2026 (Miogram `docs/SECURITY.md`, low, library): the server chooses
`pq`, and rho ran without a bound. for a 63 bit prime it walked the whole cycle for each of 63
seeds on a `Default` thread; the step timeout of the handshake only wraps `receive`, so nothing
stopped it. no man in the middle is needed for `resPQ`, it is plaintext

## based on

- https://core.telegram.org/mtproto/auth_key (step 3: `pq` is a product of two distinct primes)
- https://core.telegram.org/mtproto/security_guidelines

## verification

```
./gradlew :ktproto-crypto:test :ktproto-session:test --tests '*HostileMessagesTest*' --tests '*AuthKeyExchangeGoldenTest*' --tests '*FakeServerSessionTest*' --tests '*TemporaryKeysTest*' :ktproto-client:test --tests '*PushTest*'
BUILD SUCCESSFUL in 1m 2s
PrimitivesTest tests=14 failures=0, AuthKeySampleCryptoTest 6/0, PasswordSrpTest 3/0,
AuthKeyExchangeGoldenTest 4/0, FakeServerSessionTest 27/0, TemporaryKeysTest 8/0
```

`PrimitivesTest.aPqThatRhoCannotSplitFailsFast`: 2^63 - 25 (prime) refused within a second, a
product of two 32 bit primes refused with 1000 steps and split with the default.
`AuthKeyExchangeGoldenTest.aPrimePqFailsTheHandshake`: the sample's `resPQ` with that prime as `pq`
ends the exchange with `security check failed: pq is prime`

## left

- nothing
