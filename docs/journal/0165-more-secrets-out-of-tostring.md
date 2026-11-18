# 0165 - more secrets out of tostring

findings L22 and L23 of the security review of 18 november 2026 (`docs/11-18-sec-review.md`),
the rest of L14 of the review of 10 november 2026

## what

- L22, generated `toString` (`KotlinGenerator`): hidden by name in every schema `encryption_key`
  and `encryption_iv` (cdn redirects), `invite_hash`, `chat_invite_hash`, `invite_link`,
  `start_param`, `payload`, `bot_payload`, `digital_credential_payload`, `match_code(s)`,
  `beginning` (the start of an sms word or phrase code), `receipt`, every name ending in `slug`, and
  `hash` when it is a string (invite and confirmation hashes; `hash:long` is a cache key and stays)
- L23, hand-written `toString`: `ChannelUpdateState` hides the access hash; `PushNotification`
  prints the number of `locArgs`, whether there is a `message`, and only the keys of `custom` and
  `raw`; the links `Username` (`start`, `startGroup`), `MainWebApp`, `WebApp`, `AttachMenu`
  (`startParameter`), `Invoice` (`slug`) and `Passport` (only the parameter names) hide theirs.
  equality stays the data classes'

## why

with request-body logging on, a cdn redirect printed the key and iv of every file it serves, and
invite hashes and gift slugs, which are bearer secrets, went into the log; an app that logs an
update state, a push or a parsed link printed channel access hashes, message texts and bot start
parameters (referral and login payloads)

## verification

new tests: `HiddenFieldsTest.cdnKeysInviteHashesSlugsAndStartParametersAreHidden`,
`SecretsInToStringTest.channelAccessHashesAndPushContentsAreHidden` and six more links in
`theBearerSecretsOfLinksAreHidden`

```
./gradlew -p build-logic test
BUILD SUCCESSFUL in 5s
./gradlew :ktproto-api:test --tests '*HiddenFieldsTest' --tests '*ApiSchemaTest' :ktproto-client:test --tests '*SecretsInToStringTest' --tests '*LinksTest' --tests '*PushTest'
BUILD SUCCESSFUL in 1m 25s
scripts/test-summary.py
ktproto-api (test)                            tests    13  skipped   0  failed   0
ktproto-client (test)                         tests    20  skipped   0  failed   0
```

## left

a field named like nothing on the lists still prints; the lists follow the schema by name
