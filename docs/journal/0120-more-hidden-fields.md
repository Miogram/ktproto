# 0120. hints, links, addresses and texts hidden in toString

## what

- the generator's hidden field names (journal 0116) also cover `hint`, `email_unconfirmed_pattern`,
  `login_email_pattern`, `link`, `url`, `access_hash`, `ip` and `message`: their `toString` reads
  `<hidden>` in every constructor and function of every schema
- `ApiSchemaTest` and `HiddenFieldsTest` expect `accessHash=<hidden>`; a new case checks
  `account.password`, `chatInviteExported`, `authorization`, `webPageEmpty` and `message`

## why

security audit of 5 november 2026 (Miogram `docs/SECURITY.md`, medium, library half of "the shared
log holds rpc results the redaction does not cover"): with bodies logged these fields put the 2fa
hint, invite links (bearer secrets), urls, the ips of other sessions and message texts into the
log. journal 0116 kept access hashes on purpose; the audit asks for them too, since a log a user
shares should not let anyone address that user's peers, and the protocol log still names peers by
their ids. Miogram's `LogRedaction` takes the same list for its own lines

## based on

- https://core.telegram.org/constructor/account.password, /constructor/chatInviteExported,
  /constructor/authorization

## verification

```
./gradlew -p build-logic test
BUILD SUCCESSFUL in 12s
KotlinGeneratorTest tests=10 failures=0

./gradlew :ktproto-api:test --tests '*HiddenFieldsTest*' --tests '*ApiSchemaTest*' :ktproto-mtproto:test :ktproto-session:test --tests '*FakeServerSessionTest*' --tests '*RequestNameTest*'
BUILD SUCCESSFUL in 1m 33s
api HiddenFieldsTest tests=4 failures=0, ApiSchemaTest 7/0, mtproto HiddenFieldsTest 2/0,
AuthKeySampleGoldenTest 7/0, GeneratedRoundTripTest 1/0
```

## left

- `email` and names stay visible as in journal 0116
