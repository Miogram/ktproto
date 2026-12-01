package cn.ellerotta.ktproto.session

import cn.ellerotta.ktproto.api.functions.auth.BindTempAuthKey
import cn.ellerotta.ktproto.api.functions.help.GetNearestDc
import cn.ellerotta.ktproto.api.types.UpdatesTooLong
import cn.ellerotta.ktproto.crypto.AuthKey
import cn.ellerotta.ktproto.crypto.SecureRandomSource
import cn.ellerotta.ktproto.mtproto.types.BadMsgNotification
import cn.ellerotta.ktproto.testing.FakeTelegramServer
import cn.ellerotta.ktproto.tl.toByteArray
import cn.ellerotta.ktproto.transport.Connection
import cn.ellerotta.ktproto.transport.ConnectionFactory
import cn.ellerotta.ktproto.transport.MtProtoTransport
import cn.ellerotta.ktproto.transport.TcpConnection
import cn.ellerotta.ktproto.transport.TransportClosedException
import cn.ellerotta.ktproto.transport.TransportOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * what someone on the network path does with captured, withheld or junk frames: none of it keeps a
 * dead connection alive, resets the reconnect backoff, fills the memory or moves the clock
 */
class OnPathAttacksTest {
    private val random = SecureRandomSource()

    /**
     * a client connection with the intermediate framing in the hands of someone on the path: it
     * records the server's frames ([received]), can stop passing them ([silent]) and sends frames of
     * its own ([inject]); without [inner] there is no server at all. [taken] counts the frames the
     * client started to read
     */
    private class PathConnection(private val inner: Connection?) : Connection {
        val received = CopyOnWriteArrayList<ByteArray>()
        val silent = AtomicBoolean(false)
        val taken = AtomicInteger()

        @Volatile
        var afterFrame: (PathConnection, ByteArray) -> Unit = { _, _ -> }
        private val frames = Channel<ByteArray>(Channel.UNLIMITED)
        private val delivered = AtomicLong()
        private var current = ByteArray(0)
        private var at = 0
        private val pump: Job? = inner?.let { connection ->
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    while (true) {
                        val head = connection.readExactly(4)
                        // a quick ack token: four bytes with the top bit set and nothing behind them
                        if (intLe(head) < 0) {
                            if (!silent.get()) frames.send(head)
                            continue
                        }
                        val body = connection.readExactly(intLe(head))
                        received += body
                        if (!silent.get()) frames.send(head + body)
                        afterFrame(this@PathConnection, body)
                    }
                } catch (e: Exception) {
                    frames.close(TransportClosedException("closed"))
                }
            }
        }

        fun inject(payload: ByteArray) {
            frames.trySend(intLe(payload.size) + payload)
        }

        /** a transport error, 4 bytes in the clear like telegram sends it */
        fun injectError(code: Int) = inject(intLe(code))

        override suspend fun write(bytes: ByteArray) {
            inner?.write(bytes)
        }

        override suspend fun readExactly(count: Int): ByteArray {
            val out = ByteArray(count)
            var filled = 0
            while (filled < count) {
                if (at == current.size) {
                    current = frames.receiveCatching().getOrNull() ?: throw TransportClosedException("closed")
                    at = 0
                    taken.incrementAndGet()
                }
                val n = minOf(count - filled, current.size - at)
                current.copyInto(out, filled, at, at + n)
                filled += n
                at += n
            }
            delivered.addAndGet(count.toLong())
            return out
        }

        override val bytesRead: Long get() = delivered.get()

        override fun close() {
            inner?.close()
            pump?.cancel()
            frames.close(TransportClosedException("closed"))
        }
    }

    private fun test(block: suspend CoroutineScope.(FakeTelegramServer) -> Unit) = runBlocking {
        FakeTelegramServer().use { server -> withTimeout(60_000) { block(server) } }
    }

    private suspend fun permanentKey(server: FakeTelegramServer, ids: MessageIdGenerator): AuthKeyResult {
        val handshake = MtProtoTransport.connect("127.0.0.1", server.port, TransportOptions(), TcpConnection.factory(), random)
        try {
            return AuthKeyExchange(handshake, listOf(server.publicKey), server.address.handshakeDcId, random, ids).run()
        } finally {
            handshake.close()
        }
    }

    private suspend fun open(
        server: FakeTelegramServer,
        factory: ConnectionFactory,
        config: SessionConfig = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100),
        clock: Clock = Clock.System,
        log: MutableList<String> = CopyOnWriteArrayList(),
        ids: MessageIdGenerator = MessageIdGenerator(),
    ): MtProtoSession {
        val key = permanentKey(server, ids)
        // plain: the path reads and injects frames as they are on the wire
        val connect = suspend { MtProtoTransport.connect("127.0.0.1", server.port, TransportOptions(obfuscated = false), factory, random) }
        return MtProtoSession(key.authKey, key.serverSalt, ids, random, connect, config, { log += it }, clock).also { it.start() }
    }

    private fun pathFactory(connections: MutableList<PathConnection>) = ConnectionFactory { host, port ->
        PathConnection(TcpConnection.factory().connect(host, port)).also { connections += it }
    }

    /** an odd server msg_id of now, unique within the test */
    private var counter = 0L

    private fun serverId(offsetSeconds: Long = 0): Long {
        val seconds = System.currentTimeMillis() / 1000 + offsetSeconds
        counter += 4
        return (seconds shl 32) or (counter + 1)
    }

    /** pushes a content-related update and returns its packets as someone on the path captured them */
    private suspend fun capture(server: FakeTelegramServer, path: PathConnection, pushes: List<ByteArray>): List<ByteArray> {
        val seen = pushes.size
        val mark = path.received.size
        server.pushRaw(UpdatesTooLong.toByteArray(), contentRelated = true)
        withTimeout(5_000) { while (pushes.size == seen) delay(20) }
        delay(300)
        return path.received.drop(mark).also { assertTrue(it.isNotEmpty()) }
    }

    @Test
    fun aReplayedPacketIsNoSignOfLifeAndIsNotAcknowledgedAgain() = test { server ->
        val clock = TestClock()
        val connections = CopyOnWriteArrayList<PathConnection>()
        val log = CopyOnWriteArrayList<String>()
        val session = open(server, pathFactory(connections), clock = clock, log = log)
        val pushes = CopyOnWriteArrayList<ByteArray>()
        val receiver = launch(start = CoroutineStart.UNDISPATCHED) { session.unhandled.collect { pushes += it } }
        assertEquals(server.dcId, session.invoke(GetNearestDc).thisDc)
        val path = connections.single()
        delay(300)
        val captured = capture(server, path, pushes)
        clock.advance(1_000)
        withTimeout(5_000) { while (server.receivedAcks.isEmpty()) delay(20) }
        delay(300)
        val acks = server.receivedAcks.size
        // the path black-holes the server from now on and replays the packet every 10 s
        path.silent.set(true)
        repeat(2) {
            clock.advance(10_000)
            captured.forEach { path.inject(it) }
            delay(300)
        }
        clock.advance(1_000)
        delay(500)
        assertEquals(acks, server.receivedAcks.size, "a replay was acknowledged again")
        assertEquals(1, pushes.size, "a replay is not processed twice")
        assertEquals(1, connections.size, "still within the ping interval and its grace")
        // 32 s after the last real message: the replays did not count, the connection is replaced. the replay goes first, so
        // its bytes are no frame still arriving when the time is up
        captured.forEach { path.inject(it) }
        delay(300)
        clock.advance(10_000)
        withTimeout(5_000) { while (connections.size < 2) delay(20) }
        assertTrue(log.any { it.startsWith("no data for") }, log.toString())
        assertEquals(server.dcId, withTimeout(5_000) { session.invoke(GetNearestDc) }.thisDc)
        receiver.cancel()
        session.close()
    }

    @Test
    fun aReplayDoesNotHoldACallPastTheAnswerTimeout() = test { server ->
        val clock = TestClock()
        val connections = CopyOnWriteArrayList<PathConnection>()
        val session = open(server, pathFactory(connections), clock = clock)
        val pushes = CopyOnWriteArrayList<ByteArray>()
        val receiver = launch(start = CoroutineStart.UNDISPATCHED) { session.unhandled.collect { pushes += it } }
        assertEquals(server.dcId, session.invoke(GetNearestDc).thisDc)
        val path = connections.single()
        delay(300)
        val captured = capture(server, path, pushes)
        path.silent.set(true)
        // the call takes a ping along; the path answers with the replay every second
        val pings = server.events.count { it == "ping_delay_disconnect" }
        val call = async { session.invoke(GetNearestDc) }
        withTimeout(5_000) { while (server.events.count { it == "ping_delay_disconnect" } == pings) delay(20) }
        repeat(3) {
            clock.advance(1_000)
            captured.forEach { path.inject(it) }
            delay(300)
        }
        assertEquals(1, connections.size, "still within the answer timeout")
        // 4 s after the call: its bytes were no answer arriving either, a second connection takes the call
        clock.advance(1_000)
        assertEquals(server.dcId, withTimeout(5_000) { call.await() }.thisDc)
        assertEquals(2, connections.size)
        receiver.cancel()
        session.close()
    }

    @Test
    fun junkAndNotFoundOnEveryConnectionBackOffToTheCap() = test { server ->
        val permanent = permanentKey(server, MessageIdGenerator()).authKey
        val connects = CopyOnWriteArrayList<Long>()
        val factory = ConnectionFactory { host, port ->
            connects += System.nanoTime()
            var plain = 0
            PathConnection(TcpConnection.factory().connect(host, port)).also { path ->
                path.afterFrame = { p, body ->
                    // the third plain answer ends the temporary key exchange: from then on only the path talks
                    if (body.size >= 8 && body.copyOf(8).all { it == 0.toByte() } && ++plain == 3) {
                        p.silent.set(true)
                        p.inject(random.bytes(64))
                        p.injectError(-404)
                    }
                }
            }
        }
        val keys = TemporaryKeys(
            listOf(server.publicKey),
            handshakeDcId = { server.address.handshakeDcId },
            bind = { permAuthKeyId, nonce, expiresAt, encryptedMessage -> BindTempAuthKey(permAuthKeyId, nonce, expiresAt, encryptedMessage) },
        )
        val connect = suspend { MtProtoTransport.connect("127.0.0.1", server.port, TransportOptions(obfuscated = false), factory, random) }
        val config = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 50, maxReconnectDelayMillis = 800)
        val session = MtProtoSession(permanent, 0L, MessageIdGenerator(), random, connect, config, temporaryKeys = keys)
        session.start()
        withTimeout(30_000) { while (connects.size < 8) delay(20) }
        session.close()
        val gaps = connects.zipWithNext { a, b -> (b - a) / 1_000_000 }
        // backoffs of 50, 100, 200, 400, 800, 800 and 800 ms, each plus a key exchange; the junk frame used to reset it to 50
        assertTrue(gaps.takeLast(2).all { it >= 750 }, "gaps between connections in ms: $gaps")
    }

    @Test
    fun aFloodOfFramesWaitsInTheSocketNotInMemory() = runBlocking {
        withTimeout(60_000) {
            val connections = CopyOnWriteArrayList<PathConnection>()
            val factory = ConnectionFactory { _, _ -> PathConnection(null).also { connections += it } }
            val connect = suspend { MtProtoTransport.connect("127.0.0.1", 1, TransportOptions(obfuscated = false), factory, random) }
            // the actor stops at the first frame it discards, as a slow phone decrypting large frames would
            val stall = CountDownLatch(1)
            val logger = ProtocolLogger { if (it.startsWith("discarding invalid message")) stall.await() }
            val session = MtProtoSession(AuthKey(random.bytes(256)), 0L, MessageIdGenerator(), random, connect, SessionConfig(fetchFutureSalts = false), logger)
            session.start()
            withTimeout(5_000) { while (connections.isEmpty()) delay(10) }
            val path = connections.single()
            val frame = random.bytes(64 * 1024)
            repeat(400) { path.inject(frame) }
            delay(1_000)
            val taken = path.taken.get()
            stall.countDown()
            session.close()
            // 25 mib sent: the reader took what fits into the queue and left the rest in the socket
            val fits = (MAX_QUEUED_FRAME_BYTES / frame.size).toInt()
            assertTrue(taken in fits..fits + 3, "the reader took $taken of 400 frames, $fits fit")
        }
    }

    @Test
    fun aClockNoticeAboutNoMessageWaitingChangesNeitherClockNorSession() = test { server ->
        val ids = MessageIdGenerator()
        val log = CopyOnWriteArrayList<String>()
        val session = open(server, TcpConnection.factory(), ids = ids, log = log)
        assertEquals(server.dcId, session.invoke(GetNearestDc).thisDc)
        val offset = ids.timeOffsetMillis
        // a client msg_id nothing waits for, as in a notification withheld or replayed by the path
        val unknown = (System.currentTimeMillis() / 1000 shl 32) or 4
        for (code in listOf(16, 17)) {
            // 400 s old: outside the window, where only these notices are taken
            server.pushRaw(BadMsgNotification(unknown, 1, code).toByteArray(), serverId(-400))
        }
        server.pushRaw(BadMsgNotification(unknown, 1, 17).toByteArray())
        withTimeout(5_000) { while (log.count { it.startsWith("ignoring bad_msg_notification") } < 3) delay(20) }
        assertTrue(abs(ids.timeOffsetMillis - offset) < 5_000, "offset moved from $offset to ${ids.timeOffsetMillis}")
        assertTrue(log.none { it.startsWith("started new session") }, log.toString())
        assertEquals(server.dcId, session.invoke(GetNearestDc).thisDc)
        assertEquals(1, server.events.count { it == "new_session_created" })
        session.close()
    }
}

private fun intLe(b: ByteArray): Int =
    (b[0].toInt() and 0xFF) or ((b[1].toInt() and 0xFF) shl 8) or ((b[2].toInt() and 0xFF) shl 16) or ((b[3].toInt() and 0xFF) shl 24)

private fun intLe(value: Int): ByteArray =
    byteArrayOf(value.toByte(), (value ushr 8).toByte(), (value ushr 16).toByte(), (value ushr 24).toByte())
