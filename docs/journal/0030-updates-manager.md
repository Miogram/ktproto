# 0030. updates manager

## what

- `UpdatesManager` in `ktproto-client`: one actor coroutine that keeps the account in the update
  sequence
  - inputs: updates pushed by the home dc (`updates()`), results of `invoke` that move pts
    (`Updates`, `messages.affectedMessages`, `affectedHistory`, `affectedFoundMessages`) through a
    new internal result hook of `TelegramClient`, `ClientEvent.UpdatesGap` and
    `AuthorizationChanged`
  - boxes: common pts, qts, seq of `updates`/`updatesCombined`, and one pts per channel.
    `ptsInfo` maps the 30 updates of layer 225 that carry `pts_count` or `qts` to their box
  - per update: apply when `local + count == pts`, drop when lower, buffer when higher; buffered
    updates are applied as soon as the hole closes, otherwise after 0.5 s
    `updates.getDifference` (common, qts, seq) or `updates.getChannelDifference` (channel) fills it
  - differences: slices are repeated, `differenceTooLong` emits `UpdateEvent.Resync`, channel
    differences loop until `final`, `channelDifferenceTooLong` emits `ChannelResync` with the
    newest messages; `PERSISTENT_TIMESTAMP_INVALID` refetches the state and emits `Resync`;
    401 clears the state; flood waits and network errors retry with a backoff up to 60 s
  - catch up on start (saved state), after `new_session_created`, on `updatesTooLong`,
    `updateChannelTooLong` and after 15 minutes without updates
  - output `events`: `Batch` (updates once and in order with their users and chats), `Resync`,
    `ChannelResync`. short messages and difference messages become `updateNewMessage` /
    `updateNewChannelMessage` / `updateNewEncryptedMessage`
- `UpdateState` (pts, qts, date, seq, channel pts and access hashes), `UpdateStateStorage`,
  `InMemoryUpdateStateStorage`, `FileUpdateStateStorage`; saved at most once a second and on
  `close`. `androidUpdateStateStorage` puts it next to the session file
- `AtomicFile` is shared by the session and update state files

## why

agents guide, p0 item 1: the client only emitted `UpdatesGap`; an app that lost its connection
silently missed messages

## based on

- https://core.telegram.org/api/updates
- https://core.telegram.org/constructor/updates.differenceSlice
- https://core.telegram.org/method/updates.getChannelDifference

## verification

- `./gradlew :ktproto-client:test`: 25 tests, 10 new in `UpdatesManagerTest`, stable over two
  more `--rerun`s
- `./gradlew :ktproto-android:testDebugUnitTest :ktproto-testing:test`: 3 and 6 tests
- r8 probe: 76 top-level api classes kept as before, release dex 286,120 bytes

## left

- the proof-of-concept app still reads raw updates; switching it is the next step
- channel polling with the `timeout` of channel differences
