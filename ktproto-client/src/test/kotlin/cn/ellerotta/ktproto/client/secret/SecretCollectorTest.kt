package cn.ellerotta.ktproto.client.secret

import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals

/** a failure while handling one batch of updates does not stop the secret chats (security review of 18 november 2026, L5) */
class SecretCollectorTest {
    /** storage whose next write fails once while [failNext] is set */
    private class FlakyStorage(private val inner: SecretChatStorage = InMemorySecretChatStorage()) : SecretChatStorage by inner {
        @Volatile var failNext = false
        @Volatile var failed = false

        override suspend fun save(chatId: Int, state: ByteArray) {
            if (failNext) {
                failNext = false
                failed = true
                throw IOException("disk full")
            }
            inner.save(chatId, state)
        }
    }

    @Test
    fun aFailedBatchLeavesTheNextOnesHandled() {
        val storage = FlakyStorage()
        oneClient(storage) { _, alice, peer ->
            val id = fromPeer(alice, peer)
            storage.failNext = true
            peer.sendText(id, "first")
            withTimeout(10_000) { while (!storage.failed) delay(10) }
            peer.sendText(id, "second")
            assertEquals(listOf("first", "second"), alice.texts(2))
        }
    }
}
