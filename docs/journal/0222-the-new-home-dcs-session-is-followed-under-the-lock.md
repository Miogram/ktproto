# 0222. the new home dc's session is followed under the lock

## what

the leftover of journal 0221

- `TelegramClient.followNewHome` (after a migration moved the home dc, `setHomeDc`, or a login on another dc, `authorized`)
  looked up the new home dc's main session under the client's lock and followed it (`followHome`: its pushes to
  `pushListeners` through `onUnhandled`, its state to the client's) after the lock. a `disconnect` in between took the
  session out of the open sessions, closed it and ended the follow of the old home session; then the closed session was
  followed: `onUnhandled` set on it and a coroutine collecting its state, until the next connect followed its new
  session. the follow is now inside the lock, as the start and the watcher of a new session since journal 0221: a
  `disconnect` comes before it (the session is gone, nothing is followed) or after it (it ends the follow)
- `TelegramClient.newHomeFound`, internal: runs once the client found the main session of a new home dc, before
  `followNewHome` returns; the test disconnects there

## why

- a closed session must not stay the client's: its follow keeps it and a coroutine of the client until the next connect

## based on

- https://core.telegram.org/api/updates#subscribing-to-updates (the home connection's pushes are the client's updates)

## verification

`TelegramClientTest.aNewHomeDcsSessionClosedAsTheClientDisconnectsIsNotFollowed`, against `FakeCluster`: after `connect`,
`auth.sendCode` for a phone the fake migrates to dc 1 (`PHONE_MIGRATE_1`) with `newHomeFound` disconnecting the client
once it found dc 1's main session; the call returns its `SentCode`, dc 1 is home, and once that session is `Closed` its
`onUnhandled` must be null. red before the change (run from miogram's root through `includeBuild`, on the build pc):

```
:ktproto:ktproto-client:test --tests 'cn.ellerotta.ktproto.client.TelegramClientTest' --continue
```

before: tests="40" failures="1" ("the disconnect left the closed session of the new home dc followed ==> expected: <null>
but was: <...TelegramClient$$Lambda...>"). after: repeated 20 times in one jvm (a throwaway test, not committed):
`REPEAT follow failures=0 of 20`

```
:ktproto:ktproto-session:test :ktproto:ktproto-client:test :ktproto:ktproto-transport:test \
  :app:testProdDebugUnitTest --tests app.miogram.MusicBackgroundTest --tests app.miogram.ConnectionKeeperTest \
    --tests app.miogram.MusicOfflineTest --tests app.miogram.MusicOfflineFlowTest --tests app.miogram.FileDownloadTest \
    --tests app.miogram.ConnectionStatusTest --tests app.miogram.OfflineChatBarFlowTest \
  :data:ktproto:testDebugUnitTest --tests app.miogram.MediaStreamTest --tests app.miogram.NetworkWatchTest --continue
BUILD FAILED in 7m
```

ktproto-session 97 tests, ktproto-transport 32, 0 failures; ktproto-client 312, 1 failed:
`DownloadTest.expiredFileReferencesAreRefreshedOnce` (`expected: <1> but was: <0>` refreshes: no part met the expired
reference; the timing test of parts in flight journal 0199 saw fail under load too; its client never moves the home dc). in miogram
`MusicBackgroundTest` 3, `ConnectionKeeperTest` 4, `MusicOfflineTest` 3, `MusicOfflineFlowTest` 3, `FileDownloadTest` 11,
`ConnectionStatusTest` 12, `OfflineChatBarFlowTest` 1, `MediaStreamTest` 3, `NetworkWatchTest` 2, 0 failures. the rerun,
`:ktproto:ktproto-client:test --tests '…DownloadTest' --tests '…TelegramClientTest' --continue`: `BUILD SUCCESSFUL in 1m 29s`,
`DownloadTest` 47 tests and `TelegramClientTest` 40, 0 failures

## left

- `DownloadTest.expiredFileReferencesAreRefreshedOnce` stays a timing test: whether a part is still in flight when the
  reference expires is up to the machine (journals 0199, 0222)
