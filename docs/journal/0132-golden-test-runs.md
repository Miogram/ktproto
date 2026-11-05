# 0132. AuthKeyExchangeGoldenTest.unknownServerKeyIsRejected runs

## what

- `unknownServerKeyIsRejected` is declared `: Unit`

## why

its body `runBlocking { coroutineScope { ...; assertIs<AuthKeyExchangeException>(error) } }` returned
the exception `assertIs` gives back, so the function was not `void` and junit skipped it without a
word: the class reported 4 tests for 5 `@Test` methods

## based on

- https://core.telegram.org/mtproto/auth_key (a `resPQ` offering no key the client knows)

## verification

```
before: TEST-cn.ellerotta.ktproto.session.AuthKeyExchangeGoldenTest.xml tests="4"
./gradlew :ktproto-session:test --tests '*AuthKeyExchangeGoldenTest*'
BUILD SUCCESSFUL in 8s
tests="5" skipped="0" failures="0" errors="0", unknownServerKeyIsRejected() among them
```

## left

- nothing
