# 0070. config refresh kept out of apps that never connect

## what

- the lazy `help.getConfig` refresh of journal 0065 runs through a function that `connect()`
  sets; `sessionFor` calls it only when it is set, so `GetConfig` and `Config` are referenced
  from `connect()` and the file code only, as before

## why

`scripts/tree-shaking-report.py` failed after journal 0065: `sessionFor`, on the path of every
call, called `invoke(GetConfig)` directly, so r8 kept `Config` in the probe, which never calls
`connect()` (ADR 0002). `scripts/check-all.sh` printed no `tree shaking: ok` line but still
exited 0, because the report runs as the left side of `&&`

## based on

- ADR 0002 (no common path may reference unused schema classes)
- https://core.telegram.org/api/datacenter (the refresh itself, journal 0065)

## verification

- before: `scripts/tree-shaking-report.py`: exit 1, `cn.ellerotta.ktproto.api.types.Config: kept
  (UNEXPECTED)`
- after: `./gradlew :ktproto-client:test --tests '*DownloadTest' --tests '*UploadTest' --tests
  '*TelegramClientTest' :samples:r8-probe:assembleRelease :samples:r8-probe:assembleDebug`: 46
  tests, 0 failed; `scripts/tree-shaking-report.py`: exit 0, `Config: removed (ok)`

## left

- `scripts/check-all.sh` does not fail when the report fails (not changed here)
