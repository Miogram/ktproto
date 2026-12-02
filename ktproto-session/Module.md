# Module ktproto-session

the mtproto layer above the transport: the [auth key exchange](https://core.telegram.org/mtproto/auth_key)
with every check of the [security guidelines](https://core.telegram.org/mtproto/security_guidelines),
temporary keys for [perfect forward secrecy](https://core.telegram.org/api/pfs), and the
encrypted mtproto 2.0 session: msg_id and seq_no rules, salts, acks, containers, re-sends,
pings, `bad_msg_notification` handling and reconnects.

it depends on `ktproto-core`, `ktproto-crypto`, `ktproto-transport` and `ktproto-mtproto`, but
not on the api schema: `ktproto-client` hands it the `auth.bindTempAuthKey` and `initConnection`
calls it needs. each session is one actor coroutine that owns its protocol state, see
[architecture](https://ktproto.miogr.am/guide/architecture).

entry points apps meet through `ktproto-client`:

- `SessionConfig`: ping interval, timeouts, temporary key lifetime, reconnect backoff and
  `logRequestBodies`, set through `ClientConfig.session`
- `ProtocolLogger`: receives one readable line per protocol event (connects, key exchanges,
  request and result names, reconnects); request and result bodies only with
  `SessionConfig.logRequestBodies`
- `DcAddress` and `TelegramServers`: data center addresses and the built-in rsa keys of the
  production and test servers
- errors: `MtProtoException` and its subclasses `RpcException` (with `FloodWaitException` and
  `MigrateException`), `TransportErrorException`, `AuthKeyExchangeException`,
  `AuthKeyUnknownException`, `SessionClosedException`, `RequestTooLargeException`,
  `BadMessageException`, `InvalidMessageException`

`MtProtoSession`, `AuthKeyExchange` and the message encryption are `@InternalKtprotoApi`: other
ktproto modules use them, apps should not. an app does not depend on this module directly.

# Package cn.ellerotta.ktproto.session

the auth key exchange, the encrypted session actor, temporary key renewal and binding, message
ids, round trip time estimates, data center addresses and the typed errors of a call.
