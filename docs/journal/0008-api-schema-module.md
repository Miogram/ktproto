# 0008. generate the Telegram API schema module

## what

new module `ktproto-api` applies `ktproto.tl-schema` to `schema/api.tl` with base package
`cn.ellerotta.ktproto.api`. all 1569 constructors (1572 minus the runtime-handled `boolFalse`,
`boolTrue`, `true`) and all 783 functions of Layer 225 are generated; nothing is skipped

tests:

- `GeneratedRoundTripTest`: 4303 samples (minimal and full for every constructor and non-generic
  function) round-trip through serialization and their type decoder
- `ApiSchemaTest`: `LAYER == 225`; `invokeWithLayer(initConnection(help.getNearestDc))` byte
  layout and result delegation to the innermost query; flag computation for `dcOption`;
  `config` shared flag bit validation; `Bool` and `Vector<int>` results; type decoder dispatch
  and unknown constructor errors; `data object` and `toString` output

## why

the client needs the API layer; generating all of it while keeping it tree-shakeable is the core
promise of the library

## based on

- https://core.telegram.org/schema (Layer 225)
- https://core.telegram.org/api/invoking (invokeWithLayer, initConnection)

## verification

```
./gradlew :ktproto-api:compileKotlin
TL api.tl: 1569 constructors, 783 functions, 0 skipped
BUILD SUCCESSFUL in 1m 39s

./gradlew :ktproto-mtproto:test :ktproto-api:test
ktproto-api (test)       tests 8  skipped 0  failed 0
```

compiling the module takes about 1.5 minutes with a 3 GB Kotlin daemon heap

## left

nothing for the schema; the client wraps calls in `invokeWithLayer`/`initConnection` (M7)
