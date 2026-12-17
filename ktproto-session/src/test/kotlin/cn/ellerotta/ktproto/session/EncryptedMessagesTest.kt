package cn.ellerotta.ktproto.session

import cn.ellerotta.ktproto.crypto.AuthKey
import cn.ellerotta.ktproto.crypto.RandomSource
import cn.ellerotta.ktproto.crypto.SecureRandomSource
import java.security.MessageDigest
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
    fun theQuickAckTokenIsTheFirstFourBytesOfTheMsgKeyHashWithTheTopBitSet() {
        val sent = EncryptedMessages.encryptWithToken(key, 11L, 22L, 0x1000L, 3, ByteArray(40), random, fromServer = false)
        val received = EncryptedMessages.decrypt(key, sent.bytes, fromServer = false)
        assertEquals(sent.quickAckToken, received.quickAckToken)
        assertTrue(sent.quickAckToken < 0)
    }

    @Test
    fun knownMessagesOfTheKotlinImplementation() {
        // made by the kotlin aes-ige and key derivation this library had before its native crypto, with the auth key of
        // https://core.telegram.org/mtproto/samples-auth_key, a body of (i * 3 + 1) and padding from a counter random
        val expected = mapOf(
            false to (-1215242313 to
            "1107fdad56df3016ec2e4f2b8aabc56742c2edd5cef3ef2b2190335033cfb8f7f8fe8c0a75caceb8cac8b725352558898129" +
            "ed8b9186e82a219ba726ce7f75bcad463834c1ad1bc6263958492b020e97eff527eb29a55c16bf08a996213d77076ad184c9" +
            "68f3cb1019c3150ee93ed488cbf4d54c9e6f42e01739a066f56dc6ee2fb399f2eece5f86"),
            true to (-329035240 to
            "1107fdad56df3016f4d5e2525ab676c2d7dd9e444f37bd0fc9eed91593fffb81dfeea46478e9bf58204480e760087bc88454" +
            "16968b9a1e19782c83d611b101bd0f02299165b24eb13aae330f50636a58d4b89cfe5871cc703aa1974ec7290f5be73d97ee" +
            "18e9fab99c94b5b34b0fb12a09c55e35205ecbea75b4b4737e10e95774a758760310bbfb"),
        )
        for ((fromServer, known) in expected) {
            val (token, hex) = known
            val sent = EncryptedMessages.encryptWithToken(
                sampleKey, 0x1122334455667788L, 0x0102030405060708L, if (fromServer) 0x5f0000001L else 0x5f0000000L, 7,
                ByteArray(64) { (it * 3 + 1).toByte() }, counter(), fromServer,
            )
            assertContentEquals(hex.hexToByteArray(), sent.bytes)
            assertEquals(token, sent.quickAckToken)
            val received = EncryptedMessages.decrypt(sampleKey, hex.hexToByteArray(), fromServer)
            assertEquals(0x1122334455667788L, received.salt)
            assertEquals(0x0102030405060708L, received.sessionId)
            assertEquals(7, received.seqNo)
            assertContentEquals(ByteArray(64) { (it * 3 + 1).toByte() }, received.body)
            assertEquals(token, received.quickAckToken)
        }
    }

    @Test
    fun largeMessagesMatchTheKotlinImplementationAndComeBack() {
        // sha-256 of the payloads the kotlin implementation made for bodies of (i * 5 + 9), one extra padding block
        val expected = mapOf(
            1024 to (-1104288084 to "5c9fb56283aa096d0506948b10a9fd0604715138b3a044c44ff36a045ed03ad6"),
            16 * 1024 to (-338646751 to "24d66902c4a7ef3a17bd3e9e874f229e4e9a06ef72e3260983bbc6b4991cb05f"),
            512 * 1024 to (-508120694 to "851db51ab2825778ab7722d2be0f0a0109c24e80e31995041eb7d3904877c1f2"),
        )
        for ((size, known) in expected) {
            val body = ByteArray(size) { (it * 5 + 9).toByte() }
            val sent = EncryptedMessages.encryptWithToken(sampleKey, 1L, 2L, 0x5f0000001L, 3, body, counter(), fromServer = true, extraPaddingBlocks = 1)
            assertEquals(known.second, MessageDigest.getInstance("SHA-256").digest(sent.bytes).toHexString(), "$size bytes")
            assertEquals(known.first, sent.quickAckToken)
            val received = EncryptedMessages.decrypt(sampleKey, sent.bytes, fromServer = true)
            assertContentEquals(body, received.body)
            assertEquals(sent.quickAckToken, received.quickAckToken)
            // a flipped bit of msg_key is caught, however long the message
            val tampered = sent.bytes.also { it[20] = (it[20].toInt() xor 1).toByte() }
            assertFailsWith<InvalidMessageException> { EncryptedMessages.decrypt(sampleKey, tampered, fromServer = true) }
        }
    }

    private val sampleKey = AuthKey(
        (
            "8E1081A1B5CA1B399A9A9D7E08BB9A9182AB634F8C03F2A49F944E2F944A9C71EDBA61A32A70D3DADEB33752AE515B16" +
                "B2D8E75039C40EBE18136775C3727372A8DF486606D671FD63842DF0A44ACC31E68B7B1EC6A731A1DC5C748F0CB46AC0" +
                "0FDE363F0520B51D9B59EAE519EA511A8E8591FC7010DF0B07CDBAB04013DD85172CB54555DC5C982EA0A5DCF4411E79" +
                "8D338B823161FD8C93100B7A426186B4C16F9113521081C8D2075872F4A0CF238034843DC01F2C26828721A2E2FFD93A" +
                "9B0142B8DF6355C43D9AEF5B448F1CC0D84E0E72A7FF494D4CC3B1650050DDEC5DC321ADA68E420F45098280CEAB58A1" +
                "CBFAA60FFF3218E56B4741143AC5A6F0"
            ).hexToByteArray(),
    )

    /** random bytes (n * 13 + 5) for the n-th byte drawn */
    private fun counter(): RandomSource {
        var n = 0
        return RandomSource { bytes -> for (i in bytes.indices) bytes[i] = (n++ * 13 + 5).toByte() }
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
