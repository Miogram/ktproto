package cn.ellerotta.ktproto.testing

import cn.ellerotta.ktproto.transport.TransportClosedException
import cn.ellerotta.ktproto.transport.TransportProxy
import cn.ellerotta.ktproto.transport.WebFrame
import cn.ellerotta.ktproto.transport.WebFrames
import cn.ellerotta.ktproto.transport.WebProxyBridge
import cn.ellerotta.ktproto.transport.WebProxyCarrier
import cn.ellerotta.ktproto.transport.WebProxyCarrierListener
import cn.ellerotta.ktproto.transport.WebProxyCarriers
import cn.ellerotta.ktproto.transport.WebProxyProtocolException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * the relay of a WEB proxy with its bridge page and the carrier between them played in memory
 * (tproxy-server's PROTOCOL.md): [carriers] opens a carrier only for the
 * bridge url of [proxy] (any other capability is a visitor of the site, the page never answers), each carrier is a
 * relay session that welcomes a HELLO, and each stream opened in it a tcp connection to the mtproxy at [backendPort] on
 * loopback, with the protocol's credit both ways: the client's DATA is granted back once written to the backend, and
 * the backend is read only within the client's credit
 */
public class FakeWebProxyRelay(private val proxy: TransportProxy.Web, private val backendPort: Int) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sessions = CopyOnWriteArrayList<RelaySession>()

    /** carriers to this relay, what a [cn.ellerotta.ktproto.transport.WebProxyTunnel] opens */
    public val carriers: WebProxyCarriers = WebProxyCarriers { bridge, listener -> open(bridge, listener) }

    /** carriers opened so far */
    public val carriersOpened: AtomicInteger = AtomicInteger()

    /** carriers the client closed so far */
    public val carriersClosed: AtomicInteger = AtomicInteger()

    /** streams opened so far, in every session */
    public val streamsOpened: AtomicInteger = AtomicInteger()

    /** what the client did against the protocol, empty while it keeps to it */
    public val violations: MutableList<String> = CopyOnWriteArrayList()

    /** false: HELLO gets no WELCOME, like a relay that cannot reach its proxy */
    @Volatile
    public var welcomes: Boolean = true

    private suspend fun open(bridge: WebProxyBridge, listener: WebProxyCarrierListener): WebProxyCarrier {
        if (bridge.url != WebProxyBridge.of(proxy).url) throw TransportClosedException("the bridge page never answered: not this relay's capability")
        carriersOpened.incrementAndGet()
        return RelaySession(listener).also { sessions += it }
    }

    /** ends every session with a BYE, as a relay going down does */
    public fun bye(reason: String) {
        sessions.forEach { it.bye(reason) }
    }

    override fun close() {
        sessions.forEach { it.end() }
        scope.cancel()
    }

    private inner class RelaySession(private val listener: WebProxyCarrierListener) : WebProxyCarrier {
        private val inbox = Channel<List<ByteArray>>(Channel.UNLIMITED)
        private val streams = ConcurrentHashMap<Int, RelayStream>()
        private val seen = ConcurrentHashMap.newKeySet<Int>()
        private var welcomed = false

        @Volatile
        private var ended = false

        init {
            scope.launch {
                for (messages in inbox) {
                    for (message in messages) {
                        try {
                            WebFrames.decode(message).forEach(::handle)
                        } catch (e: WebProxyProtocolException) {
                            violations += e.message.orEmpty()
                            end()
                            listener.onFailure("the relay closed the session: ${e.message}")
                        }
                    }
                }
            }
        }

        override fun send(frames: List<ByteArray>) {
            if (!ended) inbox.trySend(frames)
        }

        override fun close() {
            carriersClosed.incrementAndGet()
            end()
        }

        fun end() {
            ended = true
            inbox.close()
            streams.values.forEach { it.close() }
            streams.clear()
        }

        fun bye(reason: String) {
            deliver(WebFrames.encode(WebFrames.BYE, 0, reason.toByteArray()))
            end()
        }

        fun deliver(frame: ByteArray) {
            if (!ended) listener.onMessage(frame)
        }

        private fun handle(frame: WebFrame) {
            if (ended) return
            if (frame.type == WebFrames.HELLO) {
                if (welcomed) throw WebProxyProtocolException("a second HELLO")
                welcomed = true
                if (welcomes) deliver(WebFrames.encode(WebFrames.WELCOME, 0))
                return
            }
            if (!welcomed) throw WebProxyProtocolException("$frame before HELLO")
            when (frame.type) {
                WebFrames.OPEN -> {
                    if (!seen.add(frame.streamId)) throw WebProxyProtocolException("stream ${frame.streamId} opened again")
                    streamsOpened.incrementAndGet()
                    RelayStream(frame.streamId).takeIf { it.live }?.let { streams[frame.streamId] = it }
                }
                WebFrames.DATA -> streams[frame.streamId]?.fromClient(frame.payload) ?: requireSeen(frame)
                WebFrames.WINDOW -> streams[frame.streamId]?.credited(WebFrames.credit(frame)) ?: requireSeen(frame)
                WebFrames.CLOSE -> streams.remove(frame.streamId)?.close() ?: requireSeen(frame)
                WebFrames.PONG -> Unit
                else -> throw WebProxyProtocolException("the client sent $frame")
            }
        }

        private fun requireSeen(frame: WebFrame) {
            if (frame.streamId !in seen) throw WebProxyProtocolException("$frame for a stream never opened")
        }

        /** one backend connection: what the client sends is written to it, what it sends is read within the client's credit */
        private inner class RelayStream(val id: Int) {
            private val socket = Socket()
            private val clientCredit = AtomicLong(WebFrames.INITIAL_WINDOW.toLong())
            private val creditCame = Channel<Unit>(Channel.CONFLATED)

            @Volatile
            private var closed = false

            val live: Boolean get() = !closed

            init {
                // on the session's io thread, so the client's first DATA finds the socket connected
                try {
                    socket.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), backendPort), 5_000)
                    socket.tcpNoDelay = true
                    scope.launch { readBackend() }
                } catch (_: IOException) {
                    ended()
                }
            }

            private suspend fun readBackend() {
                try {
                    val input = socket.getInputStream()
                    val buffer = ByteArray(WebFrames.MAX_DATA)
                    while (true) {
                        while (clientCredit.get() <= 0) creditCame.receive()
                        val read = input.read(buffer, 0, minOf(buffer.size.toLong(), clientCredit.get()).toInt())
                        if (read < 0) break
                        clientCredit.addAndGet(-read.toLong())
                        deliver(WebFrames.encode(WebFrames.DATA, id, buffer, 0, read))
                    }
                } catch (_: IOException) {
                    // the backend or the client closed
                }
                ended()
            }

            // the backend went away: the client hears CLOSE unless it closed the stream itself
            private fun ended() {
                if (!closed) {
                    closed = true
                    streams.remove(id)
                    deliver(WebFrames.encode(WebFrames.CLOSE, id))
                }
                runCatching { socket.close() }
            }

            fun fromClient(payload: ByteArray) {
                try {
                    socket.getOutputStream().write(payload)
                } catch (_: IOException) {
                    return
                }
                // credit goes back once the bytes reached the backend socket
                deliver(WebFrames.window(id, payload.size))
            }

            fun credited(delta: Long) {
                clientCredit.addAndGet(delta)
                creditCame.trySend(Unit)
            }

            fun close() {
                closed = true
                runCatching { socket.close() }
            }
        }
    }
}
