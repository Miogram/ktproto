# 0046. field interfaces in the generated api

## what

- the tl generator makes every constructor with a required `users:Vector<User>`,
  `chats:Vector<Chat>` or `messages:Vector<Message>` field implement `WithUsers`, `WithChats` or
  `WithMessages` (`cn.ellerotta.ktproto.api.types`); the field becomes `override val`
- the interfaces are generated only when the schema has the element type, so the mtproto schema
  gets none. 104 api constructors implement `WithUsers`, 72 `WithChats`, 13 `WithMessages`;
  optional fields (`flags.0?Vector<User>`) and functions do not
- `FieldInterface` and `KotlinGenerator.DEFAULT_FIELD_INTERFACES` in `build-logic` list them

## why

the peer cache (journal 0047) has to read the users and chats of any rpc result. a `when` over
every result type would keep the whole schema in every app (AGENTS.md hard rule 5); one cast to
an interface keeps only the classes the app decodes anyway

## based on

- https://core.telegram.org/api/peers (users and chats come with the results that mention them)
- [ADR 0002](../decisions/0002-tl-code-generation.md), [ADR 0004](../decisions/0004-tree-shaking-proof.md)

## verification

- `./gradlew -p build-logic test`: `BUILD SUCCESSFUL`, `KotlinGeneratorTest` 8 tests (new:
  `constructorsWithAVectorFieldImplementItsInterface`), `TlParserTest` 7 tests, no failures
- `./gradlew :ktproto-api:build :samples:r8-probe:assembleRelease :samples:r8-probe:assembleDebug`
  then `scripts/tree-shaking-report.py`, before (main at 1c94d49) and after:

| | before | after |
|---|---|---|
| generated api classes (incl. companions) | 5034 | 5037 |
| api classes kept by r8 | 128 | 128 |
| top-level api classes kept | 76 of 2589 | 76 of 2592 |
| release dex | 286,728 bytes | 286,728 bytes |

## left

- nothing for the cache. other repeated fields (`new_messages` of differences) can be added to
  the list when something needs them
