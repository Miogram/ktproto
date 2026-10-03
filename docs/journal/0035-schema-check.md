# 0035. weekly schema check

## what

- `.github/workflows/schema.yml`: every monday at 06:00 utc and on demand, downloads
  `api.tl` and `mtproto.tl` with `scripts/update-schema.py` and fails with the changed files and
  the new layer line when `schema/` differs from the repository

## why

agents guide, p2 item 9: a new layer should be noticed without anyone checking by hand

## verification

- the job's steps run locally on 2026-10-03: `scripts/update-schema.py` fetched 2976 and 83
  lines, `git diff --quiet -- schema/` passed, telegram still serves layer 225
- the workflow parses as yaml (`check` job, 4 steps)
