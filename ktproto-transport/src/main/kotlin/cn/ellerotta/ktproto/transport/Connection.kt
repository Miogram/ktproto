package cn.ellerotta.ktproto.transport

import cn.ellerotta.ktproto.InternalKtprotoApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.EOFException
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.coroutines.resume

/** a bidirectional byte stream (a TCP socket, possibly wrapped by obfuscation) */
@InternalKtprotoApi
public interface Connection {
    /** writes all of [bytes] */
    public suspend fun write(bytes: ByteArray)

    /** reads exactly [count] bytes or throws [TransportClosedException] */
    public suspend fun readExactly(count: Int): ByteArray

    /** bytes read from the network so far, also those of a frame not complete yet; 0 when not known */
    public val bytesRead: Long get() = 0L

    /** closes the stream; pending reads fail with [TransportClosedException] */
    public fun close()
}

/** opens [Connection]s */
@InternalKtprotoApi
public fun interface ConnectionFactory {
    /** connects to [host]:[port] */
    public suspend fun connect(host: String, port: Int): Connection
}

/** thrown when the connection is closed or fails while reading or writing */
public class TransportClosedException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * plain TCP connection over a blocking [Socket], used on [Dispatchers.IO]. cancelling a read or a
 * write closes the socket, since a blocked socket call ignores cancellation, and a write that sends
 * nothing for [writeStallMillis] closes it too: a peer that stops reading must not hold the writer
 * see https://core.telegram.org/mtproto/transports#tcp
 */
@InternalKtprotoApi
public class TcpConnection private constructor(private val socket: Socket, private val writeStallMillis: Long) : Connection {
    private val counting = CountingInputStream(socket.getInputStream())
    private val input: InputStream = counting.buffered(READ_CHUNK)
    private val output: OutputStream = socket.getOutputStream()

    override suspend fun write(bytes: ByteArray) {
        var from = 0
        while (from < bytes.size) {
            val at = from
            val size = minOf(WRITE_CHUNK, bytes.size - at)
            withTimeoutOrNull(writeStallMillis) {
                blocking {
                    try {
                        output.write(bytes, at, size)
                    } catch (e: IOException) {
                        throw TransportClosedException("write failed: ${e.message}", e)
                    }
                }
            } ?: run {
                close()
                throw TransportClosedException("write stalled: $size bytes not sent in $writeStallMillis ms")
            }
            from += size
        }
    }

    override suspend fun readExactly(count: Int): ByteArray {
        if (arrived() < count) return blocking { read(count) }
        // a frame's body mostly comes with its header: bytes already here are read on the caller's thread, no hop
        if (!currentCoroutineContext().isActive) {
            close()
            currentCoroutineContext().ensureActive()
        }
        return read(count)
    }

    private fun read(count: Int): ByteArray = try {
        readGrowing(input, count)
    } catch (e: EOFException) {
        throw TransportClosedException("connection closed by peer", e)
    } catch (e: IOException) {
        throw TransportClosedException("read failed: ${e.message}", e)
    }

    /** bytes a read takes without blocking: those buffered and those the socket holds; 0 once it is closed */
    private fun arrived(): Int = try {
        input.available()
    } catch (_: IOException) {
        0
    }

    override val bytesRead: Long get() = counting.count

    override fun close() {
        try {
            socket.close()
        } catch (_: IOException) {
        }
    }

    /**
     * runs the blocking [block] on [Dispatchers.IO], without a hop when the caller is there already; cancelling the
     * caller closes the socket, which ends the block at once
     */
    private suspend inline fun <T> blocking(crossinline block: () -> T): T {
        val result = try {
            withContext(Dispatchers.IO) {
                // the continuation is cancellable while the block runs: its handler closes the socket from the cancelling
                // thread, and a cancelled caller gets its cancellation, not the error of the closed socket
                suspendCancellableCoroutine<Result<T>> { running ->
                    running.invokeOnCancellation { close() }
                    running.resume(runCatching { block() })
                }
            }
        } catch (e: CancellationException) {
            // also one cancelled as the block returned: what it read or wrote is lost, the stream is out of step
            close()
            throw e
        }
        return result.getOrThrow()
    }

    public companion object {
        /**
         * [ConnectionFactory] that opens TCP connections with the given connect timeout and write
         * stall limit; cancelling the caller gives up a connect under way at once (the socket is closed).
         * a name is looked up within the connect timeout as well
         */
        public fun factory(
            connectTimeoutMillis: Int = CONNECT_TIMEOUT_MILLIS,
            writeStallMillis: Long = WRITE_STALL_MILLIS,
        ): ConnectionFactory = factory(connectTimeoutMillis, writeStallMillis) { InetAddress.getByName(it) }

        internal fun factory(connectTimeoutMillis: Int, writeStallMillis: Long, lookup: (String) -> InetAddress): ConnectionFactory = ConnectionFactory { host, port ->
            val address = try {
                resolve(host, connectTimeoutMillis, lookup)
            } catch (e: IOException) {
                throw TransportClosedException("cannot connect to $host:$port: ${e.message}", e)
            }
            val socket = Socket()
            try {
                coroutineScope {
                    // a blocking connect ignores cancellation, closing its socket ends it
                    val connecting = async(Dispatchers.IO) {
                        socket.tcpNoDelay = true
                        socket.keepAlive = true
                        socket.connect(InetSocketAddress(address, port), connectTimeoutMillis)
                    }
                    try {
                        connecting.await()
                    } catch (e: CancellationException) {
                        socket.close()
                        throw e
                    }
                }
            } catch (e: CancellationException) {
                // also one given up as its connect returned: the scope ends in the cancellation, the socket is nobody's
                socket.close()
                throw e
            } catch (e: IOException) {
                socket.close()
                throw TransportClosedException("cannot connect to $host:$port: ${e.message}", e)
            }
            TcpConnection(socket, writeStallMillis)
        }

        /**
         * the address of [host]: an ip literal as it is, a name from [lookup] within [timeoutMillis]. a
         * lookup blocks and ignores cancellation and closing, so it runs outside the caller's scope: the
         * caller stops waiting at the deadline or when cancelled, and the lookup ends on its own
         */
        private suspend fun resolve(host: String, timeoutMillis: Int, lookup: (String) -> InetAddress): InetAddress {
            ipLiteral(host)?.let { return InetAddress.getByAddress(host, it) }
            val running = lookups.async { lookup(host) }
            return withTimeoutOrNull(timeoutMillis.toLong()) { running.await() }
                ?: throw TransportClosedException("no address for $host within $timeoutMillis ms")
        }

        private val lookups = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        /** wraps an already connected [socket] (used by the in-process test server) */
        public fun wrap(socket: Socket, writeStallMillis: Long = WRITE_STALL_MILLIS): Connection = TcpConnection(socket, writeStallMillis)
    }
}

/** how long a tcp connect may take: three syns (at 0, 1 and 3 s), then the caller tries again or another address */
private const val CONNECT_TIMEOUT_MILLIS = 5_000

/** how long a write may send nothing before the connection counts as dead: [WRITE_CHUNK] in that time is 0.5 kib/s */
private const val WRITE_STALL_MILLIS = 30_000L

/** a write goes out in pieces of this size, each with its own [WRITE_STALL_MILLIS], so a slow link that moves is not cut */
private const val WRITE_CHUNK = 16 * 1024

/** counts the bytes read through it; one reading thread writes, others read */
private class CountingInputStream(input: InputStream) : FilterInputStream(input) {
    @Volatile var count = 0L
        private set

    override fun read(): Int = super.read().also { if (it >= 0) count++ }

    override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) count += it }
}

private const val READ_CHUNK = 64 * 1024

/**
 * reads exactly [count] bytes from [input] into a buffer that starts at 64 kib and doubles as bytes
 * arrive, so a frame announcing up to `MAX_PACKET_SIZE` costs memory only for what was sent
 */
internal fun readGrowing(input: InputStream, count: Int): ByteArray {
    var buffer = growingBuffer(count)
    var filled = 0
    while (filled < count) {
        if (filled == buffer.size) buffer = buffer.grownFor(count)
        val read = input.read(buffer, filled, buffer.size - filled)
        if (read < 0) throw EOFException("$filled of $count bytes")
        filled += read
    }
    return buffer
}

/** the first buffer of a read of [count] bytes: the smaller of [count] and 64 kib */
internal fun growingBuffer(count: Int): ByteArray = ByteArray(minOf(count, READ_CHUNK))

/** a full buffer of a read of [count] bytes, doubled but never past [count] */
internal fun ByteArray.grownFor(count: Int): ByteArray = copyOf(if (size > count / 2) count else size * 2)
