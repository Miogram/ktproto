# 0263. reads without a hop, mulmod by multiply high

## what

- `TcpConnection.readExactly`: bytes already here (those its buffer holds and those the socket has, `available()`) are
  read on the caller's thread, with no dispatch at all; a frame's body mostly comes with its header, and a burst of
  small frames comes in one socket read of up to 64 kib. a read that may block runs in `withContext(Dispatchers.IO)`,
  which switches threads only when the caller is elsewhere, inside a cancellable continuation whose handler closes the
  socket. before, every read, the 1 to 4 bytes of a header as well as the body, ran in its own
  `coroutineScope { async(Dispatchers.IO) { runCatching { … } } }`: a scope, a child job and two dispatches each
- behaviour kept: cancelling a read under way closes the socket and the caller gets its cancellation, not the error of
  the closed socket; a caller cancelled as its read returned closes the socket too; a cancelled caller whose bytes are
  already here gets its cancellation and the socket closes, as before; the peer's end is `connection closed by peer`
  with the `EOFException` as the cause, other errors `read failed: …`; writes keep their stall limit and close the
  socket the same way
- `PqFactorization.mulMod`: the 126-bit product by `Math.multiplyHigh` (api 31, the minimum sdk), then its remainder by
  two 32-bit digits of a long division by the modulus shifted to its top bit (knuth's algorithm d, `divlu` in hacker's
  delight), instead of 64 doublings with an addition each. the results are the same for every operand, so rho takes the
  same steps and finds the same factors

## why

the static survey of the app's hot paths (17 december 2026) found two dispatches per frame on the read path, about
10 to 50 µs per frame with the obfuscation's cipher call, which adds up for many small updates; and the pq of every key
exchange, permanent or temporary (pfs), costs about 2^17 multiplications of 64 steps each

## based on

- https://core.telegram.org/mtproto/auth_key (pq, two primes below 2^32)
- https://core.telegram.org/mtproto/transports (frames of a header and a body)
- knuth, the art of computer programming vol. 2, 4.3.1 algorithm d; warren, hacker's delight 2nd ed., 9.4 (`divlu`)

## verification

failing first: the new `TcpReadTest` with `Connection.kt` of main (32c7bae), on the build pc:

```
/tmp/standalone-gradle.sh /Users/ian/miogram/wt/ktp-fixes :ktproto-transport:test --tests '*TcpReadTest' --continue
TcpReadTest.aReadOfBytesAlreadyHereStaysOnTheCallersThread FAILED (TcpReadTest.kt:97)
9 tests completed, 1 failed
```

the other eight (a read cancelled mid header and mid body, a peer closing mid header and mid body, a blocked read ended
by `close`, 2000 frames sent together, a read that may block leaving the caller's thread, a cancelled caller with its
bytes here) passed on main as well: they hold the behaviour the change keeps. `mulModAgreesWithBigInteger` and
`pqFactorsOfKnownNumbers` pin the old results: the factors of numbers of three and more primes were taken from a
python port of the same rho, and depend on every step it takes

this change, on the build pc:

```
/tmp/standalone-gradle.sh /Users/ian/miogram/wt/ktp-fixes :ktproto-transport:test :ktproto-crypto:test :ktproto-session:test --continue
BUILD SUCCESSFUL in 2m 14s
ktproto-transport 42 tests 0 failed, ktproto-crypto 47 0, ktproto-session 119 0
```

microbenchmark of the two mulmods (a java port of both, the walk of rho for `1786331737 * 3037000493`, 2^18 mulmods,
5 rounds, jdk 26 on an apple m-series mac; both agree on 10^6 random operands and moduli below 2^63):

```
java MulModBench.java
round 4: double-and-add 88,14 ms, multiplyHigh 3,98 ms (2^18 mulmods each)
```

about 22 times faster on the jvm; not measured on a phone

## left

- the header and the body still take two `readExactly` calls through the obfuscation and the codec; with the body
  here they no longer switch threads
