# 0106. fake dcs count the connections they accepted

## what

- `FakeTelegramServer.connectionsAccepted()`: client connections accepted since the server
  started, closed ones included; `FakeCluster.connectionsAccepted()` sums every dc
- `UpdatesManagerTest.disconnectClosesTheConnectionsUntilConnectWhichCatchesUp` states that the
  call waiting after `disconnect()` opened no connection (the count does not move) and that
  `connect()` opened one

## why

the app's tests say that a process started by a push connects to nothing. `openConnections()`
shows only connections open at that moment, so one that opened and closed again within the
call was invisible

## verification

```
scripts/check-all.sh --no-integration
tree shaking: ok (build/reports/tree-shaking.md)
TOTAL                                         lines  94.0% (3701/3936)  branches  73.0% (2499/3425)
ktproto-client (test)                         tests   126  skipped   0  failed   0
ktproto-testing (test)                        tests    11  skipped   0  failed   0
TOTAL                                         tests   296  skipped   1  failed   0
```
