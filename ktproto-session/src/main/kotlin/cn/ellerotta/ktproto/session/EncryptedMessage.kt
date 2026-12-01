package cn.ellerotta.ktproto.session

import cn.ellerotta.ktproto.InternalKtprotoApi
import cn.ellerotta.ktproto.crypto.AesIge
import cn.ellerotta.ktproto.crypto.AuthKey
import cn.ellerotta.ktproto.crypto.MtProtoKdf
import cn.ellerotta.ktproto.crypto.RandomSource
import cn.ellerotta.ktproto.crypto.constantTimeEquals
import cn.ellerotta.ktproto.crypto.readLongLe
import cn.ellerotta.ktproto.tl.TlReader
import cn.ellerotta.ktproto.tl.TlWriter

/**
 * a decrypted MTProto 2.0 message; [quickAckToken] is what the receiver of a payload sent with the quick ack flag answers
 * see https://core.telegram.org/mtproto/description#encrypted-message-encrypted-data
 */
@InternalKtprotoApi
public class DecryptedMessage(
    public val salt: Long,
    public val sessionId: Long,
    public val messageId: Long,
    public val seqNo: Int,
    public val body: ByteArray,
    public val quickAckToken: Int = 0,
)

/** an encrypted message and the quick ack token the server answers it with when it is sent with the quick ack flag */
@InternalKtprotoApi
public class EncryptedPayload(public val bytes: ByteArray, public val quickAckToken: Int)

/** thrown when an incoming encrypted message fails a check; the message must be discarded */
public class InvalidMessageException(message: String) : MtProtoException(message)

/** encryption and decryption of MTProto 2.0 messages, for both directions */
@InternalKtprotoApi
public object EncryptedMessages {
    private const val HEADER = 32
    private const val MIN_PADDING = 12
    private const val MAX_PADDING = 1024

    /** encrypts one message */
    public fun encrypt(
        authKey: AuthKey,
        salt: Long,
        sessionId: Long,
        messageId: Long,
        seqNo: Int,
        body: ByteArray,
        random: RandomSource,
        fromServer: Boolean,
        extraPaddingBlocks: Int = 0,
    ): ByteArray = encryptWithToken(authKey, salt, sessionId, messageId, seqNo, body, random, fromServer, extraPaddingBlocks).bytes

    /**
     * encrypts one message and gives its quick ack token: the first 32 bits of the sha-256 that `msg_key` is taken from, as a
     * little-endian int with the top bit set, see https://core.telegram.org/mtproto/mtproto-transports#quick-ack
     */
    public fun encryptWithToken(
        authKey: AuthKey,
        salt: Long,
        sessionId: Long,
        messageId: Long,
        seqNo: Int,
        body: ByteArray,
        random: RandomSource,
        fromServer: Boolean,
        extraPaddingBlocks: Int = 0,
    ): EncryptedPayload {
        require(body.size % 4 == 0) { "message body must be a multiple of 4 bytes" }
        require(extraPaddingBlocks in 0..62) { "extraPaddingBlocks out of range" }
        val unpadded = HEADER + body.size
        val padding = MIN_PADDING + (16 - (unpadded + MIN_PADDING) % 16) % 16 + 16 * extraPaddingBlocks
        val w = TlWriter(unpadded + padding)
        w.writeLong(salt)
        w.writeLong(sessionId)
        w.writeLong(messageId)
        w.writeInt(seqNo)
        w.writeInt(body.size)
        w.writeRaw(body)
        w.writeRaw(random.bytes(padding))
        val plaintext = w.toByteArray()
        val large = MtProtoKdf.messageKeyLarge(authKey, plaintext, fromServer)
        val msgKey = large.copyOfRange(8, 24)
        val (key, iv) = MtProtoKdf.aesKeyIv(authKey, msgKey, fromServer)
        val out = TlWriter(24 + plaintext.size)
        out.writeLong(authKey.id)
        out.writeRaw(msgKey)
        out.writeRaw(AesIge.encrypt(plaintext, key, iv))
        key.fill(0)
        iv.fill(0)
        return EncryptedPayload(out.toByteArray(), quickAckToken(large))
    }

    private fun quickAckToken(large: ByteArray): Int =
        ((large[0].toInt() and 0xFF) or ((large[1].toInt() and 0xFF) shl 8) or ((large[2].toInt() and 0xFF) shl 16) or
            ((large[3].toInt() and 0xFF) shl 24)) or Int.MIN_VALUE

    /** reads the `auth_key_id` of an encrypted payload, or null if it is too short */
    public fun authKeyIdOf(payload: ByteArray): Long? = if (payload.size >= 8) payload.readLongLe(0) else null

    /**
     * decrypts and verifies one message; only with [paddedTransport] are the 0 to 15 bytes after the last block dropped
     * see https://core.telegram.org/mtproto/security_guidelines#mtproto-encrypted-messages:
     */
    public fun decrypt(authKey: AuthKey, payload: ByteArray, fromServer: Boolean, paddedTransport: Boolean = false): DecryptedMessage {
        if (payload.size < 24 + HEADER + 16) throw InvalidMessageException("encrypted message too short")
        if (payload.readLongLe(0) != authKey.id) throw InvalidMessageException("unknown auth_key_id")
        val msgKey = payload.copyOfRange(8, 24)
        val encryptedLength = if (paddedTransport) (payload.size - 24) / 16 * 16 else payload.size - 24
        if (encryptedLength % 16 != 0) throw InvalidMessageException("encrypted data not a multiple of 16 bytes")
        val (key, iv) = MtProtoKdf.aesKeyIv(authKey, msgKey, fromServer)
        val plaintext = AesIge.decrypt(payload.copyOfRange(24, 24 + encryptedLength), key, iv)
        key.fill(0)
        iv.fill(0)
        val large = MtProtoKdf.messageKeyLarge(authKey, plaintext, fromServer)
        if (!constantTimeEquals(large.copyOfRange(8, 24), msgKey)) throw InvalidMessageException("msg_key mismatch")
        val r = TlReader(plaintext)
        val salt = r.readLong()
        val sessionId = r.readLong()
        val messageId = r.readLong()
        val seqNo = r.readInt()
        val length = r.readInt()
        val padding = plaintext.size - HEADER - length
        if (length < 0 || length % 4 != 0 || padding < MIN_PADDING || padding > MAX_PADDING) {
            throw InvalidMessageException("invalid message length $length")
        }
        val parity = (messageId and 1L) == 1L
        if (parity != fromServer) throw InvalidMessageException("msg_id has the wrong parity")
        return DecryptedMessage(salt, sessionId, messageId, seqNo, r.readRaw(length), quickAckToken(large))
    }
}
