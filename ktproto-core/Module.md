# Module ktproto-core

the tl runtime every other ktproto module builds on: binary serialization of
[tl](https://core.telegram.org/mtproto/TL) values, the contracts the generated schema classes
implement, `gzip_packed` helpers and the library version.

it sits at the bottom of the module graph. `ktproto-crypto`, `ktproto-transport` and the three
generated schema modules (`ktproto-mtproto`, `ktproto-api`, `ktproto-secret`) depend on it
directly, everything else through them.

entry points:

- `TlWriter` and `TlReader`: little-endian, bounds-checked encoding of the
  [tl primitives](https://core.telegram.org/mtproto/serialize) (`int`, `long`, `double`,
  `int128`, `int256`, `string`, `bytes`, `Bool`, vectors)
- `TlObject`, `TlFunction` and `TlDecoder`: what every generated constructor, method and decoder
  implements; `TlFunction.decodeResult` is why there is no constructor registry
- `TlRecoverableDecoder`: the contract behind `TypeMessage.Undecodable` and
  `TypeUpdate.Undecodable`, see [layer upgrades](https://ktproto.miogr.am/guide/layer-upgrades)
- `TlDecodeException`: anything that does not decode, read past the end or nests too deep
- `KtprotoVersion`: the library version and the commit it was built from
- `Tracing` and `Tracer`: optional trace sections (decryption, decoding, updates), for example
  into android's `Trace`
- `InternalKtprotoApi`: the opt-in marker of declarations that are public only so other ktproto
  modules can use them. an app that uses one opts in with an error-level requirement and gets
  no compatibility promise

an app rarely depends on this module directly: `ktproto-client` and `ktproto-android` bring it
along. it is useful on its own only for tools that read or write tl bytes.

# Package cn.ellerotta.ktproto

the library version (`KtprotoVersion`), tracing hooks (`Tracing`, `Tracer`) and the
`InternalKtprotoApi` opt-in marker.

# Package cn.ellerotta.ktproto.tl

tl serialization: `TlWriter`, `TlReader`, the `TlObject` / `TlFunction` / `TlDecoder`
contracts of generated code, recoverable decoding of `Vector<Message>` and `Vector<Update>`
elements, `gzip_packed` and size limits. see
[binary data serialization](https://core.telegram.org/mtproto/serialize).
