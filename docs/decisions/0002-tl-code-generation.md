# ADR 0002. TL code generation without a registry

## status

accepted

## context

the API schema has about 1570 constructors and 780 functions. many MTProto libraries generate a
global `Map<Int, Decoder>` or a giant `when` over every constructor number to decode objects
Such a registry references every class, so R8 cannot remove anything: an app that calls one
method ships the whole schema

## decision

the generator (`build-logic`, task `generateTlSources`) emits:

- one top-level class per constructor (an `object` when it has no fields);
- every constructor and function extends the runtime's `TlCombinator`, which prints, compares and hashes it from the
  field table the class gives (`tlFields`: the class and field names with the fields to hide, then the values), so
  the classes carry no `toString`, `equals` or `hashCode` of their own; the base holds no state, an object is no
  larger for it. it is each class's one superclass, through the sealed class of a constructor's type or
  `TlMethod<R>` of a method, so kotlin infers one of several constructors as their type and one of several methods
  as a function of their result (journals 0265, 0266);
- one `sealed class Type<Name>` per type with more than one constructor; a type with a
  single constructor is represented directly by its constructor class;
- one class per function implementing `TlFunction<R>`; generic functions such as
  `invokeWithLayer {X:Type}` become `InvokeWithLayer<X>(layer, query: TlFunction<X>)`;
- decoders as companion objects: the companion of a constructor reads that constructor; the
  companion of a sealed type only dispatches over the constructors of that type;
- `decodeResult` on each function, which calls the decoder of its own result type

there is no global registry and no reflection. decoding an RPC result starts from the function
that was called, so the reachable code is the transitive closure of the result types of the
functions an app uses. everything else is unreachable and R8 removes it

constructors whose fields use `Object` (`rpc_result`, `msg_container`, `msg_copy`,
`gzip_packed`) are skipped by the generator and handled by hand in the session layer, because
decoding `Object` would need exactly the registry this design avoids

naming: constructors live in `<base>.types[.<namespace>]`, functions in
`<base>.functions[.<namespace>]`, field names are camelCase, Kotlin keywords are escaped, and the
generator fails on any case-insensitive name clash (which would break on case-insensitive file
systems)

generated code uses fully qualified `kotlin.*` names so schema names such as `Error` or `Null`
never shadow Kotlin types

## consequences

- unused schema classes are removed by R8 (proved in M9)
- updates must be decoded through an explicit `TypeUpdates` decoder, which only becomes
  reachable when an app subscribes to updates
- adding a second constructor to a single-constructor type in a future layer changes the
  Kotlin type from a class to a sealed class. this is acceptable for generated code
