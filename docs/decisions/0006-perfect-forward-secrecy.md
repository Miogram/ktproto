# ADR 0006. perfect forward secrecy on by default, temporary keys in ram only

## status

accepted

## context

https://core.telegram.org/api/pfs: a client may encrypt with temporary keys (created with
`p_q_inner_data_temp_dc` and an `expires_in`) bound to the permanent key with
`auth.bindTempAuthKey`. without it every message of every session is encrypted with the
permanent key, so whoever gets that key later (a stolen session file, a compromised server
store) can decrypt recorded traffic. telegram recommends temporary keys (https://core.telegram.org/api/pfs). the cost is
one more key exchange and one binding rpc per connection and per key renewal

## decision

- `ClientConfig.perfectForwardSecrecy` is `true` by default. every `MtProtoSession` (main,
  download and upload sessions on every dc) creates its own temporary key on the connection it
  opens, binds it to that dc's permanent key before anything else, and encrypts with it; the
  permanent key never carries a message after its own key exchange
- temporary keys live in memory only and are never stored. a restart costs one key exchange
  and one binding per session, in exchange the stored session file holds nothing that decrypts
  past traffic of a session that has ended
- `SessionConfig.temporaryKeySeconds` is 24 hours. the next key is made about an hour before the
  end (with a random offset) on a second connection and taken over once the answers of the old
  key are in (journal 0068); without one, a session renews in the last minute (or the last tenth
  of a short lifetime) by reconnecting
- a temporary key the server lost (transport error -404, `AUTH_KEY_PERM_EMPTY`) or a failed
  binding (`TEMP_AUTH_KEY_EMPTY`, `TEMP_AUTH_KEY_ALREADY_BOUND`, `EXPIRES_AT_INVALID`) leads to a
  new temporary key; the permanent key and the login stay
- `ENCRYPTED_MESSAGE_INVALID` drops the permanent key (`AuthKeyUnknownException`, the client
  creates a new one) unless this client created it less than 60 s ago; then it binds again.
  the creation time is stored with the key (`StoredSession.authKeyCreatedAt`, journal 0069);
  keys saved before it count as old
- `initConnection` moved from `TelegramClient` into the session (`ConnectionInit`): it wraps the
  first api call after each new or newly bound key, as /api/pfs asks after every binding

## consequences

- `FakeTelegramServer` implements temporary keys, their expiry, the binding checks and the
  mapping of a temporary key to its permanent key, so every client test runs with pfs; tests that
  look at the permanent key itself (salt storage, -404 on the permanent key) turn it off
- with pfs the stored salts (journal 0040) are not used: each temporary key starts with the
  salt of its own key exchange
- pfs can be turned off for tools that need the fewest round trips; the permanent key is then
  used directly, as before
