# 0072. channel polling as the updates page asks

## what

`UpdatesManager.openChannel` polls an open channel with `updates.getChannelDifference` the way
the updates page describes:

- after a final answer, the next poll waits the `timeout` of that answer, or 1 s when it has
  none (`channelPollMillis`, was 30 s counted from the start of the poll). non-final answers are
  still fetched again at once
- only the first 10 open channels, in the order they were opened, are polled. an eleventh
  `openChannel` is kept and starts polling as soon as one of the first ten is closed
- a channel is scheduled only once its pts and access hash are known (an update, a difference or
  `rememberChannel`). before, an open channel without a pts woke the manager on every interval
  for nothing, and once `rememberChannel` gave it a pts it waited for the next 30 s tick

`FakeUpdates.channelDifferenceTimeout` lets tests set the `timeout` of the fake answers

## why

the page says to re-invoke after `timeout` seconds "if the flag is specified, otherwise after 1
second" and to "limit to 10 the maximum number of channels/supergroups short-polled ... only the
first 10". 30 s without a timeout missed posts of big channels that do not push every post for
up to half a minute

for the eleventh channel the page's rule (keep polling the first ten) wins over dropping the
oldest: the oldest is a chat the user still has open, and closing any of the ten frees a slot

## based on

- https://core.telegram.org/api/updates#subscribing-to-updates-of-channels-supergroups
- https://core.telegram.org/method/updates.getChannelDifference

## verification

new tests in `UpdatesManagerTest` first, against the old code:

```
./gradlew :ktproto-client:test --tests 'cn.ellerotta.ktproto.client.UpdatesManagerTest'
22 tests completed, 3 failed
withoutATimeoutAnOpenChannelIsPolledEverySecond | polls in 3.5 s: 1
onlyTheFirstTenOpenChannelsArePolled | the eleventh channel waits: [(1001, 2), ... (1011, 2)]
anOpenChannelWithoutAPtsIsPolledOnceItHasOne | Timed out waiting for 1000 ms
```

(`anOpenChannelIsPolledAfterTheTimeoutTelegramGives` passed before too: a given `timeout` was
already used.) after the fix, three runs with `--rerun`:

```
tests="22" skipped="0" failures="0" errors="0" time="29.425"
tests="22" skipped="0" failures="0" errors="0" time="29.067"
tests="22" skipped="0" failures="0" errors="0" time="29.031"
```

## left

- the app opens one channel at a time, so the limit only matters for apps with several windows
