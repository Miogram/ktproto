package cn.ellerotta.ktproto.client.secret

import cn.ellerotta.ktproto.api.functions.messages.DiscardEncryption
import cn.ellerotta.ktproto.session.RpcException
import cn.ellerotta.ktproto.testing.FakeAnswer
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** discarding and deleting wipe the keys here first, the server hears of it when it can (security review of 18 november 2026, L2) */
class SecretDiscardTest {
    @Test
    fun aDiscardTheServerRefusesStillWipesTheChatAndIsToldLater() {
        val storage = InMemorySecretChatStorage()
        oneClient(storage) { cluster, alice, peer ->
            val id = fromPeer(alice, peer)
            peer.sendText(id, "kept")
            assertEquals(listOf("kept"), alice.texts(1))
            val rpc = cluster.dc(2).rpc
            val original = rpc.handler(DiscardEncryption.CONSTRUCTOR_ID)!!
            rpc.on(DiscardEncryption.CONSTRUCTOR_ID) { FakeAnswer.Error(400, "FAKE_FAILURE") }
            assertFailsWith<RpcException> { alice.chats.discard(id) }
            val record = SecretChatRecord.decode(storage.load().getValue(id))
            assertEquals(SecretChatState.Discarded, record.state)
            assertTrue(record.key.isEmpty() && record.oldKey.isEmpty() && record.outgoing.isEmpty() && record.held.isEmpty())
            assertEquals(SecretChatState.Discarded, alice.chats.chat(id)!!.state)
            assertFalse(peer.isDiscarded(id))
            // the server answers again: the next flush tells it
            rpc.on(DiscardEncryption.CONSTRUCTOR_ID, original)
            alice.chats.flush()
            withTimeout(10_000) { while (!peer.isDiscarded(id)) delay(10) }
        }
    }

    @Test
    fun aDiscardTheServerRefusedIsToldAfterARestart() {
        val storage = InMemorySecretChatStorage()
        oneClient(storage) { cluster, alice, peer ->
            val id = fromPeer(alice, peer)
            val rpc = cluster.dc(2).rpc
            val original = rpc.handler(DiscardEncryption.CONSTRUCTOR_ID)!!
            rpc.on(DiscardEncryption.CONSTRUCTOR_ID) { FakeAnswer.Error(400, "FAKE_FAILURE") }
            assertFailsWith<RpcException> { alice.chats.discard(id, deleteHistory = true) }
            rpc.on(DiscardEncryption.CONSTRUCTOR_ID, original)
            alice.restart()
            withTimeout(10_000) { while (!peer.isDiscarded(id)) delay(10) }
            assertTrue(alice.chats.chat(id)!!.historyDeleted)
        }
    }

    @Test
    fun aDeleteTheServerRefusesStillForgetsTheChat() {
        val storage = InMemorySecretChatStorage()
        oneClient(storage) { cluster, alice, peer ->
            val id = fromPeer(alice, peer)
            cluster.dc(2).rpc.on(DiscardEncryption.CONSTRUCTOR_ID) { FakeAnswer.Error(400, "FAKE_FAILURE") }
            assertFailsWith<RpcException> { alice.chats.delete(id) }
            assertNull(alice.chats.chat(id))
            assertFalse(id in storage.load())
        }
    }
}
