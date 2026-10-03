# 0057. channels fail alone

## what

- `UpdatesManager` fetches the channels that are behind one by one, each with its own retry
  time and backoff (1 s doubling to 60 s, or the flood wait). a failing channel moves to the end
  of the queue and the others are fetched in the same round
- the common box (`updates.getState`, `updates.getDifference`) has its own retry time, which
  channel failures no longer set
- channel errors: a 400, 403 or 406 (`CHANNEL_PRIVATE`, `CHANNEL_INVALID`,
  `FROZEN_PARTICIPANT_MISSING`, ...) stops following the channel until its next update or
  `rememberChannel`; `PERSISTENT_TIMESTAMP_INVALID` does the same and emits `ChannelResync`
  (journal 0056); `PERSISTENT_TIMESTAMP_OUTDATED` and other server or network errors retry later
- `FakeUpdates.channelErrors`: an error a channel's difference gets while it is set

## why

the loop always took the first channel behind; any error but four named ones set the shared
retry time, so the same channel was tried again and again while the channels after it were
never fetched, and the common difference waited for the backoff as well

## based on

- https://core.telegram.org/method/updates.getChannelDifference (`PERSISTENT_TIMESTAMP_OUTDATED`:
  replication issues, try again later; the 400 errors of the method)
- https://core.telegram.org/api/errors (400, 403 and 406 are errors of the request)
- https://core.telegram.org/api/updates#recovering-gaps

## verification

- before the fix, `./gradlew :ktproto-client:test --tests '*UpdatesManagerTest'`: 15 tests,
  1 failed, `aFailingChannelDoesNotHoldBackTheOthers`: `TimeoutCancellationException: Timed out
  waiting for 10000 ms` (the post of the healthy channel never came)
- after: `./gradlew :ktproto-client:test`: 75 tests, 0 failures
- `./gradlew :ktproto-client:test --tests '*UpdatesManagerTest' --rerun` three times: 15 tests,
  0 failures each time (15.4 s, 15.0 s, 15.0 s)

## left

- a channel dropped after a client error comes back with its next update, which costs one more
  failing call if the error persists
