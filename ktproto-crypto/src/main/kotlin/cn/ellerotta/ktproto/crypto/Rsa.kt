package cn.ellerotta.ktproto.crypto

import cn.ellerotta.ktproto.InternalKtprotoApi
import cn.ellerotta.ktproto.tl.TlWriter
import java.math.BigInteger
import java.util.Base64

/** a server RSA public key, see https://core.telegram.org/mtproto/auth_key */
public class RsaPublicKey(
    public val modulus: BigInteger,
    public val exponent: BigInteger,
) {
    init {
        require(modulus.bitLength() == 2048) { "RSA modulus must be 2048 bits" }
    }

    /** key fingerprint as sent in `resPQ.server_public_key_fingerprints` */
    public val fingerprint: Long by lazy {
        val writer = TlWriter()
        writer.writeBytes(modulus.toUnsignedBytes())
        writer.writeBytes(exponent.toUnsignedBytes())
        sha1(writer.toByteArray()).readLongLe(12)
    }

    public companion object {
        /** parses a PKCS#1 `-----BEGIN RSA PUBLIC KEY-----` PEM block (DER `SEQUENCE { n, e }`); a malformed or truncated one throws [IllegalArgumentException] */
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

/** minimal DER reader for the two integers of a PKCS#1 public key */
private class DerReader(private val data: ByteArray) {
    private var pos = 0

    fun read(expectedTag: Int): ByteArray {
        require(pos < data.size && (data[pos].toInt() and 0xFF) == expectedTag) { "unexpected DER tag" }
        pos++
        var length = next()
        if (length and 0x80 != 0) {
            val count = length and 0x7F
            require(count in 1..3) { "unsupported DER length" }
            length = 0
            repeat(count) { length = (length shl 8) or next() }
        }
        require(length <= data.size - pos) { "truncated DER" }
        return data.copyOfRange(pos, pos + length).also { pos += length }
    }

    // a length byte past the end of a truncated pem fails like any other malformed key
    private fun next(): Int {
        require(pos < data.size) { "truncated DER" }
        return data[pos++].toInt() and 0xFF
    }
}

/** `RSA_PAD(data, server_public_key)` from step 4.1, see https://core.telegram.org/mtproto/auth_key: */
@InternalKtprotoApi
public fun rsaPad(data: ByteArray, key: RsaPublicKey, random: RandomSource): ByteArray {
    require(data.size <= 144) { "data for RSA_PAD must be at most 144 bytes, got ${data.size}" }
    val dataWithPadding = data + random.bytes(192 - data.size)
    val reversed = dataWithPadding.reversedArray()
    try {
        while (true) {
            val tempKey = random.bytes(32)
            val hash = sha256(tempKey, dataWithPadding)
            val dataWithHash = reversed + hash
            val aesEncrypted = AesIge.encrypt(dataWithHash, tempKey, ByteArray(32))
            val tempKeyXor = xor(tempKey, sha256(aesEncrypted))
            val keyAesEncrypted = tempKeyXor + aesEncrypted
            val value = BigInteger(1, keyAesEncrypted)
            // every one of them gives the plaintext back; the BigInteger cannot be zeroed
            for (part in arrayOf(tempKey, hash, dataWithHash, aesEncrypted, tempKeyXor, keyAesEncrypted)) part.fill(0)
            if (value >= key.modulus) continue
            return value.modPow(key.exponent, key.modulus).toFixedBytes(256)
        }
    } finally {
        dataWithPadding.fill(0)
        reversed.fill(0)
    }
}

/** server side inverse of [rsaPad] */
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
