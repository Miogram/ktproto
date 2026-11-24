# 0205. a gap waits 1 s before the difference

## what

- `UpdatesManager`'s default `gapTimeoutMillis` is 1000 (was 500): an update ahead of its box, or a container ahead of
  the seq, waits a second for the missing ones before `updates.getDifference` or `updates.getChannelDifference` fills the
  gap. the tests that pass their own wait (300 ms, 200 ms in the secret chat harness) are unchanged
- kdoc, `docs/ARCHITECTURE.md` and `docs/PROTOCOL.md` say 1 s

## why

the comparison of the update handling with telegram's own apps (owner's report of 24 november 2026, d3, recommendation 7).
the spec suggests "up to 0.5 seconds"; telegram desktop waits 1 s (`kWaitForSkippedTimeout`), android 1.5 s, ios 2 s. on a
server that sends updates out of order the shorter wait costs differences the others avoid; nothing is lost with the longer
one, the timer still fires. 1 s is the shortest of the official clients' waits, so a real gap is filled no later than on
desktop

## based on

- https://core.telegram.org/api/updates (gap wait)
- telegram desktop `data/data_pts_waiter.h` (`kWaitForSkippedTimeout = 1000`)

## verification

failing first (`/tmp/d58-before.log`, build pc): `UpdatesManagerTest.aGapWaitsASecondByDefault` "the gap was filled before a
second ==> expected: <[]> but was: <[2]>"

with the fix: as in journal 0203 (`/tmp/d58-after.log`, `BUILD SUCCESSFUL in 6m 44s`, 289 tests, 0 failures; Miogram, which
takes the default, `:data:ktproto` 339 and eight app classes 47 tests, 0 failures)

## left

- nothing
