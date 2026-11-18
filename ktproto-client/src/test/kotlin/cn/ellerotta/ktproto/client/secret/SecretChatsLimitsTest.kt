package cn.ellerotta.ktproto.client.secret

import cn.ellerotta.ktproto.testing.FakeAnswer
import cn.ellerotta.ktproto.api.functions.messages.DiscardEncryption
import cn.ellerotta.ktproto.api.types.InputUser
import cn.ellerotta.ktproto.crypto.SecurityCheckException
import cn.ellerotta.ktproto.secret.types.DecryptedMessageActionRequestKey
import cn.ellerotta.ktproto.secret.types.DecryptedMessageActionResend
import cn.ellerotta.ktproto.testing.FakeCluster
import cn.ellerotta.ktproto.testing.FakeSecretPeer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * what a hostile other side or server sends cannot grow the stored state, hold up the chats or
 * replace a key, and no message is acknowledged before the app could store it (security review of
 * 10 november 2026, M3, M4, L9, L12, L13)
 */
class SecretChatsLimitsTest {
    private val peerId = 9_000L

    /** storage that remembers the most messages any saved chat held after a gap */
    private class WatchedStorage(private val inner: SecretChatStorage = InMemorySecretChatStorage()) : SecretChatStorage by inner {
        @Volatile var maxHeld = 0
        val saves = java.util.concurrent.atomic.AtomicInteger()

        @Volatile var failNext = false

        override suspend fun save(chatId: Int, state: ByteArray) {
            if (failNext) {
                failNext = false
                throw java.io.IOException("disk full")
            }
            saves.incrementAndGet()
            maxHeld = maxOf(maxHeld, SecretChatRecord.decode(state).held.size)
            inner.save(chatId, state)
        }
    }

    private fun oneClient(storage: SecretChatStorage = InMemorySecretChatStorage(), block: suspend CoroutineScope.(FakeCluster, Side, FakeSecretPeer) -> Unit) = runBlocking {
        FakeCluster().use { cluster ->
            withTimeout(120_000) {
                val alice = side(cluster, "22234", storage)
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

    private suspend fun awaitDiscarded(alice: Side, peer: FakeSecretPeer, id: Int) {
        alice.await<SecretChatEvent.ChatDiscarded> { it.chatId == id }
        assertEquals(SecretChatState.Discarded, alice.chats.chat(id)!!.state)
        withTimeout(10_000) { while (!peer.isDiscarded(id)) delay(10) }
    }

    @Test
    fun messagesHeldAfterAGapNobodyFillsAbortTheChat() {
        val storage = WatchedStorage()
        oneClient(storage) { _, alice, peer ->
            val id = fromPeer(alice, peer)
            // the peer's next message is lost for good and never resent: everything after it is held
            peer.skip(id, 1)
            repeat(SecretChats.MAX_HELD + 1) { peer.sendText(id, "ahead $it") }
            awaitDiscarded(alice, peer, id)
            assertTrue(storage.maxHeld <= SecretChats.MAX_HELD, "held ${storage.maxHeld}")
            assertTrue(alice.drain(300).none { it is SecretChatEvent.NewMessage })
        }
    }

    @Test
    fun aGapOverTheLimitAbortsTheChatAtOnce() = oneClient { _, alice, peer ->
        val id = fromPeer(alice, peer)
        peer.skip(id, SecretChats.MAX_GAP + 1)
        peer.sendText(id, "far ahead")
        awaitDiscarded(alice, peer, id)
    }

    @Test
    fun repeatedResendRequestsAreAnsweredOnceWhileOtherChatsGoOn() = oneClient { cluster, alice, peer ->
        val a = fromPeer(alice, peer)
        val b = fromPeer(alice, peer)
        // the peer never confirms alice's messages, so she keeps them all for resends
        peer.confirms = false
        val sent = (1..40).map { alice.chats.sendText(a, "m$it").randomId }.toSet()
        fun resent() = cluster.secretChats.relayed.count { it.chatId == a && it.fromUserId == alice.userId && it.randomId in sent } - sent.size
        // every send of alice's in chat a takes the server 100 ms from now on
        cluster.secretChats.sendDelayMillis = { if (it.chatId == a && it.fromUserId == alice.userId) 100L else 0L }
        // alice did not ask for the chat: her out_seq_no are even, the texts follow the layer notification (0)
        repeat(10) { peer.sendAction(a, DecryptedMessageActionResend(2, 80)) }
        peer.sendText(b, "meanwhile")
        assertEquals("meanwhile", withTimeout(3_000) { alice.await<SecretChatEvent.NewMessage> { it.chatId == b } }.message.message)
        withTimeout(3_000) { alice.chats.sendText(b, "still here") }
        withTimeout(20_000) { while (resent() < sent.size) delay(50) }
        delay(1_000)
        assertEquals(sent.size, resent())
        assertEquals(SecretChatState.Ready, alice.chats.chat(a)!!.state)
    }

    /** messages alice sent in [chat] more than once */
    private fun resentIn(cluster: FakeCluster, alice: Side, chat: Int): Int {
        val mine = cluster.secretChats.relayed.filter { it.chatId == chat && it.fromUserId == alice.userId }
        return mine.size - mine.map { it.randomId }.toSet().size
    }

    @Test
    fun resendsOfAllChatsShareOneBudget() = oneClient { cluster, alice, peer ->
        // security review 11-18, M2: the limit per chat times several chats
        val chats = List(3) { fromPeer(alice, peer) }
        peer.confirms = false
        val perChat = 180
        for (chat in chats) repeat(perChat) { alice.chats.sendText(chat, "m$it") }
        // re-keying after 100 messages adds service messages: every message sent twice counts
        fun resent() = chats.sumOf { chat -> resentIn(cluster, alice, chat) }
        for (chat in chats) peer.sendAction(chat, DecryptedMessageActionResend(2, 2 * perChat))
        withTimeout(30_000) { while (resent() < 2 * perChat) delay(50) }
        delay(1_000)
        // two chats fit in the 500 a minute, the third's request is dropped
        assertEquals(2 * perChat, resent())
        assertTrue(2 * perChat <= SecretChats.MAX_RESEND_ALL_CHATS && 3 * perChat > SecretChats.MAX_RESEND_ALL_CHATS)
        chats.forEach { assertEquals(SecretChatState.Ready, alice.chats.chat(it)!!.state) }
    }

    @Test
    fun aResendIsNotStoredOnceForEveryMessage() {
        val storage = WatchedStorage()
        oneClient(storage) { cluster, alice, peer ->
            val id = fromPeer(alice, peer)
            peer.confirms = false
            repeat(90) { alice.chats.sendText(id, "m$it") }
            val before = storage.saves.get()
            peer.sendAction(id, DecryptedMessageActionResend(2, 2 * 90))
            withTimeout(20_000) { while (resentIn(cluster, alice, id) < 90) delay(20) }
            delay(500)
            // the request itself, every 32 sent and the end, not 128 writes
            val writes = storage.saves.get() - before
            assertTrue(writes <= 90 / SecretChats.SAVE_EVERY_SENT + 4, "$writes writes")
            assertTrue(SecretChatRecord.decode(storage.load().getValue(id)).outgoing.none { !it.sent })
        }
    }

    @Test
    fun repliesThatCannotGoOutAbortTheChatInsteadOfPilingUp() {
        val storage = WatchedStorage()
        oneClient(storage) { cluster, alice, peer ->
            val id = fromPeer(alice, peer)
            // alice's sends hang; every key request of the peer makes her queue an abort
            cluster.secretChats.sendDelayMillis = { if (it.chatId == id && it.fromUserId == alice.userId) 60_000L else 0L }
            repeat(SecretChats.MAX_UNSENT + 1) { peer.sendAction(id, DecryptedMessageActionRequestKey(it.toLong() + 1, ByteArray(256) { 1 })) }
            alice.await<SecretChatEvent.ChatDiscarded> { it.chatId == id }
            assertEquals(SecretChatState.Discarded, alice.chats.chat(id)!!.state)
        }
    }

    @Test
    fun unconfirmedMessagesAreKeptUpToTheLimit() {
        val storage = InMemorySecretChatStorage()
        oneClient(storage) { _, alice, peer ->
            val id = fromPeer(alice, peer)
            peer.confirms = false
            repeat(SecretChats.MAX_UNCONFIRMED + 20) { alice.chats.sendText(id, "u$it") }
            val record = SecretChatRecord.decode(storage.load().getValue(id))
            assertTrue(record.outgoing.size <= SecretChats.MAX_UNCONFIRMED, "kept ${record.outgoing.size}")
            assertEquals(SecretChatState.Ready, alice.chats.chat(id)!!.state)
        }
    }

    @Test
    fun aServerAnsweringARequestWithAKnownChatIsRefused() = oneClient { cluster, alice, peer ->
        val id = fromPeer(alice, peer)
        val before = alice.chats.chat(id)!!
        cluster.secretChats.requestAnswerChatId = id
        assertFailsWith<SecurityCheckException> { alice.chats.request(InputUser(peerId, 0)) }
        assertEquals(before, alice.chats.chat(id))
        assertEquals(listOf(id), alice.chats.chats.value.map { it.id })
        alice.chats.sendText(id, "same key")
        assertEquals("same key", peer.next().text)
    }

    @Test
    fun aMessageTheAppDidNotStoreComesAgainAfterARestart() = oneClient { _, alice, peer ->
        val id = fromPeer(alice, peer)
        val storing = CompletableDeferred<Unit>()
        // the process ends while the app stores the message
        alice.beforeEvent = {
            if (it is SecretChatEvent.NewMessage) {
                storing.complete(Unit)
                awaitCancellation()
            }
        }
        peer.sendText(id, "keep me")
        withTimeout(10_000) { storing.await() }
        alice.beforeEvent = {}
        alice.restart()
        assertEquals(listOf("keep me"), alice.texts(1))
        peer.sendText(id, "and the next")
        assertEquals(listOf("and the next"), alice.texts(1))
    }

    @Test
    fun aMessageTheAppFailedOnComesAgainWithTheNextOne() = oneClient { _, alice, peer ->
        val id = fromPeer(alice, peer)
        val failed = AtomicBoolean(false)
        alice.beforeEvent = { if (it is SecretChatEvent.NewMessage && failed.compareAndSet(false, true)) throw IllegalStateException("disk full") }
        peer.sendText(id, "first")
        withTimeout(10_000) { while (!failed.get()) delay(10) }
        peer.sendText(id, "second")
        assertEquals(listOf("first", "second"), alice.texts(2))
        assertEquals(SecretChatState.Ready, alice.chats.chat(id)!!.state)
    }

    @Test
    fun anOversizedGaAndTooManyWaitingRequestsAreDropped() = oneClient { cluster, alice, peer ->
        val forged = cluster.secretChats.forgeRequest(peerId, alice.userId, ByteArray(300) { 1 })
        val requested = List(SecretChats.MAX_REQUESTED_PER_USER + 1) { peer.requestChat(alice.userId) }
        // updates are handled in order: once the last one that fits is here, the others were handled
        alice.await<SecretChatEvent.ChatChanged> { it.chat.id == requested[SecretChats.MAX_REQUESTED_PER_USER - 1] }
        alice.drain(500)
        val known = alice.chats.chats.value.map { it.id }.toSet()
        assertFalse(forged in known)
        assertEquals(requested.take(SecretChats.MAX_REQUESTED_PER_USER).toSet(), known)
        // an accepted one makes room for the next of the same user
        alice.chats.accept(requested[0])
        val more = peer.requestChat(alice.userId)
        alice.await<SecretChatEvent.ChatChanged> { it.chat.id == more && it.chat.state == SecretChatState.Requested }
    }

    @Test
    fun aDiscardTheServerDoesNotHearWipesTheKeysAllTheSame() {
        // security review 11-18, L2
        val storage = InMemorySecretChatStorage()
        oneClient(storage) { cluster, alice, peer ->
            val id = fromPeer(alice, peer)
            peer.sendText(id, "kept")
            alice.await<SecretChatEvent.NewMessage> { it.chatId == id }
            cluster.dc(2).rpc.on(DiscardEncryption.CONSTRUCTOR_ID) { FakeAnswer.Error(500, "INTERNAL") }
            alice.chats.discard(id)
            assertEquals(SecretChatState.Discarded, alice.chats.chat(id)!!.state)
            val record = SecretChatRecord.decode(storage.load().getValue(id))
            assertTrue(record.key.isEmpty() && record.oldKey.isEmpty() && record.held.isEmpty() && record.outgoing.isEmpty())
        }
    }

    @Test
    fun anAppThatKeepsFailingIsGivenMoreThanTheGapLimit() = oneClient { _, alice, peer ->
        // security review 11-18, L4: messages in order that only wait for the app are no gap
        val id = fromPeer(alice, peer)
        alice.beforeEvent = { if (it is SecretChatEvent.NewMessage) throw IllegalStateException("app storage full") }
        repeat(SecretChats.MAX_HELD + 8) { peer.sendText(id, "m$it") }
        delay(1_500)
        assertEquals(SecretChatState.Ready, alice.chats.chat(id)!!.state)
        alice.beforeEvent = {}
        peer.sendText(id, "last")
        val texts = withTimeout(20_000) { alice.texts(SecretChats.MAX_HELD + 9) }
        assertEquals(List(SecretChats.MAX_HELD + 8) { "m$it" } + "last", texts)
    }

    @Test
    fun aBatchThatFailsDoesNotEndTheUpdatesOfSecretChats() {
        // security review 11-18, L5: one failing batch used to end the collector for the life of the process
        val storage = WatchedStorage()
        oneClient(storage) { _, alice, peer ->
            val id = fromPeer(alice, peer)
            storage.failNext = true
            peer.sendText(id, "first")
            withTimeout(10_000) { while (storage.failNext) delay(20) }
            peer.sendText(id, "second")
            assertTrue("second" in withTimeout(20_000) { alice.texts(1) + alice.drain(500).filterIsInstance<SecretChatEvent.NewMessage>().map { it.message.message } })
        }
    }

    @Test
    fun requestsOfOneUserCannotKeepOutEveryoneElse() = oneClient { cluster, alice, _ ->
        // security review 11-18, L6
        val spammer = cluster.secretChats.peer(9_100)
        repeat(SecretChats.MAX_REQUESTED_PER_USER + 3) { spammer.requestChat(alice.userId) }
        val others = (1..SecretChats.MAX_REQUESTED).map { cluster.secretChats.peer(9_200L + it) }
        others.forEach { it.requestChat(alice.userId) }
        val friend = cluster.secretChats.peer(9_999)
        val id = friend.requestChat(alice.userId)
        alice.await<SecretChatEvent.ChatChanged> { it.chat.id == id && it.chat.state == SecretChatState.Requested }
        val waiting = alice.chats.chats.value.filter { it.state == SecretChatState.Requested }
        assertTrue(waiting.size <= SecretChats.MAX_REQUESTED, "${waiting.size} wait")
        assertTrue(waiting.count { it.peerUserId == 9_100L } <= SecretChats.MAX_REQUESTED_PER_USER)
    }

    @Test
    fun discardedChatsDoNotPileUp() {
        // security review 11-18, L6
        val storage = InMemorySecretChatStorage()
        oneClient(storage) { cluster, alice, _ ->
            repeat(SecretChats.MAX_DISCARDED + 5) {
                val peer = cluster.secretChats.peer(10_000L + it)
                val id = peer.requestChat(alice.userId)
                alice.await<SecretChatEvent.ChatChanged> { e -> e.chat.id == id && e.chat.state == SecretChatState.Requested }
                alice.chats.decline(id)
            }
            withTimeout(10_000) { while (storage.load().size > SecretChats.MAX_DISCARDED) delay(50) }
            assertEquals(SecretChats.MAX_DISCARDED, alice.chats.chats.value.size)
        }
    }
}
