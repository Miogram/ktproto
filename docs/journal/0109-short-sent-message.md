# 0109. a sent text reaches the updates

## what

- `UpdatesManager` turns the `updateShortSentMessage` answer of `messages.sendMessage` into the
  `updateNewMessage` of the message the request describes, with the answer's pts: id, date,
  media, ttl and entities from the answer (the request's entities when the answer has none, a
  mention by input user as a mention by user id), chat, text, reply header (message, top message,
  peer, quote), silent, noforwards, invert media and effect from the request, the logged in user
  as sender, `out` set (`sentMessage`, built in the result listener before the actor sees it). a
  send to a channel answers `updates`, a short answer for one keeps moving the common pts only
- `FakeUpdates.sent(message)`: an own message another fake's send answers takes the next common
  pts and is listed by `updates.getDifference`, so app fakes can answer `messages.sendMedia` and
  the like with the right pts
- tests: `UpdatesManagerTest.aShortSentMessageIsDeliveredAsTheMessageOfItsRequest` (one batch
  with the message, no difference, a catch-up after `updatesTooLong` does not repeat it),
  `aSentMessageNamesItsChatAndMentionsFromTheRequest` (saved messages, a basic group, a channel
  left alone, mentions, the server's entities first), `rpcResultsMoveTheStateWithoutAGap` now
  expects the sent text before the reply; `FakeUpdatesTest.aSentMessageTakesTheNextPtsAndIsInTheDifference`

## why

a text sent from the app did not show in its chats list (preview, date, order) until the list was
loaded again. telegram answers `messages.sendMessage` in a private chat or a basic group with
`updateShortSentMessage` and sends this session nothing else about the message; the manager only
moved its pts with it. the message never reached `events`, and since its pts was taken, a later
difference did not bring it either. the other sends answer `updates` with the message and were
already delivered

## based on

- https://core.telegram.org/api/updates: "the updateShortMessage, updateShortSentMessage and
  updateShortChatMessage constructors ... should be transformed to updateShort upon receipt";
  `updateMessageID` "is emitted by all methods that take a random_id and generate a Message"
- https://core.telegram.org/constructor/updateShortSentMessage: "shortened constructor containing
  info on one outgoing message to a contact (the destination chat has to be extracted from the
  method call that returned this object)"; https://core.telegram.org/method/messages.sendMessage

## verification

```
scripts/check-all.sh --no-integration
BUILD SUCCESSFUL in 2m 33s
tree shaking: ok (build/reports/tree-shaking.md)
TOTAL                                         lines  94.0% (3770/4010)  branches  73.1% (2569/3513)
ktproto-client (test)                         tests   132  skipped   0  failed   0
ktproto-testing (test)                        tests    12  skipped   0  failed   0
TOTAL                                         tests   303  skipped   1  failed   0
```

## left

nothing in the library; the app's fake answers its sends with these pts (app journal 0343)
