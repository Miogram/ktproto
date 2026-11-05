# 0118. a nesting limit for recursive tl types

## what

- `TlReader.nested { ... }` runs a decode one level deeper; past `MAX_TL_NESTING` (128) levels it
  throws `TlDecodeException("nested deeper than 128 levels at <position>")`. the counter is the
  reader's, decremented in a `finally`, so values side by side and the retries of `readRecovering`
  start from the same depth
- the generator finds the types that can hold themselves: an edge from a type to every type a
  field of one of its constructors names (inside vectors, bare constructors mapped to their type),
  a type is recursive when it reaches itself. the `decodeBare` of their constructors runs inside
  `reader.nested`. layer 229 has 17 such types: `RichText`, `PageBlock`, `PageListItem`,
  `PageListOrderedItem`, `JSONValue` (with `jsonObjectValue`), `InputPeer`, `InputMedia`,
  `MessageMedia`, `MessageExtendedMedia`, `WebPage`, `WebPageAttribute`, `StoryItem`, `Poll`,
  `PollAnswer`, `PollResults`, `SecureRequiredType`; every other decoder is unchanged, so the
  cost is one increment and decrement per object of these types

## why

security audit of 5 november 2026 (Miogram `docs/SECURITY.md`, medium, with journal 0117): the
generated decoders recurse with the data. `textBold` is 4 bytes a level, so a result of a few mb
nested a million levels and the decoder died with `StackOverflowError`, which is no
`TlDecodeException`: in the session it escaped the decode error handling, in `updates()` and the
app's own decoding it was a crash. telegram's formatted text and instant view blocks nest a few
levels, 128 is far beyond them and far below what a thread's stack holds

## based on

- https://core.telegram.org/mtproto/TL-abstract-types
- https://core.telegram.org/type/RichText, https://core.telegram.org/type/PageBlock,
  https://core.telegram.org/type/JSONValue

## verification

```
./gradlew -p build-logic test
BUILD SUCCESSFUL in 31s
KotlinGeneratorTest tests=10 failures=0, TlParserTest 7/0, VersionSourceTest 3/0

./gradlew :ktproto-core:test :ktproto-api:test --tests '*NestingDepthTest*' --tests '*ApiSchemaTest*' --tests '*UnknownConstructorTest*' :ktproto-session:test --tests '*HostileMessagesTest*' --tests '*FakeServerSessionTest*'
BUILD SUCCESSFUL in 1m 20s
NestingDepthTest tests=4 failures=0, ApiSchemaTest 7/0, UnknownConstructorTest 6/0,
TlCodecTest 12/0, TlRecoveryTest 5/0, GzipTest 5/0
```

the generated sources hold `reader.nested {` in the 17 type files listed above

## left

- nothing
