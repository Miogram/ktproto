package cn.ellerotta.ktproto.client.secret

import cn.ellerotta.ktproto.api.types.EncryptedFile
import cn.ellerotta.ktproto.api.types.InputUser
import cn.ellerotta.ktproto.client.UploadSource
import cn.ellerotta.ktproto.secret.types.DecryptedMessageActionSetMessageTTL
import cn.ellerotta.ktproto.secret.types.DecryptedMessageMediaDocument
import cn.ellerotta.ktproto.secret.types.MessageEntityItalic
import cn.ellerotta.ktproto.testing.FakeCluster
import cn.ellerotta.ktproto.testing.FakeSecretPeer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** one client against the simulated other side of the fake server, as an app's tests would run it */
class FakeSecretPeerTest {
    private val peerId = 9_000L

    private fun oneClient(block: suspend CoroutineScope.(FakeCluster, Side, FakeSecretPeer) -> Unit) = runBlocking {
        FakeCluster().use { cluster ->
            withTimeout(90_000) {
                val alice = side(cluster, "22234")
                block(cluster, alice, cluster.secretChats.peer(peerId))
                delay(50)
                alice.stop()
                alice.client.close()
            }
        }
    }

    /** a ready chat the peer asked for */
    private suspend fun fromPeer(alice: Side, peer: FakeSecretPeer): Int {
        val id = peer.requestChat(alice.userId)
        alice.await<SecretChatEvent.ChatChanged> { it.chat.id == id && it.chat.state == SecretChatState.Requested }
        alice.chats.accept(id)
        peer.awaitReady(id)
        withTimeout(10_000) { while (alice.chats.chat(id)!!.peerLayer != 144 || peer.peerLayer(id) != 144) delay(10) }
        return id
    }

    @Test
    fun thePeerAsksAndTheClientAccepts() = oneClient { _, alice, peer ->
        val id = fromPeer(alice, peer)
        val chat = alice.chats.chat(id)!!
        assertEquals(peerId, chat.peerUserId)
        assertEquals(peer.keyFingerprint(id), chat.keyFingerprint)
        peer.sendText(id, "hello from the fake", listOf(MessageEntityItalic(0, 5)))
        val received = alice.await<SecretChatEvent.NewMessage>()
        assertEquals("hello from the fake", received.message.message)
        assertEquals(listOf(MessageEntityItalic(0, 5)), received.message.entities)
        alice.chats.sendText(id, "hello peer", replyToRandomId = received.randomId)
        val answer = peer.next()
        assertEquals("hello peer", answer.text)
        assertEquals(received.randomId, (answer.message as cn.ellerotta.ktproto.secret.types.DecryptedMessage).replyToRandomId)
    }

    @Test
    fun aMessageGoesOutUnderTheRandomIdTheAppPicked() = oneClient { _, alice, peer ->
        val id = fromPeer(alice, peer)
        val sent = alice.chats.sendText(id, "picked", randomId = 4_242L)
        assertEquals(4_242L, sent.randomId)
        val answer = peer.next()
        assertEquals("picked", answer.text)
        assertEquals(4_242L, (answer.message as cn.ellerotta.ktproto.secret.types.DecryptedMessage).randomId)
    }

    @Test
    fun theClientAsksAndThePeerAcceptsOrDeclines() = oneClient { _, alice, peer ->
        val first = alice.chats.request(InputUser(peerId, 0))
        assertEquals(first.id, peer.awaitRequest())
        peer.accept(first.id)
        alice.awaitState(first.id, SecretChatState.Ready)
        alice.chats.sendText(first.id, "thanks")
        assertEquals("thanks", peer.next().text)
        assertEquals(alice.chats.chat(first.id)!!.keyFingerprint, peer.keyFingerprint(first.id))

        val second = alice.chats.request(InputUser(peerId, 0))
        peer.decline(peer.awaitRequest())
        alice.await<SecretChatEvent.ChatDiscarded> { it.chatId == second.id }
        assertEquals(SecretChatState.Discarded, alice.chats.chat(second.id)!!.state)
    }

    @Test
    fun filesAndServiceActionsGoBothWays() = oneClient { _, alice, peer ->
        val id = fromPeer(alice, peer)
        val bytes = Random(5).nextBytes(70_001)
        peer.sendFile(id, bytes, { key, iv, size -> DecryptedMessageMediaDocument(ByteArray(0), 0, 0, "image/png", size, key, iv, emptyList(), "") })
        val received = alice.await<SecretChatEvent.NewMessage>()
        val key = received.message.media!!.secretFileKey()!!
        assertContentEquals(bytes, alice.client.downloadSecretFile(received.file as EncryptedFile, key).toList().fold(ByteArray(0)) { acc, part -> acc + part.bytes })

        val mine = Random(6).nextBytes(40_000)
        alice.chats.sendFile(id, UploadSource.of(mine), { k -> DecryptedMessageMediaDocument(ByteArray(0), 0, 0, "audio/ogg", k.size, k.key, k.iv, emptyList(), "voice") })
        val got = peer.next { it.text == "" }
        val media = assertIs<DecryptedMessageMediaDocument>((got.message as cn.ellerotta.ktproto.secret.types.DecryptedMessage).media)
        assertContentEquals(mine, peer.downloadFile(got.file as EncryptedFile, media.key, media.iv, media.size))

        peer.sendAction(id, DecryptedMessageActionSetMessageTTL(5))
        assertEquals(5, alice.await<SecretChatEvent.TtlChanged>().ttlSeconds)
        peer.setTyping(id)
        alice.await<SecretChatEvent.Typing>()
        peer.readHistory(id, 1234)
        assertEquals(1234, alice.await<SecretChatEvent.HistoryRead>().maxDate)
        alice.chats.markRead(id, listOf(got.randomId))
        assertTrue(peer.next { it.action != null && it.action !is cn.ellerotta.ktproto.secret.types.DecryptedMessageActionNotifyLayer }.action is cn.ellerotta.ktproto.secret.types.DecryptedMessageActionReadMessages)
        alice.chats.setTyping(id, true)
        withTimeout(10_000) { while (peer.updates.isEmpty()) delay(10) }
    }

    @Test
    fun thePeerRekeysAndFollowsTheClientsRekeying() = oneClient { _, alice, peer ->
        val id = fromPeer(alice, peer)
        val original = alice.chats.chat(id)!!.keyFingerprint
        peer.rekey(id)
        withTimeout(20_000) { while (alice.chats.chat(id)!!.keyFingerprint == original) delay(10) }
        // the peer switches after its commit: it uses the new key at once
        assertEquals(alice.chats.chat(id)!!.keyFingerprint, peer.keyFingerprint(id))
        peer.sendText(id, "new key")
        assertEquals(listOf("new key"), alice.texts(1))

        val second = alice.chats.chat(id)!!.keyFingerprint
        alice.chats.rekey(id)
        withTimeout(20_000) { while (alice.chats.chat(id)!!.keyFingerprint == second || peer.keyFingerprint(id) != alice.chats.chat(id)!!.keyFingerprint) delay(10) }
        assertNotEquals(second, peer.keyFingerprint(id))
        alice.chats.sendText(id, "newer key")
        assertEquals("newer key", peer.next().text)
        peer.sendText(id, "both ways")
        assertEquals(listOf("both ways"), alice.texts(1))
    }
}
