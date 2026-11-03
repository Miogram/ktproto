# 0113. a flood wait holds back every caller of the method

## what

- `FloodGate` (internal, `ktproto-client`): after `FLOOD_WAIT_X` or `FLOOD_PREMIUM_WAIT_X` for a
  call, the method (the function's constructor number) is closed on that client until the wait is
  over. `TelegramClient.invokeOn` asks the gate before it sends anything: a closed method makes the
  call wait the rest (logged `flood wait N s for GetParticipants`) and go after it; other methods
  are not held back. the longer of two waits wins; `FLOOD_WAIT_0` closes for a second
- `ClientConfig.floodWaitThresholdSeconds` is the total a call waits for flood waits (the server's
  and the gate's), default 60 s instead of 10; the old limit of 3 retries is gone. over it the
  call fails with `FloodWaitException`: the server's error, or, while the method is still closed,
  one with the rest of the wait (`FLOOD_WAIT_<rest>`) without sending anything
- `SLOWMODE_WAIT_X` and the other 420 waits that are no flood wait of a method
  (`2FA_CONFIRM_WAIT_X`, `TAKEOUT_INIT_DELAY_X`) go to the caller at once and close nothing; a
  short slowmode used to be waited out and retried
- file parts: a premium wait still reaches the part loop (`backOff`), which announces it and waits;
  a part whose method is closed by a premium wait gets the rest of it the same way, without sending
- tests: `FloodGateTest` (fake clock) and four `TelegramClientTest` cases against `FakeCluster`

## why

testers of Miogram hit `FLOOD_WAIT`. in a tester's protocol log (app build 0.1.4-289aace) the app
sent 33 `channels.getParticipants` in 30 s (the app's loop, fixed in the app's journal 0438), then:

```
13:36:17.958  -> GetParticipants (msg 6ae9b922316872b4, seq 419)
13:36:18.043  <- rpc_error 420 FLOOD_WAIT_6 for GetParticipants
13:36:18.048  flood wait 6 s
13:36:18.385  -> GetParticipants (msg 6ae9b9229eb851ec, seq 421)
13:36:18.477  <- rpc_error 420 FLOOD_WAIT_5 for GetParticipants
13:36:18.478  flood wait 5 s
```

the first call waited, but another caller of the same method was sent 0.3 s into the wait and
was answered with its rest. every such call tells the server the client ignores the wait

## based on

- https://core.telegram.org/api/errors, 420 FLOOD: "the maximum allowed number of attempts to
  invoke the given method with the given input parameters has been exceeded", `FLOOD_WAIT_X`,
  `FLOOD_PREMIUM_WAIT_X`
- telegram android, `TMessagesProj/jni/tgnet/ConnectionsManager.cpp`, rpc error handling in
  `onConnectionDataReceived`: by default (no `RequestFlagFailOnServerErrors`) a 420 is not
  delivered but waited out, with no limit:

  ```
  } else if (error->error_message.find(slowmodeWait) != std::string::npos) {
      ...
      discardResponse = false;
  }
  request->premiumFloodWait = isPremiumFloodWait;
  request->failedByFloodWait = waitTime;
  request->startTime = 0;
  request->startTimeMillis = 0;
  request->minStartTime = (int32_t) (getCurrentTimeMonotonicMillis() / 1000 + waitTime);
  ```

  `FLOOD_WAIT_X` and `FLOOD_PREMIUM_WAIT_X` set `discardResponse = true` (the caller sees nothing
  and the request goes again once `currentTime >= request->minStartTime` in `processRequestQueue`);
  `SLOWMODE_WAIT_X` sets `discardResponse = false`, the error goes to the caller. a wait of 0 or
  less becomes 2 s there. the wait belongs to the one request (`Request.cpp` keeps
  `minStartTime` per request), other requests of the method are not held back
- tdlib, `td/telegram/net/NetQueryDelayer.cpp`, `NetQueryDelayer::delay`: `FLOOD_WAIT_`,
  `SLOWMODE_WAIT_`, `2FA_CONFIRM_WAIT_`, `TAKEOUT_INIT_DELAY_`, `FLOOD_PREMIUM_WAIT_` give
  `timeout = clamp(X, 1, 14 * 24 * 60 * 60)`, then

  ```
  query->total_timeout_ += timeout;
  ...
  if (query->total_timeout_ > query->total_timeout_limit_) {
    ...
    query->set_error(Status::Error(429, PSLICE() << "Too Many Requests: retry after " << timeout));
  ```

  with `int32 total_timeout_limit_ = 60;` in `td/telegram/net/NetQuery.h`: the total of 60 s and
  the 1 s floor are taken from here. the delay is per query too
  (`td/utils/FloodControlStrict.h` is tdlib's client side "no more than count in each duration"
  limiter, not a reaction to `FLOOD_WAIT`)

where each client reacts: telegram android in the connection layer for every request
(`ConnectionsManager::onConnectionDataReceived` → `processRequestQueue`), tdlib in the network
layer for every query (`NetQueryDelayer`, before the query reaches its manager). ktproto's
equivalent is `TelegramClient.invokeOn`, which every call goes through (`invoke`, `invokeOn`, file
parts, `UpdatesManager`); the gate sits there. neither reference client holds back the other
requests of a method during a wait; the gate does, since the log shows what happens without it
(NOTES, client decisions, for the key: the method alone, not its parameters or peer)

## verification

```
./gradlew :ktproto-client:test
ktproto-client (test)                         tests   147  skipped   0  failed   0
```

the first run failed `aFloodWaitHoldsBackEveryCallOfTheMethod` on its own count (it expected 4
executions; the flooded call runs twice, so 5); the protocol log of that run showed the four
calls waiting and sent together 2 s after the error:

```
834706141 <- rpc_error 420 FLOOD_WAIT_2 for GetNearestDc
834706146 flood wait 2 s for GetNearestDc
834706453 flood wait 2 s for GetNearestDc
834706453 -> GetConfig (msg 6ae9c9155be76c88, seq 7)
834706453 flood wait 2 s for GetNearestDc
834706454 flood wait 2 s for GetNearestDc
834708150 -> GetNearestDc (msg 6ae9c9170e147ae0, seq 9)
834708152 -> GetNearestDc (msg 6ae9c9170e978d4c, seq 11)
834708152 -> GetNearestDc (msg 6ae9c9170e978d50, seq 13)
834708152 -> GetNearestDc (msg 6ae9c9170ed91684, seq 15)
```

```
scripts/check-all.sh --no-integration
BUILD SUCCESSFUL in 1m 20s
tree shaking: ok (build/reports/tree-shaking.md)
cn.ellerotta.ktproto.client                   lines  93.6% (2322/2482)  branches  71.7% (1863/2599)
TOTAL                                         lines  94.0% (3833/4076)  branches  73.0% (2613/3581)
ktproto-client (test)                         tests   147  skipped   0  failed   0
ktproto-session (test)                        tests    58  skipped   0  failed   0
TOTAL                                         tests   318  skipped   1  failed   0
```

no public declaration changed (only the default and the meaning of `floodWaitThresholdSeconds`);
the app is built and its suite run with the app's journal 0438, which consumes this through `includeBuild`

## left

- the gate lives as long as the client; a long wait (an hour on `auth.sendCode`) fails calls of
  the method with other parameters too until the client is created again (NOTES)
- in-flight deduplication of identical calls is the app's job (app journal 0438)
