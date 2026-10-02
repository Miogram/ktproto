package cn.ellerotta.ktproto.crypto

import cn.ellerotta.ktproto.InternalKtprotoApi
import cn.ellerotta.ktproto.tl.TlWriter
import java.math.BigInteger
import java.util.Base64

/**
 * A server RSA public key.
 *
 * [fingerprint] is the 64 lower-order bits of SHA-1 of the bare TL serialization
 * `rsa_public_key n:string e:string`, as defined on
 * https://core.telegram.org/mtproto/auth_key (step 2).
 */
public class RsaPublicKey(
    public val modulus: BigInteger,
    public val exponent: BigInteger,
) {
    init {
        require(modulus.bitLength() == 2048) { "RSA modulus must be 2048 bits" }
    }

    /** Key fingerprint as sent in `resPQ.server_public_key_fingerprints`. */
    public val fingerprint: Long by lazy {
        val writer = TlWriter()
        writer.writeBytes(modulus.toUnsignedBytes())
        writer.writeBytes(exponent.toUnsignedBytes())
        sha1(writer.toByteArray()).readLongLe(12)
    }

    public companion object {
        /**
         * Parses a PKCS#1 `-----BEGIN RSA PUBLIC KEY-----` PEM block (DER `SEQUENCE { n, e }`).
         */
        public fun fromPem(pem: String): RsaPublicKey {
            val base64 = pem.lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("-----") }
                .joinToString("")
            val der = Base64.getDecoder().decode(base64)
            val reader = DerReader(der)
            val sequence = DerReader(reader.read(0x30))
            val n = BigInteger(1, sequence.read(0x02))
            val e = BigInteger(1, sequence.read(0x02))
            return RsaPublicKey(n, e)
        }
    }
}

/** Minimal DER reader for the two integers of a PKCS#1 public key. */
private class DerReader(private val data: ByteArray) {
    private var pos = 0

    fun read(expectedTag: Int): ByteArray {
        require(pos < data.size && (data[pos].toInt() and 0xFF) == expectedTag) { "unexpected DER tag" }
        pos++
        var length = data[pos++].toInt() and 0xFF
        if (length and 0x80 != 0) {
            val count = length and 0x7F
            require(count in 1..3) { "unsupported DER length" }
            length = 0
            repeat(count) { length = (length shl 8) or (data[pos++].toInt() and 0xFF) }
        }
        require(pos + length <= data.size) { "truncated DER" }
        return data.copyOfRange(pos, pos + length).also { pos += length }
    }
}

/**
 * `RSA_PAD(data, server_public_key)` from step 4.1 of
 * https://core.telegram.org/mtproto/auth_key: random padding to 192 bytes, byte reversal,
 * SHA-256 with a random temporary key, AES-256-IGE with zero IV, key masking, and textbook RSA
 * on the 256-byte result. The temporary key is regenerated while the result is not smaller than
 * the modulus.
 *
 * @param data TL serialized `p_q_inner_data_*`, at most 144 bytes.
 * @return exactly 256 bytes.
 */
@InternalKtprotoApi
public fun rsaPad(data: ByteArray, key: RsaPublicKey, random: RandomSource): ByteArray {
    require(data.size <= 144) { "data for RSA_PAD must be at most 144 bytes, got ${data.size}" }
    val dataWithPadding = data + random.bytes(192 - data.size)
    val reversed = dataWithPadding.reversedArray()
    while (true) {
        val tempKey = random.bytes(32)
        val dataWithHash = reversed + sha256(tempKey, dataWithPadding)
        val aesEncrypted = AesIge.encrypt(dataWithHash, tempKey, ByteArray(32))
        val tempKeyXor = xor(tempKey, sha256(aesEncrypted))
        val keyAesEncrypted = tempKeyXor + aesEncrypted
        val value = BigInteger(1, keyAesEncrypted)
        if (value >= key.modulus) continue
        return value.modPow(key.exponent, key.modulus).toFixedBytes(256)
    }
}

/**
 * Server side inverse of [rsaPad]. Used by the in-process test server.
 *
 * @return the 192-byte `data_with_padding`.
 * @throws SecurityCheckException if the embedded hash does not match.
 */
@InternalKtprotoApi
public fun rsaUnpad(encrypted: ByteArray, modulus: BigInteger, privateExponent: BigInteger): ByteArray {
    require(encrypted.size == 256) { "RSA_PAD output must be 256 bytes" }
    val keyAesEncrypted = BigInteger(1, encrypted).modPow(privateExponent, modulus).toFixedBytes(256)
    val tempKeyXor = keyAesEncrypted.copyOfRange(0, 32)
    val aesEncrypted = keyAesEncrypted.copyOfRange(32, 256)
    val tempKey = xor(tempKeyXor, sha256(aesEncrypted))
    val dataWithHash = AesIge.decrypt(aesEncrypted, tempKey, ByteArray(32))
    val dataWithPadding = dataWithHash.copyOfRange(0, 192).reversedArray()
    val hash = dataWithHash.copyOfRange(192, 224)
    if (!constantTimeEquals(hash, sha256(tempKey, dataWithPadding))) {
        throw SecurityCheckException("RSA_PAD hash mismatch")
    }
    return dataWithPadding
}
