# 0161 - a proxy ping refuses a long answer

finding M1 of the security review of 18 november 2026 (`docs/11-18-sec-review.md`)

## what

- `pingProxy` refuses an answer over `AuthKeyExchange.MAX_ANSWER_SIZE` (4096 bytes) with an
  `AuthKeyExchangeException` before `PlainMessage.decode`, as the key exchange does since journal 0148
- `AuthKeyExchange.MAX_ANSWER_SIZE` is public (internal api) so both use the same limit
- testing: `FakeTelegramServer.extraResPqFingerprints` pads every `resPQ` with random fingerprints

## why

the answer of a proxy ping is unauthenticated: the proxy's operator, or anyone on the plaintext leg
to a socks5 proxy, could answer with a `resPQ` of about 2 million fingerprints in a frame of up to
16 mib, about 85 to 100 mb of heap before the nonce was compared. the fix of the review before (M2)
covered the key exchange only

## based on

- https://core.telegram.org/mtproto/auth_key (`req_pq_multi`, `resPQ`)

## verification

`ProxyTest.pingProxyRefusesALongAnswerBeforeDecodingIt`: the fake dc answers with 600 extra
fingerprints (4.9 kib), the ping fails with "answer of … bytes, more than 4096" and the client's own
connection goes on

```
./gradlew :ktproto-client:test --tests '*ProxyTest' :ktproto-session:test --tests '*AuthKeyExchange*'
BUILD SUCCESSFUL in 10s
scripts/test-summary.py
ktproto-client (test)                         tests     5  skipped   0  failed   0
ktproto-session (test)                        tests    10  skipped   0  failed   0
```

## left

nothing
