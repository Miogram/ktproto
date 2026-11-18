package cn.ellerotta.ktproto.client.secret

import cn.ellerotta.ktproto.api.types.EncryptedChat
import cn.ellerotta.ktproto.api.types.EncryptedMessage
import cn.ellerotta.ktproto.api.types.EncryptedMessageService
import cn.ellerotta.ktproto.api.types.InputUser
import cn.ellerotta.ktproto.api.types.TypeUpdate
import cn.ellerotta.ktproto.api.types.UpdateEncryption
import cn.ellerotta.ktproto.api.types.UpdateNewEncryptedMessage
import cn.ellerotta.ktproto.client.UpdateEvent
import cn.ellerotta.ktproto.testing.FakeSecretPeer
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * in a difference the encrypted messages come before the `updateEncryption` that makes their chat
 * ready: they wait for it instead of being dropped (security review of 18 november 2026, L3)
 */
class SecretEarlyMessagesTest {
    /** the updates of a chat alice asked for: the peer's messages after its acceptance, then that acceptance */
    private class Early(val chatId: Int, val messages: List<TypeUpdate>, val encryption: UpdateEncryption)

    /**
     * alice asks with [chats], which follows no updates; the peer accepts and writes "early". her
     * updates manager saw everything, so the updates are given back in the order of a difference
     */
    private suspend fun early(alice: Side, peer: FakeSecretPeer, chats: SecretChats): Early = coroutineScope {
        val seen = CopyOnWriteArrayList<TypeUpdate>()
        val collecting = launch(start = CoroutineStart.UNDISPATCHED) { alice.manager.events.collect { if (it is UpdateEvent.Batch) seen += it.updates } }
        val id = chats.request(InputUser(PEER_ID, 0)).id
        assertEquals(id, peer.awaitRequest())
        peer.accept(id)
        peer.sendText(id, "early")
        fun messages() = seen.filter { update ->
            when (val message = (update as? UpdateNewEncryptedMessage)?.message) {
                is EncryptedMessage -> message.chatId == id
                is EncryptedMessageService -> message.chatId == id
                null -> false
            }
        }
        val encryption = withTimeout(10_000) {
            // the layer notification and the text
            while (messages().size < 2) delay(10)
            seen.first { it is UpdateEncryption && (it.chat as? EncryptedChat)?.id == id } as UpdateEncryption
        }
        collecting.cancel()
        Early(id, messages(), encryption)
    }

    @Test
    fun messagesBeforeTheChatIsReadyWaitForIt() = oneClient { _, alice, peer ->
        val events = Channel<SecretChatEvent>(Channel.UNLIMITED)
        val chats = SecretChats(alice.client) { events.send(it) }
        chats.start()
        val early = early(alice, peer, chats)
        chats.handle(early.messages + early.encryption)
        val message = withTimeout(10_000) {
            var event = events.receive()
            while (event !is SecretChatEvent.NewMessage) event = events.receive()
            event
        }
        assertEquals(early.chatId, message.chatId)
        assertEquals("early", message.message.message)
        assertEquals(144, chats.chat(early.chatId)!!.peerLayer)
        chats.close()
    }

    @Test
    fun messagesBeforeTheChatIsReadyAreStoredUntilItIs() = oneClient { _, alice, peer ->
        val storage = InMemorySecretChatStorage()
        val first = SecretChats(alice.client, storage) {}
        first.start()
        val early = early(alice, peer, first)
        // the messages are acknowledged once handled, then the process ends
        first.handle(early.messages)
        first.close()
        val events = Channel<SecretChatEvent>(Channel.UNLIMITED)
        val second = SecretChats(alice.client, storage) { events.send(it) }
        second.start()
        second.handle(early.encryption)
        val message = withTimeout(10_000) {
            var event = events.receive()
            while (event !is SecretChatEvent.NewMessage) event = events.receive()
            event
        }
        assertEquals("early", message.message.message)
        second.close()
    }
}
