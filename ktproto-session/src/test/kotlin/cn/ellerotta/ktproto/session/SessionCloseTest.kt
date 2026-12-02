package cn.ellerotta.ktproto.session

import cn.ellerotta.ktproto.api.functions.help.GetNearestDc
import cn.ellerotta.ktproto.crypto.AuthKey
import cn.ellerotta.ktproto.crypto.SecureRandomSource
import cn.ellerotta.ktproto.testing.FakeTelegramServer
import cn.ellerotta.ktproto.transport.Connection
import cn.ellerotta.ktproto.transport.MtProtoTransport
import cn.ellerotta.ktproto.transport.TcpConnection
import cn.ellerotta.ktproto.transport.TransportClosedException
import cn.ellerotta.ktproto.transport.TransportCodec
import cn.ellerotta.ktproto.transport.TransportOptions
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** closing a session while its connection loop is busy: nothing escapes its scope, every connection is closed */
class SessionCloseTest {
    private val random = SecureRandomSource()

    /** reads block like those of a socket: cancellation does not end them, closing does */
    private class BlockingConnection : Connection {
        val written = CompletableDeferred<Unit>()
        val closed = CompletableDeferred<Unit>()
        val readFailed = CompletableDeferred<Unit>()

        override suspend fun write(bytes: ByteArray) {
            if (closed.isCompleted) throw TransportClosedException("closed")
            written.complete(Unit)
        }

        override suspend fun readExactly(count: Int): ByteArray {
            withContext(NonCancellable) { closed.await() }
            readFailed.complete(Unit)
            throw TransportClosedException("closed")
        }

        override fun close() {
            closed.complete(Unit)
        }
    }

    /**
     * reads spin until the connection is closed and fail [failAfterNanos] later, so the connection
     * loop reports the failure at a chosen point of the shutdown that closed it
     */
    private class SpinningConnection(private val failAfterNanos: Long) : Connection {
        @Volatile
        private var closedAt: Long? = null

        val failed = CompletableDeferred<Unit>()

        override suspend fun write(bytes: ByteArray) = Unit

        override suspend fun readExactly(count: Int): ByteArray {
            var at = closedAt
            while (at == null) {
                Thread.onSpinWait()
                at = closedAt
            }
            while (System.nanoTime() - at < failAfterNanos) Thread.onSpinWait()
            failed.complete(Unit)
            throw TransportClosedException("closed")
        }

        override fun close() {
            if (closedAt == null) closedAt = System.nanoTime()
        }
    }

    private fun open(connect: suspend () -> MtProtoTransport, temporaryKeys: TemporaryKeys? = null): MtProtoSession =
        MtProtoSession(
            AuthKey(random.bytes(256)), 0L, MessageIdGenerator(), random, connect,
            SessionConfig(fetchFutureSalts = false), temporaryKeys = temporaryKeys,
        ).also { it.start() }

    /** runs [block] and fails if an exception reached the default uncaught exception handler meanwhile */
    private fun test(block: suspend CoroutineScope.() -> Unit) {
        val escaped = CopyOnWriteArrayList<Throwable>()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> escaped += e }
        try {
            runBlocking { withTimeout(60_000) { block() } }
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(previous)
        }
        if (escaped.isNotEmpty()) throw AssertionError("${escaped.size} exceptions escaped the session: ${escaped.distinctBy { it.toString() }}", escaped.first())
    }

    @Test
    fun closeWhileTheLoopReportsItsDroppedConnectionLetsNothingEscape() = test {
        // the loop reports the connection the shutdown closed from 0 to 4 us later: before the event
        // channel closes, between that and the cancellation of the scope, or after both
        for (step in 0 until 600) {
            val connection = SpinningConnection(failAfterNanos = step % 100 * 40L)
            val session = open({ MtProtoTransport.wrap(connection, TransportCodec.Intermediate()) })
            withTimeout(5_000) { session.state.first { it == SessionState.Connected } }
            session.close()
            withTimeout(5_000) { connection.failed.await() }
        }
        // the last report comes right after the read failed
        delay(100)
    }

    @Test
    fun aConnectionWhoseReaderHadNotStartedWhenTheSessionClosedIsStillReadToItsEnd() = test {
        // the loop reads each connection in a coroutine of its own (journal 0224); a session closed before that coroutine
        // ran cancelled it unstarted, so the connection's end was never read nor reported. on a loaded build pc that was
        // most iterations of closeWhileTheLoopReportsItsDroppedConnectionLetsNothingEscape (journal 0231). one thread runs
        // the session here, held while the loop starts the reader, so the close is taken before the reader can run
        val executor = Executors.newSingleThreadExecutor()
        val held = java.util.concurrent.CountDownLatch(1)
        val dialed = CompletableDeferred<Unit>()
        val connection = BlockingConnection()
        try {
            val session = MtProtoSession(
                AuthKey(random.bytes(256)), 0L, MessageIdGenerator(), random,
                {
                    // signalled from the held task, so the loop's own continuation after the connect is queued ahead of the close
                    executor.execute {
                        dialed.complete(Unit)
                        held.await()
                    }
                    MtProtoTransport.wrap(connection, TransportCodec.Intermediate())
                },
                SessionConfig(fetchFutureSalts = false), dispatcher = executor.asCoroutineDispatcher(),
            ).also { it.start() }
            withTimeout(5_000) { dialed.await() }
            session.close()
            held.countDown()
            assertNotNull(withTimeoutOrNull(5_000) { connection.readFailed.await() }, "the connection's reader never ran")
            assertTrue(connection.closed.isCompleted)
        } finally {
            held.countDown()
            executor.shutdown()
        }
    }

    @Test
    fun aConnectionOpenedAfterCloseIsClosed() = test {
        val connection = BlockingConnection()
        val connecting = CompletableDeferred<Unit>()
        val connected = CompletableDeferred<Unit>()
        val session = open({
            connecting.complete(Unit)
            // like a socket connect, closing the session does not end it
            withContext(NonCancellable) { connected.await() }
            MtProtoTransport.wrap(connection, TransportCodec.Intermediate())
        })
        connecting.await()
        val call = async(start = CoroutineStart.UNDISPATCHED) { runCatching { session.invoke(GetNearestDc) } }
        session.close()
        withTimeout(5_000) { session.state.first { it == SessionState.Closed } }
        connected.complete(Unit)
        assertNotNull(withTimeoutOrNull(5_000) { connection.closed.await() }, "the connection opened after close stays open")
        assertTrue(call.await().exceptionOrNull() is SessionClosedException)
        assertEquals(SessionState.Closed, session.state.value)
    }

    @Test
    fun closeDuringATemporaryKeyExchangeClosesItsConnection() = test {
        val connection = BlockingConnection()
        val keys = TemporaryKeys(emptyList(), handshakeDcId = { 2 }, bind = { _, _, _, _ -> error("the exchange does not finish") })
        val session = open({ MtProtoTransport.wrap(connection, TransportCodec.Intermediate()) }, keys)
        // req_pq_multi went out, the exchange waits for the answer
        connection.written.await()
        val call = async(start = CoroutineStart.UNDISPATCHED) { runCatching { session.invoke(GetNearestDc) } }
        session.close()
        assertNotNull(withTimeoutOrNull(5_000) { connection.closed.await() }, "the connection of the key exchange stays open")
        assertTrue(call.await().exceptionOrNull() is SessionClosedException)
        connection.readFailed.await()
        // the loop gives up the failed exchange; the session stays closed
        delay(200)
        assertEquals(SessionState.Closed, session.state.value)
    }

    @Test
    fun aConnectionThatOpensAsTheSessionClosesIsClosed() = test {
        // the session's coroutines on one thread: the shutdown runs after the connect returned and before the loop goes on
        val thread = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        try {
            FakeTelegramServer().use { server ->
                lateinit var session: MtProtoSession
                val connect = suspend {
                    MtProtoTransport.connect("127.0.0.1", server.port, TransportOptions(), TcpConnection.factory(), random)
                        .also { session.close() }
                }
                session = MtProtoSession(
                    AuthKey(random.bytes(256)), 0L, MessageIdGenerator(), random, connect,
                    SessionConfig(fetchFutureSalts = false), dispatcher = thread,
                )
                val call = async(start = CoroutineStart.UNDISPATCHED) { runCatching { session.invoke(GetNearestDc) } }
                session.start()
                withTimeout(5_000) { session.state.first { it == SessionState.Closed } }
                val ended = withTimeoutOrNull(5_000) {
                    while (server.connectionsAccepted() == 0 || server.openConnections() > 0) delay(10)
                }
                assertNotNull(ended, "the connection that opened as the session closed stays open (${server.openConnections()} open)")
                assertTrue(call.await().exceptionOrNull() is SessionClosedException)
                assertEquals(1, server.connectionsAccepted())
            }
        } finally {
            thread.close()
        }
    }
}
