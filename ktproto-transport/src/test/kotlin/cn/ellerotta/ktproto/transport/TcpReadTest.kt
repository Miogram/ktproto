package cn.ellerotta.ktproto.transport

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** reads of a frame's header and body over [TcpConnection]: cancelled, cut by the peer, timed out, in order */
class TcpReadTest {
    @Test
    fun aReadCancelledMidHeaderClosesTheConnection() = runBlocking {
        peer(byteArrayOf(1, 2), close = false) { client ->
            assertFailsWith<TimeoutCancellationException> { withTimeout(300) { client.readExactly(4) } }
            assertFailsWith<TransportClosedException> { client.readExactly(1) }
        }
    }

    @Test
    fun aReadCancelledMidBodyEndsWithTheTimeoutAndClosesTheConnection() = runBlocking {
        peer(frame(100).copyOf(14), close = false) { client ->
            assertEquals(100, readIntLe(client.readExactly(4)))
            val started = System.nanoTime()
            assertFailsWith<TimeoutCancellationException> { withTimeout(300) { client.readExactly(100) } }
            assertTrue((System.nanoTime() - started) / 1_000_000 < 3_000, "the read ended with its caller")
            assertFailsWith<TransportClosedException> { client.readExactly(1) }
        }
    }

    @Test
    fun aPeerClosingMidHeaderIsReported() = runBlocking {
        peer(byteArrayOf(1, 2), close = true) { client ->
            val error = assertFailsWith<TransportClosedException> { client.readExactly(4) }
            assertEquals("connection closed by peer", error.message)
            assertIs<EOFException>(error.cause)
        }
    }

    @Test
    fun aPeerClosingMidBodyIsReported() = runBlocking {
        peer(frame(100).copyOf(14), close = true) { client ->
            assertEquals(100, readIntLe(client.readExactly(4)))
            val error = assertFailsWith<TransportClosedException> { client.readExactly(100) }
            assertEquals("connection closed by peer", error.message)
            assertIs<EOFException>(error.cause)
        }
    }

    @Test
    fun aReadBlockedOnASilentPeerEndsWhenTheConnectionCloses() = runBlocking {
        peer(ByteArray(0), close = false) { client ->
            val reading = async { runCatching { client.readExactly(4) } }
            delay(200)
            client.close()
            val error = withTimeout(3_000) { reading.await() }.exceptionOrNull()
            assertIs<TransportClosedException>(error)
        }
    }

    @Test
    fun framesSentTogetherArriveWholeAndInOrder() = runBlocking {
        val random = Random(7)
        val frames = List(2_000) { frame(random.nextInt(1, 600), random) }
        val stream = ByteArrayOutputStream().apply { frames.forEach { write(it) } }.toByteArray()
        peer(stream, close = true) { client ->
            for (expected in frames) {
                val length = readIntLe(client.readExactly(4))
                assertContentEquals(expected.copyOfRange(4, expected.size), client.readExactly(length))
            }
            assertEquals(stream.size.toLong(), client.bytesRead)
            assertFailsWith<TransportClosedException> { client.readExactly(1) }
        }
    }

    @Test
    fun aReadOfBytesAlreadyHereStaysOnTheCallersThread() = runBlocking {
        val socket = RecordingSocket(ByteArray(8) { it.toByte() }, ready = true)
        val client = TcpConnection.wrap(socket)
        assertContentEquals(byteArrayOf(0, 1, 2, 3), client.readExactly(4))
        assertContentEquals(byteArrayOf(4, 5, 6, 7), client.readExactly(4))
        assertEquals(setOf(Thread.currentThread()), socket.readers.toSet())
    }

    @Test
    fun aReadThatMayBlockLeavesTheCallersThread() = runBlocking {
        val socket = RecordingSocket(ByteArray(8) { it.toByte() }, ready = false)
        val client = TcpConnection.wrap(socket)
        assertContentEquals(byteArrayOf(0, 1, 2, 3), client.readExactly(4))
        assertTrue(Thread.currentThread() !in socket.readers, "${socket.readers}")
    }

    @Test
    fun aCancelledCallerReadingBytesAlreadyHereGetsItsCancellationAndTheConnectionCloses() = runBlocking {
        val socket = RecordingSocket(ByteArray(8), ready = true)
        val client = TcpConnection.wrap(socket)
        assertFailsWith<CancellationException> {
            coroutineScope {
                cancel()
                client.readExactly(4)
            }
        }
        assertTrue(socket.isClosed)
    }

    /** a length-prefixed frame (intermediate transport) of [length] random bytes */
    private fun frame(length: Int, random: Random = Random(length)): ByteArray =
        byteArrayOf(length.toByte(), (length shr 8).toByte(), (length shr 16).toByte(), (length shr 24).toByte()) + random.nextBytes(length)

    private fun readIntLe(b: ByteArray): Int =
        (b[0].toInt() and 0xFF) or ((b[1].toInt() and 0xFF) shl 8) or ((b[2].toInt() and 0xFF) shl 16) or ((b[3].toInt() and 0xFF) shl 24)

    /** a loopback peer that sends [bytes], then closes or holds the connection; [body] gets the client end */
    private suspend fun peer(bytes: ByteArray, close: Boolean, body: suspend CoroutineScope.(Connection) -> Unit): Unit = coroutineScope {
        ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { listener ->
            val server = launch(Dispatchers.IO) {
                listener.accept().use { socket ->
                    socket.getOutputStream().apply { write(bytes); flush() }
                    if (!close) delay(10_000)
                }
            }
            val client = TcpConnection.factory().connect("127.0.0.1", listener.localPort)
            try {
                withTimeout(10_000) { body(client) }
            } finally {
                client.close()
                server.cancel()
            }
        }
    }

    /** a socket over [data] that records the threads reading it; [ready]: its bytes count as arrived (`available`) */
    private class RecordingSocket(private val data: ByteArray, private val ready: Boolean) : Socket() {
        val readers: MutableSet<Thread> = ConcurrentHashMap.newKeySet()
        private var position = 0

        private val stream = object : InputStream() {
            override fun read(): Int = if (position < data.size) data[position++].toInt() and 0xFF else -1

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                readers += Thread.currentThread()
                if (position == data.size) return -1
                val n = minOf(len, data.size - position)
                data.copyInto(b, off, position, position + n)
                position += n
                return n
            }

            override fun available(): Int = if (ready) data.size - position else 0
        }

        override fun getInputStream(): InputStream = stream

        override fun getOutputStream(): OutputStream = OutputStream.nullOutputStream()
    }
}
