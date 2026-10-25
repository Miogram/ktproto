# 0105. a 72 % branch coverage bound

## what

- the aggregated kover rule (`ktproto.coverage`) keeps its 80 % line bound and gets a 72 %
  branch bound (`minBound(72, CoverageUnit.BRANCH)`), so `:koverVerify` in
  `scripts/check-all.sh` fails when branch coverage drops below it
- no new tests: branch coverage was 73.0 % already after journal 0104

## why

the item "branch coverage back to 72 %" of the app's todo list; the number held, now the build
keeps it

## based on

- the kover gradle plugin's verification rules (`minBound` with a `CoverageUnit`)

## verification

```
scripts/check-all.sh --no-integration
exit 0
BUILD SUCCESSFUL in 4m 14s
cn.ellerotta.ktproto.client                   lines  93.5% (2189/2342)  branches  71.6% (1749/2443)
cn.ellerotta.ktproto.session                  lines  92.6% (848/916)  branches  73.6% (436/592)
TOTAL                                         lines  94.0% (3700/3936)  branches  73.0% (2500/3425)
TOTAL                                         tests   296  skipped   1  failed   0
```

## left

- the client package is at 71.6 % on its own; the bound is on the total
