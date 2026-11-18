package cn.ellerotta.ktproto.crypto

import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * secret chat encryption against a second, literal implementation of
 * https://core.telegram.org/api/end-to-end (telegram publishes no vectors for it), round trips and
 * tampering
 */
class SecretChatCryptoTest {
    private val key = Random(1).nextBytes(256)
    private val prime = DhChecks.KNOWN_SAFE_PRIME.toFixedBytes(256)

    private fun seeded(seed: Int): RandomSource {
        val random = Random(seed)
        return RandomSource { random.nextBytes(it) }
    }

    private fun digest(algorithm: String, vararg parts: ByteArray): ByteArray =
        MessageDigest.getInstance(algorithm).run { parts.forEach(::update); digest() }

    // aes-ige written out block by block from its definition
    private fun igeEncrypt(plain: ByteArray, key: ByteArray, iv: ByteArray): ByteArray {
        val aes = Cipher.getInstance("AES/ECB/NoPadding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES")) }
        var previousCipher = iv.copyOfRange(0, 16)
        var previousPlain = iv.copyOfRange(16, 32)
        val out = ArrayList<Byte>()
        for (offset in plain.indices step 16) {
            val block = plain.copyOfRange(offset, offset + 16)
            val encrypted = aes.doFinal(ByteArray(16) { (block[it].toInt() xor previousCipher[it].toInt()).toByte() })
            val cipher = ByteArray(16) { (encrypted[it].toInt() xor previousPlain[it].toInt()).toByte() }
            out += cipher.toList()
            previousCipher = cipher
            previousPlain = block
        }
        return out.toByteArray()
    }

    private fun reference(key: ByteArray, message: ByteArray, x: Int, padding: ByteArray): ByteArray {
        val plain = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(message.size).array() + message + padding
        val msgKeyLarge = digest("SHA-256", key.copyOfRange(88 + x, 88 + x + 32), plain)
        val msgKey = msgKeyLarge.copyOfRange(8, 24)
        val a = digest("SHA-256", msgKey, key.copyOfRange(x, x + 36))
        val b = digest("SHA-256", key.copyOfRange(40 + x, 40 + x + 36), msgKey)
        val aesKey = a.copyOfRange(0, 8) + b.copyOfRange(8, 24) + a.copyOfRange(24, 32)
        val aesIv = b.copyOfRange(0, 8) + a.copyOfRange(8, 24) + b.copyOfRange(24, 32)
        val fingerprint = digest("SHA-1", key).copyOfRange(12, 20)
        return fingerprint + msgKey + igeEncrypt(plain, aesKey, aesIv)
    }

    @Test
    fun encryptionMatchesTheSpecInBothDirections() {
        for ((fromCreator, x) in listOf(true to 0, false to 8)) {
            for (size in listOf(0, 4, 12, 16, 100, 1000)) {
                val message = Random(size).nextBytes(size)
                val encrypted = SecretChatCrypto.encrypt(key, message, fromCreator, seeded(size))
                val padding = encrypted.size - 24 - 4 - size
                // the same random source: one byte picks the extra blocks, then the padding itself
                val replay = seeded(size).also { it.bytes(1) }
                assertContentEquals(reference(key, message, x, replay.bytes(padding)), encrypted, "size $size, x $x")
            }
        }
    }

    @Test
    fun paddingIsTwelveTo1024BytesToWholeBlocks() {
        for (size in 0..200 step 4) {
            repeat(4) { seed ->
                val encrypted = SecretChatCrypto.encrypt(key, ByteArray(size), true, seeded(seed * 1000 + size))
                assertEquals(0, (encrypted.size - 24) % 16)
                assertTrue(encrypted.size - 24 - 4 - size in 12..1024)
            }
        }
    }

    @Test
    fun roundTripNeedsTheSameDirectionAndKey() {
        val message = Random(5).nextBytes(64)
        val encrypted = SecretChatCrypto.encrypt(key, message, fromCreator = false)
        assertContentEquals(message, SecretChatCrypto.decrypt(key, encrypted, fromCreator = false))
        assertNull(SecretChatCrypto.decrypt(key, encrypted, fromCreator = true))
        assertNull(SecretChatCrypto.decrypt(Random(2).nextBytes(256), encrypted, fromCreator = false))
        assertEquals(SecretChatCrypto.keyFingerprint(key), SecretChatCrypto.fingerprintOf(encrypted))
    }

    @Test
    fun wipingTheKeyCopyLeavesTheCallersKey() {
        val chatKey = key.copyOf()
        val message = Random(7).nextBytes(32)
        // each call zeroes the copy it made, never the key it was given
        val encrypted = SecretChatCrypto.encrypt(chatKey, message, fromCreator = true)
        assertContentEquals(key, chatKey)
        assertContentEquals(message, SecretChatCrypto.decrypt(chatKey, encrypted, fromCreator = true))
        assertNull(SecretChatCrypto.decrypt(chatKey, encrypted, fromCreator = false))
        assertContentEquals(key, chatKey)
    }

    @Test
    fun anyChangedByteIsRejected() {
        val encrypted = SecretChatCrypto.encrypt(key, Random(6).nextBytes(40), fromCreator = true)
        for (index in encrypted.indices) {
            val tampered = encrypted.copyOf().also { it[index] = (it[index].toInt() xor 1).toByte() }
            assertNull(SecretChatCrypto.decrypt(key, tampered, fromCreator = true), "byte $index")
        }
        assertNull(SecretChatCrypto.decrypt(key, encrypted.copyOf(encrypted.size - 16), fromCreator = true))
        assertNull(SecretChatCrypto.decrypt(key, encrypted.copyOf(encrypted.size + 4), fromCreator = true))
        assertNull(SecretChatCrypto.decrypt(key, ByteArray(10), fromCreator = true))
    }

    @Test
    fun paddingOutsideTheRangeIsRejectedEvenWithAValidMsgKey() {
        // 4 bytes of padding, below the 12 of mtproto 2.0
        val short = reference(key, ByteArray(8), 0, ByteArray(4))
        assertNull(SecretChatCrypto.decrypt(key, short, fromCreator = true))
        // 1036 bytes of padding, above 1024
        val long = reference(key, ByteArray(0), 0, ByteArray(1036))
        assertNull(SecretChatCrypto.decrypt(key, long, fromCreator = true))
        // a length that is not a multiple of 4
        val odd = reference(key, ByteArray(3), 0, ByteArray(25))
        assertNull(SecretChatCrypto.decrypt(key, odd, fromCreator = true))
        assertNotNull(SecretChatCrypto.decrypt(key, reference(key, ByteArray(8), 0, ByteArray(20)), fromCreator = true))
    }

    @Test
    fun fingerprintIsTheLow64BitsOfSha1() {
        val sha1 = digest("SHA-1", key)
        val expected = ByteBuffer.wrap(sha1, 12, 8).order(ByteOrder.LITTLE_ENDIAN).long
        assertEquals(expected, SecretChatCrypto.keyFingerprint(key))
        assertEquals(AuthKey(key).id, SecretChatCrypto.keyFingerprint(key))
    }

    @Test
    fun visualizationIsSha1ThenSha256() {
        val later = Random(3).nextBytes(256)
        assertContentEquals(digest("SHA-1", key).copyOf(16) + digest("SHA-256", key).copyOf(20), SecretChatCrypto.keyVisualization(key))
        assertContentEquals(digest("SHA-1", key).copyOf(16) + digest("SHA-256", later).copyOf(20), SecretChatCrypto.keyVisualization(key, later))
        assertEquals(SecretChatCrypto.VISUALIZATION_SIZE, SecretChatCrypto.keyVisualization(key).size)
    }

    @Test
    fun bothSidesOfTheExchangeComputeTheSameKey() {
        SecretChatDh.checkParams(3, prime)
        val serverRandom = Random(9).nextBytes(256)
        val (a, gA) = SecretChatDh.newExponent(3, prime, serverRandom)
        val (b, gB) = SecretChatDh.newExponent(3, prime, serverRandom)
        val alice = SecretChatDh.sharedKey(gB, a, prime)
        val bob = SecretChatDh.sharedKey(gA, b, prime)
        assertContentEquals(alice, bob)
        assertEquals(256, alice.size)
        val p = BigInteger(1, prime)
        assertEquals(BigInteger.valueOf(3).modPow(BigInteger(1, a), p), BigInteger(1, gA))
    }

    @Test
    fun theServerRandomIsMixedIntoTheExponent() {
        val serverRandom = ByteArray(256) { 0x5a }
        val (a, _) = SecretChatDh.newExponent(3, prime, serverRandom, seeded(4))
        val own = seeded(4).bytes(256)
        assertContentEquals(ByteArray(256) { (own[it].toInt() xor 0x5a).toByte() }, a)
    }

    @Test
    fun publicValuesOutsideTheSafeRangeAreRejected() {
        val (a, _) = SecretChatDh.newExponent(3, prime, ByteArray(0))
        val p = BigInteger(1, prime)
        for (bad in listOf(BigInteger.ONE, BigInteger.TWO, p.subtract(BigInteger.ONE), BigInteger.TWO.pow(1983), p.subtract(BigInteger.TWO.pow(1983)))) {
            assertFailsWith<SecurityCheckException> { SecretChatDh.sharedKey(bad.toFixedBytes(256), a, prime) }
        }
        assertFailsWith<SecurityCheckException> { SecretChatDh.checkParams(3, p.add(BigInteger.TWO).toFixedBytes(256)) }
    }

    @Test
    fun fileFingerprintFoldsMd5() {
        val fileKey = Random(7).nextBytes(32)
        val iv = Random(8).nextBytes(32)
        val md5 = digest("MD5", fileKey, iv)
        val low = ByteBuffer.wrap(md5, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int
        val high = ByteBuffer.wrap(md5, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
        assertEquals(low xor high, SecretFileCrypto.fingerprint(fileKey, iv))
    }

    @Test
    fun filesEncryptPartByPart() {
        val fileKey = Random(7).nextBytes(32)
        val iv = Random(8).nextBytes(32)
        val file = Random(10).nextBytes(16 * 100)
        val whole = AesIge.encrypt(file, fileKey, iv)
        var chunkIv = iv
        val parts = (0 until 100 step 25).map { block ->
            val plain = file.copyOfRange(block * 16, (block + 25) * 16)
            AesIge.encrypt(plain, fileKey, chunkIv).also { chunkIv = SecretFileCrypto.nextIv(it, plain) }
        }
        assertContentEquals(whole, parts.reduce(ByteArray::plus))
        assertEquals(0, SecretFileCrypto.paddedSize(0))
        assertEquals(16, SecretFileCrypto.paddedSize(1))
        assertEquals(32, SecretFileCrypto.paddedSize(32))
    }
}
