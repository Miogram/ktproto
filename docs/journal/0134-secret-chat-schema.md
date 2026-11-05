# 0134. the end-to-end schema, generated into its own module

## what

- `schema/secret.tl`: the schema of secret chat contents from https://core.telegram.org/schema/end-to-end,
  downloaded by `scripts/update-schema.py` with the other two. the page lists constructors under the
  layer that added or changed them (`===8===` to `===144===`); the script flattens it to one file:
  the newest form of a constructor keeps its name, older forms get the layer they come from appended
  (`decryptedMessage8`, `decryptedMessage17`, `decryptedMessage45`, `decryptedMessageMediaDocument45`
  with its 32-bit size, `documentAttributeAudio23` and so on, as tdlib's `secret_api.tl` names them),
  so messages of older clients still decode. only constructors reachable from `decryptedMessageLayer`
  stay: the page also carries the json and group call types of layer 216, which are not secret chat
  contents. the header records the source and `// LAYER 144`, the newest layer that changed a kept
  constructor, the layer tdlib speaks too (`SecretChatLayer::Current`)
- `ktproto-secret`: a new module that applies `ktproto.tl-schema` to `schema/secret.tl` with the
  base package `cn.ellerotta.ktproto.secret`, so `messageEntityBold`, `sendMessageTypingAction` and
  the other names it shares with the api schema do not clash: 81 constructors, 0 skipped,
  `cn.ellerotta.ktproto.secret.LAYER = 144`. like every generated module it has no registry, so an
  app without secret chats keeps none of it
- the generator hides `key`, `iv` and `random_bytes` in `toString` when they are bytes: the file
  keys and ivs of secret media; the api's `key:string` fields (language pack keys, privacy keys)
  stay visible
- `scripts/tree-shaking-report.py` also counts kept secret schema classes and checks that the r8
  probe keeps none

## why

secret chats (contract of the Miogram secret chat work, step 1): the contents of encrypted messages
are tl objects of their own schema, not of the api schema

## based on

- https://core.telegram.org/schema/end-to-end
- https://core.telegram.org/api/end-to-end
- tdlib `td/generate/scheme/secret_api.tl` and `td/telegram/SecretChatLayer.h` (cross-check of the
  names of old constructors and of layer 144 as the current one)

## verification

```
scripts/update-schema.py --source-file schema/source.txt
api.tl: layer 229, 3137 lines from https://raw.githubusercontent.com/TGScheme/Schema/fc7c7cc0d15461fa70263a4f539a6037a15231d5/main_api.tl
mtproto.tl: 83 lines from https://core.telegram.org/schema/mtproto
secret.tl: layer 144, 85 lines from https://core.telegram.org/schema/end-to-end
(git status: api.tl and mtproto.tl unchanged)

./gradlew :build-logic:test :ktproto-secret:test :ktproto-api:test --tests '*HiddenFieldsTest*'
BUILD SUCCESSFUL in 1m 29s
build-logic tests 21 failed 0, ktproto-secret 6/0, ktproto-api (HiddenFieldsTest) 4/0
ktproto-secret/build/reports/tl/tl-generation.txt: constructors generated: 81 of 82, skipped: (none)
```

`GeneratedRoundTripTest` round trips a minimal and a full sample of every secret constructor;
`SecretSchemaTest` checks the bytes of `decryptedMessageActionNotifyLayer` and the head of a
`decryptedMessageLayer` with a `decryptedMessage` (flags of `silent` and `entities`), that the layer
8 and 17 service constructors still decode and that file keys never reach `toString`;
`KotlinGeneratorTest.fileKeysOfSecretMediaAreHiddenButNamedKeysAreNot`

## left

- the client side of secret chats follows in the next steps
