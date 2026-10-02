# Notes

Blockers, decisions and spec discrepancies found while building ktproto.

## Spec discrepancies

### `string` vs `bytes` in the MTProto schema

The [auth key page](https://core.telegram.org/mtproto/auth_key) declares binary fields such as
`pq`, `p`, `q`, `encrypted_data` as `string`. The current
[MTProto schema](https://core.telegram.org/schema/mtproto) declares them as `bytes`. Both have the
same wire format, so the generator follows the schema and maps them to `ByteArray`.

### `Server_DH_Params` has a single constructor

The auth key page still describes `server_DH_params_fail`, but the current MTProto schema only
contains `server_DH_params_ok#d0e8075c`. The generated code therefore represents the type by the
`ServerDHParamsOk` class directly. A failed `req_DH_params` is reported by the server as a
transport error (-404), which the transport layer surfaces.

### Test DC addresses

The docs say the test DC addresses are shown in the API development tools panel on
my.telegram.org. They are not listed on core.telegram.org. The addresses used here come from
tdlib (`td/telegram/ConfigManager.cpp`), used for reference only:

| DC | Address |
|----|---------|
| 1  | 149.154.175.10 |
| 2  | 149.154.167.40 |
| 3  | 149.154.175.117 |

The test RSA public key is also taken from tdlib (`td/telegram/net/PublicRsaKeySharedMain.cpp`).
The production key is the same one listed by tdlib and Telegram Android.

## Decisions

See [decisions/](decisions/) for ADRs.

## Build environment

- The build runs on a memory constrained WSL2 machine (about 11 GB). Heavy Gradle commands are
  wrapped in `systemd-run --user --scope -p MemoryMax=6G -p MemorySwapMax=2G`, and both the
  Gradle and Kotlin daemons have explicit heaps in `gradle.properties`.
- Gradle 9.8.0 prints a deprecation warning about `Configuration.setVisible(boolean)`. It comes
  from a third-party plugin applied by the build, not from the build scripts of this repository.

## Blockers

None yet.
