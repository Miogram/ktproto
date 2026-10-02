# Protocol

How each MTProto piece is implemented, mapped to the official documentation on
core.telegram.org. Sections are added as the pieces are implemented.

## TL serialization

Source: https://core.telegram.org/mtproto/serialize

| Piece | Implementation |
|-------|----------------|
| `int`, `long`, `double` | little endian, `TlWriter.writeInt/Long/Double` |
| `int128`, `int256` | raw 16/32 bytes kept as `ByteArray` (never reordered) |
| `string`, `bytes` | length <= 253: 1 byte length; otherwise `0xFE` + 3 byte length; zero padding to 4 |
| `Bool` | boxed `boolTrue#997275b5` / `boolFalse#bc799737` |
| `Vector t` | `vector#1cb5c415`, count, elements; bare `vector t` omits the constructor number |
| `gzip_packed#3072cfa1` | `unwrapGzipPacked` replaces the packed object with its unpacked bytes |

All reads are bounds-checked (`TlDecodeException`), as required by the
[security guidelines](https://core.telegram.org/mtproto/security_guidelines) ("on no account
access data past the end of the buffer").

## TL schema to Kotlin

Sources: https://core.telegram.org/mtproto/TL, https://core.telegram.org/mtproto/TL-combinators

| TL | Kotlin |
|----|--------|
| `int`, `long`, `double` | `Int`, `Long`, `Double` |
| `string` | `String` (UTF-8) |
| `bytes`, `int128`, `int256` | `ByteArray` |
| `Bool` | `Boolean` (`boolTrue`/`boolFalse`) |
| `flags:#` | not a property; computed from the optional fields when serializing |
| `x:flags.N?true` | `Boolean`, sets bit N |
| `x:flags.N?T` | nullable property, sets bit N when not null |
| `Vector<T>` / `vector<T>` | `List<T>` (boxed / bare) |
| type with one constructor | the constructor class |
| type with several constructors | `sealed interface Type<Name>` |
| `{X:Type} query:!X = X` | `class F<X>(query: TlFunction<X>) : TlFunction<X>` |
