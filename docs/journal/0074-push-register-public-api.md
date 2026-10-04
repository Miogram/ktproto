# 0074. registerPushDevice without an internal type

## what

`registerPushDevice` lost its `random: RandomSource` parameter; the secret comes from
`SecureRandomSource` inside. `RandomSource` is `@InternalKtprotoApi`, so the default argument
made every call from an app an opt-in error

## why

the library modules opt in to the internal api module-wide, so `PushTest` compiled; the app
build was the first caller outside and failed with `OPT_IN_USAGE_ERROR`

## based on

- ADR 0003 (internal api marker)

## verification

```
cd ../ktproto-poc && ./gradlew :app:testSandboxDebugUnitTest --tests 'app.miogram.PushFlowTest'
e: TelegramRepository.kt:984:18 This is an internal ktproto API shared between modules; it may change without notice.
(after the change)
tests="1" skipped="0" failures="0" errors="0"
./gradlew :ktproto-client:test --tests 'cn.ellerotta.ktproto.client.PushTest'
tests="9" skipped="0" failures="0" errors="0"
```

## left

nothing
