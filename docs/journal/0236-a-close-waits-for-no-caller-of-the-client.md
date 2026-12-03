# 0236. a close waits for no caller of the client

## what

- `TelegramClient`'s lock over its state (the stored session, the open sessions, the per-dc locks) is a monitor
  (`synchronized`) instead of a coroutine `Mutex`. none of the sections under it suspends, the compiler checks that, so
  the lock is held only while its holder runs
- the stored session is loaded under a mutex of its own (`loadLock`): a slow storage holds up the callers that need the
  session, never the lock
- a closing session keeps its bound temporary key with a save that waits for the storage's turn at most
  `CLOSE_SAVE_WAIT_MILLIS` (2 s, `persistWithin`); when another save holds the storage up longer, the key goes unsaved (a
  log line says so) and the next start makes a new one. so `close()` (and `disconnect()`) wait for no connection, no call
  and no save under way for longer than that: what they wait for is the monitor, held only by code that runs
- `TelegramClientTest.aCallHandedTheClientOnAThreadThatRunsNothingHoldsUpNoClose`: a call holds the client while its stored
  session loads, a second call waits for it from a thread that is blocked next, and the close must end within 10 s
- `TelegramClientTest.aCloseEndsWhileAnotherSaveOfTheSessionDoesNot`: a save that never ends holds the storage, and the
  close, which has a temporary key to keep, must end within 10 s

## why

in a full run of miogram's tests on the build pc (miogram 08a2f0458 with the channel messages branch), `MusicOfflineFlowTest`
hung in its `tearDown` at `runBlocking { telegram.close() }` for about 1.5 hours, until its test jvm was killed; the
class passed alone. three jvms running the music tests at once (miogram's `MusicOfflineFlowTest`, `MusicOfflineTest`
and `MusicAccountSwitchTest`, 30 times each per jvm) hung two of the three, each in `MusicOfflineFlowTest`'s `tearDown`.
a watchdog in the app's close took a thread dump and a coroutine dump (the coroutines' debug probes, through
`-javaagent:kotlinx-coroutines-core-jvm-1.11.0.jar`) 30 s into each hung close; both showed the same:

```
"SDK 35 Main Thread" TIMED_WAITING (parking)
    at kotlinx.coroutines.BlockingCoroutine.joinBlocking
    at app.miogram.MusicOfflineFlowTest.tearDown(MusicOfflineFlowTest.kt:103)

Coroutine "coroutine#130571":BlockingCoroutine{Active}, state: SUSPENDED
    at cn.ellerotta.ktproto.client.TelegramClient.close (lock.withLock: waiting for the lock)
    at app.miogram.data.telegram.TelegramClientHolder$release$2.invokeSuspend
Coroutine "coroutine#130575":StandaloneCoroutine{Active}, state: SUSPENDED
    at cn.ellerotta.ktproto.client.TelegramClient.sessionFor (lock.withLock for the key's creation time: waiting for the lock)
    at cn.ellerotta.ktproto.client.TelegramClient.resumed / connect
    at app.miogram.data.telegram.TelegramClientHolder.connect / client
    at app.miogram.data.telegram.ReactionsRepository$cachedList$2 / RequestCache$start$job$1
Coroutine "coroutine#129435": TelegramClient.closeIdleFileSessions (waiting for the lock)
Coroutines "coroutine#130318", "#130320": TelegramClient.sessionFor from Download.part (waiting for the lock)
```

the frames' lines were read from the classes' debug metadata: every one of these coroutines was suspended in the
`lock()` of `lock.withLock`, and no coroutine or thread was inside a section under the lock. so the lock was one waiter's.
kotlinx's `Mutex` is fair: `unlock` hands the lock to the first waiter and resumes it through that waiter's dispatcher,
and the lock stays the waiter's until it runs. the download parts (io pool) and the reaper (default pool) would have run,
and the close's own `runBlocking` loop would have woken; the one that could not run was the read of the app's chat
screen, whose dispatcher is the main thread. the app's close clears its shared reads, and a read cancelled by that clear
is asked again at once in its caller's dispatcher (the main thread, which ran it in place inside the close: it was made
after the close's coroutine and before the close reached the client). it connected the closing client and queued for the
lock while another caller held it for a moment; the lock went to it as that caller let go, its resumption was posted to
the main thread, and the main thread was blocked in `runBlocking` waiting for the close, which waited for the lock behind
it. the second hung jvm showed the same read, waiting for the lock at the key lookup of `sessionFor`. a monitor cannot be
held by a coroutine that is not running, so no caller's dispatcher can hold up a close

the save on close: the same holds for `persistLock`, which a close needed whenever a session had a temporary key the
storage did not have yet; it also waited out any save that did not end. the save is the only wait left in a close, so it
got a bound

a close never waited for a connection or its reader: `MtProtoSession.close` only posts the close to the session's actor,
which closes the connection, and the reader ends on its own (journal 0231); nothing joins it

## based on

- https://github.com/Kotlin/kotlinx.coroutines/blob/master/kotlinx-coroutines-core/common/src/sync/Mutex.kt ("the mutex
  created is fair: lock is granted in first come, first served order"; `lock` resumes "in first-in-first-out order")
- https://github.com/Kotlin/kotlinx.coroutines/blob/master/kotlinx-coroutines-core/jvm/src/debug/internal/AgentPremain.kt
  (`kotlinx-coroutines-core` as `-javaagent` installs the debug probes; `DebugProbesImpl.dumpCoroutines` printed the dumps)

## verification

all on the build pc (12 cpus), through miogram's runner (ktproto as its included build, `-p ../ktproto` for this
repository's own tasks)

red, the two tests on main 57ba37e:

```
./gradlew -p ../ktproto :ktproto-client:test --tests '*TelegramClientTest.aCallHandedTheClientOnAThreadThatRunsNothingHoldsUpNoClose' \
  --tests '*TelegramClientTest.aCloseEndsWhileAnotherSaveOfTheSessionDoesNot'
aCloseEndsWhileAnotherSaveOfTheSessionDoesNot() FAILED: the close waited for a save that did not end (11.3 s)
aCallHandedTheClientOnAThreadThatRunsNothingHoldsUpNoClose() FAILED: the close waited for a call whose thread ran nothing (10.0 s)
2 tests completed, 2 failed
```

green, with the fix:

```
./gradlew :ktproto:ktproto-client:test
ktproto-client 328 tests, 0 failed, 0 skipped; the new ones 0.06 s and 2.3 s (the second waits out the 2 s bound)
```

miogram's music tests with the watchdog above in the app's close (a dump at 30 s, the jvm stopped at 120 s), 9 jvms
(3 at a time, a fresh one per suite) each running `MusicOfflineFlowTest`, `MusicOfflineTest` and
`MusicAccountSwitchTest` 10 times:

- on 57ba37e: 7 of the 9 jvms hung, each in `MusicOfflineFlowTest`'s `tearDown` with the close in `TelegramClient.close`'s
  `lock.withLock` and the chat screen's reaction read (`ReactionsRepository.cachedList` through `RequestCache`) waiting
  in `sessionFor` (`BUILD FAILED in 16m 45s`)
- with the fix: 270 tests of each class, 0 failed, no close over 30 s (`BUILD SUCCESSFUL in 8m 13s`)

miogram's suites with the fix and the watchdog, in their usual order and forks:

```
./gradlew --continue :app:testProdDebugUnitTest :data:ktproto:testDebugUnitTest
:data:ktproto 493 tests, 0 failed
:app 1256 tests completed, 1 failed, 4 skipped; no close over 30 s
```

the one failure, `SilentRefreshFlowTest.sharedMediaShowsItsIndicatorOnlyTheFirstTime`, timed out waiting for the
profile's media tab in the middle of the test, not in a close; alone with `MusicOfflineFlowTest` right after, both passed
(4 and 3 tests)

```
./gradlew -p ../ktproto build --continue
BUILD SUCCESSFUL in 10m 25s
ktproto-client 328, ktproto-session 112, ktproto-crypto 45, ktproto-core 36, ktproto-transport 33, ktproto-api 24,
docs-samples 17, ktproto-testing 12, ktproto-mtproto 10, ktproto-android 9, ktproto-secret 7: none failed or skipped;
animalsnifferMain of every jvm module passed
```

## left

- found while reading the code, not tested and not changed here: `connect()` does not refuse a closed client. it sets
  the state to connecting, after which the closed check in `sessionFor` passes and a session can open on the closed
  client, its main session claimed for the process (the way of journal 0228, by `connect()` instead of a call). miogram
  can get there: its reads asked again during its close call `connect()` of the closing client when it is offline.
  fixed in journal 0237
