# 0043. media dcs and the ipv6 fallback

## what

- `help.getConfig` options are kept with ipv6 ones now (`dcAddresses`): no cdn options,
  `tcpo_only` ones only with obfuscation as before, the first option per dc, `media_only` flag
  and ip version. `DcAddress` has an `ipv6` property, by default derived from the host, so the
  stored session format is unchanged and restored addresses keep their ip version
- every session dials a list of addresses (`Dialer`): ipv4 before ipv6, and for download
  sessions the `media_only` address before the regular one of the same ip version
  (`candidates`). an address that fails to connect is skipped; the one that worked is tried
  first on the next reconnect
- the permanent auth key of a dc is still created over a regular address with the positive dc
  id in `p_q_inner_data_dc`; download sessions then use that key on the media address
- no `preferIpv6` switch: ipv6 is only a fallback, which also covers ipv6-only networks
- `FakeTelegramServer`: a second listener for the media-only address (`mediaPort`,
  `mediaOption`, a `media connection` event, the handshake expects the negative dc id there) and
  `dcOptions`, what `help.getConfig` announces for the dc

## why

agents guide p1 item 5: media-only addresses from `help.getConfig` were stored but unused, and
ipv6 options were dropped, so a client on a network where the ipv4 addresses do not work could
not connect

## based on

- https://core.telegram.org/api/datacenter
- https://core.telegram.org/constructor/dcOption
- https://core.telegram.org/mtproto/auth_key (dc id in `p_q_inner_data_dc`)

## verification

- `./gradlew :ktproto-client:test --tests '*DownloadTest*'`: 8 tests, 0 failed
  - the download session connects to the announced media address, the main session does not
  - an unreachable media address falls back to the regular one
  - an unreachable ipv4 address falls back to the ipv6 one
  - the order of the candidates (media first for downloads, ipv4 before ipv6, cdn and
    `tcpo_only` options left out)
- `./gradlew build`: passes; `scripts/test-summary.py`: 152 tests, 0 skipped, 0 failed
  (`ktproto-client` 44)

## left

- an unreachable address costs the connect timeout (10 s) before the next one is tried; the
  addresses are not raced
- cdn addresses are used by the cdn download (journal 0045)
