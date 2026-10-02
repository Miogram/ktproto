package cn.ellerotta.ktproto.session

import cn.ellerotta.ktproto.InternalKtprotoApi
import cn.ellerotta.ktproto.tl.TlReader
import cn.ellerotta.ktproto.tl.TlWriter

/** an unencrypted message, see https://core.telegram.org/mtproto/description#unencrypted-message */
@InternalKtprotoApi
public class PlainMessage(public val messageId: Long, public val body: ByteArray) {
    /** serializes the message for the transport */
    public fun encode(): ByteArray {
        val w = TlWriter(20 + body.size)
        w.writeLong(0L)
        w.writeLong(messageId)
        w.writeInt(body.size)
        w.writeRaw(body)
        return w.toByteArray()
    }

    public companion object {
        /** parses a plain message */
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
