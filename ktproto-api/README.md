# ktproto-api

Kotlin classes generated from the Telegram API schema (`schema/api.tl`,
https://core.telegram.org/schema, Layer 225) by the `ktproto.tl-schema` plugin.

Package `cn.ellerotta.ktproto.api`:

- `LAYER`: the schema layer (225).
- `types[.<namespace>]`: one class per constructor; `Type<Name>` sealed interfaces for types with
  several constructors (for example `TypeInputPeer`, `TypeUpdates`).
- `functions[.<namespace>]`: one class per method, for example `functions.help.GetConfig`,
  `functions.messages.SendMessage`, and the generic wrappers `InvokeWithLayer<X>` and
  `InitConnection<X>`.

```kotlin
val request = InvokeWithLayer(LAYER, InitConnection(apiId, "device", "os", "1.0", "en", "", "en", GetConfig))
```

There is no registry of constructors: each function decodes its own result, so R8 keeps only what
the app uses (see `docs/decisions/0002-tl-code-generation.md`).

Tests: `./gradlew :ktproto-api:test`.
