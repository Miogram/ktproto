# 0047. peer cache

## what

- `PeerCache(client, storage, updates)` in `ktproto-client`, outside `TelegramClient`:
  `inputPeer(TypePeer)`, `inputUser(id)`, `inputChannel(id)`, `inputPeerByUsername`,
  `inputUserByPhone`, `remember(users, chats, messages)`, `start`, `close`
- it learns from every home dc result through the internal result hook, reading `users`,
  `chats` and `messages` through the generated `WithUsers`, `WithChats`, `WithMessages`
  (journal 0046), plus `Updates`, `UpdatesCombined`, `auth.authorization` and `Vector<User>`;
  from `UpdatesManager.events` when given, otherwise from `updates()`
- min rules: a min access hash only replaces a missing or min one, min constructors do not
  change usernames or phones of a full entry; a peer without a full hash gets
  `inputPeerUserFromMessage` / `inputUserFromMessage` / `inputPeerChannelFromMessage` /
  `inputChannelFromMessage` from the newest message it sent or was forwarded from, or null
- the own user is `inputPeerSelf` / `inputUserSelf`, basic groups are always `inputPeerChat`
- account scoped: the owner id is saved with the entries, another logged in user sees nothing,
  `AuthorizationChanged(null)` (log out, also the remote one) and a different user clear it
- `PeerStorage` (bytes) with `InMemoryPeerStorage`, `FilePeerStorage` and
  `EncryptedPeerStorage`; versioned `TlWriter` format, saved at most once a second and on
  `close`. the aes-gcm envelope of `EncryptedSessionStorage` moved into an internal
  `GcmEnvelope` shared by both, the session file format is unchanged
- `androidPeerStorage(context, name, encrypted = true)`: `ktproto/<name>.peers` in
  `noBackupFilesDir`, encrypted under keystore key `ktproto-peers-<name>`
- `FakeCluster.updates`: `messages.getDialogs`, `messages.getHistory` that checks access hashes
  and message contexts like the server (`PEER_ID_INVALID`, `CHANNEL_INVALID`), `megagroup`,
  `groupMessage` (sender pushed as a min user), `minUser`; fake users now have a username and a
  phone
- decision record: [ADR 0005](../decisions/0005-peer-cache.md)

## why

apps kept their own id to hash map, lost it on restart and sent `accessHash ?: 0` for min
users and channels, which telegram rejects. the cache has the hashes after a restart, and a
null answer is better than a call that fails with `PEER_ID_INVALID`

## based on

- https://core.telegram.org/api/peers
- https://core.telegram.org/api/min
- https://core.telegram.org/constructor/user (`min_access_hash` merge rule, min fields)
- https://core.telegram.org/constructor/channel
- https://core.telegram.org/constructor/inputPeerUserFromMessage

## verification

- `./gradlew build`: `BUILD SUCCESSFUL`; `scripts/test-summary.py`: 165 tests, 0 skipped,
  0 failed, `ktproto-client` 42 (6 new in `PeerCacheTest`)
- `./gradlew :ktproto-client:test --tests '*PeerCacheTest' --rerun` three times in a row:
  6 tests, 0 failures each time (3.0 s, 2.8 s, 3.3 s)
- the first run failed `logOutClearsThePeersAndTheirFile` with a 10 s timeout: the log out
  cleared the entries but did not schedule a save, so the file stayed. fixed before the commit
- `scripts/check-all.sh --no-integration` (with `androidPeerStorage`): `tree shaking: ok`,
  coverage total lines 90.0 % (2228/2475), branches 67.3 % (1120/1663), `ktproto-client` lines
  87.1 %; 165 tests, 0 failed. `scripts/tree-shaking-report.py`: 76 of 2592 top-level api
  classes kept (128 of 5037), the same as after journal 0046; release dex 286,880 bytes
  (286,728 before: `mapping.txt` lists the new `GcmEnvelope` class of the session storage the
  probe uses, and no `PeerCache`, `WithUsers`, `WithChats` or `WithMessages`)

## left

- `messageEntityMentionName` mentions are not used as message contexts, only senders and
  forward sources
- the min access hash is stored but not exposed for `inputPeerPhotoFileLocation`
- no eviction: the cache grows with every peer the account sees
- the app `ktproto-poc` still keeps its own map with `accessHash ?: 0`; it can switch to
  `PeerCache` without library changes
