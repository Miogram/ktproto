package cn.ellerotta.ktproto.client.secret

import cn.ellerotta.ktproto.api.types.InputUser
import cn.ellerotta.ktproto.crypto.DhChecks
import cn.ellerotta.ktproto.crypto.SecurityCheckException
import cn.ellerotta.ktproto.crypto.toFixedBytes
import cn.ellerotta.ktproto.secret.types.DecryptedMessage
import cn.ellerotta.ktproto.secret.types.DecryptedMessage17
import cn.ellerotta.ktproto.secret.types.DecryptedMessage45
import cn.ellerotta.ktproto.secret.types.DecryptedMessage8
import cn.ellerotta.ktproto.secret.types.DecryptedMessageActionNoop
import cn.ellerotta.ktproto.secret.types.DecryptedMessageActionTyping
import cn.ellerotta.ktproto.secret.types.DecryptedMessageMediaDocument
import cn.ellerotta.ktproto.secret.types.DecryptedMessageMediaDocument45
import cn.ellerotta.ktproto.secret.types.DecryptedMessageMediaEmpty
import cn.ellerotta.ktproto.secret.types.DecryptedMessageMediaGeoPoint
import cn.ellerotta.ktproto.secret.types.DecryptedMessageService
import cn.ellerotta.ktproto.secret.types.DecryptedMessageService8
import cn.ellerotta.ktproto.secret.types.MessageEntityBold
import cn.ellerotta.ktproto.secret.types.MessageEntityCustomEmoji
import cn.ellerotta.ktproto.secret.types.MessageEntitySpoiler
import cn.ellerotta.ktproto.secret.types.MessageEntityStrike
import cn.ellerotta.ktproto.secret.types.SendMessageRecordAudioAction
import cn.ellerotta.ktproto.testing.FakeCluster
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.math.BigInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** what older layers and odd servers bring */
class SecretChatsEdgeTest {
    @Test
    fun olderMessageConstructorsBecomeTheNewestOne() {
        val geo = DecryptedMessageMediaGeoPoint(1.0, 2.0)
        val from45 = SecretChats.normalized(DecryptedMessage45(randomId = 1, ttl = 5, message = "a", media = geo, entities = listOf(MessageEntityBold(0, 1)), replyToRandomId = 9))!!
        assertEquals(DecryptedMessage(randomId = 1, ttl = 5, message = "a", media = geo, entities = listOf(MessageEntityBold(0, 1)), replyToRandomId = 9), from45)
        assertNull(SecretChats.normalized(DecryptedMessage17(2, 0, "b", DecryptedMessageMediaEmpty))!!.media)
        assertEquals(geo, SecretChats.normalized(DecryptedMessage17(2, 0, "b", geo))!!.media)
        assertEquals("c", SecretChats.normalized(DecryptedMessage8(3, ByteArray(15), "c", DecryptedMessageMediaEmpty))!!.message)
        assertNull(SecretChats.normalized(DecryptedMessageService(4, DecryptedMessageActionNoop)))
        assertNull(SecretChats.normalized(DecryptedMessageService8(5, ByteArray(15), DecryptedMessageActionNoop)))
        assertEquals(5, SecretChats.randomIdOf(DecryptedMessageService8(5, ByteArray(15), DecryptedMessageActionNoop)))
    }

    @Test
    fun mediaAndEntitiesFollowThePeersLayer() {
        val document = DecryptedMessageMediaDocument(ByteArray(0), 0, 0, "a/b", 100, ByteArray(32), ByteArray(32), emptyList(), "")
        assertEquals(document, SecretChats.forLayer(document, 144))
        val old = assertIs<DecryptedMessageMediaDocument45>(SecretChats.forLayer(document, 73))
        assertEquals(100, old.size)
        val huge = DecryptedMessageMediaDocument(ByteArray(0), 0, 0, "a/b", 3L shl 30, ByteArray(32), ByteArray(32), emptyList(), "")
        assertFailsWith<IllegalArgumentException> { SecretChats.forLayer(huge, 101) }
        assertTrue(SecretChats.supported(MessageEntitySpoiler(0, 1), 144))
        assertTrue(!SecretChats.supported(MessageEntityCustomEmoji(0, 1, 5), 143))
        assertTrue(!SecretChats.supported(MessageEntityStrike(0, 1), 100))
        assertTrue(SecretChats.supported(MessageEntityStrike(0, 1), 101))
        assertTrue(SecretChats.supported(MessageEntityBold(0, 1), 73))
    }

    @Test
    fun aServerPrimeThatFailsTheChecksStopsTheRequest() = runBlocking {
        FakeCluster().use { cluster ->
            withTimeout(60_000) {
                val alice = side(cluster, "22234")
                // even, so not a prime; keeps p mod 3 = 2 for g = 3
                cluster.secretChats.dhPrimeOverride = DhChecks.KNOWN_SAFE_PRIME.add(BigInteger.valueOf(3)).toFixedBytes(256)
                assertFailsWith<SecurityCheckException> { alice.chats.request(InputUser(9000, 0)) }
                assertTrue(alice.chats.chats.value.isEmpty())
                alice.stop()
                alice.client.close()
            }
        }
    }

    @Test
    fun anUnreadableStoredChatIsSkipped() = runBlocking {
        FakeCluster().use { cluster ->
            withTimeout(60_000) {
                val storage = InMemorySecretChatStorage()
                storage.save(5, byteArrayOf(9, 9, 9, 9))
                val alice = side(cluster, "22234", storage)
                assertTrue(alice.chats.chats.value.isEmpty())
                assertFailsWith<IllegalStateException> { alice.chats.start() }
                alice.stop()
                alice.client.close()
            }
        }
    }

    @Test
    fun typingActionsAndMessagesAfterTheEndReachTheRightPlace() = runBlocking {
        FakeCluster().use { cluster ->
            withTimeout(60_000) {
                val alice = side(cluster, "22234")
                val peer = cluster.secretChats.peer(9000)
                val id = peer.requestChat(alice.userId)
                alice.await<SecretChatEvent.ChatChanged> { it.chat.state == SecretChatState.Requested }
                alice.chats.accept(id)
                peer.awaitReady(id)
                peer.sendAction(id, DecryptedMessageActionTyping(SendMessageRecordAudioAction))
                assertEquals(SendMessageRecordAudioAction, alice.await<SecretChatEvent.Typing>().action)
                val last = cluster.secretChats.relayed.last { it.fromUserId == 9000L }
                alice.chats.discard(id)
                withTimeout(10_000) { while (!peer.isDiscarded(id)) delay(10) }
                // a message relayed again after the end is dropped, the chat stays discarded
                cluster.secretChats.relayAgain(last)
                assertTrue(alice.drain().none { it is SecretChatEvent.NewMessage || it is SecretChatEvent.Typing })
                assertEquals(SecretChatState.Discarded, alice.chats.chat(id)!!.state)
                assertFailsWith<IllegalStateException> { alice.chats.sendText(id, "closed") }
                alice.stop()
                alice.client.close()
            }
        }
    }
}
