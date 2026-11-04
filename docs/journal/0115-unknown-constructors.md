# 0115. unknown constructors cost one message or update

## what

- `TlReader.readRecovering(onSkip) { ... }`: decodes a value like a plain call; when an element of
  a vector read with `readVector(decoder: TlRecoverableDecoder, followedByVector)` hits an unknown
  constructor, it searches where that element ends and replaces it with the decoder's stand-in
  (PROTOCOL, "unknown constructors"; ADR 0007). a candidate end is a 4-byte position after the
  failure that starts another constructor of the element type (for the last element: the `vector`
  of the next field when the generator says one always follows, else the end of the value, then
  any position); it is taken only when decoding the whole value again with the element replaced
  reaches exactly the end of the reader. several bad elements are searched depth first, with at
  most 8 candidates per element and 256 decodes. outside `readRecovering` the vector reads are the
  plain ones
- `TlRecoverableDecoder<T>`: a decoder that knows its type's constructor numbers
  (`isConstructor`) and makes the stand-in (`undecodable(bytes, unknownConstructorId)`)
- the generator (`KotlinGenerator(recoverableTypes = DEFAULT_RECOVERABLE_TYPES)`: `Message` with
  `id` and `out`, `Update`): the companion of `TypeMessage` / `TypeUpdate` is a
  `TlRecoverableDecoder`, a nested `Undecodable(bytes, unknownConstructorId)` keeps the element's
  tl bytes (it serializes back to them) and reads `id` and `out` where a constructor has them at a
  fixed offset (`message` id at 12, `messageService` and `messageEmpty` at 8, `out` as bit 1 of the
  flags at 4); every `Vector<Message>` and `Vector<Update>` field is read with
  `readVector(decoder, followedByVector)`, `followedByVector` true when the next field with bytes
  is always a boxed vector (all history pages, dialogs, differences and update containers)
- `MtProtoSession` decodes rpc results inside `readRecovering` and logs
  `<- skipped N bytes of <call> with the unknown constructor 0x...`; `updates()` decodes pushes
  the same way and now logs a push it cannot decode

## why

a constructor of a newer layer (or of a layer telegram changed after the schema was pinned) in
one message made `messages.getHistory` fail, so the app showed no page at all; an unknown update
failed its batch and the `updates.getDifference` after it. the app already has an "unsupported
message" card for `messageMediaUnsupported` and unknown actions (Miogram journal 0444) but never
got the message

what was feasible: TL has no lengths except for `gzip_packed` (the whole result, already
unpacked) and `msg_container` (whole mtproto messages), so an unknown object can never be skipped
by its size, and replacing it by `messageMediaUnsupported` / `messageActionEmpty` /
`messageEntityUnknown` would need its end just the same. telegram android's native decoder stops
reading a vector at the element it cannot read (`if (object == nullptr) return;` in
`tgnet/ApiScheme.cpp`), which keeps the elements before it but silently loses the rest of the
object, users and chats included. the search instead keeps everything it can prove: an end is
only accepted when the remaining bytes decode as the remaining elements, the following vectors
and fields, with the right counts, to the exact end of the result. a wrong guess would need the
unknown object to contain bytes that do all of that; the cost is one extra decode of the result
per tried end, and only when something failed

trade-offs:

- only `Vector<Message>` and `Vector<Update>` elements recover. an unknown user or chat, or the
  single update of `updateShort`, fails the result as before (logged with its constructor)
- a message stand-in knows its id and direction, not its peer, date or text: the app dates it from
  its page and does not store it; inside an update (`updateNewMessage`) the whole update becomes
  `TypeUpdate.Undecodable`, its pts is missed and the next update's gap brings a
  `updates.getDifference` whose `new_messages` hold the message as `TypeMessage.Undecodable`
- when every element of a vector has the unknown constructor (telegram renumbered `message`
  itself) no position starts a known element and the result fails as before
- a new subtype of `TypeMessage` and `TypeUpdate`: exhaustive `when`s of apps must handle it

## based on

- https://core.telegram.org/mtproto/serialize: boxed types start with the constructor number,
  vectors are `vector#1cb5c415` with a count, no object carries its length
- https://core.telegram.org/mtproto/service_messages#packed-object, `msg_container`: the only
  framed lengths
- telegram android `TMessagesProj/jni/tgnet/ApiScheme.cpp`: vector reads return at the first
  element that deserializes to null

## verification

```
./gradlew -p build-logic test
KotlinGeneratorTest tests="9" skipped="0" failures="0" errors="0"
./gradlew :ktproto-core:test :ktproto-api:test --tests '*UnknownConstructor*' :ktproto-client:test --tests '*UnknownConstructorTest*'
TlRecoveryTest tests="5" skipped="0" failures="0" errors="0"
cn.ellerotta.ktproto.api.UnknownConstructorTest tests="6" skipped="0" failures="0" errors="0"
cn.ellerotta.ktproto.client.UnknownConstructorTest tests="1" skipped="0" failures="0" errors="0"
scripts/check-all.sh --no-integration
BUILD SUCCESSFUL in 2m 14s
tree shaking: ok (build/reports/tree-shaking.md)
TOTAL lines 94.0% (3927/4176) branches 72.8% (2695/3701)
build-logic 19, ktproto-api 14, ktproto-client 149, ktproto-core 24, ktproto-session 58 tests, failed 0
TOTAL tests 332 skipped 1 failed 0
```

`UnknownConstructorTest` (api) crafts pages by serializing real ones and changing a constructor
to `0x0badc0de`, which no layer has: strict `TypeMessages.decode` fails naming it; recovered,
the messages around a bad middle one are equal to the originals, the bad one is
`TypeMessage.Undecodable` with id 2 and `out`, users and chats are equal and the page serializes
back to the same bytes; a bad last message ends where the `topics` vector starts; three bad
messages out of five are all replaced; an unknown `message` constructor gives a stand-in without
id; in an `updates` batch an unknown `updateDeleteMessages` and an `updateNewMessage` with an
unknown media become `TypeUpdate.Undecodable` while the others stay; an unknown `userEmpty` still
fails the page. the client test sends such a page through `FakeCluster` and the session, and
pushes such a batch through `updates()`

## left

- users, chats and entities could be made recoverable the same way (one line in
  `DEFAULT_RECOVERABLE_TYPES`) once an app has a stand-in for them
