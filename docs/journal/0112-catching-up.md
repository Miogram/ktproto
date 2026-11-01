# 0112. whether the account is catching up

## what

- `UpdatesManager.catchingUp: StateFlow<Boolean>`: true while the common box catches up, that is
  `updates.getDifference` (all its slices) or the `updates.getState` of a lost state, and while a
  failed one waits for its retry; false once the account is in sync again, after a log out and
  after `close`. channel differences (gaps, `updateChannelTooLong`, polls of open channels) and
  the periodic `updates.getState` check never set it
- `FakeUpdates.differenceDelayMillis`: each `updates.getDifference` answer waits that long
- tests: `UpdatesManagerTest.theCommonDifferenceIsCatchingUpUntilItEnds` (a reconnect with a
  missed message and a 1 s difference: true, the message, false, one request) and
  `channelDifferencesAndStateChecksAreNotCatchingUp` (every answer 300 ms late, an open channel
  polled, a channel gap filled, two periodic checks: the flow only ever held false, no common
  difference)

## why

the app said "Updating…" whenever its chats list reloaded, which a tester saw all the time on a
good connection (app journal 0418). telegram's own clients say it while `updates.getDifference`
runs, which the manager kept to itself. the app now shows it from this flow, after a short delay

## verification

```
./gradlew :ktproto-client:test --tests '*UpdatesManagerTest'
UpdatesManagerTest tests="32" skipped="0" failures="0" errors="0"
```
