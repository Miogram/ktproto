# 0202. an unknown channel named by updateChannelTooLong is a resync, not started at the hint

## what

- `UpdatesManager.channelTooLong`: a channel the manager has no pts of is no longer started at the `pts` of the
  `updateChannelTooLong` and fetched from there. it is queued in `outResyncs` and `flush` emits an
  `UpdateEvent.ChannelResync` for it after the batch it came in (one per channel, without messages). the app reloads the
  dialog and hands its pts on with `rememberChannel`, from which the channel goes on. a known channel is fetched as before;
  a known one without an access hash is passed on to the app as before
- from a difference such an update is no longer passed on in the batch (the resync stands for it); a pushed one still is,
  next to the resync
- `UpdateEvent.ChannelResync` and the class kdoc name the new cause
- `UpdatesManagerTest.channelTooLongFromTheDifferenceStartsAnUnknownChannel` became
  `channelTooLongOfAnUnknownChannelAsksTheAppToReloadIt`

## why

the comparison of the update handling with telegram's own apps (owner's report of 24 november 2026, d6, recommendation 3).
the `pts` of an `updateChannelTooLong` is the channel's current pts on the server: a channel started there gets an empty
difference, and the messages, edits and deletions it missed are skipped without anything telling the app to reload it. the
spec allows a first channel state from the update, but telegram android (`loadUnknownChannel`) and ios (never the hint:
`messages.getPeerDialogs`, a reset) both end up refreshing the dialog. in Miogram it showed for channels forgotten after
`PERSISTENT_TIMESTAMP_INVALID` or a refusal (`forgetChannel`) and for channels beyond the loaded dialog pages

rejected: calling `messages.getPeerDialogs` in the manager and starting the channel at the dialog's pts. the app has to
reload the dialog and its history anyway (its row, unread counts, the messages it missed), and it already hands dialog pts
on with `rememberChannel`; a second fetch in the library would duplicate that and still leave the app's copy stale. a
pushed channel update without a pts here (`updateNewChannelMessage` of a channel just joined) still starts the channel at
its pts: it carries the update itself, nothing before it is owed

## based on

- https://core.telegram.org/api/updates (first channel state, `updateChannelTooLong`)
- telegram android `MessagesController.loadUnknownChannel`; telegram ios `docs/state-sync.md` ("recovery requests": the
  `updateChannelTooLong` pts hint never becomes the poll pts)

## verification

failing first (`/tmp/watch-run.sh 40 /tmp/d34-before.log --continue :ktproto:ktproto-client:test --tests
'…UpdatesManagerTest.channelTooLongOfAnUnknownChannelAsksTheAppToReloadIt' …`, build pc): failed with
"[Batch(UpdateChannelTooLong)] ==> expected: <[400, 500]> but was: <[]>", no resync, and the old code had fetched channel
400 from the hint

with the fix (`/tmp/watch-run.sh 60 /tmp/d34-after.log --continue :ktproto:ktproto-client:test :data:ktproto:testDebugUnitTest
:app:testProdDebugUnitTest --tests 'app.miogram.ConnectionStatusTest' --tests 'app.miogram.DialogsLiveTest' --tests
'app.miogram.LocalDatabaseFlowTest' --tests 'app.miogram.LiveUpdatesTest' --tests 'app.miogram.AccountsFlowTest'`, build
pc): `BUILD SUCCESSFUL in 5m 54s`; `:ktproto:ktproto-client:test` 285 tests, 0 failures; Miogram's `:data:ktproto` 338
and those five app classes (33 tests), 0 failures (its journal 0973)

## left

- a channel resynced this way follows again only once the app called `rememberChannel`; an app that never reloads the
  dialog never follows it, as before for channels without a pts
