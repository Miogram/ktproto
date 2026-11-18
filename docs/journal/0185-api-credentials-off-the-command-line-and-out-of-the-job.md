# 0185. api credentials off the command line and out of the job

## what

- `.github/workflows/ci.yml`: `TELEGRAM_API_ID` and `TELEGRAM_API_HASH` are set on the one step that
  runs `:integration-tests:integrationTest` instead of the whole job, so checkout, setup-java and
  setup-gradle never see them; the job runs only for pushes to `main`, not for every pushed branch
- `integration-tests/build.gradle.kts` hands the id and hash to the test jvm as environment
  variables instead of `-Dtelegram.apiId` / `-Dtelegram.apiHash` system properties; `Credentials`
  in `TestDcs.kt` reads `System.getenv`. where they come from is unchanged: the environment or
  `telegram.apiId` / `telegram.apiHash` in `local.properties`
- review L25 and L26 ticked

## why

review of 18 november 2026:

- L25: job-wide secrets reached every action of the job, and the job ran on any pushed ref
- L26: a system property is on the java command line of the test worker, which any local user can
  read with `ps`; the environment of a process is readable only by its owner and root

## based on

- https://docs.github.com/en/actions/security-for-github-actions/security-guides/security-hardening-for-github-actions#using-secrets
- https://docs.github.com/en/actions/writing-workflows/workflow-syntax-for-github-actions#jobsjob_idstepsenv
- `docs/11-18-sec-review.md` L25, L26

## verification

the workflow parsed (ruby's yaml), the secrets only on the last step:

```
$ ruby -ryaml -e 'd=YAML.load_file(".github/workflows/ci.yml"); j=d["jobs"]["integration"]; p j["if"]; p j["env"]; p j["steps"].map{|s| s["env"]}'
"github.event_name == 'push' && github.ref == 'refs/heads/main'"
nil
[nil, nil, nil, {"TELEGRAM_API_ID"=>"${{ secrets.TELEGRAM_API_ID }}", "TELEGRAM_API_HASH"=>"${{ secrets.TELEGRAM_API_HASH }}"}]
```

```
$ ./gradlew :integration-tests:compileIntegrationTestKotlin
BUILD SUCCESSFUL in 3s
```

the integration tests themselves were not run (they reach the telegram test servers)

## left

- a collaborator who can push can still change the workflow on `main` itself; keeping the secrets
  in a github environment whose deployment rule allows only `main`, with required reviewers, is a
  repository setting outside the tree
