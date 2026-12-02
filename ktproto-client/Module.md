# Module ktproto-client

the public api of ktproto: `TelegramClient` and what an app builds on it, on any jvm 17 or
android 12 and newer.

it sits on top of the protocol modules (`ktproto-session`, `ktproto-api`, `ktproto-secret`) and
exposes them through `api` dependencies, so the generated schema classes and the typed errors
come with it. `ktproto-android` adds android storage and network helpers on top.

entry points:

- `TelegramClient` with `ClientConfig`: `connect`, `invoke`, `invokeOn`, `disconnect`, `close`,
  `state`, `events` (`ClientEvent`: `AuthorizationChanged`, `HomeDcChanged`, `UpdatesGap`, ...).
  calls are suspend functions; data center migration, authorization transfer, flood waits and
  auth key creation happen inside `invoke`
- session storage: `SessionStorage` with `InMemorySessionStorage`, `FileSessionStorage` and
  `EncryptedSessionStorage`, see [sessions and dcs](https://ktproto.miogr.am/guide/sessions-and-dcs)
- updates: `updates()` for the decoded pushed updates, `UpdatesManager` for gap-free updates
  with a saved `UpdateState`
- peers: `PeerCache` keeps access hashes across restarts and follows the
  [min](https://core.telegram.org/api/min) rules
- login helpers: `checkPassword` and `passwordCheck` for two-step verification, `qrLogin`
- files: `downloadFile`, `downloadProfilePhoto`, `uploadFile`, `setTransferOptions`,
  `setDownloadQueueLimits`
- pushes: `registerPushDevice`, `decryptPush`, `applyDcUpdate`, `forgetLogin`
- offline helpers: `parseTelegramLink`, `expandStrippedThumbnail`, `encodeWaveform`,
  `decodeWaveform`
- secret chats: `SecretChats` in `cn.ellerotta.ktproto.client.secret`

`UpdatesManager`, `PeerCache`, `SecretChats`, file transfers, pushes and links live outside
`TelegramClient` on purpose: an app that does not use one keeps none of its classes after r8.

a jvm app depends on this module; an android app depends on `ktproto-android`, which brings it.
tests add `ktproto-testing`.

# Package cn.ellerotta.ktproto.client

`TelegramClient`, its configuration and events, session, update state and peer storage,
`UpdatesManager`, `PeerCache`, file downloads and uploads, cdn downloads, two-step
verification, qr login, push notifications, proxies, deep links, stripped thumbnails and voice
waveforms.

# Package cn.ellerotta.ktproto.client.secret

[secret chats](https://core.telegram.org/api/end-to-end): `SecretChats` (key exchange,
sequence numbers, re-keying, sending and receiving), `SecretChat`, `SecretChatEvent`,
`SecretChatStorage` with in-memory, file and encrypted implementations, and encrypted file
transfers (`uploadSecretFile`, `downloadSecretFile`).
