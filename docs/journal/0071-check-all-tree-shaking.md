# 0071. check-all fails with the tree-shaking report

## what

`scripts/check-all.sh` ran `tree-shaking-report.py` on the left of `&&`, which `set -e` does not
check, so a failed report only dropped the `tree shaking: ok` line and the script still exited 0
(journal 0070). the report now runs as its own command

## why

a tree-shaking regression (journal 0070: `Config` kept by r8) passed the one command meant to
catch it

## based on

- bash `set -e`: a failing command that is part of an `&&` list does not end the script

## verification

a copy of the script with the gradle and summary steps disabled, run against a stub report that
exits 1 and then against the real report:

```
failing report -> exit 1
passing report -> exit 0
```

## left

nothing
