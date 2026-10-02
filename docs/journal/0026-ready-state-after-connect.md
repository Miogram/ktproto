# 0026. report ready as soon as connect returns

## what

`TelegramClient.connect()` now sets `state` to `Ready` after `help.getConfig` succeeds, unless a
newer state was already set

## why

`state` is driven by a watcher coroutine; under load it could still say `Connecting` when
`connect()` had returned. `TelegramClientTest.connectFetchesConfigAndWrapsTheFirstCall` failed
once during a full `scripts/check-all.sh` run for that reason

## verification

`scripts/check-all.sh --no-integration`: 134 tests, 1 skipped, 0 failed
