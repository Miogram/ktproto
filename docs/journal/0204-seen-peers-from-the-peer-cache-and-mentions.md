# 0204. a short message from a peer the cache keeps is complete after a cold start; an unknown mention is not

## what

- `PeerCache.start()` with an `UpdatesManager` hands it `knows` (`UpdatesManager.knownPeer`, internal): a user or channel
  kept with its full access hash and not only from min constructors. `close` takes it back
- `UpdatesManager.seen` counts such a peer as seen besides the users and chats that came with updates and results in this
  run, so the first short message of a contact after a start is applied as it is
- `UpdatesManager.short` also checks the users a message mentions by name (`messageEntityMentionName`): one nobody saw makes
  the short message incomplete, fetched with `updates.getDifference` with its users
- testing: `FakeUpdates.message(entities = …)` puts entities on the message and the `updateShortMessage`

## why

the comparison of the update handling with telegram's own apps (owner's report of 24 november 2026, d7, recommendation 6).
the seen sets started empty with every process, so after a cold start every contact's first `updateShortMessage` cost a
`updates.getDifference`, although the peer cache had the user on disk with its access hash. telegram android applies a
short message only if the sender, the forward source, the via bot and every `messageEntityMentionName` user are known and
not min (`MessagesController`, `missingData`); without the mention check a mention could render without its user

the cache registers itself so an app that already starts its `PeerCache` with the manager (the documented way) gets it with
no change; a constructor parameter on the manager was rejected because the cache is made after the manager it follows

## based on

- https://core.telegram.org/api/updates#recovering-gaps, https://core.telegram.org/api/min
- telegram android `MessagesController.processUpdates` (the short message checks, `missingData`)

## verification

failing first (`/tmp/d58-before.log`, build pc): `UpdatesManagerTest.aKnownUsersShortMessageAfterAColdStartIsCompleteAndAnUnknownMentionIsNot`
"a getDifference for a user the peer cache knows ==> expected: <1> but was: <2>"

with the fix: as in journal 0203 (`/tmp/d58-after.log`, `BUILD SUCCESSFUL in 6m 44s`, 289 tests, 0 failures)

## left

- basic groups (`PeerChat`) are not in the peer cache: a short chat message of a group not seen in this run still asks for
  the difference
