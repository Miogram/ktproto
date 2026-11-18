# 0168 - update state and peers: bounded, and a state ahead of the server's corrected

findings L15 and L16 of the security review of 18 november 2026 (`docs/11-18-sec-review.md`)

## what

- L15: the periodic state check of `UpdatesManager` takes the server's state when the local pts or
  qts is ahead of it and emits `UpdateEvent.Resync`; before, only a state behind was acted on
- L15: `androidUpdateStateStorage(migratePlaintext = false)` is a new parameter: a plaintext update
  state file of an older version loads as no state unless the app asks for the migration, as
  `androidSessionStorage` already did. the default changes from always migrating to not migrating
- L16: `UpdatesManager` follows at most `MAX_CHANNELS` (10,000) channels and keeps at most
  `MAX_SEEN` (100,000) channel access hashes; at most `MAX_QUEUED_PUSHES` (4,096) pushes wait for
  its actor, past that they are dropped and one gap is queued, so the next difference fetches them
- L16: `PeerCache` keeps at most `MAX_PEERS` (100,000) users and as many channels; past that the
  peer learned first goes, with its username and phone index entries; a stored file over the limit
  loads its first entries

## why

- a stored or pushed pts ahead of the server's made every update up to it look like one already
  seen, for good, and android accepted a plaintext update state file that anyone who can write the
  app's files could plant
- a hostile server could grow the channel map, the access hash map, the push queue and the peer
  cache without bound, and the maps are persisted whole on every save

## verification

new tests: `UpdatesManagerTest.aLocalStateAheadOfTheServersIsCorrectedByTheStateCheck` (a stored
pts of 100,000: the state comes back to the server's, a resync is emitted and the next message
arrives) and `PeerCacheTest.aServerCannotGrowTheCachePastItsLimit` (100,001 users: the first one
and its username are gone, the second and the last are there). the push queue bound has no test:
filling 4,096 pushes faster than the actor takes them is not reliable on a test machine

```
./gradlew :ktproto-client:test --tests '*UpdatesManagerTest' --tests '*PeerCacheTest'
BUILD SUCCESSFUL in 1m 6s
scripts/test-summary.py
ktproto-client (test)                         tests    45  skipped   0  failed   0
./gradlew :ktproto-android:compileReleaseKotlin :ktproto-android:testDebugUnitTest
BUILD SUCCESSFUL in 9s
```

## left

an app that stored plaintext update states (encrypted = false before) and moves to encrypted ones
passes `migratePlaintext = true`; miogram in `../ktproto-poc` was not built here
