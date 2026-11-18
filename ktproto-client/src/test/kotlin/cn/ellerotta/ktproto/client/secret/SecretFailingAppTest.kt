package cn.ellerotta.ktproto.client.secret

import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * messages held only because the app keeps failing on the next one do not abort the chat: past the
 * limit they are left to a resend once the app takes them again (security review of 18 november 2026, L4)
 */
class SecretFailingAppTest {
    @Test
    fun anAppThatKeepsFailingDoesNotAbortTheChat() = oneClient { _, alice, peer ->
        val id = fromPeer(alice, peer)
        val failures = AtomicInteger()
        val failing = AtomicBoolean(true)
        alice.beforeEvent = {
            if (it is SecretChatEvent.NewMessage && failing.get()) {
                failures.incrementAndGet()
                throw IllegalStateException("disk full")
            }
        }
        val texts = List(SecretChats.MAX_HELD + 8) { "t$it" }
        texts.forEach { peer.sendText(id, it) }
        // each message gives the app another try at the first one
        withTimeout(10_000) { while (failures.get() < texts.size) delay(10) }
        assertEquals(SecretChatState.Ready, alice.chats.chat(id)!!.state)
        failing.set(false)
        peer.sendText(id, "after")
        assertEquals(texts + "after", alice.texts(texts.size + 1))
        assertEquals(SecretChatState.Ready, alice.chats.chat(id)!!.state)
    }
}
