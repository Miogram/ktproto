package cn.ellerotta.ktproto.crypto

import cn.ellerotta.ktproto.InternalKtprotoApi
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

private const val BLOCK = 16

/**
 * AES in Infinite Garble Extension (IGE) mode, as used by MTProto.
 *
 * The 32-byte [iv] holds the previous ciphertext block (bytes 0..15) and the previous plaintext
 * block (bytes 16..31). For each block: `c_i = E(p_i xor c_{i-1}) xor p_{i-1}`.
 * Built on the platform `AES/ECB/NoPadding` cipher, available on the JVM and on Android.
 *
 * See https://core.telegram.org/mtproto/description#defining-aes-key-and-initialization-vector.
 */
@InternalKtprotoApi
public object AesIge {
    /** Encrypts [data] (length must be a multiple of 16) with a 16/24/32 byte [key]. */
    public fun encrypt(data: ByteArray, key: ByteArray, iv: ByteArray): ByteArray =
        process(data, key, iv, encrypt = true)

    /** Decrypts [data] (length must be a multiple of 16) with a 16/24/32 byte [key]. */
    public fun decrypt(data: ByteArray, key: ByteArray, iv: ByteArray): ByteArray =
        process(data, key, iv, encrypt = false)

    private fun process(data: ByteArray, key: ByteArray, iv: ByteArray, encrypt: Boolean): ByteArray {
        require(data.size % BLOCK == 0) { "data length ${data.size} is not a multiple of 16" }
        require(iv.size == 2 * BLOCK) { "IGE iv must be 32 bytes" }
        val cipher = Cipher.getInstance("AES/ECB/NoPadding")
        cipher.init(if (encrypt) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"))
        // For encryption: prevOut = c_{i-1}, prevIn = p_{i-1}.
        // For decryption the roles swap: prevIn = c_{i-1}, prevOut = p_{i-1}.
        val prevCipher = iv.copyOfRange(0, BLOCK)
        val prevPlain = iv.copyOfRange(BLOCK, 2 * BLOCK)
        val out = ByteArray(data.size)
        val block = ByteArray(BLOCK)
        val transformed = ByteArray(BLOCK)
        var offset = 0
        while (offset < data.size) {
            if (encrypt) {
                for (i in 0 until BLOCK) block[i] = (data[offset + i].toInt() xor prevCipher[i].toInt()).toByte()
                cipher.update(block, 0, BLOCK, transformed, 0)
                for (i in 0 until BLOCK) {
                    val c = (transformed[i].toInt() xor prevPlain[i].toInt()).toByte()
                    out[offset + i] = c
                    prevPlain[i] = data[offset + i]
                    prevCipher[i] = c
                }
            } else {
                for (i in 0 until BLOCK) block[i] = (data[offset + i].toInt() xor prevPlain[i].toInt()).toByte()
                cipher.update(block, 0, BLOCK, transformed, 0)
                for (i in 0 until BLOCK) {
                    val p = (transformed[i].toInt() xor prevCipher[i].toInt()).toByte()
                    out[offset + i] = p
                    prevCipher[i] = data[offset + i]
                    prevPlain[i] = p
                }
            }
            offset += BLOCK
        }
        return out
    }
}

/**
 * Stateful AES-256-CTR stream, used by transport obfuscation. The counter continues across
 * calls, as required by https://core.telegram.org/mtproto/mtproto-transports#transport-obfuscation.
 */
@InternalKtprotoApi
public class AesCtr(key: ByteArray, iv: ByteArray) {
    private val cipher: Cipher = Cipher.getInstance("AES/CTR/NoPadding").apply {
        require(key.size == 32) { "AES-256-CTR key must be 32 bytes" }
        require(iv.size == BLOCK) { "AES-CTR iv must be 16 bytes" }
        init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
    }

    /** Encrypts or decrypts [data] (the operation is symmetric) and advances the counter. */
    public fun process(data: ByteArray): ByteArray = cipher.update(data) ?: ByteArray(0)
}
