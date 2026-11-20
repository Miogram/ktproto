# 0197. the channels catching up, as a flow

## what

- `UpdatesManager.channelsCatchingUp: StateFlow<Set<Long>>`: the channels whose
  `updates.getChannelDifference` fetches what they missed, waiting for its turn or running:
  - a gap: `updateChannelTooLong` (pushed or in a difference) and a pts hole still open after
    `gapTimeoutMillis`
  - an open channel's first poll: when it becomes pollable after `openChannel` (pts and access
    hash known, among the first 10 open) and after a reconnect (`Input.Gap`, which polls the open
    channels right away)
- a channel leaves the set when its difference gets through (or there is nothing to ask, without a
  known pts or access hash), when it is forgotten (refused, `PERSISTENT_TIMESTAMP_INVALID`), and
  when a first poll that has not started yet is dropped (`closeChannel`, pushed out of the first
  10). a difference that failed keeps the channel in the set until its retry gets through. a log
  out, a new login and `close` empty it
- the later polls of an open channel (every second, or after telegram's `timeout`) never enter it
- `ktproto-testing`: `FakeUpdates.channelDifferenceDelayMillis`, how long each
  `updates.getChannelDifference` answer waits, for a slow channel catch up (the app's tests)

## why

the app (miogram journal 0865) says "Updating…" in a chat whose channel catches up and in the
chats list while several channels do. `catchingUp` (journal 0112) is the account-wide catch up
only, and must stay so: an open channel's polls run every second and would make a slow link say
"updating" all the time. what a chat needs is the difference that brings what it missed: the
first one as it opens and the one after a gap

## verification

```
./gradlew :ktproto-client:test --tests '*UpdatesManagerTest'
UpdatesManagerTest tests="39" skipped="0" failures="0" errors="0"
```

- `anOpenChannelsFirstPollAndAChannelGapCatchUpItsLaterPollsDoNot`: every answer 300 ms late; the
  set goes `{}`, `{200}`, `{}` over the first poll of the opened channel, stays `{}` over the three
  polls after it, and goes `{200}`, `{}` again over the difference of a gap in the channel once it
  is closed; `catchingUp` stays false
- `channelDifferencesAndStateChecksAreNotCatchingUp` unchanged
