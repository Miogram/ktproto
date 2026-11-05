package cn.ellerotta.ktproto.crypto

import cn.ellerotta.ktproto.InternalKtprotoApi

/**
 * a 2048-bit MTProto authorization key
 * see https://core.telegram.org/mtproto/description#key-identifier-auth-key-id
 */
public class AuthKey(key: ByteArray) {
    private val bytes: ByteArray = key.copyOf()

    init {
        require(bytes.size == 256) { "auth key must be 256 bytes, got ${bytes.size}" }
    }

    public val id: Long
    public val auxHash: Long

    init {
        val hash = sha1(bytes)
        id = hash.readLongLe(12)
        auxHash = hash.readLongLe(0)
    }

    /** returns a copy of the raw key, for persistent storage */
    public fun toByteArray(): ByteArray = bytes.copyOf()

    /** direct access for key derivation inside ktproto; never modify the returned array */
    @InternalKtprotoApi
    public fun rawBytes(): ByteArray = bytes

    override fun equals(other: Any?): Boolean = other is AuthKey && constantTimeEquals(bytes, other.bytes)

    override fun hashCode(): Int = id.hashCode()

    // the id is derived from the key: no log shows it
    override fun toString(): String = "AuthKey(<hidden>)"
}

/** key derivation of MTProto 2.0 and of the auth key exchange */
@InternalKtprotoApi
public object MtProtoKdf {
    /**
     * `msg_key = substr(SHA256(substr(auth_key, 88+x, 32) + plaintext), 8, 16)` where x = 0 for client to
     * server and 8 for server to client
     * see https://core.telegram.org/mtproto/description#defining-aes-key-and-initialization-vector
     */
    public fun messageKey(authKey: AuthKey, plaintext: ByteArray, fromServer: Boolean): ByteArray =
        messageKeyLarge(authKey, plaintext, fromServer).copyOfRange(8, 24)

    /** full SHA-256 used for `msg_key`; its first 4 bytes are the quick ack token */
    public fun messageKeyLarge(authKey: AuthKey, plaintext: ByteArray, fromServer: Boolean): ByteArray {
        val x = if (fromServer) 8 else 0
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        digest.update(authKey.rawBytes(), 88 + x, 32)
        digest.update(plaintext)
        return digest.digest()
    }

    /** derives `aes_key` and `aes_iv` (32 bytes each) from the auth key and `msg_key` */
    public fun aesKeyIv(authKey: AuthKey, msgKey: ByteArray, fromServer: Boolean): Pair<ByteArray, ByteArray> {
        require(msgKey.size == 16) { "msg_key must be 16 bytes" }
        val x = if (fromServer) 8 else 0
        val key = authKey.rawBytes()
        // the key is hashed in place: copies of its slices would stay in the heap
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        digest.update(msgKey)
        digest.update(key, x, 36)
        val a = digest.digest()
        digest.update(key, 40 + x, 36)
        digest.update(msgKey)
        val b = digest.digest()
        val aesKey = ByteArray(32).also { a.copyInto(it, 0, 0, 8); b.copyInto(it, 8, 8, 24); a.copyInto(it, 24, 24, 32) }
        val aesIv = ByteArray(32).also { b.copyInto(it, 0, 0, 8); a.copyInto(it, 8, 8, 24); b.copyInto(it, 24, 24, 32) }
        a.fill(0)
        b.fill(0)
        return aesKey to aesIv
    }

    /**
     * `msg_key` of mtproto 1.0: the lower 128 bits of SHA1(plaintext without padding); only for the
     * binding message of `auth.bindTempAuthKey`, see https://core.telegram.org/mtproto/description_v1
     */
    public fun messageKeyV1(plaintext: ByteArray, length: Int = plaintext.size): ByteArray {
        val digest = java.security.MessageDigest.getInstance("SHA-1")
        digest.update(plaintext, 0, length)
        return digest.digest().copyOfRange(4, 20)
    }

    /** `aes_key` and `aes_iv` of mtproto 1.0 (sha1_a to sha1_d), see https://core.telegram.org/mtproto/description_v1 */
    public fun aesKeyIvV1(authKey: AuthKey, msgKey: ByteArray, fromServer: Boolean): Pair<ByteArray, ByteArray> {
        require(msgKey.size == 16) { "msg_key must be 16 bytes" }
        val x = if (fromServer) 8 else 0
        val key = authKey.rawBytes()
        val digest = java.security.MessageDigest.getInstance("SHA-1")
        digest.update(msgKey)
        digest.update(key, x, 32)
        val a = digest.digest()
        digest.update(key, 32 + x, 16)
        digest.update(msgKey)
        digest.update(key, 48 + x, 16)
        val b = digest.digest()
        digest.update(key, 64 + x, 32)
        digest.update(msgKey)
        val c = digest.digest()
        digest.update(msgKey)
        digest.update(key, 96 + x, 32)
        val d = digest.digest()
        val aesKey = ByteArray(32).also { a.copyInto(it, 0, 0, 8); b.copyInto(it, 8, 8, 20); c.copyInto(it, 20, 4, 16) }
        val aesIv = ByteArray(32).also { a.copyInto(it, 0, 8, 20); b.copyInto(it, 12, 0, 8); c.copyInto(it, 20, 16, 20); d.copyInto(it, 24, 0, 8) }
        for (part in arrayOf(a, b, c, d)) part.fill(0)
        return aesKey to aesIv
    }

    /** temporary AES key and IV of the auth key exchange, see https://core.telegram.org/mtproto/auth_key */
    public fun handshakeKeyIv(newNonce: ByteArray, serverNonce: ByteArray): Pair<ByteArray, ByteArray> {
        val nnSn = sha1(newNonce, serverNonce)
        val snNn = sha1(serverNonce, newNonce)
        val nnNn = sha1(newNonce, newNonce)
        val key = ByteArray(32).also { nnSn.copyInto(it, 0); snNn.copyInto(it, 20, 0, 12) }
        val iv = ByteArray(32).also { snNn.copyInto(it, 0, 12, 20); nnNn.copyInto(it, 8); newNonce.copyInto(it, 28, 0, 4) }
        for (part in arrayOf(nnSn, snNn, nnNn)) part.fill(0)
        return key to iv
    }

    /**
     * `new_nonce_hash1/2/3`: the 128 lower-order bits of SHA-1 of `new_nonce + [number] + auth_key_aux_hash`
     * see https://core.telegram.org/mtproto/auth_key
     */
    public fun newNonceHash(newNonce: ByteArray, number: Int, authKey: AuthKey): ByteArray =
        sha1(newNonce, byteArrayOf(number.toByte()), longToBytesLe(authKey.auxHash)).copyOfRange(4, 20)

    /** initial server salt: `substr(new_nonce, 0, 8) XOR substr(server_nonce, 0, 8)` */
    public fun initialServerSalt(newNonce: ByteArray, serverNonce: ByteArray): Long =
        newNonce.readLongLe(0) xor serverNonce.readLongLe(0)
}
