# Module ktproto-secret

kotlin classes generated at build time from the
[end-to-end schema](https://core.telegram.org/schema/end-to-end): what travels inside the
encrypted messages of [secret chats](https://core.telegram.org/api/end-to-end), up to layer 144.
older forms of a constructor keep their layer in the name (`DecryptedMessage45`), so messages of
older clients still decode.

it depends only on `ktproto-core`. the only user is `SecretChats` in `ktproto-client`
(`cn.ellerotta.ktproto.client.secret`), so an app without secret chats keeps none of these
classes after r8. its constructors share names with api constructors (`messageEntityBold`,
`sendMessageTypingAction`), which is why the schema has a module and package of its own.

an app reads these types in the `SecretChatEvent`s it receives (`DecryptedMessage`, its
`TypeDecryptedMessageMedia`, `TypeDecryptedMessageAction`, ...) but does not need a direct dependency:
`ktproto-client` brings it.

# Package cn.ellerotta.ktproto.secret

`LAYER`, the end-to-end layer the generated classes speak (144).

# Package cn.ellerotta.ktproto.secret.types

one class per constructor of the end-to-end schema (`DecryptedMessage`, `DecryptedMessageService`,
`DecryptedMessageLayer`, media, actions and entities) and sealed `Type<Name>` interfaces for
types with several constructors.
