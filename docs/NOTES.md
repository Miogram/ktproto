# notes

blockers, decisions and spec discrepancies found while building ktproto

## spec discrepancies

### `string` vs `bytes` in the MTProto schema

the [auth key page](https://core.telegram.org/mtproto/auth_key) declares binary fields such as
`pq`, `p`, `q`, `encrypted_data` as `string`. the current
[MTProto schema](https://core.telegram.org/schema/mtproto) declares them as `bytes`. both have the
same wire format, so the generator follows the schema and maps them to `ByteArray`

### `Server_DH_Params` has a single constructor

the auth key page still describes `server_DH_params_fail`, but the current MTProto schema only
contains `server_DH_params_ok#d0e8075c`. the generated code therefore represents the type by the
`ServerDHParamsOk` class directly. a failed `req_DH_params` is reported by the server as a
transport error (-404), which the transport layer surfaces

### test DC addresses

the docs say the test DC addresses are shown in the API development tools panel on
my.telegram.org. they are not listed on core.telegram.org. the addresses used here come from
tdlib (`td/telegram/ConfigManager.cpp`), used for reference only:

| DC | Address |
|----|---------|
| 1  | 149.154.175.10 |
| 2  | 149.154.167.40 |
| 3  | 149.154.175.117 |

the test RSA public key is also taken from tdlib (`td/telegram/net/PublicRsaKeySharedMain.cpp`)
The production key is the same one listed by tdlib and Telegram Android

## decisions

see [decisions/](decisions/) for ADRs

## style

- comments and docs start lowercase and have no trailing dot; Gradle files have no comments;
  KDoc is one short line plus an optional link to core.telegram.org

## build environment

- the build runs on a memory constrained WSL2 machine (about 11 GB). heavy Gradle commands are
  wrapped in `systemd-run --user --scope -p MemoryMax=6G -p MemorySwapMax=2G`, and both the
  Gradle and Kotlin daemons have explicit heaps in `gradle.properties`
- gradle 9.8.0 prints a deprecation warning about `Configuration.setVisible(boolean)`. it comes
  from a third-party plugin applied by the build, not from the build scripts of this repository

## client decisions

- the client does not hard-code dc4/dc5 of the test servers: only dc1-3 are published as test
  dcs, but every address announced by `help.getConfig` (any dc id, media-only entries included)
  replaces the built-in list, and migrations to any dc id work
- download sessions are separate sessions on the regular dc address; media-only endpoints are
  stored but not used yet
- the salt of a restored key is not stored; the first message gets `bad_server_salt`, which the
  session handles

## blockers

none yet
