package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.api.LAYER
import cn.ellerotta.ktproto.api.functions.auth.SendCode
import cn.ellerotta.ktproto.api.functions.auth.SignIn
import cn.ellerotta.ktproto.api.functions.channels.GetChannels
import cn.ellerotta.ktproto.api.types.Channel
import cn.ellerotta.ktproto.api.types.ChatPhotoEmpty
import cn.ellerotta.ktproto.api.types.CodeSettings
import cn.ellerotta.ktproto.api.types.InputChannel
import cn.ellerotta.ktproto.api.types.Updates
import cn.ellerotta.ktproto.api.types.auth.SentCode
import cn.ellerotta.ktproto.api.types.messages.Chats
import cn.ellerotta.ktproto.session.MtProtoException
import cn.ellerotta.ktproto.session.SessionConfig
import cn.ellerotta.ktproto.testing.FakeAnswer
import cn.ellerotta.ktproto.testing.FakeCluster
import cn.ellerotta.ktproto.testing.FakeServerKey
import cn.ellerotta.ktproto.tl.TlObject
import cn.ellerotta.ktproto.tl.TlReader
import cn.ellerotta.ktproto.tl.TlWriter
import cn.ellerotta.ktproto.tl.toByteArray
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * an answer and an update with a constructor of an older layer (`channel` as layers 229 to 235 number it): telegram
 * sends them at times and asks for a new connection, initConnection again and `updates.getDifference`, see
 * https://core.telegram.org/api/invoking#layers
 */
class OlderLayerTest {
    private val logs = CopyOnWriteArrayList<String>()

    private val channel = Channel(id = 44, title = "ch", photo = ChatPhotoEmpty, date = 45)

    private class Harness(val cluster: FakeCluster, val client: TelegramClient) {
        fun initConnections() = cluster.servers.sumOf { s -> s.events.count { it.startsWith("initConnection") } }

        fun differences() = cluster.updates.differenceRequests.size

        suspend fun until(what: String, condition: () -> Boolean) {
            try {
                withTimeout(10_000) { while (!condition()) delay(10) }
            } catch (e: Exception) {
                throw AssertionError("$what never came:\n${logs()}", e)
            }
        }

        var logs: () -> String = { "" }
    }

    // channel#7ad15240 replaced by channel#d49f34c6, its number before layer 236 with the same fields but two `true` flags
    private fun olderLayer(value: TlObject): ByteArray {
        val bytes = value.toByteArray()
        val reader = TlReader(bytes)
        while (reader.remaining >= 4) {
            val at = reader.position
            if (reader.readInt() == Channel.CONSTRUCTOR_ID) TlWriter().apply { writeInt(CHANNEL_229) }.toByteArray().copyInto(bytes, at)
        }
        return bytes
    }

    private class Raw(private val bytes: ByteArray) : TlObject {
        override val constructorId: Int get() = TlReader(bytes).readInt()

        override fun serializeBare(writer: TlWriter) = writer.writeRaw(bytes, 4)
    }

    private fun test(block: suspend CoroutineScope.(Harness) -> Unit) = runBlocking {
        FakeCluster().use { cluster ->
            withTimeout(60_000) {
                val client = TelegramClient(
                    ClientConfig(
                        apiId = 12345,
                        apiHash = "hash",
                        testMode = true,
                        dcs = cluster.servers.map { it.address },
                        serverKeys = listOf(FakeServerKey.shared.publicKey),
                        storage = InMemorySessionStorage(),
                        session = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100),
                        logger = { logs.add(it) },
                    ),
                )
                client.connect()
                val sent = client.invoke(SendCode("9996621234", client.config.apiId, client.config.apiHash, CodeSettings())) as SentCode
                client.invoke(SignIn(phoneNumber = "9996621234", phoneCodeHash = sent.phoneCodeHash, phoneCode = "22222"))
                val manager = UpdatesManager(client, InMemoryUpdateStateStorage(), gapTimeoutMillis = 300)
                val collector: Job = launch { manager.events.collect { } }
                manager.start()
                withTimeout(10_000) { manager.state.first { it != null } }
                val harness = Harness(cluster, client).apply { logs = { this@OlderLayerTest.logs.joinToString("\n") } }
                block(harness)
                manager.close()
                collector.cancel()
                client.close()
            }
        }
    }

    // channels.getChannels answers in layer 229 to a call that does not name the layer, in 236 to one in invokeWithLayer
    private fun Harness.answerInOlderLayerWhenBare(layers: MutableList<Int?>) {
        val chats = Chats(listOf(channel))
        cluster.servers.forEach { server ->
            server.rpc.on(GetChannels.CONSTRUCTOR_ID) {
                layers += layer
                FakeAnswer.Raw(if (layer == null) olderLayer(chats) else chats.toByteArray())
            }
        }
    }

    @Test
    fun anAnswerOfAnOlderLayerIsAskedForAgainAfterInitConnectionOnANewConnection() = test { h ->
        val layers = CopyOnWriteArrayList<Int?>()
        h.answerInOlderLayerWhenBare(layers)
        val inits = h.initConnections()
        val accepted = h.cluster.servers.sumOf { it.acceptTimes.size }
        val differences = h.differences()

        assertEquals(Chats(listOf(channel)), h.client.invoke(GetChannels(listOf(InputChannel(44, 0)))))
        // bare first, then once more inside invokeWithLayer(236, initConnection(...)) on a new connection
        assertEquals(listOf(null, LAYER), layers)
        assertEquals(inits + 1, h.initConnections())
        assertTrue(h.cluster.servers.sumOf { it.acceptTimes.size } > accepted, "no new connection")
        h.until("updates.getDifference") { h.differences() > differences }
        assertTrue(logs.any { "0xd49f34c6 in the answer to" in it && "older layer" in it }, h.logs())
    }

    @Test
    fun anUpdateOfAnOlderLayerMakesANewConnectionWithInitConnectionAndACatchUp() = test { h ->
        val inits = h.initConnections()
        val differences = h.differences()
        val batch = Updates(emptyList(), emptyList(), listOf(channel), 1_700_000_000, 0)
        h.cluster.servers.forEach { it.push(Raw(olderLayer(batch))) }
        h.until("initConnection on a new connection") { h.initConnections() > inits }
        h.until("updates.getDifference") { h.differences() > differences }
        assertTrue(logs.any { "0xd49f34c6 in an update" in it && "older layer" in it }, h.logs())
    }

    @Test
    fun aSecondAnswerOfAnOlderLayerWithinTheIntervalFailsWithoutAnotherReconnect() = test { h ->
        val layers = CopyOnWriteArrayList<Int?>()
        h.answerInOlderLayerWhenBare(layers)
        val inits = h.initConnections()
        h.client.invoke(GetChannels(listOf(InputChannel(44, 0))))
        // the layer is saved with the key again, yet the next bare call gets layer 229 once more
        val e = assertFailsWith<MtProtoException> { h.client.invoke(GetChannels(listOf(InputChannel(44, 0)))) }
        assertTrue("0xd49f34c6" in e.message.orEmpty(), e.message)
        assertEquals(listOf(null, LAYER, null), layers)
        assertEquals(inits + 1, h.initConnections(), "one reconnect per key in ten minutes")
        assertTrue(logs.any { "again within 10 min" in it }, h.logs())
    }

    private companion object {
        const val CHANNEL_229 = 0xd49f34c6.toInt()
    }
}
