# 0058. channel too long from the difference

## what

- `updateChannelTooLong` for a channel without a pts starts it at the update's `pts` with the
  access hash from the `chats` of the same difference or update, and queues
  `updates.getChannelDifference`
- from `updates.getDifference` the update is passed on to the app only when the channel cannot
  be fetched (no pts in the update, no access hash); pushed ones are passed on as before
- `FakeUpdates.channelTooLong(channelId, pts, push = false)` puts the update and the channel into
  the next difference, as telegram does for channels that need catching up

## why

after a login (empty channel list) or for a channel joined on another device, getDifference's
`updateChannelTooLong` was the only sign that the channel had news, and it was dropped: the
channel was not followed, so nothing was fetched and the app never heard of it

## based on

- https://core.telegram.org/api/updates#fetching-state (the initial channel state can be
  received as an `updateChannelTooLong`)
- https://core.telegram.org/api/updates#recovering-gaps (getChannelDifference is triggered by
  the `updateChannelTooLong` updates getDifference returns)
- https://core.telegram.org/constructor/updateChannelTooLong

## verification

- before the fix, `./gradlew :ktproto-client:test --tests '*UpdatesManagerTest'`: 16 tests,
  1 failed, `channelTooLongFromTheDifferenceStartsAnUnknownChannel`: `expected: <[c0, c1, c2]>
  but was: <[]>`
- after: `./gradlew :ktproto-client:test`: 76 tests, 0 failures
- `./gradlew :ktproto-client:test --tests '*UpdatesManagerTest' --rerun` three times: 16 tests,
  0 failures each time (17.9 s, 18.1 s, 17.8 s)

## left

- an update without a pts for an unknown channel still needs the app (dialogs, `rememberChannel`)
