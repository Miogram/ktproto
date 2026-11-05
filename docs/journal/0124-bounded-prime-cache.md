# 0124. a bounded cache of checked dh primes

## what

- `DhChecks` keeps the last 8 primes that passed the miller rabin checks (`RecentPrimes`, least
  recently used dropped first) instead of a set that grew with every new prime; the published
  `KNOWN_SAFE_PRIME` is compared directly and needs no entry

## why

security audit of 5 november 2026 (Miogram `docs/SECURITY.md`, low, library): every distinct
`dh_prime` a server sent (in the key exchange or in `account.getPassword`) stayed in a process-wide
set forever. telegram uses one prime, so 8 entries keep every useful hit while a server sending new
primes costs only the checks it asks for

## based on

- https://core.telegram.org/mtproto/auth_key ("after g and p have been checked by the client, it
  makes sense to cache the result, so as not to repeat lengthy computations in future")
- https://core.telegram.org/mtproto/security_guidelines#diffie-hellman-key-exchange

## verification

```
./gradlew :ktproto-crypto:test :ktproto-session:test --tests '*HostileMessagesTest*' --tests '*AuthKeyExchangeGoldenTest*' --tests '*FakeServerSessionTest*' --tests '*TemporaryKeysTest*' :ktproto-client:test --tests '*PushTest*'
BUILD SUCCESSFUL in 1m 2s
RecentPrimesTest tests=1 failures=0, PrimitivesTest 14/0, PasswordSrpTest 3/0,
AuthKeySampleCryptoTest 6/0
```

`RecentPrimesTest`: 1000 primes through a cache of 8 leave the last 8; a prime used again
outlives an older one

## left

- nothing
