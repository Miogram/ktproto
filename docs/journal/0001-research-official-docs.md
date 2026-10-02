# 0001. Research the official MTProto documentation

## What

Read the MTProto 2.0 pages on core.telegram.org before writing any code and kept a local text
copy of each page for reference while implementing:

- https://core.telegram.org/mtproto/description
- https://core.telegram.org/mtproto/auth_key
- https://core.telegram.org/mtproto/samples-auth_key
- https://core.telegram.org/mtproto/service_messages
- https://core.telegram.org/mtproto/service_messages_about_messages
- https://core.telegram.org/mtproto/mtproto-transports
- https://core.telegram.org/mtproto/transports
- https://core.telegram.org/mtproto/security_guidelines
- https://core.telegram.org/mtproto/serialize
- https://core.telegram.org/api/errors, /api/datacenter, /api/invoking, /api/auth
- https://core.telegram.org/schema (Layer 225) and https://core.telegram.org/schema/mtproto

## Why

The task requires the official docs as the single source of truth for constants, constructor
IDs and byte layouts.

## Findings

- The auth key sample page contains full byte dumps of a handshake. They become golden tests for
  TL serialisation, the temporary AES key derivation, `server_DH_inner_data` decryption,
  `g_b`, `auth_key` and `new_nonce_hash1`.
- `RSA_PAD` output in the sample cannot be reproduced because the random `temp_key` is not
  published; RSA_PAD is tested by round trip against a locally generated key instead.
- Test DC addresses are not on core.telegram.org (they are shown on my.telegram.org). tdlib is
  used as a reference; see [NOTES.md](../NOTES.md).
- The MTProto schema page uses `bytes` where the auth key page says `string` (same wire format).

## Verification

Pages were fetched with `curl` and converted to text; the schema page was checked to contain
`Layer 225` and 2976 lines of TL.

## Left

Re-fetch each page again right before implementing the corresponding part.
