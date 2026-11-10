# 0148. vector presize, handshake answers, miller-rabin for dh primes

security review of 10 november 2026 (`docs/10-11-sec-audit.md`): M2, L2 and the note on
`isProbablePrime`

## what

- M2, `TlReader`: a vector's count was checked only against the bytes left (`count > remaining`)
  and then presized `ArrayList(count)`, 4 bytes of list per input byte before any element was read.
  `readBareVector`, `readVector` and the recoverable `readVector` now go through
  `vectorCapacity(count)`: a count above `remaining / 4` is refused (every tl value is 4-byte
  aligned and takes at least 4 bytes: int, a constructor id, the shortest `bytes`), and the list
  is presized to at most 4096 slots; a longer vector grows as its elements arrive. the generated
  decoders call these readers (`KotlinGenerator.readExpr`), they have no vector code of their own
- M2, `AuthKeyExchange.receive`: a handshake answer longer than 4096 bytes is refused with
  `AuthKeyExchangeException` before `PlainMessage.decode` copies it or the decoder reads it. the
  largest answer, `server_DH_params_ok` with a 2048-bit `dh_prime` and `g_a`, is 652 bytes with
  its plain message header (the official sample); `resPQ` with telegram's few fingerprints is under
  100, `dh_gen_*` 72
- L2: the error for an unknown server key names how many fingerprints were offered
  (`no known server key among 50 offered`), not the list. an `encrypted_answer` under 80 bytes
  (20 of sha1 + 52 of the smallest `server_DH_inner_data`, padded to 16) is refused before
  `TlReader(answerWithHash, 20)`, which threw `IllegalArgumentException` for 16 bytes. `run()` turns
  every parse failure into `AuthKeyExchangeException`: besides `TlDecodeException`, a
  `MtProtoException` of `PlainMessage.decode` (`malformed answer: plain message too short: 12
  bytes`), `IllegalArgumentException`, `IndexOutOfBoundsException` and `ArithmeticException`;
  `TransportErrorException` stays as it is (the retry of journal 0063 reads it)
- `isProbablePrime`: `DhChecks.checkDhParams` tests `dh_prime` and `(dh_prime-1)/2` with
  `millerRabin` (new, `ktproto-crypto` `Primality.kt`): 64 rounds, bases uniform in `2..n-2` from a
  `SecureRandom`, after trial division by the primes below 100. `KNOWN_SAFE_PRIME` is still skipped
  and primes that passed are still remembered (`RecentPrimes`, 8). the key exchange, srp and the
  secret chat check (`SecretChatDh.checkParams`) all call `checkDhParams`, so all three use it.
  the unused `certainty` parameter is gone

## why

- M2: someone on the path or a proxy answered `req_pq_multi` with a 16 mib `resPQ` whose
  fingerprint vector announced 16.7 million longs: `ArrayList(16777212)` is 64 mib, an
  `OutOfMemoryError` in a 128 mib heap (the review's reproduction), and the error is no
  `Exception`, so nothing around the exchange caught it. with pfs an exchange runs on nearly every
  connection. behind the key the same count came through `gzip_packed` and nested vectors.
  rejected: only `minOf(count, 4096)` without the `/ 4` bound (the vector would still fail later,
  after reading the whole frame; refusing it at once is cheaper and no valid input has elements
  under 4 bytes); a per-element-type minimum size passed from the generator (more api for 4 more
  bytes of precision); lowering `MAX_PACKET_SIZE` (rpc results need 16 mib). the cap of the
  handshake answer comes on top: the exchange knows exactly what it can receive, so it does not
  copy or decode megabytes it will refuse anyway. 4096 leaves room for six times the largest
  answer and keeps a hostile one to a few kib of work; telegram documents no size, so the bound
  is derived from the 2048-bit `dh_prime` the security guidelines require
- L2: the fingerprint list went whole into the exception text and from there into logs (megabytes
  with M2's frame). an `IllegalArgumentException` escaped `run()`, which callers treat as a bug
  rather than a refused handshake. the minimum is the smallest answer that can hold
  `server_DH_inner_data` at all (the review suggested 48; 80 is the exact bound and refuses more)
- `isProbablePrime` (openjdk `BigInteger.primeToCertainty`): for 1024 bits and more it runs
  `min(2, (certainty+1)/2)` miller-rabin rounds with bases from `ThreadLocalRandom`, plus a lucas
  test, whatever certainty is asked. no composite passing that is known, but a server chooses the
  number, and an explicit test with a fixed number of rounds and unpredictable bases bounds the
  error at 4^-64 by itself. cost: 128 modular exponentiations of 2048 bits once per new prime,
  zero for telegram's prime. rejected: keeping `isProbablePrime` next to it (twice the work for a
  bound already met); a pocklington proof for `p` once `(p-1)/2` passes (an extra code path for
  what 64 rounds already give)

## based on

- https://core.telegram.org/mtproto/auth_key (`resPQ`, `server_DH_params_ok`,
  `server_DH_inner_data`)
- https://core.telegram.org/mtproto/security_guidelines#diffie-hellman-key-exchange (a safe
  2048-bit prime, checked by the client)
- https://core.telegram.org/mtproto/serialize (every value a multiple of 4 bytes)
- strong pseudoprimes to the first prime bases: 3215031751 (4), 3825123056546413051 (9),
  318665857834031151167461 (12), 3317044064679887385961981 (13), checked with a fixed-base test in
  python before writing the test; the 2048-bit modp group of rfc 3526 as a second safe prime

## verification

tests:

- `TlVectorBoundsTest` (core): the review's 16 mib frame of `0x5a` announcing 16777212 longs throws
  `TlDecodeException("invalid vector size 16777212 with 16777212 bytes left")` and allocates under
  1 mib (measured with `ThreadMXBean.currentThreadAllocatedBytes`); a count of exactly
  `remaining / 4` whose third element is no `Bool` allocates under 1 mib; the recoverable
  `readVector` the same; a 10000-element vector still decodes
- `AuthKeyExchangeHostileAnswersTest` (session, over `PipeConnection`): a valid `resPQ` with 601
  fingerprints (4.9 kib) fails with `answer of N bytes, more than 4096`; `encrypted_answer` of 16,
  48 and 64 bytes fails with `AuthKeyExchangeException("bad encrypted_answer length N")`; a 12 byte
  plain message gives `malformed answer: plain message too short: 12 bytes`; 50 unknown
  fingerprints give `no known server key among 50 offered` with none of them in the text; the
  sample's `server_DH_params_ok` is 652 bytes
- `PrimalityTest` (crypto): telegram's `dh_prime`, rfc 3526's prime and both halves pass, and
  `checkDhParams(2 and 4, rfc3526)` runs the full test; every n in 0..200 is classified right; the
  four strong pseudoprimes (20 times each) and carmichael numbers without factors below 100 fail;
  a product of two 1024-bit primes and `KNOWN_SAFE_PRIME + 2` fail; a 2048-bit prime whose half
  is composite fails with `(dh_prime-1)/2 is not prime`

failing before the fix: with `vectorCapacity` set back to the old bound,
`/tmp/miogram-gradle.sh --continue :ktproto:ktproto-core:test --tests '*TlVectorBoundsTest*'`:

```
TlVectorBoundsTest > aRecoverableVectorIsBoundedTheSameWay() FAILED
    org.opentest4j.AssertionFailedError: allocated 36643504 bytes
TlVectorBoundsTest > aCountTheBytesAllowWithFewElementsPresizesLittle() FAILED
    org.opentest4j.AssertionFailedError: allocated 16779640 bytes
TlVectorBoundsTest > aCountOverAQuarterOfTheBytesLeftIsRefusedBeforeAnyAllocation() FAILED
    org.opentest4j.AssertionFailedError: expected: <invalid vector size 16777212 with 16777212 bytes left> but was: <need 4 bytes at 16777216, only 0 left>
4 tests completed, 3 failed
```

the handshake tests fail on the old code by reading it (not run): the 601-fingerprint `resPQ`
passed and the exchange timed out waiting for `server_DH_params`; 16 bytes threw
`IllegalArgumentException`; the 12 byte message threw a plain `MtProtoException`; the message held
the list. `PrimalityTest` passes on the old code as well: no composite that fools
`isProbablePrime` is known, the change bounds the error instead of fixing a seen one

after the fix:

```
/tmp/miogram-gradle.sh --continue :ktproto:ktproto-core:test :ktproto:ktproto-crypto:test \
  :ktproto:ktproto-session:test --tests '*AuthKeyExchange*' \
  :ktproto:ktproto-testing:test --tests '*FakeServerHandshakeTest*' \
  :ktproto:ktproto-client:test --tests '*SecretChatsEdgeTest*' \
  :data:ktproto:testDebugUnitTest --tests '*PasswordHashTest*'
BUILD SUCCESSFUL in 34s
```

from the test reports: core 32 tests (`TlVectorBoundsTest` 4), crypto 44 (`PrimalityTest` 5,
4.8 s), session `AuthKeyExchange*` 10 (`AuthKeyExchangeHostileAnswersTest` 5,
`AuthKeyExchangeGoldenTest` 5), testing `FakeServerHandshakeTest` 3, client `SecretChatsEdgeTest`
5, Miogram `PasswordHashTest` 3; 0 failures, 0 skipped

## left

- the transport still reads a handshake frame of up to 16 mib before the cap sees it (it grows
  as bytes arrive, journal 0131); a per-phase frame limit would need an api on `MtProtoTransport`
- Miogram's `PasswordHash.isSafe` (`../ktproto-poc`, the server's `new_algo` when a 2fa password
  is set) still uses `isProbablePrime`; it could call `DhChecks.checkDhParams` instead
