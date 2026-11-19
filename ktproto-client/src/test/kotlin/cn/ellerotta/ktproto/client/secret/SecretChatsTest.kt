package cn.ellerotta.ktproto.client.secret

import cn.ellerotta.ktproto.api.functions.messages.SendEncrypted
import cn.ellerotta.ktproto.api.types.InputEncryptedChat
import cn.ellerotta.ktproto.secret.types.MessageEntityBold
import cn.ellerotta.ktproto.secret.types.MessageEntitySpoiler
import cn.ellerotta.ktproto.session.RpcException
import cn.ellerotta.ktproto.testing.FakeSecretChats
import java.io.File
import java.nio.file.Files
import java.security.KeyStoreException
import javax.crypto.KeyGenerator
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** two accounts on one [cn.ellerotta.ktproto.testing.FakeCluster] talking through secret chats */
class SecretChatsTest {
    @Test
    fun requestAndAcceptAgreeOnTheKey() = twoClients { cluster, alice, bob ->
        val id = readyChat(alice, bob)
        val a = alice.chats.chat(id)!!
        val b = bob.chats.chat(id)!!
        assertTrue(a.isCreator)
        assertFalse(b.isCreator)
        assertEquals(bob.userId, a.peerUserId)
        assertEquals(alice.userId, b.peerUserId)
        assertNotEquals(0L, a.keyFingerprint)
        assertEquals(a.keyFingerprint, b.keyFingerprint)
        assertEquals(36, a.keyVisualization.size)
        assertContentEquals(a.keyVisualization, b.keyVisualization)
        assertEquals(144, a.layer)
        assertEquals(144, b.layer)
        assertEquals(listOf(id), cluster.secretChats.chatIds())
    }

    @Test
    fun messagesGoBothWaysInOrderAndAreAcknowledged() = twoClients { cluster, alice, bob ->
        val id = readyChat(alice, bob)
        val sent = alice.chats.sendText(id, "hello bob", entities = listOf(MessageEntityBold(0, 5), MessageEntitySpoiler(6, 3)), silent = true)
        assertTrue(sent.date > 0)
        val received = bob.await<SecretChatEvent.NewMessage>()
        assertEquals(sent.randomId, received.randomId)
        assertEquals("hello bob", received.message.message)
        assertEquals(listOf(MessageEntityBold(0, 5), MessageEntitySpoiler(6, 3)), received.message.entities)
        assertTrue(received.message.silent)
        val reply = bob.chats.sendText(id, "hi alice", replyToRandomId = received.randomId)
        val answer = alice.await<SecretChatEvent.NewMessage>()
        assertEquals("hi alice", answer.message.message)
        assertEquals(sent.randomId, answer.message.replyToRandomId)
        assertEquals(reply.randomId, answer.randomId)
        repeat(5) { alice.chats.sendText(id, "a$it") }
        repeat(5) { bob.chats.sendText(id, "b$it") }
        assertEquals((0 until 5).map { "a$it" }, bob.texts(5))
        assertEquals((0 until 5).map { "b$it" }, alice.texts(5))
        // pushed messages are acknowledged with messages.receivedQueue once handled
        withTimeout(10_000) { while (cluster.secretChats.pending(bob.userId) > 0 || cluster.secretChats.pending(alice.userId) > 0) kotlinx.coroutines.delay(20) }
        assertTrue(cluster.secretChats.receivedQueues.isNotEmpty())
    }

    @Test
    fun aDeclinedRequestIsDiscardedOnBothSides() = twoClients { cluster, alice, bob ->
        val requested = alice.chats.request(bob.input())
        bob.await<SecretChatEvent.ChatChanged> { it.chat.state == SecretChatState.Requested }
        bob.chats.decline(requested.id)
        alice.await<SecretChatEvent.ChatDiscarded> { it.chatId == requested.id }
        assertEquals(SecretChatState.Discarded, alice.chats.chat(requested.id)!!.state)
        assertEquals(SecretChatState.Discarded, bob.chats.chat(requested.id)!!.state)
        assertTrue(cluster.secretChats.isDiscarded(requested.id))
        assertFailsWith<IllegalStateException> { alice.chats.sendText(requested.id, "too late") }
        assertFailsWith<IllegalStateException> { bob.chats.accept(requested.id) }
    }

    @Test
    fun aDiscardedChatClosesForBothAndTheServerRefusesMessages() = twoClients { _, alice, bob ->
        val id = readyChat(alice, bob)
        val hash = alice.chats.chat(id)!!.accessHash
        alice.chats.discard(id, deleteHistory = true)
        val discarded = bob.await<SecretChatEvent.ChatDiscarded>()
        assertTrue(discarded.historyDeleted)
        assertEquals(SecretChatState.Discarded, bob.chats.chat(id)!!.state)
        val error = assertFailsWith<RpcException> { bob.client.invoke(SendEncrypted(peer = InputEncryptedChat(id, hash), randomId = 1, data = ByteArray(40))) }
        assertEquals("ENCRYPTION_DECLINED", error.errorMessage)
        bob.chats.delete(id)
        assertEquals(null, bob.chats.chat(id))
    }

    @Test
    fun aGapIsAskedForAgainAndFilledInOrder() = twoClients { cluster, alice, bob ->
        val id = readyChat(alice, bob)
        var dropped = 0
        cluster.secretChats.dropRelay = { it.fromUserId == alice.userId && !it.service && dropped++ == 1 }
        alice.chats.sendText(id, "one")
        alice.chats.sendText(id, "two")
        alice.chats.sendText(id, "three")
        // "two" never arrived: bob holds "three", asks with decryptedMessageActionResend and gets it again
        assertEquals(listOf("one", "two", "three"), bob.texts(3))
        bob.chats.sendText(id, "after the gap")
        assertEquals(listOf("after the gap"), alice.texts(1))
    }

    @Test
    fun aRepeatedOrTamperedMessageIsDropped() = twoClients { cluster, alice, bob ->
        val id = readyChat(alice, bob)
        alice.chats.sendText(id, "once")
        assertEquals(listOf("once"), bob.texts(1))
        val original = cluster.secretChats.relayed.last { it.fromUserId == alice.userId && !it.service }
        cluster.secretChats.relayAgain(original)
        val tampered = original.bytes.copyOf().also { it[40] = (it[40].toInt() xor 1).toByte() }
        cluster.secretChats.relayAgain(FakeSecretChats.Relayed(original.chatId, original.fromUserId, original.randomId, tampered, false))
        alice.chats.sendText(id, "twice")
        assertEquals(listOf("twice"), bob.texts(1))
        assertTrue(bob.drain().none { it is SecretChatEvent.NewMessage })
        assertEquals(SecretChatState.Ready, bob.chats.chat(id)!!.state)
    }

    @Test
    fun ttlAndServiceActionsReachTheOtherSide() = twoClients { _, alice, bob ->
        val id = readyChat(alice, bob)
        alice.chats.setTtl(id, 15)
        assertEquals(15, bob.await<SecretChatEvent.TtlChanged>().ttlSeconds)
        assertEquals(15, bob.chats.chat(id)!!.ttlSeconds)
        assertEquals(15, alice.chats.chat(id)!!.ttlSeconds)
        val sent = alice.chats.sendText(id, "self-destructing")
        assertEquals(15, bob.await<SecretChatEvent.NewMessage>().message.ttl)
        bob.chats.markRead(id, listOf(sent.randomId))
        assertEquals(listOf(sent.randomId), alice.await<SecretChatEvent.MessagesRead>().randomIds)
        bob.chats.screenshot(id, listOf(sent.randomId))
        assertEquals(listOf(sent.randomId), alice.await<SecretChatEvent.ScreenshotTaken>().randomIds)
        bob.chats.deleteMessages(id, listOf(sent.randomId))
        assertEquals(listOf(sent.randomId), alice.await<SecretChatEvent.MessagesDeleted>().randomIds)
        bob.chats.clearHistory(id)
        alice.await<SecretChatEvent.HistoryCleared>()
        bob.chats.setTyping(id, true)
        assertEquals(null, alice.await<SecretChatEvent.Typing>().action)
        bob.chats.readHistory(id, sent.date)
        assertEquals(sent.date, alice.await<SecretChatEvent.HistoryRead>().maxDate)
    }

    @Test
    fun aRestartFromStorageKeepsTheChatWorking() {
        val dir = Files.createTempDirectory("ktproto-secret").toFile()
        try {
            twoClients(aliceStorage = FileSecretChatStorage(dir)) { _, alice, bob ->
                val id = readyChat(alice, bob)
                alice.chats.sendText(id, "before")
                assertEquals(listOf("before"), bob.texts(1))
                bob.chats.sendText(id, "to the old alice")
                assertEquals(listOf("to the old alice"), alice.texts(1))
                val before = alice.chats.chat(id)!!
                // a message leaves the stored chat once the app took it; a restart before that gives it again
                withTimeout(10_000) { while (SecretChatRecord.decode(alice.storage.load().getValue(id)).held.isNotEmpty()) kotlinx.coroutines.delay(10) }
                alice.restart()
                assertEquals(before, alice.chats.chat(id))
                alice.chats.sendText(id, "after")
                assertEquals(listOf("after"), bob.texts(1))
                bob.chats.sendText(id, "to the new alice")
                assertEquals(listOf("to the new alice"), alice.texts(1))
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun aStartWhileTheKeyStoreIsBusyFailsAndKeepsTheChat() {
        val dir = Files.createTempDirectory("ktproto-secret").toFile()
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val storage = Reopened { busy -> EncryptedSecretChatStorage(dir) { if (busy) throw KeyStoreException("keystore busy") else key } }
        try {
            twoClients(aliceStorage = storage) { _, alice, bob ->
                val id = readyChat(alice, bob)
                val before = alice.chats.chat(id)!!
                alice.stop()
                // before, the chat was skipped and the chats started without it, so its messages were dropped
                storage.reopen(busy = true)
                assertFailsWith<KeyStoreException> { alice.restart() }
                assertTrue(File(dir, "$id.chat").exists())
                storage.reopen(busy = false)
                alice.start()
                assertEquals(before, alice.chats.chat(id))
                bob.chats.sendText(id, "to the new alice")
                assertEquals(listOf("to the new alice"), alice.texts(1))
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    /** a storage opened anew by [reopen], as after a restart of the app: no file key is cached yet */
    private class Reopened(private val open: (busy: Boolean) -> SecretChatStorage) : SecretChatStorage {
        @Volatile private var current = open(false)

        fun reopen(busy: Boolean) {
            current = open(busy)
        }

        override suspend fun load(): Map<Int, ByteArray> = current.load()

        override suspend fun save(chatId: Int, state: ByteArray): Unit = current.save(chatId, state)

        override suspend fun delete(chatId: Int): Unit = current.delete(chatId)

        override suspend fun clear(): Unit = current.clear()
    }

    @Test
    fun messagesMissedWhileOfflineComeWithTheDifference() = twoClients { _, alice, bob ->
        val id = readyChat(alice, bob)
        bob.client.disconnect()
        alice.chats.sendText(id, "while you were away")
        alice.chats.sendText(id, "and another one")
        bob.client.connect()
        assertEquals(listOf("while you were away", "and another one"), bob.texts(2))
        bob.chats.sendText(id, "back")
        assertEquals(listOf("back"), alice.texts(1))
    }

    @Test
    fun aRequestMissedWhileOfflineComesWithTheDifference() = twoClients { _, alice, bob ->
        bob.client.disconnect()
        val requested = alice.chats.request(bob.input())
        bob.client.connect()
        bob.await<SecretChatEvent.ChatChanged> { it.chat.id == requested.id && it.chat.state == SecretChatState.Requested }
        bob.chats.accept(requested.id)
        alice.awaitState(requested.id, SecretChatState.Ready)
        alice.chats.sendText(requested.id, "made it")
        assertEquals(listOf("made it"), bob.texts(1))
        withTimeout(10_000) { bob.chats.chats.first { list -> list.any { it.peerLayer == 144 } } }
    }
}
