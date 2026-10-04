# 0065. config refresh and MTPROTO_CLUSTER_INVALID

## what

- `TelegramClient` keeps the `expires` of the last `help.getConfig`. once it has passed, the next
  new session (any but the main session of the home dc, which fetches the config) first fetches
  `help.getConfig` again, one fetch at a time; a failed fetch is logged and tried again a minute
  later. before, the config was fetched only by `connect()`
- `MTPROTO_CLUSTER_INVALID` from `upload.getFile`, `upload.saveFilePart` or
  `upload.saveBigFilePart` fetches `help.getConfig`, closes the download and upload sessions of
  that dc and repeats the part (at most twice per part). parts that failed with the same
  addresses (`configGeneration`) share one fetch
- the dialer of a session reads the dc's addresses on every dial, so a reconnect of an open
  session uses the current config; it still starts with the address that worked last
- a call that finds its session closed now drops only that session, not every session of the dc
  (closing the file sessions above would otherwise have closed the main session too)
- `FakeTelegramServer.moveMediaAddress()` moves the media address to a new port and announces
  it; file calls over the old one, also on connections opened before, get 400
  `MTPROTO_CLUSTER_INVALID`. `FakeTelegramServer.configSeconds` sets the config lifetime

## why

addresses came from `help.getConfig` once per `connect()` and were stored; sessions created
later, and every reconnect, used them however old they were. telegram says the addresses may
change frequently and gives the config an expiry for that. `MTPROTO_CLUSTER_INVALID` is what a
media dc answers when the address a file session dialed belongs to another cluster now; it
failed the whole download or upload

## based on

- https://core.telegram.org/api/datacenter ("ip and port may change frequently", the `config`
  is the source of the addresses) and https://core.telegram.org/constructor/config (`expires`)
- https://core.telegram.org/api/files (file calls go to the media address of the dc)
- `MTPROTO_CLUSTER_INVALID` is not documented on core.telegram.org (it has no entry in
  https://core.telegram.org/api/errors.json); its handling follows from the two pages above. its
  error code is unknown, the client matches the message only and the fake answers 400

## verification

- before the fix, `./gradlew :ktproto-client:test --tests '*DownloadTest*' --tests '*UploadTest*'`:
  27 tests, 3 failed, each with `RpcException: 400 MTPROTO_CLUSTER_INVALID`:
  `DownloadTest.clusterInvalidFetchesTheConfigAndRedials`,
  `DownloadTest.anExpiredConfigIsFetchedBeforeANewSession` (the new download session dialed the
  old media address) and `UploadTest.clusterInvalidFetchesTheConfigAndRedials`
- after: the same command, 27 tests, 0 failed; the tests check one `help.getConfig` for all
  parallel parts and no `MTPROTO_CLUSTER_INVALID` at all after an expired config
- `./gradlew :ktproto-client:test :ktproto-testing:test`: 89 and 10 tests, 0 failed
- `./gradlew :ktproto-client:test --tests '*DownloadTest' --tests '*UploadTest' --rerun` three
  times: 17 and 10 tests, 0 failures each time (8.4 s and 9.1 s, 8.0 s and 9.1 s, 8.3 s and 9.1 s)

## left

- the config's expiry is kept in memory only; after a restart `connect()` fetches it anyway
- an expired config is noticed only when a session is created or a file call fails; an app
  that keeps all its sessions open refreshes it on its next `connect()`
