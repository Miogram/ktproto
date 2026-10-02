# ktproto-session

The MTProto layer above the transport: auth key exchange and the encrypted session.

- `AuthKeyExchange`: client side of https://core.telegram.org/mtproto/auth_key with every check
  of the security guidelines (nonces, fingerprints, answer hash, DH prime and generator, `g_a`
  and `g_b` ranges, new_nonce hashes in constant time), `dh_gen_retry` handling and optional
  temporary keys (`p_q_inner_data_temp_dc`).
- `PlainMessage`: unencrypted message envelope.
- `MessageIdGenerator`, `SeqNoGenerator`: msg_id and seq_no rules.
- `DcAddress`, `TelegramServers`: DC addresses and the built-in RSA keys.
- Error types: `MtProtoException`, `AuthKeyExchangeException`, `TransportErrorException`,
  `RpcException`, `FloodWaitException`, `MigrateException`, `BadMessageException`,
  `SessionClosedException`.

Tests: `./gradlew :ktproto-session:test`.
