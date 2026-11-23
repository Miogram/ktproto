# 0200. the update state is saved only after the app wrote the updates before it

## what

- `UpdatesManager.addDurableConsumer(consumer)`, called before `start`: the consumer (an app's database writer) gets
  every event (`Batch`, `Resync`, `ChannelResync`) in order and is waited for; `events` gets the event after every durable
  consumer returned
- the actor no longer emits or saves itself. it hands each event and each state to save to one writer coroutine through
  a queue of 1024 (`Write.Deliver`, `Write.Save`, `Write.Clear` for a log out, `Write.Forget` for a new login). the writer
  runs them in order: a state reaches the `UpdateStateStorage` only after the events handed on before it were written by
  every durable consumer. it is the storage's one writer and the only one setting `state`
- `close` saves the last state only when no event is still on its way to a durable consumer; otherwise the storage keeps
  the last state saved and the next start fetches the rest again with `updates.getDifference`
- a durable consumer that throws is logged and stops the saves until `close` (the events still go on, to it and to
  `events`): the next start fetches again from the last state written past what it had. a storage that fails to save or
  clear is logged and keeps what it had; before, a failing save in the actor's loop ended the actor
- `SecretChats.start(updates)` registers itself as a durable consumer instead of collecting `events`: the qts of an
  encrypted message is saved only once its chat's record holds the message (journal 0150 made the record keep it before
  `onEvent`; nothing kept the qts from running ahead of the record). after `close` it takes nothing more

## why

the comparison of the update handling with telegram's own apps (owner's report of 24 november 2026, item d1,
recommendation 1) found that `run()` emitted a batch into a `MutableSharedFlow` with 1024 free slots, which returns
without waiting for any collector, and then saved the state when a second had passed. an app's database writer was just
another collector in its own coroutine. a process killed after the save and before the write (swiped away, out of memory,
a crash) started from the newer pts and never fetched those updates again: new messages, edits, deletions and reads of
chats not loaded again were wrong for good.

telegram android posts `putMessages` and then `saveDiffParams` on one serial storage queue, ios writes the pts in the
same postbox transaction as the messages. the library has no database of its own, so it waits for the app's: a sink whose
return is the acknowledgement, the shape `SecretChats` already takes for its `onEvent` (journal 0150, l12)

rejected:

- an ack object on `Batch` (`applied: CompletableDeferred`) completed by the app: `Resync` is a `data object` and can
  carry none, an app has to remember to complete it on every path, and the manager still has to know which collectors
  count; with a registered sink the return is the ack
- handing the state to the app to write in the same transaction as the batch (the ios model): every app with a database
  would carry the library's storage format and both writes, and an app without one (the default in-memory storage)
  would need another path
- calling the consumers from the actor itself: a slow database would hold up the gap timers, the state checks and the
  difference loop; with the writer in between only a full queue of 1024 holds the actor, as the full events buffer did
  before
- giving `events` the event before the consumers: a screen could then read the database before the row is there; after
  them, what a collector hears is already stored

## based on

- https://core.telegram.org/api/updates (the stored state is where the next `updates.getDifference` starts)
- telegram android `MessagesController.java` (`putMessages` before `saveDiffParams` on `MessagesStorage`'s
  `storageQueue`), telegram ios `docs/state-sync.md` ("the replay": state and data in one postbox transaction)

## verification

failing first, with `addDurableConsumer` as a stub that only collected `events` (today's wiring), from the app tree:
`/tmp/watch-run.sh 60 /tmp/d1-before.log --continue :ktproto:ktproto-client:test --tests '…UpdatesManagerTest.<the three>'
:data:ktproto:testDebugUnitTest --tests 'app.miogram.UpdateStateDurabilityTest'`: `3 tests completed, 3 failed` here (and
Miogram's one failed, its journal 0971)

- `UpdatesManagerTest.aRestartFetchesAgainWhatTheDurableConsumerHadNotWritten`: `expected: <2> but was: <3>`, the state
  saved past the message whose write never ended
- `theEventsReachCollectorsAfterTheDurableConsumerWroteThem`: `expected: <[]> but was: <[one, two]>`, collectors heard both
  before they were written
- `aDurableConsumerThatFailsStopsTheSavesOfThisRun`: `expected: <1> but was: <3>`

with the fix: `/tmp/watch-run.sh 120 /tmp/d1-after.log --continue :ktproto:ktproto-client:test :data:ktproto:testDebugUnitTest
:app:testProdDebugUnitTest --tests …` (mac): `:ktproto:ktproto-client:test` 284 tests, 1 failed:
`aManagerStartedBeforeTheStoredSessionLoadsFollowsTheLogin`, `expected: <[2]> but was: <[2, 3]>`. its manager starts
before `client.connect()`, so the connect's `UpdatesGap` comes while the first `updates.getDifference` (from the saved
pts 2) runs and asks once more from 3 after it; the test compared the whole list right after the message arrived and won
that race only because the actor emitted before it handled the gap. it now checks that the first request is from the
saved state and none from before it. rerun `--tests '…UpdatesManagerTest' --tests 'cn.ellerotta.ktproto.client.secret.*'
--tests '…PeerCacheTest'`: `BUILD SUCCESSFUL in 1m 48s`, 112 tests, 0 failures (`UpdatesManagerTest` 43, `PeerCacheTest`
11, the secret chat classes 58, `SecretChatsLimitsTest.aMessageTheAppDidNotStoreComesAgainAfterARestart` and
`aMessageTheAppFailedOnComesAgainWithTheNextOne` among them). Miogram against this tree: `:data:ktproto` 336 tests and the
app classes `LiveUpdatesTest`, `AccountsFlowTest`, `AccountsTest`, `SecretChatFlowTest`, `OfflineChatBarFlowTest`,
`PushServiceTest` (30 tests), 0 failures. `./gradlew build` and `scripts/check-all.sh` were not run

## left

- an app's consumer that swallows its own database errors (Miogram's `ChatCache` logs and skips a failing write, its
  rule that the cache never breaks what telegram answered) acknowledges a write that did not happen; such a failure is
  not a kill and stays the app's choice
- a durable consumer holds up the events after it: a database stuck for good stops the updates of that client until it
  closes, as the full events buffer did before
