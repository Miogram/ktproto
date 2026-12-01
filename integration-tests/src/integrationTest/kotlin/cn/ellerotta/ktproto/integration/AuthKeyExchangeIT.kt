package cn.ellerotta.ktproto.integration

import cn.ellerotta.ktproto.api.functions.auth.BindTempAuthKey
import cn.ellerotta.ktproto.api.functions.users.GetUsers
import cn.ellerotta.ktproto.api.types.InputUserSelf
import cn.ellerotta.ktproto.crypto.AuthKey
import cn.ellerotta.ktproto.crypto.SecureRandomSource
import cn.ellerotta.ktproto.mtproto.functions.GetFutureSalts
import cn.ellerotta.ktproto.mtproto.functions.Ping
import cn.ellerotta.ktproto.session.AuthKeyExchange
import cn.ellerotta.ktproto.session.AuthKeyUnknownException
import cn.ellerotta.ktproto.session.Clock
import cn.ellerotta.ktproto.session.DcAddress
import cn.ellerotta.ktproto.session.MessageIdGenerator
import cn.ellerotta.ktproto.session.MtProtoSession
import cn.ellerotta.ktproto.session.ProtocolLogger
import cn.ellerotta.ktproto.session.RpcException
import cn.ellerotta.ktproto.session.SessionConfig
import cn.ellerotta.ktproto.session.SessionState
import cn.ellerotta.ktproto.session.TelegramServers
import cn.ellerotta.ktproto.session.TemporaryKeys
import cn.ellerotta.ktproto.transport.MtProtoTransport
import cn.ellerotta.ktproto.transport.TcpConnection
import cn.ellerotta.ktproto.transport.TransportOptions
import cn.ellerotta.ktproto.transport.TransportProtocol
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** auth key exchange and mtproto rpcs against the telegram test servers, no api id needed */
class AuthKeyExchangeIT {
    private val random = SecureRandomSource()

    /** a session clock that stands still until the test moves it; the session's wait wakes once it passes the deadline */
    private class JumpingClock : Clock {
        private val now = MutableStateFlow(System.currentTimeMillis())

        override fun nowMillis(): Long = now.value

        fun advance(millis: Long) = now.update { it + millis }

        override suspend fun delayUntil(millis: Long) {
            now.first { it >= millis }
        }
    }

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

    @Test
    fun theServerQuickAcksOverEveryTransport() = runBlocking {
        // the session asks for a quick ack on every payload with a content message (journal 0224); a server that framed the
        // token otherwise than the codec reads it would end the connection
        val dc = TelegramServers.testDcs().first { it.id == 2 }
        for (protocol in TransportProtocol.entries) for (obfuscated in listOf(false, true)) {
            val options = TransportOptions(protocol, obfuscated)
            val ids = MessageIdGenerator()
            val key = withTimeout(60_000) {
                val transport = MtProtoTransport.connect(dc.host, dc.port, options, TcpConnection.factory(), random)
                try {
                    AuthKeyExchange(transport, TelegramServers.testKeys(), dc.handshakeDcId, random, ids).run()
                } finally {
                    transport.close()
                }
            }
            val log = CopyOnWriteArrayList<String>()
            val session = MtProtoSession(
                key.authKey, key.serverSalt, ids, random,
                connect = { MtProtoTransport.connect(dc.host, dc.port, options, TcpConnection.factory(), random) },
                config = SessionConfig(fetchFutureSalts = false),
                logger = ProtocolLogger { log += it },
            )
            session.start()
            withTimeout(60_000) {
                repeat(3) { assertEquals(it.toLong(), session.invoke(Ping(pingId = it.toLong())).pingId) }
                while (log.none { it.startsWith("<- quick ack") }) delay(50)
            }
            println("$protocol obfuscated=$obfuscated: ${log.filter { it.startsWith("<- quick ack") || it.startsWith("connected") }}")
            assertEquals(1, log.count { it.startsWith("connected (session") }, log.toString())
            assertTrue(session.deliveredBytes > 0)
            session.close()
        }
    }

    private fun pfsSession(
        dc: DcAddress,
        permanent: AuthKey,
        ids: MessageIdGenerator,
        log: MutableList<String>,
        nonceDelta: Long = 0L,
        clock: Clock = Clock.System,
        config: SessionConfig = SessionConfig(fetchFutureSalts = false),
    ) = MtProtoSession(
        permanent, 0L, ids, random,
        connect = { MtProtoTransport.connect(dc.host, dc.port, TransportOptions(), TcpConnection.factory(), random) },
        config = config,
        logger = ProtocolLogger { line -> log += line; printLogger.log(line) },
        clock = clock,
        temporaryKeys = TemporaryKeys(
            TelegramServers.testKeys(),
            handshakeDcId = { dc.handshakeDcId },
            bind = { permAuthKeyId, nonce, expiresAt, encryptedMessage -> BindTempAuthKey(permAuthKeyId, nonce + nonceDelta, expiresAt, encryptedMessage) },
        ),
    ).also { it.start() }

    private suspend fun permanentKey(dc: DcAddress, ids: MessageIdGenerator): AuthKey = withTimeout(60_000) {
        val transport = MtProtoTransport.connect(dc.host, dc.port, TransportOptions(), TcpConnection.factory(), random)
        try {
            AuthKeyExchange(transport, TelegramServers.testKeys(), dc.handshakeDcId, random, ids).run().authKey
        } finally {
            transport.close()
        }
    }

    @Test
    fun temporaryKeyIsBound() = runBlocking {
        val dc = TelegramServers.testDcs().first { it.id == 2 }
        val ids = MessageIdGenerator()
        val permanent = permanentKey(dc, ids)
        val log = CopyOnWriteArrayList<String>()
        val session = pfsSession(dc, permanent, ids, log)
        withTimeout(60_000) {
            // an unbound temporary key would get AUTH_KEY_PERM_EMPTY; bound, the call reaches the (not logged in) account
            val error = assertFailsWith<RpcException> { session.invoke(GetUsers(listOf(InputUserSelf))) }
            println("users.getUsers on the bound temporary key: ${error.code} ${error.errorMessage}")
            assertNotEquals("AUTH_KEY_PERM_EMPTY", error.errorMessage)
        }
        assertTrue(log.any { it.startsWith("temporary key ") && it.endsWith(" bound") })
        session.close()
    }

    @Test
    fun temporaryKeyIsRenewedAheadOnAnotherConnection() = runBlocking {
        val dc = TelegramServers.testDcs().first { it.id == 2 }
        val ids = MessageIdGenerator()
        val permanent = permanentKey(dc, ids)
        val log = CopyOnWriteArrayList<String>()
        // the session's clock jumps to half an hour before the end of the key; msg_ids keep the real time
        val clock = JumpingClock()
        val config = SessionConfig(fetchFutureSalts = false, pingIntervalMillis = 7 * 86_400_000L)
        val session = pfsSession(dc, permanent, ids, log, clock = clock, config = config)
        val self = GetUsers(listOf(InputUserSelf))
        val states = CopyOnWriteArrayList<SessionState>()
        withTimeout(90_000) {
            assertNotEquals("AUTH_KEY_PERM_EMPTY", assertFailsWith<RpcException> { session.invoke(self) }.errorMessage)
            val watcher = launch(start = CoroutineStart.UNDISPATCHED) { session.state.collect { states += it } }
            clock.advance((23 * 3600 + 30 * 60) * 1000L)
            while (log.count { it.startsWith("temporary key ") && it.endsWith(" bound") } < 2) delay(100)
            // the new key is bound: the call reaches the account again
            val error = assertFailsWith<RpcException> { session.invoke(self) }
            println("users.getUsers on the renewed temporary key: ${error.code} ${error.errorMessage}")
            assertNotEquals("AUTH_KEY_PERM_EMPTY", error.errorMessage)
            watcher.cancel()
        }
        assertTrue(log.any { it.contains("making the next one on another connection") })
        assertTrue(states.all { it == SessionState.Connected }, "the session kept its connection: $states")
        session.close()
    }

    @Test
    fun wrongBindingIsRejected() = runBlocking {
        val dc = TelegramServers.testDcs().first { it.id == 2 }
        val ids = MessageIdGenerator()
        val permanent = permanentKey(dc, ids)
        val log = CopyOnWriteArrayList<String>()
        // the request carries another nonce than the encrypted binding message
        val session = pfsSession(dc, permanent, ids, log, nonceDelta = 1L)
        withTimeout(60_000) {
            assertFailsWith<AuthKeyUnknownException> { session.invoke(GetUsers(listOf(InputUserSelf))) }
        }
        assertTrue(log.any { it.contains("ENCRYPTED_MESSAGE_INVALID") })
    }
}
