package cn.ellerotta.ktproto.session

import cn.ellerotta.ktproto.api.LAYER
import cn.ellerotta.ktproto.api.functions.InitConnection
import cn.ellerotta.ktproto.api.functions.InvokeWithLayer
import cn.ellerotta.ktproto.api.functions.InvokeWithoutUpdates
import cn.ellerotta.ktproto.api.functions.help.GetConfig
import cn.ellerotta.ktproto.api.functions.help.GetNearestDc
import cn.ellerotta.ktproto.api.functions.help.GetPremiumPromo
import cn.ellerotta.ktproto.api.functions.upload.SaveFilePart
import cn.ellerotta.ktproto.api.types.NearestDc
import cn.ellerotta.ktproto.api.types.UpdatesTooLong
import cn.ellerotta.ktproto.crypto.SecureRandomSource
import cn.ellerotta.ktproto.mtproto.types.BadMsgNotification
import cn.ellerotta.ktproto.mtproto.types.MsgDetailedInfo
import cn.ellerotta.ktproto.mtproto.types.MsgsAck
import cn.ellerotta.ktproto.mtproto.types.MsgsStateReq
import cn.ellerotta.ktproto.testing.FakeAnswer
import cn.ellerotta.ktproto.testing.FakeTelegramServer
import cn.ellerotta.ktproto.tl.TlReader
import cn.ellerotta.ktproto.tl.TlWriter
import cn.ellerotta.ktproto.transport.Connection
import cn.ellerotta.ktproto.transport.ConnectionFactory
import cn.ellerotta.ktproto.transport.MtProtoTransport
import cn.ellerotta.ktproto.transport.TcpConnection
import cn.ellerotta.ktproto.transport.TransportClosedException
import cn.ellerotta.ktproto.transport.TransportOptions
import cn.ellerotta.ktproto.transport.TransportProtocol
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** the encrypted session against the in-process server over real tcp */
class FakeServerSessionTest {
    private val random = SecureRandomSource()

    private suspend fun openSession(
        server: FakeTelegramServer,
        config: SessionConfig = SessionConfig(fetchFutureSalts = false),
        options: TransportOptions = TransportOptions(),
        log: MutableList<String>? = null,
        ids: MessageIdGenerator = MessageIdGenerator(),
        handshakeIds: MessageIdGenerator = ids,
        clock: Clock = Clock.System,
        dispatcher: CoroutineDispatcher = Dispatchers.Default,
        wrap: (suspend () -> MtProtoTransport) -> (suspend () -> MtProtoTransport) = { it },
    ): MtProtoSession {
        val connect = suspend { MtProtoTransport.connect("127.0.0.1", server.port, options, TcpConnection.factory(), random) }
        val handshake = connect()
        val key = try {
            AuthKeyExchange(handshake, listOf(server.publicKey), server.address.handshakeDcId, random, handshakeIds).run()
        } finally {
            handshake.close()
        }
        val logger = log?.let { list -> ProtocolLogger { synchronized(list) { list += it } } }
        return MtProtoSession(key.authKey, key.serverSalt, ids, random, wrap(connect), config, logger, clock, dispatcher = dispatcher).also { it.start() }
    }

    private fun test(block: suspend CoroutineScope.(FakeTelegramServer) -> Unit) = runBlocking {
        FakeTelegramServer().use { server -> withTimeout(60_000) { block(server) } }
    }

    @Test
    fun simpleCallOverEveryTransport() = test { server ->
        for (protocol in TransportProtocol.entries) {
            val session = openSession(server, options = TransportOptions(protocol, obfuscated = protocol == TransportProtocol.PaddedIntermediate))
            val result = session.invoke(GetNearestDc)
            assertEquals(server.dcId, result.thisDc, protocol.name)
            session.close()
        }
        assertTrue(server.events.contains("new_session_created"))
    }

    @Test
    fun concurrentCallsAreBatchedAndAnswered() = test { server ->
        val session = openSession(server)
        val results = coroutineScope { List(30) { async { session.invoke(GetNearestDc) } }.awaitAll() }
        assertEquals(30, results.size)
        assertEquals(30, server.executions[GetNearestDc.CONSTRUCTOR_ID])
        // acknowledgements of the answers reach the server
        withTimeout(10_000) { while (server.receivedAcks.size < 30) delay(50) }
        session.close()
    }

    @Test
    fun badServerSaltIsRecovered() = test { server ->
        server.behaviour.rotateSaltOnce = true
        val session = openSession(server)
        assertEquals(server.dcId, session.invoke(GetNearestDc).thisDc)
        assertTrue(server.events.contains("bad_server_salt"))
        session.close()
    }

    @Test
    fun badMessageTimeIsRecovered() = test { server ->
        server.behaviour.badTimeOnce = true
        val session = openSession(server)
        assertEquals(server.dcId, session.invoke(GetNearestDc).thisDc)
        assertTrue(server.events.contains("bad_msg_notification 16"))
        session.close()
    }

    @Test
    fun badSeqNoStartsANewSession() = test { server ->
        server.behaviour.badSeqNoOnce = true
        val session = openSession(server)
        assertEquals(server.dcId, session.invoke(GetNearestDc).thisDc)
        assertEquals(2, server.events.count { it == "new_session_created" })
        session.close()
    }

    @Test
    fun fastClockAfterTheKeyExchangeDoesNotLoopOnMsgIdTooHigh() = test { server ->
        // the key exchange takes the server time, but its first plain message used the fast clock
        val ids = MessageIdGenerator { System.currentTimeMillis() + 120_000 }
        val session = openSession(server, ids = ids)
        assertEquals(server.dcId, withTimeout(5_000) { session.invoke(GetNearestDc) }.thisDc)
        assertTrue(server.events.none { it == "bad_msg_notification 17" }, server.events.toString())
        session.close()
    }

    @Test
    fun msgIdTooHighStartsANewSession() = test { server ->
        // a restored key: no time sync before the first message, the clock runs 2 minutes fast
        val ids = MessageIdGenerator { System.currentTimeMillis() + 120_000 }
        val session = openSession(server, ids = ids, handshakeIds = MessageIdGenerator())
        assertEquals(server.dcId, withTimeout(5_000) { session.invoke(GetNearestDc) }.thisDc)
        assertEquals(1, server.events.count { it == "bad_msg_notification 17" })
        assertEquals(2, server.events.count { it == "new_session_created" })
        assertEquals(server.dcId, session.invoke(GetNearestDc).thisDc)
        session.close()
    }

    @Test
    fun theTimeOffsetFollowsTheServersMsgId() = test { server ->
        // a restored key: no time sync before the first message, the device's clock runs 2 minutes fast
        val ids = MessageIdGenerator { System.currentTimeMillis() + 120_000 }
        val session = openSession(server, ids = ids, handshakeIds = MessageIdGenerator())
        session.invoke(GetNearestDc)
        assertTrue(abs(session.timeOffsetMillis + 120_000) < 5_000, "offset ${session.timeOffsetMillis}")
        session.close()
    }

    @Test
    fun answersToServiceMessagesAreSentOnce() = test { server ->
        val session = openSession(server, SessionConfig(fetchFutureSalts = false, resendAfterMillis = 300, reconnectDelayMillis = 100))
        session.invoke(GetNearestDc)
        // neither answer is acknowledged or answered with an rpc_result, so nothing would ever complete them
        server.pushService(MsgsStateReq(listOf(1L)))
        server.pushService(MsgDetailedInfo(msgId = 4L, answerMsgId = 5L, bytes = 100, status = 0))
        withTimeout(5_000) { while (server.events.none { it == "msg_resend_req" } || server.events.none { it == "msgs_state_info" }) delay(20) }
        delay(1_500)
        server.dropConnections()
        assertEquals(server.dcId, withTimeout(5_000) { session.invoke(GetNearestDc) }.thisDc)
        assertEquals(1, server.events.count { it == "msgs_state_info" }, server.events.toString())
        assertEquals(1, server.events.count { it == "msg_resend_req" }, server.events.toString())
        session.close()
    }

    @Test
    fun aSlowAnswerOnAConnectionThatKeepsTalkingIsNotSentAgain() = test { server ->
        // a file part streaming in slowly: no ack for 2 s, data arriving all the while; with a 300 ms resend interval the
        // call went out again every 300 ms and the server answered it again (the device's 22 re-sent parts for 11 results)
        server.behaviour.ackRequests = false
        server.behaviour.answerDelayMillis = 2_000
        val log = mutableListOf<String>()
        val session = openSession(server, SessionConfig(fetchFutureSalts = false, resendAfterMillis = 300), log = log)
        val call = async { session.invoke(GetNearestDc) }
        val talking = launch {
            while (true) {
                delay(100)
                server.pushService(MsgsAck(listOf(1L)))
            }
        }
        assertEquals(server.dcId, withTimeout(10_000) { call.await() }.thisDc)
        talking.cancel()
        val lines = synchronized(log) { log.toList() }
        assertTrue(lines.none { it.startsWith("re-sending") }, lines.toString())
        assertTrue(server.events.none { it == "duplicate request, cached answer" }, server.events.toString())
        session.close()
    }

    @Test
    fun aLargeWriteOnASlowUplinkIsNotMistakenForADeadConnection() = test { server ->
        // a 256 kb part over an uplink of 64 kb/s: its write takes 4 s, four times the answer timeout. timed from before the
        // write, the call looked unanswered once it was out, its connection was ended and the part sent again from its first
        // byte, on every connection (a tester's 5 mb video that never got up in 25 min)
        server.rpc.on(SaveFilePart.CONSTRUCTOR_ID) {
            val w = TlWriter()
            w.writeBool(true)
            FakeAnswer.Raw(w.toByteArray())
        }
        val config = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100, answerTimeoutMillis = 1_000)
        val connections = CopyOnWriteArrayList<SlowUplink>()
        val factory = ConnectionFactory { host, port -> SlowUplink(TcpConnection.factory().connect(host, port), 64 * 1024).also { connections += it } }
        val connect = suspend { MtProtoTransport.connect("127.0.0.1", server.port, TransportOptions(obfuscated = false), factory, random) }
        val log = mutableListOf<String>()
        val session = openSession(server, config, log = log) { connect }
        val saved = withTimeoutOrNull(20_000) { session.invoke(SaveFilePart(1L, 0, ByteArray(256 * 1024))) }
        val lines = synchronized(log) { log.toList() }
        assertEquals(true, saved, lines.toString())
        assertEquals(1, connections.size, lines.toString())
        assertTrue(lines.none { it.startsWith("nothing received") || it.startsWith("no data") || it.startsWith("re-sending") }, lines.toString())
        assertEquals(1, server.executions[SaveFilePart.CONSTRUCTOR_ID])
        session.close()
    }

    /**
     * a mobile uplink of [bytesPerSecond] under [inner]: a write goes out in 4 kb pieces at that rate, and what comes back is
     * read 300 ms after the last write ended, a round trip later
     */
    private class SlowUplink(private val inner: Connection, private val bytesPerSecond: Int) : Connection {
        @Volatile private var readableAt = 0L
        private val delivered = AtomicLong()

        override suspend fun write(bytes: ByteArray) {
            var at = 0
            while (at < bytes.size) {
                val n = minOf(4 * 1024, bytes.size - at)
                delay(n * 1_000L / bytesPerSecond)
                inner.write(bytes.copyOfRange(at, at + n))
                at += n
            }
            readableAt = System.currentTimeMillis() + 300
        }

        override suspend fun readExactly(count: Int): ByteArray {
            val bytes = inner.readExactly(count)
            val wait = readableAt - System.currentTimeMillis()
            if (wait > 0) delay(wait)
            delivered.addAndGet(count.toLong())
            return bytes
        }

        override val bytesRead: Long get() = delivered.get()

        override fun close() = inner.close()
    }

    @Test
    fun gzipPackedResults() = test { server ->
        server.behaviour.gzipResults = true
        val session = openSession(server)
        val config = session.invoke(GetConfig)
        assertEquals(server.dcId, config.thisDc)
        session.close()
    }

    @Test
    fun answersInContainersWithAcks() = test { server ->
        server.behaviour.containerizeAnswers = true
        val session = openSession(server)
        assertEquals(server.dcId, session.invoke(GetNearestDc).thisDc)
        session.close()
    }

    @Test
    fun rpcErrorsBecomeTypedExceptions() = test { server ->
        server.rpc.on(GetNearestDc.CONSTRUCTOR_ID) { FakeAnswer.Error(420, "FLOOD_WAIT_7") }
        val session = openSession(server)
        val flood = assertFailsWith<FloodWaitException> { session.invoke(GetNearestDc) }
        assertEquals(7, flood.seconds)
        assertEquals("help.getNearestDc", flood.method)
        val unknown = assertFailsWith<RpcException> { session.invoke(GetPremiumPromo) }
        assertEquals(400, unknown.code)
        // the error names the call it answered
        assertEquals("help.getPremiumPromo", unknown.method)
        assertEquals("400 ${unknown.errorMessage} (help.getPremiumPromo)", unknown.message)
        // the call inside the wrappers, not the wrapper
        val init = InitConnection(apiId = 7, deviceModel = "test", systemVersion = "test", appVersion = "1", systemLangCode = "en", langPack = "", langCode = "en", query = InvokeWithoutUpdates(GetNearestDc))
        val wrapped = assertFailsWith<FloodWaitException> { session.invoke(InvokeWithLayer(LAYER, init)) }
        assertEquals("help.getNearestDc", wrapped.method)
        session.close()
    }

    @Test
    fun aCallTheServerDidNotConfirmIsResentAfterReconnect() = test { server ->
        // a server that sends no quick acks: nothing tells the client that the call arrived
        server.behaviour.quickAcks = false
        server.behaviour.dropFirstAnswer = true
        val session = openSession(server, SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100))
        assertEquals(server.dcId, session.invoke(GetNearestDc).thisDc)
        // the server sends the answer it held for the session before it reads the copy that came with the session's first
        // message on the new connection (journal 0224), so the call may return before the copy is answered (journal 0231)
        withTimeout(5_000) { while (server.events.none { it == "duplicate request, cached answer" }) delay(20) }
        // the request was executed once; the copy got the server's cached answer
        assertEquals(1, server.executions[GetNearestDc.CONSTRUCTOR_ID])
        session.close()
    }

    @Test
    fun aPartTheServerQuickAckedIsNotSentAgainAfterAReconnect() = test { server ->
        // the server took the 128 kb part (quick ack) and the connection ended before its answer: every reconnect sent the
        // part again from its first byte, on a choked uplink each copy waited behind the one before
        server.rpc.on(SaveFilePart.CONSTRUCTOR_ID) {
            val w = TlWriter()
            w.writeBool(true)
            FakeAnswer.Raw(w.toByteArray())
        }
        server.behaviour.dropFirstAnswer = true
        val log = mutableListOf<String>()
        val session = openSession(server, SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100), log = log)
        assertEquals(true, withTimeout(10_000) { session.invoke(SaveFilePart(1L, 0, ByteArray(128 * 1024))) })
        val lines = synchronized(log) { log.toList() }
        assertEquals(1, server.executions[SaveFilePart.CONSTRUCTOR_ID])
        assertTrue(server.events.none { it == "duplicate request, cached answer" }, server.events.toString())
        assertTrue(server.events.contains("answer delivered on a later connection"), server.events.toString())
        assertTrue(lines.any { it.startsWith("<- quick ack for msg") }, lines.toString())
        assertTrue(server.quickAcksSent.get() > 0)
        session.close()
    }

    @Test
    fun aCallTheServerTookOnAConnectionThatEndedIsAskedAboutAndNotSentAgain() = test { server ->
        // after a stall the answer to a call the server took waits in the tunnel behind everything written before it, and a
        // copy sent 20 s on only queued behind that (journal 0224): the server is asked instead, and it is still on the call
        server.rpc.on(SaveFilePart.CONSTRUCTOR_ID) {
            delay(1_500)
            val w = TlWriter()
            w.writeBool(true)
            FakeAnswer.Raw(w.toByteArray())
        }
        val log = mutableListOf<String>()
        val session = openSession(server, SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100, resendAfterMillis = 300), log = log)
        val call = async { session.invoke(SaveFilePart(1L, 0, ByteArray(1024))) }
        withTimeout(5_000) { while ((server.executions[SaveFilePart.CONSTRUCTOR_ID] ?: 0) < 1 || synchronized(log) { log.none { it.startsWith("<- quick ack for msg") } }) delay(20) }
        // the server ends the connection while it runs the call, so the answer goes on the session's next one
        server.dropConnections()
        assertEquals(true, withTimeout(10_000) { call.await() })
        val lines = synchronized(log) { log.toList() }
        assertEquals(1, server.executions[SaveFilePart.CONSTRUCTOR_ID])
        assertTrue(server.events.contains("msgs_state_req"), server.events.toString())
        assertTrue(server.events.any { it == "answer delivered on a later connection" || it == "answer delivered on another connection of the session" }, server.events.toString())
        assertTrue(server.events.none { it == "duplicate request, cached answer" }, server.events.toString())
        assertTrue(lines.any { it.startsWith("asking the server about 1 calls") }, lines.toString())
        assertTrue(lines.none { it.startsWith("re-sending") }, lines.toString())
        session.close()
    }

    @Test
    fun aCallTheServerTookAndLostGoesAgainOnceTheServerSaysSo() = test { server ->
        // the server quick-acked the call and then lost it: asked, it says it has not got it, and the call goes again
        server.behaviour.forgetNextRpc = true
        val log = mutableListOf<String>()
        val session = openSession(server, SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100, resendAfterMillis = 300), log = log)
        val call = async { session.invoke(GetNearestDc) }
        withTimeout(5_000) { while (server.events.none { it == "rpc forgotten" } || synchronized(log) { log.none { it.startsWith("<- quick ack for msg") } }) delay(20) }
        session.reconnectNow()
        assertEquals(server.dcId, withTimeout(10_000) { call.await() }.thisDc)
        val lines = synchronized(log) { log.toList() }
        assertEquals(1, server.executions[GetNearestDc.CONSTRUCTOR_ID])
        assertTrue(server.events.contains("msgs_state_req"), server.events.toString())
        assertTrue(lines.any { it.startsWith("re-sending") && it.endsWith("the server has it no more (state 2)") }, lines.toString())
        session.close()
    }

    @Test
    fun aCallWhoseAnswerWasLostWithItsConnectionIsAnsweredOnceTheNextOneAnswers() = test { server ->
        // airplane mode on and off: the server took the call and its answer went down with the connection. the session asks
        // as soon as the next connection answers instead of waiting resendAfterMillis (20 s), and the server, which answered
        // it, gets it again under its msg_id and answers from what it keeps
        server.behaviour.loseNextAnswer = true
        val log = mutableListOf<String>()
        val session = openSession(server, SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100), log = log)
        val call = async { session.invoke(GetNearestDc) }
        withTimeout(5_000) { while (server.events.none { it == "lost answer" } || synchronized(log) { log.none { it.startsWith("<- quick ack for msg") } }) delay(20) }
        session.reconnectNow()
        assertEquals(server.dcId, withTimeout(5_000) { call.await() }.thisDc)
        val lines = synchronized(log) { log.toList() }
        assertEquals(1, server.executions[GetNearestDc.CONSTRUCTOR_ID])
        assertTrue(server.events.contains("duplicate request, cached answer"), server.events.toString())
        assertTrue(lines.any { it.startsWith("re-sending") && it.endsWith("the answer was lost (state 100)") }, lines.toString())
        session.close()
    }

    @Test
    fun aCallAnswered45SecondsLateOnALiveConnectionIsSentOnce() = test { server ->
        // the answer is late and nothing comes back meanwhile; the connection is kept: a copy on the same connection could
        // only queue behind the first (SaveFilePart four times on one stream in a tester's log)
        val config = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100, answerTimeoutMillis = 60_000)
        val clock = TestClock()
        val (session, connections) = silenceableSession(server, config, clock)
        assertEquals(server.dcId, session.invoke(GetNearestDc).thisDc)
        delay(200)
        connections.single().silent.set(true)
        val call = async { session.invoke(GetNearestDc) }
        withTimeout(5_000) { while ((server.executions[GetNearestDc.CONSTRUCTOR_ID] ?: 0) < 2) delay(20) }
        repeat(9) {
            clock.advance(5_000)
            delay(100)
        }
        delay(500)
        assertEquals(2, server.executions[GetNearestDc.CONSTRUCTOR_ID])
        assertTrue(server.events.none { it == "duplicate request, cached answer" }, server.events.toString())
        assertEquals(1, connections.size)
        call.cancel()
        session.close()
    }

    @Test
    fun aLateAnswerToTheIdACallWentOutUnderFirstCompletesIt() = test { server ->
        // the call goes again under a new msg_id (bad_msg_notification 20), then telegram answers the first one after all;
        // the copy is never answered, so only the late answer can complete the call
        val first = CompletableDeferred<Long>()
        server.rpc.on(GetNearestDc.CONSTRUCTOR_ID) {
            if (!first.complete(messageId)) awaitCancellation()
            FakeAnswer.Result(NearestDc(country = "NL", thisDc = server.dcId, nearestDc = server.dcId))
        }
        server.behaviour.answerDelayMillis = 1_500
        val log = mutableListOf<String>()
        val session = openSession(server, log = log)
        val call = async { session.invoke(GetNearestDc) }
        val id = first.await()
        server.pushService(BadMsgNotification(badMsgId = id, badMsgSeqno = 1, errorCode = 20))
        assertEquals(server.dcId, withTimeout(10_000) { call.await() }.thisDc)
        val hex = id.toULong().toString(16)
        val lines = synchronized(log) { log.toList() }
        assertTrue(lines.any { it.startsWith("<- rpc_result for $hex, sent again as ") }, lines.toString())
        assertTrue(lines.none { it == "<- rpc_result for unknown request $hex" }, lines.toString())
        session.close()
    }

    @Test
    fun anAnswerToACallItsCallerGaveUpIsLoggedAsOneToACancelledCall() = test { server ->
        // a tester's log on a bad link: 62 `rpc_result for unknown request`, each the answer to a call of a screen closed before
        // it came, none to a call sent again
        val asked = CompletableDeferred<Long>()
        server.rpc.on(GetNearestDc.CONSTRUCTOR_ID) {
            asked.complete(messageId)
            FakeAnswer.Result(NearestDc(country = "NL", thisDc = server.dcId, nearestDc = server.dcId))
        }
        server.behaviour.answerDelayMillis = 1_000
        val log = mutableListOf<String>()
        val session = openSession(server, log = log)
        val call = async { session.invoke(GetNearestDc) }
        val hex = asked.await().toULong().toString(16)
        call.cancel()
        withTimeout(10_000) { while (synchronized(log) { log.none { it.startsWith("<- rpc_result for ") && it.endsWith(hex) } }) delay(20) }
        val lines = synchronized(log) { log.toList() }
        assertTrue(lines.any { it == "<- rpc_result for cancelled GetNearestDc $hex" }, lines.toString())
        assertTrue(lines.none { it == "<- rpc_result for unknown request $hex" }, lines.toString())
        session.close()
    }

    @Test
    fun reconnectNowSkipsTheBackoff() = test { server ->
        val down = AtomicBoolean(true)
        val attempts = AtomicInteger()
        // a wait ten times the test's own limit: only reconnectNow can bring the next attempt, however slow the machine
        val config = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 600_000, maxReconnectDelayMillis = 600_000)
        val log = mutableListOf<String>()
        val session = openSession(server, config, log = log) { connect ->
            {
                attempts.incrementAndGet()
                if (down.get()) throw TransportClosedException("network unreachable")
                connect()
            }
        }
        // the session logs the wait as it starts it
        while (synchronized(log) { "next connect in 600 s, attempt 2" !in log }) delay(20)
        val call = async(start = CoroutineStart.UNDISPATCHED) { session.invoke(GetNearestDc) }
        assertEquals(1, attempts.get())
        down.set(false)
        session.reconnectNow()
        // no time limit of its own: the answer comes only once the wait ended
        assertEquals(server.dcId, call.await().thisDc)
        assertEquals(2, attempts.get())
        session.close()
    }

    @Test
    fun reconnectNowLeavesTheConnectionItsWakeDialed() = test { server ->
        val attempts = AtomicInteger()
        val next = CompletableDeferred<MtProtoTransport>()
        val config = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 600_000, maxReconnectDelayMillis = 600_000)
        val log = mutableListOf<String>()
        // on Dispatchers.Unconfined the session runs in the thread that wakes it: reconnectNow's wake has the loop dial and
        // take the next connection before reconnectNow goes on, as when a busy machine held the caller between the two
        val session = openSession(server, config, log = log, dispatcher = Dispatchers.Unconfined) { _ ->
            {
                if (attempts.incrementAndGet() == 1) throw TransportClosedException("network unreachable")
                next.await()
            }
        }
        while (synchronized(log) { "next connect in 600 s, attempt 2" !in log }) delay(20)
        val call = async(start = CoroutineStart.UNDISPATCHED) { session.invoke(GetNearestDc) }
        val raw = TrackedConnection(TcpConnection.factory().connect("127.0.0.1", server.port))
        next.complete(MtProtoTransport.connect("127.0.0.1", server.port, TransportOptions(), ConnectionFactory { _, _ -> raw }, random))
        session.reconnectNow()
        assertEquals(2, attempts.get(), "the wake dialed within reconnectNow")
        // the session waited without a connection: there was none to drop, and the new one must not be
        assertFalse(raw.closed, "reconnectNow closed the connection its own wake dialed")
        assertEquals(server.dcId, call.await().thisDc)
        assertEquals(2, attempts.get())
        session.close()
    }

    // a connection that tells whether it was closed
    private class TrackedConnection(private val inner: Connection) : Connection by inner {
        @Volatile var closed = false

        override fun close() {
            closed = true
            inner.close()
        }
    }

    @Test
    fun reconnectNowReplacesAHalfDeadConnection() = test { server ->
        // without a quick ack nothing tells the client that the call arrived
        server.behaviour.quickAcks = false
        val executions = AtomicInteger()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        // the first request reaches the server, which never answers on that connection
        server.rpc.on(GetNearestDc.CONSTRUCTOR_ID) {
            if (executions.incrementAndGet() == 1) {
                entered.complete(Unit)
                release.await()
            }
            FakeAnswer.Result(NearestDc("NL", server.dcId, server.dcId))
        }
        val connects = AtomicInteger()
        val session = openSession(server) { connect -> { connects.incrementAndGet(); connect() } }
        val call = async { session.invoke(GetNearestDc) }
        withTimeout(5_000) { entered.await() }
        session.reconnectNow()
        // re-sent on the new connection long before the 20 s re-send timer
        assertEquals(server.dcId, withTimeout(5_000) { call.await() }.thisDc)
        assertEquals(2, connects.get())
        assertEquals(2, executions.get())
        release.complete(Unit)
        session.close()
    }

    @Test
    fun retryNowEndsAReconnectWaitAndLeavesAnOpenConnection() = test { server ->
        val down = AtomicBoolean(true)
        val attempts = AtomicInteger()
        val config = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 500, maxReconnectDelayMillis = 60_000)
        val session = openSession(server, config) { connect ->
            {
                attempts.incrementAndGet()
                if (down.get()) throw TransportClosedException("network unreachable")
                connect()
            }
        }
        // after 0.5, 1 and 2 s of backoff the fourth attempt failed: the wait is 4 s now
        withTimeout(10_000) { while (attempts.get() < 4 || session.state.value != SessionState.Disconnected) delay(20) }
        val call = async { session.invoke(GetNearestDc) }
        // the network is back, a network callback says so: the next attempt comes after the 0.5 s floor
        down.set(false)
        session.retryNow()
        assertEquals(server.dcId, withTimeout(2_000) { call.await() }.thisDc)
        assertEquals(5, attempts.get())
        // a working connection stays
        session.retryNow()
        delay(300)
        assertEquals(5, attempts.get())
        assertEquals(1, server.openConnections())
        session.close()
    }

    @Test
    fun aConnectTheNetworkSwitchAbortedIsTriedAgainAfterTheFloor() = test { server ->
        val attempts = AtomicInteger()
        val log = mutableListOf<String>()
        val config = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 500, maxReconnectDelayMillis = 60_000)
        val session = openSession(server, config, log = log) { connect ->
            {
                when (attempts.incrementAndGet()) {
                    // the vpn is down and its dials time out: 0.5, 1 and 2 s of backoff, 4 s after the fourth
                    1, 2, 3 -> throw TransportClosedException("cannot connect: failed to connect after 5000ms")
                    // the vpn comes back under the connect under way, as on a phone
                    4 -> throw TransportClosedException("cannot connect: failed to connect after 5000ms: isConnected failed: ECONNABORTED (Software caused connection abort)")
                    else -> connect()
                }
            }
        }
        withTimeout(10_000) { while (attempts.get() < 4) delay(20) }
        val aborted = System.nanoTime()
        assertEquals(server.dcId, withTimeout(10_000) { session.invoke(GetNearestDc) }.thisDc)
        val millis = (System.nanoTime() - aborted) / 1_000_000
        // the 4 s wait is cut to the 0.5 s floor
        assertTrue(millis < 2_500, "connected $millis ms after the abort")
        assertEquals(5, attempts.get())
        // each wait says how long and which attempt comes after it; past the first step up to a quarter longer at random
        val waits = synchronized(log) { log.filter { it.startsWith("next connect in") } }
        assertEquals(List(4) { "attempt ${it + 2}" }, waits.map { it.substringAfter(", ") }, waits.toString())
        assertEquals("next connect in 500 ms", waits.first().substringBefore(","))
        listOf(1_000L, 2_000L, 4_000L).zip(waits.drop(1)).forEach { (step, line) -> assertTrue(waitMillis(line) in step..step + step / 4, line) }
        session.close()
    }

    @Test
    fun aConnectionClosedBeforeAnyByteCameIsTriedAgainAfterTheFirstStep() = test { server ->
        val attempts = AtomicInteger()
        val log = mutableListOf<String>()
        val config = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 200, maxReconnectDelayMillis = 60_000)
        val session = openSession(server, config, log = log) { connect ->
            {
                val transport = connect()
                // a vpn takes the tcp connect and ends it before anything comes back, five times in a row, as in a tester's
                // log where the next connection mostly worked
                if (attempts.incrementAndGet() <= 5) transport.close()
                transport
            }
        }
        val started = System.nanoTime()
        assertEquals(server.dcId, withTimeout(10_000) { session.invoke(GetNearestDc) }.thisDc)
        val millis = (System.nanoTime() - started) / 1_000_000
        // the session dials again a second after such a connection; growing waits would be 0.2 + 0.4 + 0.8 + 1.6 + 3.2 s
        assertTrue(millis < 3_000, "answered $millis ms after the start")
        val waits = synchronized(log) { log.filter { it.startsWith("next connect in") } }
        assertEquals(List(5) { "next connect in 200 ms, attempt ${it + 2}" }, waits)
        session.close()
    }

    @Test
    fun retryNowWhileConnectedLeavesTheNextWaitAlone() = test { server ->
        val down = AtomicBoolean(false)
        val attempts = AtomicInteger()
        val config = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 5_000, maxReconnectDelayMillis = 60_000)
        val session = openSession(server, config) { connect ->
            {
                attempts.incrementAndGet()
                if (down.get()) throw TransportClosedException("network unreachable")
                connect()
            }
        }
        session.invoke(GetNearestDc)
        // network callbacks while the connection is up, which then goes down within a second
        repeat(5) { session.retryNow() }
        delay(100)
        down.set(true)
        server.dropConnections()
        withTimeout(5_000) { session.state.first { it == SessionState.Disconnected } }
        delay(1_000)
        assertEquals(1, attempts.get(), "the 5 s wait after a connection that did not last goes on")
        session.close()
    }

    @Test
    fun serverPushesReachTheUnhandledFlow() = test { server ->
        val session = openSession(server)
        session.invoke(GetNearestDc)
        val received = async { session.unhandled.first() }
        delay(100)
        server.push(UpdatesTooLong)
        val bytes = withTimeout(10_000) { received.await() }
        assertEquals(UpdatesTooLong.CONSTRUCTOR_ID, TlReader(bytes).readInt())
        session.close()
    }

    @Test
    fun aReconnectIsReportedOnceTheServerAnswersOnIt() = test { server ->
        val session = openSession(server, SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100))
        val events = CopyOnWriteArrayList<SessionEvent>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) { session.sessionEvents.collect { events += it } }
        val pushes = CopyOnWriteArrayList<ByteArray>()
        val receiver = launch(start = CoroutineStart.UNDISPATCHED) { session.unhandled.collect { pushes += it } }
        session.invoke(GetNearestDc)
        assertEquals(1, server.updatesConnections())
        delay(300)
        assertTrue(events.none { it is SessionEvent.Connected }, "the first connection carries the call the session was opened for: $events")
        assertEquals(1, events.count { it is SessionEvent.NewSession }, "the first connection reports its new session as before: $events")
        events.clear()
        server.dropConnections()
        withTimeout(10_000) { while (events.none { it is SessionEvent.Connected }) delay(20) }
        assertTrue(server.events.contains("ping_delay_disconnect"), "the reconnect pings at once")
        // a ping does not make the new connection the one updates go to, only an api call does
        assertEquals(0, server.updatesConnections())
        server.push(UpdatesTooLong)
        delay(300)
        assertTrue(pushes.isEmpty())
        session.invoke(GetNearestDc)
        assertEquals(1, server.updatesConnections())
        server.push(UpdatesTooLong)
        withTimeout(10_000) { while (pushes.isEmpty()) delay(20) }
        delay(300)
        assertEquals(1, events.count { it is SessionEvent.Connected }, events.toString())
        assertTrue(events.none { it is SessionEvent.NewSession }, "the same session goes on: $events")
        collector.cancel()
        receiver.cancel()
        session.close()
    }

    @Test
    fun pingsAndFutureSalts() = test { server ->
        val log = mutableListOf<String>()
        val session = openSession(server, SessionConfig(pingIntervalMillis = 300, fetchFutureSalts = true), log = log)
        session.invoke(GetNearestDc)
        withTimeout(10_000) { while (!server.events.contains("ping_delay_disconnect")) delay(50) }
        assertTrue(server.events.contains("get_future_salts"))
        withTimeout(10_000) { while (synchronized(log) { log.none { it.startsWith("stored") } }) delay(50) }
        session.invoke(GetNearestDc)
        session.close()
    }

    @Test
    fun aConnectionThatStopsAnsweringIsReplacedAfterThePingIntervalAndGrace() = test { server ->
        val config = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100)
        assertEquals(20_000, config.pingIntervalMillis)
        assertEquals(35, config.pingDisconnectDelaySeconds)
        val clock = TestClock()
        val connections = CopyOnWriteArrayList<SilenceableConnection>()
        val factory = ConnectionFactory { host, port -> SilenceableConnection(TcpConnection.factory().connect(host, port)).also { connections += it } }
        // plain: a silenced read drops bytes the obfuscation's cipher stream would have to count
        val connect = suspend { MtProtoTransport.connect("127.0.0.1", server.port, TransportOptions(obfuscated = false), factory, random) }
        val session = openSession(server, config, clock = clock) { connect }
        assertEquals(server.dcId, session.invoke(GetNearestDc).thisDc)
        // the network drops everything from now on, without closing the socket
        connections.single().silent.set(true)
        clock.advance(config.pingIntervalMillis + 9_000)
        delay(1_000)
        assertEquals(1, connections.size, "still within the grace")
        assertTrue(server.events.contains("ping_delay_disconnect"))
        clock.advance(2_000)
        withTimeout(5_000) { while (connections.size < 2) delay(20) }
        assertEquals(server.dcId, withTimeout(5_000) { session.invoke(GetNearestDc) }.thisDc)
        session.close()
    }

    @Test
    fun anIdleSessionSleepsUntilItsNextDeadline() = test { server ->
        val config = SessionConfig(fetchFutureSalts = false)
        val clock = TestClock()
        val session = openSession(server, config, clock = clock)
        assertEquals(server.dcId, session.invoke(GetNearestDc).thisDc)
        delay(300)
        // the first call on a connection takes a ping along
        fun pings() = server.events.count { it == "ping_delay_disconnect" }
        val first = pings()
        // the ack of the answer is due in a second of the session clock and the ping in 20 s: nothing wakes the session before
        val reads = clock.reads.get()
        delay(1_000)
        assertEquals(reads, clock.reads.get(), "the idle session read the clock")
        assertTrue(server.receivedAcks.isEmpty())
        clock.advance(config.ackDelayMillis)
        withTimeout(2_000) { while (server.receivedAcks.isEmpty()) delay(20) }
        clock.advance(config.pingIntervalMillis - config.ackDelayMillis - 1)
        delay(300)
        assertEquals(first, pings(), "a ping before its time")
        clock.advance(1)
        withTimeout(2_000) { while (pings() == first) delay(20) }
        session.close()
    }

    /**
     * a connection whose incoming data stops when [silent] is set, like a vpn that lost the route;
     * [arriving] counts bytes of a frame that is still coming in meanwhile
     */
    private class SilenceableConnection(private val inner: Connection) : Connection {
        val silent = AtomicBoolean(false)
        val arriving = AtomicLong()
        private val delivered = AtomicLong()

        override suspend fun write(bytes: ByteArray) = inner.write(bytes)

        override suspend fun readExactly(count: Int): ByteArray {
            while (true) {
                val bytes = inner.readExactly(count)
                if (!silent.get()) return bytes.also { delivered.addAndGet(count.toLong()) }
            }
        }

        override val bytesRead: Long get() = delivered.get() + arriving.get()

        override fun close() = inner.close()
    }

    private suspend fun silenceableSession(server: FakeTelegramServer, config: SessionConfig, clock: Clock): Pair<MtProtoSession, CopyOnWriteArrayList<SilenceableConnection>> {
        val connections = CopyOnWriteArrayList<SilenceableConnection>()
        val factory = ConnectionFactory { host, port -> SilenceableConnection(TcpConnection.factory().connect(host, port)).also { connections += it } }
        val connect = suspend { MtProtoTransport.connect("127.0.0.1", server.port, TransportOptions(obfuscated = false), factory, random) }
        return openSession(server, config, clock = clock) { connect } to connections
    }

    @Test
    fun aCallOnAConnectionThatDiedGoesOnASecondConnectionAfterTheAnswerTimeout() = test { server ->
        val config = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100)
        assertEquals(4_000, config.answerTimeoutMillis)
        val clock = TestClock()
        val (session, connections) = silenceableSession(server, config, clock)
        assertEquals(server.dcId, session.invoke(GetNearestDc).thisDc)
        delay(200)
        connections.single().silent.set(true)
        // a while later the user does something: the call takes a ping along
        clock.advance(5_000)
        val pings = server.events.count { it == "ping_delay_disconnect" }
        val call = async { session.invoke(GetNearestDc) }
        withTimeout(5_000) { while (server.events.count { it == "ping_delay_disconnect" } == pings) delay(20) }
        // the round trips on loopback take milliseconds: the wait is its floor
        clock.advance(config.answerTimeoutMillis - 1)
        delay(500)
        assertEquals(1, connections.size, "still within the answer timeout")
        clock.advance(1)
        // a second connection takes the call under its msg_id, long before the ping interval and its grace (30 s)
        assertEquals(server.dcId, withTimeout(5_000) { call.await() }.thisDc)
        assertEquals(2, connections.size)
        assertEquals(2, server.executions[GetNearestDc.CONSTRUCTOR_ID], "the copy got the answer telegram keeps for the msg_id")
        assertTrue(server.events.contains("duplicate request, cached answer"))
        session.close()
    }

    @Test
    fun aFrameStillArrivingIsNoDeadConnection() = test { server ->
        val config = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100)
        val clock = TestClock()
        val (session, connections) = silenceableSession(server, config, clock)
        assertEquals(server.dcId, session.invoke(GetNearestDc).thisDc)
        delay(200)
        val connection = connections.single()
        connection.silent.set(true)
        clock.advance(5_000)
        val pings = server.events.count { it == "ping_delay_disconnect" }
        val call = async { session.invoke(GetNearestDc) }
        withTimeout(5_000) { while (server.events.count { it == "ping_delay_disconnect" } == pings) delay(20) }
        // a big answer before the pong is still coming in
        connection.arriving.addAndGet(64 * 1024)
        clock.advance(config.answerTimeoutMillis)
        delay(500)
        assertEquals(1, connections.size, "bytes arrived since the ping")
        // then nothing more
        clock.advance(config.answerTimeoutMillis)
        assertEquals(server.dcId, withTimeout(5_000) { call.await() }.thisDc)
        assertEquals(2, connections.size)
        session.close()
    }

    @Test
    fun aSlowButLiveConnectionHandsItsCallsToTheSecondOnce() = test { server ->
        // a throttled path: what the first connection receives comes 10 s after its last write. at the answer timeout a
        // second connection is dialed; once it answered, the first closes (a main session's calls go over one connection) and
        // the part goes again on the second under its msg_id, which the server answers from what it kept, not twice
        server.rpc.on(SaveFilePart.CONSTRUCTOR_ID) {
            val w = TlWriter()
            w.writeBool(true)
            FakeAnswer.Raw(w.toByteArray())
        }
        val config = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100)
        val clock = TestClock()
        val (session, connections) = pathSession(server, config, clock)
        assertEquals(server.dcId, session.invoke(GetNearestDc).thisDc)
        delay(200)
        val first = connections.single()
        first.late.set(10_000)
        val part = async { session.invoke(SaveFilePart(1L, 0, ByteArray(20 * 1024))) }
        val call = async { session.invoke(GetNearestDc) }
        withTimeout(5_000) { while ((server.executions[GetNearestDc.CONSTRUCTOR_ID] ?: 0) < 2 || server.executions[SaveFilePart.CONSTRUCTOR_ID] == null) delay(20) }
        // the 20 kb part the server did not confirm is ahead of the pong: 5 s at 4 kb/s on top of the answer timeout
        clock.advance(9_500)
        assertEquals(server.dcId, withTimeout(5_000) { call.await() }.thisDc)
        assertEquals(2, connections.size)
        assertTrue(first.closed)
        assertEquals(true, withTimeout(5_000) { part.await() })
        assertEquals(1, server.executions[SaveFilePart.CONSTRUCTOR_ID], "the server ran the part once")
        session.close()
    }

    @Test
    fun oneSlowAnswerDoesNotStretchTheNextStallDetection() = test { server ->
        // one answer of 10 s set the answer time of every session of the dc; four times that kept the next dead connection
        // for 40 s (44 to 78 s in a tester's logs)
        val config = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100)
        val clock = TestClock()
        val (session, connections) = pathSession(server, config, clock)
        assertEquals(server.dcId, session.invoke(GetNearestDc).thisDc)
        delay(200)
        connections.single().late.set(10_000)
        val slow = async { session.invoke(GetNearestDc) }
        withTimeout(5_000) { while ((server.executions[GetNearestDc.CONSTRUCTOR_ID] ?: 0) < 2) delay(20) }
        repeat(10) {
            clock.advance(1_000)
            delay(100)
        }
        assertEquals(server.dcId, withTimeout(5_000) { slow.await() }.thisDc)
        delay(300)
        // then everything open goes silent, a new connection would work
        connections.forEach { it.silent.set(true) }
        val before = connections.size
        val call = async { session.invoke(GetNearestDc) }
        delay(300)
        clock.advance(config.maxAnswerTimeoutMillis)
        assertEquals(server.dcId, withTimeout(5_000) { call.await() }.thisDc)
        assertTrue(connections.size > before)
        session.close()
    }

    @Test
    fun anUplinkStallMovesSmallCallsToANewConnectionWithinSeconds() = test { server ->
        // the uplink of the connection stalls while its downlink delivers pushes, as on a tester's vpn (download 4.45
        // mbit/s, upload 0): every push counted as an answer and the call waited 40 to 70 s
        val config = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100)
        val clock = TestClock()
        val log = mutableListOf<String>()
        val (session, connections) = pathSession(server, config, clock, log)
        assertEquals(server.dcId, session.invoke(GetNearestDc).thisDc)
        delay(200)
        val first = connections.single()
        first.uplinkHeld.value = true
        val pushing = launch {
            while (true) {
                server.push(UpdatesTooLong)
                delay(100)
            }
        }
        val call = async { session.invoke(GetNearestDc) }
        delay(500)
        clock.advance(config.answerTimeoutMillis)
        assertEquals(server.dcId, withTimeout(5_000) { call.await() }.thisDc)
        val lines = synchronized(log) { log.toList() }
        assertEquals(2, connections.size, lines.toString())
        // a main session sends over one connection: the stalled one closes once the second answered
        assertTrue(first.closed, "the first connection still open: $lines")
        assertTrue(lines.any { it.startsWith("no pong") && "the uplink stalls" in it }, lines.toString())
        pushing.cancel()
        session.close()
    }

    @Test
    fun aMainSessionNeverSendsCallsOverTwoConnectionsAtOnce() = test { server ->
        // a tester's main session dialed a second connection beside a stalled one and sent SetTyping and
        // updates.getDifference over it while the first still delivered answers, then a third beside the first: telegram
        // ends a login whose session sends over two connections at once (406 AUTH_KEY_DUPLICATED), as the fake does here
        server.behaviour.rejectParallelMainSessions = true
        val config = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100)
        val clock = TestClock()
        val log = mutableListOf<String>()
        val down = AtomicBoolean(false)
        val (session, connections) = pathSession(server, config, clock, log, uplinkDown = down)
        assertEquals(server.dcId, session.invoke(GetNearestDc).thisDc)
        delay(200)
        val first = connections.single()
        first.uplinkHeld.value = true
        // the connection dialed beside starts with a held uplink as well, so a call made meanwhile has to wait somewhere
        down.set(true)
        val pushing = launch {
            while (true) {
                server.push(UpdatesTooLong)
                delay(100)
            }
        }
        val stalled = async { session.invoke(GetNearestDc) }
        delay(500)
        clock.advance(config.answerTimeoutMillis)
        withTimeout(5_000) { while (synchronized(log) { log.none { "opened beside" in it } }) delay(20) }
        val later = async { session.invoke(GetNearestDc) }
        delay(300)
        connections[1].uplinkHeld.value = false
        assertEquals(server.dcId, withTimeout(5_000) { stalled.await() }.thisDc)
        assertEquals(server.dcId, withTimeout(5_000) { later.await() }.thisDc)
        val lines = synchronized(log) { log.toList() }
        assertTrue(server.events.none { it.startsWith("parallel main sessions") }, "${server.events} $lines")
        assertTrue(first.closed, "the stalled connection closes once the second answers: $lines")
        pushing.cancel()
        session.close()
    }

    @Test
    fun aCallTheServerHoldsIsAnsweredOnTheConnectionTheSessionSwitchedTo() = test { server ->
        // an app test held messages.getCustomEmojiDocuments: the fake answered nothing more on that connection, the ping of
        // the next call went unanswered, the main session switched to a second connection and closed the first, and the
        // answer, ready after that, went out on the closed one: the client had it only 20 s later, after asking the server
        // twice. telegram answers a session over the connection it uses now (journal 0260)
        val config = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100)
        val clock = TestClock()
        val log = mutableListOf<String>()
        val reached = CompletableDeferred<Unit>()
        val held = CompletableDeferred<Unit>()
        val configHandler = assertNotNull(server.rpc.handler(GetConfig.CONSTRUCTOR_ID))
        server.rpc.on(GetConfig.CONSTRUCTOR_ID) { request ->
            reached.complete(Unit)
            held.await()
            with(configHandler) { handle(request) }
        }
        val (session, connections) = pathSession(server, config, clock, log)
        assertEquals(server.dcId, session.invoke(GetNearestDc).thisDc)
        delay(200)
        val slow = async { session.invoke(GetConfig) }
        withTimeout(5_000) { reached.await() }
        delay(300)
        // the next call's ping waits behind the held call on the first connection
        val next = async { session.invoke(GetNearestDc) }
        delay(300)
        fun switched() = synchronized(log) { log.any { "connection 2 answered: connection 1 closes" in it } }
        var advanced = 0L
        while (!switched() && advanced < 3 * config.answerTimeoutMillis) {
            clock.advance(500)
            advanced += 500
            delay(100)
        }
        assertTrue(switched(), synchronized(log) { log.toList() }.toString())
        assertTrue(connections.first().closed)
        assertEquals(server.dcId, withTimeout(5_000) { next.await() }.thisDc)
        held.complete(Unit)
        // no clock moves from here: nothing the session times would send another message
        assertEquals(server.dcId, withTimeout(5_000) { slow.await() }.thisDc)
        assertTrue(server.events.contains("answer delivered on another connection of the session"), server.events.toString())
        session.close()
    }

    @Test
    fun anAnswerToAnEarlierCallDoesNotHoldAStallForAWholeTimeout() = test { server ->
        // a tester's main connection: an answer to a call written before the probe came 7 ms after it, then the uplink
        // stayed stalled with only a push coming; the probe was given another whole answer timeout and the stall seen
        // after 8 s (journal 0257)
        val config = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100)
        val clock = TestClock()
        val log = mutableListOf<String>()
        val configHandler = assertNotNull(server.rpc.handler(GetConfig.CONSTRUCTOR_ID))
        server.rpc.on(GetConfig.CONSTRUCTOR_ID) { request ->
            delay(500)
            with(configHandler) { handle(request) }
        }
        val (session, connections) = pathSession(server, config, clock, log)
        assertEquals(server.dcId, session.invoke(GetNearestDc).thisDc)
        delay(200)
        val first = connections.single()
        // the earlier call reaches the server and its ping's pong comes back; its answer is still on its way
        val earlier = async { session.invoke(GetConfig) }
        withTimeout(5_000) { while (server.executions[GetConfig.CONSTRUCTOR_ID] == null) delay(20) }
        delay(100)
        first.uplinkHeld.value = true
        val call = async { session.invoke(GetNearestDc) }
        withTimeout(5_000) { earlier.await() }
        var advanced = 0L
        while (connections.size < 2 && advanced < 3 * config.answerTimeoutMillis) {
            clock.advance(500)
            advanced += 500
            delay(100)
        }
        assertEquals(server.dcId, withTimeout(5_000) { call.await() }.thisDc)
        val lines = synchronized(log) { log.toList() }
        val stall = assertNotNull(lines.firstOrNull { it.startsWith("no pong") }, lines.toString())
        val waited = stall.removePrefix("no pong ").substringBefore(" ms").toLong()
        println("stall seen $waited ms after the probe")
        assertTrue(waited <= config.answerTimeoutMillis + 1_000, stall)
        session.close()
    }

    @Test
    fun aConnectionThatStillReceivesIsKeptWhileNoUplinkWorks() = test { server ->
        // the uplink of every connection stalls, the downlink works: a new connection cannot help and closing the one that
        // receives would lose what still comes; the call is answered once the uplink is back
        val config = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100)
        val clock = TestClock()
        val down = AtomicBoolean(false)
        val log = mutableListOf<String>()
        val (session, connections) = pathSession(server, config, clock, log, uplinkDown = down)
        assertEquals(server.dcId, session.invoke(GetNearestDc).thisDc)
        delay(200)
        val first = connections.single()
        down.set(true)
        first.uplinkHeld.value = true
        val pushing = launch {
            while (true) {
                server.push(UpdatesTooLong)
                delay(100)
            }
        }
        val call = async { session.invoke(GetNearestDc) }
        delay(300)
        repeat(15) {
            clock.advance(4_000)
            delay(300)
            assertTrue(!first.closed, "closed a connection that receives")
            assertTrue(connections.count { !it.closed } <= 2, "more than one connection beside")
        }
        assertTrue(call.isActive)
        down.set(false)
        connections.forEach { it.uplinkHeld.value = false }
        assertEquals(server.dcId, withTimeout(5_000) { call.await() }.thisDc)
        pushing.cancel()
        session.close()
    }

    @Test
    fun aPartTheServerDidNotConfirmWaitsAfterAStallUntilANewConnectionAnswers() = test { server ->
        // a part went into a stalled tunnel and its connection, which never answered, was closed after the answer timeout:
        // each new connection took a copy of the part behind the one before, ahead of everything written later (three
        // copies of a 32 kb part ahead of the main session's read in UploadPaceTest). the new ones take a ping until one
        // answers. here the first connection's bytes reach the server and nothing comes back on it; the others hold theirs
        server.rpc.on(SaveFilePart.CONSTRUCTOR_ID) {
            val w = TlWriter()
            w.writeBool(true)
            FakeAnswer.Raw(w.toByteArray())
        }
        val config = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100, maxReconnectDelayMillis = 800, fileSession = true)
        val clock = TestClock()
        val down = AtomicBoolean(false)
        val log = mutableListOf<String>()
        val (session, connections) = pathSession(server, config, clock, log, uplinkDown = down)
        withTimeout(5_000) { while (connections.isEmpty()) delay(20) }
        connections.single().silent.set(true)
        down.set(true)
        val part = async { session.invoke(SaveFilePart(1L, 0, ByteArray(32 * 1024))) }
        fun unanswered() = synchronized(log) { log.count { it.startsWith("nothing received") } }
        for (index in 0 until 3) {
            withTimeout(5_000) { while (connections.size < index + 1) delay(20) }
            delay(300)
            var waited = 0L
            while (unanswered() == index && waited <= 60_000) {
                clock.advance(1_000)
                waited += 1_000
                delay(100)
            }
            withTimeout(5_000) { while (connections.size < index + 2) delay(20) }
        }
        delay(300)
        down.set(false)
        connections.forEach { it.uplinkHeld.value = false }
        assertEquals(true, withTimeout(5_000) { part.await() })
        val lines = synchronized(log) { log.toList() }
        // the copy on the connection that answered got the answer telegram keeps for the msg_id
        assertEquals(1, server.executions[SaveFilePart.CONSTRUCTOR_ID], lines.toString())
        assertTrue(server.events.contains("duplicate request, cached answer"), server.events.toString())
        assertTrue(connections.first().written.get() > 32 * 1024)
        // the connections in between took the ping alone
        connections.drop(1).dropLast(1).forEach { assertTrue(it.written.get() < 4_096, "${it.written.get()} bytes written: $lines") }
        assertTrue(lines.any { it.startsWith("1 calls held since the stall go on connection") }, lines.toString())
        session.close()
    }

    @Test
    fun aPathThatNeverAnswersIsDialedAgainAfterAFixedSecondByTheMainSession() = test { server ->
        val config = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100, maxReconnectDelayMillis = 800)
        val (waits, timeouts) = neverAnswered(server, config)
        // the floor, 2 s more after each connection that got no answer, at most 16 s
        assertEquals(listOf(4_000L, 6_000L, 8_000L, 10_000L, 12_000L, 14_000L, 16_000L, 16_000L), timeouts)
        // the main session dials again after the fixed first step: a growing
        // wait left a tester's client waiting 16 to 36 s after the radio came back
        assertTrue(waits.all { waitMillis(it) == 100L }, waits.toString())
    }

    @Test
    fun aPathThatNeverAnswersMakesAFileSessionWaitLongerEachTime() = test { server ->
        val config = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100, maxReconnectDelayMillis = 800, fileSession = true)
        val (waits, _) = neverAnswered(server, config)
        // the backoff of a failed connect, 100 ms doubling to the 800 ms cap, each step past the first up to a quarter longer;
        // a dial every 100 ms (journal 0210's wait after a silent connection) kept all sessions of a dc dialing
        assertEquals("next connect in 100 ms", waits.first().substringBefore(","))
        listOf(200L, 400L, 800L, 800L, 800L).zip(waits.drop(1)).forEach { (step, line) -> assertTrue(waitMillis(line) in step..step + step / 4, waits.toString()) }
    }

    /** every connection connects, takes what is sent and never gets a byte back: the waits before each dial and the timeouts */
    private suspend fun CoroutineScope.neverAnswered(server: FakeTelegramServer, config: SessionConfig): Pair<List<String>, List<Long>> {
        val clock = TestClock()
        val connections = CopyOnWriteArrayList<SilenceableConnection>()
        val factory = ConnectionFactory { host, port ->
            SilenceableConnection(TcpConnection.factory().connect(host, port)).also {
                it.silent.set(true)
                connections += it
            }
        }
        val connect = suspend { MtProtoTransport.connect("127.0.0.1", server.port, TransportOptions(obfuscated = false), factory, random) }
        val log = mutableListOf<String>()
        val session = openSession(server, config, log = log, clock = clock) { connect }
        fun connected() = synchronized(log) { log.count { it.startsWith("connected (session") } }
        withTimeout(5_000) { while (connected() < 1) delay(20) }
        // it fails when the session closes at the end
        val call = async { runCatching { session.invoke(GetNearestDc) } }
        fun unanswered() = synchronized(log) { log.count { it.startsWith("nothing received") } }
        val timeouts = ArrayList<Long>()
        for (index in 0 until 8) {
            withTimeout(5_000) { while (connected() < index + 1) delay(20) }
            // a ping goes on the new connection; the call waits for it to answer
            delay(300)
            var waited = 0L
            while (unanswered() == index && waited <= 60_000) {
                clock.advance(1_000)
                waited += 1_000
                delay(100)
            }
            timeouts += waited
            withTimeout(5_000) { while (connections.size < index + 2) delay(20) }
        }
        assertTrue(call.isActive)
        session.close()
        return synchronized(log) { log.filter { it.startsWith("next connect in") } } to timeouts
    }

    private fun waitMillis(line: String): Long {
        val text = line.removePrefix("next connect in ").substringBefore(",")
        return if (text.endsWith(" ms")) text.removeSuffix(" ms").toLong() else text.removeSuffix(" s").toLong() * 1_000
    }

    /**
     * a connection through a vpn on a mobile network: a write returns at once and its bytes wait while [uplinkHeld], as in
     * the vpn's local tcp stack; what comes back reaches the reader [late] of [clock] time after the last write, or never
     * while [silent]
     */
    private class PathConnection(private val inner: Connection, private val clock: TestClock, held: Boolean) : Connection {
        val uplinkHeld = MutableStateFlow(held)
        val late = AtomicLong()
        val silent = AtomicBoolean(false)
        @Volatile var closed = false
        @Volatile private var answerAt = 0L
        val written = AtomicLong()
        private val delivered = AtomicLong()
        private val queue = Channel<ByteArray>(Channel.UNLIMITED)
        private val forwarder = CoroutineScope(Dispatchers.IO).launch {
            for (bytes in queue) {
                uplinkHeld.first { !it }
                try {
                    inner.write(bytes)
                } catch (_: Exception) {
                    break
                }
            }
        }

        override suspend fun write(bytes: ByteArray) {
            if (closed) throw TransportClosedException("closed")
            answerAt = clock.nowMillis() + late.get()
            written.addAndGet(bytes.size.toLong())
            queue.send(bytes)
        }

        override suspend fun readExactly(count: Int): ByteArray {
            while (true) {
                val bytes = inner.readExactly(count)
                if (late.get() > 0) clock.delayUntil(answerAt)
                if (silent.get()) continue
                delivered.addAndGet(count.toLong())
                return bytes
            }
        }

        override val bytesRead: Long get() = delivered.get()

        override fun close() {
            closed = true
            queue.close()
            forwarder.cancel()
            inner.close()
        }
    }

    private suspend fun pathSession(
        server: FakeTelegramServer,
        config: SessionConfig,
        clock: TestClock,
        log: MutableList<String>? = null,
        uplinkDown: AtomicBoolean = AtomicBoolean(false),
    ): Pair<MtProtoSession, CopyOnWriteArrayList<PathConnection>> {
        val connections = CopyOnWriteArrayList<PathConnection>()
        val factory = ConnectionFactory { host, port -> PathConnection(TcpConnection.factory().connect(host, port), clock, uplinkDown.get()).also { connections += it } }
        val connect = suspend { MtProtoTransport.connect("127.0.0.1", server.port, TransportOptions(obfuscated = false), factory, random) }
        return openSession(server, config, log = log, clock = clock) { connect } to connections
    }

    @Test
    fun checkConnectionReplacesAConnectionThatDiedWhileIdle() = test { server ->
        val config = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100)
        val clock = TestClock()
        val (session, connections) = silenceableSession(server, config, clock)
        assertEquals(server.dcId, session.invoke(GetNearestDc).thisDc)
        delay(200)
        connections.single().silent.set(true)
        // back in the foreground: the dead connection goes after the answer timeout, not the ping interval and its grace
        session.checkConnection()
        delay(300)
        clock.advance(config.answerTimeoutMillis)
        withTimeout(5_000) { while (connections.size < 2) delay(20) }
        assertEquals(server.dcId, withTimeout(5_000) { session.invoke(GetNearestDc) }.thisDc)
        session.close()
    }

    @Test
    fun aConnectionThatWorkedIsReplacedWithoutTheBackoff() = test { server ->
        // a backoff that a test would never wait out
        val config = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 60_000, maxReconnectDelayMillis = 60_000)
        val connects = AtomicInteger()
        val session = openSession(server, config) { connect -> { connects.incrementAndGet(); connect() } }
        assertEquals(server.dcId, session.invoke(GetNearestDc).thisDc)
        delay(1_100)
        server.dropConnections()
        assertEquals(server.dcId, withTimeout(5_000) { session.invoke(GetNearestDc) }.thisDc)
        assertEquals(2, connects.get())
        session.close()
    }

    @Test
    fun reconnectNowGivesUpAConnectUnderWay() = test { server ->
        val config = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100)
        val connects = AtomicInteger()
        val hanging = CompletableDeferred<Unit>()
        val session = openSession(server, config) { connect ->
            {
                // the second connect goes out on a network that went away: nothing ever answers it
                if (connects.incrementAndGet() == 2) {
                    hanging.complete(Unit)
                    awaitCancellation()
                }
                connect()
            }
        }
        assertEquals(server.dcId, session.invoke(GetNearestDc).thisDc)
        server.dropConnections()
        withTimeout(5_000) { hanging.await() }
        val call = async { session.invoke(GetNearestDc) }
        delay(300)
        assertTrue(call.isActive)
        session.reconnectNow()
        assertEquals(server.dcId, withTimeout(5_000) { call.await() }.thisDc)
        assertEquals(3, connects.get())
        session.close()
    }

    @Test
    fun closeFailsPendingCalls() = test { server ->
        server.behaviour.answerDelayMillis = 5_000
        val session = openSession(server)
        coroutineScope {
            val call = async { runCatching { session.invoke(GetNearestDc) } }
            delay(300)
            session.close()
            assertTrue(call.await().exceptionOrNull() is SessionClosedException)
        }
        assertEquals(SessionState.Closed, session.state.value)
    }

    @Test
    fun unknownAuthKeyIsFatal() = test { server ->
        val session = openSession(server)
        session.invoke(GetNearestDc)
        server.authKeys.clear()
        // subscribe before the call: the event flow has no replay
        val event = async(start = CoroutineStart.UNDISPATCHED) { session.sessionEvents.first() }
        val error = assertFailsWith<TransportErrorException> { session.invoke(GetNearestDc) }
        assertEquals(404, error.code)
        assertEquals(SessionEvent.AuthKeyInvalid, withTimeout(5_000) { event.await() })
    }

    @Test
    fun singleNotFoundStartsANewSession() = test { server ->
        val session = openSession(server, SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100))
        session.invoke(GetNearestDc)
        val event = async(start = CoroutineStart.UNDISPATCHED) { runCatching { withTimeout(3_000) { session.sessionEvents.first { it == SessionEvent.AuthKeyInvalid } } } }
        // -404 can also mean malformed fields: one alone does not prove the key lost
        repeat(2) {
            server.behaviour.notFoundOnce = true
            assertEquals(server.dcId, session.invoke(GetNearestDc).thisDc)
        }
        assertEquals(2, server.events.count { it == "transport error -404 once" })
        assertEquals(3, server.events.count { it == "new_session_created" }, "each -404 starts a new session")
        assertTrue(event.await().isFailure, "the key stays")
        session.close()
    }

    @Test
    fun resultMatchesTheServerObject() = test { server ->
        server.rpc.on(GetNearestDc.CONSTRUCTOR_ID) { FakeAnswer.Result(NearestDc("ZZ", 9, 8)) }
        val session = openSession(server)
        val result = session.invoke(GetNearestDc)
        assertEquals(NearestDc("ZZ", 9, 8), result)
        assertContentEquals("ZZ".toByteArray(), result.country.toByteArray())
        session.close()
    }

    @Test
    fun resultsAreLoggedByNameUnlessBodiesAreOn() = test { server ->
        // an invite link, an ip, a password hint or a message text in a result reached the shared log
        server.rpc.on(GetNearestDc.CONSTRUCTOR_ID) { FakeAnswer.Result(NearestDc("ZZ", 9, 8)) }
        val log = mutableListOf<String>()
        val session = openSession(server, log = log)
        session.invoke(GetNearestDc)
        assertEquals(listOf("<- result NearestDc"), synchronized(log) { log.filter { it.startsWith("<- result") } })
        session.close()
        val full = mutableListOf<String>()
        val verbose = openSession(server, SessionConfig(fetchFutureSalts = false, logRequestBodies = true), log = full)
        verbose.invoke(GetNearestDc)
        val line = synchronized(full) { full.single { it.startsWith("<- result") } }
        assertTrue(line.startsWith("<- result NearestDc(") && line.contains("country=ZZ"), line)
        verbose.close()
    }

    @Test
    fun resentFilePartsStayWithinTheContainerBudget() = test { server ->
        // without a quick ack nothing tells the client that the parts arrived
        server.behaviour.quickAcks = false
        val calls = AtomicInteger()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        // the first part reaches the server, which stops answering on that connection
        server.rpc.on(SaveFilePart.CONSTRUCTOR_ID) {
            if (calls.incrementAndGet() == 1) {
                entered.complete(Unit)
                release.await()
            }
            val w = TlWriter()
            w.writeBool(true)
            FakeAnswer.Raw(w.toByteArray())
        }
        val session = openSession(server)
        val parts = List(4) { part -> async { session.invoke(SaveFilePart(1L, part, ByteArray(512 * 1024))) } }
        withTimeout(5_000) { entered.await() }
        delay(300)
        // all four parts are re-sent with their msg_ids on the new connection
        session.reconnectNow()
        assertEquals(listOf(true, true, true, true), withTimeout(10_000) { parts.awaitAll() })
        assertTrue(server.largestMessageBytes.get() <= 1 shl 20, "largest message ${server.largestMessageBytes.get()} bytes")
        release.complete(Unit)
        session.close()
    }

    @Test
    fun aFileSessionSendsEachPartInAContainerOfItsOwn() = test { server ->
        server.rpc.on(SaveFilePart.CONSTRUCTOR_ID) {
            val w = TlWriter()
            w.writeBool(true)
            FakeAnswer.Raw(w.toByteArray())
        }
        val session = openSession(server, SessionConfig(fetchFutureSalts = false, maxContainerCallBytes = 64 * 1024))
        val parts = List(4) { part -> async { session.invoke(SaveFilePart(1L, part, ByteArray(128 * 1024))) } }
        assertEquals(List(4) { true }, withTimeout(10_000) { parts.awaitAll() })
        // a part's answer waits for no other part's bytes; the acks and the ping in front of the first one still go along
        assertTrue(server.largestMessageBytes.get() < 2 * 128 * 1024, "largest message ${server.largestMessageBytes.get()} bytes")
        // small calls still share their containers
        val small = List(10) { async { session.invoke(GetNearestDc) } }
        assertEquals(List(10) { server.dcId }, withTimeout(10_000) { small.awaitAll() }.map { it.thisDc })
        session.close()
    }

    @Test
    fun requestOverTheSizeLimitIsRefused() = test { server ->
        val session = openSession(server)
        val error = assertFailsWith<RequestTooLargeException> { session.invoke(SaveFilePart(1L, 0, ByteArray(1_100_000))) }
        assertTrue(error.size > error.limit)
        assertEquals(null, server.executions[SaveFilePart.CONSTRUCTOR_ID])
        assertEquals(server.dcId, session.invoke(GetNearestDc).thisDc)
        session.close()
    }

    @Test
    fun futureSaltsAreFetchedAgainAfterBadServerSalt() = test { server ->
        val session = openSession(server, SessionConfig(fetchFutureSalts = true))
        session.invoke(GetNearestDc)
        withTimeout(5_000) { while (server.events.count { it == "get_future_salts" } < 1) delay(20) }
        server.rotateSalts()
        assertEquals(server.dcId, session.invoke(GetNearestDc).thisDc)
        assertEquals(1, server.events.count { it == "bad_server_salt" })
        withTimeout(5_000) { while (server.events.count { it == "get_future_salts" } < 2) delay(20) }
        session.close()
    }

    @Test
    fun futureSaltsAreFetchedAgainWhenFewAreLeft() = test { server ->
        server.behaviour.futureSaltCount = 1
        val clock = TestClock()
        val session = openSession(server, SessionConfig(fetchFutureSalts = true), clock = clock)
        session.invoke(GetNearestDc)
        withTimeout(5_000) { while (server.events.count { it == "get_future_salts" } < 1) delay(20) }
        delay(500)
        assertEquals(1, server.events.count { it == "get_future_salts" }, "not again at once")
        clock.advance(61_000)
        withTimeout(5_000) { while (server.events.count { it == "get_future_salts" } < 2) delay(20) }
        session.close()
    }
}
