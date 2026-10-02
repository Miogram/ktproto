package cn.ellerotta.ktproto.transport

import cn.ellerotta.ktproto.crypto.SecureRandomSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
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

/** Exchanges frames over a real loopback TCP socket for every protocol, plain and obfuscated. */
class TcpTransportTest {
    private val random = SecureRandomSource()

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
}
