# 0142. secret chats: the app may pick a message's random id

## what

- `SecretChats.sendText`, `sendMedia` and `sendFile` take an optional `randomId` (a new random one
  by default, as before), the last parameter but `sendFile`'s `onProgress`
- `FakeSecretPeerTest.aMessageGoesOutUnderTheRandomIdTheAppPicked`: the message and the peer's copy
  carry the id the caller gave

## why

a failed send throws but keeps the message queued under its random id; Miogram keeps every
secret message in its database by that id (for read receipts, deletions and self-destruct), so
it has to know the id before the call, not from its result

## based on

- https://core.telegram.org/api/end-to-end#sending-encrypted-messages (`random_id` is the
  client's own)

## verification

`/tmp/gw /Users/ian/miogram/ktproto-randomid :ktproto-client:test --tests 'cn.ellerotta.ktproto.client.secret.*'`:
BUILD SUCCESSFUL; `FakeSecretPeerTest` 5, `SecretChatStorageTest` 5, `SecretChatsEdgeTest` 5,
`SecretChatsTest` 10, `SecretFilesTest` 4, `SecretRekeyTest` 3 tests, 0 failures.
`/tmp/gw ... build :koverVerify`: 388 tests, 1 failed: `UpdatesManagerTest.aManagerStartedBeforeTheStoredSessionLoadsFollowsTheLogin`
(expected `[2]`, was `[2, 3]`), which passed on the rerun alone (`--tests 'cn.ellerotta.ktproto.client.UpdatesManagerTest'`:
32 tests, 0 failures): flaky under load, untouched by this change

## left

nothing
