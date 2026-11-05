# 0126. msg_id window on server messages

## what

- `MessageIdGenerator.synced`: true once the offset came from the server, a key exchange
  (`syncWithServerTime`) or a `bad_msg_notification` 16 / 17 (`syncWithServerMessageId`)
- `MessageIdGenerator.advanceTo(msgId)`: moves the offset forward to the time of a server msg_id
  that is later than the server time it gives, never back
- `MtProtoSession.onPayload`: once the clock is synced, every decrypted message of the session first
  moves the server time forward to its outer msg_id, then a msg_id more than 300 s behind the
  server time is ignored (`ignoring message <id> older than 300 s, <n> clock notices in it`). the
  `bad_msg_notification` 16 and 17 in such a message, alone or in its container, are still
  processed, so a clock that jumped ahead is set again

## why

security audit of 5 november 2026 (Miogram `docs/SECURITY.md`, low, library): server messages were
checked for parity and against the recent ids only, a replay with a future id was accepted, and
`docs/PROTOCOL.md` listed no window. the description asks a client to ignore msg_ids more than
30 s in the future or 300 s in the past "only if it is certain of its time"

the future side follows tdlib's `AuthData::check_packet` (td/mtproto/AuthData.cpp): it moves
`server_time_difference` forward to every later packet's msg_id before the check
(`update_server_time_difference`), so its 30 s bound never refuses a packet, and only the 300 s
bound does. refusing future messages would stall the session for good after the device clock goes
back (every server message would look early and nothing would set the clock again: 16 and 17 only
come for msg_ids the client sends, and those would be late, not early). with the clock moved
forward the client's next ids are ahead of the server, which answers 17, whose msg_id sets the
clock back. the replay of a future id is still dropped by the recent ids (`RecentIds`, 1000 ids)
and by the session_id check after a new session

the past side is exempt for 16 and 17: after the device clock jumps ahead every server message,
the notification about the client's late ids included, looks old, and dropping that one too would
stall the session. tdlib counts its offset from a monotonic clock (`Time::now`), which a device
clock change does not move; `MessageIdGenerator` uses the wall clock, so it needs the exemption.
like tdlib only the outer msg_id is checked: a fresh container may carry older messages the server
sends again

the window is off until the clock is synced. with pfs every connection runs a temporary key
exchange, so it is always on; without pfs a restored key starts unsynced until telegram corrects
the clock with 16 or 17, since the local clock alone is not a time the client is certain of

## based on

- https://core.telegram.org/mtproto/description#message-identifier-msg-id
- https://core.telegram.org/mtproto/security_guidelines#mtproto-encrypted-messages
- https://core.telegram.org/mtproto/service_messages_about_messages#notice-of-ignored-error-message
- tdlib `td/mtproto/AuthData.cpp` (`check_packet`, `update_server_time_difference`,
  `is_valid_inbound_msg_id`) and `td/mtproto/SessionConnection.cpp` (`on_raw_packet`, 17)

## verification

```
./gradlew :ktproto-session:test
BUILD SUCCESSFUL in 45s
ktproto-session tests 68 skipped 0 failed 0: HostileMessagesTest 6/0, MessageIdsTest 11/0,
FakeServerSessionTest 27/0, TemporaryKeysTest 8/0, EncryptedMessagesTest 5/0

./gradlew :ktproto-client:test :ktproto-testing:test
BUILD SUCCESSFUL in 1m 35s
ktproto-client tests 149 failed 0, ktproto-testing tests 12 failed 0
```

`HostileMessagesTest.aMessageOlderThan300SecondsIsIgnored`: a pushed update with a msg_id 400 s
old is ignored, one 200 s old arrives, calls go on. `aMessageFromTheFutureMovesTheClockForwardOnce`:
an update 120 s in the future arrives once although pushed twice with the same msg_id; the next
call's ids are 120 s ahead, get `bad_msg_notification 17`, the offset returns under 30 s and the
call is answered. `aBadMsgNotificationSyncsAClockTheWindowRefuses`: the generator's clock jumps
10 minutes ahead after the key exchange; a pushed update is ignored, the 17 for the next call is
taken (`older than 300 s, 1 clock notices`), the offset becomes about -600 s and the call is
answered. `MessageIdsTest.advanceMovesOnlyForward`, `syncWithServerTime` check the generator

## left

- nothing
