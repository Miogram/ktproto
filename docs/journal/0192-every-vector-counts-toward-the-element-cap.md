# 0192. every vector counts toward the element cap

## what

`TlReader.vectorCapacity` adds `count + 1` to the elements one reader has decoded, not `count`: each
vector counts as one besides its elements, so empty vectors count too. `MAX_TL_VECTOR_ELEMENTS`
(1048576) now bounds vectors and their elements together; the error says "vectors and vector
elements"

## why

journal 0162 bounded the elements of one reader (review L10), but an empty vector added nothing: a
value of half a million empty vectors (8 bytes each, 4 mib, or much less behind a `gzip_packed`)
passed the cap, with a list object for each

## based on

- ported from PR #1 by wqzw (`TlReader.kt`, test idea
  `TlVectorBoundsTest.aValueTakesAtMostAMillionVectorsAndElements`)
- `docs/11-18-sec-review.md` L10, journal 0162
- https://core.telegram.org/mtproto/serialize (`vector`, `Vector`)

## verification

new test `TlVectorBoundsTest.aValueTakesAtMostAMillionVectorsAndElements`: a vector of 524289 empty
vectors fails with `TlDecodeException`, a vector of 200000 ints still reads. the PR's version of the
test (1048577 empty vectors) is over the cap by the outer vector's count alone, so it cannot tell the
change apart; the count here is half the cap. `TlRecoveryTest.theVectorsOfOneReaderHoldAMillionElementsAtMost` now
reads two vectors of 524287 ints (the cap with their two vectors) and fails on a third, empty one.

against the core sources before the change (a worktree of the previous commit with the new tests):

```
$ ./gradlew -q :ktproto-core:test --tests "*TlVectorBoundsTest*" --tests "*TlRecoveryTest*"
theVectorsOfOneReaderHoldAMillionElementsAtMost(): Expected an exception of class cn.ellerotta.ktproto.tl.TlDecodeException to be thrown, but was completed successfully with the result: <[]>.
aValueTakesAtMostAMillionVectorsAndElements(): Expected an exception of class cn.ellerotta.ktproto.tl.TlDecodeException to be thrown, but was completed successfully with the result: <[[], [], [], …
13 tests completed, 2 failed
BUILD FAILED in 10s
```

with the change:

```
$ ./gradlew -q :ktproto-core:test
(no output, exit 0)
```

`ktproto-core` 36 tests (`TlVectorBoundsTest` 5, `TlRecoveryTest` 8), none skipped or failed

## left

- nothing; a real result holds far fewer vectors than the cap
