# 0170 - tl recovery takes only a unique end, and a value's vectors are bounded

findings L9 and L10 of the security review of 18 november 2026 (`docs/11-18-sec-review.md`)

## what

- L9: `TlReader.readRecovering` takes an end for an element with an unknown constructor only when
  no other end of the same element also decodes the whole value; two readings fail the value as
  it would fail without recovery. an end at the limit for a vector that ends the value is still
  taken at once: nothing follows it, so no shorter end can work
- L10: one `TlReader` reads at most 2^20 vectors and vector elements in all
  (`MAX_VECTOR_ELEMENTS`), counted in `vectorCapacity`, which every vector read goes through; a
  recovery restores the count for each attempt
- L10: the attempts of one recovery decode at most 64 mib together: a value of n bytes gets
  64 mib / n attempts, 4 to 256

## why

- recovery resynchronised on the first plausible offset after the unknown constructor, which can
  lie inside a string a chat peer wrote: bytes there that imitate the elements after it would have
  become `Message` objects of the peer's making
- an empty boxed vector is 8 bytes and a list object: 32 mib of them, unpacked from a small
  `gzip_packed` frame, cost about 200 mb; and a recovery decoded such a result up to 256 times on
  the session actor

## verification

new tests: `TlRecoveryTest.twoEndsThatBothDecodeFailTheValue` (a skipped element that holds a
vector header which would swallow the real vector after it: the value fails with the unknown
constructor) and `TlVectorBoundsTest.aValueTakesAtMostAMillionVectorsAndElements` (2^20 + 1 empty
vectors fail, 200,000 ints read)

```
./gradlew :ktproto-core:test
BUILD SUCCESSFUL in 4s
ktproto-core (test)                           tests    34  skipped   0  failed   0
./gradlew :ktproto-api:test :ktproto-client:test --tests '*UnknownConstructorTest' :ktproto-session:test
BUILD SUCCESSFUL in 2m 16s
ktproto-api (test)                            tests    24  skipped   0  failed   0
ktproto-client (test)                         tests     1  skipped   0  failed   0
ktproto-session (test)                        tests    91  skipped   0  failed   0
```

## left

when the attempt budget runs out after one end worked, that end is taken without proof that it is
the only one
