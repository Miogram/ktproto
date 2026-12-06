# layer upgrades

telegram changes its api in numbered layers, several times a year. ktproto @VERSION@ speaks
layer @LAYER@. this guide explains what a layer is, how ktproto follows them, what happens when
telegram's servers send something newer than the library knows, and what to do when a ktproto
release moves to a new layer.

## what a layer is

the telegram api is described by a [tl schema](https://core.telegram.org/schema): every
constructor (`message`, `user`, `updateNewMessage`, ...) and every method with its parameters and
result. each published version of that schema is a [layer](https://core.telegram.org/api/layers).
a new layer adds constructors and methods, adds fields (usually behind flags), and sometimes
changes or removes existing ones.

a client tells the server which layer it speaks: the calls on every connection are wrapped in
`invokeWithLayer(layer, initConnection(...))` until the server has answered one. the server then answers in that layer's
constructors, as far as it can. `TelegramClient` does this for you.

## the layer constant

ktproto generates all api classes from one schema file at build time, so the layer is a property
of the release. it is a constant in `ktproto-api`:

```kotlin
import cn.ellerotta.ktproto.KtprotoVersion
import cn.ellerotta.ktproto.api.LAYER

println("ktproto ${KtprotoVersion.NAME}, layer $LAYER") // layer @LAYER@
```

see [`LAYER`](/api/ktproto-api/cn.ellerotta.ktproto.api/index.html) in the api reference. the end-to-end schema of secret
chats has its own layer, `cn.ellerotta.ktproto.secret.LAYER`, which changes much more rarely.

telegram's own apps sometimes speak a layer before core.telegram.org documents it. ktproto
follows the apps in that case and takes the schema from telegram's published client sources, so
`LAYER` may be newer than the layer listed on the website.

## how ktproto versions track layers

each ktproto release is built from exactly one api layer, and only a new release changes it.
moving to a new layer is a release of its own, and its changelog says so and lists the generated
types that changed shape. while ktproto is below 1.0, such a release may come as a minor or a
patch version, so read the changelog before updating.

an older ktproto keeps working after telegram publishes a new layer: servers keep answering
older layers for a long time. you update to get new features and to receive new kinds of
messages in full.

## constructors from newer layers

a tl object carries no length, so a constructor the schema does not know cannot be skipped: the
bytes after it cannot be placed. that happens when the server sends something added after
ktproto's layer, for example a new kind of media inside a message.

ktproto narrows the damage to one element where it matters most, in lists of messages and
updates:

- an element of a `Vector<Message>` or `Vector<Update>` that contains an unknown constructor is
  replaced by `TypeMessage.Undecodable` or `TypeUpdate.Undecodable`; the rest of the result, the
  other messages, users and chats included, decodes normally
- the replacement keeps the element's raw `bytes` (so the result serializes back unchanged) and
  the `unknownConstructorId`; for a message, `id` and `out` are read from their fixed positions
- ktproto accepts the replacement only if everything after it decodes exactly to the end of the
  result; otherwise the call fails with `TlDecodeException` as before
- the protocol log notes each skipped range with the unknown constructor

handle the stand-ins where you `when` over messages and updates:

```kotlin
when (message) {
    is Message -> show(message)
    is MessageService -> showService(message)
    is MessageEmpty -> Unit
    is TypeMessage.Undecodable -> showUnsupported(message.id, message.out) // "update the app to see this message"
}
```

an `UpdatesManager` delivers an undecodable update in its batch but applies nothing from it: if
it carried a pts, the next update shows a gap and the manager fetches a difference, in which the
message usually arrives as `TypeMessage.Undecodable`.

an unknown constructor anywhere else (a user, a chat, the single update of `updateShort`) still
fails that result. this is rare between layers, and updating ktproto fixes it.

## when ktproto bumps a layer

1. read the changelog of the release: it names the new layer and the generated types that changed
2. update the version (with the [bom](/guide/installation) all modules move together) and build.
   compile errors point at the changes that affect you. typical ones:
   - a new field in a constructor: a new constructor parameter, nullable if it is optional;
     named arguments keep most call sites compiling
   - a type that gains a second constructor turns from a class into a sealed `Type<Name>`
     interface; `when` expressions over it need the new case
   - renamed or removed constructors and methods, following the schema
3. new constructors of a sealed type make exhaustive `when` expressions fail to compile until
   you handle them, which is the point: your app learns about every new kind of message or update
4. stored data stays valid: the session file, update state, peer cache and secret chats do not
   depend on the layer, so users stay logged in and keep their state
5. tl bytes your app stored itself (`toByteArray()` of a message, a request kept to send later) are in the layer
   they were written in. a constructor whose id changed fails them with `TlDecodeException`, unless ktproto lists
   its earlier form in `schema/legacy.tl`: those decode as the current constructor (the reply headers of layers 225
   to 229 do). keep the layer (`LAYER`) beside what you store, catch `TlDecodeException` where you read it, and
   write what decoded back with `toByteArray()`, which uses the current constructors

nothing else is needed: the client sends the new layer on its next connection automatically.
