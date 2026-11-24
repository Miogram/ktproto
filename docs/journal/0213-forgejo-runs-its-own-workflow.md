# 0213. forgejo runs its own workflow

## what

`.forgejo/workflows/ci.yml`: on every push to the project's forgejo, the build pc's runner (label `forge`, host mode)
checks the pushed commit out into `~/ci/ktproto-lib` and runs `scripts/check-all.sh --no-integration`, as github's
`check` job does. forgejo reads `.forgejo/workflows` when it exists and then leaves `.github/workflows` alone, so the
github workflows stay as they are for github

## why

forgejo ran `.github/workflows/ci.yml` and `schema.yml` and warned on every push that their `permissions` field is not
supported ("Use Authorized Integrations… instead"); their jobs ask for `runs-on: ubuntu-latest`, a label the build pc's
runner does not have, so they waited and never ran. the integration job needs the test servers' credentials, which live
on github only, and the weekly schema check needs nothing from the build pc: both stay github's

## based on

the app's `.forgejo/workflows/build.yml` (journal 0867 there): the same runner, token file and checkout by hand

## verification

- the push of this commit to forgejo starts `ci / check` on the runner with no workflow warning; its result is in the
  run's log

## left

- the library's ci on forgejo has no artifact upload: the reports stay in `~/ci/ktproto-lib/build/reports` on the pc
