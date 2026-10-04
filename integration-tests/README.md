# integration-tests

tests against the telegram test servers (149.154.175.10, 149.154.167.40, 149.154.175.117)

```
./gradlew :integration-tests:integrationTest
```

the task is not part of `check`. tests that need an api id read it from the environment
(`TELEGRAM_API_ID`, `TELEGRAM_API_HASH`) or from `local.properties`
(`telegram.apiId`, `telegram.apiHash`); without them those tests are skipped. never commit
credentials

- `AuthKeyExchangeIT`: key exchange on dc 1, 2 and 3; every transport, plain and obfuscated;
  `ping` and `get_future_salts` over the encrypted session; a temporary key bound with
  `auth.bindTempAuthKey` and used for a call, and a binding with a wrong nonce rejected with
  `ENCRYPTED_MESSAGE_INVALID`, and the next temporary key made on a second connection half an
  hour before the end (the session's clock moved) and bound without a reconnect (no api id
  needed)
- `ClientIT.configGzipAndPhoneMigration`: `help.getConfig`, `help.getNearestDc`,
  `help.getCountriesList` (gzip_packed), and a real `PHONE_MIGRATE_3` handled by the client
- `ClientIT.loginMessagesAndFiles`: test number login (`99966XYYYY`), sign up, send to saved
  messages, read history, dialogs, upload a profile photo and download it back; skipped when the
  server rejects the test code (see docs/NOTES.md)
