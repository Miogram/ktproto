package cn.ellerotta.ktproto.client.secret

import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/** perfect forward secrecy, https://core.telegram.org/api/end-to-end/pfs */
class SecretRekeyTest {
    /** waits until both sides use the same key, another than [old] */
    private suspend fun newKey(alice: Side, bob: Side, id: Int, old: Long): Long = withTimeout(30_000) {
        var a = alice.chats.chat(id)!!.keyFingerprint
        var b = bob.chats.chat(id)!!.keyFingerprint
        while (a != b || a == old) {
            delay(20)
            a = alice.chats.chat(id)!!.keyFingerprint
            b = bob.chats.chat(id)!!.keyFingerprint
        }
        a
    }

    private suspend fun stillTalking(alice: Side, bob: Side, id: Int, tag: String) {
        alice.chats.sendText(id, "$tag from alice")
        assertEquals(listOf("$tag from alice"), bob.texts(1))
        bob.chats.sendText(id, "$tag from bob")
        assertEquals(listOf("$tag from bob"), alice.texts(1))
    }

    @Test
    fun oneSideRekeysAndBothMoveToTheNewKey() = twoClients { _, alice, bob ->
        val id = readyChat(alice, bob)
        val before = alice.chats.chat(id)!!
        alice.chats.rekey(id)
        val fingerprint = newKey(alice, bob, id, before.keyFingerprint)
        assertNotEquals(before.keyFingerprint, fingerprint)
        // the visualization stays the one of the original key
        assertContentEquals(before.keyVisualization, alice.chats.chat(id)!!.keyVisualization)
        assertContentEquals(before.keyVisualization, bob.chats.chat(id)!!.keyVisualization)
        stillTalking(alice, bob, id, "after")
    }

    @Test
    fun concurrentRequestsEndInOneKey() = twoClients { cluster, alice, bob ->
        val id = readyChat(alice, bob)
        val before = alice.chats.chat(id)!!.keyFingerprint
        // both requestKey messages are held back, so each side asks before it hears of the other's
        val holding = AtomicBoolean(true)
        cluster.secretChats.dropRelay = { holding.get() && it.service }
        alice.chats.rekey(id)
        bob.chats.rekey(id)
        holding.set(false)
        // the next messages reveal the gaps: the requests come again through decryptedMessageActionResend
        alice.chats.sendText(id, "x")
        bob.chats.sendText(id, "y")
        assertEquals(listOf("x"), bob.texts(1))
        assertEquals(listOf("y"), alice.texts(1))
        newKey(alice, bob, id, before)
        stillTalking(alice, bob, id, "settled")
    }

    @Test
    fun aKeyIsReplacedAfter100Messages() = twoClients { _, alice, bob ->
        val id = readyChat(alice, bob)
        val before = alice.chats.chat(id)!!.keyFingerprint
        val texts = (1..110).map { "m$it" }
        texts.forEach { alice.chats.sendText(id, it) }
        assertEquals(texts, bob.texts(110))
        newKey(alice, bob, id, before)
        stillTalking(alice, bob, id, "after 110")
    }
}
