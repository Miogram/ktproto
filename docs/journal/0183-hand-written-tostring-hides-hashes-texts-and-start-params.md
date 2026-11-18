# 0183. hand-written tostring hides hashes, texts and start params

## what

- `ChannelUpdateState.toString` prints `accessHash=<hidden>`, so an `UpdateState` in a log carries
  no channel access hash
- `PushNotification.toString` prints the type, the ids, the flags, the badge and the sound; the
  `loc_args` (sender names, chat titles, message texts) only as their count, and `message`,
  `custom` and `raw` as `<hidden>`
- `TelegramLink.Username` (`start`, `startGroup`), `MainWebApp`, `WebApp` and `AttachMenu`
  (`startParameter`) hide the bot start parameters, which carry referral codes and the state a
  bot hands out
- review L23 ticked

## why

review L23 of 18 november 2026: the data class `toString` of these hand-written classes printed
channel access hashes, push texts and bot start parameters when an app logged them

## based on

- https://core.telegram.org/api/push-updates#notification-structure
- https://core.telegram.org/api/links#bot-links
- https://core.telegram.org/api/links#main-mini-app-links
- `docs/11-18-sec-review.md` L23

## verification

new test `SecretsInToStringTest.startParametersChannelAccessHashesAndPushTextsAreHidden`, first
against `Push.kt`, `Links.kt` and `UpdateState.kt` of HEAD:

```
$ ./gradlew :ktproto-client:test --tests '*SecretsInToStringTest'
SecretsInToStringTest > startParametersChannelAccessHashesAndPushTextsAreHidden() FAILED
3 tests completed, 1 failed
BUILD FAILED in 8s
```

with the change:

```
$ ./gradlew :ktproto-client:test --tests '*SecretsInToStringTest' --tests '*LinksTest' --tests '*PushTest'
BUILD SUCCESSFUL in 6s
```

`SecretsInToStringTest` 3, `LinksTest` 4, `PushTest` 14, none skipped or failed

## left

- draft texts of links (`Username.text`, `PhoneNumber.text`, `Share.text`) and passport request
  parameters are still printed
