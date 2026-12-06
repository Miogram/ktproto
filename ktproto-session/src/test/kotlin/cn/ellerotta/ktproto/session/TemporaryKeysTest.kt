package cn.ellerotta.ktproto.session

import cn.ellerotta.ktproto.api.LAYER
import cn.ellerotta.ktproto.api.functions.InitConnection
import cn.ellerotta.ktproto.api.functions.InvokeWithLayer
import cn.ellerotta.ktproto.api.functions.auth.BindTempAuthKey
import cn.ellerotta.ktproto.api.functions.users.GetUsers
import cn.ellerotta.ktproto.api.types.InputUserSelf
import cn.ellerotta.ktproto.api.types.User
import cn.ellerotta.ktproto.crypto.AuthKey
import cn.ellerotta.ktproto.crypto.SecureRandomSource
import cn.ellerotta.ktproto.testing.FakeAnswer
import cn.ellerotta.ktproto.testing.FakeTelegramServer
import cn.ellerotta.ktproto.tl.TlFunction
import cn.ellerotta.ktproto.tl.TlWriter
import cn.ellerotta.ktproto.transport.Connection
import cn.ellerotta.ktproto.transport.ConnectionFactory
import cn.ellerotta.ktproto.transport.MtProtoTransport
import cn.ellerotta.ktproto.transport.TcpConnection
import cn.ellerotta.ktproto.transport.TransportOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** perfect forward secrecy: temporary keys bound to the permanent key, against the fake server */
class TemporaryKeysTest {
    private val random = SecureRandomSource()

    private val init = object : ConnectionInit {
        override fun <R> wrap(function: TlFunction<R>): TlFunction<R> =
            InvokeWithLayer(LAYER, InitConnection(apiId = 7, deviceModel = "test", systemVersion = "test", appVersion = "1", systemLangCode = "en", langPack = "", langCode = "en", query = function))
    }

    private class Setup(val server: FakeTelegramServer, val permanent: AuthKey, val callers: MutableList<Long>)

    private suspend fun permanentKey(server: FakeTelegramServer): AuthKey {
        val transport = MtProtoTransport.connect("127.0.0.1", server.port, TransportOptions(), TcpConnection.factory(), random)
        try {
            return AuthKeyExchange(transport, listOf(server.publicKey), server.address.handshakeDcId, random, MessageIdGenerator()).run().authKey
        } finally {
            transport.close()
        }
    }

    private fun Setup.open(
        clock: Clock = Clock.System,
        createdAt: Long = 0L,
        log: MutableList<String>? = null,
        config: SessionConfig = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100),
        connect: suspend () -> MtProtoTransport = { MtProtoTransport.connect("127.0.0.1", server.port, TransportOptions(), TcpConnection.factory(), random) },
    ): MtProtoSession {
        val keys = TemporaryKeys(
            listOf(server.publicKey),
            handshakeDcId = { server.address.handshakeDcId },
            bind = { permAuthKeyId, nonce, expiresAt, encryptedMessage -> BindTempAuthKey(permAuthKeyId, nonce, expiresAt, encryptedMessage) },
            permanentKeyCreatedAtMillis = createdAt,
        )
        val logger = log?.let { list -> ProtocolLogger { list += it } }
        return MtProtoSession(
            permanent, 0L, MessageIdGenerator(), random, connect,
            config, logger, clock,
            temporaryKeys = keys, connectionInit = init,
        ).also { it.start() }
    }

    private fun test(block: suspend CoroutineScope.(Setup) -> Unit) = runBlocking {
        FakeTelegramServer().use { server ->
            val callers = CopyOnWriteArrayList<Long>()
            // users.getUsers answers with the key the server attributes the call to
            server.rpc.on(GetUsers.CONSTRUCTOR_ID) {
                callers += authKeyId
                val w = TlWriter()
                w.writeVector(listOf(User(id = authKeyId))) { it.serialize(this) }
                FakeAnswer.Raw(w.toByteArray())
            }
            withTimeout(60_000) { block(Setup(server, permanentKey(server), callers)) }
        }
    }

    private suspend fun MtProtoSession.self(): Long = (invoke(GetUsers(listOf(InputUserSelf))).single() as User).id

    private fun FakeTelegramServer.count(event: String) = events.count { it.startsWith(event) }

    @Test
    fun aKeyExchangeDuringAStallFinishesSoonAfterIt() = test { setup ->
        // connections opened during a stall never get an answer (the vpn lost them): each exchange step waited 15 s and the
        // waits after it grew to 17 s, the key came 40 s after the link was back in a tester's log. the steps wait as long as
        // the session's round trips allow (here at most 1.5 s) and the main session tries again after the fixed first step
        val stallEnds = System.currentTimeMillis() + 5_000
        val factory = ConnectionFactory { host, port ->
            val inner = TcpConnection.factory().connect(host, port)
            if (System.currentTimeMillis() >= stallEnds) inner else DeafConnection(inner)
        }
        val connect = suspend { MtProtoTransport.connect("127.0.0.1", setup.server.port, TransportOptions(), factory, random) }
        val config = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100, answerTimeoutMillis = 1_000, maxAnswerTimeoutMillis = 2_000)
        val log = java.util.Collections.synchronizedList(mutableListOf<String>())
        val session = setup.open(config = config, log = log, connect = connect)
        assertEquals(setup.permanent.id, session.self())
        val late = System.currentTimeMillis() - stallEnds
        assertTrue(late < 3_500, "the key came $late ms after the stall: ${log.filter { "temporary key" in it || "next connect" in it }}")
        session.close()
    }

    /** a connection whose answers never arrive */
    private class DeafConnection(private val inner: Connection) : Connection {
        override suspend fun write(bytes: ByteArray) = inner.write(bytes)

        override suspend fun readExactly(count: Int): ByteArray {
            while (true) inner.readExactly(count)
        }

        override val bytesRead: Long get() = 0L

        override fun close() = inner.close()
    }

    @Test
    fun callsRunOnABoundTemporaryKey() = test { setup ->
        val server = setup.server
        val log = java.util.Collections.synchronizedList(mutableListOf<String>())
        val session = setup.open(log = log)
        assertEquals(setup.permanent.id, session.self(), "the server attributes the call to the permanent key")
        assertEquals(setup.permanent.id, session.self())
        val bound = server.boundKeys()
        assertEquals(1, bound.size)
        assertEquals(setup.permanent.id, bound.values.single())
        assertTrue(bound.keys.single() != setup.permanent.id)
        assertEquals(1, server.count("temporary key"))
        assertEquals(1, server.count("dh_gen_ok"), "only the permanent key of the test setup")
        // the binding comes first, initConnection with the first call after it, once
        val order = server.events.filter { it == "bound temporary key" || it.startsWith("initConnection") }
        assertEquals(listOf("bound temporary key", "initConnection 7"), order)
        assertTrue(server.events.none { it.startsWith("unbound temporary key") || it.startsWith("bind rejected") })
        // the protocol log names the wrapper the first call was actually sent in
        val lines = synchronized(log) { log.toList() }
        assertEquals(1, lines.count { it.startsWith("-> InvokeWithLayer > InitConnection > GetUsers") }, lines.joinToString("\n"))
        session.close()
    }

    @Test
    fun lostTemporaryKeyIsReplacedAndInitConnectionResent() = test { setup ->
        val server = setup.server
        val session = setup.open()
        session.self()
        server.forgetTemporaryKeys()
        val events = async(start = CoroutineStart.UNDISPATCHED) { runCatching { withTimeout(3_000) { session.sessionEvents.first { it is SessionEvent.AuthKeyInvalid } } } }
        assertEquals(setup.permanent.id, session.self())
        assertTrue(events.await().isFailure, "a lost temporary key is not a lost permanent key")
        assertEquals(2, server.count("temporary key "))
        assertEquals(1, server.count("dh_gen_ok"))
        assertEquals(2, server.count("bound temporary key"))
        assertEquals(2, server.count("initConnection"), "initConnection again after the new binding")
        assertEquals(setOf(setup.permanent.id), setup.callers.toSet())
        session.close()
    }

    @Test
    fun callsSentBeforeInitConnectionIsAnsweredCarryIt() = test { setup ->
        val server = setup.server
        val session = setup.open()
        // a screen opened with a stored config sends its calls together. telegram runs them in any order: one run before
        // initConnection gets the layer saved with the key, an earlier app version's, and one in invokeWithLayer alone
        // gets CONNECTION_LAYER_INVALID, which a tester saw for every call beside the first on a new connection
        List(4) { async(start = CoroutineStart.UNDISPATCHED) { session.self() } }.awaitAll()
        assertEquals(0, server.count("layer without initConnection"))
        assertEquals(4, server.count("initConnection"), "every call out before initConnection was answered carries it")
        // once it was answered the calls go as made
        session.self()
        assertEquals(4, server.count("invokeWithLayer"))
        session.close()
    }

    @Test
    fun aCallAnsweredConnectionLayerInvalidGoesOnceMoreWithInitConnection() = test { setup ->
        val server = setup.server
        val session = setup.open()
        session.self()
        // the server lost the session's initConnection: the call goes again carrying it, and the caller sees nothing
        val calls = AtomicInteger()
        val answer = server.rpc.handler(GetUsers.CONSTRUCTOR_ID)!!
        server.rpc.on(GetUsers.CONSTRUCTOR_ID) { reader -> if (calls.incrementAndGet() == 1) FakeAnswer.Error(400, "CONNECTION_LAYER_INVALID") else with(answer) { handle(reader) } }
        assertEquals(setup.permanent.id, session.self())
        assertEquals(2, calls.get())
        assertEquals(2, server.count("initConnection"))
        // and only once: an answer that stays the same reaches the caller
        server.rpc.on(GetUsers.CONSTRUCTOR_ID) { FakeAnswer.Error(400, "CONNECTION_LAYER_INVALID") }
        assertEquals("CONNECTION_LAYER_INVALID", assertFailsWith<RpcException> { session.self() }.errorMessage)
        assertEquals(3, server.count("initConnection"))
        session.close()
    }

    @Test
    fun aSessionThatMovesToTheOtherKindOfAddressGoesOnWithTheKeyBoundThere() = test { setup ->
        val server = setup.server
        // the main session binds a key on the regular address
        val main = setup.open()
        main.self()
        withTimeout(5_000) { while (main.boundKey() == null) delay(10) }
        val shared = assertNotNull(main.boundKey())
        // a file session starts on the media address with a key of its own, then has to dial the regular one (its media
        // connections fail): it goes on with the main session's key, as telegram android's connections of a dc share it
        var media = true
        val regularDc = server.address.handshakeDcId
        val keys = TemporaryKeys(
            listOf(server.publicKey),
            handshakeDcId = { if (media) -regularDc else regularDc },
            bind = { permAuthKeyId, nonce, expiresAt, encryptedMessage -> BindTempAuthKey(permAuthKeyId, nonce, expiresAt, encryptedMessage) },
            boundKey = { dc -> main.boundKey()?.takeIf { it.handshakeDcId == dc } },
        )
        val connect = suspend { MtProtoTransport.connect("127.0.0.1", if (media) server.mediaPort else server.port, TransportOptions(), TcpConnection.factory(), random) }
        val log = java.util.Collections.synchronizedList(mutableListOf<String>())
        val file = MtProtoSession(
            setup.permanent, 0L, MessageIdGenerator(), random, connect,
            SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100), ProtocolLogger { log += it },
            temporaryKeys = keys, connectionInit = init,
        ).also { it.start() }
        assertEquals(setup.permanent.id, file.self())
        assertEquals(2, server.count("temporary key "))
        media = false
        server.dropConnections()
        assertEquals(setup.permanent.id, file.self())
        // the session logs on while the message is built: a synchronized list is iterated under its lock
        assertEquals(2, server.count("temporary key "), "a key exchange for the regular address: ${synchronized(log) { log.joinToString("\n") }}")
        withTimeout(5_000) { while (file.boundKey()?.key?.id != shared.key.id) delay(10) }
        assertEquals(3, server.count("initConnection"), "initConnection again on the key the file session took up")
        assertEquals(setup.permanent.id, main.self(), "the main session goes on with the key as well")
        assertEquals(2, server.count("bound temporary key"))
        assertEquals(setOf(setup.permanent.id), setup.callers.toSet())
        file.close()
        main.close()
    }

    @Test
    fun temporaryKeyIsRenewedBeforeItExpires() = test { setup ->
        val server = setup.server
        val clock = TestClock()
        val session = setup.open(clock, config = JUMPING_CLOCK)
        session.self()
        val first = server.boundKeys().keys.single()
        // 23.5 of 24 hours later the idle session has replaced its key
        clock.advance(RENEW_AHEAD_MILLIS)
        withTimeout(10_000) { while (server.count("bound temporary key") < 2) delay(20) }
        assertEquals(setup.permanent.id, session.self())
        val keys = server.boundKeys()
        assertEquals(2, keys.size)
        assertTrue(first in keys)
        assertEquals(setOf(setup.permanent.id), keys.values.toSet())
        assertEquals(2, server.count("initConnection"))
        // close to the end the key is replaced even with calls in flight
        server.behaviour.answerDelayMillis = 1_000
        val call = async { session.self() }
        delay(200)
        clock.advance(24 * 3600 * 1000L)
        assertEquals(setup.permanent.id, call.await())
        assertEquals(3, server.count("bound temporary key"))
        session.close()
    }

    @Test
    fun temporaryKeyIsRenewedAheadUnderLoadWithoutLosingCalls() = test { setup ->
        val server = setup.server
        val clock = TestClock()
        val session = setup.open(clock, config = JUMPING_CLOCK)
        session.self()
        val states = CopyOnWriteArrayList<SessionState>()
        val watcher = async(start = CoroutineStart.UNDISPATCHED) { session.state.collect { states += it } }
        // a steady stream of calls, each one answered 200 ms after the server ran it
        server.behaviour.answerDelayMillis = 200
        val calls = List(40) { i -> async { delay(i * 50L); session.self() } }
        delay(300)
        // half an hour before the end: the next key is made on another connection while calls run
        clock.advance(RENEW_AHEAD_MILLIS)
        assertEquals(List(40) { setup.permanent.id }, calls.awaitAll(), "no call lost")
        withTimeout(10_000) { while (server.count("bound temporary key") < 2) delay(20) }
        assertEquals(41, setup.callers.size, "no call ran twice")
        assertEquals(2, server.boundKeys().size)
        assertEquals(setOf(setup.permanent.id), server.boundKeys().values.toSet())
        assertTrue(server.events.none { it.startsWith("bind rejected") || it.startsWith("unbound temporary key") })
        assertTrue(states.none { it != SessionState.Connected }, "the session never lost its connection: $states")
        // the calls on the new key carry initConnection until one of them is answered, the calls after it not
        val inits = server.count("initConnection")
        assertTrue(inits >= 2, "initConnection again on the new key")
        assertEquals(setup.permanent.id, session.self())
        assertEquals(inits, server.count("initConnection"))
        watcher.cancel()
        session.close()
    }

    @Test
    fun theConnectionOfAKeyMadeAheadIsReportedOnceBound() = test { setup ->
        val server = setup.server
        val clock = TestClock()
        val session = setup.open(clock, config = JUMPING_CLOCK)
        val events = CopyOnWriteArrayList<SessionEvent>()
        val collector = launchCollector(session, events)
        session.self()
        delay(200)
        events.clear()
        clock.advance(RENEW_AHEAD_MILLIS)
        withTimeout(10_000) { while (events.none { it is SessionEvent.Connected }) delay(20) }
        // the report comes after the binding; the new session it started is covered by the report
        assertEquals(2, server.count("bound temporary key"))
        assertEquals(1, server.count("updates connection"), "the key exchange on the second connection is no api call")
        delay(300)
        assertEquals(1, events.count { it is SessionEvent.Connected }, events.toString())
        assertTrue(events.none { it is SessionEvent.NewSession }, events.toString())
        // the binding is no subscription either: the old connection is gone, so updates go nowhere until a call
        assertEquals(0, server.updatesConnections())
        session.self()
        assertEquals(1, server.updatesConnections())
        collector.cancel()
        session.close()
    }

    @Test
    fun bindingOfANewPermanentKeyIsRetried() = test { setup ->
        val server = setup.server
        server.behaviour.rejectBindOnce = true
        val session = setup.open(createdAt = System.currentTimeMillis())
        assertEquals(setup.permanent.id, session.self())
        assertEquals(1, server.count("bind rejected"))
        assertEquals(1, server.count("bound temporary key"))
        assertEquals(1, server.count("temporary key "), "the same temporary key is bound again")
        session.close()
    }

    @Test
    fun unknownPermanentKeyIsFatal() = test { setup ->
        val server = setup.server
        server.authKeys.remove(setup.permanent.id)
        val session = setup.open()
        val event = async(start = CoroutineStart.UNDISPATCHED) { session.sessionEvents.first { it is SessionEvent.AuthKeyInvalid } }
        assertFailsWith<AuthKeyUnknownException> { session.self() }
        assertEquals(SessionEvent.AuthKeyInvalid, withTimeout(5_000) { event.await() })
        assertEquals(SessionState.Closed, session.state.value)
        assertTrue(server.events.contains("bind rejected: unknown permanent key"))
        assertTrue(setup.callers.isEmpty())
    }

    @Test
    fun saltsOfTemporaryKeysAreNotReported() = test { setup ->
        val server = setup.server
        server.behaviour.rotateSaltOnce = true
        val session = setup.open()
        val events = CopyOnWriteArrayList<SessionEvent>()
        val collector = launchCollector(session, events)
        session.self()
        assertEquals(1, server.count("bad_server_salt"))
        delay(200)
        assertTrue(events.none { it is SessionEvent.SaltsChanged })
        collector.cancel()
        session.close()
    }

    private companion object {
        const val RENEW_AHEAD_MILLIS = (23 * 3600 + 30 * 60) * 1000L

        // the jumps of the test clock must not look like a connection without data for hours, nor like a call without an answer
        val JUMPING_CLOCK = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100, pingIntervalMillis = 7 * 86_400_000L, answerTimeoutMillis = 7 * 86_400_000L)
    }

    private fun CoroutineScope.launchCollector(session: MtProtoSession, into: MutableList<SessionEvent>) =
        async(start = CoroutineStart.UNDISPATCHED) { session.sessionEvents.collect { into += it } }
}
