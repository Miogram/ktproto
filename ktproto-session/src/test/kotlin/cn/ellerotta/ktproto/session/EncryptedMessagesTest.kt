package cn.ellerotta.ktproto.session

import cn.ellerotta.ktproto.crypto.AuthKey
import cn.ellerotta.ktproto.crypto.SecureRandomSource
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class EncryptedMessagesTest {
    private val random = SecureRandomSource()
    private val key = AuthKey(Random(7).nextBytes(256))

    private fun encrypt(body: ByteArray, fromServer: Boolean, messageId: Long = if (fromServer) 0x1001L else 0x1000L, extra: Int = 0) =
        EncryptedMessages.encrypt(key, 11L, 22L, messageId, 3, body, random, fromServer, extra)

    @Test
    fun roundTripBothDirections() {
        for (size in listOf(0, 4, 16, 100, 4096)) for (fromServer in listOf(false, true)) {
            val body = Random(size).nextBytes(size)
            val payload = encrypt(body, fromServer)
            assertEquals(key.id, EncryptedMessages.authKeyIdOf(payload))
            assertEquals(8, (payload.size - 24) % 16 + 8)
            val message = EncryptedMessages.decrypt(key, payload, fromServer)
            assertEquals(11L, message.salt)
            assertEquals(22L, message.sessionId)
            assertEquals(3, message.seqNo)
            assertContentEquals(body, message.body)
        }
    }

    @Test
    fun paddingStaysWithinLimits() {
        for (extra in listOf(0, 1, 62)) {
            val payload = encrypt(ByteArray(4), fromServer = false, extra = extra)
            val padding = payload.size - 24 - 32 - 4
            assertTrue(padding in 12..1024, "padding $padding")
        }
        assertFailsWith<IllegalArgumentException> { encrypt(ByteArray(4), false, extra = 63) }
        assertFailsWith<IllegalArgumentException> { encrypt(ByteArray(3), false) }
    }

    @Test
    fun onlyThePaddedTransportMayAddBytesAfterTheLastBlock() {
        val payload = encrypt(ByteArray(40), fromServer = true)
        for (extra in 1..15) {
            val padded = payload + ByteArray(extra)
            assertEquals(40, EncryptedMessages.decrypt(key, padded, fromServer = true, paddedTransport = true).body.size)
            // abridged and intermediate frames carry whole blocks: a cut or longer ciphertext is refused, not truncated
            assertFailsWith<InvalidMessageException> { EncryptedMessages.decrypt(key, padded, fromServer = true) }
            assertFailsWith<InvalidMessageException> { EncryptedMessages.decrypt(key, payload.copyOf(payload.size - extra), fromServer = true) }
        }
        assertEquals(40, EncryptedMessages.decrypt(key, payload, fromServer = true, paddedTransport = true).body.size)
    }

    @Test
    fun tamperingIsDetected() {
        val payload = encrypt(ByteArray(64), fromServer = true)
        for (index in listOf(8, 30, payload.size - 1)) {
            val tampered = payload.copyOf().also { it[index] = (it[index] + 1).toByte() }
            assertFailsWith<InvalidMessageException> { EncryptedMessages.decrypt(key, tampered, fromServer = true) }
        }
        // the wrong direction uses other key material, so msg_key does not match
        assertFailsWith<InvalidMessageException> { EncryptedMessages.decrypt(key, payload, fromServer = false) }
        // another auth key
        assertFailsWith<InvalidMessageException> {
            EncryptedMessages.decrypt(AuthKey(Random(8).nextBytes(256)), payload, fromServer = true)
        }
        assertFailsWith<InvalidMessageException> { EncryptedMessages.decrypt(key, payload.copyOf(40), fromServer = true) }
    }

    @Test
    fun parityIsChecked() {
        val evenFromServer = encrypt(ByteArray(8), fromServer = true, messageId = 0x2000L)
        assertFailsWith<InvalidMessageException> { EncryptedMessages.decrypt(key, evenFromServer, fromServer = true) }
    }
}
