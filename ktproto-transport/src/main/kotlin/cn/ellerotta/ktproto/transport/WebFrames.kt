package cn.ellerotta.ktproto.transport

import cn.ellerotta.ktproto.InternalKtprotoApi
import java.io.IOException

/** a WEB proxy peer broke the shared frame protocol: the carrier session ends */
public class WebProxyProtocolException(message: String) : IOException(message)

/** one shared frame of a WEB proxy carrier: [type], the 24 bit [streamId] (0 for the session's own frames) and its [payload] */
@InternalKtprotoApi
public class WebFrame(public val type: Int, public val streamId: Int, public val payload: ByteArray) {
    /** the type's name and the stream, never the payload */
    override fun toString(): String = "${WebFrames.name(type)}(stream=$streamId, ${payload.size} bytes)"
}

/**
 * the shared frames of a WEB proxy carrier, `type:u8 | stream_id:u24 | payload_length:u32 | payload`, big endian
 * (tproxy-server's PROTOCOL.md, "shared frames"): what the app and the
 * relay say to each other through the bridge page, which never reads them
 */
@InternalKtprotoApi
public object WebFrames {
    /** client to relay, nonzero stream, empty: a new stream, one tcp connection to the relay's mtproxy */
    public const val OPEN: Int = 0x01

    /** both ways, nonzero stream: opaque bytes, never empty */
    public const val DATA: Int = 0x02

    /** both ways, nonzero stream, empty: the stream ends at once, what is queued on either side is dropped */
    public const val CLOSE: Int = 0x03

    /** both ways, nonzero stream: a nonzero u32 of credit for more DATA */
    public const val WINDOW: Int = 0x04

    /** relay to client, stream 0: an echo token */
    public const val PING: Int = 0x05

    /** client to relay, stream 0: the exact token of a PING */
    public const val PONG: Int = 0x06

    /** client to relay, stream 0: the byte 1, the first frame of a carrier session */
    public const val HELLO: Int = 0x10

    /** relay to client, stream 0, empty: streams may open */
    public const val WELCOME: Int = 0x11

    /** relay to client, stream 0: the session ends, with an optional short reason */
    public const val BYE: Int = 0x1f

    /** the largest payload of any frame */
    public const val MAX_PAYLOAD: Int = 1 shl 20

    /** the largest DATA a side sends: the relay's chunk size */
    public const val MAX_DATA: Int = 64 * 1024

    /** the most frames one carrier message holds */
    public const val MAX_FRAMES: Int = 4096

    /** the credit each stream starts with in each direction */
    public const val INITIAL_WINDOW: Int = 4 shl 20

    /** the largest stream id */
    public const val MAX_STREAM_ID: Int = 0xffffff

    /** the longest reason a BYE carries */
    public const val MAX_BYE: Int = 1024

    private const val HEADER = 8

    /** one encoded frame of [type] on [streamId] with [length] bytes of [payload] from [from] */
    public fun encode(type: Int, streamId: Int, payload: ByteArray = EMPTY, from: Int = 0, length: Int = payload.size - from): ByteArray {
        require(streamId in 0..MAX_STREAM_ID && length in 0..MAX_PAYLOAD)
        val frame = ByteArray(HEADER + length)
        frame[0] = type.toByte()
        frame[1] = (streamId ushr 16).toByte()
        frame[2] = (streamId ushr 8).toByte()
        frame[3] = streamId.toByte()
        frame[4] = (length ushr 24).toByte()
        frame[5] = (length ushr 16).toByte()
        frame[6] = (length ushr 8).toByte()
        frame[7] = length.toByte()
        payload.copyInto(frame, HEADER, from, from + length)
        return frame
    }

    /** a WINDOW frame granting [delta] bytes more on [streamId] */
    public fun window(streamId: Int, delta: Int): ByteArray = encode(WINDOW, streamId, u32(delta))

    /** the u32 credit of a WINDOW payload */
    public fun credit(frame: WebFrame): Long = readU32(frame.payload, 0)

    /**
     * the frames of one carrier message, each one checked for its own shape: a known type, a stream id of its kind,
     * the payload its type allows; an empty message, a cut frame, more than [MAX_FRAMES] or a payload over
     * [MAX_PAYLOAD] fail with [WebProxyProtocolException]. which side may send a type is for the reader to check
     */
    public fun decode(message: ByteArray): List<WebFrame> {
        if (message.isEmpty()) throw WebProxyProtocolException("an empty carrier message")
        val frames = ArrayList<WebFrame>()
        var at = 0
        while (at < message.size) {
            if (frames.size == MAX_FRAMES) throw WebProxyProtocolException("more than $MAX_FRAMES frames in one message")
            if (message.size - at < HEADER) throw WebProxyProtocolException("a cut frame header")
            val type = message[at].toInt() and 0xff
            val stream = ((message[at + 1].toInt() and 0xff) shl 16) or ((message[at + 2].toInt() and 0xff) shl 8) or (message[at + 3].toInt() and 0xff)
            val length = readU32(message, at + 4)
            if (length > MAX_PAYLOAD) throw WebProxyProtocolException("a payload of $length bytes")
            val start = at + HEADER
            if (message.size - start < length) throw WebProxyProtocolException("a cut frame")
            val frame = WebFrame(type, stream, message.copyOfRange(start, start + length.toInt()))
            check(frame)
            frames += frame
            at = start + length.toInt()
        }
        return frames
    }

    private fun check(frame: WebFrame) {
        val size = frame.payload.size
        val ok = when (frame.type) {
            OPEN, CLOSE -> frame.streamId != 0 && size == 0
            DATA -> frame.streamId != 0 && size > 0
            WINDOW -> frame.streamId != 0 && size == 4 && readU32(frame.payload, 0) != 0L
            PING, PONG -> frame.streamId == 0
            HELLO -> frame.streamId == 0 && size == 1 && frame.payload[0] == 1.toByte()
            WELCOME -> frame.streamId == 0 && size == 0
            BYE -> frame.streamId == 0 && size <= MAX_BYE
            else -> throw WebProxyProtocolException("unknown frame type 0x${frame.type.toString(16)}")
        }
        if (!ok) throw WebProxyProtocolException("a malformed $frame")
    }

    /** the name of [type] for logs */
    public fun name(type: Int): String = when (type) {
        OPEN -> "OPEN"
        DATA -> "DATA"
        CLOSE -> "CLOSE"
        WINDOW -> "WINDOW"
        PING -> "PING"
        PONG -> "PONG"
        HELLO -> "HELLO"
        WELCOME -> "WELCOME"
        BYE -> "BYE"
        else -> "0x${type.toString(16)}"
    }

    private val EMPTY = ByteArray(0)

    private fun u32(value: Int): ByteArray = byteArrayOf((value ushr 24).toByte(), (value ushr 16).toByte(), (value ushr 8).toByte(), value.toByte())

    private fun readU32(bytes: ByteArray, at: Int): Long =
        ((bytes[at].toLong() and 0xff) shl 24) or ((bytes[at + 1].toLong() and 0xff) shl 16) or ((bytes[at + 2].toLong() and 0xff) shl 8) or (bytes[at + 3].toLong() and 0xff)
}
