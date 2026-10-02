# ADR 0002. TL code generation without a registry

## Status

Accepted.

## Context

The API schema has about 1570 constructors and 780 functions. Many MTProto libraries generate a
global `Map<Int, Decoder>` or a giant `when` over every constructor number to decode objects.
Such a registry references every class, so R8 cannot remove anything: an app that calls one
method ships the whole schema.

## Decision

The generator (`build-logic`, task `generateTlSources`) emits:

- one top-level class per constructor (`data object` when it has no fields);
- one `sealed interface Type<Name>` per type with more than one constructor; a type with a
  single constructor is represented directly by its constructor class;
- one class per function implementing `TlFunction<R>`; generic functions such as
  `invokeWithLayer {X:Type}` become `InvokeWithLayer<X>(layer, query: TlFunction<X>)`;
- decoders as companion objects: the companion of a constructor reads that constructor; the
  companion of a sealed type only dispatches over the constructors of that type;
- `decodeResult` on each function, which calls the decoder of its own result type.

There is no global registry and no reflection. Decoding an RPC result starts from the function
that was called, so the reachable code is the transitive closure of the result types of the
functions an app uses. Everything else is unreachable and R8 removes it.

Constructors whose fields use `Object` (`rpc_result`, `msg_container`, `msg_copy`,
`gzip_packed`) are skipped by the generator and handled by hand in the session layer, because
decoding `Object` would need exactly the registry this design avoids.

Naming: constructors live in `<base>.types[.<namespace>]`, functions in
`<base>.functions[.<namespace>]`, field names are camelCase, Kotlin keywords are escaped, and the
generator fails on any case-insensitive name clash (which would break on case-insensitive file
systems).

Generated code uses fully qualified `kotlin.*` names so schema names such as `Error` or `Null`
never shadow Kotlin types.

## Consequences

- Unused schema classes are removed by R8 (proved in M9).
- Updates must be decoded through an explicit `TypeUpdates` decoder, which only becomes
  reachable when an app subscribes to updates.
- Adding a second constructor to a single-constructor type in a future layer changes the
  Kotlin type from a class to a sealed interface. This is acceptable for generated code.
