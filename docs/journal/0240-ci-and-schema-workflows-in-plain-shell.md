# 0240. the ci and schema workflows in plain shell

## what

`.github/workflows/ci.yml` and `schema.yml` ran no job since the Miogram organisation allows only local actions: every
push ended in `startup_failure` (they used `actions/checkout`, `actions/setup-java`, `gradle/actions/setup-gradle`,
`actions/upload-artifact`, `actions/setup-python`). both are plain shell now, as `publish.yml`:

- checkout: `git init`, then `git fetch --depth 1` of `$GITHUB_SHA` with `GITHUB_TOKEN` (a push and a pull request alike)
- jdk: the runner's `JAVA_HOME_17_X64`; android: the runner's sdk with `platforms;android-37.0`, `sdk.dir` in
  `local.properties`; python: the runner's `python3`
- ci keeps what it checked: `scripts/check-all.sh --no-integration` on every push and pull request, the integration tests
  against telegram's test servers on main. the reports are no longer an artifact (no upload action); a failed check
  prints the test summary and the failures of each failed test report into the log
- schema keeps its two weekly checks: the pinned source changed, core.telegram.org publishes a newer layer
- gradle runs without a cache between runs (no setup-gradle), so every run downloads its dependencies

## why

ci and the schema check have not run on github since the organisation's policy

## based on

- https://docs.github.com/en/actions/writing-workflows/choosing-what-your-workflow-does/store-information-in-variables#default-environment-variables
- https://github.com/actions/runner-images/blob/main/images/ubuntu/Ubuntu2404-Readme.md (`JAVA_HOME_17_X64`, android sdk, python 3)

## verification

```
actionlint 1.7.12 .github/workflows/*.yml
(no findings)
grep -rn "uses:" .github/workflows/
(nothing)
```

## left

- the first run on github (the integrator pushes and watches it)
