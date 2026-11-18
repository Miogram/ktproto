# 0186. wrapper checksum checked before it is written

## what

- `scripts/update_deps.py`: the downloaded `gradle-<version>-<kind>.zip.sha256` is taken only when it
  is 64 hex digits and nothing else (`wrapper_sha`, upper case is lowered); anything else leaves
  the wrapper alone with "the checksum download is not a sha-256". `rewrite_wrapper` refuses a
  checksum that is not 64 lower case hex digits with `ValueError`
- the self test covers both: 9 more cases (43 in all)
- review L27 ticked

## why

review L27 of 18 november 2026: the body of the checksum download was written into
`gradle-wrapper.properties` as it came. a compromised origin, or an html error page, could write
any text there, a line break included: the old `rewrite_wrapper` turned a "checksum" of
`<html>\ndistributionUrl=https\://evil.example/g.zip` into a second `distributionUrl` line

## based on

- https://docs.gradle.org/current/userguide/gradle_wrapper.html#configuring_checksum_verification
- `docs/11-18-sec-review.md` L27

## verification

the old `rewrite_wrapper` (from HEAD) with such a body:

```
$ python3 -c '… u.rewrite_wrapper("distributionUrl=https\\://services.gradle.org/distributions/gradle-9.8.0-bin.zip\ndistributionSha256Sum=x\n", "9.8.0", "9.9.0", "<html>\ndistributionUrl=https\\://evil.example/g.zip")'
'distributionUrl=https\\://services.gradle.org/distributions/gradle-9.9.0-bin.zip\ndistributionSha256Sum=<html>\ndistributionUrl=https\\://evil.example/g.zip\n'
```

with the change:

```
$ python3 scripts/update_deps.py --self-test
  self test: 43 cases pass
```

## left

- the script bumps `gradle-wrapper.properties` only; the wrapper jar is not regenerated (see
  journal 0187)
