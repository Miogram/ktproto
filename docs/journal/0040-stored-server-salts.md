# 0040. stored server salts

## what

- `MtProtoSession` emits `SessionEvent.SaltsChanged(ServerSalts)` when its salt changes
  (`bad_server_salt`, `new_session_created` with another salt) or `future_salts` arrive, and
  takes `initialFutureSalts` next to the initial salt
- `StoredSession` keeps `salts` per dc: the current salt and the future salts with their
  validity. the format is version 2; version 1 files still load, without salts
- `TelegramClient` stores the salt of the key exchange together with a new key, saves the salts
  when the session reports a change (never per message, and only while the key is still the
  stored one), drops them with a rejected key, and starts a restored key with them. the session
  picks a future salt that is valid now, otherwise the stored current one; a stale salt still
  gets `bad_server_salt`, which is handled as before and then stored
- the fake server keeps one salt per auth key instead of per session, like telegram, so a new
  session of a restored key can use the salt it had before. `rotateSaltOnce` now changes the
  salt of the key when the next session starts

## why

a restored key started with salt 0, so the first message after every app start was answered
with `bad_server_salt` and sent again: one wasted round trip on each start (agents guide p2 #8)

## based on

- https://core.telegram.org/mtproto/description#server-salt
- https://core.telegram.org/mtproto/service_messages#request-for-several-future-salts
- https://core.telegram.org/mtproto/service_messages_about_messages#notice-of-ignored-error-message

## verification

- `StoredSaltTest`: a restored session against `FakeCluster` sends its first rpc without a
  `bad_server_salt` (the fake server counts them: 0); a salt rotated while the app was closed
  costs exactly one `bad_server_salt`, the new salt is saved and the next start has none; a
  hand-written version 1 file loads with every field and no salts; salts survive encoding
- with the restore line changed back to salt 0 the test fails (2 of 4 failed), so it catches
  the regression
- `./gradlew :ktproto-testing:test :ktproto-session:test :ktproto-client:test`: client 40,
  session 34, testing 6 tests, no failures
- `./gradlew build`: 148 tests, 0 skipped, 0 failed

## left

- the salt of a key is not refreshed while the app is closed; a start after the stored future
  salts expired still costs one `bad_server_salt`
