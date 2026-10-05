# 0093. a periodic updates.getState check

## what

- `UpdatesManager` asks `updates.getState` every `stateCheckMillis` plus a random fifth of it
  (default 300 s plus 0 to 60 s) while logged in, with a known state and the home dc
  `ClientState.Ready`. when the answer's pts, qts or seq is ahead of the local state it runs
  `updates.getDifference`; otherwise nothing else is sent. the answer is only compared, never
  applied: the difference moves the state
- pushes that reached the inbox while the call ran are applied before the comparison, so updates
  in flight do not look like missed ones
- every catch-up (`updates.getState` on start or login, a finished `getDifference`) and every
  check plans the next one; a check that falls while disconnected or while a catch-up is due is
  skipped, the reconnect or the catch-up covers it
- the constructor parameter `stateCheckMillis` replaces `idleTimeoutMillis`; the
  `getDifference` after 15 min without updates is removed
- tests `UpdatesManagerTest.thePeriodicStateCheckCatchesUpWhatWasNotPushed` (`stateCheckMillis`
  1 s, a message the fake does not push is delivered within 3 s, found by `updates.getState`
  and fetched with one `updates.getDifference`) and
  `thePeriodicStateCheckWithNothingMissedSendsOnlyGetState` (500 ms, three `updates.getState`,
  no `updates.getDifference`, the saved state unchanged); the old `idleTimeoutCatchesUp` is
  replaced by the first

## why

an update telegram sent to a connection that died before it arrived is only found when the next
update of the same box shows the gap. the 15 min idle difference ran only when nothing arrived
at all, so on an account with busy supergroups (each its own pts box) a lost private message
waited for the next private message. on https://core.telegram.org/api/updates ("fetching
state") `updates.getState` returns the latest common state (`updates.State`); comparing it with
the local one every few minutes finds such a loss cheaply (five ints) and
asks for the difference only then. taking pts from `getState` would skip the missed updates, so
the local state moves only through updates and differences. the random part keeps clients
started together from asking at the same moment

the removed idle difference is covered: the check runs at least every 6 min regardless of
traffic, more often than the 15 min, and finds the same losses with a smaller call

## based on

- https://core.telegram.org/api/updates (update sequence, pts, qts and seq, recovering gaps,
  `updates.getState`, `updates.getDifference`)
- https://core.telegram.org/method/updates.getState
- https://core.telegram.org/method/updates.getDifference

## verification

- the two tests on the old code (the harness passing the interval as `idleTimeoutMillis`):
  `thePeriodicStateCheckCatchesUpWhatWasNotPushed` failed with
  `AssertionFailedError: found by updates.getState` (the idle difference fetched it without a
  `getState`), `thePeriodicStateCheckWithNothingMissedSendsOnlyGetState` with
  `TimeoutCancellationException: Timed out waiting for 5000 ms` (no `getState` at all)
- after the change,
  `./gradlew --max-workers=2 :ktproto-client:test --tests 'cn.ellerotta.ktproto.client.UpdatesManagerTest' --rerun`
  three times: `26 tests 0 failures 0 errors 0 skipped` each run (34.4 s, 33.8 s, 33.8 s)
- `scripts/check-all.sh --no-integration` (with `GRADLE_OPTS=-Dorg.gradle.workers.max=2`), on
  this change over journal 0092: exit 0, `BUILD SUCCESSFUL in 1m 53s`, `tree shaking: ok`, and

```
TOTAL                                         lines  93.8% (3598/3835)  branches  72.7% (2416/3323)
ktproto-client (test)                         tests   117  skipped   0  failed   0
ktproto-session (test)                        tests    58  skipped   0  failed   0
TOTAL                                         tests   278  skipped   0  failed   0
```

- the app calls `UpdatesManager(client, storage)` with positional arguments only, so the
  renamed parameter does not touch it

## left

- the check reads `ClientState.Ready` of the home dc; while the client has no home session yet
  (no call made) it waits for the next interval, the manager's own catch-up on start makes one
