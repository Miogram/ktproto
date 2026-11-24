# 0210. a connection that ended before any byte came back is dialed again after a second

## what

- `MtProtoSession`: when a connection ends without having read a single byte (`MtProtoTransport.bytesRead == 0`) and
  without a message that decrypted, the next dial comes after `SessionConfig.reconnectDelayMillis` (1 s by default) and
  the backoff starts over (`pauseAfterSilence`); also when it ended during the temporary key exchange. the wait is still a
  log line (`next connect in 1 s, attempt N`, the attempts still counted)
- unchanged: a failed connect and a connection that read bytes but never a message that decrypted (junk, -404: journal
  0149's L5) wait 1 s doubling up to `maxReconnectDelayMillis` (30 s); a connection that worked for a second is dialed
  again at once

## why

the tester of 0209 (sing-box style vpn on the phone, russia) sat on "Connecting…". in his log the vpn's tcp stack takes
every connect on the phone (connected 5–45 ms after the dial, median ~16 ms, while a round trip to telegram is ~80–90 ms)
and ends ~40 % of the connections 0.15–0.6 s later with a clean fin and nothing read ("disconnected: connection closed by
peer", then "… sent nothing on the last connection"; 35 in `protocol-log.txt`, 19 in the one before; the app's own https
to its server gets `SSLHandshakeException: connection closed < EOFException` the same way). the connection after such a
close mostly works, yet each one doubled the wait: `20:50:18.115 next connect in 8 s, attempt 5`, `20:50:26.289 next
connect in 16 s, attempt 6`, `20:51:50.721 8 s, attempt 5`, `20:51:59.028 16 s, attempt 6`; the temporary key exchange
the same in the older log (`20:10:45.625 temporary key exchange failed: connection closed by peer`, `next connect in 2 s`,
then `4 s`).

telegram android: a connection that connected and closed with no data (`reason == 2 && wasConnected &&
!hasSomeDataSinceLastConnect`) moves to the next port or address at once and the current dc's connection reconnects after
a fixed second (`reconnectTimer->setTimeout(1000, false)`); only `ECONNRESET` and `EHOSTUNREACH` back off, 50 ms doubling
to 400 ms. ktproto's dialer already moves on to the next address after such a connection (journal 0153, `Dialer`); the
growing wait was the difference left. a tcp connect that went through says the network is up, so the backoff starts over

## based on

- the tester's logs (`/tmp/medialog/protocol-log.txt`, `protocol-log-previous.txt`, logcat)
- telegram android tgnet `Connection.cpp` (`onDisconnectedInternal`, `connect`)
- journals 0141 (`STABLE_CONNECTION_MILLIS`), 0149 L5 (only a message that decrypted proves a connection), 0195 (the
  wait lines)

## verification

failing first (`./gradlew :ktproto-session:test --tests '*FakeServerSessionTest.aConnectionClosedBeforeAnyByte*'`, mac,
jvm): `aConnectionClosedBeforeAnyByteCameIsTriedAgainAfterTheFirstStep` (five connections closed before anything was read,
200 ms first step): `answered 6401 ms after the start` (0.2 + 0.4 + 0.8 + 1.6 + 3.2 s of waits)

with the fix: the call is answered within 3 s and the waits are five times `next connect in 200 ms`, attempts 2 to 6;
`./gradlew --continue :ktproto-transport:test :ktproto-session:test :ktproto-testing:test :ktproto-client:test`: `BUILD
SUCCESSFUL in 3m 55s`, session 92 and client 292 tests, 0 failures, `OnPathAttacksTest.junkAndNotFoundOnEveryConnection
BackOffToTheCap` among them

## left

- a path that ends every connection silently gets a dial a second for as long as the session is open, as telegram android
  does; miogram closes its connections 15 s after it goes to the background
- through a socks5 proxy the proxy's own reply counts as bytes read, so a silent target still backs off there, as the
  dialer's "sent nothing" does not see it either
