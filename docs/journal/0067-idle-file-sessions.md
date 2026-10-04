# 0067. idle file sessions are closed

## what

- `ClientConfig.fileSessionIdleMillis` (default 60 s; 0 or less keeps them open): a download or
  upload session without a call for that long is closed, and the next file call to its dc opens
  a new one (new connection, with pfs a new temporary key and binding). main sessions, of the
  home dc and of other dcs, stay open
- each client session counts the calls between `sessionFor` and their end and remembers when the
  last one ended; a check that starts with the first file session runs every quarter of the idle
  time (at least every 100 ms) and closes sessions with no call for the whole idle time. a call
  takes its session under the same lock the check uses, so no session is closed under a call
- the coroutine that collects a session's events is now stopped when the client drops the
  session (before, every dropped session left one behind until the client closed); a rejected
  key is reset in its own coroutine for that reason, since the reset stops the collector that
  saw it
- `FakeTelegramServer.openConnections()` and `openMediaConnections()`

## why

download and upload sessions to every dc ever used stayed open with their pings until
`close()`, which on android means keepalive traffic and wakeups for connections nobody uses.
file sessions are cheap to open again, and telegram treats them as parallel sessions on media
dcs that may be opened at any time

## based on

- https://core.telegram.org/api/files#general-considerations (file queries on their own
  sessions, on media dcs when there is one)
- https://core.telegram.org/api/datacenter#parallel-sessions ("only file transfer sessions on
  media DCs may always be opened in parallel")
- https://core.telegram.org/mtproto/service_messages#deferred-connection-closure--ping (each
  open session pings)

## verification

- `TelegramClient` has no clock to control, so the test uses `fileSessionIdleMillis = 500`
- before the fix (with the config field and the fake's counters in place),
  `./gradlew :ktproto-client:test --tests '*DownloadTest.idle*'`: 1 test, 1 failed:
  `idleDownloadSessionsAreClosedAndOpenedAgain` (`TimeoutCancellationException: Timed out
  waiting for 5000 ms`, the media connection stayed open)
- after: `./gradlew :ktproto-client:test :ktproto-testing:test`: 92 and 10 tests, 0 failed
- `./gradlew :ktproto-client:test --tests '*DownloadTest' --tests '*TelegramClientTest' --rerun`
  three times: 20 and 16 tests, 0 failures each time (9.6 s and 5.3 s, 8.8 s and 5.9 s, 8.6 s
  and 5.7 s)

## left

- cdn sessions (`Cdn.kt`) are not part of this; they are opened only while a redirected
  download runs and closed with the client
