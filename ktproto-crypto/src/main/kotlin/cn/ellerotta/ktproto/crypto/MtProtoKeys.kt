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

    override fun toString(): String = "AuthKey(id=${id.toULong().toString(16)})"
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
        val a = sha256(msgKey, key.copyOfRange(x, x + 36))
        val b = sha256(key.copyOfRange(40 + x, 40 + x + 36), msgKey)
        val aesKey = a.copyOfRange(0, 8) + b.copyOfRange(8, 24) + a.copyOfRange(24, 32)
        val aesIv = b.copyOfRange(0, 8) + a.copyOfRange(8, 24) + b.copyOfRange(24, 32)
        return aesKey to aesIv
    }

    /** temporary AES key and IV of the auth key exchange, see https://core.telegram.org/mtproto/auth_key */
    public fun handshakeKeyIv(newNonce: ByteArray, serverNonce: ByteArray): Pair<ByteArray, ByteArray> {
        val nnSn = sha1(newNonce, serverNonce)
        val snNn = sha1(serverNonce, newNonce)
        val nnNn = sha1(newNonce, newNonce)
        val key = nnSn + snNn.copyOfRange(0, 12)
        val iv = snNn.copyOfRange(12, 20) + nnNn + newNonce.copyOfRange(0, 4)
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
