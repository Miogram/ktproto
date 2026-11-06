package cn.ellerotta.ktproto.transport

import cn.ellerotta.ktproto.InternalKtprotoApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.EOFException
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket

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
 * plain TCP connection over a blocking [Socket], used on [Dispatchers.IO]
 * see https://core.telegram.org/mtproto/transports#tcp
 */
@InternalKtprotoApi
public class TcpConnection private constructor(private val socket: Socket) : Connection {
    private val counting = CountingInputStream(socket.getInputStream())
    private val input: InputStream = counting.buffered(READ_CHUNK)
    private val output: OutputStream = socket.getOutputStream()

    override suspend fun write(bytes: ByteArray) {
        withContext(Dispatchers.IO) {
            try {
                output.write(bytes)
                output.flush()
            } catch (e: IOException) {
                throw TransportClosedException("write failed: ${e.message}", e)
            }
        }
    }

    override suspend fun readExactly(count: Int): ByteArray = withContext(Dispatchers.IO) {
        try {
            readGrowing(input, count)
        } catch (e: EOFException) {
            throw TransportClosedException("connection closed by peer", e)
        } catch (e: IOException) {
            throw TransportClosedException("read failed: ${e.message}", e)
        }
    }

    override val bytesRead: Long get() = counting.count

    override fun close() {
        try {
            socket.close()
        } catch (_: IOException) {
        }
    }

    public companion object {
        /**
         * [ConnectionFactory] that opens TCP connections with the given timeout; cancelling the
         * caller gives up a connect under way at once (the socket is closed)
         */
        public fun factory(connectTimeoutMillis: Int = CONNECT_TIMEOUT_MILLIS): ConnectionFactory = ConnectionFactory { host, port ->
            val socket = Socket()
            try {
                coroutineScope {
                    // a blocking connect ignores cancellation, closing its socket ends it
                    val connecting = async(Dispatchers.IO) {
                        socket.tcpNoDelay = true
                        socket.keepAlive = true
                        socket.connect(InetSocketAddress(host, port), connectTimeoutMillis)
                    }
                    try {
                        connecting.await()
                    } catch (e: CancellationException) {
                        socket.close()
                        throw e
                    }
                }
            } catch (e: IOException) {
                socket.close()
                throw TransportClosedException("cannot connect to $host:$port: ${e.message}", e)
            }
            TcpConnection(socket)
        }

        /** wraps an already connected [socket] (used by the in-process test server) */
        public fun wrap(socket: Socket): Connection = TcpConnection(socket)
    }
}

/** how long a tcp connect may take: three syns (at 0, 1 and 3 s), then the caller tries again or another address */
private const val CONNECT_TIMEOUT_MILLIS = 5_000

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
    var buffer = ByteArray(minOf(count, READ_CHUNK))
    var filled = 0
    while (filled < count) {
        if (filled == buffer.size) buffer = buffer.copyOf(if (buffer.size > count / 2) count else buffer.size * 2)
        val read = input.read(buffer, filled, buffer.size - filled)
        if (read < 0) throw EOFException("$filled of $count bytes")
        filled += read
    }
    return buffer
}
