# ktproto-mtproto

Kotlin classes generated from the MTProto service schema (`schema/mtproto.tl`,
https://core.telegram.org/schema/mtproto) by the `ktproto.tl-schema` plugin.

Package `cn.ellerotta.ktproto.mtproto`:

- `types`: `ResPQ`, `PQInnerDataDc`, `ServerDHInnerData`, `ClientDHInnerData`, `DhGenOk`,
  `BadMsgNotification`, `BadServerSalt`, `NewSessionCreated`, `MsgsAck`, `Pong`, `FutureSalts`,
  `RpcError`, ...
- `functions`: `ReqPqMulti`, `ReqDHParams`, `SetClientDHParams`, `Ping`, `PingDelayDisconnect`,
  `GetFutureSalts`, `RpcDropAnswer`, `DestroySession`, `DestroyAuthKey`.

`rpc_result`, `msg_container`, `msg_copy` and `gzip_packed` use the `Object` pseudo type and are
handled by hand in `ktproto-session`. The generation report is written to
`build/reports/tl/tl-generation.txt`.

Tests: `./gradlew :ktproto-mtproto:test` (round trips of every constructor and golden tests from
https://core.telegram.org/mtproto/samples-auth_key).
