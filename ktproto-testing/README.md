# ktproto-testing

Test fixtures shared by the test suites. Not meant for applications.

- `FakeTelegramServer`: in-process MTProto server on a loopback TCP port. It accepts every
  transport (plain and obfuscated) and implements the server side of the auth key exchange with
  its own RSA key (`FakeServerKey`) and the published DH prime.
- `PipeConnection`: in-memory duplex connection.
- `ScriptedRandom`: replays given random values, then falls back to `SecureRandom`.
- `AuthKeySample`: the byte dumps of https://core.telegram.org/mtproto/samples-auth_key.

Tests: `./gradlew :ktproto-testing:test`.
