package cn.ellerotta.ktproto.client.secret

import cn.ellerotta.ktproto.secret.types.DecryptedMessageActionAcceptKey
import cn.ellerotta.ktproto.secret.types.DecryptedMessageActionCommitKey
import cn.ellerotta.ktproto.secret.types.DecryptedMessageActionRequestKey
import cn.ellerotta.ktproto.secret.types.DecryptedMessageLayer
import cn.ellerotta.ktproto.secret.types.DecryptedMessageService
import cn.ellerotta.ktproto.tl.decode
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/**
 * every step of a re-keying is stored in one write: no stored state has the new stage without the
 * message that announces it, or a queued commit without the switch to its key (security review of
 * 18 november 2026, L7)
 */
class SecretRekeyWritesTest {
    /** checks every stored state of a chat as it is written */
    private class CheckedStorage(private val inner: SecretChatStorage = InMemorySecretChatStorage()) : SecretChatStorage by inner {
        val problems = CopyOnWriteArrayList<String>()
        private val announced = HashSet<Long>()

        override suspend fun save(chatId: Int, state: ByteArray) {
            synchronized(this) { check(state) }
            inner.save(chatId, state)
        }

        private fun check(state: ByteArray) {
            val record = SecretChatRecord.decode(state)
            val actions = record.outgoing.mapNotNull { (DecryptedMessageLayer.decode(it.payload).message as? DecryptedMessageService)?.action }
            actions.forEach {
                when (it) {
                    is DecryptedMessageActionRequestKey -> announced += it.exchangeId
                    is DecryptedMessageActionAcceptKey -> announced += it.exchangeId
                    is DecryptedMessageActionCommitKey -> if (record.rekey?.exchangeId == it.exchangeId) problems += "commit of ${it.exchangeId} queued before the switch"
                    else -> Unit
                }
            }
            record.rekey?.let { if (it.exchangeId !in announced) problems += "stage ${it.stage} of ${it.exchangeId} stored without its message" }
        }
    }

    @Test
    fun eachReKeyingStepIsOneWrite() {
        val storage = CheckedStorage()
        oneClient(storage) { _, alice, peer ->
            val id = fromPeer(alice, peer)
            suspend fun newKey(old: Long) = withTimeout(20_000) {
                while (alice.chats.chat(id)!!.keyFingerprint.let { it == old || it != peer.keyFingerprint(id) }) delay(10)
                alice.chats.chat(id)!!.keyFingerprint
            }
            // alice asks: requestKey, then commitKey with the switch
            val original = alice.chats.chat(id)!!.keyFingerprint
            alice.chats.rekey(id)
            val first = newKey(original)
            // the peer asks: acceptKey, then the switch with a noop
            peer.rekey(id)
            val second = newKey(first)
            assertNotEquals(first, second)
            peer.sendText(id, "after")
            assertEquals(listOf("after"), alice.texts(1))
            assertEquals(emptyList(), storage.problems.toList())
        }
    }
}
