# 0029. fake update boxes

## what

- `FakeUpdates` in `ktproto-testing`, reachable as `FakeCluster.updates`: the server side of the
  update rules for the account of the fake cluster
  - a common box (pts, qts, seq) with an event log, and channels with their own pts and log
  - `message`, `deleteMessages`, `channelMessage` change a box and push the change to every
    connection as `updateShortMessage`, an `updates` container with the next seq, `updateShort`
    or `updates` with the channel in `chats`; `push = false` keeps it on the server, which is how
    tests make gaps. `last` keeps what was (or would have been) pushed, for duplicates
  - `tooLong` pushes `updatesTooLong`, `channelTooLong` pushes `updateChannelTooLong`
  - rpc: `updates.getState`, `updates.getDifference` (`differenceEmpty`, `difference`,
    `differenceSlice` after `sliceSize` events, `differenceTooLong` after `tooLongAfter`),
    `updates.getChannelDifference` (empty, slices with `final`, `channelDifferenceTooLong` with
    the dialog pts, `CHANNEL_INVALID` for a wrong access hash), `messages.sendMessage`
    (`updateShortSentMessage`) and `messages.readHistory` (`messages.affectedMessages`), so rpc
    results that move pts can be tested
  - `differenceRequests` and `channelDifferenceRequests` record what clients asked for

## why

first step of update gap recovery (agents guide, p0 item 1): the client side needs a server that
keeps pts like telegram does before it can be tested offline

## based on

- https://core.telegram.org/api/updates

## verification

- `./gradlew :ktproto-testing:test`: 6 tests, 3 new in `FakeUpdatesTest`

## left

- the client side (`UpdatesManager`) comes next
