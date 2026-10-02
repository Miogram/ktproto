package cn.ellerotta.ktproto.transport

import cn.ellerotta.ktproto.InternalKtprotoApi
import cn.ellerotta.ktproto.crypto.RandomSource

/**
 * MTProto transport protocols over TCP, see https://core.telegram.org/mtproto/mtproto-transports.
 */
public enum class TransportProtocol {
    /** One byte length (payload / 4), or `0x7f` + 3 bytes. Header `0xef`. */
    Abridged,

    /** Four byte little-endian length. Header `0xeeeeeeee`. */
    Intermediate,

    /** Four byte length of payload plus 0..15 random padding bytes. Header `0xdddddddd`. */
    PaddedIntermediate,
}

/** A frame received from the transport. */
@InternalKtprotoApi
public sealed interface TransportPacket {
    /** An MTProto payload. For the padded transport it may end with up to 15 padding bytes. */
    public class Payload(public val bytes: ByteArray) : TransportPacket

    /** A quick ack token (https://core.telegram.org/mtproto/mtproto-transports#quick-ack). */
    public data class QuickAck(val token: Int) : TransportPacket

    /**
     * A transport error: a packet holding a negative 32-bit code, for example -404 (auth key not
     * found) or -429 (transport flood).
     */
    public data class Error(val code: Int) : TransportPacket
}

/** Maximum accepted frame size; larger frames are treated as a protocol violation. */
internal const val MAX_PACKET_SIZE: Int = 16 * 1024 * 1024

/**
 * Framing of one transport protocol. Encoding and decoding are symmetric, so the same codec is
 * used by the client and by the in-process test server.
 */
@InternalKtprotoApi
public sealed class TransportCodec {
    /** Bytes the client sends once before the first frame. */
    public abstract val header: ByteArray

    /** The protocol this codec implements. */
    public abstract val protocol: TransportProtocol

    /** Frames [payload] (length must be a multiple of 4). */
    public abstract fun encode(payload: ByteArray, quickAck: Boolean = false): ByteArray

    /** Reads one frame from [connection]. */
    public abstract suspend fun read(connection: Connection): TransportPacket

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

    /** Abridged transport. */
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
                // Quick ack: 4 bytes sent byte-swapped, most significant byte first.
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
    }

    /** Intermediate transport. */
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
    }

    /** Padded intermediate transport, adds 0..15 random bytes after every payload. */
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
            checkLength(length)
            val data = connection.readExactly(length)
            if (length in 8..16 && readIntLe(data) == -1) {
                return TransportPacket.QuickAck(readIntLe(data, 4))
            }
            // A transport error is 4 bytes followed by at most 15 bytes of padding.
            return classify(data, maxErrorSize = 19)
        }
    }

    public companion object {
        /** Creates the codec for [protocol]. */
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
