package cn.ellerotta.ktproto.crypto

import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class PasswordSrpTest {
    private val sample: Map<String, ByteArray> = javaClass.getResource("/srp-sample.txt")!!.readText().lines()
        .filter { it.isNotBlank() && !it.startsWith("#") }
        .associate { line -> line.substringBefore(' ') to line.substringAfter(' ').hexToByteArray() }

    private val p = DhChecks.KNOWN_SAFE_PRIME.toFixedBytes(256)
    private val salt1 = ByteArray(40) { (it + 1).toByte() }
    private val salt2 = ByteArray(16) { (it + 100).toByte() }
    private val password = "hunter2 пароль".encodeToByteArray()
    private fun fixedRandom(bytes: ByteArray) = RandomSource { it.indices.forEach { i -> it[i] = bytes[i] } }

    @Test
    fun matchesTheReferenceSample() {
        val x = PasswordSrp.passwordHash(password, salt1, salt2)
        assertContentEquals(sample.getValue("x"), x)
        assertContentEquals(sample.getValue("v"), PasswordSrp.verifier(x, 3, p))
        val answer = PasswordSrp.check(password, salt1, salt2, 3, p, sample.getValue("srpB"), fixedRandom(sample.getValue("a")))
        assertContentEquals(sample.getValue("A"), answer.a)
        assertContentEquals(sample.getValue("M1"), answer.m1)
        // the intermediate secrets are zeroed, never what the caller passed or got back
        assertContentEquals("hunter2 пароль".encodeToByteArray(), password)
        assertContentEquals(ByteArray(40) { (it + 1).toByte() }, salt1)
        assertContentEquals(sample.getValue("x"), x)
        assertContentEquals(sample.getValue("M1"), PasswordSrp.checkWithHash(x, salt1, salt2, 3, p, sample.getValue("srpB"), fixedRandom(sample.getValue("a"))).m1)
        assertContentEquals(sample.getValue("x"), x)
    }

    @Test
    fun newPasswordExtendsSalt1By32RandomBytes() {
        val extra = ByteArray(32) { (it + 200).toByte() }
        val created = PasswordSrp.newPassword(password, salt1, salt2, 3, p, fixedRandom(extra))
        assertEquals(salt1.size + 32, created.salt1.size)
        assertContentEquals(salt1 + extra, created.salt1)
        assertContentEquals(PasswordSrp.verifier(PasswordSrp.passwordHash(password, created.salt1, salt2), 3, p), created.verifier)
        // the default random gives every new password its own salt
        val first = PasswordSrp.newPassword(password, salt1, salt2, 3, p).salt1
        val second = PasswordSrp.newPassword(password, salt1, salt2, 3, p).salt1
        assertFalse(first.contentEquals(second))
        assertFailsWith<SecurityCheckException> { PasswordSrp.newPassword(password, salt1, salt2, 2, p) }
    }

    @Test
    fun pbkdf2MatchesTheJdk() {
        // the jdk only takes char passwords, so compare on ascii
        val spec = PBEKeySpec("password".toCharArray(), "salt".encodeToByteArray(), 1000, 512)
        val expected = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA512").generateSecret(spec).encoded
        assertContentEquals(expected, PasswordSrp.pbkdf2Sha512("password".encodeToByteArray(), "salt".encodeToByteArray(), 1000))
    }

    @Test
    fun unsafeParametersAreRejected() {
        val x = sample.getValue("x")
        val b = sample.getValue("srpB")
        val random = SecureRandomSource()
        // KNOWN_SAFE_PRIME mod 8 != 7, so g = 2 does not generate the right subgroup
        assertFailsWith<SecurityCheckException> { PasswordSrp.checkWithHash(x, salt1, salt2, 2, p, b, random) }
        assertFailsWith<SecurityCheckException> { PasswordSrp.checkWithHash(x, salt1, salt2, 3, p, ByteArray(256), random) }
        assertFailsWith<SecurityCheckException> { PasswordSrp.checkWithHash(x, salt1, salt2, 3, p, p, random) }
        assertFailsWith<SecurityCheckException> { PasswordSrp.checkWithHash(x, salt1, salt2, 3, p.copyOf().also { it[255] = 1 }, b, random) }
        // srp_B equal to k*v leaves t = 0
        val kv = PasswordSrp.multiplier(3, p).multiply(unsignedBigInteger(PasswordSrp.verifier(x, 3, p))).mod(DhChecks.KNOWN_SAFE_PRIME)
        assertFailsWith<SecurityCheckException> { PasswordSrp.checkWithHash(x, salt1, salt2, 3, p, kv.toFixedBytes(256), random) }
        assertFailsWith<SecurityCheckException> { PasswordSrp.checkWithHash(x, salt1, salt2, 3, p, b, fixedRandom(ByteArray(256))) }
    }
}
