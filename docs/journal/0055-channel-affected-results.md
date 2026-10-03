# 0055. channel affected results

## what

- the internal result hook of `TelegramClient` (`resultListeners`) gets the call along with its
  result; `PeerCache` ignores the call
- `UpdatesManager` puts a `messages.affectedMessages`, `affectedHistory` or
  `affectedFoundMessages` result into the box of the channel the call was made on, found by a
  `when` over the methods that return one for a channel: `channels.deleteMessages`,
  `channels.deleteParticipantHistory`, and `messages.readMentions`, `readReactions`,
  `unpinAllMessages`, `deleteTopicHistory`, `readPollVotes` with a channel peer. every other
  call keeps the common box
- `FakeUpdates` answers `channels.deleteMessages` like the server: the channel's pts moves and
  the result carries it

## why

the result of `channels.deleteMessages` carries the channel's pts, but it was checked against
the common pts: a fake gap and a needless `updates.getDifference` there, or a common pts set to
a channel value, and the channel's own pts stayed behind, so its next update looked like a gap

## based on

- https://core.telegram.org/api/updates#message-related-event-sequences (each channel has its
  own box; private chats and basic groups share the common one)
- https://core.telegram.org/method/channels.deleteMessages
- https://core.telegram.org/constructor/messages.affectedMessages

## verification

- before the fix, `./gradlew :ktproto-client:test --tests '*UpdatesManagerTest'`: 13 tests,
  1 failed, `affectedMessagesOfAChannelMoveTheChannelBox`: `the common box has no gap ==>
  expected: <[]> but was: <[1]>`
- after: `./gradlew :ktproto-client:test`: 73 tests, 0 failures
- `./gradlew :ktproto-client:test --tests '*UpdatesManagerTest' --rerun` three times: 13 tests,
  0 failures each time (11.4 s, 11.5 s, 11.9 s)

## left

- `messages.deleteSavedHistory` with a channel `parent_peer` keeps the common box
