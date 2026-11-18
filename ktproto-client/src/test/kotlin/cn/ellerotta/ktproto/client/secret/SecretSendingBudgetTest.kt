package cn.ellerotta.ktproto.client.secret

import cn.ellerotta.ktproto.crypto.SecretChatDh
import cn.ellerotta.ktproto.secret.types.DecryptedMessageActionRequestKey
import cn.ellerotta.ktproto.secret.types.DecryptedMessageActionResend
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * the other side of a secret chat cannot make this side send without end: resends share one
 * budget across chats, protocol replies that cannot go out are capped and a resend does not
 * rewrite the stored chat for every message (security review of 18 november 2026, M2)
 */
class SecretSendingBudgetTest {
    /** storage that counts the writes of each chat and remembers the most unsent service messages one held */
    private class WatchedStorage(private val inner: SecretChatStorage = InMemorySecretChatStorage()) : SecretChatStorage by inner {
        val saves = ConcurrentHashMap<Int, AtomicInteger>()
        @Volatile var maxUnsentService = 0

        override suspend fun save(chatId: Int, state: ByteArray) {
            saves.getOrPut(chatId) { AtomicInteger() }.incrementAndGet()
            maxUnsentService = maxOf(maxUnsentService, SecretChatRecord.decode(state).outgoing.count { it.service && !it.sent })
            inner.save(chatId, state)
        }

        suspend fun record(chatId: Int) = SecretChatRecord.decode(inner.load().getValue(chatId))
    }

    @Test
    fun resendsOfAllChatsShareOneBudget() {
        val storage = WatchedStorage()
        oneClient(storage) { cluster, alice, peer ->
            val a = fromPeer(alice, peer)
            val b = fromPeer(alice, peer)
            // the peer never confirms alice's messages, so she keeps them all for resends
            peer.confirms = false
            val count = SecretChats.MAX_RESEND_ALL_CHATS / 2 + 10
            val sent = listOf(a, b).associateWith { id -> List(count) { alice.chats.sendText(id, "$id/$it").randomId }.toSet() }
            fun resent(id: Int) = cluster.secretChats.relayed.count { it.chatId == id && it.fromUserId == alice.userId && it.randomId in sent.getValue(id) } - count
            // alice did not ask for the chats: her out_seq_no are even, everything after the layer notification (0)
            suspend fun askForAll(id: Int) = peer.sendAction(id, DecryptedMessageActionResend(2, 2 * (storage.record(id).outSeq - 1)))
            askForAll(a)
            withTimeout(30_000) { while (resent(a) < count) delay(50) }
            // chat a used up most of the minute's budget: b's request does not fit
            askForAll(b)
            delay(1_500)
            assertEquals(0, resent(b))
            assertEquals(count, resent(a))
            assertEquals(SecretChatState.Ready, alice.chats.chat(b)!!.state)
        }
    }

    @Test
    fun protocolRepliesThatCannotGoOutAbortTheChatAtTheLimit() {
        val storage = WatchedStorage()
        oneClient(storage) { cluster, alice, peer ->
            val id = fromPeer(alice, peer)
            // alice's sends in the chat hang, as under a long flood wait
            cluster.secretChats.sendDelayMillis = { if (it.chatId == id && it.fromUserId == alice.userId) 60_000L else 0L }
            // the first request is accepted, every later one is answered with abortKey
            repeat(SecretChats.MAX_UNSENT_REPLIES + 2) {
                val (_, gA) = SecretChatDh.newExponent(cluster.secretChats.g, cluster.secretChats.prime, ByteArray(0))
                peer.sendAction(id, DecryptedMessageActionRequestKey(Random.nextLong(), gA))
            }
            // the fake answers a connection's calls one after another, so the server hears of it only after the hanging send
            alice.await<SecretChatEvent.ChatDiscarded> { it.chatId == id }
            assertEquals(SecretChatState.Discarded, alice.chats.chat(id)!!.state)
            assertTrue(storage.maxUnsentService <= SecretChats.MAX_UNSENT_REPLIES, "unsent ${storage.maxUnsentService}")
        }
    }

    @Test
    fun aResendDoesNotRewriteTheChatForEveryMessage() {
        val storage = WatchedStorage()
        oneClient(storage) { cluster, alice, peer ->
            val id = fromPeer(alice, peer)
            peer.confirms = false
            val sent = List(40) { alice.chats.sendText(id, "m$it").randomId }.toSet()
            fun resent() = cluster.secretChats.relayed.count { it.chatId == id && it.fromUserId == alice.userId && it.randomId in sent } - sent.size
            delay(300)
            val before = storage.saves.getValue(id).get()
            peer.sendAction(id, DecryptedMessageActionResend(2, 2 * (storage.record(id).outSeq - 1)))
            withTimeout(20_000) { while (resent() < sent.size) delay(20) }
            delay(300)
            val writes = storage.saves.getValue(id).get() - before
            assertTrue(writes <= 5, "$writes writes for a resend of ${sent.size} messages")
            // what went out is still known as sent after a restart
            val record = storage.record(id)
            assertTrue(record.outgoing.filter { it.randomId in sent }.all { it.sent })
        }
    }
}
