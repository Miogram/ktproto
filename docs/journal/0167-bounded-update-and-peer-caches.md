# 0167 - bounded update and peer caches

## what

- `UpdatesManager`: at most 1000 pushes wait in its inbox; past that a push is dropped and one `Input.Gap` makes the
  manager fetch what was dropped with `updates.getDifference` (review L16 of 18 november)
- `UpdatesManager`: the channel states and access hashes keep at most 10000 channels each, the first added going
  first
- `PeerCache`: at most 50000 users and 50000 channels, the one used longest ago going first with its usernames
  and phone

## why

all three grew with whatever the server named and the two caches are saved whole (`UpdateState`, the peer file),
so a hostile server could grow memory and every save without bound: pushes faster than the manager handles them
(while it waits for a slow `getDifference`, say), ever new channel ids, ever new users. the limits are far above an
account's real numbers: 500 joined channels (1000 with premium), a few thousand users met in dialogs and groups.
the raw updates flow before the inbox already drops its oldest past 1024 (`TelegramClient.rawUpdates`), and pts
gaps are fetched with a difference, so a dropped push costs a catch-up, not an update

## based on

- https://core.telegram.org/api/updates (gaps and `updates.getDifference`)
- https://core.telegram.org/api/peers (access hashes)
- review `docs/11-18-sec-review.md`, L16

## verification

new tests `UpdatesManagerTest.theStateKeepsTenThousandChannelsAtMost` (10001 remembered channels) and
`PeerCacheTest.theCacheKeepsFiftyThousandUsersUsedLast` (two users, the second used again, then 49999 more: the
first goes with its username). the inbox limit has no test of its own: filling it needs a manager that stops
handling pushes, which only a hostile server's timing gives

before (client sources of the tree before this series):

```
$ ./gradlew :ktproto-client:test --tests '*PeerCacheTest.theCacheKeeps*' --tests '*UpdatesManagerTest.theStateKeeps*' …
PeerCacheTest > theCacheKeepsFiftyThousandUsersUsedLast() FAILED
UpdatesManagerTest > theStateKeepsTenThousandChannelsAtMost() FAILED
theCacheKeepsFiftyThousandUsersUsedLast(): actual value is not null ==> expected: <null> but was: <InputUser(userId=1, accessHash=<hidden>)>
theStateKeepsTenThousandChannelsAtMost(): expected: <10000> but was: <10001>
```

after (the client module run once with the other client fixes of this review):

```
$ ./gradlew :ktproto-client:test
BUILD SUCCESSFUL in 2m 44s
ktproto-client (test)                         tests   264  skipped   0  failed   0
```

## left

- the `seenUsers` and `seenChats` sets already stop at 100000 (`MAX_SEEN`) and `early` at 1000; the updates held
  for a pts gap (`pending`) are not bounded by count, only by the gap timeout after which a difference clears them
