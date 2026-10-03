# 0041. perfect forward secrecy

## what

- every `MtProtoSession` creates a temporary key (`p_q_inner_data_temp_dc`, 24 h by default,
  `SessionConfig.temporaryKeySeconds`) on the connection it opens and binds it to the dc's
  permanent key with `auth.bindTempAuthKey` before any other call; all messages are encrypted
  with the temporary key. the binding message is encrypted with the permanent key in the
  mtproto 1.0 scheme (`messageKeyV1`, `aesKeyIvV1` in `ktproto-crypto`)
- `ClientConfig.perfectForwardSecrecy`, on by default (ADR 0006). temporary keys live in memory
  only
- renewal before expiry, a new temporary key after -404 or a failed binding
  (`TEMP_AUTH_KEY_EMPTY`, `TEMP_AUTH_KEY_ALREADY_BOUND`, `EXPIRES_AT_INVALID`); the permanent
  key and the login stay. `ENCRYPTED_MESSAGE_INVALID` drops the permanent key unless this client
  created it less than 60 s ago
- `initConnection` moved into the session (`ConnectionInit`) so it wraps the first api call
  after every new or newly bound key
- `FakeTelegramServer` performs temporary key exchanges, checks the binding like telegram
  (`BindingCheck`: perm key id, nonce, temp session id, expires_at, msg_id equality, v1 msg_key in
  constant time) and maps a bound temporary key to its permanent key, so authorizations follow
  the permanent key
- download sessions on a `media_only` address make their temporary key with that address's dc
  id (negative for media), cdn sessions keep in-memory permanent keys without pfs and also get
  their `initConnection` through `ConnectionInit`
- `reconnectNow` during a temporary key exchange closes that connection and ends the backoff

## why

without temporary keys every session is encrypted with the permanent key, so whoever later gets
that key (a stolen session file) can decrypt recorded traffic

## based on

- https://core.telegram.org/api/pfs
- https://core.telegram.org/method/auth.bindTempAuthKey
- https://core.telegram.org/mtproto/auth_key
- https://core.telegram.org/mtproto/description_v1

## verification

- `PerfectForwardSecrecyTest` (client): callsRunOnABoundTemporaryKey,
  temporaryKeyIsRenewedBeforeItExpires, lostTemporaryKeyIsReplacedAndInitConnectionResent,
  bindingOfANewPermanentKeyIsRetried, saltsOfTemporaryKeysAreNotReported,
  migrationAndDownloadsOnAnotherDcBindTheirOwnKeys, unknownPermanentKeyIsReplaced,
  loginBelongsToThePermanentKeyAndSurvivesNewTemporaryKeys
- `FakeServerBindingTest` (testing): wrongBindingMessagesAreRejected,
  onlyTemporaryKeysCanBeBound, forgottenTemporaryKeysAreUnknown, boundKeyActsForThePermanentKey
- `TemporaryKeysTest` (session), `PrimitivesTest.mtproto1KeyDerivation` (crypto)
- `./gradlew build` on the branch: 167 tests, 0 failed; after merging with the reconnect,
  peer cache and download work: 191 tests, 0 skipped, 0 failed
- against the telegram test dcs, `./gradlew :integration-tests:integrationTest --rerun`:

```
AuthKeyExchangeIT > temporaryKeyIsBound() PASSED
AuthKeyExchangeIT > wrongBindingIsRejected() PASSED
AuthKeyExchangeIT > keyExchangeOnEveryTestDc() PASSED
AuthKeyExchangeIT > keyExchangeOverEveryTransport() PASSED
AuthKeyExchangeIT > encryptedSessionRpcs() PASSED
ClientIT > configGzipAndPhoneMigration() SKIPPED (no api id configured)
```

## left

- renew on a second connection before the old key expires instead of reconnecting
- store the creation time of permanent keys so the 60 s rule also holds after a restart
