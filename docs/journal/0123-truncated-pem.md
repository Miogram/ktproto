# 0123. a truncated pem key fails as malformed

## what

- the der reader of `RsaPublicKey.fromPem` checks every length byte against the end of the data:
  a key cut anywhere throws `IllegalArgumentException("truncated DER")` instead of an
  `ArrayIndexOutOfBoundsException` from reading past the end; the kdoc says what it throws

## why

security audit of 5 november 2026 (Miogram `docs/SECURITY.md`, low, library): the cdn keys of
`help.getCdnConfig` go through `fromPem`; a pem cut after a tag or inside a long length read past
the array. the input is authenticated (it comes from the master dc over the session), so this was a
wrong exception type rather than a hole, but every malformed key now fails the same way

## based on

- https://core.telegram.org/cdn#getting-files-from-a-cdn (`cdnPublicKey`)
- itu-t x.690 (der lengths)

## verification

```
./gradlew :ktproto-crypto:test :ktproto-session:test --tests '*HostileMessagesTest*' --tests '*AuthKeyExchangeGoldenTest*' --tests '*FakeServerSessionTest*' --tests '*TemporaryKeysTest*' :ktproto-client:test --tests '*PushTest*'
BUILD SUCCESSFUL in 1m 2s
RsaPemTest tests=2 failures=0, PrimitivesTest 14/0, PushTest 13/0
```

`RsaPemTest`: a whole 2048 bit key parses; each of its truncations (one byte to all but one)
throws `IllegalArgumentException`

## left

- nothing
