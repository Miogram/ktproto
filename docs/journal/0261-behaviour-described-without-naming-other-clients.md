# 0261. behaviour described without naming other clients

## what

- the KDoc and comments of `ktproto-client`, `ktproto-session` and `ktproto-transport` (main and test sources) and
  `scripts/update-schema.py` say what a rule does and why (the server's limits, the spec, what a slow or lossy link
  needs) instead of which other client does the same; the api reference built from them (`./gradlew docs`) no longer
  names one either
- `AGENTS.md`, `CHANGELOG.md`, `docs/ARCHITECTURE.md`, `docs/NOTES.md`, `docs/PROTOCOL.md`, decisions 0006 and 0007 and
  the journals that compared ktproto with other clients' sources are reworded the same way; source lists keep their
  core.telegram.org and rfc links and drop the other clients' files. journal 0252's comparison table keeps ktproto's own
  rows
- no code changes: only comments, KDoc and markdown

## why

the repository and its documentation site (ktproto.miogr.am) are public. after journals 0259 and 0260 the guides were
clean, but eight api reference pages and the notes, changelog and journals still named other clients and telegram's own
apps. a behaviour stands on the spec and on what the library measured, not on another client's code

## based on

- https://core.telegram.org/api (the pages each reworded passage now cites: /api/files, /api/pfs, /api/updates,
  /api/errors, /constructor/updateDcOptions, /mtproto/description)

## verification

a case-insensitive `git grep` of the whole repository for the names of other clients, their source files and the
phrase "official client/app" finds nothing after the change; before it, 221 lines in 75 files (`kotlin-stdlib` in the
gradle verification metadata left out)

compiled on the build pc (`~/ktdocs/ktproto`, under the pc slot lock):

```
./gradlew -q compileKotlin compileTestKotlin
(no output, exit 0)
```

## left

- the published site is rebuilt and redeployed from this commit; the live pages are grepped for the same names
