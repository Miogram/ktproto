# 0147. socket deadlines, fake tls buffers that grow, a deadline on cdn calls

## what

findings M1, L3 and L11 of the security review of 10 november 2026 (`docs/10-11-sec-audit.md`)

- M1, `TcpConnection` (`Connection.kt`): `readExactly` and `write` run their blocking socket call
  in a child on `Dispatchers.IO` (`blocking`) and close the socket when their caller is cancelled,
  as the connect already did. the child never fails its scope (`runCatching`), so a cancelled
  caller gets its own cancellation (`withTimeout` its `TimeoutCancellationException`,
  `withTimeoutOrNull` its null), not the error of the closed socket. a write goes out in 16 kib
  steps, each with `writeStallMillis` (30 s, a parameter of `TcpConnection.factory` and `wrap`);
  a step that sends nothing in that time closes the socket and throws `TransportClosedException`
  ("write stalled")
- M1, `MtProtoTransport.connect`: the handshake after the tcp connect (socks5, fake tls, the
  obfuscation init or the protocol header) runs under one deadline, `handshakeTimeoutMillis`
  (10 s); past it the connection is closed and `TransportClosedException` thrown
- M1, `pingProxy`: `withTimeoutOrNull` instead of `withTimeout`; a proxy that does not answer in
  `timeoutMillis` throws `TransportClosedException` ("did not answer within"), no
  `TimeoutCancellationException`
- L3, `FakeTlsConnection.readExactly`: the buffer starts at the smaller of the count and 64 kib and
  doubles as records arrive (`growingBuffer`, `grownFor`, shared with `readGrowing`)
- L11, `CdnConnections.invoke`: every cdn call, its connect and key exchange included, has
  `callTimeoutMillis` (30 s, an internal var the test shortens); past it `MtProtoException`, which
  `Download.fromCdn` treats like every cdn failure: the part and the rest of the download come from
  the master dc. `downloadFile`'s kdoc names the timeout

## why

M1: a blocking `Socket` read or write does not look at coroutine cancellation, and `withContext`
returns only when its block does, so a `withTimeout` around a read could not fire (the review
measured 7955 ms for `withTimeout(1000)` against a peer silent for 8 s). the attack: a proxy
operator, a `tg://proxy` / `tg://socks` link to a tarpit or someone on the path accepts tcp and
stays silent. `pingProxy` never returned and held one `Dispatchers.IO` thread and one socket per
call (64 of them starve every socket read of the process); a stall inside a socks5 or fake tls
handshake kept the session's connection loop in `dialing.join()`, so turning the proxy off did not
recover; the 15 s step timeout of `AuthKeyExchange` could not fire either; and a peer that stops
reading held the session actor in `write` with its own watchdog, since the actor sends and ticks
on one coroutine. now every cancellation closes the socket, so `dialing.cancel()`, the key
exchange step timeout, `pingProxy`'s timeout and `MtProtoSession.close` end a read or write at
once, and the write stall ends the actor's write without anyone cancelling it

alternatives not taken:

- `soTimeout`: it covers reads only, a stalled write blocks on regardless; and it ends a read by
  polling (a read that times out, a cancellation check, the next read), which wakes idle
  connections for nothing and still leaves a cancelled caller waiting up to one timeout
- an idle timeout on reads: an idle connection is normal (updates come when they come); the
  session judges it with pings and `answerTimeoutMillis`, the transport has no business there
- `runInterruptible`: `Socket` streams ignore `Thread.interrupt` on platform threads
- one deadline over a whole write: a 512 kb upload part on a slow link legitimately takes long;
  the stall counts per 16 kib step, so only a write that does not move ends (0.5 kib/s)
- a `TimeoutCancellationException` out of `pingProxy` or `connect`: callers rethrow
  cancellations (Miogram's `ProxyRepository.check` does), so a timeout would have vanished as a
  cancellation of the caller instead of showing the proxy as unavailable

L3: journal 0131 made `TcpConnection` grow its frame buffer, but through an `ee` proxy the frame
length is read through `FakeTlsConnection`, which still allocated `ByteArray(count)`: up to 16 mib
(`MAX_PACKET_SIZE`) per frame header, and aes-ctr is malleable, so the path flips a length bit
without the key. the records themselves are at most 64 kib (a two byte length) and stay as they are

L11: the fallback to the master dc ran on an exception only, so a cdn that completes the handshake
and never answers `upload.getCdnFile` (or answers pings and nothing else) hung the download for
good, against NOTES "a broken or hostile cdn costs speed, not the file". 30 s covers a 128 kb part
behind three others on a slow link, or a connect and a key exchange; a cdn slower than that loses
the download to the master dc, which costs only speed. the deadline sits in `CdnConnections.invoke`
so it covers the session setup as well as the call

## based on

- https://core.telegram.org/mtproto/mtproto-transports (framing, obfuscation, the mtproxy
  transports)
- https://core.telegram.org/cdn (redirects and hash checks; the library continues every cdn
  failure on the master dc, NOTES "security review")
- https://www.rfc-editor.org/rfc/rfc1928 (socks5)
- `docs/10-11-sec-audit.md` M1, L3, L11 and its M1 reproduction

## verification

run from the app's tree, one gradle at a time:

```
/tmp/miogram-gradle.sh --continue :ktproto:ktproto-transport:test :ktproto:ktproto-session:test :ktproto:ktproto-client:test --tests '*ProxyTest' --tests '*DownloadTest' :data:ktproto:testDebugUnitTest --tests '*ProxyRepositoryTest'
BUILD FAILED in 7m 32s
ktproto-transport 26 tests 0 failed; ktproto-client (ProxyTest 4, DownloadTest 27) 31 tests 0 failed;
Miogram ProxyRepositoryTest 4 tests 0 failed; ktproto-session 87 tests 4 failed
```

the 4 session failures are all in `AuthKeyExchangeHostileAnswersTest`, the test of review items M2
and L2 written alongside this change, whose fixes in `AuthKeyExchange` were not in the tree yet
(the fingerprint list in the message, an `IllegalArgumentException` for a 16 byte answer, no
answer cap); every other session test passed over the new `TcpConnection`

new tests and their times in that run:

- `TcpTransportTest.aReadFromASilentPeerEndsWithItsCaller` (0.31 s): `withTimeout(300)` around
  `readExactly` on a tarpit (accepts, silent for 10 s) ends with `TimeoutCancellationException` in
  under 3 s and the next read throws `TransportClosedException`
- `TcpTransportTest.aWriteToAPeerThatStopsReadingEndsAfterTheStall` (0.53 s): writes of 1 mib to a
  tarpit with `writeStallMillis = 500` end with "write stalled" in under 8 s
- `TcpTransportTest.aWriteToAPeerThatStopsReadingEndsWithItsCaller` (1.02 s): the same writes under
  `withTimeout(1000)` end with the timeout in under 4 s
- `ProxyTransportTest.aStalledProxyHandshakeEndsAtTheDeadline` (1.05 s): a silent socks5 proxy
  and a silent `ee` proxy end `MtProtoTransport.connect(handshakeTimeoutMillis = 500)` with
  `TransportClosedException` "... within 500 ms" in under 3 s each
- `ProxyTransportTest.fakeTlsDoesNotAllocateTheLengthAFrameAnnounces` (0.02 s): over an in-memory
  connection, after a signed server hello, `readExactly(MAX_PACKET_SIZE)` with one record of 4
  bytes and then the end allocates less than 256 kib on the thread
  (`ThreadMXBean.currentThreadAllocatedBytes`)
- `ProxyTest.pingProxyToATarpitFailsWithinItsTimeout` (3.0 s with the client's connect): socks5 and
  `ee` tarpits, `pingProxy(timeoutMillis = 1000)` throws `TransportClosedException` "within
  1000 ms" in under 3 s each, and the client's own connection still works
- `DownloadTest.aCdnThatNeverAnswersMovesTheDownloadToTheMasterDc` (3.9 s): the fake cdn's
  `upload.getCdnFile` handler waits for ever, `callTimeoutMillis = 2000`: the download finishes
  inside 20 s with every byte right, the cdn got the call, served nothing, and every part came
  from the master dc

the tests were not run against the code before the change. by that code: the read and write
tests block until the tarpit closes at 10 s (the review's reproduction is the read case), the
stall test does not compile (no `writeStallMillis`), the handshake test has no deadline parameter
and its connect blocks 10 s, the fake tls test allocates the announced 16 mib, `pingProxy` returns
after the tarpit's 10 s, and the cdn download never ends (the test's `withTimeout(20_000)` fails).
not run: `./gradlew build`, `scripts/check-all.sh`, the app's assemble

## left

- a cdn that answers slower than 30 s loses each new download to the master dc after its first
  part; its session stays open until the idle reaper closes it
- the write stall measures 16 kib steps; a link slower than 0.5 kib/s for 30 s is cut
