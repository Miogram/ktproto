package cn.ellerotta.ktproto.client.secret

import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * requests of other users cannot block later ones and discarded chats do not pile up (security
 * review of 18 november 2026, L6)
 */
class SecretRequestsTest {
    private fun Side.requested() = chats.chats.value.filter { it.state == SecretChatState.Requested }.map { it.id }

    @Test
    fun aRequestWithdrawnBeforeItWasAcceptedIsForgotten() {
        val storage = InMemorySecretChatStorage()
        oneClient(storage) { _, alice, peer ->
            val id = peer.requestChat(alice.userId)
            alice.await<SecretChatEvent.ChatChanged> { it.chat.id == id && it.chat.state == SecretChatState.Requested }
            peer.discard(id)
            alice.await<SecretChatEvent.ChatDiscarded> { it.chatId == id }
            withTimeout(10_000) { while (alice.chats.chat(id) != null) delay(10) }
            assertFalse(id in storage.load())
        }
    }

    @Test
    fun theNewestRequestsWaitAndTheOldestMakeRoom() = oneClient { cluster, alice, _ ->
        val ids = List(SecretChats.MAX_REQUESTED + 2) { cluster.secretChats.peer(PEER_ID + 1 + it).requestChat(alice.userId) }
        alice.await<SecretChatEvent.ChatChanged> { it.chat.id == ids.last() }
        withTimeout(10_000) { while (alice.requested().toSet() != ids.takeLast(SecretChats.MAX_REQUESTED).toSet()) delay(10) }
        // the oldest went without a word to the server, so nobody can make this side send
        assertFalse(cluster.secretChats.isDiscarded(ids.first()))
        alice.chats.accept(ids.last())
    }

    @Test
    fun oneUserCannotFillTheRequests() = oneClient { cluster, alice, peer ->
        val other = cluster.secretChats.peer(PEER_ID + 1).requestChat(alice.userId)
        val own = List(SecretChats.MAX_REQUESTED_PER_USER + 2) { peer.requestChat(alice.userId) }
        alice.await<SecretChatEvent.ChatChanged> { it.chat.id == own.last() }
        withTimeout(10_000) { while (alice.requested().toSet() != (own.takeLast(SecretChats.MAX_REQUESTED_PER_USER) + other).toSet()) delay(10) }
    }

    @Test
    fun discardedChatsAreKeptUpToTheLimit() {
        val storage = InMemorySecretChatStorage()
        oneClient(storage) { _, alice, peer ->
            repeat(SecretChats.MAX_DISCARDED + 1) {
                val id = peer.requestChat(alice.userId)
                alice.await<SecretChatEvent.ChatChanged> { it.chat.id == id && it.chat.state == SecretChatState.Requested }
                alice.chats.decline(id)
            }
            val last = peer.requestChat(alice.userId)
            alice.await<SecretChatEvent.ChatChanged> { it.chat.id == last && it.chat.state == SecretChatState.Requested }
            val discarded = alice.chats.chats.value.filter { it.state == SecretChatState.Discarded }
            assertTrue(discarded.size <= SecretChats.MAX_DISCARDED, "kept ${discarded.size}")
            assertEquals(discarded.size + 1, storage.load().size)
        }
    }
}
