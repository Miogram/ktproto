# 0163 - no lookups outside the proxy or a deadline

## what

- transport: `ipLiteral(host)` (`@InternalKtprotoApi`) parses an ipv4 or ipv6 literal (brackets and a dotted ipv4
  tail allowed) without any resolver, null for anything else
- socks5 `CONNECT`: an ip literal goes as it is, a name as a name for the proxy, and text with a `:` that is no ipv6
  literal is refused with `TransportClosedException("… is not an ipv6 address")`; it went to
  `InetAddress.getByName`, which looks up what it cannot parse with the local resolver (review L11 of 18 november)
- client: `dcAddresses` drops dc options whose address is no ip literal; telegram sends none
- `TcpConnection.factory`: a name is looked up outside the caller's scope, within the connect timeout; the caller
  stops waiting at the timeout or when cancelled, the lookup ends on its own. an ip literal is never looked up.
  the lookup ran inside the scope of the connect, so a cancelled or timed out connect waited until the os resolver
  gave up (review L12)

## why

- L11: a hostile server can announce a dc address like `dc.example:443`; behind a socks5 proxy that name was resolved
  by the device's resolver, outside the proxy, which shows the user's network to whoever answers the lookup
- L12: `InetSocketAddress(host, port)` resolves in its constructor, blocking and deaf to cancellation and to closing
  the socket; with dns dropped on the path a ping or reconnect hung for the resolver's own timeout, up to tens of
  seconds per attempt

## based on

- https://www.rfc-editor.org/rfc/rfc1928 (socks5 address types), https://www.rfc-editor.org/rfc/rfc4291#section-2.2
  (ipv6 text forms)
- https://core.telegram.org/constructor/dcOption
- review `docs/11-18-sec-review.md`, L11 and L12

## verification

new `AddressLookupTest` (transport): socks5 addresses with a colon, literal parsing, a lookup that hangs for 5 s
against a connect timeout of 500 ms and against a caller cancelled after 300 ms, and a literal that must not reach
the lookup; new `DownloadTest.optionsThatAreNoIpLiteralAreDropped` (client)

before (the old connect with only the lookup passed in, `Socks5.kt` and `DcAddresses.kt` of `c36108c`):

```
$ ./gradlew :ktproto-transport:test --tests 'cn.ellerotta.ktproto.transport.AddressLookupTest' -q
5 tests completed, 4 failed
anIpLiteralIsNotLookedUp(): expected: <0> but was: <1>
aSocks5AddressWithAColonIsAnIpv6LiteralOrRefused(): Expected an exception of class
  cn.ellerotta.ktproto.transport.TransportClosedException to be thrown, but was java.net.UnknownHostException: dc.example:443: invalid IPv6 address
aLookupThatHangsEndsAtTheConnectTimeout(): 5033 ms
aCancelledConnectDoesNotWaitForItsLookup(): cn.ellerotta.ktproto.transport.TransportClosedException: cannot connect to dc.example:443: dc.example

$ ./gradlew :ktproto-client:test --tests '*DownloadTest.optionsThatAreNoIpLiteral*'
optionsThatAreNoIpLiteralAreDropped(): expected: <[2.2.2.2, 2001:67c:4e8:f002::a]> but was:
  <[dc2.evil.example, 2.2.2.2, dc2.evil.example:1, 2001:67c:4e8:f002::a]>
```

after (the client module run once with the other client fixes of this review):

```
$ ./gradlew :ktproto-transport:test
BUILD SUCCESSFUL in 7s
ktproto-transport (test)                      tests    31  skipped   0  failed   0
$ ./gradlew :ktproto-client:test
BUILD SUCCESSFUL in 2m 44s
ktproto-client (test)                         tests   264  skipped   0  failed   0
```

## left

- a lookup that hangs still holds one `Dispatchers.IO` thread until the resolver gives up; it no longer holds the
  caller
