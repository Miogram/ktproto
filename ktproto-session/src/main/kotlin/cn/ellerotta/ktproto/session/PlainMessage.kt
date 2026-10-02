package cn.ellerotta.ktproto.session

import cn.ellerotta.ktproto.InternalKtprotoApi
import cn.ellerotta.ktproto.tl.TlReader
import cn.ellerotta.ktproto.tl.TlWriter

/**
 * An unencrypted message (https://core.telegram.org/mtproto/description#unencrypted-message):
 * `auth_key_id = 0` (8 bytes), `message_id` (8 bytes), `message_data_length` (4 bytes), data.
 */
@InternalKtprotoApi
public class PlainMessage(public val messageId: Long, public val body: ByteArray) {
    /** Serializes the message for the transport. */
    public fun encode(): ByteArray {
        val w = TlWriter(20 + body.size)
        w.writeLong(0L)
        w.writeLong(messageId)
        w.writeInt(body.size)
        w.writeRaw(body)
        return w.toByteArray()
    }

    public companion object {
        /**
         * Parses a plain message. Trailing bytes after `message_data_length` (padding of the
         * padded intermediate transport) are ignored.
         *
         * @throws MtProtoException if the message is malformed or encrypted.
         */
        public fun decode(payload: ByteArray): PlainMessage {
            if (payload.size < 20) throw MtProtoException("plain message too short: ${payload.size} bytes")
            val r = TlReader(payload)
            if (r.readLong() != 0L) throw MtProtoException("expected an unencrypted message")
            val messageId = r.readLong()
            val length = r.readInt()
            if (length < 0 || length > r.remaining || length % 4 != 0) {
                throw MtProtoException("invalid plain message length $length")
            }
            return PlainMessage(messageId, r.readRaw(length))
        }
    }
}
