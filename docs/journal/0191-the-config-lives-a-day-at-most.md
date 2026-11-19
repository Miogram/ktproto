# 0191. the config lives a day at most

## what

the lifetime the client gives a config (`expires - date` by the server's clock, journal 0168) is
clamped to 1 s to 24 h; it had a floor of a second only. a stored config of an earlier start keeps
its own `expires` as before, but no later than that lifetime from now

## why

a server, or anyone who could answer `help.getConfig` once, could send an `expires` years after
`date`: the client then never fetched the config again, and kept its dc addresses, limits and flags
(the stored one too, across restarts) for good

## based on

- ported from PR #1 by wqzw (`TelegramClient.kt` `MIN_CONFIG_SECONDS`, `MAX_CONFIG_SECONDS`)
- https://core.telegram.org/constructor/config (`date`, `expires`)
- https://core.telegram.org/method/help.getConfig

## verification

new test `TelegramClientTest.aConfigLivesASecondToADayWhateverItsExpires`: the fake dc's config with
`expires` 3600 s, 30 days, `Int.MAX_VALUE / 2` (wrapping past 2038), 0 and -60 s after `date` gives
3600, 86400, 86400, 1 and 1 s. `Config.lifetimeSeconds` is now internal for it.

against the client before the change (a worktree of the previous commit, its `lifetimeSeconds` made
internal so the new test compiles):

```
$ ./gradlew -q :ktproto-client:test --tests "*TelegramClientTest.aConfig*"
aConfigLivesASecondToADayWhateverItsExpires(): expires 2592000 s after date ==> expected: <86400> but was: <2592000>
BUILD FAILED in 45s
```

with the change:

```
$ ./gradlew -q :ktproto-client:test --tests "*TelegramClientTest.aConfig*" --tests "*TelegramClientTest.anExpiredConfig*" --tests "*TelegramClientTest.aServerClock*"
(no output, exit 0)
```

the whole client module runs in `scripts/check-all.sh --no-integration` at the end of this series

## left

- the timer of a connected client wakes once a day at least now; a config that expires sooner than
  a day is unchanged
