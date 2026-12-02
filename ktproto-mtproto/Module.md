# Module ktproto-mtproto

kotlin classes generated at build time from the
[mtproto service schema](https://core.telegram.org/schema/mtproto): the messages of the auth
key exchange and the service messages of an encrypted session (`msgs_ack`, `bad_server_salt`,
`new_session_created`, `pong`, `future_salts`, `rpc_error`, ...).

it depends only on `ktproto-core`; `ktproto-session` is its user. like every generated module it
has one class per constructor and per method, a sealed `Type<Name>` interface per type with
several constructors, and no registry, so r8 keeps only what the session refers to.

`rpc_result`, `msg_container`, `msg_copy` and `gzip_packed` carry the `Object` pseudo type and
are read by hand in `ktproto-session`, since decoding `Object` would need a global registry.

an app does not use these classes; the session handles every service message.

# Package cn.ellerotta.ktproto.mtproto.types

one class per constructor of the service schema (`ResPQ`, `ServerDHParamsOk`, `MsgsAck`,
`BadServerSalt`, `NewSessionCreated`, `Pong`, `FutureSalts`, `RpcError`, ...) and sealed
`Type<Name>` interfaces for types with several constructors.

# Package cn.ellerotta.ktproto.mtproto.functions

one class per method of the service schema: `ReqPqMulti`, `ReqDHParams`, `SetClientDHParams`,
`Ping`, `PingDelayDisconnect`, `GetFutureSalts`, `DestroySession`, ...
