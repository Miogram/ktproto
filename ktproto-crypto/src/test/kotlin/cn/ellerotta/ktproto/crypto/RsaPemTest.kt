package cn.ellerotta.ktproto.crypto

import java.math.BigInteger
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** pem keys come from `help.getCdnConfig` too: a truncated one fails with IllegalArgumentException, never reads past its end */
class RsaPemTest {
    private val modulus = BigInteger.ONE.shiftLeft(2047).add(BigInteger.valueOf(12345))
    private val exponent = BigInteger.valueOf(65537)

    private fun der(tag: Int, content: ByteArray): ByteArray {
        val length = content.size
        val header = when {
            length < 0x80 -> byteArrayOf(length.toByte())
            length < 0x100 -> byteArrayOf(0x81.toByte(), length.toByte())
            else -> byteArrayOf(0x82.toByte(), (length shr 8).toByte(), length.toByte())
        }
        return byteArrayOf(tag.toByte()) + header + content
    }

    private fun pem(der: ByteArray) =
        "-----BEGIN RSA PUBLIC KEY-----\n${Base64.getMimeEncoder().encodeToString(der)}\n-----END RSA PUBLIC KEY-----"

    private val key = der(0x30, der(0x02, modulus.toByteArray()) + der(0x02, exponent.toByteArray()))

    @Test
    fun aWholeKeyParses() {
        val parsed = RsaPublicKey.fromPem(pem(key))
        assertEquals(modulus, parsed.modulus)
        assertEquals(exponent, parsed.exponent)
    }

    @Test
    fun everyTruncationFailsAsAMalformedKey() {
        // cut inside a length (after a tag, inside 0x82 xx xx) used to throw ArrayIndexOutOfBoundsException
        for (cut in 1 until key.size) {
            assertFailsWith<IllegalArgumentException>("cut at $cut") { RsaPublicKey.fromPem(pem(key.copyOf(cut))) }
        }
    }
}
