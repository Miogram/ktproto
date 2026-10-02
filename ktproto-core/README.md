# ktproto-core

The TL runtime used by every other module.

- `TlWriter` / `TlReader`: little-endian, bounds-checked encoding of `int`, `long`, `double`,
  `int128`, `int256`, `string`, `bytes`, `Bool`, boxed `Vector t` and bare `vector t`.
- `TlObject`, `TlFunction<R>`, `TlDecoder<T>`: contracts implemented by generated code.
- `gzip_packed` helpers: `unwrapGzipPacked`, `gzipPacked`, `gunzip` with a size limit.

Based on [Binary Data Serialization](https://core.telegram.org/mtproto/serialize) and
[TL Language](https://core.telegram.org/mtproto/TL).

```kotlin
val writer = TlWriter()
writer.writeInt(0x7abe77ec)        // ping
writer.writeLong(42L)              // ping_id
val reader = TlReader(writer.toByteArray())
```

Tests: `./gradlew :ktproto-core:test`.
