# ktproto-client

the public api of ktproto

```kotlin
val client = TelegramClient(ClientConfig(apiId = 12345, apiHash = "...", testMode = true))
client.connect()                                   // auth key, initConnection, help.getConfig
val sent = client.invoke(SendCode(phone, apiId, apiHash, CodeSettings()))
client.updates().collect { println(it) }           // decoded Updates
client.downloadFile(location, dcId).collect { part -> sink.write(part.bytes) }
```

- `TelegramClient`: `connect`, `invoke`, `invokeOn`, `state`, `events`, `rawUpdates`, `close`
- `ClientConfig`: api id and hash, test mode, dcs, rsa keys, transport, storage, flood wait
  threshold, device info, logger
- `SessionStorage`: `InMemorySessionStorage`, `FileSessionStorage`, `EncryptedSessionStorage`
  (aes-256-gcm with any `SecretKey`, plaintext files migrated only with `migratePlaintext`), `StoredSession`;
  files are owner-only, synced and replaced in one atomic rename
- `updates()`: `Flow<TypeUpdates>`, in its own file so the `Updates` graph is only kept when used
- `downloadFile`, `downloadProfilePhoto`: chunked `upload.getFile` on a separate download session
- `checkPassword`: 2fa login after `SESSION_PASSWORD_NEEDED` (`account.getPassword`, srp, `auth.checkPassword`);
  `passwordCheck` builds the `InputCheckPasswordSRP` for other methods that need the password

behaviour of `invoke`:

- the first call of every session is wrapped in `invokeWithLayer(LAYER, initConnection(...))`
- `PHONE_MIGRATE_X`, `NETWORK_MIGRATE_X`, `USER_MIGRATE_X` move the home dc and repeat the call;
  `FILE_MIGRATE_X` and `STATS_MIGRATE_X` repeat the call on dc X
- before the first call on another dc of a logged in user the authorization is moved there with
  `auth.exportAuthorization` / `auth.importAuthorization`
- flood waits up to `floodWaitThresholdSeconds` are waited out (3 retries), longer ones throw
  `FloodWaitException`
- a rejected auth key (transport error -404) is replaced and the call repeated once

tests: `./gradlew :ktproto-client:test`
