# ADR 0007. unknown constructors cost one message or update

## status

accepted

## context

a TL object has no length. a constructor the schema does not know (a newer layer, or a layer
telegram changed after `schema/api.tl` was pinned) stops the decoder: the bytes after it cannot be
placed. before this record one such media or action in one message failed a whole
`messages.getHistory` page, and one unknown update failed its whole `updates` batch and the
`updates.getDifference` that followed, so an app lost a chat or its updates until the library
was rebuilt with a new schema

options:

- skip by length: impossible, only `gzip_packed` (the whole result) and `msg_container` (whole
  messages) carry lengths, vectors and objects do not
- stop at the bad element like telegram android's native decoder (`if (object == nullptr)
  return;` in `tgnet/ApiScheme.cpp`): keeps the elements before it but loses the rest of the
  object, the users and chats included, with no sign that anything is missing
- replace the unknown object by an "unsupported" constructor of its type
  (`messageMediaUnsupported`, `messageActionEmpty`): needs its end, which is the same problem
- search the end of the element that holds it and check the guess by decoding the rest

## decision

the last option, for elements of `Vector<Message>` and `Vector<Update>` only
(`KotlinGenerator.DEFAULT_RECOVERABLE_TYPES`):

- the generator gives those types a companion that is a `TlRecoverableDecoder` (it knows the
  type's constructor numbers) and a nested `Undecodable(bytes, unknownConstructorId)` that keeps
  the element's bytes and reads fields at fixed offsets (`id` and `out` of a message). vector
  fields of those types are read with `TlReader.readVector(decoder, followedByVector)`, where
  the generator says whether a boxed vector always comes next
- `TlReader.readRecovering` runs a decode. outside of it nothing changes. inside, a failed
  element reports where it started and where the unknown constructor was; the reader then tries
  the 4-byte positions after the failure that start another element (or the next vector, or the
  end, for the last one) and decodes the whole value again with the element replaced, keeping the
  first try that decodes up to exactly the end. the search is depth first over several bad
  elements and bounded (8 candidates per element, 256 decodes)
- the session decodes rpc results and `updates()` decodes pushes that way and logs what it skipped

## consequences

- a page with a message of a newer layer arrives with the message as `TypeMessage.Undecodable`,
  which serializes back to the same bytes; an app shows it as unsupported. without a position that
  decodes, the first error is thrown as before
- a wrong guess needs bytes inside the unknown object that decode as the rest of the result with
  the right element counts up to the exact end; a guess is never taken on less than that
- elements of other types (users, chats, entities) still fail the result: adding a type is a line
  in `DEFAULT_RECOVERABLE_TYPES`, and apps then see a new subtype in their `when`s
- the stand-in is a nested class of the sealed interface, so the type's dispatch still references
  only its own constructors (ADR 0002)
