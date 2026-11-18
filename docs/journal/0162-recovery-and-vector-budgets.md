# 0162 - recovery and vector budgets

## what

- `TlReader.readRecovering` takes the end of an element with an unknown constructor only when no other candidate
  end of that element decodes to the limit as well; two that do, or a budget that runs out before the other
  candidates were tried, throw the first error (review L9 of 18 november)
- one recovery re-decodes about 64 mib at most: `64 mib / size` decodes, between 4 and 256 (it was 256 whatever
  the size); the vectors of one `TlReader` hold at most `MAX_TL_VECTOR_ELEMENTS` (1048576) elements together
  (review L10)

## why

- L9: recovery took the first plausible position from which everything decoded. an element of unknown layout
  may hold bytes another party chose, a message text or caption, and a position inside them that decodes to the
  end would give a `Message` built by that party. a second position that also decodes means the bytes do not say
  where the element ends, and then the result fails like before recovery existed
- L10: a vector's count is bounded by the bytes left, 4 bytes an element, but a boxed `Int` or `Long` costs
  about 24 bytes and an empty inner vector more: 32 mib unpacked from a 1000:1 `gzip_packed` cost about 200 mib.
  a million elements is far more than any result telegram sends (a few thousand dialogs, users or contacts) and
  about 25 mib boxed. recovery re-decoded a result of up to 32 mib up to 256 times on the session actor

## based on

- https://core.telegram.org/mtproto/serialize (vectors, 4-byte alignment)
- https://core.telegram.org/mtproto/service_messages#packed-object
- review `docs/11-18-sec-review.md`, L9 and L10

## verification

new tests in `TlRecoveryTest`: `anEndThatIsNotTheOnlyOneIsNotTaken` (an unknown element whose last word is the
`pair` constructor, so `pair(1, 2)` and the real `plain(2)` both decode to the end), `aLargeValueIsDecodedAFewTimesAtMost`
(4 mib of elements that each hold an unknown constructor, counting decodes), `theVectorsOfOneReaderHoldAMillionElementsAtMost`

before the change (the tree of `c36108c` with only the constant added so the test compiles):

```
$ ./gradlew :ktproto-core:test --tests 'cn.ellerotta.ktproto.tl.TlRecoveryTest' -q
8 tests completed, 3 failed
theVectorsOfOneReaderHoldAMillionElementsAtMost(): Expected an exception of class cn.ellerotta.ktproto.tl.TlDecodeException to be thrown, but was completed successfully
anEndThatIsNotTheOnlyOneIsNotTaken(): Expected an exception of class cn.ellerotta.ktproto.tl.TlDecodeException to be thrown, but was completed successfully
aLargeValueIsDecodedAFewTimesAtMost(): expected: <17> but was: <257>
```

after:

```
$ ./gradlew :ktproto-core:test
BUILD SUCCESSFUL in 3s
$ scripts/test-summary.py
ktproto-core (test)                           tests    35  skipped   0  failed   0
$ ./gradlew :ktproto-session:test
BUILD SUCCESSFUL in 1m 7s
ktproto-session (test)                        tests    91  skipped   0  failed   0
```

## left

- recovery still runs on the session actor; with the budget it costs at most about 64 mib of decoding per result
- a result whose unknown element is followed by bytes that decode two ways now fails as a whole, as it did
  before recovery
