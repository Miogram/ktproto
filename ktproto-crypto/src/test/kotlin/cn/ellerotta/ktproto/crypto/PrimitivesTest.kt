package cn.ellerotta.ktproto.crypto

import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PrimitivesTest {
    private fun hex(s: String) = s.replace(" ", "").hexToByteArray()

    @Test
    fun aesIgeOpenSslVectors() {
        // test vectors from OpenSSL's IGE tests (AES-128-IGE), recomputed independently
        val key1 = hex("000102030405060708090A0B0C0D0E0F")
        val iv1 = ByteArray(32) { it.toByte() }
        val c1 = hex("1A8519A6557BE652E9DA8E43DA4EF4453CF456B4CA488AA383C79C98B34797CB")
        assertContentEquals(c1, AesIge.encrypt(ByteArray(32), key1, iv1))
        assertContentEquals(ByteArray(32), AesIge.decrypt(c1, key1, iv1))

        val key2 = hex("5468697320697320616E20696D706C65")
        val iv2 = hex("6D656E746174696F6E206F6620494745206D6F646520666F72204F70656E5353")
        val p2 = hex("99706487A1CDE613BC6DE0B6F24B1C7AA448C8B9C3403E3467A8CAD89340F53B")
        val c2 = hex("4C2E204C6574277320686F70652042656E20676F74206974207269676874210A")
        assertContentEquals(c2, AesIge.encrypt(p2, key2, iv2))
        assertContentEquals(p2, AesIge.decrypt(c2, key2, iv2))
    }

    @Test
    fun aesIgeRejectsPartialBlocks() {
        assertFailsWith<IllegalArgumentException> { AesIge.encrypt(ByteArray(15), ByteArray(32), ByteArray(32)) }
        assertFailsWith<IllegalArgumentException> { AesIge.encrypt(ByteArray(16), ByteArray(32), ByteArray(16)) }
    }

    @Test
    fun aesIgeRandomRoundTrip() {
        val random = Random(42)
        repeat(20) {
            val data = random.nextBytes(16 * (1 + random.nextInt(64)))
            val key = random.nextBytes(32)
            val iv = random.nextBytes(32)
            assertContentEquals(data, AesIge.decrypt(AesIge.encrypt(data, key, iv), key, iv))
        }
    }

    @Test
    fun aesIge256KnownAnswers() {
        // made by the kotlin aes-ige this library had before its native crypto
        val key = ByteArray(32) { (it * 7 + 1).toByte() }
        val iv = ByteArray(32) { (255 - it).toByte() }
        val known = hex("9df8f74e146776fe49efc64daf7f87540726cb71f04f38bfe6fd75e2626fc33e5fd6d07697a05097169316e616883e7ee9ade6a5fc8e8d67d55c6f0b387f5273")
        assertContentEquals(known, AesIge.encrypt(ByteArray(64) { (it * 31).toByte() }, key, iv))
        assertContentEquals(ByteArray(64) { (it * 31).toByte() }, AesIge.decrypt(known, key, iv))
        // sha-256 of the ciphertexts of 16 kb and 512 kb
        for ((size, digest) in listOf(16384 to "0ed78218ef88e08876f45762abdd6f2c9cdc9b4cf51d16d13aeb91cc6910dd64", 512 * 1024 to "7df57ae7f95448e65bf9428f372ca0055b3b4d26e0b37dcbd06cf18522f3916b")) {
            val plain = ByteArray(size) { (it * 31).toByte() }
            val encrypted = AesIge.encrypt(plain, key, iv)
            assertEquals(digest, sha256(encrypted).toHexString())
            assertContentEquals(plain, encrypted.also { AesIge.decryptInPlace(it, key, iv) })
        }
    }

    @Test
    fun aesCtrNistVectorAndStreaming() {
        // NIST SP 800-38A F.5.5 CTR-AES256.Encrypt, first two blocks
        val key = hex("603deb1015ca71be2b73aef0857d77811f352c073b6108d72d9810a30914dff4")
        val iv = hex("f0f1f2f3f4f5f6f7f8f9fafbfcfdfeff")
        val plain = hex("6bc1bee22e409f96e93d7e117393172aae2d8a571e03ac9c9eb76fac45af8e51")
        val expected = hex("601ec313775789a5b7a7f504bbf3d228f443e3ca4d62b59aca84e990cacaf5c5")
        assertContentEquals(expected, AesCtr(key, iv).process(plain))
        // the counter continues across calls with odd chunk sizes
        val ctr = AesCtr(key, iv)
        val streamed = ctr.process(plain.copyOfRange(0, 5)) + ctr.process(plain.copyOfRange(5, 21)) +
            ctr.process(plain.copyOfRange(21, 32))
        assertContentEquals(expected, streamed)
    }

    @Test
    fun aesCtrStreamedInPiecesEqualsOneCall() {
        val random = Random(9)
        val key = random.nextBytes(32)
        val iv = random.nextBytes(16)
        val data = random.nextBytes(200_000)
        val whole = AesCtr(key, iv).process(data)
        val ctr = AesCtr(key, iv)
        val pieces = data.copyOf()
        var offset = 0
        while (offset < pieces.size) {
            val length = minOf(random.nextInt(1, 5000), pieces.size - offset)
            ctr.processInPlace(pieces, offset, length)
            offset += length
        }
        assertContentEquals(whole, pieces)
        assertContentEquals(data, AesCtr(key, iv).process(whole))
        assertFailsWith<IllegalArgumentException> { ctr.processInPlace(ByteArray(4), 2, 3) }
    }

    @Test
    fun hashesAndHelpers() {
        assertContentEquals(hex("a9993e364706816aba3e25717850c26c9cd0d89d"), sha1("abc".encodeToByteArray()))
        assertContentEquals(sha1("abc".encodeToByteArray()), sha1("a".encodeToByteArray(), "bc".encodeToByteArray()))
        assertContentEquals(
            hex("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"),
            sha256("abc".encodeToByteArray()),
        )
        assertTrue(constantTimeEquals(byteArrayOf(1, 2), byteArrayOf(1, 2)))
        assertFalse(constantTimeEquals(byteArrayOf(1, 2), byteArrayOf(1, 3)))
        assertFalse(constantTimeEquals(byteArrayOf(1, 2), byteArrayOf(1)))
        assertEquals(0x0807060504030201L, byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8).readLongLe())
        assertContentEquals(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8), longToBytesLe(0x0807060504030201L))
        assertContentEquals(byteArrayOf(0, 0, 1), BigInteger.ONE.toFixedBytes(3))
        assertContentEquals(byteArrayOf(0x80.toByte()), BigInteger.valueOf(128).toUnsignedBytes())
        assertFailsWith<IllegalArgumentException> { BigInteger.valueOf(256).toFixedBytes(1) }
    }

    @Test
    fun pqFactorization() {
        val primes = listOf(1000003L, 1000033L, 1786331737L, 1880278339L, 2147483647L, 3037000493L)
        for (i in primes.indices) for (j in i + 1 until primes.size) {
            val f = PqFactorization.factorize(primes[i] * primes[j])
            assertEquals(primes[i], f.p)
            assertEquals(primes[j], f.q)
        }
        assertFailsWith<SecurityCheckException> { PqFactorization.factorize(ByteArray(9)) }
        assertFailsWith<SecurityCheckException> { PqFactorization.factorize(3L) }
        assertFailsWith<SecurityCheckException> { PqFactorization.factorize(1000003L) } // prime
    }

    @Test
    fun aPqThatRhoCannotSplitFailsFast() {
        // the largest prime below 2^63: rho used to walk its whole cycle for each of 63 seeds
        val start = System.nanoTime()
        assertFailsWith<SecurityCheckException> { PqFactorization.factorize(Long.MAX_VALUE - 24) }
        assertFailsWith<SecurityCheckException> { PqFactorization.factorize(hex("7FFFFFFFFFFFFFE7")) }
        assertTrue(System.nanoTime() - start < 1_000_000_000L, "a prime is refused at once")
        // a product of two 32 bit primes, telegram's kind, with too few steps allowed
        assertFailsWith<SecurityCheckException> { PqFactorization.factorize(1786331737L * 3037000493L, maxSteps = 1_000) }
        assertEquals(PqFactorization.Factors(1786331737L, 3037000493L), PqFactorization.factorize(1786331737L * 3037000493L, PqFactorization.MAX_STEPS))
    }

    @Test
    fun mulModDoesNotOverflow() {
        val n = Long.MAX_VALUE - 24
        val a = n - 1
        val expected = BigInteger.valueOf(a).multiply(BigInteger.valueOf(a)).mod(BigInteger.valueOf(n)).toLong()
        assertEquals(expected, PqFactorization.mulMod(a, a, n))
    }

    @Test
    fun mulModAgreesWithBigInteger() {
        val random = Random(263)
        val moduli = listOf(2L, 3L, 7L, 0xFFFF_FFFFL, 0x1_0000_0001L, 1L shl 32, 1L shl 62, (1L shl 62) + 1, Long.MAX_VALUE, Long.MAX_VALUE - 24) +
            List(1_000) { random.nextLong(2, Long.MAX_VALUE) } + List(300) { random.nextLong(2, 1L shl random.nextInt(2, 63)) }
        for (n in moduli) {
            val operands = listOf(0L, 1L, n - 1, n / 2, n - 2).filter { it >= 0 } + List(20) { random.nextLong(0, n) }
            for (a in operands) for (b in operands) {
                val expected = BigInteger.valueOf(a).multiply(BigInteger.valueOf(b)).mod(BigInteger.valueOf(n)).toLong()
                assertEquals(expected, PqFactorization.mulMod(a, b, n), "$a * $b mod $n")
            }
        }
    }

    @Test
    fun pqFactorsOfKnownNumbers() {
        // telegram's kind (the auth key sample's pq), squares, and numbers of more factors, whose first factor found
        // depends on every step of rho: the values pin the walk of the double-and-add mulmod it replaced
        val known = mapOf(
            3358800871349344843L to PqFactorization.Factors(1786331737L, 1880278339L),
            1786331737L * 3037000493L to PqFactorization.Factors(1786331737L, 3037000493L),
            2147483647L * 2147483647L to PqFactorization.Factors(2147483647L, 2147483647L),
            4294967291L * 2147483629L to PqFactorization.Factors(2147483629L, 4294967291L),
            1000003L * 1000033L * 7919L to PqFactorization.Factors(7919L, 1000036000099L),
            9L * 1000003L * 1000033L to PqFactorization.Factors(9L, 1000036000099L),
            4052555153018976267L to PqFactorization.Factors(9L, 450283905890997363L), // 3^39
            307444891294245705L to PqFactorization.Factors(3L, 102481630431415235L), // the odd primes to 47
            Long.MAX_VALUE to PqFactorization.Factors(511L, 18049651735527937L),
        )
        for ((pq, factors) in known) assertEquals(factors, PqFactorization.factorize(pq), "$pq")
    }

    @Test
    fun dhParameterChecks() {
        val p = DhChecks.KNOWN_SAFE_PRIME
        DhChecks.checkDhParams(3, p)
        DhChecks.checkDhParams(4, p)
        assertFailsWith<SecurityCheckException> { DhChecks.checkDhParams(2, p) } // p mod 8 != 7
        assertFailsWith<SecurityCheckException> { DhChecks.checkDhParams(8, p) }
        assertFailsWith<SecurityCheckException> { DhChecks.checkDhParams(3, BigInteger.TWO.pow(2040).add(BigInteger.ONE)) }
        // a 2048-bit number with p mod 3 == 2 that is not prime
        var notPrime = BigInteger.TWO.pow(2047).add(BigInteger.valueOf(5))
        while (notPrime.mod(BigInteger.valueOf(3)).toInt() != 2 || notPrime.isProbablePrime(20)) {
            notPrime = notPrime.add(BigInteger.TWO)
        }
        assertFailsWith<SecurityCheckException> { DhChecks.checkDhParams(3, notPrime) }

        assertFailsWith<SecurityCheckException> { DhChecks.checkPublicValue(BigInteger.ONE, p, "g_a") }
        assertFailsWith<SecurityCheckException> { DhChecks.checkPublicValue(p.subtract(BigInteger.ONE), p, "g_a") }
        assertFailsWith<SecurityCheckException> { DhChecks.checkPublicValue(BigInteger.TWO.pow(1983), p, "g_a") }
        assertFailsWith<SecurityCheckException> {
            DhChecks.checkPublicValue(p.subtract(BigInteger.TWO.pow(1983)), p, "g_a")
        }
        DhChecks.checkPublicValue(BigInteger.TWO.pow(2000), p, "g_a")
    }

    @Test
    fun telegramKeyFingerprints() {
        // production key; its fingerprint 85FD64DE851D9DD0 appears in the official sample
        val production = RsaPublicKey.fromPem(
            """
            -----BEGIN RSA PUBLIC KEY-----
            MIIBCgKCAQEA6LszBcC1LGzyr992NzE0ieY+BSaOW622Aa9Bd4ZHLl+TuFQ4lo4g
            5nKaMBwK/BIb9xUfg0Q29/2mgIR6Zr9krM7HjuIcCzFvDtr+L0GQjae9H0pRB2OO
            62cECs5HKhT5DZ98K33vmWiLowc621dQuwKWSQKjWf50XYFw42h21P2KXUGyp2y/
            +aEyZ+uVgLLQbRA1dEjSDZ2iGRy12Mk5gpYc397aYp438fsJoHIgJ2lgMv5h7WY9
            t6N/byY9Nw9p21Og3AoXSL2q/2IJ1WRUhebgAdGVMlV1fkuOQoEzR7EdpqtQD9Cs
            5+bfo3Nhmcyvk5ftB0WkJ9z6bNZ7yxrP8wIDAQAB
            -----END RSA PUBLIC KEY-----
            """.trimIndent(),
        )
        assertEquals(0xd09d1d85de64fd85uL.toLong(), production.fingerprint)
        assertEquals(BigInteger.valueOf(65537), production.exponent)
    }

    @Test
    fun rsaPadRoundTrip() {
        val generator = KeyPairGenerator.getInstance("RSA")
        generator.initialize(2048)
        val pair = generator.generateKeyPair()
        val pub = pair.public as RSAPublicKey
        val priv = pair.private as RSAPrivateKey
        val key = RsaPublicKey(pub.modulus, pub.publicExponent)
        val random = SecureRandomSource()
        repeat(3) {
            val data = random.bytes(96 + it)
            val encrypted = rsaPad(data, key, random)
            assertEquals(256, encrypted.size)
            val unpadded = rsaUnpad(encrypted, priv.modulus, priv.privateExponent)
            assertContentEquals(data, unpadded.copyOfRange(0, data.size))
        }
        assertFailsWith<IllegalArgumentException> { rsaPad(ByteArray(145), key, random) }
        val tampered = rsaPad(ByteArray(100), key, random).also { it[200] = (it[200] + 1).toByte() }
        assertFailsWith<SecurityCheckException> { rsaUnpad(tampered, priv.modulus, priv.privateExponent) }
    }

    @Test
    fun mtproto2KeyDerivation() {
        // reference values computed independently from the formulas on
        // https://core.telegram.org/mtproto/description with the auth key of the official sample
        val authKey = AuthKey(
            hex(
                "8E1081A1B5CA1B399A9A9D7E08BB9A9182AB634F8C03F2A49F944E2F944A9C71EDBA61A32A70D3DADEB33752AE515B16" +
                    "B2D8E75039C40EBE18136775C3727372A8DF486606D671FD63842DF0A44ACC31E68B7B1EC6A731A1DC5C748F0CB46AC0" +
                    "0FDE363F0520B51D9B59EAE519EA511A8E8591FC7010DF0B07CDBAB04013DD85172CB54555DC5C982EA0A5DCF4411E79" +
                    "8D338B823161FD8C93100B7A426186B4C16F9113521081C8D2075872F4A0CF238034843DC01F2C26828721A2E2FFD93A" +
                    "9B0142B8DF6355C43D9AEF5B448F1CC0D84E0E72A7FF494D4CC3B1650050DDEC5DC321ADA68E420F45098280CEAB58A1" +
                    "CBFAA60FFF3218E56B4741143AC5A6F0",
            ),
        )
        val plaintext = ByteArray(64) { it.toByte() }
        // msg_key is what seal writes after auth_key_id; aes_key and aes_iv decrypt what it encrypted
        val client = ByteArray(MessageCipher.HEAD) + plaintext
        MessageCipher.seal(authKey.rawBytes(), fromServer = false, client)
        assertContentEquals(hex("8d7f9fcb359a4f4f34fb4a217ac3cdf8"), client.copyOfRange(8, 24))
        val k0 = hex("a92c9b49e8175e8ee9554ead46e25ebca0c63e08af91dc92591521c17c3d0ce2")
        val iv0 = hex("f4516a7802fc665481b79045faab8dc82bb4190bcf8829dba9bdd87d6a375ed7")
        assertContentEquals(plaintext, AesIge.decrypt(client.copyOfRange(24, client.size), k0, iv0))
        val server = ByteArray(MessageCipher.HEAD) + plaintext
        MessageCipher.seal(authKey.rawBytes(), fromServer = true, server)
        assertContentEquals(hex("eb039836eab27a7582a4f1e1cd588741"), server.copyOfRange(8, 24))
        val k8 = hex("051c8370b9459f782e75c15d6066b2802145985993e62a70440c5ff6b072dce1")
        val iv8 = hex("d23cc66a7077f0bfb2b9361c3c89d2de7875e2350a358568539b9db84919eb6d")
        assertContentEquals(plaintext, AesIge.decrypt(server.copyOfRange(24, server.size), k8, iv8))
    }

    @Test
    fun messageCipherOpensWhatItSealsAndRejectsATamperedMsgKey() {
        val key = Random(5).nextBytes(256)
        for (size in listOf(1024, 16 * 1024, 512 * 1024)) {
            val body = Random(size).nextBytes(size)
            // header of 8 bytes, the length, the body and 16 bytes of padding
            val data = ByteArray(MessageCipher.HEAD + 8 + 4 + size + 20)
            for (i in 0 until 8) data[MessageCipher.HEAD + i] = (i + 1).toByte()
            longToBytesLe(size.toLong()).copyInto(data, MessageCipher.HEAD + 8, 0, 4)
            body.copyInto(data, MessageCipher.HEAD + 12)
            val token = MessageCipher.seal(key, fromServer = false, data)
            val header = ByteArray(12)
            assertContentEquals(body, MessageCipher.open(key, false, data, data.size - MessageCipher.HEAD, header, wholeWords = true))
            assertContentEquals(ByteArray(8) { (it + 1).toByte() }, header.copyOf(8))
            assertEquals(token, ByteBuffer.wrap(header, 8, 4).order(ByteOrder.LITTLE_ENDIAN).int)
            assertNull(MessageCipher.open(key, true, data, data.size - MessageCipher.HEAD, ByteArray(12), wholeWords = true))
            val tampered = data.copyOf().also { it[12] = (it[12].toInt() xor 0x40).toByte() }
            val untouched = ByteArray(12) { 7 }
            assertNull(MessageCipher.open(key, false, tampered, data.size - MessageCipher.HEAD, untouched, wholeWords = true))
            assertContentEquals(ByteArray(12) { 7 }, untouched)
        }
    }

    @Test
    fun mtproto1KeyDerivation() {
        // reference values computed with python hashlib from the formulas on
        // https://core.telegram.org/mtproto/description_v1 (the auth.bindTempAuthKey message)
        val authKey = AuthKey(ByteArray(256) { (it * 7 + 3).toByte() })
        val msgKey = ByteArray(16) { (it + 1).toByte() }
        val (k0, iv0) = MtProtoKdf.aesKeyIvV1(authKey, msgKey, fromServer = false)
        assertContentEquals(hex("60d99f7a55d2041e39bedc25e63c955c595090ec52c9518d2c51f7fe48baa8c4"), k0)
        assertContentEquals(hex("d3f425a9cf070ec09bf054c5b7f01e5347008fa1f454fa1fce3cca8ae0a15035"), iv0)
        val (k8, iv8) = MtProtoKdf.aesKeyIvV1(authKey, msgKey, fromServer = true)
        assertContentEquals(hex("3f370314fdae645a76ae00127069df772fe160bf4b686c583b6cba0f7beeec10"), k8)
        assertContentEquals(hex("e8b8ad0941504152760ff37d4cb1ec54132b53fad8fe7272ffe473899f59f950"), iv8)
        // msg_key covers the message without its padding
        val padded = ByteArray(80) { it.toByte() }
        assertContentEquals(hex("6b4e21343423e434679009cbd3d24dcf"), MtProtoKdf.messageKeyV1(padded, 72))
    }

    @Test
    fun authKeyBasics() {
        val bytes = Random(1).nextBytes(256)
        val key = AuthKey(bytes)
        bytes[0] = (bytes[0] + 1).toByte() // the key keeps its own copy
        assertNotEquals(AuthKey(bytes), key)
        assertEquals(key, AuthKey(key.toByteArray()))
        assertFailsWith<IllegalArgumentException> { AuthKey(ByteArray(255)) }
        assertEquals("AuthKey(<hidden>)", key.toString())
    }
}
