# 0125. DC_UPDATE takes ip literals only

## what

- `applyDcUpdate` (on `TelegramClient` and `SessionStorage`) accepts `custom.addr` only as an ipv4
  literal (four decimal parts 0 to 255, no leading zero) or an ipv6 literal (groups of 1 to 4 hex
  digits, `::` once, an ipv4 tail, no zone), with a port; a host name is refused like any other
  bad address and nothing is stored

## why

security audit of 5 november 2026 (Miogram `docs/SECURITY.md`, low, library): any `host:port` was
stored as the first address of the dc. telegram sends ip literals only; a host name would be
resolved through whatever dns the device uses at the next connect, so a pushed name (or a replayed
push, noted under "by design" in the audit) would put the dns server in charge of the address. the
key exchange still pins the rsa keys, so this narrows the input rather than closing a hole

## based on

- https://core.telegram.org/api/push-updates (`DC_UPDATE`: "server address with port number in
  the format `111.112.113.114:443`")
- rfc 4291 section 2.2 (text forms of ipv6 addresses)

## verification

```
./gradlew :ktproto-crypto:test :ktproto-session:test --tests '*HostileMessagesTest*' --tests '*AuthKeyExchangeGoldenTest*' --tests '*FakeServerSessionTest*' --tests '*TemporaryKeysTest*' :ktproto-client:test --tests '*PushTest*'
BUILD SUCCESSFUL in 1m 2s
PushTest tests=13 failures=0
```

`PushTest.aPushedDcAddressCanBeStoredWithoutAClient`: ipv4, bracketed ipv6 and ipv4-mapped ipv6
stored; `dc2.evil.example:443`, `localhost:443`, a bracketed name, three or five ipv4 parts, 256, a
leading zero, a sign, a zone, two `::`, nine groups, a five digit group, an ipv4 head and a bad
ipv4 tail refused with the list unchanged

## left

- nothing
