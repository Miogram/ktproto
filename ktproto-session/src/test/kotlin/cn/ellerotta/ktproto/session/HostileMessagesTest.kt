package cn.ellerotta.ktproto.session

import cn.ellerotta.ktproto.api.functions.help.GetNearestDc
import cn.ellerotta.ktproto.api.types.NearestDc
import cn.ellerotta.ktproto.api.types.UpdatesTooLong
import cn.ellerotta.ktproto.crypto.SecureRandomSource
import cn.ellerotta.ktproto.mtproto.types.FutureSalt
import cn.ellerotta.ktproto.mtproto.types.FutureSalts
import cn.ellerotta.ktproto.mtproto.types.Pong
import cn.ellerotta.ktproto.testing.FakeAnswer
import cn.ellerotta.ktproto.testing.FakeTelegramServer
import cn.ellerotta.ktproto.tl.TlReader
import cn.ellerotta.ktproto.tl.TlWriter
import cn.ellerotta.ktproto.tl.gzipPacked
import cn.ellerotta.ktproto.tl.toByteArray
import cn.ellerotta.ktproto.transport.MtProtoTransport
import cn.ellerotta.ktproto.transport.TcpConnection
import cn.ellerotta.ktproto.transport.TransportOptions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/** messages a server holding the key could send to break the client: discarded, the session goes on */
class HostileMessagesTest {
    private val random = SecureRandomSource()

    private data class Opened(val session: MtProtoSession, val log: List<String>, val pushes: List<ByteArray>, val receiver: Job) {
        fun close() {
            receiver.cancel()
            session.close()
        }
    }

    private suspend fun CoroutineScope.open(server: FakeTelegramServer, ids: MessageIdGenerator = MessageIdGenerator()): Opened {
        val connect = suspend { MtProtoTransport.connect("127.0.0.1", server.port, TransportOptions(), TcpConnection.factory(), random) }
        val handshake = connect()
        val key = try {
            AuthKeyExchange(handshake, listOf(server.publicKey), server.address.handshakeDcId, random, ids).run()
        } finally {
            handshake.close()
        }
        val log = CopyOnWriteArrayList<String>()
        val session = MtProtoSession(key.authKey, key.serverSalt, ids, random, connect, SessionConfig(fetchFutureSalts = false), { log += it })
        session.start()
        val pushes = CopyOnWriteArrayList<ByteArray>()
        val receiver = launch(start = CoroutineStart.UNDISPATCHED) { session.unhandled.collect { pushes += it } }
        session.invoke(GetNearestDc)
        return Opened(session, log, pushes, receiver)
    }

    private fun test(block: suspend CoroutineScope.(FakeTelegramServer) -> Unit) = runBlocking {
        FakeTelegramServer().use { server -> withTimeout(60_000) { block(server) } }
    }

    /** an odd server msg_id of now, unique within the test */
    private var counter = 0L

    private fun serverId(offsetSeconds: Long = 0): Long {
        val seconds = System.currentTimeMillis() / 1000 + offsetSeconds
        counter += 4
        return (seconds shl 32) or (counter + 1)
    }

    /** [levels] containers, each holding the next one as its only message, around [inner] */
    private fun nestedContainers(levels: Int, inner: ByteArray): ByteArray {
        val w = TlWriter(levels * 24 + inner.size)
        for (level in 0 until levels) {
            w.writeInt(MSG_CONTAINER)
            w.writeInt(1)
            w.writeLong(serverId())
            w.writeInt(1)
            w.writeInt((levels - 1 - level) * 24 + inner.size)
        }
        w.writeRaw(inner)
        return w.toByteArray()
    }

    private suspend fun waitFor(pushes: List<ByteArray>, count: Int) {
        withTimeout(10_000) { while (pushes.size < count) delay(20) }
        delay(300)
    }

    @Test
    fun deeplyNestedContainersAreDiscarded() = test { server ->
        val opened = open(server)
        val (session, log, pushes) = opened
        val update = UpdatesTooLong.toByteArray()
        // 100000 levels, 2.4 mb: the recursion used to overflow the actor's stack and end the session
        server.pushRaw(nestedContainers(100_000, update))
        server.pushRaw(nestedContainers(2, update))
        server.pushRaw(nestedContainers(1, update))
        waitFor(pushes, 1)
        assertEquals(1, pushes.size, "only the update in a single container arrives")
        assertEquals(2, log.count { it.contains("msg_container inside a container") }, log.toString())
        assertEquals(server.dcId, session.invoke(GetNearestDc).thisDc)
        opened.close()
    }

    @Test
    fun gzipInsideGzipIsDiscarded() = test { server ->
        val opened = open(server)
        val (session, log, pushes) = opened
        val update = UpdatesTooLong.toByteArray()
        server.pushRaw(gzipPacked(gzipPacked(update)))
        server.pushRaw(gzipPacked(update))
        waitFor(pushes, 1)
        assertEquals(1, pushes.size)
        assertEquals(UpdatesTooLong.CONSTRUCTOR_ID, TlReader(pushes.single()).readInt())
        assertTrue(log.any { it.contains("gzip_packed inside gzip_packed") }, log.toString())
        // a container in gzip and gzip in a container stay fine
        server.pushRaw(gzipPacked(nestedContainers(1, update)))
        server.pushRaw(nestedContainers(1, gzipPacked(update)))
        waitFor(pushes, 3)
        assertEquals(3, pushes.size)
        assertEquals(server.dcId, session.invoke(GetNearestDc).thisDc)
        opened.close()
    }

    @Test
    fun aPongOrFutureSaltsNamingACallOfAnotherTypeLeaveItPending() = test { server ->
        val opened = open(server)
        val (session, log) = opened
        // both name the msg_id of help.getNearestDc before its result comes
        server.rpc.on(GetNearestDc.CONSTRUCTOR_ID) {
            server.pushService(Pong(msgId = messageId, pingId = 1))
            server.pushService(FutureSalts(reqMsgId = messageId, now = 0, salts = listOf(FutureSalt(0, Int.MAX_VALUE, 42))))
            delay(300)
            FakeAnswer.Result(NearestDc("ZZ", server.dcId, server.dcId))
        }
        // the pong used to complete the call, and the caller got a ClassCastException
        val nearest: NearestDc = session.invoke(GetNearestDc)
        assertEquals("ZZ", nearest.country)
        assertTrue(log.any { it == "<- pong for GetNearestDc of another type, ignored" }, log.toString())
        assertTrue(log.any { it == "<- future_salts for GetNearestDc of another type, ignored" }, log.toString())
        assertTrue(log.none { it.startsWith("stored") }, "salts that answer nothing are not taken: $log")
        opened.close()
    }

    @Test
    fun aMessageOlderThan300SecondsIsIgnored() = test { server ->
        val opened = open(server)
        val (session, log, pushes) = opened
        val update = UpdatesTooLong.toByteArray()
        server.pushRaw(update, serverId(-400), contentRelated = true)
        server.pushRaw(update, serverId(-200), contentRelated = true)
        waitFor(pushes, 1)
        assertEquals(1, pushes.size, "only the message within 300 s arrives")
        assertTrue(log.any { it.startsWith("ignoring message") && it.contains("older than 300 s, 0 clock notices") }, log.toString())
        assertEquals(server.dcId, session.invoke(GetNearestDc).thisDc)
        opened.close()
    }

    @Test
    fun aMessageFromTheFutureMovesTheClockForwardOnce() = test { server ->
        val ids = MessageIdGenerator()
        val opened = open(server, ids)
        val (session, _, pushes) = opened
        val future = serverId(120)
        server.pushRaw(UpdatesTooLong.toByteArray(), future, contentRelated = true)
        server.pushRaw(UpdatesTooLong.toByteArray(), future, contentRelated = true)
        waitFor(pushes, 1)
        assertEquals(1, pushes.size, "the replay with the same future msg_id is dropped")
        // the client's ids follow the server two minutes ahead: the server refuses them with
        // bad_msg_notification 17 and the clock goes back with it, the call still gets its answer
        assertEquals(server.dcId, session.invoke(GetNearestDc).thisDc)
        assertTrue(server.events.contains("bad_msg_notification 17"), server.events.toString())
        assertTrue(abs(ids.timeOffsetMillis) < 30_000, "offset ${ids.timeOffsetMillis}")
        opened.close()
    }

    @Test
    fun aBadMsgNotificationSyncsAClockTheWindowRefuses() = test { server ->
        val skew = AtomicLong()
        val ids = MessageIdGenerator { System.currentTimeMillis() + skew.get() }
        val opened = open(server, ids)
        val (session, log, pushes) = opened
        // the device clock jumps 10 minutes ahead after the key exchange: server messages look 600 s old
        skew.set(600_000)
        server.pushRaw(UpdatesTooLong.toByteArray(), contentRelated = true)
        delay(500)
        assertEquals(0, pushes.size)
        // the call's msg_id gets bad_msg_notification 17, taken although it looks old too
        assertEquals(server.dcId, session.invoke(GetNearestDc).thisDc)
        assertTrue(server.events.contains("bad_msg_notification 17"), server.events.toString())
        assertTrue(log.any { it.contains("older than 300 s, 1 clock notices") }, log.toString())
        assertTrue(abs(ids.timeOffsetMillis + 600_000) < 30_000, "offset ${ids.timeOffsetMillis}")
        opened.close()
    }

    private companion object {
        const val MSG_CONTAINER = 0x73f1f8dc
    }
}
