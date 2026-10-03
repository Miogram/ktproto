# 0060. pts changed

## what

- `updatePtsChanged`, pushed or in a difference, makes `UpdatesManager` fetch the state with
  `updates.getState`; waiting common updates and their gap deadline are dropped. the update is
  not passed on to the app
- `FakeUpdates.ptsChanged(by)` moves the common pts and pushes `updatePtsChanged`

## why

the update was handed to the app and nothing else happened: with a moved common pts the next
common update looked like a gap (a needless `updates.getDifference`) or, after a drop, like a
duplicate and was ignored

## based on

- https://core.telegram.org/constructor/updatePtsChanged ("common message box sequence PTS has
  changed, state has to be refetched using updates.getState")

## verification

- before the fix, `./gradlew :ktproto-client:test --tests '*UpdatesManagerTest.ptsChangedFetchesTheState'`
  (the old `UpdatesManager.kt` stashed): 1 test, 1 failed, `TimeoutCancellationException: Timed
  out waiting for 5000 ms` (the state never reached the new pts)
- after: `./gradlew :ktproto-client:test`: 78 tests, 0 failures
- `./gradlew :ktproto-client:test --tests '*UpdatesManagerTest' --rerun` three times: 18 tests,
  0 failures each time (18.8 s, 18.9 s, 18.7 s)

## left

- nothing known
