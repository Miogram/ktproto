# 0269. no state past what was handed on, own deletes as updates, every lost pts said

## what

- `UpdatesManager.save()` hands on what the actor applied and did not hand on yet (`flush()`) before it queues the state,
  so a `Write.Save` never goes into the writer's queue ahead of the `Write.Deliver` of the updates it covers. before, the
  catch up's last answer (a final `updates.difference`) put its updates into `outUpdates`, `commonWork()` saved, and only
  `run()` flushed after: the writer stored the final pts while a durable consumer had not written that answer's messages
  yet. the other callers (the periodic save, the save after `updates.getState`) go through the same `save()`; `snapshot()`
  is read only there and in `close()`
- `close()` saves only when everything the state covers was handed on (`handedOn()`: no event in the writer's queue, no
  update, `Resync` or `ChannelResync` waiting in the actor). a cancel between applying and handing on (the periodic state
  check applies the pushes that came meanwhile, then a channel difference runs before the loop flushes) saved the state of
  updates no consumer ever saw
- the `messages.affectedMessages` answer to `messages.deleteMessages` becomes `updateDeleteMessages(ids, pts, pts_count)`,
  to `channels.deleteMessages` `updateDeleteChannelMessages(channel, ids, pts, pts_count)` (`deletedMessages`), with the
  request's ids and the answer's pts and pts_count, 0 included. it goes in through the result path like the
  `updateShortSentMessage` of journal 0219 and is checked in its box like a push: a duplicate is dropped, after a gap it
  waits, it drains what waited behind it, and it is delivered once, before a save that covers it
- every loss of a channel's pts goes out as one `ChannelResync` through `outResyncs`, after the batch it came with:
  `forgetChannel` (a refused pts and now also a refused channel, 400, 403, 406), the eviction of the oldest channel past
  `MAX_CHANNELS` (the channels map calls `lost` from `removeEldestEntry`), and a gap of a channel without an access hash:
  `channelDifference` dropped its pending updates and returned, now it forgets the channel, so the next post with the
  channel starts it again and the dialog the app reloads gives `rememberChannel` its pts. `lost` also clears what waited
  for the channel (pending updates, deadlines, its place behind, its poll), so no later difference finds a channel without
  a pts with updates dropped silently. `forgetChannel` says nothing for a channel it no longer has: one event per loss
- `caughtUp: StateFlow<Boolean>`: true once this run fetched the account's difference (or the state of a lost one,
  `caughtUpOnce`) and while no account-wide catch up is due or running; it goes false before `catchingUp` goes true and
  true after `catchingUp` went false. the app takes a stored piece of history for the newest only when the manager
  caught up and the channel is not in `channelsCatchingUp`; `catchingUp` false alone also holds before the first
  catch up started
- `updatePtsChanged` sets `outResync`: a `Resync` goes out after the batch it came in, before the `updates.getState` that
  replaces the state and the save of it. the refused common pts (`PERSISTENT_TIMESTAMP_INVALID`) and
  `updates.differenceTooLong` go through the same flag

## why

the app now keeps pieces of a chat's history as going on with the updates, also across restarts, and writes every
event in one transaction before the state is saved (its durable consumer). three things broke that promise:

- the state of the last difference could reach the storage before its messages reached the database: a process killed
  then resumed past rows never written
- an own delete moved only the pts. telegram sends the session that deleted nothing else, so the database kept the
  messages until the chat was loaded again
- a channel whose pts the manager let go of without a word was still taken as going on by the app, which then showed a
  history with a hole and no reason to ask telegram again. after `updatePtsChanged` the same held for every chat

## based on

- https://core.telegram.org/api/updates (boxes, gaps, `updatePtsChanged`, `updateChannelTooLong`)
- https://core.telegram.org/method/messages.deleteMessages, https://core.telegram.org/method/channels.deleteMessages,
  https://core.telegram.org/constructor/messages.affectedMessages
- https://core.telegram.org/constructor/updatePtsChanged

## semantics an app can rely on

- a state reaches `UpdateStateStorage` only after every durable consumer returned for every event that state covers;
  `close` saves nothing while one is not handed on
- own deletes: `updateDeleteMessages.messages` / `updateDeleteChannelMessages.messages` are the request's ids, `pts` and
  `pts_count` the answer's; delivered once, in the box's pts order; with pts_count 0 delivered when the box is at that pts
  (the messages were already gone), dropped as applied when the box is past it
- `Resync`: after `updates.differenceTooLong`, a refused common pts, and `updatePtsChanged`; always before the state that
  skips the gap is saved
- `ChannelResync(id)` with no messages: once for each loss of the channel's pts (refused pts or channel, a gap without an
  access hash, eviction past 10 000), and for `updateChannelTooLong` of a channel without a pts; with the newest messages
  for `updates.channelDifferenceTooLong`. it comes after the batch it was found in and before any save without the
  channel. the manager takes the channel up again at the pts of the next update that names it or from `rememberChannel`

## verification

failing first: the new and changed tests on a copy of this change with `UpdatesManager.kt` as before it
(`/tmp/ktp-red`), on the build pc:

```
/tmp/standalone-gradle.sh /tmp/ktp-red :ktproto-client:test --continue \
  --tests '*UpdatesManagerTest.aFinalDifferenceIsSavedOnlyAfterTheDurableConsumerWroteIt' \
  --tests '*UpdatesManagerTest.aCloseBetweenApplyingAndHandingOnKeepsTheSavedState' \
  --tests '*UpdatesManagerTest.anOwnDeleteReachesTheDurableConsumerOnceInPtsOrder' \
  --tests '*UpdatesManagerTest.affectedMessagesOfAChannelMoveTheChannelBox' \
  --tests '*UpdatesManagerTest.aChannelTelegramRefusesIsOneChannelResync' \
  --tests '*UpdatesManagerTest.aGapOfAChannelWithoutAnAccessHashIsOneChannelResync' \
  --tests '*UpdatesManagerTest.theStateKeepsTenThousandChannelsAtMost' \
  --tests '*UpdatesManagerTest.ptsChangedFetchesTheState'
UpdatesManagerTest > theStateKeepsTenThousandChannelsAtMost() FAILED
    org.opentest4j.AssertionFailedError: expected: <[1000]> but was: <[]>
UpdatesManagerTest > anOwnDeleteReachesTheDurableConsumerOnceInPtsOrder() FAILED
        at ...anOwnDeleteReachesTheDurableConsumerOnceInPtsOrder$1$1$1$next$2.invokeSuspend(UpdatesManagerTest.kt:1067)
UpdatesManagerTest > aChannelTelegramRefusesIsOneChannelResync() FAILED
        at ...UpdatesManagerTest$Harness$next$2.invokeSuspend(UpdatesManagerTest.kt:103)
UpdatesManagerTest > aCloseBetweenApplyingAndHandingOnKeepsTheSavedState() FAILED
    org.opentest4j.AssertionFailedError: expected: <1> but was: <2>
UpdatesManagerTest > ptsChangedFetchesTheState() FAILED
    org.opentest4j.AssertionFailedError: [Batch(UpdateNewMessage)] ==> expected: <1> but was: <0>
UpdatesManagerTest > aGapOfAChannelWithoutAnAccessHashIsOneChannelResync() FAILED
        at ...UpdatesManagerTest$Harness$next$2.invokeSuspend(UpdatesManagerTest.kt:103)
UpdatesManagerTest > aFinalDifferenceIsSavedOnlyAfterTheDurableConsumerWroteIt() FAILED
    org.opentest4j.AssertionFailedError: expected: <2> but was: <3>
UpdatesManagerTest > affectedMessagesOfAChannelMoveTheChannelBox() FAILED
        at ...UpdatesManagerTest$Harness$next$2.invokeSuspend(UpdatesManagerTest.kt:103)
8 tests completed, 8 failed
```

(the frames at `next` are the 10 s waits for an event that never came: the first own delete, a `ChannelResync`, the
channel's delete)

this change:

```
/tmp/standalone-gradle.sh /Users/ian/miogram/wt/ktp-cache :ktproto-client:test --tests '*UpdatesManagerTest*'
BUILD SUCCESSFUL in 2m 24s
UpdatesManagerTest: tests="56" skipped="0" failures="0" errors="0"
```

with `caughtUp` (and its assertions in `theCommonDifferenceIsCatchingUpUntilItEnds` and the ended login tests), the same
command again:

```
BUILD SUCCESSFUL in 1m 32s
UpdatesManagerTest: tests="56" skipped="0" failures="0" errors="0"
```

## left

- an app that answers `ChannelResync` by reloading the dialog and `rememberChannel` would, with more than 10 000
  channels, evict another channel each time; accounts join 500 (1000 with premium), so it does not loop in practice
- parallel catch up of boxes is not part of this change
