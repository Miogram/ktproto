# 0271. a network that is gone, in the fake

## what

- `FakeTelegramServer.refusing`: while true, the dc's listeners (regular and media) are closed, so a client's connect
  fails; set back to false, they listen again on the same ports (`SO_REUSEADDR`)
- `FakeTelegramServer.dropConnections()` also closes the sockets whose handler has not read the transport's first bytes
  yet, so no connection accepted around a cut survives it
- `FakeCluster.cut()` sets `refusing` on every dc and drops their connections; `FakeCluster.restore()` clears it

## why

the app's data tests need a client that really loses its connection, to show that a page it stored stands in while
offline. a fake that answers calls with errors keeps the connection up and tests something else.

the first version accepted each connection and closed it at once. a main session that resumes its bound temporary key
is `Connected` as soon as its connect succeeds, before the server says anything, and dials again every second: the
client went `Ready` on every attempt, and an app that waits for 1.5 s without `Ready` (the app's `unreached`) never saw
the network gone (an app test, `ChatWindowFlowTest.pagesReadWithTheConnectionCutGiveWayToTelegramsOnceItIsBack`, waited
30 s for it). a network that is gone refuses the connect itself, so the fake now does the same

## verification

```
/tmp/standalone-gradle.sh /Users/ian/miogram/wt/ktp-cache :ktproto-client:test --tests '*TelegramClientTest*' \
  --tests '*ReconnectTimingTest*' --tests '*UpdatesManagerTest*' --continue
BUILD SUCCESSFUL in 2m 28s
ReconnectTimingTest: tests="4" skipped="0" failures="0" errors="0"
TelegramClientTest: tests="45" skipped="0" failures="0" errors="0"
UpdatesManagerTest: tests="56" skipped="0" failures="0" errors="0"
```

`aCallWaitsWhileTheNetworkIsCutAndGoesOutOnceItIsBack`: after `cut` an idle client leaves `Ready` and does not come
back to it for 3 s of attempts, a call made meanwhile waits, no connection is accepted, and the call is answered after
`restore`

## left

nothing
