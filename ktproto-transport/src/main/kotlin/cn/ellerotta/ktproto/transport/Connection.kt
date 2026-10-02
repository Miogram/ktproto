package cn.ellerotta.ktproto.transport

import cn.ellerotta.ktproto.InternalKtprotoApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket

/**
 * A bidirectional byte stream (a TCP socket, possibly wrapped by obfuscation).
 *
 * One coroutine may read while another writes; concurrent writes must be serialized by the
 * caller.
 */
@InternalKtprotoApi
public interface Connection {
    /** Writes all of [bytes]. */
    public suspend fun write(bytes: ByteArray)

    /** Reads exactly [count] bytes or throws [TransportClosedException]. */
    public suspend fun readExactly(count: Int): ByteArray

    /** Closes the stream; pending reads fail with [TransportClosedException]. */
    public fun close()
}

/** Opens [Connection]s. Replaced in tests to connect to an in-process server. */
@InternalKtprotoApi
public fun interface ConnectionFactory {
    /** Connects to [host]:[port]. */
    public suspend fun connect(host: String, port: Int): Connection
}

/** Thrown when the connection is closed or fails while reading or writing. */
public class TransportClosedException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * Plain TCP connection over a blocking [Socket], used on [Dispatchers.IO].
 *
 * See https://core.telegram.org/mtproto/transports#tcp.
 */
@InternalKtprotoApi
public class TcpConnection private constructor(private val socket: Socket) : Connection {
    private val input = DataInputStream(socket.getInputStream().buffered(64 * 1024))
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
        val buffer = ByteArray(count)
        try {
            input.readFully(buffer)
        } catch (e: EOFException) {
            throw TransportClosedException("connection closed by peer", e)
        } catch (e: IOException) {
            throw TransportClosedException("read failed: ${e.message}", e)
        }
        buffer
    }

    override fun close() {
        try {
            socket.close()
        } catch (_: IOException) {
            // already closed
        }
    }

    public companion object {
        /** [ConnectionFactory] that opens TCP connections with the given timeout. */
        public fun factory(connectTimeoutMillis: Int = 10_000): ConnectionFactory = ConnectionFactory { host, port ->
            withContext(Dispatchers.IO) {
                val socket = Socket()
                try {
                    socket.tcpNoDelay = true
                    socket.keepAlive = true
                    socket.connect(InetSocketAddress(host, port), connectTimeoutMillis)
                } catch (e: IOException) {
                    socket.close()
                    throw TransportClosedException("cannot connect to $host:$port: ${e.message}", e)
                }
                TcpConnection(socket)
            }
        }

        /** Wraps an already connected [socket] (used by the in-process test server). */
        public fun wrap(socket: Socket): Connection = TcpConnection(socket)
    }
}
