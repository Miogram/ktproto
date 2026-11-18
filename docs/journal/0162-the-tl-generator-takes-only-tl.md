# 0162 - the tl generator takes only tl

finding M3 of the security review of 18 november 2026 (`docs/11-18-sec-review.md`)

## what

- `TlParser.parse`: a line, once its `//` comment is gone, may hold only letters, digits and
  `_ . # : ? < > { } ! % * [ ] = ; -` and spaces, or the build fails naming the line
- `TlParser.parseLine` and `parseType`: combinator, parameter, flags field and type names must be
  identifiers (one namespace dot at most), a flag bit is 0 to 31, and `*`, `[`, `]` appear only in
  the built-in lines without a constructor id, which are skipped
- `KotlinGenerator`: the kdoc of a combinator refuses a line with `/`, a backtick, `$`, a quote, a
  backslash or a line break, a second check where the text becomes source
- `scripts/update-schema.py`: every downloaded schema (api, mtproto, end-to-end) is checked
  against the same characters before it is written; an update with anything else stops

## why

the generator copied the whole schema line into a kdoc comment and the parser took any characters
in a result type: a line with `*/` ended the comment and the rest became kotlin source of
`ktproto-api`. the api schema is pinned to a third-party repository (`schema/source.txt`), so its
owner, or anyone who gets a layer bump merged, could have put code into the library. the committed
schemas hold nothing of the kind

## based on

- https://core.telegram.org/mtproto/TL
- https://core.telegram.org/mtproto/TL-formal

## verification

new tests in `TlParserTest`: `refusesLinesThatCouldLeaveTheGeneratedComment` (`*/`, a backtick,
`$`, a quote, a backslash escape, parentheses), `refusesNamesAndTypesOutsideTheGrammar` and
`theCommittedSchemasPass` (api, mtproto and secret schemas of the tree)

```
./gradlew -p build-logic test
BUILD SUCCESSFUL in 956ms
TEST-cn.ellerotta.ktproto.build.tl.KotlinGeneratorTest.xml: tests="11" skipped="0" failures="0"
TEST-cn.ellerotta.ktproto.build.tl.TlParserTest.xml: tests="10" skipped="0" failures="0"
./gradlew :ktproto-api:compileKotlin :ktproto-mtproto:compileKotlin :ktproto-secret:compileKotlin --rerun-tasks
BUILD SUCCESSFUL in 54s
ktproto-api/build/reports/tl/tl-generation.txt: skipped: (empty)
```

the script's check, run against the committed schemas and one hostile line:

```
schema/api.tl ok
schema/mtproto.tl ok
schema/secret.tl ok
refused: t: line 1 is outside the tl grammar: 'a#1 = X */ x;'
```

## left

nothing
