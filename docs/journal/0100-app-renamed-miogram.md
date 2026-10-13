# 0100. the app is called miogram

## what

- README, AGENTS and PLAN (M11 and its items) call the app built on the library Miogram; the
  repository folder `ktproto-poc` and the `includeBuild("../ktproto")` paths stay as they are
- old journals and PROGRESS entries are history and keep the old name

## why

the app in `ktproto-poc` was renamed to Miogram (its launcher name and gradle project); the
library's docs should name it the same way

## verification

docs only, nothing to build. `grep -n "proof-of-concept" README.md AGENTS.md docs/PLAN.md` shows
only the M11 title, which now says it is Miogram
