# 0059. incomplete short updates

## what

- `UpdatesManager` remembers the ids of the users and chats that came with updates,
  differences, channel differences and with results of the home dc that have `users` or `chats`
  (`WithUsers`, `WithChats`, through the result hook); the own user always counts as seen
- an `updateShortMessage` or `updateShortChatMessage` whose sender, chat, forward source or via
  bot was not seen is not emitted: `updates.getDifference` runs instead and brings the message
  with its users and chats. its pts is not applied, so the difference includes it
- the sets are cleared on log out and when one passes 100,000 ids; they are not saved
- tests that started with a short message from an unknown user now send a container first,
  which carries the user

## why

short updates carry ids only. a first message from a new user reached the app without that
user, so neither the app nor `PeerCache` had a name or an access hash to show or answer it

## based on

- https://core.telegram.org/api/updates#recovering-gaps ("incomplete update: the client is
  missing data about a chat/user from one of the shortened constructors, such as
  updateShortChatMessage", which needs `updates.getDifference`)
- https://core.telegram.org/constructor/updateShortMessage

## verification

- before the fix, `./gradlew :ktproto-client:test --tests '*UpdatesManagerTest'`: 17 tests,
  1 failed, `aShortMessageFromAnUnknownUserIsFetchedWithTheUser`: `expected: <[8]> but was: <[]>`
  (the batch had no users)
- after: `./gradlew :ktproto-client:test`: 77 tests, 0 failures
- `./gradlew :ktproto-client:test --tests '*UpdatesManagerTest' --rerun` three times: 17 tests,
  0 failures each time (18.7 s, 18.5 s, 18.5 s)

## left

- peers the app learned elsewhere and that never passed the result hook (another dc, a peer
  file restored by `PeerCache`) cost one difference for their first short message
