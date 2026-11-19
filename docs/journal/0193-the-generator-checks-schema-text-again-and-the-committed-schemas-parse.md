# 0193. the generator checks schema text again, and the committed schemas parse

## what

- `KotlinGenerator` refuses a combinator whose schema line holds `/`, a backtick, `$`, a quote, a
  backslash or a line break before it writes the line into a kdoc (`IllegalArgumentException`,
  "schema line not fit for a comment"); the parser refuses those already (journal 0180), the
  generator no longer relies on it alone
- `TlParserTest.theCommittedSchemasPass` parses `schema/api.tl`, `mtproto.tl` and `secret.tl`, so a
  grammar change that would refuse a committed line fails the parser's tests, not only the build of
  a module

## why

schema text reaches generated source in two places that trust each other: a future change of the
parser, or a `TlSchema` built some other way, should not be enough to put text after a `*/` into
the library's code (review M3)

## based on

- ported from PR #1 by wqzw (`KotlinGenerator.kt` kdoc check, `TlParserTest.theCommittedSchemasPass`)
- `docs/11-18-sec-review.md` M3, journal 0180
- https://core.telegram.org/mtproto/TL

## verification

new tests `KotlinGeneratorTest.aLineThatCouldLeaveTheKdocIsRefusedByTheGeneratorToo` (a parsed
combinator whose line is replaced by one with `*/`, a backtick, or quotes and `$`) and
`TlParserTest.theCommittedSchemasPass`.

against the generator before the change (a worktree of the previous commit with the new tests):

```
$ ./gradlew -q -p build-logic test --tests "*KotlinGeneratorTest*" --tests "*TlParserTest*"
aLineThatCouldLeaveTheKdocIsRefusedByTheGeneratorToo(): config#1 x:int = Config; */ fun x() {} /**. Expected an exception of class java.lang.IllegalArgumentException to be thrown, but was completed successfully
23 tests completed, 1 failed
BUILD FAILED in 3s
```

(`theCommittedSchemasPass` passes before and after: it guards the grammar, nothing was broken)

with the change:

```
$ ./gradlew -q -p build-logic test
(no output, exit 0)
```

`build-logic` 26 tests (`KotlinGeneratorTest` 14, `TlParserTest` 9, `VersionSourceTest` 3), none
skipped or failed

## left

- nothing
