# 0253. earlier layers' constructors in stored bytes

## what

- `schema/legacy.tl` lists constructors of earlier layers that bytes an app stored may still hold, copied by hand from
  that layer's `api.tl`. for now the two reply forms of layers 225 to 229: `messageReplyHeader#1b97dd66` and
  `inputReplyToMessage#3bd4b7c2`, which layer 236 replaced by `#ddb5ab75` and `#75c1ad70` adding `quote_rich:flags.14`
  and `quote_rich:flags.8`
- the generator (`KotlinGenerator(legacy = ...)`, `tlSchema.legacyFile`, `GenerateTlSourcesTask.legacyFile`) puts each
  such id beside the current constructor's in its type's decoder (`TypeMessageReplyHeader`, also `isConstructor` of a
  recoverable type) and in the constructor's own (`MessageReplyHeader.decode`), both reading it with the current
  `decodeBare`. no class, registry or table is added: a branch of a `when` that already exists
- the build fails for a legacy line the current constructor would read otherwise: its fields must be the current ones
  in the same order with only fields behind flags added, whose bits no old field sets; same result type, a name that
  is generated, an id no current constructor has
- what such bytes decode to serializes with the current id, so an app that writes them back stores this layer

## why

miogram's test build 5 (layer 236) crashed at every start on a phone that had a reply waiting in the outgoing queue
from the build before (layer 229): `TlDecodeException: unexpected constructor 0x1b97dd66 for MessageReplyHeader`
from `TypeMessage.decode` of the queue's stored message (miogram journal 1378). the queue keeps the message its chat
shows and the `messages.sendMessage` that sends it as tl bytes. both constructors changed only by a field behind a
flag that layer 229 had not, so the bytes read exactly with layer 236's layout; only the id was unknown

an app catches the failure and drops what it cannot read (miogram does now), but the message the user wrote would be
lost. the list is by hand, of what apps keep to send later, not every changed constructor: an answer of an older
layer from the server (journal 0248) must still start the session over, and the alias would hide it for those types

## based on

- https://core.telegram.org/mtproto/TL-abstract-types (a constructor's number is the crc32 of its line, so any changed
  field gives it a new one)
- https://core.telegram.org/api/layers

## verification

failing first (the generator's tests before the change):

```
./gradlew -p build-logic test --tests '*KotlinGeneratorTest*'
e: KotlinGeneratorTest.kt:10:108 No parameter with name 'legacy' found.
BUILD FAILED in 27s
```

this change:

```
./gradlew -p build-logic test --tests '*KotlinGeneratorTest*' --tests '*TlParserTest*'
BUILD SUCCESSFUL in 8s
KotlinGeneratorTest 20 tests, 0 failed; TlParserTest 9, 0
./gradlew :ktproto-api:test --tests '*LegacyConstructorTest*' --tests '*ApiSchemaTest*' --tests '*SchemaWireFormatTest*' --tests '*UnknownConstructorTest*'
BUILD SUCCESSFUL in 1m 33s
TL api.tl: 1788 constructors, 908 functions, 0 skipped
LegacyConstructorTest 4, 0; ApiSchemaTest 7, 0; SchemaWireFormatTest 1, 0; UnknownConstructorTest 6, 0
```

## left

- a later layer bump copies the constructors it changes that apps store (replies, drafts) from the old `api.tl` into
  `legacy.tl`; a change that is more than added flags cannot be listed, the app has to drop or rebuild what it stored
- an answer of an older layer with one of the listed constructors decodes instead of starting the session over; its
  data is complete, so nothing is lost
