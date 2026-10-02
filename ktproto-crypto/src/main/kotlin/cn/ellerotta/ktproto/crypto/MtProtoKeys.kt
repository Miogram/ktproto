package cn.ellerotta.ktproto.crypto

import cn.ellerotta.ktproto.InternalKtprotoApi

/**
 * A 2048-bit MTProto authorization key.
 *
 * @property id `auth_key_id`: the 64 lower-order bits of SHA-1 of the key
 *   (https://core.telegram.org/mtproto/description#key-identifier-auth-key-id).
 * @property auxHash `auth_key_aux_hash`: the 64 higher-order bits of SHA-1 of the key
 *   (https://core.telegram.org/mtproto/auth_key, step 9).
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

    /** Returns a copy of the raw key, for persistent storage. */
    public fun toByteArray(): ByteArray = bytes.copyOf()

    /** Direct access for key derivation inside ktproto; never modify the returned array. */
    @InternalKtprotoApi
    public fun rawBytes(): ByteArray = bytes

    override fun equals(other: Any?): Boolean = other is AuthKey && constantTimeEquals(bytes, other.bytes)

    override fun hashCode(): Int = id.hashCode()

    override fun toString(): String = "AuthKey(id=${id.toULong().toString(16)})"
}

/**
 * Key derivation of MTProto 2.0 and of the auth key exchange.
 */
@InternalKtprotoApi
public object MtProtoKdf {
    /**
     * `msg_key = substr(SHA256(substr(auth_key, 88+x, 32) + plaintext), 8, 16)` where x = 0 for
     * client to server and 8 for server to client. [plaintext] includes the padding.
     *
     * See https://core.telegram.org/mtproto/description#defining-aes-key-and-initialization-vector.
     */
    public fun messageKey(authKey: AuthKey, plaintext: ByteArray, fromServer: Boolean): ByteArray =
        messageKeyLarge(authKey, plaintext, fromServer).copyOfRange(8, 24)

    /** Full SHA-256 used for `msg_key`; its first 4 bytes are the quick ack token. */
    public fun messageKeyLarge(authKey: AuthKey, plaintext: ByteArray, fromServer: Boolean): ByteArray {
        val x = if (fromServer) 8 else 0
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        digest.update(authKey.rawBytes(), 88 + x, 32)
        digest.update(plaintext)
        return digest.digest()
    }

    /**
     * Derives `aes_key` and `aes_iv` (32 bytes each) from the auth key and `msg_key`:
     * ```
     * sha256_a = SHA256(msg_key + substr(auth_key, x, 36))
     * sha256_b = SHA256(substr(auth_key, 40+x, 36) + msg_key)
     * aes_key = substr(sha256_a, 0, 8) + substr(sha256_b, 8, 16) + substr(sha256_a, 24, 8)
     * aes_iv  = substr(sha256_b, 0, 8) + substr(sha256_a, 8, 16) + substr(sha256_b, 24, 8)
     * ```
     */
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

    /**
     * Temporary AES key and IV of the auth key exchange (https://core.telegram.org/mtproto/auth_key, step 6):
     * ```
     * tmp_aes_key := SHA1(new_nonce + server_nonce) + substr(SHA1(server_nonce + new_nonce), 0, 12)
     * tmp_aes_iv := substr(SHA1(server_nonce + new_nonce), 12, 8) + SHA1(new_nonce + new_nonce) + substr(new_nonce, 0, 4)
     * ```
     */
    public fun handshakeKeyIv(newNonce: ByteArray, serverNonce: ByteArray): Pair<ByteArray, ByteArray> {
        val nnSn = sha1(newNonce, serverNonce)
        val snNn = sha1(serverNonce, newNonce)
        val nnNn = sha1(newNonce, newNonce)
        val key = nnSn + snNn.copyOfRange(0, 12)
        val iv = snNn.copyOfRange(12, 20) + nnNn + newNonce.copyOfRange(0, 4)
        return key to iv
    }

    /**
     * `new_nonce_hash1/2/3`: the 128 lower-order bits of SHA-1 of `new_nonce + [number] +
     * auth_key_aux_hash` (https://core.telegram.org/mtproto/auth_key, step 9).
     */
    public fun newNonceHash(newNonce: ByteArray, number: Int, authKey: AuthKey): ByteArray =
        sha1(newNonce, byteArrayOf(number.toByte()), longToBytesLe(authKey.auxHash)).copyOfRange(4, 20)

    /** Initial server salt: `substr(new_nonce, 0, 8) XOR substr(server_nonce, 0, 8)`. */
    public fun initialServerSalt(newNonce: ByteArray, serverNonce: ByteArray): Long =
        newNonce.readLongLe(0) xor serverNonce.readLongLe(0)
}
