# 0022. build the proof-of-concept app

## what

separate repository `../ktproto-poc` with its own journal: compose and material 3 expressive
app on `ktproto-android` through `includeBuild("../ktproto")`. connect to a test dc, key
exchange, `help.getConfig`, login, dialogs with avatars, chat, saved messages, downloads with
progress (files on another dc too), profile, log out, live protocol log

## why

milestone M11

## based on

- `ktproto-poc/docs/journal` 0001 to 0005
- `ktproto-testing` `FakeCluster` for the offline tests

## verification

- `./gradlew :app:assembleDebug :app:assembleDebugAndroidTest` in `ktproto-poc`: build successful
- `./gradlew :app:testDebugUnitTest`: 3 tests, 0 failures (offline, fake dcs)

## left

login on the real test dcs fails with `PHONE_CODE_INVALID` for the sample api ids (journal 0017)
