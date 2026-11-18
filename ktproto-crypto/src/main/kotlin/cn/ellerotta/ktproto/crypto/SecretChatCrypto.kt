package cn.ellerotta.ktproto.crypto

import cn.ellerotta.ktproto.InternalKtprotoApi
import java.math.BigInteger
import java.security.MessageDigest

/**
 * mtproto 2.0 encryption of secret chat messages, the same key derivation as cloud messages with
 * the shared chat key in place of the auth key: x = 0 for messages from the chat's creator, 8 for
 * the other direction
 * see https://core.telegram.org/api/end-to-end#serialization-and-encryption-of-outgoing-messages
 */
@InternalKtprotoApi
public object SecretChatCrypto {
    /** size of a shared key, `pow(g_b, a) mod p` padded with leading zeros */
    public const val KEY_SIZE: Int = 256

    /** size of a key visualization: 16 bytes of sha1 and 20 bytes of sha256 */
    public const val VISUALIZATION_SIZE: Int = 36

    private const val MIN_PADDING = 12
    private const val MAX_PADDING = 1024
    private const val EXTRA_BLOCKS = 16
    private const val HEADER = 8 + 16

    /** `key_fingerprint`: the last 64 bits of sha1(key), the same value as an auth key id */
    public fun keyFingerprint(key: ByteArray): Long {
        require(key.size == KEY_SIZE) { "a secret chat key must be $KEY_SIZE bytes" }
        return sha1(key).readLongLe(12)
    }

    /**
     * what clients show to compare keys: the first 128 bits of sha1 of the [original] key and the
     * first 160 bits of sha256 of the key in use when the chat reached layer 46, the original one
     * for chats created at layer 46 or later
     * see https://core.telegram.org/api/end-to-end/pfs#key-visualization
     */
    public fun keyVisualization(original: ByteArray, layer46: ByteArray = original): ByteArray =
        sha1(original).copyOf(16) + sha256(layer46).copyOf(20)

    /**
     * encrypts [message], a serialized `decryptedMessageLayer`: key_fingerprint, msg_key and the
     * aes-ige ciphertext of its length, itself and 12 to 1024 random padding bytes.
     * [fromCreator] is true when the sender created the chat
     */
    public fun encrypt(key: ByteArray, message: ByteArray, fromCreator: Boolean, random: RandomSource = SecureRandomSource()): ByteArray {
        require(message.size % 4 == 0) { "a tl message is a multiple of 4 bytes" }
        val unpadded = 4 + message.size + MIN_PADDING
        val extra = (random.bytes(1)[0].toInt() and 0xFF) % EXTRA_BLOCKS
        val padding = MIN_PADDING + (16 - unpadded % 16) % 16 + 16 * extra
        val plain = ByteArray(4 + message.size + padding)
        writeIntLe(plain, 0, message.size)
        message.copyInto(plain, 4)
        random.bytes(padding).copyInto(plain, 4 + message.size)
        val authKey = AuthKey(key)
        try {
            val x8 = !fromCreator
            val msgKey = MtProtoKdf.messageKey(authKey, plain, fromServer = x8)
            val (aesKey, aesIv) = MtProtoKdf.aesKeyIv(authKey, msgKey, fromServer = x8)
            val encrypted = AesIge.encrypt(plain, aesKey, aesIv)
            aesKey.fill(0)
            aesIv.fill(0)
            return longToBytesLe(authKey.id) + msgKey + encrypted
        } finally {
            plain.fill(0)
            wipe(authKey)
        }
    }

    /** the key fingerprint [data] starts with, which tells the key it was encrypted with; null if it is too short */
    public fun fingerprintOf(data: ByteArray): Long? = if (data.size < 8) null else data.readLongLe(0)

    /**
     * decrypts [data] from [encrypt]; null if the fingerprint is not that of [key], msg_key does not
     * match the plaintext, or the length or padding is out of range. [fromCreator] is true when the
     * sender created the chat
     */
    public fun decrypt(key: ByteArray, data: ByteArray, fromCreator: Boolean): ByteArray? {
        if (data.size < HEADER + 16 || (data.size - HEADER) % 16 != 0) return null
        val authKey = AuthKey(key)
        try {
            if (data.readLongLe(0) != authKey.id) return null
            val msgKey = data.copyOfRange(8, HEADER)
            val x8 = !fromCreator
            val (aesKey, aesIv) = MtProtoKdf.aesKeyIv(authKey, msgKey, fromServer = x8)
            val plain = AesIge.decrypt(data.copyOfRange(HEADER, data.size), aesKey, aesIv)
            aesKey.fill(0)
            aesIv.fill(0)
            // msg_key covers the padding, so it is checked before anything else is read
            val expected = MtProtoKdf.messageKey(authKey, plain, fromServer = x8)
            val length = readIntLe(plain, 0)
            val padding = plain.size - 4 - length
            val ok = constantTimeEquals(expected, msgKey) && length >= 0 && length % 4 == 0 && padding in MIN_PADDING..MAX_PADDING
            val message = if (ok) plain.copyOfRange(4, 4 + length) else null
            plain.fill(0)
            return message
        } finally {
            wipe(authKey)
        }
    }

    /** zeroes the copy of the chat key an [AuthKey] made for one message; the caller's key is untouched */
    private fun wipe(authKey: AuthKey) {
        authKey.rawBytes().fill(0)
    }

    private fun writeIntLe(bytes: ByteArray, offset: Int, value: Int) {
        for (i in 0 until 4) bytes[offset + i] = (value ushr (8 * i)).toByte()
    }

    private fun readIntLe(bytes: ByteArray, offset: Int): Int =
        (0 until 4).fold(0) { acc, i -> acc or ((bytes[offset + i].toInt() and 0xFF) shl (8 * i)) }
}

/**
 * the diffie-hellman exchange of secret chats and of their re-keying, with the checks of the auth
 * key exchange: a safe 2048-bit prime, a generator of the subgroup of prime order, and public values
 * in `[2^(2048-64), p - 2^(2048-64)]`
 * see https://core.telegram.org/api/end-to-end#key-generation
 */
@InternalKtprotoApi
public object SecretChatDh {
    /** checks the `p` and `g` of `messages.getDhConfig`; throws [SecurityCheckException] */
    public fun checkParams(g: Int, prime: ByteArray) {
        DhChecks.checkDhParams(g, unsignedBigInteger(prime))
    }

    /**
     * a new private exponent `a` (256 bytes of [random] xor the server's [serverRandom], which must
     * not be used alone) with its public value `g_a = pow(g, a) mod p` as 256 bytes
     */
    public fun newExponent(g: Int, prime: ByteArray, serverRandom: ByteArray, random: RandomSource = SecureRandomSource()): Pair<ByteArray, ByteArray> {
        val p = unsignedBigInteger(prime)
        while (true) {
            val a = random.bytes(SecretChatCrypto.KEY_SIZE)
            for (i in a.indices) if (i < serverRandom.size) a[i] = (a[i].toInt() xor serverRandom[i].toInt()).toByte()
            val gA = BigInteger.valueOf(g.toLong()).modPow(unsignedBigInteger(a), p)
            // a value outside the safe range happens with probability 2^-64: draw again
            if (runCatching { DhChecks.checkPublicValue(gA, p, "g_a") }.isSuccess) return a to gA.toFixedBytes(SecretChatCrypto.KEY_SIZE)
            a.fill(0)
        }
    }

    /**
     * the shared key `pow(gB, a) mod p` as [SecretChatCrypto.KEY_SIZE] bytes after checking the
     * other side's public value [gB] (`g_a` or `g_b`); throws [SecurityCheckException]
     */
    public fun sharedKey(gB: ByteArray, a: ByteArray, prime: ByteArray): ByteArray {
        val p = unsignedBigInteger(prime)
        val value = unsignedBigInteger(gB)
        DhChecks.checkPublicValue(value, p, "g_b")
        return value.modPow(unsignedBigInteger(a), p).toFixedBytes(SecretChatCrypto.KEY_SIZE)
    }
}

/**
 * keys of files sent to secret chats: a random 256-bit aes key and iv per file, aes-256-ige over the
 * file padded to 16 bytes, and a 32-bit fingerprint that travels outside the encrypted message
 * see https://core.telegram.org/api/end-to-end#sending-encrypted-files
 */
@InternalKtprotoApi
public object SecretFileCrypto {
    /** `key_fingerprint` of a file: `substr(md5(key + iv), 0, 4) xor substr(md5(key + iv), 4, 4)`, as tl ints */
    public fun fingerprint(key: ByteArray, iv: ByteArray): Int {
        val digest = MessageDigest.getInstance("MD5")
        digest.update(key)
        digest.update(iv)
        val md5 = digest.digest()
        var value = 0
        for (i in 0 until 4) value = value or (((md5[i].toInt() xor md5[4 + i].toInt()) and 0xFF) shl (8 * i))
        return value
    }

    /** the encrypted size of a file of [size] bytes: the next multiple of 16 */
    public fun paddedSize(size: Long): Long = (size + 15) / 16 * 16

    /**
     * the iv that continues aes-ige after a chunk: its last [ciphertext] block and last [plaintext]
     * block, so a file is encrypted or decrypted part by part
     */
    public fun nextIv(ciphertext: ByteArray, plaintext: ByteArray): ByteArray {
        require(ciphertext.size == plaintext.size && ciphertext.size >= 16 && ciphertext.size % 16 == 0) { "chunks are whole blocks" }
        return ciphertext.copyOfRange(ciphertext.size - 16, ciphertext.size) + plaintext.copyOfRange(plaintext.size - 16, plaintext.size)
    }
}
