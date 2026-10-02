# ktproto-testing

test fixtures shared by the test suites. not meant for applications

- `FakeTelegramServer`: in-process MTProto server on a loopback TCP port. it accepts every
  transport (plain and obfuscated) and implements the server side of the auth key exchange with
  its own RSA key (`FakeServerKey`) and the published DH prime
- `FakeCluster`: several fake dcs with test phone numbers (`99966XYYYY`, code XXXXX), phone and
  user migrations, authorization export and import, and a document served with `FILE_MIGRATE_X`
- `FakeRpcHandler`, `SessionBehaviour`: api methods and rare protocol behaviour of a fake dc
- `PipeConnection`: in-memory duplex connection
- `ScriptedRandom`: replays given random values, then falls back to `SecureRandom`
- `AuthKeySample`: the byte dumps of https://core.telegram.org/mtproto/samples-auth_key

tests: `./gradlew :ktproto-testing:test`
