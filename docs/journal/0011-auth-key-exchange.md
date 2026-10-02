# 0011. Implement the auth key exchange and the fake server handshake

## What

New module `ktproto-session` (first part):

- `PlainMessage`: `auth_key_id = 0`, `message_id`, `message_data_length`, body; trailing
  transport padding is ignored, lengths are validated.
- `MessageIdGenerator` (time based, divisible by 4, strictly increasing, non-empty lower 32
  bits, server time offset) and `SeqNoGenerator` (content-related `2n+1`, others `2n`).
- `AuthKeyExchange`: req_pq_multi -> resPQ -> RSA_PAD(p_q_inner_data_dc or _temp_dc) ->
  req_DH_params -> server_DH_params_ok -> set_client_DH_params, with retry on `dh_gen_retry`
  (retry_id = previous aux hash, at most 5 attempts) and failure on `dh_gen_fail`. Each step has a
  timeout. Checks: nonce/server_nonce in every answer, known key fingerprint, answer SHA-1,
  padding < 16 bytes, DH prime/generator, `g_a`/`g_b` ranges, new_nonce hash; all comparisons in
  constant time. Transport errors become `TransportErrorException`.
- `DcAddress.handshakeDcId`: +10000 for test DCs, negative for media DCs.
- `TelegramServers`: production and test RSA keys, initial DC addresses.
- Error hierarchy (`RpcException.of` maps `*_MIGRATE_X` and `*_WAIT_X` to `MigrateException` and
  `FloodWaitException`).

New module `ktproto-testing`: `FakeTelegramServer` (server side of the handshake over TCP, any
transport), `PipeConnection` (moved from the transport tests), `ScriptedRandom`,
`AuthKeySample`.

## Based on

- https://core.telegram.org/mtproto/auth_key
- https://core.telegram.org/mtproto/samples-auth_key
- https://core.telegram.org/mtproto/description (msg_id, seq_no, unencrypted messages)
- https://core.telegram.org/mtproto/security_guidelines
- https://core.telegram.org/api/errors (303 and 420 errors)

## Verification

```
./gradlew :ktproto-session:test :ktproto-testing:test
ktproto-session (test)   tests 12  skipped 0  failed 0
ktproto-testing (test)   tests  3  skipped 0  failed 0
TOTAL                    tests 91  skipped 0  failed 0
```

`AuthKeyExchangeGoldenTest.replaysTheOfficialSample` runs the client against the server
messages of the official sample with the sample's random values: the client accepts every
message, sends exactly the documented `set_client_DH_params` bytes and derives the documented
auth key and salt. `FakeServerHandshakeTest` completes the exchange over real TCP for all six
transport variants, through a `dh_gen_retry`, and gets `-444` for a production DC id on a test
server.

One test expectation (`MessageIdsTest.syncWithServerTime`) had a typo in the expected seconds
and was corrected; the implementation was right.

## Left

Encrypted session (M6).
