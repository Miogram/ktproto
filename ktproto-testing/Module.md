# Module ktproto-testing

an in-process fake telegram for tests: mtproto servers on loopback ports that speak every
transport, run the server side of the auth key exchange and temporary keys, and answer a set of
api methods, so a test drives a real `TelegramClient` without the network.

it sits beside `ktproto-client`, which it depends on, and is meant for test source sets only
(`testImplementation`), never for app code.

entry points:

- `FakeCluster`: several fake data centers with test phone numbers (`99966XYYYY` lives on dc X
  and logs in with code XXXXX), phone and user migrations, authorization export and import,
  revocation from elsewhere, updates, files, cdn redirects, pushes and secret chat peers
- `FakeTelegramServer`: a single fake data center; every fake server uses the rsa key
  `FakeServerKey.shared`, which a test's `ClientConfig.serverKeys` lists
- `FakeRpcHandler` and `SessionBehaviour`: answers for further api methods and rare protocol
  behaviour (salt changes, rejected bindings, `bad_msg_notification`s, lost answers)
- `FakeUpdates`, `FakeCdn`, `FakePush`, `FakeSecretChats`, `FakeSecretPeer`, `FakeSocks5Proxy`:
  the server side of updates, cdn files, pushes, secret chats and proxies
- `PipeConnection`, `ScriptedRandom`, `AuthKeySample`: lower-level fixtures for protocol tests

see [testing](https://ktproto.miogr.am/guide/testing).

# Package cn.ellerotta.ktproto.testing

the fake cluster and server, their scripted behaviour and the fixtures around them.
