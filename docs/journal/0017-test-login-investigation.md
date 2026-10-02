# 0017. investigate the test number login failure

## what

`auth.signIn` with a test number `99966XYYYY` and the code "dc number repeated five times"
returns `400 PHONE_CODE_INVALID` on the test servers

attempts:

1. code `22222` on dc2 with the tdesktop test-only api id: invalid
2. codes of length 5 and 6 (`22222`, `222222`, `11111`, `111111`) on dc1 and dc2: invalid
3. the tdlib example api id (94575): invalid, once `PHONE_CODE_EXPIRED` for `11111` on dc1
4. dc1, dc2, dc3 with 0 s, 3 s and 15 s between `sendCode` and `signIn`: invalid every time
5. full protocol log of one attempt: one `auth.sendCode`, one `auth.signIn`, correct flags and
   field order, answer `sentCodeTypeSms(length=5)`; no duplicate requests from the session

## based on

- https://core.telegram.org/api/auth#test-phone-numbers
- tdlib issues 1524 and 1830, gramjs issues 70 and 734 (code length changed several times)
- https://core.telegram.org/api/obtaining_api_id (sample ids are limited on the server side)

## conclusion

the client side is correct (the same flow passes against the fake cluster, and `PHONE_MIGRATE_3`,
`sendCode` and every other call work on the real servers). the likely cause is that the
published sample api ids are limited by the server. the login test is reported as skipped with
the server message, not as passed

## left

rerun `./gradlew :integration-tests:integrationTest` with a personal api id from my.telegram.org
in `local.properties`
