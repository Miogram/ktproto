# 0209. file sessions follow the ip version the main session connected over, not every address it tried

## what

- `TelegramClient`: the main session pins its dc's ip version (`pinIpVersion`) after its dial, to the version of the
  address that connected (`Dialer.address`), instead of before each address the dialer starts. file sessions on the other
  version close only once the main session holds a connection of the new one; the log line says so ("the main session of
  dc 2 connected over ipv6: closing N file session(s) on the other ip version"). `dialer()` lost its `main` flag, the
  dialer's `open` is `connectTo` for every session again
- testing: `FakeSocks5Proxy.connectDelayMillis` (a wait before the proxy connects to a target port, like a vpn whose
  connects take a while); the client tests' `LatencyProxy` counts what it accepted (`accepted`) and can end its open
  connections (`dropLinks`)

## why

a closed-beta tester (oneplus, android 16, russia, a sing-box style vpn: every socket from `172.19.0.1`, no ipv6 route)
said media loads very slowly. his protocol log (`/tmp/medialog/protocol-log.txt`, 24 november 2026 20:29–20:52):

- the dialer starts more than the address that connects: the happy eyeballs race starts the next address after 250 ms,
  and after a connection that sent nothing (most of his closes, 0210) it starts with the next address, which on dc 2 is
  the ipv6 one. 0199 pinned the version of each address started, so every such dial closed the file sessions on ipv4 for
  an ipv6 that fails at once: `20:40:44.359 dc 2 149.154.167.41:443 sent nothing …`, `20:40:44.372 the main session of dc
  2 dials over ipv6: closing 1 file session(s)`, `20:40:44.392 … 000a:443 unreachable: … Host unreachable`,
  `20:40:44.398 connected` (over ipv4). the same at 20:38:04 (1), 20:41:15 (2) and 20:51:16, there with 6 file sessions,
  every download in flight
- the pin ended at the last address started. after the vpn came back at 20:38:19 the ipv4 connects were slow, the ipv6
  address started 250 ms in and failed (20:38:20.099), the main session connected over ipv4 (20:38:20.916) and the pin
  stayed on ipv6: the dc 2 file sessions dialed only the ipv6 media address, `20:38:34.307 dc 2 2001:…:0007:443
  unreachable … next connect in 1 s, attempt 2` up to `next connect in 30 s, attempt 7` at 20:40:17, 1 min 43 s without
  any media of dc 2 while the main session worked

0199's reason stays: the main session and its file sessions in one ip version, as a vpn may route the two out different
ways. only a connection makes the main session use a version; an address that never connected used none.
telegram android goes ipv4 only whenever the phone has an ipv4 address (`ConnectionsManager.getIpStrategy`), and its
download connections take the download addresses of that one version (`Connection::connect`), so it never tries ipv6 on
this phone at all

## based on

- the tester's log above; https://core.telegram.org/constructor/dcOption (`ipv6`, `media_only`)
- telegram android: `ConnectionsManager.java` (`getIpStrategy`), tgnet `Connection.cpp` (`connect`: ip strategy,
  `TcpAddressFlagDownload` with the fall back to ipv4)
- journal 0199 (the rule this narrows), rfc 8305 (the race)

## verification

failing first (`./gradlew :ktproto-client:test --tests '*ParallelSessionsTest.aMainSessionTrying*' --tests
'*ParallelSessionsTest.fileSessionsTakeTheIpVersionTheMainSession*'`, mac, jvm):

- `aMainSessionTryingAnUnreachableIpv6AddressLeavesTheFileSessionsAlone`: `[the main session of dc 2 dials over ipv6:
  closing 4 file session(s) on the other ip version first]` (ipv6 options on closed ports, the main connection ended,
  the next one accepted and closed, so the dial after it starts at ipv6)
- `fileSessionsTakeTheIpVersionTheMainSessionConnectedOverNotTheLastOneItTried`: `no download in 20 s: the file
  sessions dial the ipv6 media address` (through `FakeSocks5Proxy` with 600 ms ipv4 connects; its first version passed
  before the fix, as the main session never dialed again after the config named the ipv6 address: it now ends the main
  connection after the login)

with the fix: `./gradlew --continue :ktproto-transport:test :ktproto-session:test :ktproto-testing:test
:ktproto-client:test`: `BUILD SUCCESSFUL in 3m 55s`, client 292, session 92, testing 12, transport 32 tests, 0 failures;
0199's `fileSessionsTakeTheIpVersionOfTheMainConnectionAndFollowIt` (ipv4 and ipv6 never open together for 150 ms) passes

## left

- the overlap 0199 avoided while the main session dialed is now the moment between its connect over the new version and
  the file sessions' close; the 150 ms check of 0199's test holds
- dials still start ipv6 addresses on a phone without ipv6; they fail at once and cost nothing. ipv4 only while the
  phone has ipv4 (telegram android's rule) would need the device's addresses, which only the app or `ktproto-android` sees
