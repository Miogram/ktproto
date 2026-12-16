package cn.ellerotta.ktproto.session

import cn.ellerotta.ktproto.api.functions.help.GetNearestDc
import cn.ellerotta.ktproto.crypto.SecureRandomSource
import cn.ellerotta.ktproto.testing.FakeTelegramServer
import cn.ellerotta.ktproto.transport.Connection
import cn.ellerotta.ktproto.transport.ConnectionFactory
import cn.ellerotta.ktproto.transport.MtProtoTransport
import cn.ellerotta.ktproto.transport.TcpConnection
import cn.ellerotta.ktproto.transport.TransportClosedException
import cn.ellerotta.ktproto.transport.TransportOptions
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * a call on a stalled connection of a main session goes again under its msg_id on the connection dialed beside it once that
 * one answered, and the stalled one closes: the server's answer to that msg_id that was still on its way on the first
 * connection is the call's, from the server's cache (journal 0255, journal 0258)
 */
class MovedCallAnswerTest {
    private val random = SecureRandomSource()

    @Test
    fun theCallOfAStalledConnectionIsAnsweredOnceOverTheConnectionDialedBesideIt() = runBlocking {
        FakeTelegramServer().use { server ->
            withTimeout(60_000) {
                val config = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100)
                val clock = TestClock()
                val log = CopyOnWriteArrayList<String>()
                val connections = CopyOnWriteArrayList<HeldConnection>()
                val holdNew = AtomicBoolean(false)
                val factory = ConnectionFactory { host, port ->
                    val socket = withContext(Dispatchers.IO) { Socket(host, port).apply { tcpNoDelay = true } }
                    HeldConnection(socket, holdNew.get()).also { connections += it }
                }
                val ids = MessageIdGenerator()
                val handshake = MtProtoTransport.connect("127.0.0.1", server.port, TransportOptions(), TcpConnection.factory(), random)
                val key = try {
                    AuthKeyExchange(handshake, listOf(server.publicKey), server.address.handshakeDcId, random, ids).run()
                } finally {
                    handshake.close()
                }
                // one thread for the session's coroutines, so the test orders what its readers hand on
                val executor = Executors.newSingleThreadExecutor()
                val session = MtProtoSession(
                    key.authKey, key.serverSalt, ids, random,
                    { MtProtoTransport.connect("127.0.0.1", server.port, TransportOptions(obfuscated = false), factory, random) },
                    config, ProtocolLogger { log += it }, clock, dispatcher = executor.asCoroutineDispatcher(),
                ).also { it.start() }
                try {
                    assertEquals(server.dcId, session.invoke(GetNearestDc).thisDc)
                    delay(200)
                    val first = connections.single()
                    // the first connection's downlink stalls: the server gets the call and answers it, the answer waits
                    first.hold()
                    holdNew.set(true)
                    val call = async { session.invoke(GetNearestDc) }
                    withTimeout(5_000) { while ((server.executions[GetNearestDc.CONSTRUCTOR_ID] ?: 0) < 2) delay(20) }
                    withTimeout(5_000) { while (first.buffered() == 0) delay(20) }
                    delay(300)
                    // no pong: a second connection is dialed beside, its pong waits too
                    clock.advance(config.answerTimeoutMillis)
                    withTimeout(5_000) { while (connections.size < 2) delay(20) }
                    val second = connections[1]
                    withTimeout(5_000) { while (second.buffered() == 0) delay(20) }
                    delay(300)
                    // both downlinks go on while the session's thread is busy: the second connection's pong is handled first,
                    // which closes the first (a main session's calls go over one connection) before its answer is taken
                    val busy = CountDownLatch(1)
                    executor.execute { busy.await() }
                    second.release()
                    first.release()
                    busy.countDown()
                    assertEquals(server.dcId, withTimeout(5_000) { call.await() }.thisDc)
                    delay(300)
                    val lines = log.toList()
                    assertTrue(lines.any { "connection 2 answered: connection 1 closes" in it }, lines.toString())
                    assertTrue(lines.none { "unknown request" in it }, lines.toString())
                    // the server ran the call once; the copy on the second connection got the answer it keeps for the msg_id
                    assertEquals(2, server.executions[GetNearestDc.CONSTRUCTOR_ID])
                } finally {
                    session.close()
                    executor.shutdown()
                }
            }
        }
    }

    /**
     * a tcp connection whose downlink can be held: what arrives meanwhile waits in memory, and once released a read of
     * what is there returns without suspending, so the session's reader hands on everything that came in one go
     */
    private class HeldConnection(private val socket: Socket, held: Boolean) : Connection {
        private val lock = Any()
        private val buffer = ByteArrayOutputStream()
        private var position = 0
        private val arrived = Channel<Unit>(Channel.CONFLATED)
        @Volatile private var ended = false
        @Volatile private var released = CompletableDeferred<Unit>().also { if (!held) it.complete(Unit) }

        init {
            Thread {
                val chunk = ByteArray(8192)
                try {
                    val input = socket.getInputStream()
                    while (true) {
                        val n = input.read(chunk)
                        if (n < 0) break
                        synchronized(lock) { buffer.write(chunk, 0, n) }
                        arrived.trySend(Unit)
                    }
                } catch (_: IOException) {
                }
                ended = true
                arrived.trySend(Unit)
            }.apply { isDaemon = true }.start()
        }

        fun buffered(): Int = synchronized(lock) { buffer.size() - position }

        fun hold() {
            released = CompletableDeferred()
        }

        fun release() {
            released.complete(Unit)
        }

        override suspend fun write(bytes: ByteArray) {
            withContext(Dispatchers.IO) {
                try {
                    socket.getOutputStream().apply {
                        write(bytes)
                        flush()
                    }
                } catch (e: IOException) {
                    throw TransportClosedException("write failed: ${e.message}")
                }
            }
        }

        override suspend fun readExactly(count: Int): ByteArray {
            while (true) {
                val gate = released
                if (!gate.isCompleted) gate.await()
                synchronized(lock) {
                    if (buffer.size() - position >= count) {
                        val bytes = buffer.toByteArray().copyOfRange(position, position + count)
                        position += count
                        return bytes
                    }
                }
                if (ended) throw TransportClosedException("closed")
                arrived.receive()
            }
        }

        override fun close() {
            ended = true
            socket.close()
            arrived.trySend(Unit)
        }
    }
}
