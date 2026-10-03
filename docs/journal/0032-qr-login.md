# 0032. qr code login

## what

- `qrLogin(exceptIds): Flow<QrLogin>` in `ktproto-client`
  - `auth.exportLoginToken` with the client's api id and hash; a `auth.loginToken` becomes
    `QrLogin.Token(url, token, expires)` with `url = tg://login?token=<unpadded base64url>`
    (`loginTokenUrl`)
  - waits for `updateLoginToken` on the home dc (any of `updateShort`, `updates`,
    `updatesCombined`) or the expiry, then exports again: a new token, or the result of the scan
  - `auth.loginTokenMigrateTo` moves the home dc (`HomeDcChanged`) before
    `auth.importLoginToken`, so a cloud password check afterwards runs on the account's dc
  - `auth.loginTokenSuccess` is recorded like `auth.signIn` through the new internal
    `TelegramClient.authorized`, which `afterCall` uses too and which reports a moved home dc
  - a sign up result fails: qr login is for existing accounts
- `FakeCluster`: `auth.exportLoginToken` and `auth.importLoginToken`, `loginTokenSeconds`,
  `loginTokens()`, and `acceptLoginToken(token, userId, userDc)` that plays the phone scanning the
  code and pushes `updateLoginToken`; with a password set, the scan ends in
  `SESSION_PASSWORD_NEEDED` like on the real server

## why

agents guide, p1 item 4; logging in without typing a phone number and code is the expected path
on a second device

## based on

- https://core.telegram.org/api/qr-login

## verification

- `./gradlew :ktproto-client:test`: 33 tests, 4 new in `QrLoginTest`
- r8 probe: 76 top-level api classes kept, release dex 286,508 bytes (the login token types stay
  out of `TelegramClient`)

## left

- the app screen that shows the code comes next
