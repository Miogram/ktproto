# 0119. results in the protocol log by name only

## what

- `MtProtoSession` logs a decoded rpc result as `<- result <constructor>` (`resultName`: the
  constructor of a tl object, `vector of N` for a vector, a bool as `true` / `false`, the class
  name of anything else) unless `SessionConfig.logRequestBodies` is on; with it the line keeps
  the first 300 characters of `toString` as before
- the kdoc of `logRequestBodies` says it covers results too; AGENTS.md's trap about the log as well

## why

security audit of 5 november 2026 (Miogram `docs/SECURITY.md`, medium): the result line ignored
`logRequestBodies` and printed the start of every result whenever a logger was set. Miogram always
sets one and ships the log in the zip a user shares, so it held what the hidden fields of journal
0116 did not cover: the 2fa hint from `account.getPassword`, exported invite links (bearer
secrets), ips and places of the other sessions from `account.getAuthorizations`, and the texts of
every history page. a constructor name is what the log is read for; the bodies are there for a
developer who turns them on

## based on

- https://core.telegram.org/mtproto/security_guidelines (nothing on logs; the audit's finding)

## verification

```
./gradlew :ktproto-api:test --tests '*HiddenFieldsTest*' --tests '*ApiSchemaTest*' :ktproto-mtproto:test :ktproto-session:test --tests '*FakeServerSessionTest*' --tests '*RequestNameTest*'
BUILD SUCCESSFUL in 1m 33s
FakeServerSessionTest tests=27 failures=0, RequestNameTest 4/0
```

`FakeServerSessionTest.resultsAreLoggedByNameUnlessBodiesAreOn`: `<- result NearestDc` by default,
`<- result NearestDc(country=ZZ, ...)` with `logRequestBodies`. `RequestNameTest.resultsShowTheirConstructorOnly`:
an exported invite as `ChatInviteExported`, a vector, a bool, null, a string as `String`

## left

- the hidden fields of `toString` grow in journal 0120 for those who turn the bodies on
