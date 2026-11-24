# 0206. repeated differenceTooLong backs off

## what

- `UpdatesManager.difference()` returns whether it got through. after a `differenceTooLong` the pts moves to the answer's
  and `Resync` goes out as before; the first one in a row asks again at once, each next one waits first: 1 s, 2 s, 4 s …
  60 s (`tooLongInRow`, `retryAt`). any other answer (empty, a difference, a slice) ends the row. while it waits the catch up
  is still due (`needDifference`, `catchingUp`), the state with the new pts is saved
- testing: `FakeUpdates.tooLongAnswers` makes the next requests answer `differenceTooLong` whatever their pts,
  `differenceTimes` records when each request came

## why

the comparison of the update handling with telegram's own apps (owner's report of 24 november 2026, d5/d8, recommendation 8):
the difference loop answered every `differenceTooLong` with the next request at once, up to 100 rounds, each a `Resync` that
makes the app reload its dialogs. telegram ios backs repeated resets off 1, 2, 4 … 60 s (`consecutiveResetDelay`,
`AccountStateManager.swift`); a server that keeps answering too long (trouble on its side, a state that cannot catch up)
then costs a request a minute instead of a burst of resets

## based on

- telegram ios `AccountStateManager.swift` (`consecutiveResetDelay`), `docs/state-sync.md`

## verification

failing first (`/tmp/d58-before.log`, build pc): `UpdatesManagerTest.repeatedDifferenceTooLongBacksOff` failed on the
request times "[2044825, 2044870, 2044913, 2044956]" (four requests 45 ms apart)

with the fix: as in journal 0203 (`/tmp/d58-after.log`, `BUILD SUCCESSFUL in 6m 44s`, 289 tests, 0 failures)

## left

- the row lives in the manager: a new process starts it over
