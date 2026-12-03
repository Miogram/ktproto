# 0242. reconnectNow leaves the connection its own wake dialed

## what

- `MtProtoSession.reconnectNow` takes the connections it drops and wakes the connection loop in one step under the
  loop's lock, the open connections first. before, it woke the loop and then looked at the open connections, and the one
  the woken loop had dialed meanwhile was among them
- `FakeServerSessionTest.reconnectNowLeavesTheConnectionItsWakeDialed`: the session on `Dispatchers.Unconfined` runs in
  the thread that wakes it, so reconnectNow's wake has the loop dial and take the next connection before reconnectNow
  goes on, the order a busy machine gave now and then; the connection must stay open and the call queued in the wait
  be answered on it
- `FakeServerSessionTest.reconnectNowSkipsTheBackoff` has no time limit of its own: the backoff is 600 s, ten times the
  test's limit of 60 s, so only reconnectNow can bring the second attempt; the test waits for the session's log of the
  wait (`next connect in 600 s, attempt 2`) instead of 5 s for the state `Disconnected` and 300 ms, hands the call over
  before reconnectNow (`CoroutineStart.UNDISPATCHED`) and waits for its answer without the 5 s
- the test's `openSession` takes a dispatcher

## why

the v0.5.0 release workflow failed on a github runner with two cores in `:ktproto-session:test`: `FakeServerSessionTest >
reconnectNowSkipsTheBackoff() FAILED`, `TimeoutCancellationException: Timed out waiting for 5000 ms` at
`FakeServerSessionTest.kt:472`, 112 tests, 1 failed (journal 0229 saw it once on the loaded build pc in a full build).
line 472 waited for the answer to the call queued during the 60 s backoff, after reconnectNow

the reconnect itself takes milliseconds, also on a loaded machine with two cpus: a throwaway test on the build pc (load
average about 19 on 12 cpus), the test's jvm held to two cpus (`-XX:ActiveProcessorCount=2`), 80 rounds of the test's
steps each with a new key, timed from reconnectNow to the answer:

```
DIAG 80 steps, cpus 2, median 3 ms, p90 7 ms, max 56 ms
```

so neither the backoff's timer against the test's clock nor the fake server's accept loop made it miss 5 s. the
rewritten test found the cause: in the 6th of 15 runs of the class on the build pc another test of reconnectNow failed,
`reconnectNowGivesUpAConnectUnderWay` with `expected: <3> but was: <4>` connects. reconnectNow sent the wake and then
took the open connections (`loopTransports`). the loop, woken on another thread, dialed the next connection, which on
loopback opens in a few milliseconds, and added it to the open ones; a caller held between its two statements that long
found it there and closed it as a connection of the network that went away. in `reconnectNowGivesUpAConnectUnderWay`
the 100 ms wait after a connection closed before any byte came back (`pauseAfterSilence`) brought a fourth connect. in
`reconnectNowSkipsTheBackoff` that wait is `reconnectDelayMillis`, 60 s there, and the call waited with it past the 5 s.
an app's network callback calling reconnectNow could do the same: close the connection its call had just dialed and
leave the session waiting out a backoff after a network change

the snapshot is taken before the wake, and `adopt`, which adds a dialed connection to the open ones, takes the same
lock: a connection taken before reconnectNow is dropped as before; one taken after the wake is either from a dial
already under way, which the loop gives up when it sees the wake (journal 0221), or the one the wake dialed, which stays

the test of the backoff still bounded a reconnect of milliseconds by 5 s to say "not the 60 s backoff": a runner that
stalls the test's jvm that long fails it with the fix too. with a backoff longer than the test may take, the answer can
only come from reconnectNow ending the wait, and the 60 s of `test`, the guard of every test of the class against a
hang, are the only limit left

## based on

- https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines/-dispatchers/-unconfined.html
  (a coroutine resumed on the unconfined dispatcher runs in the resuming thread)

## verification

on the build pc through a ktproto runner that holds only the pc slot (`/tmp/nobounce-gradle.sh` with
`s#/Users/ian/miogram/ktproto/#<worktree>/#g`, its mac lock line deleted and an app worktree for its `cd`), `./gradlew
-p ../ktproto … --rerun`

the rewritten test before the fix of reconnectNow, beside throwaway copies (`ReconnectDemoTest`, not kept) whose second
connect takes 6 s, as on a runner that stalls, and one without reconnectNow:

```
:ktproto-session:test --tests '*ReconnectDemoTest*'
oldTestWithASlowReconnect   FAILED after 5.402 s: TimeoutCancellationException: Timed out waiting for 5000 ms
newTestWithASlowReconnect   passed in 6.138 s
newTestWithoutReconnectNow  FAILED after 60.824 s: TimeoutCancellationException: Timed out waiting for 60000 ms
```

then `:ktproto-session:test --tests '*FakeServerSessionTest*'` 15 times (stopped during the 16th to free the pc slot),
load average 5 to 20 on 12 cpus: 54 tests each, 14 runs green, the 6th failed `reconnectNowGivesUpAConnectUnderWay`
(above); `reconnectNowSkipsTheBackoff` passed in all 15, in 66 to 156 ms

red, the new test on the old reconnectNow (main 27a4c5a with only the test file changed):

```
:ktproto-session:test --tests '*FakeServerSessionTest.reconnectNowLeavesTheConnectionItsWakeDialed'
FakeServerSessionTest > reconnectNowLeavesTheConnectionItsWakeDialed() FAILED
    org.opentest4j.AssertionFailedError: reconnectNow closed the connection its own wake dialed
BUILD FAILED in 43s
```

green, with the fix, load average 12 to 15 on 12 cpus:

```
:ktproto-session:test --rerun
113 tests, 0 failed (FakeServerSessionTest 55, 86.4 s; SessionCloseTest 5; TemporaryKeysTest 10 …)
reconnectNowLeavesTheConnectionItsWakeDialed 0.150 s, reconnectNowSkipsTheBackoff 0.134 s,
reconnectNowGivesUpAConnectUnderWay 0.494 s, reconnectNowReplacesAHalfDeadConnection 0.102 s
```

## left

- `aConnectionThatWorkedIsReplacedWithoutTheBackoff` and `reconnectNowGivesUpAConnectUnderWay` still give their reconnect
  5 s, a reconnect that takes milliseconds; only a runner that stalls that long fails them now
