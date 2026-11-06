package cn.ellerotta.ktproto.transport

import cn.ellerotta.ktproto.InternalKtprotoApi
import cn.ellerotta.ktproto.crypto.RandomSource
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** settings of the transport layer */
public data class TransportOptions(
    val protocol: TransportProtocol = TransportProtocol.Intermediate,
    val obfuscated: Boolean = false,
)

/**
 * a framed MTProto transport over one [Connection]: sends the protocol header (or the obfuscation init
 * payload) once, then frames every payload with the chosen [TransportCodec]
 */
@InternalKtprotoApi
public class MtProtoTransport private constructor(
    private val connection: Connection,
    private val codec: TransportCodec,
) {
    private val writeLock = Mutex()

    /** the framing protocol in use */
    public val protocol: TransportProtocol get() = codec.protocol

    /** sends one MTProto payload; safe to call from several coroutines */
    public suspend fun send(payload: ByteArray, quickAck: Boolean = false) {
        val frame = codec.encode(payload, quickAck)
        writeLock.withLock { connection.write(frame) }
    }

    /** receives the next frame */
    public suspend fun receive(): TransportPacket = codec.read(connection)

    /** bytes read from the network so far, also those of a frame still arriving; 0 when not known */
    public val bytesRead: Long get() = connection.bytesRead

    /** closes the underlying connection */
    public fun close() {
        connection.close()
    }

    public companion object {
        /** connects to [host]:[port] and performs the transport handshake (header or obfuscation payload) */
        public suspend fun connect(
            host: String,
            port: Int,
            options: TransportOptions,
            factory: ConnectionFactory,
            random: RandomSource,
        ): MtProtoTransport {
            val raw = factory.connect(host, port)
            try {
                val codec = TransportCodec.of(options.protocol, random)
                val connection = if (options.obfuscated) {
                    val tag = if (codec.header.size == 1) ByteArray(4) { codec.header[0] } else codec.header
                    ObfuscatedConnection.open(raw, tag, random)
                } else {
                    raw.write(codec.header)
                    raw
                }
                return MtProtoTransport(connection, codec)
            } catch (e: Throwable) {
                raw.close()
                throw e
            }
        }

        /** wraps an already prepared [connection] (used by the test server) */
        public fun wrap(connection: Connection, codec: TransportCodec): MtProtoTransport =
            MtProtoTransport(connection, codec)

        /**
         * server side: reads the client's header (plain or obfuscated) from [raw] and returns a transport for
         * the detected protocol
         */
        public suspend fun accept(raw: Connection, random: RandomSource): MtProtoTransport {
            val first = raw.readExactly(1)
            if (first[0] == 0xef.toByte()) return MtProtoTransport(raw, TransportCodec.Abridged())
            val rest = raw.readExactly(3)
            val head = first + rest
            val tag = readIntLe(head)
            if (tag == 0xeeeeeeee.toInt()) return MtProtoTransport(raw, TransportCodec.Intermediate())
            if (tag == 0xdddddddd.toInt()) return MtProtoTransport(raw, TransportCodec.PaddedIntermediate(random))
            // otherwise this is the start of an obfuscation init payload
            val replay = PrefixedConnection(head, raw)
            val (obfuscated, protocolTag) = ObfuscatedConnection.accept(replay)
            val codec = when (readIntLe(protocolTag)) {
                0xefefefef.toInt() -> TransportCodec.Abridged()
                0xeeeeeeee.toInt() -> TransportCodec.Intermediate()
                0xdddddddd.toInt() -> TransportCodec.PaddedIntermediate(random)
                else -> throw TransportClosedException("unknown protocol tag")
            }
            return MtProtoTransport(obfuscated, codec)
        }
    }
}

/** replays already consumed bytes before reading from [inner] */
private class PrefixedConnection(private var prefix: ByteArray, private val inner: Connection) : Connection {
    override suspend fun write(bytes: ByteArray) = inner.write(bytes)

    override suspend fun readExactly(count: Int): ByteArray {
        if (prefix.isEmpty()) return inner.readExactly(count)
        val fromPrefix = minOf(count, prefix.size)
        val head = prefix.copyOfRange(0, fromPrefix)
        prefix = prefix.copyOfRange(fromPrefix, prefix.size)
        return if (fromPrefix == count) head else head + inner.readExactly(count - fromPrefix)
    }

    override val bytesRead: Long get() = inner.bytesRead

    override fun close() = inner.close()
}
