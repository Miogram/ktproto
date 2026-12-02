# Module ktproto-api

kotlin classes generated at build time from the [telegram api schema](https://core.telegram.org/schema):
one class per constructor and per method of the layer in `LAYER`, a sealed `Type<Name>` interface
per type with several constructors, and the generic wrappers (`InvokeWithLayer`,
`InitConnection`, `InvokeWithoutUpdates`, ...).

it depends only on `ktproto-core`, and `ktproto-client` exposes it, so an app reaches these
classes through `ktproto-client` or `ktproto-android` without a direct dependency.

there is no registry of constructors and no reflection: each method decodes its own result
(`TlFunction.decodeResult`), and a sealed type's decoder names only its own constructors. r8
therefore keeps only the methods an app calls and the closure of their result types, see
[r8 and tree shaking](https://ktproto.miogr.am/guide/r8).

how the schema maps to kotlin:

| tl | kotlin |
|----|--------|
| `messages.sendMessage` | `cn.ellerotta.ktproto.api.functions.messages.SendMessage` |
| `inputPeerSelf` (constructor of `InputPeer`) | `cn.ellerotta.ktproto.api.types.InputPeerSelf`, a `TypeInputPeer` |
| `auth.sentCode` (constructor of `auth.SentCode`) | `cn.ellerotta.ktproto.api.types.auth.SentCode`, a `TypeSentCode` |
| type with one constructor | the constructor class itself |
| `flags.N?true` | `Boolean` |
| `flags.N?T` | nullable property |
| `Vector<T>` | `List<T>` |

constructors with a required `users`, `chats` or `messages` vector implement `WithUsers`,
`WithChats` or `WithMessages`, so code can read those fields from any result with one cast.
elements of `Vector<Message>` and `Vector<Update>` that carry a constructor of a newer layer
decode as `TypeMessage.Undecodable` or `TypeUpdate.Undecodable` instead of failing the whole
result, see [layer upgrades](https://ktproto.miogr.am/guide/layer-upgrades).

# Package cn.ellerotta.ktproto.api

`LAYER`, the api layer the generated classes speak; `TelegramClient` sends it in
`invokeWithLayer` on every new connection.

# Package cn.ellerotta.ktproto.api.types

constructors of the types without a namespace (`User`, `Chat`, `Message`, `Updates`,
`InputPeer`, `Document`, ...), their sealed `Type<Name>` interfaces, and the field interfaces
`WithUsers`, `WithChats` and `WithMessages`.

# Package cn.ellerotta.ktproto.api.types.account

constructors of the `account.*` types: account settings, privacy, sessions, passwords, push devices.

# Package cn.ellerotta.ktproto.api.types.aicompose

constructors of the `aicompose.*` types.

# Package cn.ellerotta.ktproto.api.types.auth

constructors of the `auth.*` types: login, sign up, qr login tokens, authorization export and import.

# Package cn.ellerotta.ktproto.api.types.bots

constructors of the `bots.*` types: bot methods.

# Package cn.ellerotta.ktproto.api.types.channels

constructors of the `channels.*` types: channels and supergroups.

# Package cn.ellerotta.ktproto.api.types.chatlists

constructors of the `chatlists.*` types: shareable chat folders.

# Package cn.ellerotta.ktproto.api.types.communities

constructors of the `communities.*` types.

# Package cn.ellerotta.ktproto.api.types.contacts

constructors of the `contacts.*` types: contacts, blocking, username resolution.

# Package cn.ellerotta.ktproto.api.types.ephemeral

constructors of the `ephemeral.*` types.

# Package cn.ellerotta.ktproto.api.types.fragment

constructors of the `fragment.*` types.

# Package cn.ellerotta.ktproto.api.types.help

constructors of the `help.*` types: config, app updates, terms of service, countries.

# Package cn.ellerotta.ktproto.api.types.messages

constructors of the `messages.*` types: dialogs, history, sending, reactions, stickers and the other `messages.*` results.

# Package cn.ellerotta.ktproto.api.types.payments

constructors of the `payments.*` types: payments, stars and gifts.

# Package cn.ellerotta.ktproto.api.types.phone

constructors of the `phone.*` types: calls and group calls.

# Package cn.ellerotta.ktproto.api.types.photos

constructors of the `photos.*` types: profile photos.

# Package cn.ellerotta.ktproto.api.types.premium

constructors of the `premium.*` types: premium boosts.

# Package cn.ellerotta.ktproto.api.types.smsjobs

constructors of the `smsjobs.*` types.

# Package cn.ellerotta.ktproto.api.types.stats

constructors of the `stats.*` types: channel and message statistics.

# Package cn.ellerotta.ktproto.api.types.stickers

constructors of the `stickers.*` types: sticker set management.

# Package cn.ellerotta.ktproto.api.types.storage

constructors of the `storage.*` types: file types (`storage.FileJpeg`, `storage.FilePdf`, ...).

# Package cn.ellerotta.ktproto.api.types.stories

constructors of the `stories.*` types: stories.

# Package cn.ellerotta.ktproto.api.types.updates

constructors of the `updates.*` types: the update state and differences (`updates.getState`, `updates.getDifference`, `updates.getChannelDifference`).

# Package cn.ellerotta.ktproto.api.types.upload

constructors of the `upload.*` types: file parts, cdn redirects and hashes.

# Package cn.ellerotta.ktproto.api.types.users

constructors of the `users.*` types: users and their full profiles.

# Package cn.ellerotta.ktproto.api.functions

methods without a namespace: the wrappers `InvokeWithLayer`, `InitConnection`,
`InvokeWithoutUpdates`, `InvokeAfterMsg`, `InvokeAfterMsgs` and the other `invoke*` methods.

# Package cn.ellerotta.ktproto.api.functions.account

the `account.*` methods: account settings, privacy, sessions, passwords, push devices.

# Package cn.ellerotta.ktproto.api.functions.aicompose

the `aicompose.*` methods.

# Package cn.ellerotta.ktproto.api.functions.auth

the `auth.*` methods: login, sign up, qr login tokens, authorization export and import.

# Package cn.ellerotta.ktproto.api.functions.bots

the `bots.*` methods: bot methods.

# Package cn.ellerotta.ktproto.api.functions.channels

the `channels.*` methods: channels and supergroups.

# Package cn.ellerotta.ktproto.api.functions.chatlists

the `chatlists.*` methods: shareable chat folders.

# Package cn.ellerotta.ktproto.api.functions.communities

the `communities.*` methods.

# Package cn.ellerotta.ktproto.api.functions.contacts

the `contacts.*` methods: contacts, blocking, username resolution.

# Package cn.ellerotta.ktproto.api.functions.ephemeral

the `ephemeral.*` methods.

# Package cn.ellerotta.ktproto.api.functions.folders

the `folders.*` methods: dialog folders.

# Package cn.ellerotta.ktproto.api.functions.fragment

the `fragment.*` methods.

# Package cn.ellerotta.ktproto.api.functions.help

the `help.*` methods: config, app updates, terms of service, countries.

# Package cn.ellerotta.ktproto.api.functions.langpack

the `langpack.*` methods: localization packs.

# Package cn.ellerotta.ktproto.api.functions.messages

the `messages.*` methods: dialogs, history, sending, reactions, stickers and the other `messages.*` results.

# Package cn.ellerotta.ktproto.api.functions.payments

the `payments.*` methods: payments, stars and gifts.

# Package cn.ellerotta.ktproto.api.functions.phone

the `phone.*` methods: calls and group calls.

# Package cn.ellerotta.ktproto.api.functions.photos

the `photos.*` methods: profile photos.

# Package cn.ellerotta.ktproto.api.functions.premium

the `premium.*` methods: premium boosts.

# Package cn.ellerotta.ktproto.api.functions.smsjobs

the `smsjobs.*` methods.

# Package cn.ellerotta.ktproto.api.functions.stats

the `stats.*` methods: channel and message statistics.

# Package cn.ellerotta.ktproto.api.functions.stickers

the `stickers.*` methods: sticker set management.

# Package cn.ellerotta.ktproto.api.functions.stories

the `stories.*` methods: stories.

# Package cn.ellerotta.ktproto.api.functions.updates

the `updates.*` methods: the update state and differences (`updates.getState`, `updates.getDifference`, `updates.getChannelDifference`).

# Package cn.ellerotta.ktproto.api.functions.upload

the `upload.*` methods: file parts, cdn redirects and hashes.

# Package cn.ellerotta.ktproto.api.functions.users

the `users.*` methods: users and their full profiles.
