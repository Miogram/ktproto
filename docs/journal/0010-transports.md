# 0010. Add the transport module

## What

New module `ktproto-transport`:

- Abridged framing: one length byte (payload/4) below 127 words, otherwise `0x7f` plus three
  little-endian bytes; quick ack sets the top bit (`0x80 | len` or `0xff`).
- Intermediate framing: four-byte little-endian length; quick ack sets bit 31.
- Padded intermediate framing: total length includes 0..15 random padding bytes.
- Incoming quick acks: abridged (byte-swapped token without length), intermediate (length with
  bit 31 set), padded (`0xffffffff` + token in a frame of 8..16 bytes).
- Transport errors: a payload of 4 bytes (up to 19 with padding) holding a negative int.
- Transport obfuscation: 64-byte init payload avoiding `0xef`, `HEAD`, `POST`, `GET `, `OPTI`,
  the TLS prefix and the transport tags, zero second int; protocol tag at offset 56, optional DC
  id at offset 60; AES-256-CTR keys from bytes 8..40/40..56 of the payload and of its reverse;
  optional MTProxy secret (`SHA256(key + secret)`, 17-byte secrets drop their first byte).
- `TcpConnection` (blocking socket on `Dispatchers.IO`), `MtProtoTransport` (header once,
  mutex for writes), and server-side `accept` used by the in-process test server, which also
  auto-detects obfuscated clients.
- Frames above 16 MiB are rejected.

The "full" transport (with CRC32) is not implemented; the task requires the other three and
the docs recommend them for TCP.

## Based on

- https://core.telegram.org/mtproto/mtproto-transports
- https://core.telegram.org/mtproto/transports

## Verification

```
./gradlew :ktproto-transport:test
BUILD SUCCESSFUL in 18s
ktproto-transport (test)   tests 11  skipped 0  failed 0
```

`TcpTransportTest.loopbackExchange` connects through a real loopback socket for every protocol,
plain and obfuscated, and the server side detects the protocol from the first bytes.

A first run failed because the round-trip test used an 8-byte random payload, which the padded
codec correctly read as a transport error (negative first int, length below 20). Real MTProto
payloads are at least 24 bytes, so the test sizes were changed; the codec was not.

## Left

The session layer decides what to do with quick acks and transport errors (M5, M6).
