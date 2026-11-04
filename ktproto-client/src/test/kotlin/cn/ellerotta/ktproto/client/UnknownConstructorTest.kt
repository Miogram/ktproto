package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.api.functions.auth.SendCode
import cn.ellerotta.ktproto.api.functions.auth.SignIn
import cn.ellerotta.ktproto.api.functions.messages.GetHistory
import cn.ellerotta.ktproto.api.types.CodeSettings
import cn.ellerotta.ktproto.api.types.InputPeerUser
import cn.ellerotta.ktproto.api.types.Message
import cn.ellerotta.ktproto.api.types.MessageMediaContact
import cn.ellerotta.ktproto.api.types.PeerUser
import cn.ellerotta.ktproto.api.types.TypeMessage
import cn.ellerotta.ktproto.api.types.TypeUpdate
import cn.ellerotta.ktproto.api.types.UpdateMessageID
import cn.ellerotta.ktproto.api.types.UpdateNewMessage
import cn.ellerotta.ktproto.api.types.Updates
import cn.ellerotta.ktproto.api.types.UserEmpty
import cn.ellerotta.ktproto.api.types.auth.SentCode
import cn.ellerotta.ktproto.api.types.messages.Messages
import cn.ellerotta.ktproto.session.SessionConfig
import cn.ellerotta.ktproto.testing.FakeAnswer
import cn.ellerotta.ktproto.testing.FakeCluster
import cn.ellerotta.ktproto.testing.FakeServerKey
import cn.ellerotta.ktproto.tl.TlObject
import cn.ellerotta.ktproto.tl.TlReader
import cn.ellerotta.ktproto.tl.TlWriter
import cn.ellerotta.ktproto.tl.toByteArray
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** a history page and an update batch of a newer layer, through the session */
class UnknownConstructorTest {
    private val logs = CopyOnWriteArrayList<String>()

    private fun config(cluster: FakeCluster) = ClientConfig(
        apiId = 12345,
        apiHash = "hash",
        testMode = true,
        dcs = cluster.servers.map { it.address },
        serverKeys = listOf(FakeServerKey.shared.publicKey),
        storage = InMemorySessionStorage(),
        session = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100),
        logger = { logs.add(it) },
    )

    private fun message(id: Int, media: MessageMediaContact? = null) =
        Message(id = id, peerId = PeerUser(501), date = 1_700_000_000 + id, message = "text $id", media = media)

    private val contact = MessageMediaContact("+0", "a", "b", "", 7L)

    // the media constructor replaced by one this schema does not know
    private fun newerLayer(value: TlObject): ByteArray {
        val bytes = value.toByteArray()
        val reader = TlReader(bytes)
        while (reader.remaining >= 4) {
            val at = reader.position
            if (reader.readInt() == MessageMediaContact.CONSTRUCTOR_ID) TlWriter().apply { writeInt(UNKNOWN) }.toByteArray().copyInto(bytes, at)
        }
        return bytes
    }

    private class Raw(private val bytes: ByteArray) : TlObject {
        override val constructorId: Int get() = TlReader(bytes).readInt()

        override fun serializeBare(writer: TlWriter) = writer.writeRaw(bytes, 4)
    }

    @Test
    fun theRestOfAPageAndOfAnUpdateBatchArrives() = runBlocking {
        FakeCluster().use { cluster ->
            withTimeout(60_000) {
                val client = TelegramClient(config(cluster))
                client.connect()
                val sent = client.invoke(SendCode("9996621234", client.config.apiId, client.config.apiHash, CodeSettings())) as SentCode
                client.invoke(SignIn(phoneNumber = "9996621234", phoneCodeHash = sent.phoneCodeHash, phoneCode = "22222"))
                val page = Messages(listOf(message(1), message(2, contact), message(3)), emptyList(), emptyList(), listOf(UserEmpty(501)))
                cluster.servers.forEach { server -> server.rpc.on(GetHistory.CONSTRUCTOR_ID) { FakeAnswer.Raw(newerLayer(page)) } }

                val history = client.invoke(GetHistory(InputPeerUser(501, 0), 0, 0, 0, 10, 0, 0, 0)) as Messages
                assertEquals(listOf(page.messages[0], page.messages[2]), history.messages.filterIsInstance<Message>())
                assertEquals(2, assertIs<TypeMessage.Undecodable>(history.messages[1]).id)
                assertTrue(logs.any { "with the unknown constructor 0xbadc0de" in it }, "the session names the constructor")

                val update = async(start = CoroutineStart.UNDISPATCHED) { client.updates().first() }
                val batch = Updates(listOf(UpdateNewMessage(message(4, contact), 1, 1), UpdateMessageID(5, 55L)), emptyList(), emptyList(), 1_700_000_000, 0)
                cluster.servers.forEach { it.push(Raw(newerLayer(batch))) }
                val updates = update.await() as Updates
                assertIs<TypeUpdate.Undecodable>(updates.updates[0])
                assertEquals(batch.updates[1], updates.updates[1])
                client.close()
            }
        }
    }

    private companion object {
        const val UNKNOWN = 0x0badc0de
    }
}
