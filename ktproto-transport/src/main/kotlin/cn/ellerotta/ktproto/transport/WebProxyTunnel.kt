package cn.ellerotta.ktproto.transport

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/**
 * the app's end of one carrier session to a WEB proxy's bridge page, e.g. a hidden web view: what it is given goes
 * to the page, what the page posts goes to its [WebProxyCarrierListener]
 * (tproxy-server's PROTOCOL.md, "client to bridge boundary")
 */
public interface WebProxyCarrier {
    /** hands [frames], each one complete shared frame, to the page in this order; never blocks and never calls the listener back from inside */
    public fun send(frames: List<ByteArray>)

    /** ends the carrier: the page is asked to close its relay session, and the listener hears nothing more */
    public fun close()
}

/** what a [WebProxyCarrier] reports */
public interface WebProxyCarrierListener {
    /** one or more complete shared frames the page posted */
    public fun onMessage(frames: ByteArray)

    /** the carrier broke (the page failed or left, its renderer died, it stopped answering): every stream through it ends */
    public fun onFailure(reason: String)
}

/** opens carriers, one at a time */
public fun interface WebProxyCarriers {
    /**
     * opens a carrier to [bridge]'s page and returns once the page proved it is that page (its boundary is
     * authenticated); throws a [TransportClosedException] when it cannot. cancelling it gives the carrier up
     */
    public suspend fun open(bridge: WebProxyBridge, listener: WebProxyCarrierListener): WebProxyCarrier
}

/** what a [WebProxyTunnel] is doing, for a settings screen */
public sealed interface WebProxyState {
    /** no carrier: no WEB proxy in use, or nothing went through it for a while */
    public data object Idle : WebProxyState

    /** a carrier to [proxy] starts, or starts again after one broke */
    public data class Connecting(val proxy: TransportProxy.Web) : WebProxyState

    /** the relay of [proxy] welcomed the carrier: connections go through it */
    public data class Connected(val proxy: TransportProxy.Web) : WebProxyState

    /** carriers to [proxy] failed several times in a row, the last one for [reason]; it is tried again with the next connection */
    public data class Failed(val proxy: TransportProxy.Web, val reason: String) : WebProxyState
}

/**
 * the deadlines of a [WebProxyTunnel]: a carrier has [startupMillis] from its start to the relay's welcome; after a
 * failure the next one waits [firstRetryMillis], doubled for each failure in a row up to [maxRetryMillis], and the
 * state says [WebProxyState.Failed] from the [failedAfter]th; a carrier without streams for [idleMillis] closes; a
 * stream's write waits [writeStallMillis] at most for the relay's credit
 */
public data class WebProxyTimings(
    val startupMillis: Long = 30_000,
    val firstRetryMillis: Long = 2_000,
    val maxRetryMillis: Long = 30_000,
    val failedAfter: Int = 3,
    val idleMillis: Long = 60_000,
    val writeStallMillis: Long = 30_000,
)

/**
 * the WEB proxy of a process: one carrier from [carriers] at a time, to the proxy of the last [open] or [start], and
 * every mtproxy connection to it a stream of that carrier, multiplexed with the shared frames of
 * tproxy-server's PROTOCOL.md: the app's own mtproxy obfuscation runs
 * inside each stream, the relay turns each one into a tcp connection to its mtproxy, and the app opens no socket to
 * telegram itself. each stream has the protocol's credit in both directions: a write waits for the relay's, the
 * relay gets more as the reader takes what came. a carrier that breaks ends its streams, the next [open] starts
 * another after the back-off of [timings]
 */
public class WebProxyTunnel(
    private val carriers: WebProxyCarriers,
    private val timings: WebProxyTimings = WebProxyTimings(),
) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Any()
    private val stateFlow = MutableStateFlow<WebProxyState>(WebProxyState.Idle)

    /** what the tunnel is doing */
    public val state: StateFlow<WebProxyState> = stateFlow.asStateFlow()

    // all guarded by lock: the proxy in use, its carrier session once welcomed, the start under way and the failures in a row
    private var proxy: TransportProxy.Web? = null
    private var current: CarrierSession? = null
    private var starting: Deferred<CarrierSession>? = null
    private var failures = 0
    private var retryAtNanos = 0L

    /**
     * a new stream to [proxy]'s relay, which is a new tcp connection to its mtproxy there: through the carrier in use,
     * else one started now (after the back-off of a failure), which replaces a carrier to another proxy
     */
    public suspend fun open(proxy: TransportProxy.Web): Connection {
        while (true) {
            session(proxy).openStream()?.let { return it }
        }
    }

    /** starts a carrier to [proxy] now, so its [state] shows before a connection needs it; replaces one to another proxy */
    public fun start(proxy: TransportProxy.Web) {
        scope.launch {
            try {
                session(proxy)
            } catch (_: TransportClosedException) {
                // the state says why
            }
        }
    }

    /** ends the carrier and every stream through it: no WEB proxy is in use any more */
    public fun stop() {
        val ended = synchronized(lock) {
            proxy = null
            starting?.cancel()
            starting = null
            failures = 0
            retryAtNanos = 0
            stateFlow.value = WebProxyState.Idle
            current.also { current = null }
        }
        ended?.end("the web proxy is no longer in use", failure = false)
    }

    /** [stop], and the tunnel is not used again */
    override fun close() {
        stop()
        scope.cancel()
    }

    private suspend fun session(proxy: TransportProxy.Web): CarrierSession {
        var replaced: CarrierSession? = null
        val ready: CarrierSession?
        val attempt: Deferred<CarrierSession>?
        synchronized(lock) {
            if (this.proxy != proxy) {
                starting?.cancel()
                starting = null
                replaced = current
                current = null
                this.proxy = proxy
                failures = 0
                retryAtNanos = 0
                stateFlow.value = WebProxyState.Connecting(proxy)
            }
            ready = current?.takeIf { it.live }
            attempt = if (ready != null) null else starting ?: scope.async { attempt(proxy) }.also { starting = it }
        }
        replaced?.end("the web proxy changed", failure = false)
        if (ready != null) return ready
        return try {
            attempt!!.await()
        } catch (e: CancellationException) {
            // the start was given up by stop() or another proxy, not this caller
            currentCoroutineContext().ensureActive()
            throw TransportClosedException("the web proxy's carrier was stopped", e)
        }
    }

    private suspend fun attempt(proxy: TransportProxy.Web): CarrierSession {
        val wait = synchronized(lock) { retryAtNanos - System.nanoTime() }
        if (wait > 0) delay(wait / 1_000_000 + 1)
        val session = CarrierSession(proxy)
        try {
            withTimeout(timings.startupMillis) {
                session.attach(carriers.open(WebProxyBridge.of(proxy), session))
                session.welcomed.await()
            }
        } catch (e: TimeoutCancellationException) {
            throw failed(session, "no welcome from the relay within ${timings.startupMillis} ms", e)
        } catch (e: CancellationException) {
            session.end("given up", failure = false)
            throw e
        } catch (e: Exception) {
            throw failed(session, e.message ?: e.toString(), e)
        }
        val adopted = synchronized(lock) {
            if (this.proxy != proxy) {
                false
            } else {
                current = session
                starting = null
                failures = 0
                stateFlow.value = WebProxyState.Connected(proxy)
                true
            }
        }
        if (!adopted) {
            session.end("the web proxy changed", failure = false)
            throw TransportClosedException("the web proxy changed")
        }
        session.idleIfQuiet()
        return session
    }

    private fun failed(session: CarrierSession, reason: String, cause: Throwable): TransportClosedException {
        session.end(reason, failure = false)
        synchronized(lock) {
            if (this.proxy == session.proxy) {
                starting = null
                countFailure(session.proxy, reason)
            }
        }
        return TransportClosedException("the web proxy's carrier did not start: $reason", cause)
    }

    // under lock
    private fun countFailure(proxy: TransportProxy.Web, reason: String) {
        failures++
        val backOff = timings.firstRetryMillis shl minOf(failures - 1, 20)
        retryAtNanos = System.nanoTime() + minOf(backOff, timings.maxRetryMillis) * 1_000_000
        stateFlow.value = if (failures >= timings.failedAfter) WebProxyState.Failed(proxy, reason) else WebProxyState.Connecting(proxy)
    }

    /** a welcomed [session] ended: after a failure the next connection starts a carrier after the back-off, when idle at once */
    private fun ended(session: CarrierSession, reason: String, failure: Boolean) {
        synchronized(lock) {
            if (current !== session) return
            current = null
            if (failure) countFailure(session.proxy, reason) else stateFlow.value = WebProxyState.Idle
        }
    }

    private class Bye(val reason: String) : Exception()

    /** one carrier and its streams; every field is guarded by the session itself */
    private inner class CarrierSession(val proxy: TransportProxy.Web) : WebProxyCarrierListener {
        val welcomed = CompletableDeferred<Unit>()
        private var carrier: WebProxyCarrier? = null
        private val streams = HashMap<Int, Stream>()

        // recently closed ids, oldest first: frames for them still in flight are dropped, not an error
        private val tombstones = LinkedHashSet<Int>()
        private var nextId = 1
        private var idle: Job? = null

        @Volatile
        private var endReason: String? = null

        val live: Boolean get() = endReason == null

        /** takes [carrier] and says HELLO; a session that ended meanwhile closes it */
        fun attach(carrier: WebProxyCarrier) {
            val reason = synchronized(this) {
                endReason ?: run {
                    this.carrier = carrier
                    carrier.send(listOf(WebFrames.encode(WebFrames.HELLO, 0, byteArrayOf(1))))
                    null
                }
            }
            if (reason != null) {
                carrier.close()
                throw TransportClosedException(reason)
            }
        }

        /** a new stream with its OPEN sent; null when the session ended or used every id, so the caller takes another one */
        fun openStream(): Stream? {
            synchronized(this) {
                if (endReason != null) return null
                if (streams.size >= MAX_STREAMS) throw TransportClosedException("$MAX_STREAMS streams open through the web proxy")
                if (nextId <= WebFrames.MAX_STREAM_ID) {
                    val stream = Stream(nextId++)
                    streams[stream.id] = stream
                    idle?.cancel()
                    idle = null
                    carrier?.send(listOf(WebFrames.encode(WebFrames.OPEN, stream.id)))
                    return stream
                }
            }
            end("every stream id of the carrier session was used", failure = true)
            return null
        }

        override fun onMessage(frames: ByteArray) {
            val reason = try {
                val decoded = WebFrames.decode(frames)
                synchronized(this) { if (endReason == null) decoded.forEach(::handle) }
                null
            } catch (e: WebProxyProtocolException) {
                "protocol error: ${e.message}"
            } catch (e: Bye) {
                "the relay ended the session${if (e.reason.isEmpty()) "" else ": ${e.reason}"}"
            }
            if (reason != null) end(reason, failure = true)
        }

        override fun onFailure(reason: String) = end(reason, failure = true)

        // under the session's lock
        private fun handle(frame: WebFrame) {
            if (frame.type == WebFrames.WELCOME) {
                if (!welcomed.complete(Unit)) throw WebProxyProtocolException("a second WELCOME")
                return
            }
            if (!welcomed.isCompleted) throw WebProxyProtocolException("$frame before WELCOME")
            when (frame.type) {
                WebFrames.DATA, WebFrames.WINDOW, WebFrames.CLOSE -> {
                    val stream = streams[frame.streamId]
                    if (stream == null) {
                        if (frame.streamId in tombstones) return
                        throw WebProxyProtocolException("$frame for a stream that is not open")
                    }
                    when (frame.type) {
                        WebFrames.DATA -> stream.received(frame.payload)
                        WebFrames.WINDOW -> stream.credited(WebFrames.credit(frame))
                        else -> closeStream(stream, "closed by the relay", tellRelay = false)
                    }
                }
                WebFrames.PING -> carrier?.send(listOf(WebFrames.encode(WebFrames.PONG, 0, frame.payload)))
                WebFrames.BYE -> throw Bye(String(frame.payload, Charsets.UTF_8))
                else -> throw WebProxyProtocolException("the relay sent ${WebFrames.name(frame.type)}")
            }
        }

        // under the session's lock
        private fun closeStream(stream: Stream, reason: String, tellRelay: Boolean) {
            streams.remove(stream.id)
            tombstones += stream.id
            if (tombstones.size > TOMBSTONES) tombstones.remove(tombstones.first())
            stream.ended(reason)
            if (tellRelay) carrier?.send(listOf(WebFrames.encode(WebFrames.CLOSE, stream.id)))
            if (streams.isEmpty()) idleLater()
        }

        fun idleIfQuiet() = synchronized(this) { if (endReason == null && streams.isEmpty()) idleLater() }

        // under the session's lock
        private fun idleLater() {
            idle?.cancel()
            idle = scope.launch {
                delay(timings.idleMillis)
                val quiet = synchronized(this@CarrierSession) { streams.isEmpty() && endReason == null }
                if (quiet) end("nothing went through the carrier for ${timings.idleMillis} ms", failure = false)
            }
        }

        /** ends the session, its streams and its carrier; the tunnel hears of it when it was the one in use */
        fun end(reason: String, failure: Boolean) {
            val carrier = synchronized(this) {
                if (endReason != null) return
                endReason = reason
                idle?.cancel()
                streams.values.forEach { it.ended(reason) }
                streams.clear()
                welcomed.completeExceptionally(TransportClosedException(reason))
                carrier.also { carrier = null }
            }
            carrier?.close()
            ended(this, reason, failure)
        }

        /** one mtproxy connection through the carrier */
        inner class Stream(val id: Int) : Connection {
            // DATA not read yet, with the read offset into its first array; credits counted in bytes
            private val queue = ArrayDeque<ByteArray>()
            private var head = 0
            private var receiveCredit = WebFrames.INITIAL_WINDOW.toLong()
            private var ungranted = 0
            private var sendCredit = WebFrames.INITIAL_WINDOW.toLong()
            private var closed: String? = null
            private val readable = Channel<Unit>(Channel.CONFLATED)
            private val writable = Channel<Unit>(Channel.CONFLATED)

            @Volatile
            private var arrived = 0L

            override val bytesRead: Long get() = arrived

            // under the session's lock
            fun received(payload: ByteArray) {
                if (payload.size > receiveCredit) throw WebProxyProtocolException("DATA past the window of stream $id")
                receiveCredit -= payload.size
                arrived += payload.size
                queue.addLast(payload)
                readable.trySend(Unit)
            }

            // under the session's lock
            fun credited(delta: Long) {
                sendCredit += delta
                if (sendCredit > MAX_CREDIT) throw WebProxyProtocolException("WINDOW past ${MAX_CREDIT + 1} bytes on stream $id")
                writable.trySend(Unit)
            }

            // under the session's lock: a CLOSE drops what was not read yet, it is no half close
            fun ended(reason: String) {
                closed = reason
                queue.clear()
                readable.trySend(Unit)
                writable.trySend(Unit)
            }

            override suspend fun readExactly(count: Int): ByteArray {
                var buffer = growingBuffer(count)
                var filled = 0
                try {
                    while (true) {
                        synchronized(this@CarrierSession) {
                            while (filled < count && queue.isNotEmpty()) {
                                if (filled == buffer.size) buffer = buffer.grownFor(count)
                                val chunk = queue.first()
                                val taken = minOf(chunk.size - head, buffer.size - filled)
                                chunk.copyInto(buffer, filled, head, head + taken)
                                filled += taken
                                head += taken
                                ungranted += taken
                                if (head == chunk.size) {
                                    queue.removeFirst()
                                    head = 0
                                }
                            }
                            // the relay gets back what was read in steps, far below the window so it never waits for them
                            if (ungranted >= GRANT_STEP && closed == null) {
                                carrier?.send(listOf(WebFrames.window(id, ungranted)))
                                receiveCredit += ungranted
                                ungranted = 0
                            }
                            if (filled == count) return buffer
                            closed?.let { throw TransportClosedException("web proxy stream $id: $it") }
                        }
                        readable.receive()
                    }
                } catch (e: CancellationException) {
                    // what was read is lost with the caller: the stream is out of step
                    close()
                    throw e
                }
            }

            override suspend fun write(bytes: ByteArray) {
                var at = 0
                try {
                    while (true) {
                        synchronized(this@CarrierSession) {
                            closed?.let { throw TransportClosedException("web proxy stream $id: $it") }
                            val frames = ArrayList<ByteArray>()
                            while (at < bytes.size && sendCredit > 0) {
                                val size = minOf(WebFrames.MAX_DATA.toLong(), (bytes.size - at).toLong(), sendCredit).toInt()
                                frames += WebFrames.encode(WebFrames.DATA, id, bytes, at, size)
                                sendCredit -= size
                                at += size
                            }
                            if (frames.isNotEmpty()) carrier?.send(frames)
                        }
                        if (at == bytes.size) return
                        withTimeoutOrNull(timings.writeStallMillis) { writable.receive() } ?: run {
                            close()
                            throw TransportClosedException("web proxy stream $id: no credit from the relay within ${timings.writeStallMillis} ms")
                        }
                    }
                } catch (e: CancellationException) {
                    close()
                    throw e
                }
            }

            override fun close() {
                synchronized(this@CarrierSession) {
                    if (closed == null && streams[id] === this) closeStream(this, "closed", tellRelay = true)
                }
            }
        }
    }

    private companion object {
        // the protocol keeps 4096 closed ids on the relay's side as well
        const val TOMBSTONES = 4096

        // read bytes handed back as credit once this many came together
        const val GRANT_STEP = 256 * 1024

        // a stream's credit is a u32
        const val MAX_CREDIT = 0xffffffffL

        // far more than the connections of every session of every account
        const val MAX_STREAMS = 1024
    }
}
