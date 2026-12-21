# 0270. telegram's clock for apps

## what

- `MtProtoSession.timeOffsetMillis`: how far the server's clock is ahead of this device's, in ms, the offset of the
  session's msg_id generator (set by the key exchange's `server_time`, by `bad_msg_notification` 16 and 17 from the
  server's msg_id, moved forward by later server msg_ids)
- `TelegramClient.timeOffsetMillis`: the home dc main session's offset, the last one read while the client has no such
  session, 0 before the first. it reads the session map under the client's monitor and a volatile field, so any thread
  may call it without suspending
- testing: `FakeTelegramServer.clockOffsetSeconds` moves the fake's whole clock: its msg_ids, the `server_time` of a key
  exchange, the check of a client's msg_id (bad msg 16 and 17), future salts, temporary key lifetimes and `expires_at`,
  and `help.getConfig`'s `date` and `expires` as before (`nowMillis()`). with 0, the default, nothing changes

## why

the app compares telegram's dates with now: a story's `expire_date`, and where a message on its way goes among the
others. the device's clock can be minutes off, so a story looked expired too early or too late and an outgoing message
was placed by the device's time. the session knew telegram's time all along, only nothing outside it could read it

## based on

- https://core.telegram.org/mtproto/description#message-identifier-msg-id
- https://core.telegram.org/mtproto/service_messages_about_messages#notice-of-ignored-error-message

## verification

```
/tmp/standalone-gradle.sh /Users/ian/miogram/wt/ktp-cache :ktproto-session:test --tests '*FakeServerSessionTest*' \
  :ktproto-client:test --tests '*TelegramClientTest*' --tests '*UpdatesManagerTest*' --continue
BUILD SUCCESSFUL in 2m 4s
FakeServerSessionTest: tests="59" skipped="0" failures="0" errors="0" (theTimeOffsetFollowsTheServersMsgId among them)
TelegramClientTest: tests="44" skipped="0" failures="0" errors="0" (theTimeOffsetIsTheHomeSessionsAndZeroBeforeOne,
  and aServerClockBehindTheDeviceFetchesTheConfigOnce with the whole fake clock two hours behind)
UpdatesManagerTest: tests="56" skipped="0" failures="0" errors="0"
```

the app was not built here: the integration builds it with this tree (the api only grows)

## left

- the app's build against this tree (`../ktproto-poc`) runs at the integration
