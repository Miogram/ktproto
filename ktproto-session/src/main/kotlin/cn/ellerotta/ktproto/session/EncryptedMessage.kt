package cn.ellerotta.ktproto.session

import cn.ellerotta.ktproto.InternalKtprotoApi
import cn.ellerotta.ktproto.crypto.AuthKey
import cn.ellerotta.ktproto.crypto.MessageCipher
import cn.ellerotta.ktproto.crypto.RandomSource
import cn.ellerotta.ktproto.crypto.readLongLe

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
        // auth_key_id, room for msg_key, then the plaintext, encrypted in place
        val out = ByteArray(MessageCipher.HEAD + unpadded + padding)
        writeLongLe(out, 0, authKey.id)
        writeLongLe(out, 24, salt)
        writeLongLe(out, 32, sessionId)
        writeLongLe(out, 40, messageId)
        writeIntLe(out, 48, seqNo)
        writeIntLe(out, 52, body.size)
        body.copyInto(out, MessageCipher.HEAD + HEADER)
        random.bytes(padding).copyInto(out, MessageCipher.HEAD + unpadded)
        val token = MessageCipher.seal(authKey.rawBytes(), fromServer, out)
        return EncryptedPayload(out, token)
    }

    private fun writeLongLe(bytes: ByteArray, offset: Int, value: Long) {
        for (i in 0 until 8) bytes[offset + i] = (value ushr (8 * i)).toByte()
    }

    private fun writeIntLe(bytes: ByteArray, offset: Int, value: Int) {
        for (i in 0 until 4) bytes[offset + i] = (value ushr (8 * i)).toByte()
    }

    private fun readIntLe(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or ((bytes[offset + 3].toInt() and 0xFF) shl 24)

    /** reads the `auth_key_id` of an encrypted payload, or null if it is too short */
    public fun authKeyIdOf(payload: ByteArray): Long? = if (payload.size >= 8) payload.readLongLe(0) else null

    /**
     * decrypts and verifies one message; only with [paddedTransport] are the 0 to 15 bytes after the last block dropped
     * see https://core.telegram.org/mtproto/security_guidelines#mtproto-encrypted-messages:
     */
    public fun decrypt(authKey: AuthKey, payload: ByteArray, fromServer: Boolean, paddedTransport: Boolean = false): DecryptedMessage {
        if (payload.size < MessageCipher.HEAD + HEADER + 16) throw InvalidMessageException("encrypted message too short")
        if (payload.readLongLe(0) != authKey.id) throw InvalidMessageException("unknown auth_key_id")
        val encryptedLength = if (paddedTransport) (payload.size - MessageCipher.HEAD) / 16 * 16 else payload.size - MessageCipher.HEAD
        if (encryptedLength % 16 != 0) throw InvalidMessageException("encrypted data not a multiple of 16 bytes")
        // salt, session_id, msg_id, seq_no (the header without its length), then the quick ack token
        val header = ByteArray(HEADER)
        val body = MessageCipher.open(authKey.rawBytes(), fromServer, payload, encryptedLength, header, wholeWords = true)
            ?: throw InvalidMessageException("msg_key mismatch or invalid message length")
        val messageId = header.readLongLe(16)
        val parity = (messageId and 1L) == 1L
        if (parity != fromServer) throw InvalidMessageException("msg_id has the wrong parity")
        return DecryptedMessage(header.readLongLe(0), header.readLongLe(8), messageId, readIntLe(header, 24), body, readIntLe(header, 28))
    }
}
