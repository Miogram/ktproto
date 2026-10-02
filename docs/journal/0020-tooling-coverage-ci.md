# 0020. add one-command checks, coverage and ci

## what

- `ktproto.coverage` convention plugin applied to the root project: aggregated kover report of
  the library modules, generated schema packages and the test fixtures excluded so the number
  reflects hand-written code; `koverVerify` requires at least 80 % line coverage
- `scripts/coverage-summary.py`: line and branch coverage per package from the kover xml
- `scripts/check-all.sh`: build-logic tests, `./gradlew build`, coverage and its verification,
  the r8 probe and the tree-shaking report, integration tests (unless `--no-integration`), and
  both summaries
- `.github/workflows/ci.yml`: the same on every push and pull request; the integration job runs
  on pushes with `TELEGRAM_API_ID` / `TELEGRAM_API_HASH` repository secrets
- kover instrumentation disabled for `integrationTest`, otherwise `build` pulled the integration
  tests in through the per-module kover tasks

## verification

```
systemd-run --user --scope -p MemoryMax=7G scripts/check-all.sh
tree shaking: ok (build/reports/tree-shaking.md)
cn.ellerotta.ktproto.client      lines  93.7% (252/269)  branches  63.2% (86/136)
cn.ellerotta.ktproto.crypto      lines  96.4% (242/251)  branches  78.4% (152/194)
cn.ellerotta.ktproto.session     lines  87.8% (513/584)  branches  66.6% (213/320)
cn.ellerotta.ktproto.tl          lines  97.8% (175/179)  branches  78.7% (74/94)
cn.ellerotta.ktproto.transport   lines  98.9% (185/187)  branches  88.2% (67/76)
TOTAL                            lines  93.0% (1367/1470)  branches  72.2% (592/820)
TOTAL                            tests 126  skipped 1  failed 0
real 2m18s
```

the ci workflow was not run here (no remote repository); it uses the same script

## left

nothing
