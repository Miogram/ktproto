# ktproto-session

the mtproto layer above the transport: auth key exchange and the encrypted session

- `AuthKeyExchange`: client side of https://core.telegram.org/mtproto/auth_key with every check of
  the security guidelines, `dh_gen_retry` handling and optional temporary keys
- `MtProtoSession`: encrypted mtproto 2.0 session; one actor coroutine owns msg_id/seq_no, salts,
  acks, containers, resends, pings and reconnects, and matches `rpc_result`s to requests
- `EncryptedMessages`: encryption and verified decryption of messages in both directions
- `PlainMessage`, `MessageIdGenerator`, `SeqNoGenerator`
- `DcAddress`, `TelegramServers`: dc addresses and the built-in rsa keys
- errors: `MtProtoException`, `AuthKeyExchangeException`, `TransportErrorException`,
  `RpcException`, `FloodWaitException`, `MigrateException`, `BadMessageException`,
  `SessionClosedException`, `InvalidMessageException`

tests: `./gradlew :ktproto-session:test`
