# 0211. the transport is obfuscated by default

## what

- `TransportOptions.obfuscated` is true by default: every connection opens with the 64 random bytes of transport
  obfuscation and the stream is aes-256-ctr encrypted (`ObfuscatedConnection`); `TransportOptions(obfuscated = false)`
  still gives the plain transport. `ClientConfig` and `androidClientConfig` take the default, so miogram changes with the
  next ktproto
- tests whose fake path reads or drops the bytes on the wire (`OnPathAttacksTest`'s `PathConnection`,
  `FakeServerSessionTest`'s `SilenceableConnection`) ask for the plain transport; the fake server takes both
- `README.md`, `docs/PROTOCOL.md` say so

## why

the tester of 0209 and 0210 is in russia behind a vpn whose upstream ends ~40 % of his connections right after their first
bytes. miogram used ktproto's default, the plain intermediate transport: every connection began with `ee ee ee ee`
followed by each message's length and auth key id in the clear, a fixed signature a dpi box matches at the first packet.
telegram's transports page: obfuscation is there "to prevent ISPs from blocking MTProto connections based on the protocol
tag"; telegram android sends the obfuscation init on every connection (tgnet `Connection::sendData`, abridged inside
it, padded intermediate with dd secrets, fake tls with ee secrets), never a plain tag. whether dpi ends this tester's
connections cannot be told from the phone (the vpn's local tcp stack ends them either way, see 0210), but no client
should open with a signature telegram's own apps never send. the cost is one aes-ctr pass over the bytes and 64 bytes per
connection

## based on

- https://core.telegram.org/mtproto/mtproto-transports#transport-obfuscation
- telegram android tgnet `Connection.cpp` (`sendData`: the 64-byte init, `ProtocolTypeEF`/`DD`/`TLS`)
- journal 0010 (the obfuscation code, tested since then)

## verification

failing first (`./gradlew :ktproto-transport:test --tests '*TcpTransportTest.theDefaultTransport*'`, mac, jvm):
`theDefaultTransportShowsNoProtocolTagOnTheWire`: `the first bytes on the wire: eeeeeeee ==> expected: <64> but was: <4>`

with the fix: the first write is the 64-byte init, its first int is not the tag and no run of four zero bytes of the
40-byte zero message follows in the clear. `./gradlew --continue :ktproto-transport:test :ktproto-session:test
:ktproto-testing:test :ktproto-client:test`: `BUILD SUCCESSFUL in 3m 55s`, transport 32, session 92, testing 12, client
292 tests, 0 failures (every client test now runs obfuscated against the fake cluster); `:ktproto-secret:test
:ktproto-android:testDebugUnitTest :integration-tests:compileIntegrationTestKotlin`: `BUILD SUCCESSFUL`, secret 7 and
android 9 tests, 0 failures

## left

- the integration tests against telegram's test dcs were not run (no credentials here); `AuthKeyExchangeIT` covers the
  obfuscated transports against them already
- padded intermediate (random lengths) would hide message sizes too; telegram android uses abridged inside obfuscation for
  direct connections, so the intermediate default stays
