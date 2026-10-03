# 0056. invalid channel pts

## what

- `PERSISTENT_TIMESTAMP_INVALID` or `PERSISTENT_TIMESTAMP_EMPTY` from
  `updates.getChannelDifference` resets that channel only: its pts, pending updates and gap
  deadline are dropped and `UpdateEvent.ChannelResync(channelId)` (without messages) is
  emitted; the next update of the channel or `rememberChannel` starts it again. the common box
  and `updates.getState` are not involved
- `FakeUpdates` answers `PERSISTENT_TIMESTAMP_INVALID` to a channel pts the channel never
  reached and counts `updates.getState` requests (`stateRequests`)

## why

the error was handled like one from the common difference: `updates.getState`, then the same
channel difference with the same pts, the same error, and a `Resync` event, in a loop without
any delay until a flood wait. the error names the channel's pts, which `getState` does not
reset

## based on

- https://core.telegram.org/method/updates.getChannelDifference (`PERSISTENT_TIMESTAMP_INVALID`
  for the channel's `pts`)
- https://core.telegram.org/api/updates#fetching-state (the channel state comes from dialogs,
  the full channel or `updateChannelTooLong`, not from `updates.getState`)

## verification

- before the fix, `./gradlew :ktproto-client:test --tests '*UpdatesManagerTest'`: 14 tests,
  1 failed, `anInvalidChannelPtsResetsOnlyThatChannel`: the events within 2 s were
  `[Batch(UpdateChannelTooLong), Resync, Resync, Resync, ...]`
- after: `./gradlew :ktproto-client:test`: 74 tests, 0 failures
- `./gradlew :ktproto-client:test --tests '*UpdatesManagerTest' --rerun` three times: 14 tests,
  0 failures each time (13.6 s, 13.4 s, 14.0 s)

## left

- other channel errors still hold back the channels behind the failing one (next fix)
