# 0164 - ktproto from maven local only, credentials in one step, a checked wrapper checksum

findings L24 to L27 of the security review of 18 november 2026 (`docs/11-18-sec-review.md`)

## what

- L24: `samples/maven-consumer` takes `cn.ellerotta.ktproto` from maven local only
  (`exclusiveContent`), and the readme shows apps the same; maven central can no longer serve the
  group when maven local lacks a version
- L25: the integration job of `ci.yml` gives `TELEGRAM_API_ID` and `TELEGRAM_API_HASH` to the
  integration test step only, not to the checkout, java and gradle actions, and that step runs on
  `main` only, not on any pushed branch
- L26: `integrationTest` passes the api id and hash to the test jvm in its environment, not as
  `-D` system properties on its command line; `TestDcs` reads the environment
- L27: `scripts/update_deps.py` writes a new `distributionSha256Sum` only if the published file is
  64 hex characters, and `rewrite_wrapper` refuses anything else; one more self test case

## why

- the group was resolved through maven local and then maven central with no filter, so whoever
  could publish under it there would be picked for a version missing locally
- job-wide secrets reach every action of the job and the job ran for every pushed ref, so a
  collaborator's branch or a compromised action could read them
- a jvm's command line is readable by every local user of the machine
- a compromised or broken download origin could have written html or anything else into the
  wrapper's checksum

## verification

```
python3 -I scripts/update_deps.py --self-test
  self test: 35 cases pass
scripts/check-published.sh   (the consumer build, run again with --rerun-tasks)
consumer ok: ktproto 0.4.7-38f575a-dirty, layer 229, dc 2, user 2234
BUILD SUCCESSFUL in 2s
./gradlew :integration-tests:integrationTest   (no credentials, no route to the test dcs here)
ClientIT > configGzipAndPhoneMigration() SKIPPED
ClientIT > loginMessagesAndFiles() SKIPPED
AuthKeyExchangeIT: 6 failed, "timed out waiting for the server": the review machine cannot reach
the telegram test dcs, these tests take no credentials
```

the first run of the consumer failed once in kotlin's classpath snapshot transform ("could not
isolate parameters") and passed on the next run with and without this change

## left

the ci change runs on github only
