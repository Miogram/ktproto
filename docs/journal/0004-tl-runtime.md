# 0004. Add the TL runtime (`ktproto-core`)

## What

- `TlWriter`: growable buffer writing little-endian `int`/`long`/`double`, raw `int128`/`int256`,
  `string`/`bytes` with the 1-byte (length <= 253) or 4-byte (254 + 3 length bytes) prefix and
  zero padding to a multiple of four, boxed `Bool`, boxed `Vector t` and bare `vector t`.
- `TlReader`: the inverse, with every read bounds-checked. Malformed input throws
  `TlDecodeException`; a vector size larger than the remaining input is rejected before
  allocating.
- `TlObject` (boxed = constructor number + bare fields), `TlFunction<R>` (a method that decodes
  its own result) and `TlDecoder<T>`.
- gzip helpers for `gzip_packed#3072cfa1`, with an output size limit against decompression bombs.

## Why

Every other layer serialises TL. `TlFunction<R>` carrying its own result decoder is the base of
the tree-shaking design: no global constructor registry is needed to decode an RPC result.

## Based on

- https://core.telegram.org/mtproto/serialize (base types, string/bytes encoding, vectors)
- https://core.telegram.org/schema (boolTrue, boolFalse, vector constructor numbers)
- https://core.telegram.org/mtproto/service_messages (gzip_packed)

## Verification

```
./gradlew :ktproto-core:test
BUILD SUCCESSFUL in 56s
tests 17 skipped 0 failed 0
```

The `resPQ` answer from https://core.telegram.org/mtproto/samples-auth_key is decoded field by
field and re-encoded to the identical bytes (golden test). String/bytes lengths 0..100003 are
round-tripped, including the 253/254 boundary.

## Left

Generated schema classes (M2).
