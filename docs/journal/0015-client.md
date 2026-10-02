# 0015. add the client module

## what

new module `ktproto-client` with the public api:

- `TelegramClient`: per-dc sessions created on demand (auth key exchange when no key is stored),
  `invokeWithLayer(LAYER, initConnection(...))` around the first call of each session, migration
  handling (phone/network/user move the home dc, file/stats repeat on the dc), authorization
  transfer to other dcs, flood wait policy, auth key replacement after -404, state and event
  flows, updates from the home dc
- `ClientConfig`, `SessionStorage` with in-memory and file storage (`StoredSession` binary form
  written with the tl writer, atomic file replace)
- `updates()` extension (decodes `Updates`) and `downloadFile` / `downloadProfilePhoto`
  extensions, kept in separate files so they are only reachable when used
- dc addresses are replaced by the options of `help.getConfig` (ipv4, no cdn, `tcpo_only` only
  with obfuscation), so dcs beyond the built-in list (dc4, dc5 and media dcs) are used as soon
  as the server announces them

`ktproto-testing` gained `FakeCluster`: several fake dcs with test phone numbers, migrations,
authorization export/import and a document stored on one dc

## based on

- https://core.telegram.org/api/invoking (initConnection, invokeWithLayer)
- https://core.telegram.org/api/datacenter (migrations, authorization transfer)
- https://core.telegram.org/api/errors (303, 420, 401)
- https://core.telegram.org/api/files (`upload.getFile` limits, `FILE_MIGRATE_X`)
- https://core.telegram.org/api/auth (test phone numbers)

## verification

```
./gradlew :ktproto-client:test :ktproto-testing:test --rerun
ktproto-client (test)    tests 9  skipped 0  failed 0
TOTAL                    tests 119  skipped 0  failed 0
```

`TelegramClientTest` covers connect + config + single initConnection, `PHONE_MIGRATE` login on
another dc, a 1.3 mb download across `FILE_MIGRATE_2` with exported authorization, flood waits,
restore from a session file without a new handshake, log out, key replacement after -404, typed
errors and decoded updates

## left

download sessions use the regular dc address; media-only endpoints are recorded but not used yet
