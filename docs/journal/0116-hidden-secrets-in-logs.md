# 0116. no secrets in the protocol log

## what

- generated `toString` prints `tlHidden(value)` (`<hidden>`, `null` for an absent value) for
  fields by their tl name: `phone_code_hash`, `phone_code`, `code`, `api_hash`, `password`,
  `new_password_hash`, `current_password_hash`, `A`, `M1`, `srp_B`, `secure_random`, `salt`,
  `salt1`, `salt2`, `server_salt`, `new_server_salt`, `nonce`, `new_nonce`, `server_nonce`,
  `new_nonce_hash*`, `dh_prime`, `g_a`, `g_b`, `g_a_hash`, `g_a_or_b`, `key_fingerprint`,
  `encrypted_data`, `encrypted_answer`, `encrypted_message`, `auth_key_id`, `perm_auth_key_id`,
  `temp_auth_key_id`, `temp_session_id`, `bytes`, `file_reference`, and every name ending in
  `token`, `tokens` or `secret`
- `phone` and `phone_number` strings go through `tlMaskPhone`: the first digits (up to 4, so
  the country and usually the operator) and the last two, the rest as `*` in groups of three:
  `79991234567` is `+7999 *** ** 67`; fewer than 7 digits are masked whole
- the log lines that printed key ids name none now: `handshake: dh_gen_ok`,
  `temporary key made, expires at ...`, `temporary key bound`, `next temporary key ready, ...`;
  `AuthKey.toString` is `AuthKey(<hidden>)`

## why

an app showing the protocol log (Miogram's log screen, shared as a zip by testers) printed
`dh_gen_ok: auth_key_id <hex>` and the temporary and permanent key ids of every binding. request
bodies have been off since the first audit (NOTES, "security"), but results are logged whole up
to 300 characters: `auth.sentCode` with its `phone_code_hash`, `auth.loginToken` with the qr
token, `upload.file` with the first bytes of a file, `account.password` with `srp_B` and the
salts, users with their phone numbers. with `logRequestBodies` on, `auth.signIn` showed the code,
`auth.checkPassword` the srp values and `account.registerDevice` the fcm token and the push
secret

hiding by field name in the generator covers every constructor of every layer at once, nested
objects included (`password=<hidden>` for a whole `InputCheckPasswordSRP`), and costs nothing at
runtime. kept: msg ids, session ids, access hashes, rsa key fingerprints and other ids, which is
what the log is read for; none of them is of use without the auth key or the account

## verification

```
./gradlew -p build-logic test --tests '*KotlinGeneratorTest*'
./gradlew :ktproto-core:test --tests '*TlFormatTest*' :ktproto-api:test --tests '*HiddenFieldsTest*' --tests '*ApiSchemaTest*' :ktproto-mtproto:test :ktproto-crypto:test
BUILD SUCCESSFUL in 1m 41s
KotlinGeneratorTest tests=10 failures=0, TlFormatTest 3/0, api HiddenFieldsTest 3/0,
ApiSchemaTest 7/0, mtproto HiddenFieldsTest 2/0, PrimitivesTest 13/0

./gradlew :ktproto-session:test :ktproto-client:test :ktproto-mtproto:test :ktproto-core:test :ktproto-api:test
BUILD SUCCESSFUL in 1m 57s
scripts/test-summary.py
build-logic (test)                            tests    10  skipped   0  failed   0
ktproto-api (test)                            tests    17  skipped   0  failed   0
ktproto-client (test)                         tests   149  skipped   0  failed   0
ktproto-core (test)                           tests    27  skipped   0  failed   0
ktproto-crypto (test)                         tests    22  skipped   0  failed   0
ktproto-mtproto (test)                        tests    10  skipped   0  failed   0
ktproto-session (test)                        tests    58  skipped   0  failed   0
```

the integration test's check for `temporary key ... bound` (`startsWith("temporary key ")` and
`endsWith(" bound")`) still matches `temporary key bound`; it was not run (telegram test dcs)

## left

- emails (`email`, `email_pattern`) and names are personal data but not secrets; they stay
