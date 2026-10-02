# 0014. implement the encrypted session

## what

`ktproto-session`:

- `EncryptedMessages`: mtproto 2.0 encryption and decryption for both directions; 12..1024 bytes
  of padding; on receive the msg_key is recomputed and compared in constant time before any
  other check is reported, then the length (12..1024 padding, multiple of 4), the msg_id parity
  and the auth key id are checked; trailing transport padding is ignored
- `MtProtoSession`: an actor coroutine fed by one event channel (requests, cancellations,
  incoming payloads, connection changes, 250 ms ticks)
  - queued messages and pending acks go out together in one `msg_container` (container msg_id
    and seq_no generated after the contents, not content-related)
  - `rpc_result` is matched by `req_msg_id`, `gzip_packed` results are unpacked, `rpc_error`
    becomes `RpcException` / `FloodWaitException` / `MigrateException`
  - `bad_server_salt`: new salt, re-send with a new msg_id; `bad_msg_notification` 16/17: time
    sync from the notification msg_id and re-send; 20: re-send; 32/33: new session id, seq_no
    reset, re-send everything; others fail the request with `BadMessageException`
  - `new_session_created`: new salt, re-send requests older than `first_msg_id`, event for the
    client (updates may be lost)
  - `msgs_ack` marks requests as delivered; `msg_detailed_info` acks or requests a re-send;
    `msgs_state_req` is answered with `msgs_state_info`; `msg_resend_req` re-sends;
    `future_salts` and `pong` complete their requests
  - every content-related message is acknowledged (piggybacked, or alone after 1 s or 16 ids);
    replayed msg_ids (last 1000) are acknowledged again but not processed
  - unanswered and unacknowledged requests are re-sent after 20 s with the same msg_id while it
    is fresh (< 250 s), so the server answers from its cache instead of executing twice
  - `ping_delay_disconnect` every 60 s; no data for ping interval + 15 s closes the connection
  - reconnects with exponential back-off and re-sends everything unanswered; transport error
    -404 is fatal (`SessionEvent.AuthKeyInvalid`)
  - future salts are requested after the first connect and used while valid
  - non-service objects (updates) are published on `unhandled`

`ktproto-testing`: the fake server now speaks the encrypted session: salt per session,
`new_session_created`, `bad_server_salt`, containers, acks, `pong`, `future_salts`, `rpc_result`
with optional gzip, an answer cache keyed by session and msg_id, `invokeWithLayer` /
`initConnection` / `invokeWithoutUpdates` unwrapping, pushes, and switches for rare behaviour
(salt rotation, bad msg 16 and 32, dropped answers, delayed answers, containerized answers)

## based on

- https://core.telegram.org/mtproto/description
- https://core.telegram.org/mtproto/service_messages
- https://core.telegram.org/mtproto/service_messages_about_messages
- https://core.telegram.org/mtproto/security_guidelines
- https://core.telegram.org/mtproto/transports (acks over tcp)

## verification

```
./gradlew :ktproto-session:test
BUILD SUCCESSFUL in 25s
ktproto-session (test)   tests 31  skipped 0  failed 0
```

run three times in a row (`--rerun`), all green; `FakeServerSessionTest` covers every behaviour
listed above over real loopback tcp

## left

the client layer (M7) adds initConnection, migrations, flood waits and the public api
