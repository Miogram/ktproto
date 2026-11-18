# 0161 - capped proxy ping answer

## what

- `pingProxy` refuses an answer over 4096 bytes before `PlainMessage.decode`, with `MtProtoException("answer of n
  bytes, more than 4096")`, as the key exchange does (review M1 of 18 november)
- the cap is one constant, `MAX_PLAIN_ANSWER_BYTES` (`@InternalKtprotoApi`, `ktproto-session`), used by
  `AuthKeyExchange.receive` and `pingProxy`
- testing: `FakeTelegramServer.extraFingerprints` adds that many unknown fingerprints to every `resPQ`

## why

the answer to an unencrypted `req_pq_multi` is unauthenticated: the operator of a pinged proxy (one from a
`tg://proxy` link) or anyone on the plaintext leg to a socks5 proxy writes it. `pingProxy` decoded `ResPQ` from a
frame of up to 16 mib and compared the nonce only afterwards; about 2 million fingerprints cost 85 to 100 mb
(computed by the review), likely an `OutOfMemoryError` on android. the earlier review's M2 fix (journal 0148) capped
the key exchange but missed this path

## based on

- https://core.telegram.org/mtproto/auth_key (`resPQ` with a few fingerprints, under 100 bytes)
- review `docs/11-18-sec-review.md`, M1

## verification

new test `ProxyTest.pingProxyRefusesAnOversizedAnswerBeforeDecodingIt`: dc 2 answers with 2000 extra fingerprints
(about 16 kib) and the right nonce

before (`Proxies.kt` of `c36108c`):

```
$ ./gradlew :ktproto-client:test --tests 'cn.ellerotta.ktproto.client.ProxyTest' -q
5 tests completed, 1 failed
pingProxyRefusesAnOversizedAnswerBeforeDecodingIt(): Expected an exception of class
cn.ellerotta.ktproto.session.MtProtoException to be thrown, but was completed successfully with the result: <8>.
```

after (the whole client module, run once with the other client fixes of this review, journals 0163 to 0169, and
the session module, whose `AuthKeyExchange` now reads the shared constant):

```
$ ./gradlew :ktproto-client:test
BUILD SUCCESSFUL in 2m 44s
ktproto-client (test)                         tests   264  skipped   0  failed   0
$ ./gradlew :ktproto-session:test
BUILD SUCCESSFUL in 1m 7s
ktproto-session (test)                        tests    91  skipped   0  failed   0
```

## left

nothing
