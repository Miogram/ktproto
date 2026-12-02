# 0231. a session closed before its reader ran still reads the connection

## what

- `MtProtoSession.startReading` starts the coroutine that reads a connection with `CoroutineStart.ATOMIC`: it runs even
  when the session closes before it was dispatched, so the connection's end is read, the connection closed by its reader
  and handed back (`release`) like any other, and the end reported (to a closed actor: dropped)
- `SessionCloseTest.aConnectionWhoseReaderHadNotStartedWhenTheSessionClosedIsStillReadToItsEnd`: one thread runs the
  session and is held from inside the connect until the test has closed the session, so the close is taken before the
  reader can run
- `FakeServerSessionTest.aCallTheServerDidNotConfirmIsResentAfterReconnect` waits up to 5 s for the fake server's
  `duplicate request, cached answer` instead of looking for it as soon as the call returned

## why

`SessionCloseTest.closeWhileTheLoopReportsItsDroppedConnectionLetsNothingEscape` failed in 4 of 5 runs on the loaded
build pc on a2bbac6 and passed on the mac. it was not the test's time budget: with each iteration timed and the
connection's state printed when its read did not end within 5 s,

```
DIAG step 27: closed=true readStarted=false after 5004 ms
DIAG 599 steps, median 793 us, p99 2971 us, max 15480 us, cpus 12
```

the other 599 iterations took under 16 ms; in the one that hung the session had closed the connection, but nothing ever
read it. since journal 0224 the loop reads each connection in a coroutine of its own (`scope.async`), started after the
`Connected` event; a close the actor took before that coroutine was dispatched cancelled the scope, and a coroutine
cancelled before it starts never runs. the connection was closed all the same by the shutdown (it is one of
`loopTransports`), so nothing leaked in the session, but its reader's `finally` (`release`) and the report of the end
never ran, and the test, which waits for the read to fail, waited out its 5 s. under load the dispatch comes late more
often. before 0224 the loop read the connection itself, already running, so a close found the read under way

no wait on an answer timer or a reconnect backoff was involved: the hung iteration had no call out and its connection
never failed

`FakeServerSessionTest.aCallTheServerDidNotConfirmIsResentAfterReconnect` failed once in a session suite run on the
build pc: the server had not logged `duplicate request, cached answer` when the test looked. that is older than this
change. since journal 0224 the fake server keeps the answer of the connection it drops (`dropFirstAnswer`) for the
session and sends it on the next connection as soon as the session's first message arrives there, before it reads that
message, and the client's copy of the call, sent again under its msg_id, is in that very message. the held answer
completes the call, and the test looked for the server's log of the copy while the server could still be on its way
to it; on a loaded machine its thread is descheduled in between now and then. the reader's start mode matters only to a
session that closed, and this test closes none

## based on

- https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines/-coroutine-start/-a-t-o-m-i-c.html
  (a delicate api, opted in at the one call)

## verification

on the build pc, under its normal load (load average 16 to 20 on 12 cpus during the runs after the rebase), through a
ktproto-only runner:

red, the new test and timing in the old one, on main 2bab07c:

```
./gradlew -p ../ktproto :ktproto-session:test --tests '*SessionCloseTest*' --rerun
aConnectionWhoseReaderHadNotStartedWhenTheSessionClosedIsStillReadToItsEnd FAILED: the connection's reader never ran
closeWhileTheLoopReportsItsDroppedConnectionLetsNothingEscape FAILED (step 27 above)
```

green with the fix, `SessionCloseTest` 5 runs: the 600-step test passed in all 5 (0.7 to 3.1 s); the new test failed in
the 5th, when the close was taken before the loop had even started the reader (a race of the test thread with the rest
of the connect on the session's thread). it now signals from the held task, which orders the loop's continuation ahead
of the close. `ktproto-session` once: 112 tests, 1 failed,
`FakeServerSessionTest.aCallTheServerDidNotConfirmIsResentAfterReconnect` (expects the server's "duplicate request,
cached answer"; looked into below)

the reordered test, red again on 2bab07c with only the test added: it failed with "the connection's reader never ran"
(5.0 s), and the 600-step test timed out at 5 s in the same run

after the rebase onto f573ab0, `SessionCloseTest` 10 runs (`--rerun` each): all 5 tests passed in all 10; the new test
took 6 to 18 ms, the 600-step test 0.7 to 1.7 s

`aCallTheServerDidNotConfirmIsResentAfterReconnect` as it was, alone, 5 runs each: 5 passed on 2bab07c and 5 on the
branch before the rebase (55ebf5c). with the fake server held 300 ms after it sent the held answers (a change not
kept), on 55ebf5c, the old test beside a copy that waits for the log:

```
./gradlew -p ../ktproto :ktproto-session:test --tests '*FakeServerSessionTest.aCallTheServerDidNotConfirmIsResentAfterReconnect*' --rerun
aCallTheServerDidNotConfirmIsResentAfterReconnect FAILED (FakeServerSessionTest.kt:294, the log of the copy missing)
aCallTheServerDidNotConfirmIsResentAfterReconnectWaiting passed (0.58 s)
```

the waiting test, after the rebase onto f573ab0, alone: 5 runs, 5 passed

the suites once, after the rebase:

```
./gradlew -p ../ktproto :ktproto-session:test --rerun :ktproto-client:test --rerun :ktproto-transport:test --rerun --continue
BUILD SUCCESSFUL in 10m 39s
ktproto-session 112 tests, ktproto-client 326, ktproto-transport 33; none failed or skipped
```

## left

nothing
