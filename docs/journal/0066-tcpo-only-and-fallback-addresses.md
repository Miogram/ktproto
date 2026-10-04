# 0066. no tcpo_only options, every other address kept

## what

- `dcAddresses` drops every `tcpo_only` option, with or without an obfuscated transport, and
  keeps each remaining address once (equal id, host, port and kind count as one). before, it
  kept `tcpo_only` options when the transport was obfuscated and only the first option per dc,
  `media_only` flag and ip version
- every remaining address of a dc is a candidate of its dialer: when one does not answer, the
  next one of the same kind is tried, in the order of the config (ipv4 before ipv6 and, for file
  sessions, media first as before)

## why

a `tcpo_only` option names the secret to use with transport obfuscation, which ktproto does not
send, so such an address may not accept the connection. listed before the regular option of the
same dc, kind and ip version it was the only address kept, and the regular one was gone. the
first-per-kind rule also dropped every second ipv4 address telegram announced, so one
unreachable address failed the dc although the config named another

## based on

- https://core.telegram.org/constructor/dcOption: `tcpo_only` "whether this DC only supports
  connection with transport obfuscation", `secret` "if the tcpo_only flag is set, specifies the
  secret to use when connecting using transport obfuscation"
- https://core.telegram.org/api/datacenter (several addresses per dc in `help.getConfig`)

## verification

- before the fix, `./gradlew :ktproto-client:test --tests '*DownloadTest*'`: 19 tests, 2 failed:
  `tcpoOnlyOptionsAreDroppedAndEveryOtherAddressIsKept` (`expected: <[2.2.2.2:1, 2.2.2.3:443,
  2.2.2.4:1]> but was: <[5.5.5.5:1]>`) and `everyAddressOfADcIsAFallback` (timed out after
  120 s: the download session only had the closed address)
- after: `./gradlew :ktproto-client:test`: 91 tests, 0 failed
- `./gradlew :ktproto-client:test --tests '*DownloadTest' --rerun` three times: 19 tests,
  0 failures each time (8.3 s, 8.1 s, 8.4 s)

## left

- `tcpo_only` addresses come back only with support for their secret
