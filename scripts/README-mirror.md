# public mirror

`scripts/publish-mirror.sh` builds the public copy of ktproto in a separate git repository
(`../ktproto-public` by default, created on the first run). it is never pushed by the script.
every run adds one commit, `Update to X.Y.Z` (`Initial commit` for the first), on top of the
mirror's own history; nothing of this repository's history is copied.

```sh
scripts/publish-mirror.sh                                  # HEAD, version from gradle.properties
scripts/publish-mirror.sh --ref v0.5.0 --out ~/src/ktproto-public
scripts/publish-mirror.sh --skip-build                     # no verification build
MIRROR_GRADLE=/tmp/kt-gradle.sh scripts/publish-mirror.sh  # gradle through a wrapper script
```

options: `--ref` (default `HEAD`), `--out`, `--version` (default `version` in `gradle.properties`
at the ref), `--docs-url` (default `ktproto.docs.url` in `gradle.properties` at the ref),
`--skip-build`. needs python 3, git and, for the verification build, the android sdk (`sdk.dir`
in `local.properties` or `ANDROID_HOME`).

what it does, in order (any failure stops it before the commit and restores the mirror):

1. `git archive` of the ref, so uncommitted and ignored files never reach the mirror. the ref
   must have the GNU GPL version 3 `LICENSE` and a `// LAYER N` line in `schema/api.tl`.
2. removes everything matching `mirror-exclude.txt`: `docs/`, `scripts/`, `.github/`,
   `.forgejo/`, `assets/`, `AGENTS.md`, `CHANGELOG.md`, every `README.md` (the module notes cite
   internal documents; the documentation site is the public one), `schema/source.txt`,
   `samples/maven-consumer/`, journals, agent files, `local.properties`, keystores and key files,
   `.DS_Store`, `hs_err*`. every project in `settings.gradle.kts` must still be there.
3. strips all comments (line, block, kdoc) from `.kt`, `.kts`, `.java`, javascript and
   typescript, `.css`, `.vue`, `.xml`, `.pro`, `.toml`, `.properties` and `.gitignore` files with
   a lexer per language (`mirror_tool.py`): strings, raw strings, string and template literals,
   regex literals, char literals and backtick names are kept as they are, and so are the
   VitePress region markers `// #region name` and `// #endregion name` alone on their line, which
   the guides import from `docs-samples`. a leading comment that mentions a copyright or license
   is kept. lines left empty are dropped and blank-line runs collapsed (never inside strings);
   the non-comment content of every file is checked to be unchanged. `mirror_tool.py selftest`
   runs first.
4. writes `README.md` from `scripts/mirror/README.md` (`@VERSION@`, `@LAYER@`, `@DOCS_URL@`) and
   `NOTICE` from `scripts/mirror/NOTICE` (`@YEAR@` of the commit, `@AUTHOR@` this repository's
   `user.name`). new third-party material goes into that `NOTICE`.
5. secret scan of the whole tree, inside jars too: google api keys, bot tokens, github tokens,
   private keys, signing passwords, key files, lan addresses, internal references (journal
   numbers, `AGENTS.md`, the internal documents under `docs/`), every key, hash, token and
   password value of this repository's `local.properties` and `~/.gradle/gradle.properties`, and
   the values of the environment's `TELEGRAM_*`, `ORG_GRADLE_PROJECT_*` and token, password and
   secret variables.
6. replaces the mirror's tracked files; unless `--skip-build`, runs `./gradlew build` there with
   everything but the tests and the coverage bound (`-x test -x testDebugUnitTest -x koverVerify`) and removes
   the ignored build output again; then commits with this repository's `user.name` and
   `user.email`.

the mirror refuses to run over uncommitted changes in it and refuses a version equal to its last
commit. to redo the last release: `git -C ../ktproto-public reset --hard HEAD~1`, then run again.

## stripped sources jars

the published sources jars carry the same stripped sources: `stripSourceComments` in every
`ktproto-*` module (`build-logic/.../publish/StripCommentsTask.kt`) copies the main sources
(generated ones included) to `build/stripped-sources` and strips their kotlin files in the build itself
(`KotlinComments.kt`, a port of the kotlin part of `mirror_tool.py strip` with the same rules and the
same check that the code is unchanged); `sourcesJar` (jvm modules) and `sourceReleaseJar`
(`ktproto-android`) take that copy instead of the originals. publishing needs no python; a change to
the kotlin rules of one goes into the other.
