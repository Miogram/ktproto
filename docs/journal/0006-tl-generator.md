# 0006. Add the TL parser and Kotlin code generator

## What

In `build-logic` (package `cn.ellerotta.ktproto.build.tl`):

- `TlParser`: parses combinator lines (`name#id {X:Type} field:flags.N?Type ... = Result;`),
  `---functions---`/`---types---` sections, `// LAYER N`, `#`, `!X`, `Vector<T>`, bare `vector<T>`,
  `%Type` and lowercase bare constructor references. Built-in pseudo constructors without a
  number (`int ? = Int;`, `message ...`) and `vector#1cb5c415` are skipped.
- `KotlinGenerator`: emits the classes described in
  [ADR 0002](../decisions/0002-tl-code-generation.md), with KDoc that quotes the TL line and
  links the official page, `equals`/`hashCode`/`toString`, flag computation and conditional
  fields. Fields that share one flag bit (for example `config` `flags.2`) must all be set when
  the bit is set; serialization throws `IllegalArgumentException` otherwise.
- `generateSamples()`: emits test-only sources with a minimal and a full sample value for every
  generated constructor and function (finite even for recursive types: the generator picks the
  cheapest constructor of every type by a fixed-point cost calculation).
- Gradle task `GenerateTlSourcesTask` and convention plugin `ktproto.tl-schema`, which add the
  generated sources to `main` and the samples to `test`, plus a report in
  `build/reports/tl/tl-generation.txt`.
- Runtime helpers in `ktproto-core` used by generated code: `tlBytesToString`,
  `tlBytesListEquals`, `tlBytesListHashCode`, `tlBytesListToString`.
- `scripts/test-summary.py`: sums JUnit XML results per module.

## Why

Generated code keeps the schema exact and the design tree-shakeable.

## Based on

- https://core.telegram.org/mtproto/TL (syntax), https://core.telegram.org/mtproto/TL-formal
- https://core.telegram.org/mtproto/serialize (boxed vs bare, `%` notation)
- https://core.telegram.org/mtproto/TL-combinators (optional fields `flags.N?`)

## Verification

```
./gradlew -p build-logic test
BUILD SUCCESSFUL in 24s
build-logic (test)   tests 14  skipped 0  failed 0
```

`TlParserTest` covers flags, namespaces, ids above 0x7fffffff, generics, bare types, sections and
layer headers; `KotlinGeneratorTest` covers interface/class layout, namespaces, generic
functions, transitive skipping of `Object`, keyword escaping and clash detection.

## Left

Generate the MTProto and API modules (next entries).
