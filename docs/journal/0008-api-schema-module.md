# 0008. Generate the Telegram API schema module

## What

New module `ktproto-api` applies `ktproto.tl-schema` to `schema/api.tl` with base package
`cn.ellerotta.ktproto.api`. All 1569 constructors (1572 minus the runtime-handled `boolFalse`,
`boolTrue`, `true`) and all 783 functions of Layer 225 are generated; nothing is skipped.

Tests:

- `GeneratedRoundTripTest`: 4303 samples (minimal and full for every constructor and non-generic
  function) round-trip through serialization and their type decoder.
- `ApiSchemaTest`: `LAYER == 225`; `invokeWithLayer(initConnection(help.getNearestDc))` byte
  layout and result delegation to the innermost query; flag computation for `dcOption`;
  `config` shared flag bit validation; `Bool` and `Vector<int>` results; type decoder dispatch
  and unknown constructor errors; `data object` and `toString` output.

## Why

The client needs the API layer; generating all of it while keeping it tree-shakeable is the core
promise of the library.

## Based on

- https://core.telegram.org/schema (Layer 225)
- https://core.telegram.org/api/invoking (invokeWithLayer, initConnection)

## Verification

```
./gradlew :ktproto-api:compileKotlin
TL api.tl: 1569 constructors, 783 functions, 0 skipped
BUILD SUCCESSFUL in 1m 39s

./gradlew :ktproto-mtproto:test :ktproto-api:test
ktproto-api (test)       tests 8  skipped 0  failed 0
```

Compiling the module takes about 1.5 minutes with a 3 GB Kotlin daemon heap.

## Left

Nothing for the schema; the client wraps calls in `invokeWithLayer`/`initConnection` (M7).
