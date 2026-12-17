package cn.ellerotta.ktproto.crypto

import cn.ellerotta.ktproto.InternalKtprotoApi
import java.nio.ByteBuffer

private const val BLOCK = 16

/**
 * AES in Infinite Garble Extension (IGE) mode, as used by MTProto, in one native call per buffer
 * see https://core.telegram.org/mtproto/description#defining-aes-key-and-initialization-vector
 */
@InternalKtprotoApi
public object AesIge {
    /** encrypts [data] (length must be a multiple of 16) with a 16/24/32 byte [key] */
    public fun encrypt(data: ByteArray, key: ByteArray, iv: ByteArray): ByteArray =
        data.copyOf().also { encryptInPlace(it, key, iv) }

    /** decrypts [data] (length must be a multiple of 16) with a 16/24/32 byte [key] */
    public fun decrypt(data: ByteArray, key: ByteArray, iv: ByteArray): ByteArray =
        data.copyOf().also { decryptInPlace(it, key, iv) }

    /** encrypts [data] in place, like [encrypt] */
    public fun encryptInPlace(data: ByteArray, key: ByteArray, iv: ByteArray) {
        process(true, data, key, iv)
    }

    /** decrypts [data] in place, like [decrypt] */
    public fun decryptInPlace(data: ByteArray, key: ByteArray, iv: ByteArray) {
        process(false, data, key, iv)
    }

    private fun process(encrypt: Boolean, data: ByteArray, key: ByteArray, iv: ByteArray) {
        require(data.size % BLOCK == 0) { "data length ${data.size} is not a multiple of 16" }
        require(iv.size == 2 * BLOCK) { "IGE iv must be 32 bytes" }
        require(key.size == 16 || key.size == 24 || key.size == 32) { "AES key must be 16, 24 or 32 bytes" }
        NativeCrypto.ige(encrypt, key, iv, data, 0, data.size)
    }
}

/**
 * stateful AES-256-CTR stream, used by transport obfuscation and cdn files: one native cipher for the whole stream
 * see https://core.telegram.org/mtproto/mtproto-transports#transport-obfuscation
 */
@InternalKtprotoApi
public class AesCtr(key: ByteArray, iv: ByteArray) {
    // the native state lives in memory the gc frees with this object
    private val state: ByteBuffer

    init {
        require(key.size == 32) { "AES-256-CTR key must be 32 bytes" }
        require(iv.size == BLOCK) { "AES-CTR iv must be 16 bytes" }
        state = ByteBuffer.allocateDirect(STATE_SIZE)
        NativeCrypto.ctrInit(state, key, iv)
    }

    /** encrypts or decrypts a copy of [data] (the operation is symmetric) and advances the counter */
    public fun process(data: ByteArray): ByteArray = data.copyOf().also { processInPlace(it) }

    /** encrypts or decrypts [length] bytes of [data] at [offset] in place and advances the counter */
    public fun processInPlace(data: ByteArray, offset: Int = 0, length: Int = data.size - offset) {
        require(offset >= 0 && length >= 0 && offset + length <= data.size) { "range $offset+$length outside ${data.size} bytes" }
        NativeCrypto.ctr(state, data, offset, length)
    }

    private companion object {
        val STATE_SIZE = NativeCrypto.ctrStateSize()
    }
}
