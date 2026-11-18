# 0180. strict tl grammar

## what

- `TlParser` takes a line only if it is made of `A-Z a-z 0-9 _ . # : ? % < > ! { } [ ] * = ;` and
  space, and checks every name against `[A-Za-z_][A-Za-z0-9_]*` (one namespace dot for combinator and
  type names): combinator, parameter, flags field, type parameter, `!X` and every type in a field or
  the result. a flag bit must be 0 to 31. so no `/`, `*/`, backtick, `$`, quote or backslash can reach
  the kdoc line or an identifier of the generated source
- `scripts/update-schema.py` checks every line of the three schemas against the same grammar
  (combinators with an id, the id-less built-ins and the vector line, comments, the two section
  markers) and refuses `*/`, backticks, `$`, `"` and `\` anywhere, before it writes any file; a bad
  line stops it with its file and number
- review M3 ticked

## why

review M3 of 18 november 2026: the whole schema line went into a kdoc comment and the result type
took any character, so a line with `*/` in a schema from the pinned third-party source could end
the comment and put its rest into `ktproto-api` as code

## based on

- https://core.telegram.org/mtproto/TL
- https://core.telegram.org/mtproto/TL-combinators
- `docs/11-18-sec-review.md` M3

## verification

the new test `TlParserTest.rejectsTextThatCouldEscapeIntoGeneratedSource` against the parser before
the change (the old `TlParser.kt` put back for the run):

```
$ ./gradlew -q -p build-logic test --tests '*TlParserTest*'
8 tests completed, 1 failed
FAILURE: Build failed with an exception.
```

with the change:

```
$ ./gradlew -p build-logic test
BUILD SUCCESSFUL in 2s
```

22 tests, 0 skipped, 0 failed in `build-logic/build/test-results/test`

the committed schemas still generate, nothing skipped:

```
$ ./gradlew :ktproto-api:generateTlSources :ktproto-mtproto:generateTlSources :ktproto-secret:generateTlSources --rerun-tasks
> Task :ktproto-secret:generateTlSources
> Task :ktproto-mtproto:generateTlSources
> Task :ktproto-api:generateTlSources
BUILD SUCCESSFUL in 24s
$ grep -A3 -i skipped ktproto-api/build/reports/tl/tl-generation.txt
skipped:
```

the script's check over the committed schemas and some bad lines (`check_tl` loaded from the script):

```
api ok
mtproto ok
secret ok
refused: t:1: refused character in: a#1 = A*/fun x(){};
refused: t:1: refused character in: a#1 x:string = "A";
refused: t:1: refused character in: a#1 = `A`;
refused: t:1: refused character in: a#1 = A$b;
refused: t:1: not a tl combinator: a#1 x:flags.32?int = A;
refused: t:1: not a tl combinator: a#1 x:int = Foo bar;
```

## left

- nothing for M3
