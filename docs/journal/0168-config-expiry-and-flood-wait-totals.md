# 0168 - config expiry by its lifetime, flood wait totals as longs

## what

- the client's config expires `expires - date` seconds (both server time, at least 1) after it arrived, by the
  device's clock; a config restored from storage at its own `expires` but no later than one lifetime from now
  (review L17 of 18 november)
- `invokeOn` adds up flood waits as a `Long` (review L18)
- testing: `FakeTelegramServer.clockOffsetSeconds` shifts `date` and `expires` of `help.getConfig`

## why

- L17: `expires` is server time. with the device clock ahead of the server's by more than the lifetime (an hour),
  every fresh config was already expired, so `help.getConfig` was fetched and the session rewritten every second
- L18: `floodWaited + e.seconds` in `Int` wrapped below the threshold after a short wait and a server's
  `FLOOD_WAIT_2147483647`, and the call slept for the rest of that wait instead of failing

## based on

- https://core.telegram.org/constructor/config (`date`, `expires`), https://core.telegram.org/api/datacenter
- https://core.telegram.org/api/errors#420-flood
- review `docs/11-18-sec-review.md`, L17 and L18

## verification

new tests `TelegramClientTest.aServerClockBehindTheDeviceFetchesTheConfigOnce` (server two hours behind, 3 s
watched) and `aHugeFloodWaitAfterAShortOneGoesToTheCaller` (`FLOOD_WAIT_1`, then `FLOOD_WAIT_2147483647`, within
10 s)

before (client sources of the tree before this series):

```
$ ./gradlew :ktproto-client:test --tests '*TelegramClientTest.aServerClockBehind*' --tests '*TelegramClientTest.aHugeFloodWait*' …
aServerClockBehindTheDeviceFetchesTheConfigOnce(): expected: <1> but was: <3>
aHugeFloodWaitAfterAShortOneGoesToTheCaller(): Expected an exception of class
  cn.ellerotta.ktproto.session.FloodWaitException to be thrown, but was kotlinx.coroutines.TimeoutCancellationException
```

after (the client module run once with the other client fixes of this review):

```
$ ./gradlew :ktproto-client:test
BUILD SUCCESSFUL in 2m 44s
ktproto-client (test)                         tests   264  skipped   0  failed   0
```

## left

nothing
