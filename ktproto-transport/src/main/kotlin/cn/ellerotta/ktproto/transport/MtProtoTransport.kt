package cn.ellerotta.ktproto.transport

import cn.ellerotta.ktproto.InternalKtprotoApi
import cn.ellerotta.ktproto.crypto.RandomSource
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** how long the handshake after the tcp connect may take: a socks5 proxy's own connect to the dc and a fake tls answer fit */
private const val HANDSHAKE_TIMEOUT_MILLIS = 10_000L

/**
 * settings of the transport layer; with a [proxy] every connection goes through it. [obfuscated] (the default) opens each
 * connection with the 64 random bytes of transport obfuscation and encrypts the stream, as telegram's apps do: a plain
 * transport starts with its protocol tag and shows each message's length and auth key id, a signature any dpi can match
 * (https://core.telegram.org/mtproto/mtproto-transports#transport-obfuscation). a [TransportProxy.Web] proxy needs the
 * process's [webTunnel], which carries its connections; without one they fail and no socket is opened instead
 */
public data class TransportOptions(
    val protocol: TransportProtocol = TransportProtocol.Intermediate,
    val obfuscated: Boolean = true,
    val proxy: TransportProxy? = null,
    val webTunnel: WebProxyTunnel? = null,
)

/**
 * a framed MTProto transport over one [Connection]: sends the protocol header (or the obfuscation init
 * payload) once, then frames every payload with the chosen [TransportCodec]
 */
@InternalKtprotoApi
public class MtProtoTransport private constructor(
    private val connection: Connection,
    private val codec: TransportCodec,
    // the server's end of a connection ([accept]): it reads the frames of a client, quick ack flags included
    private val server: Boolean = false,
) {
    private val writeLock = Mutex()

    @Volatile
    private var written = 0L

    /** the framing protocol in use */
    public val protocol: TransportProtocol get() = codec.protocol

    /**
     * sends one MTProto payload; safe to call from several coroutines. with [quickAck] the server answers with a quick ack
     * token once it took the payload, see https://core.telegram.org/mtproto/mtproto-transports#quick-ack
     */
    public suspend fun send(payload: ByteArray, quickAck: Boolean = false) {
        val frame = codec.encode(payload, quickAck)
        writeLock.withLock {
            connection.write(frame)
            written += frame.size
        }
    }

    /** server side: sends the quick ack [token] of a payload the client asked one for */
    public suspend fun sendQuickAck(token: Int) {
        val frame = codec.encodeQuickAck(token)
        writeLock.withLock { connection.write(frame) }
    }

    /** receives the next frame; on the server's end ([accept]) always a [TransportPacket.Payload] with its quick ack flag */
    public suspend fun receive(): TransportPacket = if (server) codec.readFromClient(connection) else codec.read(connection)

    /** bytes read from the network so far, also those of a frame still arriving; 0 when not known */
    public val bytesRead: Long get() = connection.bytesRead

    /** bytes of the frames whose write returned: the kernel or a vpn on the phone took them, which says nothing of their arrival */
    public val bytesWritten: Long get() = written

    /** closes the underlying connection */
    public fun close() {
        connection.close()
    }

    public companion object {
        /**
         * connects to [host]:[port] and performs the transport handshake (header or obfuscation payload).
         * through a socks5 [TransportOptions.proxy] the proxy connects to [host]:[port]; an mtproxy
         * connects to [dcId] itself (the handshake dc id: +10000 on test servers, negative for media)
         * with its secret's obfuscation, its framing and, for `ee` secrets, fake tls; a WEB proxy is the
         * same mtproxy obfuscation over a stream of [TransportOptions.webTunnel], no socket of [factory]. the
         * handshake after the tcp connect (socks5, fake tls) has [handshakeTimeoutMillis] in all, then the
         * connection is closed and [TransportClosedException] thrown
         */
        public suspend fun connect(
            host: String,
            port: Int,
            options: TransportOptions,
            factory: ConnectionFactory,
            random: RandomSource,
            dcId: Int = 0,
            handshakeTimeoutMillis: Long = HANDSHAKE_TIMEOUT_MILLIS,
        ): MtProtoTransport {
            val raw = when (val proxy = options.proxy) {
                null -> factory.connect(host, port)
                is TransportProxy.Web -> (options.webTunnel ?: throw TransportClosedException("a web proxy without a carrier")).open(proxy)
                else -> factory.connect(proxy.host, proxy.port)
            }
            val proxy = options.proxy
            try {
                return withTimeoutOrNull(handshakeTimeoutMillis) { handshake(raw, host, port, options, random, dcId) }
                    ?: throw TransportClosedException("no transport handshake with ${proxy?.let { "the proxy ${it.host}:${it.port}" } ?: "$host:$port"} within $handshakeTimeoutMillis ms")
            } catch (e: Throwable) {
                raw.close()
                throw e
            }
        }

        private suspend fun handshake(raw: Connection, host: String, port: Int, options: TransportOptions, random: RandomSource, dcId: Int): MtProtoTransport {
            val proxy = options.proxy
            if (proxy is TransportProxy.MtProxy) return throughMtProxy(raw, proxy.secret, options, random, dcId)
            if (proxy is TransportProxy.Web) return throughMtProxy(raw, proxy.secret, options, random, dcId)
            if (proxy is TransportProxy.Socks5) socks5Handshake(raw, host, port, proxy.username, proxy.password)
            val codec = TransportCodec.of(options.protocol, random)
            val connection = if (options.obfuscated) {
                ObfuscatedConnection.open(raw, tagOf(codec), random)
            } else {
                raw.write(codec.header)
                raw
            }
            return MtProtoTransport(connection, codec)
        }

        // https://core.telegram.org/mtproto/mtproto-transports#transport-obfuscation: dd and ee secrets need padded intermediate
        private suspend fun throughMtProxy(raw: Connection, secretText: String, options: TransportOptions, random: RandomSource, dcId: Int): MtProtoTransport {
            val secret = MtProxySecret.parse(secretText) ?: throw TransportClosedException("not an mtproxy secret")
            val domain = secret.domain
            val inner = if (domain != null) FakeTlsConnection.open(raw, secret.key, domain, random, (System.currentTimeMillis() / 1000).toInt()) else raw
            val codec = TransportCodec.of(if (secret.padded) TransportProtocol.PaddedIntermediate else options.protocol, random)
            return MtProtoTransport(ObfuscatedConnection.open(inner, tagOf(codec), random, dcId, secret.key), codec)
        }

        private fun tagOf(codec: TransportCodec): ByteArray = if (codec.header.size == 1) ByteArray(4) { codec.header[0] } else codec.header

        /** wraps an already prepared [connection] (used by the test server) */
        public fun wrap(connection: Connection, codec: TransportCodec): MtProtoTransport =
            MtProtoTransport(connection, codec)

        /**
         * server side: reads the client's header (plain or obfuscated) from [raw] and returns a transport for
         * the detected protocol
         */
        public suspend fun accept(raw: Connection, random: RandomSource): MtProtoTransport {
            val first = raw.readExactly(1)
            if (first[0] == 0xef.toByte()) return MtProtoTransport(raw, TransportCodec.Abridged(), server = true)
            val rest = raw.readExactly(3)
            val head = first + rest
            val tag = readIntLe(head)
            if (tag == 0xeeeeeeee.toInt()) return MtProtoTransport(raw, TransportCodec.Intermediate(), server = true)
            if (tag == 0xdddddddd.toInt()) return MtProtoTransport(raw, TransportCodec.PaddedIntermediate(random), server = true)
            // otherwise this is the start of an obfuscation init payload
            val replay = PrefixedConnection(head, raw)
            val (obfuscated, protocolTag) = ObfuscatedConnection.accept(replay)
            val codec = when (readIntLe(protocolTag)) {
                0xefefefef.toInt() -> TransportCodec.Abridged()
                0xeeeeeeee.toInt() -> TransportCodec.Intermediate()
                0xdddddddd.toInt() -> TransportCodec.PaddedIntermediate(random)
                else -> throw TransportClosedException("unknown protocol tag")
            }
            return MtProtoTransport(obfuscated, codec, server = true)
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
