# 0169 - no local name lookup for dc addresses, and a deadline for proxy names

findings L11 and L12 of the security review of 18 november 2026 (`docs/11-18-sec-review.md`)

## what

- L11: a socks5 `CONNECT` host with a `:` must be an ipv6 literal (an ipv4-mapped one goes as its
  ipv4 address); anything else is refused before `InetAddress` sees it. `dcAddresses` drops dc
  options whose `ip_address` is no ipv4 or ipv6 literal. the literal checks of `parseDcAddress`
  moved to `ktproto-transport` (`isIpv4Literal`, `isIpv6Literal`, internal api)
- L12: `TcpConnection.factory` looks a name up (a proxy's host; ip literals need none) on a daemon
  thread of its own and waits for it at most the connect timeout; a cancelled or timed out lookup
  is left to finish alone, so a ping or reconnect returns at once

## why

- `InetAddress.getByName` resolves whatever is no literal with the local resolver: a dc address
  with a `:` that a hostile server announced went to the local dns, outside the socks5 proxy the
  user set up to hide their traffic
- the lookup ran inside the `coroutineScope` of the connect, outside the connect timeout, and the
  os resolver cannot be interrupted: with dns dropped on the path a proxy ping or a reconnect hung
  until the resolver gave up

## verification

new tests: `ProxyTransportTest.aSocks5HostWithAColonThatIsNoIpv6LiteralIsNotResolvedHere` and
`DownloadTest.dcOptionsThatAreNoIpLiteralAreDropped`. the lookup deadline has no test: a resolver
that hangs cannot be made on the test machine without a fake of the os resolver

```
./gradlew :ktproto-transport:test :ktproto-client:test --tests '*DownloadTest' --tests '*PushTest' --tests '*ProxyTest' --tests '*DialerTest'
ktproto-client (test)                         tests    60  skipped   0  failed   0
./gradlew :ktproto-transport:test   (after the test's host list was fixed: a name in brackets without `:` goes to the proxy, which is right)
BUILD SUCCESSFUL in 8s
ktproto-transport (test)                      tests    27  skipped   0  failed   0
```

## left

nothing
