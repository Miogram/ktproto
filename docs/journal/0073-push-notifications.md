# 0073. push notifications

## what

- `registerPushDevice(token)`: `account.registerDevice` with token type 2 (fcm), `app_sandbox`
  false and a 256 byte random `secret`, so telegram encrypts the payloads. the secret is stored
  with the session after the call succeeds and reused by later registrations
- `unregisterPushDevice(token)`: `account.unregisterDevice`, then the secret is dropped
- `decryptPush(p)` and `PushNotification.decrypt(p, secret)`: the base64url `p` field of an fcm
  push is `auth_key_id` + `msg_key` + aes-256-ige data. the keys are those of mtproto 2.0 for a
  server message (x = 8) with the secret as the auth key. checks: the key id of the secret,
  whole 16 byte blocks, `msg_key` recomputed and compared in constant time, a length prefix
  that leaves 12 to 1024 bytes of padding. the json becomes a `PushNotification` (`locKey`,
  `locArgs`, `userId`, `fromId`, `chatId`, `channelId`, `msgId`, `messages`, `maxId`,
  `chatFromId`, `topMsgId`, `mention`, `silent`, `badge`, `sound`, `message`, `custom` and the
  `raw` map). fields are read from a `data` object when there is one, and `custom` may be an
  object or a json string
- `StoredSession.pushSecret`, format version 4; versions 1 to 3 load without a secret. a logout
  clears it in the same write as the user
- `FakeCluster.push` (`FakePush`) answers both methods for logged in keys (401 otherwise,
  `TOKEN_EMPTY`, `TOKEN_TYPE_INVALID`, `TOKEN_INVALID`). it keeps the registered devices, and
  `fcmData(token, json)` builds the fcm data map for a device with `encryptPushPayload`, which
  follows the page

## why

the app had no notifications. telegram's fcm pushes carry the message, the sender and the chat
only when they are encrypted with a secret the client registered. the secret has to survive
restarts, because fcm starts the process for a push

the secret is kept in the session file and not in a storage of its own. on android that file is
already encrypted with a keystore key, it ends with the login in the same write, and apps need
no second storage. extension functions keep everything out of apps that do not use pushes
(ADR 0002); the client only carries the bytes

## based on

- https://core.telegram.org/api/push-updates (subscribing, notification encryption,
  notification structure, service notifications)
- https://core.telegram.org/method/account.registerDevice
- https://core.telegram.org/method/account.unregisterDevice
- https://core.telegram.org/mtproto/description#defining-aes-key-and-initialization-vector
- https://core.telegram.org/mtproto/security_guidelines

## verification

```
./gradlew :ktproto-client:test --tests 'cn.ellerotta.ktproto.client.PushTest'
tests="9" skipped="0" failures="0" errors="0"
./gradlew :ktproto-client:test --tests 'cn.ellerotta.ktproto.client.PushTest' --rerun   (twice)
tests="9" skipped="0" failures="0" errors="0" time="0.966"
tests="9" skipped="0" failures="0" errors="0" time="0.997"
./gradlew :ktproto-client:test :ktproto-testing:test :ktproto-android:testDebugUnitTest; scripts/test-summary.py
ktproto-android (testDebugUnitTest)           tests     7  skipped   0  failed   0
ktproto-client (test)                         tests   108  skipped   0  failed   0
ktproto-testing (test)                        tests    10  skipped   0  failed   0
```

## left

- no real push was decrypted: there is no fcm project with telegram's sender here, so the
  payload layout and the padding range are checked against the page and the test helper only
- other token types (web push with its own p-256 encryption, unified push) are not covered
