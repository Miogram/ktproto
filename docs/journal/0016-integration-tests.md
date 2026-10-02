# 0016. add integration tests against the telegram test servers

## what

new module `integration-tests` with a separate source set and the task `integrationTest` (not
part of `check`). credentials come from `TELEGRAM_API_ID` / `TELEGRAM_API_HASH` or
`local.properties` and are never committed; tests that need them are skipped without them

## based on

- https://core.telegram.org/api/auth (test dcs, test phone numbers)
- https://core.telegram.org/api/obtaining_api_id ("we have included a sample api id with the
  code ... not suitable for apps released to end-users")
- tdesktop `docs/api_credentials.md` (published test-only credentials, used locally only)

## verification

```
./gradlew :integration-tests:integrationTest
AuthKeyExchangeIT > keyExchangeOnEveryTestDc() PASSED        (dc1, dc2, dc3)
AuthKeyExchangeIT > keyExchangeOverEveryTransport() PASSED   (6 transport variants on dc2)
AuthKeyExchangeIT > encryptedSessionRpcs() PASSED            (ping, get_future_salts)
ClientIT > configGzipAndPhoneMigration() PASSED
ClientIT > loginMessagesAndFiles() SKIPPED                   (PHONE_CODE_INVALID)
```

observed on the real servers: the test rsa key fingerprint `b25898df208d2603`,
`new_session_created`, 32 future salts, `help.getConfig` with `test_mode=true` and dcs
`[1, 2, 3]`, two `gzip_packed` results (312 and 4112 bytes), 235 countries, and
`PHONE_MIGRATE_3` followed by a key exchange on dc3 and a successful `auth.sendCode` there

## left

the login part is blocked by the server, see 0017
