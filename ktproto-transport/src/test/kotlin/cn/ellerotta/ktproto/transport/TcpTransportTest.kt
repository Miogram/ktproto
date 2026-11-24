package cn.ellerotta.ktproto.transport

import cn.ellerotta.ktproto.crypto.SecureRandomSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** exchanges frames over a real loopback TCP socket for every protocol, plain and obfuscated */
class TcpTransportTest {
    private val random = SecureRandomSource()

    @Test
    fun aReadFromASilentPeerEndsWithItsCaller() = runBlocking {
        tarpit { port ->
            val client = TcpConnection.factory().connect("127.0.0.1", port)
            val started = System.nanoTime()
            assertFailsWith<TimeoutCancellationException> { withTimeout(300) { client.readExactly(4) } }
            val millis = (System.nanoTime() - started) / 1_000_000
            // the read blocked until the peer closed (10 s), the timeout could not fire
            assertTrue(millis < 3_000, "$millis ms")
            // the cancelled read closed the socket: nothing half read stays usable
            assertFailsWith<TransportClosedException> { client.readExactly(4) }
        }
    }

    @Test
    fun aWriteToAPeerThatStopsReadingEndsAfterTheStall() = runBlocking {
        tarpit { port ->
            val client = TcpConnection.factory(writeStallMillis = 500).connect("127.0.0.1", port)
            val chunk = ByteArray(1024 * 1024)
            val started = System.nanoTime()
            val error = assertFailsWith<TransportClosedException> { repeat(512) { client.write(chunk) } }
            val millis = (System.nanoTime() - started) / 1_000_000
            assertTrue("stalled" in error.message.orEmpty(), error.message)
            assertTrue(millis < 8_000, "$millis ms")
        }
    }

    @Test
    fun aWriteToAPeerThatStopsReadingEndsWithItsCaller() = runBlocking {
        tarpit { port ->
            val client = TcpConnection.factory().connect("127.0.0.1", port)
            val chunk = ByteArray(1024 * 1024)
            val started = System.nanoTime()
            assertFailsWith<TimeoutCancellationException> { withTimeout(1_000) { repeat(512) { client.write(chunk) } } }
            val millis = (System.nanoTime() - started) / 1_000_000
            assertTrue(millis < 4_000, "$millis ms")
        }
    }

    @Test
    fun loopbackExchange() = runBlocking {
        withTimeout(30_000) {
            ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { listener ->
                for (protocol in TransportProtocol.entries) for (obfuscated in listOf(false, true)) {
                    val serverSide = async(Dispatchers.IO) {
                        val socket = listener.accept()
                        val transport = MtProtoTransport.accept(TcpConnection.wrap(socket), random)
                        assertEquals(protocol, transport.protocol)
                        val packet = transport.receive()
                        assertIs<TransportPacket.Payload>(packet)
                        transport.send(packet.bytes.copyOfRange(0, 64).reversedArray())
                        transport
                    }
                    val client = MtProtoTransport.connect(
                        host = "127.0.0.1",
                        port = listener.localPort,
                        options = TransportOptions(protocol, obfuscated),
                        factory = TcpConnection.factory(),
                        random = random,
                    )
                    val payload = Random(protocol.ordinal).nextBytes(64)
                    client.send(payload)
                    val reply = client.receive()
                    assertIs<TransportPacket.Payload>(reply)
                    assertContentEquals(payload.reversedArray(), reply.bytes.copyOfRange(0, 64), "$protocol $obfuscated")
                    client.close()
                    serverSide.await().close()
                }
            }
        }
    }

    @Test
    fun connectFailureIsReported() = runBlocking {
        val port = ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { it.localPort }
        assertFailsWith<TransportClosedException> {
            withContext(Dispatchers.IO) { TcpConnection.factory(2000).connect("127.0.0.1", port) }
        }
        Unit
    }

    @Test
    fun peerCloseIsReported() = runBlocking {
        ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { listener ->
            val accepted = async(Dispatchers.IO) { listener.accept() }
            val client = TcpConnection.factory().connect("127.0.0.1", listener.localPort)
            accepted.await().close()
            assertFailsWith<TransportClosedException> { client.readExactly(4) }
            client.close()
        }
    }

    @Test
    fun theDefaultTransportShowsNoProtocolTagOnTheWire() = runBlocking {
        val written = mutableListOf<ByteArray>()
        val wire = ConnectionFactory { _, _ ->
            object : Connection {
                override suspend fun write(bytes: ByteArray) {
                    written += bytes.copyOf()
                }

                override suspend fun readExactly(count: Int): ByteArray = throw TransportClosedException("nothing to read")

                override fun close() = Unit
            }
        }
        val transport = MtProtoTransport.connect("149.154.167.51", 443, TransportOptions(), wire, random)
        transport.send(ByteArray(40))
        val first = written.first()
        // telegram's apps open every connection with the 64 random bytes of transport obfuscation; a plain transport starts
        // with its tag (`0xeeeeeeee`) and the length and auth key id of each message in the clear, a signature for any dpi
        // (https://core.telegram.org/mtproto/mtproto-transports#transport-obfuscation)
        assertEquals(64, first.size, "the first bytes on the wire: ${first.joinToString("") { "%02x".format(it) }}")
        val stream = written.fold(ByteArray(0)) { a, b -> a + b }
        assertTrue(stream.copyOfRange(0, 4).any { it != 0xee.toByte() })
        assertTrue(stream.copyOfRange(64, stream.size).toList().windowed(4).none { window -> window.all { it == 0.toByte() } }, "plain zero runs of the message follow the header")
    }
}

/** how long a [tarpit] holds a connection before it closes it, which also ends a read that ignores its caller */
private const val TARPIT_MILLIS = 10_000L

/** a peer on loopback that accepts one connection and then neither sends nor reads; [body] gets its port (unit: tests must return void) */
internal suspend fun tarpit(body: suspend CoroutineScope.(port: Int) -> Unit): Unit = coroutineScope {
    ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { listener ->
        val peer = launch(Dispatchers.IO) {
            // closing the listener ends an accept nobody connected to
            runCatching { listener.accept() }.getOrNull()?.use { delay(TARPIT_MILLIS) }
        }
        try {
            body(listener.localPort)
        } finally {
            peer.cancel()
        }
    }
}
