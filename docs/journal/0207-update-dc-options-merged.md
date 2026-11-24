# 0207. updateDcOptions is merged into the client's dc addresses

## what

- `TelegramClient.mergeDcOptions(options)` (internal): the addresses of an `updateDcOptions` (`dcAddresses`: no cdn, no
  `tcpo_only`, ip literals only) replace, for each dc, kind (media or not) and ip version they name, the addresses the
  session knows; the others stay. kept with the session (`persist`), `configGeneration` moves on; the next dial of such a
  dc reads the new list first (the built-in addresses stay the last fallback, as with `help.getConfig`)
- `UpdatesManager.accept` hands every `updateDcOptions` it delivers (pushed or from a difference) to the client; the app
  still gets the update in its batch
- `docs/PROTOCOL.md` (dc addresses) says so

## why

the comparison of the update handling with telegram's own apps (owner's report of 24 november 2026, d11, recommendation 9):
the client learned dc addresses from `help.getConfig` (at start, when it expires, after `MTPROTO_CLUSTER_INVALID`) and from
a push's `DC_UPDATE` only, and ignored `updateDcOptions`, which telegram sends when it moves a dc. telegram desktop merges
it (`dcOptions().addFromList`), android fetches the config again (`updateDcSettings`). merging needs no request and keeps
the addresses telegram did not name; the next `help.getConfig` replaces the list as before

the hook sits in the updates manager because the manager decodes the updates; a client without one (an app that reads
`updates()` itself, a helper client without updates) keeps learning addresses from the config

## based on

- https://core.telegram.org/constructor/updateDcOptions, https://core.telegram.org/api/datacenter
- telegram desktop `api_updates.cpp` (`mtpc_updateDcOptions` → `dcOptions().addFromList`), telegram android
  `MessagesController` (`updateDcOptions` → `updateDcSettings`)

## verification

failing first (`/tmp/watch-run.sh 40 /tmp/d910-before.log --continue :ktproto:ktproto-client:test --tests
'…UpdatesManagerTest.updateDcOptions…' …`, build pc): a first version of the test, which dialed the dc again after the
update through a proxy, failed with "the home dc was dialed at its old address". that version could not pass with the fix
either: the old address stays reachable as a built-in fallback and the dialer starts with the address that worked last, so
it was replaced by `updateDcOptionsAreMergedIntoTheClientsAddresses`, which reads the stored session: dc 2's regular ipv4
address is the update's (nothing else writes that address, so it fails without the merge), dc 1 keeps its own

with the fix (`/tmp/watch-run.sh 60 /tmp/d910-after.log --continue :ktproto:ktproto-client:test :data:ktproto:testDebugUnitTest
:core:ui:testDebugUnitTest --tests … :app:testProdDebugUnitTest --tests …`, build pc): `BUILD SUCCESSFUL in 6m 13s`;
`:ktproto:ktproto-client:test` 290 tests, 0 failures; Miogram's `:data:ktproto` 339, `:core:ui` 7 and nine app classes 25
tests, 0 failures

## left

- the address that worked last still goes first while it answers; a moved dc whose old address keeps answering is left on
  it until that connection fails, as with a new `help.getConfig`
