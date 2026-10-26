# 0108. a pushed dc address and a revoked session

## what

- `TelegramClient.applyDcUpdate(dcId, "host:port")` and `SessionStorage.applyDcUpdate` (for a
  process without a client) add the address of a `DC_UPDATE` push before the addresses known for
  its dc, through `StoredSession.withDcAddress` (no duplicates, a session without a list is left
  alone); `host:port` and `[ipv6]:port` are read, a port outside 1..65535, an empty host and a dc
  id below 1 are refused (false)
- `TelegramClient.forgetLogin()` ends the login locally for `SESSION_REVOKE`: `loggedOut(null,
  dropHomeKey = true)` (now `internal`), the keys and the push secret go, `AuthorizationChanged(null)`
  is emitted, nothing is sent to telegram; false when nobody was logged in
- `TelegramClient.amendSession`, the one internal way to change the stored session and save it
- tests in `PushTest`: a client with a dead dc address fails to connect, then connects after the
  push's address; the storage variant, the ipv6 form, duplicates and bad input; `forgetLogin`

## why

the app handled neither push (they came by push only): after `SESSION_REVOKE` the account stayed
logged in on the device and its notifications went on, a pushed address (a dc whose old addresses
are blocked) was never used

## based on

- https://core.telegram.org/api/push-updates: `DC_UPDATE` "add the received server address to the
  list of possible addresses for the specified DC", `SESSION_REVOKE` "logout and remove DB for
  specified session by `data.user_id`, only apply if coming from an MTProto-encrypted payload"

## verification

```
scripts/check-all.sh --no-integration
tree shaking: ok (build/reports/tree-shaking.md)
TOTAL                                         lines  94.0% (3730/3966)  branches  73.2% (2542/3471)
ktproto-client (test)                         tests   130  skipped   0  failed   0
TOTAL                                         tests   300  skipped   1  failed   0
```
