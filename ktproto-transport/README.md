# ktproto-transport

MTProto transports over TCP (https://core.telegram.org/mtproto/mtproto-transports,
https://core.telegram.org/mtproto/transports).

- `TransportProtocol`: `Abridged` (`0xef`), `Intermediate` (`0xeeeeeeee`),
  `PaddedIntermediate` (`0xdddddddd`).
- `TransportOptions(protocol, obfuscated)`: the only types applications normally touch.
- `TransportCodec`: pure framing, symmetric for client and server; detects quick acks and
  transport errors (negative 32-bit codes such as -404).
- `ObfuscatedConnection`: transport obfuscation with AES-256-CTR, optional MTProxy secret.
- `TcpConnection`: blocking socket on `Dispatchers.IO`.
- `MtProtoTransport`: connection + codec, sends the header once, serializes writes.

Everything except `TransportProtocol`, `TransportOptions` and `TransportClosedException` is
`@InternalKtprotoApi`.

Tests: `./gradlew :ktproto-transport:test`.
