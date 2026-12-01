package cn.ellerotta.ktproto.transport

import cn.ellerotta.ktproto.InternalKtprotoApi
import cn.ellerotta.ktproto.crypto.RandomSource

/** MTProto transport protocols over TCP, see https://core.telegram.org/mtproto/mtproto-transports */
public enum class TransportProtocol {
    /** one byte length (payload / 4), or `0x7f` + 3 bytes */
    Abridged,

    /** four byte little-endian length */
    Intermediate,

    /** four byte length of payload plus 0..15 random padding bytes */
    PaddedIntermediate,
}

/** a frame received from the transport */
@InternalKtprotoApi
public sealed interface TransportPacket {
    /** an MTProto payload; [quickAck]: a client's frame that asks for a quick ack (only on the server side) */
    public class Payload(public val bytes: ByteArray, public val quickAck: Boolean = false) : TransportPacket

    /** a quick ack token, see https://core.telegram.org/mtproto/mtproto-transports#quick-ack */
    public data class QuickAck(val token: Int) : TransportPacket

    /**
     * a transport error: a packet holding a negative 32-bit code, for example -404 (auth key not found) or
     * -429 (transport flood)
     */
    public data class Error(val code: Int) : TransportPacket
}

/** maximum accepted frame size; larger frames are treated as a protocol violation, smaller ones are read into a buffer that grows as the bytes arrive */
internal const val MAX_PACKET_SIZE: Int = 16 * 1024 * 1024

/** framing of one transport protocol */
@InternalKtprotoApi
public sealed class TransportCodec {
    /** bytes the client sends once before the first frame */
    public abstract val header: ByteArray

    /** the protocol this codec implements */
    public abstract val protocol: TransportProtocol

    /** frames [payload] (length must be a multiple of 4) */
    public abstract fun encode(payload: ByteArray, quickAck: Boolean = false): ByteArray

    /** reads one frame from [connection] */
    public abstract suspend fun read(connection: Connection): TransportPacket

    /** server side: reads one frame a client sent, with its quick ack flag */
    public abstract suspend fun readFromClient(connection: Connection): TransportPacket.Payload

    /** server side: the frame of a quick ack [token], see https://core.telegram.org/mtproto/mtproto-transports#quick-ack */
    public abstract fun encodeQuickAck(token: Int): ByteArray

    protected fun checkLength(length: Int) {
        if (length < 0 || length > MAX_PACKET_SIZE) throw TransportClosedException("invalid packet length $length")
    }

    protected fun classify(payload: ByteArray, maxErrorSize: Int): TransportPacket {
        if (payload.size in 4..maxErrorSize) {
            val code = (payload[0].toInt() and 0xFF) or ((payload[1].toInt() and 0xFF) shl 8) or
                ((payload[2].toInt() and 0xFF) shl 16) or ((payload[3].toInt() and 0xFF) shl 24)
            if (code < 0) return TransportPacket.Error(code)
        }
        return TransportPacket.Payload(payload)
    }

    /** abridged transport */
    public class Abridged : TransportCodec() {
        override val header: ByteArray get() = byteArrayOf(0xef.toByte())
        override val protocol: TransportProtocol get() = TransportProtocol.Abridged

        override fun encode(payload: ByteArray, quickAck: Boolean): ByteArray {
            require(payload.size % 4 == 0) { "abridged payload must be a multiple of 4 bytes" }
            val words = payload.size / 4
            val ack = if (quickAck) 0x80 else 0
            return if (words < 0x7f) {
                byteArrayOf((words or ack).toByte()) + payload
            } else {
                byteArrayOf(
                    (0x7f or ack).toByte(),
                    words.toByte(),
                    (words ushr 8).toByte(),
                    (words ushr 16).toByte(),
                ) + payload
            }
        }

        override suspend fun read(connection: Connection): TransportPacket {
            val first = connection.readExactly(1)[0].toInt() and 0xFF
            if (first and 0x80 != 0) {
                // quick ack: 4 bytes sent byte-swapped, most significant byte first
                val rest = connection.readExactly(3)
                val token = (first shl 24) or ((rest[0].toInt() and 0xFF) shl 16) or
                    ((rest[1].toInt() and 0xFF) shl 8) or (rest[2].toInt() and 0xFF)
                return TransportPacket.QuickAck(token)
            }
            val words = if (first < 0x7f) {
                first
            } else {
                val b = connection.readExactly(3)
                (b[0].toInt() and 0xFF) or ((b[1].toInt() and 0xFF) shl 8) or ((b[2].toInt() and 0xFF) shl 16)
            }
            checkLength(words * 4)
            return classify(connection.readExactly(words * 4), maxErrorSize = 4)
        }

        override suspend fun readFromClient(connection: Connection): TransportPacket.Payload {
            val first = connection.readExactly(1)[0].toInt() and 0xFF
            val short = first and 0x7f
            val words = if (short < 0x7f) {
                short
            } else {
                val b = connection.readExactly(3)
                (b[0].toInt() and 0xFF) or ((b[1].toInt() and 0xFF) shl 8) or ((b[2].toInt() and 0xFF) shl 16)
            }
            checkLength(words * 4)
            return TransportPacket.Payload(connection.readExactly(words * 4), quickAck = first and 0x80 != 0)
        }

        override fun encodeQuickAck(token: Int): ByteArray =
            byteArrayOf((token ushr 24).toByte(), (token ushr 16).toByte(), (token ushr 8).toByte(), token.toByte())
    }

    /** intermediate transport */
    public class Intermediate : TransportCodec() {
        override val header: ByteArray get() = byteArrayOf(0xee.toByte(), 0xee.toByte(), 0xee.toByte(), 0xee.toByte())
        override val protocol: TransportProtocol get() = TransportProtocol.Intermediate

        override fun encode(payload: ByteArray, quickAck: Boolean): ByteArray =
            intLe(payload.size or if (quickAck) Int.MIN_VALUE else 0) + payload

        override suspend fun read(connection: Connection): TransportPacket {
            val length = readIntLe(connection.readExactly(4))
            if (length < 0) return TransportPacket.QuickAck(length)
            checkLength(length)
            return classify(connection.readExactly(length), maxErrorSize = 4)
        }

        override suspend fun readFromClient(connection: Connection): TransportPacket.Payload {
            val raw = readIntLe(connection.readExactly(4))
            val length = raw and Int.MAX_VALUE
            checkLength(length)
            return TransportPacket.Payload(connection.readExactly(length), quickAck = raw < 0)
        }

        override fun encodeQuickAck(token: Int): ByteArray = intLe(token)
    }

    /** padded intermediate transport, adds 0..15 random bytes after every payload */
    public class PaddedIntermediate(private val random: RandomSource) : TransportCodec() {
        override val header: ByteArray get() = byteArrayOf(0xdd.toByte(), 0xdd.toByte(), 0xdd.toByte(), 0xdd.toByte())
        override val protocol: TransportProtocol get() = TransportProtocol.PaddedIntermediate

        override fun encode(payload: ByteArray, quickAck: Boolean): ByteArray {
            val padding = random.bytes(1)[0].toInt() and 0x0F
            val total = payload.size + padding
            return intLe(total or if (quickAck) Int.MIN_VALUE else 0) + payload + random.bytes(padding)
        }

        override suspend fun read(connection: Connection): TransportPacket {
            val length = readIntLe(connection.readExactly(4))
            // the token alone, as on intermediate (tdlib reads both transports alike)
            if (length < 0) return TransportPacket.QuickAck(length)
            checkLength(length)
            val data = connection.readExactly(length)
            if (length in 8..16 && readIntLe(data) == -1) {
                return TransportPacket.QuickAck(readIntLe(data, 4))
            }
            // a transport error is 4 bytes followed by at most 15 bytes of padding
            return classify(data, maxErrorSize = 19)
        }

        override suspend fun readFromClient(connection: Connection): TransportPacket.Payload {
            val raw = readIntLe(connection.readExactly(4))
            val length = raw and Int.MAX_VALUE
            checkLength(length)
            return TransportPacket.Payload(connection.readExactly(length), quickAck = raw < 0)
        }

        override fun encodeQuickAck(token: Int): ByteArray {
            val padding = random.bytes(1)[0].toInt() and 0x07
            return intLe(8 + padding) + intLe(-1) + intLe(token) + random.bytes(padding)
        }
    }

    public companion object {
        /** creates the codec for [protocol] */
        public fun of(protocol: TransportProtocol, random: RandomSource): TransportCodec = when (protocol) {
            TransportProtocol.Abridged -> Abridged()
            TransportProtocol.Intermediate -> Intermediate()
            TransportProtocol.PaddedIntermediate -> PaddedIntermediate(random)
        }
    }
}

internal fun intLe(value: Int): ByteArray =
    byteArrayOf(value.toByte(), (value ushr 8).toByte(), (value ushr 16).toByte(), (value ushr 24).toByte())

internal fun readIntLe(b: ByteArray, offset: Int = 0): Int =
    (b[offset].toInt() and 0xFF) or ((b[offset + 1].toInt() and 0xFF) shl 8) or
        ((b[offset + 2].toInt() and 0xFF) shl 16) or ((b[offset + 3].toInt() and 0xFF) shl 24)
