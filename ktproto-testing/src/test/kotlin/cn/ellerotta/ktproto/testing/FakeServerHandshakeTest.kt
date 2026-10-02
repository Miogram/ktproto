package cn.ellerotta.ktproto.testing

import cn.ellerotta.ktproto.crypto.SecureRandomSource
import cn.ellerotta.ktproto.session.AuthKeyExchange
import cn.ellerotta.ktproto.session.MessageIdGenerator
import cn.ellerotta.ktproto.session.TransportErrorException
import cn.ellerotta.ktproto.transport.MtProtoTransport
import cn.ellerotta.ktproto.transport.TcpConnection
import cn.ellerotta.ktproto.transport.TransportOptions
import cn.ellerotta.ktproto.transport.TransportProtocol
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The client handshake against the in-process server over real TCP. */
class FakeServerHandshakeTest {
    private val random = SecureRandomSource()

    private suspend fun exchange(server: FakeTelegramServer, options: TransportOptions, dcId: Int = server.address.handshakeDcId) =
        withTimeout(60_000) {
            val transport = MtProtoTransport.connect("127.0.0.1", server.port, options, TcpConnection.factory(), random)
            try {
                AuthKeyExchange(transport, listOf(server.publicKey), dcId, random, MessageIdGenerator()).run()
            } finally {
                transport.close()
            }
        }

    @Test
    fun handshakeOverEveryTransport() = runBlocking {
        FakeTelegramServer().use { server ->
            for (protocol in TransportProtocol.entries) for (obfuscated in listOf(false, true)) {
                val result = exchange(server, TransportOptions(protocol, obfuscated))
                val serverKey = server.authKeys.getValue(result.authKey.id)
                assertContentEquals(serverKey.toByteArray(), result.authKey.toByteArray(), "$protocol $obfuscated")
            }
            assertEquals(6, server.authKeys.size)
        }
    }

    @Test
    fun retryIsHandled() = runBlocking {
        FakeTelegramServer().use { server ->
            server.retryDhOnce = true
            val result = exchange(server, TransportOptions())
            assertTrue(server.events.contains("dh_gen_retry"))
            assertTrue(server.authKeys.containsKey(result.authKey.id))
        }
    }

    @Test
    fun wrongDcIdGivesTransportError444() = runBlocking {
        FakeTelegramServer(dcId = 2, test = true).use { server ->
            val error = assertFailsWith<TransportErrorException> { exchange(server, TransportOptions(), dcId = 2) }
            assertEquals(444, error.code)
        }
    }
}
