package cn.ellerotta.ktproto.integration

import cn.ellerotta.ktproto.crypto.SecureRandomSource
import cn.ellerotta.ktproto.mtproto.functions.GetFutureSalts
import cn.ellerotta.ktproto.mtproto.functions.Ping
import cn.ellerotta.ktproto.session.AuthKeyExchange
import cn.ellerotta.ktproto.session.DcAddress
import cn.ellerotta.ktproto.session.MessageIdGenerator
import cn.ellerotta.ktproto.session.MtProtoSession
import cn.ellerotta.ktproto.session.SessionConfig
import cn.ellerotta.ktproto.session.TelegramServers
import cn.ellerotta.ktproto.transport.MtProtoTransport
import cn.ellerotta.ktproto.transport.TcpConnection
import cn.ellerotta.ktproto.transport.TransportOptions
import cn.ellerotta.ktproto.transport.TransportProtocol
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** auth key exchange and mtproto rpcs against the telegram test servers, no api id needed */
class AuthKeyExchangeIT {
    private val random = SecureRandomSource()

    private suspend fun exchange(dc: DcAddress, options: TransportOptions) = withTimeout(60_000) {
        val transport = MtProtoTransport.connect(dc.host, dc.port, options, TcpConnection.factory(), random)
        try {
            AuthKeyExchange(transport, TelegramServers.testKeys(), dc.handshakeDcId, random, MessageIdGenerator(), listener = { println("  dc${dc.id}: $it") }).run()
        } finally {
            transport.close()
        }
    }

    @Test
    fun keyExchangeOnEveryTestDc() = runBlocking {
        for (dc in TelegramServers.testDcs()) {
            val result = exchange(dc, TransportOptions(TransportProtocol.Intermediate))
            assertEquals(256, result.authKey.toByteArray().size)
            println("dc${dc.id}: auth_key_id ${result.authKey.id.toULong().toString(16)}, time offset ${result.timeOffsetMillis} ms")
        }
    }

    @Test
    fun keyExchangeOverEveryTransport() = runBlocking {
        val dc = TelegramServers.testDcs().first { it.id == 2 }
        for (protocol in TransportProtocol.entries) for (obfuscated in listOf(false, true)) {
            exchange(dc, TransportOptions(protocol, obfuscated))
            println("dc2 over $protocol obfuscated=$obfuscated: ok")
        }
    }

    @Test
    fun encryptedSessionRpcs() = runBlocking {
        val dc = TelegramServers.testDcs().first { it.id == 2 }
        val ids = MessageIdGenerator()
        val key = withTimeout(60_000) {
            val transport = MtProtoTransport.connect(dc.host, dc.port, TransportOptions(), TcpConnection.factory(), random)
            try {
                AuthKeyExchange(transport, TelegramServers.testKeys(), dc.handshakeDcId, random, ids).run()
            } finally {
                transport.close()
            }
        }
        val session = MtProtoSession(
            key.authKey, key.serverSalt, ids, random,
            connect = { MtProtoTransport.connect(dc.host, dc.port, TransportOptions(), TcpConnection.factory(), random) },
            config = SessionConfig(fetchFutureSalts = false),
            logger = printLogger,
        )
        session.start()
        withTimeout(60_000) {
            val pong = session.invoke(Ping(pingId = 123456789L))
            assertEquals(123456789L, pong.pingId)
            val salts = session.invoke(GetFutureSalts(num = 4))
            assertTrue(salts.salts.isNotEmpty())
            println("future salts: ${salts.salts.size}, server time ${salts.now}")
        }
        session.close()
    }
}
