# 0203. updates.getDifference with a pts_total_limit the app picks

## what

- `UpdatesManager(ptsTotalLimit: (firstCatchUp: Boolean) -> Int? = { null })`: every `updates.getDifference` asks it for
  its `pts_total_limit`. `firstCatchUp` is true until the catch up after the start got through (the difference from a
  saved state, its slices included, or the `updates.getState` of a start without one), false after. null sends none,
  telegram's own slices, as before
- testing: `FakeUpdates.differenceTotalLimits` records each request's limit, and the fake answers `differenceTooLong` when
  the client is further behind than the limit (https://core.telegram.org/method/updates.getDifference), as telegram does

## why

the comparison of the update handling with telegram's own apps (owner's report of 24 november 2026, d4, recommendation 5):
the manager sent `updates.getDifference(pts, date, qts)` only. telegram android sends `pts_total_limit` 5000 on wifi and
1000 otherwise on the first sync after a start (`MessagesController.getDifference`), ios the app config's
`pts_total_limit` (default 10000, `DifferencePolicy.swift`). a limit tells the server to answer `differenceTooLong` rather
than a long list of slices after a long time offline: the app reloads its dialogs instead of downloading every change on
mobile data. the network and the app config are the app's to know, so the library asks a function; Miogram passes
the app config's value, else android's numbers (its journal 0974)

## based on

- https://core.telegram.org/method/updates.getDifference (`pts_total_limit`)
- telegram android `MessagesController.getDifference`; telegram ios `Sync/DifferencePolicy.swift`

## verification

failing first, the new parameter in place but unused (`/tmp/watch-run.sh 40 /tmp/d58-before.log --continue
:ktproto:ktproto-client:test --tests '…UpdatesManagerTest.theFirstCatchUpAfterAStartAsksForAPtsTotalLimit' …`, build pc):
"expected: <[1000, null]> but was: <[null, null]>"

with the fix (`/tmp/watch-run.sh 60 /tmp/d58-after.log --continue :ktproto:ktproto-client:test :data:ktproto:testDebugUnitTest
:app:testProdDebugUnitTest --tests …`, build pc, with journals 0204 to 0206): `BUILD SUCCESSFUL in 6m 44s`;
`:ktproto:ktproto-client:test` 289 tests, 0 failures (`UpdatesManagerTest` 47); Miogram's `:data:ktproto` 339 and eight
app classes (47 tests), 0 failures

## left

- the limit is the app's guess; a reset it causes costs a reload of the loaded dialogs (journals 0202, Miogram 0973)
